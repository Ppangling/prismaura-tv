package tv.prism

import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.SystemClock
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import tv.prism.library.Song
import tv.prism.playback.ActiveQueue
import tv.prism.playback.PlaybackPhase

private const val NETWORK_WAIT_MS = 30_000L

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
        // While offline there is no prepared player to supply the saved track's duration.
        durationMs = (song.durationSeconds * 1000).toLong().coerceAtLeast(0L)
        if (autoplay) {
            launchRetryUntil = SystemClock.elapsedRealtime() + NETWORK_WAIT_MS
            launchRetries = 0
            if (waitForPlaybackNetwork(song, at)) return
        } else if (networkDisconnected()) {
            playbackPhase = PlaybackPhase.Idle
            return
        }
    }
    playAt(queueIndex, openPlayer = false, autoplay = autoplay, startAt = at, allowAutoSkip = false)
}

// Register only during an outage. Registration also reports an already-available
// default network, closing the gap between the offline check and registration.
private suspend fun MainActivity.awaitPlaybackNetwork() {
    val manager = getSystemService(ConnectivityManager::class.java) ?: return
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
        val available = CompletableDeferred<Unit>()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                available.complete(Unit)
            }
        }
        val registered = try {
            manager.registerDefaultNetworkCallback(callback)
            true
        } catch (_: RuntimeException) {
            false
        }
        if (registered) {
            try {
                available.await()
            } finally {
                manager.unregisterNetworkCallback(callback)
            }
            return
        }
    }
    // API 23 or a device that refused callback registration.
    while (networkDisconnected()) delay(1_000L)
}

internal fun MainActivity.waitForPlaybackNetwork(song: Song, at: Long, temporaryFailure: Boolean = false): Boolean {
    if (song.pluginId == "local" || activeMv != null || exitingAfterResumeSave) return false
    val entry = ActiveQueue.entryIdAt(queueIndex) ?: return false
    val offline = networkDisconnected()
    val launching = launchRetryUntil != 0L
    // Preserve the bounded cold-start retries while the network is coming up.
    // During playback only a confirmed outage warrants waiting, once per interruption.
    val now = SystemClock.elapsedRealtime()
    val deadline = if (launching) {
        if ((!offline && !temporaryFailure) || launchRetries >= 2 || now >= launchRetryUntil) return false
        launchRetries++
        launchRetryUntil
    } else {
        if (!offline || suppressLaunchAutoSkip) return false
        now + NETWORK_WAIT_MS
    }
    if (ActiveQueue.attempt.item != null) resetStream(controller)
    positionMs = at
    val token = resolvePlayIntent.begin(true)
    playbackPhase = PlaybackPhase.WaitingForNetwork
    playbackDetail = ""
    reportPlayback(playbackPhase.message)
    resolving = lifecycleScope.launch {
        try {
            withTimeoutOrNull(deadline - now) {
                if (!offline) delay(launchRetries * 1_000L)
                if (offline || networkDisconnected()) awaitPlaybackNetwork()
            }
            if (!ActiveQueue.isActiveHost(hostId) || playbackPhase != PlaybackPhase.WaitingForNetwork) return@launch
            if (activeMv != null || exitingAfterResumeSave || ActiveQueue.entryIdAt(queueIndex) != entry ||
                !resolvePlayIntent.consume(token, fallback = false)) {
                playbackPhase = PlaybackPhase.Idle
                return@launch
            }
            if (SystemClock.elapsedRealtime() >= deadline || networkDisconnected()) {
                showPlaybackFailure(song, "网络未连接，请联网后重试")
            } else {
                playAt(queueIndex, openPlayer = false, startAt = at, sourceSong = ephemeralSourceOverride(),
                    restart = true, allowAutoSkip = false)
            }
        } finally {
            resolvePlayIntent.clear(token)
        }
    }
    return true
}
