package tv.prism.ui.discovery

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import org.json.JSONObject
import tv.prism.library.Song
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.BalancedHeadlineText
import tv.prism.ui.widgets.CARD_ANCHORED_RING_ALPHA
import tv.prism.ui.widgets.CARD_ANCHORED_RING_WIDTH
import tv.prism.ui.widgets.CARD_FOCUS_RING_WIDTH
import tv.prism.ui.widgets.CARD_HOVER_RING_ALPHA
import tv.prism.ui.widgets.CoverArt
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.MusicArtwork
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismDisplayFont
import tv.prism.ui.widgets.PrismInteractiveSurface
import tv.prism.ui.widgets.PrismSkeletonLine
import tv.prism.ui.widgets.cardFocusScale
import tv.prism.ui.widgets.coverRequest
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.focusedMarquee
import tv.prism.ui.widgets.headlineVisualUnits
import tv.prism.ui.widgets.isValidArtworkUrl
import tv.prism.ui.widgets.rememberCoverArtworkSource
import tv.prism.ui.widgets.rememberDelayedFocusHint
import tv.prism.ui.widgets.rememberSkeletonPulse
import tv.prism.ui.widgets.rememberVisualFocusActive
import tv.prism.ui.widgets.rememberVisualHoverActive
import tv.prism.ui.widgets.tvClickable

internal fun editorialSheetTitle(sheet: JSONObject): String =
    sheet.optString("title").trim().ifBlank { sheet.optString("name").trim().ifBlank { "推荐歌单" } }

internal fun editorialSheetArtwork(sheet: JSONObject): String =
    sheet.optString("artwork").trim().ifBlank { sheet.optString("coverImg").trim() }

internal fun editorialSheetMeta(sheet: JSONObject, sourceName: String): String {
    val worksCount = listOf(
        sheet.optInt("worksNum", 0),
        sheet.optInt("songCount", 0),
        sheet.optInt("trackCount", 0),
        sheet.optInt("size", 0),
    ).firstOrNull { it > 0 }
    val countOrStat = when {
        worksCount != null -> "$worksCount 首"
        sheet.optLong("playCount", 0L) > 0L -> {
            val playCount = sheet.optLong("playCount", 0L)
            when {
                playCount >= 100_000_000L -> String.format("%.1f 亿次播放", playCount / 100_000_000.0)
                playCount >= 10_000L -> String.format("%.1f 万次播放", playCount / 10_000.0)
                else -> "$playCount 次播放"
            }
        }
        sheet.optString("artist").trim().isNotBlank() -> sheet.optString("artist").trim()
        else -> null
    }
    return listOfNotNull(
        countOrStat,
        sourceName.trim().takeIf { it.isNotEmpty() },
    ).joinToString(" · ")
}

/**
 * Room 06.3 top editorial spread for Discover:
 * - Wide/TV (1.25 : 1, gap 42.dp): Left featured lead playlist (.lead) + Right top-3 chart tracks (.ranklist).
 * - Compact/Narrow: Stacked vertically.
 * - Single-side (.spread.single): Spans full width cleanly when only recommendations or only charts are available.
 */
@Composable
internal fun DiscoverEditorialSpread(
    showLead: Boolean,
    showChart: Boolean,
    leadSheet: JSONObject?,
    leadTagLabel: String,
    recommendSourceName: String,
    recommendationLoading: Boolean,
    recommendationStatus: String,
    onOpenLead: (JSONObject) -> Unit,
    onPlayLead: (JSONObject) -> Unit,
    onMenuLead: (JSONObject, FocusRequester) -> Unit,
    onRetryLead: () -> Unit,
    onResetTag: (() -> Unit)?,
    leadFocus: FocusRequester,
    leadEntryAnchor: FocusAnchor,
    firstChart: JSONObject?,
    hasAnyCharts: Boolean,
    chartPreviewSongs: List<Song>,
    chartLoading: Boolean,
    chartPreviewLoading: Boolean,
    chartStatus: String,
    currentSongKey: String?,
    onPlayChartSong: (Song) -> Unit,
    onChartSongMenu: (Song, Int) -> Unit,
    onOpenFirstChart: (JSONObject) -> Unit,
    onFirstChartMenu: (JSONObject, FocusRequester) -> Unit,
    onOpenAllCharts: () -> Unit,
    onRetryCharts: () -> Unit,
    allChartsFocus: FocusRequester,
    rankFocuses: List<FocusRequester>,
    fallbackChartFocus: FocusRequester,
    chartRetryFocus: FocusRequester,
    chartEntryAnchor: FocusAnchor?,
    upFocus: FocusRequester,
    onStepDownFromSpread: () -> Unit,
    onFocusTracked: (FocusRequester) -> Unit,
    modifier: Modifier = Modifier,
    tagFocus: FocusAnchor? = null,
) {
    if (!showLead && !showChart) return
    val viewport = LocalPrismViewport.current
    val compactBody = viewport.isCompactBody
    val short = viewport.isShortHeight
    val sideBySide = showLead && showChart && !compactBody
    val spreadGap = if (viewport.isExpandedWidth) 36.dp else 24.dp

    val firstRankTarget: FocusRequester? = when {
        !showChart -> null
        chartPreviewSongs.isNotEmpty() -> rankFocuses.firstOrNull()
        chartLoading || chartPreviewLoading -> allChartsFocus.takeIf { hasAnyCharts }
        firstChart != null -> fallbackChartFocus
        else -> chartRetryFocus
    }
    val hasLeadTarget = showLead && (leadSheet != null || !recommendationLoading)
    val leadNavTarget: FocusRequester? = if (hasLeadTarget) leadFocus else null

    val leadContent: @Composable (Modifier) -> Unit = { colModifier ->
        EditorialLeadSection(
            sheet = leadSheet,
            tagLabel = leadTagLabel,
            sourceName = recommendSourceName,
            loading = recommendationLoading,
            status = recommendationStatus,
            onOpen = onOpenLead,
            onPlayAll = onPlayLead,
            onMenu = onMenuLead,
            onRetry = onRetryLead,
            onResetTag = onResetTag,
            leadFocus = leadFocus,
            entryAnchor = leadEntryAnchor,
            upFocus = upFocus,
            rightFocus = if (sideBySide) firstRankTarget else null,
            downTarget = if (sideBySide || !showChart) null else (firstRankTarget ?: allChartsFocus.takeIf { hasAnyCharts }),
            tagFocus = tagFocus,
            onStepDown = onStepDownFromSpread,
            onFocusTracked = onFocusTracked,
            modifier = colModifier,
        )
    }

    val chartContent: @Composable (Modifier) -> Unit = { colModifier ->
        EditorialRankListSection(
            firstChart = firstChart,
            hasAnyCharts = hasAnyCharts,
            previewSongs = chartPreviewSongs,
            chartLoading = chartLoading,
            previewLoading = chartPreviewLoading,
            chartStatus = chartStatus,
            currentSongKey = currentSongKey,
            onPlaySong = onPlayChartSong,
            onSongMenu = onChartSongMenu,
            onOpenFirstChart = onOpenFirstChart,
            onFirstChartMenu = onFirstChartMenu,
            onOpenAllCharts = onOpenAllCharts,
            onRetryCharts = onRetryCharts,
            allChartsFocus = allChartsFocus,
            rankFocuses = rankFocuses,
            fallbackChartFocus = fallbackChartFocus,
            retryFocus = chartRetryFocus,
            entryAnchor = if (!hasLeadTarget) chartEntryAnchor else null,
            upFocus = if (sideBySide || !hasLeadTarget) upFocus else (leadNavTarget ?: upFocus),
            leftFocus = if (sideBySide) leadNavTarget else null,
            tagFocus = tagFocus,
            onStepDown = onStepDownFromSpread,
            onFocusTracked = onFocusTracked,
            modifier = colModifier,
        )
    }

    val topPad = 2.dp
    if (sideBySide) {
        Row(
            modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 4.dp, top = topPad, bottom = 0.dp),
            horizontalArrangement = Arrangement.spacedBy(spreadGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            leadContent(Modifier.weight(1.25f))
            chartContent(Modifier.weight(1f))
        }
    } else if (showLead && showChart) {
        Column(
            modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 2.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            leadContent(Modifier.fillMaxWidth())
            chartContent(Modifier.fillMaxWidth())
        }
    } else if (showLead) {
        Box(
            modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 4.dp, top = topPad, bottom = 0.dp),
        ) {
            leadContent(Modifier.fillMaxWidth())
        }
    } else {
        Box(
            modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 4.dp, top = topPad, bottom = 0.dp),
        ) {
            chartContent(Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun EditorialLeadSection(
    sheet: JSONObject?,
    tagLabel: String,
    sourceName: String,
    loading: Boolean,
    status: String,
    onOpen: (JSONObject) -> Unit,
    onPlayAll: (JSONObject) -> Unit,
    onMenu: (JSONObject, FocusRequester) -> Unit,
    onRetry: () -> Unit,
    onResetTag: (() -> Unit)?,
    leadFocus: FocusRequester,
    entryAnchor: FocusAnchor,
    upFocus: FocusRequester,
    rightFocus: FocusRequester?,
    downTarget: FocusRequester?,
    tagFocus: FocusAnchor?,
    onStepDown: () -> Unit,
    onFocusTracked: (FocusRequester) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val inTouchMode = rememberInTouchMode()
    val compactBody = viewport.isCompactBody
    val short = viewport.isShortHeight
    val heroSide = when {
        short -> 132.dp
        compactBody -> (viewport.pageBodyWidth * 0.36f).coerceIn(104.dp, 140.dp)
        viewport.isExpandedWidth -> 156.dp
        else -> 148.dp
    }
    val containerPadH = if (compactBody) 8.dp else 10.dp
    val containerPadV = if (compactBody || short) 6.dp else 8.dp
    val downKeyMod = if (downTarget == null) {
        Modifier.onPreviewKeyEvent { event ->
            if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
                onStepDown()
                true
            } else {
                false
            }
        }
    } else {
        Modifier
    }

    if (sheet == null) {
        if (loading) {
            Row(
                modifier
                    .fillMaxWidth()
                    .padding(horizontal = containerPadH, vertical = containerPadV),
                horizontalArrangement = Arrangement.spacedBy(if (compactBody) 14.dp else 20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PrismSkeletonLine(
                    label = "",
                    modifier = Modifier
                        .size(heroSide)
                        .clip(RoundedCornerShape(4.dp)),
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    PrismSkeletonLine("", Modifier.width(68.dp).height(12.dp))
                    PrismSkeletonLine("正在加载推荐歌单", Modifier.fillMaxWidth(0.84f).height(24.dp))
                    PrismSkeletonLine("", Modifier.fillMaxWidth(0.52f).height(14.dp))
                }
            }
        } else {
            Column(
                modifier
                    .fillMaxWidth()
                    .padding(horizontal = containerPadH, vertical = containerPadV),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = if (tagLabel.isNotBlank()) "${tagLabel}精选" else "今日精选",
                    color = c.muted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 1.6.sp,
                    maxLines = 1,
                )
                Text(
                    text = status.ifBlank { "暂时没有推荐歌单" },
                    color = c.foreground,
                    fontFamily = FontFamily.Serif,
                    fontSize = if (compactBody) 18.sp else 21.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                fun parkFocusBeforeLoading() {
                    if (inTouchMode) return
                    listOfNotNull(
                        rightFocus,
                        downTarget,
                        tagFocus?.takeIf { it.attached }?.requester,
                        upFocus,
                    ).any { runCatching { it.requestFocus() }.getOrDefault(false) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PrismAction(
                        label = "重试",
                        onClick = {
                            parkFocusBeforeLoading()
                            onRetry()
                        },
                        modifier = Modifier
                            .focusAnchor(entryAnchor)
                            .focusRequester(leadFocus)
                            .onFocusChanged { if (it.isFocused) onFocusTracked(leadFocus) }
                            .then(downKeyMod)
                            .focusProperties {
                                up = upFocus
                                left = FocusRequester.Cancel
                                if (onResetTag == null) {
                                    right = rightFocus ?: FocusRequester.Cancel
                                }
                                if (downTarget != null) down = downTarget
                            },
                        compact = true,
                    )
                    if (onResetTag != null) {
                        PrismAction(
                            label = "查看全部",
                            onClick = {
                                parkFocusBeforeLoading()
                                onResetTag()
                            },
                            modifier = Modifier
                                .then(downKeyMod)
                                .focusProperties {
                                    up = upFocus
                                    right = rightFocus ?: FocusRequester.Cancel
                                    if (downTarget != null) down = downTarget
                                },
                            compact = true,
                        )
                    }
                }
            }
        }
        return
    }

    val title = remember(sheet) { editorialSheetTitle(sheet) }
    val artwork = remember(sheet) { editorialSheetArtwork(sheet) }
    val meta = remember(sheet, sourceName) { editorialSheetMeta(sheet, sourceName) }
    val kicker = if (tagLabel.isNotBlank()) "${tagLabel}精选" else "今日精选"

    val tier = LocalAuraVisualTier.current
    val motion = LocalAuraMotion.current
    val lite = tier == AuraVisualTier.Lite
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val suppressForTouch = LocalInputModeManager.current.inputMode == InputMode.Touch
    var rawFocused by remember { mutableStateOf(false) }
    val activeFocused = rememberVisualFocusActive(rawFocused)
    val anchoredFocused = rawFocused && !windowFocused && !activeFocused && !suppressForTouch
    val interaction = remember { MutableInteractionSource() }
    val rawHovered by interaction.collectIsHoveredAsState()
    val hovered = rememberVisualHoverActive(rawHovered)

    val containerShape = RoundedCornerShape(10.dp)
    val containerFill = when {
        activeFocused -> c.focus.copy(alpha = 0.05f)
        anchoredFocused -> c.focus.copy(alpha = 0.025f)
        hovered -> c.focus.copy(alpha = 0.03f)
        else -> Color.Transparent
    }
    val containerBorder = when {
        activeFocused -> Modifier.border(CARD_FOCUS_RING_WIDTH, c.focus, containerShape)
        anchoredFocused -> Modifier.border(CARD_ANCHORED_RING_WIDTH, c.focus.copy(alpha = CARD_ANCHORED_RING_ALPHA), containerShape)
        hovered -> Modifier.border(CARD_ANCHORED_RING_WIDTH, c.focus.copy(alpha = CARD_HOVER_RING_ALPHA), containerShape)
        else -> Modifier
    }
    val ctaColor = if (activeFocused) {
        if (c.isLight) c.accent else lerp(c.accent, c.focus, 0.18f)
    } else {
        c.accent.copy(alpha = 0.88f)
    }
    val chevronShiftDp by animateFloatAsState(
        targetValue = if (activeFocused) 3f else 0f,
        animationSpec = tween(if (lite || !motion) 0 else 160, easing = FastOutSlowInEasing),
        label = "lead cta chevron shift",
    )

    Row(
        modifier
            .fillMaxWidth()
            .focusAnchor(entryAnchor)
            .focusRequester(leadFocus)
            .hoverable(interaction)
            .onFocusChanged {
                rawFocused = it.isFocused
                if (it.isFocused) onFocusTracked(leadFocus)
            }
            .then(downKeyMod)
            .focusProperties {
                up = upFocus
                left = FocusRequester.Cancel
                right = rightFocus ?: FocusRequester.Cancel
                if (downTarget != null) down = downTarget
            }
            .clip(containerShape)
            .background(containerFill)
            .then(containerBorder)
            .semantics { contentDescription = "打开推荐歌单 $title" }
            .tvClickable(
                onClick = { onOpen(sheet) },
                onLongPress = { onMenu(sheet, leadFocus) },
                onMenu = { onMenu(sheet, leadFocus) },
                role = Role.Button,
            )
            .padding(horizontal = containerPadH, vertical = containerPadV),
        horizontalArrangement = Arrangement.spacedBy(if (compactBody) 14.dp else 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EditorialLeadCover(
            title = title,
            artwork = artwork,
            side = heroSide,
            activeFocused = activeFocused,
        )
        Column(
            Modifier.weight(1f),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = kicker,
                color = if (activeFocused) c.foreground.copy(alpha = 0.78f) else c.muted,
                fontSize = if (compactBody) 11.5.sp else 12.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 1.6.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(if (compactBody || short) 5.dp else 7.dp))
            val titleUnits = remember(title) { headlineVisualUnits(title) }
            val headlineSize = when {
                titleUnits <= 16 -> when {
                    compactBody -> 20.sp
                    short -> 21.sp
                    else -> 25.sp
                }
                titleUnits <= 34 -> when {
                    compactBody -> 18.5.sp
                    short -> 19.5.sp
                    else -> 22.sp
                }
                else -> when {
                    compactBody -> 17.sp
                    short -> 18.sp
                    else -> 19.5.sp
                }
            }
            val headlineLineHeight = when {
                titleUnits <= 16 -> when {
                    compactBody -> 26.sp
                    short -> 27.sp
                    else -> 32.sp
                }
                titleUnits <= 34 -> when {
                    compactBody -> 24.sp
                    short -> 25.sp
                    else -> 29.sp
                }
                else -> when {
                    compactBody -> 22.sp
                    short -> 23.sp
                    else -> 26.sp
                }
            }
            val headlineLineUnits = when {
                titleUnits <= 16 -> if (compactBody) 16 else 18
                titleUnits <= 34 -> when {
                    compactBody -> 16
                    short -> 18
                    else -> 20
                }
                else -> when {
                    compactBody -> 18
                    short -> 22
                    else -> 24
                }
            }
            BalancedHeadlineText(
                text = title,
                color = c.foreground,
                fontFamily = PrismDisplayFont,
                fontSize = headlineSize,
                lineHeight = headlineLineHeight,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                estimatedUnitsPerLine = headlineLineUnits,
            )
            if (meta.isNotBlank()) {
                Spacer(Modifier.height(if (compactBody || short) 4.dp else 5.dp))
                Text(
                    text = meta,
                    color = c.muted,
                    fontSize = if (compactBody) 12.sp else 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(if (compactBody || short) 8.dp else 14.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Glyph("queue", Modifier.size(15.dp), ctaColor)
                Text(
                    text = "打开歌单",
                    color = ctaColor,
                    fontSize = if (compactBody) 13.sp else 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
                Glyph(
                    "chevR",
                    Modifier
                        .size(12.dp)
                        .graphicsLayer { translationX = chevronShiftDp.dp.toPx() },
                    ctaColor,
                )
            }
        }
    }
}

/**
 * Room 06.3 square lead artwork inside the unified editorial lead focus container:
 * - ContentScale.Fit preserves original aspect ratio with quiet panel backdrop (never crops faces/text).
 * - Single-stage loading state machine: quiet skeleton pulse -> smooth alpha fade-in; monogram only on empty/error.
 * - Zero independent focus ring (unified focus border lives on the parent lead container); keeps only quiet
 *   `1.dp` `c.rim` inset border and subtle `1.02f` `graphicsLayer` scale on parent focus.
 */
@Composable
private fun EditorialLeadCover(
    title: String,
    artwork: String,
    side: Dp,
    activeFocused: Boolean,
) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val motion = LocalAuraMotion.current
    val lite = tier == AuraVisualTier.Lite
    val suppressZoom = lite || !motion
    val trimmed = artwork.trim()
    val hasArtwork = isValidArtworkUrl(trimmed)
    val source = rememberCoverArtworkSource(trimmed, sampleSize = 512)
    var loaded by remember(trimmed) { mutableStateOf(false) }
    var loadFailed by remember(trimmed) { mutableStateOf(false) }
    val showFallback = !hasArtwork || loadFailed
    val skeletonPulse = rememberSkeletonPulse(active = hasArtwork && !loaded && !loadFailed)
    val imageAlpha by animateFloatAsState(
        targetValue = if (loaded) 1f else 0f,
        animationSpec = tween(if (suppressZoom) 0 else 180, easing = FastOutSlowInEasing),
        label = "lead artwork reveal",
    )

    val coverShape = RoundedCornerShape(4.dp)
    Box(
        Modifier
            .size(side)
            .cardFocusScale(activeFocused)
            .then(
                if (lite) Modifier else Modifier.shadow(
                    elevation = 10.dp,
                    shape = coverShape,
                    ambientColor = Color.Black.copy(alpha = 0.26f),
                    spotColor = Color.Black.copy(alpha = 0.34f),
                ),
            )
            .clip(coverShape)
            .background(c.panel),
        contentAlignment = Alignment.Center,
    ) {
        if (showFallback) {
            MusicArtwork(
                title = title,
                artwork = "",
                modifier = Modifier.fillMaxSize(),
                sampleSize = 360,
                contentDescription = null,
            )
        } else {
            if (!loaded) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(c.panel)
                        .background(c.foreground.copy(alpha = skeletonPulse.value * 0.42f)),
                )
            }
            AsyncImage(
                model = coverRequest(
                    url = source.url,
                    sampleSize = 512,
                    placeholderCacheKey = source.placeholderCacheKey,
                    cacheKeyBase = source.cacheIdentityUrl,
                ),
                contentDescription = "${title}封面",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = imageAlpha },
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
        Box(
            Modifier
                .fillMaxSize()
                .border(1.dp, c.rim, coverShape),
        )
    }
}

@Composable
private fun EditorialRankListSection(
    firstChart: JSONObject?,
    hasAnyCharts: Boolean,
    previewSongs: List<Song>,
    chartLoading: Boolean,
    previewLoading: Boolean,
    chartStatus: String,
    currentSongKey: String?,
    onPlaySong: (Song) -> Unit,
    onSongMenu: (Song, Int) -> Unit,
    onOpenFirstChart: (JSONObject) -> Unit,
    onFirstChartMenu: (JSONObject, FocusRequester) -> Unit,
    onOpenAllCharts: () -> Unit,
    onRetryCharts: () -> Unit,
    allChartsFocus: FocusRequester,
    rankFocuses: List<FocusRequester>,
    fallbackChartFocus: FocusRequester,
    retryFocus: FocusRequester,
    entryAnchor: FocusAnchor?,
    upFocus: FocusRequester,
    leftFocus: FocusRequester?,
    tagFocus: FocusAnchor?,
    onStepDown: () -> Unit,
    onFocusTracked: (FocusRequester) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val inTouchMode = rememberInTouchMode()
    val compactBody = viewport.isCompactBody
    val short = viewport.isShortHeight
    val chartTitle = firstChart?.optString("title")?.trim()?.ifBlank { "音乐榜单" } ?: "音乐榜单"
    val shownSongs = remember(previewSongs) { previewSongs.take(3) }

    val firstBodyFocus: FocusRequester? = when {
        shownSongs.isNotEmpty() -> rankFocuses.firstOrNull()
        chartLoading || previewLoading -> null
        firstChart != null -> fallbackChartFocus
        else -> retryFocus
    }
    val stepDownKeyMod = Modifier.onPreviewKeyEvent { event ->
        if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
            onStepDown()
            true
        } else {
            false
        }
    }

    Column(
        modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(if (short) 2.dp else 3.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = chartTitle,
                color = c.foreground,
                fontFamily = FontFamily.Serif,
                fontSize = if (compactBody) 18.sp else 20.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (hasAnyCharts) {
                PrismInteractiveSurface(
                    onClick = onOpenAllCharts,
                    modifier = Modifier
                        .focusRequester(allChartsFocus)
                        .onFocusChanged { if (it.isFocused) onFocusTracked(allChartsFocus) }
                        .then(if (firstBodyFocus == null) stepDownKeyMod else Modifier)
                        .focusProperties {
                            up = upFocus
                            left = leftFocus ?: FocusRequester.Cancel
                            right = FocusRequester.Cancel
                            if (firstBodyFocus != null) down = firstBodyFocus
                        },
                    shape = RoundedCornerShape(8.dp),
                    focusScale = 1f,
                    focusRing = c.focus,
                    revealOnFocus = false,
                    role = Role.Button,
                    contentDescription = "全部榜单",
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) { focused ->
                    val linkColor = if (focused) c.foreground else c.muted
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "全部榜单",
                            color = linkColor,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                        Glyph("chevR", Modifier.size(12.dp), linkColor)
                    }
                }
            }
        }

        when {
            shownSongs.isNotEmpty() -> {
                shownSongs.forEachIndexed { index, song ->
                    val rowFocus = rankFocuses.getOrNull(index) ?: remember(index) { FocusRequester() }
                    val isCurrent = currentSongKey != null && song.key == currentSongKey
                    val isLast = index == shownSongs.lastIndex
                    val rowUp = when {
                        index > 0 -> rankFocuses[index - 1]
                        hasAnyCharts -> allChartsFocus
                        else -> upFocus
                    }
                    EditorialRankTrackRow(
                        rank = index + 1,
                        song = song,
                        current = isCurrent,
                        short = short,
                        compactBody = compactBody,
                        hideArtist = viewport.isUltraTightBody,
                        modifier = Modifier
                            .then(if (index == 0 && entryAnchor != null) Modifier.focusAnchor(entryAnchor) else Modifier)
                            .focusRequester(rowFocus)
                            .onFocusChanged { if (it.isFocused) onFocusTracked(rowFocus) }
                            .then(if (isLast) stepDownKeyMod else Modifier)
                            .focusProperties {
                                up = rowUp
                                left = leftFocus ?: FocusRequester.Cancel
                                right = FocusRequester.Cancel
                                if (!isLast) down = rankFocuses[index + 1]
                            },
                        onClick = { onPlaySong(song) },
                        onLongPress = { onSongMenu(song, index) },
                    )
                }
            }

            chartLoading || previewLoading -> {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(if (short) 4.dp else 8.dp),
                ) {
                    repeat(3) { idx ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .height(if (short) 36.dp else 38.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            PrismSkeletonLine("", Modifier.size(34.dp).clip(RoundedCornerShape(3.dp)))
                            PrismSkeletonLine(
                                label = if (idx == 0) "正在加载榜单" else "",
                                modifier = Modifier.weight(1f).height(14.dp),
                            )
                        }
                    }
                }
            }

            firstChart != null -> {
                EditorialChartFallbackCard(
                    chart = firstChart,
                    short = short,
                    modifier = Modifier
                        .then(if (entryAnchor != null) Modifier.focusAnchor(entryAnchor) else Modifier)
                        .focusRequester(fallbackChartFocus)
                        .onFocusChanged { if (it.isFocused) onFocusTracked(fallbackChartFocus) }
                        .then(stepDownKeyMod)
                        .focusProperties {
                            up = if (hasAnyCharts) allChartsFocus else upFocus
                            left = leftFocus ?: FocusRequester.Cancel
                            right = FocusRequester.Cancel
                        },
                    onClick = { onOpenFirstChart(firstChart) },
                    onLongPress = { onFirstChartMenu(firstChart, fallbackChartFocus) },
                )
            }

            else -> {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = chartStatus.ifBlank { "暂时无法加载榜单" },
                        color = c.muted,
                        fontSize = 13.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    PrismAction(
                        label = "重试",
                        onClick = {
                            if (!inTouchMode) {
                                listOfNotNull(
                                    allChartsFocus.takeIf { hasAnyCharts },
                                    leftFocus,
                                    tagFocus?.takeIf { it.attached }?.requester,
                                    upFocus,
                                ).any { runCatching { it.requestFocus() }.getOrDefault(false) }
                            }
                            onRetryCharts()
                        },
                        modifier = Modifier
                            .then(if (entryAnchor != null) Modifier.focusAnchor(entryAnchor) else Modifier)
                            .focusRequester(retryFocus)
                            .onFocusChanged { if (it.isFocused) onFocusTracked(retryFocus) }
                            .then(stepDownKeyMod)
                            .focusProperties {
                                up = upFocus
                                left = leftFocus ?: FocusRequester.Cancel
                                right = FocusRequester.Cancel
                            },
                        compact = true,
                    )
                }
            }
        }
    }
}

@Composable
private fun EditorialRankTrackRow(
    rank: Int,
    song: Song,
    current: Boolean,
    short: Boolean,
    compactBody: Boolean,
    hideArtist: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val touchFirst = LocalDeviceProfile.current.touchFirst
    val inTouchMode = rememberInTouchMode()
    val hasSpaceForHint = !compactBody && !hideArtist && !viewport.isUltraTightBody && viewport.windowWidth >= 760.dp
    val rowShape = RoundedCornerShape(6.dp)
    PrismInteractiveSurface(
        onClick = onClick,
        onLongPress = onLongPress,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = if (short) 38.dp else 44.dp),
        shape = rowShape,
        focusScale = 1f,
        focusRing = c.focus,
        revealOnFocus = false,
        role = Role.Button,
        contentDescription = "播放 ${song.title}",
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
        contentAlignment = Alignment.CenterStart,
    ) { focused ->
        val longPressHintAlpha = rememberDelayedFocusHint(
            activeFocused = focused,
            enabled = !touchFirst && !inTouchMode && onLongPress != null && hasSpaceForHint,
            delayMs = 450L,
        )
        val showLongPressHint = longPressHintAlpha > 0.01f
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = rank.toString(),
                color = when {
                    current -> c.accent
                    focused -> c.foreground
                    else -> c.muted
                },
                fontSize = 15.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = 1,
                modifier = Modifier.width(20.dp),
            )
            Box(
                Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .border(1.dp, c.rim, RoundedCornerShape(3.dp)),
            ) {
                CoverArt(
                    song = song,
                    modifier = Modifier.fillMaxSize(),
                    radius = 3.dp,
                    sampleSize = 120,
                )
            }
            Text(
                text = song.title,
                color = if (current) c.accent else c.foreground,
                fontSize = if (compactBody) 14.sp else 14.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .focusedMarquee(focused),
            )
            val artist = song.artist.trim()
            if (artist.isNotEmpty() && !hideArtist) {
                Text(
                    text = artist,
                    color = c.muted,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.End,
                    modifier = Modifier.widthIn(
                        max = when {
                            compactBody -> 92.dp
                            showLongPressHint -> 88.dp
                            else -> 118.dp
                        },
                    ),
                )
            }
            if (showLongPressHint) {
                Text(
                    text = "长按更多",
                    color = c.muted.copy(alpha = 0.9f),
                    fontSize = 11.sp,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.graphicsLayer { alpha = longPressHintAlpha },
                )
            }
        }
    }
}

/**
 * Real chart entry card displayed on the right side of Spread when chart preview songs are not cached yet
 * and no extra prefetch budget is spent. Never fabricates placeholder track data.
 */
@Composable
private fun EditorialChartFallbackCard(
    chart: JSONObject,
    short: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
) {
    val c = LocalPrismColors.current
    val title = remember(chart) { chart.optString("title").trim().ifBlank { "音乐榜单" } }
    val artwork = remember(chart) {
        chart.optString("coverImg").trim().ifBlank { chart.optString("artwork").trim() }
    }
    val inlineLines = remember(chart) { inlineChartPreviewLines(chart) }
    val subtitle = remember(chart) { chartSubtitleOf(chart) }
    val cardShape = RoundedCornerShape(10.dp)

    PrismInteractiveSurface(
        onClick = onClick,
        onLongPress = onLongPress,
        modifier = modifier.fillMaxWidth(),
        shape = cardShape,
        focusScale = 1f,
        focusRing = c.focus,
        revealOnFocus = false,
        backgroundColor = c.lift,
        borderColor = c.line,
        role = Role.Button,
        contentDescription = "打开榜单 $title",
        contentPadding = PaddingValues(if (short) 10.dp else 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) { focused ->
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier
                    .size(if (short) 56.dp else 68.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .border(1.dp, c.rim, RoundedCornerShape(4.dp)),
            ) {
                MusicArtwork(
                    title = title,
                    artwork = artwork,
                    modifier = Modifier.fillMaxSize(),
                    sampleSize = 200,
                    contentDescription = null,
                )
            }
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                if (inlineLines.isNotEmpty()) {
                    inlineLines.forEach { line ->
                        Text(
                            text = line,
                            color = c.foreground.copy(alpha = 0.88f),
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else {
                    Text(
                        text = title,
                        color = c.foreground,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = subtitle.ifBlank { "点击查看完整榜单曲目" },
                        color = c.muted,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Glyph("chevR", Modifier.size(14.dp), if (focused) c.focus else c.muted)
        }
    }
}
