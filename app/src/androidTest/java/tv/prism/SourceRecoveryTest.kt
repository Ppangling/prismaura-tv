package tv.prism

import tv.prism.sources.Plugin
import tv.prism.sources.PluginInvalidatedException

import tv.prism.library.LibraryBackup
import tv.prism.library.MusicLibrary
import tv.prism.remote.PhoneRemoteCommands
import tv.prism.remote.PhoneRemoteSnapshot
import tv.prism.sources.AccountFeedType
import tv.prism.sources.PluginClient
import tv.prism.sources.Plugins
import tv.prism.sources.accountFeedRevision
import tv.prism.sources.accountFeedSessionRevision
import tv.prism.sources.cachedAccountFeed
import tv.prism.sources.clearAccountFeeds
import tv.prism.sources.clearAllAccountFeeds
import tv.prism.sources.fetchAccountFeed
import tv.prism.sources.markAccountFeedSessionConfirmed
import tv.prism.playback.ResumeStore
import tv.prism.playback.ActiveQueue
import tv.prism.playback.PlaybackMode
import tv.prism.playback.PlaybackPhase
import android.os.Bundle
import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import tv.prism.library.Song
import tv.prism.lyrics.LyricStatus
import tv.prism.playback.PinnedSources
import tv.prism.playback.RaceOutcome
import tv.prism.playback.RaceResult
import tv.prism.playback.SourceRecovery
import tv.prism.playback.headStartRace
import tv.prism.playback.recoveryQualities
import tv.prism.playback.sameRecording

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import tv.prism.playback.PlaybackService
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class SourceRecoveryTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun storage(): Context = object : ContextWrapper(context) {
        private val id = "recovery-${UUID.randomUUID()}"
        private val root = File(context.cacheDir, id).apply { mkdirs() }
        private val cache = File(context.cacheDir, "$id-cache").apply { mkdirs() }
        override fun getFilesDir() = root
        override fun getCacheDir() = cache
        override fun getSharedPreferences(name: String, mode: Int) = context.getSharedPreferences("$id-$name", mode)
    }

    @Test fun strictRecordingIdentityAndCompleteQualityOrder() {
        fun song(title: String = "验证歌曲", artist: String = "验证歌手", duration: Double = 216.0, album: String = "专辑") =
            Song("test", JSONObject().put("id", "id").put("title", title).put("artist", artist).put("duration", duration).put("album", album))
        val original = song()
        assertTrue(sameRecording(original, song(title = " 验证 歌曲 ", duration = 218.0)))
        assertTrue(sameRecording(original, song(duration = 216_000.0)))
        assertFalse(sameRecording(original, song(title = "验证歌曲 (Live)")))
        assertFalse(sameRecording(original, song(album = "现场演唱会")))
        assertFalse(sameRecording(song(title = "验证歌曲 Live", album = "2000 演唱会"), song(title = "验证歌曲 Live", album = "2020 演唱会")))
        assertFalse(sameRecording(original, song(title = "验证歌曲 伴奏")))
        assertFalse(sameRecording(original, song(artist = "另一位歌手")))
        assertFalse(sameRecording(original, song(duration = 220.0)))
        assertFalse(sameRecording(original, song(duration = 0.0)))
        assertFalse(sameRecording(song(artist = "未知歌手"), song(artist = "未知歌手")))
        assertEquals(listOf("standard", "low", "high", "super"), recoveryQualities(listOf("low", "standard", "high", "super"), "standard"))

        val mvJson = JSONObject()
            .put("url", "https://upos-sz-mirrorcos.bilivideo.com/video-1080p.m4s")
            .put("audioUrl", "https://upos-sz-mirrorhw.bilivideo.com/audio-192k.m4s")
            .put("backupUrls", JSONArray().put("https://upos-sz-mirrorhw.bilivideo.com/video-1080p-bkp.m4s"))
            .put("backupAudioUrls", JSONArray().put("https://upos-sz-mirrorcos.bilivideo.com/audio-192k-bkp.m4s"))
            .put("quality", "1080p")
            .put("availableVideoQualities", JSONArray().put("360p").put("720p").put("1080p").put("4k"))
            .put("size", 52_428_800L)
        val parsedMv = tv.prism.playback.videoSource(mvJson, requestedQuality = "1080p")
        assertNotNull(parsedMv)
        assertEquals("https://upos-sz-mirrorcos.bilivideo.com/video-1080p.m4s", parsedMv!!.url)
        assertEquals("https://upos-sz-mirrorhw.bilivideo.com/audio-192k.m4s", parsedMv.audioUrl)
        assertEquals(listOf("https://upos-sz-mirrorhw.bilivideo.com/video-1080p-bkp.m4s"), parsedMv.backupUrls)
        assertEquals(listOf("https://upos-sz-mirrorcos.bilivideo.com/audio-192k-bkp.m4s"), parsedMv.backupAudioUrls)
        assertEquals("1080p", parsedMv.quality)
        assertEquals(listOf("360p", "720p", "1080p", "4k"), parsedMv.availableQualities.map { it.key })
    }

    @Test fun fallbackPreferenceDefaultsOffAndRoundTripsThroughBackup() = runBlocking {
        val isolated = storage()
        val prefs = isolated.getSharedPreferences("playback", Context.MODE_PRIVATE)
        val repository = Plugins(isolated, PluginClient(context))
        val library = MusicLibrary(isolated)
        assertFalse(prefs.getBoolean(SourceRecovery.PREFERENCE, false))
        prefs.edit().putBoolean(SourceRecovery.PREFERENCE, true).commit()
        val backup = LibraryBackup.build(isolated, library, repository)
        assertTrue(backup.getJSONObject("preferences").getJSONObject("playback").getBoolean(SourceRecovery.PREFERENCE))
        prefs.edit().putBoolean(SourceRecovery.PREFERENCE, false).commit()
        LibraryBackup.apply(isolated, library, repository, backup)
        assertTrue(prefs.getBoolean(SourceRecovery.PREFERENCE, false))
        backup.getJSONObject("preferences").getJSONObject("playback").remove(SourceRecovery.PREFERENCE)
        LibraryBackup.apply(isolated, library, repository, backup)
        assertFalse(prefs.getBoolean(SourceRecovery.PREFERENCE, false))
    }

    @Test fun backupRejectsInvalidInputAndRollsBackOnWriteFailure() = runBlocking {
        val incoming = storage()
        val incomingLibrary = MusicLibrary(incoming)
        incomingLibrary.create("备份里的歌单")
        val incomingPlugins = Plugins(incoming, PluginClient(context))
        val backup = LibraryBackup.build(incoming, incomingLibrary, incomingPlugins)

        val local = storage()
        val library = MusicLibrary(local)
        library.create("本机歌单")
        val plugins = Plugins(local, PluginClient(context))
        plugins.importSource("module.exports={platform:'保留的音源', getMediaSource(){return {}}}")
        val malformed = JSONObject(backup.toString()).apply { remove("plugins") }
        val malformedType = JSONObject(backup.toString()).put("plugins", JSONObject().put("plugins", "invalid"))
        for (invalid in listOf(malformed, malformedType)) {
            assertTrue(runCatching { LibraryBackup.apply(local, library, plugins, invalid) }.isFailure)
            assertEquals("本机歌单", library.state.value.playlists.single().name)
            assertEquals("保留的音源", plugins.state.value.plugins.single().name)
        }

        val failingPrefs = object : ContextWrapper(local) {
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
                val saved = local.getSharedPreferences(name, mode)
                return if (name != "playback") saved else object : android.content.SharedPreferences by saved {
                    override fun edit(): android.content.SharedPreferences.Editor {
                        val editor = saved.edit()
                        return object : android.content.SharedPreferences.Editor by editor {
                            override fun clear(): android.content.SharedPreferences.Editor {
                                editor.clear()
                                return this
                            }

                            override fun commit() = false
                        }
                    }
                }
            }
        }
        assertTrue(runCatching { LibraryBackup.apply(failingPrefs, library, plugins, backup) }.isFailure)
        assertEquals("本机歌单", library.state.value.playlists.single().name)
        assertEquals("本机歌单", MusicLibrary(local).state.value.playlists.single().name)
        assertEquals("保留的音源", plugins.state.value.plugins.single().name)
        assertEquals("保留的音源", Plugins(local, PluginClient(context)).state.value.plugins.single().name)
    }

    @Test fun exportCanBeRestoredWhileLibraryWrites() = runBlocking {
        val local = storage()
        val library = MusicLibrary(local)
        val plugins = Plugins(local, PluginClient(context))
        library.create("大量曲目", (1..1000).map { Song("fixture", JSONObject().put("id", it)) })
        val writes = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            repeat(6) { library.rename(library.state.value.playlists.single().id, "名称 $it") }
        }
        try {
            val backup = LibraryBackup.build(local, library, plugins)
            val restored = storage()
            val restoredLibrary = MusicLibrary(restored)
            LibraryBackup.apply(restored, restoredLibrary, Plugins(restored, PluginClient(context)), JSONObject(backup.toString()))
            assertEquals(1000, restoredLibrary.state.value.playlists.single().songs.size)
        } finally { writes.join() }
    }

    private inner class Fixture : AutoCloseable {
        val store = storage()
        val repository = Plugins(store, PluginClient(context))
        val requests = CopyOnWriteArrayList<String>()
        @Volatile var mode = "fallback"
        private val server = MockWebServer()
        lateinit var a: Plugin
        lateinit var b: Plugin
        private val audio = wave()
        init {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val url = request.requestUrl!!
                    requests += url.encodedPath + "?" + url.encodedQuery.orEmpty()
                    if (url.encodedPath.startsWith("/search/")) return json(JSONObject().put("data", JSONArray()
                        .put(item("live", "验证歌曲 (Live)"))
                        .put(item("wrong-artist").put("artist", "另一歌手"))
                        .put(item("wrong-duration").put("duration", 90))
                        .put(item("matched"))).put("isEnd", true))
                    if (url.encodedPath.startsWith("/resolve/")) {
                        val id = url.queryParameter("id")
                        val quality = url.queryParameter("quality")
                        val source = url.encodedPath.substringAfterLast('/')
                        if (id != "next" && mode == "unresolvable") return json(JSONObject())
                        val good = id == "next" ||
                            mode == "same" && source == "A" && quality == "high" ||
                            mode == "stepdown" && source == "A" && quality == "standard" ||
                            mode == "fallback" && source == "B" ||
                            mode == "slowGood" && source == "A"
                        val media = server.url(if (good) "/good.wav" else "/bad.wav").newBuilder()
                            .addQueryParameter("source", source).addQueryParameter("quality", quality).build()
                        val result = json(JSONObject().put("url", media.toString()).put("maxAge", 0))
                        return if (id != "next" && (mode == "slow" || mode == "slowGood")) result.setBodyDelay(2, TimeUnit.SECONDS) else result
                    }
                    return if (url.encodedPath == "/good.wav") MockResponse().setHeader("Content-Type", "audio/wav").setBody(Buffer().write(audio))
                    else MockResponse().setResponseCode(403)
                }
            }
            server.start()
        }
        private fun json(value: JSONObject) = MockResponse().setHeader("Content-Type", "application/json").setBody(value.toString())
        fun item(id: String, title: String = "验证歌曲") = JSONObject().put("id", id).put("title", title).put("artist", "验证歌手").put("duration", 30)
        suspend fun install() {
            for (source in listOf("A", "disabled", "B")) repository.importSource("""
                const axios=require('axios');
                module.exports={platform:'Recovery $source',supportedQualities:['standard','high'],
                  search:async function(){return (await axios.get('${server.url("/search/$source")}')).data},
                  getMediaSource:async function(song,quality){return (await axios.get('${server.url("/resolve/$source")}',{params:{id:song.id,quality}})).data},
                  getLyric:function(){return {rawLrc:'[00:00]来自 $source 的歌词'}}};
            """.trimIndent())
            val installed = repository.state.value.plugins
            a = installed.first { it.name == "Recovery A" }
            b = installed.first { it.name == "Recovery B" }
            repository.setEnabled(installed.first { it.name == "Recovery disabled" }.id, false)
        }
        override fun close() { server.shutdown() }
    }

    @Test fun recoveryTriesEveryOriginalTierAndSkipsDisabledSources() = runBlocking {
        Fixture().use { f ->
            f.install()
            val original = f.a.song(f.item("original"))
            val recovery = SourceRecovery(f.repository, original, original, "standard")
            assertEquals("standard", recovery.next()!!.quality)
            recovery.failed()
            assertEquals("high", recovery.next()!!.quality)
            recovery.failed()
            val replacement = recovery.next()!!
            assertEquals(f.b.id, replacement.song.pluginId)
            assertEquals("matched", replacement.song.data.getString("id"))
            assertEquals("standard", replacement.quality)
            assertTrue(f.requests.indexOfFirst { it.startsWith("/resolve/A?") && it.contains("quality=high") } <
                f.requests.indexOfFirst { it.startsWith("/search/B?") })
            recovery.failed(); assertEquals("high", recovery.next()!!.quality)
            recovery.failed(); assertNull(recovery.next())
            assertFalse(f.requests.any { it.contains("/disabled") || it.startsWith("/search/A") })
        }
    }

    @Test fun recoveryForceRefreshesCachedMediaSourceRegardlessOfDeprecatedCacheControl() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val isolated = storage()
            val repo = Plugins(isolated, PluginClient(context))
            // Plugin declares deprecated cacheControl:'no-store', yet MediaSource.maxAge:300 caches it;
            // SourceRecovery must still force-refresh a cached hit upon playback failure.
            repo.importSource(
                """
                const axios=require('axios');
                module.exports={platform:'Cached Recovery',cacheControl:'no-store',supportedQualities:['standard'],
                  getMediaSource:async function(song,quality){return (await axios.get('${server.url("/resolve")}',{params:{id:song.id,quality}})).data}};
                """.trimIndent(),
            )
            val plugin = repo.state.value.plugins.single()
            val song = plugin.song(JSONObject().put("id", "cached-track").put("title", "缓存曲目").put("artist", "歌手").put("duration", 180))
            server.enqueue(MockResponse().setBody("""{"url":"https://media.example.test/stale-cached.mp3","maxAge":300}"""))
            server.enqueue(MockResponse().setBody("""{"url":"https://media.example.test/fresh-reminted.mp3","maxAge":300}"""))

            // Prime the cache first.
            assertEquals("https://media.example.test/stale-cached.mp3", repo.mediaSource(plugin, song, "standard")!!.getString("url"))
            assertEquals(1, server.requestCount)

            val recovery = SourceRecovery(repo, song, song, "standard", allowCrossSource = false)
            val first = recovery.next()!!
            assertEquals("https://media.example.test/stale-cached.mp3", first.source.getString("url"))
            assertEquals(1, server.requestCount) // Served from cache.

            recovery.failed()
            val refreshed = recovery.next()!!
            assertEquals("https://media.example.test/fresh-reminted.mp3", refreshed.source.getString("url"))
            assertEquals(2, server.requestCount) // Force-refreshed via getMediaSource.

            // A non-cached (maxAge: 0) result from a plugin with deprecated cacheControl:'cache' is already fresh
            // and must NOT be redundantly re-fetched on failure.
            repo.importSource(
                """
                const axios=require('axios');
                module.exports={platform:'Uncached Recovery',cacheControl:'cache',supportedQualities:['standard'],
                  getMediaSource:async function(song,quality){return (await axios.get('${server.url("/resolve-zero")}',{params:{id:song.id,quality}})).data}};
                """.trimIndent(),
            )
            val zeroPlugin = repo.state.value.plugins.first { it.name == "Uncached Recovery" }
            val zeroSong = zeroPlugin.song(JSONObject().put("id", "zero-track").put("title", "实时曲目").put("artist", "歌手").put("duration", 180))
            server.enqueue(MockResponse().setBody("""{"url":"https://media.example.test/live-1.mp3","maxAge":0}"""))
            server.enqueue(MockResponse().setBody("""{"url":"https://media.example.test/live-2.mp3","maxAge":0}"""))

            val zeroRecovery = SourceRecovery(repo, zeroSong, zeroSong, "standard", allowCrossSource = false)
            assertEquals("https://media.example.test/live-1.mp3", zeroRecovery.next()!!.source.getString("url"))
            assertEquals(3, server.requestCount)
            zeroRecovery.failed()
            assertNull(zeroRecovery.next())
            assertEquals(3, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test fun nativePlaybackRecoveryKeepsQueueIdentityAndExistingFailureBehavior() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        Fixture().use { f ->
            f.install()
            val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            fun player() = activity.controller
            suspend fun await(label: String, check: () -> Boolean) {
                try {
                    withTimeout(35_000) {
                        while (true) {
                            var done = false
                            instrumentation.runOnMainSync { done = check() }
                            if (done) return@withTimeout
                            delay(50)
                        }
                    }
                } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                    throw AssertionError("$label: status=${activity.status} requests=${f.requests}", e)
                }
            }
            val original = f.a.song(f.item("original"))
            val next = f.a.song(f.item("next", "下一首"))
            await("controller connection") { player() != null }
            val originalLibrary = activity.library
            val originalPlugins = activity.plugins
            val originalResume = activity.resumeStore
            val originalPinned = activity.pinnedSources
            try {
                instrumentation.runOnMainSync {
                    activity.plugins = f.repository
                    activity.library = MusicLibrary(f.store)
                    activity.resumeStore = ResumeStore(f.store)
                    activity.pinnedSources = PinnedSources(f.store)
                }
                fun start(mode: String, enabled: Boolean) {
                    instrumentation.runOnMainSync {
                        player()!!.pause()
                        f.mode = mode; f.requests.clear()
                        activity.setAutoSourceFallback(enabled, false)
                        activity.queue = listOf(original, next)
                        activity.playAt(0, openPlayer = false, startAt = 1L)
                    }
                }
                fun loaded(song: Song) = activity.loadedKey == song.key && player()?.isPlaying == true
                start("same", true)
                await("same-source quality recovery") { loaded(original) && activity.playingQuality == "high" }
                assertFalse(f.requests.any { it.startsWith("/search/") })
                start("fallback", true)
                await("cross-source recovery after HTTP 403") { loaded(original) && activity.playbackSong()?.pluginId == f.b.id }
                instrumentation.runOnMainSync { assertEquals(original.key, activity.queue.first().key) }
                assertFalse(f.requests.any { it.startsWith("/search/A") || it.contains("/disabled") })
                start("unresolvable", true)
                await("recovery exhaustion advances queue") { loaded(next) && activity.queueIndex == 1 }
                assertTrue(f.requests.any { it.startsWith("/search/B") })
                start("unresolvable", false)
                await("disabled recovery retains automatic skip") { loaded(next) && activity.queueIndex == 1 }
                assertFalse(f.requests.any { it.startsWith("/search/") })
                start("httpFail", false)
                await("disabled recovery retains HTTP error behavior") { player()?.playerError != null }
                instrumentation.runOnMainSync { assertEquals(0, activity.queueIndex) }
                assertFalse(f.requests.any { it.startsWith("/search/") })
                val oldTrackId = ActiveQueue.attempt.item!!.mediaId
                start("slow", true)
                await("resolution starts before pause") { f.requests.any { it.startsWith("/resolve/A") } }
                instrumentation.runOnMainSync { activity.togglePlayback() }
                delay(2300)
                instrumentation.runOnMainSync { assertFalse(player()!!.playWhenReady); assertEquals("", activity.loadedKey) }
                assertFalse(f.requests.any { it.startsWith("/search/") })
                start("slowGood", false)
                await("normal resolution starts before pause") { f.requests.any { it.startsWith("/resolve/A") } }
                instrumentation.runOnMainSync {
                    assertTrue(activity.effectivePlayIntent())
                    activity.togglePlayback()
                    assertFalse(activity.effectivePlayIntent())
                }
                await("normal resolution prepares paused without auto-playing") {
                    activity.loadedKey == original.key && activity.playbackPhase == PlaybackPhase.Ready
                }
                instrumentation.runOnMainSync {
                    assertFalse("pausing during slow normal resolve must not auto-play once URL arrives", player()!!.playWhenReady)
                    activity.togglePlayback()
                }
                await("resuming after paused resolve plays immediately") {
                    loaded(original) && player()!!.playWhenReady
                }
                start("slowGood", false)
                await("normal resolution starts before pause-then-resume") { f.requests.any { it.startsWith("/resolve/A") } }
                instrumentation.runOnMainSync {
                    activity.togglePlayback()
                    assertFalse(activity.effectivePlayIntent())
                    activity.togglePlayback()
                    assertTrue(activity.effectivePlayIntent())
                }
                await("pause then resume during slow normal resolve plays when URL arrives") {
                    loaded(original) && player()!!.playWhenReady
                }
                start("slow", true)
                await("resolution starts before manual next") { f.requests.any { it.startsWith("/resolve/A") } }
                instrumentation.runOnMainSync { activity.playAt(1, openPlayer = false) }
                await("manual next wins") { loaded(next) }
                delay(2300)
                fun rejectLateEvents(oldId: String) {
                    instrumentation.runOnMainSync {
                        val phase = activity.playbackPhase
                        val position = activity.positionMs
                        val duration = activity.durationMs
                        assertNotEquals(oldId, ActiveQueue.attempt.item?.mediaId)
                        activity.onAttemptEvent(Bundle().apply {
                            putString("mediaId", oldId)
                            putBundle("error", PlaybackException("old connection", null,
                                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED).toBundle())
                        })
                        for (state in listOf(Player.STATE_ENDED, Player.STATE_READY)) {
                            activity.onAttemptEvent(Bundle().apply {
                                putString("mediaId", oldId)
                                putInt("state", state)
                                putLong("duration", 111L)
                            })
                        }
                        assertEquals(next.key, activity.queue[activity.queueIndex].key)
                        assertEquals(next.key, activity.loadedKey)
                        assertEquals(phase, activity.playbackPhase)
                        assertEquals(position, activity.positionMs)
                        assertEquals(duration, activity.durationMs)
                    }
                }
                rejectLateEvents(oldTrackId)
                for (tier in listOf("high", "standard")) {
                    val previous = ActiveQueue.attempt.item!!.mediaId
                    instrumentation.runOnMainSync { activity.switchQuality(tier) }
                    await("accepted $tier") {
                        activity.qualitySwitching.isEmpty() && activity.playingQuality == tier &&
                            ActiveQueue.attempt.item?.mediaId != previous && activity.playbackPhase == PlaybackPhase.Ready
                    }
                    rejectLateEvents(previous)
                }
                instrumentation.runOnMainSync {
                    activity.controller!!.pause()
                    activity.seekPlayback(9_000)
                    activity.saveResume()
                }
                withTimeout(5_000) {
                    while (activity.resumeStore.read()?.position != 9_000L) delay(30)
                }
                instrumentation.runOnMainSync {
                    activity.seekPlayback(0)
                    activity.saveResume()
                }
                withTimeout(5_000) {
                    while (activity.resumeStore.read()?.position != 0L) delay(30)
                }
                instrumentation.runOnMainSync {
                    activity.playMode = PlaybackMode.SEQUENTIAL
                    activity.seekPlayback(activity.durationMs - 250)
                    activity.resumePlayback()
                }
                await("sequential completion keeps final track selected") {
                    activity.playbackPhase == PlaybackPhase.Finished && activity.queueIndex == 1
                }
                instrumentation.runOnMainSync { activity.togglePlayback() }
                await("play after completion replays final track") { loaded(next) && activity.trustedPosition() < 5_000L }
                instrumentation.runOnMainSync { activity.removeQueueItem(1) }
                await("removing the final track stops at the preceding track") {
                    activity.playbackPhase == PlaybackPhase.Idle && activity.queueIndex == 0 && player()?.isPlaying == false
                }
            } finally {
                instrumentation.runOnMainSync {
                    activity.pauseRecoveryIfPending()
                    activity.exitingAfterResumeSave = true
                    activity.resetStream(player())
                    activity.playbackPhase = PlaybackPhase.Idle
                    activity.queue = emptyList(); activity.queueIndex = -1
                    activity.library = originalLibrary
                    activity.plugins = originalPlugins
                    activity.resumeStore = originalResume
                    activity.pinnedSources = originalPinned
                    activity.finish()
                }
            }
        }
    }

    @Test fun headStartRaceKeepsSlowPrimaryInTheRaceAndLetsFastWinnerWin() = runBlocking {
        // 1. Primary wins within head-start window -> fallback never starts.
        var fallbackStarted = false
        val fastPrimary = headStartRace(
            headStartMs = 300L,
            primary = { delay(40); RaceOutcome.Hit("primary-fast") },
            fallback = { fallbackStarted = true; RaceOutcome.Hit("fallback") },
        )
        assertEquals(RaceResult.Won("primary-fast", fromPrimary = true), fastPrimary)
        assertFalse(fallbackStarted)

        // 2. Primary exceeds head-start (420ms > 180ms), fallback starts at 180ms and misses at 230ms ->
        //    primary is NEVER killed at 180ms and still wins at 420ms!
        var fallbackRan = false
        val slowPrimaryStillWins = headStartRace(
            headStartMs = 180L,
            primary = { delay(420); RaceOutcome.Hit("primary-slow-valid") },
            fallback = { fallbackRan = true; delay(50); RaceOutcome.Miss },
        )
        assertTrue(fallbackRan)
        assertEquals(RaceResult.Won("primary-slow-valid", fromPrimary = true), slowPrimaryStillWins)

        // 3. Primary hangs (5s), fallback starts after 180ms and wins in 80ms -> finishes quickly & cancels primary.
        val startedAt = android.os.SystemClock.elapsedRealtime()
        var primaryCancelled = false
        val fallbackWinsAgainstHungPrimary = headStartRace(
            headStartMs = 180L,
            primary = {
                try { delay(5_000); RaceOutcome.Hit("too-late") }
                catch (e: kotlinx.coroutines.CancellationException) { primaryCancelled = true; throw e }
            },
            fallback = { delay(80); RaceOutcome.Hit("fallback-fast") },
        )
        val elapsed = android.os.SystemClock.elapsedRealtime() - startedAt
        assertEquals(RaceResult.Won("fallback-fast", fromPrimary = false), fallbackWinsAgainstHungPrimary)
        assertTrue(primaryCancelled)
        assertTrue("Expected < 1500ms, took ${elapsed}ms", elapsed < 1_500L)
    }

    @Test fun pinnedSourceBackupStepDownLyricsAndDuplicateQueueRemoval() = runBlocking {
        val isolated = storage()
        val repo = Plugins(isolated, PluginClient(context))
        val lib = MusicLibrary(isolated)
        repo.importSource("module.exports={platform:'Pin A', getMediaSource(){return {}}}")
        repo.importSource("module.exports={platform:'Pin B', getMediaSource(){return {}}}")
        val pinA = repo.state.value.plugins.first { it.name == "Pin A" }
        val pinB = repo.state.value.plugins.first { it.name == "Pin B" }
        val songA = pinA.song(JSONObject().put("id", "s1").put("title", "绑定测试").put("artist", "歌手").put("duration", 200))
        val songB = pinB.song(JSONObject().put("id", "s2").put("title", "绑定测试").put("artist", "歌手").put("duration", 200))
        val pins = PinnedSources(isolated)
        pins.pin(songA.key, songB)
        assertEquals(songB.key, pins.resolve(songA, repo.state.value.plugins)?.key)

        // Backup & restore round-trip preserves pinned_sources.
        val backup = LibraryBackup.build(isolated, lib, repo)
        val restoredCtx = storage()
        val restoredRepo = Plugins(restoredCtx, PluginClient(context))
        LibraryBackup.apply(restoredCtx, MusicLibrary(restoredCtx), restoredRepo, backup)
        assertEquals(songB.key, PinnedSources(restoredCtx).resolve(songA, restoredRepo.state.value.plugins)?.key)

        // End-to-end MainActivity verification: pin hit, self-heal, same-source step-down, slow lyrics, duplicate queue removal.
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        Fixture().use { f ->
            f.install()
            f.repository.importSource("""
                module.exports={
                  platform:'Slow Lyric Source',
                  getMediaSource:function(){return {}},
                  getLyric:async function(){
                    await new Promise(function(r){setTimeout(r, 420)});
                    return {rawLrc:'[00:01.00]慢源冲线成功'};
                  }
                };
            """.trimIndent())
            val slowLyricPlugin = f.repository.state.value.plugins.first { it.name == "Slow Lyric Source" }
            val activity = instrumentation.startActivitySync(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as MainActivity
            fun player() = activity.controller
            suspend fun await(label: String, check: () -> Boolean) {
                try {
                    withTimeout(25_000) {
                        while (true) {
                            var ok = false
                            instrumentation.runOnMainSync { ok = check() }
                            if (ok) return@withTimeout
                            delay(40)
                        }
                    }
                } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                    throw AssertionError(
                        "$label: status=${activity.status} phase=${activity.playbackPhase} " +
                            "plugin=${activity.playbackSong()?.pluginId} quality=${activity.playingQuality} " +
                            "lyric=${activity.lyricStatus} requests=${f.requests}",
                        e,
                    )
                }
            }
            await("controller connection") { player() != null }
            val originalLibrary = activity.library
            val originalPlugins = activity.plugins
            val originalResume = activity.resumeStore
            val originalPinned = activity.pinnedSources
            val originalQuality = activity.quality
            val originalHeadStart = activity.lyricHeadStartMs
            val originalLrclib = activity.lyricLrclib
            try {
                val testPins = PinnedSources(f.store)
                instrumentation.runOnMainSync {
                    activity.plugins = f.repository
                    activity.library = MusicLibrary(f.store)
                    activity.resumeStore = ResumeStore(f.store)
                    activity.pinnedSources = testPins
                }
                val original = f.a.song(f.item("original"))
                val next = f.a.song(f.item("next", "第二首"))

                // 1) Cross-source recovery pins A -> B; next play with autoSourceFallback=false uses B directly!
                instrumentation.runOnMainSync {
                    f.mode = "fallback"; f.requests.clear()
                    activity.setAutoSourceFallback(true, false)
                    activity.queue = listOf(original, next)
                    activity.playAt(0, openPlayer = false)
                }
                await("cross-source recovery pins B") {
                    activity.loadedKey == original.key &&
                        activity.playbackSong()?.pluginId == f.b.id &&
                        testPins.resolve(original, f.repository.state.value.plugins)?.pluginId == f.b.id
                }
                instrumentation.runOnMainSync {
                    player()!!.pause()
                    f.requests.clear()
                    activity.setAutoSourceFallback(false, false)
                    activity.playAt(0, openPlayer = false, restart = true)
                }
                await("subsequent play hits pinned B directly without searching") {
                    activity.loadedKey == original.key &&
                        player()?.isPlaying == true &&
                        activity.playbackSong()?.pluginId == f.b.id
                }
                assertFalse(f.requests.any { it.startsWith("/resolve/A") || it.startsWith("/search/") })

                // 2) Self-healing: when pinned B fails (HTTP 403 in mode="same") and A("high") works,
                //    stale pin is evicted and A recovers!
                instrumentation.runOnMainSync {
                    player()!!.pause()
                    f.mode = "same"; f.requests.clear()
                    activity.quality = "high"
                    activity.playAt(0, openPlayer = false, restart = true)
                }
                await("stale pin B self-heals back to original A") {
                    activity.loadedKey == original.key &&
                        player()?.isPlaying == true &&
                        activity.playbackSong()?.pluginId == f.a.id
                }
                assertNull(testPins.resolve(original, f.repository.state.value.plugins))

                // 3) Same-source downward tier step-down when autoSourceFallback == false:
                //    quality="high" fails HTTP 403 on A, automatically steps down to "standard" on A!
                instrumentation.runOnMainSync {
                    player()!!.pause()
                    f.mode = "stepdown"; f.requests.clear()
                    activity.setAutoSourceFallback(false, false)
                    activity.quality = "high"
                    activity.playAt(0, openPlayer = false, restart = true)
                }
                await("same-source downward tier fallback succeeds with autoSourceFallback=false") {
                    activity.loadedKey == original.key &&
                        player()?.isPlaying == true &&
                        activity.playingQuality == "standard"
                }
                assertFalse(f.requests.any { it.startsWith("/search/") })

                // 4) Slow primary lyrics (> headStartMs) is NOT killed and wins when external misses!
                val uniqueLyricSong = slowLyricPlugin.song(
                    JSONObject().put("id", "lyric-1")
                        .put("title", "不存在的测试曲目_${UUID.randomUUID()}")
                        .put("artist", "不存在的测试歌手")
                        .put("duration", 199),
                )
                instrumentation.runOnMainSync {
                    activity.lyricHeadStartMs = 150L
                    activity.lyricLrclib = true
                    activity.loadLyrics(slowLyricPlugin, uniqueLyricSong)
                }
                await("slow primary lyric wins after head-start elapsed") {
                    activity.lyricStatus == LyricStatus.Ready &&
                        activity.lyrics.any { it.text.contains("慢源冲线成功") }
                }

                // 5) Removing duplicate song at index 2 preserves currently playing song at index 0;
                //    removing duplicate song at index 0 while playing index 2 shifts queueIndex to 1.
                instrumentation.runOnMainSync {
                    f.mode = "stepdown"
                    activity.quality = "standard"
                    activity.playMode = PlaybackMode.SHUFFLE
                    ActiveQueue.replace(listOf(original, next, original), start = 0, radioMode = false, shuffle = true)
                    activity.queueIndex = 0
                    activity.removeQueueItem(2)
                    assertEquals(2, activity.queue.size)
                    assertEquals(0, activity.queueIndex)
                    assertEquals(original.key, activity.queue[0].key)
                    assertEquals(next.key, activity.queue[1].key)

                    ActiveQueue.replace(listOf(original, next, original), start = 2, radioMode = false, shuffle = true)
                    activity.queueIndex = 2
                    activity.removeQueueItem(0)
                    assertEquals(2, activity.queue.size)
                    assertEquals(1, activity.queueIndex)
                    assertEquals(next.key, activity.queue[0].key)
                    assertEquals(original.key, activity.queue[1].key)
                }

                // 6) Selecting an alternate source from queue/playlist menu replaces source in-place,
                //    keeps original song identity in queue (no extra item inserted), and pins on STATE_READY.
                val alternateB = f.b.song(f.item("alt-b"))
                instrumentation.runOnMainSync {
                    f.mode = "fallback"
                    testPins.unpin(original.key)
                    ActiveQueue.replace(listOf(original, next), start = 0, radioMode = false, shuffle = false)
                    activity.queueIndex = 0
                    activity.playAlternateSource(
                        original = original,
                        candidateSong = alternateB,
                        matchesRecording = true,
                        targetQueueIndex = 0,
                        preservePauseState = false,
                    )
                }
                await("playAlternateSource replaces in-place and pins B without adding queue duplicate") {
                    activity.queue.size == 2 &&
                        activity.queue[0].key == original.key &&
                        activity.loadedKey == original.key &&
                        activity.playbackSong()?.key == alternateB.key &&
                        testPins.resolve(original, f.repository.state.value.plugins)?.key == alternateB.key
                }
            } finally {
                instrumentation.runOnMainSync {
                    activity.pauseRecoveryIfPending()
                    activity.exitingAfterResumeSave = true
                    activity.resetStream(player())
                    activity.playbackPhase = PlaybackPhase.Idle
                    activity.queue = emptyList(); activity.queueIndex = -1
                    activity.quality = originalQuality
                    activity.lyricHeadStartMs = originalHeadStart
                    activity.lyricLrclib = originalLrclib
                    activity.library = originalLibrary
                    activity.plugins = originalPlugins
                    activity.resumeStore = originalResume
                    activity.pinnedSources = originalPinned
                    activity.finish()
                }
            }
        }
    }

    @Test fun accountFeedCacheInvalidatesOnLifecycleEventsAndNeverPersistsInBackup() = runBlocking {
        val server = MockWebServer()
        val hits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val count = hits.incrementAndGet()
                val cookie = request.requestUrl?.queryParameter("ck").orEmpty()
                val tag = if (cookie.isNotBlank()) cookie else "anon-$count"
                return MockResponse().setResponseCode(200).setBody(
                    """{"isEnd":true,"data":[{"id":"pl-$tag-$count","title":"极密账号歌单-$tag-$count","worksNum":$count}]}"""
                )
            }
        }
        server.start()
        try {
            val isolated = storage()
            val library = MusicLibrary(isolated)
            val repo = Plugins(isolated, PluginClient(context))
            val endpoint = server.url("/playlists").toString()
            val url = "https://example.invalid/account-lifecycle.js"
            fun scriptFor(version: String) = """
                module.exports = {
                  platform: 'AccountLifecycleSource',
                  version: '$version',
                  userVariables: [{ key: 'cookie', name: 'Cookie' }],
                  getMusicSheetInfo() { return { musicList: [], isEnd: true }; },
                  async getUserPlaylists(page) {
                    const ck = (env.getUserVariables().cookie) || '';
                    const res = await fetch(${JSONObject.quote(endpoint)} + '?p=' + page + '&ck=' + encodeURIComponent(ck));
                    return await res.json();
                  }
                };
            """.trimIndent()

            assertFalse(repo.importSource(scriptFor("1.0.0"), url).failed)
            val initialId = repo.state.value.plugins.first { it.name == "AccountLifecycleSource" }.id
            fun currentPlugin() = repo.state.value.plugins.first { it.id == initialId }

            // 1) setVariables invalidates cache & fetches fresh data with new credentials.
            repo.setVariables(initialId, JSONObject().put("cookie", "userA"))
            val pA = currentPlugin()
            val revA = repo.accountFeedRevision(pA)
            val feedA = repo.fetchAccountFeed(pA, AccountFeedType.USER_PLAYLISTS)
            assertEquals(1, hits.get())
            assertTrue(feedA.playlists.single().title.contains("userA"))
            assertNotNull(repo.cachedAccountFeed(pA, AccountFeedType.USER_PLAYLISTS))

            repo.setVariables(initialId, JSONObject().put("cookie", "userB"))
            val pB = currentPlugin()
            assertNotEquals(revA, repo.accountFeedRevision(pB))
            assertNull(repo.cachedAccountFeed(pA, AccountFeedType.USER_PLAYLISTS))
            assertNull(repo.cachedAccountFeed(pB, AccountFeedType.USER_PLAYLISTS))
            val feedB = repo.fetchAccountFeed(pB, AccountFeedType.USER_PLAYLISTS)
            assertEquals(2, hits.get())
            assertTrue(feedB.playlists.single().title.contains("userB"))

            // 2) resetConfiguration (logout + clearCookies) invalidates cache immediately.
            val resetFailures = repo.resetConfiguration(initialId)
            assertTrue("resetConfiguration should succeed: $resetFailures", resetFailures.isEmpty())
            val pReset = currentPlugin()
            assertNull(repo.cachedAccountFeed(pB, AccountFeedType.USER_PLAYLISTS))
            assertNull(repo.cachedAccountFeed(pReset, AccountFeedType.USER_PLAYLISTS))

            // 3) clearAccountFeeds (cookie-only QR login path with unchanged empty variables) invalidates cache.
            val revBeforeClear = repo.accountFeedRevision(pReset)
            repo.fetchAccountFeed(pReset, AccountFeedType.USER_PLAYLISTS)
            assertEquals(3, hits.get())
            assertNotNull(repo.cachedAccountFeed(pReset, AccountFeedType.USER_PLAYLISTS))
            repo.clearAccountFeeds(initialId)
            assertNotEquals(revBeforeClear, repo.accountFeedRevision(pReset))
            assertNull(repo.cachedAccountFeed(pReset, AccountFeedType.USER_PLAYLISTS))
            repo.fetchAccountFeed(pReset, AccountFeedType.USER_PLAYLISTS)
            assertEquals(4, hits.get())

            // 4) setEnabled(false) invalidates cache immediately.
            assertNotNull(repo.cachedAccountFeed(pReset, AccountFeedType.USER_PLAYLISTS))
            repo.setEnabled(initialId, false)
            assertNull(repo.cachedAccountFeed(currentPlugin(), AccountFeedType.USER_PLAYLISTS))
            repo.setEnabled(initialId, true)
            repo.fetchAccountFeed(currentPlugin(), AccountFeedType.USER_PLAYLISTS)
            assertEquals(5, hits.get())

            // 5) savePlugin update (importSource with newer version at same URL) invalidates cache.
            val revBeforeUpdate = repo.accountFeedRevision(currentPlugin())
            assertFalse(repo.importSource(scriptFor("2.0.0"), url).failed)
            val pV2 = currentPlugin()
            assertNotEquals(revBeforeUpdate, repo.accountFeedRevision(pV2))
            assertNull(repo.cachedAccountFeed(pV2, AccountFeedType.USER_PLAYLISTS))
            val feedV2 = repo.fetchAccountFeed(pV2, AccountFeedType.USER_PLAYLISTS)
            assertEquals(6, hits.get())
            val secretPlaylistTitle = feedV2.playlists.single().title

            // 6) LibraryBackup export must NOT persist account feed data, and restoreBackup clears all cached feeds.
            val backupJson = LibraryBackup.build(isolated, library, repo)
            val backupText = backupJson.toString()
            assertFalse("Backup must never contain cached account feed titles", backupText.contains(secretPlaylistTitle))
            assertFalse("Backup must not contain accountFeeds section", backupJson.has("accountFeeds"))
            LibraryBackup.apply(isolated, library, repo, backupJson)
            assertNull("restoreBackup must clear all cached account feeds", repo.cachedAccountFeed(currentPlugin(), AccountFeedType.USER_PLAYLISTS))

            // 6b) clearAllAccountFeeds(preserveAuthSession = true) clears cache while keeping accountFeedSessionRevision intact.
            val pBeforeCacheClear = currentPlugin()
            val sessionRevBeforeCacheClear = repo.accountFeedSessionRevision(pBeforeCacheClear)
            repo.fetchAccountFeed(pBeforeCacheClear, AccountFeedType.USER_PLAYLISTS)
            assertEquals(7, hits.get())
            assertNotNull(repo.cachedAccountFeed(pBeforeCacheClear, AccountFeedType.USER_PLAYLISTS))
            repo.clearAllAccountFeeds(preserveAuthSession = true)
            assertNull(repo.cachedAccountFeed(pBeforeCacheClear, AccountFeedType.USER_PLAYLISTS))
            assertEquals(sessionRevBeforeCacheClear, repo.accountFeedSessionRevision(pBeforeCacheClear))

            // 7) remove invalidates cache and bumps session revision immediately.
            val pBeforeRemove = currentPlugin()
            repo.fetchAccountFeed(pBeforeRemove, AccountFeedType.USER_PLAYLISTS)
            assertEquals(8, hits.get())
            assertNotNull(repo.cachedAccountFeed(pBeforeRemove, AccountFeedType.USER_PLAYLISTS))
            repo.remove(initialId)
            assertNull(repo.cachedAccountFeed(pBeforeRemove, AccountFeedType.USER_PLAYLISTS))
            assertNotEquals(sessionRevBeforeCacheClear, repo.accountFeedSessionRevision(pBeforeRemove))
            repo.awaitTierRefresh()
        } finally {
            server.shutdown()
        }
    }

    @Test fun accountFeedInFlightFetchDiscardsStaleWriteAfterResetOrClear() = runBlocking {
        val req1Started = CountDownLatch(1)
        val req1Gate = CountDownLatch(1)
        val req2Started = CountDownLatch(1)
        val req2Gate = CountDownLatch(1)
        val req3Started = CountDownLatch(1)
        val req3Gate = CountDownLatch(1)
        val radarSeq = AtomicInteger(0)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.requestUrl?.encodedPath) {
                    "/playlists" -> {
                        req1Started.countDown()
                        assertTrue("Timed out waiting for req1Gate", req1Gate.await(15, TimeUnit.SECONDS))
                        MockResponse().setResponseCode(200).setBody(
                            """{"isEnd":true,"data":[{"id":"stale-pl","title":"注销前私密歌单"}]}"""
                        )
                    }
                    "/daily" -> {
                        req2Started.countDown()
                        assertTrue("Timed out waiting for req2Gate", req2Gate.await(15, TimeUnit.SECONDS))
                        MockResponse().setResponseCode(200).setBody(
                            """{"isEnd":true,"data":[{"id":"stale-daily","title":"重置前私密日推","artist":"歌手"}]}"""
                        )
                    }
                    "/radar" -> {
                        if (radarSeq.incrementAndGet() == 1) {
                            req3Started.countDown()
                            assertTrue("Timed out waiting for req3Gate", req3Gate.await(15, TimeUnit.SECONDS))
                            MockResponse().setResponseCode(200).setBody(
                                """{"isEnd":true,"data":[{"id":"radar-old","title":"旧雷达曲A","artist":"歌手"}]}"""
                            )
                        } else {
                            MockResponse().setResponseCode(200).setBody(
                                """{"isEnd":true,"data":[{"id":"radar-new","title":"新雷达曲B","artist":"歌手"}]}"""
                            )
                        }
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val isolated = storage()
            val repo = Plugins(isolated, PluginClient(context, workerLimitOverride = 2))
            val playlistsUrl = server.url("/playlists").toString()
            val dailyUrl = server.url("/daily").toString()
            val radarUrl = server.url("/radar").toString()
            val script = """
                module.exports = {
                  platform: 'AccountRaceSource',
                  userVariables: [{ key: 'cookie', name: 'Cookie' }],
                  getMusicSheetInfo() { return { musicList: [], isEnd: true }; },
                  async getUserPlaylists() {
                    const res = await fetch(${JSONObject.quote(playlistsUrl)});
                    return await res.json();
                  },
                  async getDailyRecommendations() {
                    const res = await fetch(${JSONObject.quote(dailyUrl)});
                    return await res.json();
                  },
                  async getPersonalRadar() {
                    const res = await fetch(${JSONObject.quote(radarUrl)});
                    return await res.json();
                  }
                };
            """.trimIndent()

            assertFalse(repo.importSource(script, "https://example.invalid/acct-race.js").failed)
            val pluginId = repo.state.value.plugins.first { it.name == "AccountRaceSource" }.id
            repo.setVariables(pluginId, JSONObject().put("cookie", "session=active"))
            val plugin = repo.state.value.plugins.first { it.id == pluginId }

            // Case 1: clearAccountFeeds while fetch is in-flight -> late response MUST NOT populate cache.
            val fetchBeforeClear = async(Dispatchers.Default) { repo.fetchAccountFeed(plugin, AccountFeedType.USER_PLAYLISTS) }
            assertTrue("Playlists fetch did not reach server", req1Started.await(15, TimeUnit.SECONDS))
            repo.clearAccountFeeds(pluginId)
            req1Gate.countDown()
            fetchBeforeClear.await()
            assertNull("Cleared feed must not be resurrected by late in-flight fetch", repo.cachedAccountFeed(plugin, AccountFeedType.USER_PLAYLISTS))

            // Case 2: resetConfiguration while fetch is in-flight -> late/cancelled response MUST NOT populate cache.
            val fetchBeforeReset = async(Dispatchers.Default) {
                runCatching { repo.fetchAccountFeed(plugin, AccountFeedType.DAILY_RECOMMEND) }
            }
            assertTrue("Daily fetch did not reach server", req2Started.await(15, TimeUnit.SECONDS))
            val failures = repo.resetConfiguration(pluginId)
            assertTrue("resetConfiguration should succeed: $failures", failures.isEmpty())
            req2Gate.countDown()
            fetchBeforeReset.await()
            val afterReset = repo.state.value.plugins.first { it.id == pluginId }
            assertNull("Reset plugin must not cache stale daily recommendations", repo.cachedAccountFeed(afterReset, AccountFeedType.DAILY_RECOMMEND))
            assertNull("Old plugin revision must not have cached daily recommendations", repo.cachedAccountFeed(plugin, AccountFeedType.DAILY_RECOMMEND))

            // Case 3: Slow fetch A superseded by fast forceRefresh B -> cache keeps B, never overwritten by A.
            val fetchSlow = async(Dispatchers.Default) { repo.fetchAccountFeed(afterReset, AccountFeedType.PERSONAL_RADAR) }
            assertTrue("Slow radar fetch did not reach server", req3Started.await(15, TimeUnit.SECONDS))
            val fastResult = repo.fetchAccountFeed(afterReset, AccountFeedType.PERSONAL_RADAR, forceRefresh = true)
            assertEquals("新雷达曲B", fastResult.songs.single().title)
            req3Gate.countDown()
            fetchSlow.await()
            assertEquals("新雷达曲B", repo.cachedAccountFeed(afterReset, AccountFeedType.PERSONAL_RADAR)?.songs?.single()?.title)
            repo.awaitTierRefresh()
        } finally {
            req1Gate.countDown()
            req2Gate.countDown()
            req3Gate.countDown()
            server.shutdown()
        }
    }

    @Test fun phoneRemoteAccountFeedsHonorPartyModePreservePrivateFieldsAndRejectStaleTokens() = runBlocking {
        val isolated = storage()
        val repo = Plugins(isolated, PluginClient(context))
        val script = """
            module.exports = {
              platform: 'RemoteAccountFeedSource',
              userVariables: [{ key: 'cookie', name: 'Cookie' }],
              getUserPlaylists(page) {
                if (page === 1) {
                  return {
                    isEnd: false,
                    data: [
                      { id: 'rpl-1', title: '远程账号歌单', worksNum: 3, _ssrc: 'remote_priv', _srcOrder: 7 }
                    ]
                  };
                }
                if (page === 2) {
                  return {
                    isEnd: false,
                    data: [
                      { id: 'rpl-2', title: '远程账号歌单2', worksNum: 5, _ssrc: 'remote_priv', _srcOrder: 8 }
                    ]
                  };
                }
                return {
                  isEnd: true,
                  data: [
                    { id: 'rpl-3', title: '远程账号歌单3', worksNum: 2, _ssrc: 'remote_priv', _srcOrder: 9 }
                  ]
                };
              },
              getMusicSheetInfo(item, page) {
                return {
                  isEnd: true,
                  musicList: [
                    { id: 'rtrk-1', title: item._ssrc + ':' + item._srcOrder + ':p' + page, artist: '远端歌手' }
                  ]
                };
              },
              getDailyRecommendations() {
                return { isEnd: true, data: [{ id: 'rd-1', title: '远程日推', artist: '歌手' }] };
              },
              getPersonalRadar() {
                return { isEnd: true, data: [{ id: 'rr-1', title: '远程雷达', artist: '歌手' }] };
              }
            };
        """.trimIndent()
        assertFalse(repo.importSource(script, "https://example.invalid/remote-account-feed.js").failed)
        val pluginId = repo.state.value.plugins.first { it.name == "RemoteAccountFeedSource" }.id
        repo.setVariables(pluginId, JSONObject().put("cookie", "token=v1"))

        // 1) PhoneRemoteSnapshot.sources exposes capability flags in normal mode and omits them in party mode.
        val normalSnapshot = JSONObject(
            PhoneRemoteSnapshot().apply {
                sources(repo, importTarget = "", importCapableCount = 0, replacement = null, partyMode = false)
            }.encode()
        )
        val normalSource = normalSnapshot.getJSONArray("sources").getJSONObject(0)
        assertTrue(normalSource.optBoolean("supportsUserPlaylists"))
        assertTrue(normalSource.optBoolean("supportsDailyRecommend"))
        assertTrue(normalSource.optBoolean("supportsPersonalRadar"))

        val partySnapshot = JSONObject(
            PhoneRemoteSnapshot().apply {
                sources(repo, importTarget = "", importCapableCount = 0, replacement = null, partyMode = true)
            }.encode()
        )
        val partySource = partySnapshot.getJSONArray("sources").getJSONObject(0)
        assertFalse(partySource.has("supportsUserPlaylists"))
        assertFalse(partySource.has("supportsDailyRecommend"))
        assertFalse(partySource.has("supportsPersonalRadar"))

        // 2) PhoneRemoteCommands rejects accountFeed in party mode; works in normal mode.
        var partyMode = true
        var nowMs = 1_000_000L
        val playedSongs = mutableListOf<Song>()
        val commands = PhoneRemoteCommands(
            isRestoring = { false },
            isPartyMode = { partyMode },
            playback = PhoneRemoteCommands.Playback(
                toggle = {},
                step = {},
                favorite = {},
                seek = {},
                playQueueItem = { _, _ -> },
                queuePage = {},
                quality = {},
            ),
            search = PhoneRemoteCommands.Search(
                start = { _, _ -> },
                select = { _, _, _, _, _, _ -> },
                more = {},
                type = {},
                source = { _, _ -> },
            ),
            sources = PhoneRemoteCommands.Sources(
                plugins = repo,
                runContentTask = { _, _, _ -> JSONObject().put("ok", true).toString() },
                importPlaylist = { _, _, _ -> JSONObject().put("ok", true).toString() },
                resolveReplacement = { _, _, _ -> },
            ),
            app = PhoneRemoteCommands.App(
                preference = { _, _ -> },
                toggleMiniLyrics = {},
                homeShelf = { _, _ -> },
                showPlayer = {},
                page = {},
                backup = { "{}" },
                restore = {},
            ),
            accountFeeds = PhoneRemoteCommands.AccountFeeds(
                resolvePlugin = { id -> repo.state.value.plugins.firstOrNull { it.id == id } },
                revisionOf = { p -> repo.accountFeedRevision(p) },
                sessionRevisionOf = { p -> repo.accountFeedSessionRevision(p) },
                fetchFeed = { p, type, append, forceRefresh, basePage ->
                    repo.fetchAccountFeed(
                        p,
                        type,
                        append = append,
                        forceRefresh = forceRefresh,
                        clock = { nowMs },
                        basePage = basePage,
                    )
                },
                fetchSubjectPage = { p, _, rawItem, page ->
                    val resp = repo.client.call(
                        p.source,
                        p.variables,
                        "getMusicSheetInfo",
                        JSONArray().put(rawItem).put(page),
                        p.id,
                    ) as JSONObject
                    val arr = resp.optJSONArray("musicList") ?: JSONArray()
                    val songs = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(p::song) }
                    PhoneRemoteCommands.AccountSheetPage(
                        title = rawItem.optString("title"),
                        subtitle = p.displayName,
                        artwork = rawItem.optString("artwork"),
                        songs = songs,
                        page = page,
                        hasMore = !resp.optBoolean("isEnd", true),
                    )
                },
                openSubjectOnTv = { _, _, _ -> },
                playSingle = { song -> playedSongs += song },
                playCollection = { _, _ -> },
                enqueueSong = { _, _ -> true },
            ),
        )

        val feedRequest = JSONObject()
            .put("type", "accountFeed")
            .put("value", JSONObject().put("id", pluginId).put("kind", "userPlaylists").toString())
            .toString()
        val partyResp = JSONObject(commands.execute("guest-1", feedRequest))
        assertFalse("accountFeed must be rejected in party mode", partyResp.optBoolean("ok"))
        assertTrue(partyResp.optString("error").contains("聚会点歌模式"))

        // 3) Normal mode: accountFeed -> seamless append after 5-min TTL via basePage -> accountFeedSheet preserves _ssrc / _srcOrder.
        partyMode = false
        val feedResp = JSONObject(commands.execute("owner-1", feedRequest))
        assertTrue("Expected ok accountFeed response: $feedResp", feedResp.optBoolean("ok"))
        val token = feedResp.getString("token")
        assertTrue(token.isNotBlank())
        assertEquals("远程账号歌单", feedResp.getJSONArray("items").getJSONObject(0).getString("title"))
        assertFalse(feedResp.optBoolean("isEnd"))

        // Advance past 5-min TTL so cache expires, then append with token -> must succeed seamlessly via basePage!
        nowMs += 300_001L
        val currentPlugin = repo.state.value.plugins.first { it.id == pluginId }
        assertNull(repo.cachedAccountFeed(currentPlugin, AccountFeedType.USER_PLAYLISTS, nowMs))
        val appendAfterTtlResp = JSONObject(
            commands.execute(
                "owner-1",
                JSONObject()
                    .put("type", "accountFeed")
                    .put("value", JSONObject().put("id", pluginId).put("kind", "userPlaylists").put("append", true).put("token", token).toString())
                    .toString(),
            )
        )
        assertTrue("Append after TTL expiry via token/basePage must succeed: $appendAfterTtlResp", appendAfterTtlResp.optBoolean("ok"))
        assertEquals(2, appendAfterTtlResp.getInt("page"))
        assertFalse(appendAfterTtlResp.optBoolean("isEnd"))
        val appendedItems = appendAfterTtlResp.getJSONArray("items")
        assertEquals(2, appendedItems.length())
        assertEquals("远程账号歌单", appendedItems.getJSONObject(0).getString("title"))
        assertEquals("远程账号歌单2", appendedItems.getJSONObject(1).getString("title"))
        val activeToken = appendAfterTtlResp.getString("token")

        val dailyResp = JSONObject(
            commands.execute(
                "owner-1",
                JSONObject()
                    .put("type", "accountFeed")
                    .put("value", JSONObject().put("id", pluginId).put("kind", "dailyRecommend").toString())
                    .toString(),
            )
        )
        assertTrue("Expected ok dailyRecommend response: $dailyResp", dailyResp.optBoolean("ok"))
        val dailyToken = dailyResp.getString("token")

        // 4) Cache-only clear (preserveAuthSession = true):
        //    - Opening a playlist & playing a track with existing tokens MUST STILL SUCCEED (not session_changed).
        //    - Appending on the stale cache MUST return ok == false with code == "cache_expired".
        repo.clearAllAccountFeeds(preserveAuthSession = true)
        val sheetRequest = JSONObject()
            .put("type", "accountFeedSheet")
            .put("value", JSONObject().put("token", activeToken).put("itemIndex", 0).put("page", 1).toString())
            .toString()
        val sheetResp = JSONObject(commands.execute("owner-1", sheetRequest))
        assertTrue("Opening playlist after cache-only clear must still succeed: $sheetResp", sheetResp.optBoolean("ok"))
        val sheetToken = sheetResp.getString("sheetToken")
        assertEquals("remote_priv:7:p1", sheetResp.getJSONArray("items").getJSONObject(0).getString("title"))

        val playDailyResp = JSONObject(
            commands.execute(
                "owner-1",
                JSONObject()
                    .put("type", "accountFeedPlay")
                    .put("value", JSONObject().put("token", dailyToken).put("index", 0).toString())
                    .toString(),
            )
        )
        assertTrue("Playing track after cache-only clear must still succeed: $playDailyResp", playDailyResp.optBoolean("ok"))
        assertEquals("远程日推", playedSongs.lastOrNull()?.title)

        val appendAfterCacheClearResp = JSONObject(
            commands.execute(
                "owner-1",
                JSONObject()
                    .put("type", "accountFeed")
                    .put("value", JSONObject().put("id", pluginId).put("kind", "userPlaylists").put("append", true).put("token", activeToken).toString())
                    .toString(),
            )
        )
        assertFalse("Appending after cache-only clear must fail: $appendAfterCacheClearResp", appendAfterCacheClearResp.optBoolean("ok"))
        assertEquals("cache_expired", appendAfterCacheClearResp.optString("code"))

        // Unknown / evicted token must return distinct code == "token_expired" (not session_changed).
        val evictedTokenResp = JSONObject(
            commands.execute(
                "owner-1",
                JSONObject()
                    .put("type", "accountFeedSheet")
                    .put("value", JSONObject().put("token", "deadbeef0000000000000000").put("itemIndex", 0).put("page", 1).toString())
                    .toString(),
            )
        )
        assertFalse(evictedTokenResp.optBoolean("ok"))
        assertEquals("token_expired", evictedTokenResp.optString("code"))

        // After resetConfiguration, reusing the old feed token and sheet token must fail with code == "session_changed".
        val resetFailures = repo.resetConfiguration(pluginId)
        assertTrue("resetConfiguration should succeed: $resetFailures", resetFailures.isEmpty())
        val staleSheetResp = JSONObject(commands.execute("owner-1", sheetRequest))
        assertFalse(staleSheetResp.optBoolean("ok"))
        assertEquals("session_changed", staleSheetResp.optString("code"))
        assertTrue(staleSheetResp.optString("message").contains("已变更") || staleSheetResp.optString("error").contains("已变更"))

        val playOldSheetRequest = JSONObject()
            .put("type", "accountFeedPlay")
            .put("value", JSONObject().put("token", sheetToken).put("index", 0).toString())
            .toString()
        val stalePlayResp = JSONObject(commands.execute("owner-1", playOldSheetRequest))
        assertFalse(stalePlayResp.optBoolean("ok"))
        assertEquals("session_changed", stalePlayResp.optString("code"))
        assertTrue(stalePlayResp.optString("message").contains("已变更") || stalePlayResp.optString("error").contains("已变更"))

        // After clearAccountFeeds (cookie-only QR path), reusing a newly minted token must also fail with code == "session_changed".
        val feedResp2 = JSONObject(commands.execute("owner-1", feedRequest))
        assertTrue(feedResp2.optBoolean("ok"))
        val token2 = feedResp2.getString("token")
        repo.clearAccountFeeds(pluginId)
        val staleAfterClear = JSONObject(
            commands.execute(
                "owner-1",
                JSONObject()
                    .put("type", "accountFeedSheet")
                    .put("value", JSONObject().put("token", token2).put("itemIndex", 0).put("page", 1).toString())
                    .toString(),
            )
        )
        assertFalse(staleAfterClear.optBoolean("ok"))
        assertEquals("session_changed", staleAfterClear.optString("code"))
        assertTrue(staleAfterClear.optString("message").contains("已变更") || staleAfterClear.optString("error").contains("已变更"))
        repo.awaitTierRefresh()
    }

    @Test fun phoneRemoteSnapshotExposesAccountFeedEligibilityAndHidesInPartyMode() = runBlocking {
        val isolated = storage()
        val repo = Plugins(isolated, PluginClient(context))
        val script = """
            module.exports = {
              platform: 'SnapshotEligibilitySource',
              userVariables: [{ key: 'cookie', name: 'Cookie' }],
              getMusicSheetInfo() { return { musicList: [], isEnd: true }; },
              getUserPlaylists() { return { isEnd: true, data: [] }; },
              getDailyRecommendations() { return { isEnd: true, data: [] }; }
            };
        """.trimIndent()
        assertFalse(repo.importSource(script, "https://example.invalid/snapshot-elig.js").failed)
        val pluginId = repo.state.value.plugins.first { it.name == "SnapshotEligibilitySource" }.id

        fun snapshotSource(partyMode: Boolean): JSONObject {
            val root = JSONObject(
                PhoneRemoteSnapshot().apply {
                    sources(repo, importTarget = "", importCapableCount = 0, replacement = null, partyMode = partyMode)
                }.encode()
            )
            return root.getJSONArray("sources").getJSONObject(0)
        }

        // 1) Unconfigured feed plugin: accountFeedReady == false, accountFeedNeedsLogin == true.
        val unconfigured = snapshotSource(partyMode = false)
        assertFalse(unconfigured.getBoolean("accountFeedReady"))
        assertTrue(unconfigured.getBoolean("accountFeedNeedsLogin"))

        // 2) After setVariables with non-blank credentials: accountFeedReady == true, accountFeedNeedsLogin == false.
        repo.setVariables(pluginId, JSONObject().put("cookie", "MUSIC_U=valid"))
        val withVars = snapshotSource(partyMode = false)
        assertTrue(withVars.getBoolean("accountFeedReady"))
        assertFalse(withVars.getBoolean("accountFeedNeedsLogin"))

        // 3) After resetConfiguration: reverts to accountFeedReady == false, accountFeedNeedsLogin == true.
        val resetFailures = repo.resetConfiguration(pluginId)
        assertTrue("resetConfiguration should succeed: $resetFailures", resetFailures.isEmpty())
        val afterReset = snapshotSource(partyMode = false)
        assertFalse(afterReset.getBoolean("accountFeedReady"))
        assertTrue(afterReset.getBoolean("accountFeedNeedsLogin"))

        // 4) After markAccountFeedSessionConfirmed (cookie-only QR login): accountFeedReady == true, accountFeedNeedsLogin == false.
        repo.markAccountFeedSessionConfirmed(pluginId)
        val afterConfirmed = snapshotSource(partyMode = false)
        assertTrue(afterConfirmed.getBoolean("accountFeedReady"))
        assertFalse(afterConfirmed.getBoolean("accountFeedNeedsLogin"))

        // 5) Party mode omits both eligibility flags even when ready.
        val party = snapshotSource(partyMode = true)
        assertFalse(party.has("accountFeedReady"))
        assertFalse(party.has("accountFeedNeedsLogin"))

        // 6) Final reset clears confirmed session back to needsLogin.
        val resetFailures2 = repo.resetConfiguration(pluginId)
        assertTrue("resetConfiguration should succeed: $resetFailures2", resetFailures2.isEmpty())
        val afterReset2 = snapshotSource(partyMode = false)
        assertFalse(afterReset2.getBoolean("accountFeedReady"))
        assertTrue(afterReset2.getBoolean("accountFeedNeedsLogin"))
        repo.awaitTierRefresh()
    }

    @Test fun multiHopPreloadedAutoTransitionsDoNotDropCurrentTrackOnNextPreload() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val isolated = storage()
        val server = MockWebServer()
        val clip = run {
            val samples = 22_050 * 16
            ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()); putInt(36 + samples * 2); put("WAVEfmt ".toByteArray())
                putInt(16); putShort(1); putShort(1); putInt(22_050); putInt(44_100); putShort(2); putShort(16)
                put("data".toByteArray()); putInt(samples * 2)
            }.array()
        }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                return if (path.startsWith("/audio/")) {
                    MockResponse().setHeader("Content-Type", "audio/wav").setBody(Buffer().write(clip))
                } else {
                    MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        val repo = Plugins(isolated, PluginClient(context))
        try {
            assertFalse(
                repo.importSource(
                    """
                    module.exports = {
                      platform: 'PreloadChainSource',
                      supportedQualities: ['standard', 'high'],
                      getMediaSource: async function(song, quality) {
                        await new Promise(function(r) { setTimeout(r, 120); });
                        return { url: '${server.url("/audio/")}' + song.id + '.wav', quality: quality || 'high', maxAge: 0 };
                      },
                      getLyric: function(song) {
                        return { rawLrc: '[00:00.00]' + song.title };
                      }
                    };
                    """.trimIndent(),
                    "https://example.invalid/preload-chain.js",
                ).failed,
            )
            val plugin = repo.state.value.plugins.first { it.name == "PreloadChainSource" }
            val songs = (1..4).map { idx ->
                plugin.song(JSONObject().put("id", "t$idx").put("title", "连播测试曲 $idx").put("artist", "测试歌手").put("duration", 16))
            }
            val activity = instrumentation.startActivitySync(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as MainActivity
            fun player() = activity.controller
            suspend fun awaitCondition(label: String, check: () -> Boolean) {
                try {
                    withTimeout(25_000) {
                        while (true) {
                            var ok = false
                            instrumentation.runOnMainSync { ok = check() }
                            if (ok) return@withTimeout
                            delay(50)
                        }
                    }
                } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                    var diag = ""
                    instrumentation.runOnMainSync {
                        val p = player()
                        diag = "phase=${activity.playbackPhase} qIdx=${activity.queueIndex} loaded=${activity.loadedKey} " +
                            "state=${p?.playbackState} isPlaying=${p?.isPlaying} count=${p?.mediaItemCount} " +
                            "curId=${p?.currentMediaItem?.mediaId} attemptId=${ActiveQueue.attempt.item?.mediaId}"
                    }
                    throw AssertionError("$label ($diag)", e)
                }
            }
            awaitCondition("controller connected") { player() != null }
            val originalLibrary = activity.library
            val originalPlugins = activity.plugins
            val originalResume = activity.resumeStore
            val originalPinned = activity.pinnedSources
            val originalQuality = activity.quality
            val originalFallback = activity.autoSourceFallback
            val originalPlayMode = activity.playMode
            try {
                instrumentation.runOnMainSync {
                    activity.plugins = repo
                    activity.library = MusicLibrary(isolated)
                    activity.resumeStore = ResumeStore(isolated)
                    activity.pinnedSources = PinnedSources(isolated)
                    activity.quality = "high"
                    activity.playMode = PlaybackMode.SEQUENTIAL
                    activity.setAutoSourceFallback(false, false)
                    activity.playQueue(songs, index = 0)
                }
                for (hop in 0 until 3) {
                    val current = songs[hop]
                    val upcoming = songs[hop + 1]
                    awaitCondition("hop $hop (${current.title}) playing and preloaded ${upcoming.title} without dropping current") {
                        val p = player()
                        activity.loadedKey == current.key &&
                            activity.queueIndex == hop &&
                            activity.playbackPhase == PlaybackPhase.Ready &&
                            p != null &&
                            p.isPlaying &&
                            ActiveQueue.attempt.accepts(p.currentMediaItem?.mediaId) &&
                            p.mediaItemCount == 2
                    }
                    instrumentation.runOnMainSync {
                        activity.seekPlayback(14_200L)
                    }
                    awaitCondition("hop $hop auto-transitioned to ${upcoming.title}") {
                        val p = player()
                        activity.loadedKey == upcoming.key &&
                            activity.queueIndex == hop + 1 &&
                            activity.playbackPhase == PlaybackPhase.Ready &&
                            p != null &&
                            p.isPlaying &&
                            ActiveQueue.attempt.accepts(p.currentMediaItem?.mediaId)
                    }
                }
                } finally {
                    instrumentation.runOnMainSync {
                        activity.pauseRecoveryIfPending()
                        activity.exitingAfterResumeSave = true
                        activity.resetStream(player())
                        activity.playbackPhase = PlaybackPhase.Idle
                        activity.queue = emptyList(); activity.queueIndex = -1
                        activity.quality = originalQuality
                        activity.playMode = originalPlayMode
                        activity.setAutoSourceFallback(originalFallback, false)
                        activity.library = originalLibrary
                        activity.plugins = originalPlugins
                        activity.resumeStore = originalResume
                        activity.pinnedSources = originalPinned
                        activity.finish()
                    }
                }
            } finally {
                server.shutdown()
            }
        }

    @Test fun autoSkipAfterFailurePreservesExactDuplicateQueueIndexDuringConcurrentEdits() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val isolated = storage()
        val shortClip = wave(seconds = 16)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                return if (path.startsWith("/audio/good-")) {
                    MockResponse().setHeader("Content-Type", "audio/wav").setBody(Buffer().write(shortClip))
                } else {
                    MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        val repo = Plugins(isolated, PluginClient(context))
        try {
            assertFalse(
                repo.importSource(
                    """
                    module.exports = {
                      platform: 'ExactSkipSource',
                      supportedQualities: ['standard'],
                      getMediaSource: function(song) {
                        if (song.id === 'bad-c') throw new Error('死链');
                        return { url: '${server.url("/audio/good-")}' + song.id + '.wav', quality: 'standard', maxAge: 0 };
                      },
                      getLyric: function(song) {
                        return { rawLrc: '[00:00.00]' + song.title };
                      }
                    };
                    """.trimIndent(),
                    "https://example.invalid/exact-skip.js",
                ).failed,
            )
            val plugin = repo.state.value.plugins.first { it.name == "ExactSkipSource" }
            val songA = plugin.song(JSONObject().put("id", "a").put("title", "曲目A").put("artist", "测试歌手").put("duration", 16))
            val songB = plugin.song(JSONObject().put("id", "b").put("title", "重复曲目B").put("artist", "测试歌手").put("duration", 16))
            val songC = plugin.song(JSONObject().put("id", "bad-c").put("title", "坏链曲目C").put("artist", "测试歌手").put("duration", 16))

            val activity = instrumentation.startActivitySync(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as MainActivity
            fun player() = activity.controller
            suspend fun awaitCondition(label: String, check: () -> Boolean) {
                try {
                    withTimeout(20_000) {
                        while (true) {
                            var ok = false
                            instrumentation.runOnMainSync { ok = check() }
                            if (ok) return@withTimeout
                            delay(25)
                        }
                    }
                } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                    var diag = ""
                    instrumentation.runOnMainSync {
                        diag = "phase=${activity.playbackPhase} qIdx=${activity.queueIndex} loaded=${activity.loadedKey} " +
                            "queue=${activity.queue.map { it.title }} skipToken=${activity.autoSkipToken}"
                    }
                    throw AssertionError("$label ($diag)", e)
                }
            }
            awaitCondition("controller connected") { player() != null }
            val originalLibrary = activity.library
            val originalPlugins = activity.plugins
            val originalResume = activity.resumeStore
            val originalPinned = activity.pinnedSources
            val originalQuality = activity.quality
            val originalFallback = activity.autoSourceFallback
            val originalPlayMode = activity.playMode
            try {
                // 1) Queue [B(0), A(1), C(2), B(3)]: C(2) fails -> delete A(1) during 600ms delay -> MUST land on B(2), NOT B(0)!
                var tokenBeforeSkip = 0
                instrumentation.runOnMainSync {
                    activity.plugins = repo
                    activity.library = MusicLibrary(isolated)
                    activity.resumeStore = ResumeStore(isolated)
                    activity.pinnedSources = PinnedSources(isolated)
                    activity.quality = "standard"
                    activity.playMode = PlaybackMode.SEQUENTIAL
                    activity.setAutoSourceFallback(true, false)
                    tokenBeforeSkip = activity.autoSkipToken
                    activity.playQueue(listOf(songB, songA, songC, songB), index = 2)
                }
                awaitCondition("C(2) entered 600ms auto-skip window") {
                    activity.playbackPhase == PlaybackPhase.Switching && activity.autoSkipToken > tokenBeforeSkip + 1
                }
                instrumentation.runOnMainSync {
                    // Delete A(1) while delay(600) is pending; queue becomes [B(0), C(1), B(2)], queueIndex == 1
                    activity.removeQueueItem(1)
                    assertEquals(1, activity.queueIndex)
                }
                awaitCondition("auto-skip landed on trailing B after C") {
                    activity.playbackPhase == PlaybackPhase.Ready &&
                        activity.loadedKey == songB.key &&
                        player()?.isPlaying == true
                }
                instrumentation.runOnMainSync {
                    assertEquals(
                        "Must advance to B after C (index 2), never wrap backward to head duplicate B (index 0)",
                        2,
                        activity.queueIndex,
                    )
                }

                // 2) Queue [B(0), A(1), C(2), B(3)] in SEQUENTIAL: delete trailing B(3) during 600ms delay -> MUST stop Failed at C(2), never wrap to B(0)!
                instrumentation.runOnMainSync {
                    tokenBeforeSkip = activity.autoSkipToken
                    activity.playQueue(listOf(songB, songA, songC, songB), index = 2)
                }
                awaitCondition("C(2) entered 600ms auto-skip window (trailing delete case)") {
                    activity.playbackPhase == PlaybackPhase.Switching && activity.autoSkipToken > tokenBeforeSkip + 1
                }
                instrumentation.runOnMainSync {
                    activity.removeQueueItem(3)
                }
                awaitCondition("SEQUENTIAL stops in Failed when trailing candidate was removed") {
                    activity.playbackPhase == PlaybackPhase.Failed
                }
                instrumentation.runOnMainSync {
                    assertEquals(2, activity.queueIndex)
                }

                // 3) Duplicate [B(0), A(1), B(2)]: when A(1) preloads B(2), stepping backward (-1) to B(0) keeps queueIndex == 0!
                instrumentation.runOnMainSync {
                    activity.setAutoSourceFallback(false, false)
                    activity.playQueue(listOf(songB, songA, songB), index = 1)
                }
                awaitCondition("A(1) playing and preloaded B(2)") {
                    val p = player()
                    activity.queueIndex == 1 &&
                        activity.loadedKey == songA.key &&
                        activity.playbackPhase == PlaybackPhase.Ready &&
                        p != null &&
                        p.isPlaying &&
                        p.mediaItemCount == 2 &&
                        activity.preloadedNext?.queueIndex == 2
                }
                instrumentation.runOnMainSync {
                    activity.step(-1)
                }
                awaitCondition("step(-1) moved to head B(0) without adopting B(2)'s queueIndex") {
                    activity.playbackPhase == PlaybackPhase.Ready &&
                        activity.loadedKey == songB.key &&
                        activity.queueIndex == 0
                }
            } finally {
                instrumentation.runOnMainSync {
                    activity.pauseRecoveryIfPending()
                    activity.exitingAfterResumeSave = true
                    activity.resetStream(player())
                    activity.playbackPhase = PlaybackPhase.Idle
                    activity.queue = emptyList(); activity.queueIndex = -1
                    activity.quality = originalQuality
                    activity.playMode = originalPlayMode
                    activity.setAutoSourceFallback(originalFallback, false)
                    activity.library = originalLibrary
                    activity.plugins = originalPlugins
                    activity.resumeStore = originalResume
                    activity.pinnedSources = originalPinned
                    activity.finish()
                }
            }
        } finally {
            server.shutdown()
        }
    }

    @Test fun externalMediaSessionControlsBridgeAppQueueAndSyncPreloadTransitions() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val isolated = storage()
        val longClip = wave(seconds = 40)
        val shortClip = wave(seconds = 16)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                return when {
                    path.endsWith("/s1.wav") -> MockResponse().setHeader("Content-Type", "audio/wav").setBody(Buffer().write(longClip))
                    path.startsWith("/audio/") -> MockResponse().setHeader("Content-Type", "audio/wav").setBody(Buffer().write(shortClip))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        val repo = Plugins(isolated, PluginClient(context))
        var externalFuture: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null
        try {
            assertFalse(
                repo.importSource(
                    """
                    module.exports = {
                      platform: 'ExternalSessionSource',
                      supportedQualities: ['standard'],
                      getMediaSource: function(song) {
                        return { url: '${server.url("/audio/")}' + song.id + '.wav', quality: 'standard', maxAge: 0 };
                      },
                      getLyric: function(song) {
                        return { rawLrc: '[00:00.00]歌词-' + song.title };
                      }
                    };
                    """.trimIndent(),
                    "https://example.invalid/external-session.js",
                ).failed,
            )
            val plugin = repo.state.value.plugins.first { it.name == "ExternalSessionSource" }
            val s1 = plugin.song(JSONObject().put("id", "s1").put("title", "外控首曲").put("artist", "测试歌手").put("duration", 40))
            val s2 = plugin.song(JSONObject().put("id", "s2").put("title", "外控中曲").put("artist", "测试歌手").put("duration", 16))
            val s3 = plugin.song(JSONObject().put("id", "s3").put("title", "外控尾曲").put("artist", "测试歌手").put("duration", 16))

            val activity = instrumentation.startActivitySync(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as MainActivity
            fun player() = activity.controller
            suspend fun awaitCondition(label: String, check: () -> Boolean) {
                try {
                    withTimeout(25_000) {
                        while (true) {
                            var ok = false
                            instrumentation.runOnMainSync { ok = check() }
                            if (ok) return@withTimeout
                            delay(40)
                        }
                    }
                } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                    var diag = ""
                    instrumentation.runOnMainSync {
                        val p = player()
                        diag = "phase=${activity.playbackPhase} qIdx=${activity.queueIndex} loaded=${activity.loadedKey} " +
                            "count=${p?.mediaItemCount} curId=${p?.currentMediaItem?.mediaId} attemptId=${ActiveQueue.attempt.item?.mediaId}"
                    }
                    throw AssertionError("$label ($diag)", e)
                }
            }
            awaitCondition("activity controller connected") { player() != null }

            lateinit var externalController: MediaController
            instrumentation.runOnMainSync {
                externalFuture = MediaController.Builder(
                    context,
                    SessionToken(context, ComponentName(context, PlaybackService::class.java)),
                ).buildAsync()
            }
            withTimeout(10_000) {
                while (externalFuture?.isDone != true) delay(25)
                instrumentation.runOnMainSync { externalController = externalFuture!!.get() }
            }

            val originalLibrary = activity.library
            val originalPlugins = activity.plugins
            val originalResume = activity.resumeStore
            val originalPinned = activity.pinnedSources
            val originalQuality = activity.quality
            val originalFallback = activity.autoSourceFallback
            val originalPlayMode = activity.playMode
            try {
                // 1) Before preload (40s track -> mediaItemCount == 1): external controller sees Next & Prev and steps MainActivity queue!
                instrumentation.runOnMainSync {
                    activity.plugins = repo
                    activity.library = MusicLibrary(isolated)
                    activity.resumeStore = ResumeStore(isolated)
                    activity.pinnedSources = PinnedSources(isolated)
                    activity.quality = "standard"
                    activity.playMode = PlaybackMode.SEQUENTIAL
                    activity.setAutoSourceFallback(false, false)
                    activity.playQueue(listOf(s1, s2, s3), index = 0)
                }
                awaitCondition("S1 playing with mediaItemCount == 1 and external Next/Prev commands advertised") {
                    val p = player()
                    activity.queueIndex == 0 &&
                        activity.loadedKey == s1.key &&
                        activity.playbackPhase == PlaybackPhase.Ready &&
                        p != null &&
                        p.isPlaying &&
                        p.mediaItemCount == 1 &&
                        externalController.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT) &&
                        externalController.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM) &&
                        externalController.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS) &&
                        externalController.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                }

                // External seekToNext() when mediaItemCount == 1 advances app queue to S2(1)
                instrumentation.runOnMainSync { externalController.seekToNext() }
                awaitCondition("external seekToNext advanced app queue to S2(1) and preloaded S3(2)") {
                    val p = player()
                    activity.queueIndex == 1 &&
                        activity.loadedKey == s2.key &&
                        activity.playbackPhase == PlaybackPhase.Ready &&
                        p != null &&
                        p.isPlaying &&
                        ActiveQueue.attempt.accepts(p.currentMediaItem?.mediaId) &&
                        p.mediaItemCount == 2 &&
                        activity.preloadedNext?.song?.key == s3.key
                }

                // 2) External seekToNext() AFTER preload (mediaItemCount == 2) adopts S3(2) with full UI/lyric sync
                instrumentation.runOnMainSync { externalController.seekToNext() }
                awaitCondition("external seekToNext with preload synced S3(2) and lyrics") {
                    val p = player()
                    activity.queueIndex == 2 &&
                        activity.loadedKey == s3.key &&
                        activity.playbackPhase == PlaybackPhase.Ready &&
                        p != null &&
                        p.isPlaying &&
                        ActiveQueue.attempt.accepts(p.currentMediaItem?.mediaId) &&
                        activity.lyrics.any { it.text.contains("外控尾曲") }
                }

                // External seekToPrevious() steps back to S2(1) and preloads S3(2) again
                instrumentation.runOnMainSync { externalController.seekToPrevious() }
                awaitCondition("external seekToPrevious stepped back to S2(1) and re-preloaded S3(2)") {
                    val p = player()
                    activity.queueIndex == 1 &&
                        activity.loadedKey == s2.key &&
                        activity.playbackPhase == PlaybackPhase.Ready &&
                        p != null &&
                        p.isPlaying &&
                        p.mediaItemCount == 2 &&
                        activity.preloadedNext?.song?.key == s3.key
                }

                // 3) Direct indexed seekTo(1, 0L) on MediaSession (MEDIA_ITEM_TRANSITION_REASON_SEEK) ALSO syncs S3(2)!
                instrumentation.runOnMainSync { externalController.seekTo(1, 0L) }
                awaitCondition("direct external seekTo(1, 0L) adopted preloaded S3(2) without UI/audio desync") {
                    val p = player()
                    activity.queueIndex == 2 &&
                        activity.loadedKey == s3.key &&
                        activity.playbackPhase == PlaybackPhase.Ready &&
                        p != null &&
                        p.isPlaying &&
                        ActiveQueue.attempt.accepts(p.currentMediaItem?.mediaId)
                }

                // 4) Single-song normal queue disables COMMAND_SEEK_TO_NEXT & COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM
                instrumentation.runOnMainSync {
                    activity.playQueue(listOf(s1), index = 0)
                }
                awaitCondition("1-song normal queue disables external Next and PrevMediaItem") {
                    activity.queueIndex == 0 &&
                        activity.loadedKey == s1.key &&
                        activity.playbackPhase == PlaybackPhase.Ready &&
                        !externalController.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT) &&
                        !externalController.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM) &&
                        !externalController.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                }
            } finally {
                instrumentation.runOnMainSync {
                    externalFuture?.let { MediaController.releaseFuture(it) }
                    externalFuture = null
                    activity.pauseRecoveryIfPending()
                    activity.exitingAfterResumeSave = true
                    activity.resetStream(player())
                    activity.playbackPhase = PlaybackPhase.Idle
                    activity.queue = emptyList(); activity.queueIndex = -1
                    activity.quality = originalQuality
                    activity.playMode = originalPlayMode
                    activity.setAutoSourceFallback(originalFallback, false)
                    activity.library = originalLibrary
                    activity.plugins = originalPlugins
                    activity.resumeStore = originalResume
                    activity.pinnedSources = originalPinned
                    activity.finish()
                }
            }
        } finally {
            instrumentation.runOnMainSync {
                externalFuture?.let { MediaController.releaseFuture(it) }
            }
            server.shutdown()
        }
    }

    @Test fun previewClipPinGuardAudioTrackTierFallbackAutoSkipCapAndClockSkewSsl() = runBlocking {
        // 1) Clock-skew SSL diagnostic helper
        val sslErr = IllegalStateException("wrap", javax.net.ssl.SSLHandshakeException("Chain validation failed"))
        assertEquals(
            tv.prism.sources.CLOCK_SKEW_SSL_MESSAGE,
            tv.prism.sources.clockSkewSslMessageOrNull(sslErr, nowMs = 30_000L),
        )
        assertNull(tv.prism.sources.clockSkewSslMessageOrNull(sslErr, nowMs = 1_765_000_000_000L))
        assertNull(tv.prism.sources.clockSkewSslMessageOrNull(java.net.SocketTimeoutException("timeout"), nowMs = 30_000L))

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val isolated = storage()
        val previewClip30s = wave(seconds = 30)
        val normalClip15s = wave(seconds = 15)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                return when {
                    path.endsWith("/preview30.wav") -> MockResponse().setHeader("Content-Type", "audio/wav").setBody(Buffer().write(previewClip30s))
                    path.endsWith("/ok.wav") -> MockResponse().setHeader("Content-Type", "audio/wav").setBody(Buffer().write(normalClip15s))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        val client = PluginClient(context)
        val repo = Plugins(isolated, client)
        val origSrc = """
            module.exports = {
              platform: 'OrigGuardSource',
              supportedQualities: ['standard', 'hires'],
              getMediaSource: function(song, quality) {
                if (String(song.id).startsWith('dead-')) return null;
                return { url: '${server.url("/audio/ok.wav")}', quality: quality || 'standard', maxAge: 600 };
              }
            };
        """.trimIndent()
        val altSrc = """
            module.exports = {
              platform: 'AltPreviewSource',
              supportedQualities: ['standard'],
              getMediaSource: function(song, quality) {
                return { url: '${server.url("/audio/preview30.wav")}', quality: 'standard', maxAge: 600 };
              }
            };
        """.trimIndent()
        val shaOrig = java.security.MessageDigest.getInstance("SHA-256").digest(origSrc.toByteArray()).joinToString("") { "%02x".format(it) }
        val shaAlt = java.security.MessageDigest.getInstance("SHA-256").digest(altSrc.toByteArray()).joinToString("") { "%02x".format(it) }
        try {
            assertFalse(repo.importSource(origSrc, "https://example.invalid/orig-guard.js").failed)
            assertFalse(repo.importSource(altSrc, "https://example.invalid/alt-preview.js").failed)
            val origPlugin = repo.state.value.plugins.first { it.name == "OrigGuardSource" }
            val altPlugin = repo.state.value.plugins.first { it.name == "AltPreviewSource" }

            val activity = instrumentation.startActivitySync(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as MainActivity
            fun player() = activity.controller
            suspend fun awaitCondition(label: String, check: () -> Boolean) {
                withTimeout(25_000) {
                    while (true) {
                        var ok = false
                        instrumentation.runOnMainSync { ok = check() }
                        if (ok) return@withTimeout
                        delay(40)
                    }
                }
            }
            awaitCondition("controller connected") { player() != null }

            val originalLibrary = activity.library
            val originalPlugins = activity.plugins
            val originalResume = activity.resumeStore
            val originalPinned = activity.pinnedSources
            val originalQuality = activity.quality
            val originalFallback = activity.autoSourceFallback
            val originalPlayMode = activity.playMode
            try {
                // 2) Manual source switch (autoSourceFallback = false) returning 30s preview for a 120s song
                //    must NOT pin into PinnedSources and must evict the cached preview URL.
                val fullSong = origPlugin.song(JSONObject().put("id", "full-1").put("title", "完整测试曲").put("artist", "测试歌手").put("duration", 120))
                val fakeFullAlt = altPlugin.song(JSONObject().put("id", "alt-1").put("title", "完整测试曲").put("artist", "测试歌手").put("duration", 120))
                instrumentation.runOnMainSync {
                    activity.plugins = repo
                    activity.library = MusicLibrary(isolated)
                    activity.resumeStore = ResumeStore(isolated)
                    activity.pinnedSources = PinnedSources(isolated)
                    activity.unsupportedTiers.clear()
                    activity.quality = "standard"
                    activity.playMode = PlaybackMode.SEQUENTIAL
                    activity.setAutoSourceFallback(false, false)
                    activity.queue = listOf(fullSong)
                    activity.queueIndex = 0
                    activity.playAt(0, openPlayer = false, sourceSong = fakeFullAlt, pinSource = true)
                }
                awaitCondition("manual preview stream reached Ready") {
                    activity.playbackPhase == PlaybackPhase.Ready && activity.durationMs in 29_000L..31_000L
                }
                instrumentation.runOnMainSync {
                    assertNull(
                        "30s VIP preview clip must never be pinned as replacement source",
                        activity.pinnedSources.resolve(fullSong, repo.state.value.plugins),
                    )
                }
                delay(120)
                val afterEvict = repo.mediaSourceResult(altPlugin, fakeFullAlt, "standard")
                assertFalse("30s VIP preview URL must be evicted from MediaSourceCache", afterEvict.fromCache)

                // 3) ERROR_CODE_AUDIO_TRACK_INIT_FAILED on hires falls back to standard; on standard stops with device error
                val hiResSong = origPlugin.song(JSONObject().put("id", "hires-1").put("title", "高解析测试曲").put("artist", "测试歌手").put("duration", 15))
                instrumentation.runOnMainSync {
                    activity.unsupportedTiers.clear()
                    activity.quality = "super"
                    activity.queue = listOf(hiResSong)
                    activity.queueIndex = 0
                    activity.playAt(0, openPlayer = false)
                }
                awaitCondition("hires stream prepared") {
                    activity.playbackPhase == PlaybackPhase.Ready && activity.playingQuality == "hires"
                }
                instrumentation.runOnMainSync {
                    val activeId = ActiveQueue.attempt.item?.mediaId ?: error("missing mediaId")
                    val audioTrackInitErr = androidx.media3.common.PlaybackException(
                        "AudioTrack init failed 192000Hz",
                        null,
                        androidx.media3.common.PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
                    )
                    activity.onAttemptEvent(
                        android.os.Bundle().apply {
                            putString("mediaId", activeId)
                            putBundle("error", audioTrackInitErr.toBundle())
                        },
                    )
                }
                awaitCondition("AudioTrack init failure on hires automatically downgraded to standard") {
                    activity.playbackPhase == PlaybackPhase.Ready &&
                        activity.playingQuality == "standard" &&
                        "hires" in activity.unsupportedTiers[hiResSong.key].orEmpty()
                }
                // Now trigger ERROR_CODE_AUDIO_TRACK_INIT_FAILED on standard (no lower tiers left)
                instrumentation.runOnMainSync {
                    val activeId = ActiveQueue.attempt.item?.mediaId ?: error("missing mediaId")
                    val audioTrackInitErr = androidx.media3.common.PlaybackException(
                        "AudioTrack init failed 44100Hz",
                        null,
                        androidx.media3.common.PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
                    )
                    activity.onAttemptEvent(
                        android.os.Bundle().apply {
                            putString("mediaId", activeId)
                            putBundle("error", audioTrackInitErr.toBundle())
                        },
                    )
                }
                awaitCondition("AudioTrack init failure on lowest tier reports device audio failure") {
                    activity.playbackPhase == PlaybackPhase.Failed &&
                        activity.playbackDetail == "设备暂时无法输出声音"
                }

                // 4) Normal 8-song playlist stops auto-skipping after MAX_CONSECUTIVE_AUTO_SKIP_FAILURES (5)
                val deadQueue = (1..8).map { idx ->
                    origPlugin.song(JSONObject().put("id", "dead-$idx").put("title", "断网曲$idx").put("artist", "测试歌手").put("duration", 15))
                }
                instrumentation.runOnMainSync {
                    activity.failedSongs.clear()
                    activity.setAutoSourceFallback(true, false)
                    activity.playQueue(deadQueue, index = 0)
                }
                awaitCondition("Normal playlist auto-skip halts at 5th consecutive failure (index 4)") {
                    activity.playbackPhase == PlaybackPhase.Failed && activity.queueIndex == 4
                }
                delay(800)
                instrumentation.runOnMainSync {
                    assertEquals("Must stay halted at index 4 instead of skipping songs 6..8", 4, activity.queueIndex)
                    assertEquals(PlaybackPhase.Failed, activity.playbackPhase)
                }
            } finally {
                instrumentation.runOnMainSync {
                    activity.pauseRecoveryIfPending()
                    activity.exitingAfterResumeSave = true
                    activity.resetStream(player())
                    activity.playbackPhase = PlaybackPhase.Idle
                    activity.queue = emptyList(); activity.queueIndex = -1
                    activity.unsupportedTiers.clear()
                    activity.quality = originalQuality
                    activity.playMode = originalPlayMode
                    activity.setAutoSourceFallback(originalFallback, false)
                    activity.library = originalLibrary
                    activity.plugins = originalPlugins
                    activity.resumeStore = originalResume
                    activity.pinnedSources = originalPinned
                    activity.finish()
                }
            }
        } finally {
            File(context.filesDir, "plugin-sources/$shaOrig.js").delete()
            File(context.filesDir, "plugin-sources/$shaAlt.js").delete()
            server.shutdown()
        }
    }

    @Test fun rankAlternatePluginsPrioritizesPinnedAndFastSourcesBeforeSlowTail() = runBlocking {
        val isolated = storage()
        val repo = Plugins(isolated, PluginClient(context))
        val server = MockWebServer()
        val queriedOrder = CopyOnWriteArrayList<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/search/") -> {
                        val name = path.removePrefix("/search/")
                        queriedOrder += name
                        if (name == "fastPinned" || name == "fastWarm") {
                            MockResponse().setHeader("Content-Type", "application/json").setBody(
                                JSONObject().put(
                                    "data",
                                    JSONArray().put(
                                        JSONObject()
                                            .put("id", "$name-1")
                                            .put("title", "测试金曲")
                                            .put("artist", "测试歌手")
                                            .put("album", "测试专辑")
                                            .put("duration", 200),
                                    ),
                                ).toString(),
                            )
                        } else {
                            MockResponse().setHeader("Content-Type", "application/json").setBody("""{"data":[]}""")
                        }
                    }
                    path.startsWith("/media/") -> {
                        val name = path.removePrefix("/media/")
                        MockResponse().setHeader("Content-Type", "application/json")
                            .setBody(JSONObject().put("url", server.url("/audio/$name.wav").toString()).toString())
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            fun jsFor(name: String, broken: Boolean = false): String = if (broken) {
                """
                module.exports = {
                  platform: "$name",
                  version: "1.0.0",
                  supportedSearchType: ["music"],
                  search() { return { data: [] }; },
                  getMediaSource() { return {}; }
                };
                """.trimIndent()
            } else {
                val searchUrl = server.url("/search/$name").toString()
                val mediaUrl = server.url("/media/$name").toString()
                """
                const axios = require("axios");
                module.exports = {
                  platform: "$name",
                  version: "1.0.0",
                  supportedSearchType: ["music"],
                  async search() { return (await axios.get("$searchUrl")).data; },
                  async getMediaSource() { return (await axios.get("$mediaUrl")).data; }
                };
                """.trimIndent()
            }

            for (name in listOf("brokenOrig", "slowTail1", "untestedTail2", "fastWarm", "fastPinned")) {
                assertFalse(repo.importSource(jsFor(name, broken = name == "brokenOrig")).failed)
            }
            val byName = repo.state.value.plugins.associateBy { it.name }
            val origPlugin = byName.getValue("brokenOrig")
            val slowTail1 = byName.getValue("slowTail1")
            val untestedTail2 = byName.getValue("untestedTail2")
            val fastWarm = byName.getValue("fastWarm")
            val fastPinned = byName.getValue("fastPinned")

            val rawCandidates = listOf(slowTail1, untestedTail2, fastWarm, fastPinned)
            // Empty maps preserve exact user order.
            assertEquals(rawCandidates.map { it.id }, tv.prism.playback.rankAlternatePlugins(rawCandidates).map { it.id })

            val pinnedStore = PinnedSources(isolated)
            val sampleReplacement = fastPinned.song(JSONObject().put("id", "p1").put("title", "A").put("artist", "B").put("duration", 180))
            pinnedStore.pin("some:other-song", sampleReplacement)
            val pinnedCounts = pinnedStore.pluginCounts()
            assertEquals(1, pinnedCounts[fastPinned.id])

            val latencies = mapOf(
                slowTail1.id to 5_800L,
                fastWarm.id to 620L,
                fastPinned.id to 410L,
            )
            val ranked = tv.prism.playback.rankAlternatePlugins(
                candidates = rawCandidates,
                pinnedCounts = pinnedCounts,
                searchLatencies = latencies,
            )
            assertEquals(
                listOf("fastPinned", "fastWarm", "untestedTail2", "slowTail1"),
                ranked.map { it.name },
            )

            // Within Tier 1 (both <= 2_000ms, neither pinned), user plugin order MUST be preserved
            // so a fast-searching no-copyright source (180ms) never leapfrogs a preferred full-catalog source (550ms).
            assertFalse(repo.importSource(jsFor("fastNoRights")).failed)
            val fastNoRights = repo.state.value.plugins.first { it.name == "fastNoRights" }
            val intraTier1 = tv.prism.playback.rankAlternatePlugins(
                candidates = listOf(fastWarm, fastNoRights, slowTail1),
                pinnedCounts = emptyMap(),
                searchLatencies = mapOf(
                    fastWarm.id to 550L,
                    fastNoRights.id to 180L,
                    slowTail1.id to 5_800L,
                ),
            )
            assertEquals(
                "Healthy Tier 1 sources must keep user order instead of micro-sorting by search RTT",
                listOf("fastWarm", "fastNoRights", "slowTail1"),
                intraTier1.map { it.name },
            )

            // Verify SourceRecovery actually queries fastPinned first instead of slowTail1 / untestedTail2.
            val origSong = origPlugin.song(
                JSONObject()
                    .put("id", "orig-1")
                    .put("title", "测试金曲")
                    .put("artist", "测试歌手")
                    .put("album", "测试专辑")
                    .put("duration", 200),
            )
            val recovery = SourceRecovery(
                plugins = repo,
                original = origSong,
                primary = origSong,
                preferred = "standard",
                allowCrossSource = true,
                headStartMs = 0L,
                pinnedCounts = pinnedCounts,
                searchLatencies = latencies,
            )
            val resolved = recovery.next()
            assertNotNull(resolved)
            assertEquals("fastPinned", resolved!!.plugin.name)
            assertEquals("fastPinned must be queried first without wasting slots on slowTail1/untestedTail2", listOf("fastPinned"), queriedOrder.toList())
        } finally {
            server.shutdown()
        }
    }

    @Test fun searchSessionPenalizesFastFailingPluginAndExcludesGateWaitLatency() = runBlocking {
        val isolated = storage()
        val singleWorkerClient = PluginClient(context, workerLimitOverride = 1)
        val repo = Plugins(isolated, singleWorkerClient)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/slow-blocker" -> {
                        Thread.sleep(3_900)
                        MockResponse().setHeader("Content-Type", "application/json").setBody("""{"data":[]}""")
                    }
                    "/fast-fail" -> MockResponse().setResponseCode(500).setBody("broken")
                    "/silent-empty" -> MockResponse().setHeader("Content-Type", "application/json").setBody("""{"isEnd":true,"data":[]}""")
                    "/fast-ok" -> {
                        Thread.sleep(40)
                        MockResponse().setHeader("Content-Type", "application/json").setBody(
                            JSONObject().put(
                                "data",
                                JSONArray().put(
                                    JSONObject()
                                        .put("id", "ok-1")
                                        .put("title", "测试金曲")
                                        .put("artist", "测试歌手")
                                        .put("duration", 200),
                                ),
                            ).toString(),
                        )
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            fun jsFor(name: String, endpoint: String): String = """
                const axios = require("axios");
                module.exports = {
                  platform: "$name",
                  version: "1.0.0",
                  supportedSearchType: ["music"],
                  async search() { return (await axios.get("${server.url(endpoint)}")).data; }
                };
            """.trimIndent()

            assertFalse(repo.importSource(jsFor("blocker", "/slow-blocker")).failed)
            assertFalse(repo.importSource(jsFor("silentEmptyStub", "/silent-empty")).failed)
            assertFalse(repo.importSource(jsFor("fastBroken", "/fast-fail")).failed)
            assertFalse(repo.importSource(jsFor("fastOk", "/fast-ok")).failed)
            val byName = repo.state.value.plugins.associateBy { it.name }
            val blocker = byName.getValue("blocker")
            val silentEmptyStub = byName.getValue("silentEmptyStub")
            val fastBroken = byName.getValue("fastBroken")
            val fastOk = byName.getValue("fastOk")

            val prefs = isolated.getSharedPreferences("search-latency-test", Context.MODE_PRIVATE)
            val runningDone = kotlinx.coroutines.CompletableDeferred<Unit>()
            var sessionRunning = false
            val session = tv.prism.catalog.SearchSession(this, singleWorkerClient, prefs) { update ->
                if (update is tv.prism.catalog.SearchUpdate.Running) {
                    if (update.value) sessionRunning = true
                    else if (sessionRunning && !runningDone.isCompleted) runningDone.complete(Unit)
                }
            }
            // 1. Run blocker + silentEmptyStub + fastOk queued behind workerLimit=1; fastOk waits ~3.9s in PriorityGate
            //    so its recorded latency must exclude gate queueing time, while silentEmptyStub (0 items in <30ms)
            //    must NOT be promoted into Tier 1 ahead of fastOk.
            session.search(
                query = "q1",
                type = "music",
                selected = listOf(blocker, silentEmptyStub, fastOk),
                append = false,
                navigating = false,
                deferSubmission = false,
                initialPage = tv.prism.catalog.SearchResultsPage(),
                onAccepted = {},
            )
            withTimeout(20_000L) { runningDone.await() }

            // 2. Run fastBroken (HTTP 500 in <20ms): must be penalized > 3_500ms instead of appearing fastest!
            val failDone = kotlinx.coroutines.CompletableDeferred<Unit>()
            var failStarted = false
            val failSession = tv.prism.catalog.SearchSession(this, singleWorkerClient, prefs) { update ->
                if (update is tv.prism.catalog.SearchUpdate.Running) {
                    if (update.value) failStarted = true
                    else if (failStarted && !failDone.isCompleted) failDone.complete(Unit)
                }
            }
            failSession.search(
                query = "q2",
                type = "music",
                selected = listOf(fastBroken),
                append = false,
                navigating = false,
                deferSubmission = false,
                initialPage = tv.prism.catalog.SearchResultsPage(),
                onAccepted = {},
            )
            withTimeout(10_000L) { failDone.await() }

            val latencies = failSession.latenciesSnapshot()
            val fastOkMs = latencies.getValue(fastOk.id)
            val brokenMs = latencies.getValue(fastBroken.id)
            val blockerMs = latencies.getValue(blocker.id)
            assertFalse("Silent empty stub must stay untested instead of gaining Tier 1 fast latency", latencies.containsKey(silentEmptyStub.id))
            assertTrue("fastOk must exclude 3.9s PriorityGate queue wait, got ${fastOkMs}ms", fastOkMs in 1..2_000L)
            assertTrue("fastBroken must be penalized > 3.5s, got ${brokenMs}ms", brokenMs >= 10_000L)
            assertTrue("blocker should record real slow latency, got ${blockerMs}ms", blockerMs >= 3_500L)

            val ranked = tv.prism.playback.rankAlternatePlugins(
                candidates = listOf(silentEmptyStub, fastBroken, blocker, fastOk),
                searchLatencies = latencies,
            )
            assertEquals(
                "fastOk (Tier 1) must rank ahead of silentEmptyStub (Tier 2), blocker (Tier 3), and fastBroken (Tier 3)",
                listOf("fastOk", "silentEmptyStub", "blocker", "fastBroken"),
                ranked.map { it.name },
            )
        } finally {
            server.shutdown()
        }
    }

    @Test fun drmPlaybackErrorsStepDownAndDistinguishCrossSourceExhaustion() = runBlocking {
        // 1. Direct message classification for scheme-unsupported vs license/content DRM errors
        val schemeErr = PlaybackException("Widevine unavailable", null, PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED)
        val licenseErr = PlaybackException("No license URL", null, PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED)
        assertEquals("此音频受 DRM 保护，当前设备不支持解密", tv.prism.playback.drmErrorMessageOrNull(schemeErr))
        assertEquals("此音频受 DRM 保护，暂不支持解密播放", tv.prism.playback.drmErrorMessageOrNull(IllegalStateException("wrapped", licenseErr)))

        val isolated = storage()
        val repo = Plugins(isolated, PluginClient(context))
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                return when (url.encodedPath) {
                    "/media" -> {
                        val q = url.queryParameter("quality").orEmpty()
                        MockResponse().setHeader("Content-Type", "application/json")
                            .setBody(JSONObject().put("url", server.url("/stream-$q.m3u8").toString()).put("maxAge", 0).toString())
                    }
                    "/empty-search" -> MockResponse().setHeader("Content-Type", "application/json")
                        .setBody("""{"isEnd":true,"data":[]}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val primaryJs = """
                const axios = require("axios");
                module.exports = {
                  platform: "猫耳测试源",
                  version: "1.0.0",
                  supportedQualities: ["standard", "high"],
                  supportedSearchType: ["music"],
                  async search() { return { isEnd: true, data: [] }; },
                  async getMediaSource(song, quality) { return (await axios.get("${server.url("/media")}", { params: { quality } })).data; }
                };
            """.trimIndent()
            assertFalse(repo.importSource(primaryJs).failed)
            val primaryPlugin = repo.state.value.plugins.single()
            val song = primaryPlugin.song(
                JSONObject()
                    .put("id", "drama-1")
                    .put("title", "测试广播剧")
                    .put("artist", "测试声优")
                    .put("duration", 180),
            )

            // 2. Same-source only (allowCrossSource = false): steps down from high -> standard, marks tier unsupported,
            //    and reports pure DRM message WITHOUT "未找到可播放的同版本"
            val sameSourceRec = SourceRecovery(
                plugins = repo,
                original = song,
                primary = song,
                preferred = "high",
                allowCrossSource = false,
                headStartMs = 0L,
            )
            assertEquals("high", sameSourceRec.next()?.quality)
            sameSourceRec.failed(IllegalStateException("drm", licenseErr))
            assertTrue("high" in sameSourceRec.unsupported[song.key].orEmpty())
            assertEquals("standard", sameSourceRec.next()?.quality)
            sameSourceRec.failed(IllegalStateException("drm", licenseErr))
            assertNull(sameSourceRec.next())
            assertFalse(sameSourceRec.triedCrossSource)
            assertEquals("此音频受 DRM 保护，暂不支持解密播放", sameSourceRec.terminalFailureMessage())

            // 3. Cross-source enabled (allowCrossSource = true), but NO other plugins installed -> triedCrossSource == false,
            //    still reports pure DRM message without bogus "未找到可播放的同版本"
            val singlePluginCrossRec = SourceRecovery(
                plugins = repo,
                original = song,
                primary = song,
                preferred = "standard",
                allowCrossSource = true,
                initialTiers = listOf("standard"),
                headStartMs = 0L,
            )
            assertNotNull(singlePluginCrossRec.next())
            singlePluginCrossRec.failed(IllegalStateException("drm", schemeErr))
            assertNull(singlePluginCrossRec.next())
            assertFalse(singlePluginCrossRec.triedCrossSource)
            assertEquals("此音频受 DRM 保护，当前设备不支持解密", singlePluginCrossRec.terminalFailureMessage())

            // 4. Cross-source enabled AND backup plugin actually searched & missed -> triedCrossSource == true,
            //    combines DRM reason with "未找到可播放的同版本"
            val backupJs = """
                const axios = require("axios");
                module.exports = {
                  platform: "备选音源",
                  version: "1.0.0",
                  supportedSearchType: ["music"],
                  async search() { return (await axios.get("${server.url("/empty-search")}")).data; },
                  async getMediaSource() { return {}; }
                };
            """.trimIndent()
            assertFalse(repo.importSource(backupJs).failed)
            val multiPluginCrossRec = SourceRecovery(
                plugins = repo,
                original = song,
                primary = song,
                preferred = "standard",
                allowCrossSource = true,
                initialTiers = listOf("standard"),
                headStartMs = 0L,
            )
            assertNotNull(multiPluginCrossRec.next())
            multiPluginCrossRec.failed(IllegalStateException("drm", licenseErr))
            assertNull(multiPluginCrossRec.next())
            assertTrue(multiPluginCrossRec.triedCrossSource)
            assertEquals("此音频受 DRM 保护，暂不支持解密播放；未找到可播放的同版本", multiPluginCrossRec.terminalFailureMessage())
        } finally {
            server.shutdown()
        }
    }

    @Test fun autoSourceFallbackClearsRecoveryPreloadsNextAndRemintsMidTrack403() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val isolated = storage()
        val clip = wave(seconds = 16)
        val resolveCalls = CopyOnWriteArrayList<String>()
        val failFirstAudio = AtomicInteger(0)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                return when {
                    url.encodedPath == "/resolve" -> {
                        val id = url.queryParameter("id").orEmpty()
                        resolveCalls += id
                        val seq = if (id == "s1") resolveCalls.count { it == "s1" } else 1
                        MockResponse().setHeader("Content-Type", "application/json").setBody(
                            JSONObject()
                                .put("url", server.url("/audio/$id/$seq.wav").toString())
                                .put("quality", "standard")
                                .put("maxAge", 0)
                                .toString(),
                        )
                    }
                    url.encodedPath == "/audio/s1/1.wav" -> {
                        if (failFirstAudio.getAndIncrement() == 0) {
                            MockResponse().setHeader("Content-Type", "audio/wav").setBody(Buffer().write(clip))
                        } else {
                            MockResponse().setResponseCode(403)
                        }
                    }
                    url.encodedPath?.startsWith("/audio/") == true ->
                        MockResponse().setHeader("Content-Type", "audio/wav").setBody(Buffer().write(clip))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        val repo = Plugins(isolated, PluginClient(context))
        try {
            assertFalse(
                repo.importSource(
                    """
                    const axios = require('axios');
                    module.exports = {
                      platform: 'FallbackPreloadSource',
                      supportedQualities: ['standard'],
                      getMediaSource: async function(song) {
                        return (await axios.get('${server.url("/resolve")}', { params: { id: song.id } })).data;
                      },
                      getLyric: function(song) {
                        return { rawLrc: '[00:00.00]' + song.title };
                      }
                    };
                    """.trimIndent(),
                    "https://example.invalid/fallback-preload.js",
                ).failed,
            )
            val plugin = repo.state.value.plugins.single()
            val s1 = plugin.song(JSONObject().put("id", "s1").put("title", "兜底首曲").put("artist", "歌手").put("duration", 16))
            val s2 = plugin.song(JSONObject().put("id", "s2").put("title", "兜底次曲").put("artist", "歌手").put("duration", 16))
            val activity = instrumentation.startActivitySync(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as MainActivity
            fun player() = activity.controller
            suspend fun awaitCondition(label: String, check: () -> Boolean) {
                withTimeout(20_000) {
                    while (true) {
                        var ok = false
                        instrumentation.runOnMainSync { ok = check() }
                        if (ok) return@withTimeout
                        delay(40)
                    }
                }
            }
            awaitCondition("controller connected") { player() != null }
            val originalLibrary = activity.library
            val originalPlugins = activity.plugins
            val originalResume = activity.resumeStore
            val originalPinned = activity.pinnedSources
            val originalQuality = activity.quality
            val originalFallback = activity.autoSourceFallback
            val originalPlayMode = activity.playMode
            try {
                instrumentation.runOnMainSync {
                    activity.plugins = repo
                    activity.library = MusicLibrary(isolated)
                    activity.resumeStore = ResumeStore(isolated)
                    activity.pinnedSources = PinnedSources(isolated)
                    activity.quality = "standard"
                    activity.playMode = PlaybackMode.SEQUENTIAL
                    activity.setAutoSourceFallback(true, false)
                    activity.playQueue(listOf(s1, s2), index = 0)
                }
                awaitCondition("s1 ready with recovery cleared and s2 preloaded under autoSourceFallback=true") {
                    val p = player()
                    activity.playbackPhase == PlaybackPhase.Ready &&
                        activity.loadedKey == s1.key &&
                        activity.recovery == null &&
                        activity.preloadedNext?.song?.key == s2.key &&
                        p?.mediaItemCount == 2
                }
                // Trigger mid-track 403 via stalled/errored stream on same track: recovery==null allows remint!
                val beforeRemintCount = resolveCalls.count { it == "s1" }
                instrumentation.runOnMainSync {
                    val activeId = ActiveQueue.attempt.item!!.mediaId
                    val err = PlaybackException("HTTP 403", null, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
                    activity.onAttemptEvent(
                        Bundle().apply {
                            putString("mediaId", activeId)
                            putBundle("error", err.toBundle())
                            putString("httpCode", "403")
                        },
                    )
                }
                awaitCondition("mid-track 403 triggered same-tier remint and recovered") {
                    resolveCalls.count { it == "s1" } > beforeRemintCount &&
                        activity.playbackPhase == PlaybackPhase.Ready &&
                        activity.loadedKey == s1.key
                }
            } finally {
                instrumentation.runOnMainSync {
                    activity.pauseRecoveryIfPending()
                    activity.exitingAfterResumeSave = true
                    activity.resetStream(player())
                    activity.playbackPhase = PlaybackPhase.Idle
                    activity.queue = emptyList(); activity.queueIndex = -1
                    activity.quality = originalQuality
                    activity.playMode = originalPlayMode
                    activity.setAutoSourceFallback(originalFallback, false)
                    activity.library = originalLibrary
                    activity.plugins = originalPlugins
                    activity.resumeStore = originalResume
                    activity.pinnedSources = originalPinned
                    activity.finish()
                }
            }
        } finally {
            server.shutdown()
        }
    }

    @Test fun nonFallbackTimeoutFallsThroughAndRequestedTierDrivesDropAndEviction() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val isolated = storage()
        val clip = wave(seconds = 16)
        val resolvedTiers = CopyOnWriteArrayList<String>()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                return when (url.encodedPath) {
                    "/resolve" -> {
                        val id = url.queryParameter("id").orEmpty()
                        val tier = url.queryParameter("quality").orEmpty()
                        resolvedTiers += "$id:$tier"
                        if (id == "timeout-track" && tier == "high") {
                            MockResponse().setResponseCode(500).setBody("请求超时")
                        } else if (id == "alias-track" && tier == "high") {
                            // Returns quality="320k" (alias) pointing to a 403 URL so handleStreamError must drop from "high" -> "standard".
                            MockResponse().setHeader("Content-Type", "application/json").setBody(
                                JSONObject()
                                    .put("url", server.url("/bad.wav").toString())
                                    .put("quality", "320k")
                                    .put("maxAge", 300)
                                    .toString(),
                            )
                        } else {
                            MockResponse().setHeader("Content-Type", "application/json").setBody(
                                JSONObject()
                                    .put("url", server.url("/good.wav").toString())
                                    .put("quality", tier)
                                    .put("maxAge", 0)
                                    .toString(),
                            )
                        }
                    }
                    "/good.wav" -> MockResponse().setHeader("Content-Type", "audio/wav").setBody(Buffer().write(clip))
                    else -> MockResponse().setResponseCode(403)
                }
            }
        }
        server.start()
        val repo = Plugins(isolated, PluginClient(context))
        try {
            assertFalse(
                repo.importSource(
                    """
                    const axios = require('axios');
                    module.exports = {
                      platform: 'TimeoutAliasSource',
                      supportedQualities: ['standard', 'high'],
                      getMediaSource: async function(song, quality) {
                        const res = await axios.get('${server.url("/resolve")}', { params: { id: song.id, quality: quality } });
                        return res.data;
                      },
                      getLyric: function() { return { rawLrc: '[00:00.00]歌词' }; }
                    };
                    """.trimIndent(),
                    "https://example.invalid/timeout-alias.js",
                ).failed,
            )
            val plugin = repo.state.value.plugins.single()
            val timeoutSong = plugin.song(JSONObject().put("id", "timeout-track").put("title", "超时降档").put("artist", "歌手").put("duration", 16))
            val aliasSong = plugin.song(JSONObject().put("id", "alias-track").put("title", "别名降档").put("artist", "歌手").put("duration", 16))

            // Verify cache eviction uses requested tier ("high") even when returned quality is "320k".
            val cachedHigh = repo.mediaSource(plugin, aliasSong, "high")
            assertEquals("320k", cachedHigh?.optString("quality"))
            repo.evictMediaSourceCache(aliasSong, "high")
            val refetchedHigh = repo.mediaSource(plugin, aliasSong, "high")
            assertNotNull(refetchedHigh)
            assertEquals(2, resolvedTiers.count { it == "alias-track:high" })

            val activity = instrumentation.startActivitySync(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as MainActivity
            fun player() = activity.controller
            suspend fun awaitCondition(label: String, check: () -> Boolean) {
                withTimeout(20_000) {
                    while (true) {
                        var ok = false
                        instrumentation.runOnMainSync { ok = check() }
                        if (ok) return@withTimeout
                        delay(40)
                    }
                }
            }
            awaitCondition("controller connected") { player() != null }
            val originalLibrary = activity.library
            val originalPlugins = activity.plugins
            val originalResume = activity.resumeStore
            val originalPinned = activity.pinnedSources
            val originalQuality = activity.quality
            val originalFallback = activity.autoSourceFallback
            try {
                // 1) Non-fallback timeout ("超时" error on high) falls through to "standard" (autoplay=true)
                instrumentation.runOnMainSync {
                    activity.plugins = repo
                    activity.library = MusicLibrary(isolated)
                    activity.resumeStore = ResumeStore(isolated)
                    activity.pinnedSources = PinnedSources(isolated)
                    activity.quality = "high"
                    activity.setAutoSourceFallback(false, false)
                    activity.playQueue(listOf(timeoutSong, aliasSong), index = 0)
                }
                awaitCondition("timeout song fell back to standard") {
                    activity.playbackPhase == PlaybackPhase.Ready &&
                        activity.loadedKey == timeoutSong.key &&
                        activity.playingQuality == "standard" &&
                        activity.playingRequestedTier == "standard"
                }

                // 2) Alias quality ("320k" returned for requested "high") fails HTTP 403 -> drops to "standard"!
                instrumentation.runOnMainSync {
                    activity.playAt(1, openPlayer = false, restart = true)
                }
                awaitCondition("alias quality song fell back to standard via playingRequestedTier") {
                    activity.playbackPhase == PlaybackPhase.Ready &&
                        activity.loadedKey == aliasSong.key &&
                        activity.playingQuality == "standard" &&
                        activity.playingRequestedTier == "standard"
                }
            } finally {
                instrumentation.runOnMainSync {
                    activity.pauseRecoveryIfPending()
                    activity.exitingAfterResumeSave = true
                    activity.resetStream(player())
                    activity.playbackPhase = PlaybackPhase.Idle
                    activity.queue = emptyList(); activity.queueIndex = -1
                    activity.quality = originalQuality
                    activity.setAutoSourceFallback(originalFallback, false)
                    activity.library = originalLibrary
                    activity.plugins = originalPlugins
                    activity.resumeStore = originalResume
                    activity.pinnedSources = originalPinned
                    activity.finish()
                }
            }
        } finally {
            server.shutdown()
        }
    }

    @Test fun duplicateTracksPreserveExactIndexAndPartyEntryOwnership() = runBlocking {
        val isolated = storage()
        val repo = Plugins(isolated, PluginClient(context))
        assertFalse(
            repo.importSource(
                "module.exports = { platform: 'DupQueue', getMediaSource() { return {}; } };",
                "https://example.invalid/dup.js",
            ).failed,
        )
        val plugin = repo.state.value.plugins.single()
        val a = plugin.song(JSONObject().put("id", "a").put("title", "曲A").put("artist", "歌手"))
        val b = plugin.song(JSONObject().put("id", "b").put("title", "曲B").put("artist", "歌手"))
        val c = plugin.song(JSONObject().put("id", "c").put("title", "曲C").put("artist", "歌手"))
        val d = plugin.song(JSONObject().put("id", "d").put("title", "曲D").put("artist", "歌手"))
        val e = plugin.song(JSONObject().put("id", "e").put("title", "曲E").put("artist", "歌手"))

        // 1. ActiveQueue.placeForImmediatePlayback never jumps backward to earlier duplicate (< index)
        ActiveQueue.replace(listOf(a, b, c, a, d), start = 2, radioMode = false, shuffle = false)
        ActiveQueue.index = 2 // currently at C(2)
        val idA0 = ActiveQueue.entryIdAt(0)!!
        val idA3 = ActiveQueue.entryIdAt(3)!!
        assertNotEquals(idA0, idA3)
        assertEquals(3, ActiveQueue.placeForImmediatePlayback(a))
        assertEquals(idA0, ActiveQueue.entryIdAt(0))

        // Inserting a new song E places at index+1 (3) and shifts A(3) -> A(4) while keeping entryIds intact
        assertEquals(3, ActiveQueue.placeForImmediatePlayback(e))
        assertEquals(listOf(a, b, c, e, a, d).map { it.key }, ActiveQueue.songs.map { it.key })
        assertEquals(4, ActiveQueue.indexOfEntryId(idA3))

        // 2. ActiveQueue.enqueue keeps already-played history (< index) untouched
        ActiveQueue.replace(listOf(a, b, c), start = 1, radioMode = false, shuffle = false)
        ActiveQueue.index = 1 // B(1)
        val histId = ActiveQueue.entryIdAt(0)!!
        assertTrue(ActiveQueue.enqueue(a, next = true))
        assertEquals(listOf(a, b, a, c).map { it.key }, ActiveQueue.songs.map { it.key })
        assertEquals(histId, ActiveQueue.entryIdAt(0))
        assertNotEquals(histId, ActiveQueue.entryIdAt(2))

        // 3. MainActivity partyRequesterClients keys by entryId so Guest B cannot claim Host's A(0)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val isolatedResumeDir = File(context.cacheDir, "dup-resume-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val isolatedResumeStore = ResumeStore(
            object : android.content.ContextWrapper(context) {
                override fun getFilesDir(): File = isolatedResumeDir
            },
        )
        val monitor = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
        val injector = androidx.test.runner.lifecycle.ActivityLifecycleCallback { act, stage ->
            if (stage == androidx.test.runner.lifecycle.Stage.PRE_ON_CREATE && act is MainActivity) {
                act.resumeStore = isolatedResumeStore
            }
        }
        monitor.addLifecycleCallback(injector)
        val activity = try {
            instrumentation.startActivitySync(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as MainActivity
        } finally {
            monitor.removeLifecycleCallback(injector)
        }
        val originalResume = activity.resumeStore
        try {
            instrumentation.runOnMainSync {
                activity.resumeStore = isolatedResumeStore
                activity.partyRequesters.clear()
                activity.partyRequesterClients.clear()
                activity.playQueue(listOf(a, b), index = 1)
                val hostEntryId = ActiveQueue.entryIdAt(0)!!
                activity.enqueuePartySong(a, next = false, guest = "小红", clientId = "guest_b")
                val guestEntryId = ActiveQueue.entryIdAt(2)!!
                assertEquals(3, activity.queue.size)
                assertNotEquals(hostEntryId, guestEntryId)
                assertNull(activity.partyRequesterClients[hostEntryId])
                assertEquals("guest_b", activity.partyRequesterClients[guestEntryId])
                assertEquals("小红", activity.partyRequesters[guestEntryId])
                activity.removeQueueItem(2)
                assertNull(activity.partyRequesterClients[guestEntryId])
                assertNull(activity.partyRequesters[guestEntryId])
                assertEquals(2, activity.queue.size)
            }
        } finally {
            instrumentation.runOnMainSync {
                activity.resumeStore = originalResume
                activity.partyRequesters.clear()
                activity.partyRequesterClients.clear()
                activity.queue = emptyList()
                activity.queueIndex = -1
                activity.exitingAfterResumeSave = true
                activity.finish()
            }
            isolatedResumeDir.deleteRecursively()
        }
    }

    @Test fun pluginInvalidatedExceptionPreventsHeadStartRaceHang() = runBlocking {
        val outcome = headStartRace<String>(
            headStartMs = 50L,
            enableFallback = true,
            primary = { throw PluginInvalidatedException() },
            fallback = { RaceOutcome.Miss },
        )
        assertTrue(outcome is RaceResult.Exhausted)
    }

    @Test fun pausedFallbackDoesNotTrapActivePlaybackInNoCrossSourceAndInvalidatedPlayAtTransitionsOutOfResolving() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        Fixture().use { f ->
            f.install()
            val activity = instrumentation.startActivitySync(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as MainActivity
            fun player() = activity.controller
            suspend fun awaitCondition(label: String, check: () -> Boolean) {
                withTimeout(20_000) {
                    while (true) {
                        var ok = false
                        instrumentation.runOnMainSync { ok = check() }
                        if (ok) return@withTimeout
                        delay(40)
                    }
                }
            }
            awaitCondition("controller connected") { player() != null }
            val original = f.a.song(f.item("original"))
            val next = f.a.song(f.item("next", "下一首"))
            val originalLibrary = activity.library
            val originalPlugins = activity.plugins
            val originalResume = activity.resumeStore
            val originalPinned = activity.pinnedSources
            val originalFallback = activity.autoSourceFallback
            val originalQuality = activity.quality
            try {
                // 1) Simulate paused-state recovery memory (allowCrossSource = false) while autoSourceFallback = true:
                //    when active playback (playWhenReady = true) hits a stream error, it MUST NOT reuse allowCrossSource = false!
                instrumentation.runOnMainSync {
                    activity.plugins = f.repository
                    activity.library = MusicLibrary(f.store)
                    activity.resumeStore = ResumeStore(f.store)
                    activity.pinnedSources = PinnedSources(f.store)
                    activity.quality = "high"
                    f.mode = "same"
                    f.requests.clear()
                    activity.setAutoSourceFallback(true, false)
                    activity.queue = listOf(original, next)
                    activity.playAt(0, openPlayer = false, autoplay = false, restart = true)
                }
                awaitCondition("paused playAt loaded original") {
                    activity.loadedKey == original.key && activity.playbackPhase == PlaybackPhase.Ready
                }
                // Seed a paused-state allowCrossSource=false memory and trigger active playback error:
                instrumentation.runOnMainSync {
                    f.mode = "fallback"
                    activity.recoveryMemory = original.key to SourceRecovery(
                        plugins = f.repository,
                        original = original,
                        primary = original,
                        preferred = "high",
                        allowCrossSource = false,
                        initialTiers = emptyList(),
                    )
                    player()!!.play()
                    val activeId = ActiveQueue.attempt.item!!.mediaId
                    val err = PlaybackException("HTTP 403", null, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
                    activity.onAttemptEvent(
                        Bundle().apply {
                            putString("mediaId", activeId)
                            putBundle("error", err.toBundle())
                            putString("httpCode", "403")
                        },
                    )
                }
                awaitCondition("active playback error escaped paused allowCrossSource=false memory to backup B") {
                    activity.playbackPhase == PlaybackPhase.Ready &&
                        activity.loadedKey == original.key &&
                        activity.playbackSong()?.pluginId == f.b.id
                }
                assertTrue(f.requests.any { it.startsWith("/search/B") })

                // 2) Plugin invalidation during queued call throws PluginInvalidatedException and never leaves playAt stuck in Resolving
                val client = PluginClient(context, workerLimitOverride = 1)
                val gateJob = launch {
                    runCatching {
                        client.call(
                            "module.exports={platform:'Hold', search(){const end=Date.now()+400; while(Date.now()<end){} return {data:[]}}}",
                            JSONObject(),
                            "search",
                            JSONArray(),
                            "other-plugin",
                        )
                    }
                }
                delay(40)
                val invalidatedErr = runCatching {
                    kotlinx.coroutines.supervisorScope {
                        val pending = async {
                            client.call(
                                "module.exports={platform:'Inv', getMediaSource(){return {}}}",
                                JSONObject(),
                                "getMediaSource",
                                JSONArray(),
                                "inv-plugin",
                            )
                        }
                        delay(20)
                        client.invalidatePlugin("inv-plugin")
                        pending.await()
                    }
                }.exceptionOrNull()
                gateJob.join()
                assertTrue("Expected PluginInvalidatedException, got $invalidatedErr", invalidatedErr is PluginInvalidatedException)
            } finally {
                instrumentation.runOnMainSync {
                    activity.pauseRecoveryIfPending()
                    activity.exitingAfterResumeSave = true
                    activity.resetStream(player())
                    activity.playbackPhase = PlaybackPhase.Idle
                    activity.queue = emptyList(); activity.queueIndex = -1
                    activity.quality = originalQuality
                    activity.setAutoSourceFallback(originalFallback, false)
                    activity.library = originalLibrary
                    activity.plugins = originalPlugins
                    activity.resumeStore = originalResume
                    activity.pinnedSources = originalPinned
                    activity.finish()
                }
            }
        }
    }

    private fun wave(seconds: Int = 30): ByteArray {
        val samples = 22_050 * seconds
        return ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + samples * 2); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(22_050); putInt(44_100); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(samples * 2)
        }.array()
    }
}
