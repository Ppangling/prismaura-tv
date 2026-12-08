package tv.prism.ui.playback

import android.content.Context
import android.media.audiofx.LoudnessEnhancer
import android.os.SystemClock
import android.view.SurfaceView
import kotlin.math.abs
import kotlin.math.pow
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.media3.common.*
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import tv.prism.lyrics.LyricLine
import tv.prism.lyrics.lineIndexAt
import tv.prism.playback.MvRemoteSession
import tv.prism.playback.MvRemoteState
import tv.prism.playback.VideoQualityOption
import tv.prism.playback.VideoSource
import tv.prism.playback.mvQualityLabel
import tv.prism.playback.videoStreamLabel
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.widgets.*

private data class MvHudFeedback(val icon: String, val label: String, val token: Int)

private val mvSpeedOptions = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
private val mvVolumeDbOptions = listOf(-6, -4, -2, 0, 2, 4, 6)

private fun mvVolumeLabel(db: Int): String = when {
    db == 0 -> "标准 (0 dB)"
    db > 0 -> "+$db dB"
    else -> "$db dB"
}

private fun mvSpeedLabel(speed: Float): String = when (speed) {
    0.75f -> "0.75x"
    1.0f -> "1.0x"
    1.25f -> "1.25x"
    1.5f -> "1.5x"
    2.0f -> "2.0x"
    else -> "${speed}x"
}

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
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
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
    val c = LocalPrismColors.current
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
    val streamGeneration = remember { java.util.concurrent.atomic.AtomicInteger(0) }
    val trackSizes = remember { java.util.concurrent.ConcurrentHashMap<String, Long>() }
    val mediaSourceFactory = remember {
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
                        if (sum > 0L && sum != streamBytes) {
                            streamBytes = sum
                        }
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
    val player = remember {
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
    fun installMvMedia(videoUrl: String, audioUrl: String, startPositionMs: Long = 0L) {
        if (audioUrl.isNotBlank()) {
            val videoSource = mediaSourceFactory.createMediaSource(MediaItem.fromUri(videoUrl))
            val audioSource = mediaSourceFactory.createMediaSource(MediaItem.fromUri(audioUrl))
            player.setMediaSource(MergingMediaSource(true, true, videoSource, audioSource), startPositionMs)
        } else {
            player.setMediaItem(MediaItem.fromUri(videoUrl), startPositionMs)
        }
    }
    val rootFocus = remember { FocusRequester() }
    val railFocus = remember { FocusRequester() }
    val backFocus = remember { FocusRequester() }
    val prevMvFocus = remember { FocusRequester() }
    val rewindFocus = remember { FocusRequester() }
    val playFocus = remember { FocusRequester() }
    val forwardFocus = remember { FocusRequester() }
    val nextMvFocus = remember { FocusRequester() }
    val restartFocus = remember { FocusRequester() }
    val moreFocus = remember { FocusRequester() }
    val retryFocus = remember { FocusRequester() }
    var lastControl by remember { mutableStateOf(railFocus) }
    var railFocused by remember { mutableStateOf(false) }
    var focusedHint by remember { mutableStateOf("") }
    var playIntent by remember { mutableStateOf(true) }
    var advancing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var videoSize by remember { mutableStateOf<VideoSize?>(null) }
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
    var fillScreen by remember { mutableStateOf(prefs.getBoolean("pref_fill_screen", false)) }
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
    val displayPosition = { preview ?: clock.value }
    val time by remember { derivedStateOf { mvTime(displayPosition()) } }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val canSeek = seekable && duration > 0 && error.isBlank() && !closing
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
            if (lyrics.isEmpty()) -1 else lyrics.lineIndexAt(clock.value - lyricOffsetMs)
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
        if (!canSeek) {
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
        if (!canSeek) {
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
    fun toggleFill(target: Boolean = !fillScreen) {
        interaction++
        fillScreen = target
        prefs.edit().putBoolean("pref_fill_screen", fillScreen).apply()
        showHud("aspect", if (fillScreen) "画面铺满" else "适应画面")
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
        installMvMedia(activeStreamUrl, activeAudioUrl)
        player.prepare()
        if (startAt > 0L) player.seekTo(startAt)
        player.play()
    }
    val remoteRegister by rememberUpdatedState(onRemoteSession)
    val latestCanSeek by rememberUpdatedState(canSeek)
    val latestQualityBadge by rememberUpdatedState(qualityBadge.orEmpty())
    val latestSpeed by rememberUpdatedState(speed)
    DisposableEffect(player, onPrevMv, onNextMv) {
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
                    fillScreen = fillScreen,
                    canPrev = onPrevMv != null,
                    canNext = onNextMv != null,
                    error = error,
                )
            },
            togglePlay = { if (error.isNotBlank()) retryPlayback() else togglePlayback() },
            seekTo = { target -> seekTo(target) },
            stepBy = { delta -> stepBy(delta) },
            prevOrRewind = { if (onPrevMv != null) { saveProgress(); onPrevMv.invoke() } else stepBy(-10_000) },
            nextOrForward = { if (onNextMv != null) { saveProgress(); onNextMv.invoke() } else stepBy(10_000) },
            restart = ::restartPlayback,
            toggleLoop = { toggleLoop() },
            cycleSpeed = { stepSpeed(1, wrap = true) },
            toggleFill = { toggleFill() },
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
                val reason = tv.prism.playback.drmErrorMessageOrNull(playbackError)?.replace("此音频", "此 MV ")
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
        delay(android.view.ViewConfiguration.getLongPressTimeout().toLong())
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
        if (ended) lastControl = playFocus
    }
    LaunchedEffect(chrome, error, closing, menuOpen) {
        if (closing || menuOpen) return@LaunchedEffect
        withFrameNanos { }
        val target = when {
            error.isNotBlank() -> retryFocus
            chrome -> lastControl
            else -> rootFocus
        }
        if (!target.requestAfterScroll { } && chrome && error.isBlank()) railFocus.requestAfterScroll { }
    }
    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .pointerInput(error, closing, menuOpen) {
                if (error.isNotBlank() || closing || menuOpen) return@pointerInput
                val thresholdPx = 8.dp.toPx()
                var lastHoverAnchor: Offset? = null
                var lastHoverRenewMs = 0L
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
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
                        val now = SystemClock.elapsedRealtime()
                        if (!chrome) {
                            chrome = true
                            interaction++
                            lastHoverRenewMs = now
                        } else if (now - lastHoverRenewMs >= 500L) {
                            interaction++
                            lastHoverRenewMs = now
                        }
                    }
                }
            }
            .focusRequester(rootFocus).focusable()
            .onPreviewKeyEvent { event ->
                if (closing) return@onPreviewKeyEvent true
                if (event.key == Key.Back || event.key == Key.Escape) {
                    if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) leave()
                    return@onPreviewKeyEvent true
                }
                if (event.key == Key.Menu && error.isBlank()) {
                    if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) {
                        interaction++
                        lastControl = moreFocus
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
                        android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, android.view.KeyEvent.KEYCODE_MEDIA_PLAY,
                        android.view.KeyEvent.KEYCODE_MEDIA_PAUSE, android.view.KeyEvent.KEYCODE_MEDIA_STOP,
                        android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, android.view.KeyEvent.KEYCODE_MEDIA_REWIND,
                        android.view.KeyEvent.KEYCODE_MEDIA_NEXT, android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                    )
                ) {
                    if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                        interaction++
                        when (media) {
                            android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (error.isBlank()) togglePlayback() else retryPlayback()
                            android.view.KeyEvent.KEYCODE_MEDIA_PLAY -> if (error.isNotBlank()) retryPlayback() else { val showPlayHud = !chrome; if (ended) player.seekTo(0); player.play(); if (showPlayHud) showHud("play", "") }
                            android.view.KeyEvent.KEYCODE_MEDIA_PAUSE, android.view.KeyEvent.KEYCODE_MEDIA_STOP -> { val showPauseHud = !chrome; player.pause(); if (showPauseHud) showHud("pause", "") }
                            android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> stepBy(10_000)
                            android.view.KeyEvent.KEYCODE_MEDIA_REWIND -> stepBy(-10_000)
                            android.view.KeyEvent.KEYCODE_MEDIA_NEXT -> onNextMv?.let { saveProgress(); it.invoke() }
                            android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS -> onPrevMv?.let { saveProgress(); it.invoke() }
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
        BoxWithConstraints(Modifier.fillMaxSize().clipToBounds(), contentAlignment = Alignment.Center) {
            val ratio = videoSize?.takeIf { it.height > 0 }?.let { it.width * it.pixelWidthHeightRatio / it.height } ?: (16f / 9f)
            val containerRatio = if (maxHeight.value > 0f) maxWidth.value / maxHeight.value else 16f / 9f
            val useWidth = if (fillScreen) ratio < containerRatio else ratio >= containerRatio
            val video = if (useWidth) Modifier.fillMaxWidth().height(maxWidth / ratio)
            else Modifier.fillMaxHeight().width(maxHeight * ratio)
            key(player) {
                AndroidView(
                    factory = { SurfaceView(it).also(player::setVideoSurfaceView) },
                    update = { it.keepScreenOn = playIntent && !ended && error.isBlank() && !closing },
                    onRelease = { player.clearVideoSurfaceView(it) },
                    modifier = video,
                )
            }
        }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = scrim.value)))

        // Optional cinema lyric subtitle overlay
        val activeLine = if (showLyrics && error.isBlank() && activeLyricIndex in lyrics.indices) lyrics[activeLyricIndex] else null
        val lyricBottomInset by animateDpAsState(
            if (chrome && error.isBlank()) 198.dp else 44.dp,
            tween(if (motion) 220 else 0, easing = FastOutSlowInEasing),
            label = "mv lyric offset",
        )
        AnimatedVisibility(
            visible = activeLine != null && firstFrame,
            enter = fadeIn(tween(if (motion) 180 else 0)),
            exit = fadeOut(tween(if (motion) 180 else 0)),
            modifier = Modifier.align(Alignment.BottomCenter)
                .then(bottomHudInsets)
                .padding(horizontal = 64.dp)
                .padding(bottom = lyricBottomInset),
        ) {
            activeLine?.let { line ->
                Column(
                    Modifier.clip(RoundedCornerShape(14.dp))
                        .background(Color.Black.copy(alpha = .54f))
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        line.text,
                        color = Color.White,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(shadow = Shadow(Color.Black.copy(alpha = .85f), Offset(0f, 2f), 6f)),
                    )
                    val sub = if (subLyrics) line.supportingLines.firstOrNull() else null
                    if (!sub.isNullOrBlank()) {
                        Text(
                            sub,
                            color = Color.White.copy(alpha = .78f),
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(shadow = Shadow(Color.Black.copy(alpha = .85f), Offset(0f, 1f), 4f)),
                        )
                    }
                }
            }
        }

        // Buffering / initial loading overlay
        if (buffering && error.isBlank()) {
            val spin = if (motion) rememberInfiniteTransition(label = "mv buffering").animateFloat(
                0f, 360f, infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "arc",
            ) else null
            Column(
                Modifier.align(Alignment.Center)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color.Black.copy(alpha = if (firstFrame) .58f else .35f))
                    .border(1.dp, c.foreground.copy(alpha = .10f), RoundedCornerShape(18.dp))
                    .padding(horizontal = 26.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Canvas(Modifier.size(34.dp)) {
                    drawCircle(c.foreground.copy(alpha = .14f), style = Stroke(2.dp.toPx()))
                    drawArc(c.accent, spin?.value ?: 0f, 96f, false, style = Stroke(2.2.dp.toPx(), cap = StrokeCap.Round))
                }
                Text(
                    if (!firstFrame) "正在加载 MV…" else "正在缓冲…",
                    color = c.foreground.copy(alpha = .88f),
                    fontSize = 13.sp,
                    letterSpacing = .6.sp,
                )
            }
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

        // Error dialog card
        if (error.isNotBlank()) {
            val errorShape = RoundedCornerShape(20.dp)
            Column(
                Modifier.align(Alignment.Center)
                    .then(allHudInsets)
                    .then(if (!isTv) Modifier.padding(horizontal = 16.dp) else Modifier)
                    .widthIn(min = if (isTv) 420.dp else 0.dp, max = 560.dp)
                    .fillMaxWidth()
                    .prismOpticalSurface(errorShape, c, isDialog = true)
                    .padding(28.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(
                        Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(c.accent.copy(alpha = .12f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Glyph("mv", Modifier.size(22.dp), c.accent)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("MV 暂不可用", color = c.foreground, fontSize = 20.sp, fontWeight = FontWeight.Medium)
                        if (title.isNotBlank()) {
                            Text(title, color = c.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                Text(error, color = c.muted, fontSize = 14.sp, lineHeight = 20.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PrismAction("重试", ::retryPlayback, Modifier.heightIn(min = 46.dp).focusRequester(retryFocus), primary = true, icon = "refresh")
                    PrismAction("返回音乐", ::leave, Modifier.heightIn(min = 46.dp), icon = "back")
                }
            }
        }

        // Top cinema header bar
        AnimatedVisibility(
            chrome && error.isBlank(),
            enter = fadeIn(tween(if (motion) 180 else 0)),
            exit = fadeOut(tween(if (motion) 180 else 0)),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Box(
                Modifier.fillMaxWidth().heightIn(min = 124.dp)
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .82f), Color.Black.copy(alpha = .32f), Color.Transparent)))
            ) {
                Row(
                    Modifier.fillMaxWidth()
                        .then(topHudInsets)
                        .padding(
                            start = PrismPagePadding,
                            end = PrismPagePadding,
                            top = 20.dp,
                            bottom = 20.dp,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AuraBrand(compact = true)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        "MV",
                        color = c.accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.sp,
                        modifier = Modifier.clip(RoundedCornerShape(50))
                            .background(c.accent.copy(alpha = .12f))
                            .border(1.dp, c.accent.copy(alpha = .32f), RoundedCornerShape(50))
                            .padding(horizontal = 9.dp, vertical = 3.dp),
                    )
                    Spacer(Modifier.weight(1f))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (loopOne) MvHeaderPill("单曲循环", c.accent)
                        if (speed != 1.0f) MvHeaderPill(mvSpeedLabel(speed), c.accent)
                        if (fillScreen) MvHeaderPill("铺满", c.foreground.copy(alpha = .85f))
                        val statusLabel = when {
                            ended -> "播放结束"
                            buffering -> "缓冲中"
                            playIntent -> "正在播放"
                            else -> "已暂停"
                        }
                        val statusSummary = listOfNotNull(qualityBadge, statusLabel).joinToString(" · ")
                        Row(
                            Modifier.clip(RoundedCornerShape(8.dp))
                                .background(Color.White.copy(alpha = .09f))
                                .border(1.dp, Color.White.copy(alpha = .15f), RoundedCornerShape(8.dp))
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            Box(
                                Modifier.size(6.dp).clip(CircleShape)
                                    .background(if (advancing && !ended) c.accent else c.muted.copy(alpha = .6f))
                            )
                            Text(
                                statusSummary,
                                color = c.foreground.copy(alpha = .9f),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        Box(Modifier.width(1.dp).height(10.dp).background(Color.White.copy(alpha = .16f)))
                        AuraClock()
                    }
                }
            }
        }

        // Crisp floating scrub timestamp & delta pill anchored above the progress rail (zero frame mismatch, zero jump).
        var lastPreviewTarget by remember(progressKey) { mutableStateOf<Long?>(null) }
        if (preview != null) lastPreviewTarget = preview
        AnimatedVisibility(
            visible = chrome && error.isBlank() && preview != null && duration > 0L,
            enter = fadeIn(tween(if (motion) 120 else 0)) + scaleIn(tween(if (motion) 140 else 0), initialScale = .94f),
            exit = fadeOut(tween(if (motion) 140 else 0)) + scaleOut(tween(if (motion) 140 else 0), targetScale = .96f),
            modifier = Modifier.align(Alignment.BottomCenter)
                .fillMaxWidth()
                .then(bottomHudInsets)
                .padding(
                    start = PrismPagePadding,
                    end = PrismPagePadding,
                    bottom = 178.dp,
                ),
        ) {
            val target = lastPreviewTarget ?: 0L
            val fraction = if (duration > 0L) (target.toFloat() / duration).coerceIn(0f, 1f) else 0f
            val deltaSec = (target - position) / 1000L
            val deltaText = when {
                deltaSec > 0 -> "+${deltaSec}s"
                deltaSec < 0 -> "${deltaSec}s"
                else -> "0s"
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val pillWidth = 136.dp
                val desiredX = (maxWidth * fraction - pillWidth / 2).coerceIn(0.dp, (maxWidth - pillWidth).coerceAtLeast(0.dp))
                val pillOffsetX by animateDpAsState(
                    targetValue = desiredX,
                    animationSpec = tween(if (motion && !dragging) 100 else 0, easing = FastOutSlowInEasing),
                    label = "mv scrub pill offset",
                )
                Row(
                    Modifier.offset(x = pillOffsetX)
                        .width(pillWidth)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xFF0E1014).copy(alpha = .92f))
                        .border(1.dp, c.accent.copy(alpha = .58f), RoundedCornerShape(50))
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        mvTime(target),
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                    )
                    Text(
                        deltaText,
                        color = c.accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                    )
                }
            }
        }

        // Bottom cinema control deck
        AnimatedVisibility(
            chrome && error.isBlank(),
            enter = fadeIn(tween(if (motion) 180 else 0)),
            exit = fadeOut(tween(if (motion) 180 else 0)),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                Modifier.fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            .22f to Color.Black.copy(alpha = .68f),
                            1f to Color.Black.copy(alpha = .94f),
                        )
                    )
                    .then(bottomHudInsets)
                    .padding(
                        start = PrismPagePadding,
                        end = PrismPagePadding,
                        top = 52.dp,
                        bottom = 20.dp,
                    ),
            ) {
                // Song identity row
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            title.ifBlank { "MV" },
                            color = c.foreground,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (artist.isNotBlank()) {
                            Text(
                                artist,
                                color = c.muted,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                // Interactive progress rail (matching PrismPlayerUi)
                Box(
                    Modifier.fillMaxWidth().height(28.dp).focusRequester(railFocus)
                        .focusProperties { canFocus = chrome && !closing; down = playFocus }
                        .onFocusChanged {
                            railFocused = it.isFocused
                            if (it.isFocused) {
                                lastControl = railFocus
                                focusedHint = ""
                            }
                        }
                        .then(if (canSeek) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
                        .pointerInput(duration, canSeek) {
                            detectTapGestures { if (canSeek) seekTo((duration * (it.x / size.width).coerceIn(0f, 1f)).toLong()) }
                        }
                        .pointerInput(duration, canSeek) {
                            detectDragGestures(
                                onDragStart = { if (canSeek) { dragging = true; previewAt(it.x, size.width) } },
                                onDragEnd = { if (dragging) preview?.let { seekTo(it) }; dragging = false; preview = null },
                                onDragCancel = { dragging = false; preview = null },
                                onDrag = { change, _ -> if (dragging) { change.consume(); previewAt(change.position.x, size.width) } },
                            )
                        }
                        .semantics {
                            contentDescription = "MV 播放进度"
                            if (duration > 0) stateDescription = "${mvTime(displayPosition())} / ${mvTime(duration)}"
                            progressBarRangeInfo = ProgressBarRangeInfo(if (duration > 0) (displayPosition().toFloat() / duration).coerceIn(0f, 1f) else 0f, 0f..1f)
                            onClick(label = "播放或暂停") { togglePlayback(); true }
                            setProgress { value -> if (canSeek) { seekTo((duration * value.coerceIn(0f, 1f)).toLong()); true } else false }
                        }
                        .focusable(),
                ) {
                    ProgressRail(
                        progress = { if (duration > 0) displayPosition().toFloat() / duration else 0f },
                        focused = railFocused,
                        playing = advancing && chrome,
                        modifier = Modifier.fillMaxWidth(),
                        buffered = { if (duration > 0) buffered.toFloat() / duration else 0f },
                    )
                }

                // Timestamps + contextual center hint
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(time, color = c.foreground.copy(alpha = .85f), fontSize = 12.sp, style = TextStyle(fontFeatureSettings = "tnum"))
                    Text(
                        when {
                            seekNotice -> "当前 MV 暂不支持跳转"
                            repeatingSeek || dragging -> "松开即可跳转"
                            ended -> "播放结束 · 按确定重新播放"
                            railFocused -> if (canSeek) "← → 快进快退 · 长按连续拖动 · 确定播放／暂停" else "确定播放／暂停 · ↓ 更多控制"
                            focusedHint.isNotBlank() -> focusedHint
                            else -> "↑ 返回进度条 · 返回键回音乐"
                        },
                        color = if (seekNotice || repeatingSeek || dragging) c.accent else c.accent.copy(alpha = .72f),
                        fontSize = 11.sp,
                        letterSpacing = .8.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f).padding(horizontal = 16.dp),
                    )
                    Text(mvTime(duration), color = c.muted, fontSize = 12.sp, style = TextStyle(fontFeatureSettings = "tnum"))
                }

                // Symmetrical circular transport row matching PrismPlayerUi
                val orderedControls = buildList {
                    add(backFocus)
                    if (onPrevMv != null) add(prevMvFocus)
                    if (canSeek) add(rewindFocus)
                    add(playFocus)
                    if (canSeek) add(forwardFocus)
                    if (onNextMv != null) add(nextMvFocus)
                    add(restartFocus)
                    add(moreFocus)
                }
                fun rowFocusProps(target: FocusRequester): Modifier {
                    val idx = orderedControls.indexOf(target)
                    return Modifier.focusProperties {
                        up = railFocus
                        if (idx > 0) left = orderedControls[idx - 1]
                        if (idx in 0 until orderedControls.lastIndex) right = orderedControls[idx + 1]
                    }
                }
                BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                    val narrowDeck = maxWidth < 660.dp
                    val deckButtonSize = if (narrowDeck) 40.dp else if (deviceProfile.touchFirst) 48.dp else 44.dp
                    val backCluster = @Composable {
                        MvCircleButton(
                            icon = "back",
                            label = "返回音乐",
                            onClick = ::leave,
                            enabled = chrome && !closing && !menuOpen,
                            size = deckButtonSize,
                            modifier = Modifier.focusRequester(backFocus)
                                .then(rowFocusProps(backFocus))
                                .onFocusChanged {
                                    if (it.isFocused) {
                                        lastControl = backFocus
                                        focusedHint = "返回音乐播放页"
                                    }
                                },
                        )
                    }
                    val transportCluster = @Composable { spacing: Dp ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(spacing),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (onPrevMv != null) {
                                MvCircleButton(
                                    icon = "prev",
                                    label = "上一个 MV",
                                    onClick = { interaction++; saveProgress(); onPrevMv.invoke() },
                                    enabled = chrome && !closing && !menuOpen,
                                    size = deckButtonSize,
                                    modifier = Modifier.focusRequester(prevMvFocus)
                                        .then(rowFocusProps(prevMvFocus))
                                        .onFocusChanged {
                                            if (it.isFocused) {
                                                lastControl = prevMvFocus
                                                focusedHint = "上一个 MV"
                                            }
                                        },
                                )
                            }
                            MvCircleButton(
                                icon = "rewind",
                                label = "快退 10 秒",
                                onClick = { stepBy(-10_000) },
                                enabled = chrome && !closing && !menuOpen && canSeek,
                                size = deckButtonSize,
                                modifier = Modifier.focusRequester(rewindFocus)
                                    .then(rowFocusProps(rewindFocus))
                                    .onFocusChanged {
                                        if (it.isFocused) {
                                            lastControl = rewindFocus
                                            focusedHint = "快退 10 秒"
                                        }
                                    },
                            )
                            MvPrimaryPlayButton(
                                playing = playIntent && !ended,
                                onClick = { togglePlayback() },
                                enabled = chrome && !closing && !menuOpen,
                                modifier = Modifier.focusRequester(playFocus)
                                    .then(rowFocusProps(playFocus))
                                    .onFocusChanged {
                                        if (it.isFocused) {
                                            lastControl = playFocus
                                            focusedHint = if (ended) "重新播放" else if (playIntent) "暂停" else "播放"
                                        }
                                    },
                            )
                            MvCircleButton(
                                icon = "forward",
                                label = "快进 10 秒",
                                onClick = { stepBy(10_000) },
                                enabled = chrome && !closing && !menuOpen && canSeek,
                                size = deckButtonSize,
                                modifier = Modifier.focusRequester(forwardFocus)
                                    .then(rowFocusProps(forwardFocus))
                                    .onFocusChanged {
                                        if (it.isFocused) {
                                            lastControl = forwardFocus
                                            focusedHint = "快进 10 秒"
                                        }
                                    },
                            )
                            if (onNextMv != null) {
                                MvCircleButton(
                                    icon = "next",
                                    label = "下一个 MV",
                                    onClick = { interaction++; saveProgress(); onNextMv.invoke() },
                                    enabled = chrome && !closing && !menuOpen,
                                    size = deckButtonSize,
                                    modifier = Modifier.focusRequester(nextMvFocus)
                                        .then(rowFocusProps(nextMvFocus))
                                        .onFocusChanged {
                                            if (it.isFocused) {
                                                lastControl = nextMvFocus
                                                focusedHint = "下一个 MV"
                                            }
                                        },
                                )
                            }
                        }
                    }
                    val rightCluster = @Composable { rowModifier: Modifier, spacing: Dp ->
                        Row(
                            rowModifier,
                            horizontalArrangement = Arrangement.spacedBy(spacing, Alignment.End),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            MvCircleButton(
                                icon = "undo",
                                label = "从头播放",
                                onClick = ::restartPlayback,
                                enabled = chrome && !closing && !menuOpen,
                                size = deckButtonSize,
                                modifier = Modifier.focusRequester(restartFocus)
                                    .then(rowFocusProps(restartFocus))
                                    .onFocusChanged {
                                        if (it.isFocused) {
                                            lastControl = restartFocus
                                            focusedHint = "从头播放"
                                        }
                                    },
                            )
                            MvMoreDots(
                                onClick = {
                                    interaction++
                                    lastControl = moreFocus
                                    menuOpen = true
                                },
                                enabled = chrome && !closing && !menuOpen,
                                size = deckButtonSize,
                                modifier = Modifier.focusRequester(moreFocus)
                                    .then(rowFocusProps(moreFocus))
                                    .onFocusChanged {
                                        if (it.isFocused) {
                                            lastControl = moreFocus
                                            focusedHint = "更多 · 倍速、画面比例与循环"
                                        }
                                    },
                            )
                        }
                    }
                    if (narrowDeck) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            backCluster()
                            transportCluster(6.dp)
                            rightCluster(Modifier, 6.dp)
                        }
                    } else {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                                backCluster()
                            }
                            transportCluster(14.dp)
                            rightCluster(Modifier.weight(1f), 10.dp)
                        }
                    }
                }
            }
        }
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

private enum class MvMenuRowKind { Step, Toggle }

private data class MvMenuRow(
    val id: String,
    val label: String,
    val value: String,
    val icon: String,
    val kind: MvMenuRowKind,
    val on: Boolean = false,
    val canDown: Boolean = true,
    val canUp: Boolean = true,
    val note: String = "",
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MvMenu(
    title: String,
    artist: String,
    quality: String?,
    streamSpec: String,
    notice: String,
    qualities: List<VideoQualityOption>,
    activeQuality: String,
    qualitySwitching: String,
    speedIndex: Int,
    volumeDb: Int,
    fillScreen: Boolean,
    loopOne: Boolean,
    hasLyrics: Boolean,
    showLyrics: Boolean,
    onStepQuality: (Int) -> Unit,
    onStepSpeed: (Int) -> Unit,
    onStepVolume: (Int) -> Unit,
    onToggleFill: (Boolean) -> Unit,
    onToggleLoop: (Boolean) -> Unit,
    onToggleLyrics: (Boolean) -> Unit,
    onClose: () -> Unit,
) {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    val tier = LocalAuraVisualTier.current
    val animateMenu = motion && tier != AuraVisualTier.Lite
    var focusedRowId by remember { mutableStateOf("volume") }
    var draftQualityKey by remember(activeQuality, qualities, qualitySwitching) { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    val deviceProfile = LocalDeviceProfile.current
    val inputMode = LocalInputModeManager.current
    val mvMenuInTouch = deviceProfile.touchFirst && inputMode.inputMode == androidx.compose.ui.input.InputMode.Touch
    var dpadActive by remember { mutableStateOf(!deviceProfile.touchFirst) }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(mvMenuInTouch) {
        if (!mvMenuInTouch) {
            repeat(2) { withFrameNanos { } }
            runCatching { focus.requestFocus() }
        }
    }
    LaunchedEffect(windowFocused, mvMenuInTouch) {
        if (windowFocused && !mvMenuInTouch) {
            inputMode.requestKeyboardModeIfRemote(deviceProfile)
            withFrameNanos { }
            runCatching { focus.requestFocus() }
        }
    }
    val enter = remember { Animatable(if (animateMenu) 0f else 1f) }
    LaunchedEffect(Unit) { if (animateMenu) enter.animateTo(1f, tween(220, easing = FastOutSlowInEasing)) }
    var closing by remember { mutableStateOf(false) }
    fun dismiss() {
        if (!closing) {
            draftQualityKey = null
            closing = true
        }
    }
    LaunchedEffect(closing) {
        if (closing) {
            if (animateMenu) enter.animateTo(0f, tween(150))
            onClose()
        }
    }
    val speed = mvSpeedOptions[speedIndex]
    val volumeIdx = mvVolumeDbOptions.indexOf(volumeDb).takeIf { it >= 0 } ?: 3
    val qualityIdx = qualities.indexOfFirst { it.key.equals(activeQuality, ignoreCase = true) }
        .let { if (it >= 0) it else qualities.lastIndex }
    val previewQualityIdx = draftQualityKey?.let { key ->
        qualities.indexOfFirst { it.key.equals(key, ignoreCase = true) }.takeIf { it >= 0 }
    } ?: qualityIdx
    val hasPendingQuality = qualitySwitching.isBlank() && previewQualityIdx in qualities.indices && previewQualityIdx != qualityIdx
    val qualityLabelNow = when {
        qualitySwitching.isNotBlank() -> "切换中…"
        hasPendingQuality -> "待切换：${qualities[previewQualityIdx].label}"
        qualityIdx in qualities.indices -> qualities[qualityIdx].label
        else -> quality.orEmpty().ifBlank { "自动" }
    }
    val rows = buildList {
        add(
            MvMenuRow(
                id = "volume",
                label = "音量平衡",
                value = mvVolumeLabel(volumeDb),
                icon = "fader",
                kind = MvMenuRowKind.Step,
                canDown = volumeIdx > 0,
                canUp = volumeIdx < mvVolumeDbOptions.lastIndex,
                note = "平衡 MV 与歌曲的音量差异",
            )
        )
        if (qualities.size > 1) {
            add(
                MvMenuRow(
                    id = "quality",
                    label = "清晰度",
                    value = qualityLabelNow,
                    icon = "mv",
                    kind = MvMenuRowKind.Step,
                    canDown = qualitySwitching.isBlank() && previewQualityIdx > 0,
                    canUp = qualitySwitching.isBlank() && previewQualityIdx < qualities.lastIndex,
                    note = if (hasPendingQuality) "按确定切换（按当前位置无缝续接）" else "← → 预选 · 按确定切换",
                )
            )
        }
        add(
            MvMenuRow(
                id = "speed",
                label = "播放倍速",
                value = mvSpeedLabel(speed),
                icon = "play",
                kind = MvMenuRowKind.Step,
                canDown = speedIndex > 0,
                canUp = speedIndex < mvSpeedOptions.lastIndex,
                note = "← → 调整",
            )
        )
        add(
            MvMenuRow(
                id = "fill",
                label = "画面比例",
                value = if (fillScreen) "铺满屏幕" else "适应屏幕",
                icon = "aspect",
                kind = MvMenuRowKind.Step,
                canDown = fillScreen,
                canUp = !fillScreen,
                note = if (fillScreen) "裁切黑边铺满电视" else "保留完整视频画面",
            )
        )
        add(
            MvMenuRow(
                id = "loop",
                label = "单曲循环",
                value = "",
                icon = "repeatOne",
                kind = MvMenuRowKind.Toggle,
                on = loopOne,
            )
        )
        if (hasLyrics) {
            add(
                MvMenuRow(
                    id = "lyrics",
                    label = "参考歌词",
                    value = "",
                    icon = "lyric",
                    kind = MvMenuRowKind.Toggle,
                    on = showLyrics,
                    note = "沿用歌曲歌词，时间可能不同步",
                )
            )
        }
    }
    fun currentIndex(): Int = rows.indexOfFirst { it.id == focusedRowId }.takeIf { it >= 0 } ?: 0
    val index = currentIndex()
    val rowIds = rows.map { it.id }
    val scrollState = rememberScrollState()
    val rowRequesters = remember(rowIds) { List(rows.size) { BringIntoViewRequester() } }
    LaunchedEffect(index, rowIds) {
        withFrameNanos { }
        when (index) {
            0 -> scrollState.animateScrollTo(0)
            rows.lastIndex -> {
                rowRequesters.getOrNull(index)?.bringIntoView()
                if (scrollState.maxValue > scrollState.value) {
                    scrollState.animateScrollTo(scrollState.maxValue)
                }
            }
            else -> rowRequesters.getOrNull(index)?.bringIntoView()
        }
    }
    fun activate(at: Int) {
        val entry = rows.getOrNull(at) ?: return
        when (entry.id) {
            "volume" -> if (volumeIdx < mvVolumeDbOptions.lastIndex) onStepVolume(1)
            "quality" -> if (qualitySwitching.isBlank()) {
                if (hasPendingQuality) {
                    val delta = previewQualityIdx - qualityIdx
                    draftQualityKey = null
                    onStepQuality(delta)
                } else if (qualityIdx < qualities.lastIndex) {
                    onStepQuality(1)
                }
            }
            "speed" -> if (speedIndex < mvSpeedOptions.lastIndex) onStepSpeed(1)
            "fill" -> onToggleFill(!fillScreen)
            "loop" -> onToggleLoop(!loopOne)
            "lyrics" -> onToggleLyrics(!showLyrics)
        }
    }
    fun adjustRow(at: Int, dir: Int) {
        val entry = rows.getOrNull(at) ?: return
        when (entry.id) {
            "volume" -> onStepVolume(dir)
            "quality" -> if (qualitySwitching.isBlank() && qualities.size > 1) {
                val nextIdx = (previewQualityIdx + dir).coerceIn(0, qualities.lastIndex)
                if (nextIdx != previewQualityIdx) {
                    val nextKey = qualities[nextIdx].key
                    draftQualityKey = if (nextKey.equals(activeQuality, ignoreCase = true)) null else nextKey
                }
            }
            "speed" -> if ((dir > 0 && speedIndex < mvSpeedOptions.lastIndex) || (dir < 0 && speedIndex > 0)) onStepSpeed(dir)
            "fill" -> if ((dir > 0) != fillScreen) onToggleFill(dir > 0)
            "loop" -> if ((dir > 0) != loopOne) onToggleLoop(dir > 0)
            "lyrics" -> if ((dir > 0) != showLyrics) onToggleLyrics(dir > 0)
        }
    }
    val currentActivate by rememberUpdatedState<(Int) -> Unit> { activate(it) }
    val currentAdjust by rememberUpdatedState<(Int, Int) -> Unit> { at, dir -> adjustRow(at, dir) }
    val currentDismiss by rememberUpdatedState<() -> Unit> { dismiss() }

    PrismDialog(onDismissRequest = { currentDismiss() }, applyEdgeInsets = false) {
        ApplyPrismDialogWindow(dimAmount = .22f)
        val menuShape = RoundedCornerShape(18.dp)
        val informationHeight = with(androidx.compose.ui.platform.LocalDensity.current) { 32.sp.toDp() }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            Box(
                Modifier.fillMaxSize()
                    .graphicsLayer { alpha = enter.value }
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .26f))))
                    .pointerInput(Unit) { detectTapGestures { currentDismiss() } },
            )
            Column(
                Modifier.align(Alignment.CenterEnd)
                    .prismSafeDrawingPadding(WindowInsetsSides.Vertical + WindowInsetsSides.End)
                    .padding(start = 16.dp, end = if (maxWidth >= 500.dp) 32.dp else 16.dp, top = 20.dp, bottom = 24.dp)
                    .widthIn(max = 452.dp)
                    .fillMaxWidth()
                    .heightIn(max = (maxHeight - 44.dp).coerceAtLeast(240.dp))
                    .graphicsLayer {
                        alpha = enter.value
                        translationY = 22.dp.toPx() * (1f - enter.value)
                    }
                    .prismOpticalSurface(menuShape, c, tier, isDialog = true)
                    .pointerInput(Unit) { detectTapGestures { } }
                    .focusRequester(focus)
                    .onPreviewKeyEvent { event ->
                        if (closing) return@onPreviewKeyEvent true
                        if (event.key == Key.Back || event.key == Key.Escape) {
                            if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) dismiss()
                            return@onPreviewKeyEvent true
                        }
                        when {
                            event.key == Key.DirectionUp -> {
                                if (event.type == KeyEventType.KeyDown) {
                                    dpadActive = true
                                    focusedRowId = rows[(currentIndex() - 1).coerceAtLeast(0)].id
                                }
                                true
                            }
                            event.key == Key.DirectionDown -> {
                                if (event.type == KeyEventType.KeyDown) {
                                    dpadActive = true
                                    focusedRowId = rows[(currentIndex() + 1).coerceAtMost(rows.lastIndex)].id
                                }
                                true
                            }
                            event.key == Key.DirectionLeft -> {
                                if (event.type == KeyEventType.KeyDown) { dpadActive = true; adjustRow(currentIndex(), -1) }
                                true
                            }
                            event.key == Key.DirectionRight -> {
                                if (event.type == KeyEventType.KeyDown) { dpadActive = true; adjustRow(currentIndex(), 1) }
                                true
                            }
                            event.key in PrismConfirmKeys -> {
                                if (event.type == KeyEventType.KeyDown) { dpadActive = true; activate(currentIndex()) }
                                true
                            }
                            else -> false
                        }
                    }
                    .focusable().padding(4.dp),
            ) {
                Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(
                            Modifier.size(36.dp).clip(RoundedCornerShape(9.dp))
                                .background(c.accent.copy(alpha = .12f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Glyph("mv", Modifier.size(19.dp), c.accent)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                title,
                                color = c.foreground,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val meta = listOfNotNull(
                                artist.takeIf { it.isNotBlank() && it != "未知歌手" },
                                mvSpeedLabel(speed),
                                if (fillScreen) "铺满屏幕" else "适应屏幕",
                            ).joinToString(" · ")
                            val activeBanner = if (qualitySwitching.isNotBlank()) {
                                "正在切换至 ${mvQualityLabel(qualitySwitching)}…"
                            } else notice
                            // Fixed 2-line metadata / feedback slot matching PlayerMenu so feedback is never occluded and rows never jump.
                            Column(Modifier.fillMaxWidth().height(informationHeight), verticalArrangement = Arrangement.Center) {
                                if (activeBanner.isNotBlank()) {
                                    Text(activeBanner, color = c.accent.copy(alpha = .9f), fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                } else if (meta.isNotBlank()) {
                                    Text(meta, color = c.muted, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Text(
                                    "画面：${streamSpec.ifBlank { quality ?: "读取中…" }}",
                                    color = c.muted.copy(alpha = .85f),
                                    fontSize = 11.5.sp,
                                    lineHeight = 15.sp,
                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        PlaybackMenuHeaderIcon(
                            icon = "close",
                            description = "关闭菜单",
                            color = c.muted,
                            onClick = { currentDismiss() },
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(c.foreground.copy(alpha = .09f)))
                }
                val edgeFade = c.panel.copy(alpha = if (tier == AuraVisualTier.Rich) .92f else 1f)
                Box(Modifier.weight(1f, fill = false)) {
                    Column(
                        Modifier.fillMaxWidth().verticalScroll(scrollState).padding(horizontal = 10.dp, vertical = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        rows.forEachIndexed { i, entry ->
                            if (i > 0 && entry.kind != rows[i - 1].kind) {
                                Box(
                                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp)
                                        .height(1.dp).background(c.foreground.copy(alpha = .08f)),
                                )
                            }
                            val on = entry.id == rows.getOrNull(index)?.id && (!mvMenuInTouch || dpadActive)
                            val mark = if (on) .85f else if (mvMenuInTouch) .65f else .28f
                            val rowInteraction = remember { MutableInteractionSource() }
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 4.dp)
                                    .bringIntoViewRequester(rowRequesters[i])
                                    .semantics(mergeDescendants = true) {
                                        role = if (entry.kind == MvMenuRowKind.Toggle) androidx.compose.ui.semantics.Role.Switch else androidx.compose.ui.semantics.Role.Button
                                        stateDescription = if (entry.kind == MvMenuRowKind.Toggle) {
                                            if (entry.on) "已开启" else "已关闭"
                                        } else listOf(entry.value, entry.note).filter { it.isNotBlank() }.joinToString("，")
                                        onClick(label = entry.label) { focusedRowId = entry.id; activate(i); true }
                                    }
                                    .graphicsLayer {
                                        val gap = .5f * i / rows.lastIndex.coerceAtLeast(1)
                                        val a = ((enter.value - gap) / (1f - gap)).coerceIn(0f, 1f)
                                        alpha = a
                                        translationY = 12.dp.toPx() * (1f - a)
                                    }
                                    .prismRowVisual(focused = on, cornerRadius = 10.dp)
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .pointerTapWithPress(key = i to entry.id, interactionSource = rowInteraction) {
                                        dpadActive = false; focusedRowId = entry.id; currentActivate(i)
                                    }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    Modifier.size(28.dp).clip(RoundedCornerShape(8.dp))
                                        .background(c.accent.copy(alpha = if (on) .18f else .10f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Glyph(entry.icon, Modifier.size(17.dp), c.accent.copy(alpha = if (on) 1f else .84f))
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(
                                        entry.label,
                                        color = c.foreground,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (entry.note.isNotBlank()) {
                                        Text(
                                            entry.note,
                                            color = c.muted,
                                            fontSize = 12.sp,
                                            lineHeight = 16.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                if (entry.kind == MvMenuRowKind.Toggle) {
                                    PrismCapsule(entry.on)
                                } else {
                                    Row(
                                        Modifier.pointerInput(i, entry.id) { detectTapGestures { } },
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        PlaybackMenuStepArrow(
                                            symbol = "‹",
                                            description = "${entry.label} 减小",
                                            color = if (entry.canDown) c.accent.copy(alpha = mark) else c.muted.copy(alpha = .22f),
                                            enabled = entry.canDown,
                                            key = i to entry.id,
                                            onStep = { dpadActive = false; focusedRowId = entry.id; currentAdjust(i, -1) },
                                        )
                                        Spacer(Modifier.width(2.dp))
                                        Text(
                                            entry.value,
                                            color = if (on) c.accent else c.muted,
                                            fontSize = 14.sp,
                                            style = TextStyle(fontFeatureSettings = "tnum"),
                                            maxLines = 1,
                                        )
                                        Spacer(Modifier.width(2.dp))
                                        PlaybackMenuStepArrow(
                                            symbol = "›",
                                            description = "${entry.label} 增大",
                                            color = if (entry.canUp) c.accent.copy(alpha = mark) else c.muted.copy(alpha = .22f),
                                            enabled = entry.canUp,
                                            key = i to entry.id,
                                            onStep = { dpadActive = false; focusedRowId = entry.id; currentAdjust(i, 1) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (scrollState.canScrollBackward) {
                        Box(
                            Modifier.align(Alignment.TopCenter).fillMaxWidth().height(14.dp)
                                .background(Brush.verticalGradient(listOf(edgeFade, Color.Transparent))),
                        )
                    }
                    if (scrollState.canScrollForward) {
                        Box(
                            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(14.dp)
                                .background(Brush.verticalGradient(listOf(Color.Transparent, edgeFade))),
                        )
                    }
                }
                if (!mvMenuInTouch || dpadActive) {
                    Text(
                        "↑ ↓ 选择 · ← → 调整 · 确定执行 · 返回关闭",
                        color = c.muted,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 5.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun MvMoreDots(
    onClick: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = if (LocalDeviceProfile.current.touchFirst) 48.dp else 44.dp,
) {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    val tier = LocalAuraVisualTier.current
    var focused by remember { mutableStateOf(false) }
    val hoverInteraction = remember { MutableInteractionSource() }
    val hovered by hoverInteraction.collectIsHoveredAsState()
    val targetFocus = when {
        !enabled -> 0f
        focused -> 1f
        hovered -> 0.45f
        else -> 0f
    }
    val animMs = if (tier == AuraVisualTier.Lite || !motion) 0 else 150
    val focusAmt by animateFloatAsState(targetFocus, tween(animMs, easing = FastOutSlowInEasing), label = "mv dots focus")
    val press = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    val idleAlpha = .18f
    Box(
        modifier.size(size)
            .focusProperties { canFocus = enabled }
            .onFocusChanged { focused = it.isFocused }
            .graphicsLayer {
                val lift = if (tier != AuraVisualTier.Lite && motion) 1f + .06f * focusAmt else 1f
                scaleX = lift * press.value
                scaleY = lift * press.value
            }
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = .28f))
            .background(c.accent.copy(alpha = .18f * focusAmt))
            .border((1f + focusAmt).dp, c.accent.copy(alpha = idleAlpha + (1f - idleAlpha) * focusAmt), CircleShape)
            .semantics { contentDescription = "更多"; if (!enabled) disabled() }
            .then(
                if (enabled) Modifier.hoverable(hoverInteraction).tvClickable({
                    if (motion && tier != AuraVisualTier.Lite) {
                        scope.launch {
                            press.snapTo(.93f)
                            press.animateTo(1f, spring(dampingRatio = .6f, stiffness = Spring.StiffnessMediumLow))
                        }
                    }
                    onClick()
                }) else Modifier
            ),
        contentAlignment = Alignment.Center,
    ) {
        val dotColor = if (!enabled) c.muted.copy(alpha = .35f) else lerp(c.foreground.copy(alpha = .82f), c.accent, focusAmt)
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
private fun MvHeaderPill(text: String, tint: Color) {
    Text(
        text,
        color = tint,
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.clip(RoundedCornerShape(6.dp))
            .background(Color.White.copy(alpha = .08f))
            .border(1.dp, tint.copy(alpha = .28f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

@Composable
private fun MvCircleButton(
    icon: String,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    size: Dp = if (LocalDeviceProfile.current.touchFirst) 48.dp else 44.dp,
) {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    val tier = LocalAuraVisualTier.current
    var focused by remember { mutableStateOf(false) }
    val hoverInteraction = remember { MutableInteractionSource() }
    val hovered by hoverInteraction.collectIsHoveredAsState()
    val targetFocus = when {
        !enabled -> 0f
        focused -> 1f
        hovered -> 0.45f
        else -> 0f
    }
    val animMs = if (tier == AuraVisualTier.Lite || !motion) 0 else 150
    val focusAmt by animateFloatAsState(targetFocus, tween(animMs, easing = FastOutSlowInEasing), label = "mv icon focus")
    val press = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    val idleAlpha = if (active) .45f else .18f
    Box(
        modifier.size(size)
            .focusProperties { canFocus = enabled }
            .onFocusChanged { focused = it.isFocused }
            .graphicsLayer {
                val lift = if (tier != AuraVisualTier.Lite && motion) 1f + .06f * focusAmt else 1f
                scaleX = lift * press.value
                scaleY = lift * press.value
            }
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = .28f))
            .background(c.accent.copy(alpha = maxOf(if (active) .12f else 0f, .18f * focusAmt)))
            .border((1f + focusAmt).dp, c.accent.copy(alpha = idleAlpha + (1f - idleAlpha) * focusAmt), CircleShape)
            .semantics { contentDescription = label; selected = active; if (!enabled) disabled() }
            .then(
                if (enabled) Modifier.hoverable(hoverInteraction).tvClickable({
                    if (motion && tier != AuraVisualTier.Lite) {
                        scope.launch {
                            press.snapTo(.93f)
                            press.animateTo(1f, spring(dampingRatio = .6f, stiffness = Spring.StiffnessMediumLow))
                        }
                    }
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
private fun MvPrimaryPlayButton(
    playing: Boolean,
    onClick: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    val tier = LocalAuraVisualTier.current
    var focused by remember { mutableStateOf(false) }
    val hoverInteraction = remember { MutableInteractionSource() }
    val hovered by hoverInteraction.collectIsHoveredAsState()
    val targetFocus = when {
        !enabled -> 0f
        focused -> 1f
        hovered -> 0.45f
        else -> 0f
    }
    val animMs = if (tier == AuraVisualTier.Lite || !motion) 0 else 160
    val focusAmt by animateFloatAsState(targetFocus, tween(animMs, easing = FastOutSlowInEasing), label = "mv play focus")
    val press = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    val breatheActive = focused && playing && enabled && tier != AuraVisualTier.Lite && motion
    val breathState: State<Float>? = if (breatheActive) {
        rememberInfiniteTransition(label = "mv play breath").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(3200, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "mv play breath phase",
        )
    } else null
    val ringWidth = (1.3f + .9f * focusAmt).dp
    val ringColor = lerp(c.accent.copy(alpha = .46f), lerp(c.accent, c.foreground, .28f), focusAmt)
    val iconColor = if (!enabled) c.muted.copy(alpha = .35f) else lerp(c.foreground, c.accent, focusAmt)
    val iconFadeMs = if (motion && tier != AuraVisualTier.Lite) 120 else 0
    Box(
        modifier.size(58.dp)
            .focusProperties { canFocus = enabled }
            .semantics { contentDescription = if (playing) "暂停" else "播放"; if (!enabled) disabled() }
            .onFocusChanged { focused = it.isFocused }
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
                if (enabled) Modifier.hoverable(hoverInteraction).tvClickable({
                    if (motion && tier != AuraVisualTier.Lite) {
                        scope.launch {
                            press.snapTo(.93f)
                            press.animateTo(1f, spring(dampingRatio = .6f, stiffness = Spring.StiffnessMediumLow))
                        }
                    }
                    onClick()
                }) else Modifier
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(52.dp)
                .graphicsLayer {
                    scaleX = press.value
                    scaleY = press.value
                }
                .clip(CircleShape)
                .drawBehind {
                    drawCircle(Color.Black.copy(alpha = .32f))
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
                label = "mv play icon",
            ) { isPlaying ->
                Glyph(if (isPlaying) "pause" else "play", Modifier.size(20.dp), iconColor)
            }
        }
    }
}

internal fun mvTime(ms: Long): String {
    val seconds = ms.coerceAtLeast(0L) / 1000
    val remainder = "${(seconds / 60 % 60).toString().padStart(2, '0')}:${(seconds % 60).toString().padStart(2, '0')}"
    return if (seconds >= 3600) "${seconds / 3600}:$remainder" else "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}
