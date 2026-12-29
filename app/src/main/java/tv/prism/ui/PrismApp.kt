package tv.prism.ui

import android.animation.ValueAnimator
import android.os.Build
import android.view.KeyEvent
import android.view.WindowManager.LayoutParams
import androidx.activity.compose.BackHandler
import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject
import tv.prism.MainActivity
import tv.prism.catalog.Discovery
import tv.prism.catalog.warmSearchMatcher
import tv.prism.library.SavedSubject
import tv.prism.library.Song
import tv.prism.lyrics.forDisplay
import tv.prism.lyrics.withDuetAnnotations
import tv.prism.sources.*
import tv.prism.ui.home.HomePlaylistOrigin
import tv.prism.ui.widgets.*

@Composable
internal fun MainActivity.PrismApp() {
    val deviceProfile = LocalDeviceProfile.current
    val inputMode = LocalInputModeManager.current
    val view = LocalView.current
    val windowInfo = LocalWindowInfo.current
    fun shouldAutoFocus(): Boolean =
        !view.isInTouchMode && (!deviceProfile.touchFirst || inputMode.inputMode != InputMode.Touch)

    // A dialog owns its own IME insets. Keep the host at full size while it is behind
    // another window, including on TVs where Android normally resizes the decor itself.
    val hostFocused = windowInfo.isWindowFocused
    if (!hostFocused) {
        DisposableEffect(window) {
            val originalMode = window.attributes.softInputMode
            val state = originalMode and LayoutParams.SOFT_INPUT_MASK_ADJUST.inv()
            window.setSoftInputMode(state or LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
            onDispose { window.setSoftInputMode(originalMode) }
        }
    }

    val shellDensity = LocalDensity.current
    val shellLayoutDirection = LocalLayoutDirection.current
    val shellSafeInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val shellHorizontalPadPx = if (!deviceProfile.isTv) {
        shellSafeInsets.getLeft(shellDensity, shellLayoutDirection) +
            shellSafeInsets.getRight(shellDensity, shellLayoutDirection)
    } else {
        0
    }
    val safeTopPx = if (!deviceProfile.isTv) shellSafeInsets.getTop(shellDensity) else 0
    val safeBottomPx = if (!deviceProfile.isTv) shellSafeInsets.getBottom(shellDensity) else 0
    val shellVerticalPadPx = safeTopPx + safeBottomPx
    val rootWindowInsets = ViewCompat.getRootWindowInsets(view)
    val imeBottomPx = if (hostFocused) maxOf(
        WindowInsets.ime.getBottom(shellDensity),
        rootWindowInsets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0,
    ) else 0
    val imeOpen = hostFocused && (imeBottomPx > 0 ||
        rootWindowInsets?.isVisible(WindowInsetsCompat.Type.ime()) == true)
    val availVerticalPadPx = if (!deviceProfile.isTv) {
        safeTopPx + maxOf(safeBottomPx, imeBottomPx)
    } else {
        0
    }

    val shellConfig = LocalConfiguration.current
    var measuredRootSize by remember { mutableStateOf(IntSize.Zero) }
    val rootWidthPx = measuredRootSize.width.takeIf { it > 0 }
        ?: remember(shellConfig) { resources.displayMetrics.widthPixels }.takeIf { it > 0 }
        ?: windowInfo.containerSize.width.takeIf { it > 0 }
        ?: resources.displayMetrics.widthPixels
    val rootHeightPx = measuredRootSize.height.takeIf { it > 0 }
        ?: remember(shellConfig) { resources.displayMetrics.heightPixels }.takeIf { it > 0 }
        ?: windowInfo.containerSize.height.takeIf { it > 0 }
        ?: resources.displayMetrics.heightPixels

    val rootSafeWidthDp = with(shellDensity) {
        (rootWidthPx - shellHorizontalPadPx).coerceAtLeast(0).toDp()
    }
    val rootSafeHeightDp = with(shellDensity) {
        (rootHeightPx - shellVerticalPadPx).coerceAtLeast(0).toDp()
    }
    val availSafeHeightDp = with(shellDensity) {
        (rootHeightPx - availVerticalPadPx).coerceAtLeast(0).toDp()
    }
    val prismViewport = computePrismViewport(
        windowWidth = rootSafeWidthDp,
        windowHeight = rootSafeHeightDp,
        availableHeight = availSafeHeightDp,
        defaultPagePaddingX = PrismPagePadding,
        fontScale = shellDensity.fontScale,
        imeOpen = imeOpen,
        isTv = deviceProfile.isTv,
        isHandset = deviceProfile.isHandset,
        touchFirst = deviceProfile.touchFirst,
    )
    val sheetGridCols = adaptiveSheetGridColumns(prismViewport.pageBodyWidth)
    val accountFeedCols = adaptiveSheetGridColumns((prismViewport.pageBodyWidth - 32.dp).coerceAtLeast(240.dp))
    val discoverChartCols = if (prismViewport.isCompactBody) 1 else 2

    LaunchedEffect(Unit) {
        withFrameNanos { }
        withFrameNanos { }
        startPlaybackAndMaintenance()
    }

    val track = queue.getOrNull(queueIndex)
    val activePlaybackSong = playbackSong()
    val lyricsMatchCurrentTrack = lyricSongKey.isEmpty() || activePlaybackSong == null || lyricSongKey == activePlaybackSong.key
    val visibleLyrics = remember(lyrics, hideHeading, track, lyricsMatchCurrentTrack) {
        if (!lyricsMatchCurrentTrack) emptyList()
        else {
            val base = lyrics.forDisplay(hideHeading, track?.title.orEmpty(), track?.artist.orEmpty())
            base.withDuetAnnotations(track?.artist.orEmpty())
        }
    }
    var observedPlugins by remember { mutableStateOf(plugins) }
    var observedLibrary by remember { mutableStateOf(library) }
    if (observedPlugins !== plugins) observedPlugins = plugins
    if (observedLibrary !== library) observedLibrary = library
    val syncRepositories = {
        if (observedPlugins !== plugins) observedPlugins = plugins
        if (observedLibrary !== library) observedLibrary = library
    }

    val state by observedPlugins.state.collectAsState()
    val updateState by appUpdates.state.collectAsState()
    val libraryState by observedLibrary.state.collectAsState()
    val pluginSignature = state.pluginSignature
    val activePlugins = remember(state.plugins) { state.plugins.filter { it.enabled } }
    val mvCapableIds = remember(state.plugins) {
        state.plugins.filter { it.capabilities.has("mvSource") }.mapTo(HashSet()) { it.id }
    }
    val recommendationSource = remember(activePlugins, recommendationPluginId) {
        Discovery.select(activePlugins, recommendationPluginId) { it.recommendations }
    }
    val chartSource = remember(activePlugins, chartPluginId) {
        Discovery.select(activePlugins, chartPluginId) { it.charts }
    }
    val artistSeeds = remember(libraryState, state.plugins) { Discovery.artists(libraryState, state.plugins) }
    val savedArtists = remember(libraryState.subjects) { libraryState.subjects.filter { it.kind == "artist" } }
    val savedAlbums = remember(libraryState.subjects) { libraryState.subjects.filter { it.kind == "album" } }

    val searchState = searchViewModel.state.collectAsState()
    val searchNavigation by remember(searchState) { derivedStateOf { searchState.value.navigation() } }
    val (committedTerm, displayedSearchType, displayedSearchSources, hasSearchResults, editingSearch) = searchNavigation
    val searchSuggestionsVisible = !searchBusy && editingSearch

    val libraryPageState = libraryViewModel.state.collectAsState()
    val selectedList by remember(libraryPageState) { derivedStateOf { libraryPageState.value.list } }
    val libraryCloudSourceId by remember(libraryPageState) { derivedStateOf { libraryPageState.value.cloudSourceId } }

    val pluginPageState = pluginViewModel.state.collectAsState()
    val configured by remember(pluginPageState) { derivedStateOf { pluginPageState.value.configuredId } }
    val activeFeed by remember(pluginPageState) { derivedStateOf { pluginPageState.value.activeFeed } }
    val libraryActiveFeed = activeFeed?.takeIf { it.origin == AccountFeedOrigin.LIBRARY_CLOUD }
    val pluginActiveFeed = activeFeed?.takeIf { it.origin == AccountFeedOrigin.PLUGIN_CONFIG }
    val returningFeed by remember(pluginPageState) { derivedStateOf { pluginPageState.value.returningFeed } }
    val feedRefreshNonce by remember(pluginPageState) { derivedStateOf { pluginPageState.value.feedRefreshNonce } }

    val accountInfos by observedPlugins.accountInfoState(this@PrismApp).collectAsState()
    val accountFeedVersion by observedPlugins.accountFeedStateVersion().collectAsState()
    val readyCloudPlugins = remember(state.plugins, accountInfos, accountFeedVersion) {
        observedPlugins.readyAccountFeedPlugins(state.plugins, accountInfos)
    }
    val needsLoginCloudPlugins = remember(state.plugins, accountInfos, accountFeedVersion) {
        observedPlugins.needsLoginAccountFeedPlugins(state.plugins, accountInfos)
    }
    val settingsUi by settingsViewModel.state.collectAsState()
    val settingsSection = settingsUi.section

    val showingPlaylists = selectedList == "playlists"
    val showCloudTab = readyCloudPlugins.isNotEmpty() || needsLoginCloudPlugins.isNotEmpty()
    val selectedPlaylist = if (selectedList.startsWith("playlist:")) {
        libraryState.playlists.firstOrNull { "playlist:${it.id}" == selectedList }
    } else {
        null
    }
    val libraryTabKey = when {
        selectedList.startsWith("playlist:") -> "playlists"
        selectedList == "cloud" && !showCloudTab -> "playlists"
        else -> selectedList
    }
    val showUpdatePrompt = updateState.release != null && !updateState.skipped && updateState.remind

    val overlays = rememberPrismOverlayState()
    MvOverlayEffects()
    val shellFocus = rememberPrismShellFocusState(
        selectedList = selectedList,
        libraryCloudSourceId = libraryCloudSourceId,
        recommendationSourceId = recommendationSource?.id,
        browseItem = browseItem,
        browsePluginId = browsePluginId,
        browseGeneration = browseGeneration,
        chartSelection = discoverySession.chartSelection,
        committedTerm = committedTerm,
        displayedSearchType = displayedSearchType,
        pluginSignature = pluginSignature,
        displayedSearchSources = displayedSearchSources,
        activeFeedPluginId = activeFeed?.pluginId,
        activeFeedType = activeFeed?.type,
    )
    ReportDrawnWhen { shellFocus.homeBodyFocus.attached }

    val pageScope = rememberCoroutineScope()
    var homePlaylistOrigin by remember { mutableStateOf<HomePlaylistOrigin?>(null) }
    var returningHomePlaylist by remember { mutableStateOf<HomePlaylistOrigin?>(null) }
    var appearanceOriginReturn by remember { mutableStateOf<(() -> Unit)?>(null) }

    fun entryFocus(target: String): FocusAnchor? = when (target) {
        "home" -> when {
            showUpdatePrompt && shellFocus.updatePromptFocus.attached -> shellFocus.updatePromptFocus
            shellFocus.heroFocus.attached -> shellFocus.heroFocus
            else -> null
        }
        "search" -> shellFocus.searchInputFocus
        "library" -> when {
            libraryActiveFeed != null -> shellFocus.accountFeedEntryFocus
            selectedPlaylist != null -> when {
                shellFocus.playlistBackFocus.attached -> shellFocus.playlistBackFocus
                shellFocus.libraryContentFocus.attached -> shellFocus.libraryContentFocus
                shellFocus.libraryHeaderFocus.attached -> shellFocus.libraryHeaderFocus
                else -> null
            }
            else -> shellFocus.libraryTabs[libraryTabKey]
        }
        "plugins" -> when {
            pluginActiveFeed != null -> shellFocus.accountFeedEntryFocus
            configured != null -> shellFocus.configEntryFocus
            else -> shellFocus.sectionFocus.getValue(settingsSection)
        }
        "discover" -> when {
            browseItem != null -> shellFocus.detailHeaderFocus
            discoverySession.chartSelection != null ->
                shellFocus.discoverEntryFocus.takeIf { it.attached }
                    ?: shellFocus.detailHeaderFocus.takeIf { it.attached }
            else -> shellFocus.discoverContentEntry()
        }
        else -> null
    }

    fun returnToHomePlaylist(origin: HomePlaylistOrigin) {
        if (origin.playlistId != null && libraryViewModel.state.value.list == "playlist:${origin.playlistId}") {
            libraryViewModel.open("playlists")
        }
        homePlaylistOrigin = null
        returningHomePlaylist = origin
        page = "home"
    }

    fun openSources(add: Boolean) {
        overlays.guideOpen = false
        settingsViewModel.open("音源")
        page = "plugins"
        pluginViewModel.showAdd(add)
    }

    fun openAppearanceSettings() {
        val originBrowse = captureBrowse()
        val originStack = browseStack.toList()
        val originReturnPage = browseReturnPage
        appearanceOriginReturn = if (originBrowse != null) {
            {
                browseStack.clear()
                browseStack.addAll(originStack)
                browseReturnPage = originReturnPage
                browseGeneration++
                restoreBrowse(originBrowse)
                page = "discover"
            }
        } else {
            null
        }
        browseJob?.cancel()
        browseAlbumJob?.cancel()
        browseGeneration++
        browseLoading = false
        browseAlbumLoading = false
        browseItem = null
        browseAlbums = emptyList()
        browseAlbumPage = 1
        browseAlbumMore = false
        browseInfo = null
        browseStack.clear()
        playerMenuRestoreRow = null
        pendingReturnFocus = ""
        pluginViewModel.closeAccountFeed(rememberReturn = false)
        pluginViewModel.configure(null)
        shellFocus.requestSubpageFocus(SubpageFocusTarget.SettingsSection("外观"))
        settingsViewModel.open("外观")
        page = "plugins"
    }

    fun resetDiscoveryRoot() {
        appearanceOriginReturn = null
        clearBrowse()
        discoverySession.closeChart()
        shellFocus.discoverAllChartsOpen = false
        shellFocus.discoverReturnToAllCharts = false
        browseReturnPage = "discover"
        playerMenuRestoreRow = null
        shellFocus.discoverFocusMemory.value = null
        shellFocus.detailFocusMemory.value = null
        pageScope.launch { shellFocus.discoverListState.scrollToItem(0) }
    }

    fun showSubjectMenu(plugin: Plugin, kind: String, item: JSONObject, focus: FocusRequester) {
        overlays.menuReturnFocus = focus
        overlays.subjectMenu = SavedSubject(plugin.id, kind, item, plugin.displayName)
    }

    var cacheBytes by remember { mutableStateOf<Long?>(null) }
    var clearingCache by remember { mutableStateOf(false) }
    fun clearCache() {
        clearPrismShellCache(
            clearingCache = clearingCache,
            chartSource = chartSource,
            onClearingChanged = { clearingCache = it },
        )
    }

    fun openPhoneHub(entry: String? = null, origin: FocusRequester? = null) {
        openPhoneRemoteHub(
            entry = entry,
            origin = origin,
            importDraft = overlays.importDraft,
            onRecordOrigin = { overlays.phoneOrigin = it },
            onClearReturnFromPlayerSearch = { overlays.returnFromPlayerSearch = null },
            onResetDiscoveryRoot = ::resetDiscoveryRoot,
        )
    }

    fun openSubject(song: Song, kind: String, originFocus: String = "", menu: Boolean = false, playerMenuRow: String? = null) {
        openSubjectFromShell(
            shellFocus = shellFocus,
            overlays = overlays,
            song = song,
            kind = kind,
            originFocus = originFocus,
            menu = menu,
            playerMenuRow = playerMenuRow,
        )
    }

    val closeAccountFeed: (Boolean) -> Unit = { rememberReturn ->
        val closing = pluginViewModel.state.value.activeFeed
        shellFocus.accountFeedFocusMemory.value = null
        shellFocus.bodyFocusMemory.value = null
        if (closing?.origin == AccountFeedOrigin.LIBRARY_CLOUD) {
            if (rememberReturn) {
                libraryViewModel.setReturningCloudFocus(closing.returnFocusKey)
                if (page == "library") {
                    shellFocus.requestSubpageFocus(SubpageFocusTarget.LibraryCloud(closing.returnFocusKey.orEmpty()))
                }
            } else {
                libraryViewModel.finishCloudFocusReturn()
            }
        } else if (closing?.origin == AccountFeedOrigin.PLUGIN_CONFIG && rememberReturn && page == "plugins") {
            shellFocus.requestSubpageFocus(SubpageFocusTarget.PluginConfig(closing.pluginId, closing.type))
        }
        pluginViewModel.closeAccountFeed(rememberReturn = rememberReturn)
    }

    val closeConfig: () -> Unit = {
        val origin = configured
        shellFocus.clearFocusHandoff()
        shellFocus.navPreviewPage = null
        shellFocus.accountFeedFocusMemory.value = null
        pluginViewModel.configure(null)
        inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
        if (shouldAutoFocus()) {
            pageScope.launch {
                repeat(6) {
                    withFrameNanos { }
                    if (!shouldAutoFocus() || page != "plugins" || playerOpen) return@launch
                    if (origin?.let { shellFocus.sourceConfigFocus[it] }.requestIfAttached()) return@launch
                }
                if (shouldAutoFocus() && page == "plugins" && !playerOpen) {
                    val currentSection = settingsViewModel.state.value.section
                    if (shellFocus.sectionEntryFocus[currentSection].requestIfAttached()) return@launch
                    if (shellFocus.sourceActionFocus.requestIfAttached()) return@launch
                    if (shellFocus.sectionFocus[currentSection].requestIfAttached()) return@launch
                    runCatching { shellFocus.pluginsFocus.requestFocus() }
                }
            }
        }
    }

    fun openPlaylistTable(id: String) {
        shellFocus.navPreviewPage = null
        libraryViewModel.open("playlist:$id")
    }

    fun closePlaylistTable() {
        val list = libraryViewModel.state.value.list
        if (!list.startsWith("playlist:")) return
        shellFocus.navPreviewPage = null
        val id = list.removePrefix("playlist:")
        val origin = homePlaylistOrigin
        if (origin?.playlistId == id) returnToHomePlaylist(origin)
        else libraryViewModel.closePlaylist(id)
    }

    LaunchedEffect(playlistToShow) {
        val id = playlistToShow ?: return@LaunchedEffect
        playlistToShow = null
        if (libraryState.playlists.any { it.id == id }) {
            if (page == "library") openPlaylistTable(id) else libraryViewModel.open("playlist:$id", autoFocus = false)
        }
    }

    fun enterLibraryManage() {
        libraryViewModel.manage(true)
        if (shouldAutoFocus()) {
            pageScope.launch {
                repeat(4) {
                    withFrameNanos { }
                    if (!shouldAutoFocus() || !libraryViewModel.state.value.managing) return@launch
                    if (shellFocus.libraryContentFocus.requestIfAttached()) return@launch
                }
            }
        }
    }

    fun exitLibraryManage() {
        libraryViewModel.manage(false)
        overlays.confirmBatchOpen = false
        if (shouldAutoFocus()) {
            pageScope.launch {
                withFrameNanos { }
                if (shouldAutoFocus()) shellFocus.libraryHeaderFocus.requestIfAttached()
            }
        }
    }

    fun runLibraryBatch() {
        runLibraryBatchFromShell(
            overlays = overlays,
            selectedList = selectedList,
            showingPlaylists = showingPlaylists,
            selectedPlaylist = selectedPlaylist,
            onExitLibraryManage = ::exitLibraryManage,
        )
    }

    fun closeChartDetail() {
        val selected = discoverySession.chartSelection
        pendingReturnFocus = "chart:" + selected?.let(Discovery::chartIdentityKey).orEmpty()
        discoverySession.closeChart()
    }

    val enterPage: (String) -> Unit = enter@{ target ->
        shellFocus.pageFocusJob?.cancel()
        shellFocus.backToHomeTab = false
        shellFocus.clearFocusHandoff()
        shellFocus.navPreviewPage = null
        overlays.returnFromPlayerSearch = null
        if (target != "plugins") appearanceOriginReturn = null
        if (target == "discover") {
            resetDiscoveryRoot()
        }
        if (target == "library" && page == "library" && libraryActiveFeed != null) {
            shellFocus.accountFeedFocusMemory.value = null
            shellFocus.bodyFocusMemory.value = null
            libraryViewModel.finishCloudFocusReturn()
            pluginViewModel.closeAccountFeed(rememberReturn = false)
        }
        if (target == "plugins" && page == "plugins" && pluginActiveFeed != null) {
            shellFocus.accountFeedFocusMemory.value = null
            shellFocus.bodyFocusMemory.value = null
            pluginViewModel.closeAccountFeed(rememberReturn = false)
        }
        val origin = homePlaylistOrigin
        if (target == "home" && origin != null) {
            returnToHomePlaylist(origin)
            return@enter
        }
        homePlaylistOrigin = null
        val alreadyMounted = page == target
        page = target
        if (shouldAutoFocus()) {
            inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
            if (alreadyMounted && entryFocus(target)?.requestIfAttached() == true) {
                return@enter
            }
            shellFocus.pageFocusJob = pageScope.launch {
                if (target == "home" && !shellFocus.heroFocus.attached && shellFocus.homeListState.firstVisibleItemIndex > 0) {
                    runCatching { shellFocus.homeListState.scrollToItem(0) }
                }
                repeat(12) {
                    withFrameNanos { }
                    if (!shouldAutoFocus() || page != target || playerOpen) return@launch
                    if (entryFocus(target)?.requestIfAttached() == true) return@launch
                }
                if (!shouldAutoFocus()) return@launch
                if (target == "home" && page == "home" && !playerOpen) {
                    if (shellFocus.radioCardFocus.requestIfAttached() || shellFocus.homeBodyFocus.requestIfAttached()) return@launch
                }
                if (page == target && !playerOpen) shellFocus.focusActiveTab(page)
            }
        }
    }

    PrismFocusCoordinatorEffects(
        shellFocus = shellFocus,
        overlays = overlays,
        pluginsState = state,
        activePlugins = activePlugins,
        readyCloudPlugins = readyCloudPlugins,
        hasCloudTab = showCloudTab,
        recommendationSource = recommendationSource,
        libraryState = libraryState,
        selectedList = selectedList,
        selectedPlaylist = selectedPlaylist,
        libraryTabKey = libraryTabKey,
        libraryCloudSourceId = libraryCloudSourceId,
        libraryActiveFeed = libraryActiveFeed,
        pluginActiveFeed = pluginActiveFeed,
        configuredId = configured,
        settingsSection = settingsSection,
        showUpdatePrompt = showUpdatePrompt,
        searchSuggestionsVisible = searchSuggestionsVisible,
        sheetGridCols = sheetGridCols,
        accountFeedCols = accountFeedCols,
        discoverChartCols = discoverChartCols,
        returningHomePlaylist = returningHomePlaylist,
        entryFocus = ::entryFocus,
    )

    PrismShellBackHandler(
        shellFocus = shellFocus,
        overlays = overlays,
        libraryActiveFeed = libraryActiveFeed,
        pluginActiveFeed = pluginActiveFeed,
        configuredId = configured,
        homePlaylistOrigin = homePlaylistOrigin,
        pageScope = pageScope,
        shouldAutoFocus = ::shouldAutoFocus,
        entryFocus = ::entryFocus,
        onCloseAccountFeed = closeAccountFeed,
        onExitLibraryManage = ::exitLibraryManage,
        onClosePlaylistTable = ::closePlaylistTable,
        onReturnToHomePlaylist = ::returnToHomePlaylist,
        onCloseChartDetail = ::closeChartDetail,
        onCloseConfig = closeConfig,
    )
    BackHandler(
        enabled = !playerOpen &&
            !queueOpen &&
            !overlays.contentMenuOpen &&
            !overlays.importDialog &&
            page == "plugins" &&
            pluginActiveFeed == null &&
            configured == null &&
            appearanceOriginReturn != null,
    ) {
        val restore = appearanceOriginReturn
        appearanceOriginReturn = null
        restore?.invoke()
    }

    val seenPluginTiers = remember { mutableMapOf<String, String>() }
    LaunchedEffect(state.plugins) {
        tv.prism.diagnostics.RuntimeDiagnostics.updatePluginNames(state.plugins)
        val nextTiers = state.plugins.associate { plugin ->
            plugin.id to "${plugin.source.hashCode()}:${plugin.variables}:${plugin.metadata.optJSONArray("supportedQualities")}"
        }
        val invalidatedIds = buildSet {
            nextTiers.forEach { (id, sig) ->
                val prev = seenPluginTiers[id]
                if (prev != null && prev != sig) add(id)
            }
            seenPluginTiers.keys.filter { it !in nextTiers }.forEach(::add)
        }
        seenPluginTiers.clear()
        seenPluginTiers.putAll(nextTiers)
        if (invalidatedIds.isNotEmpty()) {
            unsupportedTiers.keys.filter { key -> key.substringBefore(':') in invalidatedIds }
                .forEach(unsupportedTiers::remove)
        }
        if (selectedPlugin.isNotEmpty() && activePlugins.none { it.id == selectedPlugin }) selectedPlugin = ""
        searchSources = searchSources.intersect(activePlugins.map { it.id }.toSet())
    }

    var observedFeedState by remember(activeFeed?.pluginId, activeFeed?.type) {
        mutableStateOf<Pair<String, Boolean>?>(null)
    }
    LaunchedEffect(state.plugins, activeFeed) {
        val feed = activeFeed ?: return@LaunchedEffect
        val target = state.plugins.firstOrNull { it.id == feed.pluginId }
        if (target == null || !target.enabled || !feed.type.isSupportedBy(target.capabilities)) {
            closeAccountFeed(target != null)
            return@LaunchedEffect
        }
        val currentRevision = plugins.accountFeedRevision(target)
        val hasAnyVar = target.variables.keys().asSequence().any { target.variables.optString(it).isNotBlank() }
        val previous = observedFeedState
        observedFeedState = currentRevision to hasAnyVar
        if (previous != null && previous.first != currentRevision) {
            if (previous.second && !hasAnyVar) closeAccountFeed(true)
            else pluginViewModel.bumpFeedRefresh()
        }
    }

    val recommendationRevision = remember(recommendationSource) { recommendationSource?.requestRevision() }
    val chartRevision = remember(chartSource) { chartSource?.requestRevision() }
    var appliedChartRevision by remember { mutableStateOf<Any?>(Unit) }
    LaunchedEffect(firstFrameDrawn) {
        if (firstFrameDrawn) {
            launch(Dispatchers.Default) { warmSearchMatcher() }
        }
    }
    LaunchedEffect(firstFrameDrawn, chartRevision, page == "discover") {
        if (!firstFrameDrawn || appliedChartRevision == chartRevision) return@LaunchedEffect
        if (page == "discover") {
            appliedChartRevision = chartRevision
            discoverySession.changeChartSource(chartSource)
        } else {
            appliedChartRevision = Unit
            discoverySession.closeChart()
            discoverySession.invalidateChartCache()
        }
    }
    PrismShellPageEffects(
        shellFocus = shellFocus,
        committedTerm = committedTerm,
        displayedSearchType = displayedSearchType,
        pluginSignature = pluginSignature,
        displayedSearchSources = displayedSearchSources,
        searchSuggestionsVisible = searchSuggestionsVisible,
        searchGeneration = searchSession.generation,
        settingsSection = settingsSection,
        clearingCache = clearingCache,
        onCacheBytesUpdated = { cacheBytes = it },
        recommendationSource = recommendationSource,
        recommendationRevision = recommendationRevision,
        chartSource = chartSource,
        chartRevision = chartRevision,
    )

    val hostState by lifecycle.currentStateFlow.collectAsState()
    val motionEnabled = hostState.isAtLeast(Lifecycle.State.STARTED) && !reduceMotion &&
        (Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled())
    val visualTier = rememberAuraVisualTier()
    val prefetch = remember(prismViewport, visualTier) {
        ArtworkPrefetch(prismViewport.tvCoverPx(visualTier), samplePalette = visualTier != AuraVisualTier.Lite)
    }
    SideEffect { artworkPrefetch = prefetch }
    val isMarqueeSuspended = remember { { repeatedDirection != KeyEvent.KEYCODE_UNKNOWN } }

    val playbackVisibleInForeground = playbackActive && hostState.isAtLeast(Lifecycle.State.RESUMED)
    val shellPlaybackActive = playbackVisibleInForeground && !playerOpen && activeMv == null

    CompositionLocalProvider(
        LocalIndication provides PrismPressIndication,
        LocalAuraVisualTier provides visualTier,
        LocalPrismColors provides rememberAnimatedPrismColors(theme, motionEnabled && visualTier != AuraVisualTier.Lite, customThemeHue),
        LocalAuraMotion provides (motionEnabled && !(playerScreenOff && screenOffSettled)),
        LocalPlaybackActive provides playbackVisibleInForeground,
        LocalPrismViewport provides prismViewport,
        LocalPageBodyWidth provides prismViewport.pageBodyWidth,
        LocalMarqueeSuspended provides isMarqueeSuspended,
    ) {
        Box(
            Modifier.fillMaxSize()
                .onSizeChanged { size ->
                    if (size.width > 0 && size.height > 0 && measuredRootSize != size) {
                        measuredRootSize = size
                    }
                }
                .trackPointerHoverGate(),
        ) {
            SourceGuideDialogHost(
                open = overlays.guideOpen,
                onDismiss = { overlays.guideOpen = false },
                onOpenSourcesAdd = { openSources(true) },
            )
            PrismShellLayout(
                shellFocus = shellFocus,
                overlays = overlays,
                hasActiveSources = activePlugins.isNotEmpty(),
                pluginsError = state.error,
                libraryError = libraryState.error,
                visibleLyrics = visibleLyrics,
                hasSearchResults = hasSearchResults,
                searchSuggestionsVisible = searchSuggestionsVisible,
                libraryActiveFeed = libraryActiveFeed,
                pluginActiveFeed = pluginActiveFeed,
                configuredId = configured,
                selectedList = selectedList,
                restoreHomeOnDown = homePlaylistOrigin != null,
                shellPlaybackActive = shellPlaybackActive,
                pageScope = pageScope,
                entryFocus = ::entryFocus,
                onEnterPage = enterPage,
                onOpenPhone = { openPhoneHub(origin = it) },
                onResetDiscoveryRoot = ::resetDiscoveryRoot,
                onClearAppearanceOrigin = { appearanceOriginReturn = null },
            ) {
                PrismActivePageHost(
                    state = state,
                    activePlugins = activePlugins,
                    pluginSignature = pluginSignature,
                    recommendationSource = recommendationSource,
                    chartSource = chartSource,
                    artistSeeds = artistSeeds,
                    savedArtists = savedArtists,
                    savedAlbums = savedAlbums,
                    discoverChartCols = discoverChartCols,
                    readyCloudPlugins = readyCloudPlugins,
                    needsLoginCloudPlugins = needsLoginCloudPlugins,
                    accountInfos = accountInfos,
                    libraryActiveFeed = libraryActiveFeed,
                    pluginActiveFeed = pluginActiveFeed,
                    returningFeed = returningFeed,
                    feedRefreshNonce = feedRefreshNonce,
                    configured = configured,
                    settingsSection = settingsSection,
                    libraryState = libraryState,
                    mvCapableIds = mvCapableIds,
                    sheetGridCols = sheetGridCols,
                    accountFeedCols = accountFeedCols,
                    updateState = updateState,
                    showUpdatePrompt = showUpdatePrompt,
                    cacheBytes = cacheBytes,
                    clearingCache = clearingCache,
                    shellFocus = shellFocus,
                    overlays = overlays,
                    pageScope = pageScope,
                    returningHomePlaylist = returningHomePlaylist,
                    shouldAutoFocus = ::shouldAutoFocus,
                    entryFocus = ::entryFocus,
                    onSetHomePlaylistOrigin = { homePlaylistOrigin = it },
                    onClearReturningHomePlaylist = { returningHomePlaylist = null },
                    onOpenSources = ::openSources,
                    onOpenAppearanceSettings = ::openAppearanceSettings,
                    onResetDiscoveryRoot = ::resetDiscoveryRoot,
                    onCloseChartDetail = ::closeChartDetail,
                    onCloseAccountFeed = closeAccountFeed,
                    onCloseConfig = closeConfig,
                    onOpenPlaylistTable = ::openPlaylistTable,
                    onClosePlaylistTable = ::closePlaylistTable,
                    onEnterLibraryManage = ::enterLibraryManage,
                    onExitLibraryManage = ::exitLibraryManage,
                    onClearCache = ::clearCache,
                    onOpenPhone = { openPhoneHub(origin = it) },
                    onOpenBackupHub = { openPhoneHub("settings", it) },
                    onShowSubjectMenu = ::showSubjectMenu,
                    onOpenSubject = { song, kind, origin, menu ->
                        openSubject(song, kind, originFocus = origin, menu = menu)
                    },
                    onSyncRepositories = syncRepositories,
                )
            }
            PrismFullscreenPlayerHost(
                allPlugins = state.plugins,
                activePlugins = activePlugins,
                mvCapableIds = mvCapableIds,
                libraryState = libraryState,
                visibleLyrics = visibleLyrics,
                overlays = overlays,
                motionEnabled = motionEnabled,
                visualTier = visualTier,
                onOpenSubjectFromPlayer = { song, kind, row ->
                    openSubject(song, kind, playerMenuRow = row)
                },
            )
            PrismMvPlayerHost(
                mvCapableIds = mvCapableIds,
                visibleLyrics = visibleLyrics,
            )
            PrismGlobalOverlaysHost(
                overlays = overlays,
                shellFocus = shellFocus,
                libraryState = libraryState,
                activePlugins = activePlugins,
                mvCapableIds = mvCapableIds,
                selectedList = selectedList,
                showingPlaylists = showingPlaylists,
                selectedPlaylist = selectedPlaylist,
                updateState = updateState,
                motionEnabled = motionEnabled,
                shouldAutoFocus = ::shouldAutoFocus,
                onOpenMv = { mvController.openMv(it) },
                onOpenSubject = { song, kind, origin -> openSubject(song, kind, originFocus = origin) },
                onEnterLibraryManage = ::enterLibraryManage,
                onRunLibraryBatch = ::runLibraryBatch,
            )
            PrismShellStatusOverlay(
                activity = this@PrismApp,
                overlays = overlays,
            )
        }
    }
}
