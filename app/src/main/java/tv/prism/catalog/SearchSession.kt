package tv.prism.catalog

import android.content.SharedPreferences
import android.os.SystemClock
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import tv.prism.diagnostics.RuntimeDiagnostics
import tv.prism.library.Song
import tv.prism.sources.PluginClient
import tv.prism.sources.Plugin
import tv.prism.sources.mergePagedItems
import tv.prism.sources.requestRevision
import tv.prism.library.SavedSubject
import tv.prism.library.LibraryState

internal data class SearchEntity(
    val pluginId: String,
    val sourceName: String,
    val data: JSONObject,
)

internal data class SearchResultsPage(
    val songs: List<Song> = emptyList(),
    val entities: List<SearchEntity> = emptyList(),
    val nextPages: Map<String, Int> = emptyMap(),
    val failureSummary: String = "",
)

internal sealed interface SearchUpdate {
    data class Page(val value: SearchResultsPage) : SearchUpdate
    data class Term(val value: String) : SearchUpdate
    data class Notice(val value: String) : SearchUpdate
    data class Running(val value: Boolean) : SearchUpdate
    data object Unavailable : SearchUpdate
}

private const val FAILURE_LATENCY_PENALTY_MS = 12_000L

/** Owns one screen host's search requests. Calls and updates run on the host's main scope. */
internal class SearchSession(
    private val scope: CoroutineScope,
    private val client: PluginClient,
    private val preferences: SharedPreferences,
    private val publish: (SearchUpdate) -> Unit,
) {
    private data class SourceCacheKey(
        val pluginId: String,
        val revision: String,
        val term: String,
        val type: String,
    )

    private data class CachedSourceSlice(
        val songs: List<Song> = emptyList(),
        val entities: List<SearchEntity> = emptyList(),
        val nextPage: Int? = null,
    ) {
        val size get() = songs.size + entities.size
    }

    private val sourceCache = LruCache<SourceCacheKey, CachedSourceSlice>(64)
    private val latency = runCatching {
        val saved = JSONObject(preferences.getString("latency", "{}") ?: "{}")
        saved.keys().asSequence().associateWith { saved.optLong(it) }.toMutableMap()
    }.getOrElse { mutableMapOf() }.also { saved ->
        RuntimeDiagnostics.seedLatencies(saved)
    }

    private var job: Job? = null
    val isRunning get() = job?.isActive == true
    var generation = 0
        private set

    fun cancel() {
        job?.cancel()
    }

    fun latenciesSnapshot(): Map<String, Long> = synchronized(latency) { HashMap(latency) }

    fun reloadLatencies() {
        val reloaded = runCatching {
            val saved = JSONObject(preferences.getString("latency", "{}") ?: "{}")
            saved.keys().asSequence().associateWith { saved.optLong(it) }
        }.getOrElse { emptyMap() }
        synchronized(latency) {
            latency.clear()
            latency.putAll(reloaded)
        }
        sourceCache.evictAll()
        RuntimeDiagnostics.seedLatencies(reloaded)
    }

    fun search(
        query: String,
        type: String,
        selected: List<Plugin>,
        append: Boolean,
        navigating: Boolean,
        deferSubmission: Boolean,
        initialPage: SearchResultsPage,
        onAccepted: () -> Unit,
    ) {
        val latencySnap = latenciesSnapshot()
        val sources = selected.filter { plugin ->
            (!append || plugin.id in initialPage.nextPages) && plugin.supportsSearchType(type)
        }.sortedBy { latencySnap[it.id] ?: 0L }
        val term = query.trim()
        if (!append && term.isNotEmpty() && sources.isEmpty() && tv.prism.ui.isShellvonArtistQuery(type, term)) {
            onAccepted()
            cancel()
            generation++
            publish(SearchUpdate.Page(SearchResultsPage()))
            publish(SearchUpdate.Term(term))
            publish(SearchUpdate.Running(false))
            publish(SearchUpdate.Notice("找到 1 条结果"))
            return
        }
        if (sources.isEmpty() || term.isEmpty()) {
            cancel()
            generation++
            publish(SearchUpdate.Running(false))
            publish(SearchUpdate.Page(if (append) initialPage.copy(nextPages = emptyMap()) else SearchResultsPage()))
            publish(SearchUpdate.Unavailable)
            publish(SearchUpdate.Notice("请选择插件并输入搜索内容"))
            return
        }

        onAccepted()
        cancel()
        val request = ++generation
        fun keyFor(plugin: Plugin) = SourceCacheKey(plugin.id, plugin.requestRevision(), term, type)

        var seedPage = if (append) initialPage else SearchResultsPage()
        val seedCompleted = mutableSetOf<String>()
        if (!append) {
            if (navigating) {
                for (plugin in sources) {
                    val slice = sourceCache.get(keyFor(plugin)) ?: continue
                    seedPage = seedPage.withSlice(plugin.id, slice)
                    seedCompleted.add(plugin.id)
                }
                if (seedCompleted.size == sources.size) {
                    val total = if (type == "music") seedPage.songs.size else seedPage.entities.size
                    publish(SearchUpdate.Page(seedPage))
                    publish(SearchUpdate.Notice("找到 $total 条结果"))
                    publish(SearchUpdate.Term(term))
                    publish(SearchUpdate.Running(false))
                    return
                }
            } else {
                val targetIds = sources.mapTo(HashSet()) { it.id }
                sourceCache.snapshot().keys
                    .filter { it.term == term && it.type == type && it.pluginId in targetIds }
                    .forEach(sourceCache::remove)
            }
        }

        publish(SearchUpdate.Running(true))
        job = scope.launch {
            publish(SearchUpdate.Running(true))
            var page = seedPage
            val initialCount = if (type == "music") seedPage.songs.size else seedPage.entities.size
            val failures = mutableListOf<String>()
            var repeatedPage = false
            val completed = seedCompleted.toMutableSet()
            var done = completed.size
            fun progress() = "已查询 $done/${sources.size} 个音源"
            fun count() = if (type == "music") page.songs.size else page.entities.size
            try {
                if (!append) publish(SearchUpdate.Page(page))
                publish(SearchUpdate.Notice(if (done > 0) "找到 ${count()} 条 · ${progress()}" else progress()))
                if (deferSubmission) delay(180)
                publish(SearchUpdate.Term(term))
                coroutineScope {
                    sources.filterNot { it.id in completed }.map { plugin ->
                        async {
                            if (request != generation) return@async
                            var execStarted = 0L
                            var succeeded = false
                            var hasItems = false
                            var failed = false
                            try {
                                val firstPage = if (append) initialPage.nextPages.getValue(plugin.id) else 1
                                val loaded = client.callPage(
                                    plugin = plugin,
                                    method = "search",
                                    firstPage = firstPage,
                                    itemsKey = "data",
                                    onPermitAcquired = { execStarted = SystemClock.elapsedRealtime() },
                                ) { number ->
                                    JSONArray().put(term).put(number).put(type)
                                }
                                if (request != generation) return@async
                                val response = loaded.response
                                val items = response.optJSONArray("data") ?: JSONArray()
                                val nextPage = if (response.optBoolean("isEnd", true)) null else loaded.number + 1
                                val slice = parseSlice(plugin, type, items, nextPage)
                                hasItems = slice.songs.isNotEmpty() || slice.entities.isNotEmpty()
                                val previous = if (append) page.forSource(plugin.id) else CachedSourceSlice()
                                val merged = previous.merge(slice, append)
                                if (append && hasItems && merged.size == previous.size) repeatedPage = true
                                sourceCache.put(keyFor(plugin), merged)
                                page = page.withSlice(plugin.id, merged, skip = previous.size)
                                publish(SearchUpdate.Page(page))
                                completed.add(plugin.id)
                                done++
                                publish(SearchUpdate.Notice("找到 ${count()} 条 · ${progress()}"))
                                succeeded = true
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                failed = true
                                if (request == generation) {
                                    val reason = e.message?.trim()?.takeIf { it.isNotEmpty() } ?: "未知错误"
                                    failures += "${plugin.displayName}（$reason）"
                                    done++
                                    publish(SearchUpdate.Notice(progress()))
                                }
                            } finally {
                                if (request == generation && (succeeded || failed)) {
                                    val sample = if (succeeded) {
                                        if (execStarted > 0L) (SystemClock.elapsedRealtime() - execStarted).coerceAtLeast(1L) else 1L
                                    } else {
                                        FAILURE_LATENCY_PENALTY_MS
                                    }
                                    /* Silent-empty stub plugins (`catch { return { data: [] } }`) answer in a few ms
                                       without ever yielding playable items; keep them untested unless they are slow
                                       (> 2s) or already have proven history so they never jump into Tier 1. */
                                    synchronized(latency) {
                                        if (!succeeded || hasItems || sample > tv.prism.playback.HEALTHY_SOURCE_LATENCY_CAP_MS || latency.containsKey(plugin.id)) {
                                            latency[plugin.id] = latency[plugin.id]?.let { (it * 2 + sample) / 3 } ?: sample
                                        }
                                    }
                                }
                            }
                        }
                    }.awaitAll()
                }
                if (request != generation) return@launch
                val details = failures.joinToString("、").take(300)
                page = page.copy(failureSummary = details)
                publish(SearchUpdate.Page(page))
                val timing = JSONObject().apply { latenciesSnapshot().forEach { (id, ms) -> put(id, ms) } }
                preferences.edit().putString("latency", timing.toString()).apply()
                val notice = when {
                    count() == 0 && failures.isNotEmpty() -> "搜索异常：$details"
                    append && count() == initialCount && failures.isEmpty() && repeatedPage ->
                        "暂无更多新结果（音源翻页返回重复内容）"
                    else -> "找到 ${count()} 条结果" + if (failures.isEmpty()) "" else "；搜索失败：$details"
                }
                publish(SearchUpdate.Notice(notice))
            } finally {
                if (request == generation) publish(SearchUpdate.Running(false))
            }
        }
    }

    private fun entityDedupKey(entity: SearchEntity): String {
        val rawId = entity.data.optString("id").ifBlank {
            entity.data.optString("title").ifBlank { entity.data.optString("name") }
        }
        return "${entity.pluginId}:$rawId"
    }

    private fun parseSlice(plugin: Plugin, type: String, items: JSONArray, nextPage: Int?): CachedSourceSlice {
        val entries = (0 until minOf(items.length(), 100)).mapNotNull(items::optJSONObject)
        if (type == "music") {
            return CachedSourceSlice(songs = entries.map(plugin::song), nextPage = nextPage)
        }
        val entities = entries.filter { item ->
            when (type) {
                "album" -> isAlbumShaped(item)
                "artist", "sheet", "playlist" -> !isSongShaped(item)
                else -> true
            }
        }.map { SearchEntity(plugin.id, plugin.displayName, it) }
        return CachedSourceSlice(entities = entities, nextPage = nextPage)
    }

    // The visible page remains authoritative when an older source slice has left the LRU.
    private fun SearchResultsPage.forSource(pluginId: String) = CachedSourceSlice(
        songs = songs.filter { it.pluginId == pluginId },
        entities = entities.filter { it.pluginId == pluginId },
    )

    private fun CachedSourceSlice.merge(incoming: CachedSourceSlice, append: Boolean): CachedSourceSlice {
        val next = incoming.nextPage
        return if (songs.isNotEmpty() || incoming.songs.isNotEmpty()) {
            val merged = mergePagedItems(songs, incoming.songs, append, next != null, keyOf = { it.key })
            CachedSourceSlice(songs = merged.items, nextPage = next.takeIf { merged.hasMore })
        } else {
            val merged = mergePagedItems(entities, incoming.entities, append, next != null, keyOf = ::entityDedupKey)
            CachedSourceSlice(entities = merged.items, nextPage = next.takeIf { merged.hasMore })
        }
    }

    // Only append the new suffix, preserving the arrival order across sources.
    private fun SearchResultsPage.withSlice(pluginId: String, slice: CachedSourceSlice, skip: Int = 0): SearchResultsPage {
        val next = slice.nextPage
        return copy(
            songs = if (slice.songs.size > skip) songs + slice.songs.drop(skip) else songs,
            entities = if (slice.entities.size > skip) entities + slice.entities.drop(skip) else entities,
            nextPages = if (next == null) nextPages - pluginId else nextPages + (pluginId to next),
        )
    }
}

/** Previously opened artist results retain their source-specific detail object. */
internal data class SearchSuggestion(val title: String, val keyword: String = title, val artwork: String = "",
                                     val subtitle: String = "", val badge: String = "热搜", val artist: SavedSubject? = null)

internal object SearchSuggestions {
    const val HOT_TTL_MS = 10 * 60_000L
    fun hotPrefix(signature: String, sources: Set<String>) = "${signature.hashCode()}:${sources.sorted()}"

    /** Preserve the source's HTTP(S) scheme, including images from a local network server. */
    private fun artwork(value: String): String = value.trim().toHttpUrlOrNull()
        ?.takeIf { it.username.isEmpty() && it.password.isEmpty() }?.toString().orEmpty()

    fun parse(array: JSONArray, source: String): List<SearchSuggestion> = (0 until minOf(array.length(), 32)).mapNotNull { index ->
        when (val raw = array.opt(index)) {
            is String -> raw.trim().take(120).takeIf { it.isNotEmpty() }?.let { term ->
                SearchSuggestion(term, term, "", source)
            }
            is JSONObject -> {
                val title = (raw.opt("title") as? String)?.trim()?.take(120)?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val keyword = (raw.opt("keyword") as? String)?.trim()?.take(120)?.takeIf { it.isNotEmpty() } ?: title
                val subtitle = (raw.opt("subtitle") as? String)?.trim()?.take(120).orEmpty()
                SearchSuggestion(title, keyword, artwork((raw.opt("artwork") as? String).orEmpty()),
                    listOf(subtitle, source).filter { it.isNotBlank() }.joinToString(" · "))
            }
            else -> null
        }
    }

    fun matchHot(items: List<SearchSuggestion>, query: String): List<SearchSuggestion> {
        val term = query.trim()
        if (term.isEmpty()) return items
        return items.mapNotNull { item ->
            val fields = listOf(item.title, item.keyword).distinct()
            val rank = when {
                fields.any { it.equals(term, ignoreCase = true) } -> 0
                fields.any { it.startsWith(term, ignoreCase = true) } -> 1
                fields.any { it.contains(term, ignoreCase = true) } -> 2
                fields.any { matchesSearchHistory(it, term) } -> 3
                else -> return@mapNotNull null
            }
            item to rank
        }.sortedBy { it.second }.map { it.first }
    }

    private data class RawCandidate(
        val title: String,
        val rawArtwork: String,
        val subtitle: String = "",
        val badge: String,
    )

    private data class IndexedCandidate(
        val raw: RawCandidate,
        val key: SearchTextKey,
    )

    private val indexLock = Any()
    private var indexedLibraryRef: LibraryState? = null
    private var indexedByType: MutableMap<String, List<IndexedCandidate>> = HashMap(4)

    private fun canonicalLocalType(type: String): String = when (type) {
        "artist" -> "artist"
        "album" -> "album"
        "sheet", "playlist" -> "sheet"
        else -> "music"
    }

    private fun rawCandidates(canonicalType: String, library: LibraryState): Sequence<RawCandidate> {
        val seenSongs = HashSet<String>(64)
        val songs: Sequence<Song> = (
            library.favorites.asSequence() +
                library.recent.asSequence() +
                library.playlists.asSequence().flatMap { it.songs.asSequence() }
            ).filter { seenSongs.add(it.key) }

        fun subjectCandidate(item: SavedSubject) = RawCandidate(item.title, item.artwork, badge = "收藏")

        return when (canonicalType) {
            "artist" -> library.subjects.asSequence().filter { it.kind == "artist" }.map(::subjectCandidate) +
                songs.filter { it.artist.isNotBlank() && it.artist != "未知歌手" }.map {
                    RawCandidate(Discovery.primaryArtistName(it.artist), it.data.optString("artistArtwork").ifBlank { it.artwork }, badge = "常听")
                }
            "album" -> library.subjects.asSequence().filter { it.kind == "album" }.map(::subjectCandidate) +
                songs.mapNotNull { song ->
                    song.data.optString("album").takeIf { name -> name.isNotBlank() && name != "未知专辑" }?.let { name ->
                        RawCandidate(name, song.artwork, subtitle = song.artist, badge = "曲库")
                    }
                }
            "sheet" -> library.subjects.asSequence().filter { it.kind == "sheet" }.map(::subjectCandidate) +
                library.playlists.asSequence().map {
                    RawCandidate(it.name, it.songs.firstOrNull()?.artwork.orEmpty(), subtitle = "${it.songs.size} 首", badge = "本机歌单")
                }
            else -> songs.map { RawCandidate(it.title, it.artwork, subtitle = it.artist, badge = "曲库") }
        }
    }

    private fun indexedCandidates(
        canonicalType: String,
        library: LibraryState,
        checkActive: () -> Unit,
    ): List<IndexedCandidate> {
        synchronized(indexLock) {
            if (indexedLibraryRef === library) {
                indexedByType[canonicalType]?.let { return it }
            }
        }
        val seenKeywords = HashSet<String>(256)
        val built = ArrayList<IndexedCandidate>(256)
        var step = 0
        for (candidate in rawCandidates(canonicalType, library)) {
            if ((++step and 63) == 0) checkActive()
            val norm = candidate.title.lowercase(java.util.Locale.ROOT)
            if (seenKeywords.add(norm)) {
                built.add(IndexedCandidate(candidate, buildSearchTextKey(candidate.title)))
            }
        }
        synchronized(indexLock) {
            if (indexedLibraryRef !== library) {
                indexedLibraryRef = library
                indexedByType = HashMap(4)
            }
            indexedByType[canonicalType] = built
        }
        return built
    }

    fun local(
        type: String,
        library: LibraryState,
        query: String = "",
        limit: Int = 12,
        checkActive: () -> Unit = {},
    ): List<SearchSuggestion> {
        val canonicalType = canonicalLocalType(type)
        val normalizedQuery = query.trim().lowercase(java.util.Locale.ROOT)
        if (normalizedQuery.isEmpty()) {
            val seenKeywords = HashSet<String>(limit * 2)
            return rawCandidates(canonicalType, library)
                .filter { candidate ->
                    seenKeywords.add(candidate.title.lowercase(java.util.Locale.ROOT))
                }
                .take(limit)
                .map { candidate ->
                    SearchSuggestion(
                        title = candidate.title,
                        artwork = artwork(candidate.rawArtwork),
                        subtitle = candidate.subtitle,
                        badge = candidate.badge,
                    )
                }
                .toList()
        }
        val indexed = indexedCandidates(canonicalType, library, checkActive)
        val result = ArrayList<SearchSuggestion>(limit)
        for (i in indexed.indices) {
            if ((i and 63) == 0) checkActive()
            val entry = indexed[i]
            if (entry.key.matchesNormalized(normalizedQuery)) {
                val candidate = entry.raw
                result.add(
                    SearchSuggestion(
                        title = candidate.title,
                        artwork = artwork(candidate.rawArtwork),
                        subtitle = candidate.subtitle,
                        badge = candidate.badge,
                    ),
                )
                if (result.size >= limit) break
            }
        }
        return result
    }
}

internal fun subjectTitle(item: JSONObject): String = item.optString("title").ifBlank { item.optString("name") }

/* getArtistWorks(item, page, "album") has no declared return shape, so a source that
   ignores the third argument answers with songs. Songs carry `duration` and an `album`
   name; album entities do not. Without this the album shelf could present songs — and
   opening one called getAlbumInfo with a song id, which is the "album that is actually a
   playlist" confusion. */
internal fun isSongShaped(item: JSONObject): Boolean =
    item.has("duration") || item.optString("album").isNotBlank() ||
        item.optString("songmid").isNotBlank() || item.optString("mediaMid").isNotBlank()

internal fun isAlbumShaped(item: JSONObject): Boolean = !isSongShaped(item) && subjectTitle(item).isNotBlank()
