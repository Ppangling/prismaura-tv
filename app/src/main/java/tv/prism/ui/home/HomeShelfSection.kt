package tv.prism.ui.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.library.MusicPlaylist
import tv.prism.library.Song
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.widgets.CoverArt
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalListScrolling
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.MusicCollageArtwork
import tv.prism.ui.widgets.NowPlayingBars
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismLink
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.focusedMarquee
import tv.prism.ui.widgets.rememberVisualFocusActive
import tv.prism.ui.widgets.resolveCollectionArtworks
import tv.prism.ui.widgets.tvClickable
import tv.prism.ui.widgets.uniqueComposeKeys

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
 * Room-04 compact borderless shelf switcher row (`近四周常听 / 我的收藏 / 最近播放 / 我的歌单` + right-side action).
 * Ensures high contrast on all 3 themes (Gold, Porcelain, Mono) using `c.foreground` + `c.accent`
 * without ever hardcoding white text.
 */
@Composable
internal fun HomeShelfSwitcherRow(
    shelves: List<HomeShelf>,
    selectedShelfId: String,
    tabRequesters: Map<String, FocusRequester>,
    actionFocus: FocusRequester,
    actionLabel: String,
    actionIcon: String?,
    actionTrailingIcon: String?,
    onSelectShelf: (String) -> Unit,
    onAction: () -> Unit,
    onUp: () -> Boolean,
    onDownFromTab: () -> Boolean,
    onDownFromAction: () -> Boolean,
    onFocusCaptured: (FocusRequester) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewport = LocalPrismViewport.current
    val isShort = viewport.isShortHeight
    val isPhone = viewport.isCompactWidth
    val showAction = actionLabel.isNotBlank()
    val scrollState = rememberScrollState()

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(scrollState),
            horizontalArrangement = Arrangement.spacedBy(if (isShort || isPhone) 6.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            shelves.forEachIndexed { idx, shelf ->
                val requester = tabRequesters[shelf.id] ?: FocusRequester.Default
                val isSelected = shelf.id == selectedShelfId
                ShelfSwitcherTab(
                    label = shelf.title,
                    selected = isSelected,
                    compact = isShort || isPhone,
                    onClick = { onSelectShelf(shelf.id) },
                    modifier = Modifier
                        .focusRequester(requester)
                        .onFocusChanged { if (it.isFocused) onFocusCaptured(requester) }
                        .focusProperties {
                            left = if (idx > 0) tabRequesters[shelves[idx - 1].id] ?: FocusRequester.Cancel
                                else FocusRequester.Cancel
                            right = when {
                                idx + 1 < shelves.size -> tabRequesters[shelves[idx + 1].id] ?: FocusRequester.Cancel
                                showAction -> actionFocus
                                else -> FocusRequester.Cancel
                            }
                        }
                        .onPreviewKeyEvent { event ->
                            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (event.key) {
                                Key.DirectionUp -> onUp()
                                Key.DirectionDown -> onDownFromTab()
                                else -> false
                            }
                        },
                )
            }
        }

        if (showAction) {
            Spacer(Modifier.width(8.dp))
            val lastTabRequester = shelves.lastOrNull()?.let { tabRequesters[it.id] }
            ShelfHeaderAction(
                label = actionLabel,
                leadingIcon = actionIcon,
                trailingIcon = actionTrailingIcon,
                compact = isShort || isPhone,
                onClick = onAction,
                modifier = Modifier
                    .focusRequester(actionFocus)
                    .onFocusChanged { if (it.isFocused) onFocusCaptured(actionFocus) }
                    .focusProperties {
                        if (lastTabRequester != null) left = lastTabRequester
                        right = FocusRequester.Cancel
                    }
                    .onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (event.key) {
                            Key.DirectionUp -> onUp()
                            Key.DirectionDown -> onDownFromAction()
                            else -> false
                        }
                    },
            )
        }
    }
}

@Composable
private fun ShelfSwitcherTab(
    label: String,
    selected: Boolean,
    compact: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    var rawFocused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(rawFocused)
    val shape = RoundedCornerShape(8.dp)

    val labelColor = when {
        selected -> c.foreground
        visualFocused -> c.foreground
        else -> c.muted
    }

    Column(
        modifier = modifier
            .onFocusChanged { rawFocused = it.isFocused }
            .auraFocus(shape = shape, scale = 1f)
            .clip(shape)
            .background(if (visualFocused && !selected) c.lift else Color.Transparent)
            .semantics { this.selected = selected }
            .tvClickable(onClick = onClick, role = Role.Button)
            .padding(
                horizontal = if (compact) 6.dp else 8.dp,
                vertical = if (compact) 3.dp else 4.dp,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = label,
            color = labelColor,
            fontSize = if (compact) 13.5.sp else 15.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(if (compact) 2.dp else 3.dp))
        Box(
            Modifier
                .width(if (compact) 14.dp else 18.dp)
                .height(2.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(if (selected) c.accent else Color.Transparent),
        )
    }
}

@Composable
private fun ShelfHeaderAction(
    label: String,
    leadingIcon: String?,
    trailingIcon: String?,
    compact: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    if (leadingIcon == null) {
        PrismLink(
            label = label,
            onClick = onClick,
            modifier = modifier,
            trailingIcon = trailingIcon,
        )
        return
    }
    var rawFocused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(rawFocused)
    val shape = RoundedCornerShape(8.dp)
    val ink = if (visualFocused) c.foreground else c.muted

    Row(
        modifier = modifier
            .heightIn(min = if (compact) 28.dp else 32.dp)
            .onFocusChanged { rawFocused = it.isFocused }
            .auraFocus(shape = shape, scale = 1f)
            .clip(shape)
            .background(if (visualFocused) c.lift else Color.Transparent)
            .tvClickable(onClick = onClick, role = Role.Button)
            .padding(horizontal = if (compact) 7.dp else 9.dp, vertical = if (compact) 3.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Glyph(leadingIcon, Modifier.size(if (compact) 12.dp else 13.dp), if (visualFocused) c.accent else ink)
        Text(
            text = label,
            color = ink,
            fontSize = if (compact) 12.5.sp else 13.5.sp,
            fontWeight = if (visualFocused) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
        )
        if (trailingIcon != null) {
            Glyph(trailingIcon, Modifier.size(11.dp), ink)
        }
    }
}

/**
 * Room-04 horizontal cover card shelf (`home4.png` / `disc4.png` / `phonestage.png`).
 * Borderless rounded square artwork + crisp 2-line title/subtitle, preserving 2D shelf focus reveal.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HomeShelfCoverRow(
    shelf: HomeShelf,
    cardRequesters: List<FocusRequester>,
    rowState: LazyListState,
    defaultReveal: BringIntoViewSpec,
    listScrolling: () -> Boolean,
    currentSongKey: String?,
    hasQueue: Boolean,
    miniFocus: FocusRequester,
    onRowHasFocus: (Boolean) -> Unit,
    onCardFocused: (String, Int, FocusRequester) -> Unit,
    onCardUp: (String, Int) -> Boolean,
    onPlaySong: (Song) -> Unit,
    onOpenTrackMenu: (Song, String, FocusRequester) -> Unit,
    onOpenPlaylist: (String) -> Unit,
) {
    val viewport = LocalPrismViewport.current
    val isShort = viewport.isShortHeight
    val isPhone = viewport.isCompactWidth
    val cardWidth: Dp = when {
        isShort -> 104.dp
        isPhone -> 112.dp
        viewport.isExpandedWidth -> 122.dp
        else -> 116.dp
    }
    val playlistShelf = shelf.id == HOME_PLAYLISTS
    val shelfCardKeys = uniqueComposeKeys(shelf.cardKeys) { it }

    CompositionLocalProvider(
        LocalBringIntoViewSpec provides defaultReveal,
        LocalListScrolling provides listScrolling,
    ) {
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { onRowHasFocus(it.hasFocus) }
                .focusRestorer()
                .focusGroup(),
            state = rowState,
            horizontalArrangement = Arrangement.spacedBy(if (isShort) 8.dp else 10.dp),
            contentPadding = PaddingValues(
                horizontal = 4.dp,
                vertical = if (isShort) 4.dp else 8.dp,
            ),
        ) {
            itemsIndexed(shelf.cardKeys, key = { index, _ -> shelfCardKeys[index] }) { index, key ->
                val cardFocus = cardRequesters[index]
                val cardModifier = Modifier
                    .focusRequester(cardFocus)
                    .focusProperties {
                        if (hasQueue) down = miniFocus
                    }
                    .onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp) {
                            onCardUp(key, index)
                        } else {
                            false
                        }
                    }
                    .onFocusChanged {
                        if (it.isFocused) onCardFocused(key, index, cardFocus)
                    }

                if (playlistShelf) {
                    val playlist = shelf.playlists[index]
                    val artworks = remember(playlist.songs) { resolveCollectionArtworks("", playlist.songs) }
                    HomeShelfCoverTile(
                        title = playlist.name,
                        subtitle = "${playlist.songs.size} 首",
                        cardWidth = cardWidth,
                        compact = isShort,
                        current = false,
                        onClick = { onOpenPlaylist(playlist.id) },
                        onLongPress = null,
                        modifier = cardModifier,
                    ) {
                        MusicCollageArtwork(
                            title = playlist.name,
                            artworkUrls = artworks,
                            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(8.dp)),
                            sampleSize = 280,
                        )
                    }
                } else {
                    val song = shelf.covers[index]
                    val isCurrent = currentSongKey == song.key
                    HomeShelfCoverTile(
                        title = song.title,
                        subtitle = song.artist.ifBlank { song.sourceLabel.ifBlank { "未知歌手" } },
                        cardWidth = cardWidth,
                        compact = isShort,
                        current = isCurrent,
                        onClick = { onPlaySong(song) },
                        onLongPress = { onOpenTrackMenu(song, shelf.id, cardFocus) },
                        modifier = cardModifier,
                    ) {
                        Box(Modifier.fillMaxSize()) {
                            CoverArt(song, Modifier.fillMaxSize(), radius = 8.dp, sampleSize = 280)
                            if (isCurrent) {
                                Box(
                                    Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(6.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Color.Black.copy(alpha = 0.56f))
                                        .padding(horizontal = 5.dp, vertical = 4.dp),
                                ) {
                                    NowPlayingBars(
                                        color = Color.White,
                                        height = 10.dp,
                                        barWidth = 2.dp,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Borderless Room-04 album/playlist tile: crisp rounded square artwork + 2-line caption.
 * Zero resting border or background box; focus reveals a clean ring and soft tint wash.
 */
@Composable
private fun HomeShelfCoverTile(
    title: String,
    subtitle: String,
    cardWidth: Dp,
    compact: Boolean,
    current: Boolean,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)?,
    modifier: Modifier = Modifier,
    artwork: @Composable () -> Unit,
) {
    val c = LocalPrismColors.current
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    var rawFocused by remember { mutableStateOf(false) }
    val activeFocused = rememberVisualFocusActive(rawFocused)
    val anchoredFocused = rawFocused && !windowFocused && !activeFocused
    val tileShape = RoundedCornerShape(10.dp)

    Column(
        modifier = modifier
            .width(cardWidth)
            .onFocusChanged { rawFocused = it.isFocused }
            .auraFocus(tileShape, scale = 1.02f)
            .clip(tileShape)
            .background(
                when {
                    activeFocused -> c.accent.copy(alpha = if (c.isLight) 0.10f else 0.11f)
                    anchoredFocused -> c.accent.copy(alpha = 0.03f)
                    else -> Color.Transparent
                },
            )
            .semantics { if (current) stateDescription = "正在播放" }
            .tvClickable(onClick = onClick, onLongPress = onLongPress, role = Role.Button)
            .padding(4.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
        ) {
            artwork()
        }
        Spacer(Modifier.height(if (compact) 5.dp else 7.dp))
        Text(
            text = title,
            color = if (current) c.accent else c.foreground,
            fontSize = if (compact) 12.5.sp else 13.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.focusedMarquee(activeFocused),
        )
        Spacer(Modifier.height(1.dp))
        Text(
            text = subtitle,
            color = c.muted,
            fontSize = if (compact) 11.sp else 11.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Clean editorial fallback when the user has active sources but no songs/playlists in the shelf yet.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HomeEmptyShelfGuidance(
    discoverAnchor: FocusAnchor,
    manageShelvesFocus: FocusRequester,
    upTarget: () -> FocusRequester?,
    onDiscover: () -> Unit,
    onManageShelves: () -> Unit,
    onFocusCaptured: (FocusRequester) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val compact = viewport.isCompactWidth || viewport.isShortHeight

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = if (compact) 6.dp else 10.dp),
        verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 10.dp),
    ) {
        Text(
            text = "把喜欢的音乐留在首页，随时接着听",
            color = c.muted,
            fontSize = if (compact) 12.5.sp else 13.5.sp,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PrismAction(
                label = "去发现挑选音乐",
                onClick = onDiscover,
                modifier = Modifier
                    .focusAnchor(discoverAnchor)
                    .focusProperties {
                        upTarget()?.let { up = it }
                        left = FocusRequester.Cancel
                        right = manageShelvesFocus
                    }
                    .onFocusChanged { if (it.hasFocus) onFocusCaptured(discoverAnchor.requester) },
                primary = true,
                compact = compact,
            )
            PrismAction(
                label = "管理首页内容",
                onClick = onManageShelves,
                modifier = Modifier
                    .focusRequester(manageShelvesFocus)
                    .focusProperties {
                        upTarget()?.let { up = it }
                        left = discoverAnchor.requester
                        right = FocusRequester.Cancel
                    }
                    .onFocusChanged { if (it.hasFocus) onFocusCaptured(manageShelvesFocus) },
                compact = compact,
            )
        }
    }
}
