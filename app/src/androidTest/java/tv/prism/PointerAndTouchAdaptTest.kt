package tv.prism

import android.content.Context
import android.content.Context.MODE_PRIVATE
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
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
import tv.prism.sources.Plugin
import tv.prism.sources.PluginClient
import tv.prism.sources.Plugins
import tv.prism.sources.cachedAccountInfo
import tv.prism.ui.DeviceProfile
import tv.prism.ui.adaptiveSheetGridColumns
import tv.prism.ui.formatDisplayDiagnostics
import tv.prism.ui.hasPhysicalTouchscreen
import tv.prism.ui.resolveDeviceProfile
import tv.prism.ui.resolveEffectiveDensity

/**
 * Isolated regression and adaptation suite verifying:
 * 1. Automatic [DeviceProfile] detection and physical-display floor density compensation
 *    (`resolveEffectiveDensity` / `formatDisplayDiagnostics`) across TVs, white-label HDMI boxes,
 *    160/240dpi car head-units, ultrawide car screens, portrait tablets, and phones.
 * 2. Automatic purge & filtering of legacy display preferences (`ui_scale`, `edge_padding`,
 *    `control_mode`) across startup, `PhoneRemoteSnapshot` / `phone_remote.html`, and `LibraryBackup`,
 *    plus read-only display diagnostics in Settings -> About.
 * 3. Pointer hover isolation on `TopNavigation`, hover-move wake + non-focusable `PlayerQuietBackButton`
 *    single-layer back behavior in `PrismPlayer` (Gallery/Immersion -> Standard -> previous page).
 * 4. Zero `CardTouchMoreButton` overlays on `PrismSheetCard` / `PrismCoverCard` in both TV and touch
 *    modes (long-press opens `PrismActionMenu` without leaving touch focus rings), hover/touch `"更多操作"`
 *    on `PrismTrackRow`, and `"加入歌单 / 更多"` song action entry in `PlayerMenu`.
 * 5. Root-forward adaptive grid columns and `< 600dp` narrow-window single-tree `HomePage` stacking
 *    with intact D-pad focus traversal and detail return-focus.
 *
 * Every test injects a temporary [ContextWrapper] via [Stage.PRE_ON_CREATE] AND snapshots/restores
 * all backed SharedPreferences files in `finally` so host user data and preferences are never polluted.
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
        private val savedImmersiveConfirmation: String?,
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
            runCatching {
                if (savedImmersiveConfirmation == null || savedImmersiveConfirmation == "null") {
                    runShell("settings delete secure immersive_mode_confirmations")
                } else {
                    runShell("settings put secure immersive_mode_confirmations $savedImmersiveConfirmation")
                }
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
        val savedDevicePrefs = snapshotPreferences(BACKED_PREF_FILES)
        val savedImmersiveConfirmation = runCatching {
            runShell("settings get secure immersive_mode_confirmations").trim()
        }.getOrNull()
        runCatching {
            runShell("settings put secure immersive_mode_confirmations confirmed")
            runShell("wm dismiss-keyguard")
        }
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
        val host = IsolatedHost(
            id,
            rootDir,
            storage,
            library,
            plugins,
            activity,
            touchedPrefs,
            savedDevicePrefs,
            savedImmersiveConfirmation,
        )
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
            await("initial keyboard mode ready") {
                var outOfTouch = false
                instrumentation.runOnMainSync { outOfTouch = !activity.window.decorView.isInTouchMode }
                true.takeIf { outOfTouch }
            }
            return host
        } catch (e: Throwable) {
            host.close()
            throw e
        }
    }

    private fun runShell(cmd: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(cmd))
            .bufferedReader()
            .use { it.readText() }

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
        val tolerance = (targetContext.resources.displayMetrics.density * 2f).roundToInt().coerceAtLeast(2)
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

    private fun injectTouchEvent(
        downTime: Long,
        eventTime: Long,
        action: Int,
        x: Float,
        y: Float,
    ) {
        val props = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
            },
        )
        val coords = arrayOf(
            MotionEvent.PointerCoords().apply {
                this.x = x
                this.y = y
                pressure = if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) 0f else 1f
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
            0,
            1f,
            1f,
            0,
            0,
            InputDevice.SOURCE_TOUCHSCREEN,
            0,
        )
        try {
            assertTrue("injectInputEvent failed for touch action=$action", instrumentation.uiAutomation.injectInputEvent(event, true))
        } finally {
            event.recycle()
        }
    }

    private fun injectTouchTap(x: Float, y: Float) {
        val downAt = SystemClock.uptimeMillis()
        injectTouchEvent(downAt, downAt, MotionEvent.ACTION_DOWN, x, y)
        val upAt = SystemClock.uptimeMillis()
        injectTouchEvent(downAt, upAt, MotionEvent.ACTION_UP, x, y)
    }

    private suspend fun injectTouchLongPress(x: Float, y: Float, holdMs: Long = 650L) {
        val downAt = SystemClock.uptimeMillis()
        injectTouchEvent(downAt, downAt, MotionEvent.ACTION_DOWN, x, y)
        delay(holdMs)
        val upAt = SystemClock.uptimeMillis()
        injectTouchEvent(downAt, upAt, MotionEvent.ACTION_UP, x, y)
    }

    private fun sendKey(keyCode: Int) {
        instrumentation.sendKeyDownUpSync(keyCode)
    }

    @Test
    fun deviceProfileAndFloorDensityNormalizeCarAndPreserveTvPhonesAndTablets() {
        // 1) Standard Android TV (UI_MODE_TYPE_TELEVISION, 960x540dp) & white-label HDMI box (UI_MODE_TYPE_NORMAL, TOUCHSCREEN_NOTOUCH).
        val tvConfig = Configuration(targetContext.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_TYPE_MASK.inv()) or Configuration.UI_MODE_TYPE_TELEVISION
            touchscreen = Configuration.TOUCHSCREEN_NOTOUCH
            screenWidthDp = 960
            screenHeightDp = 540
        }
        val tvProfile = resolveDeviceProfile(targetContext, tvConfig)
        assertTrue(tvProfile.isTv)
        assertFalse(tvProfile.touchFirst)
        val tvEffective = resolveEffectiveDensity(
            targetContext,
            tvProfile,
            Density(2.0f, 1.0f),
            IntSize(1920, 1080),
        )
        assertEquals(2.0f, tvEffective.density, 0.001f)
        assertEquals(1.0f, tvEffective.fontScale, 0.001f)

        val hdmiBoxConfig = Configuration(targetContext.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_TYPE_MASK.inv()) or Configuration.UI_MODE_TYPE_NORMAL
            touchscreen = Configuration.TOUCHSCREEN_NOTOUCH
            screenWidthDp = 1920
            screenHeightDp = 1080
        }
        assertFalse(hasPhysicalTouchscreen(targetContext, hdmiBoxConfig))
        val hdmiBoxProfile = resolveDeviceProfile(targetContext, hdmiBoxConfig)
        assertTrue(hdmiBoxProfile.isTv)
        assertFalse(hdmiBoxProfile.touchFirst)
        val hdmiBoxEffective = resolveEffectiveDensity(
            targetContext,
            hdmiBoxProfile,
            Density(2.0f, 1.0f),
            IntSize(1920, 1080),
        )
        assertEquals(2.0f, hdmiBoxEffective.density, 0.001f)

        // 2) 1920x1080 car head-unit (both 160dpi 1.0f and 240dpi 1.5f) -> 1.875f floor, rotation-invariant, preserves fontScale.
        val carUiModeConfig = Configuration(targetContext.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_TYPE_MASK.inv()) or Configuration.UI_MODE_TYPE_CAR
            touchscreen = Configuration.TOUCHSCREEN_FINGER
            screenWidthDp = 1920
            screenHeightDp = 1080
        }
        assertFalse("UI_MODE_TYPE_CAR must never be classified as TV", resolveDeviceProfile(targetContext, carUiModeConfig).isTv)
        val carProfile = DeviceProfile(isTv = false, touchFirst = true)
        val car160 = resolveEffectiveDensity(
            targetContext,
            carProfile,
            Density(1.0f, 1.15f),
            IntSize(1920, 1080),
        )
        assertEquals(1.875f, car160.density, 0.001f)
        assertEquals(1.15f, car160.fontScale, 0.001f)

        val car240 = resolveEffectiveDensity(
            targetContext,
            carProfile,
            Density(1.5f, 1.15f),
            IntSize(1920, 1080),
        )
        assertEquals(1.875f, car240.density, 0.001f)
        assertEquals(1.15f, car240.fontScale, 0.001f)

        val carPortraitRotated = resolveEffectiveDensity(
            targetContext,
            carProfile,
            Density(1.5f, 1.15f),
            IntSize(1080, 1920),
        )
        assertEquals(1.875f, carPortraitRotated.density, 0.001f)
        assertEquals(1.15f, carPortraitRotated.fontScale, 0.001f)

        // 3) Ultrawide car display 1920x720 @ 1.0f -> min(1920/1024, 720/576) = 1.25f.
        val ultrawideCar = resolveEffectiveDensity(
            targetContext,
            carProfile,
            Density(1.0f, 1.0f),
            IntSize(1920, 720),
        )
        assertEquals(1.25f, ultrawideCar.density, 0.001f)

        // 4) Portrait tablet 1200x1920 @ 2.0f & phone 1080x2400 @ 2.625f -> never shrunk below native density.
        val tabletEffective = resolveEffectiveDensity(
            targetContext,
            carProfile,
            Density(2.0f, 1.0f),
            IntSize(1200, 1920),
        )
        assertEquals(2.0f, tabletEffective.density, 0.001f)

        val phoneEffective = resolveEffectiveDensity(
            targetContext,
            carProfile,
            Density(2.625f, 1.0f),
            IntSize(1080, 2400),
        )
        assertEquals(2.625f, phoneEffective.density, 0.001f)

        // 5) Display diagnostics text in both uncompensated and compensated modes.
        assertEquals(
            "电视/大屏 · 视口 960×540dp · 密度 2.00x",
            formatDisplayDiagnostics(
                profile = DeviceProfile(isTv = true, touchFirst = false),
                baseDensity = Density(2.0f),
                effectiveDensity = Density(2.0f),
                windowDp = IntSize(960, 540),
            ),
        )
        assertEquals(
            "触控设备 · 视口 1024×576dp · 密度 1.88x（系统 1.50x）",
            formatDisplayDiagnostics(
                profile = carProfile,
                baseDensity = Density(1.5f),
                effectiveDensity = Density(1.875f),
                windowDp = IntSize(1024, 576),
            ),
        )
        assertEquals(
            "指针/键鼠 · 视口 1024×576dp · 密度 1.88x（系统 1.00x）",
            formatDisplayDiagnostics(
                profile = DeviceProfile(isTv = false, touchFirst = false),
                baseDensity = Density(1.0f),
                effectiveDensity = Density(1.875f),
                windowDp = IntSize(1024, 576),
            ),
        )

        // Adaptive grid column contract across TV and narrow viewports.
        assertEquals(6, adaptiveSheetGridColumns(896.dp))
        assertEquals(6, adaptiveSheetGridColumns(884.dp))
        assertTrue("Expected 3 or 4 columns at 536dp", adaptiveSheetGridColumns(536.dp) in 3..4)
        assertEquals(2, adaptiveSheetGridColumns(416.dp))
        assertEquals(2, adaptiveSheetGridColumns(240.dp))
        assertEquals(6, adaptiveSheetGridColumns(1600.dp))
    }

    @Test
    fun legacyDisplayPreferencesArePurgedAndIgnoredInBackupAndRemote() = runBlocking<Unit> {
        val host = launchIsolated { _, _, _ ->
            targetContext.getSharedPreferences("appearance", MODE_PRIVATE).edit()
                .putString("theme", "porcelain")
                .putString("ui_scale", "200")
                .putInt("edge_padding", 48)
                .putString("control_mode", "touch")
                .commit()
        }
        try {
            // 1) Startup automatically purges legacy display keys while preserving valid appearance keys.
            val appearancePrefs = host.activity.getSharedPreferences("appearance", MODE_PRIVATE)
            var snap = JSONObject()
            instrumentation.runOnMainSync {
                assertEquals("porcelain", host.activity.theme)
                assertFalse("ui_scale must be purged on startup", appearancePrefs.contains("ui_scale"))
                assertFalse("edge_padding must be purged on startup", appearancePrefs.contains("edge_padding"))
                assertFalse("control_mode must be purged on startup", appearancePrefs.contains("control_mode"))
                assertEquals("porcelain", appearancePrefs.getString("theme", null))

                assertTrue(runCatching { host.activity.updatePreference("uiScale", "150") }.isFailure)
                assertTrue(runCatching { host.activity.updatePreference("edgePadding", "32") }.isFailure)
                assertTrue(runCatching { host.activity.updatePreference("controlMode", "touch") }.isFailure)
                snap = JSONObject(host.activity.phoneSnapshot("", 0))
            }

            // 2) PhoneRemoteSnapshot & phone_remote.html omit all 3 legacy display preferences.
            assertFalse("phoneSnapshot must not expose uiScale", snap.has("uiScale"))
            assertFalse("phoneSnapshot must not expose edgePadding", snap.has("edgePadding"))
            assertFalse("phoneSnapshot must not expose controlMode", snap.has("controlMode"))

            val remoteHtml = targetContext.assets.open("phone_remote.html").bufferedReader().use { it.readText() }
            assertFalse(remoteHtml.contains("data-preference=\"uiScale\""))
            assertFalse(remoteHtml.contains("data-preference=\"edgePadding\""))
            assertFalse(remoteHtml.contains("data-preference=\"controlMode\""))
            assertFalse(remoteHtml.contains("<select data-preference="))

            // 3) LibraryBackup.build strips manually injected legacy keys; LibraryBackup.apply ignores them on import.
            appearancePrefs.edit()
                .putString("theme", "porcelain")
                .putString("ui_scale", "200")
                .putInt("edge_padding", 48)
                .putString("control_mode", "touch")
                .commit()

            val backup = LibraryBackup.build(host.activity, host.library, host.plugins)
            assertEquals(1, backup.getInt("format"))
            val exportedAppearance = backup.getJSONObject("preferences").getJSONObject("appearance")
            assertEquals("porcelain", exportedAppearance.getString("theme"))
            assertFalse("LibraryBackup.build must omit ui_scale", exportedAppearance.has("ui_scale"))
            assertFalse("LibraryBackup.build must omit edge_padding", exportedAppearance.has("edge_padding"))
            assertFalse("LibraryBackup.build must omit control_mode", exportedAppearance.has("control_mode"))

            val legacyBackup = JSONObject(backup.toString()).apply {
                getJSONObject("preferences").put(
                    "appearance",
                    JSONObject()
                        .put("theme", "mono")
                        .put("ui_scale", "200")
                        .put("edge_padding", 48)
                        .put("control_mode", "touch"),
                )
            }
            LibraryBackup.apply(host.activity, host.library, host.plugins, legacyBackup)
            instrumentation.runOnMainSync {
                host.activity.reloadBackedState()
            }
            assertEquals("mono", host.activity.theme)
            assertEquals("mono", appearancePrefs.getString("theme", null))
            assertFalse("LibraryBackup.apply must drop ui_scale", appearancePrefs.contains("ui_scale"))
            assertFalse("LibraryBackup.apply must drop edge_padding", appearancePrefs.contains("edge_padding"))
            assertFalse("LibraryBackup.apply must drop control_mode", appearancePrefs.contains("control_mode"))

            // 4) Settings -> About renders read-only display diagnostics containing "视口" and "密度".
            instrumentation.runOnMainSync {
                host.activity.settingsViewModel.open("关于")
                host.activity.page = "plugins"
            }
            val diagText = await("About display diagnostics line") {
                nodes().firstOrNull { it.text?.toString()?.startsWith("显示诊断：") == true }?.text?.toString()
            }
            assertTrue("Diagnostics should contain 视口: $diagText", diagText.contains("视口"))
            assertTrue("Diagnostics should contain 密度: $diagText", diagText.contains("密度"))
        } finally {
            instrumentation.setInTouchMode(false)
            host.close()
        }
    }

    @Test
    fun pointerHoverDoesNotPreviewTopNavWakesPlayerAndQuietBackExitsSingleLayer() = runBlocking<Unit> {
        lateinit var testSong: Song
        val host = launchIsolated { plugins, _, _ ->
            val plugin = installPlugin(
                plugins,
                platform = "指针测试音源",
                urlSlug = "pointer-nav-src",
                source = """
                    module.exports = {
                      platform: '指针测试音源',
                      version: '1.0.0',
                      search() { return { isEnd: true, data: [] }; }
                    };
                """.trimIndent(),
            )
            testSong = Song(
                plugin.id,
                JSONObject().put("id", "ptr-song-1").put("title", "指针唤醒曲").put("artist", "测试歌手"),
                plugin.displayName,
            )
        }
        try {
            label("首页")
            label("搜索")
            label("我的")
            label("发现")
            label("探索音乐")
            focusLabel("探索音乐")
            assertEquals("home", host.activity.page)

            instrumentation.waitForIdleSync()
            val searchBounds = Rect().also { label("搜索").getBoundsInScreen(it) }
            val libraryBounds = Rect().also { label("我的").getBoundsInScreen(it) }
            val discoverBounds = Rect().also { label("发现").getBoundsInScreen(it) }

            // 1) Sweep mouse hover across 搜索 -> 我的 -> 发现 while focus rests in Home body; wait 300ms.
            injectMouseHover(searchBounds.exactCenterX(), searchBounds.exactCenterY(), enter = true)
            delay(60)
            injectMouseHover(libraryBounds.exactCenterX(), libraryBounds.exactCenterY())
            delay(60)
            injectMouseHover(discoverBounds.exactCenterX(), discoverBounds.exactCenterY())
            delay(300)

            assertEquals("Hover must never preview/switch pages", "home", host.activity.page)
            label("探索音乐", focused = true)
            assertTrue("Hover must not steal D-pad focus onto 发现", findLabelNode("发现", focused = true) == null)

            // Even when TopNavigation holds D-pad focus on 首页, pointer hover on other tabs never previews.
            focusLabel("首页")
            injectMouseHover(searchBounds.exactCenterX(), searchBounds.exactCenterY())
            delay(60)
            injectMouseHover(discoverBounds.exactCenterX(), discoverBounds.exactCenterY())
            delay(300)
            assertEquals("Hover while nav focused must never preview pages", "home", host.activity.page)
            label("首页", focused = true)

            // Real mouse click commits page = "library".
            instrumentation.waitForIdleSync()
            val freshLibraryBounds = Rect().also { label("我的").getBoundsInScreen(it) }
            injectMouseClick(freshLibraryBounds.exactCenterX(), freshLibraryBounds.exactCenterY())
            await("mouse click commits library page") {
                true.takeIf { host.activity.page == "library" }
            }
            injectMouseHover(freshLibraryBounds.exactCenterX(), freshLibraryBounds.exactCenterY(), exit = true)
            instrumentation.waitForIdleSync()

            // 2) Open PrismPlayer on pure D-pad TV: before any pointer event, 0 "返回" nodes are mounted
            //    so AuraBrand isn't pushed right; D-pad focus lands on "播放进度".
            instrumentation.setInTouchMode(false)
            instrumentation.runOnMainSync {
                host.activity.queue = listOf(testSong)
                host.activity.queueIndex = 0
                host.activity.positionMs = 0L
                host.activity.durationMs = 60_000L
                host.activity.playbackPhase = PlaybackPhase.Ready
                host.activity.playing = true
                host.activity.playerOpen = true
            }
            val hostProfile = resolveDeviceProfile(targetContext)
            label("播放进度", focused = true)
            if (hostProfile.isTv) {
                assertTrue("Pure D-pad TV before pointer must mount 0 返回 nodes", findLabelNode("返回", focused = false) == null)
            } else {
                val backAtMount = label("返回")
                assertFalse("Non-TV QuietBack must not be focusable", backAtMount.isFocusable)
            }

            // Wait for control bar auto-fade (~10s idle while playing), then wake via > 8.dp ACTION_HOVER_MOVE.
            await("player controls fade out after idle", timeout = 15_000) {
                true.takeIf { findLabelNode("正在聆听", focused = false) == null }
            }
            val density = targetContext.resources.displayMetrics.density
            val anchorX = 240f
            val anchorY = 240f
            injectMouseHover(anchorX, anchorY, enter = true)
            delay(50)
            // Sub-threshold jitter (<= 8.dp) must not wake controls.
            injectMouseHover(anchorX + 2f * density, anchorY)
            delay(100)
            assertTrue("Hover <= 8.dp must not wake hidden controls", findLabelNode("正在聆听", focused = false) == null)

            // Hover move > 8.dp (e.g. 24.dp) wakes controls AND reveals non-focusable PlayerQuietBackButton!
            injectMouseHover(anchorX + 26f * density, anchorY)
            val backNode = label("返回")
            assertFalse("PlayerQuietBackButton must not be focusable", backNode.isFocusable)
            label("播放进度")

            // D-pad Up moves to "沉浸", never onto "返回".
            focusLabel("播放进度")
            sendKey(KeyEvent.KEYCODE_DPAD_UP)
            label("沉浸", focused = true)
            sendKey(KeyEvent.KEYCODE_DPAD_LEFT)
            label("沉浸", focused = true)
            assertTrue("D-pad must never focus 返回", findLabelNode("返回", focused = true) == null)
            sendKey(KeyEvent.KEYCODE_DPAD_DOWN)
            label("播放进度", focused = true)

            // Enter Gallery mode ("画框"): clicking top-left "返回" exits only one layer back to Standard player!
            val galleryBtnBounds = Rect().also { label("画框").getBoundsInScreen(it) }
            injectMouseClick(galleryBtnBounds.exactCenterX(), galleryBtnBounds.exactCenterY())
            await("entered Gallery mode (标准顶栏 正在聆听 hidden)") {
                true.takeIf { findLabelNode("正在聆听", focused = false) == null }
            }
            val galleryBackBounds = Rect().also { label("返回").getBoundsInScreen(it) }
            injectMouseClick(galleryBackBounds.exactCenterX(), galleryBackBounds.exactCenterY())
            await("Gallery QuietBack returns to Standard PrismPlayer") {
                true.takeIf { host.activity.playerOpen && findLabelNode("正在聆听", focused = false) != null }
            }
            assertTrue("PrismPlayer must stay open after exiting Gallery layer", host.activity.playerOpen)

            // Clicking top-left "返回" in Standard player closes PrismPlayer back to "library".
            val standardBackBounds = Rect().also { label("返回").getBoundsInScreen(it) }
            injectMouseClick(standardBackBounds.exactCenterX(), standardBackBounds.exactCenterY())
            await("Standard QuietBack closes PrismPlayer") {
                true.takeIf { !host.activity.playerOpen }
            }
            assertEquals("library", host.activity.page)
            injectMouseHover(10f, 10f, exit = true)
        } finally {
            instrumentation.setInTouchMode(false)
            host.close()
        }
    }

    @Test
    fun coverCardsStayCleanWhileTrackRowExposesHoverOrTouchMoreAndTouchSuppressesFocusRing() = runBlocking<Unit> {
        lateinit var favSong: Song
        val host = launchIsolated { plugins, library, _ ->
            val plugin = installPlugin(
                plugins,
                platform = "卡片洁净音源",
                urlSlug = "clean-card-src",
                source = """
                    module.exports = {
                      platform: '卡片洁净音源',
                      version: '1.0.0',
                      search() { return { isEnd: true, data: [] }; }
                    };
                """.trimIndent(),
            )
            favSong = Song(
                plugin.id,
                JSONObject().put("id", "c-song-1").put("title", "触控测试曲").put("artist", "测试歌手"),
                plugin.displayName,
            )
            library.toggleFavorite(favSong)
            library.create("触控测试歌单", listOf(favSong))
            library.toggleSubject(
                SavedSubject(
                    plugin.id,
                    "album",
                    JSONObject().put("id", "c-album-1").put("title", "触控测试专辑"),
                    plugin.displayName,
                ),
            )
        }
        try {
            // 1) Home (PrismCoverCard + PrismSheetCard) & Library playlists (PrismSheetCard) mount 0 "更多操作" overlays in TV mode.
            focusLabel("探索音乐")
            sendKey(KeyEvent.KEYCODE_DPAD_DOWN)
            label("触控测试曲")
            assertEquals(
                "Home cover cards must mount 0 更多操作 overlays in TV mode",
                0,
                nodes().count { it.contentDescription?.toString() == "更多操作" },
            )

            instrumentation.runOnMainSync {
                host.activity.libraryViewModel.open("playlists")
                host.activity.page = "library"
            }
            label("触控测试歌单")
            instrumentation.waitForIdleSync()
            assertEquals(
                "Library PrismSheetCard must mount 0 更多操作 overlays in TV mode",
                0,
                nodes().count { it.contentDescription?.toString() == "更多操作" },
            )

            // Switch to touch mode: PrismSheetCard & PrismCoverCard STILL mount 0 "更多操作" overlays, and suppress focus ring!
            instrumentation.setInTouchMode(true)
            injectTouchTap(2f, 2f)
            await("window entered touch mode") {
                var inTouch = false
                instrumentation.runOnMainSync { inTouch = host.activity.window.decorView.isInTouchMode }
                true.takeIf { inTouch }
            }
            instrumentation.runOnMainSync {
                host.activity.findViewById<android.view.View>(android.R.id.content)?.clearFocus()
                host.activity.libraryViewModel.open("playlists")
            }
            instrumentation.waitForIdleSync()
            delay(100)
            assertEquals(
                "Library PrismSheetCard must mount 0 更多操作 overlays even in touch mode",
                0,
                nodes().count { it.contentDescription?.toString() == "更多操作" },
            )
            assertTrue(
                "Touch mode must suppress keyboard focus ring on PrismSheetCard",
                findLabelNode("触控测试歌单", focused = true) == null,
            )

            // Inject 650ms touch long-press on PrismSheetCard -> opens PrismActionMenu without navigating or focusing card.
            val cardBounds = Rect().also { label("触控测试歌单").getBoundsInScreen(it) }
            injectTouchLongPress(cardBounds.exactCenterX(), cardBounds.exactCenterY(), holdMs = 650L)
            label("播放全部")
            val closeMenuNode = label("关闭菜单")
            assertEquals("playlists", host.activity.libraryViewModel.state.value.list)
            assertTrue("Long-press on card must not start playback", !host.activity.playing && host.activity.queue.isEmpty())

            val closeMenuBounds = Rect().also { closeMenuNode.getBoundsInScreen(it) }
            injectTouchTap(closeMenuBounds.exactCenterX(), closeMenuBounds.exactCenterY())
            await("PrismActionMenu dismissed via touch") {
                true.takeIf { findLabelNode("关闭菜单", focused = false) == null }
            }
            assertTrue(
                "Card must remain unfocused in touch mode after dismissing action menu",
                findLabelNode("触控测试歌单", focused = true) == null,
            )

            // Also verify Home PrismCoverCard mounts 0 "更多操作" in touch mode (homeListState already scrolled to shelf).
            instrumentation.runOnMainSync { host.activity.page = "home" }
            label("触控测试曲")
            instrumentation.waitForIdleSync()
            assertEquals(
                "Home PrismCoverCard must mount 0 更多操作 overlays in touch mode",
                0,
                nodes().count { it.contentDescription?.toString() == "更多操作" },
            )

            // 2) PrismTrackRow in TV mode: 0 "更多操作" when unhovered; appears on mouse hover and opens track menu without playing!
            instrumentation.setInTouchMode(false)
            var stillInTouch = false
            instrumentation.runOnMainSync { stillInTouch = host.activity.window.decorView.isInTouchMode }
            if (stillInTouch) sendKey(KeyEvent.KEYCODE_DPAD_UP)
            await("window exited touch mode") {
                var outOfTouch = false
                instrumentation.runOnMainSync { outOfTouch = !host.activity.window.decorView.isInTouchMode }
                true.takeIf { outOfTouch }
            }
            injectMouseHover(5f, 5f, enter = true)
            injectMouseHover(5f, 5f, exit = true)
            instrumentation.runOnMainSync {
                host.activity.libraryViewModel.open("favorites")
                host.activity.page = "library"
            }
            val hostProfile = resolveDeviceProfile(targetContext)
            label("查找歌曲")
            instrumentation.waitForIdleSync()
            if (!hostProfile.touchFirst) {
                assertEquals(
                    "PrismTrackRow must mount 0 更多操作 nodes when unhovered on TV",
                    0,
                    nodes().count { it.contentDescription?.toString() == "更多操作" },
                )
            } else {
                val touchMore = label("更多操作")
                assertFalse("PrismTrackRow 更多操作 on touchFirst device must not be focusable", touchMore.isFocusable)
            }

            val trackLabel = label("触控测试曲")
            val trackRowNode = generateSequence(trackLabel) { it.parent }.firstOrNull { it.isClickable } ?: trackLabel
            val trackRowBounds = Rect().also { trackRowNode.getBoundsInScreen(it) }
            injectMouseHover(trackRowBounds.exactCenterX() - 12f, trackRowBounds.exactCenterY(), enter = true)
            delay(40)
            injectMouseHover(trackRowBounds.exactCenterX(), trackRowBounds.exactCenterY())
            val rowMoreNode = label("更多操作")
            assertFalse("PrismTrackRow 更多操作 must not be focusable", rowMoreNode.isFocusable)
            val rowMoreBounds = Rect().also { rowMoreNode.getBoundsInScreen(it) }
            injectMouseClick(rowMoreBounds.exactCenterX(), rowMoreBounds.exactCenterY())

            label("添加到歌单")
            instrumentation.waitForIdleSync()
            val closeTrackMenu = label("关闭菜单")
            assertTrue("Clicking row 更多操作 must not start playback", !host.activity.playing && host.activity.queue.isEmpty())
            val closeTrackBounds = Rect().also { closeTrackMenu.getBoundsInScreen(it) }
            injectMouseClick(closeTrackBounds.exactCenterX(), closeTrackBounds.exactCenterY())
            await("Track menu dismissed") {
                true.takeIf { findLabelNode("关闭菜单", focused = false) == null }
            }
            injectMouseHover(5f, 5f, exit = true)

            // 3) PlayerMenu (bottom-right "更多" in PrismPlayer) contains "添加到歌单 / 更多" and opens single-track menu.
            instrumentation.runOnMainSync {
                host.activity.queue = listOf(favSong)
                host.activity.queueIndex = 0
                host.activity.positionMs = 0L
                host.activity.durationMs = 60_000L
                host.activity.playbackPhase = PlaybackPhase.Ready
                host.activity.playing = false
                host.activity.playerOpen = true
            }
            label("播放进度", focused = !hostProfile.touchFirst)
            val playerMoreBounds = Rect().also { label("更多").getBoundsInScreen(it) }
            injectMouseClick(playerMoreBounds.exactCenterX(), playerMoreBounds.exactCenterY())

            val songActionsEntry = await("PlayerMenu 添加到歌单 entry") {
                nodes().firstOrNull { it.text?.toString()?.contains("添加到歌单") == true }
            }
            val songActionsBounds = Rect().also { songActionsEntry.getBoundsInScreen(it) }
            injectMouseClick(songActionsBounds.exactCenterX(), songActionsBounds.exactCenterY())

            label("添加到歌单")
            label("移出播放队列")
            sendKey(KeyEvent.KEYCODE_BACK)
            await("Song action menu closed") {
                true.takeIf { findLabelNode("关闭菜单", focused = false) == null }
            }
        } finally {
            instrumentation.setInTouchMode(false)
            host.close()
        }
    }

    @Test
    fun rootForwardGridColumnsAndNarrowWindowLayoutsKeepFocusIntact() = runBlocking<Unit> {
        val origWidth = targetContext.resources.displayMetrics.widthPixels
        val origHeight = targetContext.resources.displayMetrics.heightPixels
        var host: IsolatedHost? = null
        try {
            runShell("wm density 160")
            runShell("wm size 600x540")
            await("600x540 @ 160dpi window applied") {
                val dm = targetContext.resources.displayMetrics
                true.takeIf { dm.widthPixels == 600 }
            }

            lateinit var seedSong: Song
            host = launchIsolated { plugins, library, _ ->
                val plugin = installPlugin(
                    plugins,
                    platform = "窄屏适配音源",
                    urlSlug = "narrow-grid-src",
                    source = """
                        module.exports = {
                          platform: '窄屏适配音源',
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
                    JSONObject().put("id", "narrow-song-1").put("title", "窄屏测试曲").put("artist", "测试歌手"),
                    plugin.displayName,
                )
                library.toggleFavorite(seedSong)
                for (i in 8 downTo 1) {
                    library.toggleSubject(
                        SavedSubject(
                            plugin.id,
                            "album",
                            JSONObject().put("id", "narrow-album-$i").put("title", "测试专辑$i"),
                            plugin.displayName,
                        ),
                    )
                }
                for (i in 1..8) {
                    library.create("测试歌单$i", listOf(seedSong))
                }
            }

            // 1) TopNavigation at 600dp window width keeps all 5 tabs visible without horizontal clipping.
            val expectedTabs = listOf("首页", "搜索", "我的", "发现", "设置")
            for (tabName in expectedTabs) {
                val tabNode = label(tabName)
                val b = Rect().also { tabNode.getBoundsInScreen(it) }
                assertTrue(
                    "Tab $tabName must be fully visible within 600px viewport (bounds=$b)",
                    b.width() > 0 && b.height() > 0 && b.left >= 0 && b.right <= 600,
                )
            }

            // 2) HomePage < 600dp body width (536dp) stacks PrismHero above [极光电台 | 平台热榜] with intact vertical focus.
            val heroNode = label("探索音乐")
            val radioTextNode = label("极光电台")
            val hotTextNode = label("平台热榜")
            instrumentation.waitForIdleSync()
            val radioCardNode = generateSequence(radioTextNode) { it.parent }.firstOrNull { it.isClickable } ?: radioTextNode
            val hotCardNode = generateSequence(hotTextNode) { it.parent }.firstOrNull { it.isClickable } ?: hotTextNode
            val heroBounds = Rect().also { heroNode.getBoundsInScreen(it) }
            val radioBounds = Rect().also { radioCardNode.getBoundsInScreen(it) }
            val hotBounds = Rect().also { hotCardNode.getBoundsInScreen(it) }
            assertTrue(
                "PrismHero ($heroBounds) must stack vertically above 极光电台 ($radioBounds) and 平台热榜 ($hotBounds)",
                heroBounds.bottom <= radioBounds.top + 4 &&
                    abs(radioBounds.top - hotBounds.top) <= 6 &&
                    radioBounds.right <= hotBounds.left + 4,
            )

            focusLabel("首页")
            sendKey(KeyEvent.KEYCODE_DPAD_DOWN)
            label("探索音乐", focused = true)
            sendKey(KeyEvent.KEYCODE_DPAD_DOWN)
            label("极光电台", focused = true)
            sendKey(KeyEvent.KEYCODE_DPAD_RIGHT)
            label("平台热榜", focused = true)
            sendKey(KeyEvent.KEYCODE_DPAD_DOWN)
            label("窄屏测试曲", focused = true)
            sendKey(KeyEvent.KEYCODE_DPAD_UP)
            label("播放全部", focused = true)
            sendKey(KeyEvent.KEYCODE_DPAD_UP)
            label("探索音乐", focused = true)

            // 3) Library grids adapt to narrow columns (536dp -> 3 cols: row 0 = #1..#3, row 1 = #4..#6) & restore focus from row 2!
            val activeHost = host
            instrumentation.runOnMainSync {
                activeHost.activity.libraryViewModel.open("albums")
                activeHost.activity.page = "library"
            }
            label("专辑", focused = true)
            sendKey(KeyEvent.KEYCODE_DPAD_DOWN)
            label("测试专辑1", focused = true)
            sendKey(KeyEvent.KEYCODE_DPAD_RIGHT)
            label("测试专辑2", focused = true)

            // Under 3 columns, D-pad Down from col 1 (#2) lands on row 1 col 1 (#5).
            sendKey(KeyEvent.KEYCODE_DPAD_DOWN)
            label("测试专辑5", focused = true)

            sendKey(KeyEvent.KEYCODE_DPAD_CENTER)
            label("ALBUM / 专辑")
            label("播放全部", focused = true)
            sendKey(KeyEvent.KEYCODE_BACK)
            label("测试专辑5", focused = true)

            // Local playlists grid (3 columns): row 2 item #5 detail -> Back restores focus onto #5.
            focusLabel("歌单")
            sendKey(KeyEvent.KEYCODE_DPAD_DOWN)
            label("测试歌单1", focused = true)
            sendKey(KeyEvent.KEYCODE_DPAD_RIGHT)
            label("测试歌单2", focused = true)
            sendKey(KeyEvent.KEYCODE_DPAD_DOWN)
            label("测试歌单5", focused = true)

            sendKey(KeyEvent.KEYCODE_DPAD_CENTER)
            label("返回歌单")
            sendKey(KeyEvent.KEYCODE_BACK)
            label("测试歌单5", focused = true)
        } finally {
            host?.close()
            runCatching { runShell("wm size reset") }
            runCatching { runShell("wm density reset") }
            runCatching {
                await("window reset to ${origWidth}x${origHeight}", timeout = 5_000) {
                    val dm = targetContext.resources.displayMetrics
                    true.takeIf { dm.widthPixels == origWidth && dm.heightPixels == origHeight }
                }
            }
        }
    }

    @Test
    fun playerMenuTouchUsesCurrentToggleAndFontValues() = runBlocking<Unit> {
        lateinit var song: Song
        val host = launchIsolated { plugins, _, _ ->
            val plugin = installPlugin(plugins, "菜单触控音源", "menu-touch",
                "module.exports = { platform: '菜单触控音源', search() { return { isEnd: true, data: [] }; } };")
            song = Song(plugin.id, JSONObject().put("id", "touch-menu").put("title", "菜单触控曲"), plugin.displayName)
        }
        suspend fun tapRow(name: String) {
            instrumentation.waitForIdleSync()
            var previousBounds: Rect? = null
            var stableSince = SystemClock.uptimeMillis()
            val bounds = await("$name touch target settles") {
                val node = findLabelNode(name, focused = false) ?: return@await null
                val current = Rect().also { node.getBoundsInScreen(it) }
                if (current != previousBounds) {
                    previousBounds = current
                    stableSince = SystemClock.uptimeMillis()
                }
                current.takeIf { it.width() > 0 && it.height() > 0 && SystemClock.uptimeMillis() - stableSince >= 100 }
            }
            injectTouchTap(bounds.exactCenterX(), bounds.exactCenterY())
        }
        try {
            instrumentation.runOnMainSync {
                host.activity.queue = listOf(song)
                host.activity.queueIndex = 0
                host.activity.playbackPhase = PlaybackPhase.Ready
                host.activity.playerOpen = true
            }
            tapRow("更多")
            tapRow("歌词")
            label("隐藏片头信息")
            val originalHeading = host.activity.hideHeading
            val originalSub = host.activity.subLyrics
            repeat(2) { index ->
                tapRow("隐藏片头信息")
                await<Boolean>("heading toggle touch ${index + 1}") {
                    true.takeIf { host.activity.hideHeading == if (index == 0) !originalHeading else originalHeading }
                }
                tapRow("翻译与注音")
                await<Boolean>("translation toggle touch ${index + 1}") {
                    true.takeIf { host.activity.subLyrics == if (index == 0) !originalSub else originalSub }
                }
            }
            instrumentation.runOnMainSync { host.activity.lyricFontLevel = tv.prism.ui.playback.lyricFontLevels.first() }
            label(tv.prism.ui.playback.lyricFontLevels.first())
            repeat(2) { index ->
                tapRow("字号")
                await<Boolean>("font advances on touch ${index + 1}") {
                    true.takeIf { host.activity.lyricFontLevel == tv.prism.ui.playback.lyricFontLevels[index + 1] }
                }
                label(tv.prism.ui.playback.lyricFontLevels[index + 1])
            }
        } finally {
            host.close()
        }
    }

    @Test
    fun searchGridKeepsTwoLineTitlesAndPagingCardInOrder() = runBlocking<Unit> {
        val longTitle = "这是一个需要两行展示的完整专辑名称"
        val host = launchIsolated { plugins, _, _ ->
            installPlugin(plugins, "搜索布局音源", "search-layout",
                """
                    module.exports = {
                      platform: '搜索布局音源',
                      search(query, page) {
                        if (query === '空结果') return { isEnd: true, data: [] };
                        const firstCount = query === '整行' ? 6 : 3;
                        const count = page === 1 ? firstCount : 2;
                        return { isEnd: page > 1, data: Array.from({ length: count }, (_, i) => {
                          const index = (page === 1 ? 0 : firstCount) + i + 1;
                          return { id: query + '-' + index, title: index === 1 ? '$longTitle' : '测试专辑' + index };
                        }) };
                      }
                    };
                """.trimIndent())
        }
        suspend fun bounds(name: String): Rect = Rect().also { rect ->
            generateSequence(label(name)) { it.parent }.first { it.isClickable }.getBoundsInScreen(rect)
        }
        suspend fun submit(query: String) {
            instrumentation.runOnMainSync {
                host.activity.page = "search"
                host.activity.searchType = "album"
                host.activity.search(query, navigating = true)
            }
            await<Boolean>("$query search completes") {
                true.takeIf { host.activity.searchTerm == query && !host.activity.busy }
            }
        }
        suspend fun assertCenteredAction(name: String) {
            val bounds = bounds(name)
            val width = host.activity.window.decorView.width
            assertTrue("$name should be centered: $bounds / $width", abs(bounds.exactCenterX() - width / 2f) < 6f)
            val owners = nodes().filter { it.text?.toString() == name }.mapNotNull { text ->
                generateSequence(text) { it.parent }.firstOrNull { it.isClickable }?.let { owner ->
                    Rect().also { owner.getBoundsInScreen(it) }
                }
            }.distinct()
            assertEquals("Only one $name action should be mounted", 1, owners.size)
        }
        try {
            submit("空结果")
            assertCenteredAction("修改关键词")
            instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
                File(targetContext.cacheDir, "tablet-search-empty.png").outputStream().use {
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
            }
            submit("部分")
            val last = bounds("测试专辑3")
            val more = bounds("加载更多")
            assertTrue("Paging card should follow the final result in the same row", more.left >= last.right && abs(more.top - last.top) < 4)
            assertEquals("Paging card should have the same size as a result", last.height(), more.height())
            val titleBounds = Rect().also { label(longTitle).getBoundsInScreen(it) }
            val sourceBounds = Rect().also { label("搜索布局音源").getBoundsInScreen(it) }
            assertTrue("Card title should reserve two lines", titleBounds.height() >= sourceBounds.height() * 2)
            instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
                File(targetContext.cacheDir, "tablet-grid-more.png").outputStream().use {
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
            }
            focusLabel("测试专辑3")
            sendKey(KeyEvent.KEYCODE_DPAD_RIGHT)
            label("加载更多", focused = true)
            sendKey(KeyEvent.KEYCODE_DPAD_UP)
            label("专辑", focused = true)
            focusLabel("加载更多")
            sendKey(KeyEvent.KEYCODE_DPAD_CENTER)
            label("测试专辑4", focused = true)
            await<Boolean>("Paging card leaves after focus reaches the appended result") {
                true.takeIf { findLabelNode("加载更多", focused = false) == null && findLabelNode("已加载全部", focused = false) == null }
            }

            submit("整行")
            val first = bounds(longTitle)
            focusLabel(longTitle)
            sendKey(KeyEvent.KEYCODE_DPAD_DOWN)
            label("加载更多", focused = true)
            assertTrue("A full grid row should put the paging card at the next row's left edge", abs(bounds("加载更多").left - first.left) < 4)
            sendKey(KeyEvent.KEYCODE_DPAD_UP)
            label(longTitle, focused = true)

            instrumentation.runOnMainSync {
                host.activity.searchViewModel.setTerm("空页")
                host.activity.searchViewModel.setPage(tv.prism.catalog.SearchResultsPage(
                    nextPages = mapOf(host.plugins.state.value.plugins.single().id to 2),
                ))
            }
            label("本页暂无结果")
            assertCenteredAction("加载更多")
        } finally {
            host.close()
        }
    }

    @Test
    fun inputFieldOpensSystemImeViaTouchMouseAndRemote() = runBlocking<Unit> {
        val host = launchIsolated { plugins, _, _ ->
            installPlugin(
                plugins,
                platform = "输入法测试音源",
                urlSlug = "ime-test",
                source = "module.exports = { platform: '输入法测试音源', version: '1.0.0', search() { return { isEnd: true, data: [] }; } };",
            )
        }
        try {
            fun imeDump(): String = runShell("dumpsys input_method")
            fun isImeShown(): Boolean {
                val dump = imeDump()
                return dump.contains("mInputShown=true")
            }

            val searchTabBounds = Rect().also { label("搜索").getBoundsInScreen(it) }
            injectMouseClick(searchTabBounds.exactCenterX(), searchTabBounds.exactCenterY())
            await("page switched to search") {
                true.takeIf { host.activity.page == "search" }
            }
            instrumentation.setInTouchMode(false)
            label("搜索歌曲、歌手、专辑或歌单")
            instrumentation.waitForIdleSync()

            // 1) Remote DPAD_CENTER on Search Input must open system IME (mInputShown=true) and accept typing.
            focusLabel("搜索歌曲、歌手、专辑或歌单")
            sendKey(KeyEvent.KEYCODE_DPAD_CENTER)
            await("IME shown after DPAD_CENTER on Search Input", timeout = 6_000) {
                true.takeIf { isImeShown() }
            }
            sendKey(KeyEvent.KEYCODE_A)
            await("typed text reflected in EditText", timeout = 4_000) {
                nodes().firstOrNull { it.className == "android.widget.EditText" && it.text?.toString() == "a" }
            }
            sendKey(KeyEvent.KEYCODE_DEL)
            await("EditText cleared back to placeholder", timeout = 4_000) {
                findLabelNode("搜索歌曲、歌手、专辑或歌单", focused = false)
            }
            sendKey(KeyEvent.KEYCODE_BACK)
            await("IME hidden after BACK", timeout = 6_000) {
                true.takeIf { !isImeShown() }
            }

            // 2) Mouse click on Search Input must open system IME.
            val searchBounds = Rect().also { label("搜索歌曲、歌手、专辑或歌单").getBoundsInScreen(it) }
            injectMouseClick(searchBounds.exactCenterX(), searchBounds.exactCenterY())
            await("IME shown after mouse click on Search Input", timeout = 6_000) {
                true.takeIf { isImeShown() }
            }
            sendKey(KeyEvent.KEYCODE_BACK)
            await("IME hidden after mouse BACK", timeout = 6_000) {
                true.takeIf { !isImeShown() }
            }

            // 3) Touch tap on Search Input when UNfocused in touch mode must open system IME.
            instrumentation.setInTouchMode(true)
            injectTouchTap(2f, 2f)
            await("entered touch mode for IME test") {
                var inTouch = false
                instrumentation.runOnMainSync { inTouch = host.activity.window.decorView.isInTouchMode }
                true.takeIf { inTouch }
            }
            val freshSearchBounds = Rect().also { label("搜索歌曲、歌手、专辑或歌单").getBoundsInScreen(it) }
            injectTouchTap(freshSearchBounds.exactCenterX(), freshSearchBounds.exactCenterY())
            await("IME shown after touch tap on Search Input", timeout = 6_000) {
                true.takeIf { isImeShown() }
            }
            sendKey(KeyEvent.KEYCODE_BACK)
            await("IME hidden after touch BACK", timeout = 6_000) {
                true.takeIf { !isImeShown() }
            }

            // 3b) Re-tapping Search Input while focused / after BACK dismissed IME must re-open IME.
            val tapAgainBounds = Rect().also { label("搜索歌曲、歌手、专辑或歌单").getBoundsInScreen(it) }
            injectTouchTap(tapAgainBounds.exactCenterX(), tapAgainBounds.exactCenterY())
            await("IME re-shown after re-tap on Search Input", timeout = 6_000) {
                true.takeIf { isImeShown() }
            }
            sendKey(KeyEvent.KEYCODE_BACK)
            await("IME hidden after second touch BACK", timeout = 6_000) {
                true.takeIf { !isImeShown() }
            }
            instrumentation.waitForIdleSync()

            // 4) Remote BUTTON_A (car steering wheel / gamepad confirm) must open IME.
            focusLabel("搜索歌曲、歌手、专辑或歌单")
            sendKey(KeyEvent.KEYCODE_BUTTON_A)
            await("IME shown after BUTTON_A on Search Input", timeout = 6_000) {
                true.takeIf { isImeShown() }
            }
            sendKey(KeyEvent.KEYCODE_BACK)
            await("IME hidden after BUTTON_A BACK", timeout = 6_000) {
                true.takeIf { !isImeShown() }
            }

            // 5) Input inside PrismDialog (SourcesPage Add Source dialog) must open system IME via touch tap.
            instrumentation.runOnMainSync {
                host.activity.page = "plugins"
            }
            val sourcesTabBounds = Rect().also { label("音源").getBoundsInScreen(it) }
            injectTouchTap(sourcesTabBounds.exactCenterX(), sourcesTabBounds.exactCenterY())
            val addActionNode = await("clickable 添加 button") {
                nodes().firstOrNull { node ->
                    node.text?.toString() == "添加" &&
                        generateSequence(node) { it.parent }.any { it.isClickable }
                }
            }
            val addBtnBounds = Rect().also { addActionNode.getBoundsInScreen(it) }
            injectTouchTap(addBtnBounds.exactCenterX(), addBtnBounds.exactCenterY())
            val addrNode = label("插件 .js 或订阅 .json 地址")
            instrumentation.waitForIdleSync()
            val addrBounds = Rect().also { addrNode.getBoundsInScreen(it) }
            injectTouchTap(addrBounds.exactCenterX(), addrBounds.exactCenterY())
            await("IME shown after touch tap inside PrismDialog", timeout = 6_000) {
                true.takeIf { isImeShown() }
            }
        } finally {
            instrumentation.setInTouchMode(false)
            host.close()
        }
    }
}
