package tv.prism

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context.MODE_PRIVATE
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tv.prism.library.MusicLibrary
import tv.prism.library.Song
import tv.prism.lyrics.LyricStatus
import tv.prism.playback.ActiveQueue
import tv.prism.playback.PlaybackMode
import tv.prism.playback.PlaybackPhase
import tv.prism.playback.ResumeStore
import tv.prism.sources.Plugin
import tv.prism.sources.PluginsState
import tv.prism.ui.discovery.DiscoverEditorialSquareTile
import tv.prism.ui.playback.PlayerMenu
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.cardFocusScale
import tv.prism.ui.widgets.prismColors

/**
 * Isolated TV emulator regression guards for:
 * 1. Playlist/detail page scrolling down then returning to「播放全部」restores the title header at (0, 0).
 * 2. Seek rail long-press OK opens TrackActionsMenu without leaking key-repeat/KeyUp into row #0 (观看 MV).
 * 3. AuraVisualTier.Lite (Android 9 TV) preserves lightweight card focus zoom while reduceMotion still disables it.
 * 4. PlayerMenu ignores leaked repeat KeyDown / stray KeyUp confirm keys and only activates on fresh KeyDown(0)+KeyUp.
 */
@RunWith(AndroidJUnit4::class)
class TvRegressionGuardTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val prefsName = "test-tv-regression-${UUID.randomUUID()}"
    private val isolatedStorageDir by lazy {
        File(context.cacheDir, "tv-regression-storage-${UUID.randomUUID()}").apply { mkdirs() }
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
        resetQueue()
    }

    @After
    fun tearDown() {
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
        return try {
            withTimeout(timeout) {
                while (true) {
                    find()?.let { return@withTimeout it }
                    delay(40)
                }
                error("unreachable")
            }
        } catch (e: Exception) {
            val dump = nodes().mapNotNull { n ->
                val text = n.text?.toString()?.trim().orEmpty()
                val desc = n.contentDescription?.toString()?.trim().orEmpty()
                if (text.isEmpty() && desc.isEmpty()) null else "$text|$desc(f=${n.isFocused})"
            }.take(40)
            throw AssertionError("Timed out waiting for $label. Visible nodes=$dump", e)
        }
    }

    private fun findLabelNode(text: String, focused: Boolean? = null): AccessibilityNodeInfo? =
        nodes().firstOrNull { node ->
            val t = node.text?.toString()?.trim().orEmpty()
            val d = node.contentDescription?.toString()?.trim().orEmpty()
            val match = t == text || d == text || t.contains(text) || d.contains(text)
            val focusOk = focused == null || node.isFocused == focused ||
                generateSequence(node.parent) { it.parent }.any { it.isFocused == focused }
            match && focusOk
        }

    private fun installMockPlugin(activity: MainActivity, id: String = "mock-src", withMv: Boolean = true): Pair<Plugin, PluginsState> {
        val plugin = Plugin(
            id = id,
            url = "https://example.invalid/$id.js",
            source = "module.exports = {};",
            metadata = JSONObject()
                .put("platform", "测试音源")
                .put("version", "1.0.0")
                .put("search", true)
                .put("sheetInfo", true)
                .put("mvSource", withMv),
            variables = JSONObject(),
            enabled = true,
        )
        val stateFlow = activity.plugins.state as MutableStateFlow<PluginsState>
        val original = stateFlow.value
        stateFlow.value = PluginsState(plugins = listOf(plugin))
        return plugin to original
    }

    @Test
    fun playlistDetailScrollBackRevealsHeaderTitle(): Unit = runBlocking {
        val activity = start()
        val (plugin, originalPlugins) = installMockPlugin(activity, withMv = false)
        try {
        val sheetTitle = "深夜黑胶精选合集"
        val songs = (1..28).map { idx ->
            Song(
                pluginId = plugin.id,
                data = JSONObject()
                    .put("id", "track-$idx")
                    .put("title", "回归验证曲目 $idx")
                    .put("artist", "测试歌手 $idx")
                    .put("duration", 210),
                sourceName = plugin.displayName,
            )
        }
        val sheetJson = JSONObject()
            .put("id", "sheet-scroll-test")
            .put("title", sheetTitle)

        instrumentation.runOnMainSync {
            activity.page = "discover"
            activity.browsePluginId = plugin.id
            activity.browseKind = "sheet"
            activity.browseTitle = sheetTitle
            activity.browseItem = sheetJson
            activity.browseSongs = songs
            activity.browseLoading = false
            activity.browseMore = false
            activity.browseGeneration += 1
        }

        val playAll = await("播放全部 button") { findLabelNode("播放全部") }
        val initialTitleBounds = Rect()
        await("initial sheet title visible") {
            findLabelNode(sheetTitle)?.also { it.getBoundsInScreen(initialTitleBounds) }
                ?.takeIf { initialTitleBounds.height() > 0 && initialTitleBounds.top >= 0 }
        }

        // Ensure focus starts on 播放全部, then walk all the way down past 20 songs so the header scrolls off-screen.
        if (!playAll.isFocused) {
            generateSequence(playAll) { it.parent }.firstOrNull { it.isFocusable }
                ?.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        }
        await("播放全部 focused") { findLabelNode("播放全部", focused = true) }

        repeat(24) {
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            delay(45)
        }
        await("scrolled past item 0") {
            val scrolledOut = findLabelNode(sheetTitle)?.let { node ->
                val rect = Rect()
                node.getBoundsInScreen(rect)
                rect.bottom <= initialTitleBounds.top + 8 || !node.isVisibleToUser
            } ?: true
            if (scrolledOut) true else null
        }

        // Now walk back up until 播放全部 regains focus.
        for (step in 0 until 32) {
            if (findLabelNode("播放全部", focused = true) != null) break
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
            delay(55)
        }
        await("播放全部 refocused after scrolling up") { findLabelNode("播放全部", focused = true) }

        // Title header must scroll completely back into view at its top position (not clipped above 播放全部).
        val restoredTitleBounds = Rect()
        await("sheet title fully restored above 播放全部") {
            findLabelNode(sheetTitle)?.also { it.getBoundsInScreen(restoredTitleBounds) }
                ?.takeIf {
                    it.isVisibleToUser &&
                        restoredTitleBounds.height() >= (initialTitleBounds.height() * 0.85f).toInt() &&
                        restoredTitleBounds.top >= initialTitleBounds.top - 12
                }
        }
        } finally {
            (activity.plugins.state as MutableStateFlow<PluginsState>).value = originalPlugins
        }
        Unit
    }

    @Test
    fun seekRailLongPressOpensTrackMenuWithoutActivatingMv(): Unit = runBlocking {
        val activity = start()
        val (plugin, originalPlugins) = installMockPlugin(activity, withMv = true)
        try {
        val song = Song(
            pluginId = plugin.id,
            data = JSONObject()
                .put("id", "mv-song-1")
                .put("title", "好心分手")
                .put("artist", "卢巧音 / 王力宏")
                .put("duration", 240)
                .put("mv", "mv-123"),
            sourceName = plugin.displayName,
        )

        instrumentation.runOnMainSync {
            ActiveQueue.songs = listOf(song)
            ActiveQueue.index = 0
            ActiveQueue.phase = PlaybackPhase.Ready
            activity.queue = listOf(song)
            activity.queueIndex = 0
            activity.playerOpen = true
        }

        // Wait for player screen and seek rail focus.
        await("player title visible") { findLabelNode("好心分手") }
        delay(350)

        // Dispatch a realistic TV remote long-press on DPAD_CENTER:
        // KeyDown(repeat=0) + repeated KeyDown(repeat=1..12) past longPressTimeout + KeyUp.
        val downTime = SystemClock.uptimeMillis()
        val longPressMs = ViewConfiguration.getLongPressTimeout().toLong()
        instrumentation.sendKeySync(
            KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 0),
        )
        var repeat = 1
        while (SystemClock.uptimeMillis() - downTime < longPressMs + 260L) {
            delay(65)
            val now = SystemClock.uptimeMillis()
            val flags = if (now - downTime >= longPressMs) KeyEvent.FLAG_LONG_PRESS else 0
            instrumentation.sendKeySync(
                KeyEvent(downTime, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, repeat++, 0, -1, 0, flags),
            )
        }
        // TrackActionsMenu should already be open mid-hold with 观看 MV focused.
        await("观看 MV menu row visible while key held") { findLabelNode("观看 MV") }

        // Release OK key — must NOT click 观看 MV!
        val upTime = SystemClock.uptimeMillis()
        instrumentation.sendKeySync(
            KeyEvent(downTime, upTime, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0),
        )
        delay(300)

        // Verify menu is still open on 观看 MV and MV was NOT triggered.
        assertTrue("TrackActionsMenu should remain open on 观看 MV", findLabelNode("观看 MV") != null)
        assertEquals("activeMv must remain null after long-press release", null, activity.activeMv)
        assertEquals("activeMvSong must remain null after long-press release", null, activity.activeMvSong)
        assertTrue("Player must not show MV resolving banner", findLabelNode("正在解析 MV") == null)
        } finally {
            (activity.plugins.state as MutableStateFlow<PluginsState>).value = originalPlugins
        }
    }

    @Test
    fun liteVisualTierKeepsCardFocusZoomEnabled(): Unit = runBlocking {
        val activity = start()
        val motionEnabled = mutableStateOf(true)
        val cardFocus = FocusRequester()
        val measuredWidth = AtomicReference(0f)

        instrumentation.runOnMainSync {
            activity.setContent {
                val motion = motionEnabled.value
                CompositionLocalProvider(
                    LocalPrismColors provides prismColors("gold"),
                    LocalAuraVisualTier provides AuraVisualTier.Lite,
                    LocalAuraMotion provides motion,
                ) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(prismColors("gold").background)
                            .padding(40.dp),
                    ) {
                        DiscoverEditorialSquareTile(
                            title = "精选歌单",
                            artwork = "",
                            cardWidth = 140.dp,
                            modifier = Modifier
                                .focusRequester(cardFocus)
                                .onGloballyPositioned { coords ->
                                    measuredWidth.set(coords.boundsInRoot().width)
                                },
                            onClick = {},
                        )
                    }
                    LaunchedEffect(Unit) {
                        delay(150)
                        runCatching { cardFocus.requestFocus() }
                    }
                }
            }
        }

        // Measure scaled width on AuraVisualTier.Lite with motion = true, then compare against motion = false.
        await("tile rendered") { measuredWidth.get().takeIf { it > 0f } }
        delay(350)
        // Inspect the cover child inside DiscoverEditorialSquareTile by toggling focus scale via cardFocusScale directly.
        val focusedCoverWidth = AtomicReference(0f)
        val unfocusedCoverWidth = AtomicReference(0f)
        val activeState = mutableStateOf(false)
        instrumentation.runOnMainSync {
            activity.setContent {
                val motion = motionEnabled.value
                val active = activeState.value
                CompositionLocalProvider(
                    LocalPrismColors provides prismColors("gold"),
                    LocalAuraVisualTier provides AuraVisualTier.Lite,
                    LocalAuraMotion provides motion,
                ) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(prismColors("gold").background)
                            .padding(40.dp),
                    ) {
                        Box(
                            Modifier
                                .size(140.dp)
                                .cardFocusScale(active)
                                .onGloballyPositioned { coords ->
                                    val w = coords.boundsInRoot().width
                                    if (active) focusedCoverWidth.set(w) else unfocusedCoverWidth.set(w)
                                },
                        )
                    }
                }
            }
        }

        val baseWidth = await("unfocused Lite width") { unfocusedCoverWidth.get().takeIf { it > 0f } }
        instrumentation.runOnMainSync { activeState.value = true }
        val zoomedWidth = await("zoomed Lite width > baseWidth") {
            focusedCoverWidth.get().takeIf { it > baseWidth * 1.015f }
        }
        assertTrue(
            "Expected Lite tier focused card to zoom (~1.02x): base=$baseWidth zoomed=$zoomedWidth",
            zoomedWidth > baseWidth * 1.015f,
        )

        // When user disables motion (LocalAuraMotion = false), zoom must stay suppressed at 1.0x.
        instrumentation.runOnMainSync { motionEnabled.value = false }
        await("reduceMotion suppresses zoom") {
            focusedCoverWidth.get().takeIf { kotlin.math.abs(it - baseWidth) < 0.5f }
        }
        Unit
    }

    @Test
    fun playerMenuIgnoresRepeatedConfirmKeyDownFromLongPress(): Unit = runBlocking {
        val activity = start()
        val mvClicks = AtomicInteger(0)
        val closed = mutableStateOf(false)
        val song = Song(
            pluginId = "mock",
            data = JSONObject().put("id", "s1").put("title", "测试歌曲").put("artist", "测试歌手").put("mv", "mv1"),
            sourceName = "测试音源",
        )

        instrumentation.runOnMainSync {
            activity.setContent {
                CompositionLocalProvider(
                    LocalPrismColors provides prismColors("gold"),
                    LocalAuraVisualTier provides AuraVisualTier.Standard,
                    LocalAuraMotion provides false,
                ) {
                    if (!closed.value) {
                        PlayerMenu(
                            song = song,
                            artistName = "测试歌手",
                            albumName = null,
                            sourceLabel = "测试音源",
                            stream = "",
                            playingTier = "standard",
                            platform = null,
                            ladder = listOf("standard"),
                            tiers = listOf("standard"),
                            qualityEnabled = true,
                            qualitySwitching = "",
                            qualityNotice = "",
                            playMode = PlaybackMode.REPEAT_ALL,
                            radioActive = false,
                            radioLoading = false,
                            canArtist = false,
                            canAlbum = false,
                            hideHeading = true,
                            onHideHeading = {},
                            fontLevel = "标准",
                            subLyrics = true,
                            offsetMs = 0L,
                            lyricSource = "",
                            lyricSourceLabel = "",
                            lyricActiveSource = "",
                            lyricSearch = null,
                            lyricPluginSearch = false,
                            lrclibEnabled = false,
                            kugouEnabled = false,
                            neteaseEnabled = false,
                            lyricStatus = LyricStatus.Empty(),
                            probes = emptyMap(),
                            onProbe = {},
                            onLyricSource = {},
                            canCalibrate = false,
                            startRowId = "mv",
                            onClose = { action ->
                                closed.value = true
                                action?.invoke()
                            },
                            onQuality = {},
                            onAddToPlaylist = null,
                            onRemoveFromQueue = null,
                            onArtist = {},
                            onAlbum = {},
                            onOtherSources = null,
                            onMv = { mvClicks.incrementAndGet() },
                            onFontLevel = {},
                            onSubLyrics = {},
                            onCalibration = {},
                            onMode = {},
                            onModeStep = {},
                            onRadio = {},
                        )
                    }
                }
            }
        }

        await("PlayerMenu 观看 MV row visible") { findLabelNode("观看 MV") }
        delay(150)

        // Dispatch leaked repeat KeyDown(repeatCount = 1..3) + KeyUp (no repeatCount == 0 inside menu).
        val t0 = SystemClock.uptimeMillis()
        for (rep in 1..3) {
            instrumentation.sendKeySync(
                KeyEvent(t0, t0 + rep * 40L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, rep),
            )
            delay(40)
        }
        instrumentation.sendKeySync(
            KeyEvent(t0, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0),
        )
        delay(200)
        assertEquals("Leaked repeat KeyDown/KeyUp must not trigger 观看 MV", 0, mvClicks.get())
        assertFalse("PlayerMenu must remain open after leaked repeat keys", closed.value)

        // Now send a fresh KeyDown(0) + KeyUp — must activate 观看 MV cleanly.
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        await("fresh OK press activates 观看 MV") { mvClicks.get().takeIf { it == 1 } }
        Unit
    }

    @Test
    fun artistTopBarNowPlayingDownFocusesAllSongs(): Unit = runBlocking {
        val activity = start()
        val (plugin, originalPlugins) = installMockPlugin(activity, withMv = false)
        try {
            val songs = (1..12).map { idx ->
                Song(
                    pluginId = plugin.id,
                    data = JSONObject()
                        .put("id", "artist-song-$idx")
                        .put("title", "歌手代表作 $idx")
                        .put("artist", "陈奕迅")
                        .put("duration", 240),
                    sourceName = plugin.displayName,
                )
            }
            val albums = (1..4).map { idx ->
                JSONObject()
                    .put("id", "artist-album-$idx")
                    .put("title", "精选专辑 $idx")
                    .put("artist", "陈奕迅")
            }
            val artistJson = JSONObject()
                .put("id", "artist-eason")
                .put("name", "陈奕迅")
                .put("title", "陈奕迅")

            instrumentation.runOnMainSync {
                ActiveQueue.songs = listOf(songs.first())
                ActiveQueue.index = 0
                ActiveQueue.phase = PlaybackPhase.Ready
                activity.queue = listOf(songs.first())
                activity.queueIndex = 0
                activity.page = "discover"
                activity.browsePluginId = plugin.id
                activity.browseKind = "artist"
                activity.browseTitle = "陈奕迅"
                activity.browseItem = artistJson
                activity.browseSongs = songs
                activity.browseAlbums = albums
                activity.browseLoading = false
                activity.browseAlbumLoading = false
                activity.browseMore = false
                activity.browseAlbumMore = false
                activity.browseGeneration += 1
            }

            val playBtn = await("播放 12 首 button") { findLabelNode("播放 12 首") }
            await("全部歌曲 link visible") { findLabelNode("全部歌曲") }
            await("正在播放 top bar button visible") { findLabelNode("正在播放") }

            if (!playBtn.isFocused) {
                generateSequence(playBtn) { it.parent }.firstOrNull { it.isFocusable }
                    ?.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            }
            await("播放 12 首 focused") { findLabelNode("播放 12 首", focused = true) }

            // Up -> 返回, Right -> 正在播放, Down -> 全部歌曲 (must NOT snap back to 播放 12 首!)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
            await("返回 focused") { findLabelNode("返回", focused = true) }

            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
            await("正在播放 focused") { findLabelNode("正在播放", focused = true) }

            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            await("全部歌曲 focused after Down from 正在播放") { findLabelNode("全部歌曲", focused = true) }

            // Symmetric reverse: Up from 全部歌曲 returns to 正在播放.
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
            await("正在播放 refocused after Up from 全部歌曲") { findLabelNode("正在播放", focused = true) }
        } finally {
            (activity.plugins.state as MutableStateFlow<PluginsState>).value = originalPlugins
        }
        Unit
    }

    @Test
    fun artistPlayAllStartsImmediatelyAndFillsBackgroundWithCapAndPacing(): Unit = runBlocking {
        val activity = start()
        val pluginSource = """
            module.exports = {
                platform: '分页验证源',
                version: '1.0.0',
                async getArtistWorks(artist, page, type) {
                    if (type !== 'music') return { isEnd: true, data: [] };
                    const items = [];
                    for (let i = 1; i <= 3; i++) {
                        items.push({
                            id: 'p' + page + '-t' + i,
                            title: '第' + page + '页歌曲' + i,
                            artist: artist.name || '分页歌手',
                        });
                    }
                    return { isEnd: page >= 10, data: items };
                },
            };
        """.trimIndent()
        val plugin = Plugin(
            id = "paged-artist-fixture",
            url = "https://example.invalid/paged-artist.js",
            source = pluginSource,
            metadata = JSONObject()
                .put("platform", "分页验证源")
                .put("version", "1.0.0")
                .put("artistWorks", true),
            variables = JSONObject(),
            enabled = true,
        )
        val stateFlow = activity.plugins.state as MutableStateFlow<PluginsState>
        val originalPlugins = stateFlow.value
        try {
            val page1Songs = (1..3).map { idx ->
                plugin.song(
                    JSONObject()
                        .put("id", "p1-t$idx")
                        .put("title", "第1页歌曲$idx")
                        .put("artist", "分页歌手"),
                )
            }
            val artistJson = JSONObject().put("id", "a-paged").put("name", "分页歌手").put("title", "分页歌手")

            instrumentation.runOnMainSync {
                stateFlow.value = PluginsState(plugins = listOf(plugin))
                activity.page = "discover"
                activity.browsePluginId = plugin.id
                activity.browseKind = "artist"
                activity.browseTitle = "分页歌手"
                activity.browseItem = artistJson
                activity.browseSongs = page1Songs
                activity.browsePage = 1
                activity.browseMore = true
                activity.browseLoading = false
                activity.browseGeneration += 1
            }

            val startMs = SystemClock.uptimeMillis()
            instrumentation.runOnMainSync {
                activity.playBrowseCollectionAndFill(shuffle = false)
            }

            // 1. Page 1 starts playing IMMEDIATELY (queue already has the 3 page-1 songs with zero wait).
            assertEquals("Page 1 must enter queue immediately", 3, activity.queue.size)
            assertEquals("First song must be queued at index 0", "第1页歌曲1", activity.queue.first().title)

            // 2. Background fill silently appends at most MAX_COLLECT_ALL_BROWSE_PAGES (5) extra pages
            //    (page 2..6 = 15 more songs -> 18 total, NEVER fetching pages 7..10), with >= 500ms pacing.
            await("background fill completes 5 extra pages (18 songs total)", timeout = 15_000L) {
                if (activity.queue.size >= 18 && activity.browseQueueFillJob?.isActive != true) {
                    activity.queue.size
                } else {
                    null
                }
            }
            val elapsedMs = SystemClock.uptimeMillis() - startMs
            assertEquals("Must cap at 1 initial + 5 background pages (18 songs)", 18, activity.queue.size)
            assertTrue(
                "Must enforce 500ms pacing between background pages (expected >= 2200ms, got ${elapsedMs}ms)",
                elapsedMs >= 2_200L,
            )

            // 3. Starting a new background fill and immediately bumping playback intent cancels it cleanly.
            instrumentation.runOnMainSync {
                activity.browsePage = 1
                activity.browseMore = true
                activity.browseSongs = page1Songs
                activity.playBrowseCollectionAndFill(shuffle = false)
                assertTrue("Background fill job should be active", activity.browseQueueFillJob?.isActive == true)
                activity.bumpPlaybackIntent()
            }
            delay(700)
            assertEquals("Cancelled background fill must not append stale pages", 3, activity.queue.size)
        } finally {
            instrumentation.runOnMainSync {
                activity.browseQueueFillJob?.cancel()
                stateFlow.value = originalPlugins
            }
        }
        Unit
    }
}
