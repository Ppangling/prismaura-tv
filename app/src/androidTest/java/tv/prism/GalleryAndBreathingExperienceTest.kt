package tv.prism

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context.MODE_PRIVATE
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.tv.material3.MaterialTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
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
import tv.prism.lyrics.LyricLine
import tv.prism.lyrics.LyricStatus
import tv.prism.playback.ActiveQueue
import tv.prism.playback.PlaybackMode
import tv.prism.playback.PlaybackPhase
import tv.prism.playback.ResumeStore
import tv.prism.ui.DeviceProfile
import tv.prism.ui.HandsetBottomNavBar
import tv.prism.ui.HandsetDockedMiniPlayer
import tv.prism.ui.HandsetPageTitleBar
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.playback.AmbientGallery
import tv.prism.ui.playback.GalleryStyle
import tv.prism.ui.playback.Immersion
import tv.prism.ui.playback.PrismPlayer
import tv.prism.ui.playback.lyricSizes
import tv.prism.ui.search.SearchInputAndFilters
import tv.prism.ui.search.SearchPageActions
import tv.prism.ui.search.SearchPageFocus
import tv.prism.ui.settings.AppearanceSettings
import tv.prism.ui.settings.SettingsPage
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.HomeSourceGuide
import tv.prism.ui.widgets.LocalPageBodyWidth
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PhoneFillButton
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismDetailHero
import tv.prism.ui.widgets.PrismTrackHeader
import tv.prism.ui.widgets.PrismTrackRow
import tv.prism.ui.widgets.prismColors
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class GalleryAndBreathingExperienceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val searchPreferencesName = "test-gallery-search-${UUID.randomUUID()}"
    private val isolatedStorageDir by lazy {
        File(context.cacheDir, "tv-gallery-storage-${UUID.randomUUID()}").apply { mkdirs() }
    }
    private val isolatedStorageContext by lazy {
        object : ContextWrapper(context) {
            override fun getFilesDir(): File = isolatedStorageDir
        }
    }
    private val startedActivities = mutableListOf<MainActivity>()
    private var savedAppearanceSnapshot: Map<String, *>? = null

    @Before
    fun setUp() {
        val appearance = context.getSharedPreferences("appearance", MODE_PRIVATE)
        savedAppearanceSnapshot = HashMap(appearance.all)
        instrumentation.setInTouchMode(false)
        resetSharedQueueState()
    }

    @After
    fun tearDown() {
        instrumentation.setInTouchMode(false)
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
        resetSharedQueueState()
        savedAppearanceSnapshot?.let { snapshot ->
            val editor = context.getSharedPreferences("appearance", MODE_PRIVATE).edit().clear()
            snapshot.forEach { (k, v) ->
                when (v) {
                    is Boolean -> editor.putBoolean(k, v)
                    is Int -> editor.putInt(k, v)
                    is Long -> editor.putLong(k, v)
                    is Float -> editor.putFloat(k, v)
                    is String -> editor.putString(k, v)
                    is Set<*> -> editor.putStringSet(k, v.filterIsInstance<String>().toSet())
                }
            }
            editor.commit()
        }
        context.getSharedPreferences(searchPreferencesName, MODE_PRIVATE).edit().clear().commit()
        if (Build.VERSION.SDK_INT >= 24) {
            context.deleteSharedPreferences(searchPreferencesName)
        }
        File(context.cacheDir, "gallery-shots").deleteRecursively()
        isolatedStorageDir.deleteRecursively()
    }

    private fun resetSharedQueueState() {
        instrumentation.runOnMainSync {
            ActiveQueue.songs = emptyList()
            ActiveQueue.index = -1
            ActiveQueue.radio = false
            ActiveQueue.personalRadar = null
            ActiveQueue.source = null
            ActiveQueue.failureDetail = ""
            ActiveQueue.phase = PlaybackPhase.Connecting
            ActiveQueue.radioRecent = emptyList()
            ActiveQueue.listenKey = ""
            ActiveQueue.listenMs = 0L
            ActiveQueue.listenCounted = false
        }
    }

    private fun startIsolated(): MainActivity {
        val preferences = context.getSharedPreferences(searchPreferencesName, MODE_PRIVATE)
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
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ) as MainActivity).also { activity ->
                startedActivities += activity
                val automation = instrumentation.uiAutomation
                val focusDeadline = SystemClock.uptimeMillis() + 3_000L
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

    private suspend fun <T : Any> await(label: String, timeout: Long = 8_000, find: () -> T?): T {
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
            throw AssertionError("Expected $label; visible " + nodes().mapNotNull {
                val text = it.text ?: it.contentDescription
                if (it.isFocused) "[$text]" else text?.toString()
            }.take(45), e)
        }
    }

    private suspend fun label(name: String, focused: Boolean = false): AccessibilityNodeInfo = await(name) {
        val all = nodes()
        val matches = all.filter { it.text?.toString() == name || it.contentDescription?.toString() == name }
        if (!focused) matches.firstOrNull() else matches.firstOrNull { labelNode ->
            val labelBounds = Rect().also { labelNode.getBoundsInScreen(it) }
            val owner = generateSequence(labelNode) { it.parent }.firstOrNull { it.isFocusable }
            val bounds = owner?.let { Rect().also(it::getBoundsInScreen) }
            val tolerance = (context.resources.displayMetrics.density * 2f).roundToInt().coerceAtLeast(2)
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

    private fun injectTouch(downTime: Long, eventTime: Long, action: Int, x: Float, y: Float) {
        val props = arrayOf(MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_FINGER
        })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            this.x = x
            this.y = y
            pressure = if (action == MotionEvent.ACTION_UP) 0f else 1f
            size = 1f
        })
        val ev = MotionEvent.obtain(
            downTime, eventTime, action, 1, props, coords,
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
        )
        try {
            instrumentation.uiAutomation.injectInputEvent(ev, false)
        } finally {
            ev.recycle()
        }
    }

    private fun buildAlbumArtPngBytes(warmAmber: Boolean = true): ByteArray {
        val size = 720
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, size.toFloat(), size.toFloat(),
                if (warmAmber) intArrayOf(0xFF142130.toInt(), 0xFF35495E.toInt(), 0xFF7B5338.toInt(), 0xFFD9A45B.toInt())
                else intArrayOf(0xFF101C2B.toInt(), 0xFF233B53.toInt(), 0xFF4D6B7E.toInt(), 0xFFC79B5E.toInt()),
                floatArrayOf(0f, 0.38f, 0.72f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bgPaint)

        val sunX = size * 0.66f
        val sunY = size * 0.34f
        val sunPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                sunX, sunY, size * 0.32f,
                intArrayOf(0xFFFFF4DA.toInt(), 0xFFE7BD74.toInt(), 0x00E7BD74),
                floatArrayOf(0f, 0.42f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(sunX, sunY, size * 0.32f, sunPaint)

        val horizonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x55FFF0D2
            strokeWidth = 2.5f
        }
        canvas.drawLine(size * 0.12f, size * 0.74f, size * 0.88f, size * 0.74f, horizonPaint)

        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 96, out)
        bmp.recycle()
        return out.toByteArray()
    }

    @Test
    fun galleryStylesSettingsNavigationPlayerSwitchFastScrubAndQuietBreathingState() = runBlocking<Unit> {
        val coverA = buildAlbumArtPngBytes(warmAmber = true)
        val coverB = buildAlbumArtPngBytes(warmAmber = false)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/cover-a.png" -> MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "image/png")
                    .setBody(Buffer().write(coverA))
                "/cover-b.png" -> MockResponse().setResponseCode(200)
                    .addHeader("Content-Type", "image/png")
                    .setBody(Buffer().write(coverB))
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val activity = startIsolated()
            await("appReady") { true.takeIf { activity.appReady } }

            // 1) Settings -> 外观: verify Left/Right traversal across ALL 3 gallery preview cards -> rail.
            instrumentation.runOnMainSync {
                activity.updatePreference("theme", "gold")
                activity.updatePreference("galleryStyle", "architect")
                activity.updatePreference("reduceMotion", "false")
                activity.settingsViewModel.open("外观")
                activity.page = "plugins"
            }
            val firstThemeCard = await("first theme card") {
                nodes().filter { it.text?.toString() == "极夜暖金" }.firstNotNullOfOrNull { node ->
                    generateSequence(node) { it.parent }.firstOrNull { it.isClickable }
                }
            }
            assertTrue(firstThemeCard.performAction(AccessibilityNodeInfo.ACTION_FOCUS))
            label("极夜暖金", focused = true)

            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            label("建筑画框", focused = true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
            label("黑胶唱机", focused = true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
            label("静夜画报", focused = true)
            // Step left through all 3 cards back to left Settings rail ("外观")!
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
            label("黑胶唱机", focused = true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
            label("建筑画框", focused = true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
            label("外观", focused = true)

            // Re-enter and select "黑胶唱机"
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
            label("极夜暖金", focused = true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            label("建筑画框", focused = true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
            label("黑胶唱机", focused = true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            await("galleryStyle persisted to vinyl") { true.takeIf { activity.galleryStyle == "vinyl" } }

            // 2) Open Player: verify fast 25ms progress-rail flick accuracy (P1) AND live hint sync (#6)!
            val vocalSong = Song(
                "demo",
                JSONObject()
                    .put("id", "track-vinyl")
                    .put("title", "夜的第七章")
                    .put("artist", "周杰伦")
                    .put("album", "依然范特西")
                    .put("artwork", server.url("/cover-a.png").toString())
                    .put("duration", 180),
                "无损音源",
            )
            instrumentation.runOnMainSync {
                activity.queue = listOf(vocalSong)
                activity.queueIndex = 0
                activity.durationMs = 180_000L
                activity.positionMs = 30_000L
                activity.streamSeekable = true
                activity.streamFormat = "FLAC 24-bit / 96kHz"
                activity.playbackPhase = PlaybackPhase.Ready
                activity.playbackDetail = ""
                activity.lyrics = listOf(
                    LyricLine(88_000L, "1983年小巷 12月晴朗"),
                    LyricLine(94_000L, "如果邪恶 是华丽残酷的乐章"),
                    LyricLine(150_000L, "它的终场 我会亲手写上"),
                )
                activity.lyricStatus = LyricStatus.Ready
                activity.playing = true
                activity.playerOpen = true
            }
            val railNode = label("播放进度", focused = true)
            val railBounds = Rect().also(railNode::getBoundsInScreen)
            assertTrue("Rail must have valid width: $railBounds", railBounds.width() > 200)

            // Inject a sub-30ms swipe where MOVE stops at 52% and ACTION_UP jumps directly to 78% (P1-1)!
            val startX = railBounds.left + railBounds.width() * 0.18f
            val midX = railBounds.left + railBounds.width() * 0.52f
            val endX = railBounds.left + railBounds.width() * 0.78f
            val railY = railBounds.exactCenterY()
            val downAt = SystemClock.uptimeMillis()
            injectTouch(downAt, downAt, MotionEvent.ACTION_DOWN, startX, railY)
            injectTouch(downAt, downAt + 10L, MotionEvent.ACTION_MOVE, midX, railY)
            injectTouch(downAt, downAt + 20L, MotionEvent.ACTION_UP, endX, railY)

            val expectedSeekMs = (180_000L * 0.78).toLong() // 140_400ms (vs 52% = 93_600ms)
            await("fast drag commits terminal ACTION_UP coordinate ~78% ($expectedSeekMs ms)") {
                true.takeIf { abs(activity.positionMs - expectedSeekMs) <= 6_500L }
            }

            // Send hardware D-pad Up -> Right to natively exit touch mode back into TV remote focus on 画框!
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
            label("沉浸", focused = true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
            label("画框", focused = true)
            label("氛围画框 · 黑胶唱机")

            // Simulate Phone H5 changing galleryStyle while TV focus remains on 画框!
            instrumentation.runOnMainSync {
                activity.updatePreference("galleryStyle", "poster")
            }
            label("氛围画框 · 静夜画报")
            instrumentation.runOnMainSync {
                activity.updatePreference("galleryStyle", "vinyl")
            }
            label("氛围画框 · 黑胶唱机")

            // 3) Enter Vinyl gallery, then verify Poster (no clock/date + lyricStatus differentiation) & Architect (long orchestral artist)!
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            label("周杰伦 · 依然范特西")
            await("Vinyl clock date visible") {
                nodes().firstOrNull {
                    val t = it.text?.toString().orEmpty()
                    t.contains("月") && t.contains("日")
                }
            }

            // Switch to Poster ("静夜画报") and verify Crossfade settles with NO clock/date node!
            instrumentation.runOnMainSync {
                activity.updatePreference("galleryStyle", "poster")
            }
            await("Poster unmounts clock/date after Crossfade") {
                true.takeIf {
                    nodes().none {
                        val t = it.text?.toString().orEmpty()
                        t.contains("月") && t.contains("日")
                    }
                }
            }
            // Verify Poster distinguishes LyricStatus.Loading vs Error vs Empty (#7)!
            instrumentation.runOnMainSync {
                activity.lyrics = emptyList()
                activity.lyricStatus = LyricStatus.Loading
            }
            await("Poster loading hides premature 静听此刻") {
                true.takeIf { nodes().none { it.text?.toString() == "静听此刻" } }
            }
            instrumentation.runOnMainSync {
                activity.lyricStatus = LyricStatus.Error
            }
            label(LyricStatus.Error.message)
            instrumentation.runOnMainSync {
                activity.lyricStatus = LyricStatus.Empty("暂无歌词")
            }
            label("静听此刻")

            // Switch to Architect ("建筑画框") with a very long orchestral artist (#5) and verify song title stays wide & visible!
            val orchestralSong = Song(
                "demo",
                JSONObject()
                    .put("id", "track-orch")
                    .put("title", "第九交响曲")
                    .put("artist", "柏林爱乐乐团 / 赫伯特·冯·卡拉扬 / 维也纳歌唱协会合唱团 / 欧洲音乐节联合交响乐团")
                    .put("artwork", server.url("/cover-a.png").toString())
                    .put("duration", 420),
                "古典音源",
            )
            instrumentation.runOnMainSync {
                activity.queue = listOf(orchestralSong)
                activity.queueIndex = 0
                activity.updatePreference("galleryStyle", "architect")
            }
            await("Architect clock date restored") {
                nodes().firstOrNull {
                    val t = it.text?.toString().orEmpty()
                    t.contains("月") && t.contains("日")
                }
            }
            val titleNode = label("第九交响曲")
            val titleRect = Rect().also(titleNode::getBoundsInScreen)
            val minTitlePx = (60 * context.resources.displayMetrics.density).roundToInt()
            assertTrue("Song title must remain clearly visible alongside long artist: $titleRect", titleRect.width() >= minTitlePx)

            // Exit gallery back to Standard Player with Back key!
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            label("画框", focused = true)

            // 4) Verify Instrumental Quiet Breathing State & occluded semantics isolation in Immersion!
            val instSong = Song(
                "demo",
                JSONObject()
                    .put("id", "track-inst")
                    .put("title", "Merry Christmas Mr. Lawrence")
                    .put("artist", "坂本龙一")
                    .put("album", "1996")
                    .put("artwork", server.url("/cover-b.png").toString())
                    .put("duration", 276),
                "无损音源",
            )
            instrumentation.runOnMainSync {
                activity.queue = listOf(instSong)
                activity.queueIndex = 0
                activity.durationMs = 276_000L
                activity.positionMs = 92_000L
                activity.lyrics = emptyList()
                activity.lyricStatus = LyricStatus.Empty("纯音乐 · 暂无歌词")
                activity.playing = true
            }
            label("纯音乐 · 静听此刻")
            label("纯音乐 · 暂无歌词")

            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
            label("沉浸", focused = true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            await("Immersion foreground owns sole quiet-breathing accessibility node") {
                val matches = nodes().filter { it.text?.toString() == "纯音乐 · 静听此刻" }
                true.takeIf { matches.size == 1 }
            }
            label("纯音乐 · 暂无歌词")
        } finally {
            runCatching { server.shutdown() }
        }
    }

    @Test
    fun compact640x360AndScaledFont115NeverOverlapProgressRail() = runBlocking<Unit> {
        val activity = startIsolated()
        await("appReady") { true.takeIf { activity.appReady } }

        val song = Song(
            "local",
            JSONObject()
                .put("id", "compact-track")
                .put("title", "Merry Christmas Mr. Lawrence")
                .put("artist", "坂本龙一")
                .put("album", "1996")
                .put("duration", 276),
            "本地音乐",
        )
        val showPoster = mutableStateOf(false)
        val lyricState = mutableStateOf<LyricStatus>(LyricStatus.Empty("本地文件暂无歌词", local = true))
        val clockState = mutableLongStateOf(92_000L)

        instrumentation.runOnMainSync {
            activity.setContent {
                val base = LocalDensity.current
                val compactScaledDensity = Density(density = base.density, fontScale = 1.15f)
                CompositionLocalProvider(
                    LocalDensity provides compactScaledDensity,
                    LocalPrismColors provides prismColors("gold"),
                ) {
                    MaterialTheme {
                        Box(Modifier.size(640.dp, 360.dp), contentAlignment = Alignment.Center) {
                            val focus = remember { FocusRequester() }
                            if (!showPoster.value) {
                                Immersion(
                                    song = song,
                                    lyrics = emptyList(),
                                    lyricStatus = lyricState.value,
                                    showLyricPane = false,
                                    clock = clockState,
                                    lyricClock = clockState,
                                    duration = 276_000L,
                                    active = -1,
                                    sizes = lyricSizes("标准", immersion = true),
                                    subLyrics = true,
                                    playing = true,
                                    phase = PlaybackPhase.Ready,
                                    level = 0,
                                    barVisible = true,
                                    motion = false,
                                    focus = focus,
                                    onPlay = {},
                                    onInteraction = {},
                                    seekHint = "",
                                    message = "",
                                    canSeek = true,
                                    oledPixelShift = false,
                                )
                            } else {
                                AmbientGallery(
                                    song = song,
                                    lyrics = emptyList(),
                                    lyricStatus = lyricState.value,
                                    active = -1,
                                    clock = clockState,
                                    duration = 276_000L,
                                    playing = true,
                                    phase = PlaybackPhase.Ready,
                                    level = 0,
                                    barVisible = true,
                                    motion = false,
                                    focus = focus,
                                    onPlay = {},
                                    onInteraction = {},
                                    seekHint = "",
                                    message = "",
                                    canSeek = true,
                                    oledPixelShift = false,
                                    galleryStyle = GalleryStyle.Poster.id,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 1) Compact 640x360 @ 1.15x fontScale in Immersion ("本地文件暂无歌词"): must sit strictly above bottom deck!
        val immersionCaption = label("本地文件暂无歌词")
        val immersionClock = label("01:32")
        val immCapRect = Rect().also(immersionCaption::getBoundsInScreen)
        val immClockRect = Rect().also(immersionClock::getBoundsInScreen)
        val railClearancePx = (16 * context.resources.displayMetrics.density).roundToInt()
        assertTrue(
            "Immersion caption ($immCapRect) must sit cleanly above progress rail & clock ($immClockRect)",
            immCapRect.bottom <= immClockRect.top - railClearancePx,
        )

        // 2) Compact 640x360 @ 1.15x fontScale in Poster gallery ("静听此刻"): must also sit strictly above bottom deck!
        instrumentation.runOnMainSync {
            lyricState.value = LyricStatus.Empty("暂无歌词")
            showPoster.value = true
        }
        val posterCaption = label("静听此刻")
        val posterClock = label("01:32")
        val posterCapRect = Rect().also(posterCaption::getBoundsInScreen)
        val posterClockRect = Rect().also(posterClock::getBoundsInScreen)
        assertTrue(
            "Poster quiet caption ($posterCapRect) must sit cleanly above progress rail & clock ($posterClockRect)",
            posterCapRect.bottom <= posterClockRect.top - railClearancePx,
        )
    }

    @Test
    fun consecutiveFocusLossBackKeysDoNotStickSwallowedFlag() = runBlocking<Unit> {
        val activity = startIsolated()
        await("appReady") { true.takeIf { activity.appReady } }

        val backCount = AtomicInteger(0)
        instrumentation.runOnMainSync {
            activity.onBackPressedDispatcher.addCallback(
                activity,
                object : OnBackPressedCallback(true) {
                    override fun handleOnBackPressed() {
                        backCount.incrementAndGet()
                    }
                },
            )
        }

        val throwNoFocus: (KeyEvent) -> Boolean = {
            throw IllegalStateException("Event can't be processed because we do not have an active focus target.")
        }

        // First focus-loss BACK press (DOWN throws -> wakeKeys records BACK -> UP consumed by wakeKeys)
        instrumentation.runOnMainSync {
            val t1 = SystemClock.uptimeMillis()
            assertTrue(activity.handleActivityKeyEvent(KeyEvent(t1, t1, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK, 0), throwNoFocus))
            assertTrue(activity.handleActivityKeyEvent(KeyEvent(t1, t1 + 20L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, 0), throwNoFocus))
            assertFalse("swallowedBackDown must reset after wakeKeys absorbs ACTION_UP", activity.swallowedBackDown)
            assertFalse("observedBackDown must reset after wakeKeys absorbs ACTION_UP", activity.observedBackDown)
        }
        assertEquals(1, backCount.get())

        // Second consecutive focus-loss BACK press in the same window must still fire onBackPressed!
        instrumentation.runOnMainSync {
            val t2 = SystemClock.uptimeMillis()
            assertTrue(activity.handleActivityKeyEvent(KeyEvent(t2, t2, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK, 0), throwNoFocus))
            assertTrue(activity.handleActivityKeyEvent(KeyEvent(t2, t2 + 20L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, 0), throwNoFocus))
            assertFalse(activity.swallowedBackDown)
        }
        assertEquals("Second focus-loss BACK must not be eaten", 2, backCount.get())
    }

    @androidx.compose.runtime.Composable
    private fun PortraitPlayerSample(lyricSong: Song, sampleLyrics: List<LyricLine>, status: LyricStatus) {
        PrismPlayer(
            song = lyricSong,
            lyrics = if (status == LyricStatus.Ready) sampleLyrics else emptyList(),
            lyricStatus = status,
            position = { 30_000L },
            duration = 258_000L,
            playing = true,
            playMode = PlaybackMode.SEQUENTIAL,
            favorite = true,
            quality = "lossless",
            playingQuality = "lossless",
            queueIndex = 0,
            queueSize = 3,
            phase = PlaybackPhase.Ready,
            playbackDetail = "",
            streamFormat = "FLAC · 44.1 kHz · 920 kbps",
            streamSeekable = true,
            hasMv = false,
            readPosition = { 30_000L },
            onScreenOff = {},
            onBack = {},
            onPlay = {},
            onPrevious = {},
            onNext = {},
            onShuffle = {},
            onFavorite = {},
            onQueue = {},
            onMv = {},
            onSeek = {},
            onSongMenu = { _, _ -> },
            galleryStyle = "vinyl",
        )
    }

    @Test
    fun portraitCoverReservesLyricsWhileLoading() = runBlocking<Unit> {
        val activity = startIsolated()
        await("appReady") { true.takeIf { activity.appReady } }
        val song = Song("local", JSONObject().put("id", "preview").put("title", "预览测试"), "本地音乐")
        val status = mutableStateOf<LyricStatus>(LyricStatus.Loading)
        val lines = listOf(LyricLine(0L, "第一句"), LyricLine(31_000L, "下一句"))
        instrumentation.runOnMainSync {
            activity.setContent {
                CompositionLocalProvider(
                    LocalDensity provides Density(1f),
                    LocalDeviceProfile provides DeviceProfile(isTv = false, touchFirst = true, isHandset = true),
                    LocalPrismColors provides prismColors("porcelain"),
                ) {
                    MaterialTheme {
                        Box(Modifier.size(390.dp, 800.dp)) { PortraitPlayerSample(song, lines, status.value) }
                    }
                }
            }
        }
        label("歌词加载中")
        val before = Rect().also(label("预览测试")::getBoundsInScreen)
        instrumentation.runOnMainSync { status.value = LyricStatus.Ready }
        label("第一句")
        await("lyric skeleton dismissed") { true.takeIf { nodes().none { it.contentDescription == "歌词加载中" } } }
        val after = Rect().also(label("预览测试")::getBoundsInScreen)
        assertTrue("Title moved during lyric loading: $before / $after", abs(before.top - after.top) <= 2)
        instrumentation.runOnMainSync { status.value = LyricStatus.Loading }
        label("歌词加载中")
        instrumentation.runOnMainSync { status.value = LyricStatus.Empty("暂无歌词") }
        await("empty lyrics release preview") {
            Unit.takeIf { nodes().none { it.contentDescription == "歌词加载中" || it.contentDescription == "查看歌词" } }
        }
    }

    @Test
    fun carNarrowUltraWideAndTouchFullVisualLayoutsStayCompleteAndActionable() = runBlocking<Unit> {
        val activity = startIsolated()
        await("appReady") { true.takeIf { activity.appReady } }

        val symSong = Song(
            "local",
            JSONObject()
                .put("id", "sym-9")
                .put("title", "第九交响曲")
                .put("artist", "伦敦交响乐团 / 伦敦交响合唱团 / 维也纳爱乐乐团")
                .put("duration", 180),
            "本地音乐",
        )
        val scene = mutableStateOf("car_320_player")
        val touchPlaying = mutableStateOf(true)
        val touchNextCount = AtomicInteger(0)
        val clockState = mutableLongStateOf(30_000L)

        instrumentation.runOnMainSync {
            activity.setContent {
                val base = LocalDensity.current
                val touchCarProfile = DeviceProfile(isTv = false, touchFirst = true)
                CompositionLocalProvider(
                    LocalDeviceProfile provides touchCarProfile,
                    LocalPrismColors provides prismColors("gold"),
                ) {
                    MaterialTheme {
                        when (scene.value) {
                            "car_320_player" -> Box(Modifier.size(320.dp, 480.dp)) {
                                PrismPlayer(
                                    song = symSong,
                                    lyrics = emptyList(),
                                    lyricStatus = LyricStatus.Empty("纯音乐 · 暂无歌词"),
                                    position = { 30_000L },
                                    duration = 180_000L,
                                    playing = true,
                                    playMode = PlaybackMode.SEQUENTIAL,
                                    favorite = false,
                                    quality = "standard",
                                    playingQuality = "standard",
                                    queueIndex = 0,
                                    queueSize = 1,
                                    phase = PlaybackPhase.Ready,
                                    playbackDetail = "",
                                    streamFormat = "AAC · 44.1 kHz · 320 kbps",
                                    streamSeekable = true,
                                    hasMv = true,
                                    readPosition = { 30_000L },
                                    onScreenOff = {},
                                    onBack = {},
                                    onPlay = {},
                                    onPrevious = {},
                                    onNext = {},
                                    onShuffle = {},
                                    onFavorite = {},
                                    onQueue = {},
                                    onMv = {},
                                    onSeek = {},
                                    onSongMenu = { _, _ -> },
                                )
                            }
                            "car_960x300_player" -> Box(Modifier.size(960.dp, 300.dp)) {
                                PrismPlayer(
                                    song = symSong,
                                    lyrics = emptyList(),
                                    lyricStatus = LyricStatus.Empty("纯音乐 · 暂无歌词"),
                                    position = { 30_000L },
                                    duration = 180_000L,
                                    playing = true,
                                    playMode = PlaybackMode.SEQUENTIAL,
                                    favorite = false,
                                    quality = "standard",
                                    playingQuality = "standard",
                                    queueIndex = 0,
                                    queueSize = 1,
                                    phase = PlaybackPhase.Ready,
                                    playbackDetail = "",
                                    streamFormat = "AAC · 44.1 kHz · 320 kbps",
                                    streamSeekable = true,
                                    hasMv = false,
                                    readPosition = { 30_000L },
                                    onScreenOff = {},
                                    onBack = {},
                                    onPlay = {},
                                    onPrevious = {},
                                    onNext = {},
                                    onShuffle = {},
                                    onFavorite = {},
                                    onQueue = {},
                                    onMv = {},
                                    onSeek = {},
                                    onSongMenu = { _, _ -> },
                                )
                            }
                            "car_360_home_guide" -> Box(Modifier.size(340.dp, 600.dp)) {
                                HomeSourceGuide(
                                    installed = false,
                                    actionModifier = Modifier,
                                    helpModifier = Modifier,
                                    onAdd = {},
                                    onHelp = {},
                                )
                            }
                            "car_400_settings" -> CompositionLocalProvider(LocalPageBodyWidth provides 352.dp) {
                                Column(
                                    Modifier.size(220.dp, 540.dp).verticalScroll(rememberScrollState()),
                                ) {
                                    val entry = remember { FocusAnchor() }
                                    val rail = remember { FocusRequester() }
                                    val nav = remember { FocusRequester() }
                                    val mem = remember { mutableStateOf<FocusRequester?>(null) }
                                    AppearanceSettings(
                                        theme = "gold",
                                        customThemeUnlocked = false,
                                        customThemeHue = 195,
                                        galleryStyle = "vinyl",
                                        reduceMotion = false,
                                        oledPixelShift = true,
                                        playerIdleEnabled = false,
                                        playerIdleMinutes = 5,
                                        playerIdleAction = "gallery",
                                        entry = entry,
                                        rail = rail,
                                        pluginsFocus = nav,
                                        entryUpScrollsBack = Modifier,
                                        edgeToRail = Modifier,
                                        bodyFocusMemory = mem,
                                        updatePreference = { _, _ -> },
                                    )
                                }
                            }
                            "car_400_arch_gallery" -> CompositionLocalProvider(
                                LocalDensity provides Density(base.density, fontScale = 1.15f),
                            ) {
                                Box(Modifier.size(400.dp, 480.dp)) {
                                    val focus = remember { FocusRequester() }
                                    AmbientGallery(
                                        song = symSong,
                                        lyrics = emptyList(),
                                        lyricStatus = LyricStatus.Empty(),
                                        active = -1,
                                        clock = clockState,
                                        duration = 180_000L,
                                        playing = touchPlaying.value,
                                        phase = PlaybackPhase.Ready,
                                        level = 0,
                                        barVisible = true,
                                        motion = false,
                                        focus = focus,
                                        onPlay = { touchPlaying.value = !touchPlaying.value },
                                        onPrevious = {},
                                        onNext = { touchNextCount.incrementAndGet() },
                                        touchUi = true,
                                        onInteraction = {},
                                        seekHint = "",
                                        message = "",
                                        canSeek = true,
                                        oledPixelShift = false,
                                        galleryStyle = GalleryStyle.Architect.id,
                                    )
                                }
                            }
                            "phone_360_handset" -> CompositionLocalProvider(
                                LocalDeviceProfile provides DeviceProfile(isTv = false, touchFirst = true, isHandset = true),
                                LocalPageBodyWidth provides 332.dp,
                            ) {
                                val sections = remember { listOf("外观", "推荐", "音源", "播放", "关于") }
                                val activeSec = remember { mutableStateOf("外观") }
                                val secFocus = remember { sections.associateWith { FocusAnchor() } }
                                val secEntryFocus = remember { sections.associateWith { FocusAnchor() } }
                                val navTabs = remember {
                                    listOf("home", "search", "library", "discover", "plugins").map { it to FocusRequester() }
                                }
                                Column(Modifier.size(332.dp, 520.dp)) {
                                    PhoneFillButton("手机代填搜索词", onClick = {})
                                    Box(Modifier.weight(1f).fillMaxWidth()) {
                                        SettingsPage(
                                            sectionName = activeSec.value,
                                            sections = sections,
                                            settingsScroll = rememberScrollState(),
                                            navFocus = navTabs.last().second,
                                            sectionFocus = secFocus,
                                            sectionEntryFocus = secEntryFocus,
                                            selectSection = { activeSec.value = it },
                                        ) { edgeToRail, entryUpScrollsBack, _ ->
                                            val mem = remember { mutableStateOf<FocusRequester?>(null) }
                                            AppearanceSettings(
                                                theme = "gold",
                                                customThemeUnlocked = false,
                                                customThemeHue = 195,
                                                galleryStyle = "vinyl",
                                                reduceMotion = false,
                                                oledPixelShift = true,
                                                playerIdleEnabled = false,
                                                playerIdleMinutes = 5,
                                                playerIdleAction = "gallery",
                                                entry = secEntryFocus.getValue("外观"),
                                                rail = secFocus.getValue("外观").requester,
                                                pluginsFocus = navTabs.last().second,
                                                entryUpScrollsBack = entryUpScrollsBack,
                                                edgeToRail = edgeToRail,
                                                bodyFocusMemory = mem,
                                                updatePreference = { _, _ -> },
                                            )
                                        }
                                    }
                                    HandsetBottomNavBar(
                                        currentPage = "plugins",
                                        navTabs = navTabs,
                                        onSelectPage = {},
                                    )
                                }
                            }
                            "phone_playlist_and_dock" -> CompositionLocalProvider(
                                LocalDeviceProfile provides DeviceProfile(isTv = false, touchFirst = true, isHandset = true),
                                LocalPageBodyWidth provides 348.dp,
                            ) {
                                val navTabs = remember {
                                    listOf("home", "search", "library", "discover", "plugins").map { it to FocusRequester() }
                                }
                                val miniFocus = remember { FocusRequester() }
                                val activeTab = remember { mutableStateOf("discover") }
                                val sampleSongs = remember {
                                    listOf(
                                        Song("qq", JSONObject().put("id", "s1").put("title", "我好像在哪见过你").put("artist", "薛之谦").put("album", "初学者").put("duration", 268).put("mv", "m1"), "QQ音乐", symSong.artwork),
                                        Song("qq", JSONObject().put("id", "s2").put("title", "遗憾总是贯穿人生始终").put("artist", "供销社乐队").put("album", "遗憾总是贯穿人生").put("duration", 211), "QQ音乐", symSong.artwork),
                                        Song("qq", JSONObject().put("id", "s3").put("title", "可是我的人生遗憾才是常态").put("artist", "門图MOOTOO").put("album", "人生遗憾").put("duration", 190), "QQ音乐", symSong.artwork),
                                    )
                                }
                                Column(
                                    Modifier.size(376.dp, 540.dp).background(prismColors("gold").background),
                                ) {
                                    Column(
                                        Modifier.weight(1f).fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                                    ) {
                                        PrismDetailHero(
                                            title = "2026抖音超火超好听的粤语经典歌单",
                                            eyebrow = "推荐歌单",
                                            meta = "85 首 · QQ音乐",
                                            description = "",
                                            artwork = symSong.artwork,
                                            onBack = {},
                                        ) {
                                            PrismAction("播放全部", {}, primary = true, icon = "play")
                                            PrismAction("随机播放", {}, icon = "shuffle")
                                            PrismAction("收藏", {}, icon = "heart")
                                        }
                                        Spacer(Modifier.height(10.dp))
                                        PrismTrackHeader(showAlbum = true, showDuration = true)
                                        sampleSongs.forEachIndexed { idx, s ->
                                            PrismTrackRow(
                                                song = s,
                                                index = idx,
                                                onClick = {},
                                                qualityTag = "无损",
                                                showMv = true,
                                                favorite = idx == 0,
                                                onLongPress = {},
                                                showAlbum = true,
                                                showDuration = true,
                                            )
                                        }
                                    }
                                    HandsetDockedMiniPlayer(
                                        song = Song("wy", JSONObject().put("id", "m0").put("title", "有点甜").put("artist", "汪苏泷, BY2"), "网易云音乐", symSong.artwork),
                                        playing = true,
                                        qualityBadge = "无损 FLAC",
                                        playbackMessage = "",
                                        positionMs = { 62_000L },
                                        durationMs = { 211_000L },
                                        lyrics = emptyList(),
                                        lyricPosition = { 62_000L },
                                        showLyric = false,
                                        openFocus = miniFocus,
                                        onOpen = {},
                                        onTogglePlay = { touchPlaying.value = !touchPlaying.value },
                                        onOpenQueue = {},
                                    )
                                    HandsetBottomNavBar(
                                        currentPage = activeTab.value,
                                        navTabs = navTabs,
                                        onSelectPage = { activeTab.value = it },
                                    )
                                }
                            }
                            "phone_search_dock" -> CompositionLocalProvider(
                                LocalDeviceProfile provides DeviceProfile(isTv = false, touchFirst = true, isHandset = true),
                                LocalPageBodyWidth provides 348.dp,
                            ) {
                                val navTabs = remember {
                                    listOf("home", "search", "library", "discover", "plugins").map { it to FocusRequester() }
                                }
                                val miniFocus = remember { FocusRequester() }
                                val scope = rememberCoroutineScope()
                                val listState = rememberLazyListState()
                                val mem = remember { mutableStateOf<Triple<FocusRequester, Int, Int>?>(null) }
                                val spFocus = remember {
                                    SearchPageFocus(
                                        nav = navTabs[1].second,
                                        mini = miniFocus,
                                        input = FocusAnchor(),
                                        source = FocusAnchor(),
                                        chips = FocusAnchor(),
                                        results = FocusAnchor(),
                                        more = FocusAnchor(),
                                        list = listState,
                                        scope = scope,
                                        memory = mem,
                                        detailFor = { FocusRequester() },
                                        trackFor = { FocusRequester() },
                                        registerTrack = { _, _ -> },
                                        onFocused = {},
                                    )
                                }
                                val pluginsList = remember {
                                    listOf(
                                        tv.prism.sources.Plugin("wy", "https://example.test/wy.js", "", JSONObject().put("platform", "网易云音乐"), JSONObject()),
                                        tv.prism.sources.Plugin("qq", "https://example.test/qq.js", "", JSONObject().put("platform", "QQ音乐"), JSONObject()),
                                        tv.prism.sources.Plugin("qs", "https://example.test/qs.js", "", JSONObject().put("platform", "汽水音乐"), JSONObject()),
                                    )
                                }
                                val sampleSongs = remember {
                                    listOf(
                                        Song("wy", JSONObject().put("id", "r1").put("title", "遗憾总是贯穿人生始终").put("artist", "供销社乐队, 边缘").put("album", "遗憾总是贯穿人生始终").put("duration", 211), "网易云音乐", symSong.artwork),
                                        Song("wy", JSONObject().put("id", "r2").put("title", "可是我的人生遗憾才是常态").put("artist", "門图MOOTOO").put("album", "可是我的人生遗憾").put("duration", 190), "网易云音乐", symSong.artwork),
                                        Song("wy", JSONObject().put("id", "r3").put("title", "遗憾总是贯穿人生始终 2.0").put("artist", "卡铂").put("album", "遗憾总是贯穿人生").put("duration", 128), "网易云音乐", symSong.artwork),
                                    )
                                }
                                val draft = remember { mutableStateOf("遗憾总是贯穿人生") }
                                val selectedSrc = remember { mutableStateOf(setOf("wy")) }
                                val curType = remember { mutableStateOf("music") }
                                Column(
                                    Modifier.size(376.dp, 540.dp).background(prismColors("gold").background),
                                ) {
                                    Column(
                                        Modifier.weight(1f).fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                                    ) {
                                        HandsetPageTitleBar(page = "search")
                                        SearchInputAndFilters(
                                            keyword = draft.value,
                                            busy = false,
                                            actionBlocked = false,
                                            searchFiltersOpen = true,
                                            searchType = curType.value,
                                            searchSources = selectedSrc.value,
                                            searchTypeOptions = listOf("music" to "歌曲", "artist" to "歌手", "album" to "专辑", "sheet" to "歌单"),
                                            activePlugins = pluginsList,
                                            focus = spFocus,
                                            searchContentFocus = spFocus.results,
                                            clearHistoryFocus = FocusAnchor(),
                                            phoneFillFocus = FocusAnchor(),
                                            pageScope = scope,
                                            ime = null,
                                            resultMotion = false,
                                            shouldAutoFocus = { false },
                                            chipAnchor = { FocusAnchor() },
                                            chipRequester = { null },
                                            revealOnDown = { Modifier },
                                            onEditDraft = { draft.value = it },
                                            onShowFilters = {},
                                            onSubmitSearch = {},
                                            actions = SearchPageActions(
                                                submit = { _, _ -> },
                                                fallbackType = { t -> curType.value = t },
                                                changeType = { t, _ -> curType.value = t },
                                                selectSource = { selectedSrc.value = emptySet() },
                                                toggleSource = { id: String? ->
                                                    if (id != null) {
                                                        selectedSrc.value = if (id in selectedSrc.value) selectedSrc.value - id else selectedSrc.value + id
                                                    }
                                                },
                                                cancelResultsFocus = {},
                                                fillOnPhone = { _, _ -> },
                                                clearHistory = {},
                                                openRecentArtist = { _, _ -> },
                                                addSource = {},
                                                play = {},
                                                showTrackMenu = {},
                                                openEntity = { _, _ -> },
                                                showEntityMenu = { _, _, _ -> },
                                            ),
                                        )
                                        Spacer(Modifier.height(10.dp))
                                        sampleSongs.forEachIndexed { idx, s ->
                                            PrismTrackRow(
                                                song = s,
                                                index = idx,
                                                onClick = {},
                                                qualityTag = "无损",
                                                showMv = false,
                                                favorite = idx == 0,
                                                onLongPress = {},
                                                showAlbum = true,
                                                showDuration = true,
                                            )
                                        }
                                    }
                                    HandsetDockedMiniPlayer(
                                        song = Song("wy", JSONObject().put("id", "m0").put("title", "顺流逆流").put("artist", "蔡国权"), "网易云音乐", symSong.artwork),
                                        playing = false,
                                        qualityBadge = "无损 FLAC",
                                        playbackMessage = "",
                                        positionMs = { 2_000L },
                                        durationMs = { 211_000L },
                                        lyrics = emptyList(),
                                        lyricPosition = { 2_000L },
                                        showLyric = false,
                                        openFocus = miniFocus,
                                        onOpen = {},
                                        onTogglePlay = {},
                                        onOpenQueue = {},
                                    )
                                    HandsetBottomNavBar(
                                        currentPage = "search",
                                        navTabs = navTabs,
                                        onSelectPage = {},
                                    )
                                }
                            }
                            "phone_portrait_player" -> CompositionLocalProvider(
                                LocalDeviceProfile provides DeviceProfile(isTv = false, touchFirst = true, isHandset = true),
                            ) {
                                val lyricSong = remember {
                                    Song("wy", JSONObject().put("id", "ly1").put("title", "一眼万年").put("artist", "林俊杰"), "网易云音乐", symSong.artwork)
                                }
                                val sampleLyrics = remember {
                                    listOf(
                                        LyricLine(10_000L, "海岸线越让人流连"),
                                        LyricLine(15_000L, "总是美得越蜿蜒"),
                                        LyricLine(20_000L, "我们太倔强"),
                                        LyricLine(28_000L, "连天都不忍再反对"),
                                        LyricLine(35_000L, "深情一眼挚爱万年"),
                                        LyricLine(42_000L, "几度轮回恋恋不灭"),
                                    )
                                }
                                Box(Modifier.size(376.dp, 540.dp)) {
                                    PortraitPlayerSample(lyricSong, sampleLyrics, LyricStatus.Ready)
                                }
                            }
                        }
                    }
                }
            }
        }

        val density = context.resources.displayMetrics.density
        // A) 320x480 ultra-narrow player: triangle logo only (no "PrismAura" text), 画框 & 更多 unclipped, full metadata visible!
        val galleryIcon = label("画框")
        val moreDots = label("更多")
        assertTrue("PrismAura wordmark should collapse to triangle mark on 320dp", nodes().none { it.text?.toString() == "PrismAura" })
        val galleryRect = Rect().also(galleryIcon::getBoundsInScreen)
        val moreRect = Rect().also(moreDots::getBoundsInScreen)
        val minCirclePx = (32 * density).roundToInt()
        assertTrue("320dp top 画框 button must not be clipped: $galleryRect", galleryRect.width() >= minCirclePx)
        assertTrue("320dp bottom 更多 button must not be crushed: $moreRect", moreRect.width() >= minCirclePx)
        label("第九交响曲")
        label("AAC 320 kbps")
        label("纯音乐 · 静听此刻")

        // B) 960x300 ultra-wide short car player: quiet status pill must stay visible above progress rail!
        instrumentation.runOnMainSync { scene.value = "car_960x300_player" }
        instrumentation.waitForIdleSync()
        await("960x300 layout settled") {
            val rail = nodes().firstOrNull { it.contentDescription?.toString() == "播放进度" }
            val r = rail?.let { Rect().also(it::getBoundsInScreen) }
            true.takeIf { r != null && r.width() > (500 * density).roundToInt() }
        }
        val wideQuiet = label("纯音乐 · 静听此刻")
        val wideRail = label("播放进度")
        val wideQuietRect = Rect().also(wideQuiet::getBoundsInScreen)
        val wideRailRect = Rect().also(wideRail::getBoundsInScreen)
        assertTrue(
            "960x300 status pill ($wideQuietRect) must not be clipped or overlap rail ($wideRailRect)",
            wideQuietRect.height() >= (12 * density).roundToInt() && wideQuietRect.bottom <= wideRailRect.top,
        )

        // C) 340dp narrow HomeSourceGuide: both onboarding CTA buttons must render full width without vanishing!
        instrumentation.runOnMainSync { scene.value = "car_360_home_guide" }
        instrumentation.waitForIdleSync()
        label("先添加音源，开始听歌")
        val addBtn = label("添加音源")
        val helpBtn = label("我还没有音源")
        assertTrue("添加音源 button must be wide & unclipped", Rect().also(addBtn::getBoundsInScreen).width() >= (64 * density).roundToInt())
        assertTrue("我还没有音源 button must remain visible & unclipped", Rect().also(helpBtn::getBoundsInScreen).width() >= (80 * density).roundToInt())

        // D) 400dp narrow AppearanceSettings: stacked horizontal preview rows show full titles!
        instrumentation.runOnMainSync { scene.value = "car_400_settings" }
        instrumentation.waitForIdleSync()
        val goldNode = label("极夜暖金")
        val vinylNode = label("黑胶唱机")
        label("静夜画报")
        assertFalse("Stacked theme label must not truncate to ellipsis", goldNode.text?.toString().orEmpty().contains("…"))
        assertFalse("Stacked gallery label must not truncate to ellipsis", vinylNode.text?.toString().orEmpty().contains("…"))

        // E) 400dp @ 115% Architect gallery + Touch transport controls (P2-2, P2-4, P2-5)!
        instrumentation.runOnMainSync { scene.value = "car_400_arch_gallery" }
        instrumentation.waitForIdleSync()
        val archTitle = label("第九交响曲")
        assertTrue(
            "400dp @ 115% Architect title must remain wide & readable",
            Rect().also(archTitle::getBoundsInScreen).width() >= (72 * density).roundToInt(),
        )
        assertTrue(
            "Touch gallery must not display remote D-pad hint",
            nodes().none { it.text?.toString().orEmpty().contains("↑ ↓ 切歌") },
        )
        val pauseDeckBtn = label("暂停")
        val nextDeckBtn = label("下一首")
        val galleryClock = label("00:30")
        val pauseCenter = Rect().also(pauseDeckBtn::getBoundsInScreen)
        val clockRect = Rect().also(galleryClock::getBoundsInScreen)
        assertTrue(
            "Touch transport buttons ($pauseCenter) must sit in bottom thumb deck aligned with clock row ($clockRect), not top-right corner",
            abs(pauseCenter.centerY() - clockRect.centerY()) <= (24 * density).roundToInt(),
        )
        val tapTime = SystemClock.uptimeMillis()
        injectTouch(tapTime, tapTime, MotionEvent.ACTION_DOWN, pauseCenter.exactCenterX(), pauseCenter.exactCenterY())
        injectTouch(tapTime, tapTime + 15L, MotionEvent.ACTION_UP, pauseCenter.exactCenterX(), pauseCenter.exactCenterY())
        await("Touch pause button pauses playback in AmbientGallery") { true.takeIf { !touchPlaying.value } }
        label("已暂停 · 轻点继续")

        val nextCenter = Rect().also(nextDeckBtn::getBoundsInScreen)
        val tapNext = SystemClock.uptimeMillis()
        injectTouch(tapNext, tapNext, MotionEvent.ACTION_DOWN, nextCenter.exactCenterX(), nextCenter.exactCenterY())
        injectTouch(tapNext, tapNext + 15L, MotionEvent.ACTION_UP, nextCenter.exactCenterX(), nextCenter.exactCenterY())
        await("Touch next button advances track in AmbientGallery") { true.takeIf { touchNextCount.get() == 1 } }
        assertEquals(1, touchNextCount.get())

        // F) 360dp handset (isHandset = true): hides TV-helper QR entries and converts Settings rail to top strip!
        instrumentation.runOnMainSync { scene.value = "phone_360_handset" }
        instrumentation.waitForIdleSync()
        val appearanceChip = label("外观")
        val sourcesChip = label("音源")
        val goldRow = label("极夜暖金")
        val appearanceRect = Rect().also(appearanceChip::getBoundsInScreen)
        val sourcesRect = Rect().also(sourcesChip::getBoundsInScreen)
        val goldCardRect = Rect().also((goldRow.parent ?: goldRow)::getBoundsInScreen)
        assertTrue(
            "Handset Settings sections must arrange horizontally as top pill strip ($appearanceRect vs $sourcesRect)",
            abs(appearanceRect.centerY() - sourcesRect.centerY()) <= (10 * density).roundToInt() &&
                sourcesRect.left > appearanceRect.right,
        )
        assertTrue(
            "Handset Settings panel must render full-width below top section strip ($goldCardRect vs $appearanceRect)",
            goldCardRect.top >= appearanceRect.bottom && goldCardRect.width() >= (260 * density).roundToInt(),
        )
        assertTrue(
            "Handset mode must hide 手机遥控 & 手机代填搜索词 QR helpers",
            nodes().none {
                val desc = it.contentDescription?.toString().orEmpty()
                val txt = it.text?.toString().orEmpty()
                desc.contains("手机遥控") || txt == "手机遥控" || desc.contains("手机代填搜索词")
            },
        )

        // G) Handset playlist detail + mobile song rows + docked MiniPlayer + BottomNavBar!
        instrumentation.runOnMainSync { scene.value = "phone_playlist_and_dock" }
        instrumentation.waitForIdleSync()
        assertTrue(
            "Mobile track list must hide desktop table header '专辑'",
            nodes().none { it.text?.toString() == "专辑" },
        )
        val fullSongNode = label("我好像在哪见过你")
        assertFalse(
            "Mobile track row must show full song title without 2-char ellipsis",
            fullSongNode.text?.toString().orEmpty().startsWith("我好…"),
        )
        label("播放列表")
        label("有点甜")
        label("搜索")

        // G2) Handset search page + underline type tabs + horizontal source chips + full song rows + bottom dock!
        instrumentation.runOnMainSync { scene.value = "phone_search_dock" }
        instrumentation.waitForIdleSync()
        assertTrue(
            "Mobile search must never show vertical '可多选' hint tower",
            nodes().none { it.text?.toString().orEmpty().contains("可多选") },
        )
        label("遗憾总是贯穿人生始终")
        label("全部")
        label("网易云音乐")

        // H) Handset portrait player: lyrics view -> tap 封面 -> big cover view -> tap 查看歌词!
        instrumentation.runOnMainSync { scene.value = "phone_portrait_player" }
        instrumentation.waitForIdleSync()
        val coverToggle = label("封面")
        val coverRect = Rect().also(coverToggle::getBoundsInScreen)
        val tToggle = SystemClock.uptimeMillis()
        injectTouch(tToggle, tToggle, MotionEvent.ACTION_DOWN, coverRect.exactCenterX(), coverRect.exactCenterY())
        injectTouch(tToggle, tToggle + 15L, MotionEvent.ACTION_UP, coverRect.exactCenterX(), coverRect.exactCenterY())
        label("查看歌词")
        delay(550)
        val settledBackToLyrics = label("查看歌词")
        val backRect = Rect().also(settledBackToLyrics::getBoundsInScreen)
        val tBack = SystemClock.uptimeMillis()
        injectTouch(tBack, tBack, MotionEvent.ACTION_DOWN, backRect.exactCenterX(), backRect.exactCenterY())
        injectTouch(tBack, tBack + 15L, MotionEvent.ACTION_UP, backRect.exactCenterX(), backRect.exactCenterY())
        label("封面")
    }
}
