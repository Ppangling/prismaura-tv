package tv.prism.ui.widgets

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameMillis
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/**
 * Shared vsync-aligned frame clock for playback stage animations and playhead polling.
 *
 * Consumers declare their desired FPS only while actively animating and visible; the clock ticks
 * at `max(activeConsumers)` using `withFrameMillis` (or hybrid `delay` + vsync align below 15fps)
 * so multiple animations never drift out of phase or produce union frame rates higher than needed.
 * Playhead consumers set `runWhileStarted = true` so split-screen visible-but-unfocused windows
 * (e.g., Android 9 car split-screen) keep lyrics moving while decorative motion stays RESUMED-only.
 */
@Stable
internal class AuraFrameClock {
    val frameMs = mutableLongStateOf(SystemClock.uptimeMillis())
    private var nextId = 0
    private val consumers = LinkedHashMap<Int, Pair<Int, Boolean>>(8)
    var targetFps by mutableIntStateOf(0)
        private set
    var runWhileStarted by mutableStateOf(false)
        private set

    fun allocateId(): Int = ++nextId

    fun setDemand(id: Int, fps: Int, whileStarted: Boolean = false) {
        val clamped = fps.coerceAtLeast(0)
        val nextEntry = if (clamped > 0) clamped to whileStarted else null
        val changed = if (nextEntry != null) consumers.put(id, nextEntry) != nextEntry else consumers.remove(id) != null
        if (changed) recompute()
    }

    fun release(id: Int) {
        if (consumers.remove(id) != null) recompute()
    }

    private fun recompute() {
        var maxFps = 0
        var anyStarted = false
        for ((fps, whileStarted) in consumers.values) {
            if (fps > maxFps) maxFps = fps
            if (fps > 0 && whileStarted) anyStarted = true
        }
        if (targetFps != maxFps) targetFps = maxFps
        if (runWhileStarted != anyStarted) runWhileStarted = anyStarted
    }
}

internal val LocalAuraFrameClock = compositionLocalOf<AuraFrameClock?> { null }

/**
 * Vsync-aligned cadence for decorative playback animations (breathing, orbit, vinyl platter, bars).
 * Uses clean divisors of 60Hz (15fps on Lite, 30fps on Standard/Rich) to eliminate 24fps vsync judder.
 */
internal fun decorativeMotionFps(tier: AuraVisualTier): Int =
    if (tier == AuraVisualTier.Lite) 15 else 30

internal fun intervalMsToClockFps(intervalMs: Long): Int = when {
    intervalMs <= 0L -> 60
    intervalMs <= 20L -> 60
    intervalMs <= 36L -> 30
    intervalMs <= 55L -> 20
    intervalMs <= 72L -> 15
    intervalMs <= 90L -> 12
    intervalMs <= 115L -> 10
    intervalMs <= 180L -> 6
    else -> 4
}

private suspend fun runAuraClockLoop(targetFps: Int, onTick: (Long) -> Unit) {
    val minGapMs = (1_000L / targetFps).coerceAtLeast(16L) - 3L
    var lastEmitted = 0L
    if (targetFps >= 15) {
        while (true) {
            withFrameMillis { now ->
                if (lastEmitted == 0L || (now - lastEmitted) >= minGapMs) {
                    lastEmitted = now
                    onTick(now)
                }
            }
        }
    } else {
        val sleepMs = ((1_000L / targetFps) - 16L).coerceAtLeast(16L)
        while (true) {
            withFrameMillis { now -> onTick(now) }
            delay(sleepMs)
        }
    }
}

@Composable
internal fun ProvideAuraFrameClock(
    active: Boolean,
    content: @Composable () -> Unit,
) {
    val clock = remember { AuraFrameClock() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(clock, active, lifecycle) {
        if (!active) return@LaunchedEffect
        snapshotFlow { clock.targetFps to clock.runWhileStarted }.collectLatest { (fps, whileStarted) ->
            if (fps <= 0) return@collectLatest
            val minState = if (whileStarted) Lifecycle.State.STARTED else Lifecycle.State.RESUMED
            lifecycle.repeatOnLifecycle(minState) {
                runAuraClockLoop(fps) { now -> clock.frameMs.longValue = now }
            }
        }
    }
    CompositionLocalProvider(LocalAuraFrameClock provides clock, content = content)
}

@Composable
internal fun ProvideAuraFrameClockIfAbsent(
    active: Boolean,
    content: @Composable () -> Unit,
) {
    if (LocalAuraFrameClock.current != null) content() else ProvideAuraFrameClock(active, content)
}

/**
 * Returns a vsync-aligned monotonic frame timestamp (ms) driven by [LocalAuraFrameClock] when
 * available, or a standalone vsync-aligned loop outside the player host.
 */
@Composable
internal fun rememberAuraFrameTimeMs(
    active: Boolean,
    targetFps: Int,
    runWhileStarted: Boolean = false,
): State<Long> {
    val shared = LocalAuraFrameClock.current
    if (shared != null) {
        val consumerId = remember(shared) { shared.allocateId() }
        val effectiveFps = if (active) targetFps.coerceAtLeast(0) else 0
        DisposableEffect(shared, consumerId) {
            onDispose { shared.release(consumerId) }
        }
        SideEffect {
            shared.setDemand(consumerId, effectiveFps, whileStarted = runWhileStarted)
        }
        return shared.frameMs
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val localMs = remember { mutableLongStateOf(SystemClock.uptimeMillis()) }
    LaunchedEffect(active, targetFps, runWhileStarted, lifecycle) {
        if (!active || targetFps <= 0) return@LaunchedEffect
        val minState = if (runWhileStarted) Lifecycle.State.STARTED else Lifecycle.State.RESUMED
        lifecycle.repeatOnLifecycle(minState) {
            runAuraClockLoop(targetFps) { now -> localMs.longValue = now }
        }
    }
    return localMs
}
