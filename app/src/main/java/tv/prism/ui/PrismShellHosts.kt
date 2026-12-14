package tv.prism.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import tv.prism.MainActivity
import tv.prism.directorySize
import tv.prism.library.LibraryState
import tv.prism.library.SavedSubject
import tv.prism.library.Song
import tv.prism.sources.AccountFeedType
import tv.prism.sources.Plugin
import tv.prism.sources.PluginAccountInfo
import tv.prism.sources.PluginsState
import tv.prism.ui.discovery.DiscoverTabHost
import tv.prism.ui.home.HomePlaylistOrigin
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.updates.AppUpdateState

@Composable
internal fun MainActivity.PrismShellPageEffects(
    shellFocus: PrismShellFocusState,
    committedTerm: String,
    displayedSearchType: String,
    pluginSignature: String,
    displayedSearchSources: Set<String>,
    searchSuggestionsVisible: Boolean,
    searchGeneration: Int,
    settingsSection: String,
    clearingCache: Boolean,
    onCacheBytesUpdated: (Long) -> Unit,
    recommendationSource: Plugin?,
    recommendationRevision: String?,
    chartSource: Plugin?,
    chartRevision: String?,
) {
    DisposableEffect(
        page,
        committedTerm,
        displayedSearchType,
        pluginSignature,
        displayedSearchSources,
        searchSuggestionsVisible,
        searchGeneration,
    ) {
        onDispose { shellFocus.searchNavigationScope.coroutineContext.cancelChildren() }
    }
    LaunchedEffect(page, settingsSection, clearingCache) {
        if (page == "plugins" && settingsSection == "关于" && !clearingCache) {
            onCacheBytesUpdated(withContext(Dispatchers.IO) { directorySize(cacheDir) })
        }
    }
    LaunchedEffect(recommendationRevision, page == "discover") {
        if (page == "discover") discoverySession.prepareTags(recommendationSource)
    }
    LaunchedEffect(recommendationRevision, discoverySession.recommendationTag.optString("id"), page == "discover") {
        if (page == "discover") discoverySession.refreshRecommendations(recommendationSource)
    }
    LaunchedEffect(page) {
        if (firstFrameDrawn && page == "discover") discoverySession.refreshChartsOnEntry(chartSource)
    }
    LaunchedEffect(page, chartRevision, discoverySession.charts.take(3).map { it.optString("id") }) {
        if (page == "discover" && chartSource != null) discoverySession.loadChartPreviews(chartSource)
    }
}

@Composable
internal fun MainActivity.PrismTopBarHost(
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    libraryActiveFeed: AccountFeedRoute?,
    pluginActiveFeed: AccountFeedRoute?,
    selectedList: String,
    searchSuggestionsVisible: Boolean,
    restoreHomeOnDown: Boolean,
    pageScope: CoroutineScope,
    entryFocus: (String) -> FocusAnchor?,
    onEnterPage: (String) -> Unit,
    onOpenPhone: (FocusRequester) -> Unit,
    onResetDiscoveryRoot: () -> Unit,
    onClearAppearanceOrigin: () -> Unit,
) {
    TopNavigation(
        page,
        shellFocus.navTabs,
        { entryFocus(page) },
        onPreviewPage = {
            shellFocus.pageFocusJob?.cancel()
            shellFocus.backToHomeTab = false
            shellFocus.clearFocusHandoff()
            shellFocus.navPreviewPage = it
            if (page != it) {
                overlays.returnFromPlayerSearch = null
                if (it != "plugins") onClearAppearanceOrigin()
                playerMenuRestoreRow = null
                if (it == "discover") onResetDiscoveryRoot()
                if (it == "library") {
                    libraryViewModel.state.value.openingPlaylist?.let(libraryViewModel::finishPlaylistOpen)
                }
            }
            page = it
        },
        onEnterPage = onEnterPage,
        onNavFocusChanged = { focused ->
            if (focused && !shellFocus.navFocused) shellFocus.pageFocusJob?.cancel()
            shellFocus.navFocused = focused
            if (!focused) shellFocus.navPreviewPage = null
        },
        onOpenPhone = onOpenPhone,
        restoreHomeOnDown = restoreHomeOnDown,
        onCancelBodyFocus = { shellFocus.pageFocusJob?.cancel() },
        onReenterBody = {
            shellFocus.pageFocusJob?.cancel()
            shellFocus.backToHomeTab = false
            shellFocus.clearFocusHandoff()
            shellFocus.navPreviewPage = null
            val immediateRemembered = when (page) {
                "home" -> shellFocus.homeFocusMemory.value
                "search" -> if (!searchSuggestionsVisible) shellFocus.searchFocusMemory.value?.first else null
                "library" -> when {
                    libraryActiveFeed != null -> shellFocus.accountFeedFocusMemory.value?.first ?: shellFocus.bodyFocusMemory.value
                    selectedList == "cloud" -> shellFocus.libraryCloudFocusMemory.value?.first ?: shellFocus.bodyFocusMemory.value
                    else -> shellFocus.bodyFocusMemory.value
                }
                "discover" -> when {
                    browseItem != null -> shellFocus.detailFocusMemory.value?.first
                    discoverySession.chartSelection != null -> shellFocus.detailFocusMemory.value?.first
                    else -> shellFocus.discoverFocusMemory.value?.first
                }
                "plugins" -> if (pluginActiveFeed != null) {
                    shellFocus.accountFeedFocusMemory.value?.first ?: shellFocus.bodyFocusMemory.value
                } else {
                    shellFocus.bodyFocusMemory.value
                }
                else -> null
            }
            if (immediateRemembered != null && runCatching { immediateRemembered.requestFocus() }.getOrDefault(false)) {
                return@TopNavigation
            }
            if (entryFocus(page)?.requestIfAttached() == true) {
                return@TopNavigation
            }
            shellFocus.pageFocusJob = pageScope.launch {
                when (page) {
                    "home" -> if (shellFocus.homeListState.firstVisibleItemIndex > 0) {
                        runCatching { shellFocus.homeListState.scrollToItem(0) }
                    }
                    "library" -> when {
                        libraryActiveFeed != null -> if (shellFocus.accountFeedListState.firstVisibleItemIndex > 0) {
                            runCatching { shellFocus.accountFeedListState.scrollToItem(0) }
                        }
                        selectedList == "cloud" -> if (shellFocus.libraryCloudListState.firstVisibleItemIndex > 0) {
                            runCatching { shellFocus.libraryCloudListState.scrollToItem(0) }
                        }
                    }
                    "discover" -> when {
                        browseItem != null -> if (shellFocus.browseSongListState.firstVisibleItemIndex > 0) {
                            runCatching { shellFocus.browseSongListState.scrollToItem(0) }
                        }
                        discoverySession.chartSelection != null -> if (shellFocus.chartSongListState.firstVisibleItemIndex > 0) {
                            runCatching { shellFocus.chartSongListState.scrollToItem(0) }
                        }
                        else -> if (shellFocus.discoverListState.firstVisibleItemIndex > 0) {
                            runCatching { shellFocus.discoverListState.scrollToItem(0) }
                        }
                    }
                    "plugins" -> if (pluginActiveFeed != null && shellFocus.accountFeedListState.firstVisibleItemIndex > 0) {
                        runCatching { shellFocus.accountFeedListState.scrollToItem(0) }
                    }
                }
                repeat(10) {
                    withFrameNanos { }
                    if (playerOpen) return@launch
                    if (entryFocus(page)?.requestIfAttached() == true) return@launch
                }
                if (page == "home" && (shellFocus.radioCardFocus.requestIfAttached() || shellFocus.homeBodyFocus.requestIfAttached())) {
                    return@launch
                }
                if (!playerOpen) shellFocus.focusActiveTab(page)
            }
        },
        partyMode = partyMode,
        overHeroArtwork = page == "home",
    )
}

@Composable
internal fun MainActivity.PrismActivePageHost(
    state: PluginsState,
    activePlugins: List<Plugin>,
    pluginSignature: String,
    recommendationSource: Plugin?,
    chartSource: Plugin?,
    artistSeeds: List<Song>,
    savedArtists: List<SavedSubject>,
    savedAlbums: List<SavedSubject>,
    discoverChartsOffset: Int,
    discoverChartCols: Int,
    readyCloudPlugins: List<Plugin>,
    needsLoginCloudPlugins: List<Plugin>,
    accountInfos: Map<String, PluginAccountInfo>,
    libraryActiveFeed: AccountFeedRoute?,
    pluginActiveFeed: AccountFeedRoute?,
    returningFeed: AccountFeedType?,
    feedRefreshNonce: Int,
    configured: String?,
    settingsSection: String,
    libraryState: LibraryState,
    mvCapableIds: Set<String>,
    sheetGridCols: Int,
    accountFeedCols: Int,
    updateState: AppUpdateState,
    showUpdatePrompt: Boolean,
    cacheBytes: Long?,
    clearingCache: Boolean,
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    pageScope: CoroutineScope,
    returningHomePlaylist: HomePlaylistOrigin?,
    shouldAutoFocus: () -> Boolean,
    entryFocus: (String) -> FocusAnchor?,
    onSetHomePlaylistOrigin: (HomePlaylistOrigin?) -> Unit,
    onSetHomeChartOrigin: (Boolean) -> Unit,
    onClearReturningHomePlaylist: () -> Unit,
    onOpenSources: (Boolean) -> Unit,
    onOpenAppearanceSettings: () -> Unit,
    onResetDiscoveryRoot: () -> Unit,
    onCloseChartDetail: () -> Unit,
    onCloseAccountFeed: (Boolean) -> Unit,
    onCloseConfig: () -> Unit,
    onOpenPlaylistTable: (String) -> Unit,
    onClosePlaylistTable: () -> Unit,
    onEnterLibraryManage: () -> Unit,
    onExitLibraryManage: () -> Unit,
    onClearCache: () -> Unit,
    onOpenPhone: (FocusRequester?) -> Unit,
    onOpenBackupHub: (FocusRequester?) -> Unit,
    onShowSubjectMenu: (Plugin, String, JSONObject, FocusRequester) -> Unit,
    onOpenSubject: (Song, String, String, Boolean) -> Unit,
    onSyncRepositories: () -> Unit,
) {
    onSyncRepositories()
    val navTabFocus = shellFocus.activeTabFocus(page)
    LaunchedEffect(page) {
        if (page != "home") shellFocus.homeFocusMemory.value = null
    }
    Box(Modifier.fillMaxSize()) {
        when (page) {
            "home" -> {
                DisposableEffect(Unit) {
                    onDispose { shellFocus.homeFocusMemory.value = null }
                }
                HomeTabHost(
                    pluginsState = state,
                    activePlugins = activePlugins,
                    chartSource = chartSource,
                    libraryState = libraryState,
                    updateState = updateState,
                    showUpdatePrompt = showUpdatePrompt,
                    navTabFocus = navTabFocus,
                    shellFocus = shellFocus,
                    overlays = overlays,
                    returningHomePlaylist = returningHomePlaylist,
                    onSetHomePlaylistOrigin = onSetHomePlaylistOrigin,
                    onSetHomeChartOrigin = onSetHomeChartOrigin,
                    onClearReturningHomePlaylist = onClearReturningHomePlaylist,
                    onOpenSources = onOpenSources,
                    onOpenPhone = onOpenPhone,
                    onResetDiscoveryRoot = onResetDiscoveryRoot,
                    entryFocus = entryFocus,
                )
            }
            "discover" -> DiscoverTabHost(
                allPlugins = state.plugins,
                recommendationSource = recommendationSource,
                chartSource = chartSource,
                artistSeeds = artistSeeds,
                savedArtists = savedArtists,
                savedAlbums = savedAlbums,
                discoverChartsOffset = discoverChartsOffset,
                discoverChartCols = discoverChartCols,
                libraryState = libraryState,
                mvCapableIds = mvCapableIds,
                navTabFocus = navTabFocus,
                shellFocus = shellFocus,
                overlays = overlays,
                pageScope = pageScope,
                onResetDiscoveryRoot = onResetDiscoveryRoot,
                onCloseChartDetail = onCloseChartDetail,
                onClearHomeChartOrigin = { onSetHomeChartOrigin(false) },
                onOpenAppearanceSettings = onOpenAppearanceSettings,
                onOpenPhoneThemeHub = onOpenBackupHub,
                onShowSubjectMenu = onShowSubjectMenu,
                onOpenSubject = onOpenSubject,
            )
            "search" -> SearchTabHost(
                allPlugins = state.plugins,
                activePlugins = activePlugins,
                pluginSignature = pluginSignature,
                libraryState = libraryState,
                mvCapableIds = mvCapableIds,
                navTabFocus = navTabFocus,
                shellFocus = shellFocus,
                overlays = overlays,
                onShowSubjectMenu = onShowSubjectMenu,
            )
            "library" -> LibraryTabHost(
                allPlugins = state.plugins,
                readyCloudPlugins = readyCloudPlugins,
                needsLoginCloudPlugins = needsLoginCloudPlugins,
                accountInfos = accountInfos,
                libraryActiveFeed = libraryActiveFeed,
                feedRefreshNonce = feedRefreshNonce,
                libraryState = libraryState,
                mvCapableIds = mvCapableIds,
                sheetGridCols = sheetGridCols,
                accountFeedCols = accountFeedCols,
                navTabFocus = navTabFocus,
                shellFocus = shellFocus,
                overlays = overlays,
                shouldAutoFocus = shouldAutoFocus,
                onCloseAccountFeed = onCloseAccountFeed,
                onOpenPlaylistTable = onOpenPlaylistTable,
                onClosePlaylistTable = onClosePlaylistTable,
                onResetDiscoveryRoot = onResetDiscoveryRoot,
                onEnterLibraryManage = onEnterLibraryManage,
                onExitLibraryManage = onExitLibraryManage,
                onShowSubjectMenu = onShowSubjectMenu,
            )
            else -> SettingsTabHost(
                pluginsState = state,
                activePlugins = activePlugins,
                configuredId = configured,
                pluginActiveFeed = pluginActiveFeed,
                returningFeed = returningFeed,
                feedRefreshNonce = feedRefreshNonce,
                settingsSection = settingsSection,
                libraryState = libraryState,
                mvCapableIds = mvCapableIds,
                updateState = updateState,
                cacheBytes = cacheBytes,
                clearingCache = clearingCache,
                accountFeedCols = accountFeedCols,
                navTabFocus = navTabFocus,
                shellFocus = shellFocus,
                overlays = overlays,
                shouldAutoFocus = shouldAutoFocus,
                onCloseAccountFeed = onCloseAccountFeed,
                onCloseConfig = onCloseConfig,
                onClearCache = onClearCache,
                onOpenBackupHub = onOpenBackupHub,
                onShowSubjectMenu = onShowSubjectMenu,
            )
        }
    }
}
