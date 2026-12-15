package tv.prism

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import tv.prism.library.Song
import tv.prism.lyrics.LyricPayload
import tv.prism.lyrics.LyricSources
import tv.prism.playback.ActiveQueue
import tv.prism.playback.RaceOutcome
import tv.prism.sources.CallPriority
import tv.prism.sources.Plugin
import tv.prism.sources.Plugins

internal const val SEARCHED_LYRIC = "searchedLyric"

/** Explicit user-facing validation or playback-state message safe to surface in TV and phone UI. */
internal class LyricSearchMessageException(message: String) : IllegalStateException(message)

private fun requireLyric(condition: Boolean, message: String) {
    if (!condition) throw LyricSearchMessageException(message)
}

internal fun Plugin.canSearchLyrics() = enabled && capabilities.has("search") &&
    supportsSearchType("lyric") && capabilities.has("lyric")

internal data class LyricSearchPage(
    val plugin: Plugin,
    val query: String,
    val songs: List<Song>,
    val next: Int?,
)

/** Keep each candidate's private fields on the host, owned by the plugin which returned it. */
private suspend fun Plugins.searchLyrics(
    plugin: Plugin, keyword: String, page: Int, priority: CallPriority = CallPriority.CATALOG,
): LyricSearchPage {
    val query = keyword.trim().take(128)
    requireLyric(query.isNotEmpty() && page in 1..(Int.MAX_VALUE - 5), "请输入歌名")
    requireLyric(plugin.canSearchLyrics() && plugin in state.value.plugins, "音源已变更，请重新选择")
    val result = client.callPage(plugin, "search", page, "data", priority = priority) { number ->
        JSONArray().put(query).put(number).put("lyric")
    }
    val data = result.response.optJSONArray("data")
    val songs = (0 until minOf(data?.length() ?: 0, 100)).mapNotNull { index ->
        val row = data?.optJSONObject(index) ?: return@mapNotNull null
        if (row.isNull("id") || row.optString("id").isBlank() ||
            (row.opt("title") as? String).isNullOrBlank()) return@mapNotNull null
        plugin.song(row)
    }
    return LyricSearchPage(plugin, query, songs, if (result.response.optBoolean("isEnd", true)) null else result.number + 1)
}

internal suspend fun MainActivity.candidateLyric(plugin: Plugin, candidate: Song, priority: CallPriority): LyricPayload? {
    requireLyric(plugin in plugins.state.value.plugins && candidate.pluginId == plugin.id, "音源已变更，请重新搜索")
    val payload = getPluginLyric(plugin, candidate, priority) ?: return null
    val lines = withContext(Dispatchers.Default) { payload.lines() }
    if (lines.isEmpty() || plugin !in plugins.state.value.plugins) return null
    return payload.copy(source = plugin.displayName, sourceId = SEARCHED_LYRIC, timedLines = lines)
}

/** Automatic lookup is opt-in. Only send the title, never another source's private Song. */
internal suspend fun MainActivity.searchOtherLyrics(song: Song, priority: CallPriority): RaceOutcome<LyricPayload> {
    val title = (song.data.opt("title") as? String)?.trim().orEmpty()
    if (title.isEmpty() || (song.data.opt("artist") as? String).isNullOrBlank()) return RaceOutcome.Miss
    val alias = (song.data.opt("alias") as? String)?.trim().orEmpty()
    val normTitle = LyricSources.normalize(title)
    val normAlias = LyricSources.normalize(alias)
    val queries = buildList {
        if (alias.isNotBlank()) add(alias)
        if (alias.isBlank() || (normTitle.isNotBlank() && normAlias != normTitle)) add(title)
    }
    var attempted = 0
    var cleanMisses = 0
    var failed = false
    var untimedCandidate: LyricPayload? = null
    val outcome = withTimeoutOrNull(15_000L) {
        for (plugin in plugins.state.value.plugins) {
            if (plugin.id == song.pluginId || !plugin.canSearchLyrics()) continue
            attempted++
            try {
                val match = withTimeoutOrNull(5_000L) attempt@ {
                    for (query in queries) {
                        val page = plugins.searchLyrics(plugin, query, 1, priority)
                        val best = page.songs.mapNotNull { entry ->
                            val candidateTitle = if (normAlias.isNotBlank() &&
                                LyricSources.normalize(entry.title) == normAlias) title else entry.title
                            val score = LyricSources.matchScore(candidateTitle, entry.artist, entry.album,
                                entry.durationSeconds, song, timed = false) ?: return@mapNotNull null
                            entry to score
                        }.maxByOrNull { it.second } ?: continue
                        val payload = candidateLyric(plugin, best.first, priority)
                        if (payload != null) {
                            if (payload.timedLines?.any { it.isTimed } == true) {
                                return@attempt RaceOutcome.Hit(payload)
                            }
                            if (untimedCandidate == null) untimedCandidate = payload
                        }
                    }
                    RaceOutcome.Miss
                }
                when (match) {
                    is RaceOutcome.Hit -> return@withTimeoutOrNull match
                    RaceOutcome.Miss -> cleanMisses++
                    else -> failed = true
                }
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                failed = true
            } catch (_: Exception) {
                failed = true
            }
        }
        untimedCandidate?.let { RaceOutcome.Hit(it) }
            ?: if (attempted > 0 && cleanMisses == 0 && failed) RaceOutcome.Failed() else RaceOutcome.Miss
    }
    return outcome ?: untimedCandidate?.let { RaceOutcome.Hit(it) }
        ?: if (cleanMisses > 0) RaceOutcome.Miss else RaceOutcome.Failed()
}

/** A manual selection applies only to the current playback. Keep existing lyrics until successful. */
internal class LyricSearch(private val host: MainActivity, val song: Song, val sources: List<Plugin>) {
    private val entryId = ActiveQueue.entryIdAt(host.queueIndex)
    private var pageToken: Int? = null

    private fun checkCurrent(token: Int) {
        requireLyric(
            entryId == ActiveQueue.entryIdAt(host.queueIndex) && host.playbackSong()?.key == song.key &&
                token == host.lyricToken && !host.isDestroyed && !host.restoringBackup && host.activeMv == null,
            "播放状态已变化，请重新搜索",
        )
    }

    suspend fun search(plugin: Plugin, query: String, page: Int): LyricSearchPage {
        val token = host.lyricToken
        checkCurrent(token)
        requireLyric(plugin in sources, "请选择可搜索歌词的音源")
        return host.plugins.searchLyrics(plugin, query, page).also {
            checkCurrent(token)
            pageToken = token
        }
    }

    suspend fun select(page: LyricSearchPage, index: Int, allowed: () -> Boolean = { true }) {
        val token = pageToken ?: throw LyricSearchMessageException("请重新搜索")
        checkCurrent(token)
        val candidate = page.songs.getOrNull(index) ?: throw LyricSearchMessageException("请重新选择歌词")
        val payload = host.candidateLyric(page.plugin, candidate, CallPriority.PLAYBACK)
            ?: throw LyricSearchMessageException("该版本暂无可用歌词")
        checkCurrent(token)
        requireLyric(allowed(), "播放状态已变化，请重新选择")
        host.lyricJob?.cancel()
        host.lyricToken++
        host.lyricSongKey = song.key
        host.lyricOverrideKey = song.key
        host.lyricSourceOverride = SEARCHED_LYRIC
        host.lyrics = checkNotNull(payload.timedLines)
        host.lyricStatus = tv.prism.lyrics.LyricStatus.Ready
        host.lyricSourceLabel = payload.source
        host.lyricActiveSource = SEARCHED_LYRIC
    }
}
