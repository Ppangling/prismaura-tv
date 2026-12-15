package tv.prism

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.prism.lyrics.LyricPayload
import tv.prism.playback.RaceOutcome

class LyricFallbackRaceUnitTest {

    private val timedPrimary = LyricPayload(
        text = "[00:01.00]窗外的月亮\n[00:05.00]照着影子拉长",
        source = "音源",
        sourceId = "plugin",
    )

    private val untimedPrimary = LyricPayload(
        text = "路灯照着影子拉长\n我一个人走回家\n风吹乱了我的头发",
        source = "音源",
        sourceId = "plugin",
    )

    private val timedFallback = LyricPayload(
        text = "[00:01.20]路灯照着影子拉长\n[00:04.80]我一个人走回家",
        source = "酷狗音乐",
        sourceId = "kugou",
    )

    private val untimedFallback = LyricPayload(
        text = "路灯照着影子拉长\n我一个人走回家",
        source = "LRCLIB",
        sourceId = "lrclib",
    )

    private val instrumentalPrimary = LyricPayload(
        text = "[00:00.00]纯音乐，请欣赏",
        source = "音源",
        sourceId = "plugin",
    )

    @Test
    fun timedPrimaryWinsImmediatelyWithoutStartingFallback() = runBlocking {
        var fallbackStarted = false
        val result = resolveLyricRaceWithTimedPreference(
            headStartMs = 200L,
            hasPrimaryLyric = true,
            primary = { RaceOutcome.Hit(timedPrimary) },
            fallback = {
                fallbackStarted = true
                RaceOutcome.Hit(timedFallback)
            },
        )
        assertEquals(timedPrimary, result)
        assertFalse("Fallback should not start when primary returns timed lyrics", fallbackStarted)
    }

    @Test
    fun instrumentalPrimaryWinsImmediatelyWithoutStartingFallback() = runBlocking {
        var fallbackStarted = false
        val result = resolveLyricRaceWithTimedPreference(
            headStartMs = 200L,
            hasPrimaryLyric = true,
            primary = { RaceOutcome.Hit(instrumentalPrimary) },
            fallback = {
                fallbackStarted = true
                RaceOutcome.Hit(timedFallback)
            },
        )
        assertEquals(instrumentalPrimary, result)
        assertFalse(fallbackStarted)
    }

    @Test
    fun untimedPrimaryUpgradesToTimedFallbackWhenAvailable() = runBlocking {
        var fallbackStarted = false
        val result = resolveLyricRaceWithTimedPreference(
            headStartMs = 500L,
            hasPrimaryLyric = true,
            primary = { RaceOutcome.Hit(untimedPrimary) },
            fallback = {
                fallbackStarted = true
                RaceOutcome.Hit(timedFallback)
            },
        )
        assertTrue("Untimed primary should trigger fallback lookup for timed lyrics", fallbackStarted)
        assertEquals(timedFallback, result)
    }

    @Test
    fun untimedPrimaryIsPreservedWhenFallbackMissesOrOnlyHasUntimedLyrics() = runBlocking {
        val whenMiss = resolveLyricRaceWithTimedPreference(
            headStartMs = 100L,
            hasPrimaryLyric = true,
            primary = { RaceOutcome.Hit(untimedPrimary) },
            fallback = { RaceOutcome.Miss },
        )
        assertEquals(untimedPrimary, whenMiss)

        val whenFallbackAlsoUntimed = resolveLyricRaceWithTimedPreference(
            headStartMs = 100L,
            hasPrimaryLyric = true,
            primary = { RaceOutcome.Hit(untimedPrimary) },
            fallback = { RaceOutcome.Hit(untimedFallback) },
        )
        assertEquals(untimedPrimary, whenFallbackAlsoUntimed)

        val whenFallbackFails = resolveLyricRaceWithTimedPreference(
            headStartMs = 100L,
            hasPrimaryLyric = true,
            primary = { RaceOutcome.Hit(untimedPrimary) },
            fallback = { RaceOutcome.Failed() },
        )
        assertEquals(untimedPrimary, whenFallbackFails)
    }

    @Test
    fun untimedFallbackDoesNotCancelInFlightTimedPrimary() = runBlocking {
        val result = resolveLyricRaceWithTimedPreference(
            headStartMs = 30L,
            hasPrimaryLyric = true,
            primary = {
                delay(120L)
                RaceOutcome.Hit(timedPrimary)
            },
            fallback = {
                delay(10L)
                RaceOutcome.Hit(untimedFallback)
            },
        )
        assertEquals(timedPrimary, result)
    }

    @Test
    fun untimedFallbackIsUsedWhenPrimaryHasNoLyrics() = runBlocking {
        val result = resolveLyricRaceWithTimedPreference(
            headStartMs = 100L,
            hasPrimaryLyric = true,
            primary = { RaceOutcome.Miss },
            fallback = { RaceOutcome.Hit(untimedFallback) },
        )
        assertNotNull(result)
        assertEquals(untimedFallback, result)
    }
}
