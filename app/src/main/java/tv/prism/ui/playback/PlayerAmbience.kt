package tv.prism.ui.playback

import android.graphics.Bitmap
import android.os.Build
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
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Size as CoilSize
import coil.transform.Transformation
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import tv.prism.library.Song
import tv.prism.lyrics.LyricStatus
import tv.prism.playback.PlaybackPhase
import tv.prism.playback.effectivePlaybackArtwork
import tv.prism.playback.fallbackPlaybackArtwork
import tv.prism.sources.MusicPlatform
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.MusicArtwork
import tv.prism.ui.widgets.SongVinylDisc
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.NowPlayingBars
import tv.prism.ui.widgets.PlatformIcon
import tv.prism.ui.widgets.PrismColors
import tv.prism.ui.widgets.PrismPrimaryFirstRow
import tv.prism.ui.widgets.calibrateAmbienceColor
import tv.prism.ui.widgets.decorativeMotionFps
import tv.prism.ui.widgets.headlineVisualUnits
import tv.prism.ui.widgets.isMonoPalette
import tv.prism.ui.widgets.rememberAmbience
import tv.prism.ui.widgets.rememberAuraFrameTimeMs
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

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
    val accessibilityText: String = "",
    val tone: PlayerStatusTone = PlayerStatusTone.Muted,
) {
    val isQuietBreathing: Boolean get() = tone == PlayerStatusTone.Quiet
    val isPlaybackPriority: Boolean get() = tone == PlayerStatusTone.Alert || tone == PlayerStatusTone.Loading
    val isEmpty: Boolean get() = headline.isBlank()
}

internal fun formatPlaybackFailureReason(playbackDetail: String): String =
    when (val detail = playbackDetail.trim()) {
        "" -> "播放失败"
        "当前音源暂无可用播放地址" -> "当前音源无法播放"
        else -> detail
    }

internal fun playerAlertTextColor(c: PrismColors): Color =
    if (c.isMonoPalette()) c.muted else lerp(c.muted, c.danger, if (c.isLight) .46f else .42f)

/**
 * Single priority source of truth for the player's auxiliary stage status:
 * 1. Playback failure -> concise low-saturation plain-text reason (never "静听此刻").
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
    includePlaybackMessages: Boolean = true,
): PlayerStageStatus = when {
    phase == PlaybackPhase.Failed -> {
        if (!includePlaybackMessages) {
            PlayerStageStatus()
        } else {
            val reason = formatPlaybackFailureReason(playbackDetail)
            val a11y = if (reason.contains("失败")) reason else "播放失败，$reason"
            PlayerStageStatus(
                headline = reason,
                accessibilityText = a11y,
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
 * Radial gradient shaders are cached once per size/palette in [drawWithCache]; breathing modulation
 * runs purely via outer [graphicsLayer] (API 29+) so Canvas `drawCircle` never retessellates per frame
 * and Android 9 (API 28) stays completely static with zero `TessellationCache` churn.
 */
@Composable
internal fun QuietBreathingAura(
    song: Song?,
    active: Boolean,
    intensity: Float = 1f,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    if (c.isMonoPalette()) return
    val tier = LocalAuraVisualTier.current
    val motion = LocalAuraMotion.current
    val isLight = c.isLight
    val allowHardwareMotion = Build.VERSION.SDK_INT >= 29
    val raw = rememberAmbience(song)
    val artwork = effectivePlaybackArtwork(song)
    val latestArtwork by rememberUpdatedState(artwork)
    val latestRaw by rememberUpdatedState(raw)
    var settled by remember { mutableStateOf("" to emptyList<Int>()) }
    LaunchedEffect(artwork) {
        if (artwork.isBlank()) {
            settled = "" to emptyList()
            return@LaunchedEffect
        }
        val initial = latestRaw
        if (initial.isNotEmpty()) {
            if (isActive && latestArtwork == artwork) settled = artwork to initial
            return@LaunchedEffect
        }
        delay(600L)
        if (isActive && latestArtwork == artwork && latestRaw.isEmpty()) {
            settled = artwork to emptyList()
        }
    }
    LaunchedEffect(artwork, raw) {
        if (artwork.isNotBlank() && raw.isNotEmpty() && isActive && latestArtwork == artwork) {
            settled = artwork to raw
        }
    }
    val ambience = when {
        artwork.isBlank() -> emptyList()
        raw.isNotEmpty() -> raw
        else -> settled.second
    }
    val primaryTarget = remember(ambience, c, isLight) {
        val sample = ambience.firstOrNull()?.let(::Color) ?: c.accent
        calibrateAmbienceColor(sample, isLight)
    }
    val secondaryTarget = remember(ambience, c, isLight) {
        val sample = ambience.getOrNull(1)?.let(::Color) ?: ambience.firstOrNull()?.let(::Color) ?: c.glow
        calibrateAmbienceColor(sample, isLight)
    }
    val colorAnimMs = if (motion && tier != AuraVisualTier.Lite && allowHardwareMotion) 750 else 0
    val primaryColor by animateColorAsState(
        primaryTarget,
        tween(colorAnimMs, easing = FastOutSlowInEasing),
        label = "quiet aura primary",
    )
    val secondaryColor by animateColorAsState(
        secondaryTarget,
        tween(colorAnimMs, easing = FastOutSlowInEasing),
        label = "quiet aura secondary",
    )
    val breathing = active && motion && tier != AuraVisualTier.Lite && allowHardwareMotion && intensity > 0.01f
    val currentBreathing = rememberUpdatedState(breathing)
    val currentIntensity = rememberUpdatedState(intensity)
    val frameTime = rememberAuraFrameTimeMs(active = breathing, targetFps = decorativeMotionFps(tier))
    Spacer(
        modifier
            .graphicsLayer {
                val curIntensity = currentIntensity.value
                if (curIntensity <= 0.005f) {
                    alpha = 0f
                    scaleX = 1f
                    scaleY = 1f
                } else {
                    val pulse = if (currentBreathing.value) {
                        sin(((frameTime.value % 7_800L) / 1_000f) * (2f * PI.toFloat() / 7.8f))
                    } else 0f
                    alpha = (curIntensity * (1f + .09f * pulse)).coerceIn(0f, 1f)
                    val s = 1f + .035f * pulse
                    scaleX = s
                    scaleY = s
                }
            }
            .drawWithCache {
                val baseRadius = (size.minDimension * .46f).coerceAtLeast(1f)
                val innerRadius = (baseRadius * .66f).coerceAtLeast(1f)
                val peakOuter = if (isLight) .11f else .22f
                val peakInner = if (isLight) .09f else .18f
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
                    drawCircle(outerBrush, radius = baseRadius, center = center)
                    drawCircle(innerBrush, radius = innerRadius, center = center)
                }
            },
    )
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
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Medium,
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
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Medium,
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
            val reasonText = status.headline
            if (reasonText.isBlank()) return
            Text(
                text = reasonText,
                color = playerAlertTextColor(c),
                fontSize = if (compact) 11.5.sp else 13.sp,
                lineHeight = if (compact) 15.5.sp else 18.sp,
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = if (centered) TextAlign.Center else TextAlign.Start,
                modifier = modifier.semantics {
                    if (status.accessibilityText.isNotBlank()) {
                        contentDescription = status.accessibilityText
                    }
                },
            )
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
                    fontFamily = FontFamily.SansSerif,
                    fontWeight = FontWeight.Medium,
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
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Medium,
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
    /* Room 06.3 restrained playback backdrop:
       1. Clean theme base c.background (#151415 dark charcoal / #F6F3EE porcelain / #101112 mono)
       2. Calibrated local cover ambience wash (dark alpha ~0.22, light ~0.11, mono = 0)
       3. Subtle feathered cover texture behind the artwork (non-Lite, non-Mono only; radial mask baked into 64px bitmap)
       4. Smooth bottom/right convergence scrim guaranteeing crisp lyric & chrome readability. */
    if (isMono) {
        Box(Modifier.fillMaxSize().background(c.background))
        return
    }
    if (tier == AuraVisualTier.Lite || Build.VERSION.SDK_INT < 29) {
        Box(Modifier.fillMaxSize().background(c.background))
        AuraAmbience(
            song = song,
            centerX = centerX,
            centerY = centerY,
            modifier = Modifier.fillMaxSize().then(
                if (ambientAlpha < .999f) Modifier.graphicsLayer { alpha = ambientAlpha } else Modifier,
            ),
        )
        if (tier != AuraVisualTier.Lite) {
            Spacer(Modifier.fillMaxSize().playerConvergenceScrim(c))
        }
        return
    }
    val viewport = LocalPrismViewport.current
    val aspectTenths = ((viewport.windowWidth.value / viewport.windowHeight.value.coerceAtLeast(1f))
        .coerceIn(0.4f, 3.5f) * 10f).roundToInt()
    val primaryArtUrl = effectivePlaybackArtwork(song)
    val fallbackArtUrl = fallbackPlaybackArtwork(song)
    var primaryBlurFailed by remember(primaryArtUrl) { mutableStateOf(false) }
    val hasPrimaryBlur = primaryArtUrl.startsWith("http") || primaryArtUrl.startsWith("content")
    val hasFallbackBlur = (fallbackArtUrl.startsWith("http") || fallbackArtUrl.startsWith("content")) &&
        fallbackArtUrl != primaryArtUrl
    val useFallbackBlur = (!hasPrimaryBlur || primaryBlurFailed) && hasFallbackBlur
    val artUrl = when {
        useFallbackBlur -> fallbackArtUrl
        hasPrimaryBlur -> primaryArtUrl
        else -> ""
    }
    // Cache the static backdrop stack (base + AuraAmbience + pre-masked 64px blur + convergence scrim)
    // in a single hardware Offscreen layer so 60fps foreground lyrics/controls blit one cached texture
    // instead of re-rasterizing 5+ fullscreen gradient passes every frame.
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen },
    ) {
        Box(Modifier.fillMaxSize().background(c.background))
        AuraAmbience(
            song = song,
            centerX = centerX,
            centerY = centerY,
            modifier = Modifier.fillMaxSize().then(
                if (ambientAlpha < .999f) Modifier.graphicsLayer { alpha = ambientAlpha } else Modifier,
            ),
        )
        if (artUrl.isNotEmpty()) {
            /* 换歌时上一张先留在原地，新图解码完再换上，避免中间闪一帧黑；径向透明遮罩按屏幕宽高比烘焙进 64px 位图。 */
            var wash by remember { mutableStateOf<Painter?>(null) }
            val latestArtUrl by rememberUpdatedState(artUrl)
            val context = LocalContext.current
            val backdrop = remember(context, artUrl, aspectTenths) {
                ImageRequest.Builder(context).data(artUrl).size(64)
                    .allowHardware(false).transformations(CoverBlur(aspectTenths)).build()
            }
            val blurAlpha = (if (isLight) .08f else .14f) * ambientAlpha.coerceIn(0f, 1f)
            AsyncImage(
                model = backdrop,
                contentDescription = null,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = blurAlpha
                        scaleX = 1.10f
                        scaleY = 1.10f
                    },
                contentScale = ContentScale.FillBounds,
                placeholder = wash,
                onSuccess = {
                    if (!useFallbackBlur) primaryBlurFailed = false
                    if (latestArtUrl == artUrl) wash = it.painter
                },
                onError = {
                    if (!useFallbackBlur && latestArtUrl == artUrl) primaryBlurFailed = true
                },
            )
        }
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
    if (isMono) return
    if (tier == AuraVisualTier.Lite) {
        // Pure lightweight tint wash with zero bitmap sampling or heavy offscreen compositing.
        val tint = calibrateAmbienceColor(c.glow, isLight)
        Spacer(modifier.drawWithCache {
            val wash = Brush.radialGradient(
                0f to tint.copy(alpha = if (isLight) .09f else .15f),
                0.7f to tint.copy(alpha = if (isLight) .03f else .05f),
                1f to Color.Transparent,
                center = Offset(size.width * 0.24f, size.height * 0.28f),
                radius = maxOf(size.width, size.height) * 0.58f,
            )
            onDrawBehind { drawRect(wash) }
        })
        return
    }
    val raw = rememberAmbience(song)
    val artwork = effectivePlaybackArtwork(song)
    val latestArtwork by rememberUpdatedState(artwork)
    val latestRaw by rememberUpdatedState(raw)
    var settled by remember { mutableStateOf("" to emptyList<Color>()) }
    LaunchedEffect(artwork) {
        if (artwork.isBlank()) {
            settled = "" to emptyList()
            return@LaunchedEffect
        }
        val initial = latestRaw
        if (initial.isNotEmpty()) {
            if (isActive && latestArtwork == artwork) {
                settled = artwork to initial.map(::Color)
            }
            return@LaunchedEffect
        }
        // Hold previous cover tint briefly while the new track's palette extracts; fall back cleanly on timeout.
        delay(600L)
        if (isActive && latestArtwork == artwork && latestRaw.isEmpty()) {
            settled = artwork to emptyList()
        }
    }
    LaunchedEffect(artwork, raw) {
        if (artwork.isNotBlank() && raw.isNotEmpty() && isActive && latestArtwork == artwork) {
            settled = artwork to raw.map(::Color)
        }
    }
    val stops = when {
        artwork.isBlank() -> emptyList()
        raw.isNotEmpty() -> raw.map(::Color)
        else -> settled.second
    }

    val primaryTarget = remember(stops, c, isLight) {
        val sample = stops.getOrNull(0) ?: lerp(c.accent, c.glow, .45f)
        calibrateAmbienceColor(sample, isLight)
    }
    val secondaryTarget = remember(stops, c, isLight) {
        val sample = stops.getOrNull(1) ?: stops.getOrNull(0) ?: c.glow
        calibrateAmbienceColor(sample, isLight)
    }
    // API 29+ smoothly glides ambient wash over 750ms; API < 29 snaps at 0ms to avoid thrashing the 1 MB GradientCache.
    val animMs = if (motion && Build.VERSION.SDK_INT >= 29) 750 else 0
    val toneA by animateColorAsState(primaryTarget, tween(animMs, easing = FastOutSlowInEasing), label = "ambience toneA")
    val toneB by animateColorAsState(secondaryTarget, tween(animMs, easing = FastOutSlowInEasing), label = "ambience toneB")
    Spacer(modifier.graphicsLayer().drawWithCache {
        val w = size.width.coerceAtLeast(1f)
        val h = size.height.coerceAtLeast(1f)
        val baseRadius = maxOf(w, h).coerceAtLeast(1f)
        val alphaA = if (isLight) .11f else .22f
        val alphaB = if (isLight) .08f else .14f
        fun ellipticalFalloff(color: Color, peak: Float, tailStop: Float): List<Pair<Float, Color>> =
            List(8) { idx ->
                val f = idx / 7f
                val stop = f * tailStop
                val a = if (idx == 7) 0f else peak * exp(-3.2f * f * f)
                stop to color.copy(alpha = a.coerceIn(0f, 1f))
            } + (1f to Color.Transparent)

        val leftCx = w * centerX.coerceIn(0.18f, 0.40f)
        val leftCy = h * centerY.coerceIn(0.24f, 0.42f)
        val leftBrush = Brush.radialGradient(
            colorStops = ellipticalFalloff(toneA, alphaA, 0.88f).toTypedArray(),
            center = Offset(leftCx, leftCy),
            radius = baseRadius,
        )
        val rightCx = w * 0.88f
        val rightCy = h * 0.14f
        val rightBrush = Brush.radialGradient(
            colorStops = ellipticalFalloff(toneB, alphaB, 0.92f).toTypedArray(),
            center = Offset(rightCx, rightCy),
            radius = baseRadius,
        )
        val leftScaleX = (w * 0.48f) / baseRadius
        val leftScaleY = (h * 0.78f) / baseRadius
        val rightScaleX = (w * 0.52f) / baseRadius
        val rightScaleY = (h * 0.68f) / baseRadius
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
internal fun CoverPlate(
    song: Song?,
    modifier: Modifier = Modifier,
    animateSwap: Boolean = true,
) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val motion = LocalAuraMotion.current
    val isLight = c.isLight
    val cornerDp = 14.dp
    val shape = RoundedCornerShape(cornerDp)
    var lastKey by remember { mutableStateOf(song?.key) }
    val swap = remember { Animatable(1f) }
    LaunchedEffect(song?.key, animateSwap) {
        val currentKey = song?.key
        if (!animateSwap) {
            lastKey = currentKey
            swap.snapTo(1f)
            return@LaunchedEffect
        }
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
    /* Restrained album sleeve grounding shadow + subtle inner hairline rim (`c.rim`). */
    val dropShadowModifier = if (tier != AuraVisualTier.Lite) {
        Modifier.drawWithCache {
            val dim = size.minDimension.coerceAtLeast(1f)
            val tint = if (isLight) Color(0xFF1E1914) else Color.Black
            val ambientPeak = if (isLight) .11f else .26f
            val contactPeak = if (isLight) .055f else .13f
            fun gaussianStops(peak: Float): Array<Pair<Float, Color>> = Array(9) { idx ->
                val t = idx / 8f
                val tail = exp(-3.2f)
                val g = if (idx == 8) 0f else ((exp(-3.2f * t * t) - tail) / (1f - tail)).coerceIn(0f, 1f)
                t to tint.copy(alpha = (peak * g).coerceIn(0f, 1f))
            }
            val ambientCenter = Offset(size.width * .5f, size.height * (if (isLight) .56f else .55f))
            val ambientRadius = dim * (if (isLight) .68f else .64f)
            val ambientBrush = Brush.radialGradient(
                colorStops = gaussianStops(ambientPeak),
                center = ambientCenter,
                radius = ambientRadius,
            )
            val contactCenter = Offset(size.width * .5f, size.height * .95f)
            val contactRadius = dim * .50f
            val contactBrush = Brush.radialGradient(
                colorStops = gaussianStops(contactPeak),
                center = contactCenter,
                radius = contactRadius,
            )
            onDrawBehind {
                scale(scaleX = 1.03f, scaleY = 1.0f, pivot = ambientCenter) {
                    drawCircle(ambientBrush, radius = ambientRadius, center = ambientCenter)
                }
                scale(scaleX = 1.0f, scaleY = .22f, pivot = contactCenter) {
                    drawCircle(contactBrush, radius = contactRadius, center = contactCenter)
                }
            }
        }
    } else Modifier
    val innerSheenModifier = Modifier.drawWithContent {
        drawContent()
        val stroke = 0.85.dp.toPx()
        val inset = stroke / 2f
        val cornerPx = cornerDp.toPx()
        drawRoundRect(
            color = c.rim,
            topLeft = Offset(inset, inset),
            size = Size(size.width - stroke, size.height - stroke),
            cornerRadius = CornerRadius(cornerPx),
            style = Stroke(stroke),
        )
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
            },
    ) {
        MusicArtwork(
            title = song?.title.orEmpty(),
            artwork = effectivePlaybackArtwork(song),
            modifier = Modifier.fillMaxSize().clip(shape).then(innerSheenModifier),
            sampleSize = 1080,
            fallbackArtwork = fallbackPlaybackArtwork(song),
        ) {
            SongVinylDisc(song?.key, song?.title.orEmpty(), Modifier.fillMaxSize())
        }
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
        Text(text, color = c.muted, fontSize = 11.sp, fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PlayerArtistSourceLine(
    artistName: String?,
    sourceLabel: String,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val cleanArtist = artistName?.trim().orEmpty()
    val cleanSource = sourceLabel.trim()
    if (cleanArtist.isEmpty() && cleanSource.isEmpty()) return
    val artistSp = if (compact) 12.5.sp else 14.5.sp
    val sourceSp = if (compact) 11.sp else 12.5.sp
    val sourceOnly = cleanArtist.isEmpty()
    val primarySize = if (sourceOnly) sourceSp else artistSp
    PrismPrimaryFirstRow(
        modifier = modifier,
        fillMaxWidth = false,
        gap = 7.dp,
        primary = {
            Text(
                text = cleanArtist.ifEmpty { cleanSource },
                color = if (sourceOnly) c.muted.copy(alpha = .90f) else c.foreground.copy(alpha = .88f),
                fontSize = primarySize,
                lineHeight = primarySize * 1.32f,
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        separator = { Text("·", color = c.muted.copy(alpha = .68f), fontSize = artistSp, maxLines = 1) },
        secondary = if (sourceOnly || cleanSource.isEmpty()) null else {
            {
                Text(
                    text = cleanSource,
                    color = c.muted.copy(alpha = .90f),
                    fontSize = sourceSp,
                    lineHeight = sourceSp * 1.32f,
                    fontFamily = FontFamily.SansSerif,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 0.2.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
    )
}

internal data class PlayerTitleTypography(val fontSize: TextUnit, val lineHeight: TextUnit, val maxLines: Int)

internal fun resolvePlayerTitleTypography(
    title: String,
    stacked: Boolean,
    compact: Boolean,
    maxLinesOverride: Int? = null,
    compactAlert: Boolean = false,
): PlayerTitleTypography {
    val units = headlineVisualUnits(title)
    return when {
        stacked && compact -> {
            val (sz, lh) = if (units > 24) 17.sp to 22.sp else 19.sp to 24.sp
            PlayerTitleTypography(sz, lh, maxLinesOverride ?: 2)
        }
        stacked -> {
            val (sz, lh) = when {
                units > 44 -> 19.sp to 25.sp
                units > 24 -> 22.sp to 28.sp
                else -> 26.sp to 32.sp
            }
            PlayerTitleTypography(sz, lh, maxLinesOverride ?: 4)
        }
        compact -> {
            val (sz, lh) = if (units > 18) 16.sp to 20.sp else 18.sp to 22.sp
            PlayerTitleTypography(sz, lh, maxLinesOverride ?: if (compactAlert) 1 else 2)
        }
        else -> {
            val (sz, lh) = when {
                units > 34 -> 17.5.sp to 22.sp
                units > 18 -> 20.sp to 25.sp
                else -> 24.sp to 30.sp
            }
            PlayerTitleTypography(sz, lh, maxLinesOverride ?: 2)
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
    maxTitleLines: Int? = null,
    trackKey: String? = null,
    motion: Boolean = LocalAuraMotion.current,
) {
    val c = LocalPrismColors.current
    val resolvedSource = sourceLabel.ifBlank { if (!showStreamBadge) stream else "" }
    val activeStatus = stageStatus?.takeUnless { it.isEmpty }
    val isAlertStatus = activeStatus?.tone == PlayerStatusTone.Alert
    Column(
        modifier.graphicsLayer { alpha = textAlpha() },
        horizontalAlignment = if (centeredAlign) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        if (stacked) {
            AnimatedTrackTitle(
                trackKey = trackKey,
                title = title,
                motion = motion,
                contentAlignment = if (centeredAlign) Alignment.Center else Alignment.CenterStart,
            ) { animatedTitle ->
                val titleTypo = remember(animatedTitle, compact, maxTitleLines) {
                    resolvePlayerTitleTypography(
                        title = animatedTitle,
                        stacked = true,
                        compact = compact,
                        maxLinesOverride = maxTitleLines,
                    )
                }
                Text(
                    animatedTitle,
                    color = c.foreground,
                    fontSize = titleTypo.fontSize,
                    lineHeight = titleTypo.lineHeight,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.4).sp,
                    maxLines = titleTypo.maxLines,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = if (centeredAlign) TextAlign.Center else TextAlign.Start,
                )
            }
            if (artistName != null || resolvedSource.isNotBlank()) {
                Spacer(Modifier.height(if (compact) 4.dp else 8.dp))
                PlayerArtistSourceLine(
                    artistName = artistName,
                    sourceLabel = resolvedSource,
                    compact = compact,
                )
            }
            val displayStream = stream.takeIf { showStreamBadge && it.isNotBlank() && it != resolvedSource }.orEmpty()
            val canInlineWithStream = compact && !centeredAlign && displayStream.isNotBlank() &&
                ((activeStatus != null && activeStatus.tone != PlayerStatusTone.Alert) ||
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
                                fontFamily = FontFamily.SansSerif,
                                fontWeight = FontWeight.Medium,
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
                            fontFamily = FontFamily.SansSerif,
                            fontWeight = FontWeight.Medium,
                            maxLines = if (compact) 1 else 2,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = if (centeredAlign) TextAlign.Center else TextAlign.Start,
                        )
                    }
                }
            }
        } else {
            /* 左对齐，贴住封面的左边线：歌名醒目克制字间距，下方单行「歌手 · 音源」（对齐 play4.png / p5.png / car5.png）。 */
            AnimatedTrackTitle(
                trackKey = trackKey,
                title = title,
                motion = motion,
            ) { animatedTitle ->
                val titleTypo = remember(animatedTitle, compact, maxTitleLines, isAlertStatus) {
                    resolvePlayerTitleTypography(
                        title = animatedTitle,
                        stacked = false,
                        compact = compact,
                        maxLinesOverride = maxTitleLines,
                        compactAlert = isAlertStatus,
                    )
                }
                Text(
                    animatedTitle,
                    color = c.foreground,
                    fontSize = titleTypo.fontSize,
                    lineHeight = titleTypo.lineHeight,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.45).sp,
                    maxLines = titleTypo.maxLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val inlineMetaSource = sourceLabel.ifBlank { stream }
            if (artistName != null || inlineMetaSource.isNotBlank()) {
                Spacer(Modifier.height(if (compact || isAlertStatus) 4.dp else 6.dp))
                PlayerArtistSourceLine(
                    artistName = artistName,
                    sourceLabel = inlineMetaSource,
                    compact = compact,
                )
            }
            if (isAlertStatus) {
                val reason = activeStatus.headline
                if (reason.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        reason,
                        color = playerAlertTextColor(c),
                        fontSize = if (compact) 11.sp else 12.sp,
                        lineHeight = if (compact) 14.5.sp else 16.sp,
                        fontFamily = FontFamily.SansSerif,
                        fontWeight = FontWeight.Medium,
                        maxLines = if (compact) 1 else 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics {
                            if (activeStatus.accessibilityText.isNotBlank()) {
                                contentDescription = activeStatus.accessibilityText
                            }
                        },
                    )
                }
            }
        }
    }
}

/** Runs on Coil's transformation dispatcher and caches a small, aspect-matched pre-masked backdrop. */
internal class CoverBlur(aspectTenths: Int = 18) : Transformation {
    private val targetAspect = (aspectTenths.coerceIn(4, 35)) / 10f
    override val cacheKey = "prism-cover-blur-64-masked-v3-ar${aspectTenths.coerceIn(4, 35)}"

    override suspend fun transform(input: Bitmap, size: CoilSize): Bitmap {
        val srcW = input.width
        val srcH = input.height
        val srcAspect = srcW.toFloat() / srcH.coerceAtLeast(1).toFloat()
        val cropW: Int
        val cropH: Int
        if (srcAspect > targetAspect) {
            cropH = srcH
            cropW = (srcH * targetAspect).roundToInt().coerceIn(1, srcW)
        } else {
            cropW = srcW
            cropH = (srcW / targetAspect).roundToInt().coerceIn(1, srcH)
        }
        val startX = ((srcW - cropW) / 2).coerceAtLeast(0)
        val startY = ((srcH - cropH) / 2).coerceAtLeast(0)
        val width = cropW
        val height = cropH
        val pixels = IntArray(width * height)
        val horizontal = IntArray(pixels.size)
        input.getPixels(pixels, 0, width, startX, startY, width, height)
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

        // Bake the screen-relative radial feather mask directly into the aspect-matched 64px bitmap
        // so landscape TV, portrait phone, and 8:3 car strip all match the original DstIn geometry.
        val maskCx = width * 0.28f
        val maskCy = height * 0.28f
        val maskR = maxOf(width * 0.52f, height * 0.66f).coerceAtLeast(1f)
        for (y in 0 until height) {
            val dy = (y - maskCy).toDouble()
            val rowOffset = y * width
            for (x in 0 until width) {
                val dist = (hypot((x - maskCx).toDouble(), dy) / maskR).toFloat()
                val mask = when {
                    dist <= 0.18f -> 1f
                    dist >= 0.94f -> 0f
                    else -> 1f - (dist - 0.18f) / (0.94f - 0.18f)
                }
                val pixel = pixels[rowOffset + x]
                val a = ((pixel ushr 24) * mask).roundToInt().coerceIn(0, 255)
                pixels[rowOffset + x] = (a shl 24) or (pixel and 0x00FFFFFF)
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }
}
