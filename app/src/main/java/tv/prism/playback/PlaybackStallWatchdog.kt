package tv.prism.playback

import androidx.media3.common.Player

internal sealed class StallAction {
    data object None : StallAction()
    data class Reconnect(val resumeAtMs: Long) : StallAction()
    data class Fallback(val resumeAtMs: Long) : StallAction()
    data object GiveUp : StallAction()
}

/**
 * Detects mid-track playback stalls where playWhenReady remains true (so UI still looks "playing")
 * yet neither playback nor buffering advances (e.g. CDN mid-stream drop, hung socket, silent
 * decoder/AudioTrack stall, or unexpected IDLE drop), while never false-triggering during pauses,
 * manual seeks, active slow-network buffering, or audio-focus suppression.
 */
internal class PlaybackStallWatchdog(
    private val readyStallMs: Long = 10_000L,
    private val bufferingStallMs: Long = 15_000L,
    private val idleStallMs: Long = 4_000L,
    private val stableProgressResetMs: Long = 15_000L,
    private val progressEpsilonMs: Long = 250L,
) {
    private var trackedSongKey = ""
    private var trackedMediaId = ""
    private var lastPositionMs = 0L
    private var lastBufferedPositionMs = 0L
    private var stalledSinceMs = 0L
    private var continuousProgressStartMs = 0L
    private var recoveryCount = 0

    fun reset(songKey: String = "", mediaId: String = "", clearRetries: Boolean = true) {
        if (clearRetries || songKey != trackedSongKey) {
            trackedSongKey = songKey
            recoveryCount = 0
        }
        trackedMediaId = mediaId
        lastPositionMs = 0L
        lastBufferedPositionMs = 0L
        stalledSinceMs = 0L
        continuousProgressStartMs = 0L
    }

    fun onSeek(positionMs: Long, nowMs: Long) {
        val pos = positionMs.coerceAtLeast(0L)
        lastPositionMs = pos
        lastBufferedPositionMs = pos
        stalledSinceMs = nowMs
        continuousProgressStartMs = nowMs
    }

    fun observe(
        songKey: String,
        mediaId: String?,
        positionMs: Long,
        playbackState: Int,
        playWhenReady: Boolean,
        suppressed: Boolean,
        nowMs: Long,
        bufferedPositionMs: Long = positionMs,
    ): StallAction {
        if (songKey.isBlank() || mediaId.isNullOrBlank() || !playWhenReady || suppressed || playbackState == Player.STATE_ENDED) {
            stalledSinceMs = 0L
            continuousProgressStartMs = 0L
            return StallAction.None
        }
        val pos = positionMs.coerceAtLeast(0L)
        val buf = bufferedPositionMs.coerceAtLeast(pos)
        if (songKey != trackedSongKey) {
            trackedSongKey = songKey
            trackedMediaId = mediaId
            lastPositionMs = pos
            lastBufferedPositionMs = buf
            stalledSinceMs = nowMs
            continuousProgressStartMs = nowMs
            recoveryCount = 0
            return StallAction.None
        }
        if (mediaId != trackedMediaId) {
            trackedMediaId = mediaId
            lastPositionMs = pos
            lastBufferedPositionMs = buf
            stalledSinceMs = nowMs
            continuousProgressStartMs = nowMs
            return StallAction.None
        }
        if (playbackState == Player.STATE_READY && pos > lastPositionMs + progressEpsilonMs) {
            lastPositionMs = pos
            lastBufferedPositionMs = maxOf(lastBufferedPositionMs, buf)
            stalledSinceMs = nowMs
            if (continuousProgressStartMs == 0L) {
                continuousProgressStartMs = nowMs
            } else if (recoveryCount > 0 && nowMs - continuousProgressStartMs >= stableProgressResetMs) {
                recoveryCount = 0
            }
            return StallAction.None
        }
        if (playbackState == Player.STATE_BUFFERING && buf > lastBufferedPositionMs + progressEpsilonMs) {
            lastBufferedPositionMs = buf
            stalledSinceMs = nowMs
            return StallAction.None
        }
        // Only lower lastPositionMs on valid READY playback; an unexpected IDLE reset reports 0
        // and must preserve the last known playback breakpoint for resume.
        if (playbackState == Player.STATE_READY && pos > 0L && pos < lastPositionMs) {
            lastPositionMs = pos
        }
        if (stalledSinceMs == 0L) {
            stalledSinceMs = nowMs
            return StallAction.None
        }
        val threshold = when (playbackState) {
            Player.STATE_READY -> readyStallMs
            Player.STATE_BUFFERING -> bufferingStallMs
            Player.STATE_IDLE -> idleStallMs
            else -> return StallAction.None
        }
        if (nowMs - stalledSinceMs < threshold) return StallAction.None

        stalledSinceMs = nowMs
        continuousProgressStartMs = 0L
        recoveryCount++
        val resumeAt = if (playbackState == Player.STATE_IDLE) lastPositionMs else maxOf(pos, lastPositionMs)
        return when (recoveryCount) {
            1 -> StallAction.Reconnect(resumeAt)
            2 -> StallAction.Fallback(resumeAt)
            else -> StallAction.GiveUp
        }
    }
}
