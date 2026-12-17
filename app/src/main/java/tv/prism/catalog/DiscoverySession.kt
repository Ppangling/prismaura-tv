package tv.prism.catalog

import android.content.Context
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import androidx.compose.runtime.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import tv.prism.library.Song
import tv.prism.sources.Plugin
import tv.prism.sources.PluginWorkers
import tv.prism.sources.requestRevision
import tv.prism.DISCOVERY_FRESH_MS
import tv.prism.sources.CallPriority
import tv.prism.sources.PluginClient
import tv.prism.sources.jsonPagedItemKey
import tv.prism.sources.mergePagedItems
import kotlinx.coroutines.CoroutineScope

/** Activity-scoped recommendation and chart requests, cache and detail state. */
internal class DiscoverySession(
    private val context: Context,
    private val scope: CoroutineScope,
    private val client: () -> PluginClient,
) {
    private var tagsLoadedAt: Long? = null
    private var recommendationsLoadedAt: Long? = null
    internal val radioCoordinator = RadioFeedCoordinator()

    internal var recommendations by mutableStateOf<List<JSONObject>>(emptyList())
        private set
    internal var recommendationStatus by mutableStateOf("")
        private set
    internal var recommendationTags by mutableStateOf<List<JSONObject>>(emptyList())
        private set
    internal var recommendationPinnedCount by mutableIntStateOf(0)
        private set
    internal var recommendationTagGroups by mutableStateOf<List<Pair<String, List<JSONObject>>>>(emptyList())
        private set
    internal var recommendationTag by mutableStateOf(JSONObject().put("id", "").put("title", "推荐"))
    private var recommendationPage by mutableIntStateOf(1)
    internal var recommendationMore by mutableStateOf(false)
        private set
    internal var recommendationLoading by mutableStateOf(false)
        private set
    /* Startup subscription sync publishes new Plugin instances over and over. Effects keyed on
       the list identity restarted and blanked the rail on every write, which is the flicker. */
    private var recommendationTagsOwner = ""
    internal var recommendationContext = ""
        private set
    private var recommendationGeneration = 0
    private var lastRecommendationScope: Pair<String, String>? = null

    internal var charts by mutableStateOf<List<JSONObject>>(emptyList())
        private set
    internal var chartGroupTitles by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    internal var selectedChartGroup by mutableStateOf("")
    internal var chartStatus by mutableStateOf("")
        private set
    internal var chartPreviews by mutableStateOf<Map<String, List<Song>>>(emptyMap())
    internal var chartPreviewLoadingIds by mutableStateOf<Set<String>>(emptySet())
        private set
    internal var chartSelection by mutableStateOf<JSONObject?>(null)
        private set
    // Keep chartSelection and the original request stable for focus restoration and the next page.
    internal var chartInfo by mutableStateOf<JSONObject?>(null)
        private set
    private var chartPlugin: Plugin? = null
    private var chartPage = 0
    internal var chartMore by mutableStateOf(false)
        private set
    internal var chartDetailLoading by mutableStateOf(false)
        private set
    internal val chartHasEntry get() = chartSongs.isNotEmpty() || chartMore
    internal var chartSongs by mutableStateOf<List<Song>>(emptyList())
        private set
    internal var chartDetailStatus by mutableStateOf("")
        private set
    private var chartJob: Job? = null
    private var chartEntryRefresh: Job? = null
    private var chartGeneration = 0
    internal var chartLoading by mutableStateOf(false)
        private set

    suspend fun prepareTags(plugin: Plugin?) {
        if (plugin == null || recommendationTagsOwner != plugin.requestRevision()) {
            recommendationTags = emptyList()
            recommendationPinnedCount = 0
            recommendationTagGroups = emptyList()
            recommendationTagsOwner = plugin?.requestRevision().orEmpty()
            tagsLoadedAt = null
            recommendationTag = defaultTag()
        }
        if (plugin != null && !fresh(tagsLoadedAt)) loadRecommendationTags(plugin)
    }

    suspend fun refreshRecommendations(plugin: Plugin?) {
        if (plugin == null) {
            ++recommendationGeneration
            recommendationLoading = false
            recommendations = emptyList()
            recommendationContext = ""
            recommendationStatus = "添加支持推荐歌单的音源后显示"
            recommendationMore = false
            return
        }
        val nextContext = "${plugin.requestRevision()}|${recommendationTag.optString("id")}"
        val reset = nextContext != recommendationContext
        if (!reset && fresh(recommendationsLoadedAt)) return
        if (reset) recommendationsLoadedAt = null
        recommendationContext = nextContext
        loadRecommendations(plugin, reset = reset)
    }

    private fun fresh(loadedAt: Long?): Boolean = loadedAt != null &&
        android.os.SystemClock.elapsedRealtime() - loadedAt < DISCOVERY_FRESH_MS

    private fun defaultTag() = JSONObject().put("id", "").put("title", "推荐")

    suspend fun changeChartSource(plugin: Plugin?) {
        ++chartGeneration
        chartEntryRefresh?.cancel()
        closeChart()
        invalidateChartCache()
        chartLoading = false
        if (plugin == null) chartStatus = "暂无提供榜单的音源，可在设置中添加"
        else loadCharts(plugin, force = false)
    }

    fun invalidateChartCache() {
        chartFreshUntil = 0L
        charts = emptyList()
        chartGroupTitles = emptyMap()
        selectedChartGroup = ""
        chartPreviews = emptyMap()
        chartPreviewLoadingIds = emptySet()
    }

    internal fun visibleCharts(): List<JSONObject> =
        Discovery.visibleCharts(charts, chartGroupTitles, selectedChartGroup)

    fun refreshChartsOnEntry(plugin: Plugin?) {
        if (plugin != null && !chartLoading && chartEntryRefresh?.isActive != true) {
            chartEntryRefresh = scope.launch { loadCharts(plugin, force = false) }
        }
    }

    fun closeChart() {
        chartJob?.cancel()
        chartJob = null
        chartPlugin = null
        chartSelection = null
        chartInfo = null
        chartSongs = emptyList()
        chartMore = false
        chartDetailLoading = false
        chartPage = 0
    }

    suspend fun loadChartPreviews(plugin: Plugin) {
        val generation = chartGeneration
        // loadCharts already fetches the first chart for Home / Discover root.
        val homeId = charts.firstOrNull()?.optString("id")
        val pending = visibleCharts().take(4).filter {
            val id = it.optString("id")
            id.isNotBlank() && id != homeId && chartPreviews[id].isNullOrEmpty() &&
                !Discovery.hasInlineChartPreview(it)
        }
        if (pending.isEmpty()) return
        val pendingIds = pending.mapTo(mutableSetOf()) { it.optString("id") }
        chartPreviewLoadingIds = chartPreviewLoadingIds + pendingIds
        // Adaptive bounded parallelism (1 on 2-worker TVs, up to 2 on 3–4 worker devices).
        // Already-dispatched previews finish under NonCancellable and populate chartPreviews
        // without triggering PluginService.loadSandbox reloads when leaving the screen.
        val maxConcurrency = PluginWorkers.backgroundConcurrency(context).coerceAtMost(pending.size)
        val nextIndex = AtomicInteger(0)
        try {
            val callerContext = currentCoroutineContext()
            coroutineScope {
                repeat(maxConcurrency) {
                    launch {
                        while (callerContext.isActive && generation == chartGeneration) {
                            val chart = pending.getOrNull(nextIndex.getAndIncrement()) ?: break
                            val id = chart.optString("id")
                            try {
                                val songs = withContext(NonCancellable) {
                                    try {
                                        fetchChart(
                                            plugin,
                                            chart,
                                            priority = CallPriority.BACKGROUND,
                                            timeoutMs = 8_000L,
                                        )
                                    } catch (_: Exception) {
                                        emptyList()
                                    }
                                }
                                if (generation == chartGeneration && songs.isNotEmpty()) {
                                    chartPreviews = chartPreviews + (id to songs)
                                }
                            } finally {
                                if (generation == chartGeneration) {
                                    chartPreviewLoadingIds = chartPreviewLoadingIds - id
                                }
                            }
                        }
                    }
                }
            }
        } finally {
            if (generation == chartGeneration) {
                chartPreviewLoadingIds = chartPreviewLoadingIds - pendingIds
            }
        }
    }

    internal suspend fun loadRecommendations(plugin: Plugin, tag: JSONObject = recommendationTag, append: Boolean = false, reset: Boolean = false) {
        if (!plugin.capabilities.recommendations) return
        if (append && (recommendationLoading || !recommendationMore)) return
        recommendationLoading = true
        val generation = ++recommendationGeneration
        val targetScope = plugin.id to tag.optString("id")
        if (reset && !append && lastRecommendationScope != targetScope) {
            recommendations = emptyList()
            recommendationPage = 1
            recommendationMore = false
        }
        if (recommendations.isEmpty()) recommendationStatus = "正在加载推荐歌单…"
        try {
            val nextPage = if (append) recommendationPage + 1 else 1
            val loaded = client().callPage(plugin, "getRecommendSheetsByTag", nextPage, "data") { page ->
                JSONArray().put(tag).put(page)
            }
            if (generation != recommendationGeneration) return
            val result = loaded.response
            val data = result.optJSONArray("data") ?: JSONArray()
            val items = (0 until minOf(data.length(), 100)).mapNotNull { data.optJSONObject(it) }
            val merged = mergePagedItems(
                existing = recommendations,
                incoming = items,
                append = append,
                upstreamHasMore = !result.optBoolean("isEnd", true),
                keyOf = { jsonPagedItemKey(it) },
            )
            recommendations = merged.items
            lastRecommendationScope = targetScope
            recommendationPage = loaded.number
            if (!append) recommendationsLoadedAt = android.os.SystemClock.elapsedRealtime()
            recommendationMore = merged.hasMore
            recommendationStatus = when {
                recommendations.isNotEmpty() -> ""
                recommendationMore -> "本页暂无歌单，可继续加载"
                else -> "该音源暂无推荐歌单"
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) {
            if (generation != recommendationGeneration) return
            val unsupported = e.message?.let {
                it.contains("不支持 getRecommendSheetsByTag") || it.contains("不支持 getRecommendPlaylistsByTag")
            } == true
            recommendationStatus = if (unsupported)
                "该音源暂不支持推荐歌单" else "推荐歌单加载失败：${e.message ?: "未知错误"}"
        } finally { if (generation == recommendationGeneration) recommendationLoading = false }
    }

    internal suspend fun loadRecommendationTags(plugin: Plugin) {
        if (!plugin.capabilities.has("recommendTags")) {
            recommendationTags = emptyList()
            recommendationPinnedCount = 0
            recommendationTagGroups = emptyList()
            return
        }
        try {
            val result = client().call(plugin.source, plugin.variables, "getRecommendSheetTags", JSONArray(), plugin.id) as? JSONObject ?: return
            fun collectValid(array: JSONArray?, dest: MutableList<JSONObject>) {
                if (array == null) return
                for (i in 0 until minOf(array.length(), 100)) {
                    val tag = array.optJSONObject(i) ?: continue
                    val title = tag.optString("title").trim()
                    if (tag.optString("id").isNotBlank() && title.isNotBlank() && title != "推荐") {
                        dest.add(tag)
                    }
                }
            }
            val rawPinned = mutableListOf<JSONObject>()
            collectValid(result.optJSONArray("pinned"), rawPinned)
            val seenIds = HashSet<String>()
            val seenTitles = HashSet<String>()
            val validPinned = rawPinned.filter { tag ->
                val id = tag.optString("id")
                val title = tag.optString("title").trim()
                Discovery.acceptDistinctCategoryTag(id, title, seenIds, seenTitles)
            }.take(100)
            val validData = mutableListOf<JSONObject>()
            val parsedGroups = mutableListOf<Pair<String, List<JSONObject>>>()
            val groups = result.optJSONArray("data") ?: JSONArray()
            val maxDataTags = (100 - validPinned.size).coerceAtLeast(0)
            for (i in 0 until minOf(groups.length(), 30)) {
                if (validData.size >= maxDataTags) break
                val groupObj = groups.optJSONObject(i) ?: continue
                val groupTitle = groupObj.optString("title").trim()
                val rawGroup = mutableListOf<JSONObject>()
                collectValid(groupObj.optJSONArray("data"), rawGroup)
                val remaining = maxDataTags - validData.size
                val groupValid = rawGroup.filter { tag ->
                    val id = tag.optString("id")
                    val title = tag.optString("title").trim()
                    Discovery.acceptDistinctCategoryTag(id, title, seenIds, seenTitles)
                }.take(remaining)
                if (groupValid.isNotEmpty()) {
                    validData.addAll(groupValid)
                    parsedGroups.add(groupTitle to groupValid)
                }
            }
            if (recommendationTagsOwner != plugin.requestRevision()) return
            tagsLoadedAt = android.os.SystemClock.elapsedRealtime()
            recommendationPinnedCount = validPinned.size
            recommendationTags = validPinned + validData
            recommendationTagGroups = parsedGroups
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { /* Tags are optional in MusicFree. */ }
    }


    private var chartFreshUntil = 0L
    internal var chartOwner = ""
        private set

    internal suspend fun loadCharts(plugin: Plugin, force: Boolean = true) {
        val owner = "${plugin.id}:${plugin.source.hashCode()}:${plugin.variables.toString().hashCode()}"
        if (!force && chartOwner == owner &&
            (chartLoading || System.currentTimeMillis() < chartFreshUntil)
        ) return
        chartOwner = owner
        chartFreshUntil = 0L
        val generation = ++chartGeneration
        chartLoading = true
        chartPreviewLoadingIds = emptySet()
        try {
            val cache = context.getSharedPreferences("discovery", Context.MODE_PRIVATE)
            val saved = if (charts.isEmpty()) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                runCatching {
                    val raw = cache.getString("charts", "").orEmpty()
                    if (raw.isEmpty()) null else JSONObject(raw).takeIf { it.optString("owner") == owner }
                }.getOrNull()?.let { root ->
                    val list = root.optJSONArray("items") ?: JSONArray()
                    val parsedCharts = (0 until list.length()).mapNotNull { list.optJSONObject(it) }
                    val rawGroups = root.optJSONObject("groups") ?: JSONObject()
                    val parsedGroups = rawGroups.keys().asSequence().associateWith { rawGroups.optString(it) }
                        .filterValues { it.isNotBlank() }
                    val previews = root.optJSONObject("previews") ?: JSONObject()
                    val parsedPreviews = previews.keys().asSequence().associateWith { id ->
                        val songs = previews.optJSONArray(id) ?: JSONArray()
                        (0 until songs.length()).mapNotNull { songs.optJSONObject(it)?.let(plugin::song) }
                    }
                    listOf(root.optLong("at"), parsedCharts, parsedPreviews, parsedGroups)
                }
            } else null
            saved?.let { tuple ->
                val savedAt = tuple[0] as Long
                @Suppress("UNCHECKED_CAST")
                val parsedCharts = tuple[1] as List<JSONObject>
                @Suppress("UNCHECKED_CAST")
                val parsedPreviews = tuple[2] as Map<String, List<Song>>
                @Suppress("UNCHECKED_CAST")
                val parsedGroups = tuple[3] as Map<String, String>
                if (generation != chartGeneration) return
                charts = parsedCharts
                chartGroupTitles = parsedGroups
                chartPreviews = parsedPreviews
                val age = System.currentTimeMillis() - savedAt
                if (!force && age in 0 until DISCOVERY_FRESH_MS && (charts.isNotEmpty() && chartPreviews[charts.first().optString("id")].orEmpty().isNotEmpty())) {
                    chartFreshUntil = savedAt + DISCOVERY_FRESH_MS
                    return
                }
            }
            if (!plugin.capabilities.charts) {
                chartStatus = "该音源暂不支持榜单，可在设置中选择其它音源"
                return
            }
            chartStatus = "正在加载榜单…"
            val chartPriority = if (force || charts.isEmpty()) CallPriority.CATALOG else CallPriority.BACKGROUND
            val groups = client().call(plugin.source, plugin.variables, "getTopLists", JSONArray(), plugin.id, priority = chartPriority) as? JSONArray ?: error("音源未返回榜单")
            if (generation != chartGeneration) return
            val flattened = Discovery.flattenDistinctCharts(
                groups = groups,
                dedupeTitleAcrossGroups = plugin.platform != tv.prism.sources.MusicPlatform.AGGREGATE,
            )
            charts = flattened.charts
            chartGroupTitles = flattened.groupTitles
            chartStatus = if (charts.isEmpty()) "该音源暂无榜单" else ""
            val ids = charts.map { it.optString("id") }.toSet()
            chartPreviews = chartPreviews.filterKeys { it in ids }
            // The home card needs one preview; fetch the rest when AllChartsView is opened.
            for (chart in charts.take(1)) {
                val songs = try { fetchChart(plugin, chart, priority = chartPriority, timeoutMs = 8_000L) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { emptyList() }
                if (generation != chartGeneration) return
                if (songs.isNotEmpty()) chartPreviews = chartPreviews + (chart.optString("id") to songs)
            }
            val chartsCopy = charts.take(60)
            val groupsCopy = chartGroupTitles.toMap()
            val previewsCopy = chartPreviews.entries.take(3).map { (id, songs) -> id to songs.take(10).map { it.data } }
            val savedAt = System.currentTimeMillis()
            chartFreshUntil = savedAt + DISCOVERY_FRESH_MS
            val snapshot = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                val previews = JSONObject().apply {
                    previewsCopy.forEach { (id, items) -> put(id, JSONArray(items)) }
                }
                val groupsObj = JSONObject().apply {
                    groupsCopy.forEach { (key, title) -> put(key, title) }
                }
                JSONObject().put("owner", owner).put("at", savedAt)
                    .put("items", JSONArray(chartsCopy))
                    .put("groups", groupsObj)
                    .put("previews", previews)
                    .toString()
            }
            if (snapshot.length < 512_000) cache.edit().putString("charts", snapshot).apply()
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { if (generation == chartGeneration) chartStatus = "榜单加载失败，请稍后重试：${e.message ?: "未知错误"}" }
        finally { if (generation == chartGeneration) chartLoading = false }
    }

    private fun chartTracks(plugin: Plugin, result: JSONObject): List<Song> {
        val items = result.optJSONArray("musicList") ?: return emptyList()
        return (0 until minOf(items.length(), 5000)).mapNotNull { items.optJSONObject(it)?.let(plugin::song) }
    }

    /** Preview and radio requests deliberately read just the first page. */
    internal suspend fun fetchChart(
        plugin: Plugin,
        chart: JSONObject,
        priority: CallPriority = CallPriority.CATALOG,
        timeoutMs: Long = 35_000L,
    ): List<Song> {
        val result = client().call(
            plugin.source, plugin.variables, "getTopListDetail", JSONArray().put(chart).put(1),
            plugin.id, timeoutMs = timeoutMs, priority = priority,
        ) as? JSONObject ?: error("音源未返回榜单详情")
        return chartTracks(plugin, result)
    }

    internal fun openChart(plugin: Plugin, chart: JSONObject) {
        closeChart()
        chartPlugin = plugin
        chartSelection = chart
        chartSongs = chartPreviews[chart.optString("id")] ?: emptyList()
        loadChartPage()
    }

    internal fun loadChartPage() {
        val plugin = chartPlugin ?: return
        val chart = chartSelection ?: return
        if (chartDetailLoading || (chartPage > 0 && !chartMore)) return
        val nextPage = chartPage + 1
        chartDetailLoading = true
        chartDetailStatus = if (chartSongs.isEmpty()) "正在加载榜单…" else ""
        chartJob = scope.launch {
            try {
                val loaded = client().callPage(plugin, "getTopListDetail", nextPage, "musicList") { page ->
                    JSONArray().put(chart).put(page)
                }
                currentCoroutineContext().ensureActive()
                val result = loaded.response
                if (result.has("topListItem")) {
                    chartInfo = mergeBrowseDetailMetadata("chart", chartInfo ?: chart, result)
                }
                val songs = chartTracks(plugin, result)
                val merged = mergePagedItems(
                    existing = chartSongs,
                    incoming = songs,
                    append = nextPage > 1,
                    upstreamHasMore = !result.optBoolean("isEnd", true),
                    keyOf = { it.key },
                )
                chartSongs = merged.items
                if (nextPage == 1 && merged.items.isNotEmpty()) {
                    chartPreviews = chartPreviews + (chart.optString("id") to merged.items)
                }
                chartPage = loaded.number
                chartMore = merged.hasMore
                chartDetailStatus = when {
                    chartSongs.isNotEmpty() -> ""
                    chartMore -> "本页暂无歌曲，可继续加载"
                    else -> "榜单没有歌曲"
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                chartMore = true
                chartDetailStatus = "加载榜单失败：${e.message}"
            } finally {
                if (isActive) chartDetailLoading = false
            }
        }
    }
}
