package tv.prism

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tv.prism.library.LibraryBackup
import tv.prism.library.MusicLibrary
import tv.prism.sources.AppPlugins
import tv.prism.sources.PluginClient
import tv.prism.sources.Plugins
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class PluginUpdatePolicyTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun isolatedContext(): Context = object : ContextWrapper(context) {
        private val suffix = UUID.randomUUID().toString()
        private val dir = File(context.cacheDir, "plugin-update-policy-$suffix").apply { mkdirs() }
        private val cache = File(dir, "cache").apply { mkdirs() }
        override fun getFilesDir(): File = dir
        override fun getCacheDir(): File = cache
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            super.getSharedPreferences("${name}_$suffix", mode)
    }

    private fun pluginScript(platform: String, version: String): String =
        "module.exports = { platform: ${JSONObject.quote(platform)}, version: ${JSONObject.quote(version)}, search: async () => ({ isEnd: true, data: [] }) };"

    @Test
    fun autoUpdateDefaultsOffAndRoundTripsThroughBackup() = runBlocking {
        val storage = isolatedContext()
        val library = MusicLibrary(storage)
        val plugins = Plugins(storage, PluginClient(context))

        assertFalse(AppPlugins.isAutoUpdateEnabled(storage))
        assertFalse(AppPreferences.load(storage).autoUpdateSubscriptions)

        storage.getSharedPreferences(AppPlugins.PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(AppPlugins.AUTO_UPDATE_PREF, true)
            .apply()
        assertTrue(AppPlugins.isAutoUpdateEnabled(storage))
        assertTrue(AppPreferences.load(storage).autoUpdateSubscriptions)

        val backup = LibraryBackup.build(storage, library, plugins)
        val targetStorage = isolatedContext()
        val targetLibrary = MusicLibrary(targetStorage)
        val targetPlugins = Plugins(targetStorage, PluginClient(context))
        assertFalse(AppPlugins.isAutoUpdateEnabled(targetStorage))

        LibraryBackup.apply(targetStorage, targetLibrary, targetPlugins, JSONObject(backup.toString()))
        assertTrue(AppPlugins.isAutoUpdateEnabled(targetStorage))
        assertTrue(AppPreferences.load(targetStorage).autoUpdateSubscriptions)
    }

    @Test
    fun pinnedVersionSkipsBatchAndBackgroundSyncAllowsManualRefreshAndSurvivesBackup() = runBlocking {
        val lockedHits = AtomicInteger(0)
        val normalHits = AtomicInteger(0)
        val disabledHits = AtomicInteger(0)
        var version = "1.0.0"

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/manifest.json" -> MockResponse().setBody(
                    JSONObject().put(
                        "plugins",
                        JSONArray()
                            .put(JSONObject().put("url", "/locked.js"))
                            .put(JSONObject().put("url", "/normal.js"))
                            .put(JSONObject().put("url", "/disabled.js")),
                    ).toString(),
                )
                "/locked.js" -> {
                    lockedHits.incrementAndGet()
                    MockResponse().setBody(pluginScript("LockedSource", version))
                }
                "/normal.js" -> {
                    normalHits.incrementAndGet()
                    MockResponse().setBody(pluginScript("NormalSource", version))
                }
                "/disabled.js" -> {
                    disabledHits.incrementAndGet()
                    MockResponse().setBody(pluginScript("DisabledSource", version))
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val storage = isolatedContext()
            val library = MusicLibrary(storage)
            val plugins = Plugins(storage, PluginClient(context))

            val initial = plugins.importUrl(server.url("/manifest.json").toString())
            assertFalse(initial.message, initial.failed)
            assertEquals(3, plugins.state.value.plugins.size)
            assertTrue(plugins.state.value.plugins.none { it.pinnedVersion })

            val lockedPlugin = plugins.state.value.plugins.first { it.name == "LockedSource" }
            val normalPlugin = plugins.state.value.plugins.first { it.name == "NormalSource" }
            val disabledPlugin = plugins.state.value.plugins.first { it.name == "DisabledSource" }

            plugins.setPinnedVersion(lockedPlugin.id, true)
            plugins.setEnabled(disabledPlugin.id, false)

            // Reload from disk verifies persistence.
            val reloaded = Plugins(storage, PluginClient(context))
            assertTrue(reloaded.state.value.plugins.first { it.id == lockedPlugin.id }.pinnedVersion)
            assertFalse(reloaded.state.value.plugins.first { it.id == normalPlugin.id }.pinnedVersion)

            // Bump upstream version to 2.0.0 and verify background sync skips locked & disabled without even downloading them.
            version = "2.0.0"
            lockedHits.set(0)
            normalHits.set(0)
            disabledHits.set(0)
            val bgResult = plugins.updateAllInstalled(background = true)
            assertFalse(bgResult.message, bgResult.failed)
            assertEquals(0, lockedHits.get())
            assertEquals(1, normalHits.get())
            assertEquals(0, disabledHits.get())
            assertEquals("1.0.0", plugins.state.value.plugins.first { it.id == lockedPlugin.id }.metadata.optString("version"))
            assertEquals("2.0.0", plugins.state.value.plugins.first { it.id == normalPlugin.id }.metadata.optString("version"))
            assertEquals("1.0.0", plugins.state.value.plugins.first { it.id == disabledPlugin.id }.metadata.optString("version"))

            // Foreground batch updateAllInstalled also skips locked plugin, while updating disabled plugin.
            val fgResult = plugins.updateAllInstalled()
            assertFalse(fgResult.message, fgResult.failed)
            assertTrue(fgResult.message, fgResult.message.contains("已跳过 1 个锁定版本"))
            assertEquals(0, lockedHits.get())
            assertEquals("1.0.0", plugins.state.value.plugins.first { it.id == lockedPlugin.id }.metadata.optString("version"))
            assertEquals("2.0.0", plugins.state.value.plugins.first { it.id == disabledPlugin.id }.metadata.optString("version"))

            // Deleting a plugin from a subscription must not reinstall it during updateAllInstalled().
            plugins.remove(disabledPlugin.id)
            version = "2.1.0"
            disabledHits.set(0)
            val afterDeleteUpdate = plugins.updateAllInstalled()
            assertFalse(afterDeleteUpdate.message, afterDeleteUpdate.failed)
            assertEquals(2, plugins.state.value.plugins.size)
            assertEquals(0, disabledHits.get())
            assertEquals("2.1.0", plugins.state.value.plugins.first { it.id == normalPlugin.id }.metadata.optString("version"))

            // Explicit single-plugin refresh still updates the locked plugin and keeps pinnedVersion = true.
            val manual = plugins.refresh(lockedPlugin.id)
            assertFalse(manual.message, manual.failed)
            assertEquals(1, lockedHits.get())
            val afterManual = plugins.state.value.plugins.first { it.id == lockedPlugin.id }
            assertEquals("2.1.0", afterManual.metadata.optString("version"))
            assertTrue(afterManual.pinnedVersion)

            // Backup round-trips pinnedVersion accurately.
            val backup = LibraryBackup.build(storage, library, plugins)
            val restoreStorage = isolatedContext()
            val restoreLibrary = MusicLibrary(restoreStorage)
            val restorePlugins = Plugins(restoreStorage, PluginClient(context))
            LibraryBackup.apply(restoreStorage, restoreLibrary, restorePlugins, JSONObject(backup.toString()))
            assertTrue(restorePlugins.state.value.plugins.first { it.id == lockedPlugin.id }.pinnedVersion)
            assertFalse(restorePlugins.state.value.plugins.first { it.id == normalPlugin.id }.pinnedVersion)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun manifestScriptUrlChangeRejectedByVersionDowngradeReportsFailureAndKeepsOriginal() = runBlocking {
        val server = MockWebServer()
        val currentPath = java.util.concurrent.atomic.AtomicReference("/plugin-v2.js")
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/sub.json" -> {
                    val pluginsArr = JSONArray().put(
                        JSONObject().put("name", "回滚校验源").put("url", server.url(currentPath.get()).toString()),
                    )
                    MockResponse().setResponseCode(200).setBody(JSONObject().put("plugins", pluginsArr).toString())
                }
                "/plugin-v2.js" -> MockResponse().setResponseCode(200).setBody(pluginScript("回滚校验源", "2.0.0"))
                "/plugin-v1.js" -> MockResponse().setResponseCode(200).setBody(pluginScript("回滚校验源", "1.0.0"))
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val storage = isolatedContext()
            val plugins = Plugins(storage, PluginClient(context))
            val initial = plugins.importUrl(server.url("/sub.json").toString())
            assertFalse(initial.message, initial.failed)
            assertEquals("2.0.0", plugins.state.value.plugins.single().metadata.optString("version"))

            // Manifest switches script URL to an older version; updateAllInstalled MUST report failure (not "成功 0").
            currentPath.set("/plugin-v1.js")
            val rejected = plugins.updateAllInstalled()
            assertTrue("Expected failed=true when migrated URL fails version check, got: ${rejected.message}", rejected.failed)
            assertTrue("Expected 失败 1 in summary, got: ${rejected.message}", rejected.message.contains("失败 1"))
            assertTrue("Expected downgrade reason in summary, got: ${rejected.message}", rejected.message.contains("版本低于已安装版本"))
            assertEquals("2.0.0", plugins.state.value.plugins.single().metadata.optString("version"))
            assertEquals(server.url("/plugin-v2.js").toString(), plugins.state.value.plugins.single().url)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun updateAllInstalledAdoptsMigratedSubscriptionScriptUrlSoSingleRefreshSucceedsAfterOldUrlRemoved() = runBlocking {
        val server = MockWebServer()
        val currentPath = java.util.concurrent.atomic.AtomicReference("/plugin-v1.js")
        val v2Version = java.util.concurrent.atomic.AtomicReference("2.0.0")
        val oldUrlOffline = java.util.concurrent.atomic.AtomicReference(false)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/sub.json" -> {
                    val pluginsArr = JSONArray().put(
                        JSONObject().put("name", "迁址订阅源").put("url", server.url(currentPath.get()).toString()),
                    )
                    MockResponse().setResponseCode(200).setBody(JSONObject().put("plugins", pluginsArr).toString())
                }
                "/plugin-v1.js" -> {
                    if (oldUrlOffline.get()) MockResponse().setResponseCode(404)
                    else MockResponse().setResponseCode(200).setBody(pluginScript("迁址订阅源", "1.0.0"))
                }
                "/plugin-v2.js" -> MockResponse().setResponseCode(200).setBody(pluginScript("迁址订阅源", v2Version.get()))
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val storage = isolatedContext()
            val plugins = Plugins(storage, PluginClient(context))
            val subUrl = server.url("/sub.json").toString()
            val initial = plugins.importUrl(subUrl)
            assertFalse(initial.message, initial.failed)
            val installedId = plugins.state.value.plugins.single().id
            assertEquals(server.url("/plugin-v1.js").toString(), plugins.state.value.plugins.single().url)

            // Subscription moves the plugin to /plugin-v2.js and retires /plugin-v1.js.
            currentPath.set("/plugin-v2.js")
            oldUrlOffline.set(true)
            val batchUpdated = plugins.updateAllInstalled()
            assertFalse(batchUpdated.message, batchUpdated.failed)
            val afterBatch = plugins.state.value.plugins.single()
            assertEquals(installedId, afterBatch.id)
            assertEquals("2.0.0", afterBatch.metadata.optString("version"))
            assertEquals(subUrl, afterBatch.origin)
            assertEquals(server.url("/plugin-v2.js").toString(), afterBatch.url)

            // Single-plugin refresh must now hit /plugin-v2.js and succeed even though /plugin-v1.js is 404.
            v2Version.set("2.0.1")
            val singleRefreshed = plugins.refresh(installedId)
            assertFalse(singleRefreshed.message, singleRefreshed.failed)
            assertEquals("2.0.1", plugins.state.value.plugins.single().metadata.optString("version"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun syncSubscriptionRespectsPinnedVersionEvenWhenManifestChangesScriptUrl() = runBlocking {
        val server = MockWebServer()
        val lockedPath = java.util.concurrent.atomic.AtomicReference("/locked-v1.js")
        val includeNew = java.util.concurrent.atomic.AtomicReference(false)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/sub.json" -> {
                    val arr = JSONArray().put(
                        JSONObject().put("name", "锁定订阅源").put("url", server.url(lockedPath.get()).toString()),
                    )
                    if (includeNew.get()) {
                        arr.put(JSONObject().put("name", "新增订阅源").put("url", server.url("/new.js").toString()))
                    }
                    MockResponse().setResponseCode(200).setBody(JSONObject().put("plugins", arr).toString())
                }
                "/locked-v1.js" -> MockResponse().setResponseCode(200).setBody(pluginScript("锁定订阅源", "1.0.0"))
                "/locked-v2.js" -> MockResponse().setResponseCode(200).setBody(pluginScript("锁定订阅源", "2.0.0"))
                "/new.js" -> MockResponse().setResponseCode(200).setBody(pluginScript("新增订阅源", "1.0.0"))
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val storage = isolatedContext()
            val plugins = Plugins(storage, PluginClient(context))
            val subUrl = server.url("/sub.json").toString()
            assertFalse(plugins.importUrl(subUrl).failed)
            val locked = plugins.state.value.plugins.single()
            plugins.setPinnedVersion(locked.id, true)

            // Manifest migrates LockedSource URL to /locked-v2.js AND adds /new.js;
            // "同步订阅" (importUrl) MUST keep LockedSource at 1.0.0 while installing NewSource!
            lockedPath.set("/locked-v2.js")
            includeNew.set(true)
            val sync = plugins.importUrl(subUrl)
            assertFalse(sync.message, sync.failed)
            assertTrue("Expected locked skip notice in '${sync.message}'", sync.message.contains("已跳过 1 个锁定版本"))
            assertEquals(2, plugins.state.value.plugins.size)
            assertEquals("1.0.0", plugins.state.value.plugins.first { it.name == "锁定订阅源" }.metadata.optString("version"))
            assertEquals("1.0.0", plugins.state.value.plugins.first { it.name == "新增订阅源" }.metadata.optString("version"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun safetyReplacementBlocksDuplicateUrlAndRelativeSrcUrlAndCorruptStoreAndLeadingDotCookie() = runBlocking {
        val server = MockWebServer()
        val safetyVer = java.util.concurrent.atomic.AtomicReference("1.0.0")
        val localVer = java.util.concurrent.atomic.AtomicReference("1.0.0")
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/safety.js" -> {
                    val v = safetyVer.get()
                    val body = if (v == "1.0.0") {
                        "module.exports = { platform: '安全替换源', version: '1.0.0', search: async () => ({ isEnd: true, data: [] }) };"
                    } else {
                        // Cross-origin srcUrl change triggers updateSafetyIssue!
                        "module.exports = { platform: '安全替换源', version: '2.0.0', srcUrl: 'https://new-mirror.example.test/safety.js', search: async () => ({ isEnd: true, data: [] }) };"
                    }
                    MockResponse().setResponseCode(200).setBody(body)
                }
                "/dir/local.js" -> {
                    val v = localVer.get()
                    val srcField = if (v == "1.0.0") server.url("/dir/local.js").toString() else "./local.js"
                    MockResponse().setResponseCode(200).setBody(
                        "module.exports = { platform: '本地相对更新源', version: '$v', srcUrl: ${JSONObject.quote(srcField)}, search: async () => ({ isEnd: true, data: [] }) };",
                    )
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val storage = isolatedContext()
            val client = PluginClient(context)
            val plugins = Plugins(storage, client)

            // 1) updateSafetyIssue prompt sets allowIndependentInstall = false and rejects installIndependent
            val safetyUrl = server.url("/safety.js").toString()
            assertFalse(plugins.importUrl(safetyUrl).failed)
            safetyVer.set("2.0.0")
            val safetyRefresh = plugins.refresh(plugins.state.value.plugins.single { it.name == "安全替换源" }.id)
            assertFalse(safetyRefresh.message, safetyRefresh.failed)
            val prompt = safetyRefresh.replacements.single()
            assertFalse("In-place update safety prompt must disable independent install", prompt.allowIndependentInstall)
            val rejectedIndependent = runCatching { plugins.installIndependent(prompt) }
            assertTrue("installIndependent must reject duplicate-url update prompt", rejectedIndependent.isFailure)
            assertEquals(1, plugins.state.value.plugins.count { it.url == safetyUrl })
            assertFalse(plugins.confirmReplacement(prompt).failed)
            assertEquals("2.0.0", plugins.state.value.plugins.single { it.name == "安全替换源" }.metadata.optString("version"))

            // 2) Local-imported plugin (url == "") updating to relative srcUrl "./local.js" preserves resolved updateUrl across consecutive refreshes
            val initialLocalScript = "module.exports = { platform: '本地相对更新源', version: '1.0.0', srcUrl: ${JSONObject.quote(server.url("/dir/local.js").toString())}, search: async () => ({ isEnd: true, data: [] }) };"
            assertFalse(plugins.importSource(initialLocalScript).failed)
            val localId = plugins.state.value.plugins.single { it.name == "本地相对更新源" }.id
            localVer.set("2.0.0")
            assertFalse(plugins.refresh(localId).failed)
            assertEquals("2.0.0", plugins.state.value.plugins.single { it.id == localId }.metadata.optString("version"))
            localVer.set("2.1.0")
            val secondRefresh = plugins.refresh(localId)
            assertFalse(secondRefresh.message, secondRefresh.failed)
            assertEquals("2.1.0", plugins.state.value.plugins.single { it.id == localId }.metadata.optString("version"))

            // 3) @react-native-cookies/cookies leading-dot domain succeeds in WebView worker runtime
            val cookieScript = """
                const Cookies = require('@react-native-cookies/cookies');
                module.exports = {
                  platform: 'CookieDotTest',
                  version: '1.0.0',
                  async search() {
                    await Cookies.set('https://sub.example.test/api', {
                      name: 'MUSIC_U',
                      value: 'dot_domain_ok',
                      domain: '.example.test',
                      path: '/'
                    });
                    const got = await Cookies.get('https://sub.example.test/api');
                    return { isEnd: true, data: [{ id: (got && got.MUSIC_U && got.MUSIC_U.value) || 'missing', title: 't', artist: 'a' }] };
                  }
                };
            """.trimIndent()
            val cookieRes = client.call(cookieScript, JSONObject(), "search", JSONArray(), "cookie-dot-plugin") as JSONObject
            assertEquals("dot_domain_ok", cookieRes.getJSONArray("data").getJSONObject(0).getString("id"))

            // 4) Corrupt plugins.json enters write-protection mode and LibraryBackup.build refuses to export empty destructive backup
            val corruptStorage = isolatedContext()
            File(corruptStorage.filesDir, "plugins.json").writeText("{corrupt_json")
            val corruptPlugins = Plugins(corruptStorage, client)
            assertTrue(corruptPlugins.state.value.error != null)
            val backupAttempt = runCatching {
                LibraryBackup.build(corruptStorage, MusicLibrary(corruptStorage), corruptPlugins)
            }
            assertTrue("Backup export must fail when Plugins is in read-error write-protection mode", backupAttempt.isFailure)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun pluginWithAcceptEncodingBrDecompressesInWebViewAndStripsMediaAcceptEncoding() = runBlocking {
        val server = MockWebServer()
        val searchAe = java.util.concurrent.atomic.AtomicReference("")
        val mediaAe = java.util.concurrent.atomic.AtomicReference("")
        val gzPayload = java.io.ByteArrayOutputStream().use { bos ->
            java.util.zip.GZIPOutputStream(bos).use { gz ->
                gz.write("""{"code":0,"data":[{"id":"BV1test","title":"哔哩哔哩压缩测试曲","artist":"UP主"}]}""".toByteArray(Charsets.UTF_8))
            }
            bos.toByteArray()
        }
        val deflatePayload = run {
            val raw = """{"streamUrl":"https://cdn.example.test/audio.m4s"}""".toByteArray(Charsets.UTF_8)
            val deflater = java.util.zip.Deflater(java.util.zip.Deflater.DEFAULT_COMPRESSION, false)
            try {
                deflater.setInput(raw)
                deflater.finish()
                val bos = java.io.ByteArrayOutputStream()
                val buf = ByteArray(256)
                while (!deflater.finished()) {
                    val n = deflater.deflate(buf)
                    if (n > 0) bos.write(buf, 0, n)
                }
                bos.toByteArray()
            } finally {
                deflater.end()
            }
        }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path?.startsWith("/bili/search") == true -> {
                    val ae = request.getHeader("Accept-Encoding").orEmpty()
                    searchAe.set(ae)
                    if (ae.contains("br", ignoreCase = true)) {
                        MockResponse()
                            .setResponseCode(200)
                            .setHeader("Content-Type", "application/json")
                            .setHeader("Content-Encoding", "br")
                            .setBody(okio.Buffer().write(byteArrayOf(0x1b, 0x00, 0x7f)))
                    } else {
                        MockResponse()
                            .setResponseCode(200)
                            .setHeader("Content-Type", "application/json; charset=utf-8")
                            .setHeader("Content-Encoding", "gzip")
                            .setBody(okio.Buffer().write(gzPayload))
                    }
                }
                request.path?.startsWith("/bili/playurl") == true -> {
                    mediaAe.set(request.getHeader("Accept-Encoding").orEmpty())
                    MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "application/json")
                        .setHeader("Content-Encoding", "deflate")
                        .setBody(okio.Buffer().write(deflatePayload))
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val client = PluginClient(context)
            val searchEndpoint = server.url("/bili/search").toString()
            val playEndpoint = server.url("/bili/playurl").toString()
            val biliPlugin = """
                const axios = require('axios');
                const defaultHeaders = {
                  'user-agent': 'Mozilla/5.0 BiliTest',
                  'accept-encoding': 'gzip, deflate, br',
                  'referer': 'https://www.bilibili.com/'
                };
                module.exports = {
                  platform: '哔哩哔哩测试',
                  version: '0.1.0',
                  async search(query) {
                    const res = await axios.get(${JSONObject.quote(searchEndpoint)}, { headers: defaultHeaders });
                    return { isEnd: true, data: res.data.data };
                  },
                  async getMediaSource(item) {
                    const res = await fetch(${JSONObject.quote(playEndpoint)}, { headers: defaultHeaders });
                    const json = await res.json();
                    return { url: json.streamUrl, headers: defaultHeaders };
                  }
                };
            """.trimIndent()

            val searchResult = client.call(
                biliPlugin,
                JSONObject(),
                "search",
                JSONArray().put("测试").put(1).put("music"),
                "bili-ae-plugin",
            ) as JSONObject
            assertEquals("gzip", searchAe.get())
            val firstTrack = searchResult.getJSONArray("data").getJSONObject(0)
            assertEquals("哔哩哔哩压缩测试曲", firstTrack.getString("title"))

            val mediaResult = client.call(
                biliPlugin,
                JSONObject(),
                "getMediaSource",
                JSONArray().put(firstTrack).put("standard"),
                "bili-ae-plugin",
            ) as JSONObject
            assertEquals("gzip", mediaAe.get())
            assertEquals("https://cdn.example.test/audio.m4s", mediaResult.getString("url"))
            val cleanedMediaHeaders = tv.prism.playback.sourceHeaders(mediaResult)
            assertFalse(cleanedMediaHeaders.keys.any { it.equals("Accept-Encoding", ignoreCase = true) })
            assertEquals("https://www.bilibili.com/", cleanedMediaHeaders["referer"])
        } finally {
            server.shutdown()
        }
    }
}
