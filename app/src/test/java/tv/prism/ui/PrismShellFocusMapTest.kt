package tv.prism.ui

import androidx.compose.ui.focus.FocusRequester
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PrismShellFocusMapTest {

    @Test
    fun boundedFocusMapPreservesProtectedEntriesUnderEviction() {
        var remembered: FocusRequester? = null
        val map = boundedFocusMap(maxEntries = 3, isProtected = { it === remembered })

        val pinned = FocusRequester()
        remembered = pinned
        map["k0"] = pinned
        map["k1"] = FocusRequester()
        map["k2"] = FocusRequester()
        // Exceeding maxEntries should evict oldest unprotected key ("k1"), not protected "k0".
        map["k3"] = FocusRequester()
        map["k4"] = FocusRequester()

        assertEquals(3, map.size)
        assertSame(pinned, map["k0"])
        assertFalse(map.containsKey("k1"))
        assertFalse(map.containsKey("k2"))
        assertTrue(map.containsKey("k3"))
        assertTrue(map.containsKey("k4"))
    }
}
