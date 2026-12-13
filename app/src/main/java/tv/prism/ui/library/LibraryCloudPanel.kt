package tv.prism.ui.library

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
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
import tv.prism.sources.AccountFeedType
import tv.prism.sources.AccountPlaylistItem
import tv.prism.sources.Plugin
import tv.prism.sources.PluginAccountInfo
import tv.prism.sources.Plugins
import tv.prism.sources.accountFeedSessionRevision
import tv.prism.sources.cachedAccountFeed
import tv.prism.sources.fetchAccountFeed
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.search.SearchPageFooter
import tv.prism.ui.search.SearchPlaceholder
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalMiniPlayerClearance
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismSheetCard
import tv.prism.ui.widgets.downTo
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberVerticalFocusSearch
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.requestIfAttached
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
    val viewport = LocalPrismViewport.current
    val view = LocalView.current
    val inTouchMode = rememberInTouchMode()
    val latestInTouchMode by rememberUpdatedState(inTouchMode)
    val windowInfo = LocalWindowInfo.current
    val windowFocused = windowInfo.isWindowFocused
    val inputMode = LocalInputModeManager.current
    fun shouldAutoFocus(): Boolean = canAutoFocus() && !latestInTouchMode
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
            inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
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
                inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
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
    val flexGrid = viewport.isCompactWidth
    val sheetCardWidth = if (flexGrid) null else 132.dp
    // Top bar: source switcher (>= 2 sources, OK-to-commit) OR compact non-focusable status strip (1 source).
    if (multiSource) {
        LibraryCloudSourceStrip(
            readyPlugins = readyPlugins,
            selectedPluginId = selectedPlugin.id,
            sourceFocuses = sourceFocuses,
            entryFocus = entryFocus,
            tabFocus = tabFocus,
            firstRecFocus = firstRecFocus,
            firstPlaylistFocus = firstPlaylistFocus,
            playlistRetryFocus = playlistRetryFocus,
            moreFocus = moreFocus,
            sourceBarFocused = sourceBarFocused,
            onSourceBarFocusChanged = { hasFocus ->
                if (hasFocus) sourceBarFocused = true
                else if (currentMultiSource) sourceBarFocused = false
            },
            onPillFocused = { requester ->
                lastFocusedWasPlaylist = false
                onFocused(requester)
            },
            onDownFromPill = {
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
            },
            onSelectSource = onSelectSource,
        )
    }
    val singleSourceStatusRow: (@Composable () -> Unit)? = if (!multiSource) {
        {
            LibraryCloudSingleSourceStatusRow(
                plugin = selectedPlugin,
                accountInfo = accountInfos[selectedPlugin.id],
            )
        }
    } else null

    val playlistRows = remember(playlists, cols) { playlists.chunked(cols) }
    val playlistRowKeys = remember(playlistRows) {
        uniqueComposeKeys(playlistRows) { row -> "row:${row.first().dedupKey}" }
    }
    CompositionLocalProvider(
        LocalBringIntoViewSpec provides revealSpec,
        LocalFocusRevealInScroll provides true,
    ) {
        LazyColumn(
            Modifier.weight(1f).padding(bottom = 10.dp).viewportScrollFade(listState, topFade = 28.dp),
            state = listState,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(
                start = 10.dp,
                end = 10.dp,
                top = 6.dp,
                bottom = maxOf(24.dp, LocalMiniPlayerClearance.current),
            ),
        ) {
            // Section 1: 个性化推荐 (collapses completely when plugin supports neither dailyRecommend nor personalRadar)
            if (hasRecCards) {
                item(key = "cloud-rec-cards") {
                    Column(Modifier.fillMaxWidth()) {
                        singleSourceStatusRow?.invoke()
                        val dailyKey = libraryCloudCardFocusKey(selectedPlugin.id, AccountFeedType.DAILY_RECOMMEND)
                        val radarKey = libraryCloudCardFocusKey(selectedPlugin.id, AccountFeedType.PERSONAL_RADAR)
                        val dailyFocus = detailFocus(dailyKey)
                        val radarFocus = detailFocus(radarKey)
                        val (dayNum, weekdayLabel) = remember { todayCalendarBadge() }
                        val recUp = Modifier.focusProperties {
                            if (multiSource && selectedSourceAnchor?.attached == true) up = selectedSourceAnchor.requester
                            else upTo(tabFocus)
                        }
                        val stackRecCards = viewport.isCompactBody && hasDaily && hasRadar
                        val dailyCardMod = (
                            when {
                                stackRecCards -> Modifier.fillMaxWidth()
                                hasRadar -> Modifier.weight(1f)
                                else -> Modifier.widthIn(max = 420.dp).fillMaxWidth()
                            }
                        )
                            .focusRequester(dailyFocus)
                            .focusAnchor(firstRecFocus)
                            .then(if (!multiSource) Modifier.focusAnchor(entryFocus) else Modifier)
                            .then(recUp)
                            .focusProperties {
                                left = FocusRequester.Cancel
                                right = if (hasRadar && !stackRecCards) radarFocus else FocusRequester.Cancel
                                if (stackRecCards) down = radarFocus
                                else if (hasUserPlaylists) downTo(firstPlaylistFocus, playlistRetryFocus, moreFocus)
                                else down = miniFocus
                            }
                            .onFocusChanged { state ->
                                if (state.isFocused) {
                                    lastFocusedWasPlaylist = false
                                    onFocused(dailyFocus)
                                    onFocusRow(dailyFocus, 0)
                                }
                            }
                        val radarCardMod = (
                            when {
                                stackRecCards -> Modifier.fillMaxWidth()
                                hasDaily -> Modifier.weight(1f)
                                else -> Modifier.widthIn(max = 420.dp).fillMaxWidth()
                            }
                        )
                            .focusRequester(radarFocus)
                            .then(if (!hasDaily) Modifier.focusAnchor(firstRecFocus) else Modifier)
                            .then(if (!multiSource && !hasDaily) Modifier.focusAnchor(entryFocus) else Modifier)
                            .then(if (stackRecCards) Modifier else recUp)
                            .focusProperties {
                                left = if (hasDaily && !stackRecCards) dailyFocus else FocusRequester.Cancel
                                right = FocusRequester.Cancel
                                if (stackRecCards) up = dailyFocus
                                if (hasUserPlaylists) downTo(firstPlaylistFocus, playlistRetryFocus, moreFocus)
                                else down = miniFocus
                            }
                            .onFocusChanged { state ->
                                if (state.isFocused) {
                                    lastFocusedWasPlaylist = false
                                    onFocused(radarFocus)
                                    onFocusRow(radarFocus, 0)
                                }
                            }
                        val renderDailyCard = @Composable { mod: Modifier ->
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
                                modifier = mod,
                            )
                        }
                        val renderRadarCard = @Composable { mod: Modifier ->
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
                                modifier = mod,
                            )
                        }
                        if (stackRecCards) {
                            Column(
                                rowLayout.fillMaxWidth().focusGroup(),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                renderDailyCard(dailyCardMod)
                                renderRadarCard(radarCardMod)
                            }
                        } else {
                            Row(
                                rowLayout.fillMaxWidth().focusGroup(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                if (hasDaily) renderDailyCard(dailyCardMod)
                                if (hasRadar) renderRadarCard(radarCardMod)
                            }
                        }
                    }
                }
            }

            // Section 2: 账号歌单 (ONLY when plugin supports userPlaylists + sheetInfo)
            if (hasUserPlaylists) {
                item(key = "cloud-playlists-header") {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!hasRecCards) {
                            singleSourceStatusRow?.invoke()
                        }
                        Row(
                            Modifier.fillMaxWidth().padding(top = if (hasRecCards) 6.dp else 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "账号歌单",
                                color = c.foreground,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                            if (playlists.isNotEmpty()) {
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    "${playlists.size} 个" + if (hasMore) "+" else "",
                                    color = c.muted,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                )
                            } else if (loading) {
                                Spacer(Modifier.width(8.dp))
                                Text("正在加载…", color = c.muted, fontSize = 12.sp, maxLines = 1)
                            }
                            Spacer(Modifier.weight(1f))
                            if (playlists.isNotEmpty()) {
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    if (inTouchMode) "长按歌单：收藏歌单" else "长按确定键：收藏歌单",
                                    color = c.muted,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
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
                        hasRecCards && firstRecFocus.attached -> up = firstRecFocus.requester
                        multiSource && selectedSourceAnchor?.attached == true -> up = selectedSourceAnchor.requester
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
                                isEntryTarget = !multiSource && !hasRecCards,
                                errorUp = upFromPlaylists,
                                playlistRetryFocus = playlistRetryFocus,
                                entryFocus = entryFocus,
                                miniFocus = miniFocus,
                                onRetry = { if (!loading) retryLoadPlaylists() },
                                onOpenConfig = { onOpenSourceConfig(selectedPlugin) },
                                onActionFocused = { requester ->
                                    lastFocusedWasPlaylist = false
                                    onFocused(requester)
                                },
                            )
                        }
                    }
                    playlists.isEmpty() -> {
                        item(key = "cloud-playlists-empty") {
                            LibraryCloudPlaylistsEmptyCard(
                                loading = loading,
                                isEntryTarget = !multiSource && !hasRecCards,
                                upModifier = upFromPlaylists,
                                playlistRetryFocus = playlistRetryFocus,
                                entryFocus = entryFocus,
                                miniFocus = miniFocus,
                                onReload = { if (!loading) retryLoadPlaylists() },
                                onActionFocused = { requester ->
                                    lastFocusedWasPlaylist = false
                                    onFocused(requester)
                                },
                            )
                        }
                    }
                    else -> {
                        itemsIndexed(playlistRows, key = { gridRowIndex, _ -> playlistRowKeys[gridRowIndex] }) { gridRowIndex, row ->
                            val listRowIndex = playlistRowOffset + gridRowIndex
                            Row(
                                rowLayout
                                    .then(if (flexGrid) Modifier.fillMaxWidth() else Modifier)
                                    .focusGroup(),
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
                                        cardWidth = sheetCardWidth,
                                        modifier = (if (flexGrid) Modifier.weight(1f) else Modifier)
                                            .keepFocusVisible()
                                            .focusRequester(cardFocus)
                                            .then(if (flatIndex == 0) Modifier.focusAnchor(firstPlaylistFocus) else Modifier)
                                            .then(
                                                if (flatIndex == 0 && !multiSource && !hasRecCards)
                                                    Modifier.focusAnchor(entryFocus)
                                                else Modifier
                                            )
                                            .then(if (gridRowIndex == 0) upFromPlaylists else Modifier)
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
                                if (flexGrid && row.size < cols) {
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
    }
    }
}
