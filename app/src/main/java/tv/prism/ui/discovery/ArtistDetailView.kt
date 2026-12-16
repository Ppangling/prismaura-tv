package tv.prism.ui.discovery

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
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
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.PrismOverlayState
import tv.prism.ui.PrismShellChromeMode
import tv.prism.ui.PrismShellFocusState
import tv.prism.ui.qualityTagOf
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.BalancedHeadlineText
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalMiniPlayerClearance
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismDisplayFont
import tv.prism.ui.widgets.PrismLink
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.headlineVisualUnits
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.viewportScrollFade

private enum class ArtistWorksSubView { Songs, Albums }

private fun isDetailFailureStatus(status: String): Boolean =
    status.contains("失败") || status.contains("错误") || status.contains("移除")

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
    onBrowseMoreFocusChanged: (Boolean) -> Unit,
    onRequestLoadMoreSongs: () -> Unit,
    onFocusLastSong: () -> Unit,
    onResetDiscoveryRoot: () -> Unit,
    onShowSubjectMenu: (Plugin, String, JSONObject, FocusRequester) -> Unit,
    pickerFocus: FocusRequester,
    onPlayAll: (Boolean) -> Unit = { shuffle -> playCollection(songs.toList(), shuffle = shuffle) },
    onAddToPlaylist: () -> Unit,
    modifier: Modifier = Modifier,
    description: String = "",
    localHeardSongs: List<Song> = emptyList(),
    onSearchArtist: (() -> Unit)? = null,
    artistSubView: String? = null,
    onArtistSubViewChange: (String?) -> Unit = {},
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val inTouchMode = rememberInTouchMode()
    val hasDock = viewport.shellChromeMode == PrismShellChromeMode.HandsetBottomDock
    val stacked = viewport.isCompactBody || viewport.isPortrait
    val short = viewport.isShortHeight
    val compactActions = stacked || short || viewport.windowWidth < 760.dp
    val showDuration = songs.any { it.durationSeconds > 0 }
    val showLocalDuration = localHeardSongs.any { it.durationSeconds > 0 }
    val bottomPad = maxOf(22.dp, LocalMiniPlayerClearance.current)
    val isLocalOnly = plugin == null || sourceName.isBlank()
    val originLabel = sourceName.ifBlank { "本机曲库" }
    val hasBio = description.isNotBlank()
    val fromPlayer = browseStack.any { it.playerOpen }
    val showDiscoverHome = fromPlayer && viewport.shellChromeMode != tv.prism.ui.PrismShellChromeMode.HandsetBottomDock

    val songFailed = !browseLoading && songs.isEmpty() && isDetailFailureStatus(browseStatus)
    val songAppendFailed = !browseLoading && songs.isNotEmpty() && isDetailFailureStatus(browseStatus)
    val albumFailed = !browseAlbumLoading && albums.isEmpty() && isDetailFailureStatus(browseAlbumStatus)
    val albumAppendFailed = !browseAlbumLoading && albums.isNotEmpty() && isDetailFailureStatus(browseAlbumStatus)
    val hasAlbumsSection = albums.isNotEmpty() || albumFailed || (browseAlbumLoading && albums.isEmpty())
    val bothEmpty = !browseLoading && !browseAlbumLoading && songs.isEmpty() && albums.isEmpty() && !songFailed && !albumFailed
    val albumsOnly = songs.isEmpty() && !songFailed && !browseLoading && (albums.isNotEmpty() || albumFailed)

    val previewSongs = if (hasAlbumsSection) songs.take(4) else songs
    val showAllSongsLink = hasAlbumsSection && (songs.size > 4 || browseMore)
    val showAllAlbumsLink = songs.isNotEmpty() && (albums.size > 3 || browseAlbumMore)
    val showMoreAlbumSleeve = browseAlbumMore || browseAlbumLoading || albumAppendFailed

    val worksSubView = when (artistSubView) {
        "songs" -> ArtistWorksSubView.Songs
        "albums" -> ArtistWorksSubView.Albums
        else -> null
    }
    fun setWorksSubView(next: ArtistWorksSubView?) = onArtistSubViewChange(
        when (next) { ArtistWorksSubView.Songs -> "songs"; ArtistWorksSubView.Albums -> "albums"; null -> null },
    )
    var returningFromSubView by remember(browseGeneration, browsePluginId) { mutableStateOf<ArtistWorksSubView?>(null) }
    var lastAlbum by remember(browseGeneration, browsePluginId) { mutableIntStateOf(0) }
    var pendingAlbum by remember(browseGeneration, browsePluginId) { mutableIntStateOf(-1) }
    var pendingAlbumSeenLoading by remember(browseGeneration, browsePluginId) { mutableStateOf(false) }
    var albumRowFocused by remember(browseGeneration, browsePluginId) { mutableStateOf(false) }

    val bioFocus = remember(browseGeneration, browsePluginId) { FocusRequester() }
    val favoriteFocus = remember(browseGeneration, browsePluginId) { FocusRequester() }
    val allSongsLinkFocus = remember(browseGeneration, browsePluginId) { FocusRequester() }
    val allAlbumsLinkFocus = remember(browseGeneration, browsePluginId) { FocusRequester() }
    val moreSleeveFocus = remember(browseGeneration, browsePluginId) { FocusRequester() }
    val songRetryFocus = remember(browseGeneration, browsePluginId) { FocusRequester() }
    val albumRetryFocus = remember(browseGeneration, browsePluginId) { FocusRequester() }
    val emptySearchFocus = remember(browseGeneration, browsePluginId) { FocusRequester() }

    val albumRow = shellFocus.browseAlbumRowState
    val songList = shellFocus.browseSongListState
    val edgeReveal = rememberEdgeBringIntoViewSpec(12.dp)

    fun closeSubView() {
        val prev = worksSubView ?: return
        returningFromSubView = prev
        setWorksSubView(null)
    }

    DisposableEffect(browseGeneration, browsePluginId, originLabel, worksSubView) {
        BrowseDetailTopBarState.originLabel = originLabel
        BrowseDetailTopBarState.subViewBackHandler = if (worksSubView != null) ({ closeSubView() }) else null
        onDispose {
            BrowseDetailTopBarState.originLabel = ""
            BrowseDetailTopBarState.subViewBackHandler = null
        }
    }

    BackHandler(enabled = tv.prism.ui.LocalShellTabActive.current && worksSubView != null && !playerOpen && !queueOpen && !overlays.contentMenuOpen) {
        closeSubView()
    }

    val albumsListItemIndex = remember(stacked, songs.size, previewSongs.size, songFailed, browseLoading, hasAlbumsSection, browseMore) {
        val base = if (stacked) 1 else 0
        val songItems = when {
            albumsOnly || bothEmpty -> 0
            songFailed || (browseLoading && songs.isEmpty()) -> 2
            else -> 1 + previewSongs.size + if (songs.size < 4 && browseMore && !browseLoading) 1 else 0
        }
        base + songItems
    }

    LaunchedEffect(worksSubView, returningFromSubView) {
        val from = returningFromSubView
        if (worksSubView != null || from == null) return@LaunchedEffect
        returningFromSubView = null
        if (inTouchMode) return@LaunchedEffect
        val restored = when (from) {
            ArtistWorksSubView.Songs -> showAllSongsLink && allSongsLinkFocus.requestAfterScroll { songList.scrollToItem(0) }
            ArtistWorksSubView.Albums -> showAllAlbumsLink && allAlbumsLinkFocus.requestAfterScroll {
                songList.scrollToItem(albumsListItemIndex.coerceAtLeast(0))
            }
        }
        if (!restored) shellFocus.detailHeaderFocus.requestIfAttached()
    }

    val performSearchArtist: () -> Unit = {
        if (onSearchArtist != null) {
            onSearchArtist()
        } else {
            val query = browseTitle.trim()
            if (query.isNotBlank()) {
                playerOpen = false
                searchViewModel.editDraft(query)
                searchType = "music"
                page = "search"
                if (!busy || searchSession.isRunning) search(query, navigating = true)
            }
        }
    }

    val openPlayerNow: () -> Unit = {
        overlays.playerOrigin = page to shellFocus.detailHeaderFocus.requester
        playerOpen = true
    }

    fun requestAppendAlbums() {
        if (browseAlbumLoading) return
        pendingAlbum = albums.size
        pendingAlbumSeenLoading = false
        loadBrowseAlbums(append = true)
    }

    fun focusAlbum(index: Int): Boolean {
        val safe = index.coerceIn(0, (albums.size - 1).coerceAtLeast(0))
        val key = albumKeys.getOrNull(safe) ?: return false
        pageScope.launch {
            shellFocus.detailFocus(key).requestAfterScroll {
                songList.scrollToItem(albumsListItemIndex.coerceAtLeast(0))
                if (!albumsOnly) albumRow.scrollToItem(safe)
            }
        }
        return true
    }

    fun focusMoreAlbumSleeve(): Boolean {
        if (!showMoreAlbumSleeve) return false
        pageScope.launch {
            moreSleeveFocus.requestAfterScroll {
                songList.scrollToItem(albumsListItemIndex.coerceAtLeast(0))
                if (!albumsOnly) albumRow.scrollToItem(albums.size)
            }
        }
        return true
    }

    fun focusPreviewSong(index: Int): Boolean {
        if (previewSongs.isEmpty()) return false
        val safe = index.coerceIn(0, previewSongs.lastIndex)
        val key = songKeys.getOrNull(safe) ?: previewSongs[safe].key
        val headerOffset = (if (stacked) 1 else 0) + 1
        pageScope.launch {
            shellFocus.trackFocus(key).requestAfterScroll { songList.scrollToItem(headerOffset + safe) }
        }
        return true
    }

    val moveFocusToRightPane: () -> Boolean = {
        when {
            previewSongs.isNotEmpty() -> focusPreviewSong(0)
            songFailed -> runCatching { songRetryFocus.requestFocus() }.getOrDefault(false)
            albums.isNotEmpty() -> focusAlbum(lastAlbum.coerceAtMost(albums.lastIndex))
            albumFailed -> runCatching { albumRetryFocus.requestFocus() }.getOrDefault(false)
            bothEmpty -> runCatching { emptySearchFocus.requestFocus() }.getOrDefault(false)
            else -> false
        }
    }

    val moveFocusToLeftActions: () -> Boolean = {
        if (songs.isNotEmpty()) shellFocus.detailHeaderFocus.requestIfAttached()
        else runCatching { favoriteFocus.requestFocus() }.getOrDefault(false) || shellFocus.detailHeaderFocus.requestIfAttached()
    }

    LaunchedEffect(albumRow, albums.size, worksSubView) {
        if (worksSubView != null || albumsOnly) return@LaunchedEffect
        snapshotFlow { albumRow.isScrollInProgress && !albumRow.canScrollForward }.collect { atEnd ->
            if (atEnd && browseAlbumMore && !browseAlbumLoading && browseAlbumStatus.isBlank()) {
                loadBrowseAlbums(append = true)
            }
        }
    }

    LaunchedEffect(browseAlbumLoading, albums.size, pendingAlbum, worksSubView) {
        if (worksSubView != null || pendingAlbum < 0) return@LaunchedEffect
        if (browseAlbumLoading) { pendingAlbumSeenLoading = true; return@LaunchedEffect }
        if (albums.size <= pendingAlbum && !pendingAlbumSeenLoading) return@LaunchedEffect
        val index = pendingAlbum
        pendingAlbum = -1
        pendingAlbumSeenLoading = false
        if ((albumRowFocused || albumsOnly) && index in albums.indices) focusAlbum(index)
    }

    val playButtonLabel = when {
        isLocalOnly -> "播放本机歌曲"
        !browseMore && !browseLoading -> "播放 ${songs.size} 首"
        else -> "播放全部"
    }
    val playButtonDesc = when {
        isLocalOnly -> "播放本机歌曲，共 ${songs.size} 首"
        !browseMore && !browseLoading -> "播放已加载的 ${songs.size} 首歌"
        else -> "播放全部，已加载 ${songs.size} 首歌"
    }

    if (worksSubView != null) {
        ArtistWorksSubViewContent(
            subView = worksSubView, artistName = browseTitle, originLabel = originLabel,
            hasDock = hasDock, stacked = stacked, short = short, compactActions = compactActions,
            showDuration = showDuration, bottomPad = bottomPad,
            playLabel = playButtonLabel, playDesc = playButtonDesc,
            songs = songs, albums = albums, songKeys = songKeys, albumKeys = albumKeys,
            favoriteKeys = favoriteKeys, mvCapableIds = mvCapableIds, plugin = plugin,
            songAppendFailed = songAppendFailed, albumAppendFailed = albumAppendFailed,
            showMoreAlbumSleeve = showMoreAlbumSleeve,
            navTabFocus = navTabFocus, shellFocus = shellFocus, overlays = overlays, pageScope = pageScope,
            onBack = ::closeSubView, onOpenPlayer = openPlayerNow, onPlayAll = onPlayAll, onShowSubjectMenu = onShowSubjectMenu,
            modifier = modifier,
        )
        return
    }

    val artistActions: @Composable (Boolean) -> Unit = { isTwoColumn ->
        val actionUpTarget = if (isTwoColumn && hasBio) bioFocus else navTabFocus
        val actionEdge = Modifier
            .onPreviewKeyEvent { ev ->
                isTwoColumn && ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionDown && moveFocusToRightPane()
            }
            .focusProperties {
                up = actionUpTarget
                canFocus = !browseLoading || songs.isNotEmpty() || albums.isNotEmpty()
            }
        val primaryEdge = actionEdge
            .onFocusChanged { shellFocus.detailHeaderFocused = it.isFocused }
            .focusAnchor(shellFocus.detailHeaderFocus)
        val rightEdge = if (isTwoColumn) {
            Modifier.onPreviewKeyEvent { ev ->
                ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionRight && moveFocusToRightPane()
            }
        } else Modifier

        val hasPlay = songs.isNotEmpty()
        val hasShuffle = songs.size > 1
        val favIsPrimary = !hasPlay && !albumsOnly && !browseLoading
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(if (compactActions) 4.dp else 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (hasPlay) {
                DetailPrimaryPlayButton(
                    label = playButtonLabel,
                    contentDescription = playButtonDesc,
                    onClick = { onPlayAll(false) },
                    modifier = primaryEdge,
                    compact = true,
                )
            }
            if (hasShuffle) {
                DetailCircleIconAction(
                    icon = "shuffle",
                    description = if (browseMore) "随机播放全部歌曲" else "随机播放这 ${songs.size} 首歌",
                    onClick = { onPlayAll(true) },
                    modifier = actionEdge,
                    compact = true,
                )
            }
            DetailCircleIconAction(
                icon = if (saved) "heartFilled" else "heart",
                description = if (saved) "取消收藏歌手" else "收藏歌手",
                onClick = { toggleSubject(browsePluginId, browseKind, item, sourceName) },
                modifier = (if (favIsPrimary) primaryEdge else actionEdge)
                    .focusRequester(favoriteFocus)
                    .then(if (!hasPlay && !showDiscoverHome) rightEdge else Modifier),
                active = saved,
                compact = true,
            )
            if (hasPlay) {
                DetailCircleIconAction(
                    icon = "queueAdd",
                    description = "加入歌单",
                    onClick = onAddToPlaylist,
                    modifier = actionEdge.focusRequester(pickerFocus).then(if (!showDiscoverHome) rightEdge else Modifier),
                    compact = true,
                )
            }
            if (showDiscoverHome) {
                DetailCircleIconAction(
                    icon = "compass",
                    description = "发现主页",
                    onClick = onResetDiscoveryRoot,
                    modifier = actionEdge.then(rightEdge),
                    compact = true,
                )
            }
        }
    }

    val artistIdentityBlock: @Composable (Boolean) -> Unit = { isTwoColumn ->
        val portraitSize = when {
            stacked -> (viewport.pageBodyWidth * 0.28f).coerceIn(88.dp, 136.dp)
            short -> 96.dp
            else -> minOf(250.dp, (viewport.pageBodyWidth * 0.31f).coerceAtLeast(160.dp))
        }
        val titleUnits = remember(browseTitle) { headlineVisualUnits(browseTitle) }
        val titleSize = when {
            short && !stacked -> when {
                titleUnits > 32 -> 16.5.sp
                titleUnits > 20 -> 17.5.sp
                titleUnits > 10 -> 19.sp
                else -> 20.sp
            }
            stacked -> when {
                titleUnits > 32 -> 17.sp
                titleUnits > 20 -> 18.5.sp
                titleUnits > 10 -> 20.sp
                else -> 24.sp
            }
            titleUnits > 32 -> 18.5.sp
            titleUnits > 20 -> 21.sp
            titleUnits > 10 -> 25.sp
            else -> 32.sp
        }
        val titleLineHeight = when {
            short && !stacked -> when {
                titleUnits > 32 -> 21.sp
                titleUnits > 20 -> 22.sp
                titleUnits > 10 -> 24.sp
                else -> 25.sp
            }
            stacked -> when {
                titleUnits > 32 -> 22.sp
                titleUnits > 20 -> 24.sp
                titleUnits > 10 -> 26.sp
                else -> 30.sp
            }
            titleUnits > 32 -> 24.sp
            titleUnits > 20 -> 27.sp
            titleUnits > 10 -> 32.sp
            else -> 40.sp
        }
        val titleLineUnits = (when {
            short && !stacked -> if (titleUnits > 20) 18 else 16
            stacked -> if (titleUnits > 20) 18 else 16
            titleUnits > 32 -> 22
            titleUnits > 20 -> 20
            else -> 16
        } - if (hasBio) 2 else 0).coerceAtLeast(12)
        val nameWithBioRow: @Composable () -> Unit = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BalancedHeadlineText(
                    text = browseTitle,
                    color = c.foreground,
                    fontFamily = PrismDisplayFont,
                    fontSize = titleSize,
                    lineHeight = titleLineHeight,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    estimatedUnitsPerLine = titleLineUnits,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (hasBio) {
                    SubjectBioSection(
                        title = browseTitle,
                        kindLabel = "歌手",
                        description = description,
                        bioFocus = bioFocus,
                        short = true,
                        stacked = false,
                        focusModifier = Modifier
                            .onPreviewKeyEvent { ev ->
                                isTwoColumn && ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionRight && moveFocusToRightPane()
                            }
                            .focusProperties {
                                up = navTabFocus
                                if (isTwoColumn) left = FocusRequester.Cancel
                                down = if (shellFocus.detailHeaderFocus.attached && songs.isNotEmpty()) shellFocus.detailHeaderFocus.requester else favoriteFocus
                                canFocus = !browseLoading || songs.isNotEmpty() || albums.isNotEmpty()
                            },
                        enabled = !browseLoading,
                        fallbackFocus = { if (songs.isNotEmpty()) shellFocus.detailHeaderFocus.requester else favoriteFocus },
                    )
                }
            }
        }

        if (stacked) {
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 14.dp).focusGroup(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DetailFitArtwork(
                    title = browseTitle,
                    artwork = artwork,
                    modifier = Modifier.size(portraitSize).aspectRatio(1f),
                    sampleSize = 360,
                    cornerRadius = 2.dp,
                    contentDescription = "${browseTitle}歌手图片",
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    nameWithBioRow()
                    artistActions(false)
                }
            }
        } else {
            Column(Modifier.fillMaxWidth().focusGroup(), horizontalAlignment = Alignment.Start) {
                DetailFitArtwork(
                    title = browseTitle,
                    artwork = artwork,
                    modifier = Modifier.widthIn(max = portraitSize).fillMaxWidth().aspectRatio(1f),
                    sampleSize = 512,
                    cornerRadius = 2.dp,
                    contentDescription = "${browseTitle}歌手图片",
                )
                Spacer(Modifier.height(if (short) 8.dp else 16.dp))
                nameWithBioRow()
                Spacer(Modifier.height(if (short) 6.dp else 10.dp))
                artistActions(true)
            }
        }
    }

    val appendRightSections: LazyListScope.(Boolean) -> Unit = { twoColumn ->
        val leftToHero = if (twoColumn) {
            Modifier.onPreviewKeyEvent { ev ->
                ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionLeft && moveFocusToLeftActions()
            }
        } else Modifier

        when {
            bothEmpty -> {
                item(key = "artist-soft-empty") {
                    Column(
                        Modifier.fillMaxWidth().padding(top = if (twoColumn) 20.dp else 12.dp, bottom = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        horizontalAlignment = Alignment.Start,
                    ) {
                        Text(
                            text = "暂时没有可浏览的作品",
                            color = c.foreground,
                            fontFamily = FontFamily.Serif,
                            fontSize = if (stacked) 20.sp else 23.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (browseStatus.isNotBlank() && browseStatus != "暂无歌曲") {
                            Text(browseStatus, color = c.muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        PrismAction(
                            label = "搜索「$browseTitle」",
                            onClick = performSearchArtist,
                            modifier = Modifier
                                .widthIn(max = 320.dp)
                                .keepFocusVisible()
                                .focusRequester(emptySearchFocus)
                                .then(leftToHero),
                            icon = "search",
                            compact = compactActions,
                        )
                    }
                }
                if (localHeardSongs.isNotEmpty()) {
                    item(key = "artist-local-heard-header") {
                        DetailSectionHeader("在本机听过", Modifier.padding(top = 4.dp, bottom = 4.dp), compact = short)
                    }
                    itemsIndexed(localHeardSongs, key = { idx, s -> "local-heard:${s.key}#$idx" }) { idx, song ->
                        val rowKey = "local-heard:${song.key}#$idx"
                        val rowFocus = shellFocus.trackFocus(rowKey)
                        shellFocus.detailCardFocus["song:$rowKey"] = rowFocus
                        DetailEditorialTrackRow(
                            song = song, index = idx, onClick = { playSingle(song) },
                            modifier = Modifier.focusRequester(rowFocus).then(leftToHero),
                            current = queue.getOrNull(queueIndex)?.key == song.key,
                            showCover = true, showArtist = false, showDuration = showLocalDuration, showDivider = false,
                            favorite = song.key in favoriteKeys, qualityTag = qualityTagOf(song), showMv = song.pluginId in mvCapableIds,
                            onFocus = { shellFocus.detailFocusMemory.value = rowFocus to idx },
                            onMore = { overlays.trackMenu = TrackMenuTarget(song, originFocus = "song:$rowKey") },
                            dense = true, showLongPressHintOnTvFocus = true, hideIndexOnCompact = true,
                        )
                    }
                }
            }

            albumsOnly -> {
                item(key = "artist-albums-only-header") {
                    DetailSectionHeader("专辑", Modifier.padding(bottom = 8.dp), compact = short) {
                        if (browseAlbumLoading) LoadingStatus("加载中…", 12)
                    }
                }
                if (albumFailed) {
                    item(key = "artist-albums-only-retry") {
                        DetailRetryRow(
                            label = "专辑加载失败，重试",
                            subtitle = browseAlbumStatus,
                            onClick = { loadBrowseAlbums(append = false) },
                            modifier = Modifier
                                .onFocusChanged { shellFocus.detailHeaderFocused = it.isFocused }
                                .focusAnchor(shellFocus.detailHeaderFocus)
                                .focusRequester(albumRetryFocus)
                                .then(leftToHero),
                        )
                    }
                } else {
                    val gridCols = when { viewport.pageBodyWidth < 360.dp -> 2; viewport.isCompactBody -> 3; else -> 4 }
                    appendArtistAlbumGridRows(
                        albums = albums, albumKeys = albumKeys, gridCols = gridCols, compact = stacked || short,
                        showMoreSleeve = showMoreAlbumSleeve, albumAppendFailed = albumAppendFailed, albumLoading = browseAlbumLoading,
                        anchorFirstCardToDetailHeader = true, twoColumn = twoColumn, moreSleeveFocus = moreSleeveFocus,
                        shellFocus = shellFocus, plugin = plugin,
                        onOpenAlbum = { p, alb, key -> openBrowse(p, alb, "album", originFocus = key) },
                        onShowSubjectMenu = onShowSubjectMenu, onRequestMoreAlbums = ::requestAppendAlbums,
                        onMoveFocusLeft = moveFocusToLeftActions, onAlbumFocused = { lastAlbum = it },
                    )
                }
            }

            else -> {
                item(key = "artist-songs-header") {
                    DetailSectionHeader(if (isLocalOnly) "本机歌曲" else "歌曲", Modifier.padding(bottom = 3.dp), compact = short) {
                        if (showAllSongsLink) {
                            PrismLink(
                                label = "全部歌曲",
                                onClick = { setWorksSubView(ArtistWorksSubView.Songs) },
                                trailingIcon = "chevR",
                                modifier = Modifier
                                    .keepFocusVisible()
                                    .focusRequester(allSongsLinkFocus)
                                    .then(leftToHero)
                                    .onPreviewKeyEvent { ev ->
                                        ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionDown && focusPreviewSong(0)
                                    }
                                    .focusProperties { up = navTabFocus },
                            )
                        }
                    }
                }

                when {
                    songFailed -> item(key = "artist-songs-retry") {
                        DetailRetryRow(
                            label = "歌曲加载失败，重试",
                            subtitle = browseStatus,
                            onClick = { loadBrowse(false) },
                            modifier = Modifier
                                .padding(bottom = 8.dp)
                                .focusRequester(songRetryFocus)
                                .then(leftToHero)
                                .onPreviewKeyEvent { ev ->
                                    ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionDown &&
                                        albums.isNotEmpty() && focusAlbum(lastAlbum.coerceAtMost(albums.lastIndex))
                                },
                        )
                    }
                    browseLoading && songs.isEmpty() -> item(key = "artist-songs-loading") {
                        Box(Modifier.padding(vertical = 12.dp)) { LoadingStatus(browseStatus.ifBlank { "正在加载…" }, 13) }
                    }
                    else -> {
                        itemsIndexed(previewSongs, key = { idx, s -> songKeys.getOrNull(idx) ?: "${s.key}#$idx" }) { idx, song ->
                            val rowKey = songKeys.getOrNull(idx) ?: "${song.key}#$idx"
                            val rowFocus = shellFocus.trackFocus(rowKey)
                            shellFocus.detailCardFocus["song:$rowKey"] = rowFocus
                            DetailEditorialTrackRow(
                                song = song, index = idx, onClick = { playSingle(song) },
                                modifier = Modifier
                                    .focusRequester(rowFocus)
                                    .then(leftToHero)
                                    .onPreviewKeyEvent { ev ->
                                        if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                        when {
                                            idx == 0 && ev.key == Key.DirectionUp && showAllSongsLink ->
                                                runCatching { allSongsLinkFocus.requestFocus() }.getOrDefault(false)
                                            idx == previewSongs.lastIndex && ev.key == Key.DirectionDown && hasAlbumsSection ->
                                                when {
                                                    albums.isNotEmpty() -> focusAlbum(lastAlbum.coerceAtMost(albums.lastIndex))
                                                    albumFailed -> runCatching { albumRetryFocus.requestFocus() }.getOrDefault(false)
                                                    else -> false
                                                }
                                            else -> false
                                        }
                                    },
                                current = queue.getOrNull(queueIndex)?.key == song.key,
                                showCover = true, showArtist = false, showDuration = showDuration, showDivider = false,
                                favorite = song.key in favoriteKeys, qualityTag = qualityTagOf(song), showMv = song.pluginId in mvCapableIds,
                                onFocus = {
                                    shellFocus.detailFocusMemory.value = rowFocus to idx
                                    if (!hasAlbumsSection && idx == songs.lastIndex && browseMore && !browseLoading) loadBrowse(true)
                                },
                                onMore = { overlays.trackMenu = TrackMenuTarget(song, originFocus = "song:$rowKey") },
                                dense = true, showLongPressHintOnTvFocus = true, hideIndexOnCompact = true,
                            )
                        }

                        if (!hasAlbumsSection) {
                            if (browseLoading && songs.isNotEmpty()) {
                                item(key = "artist-songs-loading-more") {
                                    Text("正在加载更多…", color = c.muted, fontSize = 11.5.sp, modifier = Modifier.padding(top = 10.dp, start = 8.dp))
                                }
                            }
                            if (songAppendFailed) {
                                item(key = "artist-songs-append-retry") {
                                    DetailRetryRow("加载更多歌曲失败，重试", onRequestLoadMoreSongs, Modifier.padding(top = 8.dp).then(leftToHero))
                                }
                            } else if (showBrowseMore && browseMore) {
                                item(key = "artist-browse-more") {
                                    Box(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp), contentAlignment = Alignment.CenterStart) {
                                        PrismAction(
                                            label = if (browseLoading) "正在加载…" else "继续加载歌曲",
                                            onClick = onRequestLoadMoreSongs,
                                            modifier = Modifier
                                                .keepFocusVisible()
                                                .then(leftToHero)
                                                .alpha(if (!browseLoading) 1f else 0.6f)
                                                .onFocusChanged { onBrowseMoreFocusChanged(it.isFocused) }
                                                .onPreviewKeyEvent { ev ->
                                                    if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionUp && songs.isNotEmpty()) {
                                                        onFocusLastSong(); true
                                                    } else false
                                                }
                                                .focusProperties { if (shellFocus.miniAnchor.attached) down = shellFocus.miniFocus },
                                            trailingIcon = if (!browseLoading) "chev" else null,
                                            compact = compactActions,
                                        )
                                    }
                                }
                            }
                        } else if (songs.size < 4 && browseMore && !browseLoading) {
                            item(key = "artist-preview-continue-songs") {
                                Box(Modifier.padding(top = 6.dp, bottom = 4.dp)) {
                                    PrismAction("继续加载歌曲", onRequestLoadMoreSongs, Modifier.keepFocusVisible().then(leftToHero), compact = true)
                                }
                            }
                        }
                    }
                }

                if (hasAlbumsSection) {
                    item(key = "artist-albums-section") {
                        Column(Modifier.fillMaxWidth().padding(top = if (short) 6.dp else 10.dp)) {
                            DetailSectionHeader("专辑", Modifier.padding(bottom = 5.dp), compact = short) {
                                when {
                                    showAllAlbumsLink -> PrismLink(
                                        label = "全部专辑",
                                        onClick = { setWorksSubView(ArtistWorksSubView.Albums) },
                                        trailingIcon = "chevR",
                                        modifier = Modifier
                                            .keepFocusVisible()
                                            .focusRequester(allAlbumsLinkFocus)
                                            .then(leftToHero)
                                            .onPreviewKeyEvent { ev ->
                                                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                                when (ev.key) {
                                                    Key.DirectionUp -> focusPreviewSong(previewSongs.lastIndex)
                                                    Key.DirectionDown -> focusAlbum(lastAlbum.coerceAtMost(albums.lastIndex))
                                                    else -> false
                                                }
                                            },
                                    )
                                    browseAlbumLoading -> LoadingStatus("加载中…", 12)
                                }
                            }
                            when {
                                albumFailed -> DetailRetryRow(
                                    label = "专辑加载失败，重试",
                                    subtitle = browseAlbumStatus,
                                    onClick = { loadBrowseAlbums(append = false) },
                                    modifier = Modifier
                                        .focusRequester(albumRetryFocus)
                                        .then(leftToHero)
                                        .onPreviewKeyEvent { ev ->
                                            ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionUp &&
                                                focusPreviewSong(previewSongs.lastIndex)
                                        },
                                )
                                browseAlbumLoading && albums.isEmpty() -> {
                                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                        repeat(3) {
                                            Column(Modifier.width(84.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Box(Modifier.size(84.dp).clip(RoundedCornerShape(3.dp)).background(c.panel))
                                                Box(Modifier.width(64.dp).height(12.dp).clip(RoundedCornerShape(3.dp)).background(c.panel))
                                            }
                                        }
                                    }
                                }
                                albums.isNotEmpty() -> {
                                    val tileWidth = if (short) 78.dp else 84.dp
                                    LazyRow(
                                        state = albumRow,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .onFocusChanged { albumRowFocused = it.hasFocus; if (!it.hasFocus) { pendingAlbum = -1; pendingAlbumSeenLoading = false } }
                                            .focusGroup(),
                                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                                        contentPadding = PaddingValues(vertical = 4.dp, horizontal = 2.dp),
                                    ) {
                                        itemsIndexed(albums, key = { idx, _ -> albumKeys[idx] }) { idx, album ->
                                            val key = albumKeys[idx]
                                            val cardFocus = shellFocus.detailFocus(key)
                                            ArtistAlbumSleeveCard(
                                                album = album,
                                                modifier = Modifier
                                                    .width(tileWidth)
                                                    .focusRequester(cardFocus)
                                                    .onFocusChanged {
                                                        if (it.isFocused) {
                                                            lastAlbum = idx
                                                            shellFocus.detailFocusMemory.value = cardFocus to albumsListItemIndex
                                                        }
                                                    }
                                                    .onPreviewKeyEvent { ev ->
                                                        if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                                        pendingAlbum = -1; pendingAlbumSeenLoading = false
                                                        when (ev.key) {
                                                            Key.DirectionLeft -> if (idx > 0) focusAlbum(idx - 1) else twoColumn && moveFocusToLeftActions()
                                                            Key.DirectionRight -> {
                                                                if (idx < albums.lastIndex) focusAlbum(idx + 1)
                                                                else if (showMoreAlbumSleeve) focusMoreAlbumSleeve()
                                                                true
                                                            }
                                                            Key.DirectionUp ->
                                                                if (showAllAlbumsLink) runCatching { allAlbumsLinkFocus.requestFocus() }.getOrDefault(false)
                                                                else focusPreviewSong(previewSongs.lastIndex)
                                                            else -> false
                                                        }
                                                    },
                                                compact = stacked || short,
                                                onLongPress = { plugin?.let { onShowSubjectMenu(it, "album", album, cardFocus) } },
                                                onClick = { plugin?.let { openBrowse(it, album, "album", originFocus = key) } },
                                            )
                                        }
                                        if (showMoreAlbumSleeve) {
                                            item(key = "artist-more-albums-sleeve") {
                                                MoreAlbumsSleeveCard(
                                                    onClick = ::requestAppendAlbums,
                                                    label = if (albumAppendFailed) "重试加载" else "更多专辑",
                                                    loading = browseAlbumLoading,
                                                    compact = stacked || short,
                                                    modifier = Modifier
                                                        .width(tileWidth)
                                                        .focusRequester(moreSleeveFocus)
                                                        .onPreviewKeyEvent { ev ->
                                                            if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                                            when (ev.key) {
                                                                Key.DirectionLeft -> focusAlbum(albums.lastIndex)
                                                                Key.DirectionRight -> { if (!browseAlbumLoading && browseAlbumMore) requestAppendAlbums(); true }
                                                                Key.DirectionUp ->
                                                                    if (showAllAlbumsLink) runCatching { allAlbumsLinkFocus.requestFocus() }.getOrDefault(false)
                                                                    else focusPreviewSong(previewSongs.lastIndex)
                                                                else -> false
                                                            }
                                                        },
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
        }
    }

    Box(modifier.fillMaxSize()) {
        if (browseLoading && songs.isEmpty() && albums.isEmpty()) {
            Box(Modifier.size(0.dp).focusAnchor(shellFocus.detailLoadingFocus).focusProperties { up = navTabFocus }.focusable())
        }
        if (stacked) {
            Column(Modifier.fillMaxSize()) {
                if (hasDock) {
                    DetailFloatingTopBar(
                        onBack = ::leaveBrowse, showNowPlaying = false, onOpenPlayer = openPlayerNow,
                        originLabel = originLabel, upFocus = navTabFocus,
                    )
                }
                CompositionLocalProvider(LocalBringIntoViewSpec provides edgeReveal, LocalFocusRevealInScroll provides true) {
                    LazyColumn(
                        state = songList,
                        modifier = Modifier.weight(1f).fillMaxWidth().viewportScrollFade(songList),
                        contentPadding = PaddingValues(bottom = bottomPad),
                    ) {
                        item(key = "artist-identity-stacked") { artistIdentityBlock(false) }
                        appendRightSections(false)
                    }
                }
            }
        } else {
            val gutterWidth = (viewport.pageBodyWidth * 0.065f).coerceIn(20.dp, 56.dp)
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(if (short) 0.34f else 0.32f).fillMaxHeight().padding(top = if (short) 2.dp else 4.dp)) {
                    artistIdentityBlock(true)
                }
                Spacer(Modifier.width(gutterWidth))
                CompositionLocalProvider(LocalBringIntoViewSpec provides edgeReveal, LocalFocusRevealInScroll provides true) {
                    LazyColumn(
                        state = songList,
                        modifier = Modifier.weight(if (short) 0.66f else 0.68f).fillMaxHeight().viewportScrollFade(songList),
                        contentPadding = PaddingValues(top = if (short) 2.dp else 4.dp, bottom = bottomPad, end = 6.dp),
                    ) {
                        appendRightSections(true)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun MainActivity.ArtistWorksSubViewContent(
    subView: ArtistWorksSubView,
    artistName: String,
    originLabel: String,
    hasDock: Boolean,
    stacked: Boolean,
    short: Boolean,
    compactActions: Boolean,
    showDuration: Boolean,
    bottomPad: Dp,
    playLabel: String,
    playDesc: String,
    songs: List<Song>,
    albums: List<JSONObject>,
    songKeys: List<String>,
    albumKeys: List<String>,
    favoriteKeys: Set<String>,
    mvCapableIds: Set<String>,
    plugin: Plugin?,
    songAppendFailed: Boolean,
    albumAppendFailed: Boolean,
    showMoreAlbumSleeve: Boolean,
    navTabFocus: FocusRequester,
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    pageScope: CoroutineScope,
    onBack: () -> Unit,
    onOpenPlayer: () -> Unit,
    onPlayAll: (Boolean) -> Unit,
    onShowSubjectMenu: (Plugin, String, JSONObject, FocusRequester) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val inTouchMode = rememberInTouchMode()
    val listState = remember(browseGeneration, browsePluginId, subView) { LazyListState() }
    val edgeReveal = rememberEdgeBringIntoViewSpec(12.dp)
    val playFocus = remember(browseGeneration, subView) { FocusRequester() }
    val moreSleeveFocus = remember(browseGeneration, subView) { FocusRequester() }
    var pendingSongAppendFrom by remember(browseGeneration, subView) { mutableIntStateOf(-1) }
    var pendingSongSeenLoading by remember(browseGeneration, subView) { mutableStateOf(false) }
    var pendingAlbumAppendFrom by remember(browseGeneration, subView) { mutableIntStateOf(-1) }
    var pendingAlbumSeenLoading by remember(browseGeneration, subView) { mutableStateOf(false) }

    fun requestSubViewMoreSongs() {
        if (browseLoading || !browseMore) return
        pendingSongAppendFrom = songs.size
        pendingSongSeenLoading = false
        loadBrowse(append = true)
    }

    fun requestSubViewMoreAlbums() {
        if (browseAlbumLoading) return
        pendingAlbumAppendFrom = albums.size
        pendingAlbumSeenLoading = false
        loadBrowseAlbums(append = true)
    }

    val firstSongFocus = songKeys.firstOrNull()?.let { shellFocus.trackFocus(it) }
    val headerDownMod = Modifier.onPreviewKeyEvent { ev ->
        if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionDown && firstSongFocus != null) {
            if (!runCatching { firstSongFocus.requestFocus() }.getOrDefault(false)) {
                pageScope.launch { firstSongFocus.requestAfterScroll { listState.scrollToItem(0) } }
            }
            true
        } else false
    }
    val playHeaderMod = Modifier
        .onFocusChanged { shellFocus.detailHeaderFocused = it.isFocused }
        .focusAnchor(shellFocus.detailHeaderFocus)
        .focusRequester(playFocus)
        .then(headerDownMod)
        .focusProperties { up = navTabFocus }
    val shuffleHeaderMod = headerDownMod.focusProperties { up = navTabFocus }

    val gridCols = when {
        viewport.pageBodyWidth < 360.dp -> 2
        viewport.isCompactBody -> 3
        viewport.isExpandedWidth -> 5
        else -> 4
    }

    LaunchedEffect(browseGeneration, subView) {
        val returnKey = pendingReturnFocus
        if (returnKey.isNotBlank()) {
            val targetRow = when {
                subView == ArtistWorksSubView.Albums && returnKey.startsWith("album:") ->
                    albumKeys.indexOf(returnKey).takeIf { it >= 0 }?.let { it / gridCols.coerceAtLeast(1) }
                subView == ArtistWorksSubView.Songs && returnKey.startsWith("song:") -> {
                    val raw = returnKey.removePrefix("song:")
                    songKeys.indexOf(raw).takeIf { it >= 0 } ?: songs.indexOfFirst { it.key == raw }.takeIf { it >= 0 }
                }
                else -> null
            }
            if (targetRow != null) runCatching { listState.scrollToItem(targetRow) }
            return@LaunchedEffect
        }
        if (inTouchMode) return@LaunchedEffect
        repeat(4) {
            withFrameNanos { }
            val focused = when (subView) {
                ArtistWorksSubView.Songs -> {
                    val firstKey = songKeys.firstOrNull()
                    if (firstKey != null) runCatching { shellFocus.trackFocus(firstKey).requestFocus() }.getOrDefault(false)
                    else runCatching { playFocus.requestFocus() }.getOrDefault(false)
                }
                ArtistWorksSubView.Albums ->
                    albumKeys.firstOrNull()?.let { runCatching { shellFocus.detailFocus(it).requestFocus() }.getOrDefault(false) } == true
            }
            if (focused) return@LaunchedEffect
        }
    }

    LaunchedEffect(browseLoading, songs.size, pendingSongAppendFrom) {
        if (subView != ArtistWorksSubView.Songs || pendingSongAppendFrom < 0) return@LaunchedEffect
        if (browseLoading) { pendingSongSeenLoading = true; return@LaunchedEffect }
        if (songs.size <= pendingSongAppendFrom && !pendingSongSeenLoading) return@LaunchedEffect
        val targetIdx = pendingSongAppendFrom.coerceAtMost(songs.lastIndex)
        pendingSongAppendFrom = -1
        pendingSongSeenLoading = false
        if (!inTouchMode && targetIdx in songs.indices) {
            val key = songKeys.getOrNull(targetIdx) ?: songs[targetIdx].key
            shellFocus.trackFocus(key).requestAfterScroll { listState.scrollToItem(targetIdx) }
        }
    }

    LaunchedEffect(browseAlbumLoading, albums.size, pendingAlbumAppendFrom) {
        if (subView != ArtistWorksSubView.Albums || pendingAlbumAppendFrom < 0) return@LaunchedEffect
        if (browseAlbumLoading) { pendingAlbumSeenLoading = true; return@LaunchedEffect }
        if (albums.size <= pendingAlbumAppendFrom && !pendingAlbumSeenLoading) return@LaunchedEffect
        val targetIdx = pendingAlbumAppendFrom.coerceAtMost(albums.lastIndex)
        pendingAlbumAppendFrom = -1
        pendingAlbumSeenLoading = false
        if (!inTouchMode && targetIdx in albums.indices) {
            val key = albumKeys.getOrNull(targetIdx) ?: return@LaunchedEffect
            shellFocus.detailFocus(key).requestAfterScroll { listState.scrollToItem(targetIdx / gridCols.coerceAtLeast(1)) }
        }
    }

    Column(modifier.fillMaxSize()) {
        if (hasDock) {
            DetailFloatingTopBar(onBack = onBack, showNowPlaying = false, onOpenPlayer = onOpenPlayer, originLabel = originLabel, upFocus = navTabFocus)
        }
        Row(
            Modifier.fillMaxWidth().padding(top = if (short) 2.dp else 4.dp, bottom = if (short) 8.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = (if (subView == ArtistWorksSubView.Albums) "专辑" else "歌曲") + " · $artistName",
                color = c.foreground,
                fontFamily = FontFamily.Serif,
                fontSize = if (stacked || short) 20.sp else 24.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (subView == ArtistWorksSubView.Songs && songs.isNotEmpty() && !stacked) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    DetailPrimaryPlayButton(
                        label = playLabel, contentDescription = playDesc, onClick = { onPlayAll(false) },
                        modifier = playHeaderMod, compact = true,
                    )
                    if (songs.size > 1) {
                        DetailCircleIconAction(
                            icon = "shuffle", description = if (browseMore) "随机播放全部歌曲" else "随机播放这 ${songs.size} 首歌",
                            onClick = { onPlayAll(true) },
                            modifier = shuffleHeaderMod, compact = true,
                        )
                    }
                }
            } else if (subView == ArtistWorksSubView.Albums && albums.isNotEmpty()) {
                Text("${albums.size}${if (browseAlbumMore) "+" else ""} 张", color = c.muted, fontSize = 13.sp, maxLines = 1)
            }
        }
        if (subView == ArtistWorksSubView.Songs && songs.isNotEmpty() && stacked) {
            FlowRow(
                Modifier.padding(bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                DetailPrimaryPlayButton(
                    label = playLabel, contentDescription = playDesc, onClick = { onPlayAll(false) },
                    modifier = playHeaderMod, compact = true,
                )
                if (songs.size > 1) {
                    DetailCircleIconAction(
                        icon = "shuffle", description = if (browseMore) "随机播放全部歌曲" else "随机播放这 ${songs.size} 首歌",
                        onClick = { onPlayAll(true) },
                        modifier = shuffleHeaderMod, compact = true,
                    )
                }
            }
        }

        CompositionLocalProvider(LocalBringIntoViewSpec provides edgeReveal, LocalFocusRevealInScroll provides true) {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth().viewportScrollFade(listState),
                contentPadding = PaddingValues(bottom = bottomPad, end = 4.dp),
            ) {
                if (subView == ArtistWorksSubView.Songs) {
                    itemsIndexed(songs, key = { idx, s -> songKeys.getOrNull(idx) ?: "${s.key}#$idx" }) { idx, song ->
                        val rowKey = songKeys.getOrNull(idx) ?: "${song.key}#$idx"
                        val rowFocus = shellFocus.trackFocus(rowKey)
                        shellFocus.detailCardFocus["song:$rowKey"] = rowFocus
                        DetailEditorialTrackRow(
                            song = song, index = idx, onClick = { playSingle(song) },
                            modifier = Modifier
                                .focusRequester(rowFocus)
                                .then(if (idx == 0) Modifier.focusProperties { up = playFocus } else Modifier),
                            current = queue.getOrNull(queueIndex)?.key == song.key,
                            showCover = true, showArtist = false, showDuration = showDuration, showDivider = false,
                            favorite = song.key in favoriteKeys, qualityTag = qualityTagOf(song), showMv = song.pluginId in mvCapableIds,
                            onFocus = { shellFocus.detailFocusMemory.value = rowFocus to idx },
                            onMore = { overlays.trackMenu = TrackMenuTarget(song, originFocus = "song:$rowKey") },
                            dense = true, showLongPressHintOnTvFocus = true, hideIndexOnCompact = true,
                        )
                    }
                    if (songAppendFailed) {
                        item(key = "works-songs-retry") {
                            DetailRetryRow("加载更多歌曲失败，重试", ::requestSubViewMoreSongs, Modifier.padding(top = 8.dp))
                        }
                    } else if (browseMore || browseLoading) {
                        item(key = "works-songs-more") {
                            Box(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 6.dp)) {
                                PrismAction(
                                    label = if (browseLoading) "正在加载…" else "继续加载歌曲",
                                    onClick = ::requestSubViewMoreSongs,
                                    modifier = Modifier
                                        .keepFocusVisible()
                                        .then(if (songs.isEmpty()) Modifier.focusAnchor(shellFocus.detailHeaderFocus).focusProperties { up = navTabFocus } else Modifier)
                                        .focusProperties { if (shellFocus.miniAnchor.attached) down = shellFocus.miniFocus }
                                        .alpha(if (!browseLoading) 1f else 0.6f),
                                    trailingIcon = if (!browseLoading) "chev" else null,
                                    compact = compactActions,
                                )
                            }
                        }
                    }
                } else {
                    appendArtistAlbumGridRows(
                        albums = albums, albumKeys = albumKeys, gridCols = gridCols, compact = stacked || short,
                        showMoreSleeve = showMoreAlbumSleeve, albumAppendFailed = albumAppendFailed, albumLoading = browseAlbumLoading,
                        anchorFirstCardToDetailHeader = true, twoColumn = false, moreSleeveFocus = moreSleeveFocus,
                        shellFocus = shellFocus, plugin = plugin,
                        onOpenAlbum = { p, alb, key -> openBrowse(p, alb, "album", originFocus = key) },
                        onShowSubjectMenu = onShowSubjectMenu, onRequestMoreAlbums = ::requestSubViewMoreAlbums,
                        onMoveFocusLeft = { false }, onAlbumFocused = {},
                    )
                }
            }
        }
    }
}
