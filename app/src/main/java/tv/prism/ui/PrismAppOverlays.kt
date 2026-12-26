package tv.prism.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tv.prism.CollectionMenuTarget
import tv.prism.MainActivity
import tv.prism.TrackMenuTarget
import tv.prism.library.LibraryState
import tv.prism.library.MusicPlaylist
import tv.prism.library.SavedSubject
import tv.prism.library.Song
import tv.prism.playback.ActiveQueue
import tv.prism.playback.PlaybackMode
import tv.prism.playback.PlaybackPhase
import tv.prism.playback.queueRemainingLabel
import tv.prism.playback.queueTailMs
import tv.prism.playback.alternateSongSources
import tv.prism.sources.Plugin
import tv.prism.updates.AppUpdateState
import tv.prism.ui.library.CollectionActionsMenu
import tv.prism.ui.library.PlaylistImportDialog
import tv.prism.ui.library.PlaylistImportDraft
import tv.prism.ui.library.PlaylistPickerPanel
import tv.prism.ui.library.SubjectActionsMenu
import tv.prism.ui.library.TrackActionsMenu
import tv.prism.ui.playback.OtherSourcesDialog
import tv.prism.ui.playback.QueueDialog
import tv.prism.ui.widgets.*

internal data class MenuReturnCandidate(
    val requester: FocusRequester,
    val scroll: (suspend () -> Unit)? = null,
)

@Stable
internal class PrismOverlayState(
    val guideHelpFocus: FocusRequester,
    val importDraft: PlaylistImportDraft,
) {
    var guideOpen by mutableStateOf(false)
    var importDialog by mutableStateOf(false)
    var importOrigin by mutableStateOf<Pair<String, FocusRequester>?>(null)
    var updateOrigin by mutableStateOf<Pair<String, FocusRequester>?>(null)
    var phoneOrigin by mutableStateOf<Pair<String, FocusRequester>?>(null)
    var playerOrigin by mutableStateOf<Pair<String, FocusRequester>?>(null)
    var queueOrigin by mutableStateOf<Pair<String, FocusRequester>?>(null)
    var returnFromPlayerSearch by mutableStateOf<(() -> Unit)?>(null)
    var pendingSong by mutableStateOf<Song?>(null)
    var playerSourceChooser by mutableStateOf<Pair<TrackMenuTarget, List<Plugin>>?>(null)
    var trackMenu by mutableStateOf<TrackMenuTarget?>(null)
    var subjectMenu by mutableStateOf<SavedSubject?>(null)
    var collectionMenu by mutableStateOf<CollectionMenuTarget?>(null)
    var menuReturnFocus by mutableStateOf<FocusRequester?>(null)
    var menuReturnFallbacks by mutableStateOf<List<MenuReturnCandidate>>(emptyList())
    var libraryListMenu by mutableStateOf(false)
    var confirmBatchOpen by mutableStateOf(false)
    var batchRunning by mutableStateOf(false)
    var resolvingSubject by mutableStateOf("")
    var suppressMiniReturn by mutableStateOf(false)

    val contentMenuOpen: Boolean
        get() = trackMenu != null || subjectMenu != null || collectionMenu != null || libraryListMenu || pendingSong != null
}

@Composable
internal fun rememberPrismOverlayState(): PrismOverlayState = remember {
    PrismOverlayState(
        guideHelpFocus = FocusRequester(),
        importDraft = PlaylistImportDraft(),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SourceGuideDialogHost(
    open: Boolean,
    onDismiss: () -> Unit,
    onOpenSourcesAdd: () -> Unit,
) {
    if (!open) return
    val c = LocalPrismColors.current
    val deviceProfile = LocalDeviceProfile.current
    val isHandset = deviceProfile.isHandset
    val hostInputPhrase = if (deviceProfile.isTv) "在电视上输入地址" else "在当前设备输入地址"
    val hostConfirmLabel = if (deviceProfile.isTv) "电视" else "当前设备"
    val guideFocus = remember { FocusRequester() }
    PrismContentDialog("添加音源指南", "", onDismiss, guideFocus) {
        Text("音源在哪里找？", color = c.foreground, fontSize = 18.sp)
        Text(
            "音源是连接音乐服务的 MusicFree 插件。到你信任的插件作者项目主页，按说明复制插件（.js）或订阅（.json）地址。歌曲分享链接不能作为音源地址。",
            color = c.muted,
            fontSize = 15.sp,
        )
        Text("如何添加音源？", color = c.foreground, fontSize = 18.sp)
        Text(
            if (isHandset) "进入设置 → 音源 → 添加音源，直接粘贴插件或订阅地址即可完成添加。"
            else "${hostInputPhrase}，或直接用同一局域网下的手机扫左侧二维码粘贴填写，最后在${hostConfirmLabel}确认添加。",
            color = c.muted,
            fontSize = 15.sp,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PrismAction("我有地址，去添加", onOpenSourcesAdd, Modifier.focusRequester(guideFocus), primary = true)
            if (!isHandset) {
                PrismAction("扫码手机填写", onOpenSourcesAdd, icon = "qr")
            }
        }
    }
}

@Composable
internal fun MainActivity.PrismGlobalOverlaysHost(
    overlays: PrismOverlayState,
    shellFocus: PrismShellFocusState,
    libraryState: LibraryState,
    activePlugins: List<Plugin>,
    mvCapableIds: Set<String>,
    selectedList: String,
    showingPlaylists: Boolean,
    selectedPlaylist: MusicPlaylist?,
    updateState: AppUpdateState,
    motionEnabled: Boolean,
    shouldAutoFocus: () -> Boolean,
    onOpenMv: (Song) -> Unit,
    onOpenSubject: (Song, String, String) -> Unit,
    onEnterLibraryManage: () -> Unit,
    onRunLibraryBatch: () -> Unit,
) {
    val overlayViewport = LocalPrismViewport.current
    val overlayDeviceProfile = LocalDeviceProfile.current
    val overlayHandsetPortrait = overlayViewport.shellChromeMode == PrismShellChromeMode.HandsetBottomDock
    val overlayHideMiniForIme = overlayViewport.imeOpen || shouldCollapseChromeForIme(overlayViewport)
    val overlayBottomDockVisible = overlayHandsetPortrait &&
        !overlayHideMiniForIme &&
        !playerOpen &&
        activeMv == null
    val overlayMiniBarVisible = !overlayHandsetPortrait &&
        page != "home" &&
        page != "plugins" &&
        !overlayViewport.isShortHeight &&
        queue.isNotEmpty() &&
        !overlayHideMiniForIme &&
        !playerOpen &&
        activeMv == null

    if (radioMenuOpen) {
        val radioSummary = tv.prism.ui.settings.radioSourcesSummary(activePlugins, radioSourceIds)
        PrismActionMenu(
            "极光电台",
            if (radioStatus.contains("暂") || radioStatus.contains("失败")) radioStatus
            else if (playerOpen) "保留当前歌曲和进度，为接下来的队列穿插新发现"
            else "从收藏与常听出发，穿插榜单和推荐歌单中的曲目",
            onDismiss = { radioMenuOpen = false },
            actions = buildList {
                add(
                    PrismMenuAction(if (ActiveQueue.radio) "更换接下来的歌曲" else "开启电台", "radio") {
                        radioMenuOpen = false
                        startRadio(restart = true, keepCurrent = playerOpen || ActiveQueue.radio)
                    }
                )
                add(
                    PrismMenuAction(
                        "参与电台的音源",
                        "layers",
                        description = "当前：$radioSummary",
                    ) {
                        radioMenuOpen = false
                        playerOpen = false
                        settingsViewModel.open("推荐")
                        page = "plugins"
                    }
                )
                if (ActiveQueue.radio) {
                    add(PrismMenuAction("退出极光电台", "close", description = "保留当前队列") {
                        leaveRadio()
                        saveResume()
                        radioMenuOpen = false
                    })
                }
            },
        )
    }

    if (updateDialogOpen) {
        AppUpdateDialog(
            updateState,
            appUpdates.releasePage,
            onCheck = { checkAppUpdates() },
            onDownload = { downloadAppUpdate(it) },
            hasMirror = appUpdates.hasMirror,
            onInstall = {
                val previous = updateJob
                if (appUpdates.state.value.checking) cancelAppUpdate()
                if (previous?.isActive != true) {
                    updateJob = lifecycleScope.launch {
                        previous?.join()
                        appUpdates.install(this@PrismGlobalOverlaysHost)
                    }
                }
            },
            onCancel = { cancelAppUpdate() },
            onSkip = {
                appUpdates.skip()
                updateDialogOpen = false
            },
            onDismiss = { updateDialogOpen = false },
        )
    }

    ResolvingSubjectToast(
        resolvingSubject = overlays.resolvingSubject,
        hidden = playerScreenOff,
        endPadding = when {
            queueOpen && overlayViewport.canDockSideSheet -> 484.dp
            overlayHandsetPortrait -> 16.dp
            else -> 32.dp
        },
        bottomPadding = when {
            playerOpen || overlayBottomDockVisible -> 136.dp
            overlayMiniBarVisible -> 92.dp
            else -> 26.dp
        },
    )

    if (queueOpen) {
        val order = playbackIndices()
        val initialOrderIndex = remember { order.indexOf(queueIndex).coerceAtLeast(0) }
        val queueListState = remember { LazyListState(firstVisibleItemIndex = initialOrderIndex) }
        val queueCursor = remember { mutableIntStateOf(if (order.isEmpty()) -1 else initialOrderIndex) }
        val queueFocusedEntryId = remember {
            mutableStateOf(order.getOrNull(initialOrderIndex)?.let { ActiveQueue.entryIdAt(it) })
        }
        var queueYielded by remember { mutableStateOf(false) }
        val showQueueDialog = overlays.trackMenu == null &&
            overlays.playerSourceChooser == null &&
            overlays.pendingSong == null
        LaunchedEffect(showQueueDialog) {
            if (!showQueueDialog) queueYielded = true
        }
        if (showQueueDialog) {
            val radarSession = ActiveQueue.personalRadar
            val radarEndless = radarSession?.hasMore == true
            val following = when {
                queue.isEmpty() -> null
                ActiveQueue.radio || playMode == PlaybackMode.SEQUENTIAL -> queue.getOrNull(queueIndex + 1)
                playMode == PlaybackMode.REPEAT_ONE -> queue.getOrNull(queueIndex)
                radarEndless && playMode == PlaybackMode.SHUFFLE && order.indexOf(queueIndex) >= order.lastIndex -> null
                else -> queue[nextIndex(1)]
            }
            val tail = remember(queue, order, queueIndex) { queueTailMs(queue, order, order.indexOf(queueIndex)) }
            val remaining by remember(tail) {
                derivedStateOf {
                    if (ActiveQueue.radio || ActiveQueue.personalRadar?.hasMore == true || activeMv != null ||
                        playbackPhase != PlaybackPhase.Ready) ""
                    else queueRemainingLabel(tail, durationMs, positionMs, playMode.id)
                }
            }
            QueueDialog(
                queue,
                order,
                queueIndex,
                following,
                ActiveQueue.radio,
                libraryState.favorites,
                shellFocus.queuePlaybackFocus,
                shellFocus.queueRootFocus,
                shellFocus::detailFocus,
                motionEnabled,
                mvCapableIds = mvCapableIds,
                partyRequesters = partyRequesters,
                remaining = remaining,
                personalRadarActive = radarEndless,
                personalRadarSource = radarSession?.sourceName.orEmpty(),
                personalRadarLoading = personalRadarLoading,
                initialListIndex = initialOrderIndex,
                listState = queueListState,
                savedCursor = queueCursor,
                savedEntryId = queueFocusedEntryId,
                skipEntranceAnimation = queueYielded,
                onClose = { queueOpen = false },
                onSongMenu = { song, entryId, focus ->
                    queueFocusedEntryId.value = entryId
                    overlays.menuReturnFocus = focus
                    overlays.trackMenu = TrackMenuTarget(
                        song,
                        list = "queue",
                        originFocus = "queue:$entryId",
                        queueEntryId = entryId,
                    )
                },
                onPlay = { playAt(it, openPlayer = false) },
            )
        }
    }

    val alternateFavoriteKeys = if (overlays.playerSourceChooser != null || overlays.trackMenu != null) {
        remember(libraryState.favorites) { libraryState.favorites.map { it.key }.toSet() }
    } else {
        emptySet()
    }

    overlays.playerSourceChooser?.let { (target, sources) ->
        val chooserSong = target.song
        val isCurrent = target.isCurrent()
        val activeKey = if (isCurrent) {
            playbackSong()?.key ?: chooserSong.key
        } else {
            pinnedSources.resolve(chooserSong, activePlugins)?.key ?: chooserSong.key
        }
        val canRestore = activeKey != chooserSong.key && (
            chooserSong.pluginId == "local" ||
                activePlugins.any { it.id == chooserSong.pluginId && it.capabilities.has("media") }
        )
        OtherSourcesDialog(
            chooserSong,
            sources,
            plugins,
            alternateFavoriteKeys,
            activeSourceKey = activeKey,
            keepProgress = isCurrent && playbackPhase != PlaybackPhase.Finished,
            canRestoreOriginal = canRestore,
            onDismiss = { overlays.playerSourceChooser = null },
            onPlay = { candidate ->
                overlays.playerSourceChooser = null
                if (target.isCurrent()) {
                    playAlternateSource(
                        original = queue[queueIndex],
                        candidateSong = candidate.song,
                        matchesRecording = candidate.matchesRecording,
                        targetQueueIndex = queueIndex,
                        preservePauseState = true,
                    )
                } else {
                    status = "当前曲目已切换，请重新打开其他音源"
                }
            },
        )
    }

    overlays.trackMenu?.let { target ->
        var choosingSource by remember(target) { mutableStateOf(false) }
        val available = remember(target, activePlugins) { alternateSongSources(target.song, activePlugins) }
        val isCurrent = target.isCurrent()
        val activeKey = if (isCurrent) {
            playbackSong()?.key ?: target.song.key
        } else {
            pinnedSources.resolve(target.song, activePlugins)?.key ?: target.song.key
        }
        val canRestore = activeKey != target.song.key && (
            target.song.pluginId == "local" ||
                activePlugins.any { it.id == target.song.pluginId && it.capabilities.has("media") }
        )
        if (choosingSource) {
            val sources = remember(target) {
                tv.prism.playback.rankAlternatePlugins(
                    available,
                    pinnedCounts = pinnedSources.pluginCounts(),
                    searchLatencies = searchSession.latenciesSnapshot(),
                )
            }
            OtherSourcesDialog(
                target.song,
                sources,
                plugins,
                alternateFavoriteKeys,
                activeSourceKey = activeKey,
                keepProgress = isCurrent && playbackPhase != PlaybackPhase.Finished,
                canRestoreOriginal = canRestore,
                onDismiss = { choosingSource = false },
                onPlay = { candidate ->
                    overlays.trackMenu = null
                    val liveIndex = target.liveQueueIndex()
                    if (target.queueEntryId != null && liveIndex < 0) {
                        status = "播放列表已变化，请重新选择歌曲"
                        return@OtherSourcesDialog
                    }
                    queueOpen = false
                    playAlternateSource(
                        original = target.song,
                        candidateSong = candidate.song,
                        matchesRecording = candidate.matchesRecording,
                        targetQueueIndex = liveIndex,
                        preservePauseState = target.list == "player",
                    )
                },
            )
        } else if (overlays.pendingSong == null) {
            TrackActionsMenu(
                target,
                libraryState,
                activePlugins,
                openOtherSources = if (available.isEmpty() && !canRestore) null else ({ choosingSource = true }),
                openMv = { song ->
                    overlays.trackMenu = null
                    queueOpen = false
                    onOpenMv(song)
                },
                openSubject = { song, kind, origin -> onOpenSubject(song, kind, origin) },
                find = { term, type ->
                    overlays.trackMenu = null
                    queueOpen = false
                    searchSubjectFromShell(overlays, term, type)
                },
                onDismiss = { overlays.trackMenu = null },
            )
        }
    }

    overlays.pendingSong?.let { pendingSong ->
        val close = { overlays.pendingSong = null }
        PrismDialog(onDismissRequest = close, applyEdgeInsets = false) {
            ApplyPrismDialogWindow(dimAmount = 0f, blurRadius = 10, allowBlur = true)
            val reveal by rememberPrismDialogReveal()
            val viewport = LocalPrismViewport.current
            val layout = resolveDrawerLayout(viewport)
            Box(Modifier.fillMaxSize()) {
                DrawerScrim(
                    reveal = reveal,
                    isBottomSheet = layout.isBottomSheet,
                    onDismiss = close,
                )
                Box(
                    Modifier
                        .fillMaxSize()
                        .then(
                            if (layout.isBottomSheet) {
                                Modifier.prismSafeDrawingPadding(
                                    sides = WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
                                    includeIme = true,
                                )
                            } else {
                                Modifier.prismSafeDrawingPadding(includeIme = true)
                            },
                        ),
                ) {
                    PlaylistPickerPanel(listOf(pendingSong), libraryState, close)
                }
            }
        }
    }

    overlays.subjectMenu?.let { subject ->
        SubjectActionsMenu(
            subject,
            libraryState,
            activePlugins,
            readOrigin = { shellFocus.detailCardFocus.entries.firstOrNull { it.value === overlays.menuReturnFocus }?.key },
            onDismiss = { overlays.subjectMenu = null },
        )
    }

    overlays.collectionMenu?.let {
        CollectionActionsMenu(it, onDismiss = { overlays.collectionMenu = null })
    }

    if (overlays.libraryListMenu) {
        LibraryListActionMenuDialog(
            overlays = overlays,
            shellFocus = shellFocus,
            libraryState = libraryState,
            selectedList = selectedList,
            showingPlaylists = showingPlaylists,
            selectedPlaylist = selectedPlaylist,
            onEnterLibraryManage = onEnterLibraryManage,
        )
    }

    LibraryBatchConfirmDialogHost(
        overlays = overlays,
        shellFocus = shellFocus,
        selectedList = selectedList,
        showingPlaylists = showingPlaylists,
        selectedPlaylist = selectedPlaylist,
        shouldAutoFocus = shouldAutoFocus,
        onRunLibraryBatch = onRunLibraryBatch,
    )

    if (overlays.importDialog) {
        PlaylistImportDialog(
            overlays.importDraft,
            onDismiss = { overlays.importDialog = false },
            onReopen = { overlays.importDialog = true },
            onStarted = { overlays.libraryListMenu = false },
            onError = { status = it },
            onOpenSources = {
                overlays.importDialog = false
                settingsViewModel.open("音源")
                page = "plugins"
            },
        )
    }

    PluginReplacementDialogHost()

    PartyRequestOverlay(
        notice = { partyRequestNotice },
        hidden = { playerScreenOff },
        endPadding = if (overlayHandsetPortrait) 16.dp else 32.dp,
        bottomPadding = if (overlayBottomDockVisible) 184.dp else 92.dp,
    )

    if (phoneSessions.dialogVisible) {
        phoneSessions.activeSession?.let { input ->
            PhoneConnectionDialog(
                url = input.url,
                phoneRemoteMode = phoneSessions.remoteMode,
                phoneRemoteEntry = phoneSessions.remoteEntry,
                phoneFormTitle = phoneSessions.formTitle,
                partyMode = partyMode,
                onTogglePartyMode = {
                    if (!partyMode && overlayDeviceProfile.isHandset && tv.prism.remote.resolveLanIpv4Address(this@PrismGlobalOverlaysHost) == null) {
                        status = "聚会点歌需要接入同一 Wi-Fi 或热点"
                    } else {
                        updatePreference("partyMode", (!partyMode).toString())
                    }
                },
                connectedCount = phoneSessions.remoteConnectedCount,
                pulseToken = phoneSessions.remotePulseToken,
                autoDismissOnConnect = phoneSessions.remoteAutoDismissArmed,
                formOpened = phoneSessions.formOpened,
                formSubmitted = phoneSessions.formSubmitted,
                onDismiss = {
                    if (phoneSessions.remoteMode) phoneSessions.hideRemoteDialog() else phoneSessions.dismissActive()
                },
                onEndRemote = {
                    remoteConfirmation?.onCancel()
                    remoteConfirmation = null
                    phoneSessions.dismissActive()
                },
                onOpenInBrowser = { keepAlive ->
                    phoneSessions.keepAliveForLocalBrowser = keepAlive
                },
                onBrowserLaunchFailed = { message ->
                    status = message
                },
            )
        }
    }

    LaunchedEffect(phoneSessions.remoteSession) {
        if (phoneSessions.remoteSession == null && remoteConfirmation != null) {
            remoteConfirmation?.onCancel()
            remoteConfirmation = null
        }
    }

    remoteConfirmation?.let { request ->
        PrismConfirmDialog(
            title = request.title,
            message = request.message,
            confirmLabel = request.confirmLabel,
            onDismiss = {
                request.onCancel()
                if (remoteConfirmation === request) remoteConfirmation = null
            },
            onConfirm = {
                request.onApprove()
                if (remoteConfirmation === request) remoteConfirmation = null
            },
            destructive = request.destructive,
        )
    }
}

@Composable
private fun ResolvingSubjectToast(
    resolvingSubject: String,
    hidden: Boolean = false,
    endPadding: Dp = 32.dp,
    bottomPadding: Dp = 26.dp,
) {
    val c = LocalPrismColors.current
    var subjectHint by remember(resolvingSubject) { mutableStateOf(false) }
    LaunchedEffect(resolvingSubject) {
        if (resolvingSubject.isNotEmpty()) {
            delay(400)
            subjectHint = true
        }
    }
    if (subjectHint && resolvingSubject.isNotEmpty() && !hidden) {
        Box(Modifier.fillMaxSize()) {
            Row(
                Modifier.align(Alignment.BottomEnd)
                    .prismSafeDrawingPadding(WindowInsetsSides.End + WindowInsetsSides.Bottom)
                    .padding(end = endPadding, bottom = bottomPadding)
                    .widthIn(max = 420.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(c.panel.copy(alpha = .95f))
                    .border(1.dp, c.line, RoundedCornerShape(10.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    resolvingSubject,
                    color = c.muted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun MainActivity.LibraryListActionMenuDialog(
    overlays: PrismOverlayState,
    shellFocus: PrismShellFocusState,
    libraryState: LibraryState,
    selectedList: String,
    showingPlaylists: Boolean,
    selectedPlaylist: MusicPlaylist?,
    onEnterLibraryManage: () -> Unit,
) {
    val menuSongs: List<Song> = when {
        selectedList == "recent" -> libraryState.recent
        selectedList == "favorites" -> libraryState.favorites
        selectedList.startsWith("playlist:") -> selectedPlaylist?.songs.orEmpty()
        else -> emptyList()
    }
    val menuManageable = when {
        selectedList in setOf("artists", "albums") ->
            libraryState.subjects.any { it.kind == if (selectedList == "artists") "artist" else "album" }
        showingPlaylists -> libraryState.playlists.isNotEmpty()
        else -> menuSongs.isNotEmpty()
    }
    val menuTitle = when {
        selectedList == "recent" -> "最近播放"
        selectedList == "artists" -> "收藏的歌手"
        selectedList == "albums" -> "收藏的专辑"
        selectedPlaylist != null -> selectedPlaylist.name
        showingPlaylists -> "我的歌单"
        else -> "收藏的歌曲"
    }
    PrismActionMenu(
        menuTitle,
        onDismiss = { overlays.libraryListMenu = false },
        actions = buildList {
            if (menuSongs.isNotEmpty()) {
                add(PrismMenuAction("播放全部", "play") {
                    overlays.libraryListMenu = false
                    playCollection(menuSongs)
                })
                add(PrismMenuAction("随机播放", "shuffle") {
                    overlays.libraryListMenu = false
                    playCollection(menuSongs, shuffle = true)
                })
            }
            if (showingPlaylists) {
                add(PrismMenuAction("导入歌单", "import", navigates = true) {
                    val origin = overlays.menuReturnFocus ?: shellFocus.libraryImportFocus.requester
                    overlays.importOrigin = page to origin
                    overlays.menuReturnFocus = null
                    overlays.libraryListMenu = false
                    overlays.importDialog = true
                })
            }
            if (menuManageable) {
                add(PrismMenuAction("批量管理", "list", navigates = true, section = PrismMenuSection.MANAGEMENT) {
                    overlays.menuReturnFocus = shellFocus.libraryContentFocus.requester
                    overlays.libraryListMenu = false
                    onEnterLibraryManage()
                })
            }
        },
    )
}

@Composable
private fun MainActivity.LibraryBatchConfirmDialogHost(
    overlays: PrismOverlayState,
    shellFocus: PrismShellFocusState,
    selectedList: String,
    showingPlaylists: Boolean,
    selectedPlaylist: MusicPlaylist?,
    shouldAutoFocus: () -> Boolean,
    onRunLibraryBatch: () -> Unit,
) {
    if (overlays.confirmBatchOpen) {
        val showingSubjects = selectedList in setOf("artists", "albums")
        val batchVerb = when {
            selectedList == "recent" -> "删除记录"
            showingSubjects -> "移除收藏"
            showingPlaylists -> "删除歌单"
            selectedPlaylist != null -> "移出歌单"
            else -> "取消收藏"
        }
        val batchUnit = when {
            selectedList == "recent" -> "条"
            showingSubjects || showingPlaylists -> "个"
            else -> "首"
        }
        val batchNote = when {
            selectedList == "recent" -> "删除后无法恢复"
            showingSubjects -> "移除后可以重新收藏"
            showingPlaylists -> "歌单和其中的歌曲会一起删除"
            selectedPlaylist != null -> "歌曲只会移出歌单，不会删除"
            else -> "歌曲将从收藏列表移除"
        }
        val selectedCount = libraryViewModel.state.collectAsState().value.selected.size
        /* The remote lands on 取消: the destructive verb must be reached on purpose. */
        PrismConfirmDialog(
            title = batchVerb,
            message = "已选 $selectedCount $batchUnit，$batchNote",
            confirmLabel = if (overlays.batchRunning) "处理中…" else "确认",
            onDismiss = { if (!overlays.batchRunning) overlays.confirmBatchOpen = false },
            onConfirm = { if (!overlays.batchRunning) onRunLibraryBatch() },
            destructive = true,
        )
    }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    var batchWasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(overlays.confirmBatchOpen, windowFocused) {
        if (overlays.confirmBatchOpen) {
            batchWasOpen = true
        } else if (batchWasOpen && windowFocused) {
            withFrameNanos { }
            if (shouldAutoFocus()) {
                if (!shellFocus.libraryBatchConfirmFocus.requestIfAttached() && !shellFocus.libraryHeaderFocus.requestIfAttached()) {
                    if (!shellFocus.libraryContentFocus.requestIfAttached()) shellFocus.libraryEmptyFocus.requestIfAttached()
                }
            }
            batchWasOpen = false
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun MainActivity.PluginReplacementDialogHost() {
    val c = LocalPrismColors.current
    val hostLocationLabel = if (LocalDeviceProfile.current.isTv) "电视上" else "当前设备上"
    val replacement = pluginReplacements.firstOrNull() ?: return
    val remainingCount = (pluginReplacements.size - 1).coerceAtLeast(0)
    key(replacement.incoming.id) {
        val primaryFocus = remember { FocusRequester() }
        val closeFocus = remember { FocusRequester() }
        val batchSwitchFocus = remember { FocusRequester() }
        val bottomFallbackFocus = remember { FocusRequester() }
        var applyToRemaining by remember { mutableStateOf(false) }
        LaunchedEffect(remainingCount) {
            if (remainingCount == 0 && applyToRemaining) applyToRemaining = false
        }
        val batchMode = applyToRemaining && remainingCount > 0
        val newVersion = replacement.incoming.metadata.optString("version").ifBlank { "未知版本" }
        val incomingAuthor = replacement.incoming.metadata.optString("author").trim()
        val incomingSubtitle = listOfNotNull(
            "待导入版本：v${newVersion.removePrefix("v")}",
            incomingAuthor.takeIf { it.isNotBlank() },
            if (remainingCount > 0) "还有 $remainingCount 个待确认" else null,
        ).joinToString(" · ")
        val replaceable = replacement.candidates.filter { replacement.replacementBlocker(it) == null }
        val singleReplaceTarget = replaceable.singleOrNull()?.takeIf { replacement.candidates.size == 1 }
        val primaryOnBottom = singleReplaceTarget != null || replaceable.isEmpty()
        val bottomPrimaryFocus = if (primaryOnBottom) primaryFocus else bottomFallbackFocus
        val allSubscriptionBlocked = replaceable.isEmpty() && replacement.candidates.all { it.subscriptionManaged }
        val dismissSingleAction = { if (!busy) resolvePluginReplacement(replacement.incoming.id, "cancel", applyToAll = false) }
        val cancelAction = { if (!busy) resolvePluginReplacement(replacement.incoming.id, "cancel", applyToAll = batchMode) }
        val reasonText = replacement.reason.takeIf { it.isNotBlank() }
        PrismContentDialog(
            title = "已有同名音源「${replacement.incoming.displayName}」",
            subtitle = incomingSubtitle,
            onDismiss = dismissSingleAction,
            initialFocus = primaryFocus,
            width = 540.dp,
            closeFocus = closeFocus,
        ) {
            if (reasonText != null) {
                Text(
                    reasonText,
                    color = c.danger,
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                )
            }
            Text(
                when {
                    replaceable.isEmpty() && allSubscriptionBlocked ->
                        "${hostLocationLabel}已在订阅分组中安装了同名音源（订阅音源随原订阅更新，不支持直接覆盖）。如需同时使用当前导入的版本，可选择「并存安装」，两份音源的配置互不影响。"
                    replaceable.isEmpty() ->
                        "当前已安装的同名音源无法直接覆盖。如需同时使用当前导入的版本，可选择「并存安装」，两份音源的配置互不影响。"
                    singleReplaceTarget != null ->
                        "选择「覆盖更新」可升级音源并保留原有的登录状态与配置；选择「并存安装」则会额外新增一份独立音源。"
                    else ->
                        "可选择要覆盖的已有音源（保留其登录状态与配置），或在底部选择「并存安装」新增一份独立音源："
                },
                color = c.muted,
                fontSize = 13.sp,
                lineHeight = 20.sp,
            )
            val candidateScroll = rememberScrollState()
            CompositionLocalProvider(
                LocalBringIntoViewSpec provides rememberEdgeBringIntoViewSpec(12.dp),
                LocalFocusRevealInScroll provides true,
            ) {
                Column(
                    Modifier.fillMaxWidth()
                        .heightIn(max = 220.dp)
                        .viewportScrollFade(candidateScroll)
                        .verticalScroll(candidateScroll),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    replacement.candidates.forEach { candidate ->
                        val oldVer = candidate.metadata.optString("version").ifBlank { "未知版本" }.removePrefix("v")
                        val oldAuthor = candidate.metadata.optString("author").trim()
                        val groupName = if (candidate.subscriptionManaged) {
                            plugins.subscriptionLabel(candidate.origin).ifBlank { "订阅分组" }
                        } else {
                            "单独安装"
                        }
                        val metaLine = listOfNotNull("v$oldVer", oldAuthor.takeIf { it.isNotBlank() }, groupName).joinToString(" · ")
                        val blocker = replacement.replacementBlocker(candidate)
                        if (blocker != null || singleReplaceTarget != null) {
                            Row(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(c.background.copy(alpha = .55f))
                                    .border(1.dp, c.line, RoundedCornerShape(14.dp))
                                    .padding(horizontal = 14.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                PlatformIcon(candidate.platform, Modifier.size(24.dp))
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        "当前已安装：${candidate.displayName}",
                                        color = c.foreground,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        if (blocker != null) "$metaLine · $blocker" else metaLine,
                                        color = c.muted,
                                        fontSize = 12.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (singleReplaceTarget != null) {
                                    Text(
                                        "→ v${newVersion.removePrefix("v")}",
                                        color = c.accent,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        } else {
                            val isFirstReplaceable = candidate.id == replaceable.first().id
                            Row(
                                Modifier.fillMaxWidth()
                                    .keepFocusVisible()
                                    .then(if (isFirstReplaceable) Modifier.focusRequester(primaryFocus) else Modifier)
                                    .auraFocus(RoundedCornerShape(14.dp), 1f)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(c.background.copy(alpha = .55f))
                                    .border(1.dp, c.line, RoundedCornerShape(14.dp))
                                    .tvClickable(
                                        onClick = {
                                            if (!busy) resolvePluginReplacement(replacement.incoming.id, "replace", candidate.id, applyToAll = batchMode)
                                        },
                                        role = Role.Button,
                                    )
                                    .padding(horizontal = 14.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                PlatformIcon(candidate.platform, Modifier.size(24.dp))
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        "覆盖「${candidate.displayName}」",
                                        color = c.foreground,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        "$metaLine · 保留原配置与登录",
                                        color = c.muted,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(if (batchMode) "全部覆盖" else "覆盖更新", color = c.accent, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
            }
            if (remainingCount > 0) {
                Column(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.foreground.copy(alpha = .04f))
                        .border(1.dp, c.line.copy(alpha = .75f), RoundedCornerShape(14.dp))
                        .padding(4.dp),
                ) {
                    PrismSwitchRow(
                        label = "对本次其余 $remainingCount 个待确认音源执行相同操作",
                        checked = applyToRemaining,
                        onCheckedChange = { if (!busy) applyToRemaining = it },
                        modifier = Modifier.focusRequester(batchSwitchFocus)
                            .focusProperties { down = bottomPrimaryFocus },
                        description = "版本降级或多候选歧义项仍会保留单独确认",
                    )
                }
            }
            val buttonUpModifier = if (remainingCount > 0) Modifier.focusProperties { up = batchSwitchFocus } else Modifier
            FlowRow(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PrismAction(
                    if (batchMode) "全部跳过" else "取消",
                    cancelAction,
                    Modifier.widthIn(min = 84.dp)
                        .then(buttonUpModifier)
                        .then(
                            when {
                                replaceable.isEmpty() && !replacement.allowIndependentInstall -> Modifier.focusRequester(primaryFocus)
                                !primaryOnBottom && !replacement.allowIndependentInstall -> Modifier.focusRequester(bottomFallbackFocus)
                                else -> Modifier
                            }
                        ),
                    enabled = !busy,
                )
                if (replacement.allowIndependentInstall) {
                    PrismAction(
                        if (busy && singleReplaceTarget == null) "处理中…" else if (batchMode) "全部并存" else "并存安装",
                        { if (!busy) resolvePluginReplacement(replacement.incoming.id, "new", applyToAll = batchMode) },
                        Modifier.widthIn(min = 96.dp)
                            .then(buttonUpModifier)
                            .then(
                                when {
                                    replaceable.isEmpty() -> Modifier.focusRequester(primaryFocus)
                                    !primaryOnBottom -> Modifier.focusRequester(bottomFallbackFocus)
                                    else -> Modifier
                                }
                            ),
                        primary = replaceable.isEmpty(),
                        enabled = !busy,
                    )
                }
                if (singleReplaceTarget != null) {
                    PrismAction(
                        if (busy) "更新中…" else if (batchMode) "全部覆盖" else "覆盖更新",
                        { if (!busy) resolvePluginReplacement(replacement.incoming.id, "replace", singleReplaceTarget.id, applyToAll = batchMode) },
                        Modifier.widthIn(min = 100.dp)
                            .then(buttonUpModifier)
                            .focusRequester(primaryFocus),
                        primary = true,
                        enabled = !busy,
                    )
                }
            }
        }
    }
}
