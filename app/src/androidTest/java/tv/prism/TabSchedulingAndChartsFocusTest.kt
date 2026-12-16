package tv.prism

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context.MODE_PRIVATE
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.io.File
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tv.prism.diagnostics.PluginHealthStatus
import tv.prism.diagnostics.RuntimeDiagnostics
import tv.prism.library.MusicLibrary
import tv.prism.library.Song
import tv.prism.playback.ActiveQueue
import tv.prism.playback.PlaybackPhase
import tv.prism.playback.ResumeStore
import tv.prism.sources.CallPriority
import tv.prism.sources.Plugin
import tv.prism.sources.PluginWorkers
import tv.prism.sources.PluginsState

/**
 * Emulator regression proofs for:
 * 1) 8-plugin / 2-worker TV tab switching & hot-search / chart-preview scheduling (zero starvation,
 *    capped sequential hot-search cancelled on tab exit, zero false TIMEOUT diagnostics).
 * 2) Discover -> 音乐榜单 (`AllChartsView`) `ChoicePopup` open & Back focus restoration (zero stray
 *    focus flash on option #0 when opening or on chart card #0 when pressing Back).
 */
@RunWith(AndroidJUnit4::class)
class TabSchedulingAndChartsFocusTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val prefsName = "test-tab-charts-${UUID.randomUUID()}"
    private val isolatedStorageDir by lazy {
        File(context.cacheDir, "tab-charts-storage-${UUID.randomUUID()}").apply { mkdirs() }
    }
    private val isolatedStorageContext by lazy {
        object : ContextWrapper(context) {
            override fun getFilesDir(): File = isolatedStorageDir
        }
    }
    private val startedActivities = mutableListOf<MainActivity>()

    @Before
    fun setUp() {
        instrumentation.setInTouchMode(false)
        RuntimeDiagnostics.resetForTest()
        resetQueue()
    }

    @After
    fun tearDown() {
        instrumentation.uiAutomation.setOnAccessibilityEventListener(null)
        instrumentation.waitForIdleSync()
        val deadline = SystemClock.uptimeMillis() + 1_500L
        for (activity in startedActivities) {
            if (!activity.isFinishing && !activity.isDestroyed) {
                instrumentation.runOnMainSync { activity.finish() }
            }
            while (!activity.isDestroyed && SystemClock.uptimeMillis() < deadline) {
                Thread.sleep(20)
            }
        }
        startedActivities.clear()
        resetQueue()
        val automation = instrumentation.uiAutomation
        while (SystemClock.uptimeMillis() < deadline) {
            val alive = automation.windows?.any {
                it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.root?.packageName == context.packageName
            } == true
            if (!alive) break
            Thread.sleep(20)
        }
        instrumentation.waitForIdleSync()
        context.getSharedPreferences(prefsName, MODE_PRIVATE).edit().clear().commit()
        if (Build.VERSION.SDK_INT >= 24) {
            context.deleteSharedPreferences(prefsName)
        }
        isolatedStorageDir.deleteRecursively()
    }

    private fun resetQueue() {
        instrumentation.runOnMainSync {
            ActiveQueue.songs = emptyList()
            ActiveQueue.index = -1
            ActiveQueue.radio = false
            ActiveQueue.personalRadar = null
            ActiveQueue.source = null
            ActiveQueue.failureDetail = ""
            ActiveQueue.phase = PlaybackPhase.Connecting
        }
    }

    private fun start(): MainActivity {
        val preferences = context.getSharedPreferences(prefsName, MODE_PRIVATE)
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        val isolateState = ActivityLifecycleCallback { activity, stage ->
            if (stage == Stage.PRE_ON_CREATE && activity is MainActivity) {
                activity.searchPreferences = preferences
                activity.resumeStore = ResumeStore(isolatedStorageContext)
                activity.library = MusicLibrary(isolatedStorageContext)
            }
        }
        monitor.addLifecycleCallback(isolateState)
        return try {
            instrumentation.setInTouchMode(false)
            (instrumentation.startActivitySync(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as MainActivity).also { activity ->
                startedActivities += activity
                val automation = instrumentation.uiAutomation
                val focusDeadline = SystemClock.uptimeMillis() + 2_500L
                while (SystemClock.uptimeMillis() < focusDeadline) {
                    val windowFocusedInWm = automation.windows?.any {
                        it.isFocused && it.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                            it.root?.packageName == context.packageName
                    } == true
                    if (activity.hasWindowFocus() && windowFocusedInWm) {
                        instrumentation.setInTouchMode(false)
                        if (!activity.window.decorView.isInTouchMode) break
                    }
                    Thread.sleep(20)
                }
                instrumentation.waitForIdleSync()
            }
        } finally {
            monitor.removeLifecycleCallback(isolateState)
        }
    }

    private fun nodes(): List<AccessibilityNodeInfo> {
        val automation = instrumentation.uiAutomation
        automation.serviceInfo?.let { info ->
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            automation.serviceInfo = info
        }
        val activeRoot = automation.rootInActiveWindow ?: automation.windows
            ?.asSequence()
            ?.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            ?.sortedByDescending { it.layer }
            ?.mapNotNull { it.root }
            ?.firstOrNull { it.packageName?.toString() == context.packageName }
        val found = mutableListOf<AccessibilityNodeInfo>()
        activeRoot?.let(found::add)
        var index = 0
        while (index < found.size) {
            val node = found[index++]
            repeat(node.childCount) { child -> node.getChild(child)?.let(found::add) }
        }
        return found
    }

    private suspend fun <T : Any> await(label: String, timeout: Long = 10_000L, find: () -> T?): T {
        try {
            return withTimeout(timeout) {
                var match = find()
                while (match == null) {
                    delay(40)
                    match = find()
                }
                match
            }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw AssertionError(
                "Expected $label; visible " + nodes().mapNotNull {
                    val text = it.text ?: it.contentDescription
                    if (it.isFocused) "[$text @ ${it.className}]" else text?.toString()
                }.take(50),
                e,
            )
        }
    }

    private suspend fun label(name: String, focused: Boolean = false, timeout: Long = 10_000L) =
        await(if (focused) "$name (focused)" else name, timeout) {
            nodes().firstOrNull { node ->
                val matches = node.text?.toString() == name || node.contentDescription?.toString() == name
                matches && (!focused || node.isFocused || generateSequence(node.parent) { it.parent }.any { it.isFocused })
            }
        }

    private fun eventLabel(event: AccessibilityEvent): String {
        val parts = mutableListOf<String>()
        event.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let(parts::add)
        event.text.mapNotNull { it?.toString()?.takeIf { s -> s.isNotBlank() } }.forEach(parts::add)
        event.source?.let { src ->
            src.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let(parts::add)
            src.text?.toString()?.takeIf { it.isNotBlank() }?.let(parts::add)
            repeat(src.childCount) { i ->
                val child = src.getChild(i)
                child?.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let(parts::add)
                child?.text?.toString()?.takeIf { it.isNotBlank() }?.let(parts::add)
            }
        }
        return parts.distinct().joinToString(" | ")
    }

    private fun startDelayServer(): MockWebServer {
        return MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val delayMs = request.requestUrl?.queryParameter("ms")?.toLongOrNull()?.coerceIn(0L, 5_000L) ?: 0L
                    if (delayMs > 0L) Thread.sleep(delayMs)
                    return MockResponse().setResponseCode(200).setBody("""{"ok":true}""")
                }
            }
            start()
        }
    }

    @Test
    fun eightPluginsTwoWorkerTabSwitchAvoidsHotSearchStormAndFalseTimeout() = runBlocking<Unit> {
        val originalWorkers = PluginWorkers.saved(context)
        PluginWorkers.save(context, 2)
        val server = startDelayServer()
        val baseUrl = server.url("/delay").toString()
        val activity = start()
        val state = activity.plugins.state as MutableStateFlow<PluginsState>
        val originalPlugins = state.value
        val originalChartPlugin = activity.chartPluginId
        val originalRecommendPlugin = activity.recommendationPluginId

        val plugins = (1..8).map { i ->
            val id = "tv-sched-$i"
            val name = "测试源$i"
            val code = """
                const axios = require('axios');
                module.exports = {
                  platform: '$name',
                  async getHotSearch(type) {
                    if (type !== 'music') return [];
                    await axios.get('$baseUrl?ms=380&src=$i&m=hot');
                    return [{ title: '热搜词$i' }];
                  },
                  async getRecommendSheetTags() {
                    await axios.get('$baseUrl?ms=80&src=$i&m=tags');
                    return { pinned: [{ id: 'hot', title: '热门' }], data: [] };
                  },
                  async getRecommendSheetsByTag(tag, page) {
                    await axios.get('$baseUrl?ms=110&src=$i&m=sheets');
                    return { data: [{ id: 'sheet-$i-1', title: '推荐歌单$i' }, { id: 'sheet-$i-2', title: '精选歌单$i' }], isEnd: true };
                  },
                  async getMusicSheetInfo() {
                    return { musicList: [], isEnd: true };
                  },
                  async getTopLists() {
                    await axios.get('$baseUrl?ms=80&src=$i&m=charts');
                    return [{
                      title: '官方榜',
                      data: [
                        { id: 'c-$i-1', title: '飙升榜$i' },
                        { id: 'c-$i-2', title: '热歌榜$i' },
                        { id: 'c-$i-3', title: '新歌榜$i' },
                        { id: 'c-$i-4', title: '流行榜$i' },
                        { id: 'c-$i-5', title: '经典榜$i' }
                      ]
                    }];
                  },
                  async getTopListDetail(item, page) {
                    await axios.get('$baseUrl?ms=180&src=$i&m=detail&c=' + item.id);
                    return {
                      musicList: [{ id: item.id + '-s1', title: item.title + '冠军曲', artist: '歌手$i' }],
                      isEnd: true
                    };
                  },
                  async search(query, page, type) {
                    return { data: [], isEnd: true };
                  }
                };
            """.trimIndent()
            Plugin(
                id = id,
                url = "",
                source = code,
                metadata = JSONObject()
                    .put("platform", name)
                    .put("search", true)
                    .put("hotSearch", true)
                    .put("recommendTags", true)
                    .put("recommendSheets", true)
                    .put("sheetInfo", true)
                    .put("topLists", true)
                    .put("topDetail", true),
                variables = JSONObject(),
            )
        }

        try {
            await("player controller") { activity.controller }
            RuntimeDiagnostics.resetForTest()
            instrumentation.runOnMainSync {
                activity.reduceMotion = true
                state.value = PluginsState(plugins = plugins)
                activity.recommendationPluginId = plugins.first().id
                activity.chartPluginId = plugins.first().id
                activity.page = "home"
            }
            activity.discoverySession.invalidateChartCache()
            delay(250)

            // 1) Real TV top-nav sweep: focus 首页 tab -> sweep Right past 搜索 (120ms) -> 我的 (120ms) -> 发现 + OK:
            //    Must fire 0 getHotSearch calls, 1 getTopLists (no duplicate!), and 0 invisible chart previews (c2..c4).
            val homeTab = generateSequence(label("首页")) { it.parent }.first { it.isFocusable }
            assertTrue(homeTab.performAction(AccessibilityNodeInfo.ACTION_FOCUS))
            label("首页", focused = true)
            val discoverStartMs = SystemClock.uptimeMillis()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT) // 搜索
            delay(120)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT) // 我的
            delay(120)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT) // 发现
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)

            label("推荐歌单1", timeout = 12_000L)
            label("飙升榜1", timeout = 12_000L)
            val discoverReadyMs = SystemClock.uptimeMillis() - discoverStartMs
            delay(400)

            val eventsAfterSweep = RuntimeDiagnostics.eventsSnapshot()
            val hotSearchCallsOnSweep = eventsAfterSweep.count { it.action == "getHotSearch" }
            val topListsCallsOnSweep = eventsAfterSweep.count { it.action == "getTopLists" }
            val topDetailCallsOnSweep = eventsAfterSweep.count { it.action == "getTopListDetail" }
            android.util.Log.i(
                "TabSchedProof",
                "sweep: discoverReadyMs=$discoverReadyMs hotSearchCallsOnSweep=$hotSearchCallsOnSweep " +
                    "topListsCalls=$topListsCallsOnSweep topDetailCalls=$topDetailCallsOnSweep totalEvents=${eventsAfterSweep.size}",
            )
            assertEquals("Fast top-bar sweep past Search should fire 0 getHotSearch; events=$eventsAfterSweep", 0, hotSearchCallsOnSweep)
            assertEquals("Discover entry must fire getTopLists once (no duplicate); events=$eventsAfterSweep", 1, topListsCallsOnSweep)
            assertEquals("Discover root must only fetch lead chart detail (not invisible c2..c4); events=$eventsAfterSweep", 1, topDetailCallsOnSweep)

            // 2) Visit Search, wait for first hot search, leave mid-way to Discover, then return to Search:
            //    - Leaving mid-way must NOT dispatch PluginService.cancel (no sandbox reload!)
            //    - The in-flight call finishes into hotSearchCache, so returning to Search hits cache with 0 new calls!
            //    - ZERO false TIMEOUT events and ZERO plugins marked FAILING.
            RuntimeDiagnostics.resetForTest()
            val cancelsBeforeLeave = activity.plugins.client.cancelDispatchCount.get()
            instrumentation.runOnMainSync { activity.page = "search" }
            label("热搜词1", timeout = 10_000L)
            // Leave Search while remaining providers are still pending.
            instrumentation.runOnMainSync { activity.page = "discover" }
            delay(800)
            val cancelsAfterLeave = activity.plugins.client.cancelDispatchCount.get() - cancelsBeforeLeave

            val eventsAfterSearch = RuntimeDiagnostics.eventsSnapshot()
            val hotSearchEvents = eventsAfterSearch.filter { it.action == "getHotSearch" }
            val timeoutErrors = eventsAfterSearch.filter { it.errorCode == "TIMEOUT" }
            val failingPlugins = RuntimeDiagnostics.pluginHealth.value.filterValues {
                it.status == PluginHealthStatus.FAILING
            }

            // Return to Search: must hit hotSearchCache with 0 extra getHotSearch IPC calls!
            val countBeforeReturn = RuntimeDiagnostics.eventsSnapshot().count { it.action == "getHotSearch" }
            val returnStartMs = SystemClock.uptimeMillis()
            instrumentation.runOnMainSync { activity.page = "search" }
            label("热搜词1", timeout = 3_000L)
            val returnHitMs = SystemClock.uptimeMillis() - returnStartMs
            delay(500)
            val extraCallsOnReturn = RuntimeDiagnostics.eventsSnapshot().count { it.action == "getHotSearch" } - countBeforeReturn

            android.util.Log.i(
                "TabSchedProof",
                "searchThenLeave: hotSearchCount=${hotSearchEvents.size} cancelDispatched=$cancelsAfterLeave " +
                    "returnHitMs=$returnHitMs extraCallsOnReturn=$extraCallsOnReturn " +
                    "timeoutErrors=${timeoutErrors.size} failingPlugins=${failingPlugins.size}",
            )
            assertEquals(
                "Leaving Search mid-flight must NOT cancel in-flight worker (avoids loadSandbox reload)",
                0,
                cancelsAfterLeave,
            )
            assertEquals(
                "Returning to Search must serve hotSearchCache with 0 extra IPC calls",
                0,
                extraCallsOnReturn,
            )
            assertTrue(
                "Hot search should stop dispatching after leaving (never 8), got ${hotSearchEvents.size}: $hotSearchEvents",
                hotSearchEvents.size in 1..4,
            )
            assertTrue(
                "Must record ZERO false TIMEOUT events on tab exit / queue wait, got: $timeoutErrors",
                timeoutErrors.isEmpty(),
            )
            assertTrue(
                "No healthy plugin should be falsely poisoned to FAILING, got: $failingPlugins",
                failingPlugins.isEmpty(),
            )
        } finally {
            server.shutdown()
            PluginWorkers.save(context, originalWorkers)
            instrumentation.runOnMainSync {
                state.value = originalPlugins
                activity.chartPluginId = originalChartPlugin
                activity.recommendationPluginId = originalRecommendPlugin
                activity.discoverySession.invalidateChartCache()
                activity.finish()
            }
        }
    }

    @Test
    fun benchmarkBeforeVsAfterEightPluginScheduling() = runBlocking<Unit> {
        val originalWorkers = PluginWorkers.saved(context)
        PluginWorkers.save(context, 2)
        val server = startDelayServer()
        val baseUrl = server.url("/delay").toString()
        val activity = start()
        val client = activity.plugins.client

        val plugins = (1..8).map { i ->
            val id = "bench-src-$i"
            val name = "基准源$i"
            val code = """
                const axios = require('axios');
                module.exports = {
                  platform: '$name',
                  async getHotSearch(type) {
                    await axios.get('$baseUrl?ms=550&src=$i&m=hot');
                    return [{ title: '热搜$i' }];
                  },
                  async getRecommendSheetTags() {
                    await axios.get('$baseUrl?ms=100&src=$i&m=tags');
                    return { pinned: [{ id: 'hot', title: '热门' }], data: [] };
                  },
                  async getRecommendSheetsByTag() {
                    await axios.get('$baseUrl?ms=120&src=$i&m=sheets');
                    return { data: [{ id: 's-$i', title: '推荐$i' }], isEnd: true };
                  },
                  async getTopLists() {
                    await axios.get('$baseUrl?ms=100&src=$i&m=charts');
                    return [{ title: '官方榜', data: [{ id: 'c1', title: '榜1' }, { id: 'c2', title: '榜2' }, { id: 'c3', title: '榜3' }, { id: 'c4', title: '榜4' }] }];
                  },
                  async getTopListDetail(item) {
                    await axios.get('$baseUrl?ms=220&src=$i&m=detail&c=' + item.id);
                    return { musicList: [{ id: item.id + '-1', title: item.title + '曲', artist: '歌手' }], isEnd: true };
                  }
                };
            """.trimIndent()
            Plugin(
                id = id,
                url = "",
                source = code,
                metadata = JSONObject()
                    .put("platform", name)
                    .put("hotSearch", true)
                    .put("recommendTags", true)
                    .put("recommendSheets", true)
                    .put("sheetInfo", true)
                    .put("topLists", true)
                    .put("topDetail", true),
                variables = JSONObject(),
            )
        }

        try {
            await("player controller") { activity.controller }
            // Warm up both workers so Before & After run on identically warm WebView sandboxes.
            coroutineScope {
                listOf(plugins[0], plugins[1]).map { p ->
                    async { client.call(p.source, p.variables, "getRecommendSheetTags", JSONArray(), p.id) }
                }.awaitAll()
            }

            // === BASELINE (BEFORE): 8 parallel CATALOG getHotSearch with outer 1200ms timeout
            //     competing directly with Discover root (tags + sheets + topLists + 4 previews) ===
            RuntimeDiagnostics.resetForTest()
            val beforeCancelsStart = client.cancelDispatchCount.get()
            val beforeStart = SystemClock.uptimeMillis()
            var beforeDiscoverReadyMs = 0L
            coroutineScope {
                val oldHotStorm = launch {
                    plugins.map { p ->
                        async {
                            runCatching {
                                withTimeout(1_200L) {
                                    client.call(
                                        p.source, p.variables, "getHotSearch",
                                        JSONArray().put("music"), p.id,
                                        priority = CallPriority.CATALOG,
                                    )
                                }
                            }
                        }
                    }.awaitAll()
                }
                delay(40) // User leaves Search for Discover right after hot-search storm enters queue
                val discoverJob = async {
                    val t0 = SystemClock.uptimeMillis()
                    val rec = async {
                        client.call(plugins[0].source, plugins[0].variables, "getRecommendSheetTags", JSONArray(), plugins[0].id, priority = CallPriority.CATALOG)
                        client.call(plugins[0].source, plugins[0].variables, "getRecommendSheetsByTag", JSONArray(), plugins[0].id, priority = CallPriority.CATALOG)
                    }
                    val charts = async {
                        client.call(plugins[0].source, plugins[0].variables, "getTopLists", JSONArray(), plugins[0].id, priority = CallPriority.CATALOG)
                        client.call(plugins[0].source, plugins[0].variables, "getTopListDetail", JSONArray().put(JSONObject().put("id", "c1")), plugins[0].id, priority = CallPriority.CATALOG)
                    }
                    rec.await()
                    charts.await()
                    beforeDiscoverReadyMs = SystemClock.uptimeMillis() - t0
                    // Old Discover root also prefetched 3 invisible chart previews (c2..c4) in parallel:
                    listOf("c2", "c3", "c4").map { cid ->
                        async {
                            runCatching {
                                withTimeout(1_200L) {
                                    client.call(plugins[0].source, plugins[0].variables, "getTopListDetail", JSONArray().put(JSONObject().put("id", cid)), plugins[0].id, priority = CallPriority.BACKGROUND)
                                }
                            }
                        }
                    }.awaitAll()
                }
                discoverJob.await()
                oldHotStorm.join()
            }
            val beforeTotalMs = SystemClock.uptimeMillis() - beforeStart
            val beforeCancels = client.cancelDispatchCount.get() - beforeCancelsStart
            val beforeEvents = RuntimeDiagnostics.eventsSnapshot()
            val beforeTimeouts = beforeEvents.count { it.errorCode == "TIMEOUT" }
            val beforeFailing = RuntimeDiagnostics.pluginHealth.value.count { it.value.status == PluginHealthStatus.FAILING }

            // Re-warm workers cleanly in case baseline cancels triggered sandbox reloads.
            coroutineScope {
                listOf(plugins[0], plugins[1]).map { p ->
                    async { client.call(p.source, p.variables, "getRecommendSheetTags", JSONArray(), p.id) }
                }.awaitAll()
            }

            // === OPTIMIZED (AFTER): BACKGROUND priority + adaptive bounded concurrency (1 on 2-worker)
            //     + stop dispatching on tab exit without cancelling in-flight worker + no invisible Discover-root previews ===
            RuntimeDiagnostics.resetForTest()
            val afterCancelsStart = client.cancelDispatchCount.get()
            val afterStart = SystemClock.uptimeMillis()
            var afterDiscoverReadyMs = 0L
            var afterTabActive = true
            coroutineScope {
                val newHotBg = launch {
                    val concurrency = PluginWorkers.backgroundConcurrency(context)
                    val nextIdx = AtomicInteger(0)
                    val nonEmpty = AtomicInteger(0)
                    repeat(concurrency) {
                        launch {
                            while (afterTabActive && nonEmpty.get() < 4) {
                                val p = plugins.getOrNull(nextIdx.getAndIncrement()) ?: break
                                val ok = withContext(NonCancellable) {
                                    runCatching {
                                        client.call(
                                            p.source, p.variables, "getHotSearch",
                                            JSONArray().put("music"), p.id,
                                            timeoutMs = 8_000L, priority = CallPriority.BACKGROUND,
                                        )
                                    }.isSuccess
                                }
                                if (ok) nonEmpty.incrementAndGet()
                            }
                        }
                    }
                }
                delay(40) // User leaves Search for Discover -> stop dispatching new hot-search sources
                afterTabActive = false
                val discoverJob = async {
                    val t0 = SystemClock.uptimeMillis()
                    val rec = async {
                        client.call(plugins[0].source, plugins[0].variables, "getRecommendSheetTags", JSONArray(), plugins[0].id, priority = CallPriority.CATALOG)
                        client.call(plugins[0].source, plugins[0].variables, "getRecommendSheetsByTag", JSONArray(), plugins[0].id, priority = CallPriority.CATALOG)
                    }
                    val charts = async {
                        client.call(plugins[0].source, plugins[0].variables, "getTopLists", JSONArray(), plugins[0].id, priority = CallPriority.CATALOG)
                        client.call(plugins[0].source, plugins[0].variables, "getTopListDetail", JSONArray().put(JSONObject().put("id", "c1")), plugins[0].id, priority = CallPriority.CATALOG)
                    }
                    rec.await()
                    charts.await()
                    afterDiscoverReadyMs = SystemClock.uptimeMillis() - t0
                }
                discoverJob.await()
                newHotBg.join()
            }
            val afterTotalMs = SystemClock.uptimeMillis() - afterStart
            val afterCancels = client.cancelDispatchCount.get() - afterCancelsStart
            val afterEvents = RuntimeDiagnostics.eventsSnapshot()
            val afterTimeouts = afterEvents.count { it.errorCode == "TIMEOUT" }
            val afterFailing = RuntimeDiagnostics.pluginHealth.value.count { it.value.status == PluginHealthStatus.FAILING }

            // === 4-WORKER ADAPTIVE PARALLELISM PROOF: concurrency=2 runs 4 hot-search calls ~2x faster than serial ===
            PluginWorkers.save(context, 4)
            coroutineScope {
                plugins.take(4).map { p ->
                    async { client.call(p.source, p.variables, "getRecommendSheetTags", JSONArray(), p.id) }
                }.awaitAll()
            }
            val serialStart = SystemClock.uptimeMillis()
            for (p in plugins.take(4)) {
                client.call(p.source, p.variables, "getHotSearch", JSONArray().put("music"), p.id, timeoutMs = 8_000L, priority = CallPriority.BACKGROUND)
            }
            val fourSourceSerialMs = SystemClock.uptimeMillis() - serialStart

            val boundedStart = SystemClock.uptimeMillis()
            val conc4 = PluginWorkers.backgroundConcurrency(context)
            assertEquals(2, conc4)
            coroutineScope {
                val idx = AtomicInteger(0)
                repeat(conc4) {
                    launch {
                        while (true) {
                            val p = plugins.take(4).getOrNull(idx.getAndIncrement()) ?: break
                            client.call(p.source, p.variables, "getHotSearch", JSONArray().put("music"), p.id, timeoutMs = 8_000L, priority = CallPriority.BACKGROUND)
                        }
                    }
                }
            }
            val fourSourceBoundedParallelMs = SystemClock.uptimeMillis() - boundedStart

            android.util.Log.i(
                "TabSchedBench",
                "BEFORE(2w): discoverReadyMs=$beforeDiscoverReadyMs totalMs=$beforeTotalMs ipcEvents=${beforeEvents.size} cancels=$beforeCancels timeouts=$beforeTimeouts failing=$beforeFailing",
            )
            android.util.Log.i(
                "TabSchedBench",
                "AFTER(2w):  discoverReadyMs=$afterDiscoverReadyMs totalMs=$afterTotalMs ipcEvents=${afterEvents.size} cancels=$afterCancels timeouts=$afterTimeouts failing=$afterFailing",
            )
            android.util.Log.i(
                "TabSchedBench",
                "4-WORKER:   serial4Ms=$fourSourceSerialMs boundedParallel2xMs=$fourSourceBoundedParallelMs",
            )

            assertTrue(
                "Optimized Discover ready ($afterDiscoverReadyMs ms) must be significantly faster than baseline ($beforeDiscoverReadyMs ms)",
                afterDiscoverReadyMs < (beforeDiscoverReadyMs * 0.70).toLong(),
            )
            assertEquals("Optimized path must dispatch 0 worker cancels (0 sandbox reloads)", 0, afterCancels)
            assertEquals("Optimized path must record 0 false TIMEOUTs", 0, afterTimeouts)
            assertEquals("Optimized path must mark 0 plugins FAILING", 0, afterFailing)
            assertTrue(
                "4-worker bounded parallel ($fourSourceBoundedParallelMs ms) must beat forced serial ($fourSourceSerialMs ms)",
                fourSourceBoundedParallelMs < (fourSourceSerialMs * 0.70).toLong(),
            )
        } finally {
            server.shutdown()
            PluginWorkers.save(context, originalWorkers)
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun discoverAllChartsChoicePopupOpenAndBackHasZeroFocusFlash() = runBlocking<Unit> {
        val activity = start()
        val state = activity.plugins.state as MutableStateFlow<PluginsState>
        val originalPlugins = state.value
        val originalChartPlugin = activity.chartPluginId
        val originalRecommendPlugin = activity.recommendationPluginId
        val originalSelectedGroup = activity.discoverySession.selectedChartGroup

        val plugin = Plugin(
            id = "chart-group-flash-fixture",
            url = "",
            source = """
                module.exports = {
                  platform: '分组防闪测试',
                  getTopLists() {
                    return [
                      { title: '官方榜', data: [{ id: 'g0-1', title: '飙升榜' }, { id: 'g0-2', title: '新歌榜' }] },
                      { title: '特色榜', data: [{ id: 'g1-1', title: '抖音榜' }, { id: 'g1-2', title: '国风榜' }] },
                      { title: '全球榜', data: [{ id: 'g2-1', title: '欧美榜' }, { id: 'g2-2', title: '日韩榜' }] }
                    ];
                  },
                  getTopListDetail(item) {
                    return { musicList: [{ id: item.id + '-s1', title: item.title + '首曲', artist: '歌手' }], isEnd: true };
                  }
                };
            """.trimIndent(),
            metadata = JSONObject()
                .put("platform", "分组防闪测试")
                .put("topLists", true)
                .put("topDetail", true),
            variables = JSONObject(),
        )

        val focusTrace = Collections.synchronizedList(mutableListOf<String>())
        val eventCounter = AtomicInteger(0)
        instrumentation.uiAutomation.setOnAccessibilityEventListener { event ->
            if (event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED ||
                event.eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED
            ) {
                val lbl = eventLabel(event)
                if (lbl.isNotBlank()) {
                    eventCounter.incrementAndGet()
                    focusTrace.add(lbl)
                }
            }
        }

        try {
            await("player controller") { activity.controller }
            instrumentation.runOnMainSync {
                activity.reduceMotion = true
                state.value = PluginsState(plugins = listOf(plugin))
                activity.recommendationPluginId = ""
                activity.chartPluginId = plugin.id
                activity.discoverySession.selectedChartGroup = ""
                activity.page = "discover"
            }
            activity.discoverySession.invalidateChartCache()
            activity.discoverySession.loadCharts(plugin)

            // Enter 全部榜单 (`AllChartsView`).
            val link = generateSequence(label("全部榜单")) { it.parent }.first { it.isFocusable }
            assertTrue(link.performAction(AccessibilityNodeInfo.ACTION_FOCUS))
            label("全部榜单", focused = true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            label("飙升榜", focused = true)

            // Move Up to 榜单分组 (currently 官方榜), open ChoicePopup, select 全球榜 (index 2).
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
            label("榜单分组：官方榜", focused = true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            label("官方榜", focused = true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            label("特色榜", focused = true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            label("全球榜", focused = true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            label("欧美榜", focused = true)

            // Move Up back to 榜单分组：全球榜.
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
            label("榜单分组：全球榜", focused = true)
            delay(200)

            // Repeat open + Back twice to verify ZERO stray focus flash on option #0 or chart #0.
            repeat(2) { round ->
                focusTrace.clear()
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                label("全球榜", focused = true)
                delay(250)
                val openTrace = synchronized(focusTrace) { focusTrace.toList() }
                android.util.Log.i("TabSchedProof", "round=$round openTrace=$openTrace")
                assertFalse(
                    "Round $round: Opening ChoicePopup for 全球榜 MUST NOT flash focus on 官方榜 (option #0); trace=$openTrace",
                    openTrace.any { it.contains("官方榜") },
                )

                focusTrace.clear()
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                label("榜单分组：全球榜", focused = true)
                // Wait extra frames to catch any late focus steal onto the first chart card.
                delay(400)
                val backTrace = synchronized(focusTrace) { focusTrace.toList() }
                android.util.Log.i("TabSchedProof", "round=$round backTrace=$backTrace")
                assertFalse(
                    "Round $round: Pressing Back from ChoicePopup MUST NOT flash focus on 欧美榜 (1st chart card); trace=$backTrace",
                    backTrace.any { it.contains("欧美榜") },
                )
                label("榜单分组：全球榜", focused = true)
            }
        } finally {
            instrumentation.uiAutomation.setOnAccessibilityEventListener(null)
            instrumentation.runOnMainSync {
                state.value = originalPlugins
                activity.chartPluginId = originalChartPlugin
                activity.recommendationPluginId = originalRecommendPlugin
                activity.discoverySession.selectedChartGroup = originalSelectedGroup
                activity.discoverySession.invalidateChartCache()
                activity.finish()
            }
        }
    }

    @Test
    fun playerMenuKeyOpensQueueThenSongActionMenu() = runBlocking<Unit> {
        val activity = start()
        val state = activity.plugins.state as MutableStateFlow<PluginsState>
        val originalPlugins = state.value
        val plugin = Plugin(
            id = "menu-key-fixture",
            url = "",
            source = "module.exports = { platform: '菜单测试', search() { return { data: [], isEnd: true }; } };",
            metadata = JSONObject().put("platform", "菜单测试").put("search", true),
            variables = JSONObject(),
        )
        val song1 = Song(plugin.id, JSONObject().put("id", "m1").put("title", "测试歌曲一").put("artist", "测试歌手"))
        val song2 = Song(plugin.id, JSONObject().put("id", "m2").put("title", "测试歌曲二").put("artist", "测试歌手"))
        try {
            await("player controller") { activity.controller }
            instrumentation.runOnMainSync {
                activity.reduceMotion = true
                state.value = PluginsState(plugins = listOf(plugin))
                activity.queue = listOf(song1, song2)
                activity.queueIndex = 0
                activity.durationMs = 180_000L
                activity.playerOpen = true
            }
            delay(400)

            // 1st MENU press on Player -> opens Queue drawer with current song focused.
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_MENU)
            label("关闭播放列表")
            label("测试歌曲一", focused = true)

            // 2nd MENU press inside Queue on focused song -> opens Song Action Menu.
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_MENU)
            label("关闭菜单")
            label("添加到歌单")

            // 1st Back -> closes Song Action Menu back to Queue drawer.
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            label("关闭播放列表")
            label("测试歌曲一", focused = true)

            // 2nd Back -> closes Queue drawer back to Player.
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await("queue closed") { true.takeIf { !activity.queueOpen } }
            assertTrue("Player must remain open after closing Queue", activity.playerOpen)
        } finally {
            instrumentation.runOnMainSync {
                activity.queueOpen = false
                activity.playerOpen = false
                state.value = originalPlugins
                activity.finish()
            }
        }
    }
}
