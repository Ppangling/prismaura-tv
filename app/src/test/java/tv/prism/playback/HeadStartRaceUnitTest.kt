package tv.prism.playback

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HeadStartRaceUnitTest {

    @Test
    fun fastPrimaryWinsBeforeHeadStartWithoutStartingFallback() = runTest {
        var fallbackStarted = false

        val result = headStartRace(
            headStartMs = 2_500L,
            primary = {
                delay(400L)
                RaceOutcome.Hit("primary-fast")
            },
            fallback = {
                fallbackStarted = true
                delay(100L)
                RaceOutcome.Hit("fallback")
            },
        )

        assertEquals(RaceResult.Won("primary-fast", fromPrimary = true), result)
        assertFalse(fallbackStarted)
        assertEquals(400L, currentTime)
    }

    @Test
    fun slowPrimaryTriggersConcurrentFallbackWithoutKillingPrimaryAndPrimaryWins() = runTest {
        var fallbackStartedAt = -1L
        var fallbackCancelled = false
        var primaryCancelled = false

        val result = headStartRace(
            headStartMs = 2_500L,
            primary = {
                try {
                    delay(3_000L)
                    RaceOutcome.Hit("primary-late")
                } catch (e: CancellationException) {
                    primaryCancelled = true
                    throw e
                }
            },
            fallback = {
                fallbackStartedAt = currentTime
                try {
                    delay(2_000L)
                    RaceOutcome.Hit("fallback-slower")
                } catch (e: CancellationException) {
                    fallbackCancelled = true
                    throw e
                }
            },
        )

        assertEquals(RaceResult.Won("primary-late", fromPrimary = true), result)
        assertEquals(2_500L, fallbackStartedAt)
        assertEquals(3_000L, currentTime)
        assertFalse(primaryCancelled)
        assertTrue(fallbackCancelled)
    }

    @Test
    fun slowPrimaryTriggersConcurrentFallbackAndFallbackWins() = runTest {
        var fallbackStartedAt = -1L
        var primaryCancelled = false

        val result = headStartRace(
            headStartMs = 2_500L,
            primary = {
                try {
                    delay(10_000L)
                    RaceOutcome.Hit("primary-too-slow")
                } catch (e: CancellationException) {
                    primaryCancelled = true
                    throw e
                }
            },
            fallback = {
                fallbackStartedAt = currentTime
                delay(350L)
                RaceOutcome.Hit("fallback-wins")
            },
        )

        assertEquals(RaceResult.Won("fallback-wins", fromPrimary = false), result)
        assertEquals(2_500L, fallbackStartedAt)
        assertEquals(2_850L, currentTime)
        assertTrue(primaryCancelled)
    }

    @Test
    fun earlyPrimaryMissImmediatelyLaunchesFallbackWithoutWaitingHeadStart() = runTest {
        var fallbackStartedAt = -1L

        val result = headStartRace(
            headStartMs = 2_500L,
            primary = {
                delay(120L)
                RaceOutcome.Miss
            },
            fallback = {
                fallbackStartedAt = currentTime
                delay(180L)
                RaceOutcome.Hit("fallback-immediate")
            },
        )

        assertEquals(RaceResult.Won("fallback-immediate", fromPrimary = false), result)
        assertEquals(120L, fallbackStartedAt)
        assertEquals(300L, currentTime)
    }

    @Test
    fun earlyPrimaryExceptionConvertsToFailedAndImmediatelyLaunchesFallback() = runTest {
        var fallbackStartedAt = -1L

        val result = headStartRace(
            headStartMs = 2_500L,
            primary = {
                delay(150L)
                throw IllegalStateException("primary boom")
            },
            fallback = {
                fallbackStartedAt = currentTime
                delay(100L)
                RaceOutcome.Hit("recovered")
            },
        )

        assertEquals(RaceResult.Won("recovered", fromPrimary = false), result)
        assertEquals(150L, fallbackStartedAt)
        assertEquals(250L, currentTime)
    }

    @Test
    fun earlyFallbackMissAfterHeadStartDoesNotAbortRunningPrimary() = runTest {
        var fallbackStartedAt = -1L

        val result = headStartRace(
            headStartMs = 2_500L,
            primary = {
                delay(4_200L)
                RaceOutcome.Hit("primary-eventually-ready")
            },
            fallback = {
                fallbackStartedAt = currentTime
                delay(200L)
                RaceOutcome.Miss
            },
        )

        assertEquals(RaceResult.Won("primary-eventually-ready", fromPrimary = true), result)
        assertEquals(2_500L, fallbackStartedAt)
        assertEquals(4_200L, currentTime)
    }

    @Test
    fun bothExhaustedReturnsBothPrimaryAndFallbackOutcomes() = runTest {
        val result = headStartRace<String>(
            headStartMs = 2_500L,
            primary = {
                delay(200L)
                RaceOutcome.Miss
            },
            fallback = {
                delay(300L)
                throw RuntimeException("fallback-network-error")
            },
        )

        assertTrue(result is RaceResult.Exhausted)
        val exhausted = result as RaceResult.Exhausted
        assertEquals(RaceOutcome.Miss, exhausted.primary)
        assertTrue(exhausted.fallback is RaceOutcome.Failed)
        assertEquals("fallback-network-error", (exhausted.fallback as RaceOutcome.Failed).cause?.message)
        assertEquals(500L, currentTime)
    }

    @Test
    fun disableFallbackNeverInvokesFallbackEvenWhenPrimaryFails() = runTest {
        var fallbackCalled = false

        val result = headStartRace<String>(
            headStartMs = 2_500L,
            enableFallback = false,
            primary = {
                delay(100L)
                RaceOutcome.Failed(IllegalArgumentException("no stream"))
            },
            fallback = {
                fallbackCalled = true
                RaceOutcome.Hit("should-not-run")
            },
        )

        assertFalse(fallbackCalled)
        assertTrue(result is RaceResult.Exhausted)
        val exhausted = result as RaceResult.Exhausted
        assertTrue(exhausted.primary is RaceOutcome.Failed)
        assertNull(exhausted.fallback)
    }

    @Test
    fun zeroHeadStartLaunchesPrimaryAndFallbackConcurrentlyAtT0() = runTest {
        var fallbackStartedAt = -1L

        val result = headStartRace(
            headStartMs = 0L,
            primary = {
                delay(500L)
                RaceOutcome.Hit("primary")
            },
            fallback = {
                fallbackStartedAt = currentTime
                delay(100L)
                RaceOutcome.Hit("fallback")
            },
        )

        assertEquals(RaceResult.Won("fallback", fromPrimary = false), result)
        assertEquals(0L, fallbackStartedAt)
        assertEquals(100L, currentTime)
    }
}
