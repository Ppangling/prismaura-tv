package tv.prism

import android.content.ContextWrapper
import androidx.media3.common.C
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.prism.library.MusicFreeImportResult
import tv.prism.library.Song
import tv.prism.playback.ActiveQueue
import tv.prism.playback.recoveryDurationAccepted
import tv.prism.playback.resolveHttpRangeHeader
import tv.prism.remote.PhoneRemoteCommands
import tv.prism.remote.PhoneRemoteSnapshot
import tv.prism.sources.Plugin
import tv.prism.sources.PluginClient
import tv.prism.sources.PluginReplacement
import tv.prism.sources.Plugins
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors

class PreReleaseAuditUnitTest {

    private fun song(id: String, title: String = "Song-$id", duration: Double = 240.0, pluginId: String = "p1"): Song =
        Song(
            pluginId = pluginId,
            data = JSONObject()
                .put("id", id)
                .put("title", title)
                .put("artist", "Artist")
                .put("duration", duration),
        )

    @Test
    fun resolveHttpRangeHeaderOverridesPluginZeroRangeOnSeekWhileKeepingInitialZeroRange() {
        val pluginHeaders = mapOf("range" to "bytes=0-", "Referer" to "https://www.bilibili.com/")
        // Initial open at offset 0 with unbounded length preserves plugin's Range: bytes=0-
        assertEquals("bytes=0-", resolveHttpRangeHeader(pluginHeaders, 0L, C.LENGTH_UNSET.toLong()))
        // Seek or MP4 trailing-moov / QMC2 offset read MUST override plugin's Range: bytes=0-!
        assertEquals("bytes=4096-", resolveHttpRangeHeader(pluginHeaders, 4096L, C.LENGTH_UNSET.toLong()))
        assertEquals("bytes=1024-2047", resolveHttpRangeHeader(pluginHeaders, 1024L, 1024L))
        // Without plugin Range header, offset 0 sends no Range header.
        assertNull(resolveHttpRangeHeader(emptyMap(), 0L, C.LENGTH_UNSET.toLong()))
    }

    @Test
    fun activeQueueShuffleEnqueueDeduplicatesUpcomingAtLowerArrayIndexWithoutErasingPlayedHistory() {
        val s0 = song("0")
        val s1 = song("1")
        val s2 = song("2")
        val s3 = song("3")
        try {
            ActiveQueue.replace(listOf(s0, s1, s2, s3), start = 2, radioMode = false, shuffle = true)
            // Deterministic shuffle order: [2 (played), 3 (current), 0 (upcoming), 1 (upcoming)]
            ActiveQueue.order = ActiveQueue.order.restored(listOf(2, 3, 0, 1), current = 2, shuffle = true)
            ActiveQueue.index = 3

            // 1. Promoting upcoming s0 (at array index 0 < current index 3!) to play next
            //    MUST NOT create a duplicate s0 in the queue!
            val pos = ActiveQueue.enqueueEntry(s0, next = true)
            assertTrue(pos >= 0)
            assertEquals(
                "Upcoming song at array index < current must be deduplicated in shuffle mode",
                4,
                ActiveQueue.songs.size,
            )
            assertEquals("s3 must remain the active playing track", "p1:3", ActiveQueue.songs[ActiveQueue.index].key)
            val orderKeys = ActiveQueue.order.indices.map { ActiveQueue.songs[it].key }
            assertEquals(listOf("p1:2", "p1:3", "p1:0", "p1:1"), orderKeys)

            // 2. Now test already-played track at array index > current:
            //    Reset to [s0, s1, s2, s3] with shuffle order [3 (played), 1 (current), 0 (upcoming), 2 (upcoming)]
            ActiveQueue.replace(listOf(s0, s1, s2, s3), start = 3, radioMode = false, shuffle = true)
            ActiveQueue.order = ActiveQueue.order.restored(listOf(3, 1, 0, 2), current = 3, shuffle = true)
            ActiveQueue.index = 1
            // Re-enqueuing already-played s3 (at array index 3 > current 1!) at tail MUST keep played s3 AND add upcoming s3!
            val tailPos = ActiveQueue.enqueueEntry(s3, next = false)
            assertTrue(tailPos >= 0)
            assertEquals(5, ActiveQueue.songs.size)
            assertEquals("p1:1", ActiveQueue.songs[ActiveQueue.index].key)
            val afterRequeueKeys = ActiveQueue.order.indices.map { ActiveQueue.songs[it].key }
            assertEquals(listOf("p1:3", "p1:1", "p1:0", "p1:2", "p1:3"), afterRequeueKeys)
        } finally {
            ActiveQueue.replace(emptyList(), start = -1, radioMode = false, shuffle = false)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun remoteCommandsImportMusicFreeInvokesImporterOnMainThread() {
        var mainThreadRef: Thread? = null
        val mainExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "PrismTestMainThread").also { mainThreadRef = it }
        }
        val mainDispatcher = mainExecutor.asCoroutineDispatcher()
        Dispatchers.setMain(mainDispatcher)
        val tmpDir = Files.createTempDirectory("prism-unit-plugins").toFile()
        try {
            var invokedThreadRef: Thread? = null
            var invokedThreadName = ""
            val stubCtx = object : ContextWrapper(null) {
                override fun getFilesDir(): File = tmpDir
                override fun getCacheDir(): File = tmpDir
            }
            val dummySources = PhoneRemoteCommands.Sources(
                plugins = Plugins(stubCtx, PluginClient(stubCtx)),
                runContentTask = { _, _, _ -> "" },
                importPlaylist = { _, _, _ -> "" },
                resolveReplacement = { _, _, _ -> },
            )
            val commands = PhoneRemoteCommands(
                isRestoring = { false },
                playback = PhoneRemoteCommands.Playback(
                    toggle = {}, step = {}, favorite = {}, seek = {},
                    playQueueItem = { _, _ -> }, queuePage = {}, quality = {},
                ),
                search = PhoneRemoteCommands.Search(
                    start = { _, _ -> }, select = { _, _, _, _, _, _ -> },
                    more = {}, type = {}, source = { _, _ -> },
                ),
                sources = dummySources,
                app = PhoneRemoteCommands.App(
                    preference = { _, _ -> }, toggleMiniLyrics = {}, homeShelf = { _, _ -> },
                    showPlayer = {}, page = {}, backup = { "{}" }, restore = {},
                    importMusicFree = { _ ->
                        invokedThreadRef = Thread.currentThread()
                        invokedThreadName = Thread.currentThread().name
                        MusicFreeImportResult(1, 0, 0, 0, 1, 0, 0, emptyList())
                    },
                ),
            )
            runBlocking {
                withContext(Dispatchers.Default) {
                    commands.importMusicFreeBackup("""{"musicSheets":[]}""")
                }
            }
            assertEquals("Expected Main thread, got $invokedThreadName", mainThreadRef, invokedThreadRef)
        } finally {
            Dispatchers.resetMain()
            mainDispatcher.close()
            mainExecutor.shutdownNow()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun similarVersionAuditionAcceptedWhileAutoRecoveryAndPreviewClipsStillGuarded() {
        val original = song("orig", title = "晴天", duration = 269.0, pluginId = "qq")
        val liveSimilar = song("live", title = "晴天 (Live)", duration = 298.0, pluginId = "netease")
        // Automatic cross-source recovery still rejects different-duration recordings:
        assertFalse(recoveryDurationAccepted(original, liveSimilar, 298.0, ephemeralAudition = false))
        // Explicit user audition of a similar version accepts full Live recording:
        assertTrue(recoveryDurationAccepted(original, liveSimilar, 298.0, ephemeralAudition = true))
        // Even in an explicit audition, 30s VIP trial clips are still rejected for downward tier fallback:
        assertFalse(recoveryDurationAccepted(original, liveSimilar, 30.0, ephemeralAudition = true))
    }

    @Test
    fun leadingDotCookieDomainCanonicalizedViaProbeDomain() {
        val url = "https://music.163.com/".toHttpUrl()
        val domain = ".music.163.com"
        val probe = requireNotNull(Cookie.parse(url, "prism_probe=1; Domain=$domain"))
        val built = Cookie.Builder().name("MUSIC_U").value("abc").path("/").domain(probe.domain).build()
        assertEquals("music.163.com", built.domain)
        assertFalse(built.hostOnly)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun remoteSnapshotAndCommandsSupportBatchPluginReplacementApplyAll() {
        val mainExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "PrismBatchRepMain") }
        val mainDispatcher = mainExecutor.asCoroutineDispatcher()
        Dispatchers.setMain(mainDispatcher)
        val tmpDir = Files.createTempDirectory("prism-batch-rep").toFile()
        try {
            val stubCtx = object : ContextWrapper(null) {
                override fun getFilesDir(): File = tmpDir
                override fun getCacheDir(): File = tmpDir
            }
            val calls = mutableListOf<String>()
            val pluginsInstance = Plugins(stubCtx, PluginClient(stubCtx))
            val dummySources = PhoneRemoteCommands.Sources(
                plugins = pluginsInstance,
                runContentTask = { _, _, _ -> "" },
                importPlaylist = { _, _, _ -> "" },
                resolveReplacement = { _, _, _ -> error("legacy callback should not be used when batch handler is set") },
                resolveReplacementBatch = { id, action, targetId, applyAll ->
                    calls += "$id|$action|${targetId.orEmpty()}|$applyAll"
                },
            )
            val commands = PhoneRemoteCommands(
                isRestoring = { false },
                playback = PhoneRemoteCommands.Playback(
                    toggle = {}, step = {}, favorite = {}, seek = {},
                    playQueueItem = { _, _ -> }, queuePage = {}, quality = {},
                ),
                search = PhoneRemoteCommands.Search(
                    start = { _, _ -> }, select = { _, _, _, _, _, _ -> },
                    more = {}, type = {}, source = { _, _ -> },
                ),
                sources = dummySources,
                app = PhoneRemoteCommands.App(
                    preference = { _, _ -> }, toggleMiniLyrics = {}, homeShelf = { _, _ -> },
                    showPlayer = {}, page = {}, backup = { "{}" }, restore = {},
                ),
            )
            runBlocking {
                commands.execute(
                    JSONObject()
                        .put("type", "importReplace")
                        .put("value", JSONObject().put("id", "in-1").put("targetId", "old-1").put("applyAll", true).toString())
                        .toString(),
                )
                commands.execute(
                    JSONObject()
                        .put("type", "importCancel")
                        .put("value", JSONObject().put("id", "in-2").put("applyAll", true).toString())
                        .toString(),
                )
                commands.execute(
                    JSONObject()
                        .put("type", "importNew")
                        .put("value", "in-3")
                        .toString(),
                )
            }
            assertEquals(
                listOf("in-1|replace|old-1|true", "in-2|cancel||true", "in-3|new||false"),
                calls,
            )

            val oldPlugin = Plugin("old-1", "https://cdn1.example/a.js", "", JSONObject().put("platform", "音源甲").put("version", "1.0.0"), JSONObject(), origin = "https://sub.example/index.json")
            val newPlugin = Plugin("in-1", "https://cdn2.example/a.js", "", JSONObject().put("platform", "音源甲").put("version", "2.0.0"), JSONObject(), origin = "https://sub.example/index.json")
            val rep = PluginReplacement(
                candidates = listOf(oldPlugin),
                incoming = newPlugin,
                reason = "插件 srcUrl 切换到了不同来源（cdn2.example）",
                allowSubscriptionUpdate = true,
                allowIndependentInstall = false,
            )
            val snap = PhoneRemoteSnapshot().apply {
                sources(
                    plugins = pluginsInstance,
                    importTarget = "自动匹配",
                    importCapableCount = 0,
                    replacement = rep,
                    replacementTotalCount = 6,
                )
            }
            val encoded = JSONObject(snap.encode()).getJSONObject("pluginReplacement")
            assertEquals(6, encoded.getInt("totalCount"))
            assertEquals(5, encoded.getInt("remainingCount"))
            assertFalse(encoded.getBoolean("allowIndependentInstall"))
        } finally {
            Dispatchers.resetMain()
            mainDispatcher.close()
            mainExecutor.shutdownNow()
            tmpDir.deleteRecursively()
        }
    }
}
