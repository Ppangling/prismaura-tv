package tv.prism.ui.library

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import tv.prism.sources.AccountFeedEntryEligibility
import tv.prism.sources.AccountFeedType
import tv.prism.sources.AccountPlaylistItem
import tv.prism.sources.AccountStatus
import tv.prism.sources.Plugin
import tv.prism.sources.PluginAccountInfo
import tv.prism.sources.Plugins
import tv.prism.sources.accountFeedEligibility
import tv.prism.sources.accountFeedSessionRevision
import tv.prism.sources.accountFeedStateVersion
import tv.prism.sources.cachedAccountFeed
import tv.prism.sources.clearAccountFeeds
import tv.prism.sources.fetchAccountFeed
import tv.prism.sources.fetchAccountInfo
import tv.prism.sources.markAccountFeedSessionConfirmed
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.LocalShellTabActive
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.search.SearchPageFooter
import tv.prism.ui.search.SearchPlaceholder
import tv.prism.ui.settings.PluginLoginQr
import tv.prism.ui.widgets.ChoicePopup
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalMiniPlayerClearance
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PlatformIcon
import tv.prism.ui.widgets.downTo
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.isValidArtworkUrl
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberVerticalFocusSearch
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.revealTopOnFocus
import tv.prism.ui.widgets.uniqueComposeKeys
import tv.prism.ui.widgets.upTo
import tv.prism.ui.widgets.viewportScrollFade

internal fun libraryCloudCardFocusKey(pluginId: String, type: AccountFeedType): String =
    "library-cloud-card:$pluginId:${type.wireValue}"

internal fun libraryCloudSheetFocusKey(pluginId: String, item: AccountPlaylistItem): String =
    "library-cloud-sheet:$pluginId:${item.id.ifBlank { item.dedupKey }}"

internal fun libraryCloudPlaylistRowOffset(plugin: Plugin): Int {
    val hasRec = plugin.capabilities.dailyRecommend || plugin.capabilities.personalRadar
    return (if (hasRec) 1 else 0) + 1
}

private sealed interface CloudSourcePickerOption {
    data class Source(val plugin: Plugin) : CloudSourcePickerOption
    data object ManageAccounts : CloudSourcePickerOption
}

/**
 * Room-06.3 "我的 → 云端" unified multi-source panel rendered inside [LibraryPage]:
 *
 * - `.cloudTop`: active source switcher showing every enabled cloud-capable source with live
 *   status (`已登录 / 未登录 / 登录已过期`) plus a bottom `管理云端账号` shortcut, and right refresh button.
 * - Unauthenticated / expired sources render an in-place login gate (`去登录` / `重新登录`)
 *   that opens [PluginLoginQr] inline when supported and returns directly to this source's content.
 * - Logged-in sources render capability-driven `每日推荐`, `私人雷达`, and `账号歌单` without
 *   interrupting playback, mutating queue, or affecting other sources.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ColumnScope.LibraryCloudPanel(
    readyPlugins: List<Plugin>,
    selectedPlugin: Plugin,
    accountInfos: Map<String, PluginAccountInfo>,
    plugins: Plugins,
    refreshNonce: Int,
    listState: LazyListState,
    entryFocus: FocusAnchor,
    tabFocus: FocusAnchor,
    miniFocus: FocusRequester,
    detailFocus: (String) -> FocusRequester,
    onFocused: (FocusRequester) -> Unit,
    onFocusRow: (FocusRequester, Int) -> Unit,
    onSelectSource: (String) -> Unit,
    onOpenFeed: (Plugin, AccountFeedType, String) -> Unit,
    onOpenPlaylist: (Plugin, AccountPlaylistItem, String) -> Unit,
    onPlaylistMenu: (Plugin, AccountPlaylistItem, FocusRequester) -> Unit,
    onOpenSourceConfig: (Plugin) -> Unit,
    canAutoFocus: () -> Boolean = { true },
    playerOpen: Boolean = false,
    gridColumns: Int = 6,
    onRefresh: (() -> Unit)? = null,
    leftRailFocus: FocusAnchor? = null,
    navFocus: FocusRequester? = null,
    categoryTrigger: (@Composable (Modifier) -> Unit)? = null,
    categoryTriggerFocus: FocusAnchor? = null,
    allPlugins: List<Plugin> = readyPlugins,
    onManageCloudAccounts: (() -> Unit)? = null,
    topBarAnchor: FocusAnchor? = null,
) {
    Box(Modifier.weight(1f).fillMaxWidth()) {
        val viewport = LocalPrismViewport.current
        val compact = viewport.isCompactWidth
        val shortHeight = viewport.isShortHeight
        val cols = if (compact) 2 else gridColumns.coerceAtLeast(1)
        val currentCols by rememberUpdatedState(cols)
        Column(Modifier.fillMaxSize()) {
            val c = LocalPrismColors.current
            val context = LocalContext.current
            val deviceProfile = LocalDeviceProfile.current
            val view = LocalView.current
            val inTouchMode = rememberInTouchMode()
            val latestInTouchMode by rememberUpdatedState(inTouchMode)
            val windowInfo = LocalWindowInfo.current
            val windowFocused = windowInfo.isWindowFocused
            val tabActive = LocalShellTabActive.current
            val latestTabActive by rememberUpdatedState(tabActive)
            val inputMode = LocalInputModeManager.current
            fun shouldAutoFocus(): Boolean = latestTabActive && canAutoFocus() && !latestInTouchMode
            val scope = rememberCoroutineScope()
            val navScope = rememberCoroutineScope()
            val accountFeedVersion by plugins.accountFeedStateVersion().collectAsState()
            val latestSelectedPluginId by rememberUpdatedState(selectedPlugin.id)

            val readyPluginIds = remember(readyPlugins) { readyPlugins.mapTo(HashSet()) { it.id } }
            val availablePlugins = remember(allPlugins, readyPlugins, selectedPlugin) {
                val byId = LinkedHashMap<String, Plugin>()
                allPlugins.forEach { if (it.enabled) byId[it.id] = it }
                readyPlugins.forEach { if (it.enabled && it.id !in byId) byId[it.id] = it }
                if (selectedPlugin.id !in byId) byId[selectedPlugin.id] = selectedPlugin
                byId.values.toList()
            }
            val selectedInfo = accountInfos[selectedPlugin.id]
            val selectedExpired = selectedInfo?.status == AccountStatus.EXPIRED
            val selectedLoggedIn = remember(selectedPlugin, selectedInfo, readyPluginIds, accountFeedVersion) {
                when {
                    selectedPlugin.id in readyPluginIds -> true
                    selectedPlugin.capabilities.has("accountInfo") && selectedInfo?.status == AccountStatus.AUTHENTICATED -> true
                    selectedPlugin.capabilities.has("accountInfo") &&
                        (selectedInfo?.status == AccountStatus.EXPIRED || selectedInfo?.status == AccountStatus.UNAUTHENTICATED) -> false
                    selectedPlugin.capabilities.hasAccountFeeds ->
                        plugins.accountFeedEligibility(selectedPlugin, selectedInfo) == AccountFeedEntryEligibility.READY
                    else -> false
                }
            }
            val selectedCanLoginQr = selectedPlugin.metadata.optBoolean("loginQr")

            val canOpenSourcePicker = availablePlugins.size >= 2 || onManageCloudAccounts != null
            val selectedPluginIndex = remember(availablePlugins, selectedPlugin.id) {
                availablePlugins.indexOfFirst { it.id == selectedPlugin.id }.coerceAtLeast(0)
            }
            val hasDaily = selectedPlugin.capabilities.dailyRecommend
            val hasRadar = selectedPlugin.capabilities.personalRadar
            val hasRecCards = hasDaily || hasRadar
            val recCardCount = (if (hasDaily) 1 else 0) + (if (hasRadar) 1 else 0)
            val hasUserPlaylists = selectedPlugin.capabilities.userPlaylists
            val playlistRowOffset = libraryCloudPlaylistRowOffset(selectedPlugin)

            val sourceSwitchFocus = remember { FocusAnchor() }
            val refreshFocus = remember { FocusAnchor() }
            val loginActionFocus = remember(selectedPlugin.id) { FocusAnchor() }
            val firstRecFocus = remember(selectedPlugin.id) { FocusAnchor() }
            val lastRecFocus = remember(selectedPlugin.id) { FocusAnchor() }
            val firstPlaylistFocus = remember(selectedPlugin.id) { FocusAnchor() }
            val playlistRetryFocus = remember(selectedPlugin.id) { FocusAnchor() }
            val moreFocus = remember(selectedPlugin.id) { FocusAnchor() }

            var sourcePickerOpen by remember { mutableStateOf(false) }
            var sourcePickerAnchor by remember { mutableStateOf(Rect.Zero) }
            var pendingSourceReturnFocus by remember { mutableStateOf(false) }
            var qrLoginPlugin by remember { mutableStateOf<Plugin?>(null) }
            var pendingPostLoginFocus by remember { mutableStateOf(false) }

            LaunchedEffect(sourcePickerOpen, windowFocused, pendingSourceReturnFocus, tabActive) {
                if (!tabActive) return@LaunchedEffect
                if (!sourcePickerOpen && pendingSourceReturnFocus && windowFocused) {
                    pendingSourceReturnFocus = false
                    if (!shouldAutoFocus() || playerOpen) return@LaunchedEffect
                    repeat(4) {
                        withFrameNanos {}
                        if (!latestTabActive || !windowInfo.isWindowFocused || !shouldAutoFocus() || playerOpen) return@LaunchedEffect
                        inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                        if (sourceSwitchFocus.requestIfAttached() || entryFocus.requestIfAttached() || refreshFocus.requestIfAttached()) {
                            return@LaunchedEffect
                        }
                    }
                }
            }

            LaunchedEffect(qrLoginPlugin, windowFocused, pendingPostLoginFocus, selectedLoggedIn, tabActive) {
                if (!tabActive) return@LaunchedEffect
                if (qrLoginPlugin == null && pendingPostLoginFocus && windowFocused) {
                    pendingPostLoginFocus = false
                    if (!shouldAutoFocus() || playerOpen) return@LaunchedEffect
                    repeat(6) {
                        withFrameNanos {}
                        if (!latestTabActive || !windowInfo.isWindowFocused || !shouldAutoFocus() || playerOpen) return@LaunchedEffect
                        inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                        val restored = entryFocus.requestIfAttached() ||
                            firstRecFocus.requestIfAttached() ||
                            firstPlaylistFocus.requestIfAttached() ||
                            loginActionFocus.requestIfAttached() ||
                            (canOpenSourcePicker && sourceSwitchFocus.requestIfAttached()) ||
                            refreshFocus.requestIfAttached()
                        if (restored) return@LaunchedEffect
                    }
                }
            }

            var wasSelectedLoggedIn by remember(selectedPlugin.id) { mutableStateOf(selectedLoggedIn) }
            var pendingLoggedInRecovery by remember(selectedPlugin.id) { mutableStateOf(false) }
            LaunchedEffect(selectedPlugin.id, selectedLoggedIn) {
                if (!wasSelectedLoggedIn && selectedLoggedIn) pendingLoggedInRecovery = true
                wasSelectedLoggedIn = selectedLoggedIn
            }
            LaunchedEffect(selectedPlugin.id, selectedLoggedIn, pendingLoggedInRecovery, windowFocused, tabActive, playerOpen) {
                if (!pendingLoggedInRecovery || !selectedLoggedIn || !tabActive || !windowFocused || playerOpen) return@LaunchedEffect
                if (!shouldAutoFocus()) { pendingLoggedInRecovery = false; return@LaunchedEffect }
                repeat(8) {
                    withFrameNanos {}
                    if (!latestTabActive || !windowInfo.isWindowFocused || playerOpen || !selectedLoggedIn) return@LaunchedEffect
                    if (!shouldAutoFocus()) { pendingLoggedInRecovery = false; return@LaunchedEffect }
                    inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                    val recovered = entryFocus.requestIfAttached() ||
                        firstRecFocus.requestIfAttached() ||
                        firstPlaylistFocus.requestIfAttached() ||
                        (canOpenSourcePicker && sourceSwitchFocus.requestIfAttached()) ||
                        refreshFocus.requestIfAttached()
                    if (recovered) { pendingLoggedInRecovery = false; return@LaunchedEffect }
                }
                pendingLoggedInRecovery = false
            }

            var pageData by remember(selectedPlugin.id, selectedLoggedIn, hasUserPlaylists) {
                mutableStateOf(
                    if (selectedLoggedIn && hasUserPlaylists) {
                        plugins.cachedAccountFeed(selectedPlugin, AccountFeedType.USER_PLAYLISTS)
                    } else null
                )
            }
            var loading by remember(selectedPlugin.id, selectedLoggedIn, hasUserPlaylists) {
                mutableStateOf(selectedLoggedIn && hasUserPlaylists && pageData == null)
            }
            var loadingMore by remember(selectedPlugin.id, selectedLoggedIn, hasUserPlaylists) { mutableStateOf(false) }
            var error by remember(selectedPlugin.id, selectedLoggedIn, hasUserPlaylists) { mutableStateOf("") }
            var appendError by remember(selectedPlugin.id, selectedLoggedIn, hasUserPlaylists) { mutableStateOf("") }
            var requestToken by remember(selectedPlugin.id) { mutableIntStateOf(0) }
            var fetchJob by remember(selectedPlugin.id) { mutableStateOf<Job?>(null) }
            DisposableEffect(selectedPlugin.id) {
                onDispose {
                    fetchJob?.cancel()
                    navScope.coroutineContext.cancelChildren()
                }
            }

            val playlists = pageData?.playlists.orEmpty()
            val hasMore = pageData?.hasMore == true

            val (rowLayout, focusSearchRow) = rememberVerticalFocusSearch()
            var moreFocused by remember(selectedPlugin.id) { mutableStateOf(false) }
            var appendFromCount by remember(selectedPlugin.id) { mutableIntStateOf(-1) }
            var countAtMoreFocus by remember(selectedPlugin.id) { mutableIntStateOf(-1) }
            var pendingAppendFocusIndex by remember(selectedPlugin.id) { mutableIntStateOf(-1) }
            var pendingRetryFocus by remember(selectedPlugin.id) { mutableStateOf(false) }
            var retryingInPlace by remember(selectedPlugin.id) { mutableStateOf(false) }
            val showMore = hasMore || moreFocused || appendFromCount >= 0 || pendingAppendFocusIndex >= 0 || appendError.isNotBlank()

            fun loadPlaylists(
                append: Boolean,
                forceRefresh: Boolean = false,
                clearOnFailure: Boolean = false,
                inPlace: Boolean = false,
            ) {
                if (!selectedLoggedIn || !hasUserPlaylists) return
                if (append && (loading || loadingMore)) return
                if (inPlace && loading) return
                val targetPlugin = selectedPlugin
                val targetPluginId = targetPlugin.id
                val token = ++requestToken
                val currentPage = pageData
                if (!append) {
                    fetchJob?.cancel()
                    retryingInPlace = inPlace
                    loading = true
                    loadingMore = false
                    if (!inPlace) error = ""
                    appendError = ""
                } else {
                    loadingMore = true
                    appendError = ""
                }
                fetchJob = scope.launch {
                    try {
                        val loaded = plugins.fetchAccountFeed(
                            plugin = targetPlugin,
                            type = AccountFeedType.USER_PLAYLISTS,
                            append = append,
                            forceRefresh = forceRefresh,
                            basePage = if (append) currentPage else null,
                        )
                        if (token != requestToken || targetPluginId != latestSelectedPluginId) return@launch
                        if (append && currentPage != null && loaded.loadedPage < currentPage.loadedPage) {
                            appendError = "列表已过期，请刷新"
                            return@launch
                        }
                        pageData = loaded
                        error = ""
                        appendError = ""
                        retryingInPlace = false
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (token != requestToken || targetPluginId != latestSelectedPluginId) return@launch
                        val msg = e.message?.takeIf { it.isNotBlank() } ?: "加载失败"
                        if (append && playlists.isNotEmpty()) {
                            appendError = msg
                        } else {
                            if (clearOnFailure) pageData = null
                            error = msg
                        }
                    } finally {
                        if (token == requestToken && targetPluginId == latestSelectedPluginId) {
                            loading = false
                            loadingMore = false
                            retryingInPlace = false
                        }
                    }
                }
            }

            fun retryLoadPlaylists() {
                pendingRetryFocus = true
                loadPlaylists(append = false, forceRefresh = true, inPlace = true)
            }

            val sessionRevision = plugins.accountFeedSessionRevision(selectedPlugin)
            var lastAppliedNonce by remember(selectedPlugin.id) { mutableIntStateOf(refreshNonce) }
            var lastSessionRevision by remember(selectedPlugin.id) { mutableStateOf(sessionRevision) }
            LaunchedEffect(selectedPlugin.id, selectedLoggedIn, refreshNonce, sessionRevision, hasUserPlaylists) {
                if (!selectedLoggedIn || !hasUserPlaylists) {
                    fetchJob?.cancel()
                    pageData = null
                    loading = false
                    loadingMore = false
                    error = ""
                    appendError = ""
                    return@LaunchedEffect
                }
                val forcedByNonce = refreshNonce != lastAppliedNonce
                val forcedByRevision = sessionRevision != lastSessionRevision
                lastAppliedNonce = refreshNonce
                lastSessionRevision = sessionRevision
                val forced = forcedByNonce || forcedByRevision
                val cached = if (!forced) plugins.cachedAccountFeed(selectedPlugin, AccountFeedType.USER_PLAYLISTS) else null
                if (cached != null) {
                    pageData = cached
                    loading = false
                    error = ""
                    appendError = ""
                } else {
                    if (!forced) {
                        loading = true
                        delay(180)
                    }
                    loadPlaylists(append = false, forceRefresh = forced, clearOnFailure = forcedByRevision)
                }
            }

            val scrollPositions = remember { mutableStateMapOf<String, Pair<Int, Int>>() }
            var lastPluginId by remember { mutableStateOf(selectedPlugin.id) }
            LaunchedEffect(selectedPlugin.id) {
                if (lastPluginId != selectedPlugin.id) {
                    scrollPositions[lastPluginId] = listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
                    lastPluginId = selectedPlugin.id
                    val saved = scrollPositions[selectedPlugin.id]
                    if (saved != null) {
                        listState.scrollToItem(saved.first, saved.second)
                    } else if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0) {
                        listState.scrollToItem(0, 0)
                    }
                }
            }

            LaunchedEffect(selectedPlugin.id, loading, pendingRetryFocus, windowFocused, tabActive) {
                if (!tabActive || !pendingRetryFocus || loading || !windowFocused) return@LaunchedEffect
                if (!shouldAutoFocus() || playerOpen) {
                    pendingRetryFocus = false
                    return@LaunchedEffect
                }
                repeat(6) {
                    withFrameNanos {}
                    if (!latestTabActive || !windowInfo.isWindowFocused) return@LaunchedEffect
                    if (!shouldAutoFocus() || playerOpen) {
                        pendingRetryFocus = false
                        return@LaunchedEffect
                    }
                    inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                    val restored =
                        if (playlists.isNotEmpty()) firstPlaylistFocus.requestIfAttached() || entryFocus.requestIfAttached()
                        else playlistRetryFocus.requestIfAttached()
                    if (restored) {
                        pendingRetryFocus = false
                        return@LaunchedEffect
                    }
                }
                pendingRetryFocus = false
            }

            var hadPlaylists by remember(selectedPlugin.id) { mutableStateOf(playlists.isNotEmpty()) }
            var lastFocusedWasPlaylist by remember(selectedPlugin.id) { mutableStateOf(false) }
            var needsPlaylistEmptyRecovery by remember(selectedPlugin.id) { mutableStateOf(false) }
            LaunchedEffect(selectedPlugin.id, playlists.isNotEmpty(), loading) {
                if (playlists.isNotEmpty()) {
                    hadPlaylists = true
                    needsPlaylistEmptyRecovery = false
                } else if (hadPlaylists && !loading) {
                    hadPlaylists = false
                    if (lastFocusedWasPlaylist) {
                        needsPlaylistEmptyRecovery = true
                    }
                }
            }
            LaunchedEffect(selectedPlugin.id, needsPlaylistEmptyRecovery, loading, playlists.isEmpty(), windowFocused, playerOpen, tabActive) {
                if (!tabActive || !needsPlaylistEmptyRecovery || loading || playlists.isNotEmpty() || playerOpen || !windowFocused) return@LaunchedEffect
                if (!shouldAutoFocus()) {
                    needsPlaylistEmptyRecovery = false
                    return@LaunchedEffect
                }
                repeat(6) {
                    withFrameNanos {}
                    if (!latestTabActive || !windowInfo.isWindowFocused) return@LaunchedEffect
                    if (!shouldAutoFocus() || playerOpen || playlists.isNotEmpty()) {
                        needsPlaylistEmptyRecovery = false
                        return@LaunchedEffect
                    }
                    inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                    val recovered =
                        playlistRetryFocus.requestIfAttached() ||
                            firstRecFocus.requestIfAttached() ||
                            loginActionFocus.requestIfAttached() ||
                            (canOpenSourcePicker && sourceSwitchFocus.requestIfAttached()) ||
                            refreshFocus.requestIfAttached() ||
                            tabFocus.requestIfAttached()
                    if (recovered) {
                        needsPlaylistEmptyRecovery = false
                        lastFocusedWasPlaylist = false
                        return@LaunchedEffect
                    }
                }
                needsPlaylistEmptyRecovery = false
            }

            suspend fun focusPlaylistAt(rawIndex: Int): Boolean {
                if (playlists.isEmpty()) return playlistRetryFocus.requestIfAttached() || entryFocus.requestIfAttached()
                val idx = rawIndex.coerceIn(0, playlists.lastIndex)
                val rowIdx = playlistRowOffset + idx / currentCols
                val target = detailFocus(libraryCloudSheetFocusKey(selectedPlugin.id, playlists[idx]))
                repeat(4) {
                    if (runCatching { target.requestFocus() }.getOrDefault(false)) return true
                    withFrameNanos {}
                }
                return target.requestAfterScroll { listState.scrollToItem(rowIdx) }
            }

            fun focusLastPlaylist() {
                val last = playlists.lastIndex
                if (last < 0) {
                    if (!firstRecFocus.requestIfAttached() && !refreshFocus.requestIfAttached()) {
                        tabFocus.requestIfAttached()
                    }
                    return
                }
                val target = detailFocus(libraryCloudSheetFocusKey(selectedPlugin.id, playlists[last]))
                if (!focusSearchRow(Key.DirectionUp) { target }) {
                    navScope.launch { focusPlaylistAt(last) }
                }
            }

            LaunchedEffect(appendFromCount, countAtMoreFocus, playlists.size, loadingMore, hasMore, moreFocused, appendError) {
                val baseline =
                    if (appendFromCount >= 0) appendFromCount
                    else if (moreFocused) countAtMoreFocus
                    else -1
                if (baseline >= 0 && playlists.size > baseline) {
                    pendingAppendFocusIndex = baseline
                    appendFromCount = -1
                    countAtMoreFocus = -1
                } else if (!loadingMore && appendError.isNotBlank()) {
                    appendFromCount = -1
                } else if (
                    !loadingMore &&
                        appendError.isBlank() &&
                        ((appendFromCount >= 0 && playlists.size <= appendFromCount) ||
                            (!hasMore && moreFocused && pendingAppendFocusIndex < 0))
                ) {
                    pendingAppendFocusIndex = (playlists.size - 1).coerceAtLeast(0)
                    appendFromCount = -1
                    countAtMoreFocus = -1
                }
            }
            LaunchedEffect(pendingAppendFocusIndex, playerOpen, tabActive) {
                val target = pendingAppendFocusIndex
                if (target < 0 || playerOpen || !tabActive) return@LaunchedEffect
                try {
                    if (shouldAutoFocus()) focusPlaylistAt(target)
                } finally {
                    if (pendingAppendFocusIndex == target) {
                        pendingAppendFocusIndex = -1
                        moreFocused = false
                    }
                }
            }

            val dailyKey = libraryCloudCardFocusKey(selectedPlugin.id, AccountFeedType.DAILY_RECOMMEND)
            val radarKey = libraryCloudCardFocusKey(selectedPlugin.id, AccountFeedType.PERSONAL_RADAR)
            val dailyFocus = detailFocus(dailyKey)
            val radarFocus = detailFocus(radarKey)

            fun recCardForColumn(col: Int): FocusRequester? {
                if (!hasRecCards) return null
                if (hasDaily && !hasRadar) return dailyFocus
                if (!hasDaily && hasRadar) return radarFocus
                val cardIdx = (col * recCardCount / cols).coerceIn(0, recCardCount - 1)
                return if (cardIdx == 0) dailyFocus else radarFocus
            }

            fun stepGridRows(
                index: Int,
                total: Int,
                requester: (Int) -> FocusRequester,
            ): Modifier =
                Modifier.onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    val delta = when (event.key) {
                        Key.DirectionUp -> -1
                        Key.DirectionDown -> 1
                        else -> return@onPreviewKeyEvent false
                    }
                    val nextGridRow = index / cols + delta
                    if (nextGridRow < 0) {
                        val targetRec = recCardForColumn(index % cols)
                        if (hasRecCards && targetRec != null) {
                            if (!runCatching { targetRec.requestFocus() }.getOrDefault(false)) {
                                navScope.coroutineContext.cancelChildren()
                                navScope.launch {
                                    targetRec.requestAfterScroll { listState.scrollToItem(0) } ||
                                        firstRecFocus.requester.requestAfterScroll { listState.scrollToItem(0) }
                                }
                            }
                            return@onPreviewKeyEvent true
                        }
                        return@onPreviewKeyEvent false
                    }
                    if (nextGridRow > (total - 1) / cols) {
                        if (showMore) {
                            val targetListRow = playlistRowOffset + nextGridRow
                            navScope.coroutineContext.cancelChildren()
                            if (!focusSearchRow(Key.DirectionDown) { moreFocus.requester }) {
                                navScope.launch {
                                    moreFocus.requester.requestAfterScroll { listState.scrollToItem(targetListRow) }
                                }
                            }
                            return@onPreviewKeyEvent true
                        }
                        return@onPreviewKeyEvent focusSearchRow(Key.DirectionDown) { miniFocus }
                    }
                    val next = (nextGridRow * cols + index % cols).coerceAtMost(total - 1)
                    val targetListRow = playlistRowOffset + nextGridRow
                    navScope.coroutineContext.cancelChildren()
                    if (!focusSearchRow(event.key) { requester(next) }) {
                        navScope.launch {
                            requester(next).requestAfterScroll { listState.scrollToItem(targetListRow) }
                        }
                    }
                    true
                }

            val moreEdges =
                Modifier.onFocusChanged {
                    moreFocused = it.isFocused
                    if (it.isFocused) {
                        lastFocusedWasPlaylist = true
                        if (countAtMoreFocus < 0) countAtMoreFocus = playlists.size
                    } else {
                        appendFromCount = -1
                        countAtMoreFocus = -1
                    }
                }
                    .onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (event.key) {
                            Key.DirectionUp -> {
                                appendFromCount = -1
                                countAtMoreFocus = -1
                                pendingAppendFocusIndex = -1
                                navScope.coroutineContext.cancelChildren()
                                focusLastPlaylist()
                                true
                            }
                            Key.DirectionDown -> runCatching { miniFocus.requestFocus() }.getOrDefault(false)
                            else -> false
                        }
                    }
                    .focusProperties {
                        left = leftRailFocus?.takeIf { it.attached }?.requester ?: FocusRequester.Cancel
                        down = FocusRequester.Cancel
                    }

            val revealSpec = rememberEdgeBringIntoViewSpec(12.dp)
            val horizontalGap = if (compact) 10.dp else 16.dp
            val verticalGap = when {
                shortHeight -> 12.dp
                compact -> 14.dp
                else -> 18.dp
            }

            // Room 06.3 `.cloudTop`: source selector (all enabled cloud sources + manage shortcut) + refresh icon.
            LibraryCloudTopBar(
                selectedPlugin = selectedPlugin,
                multiSource = canOpenSourcePicker,
                sourceSwitchFocus = sourceSwitchFocus,
                refreshFocus = refreshFocus,
                onOpenSourcePicker = { if (canOpenSourcePicker) sourcePickerOpen = true },
                onRefresh = {
                    if (selectedPlugin.capabilities.has("accountInfo") && selectedPlugin.source.isNotBlank()) {
                        scope.launch {
                            runCatching { plugins.fetchAccountInfo(selectedPlugin, context) }
                        }
                    }
                    if (selectedLoggedIn) {
                        if (onRefresh != null) onRefresh()
                        else loadPlaylists(append = false, forceRefresh = true)
                    } else {
                        onRefresh?.invoke()
                    }
                },
                onSourceAnchorBounds = { sourcePickerAnchor = it },
                onDownFromTopBar = {
                    when {
                        !selectedLoggedIn -> false
                        hasRecCards && !firstRecFocus.attached -> {
                            navScope.coroutineContext.cancelChildren()
                            navScope.launch {
                                firstRecFocus.requester.requestAfterScroll { listState.scrollToItem(0) }
                            }
                            true
                        }
                        !hasRecCards && playlists.isNotEmpty() && !firstPlaylistFocus.attached -> {
                            navScope.coroutineContext.cancelChildren()
                            navScope.launch {
                                firstPlaylistFocus.requester.requestAfterScroll { listState.scrollToItem(0) }
                            }
                            true
                        }
                        else -> false
                    }
                },
                onControlFocused = { requester ->
                    lastFocusedWasPlaylist = false
                    onFocused(requester)
                },
                leftRailFocus = leftRailFocus,
                navFocus = navFocus,
                categoryTrigger = categoryTrigger,
                categoryTriggerFocus = categoryTriggerFocus,
                downFallbackTargets = listOf(loginActionFocus, firstRecFocus, firstPlaylistFocus, playlistRetryFocus, entryFocus, moreFocus),
                statusBadge = when {
                    selectedExpired -> "登录已过期"
                    !selectedLoggedIn -> "未登录"
                    else -> ""
                },
                statusError = selectedExpired,
                topBarAnchor = topBarAnchor,
            )

            val topBarUpModifier = Modifier.focusProperties {
                when {
                    canOpenSourcePicker && sourceSwitchFocus.attached -> up = sourceSwitchFocus.requester
                    refreshFocus.attached -> up = refreshFocus.requester
                    categoryTriggerFocus?.attached == true -> up = categoryTriggerFocus.requester
                    navFocus != null -> up = navFocus
                    else -> upTo(tabFocus)
                }
            }

            val playlistRows = remember(playlists, cols) { playlists.chunked(cols) }
            val playlistRowKeys = remember(playlistRows) {
                uniqueComposeKeys(playlistRows) { row -> "row:${row.first().dedupKey}" }
            }
            CompositionLocalProvider(
                LocalBringIntoViewSpec provides revealSpec,
                LocalFocusRevealInScroll provides true,
            ) {
                LazyColumn(
                    Modifier.weight(1f).padding(bottom = 10.dp).viewportScrollFade(listState, topFade = 24.dp),
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(verticalGap),
                    contentPadding = PaddingValues(
                        start = 6.dp,
                        end = 4.dp,
                        top = if (shortHeight) 4.dp else 6.dp,
                        bottom = maxOf(24.dp, LocalMiniPlayerClearance.current),
                    ),
                ) {
                    if (!selectedLoggedIn) {
                        item(key = "cloud-auth-gate:${selectedPlugin.id}") {
                            LibraryCloudAuthGateCard(
                                plugin = selectedPlugin,
                                expired = selectedExpired,
                                canLoginQr = selectedCanLoginQr,
                                upModifier = topBarUpModifier,
                                entryFocus = entryFocus,
                                loginActionFocus = loginActionFocus,
                                miniFocus = miniFocus,
                                leftFocus = leftRailFocus,
                                onLogin = {
                                    if (selectedCanLoginQr) {
                                        qrLoginPlugin = selectedPlugin
                                    } else {
                                        onOpenSourceConfig(selectedPlugin)
                                    }
                                },
                                onOpenConfig = { onOpenSourceConfig(selectedPlugin) },
                                onActionFocused = { requester ->
                                    lastFocusedWasPlaylist = false
                                    onFocused(requester)
                                },
                            )
                        }
                    } else if (!hasRecCards && !hasUserPlaylists) {
                        item(key = "cloud-no-capabilities") {
                            LibraryCloudUnavailableCard(
                                plugin = selectedPlugin,
                                isEntryTarget = true,
                                upModifier = topBarUpModifier,
                                entryFocus = entryFocus,
                                miniFocus = miniFocus,
                                leftFocus = leftRailFocus,
                                onOpenConfig = { onOpenSourceConfig(selectedPlugin) },
                                onActionFocused = { requester ->
                                    lastFocusedWasPlaylist = false
                                    onFocused(requester)
                                },
                            )
                        }
                    }

                    // Section 1: `.cloudpair` side-by-side 每日推荐 + 私人雷达 cards.
                    if (selectedLoggedIn && hasRecCards) {
                        item(key = "cloud-rec-cards") {
                            val (dayNum, weekdayLabel) = remember { todayCalendarBadge() }
                            val cachedDaily = remember(selectedPlugin.id, refreshNonce) {
                                if (hasDaily) plugins.cachedAccountFeed(selectedPlugin, AccountFeedType.DAILY_RECOMMEND) else null
                            }
                            val cachedRadar = remember(selectedPlugin.id, refreshNonce) {
                                if (hasRadar) plugins.cachedAccountFeed(selectedPlugin, AccountFeedType.PERSONAL_RADAR) else null
                            }
                            val dailyArtwork = remember(cachedDaily) {
                                cachedDaily?.songs?.firstOrNull { isValidArtworkUrl(it.artwork) }?.artwork.orEmpty()
                            }
                            val radarArtwork = remember(cachedRadar) {
                                cachedRadar?.songs?.firstOrNull { isValidArtworkUrl(it.artwork) }?.artwork.orEmpty()
                            }
                            val dailySubtitle = remember(cachedDaily, weekdayLabel, dayNum) {
                                val count = cachedDaily?.songs?.size ?: 0
                                if (count > 0) "今天的 $count 首歌" else "$weekdayLabel · $dayNum"
                            }
                            val secondaryFeedStyle = selectedPluginIndex % 2 == 1

                            fun downFromRecCard(cardIndex: Int): Modifier =
                                Modifier.onPreviewKeyEvent { event ->
                                    if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
                                        if (hasUserPlaylists && playlists.isNotEmpty()) {
                                            val targetCol = ((cols * (cardIndex + 0.5f) / recCardCount).toInt())
                                                .coerceIn(0, playlists.lastIndex.coerceAtMost(cols - 1))
                                            val target = detailFocus(libraryCloudSheetFocusKey(selectedPlugin.id, playlists[targetCol]))
                                            navScope.coroutineContext.cancelChildren()
                                            if (!focusSearchRow(Key.DirectionDown) { target }) {
                                                navScope.launch { focusPlaylistAt(targetCol) }
                                            }
                                            return@onPreviewKeyEvent true
                                        }
                                        if (!hasUserPlaylists) {
                                            return@onPreviewKeyEvent runCatching { miniFocus.requestFocus() }.getOrDefault(false)
                                        }
                                    }
                                    false
                                }

                            val dailyCardMod = Modifier
                                .focusRequester(dailyFocus)
                                .focusAnchor(firstRecFocus)
                                .then(if (!hasRadar) Modifier.focusAnchor(lastRecFocus) else Modifier)
                                .focusAnchor(entryFocus)
                                .then(topBarUpModifier)
                                .then(downFromRecCard(0))
                                .focusProperties {
                                    left = leftRailFocus?.takeIf { it.attached }?.requester ?: FocusRequester.Cancel
                                    right = if (hasRadar) radarFocus else FocusRequester.Cancel
                                    if (hasUserPlaylists) downTo(firstPlaylistFocus, playlistRetryFocus, moreFocus)
                                    else down = FocusRequester.Cancel
                                }
                                .onFocusChanged { state ->
                                    if (state.isFocused) {
                                        lastFocusedWasPlaylist = false
                                        onFocused(dailyFocus)
                                        onFocusRow(dailyFocus, 0)
                                    }
                                }
                            val radarCardIndex = if (hasDaily) 1 else 0
                            val radarCardMod = Modifier
                                .focusRequester(radarFocus)
                                .then(if (!hasDaily) Modifier.focusAnchor(firstRecFocus) else Modifier)
                                .focusAnchor(lastRecFocus)
                                .then(if (!hasDaily) Modifier.focusAnchor(entryFocus) else Modifier)
                                .then(topBarUpModifier)
                                .then(downFromRecCard(radarCardIndex))
                                .focusProperties {
                                    left = if (hasDaily) dailyFocus else leftRailFocus?.takeIf { it.attached }?.requester ?: FocusRequester.Cancel
                                    right = FocusRequester.Cancel
                                    if (hasUserPlaylists) downTo(firstPlaylistFocus, playlistRetryFocus, moreFocus)
                                    else down = FocusRequester.Cancel
                                }
                                .onFocusChanged { state ->
                                    if (state.isFocused) {
                                        lastFocusedWasPlaylist = false
                                        onFocused(radarFocus)
                                        onFocusRow(radarFocus, 0)
                                    }
                                }

                            Row(
                                rowLayout.fillMaxWidth().focusGroup(),
                                horizontalArrangement = Arrangement.spacedBy(if (compact) 9.dp else 16.dp),
                            ) {
                                if (hasDaily) {
                                    CloudRecommendationCard(
                                        title = "每日推荐",
                                        subtitle = dailySubtitle,
                                        kind = AccountFeedType.DAILY_RECOMMEND,
                                        onClick = { onOpenFeed(selectedPlugin, AccountFeedType.DAILY_RECOMMEND, dailyKey) },
                                        modifier = Modifier.weight(1f).then(dailyCardMod),
                                        artwork = dailyArtwork,
                                        secondaryStyle = secondaryFeedStyle,
                                    )
                                }
                                if (hasRadar) {
                                    CloudRecommendationCard(
                                        title = "私人雷达",
                                        subtitle = "接着听新歌",
                                        kind = AccountFeedType.PERSONAL_RADAR,
                                        onClick = { onOpenFeed(selectedPlugin, AccountFeedType.PERSONAL_RADAR, radarKey) },
                                        modifier = Modifier.weight(1f).then(radarCardMod),
                                        artwork = radarArtwork,
                                        secondaryStyle = secondaryFeedStyle,
                                    )
                                }
                            }
                        }
                    }

                    // Section 2: `账号歌单` (ONLY when logged in and plugin supports userPlaylists + sheetInfo).
                    if (selectedLoggedIn && hasUserPlaylists) {
                        item(key = "cloud-playlists-header") {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    Modifier.fillMaxWidth().padding(top = if (hasRecCards) 2.dp else 0.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Text(
                                        "账号歌单",
                                        color = c.foreground,
                                        fontSize = if (compact) 15.5.sp else 18.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                    )
                                    if (loading && playlists.isEmpty()) {
                                        Text(
                                            "正在加载…",
                                            color = c.muted,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                        )
                                    }
                                }
                                if (error.isNotBlank() && playlists.isNotEmpty()) {
                                    LibraryCloudRefreshErrorBanner(error = error)
                                }
                            }
                        }

                        val upFromPlaylists = Modifier.focusProperties {
                            when {
                                hasRecCards && lastRecFocus.attached -> up = lastRecFocus.requester
                                hasRecCards && firstRecFocus.attached -> up = firstRecFocus.requester
                                canOpenSourcePicker && sourceSwitchFocus.attached -> up = sourceSwitchFocus.requester
                                refreshFocus.attached -> up = refreshFocus.requester
                                categoryTriggerFocus?.attached == true -> up = categoryTriggerFocus.requester
                                navFocus != null -> up = navFocus
                                else -> upTo(tabFocus)
                            }
                        }

                        when {
                            loading && playlists.isEmpty() && !retryingInPlace -> {
                                item(key = "cloud-playlists-loading") {
                                    SearchPlaceholder(cards = true, columns = cols, rows = 2)
                                }
                            }
                            error.isNotBlank() && playlists.isEmpty() -> {
                                item(key = "cloud-playlists-error") {
                                    LibraryCloudPlaylistsErrorCard(
                                        plugin = selectedPlugin,
                                        error = error,
                                        loading = loading,
                                        isEntryTarget = !hasRecCards,
                                        errorUp = upFromPlaylists,
                                        playlistRetryFocus = playlistRetryFocus,
                                        entryFocus = entryFocus,
                                        miniFocus = miniFocus,
                                        onRetry = { if (!loading) retryLoadPlaylists() },
                                        onOpenConfig = {
                                            val looksExpired =
                                                error.contains("过期") || error.contains("失效") || error.contains("登录")
                                            if (looksExpired && selectedCanLoginQr) {
                                                qrLoginPlugin = selectedPlugin
                                            } else {
                                                onOpenSourceConfig(selectedPlugin)
                                            }
                                        },
                                        onActionFocused = { requester ->
                                            lastFocusedWasPlaylist = false
                                            onFocused(requester)
                                        },
                                        leftFocus = leftRailFocus,
                                    )
                                }
                            }
                            playlists.isEmpty() -> {
                                item(key = "cloud-playlists-empty") {
                                    LibraryCloudPlaylistsEmptyCard(
                                        loading = loading,
                                        isEntryTarget = !hasRecCards,
                                        upModifier = upFromPlaylists,
                                        playlistRetryFocus = playlistRetryFocus,
                                        entryFocus = entryFocus,
                                        miniFocus = miniFocus,
                                        onReload = { if (!loading) retryLoadPlaylists() },
                                        onActionFocused = { requester ->
                                            lastFocusedWasPlaylist = false
                                            onFocused(requester)
                                        },
                                        leftFocus = leftRailFocus,
                                    )
                                }
                            }
                            else -> {
                                itemsIndexed(playlistRows, key = { gridRowIndex, _ -> playlistRowKeys[gridRowIndex] }) { gridRowIndex, row ->
                                    val listRowIndex = playlistRowOffset + gridRowIndex
                                    Row(
                                        rowLayout
                                            .fillMaxWidth()
                                            .then(if (gridRowIndex == 0 && !hasRecCards) Modifier.revealTopOnFocus(listState, enabled = !inTouchMode) else Modifier)
                                            .focusGroup(),
                                        horizontalArrangement = Arrangement.spacedBy(horizontalGap),
                                    ) {
                                        row.forEachIndexed { col, item ->
                                            val flatIndex = gridRowIndex * cols + col
                                            val focusKey = libraryCloudSheetFocusKey(selectedPlugin.id, item)
                                            key(focusKey) {
                                                val cardFocus = detailFocus(focusKey)
                                                // Room 06.3: only display track count when known; omit redundant subtitles.
                                                val subtitle = item.worksNum?.takeIf { it > 0 }?.let { "$it 首" }.orEmpty()
                                                LibraryCollectionCard(
                                                    title = item.title,
                                                    artwork = item.artwork,
                                                    subtitle = subtitle,
                                                    modifier = Modifier.weight(1f)
                                                        .keepFocusVisible()
                                                        .focusRequester(cardFocus)
                                                        .then(if (flatIndex == 0) Modifier.focusAnchor(firstPlaylistFocus) else Modifier)
                                                        .then(
                                                            if (flatIndex == 0 && !hasRecCards)
                                                                Modifier.focusAnchor(entryFocus)
                                                            else Modifier
                                                        )
                                                        .then(if (gridRowIndex == 0) upFromPlaylists else Modifier)
                                                        .focusProperties {
                                                            left = if (col == 0) {
                                                                leftRailFocus?.takeIf { it.attached }?.requester ?: FocusRequester.Cancel
                                                            } else {
                                                                detailFocus(libraryCloudSheetFocusKey(selectedPlugin.id, row[col - 1]))
                                                            }
                                                            if (col == row.lastIndex) right = FocusRequester.Cancel
                                                        }
                                                        .then(
                                                            stepGridRows(flatIndex, playlists.size) { targetIdx ->
                                                                detailFocus(libraryCloudSheetFocusKey(selectedPlugin.id, playlists[targetIdx]))
                                                            }
                                                        )
                                                        .onFocusChanged { state ->
                                                            if (state.isFocused) {
                                                                lastFocusedWasPlaylist = true
                                                                onFocused(cardFocus)
                                                                onFocusRow(cardFocus, listRowIndex)
                                                            }
                                                        },
                                                    onLongPress = { onPlaylistMenu(selectedPlugin, item, cardFocus) },
                                                    onClick = { onOpenPlaylist(selectedPlugin, item, focusKey) },
                                                )
                                            }
                                        }
                                        if (row.size < cols) {
                                            repeat(cols - row.size) {
                                                Spacer(Modifier.weight(1f))
                                            }
                                        }
                                    }
                                }
                                if (showMore) {
                                    item(key = "cloud-playlists-more") {
                                        if (appendError.isNotBlank()) {
                                            Text(
                                                "加载更多失败：$appendError",
                                                color = c.danger,
                                                fontSize = 12.sp,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.padding(bottom = 6.dp),
                                            )
                                        }
                                        SearchPageFooter(
                                            loading = loadingMore,
                                            hasMore = hasMore || appendError.isNotBlank(),
                                            onLoad = {
                                                if (!loadingMore && (hasMore || appendError.isNotBlank())) {
                                                    appendFromCount = playlists.size
                                                    loadPlaylists(append = true)
                                                }
                                            },
                                            modifier = rowLayout.keepFocusVisible()
                                                .focusAnchor(moreFocus)
                                                .then(moreEdges),
                                        )
                                        if (loadingMore) SearchPlaceholder(cards = true, columns = cols, rows = 1)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (sourcePickerOpen && canOpenSourcePicker) {
                val orderedPickerPlugins = remember(
                    availablePlugins,
                    accountInfos,
                    readyPluginIds,
                    accountFeedVersion,
                ) {
                    availablePlugins.sortedBy { plugin ->
                        cloudSourcePickerOrder(
                            plugin = plugin,
                            info = accountInfos[plugin.id],
                            plugins = plugins,
                            readyPluginIds = readyPluginIds,
                        )
                    }
                }
                val pickerOptions = remember(orderedPickerPlugins, onManageCloudAccounts) {
                    buildList<CloudSourcePickerOption> {
                        orderedPickerPlugins.forEach { add(CloudSourcePickerOption.Source(it)) }
                        if (onManageCloudAccounts != null) {
                            add(CloudSourcePickerOption.ManageAccounts)
                        }
                    }
                }
                ChoicePopup(
                    options = pickerOptions,
                    selectedIndex = orderedPickerPlugins.indexOfFirst { it.id == selectedPlugin.id }.coerceAtLeast(0),
                    label = { option ->
                        when (option) {
                            is CloudSourcePickerOption.Source -> option.plugin.displayName
                            CloudSourcePickerOption.ManageAccounts -> "管理云端账号"
                        }
                    },
                    description = { option ->
                        when (option) {
                            is CloudSourcePickerOption.Source -> cloudSourcePickerDescription(
                                plugin = option.plugin,
                                info = accountInfos[option.plugin.id],
                                plugins = plugins,
                                readyPluginIds = readyPluginIds,
                            )
                            CloudSourcePickerOption.ManageAccounts -> "在设置中管理登录状态、凭据与停用音源"
                        }
                    },
                    onDismiss = {
                        sourcePickerOpen = false
                        pendingSourceReturnFocus = true
                    },
                    onSelect = { chosen ->
                        sourcePickerOpen = false
                        when (chosen) {
                            is CloudSourcePickerOption.Source -> {
                                pendingSourceReturnFocus = true
                                if (chosen.plugin.id != selectedPlugin.id) {
                                    scrollPositions[selectedPlugin.id] =
                                        listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
                                    onSelectSource(chosen.plugin.id)
                                }
                            }
                            CloudSourcePickerOption.ManageAccounts -> {
                                pendingSourceReturnFocus = false
                                onManageCloudAccounts?.invoke()
                            }
                        }
                    },
                    icon = { option ->
                        when (option) {
                            is CloudSourcePickerOption.Source -> PlatformIcon(option.plugin.platform, Modifier.size(20.dp))
                            CloudSourcePickerOption.ManageAccounts -> Glyph("settings", Modifier.size(20.dp), c.muted)
                        }
                    },
                    anchor = sourcePickerAnchor,
                    title = "切换云端音源",
                )
            }

            qrLoginPlugin?.let { target ->
                PluginLoginQr(
                    plugin = target,
                    client = plugins.client,
                    onClose = {
                        qrLoginPlugin = null
                        pendingPostLoginFocus = true
                    },
                    onApplied = { returned ->
                        val latest = plugins.state.value.plugins.firstOrNull { it.id == target.id } ?: error("音源已移除")
                        val merged = JSONObject(latest.variables.toString())
                        returned.keys().forEach { key -> merged.put(key, returned.optString(key)) }
                        plugins.setVariables(target.id, merged)
                        plugins.clearAccountFeeds(target.id)
                        plugins.markAccountFeedSessionConfirmed(target.id)
                        if (latest.capabilities.has("accountInfo") && latest.source.isNotBlank()) {
                            scope.launch {
                                runCatching { plugins.fetchAccountInfo(latest.copy(variables = merged), context) }
                            }
                        }
                        onSelectSource(target.id)
                        onRefresh?.invoke()
                    },
                )
            }
        }
    }
}
