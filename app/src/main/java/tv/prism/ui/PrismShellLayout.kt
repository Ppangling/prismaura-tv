package tv.prism.ui

import android.content.Context
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import androidx.tv.material3.Text
import coil.imageLoader
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import tv.prism.MainActivity
import tv.prism.catalog.subjectTitle
import tv.prism.library.MusicPlaylist
import tv.prism.library.SavedSubject
import tv.prism.library.Song
import tv.prism.lyrics.LyricLine
import tv.prism.playback.PlaybackPhase
import tv.prism.playback.audioQualityLabel
import tv.prism.sources.*
import tv.prism.ui.discovery.BrowseDetailTopBarState
import tv.prism.ui.discovery.DetailFloatingTopBar
import tv.prism.ui.home.HomeEmptyVinylBackdrop
import tv.prism.ui.home.HomeShellBackdropHost
import tv.prism.ui.home.clearHomeBackdropAnalysis
import tv.prism.ui.widgets.ActiveInputSession
import tv.prism.ui.widgets.AuraClock
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.LocalMiniPlayerClearance
import tv.prism.ui.widgets.LocalPlaybackActive
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismBackground
import tv.prism.ui.widgets.PrismBrandMark
import tv.prism.ui.widgets.PrismDisplayFont
import tv.prism.ui.widgets.StatusOverlay
import tv.prism.ui.widgets.clearAmbienceCache
import tv.prism.ui.widgets.prismSafeDrawingPadding
import tv.prism.ui.widgets.requestIfAttached

private const val ROOM_NAV_PREVIEW_QUIET_MS = 150L

private val ShellNavLabels = mapOf(
    "home" to "首页",
    "search" to "搜索",
    "library" to "我的",
    "discover" to "发现",
    "plugins" to "设置",
)

internal fun shouldCollapseChromeForIme(viewport: PrismViewport): Boolean =
    viewport.shouldCollapseShellChromeForIme ||
        (!viewport.isTv && viewport.availableHeight < 220.dp && ActiveInputSession.isEditing)

private fun roomMiniPlaybackStatus(phase: PlaybackPhase): String = when {
    phase == PlaybackPhase.Failed -> "播放中断"
    phase == PlaybackPhase.WaitingForNetwork -> phase.message
    phase.holdControls -> phase.message
    else -> ""
}

@Composable
internal fun MainActivity.PrismShellLayout(
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    hasActiveSources: Boolean,
    pluginsError: String?,
    libraryError: String?,
    visibleLyrics: List<LyricLine>,
    hasSearchResults: Boolean,
    searchSuggestionsVisible: Boolean,
    libraryActiveFeed: AccountFeedRoute?,
    pluginActiveFeed: AccountFeedRoute?,
    configuredId: String?,
    selectedList: String,
    restoreHomeOnDown: Boolean,
    shellPlaybackActive: Boolean,
    pageScope: CoroutineScope,
    entryFocus: (String) -> FocusAnchor?,
    onEnterPage: (String) -> Unit,
    onOpenPhone: (FocusRequester?) -> Unit,
    onResetDiscoveryRoot: () -> Unit,
    onClearAppearanceOrigin: () -> Unit,
    pageContent: @Composable () -> Unit,
) {
    val c = LocalPrismColors.current
    val prismViewport = LocalPrismViewport.current
    val isBottomDock = prismViewport.shellChromeMode == PrismShellChromeMode.HandsetBottomDock
    val shortShell = prismViewport.isShortHeight
    val collapseChromeForIme = shouldCollapseChromeForIme(prismViewport)
    val hideMiniForIme = prismViewport.imeOpen || collapseChromeForIme
    val recordPage = !isBottomDock && page == "discover" && browseItem != null &&
        !isShellvonEntity(browsePluginId, browseKind, browseItem)
    // Room 06.3 `.mini`: shown on non-home, non-settings, non-short viewports when queue is non-empty.
    val showMiniBar = page != "home" &&
        page != "plugins" &&
        !shortShell &&
        queue.isNotEmpty() &&
        !hideMiniForIme &&
        !playerOpen &&
        activeMv == null
    val shellPlaying = (if (resolving?.isActive == true) effectivePlayIntent() else playing) &&
        !playerOpen && activeMv == null
    val miniStatusText = roomMiniPlaybackStatus(playbackPhase).ifBlank { liveStreamTitle }
    val errorMessage = pluginsError ?: libraryError
    val inSubPage = when (page) {
        "discover" -> browseItem != null || discoverySession.chartSelection != null
        "library" -> true
        "plugins" -> configuredId != null || pluginActiveFeed != null
        else -> false
    }

    val homeSong = if (page == "home") queue.getOrNull(queueIndex) else null

    CompositionLocalProvider(
        LocalPlaybackActive provides shellPlaybackActive,
        tv.prism.ui.widgets.LocalShellObscured provides (playerOpen || activeMv != null),
    ) {
        Box(Modifier.fillMaxSize().focusProperties { canFocus = !playerOpen && activeMv == null }) {
            PrismBackground {
                if (page == "home") {
                    if (!hasActiveSources && queue.isEmpty()) {
                        HomeEmptyVinylBackdrop()
                    } else {
                        HomeShellBackdropHost(homeSong, shellFocus.homeListState)
                    }
                }
                val stageTopPad = when {
                    collapseChromeForIme -> 6.dp
                    !isBottomDock && shortShell -> 10.dp
                    else -> prismViewport.pagePaddingY
                }
                val stageBottomPad = when {
                    isBottomDock -> 0.dp
                    showMiniBar -> if (prismViewport.windowWidth < 680.dp) 8.dp else 14.dp
                    else -> stageTopPad
                }

                Column(
                    Modifier.fillMaxSize()
                        .prismSafeDrawingPadding(includeIme = prismViewport.imeOpen),
                ) {
                    Column(
                        Modifier.weight(1f)
                            .fillMaxWidth()
                            .padding(
                                start = prismViewport.pagePaddingX,
                                end = prismViewport.pagePaddingX,
                                top = stageTopPad,
                                bottom = stageBottomPad,
                            ),
                    ) {
                        if (!collapseChromeForIme) {
                            if (isBottomDock) {
                                if (!inSubPage) {
                                    HandsetPageTitleBar(
                                        page = page,
                                        onOpenPhone = { onOpenPhone(null) },
                                        onOpenQueue = {
                                            overlays.queueOrigin = page to shellFocus.miniFocus
                                            queueOpen = true
                                        },
                                        showQueue = queue.isNotEmpty(),
                                        partyMode = partyMode,
                                        connectedCount = phoneSessions.remoteConnectedCount,
                                    )
                                }
                            } else if (recordPage) {
                                DetailFloatingTopBar(
                                    onBack = ::leaveBrowse,
                                    showNowPlaying = queue.isNotEmpty(),
                                    onOpenPlayer = {
                                        overlays.playerOrigin = page to BrowseDetailTopBarState.nowPlayingFocus.requester
                                        playerOpen = true
                                    },
                                    showBackOnTv = true,
                                    backFocus = shellFocus.activeTabFocus(page),
                                    downFocus = shellFocus.detailHeaderFocus.requester.takeIf { shellFocus.detailHeaderFocus.attached },
                                )
                                Spacer(Modifier.height(if (shortShell) 2.dp else 12.dp))
                            } else {
                                ShellTopNavBar(
                                    shellFocus = shellFocus,
                                    overlays = overlays,
                                    libraryActiveFeed = libraryActiveFeed,
                                    pluginActiveFeed = pluginActiveFeed,
                                    selectedList = selectedList,
                                    searchSuggestionsVisible = searchSuggestionsVisible,
                                    restoreHomeOnDown = restoreHomeOnDown,
                                    shortShell = shortShell,
                                    shellPlaying = shellPlaying,
                                    pageScope = pageScope,
                                    entryFocus = entryFocus,
                                    onEnterPage = onEnterPage,
                                    onOpenPhone = { onOpenPhone(it) },
                                    onResetDiscoveryRoot = onResetDiscoveryRoot,
                                    onClearAppearanceOrigin = onClearAppearanceOrigin,
                                )
                                Spacer(
                                    Modifier.height(
                                        when {
                                            shortShell -> 6.dp
                                            prismViewport.windowWidth < 440.dp -> 10.dp
                                            else -> 12.dp
                                        },
                                    ),
                                )
                            }
                            if (errorMessage != null) {
                                Text(
                                    errorMessage,
                                    fontSize = 12.sp,
                                    color = c.danger,
                                    modifier = Modifier.padding(bottom = 8.dp),
                                    maxLines = 2,
                                )
                            }
                        }
                        CompositionLocalProvider(LocalMiniPlayerClearance provides 12.dp) {
                            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                                pageContent()
                            }
                        }
                        if (!isBottomDock && showMiniBar) {
                            ShellMiniPlayerBar(
                                song = queue.getOrNull(queueIndex),
                                playing = shellPlaying,
                                statusText = miniStatusText,
                                statusIsError = playbackPhase == PlaybackPhase.Failed,
                                progress = {
                                    val total = timelineDurationMs
                                    if (total > 0L) (positionMs.toFloat() / total).coerceIn(0f, 1f) else 0f
                                },
                                lyrics = visibleLyrics,
                                lyricPosition = { positionMs - lyricCalibrationMs },
                                showLyric = showMiniLyrics,
                                shellFocus = shellFocus,
                                hasSearchResults = hasSearchResults,
                                searchSuggestionsVisible = searchSuggestionsVisible,
                                libraryActiveFeed = libraryActiveFeed,
                                pluginActiveFeed = pluginActiveFeed,
                                selectedList = selectedList,
                                pageScope = pageScope,
                                entryFocus = entryFocus,
                                onOpenPlayer = {
                                    overlays.playerOrigin = page to shellFocus.miniFocus
                                    playerMenuRestoreRow = null
                                    playerOpen = true
                                },
                                onPrevious = { step(-1) },
                                onTogglePlay = { togglePlayback() },
                                onNext = { step(1) },
                                onOpenQueue = {
                                    overlays.queueOrigin = page to shellFocus.miniFocus
                                    queueOpen = true
                                },
                            )
                        }
                    }
                    if (isBottomDock && !hideMiniForIme && !playerOpen && activeMv == null) {
                        if (showMiniBar) {
                            val miniSong = queue.getOrNull(queueIndex)
                            val miniTier = playingQuality.ifBlank { tierFor(miniSong) }
                            val miniQualityBadge = if (miniSong != null && miniSong.pluginId != "local") {
                                audioQualityLabel(miniTier)
                            } else {
                                ""
                            }
                            val currentNavRequester = shellFocus.navTabs.firstOrNull { it.first == page }?.second
                            HandsetDockedMiniPlayer(
                                song = miniSong,
                                playing = shellPlaying,
                                qualityBadge = miniQualityBadge,
                                playbackMessage = miniStatusText,
                                positionMs = { positionMs },
                                durationMs = { timelineDurationMs },
                                lyrics = visibleLyrics,
                                lyricPosition = { positionMs - lyricCalibrationMs },
                                showLyric = showMiniLyrics,
                                openFocus = shellFocus.miniFocus,
                                openAnchor = shellFocus.miniAnchor,
                                navRequester = currentNavRequester,
                                onOpen = {
                                    if (miniSong == null) {
                                        onEnterPage("search")
                                    } else {
                                        overlays.playerOrigin = page to shellFocus.miniFocus
                                        playerMenuRestoreRow = null
                                        playerOpen = true
                                    }
                                },
                                onTogglePlay = { togglePlayback() },
                                onOpenQueue = {
                                    overlays.queueOrigin = page to shellFocus.miniFocus
                                    queueOpen = true
                                },
                                onPrevious = { step(-1) },
                                onNext = { step(1) },
                            )
                        }
                        HandsetBottomNavBar(
                            currentPage = page,
                            navTabs = shellFocus.navTabs,
                            miniFocus = if (showMiniBar) shellFocus.miniFocus else null,
                            onSelectPage = onEnterPage,
                        )
                    }
                }
            }
        }
    }
}

private class ShellNavPreviewController {
    var navBarFocused: Boolean = false
    var pendingTab: String? = null
    var previewJob: Job? = null

    fun clear() {
        previewJob?.cancel()
        previewJob = null
        pendingTab = null
    }
}

/**
 * Room 06.3 `.nav` top bar:
 * - Left: `PrismAura` serif brand mark (`windowWidth >= 680.dp`)
 * - Middle: flat underline tabs (`首页 / 搜索 / 我的 / 发现 / 设置`) with `2.dp` `c.accent` bottom bar
 * - Right (`.shortcuts`): compact transport icons on `short` height with non-empty queue (`打开播放页` /
 *   `播放或暂停` / `下一首`), `手机遥控` / `聚会点歌`, and wide-screen clock.
 */
@Composable
private fun MainActivity.ShellTopNavBar(
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    libraryActiveFeed: AccountFeedRoute?,
    pluginActiveFeed: AccountFeedRoute?,
    selectedList: String,
    searchSuggestionsVisible: Boolean,
    restoreHomeOnDown: Boolean,
    shortShell: Boolean,
    shellPlaying: Boolean,
    pageScope: CoroutineScope,
    entryFocus: (String) -> FocusAnchor?,
    onEnterPage: (String) -> Unit,
    onOpenPhone: (FocusRequester) -> Unit,
    onResetDiscoveryRoot: () -> Unit,
    onClearAppearanceOrigin: () -> Unit,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val deviceProfile = LocalDeviceProfile.current
    val inputMode = LocalInputModeManager.current
    val navScope = rememberCoroutineScope()
    val controller = remember { ShellNavPreviewController() }
    val tabScrollState = rememberScrollState()

    val showBrand = viewport.windowWidth >= 680.dp
    val showClock = viewport.windowWidth >= 820.dp
    val showRemotePill = !deviceProfile.isHandset || partyMode
    val showRemoteLabel = viewport.windowWidth >= 820.dp
    val showShortTransport = shortShell && queue.isNotEmpty() && page != "home"
    val compactNav = viewport.windowWidth < 680.dp || shortShell
    val ultraCompactNav = viewport.windowWidth < 380.dp || (compactNav && viewport.fontScale > 1.15f)

    val shortOpenFocus = remember { FocusRequester() }
    val shortPlayFocus = remember { FocusRequester() }
    val shortNextFocus = remember { FocusRequester() }
    val remoteFocus = remember { FocusRequester() }

    var focusedTab by remember { mutableStateOf<String?>(null) }
    var focusedUtility by remember { mutableStateOf<String?>(null) }
    var previewHoldTab by remember { mutableStateOf<String?>(null) }

    val activeTab = focusedTab ?: previewHoldTab ?: page
    val utilityOrder = remember(showShortTransport, showRemotePill) {
        buildList {
            if (showShortTransport) {
                add("short-open" to shortOpenFocus)
                add("short-play" to shortPlayFocus)
                add("short-next" to shortNextFocus)
            }
            if (showRemotePill) {
                add("remote" to remoteFocus)
            }
        }
    }

    fun clearPreview() {
        controller.clear()
        if (previewHoldTab != null) previewHoldTab = null
    }

    fun previewPage(target: String) {
        shellFocus.pageFocusJob?.cancel()
        shellFocus.backToHomeTab = false
        shellFocus.clearFocusHandoff()
        shellFocus.navPreviewPage = target
        if (page != target) {
            overlays.returnFromPlayerSearch = null
            if (target != "plugins") onClearAppearanceOrigin()
            playerMenuRestoreRow = null
            if (target == "discover") onResetDiscoveryRoot()
            if (target == "library") {
                libraryViewModel.state.value.openingPlaylist?.let(libraryViewModel::finishPlaylistOpen)
            }
        }
        page = target
    }

    fun commitPage(target: String) {
        clearPreview()
        if (controller.navBarFocused && focusedTab != null && focusedTab != target) {
            shellFocus.navTabs.firstOrNull { it.first == target }?.second?.let {
                runCatching { it.requestFocus() }
            }
        }
        onEnterPage(target)
    }

    fun reenterBody() {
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
                browseItem != null || discoverySession.chartSelection != null -> shellFocus.detailFocusMemory.value?.first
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
            return
        }
        if (entryFocus(page)?.requestIfAttached() == true) {
            return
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
                    else -> if (shellFocus.activeDiscoverList.firstVisibleItemIndex > 0) {
                        runCatching { shellFocus.activeDiscoverList.scrollToItem(0) }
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
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { state ->
                controller.navBarFocused = state.hasFocus
                if (!state.hasFocus) clearPreview()
                if (state.hasFocus && !shellFocus.navFocused) shellFocus.pageFocusJob?.cancel()
                shellFocus.navFocused = state.hasFocus
                if (!state.hasFocus) shellFocus.navPreviewPage = null
            }
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                if (event.key == Key.DirectionDown) {
                    inputMode.requestKeyboardModeIfRemote(deviceProfile)
                    if (focusedUtility == null) {
                        val targetTab = controller.pendingTab ?: previewHoldTab ?: focusedTab?.takeIf { it != page }
                        if (targetTab != null) {
                            commitPage(targetTab)
                            return@onPreviewKeyEvent true
                        }
                        if (focusedTab == "home" && restoreHomeOnDown) {
                            commitPage("home")
                            return@onPreviewKeyEvent true
                        }
                        if (focusedTab == page) {
                            reenterBody()
                            return@onPreviewKeyEvent true
                        }
                    } else {
                        val pending = controller.pendingTab ?: previewHoldTab
                        if (pending != null && pending != page) previewPage(pending)
                        clearPreview()
                        if (entryFocus(page)?.attached != true) {
                            reenterBody()
                            return@onPreviewKeyEvent true
                        }
                    }
                }
                val stepDir = when (event.key) {
                    Key.DirectionLeft -> -1
                    Key.DirectionRight -> 1
                    else -> return@onPreviewKeyEvent false
                }
                inputMode.requestKeyboardModeIfRemote(deviceProfile)
                val utilIdx = utilityOrder.indexOfFirst { it.first == focusedUtility }
                if (utilIdx >= 0) {
                    val nextUtil = utilityOrder.getOrNull(utilIdx + stepDir)
                    if (nextUtil != null) {
                        runCatching { nextUtil.second.requestFocus() }
                    } else if (stepDir < 0) {
                        shellFocus.pageFocusJob?.cancel()
                        val returnTab = previewHoldTab ?: page
                        shellFocus.navTabs.firstOrNull { it.first == returnTab }?.second?.let {
                            runCatching { it.requestFocus() }
                        }
                    }
                    return@onPreviewKeyEvent true
                }
                val tabIdx = shellFocus.navTabs.indexOfFirst { it.first == (focusedTab ?: page) }
                val nextTab = shellFocus.navTabs.getOrNull(tabIdx + stepDir)
                if (nextTab == null) {
                    if (stepDir > 0 && tabIdx == shellFocus.navTabs.lastIndex && utilityOrder.isNotEmpty()) {
                        shellFocus.pageFocusJob?.cancel()
                        val pending = controller.pendingTab
                        if (pending != null && pending != page) previewHoldTab = pending
                        runCatching { utilityOrder.first().second.requestFocus() }
                    }
                    return@onPreviewKeyEvent tabIdx >= 0
                }
                shellFocus.pageFocusJob?.cancel()
                clearPreview()
                if (runCatching { nextTab.second.requestFocus() }.getOrDefault(false)) {
                    if (nextTab.first != page) {
                        controller.pendingTab = nextTab.first
                        controller.previewJob = navScope.launch {
                            delay(ROOM_NAV_PREVIEW_QUIET_MS)
                            if (controller.navBarFocused &&
                                (focusedTab == nextTab.first || (focusedUtility != null && previewHoldTab == nextTab.first))
                            ) {
                                previewPage(nextTab.first)
                            }
                            if (controller.pendingTab == nextTab.first) controller.pendingTab = null
                            if (previewHoldTab == nextTab.first) previewHoldTab = null
                        }
                    } else {
                        previewPage(nextTab.first)
                    }
                }
                true
            }
            .focusGroup(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showBrand) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                PrismBrandMark(Modifier.size(if (shortShell) 18.dp else 20.dp))
                Text(
                    text = "PrismAura",
                    color = c.foreground.copy(alpha = 0.86f),
                    fontFamily = PrismDisplayFont,
                    fontSize = if (shortShell) 16.sp else 18.5.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = (-0.3).sp,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.width(if (shortShell) 18.dp else 28.dp))
        }

        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(tabScrollState),
            horizontalArrangement = Arrangement.spacedBy(
                when {
                    ultraCompactNav -> 2.dp
                    compactNav -> 4.dp
                    else -> 12.dp
                },
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            shellFocus.navTabs.forEach { (tab, requester) ->
                val isSelected = page == tab
                val isPreviewed = activeTab == tab
                ShellTopNavTab(
                    label = ShellNavLabels[tab] ?: tab,
                    selected = isSelected,
                    previewed = isPreviewed,
                    compact = compactNav,
                    ultraCompact = ultraCompactNav,
                    onClick = { commitPage(tab) },
                    modifier = Modifier
                        .focusRequester(requester)
                        .onFocusChanged {
                            if (it.isFocused) focusedTab = tab
                            else if (focusedTab == tab) focusedTab = null
                        }
                        .focusProperties {
                            entryFocus(page)?.takeIf { it.attached }?.let { down = it.requester }
                        },
                )
            }
        }

        if (utilityOrder.isNotEmpty() || showClock) {
            Spacer(Modifier.width(if (compactNav) 6.dp else 12.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (shortShell) 4.dp else 8.dp),
            ) {
                if (showShortTransport) {
                    val downAnchor = entryFocus(page)?.takeIf { it.attached }?.requester
                    ShellTopIconButton(
                        icon = "album",
                        description = "打开播放页",
                        onClick = {
                            overlays.playerOrigin = page to shortOpenFocus
                            playerMenuRestoreRow = null
                            playerOpen = true
                        },
                        modifier = Modifier
                            .focusRequester(shortOpenFocus)
                            .onFocusChanged {
                                if (it.isFocused) focusedUtility = "short-open"
                                else if (focusedUtility == "short-open") focusedUtility = null
                            }
                            .focusProperties { if (downAnchor != null) down = downAnchor },
                    )
                    ShellTopIconButton(
                        icon = if (shellPlaying) "pause" else "play",
                        description = if (shellPlaying) "暂停" else "播放",
                        onClick = { togglePlayback() },
                        modifier = Modifier
                            .focusRequester(shortPlayFocus)
                            .onFocusChanged {
                                if (it.isFocused) focusedUtility = "short-play"
                                else if (focusedUtility == "short-play") focusedUtility = null
                            }
                            .focusProperties { if (downAnchor != null) down = downAnchor },
                    )
                    ShellTopIconButton(
                        icon = "next",
                        description = "下一首",
                        onClick = { step(1) },
                        modifier = Modifier
                            .focusRequester(shortNextFocus)
                            .onFocusChanged {
                                if (it.isFocused) focusedUtility = "short-next"
                                else if (focusedUtility == "short-next") focusedUtility = null
                            }
                            .focusProperties { if (downAnchor != null) down = downAnchor },
                    )
                }
                if (showRemotePill) {
                    val connectedCount = phoneSessions.remoteConnectedCount
                    val remoteLabel = when {
                        partyMode && connectedCount > 0 -> "聚会点歌 · $connectedCount"
                        partyMode -> "聚会点歌"
                        connectedCount > 0 -> "手机遥控 · $connectedCount"
                        else -> "手机遥控"
                    }
                    ShellTopRemoteButton(
                        icon = if (partyMode) "party" else "remote",
                        label = remoteLabel,
                        showLabel = showRemoteLabel,
                        accent = partyMode || connectedCount > 0,
                        connectedCount = connectedCount,
                        onClick = {
                            val pending = controller.pendingTab ?: previewHoldTab
                            if (pending != null && pending != page) previewPage(pending)
                            clearPreview()
                            onOpenPhone(remoteFocus)
                        },
                        modifier = Modifier
                            .focusRequester(remoteFocus)
                            .onFocusChanged {
                                if (it.isFocused) focusedUtility = "remote"
                                else if (focusedUtility == "remote") focusedUtility = null
                            }
                            .focusProperties {
                                entryFocus(page)?.takeIf { it.attached }?.let { down = it.requester }
                            },
                    )
                }
                if (showClock) {
                    AuraClock(color = c.muted)
                }
            }
        }
    }
}

@Composable
internal fun BoxScope.PrismShellStatusOverlay(
    activity: MainActivity,
    overlays: PrismOverlayState,
) {
    val prismViewport = LocalPrismViewport.current
    val isBottomDock = prismViewport.shellChromeMode == PrismShellChromeMode.HandsetBottomDock
    val shortShell = prismViewport.isShortHeight
    val collapseChromeForIme = shouldCollapseChromeForIme(prismViewport)
    val hideMiniForIme = prismViewport.imeOpen || collapseChromeForIme
    val bottomDockVisible = isBottomDock &&
        !hideMiniForIme &&
        !activity.playerOpen &&
        activity.activeMv == null
    val miniBarVisible = !isBottomDock &&
        activity.page != "home" &&
        activity.page != "plugins" &&
        !shortShell &&
        activity.queue.isNotEmpty() &&
        !hideMiniForIme &&
        !activity.playerOpen &&
        activity.activeMv == null
    StatusOverlay(
        status = { activity.status },
        keepVisible = { !activity.playerOpen && activity.page == "search" && activity.searchBusy },
        token = { activity.statusToken },
        suppressed = {
            activity.statusToken == 0 ||
                (activity.statusToken == activity.playbackFailureToken &&
                    (activity.playerOpen || (activity.page == "home" && activity.queue.isNotEmpty()))) ||
                (activity.playerOpen && activity.playbackPhase == PlaybackPhase.WaitingForNetwork &&
                    activity.status == PlaybackPhase.WaitingForNetwork.message) ||
                activity.playerScreenOff || overlays.contentMenuOpen ||
                (!activity.playerOpen && (
                    activity.status.startsWith("找到 ") ||
                        activity.status.startsWith("已查询 ") ||
                        activity.status.startsWith("正在搜索")
                    ))
        },
        endPadding = when {
            activity.queueOpen && prismViewport.canDockSideSheet -> 484.dp
            isBottomDock -> 16.dp
            else -> 32.dp
        },
        bottomPadding = when {
            activity.playerOpen -> 136.dp
            bottomDockVisible -> 136.dp
            miniBarVisible -> 92.dp
            else -> 26.dp
        },
    )
}

@OptIn(coil.annotation.ExperimentalCoilApi::class)
internal fun MainActivity.clearPrismShellCache(
    clearingCache: Boolean,
    chartSource: Plugin?,
    onClearingChanged: (Boolean) -> Unit,
) {
    if (clearingCache) return
    lifecycleScope.launch {
        onClearingChanged(true)
        try {
            withContext(Dispatchers.IO) {
                val images = imageLoader.diskCache
                val preserved = setOfNotNull(
                    images?.directory?.toFile(),
                    File(cacheDir, "app-updates"),
                )
                cacheDir.listFiles()?.forEach { entry ->
                    if (entry !in preserved) entry.deleteRecursively()
                }
                images?.clear()
            }
            getSharedPreferences("discovery", Context.MODE_PRIVATE).edit().clear().apply()
            imageLoader.memoryCache?.clear()
            clearHomeBackdropAnalysis()
            clearAmbienceCache()
            prefetchedArtKey = ""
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
            onClearingChanged(false)
        }
    }
}

internal fun MainActivity.searchSubjectFromShell(
    overlays: PrismOverlayState,
    name: String,
    kind: String,
    song: Song? = null,
    playerMenuRow: String? = null,
) {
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
    val active = plugins.state.value.plugins.filter { it.enabled }
    val scoped = active.filter { searchSources.isEmpty() || it.id in searchSources }
    // Resolve before submitting so the search page and the plugin request agree on the type.
    searchType = when {
        scoped.any { it.supportsSearchType(kind) } -> kind
        active.any { it.supportsSearchType(kind) } -> {
            searchSources = emptySet()
            kind
        }
        else -> searchTypeChoices(scoped).firstOrNull()?.first ?: "music"
    }
    val query = if (kind == "album" && song != null && song.artist.isNotBlank() && song.artist != "未知歌手") {
        "${song.artist} $name"
    } else {
        name
    }
    searchViewModel.editDraft(query)
    page = "search"
    if (!busy || searchSession.isRunning) search(query, navigating = true)
}

internal fun MainActivity.openSubjectFromShell(
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    song: Song,
    kind: String,
    originFocus: String = "",
    menu: Boolean = false,
    playerMenuRow: String? = null,
) {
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
        searchSubjectFromShell(overlays, name, kind, song, playerMenuRow)
        return
    }
    fun acceptSubject(item: JSONObject) {
        if (menu) {
            overlays.menuReturnFocus = shellFocus.detailFocus(originFocus)
            overlays.subjectMenu = SavedSubject(plugin.id, kind, item, plugin.displayName)
        } else {
            openBrowse(plugin, item, kind, originFocus, playerMenuRow)
        }
    }
    val directId = (if (kind == "artist") song.artistId else song.displayData.optString("albumId")).trim()
    if (directId.isNotBlank()) {
        val baseSubject = JSONObject()
            .put("id", directId)
            .put("title", name)
            .put("name", name)
            .put("artist", song.artist)
        val subject = if (kind == "artist") {
            val directArtistArt = song.artistArtwork.trim()
            if (directArtistArt.isNotEmpty()) {
                baseSubject.put("avatar", directArtistArt).put("artwork", directArtistArt)
            }
            val enriched = artistMetadataCache.enrich(
                pluginId = plugin.id,
                item = baseSubject,
                savedSubjects = library.state.value.subjects,
                recentArtists = recentArtists,
                isValidDescription = { tv.prism.ui.discovery.sanitizeSubjectDescription(it).isNotEmpty() },
            )
            val hasRealPortrait = enriched.optString("avatar").isNotBlank() ||
                enriched.optString("artwork").isNotBlank() ||
                enriched.optString("coverImg").isNotBlank()
            if (!hasRealPortrait && song.artwork.isNotBlank()) {
                JSONObject(enriched.toString()).put("artwork", song.artwork)
            } else {
                enriched
            }
        } else {
            baseSubject.put("artwork", song.artwork)
        }
        status = ""
        acceptSubject(subject)
        return
    }
    if (!supportsSubjectSearch(plugin, kind)) {
        searchSubjectFromShell(overlays, name, kind, song, playerMenuRow)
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
            val best = tv.prism.catalog.Discovery.selectMatchingSubjectCandidate(
                kind = kind,
                wantedName = name,
                songArtist = song.artist,
                candidates = candidates,
                titleOf = ::subjectTitle,
                normalize = ::normalizedName,
            )
            if (best == null) {
                status = "没有找到「$name」的$label，已改为搜索"
                searchSubjectFromShell(overlays, name, kind, song, playerMenuRow)
            } else {
                status = ""
                acceptSubject(best)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (originPage != page || originPlayer != playerOpen || originItem !== browseItem) return@launch
            status = "打开$label 失败：${e.message ?: "未知错误"}，已改为搜索"
            searchSubjectFromShell(overlays, name, kind, song, playerMenuRow)
        } finally {
            if (currentCoroutineContext().isActive) overlays.resolvingSubject = ""
        }
    }
}

internal fun MainActivity.runLibraryBatchFromShell(
    overlays: PrismOverlayState,
    selectedList: String,
    showingPlaylists: Boolean,
    selectedPlaylist: MusicPlaylist?,
    onExitLibraryManage: () -> Unit,
) {
    val keys = libraryViewModel.state.value.selected
    if (keys.isEmpty()) {
        status = "请先选中要处理的条目"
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
            onExitLibraryManage()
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
