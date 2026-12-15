package tv.prism

import android.content.Context
import android.content.Context.MODE_PRIVATE
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.geometry.Offset
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tv.prism.library.MusicLibrary
import tv.prism.library.Song
import tv.prism.playback.ActiveQueue
import tv.prism.playback.PlaybackPhase
import tv.prism.sources.Plugin
import tv.prism.sources.PluginClient
import tv.prism.sources.PluginReplacement
import tv.prism.sources.Plugins
import tv.prism.sources.cachedAccountInfo
import tv.prism.ui.widgets.PointerHoverGate

@RunWith(AndroidJUnit4::class)
class TvInteractionAuditTest {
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
                    activity.resolving?.cancel()
                    activity.streamSwap?.cancel()
                    activity.resetStream(activity.controller)
                    ActiveQueue.songs = emptyList()
                    ActiveQueue.order = tv.prism.playback.PlaybackOrder()
                    ActiveQueue.index = -1
                    ActiveQueue.phase = PlaybackPhase.Connecting
                    ActiveQueue.source = null
                    ActiveQueue.failureDetail = ""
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
            runCatching { instrumentation.setInTouchMode(false) }
            rootDir.deleteRecursively()
        }
    }

    private suspend fun launchIsolated(
        setup: suspend (Plugins, MusicLibrary, Context) -> Unit = { _, _, _ -> },
    ): IsolatedHost {
        instrumentation.setInTouchMode(false)
        val id = "tv-audit-${UUID.randomUUID()}"
        val rootDir = File(targetContext.cacheDir, id).apply { mkdirs() }
        val filesDir = File(rootDir, "files").apply { mkdirs() }
        val cacheDir = File(rootDir, "cache").apply { mkdirs() }
        val touchedPrefs = Collections.synchronizedSet(mutableSetOf<String>())
        val storage = object : ContextWrapper(targetContext) {
            override fun getFilesDir(): File = filesDir
            override fun getCacheDir(): File = cacheDir
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int) =
                targetContext.getSharedPreferences("$id-$name".also(touchedPrefs::add), mode)
        }
        val library = MusicLibrary(storage)
        val plugins = Plugins(storage, PluginClient(targetContext))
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
            instrumentation.runOnMainSync { activity.reduceMotion = true }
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

    private suspend fun label(name: String, focused: Boolean = false, timeout: Long = 8_000): AccessibilityNodeInfo =
        await(if (focused) "$name (focused)" else name, timeout) { findLabelNode(name, focused) }

    private suspend fun focusLabel(name: String) {
        val node = label(name)
        val focusable = generateSequence(node) { it.parent }.firstOrNull { it.isFocusable || it.isClickable }
            ?: throw AssertionError("No focusable ancestor for $name; visible ${describeVisible()}")
        assertTrue("ACTION_FOCUS failed for $name", focusable.performAction(AccessibilityNodeInfo.ACTION_FOCUS))
        label(name, focused = true)
    }

    @Test
    fun settingsLeftRailAutoSwitchesSectionOnDpadUpAndDownWithoutConfirm(): Unit = runBlocking {
        val host = launchIsolated()
        try {
            val act = host.activity
            instrumentation.runOnMainSync {
                act.page = "plugins"
                act.settingsViewModel.open("外观")
            }
            delay(250)
            focusLabel("外观")
            assertEquals("外观", act.settingsViewModel.state.value.section)

            // Even if touch mode was previously triggered, D-pad Down on the rail must auto-switch section
            instrumentation.setInTouchMode(true)
            delay(80)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            await("section auto-switched to 推荐") {
                act.settingsViewModel.state.value.section.takeIf { it == "推荐" }
            }
            label("推荐歌单")

            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            await("section auto-switched to 音源") {
                act.settingsViewModel.state.value.section.takeIf { it == "音源" }
            }
            label("添加音源")

            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
            await("section auto-switched back to 推荐") {
                act.settingsViewModel.state.value.section.takeIf { it == "推荐" }
            }
            label("推荐歌单")
        } finally {
            host.close()
        }
    }

    @Test
    fun developerDiagnosticsWith57PluginsNavigatesToBottomAndScrollsPluginInspector(): Unit = runBlocking {
        val host = launchIsolated { plugins, _, _ ->
            for (i in 1..57) {
                val padded = "%02d".format(i)
                plugins.importSource(
                    """
                    module.exports = {
                      platform: 'DiagSource_$padded',
                      version: '1.0.$i',
                      async search() { return { isEnd: true, data: [] }; }
                    };
                    """.trimIndent(),
                )
            }
        }
        try {
            val act = host.activity
            instrumentation.runOnMainSync {
                act.developerMode = true
                act.page = "plugins"
                act.settingsViewModel.open("开发者诊断")
            }
            delay(350)
            focusLabel("导出脱敏诊断报告")

            // Step down to the 57-plugin summary row (within 4 presses)
            var reachedSummary = false
            for (step in 0 until 5) {
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
                delay(150)
                if (findLabelNode("查看全部音源状态（57 个）", focused = true) != null) {
                    reachedSummary = true
                    break
                }
            }
            assertTrue("Should focus 查看全部音源状态（57 个） within 5 Down presses; visible=${describeVisible()}", reachedSummary)

            // Open the 57-plugin inspector dialog and verify D-pad scrolling across plugins
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            label("音源运行时健康（57 个）")
            label("DiagSource 01", focused = true)
            repeat(12) {
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
                delay(60)
            }
            label("DiagSource 13", focused = true)
            // Close inspector dialog and verify exact focus restoration
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            label("查看全部音源状态（57 个）", focused = true)

            // Continue pressing Down to reach the bottom 开发者模式 switch cleanly
            var reachedBottomSwitch = false
            for (step in 0 until 10) {
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
                delay(150)
                if (findLabelNode("开发者模式", focused = true) != null) {
                    reachedBottomSwitch = true
                    break
                }
            }
            assertTrue("Should reach bottom 开发者模式 switch even with 57 installed sources; visible=${describeVisible()}", reachedBottomSwitch)
        } finally {
            host.close()
        }
    }

    private fun pcm16Wave(seconds: Int): ByteArray {
        val sampleRate = 16_000
        val samples = sampleRate * seconds
        return ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + samples * 2)
            put("WAVEfmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(sampleRate)
            putInt(sampleRate * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray())
            putInt(samples * 2)
        }.array()
    }

    @Test
    fun queueLongPressThenBackPreservesFocusInQueueAndPlayer(): Unit = runBlocking {
        val wavBytes = pcm16Wave(seconds = 30)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "audio/wav")
                    .setHeader("Accept-Ranges", "bytes")
                    .setBody(Buffer().write(wavBytes))
        }
        server.start()
        lateinit var testPlugin: Plugin
        val host = launchIsolated { plugins, _, _ ->
            val wavUrl = server.url("/track.wav").toString()
            plugins.importSource(
                """
                module.exports = {
                    platform: '队列回焦音源',
                    version: '1.0.0',
                    async getMediaSource(item) {
                        return { url: '$wavUrl' };
                    }
                };
                """.trimIndent(),
            )
            testPlugin = plugins.state.value.plugins.single()
        }
        try {
            val act = host.activity
            val songs = listOf(
                Song(testPlugin.id, JSONObject().put("id", "t1").put("title", "测试曲目一").put("artist", "歌手甲").put("album", "专辑A").put("duration", 30), testPlugin.displayName),
                Song(testPlugin.id, JSONObject().put("id", "t2").put("title", "测试曲目二").put("artist", "歌手乙").put("album", "专辑B").put("duration", 30), testPlugin.displayName),
            )
            instrumentation.runOnMainSync {
                act.playQueue(songs, index = 0)
                act.playerOpen = true
            }
            await("Track 1 ready without skipping") {
                (act.queueIndex == 0 && act.playbackPhase == PlaybackPhase.Ready).takeIf { it }
            }
            await("PrismPlayer initial focus") { nodes().firstOrNull { it.isFocused } }

            focusLabel("接下来播放")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            await("QueueDialog open") { act.queueOpen.takeIf { it } }
            label("接下来播放")
            assertEquals("Active track must remain index 0", 0, act.queueIndex)
            label("测试曲目一", focused = true)

            // Long-press OK on a queue row. Menu closes the queue.
            val downAt = android.os.SystemClock.uptimeMillis()
            instrumentation.sendKeySync(KeyEvent(downAt, downAt, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 0))
            delay(android.view.ViewConfiguration.getLongPressTimeout().toLong() + 140)
            instrumentation.sendKeySync(KeyEvent(downAt, android.os.SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0))
            label("关闭菜单")
            await("TrackActionsMenu focused item") { nodes().firstOrNull { it.isFocused } }

            // Back #1 -> closes TrackActionsMenu, returns to QueueDialog WITHOUT losing focus
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await("TrackActionsMenu closed") { (findLabelNode("关闭菜单", focused = false) == null).takeIf { it } }
            assertTrue("QueueDialog must remain open after first Back", act.queueOpen)
            label("测试曲目一", focused = true)

            // D-pad Down inside QueueDialog works immediately without needing recovery
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            label("测试曲目二", focused = true)

            // Back #2 -> closes QueueDialog, returns to PrismPlayer WITHOUT losing focus
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await("QueueDialog closed") { (!act.queueOpen).takeIf { it } }
            assertTrue("PrismPlayer must remain open", act.playerOpen)
            await("PrismPlayer regained focus after QueueDialog closed") {
                nodes().firstOrNull { it.isFocused }
            }

            // Also verify TV PlayButton live hint updates in-place on Confirm without moving focus (Review #07):
            instrumentation.runOnMainSync { act.controller?.pause() }
            await("Paused track 1") { (!act.playing).takeIf { it } }
            focusLabel("播放")
            await("paused play button hint") { nodes().firstOrNull { it.text?.toString() == "播放" } }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            await("resumed play button hint") {
                true.takeIf { act.playing && nodes().any { it.text?.toString() == "暂停" } }
            }
            label("暂停", focused = true)
        } finally {
            host.close()
            runCatching { server.shutdown() }
        }
    }

    @Test
    fun easterEggArtistTopAlignedLayoutAndArtistSongListClearsHoverGateOnDpad(): Unit = runBlocking {
        val host = launchIsolated { plugins, _, _ ->
            plugins.importSource(
                """
                module.exports = {
                  platform: 'ArtistAuditSource',
                  version: '1.0.0',
                  async getArtistWorks(artist, page, type) {
                    if (type === 'album') return { isEnd: true, data: [] };
                    return {
                      isEnd: true,
                      data: [
                        { id: 's1', title: '代表作一', artist: '测试歌手', album: '首张专辑' },
                        { id: 's2', title: '代表作二', artist: '测试歌手', album: '首张专辑' },
                        { id: 's3', title: '代表作三', artist: '测试歌手', album: '首张专辑' }
                      ]
                    };
                  }
                };
                """.trimIndent(),
            )
        }
        try {
            val act = host.activity
            // 1. Verify Easter Egg artist detail uses top-aligned hero + 私藏色相 shelf + 客厅手记
            instrumentation.runOnMainSync {
                act.openShellvonEasterEgg("audit")
            }
            label("私藏色相")
            label("解锁「私藏配色」", focused = true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            label("深海微光", focused = true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            label("客厅手记")
            label("富贵与阿刁")

            // 2. Verify Artist song list clears PointerHoverGate on D-pad key press and holds single focus
            val plugin = host.plugins.state.value.plugins.first { it.displayName == "ArtistAuditSource" }
            instrumentation.runOnMainSync {
                PointerHoverGate.recordMouseMove(Offset(10f, 10f))
                PointerHoverGate.recordMouseMove(Offset(50f, 50f))
                assertTrue("PointerHoverGate should arm after real mouse move", PointerHoverGate.active)
                act.openBrowse(plugin, JSONObject().put("id", "a1").put("name", "测试歌手"), "artist")
            }
            label("代表作一")
            focusLabel("代表作一")

            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            label("代表作二", focused = true)
            assertFalse("D-pad key down must immediately disarm PointerHoverGate", PointerHoverGate.active)
            val focusedCount = nodes().count { it.isFocused }
            assertEquals("Exactly one node may hold focus in the artist song list", 1, focusedCount)
        } finally {
            host.close()
        }
    }

    @Test
    fun removingSourceFocusesNeighborAndThenAddButtonWithoutJumpingToAppearance(): Unit = runBlocking {
        val host = launchIsolated { plugins, _, _ ->
            listOf("RemoveSourceA", "RemoveSourceB", "RemoveSourceC").forEach { name ->
                plugins.importSource("module.exports = { platform: '$name', version: '1.0.0' };")
            }
        }
        try {
            val act = host.activity
            suspend fun removeCurrentlyFocusedSource(expectedDialogTitle: String) {
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                label("移除音源")
                var focusedRemove = false
                for (step in 0 until 8) {
                    if (findLabelNode("移除音源", focused = true) != null) {
                        focusedRemove = true
                        break
                    }
                    instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
                    delay(100)
                }
                assertTrue("Should reach 移除音源 in source action menu; visible=${describeVisible()}", focusedRemove)
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                label(expectedDialogTitle)
                label("取消", focused = true)
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
                label("移除音源", focused = true)
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            }

            instrumentation.runOnMainSync {
                act.page = "plugins"
            }
            label("外观", focused = true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            label("音源", focused = true)

            // Focus first source ("RemoveSourceA") and delete it -> focus must land on next neighbor ("RemoveSourceB"), never "外观"
            focusLabel("RemoveSourceA")
            removeCurrentlyFocusedSource("移除 RemoveSourceA？")
            label("RemoveSourceB", focused = true)
            assertTrue("外观 must never steal focus after removing a source", findLabelNode("外观", focused = true) == null)
            assertEquals(listOf("RemoveSourceB", "RemoveSourceC"), host.plugins.state.value.plugins.map { it.displayName })

            // Focus last source ("RemoveSourceC") and delete it -> focus must land on previous neighbor ("RemoveSourceB")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            label("RemoveSourceC", focused = true)
            removeCurrentlyFocusedSource("移除 RemoveSourceC？")
            label("RemoveSourceB", focused = true)
            assertTrue("外观 must never steal focus after removing the last source", findLabelNode("外观", focused = true) == null)
            assertEquals(listOf("RemoveSourceB"), host.plugins.state.value.plugins.map { it.displayName })

            // Remove the final remaining source ("RemoveSourceB") -> focus must land on "添加" in 音源 section, never "外观"
            removeCurrentlyFocusedSource("移除 RemoveSourceB？")
            label("添加", focused = true)
            assertTrue("外观 must never steal focus after removing all sources", findLabelNode("外观", focused = true) == null)
            assertTrue(host.plugins.state.value.plugins.isEmpty())
        } finally {
            host.close()
        }
    }

    @Test
    fun batchPluginReplacementSwitchResolvesAllCompatibleConflictsInOneConfirm(): Unit = runBlocking {
        val host = launchIsolated { plugins, _, _ ->
            listOf("MigrateA", "MigrateB", "MigrateC").forEach { name ->
                plugins.importSource("module.exports = { platform: '$name', version: '1.0.0' };")
            }
        }
        try {
            val act = host.activity
            instrumentation.runOnMainSync {
                act.page = "plugins"
            }
            label("外观", focused = true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            label("音源", focused = true)
            focusLabel("全部更新")

            val installed = host.plugins.state.value.plugins
            assertEquals(3, installed.size)
            instrumentation.runOnMainSync {
                installed.forEachIndexed { idx, old ->
                    val incomingSource = "module.exports = { platform: '${old.displayName}', version: '2.0.0' };"
                    val incoming = Plugin(
                        id = "incoming-$idx",
                        url = "https://cdn2.example/${old.displayName}.js",
                        source = incomingSource,
                        metadata = JSONObject().put("platform", old.displayName).put("version", "2.0.0"),
                        variables = JSONObject(),
                        origin = old.origin,
                    )
                    act.pluginReplacements.add(
                        PluginReplacement(
                            candidates = listOf(old),
                            incoming = incoming,
                            reason = "插件 srcUrl 切换到了不同来源（cdn2.example）",
                            allowSubscriptionUpdate = true,
                            allowIndependentInstall = false,
                        ),
                    )
                }
            }

            label("已有同名音源「MigrateA」")
            label("对本次其余 2 个待确认音源执行相同操作")
            label("覆盖更新", focused = true)

            // Press UP to reach the batch toggle switch, OK to enable, DOWN to land directly on "全部覆盖", OK to batch-apply!
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
            label("对本次其余 2 个待确认音源执行相同操作", focused = true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            label("全部覆盖")
            label("全部跳过")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            label("全部覆盖", focused = true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)

            await("All 3 replacements resolved in one batch confirmation") {
                (act.pluginReplacements.isEmpty() &&
                    host.plugins.state.value.plugins.all { it.metadata.optString("version") == "2.0.0" }).takeIf { it }
            }
            // Focus returns cleanly to "全部更新" on the 音源 page, never jumping to "外观"
            label("全部更新", focused = true)
            assertTrue("外观 must not receive focus after closing batch replacement dialog", findLabelNode("外观", focused = true) == null)
        } finally {
            host.close()
        }
    }

    private fun execShell(command: String) {
        instrumentation.uiAutomation.executeShellCommand(command).use { pfd ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).readBytes()
        }
    }

    @Test
    fun shortScreenNewPlaylistKeyboardDoesNotCoverCreateAction() = runBlocking<Unit> {
        val originalFlags = instrumentation.uiAutomation.serviceInfo?.flags
        execShell("wm density 160")
        execShell("wm size 1024x440")
        var host: IsolatedHost? = null
        try {
            host = launchIsolated { plugins, _, _ ->
                plugins.importSource("module.exports={platform:'UI Review',search(){return {data:[],isEnd:true}}};")
            }
            val act = host.activity
            val song = Song(
                host.plugins.state.value.plugins.single().id,
                JSONObject().put("id", "ui-1").put("title", "布局审查曲").put("artist", "审查歌手"),
            )
            instrumentation.runOnMainSync {
                act.queue = listOf(song)
                act.queueIndex = 0
                act.durationMs = 120_000L
                act.playerOpen = true
            }
            delay(500)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_MENU)
            label("关闭播放列表")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_MENU)
            label("关闭菜单")
            delay(250)
            repeat(10) {
                if (findLabelNode("添加到歌单", focused = true) == null) {
                    instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
                    delay(100)
                }
            }
            label("添加到歌单", focused = true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            label("创建并添加", focused = true)
            val edit = await("new playlist name field") {
                nodes().firstOrNull { it.className == "android.widget.EditText" }
            }
            assertTrue(edit.performAction(AccessibilityNodeInfo.ACTION_FOCUS))
            delay(250)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            instrumentation.uiAutomation.serviceInfo?.let { info ->
                info.flags = info.flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                instrumentation.uiAutomation.serviceInfo = info
            }
            await("soft keyboard visible") {
                instrumentation.uiAutomation.windows.firstOrNull {
                    it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD
                }
            }
            delay(700)
            val currentIme = instrumentation.uiAutomation.windows.first {
                it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD
            }
            val keyboard = Rect().also { currentIme.getBoundsInScreen(it) }
            val createNode = label("创建并添加")
            val createButton = generateSequence(createNode) { it.parent }.first { it.isClickable }
            val createBounds = Rect().also { createButton.getBoundsInScreen(it) }
            assertTrue(
                "Create action must remain above IME: create=$createBounds keyboard=$keyboard visible=${createButton.isVisibleToUser}",
                createButton.isVisibleToUser && !createBounds.isEmpty && createBounds.bottom <= keyboard.top,
            )
            val cancelNode = label("取消")
            val cancelButton = generateSequence(cancelNode) { it.parent }.first { it.isClickable }
            val cancelBounds = Rect().also { cancelButton.getBoundsInScreen(it) }
            assertTrue(
                "Cancel action must remain above IME: cancel=$cancelBounds keyboard=$keyboard visible=${cancelButton.isVisibleToUser}",
                cancelButton.isVisibleToUser && !cancelBounds.isEmpty && cancelBounds.bottom <= keyboard.top,
            )
        } finally {
            host?.close()
            execShell("wm size reset")
            execShell("wm density reset")
            val deadline = android.os.SystemClock.uptimeMillis() + 2_000L
            while (android.os.SystemClock.uptimeMillis() < deadline &&
                targetContext.resources.displayMetrics.widthPixels < 1920
            ) {
                delay(50)
            }
            if (originalFlags != null) {
                runCatching {
                    instrumentation.uiAutomation.serviceInfo?.let { info ->
                        info.flags = originalFlags
                        instrumentation.uiAutomation.serviceInfo = info
                    }
                }
            }
        }
    }

    @Test
    fun shortScreenRenamePlaylistKeyboardDoesNotCoverSaveAction() = runBlocking<Unit> {
        val originalFlags = instrumentation.uiAutomation.serviceInfo?.flags
        execShell("wm density 160")
        execShell("wm size 1024x440")
        var host: IsolatedHost? = null
        try {
            host = launchIsolated { plugins, library, _ ->
                plugins.importSource("module.exports={platform:'Rename UI Review',search(){return {data:[],isEnd:true}}};")
                library.create("布局审查歌单")
            }
            val act = host.activity
            instrumentation.runOnMainSync {
                act.libraryViewModel.open("playlists")
                act.page = "library"
            }
            delay(400)
            val card = label("布局审查歌单")
            assertTrue(
                generateSequence(card) { it.parent }
                    .first { it.isLongClickable }
                    .performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK),
            )
            label("重命名歌单", focused = true)
            delay(250)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            await("rename field focused") {
                nodes().firstOrNull { it.className == "android.widget.EditText" && it.isFocused }
            }
            delay(250)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            instrumentation.uiAutomation.serviceInfo?.let { info ->
                info.flags = info.flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                instrumentation.uiAutomation.serviceInfo = info
            }
            await("rename keyboard visible") {
                instrumentation.uiAutomation.windows.firstOrNull {
                    it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD
                }
            }
            delay(700)
            val currentIme = instrumentation.uiAutomation.windows.first {
                it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD
            }
            val keyboard = Rect().also { currentIme.getBoundsInScreen(it) }
            val saveNode = label("保存")
            val saveButton = generateSequence(saveNode) { it.parent }.first { it.isClickable }
            val saveBounds = Rect().also { saveButton.getBoundsInScreen(it) }
            assertTrue(
                "Save action must remain above IME: save=$saveBounds keyboard=$keyboard visible=${saveButton.isVisibleToUser}",
                saveButton.isVisibleToUser && !saveBounds.isEmpty && saveBounds.bottom <= keyboard.top,
            )
            val cancelNode = label("取消")
            val cancelButton = generateSequence(cancelNode) { it.parent }.first { it.isClickable }
            val cancelBounds = Rect().also { cancelButton.getBoundsInScreen(it) }
            assertTrue(
                "Cancel action must remain above IME: cancel=$cancelBounds keyboard=$keyboard visible=${cancelButton.isVisibleToUser}",
                cancelButton.isVisibleToUser && !cancelBounds.isEmpty && cancelBounds.bottom <= keyboard.top,
            )
        } finally {
            host?.close()
            execShell("wm size reset")
            execShell("wm density reset")
            val deadline = android.os.SystemClock.uptimeMillis() + 2_000L
            while (android.os.SystemClock.uptimeMillis() < deadline &&
                targetContext.resources.displayMetrics.widthPixels < 1920
            ) {
                delay(50)
            }
            if (originalFlags != null) {
                runCatching {
                    instrumentation.uiAutomation.serviceInfo?.let { info ->
                        info.flags = originalFlags
                        instrumentation.uiAutomation.serviceInfo = info
                    }
                }
            }
        }
    }

    @Test
    fun tvDialogsAreCenteredAndSubscriptionRemovalFocusesRemainingRow() = runBlocking<Unit> {
        val host = launchIsolated { plugins, _, _ ->
            plugins.importSource("module.exports = { platform: 'SubHostA', version: '1.0.0' };")
            @Suppress("UNCHECKED_CAST")
            val stateFlow = plugins.state as kotlinx.coroutines.flow.MutableStateFlow<tv.prism.sources.PluginsState>
            stateFlow.value = stateFlow.value.copy(
                subscriptions = listOf("https://sub1.example/feed.json", "https://sub2.example/feed.json"),
            )
        }
        try {
            val act = host.activity
            val screenW = act.window.decorView.width
            val screenH = act.window.decorView.height
            instrumentation.runOnMainSync {
                act.page = "plugins"
            }
            label("外观", focused = true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            label("音源", focused = true)
            focusLabel("订阅源管理")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            val titleNode = await("subscriptions dialog title") {
                nodes().firstOrNull { it.text?.toString() == "订阅源管理" && !it.isFocusable }
            }
            val closeNode = label("关闭")
            val titleBounds = Rect().also { titleNode.getBoundsInScreen(it) }
            val closeBounds = Rect().also { closeNode.getBoundsInScreen(it) }
            val cardMidX = (titleBounds.left + closeBounds.right) / 2
            assertTrue(
                "TV PrismContentDialog must be centered horizontally: title=$titleBounds close=$closeBounds screenW=$screenW",
                titleBounds.left > screenW / 6 && abs(cardMidX - screenW / 2) < screenW / 10,
            )
            assertTrue(
                "TV PrismContentDialog must not stick to top edge: title=$titleBounds screenH=$screenH",
                titleBounds.top > screenH / 6,
            )

            // Focus starts on first subscription's "同步"; press Right to "移除", press OK to open confirm dialog.
            label("同步", focused = true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
            label("移除", focused = true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            val confirmTitle = label("移除订阅？")
            val confirmBounds = Rect().also { confirmTitle.getBoundsInScreen(it) }
            assertTrue(
                "TV PrismConfirmDialog title must not sit near top-left corner: $confirmBounds",
                confirmBounds.left > screenW / 5 && confirmBounds.top > screenH / 5,
            )
            label("取消", focused = true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
            label("移除订阅", focused = true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)

            await("first subscription removed") {
                (host.plugins.state.value.subscriptions == listOf("https://sub2.example/feed.json")).takeIf { it }
            }
            // Focus must land cleanly on the remaining subscription's "移除" button (never lost!).
            label("移除", focused = true)
            label("https://sub2.example/feed.json")

            // Tapping blank space inside the card must NOT dismiss PrismContentDialog, while tapping outer scrim MUST dismiss it.
            execShell("input tap ${screenW / 2} ${titleBounds.centerY()}")
            delay(250)
            label("https://sub2.example/feed.json")
            execShell("input tap 40 ${screenH / 2}")
            await("subscriptions dialog dismissed by outer scrim tap") {
                true.takeIf { findLabelNode("https://sub2.example/feed.json", focused = false) == null }
            }
        } finally {
            host.close()
        }
    }

    @Test
    fun searchBusyDoesNotLockTaskBusyAndRepeatedStatusNoticeReTriggers() = runBlocking<Unit> {
        val host = launchIsolated { plugins, _, _ ->
            plugins.importSource(
                """
                module.exports = {
                    platform: 'SlowSearch',
                    search() {
                        return new Promise(resolve => setTimeout(() => resolve({ isEnd: true, data: [] }), 1200));
                    }
                };
                """.trimIndent(),
            )
        }
        try {
            val act = host.activity
            instrumentation.runOnMainSync {
                act.page = "search"
                act.search("极光测试", navigating = true)
            }
            await("searchBusy becomes true while task busy stays false") {
                (act.searchBusy && !act.busy).takeIf { it }
            }
            var snapshotWhileSearching = ""
            instrumentation.runOnMainSync {
                snapshotWhileSearching = act.phoneSnapshotImpl("", 0, "test-client")
            }
            assertFalse(
                "Remote snapshot importBusy must remain false during TV search",
                JSONObject(snapshotWhileSearching).optBoolean("importBusy", true),
            )
            await("search finishes cleanly") { (!act.searchBusy).takeIf { it } }

            // Verify repeated identical status notice increments statusToken so double-back prompt never vanishes.
            val tokenBefore = act.statusToken
            instrumentation.runOnMainSync {
                act.page = "home"
                act.status = "再按一次返回键退出"
            }
            val tokenFirst = act.statusToken
            assertTrue("First status write increments token", tokenFirst > tokenBefore)
            label("再按一次返回键退出")
            instrumentation.runOnMainSync {
                act.status = "再按一次返回键退出"
            }
            assertTrue("Second identical status write must increment token again", act.statusToken > tokenFirst)
        } finally {
            host.close()
        }
    }

    @Test
    fun playlistPickerBackReturnsToListAndLibraryManageLocksOtherCategoryTabs() = runBlocking<Unit> {
        val host = launchIsolated { plugins, library, _ ->
            val p = plugins.importSource("module.exports = { platform: 'PickerAudit', search() { return { isEnd: true, data: [] }; } };")
                .let { plugins.state.value.plugins.single() }
            val s1 = Song(p.id, JSONObject().put("id", "s1").put("title", "曲目一").put("artist", "歌手一"))
            val s2 = Song(p.id, JSONObject().put("id", "s2").put("title", "曲目二").put("artist", "歌手二"))
            library.toggleFavorite(s1)
            library.toggleFavorite(s2)
            library.create("已有歌单", listOf(s1))
        }
        try {
            val act = host.activity
            val song = host.library.state.value.favorites.first()
            // 1. Open PlaylistPickerPanel via TrackMenuTarget -> "添加到歌单" when playlists exist.
            instrumentation.runOnMainSync {
                act.queue = listOf(song)
                act.queueIndex = 0
                act.durationMs = 120_000L
                act.playerOpen = true
            }
            delay(400)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_MENU)
            label("关闭播放列表")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_MENU)
            label("关闭菜单")
            focusLabel("添加到歌单")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            label("已有歌单", focused = true)
            focusLabel("新建歌单")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            label("创建并添加", focused = true)
            // Pressing Back in "新建歌单" must return single-level to the playlist list and focus "新建歌单", NOT close the picker!
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            label("已有歌单")
            label("新建歌单", focused = true)
            // Next two Back presses return from picker -> track menu -> dismiss menu.
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            label("添加到歌单", focused = true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            delay(200)

            // Switch to Library batch manage mode and verify other category tabs are locked.
            instrumentation.runOnMainSync {
                act.queueOpen = false
                act.playerOpen = false
                act.libraryViewModel.open("favorites")
                act.page = "library"
                act.libraryViewModel.manage(true)
            }
            delay(350)
            val favTab = label("歌曲")
            assertTrue(
                generateSequence(favTab) { it.parent }.first { it.isFocusable }
                    .performAction(AccessibilityNodeInfo.ACTION_FOCUS),
            )
            delay(150)
            // Pressing Right from "歌曲" while managing must jump directly to "全选" instead of moving onto "专辑".
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
            label("全选", focused = true)
            assertTrue("Library must remain in managing mode on favorites", act.libraryViewModel.state.value.managing && act.libraryViewModel.state.value.list == "favorites")
        } finally {
            host.close()
        }
    }

    @Test
    fun sourcesBatchManageAndMenuKeyWorkOnTv() = runBlocking<Unit> {
        val capture = InstrumentationRegistry.getArguments().getString("captureScreenshots") == "true"
        val captureDir = targetContext.getExternalFilesDir("audit-shots")?.apply { mkdirs() }
        fun snap(name: String) {
            if (!capture || captureDir == null) return
            val bmp = instrumentation.uiAutomation.takeScreenshot() ?: return
            File(captureDir, name).outputStream().use { out ->
                bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
            }
            bmp.recycle()
        }
        val names = listOf(
            "网易云音乐" to true,
            "QQ音乐" to true,
            "酷狗音乐" to true,
            "旧版音源 A" to false,
            "失效备用源 B" to false,
            "测试音源 C" to false,
        )
        val host = launchIsolated { plugins, _, _ ->
            names.forEachIndexed { idx, (name, enabled) ->
                val src = "module.exports = { platform: '$name', version: '1.${idx}.0', author: 'PrismTest', search() { return { isEnd: true, data: [] }; } };"
                val res = plugins.importSource(src, url = "https://example.test/batch-$idx.js", origin = "https://example.test/batch-$idx.js")
                assertFalse(res.failed)
                if (!enabled) {
                    val id = plugins.state.value.plugins.last().id
                    plugins.setEnabled(id, false)
                }
            }
        }
        try {
            val act = host.activity
            instrumentation.runOnMainSync {
                act.settingsViewModel.open("音源")
                act.page = "plugins"
            }
            delay(500)
            label("批量管理")
            // Scroll down slightly so the "已安装" card and sources list are clearly framed for screenshot.
            focusLabel("网易云音乐")
            delay(300)
            snap("tv_sources_normal.png")

            // 1. Pressing remote MENU key on a source row must open the action menu (NOT start reorder).
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_MENU)
            label("关闭菜单")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            delay(300)

            // 2. Enter Batch Manage mode and select all disabled sources in one click.
            focusLabel("批量管理")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            label("选已停用 (3)")
            delay(250)
            focusLabel("选已停用 (3)")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            label("已选 3 / 6")
            label("移除 (3)")
            // Navigate down with D-pad into the source rows so both the toolbar and checked checkboxes are visible.
            repeat(4) {
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
                delay(160)
            }
            label("旧版音源 A")
            delay(250)
            snap("tv_sources_batch_selected.png")
            // Navigate back up to the toolbar to trigger removal confirmation.
            repeat(4) {
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
                delay(140)
            }

            // 3. Open batch removal confirmation dialog (focus defaults to 取消).
            focusLabel("移除 (3)")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            label("移除已选的 3 个音源？")
            label("取消", focused = true)
            delay(250)
            snap("tv_sources_batch_confirm.png")

            // 4. Confirm removal -> 3 disabled plugins removed, 3 enabled remain, still in Sources.
            focusLabel("确认移除")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            await("3 disabled plugins removed") {
                true.takeIf { host.plugins.state.value.plugins.size == 3 }
            }
            delay(300)
            assertEquals("音源", act.settingsViewModel.state.value.section)
            assertTrue(host.plugins.state.value.plugins.all { it.enabled })

            // 5. Back exits batch manage mode cleanly and stays on Sources section.
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            label("批量管理")
            assertEquals("音源", act.settingsViewModel.state.value.section)
        } finally {
            host.close()
        }
    }
}
