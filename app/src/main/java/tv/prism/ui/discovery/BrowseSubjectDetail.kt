package tv.prism.ui.discovery

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import tv.prism.LoadingStatus
import tv.prism.MainActivity
import tv.prism.TrackMenuTarget
import tv.prism.library.LibraryState
import tv.prism.library.SavedSubject
import tv.prism.sources.Plugin
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.PrismOverlayState
import tv.prism.ui.PrismShellFocusState
import tv.prism.ui.ShellvonEasterEggDetailView
import tv.prism.ui.isShellvonEntity
import tv.prism.ui.qualityTagOf
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.FocusRowRevealSpec
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalMiniPlayerClearance
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismDetailHero
import tv.prism.ui.widgets.PrismSheetCard
import tv.prism.ui.widgets.PrismShelfHeader
import tv.prism.ui.widgets.PrismTrackHeader
import tv.prism.ui.widgets.PrismTrackRow
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberVerticalFocusSearch
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.resolveCollectionArtworks
import tv.prism.ui.widgets.revealFocusRow
import tv.prism.ui.widgets.uniqueComposeKeys
import tv.prism.ui.widgets.viewportScrollFade

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MainActivity.BrowseSubjectDetailView(
    columnScope: ColumnScope,
    item: JSONObject,
    allPlugins: List<Plugin>,
    libraryState: LibraryState,
    mvCapableIds: Set<String>,
    navTabFocus: FocusRequester,
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    pageScope: CoroutineScope,
    onResetDiscoveryRoot: () -> Unit,
    onOpenAppearanceSettings: () -> Unit,
    onOpenPhoneThemeHub: (FocusRequester?) -> Unit,
    onShowSubjectMenu: (Plugin, String, JSONObject, FocusRequester) -> Unit,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val inTouchMode = rememberInTouchMode()
    val latestInTouchMode by rememberUpdatedState(inTouchMode)
    val artistPlayAllFocus = remember(browseGeneration, browsePluginId) { FocusAnchor() }
    val firstSongFocus = remember(browseGeneration, browsePluginId) { FocusAnchor() }
    var browseMoreFocused by remember(browseGeneration, browsePluginId) { mutableStateOf(false) }
    var browseAppendFromCount by remember(browseGeneration, browsePluginId) { mutableIntStateOf(-1) }
    var browseCountAtMoreFocus by remember(browseGeneration, browsePluginId) { mutableIntStateOf(-1) }
    var pendingBrowseFocusIndex by remember(browseGeneration, browsePluginId) { mutableIntStateOf(-1) }
    val showBrowseMore =
        browseMore || browseMoreFocused || browseAppendFromCount >= 0 || pendingBrowseFocusIndex >= 0

    fun focusSongSection(index: Int, target: FocusAnchor) {
        if (target.requestIfAttached()) return
        pageScope.launch {
            shellFocus.browseSongListState.scrollToItem(index)
            repeat(4) {
                withFrameNanos { }
                if (target.requestIfAttached()) return@launch
            }
        }
    }

    val sourceName = allPlugins.firstOrNull { it.id == browsePluginId }?.displayName.orEmpty()
    val eyebrow = when (browseKind) {
        "artist" -> "歌手"
        "album" -> "专辑"
        else -> "推荐歌单"
    }
    val artwork = browseInfo?.optString("artwork").orEmpty()
        .ifBlank { item.optString("artwork") }
        .ifBlank {
            if (browseKind == "artist") {
                browseInfo?.optString("avatar").orEmpty().ifBlank { item.optString("avatar") }
            } else {
                ""
            }
        }
    val publish = browseInfo?.optString("publishDate").orEmpty().ifBlank {
        browseInfo?.optLong("publishTime", 0L)?.takeIf { it > 0 }
            ?.let { SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date(it)) }.orEmpty()
    }.ifBlank {
        item.optString("publishDate").ifBlank { item.optString("date") }.ifBlank { item.optString("description") }
    }
    val subjectMeta = buildList {
        fun count(key: String) = listOf(browseInfo?.optLong(key, 0L) ?: 0L, item.optLong(key, 0L)).firstOrNull { it > 0 }
        when (browseKind) {
            "artist" -> {
                count("fans")?.let { add("$it 粉丝") }
                count("worksNum")?.let { add("$it 首作品") }
                if (browseSongs.isNotEmpty()) add("${browseSongs.size} 首热门")
                if (browseAlbums.isNotEmpty()) {
                    add(if (browseAlbumMore) "${browseAlbums.size}+ 张专辑" else "${browseAlbums.size} 张专辑")
                }
            }
            "album" -> {
                item.optString("artist").takeIf { it.isNotBlank() }?.let(::add)
                if (publish.isNotBlank()) add(publish)
                browseInfo?.optString("company").orEmpty().takeIf { it.isNotBlank() }?.let(::add)
            }
            else -> if (browseSongs.isNotEmpty()) add("${browseSongs.size} 首")
        }
        if (sourceName.isNotBlank()) add(sourceName)
    }.joinToString(" · ")
    val description = browseInfo?.optString("description").orEmpty().ifBlank {
        if (browseKind == "artist") "" else item.optString("description")
    }
    val libraryFavoriteKeys = remember(libraryState.favorites) {
        libraryState.favorites.mapTo(HashSet()) { it.key }
    }
    var albumRowFocused by remember(browseGeneration) { mutableStateOf(false) }
    var focusedAlbumIndex by remember(browseGeneration) { mutableIntStateOf(-1) }
    var albumPagingIndex by remember(browseGeneration) { mutableStateOf<Int?>(null) }
    val moreAlbumFocus = remember { FocusRequester() }
    var heroActionsFocused by remember(browseGeneration) { mutableStateOf(false) }
    var lastAlbumFocus by remember(browseGeneration, browsePluginId) {
        mutableStateOf<Pair<String, Int>?>(null)
    }
    val pendingAlbumIndex = albumPagingIndex
    LaunchedEffect(browseAlbums.size, browseAlbumLoading, browseAlbumMore, pendingAlbumIndex) {
        val index = pendingAlbumIndex ?: return@LaunchedEffect
        if (browseAlbumLoading) return@LaunchedEffect
        if (!latestInTouchMode && browseAlbums.size == index && !browseAlbumMore && focusedAlbumIndex == index) {
            val previous = browseAlbums.lastIndex
            if (previous >= 0) {
                val prevId = browseAlbums[previous].optString("id")
                shellFocus.detailFocus("album:$browsePluginId:$prevId")
                    .requestAfterScroll { shellFocus.browseAlbumRowState.scrollToItem(previous) }
            }
        }
        albumPagingIndex = null
    }
    val edgeReveal = rememberEdgeBringIntoViewSpec(12.dp)
    val hasArtistAlbumsShelf = browseKind == "artist" && browseAlbums.isNotEmpty()
    val detailReveal = remember(edgeReveal, browseGeneration, hasArtistAlbumsShelf) {
        if (hasArtistAlbumsShelf) {
            FocusRowRevealSpec(edgeReveal) { albumRowFocused || heroActionsFocused }
        } else {
            edgeReveal
        }
    }
    val detailMotion = LocalAuraMotion.current

    fun focusAlbumShelf(): Boolean {
        if (browseAlbums.isEmpty()) return false
        val idx = lastAlbumFocus?.let { (id, oldIdx) ->
            browseAlbums.indexOfFirst { it.optString("id") == id }
                .takeIf { it >= 0 } ?: oldIdx
        }?.coerceIn(0, browseAlbums.lastIndex) ?: 0
        val albumId = browseAlbums[idx].optString("id")
        val target = shellFocus.detailFocus("album:$browsePluginId:$albumId")
        if (runCatching { target.requestFocus() }.getOrDefault(false)) return true
        pageScope.launch {
            shellFocus.browseSongListState.revealFocusRow(2, detailMotion)
            target.requestAfterScroll { shellFocus.browseAlbumRowState.scrollToItem(idx) }
        }
        return true
    }

    fun focusDetailHeroTop() {
        pageScope.launch {
            if (detailMotion) shellFocus.browseSongListState.animateScrollToItem(0)
            else shellFocus.browseSongListState.scrollToItem(0)
            repeat(6) {
                if (shellFocus.detailHeaderFocus.requestIfAttached()) return@launch
                withFrameNanos { }
            }
            navTabFocus.requestFocus()
        }
    }

    LaunchedEffect(heroActionsFocused) {
        if (heroActionsFocused) {
            if (detailMotion) shellFocus.browseSongListState.animateScrollToItem(0)
            else shellFocus.browseSongListState.scrollToItem(0)
        }
    }

    val songs = browseSongs
    val albums = browseAlbums
    val browseSongKeys = remember(songs) { uniqueComposeKeys(songs) { it.key } }
    val browseAlbumKeys = remember(albums, browsePluginId) {
        uniqueComposeKeys(albums) { "album:$browsePluginId:${it.optString("id")}" }
    }

    suspend fun focusBrowseSongAt(rawIndex: Int): Boolean {
        if (browseSongs.isEmpty()) return shellFocus.detailHeaderFocus.requestIfAttached()
        val idx = rawIndex.coerceIn(0, browseSongs.lastIndex)
        val rowIdx = detailSongRowOffset() + idx
        val rowKey = browseSongKeys.getOrNull(idx) ?: browseSongs[idx].key
        fun targetRequester(): FocusRequester = shellFocus.trackFocus(rowKey)
        repeat(4) {
            if (runCatching { targetRequester().requestFocus() }.getOrDefault(false)) {
                shellFocus.browseSongListState.revealFocusRow(rowIdx, detailMotion)
                return true
            }
            withFrameNanos { }
        }
        shellFocus.browseSongListState.revealFocusRow(rowIdx, false)
        repeat(8) {
            withFrameNanos { }
            if (runCatching { targetRequester().requestFocus() }.getOrDefault(false)) {
                shellFocus.browseSongListState.revealFocusRow(rowIdx, false)
                return true
            }
        }
        return false
    }

    LaunchedEffect(browseAppendFromCount, browseCountAtMoreFocus, browseSongs.size, browseLoading, browseMore, browseMoreFocused) {
        val baseline =
            if (browseAppendFromCount >= 0) browseAppendFromCount
            else if (browseMoreFocused) browseCountAtMoreFocus
            else -1
        if (baseline >= 0 && browseSongs.size > baseline) {
            pendingBrowseFocusIndex = baseline
            browseAppendFromCount = -1
            browseCountAtMoreFocus = -1
        } else if (
            !browseLoading &&
            ((browseAppendFromCount >= 0 && browseSongs.size <= browseAppendFromCount) ||
                (!browseMore && browseMoreFocused && pendingBrowseFocusIndex < 0))
        ) {
            pendingBrowseFocusIndex = (browseSongs.size - 1).coerceAtLeast(0)
            browseAppendFromCount = -1
            browseCountAtMoreFocus = -1
        }
    }

    LaunchedEffect(pendingBrowseFocusIndex, playerOpen) {
        val target = pendingBrowseFocusIndex
        if (target < 0 || playerOpen) return@LaunchedEffect
        try {
            if (!latestInTouchMode) {
                focusBrowseSongAt(target)
            }
        } finally {
            if (pendingBrowseFocusIndex == target) {
                pendingBrowseFocusIndex = -1
                browseMoreFocused = false
            }
        }
    }

    LaunchedEffect(albumRowFocused) {
        if (albumRowFocused) {
            withFrameNanos { }
            shellFocus.browseSongListState.revealFocusRow(2, detailMotion)
        }
    }

    val isEasterEgg = isShellvonEntity(browsePluginId, browseKind, item)
    if (isEasterEgg) {
        ShellvonEasterEggDetailView(
            modifier = with(columnScope) { Modifier.weight(1f).fillMaxWidth() },
            title = browseTitle,
            theme = theme,
            customThemeUnlocked = customThemeUnlocked,
            customThemeHue = customThemeHue,
            hasQueue = queue.isNotEmpty(),
            navTabFocus = navTabFocus,
            shellFocus = shellFocus,
            pageScope = pageScope,
            onBack = ::leaveBrowse,
            onUnlockCustomTheme = { unlockCustomTheme(applyNow = it) },
            onUpdatePreference = ::updatePreference,
            onOpenAppearanceSettings = onOpenAppearanceSettings,
            onOpenPhoneThemeHub = onOpenPhoneThemeHub,
        )
        return
    }
    val showBrowseDuration = !viewport.isCompactBody && songs.any { it.durationSeconds > 0 }
    val browseBottomPad = maxOf(16.dp, LocalMiniPlayerClearance.current)
    CompositionLocalProvider(
        LocalBringIntoViewSpec provides detailReveal,
        LocalFocusRevealInScroll provides true,
    ) {
        if (browseLoading && browseSongs.isEmpty()) {
            Box(
                Modifier.size(0.dp)
                    .focusAnchor(shellFocus.detailLoadingFocus)
                    .focusProperties { up = navTabFocus }
                    .focusable(),
            )
        }
        LazyColumn(
            state = shellFocus.browseSongListState,
            modifier = with(columnScope) { Modifier.weight(1f).viewportScrollFade(shellFocus.browseSongListState) },
            contentPadding = PaddingValues(bottom = browseBottomPad),
        ) {
            item {
                val heroArtworks = remember(artwork, browseSongs, browseKind) {
                    if (browseKind == "artist") emptyList()
                    else resolveCollectionArtworks(artwork, browseSongs)
                }
                PrismDetailHero(
                    title = browseTitle,
                    eyebrow = eyebrow,
                    meta = subjectMeta,
                    description = description,
                    artwork = artwork,
                    collageArtworks = heroArtworks,
                    portrait = browseKind == "artist",
                    onBack = ::leaveBrowse,
                    onActionsFocusChanged = { heroActionsFocused = it },
                    modifier = Modifier.padding(bottom = 20.dp),
                ) {
                    val saved = libraryState.subjects.any { it.key == SavedSubject(browsePluginId, browseKind, item).key }
                    val heroUp = Modifier.focusProperties { up = navTabFocus }
                        .onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown &&
                                browseKind == "artist" && browseAlbums.isNotEmpty()
                            ) {
                                focusAlbumShelf()
                            } else {
                                false
                            }
                        }
                    val playAllInHero = browseSongs.isNotEmpty()
                    val fromPlayer = browseStack.any { it.playerOpen }
                    val actionEdge = heroUp.focusProperties { canFocus = !browseLoading }
                    val primaryEdge = actionEdge.onFocusChanged { shellFocus.detailHeaderFocused = it.isFocused }
                    if (playAllInHero) {
                        PrismAction(
                            "播放全部",
                            { playCollection(browseSongs.toList()) },
                            primaryEdge.focusAnchor(shellFocus.detailHeaderFocus),
                            primary = true,
                            icon = "play",
                        )
                        PrismAction(
                            "随机播放",
                            { playCollection(browseSongs.toList(), shuffle = true) },
                            actionEdge,
                            icon = "shuffle",
                        )
                    }
                    PrismAction(
                        if (saved) "已收藏" else "收藏",
                        { toggleSubject(browsePluginId, browseKind, item, sourceName) },
                        if (!playAllInHero && !browseLoading) primaryEdge.focusAnchor(shellFocus.detailHeaderFocus) else actionEdge,
                        icon = if (saved) "heartFilled" else "heart",
                    )
                    if (fromPlayer) {
                        PrismAction("发现主页", { onResetDiscoveryRoot() }, actionEdge, icon = "compass")
                    }
                    if (!playAllInHero && !fromPlayer && queue.isNotEmpty()) {
                        val openPlayerFocus = remember { FocusRequester() }
                        PrismAction(
                            "打开播放器",
                            {
                                overlays.playerOrigin = page to openPlayerFocus
                                playerOpen = true
                            },
                            actionEdge.focusRequester(openPlayerFocus),
                        )
                    }
                }
            }
            if (browseKind == "artist" && (browseAlbums.isNotEmpty() || browseAlbumStatus.isNotBlank())) {
                item { PrismShelfHeader("专辑", browseAlbums.size.takeIf { it > 0 }, "", {}, countUnit = "张") }
                if (browseAlbums.isEmpty()) {
                    item { LoadingStatus(browseAlbumStatus, 13) }
                } else {
                    item {
                        val firstTrackRequester = browseSongKeys.firstOrNull()?.let { shellFocus.trackFocus(it) }
                        val (albumLayout, focusAlbumExit) = rememberVerticalFocusSearch()
                        val albumNavigation = albumLayout.onPreviewKeyEvent { event ->
                            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (event.key) {
                                Key.DirectionUp -> {
                                    focusDetailHeroTop()
                                    true
                                }
                                Key.DirectionDown -> {
                                    val movedToPlayAll = browseKind == "artist" && browseSongs.isNotEmpty() &&
                                        focusAlbumExit(event.key) { artistPlayAllFocus.requester }
                                    movedToPlayAll || focusAlbumExit(event.key) { firstTrackRequester }
                                }
                                else -> false
                            }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            CompositionLocalProvider(
                                LocalBringIntoViewSpec provides edgeReveal,
                                LocalFocusRevealInScroll provides true,
                            ) {
                                LazyRow(
                                    albumNavigation.onFocusChanged {
                                        albumRowFocused = it.hasFocus
                                        if (!it.hasFocus) focusedAlbumIndex = -1
                                    }.focusGroup(),
                                    state = shellFocus.browseAlbumRowState,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp),
                                ) {
                                    // Match RecommendationShelf paging: the first newly loaded album takes
                                    // the trailing paging card's exact slot so focus lands on it cleanly.
                                    val showMoreAlbums = browseAlbumMore || albumPagingIndex == albums.size
                                    items(
                                        albums.size + if (showMoreAlbums) 1 else 0,
                                        key = { albumIndex ->
                                            browseAlbumKeys.getOrNull(albumIndex) ?: "more-albums"
                                        },
                                    ) { albumIndex ->
                                        val album = albums.getOrNull(albumIndex)
                                        val albumId = album?.optString("id").orEmpty()
                                        val albumKey = browseAlbumKeys.getOrNull(albumIndex)
                                            ?: "album:$browsePluginId:$albumId#$albumIndex"
                                        val cardFocus = if (album != null) {
                                            shellFocus.detailFocus(albumKey)
                                        } else {
                                            moreAlbumFocus
                                        }
                                        val loadingMore = album == null && browseAlbumLoading
                                        val albumMeta = if (album != null) {
                                            listOf(
                                                album.optString("artist"),
                                                album.optString("publishDate").ifBlank { album.optString("date") }.ifBlank { album.optString("description") },
                                                listOf(album.optInt("worksNum", 0), album.optInt("size", 0)).firstOrNull { it > 0 }?.let { "$it 首" }.orEmpty(),
                                            ).filter { it.isNotBlank() }.joinToString(" · ")
                                        } else if (loadingMore) " " else "继续浏览"
                                        PrismSheetCard(
                                            title = album?.optString("title")?.ifBlank { album.optString("name").ifBlank { "未知专辑" } }
                                                ?: if (loadingMore) "正在加载…" else "更多专辑",
                                            artwork = album?.optString("artwork").orEmpty(),
                                            subtitle = albumMeta,
                                            modifier = Modifier.focusRequester(cardFocus)
                                                .focusProperties {
                                                    if (album == null) right = FocusRequester.Cancel
                                                },
                                            onLongPress = {
                                                if (album != null) {
                                                    allPlugins.firstOrNull { it.id == browsePluginId }?.let {
                                                        onShowSubjectMenu(it, "album", album, cardFocus)
                                                    }
                                                }
                                            },
                                            shelfFocused = focusedAlbumIndex == albumIndex,
                                            onShelfFocusChanged = { focused ->
                                                if (focused) {
                                                    focusedAlbumIndex = albumIndex
                                                    if (album != null) lastAlbumFocus = albumId to albumIndex
                                                } else if (focusedAlbumIndex == albumIndex) {
                                                    focusedAlbumIndex = -1
                                                }
                                            },
                                            artworkIcon = if (album == null) "chevR" else null,
                                        ) {
                                            if (album != null) {
                                                allPlugins.firstOrNull { it.id == browsePluginId }?.let { openBrowse(it, album, "album") }
                                            } else if (!browseAlbumLoading && browseAlbumMore) {
                                                albumPagingIndex = albumIndex
                                                loadBrowseAlbums(append = true)
                                            }
                                        }
                                    }
                                }
                            }
                            if (browseAlbumStatus.isNotBlank()) {
                                Text(browseAlbumStatus, color = c.muted, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
            item {
                Column(Modifier.fillMaxWidth()) {
                    PrismShelfHeader(
                        if (browseKind == "artist") "热门歌曲" else "歌曲",
                        browseSongs.size.takeIf { it > 0 },
                        if (browseKind == "artist" && browseSongs.isNotEmpty()) "播放全部" else "",
                        { if (browseSongs.isNotEmpty()) playCollection(browseSongs.toList()) },
                        actionIcon = "play",
                        primaryAction = true,
                        actionEdges = Modifier.focusAnchor(artistPlayAllFocus)
                            .focusProperties {
                                if (browseAlbums.isEmpty()) {
                                    up = if (shellFocus.detailHeaderFocus.attached) shellFocus.detailHeaderFocus.requester else navTabFocus
                                }
                            }
                            .onPreviewKeyEvent { event ->
                                if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
                                    focusSongSection(detailSongRowOffset(), firstSongFocus)
                                    true
                                } else if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp) {
                                    if (browseAlbums.isNotEmpty()) focusAlbumShelf()
                                    else {
                                        focusDetailHeroTop()
                                        true
                                    }
                                } else {
                                    false
                                }
                            },
                    )
                    if (songs.isNotEmpty() && !viewport.isCompactBody) {
                        Spacer(Modifier.height(6.dp))
                        PrismTrackHeader(showAlbum = browseKind != "album", showDuration = showBrowseDuration)
                        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line.copy(alpha = .45f)))
                    }
                }
            }
            if (songs.isEmpty() && browseStatus.isNotBlank()) {
                item { LoadingStatus(browseStatus, 13) }
            }
            itemsIndexed(songs, key = { index, song -> browseSongKeys.getOrNull(index) ?: "${song.key}#$index" }) { index, song ->
                val rowKey = browseSongKeys.getOrNull(index) ?: "${song.key}#$index"
                val rowFocus = shellFocus.trackFocus(rowKey)
                shellFocus.detailCardFocus["song:$rowKey"] = rowFocus
                PrismTrackRow(
                    song,
                    index,
                    { playSingle(song) },
                    showAlbum = browseKind != "album",
                    modifier = Modifier.focusRequester(rowFocus).then(
                        if (index == 0) {
                            Modifier.focusAnchor(firstSongFocus)
                                .onPreviewKeyEvent { event ->
                                    if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp) {
                                        if (browseKind == "artist") {
                                            focusSongSection(detailSongRowOffset() - 1, artistPlayAllFocus)
                                            true
                                        } else if (browseAlbums.isEmpty()) {
                                            focusDetailHeroTop()
                                            true
                                        } else {
                                            false
                                        }
                                    } else {
                                        false
                                    }
                                }
                                .focusProperties {
                                    if (browseKind != "artist" && browseAlbums.isEmpty()) {
                                        up = if (shellFocus.detailHeaderFocus.attached) shellFocus.detailHeaderFocus.requester else navTabFocus
                                    }
                                }
                        } else {
                            Modifier
                        }
                    ),
                    current = queue.getOrNull(queueIndex)?.key == song.key,
                    qualityTag = qualityTagOf(song),
                    showMv = song.pluginId in mvCapableIds,
                    favorite = song.key in libraryFavoriteKeys,
                    showDuration = showBrowseDuration,
                    onFocus = {
                        shellFocus.detailFocusMemory.value = rowFocus to (detailSongRowOffset() + index)
                        if (index == browseSongs.lastIndex && browseMore && !browseLoading) loadBrowse(true)
                    },
                    onLongPress = { overlays.trackMenu = TrackMenuTarget(song, originFocus = "song:$rowKey") },
                )
            }
            if (browseLoading && browseSongs.isNotEmpty()) {
                item {
                    Text("正在加载更多…", color = c.muted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
                }
            }
            if (showBrowseMore) {
                item(key = "browse-more") {
                    PrismAction(
                        if (browseLoading) "正在加载…" else if (browseMore) "加载更多" else "已加载全部",
                        {
                            if (!browseLoading && browseMore) {
                                browseAppendFromCount = browseSongs.size
                                loadBrowse(true)
                            }
                        },
                        Modifier.keepFocusVisible()
                            .alpha(if (browseMore && !browseLoading) 1f else .6f)
                            .onFocusChanged {
                                browseMoreFocused = it.isFocused
                                if (it.isFocused) {
                                    if (browseCountAtMoreFocus < 0) browseCountAtMoreFocus = browseSongs.size
                                } else if (!browseLoading && browseAppendFromCount < 0 && pendingBrowseFocusIndex < 0) {
                                    browseCountAtMoreFocus = -1
                                }
                            }
                            .onPreviewKeyEvent { event ->
                                if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp && browseSongs.isNotEmpty()) {
                                    browseAppendFromCount = -1
                                    browseCountAtMoreFocus = -1
                                    pendingBrowseFocusIndex = -1
                                    pageScope.launch { focusBrowseSongAt(browseSongs.lastIndex) }
                                    true
                                } else {
                                    false
                                }
                            }
                            .focusProperties { down = shellFocus.miniFocus },
                        enabled = true,
                    )
                }
            }
        }
    }
}
