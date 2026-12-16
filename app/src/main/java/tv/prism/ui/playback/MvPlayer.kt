package tv.prism.ui.playback

import android.content.Context
import android.view.KeyEvent
import android.view.ViewConfiguration
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import tv.prism.lyrics.LyricLine
import tv.prism.lyrics.lineIndexAt
import tv.prism.playback.MvRemoteSession
import tv.prism.playback.VideoQualityOption
import tv.prism.playback.VideoSource
import tv.prism.playback.mvQualityLabel
import tv.prism.playback.videoStreamLabel
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismConfirmKeys
import tv.prism.ui.widgets.prismColors
import tv.prism.ui.widgets.requestAfterScroll

private data class MvHudFeedback(val icon: String, val label: String, val token: Int)

/** MV has its own player and surface; the caller owns pausing/resuming the music session. */
@Composable
fun MvPlayer(
    source: VideoSource,
    title: String,
    artist: String,
    progressKey: String = "",
    songPositionMs: Long = 0L,
    songDurationMs: Long = 0L,
    lyrics: List<LyricLine> = emptyList(),
    subLyrics: Boolean = true,
    lyricOffsetMs: Long = 0L,
    qualitySwitching: String = "",
    onSelectQuality: ((String) -> Unit)? = null,
    onPrevMv: (() -> Unit)? = null,
    onNextMv: (() -> Unit)? = null,
    externalNotice: Pair<Int, String>? = null,
    onRemoteSession: (MvRemoteSession?) -> Unit = {},
    onClose: () -> Unit,
) {
    val theme = LocalPrismColors.current
    val focusTargets = rememberMvFocusTargets()
    val lastControlState = remember(focusTargets) { mutableStateOf(focusTargets.railFocus) }
    // Video always has a dark canvas, including when the rest of the app uses the light theme.
    CompositionLocalProvider(LocalPrismColors provides if (theme.panel.luminance() > .5f) prismColors("gold") else theme) {
        key(progressKey) {
            MvPlayback(
                source = source,
                title = title,
                artist = artist,
                progressKey = progressKey,
                songPositionMs = songPositionMs,
                songDurationMs = songDurationMs,
                lyrics = lyrics,
                subLyrics = subLyrics,
                lyricOffsetMs = lyricOffsetMs,
                qualitySwitching = qualitySwitching,
                onSelectQuality = onSelectQuality,
                onPrevMv = onPrevMv,
                onNextMv = onNextMv,
                externalNotice = externalNotice,
                onRemoteSession = onRemoteSession,
                onClose = onClose,
                focusTargets = focusTargets,
                lastControlState = lastControlState,
            )
        }
    }
}

@Composable
@OptIn(UnstableApi::class)
private fun MvPlayback(
    source: VideoSource,
    title: String,
    artist: String,
    progressKey: String,
    songPositionMs: Long,
    songDurationMs: Long,
    lyrics: List<LyricLine>,
    subLyrics: Boolean,
    lyricOffsetMs: Long,
    qualitySwitching: String,
    onSelectQuality: ((String) -> Unit)?,
    onPrevMv: (() -> Unit)?,
    onNextMv: (() -> Unit)?,
    externalNotice: Pair<Int, String>?,
    onRemoteSession: (MvRemoteSession?) -> Unit,
    onClose: () -> Unit,
    focusTargets: MvFocusTargets,
    lastControlState: MutableState<FocusRequester>,
) {
    val context = LocalContext.current
    val deviceProfile = LocalDeviceProfile.current
    val isTv = deviceProfile.isTv
    val safeHudInsets = if (!isTv) WindowInsets.systemBars.union(WindowInsets.displayCutout) else null
    val topHudInsets = if (safeHudInsets != null) {
        Modifier.windowInsetsPadding(safeHudInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
    } else Modifier
    val bottomHudInsets = if (safeHudInsets != null) {
        Modifier.windowInsetsPadding(safeHudInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
    } else Modifier
    val allHudInsets = if (safeHudInsets != null) {
        Modifier.windowInsetsPadding(safeHudInsets)
    } else Modifier
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val motion = LocalAuraMotion.current
    val scope = rememberCoroutineScope()
    val close by rememberUpdatedState(onClose)
    val prefs = remember(context) { context.getSharedPreferences("mv_progress", Context.MODE_PRIVATE) }
    val savedStart = remember { if (progressKey.isBlank()) 0L else prefs.getLong(progressKey, 0L).coerceAtLeast(0L) }
    val currentHeaders = remember { mutableStateOf(source.headers) }
    SideEffect {
        currentHeaders.value = source.headers
    }
    val candidateUrls = remember(source.url, source.backupUrls) {
        mvCandidateVideoUrls(source)
    }
    val candidateAudioUrls = remember(source.audioUrl, source.backupAudioUrls) {
        mvCandidateAudioUrls(source)
    }
    val candidateCount = mvCandidateAttemptCount(candidateUrls, candidateAudioUrls)
    // Keep single state holder across quality switches so the retained ExoPlayer
    // listener and TransferListener always write into the live state read by MvMenu.
    val streamGeneration = remember { java.util.concurrent.atomic.AtomicInteger(0) }
    val trackSizes = remember { java.util.concurrent.ConcurrentHashMap<String, Long>() }
    var onBytesSink by remember { mutableStateOf<((Long) -> Unit)?>(null) }
    val mediaSourceFactory = rememberMvMediaSourceFactory(
        context = context,
        scope = scope,
        currentHeaders = currentHeaders,
        streamGeneration = streamGeneration,
        trackSizes = trackSizes,
        onStreamBytesChanged = { sum -> onBytesSink?.invoke(sum) },
    )
    val player = rememberMvExoPlayer(context, mediaSourceFactory)
    val sessionState = remember {
        MvExoSessionState(
            initialSizeBytes = source.sizeBytes,
            initialVideoSize = player.videoSize.takeIf { it.width > 0 && it.height > 0 },
            initialAudioSessionId = player.audioSessionId,
            streamGeneration = streamGeneration,
            trackSizes = trackSizes,
        )
    }
    SideEffect {
        onBytesSink = { sum ->
            if (sum != sessionState.streamBytes) sessionState.streamBytes = sum
        }
    }
    var lastCandidateKey by remember { mutableStateOf(candidateUrls to candidateAudioUrls) }
    val candidateKey = candidateUrls to candidateAudioUrls
    if (lastCandidateKey != candidateKey) {
        lastCandidateKey = candidateKey
        sessionState.urlIndex = 0
    }
    val (activeStreamUrl, activeAudioUrl) = resolveMvCandidatePair(
        candidateUrls,
        candidateAudioUrls,
        sessionState.urlIndex,
        source.url,
    )
    val latestStreamUrl by rememberUpdatedState(activeStreamUrl)
    val latestAudioUrl by rememberUpdatedState(activeAudioUrl)

    var lastControl by lastControlState
    var railFocused by remember { mutableStateOf(false) }
    var focusedSlot by remember { mutableStateOf<MvFocusedSlot?>(MvFocusedSlot.Rail) }
    var chrome by remember { mutableStateOf(true) }
    var menuOpen by remember { mutableStateOf(false) }
    var interaction by remember { mutableIntStateOf(0) }
    var closing by remember { mutableStateOf(false) }
    var loopOne by remember { mutableStateOf(false) }
    var speedIndex by remember { mutableIntStateOf(1) }
    var volumeDb by remember {
        mutableIntStateOf(prefs.getInt("pref_mv_volume_db", 0).let { if (it in mvVolumeDbOptions) it else 0 })
    }
    val mvConfig = LocalConfiguration.current
    val mvContainerSize = LocalWindowInfo.current.containerSize
    val isPortraitWindow = if (mvConfig.screenWidthDp > 0 && mvConfig.screenHeightDp > 0) {
        mvConfig.screenHeightDp > mvConfig.screenWidthDp
    } else {
        mvContainerSize.height > mvContainerSize.width
    }
    var landscapeFillPref by remember { mutableStateOf(prefs.getBoolean("pref_fill_screen", false)) }
    var portraitFillOverride by remember(isPortraitWindow) { mutableStateOf(false) }
    val fillScreen = if (isPortraitWindow) portraitFillOverride else landscapeFillPref
    // Lyrics are off by default because MusicFree lacks MV subtitle timings and MV duration often differs from audio.
    var showLyrics by remember { mutableStateOf(false) }
    var wakeKey by remember { mutableStateOf<Key?>(null) }
    var seekKey by remember { mutableStateOf<Key?>(null) }
    var repeatingSeek by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<Long?>(null) }
    var dragging by remember { mutableStateOf(false) }
    var seekNotice by remember { mutableStateOf(false) }
    var hudToken by remember { mutableIntStateOf(0) }
    var hud by remember { mutableStateOf<MvHudFeedback?>(null) }
    var menuNotice by remember { mutableStateOf("") }
    var menuNoticeToken by remember { mutableIntStateOf(0) }
    val scrim = remember { Animatable(1f) }
    val clock = rememberPlaybackPosition(
        progressKey,
        { sessionState.position },
        sessionState.advancing,
        { player.currentPosition.coerceAtLeast(0L) },
        frameIntervalMs = if (chrome || showLyrics) 64L else 500L,
    )
    val displayPosition = { preview ?: clock.longValue }
    val time by remember { derivedStateOf { mvTime(displayPosition()) } }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val canSeek = sessionState.seekable && sessionState.duration > 0 && sessionState.error.isBlank() && !closing
    val latestCanSeek by rememberUpdatedState(canSeek)
    val latestFillScreen by rememberUpdatedState(fillScreen)
    val canScrubRail = railFocused && canSeek && !menuOpen && windowFocused
    LaunchedEffect(canScrubRail) {
        if (!canScrubRail && !dragging) {
            seekKey = null
            repeatingSeek = false
            preview = null
        }
    }
    val speed = mvSpeedOptions[speedIndex]
    val activeLyricIndex by remember(lyrics, lyricOffsetMs, clock) {
        derivedStateOf(structuralEqualityPolicy()) {
            if (lyrics.isEmpty()) -1 else lyrics.lineIndexAt(clock.longValue - lyricOffsetMs)
        }
    }

    fun showHud(icon: String, label: String = "") {
        if (menuOpen) {
            if (label.isNotBlank()) {
                menuNotice = label
                menuNoticeToken++
            }
            hud = null
        } else {
            hudToken++
            hud = MvHudFeedback(icon, label, hudToken)
        }
    }
    fun clearSavedProgress() {
        if (progressKey.isNotBlank()) prefs.edit().remove(progressKey).apply()
    }
    fun saveProgress() {
        if (progressKey.isBlank()) return
        val at = player.currentPosition.coerceAtLeast(0L)
        val total = player.duration.coerceAtLeast(0L)
        if (sessionState.firstFrame && !sessionState.ended && at > 2_000 && (total <= 0 || at < total - 4_000)) {
            prefs.edit().putLong(progressKey, at).apply()
        } else {
            prefs.edit().remove(progressKey).apply()
        }
    }
    fun leave() {
        if (closing) return
        closing = true
        preview = null
        seekKey = null
        repeatingSeek = false
        saveProgress()
        player.pause()
        scope.launch {
            scrim.animateTo(1f, tween(if (motion) 220 else 0, easing = FastOutSlowInEasing))
            close()
        }
    }
    fun togglePlayback(showOverlay: Boolean = !chrome) {
        interaction++
        when {
            sessionState.ended -> {
                player.seekTo(0)
                player.play()
                if (showOverlay) showHud("play", "")
            }
            player.playWhenReady -> {
                player.pause()
                if (showOverlay) showHud("pause", "")
            }
            else -> {
                player.play()
                if (showOverlay) showHud("play", "")
            }
        }
    }
    fun seekTo(at: Long, feedbackIcon: String? = null, feedbackLabel: String? = null) {
        if (!latestCanSeek) {
            seekNotice = true
            return
        }
        val target = at.coerceIn(0L, sessionState.duration)
        player.seekTo(target)
        sessionState.position = target
        interaction++
        if (feedbackIcon != null && feedbackLabel != null) showHud(feedbackIcon, feedbackLabel)
    }
    fun stepBy(deltaMs: Long) {
        if (!latestCanSeek) {
            seekNotice = true
            return
        }
        val target = (player.currentPosition.coerceAtLeast(0L) + deltaMs).coerceIn(0L, sessionState.duration)
        seekTo(
            target,
            feedbackIcon = if (deltaMs >= 0) "forward" else "rewind",
            feedbackLabel = if (deltaMs >= 0) "快进 ${deltaMs / 1000} 秒" else "快退 ${-deltaMs / 1000} 秒",
        )
    }
    fun restartPlayback() {
        interaction++
        sessionState.ended = false
        clearSavedProgress()
        player.seekTo(0L)
        sessionState.position = 0L
        player.play()
        showHud("undo", "从头播放")
    }
    fun toggleFill(target: Boolean = !latestFillScreen) {
        interaction++
        if (isPortraitWindow) {
            portraitFillOverride = target
        } else {
            landscapeFillPref = target
            prefs.edit().putBoolean("pref_fill_screen", target).apply()
        }
        showHud("aspect", if (target) "画面铺满" else "适应画面")
    }
    fun stepSpeed(dir: Int, wrap: Boolean = false) {
        interaction++
        val nextIndex = if (wrap && dir > 0) (speedIndex + 1) % mvSpeedOptions.size else (speedIndex + dir).coerceIn(0, mvSpeedOptions.lastIndex)
        if (nextIndex != speedIndex) {
            speedIndex = nextIndex
            val next = mvSpeedOptions[speedIndex]
            player.setPlaybackSpeed(next)
            showHud("play", "${mvSpeedLabel(next)} 倍速")
        }
    }
    fun toggleLoop(target: Boolean = !loopOne) {
        interaction++
        loopOne = target
        player.repeatMode = if (loopOne) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        showHud("repeatOne", if (loopOne) "单曲循环已开启" else "单曲循环已关闭")
    }
    fun stepVolume(dir: Int) {
        interaction++
        val current = mvVolumeDbOptions.indexOf(volumeDb).takeIf { it >= 0 } ?: 3
        val next = (current + dir).coerceIn(0, mvVolumeDbOptions.lastIndex)
        if (next != current) {
            volumeDb = mvVolumeDbOptions[next]
            prefs.edit().putInt("pref_mv_volume_db", volumeDb).apply()
            showHud("fader", "MV 音量 ${mvVolumeLabel(volumeDb)}")
        }
    }
    fun toggleLyrics(target: Boolean = !showLyrics) {
        interaction++
        showLyrics = target
        showHud("lyric", if (showLyrics) "已开启参考歌词" else "已关闭参考歌词")
    }

    BindMvLoudnessEnhancer(
        player = player,
        audioSessionId = sessionState.audioSessionId,
        volumeDb = volumeDb,
    )

    val qualityBadge = when {
        sessionState.videoSize != null && sessionState.videoSize!!.height > 0 -> mvQualityLabel("", sessionState.videoSize!!.height)
        source.quality.isNotBlank() -> mvQualityLabel(source.quality)
        else -> null
    }?.takeIf { it.isNotBlank() }
    val streamSpecLabel = remember(sessionState.videoFormat, sessionState.videoSize, sessionState.streamBytes, sessionState.duration) {
        videoStreamLabel(
            format = sessionState.videoFormat,
            videoWidth = sessionState.videoSize?.width ?: 0,
            videoHeight = sessionState.videoSize?.height ?: 0,
            streamBytes = sessionState.streamBytes,
            durationMs = sessionState.duration,
        )
    }
    val qualities = remember(source.availableQualities, source.quality) {
        source.availableQualities.ifEmpty {
            source.quality.takeIf { it.isNotBlank() }?.let {
                listOf(VideoQualityOption(it, mvQualityLabel(it)))
            }.orEmpty()
        }
    }
    val activeQualityKey = source.quality.ifBlank { qualities.lastOrNull()?.key.orEmpty() }
    fun stepQuality(dir: Int) {
        val switcher = onSelectQuality ?: return
        if (qualities.size <= 1 || qualitySwitching.isNotBlank()) return
        val currentIdx = qualities.indexOfFirst { it.key.equals(activeQualityKey, ignoreCase = true) }
            .let { if (it >= 0) it else qualities.lastIndex }
        val nextIdx = (currentIdx + dir).coerceIn(0, qualities.lastIndex)
        if (nextIdx != currentIdx) {
            interaction++
            switcher(qualities[nextIdx].key)
        }
    }
    fun retryPlayback() {
        sessionState.error = ""
        sessionState.buffering = true
        sessionState.ended = false
        interaction++
        val startAt = if (sessionState.firstFrame) sessionState.position.coerceAtLeast(0L) else 0L
        if (!sessionState.firstFrame) clearSavedProgress()
        // Prepare from 0 first when retrying before first frame to avoid range-seek failures.
        installMvMedia(player, mediaSourceFactory, latestStreamUrl, latestAudioUrl)
        player.prepare()
        if (startAt > 0L) player.seekTo(startAt)
        player.play()
    }

    BindMvRemoteSession(
        player = player,
        sessionState = sessionState,
        canSeek = canSeek,
        qualityBadge = qualityBadge.orEmpty(),
        loopOne = loopOne,
        speed = speed,
        fillScreen = fillScreen,
        onPrevMv = onPrevMv,
        onNextMv = onNextMv,
        onRemoteSession = onRemoteSession,
        onToggleOrRetry = { if (sessionState.error.isNotBlank()) retryPlayback() else togglePlayback() },
        onSeekTo = { target -> seekTo(target) },
        onStepBy = { delta -> stepBy(delta) },
        onSaveProgress = ::saveProgress,
        onRestart = ::restartPlayback,
        onToggleLoop = { toggleLoop() },
        onCycleSpeed = { stepSpeed(1, wrap = true) },
        onToggleFill = { toggleFill() },
    )

    BackHandler(onBack = ::leave)
    BindMvExoPlayerLifecycle(
        player = player,
        mediaSourceFactory = mediaSourceFactory,
        lifecycle = lifecycle,
        progressKey = progressKey,
        sourceSizeBytes = source.sizeBytes,
        savedStart = savedStart,
        songPositionMs = songPositionMs,
        songDurationMs = songDurationMs,
        candidateCount = candidateCount,
        activeStreamUrl = activeStreamUrl,
        activeAudioUrl = activeAudioUrl,
        closing = closing,
        sessionState = sessionState,
        onShowHud = ::showHud,
        onSaveProgress = ::saveProgress,
        onClearSavedProgress = ::clearSavedProgress,
    )

    LaunchedEffect(sessionState.firstFrame) {
        if (sessionState.firstFrame) scrim.animateTo(0f, tween(if (motion) 380 else 0, easing = FastOutSlowInEasing))
    }
    LaunchedEffect(menuOpen) {
        if (menuOpen) hud = null else menuNotice = ""
    }
    LaunchedEffect(menuNoticeToken) {
        val current = menuNoticeToken
        if (current <= 0) return@LaunchedEffect
        delay(2_800)
        if (menuNoticeToken == current) menuNotice = ""
    }
    LaunchedEffect(externalNotice) {
        val notice = externalNotice ?: return@LaunchedEffect
        showHud("mv", notice.second)
    }
    LaunchedEffect(hud?.token) {
        val current = hud ?: return@LaunchedEffect
        delay(if (current.label.isBlank()) 1_000 else 1_800)
        if (hud?.token == current.token) hud = null
    }
    LaunchedEffect(seekNotice) { if (seekNotice) { delay(2_000); seekNotice = false } }
    LaunchedEffect(seekKey) {
        val key = seekKey ?: return@LaunchedEffect
        delay(ViewConfiguration.getLongPressTimeout().toLong())
        while (isActive && seekKey == key) {
            repeatingSeek = true
            // Adaptive scrub step so a 3-4 min MV doesn't fly to the end in 3 seconds,
            // giving thumbnails time to track the exact scene while staying responsive on long videos.
            val stepMs = if (sessionState.duration > 8 * 60_000L) 10_000L else 5_000L
            preview = ((preview ?: player.currentPosition) + if (key == Key.DirectionRight) stepMs else -stepMs)
                .coerceIn(0L, sessionState.duration)
            interaction++
            delay(260)
        }
    }
    val timeout = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(
        6_000L, containsIcons = true, containsText = true, containsControls = true,
    ) ?: 6_000L
    LaunchedEffect(interaction, sessionState.advancing, sessionState.buffering, sessionState.ended, sessionState.error, seekKey, dragging, menuOpen) {
        chrome = true
        if (sessionState.advancing && !sessionState.buffering && !sessionState.ended && sessionState.error.isBlank() && seekKey == null && !dragging && !menuOpen) {
            delay(timeout)
            chrome = false
        }
    }
    LaunchedEffect(sessionState.ended) {
        if (sessionState.ended) {
            lastControl = focusTargets.playFocus
            focusedSlot = MvFocusedSlot.Play
        }
    }
    val mvInputMode = LocalInputModeManager.current
    val mvView = LocalView.current
    val inTouchMode = rememberInTouchMode()
    LaunchedEffect(chrome, sessionState.error, closing, menuOpen, windowFocused, inTouchMode) {
        if (closing || menuOpen || !windowFocused) return@LaunchedEffect
        mvInputMode.requestKeyboardModeIfRemote(deviceProfile)
        if (deviceProfile.touchFirst && inTouchMode) return@LaunchedEffect
        withFrameNanos { }
        val resolvedControl = when {
            lastControl == focusTargets.nextMvFocus && onNextMv == null ->
                if (onPrevMv != null) focusTargets.prevMvFocus else focusTargets.playFocus
            lastControl == focusTargets.prevMvFocus && onPrevMv == null ->
                if (onNextMv != null) focusTargets.nextMvFocus else focusTargets.playFocus
            else -> lastControl
        }
        if (resolvedControl != lastControl) lastControl = resolvedControl
        val target = when {
            sessionState.error.isNotBlank() -> focusTargets.retryFocus
            chrome -> resolvedControl
            else -> focusTargets.rootFocus
        }
        if (!target.requestAfterScroll { } && chrome && sessionState.error.isBlank()) focusTargets.railFocus.requestAfterScroll { }
    }

    var confirmKeyDown by remember(railFocused, menuOpen, closing) { mutableIntStateOf(-1) }
    var menuKeyDown by remember(menuOpen, closing) { mutableIntStateOf(-1) }
    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .pointerHoverWakeChrome(
                enabled = sessionState.error.isBlank() && !closing && !menuOpen,
                isChromeHidden = { !chrome },
                onWakeChrome = {
                    chrome = true
                    interaction++
                },
                onRenewChrome = {
                    interaction++
                },
            )
            .focusRequester(focusTargets.rootFocus).focusable()
            .onPreviewKeyEvent { event ->
                if (closing) return@onPreviewKeyEvent true
                if (event.key == Key.Back || event.key == Key.Escape) {
                    if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) leave()
                    return@onPreviewKeyEvent true
                }
                if (event.key == Key.Menu && sessionState.error.isBlank()) {
                    val code = event.nativeKeyEvent.keyCode
                    if (event.type == KeyEventType.KeyDown) {
                        if (event.nativeKeyEvent.repeatCount == 0) menuKeyDown = code
                    } else if (event.type == KeyEventType.KeyUp) {
                        val held = menuKeyDown == code
                        menuKeyDown = -1
                        if (held && !event.nativeKeyEvent.isCanceled) {
                            interaction++
                            lastControl = focusTargets.moreFocus
                            focusedSlot = MvFocusedSlot.More
                            menuOpen = true
                        }
                    }
                    return@onPreviewKeyEvent true
                }
                if (event.key == wakeKey) {
                    if (event.type == KeyEventType.KeyUp) wakeKey = null
                    return@onPreviewKeyEvent true
                }
                val navigation = event.key in PrismConfirmKeys || event.key in setOf(
                    Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight,
                )
                if (!chrome && sessionState.error.isBlank() && navigation) {
                    if (event.type == KeyEventType.KeyDown) {
                        wakeKey = event.key
                        interaction++
                        chrome = true
                    }
                    return@onPreviewKeyEvent true
                }
                if (sessionState.error.isBlank() && railFocused) {
                    if (event.key in setOf(Key.DirectionLeft, Key.DirectionRight)) {
                        if (!canSeek) {
                            if (event.type == KeyEventType.KeyDown) seekNotice = true
                            return@onPreviewKeyEvent true
                        }
                        if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                            seekKey = event.key
                            repeatingSeek = false
                            preview = (player.currentPosition + if (event.key == Key.DirectionRight) 10_000 else -10_000)
                                .coerceIn(0L, sessionState.duration)
                            interaction++
                        } else if (event.type == KeyEventType.KeyUp && seekKey == event.key) {
                            val wasRepeating = repeatingSeek
                            if (!event.nativeKeyEvent.isCanceled) {
                                preview?.let { target ->
                                    val dirRight = event.key == Key.DirectionRight
                                    seekTo(
                                        target,
                                        feedbackIcon = if (dirRight) "forward" else "rewind",
                                        feedbackLabel = if (wasRepeating) mvTime(target) else if (dirRight) "快进 10 秒" else "快退 10 秒",
                                    )
                                }
                            }
                            preview = null
                            seekKey = null
                            repeatingSeek = false
                        }
                        return@onPreviewKeyEvent true
                    }
                    if (event.key in PrismConfirmKeys) {
                        val code = event.nativeKeyEvent.keyCode
                        if (event.type == KeyEventType.KeyDown) {
                            if (event.nativeKeyEvent.repeatCount == 0) confirmKeyDown = code
                        } else if (event.type == KeyEventType.KeyUp) {
                            val held = confirmKeyDown == code
                            confirmKeyDown = -1
                            if (held && !event.nativeKeyEvent.isCanceled) togglePlayback()
                        }
                        return@onPreviewKeyEvent true
                    }
                }
                val media = event.nativeKeyEvent.keyCode
                if (media in setOf(
                        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY,
                        KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP,
                        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND,
                        KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                    )
                ) {
                    if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                        interaction++
                        when (media) {
                            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (sessionState.error.isBlank()) togglePlayback() else retryPlayback()
                            KeyEvent.KEYCODE_MEDIA_PLAY -> if (sessionState.error.isNotBlank()) retryPlayback() else {
                                val showPlayHud = !chrome
                                if (sessionState.ended) player.seekTo(0)
                                player.play()
                                if (showPlayHud) showHud("play", "")
                            }
                            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> {
                                val showPauseHud = !chrome
                                player.pause()
                                if (showPauseHud) showHud("pause", "")
                            }
                            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> stepBy(10_000)
                            KeyEvent.KEYCODE_MEDIA_REWIND -> stepBy(-10_000)
                            KeyEvent.KEYCODE_MEDIA_NEXT -> onNextMv?.let { saveProgress(); it.invoke() }
                            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> onPrevMv?.let { saveProgress(); it.invoke() }
                        }
                    }
                    return@onPreviewKeyEvent true
                }
                false
            }
            .pointerInput(sessionState.advancing, sessionState.buffering, sessionState.ended, sessionState.error, closing, menuOpen) {
                detectTapGestures {
                    if (sessionState.error.isNotBlank() || closing || menuOpen) return@detectTapGestures
                    if (chrome && sessionState.advancing && !sessionState.buffering && !sessionState.ended && seekKey == null && !dragging) {
                        chrome = false
                    } else {
                        interaction++
                        chrome = true
                    }
                }
            },
    ) {
        MvVideoSurface(
            player = player,
            videoSize = sessionState.videoSize,
            fillScreen = fillScreen,
            keepScreenOn = sessionState.playIntent && !sessionState.ended && sessionState.error.isBlank() && !closing,
        )
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = scrim.value)))

        val activeLine = if (showLyrics && sessionState.error.isBlank() && activeLyricIndex in lyrics.indices) lyrics[activeLyricIndex] else null
        MvSubtitleOverlay(
            activeLine = activeLine,
            subLyrics = subLyrics,
            firstFrame = sessionState.firstFrame,
            chrome = chrome,
            hasError = sessionState.error.isNotBlank(),
            bottomHudInsets = bottomHudInsets,
        )

        if (sessionState.buffering && sessionState.error.isBlank()) {
            MvBufferingOverlay(firstFrame = sessionState.firstFrame)
        }

        // Transient center HUD for pause/seek/setting feedback (suppressed while MvMenu is open so it is never half-occluded)
        var renderedHud by remember { mutableStateOf<MvHudFeedback?>(null) }
        if (hud != null) renderedHud = hud
        AnimatedVisibility(
            visible = hud != null && !menuOpen && !sessionState.buffering && sessionState.error.isBlank(),
            enter = fadeIn(tween(if (motion) 140 else 0)) + scaleIn(tween(if (motion) 160 else 0), initialScale = .92f),
            exit = fadeOut(tween(if (motion) 220 else 0)) + scaleOut(tween(if (motion) 200 else 0), targetScale = .96f),
            modifier = Modifier.align(Alignment.Center),
        ) {
            renderedHud?.let { feedback ->
                PlaybackCenterHud(
                    icon = feedback.icon,
                    label = feedback.label,
                )
            }
        }

        if (sessionState.error.isNotBlank()) {
            MvErrorCard(
                title = title,
                error = sessionState.error,
                isTv = isTv,
                allHudInsets = allHudInsets,
                retryFocus = focusTargets.retryFocus,
                onRetry = ::retryPlayback,
                onLeave = ::leave,
            )
        }

        MvTopHeaderBar(
            visible = chrome && sessionState.error.isBlank(),
            loopOne = loopOne,
            speed = speed,
            fillScreen = fillScreen,
            ended = sessionState.ended,
            buffering = sessionState.buffering,
            playIntent = sessionState.playIntent,
            advancing = sessionState.advancing,
            qualityBadge = qualityBadge,
            topHudInsets = topHudInsets,
        )

        MvScrubPreviewPill(
            progressKey = progressKey,
            visible = chrome && sessionState.error.isBlank() && preview != null && sessionState.duration > 0L,
            preview = preview,
            position = sessionState.position,
            duration = sessionState.duration,
            dragging = dragging,
            bottomHudInsets = bottomHudInsets,
        )

        MvBottomControlDeck(
            visible = chrome && sessionState.error.isBlank(),
            title = title,
            artist = artist,
            time = time,
            duration = sessionState.duration,
            buffered = sessionState.buffered,
            displayPosition = displayPosition,
            chrome = chrome,
            closing = closing,
            menuOpen = menuOpen,
            canSeek = canSeek,
            railFocused = railFocused,
            seekNotice = seekNotice,
            repeatingSeek = repeatingSeek,
            dragging = dragging,
            ended = sessionState.ended,
            playIntent = sessionState.playIntent,
            advancing = sessionState.advancing,
            focusedSlot = focusedSlot,
            focusTargets = focusTargets,
            bottomHudInsets = bottomHudInsets,
            hasPrevMv = onPrevMv != null,
            hasNextMv = onNextMv != null,
            onSlotFocusChanged = { slot, isFocused, requester ->
                if (slot == MvFocusedSlot.Rail) {
                    railFocused = isFocused
                }
                if (isFocused) {
                    focusedSlot = slot
                    if (chrome && !closing && !menuOpen && windowFocused) {
                        lastControl = requester
                    }
                } else if (focusedSlot == slot && chrome && !closing && !menuOpen && windowFocused) {
                    focusedSlot = null
                }
            },
            onSeekTo = { target -> seekTo(target) },
            onScrubPreview = { preview = it },
            onScrubDragging = { dragging = it },
            onInteraction = { interaction++ },
            onTogglePlayback = { togglePlayback() },
            onStepBy = ::stepBy,
            onPrevMv = { interaction++; saveProgress(); onPrevMv?.invoke() },
            onNextMv = { interaction++; saveProgress(); onNextMv?.invoke() },
            onRestart = ::restartPlayback,
            onOpenMenu = {
                interaction++
                lastControl = focusTargets.moreFocus
                focusedSlot = MvFocusedSlot.More
                menuOpen = true
            },
            onLeave = ::leave,
        )

        if (menuOpen) {
            MvMenu(
                title = title.ifBlank { "MV" },
                artist = artist,
                quality = qualityBadge,
                streamSpec = streamSpecLabel,
                notice = menuNotice,
                qualities = qualities,
                activeQuality = activeQualityKey,
                qualitySwitching = qualitySwitching,
                speedIndex = speedIndex,
                volumeDb = volumeDb,
                fillScreen = fillScreen,
                loopOne = loopOne,
                hasLyrics = lyrics.firstOrNull()?.isTimed == true,
                showLyrics = showLyrics,
                onStepQuality = ::stepQuality,
                onStepSpeed = { dir -> stepSpeed(dir, wrap = false) },
                onStepVolume = ::stepVolume,
                onToggleFill = { toggleFill(it) },
                onToggleLoop = { toggleLoop(it) },
                onToggleLyrics = { toggleLyrics(it) },
                onClose = { menuOpen = false; interaction++ },
            )
        }
    }
}
