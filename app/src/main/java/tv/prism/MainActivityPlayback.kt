@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package tv.prism

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import tv.prism.library.Song
import tv.prism.lyrics.LyricCalibration
import tv.prism.lyrics.LyricStatus
import tv.prism.playback.ActiveQueue
import tv.prism.playback.isTemporaryNetworkFailure
import tv.prism.playback.PersonalRadarSession
import tv.prism.playback.PlaybackMode
import tv.prism.playback.PlaybackPhase
import tv.prism.playback.PlayingSource
import tv.prism.playback.QmcDecryptionException
import tv.prism.playback.SourceRecovery
import tv.prism.playback.UnsupportedAudioEncryptionException
import tv.prism.playback.audioMediaItem
import tv.prism.playback.audioQualityLabel
import tv.prism.playback.drmErrorMessageOrNull
import tv.prism.playback.nextQueuePosition
import tv.prism.playback.qualityAttempts
import tv.prism.playback.qualityOptions
import tv.prism.playback.recoveryQualities
import tv.prism.playback.sameRecording
import tv.prism.playback.songMediaMetadata
import tv.prism.sources.Plugin
import tv.prism.sources.PluginInvalidatedException
import tv.prism.sources.accountFeedSessionRevision

internal class PlaybackRecovery(
    val sources: SourceRecovery,
    autoplay: Boolean = true,
    val pinOnReady: Boolean = true,
    val preserveBetterLyrics: Boolean = false,
    val onFailure: () -> Unit,
) {
    var autoplay by mutableStateOf(autoplay)
    var ready: CompletableDeferred<Long>? = null
    var mediaId = ""
    var position = 0L
}

internal class QualitySwitch(val songKey: String, var position: Long) {
    var mediaId = ""
    var ready: CompletableDeferred<Long>? = null
    var replaced = false
}

internal fun shouldAutoResumeOnLaunch(
    retryPlayback: Boolean,
    autoResume: Boolean,
    mvActive: Boolean,
    wasPlaying: Boolean,
): Boolean = retryPlayback || (autoResume && wasPlaying && !mvActive)

/**
 * Holds a committed seek target until the out-of-process `:player` MediaController settles on it,
 * preventing progress bars, clock readouts, and lyrics from snapping back to the stale pre-seek
 * position during the cross-process Binder + ExoPlayer seek window.
 */
internal class SeekHold(private val clockMs: () -> Long = android.os.SystemClock::elapsedRealtime) {
    var targetMs: Long? = null
        private set
    var originMs: Long = 0L
        private set
    var setAtMs: Long = 0L
        private set

    fun begin(target: Long, origin: Long) {
        targetMs = target.coerceAtLeast(0L)
        originMs = origin.coerceAtLeast(0L)
        setAtMs = clockMs()
    }

    fun clear() {
        targetMs = null
        originMs = 0L
        setAtMs = 0L
    }

    fun onSeekDiscontinuity(newPositionMs: Long) {
        val pending = targetMs ?: return
        // Only clear immediately when playback landed at or slightly past the target; if an audio
        // container rounded down to an earlier frame boundary (e.g. pending - 80ms), keep holding
        // pending until playback crosses it so lyrics never bounce backwards N -> N-1 -> N.
        if (newPositionMs in pending..(pending + DISCONTINUITY_TOLERANCE_MS)) {
            clear()
        }
    }

    fun resolve(reportedMs: Long): Long {
        val pending = targetMs ?: return reportedMs
        val elapsed = (clockMs() - setAtMs).coerceAtLeast(0L)
        val landedAtOrAfterTarget = reportedMs in pending..(pending + SETTLE_TOLERANCE_MS)
        val settled = elapsed >= TIMEOUT_MS ||
            (landedAtOrAfterTarget &&
                (kotlin.math.abs(originMs - pending) > SETTLE_TOLERANCE_MS || elapsed >= SHORT_SEEK_HOLD_MS))
        if (settled) {
            clear()
            return reportedMs
        }
        return pending
    }

    companion object {
        const val TIMEOUT_MS = 1_500L
        const val SETTLE_TOLERANCE_MS = 1_200L
        const val DISCONTINUITY_TOLERANCE_MS = 1_500L
        const val SHORT_SEEK_HOLD_MS = 250L
    }
}

internal fun MainActivity.playQueueImpl(
    songs: List<Song>,
    index: Int = 0,
    radio: Boolean = false,
    radarSession: PersonalRadarSession? = null,
    collectionId: String = "",
    startAt: Long = 0L,
) {
    if (songs.isEmpty()) return
    saveCollectionProgress()
    bumpPlaybackIntent()
    if (!radio) leaveRadio()
    if (radarSession == null || radio) leavePersonalRadar()
    else {
        personalRadarJob?.cancel()
        personalRadarAdvanceJob?.cancel()
        personalRadarRetryAt = 0L
    }
    phoneQueueOffset = -1
    clearPreload()
    partyRequesters.clear()
    partyRequesterClients.clear()
    ActiveQueue.replace(
        songs,
        index,
        radio,
        playMode == PlaybackMode.SHUFFLE,
        radarSession = radarSession,
        collectionContextId = collectionId,
    )
    syncSessionQueueState()
    playAt(index, restart = true, startAt = startAt)
}

internal fun MainActivity.playPersonalRadarImpl(
    plugin: Plugin,
    songs: List<Song>,
    startIndex: Int = 0,
    loadedPage: Int = 1,
    hasMore: Boolean = true,
    shuffle: Boolean = false,
) {
    if (songs.isEmpty()) return
    bumpPlaybackIntent()
    leaveRadio()
    val mode = if (shuffle) PlaybackMode.SHUFFLE else PlaybackMode.SEQUENTIAL
    playMode = mode
    getSharedPreferences("playback", Context.MODE_PRIVATE).edit { putString("mode", mode.id) }
    val resolvedIndex = if (shuffle && startIndex < 0) songs.indices.random() else startIndex.coerceIn(0, songs.lastIndex)
    val session = PersonalRadarSession(
        pluginId = plugin.id,
        revision = plugins.accountFeedSessionRevision(plugin),
        nextPage = (loadedPage + 1).coerceAtLeast(1),
        hasMore = hasMore,
        sourceName = plugin.displayName,
    )
    playQueue(songs, index = resolvedIndex, radio = false, radarSession = session)
    if (queue.size - queueIndex <= 3) ensurePersonalRadarTail()
}

internal fun MainActivity.playCollectionImpl(
    songs: List<Song>,
    shuffle: Boolean = false,
    startIndex: Int = 0,
    collectionId: String = "",
    resume: Boolean = false,
) {
    if (songs.isEmpty()) return
    if (resume && collectionId == ActiveQueue.collectionId) saveCollectionProgress()
    val progress = if (resume && !shuffle) collectionProgress.resolve(collectionId, songs) else null
    bumpPlaybackIntent()
    updatePreference("mode", (if (shuffle) PlaybackMode.SHUFFLE else PlaybackMode.SEQUENTIAL).id)
    val index = if (shuffle) songs.indices.random() else startIndex.coerceIn(0, songs.lastIndex)
    playQueue(songs, index = progress?.index ?: index, collectionId = collectionId, startAt = progress?.positionMs ?: 0L)
}

/* A single pick joins the listening context instead of replacing it: insert right after
   the current track and play it, so 上一首 is still what you were hearing. */
internal fun MainActivity.playSingleImpl(song: Song) {
    saveCollectionProgress()
    bumpPlaybackIntent()
    leaveRadio()
    leavePersonalRadar()
    ActiveQueue.setCollection("")
    if (queue.isEmpty()) { playQueue(listOf(song)); return }
    playAt(ActiveQueue.placeForImmediatePlayback(song))
}

internal fun MainActivity.ephemeralSourceOverride(original: Song? = queue.getOrNull(queueIndex)): Song? {
    val target = original ?: return null
    val activeSource = ActiveQueue.source?.takeIf { it.originalKey == target.key }?.song ?: return null
    if (activeSource.key == target.key || pinnedSources.isPinnedTo(target.key, activeSource.key)) return null
    return activeSource.takeIf { candidate ->
        plugins.state.value.plugins.any { it.id == candidate.pluginId && it.enabled }
    }
}

internal fun MainActivity.playAlternateSourceImpl(
    original: Song,
    candidateSong: Song,
    matchesRecording: Boolean = false,
    targetQueueIndex: Int = -1,
    preservePauseState: Boolean = false,
) {
    if (controller == null) {
        reportPlayback("播放器未连接")
        return
    }
    radioAdvanceJob?.cancel()
    val selectedSource = candidateSong.takeUnless { it.key == original.key }
    val exactRecording = selectedSource == null || sameRecording(original, candidateSong)
    if (selectedSource == null) {
        pinnedSources.unpin(original.key)
    }
    val activeIndex = when {
        targetQueueIndex in queue.indices && queue[targetQueueIndex].key == original.key -> targetQueueIndex
        queue.getOrNull(queueIndex)?.key == original.key -> queueIndex
        else -> -1
    }
    if (activeIndex < 0) bumpPlaybackIntent()
    if (activeIndex >= 0 && activeIndex == queueIndex) {
        val at = if (!exactRecording || playbackPhase == PlaybackPhase.Finished) 0L else trustedPosition()
        val shouldPlay = if (preservePauseState && exactRecording) {
            playing || playbackPhase == PlaybackPhase.Failed || playbackPhase == PlaybackPhase.Finished
        } else true
        playAt(
            queueIndex,
            openPlayer = playerOpen,
            autoplay = shouldPlay,
            startAt = at,
            sourceSong = selectedSource,
            restart = true,
            pinSource = exactRecording && selectedSource != null,
        )
        return
    }
    val target = when {
        activeIndex >= 0 -> activeIndex
        queue.isEmpty() -> {
            leaveRadio()
            phoneQueueOffset = -1
            clearPreload()
            ActiveQueue.replace(listOf(original), 0, false, playMode == PlaybackMode.SHUFFLE)
            0
        }
        else -> {
            leaveRadio()
            ActiveQueue.setCollection("")
            ActiveQueue.placeForImmediatePlayback(original)
        }
    }
    playAt(
        target,
        openPlayer = playerOpen || activeIndex < 0,
        autoplay = true,
        startAt = 0L,
        sourceSong = selectedSource,
        restart = true,
        pinSource = exactRecording && selectedSource != null,
    )
}

internal fun MainActivity.enqueueSongImpl(song: Song, next: Boolean, targetEntryId: String? = null) {
    saveCollectionProgress()
    val previousSize = queue.size
    if (!ActiveQueue.enqueue(song, next, targetEntryId = targetEntryId)) {
        status = if (targetEntryId != null && targetEntryId != ActiveQueue.entryIdAt(queueIndex)) {
            "播放列表已变化"
        } else "这首歌已是当前曲目"
        return
    }
    clearPreload()
    syncSessionQueueState()
    saveResume()
    val action = when {
        next -> "已设为下一首"
        queue.size == previousSize -> "已移到队尾"
        else -> "已添加到播放队列"
    }
    status = "$action：${song.title}"
}

internal fun MainActivity.removeQueueItemImpl(index: Int) {
    if (index !in queue.indices) return
    saveCollectionProgress()
    val removedEntryId = ActiveQueue.entryIdAt(index)
    clearPreload()
    val autoplay = controller?.playWhenReady == true
    val removingCurrent = index == queueIndex
    val radarCanContinue = ActiveQueue.personalRadar?.hasMore == true
    val removingRadarTail = removingCurrent && index == queue.lastIndex && playMode == PlaybackMode.SEQUENTIAL && !ActiveQueue.radio && radarCanContinue
    val stopAtTail = removingCurrent && index == queue.lastIndex && playMode == PlaybackMode.SEQUENTIAL && !ActiveQueue.radio && !radarCanContinue
    val following = if (removingCurrent && playMode == PlaybackMode.SHUFFLE && !ActiveQueue.radio && queue.size > 1)
        nextIndex(1) else null
    ActiveQueue.removeAt(index)
    if (phoneQueueOffset >= queue.size) {
        phoneQueueOffset = if (queue.isEmpty()) -1 else 0
    }
    if (removedEntryId != null) {
        partyRequesters.remove(removedEntryId)
        partyRequesterClients.remove(removedEntryId)
    }
    when {
        removingRadarTail && queue.isNotEmpty() -> {
            autoSkipToken++
            resolving?.cancel(); resolvePlayIntent.clear(); streamSwap?.cancel(); lyricJob?.cancel(); lyricToken++
            qualitySwap = null; qualitySwitching = ""
            recovery?.ready?.cancel(); recovery = null; recoveryMemory = null
            queueIndex = queue.lastIndex
            ActiveQueue.source = null
            resetStream(controller)
            val radar = ActiveQueue.personalRadar
            if (radar != null && personalRadarAdvanceJob?.isActive != true) {
                val tailIndexBeforeFetch = queueIndex
                val currentPluginId = radar.pluginId
                val currentRevision = radar.revision
                personalRadarAdvanceJob = lifecycleScope.launch {
                    reportPlayback("私人雷达 正在续曲…")
                    ensurePersonalRadarTail(force = true)?.join()
                    val active = ActiveQueue.personalRadar
                    if (active != null && active.pluginId == currentPluginId && active.revision == currentRevision &&
                        queue.lastIndex > tailIndexBeforeFetch
                    ) {
                        playAt((tailIndexBeforeFetch + 1).coerceIn(queue.indices), openPlayer = false, autoplay = autoplay)
                    } else {
                        playbackPhase = PlaybackPhase.Idle
                        reportPlayback("已停止，按播放从当前曲目继续")
                    }
                }
            }
        }
        queue.isEmpty() || stopAtTail -> {
            if (queue.isEmpty()) bumpPlaybackIntent()
            autoSkipToken++
            resolving?.cancel(); resolvePlayIntent.clear(); streamSwap?.cancel(); lyricJob?.cancel(); lyricToken++
            qualitySwap = null; qualitySwitching = ""
            recovery?.ready?.cancel(); recovery = null; recoveryMemory = null
            leaveRadio()
            leavePersonalRadar()
            queueIndex = queue.lastIndex
            ActiveQueue.source = null
            lyricSongKey = ""
            lyrics = emptyList(); lyricStatus = LyricStatus.Empty()
            positionMs = 0; durationMs = 0
            playbackPhase = PlaybackPhase.Idle
            playbackDetail = ""
            resetStream(controller)
            if (queue.isNotEmpty()) reportPlayback("已停止，按播放从当前曲目继续")
        }
        index < queueIndex -> queueIndex -= 1
        removingCurrent -> {
            queueIndex = following?.let { it - if (it > index) 1 else 0 } ?: index.coerceAtMost(queue.lastIndex)
            playAt(queueIndex, openPlayer = false, autoplay = autoplay)
        }
    }
    syncSessionQueueState()
    saveResume()
}

internal fun MainActivity.playAtImpl(
    index: Int, openPlayer: Boolean = true, autoplay: Boolean = true, startAt: Long = 0L,
    autoSkip: Boolean = false, sourceSong: Song? = null, restart: Boolean = false,
    pinSource: Boolean = false, allowAutoSkip: Boolean = true,
) {
    val song = queue.getOrNull(index) ?: return
    val player = controller ?: run { reportPlayback("播放器未连接"); return }
    if (allowAutoSkip) launchRetryUntil = 0L
    suppressLaunchAutoSkip = autoplay && !allowAutoSkip
    if (autoplay && activeMv != null) {
        activeMv = null
        activeMvSong = null
    }
    /* The loaded track needs no second pass: the audio is mid-phrase and its title is on
       screen, so re-picking the exact same queue slot keeps the audio running instead of
       starting over; if it already reached STATE_ENDED (e.g. 1-song queue in REPEAT_ALL /
       SHUFFLE), seek back to 0 and replay immediately. */
    if (sourceSong == null && !restart && !autoSkip && startAt <= 0L && song.key == loadedKey &&
        index == queueIndex && ActiveQueue.attempt.accepts(player.currentMediaItem?.mediaId)
    ) {
        val ended = playbackState == Player.STATE_ENDED || player.playbackState == Player.STATE_ENDED
        if (ended) {
            if (autoplay && player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM) &&
                player.isCurrentMediaItemSeekable
            ) {
                resolving?.cancel()
                resolvePlayIntent.clear()
                failedSongs.clear(); autoSkipToken++
                positionMs = 0L
                player.seekTo(0L)
                player.play()
                playbackState = player.playbackState
                playbackPhase = if (playbackState == Player.STATE_READY) PlaybackPhase.Ready else PlaybackPhase.Buffering
                saveReadyResume()
                if (openPlayer) playerOpen = true
                reportPlayback("正在播放：${song.title}")
                return
            }
        } else if (playbackPhase == PlaybackPhase.Ready) {
            resolving?.cancel()
            resolvePlayIntent.clear()
            failedSongs.clear(); autoSkipToken++
            if (openPlayer) playerOpen = true
            if (autoplay && !player.playWhenReady) player.play()
            reportPlayback(if (player.playWhenReady) "正在播放：${song.title}" else "已暂停：${song.title}")
            return
        }
    }
    ActiveQueue.collectionIndex(index)?.let { slot ->
        collectionProgress.record(ActiveQueue.collectionId, song.key, slot, startAt)
    }
    /* A manual pick starts a fresh pass; an automatic skip is part of the current one. */
    if (!autoSkip) { failedSongs.clear(); autoSkipToken++; autoSkipJob?.cancel(); autoSkipJob = null }
    val preloadedHit = preloadedNext?.takeIf {
        sourceSong == null && startAt <= 0L && !restart && it.queueIndex == index && it.song.key == song.key
    }
    if (openPlayer) playerOpen = true
    // Fast-path: if ExoPlayer already buffered the preloaded next item after the active track,
    // jump straight to it without resetting the player or wiping lyrics/cover.
    val preloadedIdx = if (preloadedHit != null && autoplay) player.indexOfMediaId(preloadedHit.item.mediaId) else -1
    if (preloadedHit != null && preloadedIdx > player.currentMediaItemIndex) {
        qualityNoticeJob?.cancel(); qualityNotice = ""
        recovery?.ready?.cancel(); recovery = null; recoveryMemory = null
        resolving?.cancel(); resolvePlayIntent.clear(); streamSwap?.cancel()
        qualitySwap = null; qualitySwitching = ""
        // Clear preloadedNext before seekTo so a synchronous onMediaItemTransition(REASON_SEEK)
        // never adopts the same preloaded track twice alongside the explicit call below.
        preloadedNext = null
        player.seekTo(preloadedIdx, 0L)
        if (!player.playWhenReady) player.play()
        adoptPreloadedTransition(preloadedHit, player.duration.coerceAtLeast(0L), expectedQueueIndex = index)
        return
    }
    val activePlugins = plugins.state.value.plugins
    val pinnedSong = if (sourceSong == null && song.pluginId != "local") {
        pinnedSources.resolve(song, activePlugins)
    } else null
    val usingPinned = pinnedSong != null
    val streamSong = sourceSong ?: pinnedSong ?: song
    val pinEligible = pinSource && streamSong.key != song.key
    val previousStreamSong = playbackSong()
    val sameOriginalTrack = (song.key == loadedKey && loadedKey.isNotEmpty()) ||
        (index == queueIndex && lyrics.isNotEmpty() &&
            (lyricSongKey == song.key || (previousStreamSong != null && lyricSongKey == previousStreamSong.key)))
    val sourceChanged = previousStreamSong != null && previousStreamSong.key != streamSong.key
    val exactSameRecording = sameOriginalTrack && sourceChanged &&
        (streamSong.key == song.key || sameRecording(song, streamSong)) &&
        (previousStreamSong.key == song.key || sameRecording(song, previousStreamSong))
    val preserveBetterLyrics = exactSameRecording &&
        lyricQualityRank(lyrics, status = lyricStatus).tier > LyricQualityTier.EMPTY
    seekHold.clear()
    streamFormat = ""
    audioFormatSnapshot = null
    qualityNoticeJob?.cancel(); qualityNotice = ""
    playingQuality = ""
    playingRequestedTier = ""
    recovery?.ready?.cancel()
    recovery = null
    recoveryMemory = null
    ActiveQueue.source = if (streamSong.key != song.key) {
        PlayingSource(song.key, streamSong, pinEligible = pinEligible)
    } else null
    resolving?.cancel()
    resolvePlayIntent.clear()
    streamSwap?.cancel()
    remintKey = ""
    lyricJob?.cancel()
    lyricToken++
    qualitySwap = null
    qualitySwitching = ""
    playbackDetail = ""
    playbackSuppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_NONE
    playbackPhase = PlaybackPhase.Resolving
    resetStream(player)
    stallWatchdog.reset(song.key, clearRetries = true)
    if (preloadedHit?.lyricResolved != true && !preserveBetterLyrics) {
        lyricSongKey = ""
        lyrics = emptyList()
        lyricStatus = LyricStatus.Loading
    }
    queueIndex = index
    /* The lyric clock starts at this song's zero; the previous song's tail must not be
       what the first lyric frames are measured against. */
    positionMs = startAt.coerceAtLeast(0L)
    durationMs = (song.durationSeconds * 1000).toLong().coerceAtLeast(0L)
    if (!preserveBetterLyrics) {
        /* 校准跟着实际取流的歌曲走，与 PrismPlaybackHosts 保存口径 playbackSong().key 一致。 */
        lyricCalibrationMs = LyricCalibration.load(this, (preloadedHit?.streamSong ?: streamSong).key)
    }
    if (preloadedHit != null) {
        playingQuality = preloadedHit.quality
        playingRequestedTier = preloadedHit.requestedTier.ifBlank { preloadedHit.quality }
        installStream(player, audioMediaItem(song, preloadedHit.source, preloadedHit.quality, preloadedHit.streamSong), 0L, songKey = song.key)
        player.prepare()
        loadedKey = song.key
        if (autoplay && activeMv == null) {
            player.play()
            reportPlayback("正在播放：${song.title}")
        } else reportPlayback("已暂停：${song.title}")
        ActiveQueue.source = PlayingSource(song.key, preloadedHit.streamSong)
        applyPreloadedLyrics(preloadedHit)
        return
    }
    if (song.pluginId == "local") {
        try {
            val uri = Uri.parse(song.displayData.optString("uri"))
            require(uri.scheme == "content") { "本地文件地址无效" }
            val metadata = songMediaMetadata(song)
            installStream(player, MediaItem.Builder().setUri(uri).setMediaMetadata(metadata).build(), positionMs, songKey = song.key)
            player.prepare()
            loadedKey = song.key
            if (autoplay && activeMv == null) player.play()
            val hasEmbeddedLyric = song.hasEmbeddedLyric
            if (hasEmbeddedLyric || lyricPluginSearch || enabledExternalLyricSources().isNotEmpty()) {
                loadLyrics(null, song)
            } else {
                lyricSongKey = song.key
                lyricStatus = LyricStatus.Empty("本地文件暂无歌词", local = true)
            }
            reportPlayback(when {
                !autoplay -> "上次听到 ${clock(startAt)}，按播放继续"
                song.displayData.optBoolean("persisted") -> "正在播放：${song.title}"
                else -> "正在播放；文件授权未能长期保存"
            })
        } catch (e: Exception) {
            advanceAfterFailure(song, e.message ?: "本地文件无法读取", autoplay)
        }
        return
    }
    if (autoSourceFallback && autoplay) {
        if (player.playWhenReady) player.pause()
        loadedKey = ""
        positionMs = startAt
        durationMs = (song.durationSeconds * 1000).toLong().coerceAtLeast(0L)
        val ephemeralAudition = sourceSong != null && !pinSource && streamSong.key != song.key
        val sources = SourceRecovery(
            plugins = plugins,
            original = song,
            primary = streamSong,
            preferred = tierFor(streamSong),
            allowCrossSource = !ephemeralAudition,
            fallbackToOriginal = usingPinned,
            pinnedCounts = pinnedSources.pluginCounts(),
            searchLatencies = searchSession.latenciesSnapshot(),
            onPrimaryExhausted = {
                if (usingPinned && !networkDisconnected()) pinnedSources.unpin(song.key)
            },
        )
        val canPin = (sourceSong == null || pinSource) && !ephemeralAudition
        val pass = PlaybackRecovery(
            sources,
            autoplay = true,
            pinOnReady = canPin,
            preserveBetterLyrics = preserveBetterLyrics,
        ) {
            if (suppressLaunchAutoSkip && (sources.primaryNetworkFailure || networkDisconnected()) &&
                waitForLaunchNetwork(song, startAt)) return@PlaybackRecovery
            advanceAfterFailure(song, sources.terminalFailureMessage(if (ephemeralAudition) "所选音源暂不可播放" else "未找到可播放的同版本"), autoplay && !ephemeralAudition)
        }
        recovery = pass
        continueRecovery(pass, startAt)
        return
    }
    val plugin = activePlugins.firstOrNull { it.id == streamSong.pluginId && (it.enabled || !usingPinned) }
    if (plugin == null) {
        if (usingPinned) {
            pinnedSources.unpin(song.key)
            playAt(index, openPlayer = false, autoplay = autoplay, startAt = startAt, autoSkip = autoSkip, restart = true, allowAutoSkip = allowAutoSkip)
            return
        }
        advanceAfterFailure(song, "所需音源已删除", autoplay)
        return
    }
    /* Resolving can take a second or longer. Leaving the previous track audible under the
       new title made the player look like it was playing the song you just picked. */
    if (autoplay && player.playWhenReady) player.pause()
    val entryId = ActiveQueue.entryIdAt(index) ?: return
    val resolveToken = resolvePlayIntent.begin(autoplay)
    resolving = lifecycleScope.launch {
        reportPlayback("正在解析：${song.title}")
        try {
            val blockedTiers = unsupportedTiers[streamSong.key].orEmpty()
            val allAttempts = recoveryQualities(qualityOptions(plugin, streamSong), tierFor(streamSong))
            val attempts = allAttempts.filterNot { it in blockedTiers }.ifEmpty { allAttempts }
            var resolved: JSONObject? = null
            var lastError: Exception? = null
            var resolvedTier = ""
            var protectionFailure: String? = null
            val unsupported = mutableSetOf<String>()
            for (tier in attempts) {
                var failure: Exception? = null
                val candidate = try {
                    val response = withTimeoutOrNull(SourceRecovery.PRIMARY_RESOLVE_MS) {
                        plugins.mediaSourceResult(plugin, streamSong, tier)
                    } ?: throw java.net.SocketTimeoutException("获取播放地址超时")
                    response.source
                } catch (e: kotlinx.coroutines.CancellationException) {
                    if (!currentCoroutineContext().isActive) throw e
                    failure = e
                    lastError = e
                    null
                } catch (e: Exception) {
                    if (e is UnsupportedAudioEncryptionException || e is QmcDecryptionException) protectionFailure = e.message
                    if (e is PluginInvalidatedException || e.message?.contains("不支持的模块") == true) throw e
                    failure = e
                    lastError = e
                    null
                }
                val candidateUri = Uri.parse(candidate?.optString("url") ?: "")
                if (candidateUri.scheme in listOf("http", "https") && !candidateUri.host.isNullOrBlank()) {
                    resolved = candidate
                    resolvedTier = tier
                    break
                }
                /* A thrown error may be one bad moment on the network; an answer with no URL
                   is the plugin saying it does not serve this tier. */
                if (failure == null) unsupported += tier
            }
            if (ActiveQueue.entryIdAt(queueIndex) != entryId) return@launch
            val result = resolved ?: throw IllegalStateException(protectionFailure?.let { "$it；其余音质未能播放" } ?: lastError?.message ?: "插件未返回有效播放地址", lastError)
            val actualTier = result.optString("quality").ifBlank { resolvedTier }
            val wantPlay = resolvePlayIntent.consume(resolveToken, fallback = autoplay) && activeMv == null
            playingQuality = actualTier
            playingRequestedTier = resolvedTier
            if (unsupported.isNotEmpty()) unsupportedTiers[streamSong.key] = unsupportedTiers[streamSong.key].orEmpty() + unsupported
            installStream(player, audioMediaItem(song, result, actualTier, streamSong), positionMs, songKey = song.key)
            player.prepare()
            loadedKey = song.key
            if (wantPlay) {
                player.play()
                reportPlayback(when {
                    protectionFailure != null -> "$protectionFailure；已回退至${audioQualityLabel(actualTier)}：${song.title}"
                    attempts.firstOrNull() != resolvedTier || actualTier != resolvedTier -> "正在播放：${song.title} · 已回退至 ${audioQualityLabel(actualTier)}"
                    else -> "正在播放：${song.title}"
                })
            } else {
                if (player.playWhenReady) player.pause()
                reportPlayback(if (autoplay) "已暂停：${song.title}" else "上次听到 ${clock(startAt)}，按播放继续")
            }
            ActiveQueue.source = PlayingSource(song.key, streamSong, pinEligible = pinEligible)
            loadLyrics(plugin, streamSong, keepExistingIfBetter = preserveBetterLyrics)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException && !currentCoroutineContext().isActive) throw e
            if (ActiveQueue.entryIdAt(queueIndex) != entryId) return@launch
            val wantPlay = resolvePlayIntent.consume(resolveToken, fallback = autoplay)
            val temporary = e.isTemporaryNetworkFailure() || networkDisconnected()
            if (temporary && wantPlay && suppressLaunchAutoSkip && waitForLaunchNetwork(song, positionMs)) return@launch
            if (usingPinned) {
                if (!temporary) pinnedSources.unpin(song.key)
                ActiveQueue.source = null
                playAt(
                    queueIndex, openPlayer = false, autoplay = wantPlay, startAt = positionMs, autoSkip = autoSkip,
                    restart = true, sourceSong = song, allowAutoSkip = allowAutoSkip,
                )
                return@launch
            }
            advanceAfterFailure(song, e.message ?: "插件没有返回播放地址", wantPlay)
        } finally {
            resolvePlayIntent.clear(resolveToken)
        }
    }
}

internal fun MainActivity.playbackSongImpl(): Song? {
    val song = queue.getOrNull(queueIndex) ?: return null
    return ActiveQueue.source?.takeIf { it.originalKey == song.key }?.song ?: song
}

/* Failures and fallback results use the menu's fixed header slot for four seconds. */
internal fun MainActivity.qualityFailureImpl(message: String) {
    qualityNoticeJob?.cancel()
    qualityNotice = message
    qualityNoticeJob = lifecycleScope.launch {
        delay(4_000)
        qualityNotice = ""
    }
}

// Keep the old stream until a candidate is resolved; commit its tier only after READY.
internal fun MainActivity.switchQualityImpl(tier: String) {
    val song = queue.getOrNull(queueIndex) ?: return
    val player = controller ?: return
    val streamSong = playbackSong() ?: song
    if (song.pluginId == "local" || tier.isBlank()) return
    /* 上一档还在取流时不接第二次：连按只会把上一个请求取消掉，界面看着像没反应。 */
    if (qualitySwitching.isNotBlank()) return
    if (resolving?.isActive == true) { qualityFailure("请等待当前曲目加载完成"); return }
    if (tier == playingQuality.ifBlank { tierFor(streamSong) } && player.playerError == null && player.playbackState != Player.STATE_IDLE) return
    val plugin = plugins.state.value.plugins.firstOrNull { it.id == streamSong.pluginId } ?: return
    val previousItem = ActiveQueue.attempt.item ?: return
    val previousQuality = playingQuality.ifBlank { tierFor(streamSong) }
    val previousRequestedTier = playingRequestedTier.ifBlank { previousQuality }
    val pass = QualitySwitch(song.key, trustedPosition(player))
    streamSwap?.cancel()
    qualitySwap = pass
    playbackPhase = PlaybackPhase.Switching
    qualitySwitching = tier
    qualityNoticeJob?.cancel()
    qualityNotice = ""
    streamSwap = lifecycleScope.launch {
        val startedAt = android.os.SystemClock.elapsedRealtime()
        var protectionFailure: String? = null
        fun current() = qualitySwap === pass && queue.getOrNull(queueIndex)?.key == pass.songKey
        try {
            val accepted = withTimeoutOrNull(SourceRecovery.BUDGET_MS) {
                for (attempt in qualityAttempts(qualityOptions(plugin, streamSong), tier)) {
                    if (!current()) return@withTimeoutOrNull null
                    qualitySwitching = attempt
                    var answered = false
                    val source = try {
                        withTimeoutOrNull(12_000) {
                            plugins.mediaSource(plugin, streamSong, attempt, refresh = true).also { answered = true }
                        }
                    } catch (e: UnsupportedAudioEncryptionException) {
                        protectionFailure = e.message
                        reportPlayback("$protectionFailure，正在尝试其他音质…")
                        null
                    } catch (e: QmcDecryptionException) {
                        protectionFailure = e.message
                        reportPlayback("$protectionFailure，正在尝试其他音质…")
                        null
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                      catch (e: Exception) {
                        android.util.Log.w("PrismQuality", "Resolve $attempt failed: ${e.javaClass.simpleName}")
                        null
                    }
                    val uri = Uri.parse(source?.optString("url").orEmpty())
                    if (source == null || uri.scheme !in listOf("http", "https") || uri.host.isNullOrBlank() || uri.userInfo != null) {
                        if (answered) unsupportedTiers[streamSong.key] = unsupportedTiers[streamSong.key].orEmpty() + attempt
                        continue
                    }
                    if (!current()) return@withTimeoutOrNull null
                    if (!pass.replaced) {
                        // The old song kept advancing while its replacement was resolving.
                        pass.position = trustedPosition(player)
                        recovery?.ready?.cancel(); recovery = null; recoveryMemory = null
                        pass.replaced = true
                    }
                    val ready = CompletableDeferred<Long>()
                    pass.ready = ready
                    var prepared = false
                    try {
                        loadedKey = ""
                        pass.mediaId = installStream(player, audioMediaItem(song, source, attempt, streamSong), pass.position)
                        // prepare retains the latest play/pause intent, including presses during the swap.
                        player.prepare()
                        prepared = withTimeoutOrNull(SourceRecovery.PREPARE_MS) { ready.await(); true } == true
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                      catch (e: Exception) {
                        val protMsg = generateSequence(e as Throwable) { it.cause }.take(8).filterIsInstance<QmcDecryptionException>().firstOrNull()?.message
                            ?: drmErrorMessageOrNull(e)
                        if (protMsg != null) {
                            protectionFailure = protMsg
                            unsupportedTiers[streamSong.key] = unsupportedTiers[streamSong.key].orEmpty() + attempt
                        }
                        android.util.Log.w("PrismQuality", "Prepare $attempt failed: ${(e as? PlaybackException ?: e.cause as? PlaybackException)?.errorCode ?: e.javaClass.simpleName}")
                    } finally { if (pass.ready === ready) pass.ready = null }
                    if (!current()) return@withTimeoutOrNull null
                    if (prepared) return@withTimeoutOrNull attempt to source
                    android.util.Log.w("PrismQuality", "Rejected $attempt; trying lower tier")
                    resetStream(player, pause = false); positionMs = pass.position
                }
                null
            }
            if (!current()) return@launch
            if (accepted == null) {
                if (pass.replaced) {
                    // Every lower tier failed or timed out: return to the last working stream.
                    playbackPhase = PlaybackPhase.Buffering
                    installStream(player, previousItem, pass.position)
                    player.prepare()
                    loadedKey = song.key; positionMs = pass.position
                }
                playingQuality = previousQuality
                playingRequestedTier = previousRequestedTier
                val message = protectionFailure?.let { "$it；已保留${audioQualityLabel(previousQuality)}" } ?: "${audioQualityLabel(tier)}暂不可用，已保留${audioQualityLabel(previousQuality)}"
                qualityFailure(message); reportPlayback(message)
                return@launch
            }
            val (resolvedTier, source) = accepted
            val actual = source.optString("quality").ifBlank { resolvedTier }
            playingQuality = actual
            playingRequestedTier = resolvedTier
            recoveryMemory = null
            if (actual != resolvedTier) unsupportedTiers[streamSong.key] = unsupportedTiers[streamSong.key].orEmpty() + resolvedTier
            songTier[song.key] = actual
            songTier[streamSong.key] = actual
            loadedKey = song.key; positionMs = pass.position
            playbackPhase = PlaybackPhase.Ready
            if (playbackActive) onAttemptActive(true)
            ActiveQueue.source = PlayingSource(song.key, streamSong)
            failedSongs.clear()
            val message = when {
                protectionFailure != null -> "$protectionFailure；已回退至${audioQualityLabel(actual)}"
                actual == tier -> "已切换至${audioQualityLabel(actual)}"
                else -> "${audioQualityLabel(tier)}暂不可用，已回退至${audioQualityLabel(actual)}"
            }
            if (actual != tier || protectionFailure != null) qualityFailure(message)
            reportPlayback(message)
            android.util.Log.i("PrismQuality", "Requested $tier, accepted $actual in ${android.os.SystemClock.elapsedRealtime() - startedAt} ms")
        } finally {
            if (qualitySwap === pass) {
                qualitySwap = null; qualitySwitching = ""
                if (!pass.replaced && playbackPhase == PlaybackPhase.Switching) {
                    playbackPhase = if (playbackState == Player.STATE_BUFFERING) PlaybackPhase.Buffering else PlaybackPhase.Ready
                }
                if (queue.getOrNull(queueIndex)?.key == song.key) finishCurrentTrack()
            }
        }
    }
}

internal fun MainActivity.setAutoSourceFallbackImpl(enabled: Boolean, persist: Boolean = true) {
    autoSourceFallback = enabled
    if (persist) getSharedPreferences("playback", Context.MODE_PRIVATE).edit().putBoolean(SourceRecovery.PREFERENCE, enabled).apply()
    if (!enabled && recovery?.sources?.allowCrossSource == true) {
        val pending = recovery?.takeIf { resolving?.isActive == true }
        recovery?.ready?.cancel()
        recovery = null
        recoveryMemory = null
        if (pending != null) {
            resolving?.cancel()
            resolvePlayIntent.clear()
            playAt(queueIndex, openPlayer = false, autoplay = pending.autoplay, startAt = pending.position)
        }
    }
}

internal fun MainActivity.effectivePlayIntentImpl(): Boolean {
    if (resolving?.isActive == true) {
        recovery?.let { return it.autoplay }
        pendingResolvePlayIntent?.let { return it }
    }
    return playing && playbackState != Player.STATE_ENDED
}

internal fun MainActivity.updatePendingResolveIntent(wantPlay: Boolean): Boolean {
    if (resolving?.isActive != true) return false
    val pass = recovery
    if (pass != null) {
        if (!wantPlay) {
            pauseRecoveryIfPending()
        } else if (!pass.autoplay) {
            pass.autoplay = true
            reportPlayback(playbackPhase.message.ifBlank { "正在切换音源…" })
        }
        saveResumeIfActive()
        return true
    }
    if (!resolvePlayIntent.active) return false
    if (!wantPlay && playbackPhase == PlaybackPhase.WaitingForNetwork) {
        resolving?.cancel()
        resolvePlayIntent.clear()
        launchRetryUntil = 0L
        suppressLaunchAutoSkip = false
        playbackPhase = PlaybackPhase.Idle
        controller?.pause()
        reportPlayback("已暂停")
        saveResumeIfActive()
        return true
    }
    resolvePlayIntent.setIntent(wantPlay)
    val title = queue.getOrNull(queueIndex)?.title.orEmpty()
    if (!wantPlay) {
        controller?.pause()
        reportPlayback(if (title.isNotBlank()) "已暂停：$title" else "已暂停")
    } else {
        reportPlayback(if (title.isNotBlank()) "正在解析：$title" else playbackPhase.message)
    }
    saveResumeIfActive()
    return true
}

internal fun MainActivity.pauseRecoveryIfPendingImpl(): Boolean {
    val pass = recovery?.takeIf { resolving?.isActive == true } ?: return false
    recovery = null
    recoveryMemory = null
    pass.ready?.cancel(); resolving?.cancel(); resolvePlayIntent.clear()
    resetStream(controller)
    playbackPhase = PlaybackPhase.Idle
    positionMs = pass.position
    reportPlayback("已暂停：${pass.sources.original.title}")
    return true
}

internal fun MainActivity.cancelPendingAutoSkipImpl(reportPaused: Boolean = false): Boolean {
    val active = autoSkipJob?.isActive == true
    autoSkipJob?.cancel()
    autoSkipJob = null
    if (!active) return false
    autoSkipToken++
    failedSongs.clear()
    if (playbackPhase == PlaybackPhase.Switching && streamSwap?.isActive != true) {
        playbackPhase = PlaybackPhase.Idle
    }
    if (reportPaused) {
        // A failed stream can still have playWhenReady set when the user cancels the skip.
        controller?.pause()
        playing = false
        saveResumeIfActive()
        val title = queue.getOrNull(queueIndex)?.title.orEmpty()
        reportPlayback(if (title.isNotBlank()) "已暂停：$title" else "已暂停")
    }
    return true
}

internal fun MainActivity.cancelStreamSwapImpl() {
    val activeSwap = qualitySwap
    val swapWasActive = streamSwap?.isActive == true
    streamSwap?.cancel()
    streamSwap = null
    qualitySwap = null
    qualitySwitching = ""
    cancelPendingAutoSkipImpl(reportPaused = false)
    if (playbackPhase == PlaybackPhase.Switching && (swapWasActive || activeSwap != null)) {
        val player = controller
        if (activeSwap?.replaced == true || player?.currentMediaItem == null || playbackState == Player.STATE_IDLE) {
            resetStream(player)
            playbackPhase = PlaybackPhase.Idle
        } else {
            playbackPhase = if (playbackState == Player.STATE_BUFFERING) PlaybackPhase.Buffering else PlaybackPhase.Ready
        }
    }
}

internal fun MainActivity.pausePlaybackImpl() {
    if (cancelPendingAutoSkipImpl(reportPaused = true)) return
    if (updatePendingResolveIntent(false)) return
    if (pauseRecoveryIfPending()) return
    controller?.pause()
}

internal fun MainActivity.togglePlaybackImpl() {
    if (cancelPendingAutoSkipImpl(reportPaused = true)) return
    if (resolving?.isActive == true) {
        val currentIntent = recovery?.autoplay ?: pendingResolvePlayIntent
        if (currentIntent != null && updatePendingResolveIntent(!currentIntent)) return
    }
    if (pauseRecoveryIfPending()) return
    val player = controller ?: run { resumePlayback(); return }
    if (playbackPhase == PlaybackPhase.Finished || playbackPhase == PlaybackPhase.Failed ||
        playbackState == Player.STATE_ENDED || !player.playWhenReady
    ) {
        resumePlayback()
    } else player.pause()
}

internal fun MainActivity.resumePlaybackImpl() {
    if (updatePendingResolveIntent(true)) return
    if (playbackPhase == PlaybackPhase.Failed) launchRetryUntil = 0L
    val player = controller ?: run {
        if (playbackPhase == PlaybackPhase.Failed) {
            playbackPhase = PlaybackPhase.Connecting
            connect(retryPlayback = true)
        }
        return
    }
    if (resolving?.isActive == true ||
        (playbackPhase == PlaybackPhase.Switching && (streamSwap?.isActive == true || autoSkipJob?.isActive == true))
    ) return
    if (queue.isEmpty()) return
    when {
        playbackPhase == PlaybackPhase.Failed ->
            playAt(queueIndex, openPlayer = false, startAt = positionMs, sourceSong = ephemeralSourceOverride(),
                restart = true, allowAutoSkip = false)
        playbackPhase == PlaybackPhase.Finished || playbackState == Player.STATE_ENDED ->
            playAt(queueIndex, openPlayer = false, sourceSong = ephemeralSourceOverride())
        !ActiveQueue.attempt.accepts(player.currentMediaItem?.mediaId) ||
            playbackState == Player.STATE_IDLE ->
            playAt(queueIndex, openPlayer = false, startAt = positionMs, sourceSong = ephemeralSourceOverride())
        else -> player.play()
    }
}

internal fun MainActivity.seekPlaybackImpl(target: Long, player: Player? = controller) {
    if (!streamSeekable && playbackPhase == PlaybackPhase.Ready) return
    val at = target.coerceAtLeast(0L)
    if (playbackPhase == PlaybackPhase.Finished || playbackPhase == PlaybackPhase.Failed) return
    val activePlayer = player?.takeIf { ActiveQueue.attempt.accepts(it.currentMediaItem?.mediaId) }
    val origin = activePlayer?.currentPosition?.coerceAtLeast(0L) ?: positionMs
    positionMs = at
    stallWatchdog.onSeek(at, android.os.SystemClock.elapsedRealtime())
    if (resumePending >= 0) resumePending = at
    qualitySwap?.position = at
    recovery?.takeIf { resolving?.isActive == true }?.position = at
    if (activePlayer != null) {
        seekHold.begin(at, origin)
        activePlayer.seekTo(at)
    } else {
        seekHold.clear()
    }
    seekRevision++
}

internal fun MainActivity.stepImpl(direction: Int) {
    if (queue.isEmpty()) return
    if (ActiveQueue.radio) {
        if (direction < 0) {
            if (queueIndex <= 0) {
                reportPlayback("已是第一首曲目")
                return
            }
            playAt(queueIndex - 1, openPlayer = false)
            return
        }
        if (queueIndex < queue.lastIndex) { playAt(queueIndex + 1, openPlayer = false); return }
        if (radioAdvanceJob?.isActive == true) return
        val current = queue.getOrNull(queueIndex)?.key
        radioAdvanceJob = lifecycleScope.launch {
            reportPlayback("极光电台 正在续曲…")
            ensureRadioTail(force = true)?.join()
            if (ActiveQueue.radio && queue.getOrNull(queueIndex)?.key == current) {
                if (queueIndex < queue.lastIndex) playAt(queueIndex + 1, openPlayer = false)
                else reportPlayback("电台暂时没有更多曲目，请稍后重试或换一批")
            }
        }
        return
    }
    val radar = ActiveQueue.personalRadar
    if (radar != null && direction > 0) {
        val atTail = if (playMode == PlaybackMode.SHUFFLE) {
            val order = playbackIndices()
            val pos = order.indexOf(queueIndex)
            pos < 0 || pos >= order.lastIndex
        } else {
            queueIndex >= queue.lastIndex
        }
        if (atTail && radar.hasMore) {
            if (personalRadarAdvanceJob?.isActive == true) return
            val currentKey = queue.getOrNull(queueIndex)?.key
            val currentPluginId = radar.pluginId
            val currentRevision = radar.revision
            personalRadarAdvanceJob = lifecycleScope.launch {
                reportPlayback("私人雷达 正在续曲…")
                ensurePersonalRadarTail(force = true)?.join()
                val active = ActiveQueue.personalRadar
                if (active != null && active.pluginId == currentPluginId && active.revision == currentRevision &&
                    queue.getOrNull(queueIndex)?.key == currentKey
                ) {
                    val next = if (playMode == PlaybackMode.SHUFFLE) {
                        val order = playbackIndices()
                        val pos = order.indexOf(queueIndex)
                        order.getOrNull(pos + 1)
                    } else {
                        (queueIndex + 1).takeIf { it in queue.indices }
                    }
                    if (next != null) {
                        playAt(next, openPlayer = false)
                    } else {
                        reportPlayback("私人雷达暂时没有更多曲目，请稍后重试")
                    }
                }
            }
            return
        }
    }
    if (queue.size <= 1) {
        reportPlayback("当前队列仅有一首曲目")
        return
    }
    playAt(nextIndex(direction), openPlayer = false)
}

internal fun MainActivity.playbackIndicesImpl(): List<Int> =
    if (playMode == PlaybackMode.SHUFFLE && !ActiveQueue.radio) ActiveQueue.order.indices else queue.indices.toList()

internal fun MainActivity.nextPlaybackPosition(order: List<Int>, cursor: Int = order.indexOf(queueIndex)): Int? =
    nextQueuePosition(cursor, order.size, playMode.id, ActiveQueue.radio, ActiveQueue.personalRadar?.hasMore == true)

internal fun MainActivity.queuePlacementIndex(order: List<Int>, next: Boolean): Int? {
    if (!next) return order.lastOrNull()
    val cursor = order.indexOf(queueIndex)
    // Single-track repeat has no automatic successor, but the next slot may already be occupied.
    return order.getOrNull(nextPlaybackPosition(order, cursor) ?: (cursor + 1))
}

internal fun MainActivity.nextIndexImpl(direction: Int): Int {
    val order = playbackIndices()
    val current = order.indexOf(queueIndex).coerceAtLeast(0)
    return order[(current + direction + order.size) % order.size]
}

internal fun MainActivity.readPlaybackModeImpl(): PlaybackMode =
    AppPreferences.readPlaybackMode(this, persistNormalized = true)
