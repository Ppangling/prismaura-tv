package tv.prism.ui.playback

import android.view.ViewConfiguration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import tv.prism.library.Song
import tv.prism.lyrics.LyricLine
import tv.prism.lyrics.LyricProbe
import tv.prism.lyrics.LyricStatus
import tv.prism.lyrics.lineIndexAt
import tv.prism.playback.PlaybackMode
import tv.prism.playback.PlaybackPhase
import tv.prism.playback.audioQualityLabel
import tv.prism.playback.audioStreamBadge
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.widgets.AuraBrand
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismConfirmKeys
import tv.prism.ui.widgets.PrismPagePadding
import tv.prism.ui.widgets.requestAfterScroll

/* 熄屏稳定后整个播放页会离场（黑屏下不再合成），醒回来是一次全新的组合。入场镜头若
   跟着再来一遍，封面就会从屏幕中间飞回左边——用户看到的是「位置被重置了」。
   入场只属于本次启动的第一次进入播放页。 */
private object SleeveEntrance { var done = false }

private enum class PlayerVisualMode { Standard, Immersion, Gallery }

@Composable
internal fun PrismPlayer(
    song: Song?, lyrics: List<LyricLine>, lyricStatus: LyricStatus, position: () -> Long, duration: Long,
    playing: Boolean, playMode: PlaybackMode, favorite: Boolean, quality: String, playingQuality: String,
    queueIndex: Int, queueSize: Int, phase: PlaybackPhase, playbackDetail: String,
    streamFormat: String,
    streamSeekable: Boolean,
    hasMv: Boolean,
    mvResolving: Boolean = false,
    mvError: String = "",
    mvOpen: Boolean = false,
    overlayOpen: Boolean = false,
    readPosition: () -> Long,
    onScreenOff: () -> Unit,
    onBack: () -> Unit, onPlay: () -> Unit, onPrevious: () -> Unit, onNext: () -> Unit,
    onShuffle: () -> Unit, onFavorite: () -> Unit, onQueue: () -> Unit, onMv: () -> Unit,
    onModeStep: (Int) -> Unit = {},
    onRadioMenu: () -> Unit = {},
    onRadioToggle: () -> Unit = {},
    radioActive: Boolean = false,
    radioLoading: Boolean = false,
    personalRadarActive: Boolean = false,
    onSeek: (Long) -> Unit,
    onSongMenu: (Song, FocusRequester) -> Unit,
    onArtist: (() -> Unit)? = null,
    onAlbum: (() -> Unit)? = null,
    onOtherSources: (() -> Unit)? = null,
    tiers: List<String> = emptyList(),
    ladder: List<String> = emptyList(),
    qualityEnabled: Boolean = true,
    qualitySwitching: String = "",
    qualityNotice: String = "",
    onSelectQuality: (String) -> Unit = {},
    lyricFontLevel: String = "标准",
    onLyricFontLevel: (String) -> Unit = {},
    hideHeading: Boolean = true, onHideHeading: (Boolean) -> Unit = {},
    subLyrics: Boolean = true,
    onSubLyrics: (Boolean) -> Unit = {},
    lyricSource: String = "",
    lyricSourceLabel: String = "",
    lyricActiveSource: String = "",
    lyricLrclib: Boolean = false,
    lyricKugou: Boolean = false,
    lyricNetease: Boolean = false,
    lyricProbes: Map<String, LyricProbe> = emptyMap(),
    onProbeLyrics: () -> Unit = {},
    onLyricSource: (String?) -> Unit = {},
    lyricOffsetMs: Long = 0L,
    visible: Boolean = true,
    onLyricCalibration: (Long) -> Unit = {},
    playbackSource: Song? = null,
    /* Returning from 歌手/专辑 opened in the more menu restores that menu on the same row. */
    menuStartRow: String? = null,
    onMenuStartConsumed: () -> Unit = {},
    oledPixelShift: Boolean = true,
    playerIdleMinutes: Int = 0,
    playerIdleAction: String = "gallery",
    seekRevision: Int = 0,
) {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    val deviceProfile = LocalDeviceProfile.current
    val isTv = deviceProfile.isTv
    val inputMode = LocalInputModeManager.current
    val inTouchMode = deviceProfile.touchFirst && inputMode.inputMode == InputMode.Touch
    val playingTier = playingQuality.ifBlank { quality }
    val currentSeek by rememberUpdatedState(onSeek)
    val currentReadPosition by rememberUpdatedState(readPosition)
    val currentSavedPosition by rememberUpdatedState(position)
    val currentPlayingVisible by rememberUpdatedState(playing && visible)
    val artistName = song?.artist.orEmpty().takeIf { it.isNotBlank() && it != "未知歌手" }
    val albumName = song?.album.orEmpty().takeIf { it.isNotBlank() }
    val sourceSong = playbackSource ?: song
    val stream = streamFormat
    /* Show the actual decoded stream badge (e.g. "FLAC 24/96") once ExoPlayer reports it; fall back to tier label while resolving. */
    val qualityText = remember(stream, playingTier) {
        audioStreamBadge(stream).ifBlank { audioQualityLabel(playingTier) }
    }

    var visualMode by remember { mutableStateOf(PlayerVisualMode.Standard) }
    val fullVisual = visualMode != PlayerVisualMode.Standard
    val immersive = visualMode == PlayerVisualMode.Immersion
    val gallery = visualMode == PlayerVisualMode.Gallery
    var menuOpen by remember { mutableStateOf(menuStartRow != null) }
    var menuRow by remember { mutableStateOf(menuStartRow) }
    var pendingMenuAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val popupOpen = overlayOpen
    var controlsVisible by remember { mutableStateOf(true) }
    var pointerSeen by remember { mutableStateOf(false) }
    val showQuietBack = !isTv || pointerSeen
    var hint by remember { mutableStateOf("") }
    var wakeKey by remember { mutableStateOf<Key?>(null) }
    var progressFocused by remember { mutableStateOf(false) }
    var playFocused by remember { mutableStateOf(false) }
    var interaction by remember { mutableIntStateOf(0) }
    var browseTick by remember { mutableIntStateOf(0) }
    BackHandler(enabled = visible && fullVisual && !mvOpen && !popupOpen && !menuOpen) {
        visualMode = PlayerVisualMode.Standard
        interaction++
    }
    var l2Tick by remember { mutableIntStateOf(0) }
    var l2Level by remember { mutableIntStateOf(0) }
    var l2Bar by remember { mutableStateOf(true) }
    var skipToken by remember { mutableIntStateOf(0) }
    var skipNotice by remember(visualMode) { mutableStateOf<Triple<Int, String, String>?>(null) }
    LaunchedEffect(skipNotice?.first) {
        if (skipNotice != null) {
            delay(1_500L)
            skipNotice = null
        }
    }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val seekControlsFocused = visible && !popupOpen && !menuOpen && !mvOpen &&
        windowFocused &&
        (if (fullVisual) l2Bar else controlsVisible && progressFocused)
    val supportsSeek = streamSeekable && duration > 0
    val canSeek = seekControlsFocused && supportsSeek && phase != PlaybackPhase.Failed && phase != PlaybackPhase.Finished
    val explainUnavailable = seekControlsFocused && !supportsSeek && phase == PlaybackPhase.Ready
    var seekNotice by remember(song?.key, visualMode) { mutableIntStateOf(0) }
    LaunchedEffect(seekNotice) {
        if (seekNotice > 0) {
            delay(2_000)
            seekNotice = 0
        }
    }
    var seekKey by remember(song?.key, visualMode, canSeek) { mutableStateOf<Key?>(null) }
    var repeatingSeek by remember(seekKey, song?.key, visualMode, canSeek) { mutableStateOf(false) }
    var draggingRail by remember(song?.key, visualMode, supportsSeek) { mutableStateOf(false) }
    val seekHint = when {
        repeatingSeek || draggingRail -> "松开跳转"
        seekNotice > 0 && !supportsSeek -> "当前音源暂不支持跳转"
        else -> ""
    }
    val preview = remember(song?.key, visualMode) { mutableStateOf<Long?>(null) }
    LaunchedEffect(canSeek) {
        if (!canSeek && !draggingRail) preview.value = null
    }

    val parkFocus = remember { FocusRequester() }
    val playFocus = remember { FocusRequester() }
    val prevFocus = remember { FocusRequester() }
    val nextFocus = remember { FocusRequester() }
    val railFocus = remember { FocusRequester() }
    val favFocus = remember { FocusRequester() }
    val otherSourceFocus = remember { FocusRequester() }
    val queueFocus = remember { FocusRequester() }
    val dotsFocus = remember { FocusRequester() }
    val mvFocus = remember { FocusRequester() }
    val immersiveFocus = remember { FocusRequester() }
    val galleryFocus = remember { FocusRequester() }
    var topControl by remember { mutableStateOf("immersive") }
    val l2Focus = remember { FocusRequester() }

    // Use 60fps playhead only when word-by-word karaoke or lyric waiting dots are on screen;
    // throttle to 200ms in AmbientGallery or idle views to save TV CPU & Binder wakeups.
    val hasWordLyrics = remember(lyrics) { lyrics.any { !it.words.isNullOrEmpty() } }
    val playheadIntervalMs = when {
        gallery -> if (l2Bar) 100L else 250L
        hasWordLyrics -> if (menuOpen || popupOpen) 32L else 0L
        lyrics.isNotEmpty() -> if (menuOpen || popupOpen) 64L else 32L
        controlsVisible || l2Bar -> 100L
        else -> 250L
    }
    val rawLyricPosition = rememberPlaybackPosition(
        song?.key, position, playing && visible, readPosition, frameIntervalMs = playheadIntervalMs,
    )
    // Commit seek and update the UI clock synchronously on the exact same frame so clearing
    // preview (or tapping any seek rail) never flashes the pre-seek position before the next poll.
    var externalSeekVersion by remember { mutableIntStateOf(0) }
    val commitLyricSeek: (Long) -> Unit = { target ->
        val clamped = target.coerceAtLeast(0L)
        currentSeek(clamped)
        rawLyricPosition.longValue = if (currentPlayingVisible) currentReadPosition() else currentSavedPosition()
    }
    val commitSeek: (Long) -> Unit = { target ->
        commitLyricSeek(target)
        externalSeekVersion++
    }
    val transportClock = remember(rawLyricPosition, preview) {
        derivedStateOf { preview.value ?: rawLyricPosition.longValue }
    }
    // Calibration affects lyric timing only; transport controls use the playback clock.
    val lyricPosition = remember(rawLyricPosition, lyricOffsetMs) {
        derivedStateOf { rawLyricPosition.longValue - lyricOffsetMs }
    }
    val active by remember(lyrics, lyricPosition) {
        derivedStateOf(structuralEqualityPolicy()) { lyrics.lineIndexAt(lyricPosition.value) }
    }
    val lyricPending = lyricStatus == LyricStatus.Loading
    val hasLyrics = lyrics.isNotEmpty()
    var lastSettledHadLyrics by remember { mutableStateOf(false) }
    if (!lyricPending) {
        SideEffect { lastSettledHadLyrics = hasLyrics }
    }
    val showLyricPane = if (lyricPending) lastSettledHadLyrics else hasLyrics

    val idleTimeout = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(
        10_000L, containsIcons = true, containsText = true, containsControls = true,
    ) ?: 10_000L
    val transportMessage = when {
        phase == PlaybackPhase.Failed -> "播放失败 · 按播放重试" + if (onOtherSources != null) "，或点右侧换源" else ""
        mvResolving -> "正在解析 MV…"
        mvError.isNotBlank() -> mvError
        playbackDetail.isNotBlank() -> playbackDetail
        else -> phase.message
    }
    val needsAttention = phase.holdControls

    LaunchedEffect(interaction, playing, visualMode, menuOpen, mvOpen, popupOpen, needsAttention, mvError, idleTimeout, visible, seekKey, draggingRail) {
        controlsVisible = true
        if (visible && playing && !fullVisual && !menuOpen && !mvOpen && !popupOpen && !needsAttention && seekKey == null && !draggingRail) {
            delay(idleTimeout)
            controlsVisible = false
        }
    }
    // Optional OLED / living-room auto-protection after sustained playback with no remote input.
    LaunchedEffect(interaction, browseTick, playing, visualMode, playerIdleMinutes, playerIdleAction, menuOpen, mvOpen, popupOpen, needsAttention, visible, seekKey, draggingRail) {
        if (playerIdleMinutes <= 0 || !visible || !playing || fullVisual || menuOpen || mvOpen || popupOpen || needsAttention || seekKey != null || draggingRail) {
            return@LaunchedEffect
        }
        delay(playerIdleMinutes * 60_000L)
        when (playerIdleAction) {
            "immersion" -> visualMode = PlayerVisualMode.Immersion
            "screen_off" -> onScreenOff()
            else -> visualMode = PlayerVisualMode.Gallery
        }
    }
    val controlsAlpha = animateFloatAsState(
        if (controlsVisible) 1f else 0f, tween(if (motion) 350 else 0), label = "player chrome",
    )
    // Reveal the cover centrally before moving it beside the lyrics.
    val entrance = remember { Animatable(if (motion && !SleeveEntrance.done) 0f else 1f) }
    LaunchedEffect(motion) {
        if (motion && entrance.value < 1f) {
            delay(120)
            entrance.animateTo(1f, keyframes {
                durationMillis = 1180
                0f at 0
                .40f at 430
                1f at 1180
            })
        } else entrance.snapTo(1f)
        SleeveEntrance.done = true
    }

    /* A menu restored after 歌手/专辑 should close back onto the menu button, not the rail. */
    var lastControl by remember { mutableStateOf(if (menuStartRow != null) dotsFocus else railFocus) }
    var restoringControl by remember { mutableStateOf(false) }
    var menuWasOpen by remember { mutableStateOf(menuOpen) }
    LaunchedEffect(menuStartRow, visible) {
        // The marker is written while leaving for details. Consume it on return,
        // never in the outgoing player's final animation frame.
        if (menuStartRow != null && visible) {
            menuRow = menuStartRow
            lastControl = dotsFocus
            menuOpen = true
            onMenuStartConsumed()
        }
    }
    LaunchedEffect(menuOpen) {
        if (menuOpen) {
            menuWasOpen = true
            lastControl = dotsFocus
        } else if (menuWasOpen) {
            menuWasOpen = false
            lastControl = dotsFocus
        }
    }
    fun rememberControl(target: FocusRequester) = Modifier.onFocusChanged {
        if (it.isFocused && !restoringControl && visible && controlsVisible && !menuOpen && !mvOpen && !popupOpen && windowFocused) {
            lastControl = target
        }
    }

    LaunchedEffect(visualMode) {
        if (fullVisual) {
            // Wait for the immersion/gallery focus target to attach.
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
            pendingMenuAction = null
            action()
        }
    }
    LaunchedEffect(hasMv, visible, mvOpen, popupOpen, menuOpen, visualMode, controlsVisible, windowFocused, inTouchMode) {
        if (!hasMv) {
            if (topControl == "mv") topControl = "immersive"
            if (lastControl == mvFocus) {
                lastControl = immersiveFocus
                if (!inTouchMode && visible && !mvOpen && !popupOpen && !menuOpen && !fullVisual && controlsVisible && windowFocused) {
                    withFrameNanos { }
                    immersiveFocus.requestAfterScroll { }
                }
            }
        }
    }
    LaunchedEffect(mvOpen, popupOpen, controlsVisible, visualMode, menuOpen, visible, windowFocused, inTouchMode) {
        if (!visible || mvOpen || popupOpen || menuOpen || !windowFocused) return@LaunchedEffect
        inputMode.requestKeyboardModeIfRemote(deviceProfile)
        if (deviceProfile.touchFirst && inputMode.inputMode == InputMode.Touch) return@LaunchedEffect
        if (fullVisual) {
            withFrameNanos { }
            l2Focus.requestAfterScroll { }
            return@LaunchedEffect
        }
        if (!controlsVisible) {
            parkFocus.requestAfterScroll { }
            return@LaunchedEffect
        }
        val target = if (!hasMv && lastControl == mvFocus) immersiveFocus else lastControl
        restoringControl = true
        try {
            withFrameNanos { }
            if (!target.requestAfterScroll { }) railFocus.requestAfterScroll { }
        } finally {
            restoringControl = false
        }
    }
    val immersionPaused = !playing && !phase.loading && !phase.holdControls
    LaunchedEffect(visualMode, l2Tick, immersionPaused, needsAttention, idleTimeout, popupOpen, visible, seekKey, draggingRail) {
        if (!fullVisual || !visible) return@LaunchedEffect
        l2Bar = true
        l2Level = 0
        if (immersionPaused || needsAttention || popupOpen || seekKey != null || draggingRail) return@LaunchedEffect
        delay(idleTimeout)
        l2Bar = false
        l2Level = 1
        delay(5000)
        l2Level = 2
    }
    fun stepPreview(key: Key) {
        val step = if (key == Key.DirectionLeft) -10_000L else 10_000L
        preview.value = ((preview.value ?: readPosition()) + step).coerceIn(0, duration)
    }
    LaunchedEffect(seekKey, preview) {
        val key = seekKey ?: return@LaunchedEffect
        delay(ViewConfiguration.getLongPressTimeout().toLong())
        while (seekKey == key) {
            repeatingSeek = true
            stepPreview(key)
            delay(200)
        }
    }

    val chromeEnabled = visible && controlsVisible && !fullVisual && !menuOpen && !mvOpen && !popupOpen
    val songControl = when {
        !chromeEnabled -> null
        progressFocused -> railFocus
        playFocused -> playFocus
        else -> null
    }
    var confirmKey by remember(song?.key, songControl) { mutableStateOf<Key?>(null) }
    LaunchedEffect(confirmKey, song?.key, songControl) {
        if (confirmKey == null || song == null || songControl == null) return@LaunchedEffect
        delay(ViewConfiguration.getLongPressTimeout().toLong())
        confirmKey = null
        onSongMenu(song, songControl)
    }
    val playAction = when {
        phase == PlaybackPhase.Failed -> "重试"
        playing -> "暂停"
        else -> "播放"
    }
    val controlSemantics = if (chromeEnabled) Modifier else Modifier.clearAndSetSemantics { }
    val controlFocus = Modifier.focusProperties { canFocus = chromeEnabled }
    val sizes = lyricSizes(lyricFontLevel, immersion = false)
    val immersionSizes = lyricSizes(lyricFontLevel, immersion = true)
    val padX = PrismPagePadding
    val padTop = 18.dp
    val layoutDirection = LocalLayoutDirection.current
    val safeInsets = if (!isTv) WindowInsets.systemBars.union(WindowInsets.displayCutout) else null
    val topChromeInsets = if (safeInsets != null) {
        Modifier.windowInsetsPadding(safeInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
    } else Modifier
    val bottomChromeInsets = if (safeInsets != null) {
        Modifier.windowInsetsPadding(safeInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
    } else Modifier
    val safePad = safeInsets?.asPaddingValues()
    val insetStart = safePad?.calculateStartPadding(layoutDirection) ?: 0.dp
    val insetEnd = safePad?.calculateEndPadding(layoutDirection) ?: 0.dp
    val insetTop = safePad?.calculateTopPadding() ?: 0.dp
    val insetBottom = safePad?.calculateBottomPadding() ?: 0.dp

    BoxWithConstraints(
        Modifier.fillMaxSize()
            .then(if (visible && playing && (phase == PlaybackPhase.Ready || phase.loading)) Modifier.keepScreenOn() else Modifier)
            .pointerHoverWakeChrome(
                enabled = visible && !mvOpen && !popupOpen && !menuOpen,
                onPointerActivity = { if (!pointerSeen) pointerSeen = true },
                isChromeHidden = {
                    if (visualMode != PlayerVisualMode.Standard) !l2Bar || l2Level > 0 else !controlsVisible
                },
                onWakeChrome = {
                    if (visualMode != PlayerVisualMode.Standard) {
                        l2Bar = true
                        l2Level = 0
                        l2Tick++
                    } else {
                        controlsVisible = true
                        interaction++
                    }
                },
                onRenewChrome = {
                    if (visualMode != PlayerVisualMode.Standard) l2Tick++ else interaction++
                },
            )
            .focusRequester(parkFocus)
            .onPreviewKeyEvent { event ->
                if (wakeKey == event.key) {
                    if (event.type == KeyEventType.KeyUp) wakeKey = null
                    return@onPreviewKeyEvent true
                }
                if (event.key == Key.Back || event.key == Key.Escape) {
                    if (!visible || mvOpen || popupOpen || menuOpen) return@onPreviewKeyEvent false
                    if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) {
                        if (fullVisual) { visualMode = PlayerVisualMode.Standard; interaction++ } else onBack()
                    }
                    return@onPreviewKeyEvent true
                }
                if (fullVisual && visible && !mvOpen && !popupOpen && !menuOpen &&
                    (event.key == Key.DirectionUp || event.key == Key.DirectionDown)) {
                    if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                        l2Bar = true
                        l2Tick++
                        if (event.key == Key.DirectionUp) {
                            if (queueSize > 1) {
                                onPrevious()
                                skipNotice = Triple(++skipToken, "prev", "上一首")
                            } else {
                                skipNotice = Triple(++skipToken, "prev", "当前队列仅有一首曲目")
                            }
                        } else {
                            if (queueSize > 1 || radioActive || personalRadarActive) {
                                onNext()
                                skipNotice = Triple(++skipToken, "next", "下一首")
                            } else {
                                skipNotice = Triple(++skipToken, "next", "当前队列仅有一首曲目")
                            }
                        }
                    }
                    return@onPreviewKeyEvent true
                }
                if (!draggingRail && seekControlsFocused && (if (fullVisual) l2Bar else progressFocused) &&
                    (event.key == Key.DirectionLeft || event.key == Key.DirectionRight)) {
                    if (!canSeek) {
                        if (explainUnavailable && event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                            seekNotice++
                            if (fullVisual) l2Tick++ else interaction++
                        }
                        return@onPreviewKeyEvent true
                    }
                    if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                        stepPreview(event.key)
                        seekKey = event.key
                    } else if (event.type == KeyEventType.KeyUp && seekKey == event.key) {
                        if (!event.nativeKeyEvent.isCanceled) preview.value?.let(commitSeek)
                        seekKey = null
                        preview.value = null
                    }
                    return@onPreviewKeyEvent true
                }
                // Focus callbacks run before recomposition. Never let the old song control
                // consume the first press on the button the user has just moved to.
                if (songControl != null && (progressFocused || playFocused) &&
                    event.key in PrismConfirmKeys) {
                    if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                        interaction++
                        confirmKey = event.key
                    } else if (event.type == KeyEventType.KeyUp && confirmKey == event.key) {
                        confirmKey = null
                        if (!event.nativeKeyEvent.isCanceled) onPlay()
                    }
                    return@onPreviewKeyEvent true
                }
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val navigation = event.key in PrismConfirmKeys || event.key in setOf(
                    Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight,
                    Key.Tab, Key.Spacebar,
                )
                if (navigation && (if (fullVisual) !l2Bar else !controlsVisible)) {
                    wakeKey = event.key
                    if (fullVisual) {
                        l2Bar = true
                        l2Tick++
                    } else {
                        controlsVisible = true
                        interaction++
                    }
                    return@onPreviewKeyEvent true
                }
                if (fullVisual) {
                    l2Tick++
                    when {
                        event.key == Key.DirectionLeft || event.key == Key.DirectionRight -> true
                        event.key == Key.DirectionUp || event.key == Key.DirectionDown -> true
                        event.key in PrismConfirmKeys -> {
                            onPlay(); wakeKey = event.key; true
                        }
                        else -> false
                    }
                } else {
                    if (controlsVisible) interaction++
                    false
                }
            }
            .focusable(),
    ) {
        val w = maxWidth
        val h = maxHeight
        val innerW = if (insetStart == 0.dp && insetEnd == 0.dp) w else (w - insetStart - insetEnd).coerceAtLeast(240.dp)
        val innerH = if (insetTop == 0.dp && insetBottom == 0.dp) h else (h - insetTop - insetBottom).coerceAtLeast(180.dp)
        val compactHeight = innerH < 520.dp
        val narrowChrome = innerW < 600.dp
        val effPadX = if (narrowChrome) 16.dp else padX
        val effPadTop = if (compactHeight) 10.dp else padTop
        val effPadBottom = if (compactHeight) 12.dp else 20.dp
        val centeredCover = !showLyricPane
        val topChromeReserve = effPadTop + (if (deviceProfile.touchFirst) 48.dp else 44.dp) + 8.dp
        val bottomChromeReserve = (if (deviceProfile.touchFirst) 130.dp else 122.dp) + effPadBottom
        val stageTop = insetTop + topChromeReserve
        val stageBottom = h - insetBottom - bottomChromeReserve
        val stageH = (stageBottom - stageTop).coerceAtLeast(120.dp)
        val identityGap = if (compactHeight) 8.dp else 14.dp
        val sleeveBig = if (compactHeight) {
            minOf(innerW * .29f, (stageH - 12.dp).coerceAtLeast(112.dp))
        } else {
            minOf(innerW * .29f, innerH * .50f)
        }
        val sleeveSmall = if (compactHeight) {
            minOf(innerW * .292f, (stageH - 74.dp - identityGap).coerceAtLeast(96.dp))
        } else {
            minOf(innerW * .292f, innerH * .49f)
        }
        // Reserve measured title height without changing the column width.
        val columnWidth = if (compactHeight) {
            minOf(innerW * .30f, maxOf(sleeveSmall + 8.dp, 180.dp))
        } else {
            minOf(innerW * .30f, innerH * .52f)
        }
        val identityTop = if (compactHeight) stageTop else insetTop + innerH * .12f
        val artSize by animateDpAsState(
            if (centeredCover) sleeveBig else sleeveSmall,
            tween(if (motion) 460 else 0, easing = FastOutSlowInEasing), label = "sleeve",
        )
        val textMax = minOf(innerW * .33f, 420.dp)
        val title = song?.title ?: "音乐，即将响起"
        val measurer = rememberTextMeasurer()
        val density = LocalDensity.current
        val centeredTitleStyle = TextStyle(fontSize = 27.sp, lineHeight = 34.sp, fontWeight = FontWeight.Medium)
        val lockupText = remember(measurer, density, title, artistName, qualityText, sourceSong?.platform != null, textMax) {
            with(density) {
                val constraints = Constraints(maxWidth = textMax.roundToPx())
                val titleWidth = measurer.measure(title, centeredTitleStyle, maxLines = 2, constraints = constraints).size.width
                val artistWidth = artistName?.let {
                    measurer.measure(it, TextStyle(fontSize = 13.sp), maxLines = 1, constraints = constraints).size.width
                } ?: 0
                val pillWidth = if (qualityText.isNotBlank()) {
                    measurer.measure(qualityText, TextStyle(fontSize = 11.sp), maxLines = 1, constraints = constraints).size.width +
                        (if (sourceSong?.platform != null) 44.dp else 26.dp).roundToPx()
                } else 0
                maxOf(titleWidth.toDp(), artistWidth.toDp(), pillWidth.toDp(), 168.dp).coerceAtMost(textMax)
            }
        }
        val identityMargin = insetStart + innerW * .10f
        val layoutFraction by animateFloatAsState(
            if (centeredCover) 1f else 0f,
            tween(if (motion) 460 else 0, easing = FastOutSlowInEasing), label = "cover layout",
        )
        val centerX = (insetStart + (innerW - (sleeveBig + 40.dp + lockupText)) / 2).coerceAtLeast(insetStart + 16.dp)
        val identityX = identityMargin + (centerX - identityMargin) * layoutFraction
        val identityY by animateDpAsState(
            if (centeredCover) {
                if (compactHeight) stageTop + ((stageH - sleeveBig) / 2).coerceAtLeast(0.dp)
                else insetTop + innerH * .44f - sleeveBig / 2
            } else identityTop,
            tween(if (motion) 460 else 0, easing = FastOutSlowInEasing), label = "identity y",
        )
        val freeLeft = identityMargin + columnWidth
        val freeRight = w - insetEnd - effPadX
        val freeWidth = (freeRight - freeLeft).coerceAtLeast(160.dp)
        val lyricWidth = minOf(freeWidth * .94f, innerW * .56f)
        val lyricLeft = freeLeft + (freeWidth - lyricWidth) / 2
        val lyricTop = if (compactHeight) stageTop else (insetTop + innerH * .16f).coerceAtLeast(stageTop)
        val lyricHeight = if (compactHeight) stageH else (innerH * .62f).coerceAtMost((stageBottom - lyricTop).coerceAtLeast(96.dp))

        PlayerBackdrop(
            song = song,
            centerX = (identityX + artSize / 2) / w,
            centerY = (identityY + artSize / 2) / h,
        )

        Row(
            Modifier.fillMaxWidth()
                .then(topChromeInsets)
                .padding(start = effPadX, end = effPadX, top = effPadTop, bottom = effPadTop)
                .graphicsLayer { alpha = controlsAlpha.value }.then(controlSemantics),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val backHitSize = if (deviceProfile.touchFirst) 48.dp else 44.dp
            if (isTv || showQuietBack) {
                Box(Modifier.size(backHitSize)) {
                    if (showQuietBack) {
                        PlayerQuietBackButton(
                            onClick = onBack,
                            enabled = chromeEnabled,
                        )
                    }
                }
                Spacer(Modifier.width(if (narrowChrome) 6.dp else 8.dp))
            }
            AuraBrand()
            if (!narrowChrome) {
                Spacer(Modifier.width(18.dp))
                Text("正在聆听", color = c.muted, fontSize = 12.sp)
            }
            if (queueSize > 0) {
                Spacer(Modifier.width(if (narrowChrome) 8.dp else 10.dp))
                Text(
                    "%02d / %d".format(queueIndex + 1, queueSize),
                    color = c.muted.copy(alpha = .7f),
                    fontSize = 11.sp,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
            }
            Spacer(Modifier.weight(1f))
            if (hasMv) {
                PlayerIcon("mv", if (mvResolving) "正在解析 MV" else "MV", { onMv() },
                    Modifier.focusRequester(mvFocus).then(rememberControl(mvFocus)).then(controlFocus)
                        .focusProperties { left = FocusRequester.Cancel; down = railFocus; right = immersiveFocus },
                    onFocused = { topControl = "mv"; hint = "观看 MV" },
                    text = if (mvResolving) "…" else "MV")
                Spacer(Modifier.width(if (narrowChrome) 6.dp else 10.dp))
            }
            PlayerIcon("immersion", "沉浸", { visualMode = PlayerVisualMode.Immersion; interaction++ },
                Modifier.focusRequester(immersiveFocus).then(rememberControl(immersiveFocus)).then(controlFocus)
                    .focusProperties {
                        down = railFocus
                        left = if (hasMv) mvFocus else FocusRequester.Cancel
                        right = galleryFocus
                    },
                onFocused = { topControl = "immersive"; hint = "沉浸播放 · 纯享居中歌词" })
            Spacer(Modifier.width(if (narrowChrome) 6.dp else 10.dp))
            PlayerIcon("gallery", "画框", { visualMode = PlayerVisualMode.Gallery; interaction++ },
                Modifier.focusRequester(galleryFocus).then(rememberControl(galleryFocus)).then(controlFocus)
                    .focusProperties { down = railFocus; left = immersiveFocus; right = FocusRequester.Cancel },
                onFocused = { topControl = "gallery"; hint = "氛围画框 · 客厅时钟与封面" })
        }

        val textAlpha: () -> Float = {
            val settle = ((entrance.value - .44f) / .56f).coerceIn(0f, 1f)
            (settle * settle * (3f - 2f * settle) * 1.3f).coerceIn(0f, 1f)
        }

        val sleeveMotion = Modifier.graphicsLayer {
            val appear = (entrance.value / .40f).coerceIn(0f, 1f)
            val settle = ((entrance.value - .40f) / .60f).coerceIn(0f, 1f)
            val eased = settle * settle * (3f - 2f * settle)
            translationX = (w / 2 - (identityX + artSize / 2)).toPx() * (1f - eased)
            translationY = (h / 2 - (identityY + artSize / 2)).toPx() * (1f - eased)
            val s = .94f + .06f * appear
            scaleX = s
            scaleY = s
            alpha = appear
        }

        Box(Modifier.offset { IntOffset(identityX.roundToPx(), identityY.roundToPx()) }.size(artSize).then(sleeveMotion)) {
            CoverPlate(song, Modifier.fillMaxSize())
        }
        if (centeredCover) {
            Box(
                Modifier.offset { IntOffset((identityX + artSize + 40.dp).roundToPx(), identityY.roundToPx()) }
                    .width(lockupText).height(artSize),
                contentAlignment = Alignment.CenterStart,
            ) {
                IdentityText(
                    title = title, artistName = artistName, stream = qualityText,
                    platform = sourceSong?.platform,
                    status = if (lyricPending) "" else lyricStatus.message,
                    stacked = true, textAlpha = textAlpha,
                )
            }
        } else {
            IdentityText(
                title = title, artistName = artistName, stream = qualityText,
                platform = sourceSong?.platform, status = "", stacked = false, textAlpha = textAlpha,
                modifier = Modifier.offset { IntOffset(identityX.roundToPx(), (identityY + artSize + identityGap).roundToPx()) }.width(columnWidth),
            )
        }

        val currentDuration by rememberUpdatedState(duration)
        val currentChromeEnabled by rememberUpdatedState(chromeEnabled)
        val currentSupportsSeek by rememberUpdatedState(supportsSeek)
        LaunchedEffect(chromeEnabled, supportsSeek) {
            if ((!chromeEnabled || !supportsSeek) && draggingRail) {
                draggingRail = false
                preview.value = null
            }
        }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .graphicsLayer { alpha = controlsAlpha.value }.then(controlSemantics)
                .then(bottomChromeInsets)
                .padding(start = effPadX, end = effPadX, bottom = effPadBottom),
        ) {
            val railHitHeight = if (deviceProfile.touchFirst) 36.dp else 28.dp
            Box(
                Modifier.fillMaxWidth().height(railHitHeight).focusRequester(railFocus).then(rememberControl(railFocus)).then(controlFocus)
                    .then(if (chromeEnabled && supportsSeek) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
                    .onFocusChanged {
                        progressFocused = it.isFocused
                    }
                    .pointerInput(duration, chromeEnabled, supportsSeek) {
                        detectTapGestures {
                            if (chromeEnabled && supportsSeek && duration > 0 && seekKey == null && size.width > 0) {
                                interaction++
                                commitSeek((duration * (it.x / size.width).coerceIn(0f, 1f)).toLong())
                            }
                        }
                    }
                    .pointerInput(song?.key, visualMode) {
                        try {
                            detectHorizontalDragGestures(
                                onDragStart = { startOffset ->
                                    val dur = currentDuration
                                    if (currentChromeEnabled && currentSupportsSeek && dur > 0L && seekKey == null && size.width > 0) {
                                        draggingRail = true
                                        interaction++
                                        val fraction = (startOffset.x / size.width).coerceIn(0f, 1f)
                                        preview.value = (dur * fraction).toLong()
                                    }
                                },
                                onHorizontalDrag = { change, _ ->
                                    if (draggingRail) {
                                        val dur = currentDuration
                                        if (!currentChromeEnabled || !currentSupportsSeek || dur <= 0L || seekKey != null || size.width <= 0) {
                                            draggingRail = false
                                            preview.value = null
                                        } else {
                                            change.consume()
                                            val fraction = (change.position.x / size.width).coerceIn(0f, 1f)
                                            preview.value = (dur * fraction).toLong()
                                        }
                                    }
                                },
                                onDragEnd = {
                                    if (draggingRail) {
                                        val target = preview.value
                                        val dur = currentDuration
                                        if (target != null && currentChromeEnabled && currentSupportsSeek && dur > 0L && seekKey == null) {
                                            commitSeek(target.coerceIn(0L, dur))
                                        }
                                        draggingRail = false
                                        preview.value = null
                                        interaction++
                                    }
                                },
                                onDragCancel = {
                                    if (draggingRail) {
                                        draggingRail = false
                                        preview.value = null
                                        interaction++
                                    }
                                },
                            )
                        } finally {
                            if (draggingRail) {
                                draggingRail = false
                                preview.value = null
                            }
                        }
                    }
                    .focusProperties {
                        down = playFocus
                        up = when {
                            topControl == "mv" && hasMv -> mvFocus
                            topControl == "gallery" -> galleryFocus
                            else -> immersiveFocus
                        }
                    }
                    .semantics {
                        contentDescription = "播放进度"
                        if (duration > 0) stateDescription = "${formatPlayerClock(position().coerceAtLeast(0L))} / ${formatPlayerClock(duration)}"
                        onClick(label = playAction) { onPlay(); true }
                        progressBarRangeInfo = ProgressBarRangeInfo(
                            if (duration > 0) (position().toFloat() / duration).coerceIn(0f, 1f) else 0f, 0f..1f,
                        )
                        setProgress { v ->
                            if (chromeEnabled && streamSeekable && duration > 0) { commitSeek((duration * v.coerceIn(0f, 1f)).toLong()); true } else false
                        }
                    }
                    .focusable(),
                contentAlignment = Alignment.Center,
            ) {
                ProgressRail(
                    progress = { if (duration > 0) (transportClock.value.toFloat() / duration).coerceIn(0f, 1f) else 0f },
                    focused = progressFocused,
                    playing = playing && visible && controlsVisible,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                ClockText(transportClock, duration, forward = true)
                Text(
                    transportMessage.ifBlank {
                        if (draggingRail || seekHint.isNotEmpty()) seekHint else if (!progressFocused) hint else {
                            if (supportsSeek) "← → 调进度 · 确定$playAction" else "确定$playAction"
                        }
                    },
                    color = if (transportMessage.isNotBlank()) c.foreground else c.accent.copy(alpha = .72f),
                    fontSize = 11.sp, letterSpacing = 1.1.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center, modifier = Modifier.weight(1f).padding(horizontal = 16.dp),
                )
                ClockText(transportClock, duration, forward = false)
            }
            if (phase == PlaybackPhase.Failed && playbackDetail.isNotBlank()) {
                Text(playbackDetail, color = c.muted, fontSize = 12.sp, textAlign = TextAlign.Center,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
            }
            val showFailedSourceAction = phase == PlaybackPhase.Failed && onOtherSources != null
            val favButton = @Composable {
                PlayerIcon(
                    if (favorite) "heartFilled" else "heart",
                    if (favorite) "取消收藏" else "收藏",
                    onFavorite,
                    active = favorite,
                    modifier = Modifier.focusRequester(favFocus).then(rememberControl(favFocus)).then(controlFocus)
                        .focusProperties { right = prevFocus; up = railFocus },
                    onFocused = { hint = if (favorite) "取消收藏" else "收藏" },
                )
            }
            val transportCluster = @Composable { spacing: Dp ->
                Row(horizontalArrangement = Arrangement.spacedBy(spacing), verticalAlignment = Alignment.CenterVertically) {
                    PlayerIcon("prev", "上一首", onPrevious,
                        modifier = Modifier.focusRequester(prevFocus).then(rememberControl(prevFocus)).then(controlFocus)
                            .focusProperties { left = favFocus; right = playFocus; up = railFocus },
                        onFocused = { hint = "上一首" })
                    PlayButton(playing, onPlay,
                        Modifier.focusRequester(playFocus).then(rememberControl(playFocus)).then(controlFocus)
                            .onFocusChanged { playFocused = it.isFocused }
                            .focusProperties { left = prevFocus; right = nextFocus; up = railFocus },
                        onFocused = { hint = if (playing) "暂停" else "播放" })
                    PlayerIcon("next", "下一首", onNext,
                        modifier = Modifier.focusRequester(nextFocus).then(rememberControl(nextFocus)).then(controlFocus)
                            .focusProperties {
                                left = playFocus
                                right = if (showFailedSourceAction) otherSourceFocus else queueFocus
                                up = railFocus
                            },
                        onFocused = { hint = "下一首" })
                }
            }
            val utilityCluster = @Composable { spacing: Dp ->
                Row(horizontalArrangement = Arrangement.spacedBy(spacing), verticalAlignment = Alignment.CenterVertically) {
                    if (showFailedSourceAction) {
                        PlayerIcon("layers", "其他音源", { interaction++; onOtherSources?.invoke() },
                            modifier = Modifier.focusRequester(otherSourceFocus).then(rememberControl(otherSourceFocus)).then(controlFocus)
                                .focusProperties { left = nextFocus; right = queueFocus; up = railFocus },
                            onFocused = { hint = "其他音源 · 切换可播放来源" },
                            text = if (narrowChrome) null else "换源")
                    }
                    PlayerIcon("list", "接下来播放", onQueue,
                        modifier = Modifier.focusRequester(queueFocus).then(rememberControl(queueFocus)).then(controlFocus)
                            .focusProperties {
                                left = if (showFailedSourceAction) otherSourceFocus else nextFocus
                                right = dotsFocus
                                up = railFocus
                            },
                        onFocused = { hint = "接下来播放 · 查看队列" })
                    MoreDots(
                        onClick = { interaction++; menuRow = null; menuOpen = true },
                        modifier = Modifier.focusRequester(dotsFocus).then(rememberControl(dotsFocus)).then(controlFocus)
                            .focusProperties { left = queueFocus; up = railFocus }
                            .onFocusChanged { if (it.isFocused) hint = "更多 · 歌手、专辑、音质与歌词" },
                    )
                }
            }
            if (narrowChrome) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    favButton()
                    transportCluster(8.dp)
                    utilityCluster(6.dp)
                }
            } else {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        favButton()
                    }
                    transportCluster(14.dp)
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                        utilityCluster(10.dp)
                    }
                }
            }
        }

        if (!controlsVisible && !fullVisual) {
            Box(Modifier.fillMaxSize().pointerInput(Unit) {
                detectTapGestures { controlsVisible = true; interaction++ }
            })
        }

        // Once Immersion or AmbientGallery finishes its enter transition, unmount the occluded
        // standard RollingLyrics offscreen FBO so low-end TV GPUs never composite two lyric FBOs.
        var fullVisualSettled by remember { mutableStateOf(false) }
        if (!fullVisual && fullVisualSettled) {
            fullVisualSettled = false
        }

        // Render above the hidden-chrome wake catcher so touch/pointer drag and tap-to-seek
        // on lyrics keep working after standard controls fade out, while staying below overlays.
        if (showLyricPane && !fullVisualSettled) {
            RollingLyrics(
                lyrics, active, lyricStatus, lyricPosition,
                sizes.text, sizes.line, sizes.support, subLyrics,
                Modifier.offset(x = lyricLeft, y = lyricTop).width(lyricWidth).height(lyricHeight)
                    .graphicsLayer {
                        val settle = ((entrance.value - .44f) / .56f).coerceIn(0f, 1f)
                        val eased = settle * settle * (3f - 2f * settle)
                        alpha = eased
                        translationX = 14.dp.toPx() * (1f - eased)
                        translationY = 18.dp.toPx() * (1f - eased)
                    },
                centered = true, fade = .20f, animateLoading = !fullVisual,
                canSeek = supportsSeek && phase != PlaybackPhase.Failed && phase != PlaybackPhase.Finished,
                chromeVisible = controlsVisible,
                lyricOffsetMs = lyricOffsetMs,
                durationMs = duration,
                externalSeekVersion = externalSeekVersion + seekRevision,
                onSeekLine = { target ->
                    commitLyricSeek(target)
                    interaction++
                },
                onSeekUnavailable = {
                    if (phase == PlaybackPhase.Ready) seekNotice++
                    controlsVisible = true
                    interaction++
                },
                onWakeChrome = {
                    controlsVisible = true
                    interaction++
                },
                onBrowseActivity = {
                    browseTick++
                    if (controlsVisible) interaction++
                },
            )
        }

        // Read animation values in graphicsLayer to avoid frame-by-frame recomposition.
        val roomDim = remember { Animatable(0f) }
        LaunchedEffect(fullVisual, motion) {
            if (!fullVisual) fullVisualSettled = false
            val target = if (fullVisual) .62f else 0f
            if (motion) roomDim.animateTo(target, tween(620, easing = FastOutSlowInEasing)) else roomDim.snapTo(target)
            if (fullVisual) fullVisualSettled = true
        }
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = roomDim.value }.background(Color.Black))

        AnimatedVisibility(
            visible = immersive,
            enter = fadeIn(tween(if (motion) 200 else 0, easing = LinearEasing)) +
                scaleIn(tween(if (motion) 620 else 0, easing = FastOutSlowInEasing), initialScale = .968f),
            exit = fadeOut(tween(if (motion) 260 else 0)) +
                scaleOut(tween(if (motion) 300 else 0, easing = FastOutSlowInEasing), targetScale = 1.025f),
        ) {
            Immersion(
                song = song, lyrics = lyrics, lyricStatus = lyricStatus, showLyricPane = showLyricPane,
                clock = transportClock, lyricClock = lyricPosition, duration = duration,
                active = active, sizes = immersionSizes, subLyrics = subLyrics, playing = playing, phase = phase,
                level = l2Level, barVisible = l2Bar, motion = motion, focus = l2Focus,
                canSeek = supportsSeek, onSeek = commitSeek, onSeekLine = commitLyricSeek,
                onScrubPreview = { preview.value = it },
                onScrubDragging = { draggingRail = it },
                externalSeekVersion = externalSeekVersion + seekRevision,
                onPlay = onPlay, onInteraction = { l2Bar = true; l2Level = 0; l2Tick++ }, seekHint = seekHint,
                message = transportMessage,
                skipHud = skipNotice?.let { it.second to it.third },
                oledPixelShift = oledPixelShift && visible,
                onExit = { visualMode = PlayerVisualMode.Standard; interaction++ },
                showQuietBack = showQuietBack,
                lyricOffsetMs = lyricOffsetMs,
                onSeekUnavailable = {
                    if (phase == PlaybackPhase.Ready) seekNotice++
                    l2Bar = true; l2Level = 0; l2Tick++
                },
                onBrowseActivity = {
                    browseTick++
                    if (l2Bar) l2Tick++
                },
            )
        }

        AnimatedVisibility(
            visible = gallery,
            enter = fadeIn(tween(if (motion) 260 else 0, easing = LinearEasing)) +
                scaleIn(tween(if (motion) 620 else 0, easing = FastOutSlowInEasing), initialScale = .976f),
            exit = fadeOut(tween(if (motion) 240 else 0)) +
                scaleOut(tween(if (motion) 280 else 0, easing = FastOutSlowInEasing), targetScale = 1.018f),
        ) {
            AmbientGallery(
                song = song, lyrics = lyrics, active = active,
                clock = transportClock, duration = duration,
                playing = playing, phase = phase,
                level = l2Level, barVisible = l2Bar, motion = motion, focus = l2Focus,
                canSeek = supportsSeek, onSeek = commitSeek,
                onScrubPreview = { preview.value = it },
                onScrubDragging = { draggingRail = it },
                onPlay = onPlay, onInteraction = { l2Bar = true; l2Level = 0; l2Tick++ }, seekHint = seekHint,
                message = transportMessage,
                skipHud = skipNotice?.let { it.second to it.third },
                oledPixelShift = oledPixelShift && visible,
                onExit = { visualMode = PlayerVisualMode.Standard; interaction++ },
                showQuietBack = showQuietBack,
            )
        }

        if (menuOpen) {
            PlayerMenu(
                song = song,
                artistName = artistName, albumName = albumName,
                sourceLabel = sourceSong?.sourceLabel.orEmpty(), stream = stream, playingTier = playingTier,
                platform = sourceSong?.platform,
                ladder = ladder, tiers = tiers,
                qualityEnabled = qualityEnabled, qualitySwitching = qualitySwitching, qualityNotice = qualityNotice,
                playMode = playMode, radioActive = radioActive, radioLoading = radioLoading,
                canArtist = artistName != null && onArtist != null, canAlbum = albumName != null && onAlbum != null,
                hideHeading = hideHeading, onHideHeading = onHideHeading,
                fontLevel = lyricFontLevel, subLyrics = subLyrics, offsetMs = lyricOffsetMs,
                lyricSource = lyricSource, lyricSourceLabel = lyricSourceLabel,
                lyricActiveSource = lyricActiveSource,
                lrclibEnabled = lyricLrclib, kugouEnabled = lyricKugou, neteaseEnabled = lyricNetease,
                lyricStatus = lyricStatus, probes = lyricProbes, onProbe = onProbeLyrics,
                onLyricSource = onLyricSource,
                canCalibrate = lyrics.isNotEmpty(),
                startRowId = menuRow,
                onClose = { action -> pendingMenuAction = action; menuOpen = false; menuRow = null },
                onQuality = { onSelectQuality(it) },
                onSongActions = song?.let { currentSong -> { onSongMenu(currentSong, dotsFocus) } },
                onArtist = { onArtist?.invoke() }, onAlbum = { onAlbum?.invoke() },
                onOtherSources = onOtherSources,
                onMv = if (hasMv) onMv else null,
                onFontLevel = onLyricFontLevel, onSubLyrics = onSubLyrics, onCalibration = onLyricCalibration,
                onMode = onShuffle, onModeStep = onModeStep, onRadio = onRadioToggle,
            )
        }
    }
}

