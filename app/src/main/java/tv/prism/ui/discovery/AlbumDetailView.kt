package tv.prism.ui.discovery

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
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
import tv.prism.ui.openSubjectFromShell
import tv.prism.ui.qualityTagOf
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalMiniPlayerClearance
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.MusicCollageArtwork
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismConfirmDialog
import tv.prism.ui.widgets.PrismLink
import tv.prism.ui.widgets.RestoreFocusAfterDialog
import tv.prism.ui.widgets.VinylSleeveDeck
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.resolveCollectionArtworks
import tv.prism.ui.widgets.resolveRoom04Tone
import tv.prism.ui.widgets.viewportScrollFade

/**
 * Room-04 editorial Album & Sheet (Playlist) Detail view (aligns with `album.png` & `caralbum.png`):
 * - Wide/TV/Tablet/Car: 46% / 54% two-column split with [VinylSleeveDeck] (for albums) or square collage cover
 *   (for playlists) + metadata, clickable artist link (`林澄 >`), solid primary "播放全部", and borderless circle actions
 *   on the left; independent scrolling borderless track list with hairline `c.line` dividers on the right.
 * - Portrait phone: single vertical scroll with top floating bar, sleeve deck, copy, actions, and tracks.
 * - Un-favoriting a saved album opens a destructive confirmation dialog defaulting focus to Cancel (AGENTS.md §2.3).
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun MainActivity.AlbumOrSheetDetailView(
    isAlbum: Boolean,
    item: JSONObject,
    plugin: Plugin?,
    sourceName: String,
    artwork: String,
    meta: String,
    description: String = "",
    artistName: String,
    saved: Boolean,
    songs: List<Song>,
    songKeys: List<String>,
    favoriteKeys: Set<String>,
    mvCapableIds: Set<String>,
    navTabFocus: FocusRequester,
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    showBrowseMore: Boolean,
    onBrowseMoreFocusChanged: (Boolean) -> Unit,
    onRequestLoadMoreSongs: () -> Unit,
    onFocusLastSong: () -> Unit,
    onResetDiscoveryRoot: () -> Unit,
    onShowSubjectMenu: (Plugin, String, JSONObject, FocusRequester) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val viewport = LocalPrismViewport.current
    val isTv = LocalDeviceProfile.current.isTv
    val inTouchMode = rememberInTouchMode()
    val stacked = viewport.isCompactBody || viewport.isPortrait
    val short = viewport.isShortHeight
    val compactActions = stacked || short || viewport.windowWidth < 720.dp
    val showDuration = !viewport.isCompactBody && songs.any { it.durationSeconds > 0 }
    val bottomPad = maxOf(22.dp, LocalMiniPlayerClearance.current)
    val accentHue = remember(browseTitle, c) { resolveRoom04Tone(browseTitle, c) }
    val fromPlayer = browseStack.any { it.playerOpen }

    val favoriteFocus = remember(browseGeneration, browsePluginId) { FocusRequester() }
    val moreActionFocus = remember(browseGeneration, browsePluginId) { FocusRequester() }
    val artistLinkFocus = remember(browseGeneration, browsePluginId) { FocusRequester() }
    val bioFocus = remember(browseGeneration, browsePluginId) { FocusRequester() }
    var bioOverflows by remember(browseGeneration, browsePluginId, description, short, stacked) {
        mutableStateOf(false)
    }
    val hasBio = description.isNotBlank()
    val bioFocusable = hasBio && (short || bioOverflows)
    val bioKindLabel = if (isAlbum) "专辑" else "歌单"
    var confirmRemoveAlbumOpen by remember(browseGeneration, browsePluginId) { mutableStateOf(false) }

    RestoreFocusAfterDialog(
        open = confirmRemoveAlbumOpen,
        origin = favoriteFocus,
        fallback = { shellFocus.detailHeaderFocus.requester },
        enabled = !inTouchMode,
    )

    val moveFocusToRightTracks: () -> Boolean = {
        val songTarget = songKeys.firstOrNull()?.let { shellFocus.trackFocus(it) }
        songTarget != null && runCatching { songTarget.requestFocus() }.getOrDefault(false)
    }

    val moveFocusToLeftActions: () -> Boolean = {
        shellFocus.detailHeaderFocus.requestIfAttached()
    }

    val openArtistFromAlbum: () -> Unit = {
        val sampleSong = songs.firstOrNull { it.artist.isNotBlank() && it.artist != "未知歌手" }
        val directArtistId = browseInfo?.optString("artistId").orEmpty()
            .ifBlank { item.optString("artistId") }
            .trim()
        if (directArtistId.isNotBlank() && plugin != null && plugin.capabilities.artist) {
            val artistJson = JSONObject()
                .put("id", directArtistId)
                .put("title", artistName)
                .put("name", artistName)
                .put("artwork", browseInfo?.optString("artistArtwork").orEmpty().ifBlank { item.optString("artistArtwork") })
            openBrowse(plugin, artistJson, "artist", originFocus = "album-artist")
        } else if (sampleSong != null) {
            openSubjectFromShell(
                shellFocus = shellFocus,
                overlays = overlays,
                song = sampleSong,
                kind = "artist",
                originFocus = "album-artist",
            )
        } else if (plugin != null && artistName.isNotBlank()) {
            val synthetic = Song(
                plugin.id,
                JSONObject()
                    .put("id", "album-artist-$artistName")
                    .put("title", browseTitle)
                    .put("artist", artistName)
                    .put("artwork", artwork),
            )
            openSubjectFromShell(
                shellFocus = shellFocus,
                overlays = overlays,
                song = synthetic,
                kind = "artist",
                originFocus = "album-artist",
            )
        }
    }

    val openPlayerNow: () -> Unit = {
        overlays.playerOrigin = page to shellFocus.detailHeaderFocus.requester
        playerOpen = true
    }

    val sheetArtworks = remember(artwork, songs, isAlbum) {
        if (isAlbum) emptyList() else resolveCollectionArtworks(artwork, songs)
    }

    val leftCopyAndActions: @Composable (Boolean) -> Unit = { twoColumn ->
        val hasArtistLink = isAlbum && artistName.isNotBlank() && artistName != "未知歌手"
        val inlineShortBioWithArtist = twoColumn && short && hasArtistLink && hasBio
        val actionUpTarget = when {
            twoColumn && !inlineShortBioWithArtist && bioFocusable -> bioFocus
            hasArtistLink -> artistLinkFocus
            twoColumn && bioFocusable -> bioFocus
            else -> navTabFocus
        }
        val actionEdge = Modifier.focusProperties {
            up = actionUpTarget
            canFocus = !browseLoading
        }
        val primaryEdge = actionEdge
            .onFocusChanged { shellFocus.detailHeaderFocused = it.isFocused }
            .focusAnchor(shellFocus.detailHeaderFocus)
        val rightToTracks = if (twoColumn) {
            Modifier.onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionRight) {
                    moveFocusToRightTracks()
                } else {
                    false
                }
            }
        } else {
            Modifier
        }

        Column(
            Modifier.fillMaxWidth().focusGroup(),
            verticalArrangement = Arrangement.spacedBy(if (short) 4.dp else if (hasBio && twoColumn) 5.dp else 7.dp),
        ) {
            if (meta.isNotBlank()) {
                Text(
                    text = meta,
                    color = c.muted,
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
                    short -> 21.sp
                    stacked -> 25.sp
                    viewport.windowWidth < 760.dp -> 24.sp
                    else -> 30.sp
                },
                lineHeight = when {
                    short -> 26.sp
                    stacked -> 31.sp
                    viewport.windowWidth < 760.dp -> 30.sp
                    else -> 36.sp
                },
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (inlineShortBioWithArtist) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PrismLink(
                        label = artistName,
                        onClick = openArtistFromAlbum,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .focusRequester(artistLinkFocus)
                            .focusProperties {
                                up = navTabFocus
                                right = bioFocus
                                if (shellFocus.detailHeaderFocus.attached) down = shellFocus.detailHeaderFocus.requester
                            },
                        trailingIcon = "chevR",
                    )
                    SubjectBioSection(
                        title = browseTitle,
                        kindLabel = bioKindLabel,
                        description = description,
                        bioFocus = bioFocus,
                        short = true,
                        stacked = false,
                        focusModifier = rightToTracks.focusProperties {
                            up = navTabFocus
                            left = artistLinkFocus
                            if (shellFocus.detailHeaderFocus.attached) down = shellFocus.detailHeaderFocus.requester
                            canFocus = !browseLoading
                        },
                        enabled = !browseLoading,
                        onOverflowChanged = { bioOverflows = it },
                        fallbackFocus = { shellFocus.detailHeaderFocus.requester },
                    )
                }
            } else {
                if (hasArtistLink) {
                    PrismLink(
                        label = artistName,
                        onClick = openArtistFromAlbum,
                        modifier = Modifier
                            .focusRequester(artistLinkFocus)
                            .focusProperties {
                                up = navTabFocus
                                down = when {
                                    twoColumn && bioFocusable -> bioFocus
                                    shellFocus.detailHeaderFocus.attached -> shellFocus.detailHeaderFocus.requester
                                    else -> FocusRequester.Default
                                }
                            },
                        trailingIcon = "chevR",
                    )
                }
                if (twoColumn && hasBio) {
                    SubjectBioSection(
                        title = browseTitle,
                        kindLabel = bioKindLabel,
                        description = description,
                        bioFocus = bioFocus,
                        short = short,
                        stacked = false,
                        focusModifier = rightToTracks.focusProperties {
                            up = if (hasArtistLink) artistLinkFocus else navTabFocus
                            left = FocusRequester.Cancel
                            if (shellFocus.detailHeaderFocus.attached) down = shellFocus.detailHeaderFocus.requester
                            canFocus = !browseLoading
                        },
                        enabled = !browseLoading,
                        onOverflowChanged = { bioOverflows = it },
                        fallbackFocus = { shellFocus.detailHeaderFocus.requester },
                    )
                }
            }

            Spacer(Modifier.height(if (short || (twoColumn && hasBio)) 4.dp else 8.dp))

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
                    description = if (saved) "取消收藏" else "收藏",
                    onClick = {
                        if (isAlbum && saved) {
                            confirmRemoveAlbumOpen = true
                        } else {
                            toggleSubject(browsePluginId, browseKind, item, sourceName)
                        }
                    },
                    modifier = (if (!hasPlayAll && !browseLoading) primaryEdge else actionEdge)
                        .focusRequester(favoriteFocus)
                        .then(if (!hasMoreButton) rightToTracks else Modifier),
                    active = saved,
                    compact = compactActions,
                )
                if (fromPlayer) {
                    DetailCircleIconAction(
                        icon = "compass",
                        description = "发现主页",
                        onClick = onResetDiscoveryRoot,
                        modifier = actionEdge.then(if (plugin == null) rightToTracks else Modifier),
                        compact = compactActions,
                    )
                }
                if (plugin != null) {
                    DetailCircleIconAction(
                        icon = "more",
                        description = "更多操作",
                        onClick = { onShowSubjectMenu(plugin, browseKind, item, moreActionFocus) },
                        modifier = actionEdge.focusRequester(moreActionFocus).then(rightToTracks),
                        compact = compactActions,
                    )
                }
            }

            if (!twoColumn && hasBio) {
                SubjectBioSection(
                    title = browseTitle,
                    kindLabel = bioKindLabel,
                    description = description,
                    bioFocus = bioFocus,
                    short = short,
                    stacked = true,
                    modifier = Modifier.padding(top = if (short) 4.dp else 6.dp),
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

    val sleeveVisual: @Composable (Boolean) -> Unit = { compactSize ->
        if (isAlbum) {
            val deckH = when {
                short -> 104.dp
                compactSize -> 168.dp
                viewport.windowWidth < 760.dp -> if (hasBio) 136.dp else 152.dp
                hasBio -> 156.dp
                else -> 196.dp
            }
            val deckW = deckH * 1.38f
            VinylSleeveDeck(
                title = browseTitle,
                artwork = artwork,
                accentHue = accentHue,
                modifier = Modifier.width(deckW).height(deckH),
                sampleSize = 512,
            )
        } else {
            val coverSize = when {
                short -> 108.dp
                compactSize -> 168.dp
                viewport.windowWidth < 760.dp -> if (hasBio) 136.dp else 152.dp
                hasBio -> 152.dp
                else -> 188.dp
            }
            MusicCollageArtwork(
                title = browseTitle,
                artworkUrls = sheetArtworks,
                modifier = Modifier
                    .size(coverSize)
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(12.dp)),
                sampleSize = 512,
                tileSampleSize = 200,
            )
        }
    }

    val totalDurationLabel = remember(songs, isAlbum) {
        val mins = formatTotalDurationMinutes(songs)
        when {
            mins.isNotEmpty() -> mins
            songs.isNotEmpty() -> "${songs.size} 首"
            else -> ""
        }
    }

    val appendTrackList: LazyListScope.(Boolean) -> Unit = { twoColumn ->
        val leftToHero = if (twoColumn) {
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

        item(key = "album-tracks-header") {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = if (twoColumn) 2.dp else 14.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "曲目",
                    color = c.foreground,
                    fontSize = if (short) 18.sp else 20.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.weight(1f))
                if (totalDurationLabel.isNotBlank()) {
                    Text(
                        text = totalDurationLabel,
                        color = c.muted,
                        fontSize = 12.5.sp,
                    )
                }
            }
        }

        if (songs.isEmpty() && browseStatus.isNotBlank()) {
            item(key = "album-tracks-status") {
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
                    .then(leftToHero),
                current = queue.getOrNull(queueIndex)?.key == song.key,
                showCover = !isAlbum,
                showArtist = !isAlbum,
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
            item(key = "album-loading-more") {
                Text(
                    "正在加载更多…",
                    color = c.muted,
                    fontSize = 11.5.sp,
                    modifier = Modifier.padding(top = 10.dp, start = 8.dp),
                )
            }
        }

        if (showBrowseMore) {
            item(key = "album-browse-more") {
                Box(
                    Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    PrismAction(
                        label = if (browseLoading) "正在加载…" else if (browseMore) "更多歌曲" else "已加载全部",
                        onClick = onRequestLoadMoreSongs,
                        modifier = Modifier
                            .keepFocusVisible()
                            .then(leftToHero)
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
    val glowModifier = if (tier != AuraVisualTier.Lite) {
        Modifier.drawBehind {
            drawRect(
                Brush.radialGradient(
                    0f to accentHue.copy(alpha = if (c.isLight) 0.12f else 0.22f),
                    0.72f to Color.Transparent,
                    center = Offset(size.width * 0.18f, size.height * 0.28f),
                    radius = size.maxDimension * 0.62f,
                ),
            )
        }
    } else {
        Modifier
    }

    Box(modifier.fillMaxSize().then(glowModifier)) {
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
                    item(key = "album-hero-stacked") {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            DetailFloatingTopBar(
                                onBack = ::leaveBrowse,
                                showNowPlaying = queue.isNotEmpty(),
                                onOpenPlayer = openPlayerNow,
                                upFocus = navTabFocus,
                            )
                            Box(Modifier.fillMaxWidth().padding(start = 6.dp)) {
                                sleeveVisual(true)
                            }
                            leftCopyAndActions(false)
                        }
                    }
                    appendTrackList(false)
                }
            }
        } else {
            Row(
                Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(if (short) 20.dp else 32.dp),
            ) {
                Column(
                    Modifier
                        .weight(0.46f)
                        .fillMaxHeight()
                        .padding(
                            start = 4.dp,
                            end = 8.dp,
                            top = if (short) 2.dp else 4.dp,
                            bottom = if (short) 8.dp else if (hasBio) 14.dp else 22.dp,
                        ),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    if (!isTv) {
                        DetailFloatingTopBar(
                            onBack = ::leaveBrowse,
                            showNowPlaying = false,
                            onOpenPlayer = openPlayerNow,
                            upFocus = navTabFocus,
                        )
                    } else {
                        Spacer(Modifier.height(if (short || hasBio) 0.dp else 6.dp))
                    }
                    Column(
                        Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(
                            when {
                                short -> 8.dp
                                hasBio -> 12.dp
                                else -> 20.dp
                            },
                        ),
                    ) {
                        sleeveVisual(false)
                        leftCopyAndActions(true)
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
                            top = if (short) 4.dp else 12.dp,
                            bottom = bottomPad,
                            end = 6.dp,
                        ),
                    ) {
                        appendTrackList(true)
                    }
                }
            }
        }
    }

    if (confirmRemoveAlbumOpen) {
        PrismConfirmDialog(
            title = "取消整张专辑收藏？",
            message = browseTitle,
            confirmLabel = "确认取消收藏",
            onDismiss = { confirmRemoveAlbumOpen = false },
            onConfirm = {
                confirmRemoveAlbumOpen = false
                toggleSubject(browsePluginId, browseKind, item, sourceName)
            },
            destructive = true,
        )
    }
}
