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
        } finally {
            server.shutdown()
        }
    }
}
