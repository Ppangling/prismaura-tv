package tv.prism.ui.discovery

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import kotlinx.coroutines.launch
import org.json.JSONObject
import tv.prism.LoadingStatus
import tv.prism.MainActivity
import tv.prism.TrackMenuTarget
import tv.prism.library.LibraryState
import tv.prism.library.Song
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.PrismOverlayState
import tv.prism.ui.PrismShellFocusState
import tv.prism.ui.qualityTagOf
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.CARD_FOCUS_SCALE
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalMiniPlayerClearance
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismSkeletonLine
import tv.prism.ui.widgets.EditorialTones
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.coverRequest
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.isMonoPalette
import tv.prism.ui.widgets.isValidArtworkUrl
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.rememberCoverArtworkSource
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberSkeletonPulse
import tv.prism.ui.widgets.rememberVisualHoverActive
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.tvClickable
import tv.prism.ui.widgets.uniqueComposeKeys
import tv.prism.ui.widgets.viewportScrollFade

internal fun inlineChartPreviewLines(chart: JSONObject): List<String> {
    val array = chart.optJSONArray("top3")
        ?: chart.optJSONArray("musicList")
        ?: chart.optJSONArray("tracks")
        ?: return emptyList()
    val lines = ArrayList<String>(3)
    for (i in 0 until minOf(array.length(), 3)) {
        val obj = array.optJSONObject(i)
        if (obj != null) {
            val title = obj.optString("title").ifBlank { obj.optString("name") }.trim()
            val artist = obj.optString("artist").ifBlank { obj.optString("singer") }.trim()
            if (title.isNotEmpty()) {
                val suffix = if (artist.isNotEmpty()) " · $artist" else ""
                lines.add("${lines.size + 1}  $title$suffix")
            }
        } else {
            val raw = array.optString(i).trim()
            if (raw.isNotEmpty()) {
                lines.add("${lines.size + 1}  $raw")
            }
        }
    }
    return lines
}

internal fun chartSubtitleOf(chart: JSONObject): String {
    val title = chart.optString("title").trim()
    for (key in listOf("updateFrequency", "period", "updateTip", "description")) {
        val value = chart.optString(key).replace('\n', ' ').replace(Regex("\\s+"), " ").trim()
        if (value.isNotEmpty() && !value.equals(title, ignoreCase = true)) {
            return value
        }
    }
    return ""
}

private val INLINE_RANK_PREFIX_RE = Regex("^\\d+\\s+")

/**
 * Room-04/05 editorial chart poster sleeve:
 * - Tonal studio backdrop with peeking glossy vinyl record behind the right edge of the 1:1 sleeve.
 * - Real artwork: uncropped 1:1 square LP sleeve with subtle spine specular highlight and ZERO
 *   overlaid text, preventing duplicate titles or collision with baked-in poster graphics.
 * - Missing artwork (or load failure): tonal acoustic-arc LP sleeve with oversized italic serif rank
 *   numeral (`01`/`02`/...) and peeking vinyl record.
 */
@Composable
private fun DiscoverChartPoster(
    rankLabel: String,
    artwork: String,
    toneColor: Color,
    modifier: Modifier = Modifier,
    pureMode: Boolean = false,
) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val motion = LocalAuraMotion.current
    val lite = tier == AuraVisualTier.Lite
    val trimmed = artwork.trim()
    val hasArtwork = isValidArtworkUrl(trimmed)
    val source = rememberCoverArtworkSource(trimmed, sampleSize = 360)
    var loaded by remember(trimmed) { mutableStateOf(false) }
    var loadFailed by remember(trimmed) { mutableStateOf(false) }
    val showEditorialSleeve = !hasArtwork || loadFailed
    val skeletonPulse = rememberSkeletonPulse(active = hasArtwork && !loaded && !loadFailed)
    val imageAlpha by animateFloatAsState(
        targetValue = if (loaded) 1f else 0f,
        animationSpec = tween(if (lite || !motion) 0 else 180, easing = FastOutSlowInEasing),
        label = "chart sleeve reveal",
    )

    val resolvedTone = remember(toneColor, c) {
        when {
            c.isMonoPalette() -> Color(0xFF56565B)
            c.isLight -> lerp(toneColor, Color(0xFF2B2623), 0.14f)
            else -> toneColor
        }
    }
    val sleeveShape = RoundedCornerShape(8.dp)
    val sleeveInset = if (pureMode) 11.dp else 9.dp
    val textMeasurer = rememberTextMeasurer(cacheSize = 4)

    Box(
        modifier
            .drawWithCache {
                val baseDark = lerp(resolvedTone, Color(0xFF101219), 0.64f)
                val baseDeep = lerp(resolvedTone, Color(0xFF0A0C12), 0.78f)
                val bgBrush = Brush.linearGradient(
                    colors = listOf(baseDark, baseDeep),
                    start = Offset.Zero,
                    end = Offset(size.width, size.height),
                )
                val glowBrush = Brush.radialGradient(
                    0.0f to resolvedTone.copy(alpha = 0.28f),
                    1.0f to Color.Transparent,
                    center = Offset(size.width * 0.25f, size.height * 0.18f),
                    radius = maxOf(size.width, size.height) * 0.85f,
                )
                val insetPx = sleeveInset.toPx()
                val sleeveDim = (size.height - insetPx * 2f).coerceIn(24f, (size.width - insetPx * 2f).coerceAtLeast(24f))
                val discRadius = (sleeveDim * 0.455f).coerceAtLeast(14f)
                val preferredCenterX = insetPx + sleeveDim * 0.88f
                val maxCenterX = (size.width - discRadius * 0.62f).coerceAtLeast(insetPx + sleeveDim * 0.55f)
                val discCenter = Offset(preferredCenterX.coerceAtMost(maxCenterX), size.height * 0.5f)
                val shadowCenter = discCenter + Offset(1.dp.toPx(), 2.5.dp.toPx())
                val shadowBrush = Brush.radialGradient(
                    0.68f to Color.Black.copy(alpha = 0.48f),
                    1.0f to Color.Transparent,
                    center = shadowCenter,
                    radius = discRadius * 1.16f,
                )
                val vinylBrush = if (lite) {
                    Brush.radialGradient(
                        0f to Color(0xFF26262C),
                        1f to Color(0xFF0B0C10),
                        center = discCenter,
                        radius = discRadius,
                    )
                } else {
                    Brush.sweepGradient(
                        colorStops = arrayOf(
                            0.00f to Color(0xFF13161E),
                            0.12f to Color(0xFF6B6C6C),
                            0.20f to Color(0xFF181A1D),
                            0.46f to Color(0xFF060810),
                            0.62f to Color(0xFF52545C),
                            0.70f to Color(0xFF14151B),
                            1.00f to Color(0xFF13161E),
                        ),
                        center = discCenter,
                    )
                }
                val sleeveRightEdge = insetPx + sleeveDim
                val castShadowWidth = (11.dp.toPx()).coerceAtMost((size.width - sleeveRightEdge).coerceAtLeast(0f))
                val castShadowBrush = Brush.horizontalGradient(
                    0f to Color.Black.copy(alpha = 0.50f),
                    1f to Color.Transparent,
                    startX = sleeveRightEdge,
                    endX = sleeveRightEdge + castShadowWidth,
                )
                val strokeW = 0.75.dp.toPx()
                val grooveCount = if (lite) 6 else 13
                val gStart = discRadius * 0.36f
                val gEnd = discRadius * 0.94f
                val gStep = (gEnd - gStart) / grooveCount

                onDrawBehind {
                    drawRect(bgBrush)
                    drawRect(glowBrush)
                    // Subtle backdrop vinyl disc peeking from behind the right edge of the sleeve
                    if (size.width > sleeveDim + insetPx + 10.dp.toPx()) {
                        drawCircle(shadowBrush, radius = discRadius * 1.16f, center = shadowCenter)
                        rotate(degrees = -28f, pivot = discCenter) {
                            drawCircle(vinylBrush, radius = discRadius, center = discCenter)
                        }
                        for (i in 0 until grooveCount) {
                            drawCircle(
                                color = if (i % 2 == 0) Color.White.copy(alpha = 0.095f) else Color.Black.copy(alpha = 0.28f),
                                radius = gStart + i * gStep,
                                center = discCenter,
                                style = Stroke(strokeW),
                            )
                        }
                        drawCircle(
                            color = Color.White.copy(alpha = 0.20f),
                            radius = discRadius - strokeW * 0.5f,
                            center = discCenter,
                            style = Stroke(strokeW),
                        )
                        drawCircle(color = resolvedTone, radius = discRadius * 0.32f, center = discCenter)
                        drawCircle(color = Color(0xFFD5B07B).copy(alpha = 0.88f), radius = discRadius * 0.06f, center = discCenter)
                        drawCircle(color = Color(0xFF19191D), radius = discRadius * 0.036f, center = discCenter)
                        if (castShadowWidth > 0f) {
                            drawRect(
                                brush = castShadowBrush,
                                topLeft = Offset(sleeveRightEdge, insetPx),
                                size = Size(castShadowWidth, sleeveDim),
                            )
                        }
                    }
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        // 1:1 square LP sleeve anchored cleanly on the left with subtle inset
        Box(
            Modifier
                .padding(start = sleeveInset, top = sleeveInset, bottom = sleeveInset)
                .fillMaxHeight()
                .aspectRatio(1f, matchHeightConstraintsFirst = true)
                .clip(sleeveShape)
                .background(lerp(resolvedTone, Color(0xFF14161E), 0.32f)),
        ) {
            if (showEditorialSleeve) {
                // Imageless / fallback Room-04 acoustic-arc LP sleeve with oversized italic serif rank
                Spacer(
                    Modifier
                        .fillMaxSize()
                        .drawWithCache {
                            val sleeveDark = lerp(resolvedTone, Color(0xFF0E1016), 0.38f)
                            val sleeveBrush = Brush.linearGradient(
                                colors = listOf(resolvedTone, sleeveDark),
                                start = Offset.Zero,
                                end = Offset(size.width * 0.9f, size.height),
                            )
                            val rankText = rankLabel.trim()
                            val rankLayout = if (rankText.isNotEmpty()) {
                                textMeasurer.measure(
                                    text = rankText,
                                    style = TextStyle(
                                        fontFamily = FontFamily.Serif,
                                        fontStyle = FontStyle.Italic,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = (size.height * (if (pureMode) 0.54f else 0.48f)).coerceIn(26f, 82f).toSp(),
                                        letterSpacing = (-2).sp,
                                    ),
                                    maxLines = 1,
                                )
                            } else null
                            val arcCount = if (lite) 5 else 9
                            val arcStep = size.width * 0.14f
                            val arcStroke = 0.9.dp.toPx()
                            val spineX = 3.dp.toPx()

                            onDrawBehind {
                                drawRect(sleeveBrush)
                                val origin = Offset(size.width * 0.04f, size.height * 1.04f)
                                for (i in 1..arcCount) {
                                    drawCircle(
                                        color = Color.White.copy(alpha = 0.15f),
                                        radius = arcStep * i,
                                        center = origin,
                                        style = Stroke(arcStroke),
                                    )
                                }
                                // Subtle gatefold spine highlight on left edge
                                drawLine(
                                    color = Color.White.copy(alpha = 0.22f),
                                    start = Offset(spineX, 0f),
                                    end = Offset(spineX, size.height),
                                    strokeWidth = 1.dp.toPx(),
                                )
                                drawLine(
                                    color = Color.Black.copy(alpha = 0.20f),
                                    start = Offset(spineX + 1.5.dp.toPx(), 0f),
                                    end = Offset(spineX + 1.5.dp.toPx(), size.height),
                                    strokeWidth = 1.dp.toPx(),
                                )
                                if (rankLayout != null) {
                                    drawText(
                                        textLayoutResult = rankLayout,
                                        color = Color.White.copy(alpha = if (pureMode) 0.38f else 0.30f),
                                        topLeft = Offset(size.width * 0.10f, size.height * 0.04f),
                                    )
                                }
                            }
                        },
                )
            } else {
                if (!loaded) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(lerp(c.panel, resolvedTone, 0.22f))
                            .background(c.foreground.copy(alpha = skeletonPulse.value * 0.35f)),
                    )
                }
                AsyncImage(
                    model = coverRequest(
                        url = source.url,
                        sampleSize = 360,
                        placeholderCacheKey = source.placeholderCacheKey,
                        cacheKeyBase = source.cacheIdentityUrl,
                    ),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alignment = BiasAlignment(0f, -0.25f),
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
                // Tactile vinyl LP sleeve finish: left spine sheen & subtle glossy top rim
                Box(
                    Modifier
                        .fillMaxSize()
                        .drawWithCache {
                            val spineBrush = Brush.horizontalGradient(
                                0.0f to Color.White.copy(alpha = 0.18f),
                                0.06f to Color.Black.copy(alpha = 0.16f),
                                0.12f to Color.Transparent,
                            )
                            onDrawBehind { drawRect(spineBrush) }
                        },
                )
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .border(0.75.dp, Color.White.copy(alpha = 0.16f), sleeveShape),
            )
        }
    }
}

/**
 * Room-04/05 two-column chart card:
 * - Left (40% / 44% in pure mode): [DiscoverChartPoster] with 1:1 LP sleeve + peeking glossy vinyl disc
 *   (zero overlaid text on cover artwork, preventing duplicate titles or collision with baked-in poster text).
 * - Right: crisp chart title header + Top 3 track previews with italic serif accent rank numbers `01/02/03`.
 */
@Composable
internal fun PrismChartCard(
    title: String,
    artwork: String,
    preview: List<Song>,
    modifier: Modifier = Modifier,
    groupTitle: String = "",
    subtitle: String = "",
    inlinePreview: List<String> = emptyList(),
    compact: Boolean = false,
    loadingPreview: Boolean = false,
    rankNumber: Int = 1,
    pureMode: Boolean = false,
    onLongPress: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val short = viewport.isShortHeight
    val shape = RoundedCornerShape(14.dp)
    val interaction = remember { MutableInteractionSource() }
    val rawHovered by interaction.collectIsHoveredAsState()
    val hovered = rememberVisualHoverActive(rawHovered)
    val cleanTitle = remember(title) { title.trim().ifBlank { "榜单" } }

    val trackTitles = remember(preview, inlinePreview) {
        if (preview.isNotEmpty()) {
            preview.take(3).map { it.title }
        } else {
            inlinePreview.take(3).map { it.replace(INLINE_RANK_PREFIX_RE, "").trim() }.filter { it.isNotEmpty() }
        }
    }
    val toneColor = remember(rankNumber, cleanTitle) {
        val idx = ((rankNumber - 1) % EditorialTones.size + EditorialTones.size) % EditorialTones.size
        EditorialTones[idx]
    }
    val rankLabel = remember(rankNumber) { "%02d".format(rankNumber.coerceAtLeast(1)) }
    val cardHeight = when {
        pureMode && short -> 122.dp
        pureMode -> 152.dp
        short -> 108.dp
        viewport.isCompactBody -> 122.dp
        viewport.compactDiscoveryShelves -> 118.dp
        compact -> 124.dp
        else -> 132.dp
    }
    val posterFraction = if (pureMode) 0.44f else 0.40f
    val cardFill = when {
        hovered -> c.focus.copy(alpha = 0.06f)
        c.isLight -> c.panel.copy(alpha = 0.78f)
        else -> c.lift
    }

    Row(
        modifier
            .height(cardHeight)
            .hoverable(interaction)
            .auraFocus(shape, scale = CARD_FOCUS_SCALE, ring = c.focus)
            .clip(shape)
            .background(cardFill)
            .tvClickable(onClick = onClick, onLongPress = onLongPress, role = Role.Button),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DiscoverChartPoster(
            rankLabel = rankLabel,
            artwork = artwork,
            toneColor = toneColor,
            pureMode = pureMode,
            modifier = Modifier
                .fillMaxWidth(posterFraction)
                .fillMaxHeight(),
        )
        Column(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .padding(
                    horizontal = if (viewport.isCompactBody) 12.dp else 16.dp,
                    vertical = when {
                        short -> 8.dp
                        viewport.compactDiscoveryShelves -> 10.dp
                        pureMode -> 14.dp
                        else -> 12.dp
                    },
                ),
            verticalArrangement = Arrangement.Center,
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = cleanTitle,
                    color = c.foreground,
                    fontSize = when {
                        pureMode && !short -> 16.5.sp
                        short -> 14.sp
                        viewport.compactDiscoveryShelves -> 15.sp
                        else -> 15.5.sp
                    },
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (pureMode) {
                    Text(
                        text = rankLabel,
                        color = c.muted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
            Spacer(Modifier.height(if (short) 4.dp else if (pureMode) 9.dp else 6.dp))
            if (trackTitles.isNotEmpty()) {
                val trackGap = when {
                    pureMode && !short -> 8.dp
                    short -> 3.dp
                    viewport.compactDiscoveryShelves -> 4.5.dp
                    else -> 6.dp
                }
                val trackFontSize = when {
                    short -> 12.sp
                    viewport.compactDiscoveryShelves -> 12.5.sp
                    else -> 13.sp
                }
                Column(verticalArrangement = Arrangement.spacedBy(trackGap)) {
                    trackTitles.forEachIndexed { idx, trackName ->
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(9.dp),
                        ) {
                            Text(
                                text = "0${idx + 1}",
                                color = if (idx == 0) c.foreground else c.muted,
                                fontSize = if (pureMode && idx == 0 && !short) 13.5.sp else trackFontSize,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                            Text(
                                text = trackName,
                                color = if (idx == 0) c.foreground else c.foreground.copy(alpha = 0.84f),
                                fontSize = if (pureMode && idx == 0 && !short) 14.sp else trackFontSize,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            } else if (loadingPreview) {
                Column(verticalArrangement = Arrangement.spacedBy(if (short) 6.dp else 8.dp)) {
                    PrismSkeletonLine("", Modifier.fillMaxWidth(0.76f).height(11.dp))
                    PrismSkeletonLine("", Modifier.fillMaxWidth(0.62f).height(11.dp))
                    PrismSkeletonLine("", Modifier.fillMaxWidth(0.68f).height(11.dp))
                }
            } else {
                val secondaryText = subtitle.trim()
                    .takeIf { it.isNotEmpty() && !it.equals(cleanTitle, ignoreCase = true) }
                    ?: groupTitle.trim().takeIf { it.isNotEmpty() && !it.equals(cleanTitle, ignoreCase = true) }
                    ?: "点击查看完整榜单曲目"
                Text(
                    text = secondaryText,
                    color = c.muted,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun DiscoverChartsSkeleton(
    cols: Int,
    short: Boolean,
    compactBody: Boolean,
) {
    val viewport = LocalPrismViewport.current
    val count = cols.coerceIn(1, 2)
    val height = when {
        short -> 108.dp
        compactBody -> 122.dp
        viewport.compactDiscoveryShelves -> 118.dp
        else -> 132.dp
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(if (compactBody) 12.dp else 16.dp),
    ) {
        repeat(count) { idx ->
            PrismSkeletonLine(
                label = if (idx == 0) "正在加载榜单" else "",
                modifier = Modifier
                    .weight(1f)
                    .height(height)
                    .clip(RoundedCornerShape(14.dp)),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun ColumnScope.ChartDetailView(
    selectedChart: JSONObject,
    libraryState: LibraryState,
    mvCapableIds: Set<String>,
    headUp: Modifier,
    navTabFocus: FocusRequester,
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    onCloseChartDetail: () -> Unit,
    onRefreshChart: (() -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    val activity = LocalContext.current as MainActivity
    val isTv = LocalDeviceProfile.current.isTv
    val viewport = LocalPrismViewport.current
    val session = activity.discoverySession
    val chartSongs = session.chartSongs
    val inTouchMode = rememberInTouchMode()
    var appendFrom by remember(selectedChart) { mutableIntStateOf(-1) }

    val info = session.chartInfo ?: selectedChart
    val chartTitle = info.optString("title").trim().ifBlank { "榜单" }
    val chartArtwork = info.optString("coverImg").trim().ifBlank { info.optString("artwork").trim() }
    val chartSub = chartSubtitleOf(info)
    val chartMeta = buildList {
        add("音乐榜单")
        if (chartSub.isNotBlank()) add(chartSub)
        if (chartSongs.isNotEmpty()) add("${chartSongs.size} 首")
    }.joinToString(" · ")
    val compact = viewport.isCompactBody || viewport.isShortHeight

    val showFloatingNowPlaying = activity.queue.isNotEmpty() &&
        (viewport.shellChromeMode == tv.prism.ui.PrismShellChromeMode.HandsetBottomDock || viewport.isShortHeight)
    DetailFloatingTopBar(
        onBack = onCloseChartDetail,
        showNowPlaying = showFloatingNowPlaying,
        onOpenPlayer = {
            overlays.playerOrigin = activity.page to shellFocus.detailHeaderFocus.requester
            activity.playerOpen = true
        },
        showBackOnTv = false,
        upFocus = navTabFocus,
    )

    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = if (compact) 4.dp else 8.dp, bottom = if (compact) 12.dp else 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 14.dp else 22.dp),
    ) {
        if (!viewport.isUltraTightBody) {
            DiscoverChartPoster(
                rankLabel = "01",
                artwork = chartArtwork,
                toneColor = EditorialTones[0],
                pureMode = !compact,
                modifier = Modifier
                    .width(if (compact) 114.dp else 160.dp)
                    .height(if (compact) 82.dp else 114.dp)
                    .clip(RoundedCornerShape(12.dp)),
            )
        }
        Column(
            Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 6.dp),
        ) {
            Text(
                text = chartMeta,
                color = c.muted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = chartTitle,
                color = c.foreground,
                fontFamily = FontFamily.Serif,
                fontSize = if (compact) 22.sp else 30.sp,
                lineHeight = if (compact) 28.sp else 36.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (chartSongs.isNotEmpty() || onRefreshChart != null || !isTv) {
                Spacer(Modifier.height(2.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    if (chartSongs.isNotEmpty()) {
                        DetailPrimaryPlayButton(
                            label = "播放全部",
                            onClick = { activity.playCollection(chartSongs) },
                            modifier = Modifier.focusAnchor(shellFocus.detailHeaderFocus).then(headUp),
                            compact = compact,
                        )
                        DetailCircleIconAction(
                            icon = "shuffle",
                            description = "随机播放",
                            onClick = { activity.playCollection(chartSongs, shuffle = true) },
                            modifier = headUp,
                            compact = compact,
                        )
                    }
                    if (onRefreshChart != null) {
                        DetailCircleIconAction(
                            icon = "refresh",
                            description = "刷新榜单",
                            onClick = onRefreshChart,
                            modifier = if (chartSongs.isEmpty()) Modifier.focusAnchor(shellFocus.discoverEntryFocus).then(headUp) else headUp,
                            compact = compact,
                        )
                    }
                }
            }
        }
    }

    Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))

    if (!session.chartHasEntry && appendFrom < 0) {
        Box(
            Modifier
                .size(0.dp)
                .focusAnchor(shellFocus.detailLoadingFocus)
                .focusProperties { up = navTabFocus }
                .focusable(),
        )
        Box(Modifier.padding(top = 16.dp)) {
            LoadingStatus(session.chartDetailStatus, 13)
        }
    } else {
        val chartFavoriteKeys = remember(libraryState.favorites) {
            libraryState.favorites.mapTo(HashSet()) { it.key }
        }
        val showChartDuration = remember(viewport.isCompactBody, chartSongs) {
            !viewport.isCompactBody && chartSongs.any { it.durationSeconds > 0 }
        }
        val chartSongKeys = remember(chartSongs) { uniqueComposeKeys(chartSongs) { it.key } }
        fun rowRequester(index: Int, key: String) = if (index == 0) shellFocus.discoverEntryFocus.requester
        else shellFocus.trackFocus(key)
        LaunchedEffect(appendFrom, session.chartDetailLoading) {
            if (appendFrom < 0 || session.chartDetailLoading) return@LaunchedEffect
            if (!inTouchMode && !activity.playerOpen && (chartSongs.size > appendFrom || !session.chartMore)) {
                val target = minOf(appendFrom, chartSongs.lastIndex)
                withFrameNanos { }
                if (target >= 0) rowRequester(target, chartSongKeys[target]).requestAfterScroll {
                    shellFocus.chartSongListState.scrollToItem(target)
                } else runCatching { navTabFocus.requestFocus() }
            }
            appendFrom = -1
        }
        val revealSpec = rememberEdgeBringIntoViewSpec(12.dp)
        CompositionLocalProvider(
            LocalBringIntoViewSpec provides revealSpec,
            LocalFocusRevealInScroll provides true,
        ) {
            LazyColumn(
                state = shellFocus.chartSongListState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .viewportScrollFade(shellFocus.chartSongListState),
                contentPadding = PaddingValues(top = 6.dp, bottom = maxOf(20.dp, LocalMiniPlayerClearance.current)),
            ) {
                itemsIndexed(
                    chartSongs,
                    key = { index, song -> chartSongKeys.getOrNull(index) ?: "${song.key}#$index" },
                ) { index, song ->
                    val rowKey = chartSongKeys.getOrNull(index) ?: "${song.key}#$index"
                    val rowFocus = rowRequester(index, rowKey)
                    shellFocus.detailCardFocus["song:$rowKey"] = rowFocus
                    DetailEditorialTrackRow(
                        song = song,
                        index = index,
                        onClick = { activity.playSingle(song) },
                        modifier = if (index == 0) {
                            Modifier.focusAnchor(shellFocus.discoverEntryFocus).focusProperties {
                                if (shellFocus.detailHeaderFocus.attached) up = shellFocus.detailHeaderFocus.requester
                            }
                        } else {
                            Modifier.focusRequester(rowFocus)
                        },
                        current = activity.queue.getOrNull(activity.queueIndex)?.key == song.key,
                        showCover = true,
                        showArtist = true,
                        showDuration = showChartDuration,
                        showDivider = index < chartSongs.lastIndex,
                        favorite = song.key in chartFavoriteKeys,
                        qualityTag = qualityTagOf(song),
                        showMv = song.pluginId in mvCapableIds,
                        onFocus = { shellFocus.detailFocusMemory.value = rowFocus to index },
                        onMore = { overlays.trackMenu = TrackMenuTarget(song, originFocus = "song:$rowKey") },
                    )
                }
                if (session.chartMore || appendFrom >= 0) {
                    item(key = "chart-more") {
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            if (session.chartDetailStatus.isNotBlank() && !session.chartDetailLoading) {
                                LoadingStatus(session.chartDetailStatus, 13)
                            }
                            PrismAction(
                                if (session.chartDetailLoading) "正在加载…" else "加载更多",
                                {
                                    if (session.chartMore && !session.chartDetailLoading) {
                                        if (!inTouchMode) appendFrom = chartSongs.size
                                        session.loadChartPage()
                                    }
                                },
                                Modifier.keepFocusVisible()
                                    .then(if (chartSongs.isEmpty() && onRefreshChart == null) Modifier.focusAnchor(shellFocus.discoverEntryFocus).then(headUp) else Modifier)
                                    .onFocusChanged {
                                        if (!it.isFocused && session.chartDetailLoading) appendFrom = -1
                                    },
                                compact = compact,
                            )
                        }
                    }
                }
            }
        }
    }
}
