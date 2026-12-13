package tv.prism.ui.playback

import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Size as CoilSize
import coil.transform.Transformation
import tv.prism.library.Song
import tv.prism.lyrics.LyricStatus
import tv.prism.sources.MusicPlatform
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.CoverArt
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.NowPlayingBars
import tv.prism.ui.widgets.PlatformIcon
import tv.prism.ui.widgets.PrismColors
import tv.prism.ui.widgets.rememberAmbience
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/* 模糊封面只当氛围，不当画面。遮罩左轻右重：封面那一侧留得下图，歌词那一侧压到能读字。
   注意 Android 12 以下 Modifier.blur 是空操作，真正让它糊的是 128px 的解码尺寸。 */
private fun coverScrim(colors: PrismColors): Brush =
    Brush.horizontalGradient(listOf(.56f, .76f, .93f).map { colors.background.copy(alpha = it) })

/* Ceiling on sampled colours before they become light: 0.16 keeps lyrics above 5.9:1 on
   any cover, where the raw sample lands at 4.3:1. */

/* A night-time sleeve samples to a near-black blue; used as-is the light equals the room and
   disappears. Lift it to a floor before drawing, keeping the hue. */
/* A sleeve that averages out to grey still has a hue; pushing saturation is what keeps the
   light from reading as "the blurred photo got brighter". */
internal fun vivid(c: Color, k: Float): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(c.toArgb(), hsv)
    hsv[1] = (hsv[1] * k).coerceAtMost(1f)
    return Color(android.graphics.Color.HSVToColor(hsv))
}

internal fun liftTo(c: Color, floor: Float): Color {
    if (c.luminance() >= floor) return c
    fun at(k: Float) = Color(
        (c.red * k).coerceAtMost(1f), (c.green * k).coerceAtMost(1f), (c.blue * k).coerceAtMost(1f),
    )
    var lo = 0f
    var hi = 8f
    repeat(16) {
        val m = (lo + hi) / 2f
        if (at(m).luminance() > floor) hi = m else lo = m
    }
    return at(lo)
}

internal fun dimTo(c: Color, ceiling: Float = .16f): Color {
    if (c.luminance() <= ceiling) return c
    var lo = 0f
    var hi = 1f
    repeat(12) {
        val m = (lo + hi) / 2f
        if (Color(c.red * m, c.green * m, c.blue * m).luminance() > ceiling) hi = m else lo = m
    }
    return Color(c.red * lo, c.green * lo, c.blue * lo)
}

private val INSTRUMENTAL_HINT_RE =
    Regex("\\binstrumental\\b|纯音乐|純音樂|伴奏", RegexOption.IGNORE_CASE)

internal data class QuietLyricCaption(
    val displayText: String,
    val accessibilityText: String,
    val isQuietBreathing: Boolean,
)

internal fun resolveQuietLyricCaption(song: Song?, status: LyricStatus): QuietLyricCaption {
    val raw = status.message.ifBlank { "暂无歌词" }
    if (status !is LyricStatus.Empty || status.local) {
        return QuietLyricCaption(displayText = raw, accessibilityText = raw, isQuietBreathing = false)
    }
    val instrumental = raw.contains("纯音乐") || INSTRUMENTAL_HINT_RE.containsMatchIn(song?.title.orEmpty())
    val display = if (instrumental) "纯音乐 · 静听此刻" else "静听此刻"
    return QuietLyricCaption(displayText = display, accessibilityText = raw, isQuietBreathing = true)
}

private val QUIET_GAUSSIAN_11 = FloatArray(11) { idx ->
    val t = idx / 10f
    val tail = exp(-4.8f)
    ((exp(-4.8f * t * t) - tail) / (1f - tail)).coerceIn(0f, 1f)
}

/**
 * Cover-tinted Gaussian radial breathing halo for instrumental / lyric-less playback.
 * Radial gradient shaders are cached once per size/palette in [drawWithCache]; 24fps phase updates
 * modulate only canvas scale and alpha in the draw phase with zero per-frame heap allocations.
 */
@Composable
internal fun QuietBreathingAura(
    song: Song?,
    active: Boolean,
    intensity: Float = 1f,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val motion = LocalAuraMotion.current
    val isLight = c.background.luminance() > .5f
    val ambience = rememberAmbience(song)
    val primaryTarget = remember(ambience, c, isLight) {
        val sample = ambience.firstOrNull()?.let(::Color)
        when {
            sample == null -> c.accent
            isLight -> lerp(sample, c.accent, .28f)
            else -> vivid(liftTo(dimTo(sample, .38f), .22f), 1.28f)
        }
    }
    val secondaryTarget = remember(ambience, c, isLight) {
        val sample = ambience.getOrNull(1)?.let(::Color) ?: ambience.firstOrNull()?.let(::Color)
        when {
            sample == null -> c.glow
            isLight -> lerp(sample, c.glow, .35f)
            else -> vivid(liftTo(dimTo(sample, .28f), .14f), 1.18f)
        }
    }
    val primaryColor by animateColorAsState(
        primaryTarget,
        tween(if (motion && tier != AuraVisualTier.Lite) 900 else 0, easing = FastOutSlowInEasing),
        label = "quiet aura primary",
    )
    val secondaryColor by animateColorAsState(
        secondaryTarget,
        tween(if (motion && tier != AuraVisualTier.Lite) 900 else 0, easing = FastOutSlowInEasing),
        label = "quiet aura secondary",
    )
    val breathing = active && motion && tier != AuraVisualTier.Lite && intensity > 0.01f
    val currentBreathing = rememberUpdatedState(breathing)
    val currentIntensity = rememberUpdatedState(intensity)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val phase = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(breathing, lifecycle) {
        if (!breathing) return@LaunchedEffect
        val stepNanos = 1_000_000_000L / 24L
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var start = 0L
            var last = 0L
            while (true) {
                withFrameNanos { now ->
                    if (start == 0L) start = now
                    if (last == 0L || now - last >= stepNanos) {
                        last = now
                        phase.floatValue = ((now - start) / 1_000_000_000f) * (2f * PI.toFloat() / 7.8f)
                    }
                }
            }
        }
    }
    Spacer(modifier.drawWithCache {
        val baseRadius = (size.minDimension * .48f).coerceAtLeast(1f)
        val innerRadius = (baseRadius * .68f).coerceAtLeast(1f)
        val peakOuter = if (isLight) .20f else .40f
        val peakInner = if (isLight) .16f else .30f
        val outerStops = List(11) { idx ->
            secondaryColor.copy(alpha = (QUIET_GAUSSIAN_11[idx] * peakOuter).coerceIn(0f, 1f))
        }
        val innerStops = List(11) { idx ->
            primaryColor.copy(alpha = (QUIET_GAUSSIAN_11[idx] * peakInner).coerceIn(0f, 1f))
        }
        val mid = Offset(size.width * .5f, size.height * .5f)
        val outerBrush = Brush.radialGradient(outerStops, center = mid, radius = baseRadius)
        val innerBrush = Brush.radialGradient(innerStops, center = mid, radius = innerRadius)
        onDrawBehind {
            val curIntensity = currentIntensity.value
            if (curIntensity <= 0.005f) return@onDrawBehind
            val pulse = if (currentBreathing.value) sin(phase.floatValue) else 0f
            val outerAlpha = (curIntensity * (1f + .10f * pulse)).coerceIn(0f, 1f)
            val innerAlpha = (curIntensity * (1f + .08f * pulse)).coerceIn(0f, 1f)
            scale(1f + .045f * pulse, pivot = center) {
                drawCircle(outerBrush, radius = baseRadius, center = center, alpha = outerAlpha)
            }
            scale(1f - .025f * pulse, pivot = center) {
                drawCircle(innerBrush, radius = innerRadius, center = center, alpha = innerAlpha)
            }
        }
    })
}

@Composable
internal fun QuietListeningPill(
    caption: QuietLyricCaption,
    playing: Boolean,
    centered: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    if (!caption.isQuietBreathing) {
        Text(
            caption.displayText,
            color = c.muted,
            fontSize = if (centered) 13.sp else 11.sp,
            letterSpacing = if (centered) 1.4.sp else .4.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier,
        )
        return
    }
    val pillShape = RoundedCornerShape(999.dp)
    Row(
        modifier
            .clip(pillShape)
            .background(c.accent.copy(alpha = if (centered) .085f else .065f))
            .border(1.dp, c.accent.copy(alpha = if (centered) .24f else .18f), pillShape)
            .padding(horizontal = if (centered) 13.dp else 10.dp, vertical = if (centered) 5.dp else 3.5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        NowPlayingBars(
            color = c.accent.copy(alpha = .82f),
            height = if (centered) 11.dp else 9.5.dp,
            barWidth = 2.dp,
            active = playing,
        )
        Text(
            caption.displayText,
            color = lerp(c.foreground, c.accent, .45f).copy(alpha = .90f),
            fontSize = if (centered) 12.sp else 11.sp,
            fontWeight = FontWeight.Normal,
            letterSpacing = 1.2.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { contentDescription = caption.accessibilityText },
        )
    }
}

@Composable
internal fun PlayerBackdrop(song: Song?, centerX: Float, centerY: Float, ambientAlpha: Float = 1f) {
    val c = LocalPrismColors.current
    /* 房间的底子还是这张封面：模糊后铺满，光晕叠在它上面。两者都不能省——只留模糊图，
       页脚是一块能认出内容的糊影；只留光，房间又空得没有来处。 */
    Box(Modifier.fillMaxSize().background(c.background))
    val artUrl = song?.artwork.orEmpty()
    if (artUrl.startsWith("http") || artUrl.startsWith("content")) {
        /* 换歌时上一张先留在原地，新图解码完再换上，避免中间闪一帧黑。 */
        var wash by remember { mutableStateOf<Painter?>(null) }
        val context = LocalContext.current
        val backdrop = remember(context, artUrl) {
            ImageRequest.Builder(context).data(artUrl).size(64)
                .allowHardware(false).transformations(CoverBlur).build()
        }
        AsyncImage(
            backdrop, null,
            Modifier.fillMaxSize().graphicsLayer { alpha = .42f },
            contentScale = ContentScale.Crop,
            placeholder = wash,
            onSuccess = { wash = it.painter },
        )
        Box(Modifier.fillMaxSize().background(coverScrim(c)))
    }
    AuraAmbience(
        song,
        centerX = centerX,
        centerY = centerY,
        modifier = Modifier.fillMaxSize().then(
            if (ambientAlpha < .999f) Modifier.graphicsLayer { alpha = ambientAlpha } else Modifier
        ),
    )
}

@Composable
private fun AuraAmbience(song: Song?, centerX: Float, centerY: Float, modifier: Modifier = Modifier) {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    val raw = rememberAmbience(song)
    val artwork = song?.artwork.orEmpty()
    var previous by remember { mutableStateOf("" to emptyList<Color>()) }
    LaunchedEffect(artwork, raw) {
        when {
            raw.isNotEmpty() -> previous = artwork to raw.map { Color(it) }
            previous.first != artwork -> previous = "" to emptyList()
        }
    }
    val stops = if (raw.isNotEmpty()) raw.map { Color(it) }
        else previous.second.takeIf { previous.first == artwork }.orEmpty()
    /* No artwork, no palette: light the room with the app's own lamp instead of a per-song
       random hue, so an artwork-less track still belongs to this player. */
    val isLight = c.background.luminance() > .5f
    val lamp = listOf(
        lerp(c.accent, Color.White, .22f),
        lerp(c.accent, Color.Black, .12f),
        c.accent,
    )
    /* 深色主题压到 L≤0.16 保证歌词对比度；浅色白瓷主题改为柔化淡彩，避免在米白底上形成脏灰黑斑。 */
    val base = if (isLight) {
        stops.ifEmpty { lamp }.map { lerp(it, c.background, .58f) }
    } else {
        stops.ifEmpty { lamp }.map { dimTo(it) }
    }
    val core by animateColorAsState(
        if (isLight) lerp(stops.ifEmpty { lamp }.first(), c.accent, .22f)
        else vivid(liftTo(dimTo(stops.ifEmpty { lamp }.first(), .34f), .24f), 1.3f),
        tween(if (motion) 1600 else 0), label = "ambience core",
    )
    val c0 by animateColorAsState(base.getOrElse(0) { c.accent }, tween(if (motion) 1600 else 0), label = "ambience a0")
    val c1 by animateColorAsState(if (isLight) base.getOrElse(1) { base[0] } else liftTo(base.getOrElse(1) { base[0] }, .09f), tween(if (motion) 1600 else 0), label = "ambience a1")
    val c2 by animateColorAsState(if (isLight) base.getOrElse(2) { base[0] } else liftTo(base.getOrElse(2) { base[0] }, .09f), tween(if (motion) 1600 else 0), label = "ambience a2")
    Spacer(modifier.graphicsLayer().drawWithCache {
        fun glow(color: Color, alpha: Float, cx: Float, cy: Float, radius: Float): Brush {
            val falloff = List(7) { index ->
                val fraction = index / 6.5f
                color.copy(alpha = alpha * exp(-3.2f * fraction * fraction))
            } + Color.Transparent
            return Brush.radialGradient(
                falloff,
                center = Offset(size.width * cx, size.height * cy),
                radius = size.width * radius,
            )
        }
        val scale = if (isLight) .45f else 1f
        val coverLight = glow(core, .72f * scale, centerX, centerY, .21f)
        val coverHalo = glow(c0, .13f * scale, centerX, centerY + .02f, .62f)
        val lyricLight = glow(c1, .18f * scale, .72f, .52f, .42f)
        val floorLight = glow(c2, .12f * scale, .36f, 1.04f, .48f)
        onDrawBehind {
            drawRect(coverLight)
            drawRect(coverHalo)
            drawRect(lyricLight)
            drawRect(floorLight)
        }
    })
}

@Composable
internal fun CoverPlate(song: Song?, modifier: Modifier = Modifier) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val motion = LocalAuraMotion.current
    val isLight = c.background.luminance() > .5f
    val shape = RoundedCornerShape(14.dp)
    val ambience = rememberAmbience(song)
    val rawGlow = remember(ambience, c) {
        ambience.firstOrNull()?.let { Color(it) } ?: c.accent
    }
    val animGlow by animateColorAsState(
        rawGlow,
        tween(if (tier != AuraVisualTier.Lite && motion) 650 else 0, easing = FastOutSlowInEasing),
        label = "cover glow",
    )
    var lastKey by remember { mutableStateOf(song?.key) }
    val swap = remember { Animatable(1f) }
    LaunchedEffect(song?.key) {
        val currentKey = song?.key
        if (currentKey != lastKey) {
            lastKey = currentKey
            if (motion && tier != AuraVisualTier.Lite) {
                swap.snapTo(0f)
                swap.animateTo(1f, tween(240, easing = FastOutSlowInEasing))
            } else {
                swap.snapTo(1f)
            }
        }
    }
    val glowModifier = if (tier != AuraVisualTier.Lite) {
        Modifier.drawBehind {
            val radius = size.maxDimension * .76f
            val centerPt = Offset(size.width * .5f, size.height * .56f)
            drawCircle(
                Brush.radialGradient(
                    colors = listOf(animGlow.copy(alpha = if (isLight) .16f else .28f), Color.Transparent),
                    center = centerPt,
                    radius = radius,
                ),
                radius = radius,
                center = centerPt,
            )
        }
    } else Modifier
    val rimBorder = if (tier != AuraVisualTier.Lite) {
        Modifier.border(
            1.dp,
            Brush.linearGradient(
                0f to Color.White.copy(alpha = if (isLight) .55f else .22f),
                .45f to c.foreground.copy(alpha = .08f),
                1f to Color.Transparent,
            ),
            shape,
        )
    } else {
        Modifier.border(1.dp, c.foreground.copy(alpha = .07f), shape)
    }
    Box(
        modifier.then(glowModifier)
            .graphicsLayer {
                val p = swap.value
                alpha = .45f + .55f * p
                val s = .975f + .025f * p
                scaleX = s
                scaleY = s
            }
            .clip(shape)
            .then(rimBorder),
    ) {
        CoverArt(song, Modifier.fillMaxSize(), 14.dp, sampleSize = 1080)
    }
}

/* The pill says what is playing; the platform glyph is the whole "from". The ⋯ menu carries
   the source in words, so the room stays quiet. */
@Composable
private fun StreamPill(platform: MusicPlatform?, text: String, modifier: Modifier = Modifier) {
    val c = LocalPrismColors.current
    Row(
        modifier
            .widthIn(max = 108.dp)
            .clip(RoundedCornerShape(50))
            .background(c.accent.copy(alpha = .07f))
            .border(1.dp, c.accent.copy(alpha = .24f), RoundedCornerShape(50))
            .padding(horizontal = 9.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (platform != null) {
            PlatformIcon(platform, Modifier.size(13.dp))
            Spacer(Modifier.width(5.dp))
        }
        Text(text, color = c.accent, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/* stacked = nothing beside the sleeve, so the words sit in a column of their own and centre
   themselves; inline = the words hang under a corner-placed sleeve and stay left-aligned. */
@Composable
internal fun IdentityText(
    title: String, artistName: String?, stream: String,
    platform: MusicPlatform?, status: String, stacked: Boolean,
    textAlpha: () -> Float, modifier: Modifier = Modifier,
    quietCaption: QuietLyricCaption? = null,
    playing: Boolean = false,
    compact: Boolean = false,
    centeredAlign: Boolean = false,
) {
    val c = LocalPrismColors.current
    Column(
        modifier.graphicsLayer { alpha = textAlpha() },
        horizontalAlignment = if (centeredAlign) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        if (stacked) {
            Text(
                title,
                color = c.foreground,
                fontSize = if (compact) 21.sp else 27.sp,
                lineHeight = if (compact) 26.sp else 34.sp,
                fontWeight = FontWeight.Medium,
                maxLines = if (compact && !centeredAlign) 1 else 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = if (centeredAlign) TextAlign.Center else TextAlign.Start,
            )
            if (artistName != null) {
                Spacer(Modifier.height(if (compact) 4.dp else 9.dp))
                Text(
                    artistName,
                    color = c.muted,
                    fontSize = if (compact) 12.sp else 13.sp,
                    lineHeight = if (compact) 16.sp else 18.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = if (centeredAlign) TextAlign.Center else TextAlign.Start,
                )
            }
            if (stream.isNotBlank() || quietCaption != null || status.isNotBlank()) {
                if (compact && !centeredAlign && stream.isNotBlank() && (quietCaption != null || status.isNotBlank())) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StreamPill(platform, stream)
                        if (quietCaption != null) {
                            QuietListeningPill(
                                caption = quietCaption,
                                playing = playing,
                                centered = false,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        } else {
                            Text(
                                status,
                                color = c.muted,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                    }
                } else {
                    if (stream.isNotBlank()) {
                        Spacer(Modifier.height(if (compact) 7.dp else 16.dp))
                        StreamPill(platform, stream)
                    }
                    if (quietCaption != null) {
                        Spacer(Modifier.height(if (compact) 7.dp else 14.dp))
                        QuietListeningPill(caption = quietCaption, playing = playing, centered = centeredAlign)
                    } else if (status.isNotBlank()) {
                        Spacer(Modifier.height(if (compact) 7.dp else 14.dp))
                        Text(
                            status,
                            color = c.muted,
                            fontSize = 11.sp,
                            maxLines = if (compact) 1 else 2,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = if (centeredAlign) TextAlign.Center else TextAlign.Start,
                        )
                    }
                }
            }
        } else {
            /* 左对齐，贴住封面的左边线：这块是偏轴的（封面在左、歌词在右），居中会多出一条
               自己的轴线；而且歌名一变长，居中会把参差的边左右推，左对齐只有右端在变。 */
            Text(
                title, color = c.foreground, fontSize = 22.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (artistName != null || stream.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (artistName != null) {
                        Text(
                            artistName, color = c.muted, fontSize = 12.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(Modifier.width(10.dp))
                    }
                    StreamPill(platform, stream)
                }
            }
        }
    }
}

/** Runs on Coil's transformation dispatcher and caches a small, software-rendered backdrop. */
internal object CoverBlur : Transformation {
    override val cacheKey = "prism-cover-blur-64-v1"

    override suspend fun transform(input: Bitmap, size: CoilSize): Bitmap {
        val width = input.width
        val height = input.height
        val pixels = IntArray(width * height)
        val horizontal = IntArray(pixels.size)
        input.getPixels(pixels, 0, width, 0, 0, width, height)
        val radius = 6

        fun blur(source: IntArray, target: IntArray, alongRows: Boolean) {
            val samples = radius * 2 + 1
            for (y in 0 until height) for (x in 0 until width) {
                var alpha = 0
                var red = 0
                var green = 0
                var blue = 0
                for (delta in -radius..radius) {
                    val sx = if (alongRows) (x + delta).coerceIn(0, width - 1) else x
                    val sy = if (alongRows) y else (y + delta).coerceIn(0, height - 1)
                    val pixel = source[sy * width + sx]
                    alpha += pixel ushr 24
                    red += pixel ushr 16 and 255
                    green += pixel ushr 8 and 255
                    blue += pixel and 255
                }
                target[y * width + x] = (alpha / samples shl 24) or (red / samples shl 16) or
                    (green / samples shl 8) or (blue / samples)
            }
        }

        blur(pixels, horizontal, alongRows = true)
        blur(horizontal, pixels, alongRows = false)
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }
}
