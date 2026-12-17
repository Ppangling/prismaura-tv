@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package tv.prism

import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import tv.prism.catalog.Discovery
import tv.prism.catalog.PluginsRadioFeedGateway
import tv.prism.catalog.RadioFeedCoordinator
import tv.prism.library.Song
import tv.prism.playback.ActiveQueue
import tv.prism.playback.PlaybackMode
import tv.prism.sources.CallPriority
import tv.prism.sources.Plugin
import tv.prism.sources.accountFeedSessionRevision
import tv.prism.sources.fetchPersonalRadarBatch

internal fun MainActivity.leaveRadioImpl() {
    val wasRadio = ActiveQueue.radio
    if (wasRadio && playMode == PlaybackMode.SHUFFLE)
        ActiveQueue.order = ActiveQueue.order.randomized(queueIndex)
    ActiveQueue.radio = false
    radioJob?.cancel(); radioAdvanceJob?.cancel()
    discoverySession.radioCoordinator.resetSession()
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

/** True when an enabled plugin can supply personalized feeds, recommendations, or charts to Aurora Radio. */
internal fun Plugin.supportsRadioSources(): Boolean =
    capabilities.dailyRecommend || capabilities.personalRadar || capabilities.recommendations || capabilities.charts

/**
 * Resolves the active Aurora Radio source whitelist against [installedPlugins].
 * Returns an empty set (= all enabled radio-capable sources participate) when no whitelist is set
 * or when every previously selected source has since been disabled or removed.
 */
internal fun resolveEffectiveRadioSources(
    configuredIds: Set<String>,
    installedPlugins: List<Plugin>,
): Set<String> {
    if (configuredIds.isEmpty()) return emptySet()
    val eligibleIds = installedPlugins
        .filter { it.enabled && it.supportsRadioSources() }
        .mapTo(HashSet()) { it.id }
    return configuredIds.intersect(eligibleIds)
}

/** Fetch independently of the discovery page, so FM also works directly from the home card. */
internal suspend fun MainActivity.radioCandidatesImpl(
    excludedIdentities: Set<String> = emptySet(),
    priority: CallPriority = CallPriority.CATALOG,
): Pair<List<Song>, Boolean> {
    val startedAt = android.os.SystemClock.elapsedRealtime()
    val installed = plugins.state.value.plugins
    val configuredWhitelist = radioSourceIds
    val allowedSources = resolveEffectiveRadioSources(configuredWhitelist, installed)
    val personalized = discoverySession.radioCoordinator.collectPersonalized(
        installedPlugins = installed,
        gateway = PluginsRadioFeedGateway(plugins),
        excludedIdentities = excludedIdentities,
        priority = priority,
        allowedPluginIds = allowedSources,
    )

    val currentInstalled = plugins.state.value.plugins
    val currentAllowed = resolveEffectiveRadioSources(configuredWhitelist, currentInstalled)
    val activeIds = currentInstalled.filter { it.enabled }.mapTo(HashSet()) { it.id }
    val permittedIds = if (currentAllowed.isEmpty()) activeIds else activeIds.intersect(currentAllowed)
    val chartPreviewFallback = discoverySession.chartPreviews.values
        .flatten()
        .filter { it.pluginId in permittedIds && Discovery.radioIdentity(it) !in excludedIdentities }
        .shuffled()
        .take(24)

    if (personalized.personalizedCount >= RadioFeedCoordinator.MIN_PERSONALIZED_BEFORE_FALLBACK) {
        val combined = (personalized.songs + chartPreviewFallback).filter { it.pluginId in permittedIds }
        return combined to false
    }

    val scopedInstalled = if (currentAllowed.isEmpty()) currentInstalled else currentInstalled.filter { it.id in currentAllowed }
    val recommendation = Discovery.select(scopedInstalled, recommendationPluginId) { it.recommendations }
    val chartSource = Discovery.select(scopedInstalled, chartPluginId) { it.charts }
    val fallbackCandidates = chartPreviewFallback.toMutableList()
    var fallbackFailed = false
    var fallbackAttempted = false
    suspend fun request(plugin: Plugin, method: String, args: JSONArray = JSONArray()) =
        plugins.client.call(plugin.source, plugin.variables, method, args, plugin.id, priority = priority)

    val elapsed = (android.os.SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
    val remainingBudgetMs = (RadioFeedCoordinator.TOTAL_RADIO_BUDGET_MS - elapsed).coerceAtLeast(3_000L)
    val completed = kotlinx.coroutines.withTimeoutOrNull(remainingBudgetMs) {
        if (recommendation != null) {
            fallbackAttempted = true
            try {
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
                    val parsed = (0 until minOf(songs.length(), 100))
                        .mapNotNull { songs.optJSONObject(it)?.let(recommendation::song) }
                        .shuffled()
                    fallbackCandidates.addAll(0, parsed)
                    radioSheets += "${recommendation.id}:${sheet.optString("id")}"
                    while (radioSheets.size > 12) radioSheets.removeAt(0)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                fallbackFailed = true
            }
        }
        if (personalized.songs.isEmpty() && fallbackCandidates.isEmpty() && chartSource != null) {
            fallbackAttempted = true
            try {
                val ownsCharts = discoverySession.chartOwner.startsWith("${chartSource.id}:")
                val chart = (if (ownsCharts) discoverySession.charts.firstOrNull() else null)
                    ?: (request(chartSource, "getTopLists") as? JSONArray)?.let { groups ->
                        (0 until minOf(groups.length(), 30)).firstNotNullOfOrNull { groups.optJSONObject(it)?.optJSONArray("data")?.optJSONObject(0) }
                    }
                if (chart != null) fallbackCandidates += discoverySession.fetchChart(chartSource, chart).take(100).shuffled()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                fallbackFailed = true
            }
        }
        true
    } ?: false

    val finalInstalled = plugins.state.value.plugins
    val finalAllowed = resolveEffectiveRadioSources(configuredWhitelist, finalInstalled)
    val enabled = finalInstalled.filter { it.enabled }.mapTo(HashSet()) { it.id }
    val finalPermitted = if (finalAllowed.isEmpty()) enabled else enabled.intersect(finalAllowed)
    val allCandidates = (personalized.songs + fallbackCandidates).filter { it.pluginId in finalPermitted }
    val failed = allCandidates.isEmpty() && (personalized.anyFailed || (fallbackAttempted && (fallbackFailed || !completed)))
    return allCandidates to failed
}

internal fun MainActivity.toggleRadio(keepCurrent: Boolean) {
    when {
        ActiveQueue.radio -> {
            leaveRadio()
            saveResume()
        }
        radioLoading -> {
            radioJob?.cancel()
            radioStatus = "已取消准备"
        }
        else -> startRadio(keepCurrent = keepCurrent)
    }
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
    if (restart) discoverySession.radioCoordinator.resetSession()
    fun reportStartFailure(reason: String) {
        radioStatus = reason
        if (page == "home" && !playerOpen && !radioMenuOpen) status = reason
    }
    radioJob = lifecycleScope.launch {
        radioLoading = true
        radioStatus = "极光电台 正在开启…"
        try {
            val localSnapshot = Discovery.localSongs(library.state.value, plugins.state.value.plugins)
            val continuingPreview = queue.getOrNull(queueIndex)?.takeIf {
                keepCurrent && it.key == loadedKey && playbackState != Player.STATE_IDLE && playbackState != Player.STATE_ENDED
            }
            val currentPreview = continuingPreview ?: queue.getOrNull(queueIndex)?.takeIf { ActiveQueue.radio }
            val knownIdentities = localSnapshot.mapTo(HashSet(), Discovery::radioIdentity).apply {
                currentPreview?.let { add(Discovery.radioIdentity(it)) }
            }
            val (candidates, failed) = radioCandidatesImpl(
                excludedIdentities = knownIdentities,
                priority = CallPriority.CATALOG,
            )
            val local = Discovery.localSongs(library.state.value, plugins.state.value.plugins)
            val continuing = queue.getOrNull(queueIndex)?.takeIf {
                keepCurrent && it.key == loadedKey && playbackState != Player.STATE_IDLE && playbackState != Player.STATE_ENDED
            }
            val currentSong = continuing ?: queue.getOrNull(queueIndex)?.takeIf { ActiveQueue.radio }
            val current = currentSong?.let(Discovery::radioIdentity)
            val songs = Discovery.radio(
                local = local,
                candidates = candidates,
                recent = ActiveQueue.radioRecent,
                excluded = setOfNotNull(current),
                excludedSongs = listOfNotNull(currentSong),
                preserveCandidateOrder = true,
            ).ifEmpty {
                Discovery.radio(
                    local = local,
                    candidates = candidates,
                    recent = ActiveQueue.radioRecent,
                    preserveCandidateOrder = true,
                )
            }
            if (songs.isEmpty()) {
                reportStartFailure(
                    if (failed) "发现内容暂不可用，可先收藏歌曲再试"
                    else "请先收藏歌曲，或添加支持推荐或榜单的音源",
                )
            } else {
                radioStatus = if (failed) "发现内容暂不可用，先听熟悉的旋律" else "熟悉的旋律，穿插一些新发现"
                radioRetryAt = 0L
                if (continuing != null) {
                    ActiveQueue.radio = true
                    ActiveQueue.collectionId = ""
                    val identity = Discovery.radioIdentity(continuing)
                    ActiveQueue.radioRecent = (ActiveQueue.radioRecent.filterNot { it == identity } + identity).takeLast(80)
                    queue = listOf(continuing) + songs.filterNot { Discovery.sameRadioRecording(it, continuing) }
                    queueIndex = 0
                    clearPreload()
                    syncSessionQueueState()
                    saveResume()
                } else playQueue(songs, radio = true)
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
          catch (_: Exception) { reportStartFailure("电台暂不可用，请稍后重试") }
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
            val localSnapshot = Discovery.localSongs(library.state.value, plugins.state.value.plugins)
            val activeQueueSnapshot = queue.toList()
            val excludedForFetch = localSnapshot.mapTo(HashSet(), Discovery::radioIdentity).apply {
                activeQueueSnapshot.forEach { add(Discovery.radioIdentity(it)) }
            }
            val (candidates, failed) = radioCandidatesImpl(
                excludedIdentities = excludedForFetch,
                priority = CallPriority.BACKGROUND,
            )
            if (!ActiveQueue.radio) return@launch
            val local = Discovery.localSongs(library.state.value, plugins.state.value.plugins)
            val fullQueue = queue.toList()
            val fullExcluded = fullQueue.mapTo(HashSet(), Discovery::radioIdentity)
            val pendingSongs = queue.drop(queueIndex.coerceAtLeast(0))
            val pendingExcluded = pendingSongs.mapTo(HashSet(), Discovery::radioIdentity)
            val added = Discovery.radio(
                local = local,
                candidates = candidates,
                recent = ActiveQueue.radioRecent,
                excluded = fullExcluded,
                limit = 30,
                excludedSongs = fullQueue,
                preserveCandidateOrder = true,
            ).ifEmpty {
                Discovery.radio(
                    local = local,
                    candidates = candidates,
                    recent = ActiveQueue.radioRecent,
                    excluded = pendingExcluded,
                    limit = 30,
                    excludedSongs = pendingSongs,
                    preserveCandidateOrder = true,
                )
            }
            if (added.isNotEmpty()) {
                val drop = (queueIndex - 15).coerceAtLeast(0)
                if (drop > 0) clearPreload()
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
                val batch = plugins.fetchPersonalRadarBatch(
                    plugin = livePlugin,
                    page = currentNextPage,
                    priority = CallPriority.BACKGROUND,
                )
                currentNextPage = (batch.loadedPage + 1).coerceAtLeast(currentNextPage + 1)
                currentHasMore = batch.hasMore
                batch.songs.forEach { song ->
                    if (recentWindow.add(song.key)) added += song
                }
                if (added.isNotEmpty() || batch.songs.isEmpty()) break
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
                        if (staleIndices.isNotEmpty()) clearPreload()
                        staleIndices.forEach { removeIdx ->
                            ActiveQueue.removeAt(removeIdx)
                            if (removeIdx < queueIndex) queueIndex -= 1
                        }
                    }
                    queue = queue + batchToAppend
                } else {
                    val drop = (queueIndex - 15).coerceAtLeast(0)
                    if (drop > 0) clearPreload()
                    queue = queue.drop(drop) + batchToAppend
                    queueIndex -= drop
                }
                ActiveQueue.personalRadar = live.copy(nextPage = currentNextPage, hasMore = currentHasMore)
                personalRadarRetryAt = 0L
                saveResume()
            } else {
                // Stop infinite 15s re-polling when upstream returns only empty/duplicate pages.
                ActiveQueue.personalRadar = live.copy(nextPage = currentNextPage, hasMore = false)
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
