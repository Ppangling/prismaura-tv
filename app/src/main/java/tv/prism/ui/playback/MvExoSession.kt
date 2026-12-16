package tv.prism.ui.playback

import android.content.Context
import android.media.audiofx.LoudnessEnhancer
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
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
import tv.prism.playback.MvRemoteSession
import tv.prism.playback.MvRemoteState
import tv.prism.playback.VideoSource
import tv.prism.ui.physicalDisplayPixels
import tv.prism.playback.drmErrorMessageOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.pow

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

internal fun mvTime(ms: Long): String {
    val seconds = ms.coerceAtLeast(0L) / 1000
    val remainder = "${(seconds / 60 % 60).toString().padStart(2, '0')}:${(seconds % 60).toString().padStart(2, '0')}"
    return if (seconds >= 3600) "${seconds / 3600}:$remainder" else "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}

@Stable
internal class MvExoSessionState(
    initialSizeBytes: Long,
    initialVideoSize: VideoSize?,
    initialAudioSessionId: Int,
    val streamGeneration: AtomicInteger = AtomicInteger(0),
    val trackSizes: ConcurrentHashMap<String, Long> = ConcurrentHashMap(),
) {
    var urlIndex by mutableIntStateOf(0)
    var streamBytes by mutableLongStateOf(initialSizeBytes)
    var videoFormat by mutableStateOf<Format?>(null)
    var playIntent by mutableStateOf(true)
    var advancing by mutableStateOf(false)
    var error by mutableStateOf("")
    var videoSize by mutableStateOf(initialVideoSize)
    var position by mutableLongStateOf(0L)
    var buffered by mutableLongStateOf(0L)
    var duration by mutableLongStateOf(0L)
    var buffering by mutableStateOf(true)
    var ended by mutableStateOf(false)
    var seekable by mutableStateOf(false)
    var firstFrame by mutableStateOf(false)
    var audioSessionId by mutableIntStateOf(initialAudioSessionId)
}

@Composable
@OptIn(UnstableApi::class)
internal fun rememberMvMediaSourceFactory(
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
internal fun rememberMvExoPlayer(
    context: Context,
    mediaSourceFactory: DefaultMediaSourceFactory,
): ExoPlayer = remember {
    // Match PlaybackService's USAGE_MEDIA + CONTENT_TYPE_MUSIC so Android TV DSP doesn't jump loudness curves on MV entry/exit.
    val attrs = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()
    ExoPlayer.Builder(context, tv.prism.playback.PrismRenderersFactory(context))
        .setMediaSourceFactory(mediaSourceFactory)
        .setAudioAttributes(attrs, true)
        .setHandleAudioBecomingNoisy(true)
        .build().apply {
            // Use adaptive bitrate capped to the physical display viewport so weak networks & 1080p TVs/Cars don't stall on forced 4K.
            val display = physicalDisplayPixels(context)
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setForceHighestSupportedBitrate(false)
                .apply {
                    if (display.width > 0 && display.height > 0) {
                        setViewportSize(display.width, display.height, true)
                    }
                }
                .build()
        }
}

@OptIn(UnstableApi::class)
internal fun installMvMedia(
    player: ExoPlayer,
    mediaSourceFactory: DefaultMediaSourceFactory,
    videoUrl: String,
    audioUrl: String,
    startPositionMs: Long = 0L,
) {
    if (audioUrl.isNotBlank()) {
        val videoSource = mediaSourceFactory.createMediaSource(MediaItem.fromUri(videoUrl))
        val audioSource = mediaSourceFactory.createMediaSource(MediaItem.fromUri(audioUrl))
        player.setMediaSource(MergingMediaSource(true, true, videoSource, audioSource), startPositionMs)
    } else {
        player.setMediaItem(MediaItem.fromUri(videoUrl), startPositionMs)
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun BindMvLoudnessEnhancer(
    player: ExoPlayer,
    audioSessionId: Int,
    volumeDb: Int,
) {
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
}

@Composable
internal fun BindMvRemoteSession(
    player: ExoPlayer,
    sessionState: MvExoSessionState,
    canSeek: Boolean,
    qualityBadge: String,
    loopOne: Boolean,
    speed: Float,
    fillScreen: Boolean,
    onPrevMv: (() -> Unit)?,
    onNextMv: (() -> Unit)?,
    onRemoteSession: (MvRemoteSession?) -> Unit,
    onToggleOrRetry: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onStepBy: (Long) -> Unit,
    onSaveProgress: () -> Unit,
    onRestart: () -> Unit,
    onToggleLoop: () -> Unit,
    onCycleSpeed: () -> Unit,
    onToggleFill: () -> Unit,
) {
    val remoteRegister by rememberUpdatedState(onRemoteSession)
    val latestCanSeek by rememberUpdatedState(canSeek)
    val latestQualityBadge by rememberUpdatedState(qualityBadge)
    val latestLoopOne by rememberUpdatedState(loopOne)
    val latestSpeed by rememberUpdatedState(speed)
    val latestFillScreen by rememberUpdatedState(fillScreen)
    val latestOnPrevMv by rememberUpdatedState(onPrevMv)
    val latestOnNextMv by rememberUpdatedState(onNextMv)
    val latestToggleOrRetry by rememberUpdatedState(onToggleOrRetry)
    val latestSeekTo by rememberUpdatedState(onSeekTo)
    val latestStepBy by rememberUpdatedState(onStepBy)
    val latestSaveProgress by rememberUpdatedState(onSaveProgress)
    val latestRestart by rememberUpdatedState(onRestart)
    val latestToggleLoop by rememberUpdatedState(onToggleLoop)
    val latestCycleSpeed by rememberUpdatedState(onCycleSpeed)
    val latestToggleFill by rememberUpdatedState(onToggleFill)
    DisposableEffect(player) {
        val session = MvRemoteSession(
            read = {
                MvRemoteState(
                    playing = sessionState.playIntent && !sessionState.ended && sessionState.error.isBlank(),
                    advancing = sessionState.advancing && !sessionState.ended && sessionState.error.isBlank(),
                    position = player.currentPosition.coerceAtLeast(0L),
                    duration = sessionState.duration,
                    seekable = latestCanSeek && sessionState.error.isBlank(),
                    buffering = sessionState.buffering && sessionState.error.isBlank(),
                    ended = sessionState.ended,
                    quality = latestQualityBadge,
                    loopOne = latestLoopOne,
                    speed = latestSpeed,
                    fillScreen = latestFillScreen,
                    canPrev = latestOnPrevMv != null,
                    canNext = latestOnNextMv != null,
                    error = sessionState.error,
                )
            },
            togglePlay = { latestToggleOrRetry() },
            seekTo = { target -> latestSeekTo(target) },
            stepBy = { delta -> latestStepBy(delta) },
            prevOrRewind = {
                val prev = latestOnPrevMv
                if (prev != null) { latestSaveProgress(); prev() } else latestStepBy(-10_000)
            },
            nextOrForward = {
                val next = latestOnNextMv
                if (next != null) { latestSaveProgress(); next() } else latestStepBy(10_000)
            },
            restart = { latestRestart() },
            toggleLoop = { latestToggleLoop() },
            cycleSpeed = { latestCycleSpeed() },
            toggleFill = { latestToggleFill() },
        )
        remoteRegister(session)
        onDispose { remoteRegister(null) }
    }
}

@Composable
@OptIn(UnstableApi::class)
internal fun BindMvExoPlayerLifecycle(
    player: ExoPlayer,
    mediaSourceFactory: DefaultMediaSourceFactory,
    lifecycle: Lifecycle,
    progressKey: String,
    sourceSizeBytes: Long,
    savedStart: Long,
    songPositionMs: Long,
    songDurationMs: Long,
    candidateCount: Int,
    activeStreamUrl: String,
    activeAudioUrl: String,
    closing: Boolean,
    sessionState: MvExoSessionState,
    onShowHud: (String, String) -> Unit,
    onSaveProgress: () -> Unit,
    onClearSavedProgress: () -> Unit,
) {
    val latestCandidateCount by rememberUpdatedState(candidateCount)
    val latestStreamUrl by rememberUpdatedState(activeStreamUrl)
    val latestAudioUrl by rememberUpdatedState(activeAudioUrl)
    val latestClosing by rememberUpdatedState(closing)
    val latestSongPositionMs by rememberUpdatedState(songPositionMs)
    val latestSongDurationMs by rememberUpdatedState(songDurationMs)
    val latestShowHud by rememberUpdatedState(onShowHud)
    val latestSaveProgress by rememberUpdatedState(onSaveProgress)
    val latestClearSavedProgress by rememberUpdatedState(onClearSavedProgress)

    var loadedUrl by remember(progressKey) { mutableStateOf("") }

    DisposableEffect(player, lifecycle) {
        var resumeHandled = false
        var fallbackFromResumeUsed = false
        val listener = object : Player.Listener {
            override fun onAudioSessionIdChanged(newSessionId: Int) { sessionState.audioSessionId = newSessionId }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { sessionState.playIntent = playWhenReady }
            override fun onIsPlayingChanged(isPlaying: Boolean) { sessionState.advancing = isPlaying }
            override fun onRenderedFirstFrame() { sessionState.firstFrame = true }
            override fun onVideoSizeChanged(size: VideoSize) { sessionState.videoSize = size }
            override fun onTracksChanged(tracks: Tracks) {
                val group = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
                sessionState.videoFormat = group?.let { g ->
                    (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let(g::getTrackFormat)
                }
            }
            override fun onPlayerError(playbackError: PlaybackException) {
                // If seeking to a saved resume position failed before the first frame rendered,
                // clear the stale position and seamlessly recover from the beginning.
                if (resumeHandled && savedStart > 0L && !sessionState.firstFrame && !fallbackFromResumeUsed) {
                    fallbackFromResumeUsed = true
                    latestClearSavedProgress()
                    sessionState.position = 0L
                    sessionState.buffering = true
                    installMvMedia(player, mediaSourceFactory, latestStreamUrl, latestAudioUrl)
                    player.prepare()
                    player.play()
                    return
                }
                if (sessionState.urlIndex + 1 < latestCandidateCount) {
                    sessionState.urlIndex++
                    return
                }
                val reason = drmErrorMessageOrNull(playbackError)?.replace("此音频", "此 MV ")
                    ?: playbackError.message
                    ?: "音源暂不可用"
                sessionState.error = "MV 播放失败：$reason"
                sessionState.buffering = false
            }
            override fun onPlaybackStateChanged(state: Int) {
                sessionState.buffering = state == Player.STATE_BUFFERING
                sessionState.seekable = player.isCurrentMediaItemSeekable &&
                    player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                sessionState.duration = player.duration.coerceAtLeast(0L)
                // Always prepare from 0 first so range-restricted streams and TV decoders initialize
                // cleanly, then apply saved MV progress or smart-sync with the song if durations match.
                if (state == Player.STATE_READY && !resumeHandled) {
                    resumeHandled = true
                    val songPos = latestSongPositionMs
                    val songDur = latestSongDurationMs
                    if (savedStart > 2_000L) {
                        if (sessionState.seekable && sessionState.duration > 0L && savedStart < sessionState.duration - 4_000L) {
                            player.seekTo(savedStart)
                            sessionState.position = savedStart
                            latestShowHud("play", "已续播至 ${mvTime(savedStart)}")
                        } else {
                            latestClearSavedProgress()
                        }
                    } else if (
                        sessionState.seekable &&
                        songPos > 2_000L &&
                        songDur > 0L &&
                        sessionState.duration > 0L &&
                        abs(sessionState.duration - songDur) <= 3_000L &&
                        songPos < sessionState.duration - 4_000L
                    ) {
                        player.seekTo(songPos)
                        sessionState.position = songPos
                        latestShowHud("play", "已同步歌曲进度 ${mvTime(songPos)}")
                    }
                }
                sessionState.ended = state == Player.STATE_ENDED
                if (sessionState.ended) latestClearSavedProgress()
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) { latestSaveProgress(); player.pause() }
        }
        player.addListener(listener)
        lifecycle.addObserver(observer)
        onDispose {
            if (!latestClosing) latestSaveProgress()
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
        val keepPlaying = if (isSwitch) sessionState.playIntent else true
        sessionState.streamGeneration.incrementAndGet()
        sessionState.trackSizes.clear()
        sessionState.streamBytes = sourceSizeBytes
        sessionState.videoFormat = null
        if (isSwitch) sessionState.videoSize = null
        loadedUrl = compositeUrl
        sessionState.error = ""
        sessionState.ended = false
        sessionState.buffering = true
        if (isSwitch) player.stop()
        installMvMedia(player, mediaSourceFactory, activeStreamUrl, activeAudioUrl, resumePos)
        player.prepare()
        player.playWhenReady = keepPlaying
    }

    LaunchedEffect(player) {
        var stalledAt = SystemClock.elapsedRealtime()
        while (isActive) {
            sessionState.position = player.currentPosition.coerceAtLeast(0L)
            sessionState.buffered = player.bufferedPosition.coerceAtLeast(0L)
            sessionState.duration = player.duration.coerceAtLeast(0L)
            sessionState.seekable = player.isCurrentMediaItemSeekable &&
                player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
            if ((!sessionState.buffering && sessionState.firstFrame) || !sessionState.playIntent || sessionState.error.isNotBlank() || latestClosing) {
                stalledAt = SystemClock.elapsedRealtime()
            } else if (SystemClock.elapsedRealtime() - stalledAt > 18_000) {
                sessionState.error = "MV 画面暂时无法加载，请检查连接后重试。"
                sessionState.buffering = false
                player.pause()
            }
            delay(200)
        }
    }
}
