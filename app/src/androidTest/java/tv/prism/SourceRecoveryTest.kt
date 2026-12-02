package tv.prism

import tv.prism.sources.Plugin

import tv.prism.library.LibraryBackup
import tv.prism.library.MusicLibrary
import tv.prism.sources.PluginClient
import tv.prism.sources.Plugins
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

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
import java.util.concurrent.TimeUnit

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
                            mode == "fallback" && source == "B"
                        val media = server.url(if (good) "/good.wav" else "/bad.wav").newBuilder()
                            .addQueryParameter("source", source).addQueryParameter("quality", quality).build()
                        val result = json(JSONObject().put("url", media.toString()).put("maxAge", 0))
                        return if (id != "next" && mode == "slow") result.setBodyDelay(2, TimeUnit.SECONDS) else result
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

    private fun wave(): ByteArray {
        val samples = 22_050 * 30
        return ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + samples * 2); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(22_050); putInt(44_100); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(samples * 2)
        }.array()
    }
}
