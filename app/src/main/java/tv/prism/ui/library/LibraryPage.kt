package tv.prism.ui.library

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import tv.prism.library.LibraryState
import tv.prism.sources.Plugin
import tv.prism.sources.PluginAccountInfo
import tv.prism.sources.Plugins
import tv.prism.ui.LibraryViewModel
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.LocalShellTabActive
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.settings.supportsCloudAccount
import tv.prism.ui.widgets.ActiveInputSession
import tv.prism.ui.widgets.DynamicListFocusMemory
import tv.prism.ui.widgets.DynamicListFocusRecoveryEffect
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.LocalListScrolling
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismPageHead
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.uniqueComposeKeys

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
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
    val pluginsState by plugins.state.collectAsState()
    val selectedList = ui.list
    val libraryManage = ui.managing
    val librarySelected = ui.selected
    val readyCloudIds = remember(readyCloudPlugins) { readyCloudPlugins.mapTo(HashSet()) { it.id } }
    val allCloudPlugins = remember(pluginsState.plugins, readyCloudPlugins, needsLoginCloudPlugins, readyCloudIds) {
        val byId = LinkedHashMap<String, Plugin>()
        pluginsState.plugins.forEach { plugin ->
            if (plugin.enabled && (plugin.supportsCloudAccount() || plugin.id in readyCloudIds)) {
                byId[plugin.id] = plugin
            }
        }
        readyCloudPlugins.forEach { if (it.enabled && it.id !in byId) byId[it.id] = it }
        needsLoginCloudPlugins.forEach { if (it.enabled && it.id !in byId) byId[it.id] = it }
        byId.values.toList()
    }
    val hasReadyCloud = readyCloudPlugins.isNotEmpty()
    val hasAnyCloud = allCloudPlugins.isNotEmpty()
    val showCloudTab = hasAnyCloud
    val cloudNeedsLoginOnly = !hasReadyCloud && hasAnyCloud
    val showingCloud = selectedList == "cloud" && showCloudTab
    val selectedCloudPlugin =
        if (hasAnyCloud) {
            allCloudPlugins.firstOrNull { it.id == ui.cloudSourceId }
                ?: readyCloudPlugins.firstOrNull()
                ?: allCloudPlugins.first()
        } else {
            null
        }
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
    val useSideRail = selectedPlaylist == null && viewport.isTwoColumnSettingsCapable
    val artistCols = if (viewport.isCompactWidth) 3 else maxOf(gridColumns, 6)
    val collectionCols = when {
        viewport.isCompactWidth -> 2
        useSideRail && gridColumns >= 6 -> 5
        else -> gridColumns.coerceAtLeast(1)
    }
    val effectiveCloudCols = if (viewport.isCompactWidth) 2 else maxOf(cloudColumns, 6)

    val view = LocalView.current
    val inTouchMode = rememberInTouchMode()
    val latestInTouchMode by rememberUpdatedState(inTouchMode)
    val currentCollectionCols by rememberUpdatedState(collectionCols)
    val windowInfo = LocalWindowInfo.current
    val windowFocused = windowInfo.isWindowFocused
    val tabActive = LocalShellTabActive.current
    val latestTabActive by rememberUpdatedState(tabActive)
    val inputMode = LocalInputModeManager.current
    LaunchedEffect(Unit) { inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode) }
    fun shouldAutoFocus(): Boolean = latestTabActive && focus.canAutoFocus() && !latestInTouchMode

    val categoryFocusMemory = remember { mutableStateMapOf<String, FocusRequester>() }
    var railHasFocus by remember { mutableStateOf(false) }
    var contentPaneHasFocus by remember { mutableStateOf(false) }
    var categoryPickerOpen by remember { mutableStateOf(false) }
    var categoryTriggerBounds by remember { mutableStateOf(Rect.Zero) }
    var pendingCategoryReturnFocus by remember { mutableStateOf(false) }

    val activeRailAnchor = focus.tabs.getValue(libraryTabKey)
    val leftRailAnchor = activeRailAnchor.takeIf { useSideRail }
    val focusMemoryKey = if (libraryTabKey == "cloud" && selectedCloudPlugin != null) {
        "cloud:${selectedCloudPlugin.id}"
    } else {
        libraryTabKey
    }

    LaunchedEffect(categoryPickerOpen, windowFocused, pendingCategoryReturnFocus, tabActive) {
        if (!tabActive) return@LaunchedEffect
        if (!categoryPickerOpen && pendingCategoryReturnFocus && windowFocused) {
            pendingCategoryReturnFocus = false
            if (!shouldAutoFocus() || focus.playerOpen) return@LaunchedEffect
            repeat(4) {
                withFrameNanos {}
                if (!latestTabActive || !windowInfo.isWindowFocused || !shouldAutoFocus() || focus.playerOpen) return@LaunchedEffect
                inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                if (activeRailAnchor.requestIfAttached()) return@LaunchedEffect
            }
        }
    }

    LaunchedEffect(selectedList, showCloudTab, tabActive) {
        if (!tabActive) return@LaunchedEffect
        if (selectedList == "cloud" && !showCloudTab) {
            libraryViewModel.open("playlists")
            if (shouldAutoFocus() && windowInfo.isWindowFocused) {
                inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                repeat(4) {
                    withFrameNanos {}
                    if (!latestTabActive || !shouldAutoFocus() || !windowInfo.isWindowFocused) return@LaunchedEffect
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
    LaunchedEffect(ui.openingPlaylist, selectedPlaylist?.id, windowFocused, tabActive) {
        if (!tabActive) return@LaunchedEffect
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
                if (!latestTabActive || !windowInfo.isWindowFocused) return@LaunchedEffect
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
            if (latestTabActive && windowInfo.isWindowFocused && shouldAutoFocus()) {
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
    LaunchedEffect(ui.returningPlaylist, windowFocused, tabActive) {
        if (!tabActive) return@LaunchedEffect
        val id = ui.returningPlaylist ?: return@LaunchedEffect
        if (!windowFocused) return@LaunchedEffect
        val cols = currentCollectionCols.coerceAtLeast(1)
        val index = libraryState.playlists.indexOfFirst { it.id == id }
        if (shouldAutoFocus()) {
            inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
            withFrameNanos {}
            if (!latestTabActive || !windowInfo.isWindowFocused) return@LaunchedEffect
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
    LaunchedEffect(ui.returningCloudFocus, showingCloud, selectedCloudPlugin?.id, windowFocused, tabActive) {
        if (!tabActive) return@LaunchedEffect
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
            if (!latestTabActive || !windowInfo.isWindowFocused) return@LaunchedEffect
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
    val selectAllFocus = remember { FocusAnchor() }
    val createPlaylistFocus = remember { FocusAnchor() }
    val shuffleFocus = remember { FocusAnchor() }
    val cloudTopAnchor = remember { FocusAnchor() }
    LaunchedEffect(libraryManage) {
        categoryFocusMemory.remove(focusMemoryKey)
        if (libraryManage) {
            findingSong = false
            query = ""
        }
    }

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
    val sectionTitle =
        when {
            selectedPlaylist != null -> selectedPlaylist.name
            selectedList == "recent" -> "最近播放"
            selectedList == "artists" -> "收藏歌手"
            selectedList == "albums" -> "收藏专辑"
            showingPlaylists -> "我的歌单"
            else -> "收藏歌曲"
        }
    val activeCols = if (showingSubjects && subjectKind == "artist") artistCols else collectionCols
    val gridFindThreshold = activeCols.coerceAtLeast(1)
    val canFindWhenClosed = !libraryManage && !showingCloud && when {
        showingSubjects -> visibleSubjects.size > gridFindThreshold
        showingPlaylists -> (libraryState.playlists.size + savedSheets.size) > gridFindThreshold
        else -> songs.isNotEmpty()
    }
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
    fun closeFilter() {
        val keepButton = canFindWhenClosed
        findingSong = false
        query = ""
        if (shouldAutoFocus()) {
            val moved = (keepButton && filterButton.requestIfAttached()) ||
                focus.content.requestIfAttached() ||
                focus.header.requestIfAttached() ||
                focus.importPlaylist.requestIfAttached() ||
                focus.empty.requestIfAttached() ||
                activeRailAnchor.requestIfAttached()
            if (!moved) runCatching { focus.nav.requestFocus() }
        }
    }
    val term = if (filterActive) query.trim() else ""
    val findLabel = when {
        showingPlaylists -> "查找歌单"
        showingSubjects && subjectKind == "artist" -> "查找歌手"
        showingSubjects -> "查找专辑"
        else -> "查找歌曲"
    }
    val matches = filteredLibraryItems(songs, term.takeUnless { showingSubjects || showingPlaylists }.orEmpty()) { song ->
        listOf(song.title, song.artist)
    }
    val subjectMatches = filteredLibraryItems(visibleSubjects, term.takeIf { showingSubjects }.orEmpty()) { subject ->
        listOf(subject.title)
    }
    val playlistTerm = term.takeIf { showingPlaylists }.orEmpty()
    val playlistMatches = filteredLibraryItems(libraryState.playlists, playlistTerm) { playlist ->
        listOf(playlist.name)
    }
    val sheetMatches = filteredLibraryItems(savedSheets, playlistTerm) { sheet ->
        listOf(sheet.title)
    }
    val filterPending = matches == null || subjectMatches == null || playlistMatches == null || sheetMatches == null
    val filterEmpty = term.isNotEmpty() && when {
        showingSubjects -> subjectMatches.isNullOrEmpty()
        showingPlaylists -> playlistMatches.isNullOrEmpty() && sheetMatches.isNullOrEmpty()
        else -> matches.isNullOrEmpty()
    }
    val listFocusMemory = remember(selectedList) { DynamicListFocusMemory() }
    val listItemKeys = when {
        showingCloud -> emptyList()
        showingSubjects -> remember(subjectMatches) { subjectMatches.orEmpty().map { "subject:${it.key}" } }
        showingPlaylists -> remember(playlistMatches, sheetMatches, libraryManage) {
            playlistMatches.orEmpty().map { "playlist:${it.id}" } +
                if (libraryManage) emptyList() else sheetMatches.orEmpty().map { "sheet:${it.key}" }
        }
        else -> remember(matches) { uniqueComposeKeys(matches.orEmpty()) { it.key } }
    }
    val recordContentFocus: (FocusRequester) -> Unit = { requester ->
        categoryFocusMemory[focusMemoryKey] = requester
        focus.onFocused(requester)
        listFocusMemory.onFocused(null)
    }
    suspend fun focusLibraryListItem(index: Int, key: String): Boolean {
        val cols = activeCols.coerceAtLeast(1)
        val localCount = playlistMatches.orEmpty().size
        val requester = if (showingSubjects || showingPlaylists) focus.detailFor(key) else focus.trackFor(key)
        return requester.requestAfterScroll {
            val row = when {
                // Saved sheets follow the local grid and a section header, even with no local playlists.
                showingPlaylists && index >= localCount ->
                    (localCount + cols - 1) / cols + 1 + (index - localCount) / cols
                showingSubjects || showingPlaylists -> index / cols
                else -> index
            }
            scrollingList.scrollToItem(row)
        }
    }
    LaunchedEffect(filterActive, tabActive) {
        if (!tabActive) return@LaunchedEffect
        if (filterActive) {
            repeat(4) {
                withFrameNanos {}
                if (!latestTabActive) return@LaunchedEffect
                if (filterInput.requestIfAttached()) return@LaunchedEffect
            }
        }
    }
    DynamicListFocusRecoveryEffect(
        itemKeys = listItemKeys,
        memory = listFocusMemory,
        tabActive = tabActive,
        windowFocused = windowFocused,
        blocked = focus.playerOpen || filterActive,
        shouldAutoFocus = ::shouldAutoFocus,
        hasHostFocus = { contentPaneHasFocus || railHasFocus },
        focusItem = ::focusLibraryListItem,
        focusFallback = {
            inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
            val recovered = focus.content.requestIfAttached() || focus.empty.requestIfAttached() ||
                focus.header.requestIfAttached() || focus.back.requestIfAttached() || activeRailAnchor.requestIfAttached()
            if (recovered) true else runCatching { focus.nav.requestFocus() }.getOrDefault(false)
        },
    )
    LaunchedEffect(term, filterPending, filterEmpty) {
        if (filterActive && !filterPending && !filterEmpty) scrollingList.scrollToItem(0)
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
    val allChosen = manageTargets.isNotEmpty() && manageTargets.all { it in librarySelected }
    val batchVerb = when { selectedList == "recent" -> "删除记录"; showingSubjects -> "移除收藏"; showingPlaylists -> "删除歌单"; selectedPlaylist != null -> "移出歌单"; else -> "取消收藏" }
    val batchUnit = when { selectedList == "recent" -> "条"; showingSubjects || showingPlaylists -> "个"; else -> "首" }

    val categories = remember(showCloudTab, selectedList, cloudNeedsLoginOnly) {
        buildList {
            add(LibraryCategoryItem("favorites", "歌曲", "lyric"))
            add(LibraryCategoryItem("albums", "专辑", "album"))
            add(LibraryCategoryItem("artists", "歌手", "artist"))
            add(LibraryCategoryItem("playlists", "歌单", "queue"))
            add(LibraryCategoryItem("recent", "最近", "history"))
            if (showCloudTab || selectedList == "cloud") {
                add(LibraryCategoryItem("cloud", "云端", "cloud", isCloud = true, showNoticeDot = cloudNeedsLoginOnly))
            }
        }
    }
    val activeCategory = categories.firstOrNull { it.id == libraryTabKey } ?: categories.first()

    val canImport = showingPlaylists
    val canCreatePlaylist = showingPlaylists && actions.createPlaylist != null
    val canManage = !showingCloud && manageTargets.isNotEmpty()
    val showTrackQuickPlay = selectedPlaylist == null && !showingCloud && !showingSubjects && !showingPlaylists &&
        !libraryManage && !matches.isNullOrEmpty()

    val firstHeaderAction: FocusAnchor? = when {
        showingCloud -> null
        libraryManage -> selectAllFocus
        canCreatePlaylist -> createPlaylistFocus
        canImport -> focus.importPlaylist
        canFind -> filterButton
        canManage -> focus.header
        else -> null
    }

    val libraryScope = rememberCoroutineScope()
    val hasListContent = !(filterEmpty || filterPending) && when {
        showingCloud -> selectedCloudPlugin != null
        showingSubjects -> !subjectMatches.isNullOrEmpty()
        showingPlaylists -> !playlistMatches.isNullOrEmpty() || !sheetMatches.isNullOrEmpty()
        else -> !matches.isNullOrEmpty()
    }
    fun focusListContent(): Boolean = focusLibraryCategoryContent(
        focus.content, scrollingList, hasListContent, libraryScope,
        showingCloud, showingSubjects, showingPlaylists, activeCols,
        matches, subjectMatches, playlistMatches, sheetMatches,
        focus.trackFor, focus.detailFor,
    )

    fun enterRightPane(): Boolean {
        val remembered = categoryFocusMemory[focusMemoryKey]
        if (remembered != null && runCatching { remembered.requestFocus() }.getOrDefault(false)) {
            return true
        }
        if (showingPlaylists && !libraryManage && !filterActive &&
            libraryState.playlists.isEmpty() && savedSheets.isEmpty() &&
            focus.empty.requestIfAttached()
        ) return true
        return focusListContent() ||
            (showingCloud && cloudTopAnchor.requestIfAttached()) ||
            (showTrackQuickPlay && focus.playAll.requestIfAttached()) ||
            firstHeaderAction.requestIfAttached() ||
            focus.empty.requestIfAttached()
    }

    val headerDownAnchor: FocusAnchor? = when {
        filterActive && filterInput.attached -> filterInput
        showTrackQuickPlay && focus.playAll.attached -> focus.playAll
        focus.content.attached -> focus.content
        focus.empty.attached -> focus.empty
        else -> null
    }
    val playlistCollectionId = selectedPlaylist?.let { "playlist:${it.id}" }
    val playlistResumeIndex = if (selectedPlaylist != null && playlistCollectionId != null) {
        actions.resolveCollectionResume?.invoke(playlistCollectionId, selectedPlaylist.songs)
    } else null
    val playlistResumable = selectedPlaylist != null && !filterActive && term.isBlank() &&
        playlistResumeIndex != null && playlistResumeIndex > 0 && actions.playCollectionAt != null
    val playlistPlayableCount = if (filterActive && term.isNotBlank()) (matches?.size ?: 0) else songs.size
    val playlistCanPlayNow = selectedPlaylist != null && !filterPending && playlistPlayableCount > 0
    val playlistShortHeader = selectedPlaylist != null && viewport.isShortHeight
    val playlistHeaderStacked = viewport.isCompactBody ||
        (viewport.isLargeFont && !(playlistShortHeader && viewport.isExpandedWidth)) ||
        (playlistResumable && canFind && viewport.pageBodyWidth < 760.dp) ||
        (!libraryManage && playlistCanPlayNow && canFind && viewport.pageBodyWidth < 620.dp)
    val backAboveHeaderActions = selectedPlaylist != null && !deviceProfile.isTv &&
        (!playlistShortHeader || playlistHeaderStacked)
    val headerEdges = Modifier
        .downToListOrMini(
            hasContent = hasListContent,
            contentAttached = headerDownAnchor != null,
            onFocusContent = ::focusListContent,
            mini = focus.mini,
            enabled = headerDownAnchor == null,
        )
        .focusProperties {
            up = if (backAboveHeaderActions && focus.back.attached) focus.back.requester else focus.nav
            headerDownAnchor?.let { down = it.requester }
        }

    val emptyVerticalEdges = Modifier
        .downToMiniSafely(focus.mini, cancelWhenUnavailable = false)
        .focusProperties {
            when {
                filterActive && filterInput.attached -> up = filterInput.requester
                firstHeaderAction?.attached == true -> up = firstHeaderAction.requester
                !useSideRail && activeRailAnchor.attached -> up = activeRailAnchor.requester
                else -> up = focus.nav
            }
            down = FocusRequester.Cancel
        }

    val emptyActionEdges = Modifier.focusAnchor(focus.empty)
        .then(emptyVerticalEdges)
        .focusProperties {
            if (leftRailAnchor?.attached == true) left = leftRailAnchor.requester
            right = FocusRequester.Cancel
        }

    val emptyDualPrimaryEdges = Modifier.focusAnchor(focus.empty)
        .then(emptyVerticalEdges)
        .focusProperties {
            if (leftRailAnchor?.attached == true) left = leftRailAnchor.requester
        }

    val emptyDualSecondaryEdges = emptyVerticalEdges.focusProperties {
        right = FocusRequester.Cancel
    }

    val categoryTriggerSlot: (@Composable (Modifier) -> Unit)? = if (!useSideRail && selectedPlaylist == null) {
        { extraMod ->
            LibraryCategoryTrigger(
                label = activeCategory.label,
                onClick = { if (!libraryManage) categoryPickerOpen = true },
                onBoundsChanged = { categoryTriggerBounds = it },
                modifier = Modifier
                    .focusAnchor(activeRailAnchor)
                    .then(extraMod),
            )
        }
    } else null

    val renderNonCloudHeaderActions: @Composable FlowRowScope.() -> Unit = {
        LibraryNonCloudHeaderActions(
            libraryManage = libraryManage,
            allChosen = allChosen,
            selectedCount = librarySelected.size,
            batchVerb = batchVerb,
            batchUnit = batchUnit,
            canCreatePlaylist = canCreatePlaylist,
            canImport = canImport,
            canFind = canFind,
            canManage = canManage,
            filterActive = filterActive,
            findLabel = findLabel,
            useSideRail = useSideRail,
            leftRailAnchor = leftRailAnchor,
            activeRailAnchor = activeRailAnchor,
            headerEdges = headerEdges,
            selectAllFocus = selectAllFocus,
            batchConfirmFocus = focus.batchConfirm,
            headerFocus = focus.header,
            createPlaylistFocus = createPlaylistFocus,
            importPlaylistFocus = focus.importPlaylist,
            filterButtonFocus = filterButton,
            onToggleSelectAll = {
                libraryViewModel.select(if (allChosen) emptySet() else manageTargets.toSet())
            },
            onConfirmSelection = actions.confirmSelection,
            onExitManage = actions.exitManage,
            onCreatePlaylist = actions.createPlaylist,
            onImportPlaylist = actions.importPlaylist,
            onToggleFind = { if (filterActive) closeFilter() else findingSong = true },
            onEnterManage = actions.enterManage,
            onRecordFocus = recordContentFocus,
        )
    }

    val renderMainPane: @Composable ColumnScope.() -> Unit = {
        if (selectedPlaylist != null) {
            LibraryPlaylistDetailHeader(
                selectedPlaylist = selectedPlaylist,
                listName = sectionTitle,
                songsCount = songs.size,
                libraryManage = libraryManage,
                librarySelectedCount = librarySelected.size,
                manageTargetsCount = manageTargets.size,
                batchVerb = batchVerb,
                batchUnit = batchUnit,
                allChosen = allChosen,
                canFind = canFind,
                filterActive = filterActive,
                filterTerm = term,
                filteredSongsCount = matches?.size,
                filterPending = filterPending,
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
                onPlayAll = {
                    val list = matches.orEmpty()
                    val playFrom = actions.playCollectionAt
                    if (!filterActive && term.isBlank() && playFrom != null && playlistCollectionId != null) {
                        playFrom(list, 0, playlistCollectionId)
                    } else {
                        actions.playAll(list)
                    }
                },
                resumeIndex = playlistResumeIndex,
                onResumeFrom = actions.playCollectionAt?.let { playFrom ->
                    playlistCollectionId?.let { cid ->
                        { startIdx -> playFrom(selectedPlaylist.songs, startIdx, cid) }
                    }
                },
                onToggleFind = { if (filterActive) closeFilter() else findingSong = true },
                onEnterManage = actions.enterManage,
                onClosePlaylist = actions.closePlaylist,
                selectAllFocus = selectAllFocus,
                stackHeader = playlistHeaderStacked,
                navFocus = focus.nav,
                downFocus = headerDownAnchor,
            )
        } else if (!showingCloud) {
            LibrarySectionHeader(
                title = sectionTitle,
                leadingTrigger = categoryTriggerSlot?.let { trigger ->
                    {
                        trigger(
                            Modifier
                                .downToMiniSafely(focus.mini, enabled = headerDownAnchor == null, cancelWhenUnavailable = false)
                                .focusProperties {
                                    left = FocusRequester.Cancel
                                    right = firstHeaderAction?.takeIf { it.attached }?.requester ?: FocusRequester.Cancel
                                    up = focus.nav
                                    headerDownAnchor?.let { down = it.requester }
                                },
                        )
                    }
                },
                actions = renderNonCloudHeaderActions,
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
                leftFocus = leftRailAnchor,
                playAllFocus = focus.playAll.takeIf { showTrackQuickPlay },
                emptyFocus = focus.empty,
            )
        }

        if (showTrackQuickPlay) {
            LibraryTrackQuickPlayBar(
                matches = matches.orEmpty(),
                hasListContent = hasListContent,
                filterActive = filterActive,
                useSideRail = useSideRail,
                leftRailAnchor = leftRailAnchor,
                activeRailAnchor = activeRailAnchor,
                firstHeaderAction = firstHeaderAction,
                filterInput = filterInput,
                playAllFocus = focus.playAll,
                shuffleFocus = shuffleFocus,
                contentFocus = focus.content,
                navFocus = focus.nav,
                miniFocus = focus.mini,
                onFocusContent = ::focusListContent,
                onPlayAll = actions.playAll,
                onPlayShuffle = actions.playShuffle,
                onRecordFocus = recordContentFocus,
            )
        }

        if (filterEmpty || filterPending) {
            val type = when {
                showingSubjects -> subjectKind
                showingPlaylists -> "sheet"
                else -> "music"
            }
            LibraryFilterEmptyState(
                query = term,
                pending = filterPending,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                searchEdges = emptyDualPrimaryEdges,
                clearEdges = emptyDualSecondaryEdges,
                onSearch = { actions.searchForType(type, term) },
                onClear = ::closeFilter,
            )
        } else if (showingCloud && selectedCloudPlugin != null) {
            LibraryCloudPanel(
                readyPlugins = readyCloudPlugins,
                selectedPlugin = selectedCloudPlugin,
                accountInfos = accountInfos,
                plugins = plugins,
                refreshNonce = ui.cloudRefreshNonce,
                listState = focus.cloud,
                entryFocus = focus.content,
                tabFocus = activeRailAnchor,
                miniFocus = focus.mini,
                detailFocus = focus.detailFor,
                onFocused = recordContentFocus,
                onFocusRow = focus.onCloudFocusRow,
                onSelectSource = libraryViewModel::selectCloudSource,
                onOpenFeed = actions.onOpenCloudFeed,
                onOpenPlaylist = actions.onOpenCloudPlaylist,
                onPlaylistMenu = actions.onCloudPlaylistMenu,
                onOpenSourceConfig = actions.onOpenCloudSourceConfig,
                canAutoFocus = focus.canAutoFocus,
                playerOpen = focus.playerOpen,
                gridColumns = effectiveCloudCols,
                onRefresh = { libraryViewModel.bumpCloudRefresh() },
                leftRailFocus = leftRailAnchor,
                navFocus = focus.nav,
                categoryTrigger = categoryTriggerSlot,
                categoryTriggerFocus = activeRailAnchor.takeIf { !useSideRail },
                allPlugins = allCloudPlugins,
                onManageCloudAccounts = actions.onManageCloudAccounts ?: actions.onOpenCloudLogin,
                topBarAnchor = cloudTopAnchor,
            )
        } else if (showingCloud) {
            LibraryCloudLoginPrompt(
                needsLoginPlugins = needsLoginCloudPlugins,
                actionModifier = emptyActionEdges,
                onFocused = recordContentFocus,
                emptyRequester = focus.empty.requester,
                onOpenLogin = actions.onOpenCloudLogin,
                accountInfos = accountInfos,
                leftFocus = leftRailAnchor,
                categoryTrigger = categoryTriggerSlot,
                navFocus = focus.nav,
            )
        } else if (showingSubjects || showingPlaylists) {
            val favoriteKeys = remember(libraryState.favorites) {
                libraryState.favorites.mapTo(HashSet()) { it.key }
            }
            val hasDualEmptyActions = showingPlaylists && !filterActive && actions.createPlaylist != null
            LibraryCollections(
                subjectKind = subjectKind.takeIf { showingSubjects },
                visibleSubjects = subjectMatches.orEmpty(),
                filterInput = filterInput.takeIf { filterActive },
                playlists = playlistMatches.orEmpty(),
                savedSheets = sheetMatches.orEmpty(),
                managing = libraryManage,
                selectedKeys = librarySelected,
                listState = if (showingSubjects) focus.subjects else focus.playlists,
                libraryContentFocus = focus.content,
                libraryHeaderFocus = focus.header,
                tab = activeRailAnchor,
                miniFocus = focus.mini,
                emptyActionEdges = if (hasDualEmptyActions) emptyDualPrimaryEdges else emptyActionEdges,
                detailFocus = focus.detailFor,
                onFocus = recordContentFocus,
                onItemFocus = listFocusMemory::onFocused,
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
                gridColumns = activeCols,
                recentSongs = libraryState.recent,
                activePlugins = pluginsState.plugins,
                onPlayRecentSong = actions.playSong,
                onRecentSongMenu = { song -> actions.showTrackMenu(song, "recent", null, null) },
                currentSongKey = currentSongKey,
                mvCapableIds = mvCapableIds,
                favoriteKeys = favoriteKeys,
                leftFocus = leftRailAnchor,
                upFocus = firstHeaderAction,
                navFocus = focus.nav,
                onSearchSubject = { actions.searchForType(subjectKind, "") },
                onCreatePlaylist = actions.createPlaylist?.let { create -> { create(focus.empty.requester) } },
                emptySecondaryActionEdges = emptyDualSecondaryEdges,
            )
        } else {
            val favoriteKeys = remember(libraryState.favorites) {
                libraryState.favorites.mapTo(HashSet()) { it.key }
            }
            val trackEmptyIcon = when { selectedPlaylist != null -> "playlist"; selectedList == "favorites" -> "heart"; else -> "recent" }
            val trackEmptyMessage = when { selectedPlaylist != null -> "这个歌单里还没有歌"; selectedList == "favorites" -> "还没有收藏的歌曲"; else -> "还没有播放记录" }
            val trackEmptySubtitle = when {
                selectedPlaylist != null -> "在任意歌曲菜单中选择「加入歌单」，就能收进这里"
                selectedList == "favorites" -> "播放时点亮爱心，喜欢的音乐就会出现在这里"
                else -> "听过的歌曲会按收听顺序留在这里"
            }
            val trackEmptyAction: (() -> Unit)? = when {
                selectedPlaylist != null -> null
                selectedList == "favorites" -> actions.discover
                else -> { -> actions.searchForType("music", "") }
            }
            val trackEmptyActionLabel = if (selectedList == "favorites") "去发现" else "去搜索"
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
                emptyMessage = trackEmptyMessage,
                emptyAction = trackEmptyAction,
                emptyActionEdges = emptyActionEdges,
                listState = focus.songs,
                entry = focus.content,
                tab = activeRailAnchor.takeIf { selectedPlaylist == null && !libraryManage && !useSideRail },
                header = firstHeaderAction ?: focus.header,
                trackFocus = focus.trackFor,
                onFocus = recordContentFocus,
                onItemFocus = listFocusMemory::onFocused,
                registerTrack = focus.registerTrack,
                onPick = {
                    if (libraryManage) libraryViewModel.toggle(it.key) else actions.playSong(it)
                },
                onMenu = { song, rowFocus, originKey -> actions.showTrackMenu(song, selectedList, rowFocus, originKey) },
                leftFocus = leftRailAnchor,
                upFocus = focus.playAll.takeIf { showTrackQuickPlay },
                emptyActionLabel = trackEmptyActionLabel,
                emptyIcon = trackEmptyIcon,
                emptySubtitle = trackEmptySubtitle,
            )
        }
    }

    CompositionLocalProvider(LocalListScrolling provides { scrollingList.isScrollInProgress }) {
        val backKey = Modifier.onPreviewKeyEvent { event ->
            if (event.key != Key.Back || ActiveInputSession.isEditing || categoryPickerOpen) {
                return@onPreviewKeyEvent false
            }
            val handleInPage = when {
                findingSong -> true
                selectedPlaylist != null -> true
                libraryManage -> false
                useSideRail && contentPaneHasFocus -> true
                useSideRail && railHasFocus -> true
                else -> false
            }
            if (!handleInPage) return@onPreviewKeyEvent false
            if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) {
                when {
                    findingSong -> closeFilter()
                    selectedPlaylist != null -> actions.onBack()
                    useSideRail && contentPaneHasFocus -> activeRailAnchor.requestIfAttached()
                    useSideRail && railHasFocus -> runCatching { focus.nav.requestFocus() }
                }
            }
            true
        }
        Column(Modifier.fillMaxSize().then(backKey)) {
            if (selectedPlaylist != null) {
                if (!playlistShortHeader) {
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
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .onFocusChanged { contentPaneHasFocus = it.hasFocus },
                ) {
                    renderMainPane()
                }
            } else if (useSideRail) {
                var pendingKeyTabId by remember { mutableStateOf<String?>(null) }
                val railItemModifier: (LibraryCategoryItem, Int) -> Modifier = { item, index ->
                    val id = item.id
                    Modifier
                        .focusAnchor(focus.tabs.getValue(id))
                        .focusProperties {
                            canFocus = !libraryManage || selectedList == id
                            left = FocusRequester.Cancel
                            right = FocusRequester.Cancel
                            if (libraryManage) {
                                up = FocusRequester.Cancel
                                down = FocusRequester.Cancel
                            } else {
                                up = if (index == 0) focus.nav else focus.tabs.getValue(categories[index - 1].id).requester
                                down = if (index == categories.lastIndex) FocusRequester.Cancel else focus.tabs.getValue(categories[index + 1].id).requester
                            }
                        }
                        .onPreviewKeyEvent { event ->
                            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            if (event.key == Key.DirectionRight) {
                                if (!libraryManage && selectedList != id) {
                                    libraryViewModel.open(id)
                                    libraryScope.launch {
                                        repeat(2) { withFrameNanos { } }
                                        if (latestTabActive && libraryViewModel.state.value.list == id) enterRightPane()
                                    }
                                    return@onPreviewKeyEvent true
                                }
                                enterRightPane()
                                return@onPreviewKeyEvent true
                            }
                            if (!libraryManage) {
                                val target = when (event.key) {
                                    Key.DirectionUp -> index - 1
                                    Key.DirectionDown -> index + 1
                                    else -> -1
                                }
                                if (target in categories.indices) {
                                    val destId = categories[target].id
                                    inputMode.requestKeyboardModeIfRemote(deviceProfile)
                                    val canSwitch =
                                        !libraryManage &&
                                            libraryViewModel.state.value.returningPlaylist == null &&
                                            libraryViewModel.state.value.returningCloudFocus == null
                                    pendingKeyTabId = destId
                                    if (focus.tabs.getValue(destId).requestIfAttached()) {
                                        pendingKeyTabId = null
                                        if (canSwitch && selectedList != destId) {
                                            libraryViewModel.open(destId)
                                        }
                                        return@onPreviewKeyEvent true
                                    }
                                } else {
                                    pendingKeyTabId = null
                                    if (event.key == Key.DirectionDown && index == categories.lastIndex) {
                                        return@onPreviewKeyEvent runCatching { focus.mini.requestFocus() }.getOrDefault(false)
                                    }
                                }
                            }
                            false
                        }
                        .onFocusChanged { state ->
                            if (state.isFocused) {
                                val fromRailKey = pendingKeyTabId == id
                                if (fromRailKey) pendingKeyTabId = null
                                if (
                                    fromRailKey &&
                                        !libraryManage &&
                                        libraryViewModel.state.value.returningPlaylist == null &&
                                        libraryViewModel.state.value.returningCloudFocus == null
                                ) {
                                    libraryViewModel.open(id)
                                }
                            }
                        }
                }
                val railLongPress: (LibraryCategoryItem) -> (() -> Unit)? = { item ->
                    val id = item.id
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
                Row(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(top = if (viewport.isShortHeight) 0.dp else 6.dp),
                ) {
                    LibrarySideRail(
                        items = categories,
                        selectedId = libraryTabKey,
                        itemModifier = railItemModifier,
                        onSelect = { item ->
                            if (libraryManage && selectedList != item.id) return@LibrarySideRail
                            if (selectedList != item.id) {
                                libraryViewModel.open(item.id)
                            } else if (shouldAutoFocus()) {
                                enterRightPane()
                            }
                        },
                        onLongPress = railLongPress,
                        onRailFocusChanged = { hasFocus ->
                            railHasFocus = hasFocus
                            if (!hasFocus) pendingKeyTabId = null
                        },
                    )
                    Spacer(Modifier.width(if (viewport.isExpandedWidth) 26.dp else 16.dp))
                    Column(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .onFocusChanged { contentPaneHasFocus = it.hasFocus },
                    ) {
                        renderMainPane()
                    }
                }
            } else {
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .onFocusChanged { contentPaneHasFocus = it.hasFocus },
                ) {
                    renderMainPane()
                }
            }
        }

        if (categoryPickerOpen) {
            LibraryCategoryPickerPopup(
                categories = categories,
                selectedId = libraryTabKey,
                anchor = categoryTriggerBounds,
                onDismiss = {
                    categoryPickerOpen = false
                    pendingCategoryReturnFocus = true
                },
                onSelect = { chosen ->
                    categoryPickerOpen = false
                    pendingCategoryReturnFocus = true
                    if (chosen.id != selectedList) libraryViewModel.open(chosen.id)
                },
            )
        }
    }
}
