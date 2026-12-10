package tv.prism.ui.playback

import android.content.Context
import tv.prism.ui.requestKeyboardModeIfRemote
import android.media.audiofx.LoudnessEnhancer
import android.os.SystemClock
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import tv.prism.lyrics.LyricLine
import tv.prism.lyrics.lineIndexAt
import tv.prism.playback.MvRemoteSession
import tv.prism.playback.MvRemoteState
import tv.prism.playback.VideoQualityOption
import tv.prism.playback.VideoSource
import tv.prism.playback.drmErrorMessageOrNull
import tv.prism.playback.mvQualityLabel
import tv.prism.playback.videoStreamLabel
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismConfirmKeys
import tv.prism.ui.widgets.prismColors
import tv.prism.ui.widgets.requestAfterScroll
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.pow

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

internal fun mvCandidateVideoUrls(source: VideoSource): List<String> =
    listOf(source.url) + source.backupUrls.filter { it.isNotBlank() && it != source.url }

internal fun mvCandidateAudioUrls(source: VideoSource): List<String> =
    listOfNotNull(source.audioUrl.takeIf { it.isNotBlank() }) +
        source.backupAudioUrls.filter { it.isNotBlank() && it != source.audioUrl }

internal fun mvCandidateAttemptCount(videoUrls: List<String>, audioUrls: List<String>): Int =
    maxOf(videoUrls.size, audioUrls.size)

internal fun resolveMvCandidatePair(
    videoUrls: List<String>,
    audioUrls: List<String>,
    attemptIndex: Int,
    fallbackVideoUrl: String,
): Pair<String, String> {
    val video = if (videoUrls.isEmpty()) fallbackVideoUrl else {
        videoUrls[attemptIndex.coerceIn(0, videoUrls.lastIndex)]
    }
    val audio = if (audioUrls.isEmpty()) "" else {
        audioUrls[attemptIndex.coerceIn(0, audioUrls.lastIndex)]
    }
    return video to audio
}

@Composable
@OptIn(UnstableApi::class)
private fun rememberMvMediaSourceFactory(
    context: Context,
    scope: CoroutineScope,
    currentHeaders: MutableState<Map<String, String>>,
    streamGeneration: AtomicInteger,
    trackSizes: ConcurrentHashMap<String, Long>,
    onStreamBytesChanged: (Long) -> Unit,
): DefaultMediaSourceFactory {
    val latestOnBytes by rememberUpdatedState(onStreamBytesChanged)
    return remember {
        val sizeListener = object : TransferListener {
            override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
            override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
                val httpSource = source as? HttpDataSource ?: return
                val path = dataSpec.uri.encodedPath.orEmpty()
                if (path.endsWith(".m3u8", ignoreCase = true) ||
                    path.endsWith(".ts", ignoreCase = true)
                ) return
                val gen = streamGeneration.get()
                val headers = httpSource.responseHeaders
                val rangeTotal = headers.entries.firstOrNull { it.key.equals("Content-Range", ignoreCase = true) }
                    ?.value?.firstOrNull()?.substringAfterLast('/')?.trim()?.toLongOrNull()
                val contentLength = headers.entries.firstOrNull { it.key.equals("Content-Length", ignoreCase = true) }
                    ?.value?.firstOrNull()?.trim()?.toLongOrNull()
                val lengthTotal = when {
                    contentLength == null || contentLength <= 0L -> null
                    httpSource.responseCode == 200 -> contentLength
                    httpSource.responseCode == 206 && dataSpec.length == C.LENGTH_UNSET.toLong() ->
                        dataSpec.position.coerceAtLeast(0L) + contentLength
                    dataSpec.position == 0L && dataSpec.length == C.LENGTH_UNSET.toLong() -> contentLength
                    else -> null
                }
                val detected = (rangeTotal ?: lengthTotal ?: 0L).takeIf { it > 0L } ?: return
                scope.launch {
                    if (streamGeneration.get() == gen) {
                        trackSizes[path.ifBlank { dataSpec.uri.toString() }] = detected
                        val sum = trackSizes.values.sum()
                        if (sum > 0L) latestOnBytes(sum)
                    }
                }
            }
            override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) = Unit
            override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
        }
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setTransferListener(sizeListener)
        val headerAwareHttp = DataSource.Factory {
            http.setDefaultRequestProperties(currentHeaders.value)
            http.createDataSource()
        }
        DefaultMediaSourceFactory(context).setDataSourceFactory(DefaultDataSource.Factory(context, headerAwareHttp))
    }
}

@Composable
@OptIn(UnstableApi::class)
private fun rememberMvExoPlayer(
    context: Context,
    mediaSourceFactory: DefaultMediaSourceFactory,
): ExoPlayer = remember {
    // Match PlaybackService's USAGE_MEDIA + CONTENT_TYPE_MUSIC so Android TV DSP doesn't jump loudness curves on MV entry/exit.
    val attrs = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()
    ExoPlayer.Builder(context)
        .setMediaSourceFactory(mediaSourceFactory)
        .setAudioAttributes(attrs, true)
        .setHandleAudioBecomingNoisy(true)
        .build().apply {
            // Use adaptive bitrate capped to the physical display viewport so weak networks & 1080p TVs/Cars don't stall on forced 4K.
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setForceHighestSupportedBitrate(false)
                .setViewportSizeToPhysicalDisplaySize(context, true)
                .build()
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
    var urlIndex by remember { mutableIntStateOf(0) }
    var lastCandidateKey by remember { mutableStateOf(candidateUrls to candidateAudioUrls) }
    val candidateKey = candidateUrls to candidateAudioUrls
    if (lastCandidateKey != candidateKey) {
        lastCandidateKey = candidateKey
        urlIndex = 0
    }
    val (activeStreamUrl, activeAudioUrl) = resolveMvCandidatePair(candidateUrls, candidateAudioUrls, urlIndex, source.url)
    val latestCandidateCount by rememberUpdatedState(candidateCount)
    val latestStreamUrl by rememberUpdatedState(activeStreamUrl)
    val latestAudioUrl by rememberUpdatedState(activeAudioUrl)
    // Keep single MutableState instances across quality switches so the retained ExoPlayer
    // listener and TransferListener always write into the live state read by MvMenu.
    var streamBytes by remember { mutableLongStateOf(source.sizeBytes) }
    var videoFormat by remember { mutableStateOf<Format?>(null) }
    val streamGeneration = remember { AtomicInteger(0) }
    val trackSizes = remember { ConcurrentHashMap<String, Long>() }
    val mediaSourceFactory = rememberMvMediaSourceFactory(
        context = context,
        scope = scope,
        currentHeaders = currentHeaders,
        streamGeneration = streamGeneration,
        trackSizes = trackSizes,
        onStreamBytesChanged = { sum -> if (sum != streamBytes) streamBytes = sum },
    )
    val player = rememberMvExoPlayer(context, mediaSourceFactory)
    fun installMvMedia(videoUrl: String, audioUrl: String, startPositionMs: Long = 0L) {
        if (audioUrl.isNotBlank()) {
            val videoSource = mediaSourceFactory.createMediaSource(MediaItem.fromUri(videoUrl))
            val audioSource = mediaSourceFactory.createMediaSource(MediaItem.fromUri(audioUrl))
            player.setMediaSource(MergingMediaSource(true, true, videoSource, audioSource), startPositionMs)
        } else {
            player.setMediaItem(MediaItem.fromUri(videoUrl), startPositionMs)
        }
    }

    var lastControl by lastControlState
    var railFocused by remember { mutableStateOf(false) }
    var focusedHint by remember { mutableStateOf("") }
    var playIntent by remember { mutableStateOf(true) }
    var advancing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var videoSize by remember {
        mutableStateOf(player.videoSize.takeIf { it.width > 0 && it.height > 0 })
    }
    var position by remember { mutableLongStateOf(0L) }
    var buffered by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var buffering by remember { mutableStateOf(true) }
    var ended by remember { mutableStateOf(false) }
    var seekable by remember { mutableStateOf(false) }
    var firstFrame by remember { mutableStateOf(false) }
    var chrome by remember { mutableStateOf(true) }
    var menuOpen by remember { mutableStateOf(false) }
    var interaction by remember { mutableIntStateOf(0) }
    var closing by remember { mutableStateOf(false) }
    var loopOne by remember { mutableStateOf(false) }
    var speedIndex by remember { mutableIntStateOf(1) }
    var volumeDb by remember {
        mutableIntStateOf(prefs.getInt("pref_mv_volume_db", 0).let { if (it in mvVolumeDbOptions) it else 0 })
    }
    var audioSessionId by remember { mutableIntStateOf(player.audioSessionId) }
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
        progressKey, { position }, advancing, { player.currentPosition.coerceAtLeast(0L) },
        frameIntervalMs = if (chrome || showLyrics) 64L else 500L,
    )
    val displayPosition = { preview ?: clock.longValue }
    val time by remember { derivedStateOf { mvTime(displayPosition()) } }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val canSeek = seekable && duration > 0 && error.isBlank() && !closing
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
        if (firstFrame && !ended && at > 2_000 && (total <= 0 || at < total - 4_000)) {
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
            ended -> {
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
        val target = at.coerceIn(0L, duration)
        player.seekTo(target)
        position = target
        interaction++
        if (feedbackIcon != null && feedbackLabel != null) showHud(feedbackIcon, feedbackLabel)
    }
    fun stepBy(deltaMs: Long) {
        if (!latestCanSeek) {
            seekNotice = true
            return
        }
        val target = (player.currentPosition.coerceAtLeast(0L) + deltaMs).coerceIn(0L, duration)
        seekTo(
            target,
            feedbackIcon = if (deltaMs >= 0) "forward" else "rewind",
            feedbackLabel = if (deltaMs >= 0) "快进 ${deltaMs / 1000} 秒" else "快退 ${-deltaMs / 1000} 秒",
        )
    }
    fun restartPlayback() {
        interaction++
        ended = false
        clearSavedProgress()
        player.seekTo(0L)
        position = 0L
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
    DisposableEffect(player, audioSessionId, volumeDb) {
        val linear = if (volumeDb <= 0) 10.0.pow(volumeDb / 20.0).toFloat().coerceIn(0.25f, 1f) else 1f
        player.volume = linear
        val enhancer = if (volumeDb > 0 && audioSessionId != C.AUDIO_SESSION_ID_UNSET && audioSessionId > 0) {
            runCatching {
                LoudnessEnhancer(audioSessionId).apply {
                    setTargetGain(volumeDb * 100)
                    enabled = true
                }
            }.getOrNull()
        } else null
        onDispose {
            runCatching { enhancer?.release() }
        }
    }
    fun toggleLyrics(target: Boolean = !showLyrics) {
        interaction++
        showLyrics = target
        showHud("lyric", if (showLyrics) "已开启参考歌词" else "已关闭参考歌词")
    }
    val qualityBadge = when {
        videoSize != null && videoSize!!.height > 0 -> mvQualityLabel("", videoSize!!.height)
        source.quality.isNotBlank() -> mvQualityLabel(source.quality)
        else -> null
    }?.takeIf { it.isNotBlank() }
    val streamSpecLabel = remember(videoFormat, videoSize, streamBytes, duration) {
        videoStreamLabel(
            format = videoFormat,
            videoWidth = videoSize?.width ?: 0,
            videoHeight = videoSize?.height ?: 0,
            streamBytes = streamBytes,
            durationMs = duration,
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
    fun previewAt(x: Float, width: Int) {
        if (width > 0 && canSeek) preview = (duration * (x / width).coerceIn(0f, 1f)).toLong()
    }
    fun retryPlayback() {
        error = ""
        buffering = true
        ended = false
        interaction++
        val startAt = if (firstFrame) position.coerceAtLeast(0L) else 0L
        if (!firstFrame) clearSavedProgress()
        // Prepare from 0 first when retrying before first frame to avoid range-seek failures.
        installMvMedia(latestStreamUrl, latestAudioUrl)
        player.prepare()
        if (startAt > 0L) player.seekTo(startAt)
        player.play()
    }

    val remoteRegister by rememberUpdatedState(onRemoteSession)
    val latestQualityBadge by rememberUpdatedState(qualityBadge.orEmpty())
    val latestSpeed by rememberUpdatedState(speed)
    val latestOnPrevMv by rememberUpdatedState(onPrevMv)
    val latestOnNextMv by rememberUpdatedState(onNextMv)
    val latestToggleFill by rememberUpdatedState { toggleFill() }
    DisposableEffect(player) {
        val session = MvRemoteSession(
            read = {
                MvRemoteState(
                    playing = playIntent && !ended && error.isBlank(),
                    advancing = advancing && !ended && error.isBlank(),
                    position = player.currentPosition.coerceAtLeast(0L),
                    duration = duration,
                    seekable = latestCanSeek && error.isBlank(),
                    buffering = buffering && error.isBlank(),
                    ended = ended,
                    quality = latestQualityBadge,
                    loopOne = loopOne,
                    speed = latestSpeed,
                    fillScreen = latestFillScreen,
                    canPrev = latestOnPrevMv != null,
                    canNext = latestOnNextMv != null,
                    error = error,
                )
            },
            togglePlay = { if (error.isNotBlank()) retryPlayback() else togglePlayback() },
            seekTo = { target -> seekTo(target) },
            stepBy = { delta -> stepBy(delta) },
            prevOrRewind = {
                val prev = latestOnPrevMv
                if (prev != null) { saveProgress(); prev() } else stepBy(-10_000)
            },
            nextOrForward = {
                val next = latestOnNextMv
                if (next != null) { saveProgress(); next() } else stepBy(10_000)
            },
            restart = ::restartPlayback,
            toggleLoop = { toggleLoop() },
            cycleSpeed = { stepSpeed(1, wrap = true) },
            toggleFill = { latestToggleFill() },
        )
        remoteRegister(session)
        onDispose { remoteRegister(null) }
    }

    var loadedUrl by remember(progressKey) { mutableStateOf("") }
    BackHandler(onBack = ::leave)
    DisposableEffect(player, lifecycle) {
        var resumeHandled = false
        var fallbackFromResumeUsed = false
        val listener = object : Player.Listener {
            override fun onAudioSessionIdChanged(newSessionId: Int) { audioSessionId = newSessionId }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { playIntent = playWhenReady }
            override fun onIsPlayingChanged(isPlaying: Boolean) { advancing = isPlaying }
            override fun onRenderedFirstFrame() { firstFrame = true }
            override fun onVideoSizeChanged(size: VideoSize) { videoSize = size }
            override fun onTracksChanged(tracks: Tracks) {
                val group = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
                videoFormat = group?.let { g ->
                    (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let(g::getTrackFormat)
                }
            }
            override fun onPlayerError(playbackError: PlaybackException) {
                // If seeking to a saved resume position failed before the first frame rendered,
                // clear the stale position and seamlessly recover from the beginning.
                if (resumeHandled && savedStart > 0L && !firstFrame && !fallbackFromResumeUsed) {
                    fallbackFromResumeUsed = true
                    clearSavedProgress()
                    position = 0L
                    buffering = true
                    installMvMedia(latestStreamUrl, latestAudioUrl)
                    player.prepare()
                    player.play()
                    return
                }
                if (urlIndex + 1 < latestCandidateCount) {
                    urlIndex++
                    return
                }
                val reason = drmErrorMessageOrNull(playbackError)?.replace("此音频", "此 MV ")
                    ?: playbackError.message
                    ?: "音源暂不可用"
                error = "MV 播放失败：$reason"
                buffering = false
            }
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                seekable = player.isCurrentMediaItemSeekable && player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                duration = player.duration.coerceAtLeast(0L)
                // Always prepare from 0 first so range-restricted streams and TV decoders initialize
                // cleanly, then apply saved MV progress or smart-sync with the song if durations match.
                if (state == Player.STATE_READY && !resumeHandled) {
                    resumeHandled = true
                    if (savedStart > 2_000L) {
                        if (seekable && duration > 0L && savedStart < duration - 4_000L) {
                            player.seekTo(savedStart)
                            position = savedStart
                            showHud("play", "已续播至 ${mvTime(savedStart)}")
                        } else {
                            clearSavedProgress()
                        }
                    } else if (
                        seekable &&
                        songPositionMs > 2_000L &&
                        songDurationMs > 0L &&
                        duration > 0L &&
                        abs(duration - songDurationMs) <= 3_000L &&
                        songPositionMs < duration - 4_000L
                    ) {
                        player.seekTo(songPositionMs)
                        position = songPositionMs
                        showHud("play", "已同步歌曲进度 ${mvTime(songPositionMs)}")
                    }
                }
                ended = state == Player.STATE_ENDED
                if (ended) clearSavedProgress()
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) { saveProgress(); player.pause() }
        }
        player.addListener(listener)
        lifecycle.addObserver(observer)
        onDispose {
            if (!closing) saveProgress()
            lifecycle.removeObserver(observer)
            player.removeListener(listener)
            player.release()
        }
    }
    LaunchedEffect(player, activeStreamUrl, activeAudioUrl) {
        val compositeUrl = if (activeAudioUrl.isNotBlank()) "$activeStreamUrl|$activeAudioUrl" else activeStreamUrl
        if (loadedUrl == compositeUrl) return@LaunchedEffect
        val isSwitch = loadedUrl.isNotBlank()
        val resumePos = if (isSwitch) player.currentPosition.coerceAtLeast(0L) else 0L
        val keepPlaying = if (isSwitch) playIntent else true
        streamGeneration.incrementAndGet()
        trackSizes.clear()
        streamBytes = source.sizeBytes
        videoFormat = null
        if (isSwitch) videoSize = null
        loadedUrl = compositeUrl
        error = ""
        ended = false
        buffering = true
        if (isSwitch) player.stop()
        installMvMedia(activeStreamUrl, activeAudioUrl, resumePos)
        player.prepare()
        player.playWhenReady = keepPlaying
    }
    LaunchedEffect(firstFrame) {
        if (firstFrame) scrim.animateTo(0f, tween(if (motion) 380 else 0, easing = FastOutSlowInEasing))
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
    LaunchedEffect(player) {
        var stalledAt = SystemClock.elapsedRealtime()
        while (isActive) {
            position = player.currentPosition.coerceAtLeast(0L)
            buffered = player.bufferedPosition.coerceAtLeast(0L)
            duration = player.duration.coerceAtLeast(0L)
            seekable = player.isCurrentMediaItemSeekable && player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
            if ((!buffering && firstFrame) || !playIntent || error.isNotBlank() || closing) stalledAt = SystemClock.elapsedRealtime()
            else if (SystemClock.elapsedRealtime() - stalledAt > 18_000) {
                error = "MV 画面暂时无法加载，请检查连接后重试。"
                buffering = false
                player.pause()
            }
            delay(200)
        }
    }
    LaunchedEffect(seekNotice) { if (seekNotice) { delay(2_000); seekNotice = false } }
    LaunchedEffect(seekKey) {
        val key = seekKey ?: return@LaunchedEffect
        delay(ViewConfiguration.getLongPressTimeout().toLong())
        while (isActive && seekKey == key) {
            repeatingSeek = true
            // Adaptive scrub step so a 3-4 min MV doesn't fly to the end in 3 seconds,
            // giving thumbnails time to track the exact scene while staying responsive on long videos.
            val stepMs = if (duration > 8 * 60_000L) 10_000L else 5_000L
            preview = ((preview ?: player.currentPosition) + if (key == Key.DirectionRight) stepMs else -stepMs).coerceIn(0L, duration)
            interaction++
            delay(260)
        }
    }
    val timeout = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(
        6_000L, containsIcons = true, containsText = true, containsControls = true,
    ) ?: 6_000L
    LaunchedEffect(interaction, advancing, buffering, ended, error, seekKey, dragging, menuOpen) {
        chrome = true
        if (advancing && !buffering && !ended && error.isBlank() && seekKey == null && !dragging && !menuOpen) {
            delay(timeout)
            chrome = false
        }
    }
    LaunchedEffect(ended) {
        if (ended) lastControl = focusTargets.playFocus
    }
    val mvDeviceProfile = tv.prism.ui.LocalDeviceProfile.current
    val mvInputMode = androidx.compose.ui.platform.LocalInputModeManager.current
    val mvInTouchMode = mvDeviceProfile.touchFirst && mvInputMode.inputMode == androidx.compose.ui.input.InputMode.Touch
    LaunchedEffect(chrome, error, closing, menuOpen, windowFocused, mvInTouchMode) {
        if (closing || menuOpen || !windowFocused) return@LaunchedEffect
        mvInputMode.requestKeyboardModeIfRemote(mvDeviceProfile)
        if (mvDeviceProfile.touchFirst && mvInputMode.inputMode == androidx.compose.ui.input.InputMode.Touch) return@LaunchedEffect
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
            error.isNotBlank() -> focusTargets.retryFocus
            chrome -> resolvedControl
            else -> focusTargets.rootFocus
        }
        if (!target.requestAfterScroll { } && chrome && error.isBlank()) focusTargets.railFocus.requestAfterScroll { }
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .pointerHoverWakeChrome(
                enabled = error.isBlank() && !closing && !menuOpen,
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
                if (event.key == Key.Menu && error.isBlank()) {
                    if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) {
                        interaction++
                        lastControl = focusTargets.moreFocus
                        menuOpen = true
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
                if (!chrome && error.isBlank() && navigation) {
                    if (event.type == KeyEventType.KeyDown) {
                        wakeKey = event.key
                        interaction++
                        chrome = true
                    }
                    return@onPreviewKeyEvent true
                }
                if (error.isBlank() && railFocused) {
                    if (event.key in setOf(Key.DirectionLeft, Key.DirectionRight)) {
                        if (!canSeek) {
                            if (event.type == KeyEventType.KeyDown) seekNotice = true
                            return@onPreviewKeyEvent true
                        }
                        if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                            seekKey = event.key
                            repeatingSeek = false
                            preview = (player.currentPosition + if (event.key == Key.DirectionRight) 10_000 else -10_000).coerceIn(0L, duration)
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
                        if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) togglePlayback()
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
                            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (error.isBlank()) togglePlayback() else retryPlayback()
                            KeyEvent.KEYCODE_MEDIA_PLAY -> if (error.isNotBlank()) retryPlayback() else { val showPlayHud = !chrome; if (ended) player.seekTo(0); player.play(); if (showPlayHud) showHud("play", "") }
                            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> { val showPauseHud = !chrome; player.pause(); if (showPauseHud) showHud("pause", "") }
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
            .pointerInput(advancing, buffering, ended, error, closing, menuOpen) {
                detectTapGestures {
                    if (error.isNotBlank() || closing || menuOpen) return@detectTapGestures
                    if (chrome && advancing && !buffering && !ended && seekKey == null && !dragging) {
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
            videoSize = videoSize,
            fillScreen = fillScreen,
            keepScreenOn = playIntent && !ended && error.isBlank() && !closing,
        )
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = scrim.value)))

        val activeLine = if (showLyrics && error.isBlank() && activeLyricIndex in lyrics.indices) lyrics[activeLyricIndex] else null
        MvSubtitleOverlay(
            activeLine = activeLine,
            subLyrics = subLyrics,
            firstFrame = firstFrame,
            chrome = chrome,
            hasError = error.isNotBlank(),
            bottomHudInsets = bottomHudInsets,
        )

        if (buffering && error.isBlank()) {
            MvBufferingOverlay(firstFrame = firstFrame)
        }

        // Transient center HUD for pause/seek/setting feedback (suppressed while MvMenu is open so it is never half-occluded)
        var renderedHud by remember { mutableStateOf<MvHudFeedback?>(null) }
        if (hud != null) renderedHud = hud
        AnimatedVisibility(
            visible = hud != null && !menuOpen && !buffering && error.isBlank(),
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

        if (error.isNotBlank()) {
            MvErrorCard(
                title = title,
                error = error,
                isTv = isTv,
                allHudInsets = allHudInsets,
                retryFocus = focusTargets.retryFocus,
                onRetry = ::retryPlayback,
                onLeave = ::leave,
            )
        }

        MvTopHeaderBar(
            visible = chrome && error.isBlank(),
            loopOne = loopOne,
            speed = speed,
            fillScreen = fillScreen,
            ended = ended,
            buffering = buffering,
            playIntent = playIntent,
            advancing = advancing,
            qualityBadge = qualityBadge,
            topHudInsets = topHudInsets,
        )

        MvScrubPreviewPill(
            progressKey = progressKey,
            visible = chrome && error.isBlank() && preview != null && duration > 0L,
            preview = preview,
            position = position,
            duration = duration,
            dragging = dragging,
            bottomHudInsets = bottomHudInsets,
        )

        MvBottomControlDeck(
            visible = chrome && error.isBlank(),
            title = title,
            artist = artist,
            time = time,
            duration = duration,
            buffered = buffered,
            displayPosition = displayPosition,
            chrome = chrome,
            closing = closing,
            menuOpen = menuOpen,
            canSeek = canSeek,
            railFocused = railFocused,
            seekNotice = seekNotice,
            repeatingSeek = repeatingSeek,
            dragging = dragging,
            ended = ended,
            playIntent = playIntent,
            advancing = advancing,
            focusedHint = focusedHint,
            focusTargets = focusTargets,
            bottomHudInsets = bottomHudInsets,
            hasPrevMv = onPrevMv != null,
            hasNextMv = onNextMv != null,
            onRailFocusChanged = { focused ->
                railFocused = focused
                if (focused) {
                    lastControl = focusTargets.railFocus
                    focusedHint = ""
                }
            },
            onControlFocused = { target, hint ->
                lastControl = target
                focusedHint = hint
            },
            onSeekTo = { target -> seekTo(target) },
            onDragStart = { x, width -> dragging = true; previewAt(x, width) },
            onDragMove = { x, width -> previewAt(x, width) },
            onDragEnd = { if (dragging) preview?.let { seekTo(it) }; dragging = false; preview = null },
            onDragCancel = { dragging = false; preview = null },
            onTogglePlayback = { togglePlayback() },
            onStepBy = ::stepBy,
            onPrevMv = { interaction++; saveProgress(); onPrevMv?.invoke() },
            onNextMv = { interaction++; saveProgress(); onNextMv?.invoke() },
            onRestart = ::restartPlayback,
            onOpenMenu = {
                interaction++
                lastControl = focusTargets.moreFocus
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
                hasLyrics = lyrics.isNotEmpty(),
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

internal fun mvTime(ms: Long): String {
    val seconds = ms.coerceAtLeast(0L) / 1000
    val remainder = "${(seconds / 60 % 60).toString().padStart(2, '0')}:${(seconds % 60).toString().padStart(2, '0')}"
    return if (seconds >= 3600) "${seconds / 3600}:$remainder" else "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}
