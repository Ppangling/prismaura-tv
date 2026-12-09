package tv.prism.catalog

import org.json.JSONObject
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
            .filter { it.pluginId in active || (it.pluginId == "local" && it.data.optBoolean("persisted")) }
            .distinctBy { it.key }
    }

    fun artists(library: LibraryState, plugins: List<Plugin>): List<Song> {
        val capable = plugins.filter { it.enabled && it.capabilities.artist }.associateBy { it.id }
        return localSongs(library, plugins).filter { song ->
            val plugin = capable[song.pluginId] ?: return@filter false
            song.artist != "未知歌手" && song.artist.isNotBlank() &&
                (song.data.optString("artistId").isNotBlank() ||
                    plugin.capabilities.has("search") && plugin.supportsSearchType("artist"))
        }.distinctBy { "${it.pluginId}:${it.data.optString("artistId").ifBlank { it.artist }}" }.take(12)
    }

    /** Avoid the same recording across sources when a usable title and artist are available. */
    fun radioIdentity(song: Song): String {
        fun clean(value: String) = value.lowercase(Locale.ROOT).replace(Regex("[\\s\\p{P}]+"), "")
        return if (song.title.isNotBlank() && song.title != "未知歌曲" && song.artist.isNotBlank() && song.artist != "未知歌手")
            "track:${clean(song.title)}:${clean(song.artist)}" else song.key
    }

    /** Prefer unheard candidates, then the least recently played; never duplicate the pending tail. */
    fun radio(local: List<Song>, candidates: List<Song>, random: Random = Random.Default,
              recent: List<String> = emptyList(), excluded: Set<String> = emptySet(), limit: Int = 60): List<Song> {
        val known = local.map(::radioIdentity).toSet()
        val history = recent.withIndex().associate { it.value to it.index }
        val familiar = local.distinctBy(::radioIdentity).filterNot { radioIdentity(it) in excluded }.shuffled(random)
        val fresh = candidates.distinctBy(::radioIdentity).filterNot { radioIdentity(it) in known || radioIdentity(it) in excluded }.shuffled(random)
        return buildList {
            fun mix(a: List<Song>, b: List<Song>) {
                var i = 0; var j = 0
                while (size < limit && (i < a.size || j < b.size)) {
                    repeat(2) { if (i < a.size && size < limit) add(a[i++]) }
                    if (j < b.size && size < limit) add(b[j++])
                }
            }
            mix(familiar.filterNot { radioIdentity(it) in history }, fresh.filterNot { radioIdentity(it) in history })
            mix(familiar.filter { radioIdentity(it) in history }.sortedBy { history[radioIdentity(it)] },
                fresh.filter { radioIdentity(it) in history }.sortedBy { history[radioIdentity(it)] })
        }
    }

    const val QUICK_CATEGORY_SLOTS = 3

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
    fun recommendationChoices(
        tags: List<JSONObject>,
        pinnedCount: Int = 0,
    ): List<Pair<String, JSONObject>> {
        val clampedPinned = pinnedCount.coerceIn(0, tags.size)
        val pinned = tags.subList(0, clampedPinned).map { it.optString("title") to it }
        val unpinned = tags.subList(clampedPinned, tags.size)
        val sceneSlots = (QUICK_CATEGORY_SLOTS - pinned.size).coerceAtLeast(0)
        val pinnedLabels = pinned.mapTo(HashSet()) { it.first }
        val fillerScenes = if (sceneSlots > 0) {
            scenes(unpinned).filterNot { it.first in pinnedLabels }.take(sceneSlots)
        } else {
            emptyList()
        }
        val sceneIds = fillerScenes.mapTo(HashSet()) { it.second.optString("id") }
        return pinned + fillerScenes +
            unpinned.filterNot { it.optString("id") in sceneIds }.map { it.optString("title") to it }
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
 * Merges first-page detail metadata returned by `getPlaylistInfo` / `getMusicSheetInfo` (or
 * `getAlbumInfo` / `getArtistWorks`) onto the original request item.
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
        "album" -> result.optJSONObject("albumItem")
        "artist" -> null
        else -> result.optJSONObject("playlistItem") ?: result.optJSONObject("sheetItem")
    }
    standard?.keys()?.forEach { key -> if (!standard.isNull(key)) info.put(key, standard.get(key)) }
    if (originalId != null) info.put("id", originalId)
    return info
}
