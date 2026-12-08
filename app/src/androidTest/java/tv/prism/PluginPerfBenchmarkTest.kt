package tv.prism

import android.app.Instrumentation
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import tv.prism.sources.Plugin
import tv.prism.sources.PluginClient
import tv.prism.sources.PluginSources
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Isolated baseline & post-optimization performance benchmark for PrismAura TV plugin execution.
 *
 * Isolation guarantees (AGENTS.md §5):
 * - Uses [PluginClient] with explicit `workerLimitOverride` so device SharedPreferences are never modified.
 * - Uses unique `perf-bench-*` plugin IDs without cookie writes or repository persistence (`plugins.json` untouched).
 * - Deletes only the exact synthetic SHA-256 script files it creates in `filesDir/plugin-sources` on teardown.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class PluginPerfBenchmarkTest {

    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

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

    private fun computeStats(samplesMs: List<Double>): Stats {
        require(samplesMs.isNotEmpty())
        val sorted = samplesMs.sorted()
        val avg = sorted.sum() / sorted.size
        fun pct(q: Double): Double = sorted[((sorted.size - 1) * q).toInt().coerceIn(0, sorted.lastIndex)]
        return Stats(
            n = sorted.size,
            avgMs = avg,
            p50Ms = pct(0.50),
            p95Ms = pct(0.95),
            minMs = sorted.first(),
            maxMs = sorted.last(),
        )
    }

    private fun report(line: String) {
        Log.i(TAG, line)
        val bundle = Bundle().apply {
            putString(Instrumentation.REPORT_KEY_STREAMRESULT, "\n[PERF] $line")
        }
        InstrumentationRegistry.getInstrumentation().sendStatus(0, bundle)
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

    @Test
    fun t01_coldFirstCall() = runBlocking {
        val src640 = registerSynthetic("Cold640", SIZE_640KB, salt = 1)
        val src1m = registerSynthetic("Cold1MB", SIZE_1MB, salt = 2)
        val vars = JSONObject().put("api_key", "bench-key-1")

        // A1: Very first call into :plugins process (service bind + WebView #1 creation + 1.46MB runtime + 640KB plugin load + invoke)
        val client1 = PluginClient(context, workerLimitOverride = 1)
        var res640: JSONObject? = null
        val coldFirst640Ms = measureSuspendMs {
            res640 = client1.call(
                src640,
                vars,
                "search",
                JSONArray().put("cold-q").put(1).put("music"),
                pluginId = "perf-bench-cold-640",
            ) as JSONObject
        }
        assertTrue(res640!!.getJSONArray("data").length() == 1)
        report(
            String.format(
                Locale.US,
                "A1_COLD_FIRST_CALL_640KB (bind+webview+runtime+load+invoke, %dB): %.2fms",
                src640.toByteArray(Charsets.UTF_8).size,
                coldFirst640Ms,
            ),
        )

        // A2: Cold creation of a 2nd WebView worker (process already bound, forces new WebView #2 + 1.46MB runtime + 1MB plugin load)
        val server = MockWebServer()
        val holdStarted = CountDownLatch(1)
        val releaseHold = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path?.startsWith("/hold") == true) {
                    holdStarted.countDown()
                    releaseHold.await(10, TimeUnit.SECONDS)
                    return MockResponse().setBody("""{"isEnd":true,"data":[{"id":"h1","title":"hold"}]}""")
                }
                return MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val client2 = PluginClient(context, workerLimitOverride = 2)
            val holder = launch(Dispatchers.IO) {
                client2.call(
                    src640,
                    vars,
                    "search",
                    JSONArray().put(server.url("/hold").toString()).put(1).put("music"),
                    pluginId = "perf-bench-cold-640",
                )
            }
            assertTrue("Worker 1 should enter /hold", withContext(Dispatchers.IO) { holdStarted.await(15, TimeUnit.SECONDS) })

            var res1m: JSONObject? = null
            val coldSecondWorker1mMs = measureSuspendMs {
                res1m = client2.call(
                    src1m,
                    vars,
                    "search",
                    JSONArray().put("cold-w2").put(1).put("music"),
                    pluginId = "perf-bench-cold-1m",
                ) as JSONObject
            }
            assertTrue(res1m!!.getJSONArray("data").length() == 1)
            releaseHold.countDown()
            holder.join()
            report(
                String.format(
                    Locale.US,
                    "A2_COLD_WORKER2_1MB (newWebView+runtime+load+invoke, %dB): %.2fms",
                    src1m.toByteArray(Charsets.UTF_8).size,
                    coldSecondWorker1mMs,
                ),
            )
        } finally {
            releaseHold.countDown()
            server.shutdown()
        }
    }

    @Test
    fun t02_warmRepeatedSameContext() = runBlocking {
        val client = PluginClient(context, workerLimitOverride = 1)
        val vars = JSONObject().put("api_key", "bench-key-warm")

        for ((label, targetSize, salt) in listOf(
            Triple("1KB", SIZE_1KB, 10),
            Triple("640KB", SIZE_640KB, 11),
            Triple("1MB", SIZE_1MB, 12),
        )) {
            val src = registerSynthetic("Warm_$label", targetSize, salt)
            val pluginId = "perf-bench-warm-$label"
            // Prime worker with this exact (pluginId, sourceHash, varsHash)
            val prime = client.call(src, vars, "search", JSONArray().put("prime").put(1).put("music"), pluginId) as JSONObject
            val primeLoadSeq = prime.getJSONArray("data").getJSONObject(0).getInt("loadSeq")

            val samples = ArrayList<Double>(10)
            var lastLoadSeq = primeLoadSeq
            for (i in 1..10) {
                var res: JSONObject? = null
                val ms = measureSuspendMs {
                    res = client.call(src, vars, "search", JSONArray().put("q$i").put(1).put("music"), pluginId) as JSONObject
                }
                lastLoadSeq = res!!.getJSONArray("data").getJSONObject(0).getInt("loadSeq")
                samples += ms
            }
            val s = computeStats(samples)
            report("B_WARM_REPEATED_${label} (${src.toByteArray(Charsets.UTF_8).size}B, loadSeq ${primeLoadSeq}->${lastLoadSeq}): ${s.format()}")
        }

        // B4: Warm repeated 640KB with 1 local MockWebServer HTTP request (isolates JS overhead vs local HTTP bridge)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return MockResponse().setBody("""{"isEnd":true,"data":[{"id":"http-1","title":"Fast HTTP Track","artist":"A"}]}""")
            }
        }
        server.start()
        try {
            val src640 = registerSynthetic("WarmHttp640", SIZE_640KB, salt = 13)
            val pluginId = "perf-bench-warm-http-640"
            val url = server.url("/api/search").toString()
            client.call(src640, vars, "search", JSONArray().put(url).put(1).put("music"), pluginId)

            val samples = ArrayList<Double>(10)
            for (i in 1..10) {
                val ms = measureSuspendMs {
                    val res = client.call(src640, vars, "search", JSONArray().put("$url?i=$i").put(1).put("music"), pluginId) as JSONObject
                    assertEquals(1, res.getJSONArray("data").length())
                }
                samples += ms
            }
            report("B_WARM_REPEATED_640KB_LOCAL_HTTP (${src640.toByteArray(Charsets.UTF_8).size}B): ${computeStats(samples).format()}")
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun t03_crossPluginSwitch() = runBlocking {
        val vars = JSONObject().put("api_key", "bench-key-switch")
        for ((label, targetSize, saltBase) in listOf(
            Triple("640KB", SIZE_640KB, 20),
            Triple("1MB", SIZE_1MB, 30),
        )) {
            val srcA = registerSynthetic("SwitchA_$label", targetSize, saltBase)
            val srcB = registerSynthetic("SwitchB_$label", targetSize, saltBase + 1)
            val idA = "perf-bench-switch-a-$label"
            val idB = "perf-bench-switch-b-$label"

            // C1: workers=1 -> every A<->B switch forces loadSandbox() (1.46MB runtime reload) + plugin reload
            val client1 = PluginClient(context, workerLimitOverride = 1)
            client1.call(srcA, vars, "search", JSONArray().put("initA").put(1).put("music"), idA)
            val forcedSwitchSamples = ArrayList<Double>(6)
            repeat(3) { cycle ->
                forcedSwitchSamples += measureSuspendMs {
                    val resB = client1.call(srcB, vars, "search", JSONArray().put("b$cycle").put(1).put("music"), idB) as JSONObject
                    assertEquals(1, resB.getJSONArray("data").length())
                }
                forcedSwitchSamples += measureSuspendMs {
                    val resA = client1.call(srcA, vars, "search", JSONArray().put("a$cycle").put(1).put("music"), idA) as JSONObject
                    assertEquals(1, resA.getJSONArray("data").length())
                }
            }
            report("C1_CROSS_PLUGIN_SWITCH_W1_${label} (forced loadSandbox): ${computeStats(forcedSwitchSamples).format()}")

            // C2: workers=2 -> worker 1 keeps A, worker 2 keeps B (affinity hit, no loadSandbox)
            val client2 = PluginClient(context, workerLimitOverride = 2)
            // Prime both workers so A is on one worker and B is on the other
            coroutineScope {
                val jA = async { client2.call(srcA, vars, "search", JSONArray().put("primeA").put(1).put("music"), idA) }
                val jB = async { client2.call(srcB, vars, "search", JSONArray().put("primeB").put(1).put("music"), idB) }
                awaitAll(jA, jB)
            }
            val affinitySwitchSamples = ArrayList<Double>(6)
            repeat(3) { cycle ->
                affinitySwitchSamples += measureSuspendMs {
                    val resB = client2.call(srcB, vars, "search", JSONArray().put("b$cycle").put(1).put("music"), idB) as JSONObject
                    assertEquals(1, resB.getJSONArray("data").length())
                }
                affinitySwitchSamples += measureSuspendMs {
                    val resA = client2.call(srcA, vars, "search", JSONArray().put("a$cycle").put(1).put("music"), idA) as JSONObject
                    assertEquals(1, resA.getJSONArray("data").length())
                }
            }
            report("C2_CROSS_PLUGIN_SWITCH_W2_${label} (affinity hit): ${computeStats(affinitySwitchSamples).format()}")
        }
    }

    @Test
    fun t04_cancelThenCall() = runBlocking {
        val client = PluginClient(context, workerLimitOverride = 1)
        val vars = JSONObject().put("api_key", "bench-key-cancel")

        for ((label, targetSize, salt) in listOf(
            Triple("640KB", SIZE_640KB, 40),
            Triple("1MB", SIZE_1MB, 41),
        )) {
            val src = registerSynthetic("Cancel_$label", targetSize, salt)
            val pluginId = "perf-bench-cancel-$label"
            // Prime worker
            client.call(src, vars, "search", JSONArray().put("prime").put(1).put("music"), pluginId)

            val samples = ArrayList<Double>(5)
            val loadSeqDeltas = ArrayList<Int>(5)
            repeat(5) { iter ->
                val server = MockWebServer()
                val slowHit = CountDownLatch(1)
                val releaseSlow = CountDownLatch(1)
                server.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        slowHit.countDown()
                        releaseSlow.await(5, TimeUnit.SECONDS)
                        return MockResponse().setBody("""{"isEnd":true,"data":[]}""")
                    }
                }
                server.start()
                try {
                    val slowUrl = server.url("/slow-$iter").toString()
                    val beforeRes = client.call(src, vars, "search", JSONArray().put("pre-$iter").put(1).put("music"), pluginId) as JSONObject
                    val beforeSeq = beforeRes.getJSONArray("data").getJSONObject(0).getInt("loadSeq")

                    val job = launch(Dispatchers.IO) {
                        runCatching {
                            client.call(src, vars, "search", JSONArray().put(slowUrl).put(1).put("music"), pluginId)
                        }
                    }
                    assertTrue("Slow request must reach MockWebServer", withContext(Dispatchers.IO) { slowHit.await(15, TimeUnit.SECONDS) })
                    job.cancelAndJoin()

                    var afterRes: JSONObject? = null
                    val followUpMs = measureSuspendMs {
                        afterRes = client.call(src, vars, "search", JSONArray().put("after-$iter").put(1).put("music"), pluginId) as JSONObject
                    }
                    val afterSeq = afterRes!!.getJSONArray("data").getJSONObject(0).getInt("loadSeq")
                    samples += followUpMs
                    loadSeqDeltas += (afterSeq - beforeSeq)
                } finally {
                    releaseSlow.countDown()
                    server.shutdown()
                }
            }
            report("D_CANCEL_THEN_CALL_${label} (loadSeqDeltas=$loadSeqDeltas): ${computeStats(samples).format()}")
        }

        // D2: Warm sibling baseline when cancelling a co-resident plugin mid-JS on the same worker.
        val siblingA = registerSynthetic("CancelSiblingA", SIZE_640KB, 42)
        val targetB = registerSynthetic("CancelTargetB", SIZE_640KB, 43)
        val idA = "perf-bench-cancel-sibling-a"
        val idB = "perf-bench-cancel-target-b"
        val primeA = client.call(siblingA, vars, "search", JSONArray().put("warmA").put(1).put("music"), idA) as JSONObject
        val beforeSiblingSeq = primeA.getJSONArray("data").getJSONObject(0).getInt("loadSeq")
        client.call(targetB, vars, "search", JSONArray().put("warmB").put(1).put("music"), idB)

        val siblingServer = MockWebServer()
        val slowBHit = CountDownLatch(1)
        val releaseSlowB = CountDownLatch(1)
        siblingServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                slowBHit.countDown()
                releaseSlowB.await(5, TimeUnit.SECONDS)
                return MockResponse().setBody("""{"isEnd":true,"data":[]}""")
            }
        }
        siblingServer.start()
        try {
            val cancelJob = launch(Dispatchers.IO) {
                runCatching {
                    client.call(targetB, vars, "search", JSONArray().put(siblingServer.url("/slow-b").toString()).put(1).put("music"), idB)
                }
            }
            assertTrue("Target B should reach MockWebServer", withContext(Dispatchers.IO) { slowBHit.await(15, TimeUnit.SECONDS) })
            cancelJob.cancelAndJoin()

            var afterSibling: JSONObject? = null
            val siblingFollowUpMs = measureSuspendMs {
                afterSibling = client.call(siblingA, vars, "search", JSONArray().put("postA").put(1).put("music"), idA) as JSONObject
            }
            val afterSiblingSeq = afterSibling!!.getJSONArray("data").getJSONObject(0).getInt("loadSeq")
            report(
                String.format(
                    Locale.US,
                    "D2_CANCEL_SIBLING_RELOAD_MS (siblingLoadSeq %d->%d, reloaded=%s): %.2fms",
                    beforeSiblingSeq,
                    afterSiblingSeq,
                    (afterSiblingSeq != beforeSiblingSeq).toString(),
                    siblingFollowUpMs,
                ),
            )
        } finally {
            releaseSlowB.countDown()
            siblingServer.shutdown()
        }
    }

    @Test
    fun t05_concurrentCatalogAndPlaybackContention() = runBlocking {
        val vars = JSONObject().put("api_key", "bench-key-contention")
        val client = PluginClient(context, workerLimitOverride = 2)
        val plugins = (1..4).map { idx ->
            val src = registerSynthetic("Contend_$idx", SIZE_640KB, salt = 50 + idx)
            Plugin(
                id = "perf-bench-contend-$idx",
                url = "",
                source = src,
                metadata = JSONObject().put("platform", "Contend_$idx"),
                variables = vars,
            )
        }
        val playbackPlugin = plugins[0]
        // Warm worker pool so cold WebView creation doesn't skew contention timing
        coroutineScope {
            val w1 = async { client.call(plugins[0].source, vars, "search", JSONArray().put("warm0").put(1).put("music"), plugins[0].id) }
            val w2 = async { client.call(plugins[1].source, vars, "search", JSONArray().put("warm1").put(1).put("music"), plugins[1].id) }
            awaitAll(w1, w2)
        }

        val playbackSamples = ArrayList<Double>(3)
        val catalogWallSamples = ArrayList<Double>(3)

        repeat(3) { round ->
            val server = MockWebServer()
            val activeCatalogHits = AtomicInteger(0)
            val twoWorkersOccupied = CountDownLatch(2)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    return when {
                        path.startsWith("/catalog") -> {
                            activeCatalogHits.incrementAndGet()
                            twoWorkersOccupied.countDown()
                            val page = request.requestUrl?.queryParameter("page")?.toIntOrNull() ?: 1
                            Thread.sleep(250)
                            if (page == 1) {
                                // Empty page 1 forces loadPluginPage to fetch page 2 (tests slot-holding across pages)
                                MockResponse().setBody("""{"isEnd":false,"data":[]}""")
                            } else {
                                MockResponse().setBody("""{"isEnd":true,"data":[{"id":"cat-$page","title":"Catalog Track $page"}]}""")
                            }
                        }
                        path.startsWith("/media") -> {
                            Thread.sleep(10)
                            MockResponse().setBody("""{"url":"https://bench.invalid/play-round-$round.mp3"}""")
                        }
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            server.start()
            try {
                val catalogUrl = server.url("/catalog").toString()
                val mediaUrl = server.url("/media").toString()
                val catalogStartNs = SystemClock.elapsedRealtimeNanos()
                var playbackMs = 0.0
                coroutineScope {
                    val catalogJobs = plugins.mapIndexed { idx, p ->
                        async(Dispatchers.IO) {
                            val page = client.callPage(p, "search", 1, "data") { pageNum ->
                                JSONArray().put("$catalogUrl?src=$idx").put(pageNum).put("music")
                            }
                            assertEquals(2, page.number)
                            assertEquals(1, page.response.getJSONArray("data").length())
                        }
                    }
                    // Wait until both workers are actively busy executing catalog page 1
                    assertTrue(
                        "2 workers should be occupied by catalog searches",
                        withContext(Dispatchers.IO) { twoWorkersOccupied.await(15, TimeUnit.SECONDS) },
                    )
                    // Launch playback getMediaSource while 2 catalog calls are running & 2 are queued
                    val mediaDeferred = async(Dispatchers.IO) {
                        measureSuspendMs {
                            val res = client.call(
                                playbackPlugin.source,
                                vars,
                                "getMediaSource",
                                JSONArray().put(JSONObject().put("id", "play-$round").put("probeUrl", mediaUrl)).put("320k"),
                                playbackPlugin.id,
                            ) as? JSONObject
                            assertNotNull(res)
                            assertTrue(res!!.getString("url").contains("play-round-$round"))
                        }
                    }
                    playbackMs = mediaDeferred.await()
                    catalogJobs.awaitAll()
                }
                val catalogWallMs = (SystemClock.elapsedRealtimeNanos() - catalogStartNs) / 1_000_000.0
                playbackSamples += playbackMs
                catalogWallSamples += catalogWallMs
            } finally {
                server.shutdown()
            }
        }
        report("E_CONTENTION_PLAYBACK_GETMEDIASOURCE_MS (4x2pg catalog vs 1 playback, 2 workers): ${computeStats(playbackSamples).format()}")
        report("E_CONTENTION_CATALOG_4_PLUGINS_WALL_MS (4x2pg catalog, 250ms/pg HTTP, 2 workers): ${computeStats(catalogWallSamples).format()}")
    }

    @Test
    fun t06_hostMicroBenchmarks() = runBlocking {
        val varsJson = JSONObject().put("api_key", "bench-key-123").put("cookie", "sid=abcdef1234567890").toString()
        val varsDigestSamples = (1..20).map {
            measureMs { PluginSources.digest(varsJson.toByteArray(Charsets.UTF_8)) }
        }
        report("F_MICRO_VARS_SHA256: ${computeStats(varsDigestSamples).format()}")

        for ((label, targetSize, saltBase) in listOf(
            Triple("1KB", SIZE_1KB, 70),
            Triple("640KB", SIZE_640KB, 80),
            Triple("1MB", SIZE_1MB, 90),
        )) {
            // Cold acquire (distinct script each time -> UTF-8 encode + SHA-256 + AtomicFile write)
            val coldAcquireSamples = ArrayList<Double>(5)
            val hashes = ArrayList<String>(5)
            for (i in 0 until 5) {
                val src = registerSynthetic("MicroCold_${label}_$i", targetSize, saltBase + i)
                var h = ""
                coldAcquireSamples += measureSuspendMs {
                    h = PluginSources.acquire(context, src)
                }
                hashes += h
                PluginSources.release(h)
            }
            report("F_MICRO_ACQUIRE_COLD_$label: ${computeStats(coldAcquireSamples).format()}")

            // Warm acquire (same String instance -> WeakHashMap hit + isFile + mutex)
            val stableSrc = registerSynthetic("MicroWarm_$label", targetSize, saltBase + 100)
            val stableHash = PluginSources.acquire(context, stableSrc)
            PluginSources.release(stableHash)
            val warmAcquireSamples = ArrayList<Double>(10)
            repeat(10) {
                var h = ""
                warmAcquireSamples += measureSuspendMs {
                    h = PluginSources.acquire(context, stableSrc)
                }
                PluginSources.release(h)
            }
            report("F_MICRO_ACQUIRE_WARM_$label: ${computeStats(warmAcquireSamples).format()}")

            // Warm acquire with copied String (same content, new String identity -> tests WeakHashMap miss!)
            val warmCopyAcquireSamples = ArrayList<Double>(10)
            repeat(10) {
                val copied = String(stableSrc.toCharArray())
                var h = ""
                warmCopyAcquireSamples += measureSuspendMs {
                    h = PluginSources.acquire(context, copied)
                }
                PluginSources.release(h)
            }
            report("F_MICRO_ACQUIRE_NEW_STRING_$label: ${computeStats(warmCopyAcquireSamples).format()}")

            // PluginSources.read (AtomicFile read + SHA-256 verify + UTF-8 decode)
            val readSamples = ArrayList<Double>(10)
            repeat(10) {
                readSamples += measureMs {
                    val readBack = PluginSources.read(context, stableHash)
                    assertEquals(stableSrc.length, readBack.length)
                }
            }
            report("F_MICRO_SOURCES_READ_$label: ${computeStats(readSamples).format()}")

            // JSONObject.quote(source)
            val quoteSamples = ArrayList<Double>(10)
            repeat(10) {
                quoteSamples += measureMs {
                    val q = JSONObject.quote(stableSrc)
                    assertTrue(q.length > stableSrc.length)
                }
            }
            report("F_MICRO_JSON_QUOTE_$label: ${computeStats(quoteSamples).format()}")
        }
    }

    @Test
    fun t07_workerHttpContentionPlaybackLane() = runBlocking {
        val vars = JSONObject().put("api_key", "bench-key-http-contention")
        val client = PluginClient(context, workerLimitOverride = 2)
        val slowMultiScript = """
            module.exports = {
              platform: 'HttpContendA',
              version: '1.0.0',
              async search(baseUrl) {
                const urls = [0, 1, 2, 3, 4, 5].map(i => baseUrl + '?slot=' + i);
                await Promise.all(urls.map(u => fetch(u).then(r => r.text())));
                return { isEnd: true, data: [] };
              }
            };
        """.trimIndent()
        val playbackScript = registerSynthetic("HttpContendB", SIZE_640KB, salt = 199)
        // Warm both workers first so WebView startup is excluded from contention timing.
        coroutineScope {
            val wA = async { client.call(slowMultiScript, vars, "describe", JSONArray(), "perf-bench-http-a") }
            val wB = async { client.call(playbackScript, vars, "search", JSONArray().put("warm").put(1).put("music"), "perf-bench-http-b") }
            awaitAll(wA, wB)
        }

        val server = MockWebServer()
        val slowSixReached = CountDownLatch(6)
        val releaseSlow = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/slow") -> {
                        slowSixReached.countDown()
                        releaseSlow.await(10, TimeUnit.SECONDS)
                        MockResponse().setBody("""{"ok":true}""")
                    }
                    path.startsWith("/media") -> {
                        MockResponse().setBody("""{"url":"https://bench.invalid/fast-media.mp3"}""")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val slowUrl = server.url("/slow").toString()
            val mediaUrl = server.url("/media").toString()
            val workerAJob = launch(Dispatchers.IO) {
                runCatching {
                    client.call(slowMultiScript, vars, "search", JSONArray().put(slowUrl).put(1).put("music"), "perf-bench-http-a")
                }
            }
            assertTrue(
                "Worker A should hold 6 concurrent slow requests on MockWebServer",
                withContext(Dispatchers.IO) { slowSixReached.await(15, TimeUnit.SECONDS) },
            )

            var playbackRes: JSONObject? = null
            val playbackMs = measureSuspendMs {
                playbackRes = client.call(
                    playbackScript,
                    vars,
                    "getMediaSource",
                    JSONArray().put(JSONObject().put("id", "fast-track").put("probeUrl", mediaUrl)).put("320k"),
                    "perf-bench-http-b",
                ) as? JSONObject
            }
            assertNotNull(playbackRes)
            assertEquals("https://bench.invalid/fast-media.mp3", playbackRes!!.getString("url"))
            assertTrue(
                "Worker B getMediaSource must complete promptly instead of blocking behind Worker A's 6 slow requests (took ${playbackMs}ms)",
                playbackMs < 5000.0,
            )
            report(String.format(Locale.US, "G_HTTP_CONTENTION_PLAYBACK_MS (6 slow vs PLAYBACK): %.2fms", playbackMs))

            releaseSlow.countDown()
            workerAJob.join()
        } finally {
            releaseSlow.countDown()
            server.shutdown()
        }
    }

    companion object {
        private const val TAG = "PrismPerfBench"
        private const val SIZE_1KB = 1024
        private const val SIZE_640KB = 640 * 1024
        private const val SIZE_1MB = 1000 * 1024 // Safely below Plugins.MAX_SCRIPT (1024 * 1024)

        private val createdHashes = java.util.Collections.synchronizedSet(mutableSetOf<String>())

        private fun registerSynthetic(platform: String, targetBytes: Int, salt: Int): String {
            val src = generateSyntheticPlugin(platform, targetBytes, salt)
            val hash = PluginSources.digest(src.toByteArray(Charsets.UTF_8))
            createdHashes.add(hash)
            return src
        }

        /**
         * Generates a realistic MusicFree plugin script with real JS AST density
         * (~15% eagerly-executed IIFEs + ~85% function definitions registered in a dispatch table,
         * matching webpack/esbuild-bundled 640KB-1MB plugins rather than padding comments/whitespace).
         */
        internal fun generateSyntheticPlugin(platform: String, targetBytes: Int, salt: Int = 0): String {
            val header = """
const axios = require('axios');
const CryptoJS = require('crypto-js');
const dayjs = require('dayjs');
const __salt = $salt;
const __loadSeq = (window.__perfLoadSeq = (window.__perfLoadSeq || 0) + 1);
const __registry = Object.create(null);
const __tables = [];
"""
            val footer = """
function __runSample(seed) {
  let acc = __salt;
  for (let i = 0; i < 4; i++) {
    const fn = __registry['m' + i];
    if (fn) acc = (acc + fn(seed, i)) & 0x7fffffff;
  }
  return acc;
}
module.exports = {
  platform: ${JSONObject.quote(platform)},
  version: '1.0.0',
  author: 'perf-bench',
  supportedSearchType: ['music', 'album', 'artist', 'sheet'],
  supportedQualities: ['128k', '320k', 'flac'],
  async search(query, page, type) {
    if (typeof query === 'string' && query.indexOf('http://') === 0) {
      const res = await axios.get(query + (query.indexOf('?') >= 0 ? '&' : '?') + 'page=' + page);
      const body = typeof res.data === 'string' ? JSON.parse(res.data) : res.data;
      return { isEnd: body.isEnd !== false, data: Array.isArray(body.data) ? body.data : [] };
    }
    const sig = __runSample(String(query || '') + ':' + page);
    return {
      isEnd: true,
      data: [{
        id: 'track-' + page + '-' + sig,
        title: 'Bench Track ' + query,
        artist: 'Bench Artist',
        album: 'Bench Album',
        duration: 215,
        loadSeq: __loadSeq,
        type: type || 'music',
      }],
    };
  },
  async getMediaSource(song, quality) {
    if (song && typeof song.probeUrl === 'string' && song.probeUrl.indexOf('http://') === 0) {
      const res = await axios.get(song.probeUrl);
      const body = typeof res.data === 'string' ? JSON.parse(res.data) : res.data;
      return { url: body.url || 'https://bench.invalid/stream.mp3', headers: { 'X-Load-Seq': String(__loadSeq) } };
    }
    const sig = __runSample((song && song.id) || 'id');
    return {
      url: 'https://bench.invalid/media/' + sig + '/' + (quality || 'standard') + '.mp3',
      headers: { 'X-Load-Seq': String(__loadSeq) },
    };
  },
};
"""
            val sb = StringBuilder(targetBytes + 4096)
            sb.append(header)
            var currentBytes = header.toByteArray(Charsets.UTF_8).size + footer.toByteArray(Charsets.UTF_8).size
            var idx = 0
            while (currentBytes < targetBytes) {
                val block = if (idx % 7 == 0) {
                    "(function(){\n" +
                        "  const t$idx = { k0: $idx, k1: ${idx * 3 + 1}, tag: 'mod_$idx', flags: [${idx and 7}, ${(idx shr 1) and 7}, ${(idx shr 2) and 7}, ${(idx shr 3) and 7}] };\n" +
                        "  function mix_$idx(v, s) {\n" +
                        "    let h = (v.length * 31 + s + t$idx.k0) | 0;\n" +
                        "    for (let j = 0; j < t$idx.flags.length; j++) {\n" +
                        "      h = (((h << 5) - h) ^ (t$idx.flags[j] + j + ${idx and 255})) | 0;\n" +
                        "    }\n" +
                        "    return h >>> 0;\n" +
                        "  }\n" +
                        "  __tables.push(t$idx);\n" +
                        "  __registry['m$idx'] = mix_$idx;\n" +
                        "})();\n"
                } else {
                    val saltHex = ((idx.toLong() * 2654435761L) and 0xFFFFFFFFL).toString(16)
                    "function __fn_$idx(input, offset) {\n" +
                        "  const str = String(input || '');\n" +
                        "  const base = { id: $idx, name: 'node_$idx', mode: ${idx % 4}, salt: '$saltHex' };\n" +
                        "  let acc = (base.id ^ (offset | 0)) | 0;\n" +
                        "  for (let i = 0; i < str.length; i++) {\n" +
                        "    const ch = str.charCodeAt(i);\n" +
                        "    switch ((ch + i) & 3) {\n" +
                        "      case 0: acc = ((acc * 33) ^ ch) | 0; break;\n" +
                        "      case 1: acc = ((acc + ch * 17) ^ base.mode) | 0; break;\n" +
                        "      case 2: acc = (((acc << 3) | (acc >>> 29)) + ch) | 0; break;\n" +
                        "      default: acc = (acc ^ (ch * 131 + ${idx and 63})) | 0; break;\n" +
                        "    }\n" +
                        "  }\n" +
                        "  return (acc >>> 0) + base.salt.length;\n" +
                        "}\n" +
                        "__registry['m$idx'] = __fn_$idx;\n"
                }
                sb.append(block)
                currentBytes += block.length // ASCII-only block: 1 char == 1 UTF-8 byte
                idx++
            }
            sb.append(footer)
            return sb.toString()
        }

        @JvmStatic
        @AfterClass
        fun cleanupSyntheticSources() {
            val ctx = InstrumentationRegistry.getInstrumentation().targetContext
            val dir = File(ctx.filesDir, "plugin-sources")
            createdHashes.forEach { hash ->
                runCatching { File(dir, "$hash.js").delete() }
                runCatching { File(dir, "$hash.js.bak").delete() }
            }
            createdHashes.clear()
        }
    }
}
