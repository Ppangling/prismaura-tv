@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package tv.prism

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import tv.prism.playback.partyDurationsBefore
import tv.prism.playback.partyWaitLabel
import tv.prism.catalog.Discovery
import tv.prism.catalog.SearchEntity
import tv.prism.catalog.SearchResultsPage
import tv.prism.catalog.SearchSession
import tv.prism.catalog.SearchUpdate
import tv.prism.catalog.SearchSuggestions
import tv.prism.diagnostics.RuntimeDiagnostics
import tv.prism.library.LibraryBackup
import tv.prism.library.LibraryDocument
import tv.prism.library.readLibraryDocument
import tv.prism.library.MusicFreeBackup
import tv.prism.library.MusicFreeImportResult
import tv.prism.library.Song
import tv.prism.playback.ActiveQueue
import tv.prism.playback.PlaybackMode
import tv.prism.playback.PlaybackPhase
import tv.prism.playback.qualityOptions
import tv.prism.remote.ContentTask
import tv.prism.remote.PhoneRemoteSnapshot
import tv.prism.sources.PluginClient
import tv.prism.sources.Plugins
import tv.prism.sources.SyncResult

internal class PartyClientSearch(
    scope: CoroutineScope,
    client: PluginClient,
    searchPreferences: SharedPreferences,
) {
    var term by mutableStateOf("")
    var results by mutableStateOf<List<Song>>(emptyList())
    var nextPages by mutableStateOf<Map<String, Int>>(emptyMap())
    var failureSummary by mutableStateOf("")
    var busy by mutableStateOf(false)
    var sources by mutableStateOf<Set<String>>(emptySet())
    val session: SearchSession = SearchSession(scope, client, searchPreferences) { update ->
        when (update) {
            is SearchUpdate.Page -> {
                results = update.value.songs
                nextPages = update.value.nextPages
                failureSummary = update.value.failureSummary
            }
            is SearchUpdate.Term -> term = update.value
            is SearchUpdate.Running -> busy = update.value
            is SearchUpdate.Notice, SearchUpdate.Unavailable -> Unit
        }
    }
}

internal fun MainActivity.peekPartySearch(clientId: String): PartyClientSearch? =
    partySearches[clientId.ifBlank { "default" }]

internal fun MainActivity.partySearchFor(clientId: String): PartyClientSearch {
    val key = clientId.ifBlank { "default" }
    partySearches.remove(key)?.let { existing ->
        partySearches[key] = existing
        return existing
    }
    while (partySearches.size >= 16) {
        val eldestKey = partySearches.entries.firstOrNull()?.key ?: break
        partySearches.remove(eldestKey)?.session?.cancel()
    }
    return PartyClientSearch(lifecycleScope, plugins.client, searchPreferences).also { partySearches[key] = it }
}

internal fun MainActivity.phoneQueueOffsetFor(clientId: String): Int =
    phoneQueueOffsets[clientId.ifBlank { "default" }] ?: -1

internal fun MainActivity.setPhoneQueueOffset(clientId: String, offset: Int) {
    val key = clientId.ifBlank { "default" }
    phoneQueueOffsets.remove(key)
    phoneQueueOffsets[key] = offset
    while (phoneQueueOffsets.size > 32) {
        val eldestKey = phoneQueueOffsets.entries.firstOrNull()?.key ?: break
        phoneQueueOffsets.remove(eldestKey)
    }
}

internal var MainActivity.phoneQueueOffset: Int
    get() = phoneQueueOffsets.values.maxOrNull() ?: -1
    set(value) {
        if (value < 0) {
            phoneQueueOffsets.clear()
        } else {
            val it = phoneQueueOffsets.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                if (entry.value >= queue.size) entry.setValue(value)
            }
        }
    }

internal fun MainActivity.partySearchImpl(clientId: String, query: String, append: Boolean = false) {
    val searchState = partySearchFor(clientId)
    val sources = searchState.sources
    searchState.session.search(
        query = query,
        type = "music",
        selected = plugins.state.value.plugins.filter { it.enabled && (sources.isEmpty() || it.id in sources) },
        append = append,
        navigating = false,
        deferSubmission = false,
        initialPage = SearchResultsPage(songs = searchState.results, nextPages = searchState.nextPages),
        onAccepted = {},
    )
}

internal fun MainActivity.changePartySearchSourceImpl(clientId: String, id: String) {
    val searchState = partySearchFor(clientId)
    require(!searchState.busy) { "正在搜索，请稍后再切换音源" }
    if (id.isEmpty()) {
        searchState.sources = emptySet()
    } else {
        val active = plugins.state.value.plugins.firstOrNull { it.id == id && it.enabled } ?: error("这个音源不存在或已停用")
        require(active.capabilities.has("search")) { "这个音源不支持搜索" }
        searchState.sources = if (id in searchState.sources) searchState.sources - id else searchState.sources + id
    }
    searchState.results = emptyList()
    searchState.nextPages = emptyMap()
    if (searchState.term.isNotBlank()) partySearch(clientId, searchState.term)
}

private fun truncateGuestName(raw: String, maxCodePoints: Int = 12): String {
    val text = raw.trim()
    if (text.codePointCount(0, text.length) <= maxCodePoints) return text
    return text.substring(0, text.offsetByCodePoints(0, maxCodePoints))
}

internal fun MainActivity.enqueuePartySongImpl(song: Song, next: Boolean, guest: String, clientId: String = ""): PartyEnqueueResult {
    val cleanGuest = truncateGuestName(guest)
    val wasEmpty = queue.isEmpty()
    val wasFinished = playbackPhase == PlaybackPhase.Finished
    fun result(target: Int, alreadyQueued: Boolean = false): PartyEnqueueResult {
        val id = checkNotNull(ActiveQueue.entryIdAt(target))
        val order = playbackIndices()
        val cursor = order.indexOf(queueIndex)
        val pos = order.indexOf(target)
        val ahead = when {
            wasEmpty || wasFinished -> -1
            playMode == PlaybackMode.REPEAT_ONE && !ActiveQueue.radio -> null
            else -> pos - cursor - 1
        }
        val before = if (ahead != null && ahead >= 0) partyDurationsBefore(queue, order, cursor, listOf(pos))[pos] else null
        val estimate = if (activeMv == null && playbackActive && playbackPhase == PlaybackPhase.Ready) timelineDurationMs else 0L
        val label = partyWaitLabel(ahead, before, estimate, positionMs)
        if (!alreadyQueued) {
            partyRequestNotice = PartyRequestNotice(++partyRequestToken, song.title, song.artist, cleanGuest, next && ahead == 0, label)
        }
        return PartyEnqueueResult(id, ahead, label, alreadyQueued)
    }
    if (wasEmpty) {
        playQueue(listOf(song))
        val id = checkNotNull(ActiveQueue.entryIdAt(0))
        if (cleanGuest.isNotEmpty()) partyRequesters[id] = cleanGuest
        if (clientId.isNotBlank()) partyRequesterClients[id] = clientId
        return result(0)
    }
    if (!wasFinished && queue.getOrNull(queueIndex)?.key == song.key) {
        error("《${song.title}》正在播放中")
    }
    val order = playbackIndices()
    val cursor = order.indexOf(queueIndex)
    val upcomingIndices = if (cursor >= 0) order.drop(cursor + 1) else order
    val existingUpcoming = upcomingIndices.firstOrNull { queue.getOrNull(it)?.key == song.key }
    if (existingUpcoming != null) {
        val existingEntryId = ActiveQueue.entryIdAt(existingUpcoming).orEmpty()
        val existingOwner = partyRequesterClients[existingEntryId].orEmpty()
        if (clientId.isBlank() || existingOwner != clientId) {
            error("《${song.title}》已在待播队列中")
        }
        // A retry must not demote a guest's song or invalidate its withdrawal button.
        if (!next || existingUpcoming == upcomingIndices.first()) return result(existingUpcoming, alreadyQueued = true)
    }
    if (ActiveQueue.personalRadar != null) leavePersonalRadar()
    // When Radio is active and this is a regular guest request (not play-next), place it right after
    // any already-queued guest requests and ahead of auto-appended radio recommendations.
    val radioAnchorIndex = if (ActiveQueue.radio && !next && !wasFinished && queueIndex in queue.indices) {
        var anchor = queueIndex
        for (idx in (queueIndex + 1) until queue.size) {
            val id = ActiveQueue.entryIdAt(idx)
            if (id != null && (id in partyRequesterClients || id in partyRequesters)) {
                anchor = idx
            } else {
                break
            }
        }
        anchor
    } else null
    saveCollectionProgress()
    val target = ActiveQueue.enqueueEntry(
        song,
        next,
        insertAfterIndex = radioAnchorIndex,
        allowCurrentDuplicate = wasFinished,
        promoteIndex = existingUpcoming,
    )
    if (target < 0) {
        error("《${song.title}》正在播放中")
    }
    if (partyRequesters.isNotEmpty() || partyRequesterClients.isNotEmpty()) {
        val activeIds = queue.indices.mapNotNullTo(HashSet()) { ActiveQueue.entryIdAt(it) }
        partyRequesters.keys.retainAll(activeIds)
        partyRequesterClients.keys.retainAll(activeIds)
    }
    val entryId = ActiveQueue.entryIdAt(target).orEmpty()
    if (entryId.isNotEmpty()) {
        if (cleanGuest.isNotEmpty()) partyRequesters[entryId] = cleanGuest else partyRequesters.remove(entryId)
        if (clientId.isNotBlank()) partyRequesterClients[entryId] = clientId else partyRequesterClients.remove(entryId)
    }
    phoneQueueOffsets.remove("party:$clientId")
    clearPreload()
    syncSessionQueueState()
    saveResume()
    if (wasFinished && target >= 0) {
        playAt(target, openPlayer = false)
    }
    return result(target)
}

internal fun isPendingReplacementTaskMessage(message: String): Boolean =
    message.contains("待确认") ||
        message.contains("等待手动确认") ||
        message.contains("请选择覆盖或并存安装")

private fun MainActivity.publishResolvedSyncNotice(notice: tv.prism.sources.SyncRowNotice?) {
    if (notice == null) return
    val keysToUpdate = contentTasks.entries
        .filter { (key, task) ->
            !task.running && (
                key == "sources" ||
                    ((key == "import" || key.startsWith("source:")) && isPendingReplacementTaskMessage(task.message))
                )
        }
        .map { it.key }
    keysToUpdate.forEach { key ->
        val revision = ++contentTaskRevision
        contentTasks[key] = ContentTask(revision, notice.message, running = false, failed = notice.failed)
    }
}

internal fun MainActivity.closePhoneSessions() {
    remoteConfirmation?.onCancel()
    remoteConfirmation = null
    phoneSessions.close()
    if (pluginReplacements.isNotEmpty()) {
        val skippedIds = pluginReplacements.map { it.incoming.id }
        pluginReplacements.clear()
        publishResolvedSyncNotice(
            syncNoticeTracker.recordResolution(
                skippedIds = skippedIds,
                fallbackSummary = "已取消导入，保留原插件",
            ),
        )
    }
}

internal fun MainActivity.showPluginImportImpl(result: SyncResult) {
    status = result.message
    var bytes = pluginReplacements.sumOf { it.incoming.source.toByteArray(Charsets.UTF_8).size }
    val accepted = mutableListOf<tv.prism.sources.PluginReplacement>()
    for (replacement in result.replacements) {
        if (pluginReplacements.any { it.candidates.map { p -> p.id } == replacement.candidates.map { p -> p.id } && it.incoming.source == replacement.incoming.source }) continue
        bytes += replacement.incoming.source.toByteArray(Charsets.UTF_8).size
        if (bytes > Plugins.MAX_PENDING_SCRIPTS) { status += "；待确认文件过多，请分批导入"; break }
        pluginReplacements += replacement
        accepted += replacement
    }
    syncNoticeTracker.recordImportResult(
        result = if (accepted.size == result.replacements.size) result else result.copy(replacements = accepted),
        activePendingIds = pluginReplacements.mapTo(HashSet()) { it.incoming.id },
    )
    if (pluginReplacements.isNotEmpty()) phoneSessions.dialogVisible = false
}

internal fun MainActivity.resolvePluginReplacementImpl(
    id: String,
    action: String,
    targetId: String? = null,
    applyToAll: Boolean = false,
) {
    check(!busy) { "正在处理音源，请稍后" }
    require(action in setOf("replace", "new", "cancel")) { "未知替换操作" }
    val replacement = pluginReplacements.firstOrNull { it.incoming.id == id } ?: error("替换请求已失效，请重新导入")
    require(action != "new" || replacement.allowIndependentInstall) { "音源更新确认不支持并存安装，请选择覆盖更新或取消" }
    if (action == "cancel") {
        val skippedIds: List<String>
        if (applyToAll && pluginReplacements.size > 1) {
            val skippedCount = pluginReplacements.size
            skippedIds = pluginReplacements.map { it.incoming.id }
            pluginReplacements.clear()
            status = "已批量跳过 $skippedCount 个待确认音源，保留原插件"
        } else {
            skippedIds = listOf(replacement.incoming.id)
            pluginReplacements.remove(replacement)
            status = "已取消导入，保留原插件"
        }
        publishResolvedSyncNotice(
            syncNoticeTracker.recordResolution(
                skippedIds = skippedIds,
                fallbackSummary = status,
            ),
        )
        return
    }
    val currentTargetId = if (action == "replace") {
        val chosen = targetId ?: replacement.candidates.singleOrNull()?.id ?: error("请选择已有音源作为替换对象")
        val candidate = replacement.candidates.firstOrNull { it.id == chosen } ?: error("请选择已有音源作为替换对象")
        replacement.replacementBlocker(candidate)?.let { error(it) }
        chosen
    } else null
    pluginReplacements.remove(replacement)
    val batch = mutableListOf(replacement to currentTargetId)
    if (applyToAll && pluginReplacements.isNotEmpty()) {
        for (next in pluginReplacements.toList()) {
            when (action) {
                "replace" -> {
                    val replaceable = next.candidates.filter { next.replacementBlocker(it) == null }
                    if (replaceable.size == 1) {
                        pluginReplacements.remove(next)
                        batch += next to replaceable.single().id
                    }
                }
                "new" -> {
                    if (next.allowIndependentInstall) {
                        pluginReplacements.remove(next)
                        batch += next to null
                    }
                }
            }
        }
    }
    lifecycleScope.launch {
        busy = true
        try {
            if (batch.size == 1) {
                val (singleItem, singleTarget) = batch.single()
                val res = if (action == "new") plugins.installIndependent(singleItem)
                else plugins.confirmReplacement(singleItem, singleTarget!!)
                showPluginImport(res)
                val updatedNotice = syncNoticeTracker.recordResolution(
                    confirmedIds = if (!res.failed) listOf(singleItem.incoming.id) else emptyList(),
                    failedIds = if (res.failed) listOf(singleItem.incoming.id) else emptyList(),
                    fallbackSummary = res.message,
                    fallbackFailed = res.failed,
                )
                publishResolvedSyncNotice(updatedNotice)
            } else {
                var succeeded = 0
                val confirmedIds = mutableListOf<String>()
                val failedIds = mutableListOf<String>()
                val failures = mutableListOf<String>()
                for ((item, itemTarget) in batch) {
                    try {
                        val res = if (action == "new") {
                            plugins.installIndependent(item)
                        } else {
                            plugins.confirmReplacement(item, itemTarget!!)
                        }
                        if (res.failed) {
                            failedIds += item.incoming.id
                            failures += "${item.incoming.displayName}：${res.message}"
                        } else {
                            confirmedIds += item.incoming.id
                            succeeded++
                        }
                        if (res.replacements.isNotEmpty()) showPluginImport(res)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failedIds += item.incoming.id
                        failures += "${item.incoming.displayName}：${e.message ?: "处理失败"}"
                    }
                }
                val verb = if (action == "new") "并存安装" else "覆盖更新"
                val parts = mutableListOf<String>()
                parts += "已批量${verb} $succeeded 个音源"
                if (failures.isNotEmpty()) parts += "失败 ${failures.size} 个（${failures.first()}）"
                if (pluginReplacements.isNotEmpty()) parts += "剩余 ${pluginReplacements.size} 个需单独确认"
                status = parts.joinToString("；")
                val updatedNotice = syncNoticeTracker.recordResolution(
                    confirmedIds = confirmedIds,
                    failedIds = failedIds,
                    fallbackSummary = status,
                    fallbackFailed = failures.isNotEmpty(),
                )
                publishResolvedSyncNotice(updatedNotice)
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
          catch (e: Exception) {
              status = "替换失败：${e.message}"
              val failedIds = batch.map { it.first.incoming.id }
              publishResolvedSyncNotice(
                  syncNoticeTracker.recordResolution(
                      failedIds = failedIds,
                      fallbackSummary = status,
                      fallbackFailed = true,
                  ),
              )
          }
        finally { busy = false }
    }
}

/** A command acknowledgement is separate from the result of its asynchronous work. */
internal fun MainActivity.runContentTaskImpl(key: String, message: String, block: suspend ((String) -> Unit) -> SyncResult): String {
    check(!busy && !restoringBackup && contentTasks.values.none { it.running } && pluginReplacements.isEmpty()) { "请先完成当前操作或音源替换确认" }
    val revision = ++contentTaskRevision
    contentTasks[key] = ContentTask(revision, message)
    busy = true
    lifecycleScope.launch {
        try {
            val result = block { progress ->
                contentTasks[key] = ContentTask(revision, progress)
                status = progress
            }
            showPluginImport(result)
            contentTasks[key] = ContentTask(revision, result.message, running = false, failed = result.failed)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: Exception) {
            val error = e.message ?: "操作失败"
            status = error
            contentTasks[key] = ContentTask(revision, error, running = false, failed = true)
        } finally { busy = false }
    }
    return JSONObject().put("ok", true).put("taskKey", key).put("taskRevision", revision).toString()
}

internal fun MainActivity.currentPhoneQualitiesImpl(): List<String> {
    val stream = playbackSong() ?: return emptyList()
    val streamPlugin = plugins.state.value.plugins.firstOrNull { it.id == stream.pluginId } ?: return emptyList()
    return qualityOptions(streamPlugin, stream).filterNot { it in unsupportedTiers[stream.key].orEmpty() }
}

internal fun MainActivity.phoneSnapshotImpl(
    importTarget: String,
    importCapableCount: Int,
    clientId: String = "",
    forcePartyMode: Boolean = false,
): String = capturePhoneSnapshotEncoderImpl(importTarget, importCapableCount, clientId, forcePartyMode)()

/**
 * Captures an immutable snapshot of Main-thread UI/playback references in < 0.1ms and returns an
 * encoder lambda that builds [JSONObject]/[JSONArray] and serializes the JSON string off-Main on
 * the HTTP worker thread so multi-client 1.2s `/state` polling never steals 16ms UI frames.
 */
internal fun MainActivity.capturePhoneSnapshotEncoderImpl(
    importTarget: String,
    importCapableCount: Int,
    clientId: String = "",
    forcePartyMode: Boolean = false,
): () -> String {
    val effectivePartyMode = forcePartyMode || partyMode
    val pluginsRef = plugins
    val sourceState = pluginsRef.state.value
    val libraryState = library.state.value
    val queueSnap = queue
    val queueIndexSnap = queueIndex
    val shuffled = if (playMode == PlaybackMode.SHUFFLE && !ActiveQueue.radio) ActiveQueue.order.indices else null
    val offsetSnap = phoneQueueOffsetFor(if (effectivePartyMode) "party:$clientId" else clientId)
    val current = queueSnap.getOrNull(queueIndexSnap)
    val stream = playbackSong()
    val qualities = currentPhoneQualities()
    val shelves = tv.prism.ui.home.homeSectionOptions

    val activeMvActive = activeMv != null
    val mvResolvingSnap = !effectivePartyMode && !activeMvActive && mvController.mvResolving
    val currentMvSong = activeMvSong ?: current
    val mvState = if (activeMvActive) mvRemote?.read() else null
    val hostLabel = tv.prism.ui.resolveHostDeviceLabel(this)
    val playingSnap = mvState?.playing
        ?: (if (resolving?.isActive == true) effectivePlayIntent() else (playing && playbackState != Player.STATE_ENDED))
    val positionSnap = mvState?.position ?: positionMs
    val durationSnap = if (activeMvActive) mvState?.duration ?: 0L else timelineDurationMs
    val qualitySnap = playingQuality.ifBlank { if (playbackPhase.loading) "" else tierFor(stream) }
    val streamFormatSnap = streamFormat
    val streamTitleSnap = if (activeMvActive) "" else liveStreamTitle
    val modeSnap = playMode.id
    val radioActiveSnap = ActiveQueue.radio
    val favoriteSnap = current != null && libraryState.favorites.any { it.key == current.key }
    val phaseSnap = playbackPhase
    val advancingSnap = mvState?.advancing ?: (playbackPhase == PlaybackPhase.Ready && playbackActive && !activeMvActive)
    val seekableSnap = mvState?.seekable ?: streamSeekable
    val hasMvSnap = current != null && current.hasMv &&
        sourceState.plugins.any { it.id == current.pluginId && it.enabled && it.capabilities.has("mvSource") }
    val mvTitleSnap = if (activeMvActive) currentMvSong?.title.orEmpty() else ""
    val mvArtistSnap = if (activeMvActive) currentMvSong?.artist.orEmpty() else ""
    val mvSongKeySnap = if (activeMvActive) currentMvSong?.key.orEmpty() else ""
    val mvQualitySnap = mvState?.quality.orEmpty()
    val mvLoopSnap = mvState?.loopOne == true
    val mvSpeedSnap = mvState?.speed ?: 1f
    val mvFillSnap = mvState?.fillScreen == true
    val mvCanPrevSnap = mvState?.canPrev == true
    val mvCanNextSnap = mvState?.canNext == true
    val mvStatusSnap = if (mvState != null) when {
        mvState.error.isNotBlank() -> "MV 播放失败：${mvState.error}"
        mvState.ended -> "MV 播放结束"
        mvState.buffering -> "MV 缓冲中…"
        mvState.playing -> "正在观看 MV"
        else -> "MV 已暂停"
    } else ""
    val partyRequestersSnap = if (partyRequesters.isEmpty()) emptyMap() else partyRequesters.toMap()
    val partyRequesterClientsSnap = if (partyRequesterClients.isEmpty()) emptyMap() else partyRequesterClients.toMap()
    val radarSnap = ActiveQueue.personalRadar
    val personalRadarActiveSnap = radarSnap?.hasMore == true
    val personalRadarSourceSnap = radarSnap?.sourceName.orEmpty()
    val personalRadarLoadingSnap = personalRadarLoading
    val queueEntryIdsSnap = ActiveQueue.entryIds

    val showMiniLyricsSnap = showMiniLyrics
    val themeSnap = theme
    val reduceMotionSnap = reduceMotion
    val autoSourceFallbackSnap = autoSourceFallback
    val preferredQualitySnap = quality
    val lyricFontLevelSnap = lyricFontLevel
    val subLyricsSnap = subLyrics
    val hideHeadingSnap = hideHeading
    val lyricPluginSearchSnap = lyricPluginSearch
    val lyricOverrideSnap = lyricSourceOverride.takeIf { lyricOverrideKey == stream?.key }
    val lyricActiveSnap = lyricActiveSource.takeIf { lyricSongKey == stream?.key }.orEmpty()
    val lyricLabelSnap = lyricSourceLabel.takeIf { lyricSongKey == stream?.key }.orEmpty()
    val lyricProbesSnap = if (!effectivePartyMode && lyricProbeKey == stream?.key)
        lyricProbes.mapValues { it.value.state.name } else emptyMap()
    val lyricLrclibSnap = lyricLrclib
    val lyricKugouSnap = lyricKugou
    val lyricNeteaseSnap = lyricNetease
    val pluginWorkerLimitSnap = pluginWorkerLimit
    val automaticWorkersSnap = cachedAutomaticWorkers
    val recommendationSourceSnap = Discovery.select(sourceState.plugins, recommendationPluginId) { it.recommendations }?.id.orEmpty()
    val chartSourceSnap = Discovery.select(sourceState.plugins, chartPluginId) { it.charts }?.id.orEmpty()
    val radioSourcesSnap = resolveEffectiveRadioSources(radioSourceIds, sourceState.plugins)
    val hiddenShelvesSnap = homeShelfHidden.toSet()
    val oledPixelShiftSnap = oledPixelShift
    val galleryStyleSnap = galleryStyle
    val playerIdleEnabledSnap = playerIdleEnabled
    val playerIdleMinutesSnap = playerIdleMinutes
    val playerIdleActionSnap = playerIdleAction
    val autoResumeSnap = autoResume
    val loudnessNormalizationSnap = loudnessNormalization
    val loudnessTargetLufsSnap = loudnessTargetLufs
    val autoUpdateSubscriptionsSnap = autoUpdateSubscriptions
    val customThemeUnlockedSnap = customThemeUnlocked
    val customThemeHueSnap = customThemeHue
    val developerModeSnap = developerMode
    val firstReplacementSnap = pluginReplacements.firstOrNull()
    val replacementTotalCountSnap = pluginReplacements.size
    val healthByIdSnap = RuntimeDiagnostics.pluginHealth.value

    val searchTypeSnap: String
    val searchTermSnap: String
    val searchGenSnap: Int
    val searchRunningSnap: Boolean
    val searchHasMoreSnap: Boolean
    val searchSongsSnap: List<Song>
    val searchEntitiesSnap: List<SearchEntity>
    val searchChoicesSnap: List<Pair<String, String>>
    val searchSourcesSnap: Set<String>
    val searchErrorSnap: String
    if (effectivePartyMode) {
        val ps = peekPartySearch(clientId)
        searchTypeSnap = "music"
        searchTermSnap = ps?.term.orEmpty()
        searchGenSnap = ps?.session?.generation ?: 0
        searchRunningSnap = ps?.session?.isRunning == true
        searchHasMoreSnap = ps?.nextPages?.isNotEmpty() == true
        searchSongsSnap = ps?.results.orEmpty()
        searchEntitiesSnap = emptyList()
        searchChoicesSnap = listOf("music" to "歌曲")
        searchSourcesSnap = ps?.sources?.toSet().orEmpty()
        searchErrorSnap = ps?.failureSummary.orEmpty()
    } else {
        searchTypeSnap = searchType
        searchTermSnap = searchTerm
        searchGenSnap = searchSession.generation
        searchRunningSnap = searchSession.isRunning
        searchHasMoreSnap = hasMore
        searchSongsSnap = results
        searchEntitiesSnap = entities
        searchChoicesSnap = searchTypeChoices(sourceState.plugins.filter { it.enabled })
        searchSourcesSnap = searchSources.toSet()
        searchErrorSnap = searchViewModel.state.value.failureSummary
    }

    // Reuse the host's hot lists only. Opening tabs on the phone must not start plugin calls.
    val hotSnap = if (effectivePartyMode || hotSearchCache.isEmpty()) emptyMap() else {
        val prefix = SearchSuggestions.hotPrefix(sourceState.pluginSignature, searchSourcesSnap)
        val now = System.currentTimeMillis()
        searchChoicesSnap.mapNotNull { (type, _) ->
            hotSearchCache["$prefix:$type"]?.takeIf { now - it.first in 0 until SearchSuggestions.HOT_TTL_MS }
                ?.let { type to it.second.take(8) }
        }.toMap()
    }
    val statusSnap = if (effectivePartyMode) "" else status
    val pageSnap = page
    val playerOpenSnap = playerOpen
    val busySnap = busy
    val restoringSnap = restoringBackup
    val restoreMessageSnap = if (effectivePartyMode) "" else restoreMessage
    val restoreFailedSnap = if (effectivePartyMode) false else restoreFailed
    val tasksSnap = if (effectivePartyMode || contentTasks.isEmpty()) emptyMap() else contentTasks.toMap()
    val memoRef = phoneSnapshotMemo

    return {
        synchronized(memoRef) {
            val order = shuffled ?: queueSnap.indices.toList()
            PhoneRemoteSnapshot(memoRef).apply {
                playback(
                    queue = queueSnap, queueIndex = queueIndexSnap, order = order, offset = offsetSnap,
                    stream = stream, playing = playingSnap, position = positionSnap, duration = durationSnap,
                    quality = qualitySnap, streamFormat = streamFormatSnap, streamTitle = streamTitleSnap,
                    mode = modeSnap, radioActive = radioActiveSnap,
                    favorite = favoriteSnap, qualities = qualities, phase = phaseSnap, advancing = advancingSnap,
                    seekable = seekableSnap, hasMv = hasMvSnap, mvActive = activeMvActive, mvResolving = mvResolvingSnap,
                    mvTitle = mvTitleSnap, mvArtist = mvArtistSnap, mvSongKey = mvSongKeySnap,
                    mvQuality = mvQualitySnap, mvLoop = mvLoopSnap, mvSpeed = mvSpeedSnap,
                    mvFill = mvFillSnap, mvCanPrev = mvCanPrevSnap, mvCanNext = mvCanNextSnap,
                    mvStatus = mvStatusSnap, partyMode = effectivePartyMode, clientId = clientId,
                    partyRequesters = partyRequestersSnap, partyRequesterClients = partyRequesterClientsSnap,
                    personalRadarActive = personalRadarActiveSnap, personalRadarSource = personalRadarSourceSnap,
                    personalRadarLoading = personalRadarLoadingSnap, queueEntryIds = queueEntryIdsSnap,
                )
                if (!effectivePartyMode && !activeMvActive && current != null) {
                    lyricSources(lyricOverrideSnap, lyricActiveSnap, lyricLabelSnap, lyricProbesSnap)
                }
                preferences(
                    miniLyrics = showMiniLyricsSnap, theme = themeSnap, reduceMotion = reduceMotionSnap,
                    autoSourceFallback = autoSourceFallbackSnap, preferredQuality = preferredQualitySnap,
                    lyricFontLevel = lyricFontLevelSnap, subLyrics = subLyricsSnap,
                    lyricPluginSearch = lyricPluginSearchSnap,
                    hideHeading = hideHeadingSnap, lyricLrclib = lyricLrclibSnap,
                    lyricKugou = lyricKugouSnap, lyricNetease = lyricNeteaseSnap,
                    pluginWorkerLimit = pluginWorkerLimitSnap, automaticWorkers = automaticWorkersSnap,
                    recommendationSource = recommendationSourceSnap, chartSource = chartSourceSnap,
                    shelves = shelves, hiddenShelves = hiddenShelvesSnap,
                    radioSources = radioSourcesSnap,
                    oledPixelShift = oledPixelShiftSnap, galleryStyle = galleryStyleSnap,
                    playerIdleEnabled = playerIdleEnabledSnap,
                    playerIdleMinutes = playerIdleMinutesSnap, playerIdleAction = playerIdleActionSnap,
                    partyMode = effectivePartyMode, autoResume = autoResumeSnap,
                    loudnessNormalization = loudnessNormalizationSnap,
                    loudnessTargetLufs = loudnessTargetLufsSnap,
                    autoUpdateSubscriptions = autoUpdateSubscriptionsSnap,
                    customThemeUnlocked = customThemeUnlockedSnap, customThemeHue = customThemeHueSnap,
                    developerMode = developerModeSnap,
                )
                sources(
                    pluginsRef,
                    importTarget,
                    importCapableCount,
                    firstReplacementSnap,
                    partyMode = effectivePartyMode,
                    healthById = healthByIdSnap,
                    replacementTotalCount = replacementTotalCountSnap,
                )
                search(
                    type = searchTypeSnap, term = searchTermSnap, generation = searchGenSnap,
                    running = searchRunningSnap, hasMore = searchHasMoreSnap,
                    songs = searchSongsSnap, entities = searchEntitiesSnap,
                    currentKey = current?.key, choices = searchChoicesSnap,
                    sources = searchSourcesSnap, error = searchErrorSnap, hot = hotSnap,
                    queue = queueSnap, order = if (effectivePartyMode) emptyList() else order, queueIndex = queueIndexSnap,
                    queueEntryIds = queueEntryIdsSnap,
                )
                activity(
                    status = statusSnap, page = pageSnap, playerOpen = playerOpenSnap,
                    busy = busySnap, restoring = restoringSnap,
                    restoreMessage = restoreMessageSnap, restoreFailed = restoreFailedSnap,
                    tasks = tasksSnap, hostLabel = hostLabel,
                )
            }.encode()
        }
    }
}

internal fun MainActivity.startPhoneSearch(
    clientId: String, party: Boolean, query: String, navigating: Boolean = false,
    type: String = searchType, selected: Set<String>? = null,
) {
    if (party) {
        if (selected != null) partySearchFor(clientId).sources = selected
        return partySearch(clientId, query)
    }
    check(contentTasks.values.none { it.running }) { "请等待当前导入或音源操作完成" }
    if (selected != null) {
        searchType = type
        searchSources = selected
        selected.singleOrNull()?.let { selectedPlugin = it }
    }
    searchViewModel.editDraft(query)
    playerOpen = false
    page = "search"
    search(query, navigating = navigating)
}

internal fun MainActivity.loadMorePhoneSearch(clientId: String, party: Boolean) {
    if (party) {
        val ps = partySearchFor(clientId)
        check(!ps.busy && ps.nextPages.isNotEmpty()) { "当前无法加载更多" }
        partySearch(clientId, ps.term, append = true)
    } else {
        check(!searchBusy && hasMore) { "当前无法加载更多" }
        search(searchTerm, append = true, focusResults = false)
    }
}

// Validate the entire phone draft before applying any filter to the host's search.
internal fun MainActivity.submitPhoneSearch(clientId: String, party: Boolean, request: JSONObject): Int {
    require(request.opt("party") == party) { "点歌模式已变化，请重新搜索" }
    val term = (request.opt("query") as? String)?.trim().orEmpty()
    require(term.length in 1..120) { "请输入有效的搜索内容" }
    val type = request.getString("type")
    val active = plugins.state.value.plugins.filter { it.enabled && it.capabilities.has("search") }
    val ids = request.getJSONArray("sources")
    require(ids.length() <= active.size) { "音源已变化，请重新选择" }
    val selected = (0 until ids.length()).map { ids.getString(it) }.toSet()
    require(selected.all { id -> active.any { it.id == id } }) { "音源已变化，请重新选择" }
    val scope = active.filter { selected.isEmpty() || it.id in selected }
    require((!party || type == "music") && scope.isNotEmpty() && searchTypeChoices(scope).any { it.first == type }) {
        "当前音源不支持此分类"
    }
    val guest = if (party) partySearchFor(clientId) else null
    val session = guest?.session ?: searchSession
    if (request.has("more")) {
        check(session.generation == request.getInt("more") && type == (if (party) "music" else searchType) &&
            (guest?.term ?: searchTerm) == term && (guest?.sources ?: searchSources) == selected) {
            "搜索结果已更新，请重新搜索"
        }
        loadMorePhoneSearch(clientId, party)
    } else {
        startPhoneSearch(clientId, party, term, request.optBoolean("navigating"), type, selected)
    }
    return session.generation
}

internal fun MainActivity.changePhoneSearchTypeImpl(type: String) {
    val host = tv.prism.ui.resolveHostDeviceLabel(this)
    require(!searchBusy) { "${host}正在搜索，稍后再改筛选" }
    val choices = searchTypeChoices(plugins.state.value.plugins.filter { it.enabled })
    require(choices.any { it.first == type }) { "没有已启用的音源支持这种搜索" }
    if (searchType == type) return
    searchType = type
    searchViewModel.clearResults()
    searchViewModel.state.value.draft.takeIf { it.isNotBlank() }?.let { search(it, navigating = true) }
}

internal fun MainActivity.changePhoneSearchSourceImpl(id: String) {
    val host = tv.prism.ui.resolveHostDeviceLabel(this)
    require(!searchBusy) { "${host}正在搜索，稍后再改筛选" }
    if (id.isEmpty()) {
        searchSources = emptySet()
    } else {
        val active = plugins.state.value.plugins.firstOrNull { it.id == id && it.enabled }
            ?: error("这个音源不存在或已停用")
        require(active.capabilities.has("search")) { "这个音源不支持搜索" }
        searchSources = if (id in searchSources) searchSources - id else searchSources + id
        selectedPlugin = active.id
    }
    searchViewModel.clearResults()
    searchViewModel.state.value.draft.takeIf { it.isNotBlank() }?.let { search(it, navigating = true) }
}

internal suspend fun MainActivity.requestCredentialBackupImpl() {
    val host = tv.prism.ui.resolveHostDeviceLabel(this)
    val decision = kotlinx.coroutines.CompletableDeferred<Boolean>()
    withContext(Dispatchers.Main) {
        check(!busy && !restoringBackup && remoteConfirmation == null) { "请先在${host}完成当前确认或操作" }
        remoteConfirmation = RemoteConfirmationRequest.CredentialBackup(decision)
        status = "手机请求导出含凭据的备份，请在${host}确认"
    }
    val approved = try {
        kotlinx.coroutines.withTimeoutOrNull(25_000L) { decision.await() }
    } finally {
        withContext(Dispatchers.Main) {
            if ((remoteConfirmation as? RemoteConfirmationRequest.CredentialBackup)?.decision === decision) {
                remoteConfirmation = null
            }
        }
    }
    when (approved) {
        null -> {
            withContext(Dispatchers.Main) { status = "等待${host}确认导出凭据超时" }
            error("等待${host}确认超时，请在${host}按确认后重试")
        }
        false -> {
            withContext(Dispatchers.Main) { status = "已在${host}取消导出敏感凭据" }
            error("已在${host}取消导出敏感凭据")
        }
        true -> {
            withContext(Dispatchers.Main) { status = "已确认导出含凭据的备份" }
        }
    }
}

// Only one upload may own the staging file and confirmation slot at a time.
private val parsingBackup = java.util.concurrent.atomic.AtomicBoolean()

internal suspend fun MainActivity.requestPhoneBackupRestoreImpl(value: java.io.Reader): String {
    val host = tv.prism.ui.resolveHostDeviceLabel(this)
    check(parsingBackup.compareAndSet(false, true)) { "正在读取备份，请稍候" }
    var pending: LibraryDocument? = null
    try {
        fun checkAvailable() {
            check(!partyMode) { "聚会点歌模式已开启，禁止恢复备份" }
            check(!busy && !restoringBackup && pluginReplacements.isEmpty() && remoteConfirmation == null) {
                "请先完成当前音源或确认操作"
            }
        }
        withContext(Dispatchers.Main) { checkAvailable() }
        val root = withContext(Dispatchers.IO) {
            readLibraryDocument(value, cacheDir).also { pending = it }
        }
        val parsed = root.header
        require(parsed.optString("app") == "PrismAura") { "这不是 PrismAura 的备份文件" }
        require(parsed.optInt("format", 0) in 1..1) { "备份格式版本不受支持" }
        val pluginCount = parsed.getJSONObject("plugins").getJSONArray("plugins").length()
        val summary = "包含收藏 ${root.library.favorites.size} 首、歌单 ${root.library.playlists.size} 个、音源 $pluginCount 个。"
        return withContext(Dispatchers.Main) {
            checkAvailable()
            restoreFailed = false
            restoreMessage = "请在${host}确认恢复备份…"
            status = "手机请求恢复备份，请在${host}确认"
            remoteConfirmation = RemoteConfirmationRequest.Restore(
                summary = summary,
                approveAction = {
                    remoteConfirmation = null
                    applyPhoneBackup(root)
                },
                cancelAction = {
                    root.close()
                    remoteConfirmation = null
                    restoreFailed = false
                    restoreMessage = "已在${host}取消恢复备份"
                    status = "已取消恢复备份"
                },
            )
            pending = null
            "请在${host}确认恢复备份"
        }
    } finally {
        parsingBackup.set(false)
        pending?.close()
    }
}

internal fun MainActivity.applyPhoneBackup(root: LibraryDocument) {
    val host = tv.prism.ui.resolveHostDeviceLabel(this)
    if (busy || restoringBackup || pluginReplacements.isNotEmpty() || partyMode) {
        root.close()
        restoreFailed = true
        restoreMessage = "当前无法恢复，请稍后重试"
        status = restoreMessage
        return
    }
    restoringBackup = true
    busy = true
    restoreFailed = false
    restoreMessage = "正在恢复曲库、音源与设置…"
    phoneSessions.closeForm()
    lifecycleScope.launch {
        try {
            withContext(Dispatchers.IO) { LibraryBackup.apply(this@applyPhoneBackup, library, plugins, root) }
            collectionProgress.clearAll()
            reloadBackedState()
            restoreMessage = "备份恢复完成，${host}已应用曲库、音源与设置。"
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            runCatching { reloadBackedState() }
            restoreFailed = true
            restoreMessage = "恢复未完成：${error.message ?: "未知错误"}。部分数据可能已更新。"
        } finally {
            restoringBackup = false
            busy = false
            status = restoreMessage
        }
    }.invokeOnCompletion { root.close() }
}

internal suspend fun MainActivity.importMusicFreePhoneBackupImpl(raw: String): MusicFreeImportResult {
    check(!restoringBackup && !busy && contentTasks.values.none { it.running } && pluginReplacements.isEmpty()) {
        "请先完成当前音源或备份操作"
    }
    restoringBackup = true
    busy = true
    restoreFailed = false
    restoreMessage = "正在导入 MusicFree 备份…"
    phoneSessions.closeForm()
    var completed = false
    return try {
        val installedPlugins = plugins.state.value.plugins
        val result = withContext(Dispatchers.IO) {
            MusicFreeBackup.importInto(library, installedPlugins, raw)
        }
        restoreMessage = result.summaryMessage()
        completed = true
        result
    } catch (error: kotlinx.coroutines.CancellationException) {
        restoreFailed = true
        restoreMessage = "导入 MusicFree 备份已取消或超时"
        completed = true
        throw error
    } catch (error: Exception) {
        restoreFailed = true
        restoreMessage = "导入 MusicFree 备份失败：${error.message ?: "未知错误"}"
        completed = true
        throw error
    } finally {
        if (!completed) {
            restoreFailed = true
            restoreMessage = "导入 MusicFree 备份未完成"
        }
        restoringBackup = false
        busy = false
        status = restoreMessage
    }
}
