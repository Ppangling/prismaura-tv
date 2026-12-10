package tv.prism.ui.library

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalInputModeManager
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
import tv.prism.sources.AccountEntitlementStatus
import tv.prism.sources.AccountFeedPage
import tv.prism.sources.AccountFeedType
import tv.prism.sources.AccountPlaylistItem
import tv.prism.sources.Plugin
import tv.prism.sources.PluginAccountInfo
import tv.prism.sources.Plugins
import tv.prism.sources.accountFeedSessionRevision
import tv.prism.sources.cachedAccountFeed
import tv.prism.sources.fetchAccountFeed
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.search.SearchPageFooter
import tv.prism.ui.search.SearchPlaceholder
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PlatformIcon
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismEmptyState
import tv.prism.ui.widgets.PrismSheetCard
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.downTo
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.horizontalStripWheelScroll
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.prismOpticalSurface
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberVerticalFocusSearch
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.tvClickable
import tv.prism.ui.widgets.uniqueComposeKeys
import tv.prism.ui.widgets.upTo
import java.util.Calendar

internal fun libraryCloudCardFocusKey(pluginId: String, type: AccountFeedType): String =
    "library-cloud-card:$pluginId:${type.wireValue}"

internal fun libraryCloudSheetFocusKey(pluginId: String, item: AccountPlaylistItem): String =
    "library-cloud-sheet:$pluginId:${item.id.ifBlank { item.dedupKey }}"

internal fun libraryCloudPlaylistRowOffset(plugin: Plugin): Int {
    val hasRec = plugin.capabilities.dailyRecommend || plugin.capabilities.personalRadar
    return (if (hasRec) 1 else 0) + 1
}

private fun accountBadgeText(info: PluginAccountInfo?): String {
    if (info == null) return ""
    val level = info.level.trim()
    val activeEntitlement = info.entitlements
        .firstOrNull { it.status == AccountEntitlementStatus.ACTIVE }
        ?.name
        ?.trim()
        .orEmpty()
    return listOf(level, activeEntitlement).filter { it.isNotBlank() }.distinct().joinToString(" · ")
}

private fun todayCalendarBadge(): Pair<String, String> {
    val cal = Calendar.getInstance()
    val day = "%02d".format(cal.get(Calendar.DAY_OF_MONTH))
    val weekday = when (cal.get(Calendar.DAY_OF_WEEK)) {
        Calendar.SUNDAY -> "周日"
        Calendar.MONDAY -> "周一"
        Calendar.TUESDAY -> "周二"
        Calendar.WEDNESDAY -> "周三"
        Calendar.THURSDAY -> "周四"
        Calendar.FRIDAY -> "周五"
        else -> "周六"
    }
    return day to weekday
}

/**
 * Conditional "我的 → 云端" panel rendered inside [LibraryPage] whenever at least one enabled
 * plugin has ready account-feed eligibility.
 *
 * - Multi-source switcher uses OK-to-commit (D-pad hover never triggers network fetches).
 * - Personalization cards (每日推荐 / 私人雷达) collapse completely when unsupported.
 * - Account playlists grid lazy-fetches with a short debounce when uncached, preserving raw
 *   plugin JSON via [AccountPlaylistItem.copyRaw] on open.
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
) {
    Box(Modifier.weight(1f).fillMaxWidth()) {
    val cols = gridColumns.coerceAtLeast(1)
    val currentCols by rememberUpdatedState(cols)
    Column(Modifier.fillMaxSize()) {
    val c = LocalPrismColors.current
    val deviceProfile = LocalDeviceProfile.current
    val windowInfo = LocalWindowInfo.current
    val windowFocused = windowInfo.isWindowFocused
    val inputMode = LocalInputModeManager.current
    fun shouldAutoFocus(): Boolean =
        canAutoFocus() && (!deviceProfile.touchFirst || inputMode.inputMode != InputMode.Touch)
    val scope = rememberCoroutineScope()
    val navScope = rememberCoroutineScope()

    val multiSource = readyPlugins.size >= 2
    val currentMultiSource by rememberUpdatedState(multiSource)
    val hasDaily = selectedPlugin.capabilities.dailyRecommend
    val hasRadar = selectedPlugin.capabilities.personalRadar
    val hasRecCards = hasDaily || hasRadar
    val hasUserPlaylists = selectedPlugin.capabilities.userPlaylists
    val playlistRowOffset = libraryCloudPlaylistRowOffset(selectedPlugin)

    val sourceFocuses = remember(readyPlugins.map { it.id }) {
        readyPlugins.associate { it.id to FocusAnchor() }
    }
    val selectedSourceAnchor = sourceFocuses[selectedPlugin.id]
    val firstRecFocus = remember(selectedPlugin.id) { FocusAnchor() }
    val firstPlaylistFocus = remember(selectedPlugin.id) { FocusAnchor() }
    val playlistRetryFocus = remember(selectedPlugin.id) { FocusAnchor() }
    val moreFocus = remember(selectedPlugin.id) { FocusAnchor() }
    var sourceBarFocused by remember { mutableStateOf(false) }

    var pageData by remember(selectedPlugin.id, hasUserPlaylists) {
        mutableStateOf(
            if (hasUserPlaylists) plugins.cachedAccountFeed(selectedPlugin, AccountFeedType.USER_PLAYLISTS)
            else null
        )
    }
    var loading by remember(selectedPlugin.id, hasUserPlaylists) {
        mutableStateOf(hasUserPlaylists && pageData == null)
    }
    var loadingMore by remember(selectedPlugin.id, hasUserPlaylists) { mutableStateOf(false) }
    var error by remember(selectedPlugin.id, hasUserPlaylists) { mutableStateOf("") }
    var appendError by remember(selectedPlugin.id, hasUserPlaylists) { mutableStateOf("") }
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
        if (!hasUserPlaylists) return
        if (append && (loading || loadingMore)) return
        if (inPlace && loading) return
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
                    plugin = selectedPlugin,
                    type = AccountFeedType.USER_PLAYLISTS,
                    append = append,
                    forceRefresh = forceRefresh,
                    basePage = if (append) currentPage else null,
                )
                if (token != requestToken) return@launch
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
                if (token != requestToken) return@launch
                val msg = e.message?.takeIf { it.isNotBlank() } ?: "加载失败"
                if (append && playlists.isNotEmpty()) {
                    appendError = msg
                } else {
                    if (clearOnFailure) pageData = null
                    error = msg
                }
            } finally {
                if (token == requestToken) {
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
    LaunchedEffect(selectedPlugin.id, refreshNonce, sessionRevision, hasUserPlaylists) {
        if (!hasUserPlaylists) {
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

    var lastPluginId by remember { mutableStateOf(selectedPlugin.id) }
    LaunchedEffect(selectedPlugin.id) {
        if (lastPluginId != selectedPlugin.id) {
            lastPluginId = selectedPlugin.id
            if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0) {
                listState.scrollToItem(0)
            }
        }
    }

    LaunchedEffect(selectedPlugin.id, loading, pendingRetryFocus, windowFocused) {
        if (!pendingRetryFocus || loading || !windowFocused) return@LaunchedEffect
        if (!shouldAutoFocus() || playerOpen) {
            pendingRetryFocus = false
            return@LaunchedEffect
        }
        repeat(6) {
            withFrameNanos {}
            if (!windowInfo.isWindowFocused) return@LaunchedEffect
            if (!shouldAutoFocus() || playerOpen) {
                pendingRetryFocus = false
                return@LaunchedEffect
            }
            inputMode.requestKeyboardModeIfRemote(deviceProfile)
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
    LaunchedEffect(selectedPlugin.id, needsPlaylistEmptyRecovery, loading, playlists.isEmpty(), windowFocused, playerOpen) {
        if (!needsPlaylistEmptyRecovery || loading || playlists.isNotEmpty() || playerOpen || !windowFocused) return@LaunchedEffect
        if (!shouldAutoFocus()) {
            needsPlaylistEmptyRecovery = false
            return@LaunchedEffect
        }
        repeat(6) {
            withFrameNanos {}
            if (!windowInfo.isWindowFocused) return@LaunchedEffect
            if (!shouldAutoFocus() || playerOpen || playlists.isNotEmpty()) {
                needsPlaylistEmptyRecovery = false
                return@LaunchedEffect
            }
            inputMode.requestKeyboardModeIfRemote(deviceProfile)
            val recovered =
                playlistRetryFocus.requestIfAttached() ||
                    firstRecFocus.requestIfAttached() ||
                    (multiSource && selectedSourceAnchor?.requestIfAttached() == true) ||
                    tabFocus.requestIfAttached()
            if (recovered) {
                needsPlaylistEmptyRecovery = false
                lastFocusedWasPlaylist = false
                return@LaunchedEffect
            }
        }
        needsPlaylistEmptyRecovery = false
    }

    LaunchedEffect(multiSource, windowFocused) {
        if (!multiSource && sourceBarFocused && windowFocused) {
            sourceBarFocused = false
            if (!shouldAutoFocus() || playerOpen) return@LaunchedEffect
            repeat(4) {
                withFrameNanos {}
                if (!windowInfo.isWindowFocused || !shouldAutoFocus() || playerOpen) return@LaunchedEffect
                inputMode.requestKeyboardModeIfRemote(deviceProfile)
                if (entryFocus.requestIfAttached() || tabFocus.requestIfAttached()) return@LaunchedEffect
            }
        }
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
            if (!firstRecFocus.requestIfAttached()) tabFocus.requestIfAttached()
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
    LaunchedEffect(pendingAppendFocusIndex, playerOpen) {
        val target = pendingAppendFocusIndex
        if (target < 0 || playerOpen) return@LaunchedEffect
        try {
            if (shouldAutoFocus()) focusPlaylistAt(target)
        } finally {
            if (pendingAppendFocusIndex == target) {
                pendingAppendFocusIndex = -1
                moreFocused = false
            }
        }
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
                if (hasRecCards && !firstRecFocus.attached) {
                    navScope.coroutineContext.cancelChildren()
                    navScope.launch {
                        firstRecFocus.requester.requestAfterScroll { listState.scrollToItem(0) }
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
                if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp) {
                    appendFromCount = -1
                    countAtMoreFocus = -1
                    pendingAppendFocusIndex = -1
                    navScope.coroutineContext.cancelChildren()
                    focusLastPlaylist()
                    true
                } else false
            }
            .focusProperties { down = miniFocus }

    val revealSpec = rememberEdgeBringIntoViewSpec(12.dp)
    // Top bar: source switcher (>= 2 sources, OK-to-commit) OR compact non-focusable status strip (1 source).
    if (multiSource) {
        val sourceScrollState = rememberScrollState()
        val selectedSourceBringIntoView = remember { BringIntoViewRequester() }
        LaunchedEffect(selectedPlugin.id) {
            if (!sourceBarFocused) {
                withFrameNanos {}
                runCatching { selectedSourceBringIntoView.bringIntoView() }
            }
        }
        CompositionLocalProvider(
            LocalBringIntoViewSpec provides revealSpec,
            LocalFocusRevealInScroll provides true,
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .onFocusChanged { state ->
                        if (state.hasFocus) sourceBarFocused = true
                        else if (currentMultiSource) sourceBarFocused = false
                    }
                    .horizontalStripWheelScroll(sourceScrollState, scope)
                    .horizontalScroll(sourceScrollState)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                readyPlugins.forEachIndexed { idx, candidate ->
                    val isSelected = candidate.id == selectedPlugin.id
                    val pillAnchor = sourceFocuses.getValue(candidate.id)
                    PrismAction(
                        label = candidate.displayName,
                        onClick = { if (!isSelected) onSelectSource(candidate.id) },
                        modifier = Modifier.keepFocusVisible()
                            .focusAnchor(pillAnchor)
                            .then(
                                if (isSelected) {
                                    Modifier.focusAnchor(entryFocus)
                                        .bringIntoViewRequester(selectedSourceBringIntoView)
                                } else Modifier,
                            )
                            .onPreviewKeyEvent { event ->
                                if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
                                    when {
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
                                } else false
                            }
                            .focusProperties {
                                upTo(tabFocus)
                                downTo(firstRecFocus, firstPlaylistFocus, playlistRetryFocus, moreFocus)
                                left = readyPlugins.getOrNull(idx - 1)?.let { sourceFocuses.getValue(it.id).requester } ?: FocusRequester.Cancel
                                right = readyPlugins.getOrNull(idx + 1)?.let { sourceFocuses.getValue(it.id).requester } ?: FocusRequester.Cancel
                            }
                            .onFocusChanged { state ->
                                if (state.isFocused) {
                                    lastFocusedWasPlaylist = false
                                    onFocused(pillAnchor.requester)
                                }
                            },
                        primary = isSelected,
                        leading = { PlatformIcon(candidate.platform, Modifier.size(16.dp)) },
                    )
                }
            }
        }
    } else {
        val badge = accountBadgeText(accountInfos[selectedPlugin.id])
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PlatformIcon(selectedPlugin.platform, Modifier.size(16.dp))
            Text(
                selectedPlugin.displayName,
                color = c.foreground.copy(alpha = .9f),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (badge.isNotBlank()) {
                Text(
                    badge,
                    color = c.accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    modifier = Modifier.clip(RoundedCornerShape(6.dp))
                        .background(c.accent.copy(alpha = .12f))
                        .border(1.dp, c.accent.copy(alpha = .28f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
            Text("· 云端同步（仅浏览）", color = c.muted, fontSize = 12.sp, maxLines = 1)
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
            Modifier.weight(1f).padding(bottom = 10.dp),
            state = listState,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 24.dp),
        ) {
            // Section 1: 个性化推荐 (collapses completely when plugin supports neither dailyRecommend nor personalRadar)
            if (hasRecCards) {
                item(key = "cloud-rec-cards") {
                    val dailyKey = libraryCloudCardFocusKey(selectedPlugin.id, AccountFeedType.DAILY_RECOMMEND)
                    val radarKey = libraryCloudCardFocusKey(selectedPlugin.id, AccountFeedType.PERSONAL_RADAR)
                    val dailyFocus = detailFocus(dailyKey)
                    val radarFocus = detailFocus(radarKey)
                    val (dayNum, weekdayLabel) = remember { todayCalendarBadge() }
                    val recUp = Modifier.focusProperties {
                        if (multiSource && selectedSourceAnchor?.attached == true) up = selectedSourceAnchor.requester
                        else upTo(tabFocus)
                    }
                    Row(
                        rowLayout.fillMaxWidth().focusGroup(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (hasDaily) {
                            CloudRecommendationCard(
                                title = "每日推荐",
                                subtitle = "${selectedPlugin.displayName} · 今日专属推荐歌曲",
                                badge = {
                                    Column(
                                        Modifier.size(46.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(c.accent.copy(alpha = .14f))
                                            .border(1.dp, c.accent.copy(alpha = .32f), RoundedCornerShape(12.dp)),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center,
                                    ) {
                                        Text(weekdayLabel, color = c.accent, fontSize = 9.sp, lineHeight = 11.sp)
                                        Text(dayNum, color = c.foreground, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, lineHeight = 19.sp)
                                    }
                                },
                                onClick = { onOpenFeed(selectedPlugin, AccountFeedType.DAILY_RECOMMEND, dailyKey) },
                                modifier = (if (hasRadar) Modifier.weight(1f) else Modifier.widthIn(min = 320.dp, max = 420.dp))
                                    .focusRequester(dailyFocus)
                                    .focusAnchor(firstRecFocus)
                                    .then(if (!multiSource) Modifier.focusAnchor(entryFocus) else Modifier)
                                    .then(recUp)
                                    .focusProperties {
                                        left = FocusRequester.Cancel
                                        right = if (hasRadar) radarFocus else FocusRequester.Cancel
                                        if (hasUserPlaylists) downTo(firstPlaylistFocus, playlistRetryFocus, moreFocus)
                                        else down = miniFocus
                                    }
                                    .onFocusChanged { state ->
                                        if (state.isFocused) {
                                            lastFocusedWasPlaylist = false
                                            onFocused(dailyFocus)
                                            onFocusRow(dailyFocus, 0)
                                        }
                                    },
                            )
                        }
                        if (hasRadar) {
                            CloudRecommendationCard(
                                title = "私人雷达",
                                subtitle = "${selectedPlugin.displayName} · 发现合拍的个性化曲目",
                                badge = {
                                    Box(
                                        Modifier.size(46.dp)
                                            .clip(CircleShape)
                                            .background(c.accent.copy(alpha = .14f))
                                            .border(1.dp, c.accent.copy(alpha = .32f), CircleShape),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Glyph("radio", Modifier.size(22.dp), c.accent)
                                    }
                                },
                                onClick = { onOpenFeed(selectedPlugin, AccountFeedType.PERSONAL_RADAR, radarKey) },
                                modifier = (if (hasDaily) Modifier.weight(1f) else Modifier.widthIn(min = 320.dp, max = 420.dp))
                                    .focusRequester(radarFocus)
                                    .then(if (!hasDaily) Modifier.focusAnchor(firstRecFocus) else Modifier)
                                    .then(if (!multiSource && !hasDaily) Modifier.focusAnchor(entryFocus) else Modifier)
                                    .then(recUp)
                                    .focusProperties {
                                        left = if (hasDaily) dailyFocus else FocusRequester.Cancel
                                        right = FocusRequester.Cancel
                                        if (hasUserPlaylists) downTo(firstPlaylistFocus, playlistRetryFocus, moreFocus)
                                        else down = miniFocus
                                    }
                                    .onFocusChanged { state ->
                                        if (state.isFocused) {
                                            lastFocusedWasPlaylist = false
                                            onFocused(radarFocus)
                                            onFocusRow(radarFocus, 0)
                                        }
                                    },
                            )
                        }
                    }
                }
            }

            // Section 2: 账号歌单 (ONLY when plugin supports userPlaylists + sheetInfo)
            if (hasUserPlaylists) {
                item(key = "cloud-playlists-header") {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            Modifier.fillMaxWidth().padding(top = if (hasRecCards) 6.dp else 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("账号歌单", color = c.foreground, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                            if (playlists.isNotEmpty()) {
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    "${playlists.size} 个" + if (hasMore) "+" else "",
                                    color = c.muted,
                                    fontSize = 12.sp,
                                )
                            } else if (loading) {
                                Spacer(Modifier.width(8.dp))
                                Text("正在加载…", color = c.muted, fontSize = 12.sp)
                            }
                            Spacer(Modifier.weight(1f))
                            if (playlists.isNotEmpty()) {
                                Text("长按确定键：收藏歌单", color = c.muted, fontSize = 12.sp)
                            }
                        }
                        if (error.isNotBlank() && playlists.isNotEmpty()) {
                            Row(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(c.danger.copy(alpha = .12f))
                                    .border(1.dp, c.danger.copy(alpha = .35f), RoundedCornerShape(10.dp))
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Glyph("info", Modifier.size(16.dp), c.danger)
                                Text(
                                    "刷新失败：$error（已保留当前列表）",
                                    color = c.foreground,
                                    fontSize = 12.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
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
                            val configFocus = remember(selectedPlugin.id) { FocusRequester() }
                            Column(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(c.foreground.copy(alpha = .04f))
                                    .border(1.dp, c.line.copy(alpha = .55f), RoundedCornerShape(16.dp))
                                    .padding(horizontal = 22.dp, vertical = 18.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Glyph("info", Modifier.size(19.dp), c.accent)
                                    Text(
                                        "无法加载「${selectedPlugin.displayName}」的账号歌单",
                                        color = c.foreground,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                                Text(
                                    error,
                                    color = c.muted,
                                    fontSize = 13.sp,
                                    lineHeight = 20.sp,
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Row(
                                    Modifier.padding(top = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    val errorUp = Modifier.focusProperties {
                                        when {
                                            hasRecCards && firstRecFocus.attached -> up = firstRecFocus.requester
                                            multiSource && selectedSourceAnchor?.attached == true -> up = selectedSourceAnchor.requester
                                            else -> upTo(tabFocus)
                                        }
                                    }
                                    PrismAction(
                                        if (loading) "重试中…" else "重试",
                                        { if (!loading) retryLoadPlaylists() },
                                        Modifier.keepFocusVisible()
                                            .focusAnchor(playlistRetryFocus)
                                            .then(if (!multiSource && !hasRecCards) Modifier.focusAnchor(entryFocus) else Modifier)
                                            .then(errorUp)
                                            .focusProperties {
                                                right = configFocus
                                                down = miniFocus
                                            }
                                            .onFocusChanged {
                                                if (it.isFocused) {
                                                    lastFocusedWasPlaylist = false
                                                    onFocused(playlistRetryFocus.requester)
                                                }
                                            },
                                        primary = true,
                                        icon = "refresh",
                                    )
                                    PrismAction(
                                        "去登录 / 检查配置",
                                        { onOpenSourceConfig(selectedPlugin) },
                                        Modifier.keepFocusVisible()
                                            .focusRequester(configFocus)
                                            .then(errorUp)
                                            .focusProperties {
                                                left = playlistRetryFocus.requester
                                                down = miniFocus
                                            }
                                            .onFocusChanged {
                                                if (it.isFocused) {
                                                    lastFocusedWasPlaylist = false
                                                    onFocused(configFocus)
                                                }
                                            },
                                        icon = "settings",
                                    )
                                }
                            }
                        }
                    }
                    playlists.isEmpty() -> {
                        item(key = "cloud-playlists-empty") {
                            PrismEmptyState(
                                hint = "当前账号暂无歌单。",
                                action = if (loading) "加载中…" else "重新加载",
                                onAction = { if (!loading) retryLoadPlaylists() },
                                actionModifier = Modifier.keepFocusVisible()
                                    .focusAnchor(playlistRetryFocus)
                                    .then(if (!multiSource && !hasRecCards) Modifier.focusAnchor(entryFocus) else Modifier)
                                    .focusProperties {
                                        when {
                                            hasRecCards && firstRecFocus.attached -> up = firstRecFocus.requester
                                            multiSource && selectedSourceAnchor?.attached == true -> up = selectedSourceAnchor.requester
                                            else -> upTo(tabFocus)
                                        }
                                        down = miniFocus
                                    }
                                    .onFocusChanged {
                                        if (it.isFocused) {
                                            lastFocusedWasPlaylist = false
                                            onFocused(playlistRetryFocus.requester)
                                        }
                                    },
                            )
                        }
                    }
                    else -> {
                        itemsIndexed(playlistRows, key = { gridRowIndex, _ -> playlistRowKeys[gridRowIndex] }) { gridRowIndex, row ->
                            val listRowIndex = playlistRowOffset + gridRowIndex
                            Row(
                                rowLayout.focusGroup(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                row.forEachIndexed { col, item ->
                                    val flatIndex = gridRowIndex * cols + col
                                    val focusKey = libraryCloudSheetFocusKey(selectedPlugin.id, item)
                                    val cardFocus = detailFocus(focusKey)
                                    val subtitle = listOfNotNull(
                                        item.worksNum?.let { "$it 首" },
                                        item.artist.takeIf { it.isNotBlank() },
                                    ).joinToString(" · ").ifBlank { item.sourceName }
                                    PrismSheetCard(
                                        title = item.title,
                                        artwork = item.artwork,
                                        subtitle = subtitle,
                                        modifier = Modifier.keepFocusVisible()
                                            .focusRequester(cardFocus)
                                            .then(if (flatIndex == 0) Modifier.focusAnchor(firstPlaylistFocus) else Modifier)
                                            .then(
                                                if (flatIndex == 0 && !multiSource && !hasRecCards)
                                                    Modifier.focusAnchor(entryFocus)
                                                else Modifier
                                            )
                                            .then(
                                                if (gridRowIndex == 0) {
                                                    Modifier.focusProperties {
                                                        when {
                                                            hasRecCards && firstRecFocus.attached -> up = firstRecFocus.requester
                                                            multiSource && selectedSourceAnchor?.attached == true -> up = selectedSourceAnchor.requester
                                                            else -> upTo(tabFocus)
                                                        }
                                                    }
                                                } else Modifier
                                            )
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
                                    ) {
                                        onOpenPlaylist(selectedPlugin, item, focusKey)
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
    }
    }
}

@Composable
private fun CloudRecommendationCard(
    title: String,
    subtitle: String,
    badge: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier
            .height(76.dp)
            .keepFocusVisible()
            .auraFocus(shape, scale = 1.015f)
            .prismOpticalSurface(shape, c, tier)
            .tvClickable(onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        badge()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                title,
                color = c.foreground,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                subtitle,
                color = c.muted,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Glyph("chevR", Modifier.size(16.dp), c.accent)
    }
}
