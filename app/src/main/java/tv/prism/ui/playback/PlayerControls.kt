package tv.prism.ui.playback

import android.os.SystemClock
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.tv.material3.Text
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalAuraFrameClock
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.intervalMsToClockFps
import tv.prism.ui.widgets.rememberAuraFrameTimeMs
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PointerHoverGate
import tv.prism.ui.widgets.PrismColors
import tv.prism.ui.widgets.pointerTapWithPress
import tv.prism.ui.widgets.rememberVisualFocusActive
import tv.prism.ui.widgets.rememberVisualHoverActive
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

internal fun computePlayheadIntervalMs(
    visible: Boolean,
    gallery: Boolean,
    lyricsVisiblyMounted: Boolean,
    hasWordLyrics: Boolean,
    timedLyrics: Boolean,
    controlsVisible: Boolean,
    l2Bar: Boolean,
    menuOpen: Boolean,
    popupOpen: Boolean,
    tier: AuraVisualTier,
): Long = when {
    !visible -> 250L
    gallery -> if (l2Bar) 100L else 250L
    lyricsVisiblyMounted && hasWordLyrics -> if (menuOpen || popupOpen || tier == AuraVisualTier.Lite) 33L else 0L
    lyricsVisiblyMounted && timedLyrics -> if (menuOpen || popupOpen || tier == AuraVisualTier.Lite) 80L else 50L
    controlsVisible || l2Bar -> if (tier == AuraVisualTier.Lite) 160L else 100L
    else -> 250L
}

@Composable
internal fun rememberPlaybackPosition(
    songKey: String?, position: () -> Long, playing: Boolean, readPosition: () -> Long,
    frameIntervalMs: Long = 0L,
): MutableLongState {
    val readSaved by rememberUpdatedState(position)
    val readCurrent by rememberUpdatedState(readPosition)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val sharedClock = LocalAuraFrameClock.current
    val clock = remember(songKey) {
        mutableLongStateOf(if (playing) readPosition() else position())
    }
    if (sharedClock != null) {
        val targetFps = if (playing) intervalMsToClockFps(frameIntervalMs) else 0
        val frameTime = rememberAuraFrameTimeMs(active = playing, targetFps = targetFps, runWhileStarted = true)
        LaunchedEffect(songKey, playing, lifecycle, frameIntervalMs, sharedClock) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                if (playing) {
                    clock.longValue = readCurrent()
                    val minGapMs = (frameIntervalMs - 3L).coerceAtLeast(0L)
                    var lastSampled = frameTime.value
                    snapshotFlow { frameTime.value }.collect { now ->
                        if (minGapMs <= 0L || (now - lastSampled) >= minGapMs) {
                            lastSampled = now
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
    onTouchActivity: (() -> Unit)? = null,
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
                if (event.changes.any { it.type == PointerType.Touch }) {
                    onTouchActivity?.invoke()
                }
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

internal class TransportButtonMotion(
    val hoverInteraction: MutableInteractionSource,
    val focusAmt: State<Float>,
    val liftAmt: State<Float>,
    val activeFocus: Boolean,
    val anchoredFocus: Boolean,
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
internal fun rememberTransportButtonMotion(
    focused: Boolean,
    enabled: Boolean,
    animDurationMs: Int,
    label: String,
): TransportButtonMotion {
    val motion = LocalAuraMotion.current
    val tier = LocalAuraVisualTier.current
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val suppressForTouch = PointerHoverGate.touchActive &&
        LocalInputModeManager.current.inputMode == InputMode.Touch
    val activeFocus = enabled && rememberVisualFocusActive(focused)
    val anchoredFocus = enabled && focused && !windowFocused && !suppressForTouch
    val hoverInteraction = remember { MutableInteractionSource() }
    val rawHovered by hoverInteraction.collectIsHoveredAsState()
    val activeHover = enabled && rememberVisualHoverActive(rawHovered)
    val targetFocus = when {
        activeFocus -> 1f
        activeHover -> 0.45f
        else -> 0f
    }
    val targetLift = if (activeFocus) 1f else 0f
    val animMs = if (tier == AuraVisualTier.Lite || !motion) 0 else animDurationMs
    val focusAmt = animateFloatAsState(targetFocus, tween(animMs, easing = FastOutSlowInEasing), label = label)
    val liftAmt = animateFloatAsState(targetLift, tween(animMs, easing = FastOutSlowInEasing), label = "$label lift")
    val press = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    return remember(hoverInteraction, focusAmt, liftAmt, activeFocus, anchoredFocus, press, scope, motion, tier) {
        TransportButtonMotion(hoverInteraction, focusAmt, liftAmt, activeFocus, anchoredFocus, press, scope, motion, tier)
    }
}

@Composable
internal fun PlayerQuietBackButton(
    onClick: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    contentDescription: String = "返回",
    showLabel: Boolean = false,
    touchTarget: Boolean = LocalDeviceProfile.current.touchFirst,
) {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    val tier = LocalAuraVisualTier.current
    val hitSize = if (touchTarget) LocalPrismViewport.current.playerTouchTarget else 40.dp
    val currentOnClick by rememberUpdatedState(onClick)
    val interaction = remember { MutableInteractionSource() }
    val rawHovered by interaction.collectIsHoveredAsState()
    val hovered = rememberVisualHoverActive(rawHovered)
    val hoverAmt by animateFloatAsState(
        if (enabled && hovered) 1f else 0f,
        tween(if (tier == AuraVisualTier.Lite || !motion) 0 else 140, easing = FastOutSlowInEasing),
        label = "quiet back hover",
    )
    val shape = if (showLabel) RoundedCornerShape(10.dp) else CircleShape
    val tint = lerp(c.foreground.copy(alpha = .78f), c.focus, hoverAmt)
    Box(
        modifier
            .then(
                if (showLabel) Modifier.height(hitSize).widthIn(min = hitSize)
                else Modifier.size(hitSize),
            )
            .focusProperties { canFocus = false }
            .clip(shape)
            .background(c.lift.copy(alpha = c.lift.alpha * hoverAmt * 1.4f))
            .then(
                if (enabled) {
                    Modifier.hoverable(interaction)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            this.contentDescription = contentDescription
                            onClick { currentOnClick(); true }
                        }
                        .pointerTapWithPress(interactionSource = interaction) { currentOnClick() }
                } else {
                    Modifier.clearAndSetSemantics { }
                },
            )
            .then(if (showLabel) Modifier.padding(horizontal = 8.dp) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (showLabel) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Glyph("back", Modifier.size(16.dp), tint)
                Text(
                    text = contentDescription,
                    color = tint,
                    fontSize = 13.5.sp,
                    fontFamily = FontFamily.SansSerif,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }
        } else {
            Glyph("back", Modifier.size(19.dp), tint)
        }
    }
}

@Composable
internal fun ClockText(clock: State<Long>, duration: Long, forward: Boolean) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val spacious = !viewport.isCompactWidth && !viewport.isShortHeight
    val seconds by remember(clock, duration, forward) {
        derivedStateOf(structuralEqualityPolicy()) { (if (forward) clock.value.coerceAtLeast(0) else duration) / 1000 }
    }
    Text(
        formatPlayerClock(seconds * 1000),
        color = c.foreground.copy(alpha = if (spacious) .82f else .72f),
        fontSize = if (spacious) 14.sp else 12.sp,
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        style = TextStyle(fontFeatureSettings = "tnum"),
        maxLines = 1,
    )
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
    val liftAmt = anim.liftAmt.value
    val focusColor = if (cinemaSurface) Color(0xFFFFFDF6) else c.focus
    val ringAlpha = when {
        anim.anchoredFocus -> .24f
        cinemaSurface -> .18f + .82f * liftAmt
        else -> liftAmt
    }
    val washAlpha = when {
        anim.anchoredFocus -> .03f
        cinemaSurface -> .09f * focusAmt
        else -> (if (c.isLight) .055f else .075f) * focusAmt
    }
    val ringWidth = when {
        anim.anchoredFocus -> 1.dp
        liftAmt > 0.01f -> 2.dp
        else -> 1.dp
    }
    Box(
        modifier.size(size)
            .then(if (cinemaSurface) Modifier.focusProperties { canFocus = enabled } else if (!enabled) Modifier.focusProperties { canFocus = false } else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .graphicsLayer {
                scaleX = anim.press.value
                scaleY = anim.press.value
            }
            .clip(CircleShape)
            .then(if (cinemaSurface) Modifier.background(Color.Black.copy(alpha = .28f)) else Modifier)
            .background(focusColor.copy(alpha = washAlpha))
            .then(
                if (ringAlpha > .01f) Modifier.border(ringWidth, focusColor.copy(alpha = ringAlpha), CircleShape)
                else Modifier,
            )
            .then(
                if (cinemaSurface) {
                    Modifier.semantics {
                        role = Role.Button
                        contentDescription = "更多"
                        if (!enabled) disabled()
                    }.then(
                        if (enabled) {
                            Modifier.hoverable(anim.hoverInteraction).tvClickable(
                                onClick = {
                                    anim.triggerPress()
                                    onClick()
                                },
                                role = Role.Button,
                            )
                        } else Modifier,
                    )
                } else if (enabled) {
                    Modifier.hoverable(anim.hoverInteraction)
                        .semantics { contentDescription = "更多" }
                        .tvClickable(
                            onClick = {
                                anim.triggerPress()
                                onClick()
                            },
                            role = Role.Button,
                        )
                } else {
                    Modifier.clearAndSetSemantics { }
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        val dotColor = when {
            cinemaSurface && !enabled -> c.muted.copy(alpha = .35f)
            cinemaSurface -> lerp(Color.White.copy(alpha = .82f), focusColor, focusAmt)
            else -> lerp(c.foreground.copy(alpha = .78f), focusColor, focusAmt)
        }
        val dotBoxSize = if (size < 34.dp) 15.dp else 18.dp
        Canvas(Modifier.size(dotBoxSize)) {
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
    active: Boolean? = null, onFocused: () -> Unit = {},
    text: String? = null,
    size: Dp = if (LocalDeviceProfile.current.touchFirst) 48.dp else 44.dp,
    enabled: Boolean = true,
) {
    val c = LocalPrismColors.current
    val shortViewport = LocalPrismViewport.current.isShortHeight
    var focused by remember { mutableStateOf(false) }
    val anim = rememberTransportButtonMotion(focused = focused, enabled = enabled, animDurationMs = 150, label = "icon focus")
    val focusAmt = anim.focusAmt.value
    val liftAmt = anim.liftAmt.value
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
                heartScale.snapTo(0.90f)
                heartScale.animateTo(1.12f, tween(110, easing = EaseOutCubic))
                heartScale.animateTo(1f, tween(130, easing = FastOutSlowInEasing))
            }
            launch {
                heartRing.snapTo(0f)
                heartRing.animateTo(1f, tween(260, easing = EaseOutCubic))
            }
        } else if (icon == "heart" && pendingUnfavorite && anim.motion && anim.tier != AuraVisualTier.Lite) {
            pendingUnfavorite = false
            pendingHeartBurst = false
            launch {
                heartScale.snapTo(0.90f)
                heartScale.animateTo(1f, tween(140, easing = FastOutSlowInEasing))
            }
        } else {
            if (icon != "heartFilled") pendingHeartBurst = false
            if (icon != "heart") pendingUnfavorite = false
        }
    }
    /* Room 06.3 borderless transport icon: crisp `c.focus` 2dp ring + subtle neutral wash on focus,
       while active/favorite state (`heartFilled` / `active == true`) stays champagne gold `c.accent`. */
    val ringAlpha = if (anim.anchoredFocus) .24f else liftAmt
    val washAlpha = if (anim.anchoredFocus) .03f else (if (c.isLight) .055f else .075f) * focusAmt
    Box(
        modifier.size(size)
            .then(if (!enabled) Modifier.focusProperties { canFocus = false } else Modifier)
            .onFocusChanged { focused = it.isFocused; if (it.isFocused && enabled) onFocused() }
            .drawBehind {
                val p = heartRing.value
                if (p > .005f && p < .995f) {
                    val baseR = this.size.minDimension / 2f
                    val ringR = baseR * (.88f + .44f * p)
                    val ringAlphaBurst = .56f * (1f - p) * (1f - p)
                    val strokeW = (1.6f - .9f * p).coerceAtLeast(.5f).dp.toPx()
                    drawCircle(
                        c.accent.copy(alpha = ringAlphaBurst),
                        radius = ringR,
                        style = Stroke(strokeW),
                    )
                    if (!shortViewport) {
                        val sparkAlpha = .68f * (1f - p)
                        val sparkStart = baseR * .90f
                        val sparkAngles = floatArrayOf(15f, 75f, 135f, 195f, 255f, 315f)
                        for (i in sparkAngles.indices) {
                            val rad = sparkAngles[i] * (PI.toFloat() / 180f)
                            val sparkEnd = baseR * (1.22f + if (i % 2 == 0) .08f else 0f)
                            val dist = sparkStart + (sparkEnd - sparkStart) * p
                            val dotR = (if (i % 2 == 0) 1.5f else 1.1f).dp.toPx() * (1f - .55f * p)
                            drawCircle(
                                c.accent.copy(alpha = sparkAlpha),
                                radius = dotR,
                                center = Offset(center.x + cos(rad) * dist, center.y + sin(rad) * dist),
                            )
                        }
                    }
                }
            }
            .graphicsLayer {
                scaleX = anim.press.value
                scaleY = anim.press.value
            }
            .clip(CircleShape)
            .background(c.focus.copy(alpha = washAlpha))
            .then(
                if (ringAlpha > .01f) Modifier.border(if (anim.anchoredFocus) 1.dp else 2.dp, c.focus.copy(alpha = ringAlpha), CircleShape)
                else Modifier,
            )
            .then(
                if (enabled) {
                    Modifier.hoverable(anim.hoverInteraction)
                        .semantics {
                            contentDescription = label
                            if (active != null) selected = active
                        }
                        .tvClickable(
                            onClick = {
                                if (icon == "heart") {
                                    pendingHeartBurst = true
                                    pendingUnfavorite = false
                                } else if (icon == "heartFilled") {
                                    pendingUnfavorite = true
                                    pendingHeartBurst = false
                                }
                                anim.triggerPress(if (icon.startsWith("heart")) .96f else .93f)
                                onClick()
                            },
                            role = Role.Button,
                        )
                } else {
                    Modifier.clearAndSetSemantics { }
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (text != null) {
            Text(text, color = lerp(c.foreground.copy(alpha = .78f), c.focus, focusAmt), fontSize = if (size < 34.dp) 10.5.sp else 11.5.sp,
                fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, letterSpacing = .6.sp, maxLines = 1)
        } else {
            val restColor = when {
                icon == "heartFilled" || active == true -> c.accent
                icon == "prev" || icon == "next" -> c.foreground.copy(alpha = .92f)
                else -> c.foreground.copy(alpha = .78f)
            }
            val glyphColor = if (icon == "heartFilled" || active == true) c.accent else lerp(restColor, c.focus, focusAmt)
            val baseGlyphSize = when {
                size < 34.dp -> 16.dp
                icon.startsWith("heart") -> 19.dp
                else -> 20.dp
            }
            val glyphModifier = Modifier.size(baseGlyphSize).let { base ->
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
    active: Boolean? = null,
    size: Dp = if (LocalDeviceProfile.current.touchFirst) 48.dp else 44.dp,
) {
    val c = LocalPrismColors.current
    val isActive = active == true
    var focused by remember { mutableStateOf(false) }
    val anim = rememberTransportButtonMotion(focused = focused, enabled = enabled, animDurationMs = 150, label = "mv icon focus")
    val focusAmt = anim.focusAmt.value
    val liftAmt = anim.liftAmt.value
    val focusColor = Color(0xFFFFFDF6)
    val borderColor = when {
        liftAmt > 0.01f -> focusColor.copy(alpha = (.18f + .82f * liftAmt).coerceIn(0f, 1f))
        anim.anchoredFocus -> focusColor.copy(alpha = .24f)
        isActive -> c.accent.copy(alpha = .45f)
        else -> Color.White.copy(alpha = .18f)
    }
    val borderWidth = if (liftAmt > 0.01f) 2.dp else 1.dp
    val focusWashAlpha = if (anim.anchoredFocus) .03f else .09f * focusAmt
    Box(
        modifier.size(size)
            .focusProperties { canFocus = enabled }
            .onFocusChanged { focused = it.isFocused }
            .graphicsLayer {
                scaleX = anim.press.value
                scaleY = anim.press.value
            }
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = .28f))
            .then(if (isActive) Modifier.background(c.accent.copy(alpha = .12f)) else Modifier)
            .background(focusColor.copy(alpha = focusWashAlpha))
            .border(borderWidth, borderColor, CircleShape)
            .semantics {
                role = Role.Button
                contentDescription = label
                if (active != null) selected = active
                if (!enabled) disabled()
            }
            .then(
                if (enabled) Modifier.hoverable(anim.hoverInteraction).tvClickable(
                    onClick = {
                        anim.triggerPress()
                        onClick()
                    },
                    role = Role.Button,
                ) else Modifier,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(
            icon,
            Modifier.size(if (size < 34.dp) 16.dp else 20.dp),
            when {
                !enabled -> c.muted.copy(alpha = .35f)
                isActive -> c.accent
                else -> lerp(Color.White.copy(alpha = .82f), focusColor, focusAmt)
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
    size: Dp = 58.dp,
    retry: Boolean = false,
) {
    val c = LocalPrismColors.current
    var focused by remember { mutableStateOf(false) }
    val anim = rememberTransportButtonMotion(
        focused = focused,
        enabled = enabled,
        animDurationMs = 160,
        label = if (cinemaSurface) "mv play focus" else "play focus",
    )
    val liftAmt = anim.liftAmt.value
    /* Room 06.3 solid primary orb (`c.strong`) with dedicated `c.focus` outer ring separated by a clean gap. */
    val restFill = if (cinemaSurface) Color.White else c.strong
    val restGlyph = if (cinemaSurface) Color(0xFF141418) else c.background
    val focusRingColor = if (cinemaSurface) Color(0xFFFFFDF6) else c.focus
    val discFill = when {
        cinemaSurface && !enabled -> Color.White.copy(alpha = .32f)
        anim.anchoredFocus -> restFill.copy(alpha = .84f)
        else -> restFill
    }
    val iconColor = when {
        cinemaSurface && !enabled -> Color(0xFF141418).copy(alpha = .55f)
        else -> restGlyph
    }
    val outerRingAlpha = when {
        anim.anchoredFocus -> .24f
        enabled -> liftAmt
        else -> 0f
    }
    val iconFadeMs = if (anim.motion && anim.tier != AuraVisualTier.Lite) 120 else 0
    val innerSize = (size - 8.dp).coerceAtLeast(30.dp)
    val buttonState = when {
        retry -> "retry"
        playing -> "pause"
        else -> "play"
    }
    val buttonLabel = when (buttonState) {
        "retry" -> "重试"
        "pause" -> "暂停"
        else -> "播放"
    }
    Box(
        modifier.size(size)
            .then(
                if (cinemaSurface) {
                    Modifier.focusProperties { canFocus = enabled }
                } else {
                    Modifier.then(if (!enabled) Modifier.focusProperties { canFocus = false } else Modifier)
                        .pointerHoverIcon(PointerIcon.Hand)
                },
            )
            .semantics {
                role = Role.Button
                contentDescription = buttonLabel
                if (!enabled) disabled()
            }
            .onFocusChanged { focused = it.isFocused; if (it.isFocused && enabled) onFocused() }
            .drawBehind {
                if (outerRingAlpha > .01f) {
                    val strokeW = (if (anim.anchoredFocus) 1.dp else 2.dp).toPx()
                    drawCircle(
                        color = focusRingColor.copy(alpha = outerRingAlpha),
                        radius = (this.size.minDimension - strokeW) / 2f,
                        style = Stroke(strokeW),
                    )
                }
            }
            .clip(CircleShape)
            .then(
                if (enabled) Modifier.hoverable(anim.hoverInteraction).tvClickable(
                    onClick = {
                        anim.triggerPress()
                        onClick()
                    },
                    role = Role.Button,
                ) else Modifier,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(innerSize)
                .graphicsLayer {
                    scaleX = anim.press.value
                    scaleY = anim.press.value
                }
                .drawBehind {
                    if (anim.tier != AuraVisualTier.Lite && !anim.anchoredFocus) {
                        drawCircle(
                            color = Color.Black.copy(alpha = if (c.isLight) .12f else .20f),
                            radius = this.size.minDimension * .50f,
                            center = Offset(center.x, center.y + 2.5.dp.toPx()),
                        )
                    }
                    drawCircle(discFill)
                }
                .clip(CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            val playGlyphSize = if (size < 42.dp) 16.dp else 21.dp
            val retryGlyphSize = if (size < 42.dp) 18.dp else 24.dp
            Crossfade(
                targetState = buttonState,
                animationSpec = tween(iconFadeMs),
                label = if (cinemaSurface) "mv play icon" else "play icon",
            ) { state ->
                if (state == "retry") {
                    Glyph("refresh", Modifier.size(retryGlyphSize), iconColor)
                } else {
                    Glyph(state, Modifier.size(playGlyphSize), iconColor)
                }
            }
        }
    }
}

private fun Modifier.playbackHudGlassSurface(shape: Shape, c: PrismColors, tier: AuraVisualTier): Modifier {
    val isLight = c.isLight
    val fill = if (isLight) c.panel.copy(alpha = .88f) else c.panel.copy(alpha = .84f)
    val border = if (isLight) c.line else Color.White.copy(alpha = if (tier == AuraVisualTier.Lite) .14f else .12f)
    return this.clip(shape).background(fill, shape).border(1.dp, border, shape)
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
    val currentOnClick by rememberUpdatedState(onClick)
    val interactiveModifier = Modifier.then(
        if (onClick != null) {
            Modifier.focusProperties { canFocus = false }
                .pointerHoverIcon(PointerIcon.Hand)
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    if (contentDescription != null) {
                        this.contentDescription = contentDescription
                    }
                    onClick { currentOnClick?.invoke(); true }
                }
                .pointerTapWithPress(key = onClick) { currentOnClick?.invoke() }
        } else if (contentDescription != null) {
            Modifier.clearAndSetSemantics {
                this.contentDescription = contentDescription
            }
        } else {
            Modifier
        },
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
            Text(label, color = c.foreground.copy(alpha = .94f), fontSize = 14.sp, fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium)
        }
    }
}

/** Shared non-focusable touch/pointer icon button for playback menu headers. */
@Composable
internal fun PlaybackMenuHeaderIcon(
    icon: String,
    description: String,
    color: Color,
    focused: Boolean = false,
    onClick: () -> Unit,
) {
    val c = LocalPrismColors.current
    val currentOnClick by rememberUpdatedState(onClick)
    val interaction = remember { MutableInteractionSource() }
    val hitSize = if (LocalDeviceProfile.current.touchFirst) 42.dp else 36.dp
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val activeFocus = rememberVisualFocusActive(focused)
    val anchoredFocus = focused && !windowFocused
    Box(
        Modifier.size(hitSize)
            .clip(CircleShape)
            .then(
                when {
                    activeFocus -> Modifier.background(c.focus.copy(alpha = if (c.isLight) .055f else .075f), CircleShape)
                        .border(2.dp, c.focus, CircleShape)
                    anchoredFocus -> Modifier.border(1.dp, c.focus.copy(alpha = .24f), CircleShape)
                    else -> Modifier
                },
            )
            .focusProperties { canFocus = false }
            .pointerHoverIcon(PointerIcon.Hand)
            .semantics {
                role = Role.Button
                contentDescription = description
                if (focused) selected = true
                onClick(label = description) { currentOnClick(); true }
            }
            .pointerTapWithPress(interactionSource = interaction) { currentOnClick() },
        contentAlignment = Alignment.Center,
    ) {
        Glyph(icon, Modifier.size(18.dp), if (activeFocus) c.focus else color)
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
    minHitSize: Dp? = null,
    onStep: () -> Unit,
) {
    val currentStep by rememberUpdatedState(onStep)
    val interaction = remember { MutableInteractionSource() }
    val minHit = minHitSize ?: if (LocalDeviceProfile.current.touchFirst) 40.dp else 34.dp
    Box(
        Modifier.sizeIn(minWidth = minHit, minHeight = minHit)
            .clip(RoundedCornerShape(8.dp))
            .focusProperties { canFocus = false }
            .semantics(mergeDescendants = true) {
                role = Role.Button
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
