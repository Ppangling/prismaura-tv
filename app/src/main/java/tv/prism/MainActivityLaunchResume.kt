package tv.prism

import android.net.ConnectivityManager
import android.os.SystemClock
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tv.prism.library.Song
import tv.prism.playback.ActiveQueue
import tv.prism.playback.PlaybackPhase

// A local server does not need Android's internet validation. Unknown connectivity should
// still get a normal attempt, as should local files.
internal fun MainActivity.networkDisconnected(): Boolean {
    val manager = getSystemService(ConnectivityManager::class.java) ?: return false
    return try {
        manager.activeNetwork == null
    } catch (_: SecurityException) {
        false
    }
}

internal fun MainActivity.restorePlayback(at: Long, retryPlayback: Boolean, wasPlaying: Boolean) {
    val autoplay = shouldAutoResumeOnLaunch(retryPlayback, autoResume, activeMv != null, wasPlaying)
    val song = queue.getOrNull(queueIndex) ?: return
    if (!retryPlayback && song.pluginId != "local") {
        if (autoplay) {
            launchRetryUntil = SystemClock.elapsedRealtime() + 15_000L
            launchRetries = 0
        }
        if (networkDisconnected()) {
            if (autoplay) waitForLaunchNetwork(song, at) else playbackPhase = PlaybackPhase.Idle
            return
        }
    }
    playAt(queueIndex, openPlayer = false, autoplay = autoplay, startAt = at, allowAutoSkip = false)
}

/** Only a cold launch may retry. A pause, queue change or new play request supersedes it. */
internal fun MainActivity.waitForLaunchNetwork(song: Song, at: Long): Boolean {
    val entry = ActiveQueue.entryIdAt(queueIndex) ?: return false
    if (launchRetries >= 2 || SystemClock.elapsedRealtime() >= launchRetryUntil) return false
    val retry = ++launchRetries
    val token = resolvePlayIntent.begin(true)
    playbackPhase = PlaybackPhase.WaitingForNetwork
    playbackDetail = ""
    reportPlayback(playbackPhase.message)
    resolving = lifecycleScope.launch {
        try {
            delay(retry * 1000L)
            while (networkDisconnected() && SystemClock.elapsedRealtime() < launchRetryUntil) delay(1000)
            if (!ActiveQueue.isActiveHost(hostId) || playbackPhase != PlaybackPhase.WaitingForNetwork) return@launch
            if (activeMv != null || exitingAfterResumeSave || ActiveQueue.entryIdAt(queueIndex) != entry) {
                playbackPhase = PlaybackPhase.Idle
                return@launch
            }
            if (networkDisconnected()) {
                showPlaybackFailure(song, "网络未连接，请联网后重试")
            } else {
                playAt(queueIndex, openPlayer = false, autoplay = true, startAt = at, restart = true, allowAutoSkip = false)
            }
        } finally {
            resolvePlayIntent.clear(token)
        }
    }
    return true
}
