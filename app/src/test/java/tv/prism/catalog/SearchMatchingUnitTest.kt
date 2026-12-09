package tv.prism.catalog

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchMatchingUnitTest {

    @Test
    fun matchesSearchHistoryHandlesEmptyCaseInsensitiveAndTrimmedQueries() {
        assertTrue(matchesSearchHistory("周杰伦", ""))
        assertTrue(matchesSearchHistory("周杰伦", "   "))
        assertTrue(matchesSearchHistory("Jay Chou - 晴天", "jay"))
        assertTrue(matchesSearchHistory("Jay Chou - 晴天", "  CHOU  "))
        assertTrue(matchesSearchHistory("晴天", "晴"))
        assertFalse(matchesSearchHistory("晴天", "七里香"))
        assertFalse(matchesSearchHistory("Jay Chou", "Eason"))
    }
}
