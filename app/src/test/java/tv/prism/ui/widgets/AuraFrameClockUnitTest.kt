package tv.prism.ui.widgets

import org.junit.Assert.assertEquals
import org.junit.Test

class AuraFrameClockUnitTest {

    @Test
    fun demandTracksMaxActiveConsumerAndStopsWhenReleased() {
        val clock = AuraFrameClock()
        assertEquals(0, clock.targetFps)

        val breathId = clock.allocateId()
        val barsId = clock.allocateId()
        val lyricId = clock.allocateId()

        clock.setDemand(breathId, 30)
        assertEquals(30, clock.targetFps)

        clock.setDemand(barsId, 15)
        assertEquals(30, clock.targetFps)

        clock.setDemand(lyricId, 60, whileStarted = true)
        assertEquals(60, clock.targetFps)
        assertEquals(true, clock.runWhileStarted)

        clock.setDemand(lyricId, 0, whileStarted = true)
        assertEquals(30, clock.targetFps)
        assertEquals(false, clock.runWhileStarted)

        clock.release(breathId)
        assertEquals(15, clock.targetFps)

        clock.release(barsId)
        assertEquals(0, clock.targetFps)
    }

    @Test
    fun cadenceHelpersMapTiersAndIntervalsToVsyncFriendlyFps() {
        assertEquals(15, decorativeMotionFps(AuraVisualTier.Lite))
        assertEquals(30, decorativeMotionFps(AuraVisualTier.Standard))
        assertEquals(30, decorativeMotionFps(AuraVisualTier.Rich))

        assertEquals(60, intervalMsToClockFps(0L))
        assertEquals(30, intervalMsToClockFps(33L))
        assertEquals(20, intervalMsToClockFps(50L))
        assertEquals(12, intervalMsToClockFps(80L))
        assertEquals(10, intervalMsToClockFps(100L))
        assertEquals(6, intervalMsToClockFps(160L))
        assertEquals(4, intervalMsToClockFps(250L))
    }
}
