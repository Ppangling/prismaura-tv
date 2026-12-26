package tv.prism.ui

import android.content.Intent
import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import tv.prism.MainActivity
import tv.prism.library.LibraryState
import tv.prism.library.MusicPlaylist
import tv.prism.catalog.Discovery
import tv.prism.playback.ActiveQueue
import tv.prism.playback.PlaybackPhase
import tv.prism.playback.PlaybackService
import tv.prism.sources.AccountFeedType
import tv.prism.sources.Plugin
import tv.prism.sources.PluginsState
import tv.prism.sources.cachedAccountFeed
import tv.prism.ui.home.HomePlaylistOrigin
import tv.prism.ui.library.libraryCloudPlaylistRowOffset
import tv.prism.ui.library.libraryCloudSheetFocusKey
import tv.prism.ui.settings.accountPlaylistFocusKey
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.RestoreFocusAfterDialog
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.revealFocusRow
import tv.prism.ui.widgets.uniqueComposeKeys

internal fun MainActivity.anyShellOverlayOpen(overlays: PrismOverlayState): Boolean =
    playerOpen ||
        queueOpen ||
        overlays.contentMenuOpen ||
        overlays.importDialog ||
        overlays.guideOpen ||
        overlays.confirmBatchOpen ||
        updateDialogOpen ||
        phoneSessions.dialogVisible ||
        radioMenuOpen ||
        pluginReplacements.isNotEmpty() ||
        remoteConfirmation != null ||
        activeMv != null

@Composable
internal fun MainActivity.PrismFocusCoordinatorEffects(
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    pluginsState: PluginsState,
    activePlugins: List<Plugin>,
    readyCloudPlugins: List<Plugin>,
    hasCloudTab: Boolean,
    recommendationSource: Plugin?,
    libraryState: LibraryState,
    selectedList: String,
    selectedPlaylist: MusicPlaylist?,
    libraryTabKey: String,
    libraryCloudSourceId: String?,
    libraryActiveFeed: AccountFeedRoute?,
    pluginActiveFeed: AccountFeedRoute?,
    configuredId: String?,
    settingsSection: String,
    showUpdatePrompt: Boolean,
    searchSuggestionsVisible: Boolean,
    sheetGridCols: Int,
    accountFeedCols: Int,
    discoverChartCols: Int,
    returningHomePlaylist: HomePlaylistOrigin?,
    entryFocus: (String) -> FocusAnchor?,
) {
    val deviceProfile = LocalDeviceProfile.current
    val inputMode = LocalInputModeManager.current
    val view = LocalView.current
    val windowInfo = LocalWindowInfo.current
    val windowFocused = windowInfo.isWindowFocused

    fun shouldAutoFocus(): Boolean =
        !view.isInTouchMode && (!deviceProfile.touchFirst || inputMode.inputMode != InputMode.Touch)

    fun pageFallbackFocus(targetPage: String = page): FocusRequester = when {
        targetPage == "home" && shellFocus.heroFocus.attached -> shellFocus.heroFocus.requester
        targetPage == "home" && shellFocus.homeBodyFocus.attached -> shellFocus.homeBodyFocus.requester
        else -> entryFocus(targetPage)?.takeIf { it.attached }?.requester ?: shellFocus.activeTabFocus(targetPage)
    }

    fun focusPlaylistDetailEntry(): Boolean =
        shellFocus.playlistBackFocus.requestIfAttached() ||
            shellFocus.libraryContentFocus.requestIfAttached() ||
            shellFocus.libraryHeaderFocus.requestIfAttached() ||
            shellFocus.libraryEmptyFocus.requestIfAttached()

    val currentSheetGridCols by rememberUpdatedState(sheetGridCols)
    val currentAccountFeedCols by rememberUpdatedState(accountFeedCols)
    val currentDiscoverChartCols by rememberUpdatedState(discoverChartCols)

    LaunchedEffect(windowFocused, deviceProfile.touchFirst) {
        if (windowFocused) inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
    }

    LaunchedEffect(playerOpen) {
        if (playerOpen) overlays.returnFromPlayerSearch = null
    }

    LaunchedEffect(activeMv) {
        if (activeMv == null) {
            inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
            if (!playerOpen && shouldAutoFocus()) {
                val restored = overlays.menuReturnFocus?.let {
                    runCatching { it.requestFocus() }.getOrDefault(false)
                } == true
                if (!restored) focusRecovery++
            }
        }
    }

    LaunchedEffect(selectedList) {
        overlays.confirmBatchOpen = false
    }

    LaunchedEffect(configuredId, libraryActiveFeed, pluginActiveFeed, settingsSection) {
        shellFocus.bodyFocusMemory.value = null
    }

    LaunchedEffect(page, shellFocus.navFocused) {
        if (page != "plugins" || shellFocus.navFocused) shellFocus.settingsHomeFocusKey = null
    }

    /* 界面侧补落焦：搜索页优先回结果首条，其余回页面入口；弹窗与播放页自己持有焦点。 */
    LaunchedEffect(focusRecovery) {
        if (focusRecovery == 0) return@LaunchedEffect
        if (anyShellOverlayOpen(overlays)) {
            replayKey = null
            return@LaunchedEffect
        }
        fun replayPendingKey() {
            replayKey?.let { key ->
                replayKey = null
                replaying = true
                try {
                    dispatchKeyEvent(KeyEvent(key))
                } finally {
                    replaying = false
                }
            }
        }
        inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
        repeat(10) {
            withFrameNanos { }
            if (anyShellOverlayOpen(overlays)) {
                replayKey = null
                return@LaunchedEffect
            }
            inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
            val target = if (page == "search" && !searchSuggestionsVisible && shellFocus.searchResultsFocus.attached) {
                shellFocus.searchResultsFocus
            } else {
                entryFocus(page)
            }
            if (target?.requestIfAttached() == true) {
                replayPendingKey()
                return@LaunchedEffect
            }
        }
        if (!anyShellOverlayOpen(overlays)) {
            inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
            if (runCatching { shellFocus.activeTabFocus(page).requestFocus() }.getOrDefault(false)) {
                replayPendingKey()
                return@LaunchedEffect
            }
        }
        replayKey = null
    }

    val latestLibraryState by rememberUpdatedState(libraryState)
    val latestPlugins by rememberUpdatedState(pluginsState.plugins)

    var menuWasOpen by remember { mutableStateOf(false) }
    var menuPage by remember { mutableStateOf("") }
    var menuBrowse by remember { mutableStateOf<JSONObject?>(null) }
    var menuPlayer by remember { mutableStateOf(false) }
    val contentMenuOpen = overlays.contentMenuOpen
    LaunchedEffect(contentMenuOpen, windowFocused, queueOpen, overlays.importDialog) {
        if (contentMenuOpen) {
            menuWasOpen = true
            menuPage = page
            menuBrowse = browseItem
            menuPlayer = playerOpen
            if (overlays.menuReturnFocus == null) {
                overlays.menuReturnFocus = overlays.trackMenu?.originFocus?.let { shellFocus.detailCardFocus[it] }
            }
            if (overlays.menuReturnFallbacks.isEmpty()) {
                overlays.menuReturnFallbacks = captureMenuReturnFallbacks(
                    page = page,
                    overlays = overlays,
                    shellFocus = shellFocus,
                    selectedList = selectedList,
                    selectedPlaylist = selectedPlaylist,
                    sheetGridCols = currentSheetGridCols,
                    currentLibrary = { latestLibraryState },
                    currentPlugins = { latestPlugins },
                )
            }
        } else if (menuWasOpen && (queueOpen || overlays.importDialog)) {
            // QueueDialog and PlaylistImportDialog own their own Dialog windows and focus restoration.
            menuWasOpen = false
            overlays.menuReturnFocus = null
            overlays.menuReturnFallbacks = emptyList()
        } else if (menuWasOpen && windowFocused) {
            menuWasOpen = false
            val target = overlays.menuReturnFocus
            val fallbacks = overlays.menuReturnFallbacks
            overlays.menuReturnFocus = null
            overlays.menuReturnFallbacks = emptyList()
            if (!shouldAutoFocus()) return@LaunchedEffect
            if (page != menuPage || browseItem !== menuBrowse || playerOpen != menuPlayer || overlays.importDialog) return@LaunchedEffect
            repeat(4) {
                withFrameNanos { }
                if (!shouldAutoFocus()) return@LaunchedEffect
                inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                if (target != null && runCatching { target.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
            }
            if (playerOpen) return@LaunchedEffect
            if (!shouldAutoFocus() || page != menuPage || browseItem !== menuBrowse || playerOpen != menuPlayer ||
                overlays.importDialog || overlays.resolvingSubject.isNotBlank()
            ) return@LaunchedEffect
            // Origin item was likely removed by the menu action; try neighboring items (next -> prev -> first) first.
            for (candidate in fallbacks) {
                if (!shouldAutoFocus() || page != menuPage || browseItem !== menuBrowse || playerOpen != menuPlayer) return@LaunchedEffect
                inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                if (runCatching { candidate.requester.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
                val scroll = candidate.scroll
                if (scroll != null && candidate.requester.requestAfterScroll(maxFrames = 8, timeoutMs = 200L) { scroll() }) {
                    return@LaunchedEffect
                }
            }
            if (page == "library" && selectedPlaylist != null && focusPlaylistDetailEntry()) return@LaunchedEffect
            val content = when (page) {
                "home" -> shellFocus.homeBodyFocus
                "search" -> shellFocus.searchResultsFocus
                "library" -> if (libraryActiveFeed != null) shellFocus.accountFeedEntryFocus else shellFocus.libraryContentFocus
                "discover" -> shellFocus.discoverEntryFocus
                "plugins" -> when {
                    pluginActiveFeed != null -> shellFocus.accountFeedEntryFocus
                    configuredId != null -> shellFocus.configEntryFocus
                    else -> null
                }
                else -> null
            }
            inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
            if (!content.requestIfAttached() &&
                !(page == "library" && shellFocus.libraryEmptyFocus.requestIfAttached()) &&
                !entryFocus(page).requestIfAttached()
            ) {
                shellFocus.focusActiveTab(page)
            }
        }
    }

    var queueWasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(queueOpen, windowFocused) {
        if (queueOpen) {
            queueWasOpen = true
        } else if (queueWasOpen && windowFocused) {
            queueWasOpen = false
            inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
        }
    }
    RestoreFocusAfterDialog(
        open = queueOpen,
        origin = overlays.queueOrigin?.takeIf { it.first == page }?.second,
        fallback = {
            if (shellFocus.miniAnchor.attached) shellFocus.miniFocus
            else entryFocus(page)?.takeIf { it.attached }?.requester ?: shellFocus.activeTabFocus(page)
        },
        enabled = !playerOpen && !overlays.contentMenuOpen && !overlays.importDialog,
    )

    fun tryRequest(requester: FocusRequester?): Boolean =
        requester != null && runCatching { requester.requestFocus() }.getOrDefault(false)

    suspend fun restorePlayerReturnFocus(): Boolean {
        val remembered = when (page) {
            "home" -> shellFocus.homeFocusMemory.value
            "search" -> shellFocus.searchFocusMemory.value?.first
            "library" -> when {
                libraryActiveFeed != null -> shellFocus.accountFeedFocusMemory.value?.first ?: shellFocus.bodyFocusMemory.value
                selectedList == "cloud" -> shellFocus.libraryCloudFocusMemory.value?.first ?: shellFocus.bodyFocusMemory.value
                else -> shellFocus.bodyFocusMemory.value
            }
            "discover" -> shellFocus.detailFocusMemory.value?.first ?: shellFocus.discoverFocusMemory.value?.first
            "plugins" -> if (pluginActiveFeed != null) {
                shellFocus.accountFeedFocusMemory.value?.first ?: shellFocus.bodyFocusMemory.value
            } else {
                shellFocus.bodyFocusMemory.value
            }
            else -> null
        }
        val opener = overlays.playerOrigin?.takeIf { it.first == page }?.second
        if (opener?.requestAfterScroll { } == true) return true
        repeat(3) {
            withFrameNanos { }
            if (tryRequest(remembered)) return true
        }
        when (page) {
            "home" -> return shellFocus.heroFocus.requestIfAttached() ||
                shellFocus.homePlayerFocus.requestIfAttached() || shellFocus.homeBodyFocus.requestIfAttached()
            "search" -> {
                val index = shellFocus.searchFocusMemory.value?.second ?: 0
                runCatching { shellFocus.searchListState.scrollToItem(index) }
                repeat(4) {
                    withFrameNanos { }
                    if (tryRequest(remembered)) return true
                }
                return shellFocus.searchResultsFocus.requestIfAttached()
            }
            "library" -> {
                if (libraryActiveFeed != null) {
                    val memory = shellFocus.accountFeedFocusMemory.value
                    memory?.let { runCatching { shellFocus.accountFeedListState.scrollToItem(it.second) } }
                    repeat(4) {
                        withFrameNanos { }
                        if (tryRequest(remembered)) return true
                    }
                    return shellFocus.accountFeedEntryFocus.requestIfAttached()
                }
                if (selectedList == "cloud") {
                    val memory = shellFocus.libraryCloudFocusMemory.value
                    memory?.let { runCatching { shellFocus.libraryCloudListState.scrollToItem(it.second) } }
                    repeat(4) {
                        withFrameNanos { }
                        if (tryRequest(remembered)) return true
                    }
                    return shellFocus.libraryContentFocus.requestIfAttached() ||
                        shellFocus.libraryEmptyFocus.requestIfAttached()
                }
                return shellFocus.libraryContentFocus.requestIfAttached() ||
                    shellFocus.libraryEmptyFocus.requestIfAttached() ||
                    shellFocus.playlistBackFocus.requestIfAttached() ||
                    shellFocus.libraryHeaderFocus.requestIfAttached() ||
                    shellFocus.libraryTabs[libraryTabKey].requestIfAttached()
            }
            "discover" -> {
                val memory = shellFocus.detailFocusMemory.value ?: shellFocus.discoverFocusMemory.value
                val list = when {
                    browseItem != null -> shellFocus.browseSongListState
                    discoverySession.chartSelection != null -> shellFocus.chartSongListState
                    else -> shellFocus.activeDiscoverList
                }
                memory?.let { list.requestScrollToItem(it.second) }
                repeat(4) {
                    withFrameNanos { }
                    if (tryRequest(remembered)) return true
                }
                return shellFocus.discoverEntryFocus.requestIfAttached()
            }
            "plugins" -> {
                if (pluginActiveFeed != null) {
                    val memory = shellFocus.accountFeedFocusMemory.value
                    memory?.let { runCatching { shellFocus.accountFeedListState.scrollToItem(it.second) } }
                    repeat(4) {
                        withFrameNanos { }
                        if (tryRequest(remembered)) return true
                    }
                    return shellFocus.accountFeedEntryFocus.requestIfAttached()
                }
                return if (configuredId != null) shellFocus.configEntryFocus.requestIfAttached()
                else shellFocus.sectionFocus.getValue(settingsSection).requestIfAttached()
            }
        }
        return false
    }

    var playerWasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(playerOpen) {
        if (!playerOpen) {
            playerScreenOff = false
            screenOffSettled = true
        }
        if (playerOpen) {
            shellFocus.clearFocusHandoff()
            playerWasOpen = true
        } else if (playerWasOpen) {
            withFrameNanos { }
            val enteringNewDetail = page == "discover" && browseItem != null &&
                shellFocus.focusedBrowseGeneration != browseGeneration
            if (!overlays.suppressMiniReturn && !enteringNewDetail && shouldAutoFocus()) {
                val restored = restorePlayerReturnFocus()
                if (!restored && !tryRequest(shellFocus.miniFocus)) shellFocus.focusActiveTab(page)
            }
            overlays.suppressMiniReturn = false
            // Keep playerOrigin when temporarily leaving Player into a detail view (e.g. Player -> Menu -> Album)
            // so returning Album -> Menu -> Player -> original page still restores the exact trigger button.
            if (!enteringNewDetail) {
                overlays.playerOrigin = null
            }
            playerWasOpen = false
        }
    }

    RestoreFocusAfterDialog(
        open = overlays.importDialog,
        origin = overlays.importOrigin?.second,
        fallback = {
            if (page == "home") {
                pageFallbackFocus("home")
            } else {
                when {
                    shellFocus.libraryImportFocus.attached -> shellFocus.libraryImportFocus.requester
                    shellFocus.libraryContentFocus.attached -> shellFocus.libraryContentFocus.requester
                    shellFocus.libraryHeaderFocus.attached -> shellFocus.libraryHeaderFocus.requester
                    shellFocus.libraryEmptyFocus.attached -> shellFocus.libraryEmptyFocus.requester
                    shellFocus.libraryTabs["playlists"]?.attached == true -> shellFocus.libraryTabs.getValue("playlists").requester
                    else -> entryFocus(page)?.takeIf { it.attached }?.requester ?: shellFocus.activeTabFocus(page)
                }
            }
        },
        enabled = !playerOpen &&
            !queueOpen &&
            !phoneSessions.dialogVisible &&
            !overlays.contentMenuOpen &&
            (overlays.importOrigin == null || page == overlays.importOrigin?.first),
    )
    RestoreFocusAfterDialog(
        open = radioMenuOpen,
        origin = when {
            page == "home" && shellFocus.radioCardFocus.attached -> shellFocus.radioCardFocus.requester
            page == "discover" && shellFocus.discoverEntryFocus.attached -> shellFocus.discoverEntryFocus.requester
            else -> shellFocus.bodyFocusMemory.value
        },
        fallback = { entryFocus(page)?.takeIf { it.attached }?.requester ?: shellFocus.activeTabFocus(page) },
        enabled = !playerOpen && !queueOpen && !overlays.contentMenuOpen && !overlays.importDialog,
    )
    RestoreFocusAfterDialog(
        open = remoteConfirmation != null,
        origin = shellFocus.bodyFocusMemory.value,
        fallback = { entryFocus(page)?.takeIf { it.attached }?.requester ?: shellFocus.activeTabFocus(page) },
        enabled = !playerOpen && !queueOpen && !overlays.contentMenuOpen && !phoneSessions.dialogVisible,
    )
    RestoreFocusAfterDialog(
        open = updateDialogOpen,
        origin = overlays.updateOrigin?.second,
        fallback = { pageFallbackFocus(page) },
        enabled = (overlays.updateOrigin == null || page == overlays.updateOrigin?.first) && !playerOpen,
    )
    RestoreFocusAfterDialog(
        open = phoneSessions.dialogVisible && phoneSessions.remoteMode,
        origin = overlays.phoneOrigin?.second,
        fallback = { entryFocus(page)?.takeIf { it.attached }?.requester ?: shellFocus.activeTabFocus(page) },
        enabled = page == overlays.phoneOrigin?.first && !playerOpen && !phoneSessions.dialogVisible,
    )
    RestoreFocusAfterDialog(
        open = overlays.guideOpen,
        origin = overlays.guideHelpFocus,
        fallback = { pageFallbackFocus("home") },
        enabled = page == "home" && !playerOpen,
    )
    RestoreFocusAfterDialog(
        open = pluginReplacements.isNotEmpty(),
        origin = shellFocus.bodyFocusMemory.value,
        fallback = {
            if (page == "plugins" && settingsSection == "音源") {
                if (shellFocus.sourceActionFocus.attached) shellFocus.sourceActionFocus.requester
                else shellFocus.sectionFocus.getValue("音源").requester
            } else {
                entryFocus(page)?.takeIf { it.attached }?.requester ?: shellFocus.activeTabFocus(page)
            }
        },
        enabled = !playerOpen && !queueOpen && !overlays.contentMenuOpen && !overlays.importDialog,
    )

    var homeInitialFocused by remember { mutableStateOf(false) }
    suspend fun focusHomeLanding(ignoreNav: Boolean = false) {
        if (!windowInfo.isWindowFocused || !shouldAutoFocus() || anyShellOverlayOpen(overlays)) return
        inputMode.requestKeyboardModeIfRemote(deviceProfile)
        if (!shellFocus.heroFocus.attached && shellFocus.homeListState.firstVisibleItemIndex > 0) {
            runCatching { shellFocus.homeListState.scrollToItem(0) }
        }
        repeat(12) {
            withFrameNanos { }
            if (!windowInfo.isWindowFocused ||
                !shouldAutoFocus() ||
                (!ignoreNav && shellFocus.navFocused) ||
                anyShellOverlayOpen(overlays) ||
                page != "home"
            ) return
            val target = when {
                showUpdatePrompt && shellFocus.updatePromptFocus.attached -> shellFocus.updatePromptFocus
                shellFocus.heroFocus.attached -> shellFocus.heroFocus
                else -> null
            }
            if (target?.requestIfAttached() == true) {
                homeInitialFocused = true
                return
            }
        }
        if (windowInfo.isWindowFocused &&
            shouldAutoFocus() &&
            (ignoreNav || !shellFocus.navFocused) &&
            !anyShellOverlayOpen(overlays) &&
            page == "home" &&
            (shellFocus.radioCardFocus.requestIfAttached() || shellFocus.homeBodyFocus.requestIfAttached())
        ) {
            homeInitialFocused = true
        }
    }

    LaunchedEffect(windowFocused, pluginsState.plugins.isEmpty(), activePlugins.isEmpty()) {
        if (!windowFocused || page != "home" || shellFocus.navFocused || anyShellOverlayOpen(overlays)) return@LaunchedEffect
        if (!homeInitialFocused) {
            focusHomeLanding()
        }
    }

    LaunchedEffect(activePlugins.isEmpty(), queue.isEmpty()) {
        if (page != "home" || !windowFocused || shellFocus.navFocused || anyShellOverlayOpen(overlays)) return@LaunchedEffect
        focusHomeLanding()
    }

    LaunchedEffect(page, shellFocus.focusHandoff, configuredId, pluginActiveFeed, playerOpen, windowFocused) {
        val handoff = shellFocus.focusHandoff ?: return@LaunchedEffect
        val target = handoff.target as? SubpageFocusTarget.SettingsSection ?: return@LaunchedEffect
        if (playerOpen || !windowFocused) return@LaunchedEffect
        if (page != "plugins" || configuredId != null || pluginActiveFeed != null) return@LaunchedEffect
        if (!shouldAutoFocus()) {
            shellFocus.consumeFocusHandoff(handoff.token)
            return@LaunchedEffect
        }
        inputMode.requestKeyboardModeIfRemote(deviceProfile)
        repeat(8) {
            withFrameNanos { }
            if (!shouldAutoFocus() || page != "plugins" || playerOpen || shellFocus.focusHandoff?.token != handoff.token) return@LaunchedEffect
            if (shellFocus.sectionFocus.getValue(target.section).requestIfAttached()) {
                shellFocus.consumeFocusHandoff(handoff.token)
                return@LaunchedEffect
            }
        }
        shellFocus.consumeFocusHandoff(handoff.token)
    }

    val mountLibraryList = remember(page) { libraryViewModel.state.value.list }
    var focusedPage by remember { mutableStateOf(if (page == "home") "home" else "") }
    LaunchedEffect(page, windowFocused) {
        if (page != "search") focusSearchResults = false
        if (shellFocus.navPreviewPage != null && shellFocus.navPreviewPage != page) shellFocus.navPreviewPage = null
        if (shellFocus.focusHandoff?.target?.matchesPage(page) == false) shellFocus.clearFocusHandoff()
        if (page == focusedPage) return@LaunchedEffect
        if (!windowFocused) return@LaunchedEffect
        val entryLibraryList = mountLibraryList
        focusedPage = page
        if (shellFocus.isTopNavPreview(page) || playerOpen || shellFocus.pageFocusJob?.isActive == true) return@LaunchedEffect
        if (shellFocus.backToHomeTab) {
            shellFocus.backToHomeTab = false
            return@LaunchedEffect
        }
        if (pendingReturnFocus.isNotBlank() || (page == "home" && returningHomePlaylist != null)) return@LaunchedEffect
        if (shellFocus.focusHandoff?.target?.matchesPage(page) == true) return@LaunchedEffect
        if (!shouldAutoFocus()) {
            if (page == "library" && libraryViewModel.state.value.list != entryLibraryList) {
                libraryViewModel.open(entryLibraryList)
            }
            return@LaunchedEffect
        }
        if (page == "home") {
            focusHomeLanding()
            return@LaunchedEffect
        }
        inputMode.requestKeyboardModeIfRemote(deviceProfile)
        withFrameNanos { }
        if (!shouldAutoFocus()) return@LaunchedEffect
        when (page) {
            "search" -> if (!focusSearchResults) {
                var focused = shellFocus.searchInputFocus.requestIfAttached()
                if (!focused) {
                    repeat(4) {
                        withFrameNanos { }
                        if (!shouldAutoFocus() || page != "search" || playerOpen || focusSearchResults) return@LaunchedEffect
                        if (shellFocus.searchInputFocus.requestIfAttached()) {
                            focused = true
                            return@LaunchedEffect
                        }
                    }
                }
                if (!focused && shouldAutoFocus() && page == "search" && !playerOpen) {
                    shellFocus.focusActiveTab(page)
                }
            }
            "discover" -> if (browseItem == null && discoverySession.chartSelection == null) {
                var focused = shellFocus.discoverContentEntry().requestIfAttached()
                if (!focused) {
                    repeat(4) {
                        withFrameNanos { }
                        if (!shouldAutoFocus() || page != "discover" || playerOpen ||
                            browseItem != null || discoverySession.chartSelection != null
                        ) return@LaunchedEffect
                        if (shellFocus.discoverContentEntry().requestIfAttached()) {
                            focused = true
                            return@LaunchedEffect
                        }
                    }
                }
                if (!focused && shouldAutoFocus() && page == "discover" && !playerOpen) {
                    shellFocus.focusActiveTab(page)
                }
            }
            "library" -> {
                val targetList = entryLibraryList
                val targetTabKey = when {
                    targetList.startsWith("playlist:") -> "playlists"
                    targetList == "cloud" && !hasCloudTab -> "playlists"
                    else -> targetList
                }
                val targetPlaylist = if (targetList.startsWith("playlist:")) {
                    libraryState.playlists.firstOrNull { "playlist:${it.id}" == targetList }
                } else {
                    null
                }
                var libraryFocused = false
                for (attempt in 0 until 4) {
                    if (libraryViewModel.state.value.list != targetList) {
                        libraryViewModel.open(targetList)
                    }
                    val focused = when {
                        libraryActiveFeed != null -> shellFocus.accountFeedEntryFocus.requestIfAttached()
                        targetPlaylist != null -> focusPlaylistDetailEntry()
                        else -> shellFocus.libraryTabs[targetTabKey].requestIfAttached()
                    }
                    if (focused) {
                        libraryFocused = true
                        if (libraryViewModel.state.value.list != targetList) {
                            libraryViewModel.open(targetList)
                        }
                        break
                    }
                    withFrameNanos { }
                    if (!shouldAutoFocus() || page != "library" || playerOpen) return@LaunchedEffect
                }
                if (!libraryFocused && shouldAutoFocus() && page == "library" && !playerOpen) {
                    shellFocus.focusActiveTab(page)
                }
            }
            "plugins" -> {
                fun tryPluginsEntry(): Boolean = when {
                    pluginActiveFeed != null -> shellFocus.accountFeedEntryFocus.requestIfAttached()
                    configuredId != null -> shellFocus.configEntryFocus.requestIfAttached()
                    else -> shellFocus.sectionFocus[settingsSection].requestIfAttached()
                }
                var focused = tryPluginsEntry()
                if (!focused) {
                    repeat(4) {
                        withFrameNanos { }
                        if (!shouldAutoFocus() || page != "plugins" || playerOpen) return@LaunchedEffect
                        if (tryPluginsEntry()) {
                            focused = true
                            return@LaunchedEffect
                        }
                    }
                }
                if (!focused && shouldAutoFocus() && page == "plugins" && !playerOpen) {
                    shellFocus.focusActiveTab(page)
                }
            }
        }
    }

    var wasInDiscoverDetail by remember { mutableStateOf(false) }
    var focusedChartKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(page, browseItem != null, browseGeneration, discoverySession.chartSelection, windowFocused) {
        val currentChartKey = discoverySession.chartSelection?.let(Discovery::chartIdentityKey)
        if (currentChartKey == null) focusedChartKey = null
        if (page != "discover") wasInDiscoverDetail = false
        val inDiscoverDetail = page == "discover" && (browseItem != null || discoverySession.chartSelection != null)
        if (inDiscoverDetail) wasInDiscoverDetail = true
        if (playerOpen || contentMenuOpen || queueOpen || overlays.importDialog || phoneSessions.dialogVisible) return@LaunchedEffect
        val returningToCard = pendingReturnFocus.isNotBlank()
        val alreadyFocusedDetail = (browseItem != null && shellFocus.focusedBrowseGeneration == browseGeneration) ||
            (browseItem == null && currentChartKey != null && focusedChartKey == currentChartKey)
        val enteringNewDetail = inDiscoverDetail && !returningToCard && !alreadyFocusedDetail
        if (shellFocus.navFocused && !enteringNewDetail && !returningToCard) return@LaunchedEffect
        if (!inDiscoverDetail && !returningToCard && !wasInDiscoverDetail) return@LaunchedEffect
        if (inDiscoverDetail && !returningToCard && alreadyFocusedDetail) return@LaunchedEffect
        shellFocus.detailFocusMemory.value = null
        val returnKey = pendingReturnFocus
        if (returnKey.isNotBlank()) {
            if (!windowFocused) return@LaunchedEffect
            try {
                inputMode.requestKeyboardModeIfRemote(deviceProfile)
                withFrameNanos { }
                if (browseItem != null && browseArtistSubView == null) {
                    if (returnKey.startsWith("song:")) {
                        val key = returnKey.removePrefix("song:")
                        val index = browseSongs.indexOfFirst { it.key == key }
                        if (index >= 0) runCatching { shellFocus.browseSongListState.scrollToItem(detailSongRowOffset() + index) }
                    }
                    if (returnKey.startsWith("album:")) {
                        val keys = tv.prism.ui.widgets.uniqueComposeKeys(browseAlbums) { "album:$browsePluginId:${it.optString("id")}" }
                        val index = keys.indexOf(returnKey)
                        if (index >= 0) {
                            shellFocus.browseSongListState.scrollToItem(0)
                            if (browseSongs.isNotEmpty() || browseLoading) {
                                shellFocus.browseAlbumRowState.scrollToItem(index)
                            }
                        }
                    }
                }
                if (page == "discover" && browseItem == null && returnKey.startsWith("recommend:")) {
                    val index = discoverySession.recommendations.indexOfFirst {
                        returnKey == "recommend:${recommendationSource?.id}:${it.optString("id")}"
                    }
                    if (index >= 0) {
                        shellFocus.discoverListState.scrollToItem(0)
                        if (index > 0) {
                            shellFocus.recommendationRow.scrollToItem(index - 1)
                        }
                    }
                }
                if (page == "home" && returnKey == "home:hero") {
                    runCatching { shellFocus.homeListState.scrollToItem(0) }
                }
                // The spread and the grid are mutually exclusive. A suspending scroll on
                // the unmounted grid would wait indefinitely for its first layout.
                fun revealChartOrigin() {
                    if (page != "discover" || browseItem != null || discoverySession.chartSelection != null ||
                        !returnKey.startsWith("chart:")
                    ) return
                    val row = if (shellFocus.discoverAllChartsOpen) {
                        val key = returnKey.substringAfter(':')
                        val index = discoverySession.visibleCharts().indexOfFirst { Discovery.chartIdentityKey(it) == key }
                        if (index < 0) return
                        index / currentDiscoverChartCols.coerceAtLeast(1)
                    } else 0
                    shellFocus.activeDiscoverList.requestScrollToItem(row)
                }
                revealChartOrigin()
                var resolvedReturnKey = returnKey
                if (page == "library") {
                    if (libraryActiveFeed != null && (returnKey.startsWith("song:") || returnKey.startsWith("account-sheet:"))) {
                        val feed = libraryActiveFeed
                        val feedPlugin = pluginsState.plugins.firstOrNull { it.id == feed.pluginId }
                        val cached = if (feedPlugin != null) plugins.cachedAccountFeed(feedPlugin, feed.type) else null
                        if (cached != null) {
                            if (returnKey.startsWith("account-sheet:") && feed.type.isPlaylistFeed) {
                                val at = cached.playlists.indexOfFirst { accountPlaylistFocusKey(feed.pluginId, it) == returnKey }
                                val feedCols = currentAccountFeedCols.coerceAtLeast(1)
                                if (at >= 0) runCatching { shellFocus.accountFeedListState.scrollToItem(at / feedCols) }
                            } else if (returnKey.startsWith("song:") && !feed.type.isPlaylistFeed) {
                                val key = returnKey.removePrefix("song:")
                                val at = cached.songs.indexOfFirst { it.key == key }
                                if (at >= 0) runCatching { shellFocus.accountFeedListState.scrollToItem(at) }
                            }
                        }
                    } else if (selectedList == "cloud" && returnKey.startsWith("library-cloud-card:")) {
                        runCatching { shellFocus.libraryCloudListState.scrollToItem(0) }
                    } else if (selectedList == "cloud" && returnKey.startsWith("library-cloud-sheet:")) {
                        val cloudPlugin =
                            readyCloudPlugins.firstOrNull { it.id == libraryCloudSourceId } ?: readyCloudPlugins.firstOrNull()
                        val cached = cloudPlugin?.let { plugins.cachedAccountFeed(it, AccountFeedType.USER_PLAYLISTS) }
                        if (cloudPlugin != null && cached != null) {
                            val at = cached.playlists.indexOfFirst {
                                libraryCloudSheetFocusKey(cloudPlugin.id, it) == returnKey
                            }
                            if (at >= 0) {
                                val cloudCols = currentSheetGridCols.coerceAtLeast(1)
                                runCatching {
                                    shellFocus.libraryCloudListState.scrollToItem(libraryCloudPlaylistRowOffset(cloudPlugin) + at / cloudCols)
                                }
                            }
                        }
                    } else if (returnKey.startsWith("subject:")) {
                        val subjectKey = returnKey.removePrefix("subject:")
                        val subject = libraryState.subjects.firstOrNull {
                            it.key == subjectKey && (it.kind == "artist" || it.kind == "album")
                        }
                        if (subject != null) {
                            val group = libraryState.subjects.filter { it.kind == subject.kind }
                            val at = group.indexOfFirst { it.key == subjectKey }
                            val gridCols = currentSheetGridCols.coerceAtLeast(1)
                            if (at >= 0) runCatching { shellFocus.librarySubjectListState.scrollToItem(at / gridCols) }
                        }
                    } else if (returnKey.startsWith("sheet:")) {
                        val sheetKey = returnKey.removePrefix("sheet:")
                        val savedSheets = libraryState.subjects.filter { it.kind == "sheet" }
                        val directAt = savedSheets.indexOfFirst { it.key == sheetKey }
                        val at = if (directAt >= 0) directAt else {
                            val parts = sheetKey.split(":", limit = 2)
                            if (parts.size == 2) {
                                savedSheets.indexOfFirst { it.pluginId == parts[0] && it.data.optString("id") == parts[1] }
                                    .also { idx -> if (idx >= 0) resolvedReturnKey = "sheet:${savedSheets[idx].key}" }
                            } else -1
                        }
                        if (at >= 0) {
                            val gridCols = currentSheetGridCols.coerceAtLeast(1)
                            val localRows = (libraryState.playlists.size + gridCols - 1) / gridCols
                            runCatching { shellFocus.libraryPlaylistListState.scrollToItem(localRows + 1 + at / gridCols) }
                        }
                    } else {
                        val parts = returnKey.split(":", limit = 3)
                        val kind = parts.getOrNull(0)
                        if (parts.size == 3 && (kind == "artist" || kind == "album")) {
                            val pluginId = parts[1]
                            val id = parts[2]
                            val group = libraryState.subjects.filter { it.kind == kind }
                            val at = group.indexOfFirst { it.pluginId == pluginId && it.data.optString("id") == id }
                            if (at >= 0) {
                                resolvedReturnKey = "subject:${group[at].key}"
                                val gridCols = currentSheetGridCols.coerceAtLeast(1)
                                runCatching { shellFocus.librarySubjectListState.scrollToItem(at / gridCols) }
                            }
                        }
                    }
                }
                if (page == "plugins") {
                    val feed = pluginActiveFeed
                    val feedPlugin = feed?.let { target -> pluginsState.plugins.firstOrNull { it.id == target.pluginId } }
                    val cached = if (feed != null && feedPlugin != null) plugins.cachedAccountFeed(feedPlugin, feed.type) else null
                    if (feed != null && cached != null) {
                        if (returnKey.startsWith("account-sheet:") && feed.type.isPlaylistFeed) {
                            val at = cached.playlists.indexOfFirst { accountPlaylistFocusKey(feed.pluginId, it) == returnKey }
                            val feedCols = currentAccountFeedCols.coerceAtLeast(1)
                            if (at >= 0) runCatching { shellFocus.accountFeedListState.scrollToItem(at / feedCols) }
                        } else if (returnKey.startsWith("song:") && !feed.type.isPlaylistFeed) {
                            val key = returnKey.removePrefix("song:")
                            val at = cached.songs.indexOfFirst { it.key == key }
                            if (at >= 0) runCatching { shellFocus.accountFeedListState.scrollToItem(at) }
                        }
                    }
                }
                if (!shouldAutoFocus()) {
                    if (browseItem != null) shellFocus.focusedBrowseGeneration = browseGeneration
                    return@LaunchedEffect
                }
                repeat(16) { attempt ->
                    withFrameNanos { }
                    if (!shouldAutoFocus()) return@LaunchedEffect
                    if (attempt == 2) revealChartOrigin()
                    inputMode.requestKeyboardModeIfRemote(deviceProfile)
                    val requester = if (page == "home" && resolvedReturnKey == "home:hero") {
                        when {
                            shellFocus.heroFocus.attached -> shellFocus.heroFocus.requester
                            shellFocus.homePlayerFocus.attached -> shellFocus.homePlayerFocus.requester
                            else -> null
                        }
                    } else {
                        shellFocus.detailCardFocus[resolvedReturnKey]
                    }
                    if (requester != null && runCatching { requester.requestFocus() }.getOrDefault(false)) {
                        if (browseItem != null) shellFocus.focusedBrowseGeneration = browseGeneration
                        return@LaunchedEffect
                    }
                }
                withFrameNanos { }
                if (!shouldAutoFocus()) return@LaunchedEffect
                val recovered = when (page) {
                    "search" -> shellFocus.searchInputFocus.requestIfAttached()
                    "library" -> when {
                        libraryActiveFeed != null -> shellFocus.accountFeedEntryFocus.requestIfAttached()
                        selectedPlaylist != null -> focusPlaylistDetailEntry()
                        else -> shellFocus.libraryTabs[libraryTabKey].requestIfAttached()
                    }
                    "home" -> entryFocus("home").requestIfAttached() || shellFocus.focusActiveTab("home")
                    "plugins" -> when {
                        pluginActiveFeed != null -> shellFocus.accountFeedEntryFocus.requestIfAttached()
                        configuredId != null -> shellFocus.configEntryFocus.requestIfAttached()
                        else -> shellFocus.sectionFocus.getValue(settingsSection).requestIfAttached()
                    }
                    "discover" -> if (browseItem == null && discoverySession.chartSelection == null) {
                        shellFocus.discoverContentEntry().requestIfAttached() || run {
                            shellFocus.activeDiscoverList.requestScrollToItem(0)
                            withFrameNanos { }
                            shellFocus.discoverContentEntry().requestIfAttached()
                        }
                    } else false
                    else -> false
                }
                if (recovered) return@LaunchedEffect
                if (page != "discover") return@LaunchedEffect
            } finally {
                if (currentCoroutineContext().isActive && pendingReturnFocus == returnKey) {
                    pendingReturnFocus = ""
                    if (!inDiscoverDetail) wasInDiscoverDetail = false
                }
            }
        }
        if (page != "discover") return@LaunchedEffect
        if (alreadyFocusedDetail) return@LaunchedEffect
        if (!windowFocused) return@LaunchedEffect
        if (!inDiscoverDetail) {
            if (!wasInDiscoverDetail) return@LaunchedEffect
            wasInDiscoverDetail = false
        }
        val isEasterEgg = browseItem != null && isShellvonEntity(browsePluginId, browseKind, browseItem)
        if (!shouldAutoFocus()) {
            if (browseItem != null && discoverySession.chartSelection == null) {
                snapshotFlow { !browseLoading && browseStatus != "正在加载…" }.first { it }
                if (!shouldAutoFocus()) {
                    if (!isEasterEgg && shellFocus.browseSongListState.layoutInfo.totalItemsCount > 0) {
                        runCatching { shellFocus.browseSongListState.scrollToItem(0) }
                    }
                    shellFocus.focusedBrowseGeneration = browseGeneration
                    return@LaunchedEffect
                }
            } else {
                if (currentChartKey != null) focusedChartKey = currentChartKey
                return@LaunchedEffect
            }
        }
        inputMode.requestKeyboardModeIfRemote(deviceProfile)
        val waitingForLoadingDetail = (browseItem != null && browseLoading && browseSongs.isEmpty()) ||
            (discoverySession.chartSelection != null && !discoverySession.chartHasEntry &&
                discoverySession.chartDetailLoading)
        if (waitingForLoadingDetail) {
            for (attempt in 0 until 4) {
                if (!shouldAutoFocus()) return@LaunchedEffect
                if (shellFocus.detailLoadingFocus.requestIfAttached()) break
                withFrameNanos { }
            }
        }
        when {
            browseItem != null && discoverySession.chartSelection == null -> snapshotFlow {
                !browseLoading && browseStatus != "正在加载…"
            }.first { it }
            discoverySession.chartSelection != null -> snapshotFlow {
                discoverySession.chartHasEntry || !discoverySession.chartDetailLoading
            }.first { it }
            else -> Unit
        }
        if (!shouldAutoFocus()) {
            if (browseItem != null) {
                if (!isEasterEgg && shellFocus.browseSongListState.layoutInfo.totalItemsCount > 0) {
                    runCatching { shellFocus.browseSongListState.scrollToItem(0) }
                }
                shellFocus.focusedBrowseGeneration = browseGeneration
            } else if (currentChartKey != null) {
                focusedChartKey = currentChartKey
            }
            return@LaunchedEffect
        }
        if (discoverySession.chartSelection != null && !discoverySession.chartHasEntry && !shellFocus.discoverEntryFocus.attached) {
            focusedChartKey = currentChartKey
            shellFocus.focusActiveTab(page)
            return@LaunchedEffect
        }
        if (browseItem != null && !isEasterEgg && shellFocus.browseSongListState.layoutInfo.totalItemsCount > 0) {
            runCatching { shellFocus.browseSongListState.scrollToItem(0) }
        }
        val target = when {
            browseItem != null -> shellFocus.detailHeaderFocus
            discoverySession.chartSelection != null -> shellFocus.discoverEntryFocus
            else -> shellFocus.discoverContentEntry()
        }
        repeat(16) {
            withFrameNanos { }
            if (!shouldAutoFocus()) return@LaunchedEffect
            inputMode.requestKeyboardModeIfRemote(deviceProfile)
            if (target.requestIfAttached()) {
                if (target !== shellFocus.detailHeaderFocus) {
                    if (currentChartKey != null) focusedChartKey = currentChartKey
                    return@LaunchedEffect
                }
                withFrameNanos { }
                if (shellFocus.detailHeaderFocused) {
                    shellFocus.focusedBrowseGeneration = browseGeneration
                    return@LaunchedEffect
                }
            }
        }
        if (!shouldAutoFocus()) return@LaunchedEffect
        if (browseItem != null) {
            val first = browseSongs.firstOrNull()
            val requester = first?.let { shellFocus.detailCardFocus["song:${it.key}"] }
            if (requester != null && runCatching { requester.requestFocus() }.getOrDefault(false)) {
                shellFocus.focusedBrowseGeneration = browseGeneration
                return@LaunchedEffect
            }
        }
        if (currentChartKey != null) focusedChartKey = currentChartKey
        shellFocus.focusActiveTab(page)
    }
}

@Composable
internal fun MainActivity.PrismShellBackHandler(
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    libraryActiveFeed: AccountFeedRoute?,
    pluginActiveFeed: AccountFeedRoute?,
    configuredId: String?,
    homePlaylistOrigin: HomePlaylistOrigin?,
    pageScope: CoroutineScope,
    shouldAutoFocus: () -> Boolean,
    entryFocus: (String) -> FocusAnchor?,
    onCloseAccountFeed: (Boolean) -> Unit,
    onExitLibraryManage: () -> Unit,
    onClosePlaylistTable: () -> Unit,
    onReturnToHomePlaylist: (HomePlaylistOrigin) -> Unit,
    onCloseChartDetail: () -> Unit,
    onCloseConfig: () -> Unit,
) {
    BackHandler {
        when {
            playerScreenOff && playerOpen -> {
                playerScreenOff = false
                screenOffSettled = true
            }
            playerOpen -> playerOpen = false
            page == "library" && libraryActiveFeed != null -> onCloseAccountFeed(true)
            page == "library" && libraryViewModel.state.value.managing -> onExitLibraryManage()
            page == "library" && libraryViewModel.state.value.list.startsWith("playlist:") -> onClosePlaylistTable()
            page == "library" && homePlaylistOrigin != null -> onReturnToHomePlaylist(homePlaylistOrigin)
            page == "search" && overlays.returnFromPlayerSearch != null -> {
                val restore = overlays.returnFromPlayerSearch
                overlays.returnFromPlayerSearch = null
                restore?.invoke()
            }
            browseItem != null && page == "discover" -> leaveBrowse()
            discoverySession.chartSelection != null && page == "discover" -> onCloseChartDetail()
            page == "plugins" && pluginActiveFeed != null -> onCloseAccountFeed(true)
            page == "plugins" && configuredId != null -> onCloseConfig()
            page != "home" -> {
                shellFocus.pageFocusJob?.cancel()
                val homeKey = shellFocus.settingsHomeFocusKey.takeIf { page == "plugins" }
                shellFocus.backToHomeTab = homeKey == null
                if (homeKey != null) pendingReturnFocus = homeKey
                overlays.pendingSong = null
                page = "home"
                if (homeKey == null && shouldAutoFocus()) {
                    if (!runCatching { shellFocus.activeTabFocus(page).requestFocus() }.getOrDefault(false)) {
                        shellFocus.pageFocusJob = pageScope.launch {
                            withFrameNanos { }
                            if (shouldAutoFocus()) shellFocus.focusActiveTab(page)
                        }
                    }
                }
            }
            page == "home" && shellFocus.homeListState.firstVisibleItemIndex > 0 -> {
                pageScope.launch {
                    if (!reduceMotion) shellFocus.homeListState.animateScrollToItem(0)
                    else shellFocus.homeListState.scrollToItem(0)
                    withFrameNanos { }
                    if (shouldAutoFocus() && !entryFocus("home").requestIfAttached()) {
                        shellFocus.focusActiveTab(page)
                    }
                }
            }
            else -> {
                val now = SystemClock.elapsedRealtime()
                if (playing && now - exitArmedAt > 2_000) {
                    exitArmedAt = now
                    status = "再次返回即可退出"
                    return@BackHandler
                }
                saveResume()
                exitingAfterResumeSave = true
                recovery?.ready?.cancel()
                recovery = null
                resolving?.cancel()
                resolvePlayIntent.clear()
                streamSwap?.cancel()
                val ready = controller
                if (ready != null) {
                    runCatching { resetStream(ready) }
                } else {
                    connection?.let { pending ->
                        ActiveQueue.attempt.clear()
                        pending.addListener({
                            runCatching { pending.get() }.getOrNull()?.let {
                                runCatching { it.stop(); it.clearMediaItems() }
                            }
                        }, ContextCompat.getMainExecutor(this@PrismShellBackHandler))
                    }
                }
                queue = emptyList()
                queueIndex = -1
                playing = false
                lyrics = emptyList()
                lyricSongKey = ""
                loadedKey = ""
                ActiveQueue.source = null
                playbackPhase = PlaybackPhase.Idle
                lyricCalibrationMs = 0L
                stopService(Intent(this@PrismShellBackHandler, PlaybackService::class.java))
                finish()
            }
        }
    }
}
