package tv.prism

import android.accessibilityservice.AccessibilityServiceInfo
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
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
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
import org.json.JSONArray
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
import tv.prism.lyrics.LyricLine
import tv.prism.lyrics.LyricStatus
import tv.prism.playback.ActiveQueue
import tv.prism.playback.PlaybackOrder
import tv.prism.playback.PlaybackPhase
import tv.prism.playback.ResumeStore
import tv.prism.sources.Plugin
import tv.prism.sources.PluginClient
import tv.prism.sources.Plugins
import tv.prism.sources.cachedAccountInfo
import tv.prism.ui.DeviceProfile
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.adaptiveSheetGridColumns
import tv.prism.ui.formatDisplayDiagnostics
import tv.prism.ui.hasPhysicalTouchscreen
import tv.prism.ui.playback.immersionBottomHint
import tv.prism.ui.playback.lyricSeekTargetMs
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
                act.resumeStore = tv.prism.playback.ResumeStore(storage)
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
                activity.lyricSongKey = ""
                activity.lyrics = emptyList()
                activity.resetStream(activity.controller)
                ActiveQueue.songs = emptyList()
                ActiveQueue.order = PlaybackOrder()
                ActiveQueue.index = -1
                ActiveQueue.phase = PlaybackPhase.Connecting
                ActiveQueue.source = null
                ActiveQueue.failureDetail = ""
                activity.playing = false
                activity.playerOpen = false
            }
            await("player stream cleared") {
                var cleared = false
                instrumentation.runOnMainSync {
                    val c = activity.controller
                    cleared = c == null || (c.mediaItemCount == 0 && !activity.streamSeekable)
                }
                true.takeIf { cleared }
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
        automation.serviceInfo?.let { info ->
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            automation.serviceInfo = info
        }
        val activeRoot = automation.rootInActiveWindow ?: automation.windows
            ?.asSequence()
            ?.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            ?.sortedByDescending { it.layer }
            ?.mapNotNull { it.root }
            ?.firstOrNull { it.packageName?.toString() == targetContext.packageName }
        val found = mutableListOf<AccessibilityNodeInfo>()
        activeRoot?.let(found::add)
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
        SystemClock.sleep(25)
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

    private suspend fun enterTouchModeInWindow(host: IsolatedHost, reason: String) {
        instrumentation.setInTouchMode(true)
        var tapX = 12f
        var tapY = 240f
        instrumentation.runOnMainSync {
            val decor = host.activity.window.decorView
            tapX = 12f.coerceAtMost((decor.width / 4f).coerceAtLeast(12f))
            tapY = (decor.height * 0.5f).coerceAtLeast(120f)
        }
        val downAt = SystemClock.uptimeMillis()
        injectTouchEvent(downAt, downAt, MotionEvent.ACTION_DOWN, tapX, tapY)
        delay(30)
        val upAt = SystemClock.uptimeMillis()
        injectTouchEvent(downAt, upAt, MotionEvent.ACTION_UP, tapX, tapY)
        await(reason) {
            var inTouch = false
            instrumentation.runOnMainSync { inTouch = host.activity.window.decorView.isInTouchMode }
            true.takeIf { inTouch }
        }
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
        val rotaryCarConfig = Configuration(targetContext.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_TYPE_MASK.inv()) or Configuration.UI_MODE_TYPE_CAR
            touchscreen = Configuration.TOUCHSCREEN_NOTOUCH
            screenWidthDp = 1024
            screenHeightDp = 576
        }
        val rotaryCarProfile = resolveDeviceProfile(targetContext, rotaryCarConfig)
        assertFalse("Rotary Car (UI_MODE_TYPE_CAR) must keep Back buttons (isTv=false)", rotaryCarProfile.isTv)
        assertFalse("Rotary Car without touchscreen must have touchFirst=false", rotaryCarProfile.touchFirst)
        val smartScreenConfig = Configuration(targetContext.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_TYPE_MASK.inv()) or Configuration.UI_MODE_TYPE_TELEVISION
            touchscreen = Configuration.TOUCHSCREEN_NOTOUCH
            screenWidthDp = 960
            screenHeightDp = 540
        }
        val smartScreenProfile = resolveDeviceProfile(targetContext, smartScreenConfig)
        assertTrue("Smart Screen / TV must classify as isTv=true", smartScreenProfile.isTv)
        assertFalse("Smart Screen without touch must classify as touchFirst=false", smartScreenProfile.touchFirst)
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

            // 4) Settings -> About stays restrained when developerMode is off (no display diagnostics / runtime / export),
            //    while Developer Diagnostics renders display profile ("视口" & "密度") and toggling it off does not crash.
            instrumentation.runOnMainSync {
                host.activity.updatePreference("developerMode", "false")
                host.activity.settingsViewModel.open("关于")
                host.activity.page = "plugins"
            }
            await("About repo row") {
                nodes().firstOrNull { it.text?.toString() == "shellvon / prismaura-tv" }
            }
            val aboutTexts = nodes().mapNotNull { it.text?.toString() }
            assertFalse("About should hide display diagnostics when developerMode is off", aboutTexts.any { it.startsWith("显示诊断：") })
            assertFalse("About should hide diagnostics export when developerMode is off", aboutTexts.any { it == "导出诊断报告" })
            assertFalse("About should hide runtime environment card", aboutTexts.any { it == "运行环境" })

            instrumentation.runOnMainSync {
                host.activity.updatePreference("developerMode", "true")
                host.activity.settingsViewModel.open("开发者诊断")
            }
            await("Developer diagnostics page") {
                nodes().firstOrNull { it.text?.toString() == "设备与 WebView 环境" }
            }
            val diagText = await("Developer diagnostics display profile") {
                nodes().firstOrNull { textNode ->
                    val t = textNode.text?.toString().orEmpty()
                    t.contains("视口") && t.contains("密度")
                }?.text?.toString() ?: run {
                    nodes().filter { it.isScrollable }.forEach {
                        it.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                    }
                    null
                }
            }
            assertTrue("Diagnostics should contain 视口: $diagText", diagText.contains("视口"))
            assertTrue("Diagnostics should contain 密度: $diagText", diagText.contains("密度"))

            // Turning developerMode off from Developer Diagnostics must return cleanly to About without crashing.
            val devRow = await("Developer mode disable switch") {
                nodes().filter { it.text?.toString() == "开发者模式" }.firstNotNullOfOrNull { node ->
                    generateSequence(node) { it.parent }.firstOrNull { it.isClickable }
                } ?: run {
                    nodes().filter { it.isScrollable }.forEach {
                        it.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                    }
                    null
                }
            }
            assertTrue(devRow.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            await("Returned to About after disabling developer mode") {
                nodes().firstOrNull { it.text?.toString() == "shellvon / prismaura-tv" }
            }
            assertFalse(host.activity.developerMode)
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
            val brandLeftBeforeHover = Rect().also { label("PrismAura").getBoundsInScreen(it) }.left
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
            val backBounds = Rect().also { backNode.getBoundsInScreen(it) }
            val brandBounds = Rect().also { label("PrismAura").getBoundsInScreen(it) }
            val brandLeftAfterHover = brandBounds.left
            assertEquals(
                "Mounting PlayerQuietBackButton on pointer hover must not shift AuraBrand horizontally",
                brandLeftBeforeHover,
                brandLeftAfterHover,
            )
            assertFalse(
                "PlayerQuietBackButton ($backBounds) must not overlap AuraBrand ($brandBounds)",
                Rect.intersects(backBounds, brandBounds),
            )
            assertTrue(
                "PlayerQuietBackButton right (${backBounds.right}) should stay left of AuraBrand (${brandBounds.left})",
                backBounds.right <= brandBounds.left,
            )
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
        val hostProfile = resolveDeviceProfile(targetContext)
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
            repeat(2) { i ->
                library.toggleFavorite(Song(plugin.id, JSONObject().put("id", "extra$i").put("title", "备用歌曲$i")))
            }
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
            focusLabel("收藏")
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
            enterTouchModeInWindow(host, "window entered touch mode")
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
                true.takeIf { host.activity.hasWindowFocus() && findLabelNode("关闭菜单", focused = false) == null }
            }
            // A TV returns to remote navigation when the parent window regains focus.
            if (hostProfile.isTv) {
                label("触控测试歌单", focused = true)
                enterTouchModeInWindow(host, "touch mode restored for home cards")
            } else {
                label("触控测试歌单")
                assertTrue("Touch device should stay in touch mode", host.activity.window.decorView.isInTouchMode)
                assertTrue(
                    "Card must remain unfocused in touch mode after dismissing action menu",
                    findLabelNode("触控测试歌单", focused = true) == null,
                )
            }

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
            delay(350) // Wait for drawer motion before sampling pointer coordinates.
            val closeTrackMenu = label("关闭菜单")
            assertTrue("Clicking row 更多操作 must not start playback", !host.activity.playing && host.activity.queue.isEmpty())
            val closeTrackBounds = Rect().also { closeTrackMenu.getBoundsInScreen(it) }
            injectMouseClick(closeTrackBounds.exactCenterX(), closeTrackBounds.exactCenterY())
            await("Track menu dismissed") {
                true.takeIf { findLabelNode("关闭菜单", focused = false) == null }
            }
            injectMouseHover(5f, 5f, exit = true)

            // 3) PlayerMenu (bottom-right "更多" in PrismPlayer) directly exposes "添加到歌单" and bottom "移出播放队列" without nested TrackActionsMenu.
            instrumentation.runOnMainSync {
                host.activity.queue = listOf(favSong)
                host.activity.queueIndex = 0
                host.activity.positionMs = 0L
                host.activity.durationMs = 60_000L
                host.activity.playbackPhase = PlaybackPhase.Ready
                host.activity.playing = false
                host.activity.playerOpen = true
            }
            label("播放进度")
            delay(350)
            val playerMoreBounds = Rect().also { label("更多").getBoundsInScreen(it) }
            injectMouseClick(playerMoreBounds.exactCenterX(), playerMoreBounds.exactCenterY())

            val addAction = label("添加到歌单")
            // On shorter screens the management group starts below the drawer viewport.
            if (findLabelNode("移出播放队列", focused = false) == null) {
                val list = generateSequence(addAction) { it.parent }.first { it.isScrollable }
                assertTrue(list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD))
                label("移出播放队列")
                assertTrue(list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD))
            }
            delay(350)
            val addToPlaylistBounds = Rect().also { label("添加到歌单").getBoundsInScreen(it) }
            injectMouseClick(addToPlaylistBounds.exactCenterX(), addToPlaylistBounds.exactCenterY())

            label("新建歌单")
            sendKey(KeyEvent.KEYCODE_BACK)
            await("Playlist picker closed") {
                true.takeIf { findLabelNode("新建歌单", focused = false) == null }
            }
            label("播放进度")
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
            label("专辑")
            label("播放全部", focused = true)
            sendKey(KeyEvent.KEYCODE_BACK)
            label("测试专辑5", focused = true)

            // Local playlists grid (3 columns): row 2 item #5 detail -> Back restores focus onto #5.
            focusLabel("歌单")
            sendKey(KeyEvent.KEYCODE_DPAD_CENTER)
            label("测试歌单1")
            focusLabel("歌单")
            sendKey(KeyEvent.KEYCODE_DPAD_DOWN)
            label("测试歌单1", focused = true)
            sendKey(KeyEvent.KEYCODE_DPAD_RIGHT)
            label("测试歌单2", focused = true)
            sendKey(KeyEvent.KEYCODE_DPAD_DOWN)
            label("测试歌单5", focused = true)

            sendKey(KeyEvent.KEYCODE_DPAD_CENTER)
            if (!resolveDeviceProfile(targetContext).isTv) {
                label("返回歌单")
            } else {
                label("歌单详情")
                assertTrue("TV playlist detail must hide focusable 返回歌单", findLabelNode("返回歌单", focused = false) == null)
            }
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
            enterTouchModeInWindow(host, "enter touch mode before opening player menu")
            instrumentation.runOnMainSync {
                host.activity.queue = listOf(song)
                host.activity.queueIndex = 0
                host.activity.playbackPhase = PlaybackPhase.Ready
                host.activity.playerOpen = true
            }
            delay(280)
            tapRow("更多")
            tapRow("歌词")
            label("纯净歌词")
            val originalHeading = host.activity.hideHeading
            val originalSub = host.activity.subLyrics
            repeat(2) { index ->
                tapRow("纯净歌词")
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
                true.takeIf { host.activity.searchTerm == query && !host.activity.searchBusy }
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
            label("没有找到「空结果」的结果，尝试简短关键词或更换音源。")
            label("清空关键词")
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
            await("keyword field focused") { nodes().firstOrNull { it.className == "android.widget.EditText" && it.isFocused } }
            sendKey(KeyEvent.KEYCODE_DPAD_LEFT)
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
            val hostProfile = resolveDeviceProfile(targetContext)
            fun imeDump(): String = runShell("dumpsys input_method")
            fun isImeShown(): Boolean = imeDump().contains("mInputShown=true")
            fun isImeInsetsVisible(): Boolean {
                var insetsVisible = false
                instrumentation.runOnMainSync {
                    insetsVisible = androidx.core.view.ViewCompat.getRootWindowInsets(host.activity.window.decorView)
                        ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true
                }
                return insetsVisible
            }
            fun isImeReady(): Boolean {
                val dump = imeDump()
                if (!dump.contains("mInputShown=true") ||
                    !dump.contains("mWindowVisible=true") ||
                    !dump.contains("mInputViewStarted=true")
                ) return false
                return !hostProfile.touchFirst || isImeInsetsVisible()
            }
            fun isImeFullyHidden(): Boolean {
                val dump = imeDump()
                if (dump.contains("mInputShown=true") || isImeInsetsVisible()) return false
                if (!hostProfile.touchFirst) return true
                return !dump.contains("mWindowVisible=true") && !dump.contains("mInputViewStarted=true")
            }
            suspend fun hideImeIfShown(reason: String) {
                if (isImeShown()) {
                    sendKey(KeyEvent.KEYCODE_BACK)
                    await(reason, timeout = 6_000) { true.takeIf { isImeFullyHidden() } }
                }
                instrumentation.waitForIdleSync()
                assertEquals("Must remain on search page after hiding IME ($reason)", "search", host.activity.page)
            }

            instrumentation.waitForIdleSync()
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
                true.takeIf { isImeReady() }
            }
            sendKey(KeyEvent.KEYCODE_A)
            await("typed text reflected in EditText", timeout = 4_000) {
                nodes().firstOrNull { it.className == "android.widget.EditText" && it.text?.toString() == "a" }
            }
            sendKey(KeyEvent.KEYCODE_DEL)
            await("EditText cleared back to placeholder", timeout = 4_000) {
                findLabelNode("搜索歌曲、歌手、专辑或歌单", focused = false)
            }
            hideImeIfShown("IME hidden after BACK")

            // 2) Mouse click on Search Input must open system IME.
            val searchBounds = Rect().also { label("搜索歌曲、歌手、专辑或歌单").getBoundsInScreen(it) }
            injectMouseClick(searchBounds.exactCenterX(), searchBounds.exactCenterY())
            await("IME shown after mouse click on Search Input", timeout = 6_000) {
                true.takeIf { isImeReady() }
            }
            hideImeIfShown("IME hidden after mouse BACK")

            // 3) Touch tap on Search Input when UNfocused in touch mode must open system IME.
            enterTouchModeInWindow(host, "entered touch mode for IME test")
            val freshSearchBounds = Rect().also { label("搜索歌曲、歌手、专辑或歌单").getBoundsInScreen(it) }
            injectTouchTap(freshSearchBounds.exactCenterX(), freshSearchBounds.exactCenterY())
            await("IME shown after touch tap on Search Input", timeout = 6_000) {
                true.takeIf { isImeReady() }
            }
            hideImeIfShown("IME hidden after touch BACK")

            // 3b) Re-tapping Search Input while focused / after BACK dismissed IME must re-open IME.
            val tapAgainBounds = Rect().also { label("搜索歌曲、歌手、专辑或歌单").getBoundsInScreen(it) }
            injectTouchTap(tapAgainBounds.exactCenterX(), tapAgainBounds.exactCenterY())
            await("IME re-shown after re-tap on Search Input", timeout = 6_000) {
                true.takeIf { isImeReady() }
            }
            hideImeIfShown("IME hidden after second touch BACK")
            instrumentation.waitForIdleSync()

            // 4) Remote BUTTON_A (car steering wheel / gamepad confirm) must open IME.
            instrumentation.setInTouchMode(false)
            var stillInTouch = false
            instrumentation.runOnMainSync { stillInTouch = host.activity.window.decorView.isInTouchMode }
            if (stillInTouch) {
                sendKey(KeyEvent.KEYCODE_DPAD_RIGHT)
            }
            await("exited touch mode before BUTTON_A") {
                var outOfTouch = false
                instrumentation.runOnMainSync { outOfTouch = !host.activity.window.decorView.isInTouchMode }
                true.takeIf { outOfTouch }
            }
            // Ensure Compose's InputModeManager also observes a post-touch key event before BUTTON_A.
            sendKey(KeyEvent.KEYCODE_DPAD_LEFT)
            instrumentation.waitForIdleSync()
            focusLabel("搜索歌曲、歌手、专辑或歌单")
            sendKey(KeyEvent.KEYCODE_BUTTON_A)
            await("IME shown after BUTTON_A on Search Input", timeout = 6_000) {
                true.takeIf { isImeReady() }
            }
            hideImeIfShown("IME hidden after BUTTON_A BACK")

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
            label("插件 .js 或订阅 .json 地址")
            instrumentation.waitForIdleSync()
            var previousAddrBounds: Rect? = null
            var addrStableSince = SystemClock.uptimeMillis()
            val addrBounds = await("dialog address input touch target settles") {
                val node = findLabelNode("插件 .js 或订阅 .json 地址", focused = false) ?: return@await null
                val current = Rect().also { node.getBoundsInScreen(it) }
                if (current != previousAddrBounds) {
                    previousAddrBounds = current
                    addrStableSince = SystemClock.uptimeMillis()
                }
                current.takeIf { it.width() > 0 && it.height() > 0 && SystemClock.uptimeMillis() - addrStableSince >= 100 }
            }
            injectTouchTap(addrBounds.exactCenterX(), addrBounds.exactCenterY())
            await("IME shown after touch tap inside PrismDialog", timeout = 6_000) {
                true.takeIf { isImeReady() }
            }
        } finally {
            instrumentation.setInTouchMode(false)
            host.close()
        }
    }

    @Test
    fun playerMenuBidirectionalSteppersAndHeaderBackClose() = runBlocking<Unit> {
        lateinit var song: Song
        val host = launchIsolated { plugins, _, _ ->
            val plugin = installPlugin(
                plugins,
                platform = "双向步进音源",
                urlSlug = "menu-stepper-bi",
                source = "module.exports = { platform: '双向步进音源', search() { return { isEnd: true, data: [] }; } };",
            )
            song = Song(
                plugin.id,
                JSONObject().put("id", "bi-step").put("title", "步进器曲目").put("artist", "步进歌手"),
                plugin.displayName,
            )
        }
        suspend fun tapNode(name: String) {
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
                host.activity.lyrics = listOf(
                    tv.prism.lyrics.LyricLine(0L, "步进测试第一句"),
                    tv.prism.lyrics.LyricLine(5_000L, "步进测试第二句"),
                )
                host.activity.lyricStatus = tv.prism.lyrics.LyricStatus.Ready
                host.activity.lyricFontLevel = tv.prism.ui.playback.lyricFontLevels.first()
                host.activity.lyricCalibrationMs = 0L
                host.activity.playerOpen = true
            }
            tapNode("更多")
            // Level 1 exposes icon-only 关闭菜单 (contentDescription only, never visible Text).
            label("关闭菜单")
            assertTrue(nodes().none { it.text?.toString() in setOf("关闭菜单", "返回上一级") })

            tapNode("歌词")
            label("纯净歌词")
            label("返回上一级")
            label("关闭菜单")
            assertTrue(nodes().none { it.text?.toString() in setOf("关闭菜单", "返回上一级") })

            // Stepper arrows step BOTH up AND down via touch without stealing TV focus.
            tapNode("字号 增大")
            await("font stepped up to second level") {
                true.takeIf { host.activity.lyricFontLevel == tv.prism.ui.playback.lyricFontLevels[1] }
            }
            tapNode("字号 减小")
            await("font stepped back down to first level") {
                true.takeIf { host.activity.lyricFontLevel == tv.prism.ui.playback.lyricFontLevels[0] }
            }

            tapNode("时间校准 增大")
            await("calibration stepped up to +100ms") {
                true.takeIf { host.activity.lyricCalibrationMs == 100L }
            }
            tapNode("时间校准 减小")
            await("calibration stepped back to 0ms") {
                true.takeIf { host.activity.lyricCalibrationMs == 0L }
            }
            tapNode("时间校准 减小")
            await("calibration stepped down to -100ms") {
                true.takeIf { host.activity.lyricCalibrationMs == -100L }
            }

            // Icon-only header Back returns to Level 1, and Close dismisses menu cleanly.
            tapNode("返回上一级")
            label("查看歌手")
            tapNode("关闭菜单")
            await("PlayerMenu dismissed by header close button") {
                true.takeIf { findLabelNode("关闭菜单", focused = false) == null && findLabelNode("查看歌手", focused = false) == null }
            }
        } finally {
            host.close()
        }
    }

    @Test
    fun prismActionMenuReplacementScrimDismissesWithLatestCallback() = runBlocking<Unit> {
        lateinit var song: Song
        val host = launchIsolated { plugins, _, _ ->
            val plugin = installPlugin(
                plugins,
                platform = "遮罩闭包音源",
                urlSlug = "scrim-closure",
                source = "module.exports = { platform: '遮罩闭包音源', search() { return { isEnd: true, data: [] }; } };",
            )
            song = Song(
                plugin.id,
                JSONObject().put("id", "scrim-song").put("title", "遮罩曲目").put("artist", "遮罩歌手"),
                plugin.displayName,
            )
        }
        suspend fun tapNode(name: String, matchContains: Boolean = false) {
            instrumentation.waitForIdleSync()
            val node = await("$name node") {
                if (!matchContains) findLabelNode(name, focused = false)
                else nodes().firstOrNull { it.text?.toString()?.contains(name) == true || it.contentDescription?.toString()?.contains(name) == true }
            }
            val b = Rect().also { node.getBoundsInScreen(it) }
            injectTouchTap(b.exactCenterX(), b.exactCenterY())
        }
        try {
            instrumentation.runOnMainSync {
                host.activity.queue = listOf(song)
                host.activity.queueIndex = 0
                host.activity.playbackPhase = PlaybackPhase.Ready
                host.activity.playerOpen = true
            }
            tapNode("接下来播放")
            val closeQueueNode = label("关闭播放列表")
            val halfWidth = targetContext.resources.displayMetrics.widthPixels / 2
            var previousBounds: Rect? = null
            var stableSince = SystemClock.uptimeMillis()
            val queueSongBounds = await("settled 遮罩曲目 inside QueueDialog") {
                val closeBounds = Rect().also { closeQueueNode.getBoundsInScreen(it) }
                val node = nodes().firstOrNull { node ->
                    node.text?.toString() == "遮罩曲目" && (
                        node.windowId == closeQueueNode.windowId &&
                            Rect().also { node.getBoundsInScreen(it) }.let { b ->
                                b.left >= closeBounds.left - 500 || b.left > halfWidth
                            }
                        )
                } ?: return@await null
                val current = Rect().also { node.getBoundsInScreen(it) }
                if (current != previousBounds) {
                    previousBounds = current
                    stableSince = SystemClock.uptimeMillis()
                }
                current.takeIf { it.width() > 0 && it.height() > 0 && SystemClock.uptimeMillis() - stableSince >= 100 }
            }
            injectTouchLongPress(queueSongBounds.exactCenterX(), queueSongBounds.exactCenterY())
            await("menu open: 添加到歌单") { findLabelNode("添加到歌单", focused = false) }
            await("menu open: 移出播放队列") { findLabelNode("移出播放队列", focused = false) }
            await("menu open: 关闭菜单") { findLabelNode("关闭菜单", focused = false) }

            // Enter replacement sheet ("添加到歌单" -> PlaylistPickerPanel), then tap outer scrim.
            tapNode("添加到歌单")
            val pickerHeader = label("新建歌单")
            await("action menu replaced by PlaylistPickerPanel") {
                true.takeIf { findLabelNode("移出播放队列", focused = false) == null }
            }
            instrumentation.waitForIdleSync()
            val pickerBounds = Rect().also { pickerHeader.getBoundsInScreen(it) }
            val scrimX = (pickerBounds.left / 2f).coerceIn(24f, 160f)
            val scrimY = targetContext.resources.displayMetrics.heightPixels / 2f
            injectTouchTap(scrimX, scrimY)

            // Stale pointerInput(Unit) used to call initial back() and dismiss the whole dialog
            // instead of returning from replacement back to the action menu.
            await("after scrim tap 1: 移出播放队列") { findLabelNode("移出播放队列", focused = false) }
            await("after scrim tap 1: 关闭菜单") { findLabelNode("关闭菜单", focused = false) }

            // Second scrim tap while back on main menu dismisses PrismActionMenu completely.
            instrumentation.waitForIdleSync()
            injectTouchTap(scrimX, scrimY)
            await("PrismActionMenu dismissed on second scrim tap") {
                true.takeIf { findLabelNode("关闭菜单", focused = false) == null && findLabelNode("移出播放队列", focused = false) == null }
            }
            label("关闭播放列表")
        } finally {
            host.close()
        }
    }

    @Test
    fun browseDetailAndChartDetailExposeTouchBackWithoutBreakingTvFocus() = runBlocking<Unit> {
        lateinit var plugin: Plugin
        val host = launchIsolated { plugins, _, _ ->
            plugin = installPlugin(
                plugins,
                platform = "详情返回音源",
                urlSlug = "detail-back",
                source = """
                    module.exports = {
                      platform: '详情返回音源',
                      version: '1.0.0',
                      getAlbumInfo(item) {
                        return {
                          isEnd: true,
                          musicList: [{ id: 'alb-s1', title: '详情单曲1', artist: '详情歌手' }]
                        };
                      },
                      getTopLists() {
                        return [{
                          title: '热门',
                          data: [{ id: 'chart-1', title: '详情测试榜' }]
                        }];
                      },
                      getTopListDetail(chart) {
                        return {
                          isEnd: true,
                          musicList: [{ id: 'chart-s1', title: '榜单单曲1', artist: '榜单歌手' }]
                        };
                      }
                    };
                """.trimIndent(),
            )
        }
        val profile = instrumentation.runOnMainSyncAndReturn { resolveDeviceProfile(host.activity) }
        try {
            // 1) BrowseDetail preserves TV default focus on 播放全部 AND exposes clickable 返回 pill.
            instrumentation.runOnMainSync {
                host.activity.page = "discover"
                host.activity.openBrowse(
                    plugin,
                    JSONObject().put("id", "alb-detail-1").put("title", "触控返回专辑"),
                    "album",
                )
            }
            label("触控返回专辑")
            label("详情单曲1")
            if (!profile.touchFirst) {
                label("播放全部", focused = true)
            }
            if (profile.isTv) {
                assertTrue("TV BrowseDetail should not mount unfocusable 返回 pill", findLabelNode("返回", focused = false) == null)
                sendKey(KeyEvent.KEYCODE_BACK)
            } else {
                val browseBackBounds = Rect().also { label("返回").getBoundsInScreen(it) }
                injectTouchTap(browseBackBounds.exactCenterX(), browseBackBounds.exactCenterY())
            }
            await("BrowseDetail closed cleanly") {
                true.takeIf { findLabelNode("触控返回专辑", focused = false) == null }
            }

            // 2) ChartDetail exposes 返回 action in header and exits cleanly on touch.
            instrumentation.runOnMainSync {
                host.activity.page = "discover"
                host.activity.discoverySession.openChart(
                    plugin,
                    JSONObject().put("id", "chart-1").put("title", "详情测试榜"),
                )
            }
            label("详情测试榜")
            if (profile.isTv) {
                assertTrue("TV ChartDetail should not mount focusable 返回", findLabelNode("返回", focused = false) == null)
                sendKey(KeyEvent.KEYCODE_BACK)
            } else {
                val chartBackBounds = Rect().also { label("返回").getBoundsInScreen(it) }
                injectTouchTap(chartBackBounds.exactCenterX(), chartBackBounds.exactCenterY())
            }
            await("ChartDetail closed cleanly") {
                true.takeIf { host.activity.discoverySession.chartSelection == null }
            }
        } finally {
            host.close()
        }
    }

    @Test
    fun shortCarAndNarrowWindowLayoutsHaveNoOverlapOrClipping() = runBlocking<Unit> {
        val origWidth = targetContext.resources.displayMetrics.widthPixels
        val origHeight = targetContext.resources.displayMetrics.heightPixels
        var host: IsolatedHost? = null
        try {
            // Part A: Short 1024x440dp car head-unit player must not overlap top bar or bottom rail.
            runShell("wm density 160")
            runShell("wm size 1024x440")
            await("1024x440 @ 160dpi short car window applied") {
                val dm = targetContext.resources.displayMetrics
                true.takeIf { dm.widthPixels == 1024 && dm.heightPixels == 440 }
            }
            lateinit var carSong: Song
            host = launchIsolated { plugins, library, _ ->
                val plugin = installPlugin(
                    plugins,
                    platform = "车机矮屏音源",
                    urlSlug = "short-car",
                    source = "module.exports = { platform: '车机矮屏音源', search() { return { isEnd: true, data: [] }; } };",
                )
                carSong = Song(
                    plugin.id,
                    JSONObject().put("id", "car-1").put("title", "矮屏车机测试曲").put("artist", "车机歌手"),
                    plugin.displayName,
                )
                library.toggleFavorite(carSong)
            }
            val carHost = host
            instrumentation.runOnMainSync {
                carHost.activity.lyrics = listOf(
                    LyricLine(0L, "第一句歌词校验"),
                    LyricLine(5_000L, "第二句歌词校验"),
                )
                carHost.activity.queue = listOf(carSong)
                carHost.activity.queueIndex = 0
                carHost.activity.durationMs = 120_000L
                carHost.activity.positionMs = 1_000L
                carHost.activity.playbackPhase = PlaybackPhase.Ready
                carHost.activity.playerOpen = true
            }
            val topBounds = Rect().also { label("视图").getBoundsInScreen(it) }
            val titleBounds = Rect().also { label("矮屏车机测试曲").getBoundsInScreen(it) }
            val lyricBounds = Rect().also { label("第一句歌词校验").getBoundsInScreen(it) }
            val railBounds = Rect().also { label("播放进度").getBoundsInScreen(it) }
            assertTrue(
                "Short car player title ($titleBounds) must stay below top bar ($topBounds) and above rail ($railBounds)",
                titleBounds.top >= topBounds.bottom - 2 && titleBounds.bottom <= railBounds.top + 2,
            )
            assertTrue(
                "Short car player lyric ($lyricBounds) must stay below top bar ($topBounds)",
                lyricBounds.top >= topBounds.bottom - 2,
            )
            carHost.close()
            host = null

            // Part B: Narrow 540x960dp window keeps PhoneConnectionDialog & Library Manage actions unclipped.
            runShell("wm size 540x960")
            await("540x960 @ 160dpi narrow window applied") {
                val dm = targetContext.resources.displayMetrics
                true.takeIf { dm.widthPixels == 540 && dm.heightPixels == 960 }
            }
            val narrowHost = launchIsolated { plugins, library, _ ->
                val plugin = installPlugin(
                    plugins,
                    platform = "窄窗测试音源",
                    urlSlug = "narrow-win",
                    source = "module.exports = { platform: '窄窗测试音源', search() { return { isEnd: true, data: [] }; } };",
                )
                library.toggleFavorite(
                    Song(plugin.id, JSONObject().put("id", "nw-1").put("title", "窄窗收藏曲").put("artist", "歌手"), plugin.displayName),
                )
            }
            host = narrowHost
            // Open PhoneConnectionDialog in remote mode and verify switch + action buttons stay on screen.
            val phoneBtn = await("phone remote trigger") {
                nodes().firstOrNull {
                    val desc = it.contentDescription?.toString().orEmpty()
                    val text = it.text?.toString().orEmpty()
                    desc.contains("手机遥控") || desc.contains("聚会点歌") || text == "手机遥控"
                }
            }
            val phoneBtnBounds = Rect().also { phoneBtn.getBoundsInScreen(it) }
            injectTouchTap(phoneBtnBounds.exactCenterX(), phoneBtnBounds.exactCenterY())
            for (expected in listOf("聚会点歌模式", "后台运行", "结束遥控")) {
                val b = Rect().also { label(expected).getBoundsInScreen(it) }
                assertTrue(
                    "PhoneConnectionDialog '$expected' clipped in 540x960: $b",
                    b.width() > 0 && b.height() > 0 && b.left >= 0 && b.right <= 540 && b.top >= 0 && b.bottom <= 960,
                )
            }
            val hideQrBounds = Rect().also { label("后台运行").getBoundsInScreen(it) }
            injectTouchTap(hideQrBounds.exactCenterX(), hideQrBounds.exactCenterY())
            await("PhoneConnectionDialog closed") {
                true.takeIf { findLabelNode("后台运行", focused = false) == null }
            }

            // Switch to Library -> enter Manage Mode -> verify 退出管理 stays strictly inside 540px width.
            instrumentation.runOnMainSync {
                narrowHost.activity.page = "library"
            }
            val manageBounds = Rect().also { label("管理").getBoundsInScreen(it) }
            injectTouchTap(manageBounds.exactCenterX(), manageBounds.exactCenterY())
            val exitManageBounds = Rect().also { label("退出管理").getBoundsInScreen(it) }
            assertTrue(
                "Library Manage '退出管理' clipped in 540x960: $exitManageBounds",
                exitManageBounds.width() > 0 && exitManageBounds.left >= 0 && exitManageBounds.right <= 540,
            )
            narrowHost.close()
            host = null

            // Part C: Compact 540x440 window keeps manual config dialog editable & scrollable above live IME.
            runShell("wm size 540x440")
            await("540x440 @ 160dpi compact window applied") {
                val dm = targetContext.resources.displayMetrics
                true.takeIf { dm.widthPixels == 540 && dm.heightPixels == 440 }
            }
            lateinit var configPlugin: Plugin
            val compactHost = launchIsolated { plugins, _, _ ->
                configPlugin = installPlugin(
                    plugins,
                    platform = "配置测试音源",
                    urlSlug = "manual-ime-cfg",
                    source = "module.exports = { platform: '配置测试音源', userVariables: [{ key: 'cookie', name: '登录 Cookie' }, { key: 'token', name: '令牌' }], search() { return { isEnd: true, data: [] }; } };",
                )
            }
            host = compactHost
            val hostProfile = resolveDeviceProfile(targetContext)
            instrumentation.runOnMainSync {
                compactHost.activity.page = "plugins"
                compactHost.activity.pluginViewModel.configure(configPlugin.id)
            }
            label("手动填写")

            suspend fun swipeTouchUp(x: Float, startY: Float, endY: Float) {
                val downAt = SystemClock.uptimeMillis()
                injectTouchEvent(downAt, downAt, MotionEvent.ACTION_DOWN, x, startY)
                val steps = 8
                for (step in 1..steps) {
                    delay(16)
                    val t = step.toFloat() / steps
                    injectTouchEvent(
                        downAt,
                        SystemClock.uptimeMillis(),
                        MotionEvent.ACTION_MOVE,
                        x,
                        startY + (endY - startY) * t,
                    )
                }
                delay(16)
                injectTouchEvent(downAt, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, endY)
            }

            if (hostProfile.touchFirst) {
                enterTouchModeInWindow(compactHost, "entered touch mode for manual config IME check")
                val manualEntryBounds = Rect().also { label("手动填写").getBoundsInScreen(it) }
                injectTouchTap(manualEntryBounds.exactCenterX(), manualEntryBounds.exactCenterY())
                label("手动配置 · 配置测试音源")
                instrumentation.waitForIdleSync()
                var previousEditBounds: Rect? = null
                var editStableSince = SystemClock.uptimeMillis()
                val editTapBounds = await("manual config first EditText settles") {
                    val node = nodes().firstOrNull { it.className == "android.widget.EditText" } ?: return@await null
                    val current = Rect().also { node.getBoundsInScreen(it) }
                    if (current != previousEditBounds) {
                        previousEditBounds = current
                        editStableSince = SystemClock.uptimeMillis()
                    }
                    current.takeIf { it.width() > 0 && it.height() > 0 && SystemClock.uptimeMillis() - editStableSince >= 100 }
                }
                injectTouchTap(editTapBounds.exactCenterX(), editTapBounds.exactCenterY())

                var imeBottomPx = 0
                await("IME shown for manual config in 540x440", timeout = 6_000) {
                    val dump = runShell("dumpsys input_method")
                    var insetsBottom = 0
                    instrumentation.runOnMainSync {
                        val rootInsets = androidx.core.view.ViewCompat.getRootWindowInsets(
                            compactHost.activity.window.decorView,
                        )
                        if (rootInsets?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true) {
                            insetsBottom = rootInsets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom
                        }
                    }
                    if (dump.contains("mInputShown=true") && dump.contains("mWindowVisible=true") && insetsBottom > 0) {
                        imeBottomPx = insetsBottom
                        true
                    } else null
                }
                val visibleBottom = 440 - imeBottomPx
                instrumentation.waitForIdleSync()
                delay(150)

                val visibleEdit = await("focused EditText visible above IME") {
                    nodes().firstOrNull { it.className == "android.widget.EditText" }
                }
                val visibleEditBounds = Rect().also { visibleEdit.getBoundsInScreen(it) }
                assertTrue(
                    "Focused EditText ($visibleEditBounds) must remain visible above IME (visibleBottom=$visibleBottom)",
                    visibleEditBounds.height() >= 20 &&
                        visibleEditBounds.top >= 0 &&
                        visibleEditBounds.bottom <= visibleBottom + 4,
                )

                fun footerVisibleAboveIme(): Pair<Rect, Rect>? {
                    val saveNode = findLabelNode("保存配置", focused = false) ?: return null
                    val cancelNode = findLabelNode("取消", focused = false) ?: return null
                    val saveB = Rect().also(saveNode::getBoundsInScreen)
                    val cancelB = Rect().also(cancelNode::getBoundsInScreen)
                    val saveOk = saveB.height() >= 20 && saveB.top >= 0 && saveB.bottom <= visibleBottom + 4
                    val cancelOk = cancelB.height() >= 20 && cancelB.top >= 0 && cancelB.bottom <= visibleBottom + 4
                    return if (saveOk && cancelOk) saveB to cancelB else null
                }
                var footerBounds = footerVisibleAboveIme()
                var attempts = 0
                while (footerBounds == null && attempts < 5) {
                    val startY = (visibleBottom - 20f).coerceIn(100f, 400f)
                    val endY = 48f
                    if (startY - endY >= 40f) {
                        swipeTouchUp(270f, startY, endY)
                    }
                    instrumentation.waitForIdleSync()
                    delay(150)
                    footerBounds = footerVisibleAboveIme()
                    attempts++
                }
                assertTrue(
                    "Expected 保存配置 and 取消 visible above IME (visibleBottom=$visibleBottom); visible=${describeVisible()}",
                    footerBounds != null,
                )
                val (saveBounds, _) = footerBounds!!
                injectTouchTap(saveBounds.exactCenterX(), saveBounds.exactCenterY())
                await("manual config dialog closed after tapping 保存配置") {
                    true.takeIf { findLabelNode("保存配置", focused = false) == null }
                }
            } else {
                focusLabel("手动填写")
                sendKey(KeyEvent.KEYCODE_DPAD_CENTER)
                label("手动配置 · 配置测试音源")
                repeat(4) {
                    if (findLabelNode("保存配置", focused = true) == null) {
                        sendKey(KeyEvent.KEYCODE_DPAD_DOWN)
                        instrumentation.waitForIdleSync()
                    }
                }
                val saveBounds = Rect().also { label("保存配置", focused = true).getBoundsInScreen(it) }
                val cancelBounds = Rect().also { label("取消").getBoundsInScreen(it) }
                assertTrue(
                    "TV 540x440 manual config buttons clipped: save=$saveBounds cancel=$cancelBounds",
                    saveBounds.height() >= 20 && saveBounds.top >= 0 && saveBounds.bottom <= 440 &&
                        cancelBounds.height() >= 20 && cancelBounds.top >= 0 && cancelBounds.bottom <= 440,
                )
                sendKey(KeyEvent.KEYCODE_DPAD_LEFT)
                label("取消", focused = true)
                sendKey(KeyEvent.KEYCODE_DPAD_CENTER)
                await("TV manual config dialog closed") {
                    true.takeIf { findLabelNode("保存配置", focused = false) == null }
                }
            }
            compactHost.close()
            host = null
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

    private inline fun <T> android.app.Instrumentation.runOnMainSyncAndReturn(crossinline block: () -> T): T {
        var result: Any? = null
        runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    @Test
    fun autoResumePreferencePersistsBacksUpAndSyncsAcrossTvAndPhone() = runBlocking<Unit> {
        assertFalse(shouldAutoResumeOnLaunch(retryPlayback = false, autoResume = false, mvActive = false, wasPlaying = true))
        assertTrue(shouldAutoResumeOnLaunch(retryPlayback = false, autoResume = true, mvActive = false, wasPlaying = true))
        assertFalse(shouldAutoResumeOnLaunch(retryPlayback = false, autoResume = true, mvActive = false, wasPlaying = false))
        assertFalse(shouldAutoResumeOnLaunch(retryPlayback = false, autoResume = true, mvActive = true, wasPlaying = true))
        assertTrue(shouldAutoResumeOnLaunch(retryPlayback = true, autoResume = false, mvActive = true, wasPlaying = false))

        val host = launchIsolated()
        try {
            assertFalse("Default autoResume must be false", host.activity.autoResume)

            instrumentation.runOnMainSync {
                host.activity.settingsViewModel.open("播放")
                host.activity.page = "plugins"
            }
            label("首选音质")
            focusLabel("首选音质")
            repeat(2) {
                sendKey(KeyEvent.KEYCODE_DPAD_DOWN)
                instrumentation.waitForIdleSync()
            }
            label("启动自动续播", focused = true)
            sendKey(KeyEvent.KEYCODE_DPAD_CENTER)
            await("TV switch enabled autoResume") {
                true.takeIf { host.activity.autoResume }
            }
            assertTrue(
                "auto_resume must be persisted in playback prefs",
                targetContext.getSharedPreferences("playback", MODE_PRIVATE).getBoolean("auto_resume", false),
            )
            sendKey(KeyEvent.KEYCODE_DPAD_LEFT)
            label("播放与搜索", focused = true)

            val snapshot = JSONObject(host.activity.phoneSnapshot("", 0))
            assertTrue("Phone snapshot must expose autoResume=true", snapshot.getBoolean("autoResume"))

            val backup = LibraryBackup.build(host.activity, host.library, host.plugins)
            assertTrue(
                "Backup playback preferences must include auto_resume=true",
                backup.getJSONObject("preferences").getJSONObject("playback").getBoolean("auto_resume"),
            )

            instrumentation.runOnMainSync { host.activity.updatePreference("autoResume", "false") }
            assertFalse(host.activity.autoResume)

            LibraryBackup.apply(host.activity, host.library, host.plugins, backup)
            instrumentation.runOnMainSync { host.activity.reloadBackedState() }
            assertTrue("reloadBackedState must restore autoResume=true", host.activity.autoResume)

            val html = targetContext.assets.open("phone_remote.html").bufferedReader().use { it.readText() }
            assertTrue("phone_remote.html missing autoResume switch", html.contains("""data-preference="autoResume""""))

            // Cold-boot offline autoResume failure must stay in-place on saved song & timestamp without auto-skipping.
            val offlinePlugin = installPlugin(
                host.plugins,
                platform = "离线续播验证音源",
                urlSlug = "offline-autoresume-src",
                source = """
                    module.exports = {
                      platform: '离线续播验证音源',
                      version: '1.0.0',
                      search() { return { isEnd: true, data: [] }; },
                      getMediaSource() { throw new Error('Network unreachable'); }
                    };
                """.trimIndent(),
            )
            val resumeQueue = (0 until 4).map { idx ->
                Song(
                    offlinePlugin.id,
                    JSONObject().put("id", "resume-$idx").put("title", "续播曲$idx").put("artist", "歌手"),
                    offlinePlugin.displayName,
                )
            }
            val isolatedResume = ResumeStore(host.storage)
            instrumentation.runOnMainSync {
                host.activity.resumeStore = isolatedResume
                host.activity.queue = resumeQueue
                host.activity.queueIndex = 0
                host.activity.positionMs = 135_000L
                host.activity.autoResume = true
                host.activity.resumePending = 135_000L
                host.activity.resumePendingWasPlaying = true
                host.activity.connect()
            }
            await("Offline launch autoResume settles to Failed without cascading", timeout = 12_000) {
                true.takeIf { host.activity.playbackPhase == PlaybackPhase.Failed }
            }
            assertEquals("Offline launch autoResume must keep saved queueIndex", 0, host.activity.queueIndex)
            assertEquals("Offline launch autoResume must keep saved positionMs", 135_000L, host.activity.positionMs)
            instrumentation.runOnMainSync { host.activity.saveResume() }
            val persisted = await("ResumeStore written") { isolatedResume.read() }
            assertEquals("Persisted queueIndex must remain 0", 0, persisted.index)
            assertEquals("Persisted position must remain 135000ms", 135_000L, persisted.position)
            assertFalse(persisted.wasPlaying)
        } finally {
            instrumentation.setInTouchMode(false)
            host.close()
        }
    }

    @Test
    fun playerLyricsScrollAndTapToSeekInStandardAndImmersionWithoutTvFocusImpact() = runBlocking<Unit> {
        assertEquals(45_500L, lyricSeekTargetMs(45_000L, 500L, 180_000L))
        assertEquals(0L, lyricSeekTargetMs(100L, -500L, 180_000L))
        assertEquals(180_000L, lyricSeekTargetMs(179_800L, 500L, 180_000L))
        val bgLyrics = listOf(
            LyricLine(timeMs = 1_000L, text = "主唱1"),
            LyricLine(timeMs = 3_000L, text = "和声", isBackground = true),
            LyricLine(timeMs = 5_000L, text = "主唱2"),
            LyricLine(timeMs = 9_000L, text = "主唱3"),
        )
        val bgCues = tv.prism.lyrics.lyricCues(bgLyrics)
        assertTrue(tv.prism.ui.playback.isSequentialLyricAdvance(bgCues, bgLyrics, 0, 2))
        assertFalse(tv.prism.ui.playback.isSequentialLyricAdvance(bgCues, bgLyrics, 0, 3))
        // Un-ended background vocals inside an instrumental interval must never produce out-of-order Gaps.
        val gapBgLyrics = listOf(
            LyricLine(timeMs = 1_000L, text = "主唱1", endMs = 4_000L),
            LyricLine(timeMs = 6_000L, text = "和声", isBackground = true),
            LyricLine(timeMs = 10_000L, text = "主唱2", endMs = 13_000L),
        )
        val gapBgCues = tv.prism.lyrics.lyricCues(gapBgLyrics)
        assertEquals(gapBgCues.map { it.timeMs }.sorted(), gapBgCues.map { it.timeMs })
        val plainBgLyrics = listOf(
            LyricLine(timeMs = 1_000L, text = "主唱1"),
            LyricLine(timeMs = 18_000L, text = "和声", isBackground = true),
            LyricLine(timeMs = 20_000L, text = "主唱2"),
        )
        val plainBgCues = tv.prism.lyrics.lyricCues(plainBgLyrics)
        assertEquals(plainBgCues.map { it.timeMs }.sorted(), plainBgCues.map { it.timeMs })

        lateinit var testSong: Song
        val timedLyrics = (0 until 45).map { idx ->
            LyricLine(
                timeMs = idx * 8_000L,
                text = "歌词第 %02d 句".format(idx + 1),
            )
        }
        val host = launchIsolated { plugins, _, _ ->
            val plugin = installPlugin(
                plugins,
                platform = "歌词直达测试音源",
                urlSlug = "lyric-seek-src",
                source = """
                    module.exports = {
                      platform: '歌词直达测试音源',
                      version: '1.0.0',
                      search() { return { isEnd: true, data: [] }; }
                    };
                """.trimIndent(),
            )
            testSong = Song(
                plugin.id,
                JSONObject().put("id", "lyric-seek-1").put("title", "可滑歌词曲").put("artist", "测试歌手"),
                plugin.displayName,
            )
        }
        try {
            instrumentation.runOnMainSync {
                host.activity.lyricJob?.cancel()
                host.activity.lyricToken++
                host.activity.queue = listOf(testSong)
                host.activity.queueIndex = 0
                host.activity.lyrics = timedLyrics
                host.activity.lyricStatus = LyricStatus.Ready
                host.activity.lyricCalibrationMs = 500L
                host.activity.streamSeekable = true
                host.activity.durationMs = 180_000L
                host.activity.positionMs = 500L
                host.activity.playbackPhase = PlaybackPhase.Ready
                host.activity.playing = false
                host.activity.playerOpen = true
            }

            label("播放进度", focused = true)
            val firstLyric = label("歌词第 01 句")
            val lyricNodes = nodes().filter { it.text?.toString()?.startsWith("歌词第 ") == true }
            assertTrue("Expected visible lyric rows", lyricNodes.isNotEmpty())
            lyricNodes.forEach { lyricNode ->
                assertFalse("Lyric row must NOT be focusable: ${lyricNode.text}", lyricNode.isFocusable)
                val focusAncestor = generateSequence(lyricNode.parent) { it.parent }.firstOrNull {
                    it.isFocusable && (it.text == null && it.contentDescription == null)
                }
                val ancBounds = focusAncestor?.let { Rect().also(it::getBoundsInScreen) }
                val lineBounds = Rect().also(lyricNode::getBoundsInScreen)
                assertFalse(
                    "Lyric row should not be wrapped in its own focusable row node",
                    ancBounds != null && ancBounds.height() <= lineBounds.height() * 3,
                )
            }

            // D-Pad focus stays strictly on player controls, never entering lyrics.
            sendKey(KeyEvent.KEYCODE_DPAD_UP)
            label("视图", focused = true)
            sendKey(KeyEvent.KEYCODE_DPAD_RIGHT)
            label("更多", focused = true)
            sendKey(KeyEvent.KEYCODE_DPAD_DOWN)
            label("播放进度", focused = true)

            // 1) Standard mode: tap a non-active visible lyric line -> seeks with calibration (+500ms).
            var line4Bounds = Rect().also { label("歌词第 04 句").getBoundsInScreen(it) }
            delay(150)
            line4Bounds = Rect().also { label("歌词第 04 句").getBoundsInScreen(it) }
            injectTouchTap(line4Bounds.exactCenterX(), line4Bounds.exactCenterY())
            await("Standard tap line 04 seeks to 24500ms") {
                true.takeIf { host.activity.positionMs == 24_500L }
            }

            // 1b) Standard mode 1080p@320dpi (960x540dp): tapping upper half of right-side seek rail
            //     must seek the progress rail rather than being intercepted by the bottom lyric row.
            delay(300)
            val railBounds = Rect().also { label("播放进度").getBoundsInScreen(it) }
            val rightRailX = railBounds.left + railBounds.width() * 0.78f
            val upperRailY = railBounds.exactCenterY() - 12f
            val tapAt = SystemClock.uptimeMillis()
            injectTouchEvent(tapAt, tapAt, MotionEvent.ACTION_DOWN, rightRailX, upperRailY)
            delay(25)
            injectTouchEvent(tapAt, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, rightRailX, upperRailY)
            await("Right-half upper progress rail tap seeks to ~78% (~140s), not lyric row") {
                true.takeIf { host.activity.positionMs in 130_000L..150_000L }
            }
            instrumentation.runOnMainSync { host.activity.positionMs = 24_500L }
            delay(250)

            // 2) Standard mode: wait until line 04 centers with adjacent lines visible, swipe up smoothly within
            //    the lyric list bounds to enter manual browse and reveal later lines (>= 08), then tap to seek.
            val topVisibleBounds = Rect().also { label("歌词第 03 句").getBoundsInScreen(it) }
            val bottomVisibleBounds = Rect().also { label("歌词第 05 句").getBoundsInScreen(it) }
            val dragX = bottomVisibleBounds.exactCenterX()
            val startY = bottomVisibleBounds.exactCenterY()
            val endY = topVisibleBounds.top.toFloat().coerceAtLeast(100f)
            repeat(2) {
                val downAt = SystemClock.uptimeMillis()
                injectTouchEvent(downAt, downAt, MotionEvent.ACTION_DOWN, dragX, startY)
                for (step in 1..10) {
                    delay(18)
                    val t = step / 10f
                    injectTouchEvent(downAt, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, dragX, startY + (endY - startY) * t)
                }
                delay(18)
                injectTouchEvent(downAt, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, dragX, endY)
                instrumentation.waitForIdleSync()
                delay(120)
            }

            label("轻点歌词直达")
            val laterNode = await("scrolled to reveal later lyric line (>= 08)") {
                val candidates = nodes().filter { node ->
                    val txt = node.text?.toString() ?: return@filter false
                    if (!txt.startsWith("歌词第 ")) return@filter false
                    val num = txt.removePrefix("歌词第 ").removeSuffix(" 句").toIntOrNull() ?: return@filter false
                    num >= 8
                }
                val unclipped = candidates.filter { node ->
                    val b = Rect().also { node.getBoundsInScreen(it) }
                    b.top >= topVisibleBounds.top && b.bottom <= bottomVisibleBounds.bottom
                }
                (if (unclipped.isNotEmpty()) unclipped else candidates).let { list ->
                    list.getOrNull(list.size / 2)
                }
            }
            val laterNum = laterNode.text.toString().removePrefix("歌词第 ").removeSuffix(" 句").toInt()
            val laterTargetMs = lyricSeekTargetMs(timedLyrics[laterNum - 1].timeMs, 500L, 180_000L)
            // Wait for fling inertia to finish so the tap seeks instead of only catching the fling.
            var stableBounds = Rect()
            var settled = false
            val flingDeadline = SystemClock.uptimeMillis() + 900L
            while (SystemClock.uptimeMillis() < flingDeadline) {
                val current = nodes().firstOrNull { it.text?.toString() == "歌词第 %02d 句".format(laterNum) }
                    ?.let { Rect().also(it::getBoundsInScreen) }
                if (current != null && current == stableBounds) {
                    settled = true
                    break
                }
                if (current != null) stableBounds = current
                delay(120)
            }
            val laterBounds = if (settled) stableBounds else Rect().also { laterNode.getBoundsInScreen(it) }
            injectTouchTap(laterBounds.exactCenterX(), laterBounds.exactCenterY())
            await("Standard scrolled tap line $laterNum seeks to $laterTargetMs") {
                true.takeIf { host.activity.positionMs == laterTargetMs }
            }

            // 2b) External progress-rail seek during manual browse immediately exits "轻点歌词直达"
            //     instead of stalling for the 3.5s auto-snap timeout.
            repeat(2) {
                val downAt = SystemClock.uptimeMillis()
                injectTouchEvent(downAt, downAt, MotionEvent.ACTION_DOWN, dragX, startY)
                for (step in 1..8) {
                    delay(16)
                    val t = step / 8f
                    injectTouchEvent(downAt, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, dragX, startY + (endY - startY) * t)
                }
                delay(16)
                injectTouchEvent(downAt, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, dragX, endY)
                instrumentation.waitForIdleSync()
                delay(80)
            }
            label("轻点歌词直达")
            val quickRailX = railBounds.left + railBounds.width() * 0.15f
            injectTouchTap(quickRailX, upperRailY)
            await("External rail seek exits manual browse promptly (< 1.5s)", timeout = 1_500) {
                true.takeIf {
                    host.activity.positionMs in 15_000L..40_000L &&
                        findLabelNode("轻点歌词直达", focused = false) == null
                }
            }

            // 2c) Phone-remote / external seekPlayback() during manual browse also exits promptly.
            repeat(2) {
                val downAt = SystemClock.uptimeMillis()
                injectTouchEvent(downAt, downAt, MotionEvent.ACTION_DOWN, dragX, startY)
                for (step in 1..8) {
                    delay(16)
                    val t = step / 8f
                    injectTouchEvent(downAt, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, dragX, startY + (endY - startY) * t)
                }
                delay(16)
                injectTouchEvent(downAt, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, dragX, endY)
                instrumentation.waitForIdleSync()
                delay(80)
            }
            label("轻点歌词直达")
            instrumentation.runOnMainSync { host.activity.seekPlayback(24_500L) }
            await("Phone-remote seekPlayback exits manual browse promptly (< 1.5s)", timeout = 1_500) {
                true.takeIf {
                    host.activity.positionMs == 24_500L &&
                        findLabelNode("轻点歌词直达", focused = false) == null
                }
            }

            // 3) Immersion mode: D-Pad focus never hits lyrics; hidden-chrome active-line tap wakes chrome
            //    without rewinding; tapping another lyric line seeks cleanly with calibration.
            val viewsBounds = Rect().also { label("视图").getBoundsInScreen(it) }
            injectTouchTap(viewsBounds.exactCenterX(), viewsBounds.exactCenterY())
            val immersionBtnBounds = Rect().also { label("沉浸歌词").getBoundsInScreen(it) }
            injectTouchTap(immersionBtnBounds.exactCenterX(), immersionBtnBounds.exactCenterY())
            await("entered Immersion mode") {
                true.takeIf { findLabelNode("正在聆听", focused = false) == null }
            }
            fun hasImmersionHint(): Boolean = nodes().any {
                val txt = it.text?.toString().orEmpty()
                txt.contains("退出沉浸") || txt.contains("调进度")
            }
            await("Immersion bottom hint shown") { true.takeIf { hasImmersionHint() } }

            instrumentation.setInTouchMode(false)
            sendKey(KeyEvent.KEYCODE_DPAD_UP)
            delay(100)
            assertTrue("D-Pad in Immersion must never focus any lyric line", nodes().none { it.isFocused && it.text?.toString()?.startsWith("歌词第 ") == true })

            // Position mid-way through line 04 (24s..32s -> 28_500ms => lyricPos 28_000ms, active = line 04).
            instrumentation.runOnMainSync {
                host.activity.positionMs = 28_500L
                host.activity.playing = true
            }
            val activeImmersionNode = label("歌词第 04 句")
            assertFalse("Immersion lyric row must NOT be focusable", activeImmersionNode.isFocusable)

            // Hover pointer on line 05 while chrome is visible -> shows "跳至 0:32" pill;
            // leaving pointer stationary until chrome auto-hides must also dismiss the hover pill.
            val hoverLine5Bounds = Rect().also { label("歌词第 05 句").getBoundsInScreen(it) }
            injectMouseHover(hoverLine5Bounds.exactCenterX(), hoverLine5Bounds.exactCenterY(), enter = true)
            label("跳至 0:32")

            await("Immersion bottom chrome auto-hides", timeout = 15_000) {
                true.takeIf { !hasImmersionHint() }
            }
            assertTrue(
                "Parked hover pill must hide together with chrome in watching mode",
                nodes().none { it.text?.toString()?.startsWith("跳至 ") == true },
            )
            injectMouseHover(4f, 4f, exit = true)

            // Tap adjacent non-active line 05 while barVisible == false and not browsing:
            // must wake chrome safely WITHOUT accidentally jumping playback!
            val hiddenLine5Bounds = Rect().also { label("歌词第 05 句").getBoundsInScreen(it) }
            injectTouchTap(hiddenLine5Bounds.exactCenterX(), hiddenLine5Bounds.exactCenterY())
            await("Immersion bottom chrome wakes on single tap without jumping") {
                true.takeIf { hasImmersionHint() }
            }
            assertEquals("Hidden-chrome single tap without scrolling must wake without seeking", 28_500L, host.activity.positionMs)

            // Tap line 05 now that Immersion chrome is visible: must seek to 32_000L + 500L = 32_500L.
            val line5Bounds = Rect().also { label("歌词第 05 句").getBoundsInScreen(it) }
            injectTouchTap(line5Bounds.exactCenterX(), line5Bounds.exactCenterY())
            await("Immersion tap line 05 seeks to 32500ms") {
                true.takeIf { host.activity.positionMs == 32_500L }
            }

            // Continuous lyric scrolling past 10s idleTimeout must keep visible chrome alive under finger.
            var centerX = 960f
            var centerY = 540f
            instrumentation.runOnMainSync {
                val decor = host.activity.window.decorView
                if (decor.width > 0 && decor.height > 0) {
                    centerX = decor.width * 0.5f
                    centerY = decor.height * 0.5f
                }
            }
            repeat(4) { idx ->
                delay(2_600)
                val downAt = SystemClock.uptimeMillis()
                val dir = if (idx % 2 == 0) -1 else 1
                injectTouchEvent(downAt, downAt, MotionEvent.ACTION_DOWN, centerX, centerY)
                for (s in 1..6) {
                    delay(16)
                    injectTouchEvent(downAt, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, centerX, centerY + dir * s * 24f)
                }
                delay(16)
                injectTouchEvent(downAt, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, centerX, centerY + dir * 144f)
            }
            delay(800)
            assertTrue("Visible chrome must remain alive while user actively scrolls lyrics", hasImmersionHint())

            // Fast inertial fling + immediate tap-to-stop must catch the coasting list without mis-seeking.
            // Use async event timestamps (40ms total for 600px => ~15,000px/s) so VelocityTracker triggers a real long coasting fling.
            val flingStartY = (centerY + 260f).coerceAtMost(centerY * 1.85f)
            val flingTravel = (flingStartY - 60f).coerceAtLeast(240f)
            val flingStep = flingTravel / 9f
            val flingDown = SystemClock.uptimeMillis()
            fun injectFastTouch(eventTime: Long, action: Int, y: Float) {
                val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
                val coords = arrayOf(MotionEvent.PointerCoords().apply {
                    this.x = centerX; this.y = y
                    pressure = if (action == MotionEvent.ACTION_UP) 0f else 1f; size = 1f
                })
                val ev = MotionEvent.obtain(flingDown, eventTime, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
                try { instrumentation.uiAutomation.injectInputEvent(ev, false) } finally { ev.recycle() }
            }
            injectFastTouch(flingDown, MotionEvent.ACTION_DOWN, flingStartY)
            for (s in 1..8) {
                injectFastTouch(flingDown + s * 5L, MotionEvent.ACTION_MOVE, flingStartY - s * flingStep)
            }
            injectFastTouch(flingDown + 45L, MotionEvent.ACTION_UP, flingStartY - flingTravel)
            delay(50)
            val catchDown = SystemClock.uptimeMillis()
            injectTouchEvent(catchDown, catchDown, MotionEvent.ACTION_DOWN, centerX, centerY)
            delay(20)
            injectTouchEvent(catchDown, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, centerX, centerY)
            delay(200)
            assertEquals("Tap-to-stop during inertial lyric fling must not mis-seek", 32_500L, host.activity.positionMs)
            assertEquals(firstLyric.isFocusable, false)

            // 4) Immersion bottom hint must not advertise lyric seeking when lyrics are absent.
            assertEquals(
                "滑动或点按歌词跳转 · 左上角退出沉浸",
                immersionBottomHint(barMessage = "", touchFirst = true, canSeek = true, hasLyrics = true, paused = false),
            )
            val noLyricHint = immersionBottomHint(barMessage = "", touchFirst = true, canSeek = true, hasLyrics = false, paused = false)
            assertFalse("Touch Immersion hint without lyrics must not mention lyric seek: $noLyricHint", noLyricHint.contains("歌词"))
            assertTrue("Touch Immersion hint without lyrics should mention progress rail seek: $noLyricHint", noLyricHint.contains("进度条"))
            assertEquals(
                "轻点唤醒 · 左上角退出沉浸",
                immersionBottomHint(barMessage = "", touchFirst = true, canSeek = false, hasLyrics = false, paused = false),
            )
            instrumentation.runOnMainSync {
                host.activity.lyrics = emptyList()
                host.activity.lyricStatus = LyricStatus.Empty("纯音乐 · 暂无歌词")
            }
            label("纯音乐 · 暂无歌词")
            assertTrue(
                "Immersion without lyrics must never show lyric seek hint",
                nodes().none { it.text?.toString().orEmpty().contains("歌词跳转") },
            )
        } finally {
            instrumentation.setInTouchMode(false)
            host.close()
        }
    }

    @Test
    fun tvSearchFailureShowsRetryAndDurationColumnIsConditional() = runBlocking<Unit> {
        val host = launchIsolated()
        try {
            val songWithDuration = Song(
                "plugin-a",
                JSONObject().put("id", "s1").put("title", "Hello").put("artist", "Adele").put("album", "25").put("duration", 295),
                "音源A",
            )
            val ringtone = Song(
                "plugin-a",
                JSONObject().put("id", "s2").put("title", "Hello (铃声)").put("artist", "Adele").put("duration", 53),
                "音源A",
            )
            val songNoDuration = Song(
                "plugin-b",
                JSONObject().put("id", "s3").put("title", "无时长曲目").put("artist", "歌手B"),
                "音源B",
            )
            // Scope time labels to their track so neither the clock nor another row can match.
            val time = Regex("""(?:\d+|--):(?:\d{2}|--)""")
            suspend fun durations(song: Song): List<String> {
                val row = generateSequence(label(song.title)) { it.parent }.first { it.isClickable }
                return nodes().mapNotNull { node ->
                    node.text?.toString()?.takeIf { time.matches(it) && generateSequence(node) { it.parent }.contains(row) }
                }
            }

            // 1) Wide results display zero-padded durations directly in the track rows.
            instrumentation.runOnMainSync {
                host.activity.page = "search"
                host.activity.searchViewModel.setType("music")
                host.activity.searchViewModel.setTerm("Hel")
                host.activity.searchViewModel.setPage(
                    tv.prism.catalog.SearchResultsPage(songs = listOf(songWithDuration, ringtone)),
                )
            }
            assertEquals(listOf("04:55"), durations(songWithDuration))
            assertEquals(listOf("00:53"), durations(ringtone))

            // 2) A missing duration leaves no time or placeholder on the row.
            instrumentation.runOnMainSync {
                host.activity.searchViewModel.setTerm("无时长")
                host.activity.searchViewModel.setPage(
                    tv.prism.catalog.SearchResultsPage(songs = listOf(songNoDuration)),
                )
            }
            assertEquals(emptyList<String>(), durations(songNoDuration))

            // 3) A failed search keeps the keyword and offers retry.
            instrumentation.runOnMainSync {
                host.activity.searchViewModel.setTerm("断网测试")
                host.activity.searchViewModel.setPage(
                    tv.prism.catalog.SearchResultsPage(songs = emptyList(), failureSummary = "音源A（请求超时）"),
                )
            }
            label("音源搜索异常，暂时未能获取结果。")
            label("重试搜索")
            assertTrue(
                "Failed empty search must not suggest changing keywords as primary CTA",
                findLabelNode("清空关键词", focused = false) == null,
            )

            // 4) An ordinary empty result offers to clear the keyword.
            instrumentation.runOnMainSync {
                host.activity.searchViewModel.setPage(
                    tv.prism.catalog.SearchResultsPage(songs = emptyList(), failureSummary = ""),
                )
            }
            label("清空关键词")
            assertTrue(findLabelNode("重试搜索", focused = false) == null)
        } finally {
            host.close()
        }
    }

    @Test
    fun largeFontScaleKeepsDetailHeroActionsUnclipped() = runBlocking<Unit> {
        val host = launchIsolated()
        try {
            instrumentation.runOnMainSync {
                host.activity.setContent {
                    val base = LocalDensity.current
                    CompositionLocalProvider(
                        LocalDensity provides Density(base.density, fontScale = 1.3f),
                        LocalDeviceProfile provides DeviceProfile(isTv = false, touchFirst = true),
                    ) {
                        Box(Modifier.width(760.dp)) {
                            tv.prism.ui.widgets.PrismDetailHero(
                                title = "大字号测试专辑名称可能会比较长",
                                eyebrow = "ALBUM / 专辑",
                                meta = "测试歌手 · 2026-01-01 · 发行方",
                                description = "这是一段用于验证在 1.3 倍系统字体缩放下，三行简介文本下方操作按钮不会被固定高度裁切掉的描述文字。",
                                artwork = "",
                                onBack = {},
                            ) {
                                tv.prism.ui.widgets.PrismAction("播放全部", {}, primary = true, icon = "play")
                                tv.prism.ui.widgets.PrismAction("随机播放", {}, icon = "shuffle")
                                tv.prism.ui.widgets.PrismAction("收藏", {}, icon = "heart")
                            }
                        }
                    }
                }
            }
            val titleBounds = Rect().also { label("大字号测试专辑名称可能会比较长").getBoundsInScreen(it) }
            val playBounds = Rect().also { label("播放全部").getBoundsInScreen(it) }
            val favBounds = Rect().also { label("收藏").getBoundsInScreen(it) }
            assertTrue("Actions under 1.3x fontScale must stay below title without clipping: $playBounds", playBounds.top >= titleBounds.bottom && playBounds.height() > 20)
            assertTrue("Trailing action under 1.3x fontScale must remain visible: $favBounds", favBounds.height() > 20)
        } finally {
            host.close()
        }
    }

    @Test
    fun settingsDiscoveryChartChoiceDoesNotJumpBackToAppearanceOnPointerClick() = runBlocking<Unit> {
        val host = launchIsolated { plugins, _, _ ->
            installPlugin(
                plugins,
                platform = "榜单源一",
                urlSlug = "chart-src-1",
                source = """
                    module.exports = {
                      platform: '榜单源一',
                      version: '1.0.0',
                      getTopLists() { return []; },
                      getTopListDetail() { return { musicList: [] }; }
                    };
                """.trimIndent(),
            )
            installPlugin(
                plugins,
                platform = "榜单源二",
                urlSlug = "chart-src-2",
                source = """
                    module.exports = {
                      platform: '榜单源二',
                      version: '1.0.0',
                      getTopLists() { return []; },
                      getTopListDetail() { return { musicList: [] }; }
                    };
                """.trimIndent(),
            )
        }
        try {
            instrumentation.setInTouchMode(true)
            instrumentation.runOnMainSync {
                host.activity.settingsViewModel.open("推荐")
                host.activity.page = "plugins"
            }
            val chartNode = label("排行榜")
            val chartBounds = Rect().also { chartNode.getBoundsInScreen(it) }
            // Clicking with a pointer after touch mode must open the chart ChoicePopup instead of
            // letting fallback focus on the first rail item ("外观") switch away from "推荐".
            injectMouseClick(chartBounds.exactCenterX(), chartBounds.exactCenterY())
            val optionTwo = label("榜单源二")
            assertEquals("推荐", host.activity.settingsViewModel.state.value.section)
            val optBounds = Rect().also { optionTwo.getBoundsInScreen(it) }
            injectMouseClick(optBounds.exactCenterX(), optBounds.exactCenterY())
            await("Chart preference updated without leaving 推荐") {
                if (host.activity.settingsViewModel.state.value.section == "推荐" &&
                    nodes().any { it.text?.toString() == "榜单源二" } &&
                    nodes().any { it.text?.toString() == "内容来源" }
                ) true else null
            }
            assertEquals("推荐", host.activity.settingsViewModel.state.value.section)
        } finally {
            instrumentation.setInTouchMode(false)
            host.close()
        }
    }

    @Test
    fun libraryRecentManageFocusesFirstTrackAndHeaderCheckboxTogglesAll() = runBlocking<Unit> {
        val host = launchIsolated { _, library, _ ->
            library.record(
                Song(
                    "demo-src",
                    JSONObject().put("id", "rec-1").put("title", "最近测试曲目一").put("artist", "歌手甲"),
                    "测试音源",
                ),
            )
            library.record(
                Song(
                    "demo-src",
                    JSONObject().put("id", "rec-2").put("title", "最近测试曲目二").put("artist", "歌手乙"),
                    "测试音源",
                ),
            )
        }
        try {
            instrumentation.setInTouchMode(false)
            instrumentation.runOnMainSync {
                host.activity.libraryViewModel.open("recent", autoFocus = false)
                host.activity.page = "library"
            }
            val manageBtn = await("管理 button") {
                nodes().firstOrNull { it.text?.toString() == "管理" }?.let { node ->
                    generateSequence(node) { it.parent }.firstOrNull { it.isClickable }
                }
            }
            assertTrue(manageBtn.performAction(AccessibilityNodeInfo.ACTION_FOCUS))
            sendKey(KeyEvent.KEYCODE_DPAD_CENTER)
            // Must stay on "recent" in manage mode (never fall back to "歌曲" tab) and focus the first row.
            await("Focused first recent track in manage mode") {
                val state = host.activity.libraryViewModel.state.value
                if (state.list == "recent" && state.managing) {
                    findLabelNode("最近测试曲目二", focused = true)
                } else null
            }
            // Pressing Up from first row focuses the interactive select-all checkbox left of 标题.
            sendKey(KeyEvent.KEYCODE_DPAD_UP)
            await("Focused header select-all checkbox") {
                nodes().firstOrNull {
                    it.contentDescription?.toString() == "全选" &&
                        generateSequence(it) { p -> p.parent }.any { p -> p.isFocused }
                }
            }
            sendKey(KeyEvent.KEYCODE_DPAD_CENTER)
            await("All recent tracks selected via header checkbox") {
                if (host.activity.libraryViewModel.state.value.selected.size == 2 &&
                    nodes().any { it.contentDescription?.toString() == "取消全选" }
                ) true else null
            }
            sendKey(KeyEvent.KEYCODE_DPAD_CENTER)
            await("All recent tracks cleared via header checkbox") {
                if (host.activity.libraryViewModel.state.value.selected.isEmpty() &&
                    nodes().any { it.contentDescription?.toString() == "全选" }
                ) true else null
            }
        } finally {
            host.close()
        }
    }
}
