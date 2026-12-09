@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package tv.prism

import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import tv.prism.catalog.Discovery
import tv.prism.catalog.SearchResultsPage
import tv.prism.diagnostics.RuntimeDiagnostics
import tv.prism.library.LibraryBackup
import tv.prism.library.MusicFreeBackup
import tv.prism.library.MusicFreeImportResult
import tv.prism.library.Song
import tv.prism.playback.ActiveQueue
import tv.prism.playback.PlaybackPhase
import tv.prism.playback.qualityOptions
import tv.prism.remote.ContentTask
import tv.prism.remote.PhoneRemoteSnapshot
import tv.prism.sources.Plugins
import tv.prism.sources.SyncResult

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
        plugins.state.value.plugins.firstOrNull { it.id == id && it.enabled } ?: error("这个音源不存在或已停用")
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

internal fun MainActivity.enqueuePartySongImpl(song: Song, next: Boolean, guest: String, clientId: String = "") {
    if (ActiveQueue.radio) leaveRadio()
    if (ActiveQueue.personalRadar != null) leavePersonalRadar()
    val cleanGuest = truncateGuestName(guest, 12)
    if (partyRequesters.size > 128 || partyRequesterClients.size > 128) {
        val activeIds = queue.indices.mapNotNullTo(HashSet()) { ActiveQueue.entryIdAt(it) }
        partyRequesters.keys.retainAll(activeIds)
        partyRequesterClients.keys.retainAll(activeIds)
    }
    val wasEmpty = queue.isEmpty()
    val wasFinished = playbackPhase == PlaybackPhase.Finished
    if (wasEmpty) {
        playQueue(listOf(song))
        ActiveQueue.entryIdAt(0)?.let { entryId ->
            if (cleanGuest.isNotEmpty()) partyRequesters[entryId] = cleanGuest else partyRequesters.remove(entryId)
            if (clientId.isNotBlank()) partyRequesterClients[entryId] = clientId else partyRequesterClients.remove(entryId)
        }
        partyRequestNotice = PartyRequestNotice(++partyRequestToken, song.title, song.artist, cleanGuest, next = false)
        return
    }
    val target = ActiveQueue.enqueueEntry(song, next)
    if (target < 0) {
        error("《${song.title}》正在播放中")
    }
    if (partyRequesters.isNotEmpty() || partyRequesterClients.isNotEmpty()) {
        val activeIds = queue.indices.mapNotNullTo(HashSet()) { ActiveQueue.entryIdAt(it) }
        partyRequesters.keys.retainAll(activeIds)
        partyRequesterClients.keys.retainAll(activeIds)
    }
    ActiveQueue.entryIdAt(target)?.let { entryId ->
        if (cleanGuest.isNotEmpty()) partyRequesters[entryId] = cleanGuest else partyRequesters.remove(entryId)
        if (clientId.isNotBlank()) partyRequesterClients[entryId] = clientId else partyRequesterClients.remove(entryId)
    }
    clearPreload()
    syncSessionQueueState()
    saveResume()
    if (wasFinished && target >= 0) {
        playAt(target, openPlayer = false)
    }
    partyRequestNotice = PartyRequestNotice(++partyRequestToken, song.title, song.artist, cleanGuest, next = next)
}

internal fun MainActivity.closePhoneSessions() {
    remoteConfirmation?.onCancel()
    remoteConfirmation = null
    phoneSessions.close()
    pluginReplacements.clear()
}

internal fun MainActivity.showPluginImportImpl(result: SyncResult) {
    status = result.message
    var bytes = pluginReplacements.sumOf { it.incoming.source.toByteArray(Charsets.UTF_8).size }
    for (replacement in result.replacements) {
        if (pluginReplacements.any { it.candidates.map { p -> p.id } == replacement.candidates.map { p -> p.id } && it.incoming.source == replacement.incoming.source }) continue
        bytes += replacement.incoming.source.toByteArray(Charsets.UTF_8).size
        if (bytes > Plugins.MAX_PENDING_SCRIPTS) { status += "；待确认文件过多，请分批导入"; break }
        pluginReplacements += replacement
    }
    if (pluginReplacements.isNotEmpty()) phoneSessions.dialogVisible = false
}

internal fun MainActivity.resolvePluginReplacementImpl(id: String, action: String, targetId: String? = null) {
    check(!busy) { "正在处理音源，请稍后" }
    val replacement = pluginReplacements.firstOrNull { it.incoming.id == id } ?: error("替换请求已失效，请重新导入")
    pluginReplacements.remove(replacement)
    if (action == "cancel") { status = "已取消导入，保留原插件"; return }
    lifecycleScope.launch {
        busy = true
        try {
            showPluginImport(if (action == "new") plugins.installIndependent(replacement)
                else plugins.confirmReplacement(replacement, targetId ?: replacement.candidates.single().id))
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
          catch (e: Exception) { status = "替换失败：${e.message}" }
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
): String {
    val effectivePartyMode = forcePartyMode || partyMode
    val sourceState = plugins.state.value
    val libraryState = library.state.value
    val current = queue.getOrNull(queueIndex)
    val stream = playbackSong()
    val qualities = currentPhoneQualities()
    val shelves = tv.prism.ui.home.homeSectionOptions

    val currentMvSong = activeMvSong ?: current
    val mvState = if (activeMv != null) mvRemote?.read() else null
    val hostLabel = tv.prism.ui.resolveHostDeviceLabel(this)
    return PhoneRemoteSnapshot(phoneSnapshotMemo).apply {
        playback(
            queue = queue, queueIndex = queueIndex, order = playbackIndices(), offset = phoneQueueOffsetFor(clientId),
            stream = stream,
            playing = mvState?.playing ?: (playing && playbackState != Player.STATE_ENDED),
            position = mvState?.position ?: positionMs,
            duration = mvState?.duration ?: durationMs,
            quality = playingQuality.ifBlank { tierFor(stream) },
            streamFormat = streamFormat, mode = playMode.id, radioActive = ActiveQueue.radio,
            favorite = current != null && libraryState.favorites.any { it.key == current.key },
            qualities = qualities, phase = playbackPhase,
            advancing = mvState?.advancing ?: (playbackPhase == PlaybackPhase.Ready && playbackActive && activeMv == null),
            seekable = mvState?.seekable ?: streamSeekable,
            hasMv = current != null && current.hasMv && sourceState.plugins.any { it.id == current.pluginId && it.enabled && it.capabilities.has("mvSource") },
            mvActive = activeMv != null,
            mvTitle = if (activeMv != null) currentMvSong?.title.orEmpty() else "",
            mvArtist = if (activeMv != null) currentMvSong?.artist.orEmpty() else "",
            mvSongKey = if (activeMv != null) currentMvSong?.key.orEmpty() else "",
            mvQuality = mvState?.quality.orEmpty(),
            mvLoop = mvState?.loopOne == true,
            mvSpeed = mvState?.speed ?: 1f,
            mvFill = mvState?.fillScreen == true,
            mvCanPrev = mvState?.canPrev == true,
            mvCanNext = mvState?.canNext == true,
            mvStatus = if (mvState != null) when {
                mvState.error.isNotBlank() -> "MV 播放失败：${mvState.error}"
                mvState.ended -> "MV 播放结束"
                mvState.buffering -> "MV 缓冲中…"
                mvState.playing -> "正在观看 MV"
                else -> "MV 已暂停"
            } else "",
            partyMode = effectivePartyMode,
            clientId = clientId,
            partyRequesters = partyRequesters.toMap(),
            partyRequesterClients = partyRequesterClients.toMap(),
            personalRadarActive = ActiveQueue.personalRadar?.hasMore == true,
            personalRadarSource = ActiveQueue.personalRadar?.sourceName.orEmpty(),
            personalRadarLoading = personalRadarLoading,
            queueEntryIds = queue.indices.map { ActiveQueue.entryIdAt(it) ?: queue[it].key },
        )
        preferences(
            miniLyrics = showMiniLyrics, theme = theme, reduceMotion = reduceMotion,
            autoSourceFallback = autoSourceFallback, preferredQuality = quality,
            lyricFontLevel = lyricFontLevel, subLyrics = subLyrics,
            hideHeading = hideHeading, lyricLrclib = lyricLrclib, lyricKugou = lyricKugou, lyricNetease = lyricNetease,
            pluginWorkerLimit = pluginWorkerLimit, automaticWorkers = cachedAutomaticWorkers,
            recommendationSource = Discovery.select(sourceState.plugins, recommendationPluginId) { it.recommendations }?.id.orEmpty(),
            chartSource = Discovery.select(sourceState.plugins, chartPluginId) { it.charts }?.id.orEmpty(),
            shelves = shelves, hiddenShelves = homeShelfHidden,
            oledPixelShift = oledPixelShift, playerIdleEnabled = playerIdleEnabled,
            playerIdleMinutes = playerIdleMinutes,
            playerIdleAction = playerIdleAction, partyMode = effectivePartyMode,
            autoResume = autoResume,
            autoUpdateSubscriptions = autoUpdateSubscriptions,
            customThemeUnlocked = customThemeUnlocked,
            customThemeHue = customThemeHue,
            developerMode = developerMode,
        )
        sources(
            plugins,
            importTarget,
            importCapableCount,
            pluginReplacements.firstOrNull(),
            partyMode = effectivePartyMode,
            healthById = RuntimeDiagnostics.pluginHealth.value,
        )
        if (effectivePartyMode) {
            val ps = peekPartySearch(clientId)
            search(
                type = "music", term = ps?.term.orEmpty(), generation = ps?.session?.generation ?: 0,
                running = ps?.session?.isRunning == true, hasMore = ps?.nextPages?.isNotEmpty() == true,
                songs = ps?.results.orEmpty(), entityCount = 0,
                currentKey = current?.key, choices = listOf("music" to "歌曲"),
                sources = ps?.sources.orEmpty(),
                error = ps?.failureSummary.orEmpty(),
            )
        } else {
            search(
                type = searchType, term = searchTerm, generation = searchSession.generation,
                running = searchSession.isRunning, hasMore = hasMore, songs = results, entityCount = entities.size,
                currentKey = current?.key, choices = searchTypeChoices(sourceState.plugins.filter { it.enabled }),
                sources = searchSources,
                error = searchViewModel.state.value.failureSummary,
            )
        }
        activity(
            status = if (effectivePartyMode) "" else status,
            page = page,
            playerOpen = playerOpen,
            busy = busy,
            restoring = restoringBackup,
            restoreMessage = if (effectivePartyMode) "" else restoreMessage,
            restoreFailed = if (effectivePartyMode) false else restoreFailed,
            tasks = if (effectivePartyMode) emptyMap() else contentTasks,
            hostLabel = hostLabel,
        )
    }.encode()
}

internal fun MainActivity.changePhoneSearchTypeImpl(type: String) {
    val host = tv.prism.ui.resolveHostDeviceLabel(this)
    require(!busy) { "${host}正在搜索，稍后再改筛选" }
    val choices = searchTypeChoices(plugins.state.value.plugins.filter { it.enabled })
    require(choices.any { it.first == type }) { "没有已启用的音源支持这种搜索" }
    if (searchType == type) return
    searchType = type
    searchViewModel.clearResults()
    searchViewModel.state.value.draft.takeIf { it.isNotBlank() }?.let { search(it, navigating = true) }
}

internal fun MainActivity.changePhoneSearchSourceImpl(id: String) {
    val host = tv.prism.ui.resolveHostDeviceLabel(this)
    require(!busy) { "${host}正在搜索，稍后再改筛选" }
    if (id.isEmpty()) {
        searchSources = emptySet()
    } else {
        val active = plugins.state.value.plugins.firstOrNull { it.id == id && it.enabled }
            ?: error("这个音源不存在或已停用")
        searchSources = if (id in searchSources) searchSources - id else searchSources + id
        selectedPlugin = active.id
    }
    searchViewModel.clearResults()
    searchViewModel.state.value.draft.takeIf { it.isNotBlank() }?.let { search(it, navigating = true) }
}

internal suspend fun MainActivity.requestCredentialBackupImpl(): String {
    val host = tv.prism.ui.resolveHostDeviceLabel(this)
    val decision = kotlinx.coroutines.CompletableDeferred<Boolean>()
    withContext(Dispatchers.Main) {
        check(!busy && !restoringBackup && remoteConfirmation == null) { "请先在${host}完成当前确认或操作" }
        remoteConfirmation = MainActivity.RemoteConfirmationRequest.CredentialBackup(decision)
        status = "手机请求导出含凭据的备份，请在${host}确认"
    }
    val approved = try {
        kotlinx.coroutines.withTimeoutOrNull(25_000L) { decision.await() }
    } finally {
        withContext(Dispatchers.Main) {
            if ((remoteConfirmation as? MainActivity.RemoteConfirmationRequest.CredentialBackup)?.decision === decision) {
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
            return withContext(Dispatchers.IO) {
                LibraryBackup.build(this@requestCredentialBackupImpl, library, plugins, includeCredentials = true).toString()
            }
        }
    }
}

internal suspend fun MainActivity.confirmRemoteImportSourceImpl(target: String, detail: String): Boolean {
    val host = tv.prism.ui.resolveHostDeviceLabel(this)
    val decision = kotlinx.coroutines.CompletableDeferred<Boolean>()
    withContext(Dispatchers.Main) {
        check(remoteConfirmation == null) { "请先在${host}完成当前确认操作" }
        remoteConfirmation = MainActivity.RemoteConfirmationRequest.ImportSource(target, detail, decision)
        status = "手机请求导入音源「$target」，请在${host}确认"
    }
    val approved = try {
        kotlinx.coroutines.withTimeoutOrNull(60_000L) { decision.await() }
    } finally {
        withContext(Dispatchers.Main) {
            if ((remoteConfirmation as? MainActivity.RemoteConfirmationRequest.ImportSource)?.decision === decision) {
                remoteConfirmation = null
            }
        }
    }
    return approved == true
}

internal suspend fun MainActivity.requestPhoneBackupRestoreImpl(value: String): String {
    val host = tv.prism.ui.resolveHostDeviceLabel(this)
    val (root, summary) = withContext(Dispatchers.Default) {
        val parsed = JSONObject(value)
        require(parsed.optString("app") == "PrismAura") { "这不是 PrismAura 的备份文件" }
        require(parsed.optInt("format", 0) in 1..1) { "备份格式版本不受支持" }
        val libraryRoot = parsed.getJSONObject("library")
        val pluginRoot = parsed.getJSONObject("plugins")
        val favCount = libraryRoot.optJSONArray("favorites")?.length() ?: 0
        val playlistCount = libraryRoot.optJSONArray("playlists")?.length() ?: 0
        val pluginCount = pluginRoot.optJSONArray("plugins")?.length() ?: 0
        parsed to "包含收藏 $favCount 首、歌单 $playlistCount 个、音源 $pluginCount 个。"
    }
    return withContext(Dispatchers.Main) {
        check(!busy && !restoringBackup && pluginReplacements.isEmpty() && remoteConfirmation == null) {
            "请先完成当前音源或确认操作"
        }
        restoreFailed = false
        restoreMessage = "请在${host}确认恢复备份…"
        status = "手机请求恢复备份，请在${host}确认"
        remoteConfirmation = MainActivity.RemoteConfirmationRequest.Restore(
            summary = summary,
            approveAction = {
                remoteConfirmation = null
                applyPhoneBackup(root)
            },
            cancelAction = {
                remoteConfirmation = null
                restoreFailed = false
                restoreMessage = "已在${host}取消恢复备份"
                status = "已取消恢复备份"
            },
        )
        "请在${host}确认恢复备份"
    }
}

internal fun MainActivity.restorePhoneBackupImpl(value: String) {
    check(!busy && pluginReplacements.isEmpty()) { "请先完成当前音源操作" }
    applyPhoneBackup(JSONObject(value))
}

internal fun MainActivity.applyPhoneBackup(root: JSONObject) {
    val host = tv.prism.ui.resolveHostDeviceLabel(this)
    check(!busy && !restoringBackup && pluginReplacements.isEmpty()) { "请先完成当前音源操作" }
    restoringBackup = true
    busy = true
    restoreFailed = false
    restoreMessage = "正在恢复曲库、音源与设置…"
    phoneSessions.closeForm()
    lifecycleScope.launch {
        try {
            withContext(Dispatchers.IO) { LibraryBackup.apply(this@applyPhoneBackup, library, plugins, root) }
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
    }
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
