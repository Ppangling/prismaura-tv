@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package tv.prism

import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import tv.prism.catalog.Discovery
import tv.prism.diagnostics.DiagnosticEventCategory
import tv.prism.diagnostics.RuntimeDiagnostics
import tv.prism.library.Song
import tv.prism.lyrics.LyricCalibration
import tv.prism.lyrics.LyricStatus
import tv.prism.playback.ActiveQueue
import tv.prism.playback.alternateSongSources
import tv.prism.playback.isTemporaryNetworkFailure
import tv.prism.playback.PlaybackMode
import tv.prism.playback.PlaybackPhase
import tv.prism.playback.PlayingSource
import tv.prism.playback.QmcDecryptionException
import tv.prism.playback.SourceRecovery
import tv.prism.playback.StallAction
import tv.prism.playback.audioMediaItem
import tv.prism.playback.audioQualityLabel
import tv.prism.playback.drmErrorMessageOrNull
import tv.prism.playback.likelyPreviewClip
import tv.prism.playback.qualityAttempts
import tv.prism.playback.qualityOptions
import tv.prism.playback.recoveryDurationAccepted
import tv.prism.playback.sameRecording
import tv.prism.sources.Plugin
import tv.prism.sources.CLOCK_SKEW_SSL_MESSAGE
import tv.prism.sources.clockSkewSslMessageOrNull

// Search results already carry their full data. A replacement from the library may
// need IO, so recheck the active attempt after loading it before persisting the pin.
private fun MainActivity.pinReadySource(originalKey: String, replacement: Song) {
    if (replacement.ref == null) return pinnedSources.pin(originalKey, replacement)
    val attempt = ActiveQueue.attempt.item?.mediaId ?: return
    lifecycleScope.launch {
        val data = try {
            replacement.loadData()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            return@launch
        }
        val active = ActiveQueue.source
        if (ActiveQueue.attempt.accepts(attempt) && active?.originalKey == originalKey && active.song === replacement) {
            pinnedSources.pin(originalKey, replacement.copy(data))
        }
    }
}

internal fun Player.indexOfMediaId(mediaId: String?): Int {
    if (mediaId.isNullOrBlank()) return -1
    for (i in 0 until mediaItemCount) {
        if (getMediaItemAt(i).mediaId == mediaId) return i
    }
    return -1
}

internal fun MainActivity.prunePlayedPrefixIfSynced(player: Player) {
    val activeId = ActiveQueue.attempt.item?.mediaId ?: return
    if (player.currentMediaItem?.mediaId != activeId) return
    val activeIdx = player.indexOfMediaId(activeId)
    if (activeIdx > 0) {
        runCatching { player.removeMediaItems(0, activeIdx) }
    }
}

internal fun MainActivity.installStream(
    player: Player,
    source: MediaItem,
    at: Long,
    songKey: String = loadedKey.ifBlank { queue.getOrNull(queueIndex)?.key.orEmpty() },
    streamSong: Song? = playbackSong(),
): String {
    clearPreload(player)
    seekHold.clear()
    pauseListening()
    val item = ActiveQueue.attempt.begin(source)
    playbackState = Player.STATE_BUFFERING
    playbackActive = false
    val live = streamSong?.hasLiveDuration == true
    positionMs = if (live) 0L else at
    stallWatchdog.reset(songKey, item.mediaId, clearRetries = false)
    if (playbackPhase != PlaybackPhase.Switching) playbackPhase = PlaybackPhase.Buffering
    if (live) player.setMediaItem(item) else player.setMediaItem(item, at)
    return item.mediaId
}

internal fun MainActivity.resetStreamImpl(player: Player?, pause: Boolean = true) {
    clearPreload(player)
    seekHold.clear()
    pauseListening(finished = queue.isEmpty())
    ActiveQueue.attempt.clear()
    playbackDetail = ""
    playbackState = Player.STATE_IDLE
    playbackActive = false
    playbackSuppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_NONE
    stallWatchdog.reset(clearRetries = true)
    loadedKey = ""
    if (pause) player?.pause()
    player?.stop()
    player?.clearMediaItems()
}

internal fun MainActivity.trustedPositionImpl(player: Player? = controller): Long {
    if (timelineDurationMs < 0) return 0L
    val p = player ?: return positionMs
    if (resumePending >= 0 || playbackPhase.holdControls ||
        !ActiveQueue.attempt.accepts(p.currentMediaItem?.mediaId) ||
        (playbackState != Player.STATE_READY && playbackState != Player.STATE_ENDED) ||
        (p.playbackState != Player.STATE_READY && p.playbackState != Player.STATE_ENDED) ||
        qualitySwap?.replaced == true || recovery?.ready != null) return positionMs
    return seekHold.resolve(p.currentPosition.coerceAtLeast(0L))
}

private val rejectedStreamCodes = setOf("403", "404", "410")

internal fun MainActivity.onAttemptEventImpl(data: Bundle) {
    if (!ActiveQueue.isActiveHost(hostId)) return
    val id = data.getString("mediaId") ?: return
    if (data.getBoolean("autoTransition")) {
        val pre = preloadedNext
        if (pre != null && pre.item.mediaId == id) {
            adoptPreloadedTransition(pre, data.getLong("duration").coerceAtLeast(0L))
        }
        return
    }
    if (!ActiveQueue.attempt.accepts(id)) {
        // If the background preloaded next track failed before transition, silently drop it
        // so the current track stays undisturbed and normal playAt runs on end.
        val pre = preloadedNext
        if (data.getBundle("error") != null && pre != null && pre.item.mediaId == id) {
            if (data.getString("httpCode") in rejectedStreamCodes) {
                plugins.evictMediaSourceCacheAsync(pre.streamSong, pre.requestedTier, pre.source.getString("url"))
            }
            clearPreload()
        }
        return
    }
    data.getBundle("error")?.let {
        val code = data.getString("httpCode")
        if (code in rejectedStreamCodes) {
            // During preparation the visible song and quality can still refer to the previous stream.
            val candidate = recovery?.takeIf { pass -> pass.mediaId == id }?.sources?.current
            val song = candidate?.song ?: playbackSong()
            val tier = candidate?.quality ?: qualitySwitching.takeIf { qualitySwap?.mediaId == id }
                ?: playingRequestedTier.ifBlank { playingQuality }
            val url = ActiveQueue.attempt.item?.localConfiguration?.uri?.toString()
            if (song != null && url != null) plugins.evictMediaSourceCacheAsync(song, tier, url)
        }
        handleStreamError(id, PlaybackException.fromBundle(it), code, data.getString("protection"), data.getBoolean("clockSkew"))
        return
    }
    if (data.getBoolean("pause")) {
        if (controller?.playWhenReady == false && recovery?.mediaId == id) pauseRecoveryIfPending()
        return
    }
    if (data.containsKey("active")) {
        onAttemptActive(data.getBoolean("active"))
        return
    }
    if (data.containsKey("suppressionReason")) {
        applySuppressionReason(data.getInt("suppressionReason"))
        if (!data.containsKey("state")) return
    }
    val state = data.getInt("state")
    playbackState = state
    val duration = data.getLong("duration").coerceAtLeast(0L)
    val pendingRecovery = recovery?.takeIf { it.mediaId == id }?.ready
    val pendingQuality = qualitySwap?.takeIf { it.mediaId == id }?.ready
    when (state) {
        Player.STATE_BUFFERING -> if (playbackPhase == PlaybackPhase.Ready) playbackPhase = PlaybackPhase.Buffering
        Player.STATE_READY, Player.STATE_ENDED -> {
            if (duration > 0) durationMs = duration
            if (state == Player.STATE_READY || duration > 0) {
                pendingRecovery?.complete(duration)
                pendingQuality?.complete(duration)
            }
            if (pendingRecovery != null || pendingQuality != null || playbackPhase == PlaybackPhase.Failed) return
            if (state == Player.STATE_READY) {
                ActiveQueue.source?.let { activeSource ->
                    val currentOriginal = queue.getOrNull(queueIndex)
                    if (currentOriginal != null && activeSource.originalKey == currentOriginal.key &&
                        activeSource.pinEligible && activeSource.song.key != currentOriginal.key) {
                        val actualSeconds = if (duration > 0) duration / 1000.0 else 0.0
                        if (actualSeconds > 0 && likelyPreviewClip(currentOriginal, actualSeconds)) {
                            plugins.evictMediaSourceCacheAsync(activeSource.song, playingRequestedTier.ifBlank { playingQuality })
                        } else if (sameRecording(currentOriginal, activeSource.song) &&
                            (actualSeconds > 0.0 || currentOriginal.durationSeconds < 90.0)
                        ) {
                            pinReadySource(currentOriginal.key, activeSource.song)
                        }
                        ActiveQueue.source = activeSource.copy(pinEligible = false)
                    }
                }
                if (qualitySwap == null || playbackPhase != PlaybackPhase.Switching) {
                    val wasReady = playbackPhase == PlaybackPhase.Ready
                    playbackPhase = PlaybackPhase.Ready
                    if (!wasReady) {
                        saveReadyResume()
                        RuntimeDiagnostics.recordEvent(
                            category = DiagnosticEventCategory.PLAYBACK_STATE,
                            pluginName = playbackSong()?.sourceLabel ?: "-",
                            action = "STATE_READY",
                        )
                    }
                    if (playbackDetail == "播放停滞，正在重新缓冲恢复…") playbackDetail = ""
                    if (playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) {
                        applySuppressionReason(playbackSuppressionReason)
                    }
                }
            } else if (qualitySwap == null) finishCurrentTrack()
        }
    }
}

internal fun MainActivity.onAttemptActive(active: Boolean) {
    playbackActive = active
    if (!active) return
    if (recovery?.ready != null || qualitySwap?.ready != null) return
    suppressLaunchAutoSkip = false
    launchRetryUntil = 0L
    failedSongs.clear()
    if (ActiveQueue.radio) {
        queue.getOrNull(queueIndex)?.let { song ->
            val key = Discovery.radioIdentity(song)
            ActiveQueue.radioRecent = (ActiveQueue.radioRecent.filterNot { it == key } + key).takeLast(80)
        }
        ensureRadioTail()
    }
    if (ActiveQueue.personalRadar != null) ensurePersonalRadarTail()
}

internal fun MainActivity.finishCurrentTrack() {
    if (playbackState != Player.STATE_ENDED || queue.isEmpty() || playbackPhase == PlaybackPhase.Failed ||
        playbackPhase == PlaybackPhase.Finished) return
    pauseListening(finished = true)
    when {
        ActiveQueue.radio -> step(1)
        playMode == PlaybackMode.REPEAT_ONE -> {
            val player = controller
            if (player != null && timelineDurationMs >= 0 && ActiveQueue.attempt.accepts(player.currentMediaItem?.mediaId) &&
                player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM) &&
                player.isCurrentMediaItemSeekable
            ) {
                positionMs = 0L
                player.seekTo(0L)
                player.play()
                playbackState = player.playbackState
                playbackPhase = if (playbackState == Player.STATE_READY) PlaybackPhase.Ready else PlaybackPhase.Buffering
            } else {
                playAt(queueIndex, openPlayer = false, restart = true, sourceSong = ephemeralSourceOverride())
            }
        }
        ActiveQueue.personalRadar?.hasMore == true && (
            (playMode == PlaybackMode.SEQUENTIAL && queueIndex >= queue.lastIndex) ||
                (playMode == PlaybackMode.SHUFFLE && playbackIndices().let { order ->
                    val pos = order.indexOf(queueIndex)
                    pos < 0 || pos >= order.lastIndex
                })
        ) -> step(1)
        playMode == PlaybackMode.SEQUENTIAL && queueIndex == queue.lastIndex -> {
            positionMs = timelineDurationMs.coerceAtLeast(0L)
            playbackPhase = PlaybackPhase.Finished
            controller?.pause()
            playing = false
            saveResumeIfActive()
            reportPlayback(PlaybackPhase.Finished.message)
        }
        else -> step(1) // Shuffle wraps within the current random order.
    }
}

private fun streamErrorReason(error: PlaybackException, httpCode: String?, protection: String?, clockSkew: Boolean): String = when {
    protection != null -> protection
    drmErrorMessageOrNull(error) != null -> drmErrorMessageOrNull(error)!!
    clockSkewSslMessageOrNull(error) != null -> CLOCK_SKEW_SSL_MESSAGE
    error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED -> "设备暂时无法输出声音"
    httpCode == "403" && clockSkew -> "音频地址不可访问（HTTP 403），请检查设备日期和时间"
    httpCode != null -> "音频地址不可访问（HTTP $httpCode）"
    error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "音频地址请求失败"
    error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> "网络连接失败"
    error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "网络连接超时"
    else -> "当前音频暂时无法播放"
}

internal fun MainActivity.checkPlaybackStall(player: Player) {
    if (activeMv != null || resumePending >= 0 || playbackPhase.holdControls ||
        qualitySwap != null || recovery?.ready != null || resolving?.isActive == true || streamSwap?.isActive == true) {
        return
    }
    val mediaId = player.currentMediaItem?.mediaId ?: return
    if (!ActiveQueue.attempt.accepts(mediaId)) return
    val action = stallWatchdog.observe(
        songKey = loadedKey,
        mediaId = mediaId,
        positionMs = player.currentPosition.coerceAtLeast(0L),
        playbackState = player.playbackState,
        playWhenReady = player.playWhenReady,
        suppressed = playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE,
        nowMs = android.os.SystemClock.elapsedRealtime(),
        bufferedPositionMs = player.bufferedPosition.coerceAtLeast(0L),
    )
    when (action) {
        StallAction.None -> Unit
        is StallAction.Reconnect -> recoverFromStall(player, mediaId, action.resumeAtMs, escalate = false)
        is StallAction.Fallback -> recoverFromStall(player, mediaId, action.resumeAtMs, escalate = true)
        StallAction.GiveUp -> {
            val original = queue.getOrNull(queueIndex) ?: return
            showPlaybackFailure(original, "播放中途持续停滞，请重试或切换音源")
        }
    }
}

internal fun MainActivity.recoverFromStall(player: Player, id: String, resumeAtMs: Long, escalate: Boolean) {
    val original = queue.getOrNull(queueIndex) ?: return
    val streamSong = playbackSong() ?: original
    positionMs = if (streamSong.hasLiveDuration) 0L else resumeAtMs
    if (player.playWhenReady && waitForPlaybackNetwork(original, positionMs)) return
    if (!escalate) {
        if (original.pluginId == "local") {
            playbackPhase = PlaybackPhase.Buffering
            playbackDetail = "播放停滞，正在重新缓冲恢复…"
            reportPlayback(playbackDetail)
            val wantPlay = player.playWhenReady
            player.prepare()
            player.seekTo(positionMs)
            if (wantPlay) player.play()
            return
        }
        val owner = plugins.state.value.plugins.firstOrNull { it.id == streamSong.pluginId && it.enabled }
        if (owner != null) {
            val tier = playingRequestedTier.ifBlank { playingQuality }.ifBlank { quality }
            streamSwap?.cancel()
            playbackPhase = PlaybackPhase.Switching
            playbackDetail = "播放停滞，正在重新缓冲恢复…"
            reportPlayback(playbackDetail)
            streamSwap = lifecycleScope.launch {
                val source = try {
                    withTimeoutOrNull(SourceRecovery.PRIMARY_RESOLVE_MS) {
                        plugins.mediaSource(owner, streamSong, tier, refresh = true)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    if (!currentCoroutineContext().isActive) throw e
                    null
                } catch (_: Exception) { null }
                if (!ActiveQueue.attempt.accepts(id)) return@launch
                val wantPlay = player.playWhenReady
                val targetAt = positionMs.coerceAtLeast(0L)
                val replacement = source?.let { runCatching { audioMediaItem(original, it, tier, streamSong) }.getOrNull() }
                if (replacement == null) {
                    if (!wantPlay) {
                        playbackPhase = if (player.playbackState == Player.STATE_READY) PlaybackPhase.Ready else PlaybackPhase.Buffering
                        playbackDetail = ""
                        return@launch
                    }
                    recoverFromStall(player, id, targetAt, escalate = true)
                    return@launch
                }
                playingQuality = source.optString("quality").ifBlank { tier }
                playingRequestedTier = tier
                loadedKey = original.key
                installStream(player, replacement, targetAt)
                player.prepare()
                if (wantPlay) player.play() else playbackDetail = ""
            }
            return
        }
    }
    val synthetic = PlaybackException(
        "播放中途停滞，重新缓冲失败",
        java.io.IOException("Playback stalled at ${resumeAtMs}ms"),
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
    )
    handleStreamError(id, synthetic, null, null)
}

internal fun MainActivity.handleStreamError(
    id: String, error: PlaybackException, httpCode: String?, protection: String?, clockSkew: Boolean = false,
) {
    if (!ActiveQueue.attempt.accepts(id)) return
    val player = controller ?: return
    val at = trustedPosition()
    positionMs = at
    loadedKey = ""
    val reason = streamErrorReason(error, httpCode, protection, clockSkew)
    val streamPluginName = playbackSong()?.sourceLabel ?: queue.getOrNull(queueIndex)?.sourceLabel ?: "-"
    val diagCode = when {
        !httpCode.isNullOrBlank() -> "HTTP_$httpCode"
        !protection.isNullOrBlank() -> "DRM_PROTECTION"
        else -> "EXO_${error.errorCode}"
    }
    RuntimeDiagnostics.recordEvent(
        category = if (!httpCode.isNullOrBlank() || error.errorCode in setOf(
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        )) DiagnosticEventCategory.NETWORK else DiagnosticEventCategory.PLAYBACK_STATE,
        pluginName = streamPluginName,
        action = "stream_error",
        errorCode = diagCode,
    )
    val prepareFailure = protection?.let(::QmcDecryptionException) ?: IllegalStateException(reason, error)
    qualitySwap?.takeIf { it.mediaId == id }?.ready?.let {
        it.completeExceptionally(prepareFailure)
        return
    }
    recovery?.takeIf { it.mediaId == id }?.ready?.let {
        it.completeExceptionally(prepareFailure)
        return
    }
    if (qualitySwap != null) {
        qualitySwap = null
        qualitySwitching = ""
        streamSwap?.cancel()
    }
    val original = queue.getOrNull(queueIndex) ?: return
    val streamSong = playbackSong() ?: original
    val wasPlaying = player.playWhenReady
    if (wasPlaying && error.isTemporaryNetworkFailure() &&
        waitForPlaybackNetwork(original, at, temporaryFailure = true)) return
    // Refresh an expired URL once before the usual failure recovery.
    if (recovery == null && httpCode in rejectedStreamCodes && original.pluginId != "local" &&
        remintKey != original.key) {
        val owner = plugins.state.value.plugins.firstOrNull { it.id == streamSong.pluginId }
        if (owner != null) {
            remintKey = original.key
            val tier = playingRequestedTier.ifBlank { playingQuality }.ifBlank { quality }
            streamSwap?.cancel()
            playbackPhase = PlaybackPhase.Switching
            streamSwap = lifecycleScope.launch {
                val source = try {
                    withTimeoutOrNull(SourceRecovery.PRIMARY_RESOLVE_MS) {
                        plugins.mediaSource(owner, streamSong, tier, refresh = true)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    if (!currentCoroutineContext().isActive) throw e
                    null
                } catch (_: Exception) { null }
                if (!ActiveQueue.attempt.accepts(id)) return@launch
                val replacement = source?.let { runCatching { audioMediaItem(original, it, tier, streamSong) }.getOrNull() }
                if (replacement == null) {
                    handleStreamError(id, error, httpCode, protection, clockSkew)
                    return@launch
                }
                playingQuality = source.optString("quality").ifBlank { tier }
                playingRequestedTier = tier
                loadedKey = original.key
                installStream(player, replacement, positionMs)
                player.prepare()
            }
            return
        }
    }
    if (original.pluginId != "local") {
        val formatOrOutputUnsupported = error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
            drmErrorMessageOrNull(error) != null
        val owner = plugins.state.value.plugins.firstOrNull { it.id == streamSong.pluginId && it.enabled }
        val ladder = if (owner != null) qualityAttempts(qualityOptions(owner, streamSong), tierFor(streamSong)) else emptyList()
        val failedTier = playingRequestedTier.ifBlank { playingQuality }.ifBlank { ladder.firstOrNull().orEmpty() }
        if (formatOrOutputUnsupported && failedTier.isNotBlank()) {
            unsupportedTiers[streamSong.key] = unsupportedTiers[streamSong.key].orEmpty() + failedTier
        }
        val failedIdx = ladder.indexOfFirst { it.equals(failedTier, ignoreCase = true) }
        val remainingLowerTiers = (if (failedIdx >= 0) ladder.drop(failedIdx + 1) else emptyList())
            .filterNot { it in unsupportedTiers[streamSong.key].orEmpty() }
        val stalePinned = streamSong.key != original.key && pinnedSources.isPinnedTo(original.key, streamSong.key)
        val ephemeralActive = streamSong.key != original.key && !stalePinned && ActiveQueue.source?.pinEligible != true
        if (error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED &&
            remainingLowerTiers.isEmpty() && !stalePinned
        ) {
            showPlaybackFailure(original, "设备暂时无法输出声音")
            return
        }
        val canPreserveLyrics = (streamSong.key == original.key || sameRecording(original, streamSong)) &&
            (lyricSongKey == streamSong.key || lyricSongKey == original.key) &&
            lyricQualityRank(lyrics, status = lyricStatus).tier > LyricQualityTier.EMPTY
        if (autoSourceFallback && wasPlaying && !ephemeralActive) {
            val existing = recovery?.takeIf { it.sources.original.key == original.key && it.sources.allowCrossSource }
            val remembered = if (existing == null) {
                recoveryMemory?.takeIf {
                    it.first == original.key && (it.second.allowCrossSource || !autoSourceFallback) && it.second.allowCrossSource
                }?.second
            } else null
            val sources = existing?.sources ?: remembered ?: SourceRecovery(
                plugins = plugins,
                original = original,
                primary = streamSong,
                preferred = tierFor(streamSong),
                allowCrossSource = true,
                initialTiers = remainingLowerTiers,
                fallbackToOriginal = stalePinned,
                pinnedCounts = pinnedSources.pluginCounts(),
                searchLatencies = searchSession.latenciesSnapshot(),
                onPrimaryExhausted = {
                    if (stalePinned && !networkDisconnected()) pinnedSources.unpin(original.key)
                },
            )
            recoveryMemory = null
            val pass = existing ?: PlaybackRecovery(
                sources,
                autoplay = true,
                pinOnReady = true,
                preserveBetterLyrics = canPreserveLyrics,
            ) {
                val detail = sources.terminalFailureMessage("未找到可播放的同版本")
                if (detail == "设备暂时无法输出声音") showPlaybackFailure(original, detail)
                else advanceAfterFailure(original, detail)
            }.also { recovery = it }
            pass.sources.failed(prepareFailure)
            playbackPhase = PlaybackPhase.Switching
            continueRecovery(pass, at)
            return
        }
        // Same-source downward tier fallback & stale-pin self-healing remain active even when
        // cross-source fallback is disabled, so a single bad high tier does not abort the track.
        val existingSame = recovery?.takeIf { it.sources.original.key == original.key && !it.sources.allowCrossSource }
        val rememberedSame = if (existingSame == null) {
            recoveryMemory?.takeIf { it.first == original.key && !it.second.allowCrossSource }?.second
        } else null
        if (existingSame != null || rememberedSame != null || remainingLowerTiers.isNotEmpty() || stalePinned) {
            val sources = existingSame?.sources ?: rememberedSame ?: SourceRecovery(
                plugins = plugins,
                original = original,
                primary = streamSong,
                preferred = tierFor(original),
                allowCrossSource = false,
                initialTiers = remainingLowerTiers,
                fallbackToOriginal = stalePinned,
                onPrimaryExhausted = {
                    if (stalePinned && !networkDisconnected()) pinnedSources.unpin(original.key)
                },
            )
            recoveryMemory = null
            val canPin = ActiveQueue.source?.let { it.originalKey == original.key && it.pinEligible } == true || stalePinned
            val pass = existingSame ?: PlaybackRecovery(
                sources,
                autoplay = wasPlaying,
                pinOnReady = canPin,
                preserveBetterLyrics = canPreserveLyrics,
            ) {
                val detail = sources.terminalFailureMessage(reason)
                if (detail == "设备暂时无法输出声音") showPlaybackFailure(original, detail)
                else advanceAfterFailure(original, detail, wasPlaying && ActiveQueue.radio)
            }.also { recovery = it }
            pass.sources.failed(prepareFailure)
            playbackPhase = PlaybackPhase.Switching
            continueRecovery(pass, at)
            return
        }
    }
    if (error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED) {
        showPlaybackFailure(original, "设备暂时无法输出声音")
    } else {
        advanceAfterFailure(original, reason, wasPlaying && (autoSourceFallback || ActiveQueue.radio))
    }
}

internal fun MainActivity.continueRecoveryImpl(pass: PlaybackRecovery, startAt: Long) {
    resolving?.cancel()
    resolvePlayIntent.clear()
    pass.position = startAt
    resolving = lifecycleScope.launch {
        val player = controller ?: return@launch
        val original = pass.sources.original
        fun current() = ActiveQueue.isActiveHost(hostId) &&
            recovery === pass &&
            (autoSourceFallback || !pass.sources.allowCrossSource) &&
            queue.getOrNull(queueIndex)?.key == original.key
        var keepPlayerError = false
        try {
            val succeeded = withTimeoutOrNull(SourceRecovery.BUDGET_MS) {
                while (current()) {
                    if (pass.sources.current != null) playbackPhase = PlaybackPhase.Switching
                    reportPlayback(playbackPhase.message)
                    val stream = pass.sources.next() ?: return@withTimeoutOrNull false
                    if (!current()) return@withTimeoutOrNull false
                    val ready = CompletableDeferred<Long>()
                    pass.ready = ready
                    var started = false
                    var preparationFailure: Exception? = null
                    try {
                        pass.mediaId = installStream(
                            player, audioMediaItem(original, stream.source, stream.quality, stream.song),
                            pass.position, songKey = original.key, streamSong = stream.song,
                        )
                        player.prepare()
                        if (pass.autoplay && activeMv == null) player.play()
                        val duration = withTimeoutOrNull(SourceRecovery.PREPARE_MS) { ready.await() }
                        if (duration == null) {
                            preparationFailure = java.net.SocketTimeoutException("音频加载超时")
                        } else {
                            val actualSeconds = if (duration > 0) duration / 1000.0 else 0.0
                            val ephemeralAudition = !pass.pinOnReady &&
                                pass.sources.primary.key != original.key &&
                                pass.sources.primary.key == stream.song.key
                            started = recoveryDurationAccepted(original, stream.song, actualSeconds, ephemeralAudition = ephemeralAudition)
                            if (started) {
                                if (duration > 0) durationMs = duration
                            } else {
                                if (likelyPreviewClip(original, actualSeconds)) {
                                    plugins.evictMediaSourceCache(stream.song, stream.quality)
                                    if (stream.song.pluginId == original.pluginId) {
                                        preparationFailure = IllegalStateException("仅获取到试听片段，未找到完整版本")
                                    }
                                }
                            }
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        if (!currentCoroutineContext().isActive) throw e
                        preparationFailure = e
                    } catch (e: Exception) { preparationFailure = e }
                    finally { if (pass.ready === ready) pass.ready = null }
                    /* Abandoned mid-prepare: stop the orphan here. Letting it run leaves the
                       player on one track while the display names another. */
                    if (!current()) {
                        if (ActiveQueue.isActiveHost(hostId) && ActiveQueue.attempt.accepts(pass.mediaId)) resetStream(player)
                        return@withTimeoutOrNull false
                    }
                    if (started) {
                        positionMs = if (stream.song.hasLiveDuration) 0L else pass.position
                        playbackPhase = PlaybackPhase.Ready
                        loadedKey = original.key
                        saveReadyResume()
                        val preservePin = pass.sources.primary.key != original.key &&
                            (pass.sources.primaryNetworkFailure || networkDisconnected())
                        ActiveQueue.source = PlayingSource(original.key, stream.song, pinEligible = pass.pinOnReady && !preservePin)
                        if (!preservePin) {
                            if (stream.song.key == original.key) pinnedSources.unpin(original.key)
                            else if (pass.pinOnReady && sameRecording(original, stream.song)) {
                                pinReadySource(original.key, stream.song)
                            }
                        }
                        playingQuality = stream.source.optString("quality").ifBlank { stream.quality }
                        playingRequestedTier = stream.quality
                        RuntimeDiagnostics.recordEvent(
                            category = DiagnosticEventCategory.SOURCE_RECOVERY,
                            pluginName = if (stream.song.pluginId != original.pluginId) {
                                "${original.sourceLabel} -> ${stream.song.sourceLabel}"
                            } else {
                                stream.song.sourceLabel
                            },
                            action = if (stream.song.pluginId != original.pluginId) "cross_source" else "quality_fallback",
                        )
                        pass.sources.unsupported.forEach { (key, tiers) -> unsupportedTiers[key] = unsupportedTiers[key].orEmpty() + tiers }
                        val keepBetter = pass.preserveBetterLyrics &&
                            (stream.song.key == original.key || sameRecording(original, stream.song))
                        if (!keepBetter) {
                            lyricCalibrationMs = LyricCalibration.load(this@continueRecoveryImpl, stream.song.key)
                        }
                        loadLyrics(stream.plugin, stream.song, keepExistingIfBetter = keepBetter)
                        if (playbackActive) onAttemptActive(true)
                        reportPlayback((if (pass.autoplay) "正在播放：" else "已暂停：") + original.title + when {
                            stream.song.pluginId != original.pluginId -> " · 已由${original.sourceLabel}切到${stream.song.sourceLabel}"
                            pass.sources.protectionFailure != null -> " · ${pass.sources.protectionFailure}；已回退至${audioQualityLabel(playingQuality)}"
                            pass.sources.failureDetail != null && !pass.sources.allowCrossSource -> " · 已回退至${audioQualityLabel(playingQuality)}"
                            else -> ""
                        })
                        return@withTimeoutOrNull true
                    }
                    pass.sources.failed(preparationFailure)
                    if (!pass.sources.allowCrossSource && !pass.sources.hasRemainingCandidates() && player.playerError != null) {
                        keepPlayerError = true
                        return@withTimeoutOrNull false
                    }
                    resetStream(player, pause = pass.autoplay)
                }
                false
            } == true
            if (!succeeded && current()) {
                recovery = null
                recoveryMemory = null
                if (keepPlayerError) {
                    clearPreload(player)
                    ActiveQueue.attempt.clear()
                    loadedKey = ""
                } else {
                    resetStream(player)
                }
                if (!pass.autoplay || !waitForPlaybackNetwork(original, pass.position, pass.sources.primaryNetworkFailure)) {
                    pass.onFailure()
                }
            } else if (!succeeded && ActiveQueue.isActiveHost(hostId) && ActiveQueue.attempt.accepts(pass.mediaId)) {
                resetStream(player)
            } else if (succeeded && current()) {
                recovery = null
                recoveryMemory = original.key to pass.sources
                resolving = null
                finishCurrentTrack()
            }
        } finally {
            if (recovery === pass) recovery = null
            if (resolving === coroutineContext[Job]) resolving = null
        }
    }
}

private fun MainActivity.nextAutoSkipIndex(): Int? {
    if (queue.isEmpty()) return null
    val order = playbackIndices()
    val current = order.indexOf(queueIndex)
    if (current < 0) return null
    val sequential = ActiveQueue.radio || playMode == PlaybackMode.SEQUENTIAL
    val candidates = order.drop(current + 1) + if (sequential) emptyList() else order.take(current)
    return candidates.firstOrNull { queue.getOrNull(it)?.key !in failedSongs }
}

private fun MainActivity.stopAutoSkipPass(song: Song, detail: String) {
    if (ActiveQueue.radio) { radioJob?.cancel(); radioRetryAt = android.os.SystemClock.elapsedRealtime() + 30_000 }
    if (ActiveQueue.personalRadar != null) {
        personalRadarJob?.cancel()
        personalRadarRetryAt = android.os.SystemClock.elapsedRealtime() + 30_000
    }
    failedSongs.clear()
    showPlaybackFailure(song, detail)
}

internal fun MainActivity.advanceAfterFailureImpl(song: Song, detail: String, autoplay: Boolean = true) {
    if (!autoplay || suppressLaunchAutoSkip) {
        suppressLaunchAutoSkip = false
        showPlaybackFailure(song, detail)
        return
    }
    failedSongs += song.key
    val hasCandidate = nextAutoSkipIndex() != null
    val hitFailureCap = failedSongs.size >= MAX_CONSECUTIVE_AUTO_SKIP_FAILURES
    if (!hasCandidate || hitFailureCap) {
        stopAutoSkipPass(song, detail)
        return
    }
    playbackPhase = PlaybackPhase.Switching
    reportPlayback("「${song.title}」无法播放，正在尝试下一首…")
    val token = ++autoSkipToken
    autoSkipJob?.cancel()
    autoSkipJob = lifecycleScope.launch {
        delay(600)
        if (token != autoSkipToken) return@launch
        val next = nextAutoSkipIndex()
        val exhausted = failedSongs.size >= MAX_CONSECUTIVE_AUTO_SKIP_FAILURES
        if (next != null && !exhausted) {
            playAt(next, openPlayer = false, autoSkip = true)
        } else {
            stopAutoSkipPass(song, detail)
        }
    }
}

internal fun MainActivity.canChoosePlaybackSource(song: Song, installed: List<Plugin>): Boolean =
    (playbackSong()?.key != song.key && (song.pluginId == "local" ||
        installed.any { it.id == song.pluginId && it.enabled && it.capabilities.has("media") })) ||
        alternateSongSources(song, installed).isNotEmpty()

internal fun MainActivity.showPlaybackFailure(song: Song, detail: String) {
    suppressLaunchAutoSkip = false
    controller?.pause()
    playing = false
    playbackPhase = PlaybackPhase.Failed
    playbackDetail = detail
    saveResumeIfActive()
    if (lyricStatus == LyricStatus.Loading && lyricJob?.isActive != true) lyricStatus = LyricStatus.Empty("暂无歌词")
    reportPlayback("播放失败：${song.title} · $detail", failure = true)
}
