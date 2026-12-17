package tv.prism.ui.library

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tv.prism.library.MusicPlaylist
import tv.prism.library.SavedSubject
import tv.prism.library.Song
import tv.prism.sources.AccountFeedType
import tv.prism.sources.AccountPlaylistItem
import tv.prism.sources.Plugin
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.LocalShellTabActive
import tv.prism.ui.widgets.ActiveInputSession
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Input
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalMiniPlayerClearance
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PhoneFillButton
import tv.prism.ui.widgets.PrismEmptyState
import tv.prism.ui.widgets.PrismTrackHeader
import tv.prism.ui.widgets.PrismTrackRow
import tv.prism.ui.widgets.downTo
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.uniqueComposeKeys
import tv.prism.ui.widgets.upTo
import tv.prism.ui.widgets.viewportScrollFade

internal data class LibraryPageFocus(
    val nav: FocusRequester,
    val mini: FocusRequester,
    val content: FocusAnchor,
    val header: FocusAnchor,
    val back: FocusAnchor,
    val empty: FocusAnchor,
    val playAll: FocusAnchor,
    val importPlaylist: FocusAnchor,
    val batchConfirm: FocusAnchor,
    val tabs: Map<String, FocusAnchor>,
    val playlists: LazyListState,
    val songs: LazyListState,
    val subjects: LazyListState,
    val cloud: LazyListState,
    val detailFor: (String) -> FocusRequester,
    val trackFor: (String) -> FocusRequester,
    val onFocused: (FocusRequester) -> Unit,
    val onCloudFocusRow: (FocusRequester, Int) -> Unit = { _, _ -> },
    val registerPlaylist: (MusicPlaylist, FocusRequester) -> Unit,
    val registerTrack: (Song, FocusRequester) -> Unit,
    val canAutoFocus: () -> Boolean = { true },
    val playerOpen: Boolean = false,
    val onAutoFocusDone: () -> Unit = {},
)

internal data class LibraryPageActions(
    val playSong: (Song) -> Unit,
    val playAll: (List<Song>) -> Unit,
    val playCollectionAt: ((songs: List<Song>, startIndex: Int, collectionId: String) -> Unit)? = null,
    val resolveCollectionResume: ((collectionId: String, songs: List<Song>) -> Int?)? = null,
    val openSubject: (SavedSubject) -> Unit,
    val openPlaylist: (String) -> Unit,
    val closePlaylist: () -> Unit,
    val importPlaylist: (FocusRequester) -> Unit,
    val fillOnPhone: (field: String, query: String, onReturn: () -> Unit, onQuery: (String) -> Unit) -> Unit,
    val discover: () -> Unit,
    val enterManage: () -> Unit,
    val exitManage: () -> Unit,
    val onBack: () -> Unit,
    val confirmSelection: () -> Unit,
    val showListMenu: (FocusRequester) -> Unit,
    val showTrackMenu: (Song, String, FocusRequester?, String?) -> Unit,
    val showSubjectMenu: (SavedSubject, FocusRequester) -> Unit,
    val showPlaylistMenu: (MusicPlaylist, FocusRequester) -> Unit,
    val onOpenCloudLogin: () -> Unit = {},
    val onOpenCloudSourceConfig: (Plugin) -> Unit = {},
    val onOpenCloudFeed: (Plugin, AccountFeedType, String) -> Unit = { _, _, _ -> },
    val onOpenCloudPlaylist: (Plugin, AccountPlaylistItem, String) -> Unit = { _, _, _ -> },
    val onCloudPlaylistMenu: (Plugin, AccountPlaylistItem, FocusRequester) -> Unit = { _, _, _ -> },
    val playShuffle: ((List<Song>) -> Unit)? = null,
    val createPlaylist: ((FocusRequester) -> Unit)? = null,
    val onManageCloudAccounts: (() -> Unit)? = null,
    val searchForType: (type: String, query: String) -> Unit,
)

internal fun Modifier.downToMiniSafely(
    mini: FocusRequester,
    enabled: Boolean = true,
    cancelWhenUnavailable: Boolean = true,
): Modifier = if (!enabled) this else {
    onPreviewKeyEvent { event ->
        if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
            runCatching { mini.requestFocus() }.getOrDefault(false)
        } else false
    }.let { mod ->
        if (cancelWhenUnavailable) mod.focusProperties { down = FocusRequester.Cancel } else mod
    }
}

/**
 * Intercepts D-pad Down when the target list is non-empty but its index-0 anchor is currently
 * scrolled off-screen or still laying out, preventing focus from skipping past the list to mini bar.
 */
internal fun Modifier.downToListOrMini(
    hasContent: Boolean,
    contentAttached: Boolean,
    onFocusContent: () -> Boolean,
    mini: FocusRequester,
    enabled: Boolean = true,
): Modifier = if (!enabled) this else {
    onPreviewKeyEvent { event ->
        if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
            when {
                contentAttached -> false
                hasContent -> onFocusContent()
                else -> runCatching { mini.requestFocus() }.getOrDefault(false)
            }
        } else false
    }
}

/**
 * Focuses the list's index-0 anchor if attached, otherwise focuses the first currently visible
 * item in [listState], or scrolls back to top and focuses [entry] once laid out.
 */
internal fun focusLibraryCategoryContent(
    entry: FocusAnchor,
    listState: LazyListState,
    hasContent: Boolean,
    scope: kotlinx.coroutines.CoroutineScope,
    showingCloud: Boolean,
    showingSubjects: Boolean,
    showingPlaylists: Boolean,
    activeCols: Int,
    matches: List<Song>?,
    subjectMatches: List<SavedSubject>?,
    playlistMatches: List<MusicPlaylist>?,
    sheetMatches: List<SavedSubject>?,
    trackFor: (String) -> FocusRequester,
    detailFor: (String) -> FocusRequester,
): Boolean {
    if (entry.requestIfAttached()) return true
    if (!hasContent) return false
    val matchKeys = if (!showingSubjects && !showingPlaylists && !showingCloud) {
        uniqueComposeKeys(matches.orEmpty()) { it.key }
    } else emptyList()
    for (info in listState.layoutInfo.visibleItemsInfo) {
        val visibleIndex = info.index
        val target = when {
            showingSubjects -> subjectMatches.orEmpty().getOrNull(visibleIndex * activeCols)?.let { detailFor("subject:${it.key}") }
            showingPlaylists -> {
                val localRows = (playlistMatches.orEmpty().size + activeCols - 1) / activeCols
                if (visibleIndex < localRows) {
                    playlistMatches.orEmpty().getOrNull(visibleIndex * activeCols)?.let { detailFor("playlist:${it.id}") }
                } else {
                    sheetMatches.orEmpty().getOrNull((visibleIndex - localRows - 1) * activeCols)?.let { detailFor("sheet:${it.key}") }
                }
            }
            showingCloud -> null
            else -> matchKeys.getOrNull(visibleIndex)?.let(trackFor)
        } ?: continue
        if (runCatching { target.requestFocus() }.getOrDefault(false)) return true
    }
    scope.launch {
        entry.requester.requestAfterScroll { listState.scrollToItem(0) }
    }
    return true
}

@Composable
internal fun ColumnScope.LibraryTrackList(
    songs: List<Song>,
    highlight: String,
    filterInput: FocusAnchor?,
    managing: Boolean,
    selectedKeys: Set<String>,
    allSelected: Boolean = false,
    onToggleSelectAll: (() -> Unit)? = null,
    currentSongKey: String?,
    mvCapableIds: Set<String>,
    favoriteKeys: Set<String> = emptySet(),
    emptyMessage: String,
    emptyAction: (() -> Unit)?,
    emptyActionEdges: Modifier,
    listState: LazyListState,
    entry: FocusAnchor,
    tab: FocusAnchor?,
    header: FocusAnchor,
    trackFocus: (String) -> FocusRequester,
    onFocus: (FocusRequester) -> Unit,
    registerTrack: (Song, FocusRequester) -> Unit,
    onPick: (Song) -> Unit,
    onMenu: (Song, FocusRequester, String) -> Unit,
    leftFocus: FocusAnchor? = null,
    upFocus: FocusAnchor? = null,
    emptyActionLabel: String = "去发现",
    emptyIcon: String? = null,
    emptySubtitle: String = "",
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val selectAllAnchor = remember { FocusAnchor() }
    if (songs.isEmpty()) {
        if (viewport.isShortHeight) {
            val revealSpec = rememberEdgeBringIntoViewSpec(12.dp)
            @OptIn(ExperimentalFoundationApi::class)
            CompositionLocalProvider(
                LocalBringIntoViewSpec provides revealSpec,
                LocalFocusRevealInScroll provides true,
            ) {
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = LocalMiniPlayerClearance.current),
                ) {
                    PrismEmptyState(
                        hint = emptyMessage,
                        action = emptyActionLabel,
                        onAction = emptyAction,
                        actionModifier = emptyActionEdges.keepFocusVisible(),
                        centered = true,
                        icon = null,
                        subtitle = if (emptyAction != null) "" else emptySubtitle,
                    )
                }
            }
        } else {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                PrismEmptyState(
                    hint = emptyMessage,
                    action = emptyActionLabel,
                    onAction = emptyAction,
                    actionModifier = emptyActionEdges,
                    centered = true,
                    icon = emptyIcon,
                    subtitle = emptySubtitle,
                )
            }
        }
    } else {
        Spacer(Modifier.height(if (viewport.isShortHeight) 2.dp else 8.dp))
        val showLibraryDuration = remember(viewport.isCompactBody, songs) {
            !viewport.isCompactBody && songs.any { it.durationSeconds > 0 }
        }
        val showTrackHeader = !(viewport.isShortHeight && viewport.isCompactBody && managing)
        if (showTrackHeader) {
            PrismTrackHeader(
                managing = managing,
                showDuration = showLibraryDuration,
                allSelected = allSelected,
                onToggleSelectAll = if (managing) onToggleSelectAll else null,
                selectAllModifier = Modifier
                    .focusAnchor(selectAllAnchor)
                    .focusProperties {
                        left = leftFocus?.takeIf { it.attached }?.requester ?: FocusRequester.Cancel
                        when {
                            filterInput != null -> upTo(filterInput)
                            upFocus != null && upFocus.attached -> up = upFocus.requester
                            tab != null -> upTo(tab)
                            else -> upTo(header)
                        }
                        if (entry.attached) down = entry.requester
                    }
                    .onFocusChanged { if (it.isFocused) onFocus(selectAllAnchor.requester) },
            )
            if (managing || !viewport.isCompactBody) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
            }
        }
        val rowKeys = remember(songs) { uniqueComposeKeys(songs) { it.key } }
        val revealSpec = rememberEdgeBringIntoViewSpec(12.dp)
        val tabActive = LocalShellTabActive.current
        @OptIn(ExperimentalFoundationApi::class)
        CompositionLocalProvider(
            LocalBringIntoViewSpec provides revealSpec,
            LocalFocusRevealInScroll provides true,
        ) {
            LazyColumn(
                Modifier.weight(1f)
                    .padding(
                        top = if (viewport.isShortHeight) 2.dp else 4.dp,
                        bottom = if (viewport.isShortHeight) 0.dp else 10.dp,
                    )
                    .viewportScrollFade(listState),
                state = listState,
                contentPadding = PaddingValues(
                    top = if (viewport.isShortHeight) 2.dp else 4.dp,
                    bottom = maxOf(6.dp, LocalMiniPlayerClearance.current),
                ),
            ) {
                itemsIndexed(songs, key = { index, _ -> rowKeys[index] }) { index, song ->
                    val rowKey = rowKeys[index]
                    val rowFocus = trackFocus(rowKey)
                    if (tabActive && rowKey == song.key) registerTrack(song, rowFocus)
                    val rowMenu: (() -> Unit)? = if (managing) null else { -> onMenu(song, rowFocus, "song:$rowKey") }
                    PrismTrackRow(
                        song,
                        index,
                        { onPick(song) },
                        modifier =
                            Modifier.focusRequester(rowFocus)
                                .then(
                                    if (index == 0) {
                                        Modifier.focusAnchor(entry).focusProperties {
                                            if (leftFocus?.attached == true) left = leftFocus.requester
                                            right = FocusRequester.Cancel
                                            when {
                                                managing && selectAllAnchor.attached -> upTo(selectAllAnchor)
                                                upFocus != null && upFocus.attached -> up = upFocus.requester
                                                filterInput != null -> upTo(filterInput)
                                                tab != null -> upTo(tab)
                                                else -> upTo(header)
                                            }
                                        }
                                    } else {
                                        Modifier.focusProperties {
                                            if (leftFocus?.attached == true) left = leftFocus.requester
                                            right = FocusRequester.Cancel
                                        }
                                    },
                                )
                                /* 迷你条按上回到离开时的那一行，而不是页首 tab。 */
                                .onFocusChanged { if (it.isFocused) onFocus(rowFocus) },
                        current = currentSongKey == song.key,
                        showMv = song.pluginId in mvCapableIds,
                        favorite = song.key in favoriteKeys,
                        showDuration = showLibraryDuration,
                        onLongPress = rowMenu,
                        selected = if (managing) song.key in selectedKeys else null,
                        highlight = highlight,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LibraryFilterEmptyState(
    query: String,
    pending: Boolean,
    modifier: Modifier,
    searchEdges: Modifier,
    clearEdges: Modifier,
    onSearch: () -> Unit,
    onClear: () -> Unit,
) {
    val short = LocalPrismViewport.current.isShortHeight
    CompositionLocalProvider(
        LocalBringIntoViewSpec provides rememberEdgeBringIntoViewSpec(12.dp),
        LocalFocusRevealInScroll provides true,
    ) {
        Box(
            modifier.verticalScroll(rememberScrollState())
                .padding(bottom = LocalMiniPlayerClearance.current),
        ) {
            if (pending) {
                PrismEmptyState(hint = "正在查找…", centered = true)
            } else {
                PrismEmptyState(
                    hint = "本页没有匹配的内容",
                    action = "去全网搜索「$query」",
                    onAction = onSearch,
                    actionModifier = searchEdges.keepFocusVisible(),
                    centered = true,
                    icon = if (short) null else "search",
                    secondaryActionLabel = "清除筛选",
                    onSecondaryAction = onClear,
                    secondaryActionEdges = clearEdges.keepFocusVisible(),
                )
            }
        }
    }
}

@Composable
internal fun LibraryFilterField(
    query: String,
    onQuery: (String) -> Unit,
    field: String,
    input: FocusAnchor,
    button: FocusRequester,
    results: FocusAnchor,
    mini: FocusRequester,
    fillOnPhone: (field: String, query: String, onReturn: () -> Unit, onQuery: (String) -> Unit) -> Unit,
    leftFocus: FocusAnchor? = null,
    playAllFocus: FocusAnchor? = null,
    emptyFocus: FocusAnchor? = null,
) {
    val c = LocalPrismColors.current
    val inputColors = remember(c) {
        c.copy(
            panel = c.lift,
            line = c.line.copy(alpha = c.line.alpha * 0.65f),
        )
    }
    val phone = remember { FocusAnchor() }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val tabActive = LocalShellTabActive.current
    var pendingPhoneReturn by remember { mutableStateOf(false) }
    LaunchedEffect(pendingPhoneReturn, windowFocused, tabActive) {
        if (!pendingPhoneReturn || !windowFocused || !tabActive) return@LaunchedEffect
        pendingPhoneReturn = false
        repeat(4) {
            withFrameNanos {}
            if (phone.requestIfAttached() || input.requestIfAttached()) return@LaunchedEffect
        }
    }
    val downAnchor = listOfNotNull(playAllFocus, results, emptyFocus).firstOrNull { it.attached }
    val hasDownAnchor = downAnchor != null
    val shortHeight = LocalPrismViewport.current.isShortHeight
    Row(
        Modifier.fillMaxWidth().padding(
            top = if (shortHeight) 4.dp else 6.dp,
            bottom = if (shortHeight) 2.dp else 6.dp,
            end = 4.dp,
        ),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(LocalPrismColors provides inputColors) {
            Input(
                query, onQuery,
                "${field}或拼音首字母",
                Modifier.weight(1f).focusAnchor(input)
                    .onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown &&
                            event.key == Key.DirectionDown &&
                            !ActiveInputSession.isEditing &&
                            !hasDownAnchor
                        ) {
                            runCatching { mini.requestFocus() }.getOrDefault(false)
                        } else false
                    }
                    .focusProperties {
                        if (leftFocus?.attached == true) left = leftFocus.requester
                        up = button
                        downTo(playAllFocus, results, emptyFocus)
                        if (!hasDownAnchor) down = FocusRequester.Cancel
                        if (phone.attached) right = phone.requester
                    },
                manualKeyboard = true,
                downTarget = downAnchor ?: results,
                onSubmit = {
                    if (playAllFocus?.requestIfAttached() != true &&
                        !results.requestIfAttached() &&
                        emptyFocus?.requestIfAttached() != true
                    ) {
                        runCatching { mini.requestFocus() }
                    }
                },
            )
        }
        PhoneFillButton(
            "手机代填查找关键词",
            {
                fillOnPhone(field, query, { pendingPhoneReturn = true }, onQuery)
            },
            Modifier.focusAnchor(phone)
                .downToMiniSafely(mini, enabled = !hasDownAnchor, cancelWhenUnavailable = false)
                .focusProperties {
                    if (input.attached) left = input.requester
                    up = button
                    downTo(playAllFocus, results, emptyFocus)
                    if (!hasDownAnchor) down = FocusRequester.Cancel
                },
        )
    }
}

@Composable
internal fun LibraryTrackRemovalRecoveryEffect(
    selectedList: String,
    trackCount: Int,
    tabActive: Boolean,
    windowFocused: Boolean,
    playerOpen: Boolean,
    shouldAutoFocus: () -> Boolean,
    hasPaneOrRailFocus: () -> Boolean,
    onRecoverFocus: () -> Unit,
) {
    val windowInfo = LocalWindowInfo.current
    val latestTabActive by rememberUpdatedState(tabActive)
    val latestShouldAutoFocus by rememberUpdatedState(shouldAutoFocus)
    val latestHasFocus by rememberUpdatedState(hasPaneOrRailFocus)
    val latestRecover by rememberUpdatedState(onRecoverFocus)
    var prevCount by remember(selectedList) { mutableIntStateOf(trackCount) }
    var pendingRecovery by remember(selectedList) { mutableStateOf(false) }

    LaunchedEffect(selectedList, trackCount) {
        if (trackCount >= 0 && prevCount > trackCount) {
            pendingRecovery = true
        }
        prevCount = trackCount
    }
    LaunchedEffect(selectedList, pendingRecovery, trackCount, windowFocused, tabActive, playerOpen) {
        if (!pendingRecovery || !tabActive || !windowFocused || playerOpen) return@LaunchedEffect
        if (!latestShouldAutoFocus()) {
            pendingRecovery = false
            return@LaunchedEffect
        }
        repeat(3) { withFrameNanos {} }
        if (!latestTabActive || !windowInfo.isWindowFocused || playerOpen) return@LaunchedEffect
        pendingRecovery = false
        if (!latestShouldAutoFocus() || latestHasFocus()) return@LaunchedEffect
        latestRecover()
    }
}

private data class LibraryFilterSnapshot<T>(
    val source: List<T>,
    val filtered: List<T>,
)

@Composable
internal fun <T> filteredLibraryItems(
    items: List<T>,
    term: String,
    fieldsOf: (T) -> List<String>,
): List<T>? {
    val latestFieldsOf by rememberUpdatedState(fieldsOf)
    var indexedForItems by remember(items) {
        mutableStateOf<List<Pair<T, List<tv.prism.catalog.SearchTextKey>>>?>(null)
    }
    var snapshot by remember { mutableStateOf<LibraryFilterSnapshot<T>?>(null) }
    LaunchedEffect(items, term) {
        if (term.isEmpty() || items.isEmpty()) {
            snapshot = LibraryFilterSnapshot(items, items)
            return@LaunchedEffect
        }
        val normalizedQuery = term.trim().lowercase(java.util.Locale.ROOT)
        if (normalizedQuery.isEmpty()) {
            snapshot = LibraryFilterSnapshot(items, items)
            return@LaunchedEffect
        }
        val (builtIndex, filtered) = withContext(Dispatchers.Default) {
            val ctx = currentCoroutineContext()
            val index = indexedForItems ?: items.mapIndexed { idx, item ->
                if ((idx and 63) == 0) ctx.ensureActive()
                item to latestFieldsOf(item).map { tv.prism.catalog.buildSearchTextKey(it) }
            }
            val matched = ArrayList<T>()
            for (i in index.indices) {
                if ((i and 63) == 0) ctx.ensureActive()
                val (item, keys) = index[i]
                if (keys.any { it.matchesNormalized(normalizedQuery) }) {
                    matched.add(item)
                }
            }
            index to matched
        }
        indexedForItems = builtIndex
        snapshot = LibraryFilterSnapshot(items, filtered)
    }
    if (term.isEmpty() || items.isEmpty()) return items
    // Retain the previous filtered list across consecutive keystrokes on the same source list
    // to prevent "searching..." flashes, but never display stale results when items changed.
    return snapshot?.takeIf { it.source === items }?.filtered
}
