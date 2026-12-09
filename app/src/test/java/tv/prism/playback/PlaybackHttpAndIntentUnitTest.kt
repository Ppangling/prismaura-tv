package tv.prism.playback

import androidx.media3.common.C
import androidx.media3.datasource.HttpUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackHttpAndIntentUnitTest {

    @Test
    fun resolvePlayIntentTracksPauseAndResumeDuringAsyncResolve() {
        val observed = mutableListOf<Boolean?>()
        val intent = ResolvePlayIntent { observed += it }

        val token = intent.begin(autoplay = true)
        assertTrue(intent.active)
        assertTrue(intent.playWhenResolved)
        assertEquals(listOf<Boolean?>(true), observed)

        // User pauses while slow source is still resolving.
        assertEquals(false, intent.setIntent(false))
        assertFalse(intent.playWhenResolved)

        // Final resolution must honor the pause instead of blasting audio.
        assertFalse(intent.consume(token, fallback = true))
        assertFalse(intent.active)
        assertEquals(listOf<Boolean?>(true, false, null), observed)
    }

    @Test
    fun resolvePlayIntentSupportsPauseThenResumeAndColdStartResume() {
        val intent = ResolvePlayIntent()

        val token1 = intent.begin(autoplay = true)
        assertEquals(false, intent.toggle())
        assertEquals(true, intent.toggle())
        assertTrue(intent.consume(token1, fallback = false))

        // Cold-start paused load resumed by user while still resolving.
        val token2 = intent.begin(autoplay = false)
        assertFalse(intent.playWhenResolved)
        assertEquals(true, intent.setIntent(true))
        assertTrue(intent.consume(token2, fallback = false))

        // Inactive intent ignores stray toggles.
        assertNull(intent.toggle())
        assertNull(intent.setIntent(false))
    }

    @Test
    fun resolvePlayIntentStaleTokenCannotClearNewerResolve() {
        val intent = ResolvePlayIntent()

        val oldToken = intent.begin(autoplay = true)
        val newToken = intent.begin(autoplay = true)
        intent.setIntent(false)

        // Late finally/cleanup of cancelled old resolve must not clobber newer resolve.
        intent.clear(oldToken)
        assertTrue(intent.active)
        assertFalse(intent.playWhenResolved)

        // Consuming with stale token falls back without touching active newer intent.
        assertTrue(intent.consume(oldToken, fallback = true))
        assertTrue(intent.active)

        assertFalse(intent.consume(newToken, fallback = true))
        assertFalse(intent.active)
    }

    @Test
    fun http416ContentRangeDocumentSizeMatchesExactEof() {
        assertEquals(1024L, HttpUtil.getDocumentSize("bytes */1024"))
        assertEquals(0L, HttpUtil.getDocumentSize("bytes */0"))
        assertEquals(C.LENGTH_UNSET.toLong(), HttpUtil.getDocumentSize("bytes */*"))
    }
}
