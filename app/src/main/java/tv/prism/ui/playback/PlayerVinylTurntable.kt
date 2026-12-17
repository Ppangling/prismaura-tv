package tv.prism.ui.playback

import android.os.SystemClock
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.delay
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.tv.material3.Text
import tv.prism.library.Song
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.CoverArt
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.NowPlayingBars
import tv.prism.ui.widgets.decorativeMotionFps
import tv.prism.ui.widgets.rememberAuraFrameTimeMs
import kotlin.math.cos
import kotlin.math.sin

private val TonearmEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

@Composable
internal fun VinylTurntableStage(
    song: Song?,
    artistName: String,
    albumName: String,
    currentLyric: String,
    timeText: String,
    dateText: String,
    clock: State<Long>,
    duration: Long,
    playing: Boolean,
    paused: Boolean,
    motion: Boolean,
    isLight: Boolean,
    stageWidth: Dp,
    stageHeight: Dp,
    usableHeight: Dp,
    horizontalChromeInsets: Modifier,
) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val portraitVinyl = stageHeight > stageWidth && stageWidth < 540.dp
    val shortPortrait = portraitVinyl && usableHeight < 300.dp
    val compact = stageWidth < 760.dp || usableHeight < 300.dp || portraitVinyl
    val scale = minOf(
        if (portraitVinyl) (stageWidth / 500.dp).coerceIn(0.48f, 0.72f) else if (stageWidth >= 760.dp) 1f else (stageWidth / 760.dp),
        if (usableHeight >= 300.dp) 1f else (usableHeight / 300.dp),
    ).coerceIn(0.46f, 1f)
    val deckHeight = if (portraitVinyl) {
        minOf(
            stageWidth * .44f,
            (usableHeight * (if (shortPortrait) .34f else .40f)).coerceAtLeast(84.dp),
        ).coerceIn(84.dp, 180.dp)
    } else {
        minOf(stageWidth * .335f, stageHeight * .62f, (usableHeight - 8.dp).coerceAtLeast(112.dp)).coerceIn(112.dp, 336.dp)
    }
    val deckWidth = deckHeight * 1.16f
    val animatePlatter = motion && tier != AuraVisualTier.Lite

    // Smooth platter inertia: coasts gently up to 15 deg/s (24s/rev) and coasts softly to rest on pause.
    val spinSpeed by animateFloatAsState(
        if (playing && !paused && animatePlatter) 15f else 0f,
        tween(if (animatePlatter) 680 else 0, easing = FastOutSlowInEasing),
        label = "vinyl rpm inertia",
    )
    val spinning = animatePlatter && spinSpeed > 0.05f
    val spinFrameMs = rememberAuraFrameTimeMs(active = spinning, targetFps = decorativeMotionFps(tier))
    val spinState = remember {
        object {
            var lastMs = 0L
            var angle = 0f
        }
    }

    // Coarse 1% progress step so tonearm tracks outer -> inner groove without 60fps state churn.
    val trackProgress by remember(clock, duration) {
        derivedStateOf {
            if (duration <= 0L) 0f
            else (((clock.value.toFloat() / duration) * 100f).toInt().coerceIn(0, 100)) / 100f
        }
    }
    // 0° parks vertically in the dedicated right-hand tonearm bay clear of the platter;
    // 22°..34° sweeps smoothly from the outer lead-in groove (0.86R) to the inner groove (0.57R).
    val targetArmDeg = if (!paused && (playing || song != null)) {
        22.0f + 12.0f * trackProgress
    } else {
        0f
    }
    val armDeg by animateFloatAsState(
        targetArmDeg,
        tween(if (motion) 740 else 0, easing = TonearmEasing),
        label = "tonearm angle",
    )

    val turntableDeck = @Composable {
        Box(
            Modifier.size(deckWidth, deckHeight),
            contentAlignment = Alignment.Center,
        ) {
                QuietBreathingAura(
                    song = song,
                    active = playing && !paused,
                    intensity = .72f,
                    modifier = Modifier.size(deckWidth * 1.24f),
                )
                val deckShape = RoundedCornerShape(26.dp)
                val platterDiameter = deckHeight * .82f
                val labelDiameter = platterDiameter * .40f
                val platterOffsetX = -deckHeight * .10f

                // Machined plinth deck plate.
                Box(
                    Modifier.fillMaxSize()
                        .clip(deckShape)
                        .background(
                            if (isLight) c.panel.copy(alpha = .72f)
                            else Color(0xFF0D0E12).copy(alpha = .82f),
                        )
                        .border(
                            1.dp,
                            Brush.linearGradient(
                                0f to Color.White.copy(alpha = if (isLight) .65f else .16f),
                                .45f to c.accent.copy(alpha = .22f),
                                1f to c.line,
                            ),
                            deckShape,
                        ),
                ) {
                    // Subtle deck top sheen + status indicator + sub-platter shadow.
                    Spacer(Modifier.fillMaxSize().drawWithCache {
                        val h = size.height
                        val cx = h * .48f
                        val cy = h * .50f
                        val platterR = h * .41f
                        val sheen = Brush.linearGradient(
                            0f to Color.White.copy(alpha = if (isLight) .26f else .045f),
                            .5f to Color.Transparent,
                            1f to c.accent.copy(alpha = if (isLight) .05f else .025f),
                        )
                        val shadow = Brush.radialGradient(
                            listOf(
                                Color.Black.copy(alpha = if (isLight) .22f else .62f),
                                Color.Black.copy(alpha = if (isLight) .08f else .28f),
                                Color.Transparent,
                            ),
                            center = Offset(cx, cy + 5.dp.toPx()),
                            radius = platterR * 1.12f,
                        )
                        val bezelColor = c.accent.copy(alpha = if (isLight) .28f else .22f)
                        val tickColor = c.foreground.copy(alpha = if (isLight) .14f else .10f)
                        onDrawBehind {
                            drawRect(sheen)
                            drawCircle(shadow, radius = platterR * 1.12f, center = Offset(cx, cy + 5.dp.toPx()))
                            // Precision machined sub-platter stroboscope rim.
                            drawCircle(
                                bezelColor,
                                radius = platterR + 2.2.dp.toPx(),
                                center = Offset(cx, cy),
                                style = Stroke(1.dp.toPx()),
                            )
                            val tickOuter = platterR + 5.dp.toPx()
                            val tickInner = platterR + 3.2.dp.toPx()
                            for (i in 0 until 72) {
                                val rad = Math.toRadians(i * 5.0)
                                val cs = cos(rad).toFloat()
                                val sn = sin(rad).toFloat()
                                drawLine(
                                    tickColor,
                                    Offset(cx + cs * tickInner, cy + sn * tickInner),
                                    Offset(cx + cs * tickOuter, cy + sn * tickOuter),
                                    strokeWidth = 0.8.dp.toPx(),
                                )
                            }
                            // Minimal power/speed pilot lamp at bottom-left corner of the plinth.
                            val ledPos = Offset(18.dp.toPx(), size.height - 18.dp.toPx())
                            val ledColor = if (!paused && playing) c.accent else c.muted.copy(alpha = .45f)
                            if (!paused && playing) {
                                drawCircle(
                                    Brush.radialGradient(
                                        listOf(c.accent.copy(alpha = .42f), Color.Transparent),
                                        center = ledPos,
                                        radius = 8.dp.toPx(),
                                    ),
                                    radius = 8.dp.toPx(),
                                    center = ledPos,
                                )
                            }
                            drawCircle(ledColor, radius = 2.2.dp.toPx(), center = ledPos)
                        }
                    })

                    // Rotating vinyl disc body & circular album label.
                    Box(
                        Modifier.align(Alignment.Center)
                            .offset(x = platterOffsetX)
                            .size(platterDiameter)
                            .graphicsLayer {
                                if (spinning) {
                                    val now = spinFrameMs.value
                                    if (spinState.lastMs != 0L) {
                                        val dt = ((now - spinState.lastMs) / 1_000f).coerceIn(0f, 0.1f)
                                        spinState.angle = (spinState.angle + dt * spinSpeed) % 360f
                                    }
                                    spinState.lastMs = now
                                } else {
                                    spinState.lastMs = 0L
                                }
                                rotationZ = spinState.angle
                            }
                            .clip(CircleShape)
                            .background(Color(0xFF0A0B0E)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.size(labelDiameter)
                                .clip(CircleShape)
                                .background(c.panel)
                                .border(1.5.dp, c.accent.copy(alpha = .42f), CircleShape)
                                .padding(2.dp),
                        ) {
                            CoverArt(song, Modifier.fillMaxSize(), radius = labelDiameter / 2, sampleSize = 720)
                        }
                    }

                    // Stationary optical layer over the vinyl: concentric micro-grooves,
                    // room-locked anisotropic specular light fans, machined spindle, and gimbal tonearm.
                    Canvas(Modifier.fillMaxSize()) {
                        val h = size.height
                        val cx = h * .48f
                        val cy = h * .50f
                        val platterCenter = Offset(cx, cy)
                        val platterR = h * .41f
                        val labelR = platterR * .40f

                        // Anisotropic room-locked satin sheen fans across the vinyl grooves.
                        val sheenSweep = Brush.sweepGradient(
                            0.00f to Color.Transparent,
                            0.07f to Color.White.copy(alpha = .085f),
                            0.12f to c.accent.copy(alpha = .075f),
                            0.19f to Color.Transparent,
                            0.50f to Color.Transparent,
                            0.57f to Color.White.copy(alpha = .065f),
                            0.62f to c.accent.copy(alpha = .055f),
                            0.69f to Color.Transparent,
                            1.00f to Color.Transparent,
                            center = platterCenter,
                        )
                        rotate(degrees = 26f, pivot = platterCenter) {
                            drawCircle(sheenSweep, radius = platterR * .985f, center = platterCenter)
                        }

                        // Concentric LP micro-grooves + 3 realistic inter-track band separations.
                        val grooveStart = labelR * 1.16f
                        val grooveEnd = platterR * .955f
                        val rings = 22
                        for (i in 0..rings) {
                            val t = i / rings.toFloat()
                            val r = grooveStart + (grooveEnd - grooveStart) * t
                            val isBandGap = i == 6 || i == 13 || i == 18
                            val alpha = when {
                                i == 0 || i == rings -> .16f
                                isBandGap -> .02f
                                i % 2 == 0 -> .075f
                                else -> .042f
                            }
                            drawCircle(
                                Color.White.copy(alpha = alpha),
                                radius = r,
                                center = platterCenter,
                                style = Stroke(if (isBandGap) 1.6.dp.toPx() else 0.7.dp.toPx()),
                            )
                        }
                        // Run-out deadwax ring & outer vinyl bevel lip.
                        drawCircle(
                            c.accent.copy(alpha = .18f),
                            radius = labelR * 1.08f,
                            center = platterCenter,
                            style = Stroke(0.75.dp.toPx()),
                        )
                        drawCircle(
                            Color.White.copy(alpha = .14f),
                            radius = platterR - 0.6.dp.toPx(),
                            center = platterCenter,
                            style = Stroke(1.1.dp.toPx()),
                        )

                        // Stationary machined metallic center spindle over the rotating record label.
                        val spindleOuterR = 6.5.dp.toPx()
                        drawCircle(
                            Color.Black.copy(alpha = .52f),
                            radius = spindleOuterR + 2.dp.toPx(),
                            center = platterCenter,
                        )
                        drawCircle(
                            Brush.linearGradient(
                                listOf(
                                    lerp(c.accent, Color.White, .55f),
                                    c.accent,
                                    Color(0xFF2C2519),
                                ),
                                start = Offset(cx - spindleOuterR, cy - spindleOuterR),
                                end = Offset(cx + spindleOuterR, cy + spindleOuterR),
                            ),
                            radius = spindleOuterR,
                            center = platterCenter,
                        )
                        drawCircle(Color(0xFF141311), radius = 1.9.dp.toPx(), center = platterCenter)

                        // Machined arm-rest cradle in the dedicated right-hand tonearm bay.
                        val pivot = Offset(h * 1.015f, h * .19f)
                        val restPos = Offset(h * 1.015f, h * .53f)
                        drawRoundRect(
                            color = Color.Black.copy(alpha = if (isLight) .16f else .45f),
                            topLeft = Offset(restPos.x - 5.5.dp.toPx(), restPos.y - 7.dp.toPx()),
                            size = Size(11.dp.toPx(), 14.dp.toPx()),
                            cornerRadius = CornerRadius(3.dp.toPx()),
                        )
                        drawRoundRect(
                            color = c.accent.copy(alpha = .36f),
                            topLeft = Offset(restPos.x - 5.5.dp.toPx(), restPos.y - 7.dp.toPx()),
                            size = Size(11.dp.toPx(), 14.dp.toPx()),
                            cornerRadius = CornerRadius(3.dp.toPx()),
                            style = Stroke(1.dp.toPx()),
                        )

                        // Gimbal pivot base housing.
                        val baseR = h * .076f
                        drawCircle(
                            Color.Black.copy(alpha = if (isLight) .18f else .52f),
                            radius = baseR + 3.dp.toPx(),
                            center = Offset(pivot.x, pivot.y + 2.dp.toPx()),
                        )
                        drawCircle(
                            if (isLight) Color(0xFFDDD6C8) else Color(0xFF17191E),
                            radius = baseR,
                            center = pivot,
                        )
                        drawCircle(
                            c.accent.copy(alpha = .45f),
                            radius = baseR,
                            center = pivot,
                            style = Stroke(1.2.dp.toPx()),
                        )
                        drawCircle(
                            c.foreground.copy(alpha = .16f),
                            radius = baseR * .64f,
                            center = pivot,
                            style = Stroke(0.8.dp.toPx()),
                        )

                        // Precision tonearm + cast shadow rotated around the gimbal pivot.
                        val armLen = h * .575f
                        val cwLen = h * .092f
                        val shadowLift = if (paused) 6.dp.toPx() else 4.dp.toPx()

                        fun buildArmTubePath(ox: Float, oy: Float): Path = Path().apply {
                            moveTo(pivot.x + ox, pivot.y - cwLen * .45f + oy)
                            lineTo(pivot.x + ox, pivot.y + armLen * .70f + oy)
                            cubicTo(
                                pivot.x + ox, pivot.y + armLen * .82f + oy,
                                pivot.x - armLen * .025f + ox, pivot.y + armLen * .90f + oy,
                                pivot.x - armLen * .058f + ox, pivot.y + armLen * .98f + oy,
                            )
                        }

                        // 1) Soft cast shadow onto the plinth & vinyl platter.
                        rotate(degrees = armDeg, pivot = pivot) {
                            val shadowPath = buildArmTubePath(-2.5.dp.toPx(), shadowLift)
                            drawPath(
                                shadowPath,
                                Color.Black.copy(alpha = if (paused) .34f else .46f),
                                style = Stroke(width = 4.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                            )

                            // 2) Counterweight cylinder behind pivot.
                            val cwW = 13.dp.toPx()
                            val cwH = 14.5.dp.toPx()
                            val cwTopLeft = Offset(pivot.x - cwW / 2f, pivot.y - cwLen - cwH * .32f)
                            drawRoundRect(
                                brush = Brush.horizontalGradient(
                                    listOf(
                                        Color(0xFF22242A),
                                        lerp(c.accent, Color.White, .25f).copy(alpha = .85f),
                                        Color(0xFF1B1D22),
                                    ),
                                    startX = cwTopLeft.x,
                                    endX = cwTopLeft.x + cwW,
                                ),
                                topLeft = cwTopLeft,
                                size = Size(cwW, cwH),
                                cornerRadius = CornerRadius(3.2.dp.toPx()),
                            )
                            drawRoundRect(
                                color = c.accent.copy(alpha = .50f),
                                topLeft = cwTopLeft,
                                size = Size(cwW, cwH),
                                cornerRadius = CornerRadius(3.2.dp.toPx()),
                                style = Stroke(0.9.dp.toPx()),
                            )

                            // 3) Brushed titanium / champagne tubular tonearm shaft.
                            val shaftPath = buildArmTubePath(0f, 0f)
                            drawPath(
                                shaftPath,
                                Brush.linearGradient(
                                    listOf(
                                        lerp(c.accent, Color.White, .42f),
                                        if (isLight) Color(0xFF7D7466) else Color(0xFFD6D2CA),
                                        c.accent,
                                    ),
                                    start = Offset(pivot.x, pivot.y - cwLen),
                                    end = Offset(pivot.x - armLen * .06f, pivot.y + armLen),
                                ),
                                style = Stroke(width = 3.1.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                            )

                            // 4) Precision angled headshell + finger lift + glowing stylus cue jewel.
                            val headPivot = Offset(pivot.x - armLen * .058f, pivot.y + armLen * .98f)
                            rotate(degrees = 19f, pivot = headPivot) {
                                val hsW = 10.5.dp.toPx()
                                val hsH = 21.dp.toPx()
                                val hsTop = Offset(headPivot.x - hsW / 2f, headPivot.y - 3.dp.toPx())
                                drawLine(
                                    c.accent.copy(alpha = .88f),
                                    Offset(hsTop.x + hsW, hsTop.y + hsH * .45f),
                                    Offset(hsTop.x + hsW + 5.5.dp.toPx(), hsTop.y + hsH * .32f),
                                    strokeWidth = 1.4.dp.toPx(),
                                    cap = StrokeCap.Round,
                                )
                                drawRoundRect(
                                    color = if (isLight) Color(0xFF2B2720) else Color(0xFF181A1F),
                                    topLeft = hsTop,
                                    size = Size(hsW, hsH),
                                    cornerRadius = CornerRadius(2.6.dp.toPx()),
                                )
                                drawRoundRect(
                                    color = c.accent.copy(alpha = .78f),
                                    topLeft = hsTop,
                                    size = Size(hsW, hsH),
                                    cornerRadius = CornerRadius(2.6.dp.toPx()),
                                    style = Stroke(1.1.dp.toPx()),
                                )
                                drawCircle(
                                    c.accent,
                                    radius = 1.7.dp.toPx(),
                                    center = Offset(headPivot.x, hsTop.y + hsH - 3.8.dp.toPx()),
                                )
                            }
                        }

                        // Gimbal top bearing cap (sits above the arm shaft).
                        drawCircle(
                            Brush.radialGradient(
                                listOf(lerp(c.accent, Color.White, .48f), c.accent, Color(0xFF3A3020)),
                                center = Offset(pivot.x - 1.5.dp.toPx(), pivot.y - 1.5.dp.toPx()),
                                radius = baseR * .38f,
                            ),
                            radius = baseR * .34f,
                            center = pivot,
                        )
                    }
                }
            }
    }
    val vinylInfoBlock = @Composable { colMod: Modifier, centerAlign: Boolean ->
        Column(
            colMod,
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = if (centerAlign) Alignment.CenterHorizontally else Alignment.Start,
        ) {
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    timeText,
                    color = c.foreground.copy(alpha = if (isLight) .84f else .88f),
                    fontSize = if (!compact) 52.sp else (52f * scale).coerceAtLeast(30f).sp,
                    lineHeight = if (!compact) 54.sp else (54f * scale).coerceAtLeast(32f).sp,
                    fontWeight = FontWeight.Light,
                    letterSpacing = 2.sp,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                )
                Text(
                    dateText,
                    color = c.muted.copy(alpha = .78f),
                    fontSize = if (!compact) 14.sp else 12.sp,
                    letterSpacing = 1.2.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).padding(bottom = if (!compact) 7.dp else 4.dp),
                )
            }
            Spacer(Modifier.height(if (shortPortrait) 6.dp else if (!compact) 22.dp else 10.dp))
            Box(Modifier.width(38.dp).height(1.dp).background(c.accent.copy(alpha = .36f)))
            Spacer(Modifier.height(if (shortPortrait) 6.dp else if (!compact) 18.dp else 8.dp))
            val vinylTitle = song?.title.orEmpty().ifBlank { "等待播放" }
            val vinylTitleFont = when {
                !compact && vinylTitle.length > 28 -> 21.sp
                !compact -> 26.sp
                vinylTitle.length > 24 -> (22f * scale).coerceAtLeast(15.5f).sp
                else -> (26f * scale).coerceAtLeast(17f).sp
            }
            Text(
                vinylTitle,
                color = c.foreground.copy(alpha = .92f),
                fontSize = vinylTitleFont,
                lineHeight = vinylTitleFont * 1.30f,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = if (centerAlign) TextAlign.Center else TextAlign.Start,
            )
            val subMeta = listOf(artistName, albumName).filter(String::isNotBlank).joinToString(" · ")
            if (subMeta.isNotBlank()) {
                Spacer(Modifier.height(if (shortPortrait) 4.dp else if (centerAlign) 6.dp else 8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    NowPlayingBars(
                        color = c.accent.copy(alpha = .82f),
                        height = 11.dp,
                        barWidth = 2.2.dp,
                        active = playing && !paused,
                    )
                    Text(
                        subMeta,
                        color = c.muted.copy(alpha = .84f),
                        fontSize = if (shortPortrait) 12.5.sp else 14.sp,
                        letterSpacing = .4.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }
            Box(
                Modifier.fillMaxWidth().padding(top = if (shortPortrait) 4.dp else if (!compact) 18.dp else 8.dp).heightIn(min = if (shortPortrait) 20.dp else if (centerAlign) 28.dp else 42.dp),
                contentAlignment = if (centerAlign) Alignment.Center else Alignment.CenterStart,
            ) {
                Crossfade(
                    targetState = currentLyric,
                    animationSpec = tween(if (motion) 380 else 0, easing = FastOutSlowInEasing),
                    label = "vinyl lyric whisper",
                ) { line ->
                    if (line.isNotBlank()) {
                        Text(
                            line,
                            color = lerp(c.muted, c.accent, .28f).copy(alpha = if (playing) .82f else .52f),
                            fontSize = if (shortPortrait) 13.sp else 15.sp,
                            lineHeight = if (shortPortrait) 18.sp else 22.sp,
                            letterSpacing = .6.sp,
                            maxLines = if (shortPortrait) 1 else 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
    Box(Modifier.fillMaxSize()) {
        if (portraitVinyl) {
            Column(
                Modifier.align(Alignment.Center)
                    .then(horizontalChromeInsets)
                    .fillMaxWidth(.88f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (shortPortrait) 8.dp else 16.dp),
            ) {
                turntableDeck()
                vinylInfoBlock(Modifier.fillMaxWidth(), true)
            }
        } else {
            Row(
                Modifier.align(Alignment.Center)
                    .then(horizontalChromeInsets)
                    .fillMaxWidth(.85f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (!compact) 52.dp else (52.dp * scale).coerceAtLeast(22.dp)),
            ) {
                turntableDeck()
                vinylInfoBlock(Modifier.weight(1f), false)
            }
        }
    }
}
