package tv.prism.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.catalog.matchesSearchHistory
import tv.prism.library.LibraryState
import tv.prism.library.MusicPlaylist
import tv.prism.library.SavedSubject
import tv.prism.library.Song
import tv.prism.sources.AccountFeedType
import tv.prism.sources.AccountPlaylistItem
import tv.prism.sources.Plugin
import tv.prism.sources.PluginAccountInfo
import tv.prism.sources.Plugins
import tv.prism.ui.LibraryViewModel
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.widgets.ActiveInputSession
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.LocalListScrolling
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismPageHead
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.requestIfAttached

internal data class LibraryPageFocus(
    val nav: FocusRequester,
    val mini: FocusRequester,
    val content: FocusAnchor,
    val header: FocusAnchor,
    val back: FocusAnchor,
    val empty: FocusAnchor,
    val playAll: FocusAnchor,
    val importPlaylist: FocusAnchor,
    val batchConfirm: FocusAnchor,
    val tabs: Map<String, FocusAnchor>,
    val playlists: LazyListState,
    val songs: LazyListState,
    val subjects: LazyListState,
    val cloud: LazyListState,
    val detailFor: (String) -> FocusRequester,
    val trackFor: (String) -> FocusRequester,
    val onFocused: (FocusRequester) -> Unit,
    val onCloudFocusRow: (FocusRequester, Int) -> Unit = { _, _ -> },
    val registerPlaylist: (MusicPlaylist, FocusRequester) -> Unit,
    val registerTrack: (Song, FocusRequester) -> Unit,
    val canAutoFocus: () -> Boolean = { true },
    val playerOpen: Boolean = false,
    val onAutoFocusDone: () -> Unit = {},
)

internal data class LibraryPageActions(
    val playSong: (Song) -> Unit,
    val playAll: (List<Song>) -> Unit,
    val openSubject: (SavedSubject) -> Unit,
    val openPlaylist: (String) -> Unit,
    val closePlaylist: () -> Unit,
    val importPlaylist: (FocusRequester) -> Unit,
    val fillOnPhone: (field: String, query: String, onReturn: () -> Unit, onQuery: (String) -> Unit) -> Unit,
    val discover: () -> Unit,
    val enterManage: () -> Unit,
    val exitManage: () -> Unit,
    val onBack: () -> Unit,
    val confirmSelection: () -> Unit,
    val showListMenu: (FocusRequester) -> Unit,
    val showTrackMenu: (Song, String) -> Unit,
    val showSubjectMenu: (SavedSubject, FocusRequester) -> Unit,
    val showPlaylistMenu: (MusicPlaylist, FocusRequester) -> Unit,
    val onOpenCloudLogin: () -> Unit = {},
    val onOpenCloudSourceConfig: (Plugin) -> Unit = {},
    val onOpenCloudFeed: (Plugin, AccountFeedType, String) -> Unit = { _, _, _ -> },
    val onOpenCloudPlaylist: (Plugin, AccountPlaylistItem, String) -> Unit = { _, _, _ -> },
    val onCloudPlaylistMenu: (Plugin, AccountPlaylistItem, FocusRequester) -> Unit = { _, _, _ -> },
)

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun LibraryPage(
    libraryViewModel: LibraryViewModel,
    libraryState: LibraryState,
    plugins: Plugins,
    readyCloudPlugins: List<Plugin>,
    needsLoginCloudPlugins: List<Plugin>,
    accountInfos: Map<String, PluginAccountInfo>,
    currentSongKey: String?,
    mvCapableIds: Set<String>,
    focus: LibraryPageFocus,
    actions: LibraryPageActions,
    gridColumns: Int = 6,
    cloudColumns: Int = gridColumns,
) {
    val ui by libraryViewModel.state.collectAsState()
    val selectedList = ui.list
    val libraryManage = ui.managing
    val librarySelected = ui.selected
    val hasReadyCloud = readyCloudPlugins.isNotEmpty()
    val hasNeedsLoginCloud = needsLoginCloudPlugins.isNotEmpty()
    val showCloudTab = hasReadyCloud || hasNeedsLoginCloud
    val cloudNeedsLoginOnly = !hasReadyCloud && hasNeedsLoginCloud
    val showingCloud = selectedList == "cloud" && showCloudTab
    val selectedCloudPlugin =
        if (hasReadyCloud)
            readyCloudPlugins.firstOrNull { it.id == ui.cloudSourceId } ?: readyCloudPlugins.first()
        else null
    val showingPlaylists = selectedList == "playlists"
    val isPlaylistDetail = selectedList.startsWith("playlist:")
    val selectedPlaylist =
        if (isPlaylistDetail)
            libraryState.playlists.firstOrNull { "playlist:${it.id}" == selectedList }
        else null
    val libraryTabKey =
        when {
            isPlaylistDetail -> "playlists"
            selectedList == "cloud" && !showCloudTab -> "playlists"
            else -> selectedList
        }
    val deviceProfile = LocalDeviceProfile.current
    val viewport = LocalPrismViewport.current
    val view = LocalView.current
    val inTouchMode = rememberInTouchMode()
    val latestInTouchMode by rememberUpdatedState(inTouchMode)
    val currentGridCols by rememberUpdatedState(gridColumns)
    val windowInfo = LocalWindowInfo.current
    val windowFocused = windowInfo.isWindowFocused
    val inputMode = LocalInputModeManager.current
    LaunchedEffect(Unit) { inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode) }
    fun shouldAutoFocus(): Boolean = focus.canAutoFocus() && !latestInTouchMode
    LaunchedEffect(selectedList, showCloudTab) {
        if (selectedList == "cloud" && !showCloudTab) {
            libraryViewModel.open("playlists")
            if (shouldAutoFocus() && windowInfo.isWindowFocused) {
                inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                repeat(4) {
                    withFrameNanos {}
                    if (!shouldAutoFocus() || !windowInfo.isWindowFocused) return@LaunchedEffect
                    if (focus.tabs["playlists"].requestIfAttached()) return@LaunchedEffect
                }
            }
        }
    }
    LaunchedEffect(selectedCloudPlugin?.id, showingCloud) {
        val resolvedId = selectedCloudPlugin?.id ?: return@LaunchedEffect
        if (showingCloud && ui.cloudSourceId != resolvedId) {
            libraryViewModel.selectCloudSource(resolvedId)
        }
    }
    LaunchedEffect(ui.openingPlaylist, selectedPlaylist?.id, windowFocused) {
        val id = ui.openingPlaylist ?: return@LaunchedEffect
        val playlist = selectedPlaylist
        if (playlist?.id != id) {
            if (libraryState.playlists.none { it.id == id }) libraryViewModel.finishPlaylistOpen(id)
            return@LaunchedEffect
        }
        if (!windowFocused) return@LaunchedEffect
        if (shouldAutoFocus()) {
            val attempts = if (playlist.songs.isEmpty()) 1 else 4
            repeat(attempts) {
                withFrameNanos {}
                if (!windowInfo.isWindowFocused) return@LaunchedEffect
                if (!shouldAutoFocus()) {
                    libraryViewModel.finishPlaylistOpen(id)
                    focus.onAutoFocusDone()
                    return@LaunchedEffect
                }
                inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                if (focus.content.requestIfAttached()) {
                    libraryViewModel.finishPlaylistOpen(id)
                    focus.onAutoFocusDone()
                    return@LaunchedEffect
                }
            }
            if (windowInfo.isWindowFocused && shouldAutoFocus()) {
                inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                if (!focus.back.requestIfAttached() &&
                    !focus.header.requestIfAttached() &&
                    !focus.empty.requestIfAttached()
                ) {
                    runCatching { focus.nav.requestFocus() }
                }
            }
        }
        libraryViewModel.finishPlaylistOpen(id)
        focus.onAutoFocusDone()
    }
    LaunchedEffect(ui.returningPlaylist, windowFocused) {
        val id = ui.returningPlaylist ?: return@LaunchedEffect
        if (!windowFocused) return@LaunchedEffect
        val cols = currentGridCols.coerceAtLeast(1)
        val index = libraryState.playlists.indexOfFirst { it.id == id }
        if (shouldAutoFocus()) {
            inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
            withFrameNanos {}
            if (!windowInfo.isWindowFocused) return@LaunchedEffect
            if (shouldAutoFocus()) {
                inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                val restored =
                    index >= 0 &&
                        focus.detailFor("playlist:$id").requestAfterScroll {
                            focus.playlists.scrollToItem(index / cols)
                        }
                if (!restored) focus.tabs["playlists"].requestIfAttached()
            }
        } else if (index >= 0) {
            withFrameNanos {}
            runCatching { focus.playlists.scrollToItem(index / cols) }
        }
        libraryViewModel.finishPlaylistReturn(id)
        focus.onAutoFocusDone()
    }
    LaunchedEffect(ui.returningCloudFocus, showingCloud, selectedCloudPlugin?.id, windowFocused) {
        val key = ui.returningCloudFocus ?: return@LaunchedEffect
        if (!showingCloud) {
            libraryViewModel.finishCloudFocusReturn()
            focus.onAutoFocusDone()
            return@LaunchedEffect
        }
        if (!windowFocused) return@LaunchedEffect
        if (shouldAutoFocus()) {
            inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
            repeat(2) { withFrameNanos {} }
            if (!windowInfo.isWindowFocused) return@LaunchedEffect
            if (shouldAutoFocus()) {
                inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                val restored = focus.detailFor(key).requestAfterScroll {
                    if (key.startsWith("library-cloud-card:")) focus.cloud.scrollToItem(0)
                }
                if (!restored && !focus.content.requestIfAttached()) {
                    focus.tabs["cloud"].requestIfAttached()
                }
            }
        }
        libraryViewModel.finishCloudFocusReturn()
        focus.onAutoFocusDone()
    }
    val c = LocalPrismColors.current
    val scrollingList =
        when (selectedList) {
            "artists",
            "albums" -> focus.subjects
            "playlists" -> focus.playlists
            "cloud" -> focus.cloud
            else -> focus.songs
        }
    var findingSong by remember(selectedList) { mutableStateOf(false) }
    var query by remember(selectedList) { mutableStateOf("") }
    val filterButton = remember { FocusAnchor() }
    val filterInput = remember { FocusAnchor() }
    fun closeFilter() {
        if (!latestInTouchMode) {
            filterButton.requestIfAttached()
        }
        findingSong = false
        query = ""
    }
    LaunchedEffect(libraryManage) {
        if (libraryManage) {
            findingSong = false
            query = ""
        }
    }
    CompositionLocalProvider(LocalListScrolling provides { scrollingList.isScrollInProgress }) {
        val backKey = Modifier.onPreviewKeyEvent { event ->
            if (event.key != Key.Back || ActiveInputSession.isEditing || (!findingSong && selectedPlaylist == null)) {
                return@onPreviewKeyEvent false
            }
            if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) {
                if (findingSong) closeFilter() else actions.onBack()
            }
            true
        }
        Column(Modifier.fillMaxSize().then(backKey)) {
            // Each tab owns one kind of collection; album favorites are saved album entities.
            val showingSubjects = selectedList in setOf("artists", "albums")
            val subjectKind = if (selectedList == "artists") "artist" else "album"
            val artistSubjects = remember(libraryState.subjects) {
                libraryState.subjects.filter { it.kind == "artist" }
            }
            val albumSubjects = remember(libraryState.subjects) {
                libraryState.subjects.filter { it.kind == "album" }
            }
            val savedSheets = remember(libraryState.subjects) {
                libraryState.subjects.filter { it.kind == "sheet" }
            }
            val visibleSubjects = if (subjectKind == "artist") artistSubjects else albumSubjects
            val songs =
                when {
                    showingSubjects -> emptyList()
                    selectedList == "recent" -> libraryState.recent
                    selectedPlaylist != null -> selectedPlaylist.songs
                    else -> libraryState.favorites
                }
            val listName =
                when {
                    selectedList == "recent" -> "最近播放"
                    selectedList == "artists" -> "收藏的歌手"
                    selectedList == "albums" -> "收藏的专辑"
                    selectedPlaylist != null -> selectedPlaylist.name
                    showingPlaylists -> "我的歌单"
                    else -> "收藏的歌曲"
                }
            val gridFindThreshold = gridColumns.coerceAtLeast(1)
            val canFind = !libraryManage && !showingCloud && when {
                showingSubjects ->
                    visibleSubjects.isNotEmpty() && (visibleSubjects.size > gridFindThreshold || findingSong)
                showingPlaylists -> {
                    val totalPlaylists = libraryState.playlists.size + savedSheets.size
                    totalPlaylists > 0 && (totalPlaylists > gridFindThreshold || findingSong)
                }
                else -> songs.isNotEmpty()
            }
            val filterActive = findingSong && canFind
            val term = if (filterActive) query.trim() else ""
            val findLabel = when {
                showingPlaylists -> "查找歌单"
                showingSubjects && subjectKind == "artist" -> "查找歌手"
                showingSubjects -> "查找专辑"
                else -> "查找歌曲"
            }
            val matches = filteredLibraryItems(songs, term.takeUnless { showingSubjects || showingPlaylists }.orEmpty()) { song, query ->
                matchesSearchHistory(song.title, query) || matchesSearchHistory(song.artist, query)
            }
            val subjectMatches = filteredLibraryItems(visibleSubjects, term.takeIf { showingSubjects }.orEmpty()) { subject, query ->
                matchesSearchHistory(subject.title, query)
            }
            val playlistTerm = term.takeIf { showingPlaylists }.orEmpty()
            val playlistMatches = filteredLibraryItems(libraryState.playlists, playlistTerm) { playlist, query ->
                matchesSearchHistory(playlist.name, query)
            }
            val sheetMatches = filteredLibraryItems(savedSheets, playlistTerm) { sheet, query ->
                matchesSearchHistory(sheet.title, query)
            }
            LaunchedEffect(filterActive) {
                if (filterActive) {
                    repeat(4) {
                        withFrameNanos {}
                        if (filterInput.requestIfAttached()) return@LaunchedEffect
                    }
                }
            }
            LaunchedEffect(term) {
                if (filterActive) scrollingList.scrollToItem(0)
            }
            val manageTargets =
                remember(showingCloud, showingSubjects, showingPlaylists, visibleSubjects, libraryState.playlists, songs) {
                    when {
                        showingCloud -> emptyList()
                        showingSubjects -> visibleSubjects.map { it.key }
                        showingPlaylists -> libraryState.playlists.map { it.id }
                        else -> songs.map { it.key }
                    }
                }
            val allChosen =
                manageTargets.isNotEmpty() && manageTargets.all { it in librarySelected }
            val headerEdges =
                Modifier.focusProperties {
                    if (selectedPlaylist != null && !deviceProfile.isTv && focus.back.attached) {
                        up = focus.back.requester
                    } else {
                        up = focus.nav
                    }
                    when {
                        focus.content.attached -> down = focus.content.requester
                        focus.empty.attached -> down = focus.empty.requester
                        else -> down = focus.mini
                    }
                }
            val batchVerb =
                when {
                    selectedList == "recent" -> "删除记录"
                    showingSubjects -> "移除收藏"
                    showingPlaylists -> "删除歌单"
                    selectedPlaylist != null -> "移出歌单"
                    else -> "取消收藏"
                }
            val batchUnit =
                when {
                    selectedList == "recent" -> "条"
                    showingSubjects || showingPlaylists -> "个"
                    else -> "首"
                }
            if (selectedPlaylist != null) {
                PrismPageHead("歌单详情") {
                    if (!deviceProfile.isTv) {
                        PrismAction(
                            "返回歌单",
                            { actions.closePlaylist() },
                            Modifier.focusAnchor(focus.back).focusProperties { up = focus.nav },
                        )
                    }
                }
            }
            val belowTabs =
                Modifier.focusProperties {
                    up = focus.nav
                    when {
                        focus.content.attached -> down = focus.content.requester
                        focus.empty.attached -> down = focus.empty.requester
                        focus.header.attached -> down = focus.header.requester
                        else -> down = focus.mini
                    }
                }
            /* The empty-collection exit keeps the same spot and padding
            across the five tabs; Up returns to the active tab. */
            val emptyActionEdges =
                Modifier.focusAnchor(focus.empty).focusProperties {
                    val tab = focus.tabs.getValue(libraryTabKey)
                    if (tab.attached) up = tab.requester
                    down = focus.mini
                }
            if (selectedPlaylist == null) {
                // Each category shows only its applicable actions; OK on a tab
                // enters the first available action.
                val canPlayAll = !showingCloud && !showingSubjects && !showingPlaylists && songs.isNotEmpty()
                val canImport = showingPlaylists
                val canManage = !showingCloud && manageTargets.isNotEmpty()
                val cloudRefreshFocus = remember { FocusAnchor() }
                val cloudSettingsFocus = remember { FocusRequester() }
                val selectAllFocus = remember { FocusAnchor() }
                val firstAction =
                    when {
                        showingCloud && hasReadyCloud -> cloudRefreshFocus
                        showingCloud -> null
                        libraryManage -> selectAllFocus
                        canPlayAll -> focus.playAll
                        canFind -> filterButton
                        canImport -> focus.importPlaylist
                        canManage -> focus.header
                        else -> null
                    }
                val collectionTabs =
                    listOf(
                        Triple("favorites", "歌曲", libraryState.favorites.size),
                        Triple("albums", "专辑", albumSubjects.size),
                        Triple("artists", "歌手", artistSubjects.size),
                        Triple(
                            "playlists",
                            "歌单",
                            libraryState.playlists.size + savedSheets.size,
                        ),
                    )
                val recentTab = Triple("recent", "最近", libraryState.recent.size)
                val cloudTab = Triple("cloud", "云端", 0)
                val tabs = buildList {
                    addAll(collectionTabs)
                    add(recentTab)
                    if (showCloudTab) add(cloudTab)
                }
                var pendingKeyTabId by remember { mutableStateOf<String?>(null) }
                val tabModifier: (String) -> Modifier = { id ->
                    val index = tabs.indexOfFirst { it.first == id }
                    Modifier.focusAnchor(focus.tabs.getValue(id))
                        .then(belowTabs)
                        .focusProperties {
                            canFocus = !libraryManage || selectedList == id
                            if (libraryManage) {
                                left = FocusRequester.Cancel
                                right = firstAction?.takeIf { it.attached }?.requester ?: FocusRequester.Cancel
                            } else {
                                left = tabs.getOrNull(index - 1)?.let { focus.tabs.getValue(it.first).requester } ?: FocusRequester.Cancel
                                right = tabs.getOrNull(index + 1)?.let { focus.tabs.getValue(it.first).requester }
                                    ?: firstAction?.takeIf { it.attached }?.requester ?: FocusRequester.Cancel
                            }
                        }
                        .onPreviewKeyEvent { event ->
                            if (!libraryManage && event.type == KeyEventType.KeyDown) {
                                val target = when (event.key) {
                                    Key.DirectionLeft -> index - 1
                                    Key.DirectionRight -> index + 1
                                    else -> -1
                                }
                                if (target in tabs.indices) {
                                    val destId = tabs[target].first
                                    inputMode.requestKeyboardModeIfRemote(deviceProfile)
                                    val canSwitchTab =
                                        !libraryManage &&
                                            libraryViewModel.state.value.returningPlaylist == null &&
                                            libraryViewModel.state.value.returningCloudFocus == null
                                    pendingKeyTabId = destId
                                    if (focus.tabs.getValue(destId).requestIfAttached()) {
                                        pendingKeyTabId = null
                                        if (canSwitchTab && selectedList != destId) {
                                            libraryViewModel.open(destId)
                                        }
                                        return@onPreviewKeyEvent true
                                    }
                                } else {
                                    pendingKeyTabId = null
                                }
                            }
                            false
                        }
                        .onFocusChanged {
                            if (it.isFocused) {
                                val fromTabKey = pendingKeyTabId == id
                                if (fromTabKey) pendingKeyTabId = null
                                if (
                                    fromTabKey &&
                                        !libraryManage &&
                                        libraryViewModel.state.value.returningPlaylist == null &&
                                        libraryViewModel.state.value.returningCloudFocus == null
                                ) {
                                    libraryViewModel.open(id)
                                }
                            }
                        }
                }
                val tabLongPress: (String) -> (() -> Unit)? = { id ->
                    if (libraryManage || id == "cloud") null
                    else {
                        {
                            val targetHasAction = when (id) {
                                "favorites" -> libraryState.favorites.isNotEmpty()
                                "albums" -> albumSubjects.isNotEmpty()
                                "artists" -> artistSubjects.isNotEmpty()
                                "playlists" -> true
                                "recent" -> libraryState.recent.isNotEmpty()
                                else -> false
                            }
                            if (targetHasAction) {
                                if (selectedList != id) libraryViewModel.open(id)
                                actions.showListMenu(focus.tabs.getValue(id).requester)
                            }
                        }
                    }
                }
                fun onTabClick(id: String) {
                    if (libraryManage && selectedList != id) return
                    if (selectedList != id) libraryViewModel.open(id)
                    else if (id == "cloud") {
                        if (shouldAutoFocus() && !focus.content.requestIfAttached() && !firstAction.requestIfAttached()) {
                            focus.empty.requestIfAttached()
                        }
                    } else if (shouldAutoFocus() && !firstAction.requestIfAttached() && !focus.content.requestIfAttached()) {
                        focus.empty.requestIfAttached()
                    }
                }
                val renderTabs: @Composable RowScope.() -> Unit = {
                    val compactTabs = viewport.isTightBody
                    val tabGap = if (compactTabs) 2.dp else 4.dp
                    val divPad = if (compactTabs) 4.dp else 8.dp
                    collectionTabs.forEach { (id, label, count) ->
                        PrismLibraryTab(
                            label,
                            count,
                            selectedList == id,
                            { onTabClick(id) },
                            modifier = tabModifier(id),
                            onLongPress = tabLongPress(id),
                        )
                        Spacer(Modifier.width(tabGap))
                    }
                    Box(
                        Modifier.padding(horizontal = divPad)
                            .width(1.dp)
                            .height(18.dp)
                            .background(c.foreground.copy(alpha = .14f))
                    )
                    PrismLibraryTab(
                        recentTab.second,
                        recentTab.third,
                        selectedList == recentTab.first,
                        { onTabClick(recentTab.first) },
                        modifier = tabModifier(recentTab.first),
                        onLongPress = tabLongPress(recentTab.first),
                    )
                    if (showCloudTab) {
                        Box(
                            Modifier.padding(horizontal = divPad)
                                .width(1.dp)
                                .height(18.dp)
                                .background(c.foreground.copy(alpha = .14f))
                        )
                        PrismLibraryTab(
                            cloudTab.second,
                            cloudTab.third,
                            selectedList == cloudTab.first,
                            { onTabClick(cloudTab.first) },
                            modifier = tabModifier(cloudTab.first),
                            showNoticeDot = cloudNeedsLoginOnly,
                            onLongPress = tabLongPress(cloudTab.first),
                        )
                    }
                }
                @OptIn(ExperimentalLayoutApi::class)
                val renderActions: @Composable FlowRowScope.() -> Unit = {
                    if (showingCloud && hasReadyCloud) {
                        LibraryToolbarAction(
                            "刷新",
                            { libraryViewModel.bumpCloudRefresh() },
                            Modifier.focusAnchor(cloudRefreshFocus)
                                .then(headerEdges)
                                .focusProperties {
                                    left = focus.tabs.getValue("cloud").requester
                                    right = cloudSettingsFocus
                                },
                            icon = "refresh",
                        )
                        LibraryToolbarAction(
                            "账号设置",
                            { selectedCloudPlugin?.let(actions.onOpenCloudSourceConfig) },
                            Modifier.focusRequester(cloudSettingsFocus)
                                .then(headerEdges)
                                .focusProperties {
                                    left = cloudRefreshFocus.requester
                                    right = FocusRequester.Cancel
                                },
                            style = LibraryActionStyle.Quiet,
                            icon = "settings",
                        )
                    } else if (!showingCloud && libraryManage) {
                        LibraryToolbarAction(
                            if (allChosen) "取消全选" else "全选",
                            {
                                libraryViewModel.select(
                                    if (allChosen) emptySet() else manageTargets.toSet()
                                )
                            },
                            Modifier.focusAnchor(selectAllFocus)
                                .then(headerEdges)
                                .focusProperties {
                                    left = focus.tabs.getValue(libraryTabKey).requester
                                },
                        )
                        LibraryToolbarAction(
                            if (librarySelected.isNotEmpty())
                                "$batchVerb ${librarySelected.size} $batchUnit"
                            else batchVerb,
                            { actions.confirmSelection() },
                            modifier = Modifier.focusAnchor(focus.batchConfirm).then(headerEdges),
                            style = if (librarySelected.isNotEmpty()) LibraryActionStyle.Primary else LibraryActionStyle.Standard,
                            enabled = librarySelected.isNotEmpty(),
                            destructive = true,
                        )
                        LibraryToolbarAction(
                            "退出管理",
                            { actions.exitManage() },
                            Modifier.focusAnchor(focus.header)
                                .then(headerEdges)
                                .focusProperties { right = FocusRequester.Cancel },
                            style = LibraryActionStyle.Quiet,
                        )
                    } else if (!showingCloud) {
                        if (!showingSubjects && !showingPlaylists && canPlayAll) {
                            LibraryToolbarAction(
                                "播放全部",
                                { actions.playAll(songs) },
                                headerEdges
                                    .focusAnchor(focus.playAll)
                                    .then(
                                        if (firstAction === focus.playAll)
                                            Modifier.focusProperties {
                                                left = focus.tabs.getValue(libraryTabKey).requester
                                            }
                                        else Modifier
                                    ),
                                style = LibraryActionStyle.Primary,
                                enabled = true,
                                icon = "play",
                            )
                        }
                        if (canFind) {
                            LibraryToolbarAction(
                                if (filterActive) "收起查找" else findLabel,
                                { if (filterActive) closeFilter() else findingSong = true },
                                Modifier.focusAnchor(filterButton)
                                    .focusProperties {
                                        if (filterInput.attached) down = filterInput.requester
                                        if (firstAction === filterButton) left = focus.tabs.getValue(libraryTabKey).requester
                                    }
                                    .then(headerEdges),
                                active = filterActive,
                                icon = if (filterActive) "close" else "search",
                            )
                        }
                        if (showingPlaylists) {
                            LibraryToolbarAction(
                                "导入歌单",
                                { actions.importPlaylist(focus.importPlaylist.requester) },
                                headerEdges
                                    .focusAnchor(focus.importPlaylist)
                                    .focusProperties {
                                        if (firstAction === focus.importPlaylist) {
                                            left = focus.tabs.getValue(libraryTabKey).requester
                                        } else if (canFind && filterButton.attached) {
                                            left = filterButton.requester
                                        }
                                        if (canManage && focus.header.attached) {
                                            right = focus.header.requester
                                        }
                                    },
                                style = LibraryActionStyle.AccentSoft,
                                enabled = canImport,
                                icon = "import",
                            )
                        }
                        if (canManage) {
                            LibraryToolbarAction(
                                "管理",
                                { actions.enterManage() },
                                Modifier.focusAnchor(focus.header)
                                    .then(headerEdges)
                                    .focusProperties {
                                        right = FocusRequester.Cancel
                                        when {
                                            showingPlaylists && focus.importPlaylist.attached ->
                                                left = focus.importPlaylist.requester
                                            canFind && filterButton.attached ->
                                                left = filterButton.requester
                                            firstAction === focus.header ->
                                                left = focus.tabs.getValue(libraryTabKey).requester
                                        }
                                    },
                                style = LibraryActionStyle.Quiet,
                                enabled = true,
                                icon = "checklist",
                            )
                        }
                    }
                }
                @OptIn(ExperimentalLayoutApi::class)
                AdaptiveLibraryToolbar(
                    tabs = renderTabs,
                    actions = renderActions,
                    onTabsFocusCleared = { pendingKeyTabId = null },
                )
                val emptyNoToolbarActions = !showingCloud && firstAction == null && !canManage
                val cardGridTab = showingSubjects || showingPlaylists
                Text(
                    when {
                        libraryManage ->
                            if (inTouchMode) "点击勾选条目 · 点「退出管理」返回"
                            else "确定键选择条目 · 返回键退出管理"
                        showingCloud && cloudNeedsLoginOnly ->
                            if (inTouchMode) "轻点下方按钮前往登录并同步云端曲库"
                            else "左右切换分类 · 确定键或下键前往登录同步云端"
                        showingCloud ->
                            if (inTouchMode) "轻点进入推荐或打开歌单 · 长按歌单收藏"
                            else "左右切换分类 · 确定键进入推荐或打开歌单 · 长按收藏歌单"
                        emptyNoToolbarActions ->
                            if (inTouchMode) "轻点下方按钮前往发现页挑选"
                            else "左右切换分类 · 确定键或下键前往发现页挑选"
                        cardGridTab ->
                            if (inTouchMode) "轻点打开详情 · 长按条目打开更多操作"
                            else "左右切换分类 · 确定键进入右侧操作 · 长按打开菜单"
                        else ->
                            if (inTouchMode) "轻点播放 · 点 ⋯ 或长按打开更多操作"
                            else "左右切换分类 · 确定键进入右侧操作 · 长按打开菜单"
                    },
                    color = c.muted,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 12.dp, top = 4.dp, bottom = 6.dp),
                )
            }
            /* 歌单详情没有 tab 行，列表名和条目数留在这条标题里；
            tab 页的列表名与条数已经写在 tab 上，这里不再重复。 */
            if (selectedPlaylist != null) {
                LibraryPlaylistDetailHeader(
                    selectedPlaylist = selectedPlaylist,
                    listName = listName,
                    songsCount = songs.size,
                    libraryManage = libraryManage,
                    librarySelectedCount = librarySelected.size,
                    manageTargetsCount = manageTargets.size,
                    batchVerb = batchVerb,
                    batchUnit = batchUnit,
                    allChosen = allChosen,
                    canFind = canFind,
                    filterActive = filterActive,
                    findLabel = findLabel,
                    isTv = deviceProfile.isTv,
                    headerEdges = headerEdges,
                    backFocus = focus.back,
                    headerFocus = focus.header,
                    batchConfirmFocus = focus.batchConfirm,
                    filterButtonFocus = filterButton,
                    filterInputFocus = filterInput,
                    onToggleSelectAll = {
                        libraryViewModel.select(
                            if (allChosen) emptySet() else manageTargets.toSet()
                        )
                    },
                    onConfirmSelection = actions.confirmSelection,
                    onExitManage = actions.exitManage,
                    onPlayAll = { actions.playAll(songs) },
                    onToggleFind = { if (filterActive) closeFilter() else findingSong = true },
                    onEnterManage = actions.enterManage,
                    onClosePlaylist = actions.closePlaylist,
                )
            }
            if (filterActive) {
                val field = when {
                    showingPlaylists -> "输入歌单名"
                    showingSubjects && subjectKind == "artist" -> "输入歌手名"
                    showingSubjects -> "输入专辑名"
                    else -> "输入歌名或歌手"
                }
                LibraryFilterField(
                    query, { query = it }, field, filterInput, filterButton.requester, focus.content,
                    focus.mini, actions.fillOnPhone,
                )
            }
            if (showingCloud && selectedCloudPlugin != null) {
                LibraryCloudPanel(
                    readyPlugins = readyCloudPlugins,
                    selectedPlugin = selectedCloudPlugin,
                    accountInfos = accountInfos,
                    plugins = plugins,
                    refreshNonce = ui.cloudRefreshNonce,
                    listState = focus.cloud,
                    entryFocus = focus.content,
                    tabFocus = focus.tabs.getValue("cloud"),
                    miniFocus = focus.mini,
                    detailFocus = focus.detailFor,
                    onFocused = focus.onFocused,
                    onFocusRow = focus.onCloudFocusRow,
                    onSelectSource = libraryViewModel::selectCloudSource,
                    onOpenFeed = actions.onOpenCloudFeed,
                    onOpenPlaylist = actions.onOpenCloudPlaylist,
                    onPlaylistMenu = actions.onCloudPlaylistMenu,
                    onOpenSourceConfig = actions.onOpenCloudSourceConfig,
                    canAutoFocus = focus.canAutoFocus,
                    playerOpen = focus.playerOpen,
                    gridColumns = cloudColumns,
                )
            } else if (showingCloud) {
                LibraryCloudLoginPrompt(
                    needsLoginPlugins = needsLoginCloudPlugins,
                    actionModifier = emptyActionEdges,
                    onFocused = focus.onFocused,
                    emptyRequester = focus.empty.requester,
                    onOpenLogin = actions.onOpenCloudLogin,
                )
            } else if (showingSubjects || showingPlaylists) {
                LibraryCollections(
                    subjectKind = subjectKind.takeIf { showingSubjects },
                    visibleSubjects = subjectMatches.orEmpty(),
                    filterInput = filterInput.takeIf { filterActive },
                    filterMessage = if (filterActive) {
                        when {
                            showingPlaylists && (playlistMatches == null || sheetMatches == null) -> "正在查找…"
                            showingPlaylists -> "没有匹配的歌单"
                            subjectMatches == null -> "正在查找…"
                            subjectKind == "artist" -> "没有匹配的歌手"
                            else -> "没有匹配的专辑"
                        }
                    } else null,
                    playlists = playlistMatches.orEmpty(),
                    savedSheets = sheetMatches.orEmpty(),
                    managing = libraryManage,
                    selectedKeys = librarySelected,
                    listState = if (showingSubjects) focus.subjects else focus.playlists,
                    libraryContentFocus = focus.content,
                    libraryHeaderFocus = focus.header,
                    tab = focus.tabs.getValue(libraryTabKey),
                    miniFocus = focus.mini,
                    emptyActionEdges = emptyActionEdges,
                    detailFocus = focus.detailFor,
                    onFocus = focus.onFocused,
                    registerPlaylist = focus.registerPlaylist,
                    onDiscover = actions.discover,
                    onImport = { actions.importPlaylist(focus.empty.requester) },
                    onPickSubject = { subject ->
                        if (libraryManage) libraryViewModel.toggle(subject.key)
                        else actions.openSubject(subject)
                    },
                    onSubjectMenu = actions.showSubjectMenu,
                    onPickPlaylist = {
                        if (libraryManage) libraryViewModel.toggle(it.id)
                        else actions.openPlaylist(it.id)
                    },
                    onPlaylistMenu = actions.showPlaylistMenu,
                    gridColumns = gridColumns,
                )
            } else {
                val favoriteKeys = remember(libraryState.favorites) {
                    libraryState.favorites.mapTo(HashSet()) { it.key }
                }
                LibraryTrackList(
                    songs = matches.orEmpty(),
                    highlight = term,
                    filterInput = filterInput.takeIf { filterActive },
                    managing = libraryManage,
                    selectedKeys = librarySelected,
                    allSelected = allChosen,
                    onToggleSelectAll = {
                        val currentSelected = libraryViewModel.state.value.selected
                        val allCurrentlyChosen =
                            manageTargets.isNotEmpty() && manageTargets.all { it in currentSelected }
                        libraryViewModel.select(
                            if (allCurrentlyChosen) emptySet() else manageTargets.toSet()
                        )
                    },
                    currentSongKey = currentSongKey,
                    mvCapableIds = mvCapableIds,
                    favoriteKeys = if (selectedList == "favorites") emptySet() else favoriteKeys,
                    emptyMessage =
                        when {
                            matches == null -> "正在查找歌曲…"
                            filterActive -> "没有匹配的歌曲"
                            selectedPlaylist != null -> "这个歌单里还没有歌"
                            selectedList == "favorites" -> "播放时按收藏，歌曲会出现在这里"
                            else -> "播过的歌会自动记在这里"
                        },
                    emptyAction = if (selectedPlaylist == null && !filterActive) actions.discover else null,
                    emptyActionEdges = emptyActionEdges,
                    listState = focus.songs,
                    entry = focus.content,
                    tab =
                        focus.tabs.getValue(libraryTabKey).takeIf {
                            selectedPlaylist == null && !libraryManage
                        },
                    header = focus.header,
                    trackFocus = focus.trackFor,
                    onFocus = focus.onFocused,
                    registerTrack = focus.registerTrack,
                    onPick = {
                        if (libraryManage) libraryViewModel.toggle(it.key) else actions.playSong(it)
                    },
                    onMenu = { actions.showTrackMenu(it, selectedList) },
                )
            }
        }
    }
}
