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

        // Trimmed numeric position queries match cleanly.
        assertTrue(plugin.matchesQuickFind(" 7 ", 7))
        assertTrue(plugin.matchesQuickFind(" 07 ", 7))

        // Fallback when URI(url) throws URISyntaxException (e.g. unescaped spaces in filename).
        val unescapedPlugin = Plugin(
            "space-test",
            "https://example.invalid/common/网易云 音乐.js?token=secret#frag",
            "",
            JSONObject().put("platform", "自定义源"),
            JSONObject(),
        )
        assertTrue(unescapedPlugin.matchesQuickFind("网易云", 3))
        assertFalse(unescapedPlugin.matchesQuickFind("secret", 3))
        assertFalse(unescapedPlugin.matchesQuickFind("frag", 3))
        assertFalse(unescapedPlugin.matchesQuickFind("example", 3))
        assertFalse(unescapedPlugin.matchesQuickFind("common", 3))
    }

    @Test
    fun searchTextKeyMatchesParityWithMatchesSearchHistory() {
        val values = listOf("周杰伦", "七里香", "QQ 音乐2", "Jay Chou - 晴天", "1 2 3")
        val queries = listOf("", "zjl", "qlx", "qqyl2", "jay", "chou", "晴", "12", "jl", "xyz")
        for (value in values) {
            val key = buildSearchTextKey(value)
            for (query in queries) {
                val expected = matchesSearchHistory(value, query)
                val actual = key.matchesNormalized(query.trim().lowercase(java.util.Locale.ROOT))
                org.junit.Assert.assertEquals("value=$value query=$query", expected, actual)
            }
        }
    }
}
