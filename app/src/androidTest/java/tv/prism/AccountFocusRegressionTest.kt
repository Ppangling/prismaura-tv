package tv.prism

import android.content.Context
import android.content.Context.MODE_PRIVATE
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import tv.prism.library.MusicLibrary
import tv.prism.sources.AccountFeedType
import tv.prism.sources.Plugin
import tv.prism.sources.PluginClient
import tv.prism.sources.Plugins
import tv.prism.sources.cachedAccountInfo
import tv.prism.sources.clearAccountInfo
import tv.prism.ui.AccountFeedOrigin

/**
 * Isolated real-Activity TV D-pad focus regression tests for account feeds,
 * PluginConfig / PrismActionMenu handoffs, TopNavigation preview safety, and
 * Library Cloud ("我的 → 云端") navigation.
 *
 * Every test injects a temporary [ContextWrapper] via [Stage.PRE_ON_CREATE] so
 * device user libraries, plugins, account-info cache, and preferences are never touched.
 */
@RunWith(AndroidJUnit4::class)
class AccountFocusRegressionTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val targetContext get() = instrumentation.targetContext

    private inner class IsolatedHost(
        val id: String,
        val rootDir: File,
        val storage: Context,
        val library: MusicLibrary,
        val plugins: Plugins,
        val activity: MainActivity,
        private val touchedPrefs: MutableSet<String>,
    ) {
        fun close() {
            runCatching {
                instrumentation.runOnMainSync {
                    activity.exitingAfterResumeSave = true
                    activity.finish()
                }
                instrumentation.waitForIdleSync()
            }
            touchedPrefs.forEach { prefName ->
                runCatching {
                    targetContext.getSharedPreferences(prefName, MODE_PRIVATE).edit().clear().commit()
                    if (Build.VERSION.SDK_INT >= 24) {
                        targetContext.deleteSharedPreferences(prefName)
                    }
                }
            }
            rootDir.deleteRecursively()
        }
    }

    private suspend fun launchIsolated(
        setup: suspend (Plugins, MusicLibrary, Context) -> Unit = { _, _, _ -> },
    ): IsolatedHost {
        instrumentation.setInTouchMode(false)
        val id = "acct-focus-${UUID.randomUUID()}"
        val rootDir = File(targetContext.cacheDir, id).apply { mkdirs() }
        val filesDir = File(rootDir, "files").apply { mkdirs() }
        val cacheDir = File(rootDir, "cache").apply { mkdirs() }
        val touchedPrefs = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        val storage = object : ContextWrapper(targetContext) {
            override fun getFilesDir(): File = filesDir
            override fun getCacheDir(): File = cacheDir
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int) =
                targetContext.getSharedPreferences("$id-$name".also(touchedPrefs::add), mode)
        }
        val library = MusicLibrary(storage)
        val plugins = Plugins(storage, PluginClient(targetContext))
        // Pin AccountInfoStore's disk cache file to the isolated temp cacheDir before MainActivity mounts.
        plugins.cachedAccountInfo("__isolate__", storage)
        setup(plugins, library, storage)

        val searchPrefs = storage.getSharedPreferences("search", MODE_PRIVATE)
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        val injector = ActivityLifecycleCallback { act, stage ->
            if (stage == Stage.PRE_ON_CREATE && act is MainActivity) {
                act.searchPreferences = searchPrefs
                act.library = library
                act.plugins = plugins
            }
        }
        monitor.addLifecycleCallback(injector)
        val activity = try {
            instrumentation.startActivitySync(
                Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as MainActivity
        } finally {
            monitor.removeLifecycleCallback(injector)
        }
        val host = IsolatedHost(id, rootDir, storage, library, plugins, activity, touchedPrefs)
        try {
            await("player controller") { activity.controller }
            instrumentation.runOnMainSync {
                activity.reduceMotion = true
            }
            instrumentation.setInTouchMode(false)
            return host
        } catch (e: Throwable) {
            host.close()
            throw e
        }
    }

    private fun nodes(): List<AccessibilityNodeInfo> {
        val automation = instrumentation.uiAutomation
        automation.serviceInfo = automation.serviceInfo
        val found = mutableListOf<AccessibilityNodeInfo>()
        automation.rootInActiveWindow?.let(found::add)
        var index = 0
        while (index < found.size) {
            val node = found[index++]
            repeat(node.childCount) { child -> node.getChild(child)?.let(found::add) }
        }
        return found
    }

    private fun describeVisible(all: List<AccessibilityNodeInfo> = nodes()): String =
        all.mapNotNull {
            val text = it.text ?: it.contentDescription
            if (it.isFocused) "[$text @ ${it.className}]" else text?.toString()
        }.take(50).toString()

    private suspend fun <T : Any> await(label: String, timeout: Long = 10_000, find: () -> T?): T {
        try {
            return withTimeout(timeout) {
                var match = find()
                while (match == null) {
                    delay(50)
                    match = find()
                }
                match
            }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw AssertionError("Expected $label; visible ${describeVisible()}", e)
        }
    }

    private fun findLabelNode(name: String, focused: Boolean, all: List<AccessibilityNodeInfo> = nodes()): AccessibilityNodeInfo? {
        val matches = all.filter { it.text?.toString() == name || it.contentDescription?.toString() == name }
        if (!focused) return matches.firstOrNull()
        val tolerance = targetContext.resources.displayMetrics.density.roundToInt().coerceAtLeast(1)
        return matches.firstOrNull { labelNode ->
            val labelBounds = Rect().also { labelNode.getBoundsInScreen(it) }
            val owner = generateSequence(labelNode) { it.parent }.firstOrNull { it.isFocusable }
            val bounds = owner?.let { Rect().also(it::getBoundsInScreen) }
            owner?.isFocused == true || all.any { target ->
                if (!target.isFocused || bounds == null) false else {
                    val actual = Rect().also(target::getBoundsInScreen)
                    actual.contains(labelBounds.centerX(), labelBounds.centerY()) &&
                        abs(actual.left - bounds.left) <= tolerance &&
                        abs(actual.top - bounds.top) <= tolerance &&
                        abs(actual.right - bounds.right) <= tolerance &&
                        abs(actual.bottom - bounds.bottom) <= tolerance
                }
            }
        }
    }

    private suspend fun label(name: String, focused: Boolean = false, timeout: Long = 10_000): AccessibilityNodeInfo =
        await(if (focused) "$name (focused)" else name, timeout) { findLabelNode(name, focused) }

    private fun sendKey(keyCode: Int) {
        instrumentation.sendKeyDownUpSync(keyCode)
    }

    private suspend fun focusLabel(name: String) {
        val node = label(name)
        val focusable = generateSequence(node) { it.parent }.firstOrNull { it.isFocusable || it.isClickable }
            ?: throw AssertionError("No focusable ancestor for $name; visible ${describeVisible()}")
        assertTrue("ACTION_FOCUS failed for $name", focusable.performAction(AccessibilityNodeInfo.ACTION_FOCUS))
        label(name, focused = true)
    }

    private suspend fun dpadUntilFocused(keyCode: Int, target: String, maxSteps: Int = 10) {
        if (findLabelNode(target, focused = true) != null) return
        repeat(maxSteps) {
            sendKey(keyCode)
            val deadline = System.currentTimeMillis() + 800L
            while (System.currentTimeMillis() < deadline) {
                if (findLabelNode(target, focused = true) != null) return
                delay(40)
            }
        }
        throw AssertionError("Could not reach focused '$target' via keyCode=$keyCode in $maxSteps steps; visible ${describeVisible()}")
    }

    private suspend fun installPlugin(
        plugins: Plugins,
        platform: String,
        urlSlug: String,
        source: String,
        variables: JSONObject? = null,
    ): Plugin {
        val imported = plugins.importSource(source, "https://example.invalid/$urlSlug.js")
        assertFalse("Plugin import failed for $platform: ${imported.message}", imported.failed)
        val installed = plugins.state.value.plugins.first { it.name == platform }
        if (variables != null && variables.length() > 0) {
            plugins.setVariables(installed.id, variables)
            plugins.awaitTierRefresh()
        }
        return plugins.state.value.plugins.first { it.id == installed.id }
    }

    @Test fun pluginSourceRowActionMenuOpensPluginConfigWithFocus() = runBlocking<Unit> {
        val host = launchIsolated { plugins, _, _ ->
            installPlugin(
                plugins,
                platform = "登录态音源",
                urlSlug = "focus-auth-in",
                source = """
                    module.exports = {
                      platform: '登录态音源',
                      version: '1.0.0',
                      userVariables: [{ key: 'cookie', name: 'Cookie' }],
                      getLoginSession() { return { session: 's', qrText: 'https://example.test/qr' }; },
                      pollLoginStatus() { return { state: 'pending' }; },
                      getAccountInfo() { return { status: 'authenticated', profile: { nickname: '已登录用户' } }; },
                      getMusicSheetInfo() { return { isEnd: true, musicList: [] }; },
                      getUserPlaylists() { return { isEnd: true, data: [] }; }
                    };
                """.trimIndent(),
                variables = JSONObject().put("cookie", "MUSIC_U=ok"),
            )
            installPlugin(
                plugins,
                platform = "未登录音源",
                urlSlug = "focus-auth-out",
                source = """
                    module.exports = {
                      platform: '未登录音源',
                      version: '1.0.0',
                      userVariables: [{ key: 'cookie', name: 'Cookie' }],
                      getLoginSession() { return { session: 's', qrText: 'https://example.test/qr' }; },
                      pollLoginStatus() { return { state: 'pending' }; },
                      getAccountInfo() { return { status: 'unauthenticated', message: '尚未登录' }; },
                      getMusicSheetInfo() { return { isEnd: true, musicList: [] }; },
                      getUserPlaylists() { return { isEnd: true, data: [] }; }
                    };
                """.trimIndent(),
            )
            installPlugin(
                plugins,
                platform = "无账号信息音源",
                urlSlug = "focus-no-acct",
                source = """
                    module.exports = {
                      platform: '无账号信息音源',
                      version: '1.0.0',
                      userVariables: [{ key: 'cookie', name: 'Cookie' }],
                      getLoginSession() { return { session: 's', qrText: 'https://example.test/qr' }; },
                      pollLoginStatus() { return { state: 'pending' }; },
                      getMusicSheetInfo() { return { isEnd: true, musicList: [] }; },
                      getUserPlaylists() { return { isEnd: true, data: [] }; }
                    };
                """.trimIndent(),
            )
        }
        try {
            instrumentation.runOnMainSync {
                host.activity.settingsViewModel.open("音源")
                host.activity.pluginViewModel.configure(null)
                host.activity.page = "plugins"
            }
            label("登录态音源")
            label("未登录音源")

            suspend fun verifyOpenFromActionMenu(
                pluginName: String,
                expectedFirstFocus: String,
                expectedAfterDown: String,
            ) {
                if (findLabelNode(pluginName, focused = false) != null) {
                    focusLabel(pluginName)
                } else {
                    dpadUntilFocused(KeyEvent.KEYCODE_DPAD_DOWN, pluginName, maxSteps = 8)
                }
                sendKey(KeyEvent.KEYCODE_DPAD_CENTER)
                label("配置音源")
                dpadUntilFocused(KeyEvent.KEYCODE_DPAD_DOWN, "配置音源", maxSteps = 4)
                sendKey(KeyEvent.KEYCODE_DPAD_CENTER)

                // Dialog must dismiss and PluginConfig must hold real focus on expected firstFocus.
                label("返回音源")
                await("PrismActionMenu dismissed") { true.takeIf { findLabelNode("配置音源", focused = false) == null } }
                label(expectedFirstFocus, focused = true)

                // Subsequent DPAD_DOWN must move focus cleanly inside PluginConfig.
                sendKey(KeyEvent.KEYCODE_DPAD_DOWN)
                label(expectedAfterDown, focused = true)

                // Back returns cleanly to SourcesPage.
                sendKey(KeyEvent.KEYCODE_BACK)
                label(pluginName, focused = true)
            }

            verifyOpenFromActionMenu("登录态音源", expectedFirstFocus = "刷新账号状态", expectedAfterDown = "扫码登录")
            verifyOpenFromActionMenu("未登录音源", expectedFirstFocus = "刷新账号状态", expectedAfterDown = "扫码登录")
            verifyOpenFromActionMenu("无账号信息音源", expectedFirstFocus = "扫码登录", expectedAfterDown = "手动填写")
        } finally {
            host.close()
        }
    }

    @Test fun pluginConfigAccountFeedBackRestoresOriginatingFeedRow() = runBlocking<Unit> {
        lateinit var pluginId: String
        val host = launchIsolated { plugins, _, _ ->
            val p = installPlugin(
                plugins,
                platform = "全能力账号音源",
                urlSlug = "focus-feed-return",
                source = """
                    module.exports = {
                      platform: '全能力账号音源',
                      version: '1.0.0',
                      userVariables: [{ key: 'cookie', name: 'Cookie' }],
                      getLoginSession() { return { session: 's', qrText: 'https://example.test/qr' }; },
                      pollLoginStatus() { return { state: 'pending' }; },
                      getAccountInfo() { return { status: 'authenticated', profile: { nickname: '听歌人' } }; },
                      getMusicSheetInfo() { return { isEnd: true, musicList: [] }; },
                      getUserPlaylists() { return { isEnd: true, data: [{ id: 'p1', title: '我的收藏单' }] }; },
                      getDailyRecommendations() {
                        return {
                          isEnd: true,
                          data: [
                            { id: 'd1', title: '日推回归曲1', artist: '歌手A' },
                            { id: 'd2', title: '日推回归曲2', artist: '歌手B' }
                          ]
                        };
                      },
                      getPersonalRadar() {
                        return { isEnd: true, data: [{ id: 'r1', title: '雷达曲1', artist: '歌手R' }] };
                      }
                    };
                """.trimIndent(),
                variables = JSONObject().put("cookie", "MUSIC_U=ok"),
            )
            pluginId = p.id
        }
        try {
            instrumentation.runOnMainSync {
                host.activity.settingsViewModel.open("音源")
                host.activity.pluginViewModel.configure(pluginId)
                host.activity.page = "plugins"
            }
            label("刷新账号状态", focused = true)
            dpadUntilFocused(KeyEvent.KEYCODE_DPAD_DOWN, "每日推荐", maxSteps = 8)
            sendKey(KeyEvent.KEYCODE_DPAD_CENTER)

            // AccountFeedPage mounts and holds focus.
            label("日推回归曲1")
            label("播放全部", focused = true)

            // Pressing Back restores focus specifically on 每日推荐 and does NOT bounce to 刷新账号状态.
            sendKey(KeyEvent.KEYCODE_BACK)
            label("每日推荐", focused = true)
            delay(300)
            label("每日推荐", focused = true)
        } finally {
            host.close()
        }
    }

    @Test fun pluginConfigBackRestoresOriginatingPluginRow() = runBlocking<Unit> {
        val host = launchIsolated { plugins, _, _ ->
            installPlugin(
                plugins,
                platform = "一号音源",
                urlSlug = "focus-row-1",
                source = """
                    module.exports = {
                      platform: '一号音源',
                      version: '1.0.0',
                      search() { return { isEnd: true, data: [] }; }
                    };
                """.trimIndent(),
            )
            installPlugin(
                plugins,
                platform = "二号音源",
                urlSlug = "focus-row-2",
                source = """
                    module.exports = {
                      platform: '二号音源',
                      version: '1.0.0',
                      getAccountInfo() { return { status: 'authenticated', profile: { nickname: '二号用户' } }; },
                      search() { return { isEnd: true, data: [] }; }
                    };
                """.trimIndent(),
            )
        }
        try {
            instrumentation.runOnMainSync {
                host.activity.settingsViewModel.open("音源")
                host.activity.pluginViewModel.configure(null)
                host.activity.page = "plugins"
            }
            label("一号音源")
            label("二号音源")

            focusLabel("二号音源")
            sendKey(KeyEvent.KEYCODE_DPAD_CENTER)
            label("配置音源")
            dpadUntilFocused(KeyEvent.KEYCODE_DPAD_DOWN, "配置音源", maxSteps = 4)
            sendKey(KeyEvent.KEYCODE_DPAD_CENTER)

            label("返回音源")
            label("刷新账号状态", focused = true)

            sendKey(KeyEvent.KEYCODE_BACK)
            label("二号音源", focused = true)
        } finally {
            host.close()
        }
    }

    @Test fun topNavPreviewNeverStealsFocusWithSubpagesOpen() = runBlocking<Unit> {
        lateinit var pluginId: String
        val host = launchIsolated { plugins, _, _ ->
            val p = installPlugin(
                plugins,
                platform = "顶栏云端音源",
                urlSlug = "focus-topnav-cloud",
                source = """
                    module.exports = {
                      platform: '顶栏云端音源',
                      version: '1.0.0',
                      userVariables: [{ key: 'cookie', name: 'Cookie' }],
                      getAccountInfo() { return { status: 'authenticated', profile: { nickname: '顶栏用户' } }; },
                      getMusicSheetInfo() { return { isEnd: true, musicList: [] }; },
                      getUserPlaylists() { return { isEnd: true, data: [{ id: 'cp-1', title: '云端防抢焦歌单' }] }; },
                      getDailyRecommendations() { return { isEnd: true, data: [{ id: 'cd-1', title: '云端日推曲', artist: '歌手' }] }; }
                    };
                """.trimIndent(),
                variables = JSONObject().put("cookie", "MUSIC_U=ok"),
            )
            pluginId = p.id
        }
        try {
            // Subcase A: PluginConfig open on 设置 -> move to top nav -> walk to 我的 -> walk back to 设置.
            instrumentation.runOnMainSync {
                host.activity.settingsViewModel.open("音源")
                host.activity.pluginViewModel.configure(pluginId)
                host.activity.page = "plugins"
            }
            label("刷新账号状态", focused = true)
            dpadUntilFocused(KeyEvent.KEYCODE_DPAD_UP, "设置", maxSteps = 4)

            sendKey(KeyEvent.KEYCODE_DPAD_LEFT)
            label("发现", focused = true)
            sendKey(KeyEvent.KEYCODE_DPAD_LEFT)
            label("我的", focused = true)
            delay(300)
            label("我的", focused = true)

            sendKey(KeyEvent.KEYCODE_DPAD_RIGHT)
            label("发现", focused = true)
            sendKey(KeyEvent.KEYCODE_DPAD_RIGHT)
            label("设置", focused = true)
            await("plugins preview mounted") { true.takeIf { host.activity.page == "plugins" } }
            label("返回音源")
            delay(300)
            // Focus must remain on 设置 top tab, never stolen by PluginConfig.
            label("设置", focused = true)

            // Subcase B: 我的 -> 云端 open, then cloud plugin disabled so showCloudTab flips false;
            // previewing 我的 from TopNavigation must NOT steal focus onto 歌单 or 播放全部!
            instrumentation.runOnMainSync {
                host.activity.libraryViewModel.open("cloud")
                host.activity.page = "library"
            }
            label("云端")
            label("每日推荐")

            focusLabel("我的")
            sendKey(KeyEvent.KEYCODE_DPAD_RIGHT)
            label("发现", focused = true)
            await("discover preview mounted") { true.takeIf { host.activity.page == "discover" } }

            // Disable the cloud plugin while away on 发现 so showCloudTab becomes false while selectedList == "cloud".
            host.plugins.setEnabled(pluginId, false)

            sendKey(KeyEvent.KEYCODE_DPAD_LEFT)
            label("我的", focused = true)
            await("library preview mounted after cloud disabled") { true.takeIf { host.activity.page == "library" } }
            delay(350)
            label("我的", focused = true)
        } finally {
            host.close()
        }
    }

    @Test fun libraryCloudActionsOpenConfigAndSourcesAndReturnFocus() = runBlocking<Unit> {
        lateinit var pluginId: String
        val host = launchIsolated { plugins, _, _ ->
            val p = installPlugin(
                plugins,
                platform = "云端操作音源",
                urlSlug = "focus-cloud-actions",
                source = """
                    module.exports = {
                      platform: '云端操作音源',
                      version: '1.0.0',
                      userVariables: [{ key: 'cookie', name: 'Cookie' }],
                      getAccountInfo() {
                        const ck = (env.getUserVariables().cookie) || '';
                        return ck
                          ? { status: 'authenticated', profile: { nickname: '云端用户' } }
                          : { status: 'unauthenticated', message: '未登录' };
                      },
                      getMusicSheetInfo() { return { isEnd: true, musicList: [] }; },
                      getUserPlaylists() { return { isEnd: true, data: [{ id: 'lp-1', title: '云端歌单1' }] }; },
                      getDailyRecommendations() {
                        return { isEnd: true, data: [{ id: 'ld-1', title: '云端日推曲1', artist: '歌手' }] };
                      }
                    };
                """.trimIndent(),
                variables = JSONObject().put("cookie", "MUSIC_U=ok"),
            )
            pluginId = p.id
        }
        try {
            // 1) Ready cloud plugin on 我的 -> 云端: open 每日推荐 -> Back restores focus on 每日推荐 card.
            instrumentation.runOnMainSync {
                host.activity.libraryViewModel.open("cloud")
                host.activity.page = "library"
            }
            label("每日推荐")
            label("账号设置")

            focusLabel("每日推荐")
            sendKey(KeyEvent.KEYCODE_DPAD_CENTER)
            if (!tv.prism.ui.resolveDeviceProfile(targetContext).isTv) {
                label("返回云端")
            } else {
                assertTrue(findLabelNode("返回云端", focused = false) == null)
            }
            label("云端日推曲1")
            label("播放全部", focused = true)

            sendKey(KeyEvent.KEYCODE_BACK)
            label("每日推荐", focused = true)
            delay(250)
            label("每日推荐", focused = true)

            // 2) Focus 账号设置 -> DPAD_CENTER -> PluginConfig opens with firstFocus focused.
            focusLabel("账号设置")
            sendKey(KeyEvent.KEYCODE_DPAD_CENTER)
            label("返回音源")
            label("刷新账号状态", focused = true)

            // 3) Reset plugin to NEEDS_LOGIN -> navigate to 我的 -> 歌单 -> click 登录同步云端 -> opens PluginConfig focused.
            val resetFailures = host.plugins.resetConfiguration(pluginId)
            assertTrue("resetConfiguration failed: $resetFailures", resetFailures.isEmpty())
            host.plugins.clearAccountInfo(pluginId, host.storage)
            host.plugins.awaitTierRefresh()

            instrumentation.runOnMainSync {
                host.activity.pluginViewModel.configure(null)
                host.activity.libraryViewModel.open("playlists")
                host.activity.page = "library"
            }
            label("登录同步云端")
            focusLabel("登录同步云端")
            sendKey(KeyEvent.KEYCODE_DPAD_CENTER)

            label("返回音源")
            label("刷新账号状态", focused = true)
        } finally {
            host.close()
        }
    }

    @Test fun accountFeedAndLibraryCloudRetryRefreshAndLoadMoreKeepFocus() = runBlocking<Unit> {
        val server = MockWebServer()
        val page1Calls = AtomicInteger(0)
        val page2Calls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val page = request.requestUrl?.queryParameter("p")?.toIntOrNull() ?: 1
                return when (page) {
                    1 -> {
                        when (page1Calls.incrementAndGet()) {
                            1 -> MockResponse().setResponseCode(500).setBody("server busy")
                            2 -> MockResponse()
                                .setHeadersDelay(250, TimeUnit.MILLISECONDS)
                                .setResponseCode(401)
                                .setBody("unauthenticated")
                            else -> MockResponse().setResponseCode(200).setBody(
                                JSONObject()
                                    .put("isEnd", false)
                                    .put(
                                        "data",
                                        JSONArray()
                                            .put(JSONObject().put("id", "t1").put("title", "首屏曲1").put("artist", "歌手A"))
                                            .put(JSONObject().put("id", "t2").put("title", "首屏曲2").put("artist", "歌手B")),
                                    )
                                    .toString(),
                            )
                        }
                    }
                    2 -> {
                        if (page2Calls.incrementAndGet() == 1) {
                            MockResponse().setResponseCode(500).setBody("page 2 timeout")
                        } else {
                            MockResponse().setResponseCode(200).setBody(
                                JSONObject()
                                    .put("isEnd", true)
                                    .put(
                                        "data",
                                        JSONArray()
                                            .put(JSONObject().put("id", "t3").put("title", "追加第二页曲3").put("artist", "歌手C")),
                                    )
                                    .toString(),
                            )
                        }
                    }
                    else -> MockResponse().setResponseCode(200).setBody("""{"isEnd":true,"data":[]}""")
                }
            }
        }
        server.start()
        lateinit var pluginId: String
        var host: IsolatedHost? = null
        try {
            val endpoint = server.url("/daily").toString()
            host = launchIsolated { plugins, _, _ ->
                val p = installPlugin(
                    plugins,
                    platform = "重试分页音源",
                    urlSlug = "focus-retry-more",
                    source = """
                        module.exports = {
                          platform: '重试分页音源',
                          version: '1.0.0',
                          async getDailyRecommendations(page) {
                            const res = await fetch(${JSONObject.quote(endpoint)} + '?p=' + page);
                            if (res.status === 401) throw new Error('请先登录账号');
                            if (!res.ok) throw new Error('测试接口异常 HTTP ' + res.status);
                            return await res.json();
                          }
                        };
                    """.trimIndent(),
                    variables = JSONObject().put("cookie", "MUSIC_U=ok"),
                )
                pluginId = p.id
            }

            instrumentation.runOnMainSync {
                host.activity.settingsViewModel.open("音源")
                host.activity.pluginViewModel.openAccountFeed(
                    pluginId = pluginId,
                    type = AccountFeedType.DAILY_RECOMMEND,
                    origin = AccountFeedOrigin.PLUGIN_CONFIG,
                )
                host.activity.page = "plugins"
            }

            // 1) Error #1 -> click 重试 -> Error #2 (delayed 250ms): focus must stay in-place on 重试/重试中… and NEVER jump to 刷新.
            await("initial error message visible") {
                nodes().firstOrNull { it.text?.toString()?.contains("测试接口异常 HTTP 500") == true }
            }
            label("重试", focused = true)
            sendKey(KeyEvent.KEYCODE_DPAD_CENTER)

            await("second error message visible while keeping focus on retry button") {
                val snapshot = nodes()
                assertEquals("Focus must not jump to 刷新 during in-place retry; visible ${describeVisible(snapshot)}", null, findLabelNode("刷新", focused = true, snapshot))
                assertEquals("Focus must not jump to 刷新中… during in-place retry; visible ${describeVisible(snapshot)}", null, findLabelNode("刷新中…", focused = true, snapshot))
                assertTrue(
                    "Retry button (重试/重试中…) must remain focused during in-place retry; visible ${describeVisible(snapshot)}",
                    findLabelNode("重试中…", focused = true, snapshot) != null ||
                        findLabelNode("重试", focused = true, snapshot) != null,
                )
                snapshot.firstOrNull { it.text?.toString()?.contains("请先登录账号") == true }
            }
            label("重试", focused = true)
            assertEquals(null, findLabelNode("刷新", focused = true))

            // 1b) Click 重试 again -> page 1 loads -> focus lands cleanly on 播放全部.
            sendKey(KeyEvent.KEYCODE_DPAD_CENTER)

            label("首屏曲1")
            label("首屏曲2")
            label("播放全部", focused = true)

            // 2) Navigate down to 加载更多 -> DPAD_CENTER -> HTTP 500 failure -> focus STAYS on retryable 加载更多 (Audit #5).
            dpadUntilFocused(KeyEvent.KEYCODE_DPAD_DOWN, "加载更多", maxSteps = 6)
            sendKey(KeyEvent.KEYCODE_DPAD_CENTER)

            await("append error banner visible") {
                nodes().firstOrNull { it.text?.toString()?.contains("加载更多失败") == true }
            }
            label("加载更多", focused = true)
            delay(200)
            label("加载更多", focused = true)

            // 3) Press DPAD_CENTER on 加载更多 again -> page 2 succeeds -> focus moves cleanly to first newly appended item.
            sendKey(KeyEvent.KEYCODE_DPAD_CENTER)
            label("追加第二页曲3")
            label("追加第二页曲3", focused = true)
            assertEquals(3, page1Calls.get())
            assertEquals(2, page2Calls.get())
        } finally {
            host?.close()
            runCatching { server.shutdown() }
        }
    }

    @Test fun libraryCloudMultiSourceSwitcherOmitsVipBadgeAndScrollsToOffscreenSource() = runBlocking<Unit> {
        val host = launchIsolated { plugins, _, _ ->
            for (idx in 1..8) {
                installPlugin(
                    plugins,
                    platform = "云端多源测试平台$idx",
                    urlSlug = "focus-multi-cloud-$idx",
                    source = """
                        module.exports = {
                          platform: '云端多源测试平台$idx',
                          version: '1.0.0',
                          userVariables: [{ key: 'cookie', name: 'Cookie' }],
                          getAccountInfo() {
                            return {
                              status: 'authenticated',
                              level: 'Lv.10',
                              profile: { nickname: '用户$idx' },
                              entitlements: [{ name: '黑胶SVIP', status: 'active' }]
                            };
                          },
                          getMusicSheetInfo() { return { isEnd: true, musicList: [] }; },
                          getUserPlaylists() { return { isEnd: true, data: [{ id: 'mp-$idx', title: '多源歌单$idx' }] }; }
                        };
                    """.trimIndent(),
                    variables = JSONObject().put("cookie", "MUSIC_U=ok$idx"),
                )
            }
        }
        try {
            instrumentation.runOnMainSync {
                host.activity.libraryViewModel.open("cloud")
                host.activity.page = "library"
            }
            label("云端多源测试平台1")
            label("多源歌单1")
            assertFalse(
                "Multi-source cloud pills must omit Lv/VIP suffixes (#26); visible ${describeVisible()}",
                nodes().any {
                    val t = it.text?.toString().orEmpty()
                    t.contains("Lv.10") || t.contains("黑胶SVIP")
                },
            )

            focusLabel("云端多源测试平台1")
            dpadUntilFocused(KeyEvent.KEYCODE_DPAD_RIGHT, "云端多源测试平台8", maxSteps = 8)
            val eighthNode = label("云端多源测试平台8", focused = true)
            val bounds = Rect().also { eighthNode.getBoundsInScreen(it) }
            val screenWidth = targetContext.resources.displayMetrics.widthPixels
            assertTrue(
                "Offscreen cloud pill must horizontally scroll into visible screen bounds ($bounds vs width=$screenWidth)",
                bounds.left >= 0 && bounds.right <= screenWidth && bounds.width() > 0,
            )
            // D-pad hover must NOT switch active cloud source until DPAD_CENTER commits.
            label("多源歌单1")

            sendKey(KeyEvent.KEYCODE_DPAD_CENTER)
            label("多源歌单8")
        } finally {
            host.close()
        }
    }
}
