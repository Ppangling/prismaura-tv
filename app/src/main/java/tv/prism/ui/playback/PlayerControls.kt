package tv.prism.ui.playback

import android.os.SystemClock
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.tv.material3.Text
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tv.prism.library.Song
import tv.prism.lyrics.LyricLine
import tv.prism.lyrics.lineIndexAt
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.widgets.AuraProgress
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.CoverArt
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.NowPlayingBars
import tv.prism.ui.widgets.PrismColors
import tv.prism.ui.widgets.focusedMarquee
import tv.prism.ui.widgets.pointerTapWithPress
import tv.prism.ui.widgets.tvClickable
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal val EaseOutCubic = Easing { t -> 1f - (1f - t) * (1f - t) * (1f - t) }
internal val EaseInQuad = Easing { t -> t * t }

internal fun formatPlayerClock(ms: Long): String = "%02d:%02d".format(ms / 60_000, (ms / 1000) % 60)

internal fun smoothMonotonicPlaybackClock(
    previousMs: Long,
    sampledMs: Long,
    maxJitterBackstepMs: Long = 650L,
): Long {
    // Media3 MediaController extrapolates currentPosition between IPC syncs from :player; when
    // AudioTrack latency calibrates (especially in the first few seconds), reported position can
    // briefly step backwards by 50–350ms. Hold steady instead of bouncing lyrics N -> N-1 -> N,
    // while still allowing genuine backward seeks and repeat-one wraparounds.
    if (sampledMs < previousMs && (previousMs - sampledMs) <= maxJitterBackstepMs) {
        return previousMs
    }
    return sampledMs
}

@Composable
internal fun rememberPlaybackPosition(
    songKey: String?, position: () -> Long, playing: Boolean, readPosition: () -> Long,
    frameIntervalMs: Long = 0L,
): MutableLongState {
    val readSaved by rememberUpdatedState(position)
    val readCurrent by rememberUpdatedState(readPosition)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val clock = remember(songKey) {
        mutableLongStateOf(if (playing) readPosition() else position())
    }
    LaunchedEffect(songKey, playing, lifecycle, frameIntervalMs) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (playing) {
                clock.longValue = readCurrent()
                if (frameIntervalMs <= 0L) {
                    while (true) withFrameNanos {
                        clock.longValue = smoothMonotonicPlaybackClock(clock.longValue, readCurrent())
                    }
                } else {
                    while (true) {
                        delay(frameIntervalMs)
                        clock.longValue = smoothMonotonicPlaybackClock(clock.longValue, readCurrent())
                    }
                }
            } else {
                snapshotFlow { readSaved() }.collect { clock.longValue = it }
            }
        }
    }
    return clock
}

/**
 * Shared pointer-hover chrome wake modifier used by both [PrismPlayer] and [MvPlayer]:
 * wakes hidden player chrome once a non-touch pointer travels > 8.dp from its anchor and
 * throttles renewal ticks to once per [renewIntervalMs] so idle hide timers stay alive smoothly.
 */
internal fun Modifier.pointerHoverWakeChrome(
    enabled: Boolean,
    isChromeHidden: () -> Boolean,
    onWakeChrome: () -> Unit,
    onRenewChrome: () -> Unit,
    onPointerActivity: (() -> Unit)? = null,
    renewIntervalMs: Long = 500L,
): Modifier = pointerInput(enabled, renewIntervalMs) {
    if (!enabled) return@pointerInput
    val thresholdPx = 8.dp.toPx()
    var lastHoverAnchor: Offset? = null
    var lastHoverRenewMs = 0L
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.type == PointerEventType.Press || event.type == PointerEventType.Move) {
                onPointerActivity?.invoke()
            }
            if (event.type == PointerEventType.Exit) {
                lastHoverAnchor = null
                continue
            }
            if (event.type != PointerEventType.Move) continue
            val change = event.changes.firstOrNull {
                !it.isConsumed && !it.pressed && it.type != PointerType.Touch
            } ?: continue
            val pos = change.position
            val anchor = lastHoverAnchor
            if (anchor == null) {
                lastHoverAnchor = pos
                continue
            }
            if ((pos - anchor).getDistance() <= thresholdPx) continue
            lastHoverAnchor = pos
            val now = SystemClock.uptimeMillis()
            if (isChromeHidden()) {
                onWakeChrome()
                lastHoverRenewMs = now
            } else if (now - lastHoverRenewMs >= renewIntervalMs) {
                onRenewChrome()
                lastHoverRenewMs = now
            }
        }
    }
}

private class TransportButtonMotion(
    val hoverInteraction: MutableInteractionSource,
    val focusAmt: State<Float>,
    val press: Animatable<Float, AnimationVector1D>,
    val scope: CoroutineScope,
    val motion: Boolean,
    val tier: AuraVisualTier,
) {
    fun triggerPress(snapScale: Float = .93f) {
        if (motion && tier != AuraVisualTier.Lite) {
            scope.launch {
                press.snapTo(snapScale)
                press.animateTo(1f, spring(dampingRatio = .6f, stiffness = Spring.StiffnessMediumLow))
            }
        }
    }
}

@Composable
private fun rememberTransportButtonMotion(
    focused: Boolean,
    enabled: Boolean,
    animDurationMs: Int,
    label: String,
): TransportButtonMotion {
    val motion = LocalAuraMotion.current
    val tier = LocalAuraVisualTier.current
    val hoverInteraction = remember { MutableInteractionSource() }
    val hovered by hoverInteraction.collectIsHoveredAsState()
    val targetFocus = when {
        !enabled -> 0f
        focused -> 1f
        hovered -> 0.45f
        else -> 0f
    }
    val animMs = if (tier == AuraVisualTier.Lite || !motion) 0 else animDurationMs
    val focusAmt = animateFloatAsState(targetFocus, tween(animMs, easing = FastOutSlowInEasing), label = label)
    val press = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    return remember(hoverInteraction, focusAmt, press, scope, motion, tier) {
        TransportButtonMotion(hoverInteraction, focusAmt, press, scope, motion, tier)
    }
}

@Composable
internal fun PlayerQuietBackButton(
    onClick: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    contentDescription: String = "返回",
) {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    val tier = LocalAuraVisualTier.current
    val hitSize = if (LocalDeviceProfile.current.touchFirst) 48.dp else 44.dp
    val currentOnClick by rememberUpdatedState(onClick)
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val hoverAmt by animateFloatAsState(
        if (enabled && hovered) 1f else 0f,
        tween(if (tier == AuraVisualTier.Lite || !motion) 0 else 140, easing = FastOutSlowInEasing),
        label = "quiet back hover",
    )
    Box(
        modifier
            .size(hitSize)
            .focusProperties { canFocus = false }
            .clip(CircleShape)
            .background(c.accent.copy(alpha = .12f * hoverAmt))
            .then(if (hoverAmt > .005f) Modifier.border(1.dp, c.accent.copy(alpha = .38f * hoverAmt), CircleShape) else Modifier)
            .then(
                if (enabled) {
                    Modifier.hoverable(interaction)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .semantics(mergeDescendants = true) {
                            this.contentDescription = contentDescription
                            onClick { currentOnClick(); true }
                        }
                        .pointerTapWithPress(interactionSource = interaction) { currentOnClick() }
                } else {
                    Modifier.clearAndSetSemantics { }
                }
            ),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(
            "back",
            Modifier.size(20.dp),
            lerp(c.muted.copy(alpha = .7f), c.accent, hoverAmt),
        )
    }
}

@Composable
internal fun ClockText(clock: State<Long>, duration: Long, forward: Boolean) {
    val c = LocalPrismColors.current
    val seconds by remember(clock, duration, forward) {
        derivedStateOf(structuralEqualityPolicy()) { (if (forward) clock.value.coerceAtLeast(0) else duration) / 1000 }
    }
    Text(formatPlayerClock(seconds * 1000), color = c.muted, fontSize = 11.sp, style = TextStyle(fontFeatureSettings = "tnum"))
}

@Composable
internal fun MoreDots(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = if (LocalDeviceProfile.current.touchFirst) 48.dp else 44.dp,
    enabled: Boolean = true,
    cinemaSurface: Boolean = false,
) {
    val c = LocalPrismColors.current
    var focused by remember { mutableStateOf(false) }
    val anim = rememberTransportButtonMotion(
        focused = focused,
        enabled = enabled,
        animDurationMs = 150,
        label = if (cinemaSurface) "mv dots focus" else "dots focus",
    )
    val focusAmt = anim.focusAmt.value
    val idleAlpha = if (cinemaSurface) .18f else if (c.background.luminance() > .5f) .3f else .15f
    Box(
        modifier.size(size)
            .then(if (cinemaSurface) Modifier.focusProperties { canFocus = enabled } else if (!enabled) Modifier.focusProperties { canFocus = false } else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .graphicsLayer {
                val lift = if (anim.tier != AuraVisualTier.Lite && anim.motion) 1f + .06f * focusAmt else 1f
                scaleX = lift * anim.press.value
                scaleY = lift * anim.press.value
            }
            .clip(CircleShape)
            .then(if (cinemaSurface) Modifier.background(Color.Black.copy(alpha = .28f)) else Modifier)
            .background(c.accent.copy(alpha = (if (cinemaSurface) .18f else .16f) * focusAmt))
            .border((1f + focusAmt).dp, c.accent.copy(alpha = idleAlpha + (1f - idleAlpha) * focusAmt), CircleShape)
            .then(
                if (cinemaSurface) {
                    Modifier.semantics { contentDescription = "更多"; if (!enabled) disabled() }
                        .then(
                            if (enabled) {
                                Modifier.hoverable(anim.hoverInteraction).tvClickable({
                                    anim.triggerPress()
                                    onClick()
                                })
                            } else Modifier,
                        )
                } else if (enabled) {
                    Modifier.hoverable(anim.hoverInteraction)
                        .semantics { contentDescription = "更多" }
                        .tvClickable({
                            anim.triggerPress()
                            onClick()
                        })
                } else {
                    Modifier.clearAndSetSemantics { }
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        val dotColor = when {
            cinemaSurface && !enabled -> c.muted.copy(alpha = .35f)
            cinemaSurface -> lerp(c.foreground.copy(alpha = .82f), c.accent, focusAmt)
            else -> lerp(c.muted, c.accent, focusAmt)
        }
        Canvas(Modifier.size(18.dp)) {
            val r = this.size.minDimension * .085f
            val cy = this.size.height / 2f
            listOf(.18f, .5f, .82f).forEach { f ->
                drawCircle(dotColor, radius = r, center = Offset(this.size.width * f, cy))
            }
        }
    }
}

@Composable
internal fun PlayerIcon(
    icon: String, label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    active: Boolean = false, onFocused: () -> Unit = {},
    text: String? = null,
    size: Dp = if (LocalDeviceProfile.current.touchFirst) 48.dp else 44.dp,
    enabled: Boolean = true,
) {
    val c = LocalPrismColors.current
    var focused by remember { mutableStateOf(false) }
    val anim = rememberTransportButtonMotion(focused = focused, enabled = enabled, animDurationMs = 150, label = "icon focus")
    val focusAmt = anim.focusAmt.value
    val heartScale = remember { Animatable(1f) }
    val heartRing = remember { Animatable(0f) }
    var pendingHeartBurst by remember { mutableStateOf(false) }
    var pendingUnfavorite by remember { mutableStateOf(false) }
    LaunchedEffect(pendingHeartBurst) {
        if (pendingHeartBurst) {
            delay(1500)
            pendingHeartBurst = false
        }
    }
    LaunchedEffect(pendingUnfavorite) {
        if (pendingUnfavorite) {
            delay(1500)
            pendingUnfavorite = false
        }
    }
    LaunchedEffect(icon) {
        if (icon == "heartFilled" && pendingHeartBurst && anim.motion && anim.tier != AuraVisualTier.Lite) {
            pendingHeartBurst = false
            pendingUnfavorite = false
            launch {
                heartScale.snapTo(0.72f)
                heartScale.animateTo(1.32f, tween(135, easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)))
                heartScale.animateTo(0.93f, tween(95, easing = FastOutSlowInEasing))
                heartScale.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMedium))
            }
            launch {
                heartRing.snapTo(0f)
                heartRing.animateTo(1f, tween(440, easing = EaseOutCubic))
            }
        } else if (icon == "heart" && pendingUnfavorite && anim.motion && anim.tier != AuraVisualTier.Lite) {
            pendingUnfavorite = false
            pendingHeartBurst = false
            launch {
                heartScale.snapTo(0.86f)
                heartScale.animateTo(1f, tween(150, easing = FastOutSlowInEasing))
            }
        } else {
            if (icon != "heartFilled") pendingHeartBurst = false
            if (icon != "heart") pendingUnfavorite = false
        }
    }
    /* The gold hairline has to sit a step darker on porcelain or it disappears into the paper. */
    val idleAlpha = if (c.background.luminance() > .5f) .3f else .15f
    Box(
        modifier.size(size)
            .then(if (!enabled) Modifier.focusProperties { canFocus = false } else Modifier)
            .onFocusChanged { focused = it.isFocused; if (it.isFocused && enabled) onFocused() }
            .drawBehind {
                val p = heartRing.value
                if (p > .005f && p < .995f) {
                    val baseR = this.size.minDimension / 2f
                    val ringR = baseR * (.85f + .93f * p)
                    val ringAlpha = .68f * (1f - p) * (1f - p)
                    val strokeW = (1.8f - 1.1f * p).coerceAtLeast(.5f).dp.toPx()
                    drawCircle(
                        c.accent.copy(alpha = ringAlpha),
                        radius = ringR,
                        style = Stroke(strokeW),
                    )
                    val sparkAlpha = .82f * (1f - p)
                    val sparkStart = baseR * .92f
                    val sparkAngles = floatArrayOf(15f, 75f, 135f, 195f, 255f, 315f)
                    for (i in sparkAngles.indices) {
                        val rad = sparkAngles[i] * (PI.toFloat() / 180f)
                        val sparkEnd = baseR * (1.55f + if (i % 2 == 0) .12f else 0f)
                        val dist = sparkStart + (sparkEnd - sparkStart) * p
                        val dotR = (if (i % 2 == 0) 1.7f else 1.25f).dp.toPx() * (1f - .55f * p)
                        drawCircle(
                            c.accent.copy(alpha = sparkAlpha),
                            radius = dotR,
                            center = Offset(center.x + cos(rad) * dist, center.y + sin(rad) * dist),
                        )
                    }
                }
            }
            .graphicsLayer {
                val lift = if (anim.tier != AuraVisualTier.Lite && anim.motion) 1f + .06f * focusAmt else 1f
                val total = lift * anim.press.value
                scaleX = total
                scaleY = total
            }
            .clip(CircleShape)
            .background(c.accent.copy(alpha = .16f * focusAmt))
            .border((1f + focusAmt).dp, c.accent.copy(alpha = idleAlpha + (1f - idleAlpha) * focusAmt), CircleShape)
            .then(
                if (enabled) {
                    Modifier.hoverable(anim.hoverInteraction)
                        .semantics { contentDescription = label; selected = active }
                        .tvClickable({
                            if (icon == "heart") {
                                pendingHeartBurst = true
                                pendingUnfavorite = false
                            } else if (icon == "heartFilled") {
                                pendingUnfavorite = true
                                pendingHeartBurst = false
                            }
                            anim.triggerPress(if (icon.startsWith("heart")) .96f else .93f)
                            onClick()
                        })
                } else {
                    Modifier.clearAndSetSemantics { }
                }
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (text != null) {
            /* Two letters read as "this is a video", which a screen-with-a-play glyph does not
               at 20dp — it reads as "fullscreen" next to the real fullscreen mark. The disc and
               the focus ring are shared with the icon buttons so the row stays one rhythm. */
            Text(text, color = lerp(c.muted, c.accent, focusAmt), fontSize = 11.5f.sp,
                fontWeight = FontWeight.Medium, letterSpacing = .9.sp, maxLines = 1)
        } else {
            val glyphColor = if (icon == "heartFilled") c.accent else lerp(c.muted, c.accent, focusAmt)
            val glyphModifier = Modifier.size(if (icon.startsWith("heart")) 19.dp else 20.dp).let { base ->
                if (icon.startsWith("heart")) {
                    base.graphicsLayer {
                        scaleX = heartScale.value
                        scaleY = heartScale.value
                    }
                } else {
                    base
                }
            }
            Glyph(icon, glyphModifier, glyphColor)
        }
    }
}

@Composable
internal fun MvCircleButton(
    icon: String,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    size: Dp = if (LocalDeviceProfile.current.touchFirst) 48.dp else 44.dp,
) {
    val c = LocalPrismColors.current
    var focused by remember { mutableStateOf(false) }
    val anim = rememberTransportButtonMotion(focused = focused, enabled = enabled, animDurationMs = 150, label = "mv icon focus")
    val focusAmt = anim.focusAmt.value
    val idleAlpha = if (active) .45f else .18f
    Box(
        modifier.size(size)
            .focusProperties { canFocus = enabled }
            .onFocusChanged { focused = it.isFocused }
            .graphicsLayer {
                val lift = if (anim.tier != AuraVisualTier.Lite && anim.motion) 1f + .06f * focusAmt else 1f
                scaleX = lift * anim.press.value
                scaleY = lift * anim.press.value
            }
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = .28f))
            .background(c.accent.copy(alpha = maxOf(if (active) .12f else 0f, .18f * focusAmt)))
            .border((1f + focusAmt).dp, c.accent.copy(alpha = idleAlpha + (1f - idleAlpha) * focusAmt), CircleShape)
            .semantics { contentDescription = label; selected = active; if (!enabled) disabled() }
            .then(
                if (enabled) Modifier.hoverable(anim.hoverInteraction).tvClickable({
                    anim.triggerPress()
                    onClick()
                }) else Modifier
            ),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(
            icon,
            Modifier.size(20.dp),
            when {
                !enabled -> c.muted.copy(alpha = .35f)
                active -> c.accent
                else -> lerp(c.foreground.copy(alpha = .82f), c.accent, focusAmt)
            },
        )
    }
}

@Composable
internal fun PlayButton(
    playing: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onFocused: () -> Unit = {},
    enabled: Boolean = true,
    cinemaSurface: Boolean = false,
) {
    val c = LocalPrismColors.current
    var focused by remember { mutableStateOf(false) }
    val anim = rememberTransportButtonMotion(
        focused = focused,
        enabled = enabled,
        animDurationMs = 160,
        label = if (cinemaSurface) "mv play focus" else "play focus",
    )
    val focusAmt = anim.focusAmt.value
    val breatheActive = focused && playing && enabled && anim.tier != AuraVisualTier.Lite && anim.motion
    val breathState: State<Float>? = if (breatheActive) {
        rememberInfiniteTransition(label = if (cinemaSurface) "mv play breath" else "play breath").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(3200, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = if (cinemaSurface) "mv play breath phase" else "play breath phase",
        )
    } else null
    val ringWidth = (1.3f + .9f * focusAmt).dp
    val ringColor = lerp(c.accent.copy(alpha = .46f), lerp(c.accent, c.foreground, .28f), focusAmt)
    val iconColor = if (cinemaSurface && !enabled) c.muted.copy(alpha = .35f) else lerp(c.foreground, c.accent, focusAmt)
    val iconFadeMs = if (anim.motion && anim.tier != AuraVisualTier.Lite) 120 else 0
    Box(
        modifier.size(58.dp)
            .then(
                if (cinemaSurface) {
                    Modifier.focusProperties { canFocus = enabled }
                        .semantics { contentDescription = if (playing) "暂停" else "播放"; if (!enabled) disabled() }
                } else {
                    Modifier.pointerHoverIcon(PointerIcon.Hand)
                        .hoverable(anim.hoverInteraction)
                        .semantics { contentDescription = if (playing) "暂停" else "播放" }
                },
            )
            .onFocusChanged { focused = it.isFocused; if (it.isFocused && enabled) onFocused() }
            .drawBehind {
                // Read breathing animation inside draw phase so 60-120fps pulses never recompose.
                val breathPhase = breathState?.value ?: 0f
                val haloAlpha = if (breatheActive) .28f + .16f * breathPhase else if (enabled) .34f * focusAmt else 0f
                val haloScale = if (breatheActive) 1f + .045f * breathPhase else 1f
                if (haloAlpha > .005f) {
                    drawCircle(
                        c.accent.copy(alpha = haloAlpha),
                        radius = (size.minDimension / 2f) * haloScale,
                        style = Stroke(2.2.dp.toPx()),
                    )
                }
            }
            .clip(CircleShape)
            .then(
                if (cinemaSurface) {
                    if (enabled) Modifier.hoverable(anim.hoverInteraction).tvClickable({
                        anim.triggerPress()
                        onClick()
                    }) else Modifier
                } else {
                    Modifier.clickable(onClick = {
                        anim.triggerPress()
                        onClick()
                    })
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(52.dp)
                .graphicsLayer {
                    scaleX = anim.press.value
                    scaleY = anim.press.value
                }
                .clip(CircleShape)
                .drawBehind {
                    if (cinemaSurface) drawCircle(Color.Black.copy(alpha = .32f))
                    drawCircle(c.accent.copy(alpha = .08f * (1f - focusAmt)))
                    if (focusAmt > .005f) {
                        drawCircle(
                            Brush.radialGradient(
                                listOf(c.accent.copy(alpha = .28f * focusAmt), c.accent.copy(alpha = .14f * focusAmt)),
                            ),
                        )
                    }
                }
                .border(ringWidth, ringColor, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Crossfade(
                targetState = playing,
                animationSpec = tween(iconFadeMs),
                label = if (cinemaSurface) "mv play icon" else "play icon",
            ) { isPlaying ->
                Glyph(if (isPlaying) "pause" else "play", Modifier.size(20.dp), iconColor)
            }
        }
    }
}

private fun Modifier.playbackHudGlassSurface(shape: Shape, c: PrismColors, tier: AuraVisualTier): Modifier {
    val isLight = c.panel.luminance() > .5f
    val fill = if (isLight) c.panel.copy(alpha = .72f) else c.panel.copy(alpha = .50f)
    if (tier == AuraVisualTier.Lite) {
        val border = if (isLight) c.line.copy(alpha = .58f) else Color.White.copy(alpha = .16f)
        return this.clip(shape).background(fill, shape).border(1.dp, border, shape)
    }
    val sheen = Brush.verticalGradient(
        if (isLight) listOf(Color.White.copy(alpha = .40f), Color.Transparent)
        else listOf(Color.White.copy(alpha = .10f), Color.Transparent),
    )
    val rim = Brush.verticalGradient(
        if (isLight) listOf(Color.White.copy(alpha = .70f), c.line.copy(alpha = .42f))
        else listOf(Color.White.copy(alpha = .20f), Color.White.copy(alpha = .08f)),
    )
    return this.clip(shape)
        .background(fill, shape)
        .background(sheen, shape)
        .border(1.dp, rim, shape)
}

/**
 * Shared centered playback status HUD for Song Playback (Immersion / AmbientGallery) and MV Playback:
 * - Pure-icon circular emblem (`label.isBlank()`): fixed `72.dp` translucent circle with centered `28.dp`
 *   accent glyph so pause/play swaps stay pixel-locked at dead center with zero horizontal shift.
 * - Translucent glass pill (`label.isNotBlank()`): same light glass material with `30.dp` accent ring
 *   icon + `14.sp` text for feedback that requires wording (track skip, seek, speed, aspect, etc.).
 */
@Composable
internal fun PlaybackCenterHud(
    icon: String,
    label: String = "",
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    onClick: (() -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val interactiveModifier = Modifier
        .then(
            if (contentDescription != null) {
                Modifier.clearAndSetSemantics {
                    this.contentDescription = contentDescription
                    if (onClick != null) onClick { onClick(); true }
                }
            } else Modifier
        )
        .then(
            if (onClick != null) {
                Modifier.pointerHoverIcon(PointerIcon.Hand)
                    .pointerInput(onClick) { detectTapGestures { onClick() } }
            } else Modifier
        )

    if (label.isBlank()) {
        Box(
            modifier
                .size(72.dp)
                .playbackHudGlassSurface(CircleShape, c, tier)
                .then(interactiveModifier),
            contentAlignment = Alignment.Center,
        ) {
            Glyph(icon, Modifier.size(28.dp), c.accent)
        }
    } else {
        val pillShape = RoundedCornerShape(50)
        Row(
            modifier
                .playbackHudGlassSurface(pillShape, c, tier)
                .then(interactiveModifier)
                .padding(start = 10.dp, end = 20.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier.size(30.dp)
                    .clip(CircleShape)
                    .background(c.accent.copy(alpha = .12f))
                    .border(1.2.dp, c.accent.copy(alpha = .58f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(icon, Modifier.size(14.dp), c.accent)
            }
            Text(label, color = c.foreground.copy(alpha = .94f), fontSize = 14.sp, fontWeight = FontWeight.Medium)
        }
    }
}

/** Shared non-focusable touch/pointer icon button for playback menu headers. */
@Composable
internal fun PlaybackMenuHeaderIcon(
    icon: String,
    description: String,
    color: Color,
    onClick: () -> Unit,
) {
    val currentOnClick by rememberUpdatedState(onClick)
    val interaction = remember { MutableInteractionSource() }
    val hitSize = if (LocalDeviceProfile.current.touchFirst) 42.dp else 36.dp
    Box(
        Modifier.size(hitSize)
            .clip(CircleShape)
            .focusProperties { canFocus = false }
            .pointerHoverIcon(PointerIcon.Hand)
            .semantics {
                contentDescription = description
                onClick(label = description) { currentOnClick(); true }
            }
            .pointerTapWithPress(interactionSource = interaction) { currentOnClick() },
        contentAlignment = Alignment.Center,
    ) {
        Glyph(icon, Modifier.size(18.dp), color)
    }
}

/** Shared non-focusable touch/pointer hit target for horizontal stepper arrows in playback menus. */
@Composable
internal fun PlaybackMenuStepArrow(
    symbol: String,
    description: String,
    color: Color,
    enabled: Boolean,
    key: Any?,
    onStep: () -> Unit,
) {
    val currentStep by rememberUpdatedState(onStep)
    val interaction = remember { MutableInteractionSource() }
    val minHit = if (LocalDeviceProfile.current.touchFirst) 40.dp else 34.dp
    Box(
        Modifier.sizeIn(minWidth = minHit, minHeight = minHit)
            .clip(RoundedCornerShape(8.dp))
            .focusProperties { canFocus = false }
            .semantics(mergeDescendants = true) {
                contentDescription = description
                if (!enabled) disabled()
                else onClick(label = description) { currentStep(); true }
            }
            .then(
                if (enabled) {
                    Modifier.pointerHoverIcon(PointerIcon.Hand)
                        .pointerTapWithPress(key = key, interactionSource = interaction) { currentStep() }
                } else {
                    Modifier.pointerInput(key) { detectTapGestures { } }
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(symbol, color = color, fontSize = 18.sp)
    }
}

@Composable
internal fun PrismLoadingSkeleton(label: String, animate: Boolean = LocalAuraMotion.current) {
    val c = LocalPrismColors.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val phase = remember { Animatable(0f) }
    val shine = remember(c.foreground) {
        Brush.horizontalGradient(listOf(Color.Transparent, c.foreground.copy(alpha = .16f), Color.Transparent))
    }
    LaunchedEffect(animate, lifecycle) {
        if (animate) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            phase.snapTo(0f)
            phase.animateTo(1f, infiniteRepeatable(tween(1800, easing = LinearEasing), RepeatMode.Restart))
        }
    }
    Column(
        Modifier.widthIn(max = 340.dp).fillMaxWidth(.8f).semantics { contentDescription = label },
        verticalArrangement = Arrangement.spacedBy(22.dp), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        listOf(.72f, .92f, .54f).forEach { width ->
            Box(Modifier.fillMaxWidth(width).height(14.dp).clip(RoundedCornerShape(7.dp))
                .background(c.foreground.copy(alpha = .075f))) {
                if (animate) Box(Modifier.fillMaxSize().graphicsLayer {
                    // Cache only this small strip. A frame changes its transform, not its
                    // gradient, layout or text. The parent clips it to the rounded placeholder.
                    compositingStrategy = CompositingStrategy.Offscreen
                    translationX = (phase.value * 2f - 1f) * size.width
                }.background(shine))
            }
        }
    }
}

/* One target, one verdict: this capsule says what is playing and opens the player. Every
   transport button that used to live here split focus into five stops for one job. */
@Composable
fun PrismMiniPlayer(
    song: Song?, playing: Boolean, progress: () -> Float, lyrics: List<LyricLine>, lyricPosition: () -> Long, showLyric: Boolean,
    onOpen: () -> Unit, onToggle: () -> Unit,
    openFocus: FocusRequester,
    upTarget: () -> FocusAnchor? = { null },
    upMemory: MutableState<FocusRequester?>? = null,
    upRestore: (() -> Boolean)? = null,
    playbackSource: Song? = null,
    visible: Boolean = true,
    playbackMessage: String = "",
) {
    val readLyricPosition by rememberUpdatedState(lyricPosition)
    val line by remember(lyrics, showLyric, visible) {
        derivedStateOf(structuralEqualityPolicy()) {
            if (showLyric && visible) lyrics.lineIndexAt(readLyricPosition()) else -1
        }
    }
    val lyric = lyrics.getOrNull(line)?.text.orEmpty()
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    var focused by remember { mutableStateOf(false) }
    val light by animateFloatAsState(if (focused) 1f else 0f, tween(if (motion) 180 else 0), label = "capsule light")
    val shape = RoundedCornerShape(50)
    val toPageEntry = Modifier.focusProperties { upTarget()?.takeIf { it.attached }?.let { up = it.requester } }
    val upMemoryRoute = Modifier.onPreviewKeyEvent { event ->
        if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp) {
            if (upRestore?.invoke() == true) return@onPreviewKeyEvent true
            val target = upMemory?.value
            if (target != null && runCatching { target.requestFocus() }.getOrDefault(false)) return@onPreviewKeyEvent true
        }
        false
    }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
        Box(
            Modifier.widthIn(max = if (showLyric) 520.dp else 300.dp).fillMaxWidth().height(48.dp)
                .graphicsLayer { translationY = -2.dp.toPx() * light }
                .drawWithContent {
                    drawContent()
                    if (light <= 0f) return@drawWithContent
                    val stroke = 1.dp.toPx()
                    drawRoundRect(
                        c.accent.copy(alpha = .5f * light),
                        topLeft = Offset(stroke / 2f, stroke / 2f),
                        size = Size(size.width - stroke, size.height - stroke),
                        cornerRadius = CornerRadius(size.height / 2f), style = Stroke(stroke),
                    )
                    /* Focus is light, not a border: three fading rings outside the shape read
                       as the capsule warming up rather than being outlined. */
                    for (k in 1..3) {
                        val pad = 2.dp.toPx() * k
                        drawRoundRect(
                            c.accent.copy(alpha = .07f * light / k),
                            topLeft = Offset(-pad, -pad),
                            size = Size(size.width + pad * 2, size.height + pad * 2),
                            cornerRadius = CornerRadius(size.height / 2f + pad),
                            style = Stroke(2.dp.toPx()),
                        )
                    }
                }
                .focusRequester(openFocus).then(toPageEntry)
                .onFocusChanged { focused = it.isFocused }
                /* No menu of its own: the Menu key must not fall through to 暂停. */
                .onPreviewKeyEvent { it.key == Key.Menu && it.type == KeyEventType.KeyDown }
                .then(upMemoryRoute)
                .clip(shape).background(c.panel.copy(alpha = .97f))
                .semantics { contentDescription = if (song == null) "搜索音乐" else "打开正在播放" }
                .tvClickable(onOpen, if (song == null) null else onToggle),
        ) {
            Row(
                Modifier.fillMaxSize().padding(start = 6.dp, end = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CoverArt(song, Modifier.size(36.dp), 18.dp, sampleSize = 128)
                Spacer(Modifier.width(12.dp))
                if (song == null) {
                    Text("此刻，适合听点什么？", color = c.foreground, fontSize = 14.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                } else if (playbackMessage.isEmpty() && showLyric && lyric.isNotBlank()) {
                    Text(
                        lyric, color = c.foreground.copy(alpha = .92f), fontSize = 14.sp, maxLines = 1,
                        modifier = Modifier.weight(1f).focusedMarquee(focused),
                    )
                } else {
                    Column(Modifier.weight(1f)) {
                        Text(song.title, color = c.foreground, fontSize = 14.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                        Text(
                            playbackMessage.ifBlank { song.artist.ifBlank { (playbackSource ?: song).sourceLabel } },
                            color = c.muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (song != null) {
                    Spacer(Modifier.width(12.dp))
                    NowPlayingBars(c.accent, Modifier.height(13.dp), barWidth = 2.5.dp, active = playing)
                    Spacer(Modifier.width(10.dp))
                    Glyph("chevR", Modifier.size(11.dp), c.accent.copy(alpha = .28f + .62f * light))
                }
            }
            AuraProgress(progress = progress, height = 2.dp, modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 24.dp))
        }
    }
}

/* 一条直轨，但让它有生命：未播段是可数的短刻度（还没录上去的音轨），已播段是实心金线，
   线尾拖一小段彗尾，接缝一颗会呼吸的点，播放时还有一道很淡的光沿已播段扫过去。
   这些都是叠加在「播到哪了」之上的细部，读数永远优先——所以轨道本体始终是平直的。 */
@Composable
internal fun ProgressRail(progress: () -> Float, focused: Boolean, playing: Boolean, modifier: Modifier = Modifier, buffered: (() -> Float)? = null) {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    val thick by animateDpAsState(if (focused) 3.dp else 2.dp, tween(if (motion) 180 else 0), label = "rail thickness")
    val knob by animateDpAsState(if (focused) 13.dp else 7.dp, tween(if (motion) 180 else 0), label = "rail knob")
    val cycle by if (motion && playing) rememberInfiniteTransition(label = "rail").animateFloat(
        0f, 1f, infiniteRepeatable(tween(5600, easing = LinearEasing)), label = "rail cycle",
    ) else remember { mutableFloatStateOf(0f) }
    Spacer(modifier.fillMaxHeight().graphicsLayer().drawWithCache {
        val tickDash = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 5.dp.toPx()))
        val playedColors = listOf(c.accent.copy(alpha = .85f), lerp(c.accent, Color.White, .32f))
        val tailColors = listOf(Color.Transparent, c.foreground.copy(alpha = .22f))
        val sweepColors = listOf(Color.Transparent, Color.White.copy(alpha = .12f), Color.Transparent)
        val glowColors = listOf(c.accent.copy(alpha = .34f), c.accent.copy(alpha = .10f), Color.Transparent)
        val tailLen = 52.dp.toPx()
        onDrawBehind {
            val y = size.height / 2f
            // The controller already supplies a continuous playhead. Observe it in drawing,
            // without recomposing this component or repeatedly retargeting a lagging tween.
            val end = size.width * progress().coerceIn(0f, 1f)
            val w = thick.toPx()
            buffered?.let { read ->
                val available = size.width * read().coerceIn(0f, 1f)
                if (available > end) drawLine(c.foreground.copy(alpha = .25f), Offset(end, y), Offset(available, y), w, StrokeCap.Round)
            }
            val breath = 1f + .16f * sin(cycle * 4f * PI.toFloat())

            drawLine(
                c.foreground.copy(alpha = if (focused) .24f else .16f),
                Offset(end, y), Offset(size.width, y), w * .8f, StrokeCap.Round,
                pathEffect = tickDash,
            )
            if (end > .5f) {
                drawLine(
                    Brush.horizontalGradient(playedColors, startX = 0f, endX = end.coerceAtLeast(1f)),
                    Offset(0f, y), Offset(end, y), w, StrokeCap.Round,
                )
                // 彗尾：端头后面一小段更亮，眼睛先落在这里
                if (end > tailLen) {
                    drawLine(
                        Brush.horizontalGradient(tailColors, startX = end - tailLen, endX = end),
                        Offset(end - tailLen, y), Offset(end, y), w, StrokeCap.Round,
                    )
                }
                // 扫光：只在播放时，且只在已经播过的那一段里走，不越过接缝
                if (motion && playing && end > w * 8) {
                    val band = size.width * .07f
                    val x = end * (cycle * 1.3f - .15f)
                    clipRect(0f, y - w * 2.2f, end, y + w * 2.2f) {
                        drawRect(
                            Brush.horizontalGradient(sweepColors, startX = x - band, endX = x + band),
                            topLeft = Offset(0f, y - w * 2.2f), size = Size(end, w * 4.4f),
                        )
                    }
                }
            }
            val glowR = knob.toPx() * (if (focused) 1.9f else 1.5f) * breath
            drawCircle(
                Brush.radialGradient(glowColors, center = Offset(end, y), radius = glowR),
                radius = glowR, center = Offset(end, y),
            )
            drawCircle(c.foreground, radius = knob.toPx() / 2f, center = Offset(end, y))
        }
    })
}
