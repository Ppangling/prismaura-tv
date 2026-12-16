package tv.prism.remote

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.prism.library.Song

class RemoteSnapshotNextTrackUnitTest {
    private fun song(id: String): Song = Song(
        pluginId = "test",
        sourceName = "Test",
        data = JSONObject().put("id", id).put("title", "Song $id").put("artist", "Artist $id"),
    )

    @Test
    fun repeatOnePredictsCurrentTrackEvenForSingleItemQueue() {
        val s1 = song("1")
        val (next, isRepeatOne) = predictNextPlaybackSong(
            queue = listOf(s1),
            order = listOf(0),
            cursor = 0,
            mode = "repeat_one",
            radioActive = false,
        )
        assertEquals(s1.key, next?.key)
        assertTrue(isRepeatOne)
    }

    @Test
    fun shuffleWrapsAtQueueEndMatchingPlaybackRecovery() {
        val s1 = song("1")
        val s2 = song("2")
        val s3 = song("3")
        val (next, isRepeatOne) = predictNextPlaybackSong(
            queue = listOf(s1, s2, s3),
            order = listOf(2, 0, 1),
            cursor = 2,
            mode = "shuffle",
            radioActive = false,
        )
        assertEquals(s3.key, next?.key)
        assertFalse(isRepeatOne)
    }

    @Test
    fun sequentialReturnsNullAtQueueEndWhileRepeatAllWraps() {
        val s1 = song("1")
        val s2 = song("2")
        val (seqNext, seqRepeat) = predictNextPlaybackSong(
            queue = listOf(s1, s2),
            order = listOf(0, 1),
            cursor = 1,
            mode = "sequential",
            radioActive = false,
        )
        assertNull(seqNext)
        assertFalse(seqRepeat)

        val (allNext, allRepeat) = predictNextPlaybackSong(
            queue = listOf(s1, s2),
            order = listOf(0, 1),
            cursor = 1,
            mode = "repeat_all",
            radioActive = false,
        )
        assertEquals(s1.key, allNext?.key)
        assertFalse(allRepeat)
    }

    @Test
    fun radioModeOverridesRepeatOnePrediction() {
        val s1 = song("1")
        val s2 = song("2")
        val (next, isRepeatOne) = predictNextPlaybackSong(
            queue = listOf(s1, s2),
            order = listOf(0, 1),
            cursor = 0,
            mode = "repeat_one",
            radioActive = true,
        )
        assertEquals(s2.key, next?.key)
        assertFalse(isRepeatOne)
    }
}
