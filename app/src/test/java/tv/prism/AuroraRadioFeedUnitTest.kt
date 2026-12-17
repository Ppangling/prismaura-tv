package tv.prism

import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.prism.catalog.Discovery
import tv.prism.catalog.RadioFeedCoordinator
import tv.prism.catalog.RadioFeedGateway
import tv.prism.library.Song
import tv.prism.sources.AccountFeedEntryEligibility
import tv.prism.sources.CallPriority
import tv.prism.sources.PersonalRadarBatch
import tv.prism.sources.Plugin

class AuroraRadioFeedUnitTest {

    private fun track(
        pluginId: String,
        id: String,
        title: String,
        artist: String,
    ): Song = Song(
        pluginId = pluginId,
        data = JSONObject()
            .put("id", id)
            .put("title", title)
            .put("artist", artist),
    )

    private fun plugin(
        id: String,
        daily: Boolean = true,
        radar: Boolean = true,
        enabled: Boolean = true,
    ): Plugin = Plugin(
        id = id,
        url = "https://example.invalid/$id.js",
        source = "",
        metadata = JSONObject()
            .put("name", id)
            .put("dailyRecommend", daily)
            .put("personalRadar", radar),
        variables = JSONObject(),
        enabled = enabled,
    )

    @Test
    fun crossPlatformIdentityAndEquivalenceMergeDecorativeVariantsWhileKeepingTrueVersionsAndDistinctArtists() {
        val neteaseQingtian = track("netease", "1", "晴天", "周杰伦")
        val qqQingtianOst = track("qq", "2", "晴天 (电影《不能说的秘密》插曲)", "周杰伦")
        val kugouQingtianOrig = track("kugou", "3", "晴天（原唱：周杰伦）", "周杰伦")
        val appleQingtianRemaster = track("apple", "4", "晴天 - Remastered 2023", "周杰伦")
        val liveQingtianA = track("netease", "5", "晴天 (Live)", "周杰伦")
        val liveQingtianB = track("qq", "6", "晴天 (2004无与伦比演唱会现场)", "周杰伦")

        assertEquals(Discovery.radioIdentity(neteaseQingtian), Discovery.radioIdentity(qqQingtianOst))
        assertEquals(Discovery.radioIdentity(neteaseQingtian), Discovery.radioIdentity(kugouQingtianOrig))
        assertEquals(Discovery.radioIdentity(neteaseQingtian), Discovery.radioIdentity(appleQingtianRemaster))
        assertNotEquals(Discovery.radioIdentity(neteaseQingtian), Discovery.radioIdentity(liveQingtianA))
        assertEquals(Discovery.radioIdentity(liveQingtianA), Discovery.radioIdentity(liveQingtianB))

        // Multi-artist delimiter, order, and solo+feat credit variations
        val collabA = track("netease", "10", "千里之外", "周杰伦 / 费玉清")
        val collabB = track("qq", "11", "千里之外", "费玉清、周杰伦")
        val collabFeat = track("apple", "12", "千里之外 (feat. 费玉清)", "周杰伦")
        assertEquals(Discovery.radioIdentity(collabA), Discovery.radioIdentity(collabB))
        assertTrue(Discovery.sameRadioRecording(collabA, collabFeat))

        // Bilingual artist aliases
        val gemA = track("netease", "20", "泡沫", "G.E.M.邓紫棋")
        val gemB = track("qq", "21", "泡沫", "邓紫棋 (G.E.M.)")
        val gemC = track("kuwo", "22", "泡沫", "邓紫棋")
        assertEquals(Discovery.radioIdentity(gemA), Discovery.radioIdentity(gemB))
        assertEquals(Discovery.radioIdentity(gemB), Discovery.radioIdentity(gemC))

        // Same song title by completely unrelated singers must NEVER collide
        val karenAi = track("netease", "30", "爱", "莫文蔚")
        val tigersAi = track("qq", "31", "爱", "小虎队")
        assertNotEquals(Discovery.radioIdentity(karenAi), Discovery.radioIdentity(tigersAi))
        assertFalse(Discovery.sameRadioRecording(karenAi, tigersAi))

        val mixed = Discovery.radio(
            local = emptyList(),
            candidates = listOf(
                neteaseQingtian,
                qqQingtianOst,
                kugouQingtianOrig,
                collabA,
                collabFeat,
                gemA,
                gemC,
                liveQingtianA,
                karenAi,
                tigersAi,
            ),
            random = Random(7),
            preserveCandidateOrder = true,
        )
        assertEquals(6, mixed.size)
        assertTrue(mixed.any { it.key == karenAi.key })
        assertTrue(mixed.any { it.key == tigersAi.key })
        assertTrue(mixed.any { it.key == liveQingtianA.key })
    }

    @Test
    fun roundRobinCoordinatorInterleavesPluginsAndFeedsWithoutStarvingDailyOrLosingFastPeersOnTimeout() = runBlocking {
        val p1 = plugin("p1", daily = true, radar = true)
        val p2 = plugin("p2", daily = true, radar = true)
        val slow = plugin("slow", daily = true, radar = false)

        val gateway = object : RadioFeedGateway {
            override fun eligibility(plugin: Plugin, nowMs: Long) = AccountFeedEntryEligibility.READY
            override fun sessionRevision(plugin: Plugin) = "rev-1"
            override fun cachedDaily(plugin: Plugin, nowMs: Long): List<Song>? = null
            override fun cachedRadar(plugin: Plugin, nowMs: Long): PersonalRadarBatch? = null

            override suspend fun fetchDaily(plugin: Plugin, priority: CallPriority, nowMs: Long): List<Song> {
                if (plugin.id == "slow") {
                    delay(2_000)
                }
                return (1..10).map { i ->
                    track(plugin.id, "d$i", "${plugin.id}-日推$i", "日推歌手${plugin.id}-$i")
                }
            }

            override suspend fun fetchRadar(plugin: Plugin, page: Int, priority: CallPriority): PersonalRadarBatch =
                PersonalRadarBatch(
                    songs = (1..10).map { i ->
                        track(plugin.id, "r$i", "${plugin.id}-雷达$i", "雷达歌手${plugin.id}-$i")
                    },
                    loadedPage = page,
                    hasMore = true,
                )
        }

        val coordinator = RadioFeedCoordinator()
        val batch = coordinator.collectPersonalized(
            installedPlugins = listOf(p1, p2, slow),
            gateway = gateway,
            priority = CallPriority.CATALOG,
            budgetMs = 150L,
            random = Random(42),
        )

        // Slow peer timed out, but p1 & p2 completed buckets must be retained (40 tracks total)!
        assertEquals(40, batch.songs.size)
        assertTrue(batch.anyFailed)
        val firstFourOrigins = batch.songs.take(4).map { "${it.pluginId}:${it.data.optString("id").first()}" }.toSet()
        assertEquals(setOf("p1:d", "p1:r", "p2:d", "p2:r"), firstFourOrigins)

        // 2:1 mixing with local library preserves both Daily and Radar tracks
        val local = (1..40).map { i -> track("local", "l$i", "本地熟歌$i", "熟歌歌手$i") }
        val radioQueue = Discovery.radio(
            local = local,
            candidates = batch.songs,
            random = Random(42),
            limit = 30,
            preserveCandidateOrder = true,
        )
        assertEquals(30, radioQueue.size)
        val freshInQueue = radioQueue.filter { it.pluginId != "local" }
        assertEquals(10, freshInQueue.size)
        assertTrue(freshInQueue.any { it.pluginId == "p1" && it.data.optString("id").startsWith("d") })
        assertTrue(freshInQueue.any { it.pluginId == "p1" && it.data.optString("id").startsWith("r") })
        assertTrue(freshInQueue.any { it.pluginId == "p2" && it.data.optString("id").startsWith("d") })
        assertTrue(freshInQueue.any { it.pluginId == "p2" && it.data.optString("id").startsWith("r") })
    }

    @Test
    fun failureCooldownSkipsLoggedOutPluginUntilSessionRevisionChangesAndRadarRespectsLoadedPageAndHasMore() = runBlocking {
        val p = plugin("qq", daily = false, radar = true)
        var currentRevision = "logged-out"
        val requestedPages = mutableListOf<Int>()
        val callCount = AtomicInteger(0)

        val gateway = object : RadioFeedGateway {
            override fun eligibility(plugin: Plugin, nowMs: Long) = AccountFeedEntryEligibility.READY
            override fun sessionRevision(plugin: Plugin) = currentRevision
            override fun cachedDaily(plugin: Plugin, nowMs: Long): List<Song>? = null
            override suspend fun fetchDaily(plugin: Plugin, priority: CallPriority, nowMs: Long): List<Song> = emptyList()
            override fun cachedRadar(plugin: Plugin, nowMs: Long): PersonalRadarBatch? = null

            override suspend fun fetchRadar(plugin: Plugin, page: Int, priority: CallPriority): PersonalRadarBatch {
                callCount.incrementAndGet()
                if (currentRevision == "logged-out") error("请先扫码登录")
                requestedPages += page
                return if (page == 1) {
                    // Simulate loadPluginPage skipping empty page 1 & 2 and landing on page 3 with 5 tracks
                    PersonalRadarBatch(
                        songs = (1..5).map { i -> track("qq", "p3-$i", "雷达首批发掘$i", "歌手$i") },
                        loadedPage = 3,
                        hasMore = true,
                    )
                } else {
                    PersonalRadarBatch(
                        songs = (1..5).map { i -> track("qq", "p4-$i", "雷达续页发掘$i", "续页歌手$i") },
                        loadedPage = page,
                        hasMore = false,
                    )
                }
            }
        }

        val coordinator = RadioFeedCoordinator { 1_000L }

        // 1) Logged-out call fails once, then cooldown suppresses repeat calls under the same sessionRevision.
        val firstFail = coordinator.collectPersonalized(listOf(p), gateway, priority = CallPriority.CATALOG)
        assertTrue(firstFail.songs.isEmpty())
        assertEquals(1, callCount.get())

        val suppressed = coordinator.collectPersonalized(listOf(p), gateway, priority = CallPriority.BACKGROUND)
        assertTrue(suppressed.songs.isEmpty())
        assertEquals("Cooldown must suppress repeat calls while sessionRevision is unchanged", 1, callCount.get())

        // 2) User logs in -> sessionRevision changes -> cooldown immediately lifts and page 1 loads (returning loadedPage=3).
        currentRevision = "logged-in-cookie-1"
        val page1Result = coordinator.collectPersonalized(listOf(p), gateway, priority = CallPriority.BACKGROUND)
        assertEquals(5, page1Result.songs.size)
        assertEquals(listOf(1), requestedPages)

        // 3) Next tail continuation sees buffer < 8 and hasMore=true -> must request page 4 (loadedPage + 1), NOT page 2!
        val consumed = page1Result.songs.mapTo(HashSet(), Discovery::radioIdentity)
        val page4Result = coordinator.collectPersonalized(
            installedPlugins = listOf(p),
            gateway = gateway,
            excludedIdentities = consumed,
            priority = CallPriority.BACKGROUND,
        )
        assertEquals(5, page4Result.songs.size)
        assertEquals(listOf(1, 4), requestedPages)

        // 4) Once hasMore=false and buffer is consumed, coordinator stops requesting further pages.
        val allConsumed = (page1Result.songs + page4Result.songs).mapTo(HashSet(), Discovery::radioIdentity)
        val callsBeforeEnd = callCount.get()
        val exhausted = coordinator.collectPersonalized(
            installedPlugins = listOf(p),
            gateway = gateway,
            excludedIdentities = allConsumed,
            priority = CallPriority.BACKGROUND,
        )
        assertTrue(exhausted.songs.isEmpty())
        assertEquals("Exhausted radar (hasMore=false) must not be polled again", callsBeforeEnd, callCount.get())
    }

    @Test
    fun collectPersonalizedIncludesAllSixReadySourcesWithoutFourSourceTruncation() = runBlocking {
        val plugins = (1..6).map { i -> plugin("src$i", daily = true, radar = false) }
        val gateway = object : RadioFeedGateway {
            override fun eligibility(plugin: Plugin, nowMs: Long) = AccountFeedEntryEligibility.READY
            override fun sessionRevision(plugin: Plugin) = "rev-1"
            override fun cachedDaily(plugin: Plugin, nowMs: Long): List<Song>? = null
            override fun cachedRadar(plugin: Plugin, nowMs: Long): PersonalRadarBatch? = null

            override suspend fun fetchDaily(plugin: Plugin, priority: CallPriority, nowMs: Long): List<Song> =
                listOf(track(plugin.id, "d1", "${plugin.id}-曲目", "歌手-${plugin.id}"))

            override suspend fun fetchRadar(plugin: Plugin, page: Int, priority: CallPriority): PersonalRadarBatch =
                PersonalRadarBatch(emptyList(), loadedPage = page, hasMore = false)
        }

        val coordinator = RadioFeedCoordinator { 10_000L }
        val batch = coordinator.collectPersonalized(
            installedPlugins = plugins,
            gateway = gateway,
            random = Random(1),
        )

        assertFalse(batch.anyFailed)
        assertEquals(6, batch.songs.size)
        assertEquals(
            setOf("src1", "src2", "src3", "src4", "src5", "src6"),
            batch.songs.map { it.pluginId }.toSet(),
        )
    }

    @Test
    fun coolingDownSourcesAreFilteredBeforeSelectionAndDoNotStarveHealthySources() = runBlocking {
        val plugins = (1..5).map { i -> plugin("p$i", daily = true, radar = false) }
        val failingIds = setOf("p1", "p2", "p3", "p4")
        val callsByPlugin = mutableMapOf<String, AtomicInteger>()

        val gateway = object : RadioFeedGateway {
            override fun eligibility(plugin: Plugin, nowMs: Long) = AccountFeedEntryEligibility.READY
            override fun sessionRevision(plugin: Plugin) = "rev-1"
            override fun cachedDaily(plugin: Plugin, nowMs: Long): List<Song>? = null
            override fun cachedRadar(plugin: Plugin, nowMs: Long): PersonalRadarBatch? = null

            override suspend fun fetchDaily(plugin: Plugin, priority: CallPriority, nowMs: Long): List<Song> {
                callsByPlugin.getOrPut(plugin.id) { AtomicInteger(0) }.incrementAndGet()
                if (plugin.id in failingIds) error("login expired")
                return listOf(track(plugin.id, "ok1", "${plugin.id}-正常推荐", "歌手-${plugin.id}"))
            }

            override suspend fun fetchRadar(plugin: Plugin, page: Int, priority: CallPriority): PersonalRadarBatch =
                PersonalRadarBatch(emptyList(), loadedPage = page, hasMore = false)
        }

        val coordinator = RadioFeedCoordinator { 5_000L }

        val first = coordinator.collectPersonalized(plugins, gateway, random = Random(2))
        assertTrue(first.anyFailed)
        assertEquals(listOf("p5"), first.songs.map { it.pluginId })

        val second = coordinator.collectPersonalized(plugins, gateway, random = Random(2))
        assertFalse("Second run must skip cooling sources cleanly without reporting failure", second.anyFailed)
        assertEquals(listOf("p5"), second.songs.map { it.pluginId })
        failingIds.forEach { id ->
            assertEquals("Cooling plugin $id must not be polled again", 1, callsByPlugin[id]?.get())
        }
        assertEquals(2, callsByPlugin["p5"]?.get())
    }

    @Test
    fun twentyPluginsRespectMaxConcurrencyAndBudgetWithoutBlockingCompletedSources() = runBlocking {
        val plugins = (1..20).map { i -> plugin("p$i", daily = true, radar = false) }
        val inFlight = AtomicInteger(0)
        val peakInFlight = AtomicInteger(0)

        val gateway = object : RadioFeedGateway {
            override fun eligibility(plugin: Plugin, nowMs: Long) = AccountFeedEntryEligibility.READY
            override fun sessionRevision(plugin: Plugin) = "rev-1"
            override fun cachedDaily(plugin: Plugin, nowMs: Long): List<Song>? = null
            override fun cachedRadar(plugin: Plugin, nowMs: Long): PersonalRadarBatch? = null

            override suspend fun fetchDaily(plugin: Plugin, priority: CallPriority, nowMs: Long): List<Song> {
                val nowActive = inFlight.incrementAndGet()
                peakInFlight.accumulateAndGet(nowActive, ::maxOf)
                try {
                    delay(20L)
                    return listOf(track(plugin.id, "d1", "${plugin.id}-歌曲", "歌手-${plugin.id}"))
                } finally {
                    inFlight.decrementAndGet()
                }
            }

            override suspend fun fetchRadar(plugin: Plugin, page: Int, priority: CallPriority): PersonalRadarBatch =
                PersonalRadarBatch(emptyList(), loadedPage = page, hasMore = false)
        }

        val coordinator = RadioFeedCoordinator { 1_000L }
        val batch = coordinator.collectPersonalized(
            installedPlugins = plugins,
            gateway = gateway,
            budgetMs = 90L,
            random = Random(3),
        )

        assertTrue("Peak concurrency must stay <= MAX_CONCURRENCY (2), was ${peakInFlight.get()}", peakInFlight.get() <= RadioFeedCoordinator.MAX_CONCURRENCY)
        assertTrue("Completed buckets before budget expiry must be retained", batch.songs.isNotEmpty())
        assertTrue("Exceeded budget must be flagged", batch.anyFailed)
    }

    @Test
    fun collectPersonalizedRespectsAllowedPluginIdsWhitelistAndEmptyFallback() = runBlocking {
        val p1 = plugin("netease", daily = true, radar = true)
        val p2 = plugin("qq", daily = true, radar = true)
        val p3 = plugin("kugou", daily = true, radar = false)
        val called = mutableListOf<String>()

        val gateway = object : RadioFeedGateway {
            override fun eligibility(plugin: Plugin, nowMs: Long) = AccountFeedEntryEligibility.READY
            override fun sessionRevision(plugin: Plugin) = "rev-1"
            override fun cachedDaily(plugin: Plugin, nowMs: Long): List<Song>? = null
            override fun cachedRadar(plugin: Plugin, nowMs: Long): PersonalRadarBatch? = null

            override suspend fun fetchDaily(plugin: Plugin, priority: CallPriority, nowMs: Long): List<Song> {
                synchronized(called) { called += "${plugin.id}:daily" }
                return listOf(track(plugin.id, "d1", "${plugin.id}-日推", "歌手-${plugin.id}"))
            }

            override suspend fun fetchRadar(plugin: Plugin, page: Int, priority: CallPriority): PersonalRadarBatch {
                synchronized(called) { called += "${plugin.id}:radar" }
                return PersonalRadarBatch(
                    songs = listOf(track(plugin.id, "r1", "${plugin.id}-雷达", "歌手-${plugin.id}")),
                    loadedPage = page,
                    hasMore = false,
                )
            }
        }

        val coordinator = RadioFeedCoordinator { 1_000L }
        val restricted = coordinator.collectPersonalized(
            installedPlugins = listOf(p1, p2, p3),
            gateway = gateway,
            allowedPluginIds = setOf("kugou"),
            random = Random(11),
        )
        assertEquals(setOf("kugou"), restricted.songs.map { it.pluginId }.toSet())
        assertEquals(listOf("kugou:daily"), called)

        called.clear()
        val all = coordinator.collectPersonalized(
            installedPlugins = listOf(p1, p2, p3),
            gateway = gateway,
            allowedPluginIds = emptySet(),
            random = Random(11),
        )
        assertEquals(setOf("netease", "qq", "kugou"), all.songs.map { it.pluginId }.toSet())
    }

    @Test
    fun resolveEffectiveRadioSourcesSelfHealsDisabledRemovedAndIncapablePlugins() {
        val dailyOnly = plugin("netease", daily = true, radar = false, enabled = true)
        val disabled = plugin("qq", daily = true, radar = true, enabled = false)
        val chartsOnly = Plugin(
            id = "charts",
            url = "https://example.invalid/charts.js",
            source = "",
            metadata = JSONObject().put("name", "charts").put("topLists", true).put("topDetail", true),
            variables = JSONObject(),
            enabled = true,
        )
        val searchOnly = Plugin(
            id = "search",
            url = "https://example.invalid/search.js",
            source = "",
            metadata = JSONObject().put("name", "search").put("search", true),
            variables = JSONObject(),
            enabled = true,
        )
        val installed = listOf(dailyOnly, disabled, chartsOnly, searchOnly)

        assertTrue(dailyOnly.supportsRadioSources())
        assertTrue(chartsOnly.supportsRadioSources())
        assertFalse(searchOnly.supportsRadioSources())

        assertEquals(emptySet<String>(), resolveEffectiveRadioSources(emptySet(), installed))
        assertEquals(
            setOf("netease", "charts"),
            resolveEffectiveRadioSources(setOf("netease", "qq", "charts", "search", "deleted"), installed),
        )
        // When every configured source is disabled/removed, gracefully fall back to empty (= all enabled sources).
        assertEquals(
            emptySet<String>(),
            resolveEffectiveRadioSources(setOf("qq", "deleted", "search"), installed),
        )
    }

    @Test
    fun timedOutSourceEntersFailureCooldownAndStopsStarvingHealthyPeers() = runBlocking {
        val hanging = plugin("hanging", daily = true, radar = false)
        val healthy = plugin("healthy", daily = true, radar = false)
        val callsByPlugin = mutableMapOf<String, AtomicInteger>()

        val gateway = object : RadioFeedGateway {
            override fun eligibility(plugin: Plugin, nowMs: Long) = AccountFeedEntryEligibility.READY
            override fun sessionRevision(plugin: Plugin) = "rev-1"
            override fun cachedDaily(plugin: Plugin, nowMs: Long): List<Song>? = null
            override fun cachedRadar(plugin: Plugin, nowMs: Long): PersonalRadarBatch? = null

            override suspend fun fetchDaily(plugin: Plugin, priority: CallPriority, nowMs: Long): List<Song> {
                callsByPlugin.getOrPut(plugin.id) { AtomicInteger(0) }.incrementAndGet()
                if (plugin.id == "hanging") {
                    delay(2_000L)
                }
                return listOf(track(plugin.id, "ok1", "${plugin.id}-曲目", "歌手-${plugin.id}"))
            }

            override suspend fun fetchRadar(plugin: Plugin, page: Int, priority: CallPriority): PersonalRadarBatch =
                PersonalRadarBatch(emptyList(), loadedPage = page, hasMore = false)
        }

        val coordinator = RadioFeedCoordinator { 10_000L }

        // First call: hanging source exceeds budgetMs, healthy source finishes.
        val first = coordinator.collectPersonalized(
            installedPlugins = listOf(hanging, healthy),
            gateway = gateway,
            budgetMs = 120L,
            random = Random(7),
        )
        assertTrue(first.anyFailed)
        assertEquals(listOf("healthy"), first.songs.map { it.pluginId })
        assertEquals(1, callsByPlugin["hanging"]?.get())
        assertEquals(1, callsByPlugin["healthy"]?.get())

        // Second call within cooldown: hanging source must be skipped immediately without wasting budget.
        val second = coordinator.collectPersonalized(
            installedPlugins = listOf(hanging, healthy),
            gateway = gateway,
            budgetMs = 120L,
            random = Random(7),
        )
        assertFalse("Cooling timed-out source must not fail the next call", second.anyFailed)
        assertEquals(listOf("healthy"), second.songs.map { it.pluginId })
        assertEquals("Timed-out source must remain in cooldown", 1, callsByPlugin["hanging"]?.get())
        assertEquals(2, callsByPlugin["healthy"]?.get())
    }

    @Test
    fun radarTailPaginationStopsWhenAppendPageYieldsZeroNewSongs() = runBlocking {
        val p = plugin("dupRadar", daily = false, radar = true)
        val calls = AtomicInteger(0)
        val page1Songs = (1..4).map { i -> track("dupRadar", "r$i", "雷达歌$i", "歌手$i") }

        val gateway = object : RadioFeedGateway {
            override fun eligibility(plugin: Plugin, nowMs: Long) = AccountFeedEntryEligibility.READY
            override fun sessionRevision(plugin: Plugin) = "rev-1"
            override fun cachedDaily(plugin: Plugin, nowMs: Long): List<Song>? = null
            override suspend fun fetchDaily(plugin: Plugin, priority: CallPriority, nowMs: Long): List<Song> = emptyList()
            override fun cachedRadar(plugin: Plugin, nowMs: Long): PersonalRadarBatch? = null

            override suspend fun fetchRadar(plugin: Plugin, page: Int, priority: CallPriority): PersonalRadarBatch {
                calls.incrementAndGet()
                // Broken upstream ignores page number and always returns page1Songs with hasMore=true
                return PersonalRadarBatch(songs = page1Songs, loadedPage = page, hasMore = true)
            }
        }

        val coordinator = RadioFeedCoordinator { 1_000L }

        val first = coordinator.collectPersonalized(listOf(p), gateway, priority = CallPriority.CATALOG)
        assertEquals(4, first.songs.size)
        assertEquals(1, calls.get())

        // Consume page 1; page 2 returns only duplicates -> coordinator must mark hasMore=false.
        val consumed = page1Songs.mapTo(HashSet(), Discovery::radioIdentity)
        val second = coordinator.collectPersonalized(
            installedPlugins = listOf(p),
            gateway = gateway,
            excludedIdentities = consumed,
            priority = CallPriority.BACKGROUND,
        )
        assertTrue(second.songs.isEmpty())
        assertEquals(2, calls.get())

        // Subsequent poll must NOT keep fetching duplicates endlessly.
        val third = coordinator.collectPersonalized(
            installedPlugins = listOf(p),
            gateway = gateway,
            excludedIdentities = consumed,
            priority = CallPriority.BACKGROUND,
        )
        assertTrue(third.songs.isEmpty())
        assertEquals("Duplicate append page must disable hasMore to stop infinite polling", 2, calls.get())
    }
}
