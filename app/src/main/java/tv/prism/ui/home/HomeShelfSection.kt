package tv.prism.ui.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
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
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import kotlin.math.PI
import kotlin.math.sin
import tv.prism.library.MusicPlaylist
import tv.prism.library.Song
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.PrismViewport
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.CARD_ANCHORED_RING_ALPHA
import tv.prism.ui.widgets.CARD_ANCHORED_RING_WIDTH
import tv.prism.ui.widgets.CARD_FOCUS_RING_WIDTH
import tv.prism.ui.widgets.CARD_HOVER_RING_ALPHA
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalMarqueeSuspended
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.MusicCollageArtwork
import tv.prism.ui.widgets.NowPlayingBars
import tv.prism.ui.widgets.artworkMonogramInitial
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.cardFocusScale
import tv.prism.ui.widgets.coverRequest
import tv.prism.ui.widgets.focusedMarquee
import tv.prism.ui.widgets.isMonoPalette
import tv.prism.ui.widgets.isValidArtworkUrl
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.rememberCoverArtworkSource
import tv.prism.ui.widgets.rememberSkeletonPulse
import tv.prism.ui.widgets.rememberVisualFocusActive
import tv.prism.ui.widgets.rememberVisualHoverActive
import tv.prism.ui.widgets.resolveCollectionArtworks
import tv.prism.ui.widgets.tvClickable

internal data class HomeShelf(
    val id: String,
    val title: String,
    val songs: List<Song> = emptyList(),
    val playlists: List<MusicPlaylist> = emptyList(),
) {
    val covers: List<Song> = songs.distinctBy(Song::key).take(20)
    val cardKeys: List<String> =
        if (playlists.isEmpty()) covers.map(Song::key) else playlists.map(MusicPlaylist::id)
}

/**
 * Computes Room 06.4 visible shelf column count across the active viewport width:
 * - Portrait phone (`< 355dp`): 2 columns; (`355..679dp`, e.g. `390×844`): 3 columns (`11-手机.png`).
 * - Portrait tablet (`>= 680dp`): 5 columns.
 * - Landscape (`> 1100dp`, Tablet `1280×800`): 8 columns.
 * - Landscape (`940..1100dp`, TV `960×540`, Car `1024×540`, Car Wide `960×300`): 7 columns (`TV.png`).
 * - Landscape (`800..939dp`): 6 columns.
 * - Landscape (`< 800dp`, Car Split `540×300`, `680..799dp`): 4 columns (`15-车机分屏.png`).
 */
internal fun homeShelfVisibleColumns(viewport: PrismViewport): Int = viewport.homeShelfColumns

internal fun homeShelfGridColumns(viewport: PrismViewport): Int = homeShelfVisibleColumns(viewport)

internal fun homeShelfGap(viewport: PrismViewport): Dp = viewport.homeShelfGap

/** Horizontal inset that keeps the 2dp focus halo + ring of edge cards inside the LazyRow clip. */
private val HomeShelfFocusEdgeInset = 4.dp

/**
 * Room 06.4 Home shelf switcher bar (`.switch64`, `height = 42.dp`):
 * - Multiple shelves: flat horizontal tabs (`常听 / 收藏 / 歌单 / 最近播放`) with a `20.dp × 2.dp`
 *   accent underline on the selected tab, paired with `极光电台` on the right end.
 * - Single visible shelf: static bold section title without underline, paired with `极光电台`.
 */
@Composable
internal fun HomeShelfSwitcherRow(
    shelves: List<HomeShelf>,
    selectedShelfId: String,
    tabRequesters: Map<String, FocusRequester>,
    actionFocus: FocusRequester,
    onSelectShelf: (String) -> Unit,
    onUp: () -> Boolean,
    onDownFromTab: () -> Boolean,
    onFocusCaptured: (FocusRequester) -> Unit,
    modifier: Modifier = Modifier,
    onLeftFromFirstTab: (() -> Boolean)? = null,
    trailingSlot: (@Composable (lastTabRequester: FocusRequester?) -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val isShortLandscape = viewport.isShortHeight && !viewport.isPortrait
    val isCompact = isShortLandscape || viewport.isCompactWidth
    val scrollState = rememberScrollState()
    val tabSpacing = when {
        viewport.isUltraTightBody -> 4.dp
        isCompact -> 8.dp
        else -> 14.dp
    }
    val singleShelf = shelves.size == 1
    val lastTabRequester = if (singleShelf) null else shelves.lastOrNull()?.let { tabRequesters[it.id] }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = if (isShortLandscape) 36.dp else 42.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (singleShelf) {
            val shelf = shelves.first()
            Text(
                text = shelf.title,
                color = c.foreground,
                fontFamily = FontFamily.SansSerif,
                fontSize = when {
                    isShortLandscape -> 14.sp
                    isCompact -> 15.sp
                    else -> 16.5.sp
                },
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 2.dp, vertical = 4.dp),
            )
        } else {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(scrollState),
                horizontalArrangement = Arrangement.spacedBy(tabSpacing),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                shelves.forEachIndexed { idx, shelf ->
                    val requester = tabRequesters[shelf.id] ?: FocusRequester.Default
                    val isSelected = shelf.id == selectedShelfId
                    ShelfSwitcherTab(
                        label = shelf.title,
                        selected = isSelected,
                        compact = isCompact,
                        shortLandscape = isShortLandscape,
                        ultraTight = viewport.isUltraTightBody,
                        onClick = { onSelectShelf(shelf.id) },
                        modifier = Modifier
                            .focusRequester(requester)
                            .keepFocusVisible()
                            .onFocusChanged { if (it.isFocused) onFocusCaptured(requester) }
                            .focusProperties {
                                if (idx > 0) {
                                    left = tabRequesters[shelves[idx - 1].id] ?: FocusRequester.Cancel
                                } else if (onLeftFromFirstTab == null) {
                                    left = FocusRequester.Cancel
                                }
                                right = when {
                                    idx + 1 < shelves.size -> tabRequesters[shelves[idx + 1].id] ?: FocusRequester.Cancel
                                    trailingSlot != null -> actionFocus
                                    else -> FocusRequester.Cancel
                                }
                            }
                            .onPreviewKeyEvent { event ->
                                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                when (event.key) {
                                    Key.DirectionUp -> onUp()
                                    Key.DirectionDown -> onDownFromTab()
                                    Key.DirectionLeft -> if (idx == 0 && onLeftFromFirstTab != null) onLeftFromFirstTab() else false
                                    else -> false
                                }
                            },
                    )
                }
            }
        }

        if (trailingSlot != null) {
            Spacer(Modifier.width(if (isCompact) 6.dp else 10.dp))
            trailingSlot(lastTabRequester)
        }
    }
}

@Composable
private fun ShelfSwitcherTab(
    label: String,
    selected: Boolean,
    compact: Boolean,
    shortLandscape: Boolean,
    ultraTight: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    var rawFocused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(rawFocused)
    val shape = RoundedCornerShape(7.dp)

    val labelColor = when {
        selected || visualFocused -> c.foreground
        else -> c.muted
    }

    Box(
        modifier = modifier
            .heightIn(min = if (shortLandscape) 34.dp else 40.dp)
            .onFocusChanged { rawFocused = it.isFocused }
            .auraFocus(shape = shape, scale = 1f, ring = c.focus)
            .clip(shape)
            .background(if (visualFocused) c.lift else Color.Transparent)
            .semantics { this.selected = selected }
            .tvClickable(onClick = onClick, role = Role.Button)
            .padding(
                horizontal = when {
                    ultraTight -> 4.dp
                    compact -> 6.dp
                    else -> 6.dp
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = labelColor,
            fontFamily = FontFamily.SansSerif,
            fontSize = when {
                shortLandscape -> 14.sp
                compact -> 15.sp
                else -> 16.sp
            },
            fontWeight = if (selected || visualFocused) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (selected) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .width(if (compact) 18.dp else 20.dp)
                    .height(2.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(c.accent),
            )
        }
    }
}

/**
 * Room 06.4 landscape single horizontal card strip (`.strip64`):
 * - Displays [visibleColumns] square cards across `pageBodyWidth` (TV = 7, Tablet >1100dp = 8,
 *   800..939dp = 6, Car Split / 680..799dp = 4) and scrolls horizontally for additional items.
 * - Smooth TV D-pad horizontal stepping calls [onMoveHorizontal] so off-screen cards scroll into
 *   composition before receiving focus.
 */
@Composable
internal fun HomeShelfHorizontalStrip(
    shelf: HomeShelf,
    rowState: LazyListState,
    cardRequesters: List<FocusRequester>,
    currentSongKey: String?,
    onCardFocused: (String, Int, FocusRequester) -> Unit,
    onMoveUp: () -> Boolean,
    onMoveHorizontal: (targetIndex: Int) -> Boolean,
    onPlaySong: (Song) -> Unit,
    onOpenTrackMenu: (Song, String, FocusRequester) -> Unit,
    onOpenPlaylist: (String) -> Unit,
    modifier: Modifier = Modifier,
    onMoveDown: (() -> Boolean)? = null,
    onLeftFromFirstCard: (() -> Boolean)? = null,
    availableWidth: Dp? = null,
    visibleColumnsOverride: Int? = null,
    maxTileWidth: Dp? = null,
) {
    val viewport = LocalPrismViewport.current
    val compact = viewport.isCompactWidth || viewport.isShortHeight
    val visibleCols = visibleColumnsOverride ?: homeShelfVisibleColumns(viewport)
    val gap = homeShelfGap(viewport)
    /* LazyRow clips its main axis: keep room for the focus halo on the first/last visible card. */
    val edgeInset = HomeShelfFocusEdgeInset
    val stripWidth = availableWidth ?: viewport.pageBodyWidth
    val tileWidth = ((stripWidth - edgeInset * 2 - gap * (visibleCols - 1)) / visibleCols)
        .let { natural -> if (maxTileWidth != null) natural.coerceAtMost(maxTileWidth) else natural }
        .coerceAtLeast(86.dp)
    val playlistShelf = shelf.id == HOME_PLAYLISTS

    LazyRow(
        state = rowState,
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(gap),
        contentPadding = PaddingValues(horizontal = edgeInset, vertical = 2.dp),
        verticalAlignment = Alignment.Top,
    ) {
        items(
            count = shelf.cardKeys.size,
            key = { index -> "${shelf.id}:${shelf.cardKeys[index]}" },
        ) { itemIndex ->
            val key = shelf.cardKeys[itemIndex]
            val cardFocus = cardRequesters[itemIndex]
            val cardMod = Modifier
                .width(tileWidth)
                .focusRequester(cardFocus)
                .keepFocusVisible()
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (event.key) {
                        Key.DirectionUp -> onMoveUp()
                        Key.DirectionDown -> onMoveDown?.invoke() ?: false
                        Key.DirectionLeft -> if (itemIndex > 0) onMoveHorizontal(itemIndex - 1) else onLeftFromFirstCard?.invoke() ?: true
                        Key.DirectionRight -> if (itemIndex + 1 < shelf.cardKeys.size) {
                            onMoveHorizontal(itemIndex + 1)
                        } else {
                            true
                        }
                        else -> false
                    }
                }
                .onFocusChanged { if (it.isFocused) onCardFocused(key, itemIndex, cardFocus) }

            HomeShelfItemCard(
                shelf = shelf,
                playlistShelf = playlistShelf,
                itemIndex = itemIndex,
                cardFocus = cardFocus,
                currentSongKey = currentSongKey,
                compact = compact,
                onPlaySong = onPlaySong,
                onOpenTrackMenu = onOpenTrackMenu,
                onOpenPlaylist = onOpenPlaylist,
                modifier = cardMod,
            )
        }
    }
}

/**
 * One horizontal row of Room 06.4 square content cards used for portrait multi-row grids
 * (`11-手机.png`: 3 columns on phone, 5 columns on portrait tablet).
 */
@Composable
internal fun HomeShelfGridRow(
    shelf: HomeShelf,
    rowIndex: Int,
    columns: Int,
    totalRows: Int,
    cardRequesters: List<FocusRequester>,
    currentSongKey: String?,
    onCardFocused: (String, Int, FocusRequester) -> Unit,
    onMoveUp: (rowIndex: Int, col: Int) -> Boolean,
    onMoveDown: (rowIndex: Int, col: Int) -> Boolean,
    onPlaySong: (Song) -> Unit,
    onOpenTrackMenu: (Song, String, FocusRequester) -> Unit,
    onOpenPlaylist: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewport = LocalPrismViewport.current
    val compact = viewport.isCompactWidth || viewport.isShortHeight
    val gap = homeShelfGap(viewport)
    val startIndex = rowIndex * columns
    val playlistShelf = shelf.id == HOME_PLAYLISTS

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = if (rowIndex < totalRows - 1) (if (compact) 14.dp else 18.dp) else 0.dp),
        horizontalArrangement = Arrangement.spacedBy(gap),
        verticalAlignment = Alignment.Top,
    ) {
        for (col in 0 until columns) {
            val itemIndex = startIndex + col
            if (itemIndex >= shelf.cardKeys.size) {
                Spacer(Modifier.weight(1f))
                continue
            }
            val key = shelf.cardKeys[itemIndex]
            key(key) {
                val cardFocus = cardRequesters[itemIndex]
                val leftReq = if (col > 0) cardRequesters[itemIndex - 1] else FocusRequester.Cancel
                val rightReq = if (col + 1 < columns && itemIndex + 1 < cardRequesters.size) {
                    cardRequesters[itemIndex + 1]
                } else {
                    FocusRequester.Cancel
                }

                val cardMod = Modifier
                    .weight(1f)
                    .focusRequester(cardFocus)
                    .keepFocusVisible()
                    .focusProperties {
                        left = leftReq
                        right = rightReq
                    }
                    .onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (event.key) {
                            Key.DirectionUp -> onMoveUp(rowIndex, col)
                            Key.DirectionDown -> onMoveDown(rowIndex, col)
                            else -> false
                        }
                    }
                    .onFocusChanged { if (it.isFocused) onCardFocused(key, itemIndex, cardFocus) }

                HomeShelfItemCard(
                    shelf = shelf,
                    playlistShelf = playlistShelf,
                    itemIndex = itemIndex,
                    cardFocus = cardFocus,
                    currentSongKey = currentSongKey,
                    compact = compact,
                    onPlaySong = onPlaySong,
                    onOpenTrackMenu = onOpenTrackMenu,
                    onOpenPlaylist = onOpenPlaylist,
                    modifier = cardMod,
                )
            }
        }
    }
}

@Composable
private fun HomeShelfItemCard(
    shelf: HomeShelf,
    playlistShelf: Boolean,
    itemIndex: Int,
    cardFocus: FocusRequester,
    currentSongKey: String?,
    compact: Boolean,
    onPlaySong: (Song) -> Unit,
    onOpenTrackMenu: (Song, String, FocusRequester) -> Unit,
    onOpenPlaylist: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (playlistShelf) {
        val playlist = shelf.playlists[itemIndex]
        val artworks = remember(playlist.songs) { resolveCollectionArtworks("", playlist.songs) }
        HomeShelfGridCard(
            title = playlist.name,
            subtitle = "${playlist.songs.size} 首",
            compact = compact,
            current = false,
            onClick = { onOpenPlaylist(playlist.id) },
            onLongPress = null,
            modifier = modifier,
        ) {
            val coverShape = RoundedCornerShape(4.dp)
            val c = LocalPrismColors.current
            Box(
                Modifier
                    .fillMaxSize()
                    .clip(coverShape)
                    .background(c.lift),
            ) {
                MusicCollageArtwork(
                    title = playlist.name,
                    artworkUrls = artworks,
                    modifier = Modifier.fillMaxSize(),
                    sampleSize = if (compact) 180 else 280,
                    tileSampleSize = if (compact) 112 else 160,
                )
                Box(Modifier.fillMaxSize().border(1.dp, c.rim, coverShape))
            }
        }
    } else {
        val song = shelf.covers[itemIndex]
        HomeShelfGridCard(
            title = song.title,
            subtitle = song.artist.ifBlank { song.sourceLabel.ifBlank { "未知歌手" } },
            compact = compact,
            current = currentSongKey == song.key,
            onClick = { onPlaySong(song) },
            onLongPress = { onOpenTrackMenu(song, shelf.id, cardFocus) },
            modifier = modifier,
        ) {
            HomeSquareCover(
                title = song.title,
                artwork = song.artwork,
                sampleSize = if (compact) 180 else 280,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/**
 * Room 06.4 shelf card (`.strip64 .card`):
 * - Crisp `4.dp` rounded square cover with `1.dp` `c.rim` border.
 * - Focus highlight outlines the cover directly (`c.focus` warm-white outline, muted anchor border
 *   when the window loses focus) with no background box behind title/artist.
 * - `13.5–14.sp` SemiBold title + `12.sp` muted artist below.
 */
@Composable
internal fun HomeShelfGridCard(
    title: String,
    subtitle: String,
    compact: Boolean,
    current: Boolean,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)?,
    modifier: Modifier = Modifier,
    artwork: @Composable () -> Unit,
) {
    val c = LocalPrismColors.current
    val suppressForTouch = LocalInputModeManager.current.inputMode == InputMode.Touch
    var focused by remember { mutableStateOf(false) }
    val hoverInteraction = remember { MutableInteractionSource() }
    val pressInteraction = remember { MutableInteractionSource() }
    val rawHovered by hoverInteraction.collectIsHoveredAsState()
    val hovered = rememberVisualHoverActive(rawHovered)
    val active = rememberVisualFocusActive(focused)
    val anchored = focused && !LocalWindowInfo.current.isWindowFocused && !active && !suppressForTouch
    val focusRingShape = RoundedCornerShape(6.dp)
    val coverShape = RoundedCornerShape(4.dp)
    val ringModifier = when {
        active -> Modifier.border(CARD_FOCUS_RING_WIDTH, c.focus, focusRingShape)
        anchored -> Modifier.border(CARD_ANCHORED_RING_WIDTH, c.focus.copy(alpha = CARD_ANCHORED_RING_ALPHA), focusRingShape)
        hovered -> Modifier.border(CARD_ANCHORED_RING_WIDTH, c.focus.copy(alpha = CARD_HOVER_RING_ALPHA), focusRingShape)
        else -> Modifier
    }

    Column(
        modifier = modifier
            .hoverable(hoverInteraction)
            .onFocusChanged { focused = it.isFocused }
            .semantics { if (current) stateDescription = "正在播放" }
            .tvClickable(
                onClick = onClick,
                onLongPress = onLongPress,
                role = Role.Button,
                interactionSource = pressInteraction,
                indication = null,
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .cardFocusScale(active)
                .then(ringModifier)
                .padding(3.dp)
                .clip(coverShape)
                .indication(pressInteraction, LocalIndication.current),
        ) {
            artwork()
            if (current) {
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(5.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color.Black.copy(alpha = 0.60f))
                        .padding(horizontal = 4.dp, vertical = 3.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    NowPlayingBars(color = Color.White, height = 9.dp, barWidth = 2.dp)
                }
            }
        }
        Spacer(Modifier.height(if (compact) 5.dp else 6.dp))
        Text(
            text = title,
            color = if (current) c.accent else c.foreground,
            fontFamily = FontFamily.SansSerif,
            fontSize = if (compact) 12.5.sp else 13.5.sp,
            lineHeight = if (compact) 16.sp else 18.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.focusedMarquee(active),
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = subtitle,
            color = c.muted,
            fontFamily = FontFamily.SansSerif,
            fontSize = if (compact) 11.sp else 12.sp,
            lineHeight = if (compact) 14.sp else 15.sp,
            fontWeight = FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Room 06.4 square cover (`.pic`) with `4.dp` radius, single-stage skeleton shimmer while loading,
 * serif monogram ONLY when missing/failed (never 3-stage flash), and `1.dp` inset `c.rim` border.
 */
@Composable
internal fun HomeSquareCover(
    title: String,
    artwork: String,
    modifier: Modifier = Modifier,
    radius: Dp = 4.dp,
    sampleSize: Int? = 280,
    contentScale: ContentScale = ContentScale.Crop,
) {
    val c = LocalPrismColors.current
    val isMono = c.isMonoPalette()
    val shape = RoundedCornerShape(radius)
    val trimmed = artwork.trim()
    val hasArtwork = isValidArtworkUrl(trimmed)
    val source = rememberCoverArtworkSource(trimmed, sampleSize)
    var loaded by remember(trimmed) { mutableStateOf(false) }
    var loadFailed by remember(trimmed) { mutableStateOf(false) }
    val showMonogram = !hasArtwork || loadFailed
    val marqueeSuspended = LocalMarqueeSuspended.current
    val rapidNav = if (loaded || !hasArtwork) false else marqueeSuspended()
    val skeletonAlpha = rememberSkeletonPulse(active = hasArtwork && !loaded && !showMonogram)
    val monoFilter = remember(isMono) {
        if (isMono) ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) else null
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(c.lift),
        contentAlignment = Alignment.Center,
    ) {
        if (!loaded && !showMonogram) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(c.foreground.copy(alpha = skeletonAlpha.value * 0.45f)),
            )
        }
        if (showMonogram) {
            val initial = remember(title) { artworkMonogramInitial(title) }
            Text(
                text = initial,
                color = c.muted,
                fontFamily = FontFamily.SansSerif,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        } else if (!rapidNav || loaded) {
            AsyncImage(
                model = coverRequest(
                    url = source.url,
                    sampleSize = sampleSize,
                    placeholderCacheKey = source.placeholderCacheKey,
                    cacheKeyBase = source.cacheIdentityUrl,
                ),
                contentDescription = "${title}封面",
                contentScale = contentScale,
                colorFilter = monoFilter,
                modifier = Modifier.fillMaxSize(),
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
        Box(Modifier.fillMaxSize().border(1.dp, c.rim, shape))
    }
}

/**
 * Acoustic aurora wave artwork swatch used for the Room 06.4 Aurora Radio route badge (`.radioMark`).
 */
@Composable
internal fun RadioWaveSwatch(
    modifier: Modifier = Modifier,
    radius: Dp = 6.dp,
) {
    val c = LocalPrismColors.current
    val isMono = c.isMonoPalette()
    val lite = LocalAuraVisualTier.current == AuraVisualTier.Lite
    val shape = RoundedCornerShape(radius)

    val colors = remember(c.isLight, isMono, c.accent, c.glow) {
        when {
            isMono -> listOf(Color(0xFF1F2024), Color(0xFF47484F), Color(0xFF1A1B1E))
            c.isLight -> listOf(Color(0xFF6B3520), Color(0xFFC27341), Color(0xFF3A241C))
            else -> listOf(Color(0xFF281A16), Color(0xFF8C5335), Color(0xFF1D1821))
        }
    }
    val waveTint = if (isMono) Color(0xFFE6E6E8) else Color(0xFFFFE1BA)

    Box(
        modifier
            .clip(shape)
            .border(1.dp, c.rim, shape),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(
                brush = Brush.linearGradient(
                    colors = colors,
                    start = Offset(0f, size.height),
                    end = Offset(size.width, 0f),
                ),
            )
            if (!lite) {
                drawCircle(
                    brush = Brush.radialGradient(
                        0f to waveTint.copy(alpha = 0.28f),
                        1f to Color.Transparent,
                        center = Offset(size.width * 0.68f, size.height * 0.36f),
                        radius = size.maxDimension * 0.65f,
                    ),
                    radius = size.maxDimension * 0.65f,
                    center = Offset(size.width * 0.68f, size.height * 0.36f),
                )
            }
            val strokes = listOf(
                Triple(0.36f, 0.22f, 0.28f),
                Triple(0.52f, 0.30f, 0.62f),
                Triple(0.68f, 0.18f, 0.30f),
            )
            val stepPx = (size.width / 24f).coerceAtLeast(2f)
            strokes.forEachIndexed { idx, (baseYFrac, ampFrac, alpha) ->
                val path = Path()
                val baseY = size.height * baseYFrac
                val amp = size.height * ampFrac
                val phase = idx * 1.15f
                var x = 0f
                var first = true
                while (x <= size.width + stepPx) {
                    val t = (x / size.width.coerceAtLeast(1f)).coerceIn(0f, 1f)
                    val env = sin(t * PI).toFloat()
                    val y = baseY + sin(t * PI * 2.2 + phase).toFloat() * amp * env
                    if (first) {
                        path.moveTo(x, y)
                        first = false
                    } else {
                        path.lineTo(x, y)
                    }
                    x += stepPx
                }
                drawPath(
                    path = path,
                    color = waveTint.copy(alpha = alpha),
                    style = Stroke(width = if (idx == 1) 1.6.dp.toPx() else 1.1.dp.toPx(), cap = StrokeCap.Round),
                )
            }
        }
    }
}
