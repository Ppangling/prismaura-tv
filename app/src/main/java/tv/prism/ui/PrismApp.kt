package tv.prism.ui

import android.animation.ValueAnimator
import android.content.Context
import android.os.Build
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.tv.material3.Text
import coil.imageLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import tv.prism.MainActivity
import tv.prism.catalog.Discovery
import tv.prism.catalog.subjectTitle
import tv.prism.catalog.warmSearchMatcher
import tv.prism.clearDirectory
import tv.prism.directorySize
import tv.prism.library.SavedSubject
import tv.prism.library.Song
import tv.prism.lyrics.withoutOpeningHeading
import tv.prism.sources.*
import tv.prism.ui.discovery.DiscoverTabHost
import tv.prism.ui.home.HomePlaylistOrigin
import tv.prism.ui.widgets.*

@Composable
internal fun MainActivity.PrismApp() {
    val deviceProfile = LocalDeviceProfile.current
    val inputMode = LocalInputModeManager.current
    val windowInfo = LocalWindowInfo.current
    val windowFocused = windowInfo.isWindowFocused
    fun shouldAutoFocus(): Boolean =
        !deviceProfile.touchFirst || inputMode.inputMode != InputMode.Touch

    val shellDensity = LocalDensity.current
    val shellLayoutDirection = LocalLayoutDirection.current
    val shellSafeInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val shellHorizontalPadPx = if (!deviceProfile.isTv) {
        shellSafeInsets.getLeft(shellDensity, shellLayoutDirection) +
            shellSafeInsets.getRight(shellDensity, shellLayoutDirection)
    } else {
        0
    }
    val shellConfig = LocalConfiguration.current
    var measuredRootWidthPx by remember { mutableIntStateOf(0) }
    val rootWidthPx = measuredRootWidthPx.takeIf { it > 0 }
        ?: remember(shellConfig) { resources.displayMetrics.widthPixels }.takeIf { it > 0 }
        ?: windowInfo.containerSize.width.takeIf { it > 0 }
        ?: resources.displayMetrics.widthPixels
    val pageBodyWidth = with(shellDensity) {
        (rootWidthPx - shellHorizontalPadPx - PrismPagePadding.roundToPx() * 2)
            .coerceAtLeast(0)
            .toDp()
    }.coerceAtLeast(240.dp)
    val sheetGridCols = adaptiveSheetGridColumns(pageBodyWidth)
    val accountFeedCols = adaptiveSheetGridColumns((pageBodyWidth - 12.dp).coerceAtLeast(240.dp))
    val discoverChartCols = when {
        pageBodyWidth < 520.dp -> 1
        pageBodyWidth < 760.dp -> 2
        else -> 3
    }

    LaunchedEffect(Unit) {
        withFrameNanos { }
        withFrameNanos { }
        startPlaybackAndMaintenance()
    }

    val track = queue.getOrNull(queueIndex)
    val visibleLyrics = remember(lyrics, hideHeading, track) {
        if (hideHeading && track != null) lyrics.withoutOpeningHeading(track.title, track.artist) else lyrics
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
    val pluginSignature = remember(state.plugins) {
        state.plugins.joinToString("|") {
            "${it.id}:${it.enabled}:${it.source.hashCode()}:${it.metadata}:${it.variables}"
        }
    }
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
    val selectedPlaylist = if (selectedList.startsWith("playlist:")) {
        libraryState.playlists.firstOrNull { "playlist:${it.id}" == selectedList }
    } else {
        null
    }
    val libraryTabKey = when {
        selectedList.startsWith("playlist:") -> "playlists"
        selectedList == "cloud" && readyCloudPlugins.isEmpty() -> "playlists"
        else -> selectedList
    }
    val discoverChartsOffset = 1 + (if (artistSeeds.isNotEmpty()) 2 else 0) +
        (if (recommendationSource != null) 1 else 0) +
        (if (savedArtists.isNotEmpty()) 2 else 0) + (if (savedAlbums.isNotEmpty()) 2 else 0)
    val showUpdatePrompt = updateState.release != null && !updateState.skipped && updateState.remind

    val overlays = rememberPrismOverlayState()
    val mvController = rememberMvOverlayController()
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
    var homeChartOrigin by remember { mutableStateOf(false) }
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
            discoverySession.chartSelection != null -> shellFocus.discoverEntryFocus.takeIf { discoverySession.chartSongs.isNotEmpty() }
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
        homeChartOrigin = false
        discoverySession.closeChart()
        browseReturnPage = "discover"
        playerMenuRestoreRow = null
        pageScope.launch { shellFocus.discoverListState.scrollToItem(0) }
    }

    fun showSubjectMenu(plugin: Plugin, kind: String, item: JSONObject, focus: FocusRequester) {
        overlays.menuReturnFocus = focus
        overlays.subjectMenu = SavedSubject(plugin.id, kind, item, plugin.displayName)
    }

    var cacheBytes by remember { mutableStateOf<Long?>(null) }
    var clearingCache by remember { mutableStateOf(false) }
    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    fun clearCache() {
        if (!clearingCache) {
            lifecycleScope.launch {
                clearingCache = true
                try {
                    withContext(Dispatchers.IO) {
                        val images = imageLoader.diskCache
                        val preserved = setOfNotNull(
                            images?.directory?.toFile(),
                            java.io.File(cacheDir, "app-updates"),
                        )
                        cacheDir.listFiles()?.forEach { entry ->
                            if (entry !in preserved) entry.deleteRecursively()
                        }
                        images?.clear()
                    }
                    getSharedPreferences("discovery", Context.MODE_PRIVATE).edit().clear().apply()
                    hotSearchCache.clear()
                    discoverySession.invalidateChartCache()
                    plugins.clearAllAccountFeeds(preserveAuthSession = true)
                    status = "缓存已清理"
                    chartSource?.let { discoverySession.loadCharts(it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    status = "清理缓存失败：${e.message ?: "未知错误"}"
                } finally {
                    clearingCache = false
                }
            }
        }
    }
    fun openPhoneHub(entry: String? = null, origin: FocusRequester? = null) {
        openPhoneRemoteHub(
            entry = entry,
            origin = origin,
            importDraft = overlays.importDraft,
            onRecordOrigin = { overlays.phoneOrigin = it },
            onClearReturnFromPlayerSearch = { overlays.returnFromPlayerSearch = null },
            onResetDiscoveryRoot = ::resetDiscoveryRoot,
            onOpenMv = { mvController.openMv(it) },
            onCloseMv = mvController::closeMv,
        )
    }

    fun searchSubject(name: String, kind: String, song: Song, playerMenuRow: String?) {
        if (playerOpen) {
            val originPage = page
            val originBrowse = captureBrowse()
            val originStack = browseStack.toList()
            overlays.returnFromPlayerSearch = {
                browseStack.clear()
                browseStack.addAll(originStack)
                browseItem = null
                originBrowse?.let(::restoreBrowse)
                playerMenuRestoreRow = playerMenuRow
                page = originPage
                playerOpen = true
            }
        }
        playerOpen = false
        val albumCapable = plugins.state.value.plugins.any { it.enabled && supportsSubjectSearch(it, "album") }
        val query = if (kind == "album" && song.artist.isNotBlank() && song.artist != "未知歌手") "${song.artist} $name" else name
        searchViewModel.editDraft(query)
        searchType = if (kind == "album" && !albumCapable) "music" else kind
        page = "search"
        if (!busy || searchSession.isRunning) search(query, navigating = true)
    }

    fun openSubject(song: Song, kind: String, originFocus: String = "", menu: Boolean = false, playerMenuRow: String? = null) {
        subjectJob?.cancel()
        overlays.resolvingSubject = ""
        queueOpen = false
        val label = if (kind == "artist") "歌手" else "专辑"
        val name = (if (kind == "artist") song.artist else song.album).trim()
        if (name.isBlank() || name == "未知歌手") {
            status = "这首歌没有${label}信息"
            return
        }
        if (playerOpen) overlays.suppressMiniReturn = true
        val plugin = plugins.state.value.plugins.firstOrNull { it.id == song.pluginId && it.enabled }
        if (plugin == null) {
            searchSubject(name, kind, song, playerMenuRow)
            return
        }
        fun acceptSubject(item: JSONObject) {
            if (menu) showSubjectMenu(plugin, kind, item, shellFocus.detailFocus(originFocus))
            else openBrowse(plugin, item, kind, originFocus, playerMenuRow)
        }
        val directId = (if (kind == "artist") song.data.optString("artistId") else song.data.optString("albumId")).trim()
        if (directId.isNotBlank()) {
            val subject = JSONObject()
                .put("id", directId)
                .put("title", name)
                .put("name", name)
                .put("artist", song.artist)
                .put("artwork", if (kind == "artist") song.data.optString("artistArtwork") else song.artwork)
            status = ""
            acceptSubject(subject)
            return
        }
        if (!supportsSubjectSearch(plugin, kind)) {
            searchSubject(name, kind, song, playerMenuRow)
            return
        }
        val originPage = page
        val originPlayer = playerOpen
        val originItem = browseItem
        overlays.resolvingSubject = "正在查找$label · $name"
        subjectJob = lifecycleScope.launch {
            try {
                val response = plugins.client.call(
                    plugin.source,
                    plugin.variables,
                    "search",
                    JSONArray().put(name).put(1).put(kind),
                    plugin.id,
                ) as? JSONObject ?: error("音源未返回搜索结果")
                val data = response.optJSONArray("data") ?: JSONArray()
                if (originPage != page || originPlayer != playerOpen || originItem !== browseItem) return@launch
                val candidates = (0 until minOf(data.length(), 50)).mapNotNull { data.optJSONObject(it) }
                val wanted = normalizedName(name)
                val exact = candidates.firstOrNull { normalizedName(subjectTitle(it)) == wanted }
                val best = exact ?: if (kind == "album") {
                    candidates.firstOrNull {
                        val candidate = normalizedName(subjectTitle(it))
                        candidate.isNotBlank() && (candidate.contains(wanted) || wanted.contains(candidate))
                    } ?: candidates.firstOrNull()
                } else {
                    null
                }
                if (best == null) {
                    status = "没有找到「$name」的$label，已改为搜索"
                    searchSubject(name, kind, song, playerMenuRow)
                } else {
                    status = ""
                    acceptSubject(best)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (originPage != page || originPlayer != playerOpen || originItem !== browseItem) return@launch
                status = "打开$label 失败：${e.message ?: "未知错误"}，已改为搜索"
                searchSubject(name, kind, song, playerMenuRow)
            } finally {
                if (currentCoroutineContext().isActive) overlays.resolvingSubject = ""
            }
        }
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
        inputMode.requestKeyboardModeIfRemote(deviceProfile)
        if (shouldAutoFocus()) {
            pageScope.launch {
                repeat(6) {
                    withFrameNanos { }
                    if (!shouldAutoFocus()) return@launch
                    if (origin?.let { shellFocus.sourceConfigFocus[it] }.requestIfAttached()) return@launch
                }
                if (shouldAutoFocus()) shellFocus.sourceActionFocus.requestIfAttached()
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
        val keys = libraryViewModel.state.value.selected
        if (keys.isEmpty()) {
            status = "先用确定键选中要处理的条目"
            return
        }
        val playlistId = selectedPlaylist?.id
        if (overlays.batchRunning) return
        overlays.batchRunning = true
        lifecycleScope.launch {
            try {
                when {
                    selectedList == "recent" -> {
                        library.removeRecent(keys)
                        status = "已删除 ${keys.size} 条播放记录"
                    }
                    selectedList in setOf("artists", "albums") -> {
                        library.removeSubjects(keys)
                        status = "已移除 ${keys.size} 个收藏"
                    }
                    showingPlaylists -> {
                        library.removePlaylists(keys)
                        status = "已删除 ${keys.size} 个歌单"
                    }
                    playlistId != null -> {
                        library.removeSongsFrom(playlistId, keys)
                        status = "已从歌单移出 ${keys.size} 首"
                    }
                    else -> {
                        library.removeFavorites(keys)
                        status = "已取消收藏 ${keys.size} 首"
                    }
                }
                exitLibraryManage()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = e.message ?: "操作失败"
                overlays.confirmBatchOpen = false
            } finally {
                overlays.batchRunning = false
            }
        }
    }

    fun closeChartDetail() {
        if (homeChartOrigin) {
            homeChartOrigin = false
            pendingReturnFocus = "home:hot-chart"
            discoverySession.closeChart()
            page = "home"
        } else {
            val selected = discoverySession.chartSelection
            pendingReturnFocus = "chart:" + selected?.optString("id").orEmpty().ifBlank { selected?.optString("title").orEmpty() }
            discoverySession.closeChart()
        }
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
        homeChartOrigin = false
        val alreadyMounted = page == target
        page = target
        if (shouldAutoFocus()) {
            inputMode.requestKeyboardModeIfRemote(deviceProfile)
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
        discoverChartsOffset = discoverChartsOffset,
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
    LaunchedEffect(firstFrameDrawn, chartRevision) {
        if (firstFrameDrawn) {
            launch(Dispatchers.Default) { warmSearchMatcher() }
            discoverySession.changeChartSource(chartSource)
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
    val isMarqueeSuspended = remember { { repeatedDirection != KeyEvent.KEYCODE_UNKNOWN } }

    val playbackVisibleInForeground = playbackActive && hostState.isAtLeast(Lifecycle.State.RESUMED)
    val shellPlaybackActive = playbackVisibleInForeground && !playerOpen && activeMv == null

    CompositionLocalProvider(
        LocalIndication provides PrismPressIndication,
        LocalAuraVisualTier provides visualTier,
        LocalPrismColors provides rememberAnimatedPrismColors(theme, motionEnabled && visualTier != AuraVisualTier.Lite, customThemeHue),
        LocalAuraMotion provides (motionEnabled && !(playerScreenOff && screenOffSettled)),
        LocalPlaybackActive provides playbackVisibleInForeground,
        LocalPageBodyWidth provides pageBodyWidth,
        LocalMarqueeSuspended provides isMarqueeSuspended,
    ) {
        val c = LocalPrismColors.current
        Box(
            Modifier.fillMaxSize()
                .onSizeChanged { if (it.width > 0 && measuredRootWidthPx != it.width) measuredRootWidthPx = it.width }
                .trackPointerHoverGate(),
        ) {
            SourceGuideDialogHost(
                open = overlays.guideOpen,
                onDismiss = { overlays.guideOpen = false },
                onOpenSourcesAdd = { openSources(true) },
            )
            CompositionLocalProvider(LocalPlaybackActive provides shellPlaybackActive) {
            Box(Modifier.fillMaxSize().focusProperties { canFocus = !playerOpen }) {
                PrismBackground {
                    Column(
                        Modifier.fillMaxSize()
                            .prismSafeDrawingPadding(includeIme = true)
                            .padding(horizontal = PrismPagePadding, vertical = 20.dp),
                    ) {
                        PrismTopBarHost(
                            shellFocus = shellFocus,
                            overlays = overlays,
                            libraryActiveFeed = libraryActiveFeed,
                            pluginActiveFeed = pluginActiveFeed,
                            selectedList = selectedList,
                            searchSuggestionsVisible = searchSuggestionsVisible,
                            restoreHomeOnDown = homePlaylistOrigin != null,
                            pageScope = pageScope,
                            entryFocus = ::entryFocus,
                            onEnterPage = enterPage,
                            onOpenPhone = { openPhoneHub(origin = it) },
                            onResetDiscoveryRoot = ::resetDiscoveryRoot,
                            onClearAppearanceOrigin = { appearanceOriginReturn = null },
                        )
                        Spacer(Modifier.height(18.dp))
                        if (state.error != null || libraryState.error != null) {
                            Text(
                                state.error ?: libraryState.error.orEmpty(),
                                fontSize = 12.sp,
                                color = c.danger,
                                modifier = Modifier.padding(bottom = 8.dp),
                                maxLines = 2,
                            )
                        }
                        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                            PrismActivePageHost(
                                state = state,
                                activePlugins = activePlugins,
                                pluginSignature = pluginSignature,
                                recommendationSource = recommendationSource,
                                chartSource = chartSource,
                                artistSeeds = artistSeeds,
                                savedArtists = savedArtists,
                                savedAlbums = savedAlbums,
                                discoverChartsOffset = discoverChartsOffset,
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
                                onSetHomeChartOrigin = { homeChartOrigin = it },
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
                                onOpenBackupHub = { openPhoneHub("settings", it) },
                                onShowSubjectMenu = ::showSubjectMenu,
                                onOpenSubject = { song, kind, origin, menu ->
                                    openSubject(song, kind, originFocus = origin, menu = menu)
                                },
                                onSyncRepositories = syncRepositories,
                            )
                        }
                        PrismMiniPlayerHost(
                            shellFocus = shellFocus,
                            overlays = overlays,
                            visibleLyrics = visibleLyrics,
                            hasSearchResults = hasSearchResults,
                            searchSuggestionsVisible = searchSuggestionsVisible,
                            libraryActiveFeed = libraryActiveFeed,
                            pluginActiveFeed = pluginActiveFeed,
                            selectedList = selectedList,
                            pageScope = pageScope,
                            entryFocus = ::entryFocus,
                        )
                    }
                }
            }
            }
            PrismFullscreenPlayerHost(
                allPlugins = state.plugins,
                activePlugins = activePlugins,
                mvCapableIds = mvCapableIds,
                libraryState = libraryState,
                visibleLyrics = visibleLyrics,
                mvController = mvController,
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
                mvController = mvController,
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
                pageScope = pageScope,
                shouldAutoFocus = ::shouldAutoFocus,
                onOpenMv = { mvController.openMv(it) },
                onOpenSubject = { song, kind, origin -> openSubject(song, kind, originFocus = origin) },
                onEnterLibraryManage = ::enterLibraryManage,
                onRunLibraryBatch = ::runLibraryBatch,
            )
            StatusOverlay(
                status = { status },
                keepVisible = { !playerOpen && page == "search" && searchBusy },
                token = { statusToken },
                suppressed = { playerScreenOff || overlays.contentMenuOpen },
                endPadding = if (queueOpen) 484.dp else 32.dp,
            )
        }
    }
}

@Composable
private fun MainActivity.PrismShellPageEffects(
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
private fun MainActivity.PrismTopBarHost(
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
    )
}

@Composable
private fun MainActivity.PrismActivePageHost(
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
    libraryState: tv.prism.library.LibraryState,
    mvCapableIds: Set<String>,
    sheetGridCols: Int,
    accountFeedCols: Int,
    updateState: tv.prism.updates.AppUpdateState,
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
