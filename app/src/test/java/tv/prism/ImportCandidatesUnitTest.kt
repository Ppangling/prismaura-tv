package tv.prism

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.prism.remote.looksLikeBinaryText
import tv.prism.sources.Plugin

class ImportCandidatesUnitTest {

    private fun plugin(id: String, name: String): Plugin = Plugin(
        id = id,
        url = "",
        source = "",
        metadata = JSONObject().put("name", name).put("importSheet", true),
        variables = JSONObject(),
        enabled = true,
    )

    @Test
    fun selectedTargetFallsBackOnlyToSamePlatform() {
        val neteaseA = plugin("wy-a", "网易云")
        val neteaseB = plugin("wy-b", "网易云音乐")
        val qq = plugin("qq-1", "QQ音乐")
        val capable = listOf(neteaseA, qq, neteaseB)

        val candidates = resolveImportCandidates(capable, "https://music.163.com/playlist?id=123", target = neteaseA)
        assertEquals(listOf("wy-a", "wy-b"), candidates.map { it.id })
    }

    @Test
    fun selectedTargetDoesNotFallBackToDifferentPlatform() {
        val netease = plugin("wy-a", "网易云")
        val qq = plugin("qq-1", "QQ音乐")
        val capable = listOf(netease, qq)

        val candidates = resolveImportCandidates(capable, "https://music.163.com/playlist?id=123", target = netease)
        assertEquals(listOf("wy-a"), candidates.map { it.id })
    }

    @Test
    fun selectedUnknownPlatformTargetDoesNotFallBackToOtherUnknowns() {
        val customA = plugin("c-a", "小众源A")
        val customB = plugin("c-b", "小众源B")
        val qq = plugin("qq-1", "QQ音乐")

        val candidates = resolveImportCandidates(listOf(customA, customB, qq), "12345", target = customA)
        assertEquals(listOf("c-a"), candidates.map { it.id })
    }

    @Test
    fun autoModeWithRecognizedPlatformUrlTriesOnlySamePlatformSources() {
        val neteaseA = plugin("wy-a", "网易云")
        val neteaseB = plugin("wy-b", "netease")
        val qq = plugin("qq-1", "QQ音乐")

        val candidates = resolveImportCandidates(listOf(qq, neteaseA, neteaseB), "https://music.163.com/playlist?id=123", target = null)
        assertEquals(listOf("wy-a", "wy-b"), candidates.map { it.id })
    }

    @Test
    fun autoModeWithPlainNumericIdKeepsAllCapableSources() {
        val netease = plugin("wy-a", "网易云")
        val qq = plugin("qq-1", "QQ音乐")

        val candidates = resolveImportCandidates(listOf(netease, qq), "12345678", target = null)
        assertEquals(listOf("wy-a", "qq-1"), candidates.map { it.id })
    }

    @Test
    fun binaryTextGuardAcceptsJsAndJsonAndRejectsBinaryPayloads() {
        assertFalse(looksLikeBinaryText("module.exports = { platform: '网易云', version: '1.0.0' };\n"))
        assertFalse(looksLikeBinaryText("{\"plugins\":[{\"url\":\"https://example.com/a.js\"}]}\n"))
        assertTrue(looksLikeBinaryText("\u0089PNG\r\n\u001A\n\u0000\u0000\u0000\rIHDR"))
        assertTrue(looksLikeBinaryText("\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008binary"))
    }

    @Test
    fun remotePluginValidationRejectsPhotosAndHtmlWhileAllowingScriptsAndDynamicUrls() {
        tv.prism.sources.Plugins.validateRemotePluginResponse("/plugins/netease.js", "application/javascript; charset=utf-8")
        tv.prism.sources.Plugins.validateRemotePluginResponse("/sub/main.json", "application/json")
        tv.prism.sources.Plugins.validateRemotePluginResponse("/api/subscription", "text/plain; charset=utf-8")

        val rejectedPaths = listOf("/photo.jpg", "/avatar.png", "/clip.mp4", "/archive.zip")
        for (p in rejectedPaths) {
            var threw = false
            try { tv.prism.sources.Plugins.validateRemotePluginPath(p) } catch (_: IllegalArgumentException) { threw = true }
            assertTrue("Expected $p to be rejected", threw)
        }

        val rejectedMimes = listOf("image/jpeg", "image/png", "video/mp4", "text/html; charset=utf-8", "application/pdf")
        for (m in rejectedMimes) {
            var threw = false
            try { tv.prism.sources.Plugins.validateRemotePluginResponse("/download", m) } catch (_: IllegalArgumentException) { threw = true }
            assertTrue("Expected $m to be rejected", threw)
        }
    }

    @Test
    fun reorderPluginsPreservesUnknownTailAndIgnoresStaleOrDuplicateIds() {
        val a = plugin("a", "QQ音乐")
        val b = plugin("b", "网易云")
        val c = plugin("c", "酷狗")
        val d = plugin("d", "咪咕")

        val reordered = tv.prism.sources.reorderPlugins(
            current = listOf(a, b, c, d),
            orderedIds = listOf("c", "stale-id", "a", "c"),
        )
        assertEquals(listOf("c", "a", "b", "d"), reordered.map { it.id })
    }
}
