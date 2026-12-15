package tv.prism.ui.search

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.catalog.SearchSuggestion
import tv.prism.library.SavedSubject
import tv.prism.library.Song
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalMiniPlayerClearance
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismConfirmDialog
import tv.prism.ui.widgets.PrismLink
import tv.prism.ui.widgets.PrismSuggestionRow
import tv.prism.ui.widgets.RestoreFocusAfterDialog
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.focusedMarquee
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberVisualFocusActive
import tv.prism.ui.widgets.rememberVisualHoverActive
import tv.prism.ui.widgets.tvClickable
import tv.prism.ui.widgets.upTo
import tv.prism.ui.widgets.viewportScrollFade

@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun ColumnScope.SearchSuggestionsSection(
    keyword: String,
    searchType: String,
    searchTypeOptions: List<Pair<String, String>>,
    suggestionCols: Int,
    availableSuggestions: List<SearchSuggestion>,
    suggestionRows: List<SearchSuggestion>,
    pinnedSuggestions: List<SearchSuggestion>?,
    onPinnedSuggestionsChange: (List<SearchSuggestion>?) -> Unit,
    typeHistory: List<String>,
    recentArtists: List<SavedSubject>,
    hotLoading: Boolean,
    showHotSkeleton: Boolean,
    focus: SearchPageFocus,
    firstSuggestionFocus: FocusAnchor,
    clearHistoryFocus: FocusAnchor,
    filterReturnAnchor: FocusAnchor,
    searchContentFocus: FocusAnchor,
    chipAnchor: (String) -> FocusAnchor,
    onSelectSuggestion: (SearchSuggestion) -> Unit,
    onClearHistory: (String) -> Unit,
    shortViewport: Boolean = false,
    filtersHeader: (@Composable () -> Unit)? = null,
    hotSuggestions: List<SearchSuggestion> = availableSuggestions.filter { it.badge == "热搜" },
    localRecentSongs: List<Song> = emptyList(),
    localRecentItems: List<SearchSuggestion> = emptyList(),
    hasOnlineSources: Boolean = true,
    unsupportedTypeNote: String = "",
    currentSongKey: String? = null,
    favoriteKeys: Set<String> = emptySet(),
    mvCapableIds: Set<String> = emptySet(),
    onPlaySong: ((Song) -> Unit)? = null,
    onTrackMenu: ((Song) -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val inTouchMode = rememberInTouchMode()
    var confirmClearHistory by remember { mutableStateOf(false) }
    val typeLabel = searchTypeLabel(searchType, searchTypeOptions)

    RestoreFocusAfterDialog(
        open = confirmClearHistory,
        origin = clearHistoryFocus.requester,
        fallback = {
            when {
                firstSuggestionFocus.attached -> firstSuggestionFocus.requester
                filterReturnAnchor.attached -> filterReturnAnchor.requester
                else -> focus.input.requester
            }
        },
    )
    if (confirmClearHistory) {
        PrismConfirmDialog(
            title = "清空搜索历史？",
            message = "只清除搜索词，保留播放记录。",
            confirmLabel = "确认清空",
            onDismiss = { confirmClearHistory = false },
            onConfirm = {
                confirmClearHistory = false
                onClearHistory(searchType)
                onPinnedSuggestionsChange(null)
            },
            confirmIcon = "trash",
            destructive = true,
        )
    }

    // Mode B: Non-blank draft keyword -> instant suggestions (autocomplete)
    if (keyword.isNotBlank()) {
        val rowCols = if (viewport.isCompactBody) 1 else 2
        val emptyDraftHint = if (inTouchMode) {
            "没有匹配的联想，点「搜索」直接查找「$keyword」"
        } else {
            "没有匹配的联想，按搜索键直接查找「$keyword」"
        }
        CompositionLocalProvider(
            LocalBringIntoViewSpec provides rememberEdgeBringIntoViewSpec(12.dp),
            LocalFocusRevealInScroll provides true,
        ) {
            val suggestionsScroll = rememberScrollState()
            val suggestionsBottomPad = maxOf(14.dp, LocalMiniPlayerClearance.current)
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .onFocusChanged {
                        onPinnedSuggestionsChange(
                            if (it.hasFocus) pinnedSuggestions ?: availableSuggestions
                            else null,
                        )
                    }
                    .focusGroup()
                    .padding(bottom = if (shortViewport) 4.dp else 10.dp)
                    .viewportScrollFade(suggestionsScroll)
                    .verticalScroll(suggestionsScroll)
                    .padding(bottom = suggestionsBottomPad),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                filtersHeader?.invoke()
                Spacer(Modifier.height(if (shortViewport) 4.dp else 10.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "搜索联想",
                        color = c.foreground,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                    if (!inTouchMode && suggestionRows.isNotEmpty()) {
                        Text(
                            text = "确定即搜索",
                            color = c.muted,
                            fontSize = 11.5.sp,
                            maxLines = 1,
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                if (suggestionRows.isEmpty()) {
                    Text(
                        text = emptyDraftHint,
                        color = c.muted,
                        fontSize = 12.5.sp,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                    )
                } else if (rowCols > 1) {
                    val chunkedRows = suggestionRows.chunked(rowCols)
                    chunkedRows.forEachIndexed { rowIndex, group ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(18.dp),
                        ) {
                            group.forEachIndexed { colIndex, item ->
                                val flatIndex = rowIndex * rowCols + colIndex
                                val suggestionFocus = remember(item.keyword, item.badge, flatIndex) { FocusRequester() }
                                PrismSuggestionRow(
                                    term = item.title,
                                    badge = item.badge,
                                    onClick = { onSelectSuggestion(item) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .focusRequester(suggestionFocus)
                                        .then(
                                            if (rowIndex == 0 && colIndex == 0) {
                                                Modifier.focusAnchor(firstSuggestionFocus)
                                            } else {
                                                Modifier
                                            },
                                        )
                                        .downToSearchMiniSafely(focus.mini, enabled = rowIndex == chunkedRows.lastIndex)
                                        .focusProperties {
                                            if (rowIndex == 0) upTo(filterReturnAnchor, focus.input)
                                            if (colIndex == 0) left = FocusRequester.Cancel
                                            if (colIndex == group.lastIndex) right = FocusRequester.Cancel
                                        }
                                        .onFocusChanged {
                                            if (it.isFocused) focus.onFocused(suggestionFocus)
                                        },
                                    artwork = item.artwork,
                                    subtitle = item.subtitle,
                                )
                            }
                            repeat(rowCols - group.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                } else {
                    suggestionRows.forEachIndexed { index, item ->
                        val suggestionFocus = remember(item.keyword, item.badge, index) { FocusRequester() }
                        PrismSuggestionRow(
                            term = item.title,
                            badge = item.badge,
                            onClick = { onSelectSuggestion(item) },
                            modifier = Modifier
                                .focusRequester(suggestionFocus)
                                .then(if (index == 0) Modifier.focusAnchor(firstSuggestionFocus) else Modifier)
                                .downToSearchMiniSafely(focus.mini, enabled = index == suggestionRows.lastIndex)
                                .focusProperties {
                                    if (index == 0) upTo(filterReturnAnchor, focus.input)
                                }
                                .onFocusChanged {
                                    if (it.isFocused) focus.onFocused(suggestionFocus)
                                },
                            artwork = item.artwork,
                            subtitle = item.subtitle,
                        )
                    }
                }
            }
        }
        return
    }

    // Mode A: Blank keyword -> Room 06.3 dual-column start page (.searchPair) + graceful fallback (.quietSearch)
    val recentQueries = remember(typeHistory) { typeHistory.take(8) }
    val useHistoryLeft = recentQueries.isNotEmpty()
    val useRecentSongsLeft = !useHistoryLeft && searchType == "music" && localRecentSongs.isNotEmpty()
    val fallbackRecentItems = remember(useHistoryLeft, useRecentSongsLeft, localRecentItems) {
        if (useHistoryLeft || useRecentSongsLeft) emptyList() else localRecentItems.take(5)
    }
    val leftCount = when {
        useHistoryLeft -> recentQueries.size
        useRecentSongsLeft -> localRecentSongs.take(5).size
        else -> fallbackRecentItems.size
    }
    val hasLeft = leftCount > 0
    val leftHeaderTitle = when {
        useHistoryLeft -> "最近搜索"
        searchType == "artist" -> "常听歌手"
        searchType == "album" -> "收藏专辑"
        searchType == "sheet" || searchType == "playlist" -> "本机歌单"
        else -> "最近播放"
    }
    val canClearLeft = useHistoryLeft || (searchType == "artist" && recentArtists.isNotEmpty())

    val topHot = remember(hotSuggestions) { hotSuggestions.take(5) }
    val showHotPlaceholder = topHot.isEmpty() && hotLoading && showHotSkeleton
    val hasRight = topHot.isNotEmpty() || showHotPlaceholder
    val rightCount = topHot.size

    // Neither recent nor hot available -> quiet centered empty state (.quietSearch)
    if (!hasLeft && !hasRight) {
        val scrollState = rememberScrollState()
        val bottomPad = maxOf(14.dp, LocalMiniPlayerClearance.current)
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .then(
                    if (filtersHeader != null || shortViewport) {
                        Modifier.verticalScroll(scrollState)
                    } else {
                        Modifier
                    },
                )
                .padding(bottom = bottomPad),
        ) {
            filtersHeader?.invoke()
            if (unsupportedTypeNote.isNotBlank()) {
                Text(
                    text = unsupportedTypeNote,
                    color = c.muted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                )
            }
            Box(
                Modifier
                    .then(if (filtersHeader == null && !shortViewport) Modifier.weight(1f) else Modifier.padding(vertical = 32.dp))
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    Glyph("search", Modifier.size(34.dp), c.muted.copy(alpha = 0.72f))
                    Text(
                        text = "想听什么？",
                        color = c.foreground,
                        fontSize = if (shortViewport) 19.sp else 22.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    Text(
                        text = if (hasOnlineSources) "输入${typeLabel}名称开始搜索" else "当前只能查找本机内容",
                        color = c.muted,
                        fontSize = 13.5.sp,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        return
    }

    val twoColumnPair = hasLeft && hasRight && !viewport.isCompactBody
    val leftRequesters = remember(leftCount) { List(leftCount) { FocusRequester() } }
    val rightRequesters = remember(rightCount) { List(rightCount) { FocusRequester() } }

    @Composable
    fun LeftSection(modifier: Modifier = Modifier) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = if (viewport.isTv) 40.dp else 36.dp)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = leftHeaderTitle,
                    color = c.foreground,
                    fontSize = if (viewport.isTv) 16.sp else 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (canClearLeft) {
                    PrismLink(
                        label = "清空",
                        onClick = { confirmClearHistory = true },
                        modifier = Modifier
                            .focusAnchor(clearHistoryFocus)
                            .focusProperties {
                                upTo(filterReturnAnchor, focus.input)
                                left = FocusRequester.Cancel
                                right = if (twoColumnPair && rightCount > 0) {
                                    rightRequesters[0]
                                } else {
                                    FocusRequester.Cancel
                                }
                                if (leftRequesters.isNotEmpty()) down = leftRequesters[0]
                            },
                        destructive = true,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            when {
                useHistoryLeft -> {
                    recentQueries.forEachIndexed { index, term ->
                        val req = leftRequesters[index]
                        val downToMini = index == leftCount - 1 && (twoColumnPair || rightCount == 0)
                        SearchStartRankRow(
                            title = term,
                            rankNumber = null,
                            historyIcon = true,
                            onClick = { onSelectSuggestion(SearchSuggestion(term, badge = "历史")) },
                            modifier = Modifier
                                .focusRequester(req)
                                .then(if (index == 0) Modifier.focusAnchor(firstSuggestionFocus) else Modifier)
                                .downToSearchMiniSafely(focus.mini, enabled = downToMini)
                                .focusProperties {
                                    if (index == 0) upTo(clearHistoryFocus, filterReturnAnchor, focus.input)
                                    left = FocusRequester.Cancel
                                    right = if (twoColumnPair && rightCount > 0) {
                                        rightRequesters[index.coerceAtMost(rightCount - 1)]
                                    } else {
                                        FocusRequester.Cancel
                                    }
                                    if (index == leftCount - 1 && !twoColumnPair && rightCount > 0) {
                                        down = rightRequesters[0]
                                    }
                                }
                                .onFocusChanged { if (it.isFocused) focus.onFocused(req) },
                        )
                    }
                }
                useRecentSongsLeft -> {
                    val shownSongs = localRecentSongs.take(5)
                    shownSongs.forEachIndexed { index, song ->
                        val req = leftRequesters[index]
                        val downToMini = index == shownSongs.lastIndex && (twoColumnPair || rightCount == 0)
                        SearchRoom04TrackRow(
                            song = song,
                            onClick = {
                                if (onPlaySong != null) onPlaySong(song)
                                else onSelectSuggestion(SearchSuggestion(song.title, badge = "最近播放"))
                            },
                            onMore = onTrackMenu?.let { menu -> { menu(song) } },
                            current = currentSongKey == song.key,
                            favorite = song.key in favoriteKeys,
                            showMv = song.pluginId in mvCapableIds,
                            compact = twoColumnPair || viewport.isCompactBody || shortViewport,
                            showAlbumColumn = false,
                            modifier = Modifier
                                .fillMaxWidth()
                                .keepFocusVisible()
                                .focusRequester(req)
                                .then(if (index == 0) Modifier.focusAnchor(firstSuggestionFocus) else Modifier)
                                .downToSearchMiniSafely(focus.mini, enabled = downToMini)
                                .focusProperties {
                                    if (index == 0) upTo(clearHistoryFocus, filterReturnAnchor, focus.input)
                                    left = FocusRequester.Cancel
                                    right = if (twoColumnPair && rightCount > 0) {
                                        rightRequesters[index.coerceAtMost(rightCount - 1)]
                                    } else {
                                        FocusRequester.Cancel
                                    }
                                    if (index == shownSongs.lastIndex && !twoColumnPair && rightCount > 0) {
                                        down = rightRequesters[0]
                                    }
                                }
                                .onFocusChanged { if (it.isFocused) focus.onFocused(req) },
                        )
                    }
                }
                else -> {
                    fallbackRecentItems.forEachIndexed { index, item ->
                        val req = leftRequesters[index]
                        val downToMini = index == fallbackRecentItems.lastIndex && (twoColumnPair || rightCount == 0)
                        SearchStartRankRow(
                            title = item.title,
                            subtitle = item.subtitle,
                            rankNumber = index + 1,
                            historyIcon = false,
                            onClick = { onSelectSuggestion(item) },
                            modifier = Modifier
                                .focusRequester(req)
                                .then(if (index == 0) Modifier.focusAnchor(firstSuggestionFocus) else Modifier)
                                .downToSearchMiniSafely(focus.mini, enabled = downToMini)
                                .focusProperties {
                                    if (index == 0) upTo(clearHistoryFocus, filterReturnAnchor, focus.input)
                                    left = FocusRequester.Cancel
                                    right = if (twoColumnPair && rightCount > 0) {
                                        rightRequesters[index.coerceAtMost(rightCount - 1)]
                                    } else {
                                        FocusRequester.Cancel
                                    }
                                    if (index == fallbackRecentItems.lastIndex && !twoColumnPair && rightCount > 0) {
                                        down = rightRequesters[0]
                                    }
                                }
                                .onFocusChanged { if (it.isFocused) focus.onFocused(req) },
                        )
                    }
                }
            }
        }
    }

    @Composable
    fun RightSection(modifier: Modifier = Modifier) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = if (viewport.isTv) 40.dp else 36.dp)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "热门搜索",
                    color = c.foreground,
                    fontSize = if (viewport.isTv) 16.sp else 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(4.dp))
            if (showHotPlaceholder) {
                SearchPlaceholder(cards = false, columns = 1, rows = 5)
            } else {
                topHot.forEachIndexed { index, item ->
                    val req = rightRequesters[index]
                    SearchStartRankRow(
                        title = item.title,
                        rankNumber = index + 1,
                        historyIcon = false,
                        onClick = { onSelectSuggestion(item) },
                        modifier = Modifier
                            .focusRequester(req)
                            .then(if (!hasLeft && index == 0) Modifier.focusAnchor(firstSuggestionFocus) else Modifier)
                            .downToSearchMiniSafely(focus.mini, enabled = index == topHot.lastIndex)
                            .focusProperties {
                                if (index == 0) {
                                    if (!twoColumnPair && leftRequesters.isNotEmpty()) {
                                        up = leftRequesters.last()
                                    } else {
                                        upTo(filterReturnAnchor, focus.input)
                                    }
                                }
                                left = if (twoColumnPair && leftCount > 0) {
                                    leftRequesters[index.coerceAtMost(leftCount - 1)]
                                } else {
                                    FocusRequester.Cancel
                                }
                                right = FocusRequester.Cancel
                            }
                            .onFocusChanged { if (it.isFocused) focus.onFocused(req) },
                    )
                }
            }
        }
    }

    val latestLeftContent by rememberUpdatedState<@Composable () -> Unit>({
        LeftSection(Modifier.fillMaxWidth())
    })
    val movableLeftSection = remember {
        movableContentOf { latestLeftContent() }
    }

    CompositionLocalProvider(
        LocalBringIntoViewSpec provides rememberEdgeBringIntoViewSpec(12.dp),
        LocalFocusRevealInScroll provides true,
    ) {
        val suggestionsScroll = rememberScrollState()
        val suggestionsBottomPad = maxOf(14.dp, LocalMiniPlayerClearance.current)
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .onFocusChanged {
                    onPinnedSuggestionsChange(
                        if (it.hasFocus) pinnedSuggestions ?: availableSuggestions
                        else null,
                    )
                }
                .focusGroup()
                .padding(bottom = if (shortViewport) 4.dp else 10.dp)
                .viewportScrollFade(suggestionsScroll)
                .verticalScroll(suggestionsScroll)
                .padding(bottom = suggestionsBottomPad),
        ) {
            filtersHeader?.invoke()
            if (unsupportedTypeNote.isNotBlank()) {
                Text(
                    text = unsupportedTypeNote,
                    color = c.muted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 2.dp),
                )
            }
            Spacer(Modifier.height(if (shortViewport) 6.dp else 12.dp))
            when {
                twoColumnPair -> {
                    // Room 06.3 .searchPair: 1.5fr : 1fr with ~8% center gutter
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(Modifier.weight(1.5f)) { movableLeftSection() }
                        Spacer(Modifier.weight(0.22f))
                        RightSection(Modifier.weight(1f))
                    }
                }
                hasLeft && hasRight -> {
                    // Narrow portrait: stacked vertically
                    movableLeftSection()
                    Spacer(Modifier.height(16.dp))
                    RightSection(Modifier.fillMaxWidth())
                }
                hasLeft -> {
                    // No hot search: gracefully expand left column without leaving a blank right pane
                    movableLeftSection()
                }
                else -> {
                    RightSection(Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun SearchStartRankRow(
    title: String,
    rankNumber: Int?,
    historyIcon: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String = "",
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val inTouchMode = rememberInTouchMode()
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val rawHovered by interaction.collectIsHoveredAsState()
    val hovered = rememberVisualHoverActive(rawHovered)
    val activeFocused = rememberVisualFocusActive(focused)
    val anchoredFocused = focused && !windowFocused && !inTouchMode
    val rowShape = RoundedCornerShape(10.dp)

    val rowFill = when {
        activeFocused -> c.focus.copy(alpha = if (c.isLight) .07f else .09f)
        anchoredFocused -> c.focus.copy(alpha = .03f)
        hovered -> c.lift
        else -> Color.Transparent
    }

    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = if (viewport.isTv) 48.dp else 44.dp)
            .keepFocusVisible()
            .hoverable(interaction)
            .auraFocus(rowShape, scale = 1f, ring = c.focus)
            .onFocusChanged { focused = it.isFocused }
            .clip(rowShape)
            .background(rowFill)
            .tvClickable(onClick = onClick, role = Role.Button)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (historyIcon) {
            Glyph(
                kind = "history",
                modifier = Modifier.size(16.dp),
                color = if (activeFocused) c.foreground else c.muted,
            )
        } else if (rankNumber != null) {
            Text(
                text = "%02d".format(rankNumber),
                color = if (activeFocused) c.foreground else c.muted,
                style = TextStyle(
                    fontSize = if (viewport.isTv) 16.sp else 15.sp,
                    fontWeight = FontWeight.Medium,
                    fontFeatureSettings = "tnum",
                ),
                maxLines = 1,
                modifier = Modifier.width(24.dp),
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = title,
                color = c.foreground,
                fontSize = if (viewport.isTv) 15.sp else 14.sp,
                fontWeight = if (activeFocused) FontWeight.Medium else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.focusedMarquee(activeFocused),
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    color = c.muted,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
