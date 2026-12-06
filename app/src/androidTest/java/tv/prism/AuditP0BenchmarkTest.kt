package tv.prism

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Instrumentation
import android.content.Context
import android.content.Context.MODE_PRIVATE
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.FrameMetrics
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Window
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.io.File
import java.io.FileOutputStream
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import tv.prism.catalog.SearchResultsPage
import tv.prism.catalog.SearchSuggestions
import tv.prism.library.LibraryState
import tv.prism.library.MusicLibrary
import tv.prism.library.MusicPlaylist
import tv.prism.library.SavedSubject
import tv.prism.library.Song
import tv.prism.lyrics.LyricLine
import tv.prism.lyrics.LyricStatus
import tv.prism.playback.MediaSourceCache
import tv.prism.sources.Plugin
import tv.prism.sources.PluginClient
import tv.prism.sources.PluginSources
import tv.prism.sources.Plugins
import tv.prism.sources.cachedAccountInfo
import tv.prism.ui.resolveDeviceProfile

/**
 * Isolated multi-device P0 benchmark & UI/UX visual evidence harness.
 * Runs identically on unmodified 0.12.0 baseline and post-optimization builds
 * without touching host user library, plugins, or SharedPreferences.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class AuditP0BenchmarkTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val targetContext get() = instrumentation.targetContext

    private companion object {
        const val TAG = "PrismAuditBench"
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

    private data class Stats(
        val n: Int,
        val avgMs: Double,
        val p50Ms: Double,
        val p95Ms: Double,
        val minMs: Double,
        val maxMs: Double,
    ) {
        fun format(): String = String.format(
            Locale.US,
            "n=%d avg=%.2fms p50=%.2fms p95=%.2fms min=%.2fms max=%.2fms",
            n, avgMs, p50Ms, p95Ms, minMs, maxMs,
        )
    }

    private fun computeStats(samples: List<Double>): Stats {
        require(samples.isNotEmpty())
        val sorted = samples.sorted()
        fun pct(q: Double): Double = sorted[((sorted.size - 1) * q).toInt().coerceIn(0, sorted.lastIndex)]
        return Stats(
            n = sorted.size,
            avgMs = sorted.sum() / sorted.size,
            p50Ms = pct(0.50),
            p95Ms = pct(0.95),
            minMs = sorted.first(),
            maxMs = sorted.last(),
        )
    }

    private fun report(line: String) {
        Log.i(TAG, line)
        val bundle = Bundle().apply {
            putString(Instrumentation.REPORT_KEY_STREAMRESULT, "\n[AUDIT] $line")
        }
        instrumentation.sendStatus(0, bundle)
    }

    private inline fun measureMs(block: () -> Unit): Double {
        val t0 = SystemClock.elapsedRealtimeNanos()
        block()
        return (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000.0
    }

    private suspend inline fun measureSuspendMs(block: suspend () -> Unit): Double {
        val t0 = SystemClock.elapsedRealtimeNanos()
        block()
        return (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000.0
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

    private fun runShell(cmd: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(cmd))
            .bufferedReader()
            .use { it.readText() }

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
        enableMotion: Boolean = false,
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

        val profile = resolveDeviceProfile(targetContext)
        instrumentation.setInTouchMode(profile.touchFirst)
        val id = "audit-bench-${UUID.randomUUID()}"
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
                activity.reduceMotion = !enableMotion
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
            return host
        } catch (e: Throwable) {
            host.close()
            throw e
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
            if (it.isFocused) "[${text} @ ${it.className}]" else text?.toString()
        }.take(40).toString()

    private suspend fun <T : Any> await(label: String, timeout: Long = 10_000, find: () -> T?): T {
        return withTimeout(timeout) {
            var match = find()
            while (match == null) {
                delay(25)
                match = find()
            }
            match
        }
    }

    private fun findLabelNode(name: String, focused: Boolean = false, all: List<AccessibilityNodeInfo> = nodes()): AccessibilityNodeInfo? {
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

    private fun injectTouchEvent(downTime: Long, eventTime: Long, action: Int, x: Float, y: Float) {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
        val coords = arrayOf(
            MotionEvent.PointerCoords().apply {
                this.x = x
                this.y = y
                pressure = if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) 0f else 1f
                size = 1f
            },
        )
        val ev = MotionEvent.obtain(downTime, eventTime, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        try {
            instrumentation.uiAutomation.injectInputEvent(ev, true)
        } finally {
            ev.recycle()
        }
    }

    private fun injectMouseEvent(downTime: Long, eventTime: Long, action: Int, x: Float, y: Float, buttonState: Int = 0) {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE })
        val coords = arrayOf(
            MotionEvent.PointerCoords().apply {
                this.x = x
                this.y = y
                pressure = if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) 1f else 0f
                size = 1f
            },
        )
        val ev = MotionEvent.obtain(downTime, eventTime, action, 1, props, coords, 0, buttonState, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
        try {
            instrumentation.uiAutomation.injectInputEvent(ev, true)
        } finally {
            ev.recycle()
        }
    }

    private fun saveScreenshot(name: String) {
        val outDir = File(targetContext.cacheDir, "audit_shots").apply { mkdirs() }
        val bmp: Bitmap? = instrumentation.uiAutomation.takeScreenshot()
        checkNotNull(bmp) { "takeScreenshot returned null for $name" }
        try {
            FileOutputStream(File(outDir, "$name.png")).use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        } finally {
            bmp.recycle()
        }
        report("SAVED_SHOT: $name.png (${outDir.absolutePath}/$name.png)")
    }

    private fun makeSyntheticSongs(count: Int, prefix: String = "bench"): List<Song> =
        (0 until count).map { idx ->
            val sourceField = if (idx % 2 == 0) "自建曲库 · 高解析音频 #$idx" else "https://cdn.example.invalid/music/$idx.flac"
            Song(
                pluginId = "demo-source-${idx % 4}",
                sourceName = if (idx % 3 == 0) "云端音源 ${idx % 4}" else "",
                data = JSONObject()
                    .put("id", "$prefix-song-$idx")
                    .put("title", "测试极光交响曲 No.$idx")
                    .put("artist", "棱镜乐团 ${idx % 80}")
                    .put("album", "星云精选辑 Vol.${idx % 40}")
                    .put("artwork", "https://img.example.invalid/cover/${idx % 300}/album_cover_$idx.jpg?size=512&fmt=webp")
                    .put("source", sourceField)
                    .put("platform", if (idx % 5 == 0) "自定义音源空间 $idx" else "")
                    .put("duration", 215 + (idx % 90)),
            )
        }

    private fun makeLargePluginSource(targetBytes: Int, name: String): String {
        val header = """
            const metaName = "$name";
            module.exports = {
              platform: "$name",
              version: "1.0.0",
              supportedSearchType: ["music", "album", "artist", "sheet"],
              async search(query, page, type) {
                if (query === "BIG_PAYLOAD") {
                  const list = [];
                  for (let i = 0; i < 1500; i++) {
                    list.push({
                      id: "big-" + i,
                      title: "大型榜单曲目 " + i + " · 极光测试声场",
                      artist: "测试艺术家 " + (i % 60),
                      album: "年度发烧大碟 Vol." + (i % 30),
                      artwork: "https://img.example.invalid/big/" + i + ".jpg",
                      duration: 240
                    });
                  }
                  return { isEnd: true, data: list };
                }
                return { isEnd: true, data: [{ id: "s1", title: "测试曲 " + query, artist: "歌手", duration: 200 }] };
              },
              async getHotSearch() {
                return ["极光夜曲", "测试交响", "深空电台", "星际漫游", "无损精选", "棱镜现场"];
              },
              async getMediaSource(item, quality) {
                return { url: "https://audio.example.invalid/stream/" + item.id + ".mp3", maxAge: 600 };
              }
            };
        """.trimIndent()
        val padLen = (targetBytes - header.length - 16).coerceAtLeast(32)
        val pad = "/*P" + "x".repeat(padLen) + "*/"
        return "$header\n$pad\n"
    }

    @Test
    fun b01_multiEndPerformanceBenchmarks(): Unit = runBlocking {
        val profile = resolveDeviceProfile(targetContext)
        report("DEVICE_ENV: model=${Build.MODEL} sdk=${Build.VERSION.SDK_INT} isTv=${profile.isTv} touchFirst=${profile.touchFirst} dm=${targetContext.resources.displayMetrics.widthPixels}x${targetContext.resources.displayMetrics.heightPixels}@${targetContext.resources.displayMetrics.density}")

        // 1. SearchSuggestions.local() with 2,000 songs across favorites/recent/playlists
        val songs2000 = makeSyntheticSongs(2_000)
        val playlists20 = songs2000.chunked(100).mapIndexed { idx, chunk ->
            MusicPlaylist(id = "pl-$idx", name = "精选歌单 $idx", songs = chunk)
        }
        val subjects50 = (0 until 50).map { idx ->
            SavedSubject(
                pluginId = "demo-source-0",
                kind = if (idx % 2 == 0) "artist" else "album",
                data = JSONObject().put("id", "sub-$idx").put("title", "收藏主题 $idx")
                    .put("artwork", "https://img.example.invalid/sub/$idx.jpg"),
            )
        }
        val libState2000 = LibraryState(
            favorites = songs2000.take(500),
            recent = songs2000.subList(500, 600),
            playlists = playlists20,
            subjects = subjects50,
        )
        // Warmup 2x
        repeat(2) { SearchSuggestions.local("music", libState2000) }
        val s1Samples = (1..20).map {
            measureMs {
                val res = SearchSuggestions.local("music", libState2000)
                check(res.size == 12)
            }
        }
        report("P1_SEARCH_SUGGESTIONS_LOCAL_2000: ${computeStats(s1Samples).format()}")

        // 2. MusicPlatform.forSong across 1,000 songs (mix of custom strings & URLs)
        val songs1000 = songs2000.take(1_000)
        repeat(2) { songs1000.forEach { it.platform; it.sourceLabel } }
        val s2Samples = (1..20).map {
            measureMs {
                var nonEmpty = 0
                for (song in songs1000) {
                    if (song.sourceLabel.isNotEmpty()) nonEmpty++
                }
                check(nonEmpty == 1_000)
            }
        }
        report("P2_MUSIC_PLATFORM_IDENTIFY_1000: ${computeStats(s2Samples).format()}")

        // 3. MediaSourceCache 1MB plugin.source miss + write + hit with 130 files in cache dir
        val cacheTmp = File(targetContext.cacheDir, "bench-msc-${UUID.randomUUID()}").apply { mkdirs() }
        val createdPluginHashes = mutableListOf<String>()
        try {
            val cache = MediaSourceCache(cacheTmp)
            val bigSource1Mb = makeLargePluginSource(1_024 * 1024, "CacheBench1MB")
            val bigPlugin = Plugin(
                id = "bench-cache-plugin",
                url = "https://example.invalid/cache1m.js",
                source = bigSource1Mb,
                metadata = JSONObject().put("platform", "CacheBench1MB"),
                variables = JSONObject().put("region", "cn"),
            )
            // Pre-populate 130 cache files with distinct past mtimes so 0.12.0 does not self-evict on mtime ties
            val rev = cache.revision(bigPlugin.id)
            val nowMs = System.currentTimeMillis()
            val exp = nowMs + 600_000L
            for (i in 0 until 130) {
                cache.write(bigPlugin, songs2000[i], "standard", JSONObject().put("url", "https://audio.example.invalid/$i.mp3"), rev, exp)
            }
            cacheTmp.listFiles()?.forEachIndexed { idx, f ->
                f.setLastModified(nowMs - (200 - idx) * 1_000L)
            }
            val s3Samples = (130 until 150).map { idx ->
                val song = songs2000[idx]
                measureSuspendMs {
                    val miss = cache.read(bigPlugin, song, "flac")
                    check(miss == null)
                    cache.write(bigPlugin, song, "flac", JSONObject().put("url", "https://audio.example.invalid/$idx.flac"), rev, exp)
                    val hit = cache.read(bigPlugin, song, "flac")
                    check(hit != null)
                }
            }
            report("P3_MEDIA_SOURCE_CACHE_1MB_RW (miss+write+hit @ 130 files): ${computeStats(s3Samples).format()}")
        } finally {
            cacheTmp.deleteRecursively()
        }

        // Launch isolated Activity with 2,000-song library & 2 synthetic plugins for Main-thread & UI frame benchmarks
        val pluginSrc640 = makeLargePluginSource(640 * 1024, "PrismBenchSource")
        createdPluginHashes += PluginSources.acquire(targetContext, pluginSrc640)
        val host = launchIsolated(enableMotion = true) { plugins, library, _ ->
            val imported = plugins.importSource(pluginSrc640, "https://example.invalid/prism-bench.js")
            assertFalse("Import failed: ${imported.message}", imported.failed)
            for (chunkIdx in 0 until 10) {
                library.create("压测歌单 $chunkIdx", songs2000.subList(chunkIdx * 200, (chunkIdx + 1) * 200))
            }
            songs2000.take(300).forEach {
                // Batch populate favorites via restore/create or initial 40 toggles
            }
        }
        try {
            val activePlugin = host.plugins.state.value.plugins.first()

            // 4. MusicLibrary.record(song) Main-Thread synchronous stall time (with 2,000 songs in playlists)
            // Measure how long Dispatchers.Main stays blocked when record() is launched on Main.immediate!
            val s4MainStall = mutableListOf<Double>()
            val s4Total = mutableListOf<Double>()
            for (i in 0 until 15) {
                val track = songs2000[1500 + i]
                var mainSyncMs = 0.0
                val totalMs = measureSuspendMs {
                    val job = withContext(Dispatchers.Main) {
                        val tSync0 = SystemClock.elapsedRealtimeNanos()
                        val launched = async(Dispatchers.Main.immediate) {
                            host.library.record(track)
                        }
                        mainSyncMs = (SystemClock.elapsedRealtimeNanos() - tSync0) / 1_000_000.0
                        launched
                    }
                    job.await()
                }
                if (i >= 3) { // skip first 3 warmup
                    s4MainStall += mainSyncMs
                    s4Total += totalMs
                }
            }
            report("P4_LIBRARY_RECORD_MAIN_STALL_2000: ${computeStats(s4MainStall).format()} | total=${computeStats(s4Total).format()}")

            // 5. PluginClient.call large JSON (1,500-song response ~320KB) Main-thread stall
            // Warm worker first
            host.plugins.client.call(activePlugin.source, activePlugin.variables, "search", JSONArray().put("warm").put(1).put("music"), activePlugin.id)
            val s5MainStall = mutableListOf<Double>()
            val s5Total = mutableListOf<Double>()
            for (i in 0 until 10) {
                var maxMainTickGapMs = 0.0
                val sampling = kotlinx.coroutines.CompletableDeferred<Unit>()
                val ticker = async(Dispatchers.Main) {
                    var last = SystemClock.elapsedRealtimeNanos()
                    while (!sampling.isCompleted) {
                        delay(2)
                        val now = SystemClock.elapsedRealtimeNanos()
                        val gap = (now - last) / 1_000_000.0
                        if (gap > maxMainTickGapMs) maxMainTickGapMs = gap
                        last = now
                    }
                }
                val callMs = measureSuspendMs {
                    val res = host.plugins.client.call(
                        activePlugin.source,
                        activePlugin.variables,
                        "search",
                        JSONArray().put("BIG_PAYLOAD").put(1).put("music"),
                        activePlugin.id,
                    ) as JSONObject
                    check(res.getJSONArray("data").length() == 1500)
                }
                sampling.complete(Unit)
                ticker.await()
                if (i >= 2) {
                    s5MainStall += maxMainTickGapMs
                    s5Total += callMs
                }
            }
            report("P5_PLUGIN_LARGE_JSON_1500_SONGS: mainMaxGap=${computeStats(s5MainStall).format()} | callTotal=${computeStats(s5Total).format()}")

            // 6. PhoneRemote snapshot Main-thread blocking latency (200 queue + 200 search results)
            withContext(Dispatchers.Main) {
                host.activity.queue = songs2000.take(200)
                host.activity.queueIndex = 0
                host.activity.searchViewModel.setPage(SearchResultsPage(songs = songs2000.subList(200, 400)))
                host.activity.searchTerm = "极光"
            }
            repeat(2) {
                withContext(Dispatchers.Main) { host.activity.phoneSnapshot("PrismBenchSource", 1) }
            }
            val s6Samples = (1..20).map {
                withContext(Dispatchers.Main) {
                    measureMs {
                        val snap = host.activity.phoneSnapshot("PrismBenchSource", 1)
                        check(snap.length > 10_000)
                    }
                }
            }
            report("P6_PHONE_SNAPSHOT_MAIN_THREAD (200q+200s): ${computeStats(s6Samples).format()}")

            // 7. End-to-end Tab Switch Cold-Mount & FrameMetrics (home -> search -> library -> home)
            withContext(Dispatchers.Main) {
                host.activity.searchTerm = ""
                host.activity.searchViewModel.editDraft("")
                host.activity.searchViewModel.setPage(SearchResultsPage())
                host.activity.page = "home"
            }
            delay(300)
            val frameTotalMs = CopyOnWriteArrayList<Double>()
            val frameMeasureLayoutMs = CopyOnWriteArrayList<Double>()
            val frameHandler = Handler(Looper.getMainLooper())
            val listener = if (Build.VERSION.SDK_INT >= 24) {
                Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
                    val total = metrics.getMetric(FrameMetrics.TOTAL_DURATION) / 1_000_000.0
                    val layout = metrics.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION) / 1_000_000.0
                    if (total > 0.1 && total < 5_000.0) {
                        frameTotalMs += total
                        frameMeasureLayoutMs += layout
                    }
                }
            } else null

            if (Build.VERSION.SDK_INT >= 24 && listener != null) {
                withContext(Dispatchers.Main) {
                    host.activity.window.addOnFrameMetricsAvailableListener(listener, frameHandler)
                }
            }
            val searchMountWallMs = mutableListOf<Double>()
            val libraryMountWallMs = mutableListOf<Double>()
            try {
                for (cycle in 0 until 8) {
                    withContext(Dispatchers.Main) { host.activity.page = "home" }
                    await("home mounted") { findLabelNode("继续播放") ?: findLabelNode("首页") }
                    delay(120)

                    val tSearch0 = SystemClock.elapsedRealtimeNanos()
                    withContext(Dispatchers.Main) { host.activity.page = "search" }
                    await("search mounted") { findLabelNode("热搜与最近") ?: findLabelNode("全部音源") }
                    val tSearchMs = (SystemClock.elapsedRealtimeNanos() - tSearch0) / 1_000_000.0
                    if (cycle >= 1) searchMountWallMs += tSearchMs
                    delay(160)

                    val tLib0 = SystemClock.elapsedRealtimeNanos()
                    withContext(Dispatchers.Main) { host.activity.page = "library" }
                    await("library mounted") { findLabelNode("最近") }
                    val tLibMs = (SystemClock.elapsedRealtimeNanos() - tLib0) / 1_000_000.0
                    if (cycle >= 1) libraryMountWallMs += tLibMs
                    delay(160)
                }
            } finally {
                if (Build.VERSION.SDK_INT >= 24 && listener != null) {
                    withContext(Dispatchers.Main) {
                        host.activity.window.removeOnFrameMetricsAvailableListener(listener)
                    }
                }
            }
            val jankFrames = frameTotalMs.count { it > 16.67 }
            val severeJankFrames = frameTotalMs.count { it > 33.33 }
            report("P7A_TAB_COLD_MOUNT_SEARCH_WALL: ${computeStats(searchMountWallMs).format()}")
            report("P7B_TAB_COLD_MOUNT_LIBRARY_WALL: ${computeStats(libraryMountWallMs).format()}")
            if (frameTotalMs.isNotEmpty()) {
                report(
                    String.format(
                        Locale.US,
                        "P7C_TAB_SWITCH_FRAME_METRICS: frames=%d jank(>16.7ms)=%d (%.1f%%) severe(>33.3ms)=%d total=[%s] layout=[%s]",
                        frameTotalMs.size,
                        jankFrames,
                        jankFrames * 100.0 / frameTotalMs.size,
                        severeJankFrames,
                        computeStats(frameTotalMs).format(),
                        computeStats(frameMeasureLayoutMs).format(),
                    ),
                )
            }

            // 8. D-pad 50ms hardware key-repeat acceptance test on TopNavigation (TV / Keyboard mode)
            instrumentation.setInTouchMode(false)
            delay(100)
            var acceptedRepeats = 0
            withContext(Dispatchers.Main) {
                val baseTime = SystemClock.uptimeMillis()
                host.activity.dispatchKeyEvent(KeyEvent(baseTime, baseTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, 0))
                for (rep in 1..12) {
                    val evTime = baseTime + 400L + rep * 50L
                    val beforeLast = host.activity.lastDirectionRepeatAt
                    host.activity.dispatchKeyEvent(KeyEvent(baseTime, evTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, rep))
                    if (host.activity.lastDirectionRepeatAt != beforeLast) acceptedRepeats++
                }
                val endTime = baseTime + 400L + 13 * 50L
                host.activity.dispatchKeyEvent(KeyEvent(baseTime, endTime, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT, 0))
            }
            report("P8_DPAD_50MS_REPEAT_ACCEPTANCE: accepted=$acceptedRepeats/12 (${String.format(Locale.US, "%.1f", acceptedRepeats / 0.6)} steps/sec)")
        } finally {
            host.close()
            val sourcesDir = File(targetContext.filesDir, "plugin-sources")
            createdPluginHashes.forEach { sha -> File(sourcesDir, "$sha.js").delete() }
        }
    }

    @Test
    fun b02_captureMultiEndUiBaselineAndRegressionShots(): Unit = runBlocking {
        val profile = resolveDeviceProfile(targetContext)
        val prefix = if (profile.isTv) "tv" else "touch"
        val demoSongs = (1..8).map { idx ->
            Song(
                pluginId = "demo",
                sourceName = "棱镜示范源",
                data = JSONObject()
                    .put("id", "ui-song-$idx")
                    .put("title", "极光夜曲 · 第${idx}乐章")
                    .put("artist", "Prism Ensemble")
                    .put("album", "Aurora Sessions")
                    .put("duration", 248),
            )
        }
        val pluginSrc = makeLargePluginSource(4_096, "棱镜示范源")
        val sha = PluginSources.acquire(targetContext, pluginSrc)
        val host = launchIsolated(enableMotion = false) { plugins, library, _ ->
            plugins.importSource(pluginSrc, "https://example.invalid/ui-demo.js")
            library.create("夜晚爵士精选", demoSongs)
            demoSongs.take(4).forEach { library.toggleFavorite(it) }
        }
        try {
            withContext(Dispatchers.Main) {
                host.activity.queue = demoSongs
                host.activity.queueIndex = 0
                host.activity.durationMs = 248_000L
                host.activity.positionMs = 86_000L
                host.activity.streamSeekable = true
                host.activity.lyrics = listOf(
                    LyricLine(0L, "夜色漫过静谧海岸"),
                    LyricLine(80_000L, "极光在天际缓缓铺展", "Aurora unfolds across the horizon"),
                    LyricLine(120_000L, "每一道光都是回响"),
                )
                host.activity.lyricStatus = LyricStatus.Ready
                host.activity.lyricFontLevel = "小"
                host.activity.status = ""
            }
            delay(250)

            if (profile.isTv) {
                // TV Shot 1a: Dark gold theme — press-hold on non-playing Row 2 ("极光夜曲 · 第2乐章")
                instrumentation.setInTouchMode(false)
                withContext(Dispatchers.Main) {
                    host.activity.theme = "gold"
                    host.activity.page = "library"
                }
                val rowNode = await("song row 2 on library") { findLabelNode("极光夜曲 · 第2乐章") }
                val rowRect = Rect().also { rowNode.getBoundsInScreen(it) }
                // Move hover away first, then press-hold via touch so hover doesn't mask press feedback!
                val down1 = SystemClock.uptimeMillis()
                injectTouchEvent(down1, down1, MotionEvent.ACTION_DOWN, rowRect.centerX().toFloat(), rowRect.centerY().toFloat())
                delay(120)
                saveScreenshot("${prefix}_01_dark_row_press_hold")
                val up1 = SystemClock.uptimeMillis()
                injectTouchEvent(down1, up1, MotionEvent.ACTION_CANCEL, rowRect.centerX().toFloat(), rowRect.centerY().toFloat())
                delay(120)

                // TV Shot 1b: Primary gold pill ("播放全部") press-hold (muddy 30% black vs clean press)
                val playAllNode = await("播放全部 button") { findLabelNode("播放全部") }
                val playAllRect = Rect().also { playAllNode.getBoundsInScreen(it) }
                val down1b = SystemClock.uptimeMillis()
                injectTouchEvent(down1b, down1b, MotionEvent.ACTION_DOWN, playAllRect.centerX().toFloat(), playAllRect.centerY().toFloat())
                delay(120)
                saveScreenshot("${prefix}_01b_gold_primary_press_hold")
                injectTouchEvent(down1b, SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, playAllRect.centerX().toFloat(), playAllRect.centerY().toFloat())
                delay(120)

                // TV Shot 2: Light porcelain theme — QueueDialog circular close button press-hold (square black leak check)
                withContext(Dispatchers.Main) {
                    host.activity.theme = "porcelain"
                    host.activity.playerOpen = false
                    host.activity.queueOpen = true
                }
                val closeNode = await("queue close button") { findLabelNode("关闭播放列表") }
                val closeRect = Rect().also { closeNode.getBoundsInScreen(it) }
                val down2 = SystemClock.uptimeMillis()
                injectMouseEvent(down2, down2, MotionEvent.ACTION_HOVER_MOVE, closeRect.centerX().toFloat(), closeRect.centerY().toFloat())
                injectMouseEvent(down2, down2, MotionEvent.ACTION_DOWN, closeRect.centerX().toFloat(), closeRect.centerY().toFloat(), MotionEvent.BUTTON_PRIMARY)
                delay(120)
                saveScreenshot("${prefix}_02_porcelain_close_press_hold")
                val up2 = SystemClock.uptimeMillis()
                injectMouseEvent(down2, up2, MotionEvent.ACTION_CANCEL, closeRect.centerX().toFloat(), closeRect.centerY().toFloat(), 0)

                // Reset back to gold & test air-mouse clicking "搜索" while D-pad focus was on "首页"
                withContext(Dispatchers.Main) {
                    host.activity.queueOpen = false
                    host.activity.theme = "gold"
                    host.activity.page = "home"
                }
                delay(200)
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
                delay(120)
                val homeTab = await("首页 tab") { findLabelNode("首页") }
                val homeFocusOwner = generateSequence(homeTab) { it.parent }.firstOrNull { it.isFocusable }
                homeFocusOwner?.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                delay(120)
                // Enter touch mode or click "搜索" via pointer to observe underline tracking
                val searchTab = await("搜索 tab") { findLabelNode("搜索") }
                val searchRect = Rect().also { searchTab.getBoundsInScreen(it) }
                val down3 = SystemClock.uptimeMillis()
                injectMouseEvent(down3, down3, MotionEvent.ACTION_HOVER_MOVE, searchRect.centerX().toFloat(), searchRect.centerY().toFloat())
                injectMouseEvent(down3, down3, MotionEvent.ACTION_DOWN, searchRect.centerX().toFloat(), searchRect.centerY().toFloat(), MotionEvent.BUTTON_PRIMARY)
                val up3 = SystemClock.uptimeMillis() + 20
                injectMouseEvent(down3, up3, MotionEvent.ACTION_UP, searchRect.centerX().toFloat(), searchRect.centerY().toFloat(), 0)
                delay(250)
                // Move mouse away so hover doesn't mask stuck focus
                injectMouseEvent(up3 + 50, up3 + 50, MotionEvent.ACTION_HOVER_EXIT, 10f, 10f, 0)
                delay(120)
                saveScreenshot("${prefix}_03_airmouse_tab_click_search")

                // TV Shot 4: Touch-enabled TV / scrcpy fullscreen player tap — check if top-left "返回" button appears
                withContext(Dispatchers.Main) {
                    host.activity.playerOpen = true
                }
                delay(300)
                val tTouchTv = SystemClock.uptimeMillis()
                injectTouchEvent(tTouchTv, tTouchTv, MotionEvent.ACTION_DOWN, 960f, 540f)
                injectTouchEvent(tTouchTv, tTouchTv + 20, MotionEvent.ACTION_UP, 960f, 540f)
                delay(200)
                val tvTouchHasBack = findLabelNode("返回") != null
                report("UX_OBSERVED_TV_TOUCH_PLAYER_BACK_VISIBLE: $tvTouchHasBack")
                saveScreenshot("${prefix}_04_touch_on_tv_player_back")
            } else {
                // Touch / Tablet / Car visual & UX checks
                instrumentation.setInTouchMode(true)
                val initTap = SystemClock.uptimeMillis()
                injectTouchEvent(initTap, initTap, MotionEvent.ACTION_DOWN, 16f, 200f)
                injectTouchEvent(initTap, initTap + 20, MotionEvent.ACTION_UP, 16f, 200f)
                delay(150)

                // Touch Shot 1: Fullscreen Player in InputMode.Touch (check spurious TV focus ring + D-pad hint copy)
                withContext(Dispatchers.Main) {
                    host.activity.theme = "gold"
                    host.activity.playerOpen = true
                }
                delay(300)
                val remoteHintOnTouch = nodes().any {
                    val t = it.text?.toString().orEmpty()
                    t.contains("← →") || t.contains("确定暂停")
                }
                report("UX_OBSERVED_TOUCH_PLAYER_REMOTE_HINT: $remoteHintOnTouch")
                saveScreenshot("${prefix}_01_player_touch_initial")

                // Touch Shot 2: PlayerMenu -> 歌词 submenu stepper ("字号: 小") & header tap click-through check
                val moreNode = await("player more button") { findLabelNode("更多") }
                val moreRect = Rect().also { moreNode.getBoundsInScreen(it) }
                val tMore = SystemClock.uptimeMillis()
                injectTouchEvent(tMore, tMore, MotionEvent.ACTION_DOWN, moreRect.centerX().toFloat(), moreRect.centerY().toFloat())
                injectTouchEvent(tMore, tMore + 20, MotionEvent.ACTION_UP, moreRect.centerX().toFloat(), moreRect.centerY().toFloat())
                val lyricRow = await("歌词 menu row") { findLabelNode("歌词") }
                val lyricRect = Rect().also { lyricRow.getBoundsInScreen(it) }
                val tLyric = SystemClock.uptimeMillis()
                injectTouchEvent(tLyric, tLyric, MotionEvent.ACTION_DOWN, lyricRect.centerX().toFloat(), lyricRect.centerY().toFloat())
                injectTouchEvent(tLyric, tLyric + 20, MotionEvent.ACTION_UP, lyricRect.centerX().toFloat(), lyricRect.centerY().toFloat())
                await("字号 row") { findLabelNode("字号") }
                delay(180)
                saveScreenshot("${prefix}_02_playermenu_lyric_stepper")

                // Test tapping PlayerMenu header title ("歌词") — should NOT dismiss menu!
                val headerNode = nodes().filter { it.text?.toString() == "歌词" }.minByOrNull {
                    Rect().also(it::getBoundsInScreen).top
                }
                if (headerNode != null) {
                    val hRect = Rect().also { headerNode.getBoundsInScreen(it) }
                    // Tap inside the header title bar (Modifier.weight(1f)) without hitting the trailing close icon
                    val tapX = hRect.centerX().toFloat()
                    val tapY = hRect.centerY().toFloat()
                    val tHead = SystemClock.uptimeMillis()
                    injectTouchEvent(tHead, tHead, MotionEvent.ACTION_DOWN, tapX, tapY)
                    injectTouchEvent(tHead, tHead + 20, MotionEvent.ACTION_UP, tapX, tapY)
                    delay(250)
                }
                val menuStillOpen = findLabelNode("字号") != null
                report("UX_OBSERVED_PLAYERMENU_SURVIVED_HEADER_TAP: $menuStillOpen")
                saveScreenshot("${prefix}_03_playermenu_after_header_tap")

                // Touch Shot 3: QueueDialog row trailing action & header click-through check
                withContext(Dispatchers.Main) {
                    host.activity.playerOpen = false
                    host.activity.queueOpen = true
                }
                val queueHeader = await("接下来播放 header") { findLabelNode("接下来播放") }
                delay(420)
                saveScreenshot("${prefix}_04_queue_drawer_before_header_tap")

                val qRect = Rect().also { queueHeader.getBoundsInScreen(it) }
                val tQueueHead = SystemClock.uptimeMillis()
                injectTouchEvent(tQueueHead, tQueueHead, MotionEvent.ACTION_DOWN, qRect.centerX().toFloat(), qRect.centerY().toFloat())
                injectTouchEvent(tQueueHead, tQueueHead + 20, MotionEvent.ACTION_UP, qRect.centerX().toFloat(), qRect.centerY().toFloat())
                delay(300)
                val queueSurvivedHeaderTap = host.activity.queueOpen
                report("UX_OBSERVED_QUEUE_SURVIVED_HEADER_TAP: $queueSurvivedHeaderTap")
                saveScreenshot("${prefix}_05_queue_drawer_after_header_tap")

                // Touch Shot 4: Light porcelain close button press-hold on touch
                withContext(Dispatchers.Main) {
                    host.activity.theme = "porcelain"
                    host.activity.queueOpen = true
                }
                val touchClose = await("关闭播放列表") { findLabelNode("关闭播放列表") }
                delay(420)
                val tcRect = Rect().also { touchClose.getBoundsInScreen(it) }
                val tHold = SystemClock.uptimeMillis()
                injectTouchEvent(tHold, tHold, MotionEvent.ACTION_DOWN, tcRect.centerX().toFloat(), tcRect.centerY().toFloat())
                delay(120)
                saveScreenshot("${prefix}_06_porcelain_close_press_hold")
                injectTouchEvent(tHold, SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, tcRect.centerX().toFloat(), tcRect.centerY().toFloat())
            }
        } finally {
            host.close()
        }

        if (!profile.isTv) {
            try {
                runShell("wm size 1024x440")
                runShell("wm density 160")
                delay(300)
                val carHost = launchIsolated(enableMotion = false) { plugins, library, _ ->
                    plugins.importSource(pluginSrc, "https://example.invalid/ui-demo-car.js")
                    library.create("车载歌单", demoSongs)
                }
                try {
                    instrumentation.setInTouchMode(true)
                    val tapCar = SystemClock.uptimeMillis()
                    injectTouchEvent(tapCar, tapCar, MotionEvent.ACTION_DOWN, 16f, 120f)
                    injectTouchEvent(tapCar, tapCar + 20, MotionEvent.ACTION_UP, 16f, 120f)
                    withContext(Dispatchers.Main) {
                        carHost.activity.queue = demoSongs
                        carHost.activity.queueIndex = 0
                        carHost.activity.durationMs = 248_000L
                        carHost.activity.positionMs = 86_000L
                        carHost.activity.streamSeekable = true
                        carHost.activity.lyrics = listOf(
                            LyricLine(0L, "夜色漫过静谧海岸"),
                            LyricLine(80_000L, "极光在天际缓缓铺展", "Aurora unfolds across the horizon"),
                        )
                        carHost.activity.lyricStatus = LyricStatus.Ready
                        carHost.activity.status = ""
                        carHost.activity.playerOpen = true
                    }
                    delay(350)
                    saveScreenshot("car_07_player_1024x440")
                } finally {
                    carHost.close()
                }
            } finally {
                runShell("wm size reset")
                runShell("wm density reset")
                delay(250)
                File(targetContext.filesDir, "plugin-sources/$sha.js").delete()
            }
        } else {
            File(targetContext.filesDir, "plugin-sources/$sha.js").delete()
        }
    }
}
