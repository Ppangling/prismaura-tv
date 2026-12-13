package tv.prism.ui.search

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.catalog.SearchSuggestion
import tv.prism.library.SavedSubject
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalMiniPlayerClearance
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismConfirmDialog
import tv.prism.ui.widgets.PrismLink
import tv.prism.ui.widgets.PrismPrimaryFirstRow
import tv.prism.ui.widgets.PrismSearchSuggestionCard
import tv.prism.ui.widgets.PrismSuggestionRow
import tv.prism.ui.widgets.RestoreFocusAfterDialog
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.leftTo
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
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
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val inTouchMode = rememberInTouchMode()
    var confirmClearHistory by remember { mutableStateOf(false) }

    val sectionHeader = @Composable {
        Spacer(Modifier.height(if (shortViewport) 8.dp else 18.dp))
        val headerTitle =
            if (keyword.isNotBlank()) "搜索联想"
            else if (suggestionRows.any { it.badge == "热搜" })
                when (searchType) {
                    "artist" -> "热门歌手与最近搜索"
                    "album" -> "热门专辑与最近搜索"
                    "sheet" -> "热门歌单与最近搜索"
                    else -> "热搜与最近"
                }
            else
                when (searchType) {
                    "artist" -> "常听歌手与最近搜索"
                    "album" -> "曲库专辑与最近搜索"
                    "sheet" -> "收藏歌单与最近搜索"
                    else -> "常听与最近"
                }
        val headerSubtitle = when {
            !showHotSkeleton && suggestionRows.isEmpty() -> null
            showHotSkeleton && suggestionRows.isEmpty() -> "正在获取热门内容…"
            suggestionRows.any { it.artist != null } ->
                if (viewport.isCompactBody) null else "最近打开可直达歌手页"
            inTouchMode -> "轻点即搜索"
            else -> "确定即搜索"
        }
        val canClearHistory =
            typeHistory.isNotEmpty() ||
                (searchType == "artist" && recentArtists.isNotEmpty())
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            PrismPrimaryFirstRow(
                modifier = Modifier.weight(1f),
                gap = 8.dp,
                minPrimaryWidth = 104.dp,
                minSecondaryWidth = 64.dp,
                foldThreshold = 196.dp,
                primary = {
                    Text(
                        headerTitle,
                        color = c.foreground,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                secondary = headerSubtitle?.let { sub ->
                    {
                        Text(
                            sub,
                            color = c.muted,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
            )
            if (canClearHistory) {
                Spacer(Modifier.width(8.dp))
                /* 联想区是独立焦点组，几何搜索进不去：上下都点名。 */
                PrismLink(
                    "清空历史",
                    { confirmClearHistory = true },
                    Modifier.focusAnchor(clearHistoryFocus).focusProperties {
                        upTo(filterReturnAnchor, chipAnchor(searchType), focus.source, focus.input)
                        val lastTypeChip =
                            searchTypeOptions.lastOrNull()?.first?.let(chipAnchor)
                        leftTo(lastTypeChip, chipAnchor(searchType), focus.source, focus.input)
                        right = FocusRequester.Cancel
                        if (searchContentFocus.attached) down = searchContentFocus.requester
                    },
                    destructive = true,
                )
            }
        }
        RestoreFocusAfterDialog(
            open = confirmClearHistory,
            origin = clearHistoryFocus.requester,
            fallback = {
                when {
                    firstSuggestionFocus.attached -> firstSuggestionFocus.requester
                    chipAnchor(searchType).attached -> chipAnchor(searchType).requester
                    else -> focus.input.requester
                }
            },
        )
        if (confirmClearHistory) {
            val typeLabel = searchTypeOptions.firstOrNull { it.first == searchType }?.second ?: "当前分类"
            PrismConfirmDialog(
                title = "清空${typeLabel}搜索历史？",
                message = "将清空「$typeLabel」分类下的本地搜索历史记录，不会影响其他分类。",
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
        Spacer(Modifier.height(if (shortViewport) 4.dp else 8.dp))
    }

    val emptySuggestionText =
        if (keyword.isBlank()) {
            if (inTouchMode) "还没有搜索记录。输入歌名、歌手或专辑开始搜索"
            else "还没有搜索记录。用遥控器输入，或扫码用手机遥控搜索"
        } else if (inTouchMode) {
            "没有匹配的联想，点「搜索」直接查找「$keyword」"
        } else {
            "没有匹配的联想，按搜索键直接搜索「$keyword」"
        }
    val renderHotSkeleton = @Composable {
        if (showHotSkeleton) {
            SearchPlaceholder(
                cards = keyword.isBlank() && searchType != "music",
                portrait = searchType == "artist",
                columns = if (keyword.isBlank() && searchType != "music") suggestionCols else 4,
                rows = if (keyword.isBlank() && searchType != "music") 3 else 5,
                suggestionCards = keyword.isBlank() && searchType != "music",
            )
        }
    }

    if (!shortViewport && filtersHeader == null && suggestionRows.isEmpty() && hotLoading) {
        sectionHeader()
        renderHotSkeleton()
    } else if (!shortViewport && filtersHeader == null && suggestionRows.isEmpty()) {
        sectionHeader()
        Text(
            emptySuggestionText,
            color = c.muted,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 6.dp),
        )
    } else {
        CompositionLocalProvider(
            LocalBringIntoViewSpec provides rememberEdgeBringIntoViewSpec(12.dp),
            LocalFocusRevealInScroll provides true,
        ) {
            val suggestionsScroll = rememberScrollState()
            val suggestionsBottomPad = maxOf(14.dp, LocalMiniPlayerClearance.current)
            Column(
                Modifier.weight(1f)
                    .fillMaxWidth()
                    .onFocusChanged {
                        onPinnedSuggestionsChange(
                            if (it.hasFocus) pinnedSuggestions ?: availableSuggestions
                            else null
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
                sectionHeader()
                if (suggestionRows.isEmpty() && hotLoading) {
                    renderHotSkeleton()
                } else if (suggestionRows.isEmpty()) {
                    Text(
                        emptySuggestionText,
                        color = c.muted,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                } else if (keyword.isBlank() && searchType != "music")
                    suggestionRows.chunked(suggestionCols).forEachIndexed { rowIndex, group ->
                        Row(
                            Modifier.fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            group.forEachIndexed { columnIndex, item ->
                                val suggestionFocus =
                                    remember(
                                        item.keyword,
                                        item.badge,
                                        rowIndex,
                                        columnIndex,
                                    ) {
                                        FocusRequester()
                                    }
                                PrismSearchSuggestionCard(
                                    item,
                                    searchType,
                                    { onSelectSuggestion(item) },
                                    Modifier.weight(1f)
                                        .focusRequester(suggestionFocus)
                                        .then(
                                            if (rowIndex == 0 && columnIndex == 0)
                                                Modifier.focusAnchor(firstSuggestionFocus)
                                            else Modifier
                                        )
                                        .focusProperties {
                                            if (rowIndex == 0)
                                                upTo(
                                                    filterReturnAnchor,
                                                    clearHistoryFocus,
                                                    focus.source,
                                                    focus.input,
                                                )
                                            if (rowIndex == 0 && columnIndex == group.lastIndex && clearHistoryFocus.attached)
                                                right = clearHistoryFocus.requester
                                            if (rowIndex == suggestionRows.lastIndex / suggestionCols)
                                                down = focus.mini
                                        }
                                        .onFocusChanged {
                                            if (it.isFocused)
                                                focus.onFocused(suggestionFocus)
                                        },
                                )
                            }
                            repeat(suggestionCols - group.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                else
                    suggestionRows.forEachIndexed { index, item ->
                        val suggestionFocus =
                            remember(item.keyword, item.badge, index) { FocusRequester() }
                        PrismSuggestionRow(
                            item.title,
                            item.badge,
                            /* The row that was focused vanishes once the list collapses;
                               hand focus back to the field so Down still reaches results. */
                            { onSelectSuggestion(item) },
                            Modifier.focusRequester(suggestionFocus)
                                .then(
                                    if (index == 0)
                                        Modifier.focusAnchor(firstSuggestionFocus)
                                    else Modifier
                                )
                                .focusProperties {
                                    if (index == 0) {
                                        upTo(
                                            filterReturnAnchor,
                                            clearHistoryFocus,
                                            focus.source,
                                            focus.input,
                                        )
                                        if (clearHistoryFocus.attached)
                                            right = clearHistoryFocus.requester
                                    }
                                    if (index == suggestionRows.lastIndex) down = focus.mini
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
}
