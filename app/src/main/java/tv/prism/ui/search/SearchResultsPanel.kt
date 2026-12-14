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
import androidx.compose.foundation.lazy.itemsIndexed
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
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismCardShape
import tv.prism.ui.widgets.PrismEmptyState
import tv.prism.ui.widgets.PrismTrackHeader
import tv.prism.ui.widgets.PrismTrackRow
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
    val memory: MutableState<Triple<FocusRequester, Int, Int>?>,
    val registerTrack: (Song, FocusRequester) -> Unit,
    val onEntryFocusChanged: (Boolean) -> Unit = {},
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
    hideTrackHeader: Boolean = false,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val inTouchMode = rememberInTouchMode()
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
    val emptyActionModifier = Modifier.focusAnchor(focus.entry)
        .onFocusChanged { focus.onEntryFocusChanged(it.isFocused) }
        .then(if (hasMore) Modifier.focusAnchor(focus.more).then(focus.moreEdges) else Modifier)
    fun entityFocus(entry: SearchEntity) =
        focus.card(searchEntityFocusKey(searchType, entry))

    Spacer(Modifier.height(if (searchType == "music") 18.dp else 14.dp))
    if (searchType == "music") {
        val resultCount = results.size
        val countText = if (resultCount > 0) {
            if (localCount > 0) "本机 $localCount · 在线 ${resultCount - localCount}" else "$resultCount 条"
        } else ""
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "搜索结果",
                    color = c.foreground,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (inlineProgress.isNotBlank()) {
                    Spacer(Modifier.width(8.dp))
                    val pillLabel = if (countText.isNotEmpty()) "$countText · $inlineProgress" else inlineProgress
                    SearchInlineProgressPill(pillLabel, Modifier.weight(1f, fill = false))
                } else if (countText.isNotEmpty()) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        countText,
                        color = c.muted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }
            if (resultCount > 0 && !viewport.isCompactBody) {
                Text(
                    if (inTouchMode) "点 ⋯ 或长按：收藏 / 找歌手" else "长按确定键：收藏 / 找歌手",
                    color = c.muted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
    } else if (entities.isNotEmpty() || inlineProgress.isNotBlank()) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "搜索结果",
                color = c.muted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
            if (entities.isNotEmpty()) {
                Box(Modifier.width(1.dp).height(11.dp).background(c.line))
                Text(
                    "${entities.size} 条",
                    color = c.muted,
                    fontSize = 12.sp,
                    maxLines = 1,
                )
            }
            if (inlineProgress.isNotBlank()) {
                SearchInlineProgressPill(inlineProgress, Modifier.weight(1f, fill = false))
            }
        }
    }
    if (searchType != "music") {
        if (entities.isEmpty() && busy) {
            if (showResultSkeleton) {
                SearchPlaceholder(cards = true, portrait = searchType == "artist", columns = columns, rows = 2)
            }
        } else if (entities.isEmpty()) {
            val failedEmpty = !hasMore && state.failureSummary.isNotBlank()
            PrismEmptyState(
                when {
                    hasMore -> "本页暂无结果"
                    failedEmpty -> "音源搜索异常，暂时未能获取结果。"
                    else -> "没有找到「$keyword」的结果。可以换关键词或搜索类型。"
                },
                when {
                    hasMore -> "加载更多"
                    failedEmpty -> "重试搜索"
                    else -> "修改关键词"
                },
                when {
                    hasMore -> onLoadMore
                    failedEmpty -> onRetry
                    else -> ({ focus.input.requestIfAttached(); Unit })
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
                val fluidEntityCards = viewport.isCompactWidth
                LazyColumn(
                    Modifier.weight(1f).padding(bottom = 10.dp).viewportScrollFade(focus.list).graphicsLayer { alpha = revealAlpha.value },
                    state = focus.list,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(
                        start = 10.dp,
                        end = 10.dp,
                        top = 12.dp,
                        bottom = maxOf(24.dp, bottomClearance),
                    ),
                ) {
                    items((itemCount + columns - 1) / columns) { rowIndex ->
                        val rowStart = rowIndex * columns
                        val rowEnd = minOf((rowIndex + 1) * columns, itemCount)
                        Row(
                            focus.rowLayout
                                .then(if (fluidEntityCards) Modifier.fillMaxWidth() else Modifier)
                                .focusGroup(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            for (index in rowStart until rowEnd) {
                                val entry = entities.getOrNull(index)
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
                                            }
                                        }
                                }).then(if (fluidEntityCards) Modifier.weight(1f) else Modifier)
                                    .keepFocusVisible()
                                    .then(if (rowIndex == 0) Modifier.focusProperties { upTo(focus.chip, focus.input) } else Modifier)
                                    .then(focus.stepRows(index, columns, itemCount, ::itemFocus))
                                val isEasterEgg = entry?.pluginId == EASTER_EGG_PLUGIN_ID
                                val cardTitle = entry?.data?.let { data ->
                                    data.optString("title").ifBlank { data.optString("name").ifBlank { "未命名" } }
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
                                    modifier = cardModifier,
                                    onLongPress = entry?.takeUnless { isEasterEgg }?.let { { onEntityMenu(it, entityFocus(it)) } },
                                    artworkIcon = when {
                                        entry == null -> "chevR"
                                        isEasterEgg -> EASTER_EGG_ARTWORK_ICON
                                        else -> null
                                    },
                                    cardWidth = if (fluidEntityCards) null else 132.dp,
                                    onClick = {
                                        if (entry != null) onOpenEntity(entry)
                                        else if (!busy && hasMore) onLoadMore()
                                    },
                                )
                            }
                            if (fluidEntityCards) {
                                repeat(columns - (rowEnd - rowStart)) {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                    if (busy) {
                        item(key = "search-loading") {
                            SearchPlaceholder(cards = true, portrait = searchType == "artist", columns = columns, rows = 1)
                        }
                    }
                }
            }
        }
    } else {
        if (results.isNotEmpty() && !hideTrackHeader && !viewport.isCompactBody) {
            PrismTrackHeader(showDuration = state.showDuration)
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        }
        if (results.isEmpty() && busy) {
            if (showResultSkeleton) SearchPlaceholder(cards = false, rows = 6)
        } else if (results.isEmpty()) {
            val failedEmpty = !hasMore && state.failureSummary.isNotBlank()
            PrismEmptyState(
                when {
                    hasMore -> "本页暂无歌曲"
                    failedEmpty -> "音源搜索异常，暂时未能获取结果。"
                    else -> "没有找到「$keyword」的歌曲。可以换关键词或音源。"
                },
                when {
                    hasMore -> "加载更多"
                    failedEmpty -> "重试搜索"
                    else -> "修改关键词"
                },
                when {
                    hasMore -> onLoadMore
                    failedEmpty -> onRetry
                    else -> ({ focus.input.requestIfAttached(); Unit })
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
            val resultKeys = remember(results) { uniqueComposeKeys(results) { it.key } }
            CompositionLocalProvider(
                LocalBringIntoViewSpec provides rememberEdgeBringIntoViewSpec(12.dp),
                LocalFocusRevealInScroll provides true,
            ) {
                LazyColumn(
                    Modifier.weight(1f).padding(top = 4.dp, bottom = 10.dp).viewportScrollFade(focus.list).graphicsLayer { alpha = revealAlpha.value },
                    state = focus.list,
                    contentPadding = PaddingValues(top = 10.dp, bottom = maxOf(14.dp, bottomClearance)),
                ) {
                    itemsIndexed(results, key = { index, _ -> resultKeys[index] }) { index, song ->
                        if (localCount > 0 && index == 0) {
                            Text(
                                "本机曲库 · 收藏 / 歌单 / 最近",
                                color = c.accent,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(start = 12.dp, bottom = 6.dp),
                            )
                        } else if (localCount > 0 && index == localCount) {
                            Box(Modifier.fillMaxWidth().padding(vertical = 8.dp).height(1.dp).background(c.line))
                            Text(
                                "在线音源结果",
                                color = c.muted,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(start = 12.dp, bottom = 6.dp),
                            )
                        }
                        val rowFocus = if (index == 0) focus.entry.requester else focus.track(song.key)
                        focus.registerTrack(song, rowFocus)
                        PrismTrackRow(
                            song,
                            if (localCount > 0 && index >= localCount) index - localCount else index,
                            { onPlay(song) },
                            current = state.currentSongKey == song.key,
                            qualityTag = if (index < localCount) "本机" else null,
                            showMv = song.pluginId in state.mvCapableIds,
                            favorite = song.key in state.favoriteKeys,
                            showDuration = state.showDuration,
                            highlight = keyword,
                            onLongPress = { onTrackMenu(song) },
                            modifier =
                                (if (index == 0) Modifier.focusAnchor(focus.entry)
                                    else Modifier.focusRequester(rowFocus))
                                    .then(focus.rowLayout)
                                    .then(
                                        if (index == 0)
                                            Modifier.focusProperties { upTo(focus.chip, focus.input) }
                                        else Modifier
                                    )
                                    .then(
                                        focus.stepRows(index, 1, results.size) { i ->
                                            if (i == 0) focus.entry.requester
                                            else focus.track(results[i].key)
                                        }
                                    )
                                    .onFocusChanged {
                                        if (index == 0) focus.onEntryFocusChanged(it.isFocused)
                                        if (it.isFocused) {
                                            focus.memory.value = Triple(rowFocus, index, -1)
                                        }
                                    },
                        )
                    }
                    if (busy && localCount > 0 && results.size == localCount) {
                        item(key = "online-loading") {
                            Box(Modifier.fillMaxWidth().padding(vertical = 8.dp).height(1.dp).background(c.line))
                            Text(
                                "正在查询在线音源…",
                                color = c.muted,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(start = 12.dp, bottom = 8.dp),
                            )
                            SearchPlaceholder(cards = false, rows = 4)
                        }
                    }
                    if (showMore)
                        item(key = "search-more") {
                            SearchPageFooter(
                                busy,
                                hasMore,
                                onLoadMore,
                                focus.rowLayout
                                    .keepFocusVisible()
                                    .focusAnchor(focus.more)
                                    .then(focus.moreEdges),
                            )
                            if (busy) SearchPlaceholder(cards = false, rows = 3)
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
) {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    val sweepState = if (motion) {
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
    } else if (cards) {
        val captionHeight = prismSheetCaptionHeight()
        val fluidSkeletonCards = LocalPrismViewport.current.isCompactWidth
        Column(
            Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            repeat(rows) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    repeat(columns) { col ->
                        val shape = if (portrait) CircleShape else RoundedCornerShape(12.dp)
                        Column(
                            (if (fluidSkeletonCards) Modifier.weight(1f) else Modifier.width(132.dp))
                                .padding(6.dp),
                            horizontalAlignment = if (portrait) Alignment.CenterHorizontally else Alignment.Start,
                        ) {
                            Box(Modifier.fillMaxWidth().aspectRatio(1f).baseBlock(shape))
                            Spacer(Modifier.height(8.dp))
                            if (portrait) {
                                Box(
                                    Modifier.fillMaxWidth(if (col % 2 == 0) .76f else .62f)
                                        .height(15.dp)
                                        .baseBlock(RoundedCornerShape(6.dp)),
                                )
                                Spacer(Modifier.height(3.dp))
                                Box(
                                    Modifier.fillMaxWidth(.44f)
                                        .height(12.dp)
                                        .softBlock(RoundedCornerShape(5.dp)),
                                )
                            } else {
                                Column(
                                    Modifier.fillMaxWidth().heightIn(min = captionHeight),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Box(
                                        Modifier.fillMaxWidth(if (col % 2 == 0) .84f else .72f)
                                            .height(14.dp)
                                            .baseBlock(RoundedCornerShape(6.dp)),
                                    )
                                    Box(
                                        Modifier.fillMaxWidth(if (col % 2 == 0) .56f else .48f)
                                            .height(14.dp)
                                            .baseBlock(RoundedCornerShape(6.dp)),
                                    )
                                    Box(
                                        Modifier.fillMaxWidth(.42f)
                                            .height(12.dp)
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
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            repeat(rows) { index ->
                Row(
                    Modifier.fillMaxWidth().height(50.dp).padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(Modifier.width(22.dp).height(10.dp).softBlock(RoundedCornerShape(5.dp)))
                    Box(Modifier.size(38.dp).baseBlock(RoundedCornerShape(7.dp)))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(
                            Modifier.fillMaxWidth(if (index % 3 == 0) .42f else if (index % 3 == 1) .54f else .36f)
                                .height(11.dp)
                                .baseBlock(RoundedCornerShape(6.dp)),
                        )
                        Box(
                            Modifier.fillMaxWidth(if (index % 2 == 0) .26f else .32f)
                                .height(8.dp)
                                .softBlock(RoundedCornerShape(4.dp)),
                        )
                    }
                    Box(Modifier.width(48.dp).height(10.dp).softBlock(RoundedCornerShape(5.dp)))
                    Box(Modifier.width(34.dp).height(10.dp).softBlock(RoundedCornerShape(5.dp)))
                }
            }
        }
    }
}
