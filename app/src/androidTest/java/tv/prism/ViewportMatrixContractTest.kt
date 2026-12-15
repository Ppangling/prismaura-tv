package tv.prism

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Context.MODE_PRIVATE
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.tv.material3.Text
import java.io.File
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tv.prism.catalog.SearchResultsPage
import tv.prism.library.MusicLibrary
import tv.prism.library.Song
import tv.prism.lyrics.LyricLine
import tv.prism.lyrics.LyricStatus
import tv.prism.playback.ActiveQueue
import tv.prism.playback.PlaybackOrder
import tv.prism.playback.PlaybackPhase
import tv.prism.playback.ResumeStore
import tv.prism.sources.AccountEntitlement
import tv.prism.sources.AccountEntitlementStatus
import tv.prism.sources.AccountProfile
import tv.prism.sources.AccountStatus
import tv.prism.sources.PluginAccountInfo
import tv.prism.sources.PluginClient
import tv.prism.sources.Plugins
import tv.prism.sources.cachedAccountInfo
import tv.prism.ui.DeviceProfile
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismDensity
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.PrismApp
import tv.prism.ui.PrismShellChromeMode
import tv.prism.ui.PrismSupportTier
import tv.prism.ui.computePrismViewport
import tv.prism.ui.playback.AmbientGallery
import tv.prism.ui.playback.Immersion
import tv.prism.ui.playback.lyricSizes
import tv.prism.ui.settings.PluginAccountCard
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismInteractiveSurface
import tv.prism.ui.widgets.PrismPillChip
import tv.prism.ui.widgets.PrismPrimaryFirstRow
import tv.prism.ui.widgets.PrismUnderlineTab
import tv.prism.ui.widgets.prismColors

/**
 * Multi-Viewport Contract Gate enforcing [docs/UI_SPEC.md] across all 6 canonical L1 + L2 viewports:
 * 1. `960x540 @ 1.0x` (TV Standard — L1, TopRail, D-pad/Remote)
 * 2. `1024x540 @ 1.0x` (Full-Screen 16:9 / 16:10 Car Head-Unit — L1, TopRail, Touch + Rotary)
 * 3. `360x640 @ 1.0x` (Mainstream Portrait Phone — L1, HandsetBottomDock, Touch)
 * 4. `540x300 @ 1.0x` (Car 1/2 Split-Screen — L2, TopRail, Short Height, Touch + Rotary)
 * 5. `960x300 @ 1.0x` (8:3 Ultra-Wide Strip Car — L2, TopRail, Short Height, Touch + Rotary)
 * 6. `320x480 @ 1.25x` (Small Phone + Large Font — L2, HandsetBottomDock, Ultra-Narrow + 1.25x)
 */
@RunWith(AndroidJUnit4::class)
class ViewportMatrixContractTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val targetContext get() = instrumentation.targetContext

    private data class CanonicalViewportSpec(
        val id: String,
        val width: Dp,
        val height: Dp,
        val fontScale: Float,
        val expectedTier: PrismSupportTier,
        val expectedChrome: PrismShellChromeMode,
        val profile: DeviceProfile,
        val touchMode: Boolean,
    )

    private val canonicalSpecs = listOf(
        CanonicalViewportSpec(
            id = "TV_960x540_L1",
            width = 960.dp,
            height = 540.dp,
            fontScale = 1.0f,
            expectedTier = PrismSupportTier.L1,
            expectedChrome = PrismShellChromeMode.TopRail,
            profile = DeviceProfile(isTv = true, touchFirst = false, isHandset = false),
            touchMode = false,
        ),
        CanonicalViewportSpec(
            id = "CAR_FULL_1024x540_L1",
            width = 1024.dp,
            height = 540.dp,
            fontScale = 1.0f,
            expectedTier = PrismSupportTier.L1,
            expectedChrome = PrismShellChromeMode.TopRail,
            profile = DeviceProfile(isTv = false, touchFirst = true, isHandset = false),
            touchMode = true,
        ),
        CanonicalViewportSpec(
            id = "PHONE_360x640_L1",
            width = 360.dp,
            height = 640.dp,
            fontScale = 1.0f,
            expectedTier = PrismSupportTier.L1,
            expectedChrome = PrismShellChromeMode.HandsetBottomDock,
            profile = DeviceProfile(isTv = false, touchFirst = true, isHandset = true),
            touchMode = true,
        ),
        CanonicalViewportSpec(
            id = "CAR_SPLIT_540x300_L2",
            width = 540.dp,
            height = 300.dp,
            fontScale = 1.0f,
            expectedTier = PrismSupportTier.L2,
            expectedChrome = PrismShellChromeMode.TopRail,
            profile = DeviceProfile(isTv = false, touchFirst = true, isHandset = false),
            touchMode = true,
        ),
        CanonicalViewportSpec(
            id = "CAR_STRIP_960x300_L2",
            width = 960.dp,
            height = 300.dp,
            fontScale = 1.0f,
            expectedTier = PrismSupportTier.L2,
            expectedChrome = PrismShellChromeMode.TopRail,
            profile = DeviceProfile(isTv = false, touchFirst = true, isHandset = false),
            touchMode = true,
        ),
        CanonicalViewportSpec(
            id = "SMALL_PHONE_320x480_125X_L2",
            width = 320.dp,
            height = 480.dp,
            fontScale = 1.25f,
            expectedTier = PrismSupportTier.L2,
            expectedChrome = PrismShellChromeMode.HandsetBottomDock,
            profile = DeviceProfile(isTv = false, touchFirst = true, isHandset = true),
            touchMode = true,
        ),
    )

    private val forbiddenTouchDpadHints = listOf(
        "按确定键",
        "长按确定键",
        "↑ ↓ 选择",
        "按搜索键",
        "确定即搜索",
        "方向键上下逐",
    )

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
                    ActiveQueue.order = PlaybackOrder()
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
        val id = "vp-matrix-${UUID.randomUUID()}"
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
        setup(plugins, library, storage)

        val searchPrefs = storage.getSharedPreferences("search", MODE_PRIVATE)
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        val injector = ActivityLifecycleCallback { act, stage ->
            if (stage == Stage.PRE_ON_CREATE && act is MainActivity) {
                act.searchPreferences = searchPrefs
                act.library = library
                act.plugins = plugins
                act.resumeStore = ResumeStore(storage)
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
        await("player controller") { activity.controller }
        return host
    }

    private suspend fun <T : Any> await(label: String, timeoutMs: Long = 10_000L, block: () -> T?): T {
        var last: T? = null
        try {
            withTimeout(timeoutMs) {
                while (true) {
                    last = block()
                    if (last != null) break
                    delay(40)
                }
            }
        } catch (e: TimeoutCancellationException) {
            val visible = collectNodes().mapNotNull {
                (it.text ?: it.contentDescription)?.toString()
            }.take(40)
            throw AssertionError("Timed out waiting for $label; visible=$visible", e)
        }
        return checkNotNull(last) { "Timed out waiting for $label" }
    }

    private fun injectTouchCancelPulse(x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        val props = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
            },
        )
        for ((action, dt) in listOf(MotionEvent.ACTION_DOWN to 0L, MotionEvent.ACTION_CANCEL to 10L)) {
            val coords = arrayOf(
                MotionEvent.PointerCoords().apply {
                    this.x = x
                    this.y = y
                    pressure = if (action == MotionEvent.ACTION_DOWN) 1f else 0f
                    size = 1f
                },
            )
            val ev = MotionEvent.obtain(
                now,
                now + dt,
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
                instrumentation.uiAutomation.injectInputEvent(ev, true)
            } finally {
                ev.recycle()
            }
        }
    }

    private suspend fun ensureTouchMode(touch: Boolean, activity: MainActivity) {
        if (!touch) {
            instrumentation.setInTouchMode(false)
            await("keyboard input mode") {
                var ok = false
                instrumentation.runOnMainSync { ok = !activity.window.decorView.isInTouchMode }
                true.takeIf { ok }
            }
        } else {
            var alreadyTouch = false
            val loc = IntArray(2)
            instrumentation.runOnMainSync {
                alreadyTouch = activity.window.decorView.isInTouchMode
                activity.window.decorView.getLocationOnScreen(loc)
            }
            if (!alreadyTouch) {
                injectTouchCancelPulse(loc[0] + 4f, loc[1] + 4f)
            }
            await("touch input mode") {
                var ok = false
                instrumentation.runOnMainSync { ok = activity.window.decorView.isInTouchMode }
                true.takeIf { ok }
            }
        }
    }

    private fun collectNodes(): List<AccessibilityNodeInfo> {
        val automation = instrumentation.uiAutomation
        automation.serviceInfo?.let { info ->
            if ((info.flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS) == 0) {
                info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                automation.serviceInfo = info
            }
        }
        val activeRoot = automation.rootInActiveWindow?.takeIf {
            it.packageName?.toString() == targetContext.packageName
        } ?: automation.windows
            ?.asSequence()
            ?.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            ?.sortedByDescending { it.layer }
            ?.mapNotNull { it.root }
            ?.firstOrNull { it.packageName?.toString() == targetContext.packageName }
            ?: return emptyList()
        val out = ArrayList<AccessibilityNodeInfo>()
        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null) return
            out.add(node)
            for (i in 0 until node.childCount) {
                walk(node.getChild(i))
            }
        }
        walk(activeRoot)
        return out
    }

    private fun findNodeContaining(textOrDesc: String): AccessibilityNodeInfo? =
        collectNodes().firstOrNull { node ->
            node.text?.toString()?.contains(textOrDesc) == true ||
                node.contentDescription?.toString()?.contains(textOrDesc) == true
        }

    private fun assertNoDpadHintsInTouchMode(contextLabel: String) {
        val texts = collectNodes().flatMap { node ->
            listOfNotNull(node.text?.toString(), node.contentDescription?.toString())
        }
        for (forbidden in forbiddenTouchDpadHints) {
            val offender = texts.firstOrNull { it.contains(forbidden) }
            assertTrue(
                "Touch mode [$contextLabel] leaked D-pad phrase '$forbidden' in '$offender'",
                offender == null,
            )
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 30)
    @Test
    fun libraryNoMatchOpensTypedSearchAcrossSources() = runBlocking<Unit> {
        val host = launchIsolated { plugins, library, _ ->
            plugins.importSource(
                """
                module.exports = {
                    platform: '查找验证源',
                    version: '1.0.0',
                    search(query, page, type) {
                        return { isEnd: true, data: [{ id: '1', name: query + type, title: query + type }] };
                    }
                };
                """.trimIndent(),
            )
            repeat(16) { i ->
                for (kind in listOf("artist", "album")) {
                    library.toggleSubject(tv.prism.library.SavedSubject(
                        "fixture", kind, JSONObject().put("id", "$kind$i").put("name", "本地$i").put("title", "本地$i"), "测试源",
                    ))
                }
                library.create("歌单$i")
            }
            library.toggleFavorite(Song("fixture", JSONObject().put("id", "1").put("title", "本地歌曲")))
        }
        try {
            val activity = host.activity
            for ((list, label, type) in listOf(
                Triple("artists", "歌手", "artist"), Triple("albums", "专辑", "album"),
                Triple("playlists", "歌单", "sheet"), Triple("favorites", "歌曲", "music"),
            )) {
                instrumentation.runOnMainSync {
                    activity.reduceMotion = true
                    activity.libraryViewModel.open(list)
                    activity.page = "library"
                    activity.searchSources = setOf("old-filter")
                }
                val find = await("查找$label") {
                    generateSequence(findNodeContaining("查找$label")) { it.parent }.firstOrNull { it.isClickable }
                }
                assertTrue(find.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                await("查找输入框") { collectNodes().firstOrNull { it.className == "android.widget.EditText" && it.isFocused } }
                instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
                val field = await("输入框进入编辑态") {
                    collectNodes().firstOrNull { it.isFocused && it.isEditable }
                }
                assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, android.os.Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "nohit")
                }))
                await("全网搜索按钮") { findNodeContaining("去全网搜索「nohit」") }
                val editor = await("查找完成") { collectNodes().firstOrNull { it.isFocused && it.isEditable } }
                assertTrue(editor.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id))
                await("$label 全网搜索焦点") {
                    generateSequence(findNodeContaining("去全网搜索「nohit」")) { it.parent }.firstOrNull { it.isFocused }
                }
                instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
                await("搜索结果 $type") {
                    activity.searchViewModel.state.value.takeIf {
                        activity.page == "search" && it.type == type && it.term == "nohit" &&
                            it.draft == "nohit" && it.sources.isEmpty() && (it.entities.isNotEmpty() || it.songs.isNotEmpty())
                    }
                }
                await("显示搜索结果 $type") { findNodeContaining("nohit$type") }
                instrumentation.waitForIdleSync()
            }
        } finally {
            host.close()
        }
    }

    @Test
    fun headlineWrapPreservesWordsAndEmoji() {
        val title = "夜航星光奏鸣曲第一乐章"
        val balanced = tv.prism.ui.widgets.balanceCjkHeadline(title, 14)
        assertTrue(balanced.contains("奏鸣曲"))
        assertEquals(title, balanced.replace("\n", ""))
        for (emoji in listOf("🎵", "👩🏽‍🎤", "🇨🇳", "❤️")) {
            val mixed = "春夏秋${emoji}山海风"
            assertEquals(mixed, tv.prism.ui.widgets.balanceCjkHeadline(mixed, 12))
        }
        assertEquals(2, tv.prism.ui.widgets.headlineVisualUnits("🎵"))
    }

    @Test
    fun sixCanonicalViewportsEnforceTopologyPrimaryReadabilityAndModalityContract() = runBlocking<Unit> {
        val longTitle = "夜航星光奏鸣曲第一乐章"
        val longArtist = "极光室内乐团 · 柏林新古典弦乐四重奏联合特别纪念演出"
        val testSong = Song(
            "contract-src",
            JSONObject()
                .put("id", "vp-song-1")
                .put("title", longTitle)
                .put("artist", longArtist)
                .put("album", "星河低垂精选辑")
                .put("duration", 245),
            "极光测试源",
        )
        val playlistName = "深夜极光室内乐珍藏歌单"
        val host = launchIsolated { plugins, library, _ ->
            plugins.importSource(
                """
                module.exports = {
                  platform: '极光测试源',
                  version: '1.0.0',
                  async search() { return { isEnd: true, data: [] }; }
                };
                """.trimIndent(),
            )
            library.toggleFavorite(testSong)
            library.create(playlistName, songs = listOf(testSong))
        }
        try {
            var activeSpec by mutableStateOf(canonicalSpecs.first())
            var activeDensityScale by mutableStateOf(1f)
            var activeStageOverlay by mutableStateOf("app")
            val sampleLyrics = listOf(
                LyricLine(10_000L, "第一缕星光穿过云层"),
                LyricLine(35_000L, "夜航的灯火静静闪烁"),
                LyricLine(60_000L, "伴随温柔余音入眠"),
            )

            instrumentation.runOnMainSync {
                host.activity.queue = listOf(testSong)
                host.activity.queueIndex = 0
                host.activity.durationMs = 245_000L
                host.activity.positionMs = 42_000L
                host.activity.playing = false
                host.activity.playbackPhase = PlaybackPhase.Ready
                host.activity.streamFormat = "FLAC · 24-bit / 192 kHz · 2450 kbps"
                host.activity.streamSeekable = true
                host.activity.lyrics = sampleLyrics
                host.activity.lyricStatus = LyricStatus.Ready

                host.activity.setContent {
                    val spec = activeSpec
                    val overlayMode = activeStageOverlay
                    val baseDensity = LocalDensity.current
                    val layoutDir = LocalLayoutDirection.current
                    val decor = host.activity.window.decorView
                    val decorW = decor.width.takeIf { it > 0 } ?: targetContext.resources.displayMetrics.widthPixels
                    val decorH = decor.height.takeIf { it > 0 } ?: targetContext.resources.displayMetrics.heightPixels
                    val sysInsets = if (!spec.profile.isTv) {
                        WindowInsets.systemBars.union(WindowInsets.displayCutout)
                    } else {
                        WindowInsets(0, 0, 0, 0)
                    }
                    val insetPxW = sysInsets.getLeft(baseDensity, layoutDir) + sysInsets.getRight(baseDensity, layoutDir)
                    val insetPxH = sysInsets.getTop(baseDensity) + sysInsets.getBottom(baseDensity)
                    val availPxW = (decorW - insetPxW).coerceAtLeast(320).toFloat()
                    val availPxH = (decorH - insetPxH).coerceAtLeast(280).toFloat()
                    val fitDensity = minOf(
                        baseDensity.density,
                        availPxW / spec.width.value,
                        availPxH / spec.height.value,
                    ).coerceAtLeast(0.75f)
                    activeDensityScale = fitDensity
                    val effDensity = Density(fitDensity, fontScale = spec.fontScale)
                    val totalW = spec.width + with(effDensity) { insetPxW.toDp() }
                    val totalH = spec.height + with(effDensity) { insetPxH.toDp() }
                    val stageVp = computePrismViewport(
                        windowWidth = spec.width,
                        windowHeight = spec.height,
                        fontScale = spec.fontScale,
                        isTv = spec.profile.isTv,
                        isHandset = spec.profile.isHandset,
                        touchFirst = spec.profile.touchFirst,
                    )
                    val clockState = remember { mutableLongStateOf(42_000L) }
                    val stageFocus = remember { FocusRequester() }
                    CompositionLocalProvider(
                        LocalDensity provides effDensity,
                        LocalPrismDensity provides effDensity,
                        LocalDeviceProfile provides spec.profile,
                        LocalPrismViewport provides stageVp,
                        LocalPrismColors provides prismColors("gold"),
                    ) {
                        if (overlayMode == "app") {
                            Box(Modifier.size(totalW, totalH)) {
                                with(host.activity) { PrismApp() }
                            }
                        } else {
                            Box(Modifier.size(spec.width, spec.height)) {
                                when (overlayMode) {
                                    "immersion" -> Immersion(
                                        song = testSong,
                                        lyrics = sampleLyrics,
                                        lyricStatus = LyricStatus.Ready,
                                        showLyricPane = true,
                                        clock = clockState,
                                        lyricClock = clockState,
                                        duration = 245_000L,
                                        active = 1,
                                        sizes = lyricSizes("标准", immersion = true),
                                        subLyrics = true,
                                        playing = false,
                                        phase = PlaybackPhase.Ready,
                                        level = 0,
                                        barVisible = true,
                                        motion = false,
                                        focus = stageFocus,
                                        onPlay = {},
                                        onInteraction = {},
                                        seekHint = "",
                                        message = "",
                                        canSeek = true,
                                        oledPixelShift = false,
                                        showQuietBack = !spec.profile.isTv,
                                    )
                                    "gallery_architect", "gallery_vinyl" -> AmbientGallery(
                                        song = testSong,
                                        lyrics = sampleLyrics,
                                        lyricStatus = LyricStatus.Ready,
                                        active = 1,
                                        clock = clockState,
                                        duration = 245_000L,
                                        playing = true,
                                        phase = PlaybackPhase.Ready,
                                        level = 0,
                                        barVisible = true,
                                        motion = false,
                                        focus = stageFocus,
                                        onPlay = {},
                                        onInteraction = {},
                                        seekHint = "",
                                        message = "",
                                        canSeek = true,
                                        oledPixelShift = false,
                                        showQuietBack = !spec.profile.isTv,
                                        galleryStyle = if (overlayMode == "gallery_vinyl") "vinyl" else "architect",
                                    )
                                }
                            }
                        }
                    }
                }
            }

            for (spec in canonicalSpecs) {
                val computed = computePrismViewport(
                    windowWidth = spec.width,
                    windowHeight = spec.height,
                    fontScale = spec.fontScale,
                    isTv = spec.profile.isTv,
                    isHandset = spec.profile.isHandset,
                    touchFirst = spec.profile.touchFirst,
                )
                assertEquals("${spec.id} tier mismatch", spec.expectedTier, computed.supportTier)
                assertEquals("${spec.id} shell chrome mismatch", spec.expectedChrome, computed.shellChromeMode)

                ensureTouchMode(spec.touchMode, host.activity)
                instrumentation.runOnMainSync {
                    activeSpec = spec
                    activeStageOverlay = "app"
                    host.activity.playerOpen = false
                    host.activity.page = "search"
                    host.activity.searchViewModel.setType("music")
                    host.activity.searchViewModel.setTerm("夜航")
                    host.activity.searchViewModel.setPage(SearchResultsPage(songs = listOf(testSong)))
                }
                instrumentation.waitForIdleSync()

                // 1) Shell + Search Page verification
                val searchNav = await("${spec.id} nav 搜索") { findNodeContaining("搜索") }
                val navBounds = Rect().also(searchNav::getBoundsInScreen)
                assertTrue("${spec.id} nav tab width must be > 0: $navBounds", navBounds.width() > 16)
                val songResult = await("${spec.id} search song row") { findNodeContaining(longTitle) }
                val songRowRect = Rect().also(songResult::getBoundsInScreen)
                val pxPerDp = activeDensityScale
                assertTrue(
                    "${spec.id} search primary song title width (${songRowRect.width() / pxPerDp}dp) must not crush",
                    songRowRect.width() >= (68f * pxPerDp).toInt(),
                )
                // Invariant 1: Interactive tabs/rows remain keyboard-focusable even on narrow/short screens
                val focusableCount = collectNodes().count { it.isFocusable }
                assertTrue(
                    "${spec.id} must keep keyboard/rotary focusable controls mounted (found $focusableCount)",
                    focusableCount >= 4,
                )
                if (spec.touchMode) {
                    assertNoDpadHintsInTouchMode("${spec.id}:Search")
                }

                if (spec.profile.isHandset) {
                    instrumentation.runOnMainSync { host.activity.page = "home" }
                    val controls = listOf("上一首", "继续播放", "下一首", "取消收藏", "播放队列", "更多操作", "打开播放页")
                    val bounds = controls.map { label ->
                        val node = await("${spec.id} hero $label") {
                            // The top bar also exposes 播放队列. The hero is below it.
                            collectNodes().filter { it.contentDescription?.startsWith(label) == true }
                                .maxByOrNull { Rect().also(it::getBoundsInScreen).centerY() }
                        }
                        Rect().also(node::getBoundsInScreen)
                    }
                    val centerY = bounds.first().centerY()
                    assertTrue("${spec.id} hero buttons must share a row: $bounds",
                        bounds.all { it.width() > 0 && centerY in it.top..it.bottom })
                }

                // 2) Library Playlist Detail Header verification
                val playlistId = host.library.state.value.playlists.first().id
                instrumentation.runOnMainSync {
                    host.activity.page = "library"
                    host.activity.libraryViewModel.open("playlist:$playlistId", autoFocus = false)
                }
                instrumentation.waitForIdleSync()
                val plHeaderNode = await("${spec.id} playlist detail title") { findNodeContaining(playlistName) }
                val plRect = Rect().also(plHeaderNode::getBoundsInScreen)
                assertTrue(
                    "${spec.id} playlist header title (${plRect.width() / pxPerDp}dp) must stay readable",
                    plRect.width() >= (64f * pxPerDp).toInt(),
                )
                await("${spec.id} 播放全部 button") { findNodeContaining("播放全部") }
                if (spec.touchMode) {
                    assertNoDpadHintsInTouchMode("${spec.id}:Library")
                }

                // 3) Settings -> Appearance verification
                instrumentation.runOnMainSync {
                    host.activity.page = "plugins"
                    host.activity.pluginViewModel.configure(null)
                    host.activity.settingsViewModel.open("外观")
                }
                instrumentation.waitForIdleSync()
                val themeNode = await("${spec.id} appearance theme card") { findNodeContaining("极夜暖金") }
                val themeRect = Rect().also(themeNode::getBoundsInScreen)
                assertTrue("${spec.id} theme card must remain visible: $themeRect", themeRect.width() > 24)
                if (spec.touchMode) {
                    assertNoDpadHintsInTouchMode("${spec.id}:Settings")
                }

                // 4) Standard Fullscreen Player verification
                instrumentation.runOnMainSync {
                    host.activity.playerOpen = true
                }
                instrumentation.waitForIdleSync()
                val stdTitle = await("${spec.id} standard player title") { findNodeContaining(longTitle) }
                val stdRect = Rect().also(stdTitle::getBoundsInScreen)
                val artist = await("${spec.id} player artist") { findNodeContaining(longArtist) }
                val artistBounds = Rect().also(artist::getBoundsInScreen)
                assertTrue("${spec.id} artist must remain readable: $artistBounds", artistBounds.width() >= 56 * pxPerDp)
                assertTrue(
                    "${spec.id} standard player primary title (${stdRect.width() / pxPerDp}dp) must not crush",
                    stdRect.width() >= (68f * pxPerDp).toInt(),
                )
                if (spec.touchMode) {
                    assertNoDpadHintsInTouchMode("${spec.id}:StandardPlayer")
                }

                // 5) Immersion (Paused — top-right paused badge active alongside top-left song title!)
                instrumentation.runOnMainSync {
                    host.activity.playerOpen = false
                    activeStageOverlay = "immersion"
                }
                instrumentation.waitForIdleSync()
                val immTitle = await("${spec.id} immersion paused title") { findNodeContaining(longTitle) }
                val immRect = Rect().also(immTitle::getBoundsInScreen)
                assertTrue(
                    "${spec.id} immersion paused primary title (${immRect.width() / pxPerDp}dp) must not crush to 0",
                    immRect.width() >= (60f * pxPerDp).toInt(),
                )
                if (spec.touchMode) {
                    assertNoDpadHintsInTouchMode("${spec.id}:Immersion")
                }

                // 6) AmbientGallery (Architect & Vinyl — verifying 320x480@1.25x portrait detection & 960x300 fit)
                for (galleryOverlay in listOf("gallery_architect", "gallery_vinyl")) {
                    instrumentation.runOnMainSync {
                        activeStageOverlay = galleryOverlay
                    }
                    instrumentation.waitForIdleSync()
                    val galTitle = await("${spec.id} $galleryOverlay title") { findNodeContaining(longTitle) }
                    val galRect = Rect().also(galTitle::getBoundsInScreen)
                    assertTrue(
                        "${spec.id} ($galleryOverlay) primary title (${galRect.width() / pxPerDp}dp) must not crush",
                        galRect.width() >= (64f * pxPerDp).toInt(),
                    )
                    if (spec.touchMode) {
                        assertNoDpadHintsInTouchMode("${spec.id}:$galleryOverlay")
                    }
                }
            }
        } finally {
            host.close()
        }
    }

    @Test
    fun prismPrimaryFirstRowAndPrimitivesSweepAllWidthsAndIntrinsicContainersWithoutCrash() = runBlocking<Unit> {
        val host = launchIsolated()
        try {
            val sweepWidths = listOf(110.dp, 150.dp, 185.dp, 192.dp, 200.dp, 207.dp, 240.dp, 320.dp, 540.dp, 960.dp)
            var currentWidth by mutableStateOf(sweepWidths.first())
            val accountInfo = PluginAccountInfo(
                status = AccountStatus.AUTHENTICATED,
                profile = AccountProfile(
                    nickname = "极光资深乐迷超长账号昵称测试",
                    id = "987654321",
                ),
                level = "Lv.10",
                entitlements = listOf(AccountEntitlement("黑胶SVIP", AccountEntitlementStatus.ACTIVE)),
                checkedAt = System.currentTimeMillis(),
            )

            instrumentation.runOnMainSync {
                host.activity.setContent {
                    val c = prismColors("gold")
                    val vp = computePrismViewport(
                        windowWidth = currentWidth,
                        windowHeight = 480.dp,
                        isTv = false,
                        isHandset = true,
                        touchFirst = true,
                    )
                    CompositionLocalProvider(
                        LocalPrismColors provides c,
                        LocalPrismViewport provides vp,
                        LocalDeviceProfile provides DeviceProfile(isTv = false, touchFirst = true, isHandset = true),
                    ) {
                        Column(Modifier.width(currentWidth)) {
                            // Wrap inside IntrinsicSize.Min to guarantee zero SubcomposeLayout intrinsic crash!
                            Row(
                                Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                PrismPrimaryFirstRow(
                                    modifier = Modifier.weight(1f),
                                    primary = {
                                        Text(
                                            "主歌名绝不允许被副文本挤没",
                                            color = c.foreground,
                                            fontSize = 14.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    separator = {
                                        Box(Modifier.size(3.dp).clip(CircleShape).background(c.muted))
                                    },
                                    secondary = {
                                        Text(
                                            "超长副标题歌手与交响乐团联合署名测试文本",
                                            color = c.muted,
                                            fontSize = 13.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                )
                            }
                            Row(Modifier.fillMaxWidth()) {
                                PrismUnderlineTab(label = "歌曲", selected = true, onClick = {}, compact = vp.isTightBody)
                                PrismPillChip(label = "网易云", selected = true, onClick = {}, compact = vp.isTightBody)
                                PrismInteractiveSurface(onClick = {}, role = Role.Button) {
                                    Text("动作", color = c.foreground, fontSize = 12.sp)
                                }
                            }
                            if (currentWidth >= 240.dp) {
                                PluginAccountCard(
                                    info = accountInfo,
                                    loading = false,
                                    nowMs = System.currentTimeMillis(),
                                    refreshAction = {
                                        PrismAction("刷新", {}, icon = "refresh", compact = true)
                                    },
                                )
                            }
                        }
                    }
                }
            }

            val density = targetContext.resources.displayMetrics.density
            for (w in sweepWidths) {
                instrumentation.runOnMainSync { currentWidth = w }
                instrumentation.waitForIdleSync()
                val primaryNode = await("primary title at $w") { findNodeContaining("主歌名绝不允许") }
                val rect = Rect().also(primaryNode::getBoundsInScreen)
                val minExpectedDp = minOf(w.value * 0.55f, 96f)
                assertTrue(
                    "Primary title at width=$w must preserve readable width (got ${rect.width() / density}dp)",
                    rect.width() >= (minExpectedDp * density).toInt(),
                )
                // Below foldThreshold (185.dp), secondary text must cleanly fold away completely!
                if (w < 185.dp) {
                    assertFalse(
                        "Secondary text must fold away cleanly below 185.dp (at $w)",
                        findNodeContaining("超长副标题歌手") != null,
                    )
                }
                if (w >= 240.dp) {
                    val nickNode = await("account nickname at $w") { findNodeContaining("极光资深乐迷") }
                    val nickRect = Rect().also(nickNode::getBoundsInScreen)
                    assertTrue(
                        "Account nickname at width=$w must not crush to 0dp (got ${nickRect.width() / density}dp)",
                        nickRect.width() >= (48f * density).toInt(),
                    )
                }
            }
        } finally {
            host.close()
        }
    }
}
