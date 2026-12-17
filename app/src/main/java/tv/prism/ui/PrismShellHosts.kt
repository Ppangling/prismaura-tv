package tv.prism.ui

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.layout.layout
import tv.prism.ui.widgets.LocalPlaybackActive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelChildren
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
    LaunchedEffect(page, shellFocus.discoverAllChartsOpen, chartRevision, discoverySession.charts, discoverySession.selectedChartGroup) {
        if (page == "discover" && shellFocus.discoverAllChartsOpen && chartSource != null) {
            discoverySession.loadChartPreviews(chartSource)
        }
    }
}

internal val LocalShellTabActive get() = tv.prism.ui.widgets.LocalShellTabActive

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
    @Suppress("UNUSED_PARAMETER") onOpenPhone: (FocusRequester?) -> Unit,
    onOpenBackupHub: (FocusRequester?) -> Unit,
    onShowSubjectMenu: (Plugin, String, JSONObject, FocusRequester) -> Unit,
    onOpenSubject: (Song, String, String, Boolean) -> Unit,
    onSyncRepositories: () -> Unit,
) {
    onSyncRepositories()
    val activeTabKey = when (page) {
        "home", "discover", "search", "library" -> page
        else -> "plugins"
    }
    val visitedTabs = remember { mutableStateListOf<String>() }
    if (activeTabKey !in visitedTabs) {
        visitedTabs.add(activeTabKey)
    }
    LaunchedEffect(activeTabKey) {
        if (activeTabKey != "home") shellFocus.homeFocusMemory.value = null
        shellFocus.bodyFocusMemory.value = null
    }
    val parentPlaybackActive = LocalPlaybackActive.current
    Box(Modifier.fillMaxSize()) {
        visitedTabs.forEach { tabKey ->
            key(tabKey) {
                val active = tabKey == activeTabKey
                val navTabFocus = shellFocus.activeTabFocus(tabKey)
                CompositionLocalProvider(
                    tv.prism.ui.widgets.LocalShellTabActive provides active,
                    LocalPlaybackActive provides (active && parentPlaybackActive),
                ) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .layout { measurable, constraints ->
                                if (!active) {
                                    layout(0, 0) {}
                                } else {
                                    val placeable = measurable.measure(constraints)
                                    layout(placeable.width, placeable.height) {
                                        placeable.placeRelative(0, 0)
                                    }
                                }
                            }
                            .focusProperties {
                                if (!active) {
                                    canFocus = false
                                    onEnter = { cancelFocusChange() }
                                }
                            }
                            .focusGroup(),
                    ) {
                        when (tabKey) {
                            "home" -> HomeTabHost(
                                pluginsState = state,
                                activePlugins = activePlugins,
                                libraryState = libraryState,
                                updateState = updateState,
                                showUpdatePrompt = showUpdatePrompt,
                                navTabFocus = navTabFocus,
                                shellFocus = shellFocus,
                                overlays = overlays,
                                returningHomePlaylist = returningHomePlaylist,
                                onSetHomePlaylistOrigin = onSetHomePlaylistOrigin,
                                onClearReturningHomePlaylist = onClearReturningHomePlaylist,
                                onOpenSources = onOpenSources,
                                onResetDiscoveryRoot = onResetDiscoveryRoot,
                                entryFocus = entryFocus,
                            )
                            "discover" -> DiscoverTabHost(
                                allPlugins = state.plugins,
                                recommendationSource = recommendationSource,
                                chartSource = chartSource,
                                artistSeeds = artistSeeds,
                                savedArtists = savedArtists,
                                savedAlbums = savedAlbums,
                                discoverChartCols = discoverChartCols,
                                libraryState = libraryState,
                                mvCapableIds = mvCapableIds,
                                navTabFocus = navTabFocus,
                                shellFocus = shellFocus,
                                overlays = overlays,
                                pageScope = pageScope,
                                onResetDiscoveryRoot = onResetDiscoveryRoot,
                                onCloseChartDetail = onCloseChartDetail,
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
            }
        }
    }
}
