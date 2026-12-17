package tv.prism.ui.discovery

import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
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
import tv.prism.sources.Plugin
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.PrismShellFocusState
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.CARD_FOCUS_SCALE
import tv.prism.ui.widgets.CoverArt
import tv.prism.ui.widgets.FavoriteHeartBadge
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.MusicArtwork
import tv.prism.ui.widgets.NowPlayingBars
import tv.prism.ui.widgets.PrismInteractiveSurface
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.coverRequest
import tv.prism.ui.widgets.favoriteHeartBurst
import tv.prism.ui.widgets.favoriteHeartScale
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.focusedMarquee
import tv.prism.ui.widgets.isValidArtworkUrl
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.pointerTapWithPress
import tv.prism.ui.widgets.rememberCoverArtworkSource
import tv.prism.ui.widgets.rememberDelayedFocusHint
import tv.prism.ui.widgets.rememberFavoriteHeartMotion
import tv.prism.ui.widgets.rememberSkeletonPulse
import tv.prism.ui.widgets.rememberVisualFocusActive
import tv.prism.ui.widgets.rememberVisualHoverActive
import tv.prism.ui.widgets.tvClickable

/**
 * Lightweight bridge allowing active Artist / Album / Sheet detail pages to publish their
 * Room 06.3 `.stageBack` origin label and subview back override to the shell-hosted
 * [DetailFloatingTopBar] without duplicating a second back bar on wide/TV viewports.
 */
internal object BrowseDetailTopBarState {
    var originLabel by mutableStateOf("")
    var subViewBackHandler by mutableStateOf<(() -> Unit)?>(null)
    var rightDownHandler by mutableStateOf<(() -> Boolean)?>(null)
    val nowPlayingFocus = FocusAnchor()
}

/** Room 06.3 `.stageBack` top bar ("‹ 返回" + muted right origin/source label + optional "正在播放"). */
@Composable
internal fun DetailFloatingTopBar(
    onBack: () -> Unit,
    showNowPlaying: Boolean,
    onOpenPlayer: () -> Unit,
    modifier: Modifier = Modifier,
    overDarkBackdrop: Boolean = false,
    showBackOnTv: Boolean = false,
    backFocus: FocusRequester? = null,
    playerFocus: FocusRequester? = null,
    upFocus: FocusRequester? = null,
    downFocus: FocusRequester? = null,
    originLabel: String = "",
) {
    val c = LocalPrismColors.current
    val isTv = LocalDeviceProfile.current.isTv
    val showBack = !isTv || showBackOnTv
    val useBridge = showBackOnTv && originLabel.isBlank()
    val effectiveOrigin = if (useBridge) BrowseDetailTopBarState.originLabel else originLabel
    val effectiveBack: () -> Unit = if (useBridge) {
        { BrowseDetailTopBarState.subViewBackHandler?.invoke() ?: onBack() }
    } else onBack
    if (!showBack && !showNowPlaying && effectiveOrigin.isBlank()) return

    val ink = if (overDarkBackdrop) Color.White else c.foreground
    val mutedInk = if (overDarkBackdrop) Color.White.copy(alpha = 0.82f) else c.muted
    Row(modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        if (showBack) {
            PrismInteractiveSurface(
                onClick = effectiveBack,
                modifier = Modifier
                    .offset(x = (-10).dp)
                    .then(if (backFocus != null) Modifier.focusRequester(backFocus) else Modifier)
                    .focusProperties {
                        if (upFocus != null) up = upFocus
                        if (downFocus != null) down = downFocus
                    },
                shape = RoundedCornerShape(999.dp),
                focusScale = 1f,
                focusRing = c.focus,
                revealOnFocus = false,
                role = Role.Button,
                contentDescription = "返回",
                contentPadding = PaddingValues(start = 4.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Glyph("back", Modifier.size(16.dp), ink)
                    Text("返回", color = ink, fontFamily = FontFamily.SansSerif, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                }
            }
        }
        Spacer(Modifier.weight(1f))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (effectiveOrigin.isNotBlank()) {
                Text(
                    text = effectiveOrigin,
                    color = mutedInk.copy(alpha = 0.9f),
                    fontFamily = FontFamily.SansSerif,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 220.dp),
                )
            }
            if (showNowPlaying) {
                PrismInteractiveSurface(
                    onClick = onOpenPlayer,
                    modifier = Modifier
                        .then(if (useBridge) Modifier.focusAnchor(BrowseDetailTopBarState.nowPlayingFocus) else Modifier)
                        .then(if (playerFocus != null) Modifier.focusRequester(playerFocus) else Modifier)
                        .onPreviewKeyEvent { event ->
                            if (useBridge && event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
                                BrowseDetailTopBarState.rightDownHandler?.invoke() == true
                            } else {
                                false
                            }
                        }
                        .focusProperties {
                            if (upFocus != null) up = upFocus
                            if (downFocus != null) down = downFocus
                        },
                    shape = RoundedCornerShape(999.dp),
                    focusScale = 1f,
                    focusRing = c.focus,
                    revealOnFocus = false,
                    role = Role.Button,
                    contentDescription = "正在播放",
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) { focused ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        NowPlayingBars(c.accent, height = 12.dp, barWidth = 2.dp)
                        Text("正在播放", color = if (focused) c.foreground else mutedInk, fontFamily = FontFamily.SansSerif, fontSize = 13.sp, maxLines = 1)
                    }
                }
            }
        }
    }
}

/**
 * Room 06.3 full-aspect (`ContentScale.Fit`) artwork container for artist portraits and album jackets.
 * Single-stage cover transition (AGENTS.md §2.5): breathing panel while loading, monogram only on empty/error.
 */
@Composable
internal fun DetailFitArtwork(
    title: String,
    artwork: String,
    modifier: Modifier = Modifier,
    sampleSize: Int? = 512,
    cornerRadius: Dp = 2.dp,
    elevated: Boolean = true,
    onLoadFailed: (() -> Unit)? = null,
    contentDescription: String? = "${title}封面",
) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val shape = RoundedCornerShape(cornerRadius)
    val trimmedArtwork = artwork.trim()
    val hasArtwork = isValidArtworkUrl(trimmedArtwork)
    val source = rememberCoverArtworkSource(trimmedArtwork, sampleSize)
    var loaded by remember(trimmedArtwork) { mutableStateOf(false) }
    var loadFailed by remember(trimmedArtwork) { mutableStateOf(false) }
    val shadowMod = if (elevated && tier != AuraVisualTier.Lite) {
        Modifier.shadow(elevation = if (c.isLight) 6.dp else 12.dp, shape = shape, clip = false)
    } else Modifier

    if (!hasArtwork || loadFailed) {
        MusicArtwork(
            title = title,
            artwork = "",
            modifier = modifier.then(shadowMod).clip(shape).border(1.dp, c.line, shape),
            sampleSize = sampleSize,
            contentDescription = contentDescription,
        )
        return
    }

    val skeletonAlpha = rememberSkeletonPulse(active = !loaded)
    Box(
        modifier = modifier
            .then(shadowMod)
            .clip(shape)
            .background(c.panel)
            .drawWithCache {
                onDrawBehind {
                    if (!loaded) drawRect(c.foreground.copy(alpha = skeletonAlpha.value * 0.42f))
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(
            model = coverRequest(
                url = source.url,
                sampleSize = sampleSize,
                placeholderCacheKey = source.placeholderCacheKey,
                cacheKeyBase = source.cacheIdentityUrl,
            ),
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
            onSuccess = { loaded = true },
            onError = {
                if (!source.fallbackOnError()) {
                    loadFailed = true
                    onLoadFailed?.invoke()
                }
            },
        )
        Box(Modifier.matchParentSize().border(1.dp, c.line, shape))
    }
}

/** Room 06.3 `.mosaic` 2x2 square collage for playlists without an explicit cover (>= 4 tracks). */
@Composable
internal fun DetailMosaicArtwork(
    title: String,
    artworkUrls: List<String>,
    modifier: Modifier = Modifier,
    sampleSize: Int? = 512,
    tileSampleSize: Int = 220,
    cornerRadius: Dp = 2.dp,
    elevated: Boolean = true,
) {
    if (artworkUrls.size < 4) {
        DetailFitArtwork(
            title = title,
            artwork = artworkUrls.firstOrNull().orEmpty(),
            modifier = modifier,
            sampleSize = sampleSize,
            cornerRadius = cornerRadius,
            elevated = elevated,
        )
        return
    }
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val shape = RoundedCornerShape(cornerRadius)
    val shadowMod = if (elevated && tier != AuraVisualTier.Lite) {
        Modifier.shadow(elevation = if (c.isLight) 6.dp else 12.dp, shape = shape, clip = false)
    } else Modifier
    Box(
        modifier = modifier
            .then(shadowMod)
            .clip(shape)
            .background(c.panel)
            .semantics { contentDescription = "${title}封面" },
    ) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            for (row in 0..1) {
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    for (col in 0..1) {
                        MusicArtwork(
                            title = title,
                            artwork = artworkUrls[row * 2 + col],
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            sampleSize = tileSampleSize,
                            contentDescription = null,
                        )
                    }
                }
            }
        }
        Box(Modifier.matchParentSize().border(1.dp, c.line, shape))
    }
}

/** Room 06.3 `.edithead` section header (crisp sans-serif section title + optional trailing link/status). */
@Composable
internal fun DetailSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = if (compact) 30.dp else 34.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            color = c.foreground,
            fontFamily = FontFamily.SansSerif,
            fontSize = if (compact) 15.5.sp else 16.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.weight(1f))
        trailing?.invoke(this)
    }
}

/** Room 06.3 in-place independent retry row for a failed data lane (songs / albums / detail). */
@Composable
internal fun DetailRetryRow(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String = "",
) {
    val c = LocalPrismColors.current
    PrismInteractiveSurface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().heightIn(min = 44.dp),
        shape = RoundedCornerShape(8.dp),
        focusScale = 1f,
        focusRing = c.focus,
        revealOnFocus = true,
        role = Role.Button,
        contentDescription = label,
        backgroundColor = c.lift,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.CenterStart,
    ) { focused ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Glyph("refresh", Modifier.size(16.dp), if (focused) c.foreground else c.muted)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = label,
                    color = if (focused) c.foreground else c.foreground.copy(alpha = 0.9f),
                    fontFamily = FontFamily.SansSerif,
                    fontSize = 14.sp,
                    fontWeight = if (focused) FontWeight.Medium else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle.isNotBlank()) {
                    Text(subtitle, color = c.muted, fontFamily = FontFamily.SansSerif, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** Room 06.3 album sleeve card used in the Artist horizontal shelf and 4-col/full album grids. */
@Composable
internal fun ArtistAlbumSleeveCard(
    album: JSONObject,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    onLongPress: (() -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    val cardShape = RoundedCornerShape(6.dp)
    val artShape = RoundedCornerShape(3.dp)
    var focused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(focused)
    val interaction = remember { MutableInteractionSource() }
    val rawHovered by interaction.collectIsHoveredAsState()
    val hovered = rememberVisualHoverActive(rawHovered)
    val title = album.optString("title").ifBlank { album.optString("name").ifBlank { "未知专辑" } }
    val artwork = album.optString("artwork").ifBlank { album.optString("coverImg") }

    Column(
        modifier
            .keepFocusVisible()
            .hoverable(interaction)
            .onFocusChanged { focused = it.isFocused }
            .auraFocus(cardShape, scale = CARD_FOCUS_SCALE, ring = c.focus)
            .clip(cardShape)
            .background(when { visualFocused -> c.focus.copy(alpha = if (c.isLight) 0.06f else 0.08f); hovered -> c.lift; else -> Color.Transparent })
            .tvClickable(onClick = onClick, onLongPress = onLongPress, role = Role.Button)
            .padding(3.dp),
        verticalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 4.dp),
    ) {
        MusicArtwork(
            title = title,
            artwork = artwork,
            modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(artShape).border(1.dp, c.line, artShape),
            sampleSize = 240,
            contentDescription = "${title}专辑封面",
        )
        Text(
            text = title,
            color = if (visualFocused) c.foreground else c.foreground.copy(alpha = 0.92f),
            fontFamily = FontFamily.SansSerif,
            fontSize = if (compact) 12.sp else 13.sp,
            lineHeight = 17.sp,
            fontWeight = if (visualFocused) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.focusedMarquee(visualFocused),
        )
    }
}

@Composable
internal fun MoreArtistSongsRow(
    loading: Boolean,
    failed: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val label = when {
        loading -> "正在加载更多歌曲…"
        failed -> "重试加载歌曲"
        else -> "继续加载歌曲"
    }
    PrismInteractiveSurface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().padding(vertical = 6.dp),
        shape = RoundedCornerShape(8.dp),
        revealOnFocus = true,
        enabled = !loading,
        backgroundColor = c.panel,
        borderColor = c.line,
    ) { focused ->
        val ink = if (focused) c.focus else c.accent
        Row(
            Modifier.fillMaxWidth().heightIn(min = 46.dp)
                .background(Brush.horizontalGradient(listOf(ink.copy(alpha = if (focused) .15f else .06f), Color.Transparent)))
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(30.dp).border(1.dp, ink.copy(alpha = .22f), CircleShape)
                .padding(3.dp).background(ink.copy(alpha = .10f), CircleShape), contentAlignment = Alignment.Center) {
                Glyph(if (failed || loading) "refresh" else "chev", Modifier.size(16.dp), ink)
            }
            Spacer(Modifier.width(9.dp))
            Text(label, color = c.foreground, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Room 06.3 `.moreSleeve` vinyl-groove square card matching album cards in size and style. */
@Composable
internal fun MoreAlbumsSleeveCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    label: String = "更多专辑",
    loading: Boolean = false,
    compact: Boolean = false,
) {
    val c = LocalPrismColors.current
    val cardShape = RoundedCornerShape(6.dp)
    val picShape = RoundedCornerShape(3.dp)
    var focused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(focused)
    val interaction = remember { MutableInteractionSource() }
    val rawHovered by interaction.collectIsHoveredAsState()
    val hovered = rememberVisualHoverActive(rawHovered)

    Column(
        modifier
            .keepFocusVisible()
            .hoverable(interaction)
            .onFocusChanged { focused = it.isFocused }
            .auraFocus(cardShape, scale = CARD_FOCUS_SCALE, ring = c.focus)
            .clip(cardShape)
            .background(when { visualFocused -> c.focus.copy(alpha = if (c.isLight) 0.06f else 0.08f); hovered -> c.lift; else -> Color.Transparent })
            .semantics { contentDescription = if (loading) "正在加载更多专辑" else "加载更多专辑" }
            .tvClickable(onClick = onClick, role = Role.Button)
            .padding(3.dp),
        verticalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 4.dp),
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1f).clip(picShape).background(c.panel.copy(alpha = 0.65f)).border(1.dp, c.line, picShape),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.fillMaxSize()) {
                drawRect(
                    brush = Brush.linearGradient(
                        colors = listOf(c.lift, c.line),
                        start = Offset.Zero,
                        end = Offset(size.width, size.height),
                    ),
                )
                val strokePx = 1.dp.toPx()
                val minDim = size.minDimension
                drawCircle(color = c.line, radius = minDim * 0.27f, center = center, style = Stroke(width = strokePx))
                drawCircle(color = c.line, radius = minDim * 0.46f, center = center, style = Stroke(width = strokePx))
            }
            Glyph(
                kind = if (loading) "refresh" else "chevR",
                modifier = Modifier.size(if (compact) 18.dp else 22.dp),
                color = if (loading) c.muted else c.accent,
            )
        }
        Text(
            text = if (loading) "加载中…" else label,
            color = if (visualFocused) c.foreground else c.foreground.copy(alpha = 0.90f),
            fontSize = if (compact) 12.sp else 13.sp,
            lineHeight = 17.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.focusedMarquee(visualFocused),
        )
    }
}

/** Shared album grid rows builder (used by Artist albums-only overview and `全部专辑` subview). */
internal fun LazyListScope.appendArtistAlbumGridRows(
    albums: List<JSONObject>,
    albumKeys: List<String>,
    gridCols: Int,
    compact: Boolean,
    showMoreSleeve: Boolean,
    albumAppendFailed: Boolean,
    albumLoading: Boolean,
    anchorFirstCardToDetailHeader: Boolean,
    twoColumn: Boolean,
    moreSleeveFocus: FocusRequester,
    shellFocus: PrismShellFocusState,
    plugin: Plugin?,
    onOpenAlbum: (Plugin, JSONObject, String) -> Unit,
    onShowSubjectMenu: (Plugin, String, JSONObject, FocusRequester) -> Unit,
    onRequestMoreAlbums: () -> Unit,
    onMoveFocusLeft: () -> Boolean,
    onAlbumFocused: (Int) -> Unit,
) {
    val totalSlots = albums.size + if (showMoreSleeve) 1 else 0
    val rowCount = (totalSlots + gridCols - 1) / gridCols
    items(rowCount, key = { rowIdx -> "artist-album-grid-row-$rowIdx" }) { rowIdx ->
        Row(
            Modifier.fillMaxWidth().padding(bottom = if (compact) 10.dp else 14.dp),
            horizontalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            for (col in 0 until gridCols) {
                val slot = rowIdx * gridCols + col
                val leftEdgeMod = if (twoColumn && col == 0) {
                    Modifier.onPreviewKeyEvent { ev ->
                        ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionLeft && onMoveFocusLeft()
                    }
                } else Modifier
                when {
                    slot < albums.size -> {
                        val album = albums[slot]
                        val key = albumKeys[slot]
                        val cardFocus = shellFocus.detailFocus(key)
                        val anchorMod = if (anchorFirstCardToDetailHeader && slot == 0) {
                            Modifier.onFocusChanged { shellFocus.detailHeaderFocused = it.isFocused }
                                .focusAnchor(shellFocus.detailHeaderFocus)
                        } else Modifier
                        ArtistAlbumSleeveCard(
                            album = album,
                            modifier = Modifier
                                .weight(1f)
                                .then(anchorMod)
                                .focusRequester(cardFocus)
                                .then(leftEdgeMod)
                                .onFocusChanged {
                                    if (it.isFocused) {
                                        onAlbumFocused(slot)
                                        shellFocus.detailFocusMemory.value = cardFocus to rowIdx
                                    }
                                },
                            compact = compact,
                            onLongPress = { plugin?.let { onShowSubjectMenu(it, "album", album, cardFocus) } },
                            onClick = { plugin?.let { onOpenAlbum(it, album, key) } },
                        )
                    }
                    slot == albums.size && showMoreSleeve -> {
                        MoreAlbumsSleeveCard(
                            onClick = onRequestMoreAlbums,
                            label = if (albumAppendFailed) "重试加载" else "更多专辑",
                            loading = albumLoading,
                            compact = compact,
                            modifier = Modifier.weight(1f).focusRequester(moreSleeveFocus).then(leftEdgeMod),
                        )
                    }
                    else -> Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

/** Room 06.3 solid primary pill button (`.main`: `c.foreground` fill, `c.background` ink, offset `c.focus` ring). */
@Composable
internal fun DetailPrimaryPlayButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    compact: Boolean = false,
    icon: String = "play",
    contentDescription: String = label,
) {
    val c = LocalPrismColors.current
    val pillShape = RoundedCornerShape(999.dp)
    PrismInteractiveSurface(
        onClick = onClick,
        modifier = modifier,
        shape = pillShape,
        enabled = enabled,
        focusScale = 1f,
        focusRing = c.focus,
        revealOnFocus = false,
        role = Role.Button,
        contentDescription = contentDescription,
        backgroundColor = Color.Transparent,
        contentPadding = PaddingValues(3.dp),
    ) {
        Row(
            Modifier
                .heightIn(min = if (compact) 34.dp else 38.dp)
                .clip(pillShape)
                .background(c.foreground)
                .padding(horizontal = if (compact) 13.dp else 17.dp, vertical = if (compact) 6.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 7.dp),
        ) {
            Glyph(icon, Modifier.size(if (compact) 14.dp else 15.dp), c.background)
            Text(
                label,
                color = c.background,
                fontFamily = FontFamily.SansSerif,
                fontSize = if (compact) 13.5.sp else 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Room 06.3 borderless circular icon action (`.actions .sphere`). */
@Composable
internal fun DetailCircleIconAction(
    icon: String,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    enabled: Boolean = true,
    compact: Boolean = false,
) {
    val c = LocalPrismColors.current
    val buttonSize = if (compact) 38.dp else 40.dp
    val interaction = remember { MutableInteractionSource() }
    val rawHovered by interaction.collectIsHoveredAsState()
    val hovered = rememberVisualHoverActive(rawHovered)
    val heartMotion = rememberFavoriteHeartMotion(icon)

    PrismInteractiveSurface(
        onClick = {
            heartMotion?.onUserToggle()
            onClick()
        },
        modifier = modifier
            .size(buttonSize)
            .favoriteHeartBurst(heartMotion, accentColor = c.accent)
            .hoverable(interaction),
        shape = CircleShape,
        enabled = enabled,
        selected = active,
        focusScale = 1f,
        focusRing = c.focus,
        revealOnFocus = false,
        role = Role.Button,
        contentDescription = description,
        backgroundColor = if (hovered) c.lift else Color.Transparent,
    ) { focused ->
        val tint = when {
            active -> c.accent
            focused -> c.foreground
            else -> c.foreground.copy(alpha = 0.84f)
        }
        Box(
            Modifier.size(buttonSize).background(if (focused) c.lift else Color.Transparent, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Glyph(
                icon,
                Modifier
                    .size(if (compact) 18.dp else 19.dp)
                    .favoriteHeartScale(heartMotion),
                tint,
            )
        }
    }
}

/** Room 06.3 borderless editorial track row used across Artist, Album, Sheet, and Chart detail views. */
@Composable
internal fun DetailEditorialTrackRow(
    song: Song,
    index: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    current: Boolean = false,
    showCover: Boolean = true,
    showArtist: Boolean = false,
    showDuration: Boolean = true,
    showDivider: Boolean = true,
    favorite: Boolean = false,
    qualityTag: String? = null,
    showMv: Boolean = false,
    onFocus: () -> Unit = {},
    onMore: (() -> Unit)? = null,
    dense: Boolean = false,
    showLongPressHintOnTvFocus: Boolean = true,
    hideIndexOnCompact: Boolean = false,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val touchFirst = LocalDeviceProfile.current.touchFirst
    val inTouchMode = rememberInTouchMode()
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    var focused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(focused)
    val anchoredFocused = focused && !windowFocused && !inTouchMode
    val interaction = remember { MutableInteractionSource() }
    val rawHovered by interaction.collectIsHoveredAsState()
    val hovered = rememberVisualHoverActive(rawHovered)
    val compact = viewport.isCompactBody
    val showIndex = !(hideIndexOnCompact && compact)
    val minRowHeight = when {
        dense -> if (showCover) 43.dp else 41.dp
        showCover -> if (compact) 56.dp else 54.dp
        else -> if (compact) 48.dp else 46.dp
    }
    val rowGap = when { compact -> 8.dp; dense -> 10.dp; else -> 12.dp }
    val rowShape = RoundedCornerShape(if (dense) 6.dp else 10.dp)
    val rowFill = when {
        visualFocused -> c.focus.copy(alpha = if (c.isLight) 0.07f else 0.09f)
        anchoredFocused -> c.focus.copy(alpha = 0.03f)
        current -> c.accent.copy(alpha = if (c.isLight) 0.09f else 0.10f)
        hovered -> c.lift
        else -> Color.Transparent
    }
    val hasSpaceForLongPressHint = !compact && !viewport.isUltraTightBody && viewport.windowWidth >= 680.dp
    val longPressHintAlpha = rememberDelayedFocusHint(
        activeFocused = visualFocused,
        enabled = showLongPressHintOnTvFocus && !touchFirst && !inTouchMode && onMore != null && hasSpaceForLongPressHint,
        delayMs = 450L,
    )
    val showTvLongPressCue = longPressHintAlpha > 0.01f
    val showMoreIcon = onMore != null && !showTvLongPressCue && (touchFirst || hovered || (!showLongPressHintOnTvFocus && visualFocused))

    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier
                .fillMaxWidth()
                .heightIn(min = minRowHeight)
                .keepFocusVisible()
                .hoverable(interaction)
                .onFocusChanged {
                    focused = it.isFocused
                    if (it.isFocused) onFocus()
                }
                .auraFocus(shape = rowShape, scale = 1f, ring = c.focus)
                .clip(rowShape)
                .background(rowFill)
                .semantics { if (current) stateDescription = "正在播放" }
                .tvClickable(onClick = onClick, onLongPress = onMore, role = Role.Button)
                .padding(horizontal = if (compact) 4.dp else 8.dp, vertical = if (dense) 3.dp else 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(rowGap),
        ) {
            if (showIndex) {
                Box(Modifier.width(22.dp), contentAlignment = Alignment.CenterStart) {
                    Text(
                        text = "%02d".format(index + 1),
                        color = when {
                            current -> c.accent
                            visualFocused -> c.foreground
                            else -> c.muted
                        },
                        fontFamily = FontFamily.SansSerif,
                        fontSize = if (dense) 12.5.sp else 12.sp,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                    )
                }
            }
            if (showCover) {
                CoverArt(
                    song = song,
                    modifier = Modifier.size(if (dense) 36.dp else if (compact) 38.dp else 40.dp),
                    radius = if (dense) 3.dp else 5.dp,
                    sampleSize = 128,
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = song.title,
                        color = if (current) c.accent else c.foreground,
                        fontSize = if (compact) 14.sp else 15.sp,
                        fontWeight = if (current || visualFocused) FontWeight.Medium else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false).focusedMarquee(visualFocused),
                    )
                    if (song.isVip) DetailInlineBadge("VIP")
                    if (showMv && song.hasMv) DetailInlineBadge("MV")
                    if (!compact && qualityTag != null) DetailInlineBadge(qualityTag)
                }
                if (showArtist && song.artist.isNotBlank() && song.artist != "未知歌手") {
                    Text(song.artist, color = c.muted, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (current) NowPlayingBars(c.accent, height = 13.dp, barWidth = 2.5.dp)
            FavoriteHeartBadge(
                favorite = favorite,
                itemKey = song.key,
                color = c.accent,
                size = 13.5.dp,
            )
            if (showTvLongPressCue) {
                Text(
                    text = "长按更多",
                    color = c.muted,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.graphicsLayer { alpha = longPressHintAlpha },
                )
            }
            if (showDuration && song.durationSeconds > 0) {
                Text(
                    text = song.durationLabel,
                    color = c.muted,
                    fontSize = if (compact) 11.5.sp else 12.5.sp,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    modifier = Modifier.widthIn(min = if (compact) 34.dp else 40.dp),
                )
            }
            if (showMoreIcon) {
                val currentMore by rememberUpdatedState(onMore)
                Box(
                    Modifier
                        .size(30.dp)
                        .focusProperties { canFocus = false }
                        .clip(CircleShape)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            contentDescription = "更多 · ${song.title}"
                            onClick { currentMore(); true }
                        }
                        .pointerTapWithPress { currentMore() },
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph("more", Modifier.size(15.dp), if (hovered || visualFocused) c.foreground.copy(alpha = 0.85f) else c.muted.copy(alpha = 0.65f))
                }
            }
        }
        if (showDivider) {
            Box(Modifier.fillMaxWidth().padding(horizontal = if (compact) 4.dp else 8.dp).height(1.dp).background(c.line))
        }
    }
}

@Composable
private fun DetailInlineBadge(label: String) {
    val c = LocalPrismColors.current
    Box(
        Modifier.clip(RoundedCornerShape(4.dp))
            .background(c.accent.copy(alpha = if (c.isLight) 0.12f else 0.14f))
            .padding(horizontal = 4.5.dp, vertical = 1.dp),
    ) {
        Text(label, color = c.accent, fontSize = 9.5.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

internal fun formatTotalDurationMinutes(songs: List<Song>): String {
    if (songs.isEmpty()) return ""
    val known = songs.filter { it.durationSeconds > 0 }
    if (known.size < songs.size) return ""
    val totalMin = (known.sumOf { it.durationSeconds.toLong() } / 60L).coerceAtLeast(1L)
    return "$totalMin 分钟"
}
