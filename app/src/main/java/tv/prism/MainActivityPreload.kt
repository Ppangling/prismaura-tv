@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package tv.prism

import android.net.Uri
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import tv.prism.library.Song
import tv.prism.lyrics.LyricCalibration
import tv.prism.lyrics.LyricPayload
import tv.prism.playback.ActiveQueue
import tv.prism.playback.PlaybackPhase
import tv.prism.playback.PlayingSource
import tv.prism.playback.audioMediaItem
import tv.prism.playback.qualityOptions
import tv.prism.playback.recoveryQualities
import tv.prism.sources.CallPriority

private class LyricPreloadOutcome(val payload: LyricPayload?)

internal fun MainActivity.clearPreload(player: Player? = controller) {
    preloadJob?.cancel()
    preloadJob = null
    preloadAttemptedKey = ""
    val pre = preloadedNext
    preloadedNext = null
    if (pre != null && player != null) {
        val activeIdx = player.indexOfMediaId(ActiveQueue.attempt.item?.mediaId)
        if (activeIdx >= 0) {
            if (player.mediaItemCount > activeIdx + 1) {
                runCatching { player.removeMediaItems(activeIdx + 1, player.mediaItemCount) }
            }
        } else {
            val preIdx = player.indexOfMediaId(pre.item.mediaId)
            if (preIdx >= 0 && player.currentMediaItem?.mediaId != pre.item.mediaId) {
                runCatching { player.removeMediaItem(preIdx) }
            }
        }
    }
}

internal fun MainActivity.upcomingAutoSongIndex(): Int? {
    if (activeMv != null) return null
    val order = playbackIndices()
    return nextPlaybackPosition(order)?.let { order[it] }
}

internal fun MainActivity.prefetchArtwork(song: Song, streamSong: Song? = null) {
    val art = tv.prism.playback.effectivePlaybackArtwork(song, streamSong)
    val key = "${song.key}|$art|${artworkPrefetch.tvPx}"
    if (art.isBlank() || prefetchedArtKey == key) return
    if (!art.startsWith("http://") && !art.startsWith("https://") && !art.startsWith("content://")) return
    prefetchedArtKey = key
    val loader = coil.Coil.imageLoader(this)
    loader.enqueue(artworkPrefetch.request(this, loader, art))
}

internal fun MainActivity.maybePreloadNext(player: Player) {
    if (playbackPhase != PlaybackPhase.Ready || !player.isPlaying || activeMv != null) return
    if (qualitySwap != null || recovery != null || resolving?.isActive == true) return
    val duration = timelineDurationMs
    val remaining = duration - positionMs
    if (duration <= 12_000L || remaining !in 1_500L..25_000L) return
    val currentKey = loadedKey.takeIf { it.isNotBlank() } ?: return
    val nextIdx = upcomingAutoSongIndex() ?: return
    val nextSong = queue.getOrNull(nextIdx) ?: return
    val nextEntry = ActiveQueue.entryIdAt(nextIdx) ?: return
    val activePlugins = plugins.state.value.plugins
    val streamSong = if (nextSong.pluginId == "local") {
        nextSong
    } else {
        pinnedSources.resolve(nextSong, activePlugins) ?: nextSong
    }
    // Warm cover art + ambience palette immediately for both online and local upcoming tracks.
    prefetchArtwork(nextSong, streamSong)
    // Opening a live stream early would queue stale audio and report a listen before it starts.
    if (nextSong.pluginId == "local" || streamSong.hasLiveDuration) return
    if ((preloadedNext?.song?.key == nextSong.key && preloadedNext?.queueIndex == nextIdx) || preloadJob?.isActive == true) return
    val plugin = activePlugins.firstOrNull { it.id == streamSong.pluginId && it.enabled } ?: return
    val attemptKey = "$currentKey|$nextIdx|$nextEntry|${streamSong.key}|${plugin.id}:${plugin.source.hashCode()}:${plugin.variables}:${tierFor(streamSong)}"
    if (preloadAttemptedKey == attemptKey) return
    preloadAttemptedKey = attemptKey
    preloadJob = lifecycleScope.launch {
        try {
            val blockedTiers = unsupportedTiers[streamSong.key].orEmpty()
            val allAttempts = recoveryQualities(qualityOptions(plugin, streamSong), tierFor(streamSong))
            val attempts = allAttempts.filterNot { it in blockedTiers }.ifEmpty { allAttempts }
            var resolved: JSONObject? = null
            var resolvedTier = ""
            for (tier in attempts) {
                val candidate = try {
                    plugins.mediaSource(plugin, streamSong, tier, priority = CallPriority.BACKGROUND)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    if (!currentCoroutineContext().isActive) throw e
                    null
                } catch (_: Exception) {
                    null
                }
                val uri = Uri.parse(candidate?.optString("url") ?: "")
                if (candidate != null && uri.scheme in listOf("http", "https") && !uri.host.isNullOrBlank()) {
                    resolved = candidate
                    resolvedTier = tier
                    break
                }
            }
            val result = resolved ?: return@launch
            if (loadedKey != currentKey || upcomingAutoSongIndex() != nextIdx || ActiveQueue.entryIdAt(nextIdx) != nextEntry) return@launch
            val actualTier = result.optString("quality").ifBlank { resolvedTier }
            val baseItem = runCatching { audioMediaItem(nextSong, result, actualTier, streamSong) }.getOrNull() ?: return@launch
            val preparedItem = baseItem.buildUpon().setMediaId(java.util.UUID.randomUUID().toString()).build()
            val livePlayer = controller ?: return@launch
            val activeId = ActiveQueue.attempt.item?.mediaId ?: return@launch
            if (livePlayer.currentMediaItem?.mediaId != activeId) return@launch
            val activeIdx = livePlayer.indexOfMediaId(activeId)
            if (activeIdx < 0) return@launch
            if (livePlayer.mediaItemCount > activeIdx + 1) {
                runCatching { livePlayer.removeMediaItems(activeIdx + 1, livePlayer.mediaItemCount) }
            }
            if (activeIdx > 0) {
                runCatching { livePlayer.removeMediaItems(0, activeIdx) }
            }
            // Queue next audio item FIRST so ExoPlayer starts buffering immediately without waiting for lyrics.
            livePlayer.addMediaItem(preparedItem)
            val initial = PreloadedTrack(nextSong, streamSong, plugin, result, actualTier, resolvedTier, preparedItem, queueIndex = nextIdx)
            preloadedNext = initial

            // Resolve & parse lyrics (including external fallback when enabled) in the background before transition.
            // Only mark lyricResolved = true when resolution actually finishes; a timeout or transient error
            // leaves lyricResolved = false so transition falls back to loadLyrics() without dropping gapless audio.
            val lyricRevision = lyricPreferencesRevision
            val lyricAttempt = try {
                withTimeoutOrNull(preloadLyricTimeoutMs) {
                    LyricPreloadOutcome(resolveLyricsForTrack(plugin, streamSong, priority = CallPriority.BACKGROUND))
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                if (!currentCoroutineContext().isActive) throw e
                null
            } catch (_: Exception) {
                null
            }
            if (lyricAttempt != null) {
                val preLyrics = lyricAttempt.payload
                val parsed = if (preLyrics != null && preLyrics.hasContent) {
                    withContext(Dispatchers.Default) { preLyrics.lines() }
                } else emptyList()
                val preStatus = statusForLyric(preLyrics, parsed)
                if (preloadedNext?.item?.mediaId == preparedItem.mediaId) {
                    preloadedNext = initial.copy(
                        lyrics = preLyrics,
                        parsedLyrics = parsed,
                        lyricStatus = preStatus,
                        lyricResolved = true,
                        lyricPreferencesRevision = lyricRevision,
                    )
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            // Silent best-effort preload; normal playAt handles full recovery on transition.
        }
    }
}

internal fun MainActivity.adoptPreloadedTransition(
    pre: PreloadedTrack,
    duration: Long,
    expectedQueueIndex: Int? = null,
) {
    val targetIndex = expectedQueueIndex?.takeIf { queue.getOrNull(it)?.key == pre.song.key }
        ?: pre.queueIndex.takeIf { queue.getOrNull(it)?.key == pre.song.key }
        ?: upcomingAutoSongIndex()?.takeIf { queue.getOrNull(it)?.key == pre.song.key }
    if (targetIndex == null) {
        clearPreload()
        if (queueIndex in queue.indices) {
            playAt(queueIndex, openPlayer = false, autoplay = controller?.playWhenReady == true, restart = true)
        } else {
            resetStream(controller)
            playbackPhase = PlaybackPhase.Idle
            playbackDetail = ""
        }
        return
    }
    preloadedNext = null
    preloadAttemptedKey = ""
    preloadJob?.cancel()
    preloadJob = null
    recoveryMemory = null
    ActiveQueue.attempt.adopt(pre.item)
    pauseListening(finished = true)
    ActiveQueue.source = PlayingSource(pre.song.key, pre.streamSong)
    queueIndex = targetIndex
    loadedKey = pre.song.key
    playingQuality = pre.quality
    playingRequestedTier = pre.requestedTier.ifBlank { pre.quality }
    streamFormat = ""
    audioFormatSnapshot = null
    seekHold.clear()
    positionMs = 0L
    durationMs = if (duration > 0L) duration else (pre.song.durationSeconds * 1000).toLong().coerceAtLeast(0L)
    playbackState = Player.STATE_READY
    playbackPhase = PlaybackPhase.Ready
    playbackActive = controller?.isPlaying == true
    syncListening(controller)
    playbackSuppressionReason = controller?.playbackSuppressionReason ?: Player.PLAYBACK_SUPPRESSION_REASON_NONE
    playbackDetail = ""
    stallWatchdog.reset(pre.song.key, pre.item.mediaId, clearRetries = true)
    remintKey = ""
    failedSongs.clear()
    lyricCalibrationMs = LyricCalibration.load(this, pre.streamSong.key)
    controller?.let { p ->
        prunePlayedPrefixIfSynced(p)
        listener.onTracksChanged(p.currentTracks)
        streamSeekable = p.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
    }
    applyPreloadedLyrics(pre)
    reportPlayback("正在播放：${pre.song.title}")
    if (ActiveQueue.radio) ensureRadioTail()
    if (ActiveQueue.personalRadar != null) ensurePersonalRadarTail()
    syncSessionQueueState()
    saveReadyResume()
}
