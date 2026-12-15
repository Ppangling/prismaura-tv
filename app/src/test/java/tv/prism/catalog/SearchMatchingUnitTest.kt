package tv.prism.catalog

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.prism.sources.Plugin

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

    @Test
    fun legacyInitialsMatchPrefixesAndMixedNamesWithoutInventingFullPinyin() {
        assertTrue(matchesSearchHistory("周杰伦", " ZJL "))
        assertTrue(matchesSearchHistory("七里香", "qlx"))
        assertTrue(matchesSearchHistory("西湖", "xh"))
        assertTrue(matchesSearchHistory("网易云音乐", "wyy"))
        assertTrue(matchesSearchHistory("QQ 音乐2", "qqyl2"))
        assertFalse(matchesSearchHistory("周杰伦", "jl"))
        assertFalse(matchesSearchHistory("周杰伦", "zhou"))
        assertFalse(matchesSearchHistory("周杰伦", "zjll"))
    }

    @Test
    fun sourceQuickFindUsesMetadataAndScriptNameButIgnoresUrlNoise() {
        val plugin = Plugin(
            "test", "https://example.invalid/common/%71q_v1.9.52.JS?token=secret#frag", "",
            JSONObject().put("platform", "酷狗音乐").put("version", "2.8.3").put("author", "周杰伦"),
            JSONObject(),
        )
        for (q in listOf("07", "酷狗", "kugou", "kg", "2.8", "zjl", "qq_v1.9.52")) {
            assertTrue(q, plugin.matchesQuickFind(q, 7))
        }
        for (q in listOf("17", "https", "example", "common", ".js", "secret", "frag")) {
            assertFalse(q, plugin.matchesQuickFind(q, 7))
        }
        assertFalse(plugin.copy(url = "https://example.invalid").matchesQuickFind("example", 7))
    }
}
