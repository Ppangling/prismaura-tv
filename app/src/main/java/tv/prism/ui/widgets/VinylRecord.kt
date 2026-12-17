package tv.prism.ui.widgets

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import tv.prism.R

internal fun resolveSongVinylTone(
    songKey: String?,
    title: String,
    colors: PrismColors,
): Color = resolveEditorialTone(songKey?.takeIf { it.isNotBlank() } ?: title, colors)

/** One revolution in 24 seconds. Paused time never contributes to the next frame. */
@Composable
internal fun Modifier.vinylRotation(playing: Boolean): Modifier {
    val tier = LocalAuraVisualTier.current
    val active = playing && LocalAuraMotion.current
    val frame = rememberAuraFrameTimeMs(active, decorativeMotionFps(tier))
    val spin = remember {
        object {
            var lastMs = 0L
            var angle = 0f
        }
    }
    return graphicsLayer {
        if (active) {
            val now = frame.value
            val delta = (now - spin.lastMs).coerceIn(0L, 100L)
            if (spin.lastMs != 0L) spin.angle = (spin.angle + delta * 0.015f) % 360f
            spin.lastMs = now
        } else {
            spin.lastMs = 0L
        }
        rotationZ = spin.angle
    }
}

@Composable
internal fun SongVinylDisc(
    songKey: String?,
    title: String,
    modifier: Modifier = Modifier,
    platter: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val tone = remember(songKey, title, c) { resolveSongVinylTone(songKey, title, c) }
    VinylRecord(accentTone = tone, modifier = modifier, platter = platter)
}

@Composable
internal fun VinylRecord(
    accentTone: Color,
    modifier: Modifier = Modifier,
    platter: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val lite = LocalAuraVisualTier.current == AuraVisualTier.Lite
    val isMono = c.isMonoPalette()
    val monoFilter = remember(isMono) {
        if (isMono) ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) else null
    }
    val labelBase = remember(accentTone, isMono, c.isLight) {
        when {
            isMono -> Color(0xFF64646A)
            c.isLight -> lerp(accentTone, Color(0xFFC85226), 0.35f)
            else -> lerp(accentTone, Color(0xFFDC5728), 0.42f)
        }
    }

    Box(modifier, contentAlignment = Alignment.Center) {
        // Soft ambient glow + floating disc drop shadow
        if (!lite) {
            Canvas(Modifier.fillMaxSize()) {
                val r = size.minDimension * 0.5f
                if (r <= 2f) return@Canvas
                drawCircle(
                    brush = Brush.radialGradient(
                        0.00f to labelBase.copy(alpha = if (c.isLight) 0.12f else 0.20f),
                        0.62f to labelBase.copy(alpha = if (c.isLight) 0.04f else 0.06f),
                        1.00f to Color.Transparent,
                        center = center,
                        radius = r * 1.24f,
                    ),
                    radius = r * 1.24f,
                    center = center,
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        0.00f to Color.Black.copy(alpha = if (c.isLight) 0.26f else 0.52f),
                        0.76f to Color.Black.copy(alpha = if (c.isLight) 0.14f else 0.32f),
                        1.00f to Color.Transparent,
                        center = Offset(center.x, center.y + r * 0.07f),
                        radius = r * 1.07f,
                    ),
                    radius = r * 1.07f,
                    center = Offset(center.x, center.y + r * 0.07f),
                )
            }
        }

        // The shadow and spindle remain fixed as the record and its label turn.
        Box(Modifier.fillMaxSize().then(platter)) {
            // Photorealistic grooved black vinyl LP platter
            Image(
                painter = painterResource(R.drawable.home_vinyl_disc),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                colorFilter = monoFilter,
                modifier = Modifier.fillMaxSize(),
            )

            // Tactile editorial center label, concentric engraved rings, and 3D brushed spindle
            Canvas(Modifier.fillMaxSize()) {
                val discR = size.minDimension * 0.476f
                if (discR <= 4f) return@Canvas
                val labelR = discR * 0.335f
                val highlightTone = lerp(labelBase, Color(0xFFFFD8A8), if (isMono) 0.18f else 0.36f)
                val deepTone = lerp(labelBase, Color(0xFF3E120A), if (isMono) 0.42f else 0.36f)

                drawCircle(
                    brush = Brush.linearGradient(
                        0.00f to highlightTone,
                        0.38f to labelBase,
                        1.00f to deepTone,
                        start = Offset(center.x - labelR * 0.72f, center.y - labelR * 0.72f),
                        end = Offset(center.x + labelR * 0.72f, center.y + labelR * 0.72f),
                    ),
                    radius = labelR,
                    center = center,
                )

                // Outer warm paper rim & subtle engraved concentric circles
                drawCircle(
                    color = Color(0xFFFFE4C4).copy(alpha = if (isMono) 0.24f else 0.42f),
                    radius = labelR * 0.96f,
                    center = center,
                    style = Stroke(width = (discR * 0.007f).coerceIn(0.6f, 1.4f)),
                )
                drawCircle(
                    color = Color.Black.copy(alpha = 0.22f),
                    radius = labelR * 0.78f,
                    center = center,
                    style = Stroke(width = (discR * 0.006f).coerceIn(0.5f, 1.2f)),
                )
                drawCircle(
                    color = Color.Black.copy(alpha = 0.28f),
                    radius = labelR * 0.33f,
                    center = center,
                    style = Stroke(width = (discR * 0.008f).coerceIn(0.6f, 1.4f)),
                )
                drawCircle(
                    color = Color(0xFFFFD2A0).copy(alpha = if (isMono) 0.22f else 0.46f),
                    radius = labelR * 0.305f,
                    center = center,
                    style = Stroke(width = (discR * 0.005f).coerceIn(0.5f, 1.0f)),
                )

                // Fine radial center-ring ticks echoing the turntable label craft
                if (!lite && labelR >= 18f) {
                    val ticks = 40
                    val innerR = labelR * 0.20f
                    val outerR = labelR * 0.265f
                    val tickW = (discR * 0.005f).coerceIn(0.5f, 1.0f)
                    for (i in 0 until ticks) {
                        val rad = (i * 2.0 * PI / ticks)
                        val dx = cos(rad).toFloat()
                        val dy = sin(rad).toFloat()
                        drawLine(
                            color = Color(0xFF2E120C).copy(alpha = 0.42f),
                            start = Offset(center.x + dx * innerR, center.y + dy * innerR),
                            end = Offset(center.x + dx * outerR, center.y + dy * outerR),
                            strokeWidth = tickW,
                        )
                    }
                }
            }
        }
        Canvas(Modifier.fillMaxSize()) {
            val discR = size.minDimension * 0.476f
            if (discR <= 4f) return@Canvas
            // 3D metallic center spindle with cast shadow & specular dot
            val spindleR = (discR * 0.044f).coerceAtLeast(2.4f)
            drawCircle(
                color = Color(0xFF1A0A06).copy(alpha = 0.72f),
                radius = spindleR * 1.24f,
                center = Offset(center.x, center.y + spindleR * 0.16f),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    0.00f to Color.White,
                    0.42f to Color(0xFFCBBBA4),
                    0.82f to Color(0xFF423225),
                    1.00f to Color(0xFFEBD7B0),
                    center = Offset(center.x - spindleR * 0.28f, center.y - spindleR * 0.28f),
                    radius = spindleR * 1.45f,
                ),
                radius = spindleR,
                center = center,
            )
        }
    }
}
