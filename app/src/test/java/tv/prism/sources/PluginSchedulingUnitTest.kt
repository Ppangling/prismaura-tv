package tv.prism.sources

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginSchedulingUnitTest {
    @Test
    fun getHotSearchUsesBackgroundPriorityWhileInteractiveCatalogAndPlaybackStayHigh() {
        assertEquals(CallPriority.BACKGROUND, priorityForMethod("getHotSearch"))
        assertEquals(CallPriority.PLAYBACK, priorityForMethod("getMediaSource"))
        assertEquals(CallPriority.PLAYBACK, priorityForMethod("getLyric"))
        assertEquals(CallPriority.PLAYBACK, priorityForMethod("getMvSource"))
        assertEquals(CallPriority.CATALOG, priorityForMethod("search"))
        assertEquals(CallPriority.CATALOG, priorityForMethod("getTopLists"))
        assertEquals(CallPriority.CATALOG, priorityForMethod("getRecommendSheetTags"))
        assertEquals(CallPriority.CATALOG, priorityForMethod("getRecommendSheetsByTag"))
    }

    @Test
    fun backgroundConcurrencyAdaptsToWorkerCount() {
        assertEquals(1, PluginWorkers.backgroundConcurrency(1))
        assertEquals(1, PluginWorkers.backgroundConcurrency(2))
        assertEquals(2, PluginWorkers.backgroundConcurrency(3))
        assertEquals(2, PluginWorkers.backgroundConcurrency(4))
    }

    @Test
    fun twoWorkerGateReservesInteractiveSlotDuringBackgroundStorm() = runBlocking {
        val gate = PriorityGate(2)
        val firstBgEntered = CompletableDeferred<Unit>()
        val releaseFirstBg = CompletableDeferred<Unit>()
        val secondBgEntered = CompletableDeferred<Unit>()

        val bg1 = async {
            gate.withPermit(CallPriority.BACKGROUND) {
                firstBgEntered.complete(Unit)
                releaseFirstBg.await()
            }
        }
        firstBgEntered.await()

        val bg2 = async {
            gate.withPermit(CallPriority.BACKGROUND) {
                secondBgEntered.complete(Unit)
            }
        }
        delay(40)
        assertFalse("Second BACKGROUND job must yield the reserved interactive slot", secondBgEntered.isCompleted)

        // Interactive CATALOG (e.g. Discover charts) and PLAYBACK must run immediately without waiting for bg1.
        val discoverRan = gate.withPermit(CallPriority.CATALOG) { "discover-ok" }
        val playbackRan = gate.withPermit(CallPriority.PLAYBACK) { "playback-ok" }
        assertEquals("discover-ok", discoverRan)
        assertEquals("playback-ok", playbackRan)
        assertFalse("bg2 still waits while bg1 occupies the background worker", secondBgEntered.isCompleted)

        releaseFirstBg.complete(Unit)
        bg1.await()
        bg2.await()
        assertTrue(secondBgEntered.isCompleted)
        assertEquals(2, gate.availablePermits())
    }
}
