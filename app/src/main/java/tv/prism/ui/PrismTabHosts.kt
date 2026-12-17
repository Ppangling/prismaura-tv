package tv.prism.ui

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.focus.FocusRequester
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import kotlinx.coroutines.launch
import org.json.JSONObject
import tv.prism.CollectionMenuTarget
import tv.prism.MainActivity
import tv.prism.toggleRadio
import tv.prism.TrackMenuTarget
import tv.prism.library.LibraryState
import tv.prism.library.SavedSubject
import tv.prism.playback.PlaybackPhase
import tv.prism.sources.AccountFeedType
import tv.prism.sources.Plugin
import tv.prism.sources.PluginAccountInfo
import tv.prism.sources.PluginWorkers
import tv.prism.sources.PluginsState
import tv.prism.updates.AppUpdateState
import tv.prism.ui.home.HomePage
import tv.prism.ui.home.HomePageActions
import tv.prism.ui.home.HomePageFocus
import tv.prism.ui.home.HomePageState
import tv.prism.ui.home.HomePlaylistOrigin
import tv.prism.ui.library.LibraryPage
import tv.prism.ui.library.LibraryPageActions
import tv.prism.ui.library.LibraryPageFocus
import tv.prism.ui.search.SearchPage
import tv.prism.ui.search.SearchPageActions
import tv.prism.ui.search.SearchPageFocus
import tv.prism.ui.settings.*
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.RestoreFocusAfterDialog
import tv.prism.ui.widgets.requestIfAttached

@Composable
internal fun MainActivity.HomeTabHost(
    pluginsState: PluginsState,
    activePlugins: List<Plugin>,
    libraryState: LibraryState,
    updateState: AppUpdateState,
    showUpdatePrompt: Boolean,
    navTabFocus: FocusRequester,
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    returningHomePlaylist: HomePlaylistOrigin?,
    onSetHomePlaylistOrigin: (HomePlaylistOrigin?) -> Unit,
    onClearReturningHomePlaylist: () -> Unit,
    onOpenSources: (Boolean) -> Unit,
    onOpenPhone: (FocusRequester?) -> Unit,
    onResetDiscoveryRoot: () -> Unit,
    entryFocus: (String) -> FocusAnchor?,
) {
    val latestActivePlugins by rememberUpdatedState(activePlugins)
    val latestOnOpenSources by rememberUpdatedState(onOpenSources)
    val latestOnOpenPhone by rememberUpdatedState(onOpenPhone)
    val latestOnResetDiscoveryRoot by rememberUpdatedState(onResetDiscoveryRoot)
    val latestOnSetHomePlaylistOrigin by rememberUpdatedState(onSetHomePlaylistOrigin)
    val latestEntryFocus by rememberUpdatedState(entryFocus)

    val mini = shellFocus.miniFocus.takeIf { !shellFocus.homeHeaderVisible && queue.getOrNull(queueIndex) != null }
    val focus = remember(navTabFocus, shellFocus, overlays, mini) {
        HomePageFocus(
            navTabFocus,
            mini,
            shellFocus.heroFocus,
            overlays.guideHelpFocus,
            shellFocus.homeBodyFocus,
            shellFocus.homePlayerFocus,
            shellFocus.homePlayerButtonFocus,
            shellFocus.updatePromptFocus,
            shellFocus.radioCardFocus,
            shellFocus.homeListState,
            shellFocus.homeRowStates,
            shellFocus::detailFocus,
            { latestEntryFocus("home") },
        )
    }

    val actions = remember(shellFocus, overlays) {
        HomePageActions(
            showUpdate = {
                overlays.updateOrigin = page to shellFocus.updatePromptFocus.requester
                updateDialogOpen = true
            },
            skipUpdate = appUpdates::skip,
            openSources = { add -> latestOnOpenSources(add) },
            showGuide = { overlays.guideOpen = true },
            continuePlayback = {
                if (playing && playbackPhase != PlaybackPhase.Failed) {
                    pausePlayback()
                } else if (queue.isNotEmpty()) {
                    overlays.playerOrigin = page to (
                        if (latestActivePlugins.isEmpty()) shellFocus.homePlayerFocus else shellFocus.heroFocus
                    ).requester
                    playerMenuRestoreRow = null
                    playerOpen = true
                    if (!playing || playbackPhase == PlaybackPhase.Failed) {
                        resumePlayback()
                    }
                } else if (latestActivePlugins.isEmpty()) {
                    settingsViewModel.open("音源")
                    page = "plugins"
                } else {
                    page = "search"
                }
            },
            toggleRadio = { toggleRadio(keepCurrent = false) },
            openRadioMenu = { radioMenuOpen = true },
            discover = {
                latestOnResetDiscoveryRoot()
                page = "discover"
            },
            manageShelves = {
                settingsViewModel.open("推荐")
                page = "plugins"
            },
            openPlaylists = { origin ->
                latestOnSetHomePlaylistOrigin(origin)
                libraryViewModel.open(origin.playlistId?.let { "playlist:$it" } ?: "playlists")
                page = "library"
            },
            playShelf = { songs, shuffle -> playCollection(songs, shuffle) },
            playSong = { playSingle(it) },
            openTrackMenu = { song, list, requester, originFocus ->
                overlays.menuReturnFocus = requester
                overlays.trackMenu = TrackMenuTarget(song, list, originFocus = originFocus)
            },
            toggleFavorite = { song -> toggleFavorite(song) },
            openQueue = {
                overlays.queueOrigin = page to (shellFocus.homeFocusMemory.value ?: shellFocus.heroFocus.requester)
                queueOpen = true
            },
            openRemote = { latestOnOpenPhone(null) },
            togglePlayback = {
                if (playing && playbackPhase != PlaybackPhase.Failed) {
                    pausePlayback()
                } else if (queue.isNotEmpty()) {
                    resumePlayback()
                } else if (latestActivePlugins.isEmpty()) {
                    settingsViewModel.open("音源")
                    page = "plugins"
                } else {
                    page = "search"
                }
            },
            openPlayer = { origin ->
                if (queue.isNotEmpty()) {
                    overlays.playerOrigin = page to (
                        origin
                            ?: (if (latestActivePlugins.isEmpty()) shellFocus.homePlayerFocus else shellFocus.heroFocus).requester
                    )
                    playerMenuRestoreRow = null
                    playerOpen = true
                }
            },
            openArtist = { song ->
                openSubjectFromShell(shellFocus, overlays, song, "artist", originFocus = "home:hero")
            },
            openRecommendation = { sheet ->
                val recSource = tv.prism.catalog.Discovery.select(latestActivePlugins, recommendationPluginId) { it.recommendations }
                if (recSource != null) {
                    openBrowse(recSource, sheet, "sheet", originFocus = "home:hero")
                } else {
                    latestOnResetDiscoveryRoot()
                    page = "discover"
                }
            },
            openSearch = { page = "search" },
            previousTrack = { step(-1) },
            nextTrack = { step(1) },
            importPlaylist = {
                overlays.importOrigin = page to (shellFocus.homeFocusMemory.value ?: shellFocus.homeBodyFocus.requester)
                overlays.importDialog = true
            },
            openCloudAccounts = {
                settingsViewModel.open("云端账号")
                page = "plugins"
            },
            openFavorites = {
                libraryViewModel.open("favorites")
                page = "library"
            },
        )
    }

    val playbackFailed = playbackPhase == PlaybackPhase.Failed
    val currentHeroSong = queue.getOrNull(queueIndex)
    var playedInSession by remember { mutableStateOf(false) }
    LaunchedEffect(playing) {
        if (playing) playedInSession = true
    }
    val canOpenHeroArtist = remember(currentHeroSong, activePlugins) {
        currentHeroSong != null && activePlugins.any { plugin ->
            plugin.id == currentHeroSong.pluginId && plugin.capabilities.has("artistWorks")
        }
    }
    val hasCloudAccountSources = remember(activePlugins) {
        activePlugins.any { it.supportsCloudAccount() }
    }
    val hasSearchSources = remember(activePlugins) {
        activePlugins.any { it.capabilities.has("search") }
    }
    val hasDiscoverSources = remember(activePlugins) {
        activePlugins.any { it.capabilities.charts || it.capabilities.recommendations }
    }
    val hasImportSources = remember(activePlugins) {
        activePlugins.any { it.capabilities.has("importSheet") || it.capabilities.has("importItem") }
    }
    val cachedHomeRecommendations = remember(activePlugins, recommendationPluginId, discoverySession.recommendationContext, discoverySession.recommendations) {
        val recSource = tv.prism.catalog.Discovery.select(activePlugins, recommendationPluginId) { it.recommendations }
        if (recSource != null && discoverySession.recommendationContext.startsWith("${recSource.id}|")) {
            discoverySession.recommendations
        } else {
            emptyList()
        }
    }
    HomePage(
        state = HomePageState(
            library = libraryState,
            hiddenShelves = homeShelfHidden,
            hasActiveSources = activePlugins.isNotEmpty(),
            hasInstalledSources = pluginsState.plugins.isNotEmpty(),
            hasCloudAccountSources = hasCloudAccountSources,
            hasSearchSources = hasSearchSources,
            hasDiscoverSources = hasDiscoverSources,
            hasImportSources = hasImportSources,
            hasQueue = queue.isNotEmpty(),
            song = currentHeroSong,
            playing = playing &&
                playbackState != Player.STATE_IDLE &&
                playbackState != Player.STATE_ENDED &&
                !playbackFailed,
            updateVersion = updateState.release?.tag.takeIf { showUpdatePrompt },
            radioActive = tv.prism.playback.ActiveQueue.radio,
            radioLoading = radioLoading,
            radioStatus = radioStatus,
            playbackFailed = playbackFailed,
            resumePositionMs = if (playing || playbackFailed) 0L else positionMs,
            canOpenArtist = canOpenHeroArtist,
            cachedRecommendations = cachedHomeRecommendations,
            sessionRestored = !playedInSession && !playing && positionMs > 0L,
        ),
        focus = focus,
        actions = actions,
        returnToPlaylist = returningHomePlaylist,
        onPlaylistFocusRestored = onClearReturningHomePlaylist,
        onCardFocused = {
            shellFocus.homeFocusMemory.value = it
            shellFocus.bodyFocusMemory.value = it
        },
        isPlayerOverlayOpen = { playerOpen || activeMv != null },
    )
}

@Composable
internal fun MainActivity.SearchTabHost(
    allPlugins: List<Plugin>,
    activePlugins: List<Plugin>,
    pluginSignature: String,
    libraryState: LibraryState,
    mvCapableIds: Set<String>,
    navTabFocus: FocusRequester,
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    onShowSubjectMenu: (Plugin, String, JSONObject, FocusRequester) -> Unit,
) {
    val latestAllPlugins by rememberUpdatedState(allPlugins)
    val latestActivePlugins by rememberUpdatedState(activePlugins)
    val latestOnShowSubjectMenu by rememberUpdatedState(onShowSubjectMenu)

    fun applySearchSources(
        next: Set<String>,
        preferredId: String? = null,
        focusResults: Boolean = false,
    ) {
        if (next == searchSources) return
        val uiBefore = searchViewModel.state.value
        val resetFromEmptyState = next.isEmpty() &&
            !uiBefore.filtersOpen &&
            uiBefore.term.isNotBlank() &&
            uiBefore.draft.trim() == uiBefore.term.trim() &&
            uiBefore.songs.isEmpty() &&
            uiBefore.entities.isEmpty()
        val shouldFocusResults = focusResults || resetFromEmptyState
        searchSources = next
        if (preferredId != null && preferredId in next) selectedPlugin = preferredId
        else if (next.size == 1) selectedPlugin = next.first()
        val scopedTypes = searchTypeChoices(latestActivePlugins.filter { next.isEmpty() || it.id in next })
        if (scopedTypes.none { it.first == searchType }) {
            searchType = scopedTypes.firstOrNull()?.first ?: "music"
        }
        focusSearchResults = shouldFocusResults
        val query = uiBefore.draft
        if (query.isNotBlank()) {
            search(query, focusResults = shouldFocusResults, navigating = true)
        } else {
            searchSession.cancel()
            searchViewModel.clearResults()
        }
    }

    val focus = remember(
        navTabFocus,
        shellFocus,
        shellFocus.searchListState,
        shellFocus.searchFocusMemory,
    ) {
        SearchPageFocus(
            navTabFocus,
            shellFocus.miniFocus,
            shellFocus.searchInputFocus,
            shellFocus.searchSourceFocus,
            shellFocus.searchChipFocus,
            shellFocus.searchResultsFocus,
            shellFocus.searchMoreFocus,
            shellFocus.searchListState,
            shellFocus.searchNavigationScope,
            shellFocus.searchFocusMemory,
            shellFocus::detailFocus,
            shellFocus::trackFocus,
            { song, requester -> shellFocus.detailCardFocus["song:${song.key}"] = requester },
            { shellFocus.bodyFocusMemory.value = it },
        )
    }

    val actions = remember(overlays) {
        SearchPageActions(
            submit = { query, append -> search(query, append = append) },
            fallbackType = { type -> searchType = type },
            changeType = { type, focusResults ->
                if (searchType != type) {
                    searchType = type
                    val query = searchViewModel.state.value.draft
                    if (query.isNotBlank()) {
                        search(query, focusResults = focusResults, navigating = true)
                    } else {
                        searchSession.cancel()
                        searchViewModel.clearResults()
                    }
                }
            },
            selectSource = { id ->
                val next = if (id == null || searchSources == setOf(id)) emptySet() else setOf(id)
                applySearchSources(next, id)
            },
            toggleSource = { id ->
                val next = if (id == null) emptySet() else if (id in searchSources) searchSources - id else searchSources + id
                applySearchSources(next, id)
            },
            cancelResultsFocus = { focusSearchResults = false },
            fillOnPhone = { draft, onReturn ->
                phoneSessions.openForm(
                    listOf("keyword" to "搜索关键词"),
                    mapOf("keyword" to draft),
                    title = "填写搜索关键词",
                    message = "填写后回到电视按搜索，不会自动切页或播放。",
                    onReturn = onReturn,
                ) {
                    searchViewModel.editDraft(it["keyword"].orEmpty().take(120))
                }
            },
            clearHistory = { type ->
                if (type == "artist") saveRecentArtists(emptyList())
                searchHistory = searchHistory - type
                saveSearchHistory()
                status = "已清空当前分类的搜索历史"
            },
            openRecentArtist = { _, artist -> openSavedSubject(artist) },
            addSource = {
                settingsViewModel.open("音源")
                page = "plugins"
            },
            play = ::playSingle,
            showTrackMenu = { overlays.trackMenu = TrackMenuTarget(it, originFocus = "song:${it.key}") },
            openEntity = { type, entity ->
                if (entity.pluginId == EASTER_EGG_PLUGIN_ID) {
                    openShellvonEasterEgg(tv.prism.ui.search.searchEntityFocusKey(type, entity))
                } else {
                    val targetPlugin = latestAllPlugins.firstOrNull { it.id == entity.pluginId }
                    if (targetPlugin == null) {
                        status = "所属音源未安装，无法打开详情"
                    } else if (!targetPlugin.enabled) {
                        status = "音源「${targetPlugin.displayName}」已停用，请先在设置中启用"
                    } else {
                        if (type == "artist") {
                            val artist = SavedSubject(targetPlugin.id, "artist", entity.data, targetPlugin.displayName)
                            saveRecentArtists((listOf(artist) + recentArtists.filterNot { old -> old.key == artist.key }).take(8))
                        }
                        openBrowse(targetPlugin, entity.data, type)
                    }
                }
            },
            showEntityMenu = { type, entity, requester ->
                latestAllPlugins.firstOrNull { it.id == entity.pluginId }?.let {
                    latestOnShowSubjectMenu(it, type, entity.data, requester)
                }
            },
        )
    }

    val typeChoices = remember(activePlugins, searchSources) {
        searchTypeChoices(activePlugins.filter { searchSources.isEmpty() || it.id in searchSources })
    }

    SearchPage(
        searchViewModel,
        plugins,
        activePlugins,
        pluginSignature,
        libraryState,
        typeChoices,
        searchHistory,
        recentArtists,
        hotSearchCache,
        searchBusy,
        busy,
        playerOpen,
        shellFocus.navFocused,
        focusSearchResults,
        queue.getOrNull(queueIndex)?.key,
        mvCapableIds,
        focus,
        actions,
        searchNotice = status,
    )
}

@Composable
internal fun MainActivity.LibraryTabHost(
    allPlugins: List<Plugin>,
    readyCloudPlugins: List<Plugin>,
    needsLoginCloudPlugins: List<Plugin>,
    accountInfos: Map<String, PluginAccountInfo>,
    libraryActiveFeed: AccountFeedRoute?,
    feedRefreshNonce: Int,
    libraryState: LibraryState,
    mvCapableIds: Set<String>,
    sheetGridCols: Int,
    accountFeedCols: Int,
    navTabFocus: FocusRequester,
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    shouldAutoFocus: () -> Boolean,
    onCloseAccountFeed: (Boolean) -> Unit,
    onOpenPlaylistTable: (String) -> Unit,
    onClosePlaylistTable: () -> Unit,
    onResetDiscoveryRoot: () -> Unit,
    onEnterLibraryManage: () -> Unit,
    onExitLibraryManage: () -> Unit,
    onShowSubjectMenu: (Plugin, String, JSONObject, FocusRequester) -> Unit,
) {
    val tabActive by rememberUpdatedState(LocalShellTabActive.current)
    val feedPlugin = libraryActiveFeed?.let { route -> allPlugins.firstOrNull { it.id == route.pluginId } }
    if (libraryActiveFeed != null && feedPlugin != null && feedPlugin.enabled &&
        libraryActiveFeed.type.isSupportedBy(feedPlugin.capabilities)
    ) {
        val feedFavoriteKeys = remember(libraryState.favorites) {
            libraryState.favorites.mapTo(HashSet()) { it.key }
        }
        val feedHandoffToken = shellFocus.focusHandoff?.takeIf {
            it.target == SubpageFocusTarget.AccountFeed(
                libraryActiveFeed.pluginId,
                libraryActiveFeed.type,
                libraryActiveFeed.origin,
            )
        }?.token
        AccountFeedPage(
            plugin = feedPlugin,
            type = libraryActiveFeed.type,
            plugins = plugins,
            refreshNonce = feedRefreshNonce,
            listState = shellFocus.accountFeedListState,
            entryFocus = shellFocus.accountFeedEntryFocus,
            navFocus = navTabFocus,
            miniFocus = shellFocus.miniFocus,
            focusMemory = shellFocus.accountFeedFocusMemory,
            bodyFocusMemory = shellFocus.bodyFocusMemory,
            detailFocus = shellFocus::detailFocus,
            trackFocus = shellFocus::trackFocus,
            registerTrackFocus = { key, requester -> shellFocus.detailCardFocus[key] = requester },
            currentSongKey = queue.getOrNull(queueIndex)?.key,
            favoriteKeys = feedFavoriteKeys,
            mvCapableIds = mvCapableIds,
            qualityTagOf = ::qualityTagOf,
            playerOpen = playerOpen,
            pendingReturnFocus = pendingReturnFocus.isNotBlank(),
            canAutoFocus = {
                tabActive &&
                    ((!shellFocus.isTopNavPreview(page) && !shellFocus.navFocused) || feedHandoffToken != null) &&
                    !playerOpen && shouldAutoFocus()
            },
            onAutoFocusDone = { feedHandoffToken?.let(shellFocus::consumeFocusHandoff) },
            backLabel = "返回云端",
            onBack = { onCloseAccountFeed(true) },
            onOpenPlaylist = { item, focusKey ->
                openBrowse(feedPlugin, item.copyRaw(), "sheet", originFocus = focusKey)
            },
            onPlaylistMenu = { item, requester ->
                onShowSubjectMenu(feedPlugin, "sheet", item.copyRaw(), requester)
            },
            onPlayAll = { songs, shuffle -> playCollection(songs, shuffle = shuffle) },
            onPlayRadar = { songs, startIndex, loadedPage, hasMore, shuffle ->
                if (songs.isNotEmpty()) {
                    playPersonalRadar(
                        feedPlugin,
                        songs,
                        startIndex = if (startIndex < 0) songs.indices.random() else startIndex,
                        loadedPage = loadedPage,
                        hasMore = hasMore,
                        shuffle = shuffle,
                    )
                }
            },
            onPlaySong = { song -> playSingle(song) },
            onTrackMenu = { song, originKey ->
                overlays.trackMenu = TrackMenuTarget(song, originFocus = originKey)
            },
            gridColumns = accountFeedCols,
        )
    } else {
        val cloudHandoffToken = shellFocus.focusHandoff?.takeIf {
            it.target is SubpageFocusTarget.LibraryCloud
        }?.token
        val latestAllPlugins by rememberUpdatedState(allPlugins)
        val latestNeedsLoginCloudPlugins by rememberUpdatedState(needsLoginCloudPlugins)
        val latestCloudHandoffToken by rememberUpdatedState(cloudHandoffToken)
        val latestShouldAutoFocus by rememberUpdatedState(shouldAutoFocus)
        val latestOnOpenPlaylistTable by rememberUpdatedState(onOpenPlaylistTable)
        val latestOnClosePlaylistTable by rememberUpdatedState(onClosePlaylistTable)
        val latestOnResetDiscoveryRoot by rememberUpdatedState(onResetDiscoveryRoot)
        val latestOnEnterLibraryManage by rememberUpdatedState(onEnterLibraryManage)
        val latestOnExitLibraryManage by rememberUpdatedState(onExitLibraryManage)
        val latestOnShowSubjectMenu by rememberUpdatedState(onShowSubjectMenu)

        val focus = remember(
            navTabFocus,
            shellFocus,
            shellFocus.librarySongListState,
            shellFocus.librarySubjectListState,
            shellFocus.libraryCloudListState,
            shellFocus.libraryCloudFocusMemory,
            playerOpen,
        ) {
            LibraryPageFocus(
                navTabFocus,
                shellFocus.miniFocus,
                shellFocus.libraryContentFocus,
                shellFocus.libraryHeaderFocus,
                shellFocus.playlistBackFocus,
                shellFocus.libraryEmptyFocus,
                shellFocus.libraryPlayAllFocus,
                shellFocus.libraryImportFocus,
                shellFocus.libraryBatchConfirmFocus,
                shellFocus.libraryTabs,
                shellFocus.libraryPlaylistListState,
                shellFocus.librarySongListState,
                shellFocus.librarySubjectListState,
                shellFocus.libraryCloudListState,
                shellFocus::detailFocus,
                shellFocus::trackFocus,
                { shellFocus.bodyFocusMemory.value = it },
                { requester, row -> shellFocus.libraryCloudFocusMemory.value = requester to row },
                { list, requester -> shellFocus.detailCardFocus["playlist:${list.id}"] = requester },
                { song, requester -> shellFocus.detailCardFocus["song:${song.key}"] = requester },
                canAutoFocus = {
                    tabActive &&
                        (!shellFocus.isTopNavPreview(page) || latestCloudHandoffToken != null) &&
                        !playerOpen && latestShouldAutoFocus()
                },
                playerOpen = playerOpen,
                onAutoFocusDone = { latestCloudHandoffToken?.let(shellFocus::consumeFocusHandoff) },
            )
        }

        val actions = remember(shellFocus, overlays) {
            LibraryPageActions(
                playSong = { playSingle(it) },
                playAll = { playCollection(it) },
                playCollectionAt = { songs, startIndex, collectionId ->
                    playCollection(songs, shuffle = false, startIndex = startIndex, collectionId = collectionId)
                },
                resolveCollectionResume = { collectionId, songs ->
                    val unusedRevision = collectionProgress.revision
                    if (unusedRevision >= 0) collectionProgress.resolveIndex(collectionId, songs) else null
                },
                playShuffle = { playCollection(it, shuffle = true) },
                openSubject = { subject ->
                    val originKey = if (subject.kind == "sheet") "sheet:${subject.key}" else "subject:${subject.key}"
                    openSavedSubject(subject, originFocus = originKey)
                },
                openPlaylist = { latestOnOpenPlaylistTable(it) },
                closePlaylist = { latestOnClosePlaylistTable() },
                importPlaylist = { origin ->
                    overlays.importOrigin = page to origin
                    overlays.importDialog = true
                },
                fillOnPhone = { field, query, onReturn, onQuery ->
                    phoneSessions.openForm(
                        listOf("keyword" to field),
                        mapOf("keyword" to query),
                        title = "填写查找关键词",
                        message = "支持拼音首字母。提交后，电视会直接筛选当前列表。",
                        onReturn = onReturn,
                    ) { values -> onQuery(values["keyword"].orEmpty().take(120)) }
                },
                discover = {
                    latestOnResetDiscoveryRoot()
                    page = "discover"
                },
                enterManage = { latestOnEnterLibraryManage() },
                exitManage = { latestOnExitLibraryManage() },
                onBack = { onBackPressedDispatcher.onBackPressed() },
                confirmSelection = {
                    if (libraryViewModel.state.value.selected.isEmpty()) status = "先用确定键选中要处理的条目"
                    else overlays.confirmBatchOpen = true
                },
                showListMenu = {
                    overlays.menuReturnFocus = it
                    overlays.libraryListMenu = true
                },
                showTrackMenu = { song, list, requester, originKey ->
                    if (requester != null) overlays.menuReturnFocus = requester
                    overlays.trackMenu = TrackMenuTarget(song, list, originKey ?: "song:${song.key}")
                },
                showSubjectMenu = { subject, requester ->
                    overlays.menuReturnFocus = requester
                    overlays.subjectMenu = subject
                },
                showPlaylistMenu = { list, requester ->
                    overlays.menuReturnFocus = requester
                    overlays.collectionMenu = CollectionMenuTarget(list.name, list.songs, list.id)
                },
                onOpenCloudLogin = {
                    pluginViewModel.closeAccountFeed(rememberReturn = false)
                    val singleTarget = latestNeedsLoginCloudPlugins.singleOrNull()
                    if (singleTarget != null) {
                        shellFocus.requestSubpageFocus(SubpageFocusTarget.PluginConfig(singleTarget.id))
                    } else {
                        shellFocus.requestSubpageFocus(SubpageFocusTarget.SettingsSection("音源"))
                    }
                    settingsViewModel.open("音源")
                    pluginViewModel.configure(singleTarget?.id)
                    page = "plugins"
                },
                onOpenCloudSourceConfig = { targetPlugin ->
                    pluginViewModel.closeAccountFeed(rememberReturn = false)
                    shellFocus.requestSubpageFocus(SubpageFocusTarget.PluginConfig(targetPlugin.id))
                    settingsViewModel.open("音源")
                    pluginViewModel.configure(targetPlugin.id)
                    page = "plugins"
                },
                onOpenCloudFeed = { targetPlugin, feedType, focusKey ->
                    shellFocus.requestSubpageFocus(
                        SubpageFocusTarget.AccountFeed(
                            pluginId = targetPlugin.id,
                            type = feedType,
                            origin = AccountFeedOrigin.LIBRARY_CLOUD,
                        )
                    )
                    pluginViewModel.openAccountFeed(
                        pluginId = targetPlugin.id,
                        type = feedType,
                        origin = AccountFeedOrigin.LIBRARY_CLOUD,
                        returnFocusKey = focusKey,
                    )
                },
                onOpenCloudPlaylist = { targetPlugin, item, focusKey ->
                    openBrowse(targetPlugin, item.copyRaw(), "sheet", originFocus = focusKey)
                },
                onCloudPlaylistMenu = { targetPlugin, item, requester ->
                    latestOnShowSubjectMenu(targetPlugin, "sheet", item.copyRaw(), requester)
                },
                onManageCloudAccounts = {
                    pluginViewModel.closeAccountFeed(rememberReturn = false)
                    pluginViewModel.configure(null)
                    shellFocus.requestSubpageFocus(SubpageFocusTarget.SettingsSection("云端账号"))
                    settingsViewModel.open("云端账号")
                    page = "plugins"
                },
                searchForType = { type, query ->
                    searchSources = emptySet()
                    searchViewModel.showFilters(false)
                    searchType = type
                    searchViewModel.setTerm("")
                    searchViewModel.editDraft(query)
                    page = "search"
                    if (query.isNotBlank()) {
                        search(query, navigating = true)
                    } else {
                        searchSession.cancel()
                        searchViewModel.clearResults()
                        focusSearchResults = false
                    }
                },
            )
        }

        LibraryPage(
            libraryViewModel,
            libraryState,
            plugins,
            readyCloudPlugins,
            needsLoginCloudPlugins,
            accountInfos,
            queue.getOrNull(queueIndex)?.key,
            mvCapableIds,
            focus,
            actions,
            gridColumns = sheetGridCols,
            cloudColumns = sheetGridCols,
        )
    }
}

@Composable
internal fun MainActivity.SettingsTabHost(
    pluginsState: PluginsState,
    activePlugins: List<Plugin>,
    configuredId: String?,
    pluginActiveFeed: AccountFeedRoute?,
    returningFeed: AccountFeedType?,
    feedRefreshNonce: Int,
    settingsSection: String,
    libraryState: LibraryState,
    mvCapableIds: Set<String>,
    updateState: AppUpdateState,
    cacheBytes: Long?,
    clearingCache: Boolean,
    accountFeedCols: Int,
    navTabFocus: FocusRequester,
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    shouldAutoFocus: () -> Boolean,
    onCloseAccountFeed: (Boolean) -> Unit,
    onCloseConfig: () -> Unit,
    onClearCache: () -> Unit,
    onOpenBackupHub: (FocusRequester?) -> Unit,
    onShowSubjectMenu: (Plugin, String, JSONObject, FocusRequester) -> Unit,
) {
    val selected = pluginsState.plugins.firstOrNull { it.id == configuredId }
    val feedPlugin = pluginActiveFeed?.let { route -> pluginsState.plugins.firstOrNull { it.id == route.pluginId } }
    val tabActive = LocalShellTabActive.current
    val latestTabActive by rememberUpdatedState(tabActive)
    val settingsScroll = rememberScrollState()
    val sourcesListState = rememberLazyListState()
    val uiScope = rememberCoroutineScope()
    var openedFeedFromCloudSection by remember { mutableStateOf(false) }
    var cloudFeedReturnKey by remember { mutableStateOf<String?>(null) }
    fun closeCloudSectionFeed() {
        val returnKey = cloudFeedReturnKey
        openedFeedFromCloudSection = false
        cloudFeedReturnKey = null
        if (!latestTabActive) return
        shellFocus.clearFocusHandoff()
        shellFocus.accountFeedFocusMemory.value = null
        shellFocus.bodyFocusMemory.value = null
        pluginViewModel.configure(null)
        if (shouldAutoFocus()) {
            uiScope.launch {
                repeat(8) {
                    withFrameNanos { }
                    if (!latestTabActive || !shouldAutoFocus()) return@launch
                    val target = returnKey?.let { shellFocus.detailCardFocus[it] }
                    if (target != null && runCatching { target.requestFocus() }.getOrDefault(false)) return@launch
                }
                if (latestTabActive && shouldAutoFocus()) {
                    shellFocus.sectionEntryFocus.getValue("云端账号").requestIfAttached() ||
                        shellFocus.sectionFocus.getValue("云端账号").requestIfAttached()
                }
            }
        }
    }
    LaunchedEffect(pluginActiveFeed, tabActive) {
        if (openedFeedFromCloudSection && pluginActiveFeed == null) {
            if (tabActive) {
                closeCloudSectionFeed()
            } else {
                openedFeedFromCloudSection = false
                cloudFeedReturnKey = null
            }
        }
    }
    LaunchedEffect(settingsSection) {
        settingsScroll.scrollTo(0)
        sourcesListState.scrollToItem(0)
    }
    LaunchedEffect(developerMode, settingsSection) {
        if (!developerMode && settingsSection == "开发者诊断") {
            settingsViewModel.open("关于")
        }
    }
    var diagnosticsDialogOpen by remember { mutableStateOf(false) }
    var diagnosticsDisplayProfile by remember { mutableStateOf<String?>(null) }
    var diagnosticsReport by remember { mutableStateOf<String?>(null) }
    var diagnosticsNonce by remember { mutableIntStateOf(0) }
    var diagnosticsOrigin by remember { mutableStateOf<FocusRequester?>(null) }
    LaunchedEffect(diagnosticsDialogOpen, diagnosticsNonce, diagnosticsDisplayProfile) {
        if (!diagnosticsDialogOpen) {
            diagnosticsReport = null
            return@LaunchedEffect
        }
        diagnosticsReport = null
        diagnosticsReport = buildDiagnosticsReportMarkdown(diagnosticsDisplayProfile)
    }
    fun openDiagnosticsExport(displayProfile: String) {
        diagnosticsOrigin = shellFocus.bodyFocusMemory.value
        diagnosticsDisplayProfile = displayProfile
        diagnosticsDialogOpen = true
        diagnosticsNonce++
    }
    RestoreFocusAfterDialog(
        open = diagnosticsDialogOpen,
        origin = diagnosticsOrigin,
        fallback = shellFocus.sectionFocus.getValue(if (developerMode && settingsSection == "开发者诊断") "开发者诊断" else "关于").requester,
    )
    if (diagnosticsDialogOpen) {
        DiagnosticsExportDialog(
            reportMarkdown = diagnosticsReport,
            onRefresh = { diagnosticsNonce++ },
            onDismiss = { diagnosticsDialogOpen = false },
        )
    }

    if (pluginActiveFeed != null && feedPlugin != null && feedPlugin.enabled &&
        pluginActiveFeed.type.isSupportedBy(feedPlugin.capabilities)
    ) {
        androidx.activity.compose.BackHandler(
            enabled = LocalShellTabActive.current && openedFeedFromCloudSection && !playerOpen && !queueOpen && !overlays.contentMenuOpen,
        ) {
            closeCloudSectionFeed()
        }
        val feedFavoriteKeys = remember(libraryState.favorites) {
            libraryState.favorites.mapTo(HashSet()) { it.key }
        }
        val feedHandoffToken = shellFocus.focusHandoff?.takeIf {
            it.target == SubpageFocusTarget.AccountFeed(
                pluginActiveFeed.pluginId,
                pluginActiveFeed.type,
                pluginActiveFeed.origin,
            )
        }?.token
        AccountFeedPage(
            plugin = feedPlugin,
            type = pluginActiveFeed.type,
            plugins = plugins,
            refreshNonce = feedRefreshNonce,
            listState = shellFocus.accountFeedListState,
            entryFocus = shellFocus.accountFeedEntryFocus,
            navFocus = navTabFocus,
            miniFocus = shellFocus.miniFocus,
            focusMemory = shellFocus.accountFeedFocusMemory,
            bodyFocusMemory = shellFocus.bodyFocusMemory,
            detailFocus = shellFocus::detailFocus,
            trackFocus = shellFocus::trackFocus,
            registerTrackFocus = { key, requester -> shellFocus.detailCardFocus[key] = requester },
            currentSongKey = queue.getOrNull(queueIndex)?.key,
            favoriteKeys = feedFavoriteKeys,
            mvCapableIds = mvCapableIds,
            qualityTagOf = ::qualityTagOf,
            playerOpen = playerOpen,
            pendingReturnFocus = pendingReturnFocus.isNotBlank(),
            canAutoFocus = {
                latestTabActive &&
                    ((!shellFocus.isTopNavPreview(page) && !shellFocus.navFocused) || feedHandoffToken != null) &&
                    !playerOpen && shouldAutoFocus()
            },
            onAutoFocusDone = { feedHandoffToken?.let(shellFocus::consumeFocusHandoff) },
            onBack = {
                if (openedFeedFromCloudSection) closeCloudSectionFeed()
                else onCloseAccountFeed(true)
            },
            onOpenPlaylist = { item, focusKey ->
                openBrowse(feedPlugin, item.copyRaw(), "sheet", originFocus = focusKey)
            },
            onPlaylistMenu = { item, requester ->
                onShowSubjectMenu(feedPlugin, "sheet", item.copyRaw(), requester)
            },
            onPlayAll = { songs, shuffle -> playCollection(songs, shuffle = shuffle) },
            onPlayRadar = { songs, startIndex, loadedPage, hasMore, shuffle ->
                if (songs.isNotEmpty()) {
                    playPersonalRadar(
                        feedPlugin,
                        songs,
                        startIndex = if (startIndex < 0) songs.indices.random() else startIndex,
                        loadedPage = loadedPage,
                        hasMore = hasMore,
                        shuffle = shuffle,
                    )
                }
            },
            onPlaySong = { song -> playSingle(song) },
            onTrackMenu = { song, originKey ->
                overlays.trackMenu = TrackMenuTarget(song, originFocus = originKey)
            },
            gridColumns = accountFeedCols,
        )
    } else if (selected != null) {
        val configHandoffToken = shellFocus.focusHandoff?.takeIf {
            (it.target as? SubpageFocusTarget.PluginConfig)?.pluginId == selected.id
        }?.token
        PluginConfig(
            selected,
            shellFocus.configEntryFocus,
            shellFocus.bodyFocusMemory,
            onCloseConfig,
            plugins,
            busy,
            lifecycleScope,
            { status = it },
            searchSource = { searchUsingSources(setOf(selected.id)) },
            onPhoneForm = { fields, values, onReturn, submit ->
                phoneSessions.openForm(fields, values, onReturn = onReturn, onSubmit = submit)
            },
            returningFeed = returningFeed,
            onFeedReturnHandled = pluginViewModel::finishFeedReturn,
            onOpenAccountFeed = { type ->
                openedFeedFromCloudSection = false
                cloudFeedReturnKey = null
                shellFocus.requestSubpageFocus(
                    SubpageFocusTarget.AccountFeed(
                        pluginId = selected.id,
                        type = type,
                        origin = AccountFeedOrigin.PLUGIN_CONFIG,
                    )
                )
                pluginViewModel.openAccountFeed(selected.id, type)
            },
            onAccountFeedsCleared = {
                if (pluginViewModel.state.value.activeFeed?.pluginId == selected.id) {
                    onCloseAccountFeed(true)
                }
            },
            canAutoFocus = {
                latestTabActive &&
                    (!shellFocus.isTopNavPreview(page) || configHandoffToken != null) &&
                    !playerOpen && shouldAutoFocus()
            },
            onAutoFocusDone = { configHandoffToken?.let(shellFocus::consumeFocusHandoff) },
            navFocus = navTabFocus,
        )
    } else {
        val visibleSettingsSections = remember(developerMode, shellFocus.settingsSections) {
            if (developerMode) shellFocus.settingsSections + "开发者诊断" else shellFocus.settingsSections
        }
        val activeSection = if (settingsSection in visibleSettingsSections) settingsSection else "音源"
        SettingsPage(
            activeSection,
            visibleSettingsSections,
            settingsScroll,
            navTabFocus,
            shellFocus.sectionFocus,
            shellFocus.sectionEntryFocus,
            selectSection = { settingsViewModel.open(it) },
            lazyContent = canonicalSettingsSection(activeSection) == "音源",
        ) { edgeToRail, entryUpScrollsBack, entryEdge ->
            when (activeSection) {
                "音源" -> SourcesPage(
                    pluginViewModel,
                    plugins,
                    pluginsState,
                    busyState,
                    lifecycleScope,
                    navTabFocus,
                    shellFocus.sectionFocus.getValue("音源"),
                    shellFocus.sourceActionFocus,
                    shellFocus.addFocus,
                    entryEdge,
                    edgeToRail,
                    shellFocus.bodyFocusMemory,
                    ::showPluginImport,
                    { status = it },
                    theme,
                    autoUpdateSubscriptions = autoUpdateSubscriptions,
                    onToggleAutoUpdate = { updatePreference("autoUpdateSubscriptions", it.toString()) },
                    subscriptionUpdateProgress = subscriptionUpdateProgress,
                    listState = sourcesListState,
                ) { plugin, owned, onWillRemove, onRemoveFailed, edge, reorder ->
                    PluginSourceRow(
                        plugin,
                        owned,
                        {
                            openedFeedFromCloudSection = false
                            cloudFeedReturnKey = null
                            shellFocus.requestSubpageFocus(SubpageFocusTarget.PluginConfig(plugin.id))
                            pluginViewModel.configure(plugin.id)
                        },
                        onWillRemove,
                        onRemoveFailed,
                        shellFocus.sourceConfigFocus.getOrPut(plugin.id) { FocusAnchor() },
                        edge,
                        reorder,
                    )
                }
                "更新与订阅" -> SourcesMaintenanceSection(
                    plugins = plugins,
                    state = pluginsState,
                    busyState = busyState,
                    updateProgress = subscriptionUpdateProgress,
                    operationScope = lifecycleScope,
                    autoUpdateSubscriptions = autoUpdateSubscriptions,
                    entry = shellFocus.sectionEntryFocus.getValue("更新与订阅"),
                    entryEdge = entryEdge,
                    edgeToRail = edgeToRail,
                    bodyFocusMemory = shellFocus.bodyFocusMemory,
                    onToggleAutoUpdate = { updatePreference("autoUpdateSubscriptions", it.toString()) },
                    onImport = ::showPluginImport,
                    onStatus = { status = it },
                )
                "云端账号" -> CloudAccountsSection(
                    allPlugins = pluginsState.plugins,
                    plugins = plugins,
                    feedRefreshNonce = feedRefreshNonce,
                    operationScope = lifecycleScope,
                    navFocus = navTabFocus,
                    entry = shellFocus.sectionEntryFocus.getValue("云端账号"),
                    entryEdge = entryEdge,
                    entryUpScrollsBack = entryUpScrollsBack,
                    edgeToRail = edgeToRail,
                    bodyFocusMemory = shellFocus.bodyFocusMemory,
                    sourceConfigFocus = { pluginId ->
                        shellFocus.sourceConfigFocus.getOrPut(pluginId) { FocusAnchor() }
                    },
                    detailFocus = shellFocus::detailFocus,
                    onOpenPluginConfig = { pluginId ->
                        openedFeedFromCloudSection = false
                        cloudFeedReturnKey = null
                        shellFocus.requestSubpageFocus(SubpageFocusTarget.PluginConfig(pluginId))
                        pluginViewModel.configure(pluginId)
                    },
                    onOpenAccountFeed = { targetPlugin, feedType, focusKey ->
                        openedFeedFromCloudSection = true
                        cloudFeedReturnKey = focusKey
                        shellFocus.requestSubpageFocus(
                            SubpageFocusTarget.AccountFeed(
                                pluginId = targetPlugin.id,
                                type = feedType,
                                origin = AccountFeedOrigin.PLUGIN_CONFIG,
                            ),
                        )
                        pluginViewModel.openAccountFeed(targetPlugin.id, feedType)
                    },
                    onOpenPlaylist = { targetPlugin, item, focusKey ->
                        openBrowse(targetPlugin, item.copyRaw(), "sheet", originFocus = focusKey)
                    },
                    onAddSource = {
                        settingsViewModel.open("音源")
                        pluginViewModel.showAdd(true)
                    },
                    onOpenSources = {
                        shellFocus.requestSubpageFocus(SubpageFocusTarget.SettingsSection("音源"))
                        settingsViewModel.open("音源")
                    },
                    onOpenCloudLibrary = { pluginId ->
                        openedFeedFromCloudSection = false
                        cloudFeedReturnKey = null
                        shellFocus.clearFocusHandoff()
                        pluginViewModel.closeAccountFeed(rememberReturn = false)
                        pluginViewModel.configure(null)
                        libraryViewModel.selectCloudSource(pluginId)
                        libraryViewModel.open("cloud")
                        page = "library"
                    },
                    onStatus = { status = it },
                )
                "推荐" -> DiscoverySettings(
                    activePlugins,
                    plugins,
                    recommendationPluginId,
                    chartPluginId,
                    radioSourceIds,
                    homeShelfHidden,
                    shellFocus.sectionEntryFocus.getValue("推荐"),
                    entryEdge,
                    edgeToRail,
                    shellFocus.bodyFocusMemory,
                    ::updatePreference,
                    ::toggleHomeShelf,
                )
                "播放" -> PlaybackSettings(
                    quality,
                    autoSourceFallback,
                    autoResume,
                    loudnessNormalization,
                    shellFocus.sectionEntryFocus.getValue("播放"),
                    entryEdge,
                    edgeToRail,
                    shellFocus.bodyFocusMemory,
                    ::updatePreference,
                    { setAutoSourceFallback(it) },
                )
                "歌词" -> LyricsSettings(
                    showMiniLyrics,
                    lyricFontLevel,
                    hideHeading,
                    subLyrics,
                    lyricPluginSearch,
                    lyricLrclib,
                    lyricKugou,
                    lyricNetease,
                    shellFocus.sectionEntryFocus.getValue("歌词"),
                    entryEdge,
                    edgeToRail,
                    shellFocus.bodyFocusMemory,
                    ::updatePreference,
                )
                "外观" -> AppearanceSettings(
                    theme,
                    customThemeUnlocked,
                    customThemeHue,
                    galleryStyle,
                    reduceMotion,
                    oledPixelShift,
                    playerIdleEnabled,
                    playerIdleMinutes,
                    playerIdleAction,
                    shellFocus.sectionEntryFocus.getValue("外观"),
                    shellFocus.sectionFocus.getValue("外观").requester,
                    navTabFocus,
                    entryUpScrollsBack,
                    edgeToRail,
                    shellFocus.bodyFocusMemory,
                    ::updatePreference,
                )
                "手机遥控与聚会" -> RemotePartySettings(
                    partyMode = partyMode,
                    sessionActive = phoneSessions.remoteSession != null,
                    connectedCount = phoneSessions.remoteConnectedCount,
                    entry = shellFocus.sectionEntryFocus.getValue("手机遥控与聚会"),
                    entryEdge = entryEdge,
                    edgeToRail = edgeToRail,
                    bodyFocusMemory = shellFocus.bodyFocusMemory,
                    onTogglePartyMode = { updatePreference("partyMode", it.toString()) },
                    onOpenPhoneRemote = { onOpenBackupHub(shellFocus.bodyFocusMemory.value) },
                    onEndRemote = { phoneSessions.dismissActive() },
                )
                "关于" -> AboutSettings(
                    updateState,
                    cacheBytes,
                    clearingCache,
                    developerMode,
                    shellFocus.sectionEntryFocus.getValue("关于"),
                    entryEdge,
                    edgeToRail,
                    shellFocus.bodyFocusMemory,
                    {
                        overlays.updateOrigin = page to (
                            shellFocus.bodyFocusMemory.value
                                ?: shellFocus.sectionFocus[settingsSection]?.requester
                                ?: shellFocus.pluginsFocus
                        )
                        checkAppUpdates()
                    },
                    appUpdates::setRemind,
                    onSetDeveloperMode = { enabled -> updatePreference("developerMode", enabled.toString()) },
                    onStatus = { status = it },
                    clearCache = onClearCache,
                    onBackup = { onOpenBackupHub(shellFocus.bodyFocusMemory.value) },
                )
                "开发者诊断" -> DeveloperDiagnosticsSettings(
                    plugins = pluginsState.plugins,
                    playbackSnapshot = buildPlaybackDiagnosticsSnapshot(),
                    loudnessTargetLufs = loudnessTargetLufs,
                    pluginWorkerLimit = pluginWorkerLimit,
                    automaticWorkers = PluginWorkers.automatic(this@SettingsTabHost),
                    entry = shellFocus.sectionEntryFocus.getValue("开发者诊断"),
                    entryEdge = entryEdge,
                    edgeToRail = edgeToRail,
                    bodyFocusMemory = shellFocus.bodyFocusMemory,
                    updatePreference = ::updatePreference,
                    onExportReport = ::openDiagnosticsExport,
                    onToggleLocalConsoleCapture = { enabled -> setLocalConsoleCapture(enabled) },
                    onClearLocalConsole = {
                        tv.prism.diagnostics.RuntimeDiagnostics.clearLocalConsoleEntries()
                        status = "已清空本机控制台记录"
                    },
                    onDisableDeveloperMode = {
                        updatePreference("developerMode", "false")
                        status = "已关闭开发者模式"
                        uiScope.launch {
                            repeat(4) {
                                withFrameNanos { }
                                if (shellFocus.sectionFocus.getValue("关于").requestIfAttached()) return@launch
                            }
                        }
                    },
                )
            }
        }
    }
}
