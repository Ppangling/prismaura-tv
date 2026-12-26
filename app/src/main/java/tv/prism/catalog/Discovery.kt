package tv.prism.catalog

import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import kotlin.random.Random
import java.util.Locale
import tv.prism.sources.Plugin
import tv.prism.library.LibraryState
import tv.prism.library.Song

/** Host-recognised interfaces, independent of network health and account privileges. */
data class PluginCapabilities(private val metadata: JSONObject) {
    fun has(name: String) = metadata.optBoolean(name)
    val recommendations get() = has("recommendSheets") && has("sheetInfo")
    val charts get() = has("topLists") && has("topDetail")
    val artist get() = has("artistWorks")
    val userPlaylists get() = has("userPlaylists") && has("sheetInfo")
    val dailyRecommend get() = has("dailyRecommend")
    val personalRadar get() = has("personalRadar")
    val hasAccountFeeds get() = userPlaylists || dailyRecommend || personalRadar
    val labels get() = buildList {
        if (has("search")) add("搜索")
        if (recommendations) add("推荐歌单")
        if (charts) add("榜单")
        if (artist) add("歌手详情")
        if (has("albumInfo")) add("专辑详情")
        if (has("sheetInfo")) add("歌单详情")
        if (has("lyric")) add("歌词")
        if (has("mvSource")) add("MV")
        if (has("importSheet")) add("歌单导入")
        if (has("importItem")) add("单曲导入")
        if (has("loginQr")) add("扫码登录")
        if (has("renewLogin")) add("登录续期")
        if (has("hotSearch")) add("热搜")
        if (userPlaylists) add("账号歌单")
        if (dailyRecommend) add("每日推荐")
        if (personalRadar) add("私人雷达")
    }
    fun importHints(): List<String> {
        val hints = metadata.optJSONObject("hints") ?: return emptyList()
        fun linesOf(key: String): List<String> {
            val array = hints.optJSONArray(key) ?: return emptyList()
            return (0 until array.length()).mapNotNull { i ->
                (array.opt(i) as? String)?.trim()?.takeIf { it.isNotEmpty() }
            }
        }
        val playlistLines = linesOf("importPlaylist").ifEmpty { linesOf("importMusicSheet") }
        return (playlistLines + linesOf("importMusicItem")).distinct()
    }
}

internal object Discovery {
    fun select(plugins: List<Plugin>, preferred: String, supports: (PluginCapabilities) -> Boolean): Plugin? =
        plugins.filter { it.enabled && supports(it.capabilities) }.let { eligible ->
            eligible.firstOrNull { it.id == preferred } ?: eligible.firstOrNull()
        }

    fun localSongs(library: LibraryState, plugins: List<Plugin>): List<Song> {
        val active = plugins.filter { it.enabled }.map { it.id }.toSet()
        return (library.favorites + library.recent + library.playlists.flatMap { it.songs })
            .filter { it.pluginId in active || (it.pluginId == "local" && it.displayData.optBoolean("persisted")) }
            .distinctBy { it.key }
    }

    private val MULTI_ARTIST_SPLIT_RE = Regex("\\s*(?:[,，、/&;；]|\\bfeat\\.?\\b|\\bft\\.?\\b)\\s*", RegexOption.IGNORE_CASE)

    internal fun primaryArtistName(rawArtist: String): String {
        val trimmed = rawArtist.trim()
        if (trimmed.isEmpty()) return ""
        val first = MULTI_ARTIST_SPLIT_RE.split(trimmed).firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        return first.ifEmpty { trimmed }
    }

    internal fun primaryArtistSeedSong(song: Song): Song {
        if (song.artistId.isNotBlank()) return song
        val primary = primaryArtistName(song.artist)
        if (primary.isEmpty() || primary == song.artist) return song
        val copy = JSONObject(song.displayData.toString()).put("artist", primary)
            .put("title", song.title).put("artwork", song.artwork).put("artistArtwork", song.artistArtwork)
        return Song(song.pluginId, copy)
    }

    fun artists(library: LibraryState, plugins: List<Plugin>): List<Song> {
        val capable = plugins.filter { it.enabled && it.capabilities.artist }.associateBy { it.id }
        return localSongs(library, plugins).asSequence().mapNotNull { song ->
            val plugin = capable[song.pluginId] ?: return@mapNotNull null
            if (song.artist == "未知歌手" || song.artist.isBlank()) return@mapNotNull null
            val hasDirectId = song.artistId.isNotBlank()
            if (!hasDirectId && !(plugin.capabilities.has("search") && plugin.supportsSearchType("artist"))) {
                return@mapNotNull null
            }
            val cleaned = primaryArtistSeedSong(song)
            if (cleaned.artist.isBlank() || cleaned.artist == "未知歌手") null else cleaned
        }.distinctBy {
            "${it.pluginId}:${it.artistId.ifBlank { it.artist.lowercase(Locale.ROOT) }}"
        }.take(12).toList()
    }

    private val UNKNOWN_RADIO_TITLES = setOf("未知歌曲", "unknown", "untitled")
    private val UNKNOWN_RADIO_ARTISTS = setOf("未知歌手", "unknown", "unknownartist", "variousartists", "群星")
    private val RADIO_VERSION_MARKERS = listOf(
        "live" to Regex("\\blive\\b|演唱会|现场"),
        "inst" to Regex("\\binstrumental\\b|\\bkaraoke\\b|伴奏|纯音乐"),
        "remix" to Regex("\\bremix\\b|\\bdj\\b|混音"),
        "acoustic" to Regex("\\bacoustic\\b|\\bunplugged\\b|不插电"),
    )
    private val RADIO_DECORATIVE_BRACKET_RE = Regex(
        "[\\(（\\[【]([^\\)）\\]】]*(?:原唱|主题曲|插曲|片尾曲|片头曲|推广曲|宣传曲|概念曲|\\bost\\b|soundtrack|" +
            "re[-\\s]?master(?:ed)?|重制|explicit|clean|official|audio|video|\\bmv\\b|\\bhd\\b|\\bsq\\b|\\bhq\\b|" +
            "hi-?res|flac|无损|完整版|正式版|录音室版|studio|version|\\bver\\.?\\b|\\bfeat\\.?\\b|\\bft\\.?\\b|" +
            "\\blive\\b|演唱会|现场|\\binstrumental\\b|\\bkaraoke\\b|伴奏|纯音乐|\\bremix\\b|\\bdj\\b|混音|" +
            "\\bacoustic\\b|\\bunplugged\\b|不插电)[^\\)）\\]】]*)[\\)）\\]】]",
    )
    private val RADIO_TRAILING_DASH_RE = Regex(
        "\\s+[-—–]\\s+.*(?:re[-\\s]?master(?:ed)?|重制|explicit|clean|album\\s+version|single\\s+version|" +
            "radio\\s+edit|\\bost\\b|soundtrack|\\blive\\b|演唱会|现场|伴奏|\\binstrumental\\b|\\bremix\\b).*$",
    )
    private val RADIO_ARTIST_SPLIT_RE = Regex(
        "\\s*(?:/|、|,|，|;|；|&|\\+|×|\\bfeat\\.?\\b|\\bft\\.?\\b|\\bwith\\b)\\s*",
    )
    private val RADIO_PAREN_RE = Regex("[\\(（\\[【]([^\\)）\\]】]+)[\\)）\\]】]")

    private fun isCjkIdeograph(ch: Char): Boolean {
        val block = Character.UnicodeBlock.of(ch)
        return block === Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
            block === Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A ||
            block === Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_B ||
            block === Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS
    }

    internal fun radioCoreTitle(rawTitle: String): String {
        val normalized = Normalizer.normalize(rawTitle, Normalizer.Form.NFKC).trim().lowercase(Locale.ROOT)
        if (normalized.isBlank()) return ""
        val rawLetters = normalized.filter { it.isLetterOrDigit() }
        if (rawLetters.isBlank() || rawLetters in UNKNOWN_RADIO_TITLES) return ""
        val versions = RADIO_VERSION_MARKERS.mapNotNull { (tag, re) ->
            tag.takeIf { re.containsMatchIn(normalized) }
        }
        val withoutBrackets = normalized.replace(RADIO_DECORATIVE_BRACKET_RE, " ").trim()
        val withoutDash = withoutBrackets.replace(RADIO_TRAILING_DASH_RE, "").trim()
        val coreLetters = withoutDash.filter { it.isLetterOrDigit() }.ifBlank { rawLetters }
        return if (versions.isEmpty()) coreLetters else "$coreLetters#${versions.joinToString("+")}"
    }

    internal fun radioArtistProfile(rawArtist: String): Pair<String, Set<String>> {
        val normalized = Normalizer.normalize(rawArtist, Normalizer.Form.NFKC).trim().lowercase(Locale.ROOT)
        if (normalized.isBlank()) return "" to emptySet()
        val wholeClean = normalized.filter { it.isLetterOrDigit() }
        if (wholeClean.isBlank() || wholeClean in UNKNOWN_RADIO_ARTISTS) return "" to emptySet()

        val primaryTokens = mutableListOf<String>()
        val allTokens = linkedSetOf<String>()
        for (segment in normalized.split(RADIO_ARTIST_SPLIT_RE)) {
            if (segment.isBlank()) continue
            for (match in RADIO_PAREN_RE.findAll(segment)) {
                val alias = match.groupValues[1].filter { it.isLetterOrDigit() }
                if (alias.isNotBlank() && alias !in UNKNOWN_RADIO_ARTISTS) allTokens += alias
            }
            val base = segment.replace(RADIO_PAREN_RE, " ").filter { it.isLetterOrDigit() }
            if (base.isBlank() || base in UNKNOWN_RADIO_ARTISTS) continue
            allTokens += base
            val cjkOnly = base.filter(::isCjkIdeograph)
            val hasAscii = base.any { it in 'a'..'z' }
            val canonical = if (hasAscii && cjkOnly.length >= 2) {
                allTokens += cjkOnly
                cjkOnly
            } else {
                base
            }
            primaryTokens += canonical
        }
        if (primaryTokens.isEmpty()) {
            if (allTokens.isEmpty()) return "" to emptySet()
            primaryTokens += allTokens.first()
        }
        val canonicalKey = primaryTokens.distinct().sorted().joinToString("|")
        return canonicalKey to allTokens
    }

    internal fun artistsOverlap(a: String, b: String): Boolean {
        val artistsA = radioArtistProfile(a).second
        val artistsB = radioArtistProfile(b).second
        return artistsA.isNotEmpty() && artistsB.isNotEmpty() && artistsA.any { it in artistsB }
    }

    internal fun candidateArtistText(item: JSONObject): String {
        val direct = item.optString("artist").trim()
        if (direct.isNotBlank()) return direct
        val singer = item.optString("singer").trim()
        if (singer.isNotBlank()) return singer
        val arr = item.optJSONArray("artists") ?: return ""
        return (0 until arr.length()).mapNotNull { i ->
            when (val entry = arr.opt(i)) {
                is String -> entry.trim().takeIf { it.isNotBlank() }
                is JSONObject -> entry.optString("name").ifBlank { entry.optString("title") }.trim().takeIf { it.isNotBlank() }
                else -> null
            }
        }.joinToString(" / ")
    }

    /**
     * Picks an unambiguous subject candidate for direct navigation (artist or album).
     * For albums, verifies artist identity (aliases & collaborations via [artistsOverlap]) so
     * same-name albums by another artist never open silently; returns null when ambiguous so
     * callers present the search candidate list instead.
     */
    internal fun selectMatchingSubjectCandidate(
        kind: String,
        wantedName: String,
        songArtist: String,
        candidates: List<JSONObject>,
        titleOf: (JSONObject) -> String,
        normalize: (String) -> String,
    ): JSONObject? {
        val wanted = normalize(wantedName)
        if (wanted.isBlank() || candidates.isEmpty()) return null
        val exact = candidates.filter { normalize(titleOf(it)) == wanted }
        if (kind != "album") return exact.firstOrNull()

        val cleanArtist = songArtist.trim().takeUnless { it.isBlank() || it == "未知歌手" }.orEmpty()
        if (cleanArtist.isBlank()) {
            return exact.singleOrNull()
        }

        val exactArtistMatch = exact.filter { cand ->
            val candArtist = candidateArtistText(cand)
            candArtist.isNotBlank() && artistsOverlap(cleanArtist, candArtist)
        }
        if (exactArtistMatch.isNotEmpty()) return exactArtistMatch.first()

        // If exact-title albums exist with conflicting artists, never pick any of them.
        val hasConflictingArtist = exact.any { cand ->
            val candArtist = candidateArtistText(cand)
            candArtist.isNotBlank() && !artistsOverlap(cleanArtist, candArtist)
        }
        if (hasConflictingArtist) return null

        // Only auto-open an artist-less exact match if it is the sole exact candidate.
        if (exact.size == 1 && candidateArtistText(exact.first()).isBlank()) {
            return exact.first()
        }

        // Partial title match is only allowed when the artist explicitly matches.
        val partialArtistMatch = candidates.filter { cand ->
            val title = normalize(titleOf(cand))
            val candArtist = candidateArtistText(cand)
            title.isNotBlank() &&
                (title.contains(wanted) || wanted.contains(title)) &&
                candArtist.isNotBlank() &&
                artistsOverlap(cleanArtist, candArtist)
        }
        return partialArtistMatch.firstOrNull()
    }

    internal fun sameRadioRecording(a: Song, b: Song): Boolean {
        val idA = radioIdentity(a)
        val idB = radioIdentity(b)
        if (idA == idB) return true
        val titleA = radioCoreTitle(a.title)
        if (titleA.isBlank() || titleA != radioCoreTitle(b.title)) return false
        val artistsA = radioArtistProfile(a.artist).second
        val artistsB = radioArtistProfile(b.artist).second
        return artistsA.isNotEmpty() && artistsB.isNotEmpty() && artistsA.any { it in artistsB }
    }

    private fun sharesRadioArtist(a: Song, b: Song): Boolean {
        val artistsA = radioArtistProfile(a.artist).second
        val artistsB = radioArtistProfile(b.artist).second
        return artistsA.isNotEmpty() && artistsB.isNotEmpty() && artistsA.any { it in artistsB }
    }

    private class RadioTrackRegistry(initialIdentities: Collection<String> = emptyList()) {
        private val identities = HashSet<String>(initialIdentities)
        private val artistSetsByTitle = HashMap<String, MutableList<Set<String>>>()

        fun matches(song: Song, identity: String = radioIdentity(song)): Boolean {
            if (identity in identities) return true
            val title = radioCoreTitle(song.title)
            if (title.isBlank()) return false
            val artists = radioArtistProfile(song.artist).second
            if (artists.isEmpty()) return false
            val existing = artistSetsByTitle[title] ?: return false
            return existing.any { seen -> artists.any { it in seen } }
        }

        fun add(song: Song, identity: String = radioIdentity(song)): Boolean {
            if (matches(song, identity)) return false
            identities += identity
            val title = radioCoreTitle(song.title)
            val artists = radioArtistProfile(song.artist).second
            if (title.isNotBlank() && artists.isNotEmpty()) {
                artistSetsByTitle.getOrPut(title) { mutableListOf() }.add(artists)
            }
            return true
        }
    }

    /** Avoid the same recording across sources when a usable title and artist are available. */
    fun radioIdentity(song: Song): String {
        val coreTitle = radioCoreTitle(song.title)
        val (canonicalArtist, _) = radioArtistProfile(song.artist)
        return if (coreTitle.isNotBlank() && canonicalArtist.isNotBlank()) {
            "track:$coreTitle:$canonicalArtist"
        } else {
            song.key
        }
    }

    /** Prefer unheard candidates, then the least recently played; never duplicate the excluded window. */
    fun radio(
        local: List<Song>,
        candidates: List<Song>,
        random: Random = Random.Default,
        recent: List<String> = emptyList(),
        excluded: Set<String> = emptySet(),
        limit: Int = 60,
        excludedSongs: List<Song> = emptyList(),
        preserveCandidateOrder: Boolean = false,
    ): List<Song> {
        if (limit <= 0) return emptyList()
        val excludedRegistry = RadioTrackRegistry(excluded).also { reg ->
            excludedSongs.forEach { reg.add(it) }
        }
        val knownRegistry = RadioTrackRegistry()
        val uniqueLocal = buildList {
            for (song in local) {
                if (knownRegistry.add(song)) add(song)
            }
        }
        val familiar = uniqueLocal
            .filterNot { excludedRegistry.matches(it) }
            .shuffled(random)

        val freshDeduplicated = buildList {
            val freshRegistry = RadioTrackRegistry()
            for (song in candidates) {
                val id = radioIdentity(song)
                if (knownRegistry.matches(song, id) || excludedRegistry.matches(song, id)) continue
                if (freshRegistry.add(song, id)) add(song)
            }
        }
        val fresh = if (preserveCandidateOrder) freshDeduplicated else freshDeduplicated.shuffled(random)

        val history = recent.withIndex().associate { it.value to it.index }
        val slots = ArrayList<Pair<Song, Boolean>>(limit.coerceAtMost(familiar.size + fresh.size))
        fun mix(a: List<Song>, b: List<Song>) {
            var i = 0
            var j = 0
            while (slots.size < limit && (i < a.size || j < b.size)) {
                repeat(2) { if (i < a.size && slots.size < limit) slots += a[i++] to true }
                if (j < b.size && slots.size < limit) slots += b[j++] to false
            }
        }
        mix(
            familiar.filterNot { radioIdentity(it) in history },
            fresh.filterNot { radioIdentity(it) in history },
        )
        mix(
            familiar.filter { radioIdentity(it) in history }.sortedBy { history[radioIdentity(it)] },
            fresh.filter { radioIdentity(it) in history }.sortedBy { history[radioIdentity(it)] },
        )
        // Best-effort adjacent same-artist spacing within identical familiar/fresh roles (preserves 2:1 cadence).
        for (k in 1 until slots.size) {
            if (!sharesRadioArtist(slots[k - 1].first, slots[k].first)) continue
            val role = slots[k].second
            val maxLookahead = minOf(slots.lastIndex, k + 8)
            for (m in (k + 1)..maxLookahead) {
                if (slots[m].second != role) continue
                if (sharesRadioArtist(slots[k - 1].first, slots[m].first)) continue
                if (sharesRadioArtist(slots[m - 1].first, slots[k].first)) continue
                if (m < slots.lastIndex && sharesRadioArtist(slots[k].first, slots[m + 1].first)) continue
                val tmp = slots[k]
                slots[k] = slots[m]
                slots[m] = tmp
                break
            }
        }
        return slots.map { it.first }
    }

    const val QUICK_CATEGORY_SLOTS = 6

    /** Only expose scenes that match real tags; keep the complete original tag for plugin calls. */
    fun scenes(tags: List<JSONObject>): List<Pair<String, JSONObject>> = listOf(
        "放松" to listOf("放松", "轻松", "舒缓", "治愈"),
        "专注" to listOf("专注", "学习", "工作", "阅读"),
        "夜晚" to listOf("夜晚", "夜深", "深夜", "睡前", "助眠"),
    ).mapNotNull { (label, words) ->
        tags.firstOrNull { tag -> words.any { tag.optString("title").contains(it) } }?.let { label to it }
    }.distinctBy { it.second.optString("id") }

    /**
     * Builds the ordered category options for the Discovery recommendation strip and "全部分类" popup:
     * 1) Plugin-declared `pinned` tags always come first with their original titles intact
     *    (the first [QUICK_CATEGORY_SLOTS] appear directly on the bar; any extra `pinned` tags
     *    stay right at the top of the "全部分类" popup).
     * 2) When `pinned` has fewer than [QUICK_CATEGORY_SLOTS] items, built-in scene shortcuts
     *    (`放松 / 专注 / 夜晚`) fill the remaining quick slots from unpinned tags.
     * 3) Remaining unpinned `data` tags follow in plugin order.
     */
    internal fun acceptDistinctCategoryTag(
        id: String,
        title: String,
        seenIds: MutableSet<String>,
        seenTitles: MutableSet<String>,
    ): Boolean {
        if (id in seenIds || title in seenTitles) return false
        seenIds.add(id)
        seenTitles.add(title)
        return true
    }

    fun recommendationChoices(
        tags: List<JSONObject>,
        pinnedCount: Int = 0,
    ): List<Pair<String, JSONObject>> {
        val clampedPinned = pinnedCount.coerceIn(0, tags.size)
        val seenIds = HashSet<String>()
        val seenLabels = HashSet<String>()
        fun validTitle(tag: JSONObject): String? =
            tag.optString("title").trim().takeIf { it.isNotEmpty() && it != "推荐" }
        val pinned = tags.subList(0, clampedPinned).mapNotNull { tag ->
            val title = validTitle(tag) ?: return@mapNotNull null
            val id = tag.optString("id")
            if (!acceptDistinctCategoryTag(id, title, seenIds, seenLabels)) return@mapNotNull null
            title to tag
        }
        val unpinned = tags.subList(clampedPinned, tags.size).filter { tag ->
            val title = validTitle(tag) ?: return@filter false
            tag.optString("id") !in seenIds && title !in seenLabels
        }
        val sceneSlots = (QUICK_CATEGORY_SLOTS - pinned.size).coerceAtLeast(0)
        val fillerScenes = if (sceneSlots > 0) {
            scenes(unpinned).filter { (label, tag) ->
                label !in seenLabels && tag.optString("id") !in seenIds
            }.take(sceneSlots).onEach { (label, tag) ->
                seenLabels.add(label)
                seenIds.add(tag.optString("id"))
            }
        } else {
            emptyList()
        }
        val remaining = unpinned.mapNotNull { tag ->
            val title = validTitle(tag) ?: return@mapNotNull null
            val id = tag.optString("id")
            if (!acceptDistinctCategoryTag(id, title, seenIds, seenLabels)) return@mapNotNull null
            title to tag
        }
        return pinned + fillerScenes + remaining
    }

    internal data class FlattenedCharts(
        val charts: List<JSONObject>,
        val groupTitles: Map<String, String>,
    )

    internal fun chartIdentityKey(chart: JSONObject): String =
        chart.optString("id").trim().ifEmpty { chart.optString("title").trim() }

    internal fun chartGroupNames(charts: List<JSONObject>, groupTitles: Map<String, String>): List<String> {
        val seen = LinkedHashSet<String>()
        for (chart in charts) {
            val g = groupTitles[chartIdentityKey(chart)].orEmpty().trim()
            if (g.isNotEmpty()) seen.add(g)
        }
        return seen.toList()
    }

    internal fun hasUngroupedCharts(charts: List<JSONObject>, groupTitles: Map<String, String>): Boolean =
        charts.any { groupTitles[chartIdentityKey(it)].orEmpty().trim().isEmpty() }

    internal fun resolveActiveChartGroup(
        selectedGroup: String,
        charts: List<JSONObject>,
        groupTitles: Map<String, String>,
    ): String {
        val groups = chartGroupNames(charts, groupTitles)
        if (groups.size <= 1) return ""
        if (selectedGroup.isNotEmpty() && selectedGroup in groups) return selectedGroup
        return if (hasUngroupedCharts(charts, groupTitles)) "" else groups.first()
    }

    internal fun visibleCharts(
        charts: List<JSONObject>,
        groupTitles: Map<String, String>,
        selectedGroup: String,
    ): List<JSONObject> {
        val active = resolveActiveChartGroup(selectedGroup, charts, groupTitles)
        if (active.isEmpty()) return charts
        return charts.filter { groupTitles[chartIdentityKey(it)].orEmpty().trim() == active }
    }

    internal fun hasInlineChartPreview(chart: JSONObject): Boolean {
        val array = chart.optJSONArray("top3")
            ?: chart.optJSONArray("musicList")
            ?: chart.optJSONArray("tracks")
            ?: return false
        for (i in 0 until minOf(array.length(), 3)) {
            val obj = array.optJSONObject(i)
            if (obj != null) {
                val title = obj.optString("title").ifBlank { obj.optString("name") }.trim()
                if (title.isNotEmpty()) return true
            } else if (array.optString(i).trim().isNotEmpty()) {
                return true
            }
        }
        return false
    }

    /**
     * Flattens MusicFree `getTopLists()` groups while preserving each chart's raw [JSONObject]
     * untouched (for `getTopListDetail`) and recording its originating group title.
     *
     * Deduplicates repeated chart IDs across groups, repeated `(groupTitle, title)` pairs, and —
     * for single-platform sources ([dedupeTitleAcrossGroups] = true) — duplicate chart titles
     * repeated across "热门" / "全部" summary groups. Aggregate plugins keep cross-platform charts
     * with distinct group titles (e.g. "QQ音乐 · 热歌榜" vs "网易云 · 热歌榜").
     */
    internal fun flattenDistinctCharts(
        groups: JSONArray,
        dedupeTitleAcrossGroups: Boolean = true,
    ): FlattenedCharts {
        val seenIds = HashSet<String>()
        val seenScopedTitles = HashSet<String>()
        val seenGlobalTitles = HashSet<String>()
        val charts = ArrayList<JSONObject>()
        val groupTitles = LinkedHashMap<String, String>()
        for (i in 0 until groups.length()) {
            val groupObj = groups.optJSONObject(i) ?: continue
            val groupTitle = groupObj.optString("title").trim()
            val data = groupObj.optJSONArray("data") ?: continue
            for (j in 0 until data.length()) {
                val item = data.optJSONObject(j) ?: continue
                val id = item.optString("id").trim()
                val title = item.optString("title").trim()
                if (id.isEmpty() && title.isEmpty()) continue
                val lowerTitle = title.lowercase(java.util.Locale.ROOT)
                val scopedKey = "${groupTitle.lowercase(java.util.Locale.ROOT)}|$lowerTitle"
                if (id.isNotEmpty() && id in seenIds) continue
                if (title.isNotEmpty() && scopedKey in seenScopedTitles) continue
                if (title.isNotEmpty() && (dedupeTitleAcrossGroups || groupTitle.isEmpty()) && lowerTitle in seenGlobalTitles) continue
                if (id.isNotEmpty()) seenIds.add(id)
                if (title.isNotEmpty()) {
                    seenScopedTitles.add(scopedKey)
                    seenGlobalTitles.add(lowerTitle)
                }
                charts.add(item)
                val key = id.ifEmpty { title }
                if (key.isNotEmpty() && groupTitle.isNotEmpty() && key !in groupTitles) {
                    groupTitles[key] = groupTitle
                }
            }
        }
        return FlattenedCharts(charts, groupTitles)
    }
}

/**
 * Search types supported by at least one active plugin. Feeds both TV SearchPage and Phone Remote,
 * treating MusicFree 1.0 `'playlist'` and legacy `'sheet'` declarations as equivalent.
 */
internal fun availableSearchTypes(active: List<Plugin>): List<Pair<String, String>> {
    val all = listOf("music" to "歌曲", "artist" to "歌手", "album" to "专辑", "sheet" to "歌单")
    if (active.isEmpty()) return all
    return all.filter { (type, _) -> active.any { it.supportsSearchType(type) } }
}

/**
 * Merges detail metadata returned by playlist, chart, album or artist methods onto the request item.
 *
 * For playlists, MusicFree 1.0 `playlistItem` takes precedence over legacy `sheetItem`.
 * A non-blank original `id` is always preserved so responses that omit or rewrite `id`
 * never break entity identity.
 */
internal fun mergeBrowseDetailMetadata(kind: String, item: JSONObject, result: JSONObject): JSONObject {
    val info = JSONObject(item.toString())
    val originalId = if (item.isNull("id")) null else item.opt("id")?.takeIf { it.toString().isNotBlank() }
    val supplemental = when (kind) {
        "artist" -> result.optJSONObject("artistInfo")
        "album" -> result.optJSONObject("albumInfo")
        else -> null
    }
    supplemental?.keys()?.forEach { key -> if (!supplemental.isNull(key)) info.put(key, supplemental.get(key)) }
    val standard = when (kind) {
        "chart" -> result.optJSONObject("topListItem")
        "album" -> result.optJSONObject("albumItem")
        "artist" -> null
        else -> result.optJSONObject("playlistItem") ?: result.optJSONObject("sheetItem")
    }
    standard?.keys()?.forEach { key -> if (!standard.isNull(key)) info.put(key, standard.get(key)) }
    if (originalId != null) info.put("id", originalId)
    return info
}
