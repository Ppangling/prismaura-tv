package tv.prism.ui.search

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import tv.prism.catalog.SearchEntity
import tv.prism.catalog.SearchSuggestion
import tv.prism.catalog.SearchSuggestions
import tv.prism.catalog.matchesSearchHistory
import tv.prism.library.LibraryState
import tv.prism.library.SavedSubject
import tv.prism.library.Song
import tv.prism.sources.CallPriority
import tv.prism.sources.Plugin
import tv.prism.sources.PluginWorkers
import tv.prism.sources.Plugins
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.PrismWidthClass
import tv.prism.ui.SearchViewModel
import tv.prism.ui.adaptiveSheetGridColumns
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.widgets.DynamicListFocusMemory
import tv.prism.ui.widgets.DynamicListFocusRecoveryEffect
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalListScrolling
import tv.prism.ui.widgets.LocalShellTabActive
import tv.prism.ui.widgets.rememberVerticalFocusSearch
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.uniqueComposeKeys

internal fun Modifier.downToSearchMiniSafely(
    mini: FocusRequester,
    enabled: Boolean = true,
): Modifier = if (!enabled) this else {
    onPreviewKeyEvent { event ->
        if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
            runCatching { mini.requestFocus() }.getOrDefault(false)
        } else false
    }.focusProperties { down = FocusRequester.Cancel }
}

internal data class SearchPageFocus(
    val nav: FocusRequester,
    val mini: FocusRequester,
    val input: FocusAnchor,
    val source: FocusAnchor,
    val chips: FocusAnchor,
    val results: FocusAnchor,
    val more: FocusAnchor,
    val list: LazyListState,
    val scope: CoroutineScope,
    val memory: MutableState<Triple<FocusRequester, Int, Int>?>,
    val detailFor: (String) -> FocusRequester,
    val trackFor: (String) -> FocusRequester,
    val registerTrack: (Song, FocusRequester) -> Unit,
    val onFocused: (FocusRequester) -> Unit,
)

internal data class SearchPageActions(
    val submit: (query: String, append: Boolean) -> Unit,
    val fallbackType: (String) -> Unit,
    val changeType: (type: String, focusResults: Boolean) -> Unit,
    val selectSource: (String?) -> Unit,
    val toggleSource: (String?) -> Unit,
    val cancelResultsFocus: () -> Unit,
    val fillOnPhone: (draft: String, onReturn: () -> Unit) -> Unit,
    val clearHistory: (String) -> Unit,
    val openRecentArtist: (Plugin, SavedSubject) -> Unit,
    val addSource: () -> Unit,
    val play: (Song) -> Unit,
    val showTrackMenu: (Song) -> Unit,
    val openEntity: (String, SearchEntity) -> Unit,
    val showEntityMenu: (String, SearchEntity, FocusRequester) -> Unit,
)

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun SearchPage(
    searchViewModel: SearchViewModel,
    plugins: Plugins,
    activePlugins: List<Plugin>,
    pluginSignature: String,
    libraryState: LibraryState,
    searchTypeOptions: List<Pair<String, String>>,
    searchHistory: Map<String, List<String>>,
    recentArtists: List<SavedSubject>,
    hotSearchCache: MutableMap<String, Pair<Long, List<SearchSuggestion>>>,
    busy: Boolean,
    taskBusy: Boolean = false,
    playerOpen: Boolean,
    navBarFocused: Boolean,
    focusSearchResults: Boolean,
    currentSongKey: String?,
    mvCapableIds: Set<String>,
    focus: SearchPageFocus,
    actions: SearchPageActions,
    searchNotice: String = "",
) {
    val actionBlocked = taskBusy
    val ui by searchViewModel.state.collectAsState()
    val (
        keyword,
        searchFiltersOpen,
        searchTerm,
        results,
        rawEntities,
        hasMore,
        searchType,
        searchSources) =
        ui
    val entities = remember(rawEntities, searchType, searchTerm) {
        if (tv.prism.ui.isShellvonArtistQuery(searchType, searchTerm)) {
            listOf(tv.prism.ui.shellvonSearchEntity()) + rawEntities
        } else rawEntities
    }
    val searchSuggestionsVisible =
        !busy && (keyword.isBlank() || keyword.trim() != searchTerm.trim())
    val pageScope = rememberCoroutineScope()
    val phoneFillFocus = remember { FocusAnchor() }
    val deviceProfile = LocalDeviceProfile.current
    val inputMode = LocalInputModeManager.current
    val tabActive = LocalShellTabActive.current
    val latestTabActive by rememberUpdatedState(tabActive)
    val inTouchMode = rememberInTouchMode()
    val latestInTouchMode by rememberUpdatedState(inTouchMode)
    fun shouldAutoFocus(): Boolean = latestTabActive && !latestInTouchMode
    var searchPageHasFocus by remember { mutableStateOf(false) }
    fun search(query: String, append: Boolean = false) = actions.submit(query, append)
    CompositionLocalProvider(LocalListScrolling provides { focus.list.isScrollInProgress }) {
        val viewport = LocalPrismViewport.current
        val shortSearchViewport = viewport.isShortHeight
        val carCompactLayout = shortSearchViewport && !viewport.isCompactBody
        val trackCols = 1
        val cols = when {
            viewport.isCompactBody -> 2
            carCompactLayout -> 4
            viewport.isExpandedWidth -> 6
            else -> adaptiveSheetGridColumns(viewport.pageBodyWidth).coerceIn(3, 5)
        }
        val currentTrackCols by rememberUpdatedState(trackCols)
        val currentCols by rememberUpdatedState(cols)
        val suggestionCols = when (viewport.widthClass) {
            PrismWidthClass.Compact -> 1
            PrismWidthClass.Medium -> 2
            PrismWidthClass.Expanded -> 3
        }
        Column(Modifier.fillMaxSize().onFocusChanged { searchPageHasFocus = it.hasFocus }.focusGroup()) {
            val focusScope = focus.scope
            val (searchRowLayout, focusSearchRow) = rememberVerticalFocusSearch()
            val localMusicMatches = remember(libraryState, searchTerm, searchType) {
                val term = searchTerm.trim()
                if (searchType != "music" || term.isEmpty()) emptyList()
                else {
                    val seen = HashSet<String>(64)
                    (libraryState.favorites.asSequence() +
                        libraryState.playlists.asSequence().flatMap { it.songs.asSequence() } +
                        libraryState.recent.asSequence())
                        .filter { seen.add(it.key) }
                        .filter { song ->
                            song.title.contains(term, ignoreCase = true) ||
                                song.artist.contains(term, ignoreCase = true) ||
                                song.album.contains(term, ignoreCase = true)
                        }
                        .take(10)
                        .toList()
                }
            }
            val favoriteKeys = remember(libraryState.favorites) {
                libraryState.favorites.mapTo(HashSet()) { it.key }
            }
            val displayMusicResults = remember(localMusicMatches, results, searchType) {
                if (searchType != "music" || localMusicMatches.isEmpty()) results
                else {
                    val localKeys = localMusicMatches.mapTo(HashSet()) { it.key }
                    localMusicMatches + results.filterNot { it.key in localKeys }
                }
            }
            val resultMotion = LocalAuraMotion.current
            val currentResultCount =
                if (searchType == "music") displayMusicResults.size else entities.size
            var moreFocused by
                remember(searchTerm, searchType, pluginSignature, searchSources) {
                    mutableStateOf(false)
                }
            var appendFromCount by
                remember(searchTerm, searchType, pluginSignature, searchSources) {
                    mutableIntStateOf(-1)
                }
            var countAtMoreFocus by
                remember(searchTerm, searchType, pluginSignature, searchSources) {
                    mutableIntStateOf(-1)
                }
            var pendingAppendFocusIndex by
                remember(searchTerm, searchType, pluginSignature, searchSources) {
                    mutableIntStateOf(-1)
                }
            val currentLocalCount by rememberUpdatedState(localMusicMatches.size)
            val displayMusicKeys = remember(displayMusicResults) {
                uniqueComposeKeys(displayMusicResults) { it.key }
            }
            val searchResultFocusMemory = remember(searchType, searchTerm, pluginSignature, searchSources) {
                DynamicListFocusMemory()
            }
            val currentSearchResultKeys = remember(searchType, displayMusicKeys, entities) {
                if (searchType == "music") displayMusicKeys
                else entities.map { searchEntityFocusKey(searchType, it) }
            }
            val showMore =
                hasMore || moreFocused || appendFromCount >= 0 || pendingAppendFocusIndex >= 0
            suspend fun focusResultAt(rawIndex: Int): Boolean {
                val total = if (searchType == "music") displayMusicResults.size else entities.size
                if (total <= 0) {
                    focus.input.requestIfAttached()
                    return false
                }
                val idx = rawIndex.coerceIn(0, total - 1)
                val rowIdx = if (searchType == "music") {
                    musicLazyRowIndex(idx, currentLocalCount, currentTrackCols)
                } else {
                    idx / currentCols
                }
                fun targetRequester(): FocusRequester =
                    if (searchType == "music") {
                        if (idx == 0) focus.results.requester
                        else focus.trackFor(displayMusicKeys.getOrElse(idx) { displayMusicResults[idx].key })
                    } else {
                        val entry = entities[idx]
                        focus.detailFor(searchEntityFocusKey(searchType, entry))
                    }
                return targetRequester().requestAfterScroll { focus.list.scrollToItem(rowIdx) }
            }
            fun focusLastResult() {
                val last = if (searchType == "music") displayMusicResults.lastIndex else entities.lastIndex
                if (last < 0) {
                    focus.input.requestIfAttached()
                    return
                }
                val target =
                    if (searchType == "music") {
                        if (last == 0) focus.results.requester
                        else focus.trackFor(displayMusicKeys.getOrElse(last) { displayMusicResults[last].key })
                    } else
                        entities[last].let {
                            focus.detailFor(searchEntityFocusKey(searchType, it))
                        }
                if (!focusSearchRow(Key.DirectionUp) { target }) {
                    focusScope.launch { focusResultAt(last) }
                }
            }
            // Keep the focused footer until focus has actually transferred to the new or last result.
            LaunchedEffect(appendFromCount, countAtMoreFocus, currentResultCount, busy, hasMore, moreFocused) {
                val baseline =
                    if (appendFromCount >= 0) appendFromCount
                    else if (moreFocused) countAtMoreFocus
                    else -1
                if (baseline >= 0 && currentResultCount > baseline) {
                    pendingAppendFocusIndex = baseline
                    appendFromCount = -1
                    countAtMoreFocus = -1
                } else if (
                    !busy &&
                        ((appendFromCount >= 0 && currentResultCount <= appendFromCount) ||
                            (!hasMore && moreFocused && pendingAppendFocusIndex < 0))
                ) {
                    pendingAppendFocusIndex = (currentResultCount - 1).coerceAtLeast(0)
                    appendFromCount = -1
                    countAtMoreFocus = -1
                }
            }
            LaunchedEffect(pendingAppendFocusIndex, playerOpen, tabActive) {
                val target = pendingAppendFocusIndex
                if (target < 0 || playerOpen || !tabActive) return@LaunchedEffect
                try {
                    if (shouldAutoFocus()) focusResultAt(target)
                } finally {
                    if (pendingAppendFocusIndex == target) {
                        pendingAppendFocusIndex = -1
                        moreFocused = false
                    }
                }
            }
            val moreEdges =
                Modifier.onFocusChanged {
                        moreFocused = it.isFocused
                        if (it.isFocused) {
                            if (countAtMoreFocus < 0) countAtMoreFocus = currentResultCount
                        } else if (pendingAppendFocusIndex < 0 && !(busy && appendFromCount >= 0)) {
                            // Preserve pending append handoff if the "load more" card leaves composition during page append.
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
                                focusScope.coroutineContext.cancelChildren()
                                if (searchType == "music") {
                                    focusLastResult()
                                    true
                                } else false
                            }
                            Key.DirectionDown -> {
                                val moved = runCatching { focus.mini.requestFocus() }.getOrDefault(false)
                                if (moved) {
                                    appendFromCount = -1
                                    countAtMoreFocus = -1
                                    pendingAppendFocusIndex = -1
                                    focusScope.coroutineContext.cancelChildren()
                                }
                                moved
                            }
                            Key.DirectionLeft, Key.DirectionRight -> {
                                appendFromCount = -1
                                countAtMoreFocus = -1
                                pendingAppendFocusIndex = -1
                                focusScope.coroutineContext.cancelChildren()
                                false
                            }
                            else -> false
                        }
                    }
                    .focusProperties { down = FocusRequester.Cancel }
            /* Pressing 搜索 is the end of typing. Leaving the IME up covers half the
               results you just asked for — the same mistake as opening a page and
               covering it with a dialog. */
            val ime = LocalSoftwareKeyboardController.current
            val firstSuggestionFocus = remember { FocusAnchor() }
            val clearHistoryFocus = remember { FocusAnchor() }
            // Source code/configuration and selection own the cache; each type has its own results.
            val cachePrefix = remember(pluginSignature, searchSources) {
                SearchSuggestions.hotPrefix(pluginSignature, searchSources)
            }
            var hotTerms by
                remember(pluginSignature, searchSources) {
                    val now = System.currentTimeMillis()
                    val seeded = buildMap<String, List<SearchSuggestion>> {
                        for ((typeId, _) in searchTypeOptions) {
                            hotSearchCache["$cachePrefix:$typeId"]
                                ?.takeIf { now - it.first in 0 until SearchSuggestions.HOT_TTL_MS }
                                ?.let { put(typeId, it.second) }
                        }
                    }
                    mutableStateOf(seeded)
                }
            var hotLoading by remember(pluginSignature, searchSources) { mutableStateOf(false) }
            var showHotSkeleton by remember(pluginSignature, searchSources, searchType) { mutableStateOf(false) }
            LaunchedEffect(hotLoading, searchType) {
                if (!hotLoading) {
                    showHotSkeleton = false
                } else {
                    delay(220)
                    if (hotLoading) showHotSkeleton = true
                }
            }
            val latestNavBarFocused by rememberUpdatedState(navBarFocused)
            val searchTabActive = LocalShellTabActive.current
            val searchContext = LocalContext.current
            LaunchedEffect(searchTabActive, pluginSignature, searchSources, searchType) {
                if (!searchTabActive) {
                    hotLoading = false
                    return@LaunchedEffect
                }
                if (hotTerms.containsKey(searchType)) {
                    hotLoading = false
                    return@LaunchedEffect
                }
                val type = searchType
                val cacheKey = "$cachePrefix:$type"
                hotSearchCache[cacheKey]
                    ?.takeIf { System.currentTimeMillis() - it.first in 0 until SearchSuggestions.HOT_TTL_MS }
                    ?.let {
                        hotTerms = hotTerms + (type to it.second)
                        hotLoading = false
                        return@LaunchedEffect
                    }
                if (latestNavBarFocused) {
                    // Defer network hot-search IPC while focus is still on the top bar so
                    // sweeping past 搜索 on the way to 我的/发现 fires 0 requests.
                    delay(320)
                }
                val providers =
                    activePlugins.filter {
                        it.capabilities.has("hotSearch") &&
                            (searchSources.isEmpty() || it.id in searchSources)
                    }
                hotLoading = providers.isNotEmpty()
                if (providers.isEmpty()) return@LaunchedEffect
                // Adaptive bounded parallelism: 1 on 2-worker TVs (keeps interactive worker free),
                // up to 2 on 3–4 worker devices. Stop dispatching once 4 non-empty sources respond
                // (so failed/empty earlier sources are automatically backfilled by later sources).
                // Already-dispatched single calls complete under NonCancellable and populate
                // hotSearchCache so tab switching never triggers PluginService.loadSandbox reloads
                // or throws away in-flight work.
                val maxConcurrency = PluginWorkers.backgroundConcurrency(searchContext).coerceAtMost(providers.size)
                val targetNonEmptySources = 4
                val nextIndex = AtomicInteger(0)
                val nonEmptySources = AtomicInteger(0)
                val received = mutableMapOf<String, List<SearchSuggestion>>()
                try {
                    val outerScope = this
                    coroutineScope {
                        repeat(maxConcurrency) {
                            launch {
                                while (outerScope.isActive && nonEmptySources.get() < targetNonEmptySources) {
                                    val idx = nextIndex.getAndIncrement()
                                    val plugin = providers.getOrNull(idx) ?: break
                                    val items = withContext(NonCancellable) {
                                        try {
                                            val result =
                                                plugins.client.call(
                                                    plugin.source,
                                                    plugin.variables,
                                                    "getHotSearch",
                                                    JSONArray().put(type),
                                                    plugin.id,
                                                    timeoutMs = 8_000L,
                                                    priority = CallPriority.BACKGROUND,
                                                ) as? JSONArray ?: JSONArray()
                                            SearchSuggestions.parse(result, plugin.displayName)
                                        } catch (_: Exception) {
                                            emptyList()
                                        }
                                    }
                                    if (items.isNotEmpty()) nonEmptySources.incrementAndGet()
                                    received[plugin.id] = items
                                    val lists = providers.mapNotNull { received[it.id] }
                                    val interleaved = buildList {
                                        for (index in 0 until (lists.maxOfOrNull { it.size } ?: 0)) {
                                            for (list in lists) list.getOrNull(index)?.let(::add)
                                        }
                                    }
                                    if (interleaved.isNotEmpty()) {
                                        hotTerms = hotTerms + (type to interleaved)
                                        hotSearchCache[cacheKey] = System.currentTimeMillis() to interleaved
                                        while (hotSearchCache.size > 16) {
                                            hotSearchCache.remove(hotSearchCache.keys.first())
                                        }
                                    }
                                }
                            }
                        }
                    }
                } finally {
                    hotLoading = false
                }
            }
            val visibleHot = hotTerms[searchType].orEmpty()
            val typeHistory = searchHistory[searchType].orEmpty()
            var localTermsState by remember(searchType) {
                val initial = if (keyword.isBlank()) {
                    val historyHead = typeHistory.asSequence().map { SearchSuggestion(it, badge = "历史") }.take(12).toList()
                    val libraryHead = SearchSuggestions.local(searchType, libraryState, "", limit = 12)
                    (historyHead + libraryHead)
                        .distinctBy { it.keyword.lowercase(java.util.Locale.ROOT) }
                        .take(12)
                } else emptyList()
                mutableStateOf(keyword to initial)
            }
            LaunchedEffect(keyword, typeHistory, libraryState, searchType) {
                val targetKeyword = keyword
                val computed = withContext(Dispatchers.Default) {
                    val ctx = currentCoroutineContext()
                    val matchedHistory = typeHistory
                        .asSequence()
                        .filter {
                            ctx.ensureActive()
                            targetKeyword.isBlank() || matchesSearchHistory(it, targetKeyword)
                        }
                        .map { SearchSuggestion(it, badge = "历史") }
                        .take(12)
                        .toList()
                    val libraryMatches = SearchSuggestions.local(
                        type = searchType,
                        library = libraryState,
                        query = targetKeyword,
                        limit = 12,
                        checkActive = { ctx.ensureActive() },
                    )
                    (matchedHistory + libraryMatches)
                        .distinctBy { it.keyword.lowercase(java.util.Locale.ROOT) }
                        .take(12)
                }
                localTermsState = targetKeyword to computed
            }
            val localTerms = if (localTermsState.first == keyword) localTermsState.second else emptyList()
            val availableSuggestions =
                remember(
                    keyword,
                    visibleHot,
                    localTerms,
                    recentArtists,
                    activePlugins,
                    searchSources,
                    searchType,
                ) {
                    val direct =
                        if (searchType == "artist")
                            recentArtists
                                .filter { artist ->
                                    activePlugins.any { it.id == artist.pluginId } &&
                                        (searchSources.isEmpty() ||
                                            artist.pluginId in searchSources) &&
                                        (keyword.isBlank() ||
                                            matchesSearchHistory(artist.title, keyword))
                                }
                                .map {
                                    SearchSuggestion(
                                        it.title,
                                        artwork = it.artwork,
                                        subtitle = it.sourceName,
                                        badge = "最近打开",
                                        artist = it,
                                    )
                                }
                        else emptyList()
                    val hotMatches = SearchSuggestions.matchHot(visibleHot, keyword)
                    val candidates = if (keyword.isBlank()) direct + hotMatches + localTerms
                        else hotMatches + direct + localTerms
                    candidates.distinctBy { it.keyword.lowercase(java.util.Locale.ROOT) }.take(12)
                }
            // Network arrivals must not replace the card currently under the remote.
            var pinnedSuggestions by
                remember(searchType, keyword, pluginSignature, searchSources) {
                    mutableStateOf<List<SearchSuggestion>?>(null)
                }
            val suggestionRows =
                remember(pinnedSuggestions, availableSuggestions) {
                    val pinned = pinnedSuggestions
                    if (pinned == null) availableSuggestions
                    else
                        (pinned +
                            availableSuggestions.filterNot { item ->
                                pinned.any { it.keyword.equals(item.keyword, ignoreCase = true) }
                            })
                            .take(12)
                }
            fun selectSuggestion(item: SearchSuggestion) {
                ime?.hide()
                if (shouldAutoFocus()) focus.input.requestIfAttached()
                val artist = item.artist
                val plugin = activePlugins.firstOrNull { it.id == artist?.pluginId }
                if (artist != null && plugin != null) actions.openRecentArtist(plugin, artist)
                else {
                    searchViewModel.editDraft(item.keyword)
                    if (!busy) search(item.keyword)
                }
            }
            val suggestionsVisible = searchSuggestionsVisible
            /* 下键总要落到真实节点：联想与结果都可能为空，逐个退让到迷你条。 */
            val searchContentFocus =
                when {
                    suggestionsVisible && firstSuggestionFocus.attached -> firstSuggestionFocus
                    focus.results.attached -> focus.results
                    focus.more.attached -> focus.more
                    firstSuggestionFocus.attached -> firstSuggestionFocus
                    else -> focus.results
                }
            val windowFocused = LocalWindowInfo.current.isWindowFocused
            var firstResultFocused by remember { mutableStateOf(false) }
            /* Unmounting the previous page (e.g. HomePage) transiently drops Compose focus onto TopNavigation
               before LazyColumn attaches row 0; allow one-shot reclaim when SearchPage mounted with focusSearchResults. */
            var reclaimNavOnMount by remember { mutableStateOf(focusSearchResults && !navBarFocused) }
            val blockedByNav = navBarFocused && !reclaimNavOnMount
            DynamicListFocusRecoveryEffect(
                itemKeys = currentSearchResultKeys,
                memory = searchResultFocusMemory,
                tabActive = tabActive,
                windowFocused = windowFocused,
                blocked = playerOpen || searchFiltersOpen || suggestionsVisible,
                shouldAutoFocus = ::shouldAutoFocus,
                hasHostFocus = { searchPageHasFocus },
                focusItem = { index, _ -> focusResultAt(index) },
                focusFallback = {
                    focus.results.requestIfAttached() || focus.input.requestIfAttached()
                },
            )
            LaunchedEffect(
                tabActive,
                windowFocused,
                focusSearchResults,
                busy,
                displayMusicResults.isNotEmpty(),
                entities.isNotEmpty(),
                hasMore,
                blockedByNav,
                searchFiltersOpen,
            ) {
                if (!tabActive || !windowFocused || !focusSearchResults || blockedByNav || playerOpen || searchFiltersOpen)
                    return@LaunchedEffect
                if (displayMusicResults.isEmpty() && entities.isEmpty() && busy) return@LaunchedEffect
                if (!shouldAutoFocus()) {
                    if (displayMusicResults.isNotEmpty() || entities.isNotEmpty() || hasMore) {
                        focus.list.scrollToItem(0)
                    }
                    reclaimNavOnMount = false
                    actions.cancelResultsFocus()
                    return@LaunchedEffect
                }
                inputMode.requestKeyboardModeIfRemote(deviceProfile)
                if (displayMusicResults.isNotEmpty() || entities.isNotEmpty() || hasMore) {
                    focus.list.scrollToItem(0)
                    /* 首条可能同帧还没挂上；确认焦点真落到结果首行后再清标记，失败退回输入框。 */
                    repeat(16) {
                        withFrameNanos {}
                        if (!shouldAutoFocus()) {
                            reclaimNavOnMount = false
                            actions.cancelResultsFocus()
                            return@LaunchedEffect
                        }
                        inputMode.requestKeyboardModeIfRemote(deviceProfile)
                        if (focus.results.requestIfAttached()) {
                            withFrameNanos {}
                            if (firstResultFocused) {
                                reclaimNavOnMount = false
                                actions.cancelResultsFocus()
                                return@LaunchedEffect
                            }
                        }
                    }
                    focus.input.requestIfAttached()
                } else {
                    withFrameNanos {}
                    focus.input.requestIfAttached()
                }
                reclaimNavOnMount = false
                actions.cancelResultsFocus()
            }
            /* Only offer types some enabled source can answer. A type that every
               source ignores would always land on an empty list. */
            LaunchedEffect(searchTypeOptions, searchType) {
                if (searchTypeOptions.none { it.first == searchType }) {
                    actions.fallbackType(searchTypeOptions.firstOrNull()?.first ?: "music")
                }
            }
            /* 输入框下行落到当前激活的 tab 而不是第一个：进入 tab 行本身不切换
               类型，横向移动才实时切换。
               锚点按类型常驻：`searchTypeOptions` 会随启用音源的能力变化，
               若跟着它重建 FocusRequester，旧节点释放后结果行还握着旧值，
               按键时 Compose 会抛「FocusRequester is not initialized」。 */
            val chipAnchors = remember { mutableMapOf<String, FocusAnchor>() }
            fun chipAnchor(type: String): FocusAnchor = chipAnchors.getOrPut(type) { FocusAnchor() }
            fun chipRequester(type: String): FocusRequester? =
                chipAnchor(type).takeIf { it.attached }?.requester
            /* 结果首行锚点随滚动被回收后 down 边消失，几何搜索会把焦点带到
               同排右侧（音源入口）或任意卡片；按 down 时先滚回页首再点名。 */
            fun revealOnDown(target: FocusAnchor): Modifier =
                Modifier.onPreviewKeyEvent { event ->
                    if (
                        !viewport.imeOpen &&
                            event.type == KeyEventType.KeyDown &&
                            event.key == Key.DirectionDown &&
                            !target.attached
                    ) {
                        focusScope.coroutineContext.cancelChildren()
                        focusScope.launch {
                            val reached =
                                target.requester.requestAfterScroll {
                                    if (
                                        !suggestionsVisible &&
                                            (displayMusicResults.isNotEmpty() || entities.isNotEmpty())
                                    )
                                        focus.list.scrollToItem(0)
                                }
                            /* 迷你条是这一屏最后的落点，它总在。 */
                            if (
                                !reached &&
                                    !runCatching { focus.mini.requestFocus() }.getOrDefault(false)
                            ) {
                                focus.input.requestIfAttached()
                            }
                        }
                        true
                    } else false
                }
            // Keep the column across rows; the last row exits to the footer or mini player.
            fun stepRows(
                index: Int,
                unit: Int,
                total: Int,
                requester: (Int) -> FocusRequester,
            ): Modifier =
                Modifier.onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    val delta =
                        when (event.key) {
                            Key.DirectionUp -> -1
                            Key.DirectionDown -> 1
                            else -> return@onPreviewKeyEvent false
                        }
                    val nextRow = index / unit + delta
                    if (nextRow < 0) return@onPreviewKeyEvent false
                    if (nextRow > (total - 1) / unit) {
                        return@onPreviewKeyEvent focusSearchRow(Key.DirectionDown) {
                            if (unit == 1 && showMore) focus.more.requester else focus.mini
                        }
                    }
                    val next = (nextRow * unit + index % unit).coerceAtMost(total - 1)
                    focusScope.coroutineContext.cancelChildren()
                    if (unit > 1) {
                        if (!runCatching { requester(next).requestFocus() }.getOrDefault(false)) {
                            focusScope.launch {
                                requester(next).requestAfterScroll { focus.list.scrollToItem(nextRow) }
                            }
                        }
                        true
                    } else focusSearchRow(event.key) { requester(next) }
                }

            // Step cleanly across 1-col or 2-col music rows (including local/online split rows).
            fun stepMusicRows(
                visualRow: Int,
                column: Int,
                visualRows: List<List<Int>>,
                requester: (Int) -> FocusRequester,
            ): Modifier =
                Modifier.onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    val delta =
                        when (event.key) {
                            Key.DirectionUp -> -1
                            Key.DirectionDown -> 1
                            else -> return@onPreviewKeyEvent false
                        }
                    val targetRowIdx = visualRow + delta
                    if (targetRowIdx < 0) return@onPreviewKeyEvent false
                    if (targetRowIdx > visualRows.lastIndex) {
                        return@onPreviewKeyEvent focusSearchRow(Key.DirectionDown) {
                            if (showMore) focus.more.requester else focus.mini
                        }
                    }
                    val targetRow = visualRows[targetRowIdx]
                    val nextSongIdx = targetRow[column.coerceAtMost(targetRow.lastIndex)]
                    val lazyIdx = musicLazyRowIndex(nextSongIdx, currentLocalCount, currentTrackCols)
                    focusScope.coroutineContext.cancelChildren()
                    if (currentTrackCols > 1) {
                        if (!runCatching { requester(nextSongIdx).requestFocus() }.getOrDefault(false)) {
                            focusScope.launch {
                                requester(nextSongIdx).requestAfterScroll { focus.list.scrollToItem(lazyIdx) }
                            }
                        }
                        true
                    } else {
                        focusSearchRow(event.key) { requester(nextSongIdx) }
                    }
                }

            val scopedPlugins = remember(activePlugins, searchSources) {
                activePlugins.filter { searchSources.isEmpty() || it.id in searchSources }
            }
            val hasSourceFilter = remember(activePlugins, scopedPlugins, searchSources) {
                searchSources.isNotEmpty() && scopedPlugins.size < activePlugins.size
            }
            val typeCapablePlugins = remember(scopedPlugins, searchType) {
                scopedPlugins.filter { it.supportsSearchType(searchType) }
            }
            val activeTypeLabel = searchTypeLabel(searchType, searchTypeOptions)
            val unsupportedTypeNote = remember(searchType, typeCapablePlugins, activeTypeLabel) {
                if (searchType != "music" && typeCapablePlugins.isEmpty()) {
                    "当前范围仅支持查找本机$activeTypeLabel"
                } else ""
            }
            val resultSourceSummary = remember(scopedPlugins, typeCapablePlugins, searchType, activeTypeLabel) {
                when {
                    searchType == "music" && scopedPlugins.isEmpty() -> "本机内容"
                    searchType != "music" && typeCapablePlugins.isEmpty() -> "本机内容"
                    searchType != "music" && typeCapablePlugins.size < scopedPlugins.size ->
                        "${typeCapablePlugins.size} 个音源可搜$activeTypeLabel"
                    else -> {
                        val shown = if (searchType == "music") scopedPlugins else typeCapablePlugins
                        when {
                            shown.isEmpty() -> "本机内容"
                            shown.size > 2 -> "${shown.size} 个音源"
                            else -> shown.joinToString(" · ") { it.displayName }
                        }
                    }
                }
            }
            val localRecentSongs = remember(libraryState) {
                (libraryState.recent.ifEmpty { libraryState.favorites }).take(5)
            }
            val localRecentItems = remember(searchType, recentArtists, activePlugins, searchSources, libraryState) {
                val directArtists = if (searchType == "artist") {
                    recentArtists
                        .filter { artist ->
                            activePlugins.any { it.id == artist.pluginId } &&
                                (searchSources.isEmpty() || artist.pluginId in searchSources)
                        }
                        .map {
                            SearchSuggestion(
                                title = it.title,
                                artwork = it.artwork,
                                subtitle = it.sourceName,
                                badge = "最近打开",
                                artist = it,
                            )
                        }
                } else emptyList()
                val libraryLocal = SearchSuggestions.local(searchType, libraryState, "", limit = 5)
                (directArtists + libraryLocal)
                    .distinctBy { it.keyword.lowercase(java.util.Locale.ROOT) }
                    .take(5)
            }
            fun applySearchSources(next: Set<String>) {
                if (next == searchSources) return
                when {
                    next.isEmpty() -> actions.selectSource(null)
                    next.size == 1 -> actions.selectSource(next.first())
                    else -> {
                        val lastId = next.last()
                        searchViewModel.setSources(next - lastId)
                        actions.toggleSource(lastId)
                    }
                }
            }

            val filterReturnAnchor =
                if (viewport.isCompactBody && chipAnchor(searchType).attached) chipAnchor(searchType)
                else focus.input
            val scrollFiltersWithSuggestions =
                suggestionsVisible && shortSearchViewport && viewport.isCompactBody
            val renderSearchInputAndFilters: @Composable (Boolean, Boolean) -> Unit = { incInput, incFilters ->
                SearchInputAndFilters(
                    keyword = keyword,
                    busy = busy,
                    actionBlocked = actionBlocked,
                    searchFiltersOpen = searchFiltersOpen,
                    searchType = searchType,
                    searchSources = searchSources,
                    searchTypeOptions = searchTypeOptions,
                    activePlugins = activePlugins,
                    focus = focus,
                    searchContentFocus = searchContentFocus,
                    clearHistoryFocus = clearHistoryFocus,
                    phoneFillFocus = phoneFillFocus,
                    pageScope = pageScope,
                    ime = ime,
                    resultMotion = resultMotion,
                    shouldAutoFocus = ::shouldAutoFocus,
                    chipAnchor = ::chipAnchor,
                    chipRequester = ::chipRequester,
                    revealOnDown = ::revealOnDown,
                    onEditDraft = searchViewModel::editDraft,
                    onShowFilters = searchViewModel::showFilters,
                    onSubmitSearch = { search(it) },
                    actions = actions,
                    includeInput = incInput,
                    includeFilters = incFilters,
                    compactFilters = shortSearchViewport && !suggestionsVisible,
                    onApplySources = ::applySearchSources,
                    currentDraft = { searchViewModel.state.value.draft },
                )
            }

            renderSearchInputAndFilters(true, !scrollFiltersWithSuggestions)

            if (suggestionsVisible) {
                SearchSuggestionsSection(
                    keyword = keyword,
                    searchType = searchType,
                    searchTypeOptions = searchTypeOptions,
                    suggestionCols = suggestionCols,
                    availableSuggestions = availableSuggestions,
                    suggestionRows = suggestionRows,
                    pinnedSuggestions = pinnedSuggestions,
                    onPinnedSuggestionsChange = { pinnedSuggestions = it },
                    typeHistory = typeHistory,
                    recentArtists = recentArtists,
                    hotLoading = hotLoading,
                    showHotSkeleton = showHotSkeleton,
                    focus = focus,
                    firstSuggestionFocus = firstSuggestionFocus,
                    clearHistoryFocus = clearHistoryFocus,
                    filterReturnAnchor = filterReturnAnchor,
                    searchContentFocus = searchContentFocus,
                    chipAnchor = ::chipAnchor,
                    onSelectSuggestion = ::selectSuggestion,
                    onClearHistory = actions.clearHistory,
                    shortViewport = shortSearchViewport,
                    filtersHeader = if (scrollFiltersWithSuggestions) {
                        { renderSearchInputAndFilters(false, true) }
                    } else null,
                    hotSuggestions = visibleHot,
                    localRecentSongs = localRecentSongs,
                    localRecentItems = localRecentItems,
                    hasOnlineSources = scopedPlugins.isNotEmpty(),
                    unsupportedTypeNote = unsupportedTypeNote,
                    currentSongKey = currentSongKey,
                    favoriteKeys = favoriteKeys,
                    mvCapableIds = mvCapableIds,
                    onPlaySong = actions.play,
                    onTrackMenu = actions.showTrackMenu,
                )
            } else {
                SearchResults(
                    SearchResultsState(
                        searchType,
                        keyword,
                        displayMusicResults,
                        localMusicMatches.size,
                        entities,
                        busy,
                        hasMore,
                        showMore,
                        currentSongKey,
                        mvCapableIds,
                        favoriteKeys,
                        failureSummary = ui.failureSummary,
                        showDuration = !viewport.isCompactBody && displayMusicResults.any { it.durationSeconds > 0 },
                        progressNotice = searchNotice,
                        typeLabel = activeTypeLabel,
                        sourceSummary = resultSourceSummary,
                        hasSourceFilter = hasSourceFilter,
                        unsupportedTypeHint = if (unsupportedTypeNote.isNotBlank()) {
                            "所选音源不支持此类型，仅查找本机内容。"
                        } else "",
                    ),
                    SearchResultsFocus(
                        focus.list,
                        focus.results,
                        focus.more,
                        filterReturnAnchor,
                        focus.input,
                        searchRowLayout,
                        moreEdges,
                        focus.detailFor,
                        focus.trackFor,
                        ::stepRows,
                        ::stepMusicRows,
                        focus.memory,
                        focus.registerTrack,
                        onEntryFocusChanged = { firstResultFocused = it },
                        onResultFocused = searchResultFocusMemory::onFocused,
                    ),
                    onPlay = actions.play,
                    onTrackMenu = actions.showTrackMenu,
                    onOpenEntity = { actions.openEntity(searchType, it) },
                    onEntityMenu = { entity, requester ->
                        actions.showEntityMenu(searchType, entity, requester)
                    },
                    onLoadMore = {
                        if (!busy && hasMore) {
                            appendFromCount = currentResultCount
                            actions.cancelResultsFocus()
                            search(searchTerm, append = true)
                        }
                    },
                    onRetry = {
                        if (!busy && keyword.isNotBlank()) {
                            if (shouldAutoFocus()) focus.input.requestIfAttached()
                            search(keyword, append = false)
                        }
                    },
                    columns = cols,
                    trackColumns = trackCols,
                    carHorizontalCards = carCompactLayout,
                    hideStatusBar = carCompactLayout,
                    onClearKeyword = {
                        searchViewModel.setTerm("")
                        searchViewModel.editDraft("")
                        searchViewModel.clearResults()
                        actions.cancelResultsFocus()
                        if (shouldAutoFocus()) {
                            pageScope.launch {
                                repeat(2) { withFrameNanos {} }
                                focus.input.requestIfAttached()
                            }
                        }
                    },
                    onResetSourceFilter = {
                        if (shouldAutoFocus()) focus.input.requestIfAttached()
                        actions.selectSource(null)
                    },
                )
            }
        }
    }
}
