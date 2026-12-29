package tv.prism.ui

import androidx.compose.ui.focus.FocusRequester
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import tv.prism.MainActivity
import tv.prism.catalog.mergeBrowseDetailMetadata
import tv.prism.library.LibraryBackup
import tv.prism.library.SavedSubject
import tv.prism.library.Song
import tv.prism.partySearchFor
import tv.prism.playback.ActiveQueue
import tv.prism.queuePlacementIndex
import tv.prism.startPhoneSearch
import tv.prism.submitPhoneSearch
import tv.prism.loadMorePhoneSearch
import tv.prism.setPhoneQueueOffset
import tv.prism.remote.PhoneRemoteCommands
import tv.prism.remote.RemoteSessionHandlers
import tv.prism.sources.Plugin
import tv.prism.sources.subjectPage
import tv.prism.playSubjectCollection
import tv.prism.sources.accountFeedRevision
import tv.prism.sources.accountFeedSessionRevision
import tv.prism.sources.fetchAccountFeed
import tv.prism.ui.home.homeSectionOptions
import tv.prism.ui.library.PlaylistImportDraft

private fun resolvePhoneQueueIndex(
    queue: List<Song>,
    index: Int,
    key: String,
    entryId: String,
    staleMessage: String,
): Int {
    if (entryId.isNotBlank()) {
        val liveIndex = ActiveQueue.indexOfEntryId(entryId, key)
        require(liveIndex >= 0) { staleMessage }
        return liveIndex
    }
    require(queue.getOrNull(index)?.key == key) { staleMessage }
    return index
}

/* 标签首帧算出并占固定槽位：聚焦后才出现会把整行重排。 */
internal fun qualityTagOf(song: Song): String? {
    val qualities = song.displayData.optJSONObject("qualities") ?: return null
    return when {
        qualities.has("hires") -> "Hi-Res"
        qualities.has("flac24bit") -> "24-bit"
        qualities.has("flac") -> "无损"
        /* Standard-tier plugins say super instead of naming a codec. */
        qualities.has("super") -> "无损"
        else -> null
    }
}

/* 快照与导入命令读「选中且仍可用」的音源；弹窗内的列表另用 collectAsState 保证重组。 */
internal fun MainActivity.importCapablePlugins(): List<Plugin> =
    plugins.state.value.plugins.filter {
        it.enabled && (it.metadata.optBoolean("importSheet") || it.metadata.optBoolean("importItem"))
    }

internal fun MainActivity.importTargetPlugin(importDraft: PlaylistImportDraft): Plugin? =
    importDraft.sourceId?.let { id -> importCapablePlugins().firstOrNull { it.id == id } }

internal fun MainActivity.openPhoneRemoteHub(
    entry: String? = null,
    origin: FocusRequester? = null,
    importDraft: PlaylistImportDraft,
    onRecordOrigin: (Pair<String, FocusRequester>?) -> Unit,
    onClearReturnFromPlayerSearch: () -> Unit,
    onResetDiscoveryRoot: () -> Unit,
) {
    onRecordOrigin(origin?.let { page to it })
    val resolvedEntry = entry ?: when {
        page == "plugins" -> "settings"
        page == "search" || queue.isEmpty() -> "search"
        else -> "play"
    }
    phoneSessions.remoteEntry = resolvedEntry
    val isHandsetHost = activeDeviceProfile.isHandset
    val hasLan = tv.prism.remote.resolveLanIpv4Address(this) != null
    if (isHandsetHost && resolvedEntry == "settings" && partyMode && !hasLan) {
        updatePreference("partyMode", "false")
    }
    /* Reopening the QR after hiding it reuses the live session only if its permission mode
       matches the current partyMode. A leftover config form is not a remote. */
    if (phoneSessions.remoteSession != null && phoneSessions.remoteSessionPartyMode != partyMode) {
        phoneSessions.onPartyModeChanged(partyMode)
    }
    if (phoneSessions.remoteSession?.loopbackOnly == true && hasLan) {
        phoneSessions.dismissActive()
    } else if (phoneSessions.showRemoteQr()) {
        return
    }
    fun buildSession(sessionPartyOnly: Boolean): RemoteSessionHandlers {
        val effectivePartyMode = { sessionPartyOnly || partyMode }
        fun seekAudio(target: Long) {
            val duration = timelineDurationMs
            require(duration >= 0) { "直播节目无法快进或回退" }
            seekPlayback(target.coerceIn(0L, duration.takeIf { it > 0 } ?: target))
        }
        fun requireMoveAvailable(target: Int, next: Boolean) {
            require(target != queueIndex) { "不能移动当前曲目" }
            require(target != queuePlacementIndex(playbackIndices(), next)) { "播放列表已变化，请重新选择歌曲" }
        }
        fun selectSearchResult(
            clientId: String,
            generation: Int,
            key: String,
            play: Boolean,
            next: Boolean,
            guest: String,
            entryId: String? = null,
        ): JSONObject? {
            if (effectivePartyMode()) {
                require(!play) { "聚会点歌模式不能切歌，请点歌或插播下一首" }
                val ps = partySearchFor(clientId)
                require(generation == ps.session.generation) { "搜索结果已更新，请重新选择" }
                val song = ps.results.firstOrNull { it.key == key } ?: error("这首歌已不在搜索结果中，请重新搜索")
                val res = enqueuePartySong(song, next, guest, clientId)
                return JSONObject().apply {
                    put("ok", true)
                    if (res.entryId.isNotEmpty()) put("entryId", res.entryId)
                    put("waitLabel", res.waitLabel)
                    if (res.alreadyQueued) put("alreadyQueued", true)
                    if (res.songsAhead != null) put("songsAhead", res.songsAhead)
                }
            }
            require(searchType == "music" && generation == searchSession.generation) { "搜索结果已更新，请重新选择" }
            val song = results.firstOrNull { it.key == key } ?: error("这首歌已不在搜索结果中，请重新搜索")
            if (play) playSingle(song) else {
                require(song.key != queue.getOrNull(queueIndex)?.key) { "这首歌已是当前曲目" }
                val target = ActiveQueue.upcomingIndexOf(key)
                require(entryId == null || entryId == target?.let(ActiveQueue::entryIdAt)) { "播放列表已变化，请重新选择歌曲" }
                if (target != null) requireMoveAvailable(target, next)
                enqueueSong(song, next, entryId)
                return JSONObject().put("ok", true).put("alreadyQueued", target != null)
            }
            return null
        }
        val commands = PhoneRemoteCommands(
            isRestoring = { restoringBackup },
            isPartyMode = effectivePartyMode,
            lyricSearch = tv.prism.remote.PhoneLyricSearch(this, effectivePartyMode),
            playback = PhoneRemoteCommands.Playback(
                toggle = {
                    val active = mvRemote
                    if (activeMv != null && active != null) active.togglePlay() else togglePhonePlayback()
                },
                step = { delta ->
                    val active = mvRemote
                    if (activeMv != null && active != null) {
                        if (delta < 0) active.prevOrRewind() else active.nextOrForward()
                    } else {
                        require(queue.isNotEmpty()) { "播放列表为空" }
                        step(delta)
                    }
                },
                favorite = {
                    val song = queue.getOrNull(queueIndex) ?: error("还没有正在播放的歌曲")
                    toggleFavorite(song)
                },
                favoriteTarget = { key, entryId, mvActive ->
                    val currentMv = activeMv != null
                    if (mvActive != currentMv) error("播放内容已切换，请重试")
                    val song = queue.getOrNull(queueIndex) ?: error("还没有正在播放的歌曲")
                    val currentEntryId = ActiveQueue.entryIdAt(queueIndex).orEmpty()
                    if ((key.isNotBlank() && song.key != key) ||
                        (entryId.isNotBlank() && currentEntryId.isNotBlank() && currentEntryId != entryId)
                    ) {
                        error("播放内容已切换，请重试")
                    }
                    toggleFavorite(song)
                },
                seek = { target ->
                    val active = mvRemote
                    if (activeMv != null && active != null) {
                        val total = active.read().duration.takeIf { it > 0 } ?: target
                        active.seekTo(target.coerceIn(0L, total))
                    } else {
                        seekAudio(target)
                    }
                },
                seekTarget = { target, key, entryId, mvActive ->
                    val active = mvRemote
                    val currentMv = activeMv != null && active != null
                    if (mvActive != currentMv) error("播放内容已切换，请重试")
                    if (currentMv) {
                        val currentMvKey = (activeMvSong ?: queue.getOrNull(queueIndex))?.key.orEmpty()
                        if (key.isNotBlank() && currentMvKey.isNotBlank() && currentMvKey != key) {
                            error("播放内容已切换，请重试")
                        }
                        val total = active!!.read().duration.takeIf { it > 0 } ?: target
                        active.seekTo(target.coerceIn(0L, total))
                    } else {
                        val song = queue.getOrNull(queueIndex) ?: error("还没有正在播放的歌曲")
                        val currentEntryId = ActiveQueue.entryIdAt(queueIndex).orEmpty()
                        if ((key.isNotBlank() && song.key != key) ||
                            (entryId.isNotBlank() && currentEntryId.isNotBlank() && currentEntryId != entryId)
                        ) {
                            error("播放内容已切换，请重试")
                        }
                        seekAudio(target)
                    }
                },
                playQueueItem = { index, key ->
                    val targetIndex = resolvePhoneQueueIndex(queue, index, key, "", "播放列表已变化，请重新选择歌曲")
                    playAt(targetIndex, openPlayer = false)
                },
                playQueueEntry = { index, key, entryId ->
                    val targetIndex = resolvePhoneQueueIndex(queue, index, key, entryId, "播放列表已变化，请重新选择歌曲")
                    playAt(targetIndex, openPlayer = false)
                },
                moveQueueEntry = { index, key, entryId, next ->
                    val target = resolvePhoneQueueIndex(queue, index, key, entryId, "播放列表已变化，请重新选择歌曲")
                    requireMoveAvailable(target, next)
                    enqueueSong(queue[target], next, entryId)
                },
                queuePage = { offset ->
                    require(offset == -1 || offset in queue.indices) { "播放列表已变化，请重新定位" }
                    setPhoneQueueOffset("", offset)
                },
                queuePageForClient = { clientId, offset ->
                    require(offset == -1 || offset in queue.indices) { "播放列表已变化，请重新定位" }
                    setPhoneQueueOffset(if (effectivePartyMode()) "party:$clientId" else clientId, offset)
                },
                removeQueue = { clientId, index, key ->
                    val targetIndex = resolvePhoneQueueIndex(queue, index, key, "", "播放列表已变化，请重新查看")
                    if (effectivePartyMode()) {
                        require(targetIndex != queueIndex) { "正在播放的歌曲不能移除" }
                        val entryKey = ActiveQueue.entryIdAt(targetIndex) ?: key
                        require(clientId.isNotBlank() && partyRequesterClients[entryKey] == clientId) { "只能移除自己点的歌曲" }
                    }
                    removeQueueItem(targetIndex)
                },
                removeQueueEntry = { clientId, index, key, entryId ->
                    val targetIndex = resolvePhoneQueueIndex(queue, index, key, entryId, "播放列表已变化，请重新查看")
                    if (effectivePartyMode()) {
                        require(targetIndex != queueIndex) { "正在播放的歌曲不能移除" }
                        val entryKey = ActiveQueue.entryIdAt(targetIndex) ?: key
                        require(clientId.isNotBlank() && partyRequesterClients[entryKey] == clientId) { "只能移除自己点的歌曲" }
                    }
                    removeQueueItem(targetIndex)
                },
                availableQualities = { currentPhoneQualities() },
                quality = { tier ->
                    if (queue.isNotEmpty() && queue.getOrNull(queueIndex)?.pluginId != "local") switchQuality(tier)
                },
                mv = { open ->
                    if (open) {
                        val current = queue.getOrNull(queueIndex) ?: error("还没有正在播放的歌曲")
                        require(
                            current.hasMv && plugins.state.value.plugins.any {
                                it.id == current.pluginId && it.enabled && it.capabilities.has("mvSource")
                            }
                        ) { "当前歌曲暂不支持 MV" }
                        mvController.openMv(current)
                    } else if (activeMv != null) {
                        mvController.closeMv()
                    } else {
                        mvController.cancelPendingOpen()
                    }
                },
                mvAction = { cmd ->
                    val active = mvRemote ?: error("当前未在播放 MV")
                    when (cmd) {
                        "mvRestart" -> active.restart()
                        "mvLoop" -> active.toggleLoop()
                        "mvSpeed" -> active.cycleSpeed()
                        "mvFill" -> active.toggleFill()
                        else -> error("未知 MV 操作")
                    }
                },
            ),
            search = PhoneRemoteCommands.Search(
                resolveSubject = { request ->
                    val kind = searchType
                    if (effectivePartyMode() || kind !in setOf("artist", "album", "sheet") ||
                        request.optString("type") != kind || request.optInt("generation", -1) != searchSession.generation
                    ) null else {
                        entities.getOrNull(request.optInt("index", -1))?.let { entity ->
                            SavedSubject(entity.pluginId, kind, entity.data, entity.sourceName)
                                .takeIf { it.key == request.optString("key") }
                        }
                    }
                },
                submit = { clientId, request -> submitPhoneSearch(clientId, effectivePartyMode(), request) },
                start = { clientId, query -> startPhoneSearch(clientId, effectivePartyMode(), query) },
                select = { clientId, generation, key, play, next, guest ->
                    selectSearchResult(clientId, generation, key, play, next, guest)
                },
                selectWithResult = ::selectSearchResult,
                more = { clientId -> loadMorePhoneSearch(clientId, effectivePartyMode()) },
                type = ::changePhoneSearchType,
                source = { clientId, id -> if (effectivePartyMode()) changePartySearchSource(clientId, id) else changePhoneSearchSource(id) },
            ),
            sources = PhoneRemoteCommands.Sources(
                plugins = plugins,
                runContentTask = ::runContentTask,
                importPlaylist = { name, url, sourceId ->
                    val target = when {
                        sourceId == null -> importTargetPlugin(importDraft)
                        sourceId.isEmpty() -> null
                        else -> plugins.state.value.plugins.firstOrNull {
                            it.id == sourceId && it.enabled && (it.metadata.optBoolean("importSheet") || it.metadata.optBoolean("importItem"))
                        } ?: throw IllegalArgumentException("所选音源不可用或不支持链接导入")
                    }
                    importPlaylist(name, url, target)
                },
                resolveReplacement = { id, action, targetId -> resolvePluginReplacement(id, action, targetId, false) },
                resolveReplacementBatch = ::resolvePluginReplacement,
            ),
            app = PhoneRemoteCommands.App(
                preference = ::updatePreference,
                toggleMiniLyrics = { updatePreference("miniLyrics", (!showMiniLyrics).toString()) },
                homeShelf = { id, visible ->
                    require(homeSectionOptions.any { it.first == id }) { "栏目不存在" }
                    if (visible == (id in homeShelfHidden)) toggleHomeShelf(id)
                },
                showPlayer = { open ->
                    if (open) {
                        if (activeMv != null) mvController.closeMv()
                        require(queue.isNotEmpty()) { "当前没有正在播放的歌曲" }
                    }
                    playerOpen = open
                },
                page = { destination ->
                    if (activeMv != null) mvController.closeMv()
                    onClearReturnFromPlayerSearch()
                    if (destination == "discover") onResetDiscoveryRoot()
                    page = destination
                    playerOpen = false
                },
                backup = { includeCredentials ->
                    if (includeCredentials) requestCredentialBackup()
                    withContext(Dispatchers.IO) {
                        LibraryBackup.document(this@openPhoneRemoteHub, library, plugins, includeCredentials)
                    }
                },
                importMusicFree = ::importMusicFreePhoneBackup,
                requestRestore = ::requestPhoneBackupRestore,
            ),
            accountFeeds = PhoneRemoteCommands.AccountFeeds(
                resolvePlugin = { id -> plugins.state.value.plugins.firstOrNull { it.id == id } },
                revisionOf = { plugin -> plugins.accountFeedRevision(plugin) },
                sessionRevisionOf = { plugin -> plugins.accountFeedSessionRevision(plugin) },
                fetchFeed = { plugin, type, append, forceRefresh, basePage ->
                    plugins.fetchAccountFeed(plugin, type, append = append, forceRefresh = forceRefresh, basePage = basePage)
                },
                fetchSubjectPage = { plugin, kind, rawItem, pageNum ->
                    val loaded = plugins.client.subjectPage(plugin, kind, rawItem, pageNum)
                    val result = loaded.response
                    val info = mergeBrowseDetailMetadata(kind, rawItem, result)
                    val subject = SavedSubject(plugin.id, kind, info, plugin.displayName)
                    val subtitle = (info.opt("artist") as? String).takeUnless { it == subject.title }.orEmpty()
                    PhoneRemoteCommands.AccountSheetPage(
                        title = subject.title,
                        subtitle = subtitle,
                        artwork = subject.artwork,
                        songs = loaded.songs,
                        page = loaded.number,
                        hasMore = loaded.hasMore,
                        truncated = loaded.truncated,
                        total = info.optInt("worksNum"),
                    )
                },
                openSubjectOnTv = { plugin, kind, rawItem ->
                    openBrowse(plugin, rawItem, kind)
                },
                playSingle = { song -> playSingle(song) },
                playCollection = { songs, shuffle -> playCollection(songs, shuffle = shuffle) },
                playSubject = { plugin, kind, item, page, shuffle ->
                    val id = if (shuffle || kind == "artist") "" else "$kind:${plugin.id}:${item.optString("id").ifBlank { page.title }}"
                    playSubjectCollection(plugin, kind, item, page.songs, page.page, page.hasMore,
                        shuffle = shuffle, collectionId = id, partial = page.truncated)
                },
                enqueueSong = { song, next ->
                    val alreadyCurrent = queue.getOrNull(queueIndex)?.key == song.key
                    enqueueSong(song, next)
                    !alreadyCurrent
                },
                playPersonalRadar = { plugin, songs, startIndex, loadedPage, hasMore, shuffle ->
                    playPersonalRadar(plugin, songs, startIndex, loadedPage, hasMore, shuffle)
                },
            ),
        )
        val snapshotEncoder: (String) -> (() -> String) = { clientId ->
            capturePhoneSnapshotEncoder(
                importTargetPlugin(importDraft)?.displayName.orEmpty(),
                importCapablePlugins().size,
                clientId,
                forcePartyMode = sessionPartyOnly,
            )
        }
        val snapshot: (String) -> String = { clientId -> snapshotEncoder(clientId)() }
        return RemoteSessionHandlers(
            snapshot = snapshot,
            snapshotEncoder = snapshotEncoder,
            command = commands::execute,
            exportBackup = commands::exportBackup,
            importMusicFree = { _, raw -> commands.importMusicFreeBackup(raw) },
            restoreBackup = { _, raw -> commands.restoreNativeBackup(raw) },
            diagnostics = {
                if (developerMode) buildDiagnosticsReportMarkdown().takeIf { developerMode } else null
            },
            isPartyMode = effectivePartyMode,
        )
    }
    phoneSessions.openRemote(
        partyOnly = partyMode,
        allowLoopbackFallback = isHandsetHost && !partyMode,
        factory = ::buildSession,
    )
}
