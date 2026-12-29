package tv.prism.ui.playback

import android.view.ViewConfiguration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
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
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.PrismPagePadding
import tv.prism.ui.widgets.ProvideAuraFrameClock

/* 熄屏稳定后整个播放页会离场（黑屏下不再合成），醒回来是一次全新的组合。入场镜头若
   跟着再来一遍，封面就会从屏幕中间飞回左边——用户看到的是「位置被重置了」。
   入场只属于本次启动的第一次进入播放页。 */
private object SleeveEntrance { var done = false }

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
    onFullVisualChange: (Boolean) -> Unit = {},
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
    onAddToPlaylist: ((Song, FocusRequester) -> Unit)? = null,
    onRemoveFromQueue: (() -> Unit)? = null,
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
    lyricSearch: tv.prism.LyricSearch? = null,
    lyricPluginSearch: Boolean = false,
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
    galleryStyle: String = GalleryStyle.Architect.id,
    playerIdleMinutes: Int = 0,
    playerIdleAction: String = "gallery",
    seekRevision: Int = 0,
    streamTitle: String = "",
) = ProvideAuraFrameClock(active = visible) {
    val motion = LocalAuraMotion.current
    val deviceProfile = LocalDeviceProfile.current
    val isTv = deviceProfile.isTv
    val inTouchMode = rememberInTouchMode()
    val playingTier = playingQuality.ifBlank { quality }
    val currentSeek by rememberUpdatedState(onSeek)
    val currentReadPosition by rememberUpdatedState(readPosition)
    val currentSavedPosition by rememberUpdatedState(position)
    val currentPlayingVisible by rememberUpdatedState(playing && visible)
    val artistName = song?.artist.orEmpty().takeIf { it.isNotBlank() && it != "未知歌手" }
    val albumName = song?.album.orEmpty().takeIf { it.isNotBlank() }
    val sourceSong = playbackSource ?: song
    val sourceLabel = sourceSong?.sourceLabel.orEmpty()
    val stream = streamFormat
    /* Show the actual decoded stream badge (e.g. "FLAC 24/96") once ExoPlayer reports it; never claim lossless before resolved. */
    val qualityText = remember(stream, playingQuality, phase, quality) {
        audioStreamBadge(stream).ifBlank {
            when {
                playingQuality.isNotBlank() -> audioQualityLabel(playingQuality)
                phase.loading -> ""
                else -> audioQualityLabel(quality)
            }
        }
    }

    var visualMode by remember { mutableStateOf(PlayerVisualMode.Standard) }
    val fullVisual = visualMode != PlayerVisualMode.Standard
    if (fullVisual) {
        DisposableEffect(Unit) {
            onFullVisualChange(true)
            onDispose { onFullVisualChange(false) }
        }
    }
    val immersive = visualMode == PlayerVisualMode.Immersion
    val gallery = visualMode == PlayerVisualMode.Gallery || visualMode == PlayerVisualMode.IdleGallery
    var menuOpen by remember { mutableStateOf(menuStartRow != null) }
    var menuRow by remember { mutableStateOf(menuStartRow) }
    var viewsMenuOpen by remember { mutableStateOf(false) }
    var qualityPickerOpen by remember { mutableStateOf(false) }
    var pendingMenuAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val qualityOptions = remember(tiers, ladder) { tiers.ifEmpty { ladder } }
    val viewsMenuVisible = visible && viewsMenuOpen
    val qualityPickerVisible = visible && qualityPickerOpen && qualityEnabled && qualityOptions.isNotEmpty()
    val popupOpen = overlayOpen || viewsMenuVisible || qualityPickerVisible
    LaunchedEffect(song?.key, visible, qualityEnabled, qualityOptions.isEmpty()) {
        qualityPickerOpen = false
    }
    LaunchedEffect(visible) {
        if (!visible) viewsMenuOpen = false
    }
    var controlsVisible by remember { mutableStateOf(true) }
    var pointerSeen by remember { mutableStateOf(false) }
    var touchSeen by remember { mutableStateOf(deviceProfile.touchFirst) }
    val effectiveTouchUi = deviceProfile.touchFirst || inTouchMode || touchSeen
    val showQuietBack = !isTv || pointerSeen || effectiveTouchUi
    var focusedSlot by remember {
        mutableStateOf<PlayerFocusedSlot?>(if (menuStartRow != null) PlayerFocusedSlot.More else PlayerFocusedSlot.Rail)
    }
    var wakeKey by remember { mutableStateOf<Key?>(null) }
    var menuKeyDown by remember(visible, mvOpen, popupOpen, menuOpen) { mutableIntStateOf(-1) }
    var progressFocused by remember { mutableStateOf(false) }
    var playFocused by remember { mutableStateOf(false) }
    var interaction by remember { mutableIntStateOf(0) }
    var browseTick by remember { mutableIntStateOf(0) }
    BackHandler(enabled = visible && mvResolving && !fullVisual && !mvOpen && !popupOpen && !menuOpen, onBack = onBack)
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
        seekNotice > 0 && duration < 0 -> "直播节目无法快进或回退"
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
    val modeFocus = remember { FocusRequester() }
    val dotsFocus = remember { FocusRequester() }
    val mvFocus = remember { FocusRequester() }
    val immersiveFocus = remember { FocusRequester() }
    val galleryFocus = remember { FocusRequester() }
    val portraitToggleFocus = remember { FocusRequester() }
    val stagePrimaryFocus = remember { FocusRequester() }
    val stageSecondaryFocus = remember { FocusRequester() }
    var topControl by remember { mutableStateOf("views") }
    val l2Focus = remember { FocusRequester() }

    val timedLyrics = lyrics.firstOrNull()?.isTimed == true
    val plainLyrics = lyrics.isNotEmpty() && !timedLyrics
    val lyricReader = if (lyrics.isNotEmpty()) {
        remember(song?.key, lyrics) { LazyListState() }
    } else null
    var lyricManualScrollTick by remember(song?.key, lyrics) { mutableIntStateOf(0) }
    val readerScope = rememberCoroutineScope()
    val hasWordLyrics = remember(lyrics) { lyrics.any { !it.words.isNullOrEmpty() } }
    val tier = LocalAuraVisualTier.current
    val lyricPending = lyricStatus == LyricStatus.Loading
    val hasLyrics = lyrics.isNotEmpty()
    var lastSettledHadLyrics by remember { mutableStateOf(false) }
    if (!lyricPending) {
        SideEffect { lastSettledHadLyrics = hasLyrics }
    }
    val showLyricPane = if (lyricPending) lastSettledHadLyrics else hasLyrics
    // Strictly Failed / Finished only — transient Buffering/Loading (including seek buffering) must never
    // flip centeredCover/layoutFraction or replace the right lyric pane with PlayerStatusPane.
    val isPlaybackStatusStage = phase == PlaybackPhase.Failed || phase == PlaybackPhase.Finished
    var fullVisualSettled by remember { mutableStateOf(false) }
    LaunchedEffect(fullVisual) {
        if (!fullVisual) fullVisualSettled = false
    }
    var stageLyricPaneVisible by remember { mutableStateOf(showLyricPane) }
    val lyricsVisiblyMounted = when {
        !visible || gallery -> false
        immersive -> showLyricPane && !isPlaybackStatusStage
        else -> stageLyricPaneVisible && !isPlaybackStatusStage && !fullVisualSettled
    }
    val playheadIntervalMs = computePlayheadIntervalMs(
        visible = visible,
        gallery = gallery,
        lyricsVisiblyMounted = lyricsVisiblyMounted,
        hasWordLyrics = hasWordLyrics,
        timedLyrics = timedLyrics,
        controlsVisible = controlsVisible,
        l2Bar = l2Bar,
        menuOpen = menuOpen,
        popupOpen = popupOpen,
        tier = tier,
    )
    val rawLyricPosition = rememberPlaybackPosition(
        song?.key, position, playing && visible, readPosition, frameIntervalMs = playheadIntervalMs,
    )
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
    val lyricPosition = remember(rawLyricPosition, lyricOffsetMs) {
        derivedStateOf { rawLyricPosition.longValue - lyricOffsetMs }
    }
    val active by remember(lyrics, lyricPosition) {
        derivedStateOf(structuralEqualityPolicy()) { lyrics.lineIndexAt(lyricPosition.value) }
    }
    val lyricRevealAlpha = rememberLyricTrackRevealAlpha(song?.key, hasLyrics, lyricPending, motion)

    val idleTimeout = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(
        10_000L, containsIcons = true, containsText = true, containsControls = true,
    ) ?: 10_000L
    // Auto-clear transient MV error after 4.5s or when the user scrubs / moves focus so it never hogs the top slot.
    var dismissedMvError by remember { mutableStateOf("") }
    var mvErrorAnchorSlot by remember { mutableStateOf<PlayerFocusedSlot?>(null) }
    LaunchedEffect(mvError) {
        if (mvError.isBlank()) {
            dismissedMvError = ""
            mvErrorAnchorSlot = null
        } else {
            dismissedMvError = ""
            mvErrorAnchorSlot = focusedSlot
            delay(4_500L)
            dismissedMvError = mvError
        }
    }
    LaunchedEffect(draggingRail, seekKey, focusedSlot) {
        if (mvError.isNotBlank() && dismissedMvError != mvError) {
            if (draggingRail || seekKey != null || (focusedSlot != null && focusedSlot != mvErrorAnchorSlot)) {
                dismissedMvError = mvError
            }
        }
    }
    val activeMvError = mvError.takeIf { it.isNotBlank() && it != dismissedMvError }.orEmpty()
    val fullVisualTransportMessage = when {
        phase == PlaybackPhase.Failed -> formatPlaybackFailureReason(playbackDetail)
        mvResolving -> "正在解析 MV…"
        activeMvError.isNotBlank() -> "MV 暂不可用"
        playbackDetail.isNotBlank() -> playbackDetail
        else -> phase.message
    }
    val stageStatus = remember(
        song?.title, phase, playing, playbackDetail, lyricPending, lyricStatus, isPlaybackStatusStage, streamTitle,
    ) {
        resolvePlayerStageStatus(
            song = song,
            phase = phase,
            playing = playing,
            playbackDetail = playbackDetail,
            lyricPending = lyricPending,
            lyricStatus = lyricStatus,
            includePlaybackMessages = isPlaybackStatusStage,
            streamTitle = streamTitle,
        )
    }
    val needsAttention = phase.holdControls || phase == PlaybackPhase.WaitingForNetwork || mvResolving

    LaunchedEffect(interaction, playing, visualMode, menuOpen, mvOpen, popupOpen, needsAttention, mvError, idleTimeout, visible, seekKey, draggingRail) {
        controlsVisible = true
        if (visible && playing && !fullVisual && !menuOpen && !mvOpen && !popupOpen && !needsAttention && seekKey == null && !draggingRail) {
            delay(idleTimeout)
            controlsVisible = false
        }
    }
    LaunchedEffect(interaction, browseTick, playing, visualMode, playerIdleMinutes, playerIdleAction, menuOpen, mvOpen, popupOpen, needsAttention, visible, seekKey, draggingRail) {
        if (playerIdleMinutes <= 0 || !visible || !playing || fullVisual || menuOpen || mvOpen || popupOpen || needsAttention || seekKey != null || draggingRail) {
            return@LaunchedEffect
        }
        delay(playerIdleMinutes * 60_000L)
        when (playerIdleAction) {
            "immersion" -> visualMode = PlayerVisualMode.Immersion
            "screen_off" -> onScreenOff()
            else -> visualMode = PlayerVisualMode.IdleGallery
        }
    }
    val controlsAlpha = animateFloatAsState(
        if (controlsVisible && !fullVisual) 1f else 0f, tween(if (motion) 350 else 0), label = "player chrome",
    )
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

    var lastControl by remember { mutableStateOf(if (menuStartRow != null) dotsFocus else railFocus) }
    var restoringControl by remember { mutableStateOf(false) }
    LaunchedEffect(menuStartRow, visible) {
        if (menuStartRow != null && visible) {
            menuRow = menuStartRow
            lastControl = dotsFocus
            focusedSlot = PlayerFocusedSlot.More
            menuOpen = true
            onMenuStartConsumed()
        }
    }
    fun rememberControl(target: FocusRequester) = Modifier.onFocusChanged {
        if (it.isFocused && !restoringControl && visible && controlsVisible && !menuOpen && !mvOpen && !popupOpen && windowFocused) {
            lastControl = target
        }
    }
    fun updateFocusedSlot(slot: PlayerFocusedSlot, isFocused: Boolean) {
        if (isFocused) {
            focusedSlot = slot
        } else if (focusedSlot == slot && controlsVisible && !fullVisual && !menuOpen && !mvOpen && !popupOpen && windowFocused) {
            focusedSlot = null
        }
    }

    PrismPlayerFocusEffects(
        visualMode = visualMode,
        fullVisual = fullVisual,
        inTouchMode = inTouchMode,
        visible = visible,
        mvOpen = mvOpen,
        popupOpen = popupOpen,
        menuOpen = menuOpen,
        controlsVisible = controlsVisible,
        windowFocused = windowFocused,
        hasMv = hasMv,
        phase = phase,
        hasOtherSources = onOtherSources != null,
        topControl = topControl,
        lastControl = lastControl,
        focusedSlot = focusedSlot,
        pendingMenuAction = pendingMenuAction,
        l2Focus = l2Focus,
        parkFocus = parkFocus,
        mvFocus = mvFocus,
        immersiveFocus = immersiveFocus,
        stagePrimaryFocus = stagePrimaryFocus,
        stageSecondaryFocus = stageSecondaryFocus,
        playFocus = playFocus,
        railFocus = railFocus,
        onTopControlChange = { topControl = it },
        onLastControlChange = { lastControl = it },
        onFocusedSlotChange = { focusedSlot = it },
        onRestoringControlChange = { restoringControl = it },
        onConsumePendingMenuAction = { pendingMenuAction = null },
    )
    val immersionPaused = !playing && !phase.loading && !phase.holdControls
    LaunchedEffect(visualMode, l2Tick, immersionPaused, needsAttention, idleTimeout, popupOpen, menuOpen, visible, seekKey, draggingRail) {
        if (!fullVisual || !visible) return@LaunchedEffect
        l2Bar = true
        l2Level = 0
        if (immersionPaused || needsAttention || popupOpen || menuOpen || seekKey != null || draggingRail) return@LaunchedEffect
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
    fun showFullVisualControls() {
        // Only the first wake after idle entry needs protection. Keep active gestures in their current mode.
        if (!l2Bar && visualMode == PlayerVisualMode.IdleGallery) visualMode = PlayerVisualMode.Gallery
        l2Bar = true
        l2Level = 0
        l2Tick++
    }
    val fullVisualPrevious = {
        showFullVisualControls()
        if (if (radioActive) queueIndex > 0 else queueSize > 1) {
            onPrevious()
            skipNotice = Triple(++skipToken, "prev", "上一首")
        } else {
            skipNotice = Triple(++skipToken, "prev", if (radioActive) "已是第一首曲目" else "当前队列仅有一首曲目")
        }
    }
    val fullVisualNext = {
        showFullVisualControls()
        if (queueSize > 1 || radioActive || personalRadarActive) {
            onNext()
            skipNotice = Triple(++skipToken, "next", "下一首")
        } else {
            skipNotice = Triple(++skipToken, "next", "当前队列仅有一首曲目")
        }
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
                onTouchActivity = {
                    if (!pointerSeen) pointerSeen = true
                    if (!touchSeen) touchSeen = true
                },
                isChromeHidden = {
                    if (visualMode != PlayerVisualMode.Standard) !l2Bar || l2Level > 0 else !controlsVisible
                },
                onWakeChrome = {
                    if (visualMode != PlayerVisualMode.Standard) {
                        showFullVisualControls()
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
            .prismPlayerKeyHandling(
                touchFirst = deviceProfile.touchFirst,
                touchSeen = { touchSeen },
                onClearTouchSeen = { touchSeen = false },
                wakeKey = { wakeKey },
                onWakeKeyChange = { wakeKey = it },
                menuKeyDown = { menuKeyDown },
                onMenuKeyDownChange = { menuKeyDown = it },
                visible = visible,
                mvOpen = mvOpen,
                popupOpen = popupOpen,
                menuOpen = menuOpen,
                fullVisual = fullVisual,
                immersive = immersive,
                idleGallery = visualMode == PlayerVisualMode.IdleGallery,
                controlsVisible = { controlsVisible },
                onControlsVisibleChange = { controlsVisible = it },
                l2Bar = { l2Bar },
                onWakeFullVisual = ::showFullVisualControls,
                onBumpL2Tick = { l2Tick++ },
                onBumpInteraction = { interaction++ },
                onExitFullVisual = { visualMode = PlayerVisualMode.Standard; interaction++ },
                onBack = onBack,
                onQueue = onQueue,
                lyricReader = lyricReader,
                timedLyrics = timedLyrics,
                plainLyrics = plainLyrics,
                onBumpLyricManualScrollTick = { lyricManualScrollTick++ },
                readerScope = readerScope,
                motion = motion,
                onFullVisualPrevious = fullVisualPrevious,
                onFullVisualNext = fullVisualNext,
                draggingRail = draggingRail,
                seekControlsFocused = seekControlsFocused,
                progressFocused = progressFocused,
                canSeek = canSeek,
                explainUnavailable = explainUnavailable,
                onBumpSeekNotice = { if (duration >= 0 || seekNotice == 0) seekNotice++ },
                stepPreview = ::stepPreview,
                seekKey = { seekKey },
                onSeekKeyChange = { seekKey = it },
                preview = preview,
                commitSeek = commitSeek,
                songControl = songControl,
                playFocused = playFocused,
                confirmKey = { confirmKey },
                onConfirmKeyChange = { confirmKey = it },
                onPlay = onPlay,
            )
            .focusable(),
    ) {
        val w = maxWidth
        val h = maxHeight
        val title = song?.title ?: "音乐，即将响起"
        var portraitCoverOnlyOverride by remember(song?.key) { mutableStateOf<Boolean?>(null) }
        val metrics = rememberPrismPlayerStageMetrics(
            w = w,
            h = h,
            insetStart = insetStart,
            insetEnd = insetEnd,
            insetTop = insetTop,
            insetBottom = insetBottom,
            padX = padX,
            padTop = padTop,
            touchFirst = effectiveTouchUi,
            showLyricPane = showLyricPane,
            portraitCoverOnlyOverride = portraitCoverOnlyOverride,
            motion = motion,
            title = title,
            artistName = artistName,
            qualityText = qualityText,
            sourceLabel = sourceLabel,
            priorityStatusHeadline = if (stageStatus.isPlaybackPriority) stageStatus.headline else "",
            priorityStatusHasIndicator = stageStatus.tone == PlayerStatusTone.Loading,
            hasPlaybackStatusStage = isPlaybackStatusStage,
            reserveStreamTitle = duration < 0,
        )
        LaunchedEffect(metrics.effectiveShowLyricPane) {
            stageLyricPaneVisible = metrics.effectiveShowLyricPane
        }
        val stageOwnsPlaybackStatus = isPlaybackStatusStage
        val topTransportMessage = when {
            mvResolving -> if (inTouchMode) "正在解析 MV…" else "正在解析 MV… · 返回取消"
            activeMvError.isNotBlank() -> "MV 暂不可用"
            stageOwnsPlaybackStatus -> ""
            playbackDetail.isNotBlank() -> playbackDetail
            else -> phase.message
        }
        val liveFocusHint = derivePlayerFocusHint(
            slot = focusedSlot,
            inTouchMode = inTouchMode,
            supportsSeek = supportsSeek && phase != PlaybackPhase.Failed && phase != PlaybackPhase.Finished,
            playAction = playAction,
            favorite = favorite,
            playMode = playMode,
            mvResolving = mvResolving,
            galleryStyle = galleryStyle,
            plainLyrics = plainLyrics,
        )
        val centerHint = when {
            draggingRail || seekHint.isNotEmpty() -> seekHint
            topTransportMessage.isNotBlank() -> topTransportMessage
            else -> liveFocusHint
        }
        val mobileTransport = metrics.narrowChrome
        val showTopFavorite = mobileTransport && (!metrics.portraitStack || metrics.compactLyricsHeader || isPlaybackStatusStage)
        val showStageFavorite = metrics.portraitStack && metrics.centeredCover && !isPlaybackStatusStage && !showTopFavorite
        val showPortraitLyricToggle = metrics.portraitStack && !isPlaybackStatusStage && metrics.canTogglePortraitCover
        val portraitStageUpFocus = when (topControl) {
            "mv" -> if (hasMv) mvFocus else immersiveFocus
            "toggle" -> if (showPortraitLyricToggle) portraitToggleFocus else immersiveFocus
            "more" -> dotsFocus
            else -> immersiveFocus
        }
        val playingTierLabel = remember(playingTier) { audioQualityLabel(playingTier) }
        val togglePortraitLyricsAction: (() -> Unit)? = if (metrics.canTogglePortraitCover) {
            {
                val currentCoverOnly = portraitCoverOnlyOverride ?: metrics.defaultPortraitCoverOnly
                portraitCoverOnlyOverride = !currentCoverOnly
                controlsVisible = true
                interaction++
            }
        } else null
        val otherSourcesAction: (() -> Unit)? = onOtherSources?.let { open ->
            {
                interaction++
                open()
            }
        }

        if (!fullVisualSettled) {
            PlayerBackdrop(
                song = song,
                centerX = if (metrics.portraitStack || metrics.compactLyricsHeader) 0.34f else (metrics.identityX + metrics.artSize / 2) / w,
                centerY = when {
                    metrics.compactLyricsHeader -> 0.28f
                    metrics.portraitStack -> 0.30f
                    else -> (metrics.identityY + metrics.artSize / 2) / h
                },
                ambientAlpha = if (metrics.compactLyricsHeader) .42f else 1f,
            )
        }

        PlayerTopChrome(
            isTv = isTv,
            touchFirst = effectiveTouchUi,
            innerWidth = metrics.innerW,
            ultraShort = metrics.ultraShort,
            narrowChrome = metrics.narrowChrome,
            effPadX = metrics.effPadX,
            effPadTop = metrics.effPadTop,
            topChromeInsets = topChromeInsets,
            controlsAlpha = { controlsAlpha.value },
            controlSemantics = controlSemantics,
            controlFocus = controlFocus,
            chromeEnabled = chromeEnabled,
            queueIndex = queueIndex,
            queueSize = queueSize,
            playing = playing,
            phase = phase,
            centerHint = centerHint,
            centerHintIsAlert = topTransportMessage.isNotBlank(),
            suppressDefaultStatus = stageOwnsPlaybackStatus,
            hasMv = hasMv,
            mvResolving = mvResolving,
            mvFailed = mvError.isNotBlank() && !mvResolving,
            mvFocus = mvFocus,
            immersiveFocus = immersiveFocus,
            galleryFocus = galleryFocus,
            dotsFocus = dotsFocus,
            railFocus = railFocus,
            rememberControl = ::rememberControl,
            onBack = onBack,
            onQueue = onQueue,
            onMv = onMv,
            onOpenImmersion = { visualMode = PlayerVisualMode.Immersion; interaction++ },
            onOpenGallery = { visualMode = PlayerVisualMode.Gallery; interaction++ },
            onOpenMoreMenu = { interaction++; menuRow = null; menuOpen = true },
            onTopControl = { topControl = it },
            onSlotFocusChanged = ::updateFocusedSlot,
            showTopFavorite = showTopFavorite,
            favorite = favorite,
            favFocus = if (showTopFavorite) favFocus else null,
            onFavorite = onFavorite,
            showPortraitLyricToggle = showPortraitLyricToggle,
            showingLyrics = metrics.compactLyricsHeader,
            portraitToggleFocus = portraitToggleFocus,
            onTogglePortraitLyrics = togglePortraitLyricsAction,
            onOpenViews = {
                interaction++
                lastControl = immersiveFocus
                viewsMenuOpen = true
            },
            viewsFocus = immersiveFocus,
            downTargetFocus = when {
                isPlaybackStatusStage -> stagePrimaryFocus
                showStageFavorite -> favFocus
                else -> railFocus
            },
        )

        if (!fullVisualSettled) {
            PlayerCoverAndIdentityStage(
                song = song,
                title = title,
                artistName = artistName,
                sourceLabel = sourceLabel,
                qualityText = qualityText,
                platform = sourceSong?.platform,
                lyrics = lyrics,
                activeLyric = active,
                lyricPending = lyricPending,
                stageStatus = stageStatus,
                centeredCover = metrics.centeredCover,
                portraitStack = metrics.portraitStack,
                compactLyricsHeader = metrics.compactLyricsHeader,
                carHorizontalSplit = metrics.carHorizontalSplit,
                compactIdentity = metrics.compactIdentity,
                playing = playing && !fullVisualSettled,
                motion = motion,
                occluded = fullVisual,
                stageWidth = w,
                stageHeight = h,
                stageTop = metrics.stageTop,
                availStageHeight = metrics.stageH,
                effPadX = metrics.effPadX,
                identityX = metrics.identityX,
                identityY = metrics.identityY,
                artSize = metrics.artSize,
                identityGap = metrics.identityGap,
                lockupText = metrics.lockupText,
                columnWidth = metrics.columnWidth,
                entranceProgress = { entrance.value },
                chromeEnabled = chromeEnabled,
                onTogglePortraitCover = togglePortraitLyricsAction,
                onOtherSources = otherSourcesAction,
                phase = phase,
                playbackDetail = playbackDetail,
                favorite = favorite,
                qualityLabel = playingTierLabel,
                favFocus = if (showStageFavorite) favFocus else null,
                stagePrimaryFocus = stagePrimaryFocus,
                stageSecondaryFocus = stageSecondaryFocus,
                stageUpFocus = if (showStageFavorite) portraitStageUpFocus else immersiveFocus,
                stageDownFocus = railFocus,
                rememberControl = ::rememberControl,
                onSlotFocusChanged = ::updateFocusedSlot,
                onFavorite = onFavorite,
                onRetryOrPlay = onPlay,
            )
        }

        PlayerTransportDeck(
            songKey = song?.key,
            visualModeKey = visualMode,
            touchFirst = effectiveTouchUi,
            innerWidth = metrics.innerW,
            ultraShort = metrics.ultraShort,
            narrowChrome = metrics.narrowChrome,
            effPadX = metrics.effPadX,
            effPadBottom = metrics.effPadBottom,
            bottomChromeInsets = bottomChromeInsets,
            controlsAlpha = { controlsAlpha.value },
            controlSemantics = controlSemantics,
            controlFocus = controlFocus,
            chromeEnabled = chromeEnabled,
            supportsSeek = supportsSeek,
            duration = duration,
            position = position,
            transportClock = transportClock,
            preview = preview,
            seekKey = seekKey,
            draggingRail = draggingRail,
            onDraggingRailChange = { draggingRail = it },
            progressFocused = progressFocused,
            onProgressFocusedChange = { progressFocused = it },
            onPlayFocusedChange = { playFocused = it },
            playing = playing && !fullVisualSettled,
            phase = phase,
            playMode = playMode,
            visible = visible,
            controlsVisible = controlsVisible,
            favorite = favorite,
            playAction = playAction,
            topControl = topControl,
            hasMv = hasMv,
            railFocus = railFocus,
            favFocus = favFocus,
            prevFocus = prevFocus,
            playFocus = playFocus,
            nextFocus = nextFocus,
            otherSourceFocus = otherSourceFocus,
            queueFocus = queueFocus,
            modeFocus = modeFocus,
            dotsFocus = dotsFocus,
            mvFocus = mvFocus,
            immersiveFocus = immersiveFocus,
            galleryFocus = galleryFocus,
            rememberControl = ::rememberControl,
            commitSeek = commitSeek,
            onInteraction = { interaction++ },
            onSlotFocusChanged = ::updateFocusedSlot,
            onPlay = onPlay,
            onPrevious = onPrevious,
            onNext = onNext,
            onFavorite = onFavorite,
            onQueue = onQueue,
            onCycleMode = onShuffle,
            onOtherSources = onOtherSources,
            mobileLayout = mobileTransport,
            qualityLabel = playingTierLabel,
            onQualityClick = if (qualityEnabled && qualityOptions.isNotEmpty()) {
                {
                    interaction++
                    lastControl = otherSourceFocus
                    qualityPickerOpen = true
                }
            } else null,
            stageActionFocus = when {
                isPlaybackStatusStage -> stagePrimaryFocus
                showStageFavorite -> favFocus
                else -> null
            },
            topViewsFocus = immersiveFocus,
            topPortraitToggleFocus = if (showPortraitLyricToggle) portraitToggleFocus else null,
            topFavoriteFocus = if (showTopFavorite) favFocus else null,
        )

        if (!controlsVisible && !fullVisual) {
            Box(Modifier.fillMaxSize().pointerInput(Unit) {
                detectTapGestures { controlsVisible = true; interaction++ }
            })
        }

        PlayerStageRightPane(
            metrics = metrics,
            isPlaybackStatusStage = isPlaybackStatusStage,
            fullVisualSettled = fullVisualSettled,
            fullVisual = fullVisual,
            phase = phase,
            playbackDetail = playbackDetail,
            playing = playing,
            chromeEnabled = chromeEnabled,
            stagePrimaryFocus = stagePrimaryFocus,
            stageSecondaryFocus = stageSecondaryFocus,
            immersiveFocus = immersiveFocus,
            railFocus = railFocus,
            rememberControl = ::rememberControl,
            otherSourcesAction = otherSourcesAction,
            onPlay = onPlay,
            lyrics = lyrics,
            active = active,
            lyricStatus = lyricStatus,
            lyricPosition = lyricPosition,
            sizes = sizes,
            subLyrics = subLyrics,
            entranceProgress = { entrance.value },
            lyricRevealAlpha = lyricRevealAlpha,
            supportsSeek = supportsSeek,
            controlsVisible = controlsVisible,
            lyricOffsetMs = lyricOffsetMs,
            duration = duration,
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

        val fullVisualTouchOverride = if (!deviceProfile.touchFirst && touchSeen) true else null
        PrismPlayerOverlays(
            song = song,
            sourceSong = sourceSong,
            artistName = artistName,
            albumName = albumName,
            stream = stream,
            streamTitle = streamTitle,
            playingTier = playingTier,
            lyrics = lyrics,
            lyricStatus = lyricStatus,
            showLyricPane = showLyricPane,
            lyricReader = lyricReader,
            lyricManualScrollTick = lyricManualScrollTick,
            transportClock = transportClock,
            lyricPosition = lyricPosition,
            duration = duration,
            active = active,
            immersionSizes = immersionSizes,
            subLyrics = subLyrics,
            playing = playing,
            phase = phase,
            fullVisual = fullVisual,
            immersive = immersive,
            gallery = gallery,
            l2Level = l2Level,
            l2Bar = l2Bar,
            motion = motion,
            l2Focus = l2Focus,
            dotsFocus = dotsFocus,
            supportsSeek = supportsSeek,
            externalSeekVersion = externalSeekVersion,
            seekRevision = seekRevision,
            fullVisualTouchOverride = fullVisualTouchOverride,
            seekHint = seekHint,
            fullVisualTransportMessage = fullVisualTransportMessage,
            skipNotice = skipNotice,
            oledPixelShift = oledPixelShift,
            visible = visible,
            showQuietBack = showQuietBack,
            lyricOffsetMs = lyricOffsetMs,
            galleryStyle = galleryStyle,
            viewsMenuVisible = viewsMenuVisible,
            qualityPickerVisible = qualityPickerVisible,
            qualityOptions = qualityOptions,
            menuOpen = menuOpen,
            menuRow = menuRow,
            ladder = ladder,
            tiers = tiers,
            qualityEnabled = qualityEnabled,
            qualitySwitching = qualitySwitching,
            qualityNotice = qualityNotice,
            playMode = playMode,
            radioActive = radioActive,
            radioLoading = radioLoading,
            hideHeading = hideHeading,
            lyricFontLevel = lyricFontLevel,
            lyricSource = lyricSource,
            lyricSourceLabel = lyricSourceLabel,
            lyricActiveSource = lyricActiveSource,
            lyricSearch = lyricSearch,
            lyricPluginSearch = lyricPluginSearch,
            lyricLrclib = lyricLrclib,
            lyricKugou = lyricKugou,
            lyricNetease = lyricNetease,
            lyricProbes = lyricProbes,
            timedLyrics = timedLyrics,
            hasMv = hasMv,
            favorite = favorite,
            onFullVisualSettledChange = { fullVisualSettled = it },
            onCommitSeek = commitSeek,
            onCommitLyricSeek = commitLyricSeek,
            onScrubPreview = { preview.value = it },
            onScrubDragging = { draggingRail = it },
            onPlay = onPlay,
            onPrevious = onPrevious,
            onNext = onNext,
            onFullVisualPrevious = fullVisualPrevious,
            onFullVisualNext = fullVisualNext,
            onFullVisualInteraction = ::showFullVisualControls,
            onExitFullVisual = { visualMode = PlayerVisualMode.Standard; interaction++ },
            onSeekUnavailable = {
                if (phase == PlaybackPhase.Ready) seekNotice++
                showFullVisualControls()
            },
            onBrowseActivity = {
                browseTick++
                if (l2Bar) l2Tick++
            },
            onDismissViewsMenu = { viewsMenuOpen = false },
            onOpenImmersion = {
                viewsMenuOpen = false
                visualMode = PlayerVisualMode.Immersion
                interaction++
            },
            onOpenGallery = {
                viewsMenuOpen = false
                visualMode = PlayerVisualMode.Gallery
                interaction++
            },
            onScreenOff = {
                viewsMenuOpen = false
                onScreenOff()
            },
            onDismissQualityPicker = { qualityPickerOpen = false },
            onSelectQuality = onSelectQuality,
            onCloseMenu = { action -> pendingMenuAction = action; menuOpen = false; menuRow = null },
            onAddToPlaylist = onAddToPlaylist,
            onSongMenu = onSongMenu,
            onRemoveFromQueue = onRemoveFromQueue,
            onArtist = onArtist,
            onAlbum = onAlbum,
            onOtherSources = onOtherSources,
            onMv = onMv,
            onHideHeading = onHideHeading,
            onLyricFontLevel = onLyricFontLevel,
            onSubLyrics = onSubLyrics,
            onLyricCalibration = onLyricCalibration,
            onProbeLyrics = onProbeLyrics,
            onLyricSource = onLyricSource,
            onShuffle = onShuffle,
            onModeStep = onModeStep,
            onRadioToggle = onRadioToggle,
            onFavorite = onFavorite,
        )
    }
}
