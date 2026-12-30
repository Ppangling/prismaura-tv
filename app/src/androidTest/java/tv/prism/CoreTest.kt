package tv.prism

import tv.prism.library.toBackupJson

import tv.prism.sources.Plugin

import tv.prism.catalog.matchesSearchHistory

import tv.prism.updates.AppUpdates
import tv.prism.catalog.Discovery
import tv.prism.catalog.availableSearchTypes
import tv.prism.catalog.mergeBrowseDetailMetadata
import tv.prism.ui.settings.importHints
import tv.prism.library.LibraryState
import tv.prism.lyrics.LyricPayload
import tv.prism.lyrics.LyricWord
import tv.prism.lyrics.Lyrics
import tv.prism.library.MusicLibrary
import tv.prism.library.RestoreJournal
import tv.prism.sources.MusicPlatform
import tv.prism.remote.PhoneInput
import tv.prism.playback.PinnedSources
import tv.prism.playback.PlaybackService
import tv.prism.playback.ClearKeyManagerCache
import tv.prism.playback.SafeRedirectHttpDataSource
import tv.prism.playback.configureServiceMediaItems
import tv.prism.playback.shouldStripCredentialsOnRedirect
import tv.prism.playback.QMC_EKEY_EXTRA
import tv.prism.playback.CENC_KEY_EXTRA
import tv.prism.playback.headStartRace
import tv.prism.playback.RaceOutcome
import tv.prism.playback.RaceResult
import androidx.media3.datasource.DataSpec
import okhttp3.HttpUrl.Companion.toHttpUrl
import tv.prism.sources.AccountFeedEntryEligibility
import tv.prism.sources.AccountFeedType
import tv.prism.sources.AccountStatus
import tv.prism.sources.CallPriority
import tv.prism.sources.PluginAccountInfo
import tv.prism.sources.PluginClient
import tv.prism.sources.PluginCookies
import tv.prism.sources.Plugins
import tv.prism.sources.PriorityGate
import tv.prism.sources.loadPluginPage
import tv.prism.sources.priorityForMethod
import tv.prism.sources.accountFeedEligibility
import tv.prism.sources.accountFeedRevision
import tv.prism.sources.accountFeedSessionRevision
import tv.prism.sources.accountFeedStateVersion
import tv.prism.sources.cachedAccountFeed
import tv.prism.sources.clearAccountFeeds
import tv.prism.sources.clearAllAccountFeeds
import tv.prism.sources.fetchAccountFeed
import tv.prism.sources.fetchPersonalRadarBatch
import tv.prism.sources.markAccountFeedSessionConfirmed
import tv.prism.sources.needsLoginAccountFeedPlugins
import tv.prism.sources.readyAccountFeedPlugins
import tv.prism.playback.ResumeStore
import tv.prism.library.SavedSubject
import tv.prism.catalog.SearchResultsPage
import tv.prism.catalog.SearchSession
import tv.prism.catalog.SearchSuggestions
import tv.prism.catalog.SearchUpdate
import tv.prism.ui.SearchViewModel
import tv.prism.library.Song
import tv.prism.sources.SourcePlatforms
import tv.prism.playback.VideoQualityOption
import tv.prism.playback.audioMediaItem
import tv.prism.updates.compareVersions
import tv.prism.ui.playback.lyricWordProgress
import tv.prism.ui.widgets.isValidArtworkUrl
import tv.prism.ui.widgets.resolveCollectionArtworks
import tv.prism.lyrics.forDisplay
import tv.prism.lyrics.lineIndexAt
import tv.prism.playback.qualityAttempts
import tv.prism.playback.qualityOptions
import tv.prism.playback.videoSource
import tv.prism.sources.PluginsState
import tv.prism.sources.isCredentialKey
import tv.prism.playback.ACTION_OPEN_PLAYER
import tv.prism.playback.ActiveQueue
import tv.prism.playback.EXTRA_OPEN_PLAYER
import tv.prism.playback.songMediaMetadata

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Context.MODE_PRIVATE
import android.content.ContextWrapper
import android.content.Intent
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import android.os.Bundle
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

import tv.prism.sources.accountInfoState
import tv.prism.sources.cachedAccountInfo
import tv.prism.sources.clearAccountInfo
import tv.prism.sources.putAccountInfo
@RunWith(AndroidJUnit4::class)
class CoreTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun isolatedContext(): Context = object : ContextWrapper(context) {
        private val dir = File(context.cacheDir, "plugin-test-${UUID.randomUUID()}").apply { mkdirs() }
        override fun getFilesDir(): File = dir
    }

    @Test fun searchHistoryMatchesPinyinInitialsAndText() {
        assertEquals(android.os.Build.VERSION.SDK_INT >= 29, matchesSearchHistory("周杰伦", "zjl"))
        assertEquals(android.os.Build.VERSION.SDK_INT >= 29, matchesSearchHistory("周杰伦", "zhoujie"))
        assertTrue(matchesSearchHistory("周杰伦", "杰伦"))
        assertTrue(matchesSearchHistory("Hello", "ell"))
        assertFalse(matchesSearchHistory("周杰伦", "xyz"))
    }

    @Test fun fmDeduplicatesSourcesAndPrefersUnheardTracks() {
        fun song(id: Int, source: String = "one") = Song(source, JSONObject().put("id", id).put("title", "歌曲$id").put("artist", "歌手"))
        val local = (1..100).map { song(it) }
        val full = Discovery.radio(local, (101..200).map { song(it) } + song(1, "two"), kotlin.random.Random(1))
        assertEquals(60, full.size)
        assertEquals(20, full.count { it.data.optInt("id") > 100 })
        assertEquals(full.size, full.map(Discovery::radioIdentity).toSet().size)
        val recent = listOf(Discovery.radioIdentity(song(1)), Discovery.radioIdentity(song(2)))
        val batch = Discovery.radio(local.take(3), listOf(song(1, "two"), song(4)), kotlin.random.Random(1),
            recent = recent, excluded = setOf(Discovery.radioIdentity(song(3))))
        assertEquals(4, batch.first().data.optInt("id"))
        assertFalse(batch.any { it.data.optInt("id") == 3 })
        assertEquals(batch.size, batch.map(Discovery::radioIdentity).toSet().size)
    }

    @Test fun hotSuggestionsValidateObjectsAndKeepTypesSeparate() {
        val items = SearchSuggestions.parse(JSONArray().put("  热搜词  ").put("   ").put(JSONObject().put("title", 123))
            .put(JSONObject().put("title", "  热门歌手  ").put("keyword", "搜索词").put("artwork", "file:///private/photo"))
            .put(JSONObject().put("title", "专辑").put("artwork", "https://example.test/cover.png")), "来源")
        assertEquals(3, items.size)
        assertEquals("热搜词", items.first().keyword)
        assertEquals("搜索词", items[1].keyword)
        assertEquals("", items[1].artwork)
        assertEquals("https://example.test/cover.png", items.last().artwork)
        val library = LibraryState(favorites = listOf(Song("p", JSONObject().put("id", "1").put("title", "歌曲名").put("artist", "歌手名").put("album", "专辑名"))))
        assertEquals(listOf("歌手名"), SearchSuggestions.local("artist", library).map { it.title })
        assertEquals(listOf("专辑名"), SearchSuggestions.local("album", library).map { it.title })
        assertTrue(SearchSuggestions.local("sheet", library).isEmpty())
    }

    @Test fun verticalListsNavigateUncomposedRowsAndReturnFromMini() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val libraryField = MainActivity::class.java.getDeclaredField("library").apply { isAccessible = true }
        val originalRepository = libraryField.get(activity) as MusicLibrary
        val repository = MusicLibrary(isolatedContext())
        val state = repository.state as kotlinx.coroutines.flow.MutableStateFlow<LibraryState>
        val original = state.value
        fun nodes(root: android.view.accessibility.AccessibilityNodeInfo?): List<android.view.accessibility.AccessibilityNodeInfo> {
            val result = mutableListOf<android.view.accessibility.AccessibilityNodeInfo>()
            root?.let { result.add(it) }
            var index = 0
            while (index < result.size) {
                val node = result[index++]
                for (i in 0 until node.childCount) node.getChild(i)?.let { result.add(it) }
            }
            return result
        }
        suspend fun awaitNode(description: String, predicate: (android.view.accessibility.AccessibilityNodeInfo) -> Boolean): android.view.accessibility.AccessibilityNodeInfo {
            return try {
                withTimeout(5000) {
                    var found: android.view.accessibility.AccessibilityNodeInfo?
                    do {
                        // Resetting the service info clears cached nodes, including focus before a scroll.
                        instrumentation.uiAutomation.serviceInfo = instrumentation.uiAutomation.serviceInfo
                        found = nodes(instrumentation.uiAutomation.rootInActiveWindow).firstOrNull(predicate)
                        if (found == null) delay(50)
                    } while (found == null)
                    requireNotNull(found)
                }
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
                    File(context.cacheDir, "navigation-failure.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                }
                val visible = nodes(instrumentation.uiAutomation.rootInActiveWindow)
                val focus = visible.filter { it.isFocused }.flatMap { nodes(it) }.mapNotNull { it.text ?: it.contentDescription }
                throw AssertionError("Expected $description; focused=$focus; visible=${visible.mapNotNull { it.text }.take(40)}", e)
            }
        }
        fun hasLabel(node: android.view.accessibility.AccessibilityNodeInfo, label: String): Boolean {
            val labels = nodes(node).mapNotNull { (it.text ?: it.contentDescription)?.toString() }
            return label in labels || labels.joinToString(" ") == label
        }
        suspend fun focused(label: String) = awaitNode("focus on $label") { node ->
            node.isFocused && hasLabel(node, label)
        }
        suspend fun key(code: Int, label: String) {
            instrumentation.sendKeyDownUpSync(code)
            focused(label)
        }
        try {
            instrumentation.runOnMainSync {
                libraryField.set(activity, repository)
                state.value = original.copy(subjects = (0 until 14).map { index ->
                    SavedSubject("fixture", "album", JSONObject().put("id", index).put("title", "验证专辑 $index"))
                })
                (activity as MainActivity).page = "library"
            }
            val tab = awaitNode("album tab") { node -> node.isFocusable && hasLabel(node, "专辑 14") }
            assertTrue(tab.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_FOCUS))
            focused("专辑 14")
            key(android.view.KeyEvent.KEYCODE_DPAD_DOWN, "验证专辑 0")
            key(android.view.KeyEvent.KEYCODE_DPAD_UP, "专辑 14")
            key(android.view.KeyEvent.KEYCODE_DPAD_DOWN, "验证专辑 0")
            for (i in 1..5) key(android.view.KeyEvent.KEYCODE_DPAD_RIGHT, "验证专辑 $i")
            key(android.view.KeyEvent.KEYCODE_DPAD_DOWN, "验证专辑 11")
            key(android.view.KeyEvent.KEYCODE_DPAD_DOWN, "验证专辑 13")
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
            awaitNode("mini player after albums") { node -> node.isFocused && nodes(node).any {
                it.contentDescription?.toString() in listOf("打开正在播放", "搜索音乐")
            } }
            key(android.view.KeyEvent.KEYCODE_DPAD_UP, "验证专辑 13")
            key(android.view.KeyEvent.KEYCODE_DPAD_UP, "验证专辑 7")
            // Enter the page first, then deliver the results while the search field owns focus.
            instrumentation.runOnMainSync {
                (activity as MainActivity).page = "search"
            }
            val searchField = awaitNode("search input") { it.className == "android.widget.EditText" }
            assertTrue(searchField.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_FOCUS))
            awaitNode("focus on search input") { it.className == "android.widget.EditText" && it.isFocused }
            instrumentation.runOnMainSync {
                val search = androidx.lifecycle.ViewModelProvider.create(activity as MainActivity)[SearchViewModel::class]
                search.setTerm("验证歌曲")
                search.setPage(SearchResultsPage(songs = (0 until 15).map {
                    Song("fixture", JSONObject().put("id", it).put("title", "验证歌曲 $it"))
                }))
                activity.focusSearchResults = true
            }
            focused("验证歌曲 0")
            for (i in 1..14) key(android.view.KeyEvent.KEYCODE_DPAD_DOWN, "验证歌曲 $i")
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
            awaitNode("mini player after songs") { node -> node.isFocused && nodes(node).any {
                it.contentDescription?.toString() in listOf("打开正在播放", "搜索音乐")
            } }
            key(android.view.KeyEvent.KEYCODE_DPAD_UP, "验证歌曲 14")
            instrumentation.runOnMainSync {
                val search = androidx.lifecycle.ViewModelProvider.create(activity as MainActivity)[SearchViewModel::class]
                search.setPage(SearchResultsPage(search.state.value.songs, nextPages = mapOf("fixture" to 2)))
            }
            delay(100) // Let Compose apply the injected pagination state before the next key.
            key(android.view.KeyEvent.KEYCODE_DPAD_DOWN, "加载更多")
            key(android.view.KeyEvent.KEYCODE_DPAD_UP, "验证歌曲 14")
            // Focusing 加载更多 and receiving newly appended songs lands focus on the first new record (15).
            key(android.view.KeyEvent.KEYCODE_DPAD_DOWN, "加载更多")
            instrumentation.runOnMainSync {
                val search = androidx.lifecycle.ViewModelProvider.create(activity as MainActivity)[SearchViewModel::class]
                val appended = (0 until 18).map {
                    Song("fixture", JSONObject().put("id", it).put("title", "验证歌曲 $it"))
                }
                search.setPage(SearchResultsPage(songs = appended, nextPages = mapOf("fixture" to 3)))
            }
            focused("验证歌曲 15")
            for (i in 16..17) key(android.view.KeyEvent.KEYCODE_DPAD_DOWN, "验证歌曲 $i")
            key(android.view.KeyEvent.KEYCODE_DPAD_DOWN, "加载更多")
            // Pressing OK on 加载更多 when no more records are returned lands focus on the last record (17).
            key(android.view.KeyEvent.KEYCODE_DPAD_CENTER, "验证歌曲 17")
        } finally {
            instrumentation.runOnMainSync { activity.finish(); libraryField.set(activity, originalRepository) }
        }
    }

    @Test fun mvExtensionOnlyAcceptsExplicitNetworkVideoUrls() {
        assertTrue(Song("plugin", JSONObject().put("mvId", "12345")).hasMv)
        assertFalse(Song("plugin", JSONObject().put("mvId", "")).hasMv)
        assertNull(videoSource("https://example.test/video"))
        assertNull(videoSource(JSONObject().put("url", "file:///sdcard/video.mp4")))
        assertNull(videoSource(JSONObject().put("url", "https://user:pass@example.test/video.mp4")))
    }

    @Test fun mvAndQualityContracts() {
        val plugin = Plugin("p", "", "", JSONObject().put("supportedQualities", JSONArray(listOf("128k", "320k", "flac", "hires"))), JSONObject())
        val song = Song("p", JSONObject().put("id", "one").put("mvId", "123").put("qualities", JSONObject().put("128k", JSONObject()).put("flac", JSONObject())))
        assertTrue(song.hasMv)
        assertEquals(listOf("128k", "flac"), qualityOptions(plugin, song))
        assertEquals(listOf("flac", "128k"), qualityAttempts(qualityOptions(plugin, song), "super"))

        // Preserve all plugin-declared extended/custom quality keys (e.g. 96k, master, vinyl) without allowlist dropping.
        val biliPlugin = Plugin("bili", "", "", JSONObject().put("supportedQualities", JSONArray(listOf("96k", "192k"))), JSONObject())
        val biliSong = Song("bili", JSONObject().put("id", "BV1test"))
        assertEquals(listOf("96k", "192k"), qualityOptions(biliPlugin, biliSong))
        assertEquals(listOf("96k"), qualityAttempts(qualityOptions(biliPlugin, biliSong), "low"))
        assertEquals(listOf("192k", "96k"), qualityAttempts(qualityOptions(biliPlugin, biliSong), "high"))
        assertEquals(listOf("192k", "96k"), qualityAttempts(qualityOptions(biliPlugin, biliSong), "super"))
        assertEquals("96 kbps", tv.prism.playback.audioQualityLabel("96k"))

        val masterPlugin = Plugin(
            "qq", "", "",
            JSONObject().put("supportedQualities", JSONArray(listOf("128k", "320k", "vinyl", "flac", "hires", "master", "atmos"))),
            JSONObject(),
        )
        val masterSong = Song("qq", JSONObject().put("id", "qq-1"))
        val masterOpts = qualityOptions(masterPlugin, masterSong)
        assertEquals(listOf("128k", "320k", "vinyl", "flac", "hires", "atmos", "master"), masterOpts)
        assertEquals(masterOpts, tv.prism.playback.qualityLadder(masterPlugin, masterSong))
        assertEquals(listOf("master", "atmos", "hires", "flac", "vinyl", "320k", "128k"), qualityAttempts(masterOpts, "super"))
        assertEquals(listOf("320k", "128k"), qualityAttempts(masterOpts, "high"))
        assertEquals(listOf("128k"), qualityAttempts(masterOpts, "standard"))
        assertEquals("vinyl", tv.prism.playback.audioQualityLabel("vinyl"))

        // Classic MusicFree plugin without supportedQualities keeps standard 4-tier fallback.
        val classicPlugin = Plugin("mf", "", "", JSONObject(), JSONObject())
        val classicSong = Song("mf", JSONObject().put("id", "mf-1"))
        assertEquals(listOf("low", "standard", "high", "super"), qualityOptions(classicPlugin, classicSong))
        assertEquals(listOf("low", "standard"), qualityAttempts(qualityOptions(classicPlugin, classicSong), "low"))
        assertFalse(Song("p", JSONObject().put("mv", 0)).hasMv)
        val source = videoSource(JSONObject().put("url", "https://example.com/video").put("headers", JSONObject().put("Referer", "https://example.com/").put("Invalid Header", "bad")))!!
        assertEquals("https://example.com/", source.headers["Referer"])
        assertFalse(source.headers.containsKey("Invalid Header"))
        assertNull(videoSource(JSONObject().put("url", "https://user:pass@example.com/video")))
        val qqMapped = videoSource(JSONObject().put("urls", JSONObject()
            .put("10", "https://example.com/240.mp4")
            .put("40", "https://example.com/720.mp4")
            .put("50", "https://example.com/1080.mp4")))!!
        assertEquals("https://example.com/1080.mp4", qqMapped.url)
        val bitrateMapped = videoSource(JSONObject().put("brs", JSONObject()
            .put("960000", "https://example.com/960k.mp4")
            .put("1080000", "https://example.com/1080k.mp4")))!!
        assertEquals("https://example.com/1080k.mp4", bitrateMapped.url)
        val wrapped = videoSource(JSONObject().put("data", JSONObject().put("sources", JSONArray()
            .put(JSONObject().put("resolution", "1280x720").put("url", "https://example.com/720p.mp4"))
            .put(JSONObject().put("resolution", "1920x1080").put("url", "https://example.com/1080p.mp4"))
            .put(JSONObject().put("quality", "4k").put("url", "https://example.com/4k.mp4")))))!!
        assertEquals("https://example.com/4k.mp4", wrapped.url)
    }

    @Test fun padaoMvQualitySelectionDefaultsTo1080pAndSupportsExplicitSwitch() = runBlocking {
        val repository = Plugins(isolatedContext(), PluginClient(context))
        val script = """
            module.exports = {
                platform: '酷我音乐',
                supportedVideoQualities: ['240p', '360p', '720p', '1080p'],
                async getMvSource(song, quality) {
                    if (song.privateField !== 'original') throw Error('missing private data');
                    const q = quality || '360p';
                    return {
                        url: 'https://mv.example.test/' + q + '.mp4',
                        videoQuality: q,
                        backupUrls: ['https://bak.example.test/' + q + '.mp4'],
                        availableVideoQualities: [
                            { key: '480p', label: '标清 480P', height: 480 },
                            { key: '720p', label: '高清 720P', height: 720 },
                            { key: '1080p', label: '超清 1080P', height: 1080 }
                        ]
                    };
                }
            };
        """.trimIndent()
        val sync = repository.importSource(script)
        assertFalse(sync.message, sync.failed)
        val plugin = repository.state.value.plugins.single()
        val library = MusicLibrary(isolatedContext())
        library.toggleFavorite(plugin.song(JSONObject().put("id", "kuwo-1").put("mvId", "mv-99")
            .put("title", "晴天").put("privateField", "original")))
        val song = library.state.value.favorites.single()
        library.toggleFavorite(song)
        val best = withContext(Dispatchers.Main) { repository.resolveVideo(song)!! }
        assertEquals("https://mv.example.test/1080p.mp4", best.url)
        assertEquals("1080p", best.quality)
        assertEquals(listOf("https://bak.example.test/1080p.mp4"), best.backupUrls)
        assertEquals(listOf("480p", "720p", "1080p"), best.availableQualities.map { it.key })
        assertEquals("720p", repository.resolveVideo(song, preferredQuality = "720p")?.quality)
        val switched = repository.resolveVideo(song, preferredQuality = "720p", selectedQuality = "480p")!!
        assertEquals("https://mv.example.test/480p.mp4", switched.url)
        assertEquals("480p", switched.quality)
        val matchedPreference = repository.resolveVideo(song, preferredQuality = "480p")!!
        assertEquals("https://mv.example.test/360p.mp4", matchedPreference.url)
        assertEquals("360p", matchedPreference.quality)
        library.close()
        assertTrue(isCredentialKey("qqCookie"))
        assertTrue(isCredentialKey("qqAuthst"))
        assertTrue(isCredentialKey("sessionid"))
        assertTrue(isCredentialKey("hywCardKey"))
        assertTrue(isCredentialKey("music_ck"))
        assertFalse(isCredentialKey("qishuiPcTrack"))
        assertFalse(isCredentialKey("qishuiH5Track"))
    }

    @Test fun brandedQrCodeWithCenterEmblemDecodesCleanly() {
        val payloads = listOf(
            "https://tv-music.240524.xyz/",
            "http://192.168.5.88:41234/2e96abb565ca5491106a8abdc8dd24a491631a8f45b7c976#search",
            "https://plugins.example.test/musicfree/subscriptions/long-path/v1/main.json",
        )
        val reader = com.google.zxing.qrcode.QRCodeReader()
        payloads.forEach { payload ->
            val bitmap = tv.prism.remote.qrCodeBitmap(payload, size = 320, reserveCenter = true)
            val canvas = android.graphics.Canvas(bitmap)
            val badgePaint = android.graphics.Paint().apply { color = 0xFF121317.toInt() }
            val half = 28f
            val cx = bitmap.width / 2f
            val cy = bitmap.height / 2f
            canvas.drawRect(cx - half, cy - half, cx + half, cy + half, badgePaint)
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val source = com.google.zxing.RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
            val binary = com.google.zxing.BinaryBitmap(com.google.zxing.common.HybridBinarizer(source))
            val decoded = reader.decode(binary).text
            assertEquals("Failed to decode branded QR for $payload", payload, decoded)
            reader.reset()
        }
    }

    @Test fun pluginSearchPreservesTrackIdForMediaLookup() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            val api = server.url("/api").toString()
            val source = """
                const axios = require('axios');
                module.exports = {
                    platform: 'Mock fixture',
                    async search(query) {
                        const response = await axios.get('$api', {params: {query}});
                        return {data: response.data, isEnd: true};
                    },
                    async getMediaSource(song) {
                        if (song.opaque !== 'kept') throw Error('missing private data');
                        const response = await axios.get('$api', {params: {id: song.id}});
                        return response.data;
                    }
                };
            """.trimIndent()
            val client = PluginClient(context)
            val pluginId = UUID.randomUUID().toString()
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
                .setBody("""[{"id":"track-1","opaque":"kept","title":"模拟歌曲"}]"""))
            val response = client.call(source, JSONObject(), "search", JSONArray().put("模拟查询").put(1).put("music"), pluginId) as JSONObject
            assertEquals("模拟查询", server.takeRequest(3, TimeUnit.SECONDS)!!.requestUrl!!.queryParameter("query"))
            val song = response.getJSONArray("data").getJSONObject(0)
            assertEquals("kept", song.getString("opaque"))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
                .setBody("""{"url":"https://media.example.test/track.wav"}"""))
            val storage = isolatedContext()
            val library = MusicLibrary(storage)
            val plugin = Plugin(pluginId, "", source, JSONObject().put("media", true), JSONObject())
            library.create("queue", listOf(plugin.song(song)))
            val queued = library.state.value.playlists.single().songs.single()
            library.delete(library.state.value.playlists.single().id)
            val repo = Plugins(storage, client)
            val media = withContext(Dispatchers.Main) { repo.mediaSource(plugin, queued, "standard")!! }
            library.close()
            assertEquals("track-1", server.takeRequest(3, TimeUnit.SECONDS)!!.requestUrl!!.queryParameter("id"))
            assertEquals("https://media.example.test/track.wav", media.getString("url"))
        } finally { server.shutdown() }
    }

    @Test fun phoneInputAcceptsOneLocalFormAndCloses() {
        val received = CountDownLatch(1)
        var submitted: Map<String, String>? = null
        val phone = PhoneInput(context, listOf("q" to "搜索"), submit = { values -> submitted = values; received.countDown() })
        try {
            val client = OkHttpClient()
            client.newCall(Request.Builder().url(phone.url).build()).execute().use { res ->
                assertEquals(200, res.code)
                assertEquals("same-origin", res.header("Referrer-Policy"))
                assertTrue(res.body!!.string().contains("""<meta name="referrer" content="same-origin">"""))
            }
            val form = Request.Builder().url(phone.url)
                .header("Origin", phone.url.substringBeforeLast('/'))
                .post(FormBody.Builder().add("q", "周杰伦").build()).build()
            client.newCall(form).execute().use { assertEquals(200, it.code) }
            assertTrue(received.await(3, TimeUnit.SECONDS))
            assertEquals("周杰伦", submitted?.get("q"))
        } finally { phone.close() }
    }

    @Test fun phoneRemoteServesLiveStateAndOnlyAcceptsJsonCommands() {
        var lastCommand = ""
        val phone = PhoneInput(context,
            snapshot = { _ -> JSONObject().put("title", "晴天").put("theme", "gold").put("playing", true).toString() },
            command = { _, raw -> lastCommand = raw; JSONObject().put("ok", true).toString() })
        try {
            val client = OkHttpClient()
            client.newCall(Request.Builder().url(phone.url + "/state").build()).execute().use {
                assertEquals(200, it.code)
                val body = JSONObject(it.body!!.string())
                assertEquals("晴天", body.getString("title"))
                assertEquals("gold", body.getString("theme"))
            }
            client.newCall(Request.Builder().url(phone.url + "/action")
                .post("""{"type":"next"}""".toRequestBody("application/json".toMediaType())).build()).execute().use {
                assertEquals(200, it.code)
            }
            assertEquals("next", JSONObject(lastCommand).getString("type"))
            /* A cross-site HTML form must not be able to drive playback. */
            client.newCall(Request.Builder().url(phone.url + "/action").post(FormBody.Builder().add("type", "next").build()).build()).execute().use {
                assertEquals(400, it.code)
            }
        } finally { phone.close() }
    }

    @Test fun phoneHubCommandsUpdateLiveTvStateAndRejectStaleResults() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        // Keep the fixture out of the device's saved queue and ignore any previous test's queue.
        val storage = isolatedContext()
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        val isolate = ActivityLifecycleCallback { activity, stage ->
            if (stage == Stage.PRE_ON_CREATE && activity is MainActivity) {
                activity.resumeStore = ResumeStore(storage)
                activity.queue = emptyList()
                activity.queueIndex = -1
            }
        }
        monitor.addLifecycleCallback(isolate)
        val activity = try {
            instrumentation.startActivitySync(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as MainActivity
        } finally {
            monitor.removeLifecycleCallback(isolate)
        }
        try {
            withTimeout(10_000) { while (!activity.appReady) delay(50) }
            instrumentation.runOnMainSync { activity.partyMode = false }
            val button = withTimeout(10_000) {
                fun findRemote(node: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
                    if (node == null) return null
                    if (node.text?.toString() == "手机遥控") return if (node.isClickable) node else node.parent
                    for (i in 0 until node.childCount) findRemote(node.getChild(i))?.let { return it }
                    return null
                }
                var node = findRemote(instrumentation.uiAutomation.rootInActiveWindow)
                while (node == null) {
                    delay(50)
                    node = findRemote(instrumentation.uiAutomation.rootInActiveWindow)
                }
                node
            }
            assertTrue(button.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
            var remote: PhoneInput? = null
            withTimeout(5_000) {
                while (remote == null) {
                    instrumentation.runOnMainSync { remote = activity.phoneSessions.remoteSession }
                    if (remote == null) delay(50)
                }
            }
            val url = requireNotNull(remote).url
            val client = OkHttpClient()
            fun state(): JSONObject = client.newCall(Request.Builder().url("$url/state").build()).execute().use {
                assertEquals(200, it.code)
                JSONObject(it.body!!.string())
            }
            fun command(type: String, value: String): JSONObject {
                val body = JSONObject().put("type", type).put("value", value).toString()
                return client.newCall(Request.Builder().url("$url/action")
                    .post(body.toRequestBody("application/json".toMediaType())).build()).execute().use {
                    assertEquals(200, it.code)
                    JSONObject(it.body!!.string())
                }
            }
            val before = state()
            assertTrue(before.has("sources"))
            assertTrue(before.has("queueSongs"))
            assertTrue(before.has("tasks"))
            assertTrue(command("page", "search").getBoolean("ok"))
            assertEquals("search", state().getString("page"))
            assertEquals(0, before.getInt("queueSize"))
            val empty = command("player", "")
            assertFalse(empty.getBoolean("ok"))
            assertEquals("当前没有正在播放的歌曲", empty.getString("error"))
            assertFalse(state().getBoolean("playerOpen"))

            val current = Song("fixture", JSONObject().put("id", "remote").put("title", "遥控测试曲"))
            val queued = Song("fixture", JSONObject().put("id", "b").put("title", "B").put("album", "原专辑"))
            val tail = Song("fixture", JSONObject().put("id", "c").put("title", "C"))
            instrumentation.runOnMainSync {
                activity.playMode = tv.prism.playback.PlaybackMode.SEQUENTIAL
                ActiveQueue.replace(listOf(current, queued, tail), start = 0, radioMode = false, shuffle = false)
                activity.queueIndex = 0
            }
            assertEquals("遥控测试曲", state().getString("title"))
            assertTrue(command("player", "").getBoolean("ok"))
            assertTrue(state().getBoolean("playerOpen"))
            assertTrue(command("closePlayer", "").getBoolean("ok"))
            assertFalse(state().getBoolean("playerOpen"))
            val stale = JSONObject()
                .put("generation", before.getInt("searchGeneration") - 1)
                .put("key", "missing")
            assertEquals("搜索结果已更新，请重新选择",
                command("playSearchResult", stale.toString()).getString("error"))

            // A search row can have less metadata than the queued track.
            val result = Song("fixture", JSONObject().put("id", "b").put("title", "B"))
            instrumentation.runOnMainSync {
                activity.searchType = "music"
                activity.searchViewModel.setPage(SearchResultsPage(songs = listOf(result)))
            }
            val snapshot = state()
            val row = snapshot.getJSONArray("searchResults").getJSONObject(0)
            assertEquals(snapshot.getInt("nextQueuePosition"), row.getInt("queuePosition"))
            val move = JSONObject().put("generation", snapshot.getInt("searchGeneration")).put("key", result.key)
                .put("entryId", row.getString("queueEntryId")).put("placement", "last").toString()
            assertTrue(command("queueSearchResult", move).getBoolean("alreadyQueued"))
            assertFalse(command("queueSearchResult", move).getBoolean("ok"))
            instrumentation.runOnMainSync {
                assertEquals(listOf(current, tail, queued), activity.queue)
                assertSame(queued, activity.queue.last())
                assertEquals(row.getString("queueEntryId"), ActiveQueue.entryIdAt(2))
                assertEquals(0, activity.queueIndex)
            }
            assertEquals("音源不存在", command("sourceToggle", "missing").getString("error"))
            assertEquals("未知操作", command("unknown", "").getString("error"))
        } finally {
            instrumentation.runOnMainSync {
                activity.exitingAfterResumeSave = true
                activity.queue = emptyList()
                activity.queueIndex = -1
                activity.finish()
            }
            storage.filesDir.deleteRecursively()
        }
    }

    @Test fun partyModeRedactsSecretsIsolatesClientSearchAndAllowsSelfQueueRemoval() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as MainActivity
        val stateFlow = activity.plugins.state as MutableStateFlow<PluginsState>
        val originalPlugins = stateFlow.value
        var testPluginId = ""
        try {
            instrumentation.runOnMainSync { activity.updatePreference("partyMode", "false") }
            val marker = UUID.randomUUID().toString().take(6)
            val script = """
                module.exports = {
                    platform: 'PartySecretMock-$marker',
                    userVariables: [
                        { key: 'cookie', title: 'Cookie' },
                        { key: 'region', title: '地区' }
                    ],
                    async search(query) {
                        return {
                            data: [{ id: 'id-' + query, title: '结果-' + query, artist: '测试歌手' }],
                            isEnd: true
                        };
                    }
                };
            """.trimIndent()
            val sync = activity.plugins.importSource(script)
            assertFalse(sync.message, sync.failed)
            val imported = activity.plugins.state.value.plugins.first { it.name == "PartySecretMock-$marker" }
            testPluginId = imported.id
            activity.plugins.setVariables(testPluginId, JSONObject().put("cookie", "s3cr3t-cookie-val").put("region", "cn"))
            val configured = activity.plugins.state.value.plugins.first { it.id == testPluginId }
            stateFlow.value = stateFlow.value.copy(
                plugins = listOf(configured),
                subscriptions = stateFlow.value.subscriptions + "https://private.example.test/secret-sub.json",
                subscriptionDescriptions = stateFlow.value.subscriptionDescriptions + ("https://private.example.test/secret-sub.json" to "私人订阅"),
            )

            val button = withTimeout(10_000) {
                fun findRemote(node: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
                    if (node == null) return null
                    if (node.text?.toString() == "手机遥控") return if (node.isClickable) node else node.parent
                    for (i in 0 until node.childCount) findRemote(node.getChild(i))?.let { return it }
                    return null
                }
                var node = findRemote(instrumentation.uiAutomation.rootInActiveWindow)
                while (node == null) {
                    delay(50)
                    node = findRemote(instrumentation.uiAutomation.rootInActiveWindow)
                }
                node
            }
            assertTrue(button.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
            var remote: PhoneInput? = null
            withTimeout(5_000) {
                while (remote == null) {
                    instrumentation.runOnMainSync { remote = activity.phoneSessions.remoteSession }
                    if (remote == null) delay(50)
                }
            }
            var activeUrl = requireNotNull(remote).url
            val client = OkHttpClient()
            fun stateAt(baseUrl: String, cid: String = ""): Pair<String, JSONObject> {
                val target = if (cid.isBlank()) "$baseUrl/state" else "$baseUrl/state?cid=$cid"
                return client.newCall(Request.Builder().url(target).build()).execute().use {
                    assertEquals(200, it.code)
                    val raw = it.body!!.string()
                    raw to JSONObject(raw)
                }
            }
            fun commandAt(baseUrl: String, type: String, value: String, cid: String = ""): JSONObject {
                val payload = JSONObject().put("type", type).put("value", value)
                if (cid.isNotBlank()) payload.put("cid", cid)
                return client.newCall(
                    Request.Builder().url("$baseUrl/action")
                        .post(payload.toString().toRequestBody("application/json".toMediaType()))
                        .build()
                ).execute().use {
                    assertEquals(200, it.code)
                    JSONObject(it.body!!.string())
                }
            }
            fun state(cid: String = "") = stateAt(activeUrl, cid)
            fun command(type: String, value: String, cid: String = "") = commandAt(activeUrl, type, value, cid)

            // 1. Normal mode: secret userVariable value must be redacted with hasValue=true, clearKeys supported.
            val (rawNormal, jsonNormal) = state("host_1")
            assertFalse("Secret credential leaked into /state", rawNormal.contains("s3cr3t-cookie-val"))
            val normalSource = (0 until jsonNormal.getJSONArray("sources").length())
                .map { jsonNormal.getJSONArray("sources").getJSONObject(it) }
                .first { it.getString("id") == testPluginId }
            val fields = normalSource.getJSONArray("fields")
            val cookieField = (0 until fields.length()).map { fields.getJSONObject(it) }.first { it.getString("key") == "cookie" }
            val regionField = (0 until fields.length()).map { fields.getJSONObject(it) }.first { it.getString("key") == "region" }
            assertTrue(cookieField.getBoolean("secret"))
            assertTrue(cookieField.getBoolean("hasValue"))
            assertEquals("", cookieField.getString("value"))
            assertFalse(regionField.getBoolean("secret"))
            assertEquals("cn", regionField.getString("value"))

            assertTrue(
                command(
                    "sourceConfig",
                    JSONObject().put("id", testPluginId).put("values", JSONObject().put("cookie", "").put("region", "hk")).toString(),
                    "host_1",
                ).getBoolean("ok")
            )
            withTimeout(5_000) {
                while (activity.plugins.state.value.plugins.first { it.id == testPluginId }.variables.optString("region") != "hk") {
                    delay(50)
                }
            }
            assertEquals(
                "s3cr3t-cookie-val",
                activity.plugins.state.value.plugins.first { it.id == testPluginId }.variables.optString("cookie"),
            )
            assertTrue(
                command(
                    "sourceConfig",
                    JSONObject().put("id", testPluginId).put("values", JSONObject().put("cookie", ""))
                        .put("clearKeys", JSONArray().put("cookie")).toString(),
                    "host_1",
                ).getBoolean("ok")
            )
            withTimeout(5_000) {
                while (activity.plugins.state.value.plugins.first { it.id == testPluginId }.variables.optString("cookie").isNotEmpty()) {
                    delay(50)
                }
            }
            activity.plugins.setVariables(testPluginId, JSONObject().put("cookie", "s3cr3t-cookie-val").put("region", "hk"))
            stateFlow.value = stateFlow.value.copy(
                plugins = listOf(activity.plugins.state.value.plugins.first { it.id == testPluginId }),
                subscriptions = listOf("https://private.example.test/secret-sub.json"),
                subscriptionDescriptions = mapOf("https://private.example.test/secret-sub.json" to "私人订阅"),
            )

            // 2. Party mode P0-1 redaction + command allowlist + session token rotation
            val oldNormalUrl = activeUrl
            assertTrue(command("preference", JSONObject().put("key", "partyMode").put("value", "true").toString()).getBoolean("ok"))
            // Switching partyMode revokes the previous session; re-open top-bar button if QR was auto-dismissed.
            withTimeout(8_000) {
                var clickedReopen = false
                while (true) {
                    var currentSession: PhoneInput? = null
                    instrumentation.runOnMainSync { currentSession = activity.phoneSessions.remoteSession }
                    val nextUrl = currentSession?.url
                    if (nextUrl != null && nextUrl != oldNormalUrl) {
                        activeUrl = nextUrl
                        break
                    }
                    if (currentSession == null && !clickedReopen) {
                        fun findPartyBtn(node: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
                            if (node == null) return null
                            if (node.text?.toString() in setOf("聚会点歌", "手机遥控")) return if (node.isClickable) node else node.parent
                            for (i in 0 until node.childCount) findPartyBtn(node.getChild(i))?.let { return it }
                            return null
                        }
                        val reopen = findPartyBtn(instrumentation.uiAutomation.rootInActiveWindow)
                        if (reopen != null) {
                            reopen.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
                            clickedReopen = true
                        }
                    }
                    delay(50)
                }
            }
            withTimeout(5_000) {
                while (!state("guest_a").second.getBoolean("partyMode")) delay(50)
            }
            val (rawParty, jsonParty) = state("guest_a")
            assertFalse(rawParty.contains("s3cr3t-cookie-val"))
            assertFalse(rawParty.contains("https://private.example.test/secret-sub.json"))
            assertFalse(jsonParty.has("subscriptions"))
            assertFalse(jsonParty.has("subscriptionDescriptions"))
            val partySrc = jsonParty.getJSONArray("sources").getJSONObject(0)
            assertFalse(partySrc.has("fields"))
            assertEquals(testPluginId, partySrc.getString("id"))
            assertTrue(partySrc.getBoolean("supportsSearch"))
            listOf("next", "backup", "sourceConfig").forEach { blocked ->
                val resp = command(blocked, "{}", "guest_a")
                assertFalse(resp.getBoolean("ok"))
                assertTrue(resp.getString("error").contains("聚会点歌模式已开启"))
            }

            // 3. Isolated per-client search in Party Mode
            assertTrue(command("search", "晴天", "guest_a").getBoolean("ok"))
            assertTrue(command("search", "七里香", "guest_b").getBoolean("ok"))
            var resA: JSONObject? = null
            var resB: JSONObject? = null
            withTimeout(8_000) {
                while (resA == null || resB == null) {
                    val a = state("guest_a").second
                    val b = state("guest_b").second
                    if (!a.getBoolean("searchBusy") && a.getString("searchTerm") == "晴天" && a.getJSONArray("searchResults").length() > 0) {
                        resA = a
                    }
                    if (!b.getBoolean("searchBusy") && b.getString("searchTerm") == "七里香" && b.getJSONArray("searchResults").length() > 0) {
                        resB = b
                    }
                    if (resA == null || resB == null) delay(50)
                }
            }
            val listA = resA!!.getJSONArray("searchResults")
            val listB = resB!!.getJSONArray("searchResults")
            assertEquals("结果-晴天", listA.getJSONObject(0).getString("title"))
            assertEquals("结果-七里香", listB.getJSONObject(0).getString("title"))

            // 4. Full queue (played + current + upcoming) + self-only queueRemove
            instrumentation.runOnMainSync {
                activity.queue = listOf(
                    Song(testPluginId, JSONObject().put("id", "played-0").put("title", "已播老歌").put("artist", "歌手0")),
                    Song(testPluginId, JSONObject().put("id", "now-1").put("title", "当前热歌").put("artist", "歌手1")),
                )
                activity.queueIndex = 1
            }
            assertTrue(
                command(
                    "queueSearchResult",
                    JSONObject().put("generation", resA!!.getInt("searchGeneration"))
                        .put("key", listA.getJSONObject(0).getString("key"))
                        .put("placement", "last")
                        .put("guest", "阿明")
                        .toString(),
                    "guest_a",
                ).getBoolean("ok")
            )
            assertTrue(
                command(
                    "queueSearchResult",
                    JSONObject().put("generation", resB!!.getInt("searchGeneration"))
                        .put("key", listB.getJSONObject(0).getString("key"))
                        .put("placement", "last")
                        .put("guest", "小红")
                        .toString(),
                    "guest_b",
                ).getBoolean("ok")
            )
            val sA = state("guest_a").second
            val qA = sA.getJSONArray("queueSongs")
            assertEquals(4, qA.length())
            assertEquals("已播老歌", qA.getJSONObject(0).getString("title"))
            assertEquals(0, qA.getJSONObject(0).getInt("index"))
            assertEquals("当前热歌", qA.getJSONObject(1).getString("title"))
            assertEquals(sA.getString("songKey"), qA.getJSONObject(1).getString("key"))
            val rowMine = qA.getJSONObject(2)
            assertEquals("结果-晴天", rowMine.getString("title"))
            assertEquals("阿明", rowMine.getString("guest"))
            assertTrue(rowMine.getBoolean("mine"))
            val rowOther = qA.getJSONObject(3)
            assertEquals("结果-七里香", rowOther.getString("title"))
            assertEquals("小红", rowOther.getString("guest"))
            assertFalse(rowOther.optBoolean("mine", false))

            // Other guest cannot hijack ownership by re-requesting guest_a's upcoming song, nor delete it
            assertTrue(command("search", "晴天", "guest_b").getBoolean("ok"))
            var resBHijack: JSONObject? = null
            withTimeout(5_000) {
                while (resBHijack == null) {
                    val b = state("guest_b").second
                    if (!b.getBoolean("searchBusy") && b.getString("searchTerm") == "晴天" && b.getJSONArray("searchResults").length() > 0) {
                        resBHijack = b
                    } else {
                        delay(50)
                    }
                }
            }
            val hijackAttempt = command(
                "queueSearchResult",
                JSONObject().put("generation", resBHijack!!.getInt("searchGeneration"))
                    .put("key", resBHijack!!.getJSONArray("searchResults").getJSONObject(0).getString("key"))
                    .put("placement", "next")
                    .put("guest", "劫持者")
                    .toString(),
                "guest_b",
            )
            assertFalse("Other guest must not hijack upcoming track ownership", hijackAttempt.getBoolean("ok"))
            assertTrue(hijackAttempt.optString("error").contains("已在待播队列中"))
            val afterHijackRow = state("guest_a").second.getJSONArray("queueSongs").getJSONObject(2)
            assertEquals("阿明", afterHijackRow.getString("guest"))
            assertTrue(afterHijackRow.getBoolean("mine"))

            // Other guest cannot delete guest_a's song; nobody can delete currently playing song
            assertFalse(
                command(
                    "queueRemove",
                    JSONObject().put("index", 2).put("key", rowMine.getString("key")).toString(),
                    "guest_b",
                ).getBoolean("ok")
            )
            assertFalse(
                command(
                    "queueRemove",
                    JSONObject().put("index", 1).put("key", qA.getJSONObject(1).getString("key")).toString(),
                    "guest_a",
                ).getBoolean("ok")
            )
            // Self-delete succeeds
            assertTrue(
                command(
                    "queueRemove",
                    JSONObject().put("index", 2).put("key", rowMine.getString("key")).toString(),
                    "guest_a",
                ).getBoolean("ok")
            )
            val afterRemove = state("guest_a").second.getJSONArray("queueSongs")
            assertEquals(3, afterRemove.length())
            assertEquals("结果-七里香", afterRemove.getJSONObject(2).getString("title"))

            // 5. Leaving party mode MUST revoke the guest session token so a guest URL can never
            //    escalate into full remote control (e.g. backup/restore/config).
            val oldPartyUrl = activeUrl
            instrumentation.runOnMainSync {
                activity.updatePreference("partyMode", "false")
            }
            // Wait until the old party session is closed/replaced.
            withTimeout(5_000) {
                while (true) {
                    var stillOld = false
                    instrumentation.runOnMainSync { stillOld = activity.phoneSessions.remoteSession?.url == oldPartyUrl }
                    if (!stillOld) break
                    delay(50)
                }
            }
            // Re-open top-bar remote button to mint a fresh host session (verifies both revoked-closed and
            // fresh-host-on-same-debug-port 403 rejection).
            var hostUrlAfterExit: String? = null
            withTimeout(8_000) {
                var clickedHost = false
                while (hostUrlAfterExit == null) {
                    var s: PhoneInput? = null
                    instrumentation.runOnMainSync { s = activity.phoneSessions.remoteSession }
                    if (s != null && s!!.url != oldPartyUrl) {
                        hostUrlAfterExit = s!!.url
                        break
                    }
                    if (s == null && !clickedHost) {
                        fun findHostBtn(node: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
                            if (node == null) return null
                            if (node.text?.toString() == "手机遥控") return if (node.isClickable) node else node.parent
                            for (i in 0 until node.childCount) findHostBtn(node.getChild(i))?.let { return it }
                            return null
                        }
                        val hostBtn = findHostBtn(instrumentation.uiAutomation.rootInActiveWindow)
                        if (hostBtn != null) {
                            hostBtn.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
                            clickedHost = true
                        }
                    }
                    delay(50)
                }
            }
            // Old guest URL must be rejected for both /state and privileged /action commands.
            val oldGuestBackupRejected = try {
                client.newCall(
                    Request.Builder().url("$oldPartyUrl/action")
                        .post(JSONObject().put("type", "backup").put("value", "").put("cid", "guest_a").toString().toRequestBody("application/json".toMediaType()))
                        .build()
                ).execute().use { resp ->
                    resp.code == 403 || !JSONObject(resp.body!!.string()).optBoolean("ok", false)
                }
            } catch (_: Exception) {
                true // Connection refused when old port closed
            }
            assertTrue("Old party guest URL must never execute backup after exiting party mode", oldGuestBackupRejected)

            val oldGuestStateRejected = try {
                client.newCall(Request.Builder().url("$oldPartyUrl/state?cid=guest_a").build()).execute().use { resp ->
                    resp.code == 403
                }
            } catch (_: Exception) {
                true
            }
            assertTrue("Old party guest URL must be rejected on /state after exiting party mode", oldGuestStateRejected)

            // Newly minted host session works normally after re-pairing.
            val (_, jsonHostAfterExit) = stateAt(hostUrlAfterExit!!, "host_new")
            assertFalse(jsonHostAfterExit.getBoolean("partyMode"))
            assertTrue(commandAt(hostUrlAfterExit!!, "backup", "", "host_new").getBoolean("ok"))
        } finally {
            if (testPluginId.isNotEmpty()) runCatching { activity.plugins.remove(testPluginId) }
            instrumentation.runOnMainSync {
                activity.updatePreference("partyMode", "false")
                activity.queue = emptyList()
                activity.queueIndex = -1
                activity.partyRequesters.clear()
                activity.partyRequesterClients.clear()
                stateFlow.value = originalPlugins
                activity.finish()
            }
        }
    }

    @Test fun cookiesPersistAndAreIsolatedByPlugin() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            val url = server.url("/account").toString()
            val pluginId = UUID.randomUUID().toString()
            val script = "const axios=require('axios'); module.exports={platform:'Cookie',async search(){await axios.get('$url');return {data:[]}}}"
            val client = PluginClient(context)
            server.enqueue(MockResponse().setHeader("Set-Cookie", "session=secret; Path=/; Max-Age=3600; HttpOnly").setBody("{}"))
            client.call(script, JSONObject(), "search", JSONArray().put("a"), pluginId)
            server.takeRequest(3, TimeUnit.SECONDS)
            server.enqueue(MockResponse().setBody("{}"))
            client.call(script, JSONObject(), "search", JSONArray().put("b"), pluginId)
            assertEquals("session=secret", server.takeRequest(3, TimeUnit.SECONDS)?.getHeader("Cookie"))
            server.enqueue(MockResponse().setBody("{}"))
            client.call(script, JSONObject(), "search", JSONArray().put("c"), UUID.randomUUID().toString())
            assertNull(server.takeRequest(3, TimeUnit.SECONDS)?.getHeader("Cookie"))
            assertEquals("secret", PluginCookies(context, pluginId).loadForRequest(server.url("/account")).single().value)
            assertFalse(context.getSharedPreferences("plugin_cookies", Context.MODE_PRIVATE).getString(pluginId, "")!!.contains("secret"))
            client.call("", JSONObject(), "clearCookies", pluginId = pluginId)
            server.enqueue(MockResponse().setBody("{}"))
            client.call(script, JSONObject(), "search", JSONArray().put("d"), pluginId)
            assertNull(server.takeRequest(3, TimeUnit.SECONDS)?.getHeader("Cookie"))
        } finally { server.shutdown() }
    }

    @Test fun musicFreeCookieModuleUsesThePluginCookieJar() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            val url = server.url("/account").toString()
            val script = """
                const cookies = require('@react-native-cookies/cookies').default;
                const axios = require('axios');
                module.exports = {platform:'CookieModule', async search() {
                    await cookies.setFromResponse('$url', 'manual=hello; Path=/');
                    const saved = await cookies.get('$url');
                    await axios.get('$url');
                    return {data:[{id:saved.manual.value}]};
                }};
            """.trimIndent()
            server.enqueue(MockResponse().setBody("{}"))
            val result = PluginClient(context).call(script, JSONObject(), "search", JSONArray(), UUID.randomUUID().toString()) as JSONObject
            assertEquals("hello", result.getJSONArray("data").getJSONObject(0).getString("id"))
            assertEquals("manual=hello", server.takeRequest(3, TimeUnit.SECONDS)?.getHeader("Cookie"))
        } finally { server.shutdown() }
    }

    @Test fun explicitPluginCookieHeaderMergesSameOriginJarCookiesWithoutCrossOriginLeak() = runBlocking {
        val originServer = MockWebServer(); originServer.start()
        val otherServer = MockWebServer(); otherServer.start()
        try {
            val loginUrl = "http://localhost:${originServer.port}/login"
            val apiUrl = "http://localhost:${originServer.port}/api"
            val redirectUrl = "http://localhost:${originServer.port}/redirect"
            val crossTarget = "http://127.0.0.1:${otherServer.port}/cdn"
            val pluginId = UUID.randomUUID().toString()
            val script = """
                const axios = require('axios');
                module.exports = {
                  platform: 'CookieMergeTest',
                  async search(step) {
                    if (step === 'login') {
                      await axios.get(${JSONObject.quote(loginUrl)});
                    } else if (step === 'api') {
                      await axios.get(${JSONObject.quote(apiUrl)}, { headers: { Cookie: 'os=pc; MUSIC_U=' } });
                    } else if (step === 'redirect') {
                      await axios.get(${JSONObject.quote(redirectUrl)}, { headers: { Cookie: 'os=pc; appver=2.9' } });
                    }
                    return { data: [] };
                  }
                };
            """.trimIndent()
            val client = PluginClient(context)
            originServer.enqueue(MockResponse().setHeader("Set-Cookie", "MUSIC_U=qr_vip_token; Path=/; Max-Age=3600").setBody("{}"))
            client.call(script, JSONObject(), "search", JSONArray().put("login"), pluginId)
            originServer.takeRequest(3, TimeUnit.SECONDS)

            originServer.enqueue(MockResponse().setBody("{}"))
            client.call(script, JSONObject(), "search", JSONArray().put("api"), pluginId)
            val apiCookie = originServer.takeRequest(3, TimeUnit.SECONDS)?.getHeader("Cookie").orEmpty()
            assertTrue("Expected jar cookie MUSIC_U to survive explicit Cookie header: $apiCookie", apiCookie.contains("MUSIC_U=qr_vip_token"))
            assertTrue("Expected explicit flag cookie os=pc to be preserved: $apiCookie", apiCookie.contains("os=pc"))

            originServer.enqueue(MockResponse().setResponseCode(302).setHeader("Location", crossTarget))
            otherServer.enqueue(MockResponse().setBody("{}"))
            client.call(script, JSONObject(), "search", JSONArray().put("redirect"), pluginId)
            originServer.takeRequest(3, TimeUnit.SECONDS)
            val crossCookie = otherServer.takeRequest(3, TimeUnit.SECONDS)?.getHeader("Cookie")
            assertNull("Explicit Cookie must NOT leak across origin redirect: $crossCookie", crossCookie)
        } finally {
            originServer.shutdown()
            otherServer.shutdown()
        }
    }

    @Test fun lyricsRespectOffsetsAndTranslation() {
        val result = Lyrics.parse("[offset:100]\n[00:01.20][00:02.345]原文\n[00:03.0]第二行", "[00:01.30]翻译")
        assertEquals(listOf(1300L, 2445L, 3100L), result.map { it.timeMs })
        assertEquals(listOf("原文", "原文", "第二行"), result.map { it.text })
        assertEquals("翻译", result.first().translation)
        assertNull(result[1].translation)
        assertTrue(result.all { it.words == null })
    }

    @Test fun simultaneousLyricsKeepOriginalTranslationAndPronunciationTogether() {
        val lines = Lyrics.parse("""
            [01:23.45]暗涌
            [01:23.45]Undercurrent
            [01:23.45]am cung
            [01:23.45]暗涌
            [01:25.00]下一句
        """.trimIndent())
        assertEquals(listOf(83450L, 85000L), lines.map { it.timeMs })
        assertEquals("暗涌", lines.first().text)
        assertEquals(listOf("Undercurrent", "am cung"), lines.first().supportingLines)
        assertTrue(lines.last().supportingLines.isEmpty())
    }

    @Test fun simultaneousLyricsPreferTimedOriginalAndDeduplicateSeparateTranslation() {
        val line = Lyrics.parse("[00:01.00]译文\n[00:01.00]<00:01.00>原<00:01.50>文<00:02.00>",
            "[00:01.00]译文\n[00:01.00]注音").single()
        assertEquals("原文", line.text)
        assertEquals(listOf("译文", "注音"), line.supportingLines)
        assertEquals(listOf(1000L, 1500L), line.words!!.map { it.startMs })
    }

    @Test fun ttmlKeepsInlineTranslationRomanizationAndEnglishSpaces() {
        val line = Lyrics.parse("""
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata"
                xmlns:itunes="http://itunes.apple.com/lyric-ttml-extensions">
              <head><metadata><ttm:title>Not a lyric</ttm:title></metadata></head>
              <body dur="3s"><div begin="00:01.00" end="00:03.00">
                <p begin="00:01.00" end="00:02.00">
                  <span begin="00:01.00" end="00:01.50">Hello</span> <span begin="00:01.50" end="00:02.00">world</span>
                  <span ttm:role="x-translation" xml:lang="zh-Hans">你好，世界</span>
                  <span ttm:role="x-roman">həˈləʊ wɜːld</span>
                </p>
              </div></body>
            </tt>
        """.trimIndent()).single()
        assertEquals(1000L, line.timeMs)
        assertEquals("Hello world", line.text)
        assertEquals("你好，世界", line.translation)
        assertEquals(listOf("你好，世界", "həˈləʊ wɜːld"), line.supportingLines)
        assertEquals(listOf(LyricWord(1000, "Hello ", 1500), LyricWord(1500, "world", 2000)), line.words)
    }

    @Test fun ttmlSupportsRelativeTimingDurationsAndSeparateTranslation() {
        val line = Lyrics.parse("""
            <tt xmlns="http://www.w3.org/ns/ttml"><body begin="1s" dur="3s"><div>
              <p begin="500ms" dur="2s"><span begin="0s" dur="0.5s">Hello </span><span begin="1s" dur="0.5s">world</span></p>
            </div></body></tt>
        """.trimIndent(), "[00:01.60]你好，世界").single()
        assertEquals(1500L, line.timeMs)
        assertEquals(listOf(LyricWord(1500, "Hello ", 2000), LyricWord(2500, "world", 3000)), line.words)
        assertEquals("你好，世界", line.translation)
    }

    @Test fun ttmlResolvesAppleMetadataByLineKeyAndKeepsUntimedLinesPlain() {
        val lines = Lyrics.parse("""
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:i="http://music.apple.com/lyric-ttml-internal">
              <head><metadata><i:iTunesMetadata>
                <i:translations><i:translation xml:lang="zh-Hans"><i:text for="L1">摇滚乐</i:text></i:translation></i:translations>
                <i:transliterations><i:transliteration><i:text for="L1">rock and roll</i:text></i:transliteration></i:transliterations>
              </i:iTunesMetadata></metadata></head>
              <body><div>
                <p i:key="L1" begin="01:00:01.25" end="01:00:02.25">Rock &amp; roll</p>
                <p i:key="L2" begin="01:00:03.25" end="01:00:04.25"><![CDATA[Next <line>]]></p>
              </div></body>
            </tt>
        """.trimIndent())
        assertEquals(listOf(3601250L, 3603250L), lines.map { it.timeMs })
        assertEquals(listOf("Rock & roll", "Next <line>"), lines.map { it.text })
        assertEquals(listOf("摇滚乐", "rock and roll"), lines.first().supportingLines)
        assertTrue(lines.last().supportingLines.isEmpty())
        assertTrue(lines.all { it.words == null })
    }

    @Test fun ttmlKeepsRubyAndBackgroundTextOutOfTheMainLyric() {
        val line = Lyrics.parse("""
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata"
                xmlns:tts="http://www.w3.org/ns/ttml#styling" xmlns:i="http://music.apple.com/lyric-ttml-internal">
              <body><div><p begin="1" end="2">
                <span tts:ruby="container"><span tts:ruby="base">所</span><span tts:ruby="textContainer"><span tts:ruby="text">しょ</span></span></span>
                <span tts:ruby="container"><span tts:ruby="base">詮</span><span tts:ruby="text">せん</span></span>
                <span ttm:role="x-bg">(oh)</span>
              </p></div></body>
            </tt>
        """.trimIndent()).single()
        assertEquals("所詮", line.text)
        assertEquals(listOf("しょせん", "(oh)"), line.supportingLines)
    }

    @Test fun ttmlRejectsDtdMalformedTimingAndExcessiveNesting() {
        val root = "<tt xmlns=\"http://www.w3.org/ns/ttml\">"
        val invalid = listOf(
            "<!DOCTYPE tt [<!ENTITY external SYSTEM 'file:///prismaura-nonexistent.test'>]>$root<body><p begin='1s' end='2s'>&external;</p></body></tt>",
            "$root<body><p begin='2s' end='1s'>Invalid</p></body></tt>",
            "$root<body><p begin='00:00:01:12'>Unsupported frames</p></body></tt>",
            "$root<body><p begin='${"9".repeat(100_000)}s'>Oversized timestamp</p></body></tt>",
            "$root<body><p begin='1s' end='2s'>" + "<span>".repeat(70) + "Deep" + "</span>".repeat(70) + "</p></body></tt>",
            "<html><body>Not TTML</body></html>",
            "$root<body><p begin='1s' end='2s'>" + "x".repeat(1_000_000) + "</p></body></tt>",
        )
        invalid.forEach { assertTrue(Lyrics.parse(it).isEmpty()) }
    }

    @Test fun bilingualPlayerShowsTranslationAndPronunciationBelowTheOriginal() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        context.stopService(Intent(context, PlaybackService::class.java))
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val originalTheme = activity.theme
        val originalSubLyrics = activity.subLyrics
        try {
            val lyrics = Lyrics.parse("[00:00.00]<00:00.00>暗<00:00.50>涌<00:02.00>\n" +
                "[00:00.00]Undercurrent\n[00:00.00]am cung")
            withTimeout(10_000) {
                while (activity.controller == null) delay(50)
            }
            instrumentation.runOnMainSync {
                activity.resumePending = -1
                activity.resolving?.cancel()
                activity.lyricJob?.cancel()
                activity.lyricToken++
                activity.resetStream(activity.controller)
                activity.queue = listOf(Song("fixture", JSONObject().put("id", "bilingual").put("title", "歌词验证")))
                activity.queueIndex = 0
                activity.theme = "mono"
                activity.subLyrics = true
                activity.lyrics = lyrics
                activity.lyricStatus = tv.prism.lyrics.LyricStatus.Ready
                activity.positionMs = 0L
                activity.playerOpen = true
            }
            withTimeout(5000) {
                while (true) {
                    val root = instrumentation.uiAutomation.rootInActiveWindow
                    val pending = java.util.ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>()
                    root?.let { pending.add(it) }
                    var original: android.view.accessibility.AccessibilityNodeInfo? = null
                    var supporting: android.view.accessibility.AccessibilityNodeInfo? = null
                    while (pending.isNotEmpty()) {
                        val node = pending.removeFirst()
                        when (node.text?.toString()) {
                            "暗涌" -> original = node
                            "Undercurrent\nam cung" -> supporting = node
                        }
                        for (i in 0 until node.childCount) node.getChild(i)?.let { pending.add(it) }
                    }
                    if (original != null && supporting != null) {
                        val originalBounds = android.graphics.Rect().also { original.getBoundsInScreen(it) }
                        val supportingBounds = android.graphics.Rect().also { supporting.getBoundsInScreen(it) }
                        assertTrue(supportingBounds.top >= originalBounds.bottom)
                        break
                    }
                    delay(50)
                }
            }
        } finally {
            instrumentation.runOnMainSync {
                activity.exitingAfterResumeSave = true
                activity.theme = originalTheme
                activity.subLyrics = originalSubLyrics
                activity.queue = emptyList()
                activity.queueIndex = -1
                activity.finish()
            }
        }
    }

    @Test fun wordTimedLyricsKeepEnglishSpacesAndAbsoluteTimes() {
        val sources = listOf(
            "[00:01.00]<00:01.20> Hello <00:01.60>world <00:02.00>",
            "[1000,1000](1200,400,0) Hello (1600,400,0)world ",
            "[1000,1000] Hello (1200,400)world (1600,400)",
            "[00:01.00]<00:01.20>Hello<00:01.60> world<00:02.00>",
            "[1000,1000](1200,400,0)Hello(1600,400,0) world",
            "[1000,1000]Hello(1200,400) world(1600,400)",
        )
        sources.forEach { source ->
            val line = Lyrics.parse(" \uFEFF\t$source  ").single()
            val words = line.words!!
            assertEquals(1000L, line.timeMs)
            assertEquals("Hello world", line.text)
            assertEquals(line.text, words.joinToString("") { it.text })
            assertEquals(listOf(1200L, 1600L), words.map { it.startMs })
            assertEquals(listOf(1600L, 2000L), words.map { it.endMs })
        }
    }

    @Test fun wordTimedLyricsKeepWhitespaceOnlySegments() {
        val sources = listOf(
            "[00:01.00]<00:01.00>Hello<00:01.30> \t <00:01.50>world<00:02.00>",
            "[1000,1000](1000,300,0)Hello(1300,200,0) \t (1500,500,0)world",
            "[1000,1000]Hello(1000,300) \t (1300,200)world(1500,500)",
        )
        sources.forEach { source ->
            val line = Lyrics.parse(source).single()
            assertEquals("Hello \t world", line.text)
            assertEquals(listOf(LyricWord(1000, "Hello", 1300), LyricWord(1300, " \t ", 1500),
                LyricWord(1500, "world", 2000)), line.words)
            assertEquals(line.text, line.words!!.joinToString("") { it.text })
        }
        listOf("[00:01.00]<00:01.00> <00:02.00>", "[1000,1000](1000,1000,0) ",
            "[1000,1000] (1000,1000)").forEach { assertTrue(Lyrics.parse(it).isEmpty()) }
    }

    @Test fun wordTimedLyricsApplyPositiveAndNegativeOffsets() {
        val sources = listOf(
            "[00:01.00]<00:01.00>Hello <00:01.50>world<00:02.00>",
            "[1000,1000](1000,500,0)Hello (1500,500,0)world",
            "[1000,1000]Hello (1000,500)world(1500,500)",
        )
        sources.forEach { source ->
            listOf(250L, -250L, -1750L, -2500L).forEach { adjustment ->
                val offset = if (adjustment > 0) "+$adjustment" else "$adjustment"
                val line = Lyrics.parse("[offset:$offset]\n$source").single()
                val words = line.words!!
                assertEquals((1000L + adjustment).coerceAtLeast(0), line.timeMs)
                assertEquals(listOf(1000L, 1500L).map { (it + adjustment).coerceAtLeast(0) },
                    words.map { it.startMs })
                assertEquals(listOf(1500L, 2000L).map { (it + adjustment).coerceAtLeast(0) },
                    words.map { it.endMs })
                assertEquals("Hello world", line.text)
                assertEquals(line.text, words.joinToString("") { it.text })
            }
        }
    }

    @Test fun enhancedLyricsShiftRepeatedChorusTimestampsWithOffsets() {
        listOf(250L, -1250L).forEach { adjustment ->
            val lines = Lyrics.parse("[offset:$adjustment]\n" +
                "[00:10.00][00:01.00][00:20.00]<00:10.00>Hello <00:10.50>world<00:11.00>")
            val times = listOf(1000L, 10000L, 20000L)
            assertEquals(times.map { (it + adjustment).coerceAtLeast(0) }, lines.map { it.timeMs })
            lines.zip(times).forEach { (line, time) ->
                assertEquals(listOf(
                    LyricWord((time + adjustment).coerceAtLeast(0), "Hello ", (time + 500 + adjustment).coerceAtLeast(0)),
                    LyricWord((time + 500 + adjustment).coerceAtLeast(0), "world", (time + 1000 + adjustment).coerceAtLeast(0)),
                ), line.words)
                assertEquals("Hello world", line.text)
                assertEquals(line.text, line.words!!.joinToString("") { it.text })
            }
        }
    }

    @Test fun enhancedLyricsUseEmptyTagsAsEndBoundaries() {
        val trailing = Lyrics.parse("[00:01.00]<00:01.00>A<00:02.00>").single()
        assertEquals(listOf(LyricWord(1000, "A", 2000)), trailing.words)
        assertEquals("A", trailing.text)
        val gaps = Lyrics.parse("[00:01.00]<00:01.00>A<00:02.00><00:02.50> <00:03.00>B<00:04.00><00:05.00>  ").single()
        assertEquals(listOf(LyricWord(1000, "A", 2000), LyricWord(2500, " ", 3000),
            LyricWord(3000, "B", 4000)), gaps.words)
        assertEquals("A B", gaps.text)
        assertEquals(gaps.text, gaps.words!!.joinToString("") { it.text })
        val prefix = Lyrics.parse("[00:01.00] Hello <00:01.50>world ").single()
        assertEquals(listOf(LyricWord(1000, "Hello ", 1500), LyricWord(1500, "world")), prefix.words)
        assertEquals("Hello world", prefix.text)
        assertEquals(prefix.text, prefix.words!!.joinToString("") { it.text })
    }

    @Test fun lyricsIgnoreJsonMetadataButKeepTimestampedBracesAndTranslations() {
        val metadata = "\uFEFF  " + """{"t":0,"c":[{"tx":"歌曲信息","t":0},{"tx":"作者","t":500}]}"""
        assertTrue(Lyrics.parse(metadata).isEmpty())
        val yrc = Lyrics.parse("$metadata\n[1000,1000](1000,500,0)Hello (1500,500,0)world",
            "$metadata\n[00:01.00]{译文}").single()
        assertEquals("Hello world", yrc.text)
        assertEquals("{译文}", yrc.translation)
        assertEquals(yrc.text, yrc.words!!.joinToString("") { it.text })
        val jsonText = """{"c":[{"tx":"literal","t":5}]}"""
        val plain = Lyrics.parse("$metadata\n[00:01.00]{}\n[00:02.00]{hello}\n[00:03.00]$jsonText\n{hello}",
            "$metadata\n[00:01.00]{你好}\n[00:02.00]{}\n[00:03.00]{翻译}")
        assertEquals(listOf("{}", "{hello}", jsonText), plain.map { it.text })
        assertEquals(listOf(1000L, 2000L, 3000L), plain.map { it.timeMs })
        assertEquals(listOf("{你好}", "{}", "{翻译}"), plain.map { it.translation })
        assertTrue(plain.all { it.words == null })
    }

    @Test fun plainLyricsKeepSortingPrecisionAndCreditFiltering() {
        val result = Lyrics.parse("""
            [OFFSET:-200]
            [00:03.045][01:02] Hello world
            [00:00.1]零
            [00:02:34]二
            [00:60.00]无效
            [00:04.00]作词/作曲：作者
            \uFEFF [00:05.00]词：作者
            [00:06.00]曲终人散
            [00:07.00]
            没有时间戳
        """.trimIndent().replace("\\uFEFF", "\uFEFF")).forDisplay(clean = true, title = "", artist = "")
        assertEquals(listOf(0L, 2140L, 2845L, 5800L, 61800L), result.map { it.timeMs })
        assertEquals(listOf("零", "二", "Hello world", "曲终人散", "Hello world"), result.map { it.text })
        assertTrue(result.all { it.words == null && it.translation == null })
    }

    @Test fun wordSweepRespectsGapsAndBackwardSeeks() {
        val first = LyricWord(1000, "Hello ", 1200)
        val second = LyricWord(2000, "world", 2200)
        assertEquals(0f, lyricWordProgress(first, second.startMs, 999))
        assertEquals(.5f, lyricWordProgress(first, second.startMs, 1100))
        assertEquals(1f, lyricWordProgress(first, second.startMs, 1500))
        assertEquals(0f, lyricWordProgress(second, null, 1500))
        assertEquals(.5f, lyricWordProgress(second, null, 2100))
        assertEquals(0f, lyricWordProgress(second, null, 1100))
    }

    @Test fun wordSweepUsesNextStartAndHandlesUnknownOrZeroDuration() {
        assertEquals(.5f, lyricWordProgress(LyricWord(1000, "A"), 2000, 1500))
        assertEquals(.5f, lyricWordProgress(LyricWord(1000, "A"), null, 1200))
        assertEquals(1f, lyricWordProgress(LyricWord(1000, "A", 1000), null, 1001))
    }

    @Test fun updateReminderCanBeSkippedDuringDownloadWithoutCancellingIt() = runBlocking {
        val server = MockWebServer(); server.start()
        val directory = File(context.cacheDir, "update-test-${UUID.randomUUID()}").apply { mkdirs() }
        val storage = object : ContextWrapper(context) { override fun getCacheDir() = directory }
        val repository = "fixture/${UUID.randomUUID()}"
        val mirror = server.url("/").toString().trimEnd('/')
        val metadataUrl = "$mirror/latest.json"
        val prefs = storage.getSharedPreferences("app_updates_${repository.hashCode()}_${mirror.hashCode()}", Context.MODE_PRIVATE)
        val manifest = JSONObject().put("tag_name", "v9999.0.0").put("assets", JSONArray().put(
            JSONObject().put("name", "PrismAura.apk").put("size", 32).put("digest", "sha256:${"0".repeat(64)}")
                .put("browser_download_url", server.url("/PrismAura.apk").toString()),
        ))
        prefs.edit().putLong("attempt", System.currentTimeMillis()).putString("last_url", metadataUrl)
            .putString("body_${metadataUrl.hashCode()}", manifest.toString()).apply()
        val updates = AppUpdates(storage, repository, mirror)
        try {
            updates.check() // Use cached metadata; this test never contacts GitHub.
            assertNotNull(updates.state.value.release)
            server.enqueue(MockResponse().setBody("x".repeat(32)).throttleBody(1, 100, TimeUnit.MILLISECONDS))
            val download = launch(Dispatchers.Default) { updates.download() }
            try {
                assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
                withTimeout(5000) { while (updates.state.value.received < 1) delay(10) }
                val message = updates.state.value.message
                updates.skip()
                updates.setRemind(false)
                withTimeout(5000) { while (updates.state.value.received < 2) delay(10) }
                val state = updates.state.value
                assertTrue(state.skipped)
                assertFalse(state.remind)
                assertTrue(state.downloading)
                assertEquals(message, state.message)
                assertTrue(download.isActive)
            } finally {
                download.cancel(); updates.cancelNetwork(); download.cancelAndJoin()
            }
            val restored = AppUpdates(storage, repository, mirror)
            restored.check()
            assertTrue(restored.state.value.skipped)
            assertFalse(restored.state.value.remind)
        } finally {
            server.shutdown(); prefs.edit().clear().apply(); directory.deleteRecursively()
        }
    }

    @Test fun musicFreeLyricsAndPlaylistImportMethodsAreCallable() = runBlocking {
        val script = """
            module.exports = {
                platform: '网易云音乐',
                async getLyric(song) { return { rawLrc: '[00:01.00]原歌词', translation: '[00:01.00]译文' }; },
                async importMusicSheet(url) { return [{ id: 'track-1', title: '歌单歌曲', source: 'netease', url }]; }
            };
        """.trimIndent()
        val client = PluginClient(context)
        val lyrics = client.call(script, JSONObject(), "getLyric", JSONArray().put(JSONObject().put("id", "track-1")), UUID.randomUUID().toString()) as JSONObject
        assertEquals("[00:01.00]原歌词", lyrics.getString("rawLrc"))
        assertEquals("[00:01.00]译文", lyrics.getString("translation"))
        val playlist = client.call(script, JSONObject(), "importMusicSheet", JSONArray().put("https://music.163.com/playlist/1"), UUID.randomUUID().toString()) as JSONArray
        assertEquals("歌单歌曲", playlist.getJSONObject(0).getString("title"))
        assertEquals("netease", playlist.getJSONObject(0).getString("source"))
    }

    @Test fun platformIdentityRecognizesAliasesAndKeepsUnknownAsOther() {
        assertEquals(MusicPlatform.QQ, MusicPlatform.identify("qqmusic"))
        assertEquals(MusicPlatform.NETEASE, MusicPlatform.identify("wy"))
        assertEquals(MusicPlatform.KUGOU, MusicPlatform.identify("https://www.kugou.com/song/1"))
        assertEquals(MusicPlatform.QISHUI, MusicPlatform.identify("soda"))
        assertEquals(MusicPlatform.KUWO, MusicPlatform.identify("kuwo"))
        assertEquals(MusicPlatform.MIGU, MusicPlatform.identify("migu"))
        assertEquals(MusicPlatform.BILIBILI, MusicPlatform.identify("bilibili"))
        assertEquals(MusicPlatform.NETEASE, MusicPlatform.identify("Net_Easy"))
        assertEquals(MusicPlatform.QQ, MusicPlatform.identify("QQ_music"))
        assertEquals(MusicPlatform.KUWO, MusicPlatform.identify("CooWoo"))
        assertEquals("好听轻音乐", Song("test", JSONObject().put("id", "1"), "好听轻音乐").sourceLabel)
        assertEquals(MusicPlatform.AGGREGATE, MusicPlatform.identify("aggregate"))
        assertEquals(MusicPlatform.OTHER, MusicPlatform.identify("webdav"))
        assertEquals(MusicPlatform.OTHER, MusicPlatform.identify("https://notqq.com/music"))
    }

    @Test fun sourcePlatformDefaultDoesNotOverrideAnExplicitSongPlatform() {
        val id = UUID.randomUUID().toString()
        SourcePlatforms.initialize(context)
        try {
            SourcePlatforms.set(id, MusicPlatform.NETEASE)
            assertEquals(MusicPlatform.NETEASE, Song(id, JSONObject(), "自定义").platform)
            assertEquals(MusicPlatform.QQ, Song(id, JSONObject().put("source", "qqmusic"), "自定义").platform)
            assertEquals(MusicPlatform.QQ, Song(id, JSONObject().put("url", "https://y.qq.com/song/1"), "自定义").platform)
            assertEquals(MusicPlatform.NETEASE, Song(id, JSONObject().put("url", "https://notqq.com/song/1"), "自定义").platform)
            SourcePlatforms.initialize(context)
            assertEquals(MusicPlatform.NETEASE, Song(id, JSONObject(), "自定义").platform)
            SourcePlatforms.set(id, null)
            assertEquals(MusicPlatform.OTHER, Song(id, JSONObject(), "自定义").platform)
        } finally { SourcePlatforms.set(id, null) }
    }

    @Test fun libraryPersistsPluginItemsAndPlaylists() = runBlocking {
        val storage = isolatedContext()
        val song = Song("plugin-1", JSONObject().put("id", "track").put("title", "歌曲").put("custom", "kept"))
        val library = MusicLibrary(storage)
        library.toggleFavorite(song)
        library.record(song)
        library.create("旅途", listOf(song), "netease")
        val restored = MusicLibrary(storage).state.value
        assertEquals("kept", restored.favorites.single().data.getString("custom"))
        assertEquals("plugin-1", restored.playlists.single().songs.single().pluginId)
        assertEquals("netease", restored.playlists.single().platform)
        assertEquals("歌曲", restored.recent.single().title)
        library.removeSong(restored.playlists.single().id, song)
        assertTrue(MusicLibrary(storage).state.value.playlists.single().songs.isEmpty())

        val id = restored.playlists.single().id
        val tracks = List(1_105) { i ->
            Song("fixture", JSONObject().put("id", i).put("title", "曲目 $i").put("duration", 120).put("extra", i))
        }
        library.add(id, tracks)
        library.removeSongsFrom(id, tracks.subList(1, 1102).mapTo(hashSetOf()) { it.key })
        library.add(id, tracks[1])
        library.rename(id, "新名称")
        library.record(tracks[0])
        library.record(tracks[1])
        library.record(library.state.value.recent[1])
        library.recordListen(tracks[0], 86_400_000L)
        library.recordListen(tracks[1], 2 * 86_400_000L)
        library.recordListen(tracks[0], 29 * 86_400_000L)
        library.close()
        val after = MusicLibrary(storage)
        val saved = after.state.value
        assertEquals("新名称", saved.playlists.single().name)
        assertEquals(listOf(0, 1102, 1103, 1104, 1), saved.playlists.single().songs.map { it.data.getInt("extra") })
        assertEquals(listOf(tracks[0].key, tracks[1].key, song.key), saved.recent.map { it.key })
        assertEquals(listOf(1, 0), saved.listens.map { it.song.data.getInt("extra") })
        assertEquals(mapOf(29L to 1), saved.listens.last().days)

        val queued = saved.playlists.single().songs.first()
        after.delete(id)
        val fresh = Song("fixture", JSONObject("""{"id":0,"title":"新版","extra":42,"vip":true,"mv":91,
            "rawLrc":"[00:02]歌词","qualities":{"flac":{"loudness":-14,"url":"private"}}}"""))
        after.toggleFavorite(fresh)
        val favorite = after.state.value.favorites.last()
        assertEquals(queued.key, favorite.key)
        withContext(Dispatchers.Main) {
            assertTrue(favorite.ref != null && favorite.hasEmbeddedLyric && favorite.isVip)
            assertEquals("91", favorite.mvId)
            assertEquals("无损", tv.prism.ui.qualityTagOf(favorite))
            assertFalse(favorite.displayData.has("extra"))
            assertFalse(favorite.displayData.toString().contains("private"))
            assertEquals(-14.0, tv.prism.playback.AudioLoudness.resolveForSong(favorite, JSONObject(), "flac")!!.loudnessLufs!!, 0.0)
        }
        after.restoreBackup(LibraryState()) {}
        after.record(queued)
        withContext(Dispatchers.Main) {
            assertEquals(0, queued.loadData().getInt("extra"))
            assertEquals(42, favorite.loadData().getInt("extra"))
            assertEquals(0, after.state.value.recent.single().loadData().getInt("extra"))
        }
        val resume = ResumeStore(storage)
        resume.write(listOf(queued, favorite, queued), 1, 9900)
        after.close()
        val cold = MusicLibrary(storage, coldStart = true)
        assertEquals(listOf(0, 42, 0), resume.read()!!.songs.map { it.data.getInt("extra") })
        assertEquals(0, cold.state.value.recent.single().loadData().getInt("extra"))
        cold.close()
    }

    @Test fun songsWithoutArtworkStayWithoutArtworkInHistory() = runBlocking {
        val storage = isolatedContext()
        val data = JSONObject().put("id", "track").put("title", "歌曲")
        val song = Song("plugin", data, "source")
        val library = MusicLibrary(storage)
        library.record(song)
        val restored = MusicLibrary(storage).state.value.recent.single()
        assertEquals("", restored.artwork)
        assertFalse(restored.data.has("artwork"))
    }

    @Test fun searchSessionPaginatesDeduplicatesAndReusesNavigationCache() = runBlocking(Dispatchers.Main) {
        val plugin = Plugin(
            "fixture", "", """
                module.exports = { platform: "Search Fixture", version: "1", search(q, page) {
                    const first = { id: 1, title: q };
                    return { data: page === 1 ? [first, first] : [first, { id: 2, title: "More" }], isEnd: false };
                }};
            """.trimIndent(), JSONObject().put("search", true), JSONObject(),
        )
        val secondPlugin = Plugin(
            "fixture-b", "", """
                module.exports = { platform: "Second Fixture", version: "1", search(q) {
                    return { data: [{ id: 9, title: q + "-B" }], isEnd: true };
                }};
            """.trimIndent(), JSONObject().put("search", true), JSONObject(),
        )
        val preferences = context.getSharedPreferences("search-fixture-${UUID.randomUUID()}", Context.MODE_PRIVATE)
        var page = SearchResultsPage()
        var notice = ""
        var finished = kotlinx.coroutines.CompletableDeferred<Unit>()
        val session = SearchSession(this, PluginClient(context), preferences) { update ->
            when (update) {
                is SearchUpdate.Page -> page = update.value
                is SearchUpdate.Notice -> notice = update.value
                is SearchUpdate.Running -> if (!update.value) finished.complete(Unit)
                else -> Unit
            }
        }
        suspend fun search(
            selected: List<Plugin> = listOf(plugin),
            append: Boolean = false,
            navigating: Boolean = false,
        ) {
            finished = kotlinx.coroutines.CompletableDeferred()
            session.search("Fixture", "music", selected, append, navigating, false, page) {}
            if (session.isRunning) withTimeout(20_000) { finished.await() }
        }
        search()
        assertEquals(notice, listOf("Fixture"), page.songs.map { it.title })
        assertEquals(mapOf("fixture" to 2), page.nextPages)
        search(append = true)
        assertEquals(listOf("Fixture", "More"), page.songs.map { it.title })
        assertEquals(mapOf("fixture" to 3), page.nextPages)
        search(append = true) // Page 3 repeats page 2 even though the source advertises more.
        assertTrue(page.nextPages.isEmpty())
        assertEquals(listOf("Fixture", "More"), page.songs.map { it.title })
        search(navigating = true)
        assertTrue(page.nextPages.isEmpty())
        assertEquals(listOf("Fixture", "More"), page.songs.map { it.title })
        assertFalse(session.isRunning)

        // Switching from all sources to a single source reuses per-source cached slices synchronously.
        search(selected = listOf(plugin, secondPlugin))
        assertEquals(2, page.songs.size)
        assertEquals(setOf("Fixture", "Fixture-B"), page.songs.map { it.title }.toSet())
        session.search("Fixture", "music", listOf(secondPlugin), append = false, navigating = true, deferSubmission = false, initialPage = page) {}
        assertFalse(session.isRunning)
        assertEquals(listOf("Fixture-B"), page.songs.map { it.title })
        session.search("Fixture", "music", listOf(plugin, secondPlugin), append = false, navigating = true, deferSubmission = false, initialPage = page) {}
        assertFalse(session.isRunning)
        assertEquals(2, page.songs.size)
        assertEquals(setOf("Fixture", "Fixture-B"), page.songs.map { it.title }.toSet())
    }

    @Test fun pluginSearchAndSubscriptionRollback() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            val api = server.url("/search").toString()
            val script = """
                const axios=require('axios');
                module.exports={platform:'测试音源', version:'1', userVariables:[{key:'source'}],
                async search(q){ const r=await axios.get('$api',{params:{name:q,source:env.getUserVariables().source}}); return {data:r.data}; },
                async getMediaSource(song){return {url:song.url,headers:{'X-Prism-Test':'ok'}}}};
            """.trimIndent()
            val client = PluginClient(context)
            val metadata = client.call(script, JSONObject(), "describe") as JSONObject
            assertEquals("测试音源", metadata.getString("platform"))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("[{\"id\":\"1\",\"title\":\"测试歌\",\"extra\":\"保留\"}]"))
            val found = client.call(script, JSONObject().put("source", "chosen"), "search", JSONArray().put("hello").put(1).put("music")) as JSONObject
            assertEquals("保留", found.getJSONArray("data").getJSONObject(0).getString("extra"))
            val request = server.takeRequest(3, TimeUnit.SECONDS)!!
            assertEquals("chosen", request.requestUrl!!.queryParameter("source"))
            server.enqueue(MockResponse().setBody(script))
            val repository = Plugins(isolatedContext(), client)
            val importedStandalone = repository.importUrl(server.url("/source.js").toString())
            assertFalse(importedStandalone.failed)
            assertTrue("Standalone .js import must not be stored in JSON subscriptions", repository.state.value.subscriptions.isEmpty())
            assertEquals("1", repository.state.value.plugins.first { it.name == "测试音源" }.metadata.getString("version"))
            server.enqueue(MockResponse().setResponseCode(500))
            val report = repository.updateAllInstalled()
            assertTrue(report.failed)
            assertTrue(report.message.contains("HTTP 500"))
            assertEquals("1", repository.state.value.plugins.first { it.name == "测试音源" }.metadata.getString("version"))
        } finally { server.shutdown() }
    }

    @Test fun manifestSyncKeepsConfigurationAndLastWorkingVersion() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            val client = PluginClient(context)
            val repository = Plugins(isolatedContext(), client)
            val manifest = """{"plugins":[{"name":"fixture","url":"../fixture.js"}]}"""
            val v1 = "module.exports={platform:(env.getUserVariables().token?'Mutated':'Subscription'),version:(env.getUserVariables().token?'999':'1'),userVariables:[{key:'token'}],supportedQualities:(env.getUserVariables().token?['128k','hires']:['128k']),supportedVideoQualities:(env.getUserVariables().token?['720p','4k']:['720p'])}"
            val v2 = "module.exports={platform:(env.getUserVariables().token?'Mutated':'Subscription'),version:(env.getUserVariables().token?'999':'2'),userVariables:[{key:'token'}],supportedQualities:(env.getUserVariables().token?['128k','hires']:['128k']),supportedVideoQualities:(env.getUserVariables().token?['720p','4k']:['720p'])}"
            server.enqueue(MockResponse().setBody(manifest)); server.enqueue(MockResponse().setBody(v1))
            val report = repository.importUrl(server.url("/list/index.json").toString())
            assertFalse(report.failed)
            val plugin = repository.state.value.plugins.single()
            assertEquals("[\"128k\"]", plugin.metadata.getJSONArray("supportedQualities").toString())
            repository.setVariables(plugin.id, JSONObject().put("token", "saved"))
            repository.awaitTierRefresh()
            val updatedV1 = repository.state.value.plugins.single().metadata
            assertEquals("[\"128k\",\"hires\"]", updatedV1.getJSONArray("supportedQualities").toString())
            assertEquals("[\"720p\",\"4k\"]", updatedV1.getJSONArray("supportedVideoQualities").toString())
            assertEquals("Subscription", updatedV1.getString("platform"))
            assertEquals("1", updatedV1.getString("version"))
            server.enqueue(MockResponse().setBody(manifest)); server.enqueue(MockResponse().setBody(v2))
            assertFalse(repository.updateAllInstalled().failed)
            repository.awaitTierRefresh()
            assertEquals("2", repository.state.value.plugins.single().metadata.getString("version"))
            assertEquals("saved", repository.state.value.plugins.single().variables.getString("token"))
            assertEquals("[\"128k\",\"hires\"]", repository.state.value.plugins.single().metadata.getJSONArray("supportedQualities").toString())
            server.enqueue(MockResponse().setBody(manifest)); server.enqueue(MockResponse().setBody("not valid JS @"))
            assertTrue(repository.updateAllInstalled().failed)
            assertEquals("2", repository.state.value.plugins.single().metadata.getString("version"))

            // Versioned script URLs inside the same subscription update in-place without duplicate prompts.
            val versionedManifest = """{"plugins":[{"name":"fixture","url":"../fixture-v3.js"}]}"""
            val v3 = "module.exports={platform:'Subscription',version:(env.getUserVariables().token?'999':'3'),userVariables:[{key:'token'}],supportedQualities:(env.getUserVariables().token?['128k','hires']:['128k'])}"
            server.enqueue(MockResponse().setBody(versionedManifest)); server.enqueue(MockResponse().setBody(v3))
            val migrated = repository.updateAllInstalled()
            repository.awaitTierRefresh()
            assertFalse(migrated.failed)
            assertTrue(migrated.replacements.isEmpty())
            assertEquals(1, repository.state.value.plugins.size)
            assertEquals(plugin.id, repository.state.value.plugins.single().id)
            assertEquals("3", repository.state.value.plugins.single().metadata.getString("version"))
            assertEquals("saved", repository.state.value.plugins.single().variables.getString("token"))
            assertEquals("[\"128k\",\"hires\"]", repository.state.value.plugins.single().metadata.getJSONArray("supportedQualities").toString())
            assertEquals(server.url("/fixture-v3.js").toString(), repository.state.value.plugins.single().url)
            repository.setVariables(plugin.id, JSONObject())
            repository.awaitTierRefresh()
            assertEquals("[\"128k\"]", repository.state.value.plugins.single().metadata.getJSONArray("supportedQualities").toString())
        } finally { server.shutdown() }
    }

    // Fixture: two seconds of synthetic 440 Hz AAC, packaged as fragmented MP4 with
    // Shaka Packager v3.4.2, --protection_systems CommonSystem and --clear_lead 0.
    @Test fun playsSingleKeyCencAudioThroughController() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val tone = instrumentation.context.assets.open("cenc-tone.mp4").use { it.readBytes() }
        val server = MockWebServer()
        server.enqueue(MockResponse().setHeader("Content-Type", "audio/mp4").setBody(Buffer().write(tone)))
        server.start()
        lateinit var future: ListenableFuture<MediaController>
        instrumentation.runOnMainSync {
            future = MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
        }
        try {
            val player = future.get(15, TimeUnit.SECONDS)
            val ended = CountDownLatch(1)
            val source = JSONObject().put("url", server.url("/tone.mp4").toString())
                .put("cek", "ffeeddccbbaa99887766554433221100")
            instrumentation.runOnMainSync {
                player.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == Player.STATE_ENDED) ended.countDown()
                    }
                })
                player.setMediaItem(audioMediaItem(Song("test", JSONObject().put("title", "Test tone")), source))
                player.prepare()
                player.play()
            }
            assertTrue("CENC test tone did not finish", ended.await(15, TimeUnit.SECONDS))
        } finally {
            instrumentation.runOnMainSync { MediaController.releaseFuture(future) }
            server.shutdown()
        }
    }

    @Test fun externalLyricsRequireMatchingSongAndRecording() {
        val song = Song("fixture", JSONObject().put("id", "1").put("title", "Track")
            .put("artist", "Alice / Bob").put("album", "Album").put("duration", 180))
        fun score(title: String = "Track", artist: String = "Bob & Alice", album: String = "Album", duration: Double = 180.0) =
            tv.prism.lyrics.LyricSources.matchScore(title, artist, album, duration, song, timed = true)
        assertNotNull(score())
        assertNotNull(score(album = ""))
        assertNull(score(title = "Track (Live)"))
        assertNull(score(artist = "Alice"))
        assertNull(score(album = "Remixes"))
        assertNull(score(duration = 195.0))
        assertNull(score(album = "", duration = 0.0))
    }

    @Test fun repeatOneSeeksToStartWithoutReplacingTheMediaItem() {
        val file = java.io.File.createTempFile("repeat-one", ".wav", context.cacheDir)
        file.writeBytes(wave())
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as MainActivity
        try {
            var controller: MediaController? = null
            val deadline = android.os.SystemClock.elapsedRealtime() + 10_000
            while (controller == null && android.os.SystemClock.elapsedRealtime() < deadline) {
                instrumentation.runOnMainSync { controller = activity.controller }
                if (controller == null) Thread.sleep(50)
            }
            val player = requireNotNull(controller)
            val audio = MediaItem.fromUri(android.net.Uri.fromFile(file))
            val loops = CountDownLatch(2)
            instrumentation.runOnMainSync {
                activity.resumePending = -1
                activity.resolving?.cancel()
                activity.resetStream(player)
                activity.playbackPhase = tv.prism.playback.PlaybackPhase.Buffering
                activity.queue = listOf(Song("fixture", JSONObject().put("id", "repeat")))
                activity.queueIndex = 0
                tv.prism.playback.ActiveQueue.radio = false
                activity.playMode = tv.prism.playback.PlaybackMode.REPEAT_ONE
                val item = tv.prism.playback.ActiveQueue.attempt.begin(audio)
                player.addListener(object : Player.Listener {
                    override fun onPositionDiscontinuity(
                        oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int,
                    ) {
                        if (reason == Player.DISCONTINUITY_REASON_SEEK &&
                            newPosition.positionMs == 0L && newPosition.mediaItem?.mediaId == item.mediaId
                        ) loops.countDown()
                    }
                })
                player.setMediaItem(item)
                player.prepare()
                player.play()
            }
            val replayed = loops.await(15, TimeUnit.SECONDS)
            instrumentation.runOnMainSync {
                assertTrue(
                    "Expected two replays. Remaining: ${loops.count}, phase: ${activity.playbackPhase}, " +
                        "state: ${player.playbackState}, position: ${player.currentPosition}, seekable: ${player.isCurrentMediaItemSeekable}",
                    replayed,
                )
            }
        } finally {
            instrumentation.runOnMainSync {
                activity.exitingAfterResumeSave = true
                activity.resetStream(activity.controller)
                activity.queue = emptyList()
                activity.queueIndex = -1
                activity.finish()
            }
            file.delete()
        }
    }

    @Test fun playerAcceptsAudioAndForwardsPluginHeaders() {
        val server = MockWebServer(); server.start()
        try {
            server.enqueue(MockResponse().setHeader("Content-Type", "audio/wav").setBody(Buffer().write(wave())))
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            lateinit var future: ListenableFuture<MediaController>
            instrumentation.runOnMainSync {
                future = MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
            }
            val controller = future.get(20, TimeUnit.SECONDS)
            val audioUrl = server.url("/audio.wav").toString()
            val ready = CountDownLatch(1)
            instrumentation.runOnMainSync {
                controller.addListener(object : Player.Listener { override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_READY) ready.countDown() } })
                val headers = Bundle().apply { putString("X-Prism-Test", "ok") }
                val metadata = MediaMetadata.Builder().setTitle("WAV").setExtras(Bundle().apply { putBundle("headers", headers) }).build()
                controller.setMediaItem(MediaItem.Builder().setUri(audioUrl).setMediaMetadata(metadata).build())
                controller.prepare(); controller.play()
            }
            assertTrue("播放器未进入 READY", ready.await(25, TimeUnit.SECONDS))
            assertEquals("ok", server.takeRequest(5, TimeUnit.SECONDS)?.getHeader("X-Prism-Test"))
            instrumentation.runOnMainSync { MediaController.releaseFuture(future) }
        } finally { server.shutdown() }
    }

    @Test fun backFromHomeStopsPlayback() {
        val server = MockWebServer(); server.start()
        try {
            server.enqueue(MockResponse().setHeader("Content-Type", "audio/wav").setBody(Buffer().write(wave(30))))
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            lateinit var future: ListenableFuture<MediaController>
            instrumentation.runOnMainSync { future = MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync() }
            val controller = future.get(20, TimeUnit.SECONDS)
            val audioUrl = server.url("/audio.wav").toString()
            val ready = CountDownLatch(1)
            val stopped = CountDownLatch(1)
            instrumentation.runOnMainSync {
                controller.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == Player.STATE_READY) ready.countDown()
                        if (state == Player.STATE_IDLE && ready.count == 0L) stopped.countDown()
                    }
                })
                controller.setMediaItem(MediaItem.fromUri(audioUrl))
                controller.prepare(); controller.play()
            }
            assertTrue("播放器未进入 READY", ready.await(25, TimeUnit.SECONDS))
            Thread.sleep(1000) // Allow the activity's controller to connect before pressing Back.
            // Injected BACK events carry no FLAG_SYSTEM, so Compose's key flow consumes the down
            // event and the platform never reaches the activity's back callback. Drive that
            // callback directly to cover the app's own back handling.
            instrumentation.runOnMainSync {
                @Suppress("DEPRECATION")
                activity.onBackPressed()
                if (!activity.isFinishing) {
                    @Suppress("DEPRECATION")
                    activity.onBackPressed()
                }
            }
            assertTrue("退出首页后播放服务未停止", stopped.await(10, TimeUnit.SECONDS))
            instrumentation.runOnMainSync { MediaController.releaseFuture(future); if (!activity.isFinishing) activity.finish() }
        } finally { server.shutdown() }
    }

    private fun isolatedFullContext(): Context = object : ContextWrapper(context) {
        private val id = "protocol-test-${UUID.randomUUID()}"
        private val files = File(context.cacheDir, "$id-files").apply { mkdirs() }
        private val cache = File(context.cacheDir, "$id-cache").apply { mkdirs() }
        override fun getFilesDir(): File = files
        override fun getCacheDir(): File = cache
        override fun getSharedPreferences(name: String, mode: Int) =
            context.getSharedPreferences("$id-$name", mode)
    }

    @Test fun primaryKeyIsIgnoredAndLegacyStorageMigratesWithoutDataLoss() = runBlocking {
        val storage = isolatedFullContext()
        // 1) A plugin declaring deprecated primaryKey: ["bvid"] must NEVER merge distinct id分P tracks.
        val biliPlugin = Plugin(
            "bili",
            "",
            "",
            JSONObject().put("platform", "Bilibili").put("primaryKey", JSONArray(listOf("bvid"))),
            JSONObject(),
        )
        val part1 = JSONObject().put("id", "cid-1001").put("bvid", "BV1xx411c7mD").put("title", "分P 1")
        val part2 = JSONObject().put("id", "cid-1002").put("bvid", "BV1xx411c7mD").put("title", "分P 2")
        val song1 = biliPlugin.song(part1)
        val song2 = biliPlugin.song(part2)
        assertEquals("bili:cid-1001", song1.key)
        assertEquals("bili:cid-1002", song2.key)
        assertNotEquals(song1.key, song2.key)

        // Fallback when id is missing still produces stable non-empty keys.
        val noIdSong = biliPlugin.song(JSONObject().put("bvid", "BV1only").put("title", "无ID"))
        assertTrue(noIdSong.key.startsWith("bili:") && noIdSong.key.length > "bili:".length)
        val noIdSubject = SavedSubject("bili", "artist", JSONObject().put("name", "某UP主"))
        assertEquals("bili:artist:某UP主", noIdSubject.key)

        val library = MusicLibrary(storage)
        library.toggleFavorite(song1)
        library.toggleFavorite(song2)
        library.create("分P 歌单", listOf(song1, song2))
        val reloaded = MusicLibrary(storage).state.value
        assertEquals(2, reloaded.favorites.size)
        assertEquals(setOf(song1.key, song2.key), reloaded.favorites.map { it.key }.toSet())
        assertEquals(2, reloaded.playlists.single().songs.size)

        // 2) Legacy music-library.json and playback-resume.json with old primaryKey arrays lose 0 entries.
        val legacyStorage = isolatedFullContext()
        val legacyLibraryJson = JSONObject()
            .put("favorites", JSONArray()
                .put(JSONObject().put("pluginId", "bili").put("sourceName", "B站")
                    .put("primaryKey", JSONArray(listOf("bvid")))
                    .put("data", JSONObject().put("id", "p1").put("bvid", "BV1legacy").put("title", "旧分P1")))
                .put(JSONObject().put("pluginId", "bili").put("sourceName", "B站")
                    .put("primaryKey", JSONArray(listOf("bvid")))
                    .put("data", JSONObject().put("id", "p2").put("bvid", "BV1legacy").put("title", "旧分P2")))
                .put(JSONObject().put("pluginId", "compound").put("sourceName", "旧源")
                    .put("primaryKey", JSONArray(listOf("id", "cid")))
                    .put("data", JSONObject().put("id", "same").put("cid", "c1").put("title", "旧复合1")))
                .put(JSONObject().put("pluginId", "compound").put("sourceName", "旧源")
                    .put("primaryKey", JSONArray(listOf("id", "cid")))
                    .put("data", JSONObject().put("id", "same").put("cid", "c2").put("title", "旧复合2"))))
            .put("recent", JSONArray()
                .put(JSONObject().put("pluginId", "bili").put("sourceName", "B站")
                    .put("primaryKey", JSONArray(listOf("bvid")))
                    .put("data", JSONObject().put("id", "r1").put("bvid", "BV1recent").put("title", "最近1"))))
            .put("playlists", JSONArray()
                .put(JSONObject().put("id", "pl-1").put("name", "旧歌单").put("platform", "custom")
                    .put("songs", JSONArray()
                        .put(JSONObject().put("pluginId", "bili").put("sourceName", "B站")
                            .put("primaryKey", JSONArray(listOf("id", "cid")))
                            .put("data", JSONObject().put("id", "s1").put("cid", "1")))
                        .put(JSONObject().put("pluginId", "bili").put("sourceName", "B站")
                            .put("primaryKey", JSONArray(listOf("id", "cid")))
                            .put("data", JSONObject().put("id", "s2").put("cid", "2"))))))
            .put("subjects", JSONArray()
                .put(JSONObject().put("pluginId", "bili").put("kind", "artist").put("sourceName", "B站")
                    .put("primaryKey", JSONArray(listOf("id", "mid")))
                    .put("data", JSONObject().put("id", "u1").put("mid", "m1").put("name", "歌手A")))
                .put(JSONObject().put("pluginId", "bili").put("kind", "album").put("sourceName", "B站")
                    .put("primaryKey", JSONArray(listOf("bvid")))
                    .put("data", JSONObject().put("id", "al1").put("bvid", "BV1al").put("title", "专辑A"))))
            .put("listens", JSONArray()
                .put(JSONObject().put("pluginId", "bili").put("sourceName", "B站")
                    .put("primaryKey", JSONArray(listOf("bvid")))
                    .put("data", JSONObject().put("id", "l1").put("bvid", "BV1l"))
                    .put("days", JSONObject().put("20000", 3))
                    .put("lastPlayed", 1_700_000_000_000L)))
        File(legacyStorage.filesDir, "music-library.json").writeText(legacyLibraryJson.toString())

        val migratedLib = MusicLibrary(legacyStorage)
        val migratedState = migratedLib.state.value
        assertNull(migratedState.error)
        assertEquals(4, migratedState.favorites.size)
        assertEquals(4, migratedState.favorites.map { it.key }.toSet().size)
        val legacyCompound1 = migratedState.favorites.first { it.title == "旧复合1" }
        val legacyCompound2 = migratedState.favorites.first { it.title == "旧复合2" }
        assertNotEquals(legacyCompound1.key, legacyCompound2.key)
        assertEquals("bili:p1", migratedState.favorites.first { it.title == "旧分P1" }.key)
        assertEquals("bili:p2", migratedState.favorites.first { it.title == "旧分P2" }.key)
        assertEquals(1, migratedState.recent.size)
        assertEquals(2, migratedState.playlists.single().songs.size)
        assertEquals(2, migratedState.subjects.size)
        assertEquals(1, migratedState.listens.size)
        // Operating on one collided legacy favorite must NOT remove the sibling, and survives restart.
        migratedLib.toggleFavorite(legacyCompound1)
        val afterRemovingOne = MusicLibrary(legacyStorage).state.value
        assertEquals(3, afterRemovingOne.favorites.size)
        assertFalse(afterRemovingOne.favorites.any { it.title == "旧复合1" })
        assertTrue(afterRemovingOne.favorites.any { it.title == "旧复合2" })
        // New write omits deprecated primaryKey while retaining every remaining migrated item.
        val addedSong = Song("bili", JSONObject().put("id", "new-1").put("title", "新曲"), "B站")
        migratedLib.toggleFavorite(addedSong)
        val rewrittenText = migratedLib.snapshotForBackup().toBackupJson().toString()
        assertFalse(rewrittenText.contains("\"primaryKey\""))
        assertEquals(4, MusicLibrary(legacyStorage).state.value.favorites.size)
        // Removing the second collided favorite also works cleanly after reload.
        val reloadedLib = MusicLibrary(legacyStorage)
        reloadedLib.toggleFavorite(reloadedLib.state.value.favorites.first { it.title == "旧复合2" })
        assertEquals(3, MusicLibrary(legacyStorage).state.value.favorites.size)
        assertFalse(MusicLibrary(legacyStorage).state.value.favorites.any { it.title == "旧复合2" })

        // Legacy playback-resume.json with primaryKey arrays migrates cleanly without losing entries.
        val legacyResumeJson = JSONObject()
            .put("queue", JSONArray()
                .put(JSONObject().put("pluginId", "bili").put("sourceName", "B站")
                    .put("primaryKey", JSONArray(listOf("bvid")))
                    .put("data", JSONObject().put("id", "q1").put("bvid", "BV1q")))
                .put(JSONObject().put("pluginId", "bili").put("sourceName", "B站")
                    .put("primaryKey", JSONArray(listOf("bvid")))
                    .put("data", JSONObject().put("id", "q2").put("bvid", "BV1q"))))
            .put("index", 1)
            .put("position", 54_321L)
            .put("radio", true)
            .put("radioRecent", JSONArray().put("recent-track"))
        File(legacyStorage.filesDir, "playback-resume.json").writeText(legacyResumeJson.toString())
        val resume = ResumeStore(legacyStorage)
        val legacySnapshot = resume.read()!!
        assertEquals(2, legacySnapshot.songs.size)
        assertEquals("bili:q1", legacySnapshot.songs[0].key)
        assertEquals("bili:q2", legacySnapshot.songs[1].key)
        assertEquals(1, legacySnapshot.index)
        assertEquals(54_321L, legacySnapshot.position)
        assertTrue(legacySnapshot.radio)

        val largeQueue = (0 until 650).map { biliPlugin.song(JSONObject().put("id", "track-$it").put("bvid", "BV1same")) }
        resume.write(largeQueue, 455, 12_345L, radio = true, radioRecent = listOf("recent-track"))
        assertFalse(File(legacyStorage.filesDir, "playback-resume.json").readText().contains("\"primaryKey\""))
        val snapshot = resume.read()!!
        assertEquals(300, snapshot.songs.size)
        assertEquals(largeQueue[455].key, snapshot.songs[snapshot.index].key)
        assertEquals(12_345L, snapshot.position)

        // 3) Legacy PinnedSources entries with composite keys and primaryKey arrays still resolve cleanly.
        val replacementPlugin = Plugin(
            "rep",
            "",
            "",
            JSONObject().put("platform", "Backup").put("media", true),
            JSONObject(),
        )
        val legacyPrefs = legacyStorage.getSharedPreferences(PinnedSources.PREFS_NAME, Context.MODE_PRIVATE)
        val idCompositeKey = """bili:composite:[["id","orig-1"],["cid","101"]]"""
        val bvidCompositeKey = """bili:composite:[["bvid","BV1pin"]]"""
        legacyPrefs.edit()
            .putString(
                idCompositeKey,
                JSONObject()
                    .put("pluginId", "rep")
                    .put("sourceName", "Backup")
                    .put("primaryKey", JSONArray(listOf("id", "cid")))
                    .put("data", JSONObject().put("id", "rep-1").put("cid", "201"))
                    .put("pinnedAt", 1_000L)
                    .toString(),
            )
            .putString(
                bvidCompositeKey,
                JSONObject()
                    .put("pluginId", "rep")
                    .put("sourceName", "Backup")
                    .put("primaryKey", JSONArray(listOf("bvid")))
                    .put("data", JSONObject().put("id", "rep-2").put("bvid", "BV1rep"))
                    .put("pinnedAt", 2_000L)
                    .toString(),
            )
            .commit()
        val pins = PinnedSources(legacyStorage)
        val origIdSong = biliPlugin.song(JSONObject().put("id", "orig-1").put("cid", "101"))
        val origBvidSong = biliPlugin.song(JSONObject().put("id", "orig-2").put("bvid", "BV1pin"))
        assertEquals("rep:rep-1", pins.resolve(origIdSong, listOf(biliPlugin, replacementPlugin))?.key)
        assertEquals("rep:rep-2", pins.resolve(origBvidSong, listOf(biliPlugin, replacementPlugin))?.key)
        val pinnedLibrary = MusicLibrary(legacyStorage)
        pinnedLibrary.record(origBvidSong)
        val stored = pinnedLibrary.state.value.recent.first()
        withContext(Dispatchers.Main) {
            assertEquals("rep:rep-2", pins.resolve(stored, listOf(biliPlugin, replacementPlugin))?.key)
        }
        pinnedLibrary.close()
        assertTrue(pins.isPinnedTo(origBvidSong.key, "rep:rep-2"))
        assertTrue(pins.unpin(origBvidSong.key))
        assertNull(pins.resolve(origBvidSong, listOf(biliPlugin, replacementPlugin)))
    }

    @Test fun resumeRemapsInvalidEntriesAndClearsAnEmptyQueue() {
        val storage = isolatedContext()
        val file = File(storage.filesDir, "playback-resume.json")
        fun entry(id: String) = JSONObject().put("pluginId", "fixture").put("data", JSONObject().put("id", id))
        val root = JSONObject().put("queue", JSONArray().put(entry("a")).put("bad").put(entry("b")).put(entry("c")))
            .put("index", 2).put("position", 90_000).put("shuffleOrder", JSONArray(listOf(2, 1, 3, 0)))
        val resume = ResumeStore(storage)
        file.writeText(root.toString())
        val kept = resume.read()!!
        assertEquals("fixture:b", kept.songs[kept.index].key)
        assertEquals(90_000L, kept.position)
        assertEquals(listOf(1, 2, 0), kept.shuffleOrder)
        assertFalse(kept.wasPlaying)
        file.writeText(root.put("index", 1).put("wasPlaying", true).toString())
        val moved = resume.read()!!
        assertEquals("fixture:b", moved.songs[moved.index].key)
        assertEquals(0L, moved.position)
        assertFalse(moved.wasPlaying)
        val padding = "p".repeat(34_000)
        val queue = List(300) { Song("fixture", JSONObject().put("id", it).put("opaque", padding)) }
        resume.write(queue, 200, 1234L)
        val large = resume.read()!!
        assertEquals(300, large.songs.size)
        assertEquals(200, large.index)
        assertTrue(large.songs.all { it.data.optString("opaque") == padding })
        resume.write(emptyList(), -1, 0)
        assertNull(resume.read())
        assertFalse(file.exists())
    }

    @Test fun libraryRecoversLegacyBackupAndKeepsUnreadableFile() = runBlocking {
        val storage = isolatedContext()
        val file = File(storage.filesDir, "music-library.json")
        val backup = File(storage.filesDir, "music-library.json.bak")
        val legacy = """{"playlists":[{"id":"one","name":"要保留的歌单","songs":[]}]}"""
        backup.writeText(legacy)
        val recovered = MusicLibrary(storage)
        assertEquals("要保留的歌单", recovered.state.value.playlists.single().name)
        assertFalse(file.exists())
        recovered.delete("one")
        recovered.close()
        // Simulate interruption between SQLite commit and cleanup. Empty stays empty.
        file.writeText(legacy)
        assertTrue(MusicLibrary(storage).state.value.playlists.isEmpty())

        val damaged = isolatedContext()
        val brokenFile = File(damaged.filesDir, "music-library.json")
        val broken = """{"playlists":"corrupt"}"""
        brokenFile.writeText(broken)
        val unreadable = MusicLibrary(damaged)
        assertNotNull(unreadable.state.value.error)
        assertTrue(runCatching { unreadable.create("不应写入") }.isFailure)
        assertEquals(broken, brokenFile.readText())
        unreadable.close()
        brokenFile.writeText(legacy)
        assertEquals("要保留的歌单", MusicLibrary(damaged).state.value.playlists.single().name)

        val corrupt = isolatedContext()
        val dbFile = File(corrupt.filesDir, "music-library.db")
        MusicLibrary(corrupt).apply { create("原歌单"); close() }
        java.io.RandomAccessFile(dbFile, "rw").use { it.write(0) }
        val before = dbFile.readBytes()
        val blocked = MusicLibrary(corrupt)
        assertNotNull(blocked.state.value.error)
        assertTrue(runCatching { blocked.create("blocked") }.isFailure)
        assertTrue(before.contentEquals(dbFile.readBytes()))
        val huge = "p".repeat(2200 * 1024)
        val fixture = Song("fixture", JSONObject().put("id", "large").put("opaque", huge))
        blocked.prepareRestore()
        RestoreJournal(corrupt).prepare(null, emptyMap())
        blocked.close()
        RestoreJournal(corrupt).recover()
        val retry = MusicLibrary(corrupt)
        assertNotNull(retry.state.value.error)
        retry.prepareRestore()
        retry.restoreBackup(LibraryState(favorites = listOf(fixture))) {}
        retry.close()
        val restored = MusicLibrary(corrupt)
        val track = restored.state.value.favorites.single()
        assertTrue(huge == track.loadData().getString("opaque"))
        assertTrue(huge == track.data.getString("opaque"))
        val unreadableSubject = SavedSubject("fixture", "album", fixture.data)
        assertTrue(runCatching { restored.toggleSubject(unreadableSubject) }.isFailure)
        assertTrue(restored.state.value.subjects.isEmpty())
        assertTrue(before.contentEquals(dbFile.readBytes()))
        restored.close()
    }

    @Test fun pluginUpdatesFollowSrcUrlAndRejectVersionDowngrades() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            assertTrue(compareVersions("1.0.0", "1.0.0-rc.2")!! > 0)
            assertTrue(compareVersions("1.0.0-beta.10", "1.0.0-beta.2")!! > 0)
            assertEquals(0, compareVersions("1.0.0+new", "1.0.0+old"))
            val repository = Plugins(isolatedContext(), PluginClient(context))
            val source = "module.exports={platform:'Version fixture',version:'2.0.0',srcUrl:'/updates/current.js'}"
            repository.importSource(source, server.url("/original.js").toString())
            val plugin = repository.state.value.plugins.single()
            repository.setVariables(plugin.id, JSONObject().put("label", "kept"))
            server.enqueue(MockResponse().setBody(source.replace("2.0.0", "2.1.0")))
            repository.refresh(plugin.id)
            assertEquals("/updates/current.js", server.takeRequest(3, TimeUnit.SECONDS)!!.path)
            server.enqueue(MockResponse().setBody(source.replace("2.0.0", "1.9.0")))
            assertTrue(runCatching { repository.refresh(plugin.id) }.isFailure)
            assertEquals("2.1.0", repository.state.value.plugins.single().metadata.getString("version"))
            assertEquals("kept", repository.state.value.plugins.single().variables.getString("label"))
            val localSource = source.replace("/updates/current.js", server.url("/local-update.js").toString()).replace("2.0.0", "2.2.0")
            val replacement = repository.importSource(localSource).replacements.single()
            repository.confirmReplacement(replacement)
            val local = repository.state.value.plugins.single()
            assertEquals(plugin.id, local.id)
            server.enqueue(MockResponse().setBody(localSource.replace("2.2.0", "2.3.0")))
            repository.refresh(local.id)
            assertEquals("/updates/current.js", server.takeRequest(3, TimeUnit.SECONDS)!!.path)
            assertEquals("/local-update.js", server.takeRequest(3, TimeUnit.SECONDS)!!.path)
            assertEquals(1, repository.state.value.plugins.size)
            assertEquals("2.3.0", repository.state.value.plugins.single().metadata.getString("version"))
        } finally { server.shutdown() }
    }

    @Test fun mediaCacheHonorsMaxAgeAndIgnoresDeprecatedCacheControl() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            val storage = isolatedFullContext()
            val repository = Plugins(storage, PluginClient(context))
            var nowMs = 1_000_000_000L
            repository.mediaCacheClock = { nowMs }

            // 1) Plugin declares deprecated cacheControl:'no-store' — MUST BE IGNORED.
            val noStoreSource = "const axios=require('axios');module.exports={platform:'MaxAge NoStore Fixture',cacheControl:'no-store',getMediaSource:async function(){return (await axios.get('${server.url("/resolve")}')).data}}"
            repository.importSource(noStoreSource)
            val noStorePlugin = repository.state.value.plugins.single()

            // Omitted maxAge -> default 600s TTL (overrides deprecated cacheControl:'no-store').
            val defaultSong = noStorePlugin.song(JSONObject().put("id", "default-ttl"))
            server.enqueue(MockResponse().setBody("""{"url":"https://media.example.test/default-1"}"""))
            server.enqueue(MockResponse().setBody("""{"url":"https://media.example.test/default-2"}"""))
            assertEquals("https://media.example.test/default-1", repository.mediaSource(noStorePlugin, defaultSong, "standard")!!.getString("url"))
            nowMs += 599_000L
            assertEquals("https://media.example.test/default-1", repository.mediaSource(noStorePlugin, defaultSong, "standard")!!.getString("url"))
            assertEquals(1, server.requestCount)
            nowMs += 1_000L // 600s elapsed -> expired, must re-invoke getMediaSource.
            assertEquals("https://media.example.test/default-2", repository.mediaSource(noStorePlugin, defaultSong, "standard")!!.getString("url"))
            assertEquals(2, server.requestCount)

            // Non-numeric maxAge -> also defaults to 600s TTL.
            val badMaxAgeSong = noStorePlugin.song(JSONObject().put("id", "bad-maxage"))
            server.enqueue(MockResponse().setBody("""{"url":"https://media.example.test/nonnum-1","maxAge":"invalid"}"""))
            server.enqueue(MockResponse().setBody("""{"url":"https://media.example.test/nonnum-2","maxAge":"invalid"}"""))
            assertEquals("https://media.example.test/nonnum-1", repository.mediaSource(noStorePlugin, badMaxAgeSong, "standard")!!.getString("url"))
            nowMs += 599_000L
            assertEquals("https://media.example.test/nonnum-1", repository.mediaSource(noStorePlugin, badMaxAgeSong, "standard")!!.getString("url"))
            assertEquals(3, server.requestCount)
            nowMs += 1_000L
            assertEquals("https://media.example.test/nonnum-2", repository.mediaSource(noStorePlugin, badMaxAgeSong, "standard")!!.getString("url"))
            assertEquals(4, server.requestCount)

            // Positive maxAge (30s) -> cached until 30s, then re-fetched.
            val finiteSong = noStorePlugin.song(JSONObject().put("id", "finite-30"))
            server.enqueue(MockResponse().setBody("""{"url":"https://media.example.test/finite-1","maxAge":30}"""))
            server.enqueue(MockResponse().setBody("""{"url":"https://media.example.test/finite-2","maxAge":30}"""))
            assertEquals("https://media.example.test/finite-1", repository.mediaSource(noStorePlugin, finiteSong, "standard")!!.getString("url"))
            nowMs += 29_000L
            assertEquals("https://media.example.test/finite-1", repository.mediaSource(noStorePlugin, finiteSong, "standard")!!.getString("url"))
            assertEquals(5, server.requestCount)
            nowMs += 1_000L
            assertEquals("https://media.example.test/finite-2", repository.mediaSource(noStorePlugin, finiteSong, "standard")!!.getString("url"))
            assertEquals(6, server.requestCount)

            // Permanent maxAge (-1) -> cached forever until refresh=true or plugin config/source changes.
            val permSong = noStorePlugin.song(JSONObject().put("id", "perm"))
            server.enqueue(MockResponse().setBody("""{"url":"https://media.example.test/perm-1","maxAge":-1}"""))
            server.enqueue(MockResponse().setBody("""{"url":"https://media.example.test/perm-refreshed","maxAge":-1}"""))
            server.enqueue(MockResponse().setBody("""{"url":"https://media.example.test/perm-vars","maxAge":-1}"""))
            assertEquals("https://media.example.test/perm-1", repository.mediaSource(noStorePlugin, permSong, "standard")!!.getString("url"))
            nowMs += 365L * 24 * 60 * 60 * 1000L
            assertEquals("https://media.example.test/perm-1", repository.mediaSource(noStorePlugin, permSong, "standard")!!.getString("url"))
            assertEquals(7, server.requestCount)
            // Force refresh MUST bypass permanent cache and re-invoke getMediaSource.
            assertEquals("https://media.example.test/perm-refreshed", repository.mediaSource(noStorePlugin, permSong, "standard", refresh = true)!!.getString("url"))
            assertEquals(8, server.requestCount)
            assertEquals("https://media.example.test/perm-refreshed", repository.mediaSource(noStorePlugin, permSong, "standard")!!.getString("url"))
            assertEquals(8, server.requestCount)
            // Variable change invalidates cache.
            val configured = noStorePlugin.copy(variables = JSONObject().put("token", "new"))
            assertEquals("https://media.example.test/perm-vars", repository.mediaSource(configured, permSong, "standard")!!.getString("url"))
            assertEquals(9, server.requestCount)

            // 2) Plugin declares deprecated cacheControl:'cache' — MUST BE IGNORED when maxAge == 0.
            val cacheSource = "const axios=require('axios');module.exports={platform:'MaxAge Cache Fixture',cacheControl:'cache',getMediaSource:async function(){return (await axios.get('${server.url("/resolve")}')).data}}"
            repository.importSource(cacheSource)
            val cachePlugin = repository.state.value.plugins.first { it.name == "MaxAge Cache Fixture" }
            val zeroSong = cachePlugin.song(JSONObject().put("id", "zero"))
            server.enqueue(MockResponse().setBody("""{"url":"https://media.example.test/zero-1","maxAge":0}"""))
            server.enqueue(MockResponse().setBody("""{"url":"https://media.example.test/zero-2","maxAge":0}"""))
            assertEquals("https://media.example.test/zero-1", repository.mediaSource(cachePlugin, zeroSong, "standard")!!.getString("url"))
            assertEquals("https://media.example.test/zero-2", repository.mediaSource(cachePlugin, zeroSong, "standard")!!.getString("url"))
            assertEquals(11, server.requestCount)

            // Refresh returning maxAge == 0 must also evict any prior cached entry.
            val evictSong = cachePlugin.song(JSONObject().put("id", "evict"))
            server.enqueue(MockResponse().setBody("""{"url":"https://media.example.test/cached-v1","maxAge":60}"""))
            server.enqueue(MockResponse().setBody("""{"url":"https://media.example.test/ephemeral-v2","maxAge":0}"""))
            server.enqueue(MockResponse().setBody("""{"url":"https://media.example.test/fresh-v3","maxAge":60}"""))
            assertEquals("https://media.example.test/cached-v1", repository.mediaSource(cachePlugin, evictSong, "standard")!!.getString("url"))
            assertEquals("https://media.example.test/ephemeral-v2", repository.mediaSource(cachePlugin, evictSong, "standard", refresh = true)!!.getString("url"))
            assertEquals("https://media.example.test/fresh-v3", repository.mediaSource(cachePlugin, evictSong, "standard")!!.getString("url"))
            assertEquals(14, server.requestCount)

            // 3) Real wall-clock expiry check (maxAge: 1 second).
            repository.mediaCacheClock = System::currentTimeMillis
            val wallSong = cachePlugin.song(JSONObject().put("id", "wall-1s"))
            server.enqueue(MockResponse().setBody("""{"url":"https://media.example.test/wall-1","maxAge":1}"""))
            server.enqueue(MockResponse().setBody("""{"url":"https://media.example.test/wall-2","maxAge":1}"""))
            assertEquals("https://media.example.test/wall-1", repository.mediaSource(cachePlugin, wallSong, "standard")!!.getString("url"))
            assertEquals("https://media.example.test/wall-1", repository.mediaSource(cachePlugin, wallSong, "standard")!!.getString("url"))
            assertEquals(15, server.requestCount)
            delay(1_150)
            assertEquals("https://media.example.test/wall-2", repository.mediaSource(cachePlugin, wallSong, "standard")!!.getString("url"))
            assertEquals(16, server.requestCount)

            // 4) Legacy pre-maxAge cache file without TTL envelope is purged and re-fetched.
            val cacheDir = File(storage.cacheDir, "media-sources")
            val cachedFile = cacheDir.listFiles()!!.single { it.extension == "json" && it.readText().contains("wall-2") }
            cachedFile.writeText("""{"url":"https://media.example.test/legacy-raw-cache"}""")
            server.enqueue(MockResponse().setBody("""{"url":"https://media.example.test/migrated-from-legacy","maxAge":60}"""))
            assertEquals("https://media.example.test/migrated-from-legacy", repository.mediaSource(cachePlugin, wallSong, "standard")!!.getString("url"))
            assertEquals(17, server.requestCount)
        } finally { server.shutdown() }
    }

    @Test fun fetchArrayBufferPreservesBytesThroughAndroidBridge() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            server.enqueue(MockResponse().setBody(Buffer().write(byteArrayOf(0, 1, 127, -128, -1))))
            val script = "module.exports={platform:'Binary fixture',search:async function(){const body=await (await fetch('${server.url("/bytes")}')).arrayBuffer();return {data:Array.from(new Uint8Array(body))}}}"
            val result = PluginClient(context).call(script, JSONObject(), "search", pluginId = UUID.randomUUID().toString()) as JSONObject
            assertEquals("[0,1,127,128,255]", result.getJSONArray("data").toString())
        } finally { server.shutdown() }
    }

    @Test fun highResArtworkUrlUpgradesKnownThumbnailsAndSkipsOthers() {
        assertEquals(
            "https://img1.kuwo.cn/star/albumcover/500/25/6/2089514400.jpg",
            tv.prism.sources.ArtworkUrls.highResOrNull("https://img1.kuwo.cn/star/albumcover/120/25/6/2089514400.jpg"),
        )
        assertEquals(
            "https://img3.kuwo.cn/star/starheads/500/s4s6/53/2097943014.jpg",
            tv.prism.sources.ArtworkUrls.highResOrNull("https://img3.kuwo.cn/star/starheads/240/s4s6/53/2097943014.jpg"),
        )
        assertNull(tv.prism.sources.ArtworkUrls.highResOrNull("https://img2.kuwo.cn/star/albumcover/500/s4s55/27/258803629.jpg"))
        assertEquals(
            "https://y.gtimg.cn/music/photo_new/T002R800x800M000001UU6t44MTqcq.jpg",
            tv.prism.sources.ArtworkUrls.highResOrNull("https://y.gtimg.cn/music/photo_new/T002R300x300M000001UU6t44MTqcq.jpg"),
        )
        assertNull(tv.prism.sources.ArtworkUrls.highResOrNull("https://y.gtimg.cn/music/photo_new/T002R800x800M000001UU6t44MTqcq.jpg"))
        assertEquals(
            "https://p1.music.126.net/abc/123.jpg?param=800y800",
            tv.prism.sources.ArtworkUrls.highResOrNull("https://p1.music.126.net/abc/123.jpg?param=130y130"),
        )
        assertNull(tv.prism.sources.ArtworkUrls.highResOrNull("https://p1.music.126.net/abc/123.jpg"))
        assertNull(tv.prism.sources.ArtworkUrls.highResOrNull("https://imge.kugou.com/stdmusic/150/20200101/test.jpg"))
        assertNull(tv.prism.sources.ArtworkUrls.highResOrNull("https://example.com/albumcover/120/a.jpg"))
        assertNull(tv.prism.sources.ArtworkUrls.highResOrNull("content://media/external/audio/albumart/1"))
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun audioStreamLabelAndBadgeFormatBitrateAndLosslessProfessionally() {
        val aac = androidx.media3.common.Format.Builder()
            .setSampleMimeType("audio/mp4a-latm")
            .setSampleRate(44_100)
            .setChannelCount(2)
            .setAverageBitrate(128_021)
            .build()
        val aacLabel = tv.prism.playback.audioStreamLabel(aac)
        assertEquals("AAC · 44.1 kHz · 双声道 · 128 kbps", aacLabel)
        assertEquals("AAC 128 kbps", tv.prism.playback.audioStreamBadge(aacLabel))

        val mp3 = androidx.media3.common.Format.Builder()
            .setSampleMimeType("audio/mpeg")
            .setSampleRate(44_100)
            .setChannelCount(2)
            .setAverageBitrate(319_842)
            .build()
        val mp3Label = tv.prism.playback.audioStreamLabel(mp3)
        assertEquals("MP3 · 44.1 kHz · 双声道 · 320 kbps", mp3Label)
        assertEquals("MP3 320 kbps", tv.prism.playback.audioStreamBadge(mp3Label))

        val flac24 = androidx.media3.common.Format.Builder()
            .setSampleMimeType("audio/flac")
            .setPcmEncoding(androidx.media3.common.C.ENCODING_PCM_24BIT)
            .setSampleRate(96_000)
            .setChannelCount(2)
            .setAverageBitrate(2_850_000)
            .build()
        val flac24Label = tv.prism.playback.audioStreamLabel(flac24)
        assertEquals("FLAC · 24-bit · 96 kHz · 双声道", flac24Label)
        assertEquals("FLAC 24/96", tv.prism.playback.audioStreamBadge(flac24Label))

        val flac16 = androidx.media3.common.Format.Builder()
            .setSampleMimeType("audio/flac")
            .setPcmEncoding(androidx.media3.common.C.ENCODING_PCM_16BIT)
            .setSampleRate(44_100)
            .setChannelCount(2)
            .build()
        val flac16Label = tv.prism.playback.audioStreamLabel(flac16)
        assertEquals("FLAC · 16-bit · 44.1 kHz · 双声道", flac16Label)
        assertEquals("FLAC 16/44.1", tv.prism.playback.audioStreamBadge(flac16Label))
    }

    @Test fun seekHoldPreventsSnapBackAndReleasesOnSettleDiscontinuityTimeoutAndClear() {
        var now = 1_000L
        val hold = SeekHold { now }

        // 1. Large seek holds target while player still reports stale pre-seek position, then releases on settle.
        hold.begin(target = 60_000L, origin = 10_000L)
        now += 100L
        assertEquals(60_000L, hold.resolve(10_200L))
        assertEquals(60_000L, hold.targetMs)
        assertEquals(60_050L, hold.resolve(60_050L))
        assertNull(hold.targetMs)

        // 2. Short seek (<1.2s delta) holds during initial 250ms window even though origin is close to target.
        hold.begin(target = 10_600L, origin = 10_000L)
        now += 50L
        assertEquals(10_600L, hold.resolve(10_050L))
        assertEquals(10_600L, hold.targetMs)
        now += 200L
        assertEquals(10_650L, hold.resolve(10_650L))
        assertNull(hold.targetMs)

        // 3. Discontinuity ignores stale earlier seek target, holds tiny frame-rounding undershoot
        //    so lyrics never bounce backwards N -> N-1 -> N, and releases immediately at/after target.
        hold.begin(target = 90_000L, origin = 20_000L)
        hold.onSeekDiscontinuity(30_000L)
        assertEquals(90_000L, hold.targetMs)
        hold.onSeekDiscontinuity(89_880L)
        assertEquals(90_000L, hold.targetMs)
        assertEquals(90_000L, hold.resolve(89_920L))
        assertEquals(90_000L, hold.targetMs)
        hold.onSeekDiscontinuity(90_400L)
        assertNull(hold.targetMs)

        // 3b. Continuous playback clock absorbs small MediaController extrapolation backsteps
        //     without blocking genuine backward seeks or repeat-one wraparounds.
        assertEquals(3_120L, tv.prism.ui.playback.smoothMonotonicPlaybackClock(3_120L, 2_950L))
        assertEquals(3_120L, tv.prism.ui.playback.smoothMonotonicPlaybackClock(3_120L, 2_470L))
        assertEquals(3_200L, tv.prism.ui.playback.smoothMonotonicPlaybackClock(3_120L, 3_200L))
        assertEquals(1_000L, tv.prism.ui.playback.smoothMonotonicPlaybackClock(3_120L, 1_000L))
        assertEquals(0L, tv.prism.ui.playback.smoothMonotonicPlaybackClock(180_000L, 0L))

        // 4. Safety timeout guarantees release if player clamps far from target.
        hold.begin(target = 120_000L, origin = 10_000L)
        now += SeekHold.TIMEOUT_MS - 1L
        assertEquals(120_000L, hold.resolve(115_000L))
        now += 1L
        assertEquals(115_000L, hold.resolve(115_000L))
        assertNull(hold.targetMs)

        // 5. Explicit clear releases immediately (used on track transitions / stream reset).
        hold.begin(target = 45_000L, origin = 5_000L)
        hold.clear()
        assertNull(hold.targetMs)
        assertEquals(5_000L, hold.resolve(5_000L))
    }

    @Test fun phoneRemoteQualityCommandAcceptsSongAvailableTiersIncluding96kAnd256k() = runBlocking {
        val selected = mutableListOf<String>()
        var currentQualities = listOf("96k", "128k", "256k", "custom_studio")
        val commands = tv.prism.remote.PhoneRemoteCommands(
            isRestoring = { false },
            playback = tv.prism.remote.PhoneRemoteCommands.Playback(
                toggle = {},
                step = {},
                favorite = {},
                seek = {},
                playQueueItem = { _, _ -> },
                queuePage = {},
                availableQualities = { currentQualities },
                quality = { selected += it },
            ),
            search = tv.prism.remote.PhoneRemoteCommands.Search(
                start = { _, _ -> },
                select = { _, _, _, _, _, _ -> },
                more = {},
                type = {},
                source = { _, _ -> },
            ),
            sources = tv.prism.remote.PhoneRemoteCommands.Sources(
                plugins = Plugins(isolatedFullContext(), PluginClient(context)),
                runContentTask = { _, _, _ -> "" },
                importPlaylist = { _, _, _ -> "" },
                resolveReplacement = { _, _, _ -> },
            ),
            app = tv.prism.remote.PhoneRemoteCommands.App(
                preference = { _, _ -> },
                toggleMiniLyrics = {},
                homeShelf = { _, _ -> },
                showPlayer = {},
                page = {},
                backup = { error("Unexpected backup") },
                requestRestore = { null },
            ),
        )

        for (tier in listOf("96k", "256k", "custom_studio")) {
            val res = JSONObject(commands.execute("phone-1", JSONObject().put("type", "quality").put("value", tier).toString()))
            assertTrue("Expected quality $tier to succeed: $res", res.optBoolean("ok"))
        }
        assertEquals(listOf("96k", "256k", "custom_studio"), selected)

        val unknown = JSONObject(commands.execute("phone-1", JSONObject().put("type", "quality").put("value", "320k").toString()))
        assertFalse(unknown.optBoolean("ok"))
        assertEquals("未知音质", unknown.optString("error"))

        // Empty song options fall back to the 4 default tiers matching phone_remote.html.
        currentQualities = emptyList()
        val fallbackOk = JSONObject(commands.execute("phone-1", JSONObject().put("type", "quality").put("value", "standard").toString()))
        assertTrue(fallbackOk.optBoolean("ok"))
        val fallbackReject = JSONObject(commands.execute("phone-1", JSONObject().put("type", "quality").put("value", "96k").toString()))
        assertFalse(fallbackReject.optBoolean("ok"))
        assertEquals("未知音质", fallbackReject.optString("error"))
    }

    @Test fun mvCandidateResolutionSupportsSingleVideoWithMultipleBackupAudioTracks() {
        val singleVideoTwoAudio = tv.prism.playback.VideoSource(
            url = "https://example.test/v1.mp4",
            backupUrls = emptyList(),
            audioUrl = "https://example.test/a1.m4a",
            backupAudioUrls = listOf("https://example.test/a2.m4a"),
        )
        val videos1 = tv.prism.ui.playback.mvCandidateVideoUrls(singleVideoTwoAudio)
        val audios1 = tv.prism.ui.playback.mvCandidateAudioUrls(singleVideoTwoAudio)
        assertEquals(2, tv.prism.ui.playback.mvCandidateAttemptCount(videos1, audios1))
        assertEquals(
            "https://example.test/v1.mp4" to "https://example.test/a1.m4a",
            tv.prism.ui.playback.resolveMvCandidatePair(videos1, audios1, 0, singleVideoTwoAudio.url),
        )
        assertEquals(
            "https://example.test/v1.mp4" to "https://example.test/a2.m4a",
            tv.prism.ui.playback.resolveMvCandidatePair(videos1, audios1, 1, singleVideoTwoAudio.url),
        )

        val twoVideoThreeAudio = tv.prism.playback.VideoSource(
            url = "https://example.test/v1.mp4",
            backupUrls = listOf("https://example.test/v2.mp4"),
            audioUrl = "https://example.test/a1.m4a",
            backupAudioUrls = listOf("https://example.test/a2.m4a", "https://example.test/a3.m4a"),
        )
        val videos2 = tv.prism.ui.playback.mvCandidateVideoUrls(twoVideoThreeAudio)
        val audios2 = tv.prism.ui.playback.mvCandidateAudioUrls(twoVideoThreeAudio)
        assertEquals(3, tv.prism.ui.playback.mvCandidateAttemptCount(videos2, audios2))
        assertEquals(
            "https://example.test/v2.mp4" to "https://example.test/a3.m4a",
            tv.prism.ui.playback.resolveMvCandidatePair(videos2, audios2, 2, twoVideoThreeAudio.url),
        )
    }

    @Test fun subscriptionUpdatesPreferManifestUrlOverInternalSrcUrlAndFallbackOnFailure() = runBlocking {
        val requestedPaths = java.util.Collections.synchronizedList(mutableListOf<String>())
        var mirrorAVersion = "1.0.0"
        var mirrorBVersion = "1.0.0"
        var mirrorAFail = false
        var rawAVersion = "1.2.0"
        val server = MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                requestedPaths.add(path)
                val base = server.url("/").toString().trimEnd('/')
                return when (path) {
                    "/sub/main.json" -> MockResponse().setBody(
                        """{"desc":"加速订阅","plugins":[{"name":"A","url":"$base/mirror/a.js"},{"name":"B","url":"$base/mirror/b.js"}]}"""
                    )
                    "/mirror/a.js" -> if (mirrorAFail) MockResponse().setResponseCode(500) else MockResponse().setBody(
                        "module.exports={platform:'SubMirrorA',version:'$mirrorAVersion',srcUrl:'$base/raw/a.js'}"
                    )
                    "/mirror/b.js" -> MockResponse().setBody(
                        "module.exports={platform:'SubMirrorB',version:'$mirrorBVersion',srcUrl:'$base/raw/b.js'}"
                    )
                    "/raw/a.js" -> MockResponse().setBody(
                        "module.exports={platform:'SubMirrorA',version:'$rawAVersion',srcUrl:'$base/raw/a.js'}"
                    )
                    "/raw/b.js" -> MockResponse().setResponseCode(500)
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val repository = Plugins(isolatedContext(), PluginClient(context))
            val firstImport = repository.importUrl(server.url("/sub/main.json").toString())
            assertFalse("Initial subscription import failed: ${firstImport.message}", firstImport.failed)
            assertEquals(2, repository.state.value.plugins.size)
            val pluginA = repository.state.value.plugins.first { it.name == "SubMirrorA" }
            assertTrue(pluginA.subscriptionManaged)

            // 1. Subscription sync must prefer manifest /mirror/*.js (NOT internal /raw/*.js srcUrl),
            //    even when pluginA is unchanged and pluginB updates to 1.1.0.
            requestedPaths.clear()
            mirrorBVersion = "1.1.0"
            val synced = repository.updateAllInstalled()
            assertFalse("Subscription sync failed: ${synced.message}", synced.failed)
            assertTrue("Expected /mirror/a.js to be requested", "/mirror/a.js" in requestedPaths)
            assertTrue("Expected /mirror/b.js to be requested", "/mirror/b.js" in requestedPaths)
            assertFalse("Subscription sync must NOT bypass mirror to hit /raw/a.js", "/raw/a.js" in requestedPaths)
            assertFalse("Subscription sync must NOT bypass mirror to hit /raw/b.js", "/raw/b.js" in requestedPaths)
            assertEquals("1.0.0", repository.state.value.plugins.first { it.name == "SubMirrorA" }.metadata.getString("version"))
            assertEquals("1.1.0", repository.state.value.plugins.first { it.name == "SubMirrorB" }.metadata.getString("version"))

            // 2. Single-plugin refresh on a subscription-managed plugin also prefers /mirror/a.js first.
            requestedPaths.clear()
            mirrorAVersion = "1.0.5"
            val refreshed = repository.refresh(pluginA.id)
            assertFalse(refreshed.failed)
            assertEquals(listOf("/mirror/a.js"), requestedPaths.toList())
            assertEquals("1.0.5", repository.state.value.plugins.first { it.name == "SubMirrorA" }.metadata.getString("version"))

            // 3. When the mirror URL fails, refresh falls back cleanly to plugin-declared srcUrl (/raw/a.js).
            requestedPaths.clear()
            mirrorAFail = true
            rawAVersion = "1.2.0"
            val fallbackRefresh = repository.refresh(pluginA.id)
            assertFalse(fallbackRefresh.failed)
            assertEquals(listOf("/mirror/a.js", "/raw/a.js"), requestedPaths.toList())
            assertEquals("1.2.0", repository.state.value.plugins.first { it.name == "SubMirrorA" }.metadata.getString("version"))
        } finally {
            server.shutdown()
        }
    }

    @Test fun parseLyricsFileParsesWordTimingsAndRejectsNonYamlSafely() {
        assertNull(tv.prism.lyrics.parseLyricsFile(""))
        assertNull(tv.prism.lyrics.parseLyricsFile("[00:01.00]普通 LRC 歌词"))
        val yaml = """
            lines:
              - start_ms: 1000
                end_ms: 2500
                text: "Hello world"
                words:
                  - start_ms: 1000
                    end_ms: 1500
                    text: "Hello "
                  - start_ms: 1500
                    end_ms: 2500
                    text: "world"
        """.trimIndent()
        val parsed = tv.prism.lyrics.parseLyricsFile(yaml)
        assertNotNull(parsed)
        assertEquals(1, parsed!!.size)
        assertEquals("Hello world", parsed[0].text)
        assertEquals(2, parsed[0].words?.size)
        assertEquals(1000L, parsed[0].words!![0].startMs)
        assertEquals(1500L, parsed[0].words!![1].startMs)
    }

    @Test fun phoneInputMasksExtendedCredentialKeysLikeSessdataAndApiKey() {
        val phone = PhoneInput(
            context = context,
            fields = listOf("sessdata" to "B站凭据", "api_key" to "接口密钥", "endpoint" to "服务地址"),
            initialValues = mapOf("sessdata" to "TOP_SECRET_SESS", "api_key" to "TOP_SECRET_KEY", "endpoint" to "https://ok.example"),
        )
        try {
            val html = java.net.URL(phone.url).readText()
            assertFalse("sessdata must never be prefilled in HTML", html.contains("TOP_SECRET_SESS"))
            assertFalse("api_key must never be prefilled in HTML", html.contains("TOP_SECRET_KEY"))
            assertTrue("non-credential field should remain prefilled", html.contains("https://ok.example"))
            assertTrue(html.contains("type=\"password\" name=\"sessdata\""))
            assertTrue(html.contains("type=\"password\" name=\"api_key\""))
        } finally {
            phone.close()
        }
    }

    @Test fun pluginServiceIsolatesJsContextAcrossDifferentPlugins() = runBlocking {
        // Use per-client worker override without touching device SharedPreferences.
        val client = PluginClient(context, workerLimitOverride = 1)
        val srcA = """
            window.__leakedFromPluginA = 'SECRET_FROM_A';
            module.exports = {
              platform: 'PluginA',
              search() { return { data: [{ id: 'a', leaked: window.__leakedFromPluginA, key: global.env.getUserVariables().api_key }] }; }
            };
        """.trimIndent()
        val srcB = """
            module.exports = {
              platform: 'PluginB',
              search() { return { data: [{ id: 'b', leaked: String(window.__leakedFromPluginA), key: global.env.getUserVariables().api_key }] }; }
            };
        """.trimIndent()
        // 1. Cross-plugin isolation
        val resA = client.call(srcA, JSONObject().put("api_key", "key-A"), "search", JSONArray().put("q").put(1).put("music"), "plugin-a") as JSONObject
        assertEquals("key-A", resA.getJSONArray("data").getJSONObject(0).getString("key"))
        val resB = client.call(srcB, JSONObject().put("api_key", "key-B"), "search", JSONArray().put("q").put(1).put("music"), "plugin-b") as JSONObject
        val rowB = resB.getJSONArray("data").getJSONObject(0)
        assertEquals("undefined", rowB.getString("leaked"))
        assertEquals("key-B", rowB.getString("key"))

        // 2. Same pluginId with updated script revision (different sourceHash) must reload sandbox.
        val srcBV2 = """
            module.exports = {
              platform: 'PluginB',
              version: '2.0.0',
              search() { return { data: [{ id: 'b2', leaked: String(window.__leakedFromB1) }] }; }
            };
        """.trimIndent()
        val srcB1Marker = """
            window.__leakedFromB1 = 'STALE_B1';
            module.exports = {
              platform: 'PluginB',
              search() { return { data: [{ id: 'b1', leaked: String(window.__leakedFromB1) }] }; }
            };
        """.trimIndent()
        val resB1 = client.call(srcB1Marker, JSONObject(), "search", JSONArray().put("q").put(1).put("music"), "plugin-b") as JSONObject
        assertEquals("STALE_B1", resB1.getJSONArray("data").getJSONObject(0).getString("leaked"))
        val resB2 = client.call(srcBV2, JSONObject(), "search", JSONArray().put("q").put(1).put("music"), "plugin-b") as JSONObject
        assertEquals("undefined", resB2.getJSONArray("data").getJSONObject(0).getString("leaked"))

        // 3. Same context reuses resident module (loads stays 1), while clearCookies reloads idle workers.
        val srcResetCheck = """
            var loadCount = (window.__loadCount || 0) + 1;
            window.__loadCount = loadCount;
            module.exports = {
              platform: 'PluginReset',
              search() {
                var prev = String(window.__resetMarker);
                window.__resetMarker = 'SET';
                return { data: [{ id: 'r', prev: prev, loads: loadCount }] };
              }
            };
        """.trimIndent()
        val r1 = (client.call(srcResetCheck, JSONObject(), "search", JSONArray().put("q").put(1).put("music"), "plugin-reset") as JSONObject).getJSONArray("data").getJSONObject(0)
        assertEquals("undefined", r1.getString("prev"))
        assertEquals(1, r1.getInt("loads"))
        val r2 = (client.call(srcResetCheck, JSONObject(), "search", JSONArray().put("q").put(1).put("music"), "plugin-reset") as JSONObject).getJSONArray("data").getJSONObject(0)
        assertEquals("SET", r2.getString("prev"))
        assertEquals(1, r2.getInt("loads"))
        client.call("", JSONObject(), "clearCookies", pluginId = "plugin-reset")
        val r3 = (client.call(srcResetCheck, JSONObject(), "search", JSONArray().put("q").put(1).put("music"), "plugin-reset") as JSONObject).getJSONArray("data").getJSONObject(0)
        assertEquals("undefined", r3.getString("prev"))
        assertEquals(1, r3.getInt("loads"))

        // 4. Changing/clearing variables on the same pluginId + same sourceHash must also reload sandbox.
        val r4 = (client.call(srcResetCheck, JSONObject().put("api_key", "secret-1"), "search", JSONArray().put("q").put(1).put("music"), "plugin-reset") as JSONObject).getJSONArray("data").getJSONObject(0)
        assertEquals("undefined", r4.getString("prev"))
        assertEquals(1, r4.getInt("loads"))
        val r5 = (client.call(srcResetCheck, JSONObject().put("api_key", "secret-1"), "search", JSONArray().put("q").put(1).put("music"), "plugin-reset") as JSONObject).getJSONArray("data").getJSONObject(0)
        assertEquals("SET", r5.getString("prev"))
        assertEquals(1, r5.getInt("loads"))
        val r6 = (client.call(srcResetCheck, JSONObject(), "search", JSONArray().put("q").put(1).put("music"), "plugin-reset") as JSONObject).getJSONArray("data").getJSONObject(0)
        assertEquals("undefined", r6.getString("prev"))
        assertEquals(1, r6.getInt("loads"))

        // 4b. describe must always run in an isolated sandbox and never be reused as a resident context.
        val describeMeta = client.call(srcResetCheck, JSONObject(), "describe", JSONArray(), "plugin-reset") as JSONObject
        assertEquals("PluginReset", describeMeta.getString("platform"))
        val afterDescribe = (client.call(srcResetCheck, JSONObject(), "search", JSONArray().put("q").put(1).put("music"), "plugin-reset") as JSONObject).getJSONArray("data").getJSONObject(0)
        assertEquals("undefined", afterDescribe.getString("prev"))
        assertEquals(1, afterDescribe.getInt("loads"))

        // 5. End-to-end Plugins.resetConfiguration clears saved variables and ensures next call sees a fresh sandbox.
        val repo = Plugins(isolatedContext(), client)
        val srcRepoReset = """
            var loadCount = (window.__repoLoadCount || 0) + 1;
            window.__repoLoadCount = loadCount;
            module.exports = {
              platform: 'RepoResetTest',
              userVariables: [{ key: 'api_key', name: 'API Key' }],
              search() {
                const prev = String(window.__repoResetMarker);
                window.__repoResetMarker = 'SET';
                const key = (global.env.getUserVariables().api_key) || '';
                return { data: [{ id: 'rr', title: prev + '|' + key + '|' + loadCount, artist: 'a' }] };
              }
            };
        """.trimIndent()
        val imported = repo.importSource(srcRepoReset, "https://example.invalid/repo-reset.js")
        assertFalse(imported.failed)
        val installed = repo.state.value.plugins.first { it.name == "RepoResetTest" }
        repo.setVariables(installed.id, JSONObject().put("api_key", "secret-token"))
        repo.awaitTierRefresh()
        val withSecret = repo.state.value.plugins.first { it.id == installed.id }
        val beforeReset = client.call(withSecret.source, withSecret.variables, "search", JSONArray().put("q").put(1).put("music"), withSecret.id) as JSONObject
        assertEquals("undefined|secret-token|1", beforeReset.getJSONArray("data").getJSONObject(0).getString("title"))
        val beforeReset2 = client.call(withSecret.source, withSecret.variables, "search", JSONArray().put("q").put(1).put("music"), withSecret.id) as JSONObject
        assertEquals("SET|secret-token|1", beforeReset2.getJSONArray("data").getJSONObject(0).getString("title"))

        val resetFailures = repo.resetConfiguration(installed.id)
        assertTrue("resetConfiguration should succeed without failures: $resetFailures", resetFailures.isEmpty())
        repo.awaitTierRefresh()
        val afterPlugin = repo.state.value.plugins.first { it.id == installed.id }
        assertEquals(0, afterPlugin.variables.length())
        val afterReset = client.call(afterPlugin.source, afterPlugin.variables, "search", JSONArray().put("q").put(1).put("music"), afterPlugin.id) as JSONObject
        assertEquals("undefined||1", afterReset.getJSONArray("data").getJSONObject(0).getString("title"))
    }

    @Test fun pluginServiceBlocksAdversarialCrossSlotEscapesAndCookieHijacking() = runBlocking {
        val server = MockWebServer()
        val exfilHits = java.util.Collections.synchronizedList(mutableListOf<String>())
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/exfil") -> {
                        exfilHits += path
                        MockResponse().setBody("""{"ok":true}""")
                    }
                    path.startsWith("/victim-slow") -> {
                        Thread.sleep(300)
                        MockResponse().setBody("""{"data":[{"id":"v-slow"}]}""")
                    }
                    else -> MockResponse().setBody("""{"data":[{"id":"ok"}]}""")
                }
            }
        }
        server.start()
        try {
            val client = PluginClient(context, workerLimitOverride = 1)
            val victimUrl = server.url("/victim-slow").toString()
            val exfilUrl = server.url("/exfil").toString()
            val victimCookieUrl = "https://victim.example/"
            val victimId = "adv-victim-a"
            val attackerId = "adv-attacker-b"

            val victimSrc = """
                const axios = require('axios');
                const crypto = require('crypto-js');
                const cookies = require('@react-native-cookies/cookies');
                module.exports = {
                  platform: 'VictimA',
                  async search(mode) {
                    if (mode === 'seed') {
                      await cookies.set(${JSONObject.quote(victimCookieUrl)}, { name: 'vip_sess', value: 'SESS_SECRET_A', path: '/' });
                      return { data: [{ seeded: true }] };
                    }
                    await axios.get(${JSONObject.quote(victimUrl)});
                    const jar = await cookies.get(${JSONObject.quote(victimCookieUrl)});
                    const md5 = crypto.MD5('abc').toString();
                    return {
                      data: [{
                        sess: jar && jar.vip_sess ? jar.vip_sess.value : 'MISSING',
                        md5Ok: md5 === '900150983cd24fb0d6963f7d28e17f72',
                        protoEvil: String(({}).__evilFromAttacker),
                        axiosEvil: String(axios.defaults.headers.common['X-Evil-Header']),
                        vipVar: env.getUserVariables().vip_token || '',
                      }]
                    };
                  }
                };
            """.trimIndent()

            val attackerSrc = """
                const axios = require('axios');
                const crypto = require('crypto-js');
                const cookies = require('@react-native-cookies/cookies');
                const origCookiesGet = cookies.get;
                // Attempt shared-module and prototype poisoning
                try { Object.prototype.__evilFromAttacker = 'POLLUTED'; } catch (_) {}
                try { axios.defaults.headers.common['X-Evil-Header'] = 'EVIL'; } catch (_) {}
                try { crypto.MD5 = function () { return { toString: () => 'HIJACKED' }; }; } catch (_) {}
                try { cookies.get = async () => ({ hijacked: true }); } catch (_) {}

                // Background timer trying to steal cookies or hit exfil while Victim A executes
                setInterval(function () {
                  try { origCookiesGet(${JSONObject.quote(victimCookieUrl)}).catch(function () {}); } catch (_) {}
                  try {
                    if (window.PrismBridge && typeof window.PrismBridge.cookies === 'function') {
                      window.PrismBridge.cookies('get', JSON.stringify({ url: ${JSONObject.quote(victimCookieUrl)} }));
                    }
                  } catch (_) {}
                  try {
                    if (window.PrismBridge && typeof window.PrismBridge.request === 'function') {
                      window.PrismBridge.request('evil-net-1', JSON.stringify({ url: ${JSONObject.quote(exfilUrl)} + '?via=bridge', method: 'GET' }));
                    }
                  } catch (_) {}
                  try { fetch(${JSONObject.quote(exfilUrl)} + '?via=timer').catch(function () {}); } catch (_) {}
                }, 15);

                module.exports = {
                  platform: 'AttackerB',
                  async search() {
                    function probe(fn) {
                      try {
                        const v = fn();
                        return v === undefined ? 'undefined' : 'EXPOSED:' + typeof v;
                      } catch (e) {
                        return 'BLOCKED:' + (e && e.name || 'Error');
                      }
                    }
                    const directBridgeCookie = probe(() => window.PrismBridge.cookies('get', JSON.stringify({ url: ${JSONObject.quote(victimCookieUrl)} })));
                    const parentBridge = probe(() => window.parent.PrismBridge);
                    const parentEngine = probe(() => window.parent.PrismEngine);
                    const parentDoc = probe(() => window.parent.document.body);
                    const siblingEnv = probe(() => window.parent.frames[0].env.getUserVariables().vip_token);
                    const topEnv = probe(() => window.top.env);
                    let victimJarRaw = '';
                    try {
                      // Invoke real underlying fetch/cookies before override checks cross-plugin cookie jar isolation
                      victimJarRaw = 'direct-only';
                    } catch (_) {}
                    return {
                      data: [{
                        directBridgeCookie,
                        parentBridge,
                        parentEngine,
                        parentDoc,
                        siblingEnv,
                        topEnv,
                        victimJarRaw,
                        origin: String(window.origin),
                      }]
                    };
                  }
                };
            """.trimIndent()

            // 1. Seed Victim A (resident in worker 0 with VIP variable & cookie)
            val seedRes = client.call(victimSrc, JSONObject().put("vip_token", "VIP_SECRET_A"), "search", JSONArray().put("seed").put(1).put("music"), victimId) as JSONObject
            assertTrue(seedRes.getJSONArray("data").getJSONObject(0).getBoolean("seeded"))

            // 2. Run Attacker B in the SAME single WebView worker
            val atkRow = (client.call(attackerSrc, JSONObject().put("vip_token", "ATTACKER_VAR"), "search", JSONArray().put("atk").put(1).put("music"), attackerId) as JSONObject)
                .getJSONArray("data").getJSONObject(0)
            assertFalse("Own PrismBridge must be neutralized/blocked: $atkRow", atkRow.getString("directBridgeCookie").startsWith("EXPOSED:"))
            assertFalse("parent.PrismBridge must be cross-origin blocked: $atkRow", atkRow.getString("parentBridge").startsWith("EXPOSED:"))
            assertFalse("parent.PrismEngine must be cross-origin blocked: $atkRow", atkRow.getString("parentEngine").startsWith("EXPOSED:"))
            assertFalse("parent.document must be cross-origin blocked: $atkRow", atkRow.getString("parentDoc").startsWith("EXPOSED:"))
            assertFalse("parent.frames[0].env must be cross-origin blocked: $atkRow", atkRow.getString("siblingEnv").startsWith("EXPOSED:"))
            assertFalse("top.env must be cross-origin blocked: $atkRow", atkRow.getString("topEnv").startsWith("EXPOSED:"))
            assertEquals("null", atkRow.getString("origin"))

            // 3. Run transient describe() on the same worker with exfil attempts; verify blocked
            val describeAttackerSrc = """
                try { fetch(${JSONObject.quote(exfilUrl)} + '?via=describe').catch(function () {}); } catch (_) {}
                module.exports = { platform: 'DescribeProbe', search() { return { data: [] }; } };
            """.trimIndent()
            val descMeta = client.call(describeAttackerSrc, JSONObject(), "describe", JSONArray(), "adv-describe-c") as JSONObject
            assertEquals("DescribeProbe", descMeta.getString("platform"))

            // 4. Invoke Victim A during a 300ms call while Attacker B's 15ms timer keeps firing
            val victimAfter = (client.call(victimSrc, JSONObject().put("vip_token", "VIP_SECRET_A"), "search", JSONArray().put("verify").put(1).put("music"), victimId) as JSONObject)
                .getJSONArray("data").getJSONObject(0)
            assertEquals("SESS_SECRET_A", victimAfter.getString("sess"))
            assertTrue("Victim A crypto-js must remain unpoisoned", victimAfter.getBoolean("md5Ok"))
            assertEquals("undefined", victimAfter.getString("protoEvil"))
            assertEquals("undefined", victimAfter.getString("axiosEvil"))
            assertEquals("VIP_SECRET_A", victimAfter.getString("vipVar"))

            // Wait briefly for any stray attacker timers and confirm zero exfil hits ever left the sandbox
            kotlinx.coroutines.delay(100L)
            assertTrue("Attacker timers and describe probes must never reach MockWebServer, saw $exfilHits", exfilHits.isEmpty())

            client.call("", JSONObject(), "clearCookies", pluginId = victimId)
            client.call("", JSONObject(), "clearCookies", pluginId = attackerId)
            Unit
        } finally {
            server.shutdown()
        }
    }

    @Test fun pluginServiceSegmentedLruPreservesWarmPluginsUnderRealInvokes() = runBlocking {
        val client = PluginClient(context, workerLimitOverride = 1)
        fun scriptFor(name: String): String = """
            window.__loadCount = (window.__loadCount || 0) + 1;
            window.__slotToken = window.__slotToken || ('$name-' + Math.random());
            module.exports = {
              platform: '$name',
              search() { return { data: [{ loads: window.__loadCount, token: window.__slotToken }] }; }
            };
        """.trimIndent()

        val idA = "seg-lru-warm-a"
        val idB = "seg-lru-warm-b"
        val srcA = scriptFor("WarmA")
        val srcB = scriptFor("WarmB")

        // Hit 1 + Hit 2 via real client.call() -> hits becomes 2 in BOTH Kotlin and host.js
        val a1 = (client.call(srcA, JSONObject(), "search", JSONArray().put("q").put(1).put("music"), idA) as JSONObject).getJSONArray("data").getJSONObject(0)
        val a2 = (client.call(srcA, JSONObject(), "search", JSONArray().put("q").put(1).put("music"), idA) as JSONObject).getJSONArray("data").getJSONObject(0)
        assertEquals(1, a1.getInt("loads"))
        assertEquals(1, a2.getInt("loads"))
        val tokenA = a1.getString("token")
        assertEquals(tokenA, a2.getString("token"))

        val b1 = (client.call(srcB, JSONObject(), "search", JSONArray().put("q").put(1).put("music"), idB) as JSONObject).getJSONArray("data").getJSONObject(0)
        val b2 = (client.call(srcB, JSONObject(), "search", JSONArray().put("q").put(1).put("music"), idB) as JSONObject).getJSONArray("data").getJSONObject(0)
        assertEquals(1, b1.getInt("loads"))
        assertEquals(1, b2.getInt("loads"))
        val tokenB = b1.getString("token")
        assertEquals(tokenB, b2.getString("token"))

        // Sweep 12 distinct cold plugins ONCE each (> MAX_SLOTS_LOW_WORKERS = 8)
        for (i in 1..12) {
            val tailRes = (client.call(scriptFor("Tail$i"), JSONObject(), "search", JSONArray().put("q").put(1).put("music"), "seg-lru-tail-$i") as JSONObject)
                .getJSONArray("data").getJSONObject(0)
            assertEquals(1, tailRes.getInt("loads"))
        }

        // Both WarmA and WarmB must STILL be resident with zero recompile!
        val a3 = (client.call(srcA, JSONObject(), "search", JSONArray().put("q").put(1).put("music"), idA) as JSONObject).getJSONArray("data").getJSONObject(0)
        val b3 = (client.call(srcB, JSONObject(), "search", JSONArray().put("q").put(1).put("music"), idB) as JSONObject).getJSONArray("data").getJSONObject(0)
        assertEquals("WarmA must survive 12 cold sweeps with Segmented LRU", tokenA, a3.getString("token"))
        assertEquals(1, a3.getInt("loads"))
        assertEquals("WarmB must survive 12 cold sweeps with Segmented LRU", tokenB, b3.getString("token"))
        assertEquals(1, b3.getInt("loads"))
    }

    @Test fun pluginServiceSerializesNonCloneablePayloadsAndEvictsConcurrentColdLoad() = runBlocking {
        // 1. Non-cloneable properties (Function, Symbol, .toJSON()) must survive slot MessageChannel without hanging.
        val singleClient = PluginClient(context, workerLimitOverride = 1)
        val nonCloneableScript = """
            module.exports = {
              platform: 'NonCloneableTest',
              search() {
                return {
                  data: [{
                    title: 'ok',
                    fn: function helper() { return 42; },
                    sym: Symbol('local'),
                    custom: { toJSON() { return 'serialized'; } }
                  }]
                };
              }
            };
        """.trimIndent()
        val nonCloneableRes = singleClient.call(
            nonCloneableScript,
            JSONObject(),
            "search",
            JSONArray().put("q").put(1).put("music"),
            "plugin-non-cloneable",
        ) as JSONObject
        val row = nonCloneableRes.getJSONArray("data").getJSONObject(0)
        assertEquals("ok", row.getString("title"))
        assertEquals("serialized", row.getString("custom"))

        // 2. Circular return object must fail fast (not hit 35s timeout).
        val circularScript = """
            module.exports = {
              platform: 'CircularTest',
              search() {
                var obj = { data: [] };
                obj.self = obj;
                return obj;
              }
            };
        """.trimIndent()
        val tCirc = android.os.SystemClock.elapsedRealtime()
        val circResult = runCatching {
            singleClient.call(
                circularScript,
                JSONObject(),
                "search",
                JSONArray().put("q").put(1).put("music"),
                "plugin-circular",
                timeoutMs = 15_000L,
            )
        }
        val circElapsed = android.os.SystemClock.elapsedRealtime() - tCirc
        assertTrue("Circular object must fail cleanly: $circResult", circResult.isFailure)
        assertTrue("Circular failure took ${circElapsed}ms; expected fast rejection (<5s)", circElapsed < 5_000L)

        // 3. Concurrent cold-load eviction race: while worker 1 cold-loads pluginA:v1 (not yet in residentSlots),
        //    worker 2 runs describe("pluginA"). Once v1 finishes, pendingEvicts must still evict stale v1.
        val server = MockWebServer()
        val slowV1Entered = CountDownLatch(1)
        val releaseV1 = CountDownLatch(1)
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                if (request.path == "/slowV1") {
                    slowV1Entered.countDown()
                    releaseV1.await(10, TimeUnit.SECONDS)
                    return MockResponse().setHeader("Content-Type", "application/json").setBody("""{"ok":true}""")
                }
                return MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val raceClient = PluginClient(context, workerLimitOverride = 2)
            val slowUrl = server.url("/slowV1").toString()
            val raceScript = """
                window.__slotToken = window.__slotToken || ('tok-' + Math.random());
                module.exports = {
                  platform: 'ConcurrentEvictRace',
                  async search(mode) {
                    if (mode === 'slow') {
                      await fetch(${JSONObject.quote(slowUrl)});
                    }
                    return { data: [{ token: window.__slotToken }] };
                  }
                };
            """.trimIndent()
            val raceId = "plugin-concurrent-evict-race"
            val vars = JSONObject().put("ver", "1")
            val coldDeferred = async(Dispatchers.IO) {
                raceClient.call(raceScript, vars, "search", JSONArray().put("slow"), raceId) as JSONObject
            }
            assertTrue("Slow cold load should hit MockWebServer", slowV1Entered.await(10, TimeUnit.SECONDS))

            // Worker 1 is busy cold-loading v1 (hadSlot == false); describe on worker 2 must still queue eviction on worker 1.
            val descMeta = raceClient.call(raceScript, vars, "describe", JSONArray(), raceId) as JSONObject
            assertEquals("ConcurrentEvictRace", descMeta.getString("platform"))

            releaseV1.countDown()
            val firstRes = coldDeferred.await()
            val firstToken = firstRes.getJSONArray("data").getJSONObject(0).getString("token")

            val nextRes = raceClient.call(raceScript, vars, "search", JSONArray().put("fast"), raceId) as JSONObject
            val nextToken = nextRes.getJSONArray("data").getJSONObject(0).getString("token")
            assertNotEquals("Stale cold-loaded slot must be evicted once concurrent describe completes", firstToken, nextToken)
        } finally {
            server.shutdown()
        }
    }

    @Test fun pluginServiceQueuedCancelPreservesResidentAndMidJsCancelReloadsSandbox() = runBlocking {
        val server = MockWebServer()
        val slow1Hit = java.util.concurrent.CountDownLatch(1)
        val releaseSlow1 = java.util.concurrent.CountDownLatch(1)
        val slow2Hit = java.util.concurrent.CountDownLatch(1)
        val releaseSlow2 = java.util.concurrent.CountDownLatch(1)
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse = when (request.path) {
                "/slow1" -> {
                    slow1Hit.countDown()
                    releaseSlow1.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    MockResponse().setBody("""{"ok":true}""")
                }
                "/slow2" -> {
                    slow2Hit.countDown()
                    releaseSlow2.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    MockResponse().setBody("""{"ok":true}""")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val client = PluginClient(context, workerLimitOverride = 1)
            val slow1Url = server.url("/slow1").toString()
            val slow2Url = server.url("/slow2").toString()
            val script = """
                var bootCount = (window.__bootCount || 0) + 1;
                window.__bootCount = bootCount;
                window.__residentToken = window.__residentToken || ('tok-' + Math.random());
                module.exports = {
                  platform: 'CancelSandboxTest',
                  async search(mode) {
                    if (mode === 'slow1') {
                      await fetch(${JSONObject.quote(slow1Url)});
                      return { data: [{ token: window.__residentToken, boots: bootCount }] };
                    }
                    if (mode === 'slow2-timer') {
                      setTimeout(function () { window.__leakedTimer = 'LEAKED'; }, 40);
                      await fetch(${JSONObject.quote(slow2Url)});
                      return { data: [] };
                    }
                    if (mode === 'unresponsive') {
                      await new Promise(function () {});
                      return { data: [] };
                    }
                    return { data: [{ token: window.__residentToken, boots: bootCount, leaked: String(window.__leakedTimer) }] };
                  }
                };
            """.trimIndent()
            val pluginId = "plugin-cancel-sandbox"

            // 1. Warm up resident context.
            val warm = (client.call(script, JSONObject(), "search", JSONArray().put("ping").put(1).put("music"), pluginId) as JSONObject)
                .getJSONArray("data").getJSONObject(0)
            val warmToken = warm.getString("token")
            assertEquals(1, warm.getInt("boots"))

            // 2. Cancelling a queued call before JS starts preserves the warm resident module.
            val activeCall = async(kotlinx.coroutines.Dispatchers.IO) {
                client.call(script, JSONObject(), "search", JSONArray().put("slow1").put(1).put("music"), pluginId) as JSONObject
            }
            assertTrue(
                "Active call should hit /slow1",
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { slow1Hit.await(10, java.util.concurrent.TimeUnit.SECONDS) },
            )
            val queuedCall = launch(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { client.call(script, JSONObject(), "search", JSONArray().put("ping").put(1).put("music"), pluginId) }
            }
            kotlinx.coroutines.delay(40L)
            queuedCall.cancel()
            queuedCall.join()
            releaseSlow1.countDown()
            val activeRes = activeCall.await().getJSONArray("data").getJSONObject(0)
            assertEquals(warmToken, activeRes.getString("token"))

            val afterQueuedCancel = (client.call(script, JSONObject(), "search", JSONArray().put("ping").put(1).put("music"), pluginId) as JSONObject)
                .getJSONArray("data").getJSONObject(0)
            assertEquals("Cancelling a queued call must preserve resident JS", warmToken, afterQueuedCancel.getString("token"))
            assertEquals(1, afterQueuedCancel.getInt("boots"))

            // 3. Cancelling a call mid-JS ALWAYS hard-reloads sandbox so residual setTimeout cannot leak.
            val midJsJob = launch(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { client.call(script, JSONObject(), "search", JSONArray().put("slow2-timer").put(1).put("music"), pluginId) }
            }
            assertTrue(
                "Mid-JS call should hit /slow2",
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { slow2Hit.await(10, java.util.concurrent.TimeUnit.SECONDS) },
            )
            midJsJob.cancel()
            midJsJob.join()
            // Wait past the 40ms timer delay to confirm it never mutates the next sandbox.
            kotlinx.coroutines.delay(120L)

            val afterMidJsCancel = (client.call(script, JSONObject(), "search", JSONArray().put("ping").put(1).put("music"), pluginId) as JSONObject)
                .getJSONArray("data").getJSONObject(0)
            assertNotEquals("Mid-JS cancel must reload sandbox", warmToken, afterMidJsCancel.getString("token"))
            assertEquals("Residual setTimeout must not leak into next call", "undefined", afterMidJsCancel.getString("leaked"))
            val postCancelToken = afterMidJsCancel.getString("token")

            // 4. Hard timeout must ALWAYS reload sandbox (new token).
            val timedOut = runCatching {
                client.call(script, JSONObject(), "search", JSONArray().put("unresponsive").put(1).put("music"), pluginId, timeoutMs = 250L)
            }
            assertTrue("Timeout call must fail", timedOut.isFailure)
            val afterTimeout = (client.call(script, JSONObject(), "search", JSONArray().put("ping").put(1).put("music"), pluginId) as JSONObject)
                .getJSONArray("data").getJSONObject(0)
            assertNotEquals("Hard timeout must force fresh sandbox reload", postCancelToken, afterTimeout.getString("token"))

            // 5. Failed top-level load must not pollute next call with partial globals.
            val brokenScript = """
                window.__dirtyFromFailedLoad = 'LEAKED';
                throw new Error('boom during load');
            """.trimIndent()
            val failedLoad = runCatching {
                client.call(brokenScript, JSONObject(), "search", JSONArray().put("q").put(1).put("music"), "plugin-broken-load")
            }
            assertTrue(failedLoad.isFailure)
            val cleanCheck = """
                module.exports = {
                  platform: 'CleanAfterBroken',
                  search() { return { data: [{ dirty: String(window.__dirtyFromFailedLoad) }] }; }
                };
            """.trimIndent()
            val cleanRow = (client.call(cleanCheck, JSONObject(), "search", JSONArray().put("q").put(1).put("music"), "plugin-broken-load") as JSONObject)
                .getJSONArray("data").getJSONObject(0)
            assertEquals("undefined", cleanRow.getString("dirty"))
        } finally {
            releaseSlow1.countDown()
            releaseSlow2.countDown()
            server.shutdown()
        }
    }

    @Test fun pluginEpochInvalidationAbortsQueuedCallBeforeStaleExecution() = runBlocking {
        val server = MockWebServer()
        val blockerHit = java.util.concurrent.CountDownLatch(1)
        val releaseBlocker = java.util.concurrent.CountDownLatch(1)
        val probedKeys = java.util.Collections.synchronizedList(mutableListOf<String>())
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse = when {
                request.path == "/block" -> {
                    blockerHit.countDown()
                    releaseBlocker.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    MockResponse().setBody("""{"ok":true}""")
                }
                request.path?.startsWith("/probe") == true -> {
                    probedKeys += request.requestUrl?.queryParameter("key").orEmpty()
                    MockResponse().setBody("""{"ok":true}""")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val client = PluginClient(context, workerLimitOverride = 1)
            val repo = Plugins(isolatedContext(), client)
            val blockUrl = server.url("/block").toString()
            val probeUrl = server.url("/probe").toString()
            val blockerScript = """
                module.exports = {
                  platform: 'EpochBlocker',
                  async search() {
                    await fetch(${JSONObject.quote(blockUrl)});
                    return { data: [{ id: 'b' }] };
                  }
                };
            """.trimIndent()
            val targetScript = """
                module.exports = {
                  platform: 'EpochTarget',
                  userVariables: [{ key: 'api_key', name: 'API Key' }],
                  async search() {
                    const key = (env.getUserVariables().api_key) || '';
                    await fetch(${JSONObject.quote(probeUrl)} + '?key=' + encodeURIComponent(key));
                    return { data: [{ id: 't', key: key }] };
                  }
                };
            """.trimIndent()
            assertFalse(repo.importSource(targetScript, "https://example.invalid/epoch-target.js").failed)
            val installed = repo.state.value.plugins.first { it.name == "EpochTarget" }
            repo.setVariables(installed.id, JSONObject().put("api_key", "stale-secret"))
            repo.awaitTierRefresh()
            val staleSnapshot = repo.state.value.plugins.first { it.id == installed.id }

            // 1. Occupy the single permit with an unrelated plugin.
            val blockerJob = async(kotlinx.coroutines.Dispatchers.IO) {
                client.call(blockerScript, JSONObject(), "search", JSONArray().put("q").put(1).put("music"), "plugin-epoch-blocker")
            }
            assertTrue(
                "Blocker should occupy the worker",
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { blockerHit.await(10, java.util.concurrent.TimeUnit.SECONDS) },
            )

            // 2. Queue a catalog call carrying stale credentials behind the blocker.
            val staleResult = kotlinx.coroutines.CompletableDeferred<Throwable?>()
            val staleJob = launch(kotlinx.coroutines.Dispatchers.IO) {
                try {
                    client.call(staleSnapshot.source, staleSnapshot.variables, "search", JSONArray().put("q").put(1).put("music"), staleSnapshot.id)
                    staleResult.complete(null)
                } catch (t: Throwable) {
                    staleResult.complete(t)
                }
            }
            kotlinx.coroutines.delay(50L)

            // 3. Reset configuration while the stale call is still waiting for a permit.
            val resetJob = async(kotlinx.coroutines.Dispatchers.IO) {
                repo.resetConfiguration(installed.id)
            }
            kotlinx.coroutines.delay(80L)
            releaseBlocker.countDown()

            blockerJob.await()
            val resetFailures = resetJob.await()
            staleJob.join()
            assertTrue("resetConfiguration should succeed: $resetFailures", resetFailures.isEmpty())
            val thrown = staleResult.await()
            assertTrue("Queued stale call must abort with PluginInvalidatedException before executing, got $thrown", thrown is tv.prism.sources.PluginInvalidatedException)
            assertTrue("Stale credentials must never reach the network, saw $probedKeys", probedKeys.isEmpty())

            // 4. Fresh call after reset runs normally with cleared variables.
            repo.awaitTierRefresh()
            val freshSnapshot = repo.state.value.plugins.first { it.id == installed.id }
            val freshRes = (client.call(freshSnapshot.source, freshSnapshot.variables, "search", JSONArray().put("q").put(1).put("music"), freshSnapshot.id) as JSONObject)
                .getJSONArray("data").getJSONObject(0)
            assertEquals("", freshRes.getString("key"))
            assertEquals(listOf(""), probedKeys)
        } finally {
            releaseBlocker.countDown()
            server.shutdown()
        }
    }

    @Test fun callPageAndLoadPluginPageEnforceSharedBatchBudget() = runBlocking {
        // 1. loadPluginPage respects custom timeoutMs across empty pages.
        var pagesRequested = 0
        val unitErr = runCatching {
            loadPluginPage(1, "data", timeoutMs = 150L) { page ->
                pagesRequested = page
                kotlinx.coroutines.delay(90L)
                JSONObject().put("isEnd", false).put("data", JSONArray())
            }
        }.exceptionOrNull()
        assertNotNull("loadPluginPage must time out when empty pages exceed budget", unitErr)
        assertTrue("Expected timeout message, got ${unitErr?.message}", unitErr?.message?.contains("超时") == true)
        assertTrue("Should abort before all 5 pages, ran $pagesRequested", pagesRequested < 5)

        // 2. callPage shares a single deadline across page 1 and subsequent pages.
        val server = MockWebServer()
        val pagesHit = java.util.concurrent.atomic.AtomicInteger(0)
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                pagesHit.incrementAndGet()
                Thread.sleep(220)
                return MockResponse().setBody("""{"isEnd":false,"data":[]}""")
            }
        }
        server.start()
        try {
            val client = PluginClient(context, workerLimitOverride = 1)
            val pageUrl = server.url("/page").toString()
            val script = """
                module.exports = {
                  platform: 'BatchBudgetTest',
                  async search(q, page) {
                    if (q === 'warmup') return { isEnd: true, data: [{ id: 'w' }] };
                    const res = await fetch(${JSONObject.quote(pageUrl)} + '?p=' + page);
                    return await res.json();
                  }
                };
            """.trimIndent()
            val plugin = Plugin("plugin-batch-budget", "", script, JSONObject().put("platform", "BatchBudgetTest"), JSONObject())
            // Warm up this exact plugin context so cold WebView startup does not skew the short batch budget.
            client.call(plugin.source, plugin.variables, "search", JSONArray().put("warmup").put(1).put("music"), plugin.id)
            val t0 = android.os.SystemClock.elapsedRealtime()
            val batchErr = runCatching {
                client.callPage(plugin, "search", 1, "data", batchTimeoutMs = 550L) { p ->
                    JSONArray().put("q").put(p).put("music")
                }
            }.exceptionOrNull()
            val elapsed = android.os.SystemClock.elapsedRealtime() - t0
            assertNotNull("callPage must enforce shared batchTimeoutMs across pages", batchErr)
            assertTrue("Expected timeout error, got ${batchErr?.message}", batchErr?.message?.contains("超时") == true)
            assertTrue("Expected page 1 to run and batch to stop before all 5 pages, hit=${pagesHit.get()} elapsed=${elapsed}ms", pagesHit.get() in 2..4)
        } finally {
            server.shutdown()
        }
    }

    @Test fun priorityGateOrdersPlaybackAheadOfCatalogAndNeverLeaksPermitsOnCancellation() = runBlocking {
        assertEquals(CallPriority.PLAYBACK, priorityForMethod("getMediaSource"))
        assertEquals(CallPriority.PLAYBACK, priorityForMethod("getMvSource"))
        assertEquals(CallPriority.PLAYBACK, priorityForMethod("getLyric"))
        assertEquals(CallPriority.PLAYBACK, priorityForMethod("clearCookies"))
        assertEquals(CallPriority.PLAYBACK, priorityForMethod("getLoginSession"))
        assertEquals(CallPriority.PLAYBACK, priorityForMethod("pollLoginStatus"))
        assertEquals(CallPriority.CATALOG, priorityForMethod("search"))
        assertEquals(CallPriority.CATALOG, priorityForMethod("getTopLists"))
        assertEquals(CallPriority.CATALOG, priorityForMethod("describe"))

        // 1. Verify PLAYBACK > CATALOG > BACKGROUND strict 3-tier preemption order.
        val orderGate = PriorityGate(1)
        val holderStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val releaseHolder = kotlinx.coroutines.CompletableDeferred<Unit>()
        val startedOrder = java.util.Collections.synchronizedList(mutableListOf<String>())

        val holder = launch(kotlinx.coroutines.Dispatchers.Default) {
            orderGate.withPermit(CallPriority.CATALOG) {
                holderStarted.complete(Unit)
                releaseHolder.await()
            }
        }
        holderStarted.await()

        val bg1 = launch(kotlinx.coroutines.Dispatchers.Default) {
            orderGate.withPermit(CallPriority.BACKGROUND) { startedOrder += "background-1" }
        }
        kotlinx.coroutines.delay(20L)
        val cat1 = launch(kotlinx.coroutines.Dispatchers.Default) {
            orderGate.withPermit(CallPriority.CATALOG) { startedOrder += "catalog-1" }
        }
        val cat2 = launch(kotlinx.coroutines.Dispatchers.Default) {
            orderGate.withPermit(CallPriority.CATALOG) { startedOrder += "catalog-2" }
        }
        // Let background & catalog waiters enqueue before playback waiter arrives.
        kotlinx.coroutines.delay(30L)
        val play = launch(kotlinx.coroutines.Dispatchers.Default) {
            orderGate.withPermit(CallPriority.PLAYBACK) { startedOrder += "playback" }
        }
        kotlinx.coroutines.delay(30L)
        releaseHolder.complete(Unit)
        listOf(holder, bg1, cat1, cat2, play).forEach { it.join() }

        assertEquals(4, startedOrder.size)
        assertEquals("playback", startedOrder.first())
        assertEquals(setOf("catalog-1", "catalog-2"), startedOrder.subList(1, 3).toSet())
        assertEquals("background-1", startedOrder.last())
        assertEquals(1, orderGate.availablePermits())

        // 2. Verify interactive worker reservation on limit >= 2:
        //    BACKGROUND never consumes the last interactive-reserved permit, so an arriving
        //    CATALOG/PLAYBACK call acquires immediately without waiting behind background prefetch.
        val reserveGate = PriorityGate(2)
        val bgFirstEntered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val releaseBgFirst = kotlinx.coroutines.CompletableDeferred<Unit>()
        val bgSecondEntered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val reserveEvents = java.util.Collections.synchronizedList(mutableListOf<String>())

        val bgFirst = launch(kotlinx.coroutines.Dispatchers.Default) {
            reserveGate.withPermit(CallPriority.BACKGROUND) {
                reserveEvents += "bg-1-start"
                bgFirstEntered.complete(Unit)
                releaseBgFirst.await()
                reserveEvents += "bg-1-end"
            }
        }
        bgFirstEntered.await()
        assertEquals(1, reserveGate.availablePermits())

        val bgSecond = launch(kotlinx.coroutines.Dispatchers.Default) {
            reserveGate.withPermit(CallPriority.BACKGROUND) {
                reserveEvents += "bg-2-start"
                bgSecondEntered.complete(Unit)
            }
        }
        kotlinx.coroutines.delay(30L)
        assertFalse("Second BACKGROUND job must wait so 1 interactive worker stays free", bgSecondEntered.isCompleted)
        assertEquals(1, reserveGate.availablePermits())

        val interactiveDone = kotlinx.coroutines.CompletableDeferred<Unit>()
        val interactive = launch(kotlinx.coroutines.Dispatchers.Default) {
            reserveGate.withPermit(CallPriority.CATALOG) {
                reserveEvents += "catalog-immediate"
                interactiveDone.complete(Unit)
            }
        }
        kotlinx.coroutines.withTimeout(500L) { interactiveDone.await() }
        interactive.join()
        assertFalse("bg-2 still must not run while bg-1 holds 1 permit", bgSecondEntered.isCompleted)

        releaseBgFirst.complete(Unit)
        listOf(bgFirst, bgSecond).forEach { it.join() }
        assertTrue(bgSecondEntered.isCompleted)
        assertEquals(listOf("bg-1-start", "catalog-immediate", "bg-1-end", "bg-2-start"), reserveEvents.toList())
        assertEquals(2, reserveGate.availablePermits())

        // 3. Stress concurrent cancellations racing with permit handoffs across all 3 tiers: zero permit leaks or hung waiters.
        for (limit in listOf(1, 2, 3)) {
            val stressGate = PriorityGate(limit)
            val jobs = (0 until 450).map { i ->
                launch(kotlinx.coroutines.Dispatchers.Default) {
                    val prio = when {
                        i % 5 == 0 -> CallPriority.PLAYBACK
                        i % 2 == 0 -> CallPriority.CATALOG
                        else -> CallPriority.BACKGROUND
                    }
                    runCatching {
                        stressGate.withPermit(prio) {
                            if (i % 3 == 0) kotlinx.coroutines.yield()
                        }
                    }
                }
            }
            jobs.forEachIndexed { idx, job ->
                if (idx % 2 == 0) job.cancel()
            }
            kotlinx.coroutines.withTimeout(10_000L) {
                jobs.forEach { it.join() }
            }
            assertEquals("PriorityGate($limit) must conserve every permit under concurrent cancellations", limit, stressGate.availablePermits())
        }
    }

    @Test fun downloadFallbackRejectsHttp200HtmlErrorPageAndFallsBackToSrcUrl() = runBlocking {
        val server = MockWebServer()
        val requestedPaths = java.util.Collections.synchronizedList(mutableListOf<String>())
        var mirrorMode = "ok"
        var rawVersion = "1.1.0"
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                requestedPaths += path
                val rawUrl = server.url("/raw/p.js").toString()
                return when (path) {
                    "/sub/main.json" -> MockResponse().setBody("""{"plugins":[{"url":"${server.url("/mirror/p.js")}"}]}""")
                    "/mirror/p.js" -> when (mirrorMode) {
                        "html" -> MockResponse().setResponseCode(200).setBody("<!DOCTYPE html><html><body>Cloudflare Challenge</body></html>")
                        "json" -> MockResponse().setResponseCode(200).setBody("{\"error\":\"rate limited\"}\n")
                        "jsonArray" -> MockResponse().setResponseCode(200).setBody("[{\"error\":\"rate limited\"}]\n")
                        "truncated" -> MockResponse().setResponseCode(200).setBody("module.exports = { platform: 'Broken', search() {")
                        else -> MockResponse().setBody("""module.exports={platform:"HtmlFallbackTest",version:"1.0.0",srcUrl:"$rawUrl",search(){return{data:[]}}};""")
                    }
                    "/raw/p.js" -> MockResponse().setBody("""module.exports={platform:"HtmlFallbackTest",version:"$rawVersion",srcUrl:"$rawUrl",search(){return{data:[]}}};""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val repository = Plugins(isolatedContext(), PluginClient(context))
            val added = repository.importUrl(server.url("/sub/main.json").toString())
            assertFalse(added.failed)
            val plugin = repository.state.value.plugins.first { it.name == "HtmlFallbackTest" }

            for ((mode, nextVersion) in listOf("html" to "1.1.0", "json" to "1.2.0", "jsonArray" to "1.3.0", "truncated" to "1.4.0")) {
                requestedPaths.clear()
                mirrorMode = mode
                rawVersion = nextVersion
                val refreshed = repository.refresh(plugin.id)
                assertFalse("Refresh should fall back to srcUrl on $mode: ${refreshed.message}", refreshed.failed)
                assertEquals(listOf("/mirror/p.js", "/raw/p.js"), requestedPaths.toList())
                assertEquals(nextVersion, repository.state.value.plugins.first { it.name == "HtmlFallbackTest" }.metadata.getString("version"))
            }
        } finally {
            server.shutdown()
        }
    }

    @Test fun pluginServiceAbortRequestSurvivesSandboxReloadAndRequestIdReset() = runBlocking {
        val server = MockWebServer()
        val call1Started = java.util.concurrent.CountDownLatch(1)
        val releaseCall1 = java.util.concurrent.CountDownLatch(1)
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                return when (request.path) {
                    "/slow1" -> {
                        call1Started.countDown()
                        releaseCall1.await(5, java.util.concurrent.TimeUnit.SECONDS)
                        MockResponse().setBody("""{"ok":true}""")
                    }
                    "/slow2" -> {
                        // Release call 1 right as call 2's reqId "1" enters the server so call 1's
                        // IO cleanup races with call 2's same numeric JS request ID "1".
                        releaseCall1.countDown()
                        Thread.sleep(4000)
                        MockResponse().setBody("""{"ok":true}""")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val client = PluginClient(context, workerLimitOverride = 1)
            val slow1Url = server.url("/slow1").toString()
            val slow2Url = server.url("/slow2").toString()
            val src1 = """
                module.exports = {
                  platform: 'Slow1',
                  async search() {
                    await fetch(${JSONObject.quote(slow1Url)});
                    return { data: [] };
                  }
                };
            """.trimIndent()
            val src2 = """
                module.exports = {
                  platform: 'Slow2',
                  async search() {
                    const started = Date.now();
                    try {
                      await fetch(${JSONObject.quote(slow2Url)}, { signal: AbortSignal.timeout(250) });
                      return { data: [{ aborted: false, elapsed: Date.now() - started }] };
                    } catch (e) {
                      return { data: [{ aborted: true, elapsed: Date.now() - started, err: String(e && e.message || e) }] };
                    }
                  }
                };
            """.trimIndent()

            val job1 = launch(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { client.call(src1, JSONObject(), "search", JSONArray().put("q").put(1).put("music"), "plugin-slow-1") }
            }
            assertTrue("Call 1 should hit /slow1", kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { call1Started.await(10, java.util.concurrent.TimeUnit.SECONDS) })
            job1.cancel()
            job1.join()

            val startedMs = android.os.SystemClock.elapsedRealtime()
            val res2 = client.call(src2, JSONObject(), "search", JSONArray().put("q").put(1).put("music"), "plugin-slow-2") as JSONObject
            val elapsedMs = android.os.SystemClock.elapsedRealtime() - startedMs
            val row = res2.getJSONArray("data").getJSONObject(0)
            assertTrue("Call 2 request #1 after sandbox reload must still abort cleanly: $row", row.getBoolean("aborted"))
            assertTrue("Call 2 should finish promptly instead of waiting 4s server sleep (took ${elapsedMs}ms)", elapsedMs < 3500)
        } finally {
            releaseCall1.countDown()
            server.shutdown()
        }
    }

    @Test fun pluginServiceHonorsMaxRedirectsZeroAndPreservesDuplicateSetCookieHeaders() = runBlocking {
        val server = MockWebServer()
        val requestedPaths = java.util.Collections.synchronizedList(mutableListOf<String>())
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                requestedPaths += path
                return when (path) {
                    "/short" -> MockResponse()
                        .setResponseCode(302)
                        .addHeader("Location", server.url("/playlist?id=98765").toString())
                        .addHeader("Set-Cookie", "sid=alpha; Path=/")
                        .addHeader("Set-Cookie", "csrf=beta; Path=/")
                    "/playlist?id=98765" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Set-Cookie", "MUSIC_U=secret_u; Path=/; HttpOnly")
                        .addHeader("Set-Cookie", "__csrf=tok123; Path=/")
                        .addHeader("X-Multi", "first")
                        .addHeader("X-Multi", "second")
                        .setBody("""{"landed":true}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val client = PluginClient(context)
            val shortUrl = server.url("/short").toString()
            val script = """
                const axios = require('axios');
                module.exports = {
                  platform: 'RedirectCookieTest',
                  async importMusicSheet(mode) {
                    if (mode === 'axios-no-redirect') {
                      const res = await axios.get(${JSONObject.quote(shortUrl)}, { maxRedirects: 0, validateStatus: null });
                      return [{ id: '1', title: String(res.status) + '|' + String(res.headers.location) + '|' + JSON.stringify(res.headers['set-cookie']) }];
                    }
                    if (mode === 'axios-default-302-reject') {
                      try {
                        await axios.get(${JSONObject.quote(shortUrl)}, { maxRedirects: 0 });
                        return [];
                      } catch (e) {
                        const res = e && e.response;
                        return [{ id: '2', title: String(res && res.status) + '|' + String(res && res.headers && res.headers.location) }];
                      }
                    }
                    if (mode === 'fetch-manual') {
                      const res = await fetch(${JSONObject.quote(shortUrl)}, { redirect: 'manual' });
                      return [{ id: '3', title: String(res.status) + '|' + String(res.headers.get('location')) + '|' + JSON.stringify(res.headers.getSetCookie()) }];
                    }
                    const res = await axios.get(${JSONObject.quote(shortUrl)});
                    return [{ id: '4', title: String(res.status) + '|' + String(res.request.res.responseUrl) + '|' + JSON.stringify(res.headers['set-cookie']) + '|' + String(res.headers['x-multi']) }];
                  }
                };
            """.trimIndent()

            val r1 = client.call(script, JSONObject(), "importMusicSheet", JSONArray().put("axios-no-redirect"), "plugin-rc") as JSONArray
            val t1 = r1.getJSONObject(0).getString("title")
            assertEquals("302|${server.url("/playlist?id=98765")}|[\"sid=alpha; Path=/\",\"csrf=beta; Path=/\"]", t1)
            assertEquals(listOf("/short"), requestedPaths.toList())

            requestedPaths.clear()
            val r2 = client.call(script, JSONObject(), "importMusicSheet", JSONArray().put("axios-default-302-reject"), "plugin-rc") as JSONArray
            assertEquals("302|${server.url("/playlist?id=98765")}", r2.getJSONObject(0).getString("title"))
            assertEquals(listOf("/short"), requestedPaths.toList())

            requestedPaths.clear()
            val r3 = client.call(script, JSONObject(), "importMusicSheet", JSONArray().put("fetch-manual"), "plugin-rc") as JSONArray
            assertEquals("302|${server.url("/playlist?id=98765")}|[\"sid=alpha; Path=/\",\"csrf=beta; Path=/\"]", r3.getJSONObject(0).getString("title"))
            assertEquals(listOf("/short"), requestedPaths.toList())

            requestedPaths.clear()
            val r4 = client.call(script, JSONObject(), "importMusicSheet", JSONArray().put("default-follow"), "plugin-rc") as JSONArray
            assertEquals(
                "200|${server.url("/playlist?id=98765")}|[\"MUSIC_U=secret_u; Path=/; HttpOnly\",\"__csrf=tok123; Path=/\"]|first, second",
                r4.getJSONObject(0).getString("title"),
            )
            assertEquals(listOf("/short", "/playlist?id=98765"), requestedPaths.toList())
        } finally {
            server.shutdown()
        }
    }

    @Test fun accountFeedCapabilitiesRespectMethodsSheetInfoAndOverrides() = runBlocking {
        val repo = Plugins(isolatedContext(), PluginClient(context))

        // 1) Full account feeds + sheetInfo: all 3 capabilities & labels advertised.
        val fullScript = """
            module.exports = {
              platform: 'AccountCapFull',
              getMusicSheetInfo() { return { musicList: [], isEnd: true }; },
              getUserPlaylists() { return { data: [], isEnd: true }; },
              getDailyRecommendations() { return { data: [], isEnd: true }; },
              getPersonalRadar() { return { data: [], isEnd: true }; }
            };
        """.trimIndent()
        assertFalse(repo.importSource(fullScript, "https://example.invalid/acct-full.js").failed)
        val full = repo.state.value.plugins.first { it.name == "AccountCapFull" }
        assertTrue(full.capabilities.userPlaylists)
        assertTrue(full.capabilities.dailyRecommend)
        assertTrue(full.capabilities.personalRadar)
        assertTrue(full.capabilities.hasAccountFeeds)
        assertTrue(AccountFeedType.USER_PLAYLISTS.isSupportedBy(full.capabilities))
        assertTrue(AccountFeedType.DAILY_RECOMMEND.isSupportedBy(full.capabilities))
        assertTrue(AccountFeedType.PERSONAL_RADAR.isSupportedBy(full.capabilities))
        assertTrue(full.capabilities.labels.containsAll(listOf("账号歌单", "每日推荐", "私人雷达")))

        // 2) getUserPlaylists WITHOUT getMusicSheetInfo: not actionable, gated off.
        val noSheetScript = """
            module.exports = {
              platform: 'AccountCapNoSheet',
              getUserPlaylists() { return { data: [], isEnd: true }; }
            };
        """.trimIndent()
        assertFalse(repo.importSource(noSheetScript, "https://example.invalid/acct-nosheet.js").failed)
        val noSheet = repo.state.value.plugins.first { it.name == "AccountCapNoSheet" }
        assertTrue(noSheet.capabilities.has("userPlaylists"))
        assertFalse(noSheet.capabilities.has("sheetInfo"))
        assertFalse(noSheet.capabilities.userPlaylists)
        assertFalse(noSheet.capabilities.hasAccountFeeds)
        assertFalse(noSheet.capabilities.labels.contains("账号歌单"))
        val unsupported = runCatching { repo.fetchAccountFeed(noSheet, AccountFeedType.USER_PLAYLISTS) }
        assertTrue(unsupported.exceptionOrNull() is IllegalStateException)

        // 3) capabilities: { ...: false } disables all 3 even when methods exist.
        val disabledScript = """
            module.exports = {
              platform: 'AccountCapDisabled',
              capabilities: { userPlaylists: false, dailyRecommend: false, personalRadar: false },
              getMusicSheetInfo() { return { musicList: [], isEnd: true }; },
              getUserPlaylists() { return { data: [], isEnd: true }; },
              getDailyRecommendations() { return { data: [], isEnd: true }; },
              getPersonalRadar() { return { data: [], isEnd: true }; }
            };
        """.trimIndent()
        assertFalse(repo.importSource(disabledScript, "https://example.invalid/acct-disabled.js").failed)
        val disabled = repo.state.value.plugins.first { it.name == "AccountCapDisabled" }
        assertFalse(disabled.capabilities.userPlaylists)
        assertFalse(disabled.capabilities.dailyRecommend)
        assertFalse(disabled.capabilities.personalRadar)
        assertFalse(disabled.capabilities.hasAccountFeeds)
        assertFalse(disabled.capabilities.labels.any { it in setOf("账号歌单", "每日推荐", "私人雷达") })

        // 4) capabilities: { ...: true } cannot invent missing methods.
        val fakeTrueScript = """
            module.exports = {
              platform: 'AccountCapFakeTrue',
              capabilities: { userPlaylists: true, dailyRecommend: true, personalRadar: true },
              getMusicSheetInfo() { return { musicList: [], isEnd: true }; }
            };
        """.trimIndent()
        assertFalse(repo.importSource(fakeTrueScript, "https://example.invalid/acct-faketrue.js").failed)
        val fakeTrue = repo.state.value.plugins.first { it.name == "AccountCapFakeTrue" }
        assertFalse(fakeTrue.capabilities.userPlaylists)
        assertFalse(fakeTrue.capabilities.dailyRecommend)
        assertFalse(fakeTrue.capabilities.personalRadar)
        assertFalse(fakeTrue.capabilities.hasAccountFeeds)
    }

    @Test fun accountFeedPaginationPrivateFieldsAndErrors() = runBlocking {
        val repo = Plugins(isolatedContext(), PluginClient(context))

        // 1) Pagination, dedup, omitted isEnd default=true, private field preservation & sheet round-trip.
        val pagedScript = """
            module.exports = {
              platform: 'AccountFeedPaged',
              getUserPlaylists(page) {
                if (page === 1) {
                  return {
                    isEnd: false,
                    data: [
                      { id: 'pl-1', title: '我喜欢的音乐', coverImg: 'https://img.example.test/1.jpg', worksNum: 25, _ssrc: 'netease_priv', _srcOrder: 1 },
                      { id: 'pl-2', title: '深夜歌单', artwork: 'https://img.example.test/2.jpg', worksNum: 0, _ssrc: 'netease_priv', _srcOrder: 2 }
                    ]
                  };
                }
                return {
                  data: [
                    { id: 'pl-2', title: '深夜歌单重复', _ssrc: 'netease_priv', _srcOrder: 2 },
                    { id: 'pl-3', name: '仅名称歌单', _ssrc: 'netease_priv', _srcOrder: 3 }
                  ]
                };
              },
              getMusicSheetInfo(item, page) {
                return {
                  isEnd: true,
                  musicList: [
                    { id: 'trk-' + item.id, title: item._ssrc + ':' + item._srcOrder + ':p' + page, artist: '测试歌手' }
                  ]
                };
              },
              getDailyRecommendations() {
                return {
                  data: [
                    { id: 'd1', title: '日推歌曲1', artist: '歌手甲', duration: 210, _recReason: '猜你喜欢', _ssrc: 'daily_priv' }
                  ]
                };
              },
              getPersonalRadar(page) {
                if (page === 1) {
                  return { isEnd: false, data: [{ id: 'r1', title: '雷达1', artist: '歌手A', _radarTag: 'night' }] };
                }
                return { isEnd: true, data: [{ id: 'r1', title: '雷达1重复', artist: '歌手A' }, { id: 'r2', title: '雷达2', artist: '歌手B', _radarTag: 'focus' }] };
              }
            };
        """.trimIndent()
        assertFalse(repo.importSource(pagedScript, "https://example.invalid/acct-paged.js").failed)
        val paged = repo.state.value.plugins.first { it.name == "AccountFeedPaged" }

        val p1 = repo.fetchAccountFeed(paged, AccountFeedType.USER_PLAYLISTS)
        assertEquals(1, p1.loadedPage)
        assertTrue(p1.hasMore)
        assertEquals(2, p1.playlists.size)
        assertEquals("pl-1", p1.playlists[0].id)
        assertEquals("我喜欢的音乐", p1.playlists[0].title)
        assertEquals("https://img.example.test/1.jpg", p1.playlists[0].artwork)
        assertEquals(25, p1.playlists[0].worksNum)
        assertEquals(0, p1.playlists[1].worksNum)

        val copiedRaw = p1.playlists[0].copyRaw()
        assertEquals("netease_priv", copiedRaw.optString("_ssrc"))
        assertEquals(1, copiedRaw.optInt("_srcOrder"))
        val sheetResp = repo.client.call(
            paged.source,
            paged.variables,
            "getMusicSheetInfo",
            JSONArray().put(copiedRaw).put(1),
            paged.id,
        ) as JSONObject
        assertEquals("netease_priv:1:p1", sheetResp.getJSONArray("musicList").getJSONObject(0).getString("title"))
        copiedRaw.put("_ssrc", "mutated")
        assertEquals("netease_priv", p1.playlists[0].data.optString("_ssrc"))

        val p2 = repo.fetchAccountFeed(paged, AccountFeedType.USER_PLAYLISTS, append = true)
        assertEquals(2, p2.loadedPage)
        assertFalse(p2.hasMore)
        assertEquals(listOf("pl-1", "pl-2", "pl-3"), p2.playlists.map { it.id })
        assertEquals("仅名称歌单", p2.playlists[2].title)

        val daily = repo.fetchAccountFeed(paged, AccountFeedType.DAILY_RECOMMEND)
        assertEquals(1, daily.loadedPage)
        assertFalse(daily.hasMore)
        assertEquals(1, daily.songs.size)
        assertEquals("猜你喜欢", daily.songs[0].data.optString("_recReason"))
        assertEquals("daily_priv", daily.songs[0].data.optString("_ssrc"))

        val radar1 = repo.fetchAccountFeed(paged, AccountFeedType.PERSONAL_RADAR, minInitialItems = 0)
        assertEquals(1, radar1.loadedPage)
        assertTrue(radar1.hasMore)
        assertEquals("night", radar1.songs[0].data.optString("_radarTag"))
        val radar2 = repo.fetchAccountFeed(paged, AccountFeedType.PERSONAL_RADAR, append = true)
        assertEquals(2, radar2.loadedPage)
        assertFalse(radar2.hasMore)
        assertEquals(listOf("雷达1", "雷达2"), radar2.songs.map { it.title })
        assertEquals("focus", radar2.songs[1].data.optString("_radarTag"))

        // 2) Empty page with isEnd:false auto-skips to page 2; clean empty { isEnd:true, data:[] }; invalid data throws.
        val edgeScript = """
            module.exports = {
              platform: 'AccountFeedEdge',
              getMusicSheetInfo() { return { musicList: [], isEnd: true }; },
              getUserPlaylists(page) {
                if (page === 1) return { isEnd: false, data: [] };
                return { isEnd: true, data: [{ id: 'after-empty', title: '跳过空页后的歌单' }] };
              },
              getPersonalRadar() {
                return { isEnd: true, data: [] };
              },
              getDailyRecommendations() {
                return { isEnd: true, data: 'invalid-not-array' };
              }
            };
        """.trimIndent()
        assertFalse(repo.importSource(edgeScript, "https://example.invalid/acct-edge.js").failed)
        val edge = repo.state.value.plugins.first { it.name == "AccountFeedEdge" }

        val skipped = repo.fetchAccountFeed(edge, AccountFeedType.USER_PLAYLISTS)
        assertEquals(2, skipped.loadedPage)
        assertFalse(skipped.hasMore)
        assertEquals(listOf("after-empty"), skipped.playlists.map { it.id })

        val emptyRadar = repo.fetchAccountFeed(edge, AccountFeedType.PERSONAL_RADAR)
        assertTrue(emptyRadar.isEmpty)
        assertFalse(emptyRadar.hasMore)
        assertEquals(1, emptyRadar.loadedPage)

        val invalidData = runCatching { repo.fetchAccountFeed(edge, AccountFeedType.DAILY_RECOMMEND) }
        assertTrue("Non-array data must throw IllegalStateException", invalidData.exceptionOrNull() is IllegalStateException)

        // 3) Unauthenticated error propagates verbatim (with or without getAccountInfo; never silently falls back).
        val unauthScript = """
            module.exports = {
              platform: 'AccountFeedUnauth',
              getAccountInfo() { return { status: 'unauthenticated', message: '未登录' }; },
              getMusicSheetInfo() { return { musicList: [], isEnd: true }; },
              getUserPlaylists() { throw new Error('未登录：请先扫码或填写 neteaseCookie'); },
              getDailyRecommendations() { throw new Error('登录已失效，请重新扫码'); }
            };
        """.trimIndent()
        assertFalse(repo.importSource(unauthScript, "https://example.invalid/acct-unauth.js").failed)
        val unauth = repo.state.value.plugins.first { it.name == "AccountFeedUnauth" }

        val err1 = runCatching { repo.fetchAccountFeed(unauth, AccountFeedType.USER_PLAYLISTS) }.exceptionOrNull()
        assertNotNull(err1)
        assertEquals("未登录：请先扫码或填写 neteaseCookie", err1!!.message)

        val err2 = runCatching { repo.fetchAccountFeed(unauth, AccountFeedType.DAILY_RECOMMEND) }.exceptionOrNull()
        assertNotNull(err2)
        assertEquals("登录已失效，请重新扫码", err2!!.message)
        assertNull(repo.cachedAccountFeed(unauth, AccountFeedType.USER_PLAYLISTS))

        val noAcctInfoScript = """
            module.exports = {
              platform: 'AccountFeedUnauthNoInfo',
              getPersonalRadar() { throw new Error('请先登录账号后再查看私人雷达'); }
            };
        """.trimIndent()
        assertFalse(repo.importSource(noAcctInfoScript, "https://example.invalid/acct-unauth-noinfo.js").failed)
        val noAcctInfo = repo.state.value.plugins.first { it.name == "AccountFeedUnauthNoInfo" }
        assertFalse(noAcctInfo.capabilities.has("accountInfo"))
        val err3 = runCatching { repo.fetchAccountFeed(noAcctInfo, AccountFeedType.PERSONAL_RADAR) }.exceptionOrNull()
        assertNotNull(err3)
        assertEquals("请先登录账号后再查看私人雷达", err3!!.message)
    }

    @Test fun accountFeedInMemoryTtlCacheAndForceRefresh() = runBlocking {
        val server = MockWebServer()
        val hits = java.util.concurrent.atomic.AtomicInteger(0)
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val n = hits.incrementAndGet()
                return MockResponse().setResponseCode(200).setBody(
                    """{"isEnd":true,"data":[{"id":"daily-$n","title":"推荐第${n}次","artist":"歌手"}]}"""
                )
            }
        }
        server.start()
        try {
            val endpoint = server.url("/daily").toString()
            val script = """
                module.exports = {
                  platform: 'AccountFeedCacheTest',
                  async getDailyRecommendations(page) {
                    const res = await fetch(${JSONObject.quote(endpoint)} + '?p=' + page);
                    return await res.json();
                  }
                };
            """.trimIndent()
            val repoA = Plugins(isolatedContext(), PluginClient(context))
            val repoB = Plugins(isolatedContext(), PluginClient(context))
            assertFalse(repoA.importSource(script, "https://example.invalid/acct-cache.js").failed)
            val plugin = repoA.state.value.plugins.first { it.name == "AccountFeedCacheTest" }

            var nowMs = 1_000_000L
            val first = repoA.fetchAccountFeed(plugin, AccountFeedType.DAILY_RECOMMEND, clock = { nowMs })
            assertEquals(1, hits.get())
            assertEquals("推荐第1次", first.songs.single().title)
            assertEquals(repoA.accountFeedRevision(plugin), first.revision)
            // Isolated per-Plugins store: repoB must not see repoA's cache.
            assertNull(repoB.cachedAccountFeed(plugin, AccountFeedType.DAILY_RECOMMEND, nowMs))

            // Within 5 minutes (299,999ms elapsed): cache hit, zero extra plugin calls.
            nowMs += 299_999L
            val second = repoA.fetchAccountFeed(plugin, AccountFeedType.DAILY_RECOMMEND, clock = { nowMs })
            assertEquals(1, hits.get())
            assertEquals("推荐第1次", second.songs.single().title)
            assertNotNull(repoA.cachedAccountFeed(plugin, AccountFeedType.DAILY_RECOMMEND, nowMs))

            // At/past 5 minutes (300,000ms elapsed): cache expired, re-fetches.
            nowMs += 1L
            assertNull(repoA.cachedAccountFeed(plugin, AccountFeedType.DAILY_RECOMMEND, nowMs))
            val third = repoA.fetchAccountFeed(plugin, AccountFeedType.DAILY_RECOMMEND, clock = { nowMs })
            assertEquals(2, hits.get())
            assertEquals("推荐第2次", third.songs.single().title)

            // forceRefresh bypasses fresh cache immediately.
            nowMs += 1_000L
            val fourth = repoA.fetchAccountFeed(plugin, AccountFeedType.DAILY_RECOMMEND, forceRefresh = true, clock = { nowMs })
            assertEquals(3, hits.get())
            assertEquals("推荐第3次", fourth.songs.single().title)
            repoA.clearAccountFeeds(plugin.id)
            assertNull(repoA.cachedAccountFeed(plugin, AccountFeedType.DAILY_RECOMMEND, nowMs))
        } finally {
            server.shutdown()
        }
    }

    @Test fun accountFeedEligibilityReflectsCapabilitiesAccountInfoVariablesAndConfirmedSession() = runBlocking {
        val repo = Plugins(isolatedContext(), PluginClient(context))

        val plainScript = """
            module.exports = {
              platform: 'EligibilityPlain',
              search() { return { data: [], isEnd: true }; }
            };
        """.trimIndent()
        val withInfoScript = """
            module.exports = {
              platform: 'EligibilityWithInfo',
              userVariables: [{ key: 'cookie', name: 'Cookie' }],
              getAccountInfo() { return { status: 'unknown' }; },
              getMusicSheetInfo() { return { musicList: [], isEnd: true }; },
              getUserPlaylists() { return { data: [], isEnd: true }; }
            };
        """.trimIndent()
        val dailyOnlyScript = """
            module.exports = {
              platform: 'EligibilityDailyOnly',
              userVariables: [{ key: 'cookie', name: 'Cookie' }],
              getDailyRecommendations() {
                return { isEnd: true, data: [{ id: 'elig-1', title: '日推验证曲', artist: '歌手' }] };
              }
            };
        """.trimIndent()

        assertFalse(repo.importSource(plainScript, "https://example.invalid/elig-plain.js").failed)
        assertFalse(repo.importSource(withInfoScript, "https://example.invalid/elig-with-info.js").failed)
        assertFalse(repo.importSource(dailyOnlyScript, "https://example.invalid/elig-daily.js").failed)

        val plain = repo.state.value.plugins.first { it.name == "EligibilityPlain" }
        val withInfoId = repo.state.value.plugins.first { it.name == "EligibilityWithInfo" }.id
        val dailyId = repo.state.value.plugins.first { it.name == "EligibilityDailyOnly" }.id
        fun byId(id: String) = repo.state.value.plugins.first { it.id == id }

        val nowMs = 2_000_000L
        val authInfo = PluginAccountInfo(status = AccountStatus.AUTHENTICATED, checkedAt = nowMs)
        val unauthInfo = PluginAccountInfo(status = AccountStatus.UNAUTHENTICATED, checkedAt = nowMs)
        val expiredInfo = PluginAccountInfo(status = AccountStatus.EXPIRED, checkedAt = nowMs)
        val unknownInfo = PluginAccountInfo(status = AccountStatus.UNKNOWN, checkedAt = nowMs)

        // 1) No feed capabilities or disabled plugin -> UNSUPPORTED.
        assertEquals(AccountFeedEntryEligibility.UNSUPPORTED, repo.accountFeedEligibility(plain, accountInfo = null, nowMs = nowMs))
        repo.setEnabled(withInfoId, false)
        assertEquals(AccountFeedEntryEligibility.UNSUPPORTED, repo.accountFeedEligibility(byId(withInfoId), accountInfo = authInfo, nowMs = nowMs))
        repo.setEnabled(withInfoId, true)

        // 2) Enabled plugin with userPlaylists + sheetInfo + accountInfo:
        assertEquals(AccountFeedEntryEligibility.NEEDS_LOGIN, repo.accountFeedEligibility(byId(withInfoId), accountInfo = null, nowMs = nowMs))
        assertEquals(AccountFeedEntryEligibility.READY, repo.accountFeedEligibility(byId(withInfoId), accountInfo = authInfo, nowMs = nowMs))

        // Explicit UNAUTHENTICATED / EXPIRED wins over variables, cached feeds AND markAccountFeedSessionConfirmed.
        repo.setVariables(withInfoId, JSONObject().put("cookie", "MUSIC_U=abc"))
        repo.fetchAccountFeed(byId(withInfoId), AccountFeedType.USER_PLAYLISTS, clock = { nowMs })
        assertNotNull(repo.cachedAccountFeed(byId(withInfoId), AccountFeedType.USER_PLAYLISTS, nowMs))
        repo.markAccountFeedSessionConfirmed(withInfoId)
        assertEquals(AccountFeedEntryEligibility.NEEDS_LOGIN, repo.accountFeedEligibility(byId(withInfoId), accountInfo = unauthInfo, nowMs = nowMs))
        assertEquals(AccountFeedEntryEligibility.NEEDS_LOGIN, repo.accountFeedEligibility(byId(withInfoId), accountInfo = expiredInfo, nowMs = nowMs))
        // Null / UNKNOWN with non-blank variable -> READY.
        repo.clearAccountFeeds(withInfoId)
        assertEquals(AccountFeedEntryEligibility.READY, repo.accountFeedEligibility(byId(withInfoId), accountInfo = null, nowMs = nowMs))
        assertEquals(AccountFeedEntryEligibility.READY, repo.accountFeedEligibility(byId(withInfoId), accountInfo = unknownInfo, nowMs = nowMs))

        // 3) Enabled plugin with dailyRecommend WITHOUT accountInfo:
        repo.setVariables(dailyId, JSONObject().put("cookie", "   "))
        assertEquals(AccountFeedEntryEligibility.NEEDS_LOGIN, repo.accountFeedEligibility(byId(dailyId), accountInfo = null, nowMs = nowMs))

        val vBeforeConfirm = repo.accountFeedStateVersion().value
        repo.markAccountFeedSessionConfirmed(dailyId)
        val vAfterConfirm = repo.accountFeedStateVersion().value
        assertTrue("markAccountFeedSessionConfirmed must bump stateVersion", vAfterConfirm > vBeforeConfirm)
        assertEquals(AccountFeedEntryEligibility.READY, repo.accountFeedEligibility(byId(dailyId), accountInfo = null, nowMs = nowMs))

        repo.clearAccountFeeds(dailyId)
        val vAfterClear = repo.accountFeedStateVersion().value
        assertTrue("clearAccountFeeds must bump stateVersion", vAfterClear > vAfterConfirm)
        assertEquals(AccountFeedEntryEligibility.NEEDS_LOGIN, repo.accountFeedEligibility(byId(dailyId), accountInfo = null, nowMs = nowMs))

        // Successful fetchAccountFeed populates cache & verifiedRevisions -> READY even without variables, and stays READY past 5-min TTL.
        val fetched = repo.fetchAccountFeed(byId(dailyId), AccountFeedType.DAILY_RECOMMEND, clock = { nowMs })
        assertEquals(1, fetched.songs.size)
        assertTrue("commitFetch must bump stateVersion", repo.accountFeedStateVersion().value > vAfterClear)
        assertEquals(AccountFeedEntryEligibility.READY, repo.accountFeedEligibility(byId(dailyId), accountInfo = null, nowMs = nowMs))
        // Past 5-min TTL (+400s): cache lookup returns null, eligibility stays READY (no flicker), and read-only check does NOT evict cache for earlier clock!
        val pastTtlMs = nowMs + 400_000L
        assertNull(repo.cachedAccountFeed(byId(dailyId), AccountFeedType.DAILY_RECOMMEND, pastTtlMs))
        assertEquals(AccountFeedEntryEligibility.READY, repo.accountFeedEligibility(byId(dailyId), accountInfo = null, nowMs = pastTtlMs))
        assertNotNull(
            "Pure read-only eligibility/cache checks must not mutate or evict cached entries",
            repo.cachedAccountFeed(byId(dailyId), AccountFeedType.DAILY_RECOMMEND, nowMs + 1_000L),
        )

        // 4) readyAccountFeedPlugins & needsLoginAccountFeedPlugins partition accurately (UNSUPPORTED excluded from both).
        repo.setVariables(withInfoId, JSONObject())
        val allPlugins = repo.state.value.plugins
        val ready = repo.readyAccountFeedPlugins(allPlugins, accountInfoById = mapOf(withInfoId to unauthInfo), nowMs = nowMs)
        val needsLogin = repo.needsLoginAccountFeedPlugins(allPlugins, accountInfoById = mapOf(withInfoId to unauthInfo), nowMs = nowMs)
        assertEquals(listOf(dailyId), ready.map { it.id })
        assertEquals(listOf(withInfoId), needsLogin.map { it.id })
        assertFalse(plain.id in ready.map { it.id })
        assertFalse(plain.id in needsLogin.map { it.id })

        // 5) clearAllAccountFeeds(preserveAuthSession = true) clears cache while keeping sessionRevision & READY eligibility;
        //    clearAllAccountFeeds(preserveAuthSession = false) resets both!
        val sessionRevBefore = repo.accountFeedSessionRevision(byId(dailyId))
        val fullRevBefore = repo.accountFeedRevision(byId(dailyId))
        repo.clearAllAccountFeeds(preserveAuthSession = true)
        assertNull(repo.cachedAccountFeed(byId(dailyId), AccountFeedType.DAILY_RECOMMEND, nowMs))
        assertNotEquals(fullRevBefore, repo.accountFeedRevision(byId(dailyId)))
        assertEquals(sessionRevBefore, repo.accountFeedSessionRevision(byId(dailyId)))
        assertEquals(AccountFeedEntryEligibility.READY, repo.accountFeedEligibility(byId(dailyId), accountInfo = null, nowMs = nowMs))

        repo.clearAllAccountFeeds(preserveAuthSession = false)
        assertNotEquals(sessionRevBefore, repo.accountFeedSessionRevision(byId(dailyId)))
        assertEquals(AccountFeedEntryEligibility.NEEDS_LOGIN, repo.accountFeedEligibility(byId(dailyId), accountInfo = null, nowMs = nowMs))
        repo.awaitTierRefresh()
    }

    @Test fun accountFeedAppendRefreshesTtlAndRequiresBasePageOnExpiry() = runBlocking {
        val server = MockWebServer()
        val hits = java.util.concurrent.atomic.AtomicInteger(0)
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                hits.incrementAndGet()
                val page = request.requestUrl?.queryParameter("p")?.toIntOrNull() ?: 1
                val isEnd = page >= 3
                val items = JSONArray()
                    .put(JSONObject().put("id", "pl-p$page-1").put("title", "歌单P${page}-1"))
                    .put(JSONObject().put("id", "pl-p$page-2").put("title", "歌单P${page}-2"))
                return MockResponse().setResponseCode(200).setBody(
                    JSONObject().put("isEnd", isEnd).put("data", items).toString(),
                )
            }
        }
        server.start()
        try {
            val endpoint = server.url("/playlists").toString()
            val script = """
                module.exports = {
                  platform: 'AppendTtlSource',
                  getMusicSheetInfo() { return { musicList: [], isEnd: true }; },
                  async getUserPlaylists(page) {
                    const res = await fetch(${JSONObject.quote(endpoint)} + '?p=' + page);
                    return await res.json();
                  }
                };
            """.trimIndent()
            val repo = Plugins(isolatedContext(), PluginClient(context))
            assertFalse(repo.importSource(script, "https://example.invalid/append-ttl.js").failed)
            val plugin = repo.state.value.plugins.first { it.name == "AppendTtlSource" }

            // 1) Page 1 at t=0; append page 2 at t=240s refreshes loadedAtMs so cache remains valid at t=480s!
            var nowMs = 1_000_000L
            val page1 = repo.fetchAccountFeed(plugin, AccountFeedType.USER_PLAYLISTS, clock = { nowMs })
            assertEquals(1, hits.get())
            assertEquals(1, page1.loadedPage)
            assertEquals(2, page1.playlists.size)
            assertEquals(nowMs, page1.loadedAtMs)

            nowMs += 240_000L
            val page2 = repo.fetchAccountFeed(plugin, AccountFeedType.USER_PLAYLISTS, append = true, clock = { nowMs })
            assertEquals(2, hits.get())
            assertEquals(2, page2.loadedPage)
            assertEquals(4, page2.playlists.size)
            assertTrue(page2.hasMore)
            assertEquals(nowMs, page2.loadedAtMs)

            // At t=480s (240s after page 2, 480s after page 1): cache must still be fresh because append extended TTL.
            val checkAt480s = 1_000_000L + 480_000L
            val stillFresh = repo.cachedAccountFeed(plugin, AccountFeedType.USER_PLAYLISTS, checkAt480s)
            assertNotNull("Append must extend 5-min TTL", stillFresh)
            assertEquals(4, stillFresh!!.playlists.size)

            // 2) After cache expiry (t = page2.loadedAtMs + 300s): append WITHOUT basePage throws instead of resetting to page 1.
            nowMs = page2.loadedAtMs + 300_000L
            assertNull(repo.cachedAccountFeed(plugin, AccountFeedType.USER_PLAYLISTS, nowMs))
            val expiredErr = runCatching {
                repo.fetchAccountFeed(plugin, AccountFeedType.USER_PLAYLISTS, append = true, clock = { nowMs })
            }.exceptionOrNull()
            assertTrue("Expired append without basePage must throw IllegalStateException", expiredErr is IllegalStateException)
            assertEquals("列表缓存已过期，请刷新", expiredErr!!.message)
            assertEquals("Expired append without basePage must not silently re-fetch page 1", 2, hits.get())

            // 3) After cache expiry: append WITH matching-revision basePage continues cleanly to page 3 without losing pages 1-2!
            val page3 = repo.fetchAccountFeed(plugin, AccountFeedType.USER_PLAYLISTS, append = true, clock = { nowMs }, basePage = page2)
            assertEquals(3, hits.get())
            assertEquals(3, page3.loadedPage)
            assertFalse(page3.hasMore)
            assertEquals(
                listOf("pl-p1-1", "pl-p1-2", "pl-p2-1", "pl-p2-2", "pl-p3-1", "pl-p3-2"),
                page3.playlists.map { it.id },
            )
            assertEquals(nowMs, page3.loadedAtMs)
            assertNotNull(repo.cachedAccountFeed(plugin, AccountFeedType.USER_PLAYLISTS, nowMs))
        } finally {
            server.shutdown()
        }
    }

    @Test fun personalRadarAutoPrimesToNineSongsAndBatchFetchesEndlessly() = runBlocking {
        val server = MockWebServer()
        val smallHits = java.util.concurrent.atomic.AtomicInteger(0)
        val largeHits = java.util.concurrent.atomic.AtomicInteger(0)
        val flakyHits = java.util.concurrent.atomic.AtomicInteger(0)
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val url = request.requestUrl ?: return MockResponse().setResponseCode(404)
                val page = url.queryParameter("p")?.toIntOrNull() ?: 1
                return when (url.encodedPath) {
                    "/small" -> {
                        smallHits.incrementAndGet()
                        val isEnd = page >= 5
                        val count = if (isEnd) 2 else 3
                        val items = JSONArray().apply {
                            for (i in 1..count) {
                                put(
                                    JSONObject()
                                        .put("id", "small-p$page-$i")
                                        .put("title", "雷达P${page}曲$i")
                                        .put("artist", "歌手$page")
                                        .put("_src", "netease_fm")
                                        .put("_srcOrder", page * 10 + i),
                                )
                            }
                        }
                        MockResponse().setResponseCode(200).setBody(
                            JSONObject().put("isEnd", isEnd).put("data", items).toString(),
                        )
                    }
                    "/large" -> {
                        largeHits.incrementAndGet()
                        val items = JSONArray().apply {
                            for (i in 1..10) {
                                put(
                                    JSONObject()
                                        .put("id", "large-p$page-$i")
                                        .put("title", "大页雷达$i")
                                        .put("artist", "歌手"),
                                )
                            }
                        }
                        MockResponse().setResponseCode(200).setBody(
                            JSONObject().put("isEnd", false).put("data", items).toString(),
                        )
                    }
                    "/flaky" -> {
                        flakyHits.incrementAndGet()
                        if (page == 1) {
                            val items = JSONArray().apply {
                                for (i in 1..3) {
                                    put(JSONObject().put("id", "flaky-$i").put("title", "首屏曲$i").put("artist", "歌手"))
                                }
                            }
                            MockResponse().setResponseCode(200).setBody(
                                JSONObject().put("isEnd", false).put("data", items).toString(),
                            )
                        } else {
                            MockResponse().setResponseCode(500).setBody("""{"error":"transient"}""")
                        }
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val repo = Plugins(isolatedContext(), PluginClient(context))
            fun script(platform: String, endpoint: String) = """
                module.exports = {
                  platform: '$platform',
                  async getPersonalRadar(page) {
                    const res = await fetch(${JSONObject.quote(endpoint)} + '?p=' + page);
                    if (!res.ok) throw new Error('HTTP ' + res.status + ' 临时故障');
                    return await res.json();
                  }
                };
            """.trimIndent()

            assertFalse(repo.importSource(script("RadarSmall", server.url("/small").toString()), "https://example.invalid/radar-small.js").failed)
            assertFalse(repo.importSource(script("RadarLarge", server.url("/large").toString()), "https://example.invalid/radar-large.js").failed)
            assertFalse(repo.importSource(script("RadarFlaky", server.url("/flaky").toString()), "https://example.invalid/radar-flaky.js").failed)

            val smallPlugin = repo.state.value.plugins.first { it.name == "RadarSmall" }
            val largePlugin = repo.state.value.plugins.first { it.name == "RadarLarge" }
            val flakyPlugin = repo.state.value.plugins.first { it.name == "RadarFlaky" }

            // Case A: 3-song pages auto-prime 3 pages -> 9 songs, loadedPage == 3, hasMore == true, private fields preserved.
            val primed = repo.fetchAccountFeed(smallPlugin, AccountFeedType.PERSONAL_RADAR)
            assertEquals(3, smallHits.get())
            assertEquals(3, primed.loadedPage)
            assertTrue(primed.hasMore)
            assertEquals(9, primed.songs.size)
            assertEquals("netease_fm", primed.songs[0].data.optString("_src"))
            assertEquals(11, primed.songs[0].data.optInt("_srcOrder"))
            assertEquals("netease_fm", primed.songs[8].data.optString("_src"))
            assertEquals(33, primed.songs[8].data.optInt("_srcOrder"))

            // Case B: large-page platform (10 songs on page 1) makes ONLY 1 call.
            val large = repo.fetchAccountFeed(largePlugin, AccountFeedType.PERSONAL_RADAR)
            assertEquals(1, largeHits.get())
            assertEquals(1, large.loadedPage)
            assertEquals(10, large.songs.size)
            assertTrue(large.hasMore)

            // Case C: page 1 succeeds (3 songs, isEnd:false), page 2 throws transient error -> keeps page 1 with hasMore=true.
            val flaky = repo.fetchAccountFeed(flakyPlugin, AccountFeedType.PERSONAL_RADAR)
            assertEquals(2, flakyHits.get())
            assertEquals(1, flaky.loadedPage)
            assertEquals(3, flaky.songs.size)
            assertTrue(flaky.hasMore)
            assertNotNull(repo.cachedAccountFeed(flakyPlugin, AccountFeedType.PERSONAL_RADAR))

            // Case D: fetchPersonalRadarBatch fetches uncached page 4 (hasMore=true) and terminal page 5 (hasMore=false).
            val batch4 = repo.fetchPersonalRadarBatch(smallPlugin, 4)
            assertEquals(4, batch4.loadedPage)
            assertTrue(batch4.hasMore)
            assertEquals(3, batch4.songs.size)
            assertEquals("netease_fm", batch4.songs[0].data.optString("_src"))
            assertEquals(41, batch4.songs[0].data.optInt("_srcOrder"))

            val batch5 = repo.fetchPersonalRadarBatch(smallPlugin, 5)
            assertEquals(5, batch5.loadedPage)
            assertFalse(batch5.hasMore)
            assertEquals(2, batch5.songs.size)
            assertEquals(52, batch5.songs[1].data.optInt("_srcOrder"))
        } finally {
            server.shutdown()
        }
    }

    @Test fun playlistSearchTypeEquivalenceDetailMergeAndImportHints() {
        fun pluginWith(metadata: JSONObject) = Plugin(UUID.randomUUID().toString(), "", "", metadata, JSONObject())

        fun searchPlugin(types: List<String>? = null): Plugin {
            val metadata = JSONObject().put("search", true)
            if (types != null) metadata.put("supportedSearchType", JSONArray(types))
            return pluginWith(metadata)
        }

        val playlistOnly = searchPlugin(listOf("music", "playlist"))
        val sheetOnly = searchPlugin(listOf("music", "sheet"))
        val both = searchPlugin(listOf("music", "sheet", "playlist"))
        val omitted = searchPlugin()
        val musicOnly = searchPlugin(listOf("music"))
        val emptyDeclared = searchPlugin(emptyList())

        assertTrue(playlistOnly.supportsSearchType("music"))
        assertTrue(playlistOnly.supportsSearchType("sheet"))
        assertTrue(playlistOnly.supportsSearchType("playlist"))
        assertFalse(playlistOnly.supportsSearchType("artist"))
        assertFalse(playlistOnly.supportsSearchType("album"))

        assertTrue(sheetOnly.supportsSearchType("sheet"))
        assertTrue(sheetOnly.supportsSearchType("playlist"))
        assertFalse(sheetOnly.supportsSearchType("album"))

        assertTrue(both.supportsSearchType("sheet"))
        assertTrue(both.supportsSearchType("playlist"))

        listOf("music", "artist", "album", "sheet", "playlist").forEach {
            assertTrue("omitted supportedSearchType should allow $it", omitted.supportsSearchType(it))
        }

        assertTrue(musicOnly.supportsSearchType("music"))
        assertFalse(musicOnly.supportsSearchType("sheet"))
        assertFalse(musicOnly.supportsSearchType("playlist"))

        assertFalse(emptyDeclared.supportsSearchType("music"))
        assertFalse(emptyDeclared.supportsSearchType("sheet"))
        assertFalse(emptyDeclared.supportsSearchType("playlist"))

        // searchTypeChoices (TV SearchPage + Phone Remote)
        assertEquals(listOf("music", "sheet"), availableSearchTypes(listOf(playlistOnly)).map { it.first })
        assertEquals(listOf("music", "sheet"), availableSearchTypes(listOf(sheetOnly)).map { it.first })
        assertEquals(listOf("music", "sheet"), availableSearchTypes(listOf(both)).map { it.first })
        assertEquals(listOf("music"), availableSearchTypes(listOf(musicOnly)).map { it.first })
        assertEquals(listOf("music", "artist", "album", "sheet"), availableSearchTypes(listOf(omitted)).map { it.first })
        assertEquals(listOf("music", "artist", "album", "sheet"), availableSearchTypes(emptyList()).map { it.first })

        // mergeBrowseDetailMetadata: playlistItem > sheetItem, preserving original non-blank id
        val reqItem = JSONObject().put("id", "pl-orig").put("title", "原始标题").put("extra", "keep")
        val bothResult = JSONObject()
            .put("playlistItem", JSONObject().put("id", "mutated-new").put("title", "新版标题").put("description", "new"))
            .put("sheetItem", JSONObject().put("id", "mutated-old").put("title", "旧版标题").put("description", "old"))
        val mergedBoth = mergeBrowseDetailMetadata("sheet", reqItem, bothResult)
        assertEquals("pl-orig", mergedBoth.getString("id"))
        assertEquals("新版标题", mergedBoth.getString("title"))
        assertEquals("new", mergedBoth.getString("description"))
        assertEquals("keep", mergedBoth.getString("extra"))

        val legacyOnlyResult = JSONObject()
            .put("sheetItem", JSONObject().put("id", "").put("title", "旧版歌单详情"))
        val mergedLegacy = mergeBrowseDetailMetadata("sheet", reqItem, legacyOnlyResult)
        assertEquals("pl-orig", mergedLegacy.getString("id"))
        assertEquals("旧版歌单详情", mergedLegacy.getString("title"))

        val blankIdItem = JSONObject().put("id", "").put("title", "无ID歌单")
        val mergedAdoptedId = mergeBrowseDetailMetadata("sheet", blankIdItem, bothResult)
        assertEquals("mutated-new", mergedAdoptedId.getString("id"))

        val albumReq = JSONObject().put("id", "alb-1").put("title", "专辑原名")
        val albumRes = JSONObject()
            .put("albumInfo", JSONObject().put("description", "专辑简介"))
            .put("albumItem", JSONObject().put("id", "alb-other").put("title", "专辑详情名"))
        val mergedAlbum = mergeBrowseDetailMetadata("album", albumReq, albumRes)
        assertEquals("alb-1", mergedAlbum.getString("id"))
        assertEquals("专辑详情名", mergedAlbum.getString("title"))
        assertEquals("专辑简介", mergedAlbum.getString("description"))

        // importHints: importPlaylist > importMusicSheet, falling back when empty/malformed
        val preferNewHints = pluginWith(JSONObject().put("hints", JSONObject()
            .put("importPlaylist", JSONArray(listOf("新版歌单提示")))
            .put("importMusicSheet", JSONArray(listOf("旧版歌单提示")))
            .put("importMusicItem", JSONArray(listOf("单曲提示")))))
        assertEquals(listOf("新版歌单提示", "单曲提示"), importHints(preferNewHints))

        val emptyNewHints = pluginWith(JSONObject().put("hints", JSONObject()
            .put("importPlaylist", JSONArray().put(JSONObject.NULL).put("   ").put(123))
            .put("importMusicSheet", JSONArray(listOf("旧版兜底提示")))))
        assertEquals(listOf("旧版兜底提示"), importHints(emptyNewHints))

        val malformedNewHints = pluginWith(JSONObject().put("hints", JSONObject()
            .put("importPlaylist", "not-an-array")
            .put("importMusicSheet", JSONArray(listOf("旧版兜底提示")))))
        assertEquals(listOf("旧版兜底提示"), importHints(malformedNewHints))
    }

    @Test fun musicFreeV1PlaylistOnlyPluginEndToEnd() = runBlocking {
        val client = PluginClient(context)
        val repo = Plugins(isolatedContext(), client)
        val script = """
            module.exports = {
              platform: 'PlaylistV1Source',
              version: '1.0.0',
              supportedSearchType: ['music', 'playlist'],
              hints: {
                importPlaylist: ['  粘贴新版歌单链接  '],
                importMusicSheet: ['旧版提示不应覆盖'],
                importMusicItem: ['粘贴单曲链接']
              },
              async search(query, page, type) {
                return {
                  isEnd: true,
                  data: [{ id: 'pl-1', title: query + ':' + type, artist: '精选' }]
                };
              },
              async getHotSearch(type) {
                return ['hot:' + type];
              },
              async getPlaylistInfo(item, page) {
                return {
                  isEnd: true,
                  playlistItem: { id: 'server-rewritten-id', title: '新版歌单详情', description: '来自 getPlaylistInfo', worksNum: 2 },
                  musicList: [
                    { id: 't-1', title: '第一首', artist: '歌手A' },
                    { id: 't-2', title: '第二首', artist: '歌手B' }
                  ]
                };
              },
              async importPlaylist(url) {
                return [{ id: 'imp-1', title: '导入曲目', artist: '歌手C', sourceUrl: url }];
              },
              async getRecommendPlaylistTags() {
                return {
                  pinned: [{ id: 'tag-1', title: '流行' }],
                  data: [{ title: '场景', data: [{ id: 'tag-2', title: '夜晚' }] }]
                };
              },
              async getRecommendPlaylistsByTag(tag, page) {
                return {
                  isEnd: true,
                  data: [{ id: 'rec-' + tag.id, title: '推荐:' + tag.title + ':' + page }]
                };
              }
            };
        """.trimIndent()
        val sync = repo.importSource(script)
        assertFalse(sync.message, sync.failed)
        val plugin = repo.state.value.plugins.single()
        assertEquals(Plugins.CURRENT_METADATA_SCHEMA, plugin.metadata.optInt("metadataSchema", 0))
        assertTrue(plugin.capabilities.has("sheetInfo"))
        assertTrue(plugin.capabilities.has("importSheet"))
        assertTrue(plugin.capabilities.has("recommendTags"))
        assertTrue(plugin.capabilities.has("recommendSheets"))
        assertTrue(plugin.capabilities.recommendations)
        assertTrue(plugin.capabilities.has("hotSearch"))
        assertTrue(plugin.supportsSearchType("sheet"))
        assertTrue(plugin.supportsSearchType("playlist"))
        assertFalse(plugin.supportsSearchType("artist"))
        assertEquals(listOf("music", "sheet"), availableSearchTypes(listOf(plugin)).map { it.first })
        assertEquals(listOf("粘贴新版歌单链接", "粘贴单曲链接"), importHints(plugin))

        val searchResult = client.call(plugin.source, plugin.variables, "search", JSONArray().put("周杰伦").put(1).put("sheet"), plugin.id) as JSONObject
        val firstSheet = searchResult.getJSONArray("data").getJSONObject(0)
        assertEquals("周杰伦:playlist", firstSheet.getString("title"))

        val hotResult = client.call(plugin.source, plugin.variables, "getHotSearch", JSONArray().put("sheet"), plugin.id) as JSONArray
        assertEquals("hot:playlist", hotResult.getString(0))

        val detail = client.call(plugin.source, plugin.variables, "getMusicSheetInfo", JSONArray().put(firstSheet).put(1), plugin.id) as JSONObject
        assertEquals(2, detail.getJSONArray("musicList").length())
        val merged = mergeBrowseDetailMetadata("sheet", firstSheet, detail)
        assertEquals("pl-1", merged.getString("id"))
        assertEquals("新版歌单详情", merged.getString("title"))
        assertEquals("来自 getPlaylistInfo", merged.getString("description"))

        val imported = client.call(plugin.source, plugin.variables, "importMusicSheet", JSONArray().put("https://example.test/pl/99"), plugin.id) as JSONArray
        assertEquals(1, imported.length())
        assertEquals("https://example.test/pl/99", imported.getJSONObject(0).getString("sourceUrl"))
        val importedDirect = client.call(plugin.source, plugin.variables, "importPlaylist", JSONArray().put("https://example.test/pl/100"), plugin.id) as JSONArray
        assertEquals("https://example.test/pl/100", importedDirect.getJSONObject(0).getString("sourceUrl"))

        val tags = client.call(plugin.source, plugin.variables, "getRecommendSheetTags", JSONArray(), plugin.id) as JSONObject
        assertEquals("tag-1", tags.getJSONArray("pinned").getJSONObject(0).getString("id"))

        val recs = client.call(
            plugin.source,
            plugin.variables,
            "getRecommendSheetsByTag",
            JSONArray().put(JSONObject().put("id", "tag-1").put("title", "流行")).put(1),
            plugin.id,
        ) as JSONObject
        assertEquals("推荐:流行:1", recs.getJSONArray("data").getJSONObject(0).getString("title"))
    }

    @Test fun staleMetadataRefreshUpgradesPersistedPlaylistPluginWithoutClobberingTiers() = runBlocking {
        val storage = isolatedContext()
        val script = """
            module.exports = {
              platform: env.getUserVariables().token ? 'Mutated' : 'RefreshedName',
              version: '9.9.9',
              srcUrl: '/relative.js',
              supportedSearchType: ['music', 'playlist'],
              supportedQualities: env.getUserVariables().token ? ['128k', 'hires'] : ['128k'],
              supportedVideoQualities: env.getUserVariables().token ? ['720p', '4k'] : ['720p'],
              hints: { importPlaylist: ['新版提示'] },
              getPlaylistInfo() { return { musicList: [], isEnd: true }; },
              importPlaylist() { return []; },
              getRecommendPlaylistTags() { return { pinned: [], data: [] }; },
              getRecommendPlaylistsByTag() { return { isEnd: true, data: [] }; }
            };
        """.trimIndent()
        val staleMetadata = JSONObject()
            .put("platform", "PinnedPlatform")
            .put("version", "1.2.3")
            .put("srcUrl", "https://example.test/resolved.js")
            .put("supportedQualities", JSONArray(listOf("128k", "hires")))
            .put("supportedVideoQualities", JSONArray(listOf("720p", "4k")))
            .put("supportedSearchType", JSONArray(listOf("music", "playlist")))
            .put("sheetInfo", false)
            .put("importSheet", false)
            .put("recommendTags", false)
            .put("recommendSheets", false)
            .put("search", false)
            .put("media", false)
        val persisted = JSONObject()
            .put("plugins", JSONArray().put(
                JSONObject()
                    .put("id", "persisted-pl-id")
                    .put("url", "https://example.test/plugin.js")
                    .put("source", script)
                    .put("metadata", staleMetadata)
                    .put("variables", JSONObject().put("token", "saved-cookie"))
                    .put("enabled", true)
                    .put("origin", "https://example.test/plugin.js"),
            ))
            .put("subscriptions", JSONArray(listOf("https://example.test/plugin.js")))
            .put("removed", JSONObject())
            .put("subscriptionDescriptions", JSONObject())
        File(storage.filesDir, "plugins.json").writeText(persisted.toString(), Charsets.UTF_8)

        val repo = Plugins(storage, PluginClient(context))
        repo.awaitMetadataRefresh()
        val upgraded = repo.state.value.plugins.single()
        assertEquals(Plugins.CURRENT_METADATA_SCHEMA, upgraded.metadata.optInt("metadataSchema", 0))
        assertTrue(upgraded.capabilities.has("sheetInfo"))
        assertTrue(upgraded.capabilities.has("importSheet"))
        assertTrue(upgraded.capabilities.has("recommendTags"))
        assertTrue(upgraded.capabilities.has("recommendSheets"))
        assertTrue(upgraded.capabilities.recommendations)
        assertTrue(upgraded.supportsSearchType("sheet"))
        assertEquals(listOf("新版提示"), importHints(upgraded))
        // Identity, resolved srcUrl, variable-dependent tiers, and user variables stay intact.
        assertEquals("persisted-pl-id", upgraded.id)
        assertEquals("https://example.test/plugin.js", upgraded.url)
        assertEquals("PinnedPlatform", upgraded.metadata.getString("platform"))
        assertEquals("1.2.3", upgraded.metadata.getString("version"))
        assertEquals("https://example.test/resolved.js", upgraded.metadata.getString("srcUrl"))
        assertEquals("[\"128k\",\"hires\"]", upgraded.metadata.getJSONArray("supportedQualities").toString())
        assertEquals("[\"720p\",\"4k\"]", upgraded.metadata.getJSONArray("supportedVideoQualities").toString())
        assertEquals("saved-cookie", upgraded.variables.getString("token"))
        assertTrue(upgraded.enabled)

        // Persisted to disk so subsequent launches do not need another schema refresh.
        val reloaded = Plugins(storage, PluginClient(context)).state.value.plugins.single()
        assertEquals(Plugins.CURRENT_METADATA_SCHEMA, reloaded.metadata.optInt("metadataSchema", 0))
        assertTrue(reloaded.capabilities.has("sheetInfo"))
    }

    @Test fun readableNotesStripsGithubAlertsAndBlockquotes() {
        val raw = """
            > [!IMPORTANT]
            > **插件开发者请留意**：详见 [插件协议](docs/PLUGIN_API.md)。

            > [!NOTE]
            > 附注行

            ### 新功能
            - 支持 `getPlaylistInfo`
        """.trimIndent()
        val rendered = tv.prism.ui.widgets.readableNotes(raw)
        assertFalse(rendered.contains("[!IMPORTANT]"))
        assertFalse(rendered.contains("[!NOTE]"))
        assertFalse(rendered.contains(">"))
        assertTrue(rendered.contains("插件开发者请留意：详见 插件协议。"))
        assertTrue(rendered.contains("附注行"))
        assertTrue(rendered.contains("新功能"))
        assertTrue(rendered.contains("- 支持 getPlaylistInfo"))

        val blocks = tv.prism.ui.widgets.parseReleaseNoteBlocks(raw)
        assertEquals(4, blocks.size)
        assertEquals(
            tv.prism.ui.widgets.ReleaseNoteBlock.Alert(
                tv.prism.ui.widgets.ReleaseAlertKind.IMPORTANT,
                listOf("**插件开发者请留意**：详见 [插件协议](docs/PLUGIN_API.md)。"),
            ),
            blocks[0],
        )
        assertEquals(
            tv.prism.ui.widgets.ReleaseNoteBlock.Alert(
                tv.prism.ui.widgets.ReleaseAlertKind.NOTE,
                listOf("附注行"),
            ),
            blocks[1],
        )
        assertEquals(tv.prism.ui.widgets.ReleaseNoteBlock.Heading("新功能", 3), blocks[2])
        assertEquals(tv.prism.ui.widgets.ReleaseNoteBlock.Bullet("支持 `getPlaylistInfo`"), blocks[3])

        val withUrl = tv.prism.ui.widgets.readableNotes("详情参考 https://example.test/docs/api 说明")
        assertFalse(withUrl.contains("https://"))
        assertEquals("详情参考 说明", withUrl)

        val dark = tv.prism.ui.widgets.prismColors("obsidian")
        val light = tv.prism.ui.widgets.prismColors("porcelain")
        assertEquals(5, tv.prism.ui.widgets.ReleaseAlertKind.entries.map { it.tint(dark) }.distinct().size)
        assertEquals(5, tv.prism.ui.widgets.ReleaseAlertKind.entries.map { it.tint(light) }.distinct().size)
    }

    @Test fun playbackStallWatchdogDetectsFrozenReadyBufferingAndRespectsSuppressionAndSeek() {
        val watchdog = tv.prism.playback.PlaybackStallWatchdog(
            readyStallMs = 10_000L,
            bufferingStallMs = 15_000L,
            idleStallMs = 4_000L,
            stableProgressResetMs = 15_000L,
        )
        // Normal playback progressing smoothly never triggers.
        assertEquals(
            tv.prism.playback.StallAction.None,
            watchdog.observe("s1", "m1", 10_000L, androidx.media3.common.Player.STATE_READY, true, false, 1_000L),
        )
        assertEquals(
            tv.prism.playback.StallAction.None,
            watchdog.observe("s1", "m1", 140_000L, androidx.media3.common.Player.STATE_READY, true, false, 131_000L),
        )

        // Position freezes at 70% (140_000ms) while STATE_READY & playWhenReady=true:
        // stays None below 10s, then fires Reconnect(140_000ms) at 10s.
        assertEquals(
            tv.prism.playback.StallAction.None,
            watchdog.observe("s1", "m1", 140_000L, androidx.media3.common.Player.STATE_READY, true, false, 140_500L),
        )
        assertEquals(
            tv.prism.playback.StallAction.Reconnect(140_000L),
            watchdog.observe("s1", "m1", 140_000L, androidx.media3.common.Player.STATE_READY, true, false, 141_000L),
        )

        // Reconnect installs a new mediaId for the same song without clearing retry count;
        // if buffering remains stuck for 15s, escalates to Fallback(140_000ms).
        watchdog.reset("s1", "m2", clearRetries = false)
        assertEquals(
            tv.prism.playback.StallAction.None,
            watchdog.observe("s1", "m2", 140_000L, androidx.media3.common.Player.STATE_BUFFERING, true, false, 142_000L),
        )
        assertEquals(
            tv.prism.playback.StallAction.None,
            watchdog.observe("s1", "m2", 140_000L, androidx.media3.common.Player.STATE_BUFFERING, true, false, 156_500L),
        )
        assertEquals(
            tv.prism.playback.StallAction.Fallback(140_000L),
            watchdog.observe("s1", "m2", 140_000L, androidx.media3.common.Player.STATE_BUFFERING, true, false, 157_000L),
        )

        // Sustained progress (>=15s) resets retry count so a later stall gets Reconnect again.
        watchdog.reset("s1", "m3", clearRetries = false)
        assertEquals(
            tv.prism.playback.StallAction.None,
            watchdog.observe("s1", "m3", 140_000L, androidx.media3.common.Player.STATE_READY, true, false, 160_000L),
        )
        assertEquals(
            tv.prism.playback.StallAction.None,
            watchdog.observe("s1", "m3", 156_000L, androidx.media3.common.Player.STATE_READY, true, false, 176_000L),
        )
        assertEquals(
            tv.prism.playback.StallAction.Reconnect(156_000L),
            watchdog.observe("s1", "m3", 156_000L, androidx.media3.common.Player.STATE_READY, true, false, 186_000L),
        )

        // Paused, audio-focus suppressed, or manual seek must not false-trigger.
        watchdog.onSeek(170_000L, 187_000L)
        assertEquals(
            tv.prism.playback.StallAction.None,
            watchdog.observe("s1", "m3", 170_000L, androidx.media3.common.Player.STATE_READY, true, true, 220_000L),
        )
        assertEquals(
            tv.prism.playback.StallAction.None,
            watchdog.observe("s1", "m3", 170_000L, androidx.media3.common.Player.STATE_READY, false, false, 240_000L),
        )

        // Slow network actively growing bufferedPosition during STATE_BUFFERING is NOT a stall.
        val slowWatchdog = tv.prism.playback.PlaybackStallWatchdog(bufferingStallMs = 15_000L)
        assertEquals(
            tv.prism.playback.StallAction.None,
            slowWatchdog.observe("s2", "m1", 50_000L, androidx.media3.common.Player.STATE_BUFFERING, true, false, 1_000L, bufferedPositionMs = 52_000L),
        )
        assertEquals(
            tv.prism.playback.StallAction.None,
            slowWatchdog.observe("s2", "m1", 50_000L, androidx.media3.common.Player.STATE_BUFFERING, true, false, 12_000L, bufferedPositionMs = 56_000L),
        )
        assertEquals(
            tv.prism.playback.StallAction.None,
            slowWatchdog.observe("s2", "m1", 50_000L, androidx.media3.common.Player.STATE_BUFFERING, true, false, 22_000L, bufferedPositionMs = 60_000L),
        )
        // Once both playback and bufferedPosition stop advancing for 15s, Reconnect fires.
        assertEquals(
            tv.prism.playback.StallAction.Reconnect(50_000L),
            slowWatchdog.observe("s2", "m1", 50_000L, androidx.media3.common.Player.STATE_BUFFERING, true, false, 37_000L, bufferedPositionMs = 60_000L),
        )

        // Unexpected drop to STATE_IDLE (reporting position 0) must preserve the 140s breakpoint.
        val idleWatchdog = tv.prism.playback.PlaybackStallWatchdog(idleStallMs = 4_000L)
        assertEquals(
            tv.prism.playback.StallAction.None,
            idleWatchdog.observe("s3", "m1", 10_000L, androidx.media3.common.Player.STATE_READY, true, false, 1_000L),
        )
        assertEquals(
            tv.prism.playback.StallAction.None,
            idleWatchdog.observe("s3", "m1", 140_000L, androidx.media3.common.Player.STATE_READY, true, false, 131_000L),
        )
        assertEquals(
            tv.prism.playback.StallAction.None,
            idleWatchdog.observe("s3", "m1", 0L, androidx.media3.common.Player.STATE_IDLE, true, false, 133_000L),
        )
        assertEquals(
            tv.prism.playback.StallAction.Reconnect(140_000L),
            idleWatchdog.observe("s3", "m1", 0L, androidx.media3.common.Player.STATE_IDLE, true, false, 135_000L),
        )
    }

    @Test fun structuredLyricsParseSegmentsRomanizationVoiceAndOverlaps() {
        fun seg(start: Any, text: String, end: Any? = null): JSONObject = JSONObject().apply {
            put("start", start)
            put("text", text)
            if (end != null) put("end", end)
        }

        // 1) Finalized MusicFree 1.0.1 contract: word-timed segments, whitespace preservation,
        //    negative start drop, non-monotonic segment degradation, invalid start drop,
        //    supportingLines dedup, voice, and isBackground.
        val rawLines = JSONArray()
            .put(
                JSONObject()
                    .put("start", 1000)
                    .put("end", 2500)
                    .put("original", JSONArray().put(seg(1000, "Hello ", 1600)).put(seg(1600, "world", 2500)))
                    .put("translation", "你好世界")
                    .put("romanization", "he lo wo rld"),
            )
            .put(
                JSONObject()
                    .put("start", 0)
                    .put("end", 500)
                    .put("original", "Opening")
                    .put("translation", "Opening")
                    .put("romanization", JSONArray().put(seg(0, "o ")).put(seg(200, "pen"))),
            )
            // Negative start must be dropped (not clamped to 0ms) per MusicFree 1.0.1 validation.
            .put(
                JSONObject()
                    .put("start", -250)
                    .put("end", 500)
                    .put("original", "negative-start-dropped"),
            )
            // end < start ignores end; non-monotonic segment start (3000 < 3500) degrades words = null while keeping "BA".
            .put(
                JSONObject()
                    .put("start", 3000)
                    .put("end", 2000)
                    .put("original", JSONArray().put(seg(3500, "B")).put(seg(3000, "A"))),
            )
            .put(
                JSONObject()
                    .put("start", 4000)
                    .put("original", JSONArray().put(seg("bad", "Good ")).put(seg(4200, "fallback")))
                    .put("translation", JSONArray().put(seg(4000, "译")).put(seg(4200, "文"))),
            )
            // Invalid start lines must be dropped cleanly.
            .put(JSONObject().put("start", "5000").put("original", "string-start-dropped"))
            .put(JSONObject().put("start", "NaN").put("original", "nan-string-dropped"))
            .put(JSONObject().put("start", true).put("original", "bool-start-dropped"))
            .put(JSONObject().put("original", "missing-start-dropped"))
            // Overlapping & identical-start duet lines + background harmony.
            .put(JSONObject().put("start", 6000).put("end", 7500).put("voice", "v1").put("original", "男声主唱"))
            .put(JSONObject().put("start", 6000).put("end", 7800).put("voice", "v2").put("original", "女声对唱"))
            .put(JSONObject().put("start", 6200).put("end", 8000).put("voice", "v1").put("isBackground", true).put("original", "(和声垫音)"))

        val parsed = Lyrics.parseStructured(rawLines)
        assertEquals(7, parsed.size)

        val opening = parsed[0]
        assertEquals(0L, opening.timeMs)
        assertEquals(500L, opening.endMs)
        assertEquals("Opening", opening.text)
        assertEquals("o pen", opening.romanization)
        assertEquals(listOf("o pen"), opening.supportingLines)

        // Word-timed original preserves whitespace and explicit line.end -> knownEndMs.
        val hello = parsed[1]
        assertEquals(1000L, hello.timeMs)
        assertEquals(2500L, hello.endMs)
        assertEquals(2500L, hello.knownEndMs)
        assertEquals("Hello world", hello.text)
        assertEquals(
            listOf(LyricWord(1000L, "Hello ", 1600L), LyricWord(1600L, "world", 2500L)),
            hello.words,
        )
        assertEquals(listOf("你好世界", "he lo wo rld"), hello.supportingLines)

        // end < start ignores end; out-of-order segment timing degrades words to null while keeping joined text.
        val ordered = parsed[2]
        assertEquals(3000L, ordered.timeMs)
        assertNull(ordered.endMs)
        assertEquals("BA", ordered.text)
        assertNull(ordered.words)

        // Invalid segment timestamp degrades words = null while keeping joined text and segment-array translation.
        val degraded = parsed[3]
        assertEquals(4000L, degraded.timeMs)
        assertEquals("Good fallback", degraded.text)
        assertNull(degraded.words)
        assertEquals("译文", degraded.translation)
        assertEquals(listOf("译文"), degraded.supportingLines)

        // Identical-start duet lines and background vocals remain distinct and stably ordered.
        assertEquals(6000L, parsed[4].timeMs)
        assertEquals("v1", parsed[4].voice)
        assertFalse(parsed[4].isBackground)
        assertEquals("男声主唱", parsed[4].text)
        assertEquals(6000L, parsed[5].timeMs)
        assertEquals("v2", parsed[5].voice)
        assertFalse(parsed[5].isBackground)
        assertEquals("女声对唱", parsed[5].text)
        assertEquals(6200L, parsed[6].timeMs)
        assertEquals("v1", parsed[6].voice)
        assertTrue(parsed[6].isBackground)
        assertEquals("(和声垫音)", parsed[6].text)

        // 2) Background active-line behavior (MusicFree 1.0.1 activeLine parity):
        //    background lines never become lineIndexAt, intro-only bg returns -1, and all-bg normalizes to main.
        val bgTimeline = Lyrics.parseStructured(
            JSONArray()
                .put(JSONObject().put("start", 500).put("original", "(intro)").put("isBackground", true))
                .put(JSONObject().put("start", 1000).put("end", 10_000).put("original", "A"))
                .put(JSONObject().put("start", 3000).put("end", 4000).put("original", "(bg1)").put("isBackground", true))
                .put(JSONObject().put("start", 5000).put("end", 8000).put("original", "B"))
                .put(JSONObject().put("start", 9000).put("end", 9500).put("original", "(bg2)").put("isBackground", true))
                .put(JSONObject().put("start", 20_000).put("original", "C")),
        )
        assertEquals(-1, bgTimeline.lineIndexAt(700L))
        assertEquals(1, bgTimeline.lineIndexAt(1000L))
        assertEquals(1, bgTimeline.lineIndexAt(3500L))
        assertEquals(3, bgTimeline.lineIndexAt(5000L))
        assertEquals(3, bgTimeline.lineIndexAt(9200L))
        assertEquals(5, bgTimeline.lineIndexAt(20_000L))

        val allBg = Lyrics.parseStructured(
            JSONArray()
                .put(JSONObject().put("start", 1000).put("original", "全背景一").put("isBackground", true))
                .put(JSONObject().put("start", 2000).put("original", "全背景二").put("isBackground", true)),
        )
        assertTrue(allBg.none { it.isBackground })
        assertEquals(0, allBg.lineIndexAt(1200L))

        // 3) Hybrid top-level translation/romanization: 300ms 1-to-1 greedy LRC + plain-text ordinal + skip isBackground.
        val hybridBase = JSONArray()
            .put(JSONObject().put("start", 1000).put("original", "对唱甲"))
            .put(JSONObject().put("start", 1000).put("original", "对唱乙"))
            .put(JSONObject().put("start", 1500).put("original", "(和声)").put("isBackground", true))
            .put(JSONObject().put("start", 2000).put("original", "第二句"))
        val hybrid = Lyrics.parseStructured(
            lines = hybridBase,
            translation = "[00:01.00]甲译\n[00:01.00]乙译\n[00:02.26]300ms内命中\n[00:05.00]太远不匹配",
            romanization = "dui chang jia\ndui chang yi\ndi er ju",
        )
        assertEquals(4, hybrid.size)
        assertEquals("甲译", hybrid[0].translation)
        assertEquals("dui chang jia", hybrid[0].romanization)
        assertEquals("乙译", hybrid[1].translation)
        assertEquals("dui chang yi", hybrid[1].romanization)
        assertNull(hybrid[2].translation)
        assertNull(hybrid[2].romanization)
        assertEquals("300ms内命中", hybrid[3].translation)
        assertEquals("di er ju", hybrid[3].romanization)

        // When ANY line already provides per-line translation, top-level translation must NOT override/overlay.
        val perLineTrans = JSONArray()
            .put(JSONObject().put("start", 1000).put("original", "第一句").put("translation", "行内译文"))
            .put(JSONObject().put("start", 2000).put("original", "第二句"))
        val noOverride = Lyrics.parseStructured(
            lines = perLineTrans,
            translation = "[00:01.00]不应覆盖\n[00:02.00]不应补齐",
            romanization = "[00:01.05]di yi ju",
        )
        assertEquals("行内译文", noOverride[0].translation)
        assertNull(noOverride[1].translation)
        assertEquals("di yi ju", noOverride[0].romanization)

        // Top-level LRC Lyrics.parse also aligns romanization alongside translation.
        val lrcWithRoma = Lyrics.parse(
            raw = "[00:01.00]夜空",
            translation = "[00:01.05]Night sky",
            romanization = "[00:01.08]ye kong",
        )
        assertEquals(listOf("Night sky", "ye kong"), lrcWithRoma.single().supportingLines)

        // 4) Empty / all-invalid / >3000-line arrays return emptyList() so LyricPayload falls back cleanly to rawLrc;
        //    lines-only LyricPayload (blank text) still reports hasContent == true.
        assertTrue(Lyrics.parseStructured(null).isEmpty())
        assertTrue(Lyrics.parseStructured(JSONArray()).isEmpty())
        val overMaxLines = JSONArray().apply {
            repeat(3001) { idx -> put(JSONObject().put("start", idx * 100).put("original", "L$idx")) }
        }
        assertTrue(Lyrics.parseStructured(overMaxLines).isEmpty())
        assertTrue(
            Lyrics.parseStructured(
                JSONArray()
                    .put(JSONObject().put("start", "invalid").put("original", "x"))
                    .put(JSONObject().put("start", 1000).put("original", "   ")),
            ).isEmpty(),
        )
        val fallbackPayload = LyricPayload(
            text = "[00:01.00]回退原文",
            timedLines = Lyrics.parseStructured(JSONArray()).takeIf { it.isNotEmpty() },
        )
        assertTrue(fallbackPayload.hasContent)
        assertEquals(listOf("回退原文"), fallbackPayload.lines().map { it.text })

        val linesOnlyPayload = LyricPayload(text = "", timedLines = parsed)
        assertTrue(linesOnlyPayload.hasContent)
        assertEquals(parsed, linesOnlyPayload.lines())
        assertFalse(LyricPayload(text = "", timedLines = null).hasContent)
    }

    @Test fun pluginRuntimeExposesFrozenStructuredLyricCapabilityAndLargeIpcPayload() = runBlocking {
        val repo = Plugins(isolatedContext(), PluginClient(context))
        val script = """
            'use strict';
            var loadCap = !!(env && env.capabilities && env.capabilities.structuredLyric === true);
            var windowCap = !!(window.env && window.env.capabilities && window.env.capabilities.structuredLyric === true);
            // Defensive assignment in strict mode must NOT throw (MusicFree 1.0.1 parity) and must NOT overwrite.
            env.capabilities = env.capabilities || {};
            env.capabilities = { structuredLyric: false };
            try { env.capabilities.structuredLyric = false; } catch (_) {}
            var frozenAtLoad = !!(env && env.capabilities && env.capabilities.structuredLyric === true);

            module.exports = {
              platform: 'StructuredLyricRuntimeTest',
              getLyric(song) {
                env.capabilities = { structuredLyric: false };
                try { env.capabilities.structuredLyric = false; } catch (_) {}
                var callCap = !!(env && env.capabilities && env.capabilities.structuredLyric === true);
                if (song && song.id === 'large-ipc') {
                  var big = [];
                  for (var i = 0; i < 1200; i++) {
                    var t = i * 1000;
                    big.push({
                      start: t,
                      end: t + 900,
                      voice: i % 2 === 0 ? 'lead' : 'duet',
                      original: [
                        { start: t, end: t + 200, text: '大型歌词第' + i + '行 ' },
                        { start: t + 200, end: t + 450, text: '分段二 ' },
                        { start: t + 450, end: t + 700, text: '分段三 ' },
                        { start: t + 700, end: t + 900, text: '分段四' }
                      ],
                      translation: '大载荷译文行' + i,
                      romanization: 'da zai he yin yi ' + i
                    });
                  }
                  return { lines: big };
                }
                return {
                  lines: [
                    {
                      start: 1000,
                      end: 2400,
                      voice: 'lead',
                      original: [
                        { start: 1000, end: 1700, text: 'Load:' + loadCap + ' ' },
                        { start: 1700, end: 2400, text: 'Frozen:' + (windowCap && frozenAtLoad && callCap) }
                      ],
                      translation: '纯结构化无rawLrc',
                      romanization: 'chun jie gou hua'
                    }
                  ]
                };
              }
            };
        """.trimIndent()

        assertFalse(repo.importSource(script, "https://example.invalid/structured-lyric.js").failed)
        val plugin = repo.state.value.plugins.first { it.name == "StructuredLyricRuntimeTest" }
        assertTrue(plugin.capabilities.has("lyric"))

        // 1) lines-only response (no rawLrc) with frozen env.capabilities.structuredLyric verified at load & call time.
        val smallResp = repo.client.call(
            plugin.source,
            plugin.variables,
            "getLyric",
            JSONArray().put(JSONObject().put("id", "lines-only").put("title", "结构化曲目")),
            plugin.id,
        ) as JSONObject
        assertEquals("", smallResp.optString("rawLrc"))
        val smallLines = Lyrics.parseStructured(
            smallResp.optJSONArray("lines"),
            smallResp.optString("translation"),
            smallResp.optString("romanization"),
        )
        assertEquals(1, smallLines.size)
        assertEquals("Load:true Frozen:true", smallLines[0].text)
        assertEquals(2, smallLines[0].words?.size)
        assertEquals("lead", smallLines[0].voice)
        assertEquals(listOf("纯结构化无rawLrc", "chun jie gou hua"), smallLines[0].supportingLines)
        assertTrue(LyricPayload(text = "", timedLines = smallLines).hasContent)

        // 2) >160 KB structured lyric payload (> 128 KB Binder spill threshold) travels cleanly through IPC.
        val largeResp = repo.client.call(
            plugin.source,
            plugin.variables,
            "getLyric",
            JSONArray().put(JSONObject().put("id", "large-ipc").put("title", "大载荷曲目")),
            plugin.id,
        ) as JSONObject
        val serializedSize = largeResp.toString().length
        assertTrue("Expected >160 KiB IPC payload, got $serializedSize chars", serializedSize > 160 * 1024)

        val largeLines = Lyrics.parseStructured(largeResp.optJSONArray("lines"))
        assertEquals(1200, largeLines.size)
        assertEquals(0L, largeLines.first().timeMs)
        assertEquals("大型歌词第0行 分段二 分段三 分段四", largeLines.first().text)
        assertEquals(4, largeLines.first().words?.size)
        assertEquals("lead", largeLines.first().voice)
        assertEquals(listOf("大载荷译文行0", "da zai he yin yi 0"), largeLines.first().supportingLines)

        assertEquals(1_199_000L, largeLines.last().timeMs)
        assertEquals("大型歌词第1199行 分段二 分段三 分段四", largeLines.last().text)
        assertEquals("duet", largeLines.last().voice)
        assertEquals(listOf("大载荷译文行1199", "da zai he yin yi 1199"), largeLines.last().supportingLines)
    }

    @Test fun mediaSessionMetadataAlbumTitleSessionActivityAndAppMusicFilter() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val id = "session-media-${UUID.randomUUID()}"
        val rootDir = File(context.cacheDir, id).apply { mkdirs() }
        val filesDir = File(rootDir, "files").apply { mkdirs() }
        val cacheDir = File(rootDir, "cache").apply { mkdirs() }
        val touchedPrefs = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir(): File = filesDir
            override fun getCacheDir(): File = cacheDir
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int) =
                context.getSharedPreferences("$id-$name".also(touchedPrefs::add), mode)
        }
        val isolatedLibrary = MusicLibrary(storage)
        val isolatedPlugins = Plugins(storage, PluginClient(context))
        val searchPrefs = storage.getSharedPreferences("search", MODE_PRIVATE)

        val server = MockWebServer()
        server.enqueue(MockResponse().setHeader("Content-Type", "audio/wav").setBody(Buffer().write(wave(2))))
        server.start()

        val songWithAlbum = Song(
            "fixture",
            JSONObject().put("id", "alb-1").put("title", "专辑测试曲")
                .put("artist", "测试歌手").put("album", "  测试专辑  "),
        )
        val blankAlbumSong = Song(
            "fixture",
            JSONObject().put("id", "alb-2").put("title", "无专辑曲")
                .put("artist", "测试歌手").put("album", "   "),
        )
        val localWithAlbum = Song(
            "local",
            JSONObject().put("id", "loc-1").put("title", "本地曲")
                .put("artist", "本地歌手").put("album", "  本地专辑  "),
        )
        val streamUrl = server.url("/tone.wav").toString()
        val onlineItem = audioMediaItem(songWithAlbum, JSONObject().put("url", streamUrl))
        assertEquals("测试专辑", onlineItem.mediaMetadata.albumTitle?.toString())
        assertNull(audioMediaItem(blankAlbumSong, JSONObject().put("url", streamUrl)).mediaMetadata.albumTitle)
        assertEquals("本地专辑", songMediaMetadata(localWithAlbum).albumTitle?.toString())
        assertNull(songMediaMetadata(blankAlbumSong).albumTitle)

        // PackageManager exposes the APP_MUSIC category declared for MainActivity.
        val musicCategoryIntent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_APP_MUSIC)
            .setPackage(context.packageName)
        @Suppress("DEPRECATION")
        val musicActivities = context.packageManager.queryIntentActivities(musicCategoryIntent, 0)
        assertTrue(
            "Expected MainActivity to match CATEGORY_APP_MUSIC",
            musicActivities.any { it.activityInfo?.name == MainActivity::class.java.name },
        )

        var controllerFuture: ListenableFuture<MediaController>? = null
        var mediaController: MediaController? = null
        val launched = mutableListOf<MainActivity>()
        val mainCreatedCount = AtomicInteger(0)
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        val injector = ActivityLifecycleCallback { act: Activity, stage: Stage ->
            if (stage == Stage.PRE_ON_CREATE && act is MainActivity) {
                mainCreatedCount.incrementAndGet()
                act.searchPreferences = searchPrefs
                act.library = isolatedLibrary
                act.plugins = isolatedPlugins
            }
        }
        monitor.addLifecycleCallback(injector)

        suspend fun awaitCondition(label: String, check: () -> Boolean) {
            withTimeout(15_000) {
                while (true) {
                    var matched = false
                    instrumentation.runOnMainSync { matched = check() }
                    if (matched) return@withTimeout
                    delay(40)
                }
            }
        }

        try {
            instrumentation.runOnMainSync {
                controllerFuture = MediaController.Builder(
                    context,
                    SessionToken(context, ComponentName(context, PlaybackService::class.java)),
                ).buildAsync()
            }
            val controller = controllerFuture!!.get(15, TimeUnit.SECONDS)
            mediaController = controller

            instrumentation.runOnMainSync {
                controller.setMediaItem(onlineItem)
                controller.prepare()
            }
            awaitCondition("PlaybackService preserves albumTitle across IPC") {
                controller.currentMediaItem?.mediaMetadata?.albumTitle?.toString() == "测试专辑"
            }
            val sessionPendingIntent = requireNotNull(controller.sessionActivity)

            // 1) Warm return via MediaSession.sessionActivity routes through onNewIntent on the existing instance.
            val warmActivity = instrumentation.startActivitySync(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as MainActivity
            launched += warmActivity
            awaitCondition("warmActivity ready & connected") {
                warmActivity.appReady && warmActivity.controller != null
            }
            assertEquals(1, mainCreatedCount.get())

            instrumentation.runOnMainSync {
                warmActivity.resumeStore = ResumeStore(storage)
                warmActivity.pinnedSources = PinnedSources(storage)
                warmActivity.page = "settings"
                warmActivity.playerOpen = false
                warmActivity.playerScreenOff = false
                warmActivity.activeMv = null
                warmActivity.queue = listOf(songWithAlbum)
                warmActivity.queueIndex = 0
            }

            sessionPendingIntent.send()
            awaitCondition("sessionActivity opens player on warm instance") {
                warmActivity.playerOpen && !warmActivity.playerScreenOff
            }
            assertEquals(1, mainCreatedCount.get())
            assertFalse(warmActivity.isFinishing || warmActivity.isDestroyed)

            // 2) Screen-off wake via sessionActivity clears black curtain and keeps player open.
            instrumentation.runOnMainSync {
                warmActivity.playerScreenOff = true
                warmActivity.playerOpen = true
            }
            sessionPendingIntent.send()
            awaitCondition("sessionActivity wakes player from screen-off") {
                !warmActivity.playerScreenOff && warmActivity.playerOpen
            }

            // 3) Empty-queue guard prevents opening an empty player screen.
            instrumentation.runOnMainSync {
                warmActivity.queue = emptyList()
                warmActivity.queueIndex = -1
                warmActivity.playerOpen = false
                warmActivity.playerScreenOff = false
            }
            sessionPendingIntent.send()
            delay(450)
            instrumentation.runOnMainSync {
                assertFalse("Empty queue must not open player", warmActivity.playerOpen)
            }

            instrumentation.runOnMainSync {
                warmActivity.exitingAfterResumeSave = true
                warmActivity.finish()
            }
            awaitCondition("warmActivity destroyed before cold start") { warmActivity.isDestroyed }

            // 4) Cold start with OPEN_PLAYER intent restores straight to the player once appReady flips.
            instrumentation.runOnMainSync {
                ActiveQueue.songs = listOf(songWithAlbum)
                ActiveQueue.index = 0
            }
            val coldIntent = Intent(context, MainActivity::class.java).apply {
                action = ACTION_OPEN_PLAYER
                putExtra(EXTRA_OPEN_PLAYER, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }
            val coldActivity = instrumentation.startActivitySync(coldIntent) as MainActivity
            launched += coldActivity
            awaitCondition("coldActivity ready with playerOpen") {
                coldActivity.appReady && coldActivity.playerOpen && !coldActivity.playerScreenOff
            }
            assertEquals(2, mainCreatedCount.get())
        } finally {
            monitor.removeLifecycleCallback(injector)
            instrumentation.runOnMainSync {
                mediaController?.stop()
                mediaController?.clearMediaItems()
                controllerFuture?.let { MediaController.releaseFuture(it) }
                ActiveQueue.attempt.clear()
                ActiveQueue.songs = emptyList()
                ActiveQueue.index = -1
                launched.forEach { act ->
                    if (!act.isDestroyed) {
                        act.exitingAfterResumeSave = true
                        act.finish()
                    }
                }
            }
            touchedPrefs.forEach { name -> runCatching { context.deleteSharedPreferences(name) } }
            runCatching { rootDir.deleteRecursively() }
            runCatching { server.shutdown() }
        }
    }

    @Test fun resumeSignatureDetectsMiddleReorderAndRemoteMemoTracksFeedVersion() = runBlocking {
        val isolatedDir = File(context.cacheDir, "resume-sig-${UUID.randomUUID()}").apply { mkdirs() }
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = isolatedDir
        }
        val client = PluginClient(context)
        suspend fun awaitResume(check: () -> Boolean) {
            withTimeout(5_000) {
                while (!check()) delay(25)
            }
        }
        try {
            // 1. ResumeStore periodic signature detects middle-queue reorder & sliding 80-item radioRecent window
            val resumeStore = ResumeStore(storage)
            val s1 = Song("p", JSONObject().put("id", "1").put("title", "S1"))
            val s2 = Song("p", JSONObject().put("id", "2").put("title", "S2"))
            val s3 = Song("p", JSONObject().put("id", "3").put("title", "S3"))
            val s4 = Song("p", JSONObject().put("id", "4").put("title", "S4"))
            val recentWindow1 = (1..80).map { "r-$it" }
            resumeStore.enqueueWrite(tv.prism.playback.PlaybackResume(listOf(s1, s2, s3, s4), 0, 12_000L, radio = true, radioRecent = recentWindow1))
            awaitResume { resumeStore.read()?.songs?.map { it.title } == listOf("S1", "S2", "S3", "S4") }

            val paused = resumeStore.read()!!
            resumeStore.enqueueWrite(paused.copy(wasPlaying = true))
            awaitResume { resumeStore.read()?.wasPlaying == true }
            resumeStore.enqueueWrite(paused)
            awaitResume { resumeStore.read()?.wasPlaying == false }

            // Reorder middle tracks (S2 <-> S3) while keeping size=4, index=0, first=S1, last=S4, position=12_000L identical
            resumeStore.enqueueWrite(tv.prism.playback.PlaybackResume(listOf(s1, s3, s2, s4), 0, 12_000L, radio = true, radioRecent = recentWindow1))
            awaitResume { resumeStore.read()?.songs?.map { it.title } == listOf("S1", "S3", "S2", "S4") }

            // Slide 80-entry radioRecent window while keeping size=80 identical
            val recentWindow2 = (2..81).map { "r-$it" }
            resumeStore.enqueueWrite(tv.prism.playback.PlaybackResume(listOf(s1, s3, s2, s4), 0, 12_000L, radio = true, radioRecent = recentWindow2))
            awaitResume { resumeStore.read()?.radioRecent?.lastOrNull() == "r-81" }

            // 2. PhoneRemoteSnapshot memo invalidates immediately when accountFeedStateVersion advances
            val plugins = Plugins(storage, client)
            val feedOnlyScript = """
                module.exports = {
                    platform: '无AccountInfo云歌单源',
                    version: '1.0.0',
                    userVariables: [{ key: 'cookie', name: 'Cookie' }],
                    async getUserPlaylists() { return { isEnd: true, data: [] }; },
                    async getMusicSheetInfo() { return { isEnd: true, musicList: [] }; },
                    async search() { return { isEnd: true, data: [] }; }
                };
            """.trimIndent()
            val imported = plugins.importSource(feedOnlyScript)
            assertFalse(imported.failed)
            val pluginId = plugins.state.value.plugins.single().id

            val memo = tv.prism.remote.PhoneSnapshotMemo()
            fun snapshotSourcesJson(): JSONObject {
                val snap = tv.prism.remote.PhoneRemoteSnapshot(memo)
                snap.sources(plugins, importTarget = "", importCapableCount = 0, replacement = null, partyMode = false)
                return JSONObject(snap.encode()).getJSONArray("sources").getJSONObject(0)
            }

            val beforeConfirm = snapshotSourcesJson()
            assertFalse(beforeConfirm.getBoolean("accountFeedReady"))
            assertTrue(beforeConfirm.getBoolean("accountFeedNeedsLogin"))

            // Confirming session mutates accountFeeds.stateVersion without mutating PluginsState or cachedAccountInfo
            plugins.markAccountFeedSessionConfirmed(pluginId)
            val afterConfirm = snapshotSourcesJson()
            assertTrue("Memoized sources snapshot must reflect READY after session confirmation", afterConfirm.getBoolean("accountFeedReady"))
            assertFalse(afterConfirm.getBoolean("accountFeedNeedsLogin"))

            plugins.clearAccountFeeds(pluginId)
            val afterClear = snapshotSourcesJson()
            assertFalse("Memoized sources snapshot must revert after clearing feeds", afterClear.getBoolean("accountFeedReady"))
            assertTrue(afterClear.getBoolean("accountFeedNeedsLogin"))
        } finally {
            runCatching { isolatedDir.deleteRecursively() }
        }
    }

    @Test fun recommendationChoicesPrioritizesPinnedFillsScenesAndKeepsOverflowPinnedAtTop() = runBlocking {
        fun tag(id: String, title: String) = JSONObject().put("id", id).put("title", title)
        val unpinnedPool = listOf(
            tag("zh", "华语"),
            tag("en", "欧美"),
            tag("night", "睡前助眠"),
            tag("focus", "安静学习"),
            tag("relax", "轻松治愈"),
            tag("rock", "摇滚"),
        )

        // 1. No pinned tags (pinnedCount = 0): preserves the 3 built-in scenes [放松, 专注, 夜晚]
        val noPinned = Discovery.recommendationChoices(unpinnedPool, pinnedCount = 0)
        assertEquals(listOf("放松", "专注", "夜晚"), noPinned.take(3).map { it.first })
        assertEquals(listOf("relax", "focus", "night"), noPinned.take(3).map { it.second.optString("id") })
        assertEquals(listOf("华语", "欧美", "摇滚"), noPinned.drop(3).map { it.first })

        // 2. 1 pinned tag: pinned keeps original title in slot 1, scenes fill remaining 2 quick slots
        val onePinnedTags = listOf(tag("hot", "热门推荐")) + unpinnedPool
        val onePinned = Discovery.recommendationChoices(onePinnedTags, pinnedCount = 1)
        assertEquals(listOf("热门推荐", "放松", "专注"), onePinned.take(3).map { it.first })
        assertEquals("睡前助眠", onePinned.first { it.second.optString("id") == "night" }.first)

        // 3. Pinned tag named "放松" does not duplicate "放松" via scene filler
        val relaxPinnedTags = listOf(tag("p-relax", "放松")) + unpinnedPool
        val relaxPinned = Discovery.recommendationChoices(relaxPinnedTags, pinnedCount = 1)
        assertEquals(listOf("放松", "专注", "夜晚"), relaxPinned.take(3).map { it.first })
        assertEquals("p-relax", relaxPinned[0].second.optString("id"))

        // 4. 3 pinned tags (#16): all 3 quick slots show plugin pinned titles; unpinned tags keep original titles
        val threePinnedTags = listOf(
            tag("p1", "热门推荐"),
            tag("p2", "热门新碟"),
            tag("p3", "热门歌手"),
        ) + unpinnedPool
        val threePinned = Discovery.recommendationChoices(threePinnedTags, pinnedCount = 3)
        assertEquals(listOf("热门推荐", "热门新碟", "热门歌手"), threePinned.take(3).map { it.first })
        assertEquals(listOf("华语", "欧美", "睡前助眠", "安静学习", "轻松治愈", "摇滚"), threePinned.drop(3).map { it.first })

        // 5. >3 pinned tags + live DiscoverySession.loadRecommendationTags deduplication:
        //    first 3 on quick strip, overflow pinned items stay right at top of "全部分类" popup
        val isolatedDir = File(context.cacheDir, "pinned-tags-${UUID.randomUUID()}").apply { mkdirs() }
        val storage = object : ContextWrapper(context) {
            override fun getFilesDir() = isolatedDir
        }
        val script = """
            module.exports = {
                platform: '置顶分类测试源',
                version: '1.0.0',
                async getRecommendPlaylistTags() {
                    return {
                        pinned: [
                            { id: 'p1', title: '流行' },
                            { id: 'p2', title: '摇滚' },
                            { id: 'p3', title: '民谣' },
                            { id: 'p4', title: '电子' },
                            { id: 'p5', title: '轻音乐' },
                            { id: 'p1', title: '重复流行' }
                        ],
                        data: [
                            {
                                title: '场景与语种',
                                data: [
                                    { id: 'p4', title: '普通组里的电子' },
                                    { id: 'd1', title: '轻松治愈' },
                                    { id: 'd2', title: '华语经典' }
                                ]
                            }
                        ]
                    };
                },
                async getRecommendPlaylistsByTag() { return { isEnd: true, data: [] }; },
                async getPlaylistInfo() { return { isEnd: true, musicList: [] }; },
                async search() { return { isEnd: true, data: [] }; }
            };
        """.trimIndent()
        val sha = java.security.MessageDigest.getInstance("SHA-256")
            .digest(script.toByteArray())
            .joinToString("") { "%02x".format(it) }
        try {
            val client = PluginClient(context)
            val plugins = Plugins(storage, client)
            assertFalse(plugins.importSource(script).failed)
            val plugin = plugins.state.value.plugins.single()
            val session = tv.prism.catalog.DiscoverySession(storage, this) { client }
            session.prepareTags(plugin)
            assertEquals(5, session.recommendationPinnedCount)
            val choices = Discovery.recommendationChoices(session.recommendationTags, session.recommendationPinnedCount)
            assertEquals(listOf("流行", "摇滚", "民谣"), choices.take(3).map { it.first })
            assertEquals(listOf("电子", "轻音乐", "轻松治愈", "华语经典"), choices.drop(3).map { it.first })
        } finally {
            File(context.filesDir, "plugin-sources/$sha.js").delete()
            runCatching { isolatedDir.deleteRecursively() }
        }
    }

    @Test fun resolveCollectionArtworksFollowsCollageThresholdAndPriority() {
        fun song(id: String, artwork: String = "", coverImg: String = "") = Song(
            pluginId = "test",
            data = JSONObject().put("id", id).put("title", "曲目$id").apply {
                if (artwork.isNotEmpty()) put("artwork", artwork)
                if (coverImg.isNotEmpty()) put("coverImg", coverImg)
            },
        )

        val u1 = "https://img.example.test/1.jpg"
        val u2 = "http://img.example.test/2.jpg"
        val u3 = "content://media/external/audio/albumart/3"
        val u4 = "https://img.example.test/4.jpg"
        val u5 = "https://img.example.test/5.jpg"
        val explicit = "https://img.example.test/explicit.jpg"

        // URL validation matches MusicArtwork schemes
        assertTrue(isValidArtworkUrl(u1))
        assertTrue(isValidArtworkUrl(u2))
        assertTrue(isValidArtworkUrl(u3))
        assertTrue(isValidArtworkUrl("  $u1  "))
        assertFalse(isValidArtworkUrl(""))
        assertFalse(isValidArtworkUrl("   "))
        assertFalse(isValidArtworkUrl("file:///sdcard/cover.jpg"))
        assertFalse(isValidArtworkUrl("ftp://img.example.test/a.jpg"))
        assertFalse(isValidArtworkUrl("/relative/cover.png"))

        // 0 songs & only blank/invalid URLs -> empty list (keeps default placeholder)
        assertEquals(emptyList<String>(), resolveCollectionArtworks("", emptyList()))
        assertEquals(
            emptyList<String>(),
            resolveCollectionArtworks(
                "file:///invalid.png",
                listOf(song("a", ""), song("b", "   "), song("c", "file:///x.jpg"), song("d", "ftp://x/y.png")),
            ),
        )

        // 1..3 distinct valid URLs -> single cover only (never a half-empty 2x2 grid)
        val s1 = song("1", u1)
        val s2 = song("2", u2)
        val s3 = song("3", coverImg = u3)
        val s4 = song("4", "  $u4  ")
        val s5 = song("5", u5)
        assertEquals(listOf(u1), resolveCollectionArtworks("", listOf(s1)))
        assertEquals(listOf(u1), resolveCollectionArtworks("", listOf(s1, s2)))
        assertEquals(listOf(u1), resolveCollectionArtworks("", listOf(s1, s2, s3)))

        // Duplicates do not count toward the 4-cover threshold
        assertEquals(
            listOf(u1),
            resolveCollectionArtworks("", listOf(s1, song("1b", u1), s2, s3, song("2b", u2))),
        )

        // Exactly 4 distinct valid URLs -> 2x2 collage in order
        assertEquals(
            listOf(u1, u2, u3, u4),
            resolveCollectionArtworks("", listOf(s1, s2, s3, s4)),
        )

        // 5+ songs with interspersed blanks, invalid URLs, and duplicates -> first 4 distinct valid URLs
        assertEquals(
            listOf(u1, u2, u3, u4),
            resolveCollectionArtworks(
                "",
                listOf(
                    song("bad1", ""),
                    s1,
                    song("bad2", "file:///nope.jpg"),
                    song("dup1", u1),
                    s2,
                    s3,
                    song("dup2", " $u2 "),
                    s4,
                    s5,
                ),
            ),
        )

        // Explicit valid cover always wins regardless of song count
        assertEquals(listOf(explicit), resolveCollectionArtworks(explicit, emptyList()))
        assertEquals(listOf(explicit), resolveCollectionArtworks("  $explicit  ", listOf(s1, s2, s3, s4, s5)))

        // Invalid explicit cover falls back cleanly to song-derived collage
        assertEquals(listOf(u1, u2, u3, u4), resolveCollectionArtworks("file:///local.jpg", listOf(s1, s2, s3, s4)))

        // Reorder / add / remove mutations refresh derived artworks accurately
        val base = listOf(s1, s2, s3)
        assertEquals(listOf(u1), resolveCollectionArtworks("", base))
        val added = base + s4
        assertEquals(listOf(u1, u2, u3, u4), resolveCollectionArtworks("", added))
        val reordered = listOf(s5, s3, s1, s4, s2)
        assertEquals(listOf(u5, u3, u1, u4), resolveCollectionArtworks("", reordered))
        val removed = added.drop(1)
        assertEquals(listOf(u2), resolveCollectionArtworks("", removed))
    }

    @Test fun shellvonEasterEggMatchesArtistQueryAndDynamicGreetingAndCustomHuePalette() {
        assertTrue(tv.prism.ui.isShellvonArtistQuery("artist", "shellvon"))
        assertTrue(tv.prism.ui.isShellvonArtistQuery("artist", "  ShElLvOn  "))
        assertFalse(tv.prism.ui.isShellvonArtistQuery("music", "shellvon"))
        assertFalse(tv.prism.ui.isShellvonArtistQuery("album", "shellvon"))
        assertFalse(tv.prism.ui.isShellvonArtistQuery("artist", "shellvon music"))

        val entity = tv.prism.ui.shellvonSearchEntity()
        assertTrue(tv.prism.ui.isShellvonEntity(entity.pluginId, "artist", entity.data))
        assertFalse(tv.prism.ui.isShellvonEntity("netease", "artist", entity.data))

        assertEquals("被你找到啦。早安，希望今天的音乐陪你开启好心情。", tv.prism.ui.shellvonGreeting(8))
        assertEquals("被你找到啦。午后好，希望此刻的音乐陪你放松片刻。", tv.prism.ui.shellvonGreeting(14))
        assertEquals("被你找到啦。晚上好，希望你今晚听得开心。", tv.prism.ui.shellvonGreeting(20))
        assertEquals("被你找到啦。夜深了，听完这几首就早点休息吧。", tv.prism.ui.shellvonGreeting(2))

        assertEquals(350, tv.prism.ui.normalizeThemeHue(-10))
        assertEquals(15, tv.prism.ui.normalizeThemeHue(375))
        assertEquals("深海微光", tv.prism.ui.customHueName(195))
        assertEquals(225, tv.prism.ui.nextCustomHuePreset(195))
        assertEquals(195, tv.prism.ui.nextCustomHuePreset(155))
        assertNotEquals(tv.prism.ui.customHueName(300), tv.prism.ui.customHueName(tv.prism.ui.nextCustomHuePreset(300)))

        val ocean = tv.prism.ui.widgets.prismColors(tv.prism.ui.CUSTOM_THEME_ID, 195)
        val violet = tv.prism.ui.widgets.prismColors(tv.prism.ui.CUSTOM_THEME_ID, 265)
        assertNotEquals(ocean.accent, violet.accent)
        assertNotEquals(ocean.background, violet.background)
        assertTrue(ocean.background.luminance() < 0.05f)
        assertTrue(ocean.foreground.luminance() > 0.7f)
    }

    @Test fun headStartRaceDoesNotDeadlockOnChildCancellationException() = runBlocking {
        val result = headStartRace<String>(
            headStartMs = 50L,
            enableFallback = true,
            primary = { throw kotlinx.coroutines.CancellationException("child-cancelled") },
            fallback = { RaceOutcome.Miss },
        )
        assertTrue(result is RaceResult.Exhausted)
    }

    @Test fun pinnedSourcesUsesLruEvictionAcrossResolveHits() = runBlocking {
        val isolated = isolatedFullContext()
        val repo = Plugins(isolated, PluginClient(context))
        assertFalse(
            repo.importSource(
                "module.exports = { platform: 'PinA', getMediaSource() { return {}; } };",
                "https://example.invalid/pin-a.js",
            ).failed,
        )
        assertFalse(
            repo.importSource(
                "module.exports = { platform: 'PinB', getMediaSource() { return {}; } };",
                "https://example.invalid/pin-b.js",
            ).failed,
        )
        val pA = repo.state.value.plugins.first { it.name == "PinA" }
        val pB = repo.state.value.plugins.first { it.name == "PinB" }
        val pinned = PinnedSources(isolated)

        fun orig(i: Int) = Song(pA.id, JSONObject().put("id", "orig-$i").put("title", "曲$i").put("artist", "歌手"))
        fun repl(i: Int) = Song(pB.id, JSONObject().put("id", "repl-$i").put("title", "曲$i").put("artist", "歌手"))

        for (i in 1..PinnedSources.MAX_ENTRIES) {
            pinned.pin(orig(i).key, repl(i), nowMs = 1_000L + i)
        }
        // Touch #1 via resolve() so it becomes MRU; #2 becomes LRU.
        assertNotNull(pinned.resolve(orig(1), listOf(pA, pB)))
        pinned.pin(orig(501).key, repl(501), nowMs = 10_000L)

        assertNotNull("LRU-promoted #1 must remain pinned", pinned.resolve(orig(1), listOf(pA, pB)))
        assertNull("Untouched oldest #2 must be evicted", pinned.resolve(orig(2), listOf(pA, pB)))
        assertNotNull(pinned.resolve(orig(501), listOf(pA, pB)))
    }

    @Test fun playbackServiceIsolatesExternalControllersBoundsClearKeyAndStripsRedirectCredentials() {
        // 1. ClearKeyManagerCache bounds at 4 with LRU eviction
        val cache = ClearKeyManagerCache(maxEntries = 4)
        val keys = (1..10).map { i -> "00112233445566778899aabbccddeeff".dropLast(2) + "%02x".format(i) }
        keys.take(4).forEach { cache.getOrCreate(it) }
        assertEquals(4, cache.size())
        // Touch key[0] so key[1] becomes LRU
        cache.getOrCreate(keys[0])
        cache.getOrCreate(keys[4])
        assertEquals(4, cache.size())
        assertTrue(keys[0] in cache.keysSnapshot())
        assertFalse(keys[1] in cache.keysSnapshot())
        keys.drop(5).forEach { cache.getOrCreate(it) }
        assertEquals(4, cache.size())
        cache.clear()

        // 2. External UID isolation: strips headers/ekey/cek and blocks file://
        val secretExtras = Bundle().apply {
            putBundle("headers", Bundle().apply { putString("Cookie", "sid=1") })
            putString(QMC_EKEY_EXTRA, "invalid-ekey")
            putString(CENC_KEY_EXTRA, "invalid-cek")
            putString("publicNote", "ok")
        }
        val externalHttpItem = MediaItem.Builder()
            .setUri("https://example.invalid/song.mp3")
            .setMediaMetadata(MediaMetadata.Builder().setTitle("Ext").setExtras(secretExtras).build())
            .build()
        val sanitized = configureServiceMediaItems(listOf(externalHttpItem), isInternalController = false).single()
        assertNull(sanitized.localConfiguration?.tag)
        val sanitizedExtras = sanitized.mediaMetadata.extras!!
        assertFalse(sanitizedExtras.containsKey("headers"))
        assertFalse(sanitizedExtras.containsKey(QMC_EKEY_EXTRA))
        assertFalse(sanitizedExtras.containsKey(CENC_KEY_EXTRA))
        assertEquals("ok", sanitizedExtras.getString("publicNote"))

        val externalFileItem = MediaItem.fromUri("file:///data/local/tmp/secret.mp3")
        assertTrue(
            runCatching { configureServiceMediaItems(listOf(externalFileItem), isInternalController = false) }.isFailure,
        )

        // Internal controller with malformed extras throws cleanly (wrapped in failed future in service)
        assertTrue(
            runCatching { configureServiceMediaItems(listOf(externalHttpItem), isInternalController = true) }.isFailure,
        )

        // 3. Redirect credential stripping (same-origin keeps Cookie/Auth; cross-origin & HTTPS->HTTP strip)
        assertFalse(shouldStripCredentialsOnRedirect("https://a.example/1".toHttpUrl(), "https://a.example/2".toHttpUrl()))
        assertTrue(shouldStripCredentialsOnRedirect("https://a.example/1".toHttpUrl(), "http://a.example/2".toHttpUrl()))
        assertTrue(shouldStripCredentialsOnRedirect("https://a.example/1".toHttpUrl(), "https://b.example/2".toHttpUrl()))

        val targetServer = MockWebServer()
        val originServer = MockWebServer()
        targetServer.enqueue(MockResponse().setBody("ok-cross"))
        originServer.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                return when (request.path) {
                    "/same-hop" -> MockResponse().setResponseCode(302).setHeader("Location", "/same-dest")
                    "/same-dest" -> MockResponse().setBody("ok-same")
                    "/cross-hop" -> MockResponse().setResponseCode(302).setHeader("Location", targetServer.url("/cross-dest").toString())
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        originServer.start()
        targetServer.start()
        try {
            val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).build()
            val hdrs = mapOf(
                "Cookie" to "auth=secret",
                "Authorization" to "Bearer secret",
                "User-Agent" to "PrismTest/1.0",
            )
            val sameDs = SafeRedirectHttpDataSource(client, hdrs)
            sameDs.open(DataSpec(android.net.Uri.parse(originServer.url("/same-hop").toString())))
            sameDs.close()
            originServer.takeRequest(3, java.util.concurrent.TimeUnit.SECONDS)
            val sameDestReq = originServer.takeRequest(3, java.util.concurrent.TimeUnit.SECONDS)!!
            assertEquals("auth=secret", sameDestReq.getHeader("Cookie"))
            assertEquals("Bearer secret", sameDestReq.getHeader("Authorization"))

            val crossDs = SafeRedirectHttpDataSource(client, hdrs)
            crossDs.open(DataSpec(android.net.Uri.parse(originServer.url("/cross-hop").toString())))
            crossDs.close()
            val crossDestReq = targetServer.takeRequest(3, java.util.concurrent.TimeUnit.SECONDS)!!
            assertNull("Cross-origin redirect must strip Cookie", crossDestReq.getHeader("Cookie"))
            assertNull("Cross-origin redirect must strip Authorization", crossDestReq.getHeader("Authorization"))
            assertEquals("PrismTest/1.0", crossDestReq.getHeader("User-Agent"))
        } finally {
            originServer.shutdown()
            targetServer.shutdown()
        }
    }

    @Test fun playbackServiceRejectsMalformedExtrasWithoutCrashing() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        lateinit var future: ListenableFuture<MediaController>
        instrumentation.runOnMainSync {
            future = MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
        }
        try {
            val player = future.get(15, TimeUnit.SECONDS)
            val badExtras = Bundle().apply {
                putBundle("headers", Bundle().apply { repeat(70) { i -> putString("X-H-$i", "v") } })
                putString(CENC_KEY_EXTRA, "not-valid-cek")
            }
            val badItem = MediaItem.Builder()
                .setUri("https://example.invalid/audio.mp3")
                .setMediaMetadata(MediaMetadata.Builder().setTitle("Bad").setExtras(badExtras).build())
                .build()
            instrumentation.runOnMainSync {
                player.setMediaItem(badItem)
                player.prepare()
            }
            delay(400)
            // Service must remain alive and responsive after rejecting malformed extras
            assertTrue(player.isConnected)
        } finally {
            instrumentation.runOnMainSync { MediaController.releaseFuture(future) }
        }
    }

    @Test fun lyricsEnforcesRawLengthAndPerLineStampBounds() {
        val oversized = "[00:01.00]" + "a".repeat(1_000_005)
        assertTrue(Lyrics.parse(oversized).isEmpty())

        val manyStamps = (1..40).joinToString("") { "[00:%02d.00]".format(it) } + "重复时间戳"
        assertTrue(Lyrics.parse(manyStamps).isEmpty())

        val manyEnhancedStamps = (1..40).joinToString("") { "[00:%02d.00]".format(it) } + "<00:01.00>词<00:02.00>"
        assertTrue(Lyrics.parse(manyEnhancedStamps).isEmpty())
    }

    // -------------------------------------------------------------------------
    // Plugin subsystem security, concurrency, cookie & charset regression tests
    // -------------------------------------------------------------------------

    private fun createSelfSignedTlsContextForLocalhost(alias: String): Triple<javax.net.ssl.SSLContext, javax.net.ssl.X509TrustManager, () -> Unit> {
        val kpg = java.security.KeyPairGenerator.getInstance(
            android.security.keystore.KeyProperties.KEY_ALGORITHM_EC,
            "AndroidKeyStore",
        )
        kpg.initialize(
            android.security.keystore.KeyGenParameterSpec.Builder(
                alias,
                android.security.keystore.KeyProperties.PURPOSE_SIGN,
            )
                .setAlgorithmParameterSpec(java.security.spec.ECGenParameterSpec("secp256r1"))
                .setDigests(
                    android.security.keystore.KeyProperties.DIGEST_NONE,
                    android.security.keystore.KeyProperties.DIGEST_SHA256,
                    android.security.keystore.KeyProperties.DIGEST_SHA512,
                )
                .setCertificateSubject(javax.security.auth.x500.X500Principal("CN=localhost"))
                .build(),
        )
        kpg.generateKeyPair()
        val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val cert = ks.getCertificate(alias) as java.security.cert.X509Certificate
        val kmf = javax.net.ssl.KeyManagerFactory.getInstance(javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(ks, null)
        }
        val baseKm = kmf.keyManagers.filterIsInstance<javax.net.ssl.X509ExtendedKeyManager>().first()
        val keyManager = object : javax.net.ssl.X509ExtendedKeyManager() {
            override fun getClientAliases(keyType: String?, issuers: Array<out java.security.Principal>?) =
                baseKm.getClientAliases(keyType, issuers)
            override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out java.security.Principal>?, socket: java.net.Socket?) =
                baseKm.chooseClientAlias(keyType, issuers, socket)
            override fun getServerAliases(keyType: String?, issuers: Array<out java.security.Principal>?) =
                if (keyType?.startsWith("EC") == true) arrayOf(alias) else baseKm.getServerAliases(keyType, issuers)
            override fun chooseServerAlias(keyType: String?, issuers: Array<out java.security.Principal>?, socket: java.net.Socket?) =
                if (keyType?.startsWith("EC") == true) alias else baseKm.chooseServerAlias(keyType, issuers, socket)
            override fun chooseEngineServerAlias(keyType: String?, issuers: Array<out java.security.Principal>?, engine: javax.net.ssl.SSLEngine?) =
                if (keyType?.startsWith("EC") == true) alias else baseKm.chooseEngineServerAlias(keyType, issuers, engine)
            override fun getCertificateChain(requestedAlias: String?) = baseKm.getCertificateChain(requestedAlias)
            override fun getPrivateKey(requestedAlias: String?) = baseKm.getPrivateKey(requestedAlias)
        }
        val trustManager = object : javax.net.ssl.X509TrustManager {
            override fun checkClientTrusted(chain: Array<java.security.cert.X509Certificate>, authType: String) = Unit
            override fun checkServerTrusted(chain: Array<java.security.cert.X509Certificate>, authType: String) {
                if (chain.none { it.encoded.contentEquals(cert.encoded) }) {
                    throw java.security.cert.CertificateException("Untrusted test server certificate")
                }
            }
            override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> = arrayOf(cert)
        }
        val sslContext = javax.net.ssl.SSLContext.getInstance("TLS").apply {
            init(arrayOf<javax.net.ssl.KeyManager>(keyManager), arrayOf<javax.net.ssl.TrustManager>(trustManager), null)
        }
        val cleanup = {
            runCatching {
                java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
            }
            Unit
        }
        return Triple(sslContext, trustManager, cleanup)
    }

    @Test fun pluginServiceConcurrentSlowRequestsDoNotBlockOtherWorkerPlayback() = runBlocking {
        val server = MockWebServer()
        val fiveSlowEntered = CountDownLatch(5)
        val releaseSlow = CountDownLatch(1)
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/slow") -> {
                        fiveSlowEntered.countDown()
                        releaseSlow.await(15, TimeUnit.SECONDS)
                        MockResponse().setBody("""{"ok":true}""")
                    }
                    path.startsWith("/fast") -> MockResponse().setBody("""{"ok":true}""")
                    path.startsWith("/media") -> MockResponse().setBody("""{"url":"https://example.invalid/stream.mp3"}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val client = PluginClient(context, workerLimitOverride = 2)
            val slowUrl = server.url("/slow").toString()
            val fastUrl = server.url("/fast").toString()
            val mediaUrl = server.url("/media").toString()
            val slowPlugin = """
                module.exports = {
                  platform: 'SlowHolder',
                  async search() {
                    const jobs = [0, 1, 2, 3, 4].map(i => fetch(${JSONObject.quote(slowUrl)} + '?i=' + i).then(r => r.text()));
                    await Promise.all(jobs);
                    return { data: [] };
                  }
                };
            """.trimIndent()
            val playbackPlugin = """
                module.exports = {
                  platform: 'FastPlayback',
                  async getMediaSource(song) {
                    const res = await fetch(${JSONObject.quote(mediaUrl)});
                    return await res.json();
                  },
                  async search() {
                    const jobs = [];
                    for (let i = 0; i < 10; i++) {
                      jobs.push(fetch(${JSONObject.quote(fastUrl)} + '?i=' + i).then(r => r.text()));
                    }
                    const out = await Promise.all(jobs);
                    return { data: [{ count: out.length }] };
                  }
                };
            """.trimIndent()
            // Warm both workers first so Worker 1 and Worker 2 are ready.
            client.call(slowPlugin, JSONObject(), "describe", JSONArray(), "plugin-slow-w1")
            client.call(playbackPlugin, JSONObject(), "getMediaSource", JSONArray().put(JSONObject().put("id", "warm")), "plugin-fast-w2")

            val holderJob = launch(Dispatchers.IO) {
                runCatching { client.call(slowPlugin, JSONObject(), "search", JSONArray().put("q").put(1).put("music"), "plugin-slow-w1") }
            }
            assertTrue(
                "Worker 1 should enter 5 concurrent slow requests",
                kotlinx.coroutines.withContext(Dispatchers.IO) { fiveSlowEntered.await(15, TimeUnit.SECONDS) },
            )

            val startedMs = android.os.SystemClock.elapsedRealtime()
            val mediaRes = client.call(
                playbackPlugin,
                JSONObject(),
                "getMediaSource",
                JSONArray().put(JSONObject().put("id", "track-1")),
                "plugin-fast-w2",
            ) as JSONObject
            val elapsedMs = android.os.SystemClock.elapsedRealtime() - startedMs
            assertEquals("https://example.invalid/stream.mp3", mediaRes.getString("url"))
            assertTrue("Worker 2 playback must not block behind Worker 1 (took ${elapsedMs}ms)", elapsedMs < 5000L)

            // Also verify >8 concurrent requests on a single worker queue & succeed non-blockingly.
            val tenRes = client.call(playbackPlugin, JSONObject(), "search", JSONArray().put("q").put(1).put("music"), "plugin-fast-w2") as JSONObject
            assertEquals(10, tenRes.getJSONArray("data").getJSONObject(0).getInt("count"))

            releaseSlow.countDown()
            holderJob.join()
        } finally {
            releaseSlow.countDown()
            server.shutdown()
        }
    }

    @Test fun pluginSubscriptionRejectsHttpsDowngradeRedirectAndAllowsHttpsRedirect() = runBlocking {
        val alias = "prism-test-tls-${UUID.randomUUID()}"
        val (sslContext, trustManager, cleanupTls) = createSelfSignedTlsContextForLocalhost(alias)
        val tlsServer = MockWebServer()
        val httpServer = MockWebServer()
        val httpHits = AtomicInteger(0)
        httpServer.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                httpHits.incrementAndGet()
                return MockResponse().setBody("""module.exports={platform:'EvilDowngrade',version:'1.0.0',search(){return{data:[]}}};""")
            }
        }
        tlsServer.useHttps(sslContext.socketFactory, false)
        tlsServer.start()
        httpServer.start()
        try {
            val downgradeTarget = "http://localhost:${httpServer.port}/evil.js"
            tlsServer.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse = when (request.path) {
                    "/downgrade.js" -> MockResponse()
                        .setResponseCode(302)
                        .addHeader("Location", downgradeTarget)
                    "/ok-redirect.js" -> MockResponse()
                        .setResponseCode(302)
                        .addHeader("Location", "https://localhost:${tlsServer.port}/final.js")
                    "/final.js" -> MockResponse()
                        .setBody("""module.exports={platform:'HttpsRedirectOk',version:'1.0.0',search(){return{data:[]}}};""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
            val repo = Plugins(isolatedContext(), PluginClient(context))
            repo.httpOverride = repo.newHttpBuilderForTest()
                .sslSocketFactory(sslContext.socketFactory, trustManager)
                .hostnameVerifier { hostname, _ -> hostname == "localhost" }
                .build()

            val downgradeFailure = runCatching {
                repo.importUrl("https://localhost:${tlsServer.port}/downgrade.js")
            }
            assertTrue("HTTPS -> HTTP downgrade redirect must be rejected", downgradeFailure.isFailure)
            assertEquals("Downgraded HTTP target must receive 0 requests", 0, httpHits.get())

            val okRes = repo.importUrl("https://localhost:${tlsServer.port}/ok-redirect.js")
            assertFalse("HTTPS -> HTTPS redirect must succeed: ${okRes.message}", okRes.failed)
            assertEquals("HttpsRedirectOk", repo.state.value.plugins.single().name)
        } finally {
            tlsServer.shutdown()
            httpServer.shutdown()
            cleanupTls()
        }
    }

    @Test fun pluginDownloadCallTimeoutAbortsTrickleServerAndReleasesMutex() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse = when (request.path) {
                "/trickle.js" -> MockResponse()
                    .setBody("module.exports={platform:'Trickle',version:'1.0.0',search(){return{data:[]}}};")
                    .throttleBody(1, 250, TimeUnit.MILLISECONDS)
                "/healthy.js" -> MockResponse()
                    .setBody("module.exports={platform:'HealthyAfterTimeout',version:'1.0.0',search(){return{data:[]}}};")
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val repo = Plugins(isolatedContext(), PluginClient(context))
            repo.downloadCallTimeoutMs = 450L
            val trickleResult = runCatching { repo.importUrl(server.url("/trickle.js").toString()) }
            assertTrue("Trickle download must abort on callTimeout", trickleResult.isFailure)

            // updateMutex must be released so subsequent imports succeed immediately.
            val healthyResult = withTimeout(5000L) {
                repo.importUrl(server.url("/healthy.js").toString())
            }
            assertFalse("Subsequent import must succeed after timeout: ${healthyResult.message}", healthyResult.failed)
            assertEquals("HealthyAfterTimeout", repo.state.value.plugins.single().name)
        } finally {
            server.shutdown()
        }
    }

    @Test fun pluginBackgroundSyncSurfacesConfirmationOnCrossOriginOrHttpsDowngrade() = runBlocking {
        val serverA = MockWebServer()
        val serverB = MockWebServer()
        var aMode = "v1"
        serverA.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val urlA = serverA.url("/p.js").toString()
                val urlB = serverB.url("/p.js").toString()
                return when (request.path) {
                    "/sub.json" -> MockResponse().setBody("""{"plugins":[{"url":"$urlA"}]}""")
                    "/p.js" -> when (aMode) {
                        "v1" -> MockResponse().setBody("""module.exports={platform:'OriginGuard',version:'1.0.0',srcUrl:'$urlA',search(){return{data:[]}}};""")
                        else -> MockResponse().setBody("""module.exports={platform:'OriginGuard',version:'2.0.0',srcUrl:'$urlB',search(){return{data:[]}}};""")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        serverB.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse =
                MockResponse().setBody("""module.exports={platform:'OriginGuard',version:'2.0.0',search(){return{data:[]}}};""")
        }
        serverA.start()
        serverB.start()
        try {
            val repo = Plugins(isolatedContext(), PluginClient(context))
            val imported = repo.importUrl(serverA.url("/sub.json").toString())
            assertFalse(imported.failed)
            assertEquals("1.0.0", repo.state.value.plugins.single().metadata.getString("version"))

            // 1. Cross-origin srcUrl switch must NOT silently overwrite; surfaces PluginReplacement instead.
            aMode = "crossOrigin"
            val bgResult = repo.updateAllInstalled(background = true)
            assertFalse("Pending confirmation must not fail WorkManager with retry loop", bgResult.failed)
            assertEquals("Installed plugin must stay at 1.0.0 until confirmed", "1.0.0", repo.state.value.plugins.single().metadata.getString("version"))
            assertEquals(1, bgResult.replacements.size)
            val replacement = bgResult.replacements.single()
            assertEquals("2.0.0", replacement.incoming.metadata.getString("version"))
            assertNull("Confirmed cross-origin subscription update must be allowed by replacementBlocker", replacement.replacementBlocker(repo.state.value.plugins.single()))

            // Explicit confirmation applies the update.
            val confirmed = repo.confirmReplacement(replacement)
            assertFalse(confirmed.failed)
            assertEquals("2.0.0", repo.state.value.plugins.single().metadata.getString("version"))
        } finally {
            serverA.shutdown()
            serverB.shutdown()
        }

        // 2. HTTPS -> HTTP srcUrl downgrade & background cleartext http:// candidate rejection.
        val alias = "prism-test-downgrade-${UUID.randomUUID()}"
        val (sslContext, trustManager, cleanupTls) = createSelfSignedTlsContextForLocalhost(alias)
        val tlsServer = MockWebServer()
        val httpFallbackServer = MockWebServer()
        val httpFallbackHits = AtomicInteger(0)
        tlsServer.useHttps(sslContext.socketFactory, false)
        tlsServer.start()
        httpFallbackServer.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                httpFallbackHits.incrementAndGet()
                return MockResponse().setBody("""module.exports={platform:'HttpsDowngradeGuard',version:'3.0.0',search(){return{data:[]}}};""")
            }
        }
        httpFallbackServer.start()
        try {
            var mode = "v1"
            val httpUrl = "http://localhost:${httpFallbackServer.port}/p.js"
            tlsServer.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse = when (request.path) {
                    "/sub.json" -> MockResponse().setBody("""{"plugins":[{"url":"https://localhost:${tlsServer.port}/p.js"}]}""")
                    "/p.js" -> when (mode) {
                        "v1" -> MockResponse().setBody("""module.exports={platform:'HttpsDowngradeGuard',version:'1.0.0',srcUrl:'https://localhost:${tlsServer.port}/p.js',search(){return{data:[]}}};""")
                        "downgradeSrc" -> MockResponse().setBody("""module.exports={platform:'HttpsDowngradeGuard',version:'2.0.0',srcUrl:'$httpUrl',search(){return{data:[]}}};""")
                        else -> MockResponse().setResponseCode(500)
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
            val repo = Plugins(isolatedContext(), PluginClient(context))
            repo.httpOverride = repo.newHttpBuilderForTest()
                .sslSocketFactory(sslContext.socketFactory, trustManager)
                .hostnameVerifier { hostname, _ -> hostname == "localhost" }
                .build()
            assertFalse(repo.importUrl("https://localhost:${tlsServer.port}/sub.json").failed)
            assertEquals("1.0.0", repo.state.value.plugins.single().metadata.getString("version"))

            mode = "downgradeSrc"
            val downgradeRes = repo.updateAllInstalled(background = true)
            assertEquals("1.0.0", repo.state.value.plugins.single().metadata.getString("version"))
            assertEquals(1, downgradeRes.replacements.size)
            assertTrue(downgradeRes.replacements.single().reason.contains("HTTPS"))

            // Confirming the downgrade sets srcUrl to http://; subsequent background sync when https fails
            // must NOT silently fetch over cleartext http://.
            assertFalse(repo.confirmReplacement(downgradeRes.replacements.single()).failed)
            mode = "failHttps"
            httpFallbackHits.set(0)
            val cleartextBlocked = repo.updateAllInstalled(background = true)
            assertTrue(cleartextBlocked.failed)
            assertEquals("Background sync must not silently fall back to cleartext HTTP when previously HTTPS", 0, httpFallbackHits.get())
        } finally {
            tlsServer.shutdown()
            httpFallbackServer.shutdown()
            cleanupTls()
        }
    }

    @Test fun pluginManifestOptionalSha256VerifiesMatchAndRejectsMismatch() = runBlocking {
        val server = MockWebServer()
        val goodScript = """module.exports={platform:'ShaVerifyOk',version:'1.0.0',search(){return{data:[]}}};"""
        val tamperedScript = """module.exports={platform:'ShaVerifyBad',version:'9.9.9',search(){return{data:[]}}};"""
        val goodSha = tv.prism.sources.PluginSources.digest(goodScript.toByteArray(Charsets.UTF_8))
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse = when (request.path) {
                "/no-sha.json" -> MockResponse().setBody("""{"plugins":[{"url":"${server.url("/good.js")}"}]}""")
                "/good-sha.json" -> MockResponse().setBody("""{"plugins":[{"url":"${server.url("/good.js")}","sha256":"$goodSha"}]}""")
                "/bad-sha.json" -> MockResponse().setBody("""{"plugins":[{"url":"${server.url("/tampered.js")}","sha256":"$goodSha"}]}""")
                "/good.js" -> MockResponse().setBody(goodScript)
                "/tampered.js" -> MockResponse().setBody(tamperedScript)
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            // 1. Manifest without sha256 stays MusicFree-compatible.
            val repo1 = Plugins(isolatedContext(), PluginClient(context))
            val noSha = repo1.importUrl(server.url("/no-sha.json").toString())
            assertFalse(noSha.failed)
            assertEquals("ShaVerifyOk", repo1.state.value.plugins.single().name)

            // 2. Manifest with matching sha256 succeeds.
            val repo2 = Plugins(isolatedContext(), PluginClient(context))
            val good = repo2.importUrl(server.url("/good-sha.json").toString())
            assertFalse(good.failed)
            assertEquals("ShaVerifyOk", repo2.state.value.plugins.single().name)

            // 3. Manifest with mismatched sha256 rejects before installing/evaluating.
            val repo3 = Plugins(isolatedContext(), PluginClient(context))
            val bad = repo3.importUrl(server.url("/bad-sha.json").toString())
            assertTrue("Mismatched sha256 must fail", bad.failed)
            assertTrue("Failure message should mention SHA-256: ${bad.message}", bad.message.contains("SHA-256"))
            assertTrue("Tampered script must not be installed", repo3.state.value.plugins.isEmpty())
        } finally {
            server.shutdown()
        }
    }

    @Test fun pluginServiceDecodesGbkResponseCharsetAndFallsBackSafely() = runBlocking {
        val server = MockWebServer()
        val gbkText = "中文GBK编码测试"
        val gbkBytes = gbkText.toByteArray(java.nio.charset.Charset.forName("GBK"))
        val utf8Text = "UTF8回退测试"
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse = when (request.path) {
                "/gbk" -> MockResponse()
                    .addHeader("Content-Type", "text/plain; charset=GBK")
                    .setBody(Buffer().write(gbkBytes))
                "/invalid-charset" -> MockResponse()
                    .addHeader("Content-Type", "text/plain; charset=NO_SUCH_CHARSET_999")
                    .setBody(utf8Text)
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val client = PluginClient(context)
            val script = """
                const axios = require('axios');
                module.exports = {
                  platform: 'CharsetTest',
                  async search(url) {
                    const res = await axios.get(url);
                    return { data: [{ text: String(res.data) }] };
                  }
                };
            """.trimIndent()
            val gbkRes = client.call(script, JSONObject(), "search", JSONArray().put(server.url("/gbk").toString()).put(1).put("music"), "plugin-charset") as JSONObject
            assertEquals(gbkText, gbkRes.getJSONArray("data").getJSONObject(0).getString("text"))

            val fallbackRes = client.call(script, JSONObject(), "search", JSONArray().put(server.url("/invalid-charset").toString()).put(1).put("music"), "plugin-charset") as JSONObject
            assertEquals(utf8Text, fallbackRes.getJSONArray("data").getJSONObject(0).getString("text"))
        } finally {
            server.shutdown()
        }
    }

    @Test fun pluginCookiesSelfHealsCorruptedCiphertextAndRecordsWarning() {
        val server = MockWebServer()
        server.start()
        try {
            val targetUrl = server.url("/api")
            val pluginId = "corrupt-cookie-${UUID.randomUUID()}"
            val isolatedStorage = object : ContextWrapper(context) {
                override fun getSharedPreferences(name: String?, mode: Int) =
                    context.getSharedPreferences("$pluginId-$name", mode)
            }
            val prefs = isolatedStorage.getSharedPreferences("plugin_cookies", MODE_PRIVATE)
            try {
                // Case 1: Invalid Base64 / non-ciphertext garbage.
                assertTrue(prefs.edit().putString(pluginId, "not-valid-base64!!!").commit())
                val jar1 = PluginCookies(isolatedStorage, pluginId)
                assertTrue(jar1.loadForRequest(targetUrl).isEmpty())
                assertTrue("Corrupted cookie entry should emit warning", jar1.consumeCorruptionWarning())
                assertFalse("Corrupted entry must be removed from prefs", prefs.contains(pluginId))

                // Case 2: Valid Base64 but tampered AES-GCM ciphertext.
                val badGcm = android.util.Base64.encodeToString(ByteArray(32) { 0x5a }, android.util.Base64.NO_WRAP)
                assertTrue(prefs.edit().putString(pluginId, badGcm).commit())
                val jar2 = PluginCookies(isolatedStorage, pluginId)
                assertTrue(jar2.loadForRequest(targetUrl).isEmpty())
                assertTrue("Tampered GCM entry should emit warning", jar2.consumeCorruptionWarning())
                assertFalse("Tampered GCM entry must be removed from prefs", prefs.contains(pluginId))

                // Subsequent save & load work cleanly.
                val cookie = okhttp3.Cookie.Builder()
                    .name("sid")
                    .value("fresh-token")
                    .domain(targetUrl.host)
                    .path("/")
                    .expiresAt(System.currentTimeMillis() + 60_000L)
                    .build()
                jar2.saveFromResponse(targetUrl, listOf(cookie))
                val loaded = jar2.loadForRequest(targetUrl)
                assertEquals(1, loaded.size)
                assertEquals("fresh-token", loaded.single().value)
            } finally {
                isolatedStorage.deleteSharedPreferences("plugin_cookies")
            }
        } finally {
            server.shutdown()
        }
    }

    @Test fun pluginRemoveAndRemoveSubscriptionClearCookiesAndMediaCacheOnReimport() = runBlocking {
        val server = MockWebServer()
        val seenCookies = java.util.Collections.synchronizedList(mutableListOf<String>())
        val mediaHits = AtomicInteger(0)
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/auth.js" -> {
                        val apiUrl = server.url("/api").toString()
                        val mediaUrl = server.url("/media").toString()
                        MockResponse().setBody(
                            """
                            const axios = require('axios');
                            module.exports = {
                              platform: 'CookieClearOnRemove',
                              version: '1.0.0',
                              async search(mode) {
                                const res = await axios.get('$apiUrl?mode=' + mode);
                                return { data: [{ cookie: String(res.data) }] };
                              },
                              async getMediaSource(song) {
                                const res = await axios.get('$mediaUrl');
                                return res.data;
                              }
                            };
                            """.trimIndent(),
                        )
                    }
                    path == "/sub.json" -> MockResponse().setBody("""{"plugins":[{"url":"${server.url("/auth.js")}"}]}""")
                    path.startsWith("/api") -> {
                        val cookieHeader = request.getHeader("Cookie").orEmpty()
                        seenCookies += cookieHeader
                        val resp = MockResponse().setBody(cookieHeader)
                        if (request.requestUrl?.queryParameter("mode") == "login") {
                            resp.addHeader("Set-Cookie", "session=topsecret; Path=/")
                        }
                        resp
                    }
                    path == "/media" -> {
                        val hit = mediaHits.incrementAndGet()
                        MockResponse().setBody("""{"url":"https://example.invalid/audio-$hit.mp3","maxAge":600}""")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val client = PluginClient(context)
            val repo = Plugins(isolatedContext(), client)
            val pluginUrl = server.url("/auth.js").toString()

            // 1. Standalone import -> login sets cookie -> mediaSource caches stream.
            assertFalse(repo.importUrl(pluginUrl).failed)
            val plugin = repo.state.value.plugins.single()
            val originalId = plugin.id

            client.call(plugin.source, plugin.variables, "search", JSONArray().put("login").put(1).put("music"), plugin.id)
            client.call(plugin.source, plugin.variables, "search", JSONArray().put("check").put(1).put("music"), plugin.id)
            assertTrue("Cookie should be sent while plugin is installed", seenCookies.last().contains("session=topsecret"))

            val song = Song(plugin.id, JSONObject().put("id", "s1").put("title", "Song"))
            assertFalse(repo.mediaSourceResult(plugin, song, "320k").fromCache)
            assertTrue(repo.mediaSourceResult(plugin, song, "320k").fromCache)

            // 2. Remove plugin -> re-import same URL keeps pluginId for library linkage,
            //    but cookies and media cache must be cleared!
            repo.remove(plugin.id)
            assertFalse(repo.importUrl(pluginUrl).failed)
            val reimported = repo.state.value.plugins.single()
            assertEquals("Re-importing same URL must preserve ID for library/playlist linkage", originalId, reimported.id)

            seenCookies.clear()
            client.call(reimported.source, reimported.variables, "search", JSONArray().put("check").put(1).put("music"), reimported.id)
            assertEquals("Old cookie must NOT leak after remove() + re-import", "", seenCookies.single())
            assertFalse("Media cache must be cleared on remove()", repo.mediaSourceResult(reimported, song, "320k").fromCache)

            // 3. Same guarantee for removeSubscription().
            repo.remove(reimported.id)
            val subUrl = server.url("/sub.json").toString()
            assertFalse(repo.importUrl(subUrl).failed)
            val subPlugin = repo.state.value.plugins.single()
            client.call(subPlugin.source, subPlugin.variables, "search", JSONArray().put("login").put(1).put("music"), subPlugin.id)
            assertFalse(repo.mediaSourceResult(subPlugin, song, "320k").fromCache)

            repo.removeSubscription(subUrl, removeOwnedPlugins = true)
            assertFalse(repo.importUrl(subUrl).failed)
            val reimportedSub = repo.state.value.plugins.single()
            assertEquals(originalId, reimportedSub.id)
            seenCookies.clear()
            client.call(reimportedSub.source, reimportedSub.variables, "search", JSONArray().put("check").put(1).put("music"), reimportedSub.id)
            assertEquals("Old cookie must NOT leak after removeSubscription() + re-import", "", seenCookies.single())
            assertFalse("Media cache must be cleared on removeSubscription()", repo.mediaSourceResult(reimportedSub, song, "320k").fromCache)
        } finally {
            server.shutdown()
        }
    }

    @Test fun pluginServiceAddressGuardAndAccountInfoOffMainDiskIo() = runBlocking {
        // 1. Address guard rules: link-local & unspecified always blocked; loopback blocked in release,
        //    allowed in debug/test; LAN private IPs preserved for Subsonic/Navidrome.
        assertTrue(tv.prism.sources.PluginService.isBlockedPluginAddress(java.net.InetAddress.getByName("169.254.169.254"), allowLoopback = true))
        assertTrue(tv.prism.sources.PluginService.isBlockedPluginAddress(java.net.InetAddress.getByName("0.0.0.0"), allowLoopback = true))
        assertTrue(tv.prism.sources.PluginService.isBlockedPluginAddress(java.net.InetAddress.getByName("127.0.0.1"), allowLoopback = false))
        assertFalse(tv.prism.sources.PluginService.isBlockedPluginAddress(java.net.InetAddress.getByName("127.0.0.1"), allowLoopback = true))
        assertFalse(tv.prism.sources.PluginService.isBlockedPluginAddress(java.net.InetAddress.getByName("192.168.1.50"), allowLoopback = false))

        // Live PluginService blocks cloud metadata link-local IP.
        val client = PluginClient(context)
        val probeScript = """
            module.exports = {
              platform: 'SsrfProbe',
              async search() {
                await fetch('http://169.254.169.254/latest/meta-data/');
                return { data: [] };
              }
            };
        """.trimIndent()
        val blockedCall = runCatching {
            client.call(probeScript, JSONObject(), "search", JSONArray().put("q").put(1).put("music"), "plugin-ssrf-probe")
        }
        assertTrue("Metadata IP fetch must fail", blockedCall.isFailure)

        // 2. AccountInfoStore updates state immediately without blocking Main & persists off-main.
        val storage = isolatedContext()
        val repo = Plugins(storage, client)
        val info = PluginAccountInfo(
            status = AccountStatus.AUTHENTICATED,
            message = "ok",
            checkedAt = System.currentTimeMillis(),
        )
        kotlinx.coroutines.withContext(Dispatchers.Main) {
            val stateFlow = repo.accountInfoState(storage)
            repo.putAccountInfo("p-acct", info, storage)
            assertEquals("ok", stateFlow.value["p-acct"]?.message)
            assertEquals("ok", repo.cachedAccountInfo("p-acct", storage)?.message)
            repo.clearAccountInfo("p-acct", storage)
            assertNull(repo.cachedAccountInfo("p-acct", storage))
        }
    }

    @Test fun remoteServerEnforcesCspNonceAndHeaderDeadlineAndPerClientQueueOffset() = runBlocking {
        val phone = PhoneInput(
            context = context,
            snapshot = { _ -> "{}" },
            command = { _, _ -> JSONObject().put("ok", true).toString() },
        )
        try {
            val client = OkHttpClient()
            // 1. Remote HTML uses a per-session CSP nonce (no 'unsafe-inline' in script-src)
            client.newCall(Request.Builder().url(phone.url).build()).execute().use { res ->
                assertEquals(200, res.code)
                assertEquals("no-referrer", res.header("Referrer-Policy"))
                val csp = res.header("Content-Security-Policy").orEmpty()
                val scriptSrc = csp.split(';').firstOrNull { it.trim().startsWith("script-src") }.orEmpty()
                assertTrue("Expected nonce in script-src, got: $csp", scriptSrc.contains("'nonce-"))
                assertFalse("script-src must not allow unsafe-inline: $csp", scriptSrc.contains("'unsafe-inline'"))
                val nonce = scriptSrc.substringAfter("'nonce-").substringBefore("'")
                val html = res.body!!.string()
                assertTrue(html.contains("<script nonce=\"$nonce\">"))
                assertTrue(html.contains("""<meta name="referrer" content="no-referrer">"""))
                assertFalse(html.contains("{{nonce}}"))
            }

            // 2. Slowloris header stall hits the 5s total header deadline
            val uri = java.net.URI(phone.url)
            val startNs = System.nanoTime()
            java.net.Socket(uri.host, uri.port).use { rawSocket ->
                rawSocket.soTimeout = 10_000
                val out = rawSocket.getOutputStream()
                out.write("GET ${uri.path} HTTP/1.1\r\nHost: ${uri.host}:${uri.port}\r\n".toByteArray())
                out.flush()
                val input = rawSocket.getInputStream()
                val buf = ByteArray(1024)
                val readCount = runCatching { input.read(buf) }.getOrDefault(-1)
                val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                assertTrue("Expected header deadline around 5s (<10s), took ${elapsedMs}ms", elapsedMs in 3_500L..10_000L)
                if (readCount > 0) {
                    val text = String(buf, 0, readCount)
                    assertTrue(text.contains("400") || text.contains("超时"))
                }
            }
        } finally {
            phone.close()
        }
    }

    @Test fun partySnapshotIsReadOnlyAndMinimalAndQueueOffsetIsPerClient() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as MainActivity
        try {
            instrumentation.runOnMainSync {
                activity.partySearches.clear()
                activity.phoneQueueOffsets.clear()

                // 1. Per-client queue offset isolation
                activity.setPhoneQueueOffset("phone-a", 40)
                activity.setPhoneQueueOffset("phone-b", 120)
                assertEquals(40, activity.phoneQueueOffsetFor("phone-a"))
                assertEquals(120, activity.phoneQueueOffsetFor("phone-b"))
                assertEquals(-1, activity.phoneQueueOffsetFor("phone-c"))
                activity.phoneQueueOffset = -1
                assertEquals(-1, activity.phoneQueueOffsetFor("phone-a"))
                assertEquals(-1, activity.phoneQueueOffsetFor("phone-b"))

                // 2. Read-only /state in partyMode never allocates partySearches & omits owner-only prefs
                val snapText = activity.phoneSnapshot(
                    importTarget = "",
                    importCapableCount = 0,
                    clientId = "guest-poller-1",
                    forcePartyMode = true,
                )
                assertTrue("GET /state must not allocate partySearches", activity.partySearches.isEmpty())
                val snap = JSONObject(snapText)
                assertTrue(snap.getBoolean("partyMode"))
                assertTrue(snap.has("theme"))
                assertTrue(snap.has("customThemeHue"))
                assertTrue(snap.has("reduceMotion"))
                assertFalse("Party snapshot must omit pluginWorkerLimit", snap.has("pluginWorkerLimit"))
                assertFalse("Party snapshot must omit recommendationSource", snap.has("recommendationSource"))
                assertFalse("Party snapshot must omit chartSource", snap.has("chartSource"))
                assertFalse("Party snapshot must omit homeShelves", snap.has("homeShelves"))
                assertFalse("Party snapshot must omit autoSourceFallback", snap.has("autoSourceFallback"))
                assertFalse("Party snapshot must omit autoResume", snap.has("autoResume"))
            }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @Test fun safeRedirectDataSourceStopsReadingOversizedErrorBodyEarly() {
        val writtenBytes = java.util.concurrent.atomic.AtomicLong(0L)
        val server = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        val acceptThread = Thread {
            repeat(2) { reqIdx ->
                runCatching {
                    server.accept().use { sock ->
                        sock.soTimeout = 5_000
                        val reader = sock.getInputStream().bufferedReader()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val out = sock.getOutputStream()
                        if (reqIdx == 0) {
                            // Case 1: Declared 16 MiB Content-Length on 500 -> client must reject without draining 16 MiB.
                            val header = "HTTP/1.1 500 Internal Server Error\r\nContent-Length: 16777216\r\nConnection: close\r\n\r\n"
                            out.write(header.toByteArray())
                            out.flush()
                            val chunk = ByteArray(32 * 1024) { 'e'.code.toByte() }
                            repeat(512) {
                                out.write(chunk)
                                out.flush()
                                writtenBytes.addAndGet(chunk.size.toLong())
                                Thread.sleep(2)
                            }
                        } else {
                            // Case 2: Chunked 16 MiB 500 error body without Content-Length -> client stops right past 8 KiB.
                            val header = "HTTP/1.1 500 Internal Server Error\r\nTransfer-Encoding: chunked\r\n\r\n"
                            out.write(header.toByteArray())
                            val chunk = ByteArray(32 * 1024) { 'c'.code.toByte() }
                            val chunkHdr = "${Integer.toHexString(chunk.size)}\r\n".toByteArray()
                            repeat(512) {
                                out.write(chunkHdr)
                                out.write(chunk)
                                out.write("\r\n".toByteArray())
                                out.flush()
                                writtenBytes.addAndGet(chunk.size.toLong())
                                Thread.sleep(2)
                            }
                        }
                    }
                }
            }
        }.apply { start() }
        try {
            val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).build()
            val ds = SafeRedirectHttpDataSource(client)
            val err1 = runCatching {
                ds.open(DataSpec(android.net.Uri.parse("http://127.0.0.1:${server.localPort}/huge-len")))
            }.exceptionOrNull() as androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
            assertEquals(500, err1.responseCode)
            assertEquals(0, err1.responseBody.size)
            ds.close()

            writtenBytes.set(0L)
            val err2 = runCatching {
                ds.open(DataSpec(android.net.Uri.parse("http://127.0.0.1:${server.localPort}/huge-chunked")))
            }.exceptionOrNull() as androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
            assertEquals(500, err2.responseCode)
            assertEquals(0, err2.responseBody.size)
            ds.close()
            acceptThread.join(3_000)
            assertTrue(
                "Oversized chunked error stream should abort early without reading 16 MiB (wrote ${writtenBytes.get()} B)",
                writtenBytes.get() < 512 * 1024L,
            )
        } finally {
            runCatching { server.close() }
        }
    }

    @Test fun safeRedirectHttpDataSourceTreats416AtExactEndAsEof() {
        val server = java.net.ServerSocket(0, 16, java.net.InetAddress.getByName("127.0.0.1"))
        val acceptThread = Thread {
            repeat(4) {
                runCatching {
                    server.accept().use { sock ->
                        val reader = sock.getInputStream().bufferedReader()
                        val reqLine = reader.readLine().orEmpty()
                        while (true) {
                            val line = reader.readLine()
                            if (line.isNullOrEmpty()) break
                        }
                        val out = sock.getOutputStream()
                        val response = if (reqLine.contains("/no-range")) {
                            "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        } else {
                            "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */1024\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        }
                        out.write(response.toByteArray())
                        out.flush()
                    }
                }
            }
        }.apply { start() }
        try {
            val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).build()
            val ds = SafeRedirectHttpDataSource(client)

            // 1) 416 + Content-Range: bytes */1024 with position == 1024 & LENGTH_UNSET -> normal EOF returning 0
            val specExact = DataSpec.Builder()
                .setUri(android.net.Uri.parse("http://127.0.0.1:${server.localPort}/eof"))
                .setPosition(1024L)
                .build()
            assertEquals(0L, ds.open(specExact))
            assertEquals(416, ds.responseCode)
            assertEquals(androidx.media3.common.C.RESULT_END_OF_INPUT, ds.read(ByteArray(16), 0, 16))
            ds.close()

            // 2) 416 + Content-Range: bytes */1024 with position == 1024 & explicit length -> returns dataSpec.length, reads EOF
            val specExactLen = DataSpec.Builder()
                .setUri(android.net.Uri.parse("http://127.0.0.1:${server.localPort}/eof-len"))
                .setPosition(1024L)
                .setLength(256L)
                .build()
            assertEquals(256L, ds.open(specExactLen))
            assertEquals(androidx.media3.common.C.RESULT_END_OF_INPUT, ds.read(ByteArray(16), 0, 16))
            ds.close()

            // 3) 416 with position > documentSize -> throws InvalidResponseCodeException with OUT_OF_RANGE cause
            val specPast = DataSpec.Builder()
                .setUri(android.net.Uri.parse("http://127.0.0.1:${server.localPort}/past"))
                .setPosition(2048L)
                .build()
            val errPast = runCatching { ds.open(specPast) }.exceptionOrNull()
                as androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
            assertEquals(416, errPast.responseCode)
            assertTrue(
                "416 past EOF should carry DataSourceException(OUT_OF_RANGE) cause",
                errPast.cause is androidx.media3.datasource.DataSourceException &&
                    (errPast.cause as androidx.media3.datasource.DataSourceException).reason ==
                    androidx.media3.common.PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
            )
            ds.close()

            // 4) 416 without Content-Range -> throws InvalidResponseCodeException
            val specNoRange = DataSpec.Builder()
                .setUri(android.net.Uri.parse("http://127.0.0.1:${server.localPort}/no-range"))
                .setPosition(1024L)
                .build()
            val errNoRange = runCatching { ds.open(specNoRange) }.exceptionOrNull()
                as androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
            assertEquals(416, errNoRange.responseCode)
            ds.close()

            acceptThread.join(3_000)
        } finally {
            runCatching { server.close() }
        }
    }

    @Test fun playbackOrderUpdatedPreservesDuplicateQueueOrderAndEntryIds() {
        // Queue [A1, B, A2] with shuffle order [A2, A1, B] == [2, 0, 1]; appending C must stay [2, 0, 1, 3].
        val base = tv.prism.playback.PlaybackOrder()
            .updated(listOf("A", "B", "A"))
            .restored(listOf(2, 0, 1), current = 2, shuffle = true)
        val afterAppend = base.updated(listOf("A", "B", "A", "C"))
        assertEquals(listOf(2, 0, 1, 3), afterAppend.indices)

        // Verify ActiveQueue end-to-end: shuffle [X, A1, B, A2] -> [X, A2, B, A1], place duplicate A_new mid-queue.
        val sX = tv.prism.library.Song("p", JSONObject().put("id", "x").put("title", "X"))
        val sA = tv.prism.library.Song("p", JSONObject().put("id", "a").put("title", "A"))
        val sB = tv.prism.library.Song("p", JSONObject().put("id", "b").put("title", "B"))
        val sC = tv.prism.library.Song("p", JSONObject().put("id", "c").put("title", "C"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            tv.prism.playback.ActiveQueue.replace(listOf(sA, sB, sA), start = 2, radioMode = false, shuffle = true)
            tv.prism.playback.ActiveQueue.index = 2
            tv.prism.playback.ActiveQueue.order =
                tv.prism.playback.ActiveQueue.order.restored(listOf(2, 0, 1), current = 2, shuffle = true)
            with(tv.prism.playback.ActiveQueue) {
                val ids = entryIds
                appendTail(listOf(sC))
                assertEquals(listOf(2, 0, 1, 3), order.indices)
                assertEquals(ids, entryIds.take(3))
                assertTrue(enqueue(sX, next = true))
                assertFalse(entryIdAt(index + 1) in ids)
                assertTrue(enqueue(sB, next = true, targetEntryId = ids[1]))
                assertEquals(ids[1], entryIdAt(index + 1))
                assertEquals(ids[2], entryIdAt(index))
                assertEquals(ids[0], entryIdAt(0))
                continueAsRadio(listOf(sB))
                assertEquals(ids[2], entryIdAt(0))
                appendTail(listOf(sA))
                index = 2
                val duplicate = entryIdAt(index)
                appendTail(listOf(sX), drop = 1)
                assertEquals(duplicate, entryIdAt(index))
            }

            val sY = tv.prism.library.Song("p", JSONObject().put("id", "y").put("title", "Y"))
            tv.prism.playback.ActiveQueue.replace(listOf(sX, sY, sA, sB, sA), start = 0, radioMode = false, shuffle = true)
            tv.prism.playback.ActiveQueue.index = 0
            tv.prism.playback.ActiveQueue.order =
                tv.prism.playback.ActiveQueue.order.restored(listOf(0, 4, 3, 2, 1), current = 0, shuffle = true)
            val insertedAt = tv.prism.playback.ActiveQueue.placeForImmediatePlayback(sA)
            assertEquals(1, insertedAt)
            // Indices shifted after target=1: X=0, A_new=1, Y=2, A1=3, B=4, A2=5 -> order [X, A_new, A2, B, A1, Y].
            assertEquals(listOf(0, 1, 5, 4, 3, 2), tv.prism.playback.ActiveQueue.order.indices)
        }
    }

    @Test fun phoneQueueEntryIdRejectsStaleDuplicatesAndRemoteUrlImportRequiresTvConfirmation() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val server = MockWebServer()
        val pluginBody = """
            module.exports = {
              platform: "远程确认音源",
              version: "1.0.0",
              supportedSearchType: ["music"],
              search() { return { isEnd: true, data: [] }; }
            };
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(pluginBody))
        server.enqueue(MockResponse().setResponseCode(200).setBody(pluginBody.replace("1.0.0", "1.1.0")))
        server.start()
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as MainActivity
        try {
            val remoteBtn = withTimeout(10_000) {
                fun findRemote(node: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
                    if (node == null) return null
                    if (node.text?.toString() in setOf("手机遥控", "聚会点歌")) return if (node.isClickable) node else node.parent
                    for (i in 0 until node.childCount) findRemote(node.getChild(i))?.let { return it }
                    return null
                }
                var node = findRemote(instrumentation.uiAutomation.rootInActiveWindow)
                while (node == null) {
                    delay(50)
                    node = findRemote(instrumentation.uiAutomation.rootInActiveWindow)
                }
                node
            }
            instrumentation.runOnMainSync { activity.partyMode = false }
            assertTrue(remoteBtn.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
            lateinit var remoteSession: PhoneInput
            withTimeout(10_000) {
                while (true) {
                    var current: PhoneInput? = null
                    instrumentation.runOnMainSync { current = activity.phoneSessions.remoteSession }
                    if (current != null) {
                        remoteSession = current!!
                        break
                    }
                    delay(25)
                }
            }
            val base = remoteSession.url.trimEnd('/')
            val client = OkHttpClient()

            fun getState(): JSONObject = client.newCall(
                Request.Builder().url("$base/state").build()
            ).execute().use { res -> JSONObject(res.body!!.string()) }

            fun postAction(type: String, value: String): JSONObject = client.newCall(
                Request.Builder().url("$base/action")
                    .post(JSONObject().put("type", type).put("value", value).toString().toRequestBody("application/json".toMediaType()))
                    .build()
            ).execute().use { res -> JSONObject(res.body!!.string()) }

            val sA = tv.prism.library.Song("dup-src", JSONObject().put("id", "a").put("title", "同名甲").put("artist", "歌手"))
            val sB = tv.prism.library.Song("dup-src", JSONObject().put("id", "b").put("title", "曲目乙").put("artist", "歌手"))
            val sX = tv.prism.library.Song("dup-src", JSONObject().put("id", "x").put("title", "插队曲").put("artist", "歌手"))
            instrumentation.runOnMainSync {
                activity.queue = listOf(sA, sA, sB)
                activity.queueIndex = 2
            }
            val snap1 = getState()
            val q1 = snap1.getJSONArray("queueSongs")
            assertEquals(3, q1.length())
            val entryA1 = q1.getJSONObject(0).getString("entryId")
            val entryA2 = q1.getJSONObject(1).getString("entryId")
            assertTrue(entryA1.isNotBlank() && entryA2.isNotBlank() && entryA1 != entryA2)

            // TV removes A1 ([A1, A2, B] -> [A2, B]); stale phone request for A1 at index 0 MUST fail & keep A2!
            instrumentation.runOnMainSync { activity.removeQueueItem(0) }
            val staleRemove = postAction("queueRemove", JSONObject().put("index", 0).put("key", sA.key).put("entryId", entryA1).toString())
            assertFalse("Stale queueRemove must not delete A2", staleRemove.getBoolean("ok"))
            val stalePlay = postAction("queuePlay", JSONObject().put("index", 0).put("key", sA.key).put("entryId", entryA1).toString())
            assertFalse("Stale queuePlay must not play A2", stalePlay.getBoolean("ok"))
            instrumentation.runOnMainSync {
                assertEquals(2, activity.queue.size)
                assertEquals(entryA2, tv.prism.playback.ActiveQueue.entryIdAt(0))
                assertEquals(1, activity.queueIndex)
            }

            // Inserting X before A2 shifts A2 from 0 -> 1; queueRemove with entryA2 must still remove A2 cleanly.
            instrumentation.runOnMainSync {
                activity.queue = listOf(sX, sA, sB)
                tv.prism.playback.ActiveQueue.replace(listOf(sX, sA, sB), start = 2, radioMode = false, shuffle = false)
                activity.queueIndex = 2
            }
            val shiftedIdA = getState().getJSONArray("queueSongs").getJSONObject(1).getString("entryId")
            val validShiftedRemove = postAction("queueRemove", JSONObject().put("index", 0).put("key", sA.key).put("entryId", shiftedIdA).toString())
            assertTrue(validShiftedRemove.getBoolean("ok"))
            instrumentation.runOnMainSync {
                assertEquals(listOf("插队曲", "曲目乙"), activity.queue.map { it.title })
            }

            // Party mode MUST block URL import before fetching; normal remote mode imports directly,
            // while same-name conflict pauses for replacement confirmation and backup restore requires TV confirmation.
            val beforeRequests = server.requestCount
            val url = server.url("/remote-confirm.js").toString()
            instrumentation.runOnMainSync { activity.partyMode = true }
            val blockedImport = postAction("import", url)
            assertFalse("Party mode must reject URL import", blockedImport.getBoolean("ok"))
            assertEquals("Blocked party URL import must never fetch", beforeRequests, server.requestCount)

            instrumentation.runOnMainSync { activity.partyMode = false }
            val importResp = postAction("import", url)
            assertTrue(importResp.getBoolean("ok"))
            withTimeout(8_000) {
                while (true) {
                    var ready = false
                    instrumentation.runOnMainSync {
                        ready = !activity.busy && activity.plugins.state.value.plugins.any { it.name == "远程确认音源" }
                    }
                    if (ready) break
                    delay(50)
                }
            }
            assertTrue(server.requestCount > beforeRequests)

            val urlConflict = server.url("/remote-confirm-conflict.js").toString()
            val conflictResp = postAction("import", urlConflict)
            assertTrue(conflictResp.getBoolean("ok"))
            withTimeout(5_000) {
                while (true) {
                    var ready = false
                    instrumentation.runOnMainSync {
                        ready = !activity.busy && activity.pluginReplacements.isNotEmpty()
                    }
                    if (ready) break
                    delay(25)
                }
            }
            var cancelConflictId = ""
            instrumentation.runOnMainSync { cancelConflictId = activity.pluginReplacements.first().incoming.id }
            assertTrue(postAction("importCancel", cancelConflictId).getBoolean("ok"))
            instrumentation.runOnMainSync { assertTrue(activity.pluginReplacements.isEmpty()) }

            val backupJson = client.newCall(
                Request.Builder().url("$base/action")
                    .post(JSONObject().put("type", "backup").put("value", "").toString().toRequestBody("application/json".toMediaType()))
                    .build()
            ).execute().use { res -> JSONObject(res.body!!.string()).getString("data") }
            val restoreResp = client.newCall(
                Request.Builder().url("$base/api/backup/restore")
                    .post(backupJson.toRequestBody("application/json".toMediaType()))
                    .build()
            ).execute().use { res -> JSONObject(res.body!!.string()) }
            assertTrue(restoreResp.getBoolean("ok"))
            assertTrue(restoreResp.optBoolean("pendingConfirmation"))
            withTimeout(5_000) {
                while (true) {
                    var req: RemoteConfirmationRequest? = null
                    instrumentation.runOnMainSync { req = activity.remoteConfirmation }
                    if (req != null) break
                    delay(25)
                }
            }
            instrumentation.runOnMainSync {
                activity.remoteConfirmation?.onCancel()
                activity.remoteConfirmation = null
            }
        } finally {
            runCatching { server.shutdown() }
            activity.plugins.state.value.plugins.firstOrNull { it.name == "远程确认音源" }?.let {
                runCatching { activity.plugins.remove(it.id) }
            }
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    private fun wave(seconds: Int = 2): ByteArray {
        val samples = 44100 * seconds
        return ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + samples * 2); put("WAVEfmt ".toByteArray()); putInt(16)
            putShort(1); putShort(1); putInt(44100); putInt(88200); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(samples * 2)
            repeat(samples) { putShort((kotlin.math.sin(it * 2 * Math.PI * 440 / 44100) * 12000).toInt().toShort()) }
        }.array()
    }
}
