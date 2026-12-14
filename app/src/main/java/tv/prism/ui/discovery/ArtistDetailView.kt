package tv.prism.ui.discovery

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import tv.prism.LoadingStatus
import tv.prism.MainActivity
import tv.prism.TrackMenuTarget
import tv.prism.library.Song
import tv.prism.sources.Plugin
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.PrismOverlayState
import tv.prism.ui.PrismShellFocusState
import tv.prism.ui.qualityTagOf
import tv.prism.ui.widgets.ArtistMonogramBackdrop
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalMiniPlayerClearance
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.MusicArtwork
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismLink
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.focusedMarquee
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberVisualFocusActive
import tv.prism.ui.widgets.rememberVisualHoverActive
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.resolveRoom04Tone
import tv.prism.ui.widgets.tvClickable
import tv.prism.ui.widgets.viewportScrollFade

private const val INITIAL_ALBUM_DISPLAY_LIMIT = 3

/**
 * Room-04 editorial Artist Detail view (aligns with `artist.png`, `na.png`, `padartist.png`, `phoneartist.png`):
 * - Wide/TV/Tablet/Car: 46% / 54% two-column split with [ArtistMonogramBackdrop] feathered into background on the left,
 *   independent scrolling 3-column Albums grid + borderless Hot Songs list on the right.
 * - Portrait phone: single vertical scroll with full-bleed top portrait stage, 3-column Albums grid, and Hot Songs.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun MainActivity.ArtistDetailView(
    item: JSONObject,
    plugin: Plugin?,
    sourceName: String,
    artwork: String,
    meta: String,
    saved: Boolean,
    songs: List<Song>,
    albums: List<JSONObject>,
    songKeys: List<String>,
    albumKeys: List<String>,
    favoriteKeys: Set<String>,
    mvCapableIds: Set<String>,
    navTabFocus: FocusRequester,
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    pageScope: CoroutineScope,
    showBrowseMore: Boolean,
    browseMoreFocused: Boolean,
    onBrowseMoreFocusChanged: (Boolean) -> Unit,
    onRequestLoadMoreSongs: () -> Unit,
    onFocusLastSong: () -> Unit,
    onResetDiscoveryRoot: () -> Unit,
    onShowSubjectMenu: (Plugin, String, JSONObject, FocusRequester) -> Unit,
    modifier: Modifier = Modifier,
    description: String = "",
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val isTv = LocalDeviceProfile.current.isTv
    val stacked = viewport.isCompactBody || viewport.isPortrait
    val short = viewport.isShortHeight
    val compactActions = stacked || short || viewport.windowWidth < 720.dp
    val showDuration = !viewport.isCompactBody && songs.any { it.durationSeconds > 0 }
    val bottomPad = maxOf(22.dp, LocalMiniPlayerClearance.current)
    val artistTone = remember(browseTitle, c) { resolveRoom04Tone(browseTitle, c) }
    val firstRightContentFocus = remember(browseGeneration, browsePluginId) { FocusRequester() }
    val moreActionFocus = remember(browseGeneration, browsePluginId) { FocusRequester() }
    val bioFocus = remember(browseGeneration, browsePluginId) { FocusRequester() }
    var bioOverflows by remember(browseGeneration, browsePluginId, description, short, stacked) {
        mutableStateOf(false)
    }
    val hasBio = description.isNotBlank()
    val bioFocusable = hasBio && (short || bioOverflows)
    val fromPlayer = browseStack.any { it.playerOpen }

    var albumDisplayLimit by remember(browseGeneration, browsePluginId) {
        mutableIntStateOf(INITIAL_ALBUM_DISPLAY_LIMIT)
    }
    // Ensure returning to a deeper album card always keeps it mounted.
    val returningAlbumIndex = remember(pendingReturnFocus, albums) {
        if (pendingReturnFocus.startsWith("album:")) {
            val id = pendingReturnFocus.substringAfterLast(':')
            albums.indexOfFirst { it.optString("id") == id }
        } else {
            -1
        }
    }
    if (returningAlbumIndex >= albumDisplayLimit) {
        albumDisplayLimit = ((returningAlbumIndex / 3) + 1) * 3
    }
    val visibleAlbums = remember(albums, albumDisplayLimit) {
        albums.take(albumDisplayLimit.coerceAtLeast(INITIAL_ALBUM_DISPLAY_LIMIT))
    }
    val hasMoreAlbumsToShow = albums.size > visibleAlbums.size || browseAlbumMore

    // When albums load asynchronously after songs, keep the top albums row visible if the user hasn't scrolled down.
    androidx.compose.runtime.LaunchedEffect(browseGeneration, albums.isNotEmpty()) {
        if (albums.isNotEmpty() && pendingReturnFocus.isBlank() &&
            shellFocus.browseSongListState.firstVisibleItemIndex <= 1 &&
            shellFocus.browseSongListState.firstVisibleItemScrollOffset == 0
        ) {
            shellFocus.browseSongListState.scrollToItem(0)
        }
    }

    val moveFocusToRightPane: () -> Boolean = {
        val albumTarget = visibleAlbums.firstOrNull()?.let { firstAlbum ->
            val key = albumKeys.firstOrNull() ?: "album:$browsePluginId:${firstAlbum.optString("id")}"
            shellFocus.detailFocus(key)
        }
        val songTarget = songKeys.firstOrNull()?.let { shellFocus.trackFocus(it) }
        val target = albumTarget ?: songTarget
        if (target != null && runCatching { target.requestFocus() }.getOrDefault(false)) {
            true
        } else {
            runCatching { firstRightContentFocus.requestFocus() }.getOrDefault(false)
        }
    }

    val moveFocusToLeftActions: () -> Boolean = {
        shellFocus.detailHeaderFocus.requestIfAttached()
    }

    val openPlayerNow: () -> Unit = {
        overlays.playerOrigin = page to shellFocus.detailHeaderFocus.requester
        playerOpen = true
    }

    val artistActions: @Composable (Boolean) -> Unit = { isTwoColumn ->
        val actionUpTarget = if (isTwoColumn && bioFocusable) bioFocus else navTabFocus
        val actionEdge = Modifier
            .focusProperties {
                up = actionUpTarget
                canFocus = !browseLoading
            }
        val primaryEdge = actionEdge
            .onFocusChanged { shellFocus.detailHeaderFocused = it.isFocused }
            .focusAnchor(shellFocus.detailHeaderFocus)
        val rightEdgeToContent = if (isTwoColumn) {
            Modifier.onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionRight) {
                    moveFocusToRightPane()
                } else {
                    false
                }
            }
        } else {
            Modifier
        }

        val hasPlayAll = songs.isNotEmpty()
        val hasMoreButton = plugin != null || fromPlayer
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(if (compactActions) 8.dp else 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (hasPlayAll) {
                DetailPrimaryPlayButton(
                    label = "播放全部",
                    onClick = { playCollection(songs.toList()) },
                    modifier = primaryEdge,
                    compact = compactActions,
                )
                DetailCircleIconAction(
                    icon = "shuffle",
                    description = "随机播放",
                    onClick = { playCollection(songs.toList(), shuffle = true) },
                    modifier = actionEdge,
                    compact = compactActions,
                )
            }
            DetailCircleIconAction(
                icon = if (saved) "heartFilled" else "heart",
                description = if (saved) "取消收藏歌手" else "收藏歌手",
                onClick = { toggleSubject(browsePluginId, browseKind, item, sourceName) },
                modifier = (if (!hasPlayAll && !browseLoading) primaryEdge else actionEdge)
                    .then(if (!hasMoreButton) rightEdgeToContent else Modifier),
                active = saved,
                compact = compactActions,
            )
            if (fromPlayer) {
                DetailCircleIconAction(
                    icon = "compass",
                    description = "发现主页",
                    onClick = onResetDiscoveryRoot,
                    modifier = actionEdge.then(if (plugin == null) rightEdgeToContent else Modifier),
                    compact = compactActions,
                )
            }
            if (plugin != null) {
                DetailCircleIconAction(
                    icon = "more",
                    description = "更多操作",
                    onClick = { onShowSubjectMenu(plugin, "artist", item, moreActionFocus) },
                    modifier = actionEdge.focusRequester(moreActionFocus).then(rightEdgeToContent),
                    compact = compactActions,
                )
            }
        }
    }

    val appendRightSections: LazyListScope.(Boolean) -> Unit = { twoColumn ->
        val leftToHeroModifier = if (twoColumn) {
            Modifier.onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionLeft) {
                    moveFocusToLeftActions()
                } else {
                    false
                }
            }
        } else {
            Modifier
        }

        // Section 1: Albums 3-column grid
        if (albums.isNotEmpty() || browseAlbumStatus.isNotBlank()) {
            item(key = "artist-albums-header") {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(
                            top = if (twoColumn) 0.dp else 12.dp,
                            bottom = if (twoColumn) 6.dp else 8.dp,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "专辑",
                        color = c.foreground,
                        fontSize = if (short) 18.sp else 20.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (albums.isNotEmpty()) {
                        Text(
                            text = if (browseAlbumMore) "  ${albums.size}+" else "  ${albums.size}",
                            color = c.muted,
                            fontSize = 12.5.sp,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    if (hasMoreAlbumsToShow) {
                        PrismLink(
                            label = if (browseAlbumLoading) "加载中…" else "更多",
                            onClick = {
                                if (albums.size > visibleAlbums.size) {
                                    albumDisplayLimit += 6
                                } else if (browseAlbumMore && !browseAlbumLoading) {
                                    albumDisplayLimit += 6
                                    loadBrowseAlbums(append = true)
                                }
                            },
                            modifier = Modifier.keepFocusVisible(),
                            trailingIcon = if (browseAlbumLoading) null else "chevR",
                        )
                    }
                }
            }
            if (visibleAlbums.isEmpty()) {
                item(key = "artist-albums-status") {
                    LoadingStatus(browseAlbumStatus, 13)
                }
            } else {
                val albumRows = visibleAlbums.chunked(3)
                itemsIndexed(
                    albumRows,
                    key = { rowIdx, chunk -> "artist-album-row:$rowIdx:${chunk.first().optString("id")}" },
                ) { rowIdx, chunk ->
                    val isLastAlbumRow = rowIdx == albumRows.lastIndex
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(
                                start = if (twoColumn) 6.dp else 0.dp,
                                end = if (twoColumn) 6.dp else 0.dp,
                                bottom = when {
                                    isLastAlbumRow -> if (short) 4.dp else 6.dp
                                    short -> 10.dp
                                    else -> 12.dp
                                },
                            ),
                        horizontalArrangement = Arrangement.spacedBy(if (stacked) 10.dp else 22.dp),
                    ) {
                        chunk.forEachIndexed { colIdx, album ->
                            val globalIdx = rowIdx * 3 + colIdx
                            val albumId = album.optString("id")
                            val albumKey = albumKeys.getOrNull(globalIdx) ?: "album:$browsePluginId:$albumId"
                            val cardFocus = shellFocus.detailFocus(albumKey)
                            if (albumId.isNotBlank()) {
                                shellFocus.detailCardFocus["album:$browsePluginId:$albumId"] = cardFocus
                            }
                            ArtistAlbumGridTile(
                                album = album,
                                modifier = Modifier
                                    .weight(1f)
                                    .focusRequester(cardFocus)
                                    .then(if (globalIdx == 0) Modifier.focusRequester(firstRightContentFocus) else Modifier)
                                    .then(if (colIdx == 0) leftToHeroModifier else Modifier)
                                    .focusProperties {
                                        if (colIdx == chunk.lastIndex) right = FocusRequester.Cancel
                                    },
                                compact = stacked || short,
                                onLongPress = {
                                    plugin?.let { onShowSubjectMenu(it, "album", album, cardFocus) }
                                },
                                onClick = {
                                    plugin?.let { openBrowse(it, album, "album", originFocus = albumKey) }
                                },
                            )
                        }
                        repeat(3 - chunk.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
                if (browseAlbumStatus.isNotBlank()) {
                    item(key = "artist-albums-foot-status") {
                        Text(
                            browseAlbumStatus,
                            color = c.muted,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                    }
                }
            }
        }

        // Section 2: Hot Songs
        item(key = "artist-songs-header") {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = if (albums.isNotEmpty()) 4.dp else 2.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "热门歌曲",
                    color = c.foreground,
                    fontSize = if (short) 18.sp else 20.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (songs.isNotEmpty()) {
                    Text(
                        text = "  ${songs.size} 首",
                        color = c.muted,
                        fontSize = 12.5.sp,
                    )
                }
            }
        }

        if (songs.isEmpty() && browseStatus.isNotBlank()) {
            item(key = "artist-songs-status") {
                LoadingStatus(browseStatus, 13)
            }
        }

        itemsIndexed(
            songs,
            key = { index, song -> songKeys.getOrNull(index) ?: "${song.key}#$index" },
        ) { index, song ->
            val rowKey = songKeys.getOrNull(index) ?: "${song.key}#$index"
            val rowFocus = shellFocus.trackFocus(rowKey)
            shellFocus.detailCardFocus["song:$rowKey"] = rowFocus
            DetailEditorialTrackRow(
                song = song,
                index = index,
                onClick = { playSingle(song) },
                modifier = Modifier
                    .focusRequester(rowFocus)
                    .then(if (index == 0 && visibleAlbums.isEmpty()) Modifier.focusRequester(firstRightContentFocus) else Modifier)
                    .then(leftToHeroModifier),
                current = queue.getOrNull(queueIndex)?.key == song.key,
                showCover = true,
                showArtist = false,
                showDuration = showDuration,
                showDivider = index < songs.lastIndex,
                favorite = song.key in favoriteKeys,
                qualityTag = qualityTagOf(song),
                showMv = song.pluginId in mvCapableIds,
                onFocus = {
                    shellFocus.detailFocusMemory.value = rowFocus to index
                    if (index == songs.lastIndex && browseMore && !browseLoading) loadBrowse(true)
                },
                onMore = { overlays.trackMenu = TrackMenuTarget(song, originFocus = "song:$rowKey") },
            )
        }

        if (browseLoading && songs.isNotEmpty()) {
            item(key = "artist-songs-loading-more") {
                Text(
                    "正在加载更多…",
                    color = c.muted,
                    fontSize = 11.5.sp,
                    modifier = Modifier.padding(top = 10.dp, start = 8.dp),
                )
            }
        }
        if (showBrowseMore) {
            item(key = "artist-browse-more") {
                Box(
                    Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    PrismAction(
                        label = if (browseLoading) "正在加载…" else if (browseMore) "更多歌曲" else "已加载全部",
                        onClick = onRequestLoadMoreSongs,
                        modifier = Modifier
                            .keepFocusVisible()
                            .then(leftToHeroModifier)
                            .alpha(if (browseMore && !browseLoading) 1f else 0.6f)
                            .onFocusChanged { onBrowseMoreFocusChanged(it.isFocused) }
                            .onPreviewKeyEvent { event ->
                                if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp && songs.isNotEmpty()) {
                                    onFocusLastSong()
                                    true
                                } else {
                                    false
                                }
                            }
                            .focusProperties { down = shellFocus.miniFocus },
                        trailingIcon = if (browseMore && !browseLoading) "chev" else null,
                        compact = compactActions,
                    )
                }
            }
        }
    }

    val edgeReveal = rememberEdgeBringIntoViewSpec(12.dp)
    Box(modifier.fillMaxSize()) {
        if (browseLoading && songs.isEmpty()) {
            Box(
                Modifier
                    .size(0.dp)
                    .focusAnchor(shellFocus.detailLoadingFocus)
                    .focusProperties { up = navTabFocus }
                    .focusable(),
            )
        }

        if (stacked) {
            // Phone portrait / compact single-column vertical flow
            CompositionLocalProvider(
                LocalBringIntoViewSpec provides edgeReveal,
                LocalFocusRevealInScroll provides true,
            ) {
                LazyColumn(
                    state = shellFocus.browseSongListState,
                    modifier = Modifier
                        .fillMaxSize()
                        .viewportScrollFade(shellFocus.browseSongListState),
                    contentPadding = PaddingValues(bottom = bottomPad),
                ) {
                    item(key = "artist-hero-stacked") {
                        Column(Modifier.fillMaxWidth()) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(if (short) 220.dp else 306.dp)
                                    .clip(RoundedCornerShape(bottomStart = 18.dp, bottomEnd = 18.dp)),
                            ) {
                                ArtistMonogramBackdrop(
                                    artistName = browseTitle,
                                    artwork = artwork,
                                    accentColor = artistTone,
                                    modifier = Modifier.matchParentSize(),
                                )
                                DetailFloatingTopBar(
                                    onBack = ::leaveBrowse,
                                    showNowPlaying = queue.isNotEmpty(),
                                    onOpenPlayer = openPlayerNow,
                                    modifier = Modifier
                                        .align(Alignment.TopCenter)
                                        .padding(horizontal = 4.dp, vertical = 4.dp),
                                    overDarkBackdrop = true,
                                    upFocus = navTabFocus,
                                )
                                Column(
                                    Modifier
                                        .align(Alignment.BottomStart)
                                        .fillMaxWidth()
                                        .padding(horizontal = 8.dp, vertical = 14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    if (meta.isNotBlank()) {
                                        Text(
                                            text = meta,
                                            color = c.foreground.copy(alpha = 0.88f),
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Text(
                                        text = browseTitle,
                                        color = c.foreground,
                                        fontSize = if (short) 28.sp else 34.sp,
                                        lineHeight = if (short) 34.sp else 40.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    artistActions(false)
                                }
                            }
                            if (hasBio) {
                                SubjectBioSection(
                                    title = browseTitle,
                                    kindLabel = "歌手",
                                    description = description,
                                    bioFocus = bioFocus,
                                    short = short,
                                    stacked = true,
                                    modifier = Modifier.padding(
                                        start = 4.dp,
                                        end = 4.dp,
                                        top = if (short) 8.dp else 10.dp,
                                    ),
                                    focusModifier = Modifier.focusProperties {
                                        up = if (shellFocus.detailHeaderFocus.attached) {
                                            shellFocus.detailHeaderFocus.requester
                                        } else {
                                            navTabFocus
                                        }
                                        canFocus = !browseLoading
                                    },
                                    enabled = !browseLoading,
                                    onOverflowChanged = { bioOverflows = it },
                                    fallbackFocus = { shellFocus.detailHeaderFocus.requester },
                                )
                            }
                        }
                    }
                    appendRightSections(false)
                }
            }
        } else {
            // Wide / TV / Tablet / Car 46% / 54% editorial two-column split
            Row(
                Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(if (short) 18.dp else 28.dp),
            ) {
                Box(
                    Modifier
                        .weight(0.46f)
                        .fillMaxHeight(),
                ) {
                    ArtistMonogramBackdrop(
                        artistName = browseTitle,
                        artwork = artwork,
                        accentColor = artistTone,
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (!isTv) {
                        DetailFloatingTopBar(
                            onBack = ::leaveBrowse,
                            showNowPlaying = false,
                            onOpenPlayer = openPlayerNow,
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(top = 2.dp),
                            overDarkBackdrop = true,
                            upFocus = navTabFocus,
                        )
                    }
                    Column(
                        Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .padding(
                                start = 4.dp,
                                end = 12.dp,
                                bottom = if (short) 10.dp else 24.dp,
                            )
                            .focusGroup(),
                        verticalArrangement = Arrangement.spacedBy(if (short) 6.dp else 10.dp),
                    ) {
                        if (meta.isNotBlank()) {
                            Text(
                                text = meta,
                                color = c.foreground.copy(alpha = 0.88f),
                                fontSize = if (short) 11.5.sp else 12.5.sp,
                                letterSpacing = 0.4.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = browseTitle,
                            color = c.foreground,
                            fontSize = when {
                                short -> 28.sp
                                viewport.windowWidth < 760.dp -> 32.sp
                                else -> 42.sp
                            },
                            lineHeight = when {
                                short -> 33.sp
                                viewport.windowWidth < 760.dp -> 38.sp
                                else -> 48.sp
                            },
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (hasBio) {
                            SubjectBioSection(
                                title = browseTitle,
                                kindLabel = "歌手",
                                description = description,
                                bioFocus = bioFocus,
                                short = short,
                                stacked = false,
                                focusModifier = Modifier
                                    .onPreviewKeyEvent { event ->
                                        if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionRight) {
                                            moveFocusToRightPane()
                                        } else {
                                            false
                                        }
                                    }
                                    .focusProperties {
                                        up = navTabFocus
                                        left = FocusRequester.Cancel
                                        if (shellFocus.detailHeaderFocus.attached) {
                                            down = shellFocus.detailHeaderFocus.requester
                                        }
                                        canFocus = !browseLoading
                                    },
                                enabled = !browseLoading,
                                onOverflowChanged = { bioOverflows = it },
                                fallbackFocus = { shellFocus.detailHeaderFocus.requester },
                            )
                        }
                        Spacer(Modifier.height(if (short) 4.dp else 6.dp))
                        artistActions(true)
                    }
                }

                CompositionLocalProvider(
                    LocalBringIntoViewSpec provides edgeReveal,
                    LocalFocusRevealInScroll provides true,
                ) {
                    LazyColumn(
                        state = shellFocus.browseSongListState,
                        modifier = Modifier
                            .weight(0.54f)
                            .fillMaxHeight()
                            .viewportScrollFade(shellFocus.browseSongListState),
                        contentPadding = PaddingValues(
                            top = if (short) 2.dp else 4.dp,
                            bottom = bottomPad,
                            end = 6.dp,
                        ),
                    ) {
                        appendRightSections(true)
                    }
                }
            }
        }
    }
}

@Composable
private fun ArtistAlbumGridTile(
    album: JSONObject,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    onLongPress: (() -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    val shape = RoundedCornerShape(10.dp)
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
            .auraFocus(shape, scale = 1.02f)
            .clip(shape)
            .background(
                when {
                    visualFocused -> c.accent.copy(alpha = 0.10f)
                    hovered -> c.lift
                    else -> Color.Transparent
                },
            )
            .tvClickable(onClick = onClick, onLongPress = onLongPress, role = Role.Button)
            .padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 5.dp),
    ) {
        MusicArtwork(
            title = title,
            artwork = artwork,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(8.dp)),
            sampleSize = 280,
            contentDescription = "${title}专辑封面",
        )
        Text(
            text = title,
            color = if (visualFocused) c.foreground else c.foreground.copy(alpha = 0.92f),
            fontSize = if (compact) 12.sp else 13.sp,
            lineHeight = 17.sp,
            fontWeight = if (visualFocused) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.focusedMarquee(visualFocused),
        )
    }
}
