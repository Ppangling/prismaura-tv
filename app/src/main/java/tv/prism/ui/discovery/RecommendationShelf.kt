package tv.prism.ui.discovery

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import org.json.JSONObject
import tv.prism.catalog.Discovery
import tv.prism.sources.Plugin
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.MusicArtwork
import tv.prism.ui.widgets.PrismInteractiveSurface
import tv.prism.ui.widgets.PrismSkeletonLine
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.focusedMarquee
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberVisualFocusActive
import tv.prism.ui.widgets.rememberVisualHoverActive
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.tvClickable

@Composable
private fun ShelfSkeletonRow(
    cols: Int,
    cardWidth: Dp,
    gap: Dp,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(gap),
    ) {
        repeat(cols.coerceAtMost(7)) { idx ->
            Column(
                Modifier.width(cardWidth),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PrismSkeletonLine(
                    label = "",
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(3.dp)),
                )
                PrismSkeletonLine(
                    label = if (idx == 0) "正在加载" else "",
                    modifier = Modifier.fillMaxWidth(0.76f).height(12.dp),
                )
            }
        }
    }
}

/**
 * Room 06.3 editorial recommendations shelf (.galleryline):
 * - Header: Left serif "推荐歌单" + Right lightweight inline `.tagBar` (`全部` + up to 3 pinned tags + `|` + `全部分类 ›`).
 *   If the selected tag isn't among the quick slots, it replaces the last quick slot.
 *   If the source has no `recommendTags` capability, `.tagBar` is hidden completely.
 * - Horizontal `.shelf`: Shows remaining playlists (strictly omitting item 0 when [skipLeadingItem] is true
 *   because item 0 is already promoted as the top editorial Lead), 7 cards across on TV with 20.dp spacing.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun RecommendationShelf(
    sourceName: String,
    recommendations: List<JSONObject>,
    recommendationTags: List<JSONObject>,
    recommendationPinnedCount: Int = 0,
    recommendationTag: JSONObject,
    recommendationLoading: Boolean,
    recommendationMore: Boolean,
    recommendationStatus: String,
    onSelectTag: (JSONObject) -> Unit,
    onMore: () -> Unit,
    up: FocusRequester,
    entry: FocusAnchor,
    firstCard: FocusAnchor,
    below: FocusAnchor,
    cardFocus: (JSONObject) -> FocusRequester,
    edges: (Int) -> Modifier,
    rowState: LazyListState,
    onMenu: (JSONObject, FocusRequester) -> Unit,
    modifier: Modifier = Modifier,
    availableSources: List<Plugin> = emptyList(),
    currentSource: Plugin? = null,
    onSelectSource: ((String) -> Unit)? = null,
    recommendationTagGroups: List<Pair<String, List<JSONObject>>> = emptyList(),
    hasRecommendTags: Boolean = (currentSource?.capabilities?.has("recommendTags") == true) ||
        recommendationTags.isNotEmpty() ||
        recommendationTagGroups.isNotEmpty(),
    skipLeadingItem: Boolean = false,
    tagBarSelectedFocus: FocusAnchor? = null,
    onUpFromTagBar: (() -> Unit)? = null,
    onUpFromShelf: (() -> Unit)? = null,
    moreEdges: (FocusRequester) -> Modifier = { Modifier },
    miniAnchor: FocusAnchor? = null,
    onOpen: (JSONObject) -> Unit,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val inTouchMode = rememberInTouchMode()
    val latestInTouchMode by rememberUpdatedState(inTouchMode)
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val scope = rememberCoroutineScope()

    val shelfItems = remember(recommendations, skipLeadingItem) {
        if (skipLeadingItem) recommendations.drop(1) else recommendations
    }
    val tagId = recommendationTag.optString("id")
    var focusedIndex by remember { mutableIntStateOf(-1) }
    var pagingIndex by remember(tagId, sourceName) { mutableStateOf<Int?>(null) }
    val moreFocus = remember { FocusRequester() }
    val pendingIndex = pagingIndex
    LaunchedEffect(shelfItems.size, recommendationLoading, recommendationMore, pendingIndex) {
        val index = pendingIndex ?: return@LaunchedEffect
        if (recommendationLoading) return@LaunchedEffect
        if (!latestInTouchMode && shelfItems.size == index && !recommendationMore && focusedIndex == index) {
            val previous = shelfItems.lastIndex
            if (previous >= 0) {
                cardFocus(shelfItems[previous]).requestAfterScroll { rowState.scrollToItem(previous) }
            } else {
                (tagBarSelectedFocus ?: entry).requestIfAttached()
            }
        }
        pagingIndex = null
    }

    var categoriesOpen by remember { mutableStateOf(false) }
    var pendingReturnTagId by remember { mutableStateOf<String?>(null) }
    var wasCategoriesOpen by remember { mutableStateOf(false) }

    val defaultCategory = remember { FocusAnchor() }
    val moreCategory = remember { FocusAnchor() }
    val categoryAnchors = remember { mutableMapOf<String, FocusAnchor>() }
    fun categoryAnchor(id: String): FocusAnchor = when (id) {
        "default" -> defaultCategory
        "more" -> moreCategory
        else -> categoryAnchors.getOrPut(id) { FocusAnchor() }
    }

    val choices = remember(recommendationTags, recommendationPinnedCount) {
        Discovery.recommendationChoices(recommendationTags, recommendationPinnedCount)
    }
    val showTagBar = hasRecommendTags && (choices.isNotEmpty() || recommendationTagGroups.isNotEmpty())
    val compactBody = viewport.isCompactBody
    val short = viewport.isShortHeight
    val isFlatUntitled = remember(recommendationPinnedCount, recommendationTagGroups) {
        recommendationPinnedCount == 0 && recommendationTagGroups.none { it.first.isNotBlank() }
    }

    // Room 06.3 tagBar: `全部` + up to 3 quick tags (or just `全部` on narrow/flat) + `|` + `全部分类 ›`.
    // When the active tag is outside the quick slots, replace the last quick slot (or append on narrow/flat).
    val quickTags = remember(choices, compactBody, isFlatUntitled, tagId, recommendationTag) {
        val base = if (compactBody || isFlatUntitled) {
            emptyList()
        } else {
            choices.take(Discovery.QUICK_CATEGORY_SLOTS)
        }.toMutableList()
        if (tagId.isNotEmpty() && base.none { it.second.optString("id") == tagId }) {
            val matched = choices.firstOrNull { it.second.optString("id") == tagId }
                ?: (recommendationTag.optString("title").trim().ifBlank { "分类" } to recommendationTag)
            if (base.isNotEmpty()) {
                base[base.lastIndex] = matched
            } else {
                base.add(matched)
            }
        }
        base.toList()
    }
    val showAllTagsButton = showTagBar && choices.isNotEmpty()
    val tagBarEntries = remember(showTagBar, quickTags, showAllTagsButton) {
        if (!showTagBar) {
            emptyList()
        } else {
            buildList {
                add("default")
                quickTags.forEach { (_, tag) -> add("tag:${tag.optString("id")}") }
                if (showAllTagsButton) add("more")
            }
        }
    }
    val selectedBarId = remember(tagId, tagBarEntries) {
        when {
            tagId.isEmpty() -> "default"
            "tag:$tagId" in tagBarEntries -> "tag:$tagId"
            "more" in tagBarEntries -> "more"
            else -> "default"
        }
    }

    // Restore focus accurately to the selected tag button (or `全部分类`) after closing DiscoverTagsSheet.
    LaunchedEffect(categoriesOpen, windowFocused) {
        if (categoriesOpen) {
            wasCategoriesOpen = true
            return@LaunchedEffect
        }
        if (!wasCategoriesOpen || !windowFocused) return@LaunchedEffect
        wasCategoriesOpen = false
        val targetTagKey = pendingReturnTagId
        pendingReturnTagId = null
        if (latestInTouchMode) return@LaunchedEffect
        repeat(6) {
            withFrameNanos { }
            val desired = targetTagKey?.let(::categoryAnchor)
            if (desired != null && desired.requestIfAttached()) return@LaunchedEffect
            if (moreCategory.requestIfAttached()) return@LaunchedEffect
            if (defaultCategory.requestIfAttached()) return@LaunchedEffect
        }
    }

    val cardPositions = remember { mutableMapOf<Int, LayoutCoordinates>() }
    val categoryPositions = remember { mutableMapOf<String, LayoutCoordinates>() }
    fun centerX(coordinates: LayoutCoordinates?): Float? =
        coordinates?.takeIf { it.isAttached }?.let { it.positionInRoot().x + it.size.width / 2f }

    fun focusShelfFromTagBar(tagKey: String) {
        scope.launch {
            if (shelfItems.isEmpty() && recommendationMore) {
                if (moreFocus.requestAfterScroll { rowState.scrollToItem(0) }) return@launch
            }
            if (shelfItems.isEmpty()) {
                if (!below.requestIfAttached()) miniAnchor?.requestIfAttached()
                return@launch
            }
            val x = centerX(categoryPositions[tagKey])
            val layout = rowState.layoutInfo
            val closest = layout.visibleItemsInfo
                .filter {
                    it.index in shelfItems.indices &&
                        it.offset < layout.viewportEndOffset && it.offset + it.size > layout.viewportStartOffset
                }
                .mapNotNull { item -> centerX(cardPositions[item.index])?.let { item.index to it } }
                .minByOrNull { (_, cardX) -> if (x == null) 0f else kotlin.math.abs(cardX - x) }
                ?.first
            val target = closest ?: 0
            cardFocus(shelfItems[target]).requestAfterScroll { rowState.scrollToItem(target) }
        }
    }

    val upFromTagBarModifier = Modifier.onPreviewKeyEvent { event ->
        if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp && onUpFromTagBar != null) {
            onUpFromTagBar()
            true
        } else {
            false
        }
    }

    val upFromShelfModifier = Modifier.onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown || event.key != Key.DirectionUp) return@onPreviewKeyEvent false
        if (showTagBar) {
            val targetAnchor = categoryAnchor(selectedBarId)
            if (targetAnchor.requestIfAttached() || moreCategory.requestIfAttached()) {
                return@onPreviewKeyEvent true
            }
        }
        if (onUpFromShelf != null) {
            onUpFromShelf()
            true
        } else if (onUpFromTagBar != null) {
            onUpFromTagBar()
            true
        } else {
            runCatching { up.requestFocus() }.getOrDefault(false)
        }
    }

    val shelfCols = when {
        viewport.isUltraNarrowWidth -> 2
        compactBody -> 3
        viewport.isExpandedWidth -> 7
        else -> 5
    }
    val shelfGap = if (compactBody) 12.dp else 20.dp
    val cardWidth = ((viewport.pageBodyWidth - 12.dp - shelfGap * (shelfCols - 1)) / shelfCols.toFloat())
        .coerceAtLeast(88.dp)

    Column(
        modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(if (short) 4.dp else 6.dp),
    ) {
        val tagBarContent: @Composable () -> Unit = {
            if (showTagBar) {
                val tagScroll = rememberScrollState()
                CompositionLocalProvider(
                    LocalBringIntoViewSpec provides rememberEdgeBringIntoViewSpec(8.dp),
                    LocalFocusRevealInScroll provides true,
                ) {
                    Row(
                        Modifier.horizontalScroll(tagScroll),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(if (compactBody) 2.dp else 4.dp),
                    ) {
                        val allIds = tagBarEntries
                        fun barButtonModifier(barId: String, index: Int): Modifier {
                            val isSelectedAnchor = barId == selectedBarId
                            val leftTarget = allIds.getOrNull(index - 1)?.let { categoryAnchor(it).requester }
                            val rightTarget = allIds.getOrNull(index + 1)?.let { categoryAnchor(it).requester }
                            return Modifier
                                .then(if (isSelectedAnchor && tagBarSelectedFocus != null) Modifier.focusAnchor(tagBarSelectedFocus) else Modifier)
                                .then(if (isSelectedAnchor && !skipLeadingItem) Modifier.focusAnchor(entry) else Modifier)
                                .focusAnchor(categoryAnchor(barId))
                                .onPlaced { categoryPositions[barId] = it }
                                .then(upFromTagBarModifier)
                                .focusProperties {
                                    if (onUpFromTagBar == null) this.up = up
                                    left = leftTarget ?: FocusRequester.Cancel
                                    right = rightTarget ?: FocusRequester.Cancel
                                }
                                .onPreviewKeyEvent { event ->
                                    if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
                                        focusShelfFromTagBar(barId)
                                        true
                                    } else {
                                        false
                                    }
                                }
                        }

                        var barIdx = 0
                        TagBarButton(
                            label = "全部",
                            selected = tagId.isEmpty(),
                            compact = compactBody,
                            modifier = barButtonModifier("default", barIdx++),
                            onClick = { onSelectTag(JSONObject().put("id", "").put("title", "推荐")) },
                        )
                        quickTags.forEach { (label, tag) ->
                            val id = tag.optString("id")
                            TagBarButton(
                                label = label,
                                selected = tagId == id,
                                compact = compactBody,
                                modifier = barButtonModifier("tag:$id", barIdx++),
                                onClick = { onSelectTag(tag) },
                            )
                        }
                        if (showAllTagsButton) {
                            Box(
                                Modifier
                                    .padding(horizontal = if (compactBody) 4.dp else 6.dp)
                                    .width(1.dp)
                                    .height(13.dp)
                                    .background(c.line),
                            )
                            TagBarButton(
                                label = if (viewport.isTightBody) "分类" else "全部分类",
                                selected = categoriesOpen,
                                compact = compactBody,
                                trailingChevron = true,
                                modifier = barButtonModifier("more", barIdx),
                                onClick = { categoriesOpen = true },
                            )
                        }
                    }
                }
            }
        }

        // Room 06.3 `.galleryline > .edithead`: Left serif "推荐歌单", right inline `.tagBar`
        if (viewport.isUltraTightBody && showTagBar) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "推荐歌单",
                    color = c.foreground,
                    fontFamily = FontFamily.Serif,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                tagBarContent()
            }
        } else {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "推荐歌单",
                    color = c.foreground,
                    fontFamily = FontFamily.Serif,
                    fontSize = if (compactBody) 18.sp else 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.weight(1f))
                tagBarContent()
            }
        }

        when {
            shelfItems.isEmpty() && !recommendationMore && pagingIndex == null -> {
                if (recommendationLoading) {
                    ShelfSkeletonRow(cols = shelfCols, cardWidth = cardWidth, gap = shelfGap)
                } else if (!skipLeadingItem && recommendationStatus.isNotBlank()) {
                    Text(
                        text = recommendationStatus,
                        color = c.muted,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
                    )
                }
            }

            else -> {
                LazyRow(
                    state = rowState,
                    horizontalArrangement = Arrangement.spacedBy(shelfGap),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 3.dp),
                ) {
                    val showMore = recommendationMore || pagingIndex == shelfItems.size
                    val totalCards = shelfItems.size + if (showMore) 1 else 0
                    items(totalCards) { index ->
                        val sheet = shelfItems.getOrNull(index)
                        val focus = if (sheet != null) cardFocus(sheet) else moreFocus
                        val baseModifier = Modifier
                            .focusRequester(focus)
                            .then(if (index == 0) Modifier.focusAnchor(firstCard) else Modifier)
                            .then(if (index == 0 && !skipLeadingItem && !showTagBar) Modifier.focusAnchor(entry) else Modifier)
                            .then(upFromShelfModifier)
                            .focusProperties {
                                if (index == 0) left = FocusRequester.Cancel
                                if (index == totalCards - 1) right = FocusRequester.Cancel
                                if (sheet == null) {
                                    when {
                                        below.attached -> down = below.requester
                                        miniAnchor?.attached == true -> down = miniAnchor.requester
                                    }
                                }
                            }
                            .then(
                                if (sheet != null) {
                                    Modifier.onPlaced { cardPositions[index] = it }.then(edges(index))
                                } else {
                                    Modifier
                                        .onPlaced { cardPositions[index] = it }
                                        .then(moreEdges(moreFocus))
                                        .onPreviewKeyEvent { event ->
                                            if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
                                                below.requestIfAttached() || (miniAnchor?.requestIfAttached() == true)
                                            } else {
                                                false
                                            }
                                        }
                                },
                            )
                        if (sheet != null) {
                            DiscoverEditorialSquareTile(
                                title = editorialSheetTitle(sheet),
                                artwork = editorialSheetArtwork(sheet),
                                cardWidth = cardWidth,
                                modifier = baseModifier,
                                shelfFocused = focusedIndex == index,
                                onShelfFocusChanged = { focused ->
                                    if (focused) focusedIndex = index
                                    else if (focusedIndex == index) focusedIndex = -1
                                },
                                onLongPress = { onMenu(sheet, focus) },
                                onClick = { onOpen(sheet) },
                            )
                        } else {
                            DiscoverMoreShelfTile(
                                label = if (recommendationLoading) "正在加载…" else "更多歌单",
                                loading = recommendationLoading,
                                cardWidth = cardWidth,
                                modifier = baseModifier,
                                shelfFocused = focusedIndex == index,
                                onShelfFocusChanged = { focused ->
                                    if (focused) focusedIndex = index
                                    else if (focusedIndex == index) focusedIndex = -1
                                },
                                onClick = {
                                    if (!recommendationLoading && recommendationMore) {
                                        pagingIndex = index
                                        onMore()
                                    }
                                },
                            )
                        }
                    }
                }
                if (recommendationStatus.isNotBlank() && recommendations.isNotEmpty()) {
                    Text(
                        text = recommendationStatus,
                        color = c.muted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 6.dp),
                    )
                }
            }
        }
    }

    if (categoriesOpen) {
        DiscoverTagsSheet(
            sourceName = sourceName,
            choices = choices,
            pinnedCount = recommendationPinnedCount,
            selectedTagId = tagId,
            nativeGroups = recommendationTagGroups,
            onSelect = { chosen ->
                val chosenId = chosen.optString("id")
                pendingReturnTagId = if (chosenId.isEmpty()) "default" else "tag:$chosenId"
                onSelectTag(chosen)
            },
            onDismiss = { categoriesOpen = false },
        )
    }
}

@Composable
private fun TagBarButton(
    label: String,
    selected: Boolean,
    compact: Boolean,
    modifier: Modifier = Modifier,
    trailingChevron: Boolean = false,
    onClick: () -> Unit,
) {
    val c = LocalPrismColors.current
    PrismInteractiveSurface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        selected = selected,
        focusScale = 1f,
        focusRing = c.focus,
        revealOnFocus = true,
        role = Role.Button,
        contentDescription = label,
        contentPadding = PaddingValues(
            horizontal = if (compact) 6.dp else 9.dp,
            vertical = if (compact) 3.dp else 4.dp,
        ),
    ) { focused ->
        val ink = when {
            selected -> c.accent
            focused -> c.foreground
            else -> c.muted
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = label,
                color = ink,
                fontSize = if (compact) 13.sp else 14.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (trailingChevron) {
                Glyph("chevR", Modifier.size(12.dp), ink)
            }
        }
    }
}

/**
 * Room 06.3 square shelf tile (.shelf .card) used for the 7-column recommendation shelf and saved albums:
 * - Clean square cover (3.dp radius + subtle 1.dp `c.rim` inner rim)
 * - Focus highlight outlines the cover cleanly with `c.focus` and subtle `1.02f` `graphicsLayer` scale
 * - Single-line crisp title below
 */
@Composable
internal fun DiscoverEditorialSquareTile(
    title: String,
    artwork: String,
    subtitle: String = "",
    cardWidth: Dp,
    modifier: Modifier = Modifier,
    shelfFocused: Boolean? = null,
    onShelfFocusChanged: (Boolean) -> Unit = {},
    onLongPress: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val motion = LocalAuraMotion.current
    val suppressZoom = tier == AuraVisualTier.Lite || !motion
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val suppressForTouch = LocalInputModeManager.current.inputMode == InputMode.Touch
    var localFocused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val pressInteraction = remember { MutableInteractionSource() }
    val rawHovered by interaction.collectIsHoveredAsState()
    val hovered = rememberVisualHoverActive(rawHovered)
    val rawHighlighted = shelfFocused ?: localFocused
    val activeHighlighted = rememberVisualFocusActive(rawHighlighted)
    val anchoredHighlighted = rawHighlighted && !windowFocused && !activeHighlighted && !suppressForTouch
    val coverScale by animateFloatAsState(
        targetValue = if (activeHighlighted && !suppressZoom) 1.02f else 1f,
        animationSpec = tween(if (suppressZoom) 0 else 150, easing = FastOutSlowInEasing),
        label = "square tile focus scale",
    )

    val coverShape = RoundedCornerShape(3.dp)
    val ringShape = RoundedCornerShape(6.dp)
    val ringModifier = when {
        activeHighlighted -> Modifier.border(2.dp, c.focus, ringShape)
        anchoredHighlighted -> Modifier.border(1.dp, c.focus.copy(alpha = 0.28f), ringShape)
        hovered -> Modifier.border(1.dp, c.focus.copy(alpha = 0.22f), ringShape)
        else -> Modifier
    }

    Column(
        modifier
            .width(cardWidth)
            .hoverable(interaction)
            .onFocusChanged {
                if (shelfFocused == null) localFocused = it.isFocused else onShelfFocusChanged(it.isFocused)
            }
            .semantics { contentDescription = title }
            .tvClickable(
                onClick = onClick,
                onLongPress = onLongPress,
                role = Role.Button,
                interactionSource = pressInteraction,
                indication = null,
            ),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    scaleX = coverScale
                    scaleY = coverScale
                }
                .then(ringModifier)
                .padding(3.dp),
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clip(coverShape)
                    .border(1.dp, c.rim, coverShape)
                    .indication(pressInteraction, LocalIndication.current),
            ) {
                MusicArtwork(
                    title = title,
                    artwork = artwork,
                    modifier = Modifier.fillMaxSize(),
                    sampleSize = 260,
                    contentDescription = null,
                )
            }
        }
        Text(
            text = title,
            color = c.foreground,
            fontSize = 13.5.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 3.dp)
                .focusedMarquee(activeHighlighted),
        )
        if (subtitle.isNotBlank()) {
            Text(
                text = subtitle,
                color = c.muted,
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 3.dp),
            )
        }
    }
}

/**
 * Room 06.3 trailing "更多歌单" sleeve tile (.moreSleeve) in the horizontal recommendation shelf.
 */
@Composable
internal fun DiscoverMoreShelfTile(
    label: String,
    loading: Boolean,
    cardWidth: Dp,
    modifier: Modifier = Modifier,
    shelfFocused: Boolean? = null,
    onShelfFocusChanged: (Boolean) -> Unit = {},
    onClick: () -> Unit,
) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val motion = LocalAuraMotion.current
    val suppressZoom = tier == AuraVisualTier.Lite || !motion
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val suppressForTouch = LocalInputModeManager.current.inputMode == InputMode.Touch
    var localFocused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val pressInteraction = remember { MutableInteractionSource() }
    val rawHovered by interaction.collectIsHoveredAsState()
    val hovered = rememberVisualHoverActive(rawHovered)
    val rawHighlighted = shelfFocused ?: localFocused
    val activeHighlighted = rememberVisualFocusActive(rawHighlighted)
    val anchoredHighlighted = rawHighlighted && !windowFocused && !activeHighlighted && !suppressForTouch
    val coverScale by animateFloatAsState(
        targetValue = if (activeHighlighted && !suppressZoom) 1.02f else 1f,
        animationSpec = tween(if (suppressZoom) 0 else 150, easing = FastOutSlowInEasing),
        label = "more tile focus scale",
    )

    val coverShape = RoundedCornerShape(3.dp)
    val ringShape = RoundedCornerShape(6.dp)
    val ringModifier = when {
        activeHighlighted -> Modifier.border(2.dp, c.focus, ringShape)
        anchoredHighlighted -> Modifier.border(1.dp, c.focus.copy(alpha = 0.28f), ringShape)
        hovered -> Modifier.border(1.dp, c.focus.copy(alpha = 0.22f), ringShape)
        else -> Modifier
    }

    Column(
        modifier
            .width(cardWidth)
            .hoverable(interaction)
            .onFocusChanged {
                if (shelfFocused == null) localFocused = it.isFocused else onShelfFocusChanged(it.isFocused)
            }
            .semantics { contentDescription = label }
            .tvClickable(
                onClick = onClick,
                role = Role.Button,
                interactionSource = pressInteraction,
                indication = null,
            ),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    scaleX = coverScale
                    scaleY = coverScale
                }
                .then(ringModifier)
                .padding(3.dp),
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clip(coverShape)
                    .background(
                        Brush.linearGradient(
                            colors = listOf(c.lift, c.line),
                        ),
                    )
                    .border(1.dp, c.rim, coverShape)
                    .indication(pressInteraction, LocalIndication.current),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val stroke = 1.dp.toPx()
                    val r1 = size.minDimension * 0.27f
                    val r2 = size.minDimension * 0.46f
                    drawCircle(c.line, radius = r1, center = center, style = Stroke(stroke))
                    drawCircle(c.line, radius = r2, center = center, style = Stroke(stroke))
                }
                Glyph(
                    kind = if (loading) "refresh" else "chevR",
                    modifier = Modifier.size(20.dp),
                    color = if (activeHighlighted) c.focus else c.foreground.copy(alpha = 0.82f),
                )
            }
        }
        Text(
            text = label,
            color = c.foreground,
            fontSize = 13.5.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 3.dp),
        )
    }
}
