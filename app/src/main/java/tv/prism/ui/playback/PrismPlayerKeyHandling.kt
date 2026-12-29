package tv.prism.ui.playback

import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import tv.prism.playback.PlaybackPhase
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.widgets.PrismConfirmKeys
import tv.prism.ui.widgets.requestAfterScroll

@Composable
internal fun PrismPlayerFocusEffects(
    visualMode: PlayerVisualMode,
    fullVisual: Boolean,
    inTouchMode: Boolean,
    visible: Boolean,
    mvOpen: Boolean,
    popupOpen: Boolean,
    menuOpen: Boolean,
    controlsVisible: Boolean,
    windowFocused: Boolean,
    hasMv: Boolean,
    phase: PlaybackPhase,
    hasOtherSources: Boolean,
    topControl: String,
    lastControl: FocusRequester,
    focusedSlot: PlayerFocusedSlot?,
    pendingMenuAction: (() -> Unit)?,
    l2Focus: FocusRequester,
    parkFocus: FocusRequester,
    mvFocus: FocusRequester,
    immersiveFocus: FocusRequester,
    stagePrimaryFocus: FocusRequester,
    stageSecondaryFocus: FocusRequester,
    playFocus: FocusRequester,
    railFocus: FocusRequester,
    onTopControlChange: (String) -> Unit,
    onLastControlChange: (FocusRequester) -> Unit,
    onFocusedSlotChange: (PlayerFocusedSlot?) -> Unit,
    onRestoringControlChange: (Boolean) -> Unit,
    onConsumePendingMenuAction: () -> Unit,
) {
    val deviceProfile = LocalDeviceProfile.current
    val inputMode = LocalInputModeManager.current
    val view = LocalView.current

    LaunchedEffect(visualMode, inTouchMode) {
        if (fullVisual && !inTouchMode) {
            repeat(4) {
                withFrameNanos { }
                if (runCatching { l2Focus.requestFocus(); true }.getOrDefault(false)) return@LaunchedEffect
            }
        }
    }
    LaunchedEffect(menuOpen, windowFocused, pendingMenuAction) {
        if (!menuOpen && windowFocused) {
            val action = pendingMenuAction ?: return@LaunchedEffect
            withFrameNanos { }
            onConsumePendingMenuAction()
            action()
        }
    }
    LaunchedEffect(hasMv, visible, mvOpen, popupOpen, menuOpen, visualMode, controlsVisible, windowFocused, inTouchMode) {
        if (!hasMv) {
            if (topControl == "mv") onTopControlChange("views")
            if (lastControl == mvFocus) {
                onLastControlChange(immersiveFocus)
                if (focusedSlot == PlayerFocusedSlot.Mv) onFocusedSlotChange(PlayerFocusedSlot.Views)
                if (!inTouchMode && visible && !mvOpen && !popupOpen && !menuOpen && !fullVisual && controlsVisible && windowFocused) {
                    withFrameNanos { }
                    immersiveFocus.requestAfterScroll { }
                }
            }
        }
    }
    LaunchedEffect(
        mvOpen, popupOpen, controlsVisible, visualMode, menuOpen, visible,
        windowFocused, inTouchMode, phase == PlaybackPhase.Failed, phase == PlaybackPhase.Finished,
    ) {
        if (!visible || mvOpen || popupOpen || menuOpen || !windowFocused) return@LaunchedEffect
        inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
        if (inTouchMode) return@LaunchedEffect
        if (fullVisual) {
            withFrameNanos { }
            l2Focus.requestAfterScroll { }
            return@LaunchedEffect
        }
        if (!controlsVisible) {
            parkFocus.requestAfterScroll { }
            return@LaunchedEffect
        }
        val preferStageAction = phase == PlaybackPhase.Failed || phase == PlaybackPhase.Finished
        val target = when {
            lastControl == stageSecondaryFocus && (phase != PlaybackPhase.Failed || !hasOtherSources) ->
                if (preferStageAction) stagePrimaryFocus else railFocus
            lastControl == stagePrimaryFocus && !preferStageAction -> railFocus
            lastControl == railFocus && preferStageAction -> stagePrimaryFocus
            lastControl == mvFocus && !hasMv -> immersiveFocus
            else -> lastControl
        }
        onRestoringControlChange(true)
        try {
            withFrameNanos { }
            if (!target.requestAfterScroll { }) {
                if (!preferStageAction || !playFocus.requestAfterScroll { }) {
                    railFocus.requestAfterScroll { }
                }
            }
        } finally {
            onRestoringControlChange(false)
        }
    }
}

internal fun Modifier.prismPlayerKeyHandling(
    touchFirst: Boolean,
    touchSeen: () -> Boolean,
    onClearTouchSeen: () -> Unit,
    wakeKey: () -> Key?,
    onWakeKeyChange: (Key?) -> Unit,
    menuKeyDown: () -> Int,
    onMenuKeyDownChange: (Int) -> Unit,
    visible: Boolean,
    mvOpen: Boolean,
    popupOpen: Boolean,
    menuOpen: Boolean,
    fullVisual: Boolean,
    immersive: Boolean,
    idleGallery: Boolean,
    controlsVisible: () -> Boolean,
    onControlsVisibleChange: (Boolean) -> Unit,
    l2Bar: () -> Boolean,
    onWakeFullVisual: () -> Unit,
    onBumpL2Tick: () -> Unit,
    onBumpInteraction: () -> Unit,
    onExitFullVisual: () -> Unit,
    onBack: () -> Unit,
    onQueue: () -> Unit,
    lyricReader: LazyListState?,
    timedLyrics: Boolean,
    plainLyrics: Boolean,
    onBumpLyricManualScrollTick: () -> Unit,
    readerScope: CoroutineScope,
    motion: Boolean,
    onFullVisualPrevious: () -> Unit,
    onFullVisualNext: () -> Unit,
    draggingRail: Boolean,
    seekControlsFocused: Boolean,
    progressFocused: Boolean,
    canSeek: Boolean,
    explainUnavailable: Boolean,
    onBumpSeekNotice: () -> Unit,
    stepPreview: (Key) -> Unit,
    seekKey: () -> Key?,
    onSeekKeyChange: (Key?) -> Unit,
    preview: MutableState<Long?>,
    commitSeek: (Long) -> Unit,
    songControl: FocusRequester?,
    playFocused: Boolean,
    confirmKey: () -> Key?,
    onConfirmKeyChange: (Key?) -> Unit,
    onPlay: () -> Unit,
): Modifier = onPreviewKeyEvent { event ->
    if (event.type == KeyEventType.KeyDown && !touchFirst && touchSeen()) {
        onClearTouchSeen()
    }
    if (wakeKey() == event.key) {
        if (event.type == KeyEventType.KeyUp) onWakeKeyChange(null)
        return@onPreviewKeyEvent true
    }
    if (event.key == Key.Back || event.key == Key.Escape) {
        if (!visible || mvOpen || popupOpen || menuOpen) return@onPreviewKeyEvent false
        if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) {
            if (fullVisual) onExitFullVisual() else onBack()
        }
        return@onPreviewKeyEvent true
    }
    if (event.key == Key.Menu) {
        if (!visible || mvOpen) return@onPreviewKeyEvent false
        if (popupOpen || menuOpen) {
            onMenuKeyDownChange(-1)
            return@onPreviewKeyEvent true
        }
        val code = event.nativeKeyEvent.keyCode
        if (event.type == KeyEventType.KeyDown) {
            if (event.nativeKeyEvent.repeatCount == 0) onMenuKeyDownChange(code)
        } else if (event.type == KeyEventType.KeyUp) {
            val held = menuKeyDown() == code
            onMenuKeyDownChange(-1)
            if (held && !event.nativeKeyEvent.isCanceled) {
                if (fullVisual) onBumpL2Tick() else onControlsVisibleChange(true)
                onBumpInteraction()
                onQueue()
            }
        }
        return@onPreviewKeyEvent true
    }
    // Let the normal wake handler consume the entire first press after automatic entry.
    if (fullVisual && (!idleGallery || l2Bar()) && visible && !mvOpen && !popupOpen && !menuOpen &&
        (event.key == Key.DirectionUp || event.key == Key.DirectionDown)) {
        val scrollDir = if (event.key == Key.DirectionUp) -1 else 1
        val reader = if (immersive) lyricReader else null
        val canScrollTallTimed = reader != null && timedLyrics && run {
            val info = reader.layoutInfo
            val vpH = (info.viewportEndOffset - info.viewportStartOffset).coerceAtLeast(1)
            val tall = info.visibleItemsInfo.firstOrNull { it.size > vpH - 32 } ?: return@run false
            if (scrollDir > 0) {
                tall.offset + tall.size > info.viewportEndOffset - 8
            } else {
                tall.offset < info.viewportStartOffset + 8
            }
        }
        if (reader != null && (plainLyrics || canScrollTallTimed)) {
            if (event.type == KeyEventType.KeyDown) {
                onBumpL2Tick()
                if (timedLyrics) onBumpLyricManualScrollTick()
                val distance = reader.layoutInfo.viewportSize.height *
                    if (scrollDir < 0) -.65f else .65f
                readerScope.launch {
                    if (motion) reader.animateScrollBy(distance, tween(150))
                    else reader.scrollBy(distance)
                }
            }
            return@onPreviewKeyEvent true
        }
        if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
            if (event.key == Key.DirectionUp) onFullVisualPrevious() else onFullVisualNext()
        }
        return@onPreviewKeyEvent true
    }
    if (!draggingRail && seekControlsFocused && (if (fullVisual) l2Bar() else progressFocused) &&
        (event.key == Key.DirectionLeft || event.key == Key.DirectionRight)) {
        if (!canSeek) {
            if (explainUnavailable && event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                onBumpSeekNotice()
                if (fullVisual) onBumpL2Tick() else onBumpInteraction()
            }
            return@onPreviewKeyEvent true
        }
        if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
            stepPreview(event.key)
            onSeekKeyChange(event.key)
        } else if (event.type == KeyEventType.KeyUp && seekKey() == event.key) {
            if (!event.nativeKeyEvent.isCanceled) preview.value?.let(commitSeek)
            onSeekKeyChange(null)
            preview.value = null
        }
        return@onPreviewKeyEvent true
    }
    if (songControl != null && (progressFocused || playFocused) &&
        event.key in PrismConfirmKeys) {
        if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
            onBumpInteraction()
            onConfirmKeyChange(event.key)
        } else if (event.type == KeyEventType.KeyUp && confirmKey() == event.key) {
            onConfirmKeyChange(null)
            if (!event.nativeKeyEvent.isCanceled) onPlay()
        }
        return@onPreviewKeyEvent true
    }
    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
    val navigation = event.key in PrismConfirmKeys || event.key in setOf(
        Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight,
        Key.Tab, Key.Spacebar,
    )
    if (navigation && (if (fullVisual) !l2Bar() else !controlsVisible())) {
        onWakeKeyChange(event.key)
        if (fullVisual) {
            onWakeFullVisual()
        } else {
            onControlsVisibleChange(true)
            onBumpInteraction()
        }
        return@onPreviewKeyEvent true
    }
    if (fullVisual) {
        onBumpL2Tick()
        when {
            event.key == Key.DirectionLeft || event.key == Key.DirectionRight -> true
            event.key == Key.DirectionUp || event.key == Key.DirectionDown -> true
            event.key in PrismConfirmKeys -> {
                onPlay()
                onWakeKeyChange(event.key)
                true
            }
            else -> false
        }
    } else {
        if (controlsVisible()) onBumpInteraction()
        false
    }
}
