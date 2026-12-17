package tv.prism.ui.search

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import tv.prism.catalog.SearchEntity
import tv.prism.library.Song
import tv.prism.ui.EASTER_EGG_ARTWORK_ICON
import tv.prism.ui.EASTER_EGG_PLUGIN_ID
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalMiniPlayerClearance
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.LocalShellObscured
import tv.prism.ui.widgets.LocalShellTabActive
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismCardShape
import tv.prism.ui.widgets.PrismEmptyState
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.prismSheetCaptionHeight
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.uniqueComposeKeys
import tv.prism.ui.widgets.upTo
import tv.prism.ui.widgets.viewportScrollFade

internal fun searchEntityFocusKey(searchType: String, entry: SearchEntity): String {
    val id =
        entry.data.optString("id").ifBlank {
            entry.data.optString("title").ifBlank { entry.data.optString("name") }
        }
    return "$searchType:${entry.pluginId}:$id"
}

internal fun musicLazyRowIndex(songIndex: Int, localCount: Int, trackCols: Int): Int {
    val cols = trackCols.coerceAtLeast(1)
    if (localCount <= 0) return songIndex / cols
    val localRowCount = (localCount + cols - 1) / cols
    return if (songIndex < localCount) {
        1 + songIndex / cols
    } else {
        2 + localRowCount + (songIndex - localCount) / cols
    }
}

internal data class SearchResultsState(
    val type: String,
    val keyword: String,
    val results: List<Song>,
    val localCount: Int,
    val entities: List<SearchEntity>,
    val busy: Boolean,
    val hasMore: Boolean,
    val showMore: Boolean,
    val currentSongKey: String?,
    val mvCapableIds: Set<String>,
    val favoriteKeys: Set<String> = emptySet(),
    val failureSummary: String = "",
    val showDuration: Boolean = false,
    val progressNotice: String = "",
    val typeLabel: String = "",
    val sourceSummary: String = "",
    val hasSourceFilter: Boolean = false,
    val unsupportedTypeHint: String = "",
)

internal data class SearchResultsFocus(
    val list: LazyListState,
    val entry: FocusAnchor,
    val more: FocusAnchor,
    val chip: FocusAnchor,
    val input: FocusAnchor,
    val rowLayout: Modifier,
    val moreEdges: Modifier,
    val card: (String) -> FocusRequester,
    val track: (String) -> FocusRequester,
    val stepRows: (Int, Int, Int, (Int) -> FocusRequester) -> Modifier,
    val stepMusicRows: (Int, Int, List<List<Int>>, (Int) -> FocusRequester) -> Modifier,
    val memory: MutableState<Triple<FocusRequester, Int, Int>?>,
    val registerTrack: (Song, FocusRequester) -> Unit,
    val onEntryFocusChanged: (Boolean) -> Unit = {},
    val onResultFocused: (String) -> Unit = {},
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ColumnScope.SearchResults(
    state: SearchResultsState,
    focus: SearchResultsFocus,
    onPlay: (Song) -> Unit,
    onTrackMenu: (Song) -> Unit,
    onOpenEntity: (SearchEntity) -> Unit,
    onEntityMenu: (SearchEntity, FocusRequester) -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit = {},
    columns: Int = 6,
    trackColumns: Int = 2,
    carHorizontalCards: Boolean = false,
    hideStatusBar: Boolean = false,
    onClearKeyword: (() -> Unit)? = null,
    onResetSourceFilter: (() -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val inTouchMode = rememberInTouchMode()
    val tabActive = LocalShellTabActive.current
    val bottomClearance = LocalMiniPlayerClearance.current
    val (searchType, keyword, results, localCount, entities, busy, hasMore, showMore) = state
    val inlineProgress = remember(state.progressNotice, busy) {
        if (!busy) ""
        else state.progressNotice.substringAfter("· ", state.progressNotice).trim()
            .takeIf { it.contains("已查询") || it.contains("正在搜索") }
            .orEmpty()
    }
    var showResultSkeleton by remember(searchType, keyword) { mutableStateOf(false) }
    LaunchedEffect(busy, searchType, keyword) {
        if (!busy) {
            showResultSkeleton = false
        } else {
            delay(220)
            if (busy) showResultSkeleton = true
        }
    }
    val emptyActionModifier = Modifier
        .focusAnchor(focus.entry)
        .focusProperties { upTo(focus.chip, focus.input) }
        .onFocusChanged { focus.onEntryFocusChanged(it.isFocused) }
        .then(if (hasMore) Modifier.focusAnchor(focus.more).then(focus.moreEdges) else Modifier)
    fun entityFocus(entry: SearchEntity) =
        focus.card(searchEntityFocusKey(searchType, entry))

    val activeCount = if (searchType == "music") results.size else entities.size
    val resolvedTypeLabel = state.typeLabel.ifBlank { searchTypeLabel(searchType) }
    val headingText = if (activeCount > 0) "$resolvedTypeLabel · $activeCount" else resolvedTypeLabel
    val localOnlineSplit = if (searchType == "music" && localCount > 0 && results.size > localCount) {
        "本机 $localCount · 在线 ${results.size - localCount}"
    } else ""
    val showStatusRow = (!hideStatusBar && (activeCount > 0 || inlineProgress.isNotBlank())) ||
        (hideStatusBar && inlineProgress.isNotBlank())
    var musicRowFocused by remember(searchType, keyword) { mutableStateOf(false) }
    val statusBarHostsHint = showStatusRow &&
        !hideStatusBar &&
        !inTouchMode &&
        viewport.isExpandedWidth &&
        searchType == "music"
    val statusLongPressHintAlpha = tv.prism.ui.widgets.rememberDelayedFocusHint(
        activeFocused = tv.prism.ui.widgets.rememberVisualFocusActive(musicRowFocused) && inlineProgress.isBlank(),
        enabled = statusBarHostsHint,
        delayMs = 300L,
    )

    Spacer(Modifier.height(if (hideStatusBar) 6.dp else 12.dp))
    if (showStatusRow) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp)
                .padding(bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Text(
                    text = headingText,
                    color = c.foreground,
                    fontSize = if (viewport.isTv) 15.5.sp else 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (localOnlineSplit.isNotEmpty() && !viewport.isCompactBody) {
                    Box(Modifier.width(1.dp).height(11.dp).background(c.line))
                    Text(
                        text = localOnlineSplit,
                        color = c.muted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (inlineProgress.isNotBlank()) {
                SearchInlineProgressPill(inlineProgress)
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    if (statusBarHostsHint && statusLongPressHintAlpha > 0.001f) {
                        Text(
                            text = "长按更多",
                            color = c.muted.copy(alpha = 0.88f),
                            fontSize = 12.sp,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.graphicsLayer { alpha = statusLongPressHintAlpha },
                        )
                        if (state.sourceSummary.isNotBlank() && !hideStatusBar) {
                            Box(
                                Modifier
                                    .width(1.dp)
                                    .height(10.dp)
                                    .graphicsLayer { alpha = statusLongPressHintAlpha }
                                    .background(c.line),
                            )
                        }
                    }
                    if (state.sourceSummary.isNotBlank() && !hideStatusBar) {
                        Text(
                            text = state.sourceSummary,
                            color = c.muted,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = if (viewport.isCompactBody) 140.dp else 240.dp),
                        )
                    }
                }
            }
        }
    }

    val clearKeywordAction: () -> Unit = {
        if (onClearKeyword != null) onClearKeyword()
        else {
            focus.input.requestIfAttached()
        }
    }
    val retryAction: () -> Unit = {
        if (!inTouchMode) focus.input.requestIfAttached()
        onRetry()
    }
    val resetSourceFilterAction: (() -> Unit)? = onResetSourceFilter?.let { reset ->
        {
            if (!inTouchMode) focus.input.requestIfAttached()
            reset()
        }
    }

    if (searchType != "music") {
        if (entities.isEmpty() && busy) {
            if (showResultSkeleton) {
                SearchPlaceholder(
                    cards = true,
                    portrait = searchType == "artist",
                    columns = columns,
                    rows = 2,
                    horizontalCards = carHorizontalCards,
                )
            }
        } else if (entities.isEmpty()) {
            val failedEmpty = !hasMore && state.failureSummary.isNotBlank()
            val canResetSources = !hasMore && !failedEmpty && state.hasSourceFilter && onResetSourceFilter != null
            PrismEmptyState(
                when {
                    hasMore -> "本页暂无结果"
                    failedEmpty -> "音源搜索异常，暂时未能获取结果。"
                    state.unsupportedTypeHint.isNotBlank() -> state.unsupportedTypeHint
                    canResetSources -> "在已选音源中没有找到「$keyword」的结果。"
                    else -> "没有找到「$keyword」的结果，尝试简短关键词或更换音源。"
                },
                when {
                    hasMore -> "加载更多"
                    failedEmpty -> "重试搜索"
                    canResetSources -> "改用全部音源搜索"
                    else -> "清空关键词"
                },
                when {
                    hasMore -> onLoadMore
                    failedEmpty -> retryAction
                    canResetSources -> resetSourceFilterAction
                    else -> clearKeywordAction
                },
                actionModifier = emptyActionModifier,
                centered = true,
            )
        } else {
            val motion = LocalAuraMotion.current
            val tier = LocalAuraVisualTier.current
            val animateReveal = motion && tier != AuraVisualTier.Lite
            val revealAlpha = remember(searchType, keyword) { Animatable(if (animateReveal) 0f else 1f) }
            LaunchedEffect(searchType, keyword, animateReveal) {
                if (animateReveal && revealAlpha.value < 1f) {
                    revealAlpha.animateTo(1f, tween(120, easing = FastOutSlowInEasing))
                } else if (!animateReveal) {
                    revealAlpha.snapTo(1f)
                }
            }
            val itemCount = entities.size + if (showMore) 1 else 0
            fun itemFocus(index: Int) =
                if (index == entities.size) focus.more.requester else entityFocus(entities[index])
            CompositionLocalProvider(
                LocalBringIntoViewSpec provides rememberEdgeBringIntoViewSpec(12.dp),
                LocalFocusRevealInScroll provides true,
            ) {
                val colGap = when {
                    viewport.isCompactBody -> 12.dp
                    carHorizontalCards -> 12.dp
                    else -> 16.dp
                }
                val rowGap = if (carHorizontalCards) 8.dp else 14.dp
                val entityRowCount = (itemCount + columns - 1) / columns
                val entityRowKeys = remember(entities, searchType, columns, showMore) {
                    uniqueComposeKeys((0 until entityRowCount).toList()) { rowIndex ->
                        val first = entities.getOrNull(rowIndex * columns)
                        if (first != null) "entity-row:${searchEntityFocusKey(searchType, first)}" else "entity-row:more"
                    }
                }
                LazyColumn(
                    Modifier
                        .weight(1f)
                        .padding(bottom = 10.dp)
                        .viewportScrollFade(focus.list)
                        .graphicsLayer { alpha = revealAlpha.value },
                    state = focus.list,
                    verticalArrangement = Arrangement.spacedBy(rowGap),
                    contentPadding = PaddingValues(
                        start = 4.dp,
                        end = 4.dp,
                        top = 6.dp,
                        bottom = maxOf(24.dp, bottomClearance),
                    ),
                ) {
                    items(count = entityRowCount, key = { rowIndex -> entityRowKeys[rowIndex] }) { rowIndex ->
                        val rowStart = rowIndex * columns
                        val rowEnd = minOf((rowIndex + 1) * columns, itemCount)
                        Row(
                            focus.rowLayout
                                .fillMaxWidth()
                                .focusGroup(),
                            horizontalArrangement = Arrangement.spacedBy(colGap),
                        ) {
                            for (index in rowStart until rowEnd) {
                                val entry = entities.getOrNull(index)
                                val cellKey = entry?.let { searchEntityFocusKey(searchType, it) } ?: "more"
                                key(cellKey) {
                                    val cardModifier = (if (entry == null) {
                                        Modifier.focusAnchor(focus.more).then(focus.moreEdges)
                                            .focusProperties { right = FocusRequester.Cancel }
                                    } else {
                                        Modifier.focusRequester(entityFocus(entry))
                                            .then(if (index == 0) Modifier.focusAnchor(focus.entry) else Modifier)
                                            .onFocusChanged { focused ->
                                                if (index == 0) focus.onEntryFocusChanged(focused.isFocused)
                                                if (focused.isFocused) {
                                                    focus.memory.value = Triple(entityFocus(entry), rowIndex, index % columns)
                                                    focus.onResultFocused(searchEntityFocusKey(searchType, entry))
                                                }
                                            }
                                    }).weight(1f)
                                        .keepFocusVisible()
                                        .then(if (rowIndex == 0) Modifier.focusProperties { upTo(focus.chip, focus.input) } else Modifier)
                                        .then(focus.stepRows(index, columns, itemCount, ::itemFocus))
                                    val isEasterEgg = entry?.pluginId == EASTER_EGG_PLUGIN_ID
                                    val cardTitle = entry?.data?.let { data ->
                                        data.optString("title").trim()
                                            .ifBlank { data.optString("name").trim().ifBlank { "未命名" } }
                                    } ?: if (busy) "正在加载…" else if (hasMore) "加载更多" else "已加载全部"
                                    val cardSubtitle = if (entry == null) {
                                        if (busy) "请稍候" else if (hasMore) "继续浏览" else "返回查看结果"
                                    } else {
                                        val creator = if (searchType == "artist") "" else {
                                            entry.data.optString("artist")
                                                .ifBlank { entry.data.optString("author") }
                                                .ifBlank { entry.data.optString("creator") }
                                                .trim()
                                                .takeIf { it.isNotBlank() && it != cardTitle }
                                                .orEmpty()
                                        }
                                        listOf(creator, entry.sourceName)
                                            .filter { it.isNotBlank() }
                                            .joinToString(" · ")
                                    }
                                    SearchEntityCard(
                                        title = cardTitle,
                                        artwork = entry?.data?.let { data ->
                                            data.optString("artwork").ifBlank { data.optString("coverImg") }
                                                .ifBlank { if (searchType == "artist") data.optString("avatar") else "" }
                                        }.orEmpty(),
                                        subtitle = cardSubtitle,
                                        portrait = searchType == "artist",
                                        entityType = searchType,
                                        modifier = cardModifier,
                                        onLongPress = entry?.takeUnless { isEasterEgg }?.let { { onEntityMenu(it, entityFocus(it)) } },
                                        artworkIcon = when {
                                            entry == null -> "chevR"
                                            isEasterEgg -> EASTER_EGG_ARTWORK_ICON
                                            else -> null
                                        },
                                        cardWidth = null,
                                        horizontal = carHorizontalCards,
                                        seedKey = cellKey,
                                        onClick = {
                                            if (entry != null) onOpenEntity(entry)
                                            else if (!busy && hasMore) onLoadMore()
                                        },
                                    )
                                }
                            }
                            repeat(columns - (rowEnd - rowStart)) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                    if (busy) {
                        item(key = "search-loading") {
                            SearchPlaceholder(
                                cards = true,
                                portrait = searchType == "artist",
                                columns = columns,
                                rows = 1,
                                horizontalCards = carHorizontalCards,
                            )
                        }
                    }
                }
            }
        }
    } else {
        if (results.isEmpty() && busy) {
            if (showResultSkeleton) {
                SearchPlaceholder(cards = false, columns = trackColumns, rows = if (trackColumns > 1) 4 else 6)
            }
        } else if (results.isEmpty()) {
            val failedEmpty = !hasMore && state.failureSummary.isNotBlank()
            val canResetSources = !hasMore && !failedEmpty && state.hasSourceFilter && onResetSourceFilter != null
            PrismEmptyState(
                when {
                    hasMore -> "本页暂无歌曲"
                    failedEmpty -> "音源搜索异常，暂时未能获取结果。"
                    canResetSources -> "在已选音源中没有找到「$keyword」的歌曲。"
                    else -> "没有找到「$keyword」的歌曲，尝试简短关键词或更换音源。"
                },
                when {
                    hasMore -> "加载更多"
                    failedEmpty -> "重试搜索"
                    canResetSources -> "改用全部音源搜索"
                    else -> "清空关键词"
                },
                when {
                    hasMore -> onLoadMore
                    failedEmpty -> retryAction
                    canResetSources -> resetSourceFilterAction
                    else -> clearKeywordAction
                },
                actionModifier = emptyActionModifier,
                centered = true,
            )
        } else {
            val motion = LocalAuraMotion.current
            val tier = LocalAuraVisualTier.current
            val animateReveal = motion && tier != AuraVisualTier.Lite
            val revealAlpha = remember(searchType, keyword) { Animatable(if (animateReveal) 0f else 1f) }
            LaunchedEffect(searchType, keyword, animateReveal) {
                if (animateReveal && revealAlpha.value < 1f) {
                    revealAlpha.animateTo(1f, tween(120, easing = FastOutSlowInEasing))
                } else if (!animateReveal) {
                    revealAlpha.snapTo(1f)
                }
            }
            val cols = trackColumns.coerceAtLeast(1)
            val clampedLocal = localCount.coerceIn(0, results.size)
            val resultKeys = remember(results) { uniqueComposeKeys(results) { it.key } }
            val localRows = remember(clampedLocal, cols) {
                buildList<List<Int>> {
                    for (start in 0 until clampedLocal step cols) {
                        add((start until minOf(start + cols, clampedLocal)).toList())
                    }
                }
            }
            val onlineRows = remember(clampedLocal, results.size, cols) {
                buildList<List<Int>> {
                    for (start in clampedLocal until results.size step cols) {
                        add((start until minOf(start + cols, results.size)).toList())
                    }
                }
            }
            val allVisualRows = remember(localRows, onlineRows) { localRows + onlineRows }
            fun songRequester(songIndex: Int): FocusRequester =
                if (songIndex == 0) focus.entry.requester else focus.track(resultKeys[songIndex])

            @Composable
            fun TrackGridRow(visualRowIdx: Int, indices: List<Int>) {
                val lazyRowIdx = musicLazyRowIndex(indices.first(), clampedLocal, cols)
                Row(
                    focus.rowLayout
                        .fillMaxWidth()
                        .focusGroup(),
                    horizontalArrangement = Arrangement.spacedBy(if (cols > 1) 22.dp else 0.dp),
                ) {
                    indices.forEachIndexed { colIdx, songIndex ->
                        key(resultKeys[songIndex]) {
                            val song = results[songIndex]
                            val rowFocus = songRequester(songIndex)
                            if (tabActive) focus.registerTrack(song, rowFocus)
                            SearchTrackRow(
                                song = song,
                                onClick = { onPlay(song) },
                                onMore = { onTrackMenu(song) },
                                current = state.currentSongKey == song.key,
                                local = songIndex < clampedLocal,
                                favorite = song.key in state.favoriteKeys,
                                showMv = song.pluginId in state.mvCapableIds,
                                showDuration = state.showDuration,
                                highlight = keyword,
                                compact = viewport.isCompactBody || carHorizontalCards,
                                showAlbumColumn = !viewport.isCompactBody && !carHorizontalCards && cols == 1,
                                inlineLongPressHint = !statusBarHostsHint,
                                modifier = (if (songIndex == 0) Modifier.focusAnchor(focus.entry)
                                else Modifier.focusRequester(rowFocus))
                                    .weight(1f)
                                    .keepFocusVisible()
                                    .focusProperties {
                                        if (visualRowIdx == 0) upTo(focus.chip, focus.input)
                                        if (colIdx == 0) left = FocusRequester.Cancel
                                        if (colIdx == indices.lastIndex) right = FocusRequester.Cancel
                                    }
                                    .then(focus.stepMusicRows(visualRowIdx, colIdx, allVisualRows, ::songRequester))
                                    .onFocusChanged {
                                        if (songIndex == 0) focus.onEntryFocusChanged(it.isFocused)
                                        if (it.isFocused) {
                                            musicRowFocused = true
                                            focus.memory.value = Triple(rowFocus, lazyRowIdx, colIdx)
                                            focus.onResultFocused(resultKeys[songIndex])
                                        }
                                    },
                            )
                        }
                    }
                    repeat(cols - indices.size) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }

            CompositionLocalProvider(
                LocalBringIntoViewSpec provides rememberEdgeBringIntoViewSpec(12.dp),
                LocalFocusRevealInScroll provides true,
            ) {
                LazyColumn(
                    Modifier
                        .weight(1f)
                        .padding(top = 2.dp, bottom = 10.dp)
                        .onFocusChanged { if (!it.hasFocus) musicRowFocused = false }
                        .viewportScrollFade(focus.list)
                        .graphicsLayer { alpha = revealAlpha.value },
                    state = focus.list,
                    verticalArrangement = Arrangement.spacedBy(if (cols > 1) 6.dp else 4.dp),
                    contentPadding = PaddingValues(
                        start = 4.dp,
                        end = 4.dp,
                        top = 4.dp,
                        bottom = maxOf(16.dp, bottomClearance),
                    ),
                ) {
                    if (clampedLocal > 0) {
                        item(key = "local-header") {
                            Text(
                                "本机曲库 · 收藏 / 歌单 / 最近",
                                color = c.accent,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(start = 6.dp, top = 2.dp, bottom = 4.dp),
                            )
                        }
                        items(
                            count = localRows.size,
                            key = { r -> "local-row:${resultKeys[localRows[r].first()]}" },
                        ) { r ->
                            TrackGridRow(visualRowIdx = r, indices = localRows[r])
                        }
                    }
                    if (onlineRows.isNotEmpty()) {
                        if (clampedLocal > 0) {
                            item(key = "online-header") {
                                Column(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 4.dp)) {
                                    Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
                                    Spacer(Modifier.height(8.dp))
                                    Text(
                                        "在线音源结果",
                                        color = c.muted,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.padding(start = 6.dp),
                                    )
                                }
                            }
                        }
                        items(
                            count = onlineRows.size,
                            key = { r -> "online-row:${resultKeys[onlineRows[r].first()]}" },
                        ) { r ->
                            TrackGridRow(visualRowIdx = localRows.size + r, indices = onlineRows[r])
                        }
                    }
                    if (busy && clampedLocal > 0 && results.size == clampedLocal) {
                        item(key = "online-loading") {
                            Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                                Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    "正在查询在线音源…",
                                    color = c.muted,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(start = 6.dp, bottom = 6.dp),
                                )
                                SearchPlaceholder(cards = false, columns = cols, rows = if (cols > 1) 3 else 4)
                            }
                        }
                    }
                    if (showMore) {
                        item(key = "search-more") {
                            SearchPageFooter(
                                busy,
                                hasMore,
                                onLoadMore,
                                focus.rowLayout
                                    .keepFocusVisible()
                                    .focusAnchor(focus.more)
                                    .onFocusChanged { if (it.isFocused) musicRowFocused = false }
                                    .then(focus.moreEdges),
                            )
                            if (busy) SearchPlaceholder(cards = false, columns = cols, rows = 2)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchInlineProgressPill(text: String, modifier: Modifier = Modifier) {
    val c = LocalPrismColors.current
    val shape = RoundedCornerShape(999.dp)
    Row(
        modifier
            .clip(shape)
            .background(c.accent.copy(alpha = if (c.isLight) .12f else .14f))
            .padding(horizontal = 10.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(5.dp).clip(CircleShape).background(c.accent))
        Text(
            text,
            color = c.accent,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun SearchPageFooter(
    loading: Boolean,
    hasMore: Boolean,
    onLoad: () -> Unit,
    modifier: Modifier,
) {
    val actionable = hasMore && !loading
    Box(
        Modifier.fillMaxWidth().padding(vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        PrismAction(
            if (loading) "正在加载…" else if (hasMore) "加载更多" else "已加载全部",
            { if (actionable) onLoad() },
            modifier.widthIn(min = 160.dp).alpha(if (actionable) 1f else .6f),
            primary = hasMore,
            enabled = true,
            icon = if (loading) "history" else if (hasMore) "plus" else "check",
        )
    }
}

private fun Modifier.skeletonBlock(
    color: Color,
    shape: Shape,
    minAlpha: Float,
    deltaAlpha: Float,
    sweepState: State<Float>?,
): Modifier = this
    .clip(shape)
    .drawBehind {
        val s = sweepState?.value ?: 0.4f
        drawRect(color.copy(alpha = minAlpha + deltaAlpha * s))
    }

@Composable
internal fun SearchPlaceholder(
    cards: Boolean,
    portrait: Boolean = false,
    columns: Int = 6,
    rows: Int = if (cards) 2 else 6,
    suggestionCards: Boolean = false,
    horizontalCards: Boolean = false,
) {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    val tier = LocalAuraVisualTier.current
    val tabActive = LocalShellTabActive.current
    val shellObscured = LocalShellObscured.current
    val sweepState = if (motion && tier != AuraVisualTier.Lite && tabActive && !shellObscured) {
        rememberInfiniteTransition(label = "search skeleton").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(1350, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "skeleton pulse",
        )
    } else null
    fun Modifier.baseBlock(shape: Shape) =
        skeletonBlock(c.foreground, shape, .065f, .055f, sweepState)
    fun Modifier.softBlock(shape: Shape) =
        skeletonBlock(c.foreground, shape, .04f, .035f, sweepState)
    if (cards && suggestionCards) {
        Column(
            Modifier.fillMaxWidth().padding(bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            repeat(rows) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    repeat(columns) { col ->
                        val imageShape = if (portrait) CircleShape else RoundedCornerShape(10.dp)
                        Row(
                            Modifier.weight(1f)
                                .height(84.dp)
                                .background(c.lift, PrismCardShape)
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(Modifier.size(64.dp).baseBlock(imageShape))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Box(
                                    Modifier.fillMaxWidth(if (col % 2 == 0) .72f else .58f)
                                        .height(14.dp)
                                        .baseBlock(RoundedCornerShape(6.dp)),
                                )
                                Box(
                                    Modifier.fillMaxWidth(.48f)
                                        .height(11.dp)
                                        .softBlock(RoundedCornerShape(5.dp)),
                                )
                                Box(
                                    Modifier.width(34.dp)
                                        .height(12.dp)
                                        .softBlock(RoundedCornerShape(6.dp)),
                                )
                            }
                        }
                    }
                }
            }
        }
    } else if (cards && horizontalCards) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            repeat(rows) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    repeat(columns) { col ->
                        val shape = if (portrait) CircleShape else RoundedCornerShape(10.dp)
                        Row(
                            Modifier.weight(1f).padding(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(Modifier.size(58.dp).baseBlock(shape))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Box(
                                    Modifier.fillMaxWidth(if (col % 2 == 0) .78f else .64f)
                                        .height(13.dp)
                                        .baseBlock(RoundedCornerShape(5.dp)),
                                )
                                Box(
                                    Modifier.fillMaxWidth(.48f)
                                        .height(10.dp)
                                        .softBlock(RoundedCornerShape(4.dp)),
                                )
                            }
                        }
                    }
                }
            }
        }
    } else if (cards) {
        val captionHeight = prismSheetCaptionHeight()
        Column(
            Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 6.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            repeat(rows) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    repeat(columns) { col ->
                        val shape = if (portrait) CircleShape else RoundedCornerShape(11.dp)
                        Column(
                            Modifier.weight(1f).padding(6.dp),
                            horizontalAlignment = if (portrait) Alignment.CenterHorizontally else Alignment.Start,
                        ) {
                            Box(Modifier.fillMaxWidth(if (portrait) 0.92f else 1f).aspectRatio(1f).baseBlock(shape))
                            Spacer(Modifier.height(8.dp))
                            if (portrait) {
                                Box(
                                    Modifier.fillMaxWidth(if (col % 2 == 0) .76f else .62f)
                                        .height(14.dp)
                                        .baseBlock(RoundedCornerShape(6.dp)),
                                )
                                Spacer(Modifier.height(4.dp))
                                Box(
                                    Modifier.fillMaxWidth(.44f)
                                        .height(11.dp)
                                        .softBlock(RoundedCornerShape(5.dp)),
                                )
                            } else {
                                Column(
                                    Modifier.fillMaxWidth().heightIn(min = captionHeight),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Box(
                                        Modifier.fillMaxWidth(if (col % 2 == 0) .84f else .72f)
                                            .height(13.dp)
                                            .baseBlock(RoundedCornerShape(6.dp)),
                                    )
                                    Box(
                                        Modifier.fillMaxWidth(.48f)
                                            .height(11.dp)
                                            .softBlock(RoundedCornerShape(5.dp)),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    } else {
        val trackCols = columns.coerceIn(1, 2)
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            repeat(rows) { rowIdx ->
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(if (trackCols > 1) 22.dp else 0.dp),
                ) {
                    repeat(trackCols) { colIdx ->
                        Row(
                            Modifier.weight(1f).height(56.dp).padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(Modifier.size(46.dp).baseBlock(RoundedCornerShape(7.dp)))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Box(
                                    Modifier.fillMaxWidth(if ((rowIdx + colIdx) % 3 == 0) .58f else .46f)
                                        .height(12.dp)
                                        .baseBlock(RoundedCornerShape(6.dp)),
                                )
                                Box(
                                    Modifier.fillMaxWidth(if ((rowIdx + colIdx) % 2 == 0) .38f else .44f)
                                        .height(9.dp)
                                        .softBlock(RoundedCornerShape(4.dp)),
                                )
                            }
                            Box(Modifier.width(34.dp).height(10.dp).softBlock(RoundedCornerShape(5.dp)))
                        }
                    }
                }
            }
        }
    }
}
