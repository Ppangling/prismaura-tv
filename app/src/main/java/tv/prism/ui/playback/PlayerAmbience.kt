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
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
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
import tv.prism.playback.PlaybackPhase
import tv.prism.sources.MusicPlatform
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.CoverArt
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.NowPlayingBars
import tv.prism.ui.widgets.PlatformIcon
import tv.prism.ui.widgets.PrismColors
import tv.prism.ui.widgets.isMonoPalette
import tv.prism.ui.widgets.rememberAmbience
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

private val MONO_COLOR_FILTER: ColorFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })

/* Room-04 directional convergence scrims (matching listen.css .playingSky:after):
   - Dark / Mono: smooth bottom 96% convergence + right-side lyric contrast wash + subtle top bar scrim.
   - Porcelain (isLight): soft translucent porcelain veil + 65% bottom fade for airy clean readability. */
private fun Modifier.playerConvergenceScrim(colors: PrismColors): Modifier = drawWithCache {
    val bg = colors.background
    if (colors.isLight) {
        val bottomFade = Brush.verticalGradient(
            0f to Color.Transparent,
            0.35f to Color.Transparent,
            1f to bg,
        )
        val rightSoft = Brush.horizontalGradient(
            0f to Color.Transparent,
            0.38f to bg.copy(alpha = 0.28f),
            0.82f to bg.copy(alpha = 0.52f),
            1f to bg.copy(alpha = 0.62f),
        )
        val veil = bg.copy(alpha = 0.62f)
        onDrawBehind {
            drawRect(veil)
            drawRect(rightSoft)
            drawRect(bottomFade)
        }
    } else {
        val bottomFade = Brush.verticalGradient(
            0f to Color.Transparent,
            0.46f to Color.Transparent,
            1f to bg.copy(alpha = 0.96f),
        )
        val rightFade = Brush.linearGradient(
            colorStops = arrayOf(
                0f to Color.Transparent,
                0.24f to Color.Transparent,
                0.78f to bg.copy(alpha = 0.54f),
                1f to bg.copy(alpha = 0.72f),
            ),
            start = Offset(0f, 0f),
            end = Offset(size.width, size.height * 0.36f),
        )
        val topFade = Brush.verticalGradient(
            0f to bg.copy(alpha = 0.36f),
            0.24f to Color.Transparent,
        )
        onDrawBehind {
            drawRect(rightFade)
            drawRect(bottomFade)
            drawRect(topFade)
        }
    }
}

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

internal enum class PlayerStatusTone { Quiet, Loading, Alert, Muted }

internal data class PlayerStageStatus(
    val headline: String = "",
    val detail: String = "",
    val accessibilityText: String = "",
    val tone: PlayerStatusTone = PlayerStatusTone.Muted,
) {
    val isQuietBreathing: Boolean get() = tone == PlayerStatusTone.Quiet
    val isPlaybackPriority: Boolean get() = tone == PlayerStatusTone.Alert || tone == PlayerStatusTone.Loading
    val isEmpty: Boolean get() = headline.isBlank() && detail.isBlank()
}

/**
 * Single priority source of truth for the player's auxiliary stage status:
 * 1. Playback failure -> unified alert headline + failure reason (never "静听此刻").
 * 2. Loading/resolving/buffering -> restrained loading message (never "静听此刻").
 * 3. Queue finished -> calm muted notice (never "静听此刻").
 * 4. Paused -> quiet/empty (never misleading "静听此刻").
 * 5. Active normal playback without synced lyrics -> "静听此刻" / "纯音乐 · 静听此刻" or lyric status.
 */
internal fun resolvePlayerStageStatus(
    song: Song?,
    phase: PlaybackPhase,
    playing: Boolean,
    playbackDetail: String,
    lyricPending: Boolean,
    lyricStatus: LyricStatus,
    inTouchMode: Boolean,
    hasOtherSources: Boolean,
    includePlaybackMessages: Boolean = true,
): PlayerStageStatus = when {
    phase == PlaybackPhase.Failed -> {
        if (!includePlaybackMessages) {
            PlayerStageStatus()
        } else {
            val retryPhrase = if (inTouchMode) "点按播放重试" else "按播放重试"
            val headline = "播放失败 · $retryPhrase" + if (hasOtherSources) "，或切换音源" else ""
            PlayerStageStatus(
                headline = headline,
                detail = playbackDetail.trim(),
                accessibilityText = headline,
                tone = PlayerStatusTone.Alert,
            )
        }
    }
    phase.loading -> {
        if (!includePlaybackMessages) {
            PlayerStageStatus()
        } else {
            val loadingText = playbackDetail.trim().ifBlank { phase.message.ifBlank { "正在加载音乐" } }
            PlayerStageStatus(
                headline = loadingText,
                accessibilityText = loadingText,
                tone = PlayerStatusTone.Loading,
            )
        }
    }
    phase == PlaybackPhase.Finished -> {
        if (!includePlaybackMessages) {
            PlayerStageStatus()
        } else {
            val doneText = phase.message.ifBlank { "队列已播完" }
            PlayerStageStatus(headline = doneText, accessibilityText = doneText, tone = PlayerStatusTone.Muted)
        }
    }
    !playing -> PlayerStageStatus()
    lyricPending -> PlayerStageStatus()
    else -> {
        val caption = resolveQuietLyricCaption(song, lyricStatus)
        PlayerStageStatus(
            headline = caption.displayText,
            accessibilityText = caption.accessibilityText,
            tone = if (caption.isQuietBreathing) PlayerStatusTone.Quiet else PlayerStatusTone.Muted,
        )
    }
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
internal fun PlayerStageStatusView(
    status: PlayerStageStatus,
    playing: Boolean,
    centered: Boolean = false,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    if (status.isEmpty) return
    val c = LocalPrismColors.current
    when (status.tone) {
        PlayerStatusTone.Quiet -> {
            QuietListeningPill(
                caption = QuietLyricCaption(
                    displayText = status.headline,
                    accessibilityText = status.accessibilityText.ifBlank { status.headline },
                    isQuietBreathing = true,
                ),
                playing = playing,
                centered = centered,
                modifier = modifier,
            )
        }
        PlayerStatusTone.Alert -> {
            val pillShape = RoundedCornerShape(999.dp)
            val tint = lerp(c.foreground, c.danger, if (c.isLight) .58f else .68f)
            Column(
                modifier = modifier,
                horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start,
                verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 6.dp),
            ) {
                Row(
                    Modifier
                        .clip(pillShape)
                        .background(c.danger.copy(alpha = if (c.isLight) .09f else .12f))
                        .border(0.75.dp, c.danger.copy(alpha = if (c.isLight) .26f else .32f), pillShape)
                        .padding(horizontal = if (compact) 10.dp else 12.dp, vertical = if (compact) 3.5.dp else 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(c.danger))
                    Text(
                        status.headline,
                        color = tint,
                        fontSize = if (compact) 11.5.sp else 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (status.detail.isNotBlank()) {
                    Text(
                        status.detail,
                        color = c.muted,
                        fontSize = if (compact) 11.5.sp else 12.5.sp,
                        lineHeight = if (compact) 15.sp else 17.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = if (centered) TextAlign.Center else TextAlign.Start,
                    )
                }
            }
        }
        PlayerStatusTone.Loading -> {
            Row(
                modifier = modifier,
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Box(Modifier.size(5.5.dp).clip(CircleShape).background(c.accent.copy(alpha = .76f)))
                Text(
                    status.headline,
                    color = c.muted,
                    fontSize = if (compact) 11.5.sp else 12.5.sp,
                    letterSpacing = .5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        PlayerStatusTone.Muted -> {
            Text(
                status.headline,
                color = c.muted,
                fontSize = if (centered) 13.sp else 11.5.sp,
                letterSpacing = if (centered) 1.2.sp else .4.sp,
                maxLines = if (compact) 1 else 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = if (centered) TextAlign.Center else TextAlign.Start,
                modifier = modifier,
            )
        }
    }
}

@Composable
internal fun PlayerBackdrop(song: Song?, centerX: Float, centerY: Float, ambientAlpha: Float = 1f) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val isLight = c.isLight
    val isMono = c.isMonoPalette()
    /* Room-04 播放氛围叠层（对齐 listen.css .playingSky）：
       1. 主题基色 c.background
       2. 封面双色径向柔光（左上主色 + 右上辅色）
       3. 柔和模糊封面底色（仅非 Lite 档，左上径向羽化；白瓷低透明度，静谧黑白纯灰度）
       4. 底部与右侧平滑收敛遮罩，保障歌词与底栏的高可读性。 */
    Box(Modifier.fillMaxSize().background(c.background))
    AuraAmbience(
        song = song,
        centerX = centerX,
        centerY = centerY,
        modifier = Modifier.fillMaxSize().then(
            if (ambientAlpha < .999f) Modifier.graphicsLayer { alpha = ambientAlpha } else Modifier,
        ),
    )
    val artUrl = song?.artwork.orEmpty()
    val showBlurWash = tier != AuraVisualTier.Lite &&
        (artUrl.startsWith("http") || artUrl.startsWith("content"))
    if (showBlurWash) {
        /* 换歌时上一张先留在原地，新图解码完再换上，避免中间闪一帧黑。 */
        var wash by remember { mutableStateOf<Painter?>(null) }
        val context = LocalContext.current
        val backdrop = remember(context, artUrl) {
            ImageRequest.Builder(context).data(artUrl).size(64)
                .allowHardware(false).transformations(CoverBlur).build()
        }
        val blurAlpha = (when {
            isLight -> .20f
            isMono -> .26f
            else -> .46f
        }) * ambientAlpha.coerceIn(0f, 1f)
        AsyncImage(
            model = backdrop,
            contentDescription = null,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    compositingStrategy = CompositingStrategy.Offscreen
                    alpha = blurAlpha
                    scaleX = 1.12f
                    scaleY = 1.12f
                }
                .drawWithContent {
                    drawContent()
                    // Radial feather mask matching listen.css: mask-image radial-gradient(67% 86% at 35% 12%)
                    val maskCx = size.width * 0.35f
                    val maskCy = size.height * 0.14f
                    val maskR = maxOf(size.width * 0.72f, size.height * 0.90f)
                    drawRect(
                        brush = Brush.radialGradient(
                            0f to Color.Black,
                            0.12f to Color.Black,
                            0.97f to Color.Transparent,
                            1f to Color.Transparent,
                            center = Offset(maskCx, maskCy),
                            radius = maskR,
                        ),
                        blendMode = BlendMode.DstIn,
                    )
                },
            contentScale = ContentScale.Crop,
            colorFilter = if (isMono) MONO_COLOR_FILTER else null,
            placeholder = wash,
            onSuccess = { wash = it.painter },
        )
    }
    if (tier != AuraVisualTier.Lite) {
        Spacer(Modifier.fillMaxSize().playerConvergenceScrim(c))
    }
}

@Composable
private fun AuraAmbience(song: Song?, centerX: Float, centerY: Float, modifier: Modifier = Modifier) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val motion = LocalAuraMotion.current
    val isLight = c.isLight
    val isMono = c.isMonoPalette()
    if (tier == AuraVisualTier.Lite) {
        // Pure lightweight tint wash with zero bitmap sampling or heavy offscreen compositing.
        val tint = if (isMono) Color(0xFF28282C) else c.glow
        Spacer(modifier.drawWithCache {
            val wash = Brush.radialGradient(
                0f to tint.copy(alpha = if (isLight) .09f else .14f),
                0.7f to tint.copy(alpha = if (isLight) .03f else .05f),
                1f to Color.Transparent,
                center = Offset(size.width * 0.24f, size.height * 0.28f),
                radius = maxOf(size.width, size.height) * 0.72f,
            )
            onDrawBehind { drawRect(wash) }
        })
        return
    }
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

    val primaryTarget = remember(stops, c, isLight, isMono) {
        when {
            isMono -> Color(0xFF424246)
            else -> {
                val sample = stops.getOrNull(0) ?: lerp(c.accent, c.glow, .45f)
                if (isLight) lerp(sample, c.background, .34f)
                else vivid(liftTo(dimTo(sample, .32f), .16f), 1.24f)
            }
        }
    }
    val secondaryTarget = remember(stops, c, isLight, isMono) {
        when {
            isMono -> Color(0xFF26262A)
            else -> {
                val sample = stops.getOrNull(1) ?: stops.getOrNull(0) ?: c.glow
                if (isLight) lerp(sample, c.background, .44f)
                else vivid(liftTo(dimTo(sample, .24f), .10f), 1.16f)
            }
        }
    }
    val animMs = if (motion) 1200 else 0
    val toneA by animateColorAsState(primaryTarget, tween(animMs, easing = FastOutSlowInEasing), label = "ambience toneA")
    val toneB by animateColorAsState(secondaryTarget, tween(animMs, easing = FastOutSlowInEasing), label = "ambience toneB")
    Spacer(modifier.graphicsLayer().drawWithCache {
        val w = size.width.coerceAtLeast(1f)
        val h = size.height.coerceAtLeast(1f)
        val baseRadius = maxOf(w, h).coerceAtLeast(1f)
        val alphaA = when {
            isLight -> .34f
            isMono -> .30f
            else -> .62f
        }
        val alphaB = when {
            isLight -> .24f
            isMono -> .24f
            else -> .56f
        }
        fun ellipticalFalloff(color: Color, peak: Float, tailStop: Float): List<Pair<Float, Color>> =
            List(8) { idx ->
                val f = idx / 7f
                val stop = f * tailStop
                val a = if (idx == 7) 0f else peak * exp(-2.9f * f * f)
                stop to color.copy(alpha = a.coerceIn(0f, 1f))
            } + (1f to Color.Transparent)

        val leftCx = w * centerX.coerceIn(0.18f, 0.42f)
        val leftCy = h * centerY.coerceIn(0.24f, 0.42f)
        val leftBrush = Brush.radialGradient(
            colorStops = ellipticalFalloff(toneA, alphaA, 0.91f).toTypedArray(),
            center = Offset(leftCx, leftCy),
            radius = baseRadius,
        )
        val rightCx = w * 0.92f
        val rightCy = h * 0.10f
        val rightBrush = Brush.radialGradient(
            colorStops = ellipticalFalloff(toneB, alphaB, 0.98f).toTypedArray(),
            center = Offset(rightCx, rightCy),
            radius = baseRadius,
        )
        val leftScaleX = (w * 0.58f) / baseRadius
        val leftScaleY = (h * 0.98f) / baseRadius
        val rightScaleX = (w * 0.76f) / baseRadius
        val rightScaleY = (h * 0.98f) / baseRadius
        onDrawBehind {
            scale(scaleX = rightScaleX, scaleY = rightScaleY, pivot = Offset(rightCx, rightCy)) {
                drawCircle(rightBrush, radius = baseRadius, center = Offset(rightCx, rightCy))
            }
            scale(scaleX = leftScaleX, scaleY = leftScaleY, pivot = Offset(leftCx, leftCy)) {
                drawCircle(leftBrush, radius = baseRadius, center = Offset(leftCx, leftCy))
            }
        }
    })
}

@Composable
internal fun CoverPlate(song: Song?, modifier: Modifier = Modifier) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val motion = LocalAuraMotion.current
    val isLight = c.isLight
    val cornerDp = 14.dp
    val shape = RoundedCornerShape(cornerDp)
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
    /* Room-04 专辑封套：径向高斯扩散柔光投影 + 极细顶部内高光边，彻底消除白瓷下的硬边双层灰底板。 */
    val dropShadowModifier = if (tier != AuraVisualTier.Lite) {
        Modifier.drawWithCache {
            val dim = size.minDimension.coerceAtLeast(1f)
            val tint = if (isLight) Color(0xFF1E1914) else Color.Black
            val ambientPeak = if (isLight) .17f else .42f
            val contactPeak = if (isLight) .085f else .22f
            fun gaussianStops(peak: Float): Array<Pair<Float, Color>> = Array(9) { idx ->
                val t = idx / 8f
                val tail = exp(-3.1f)
                val g = if (idx == 8) 0f else ((exp(-3.1f * t * t) - tail) / (1f - tail)).coerceIn(0f, 1f)
                t to tint.copy(alpha = (peak * g).coerceIn(0f, 1f))
            }
            val ambientCenter = Offset(size.width * .5f, size.height * (if (isLight) .57f else .56f))
            val ambientRadius = dim * (if (isLight) .74f else .70f)
            val ambientBrush = Brush.radialGradient(
                colorStops = gaussianStops(ambientPeak),
                center = ambientCenter,
                radius = ambientRadius,
            )
            val contactCenter = Offset(size.width * .5f, size.height * .95f)
            val contactRadius = dim * .54f
            val contactBrush = Brush.radialGradient(
                colorStops = gaussianStops(contactPeak),
                center = contactCenter,
                radius = contactRadius,
            )
            onDrawBehind {
                scale(scaleX = 1.04f, scaleY = 1.0f, pivot = ambientCenter) {
                    drawCircle(ambientBrush, radius = ambientRadius, center = ambientCenter)
                }
                scale(scaleX = 1.0f, scaleY = .24f, pivot = contactCenter) {
                    drawCircle(contactBrush, radius = contactRadius, center = contactCenter)
                }
            }
        }
    } else Modifier
    val innerSheenModifier = if (tier != AuraVisualTier.Lite) {
        Modifier.drawWithContent {
            drawContent()
            val stroke = 0.85.dp.toPx()
            val inset = stroke / 2f
            val cornerPx = cornerDp.toPx()
            drawRoundRect(
                brush = Brush.verticalGradient(
                    0f to Color.White.copy(alpha = if (isLight) .44f else .22f),
                    0.26f to Color.White.copy(alpha = if (isLight) .10f else .04f),
                    1f to if (isLight) Color(0x12201F23) else Color.Transparent,
                ),
                topLeft = Offset(inset, inset),
                size = Size(size.width - stroke, size.height - stroke),
                cornerRadius = CornerRadius(cornerPx),
                style = Stroke(stroke),
            )
        }
    } else {
        Modifier.border(0.75.dp, c.line, shape)
    }
    Box(
        modifier
            .then(dropShadowModifier)
            .graphicsLayer {
                val p = swap.value
                alpha = .45f + .55f * p
                val s = .975f + .025f * p
                scaleX = s
                scaleY = s
            }
            .clip(shape)
            .then(innerSheenModifier),
    ) {
        CoverArt(song, Modifier.fillMaxSize(), cornerDp, sampleSize = 1080)
    }
}

/* Quiet metadata badge used only on cover-only stacked views when stream bitrate is displayed. */
@Composable
private fun StreamPill(platform: MusicPlatform?, text: String, modifier: Modifier = Modifier) {
    val c = LocalPrismColors.current
    Row(
        modifier
            .widthIn(max = 124.dp)
            .clip(RoundedCornerShape(50))
            .background(c.lift)
            .padding(horizontal = 9.dp, vertical = 2.5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (platform != null) {
            PlatformIcon(platform, Modifier.size(12.dp))
            Spacer(Modifier.width(5.dp))
        }
        Text(text, color = c.muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PlayerArtistSourceLine(
    artistName: String?,
    sourceLabel: String,
    centered: Boolean,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val cleanArtist = artistName?.trim().orEmpty()
    val cleanSource = sourceLabel.trim()
    if (cleanArtist.isEmpty() && cleanSource.isEmpty()) return
    val artistSp = if (compact) 12.5.sp else 14.5.sp
    val sourceSp = if (compact) 11.sp else 12.5.sp
    Row(
        modifier = modifier,
        horizontalArrangement = if (centered) Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally) else Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (cleanArtist.isNotEmpty()) {
            Text(
                text = cleanArtist,
                color = c.foreground.copy(alpha = .88f),
                fontSize = artistSp,
                lineHeight = artistSp * 1.32f,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
        if (cleanArtist.isNotEmpty() && cleanSource.isNotEmpty()) {
            Text(
                text = "·",
                color = c.muted.copy(alpha = .68f),
                fontSize = artistSp,
                maxLines = 1,
            )
        }
        if (cleanSource.isNotEmpty()) {
            Text(
                text = cleanSource,
                color = c.muted.copy(alpha = .90f),
                fontSize = sourceSp,
                lineHeight = sourceSp * 1.32f,
                letterSpacing = 0.2.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/* stacked = centerpiece cover-first lockup (no right lyric column, or portrait preview);
   inline = left-aligned lockup beneath/beside the cover in split landscape stages. */
@Composable
internal fun IdentityText(
    title: String, artistName: String?, stream: String,
    platform: MusicPlatform?, status: String, stacked: Boolean,
    textAlpha: () -> Float, modifier: Modifier = Modifier,
    stageStatus: PlayerStageStatus? = null,
    playing: Boolean = false,
    compact: Boolean = false,
    centeredAlign: Boolean = false,
    sourceLabel: String = "",
    showStreamBadge: Boolean = true,
) {
    val c = LocalPrismColors.current
    val resolvedSource = sourceLabel.ifBlank { if (!showStreamBadge) stream else "" }
    val activeStatus = stageStatus?.takeUnless { it.isEmpty }
    Column(
        modifier.graphicsLayer { alpha = textAlpha() },
        horizontalAlignment = if (centeredAlign) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        if (stacked) {
            Text(
                title,
                color = c.foreground,
                fontSize = if (compact) 20.sp else 26.sp,
                lineHeight = if (compact) 25.sp else 32.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.4).sp,
                maxLines = if (compact && !centeredAlign) 1 else 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = if (centeredAlign) TextAlign.Center else TextAlign.Start,
            )
            if (artistName != null || resolvedSource.isNotBlank()) {
                Spacer(Modifier.height(if (compact) 4.dp else 8.dp))
                PlayerArtistSourceLine(
                    artistName = artistName,
                    sourceLabel = resolvedSource,
                    centered = centeredAlign,
                    compact = compact,
                )
            }
            val displayStream = stream.takeIf { showStreamBadge && it.isNotBlank() && it != resolvedSource }.orEmpty()
            val canInlineWithStream = compact && !centeredAlign && displayStream.isNotBlank() &&
                ((activeStatus != null && activeStatus.tone != PlayerStatusTone.Alert && activeStatus.detail.isBlank()) ||
                    (activeStatus == null && status.isNotBlank()))
            if (displayStream.isNotBlank() || activeStatus != null || status.isNotBlank()) {
                if (canInlineWithStream) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StreamPill(platform, displayStream)
                        if (activeStatus != null) {
                            PlayerStageStatusView(
                                status = activeStatus,
                                playing = playing,
                                centered = false,
                                compact = true,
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
                    if (displayStream.isNotBlank()) {
                        Spacer(Modifier.height(if (compact) 7.dp else 14.dp))
                        StreamPill(platform, displayStream)
                    }
                    if (activeStatus != null) {
                        Spacer(Modifier.height(if (compact) 7.dp else 12.dp))
                        PlayerStageStatusView(
                            status = activeStatus,
                            playing = playing,
                            centered = centeredAlign,
                            compact = compact,
                        )
                    } else if (status.isNotBlank()) {
                        Spacer(Modifier.height(if (compact) 7.dp else 12.dp))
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
            /* 左对齐，贴住封面的左边线：歌名醒目克制字间距，下方单行「歌手 · 音源」（对齐 play4.png / p5.png / car5.png）。 */
            Text(
                title,
                color = c.foreground,
                fontSize = if (compact) 19.sp else 24.sp,
                lineHeight = if (compact) 24.sp else 30.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.45).sp,
                maxLines = if (compact) 2 else 1,
                overflow = TextOverflow.Ellipsis,
            )
            val inlineMetaSource = sourceLabel.ifBlank { stream }
            if (artistName != null || inlineMetaSource.isNotBlank()) {
                Spacer(Modifier.height(if (compact) 5.dp else 6.dp))
                PlayerArtistSourceLine(
                    artistName = artistName,
                    sourceLabel = inlineMetaSource,
                    centered = false,
                    compact = compact,
                )
            }
            if (activeStatus != null && activeStatus.tone == PlayerStatusTone.Alert && activeStatus.detail.isNotBlank()) {
                Spacer(Modifier.height(if (compact) 4.dp else 6.dp))
                Text(
                    activeStatus.detail,
                    color = c.muted,
                    fontSize = if (compact) 11.sp else 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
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
