package tv.prism.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackOrderUnitTest {

    @Test
    fun sequentialUpdatedBuildsIdentityAndAppends() {
        val initial = PlaybackOrder().updated(listOf("A", "B"))
        assertEquals(listOf(0, 1), initial.indices)

        val unchanged = initial.updated(listOf("A", "B"))
        assertSame(initial, unchanged)

        val appended = initial.updated(listOf("A", "B", "C"))
        assertEquals(listOf(0, 1, 2), appended.indices)
    }

    @Test
    fun randomizedPlacesCurrentFirstAndContainsAllIndicesOnce() {
        val keys = listOf("A", "B", "C", "D", "E")
        val order = PlaybackOrder().updated(keys).randomized(current = 3)

        assertEquals(5, order.indices.size)
        assertEquals(3, order.indices.first())
        assertEquals(setOf(0, 1, 2, 3, 4), order.indices.toSet())
    }

    @Test
    fun randomizedWithInvalidCurrentStillProducesFullPermutation() {
        val keys = listOf("A", "B", "C")
        val order = PlaybackOrder().updated(keys).randomized(current = -1)

        assertEquals(setOf(0, 1, 2), order.indices.toSet())
    }

    @Test
    fun duplicateEntriesPreserveRandomOrderWhenAppendingAndShifting() {
        val keys = listOf("A", "B", "A")
        val ids = listOf("e1", "e2", "e3")
        val shuffled = PlaybackOrder()
            .updated(keys, ids)
            .restored(saved = listOf(2, 0, 1), current = 2, shuffle = true)
        assertEquals(listOf(2, 0, 1), shuffled.indices)

        // Appending C preserves [A2, A1, B] -> [2, 0, 1] and places C at the tail [3].
        val appended = shuffled.updated(
            nextKeys = listOf("A", "B", "A", "C"),
            nextEntryIds = listOf("e1", "e2", "e3", "e4"),
        )
        assertEquals(listOf(2, 0, 1, 3), appended.indices)

        // Prepending X shifts existing entryIds cleanly without swapping A1 and A2.
        val prepended = shuffled.updated(
            nextKeys = listOf("X", "A", "B", "A"),
            nextEntryIds = listOf("e0", "e1", "e2", "e3"),
        )
        assertEquals(listOf(3, 1, 2, 0), prepended.indices)
    }

    @Test
    fun duplicateEntriesRemovedByExactIndexUpdatesPermutationWithoutSwapping() {
        val base = PlaybackOrder()
            .updated(listOf("A", "B", "A"), listOf("e1", "e2", "e3"))
            .restored(saved = listOf(2, 0, 1), current = 2, shuffle = true)

        // Removing first duplicate (index 0 = A1) keeps A2 (now index 1) ahead of B (now index 0).
        val afterRemoveFirstA = base.removedAt(0)
        assertEquals(listOf(1, 0), afterRemoveFirstA.indices)

        // Removing second duplicate (index 2 = A2) keeps A1 (index 0) ahead of B (index 1).
        val afterRemoveSecondA = base.removedAt(2)
        assertEquals(listOf(0, 1), afterRemoveSecondA.indices)

        // Out-of-range removal is a no-op.
        assertSame(base, base.removedAt(-1))
        assertSame(base, base.removedAt(3))
    }

    @Test
    fun restoredValidatesPermutationAndFallsBackSafely() {
        val base = PlaybackOrder().updated(listOf("A", "B", "C"))

        val valid = base.restored(saved = listOf(2, 0, 1), current = 2, shuffle = false)
        assertEquals(listOf(2, 0, 1), valid.indices)

        // Invalid saved list with shuffle=false retains current order.
        assertSame(base, base.restored(saved = listOf(0, 0, 1), current = 1, shuffle = false))
        assertSame(base, base.restored(saved = listOf(0, 1), current = 1, shuffle = false))
        assertSame(base, base.restored(saved = listOf(0, 1, 9), current = 1, shuffle = false))

        // Invalid saved list with shuffle=true produces a fresh randomized permutation starting at current.
        val reshuffled = base.restored(saved = listOf(9, 9, 9), current = 1, shuffle = true)
        assertEquals(1, reshuffled.indices.first())
        assertEquals(setOf(0, 1, 2), reshuffled.indices.toSet())
    }

    @Test
    fun placedMovesIndexNextAfterCurrentOrToTail() {
        val order = PlaybackOrder()
            .updated(listOf("A", "B", "C", "D"))
            .restored(saved = listOf(2, 0, 3, 1), current = 2, shuffle = true)

        // Place index 1 immediately after current (2).
        val playNext = order.placed(index = 1, current = 2, next = true)
        assertEquals(listOf(2, 1, 0, 3), playNext.indices)

        // Place index 0 at the end.
        val appendEnd = order.placed(index = 0, current = 2, next = false)
        assertEquals(listOf(2, 3, 1, 0), appendEnd.indices)

        // Placing current onto itself or out-of-range index is a no-op.
        assertSame(order, order.placed(index = 2, current = 2, next = true))
        assertSame(order, order.placed(index = 99, current = 2, next = true))
    }

    @Test
    fun nextAndPreviousCyclingFollowsShuffledIndices() {
        val order = PlaybackOrder()
            .updated(listOf("A", "B", "C", "D"))
            .restored(saved = listOf(3, 1, 0, 2), current = 3, shuffle = true)
        val seq = order.indices

        fun nextQueueIndex(currentQueueIndex: Int): Int {
            val pos = seq.indexOf(currentQueueIndex)
            return seq[(pos + 1) % seq.size]
        }

        fun prevQueueIndex(currentQueueIndex: Int): Int {
            val pos = seq.indexOf(currentQueueIndex)
            return seq[(pos - 1 + seq.size) % seq.size]
        }

        val forwardVisited = mutableListOf(3)
        repeat(seq.size) { forwardVisited += nextQueueIndex(forwardVisited.last()) }
        assertEquals(listOf(3, 1, 0, 2, 3), forwardVisited)

        val backwardVisited = mutableListOf(3)
        repeat(seq.size) { backwardVisited += prevQueueIndex(backwardVisited.last()) }
        assertEquals(listOf(3, 2, 0, 1, 3), backwardVisited)
    }

    @Test
    fun playbackModeFromIdMapsAllKnownModesAndRejectsUnknown() {
        assertEquals(PlaybackMode.SEQUENTIAL, PlaybackMode.fromId("sequential"))
        assertEquals(PlaybackMode.REPEAT_ALL, PlaybackMode.fromId("repeat_all"))
        assertEquals(PlaybackMode.REPEAT_ONE, PlaybackMode.fromId("repeat_one"))
        assertEquals(PlaybackMode.SHUFFLE, PlaybackMode.fromId("shuffle"))
        assertNull(PlaybackMode.fromId(null))
        assertNull(PlaybackMode.fromId(""))
        assertNull(PlaybackMode.fromId("random"))
        assertTrue(PlaybackMode.entries.all { PlaybackMode.fromId(it.id) == it })
    }
}
