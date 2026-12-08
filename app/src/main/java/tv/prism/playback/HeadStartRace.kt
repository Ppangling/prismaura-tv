package tv.prism.playback

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal const val HEAD_START_MS = 2_500L

internal sealed interface RaceOutcome<out T> {
    data class Hit<T>(val value: T) : RaceOutcome<T>
    data object Miss : RaceOutcome<Nothing>
    data class Failed(val cause: Throwable? = null) : RaceOutcome<Nothing>
}

internal sealed interface RaceResult<out T> {
    data class Won<T>(val value: T, val fromPrimary: Boolean) : RaceResult<T>
    data class Exhausted(
        val primary: RaceOutcome<Nothing>,
        val fallback: RaceOutcome<Nothing>?,
    ) : RaceResult<Nothing>
}

private sealed interface RaceEvent<out V> {
    data class PrimaryDone<V>(val outcome: RaceOutcome<V>) : RaceEvent<V>
    data class FallbackDone<V>(val outcome: RaceOutcome<V>) : RaceEvent<V>
    data object HeadStartElapsed : RaceEvent<Nothing>
}

/**
 * Unified "2.5s head-start, never-drop-out, first-valid-finisher-wins" race:
 * - [primary] starts at t = 0 with its full timeout budget (never killed at [headStartMs]).
 * - If [primary] returns [RaceOutcome.Hit] within [headStartMs], [fallback] never starts.
 * - If [primary] finishes with [RaceOutcome.Miss] or [RaceOutcome.Failed] before [headStartMs],
 *   [fallback] starts immediately without waiting out the remaining timer.
 * - If [headStartMs] elapses while [primary] is still running, [primary] keeps running while
 *   [fallback] starts concurrently; whichever finishes first with [RaceOutcome.Hit] wins and
 *   cancels the remaining racer. An early [RaceOutcome.Miss]/[RaceOutcome.Failed] never aborts
 *   the other still-running racer.
 */
internal suspend fun <T> headStartRace(
    headStartMs: Long = HEAD_START_MS,
    enableFallback: Boolean = true,
    primary: suspend () -> RaceOutcome<T>,
    fallback: suspend () -> RaceOutcome<T>,
): RaceResult<T> = coroutineScope {
    if (!enableFallback) {
        return@coroutineScope when (val out = runRacer(primary)) {
            is RaceOutcome.Hit -> RaceResult.Won(out.value, fromPrimary = true)
            is RaceOutcome.Miss -> RaceResult.Exhausted(out, null)
            is RaceOutcome.Failed -> RaceResult.Exhausted(out, null)
        }
    }

    val events = Channel<RaceEvent<T>>(Channel.UNLIMITED)
    val primaryJob = launch {
        events.send(RaceEvent.PrimaryDone(runRacer(primary)))
    }
    val timerJob: Job? = if (headStartMs > 0L) {
        launch {
            delay(headStartMs)
            events.send(RaceEvent.HeadStartElapsed)
        }
    } else null

    var fallbackStarted = false
    var fallbackJob: Job? = if (headStartMs <= 0L) {
        fallbackStarted = true
        launch { events.send(RaceEvent.FallbackDone(runRacer(fallback))) }
    } else null

    fun ensureFallbackStarted() {
        if (!fallbackStarted) {
            fallbackStarted = true
            timerJob?.cancel()
            fallbackJob = launch {
                events.send(RaceEvent.FallbackDone(runRacer(fallback)))
            }
        }
    }

    var primaryDone: RaceOutcome<Nothing>? = null
    var fallbackDone: RaceOutcome<Nothing>? = null

    while (true) {
        when (val event = events.receive()) {
            is RaceEvent.PrimaryDone -> {
                timerJob?.cancel()
                when (val out = event.outcome) {
                    is RaceOutcome.Hit -> {
                        fallbackJob?.cancel()
                        return@coroutineScope RaceResult.Won(out.value, fromPrimary = true)
                    }
                    is RaceOutcome.Miss -> {
                        primaryDone = out
                        ensureFallbackStarted()
                    }
                    is RaceOutcome.Failed -> {
                        primaryDone = out
                        ensureFallbackStarted()
                    }
                }
            }
            RaceEvent.HeadStartElapsed -> {
                if (primaryDone == null) {
                    ensureFallbackStarted()
                }
            }
            is RaceEvent.FallbackDone -> {
                when (val out = event.outcome) {
                    is RaceOutcome.Hit -> {
                        primaryJob.cancel()
                        timerJob?.cancel()
                        return@coroutineScope RaceResult.Won(out.value, fromPrimary = false)
                    }
                    is RaceOutcome.Miss -> fallbackDone = out
                    is RaceOutcome.Failed -> fallbackDone = out
                }
            }
        }
        val p = primaryDone
        val f = fallbackDone
        if (p != null && f != null) {
            timerJob?.cancel()
            return@coroutineScope RaceResult.Exhausted(p, f)
        }
    }
    @Suppress("UNREACHABLE_CODE")
    error("Unreachable")
}

private suspend fun <T> runRacer(block: suspend () -> RaceOutcome<T>): RaceOutcome<T> = try {
    block()
} catch (e: CancellationException) {
    if (!currentCoroutineContext().isActive) throw e
    RaceOutcome.Failed(e)
} catch (t: Throwable) {
    RaceOutcome.Failed(t)
}
