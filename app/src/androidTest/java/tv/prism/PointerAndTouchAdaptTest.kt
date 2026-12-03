package tv.prism

import android.content.Context
import android.content.Context.MODE_PRIVATE
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.io.File
import java.util.Collections
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tv.prism.library.LibraryBackup
import tv.prism.library.MusicLibrary
import tv.prism.library.SavedSubject
import tv.prism.library.Song
import tv.prism.playback.PlaybackPhase
import tv.prism.remote.PhoneRemoteSnapshot
import tv.prism.sources.Plugin
import tv.prism.sources.PluginClient
import tv.prism.sources.Plugins
import tv.prism.sources.cachedAccountInfo
import tv.prism.ui.DeviceProfile
import tv.prism.ui.adaptiveSheetGridColumns
import tv.prism.ui.describeDetectedDevice
import tv.prism.ui.resolveDeviceProfile
import tv.prism.ui.resolveUiScale

/**
 * Isolated regression and adaptation suite for Issue #10 (UI scaling, edge padding, touch mode,
 * car/wide-screen adaptation) and Issue #11 (pointer hover vs D-pad preview isolation & pointer click),
 * plus strict 0-node / 0-regression Android TV default verification.
 *
 * Every test injects a temporary [ContextWrapper] via [Stage.PRE_ON_CREATE] AND snapshots/restores
 * all backed SharedPreferences files (including `"appearance"`: `ui_scale`, `edge_padding`,
 * `control_mode`) in `finally` so real device user data and preferences are never polluted.
 */
@RunWith(AndroidJUnit4::class)
class PointerAndTouchAdaptTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val targetContext get() = instrumentation.targetContext

    private companion object {
        val BACKED_PREF_FILES = listOf(
            "appearance",
            "playback",
            "search",
            "home",
            "source_platforms",
            "lyric_calibration",
            "lyrics",
            "pinned_sources",
        )
    }

    private fun snapshotPreferences(names: List<String>): Map<String, Map<String, Any?>> =
        names.associateWith { name ->
            val raw = targetContext.getSharedPreferences(name, MODE_PRIVATE).all
            raw.mapValues { (_, v) ->
                if (v is Set<*>) v.filterIsInstance<String>().toHashSet() else v
            }
        }

    private fun restorePreferencesSnapshot(saved: Map<String, Map<String, Any?>>) {
        saved.forEach { (name, entries) ->
            val prefs: SharedPreferences = targetContext.getSharedPreferences(name, MODE_PRIVATE)
            val edit = prefs.edit().clear()
            entries.forEach { (key, value) ->
                when (value) {
                    is Boolean -> edit.putBoolean(key, value)
                    is Int -> edit.putInt(key, value)
                    is Long -> edit.putLong(key, value)
                    is Float -> edit.putFloat(key, value)
                    is String -> edit.putString(key, value)
                    is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toHashSet())
                }
            }
            edit.commit()
        }
    }

    private inner class IsolatedHost(
        val id: String,
        val rootDir: File,
        val storage: Context,
        val library: MusicLibrary,
        val plugins: Plugins,
        val activity: MainActivity,
        private val touchedPrefs: MutableSet<String>,
        private val savedDevicePrefs: Map<String, Map<String, Any?>>,
    ) {
        fun close() {
            runCatching {
                instrumentation.runOnMainSync {
                    activity.exitingAfterResumeSave = true
                    activity.finish()
                }
                instrumentation.waitForIdleSync()
            }
            runCatching { restorePreferencesSnapshot(savedDevicePrefs) }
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
        val savedDevicePrefs = snapshotPreferences(BACKED_PREF_FILES)
        targetContext.getSharedPreferences("appearance", MODE_PRIVATE).edit()
            .remove("ui_scale")
            .remove("edge_padding")
            .remove("control_mode")
            .commit()

        instrumentation.setInTouchMode(false)
        val id = "ptr-touch-${UUID.randomUUID()}"
        val rootDir = File(targetContext.cacheDir, id).apply { mkdirs() }
        val filesDir = File(rootDir, "files").apply { mkdirs() }
        val cacheDir = File(rootDir, "cache").apply { mkdirs() }
        val touchedPrefs = Collections.synchronizedSet(mutableSetOf<String>())
        val storage = object : ContextWrapper(targetContext) {
            override fun getFilesDir(): File = filesDir
            override fun getCacheDir(): File = cacheDir
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                targetContext.getSharedPreferences("$id-$name".also(touchedPrefs::add), mode)
        }
        val library = MusicLibrary(storage)
        val plugins = Plugins(storage, PluginClient(targetContext))
        plugins.cachedAccountInfo("__isolate__", storage)
        try {
            setup(plugins, library, storage)
        } catch (e: Throwable) {
            restorePreferencesSnapshot(savedDevicePrefs)
            rootDir.deleteRecursively()
            throw e
        }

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
        } catch (e: Throwable) {
            restorePreferencesSnapshot(savedDevicePrefs)
            rootDir.deleteRecursively()
            throw e
        } finally {
            monitor.removeLifecycleCallback(injector)
        }
        val host = IsolatedHost(id, rootDir, storage, library, plugins, activity, touchedPrefs, savedDevicePrefs)
        try {
            await("player controller") { activity.controller }
            instrumentation.runOnMainSync {
                activity.reduceMotion = true
                activity.resumePending = -1
                activity.resolving?.cancel()
                activity.streamSwap?.cancel()
                activity.lyricJob?.cancel()
                activity.lyricToken++
                activity.resetStream(activity.controller)
                activity.queue = emptyList()
                activity.queueIndex = 0
                activity.playing = false
                activity.playerOpen = false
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

    private suspend fun focusLabel(name: String) {
        val node = label(name)
        val focusable = generateSequence(node) { it.parent }.firstOrNull { it.isFocusable || it.isClickable }
            ?: throw AssertionError("No focusable ancestor for $name; visible ${describeVisible()}")
        assertTrue("ACTION_FOCUS failed for $name", focusable.performAction(AccessibilityNodeInfo.ACTION_FOCUS))
        label(name, focused = true)
    }

    private suspend fun installPlugin(
        plugins: Plugins,
        platform: String,
        urlSlug: String,
        source: String,
    ): Plugin {
        val imported = plugins.importSource(source, "https://example.invalid/$urlSlug.js")
        assertFalse("Plugin import failed for $platform: ${imported.message}", imported.failed)
        return plugins.state.value.plugins.first { it.name == platform }
    }

    private fun injectMouseEvent(
        downTime: Long,
        eventTime: Long,
        action: Int,
        x: Float,
        y: Float,
        buttonState: Int = 0,
    ) {
        val props = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_MOUSE
            },
        )
        val coords = arrayOf(
            MotionEvent.PointerCoords().apply {
                this.x = x
                this.y = y
                pressure = if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) 1f else 0f
                size = 1f
            },
        )
        val event = MotionEvent.obtain(
            downTime,
            eventTime,
            action,
            1,
            props,
            coords,
            0,
            buttonState,
            1f,
            1f,
            0,
            0,
            InputDevice.SOURCE_MOUSE,
            0,
        )
        try {
            assertTrue("injectInputEvent failed for mouse action=$action", instrumentation.uiAutomation.injectInputEvent(event, true))
        } finally {
            event.recycle()
        }
    }

    private fun injectMouseHover(x: Float, y: Float, enter: Boolean = false, exit: Boolean = false) {
        val now = SystemClock.uptimeMillis()
        if (enter) injectMouseEvent(now, now, MotionEvent.ACTION_HOVER_ENTER, x, y)
        if (!exit) injectMouseEvent(now, now, MotionEvent.ACTION_HOVER_MOVE, x, y)
        if (exit) injectMouseEvent(now, now, MotionEvent.ACTION_HOVER_EXIT, x, y)
    }

    private fun injectMouseClick(x: Float, y: Float) {
        val downAt = SystemClock.uptimeMillis()
        injectMouseEvent(downAt, downAt, MotionEvent.ACTION_HOVER_MOVE, x, y)
        injectMouseEvent(downAt, downAt, MotionEvent.ACTION_DOWN, x, y, MotionEvent.BUTTON_PRIMARY)
        val upAt = SystemClock.uptimeMillis()
        injectMouseEvent(downAt, upAt, MotionEvent.ACTION_UP, x, y, 0)
    }

    private fun injectTouchTap(x: Float, y: Float) {
        val props = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
            },
        )
        val downAt = SystemClock.uptimeMillis()
        val downCoords = arrayOf(
            MotionEvent.PointerCoords().apply {
                this.x = x
                this.y = y
                pressure = 1f
                size = 1f
            },
        )
        val down = MotionEvent.obtain(
            downAt,
            downAt,
            MotionEvent.ACTION_DOWN,
            1,
            props,
            downCoords,
            0,
            0,
            1f,
            1f,
            0,
            0,
            InputDevice.SOURCE_TOUCHSCREEN,
            0,
        )
        try {
            assertTrue("injectInputEvent failed for touch DOWN", instrumentation.uiAutomation.injectInputEvent(down, true))
        } finally {
            down.recycle()
        }
        val upAt = SystemClock.uptimeMillis()
        val upCoords = arrayOf(
            MotionEvent.PointerCoords().apply {
                this.x = x
                this.y = y
                pressure = 0f
                size = 1f
            },
        )
        val up = MotionEvent.obtain(
            downAt,
            upAt,
            MotionEvent.ACTION_UP,
            1,
            props,
            upCoords,
            0,
            0,
            1f,
            1f,
            0,
            0,
            InputDevice.SOURCE_TOUCHSCREEN,
            0,
        )
        try {
            assertTrue("injectInputEvent failed for touch UP", instrumentation.uiAutomation.injectInputEvent(up, true))
        } finally {
            up.recycle()
        }
    }

    private fun sendKey(keyCode: Int) {
        instrumentation.sendKeyDownUpSync(keyCode)
    }

    @Test
    fun deviceProfileAutoDetectionProtectsTvAndHdmiBoxesAndScalesWideTouch() {
        val tvConfig = Configuration(targetContext.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_TYPE_MASK.inv()) or Configuration.UI_MODE_TYPE_TELEVISION
            touchscreen = Configuration.TOUCHSCREEN_NOTOUCH
            screenWidthDp = 960
            screenHeightDp = 540
        }
        val tvProfile = resolveDeviceProfile(targetContext, "auto", tvConfig)
        assertTrue(tvProfile.isTv)
        assertFalse(tvProfile.touchFirst)
        assertEquals(1.0f, resolveUiScale("auto", targetContext, tvConfig), 0.001f)
        assertEquals(
            "当前生效：100% · 自动识别：电视/大屏",
            describeDetectedDevice(tvProfile, resolveUiScale("auto", targetContext, tvConfig)),
        )
        assertEquals(
            "当前生效：150% · 自动识别：触控设备",
            describeDetectedDevice(DeviceProfile(isTv = false, touchFirst = true), 1.5f),
        )
        assertEquals(
            "当前生效：125% · 自动识别：指针/键鼠",
            describeDetectedDevice(DeviceProfile(isTv = false, touchFirst = false), 1.25f),
        )
        // Standard 1080p TV inner content width (960dp - 64dp = 896dp, AccountFeedPage = 884dp) MUST stay 6 columns,
        // while edgePadding = 48 (960dp - 160dp = 800dp) adapts cleanly to 5 columns.
        assertEquals(6, adaptiveSheetGridColumns(896.dp))
        assertEquals(6, adaptiveSheetGridColumns(884.dp))
        assertEquals(5, adaptiveSheetGridColumns(800.dp))

        // White-label HDMI Android TV boxes reporting UI_MODE_TYPE_NORMAL without physical touch must stay TV 1.0x.
        val hdmiBoxConfig = Configuration(targetContext.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_TYPE_MASK.inv()) or Configuration.UI_MODE_TYPE_NORMAL
            touchscreen = Configuration.TOUCHSCREEN_NOTOUCH
            screenWidthDp = 1920
            screenHeightDp = 1080
        }
        val hdmiBoxProfile = resolveDeviceProfile(targetContext, "auto", hdmiBoxConfig)
        assertTrue(hdmiBoxProfile.isTv)
        assertFalse(hdmiBoxProfile.touchFirst)
        assertEquals(1.0f, resolveUiScale("auto", targetContext, hdmiBoxConfig), 0.001f)

        // Explicit controlMode & uiScale overrides + scaled grid column adaptation.
        val touchOverride = resolveDeviceProfile(targetContext, "touch", tvConfig)
        assertTrue(touchOverride.touchFirst)

        val remoteOverride = resolveDeviceProfile(targetContext, "remote", tvConfig)
        assertFalse(remoteOverride.touchFirst)

        assertEquals(1.0f, resolveUiScale("100", targetContext, tvConfig), 0.001f)
        assertEquals(1.25f, resolveUiScale("125", targetContext, tvConfig), 0.001f)
        assertEquals(1.5f, resolveUiScale("150", targetContext, tvConfig), 0.001f)
        assertEquals(1.75f, resolveUiScale("175", targetContext, tvConfig), 0.001f)
        assertEquals(2.0f, resolveUiScale("200", targetContext, tvConfig), 0.001f)

        assertTrue("Expected 3 or 4 columns at 576dp", adaptiveSheetGridColumns(576.dp) in 3..4)
        assertEquals(2, adaptiveSheetGridColumns(416.dp))
        assertEquals(2, adaptiveSheetGridColumns(240.dp))
        assertEquals(6, adaptiveSheetGridColumns(1600.dp))
    }

    @Test
    fun preferencesPersistBackupRestoreAndSyncWithPhoneRemote() = runBlocking<Unit> {
        val host = launchIsolated()
        try {
            var defaultSnap = JSONObject()
            instrumentation.runOnMainSync {
                assertEquals("auto", host.activity.uiScale)
                assertEquals(0, host.activity.edgePadding)
                assertEquals("auto", host.activity.controlMode)
                defaultSnap = JSONObject(host.activity.phoneSnapshot("", 0))
            }
            assertEquals("auto", defaultSnap.getString("uiScale"))
            assertEquals(0, defaultSnap.getInt("edgePadding"))
            assertEquals("auto", defaultSnap.getString("controlMode"))

            // Dual-client H5 asset parity check: choice buttons present, zero <select data-preference>.
            val remoteHtml = targetContext.assets.open("phone_remote.html").bufferedReader().use { it.readText() }
            assertTrue(remoteHtml.contains("data-preference=\"uiScale\""))
            assertTrue(remoteHtml.contains("data-preference=\"edgePadding\""))
            assertTrue(remoteHtml.contains("data-preference=\"controlMode\""))
            assertFalse(remoteHtml.contains("<select data-preference="))

            var updatedSnap = JSONObject()
            instrumentation.runOnMainSync {
                host.activity.updatePreference("uiScale", "150")
                host.activity.updatePreference("edgePadding", "32")
                host.activity.updatePreference("controlMode", "touch")
                assertTrue(runCatching { host.activity.updatePreference("uiScale", "999") }.isFailure)
                assertTrue(runCatching { host.activity.updatePreference("edgePadding", "15") }.isFailure)
                assertTrue(runCatching { host.activity.updatePreference("controlMode", "gamepad") }.isFailure)
                updatedSnap = JSONObject(host.activity.phoneSnapshot("", 0))
            }
            assertEquals("150", host.activity.uiScale)
            assertEquals(32, host.activity.edgePadding)
            assertEquals("touch", host.activity.controlMode)
            assertEquals("150", updatedSnap.getString("uiScale"))
            assertEquals(32, updatedSnap.getInt("edgePadding"))
            assertEquals("touch", updatedSnap.getString("controlMode"))

            // Direct PhoneRemoteSnapshot contract check (explicit + default params).
            val directSnapshot = JSONObject(
                PhoneRemoteSnapshot().apply {
                    preferences(
                        miniLyrics = false,
                        theme = "gold",
                        reduceMotion = false,
                        autoSourceFallback = false,
                        preferredQuality = "standard",
                        hideHeading = true,
                        lyricLrclib = false,
                        lyricKugou = false,
                        lyricNetease = false,
                        lyricFontLevel = "标准",
                        subLyrics = true,
                        pluginWorkerLimit = 0,
                        automaticWorkers = 2,
                        recommendationSource = "",
                        chartSource = "",
                        shelves = emptyList(),
                        hiddenShelves = emptySet(),
                        uiScale = "200",
                        edgePadding = 48,
                        controlMode = "remote",
                    )
                }.encode(),
            )
            assertEquals("200", directSnapshot.getString("uiScale"))
            assertEquals(48, directSnapshot.getInt("edgePadding"))
            assertEquals("remote", directSnapshot.getString("controlMode"))

            // Backup build (format == 1) captures all 3 appearance keys.
            val backup = LibraryBackup.build(host.activity, host.library, host.plugins)
            assertEquals(1, backup.getInt("format"))
            val appearanceJson = backup.getJSONObject("preferences").getJSONObject("appearance")
            assertEquals("150", appearanceJson.getString("ui_scale"))
            assertEquals(32, appearanceJson.getInt("edge_padding"))
            assertEquals("touch", appearanceJson.getString("control_mode"))

            // Restoring an older format == 1 backup without display keys resets to auto / 0 / auto.
            val legacyBackup = JSONObject(backup.toString()).apply {
                getJSONObject("preferences").put("appearance", JSONObject().put("theme", "mono"))
            }
            LibraryBackup.apply(host.activity, host.library, host.plugins, legacyBackup)
            instrumentation.runOnMainSync {
                host.activity.reloadBackedState()
            }
            assertEquals("mono", host.activity.theme)
            assertEquals("auto", host.activity.uiScale)
            assertEquals(0, host.activity.edgePadding)
            assertEquals("auto", host.activity.controlMode)

            // Restoring the full format == 1 backup round-trips 150 / 32 / touch cleanly.
            LibraryBackup.apply(host.activity, host.library, host.plugins, backup)
            var restoredSnap = JSONObject()
            instrumentation.runOnMainSync {
                host.activity.reloadBackedState()
                restoredSnap = JSONObject(host.activity.phoneSnapshot("", 0))
            }
            assertEquals("150", host.activity.uiScale)
            assertEquals(32, host.activity.edgePadding)
            assertEquals("touch", host.activity.controlMode)
            assertEquals("150", restoredSnap.getString("uiScale"))
            assertEquals(32, restoredSnap.getInt("edgePadding"))
            assertEquals("touch", restoredSnap.getString("controlMode"))
        } finally {
            host.close()
        }
    }

    @Test
    fun pointerHoverDoesNotPreviewTopNavAndClickCommitsPage() = runBlocking<Unit> {
        val host = launchIsolated()
        try {
            label("首页")
            label("搜索")
            label("我的")
            label("发现")
            label("添加音源")
            focusLabel("添加音源")
            assertEquals("home", host.activity.page)

            instrumentation.waitForIdleSync()
            val searchBounds = Rect().also { label("搜索").getBoundsInScreen(it) }
            val libraryBounds = Rect().also { label("我的").getBoundsInScreen(it) }
            val discoverBounds = Rect().also { label("发现").getBoundsInScreen(it) }

            // 1) Sweep mouse hover across 搜索 -> 我的 -> 发现 while focus rests in Home body; wait > 250ms.
            injectMouseHover(searchBounds.exactCenterX(), searchBounds.exactCenterY(), enter = true)
            delay(60)
            injectMouseHover(libraryBounds.exactCenterX(), libraryBounds.exactCenterY())
            delay(60)
            injectMouseHover(discoverBounds.exactCenterX(), discoverBounds.exactCenterY())
            delay(300)

            assertEquals("Hover must never preview/switch pages", "home", host.activity.page)
            label("添加音源", focused = true)
            assertTrue("Hover must not steal D-pad focus onto 发现", findLabelNode("发现", focused = true) == null)

            // 2) Even when TopNavigation holds D-pad focus on 首页, pointer hover on other tabs never previews.
            focusLabel("首页")
            injectMouseHover(searchBounds.exactCenterX(), searchBounds.exactCenterY())
            delay(60)
            injectMouseHover(discoverBounds.exactCenterX(), discoverBounds.exactCenterY())
            delay(300)
            assertEquals("Hover while nav focused must never preview pages", "home", host.activity.page)
            label("首页", focused = true)

            // 3) Real mouse click (ACTION_DOWN + ACTION_UP, SOURCE_MOUSE) on 我的 commits page = "library".
            instrumentation.waitForIdleSync()
            val freshLibraryBounds = Rect().also { label("我的").getBoundsInScreen(it) }
            injectMouseClick(freshLibraryBounds.exactCenterX(), freshLibraryBounds.exactCenterY())
            await("mouse click commits library page") {
                true.takeIf { host.activity.page == "library" }
            }
            injectMouseHover(freshLibraryBounds.exactCenterX(), freshLibraryBounds.exactCenterY(), exit = true)
        } finally {
            host.close()
        }
    }

    @Test
    fun touchModeExposesCardMoreButtonPlayerBackAndScalesDialogsWithoutBreakingTvDefault() = runBlocking<Unit> {
        lateinit var favSong: Song
        val host = launchIsolated { plugins, library, _ ->
            val plugin = installPlugin(
                plugins,
                platform = "触控测试音源",
                urlSlug = "touch-adapt-src",
                source = """
                    module.exports = {
                      platform: '触控测试音源',
                      version: '1.0.0',
                      search() { return { isEnd: true, data: [] }; }
                    };
                """.trimIndent(),
            )
            favSong = Song(
                plugin.id,
                JSONObject().put("id", "t-song-1").put("title", "触控测试曲").put("artist", "测试歌手"),
                plugin.displayName,
            )
            library.toggleFavorite(favSong)
            library.create("触控测试歌单", listOf(favSong))
        }
        try {
            // Part A: Default TV mode (controlMode = "auto", uiScale = "auto") has 0 touch-only nodes.
            instrumentation.runOnMainSync {
                host.activity.libraryViewModel.open("playlists")
                host.activity.page = "library"
            }
            label("触控测试歌单")
            instrumentation.waitForIdleSync()
            val tvLibraryNodes = nodes()
            assertEquals(
                "TV mode must mount 0 CardTouchMoreButton nodes",
                0,
                tvLibraryNodes.count {
                    val desc = it.contentDescription?.toString()
                    desc == "更多操作" || desc == "更多" || it.text?.toString() == "⋯"
                },
            )

            // Default TV PrismPlayer: railFocus ("播放进度") focused, 0 "返回" icon nodes.
            instrumentation.runOnMainSync {
                host.activity.queue = listOf(favSong)
                host.activity.queueIndex = 0
                host.activity.positionMs = 0L
                host.activity.durationMs = 60_000L
                host.activity.playbackPhase = PlaybackPhase.Ready
                host.activity.playing = false
                host.activity.playerOpen = true
            }
            label("播放进度", focused = true)
            val tvPlayerNodes = nodes()
            assertEquals(
                "TV player must mount 0 touch Back buttons",
                0,
                tvPlayerNodes.count { it.contentDescription?.toString() == "返回" },
            )
            assertEquals(
                "TV player must mount 0 CardTouchMoreButton nodes",
                0,
                tvPlayerNodes.count { it.contentDescription?.toString() == "更多操作" },
            )

            instrumentation.runOnMainSync {
                host.activity.playerOpen = false
                host.activity.queue = emptyList()
                host.activity.queueIndex = 0
            }
            await("TV player closed") {
                true.takeIf { findLabelNode("播放进度", focused = false) == null }
            }

            // Part B: Verify L4 (CardTouchMoreButton >= 48dp at 100% scale), then uiScale = "150".
            val metrics = targetContext.resources.displayMetrics
            val min48Px = (48f * metrics.density).roundToInt() - 1
            instrumentation.setInTouchMode(true)
            instrumentation.runOnMainSync {
                host.activity.findViewById<android.view.View>(android.R.id.content)?.clearFocus()
                host.activity.updatePreference("controlMode", "touch")
                host.activity.updatePreference("uiScale", "100")
                host.activity.libraryViewModel.open("playlists")
                host.activity.page = "library"
            }
            label("更多操作")
            instrumentation.waitForIdleSync()
            val more1xBounds = Rect().also { label("更多操作").getBoundsInScreen(it) }
            assertTrue(
                "CardTouchMoreButton must be >= 48dp at 1.0x scale (actual=${more1xBounds.width()}x${more1xBounds.height()}px, min=${min48Px}px)",
                more1xBounds.width() >= min48Px && more1xBounds.height() >= min48Px,
            )

            instrumentation.runOnMainSync {
                host.activity.findViewById<android.view.View>(android.R.id.content)?.clearFocus()
                host.activity.updatePreference("uiScale", "150")
                host.activity.libraryViewModel.open("playlists")
                host.activity.page = "library"
            }
            label("查找歌单")
            var scrollAttempt = 0
            while (scrollAttempt++ < 3 && findLabelNode("更多操作", focused = false) == null) {
                nodes()
                    .filter {
                        it.isScrollable &&
                            it.className?.toString() != "android.widget.HorizontalScrollView" &&
                            it.actionList.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
                    }
                    .forEach { it.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) }
                instrumentation.waitForIdleSync()
                delay(80)
            }
            label("更多操作")
            instrumentation.waitForIdleSync()
            val moreBounds = Rect().also { label("更多操作").getBoundsInScreen(it) }
            assertTrue(
                "CardTouchMoreButton must stay >= 48dp at 1.5x scale (actual=${moreBounds.width()}x${moreBounds.height()}px)",
                moreBounds.width() >= min48Px && moreBounds.height() >= min48Px,
            )
            injectTouchTap(moreBounds.exactCenterX(), moreBounds.exactCenterY())

            // Tapping ⋯ opens PrismActionMenu (scaled via PrismDialog without clipping) and NEVER plays/opens card!
            label("触控测试歌单")
            val playAllNode = label("播放全部")
            val closeMenuNode = label("关闭菜单")
            assertEquals("playlists", host.activity.libraryViewModel.state.value.list)
            assertTrue("Tapping card ⋯ must not start playback", !host.activity.playing && host.activity.queue.isEmpty())

            val playAllBounds = Rect().also { playAllNode.getBoundsInScreen(it) }
            val closeBounds = Rect().also { closeMenuNode.getBoundsInScreen(it) }
            assertTrue(
                "PrismDialog must propagate 150% LocalPrismDensity (close disc 38dp * 1.5, actual=${closeBounds.width()}px, density=${metrics.density})",
                closeBounds.width() >= (38f * metrics.density * 1.35f).toInt(),
            )
            assertTrue(
                "Scaled PrismActionMenu must fit inside screen width: playAll=$playAllBounds close=$closeBounds width=${metrics.widthPixels}",
                playAllBounds.left >= 0 && closeBounds.right <= metrics.widthPixels,
            )
            assertTrue(
                "Scaled PrismActionMenu must fit inside screen height: playAll=$playAllBounds close=$closeBounds height=${metrics.heightPixels}",
                closeBounds.top >= 0 && playAllBounds.bottom <= metrics.heightPixels,
            )

            injectTouchTap(closeBounds.exactCenterX(), closeBounds.exactCenterY())
            await("PrismActionMenu dismissed via touch close") {
                true.takeIf { findLabelNode("关闭菜单", focused = false) == null }
            }

            // Open PrismPlayer in touch + 150% mode -> "返回" button is visible and tapping it closes player.
            instrumentation.runOnMainSync {
                host.activity.queue = listOf(favSong)
                host.activity.queueIndex = 0
                host.activity.positionMs = 0L
                host.activity.durationMs = 60_000L
                host.activity.playbackPhase = PlaybackPhase.Ready
                host.activity.playing = false
                host.activity.playerOpen = true
            }
            label("返回")
            instrumentation.waitForIdleSync()
            val backBounds = Rect().also { label("返回").getBoundsInScreen(it) }
            injectTouchTap(backBounds.exactCenterX(), backBounds.exactCenterY())
            await("touch Back closes PrismPlayer") {
                true.takeIf { !host.activity.playerOpen }
            }
            assertEquals("library", host.activity.page)
        } finally {
            host.close()
        }
    }

    @Test
    fun edgePaddingProtectsDialogsAndAdaptsFiveColumnGridsAndReturnFocus() = runBlocking<Unit> {
        lateinit var seedSong: Song
        val host = launchIsolated { plugins, library, _ ->
            val plugin = installPlugin(
                plugins,
                platform = "边缘适配音源",
                urlSlug = "edge-grid-src",
                source = """
                    module.exports = {
                      platform: '边缘适配音源',
                      version: '1.0.0',
                      search() { return { isEnd: true, data: [] }; },
                      getAlbumInfo(item) {
                        return {
                          isEnd: true,
                          musicList: [{ id: item.id + '-s1', title: item.title + '首曲', artist: '测试歌手' }]
                        };
                      }
                    };
                """.trimIndent(),
            )
            seedSong = Song(
                plugin.id,
                JSONObject().put("id", "edge-song-1").put("title", "边缘测试曲").put("artist", "测试歌手"),
                plugin.displayName,
            )
            // toggleSubject prepends; insert 8 downTo 1 so visibleSubjects order is 1..8.
            for (i in 8 downTo 1) {
                library.toggleSubject(
                    SavedSubject(
                        plugin.id,
                        "album",
                        JSONObject().put("id", "edge-album-$i").put("title", "测试专辑$i"),
                        plugin.displayName,
                    ),
                )
            }
            for (i in 1..8) {
                library.create("测试歌单$i", listOf(seedSong))
            }
        }
        try {
            val metrics = targetContext.resources.displayMetrics
            val edgePx = (48f * metrics.density).roundToInt()

            instrumentation.setInTouchMode(false)
            instrumentation.runOnMainSync {
                host.activity.updatePreference("edgePadding", "48")
                host.activity.updatePreference("uiScale", "100")
                host.activity.updatePreference("controlMode", "remote")
                host.activity.libraryViewModel.open("albums")
                host.activity.page = "library"
            }

            // 1) M1 + M6: Saved albums grid under edgePadding = 48 (5 columns: row 0 = #1..#5, row 1 = #6..#8).
            // Wait for LaunchedEffect(page, windowFocused) to land on the "专辑" tab first so it never races subsequent focus moves.
            label("专辑", focused = true)
            sendKey(KeyEvent.KEYCODE_DPAD_DOWN)
            label("测试专辑1", focused = true)
            sendKey(KeyEvent.KEYCODE_DPAD_RIGHT)
            label("测试专辑2", focused = true)

            // Col 1 in row 0 (#2) -> D-pad Down lands on Col 1 in row 1 (#7), proving 5-col layout + M6 subject:<key> alignment.
            sendKey(KeyEvent.KEYCODE_DPAD_DOWN)
            label("测试专辑7", focused = true)

            sendKey(KeyEvent.KEYCODE_DPAD_UP)
            label("测试专辑2", focused = true)

            // Move to item #6 (index 5 = row 1, col 0 under 5 cols; old 6-col math computed 5 / 6 == 0), open & close detail.
            sendKey(KeyEvent.KEYCODE_DPAD_LEFT)
            label("测试专辑1", focused = true)
            sendKey(KeyEvent.KEYCODE_DPAD_DOWN)
            label("测试专辑6", focused = true)

            sendKey(KeyEvent.KEYCODE_DPAD_CENTER)
            label("ALBUM / 专辑")
            label("播放全部", focused = true)
            sendKey(KeyEvent.KEYCODE_BACK)
            label("测试专辑6", focused = true)

            // 2) M1: Local playlists grid under edgePadding = 48 (5 columns: #2 Down -> #7, and #6 detail return-focus).
            focusLabel("歌单")
            sendKey(KeyEvent.KEYCODE_DPAD_DOWN)
            label("测试歌单1", focused = true)
            sendKey(KeyEvent.KEYCODE_DPAD_RIGHT)
            label("测试歌单2", focused = true)

            sendKey(KeyEvent.KEYCODE_DPAD_DOWN)
            label("测试歌单7", focused = true)

            sendKey(KeyEvent.KEYCODE_DPAD_LEFT)
            label("测试歌单6", focused = true)

            sendKey(KeyEvent.KEYCODE_DPAD_CENTER)
            label("返回歌单")
            sendKey(KeyEvent.KEYCODE_BACK)
            label("测试歌单6", focused = true)

            // 3) M2: QueueDialog right-edge drawer inside PrismDialog honors LocalPrismEdgePadding (48dp = 96px at 2.0x).
            instrumentation.runOnMainSync {
                host.activity.queue = listOf(seedSong)
                host.activity.queueIndex = 0
                host.activity.queueOpen = true
            }
            label("接下来播放")
            val closeQueueNode = label("关闭播放列表")
            val queueFooterNode = label("确定播放 · 长按管理曲目 · 返回关闭")
            instrumentation.waitForIdleSync()
            val closeQueueBounds = Rect().also { closeQueueNode.getBoundsInScreen(it) }
            val queueFooterBounds = Rect().also { queueFooterNode.getBoundsInScreen(it) }
            assertTrue(
                "QueueDialog right edge must respect 48dp edgePadding (close.right=${closeQueueBounds.right}, limit=${metrics.widthPixels - edgePx})",
                closeQueueBounds.right <= metrics.widthPixels - edgePx,
            )
            assertTrue(
                "QueueDialog top/bottom must respect 48dp edgePadding (close.top=${closeQueueBounds.top}, footer.bottom=${queueFooterBounds.bottom}, edgePx=$edgePx, height=${metrics.heightPixels})",
                closeQueueBounds.top >= edgePx && queueFooterBounds.bottom <= metrics.heightPixels - edgePx,
            )

            sendKey(KeyEvent.KEYCODE_BACK)
            await("QueueDialog closed") {
                true.takeIf { !host.activity.queueOpen }
            }
        } finally {
            host.close()
        }
    }
}
