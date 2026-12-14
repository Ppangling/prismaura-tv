package tv.prism.ui.discovery

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil.compose.AsyncImage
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
import tv.prism.ui.widgets.PrismInteractiveSurface
import tv.prism.ui.widgets.PrismLink
import tv.prism.ui.widgets.PrismSkeletonLine
import tv.prism.ui.widgets.PrismUnderlineTab
import tv.prism.ui.widgets.RestoreFocusAfterDialog
import tv.prism.ui.widgets.Room04EditorialTones
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.coverRequest
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.focusedMarquee
import tv.prism.ui.widgets.isMonoPalette
import tv.prism.ui.widgets.isValidArtworkUrl
import tv.prism.ui.widgets.rememberCoverArtworkSource
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberSkeletonPulse
import tv.prism.ui.widgets.rememberVisualFocusActive
import tv.prism.ui.widgets.rememberVisualHoverActive
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.tvClickable

private fun sheetSubtitleOf(sheet: JSONObject, fallbackSource: String): String {
    val worksCount = listOf(
        sheet.optInt("worksNum", 0),
        sheet.optInt("songCount", 0),
        sheet.optInt("trackCount", 0),
        sheet.optInt("size", 0),
    ).firstOrNull { it > 0 }
    if (worksCount != null) return "$worksCount 首"
    val playCount = sheet.optLong("playCount", 0L)
    if (playCount > 0L) {
        val formatted = when {
            playCount >= 100_000_000L -> String.format("%.1f 亿次播放", playCount / 100_000_000.0)
            playCount >= 10_000L -> String.format("%.1f 万次播放", playCount / 10_000.0)
            else -> "$playCount 次播放"
        }
        return formatted
    }
    val artist = sheet.optString("artist").trim()
    if (artist.isNotBlank()) return artist
    return fallbackSource
}

/**
 * Room-04 wide editorial banner card for recommended playlists.
 * - Valid artwork: single-stage quiet load -> full-bleed cover with bottom-left dark scrim.
 * - Missing artwork (or load failure): tonal editorial plate with top-right peeking vinyl disc.
 */
@Composable
internal fun DiscoverWideSheetCard(
    sheet: JSONObject?,
    fallbackSubtitle: String,
    toneIndex: Int,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    short: Boolean = false,
    loadingPlaceholder: Boolean = false,
    showChevronBadge: Boolean = true,
    shelfFocused: Boolean? = null,
    onShelfFocusChanged: (Boolean) -> Unit = {},
    onLongPress: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val lite = tier == AuraVisualTier.Lite
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    var localFocused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val rawHovered by interaction.collectIsHoveredAsState()
    val hovered = rememberVisualHoverActive(rawHovered)
    val rawHighlighted = shelfFocused ?: localFocused
    val activeHighlighted = rememberVisualFocusActive(rawHighlighted)
    val anchoredHighlighted = rawHighlighted && !windowFocused && !activeHighlighted

    val cardShape = RoundedCornerShape(14.dp)
    val cardHeight = when {
        compact -> 112.dp
        short -> 114.dp
        else -> 158.dp
    }
    val title = sheet?.optString("title")?.ifBlank { sheet.optString("name").ifBlank { "推荐歌单" } }
        ?: if (loadingPlaceholder) "正在加载…" else "更多歌单"
    val subtitle = if (sheet != null) {
        sheetSubtitleOf(sheet, fallbackSubtitle)
    } else if (loadingPlaceholder) {
        "正在获取下一页"
    } else {
        "继续浏览更多歌单"
    }
    val rawArtwork = sheet?.optString("artwork")?.ifBlank { sheet.optString("coverImg") }.orEmpty().trim()
    val hasArtwork = sheet != null && isValidArtworkUrl(rawArtwork)
    val source = rememberCoverArtworkSource(rawArtwork, sampleSize = 512)
    var loaded by remember(rawArtwork) { mutableStateOf(false) }
    var loadFailed by remember(rawArtwork) { mutableStateOf(false) }
    val showVinylFallback = sheet == null || !hasArtwork || loadFailed
    val skeletonPulse = rememberSkeletonPulse(active = hasArtwork && !loaded && !loadFailed)

    val toneColor = remember(toneIndex, c) {
        if (c.isMonoPalette()) Color(0xFF4C4C50)
        else Room04EditorialTones[((toneIndex % Room04EditorialTones.size) + Room04EditorialTones.size) % Room04EditorialTones.size]
    }
    val shelfBorder = when {
        shelfFocused == true && activeHighlighted -> if (lite) {
            Modifier.border(2.dp, c.accent, cardShape)
        } else {
            Modifier.border(
                2.dp,
                Brush.linearGradient(
                    0f to lerp(c.accent, Color.White, 0.25f),
                    0.55f to c.accent,
                    1f to c.accent.copy(alpha = 0.72f),
                ),
                cardShape,
            )
        }
        shelfFocused == true && anchoredHighlighted -> Modifier.border(1.dp, c.accent.copy(alpha = 0.24f), cardShape)
        else -> Modifier
    }

    Box(
        modifier
            .height(cardHeight)
            .then(
                if (shelfFocused == null) {
                    Modifier.auraFocus(cardShape, scale = 1.015f)
                } else {
                    Modifier.hoverable(interaction)
                },
            )
            .onFocusChanged {
                if (shelfFocused == null) localFocused = it.isFocused else onShelfFocusChanged(it.isFocused)
            }
            .clip(cardShape)
            .background(if (sheet == null) c.lift else lerp(toneColor, Color(0xFF151821), 0.35f))
            .then(shelfBorder)
            .tvClickable(onClick = onClick, onLongPress = onLongPress, role = Role.Button),
    ) {
        if (sheet == null) {
            // Trailing "更多歌单" card with subtle vinyl tone & centered icon
            Box(
                Modifier
                    .matchParentSize()
                    .background(
                        Brush.linearGradient(
                            colors = listOf(
                                c.panel.copy(alpha = if (c.isLight) 0.92f else 0.78f),
                                c.background.copy(alpha = if (c.isLight) 0.75f else 0.92f),
                            ),
                        ),
                    ),
            )
            Box(
                Modifier
                    .matchParentSize()
                    .border(1.dp, c.line, cardShape),
            )
        } else if (showVinylFallback) {
            // Room-04 coverless wide banner: tonal plate + top-right peeking vinyl disc
            Canvas(Modifier.matchParentSize()) {
                val darkTone = lerp(toneColor, Color(0xFF0E1016), 0.44f)
                drawRect(
                    Brush.linearGradient(
                        colors = listOf(toneColor, darkTone),
                        start = Offset.Zero,
                        end = Offset(size.width * 0.9f, size.height),
                    ),
                )
                val discRadius = (size.height * 0.62f).coerceAtLeast(size.width * 0.24f)
                val discCenter = Offset(size.width * 0.76f, size.height * 0.16f)
                // Glossy dark vinyl platter
                drawCircle(
                    brush = if (lite) {
                        Brush.radialGradient(
                            0f to Color(0xFF232327),
                            1f to Color(0xFF0C0C10),
                            center = discCenter,
                            radius = discRadius,
                        )
                    } else {
                        Brush.sweepGradient(
                            colorStops = arrayOf(
                                0.00f to Color(0xFF14161E),
                                0.14f to Color(0xFF56575C),
                                0.22f to Color(0xFF15161B),
                                0.48f to Color(0xFF0A0B10),
                                0.64f to Color(0xFF47494E),
                                0.74f to Color(0xFF14151B),
                                1.00f to Color(0xFF14161E),
                            ),
                            center = discCenter,
                        )
                    },
                    radius = discRadius,
                    center = discCenter,
                )
                val grooves = if (lite) 6 else 14
                val gStart = discRadius * 0.40f
                val gEnd = discRadius * 0.94f
                val gStep = (gEnd - gStart) / grooves
                val strokeW = 0.85.dp.toPx()
                for (i in 0 until grooves) {
                    drawCircle(
                        color = Color.White.copy(alpha = if (i % 2 == 0) 0.09f else 0.04f),
                        radius = gStart + i * gStep,
                        center = discCenter,
                        style = Stroke(strokeW),
                    )
                }
                drawCircle(
                    color = Color.White.copy(alpha = 0.18f),
                    radius = discRadius - strokeW * 0.5f,
                    center = discCenter,
                    style = Stroke(strokeW),
                )
                drawCircle(color = toneColor, radius = discRadius * 0.32f, center = discCenter)
                drawCircle(color = Color(0xFFD5B07B).copy(alpha = 0.8f), radius = discRadius * 0.055f, center = discCenter)
                drawCircle(color = Color(0xFF14151A), radius = discRadius * 0.036f, center = discCenter)
            }
        } else {
            if (!loaded) {
                Box(
                    Modifier
                        .matchParentSize()
                        .background(c.panel)
                        .background(c.foreground.copy(alpha = skeletonPulse.value * 0.45f)),
                )
            }
            AsyncImage(
                model = coverRequest(
                    url = source.url,
                    sampleSize = 512,
                    placeholderCacheKey = source.placeholderCacheKey,
                    cacheKeyBase = source.cacheIdentityUrl,
                ),
                contentDescription = title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
                onSuccess = {
                    loaded = true
                    loadFailed = false
                },
                onError = {
                    if (!source.fallbackOnError()) {
                        loaded = false
                        loadFailed = true
                    }
                },
            )
        }

        if (sheet != null) {
            // Room-04 bottom-left legibility scrim (matches discover.css .dxBanner:before)
            Box(
                Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color.Transparent,
                            0.38f to Color(0x3D060A12),
                            1.0f to Color(0xE8060B15),
                        ),
                    ),
            )
        }
        if (hovered && !activeHighlighted) {
            Box(Modifier.matchParentSize().background(Color.White.copy(alpha = 0.05f)))
        }

        Row(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(
                    horizontal = if (compact) 14.dp else 20.dp,
                    vertical = if (compact || short) 12.dp else 18.dp,
                ),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = title,
                    color = if (sheet != null) Color.White else c.foreground,
                    fontSize = when {
                        compact -> 15.5.sp
                        short -> 17.sp
                        else -> 20.sp
                    },
                    lineHeight = when {
                        compact -> 20.sp
                        short -> 22.sp
                        else -> 25.sp
                    },
                    fontWeight = FontWeight.SemiBold,
                    maxLines = if (compact) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.focusedMarquee(activeHighlighted && !compact),
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        color = if (sheet != null) Color.White.copy(alpha = 0.84f) else c.muted,
                        fontSize = if (compact) 11.5.sp else 12.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (showChevronBadge) {
                Box(
                    Modifier
                        .size(if (short) 30.dp else 34.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                sheet == null -> c.accent.copy(alpha = if (activeHighlighted) 0.24f else 0.14f)
                                activeHighlighted -> Color.White.copy(alpha = 0.28f)
                                else -> Color.White.copy(alpha = 0.16f)
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph(
                        "chevR",
                        Modifier.size(14.dp),
                        if (sheet != null) Color.White else c.accent,
                    )
                }
            }
        }
    }
}

@Composable
private fun WideBannerSkeleton(short: Boolean, compactBody: Boolean) {
    val viewport = LocalPrismViewport.current
    val cardWidth = if (compactBody) {
        (viewport.pageBodyWidth * 0.80f).coerceIn(220.dp, 340.dp)
    } else {
        ((viewport.pageBodyWidth - 20.dp - 16.dp) / 2f).coerceIn(260.dp, 460.dp)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        repeat(if (compactBody) 1 else 2) {
            PrismSkeletonLine(
                label = if (it == 0) "正在加载推荐歌单" else "",
                modifier = Modifier
                    .width(cardWidth)
                    .height(if (short) 114.dp else 158.dp)
                    .clip(RoundedCornerShape(14.dp)),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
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
    onOpen: (JSONObject) -> Unit,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val inTouchMode = rememberInTouchMode()
    val latestInTouchMode by rememberUpdatedState(inTouchMode)
    var focusedIndex by remember { mutableIntStateOf(-1) }
    var pagingIndex by remember(recommendationTag.optString("id"), sourceName) { mutableStateOf<Int?>(null) }
    val moreFocus = remember { FocusRequester() }
    val pendingIndex = pagingIndex
    LaunchedEffect(recommendations.size, recommendationLoading, recommendationMore, pendingIndex) {
        val index = pendingIndex ?: return@LaunchedEffect
        if (recommendationLoading) return@LaunchedEffect
        if (!latestInTouchMode && recommendations.size == index && !recommendationMore && focusedIndex == index) {
            val previous = recommendations.lastIndex
            if (previous >= 0) {
                cardFocus(recommendations[previous]).requestAfterScroll { rowState.scrollToItem(previous) }
            } else entry.requestIfAttached()
        }
        pagingIndex = null
    }
    var categoriesOpen by remember { mutableStateOf(false) }
    var catalogOpen by remember { mutableStateOf(false) }
    val defaultCategory = remember { FocusAnchor() }
    val moreCategory = remember { FocusAnchor() }
    val allCatalogAnchor = remember { FocusAnchor() }
    val categoryRowState = rememberLazyListState()
    val categoryAnchors = remember { mutableMapOf<String, FocusAnchor>() }
    fun categoryAnchor(id: String): FocusAnchor = when (id) {
        "default" -> defaultCategory
        "more" -> moreCategory
        else -> categoryAnchors.getOrPut(id) { FocusAnchor() }
    }
    var returnCategory by remember(recommendationTag.optString("id"), sourceName) {
        mutableStateOf<String?>(null)
    }
    val scope = rememberCoroutineScope()
    val categoryPositions = remember { mutableMapOf<String, LayoutCoordinates>() }
    val cardPositions = remember { mutableMapOf<Int, LayoutCoordinates>() }
    var enterFrom by remember(recommendationTag.optString("id"), sourceName) { mutableStateOf<String?>(null) }
    fun centerX(coordinates: LayoutCoordinates?): Float? =
        coordinates?.takeIf { it.isAttached }?.let { it.positionInRoot().x + it.size.width / 2f }
    LaunchedEffect(enterFrom, recommendationLoading, recommendations) {
        val category = enterFrom ?: return@LaunchedEffect
        if (recommendationLoading && recommendations.isEmpty()) return@LaunchedEffect
        withFrameNanos { }
        if (recommendations.isEmpty() && recommendationMore) {
            if (moreFocus.requestAfterScroll { rowState.scrollToItem(0) }) returnCategory = category
        } else if (recommendations.isEmpty()) {
            below.requestIfAttached()
        } else {
            val x = centerX(categoryPositions[category])
            val layout = rowState.layoutInfo
            val closest = layout.visibleItemsInfo
                .filter {
                    it.index in recommendations.indices &&
                        it.offset < layout.viewportEndOffset && it.offset + it.size > layout.viewportStartOffset
                }
                .mapNotNull { item -> centerX(cardPositions[item.index])?.let { item.index to it } }
                .minByOrNull { (_, cardX) -> if (x == null) 0f else kotlin.math.abs(cardX - x) }
                ?.first
            val target = closest ?: 0
            if (cardFocus(recommendations[target]).requestAfterScroll { rowState.scrollToItem(target) }) {
                returnCategory = category
            }
        }
        enterFrom = null
    }
    fun categoryKeys(id: String, selectedId: String) = Modifier
        .then(if (id == selectedId) Modifier.focusAnchor(entry) else Modifier)
        .focusAnchor(categoryAnchor(id))
        .onPlaced { categoryPositions[id] = it }
        .onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            if (event.key == Key.DirectionDown) {
                enterFrom = id
                true
            } else {
                enterFrom = null
                false
            }
        }

    RestoreFocusAfterDialog(
        open = categoriesOpen,
        origin = moreCategory.requester,
        fallback = {
            when {
                entry.attached -> entry.requester
                defaultCategory.attached -> defaultCategory.requester
                else -> up
            }
        },
        enabled = !inTouchMode,
    )
    RestoreFocusAfterDialog(
        open = catalogOpen,
        origin = allCatalogAnchor.requester,
        fallback = {
            when {
                entry.attached -> entry.requester
                firstCard.attached -> firstCard.requester
                else -> up
            }
        },
        enabled = !inTouchMode,
    )

    val choices = remember(recommendationTags, recommendationPinnedCount) {
        Discovery.recommendationChoices(recommendationTags, recommendationPinnedCount)
    }
    val tailChips = remember(choices) { choices.take(Discovery.QUICK_CATEGORY_SLOTS) }
    val moreChip = choices.size > Discovery.QUICK_CATEGORY_SLOTS
    val categoryIds = remember(tailChips, moreChip) {
        listOf("default") + tailChips.map { "tag:${it.second.optString("id")}" } +
            if (moreChip) listOf("more") else emptyList()
    }
    val tagId = recommendationTag.optString("id")
    val selectedCategory = when {
        tagId.isEmpty() -> "default"
        "tag:$tagId" in categoryIds -> "tag:$tagId"
        choices.drop(Discovery.QUICK_CATEGORY_SLOTS).any { it.second.optString("id") == tagId } -> "more"
        else -> "default"
    }
    val compactBody = viewport.isCompactBody
    val short = viewport.isShortHeight

    Column(modifier, verticalArrangement = Arrangement.spacedBy(if (short) 6.dp else 10.dp)) {
        // Room-04 header: "歌单推荐" + inline provider switcher + right "全部歌单 >"
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "歌单推荐",
                color = c.foreground,
                fontSize = if (compactBody) 19.sp else if (short) 20.sp else 23.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
            if (onSelectSource != null) {
                DiscoverSourcePickerButton(
                    currentSource = currentSource,
                    availableSources = availableSources,
                    onSelectSource = onSelectSource,
                    modifier = Modifier.focusProperties { this.up = up },
                    upFocus = up,
                    contentDescriptionPrefix = "切换推荐音源",
                )
            } else if (sourceName.isNotBlank()) {
                Text(
                    text = sourceName,
                    color = c.muted,
                    fontSize = 13.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.weight(1f))
            if (recommendations.isNotEmpty() || recommendationMore) {
                PrismLink(
                    label = "全部歌单",
                    onClick = {
                        if (recommendations.isNotEmpty()) catalogOpen = true
                        else if (!recommendationLoading && recommendationMore) onMore()
                    },
                    modifier = Modifier
                        .focusAnchor(allCatalogAnchor)
                        .focusProperties { this.up = up },
                    trailingIcon = "chevR",
                )
            }
        }

        LaunchedEffect(selectedCategory, categoryIds) {
            val index = categoryIds.indexOf(selectedCategory)
            if (index >= 0 && categoryRowState.layoutInfo.visibleItemsInfo.none { it.index == index }) {
                categoryRowState.scrollToItem(index)
            }
        }
        val upToCategory = Modifier.onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown || event.key != Key.DirectionUp) return@onPreviewKeyEvent false
            val id = returnCategory?.takeIf { it in categoryIds } ?: selectedCategory
            scope.launch {
                val anchor = categoryAnchor(id)
                if (!anchor.requester.requestAfterScroll { categoryRowState.scrollToItem(categoryIds.indexOf(id)) }) {
                    if (!entry.requestIfAttached()) up.requestFocus()
                }
            }
            true
        }
        val stopRight = Modifier.onPreviewKeyEvent { event ->
            event.type == KeyEventType.KeyDown && event.key == Key.DirectionRight
        }
        val compactCategories = viewport.isTightBody

        // Pinned category tabs using Wave 1's PrismUnderlineTab (high-contrast across all 3 themes)
        CompositionLocalProvider(
            LocalBringIntoViewSpec provides rememberEdgeBringIntoViewSpec(12.dp),
            LocalFocusRevealInScroll provides true,
        ) {
            LazyRow(
                state = categoryRowState,
                horizontalArrangement = Arrangement.spacedBy(if (compactCategories) 4.dp else 8.dp),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val defaultSelected = tagId.isEmpty()
                item {
                    PrismUnderlineTab(
                        label = "推荐",
                        selected = defaultSelected,
                        onClick = { onSelectTag(JSONObject().put("id", "").put("title", "推荐")) },
                        modifier = categoryKeys("default", selectedCategory)
                            .focusProperties { this.up = up }
                            .then(if (tailChips.isEmpty() && !moreChip) stopRight else Modifier),
                        compact = compactCategories,
                        accentSelected = true,
                    )
                }
                itemsIndexed(tailChips) { index, (label, tag) ->
                    val chipSelected = tagId == tag.optString("id")
                    PrismUnderlineTab(
                        label = label,
                        selected = chipSelected,
                        onClick = { onSelectTag(tag) },
                        modifier = categoryKeys("tag:${tag.optString("id")}", selectedCategory)
                            .focusProperties { this.up = up }
                            .then(if (!moreChip && index == tailChips.lastIndex) stopRight else Modifier),
                        compact = compactCategories,
                        accentSelected = true,
                    )
                }
                if (moreChip) {
                    item {
                        val tier = LocalAuraVisualTier.current
                        val motion = LocalAuraMotion.current
                        val chevDeg by animateFloatAsState(
                            if (categoriesOpen) 180f else 0f,
                            tween(if (tier == AuraVisualTier.Lite || !motion) 0 else 200, easing = FastOutSlowInEasing),
                            label = "category chevron",
                        )
                        val selectedOverflow = choices.drop(Discovery.QUICK_CATEGORY_SLOTS)
                            .firstOrNull { it.second.optString("id") == tagId }
                        val isMoreActive = selectedOverflow != null || categoriesOpen
                        PrismInteractiveSurface(
                            onClick = { categoriesOpen = true },
                            modifier = categoryKeys("more", selectedCategory)
                                .focusProperties { this.up = up }
                                .then(stopRight),
                            shape = RoundedCornerShape(10.dp),
                            selected = isMoreActive,
                            focusScale = 1f,
                            focusRing = c.accent,
                            revealOnFocus = true,
                            role = Role.Button,
                            contentDescription = selectedOverflow?.first ?: "全部分类",
                            contentPadding = PaddingValues(
                                horizontal = if (compactCategories) 8.dp else 10.dp,
                                vertical = if (compactCategories) 4.dp else 5.dp,
                            ),
                        ) { focused ->
                            val ink = when {
                                isMoreActive -> c.accent
                                focused -> c.foreground
                                else -> c.muted
                            }
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = selectedOverflow?.first ?: "全部分类",
                                        color = ink,
                                        fontSize = if (compactCategories) 14.sp else 15.sp,
                                        fontWeight = if (isMoreActive) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1,
                                    )
                                    Glyph(
                                        "chev",
                                        Modifier.size(12.dp).graphicsLayer { rotationZ = chevDeg },
                                        ink,
                                    )
                                }
                                Spacer(Modifier.height(if (compactCategories) 4.dp else 5.dp))
                                Box(
                                    Modifier
                                        .width(if (compactCategories) 14.dp else 18.dp)
                                        .height(2.dp)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(if (selectedOverflow != null) c.accent else Color.Transparent),
                                )
                            }
                        }
                    }
                }
            }
        }

        if (recommendations.isEmpty() && !recommendationMore && pagingIndex == null) {
            if (recommendationLoading) {
                WideBannerSkeleton(short = short, compactBody = compactBody)
            } else {
                Text(
                    recommendationStatus.ifBlank { "该分类暂无歌单" },
                    color = c.muted,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
                )
            }
        } else {
            val cardWidth = if (compactBody) {
                (viewport.pageBodyWidth * 0.82f).coerceIn(230.dp, 350.dp)
            } else {
                ((viewport.pageBodyWidth - 20.dp - 16.dp) / 2f).coerceIn(260.dp, 460.dp)
            }
            LazyRow(
                state = rowState,
                horizontalArrangement = Arrangement.spacedBy(if (compactBody) 12.dp else 16.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
            ) {
                val showMore = recommendationMore || pagingIndex == recommendations.size
                items(recommendations.size + if (showMore) 1 else 0) { index ->
                    val sheet = recommendations.getOrNull(index)
                    val focus = if (sheet != null) cardFocus(sheet) else moreFocus
                    val loadingMore = sheet == null && recommendationLoading
                    DiscoverWideSheetCard(
                        sheet = sheet,
                        fallbackSubtitle = sourceName,
                        toneIndex = index,
                        short = short,
                        loadingPlaceholder = loadingMore,
                        showChevronBadge = !compactBody,
                        modifier = Modifier
                            .width(cardWidth)
                            .focusRequester(focus)
                            .then(if (index == 0) Modifier.focusAnchor(firstCard) else Modifier)
                            .then(upToCategory)
                            .focusProperties {
                                if (sheet == null) {
                                    right = FocusRequester.Cancel
                                    if (below.attached) down = below.requester
                                }
                            }
                            .then(if (sheet != null) Modifier.onPlaced { cardPositions[index] = it }.then(edges(index)) else Modifier),
                        shelfFocused = focusedIndex == index,
                        onShelfFocusChanged = { focused ->
                            if (focused) focusedIndex = index
                            else if (focusedIndex == index) focusedIndex = -1
                        },
                        onLongPress = { if (sheet != null) onMenu(sheet, focus) },
                        onClick = {
                            if (sheet != null) onOpen(sheet)
                            else if (!recommendationLoading && recommendationMore) {
                                pagingIndex = index
                                onMore()
                            }
                        },
                    )
                }
            }
            if (recommendationStatus.isNotBlank()) {
                Text(
                    recommendationStatus,
                    color = c.muted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
            }
        }
    }

    if (categoriesOpen) {
        DiscoverTagsSheet(
            sourceName = sourceName,
            choices = choices,
            pinnedCount = recommendationPinnedCount,
            selectedTagId = tagId,
            onSelect = onSelectTag,
            onDismiss = { categoriesOpen = false },
        )
    }

    if (catalogOpen) {
        val selectedLabel = recommendationTag.optString("title").takeIf { tagId.isNotEmpty() }.orEmpty()
        DiscoverCatalogSheet(
            title = if (selectedLabel.isNotBlank()) "$selectedLabel · 歌单" else "推荐歌单",
            sourceName = sourceName,
            recommendations = recommendations,
            loading = recommendationLoading,
            hasMore = recommendationMore,
            onMore = onMore,
            onOpen = onOpen,
            onDismiss = { catalogOpen = false },
        )
    }
}
