@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package tv.prism

import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import tv.prism.catalog.Discovery
import tv.prism.library.Song
import tv.prism.playback.ActiveQueue
import tv.prism.playback.PlaybackMode
import tv.prism.sources.Plugin
import tv.prism.sources.accountFeedSessionRevision
import tv.prism.sources.fetchPersonalRadarBatch

internal fun MainActivity.leaveRadioImpl() {
    val wasRadio = ActiveQueue.radio
    if (wasRadio && playMode == PlaybackMode.SHUFFLE)
        ActiveQueue.order = ActiveQueue.order.randomized(queueIndex)
    ActiveQueue.radio = false
    radioJob?.cancel(); radioAdvanceJob?.cancel()
    if (wasRadio) {
        clearPreload()
        syncSessionQueueState()
    }
}

internal fun MainActivity.leavePersonalRadarImpl() {
    ActiveQueue.personalRadar = null
    personalRadarJob?.cancel()
    personalRadarAdvanceJob?.cancel()
    personalRadarJob = null
    personalRadarAdvanceJob = null
    personalRadarLoading = false
}

/** Fetch independently of the discovery page, so FM also works directly from the home card. */
internal suspend fun MainActivity.radioCandidatesImpl(): Pair<List<Song>, Boolean> {
    val installed = plugins.state.value.plugins
    val recommendation = Discovery.select(installed, recommendationPluginId) { it.recommendations }
    val chartSource = Discovery.select(installed, chartPluginId) { it.charts }
    val activeIds = installed.filter { it.enabled }.map { it.id }.toSet()
    val candidates = discoverySession.chartPreviews.values.flatten().filter { it.pluginId in activeIds }.toMutableList()
    var failed = false
    suspend fun request(plugin: Plugin, method: String, args: JSONArray = JSONArray()) =
        plugins.client.call(plugin.source, plugin.variables, method, args, plugin.id)
    val completed = kotlinx.coroutines.withTimeoutOrNull(12_000) {
        if (recommendation != null) try {
            val ownsCache = discoverySession.recommendationContext.startsWith("${recommendation.id}|")
            val tag = if (ownsCache) discoverySession.recommendationTag else JSONObject().put("id", "").put("title", "推荐")
            val sheets = if (ownsCache && discoverySession.recommendations.isNotEmpty()) discoverySession.recommendations else {
                val result = request(recommendation, "getRecommendSheetsByTag", JSONArray().put(tag).put(1)) as? JSONObject
                val data = result?.optJSONArray("data") ?: JSONArray()
                (0 until minOf(data.length(), 100)).mapNotNull { data.optJSONObject(it) }
            }
            val sheet = sheets.filterNot { "${recommendation.id}:${it.optString("id")}" in radioSheets }.ifEmpty { sheets }.randomOrNull()
            if (sheet != null) {
                val result = request(recommendation, "getMusicSheetInfo", JSONArray().put(sheet).put(1)) as? JSONObject
                val songs = result?.optJSONArray("musicList") ?: error("歌单没有返回曲目")
                candidates += (0 until minOf(songs.length(), 100)).mapNotNull { songs.optJSONObject(it)?.let(recommendation::song) }
                radioSheets += "${recommendation.id}:${sheet.optString("id")}"; while (radioSheets.size > 12) radioSheets.removeAt(0)
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
          catch (_: Exception) { failed = true }
        if (candidates.isEmpty() && chartSource != null) try {
            val chart = discoverySession.charts.firstOrNull() ?: (request(chartSource, "getTopLists") as? JSONArray)?.let { groups ->
                (0 until minOf(groups.length(), 30)).firstNotNullOfOrNull { groups.optJSONObject(it)?.optJSONArray("data")?.optJSONObject(0) }
            }
            if (chart != null) candidates += discoverySession.fetchChart(chartSource, chart).take(100)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
          catch (_: Exception) { failed = true }
        true
    } ?: false
    val enabled = plugins.state.value.plugins.filter { it.enabled }.map { it.id }.toSet()
    return candidates.filter { it.pluginId in enabled } to (failed || !completed)
}

internal fun MainActivity.startRadioImpl(restart: Boolean = false, keepCurrent: Boolean = false) {
    if (!restart && ActiveQueue.radio && queue.isNotEmpty()) {
        playerOpen = true
        if (controller?.currentMediaItem != null && playbackState != Player.STATE_ENDED) controller?.play()
        else if (playbackState == Player.STATE_ENDED) step(1) else playAt(queueIndex)
        return
    }
    if (radioLoading) return
    leavePersonalRadar()
    radioAdvanceJob?.cancel()
    radioJob = lifecycleScope.launch {
        radioLoading = true
        radioStatus = "极光电台 正在开启…"
        try {
            val (candidates, failed) = radioCandidates()
            val local = Discovery.localSongs(library.state.value, plugins.state.value.plugins)
            val continuing = queue.getOrNull(queueIndex)?.takeIf {
                keepCurrent && it.key == loadedKey && playbackState != Player.STATE_IDLE && playbackState != Player.STATE_ENDED
            }
            val current = (continuing ?: queue.getOrNull(queueIndex)?.takeIf { ActiveQueue.radio })?.let(Discovery::radioIdentity)
            val songs = Discovery.radio(local, candidates, recent = ActiveQueue.radioRecent,
                excluded = setOfNotNull(current)).ifEmpty {
                Discovery.radio(local, candidates, recent = ActiveQueue.radioRecent)
            }
            if (songs.isEmpty()) {
                radioStatus = if (failed) "发现内容暂不可用；可先收藏歌曲，再试一次" else "收藏歌曲，或添加提供推荐歌单／榜单的音源后开启极光电台"
            } else {
                radioStatus = if (failed) "发现内容暂不可用，先听熟悉的旋律" else "熟悉的旋律，穿插一些新发现"
                radioRetryAt = 0L
                if (continuing != null) {
                    ActiveQueue.radio = true
                    val identity = Discovery.radioIdentity(continuing)
                    ActiveQueue.radioRecent = (ActiveQueue.radioRecent.filterNot { it == identity } + identity).takeLast(80)
                    queue = listOf(continuing) + songs.filterNot { Discovery.radioIdentity(it) == Discovery.radioIdentity(continuing) }
                    queueIndex = 0
                    clearPreload()
                    syncSessionQueueState()
                    saveResume()
                } else playQueue(songs, radio = true)
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
          catch (_: Exception) { radioStatus = "电台暂不可用，请稍后重试" }
        finally { radioLoading = false }
    }
}

internal fun MainActivity.ensureRadioTailImpl(force: Boolean = false): Job? {
    if (!ActiveQueue.radio || queue.isEmpty()) return null
    if (radioJob?.isActive == true) return radioJob
    if (!force && (queue.size - queueIndex > 5 || android.os.SystemClock.elapsedRealtime() < radioRetryAt)) return null
    radioJob = lifecycleScope.launch {
        radioLoading = true
        try {
            val (candidates, failed) = radioCandidates()
            if (!ActiveQueue.radio) return@launch
            val local = Discovery.localSongs(library.state.value, plugins.state.value.plugins)
            val pending = queue.drop(queueIndex.coerceAtLeast(0)).map(Discovery::radioIdentity).toSet()
            val added = Discovery.radio(local, candidates, recent = ActiveQueue.radioRecent, excluded = pending, limit = 30)
            if (added.isNotEmpty()) {
                val drop = (queueIndex - 10).coerceAtLeast(0)
                queue = queue.drop(drop) + added; queueIndex -= drop
                radioStatus = if (failed) "发现内容暂不可用，继续收听熟悉的旋律" else "熟悉的旋律，穿插一些新发现"
                saveResume()
            } else radioStatus = "暂时没有更多曲目，可添加音源或收藏后再试"
            radioRetryAt = android.os.SystemClock.elapsedRealtime() + 30_000
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
          catch (_: Exception) { radioStatus = "续曲暂不可用，已保留当前队列"; radioRetryAt = android.os.SystemClock.elapsedRealtime() + 30_000 }
        finally { radioLoading = false }
    }
    return radioJob
}

internal fun MainActivity.ensurePersonalRadarTailImpl(force: Boolean = false): Job? {
    val session = ActiveQueue.personalRadar ?: return null
    if (!session.hasMore || queue.isEmpty()) return null
    if (personalRadarJob?.isActive == true) return personalRadarJob
    val remaining = if (playMode == PlaybackMode.SHUFFLE) {
        val order = playbackIndices()
        val pos = order.indexOf(queueIndex)
        if (pos >= 0) order.size - pos else queue.size - queueIndex
    } else {
        queue.size - queueIndex
    }
    if (!force && (remaining > 3 || android.os.SystemClock.elapsedRealtime() < personalRadarRetryAt)) return null
    val plugin = plugins.state.value.plugins.firstOrNull { it.id == session.pluginId }
    if (plugin == null || !plugin.enabled || !plugin.capabilities.personalRadar ||
        plugins.accountFeedSessionRevision(plugin) != session.revision
    ) {
        reportPlayback("私人雷达已停止续播：音源配置或登录状态已变更")
        leavePersonalRadar()
        return null
    }
    personalRadarJob = lifecycleScope.launch {
        personalRadarLoading = true
        try {
            val recentWindow = if (playMode == PlaybackMode.SHUFFLE) {
                val order = playbackIndices()
                val pos = order.indexOf(queueIndex).coerceAtLeast(0)
                order.drop((pos - 20).coerceAtLeast(0))
                    .mapNotNullTo(HashSet()) { queue.getOrNull(it)?.key }
            } else {
                queue.drop((queueIndex - 20).coerceAtLeast(0)).mapTo(HashSet()) { it.key }
            }
            val added = mutableListOf<Song>()
            var currentNextPage = session.nextPage.coerceAtLeast(1)
            var currentHasMore = session.hasMore
            for (attempt in 0 until 2) {
                if (!currentHasMore) break
                val live = ActiveQueue.personalRadar
                if (live == null || live.pluginId != session.pluginId || live.revision != session.revision) {
                    return@launch
                }
                val livePlugin = plugins.state.value.plugins.firstOrNull { it.id == session.pluginId }
                if (livePlugin == null || !livePlugin.enabled || !livePlugin.capabilities.personalRadar ||
                    plugins.accountFeedSessionRevision(livePlugin) != session.revision
                ) {
                    reportPlayback("私人雷达已停止续播：音源配置或登录状态已变更")
                    leavePersonalRadar()
                    return@launch
                }
                val batch = plugins.fetchPersonalRadarBatch(livePlugin, currentNextPage)
                currentNextPage = (batch.loadedPage + 1).coerceAtLeast(currentNextPage + 1)
                currentHasMore = batch.hasMore
                batch.songs.forEach { song ->
                    if (recentWindow.add(song.key)) added += song
                }
                if (added.isNotEmpty()) break
            }
            val live = ActiveQueue.personalRadar
            if (live == null || live.pluginId != session.pluginId || live.revision != session.revision) {
                return@launch
            }
            val livePlugin = plugins.state.value.plugins.firstOrNull { it.id == session.pluginId }
            if (livePlugin == null || !livePlugin.enabled || !livePlugin.capabilities.personalRadar ||
                plugins.accountFeedSessionRevision(livePlugin) != session.revision
            ) {
                reportPlayback("私人雷达已停止续播：音源配置或登录状态已变更")
                leavePersonalRadar()
                return@launch
            }
            if (added.isNotEmpty()) {
                val batchToAppend = if (playMode == PlaybackMode.SHUFFLE) added.shuffled() else added
                if (playMode == PlaybackMode.SHUFFLE) {
                    val order = playbackIndices()
                    val pos = order.indexOf(queueIndex)
                    if (pos > 15) {
                        val staleIndices = order.take(pos - 15)
                            .filter { it in queue.indices && it != queueIndex }
                            .distinct()
                            .sortedDescending()
                        staleIndices.forEach { removeIdx ->
                            ActiveQueue.removeAt(removeIdx)
                            if (removeIdx < queueIndex) queueIndex -= 1
                        }
                    }
                    queue = queue + batchToAppend
                } else {
                    val drop = (queueIndex - 15).coerceAtLeast(0)
                    queue = queue.drop(drop) + batchToAppend
                    queueIndex -= drop
                }
                ActiveQueue.personalRadar = live.copy(nextPage = currentNextPage, hasMore = currentHasMore)
                personalRadarRetryAt = 0L
                saveResume()
            } else {
                ActiveQueue.personalRadar = live.copy(nextPage = currentNextPage, hasMore = currentHasMore)
                personalRadarRetryAt = android.os.SystemClock.elapsedRealtime() + 15_000
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            personalRadarRetryAt = android.os.SystemClock.elapsedRealtime() + 15_000
        } finally {
            personalRadarLoading = false
        }
    }
    return personalRadarJob
}
