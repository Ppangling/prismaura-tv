package tv.prism.ui.playback

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Size as CoilSize
import coil.transform.Transformation
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import tv.prism.library.Song
import tv.prism.playback.effectivePlaybackArtwork
import tv.prism.playback.fallbackPlaybackArtwork
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismColors
import tv.prism.ui.widgets.calibrateAmbienceColor
import tv.prism.ui.widgets.isMonoPalette
import tv.prism.ui.widgets.rememberAmbience
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt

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
