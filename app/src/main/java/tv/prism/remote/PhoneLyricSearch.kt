package tv.prism.remote

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import tv.prism.LyricSearch
import tv.prism.LyricSearchMessageException
import tv.prism.LyricSearchPage
import tv.prism.MainActivity
import tv.prism.canSearchLyrics
import tv.prism.lyrics.LyricProbeState
import tv.prism.lyrics.LyricSources
import tv.prism.playback.ActiveQueue
import java.util.UUID

/** One page per remote session. The phone receives display fields and a handle, never plugin arguments. */
internal class PhoneLyricSearch(private val host: MainActivity, private val party: () -> Boolean) {
    private class Result(val lookup: LyricSearch, val page: LyricSearchPage, val token: String = UUID.randomUUID().toString())
    private var result: Result? = null
    private var generation = 0L

    private fun requiredString(obj: JSONObject, key: String): String {
        val raw = obj.opt(key)
        require(raw is String) { "无效的歌词请求" }
        return raw
    }

    private fun requiredInt(obj: JSONObject, key: String): Int {
        val raw = obj.opt(key)
        require(raw is Int || (raw is Long && raw in Int.MIN_VALUE..Int.MAX_VALUE)) { "无效的歌词请求" }
        return (raw as Number).toInt()
    }

    private fun optionalPage(obj: JSONObject): Int {
        if (!obj.has("page") || obj.isNull("page")) return 1
        return requiredInt(obj, "page")
    }

    private suspend fun <T> runPluginStep(block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        currentCoroutineContext().ensureActive()
        error("歌词请求超时，请重试")
    } catch (e: LyricSearchMessageException) {
        throw e
    } catch (_: Exception) {
        error("未能获取歌词，请重新搜索或选择其他版本")
    }

    suspend fun execute(value: String): String {
        val request = try {
            JSONObject(value)
        } catch (_: Exception) {
            throw IllegalArgumentException("无效的歌词请求")
        }
        val key = requiredString(request, "songKey")
        val entry = request.optString("entryId")
        fun active() = (entry.isEmpty() || (ActiveQueue.entryIdAt(host.queueIndex) ?: key) == entry) &&
            !party() && !host.restoringBackup && host.activeMv == null &&
            host.queue.getOrNull(host.queueIndex)?.key == key
        check(active()) { "播放状态已变化，请重新打开" }
        val reply = JSONObject().put("ok", true)
        when (requiredString(request, "action")) {
            "probe" -> host.probeLyricSources()
            "source" -> {
                val id = requiredString(request, "source")
                require(id == LyricSources.PLUGIN || id in host.enabledExternalLyricSources()) { "请先启用该词库" }
                check(host.lyricProbeKey == host.playbackSong()?.key &&
                    host.lyricProbes[id]?.state == LyricProbeState.READY) { "该来源暂无可用歌词，请重新查询" }
                generation++
                result = null
                host.selectLyricSource(id)
            }
            "reset" -> {
                generation++
                result = null
                host.selectLyricSource(null)
            }
            "select" -> {
                val token = requiredString(request, "token")
                val index = requiredInt(request, "index")
                val current = result?.takeIf { it.token == token } ?: error("请重新搜索")
                runPluginStep {
                    current.lookup.select(current.page, index) { active() && result === current }
                }
                result = null
            }
            "search" -> {
                val song = host.playbackSong() ?: error("当前没有播放歌曲")
                val sourceId = requiredString(request, "source")
                val query = requiredString(request, "query")
                val pageNumber = optionalPage(request)
                val source = host.plugins.state.value.plugins.firstOrNull {
                    it.id == sourceId && it.canSearchLyrics()
                } ?: error("请选择可搜索歌词的音源")
                val requestId = ++generation
                val lookup = LyricSearch(host, song, listOf(source))
                val page = runPluginStep {
                    lookup.search(source, query, pageNumber)
                }
                check(active() && generation == requestId) { "播放状态已变化，请重新打开" }
                val current = Result(lookup, page)
                result = current
                reply.put("token", current.token).put("next", page.next)
                    .put("candidates", JSONArray(page.songs.map {
                        JSONObject().put("title", it.title.take(128)).put("artist", it.artist.take(128))
                            .put("album", it.album.take(128)).put("duration", it.durationLabel)
                    }))
            }
            else -> error("无效的歌词操作")
        }
        return reply.toString()
    }
}
