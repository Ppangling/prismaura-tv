package tv.prism.ui.search

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import tv.prism.catalog.SearchEntity
import tv.prism.catalog.SearchSuggestion
import tv.prism.catalog.SearchSuggestions
import tv.prism.catalog.matchesSearchHistory
import tv.prism.library.LibraryState
import tv.prism.library.SavedSubject
import tv.prism.library.Song
import tv.prism.sources.Plugin
import tv.prism.sources.Plugins
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.PrismWidthClass
import tv.prism.ui.SearchViewModel
import tv.prism.ui.adaptiveSheetGridColumns
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalListScrolling
import tv.prism.ui.widgets.rememberVerticalFocusSearch
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.requestIfAttached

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
    val useMusicType: () -> Unit,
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
    val inTouchMode = rememberInTouchMode()
    val latestInTouchMode by rememberUpdatedState(inTouchMode)
    fun shouldAutoFocus(): Boolean = !latestInTouchMode
    fun search(query: String, append: Boolean = false) = actions.submit(query, append)
    CompositionLocalProvider(LocalListScrolling provides { focus.list.isScrollInProgress }) {
        val viewport = LocalPrismViewport.current
        val cols = adaptiveSheetGridColumns(viewport.pageBodyWidth)
        val currentCols by rememberUpdatedState(cols)
        val suggestionCols = when (viewport.widthClass) {
            PrismWidthClass.Compact -> 1
            PrismWidthClass.Medium -> 2
            PrismWidthClass.Expanded -> 3
        }
        val shortSearchViewport = viewport.isShortHeight
        Column(Modifier.fillMaxSize()) {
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
            val showMore =
                hasMore || moreFocused || appendFromCount >= 0 || pendingAppendFocusIndex >= 0
            suspend fun focusResultAt(rawIndex: Int): Boolean {
                val total = if (searchType == "music") displayMusicResults.size else entities.size
                if (total <= 0) {
                    focus.input.requestIfAttached()
                    return false
                }
                val idx = rawIndex.coerceIn(0, total - 1)
                val rowIdx = if (searchType == "music") idx else idx / currentCols
                fun targetRequester(): FocusRequester =
                    if (searchType == "music") {
                        if (idx == 0) focus.results.requester
                        else focus.trackFor(displayMusicResults[idx].key)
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
                        else focus.trackFor(displayMusicResults[last].key)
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
            LaunchedEffect(pendingAppendFocusIndex, playerOpen) {
                val target = pendingAppendFocusIndex
                if (target < 0 || playerOpen) return@LaunchedEffect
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
                        } else if (!busy && appendFromCount < 0 && pendingAppendFocusIndex < 0) {
                            countAtMoreFocus = -1
                        }
                    }
                    .onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp) {
                            appendFromCount = -1
                            countAtMoreFocus = -1
                            pendingAppendFocusIndex = -1
                            focusScope.coroutineContext.cancelChildren()
                            if (searchType == "music") {
                                focusLastResult()
                                true
                            } else false
                        } else false
                    }
                    .focusProperties { down = focus.mini }
            /* Pressing 搜索 is the end of typing. Leaving the IME up covers half the
               results you just asked for — the same mistake as opening a page and
               covering it with a dialog. */
            val ime = LocalSoftwareKeyboardController.current
            val firstSuggestionFocus = remember { FocusAnchor() }
            val clearHistoryFocus = remember { FocusAnchor() }
            // Source code/configuration and selection own the cache; each type has its own results.
            val cachePrefix = remember(pluginSignature, searchSources) {
                "${pluginSignature.hashCode()}:${searchSources.sorted()}"
            }
            var hotTerms by
                remember(pluginSignature, searchSources) {
                    val now = System.currentTimeMillis()
                    val seeded = buildMap<String, List<SearchSuggestion>> {
                        for ((typeId, _) in searchTypeOptions) {
                            hotSearchCache["$cachePrefix:$typeId"]
                                ?.takeIf { now - it.first in 0 until 10 * 60_000 }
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
            LaunchedEffect(pluginSignature, searchSources, searchType) {
                if (hotTerms.containsKey(searchType)) {
                    hotLoading = false
                    return@LaunchedEffect
                }
                val type = searchType
                val cacheKey = "$cachePrefix:$type"
                hotSearchCache[cacheKey]
                    ?.takeIf { System.currentTimeMillis() - it.first in 0 until 10 * 60_000 }
                    ?.let {
                        hotTerms = hotTerms + (type to it.second)
                        hotLoading = false
                        return@LaunchedEffect
                    }
                if (latestNavBarFocused) {
                    // Defer network hot-search IPC slightly while focus is still on the top bar so
                    // sweeping past 搜索 on the way to 我的 does not fire wasted plugin calls.
                    delay(140)
                }
                val providers =
                    activePlugins
                        .filter {
                            it.capabilities.has("hotSearch") &&
                                (searchSources.isEmpty() || it.id in searchSources)
                        }
                hotLoading = providers.isNotEmpty()
                try {
                    val received = mutableMapOf<String, List<SearchSuggestion>>()
                    coroutineScope {
                        providers
                            .map { plugin ->
                                async {
                                    val items =
                                        try {
                                            val result =
                                                withTimeout(8000) {
                                                    plugins.client.call(
                                                        plugin.source,
                                                        plugin.variables,
                                                        "getHotSearch",
                                                        JSONArray().put(type),
                                                        plugin.id,
                                                    )
                                                }
                                                    as? JSONArray ?: JSONArray()
                                            SearchSuggestions.parse(result, plugin.displayName)
                                        } catch (
                                            e: kotlinx.coroutines.TimeoutCancellationException) {
                                            emptyList()
                                        } catch (e: kotlinx.coroutines.CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            emptyList()
                                        }
                                    received[plugin.id] = items
                                    val lists = providers.mapNotNull { received[it.id] }
                                    val interleaved = buildList {
                                        for (index in 0 until (lists.maxOfOrNull { it.size } ?: 0)) {
                                            for (list in lists) list.getOrNull(index)?.let(::add)
                                        }
                                    }
                                    hotTerms = hotTerms + (type to interleaved)
                                }
                            }
                            .awaitAll()
                    }
                    val terms = hotTerms[type].orEmpty()
                    if (terms.isNotEmpty())
                        hotSearchCache[cacheKey] = System.currentTimeMillis() to terms
                    while (hotSearchCache.size > 16) hotSearchCache.remove(
                        hotSearchCache.keys.first()
                    )
                } finally {
                    hotLoading = false
                }
            }
            val visibleHot = hotTerms[searchType].orEmpty()
            val typeHistory = searchHistory[searchType].orEmpty()
            val localTerms =
                remember(keyword, searchHistory, libraryState, searchType) {
                    val matchedHistory = typeHistory
                        .asSequence()
                        .filter { keyword.isBlank() || matchesSearchHistory(it, keyword) }
                        .map { SearchSuggestion(it, badge = "历史") }
                        .take(12)
                        .toList()
                    val libraryMatches = SearchSuggestions.local(searchType, libraryState, keyword, limit = 12)
                    (matchedHistory + libraryMatches)
                        .distinctBy { it.keyword.lowercase(java.util.Locale.ROOT) }
                        .take(12)
                }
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
            LaunchedEffect(
                windowFocused,
                focusSearchResults,
                busy,
                displayMusicResults.isNotEmpty(),
                entities.isNotEmpty(),
                hasMore,
                blockedByNav,
                searchFiltersOpen,
            ) {
                if (!windowFocused || !focusSearchResults || blockedByNav || playerOpen || searchFiltersOpen)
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
            LaunchedEffect(searchTypeOptions) {
                if (searchTypeOptions.none { it.first == searchType }) actions.useMusicType()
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
                                    !runCatching {
                                            focus.mini.requestFocus()
                                            true
                                        }
                                        .getOrDefault(false)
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

            val filterReturnAnchor =
                if (searchFiltersOpen) focus.chips else chipAnchor(searchType)
            val scrollFiltersWithSuggestions = suggestionsVisible && shortSearchViewport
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
                        focus.memory,
                        focus.registerTrack,
                        onEntryFocusChanged = { firstResultFocused = it },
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
                            search(keyword, append = false)
                        }
                    },
                    columns = cols,
                    hideTrackHeader = shortSearchViewport,
                )
            }
        }
    }
}
