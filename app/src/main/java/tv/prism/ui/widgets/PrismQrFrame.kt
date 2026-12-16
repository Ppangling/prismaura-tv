package tv.prism.ui.widgets

import android.graphics.LinearGradient as AndroidLinearGradient
import android.graphics.Matrix as AndroidMatrix
import android.graphics.Paint as AndroidPaint
import android.graphics.RectF as AndroidRectF
import android.graphics.Shader as AndroidShader
import android.graphics.SweepGradient as AndroidSweepGradient
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.sin

internal enum class PrismQrState { Loading, Waiting, Scanned, Connected, Saving, Confirmed, Expired, Failed }

private const val QR_HALO_FPS = 60L

private val QR_AURORA_STOPS = floatArrayOf(
    0.00f, 0.10f, 0.20f, 0.28f, 0.36f, 0.45f, 0.55f, 0.68f, 0.78f, 0.89f, 1.00f,
)

private val QR_SHEEN_STOPS = floatArrayOf(0.00f, 0.30f, 0.50f, 0.70f, 1.00f)

private fun qrAuroraPalette(c: PrismColors): IntArray {
    val isLight = c.background.luminance() > .5f
    val isMono = !isLight && c.accent == c.foreground
    val troughDark = when {
        isLight -> Color(0xFF2B241A)
        isMono -> Color(0xFF1A1A1C)
        else -> Color(0xFF1D1710)
    }
    val troughMid = when {
        isLight -> Color(0xFF473A26)
        isMono -> Color(0xFF2E2E32)
        else -> Color(0xFF312516)
    }
    val warmDeep = if (isLight) c.accent else c.glow
    val warmMid = if (isLight) c.glow else c.accent
    val warmBright = lerp(warmMid, Color(0xFFFFFBF2), if (isMono) 0.55f else 0.45f)
    val crestPearl = lerp(warmMid, Color.White, if (isMono) 0.92f else 0.78f)
    val bronzeNuance = if (isMono) Color(0xFFB8B8BE) else lerp(warmDeep, Color(0xFFE6B08A), 0.32f)
    return intArrayOf(
        troughDark.toArgb(),   // 0.00 recessed dark trough (seamless wrap with 1.00)
        warmDeep.toArgb(),     // 0.10 burnished amber / silver
        warmMid.toArgb(),      // 0.20 theme signature champagne gold
        crestPearl.toArgb(),   // 0.28 incandescent warm pearl crest #1
        warmBright.toArgb(),   // 0.36 luminous highlight tail
        warmDeep.toArgb(),     // 0.45 burnished fade
        troughMid.toArgb(),    // 0.55 recessed dark trough #2
        bronzeNuance.toArgb(), // 0.68 antique copper-gold nuance
        warmBright.toArgb(),   // 0.78 luminous champagne crest #2
        warmDeep.toArgb(),     // 0.89 warm amber tail
        troughDark.toArgb(),   // 1.00 recessed dark trough
    )
}

private fun qrSheenPalette(c: PrismColors): IntArray {
    val isLight = c.background.luminance() > .5f
    val isMono = !isLight && c.accent == c.foreground
    val warmMid = if (isLight) c.glow else c.accent
    val crestPearl = lerp(warmMid, Color.White, if (isMono) 0.90f else 0.76f)
    return intArrayOf(
        0x00FFFFFF,
        warmMid.copy(alpha = 0.09f).toArgb(),
        crestPearl.copy(alpha = 0.15f).toArgb(),
        warmMid.copy(alpha = 0.09f).toArgb(),
        0x00FFFFFF,
    )
}

/** Theme-matched orbiting liquid-light frame + periodic surface sheen for TV QR cards. */
@Composable
internal fun PrismQrFrame(
    state: PrismQrState = PrismQrState.Waiting, modifier: Modifier = Modifier,
    pulseToken: Int = 0,
    showCenterBadge: Boolean = false,
    dimOnUnavailable: Boolean = true,
    onConfirmationFinished: (() -> Unit)? = null, content: @Composable () -> Unit,
) {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val auraColors = remember(c) { qrAuroraPalette(c) }
    val sheenColors = remember(c) { qrSheenPalette(c) }
    val rim = remember { Animatable(1f) }
    val pulse = remember { Animatable(1f) }
    LaunchedEffect(state, motion) {
        if (motion && state == PrismQrState.Waiting) {
            rim.snapTo(0f)
            rim.animateTo(1f, tween(640, easing = FastOutSlowInEasing))
        } else rim.snapTo(1f)
    }
    LaunchedEffect(state, pulseToken, motion) {
        if (motion && (state == PrismQrState.Scanned || state == PrismQrState.Connected || state == PrismQrState.Confirmed || pulseToken > 0)) {
            pulse.snapTo(0f)
            pulse.animateTo(1f, tween(780, easing = FastOutSlowInEasing))
        } else pulse.snapTo(1f)
    }
    val haloLive = motion && state in setOf(
        PrismQrState.Loading, PrismQrState.Waiting, PrismQrState.Scanned, PrismQrState.Connected, PrismQrState.Saving
    )
    val haloLiveState = rememberUpdatedState(haloLive)
    val stateHolder = rememberUpdatedState(state)
    val breathPhase = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(haloLive, lifecycle) {
        if (!haloLive) return@LaunchedEffect
        val stepNanos = 1_000_000_000L / QR_HALO_FPS
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var startNanos = 0L
            var last = 0L
            while (true) {
                withFrameNanos { now ->
                    if (startNanos == 0L) startNanos = now
                    if (last == 0L || now - last >= stepNanos) {
                        last = now
                        breathPhase.floatValue = ((now - startNanos) / 1_000_000_000.0).toFloat()
                    }
                }
            }
        }
    }

    val completion = remember { Animatable(0f) }
    val onFinished by rememberUpdatedState(onConfirmationFinished)
    val veilAlphaState = animateFloatAsState(
        if (dimOnUnavailable && (state == PrismQrState.Expired || state == PrismQrState.Failed)) .66f else 0f,
        tween(if (motion) 280 else 0),
        label = "二维码失效",
    )
    val liveEmphasisState = animateFloatAsState(
        when (state) {
            PrismQrState.Scanned, PrismQrState.Connected, PrismQrState.Saving -> 1f
            PrismQrState.Confirmed -> 1.25f
            else -> 0f
        },
        tween(if (motion) 360 else 0),
        label = "二维码实况态",
    )
    LaunchedEffect(state, motion, lifecycle) {
        if (state != PrismQrState.Confirmed) completion.snapTo(0f)
        else {
            var delivered = false
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                if (motion) completion.animateTo(1f, tween((880 * (1f - completion.value)).toInt(), easing = LinearEasing))
                else completion.snapTo(1f)
                if (!delivered) {
                    delay(if (motion) 220L else 450L)
                    delivered = true
                    onFinished?.invoke()
                }
            }
        }
    }
    val isLight = c.background.luminance() > .5f
    val shape = RoundedCornerShape(12.dp)
    Box(modifier.drawWithCache {
        val inset = 16.dp.toPx()
        val moatInset = 10.dp.toPx()
        val ringInset = 11.5.dp.toPx()
        val moatCornerPx = 18.dp.toPx()
        val ringCornerPx = 16.5.dp.toPx()
        val moatColor = if (isLight) Color(0xFF171920) else Color(0xFF0A0C10)
        val moatW = (size.width - 2 * moatInset).coerceAtLeast(0f)
        val moatH = (size.height - 2 * moatInset).coerceAtLeast(0f)
        val ringW = (size.width - 2 * ringInset).coerceAtLeast(0f)
        val ringH = (size.height - 2 * ringInset).coerceAtLeast(0f)
        val ringRect = AndroidRectF(ringInset, ringInset, size.width - ringInset, size.height - ringInset)
        val sweepShader = AndroidSweepGradient(size.width * 0.5f, size.height * 0.5f, auraColors, QR_AURORA_STOPS)
        val sweepMatrix = AndroidMatrix()
        val auroraStrokePaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            style = AndroidPaint.Style.STROKE
            strokeCap = AndroidPaint.Cap.ROUND
            strokeJoin = AndroidPaint.Join.ROUND
        }
        val bloomWidthPx = 14.dp.toPx()
        val haloWidthPx = 6.dp.toPx()
        val coreWidthPx = 2.6.dp.toPx()
        val pulseStroke = Stroke(2.dp.toPx())
        val halfMin = size.minDimension * 0.5f

        onDrawBehind {
            val live = haloLiveState.value
            val curState = stateHolder.value
            val phase = breathPhase.floatValue
            val active = liveEmphasisState.value
            val breath = if (live) (0.5f + 0.5f * sin(phase * (2f * PI.toFloat() / 3.4f))) else 0.35f
            val gain = if (isLight) 0.85f else 1f
            val degPerSec = if (curState in setOf(PrismQrState.Scanned, PrismQrState.Connected, PrismQrState.Saving)) 175f else 108f
            val angleDeg = ((if (live) phase * degPerSec else 0f) + 38f) % 360f
            val introScale = if (rim.value < 1f) (0.35f + 0.65f * rim.value) else 1f

            if (ringW > 0f && ringH > 0f && moatW > 0f && moatH > 0f) {
                sweepMatrix.setRotate(angleDeg, center.x, center.y)
                sweepShader.setLocalMatrix(sweepMatrix)
                val bloomAlpha = ((0.24f + 0.10f * breath + 0.14f * active) * gain * introScale).coerceIn(0f, 0.48f)
                val haloAlpha = ((0.44f + 0.12f * breath + 0.16f * active) * gain * introScale).coerceIn(0f, 0.72f)
                val coreAlpha = ((0.94f + 0.06f * active) * introScale).coerceIn(0f, 1f)

                drawIntoCanvas { canvas ->
                    auroraStrokePaint.shader = sweepShader
                    auroraStrokePaint.strokeWidth = bloomWidthPx
                    auroraStrokePaint.alpha = (bloomAlpha * 255f).toInt()
                    canvas.nativeCanvas.drawRoundRect(ringRect, ringCornerPx, ringCornerPx, auroraStrokePaint)
                }

                // Dark obsidian moat isolates the glowing aurora ribbon from the white QR card edge.
                drawRoundRect(
                    color = moatColor,
                    topLeft = Offset(moatInset, moatInset),
                    size = Size(moatW, moatH),
                    cornerRadius = CornerRadius(moatCornerPx),
                )

                drawIntoCanvas { canvas ->
                    auroraStrokePaint.shader = sweepShader
                    auroraStrokePaint.strokeWidth = haloWidthPx
                    auroraStrokePaint.alpha = (haloAlpha * 255f).toInt()
                    canvas.nativeCanvas.drawRoundRect(ringRect, ringCornerPx, ringCornerPx, auroraStrokePaint)

                    auroraStrokePaint.strokeWidth = coreWidthPx
                    auroraStrokePaint.alpha = (coreAlpha * 255f).toInt()
                    canvas.nativeCanvas.drawRoundRect(ringRect, ringCornerPx, ringCornerPx, auroraStrokePaint)
                }
            }

            // Subtle warm ripple expanding once when a phone scans or connects.
            val p = pulse.value
            if (p > 0f && p < 1f) {
                val expand = (halfMin - inset) + (inset + 8.dp.toPx()) * p
                val rippleAlpha = (1f - p) * (1f - p) * 0.62f
                drawRoundRect(
                    color = c.accent.copy(alpha = rippleAlpha),
                    topLeft = Offset(center.x - expand, center.y - expand),
                    size = Size(expand * 2f, expand * 2f),
                    cornerRadius = CornerRadius(14.dp.toPx() + 8.dp.toPx() * p),
                    style = pulseStroke,
                )
            }
        }
    }.padding(16.dp).graphicsLayer().clip(shape)
        .drawWithCache {
            val paper = Brush.verticalGradient(listOf(lerp(Color.White, c.accent, .045f), lerp(Color.White, c.accent, .10f)))
            val check = Path().apply {
                moveTo(size.width * .31f, size.height * .52f)
                lineTo(size.width * .46f, size.height * .66f)
                lineTo(size.width * .70f, size.height * .36f)
            }
            val measure = PathMeasure().apply { setPath(check, false) }
            val segment = Path()
            val checkStroke = Stroke(4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)

            val cardRect = AndroidRectF(0f, 0f, size.width, size.height)
            val cardCornerPx = 12.dp.toPx()
            val bandHalf = (size.width * 0.30f).coerceAtLeast(1f)
            val sheenShader = AndroidLinearGradient(
                -bandHalf, 0f, bandHalf, 0f,
                sheenColors, QR_SHEEN_STOPS, AndroidShader.TileMode.CLAMP,
            )
            val sheenMatrix = AndroidMatrix()
            val sheenPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG)
            val innerMarginShader = AndroidSweepGradient(size.width * 0.5f, size.height * 0.5f, auraColors, QR_AURORA_STOPS)
            val innerMarginMatrix = AndroidMatrix()
            val innerMarginPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
                style = AndroidPaint.Style.STROKE
                strokeWidth = 2.dp.toPx()
                alpha = (0.20f * 255f).toInt()
            }

            onDrawWithContent {
                drawContent()
                val live = haloLiveState.value
                val curState = stateHolder.value
                val veilAlpha = veilAlphaState.value
                val phase = breathPhase.floatValue
                if (live && completion.value == 0f && veilAlpha == 0f && size.width > 0f) {
                    val degPerSec = if (curState in setOf(PrismQrState.Scanned, PrismQrState.Connected, PrismQrState.Saving)) 175f else 108f
                    val angleDeg = ((phase * degPerSec) + 38f) % 360f
                    innerMarginMatrix.setRotate(angleDeg, center.x, center.y)
                    innerMarginShader.setLocalMatrix(innerMarginMatrix)

                    val cycle = (phase / 3.2f) % 1f
                    val drawSheen = cycle <= 0.78f
                    if (drawSheen) {
                        val t = cycle / 0.78f
                        val tx = -size.width * 0.85f + (size.width * 2.70f) * t
                        sheenMatrix.reset()
                        sheenMatrix.postRotate(32f)
                        sheenMatrix.postTranslate(tx, size.height * 0.5f)
                        sheenShader.setLocalMatrix(sheenMatrix)
                    }

                    drawIntoCanvas { canvas ->
                        if (drawSheen) {
                            sheenPaint.shader = sheenShader
                            canvas.nativeCanvas.drawRoundRect(cardRect, cardCornerPx, cardCornerPx, sheenPaint)
                        }
                        innerMarginPaint.shader = innerMarginShader
                        canvas.nativeCanvas.drawRoundRect(cardRect, cardCornerPx, cardCornerPx, innerMarginPaint)
                    }
                }
                val elapsed = completion.value * 880f
                val cover = ((elapsed - 260f) / 240f).coerceIn(0f, 1f)
                if (cover > 0f) drawRect(paper, alpha = cover)
                val progress = ((elapsed - 500f) / 380f).coerceIn(0f, 1f)
                if (progress > 0f) {
                    segment.reset()
                    measure.getSegment(0f, measure.length * progress, segment, true)
                    drawPath(segment, Color.Black.copy(alpha = .86f), style = checkStroke)
                }
                if (veilAlpha > 0f) drawRect(Color(0xFF120E08).copy(alpha = veilAlpha))
            }
        }, contentAlignment = Alignment.Center) {
        Box(Modifier.graphicsLayer()) { content() }
        if (showCenterBadge) {
            val outerBadgeShape = RoundedCornerShape(9.dp)
            val innerBadgeShape = RoundedCornerShape(7.dp)
            Box(
                Modifier.size(36.dp)
                    .graphicsLayer {
                        val live = haloLiveState.value
                        val breathSigned = if (live) sin(breathPhase.floatValue * (2f * PI.toFloat() / 3.4f)) else 0f
                        val pop = if (pulse.value in 0f..1f && motion) sin(pulse.value * PI.toFloat()) else 0f
                        val s = 1f + 0.045f * breathSigned + 0.10f * pop
                        scaleX = s
                        scaleY = s
                    }
                    .clip(outerBadgeShape)
                    .background(Color.White)
                    .padding(3.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.fillMaxSize()
                        .clip(innerBadgeShape)
                        .background(Color(0xFF121317))
                        .drawWithCache {
                            val borderW = 1.4.dp.toPx()
                            val halfB = borderW * 0.5f
                            val rimCorner = (7.dp.toPx() - halfB).coerceAtLeast(1f)
                            val rimRect = AndroidRectF(halfB, halfB, size.width - halfB, size.height - halfB)
                            val rimShader = AndroidSweepGradient(size.width * 0.5f, size.height * 0.5f, auraColors, QR_AURORA_STOPS)
                            val rimMatrix = AndroidMatrix()
                            val rimPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
                                style = AndroidPaint.Style.STROKE
                                strokeWidth = borderW
                            }
                            val onyxGlint = Brush.linearGradient(
                                listOf(
                                    Color.White.copy(alpha = 0.09f),
                                    Color.Transparent,
                                    c.accent.copy(alpha = 0.08f),
                                ),
                            )
                            onDrawWithContent {
                                drawRect(onyxGlint)
                                drawContent()
                                val live = haloLiveState.value
                                val badgeAngle = if (live) (-breathPhase.floatValue * 120f + 140f) % 360f else 140f
                                rimMatrix.setRotate(badgeAngle, center.x, center.y)
                                rimShader.setLocalMatrix(rimMatrix)
                                rimPaint.shader = rimShader
                                rimPaint.alpha = if (live) 235 else 140
                                drawIntoCanvas { canvas ->
                                    canvas.nativeCanvas.drawRoundRect(rimRect, rimCorner, rimCorner, rimPaint)
                                }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(Modifier.fillMaxSize().padding(3.dp)) {
                        val s = size.minDimension
                        val prism = Path().apply {
                            moveTo(s * .50f, s * .24f)
                            lineTo(s * .26f, s * .70f)
                            lineTo(s * .66f, s * .70f)
                            moveTo(s * .73f, s * .70f)
                            lineTo(s * .50f, s * .24f)
                        }
                        drawPath(
                            prism,
                            Brush.linearGradient(listOf(Color(0xFFF4F0E8), Color(0xFFE8C78D))),
                            style = Stroke(s * .085f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                        )
                        drawLine(
                            Color(0xFFE8C78D).copy(alpha = .72f),
                            Offset(s * .61f, s * .56f),
                            Offset(s * .85f, s * .74f),
                            s * .05f,
                            StrokeCap.Round,
                        )
                    }
                }
            }
        }
    }
}
