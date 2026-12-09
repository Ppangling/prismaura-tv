package tv.prism.ui.discovery

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.*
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
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import androidx.tv.material3.Text
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import org.json.JSONObject
import tv.prism.CardFocusRow
import tv.prism.LoadingStatus
import tv.prism.MainActivity
import tv.prism.TrackMenuTarget
import tv.prism.library.LibraryState
import tv.prism.library.SavedSubject
import tv.prism.library.Song
import tv.prism.sources.Plugin
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.PrismOverlayState
import tv.prism.ui.PrismShellFocusState
import tv.prism.ui.qualityTagOf
import tv.prism.ui.widgets.*

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MainActivity.DiscoverTabHost(
    allPlugins: List<Plugin>,
    recommendationSource: Plugin?,
    chartSource: Plugin?,
    artistSeeds: List<Song>,
    savedArtists: List<SavedSubject>,
    savedAlbums: List<SavedSubject>,
    discoverChartsOffset: Int,
    discoverChartCols: Int,
    libraryState: LibraryState,
    mvCapableIds: Set<String>,
    navTabFocus: FocusRequester,
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    pageScope: CoroutineScope,
    onResetDiscoveryRoot: () -> Unit,
    onCloseChartDetail: () -> Unit,
    onClearHomeChartOrigin: () -> Unit,
    onOpenAppearanceSettings: () -> Unit,
    onOpenPhoneThemeHub: (FocusRequester?) -> Unit,
    onShowSubjectMenu: (Plugin, String, JSONObject, FocusRequester) -> Unit,
    onOpenSubject: (Song, String, String, Boolean) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        val selectedChart = discoverySession.chartSelection
        val headUp = Modifier.focusProperties { up = navTabFocus }
        val item = browseItem
        if (item != null) {
            BrowseSubjectDetailView(
                columnScope = this,
                item = item,
                allPlugins = allPlugins,
                libraryState = libraryState,
                mvCapableIds = mvCapableIds,
                navTabFocus = navTabFocus,
                shellFocus = shellFocus,
                overlays = overlays,
                pageScope = pageScope,
                onResetDiscoveryRoot = onResetDiscoveryRoot,
                onOpenAppearanceSettings = onOpenAppearanceSettings,
                onOpenPhoneThemeHub = onOpenPhoneThemeHub,
                onShowSubjectMenu = onShowSubjectMenu,
            )
        } else if (selectedChart != null) {
            ChartDetailView(
                selectedChart = selectedChart,
                libraryState = libraryState,
                mvCapableIds = mvCapableIds,
                headUp = headUp,
                navTabFocus = navTabFocus,
                shellFocus = shellFocus,
                overlays = overlays,
                onCloseChartDetail = onCloseChartDetail,
            )
        } else {
            DiscoverShelvesView(
                allPlugins = allPlugins,
                recommendationSource = recommendationSource,
                chartSource = chartSource,
                artistSeeds = artistSeeds,
                savedArtists = savedArtists,
                savedAlbums = savedAlbums,
                discoverChartsOffset = discoverChartsOffset,
                discoverChartCols = discoverChartCols,
                navTabFocus = navTabFocus,
                shellFocus = shellFocus,
                overlays = overlays,
                onClearHomeChartOrigin = onClearHomeChartOrigin,
                onShowSubjectMenu = onShowSubjectMenu,
                onOpenSubject = onOpenSubject,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MainActivity.BrowseSubjectDetailView(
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
        "artist" -> "ARTIST / 歌手"
        "album" -> "ALBUM / 专辑"
        else -> "PLAYLIST / 歌单"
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
        if (browseAlbums.size == index && !browseAlbumMore && focusedAlbumIndex == index) {
            val previous = browseAlbums.lastIndex
            if (previous >= 0) {
                val prevId = browseAlbums[previous].optString("id")
                shellFocus.detailFocus("album:$browsePluginId:$prevId")
                    .requestAfterScroll { shellFocus.browseAlbumRowState.scrollToItem(previous) }
            }
        }
        albumPagingIndex = null
    }
    val detailDefaultReveal = LocalBringIntoViewSpec.current
    val detailReveal = remember(detailDefaultReveal, browseGeneration) {
        FocusRowRevealSpec(detailDefaultReveal) { albumRowFocused || heroActionsFocused }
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
            focusBrowseSongAt(target)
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

    val isEasterEgg = tv.prism.ui.isShellvonEntity(browsePluginId, browseKind, item)
    if (isEasterEgg) {
        val easterEggGreeting = remember { tv.prism.ui.shellvonGreeting() }
        val isCustomActive = customThemeUnlocked && theme == tv.prism.ui.CUSTOM_THEME_ID
        val phoneActionFocus = remember { FocusRequester() }
        val actionLabel = when {
            !customThemeUnlocked -> "解锁「私藏配色」"
            !isCustomActive -> "启用「私藏配色」"
            else -> "换个配色 · ${tv.prism.ui.customHueName(customThemeHue)}"
        }
        Box(
            with(columnScope) { Modifier.weight(1f).fillMaxWidth() }.padding(bottom = 44.dp),
            contentAlignment = androidx.compose.ui.Alignment.Center,
        ) {
            PrismDetailHero(
                title = browseTitle,
                eyebrow = "EASTER EGG / 隐藏彩蛋",
                meta = "富贵与阿刁的铲屎官",
                description = easterEggGreeting,
                artwork = "",
                portrait = true,
                customAvatar = { tv.prism.ui.ShellvonAvatar(Modifier.fillMaxSize()) },
                onBack = ::leaveBrowse,
                onActionsFocusChanged = {
                    heroActionsFocused = it
                    shellFocus.detailHeaderFocused = it
                },
            ) {
                val upToNav = Modifier.focusProperties { up = navTabFocus }
                PrismAction(
                    actionLabel,
                    {
                        if (!customThemeUnlocked) {
                            unlockCustomTheme(applyNow = true)
                        } else if (!isCustomActive) {
                            updatePreference("theme", tv.prism.ui.CUSTOM_THEME_ID)
                        } else {
                            val nextHue = tv.prism.ui.nextCustomHuePreset(customThemeHue)
                            updatePreference("customThemeHue", nextHue.toString())
                        }
                    },
                    upToNav.focusAnchor(shellFocus.detailHeaderFocus),
                    primary = true,
                    icon = if (isCustomActive) "refresh" else "palette",
                )
                if (customThemeUnlocked) {
                    PrismAction(
                        "外观设置",
                        onOpenAppearanceSettings,
                        upToNav,
                        icon = "settings",
                    )
                    PrismAction(
                        "手机调色",
                        { onOpenPhoneThemeHub(phoneActionFocus) },
                        upToNav.focusRequester(phoneActionFocus),
                        icon = "qr",
                    )
                }
            }
        }
        return
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides detailReveal) {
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
            modifier = with(columnScope) { Modifier.weight(1f) },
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
                        PrismAction("打开播放器", { playerOpen = true }, actionEdge)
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
                        val albumEdgeReveal = rememberEdgeBringIntoViewSpec(12.dp)
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            CompositionLocalProvider(LocalBringIntoViewSpec provides albumEdgeReveal) {
                                LazyRow(
                                    albumNavigation.onFocusChanged { albumRowFocused = it.hasFocus }.focusGroup(),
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
                        Modifier.alpha(if (browseMore && !browseLoading) 1f else .6f)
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

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun ColumnScope.ChartDetailView(
    selectedChart: JSONObject,
    libraryState: LibraryState,
    mvCapableIds: Set<String>,
    headUp: Modifier,
    navTabFocus: FocusRequester,
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    onCloseChartDetail: () -> Unit,
) {
    val activity = androidx.compose.ui.platform.LocalContext.current as MainActivity
    val isTv = LocalDeviceProfile.current.isTv
    PrismPageHead(selectedChart.optString("title").ifBlank { "榜单" }) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (activity.discoverySession.chartSongs.isNotEmpty()) {
                PrismAction(
                    "播放全部",
                    { activity.playCollection(activity.discoverySession.chartSongs) },
                    Modifier.focusAnchor(shellFocus.detailHeaderFocus).then(headUp),
                    primary = true,
                    icon = "play",
                )
                PrismAction(
                    "随机播放",
                    { activity.playCollection(activity.discoverySession.chartSongs, shuffle = true) },
                    headUp,
                    icon = "shuffle",
                )
            }
            if (!isTv) {
                PrismAction(
                    "返回",
                    onCloseChartDetail,
                    headUp,
                    icon = "back",
                )
            }
        }
    }
    if (activity.discoverySession.chartSongs.isEmpty()) {
        Box(
            Modifier.size(0.dp)
                .focusAnchor(shellFocus.detailLoadingFocus)
                .focusProperties { up = navTabFocus }
                .focusable(),
        )
        LoadingStatus(activity.discoverySession.chartDetailStatus, 13)
    } else {
        val chartFavoriteKeys = remember(libraryState.favorites) {
            libraryState.favorites.mapTo(HashSet()) { it.key }
        }
        val chartSongs = activity.discoverySession.chartSongs
        val chartSongKeys = remember(chartSongs) { uniqueComposeKeys(chartSongs) { it.key } }
        val revealSpec = rememberEdgeBringIntoViewSpec(12.dp)
        CompositionLocalProvider(
            LocalBringIntoViewSpec provides revealSpec,
            LocalFocusRevealInScroll provides true,
        ) {
            LazyColumn(
                state = shellFocus.chartSongListState,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(vertical = 6.dp),
            ) {
                itemsIndexed(chartSongs, key = { index, song -> chartSongKeys.getOrNull(index) ?: "${song.key}#$index" }) { index, song ->
                    val rowKey = chartSongKeys.getOrNull(index) ?: "${song.key}#$index"
                    val rowFocus = if (index == 0) shellFocus.discoverEntryFocus.requester else shellFocus.trackFocus(rowKey)
                    shellFocus.detailCardFocus["song:$rowKey"] = rowFocus
                    PrismTrackRow(
                        song,
                        index,
                        { activity.playSingle(song) },
                        modifier = if (index == 0) {
                            Modifier.focusAnchor(shellFocus.discoverEntryFocus).focusProperties {
                                if (shellFocus.detailHeaderFocus.attached) up = shellFocus.detailHeaderFocus.requester
                            }
                        } else {
                            Modifier.focusRequester(rowFocus)
                        },
                        current = activity.queue.getOrNull(activity.queueIndex)?.key == song.key,
                        qualityTag = qualityTagOf(song),
                        showMv = song.pluginId in mvCapableIds,
                        favorite = song.key in chartFavoriteKeys,
                        onFocus = { shellFocus.detailFocusMemory.value = rowFocus to index },
                        onLongPress = { overlays.trackMenu = TrackMenuTarget(song, originFocus = "song:$rowKey") },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ColumnScope.DiscoverShelvesView(
    allPlugins: List<Plugin>,
    recommendationSource: Plugin?,
    chartSource: Plugin?,
    artistSeeds: List<Song>,
    savedArtists: List<SavedSubject>,
    savedAlbums: List<SavedSubject>,
    discoverChartsOffset: Int,
    discoverChartCols: Int,
    navTabFocus: FocusRequester,
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    onClearHomeChartOrigin: () -> Unit,
    onShowSubjectMenu: (Plugin, String, JSONObject, FocusRequester) -> Unit,
    onOpenSubject: (Song, String, String, Boolean) -> Unit,
) {
    val activity = androidx.compose.ui.platform.LocalContext.current as MainActivity
    Box(Modifier.weight(1f).fillMaxWidth()) {
        val chartCols = discoverChartCols
        val focusScope = rememberCoroutineScope()
        val cardCoordinates = remember { mutableMapOf<FocusRequester, LayoutCoordinates>() }
        var focusedShelfCard by remember { mutableStateOf<FocusRequester?>(null) }
        var focusedDiscoverRow by remember { mutableStateOf<Int?>(null) }
        val discoverRowMemory = remember { mutableMapOf<Int, FocusRequester>() }
        val motion = LocalAuraMotion.current

        LaunchedEffect(focusedDiscoverRow) {
            val row = focusedDiscoverRow ?: return@LaunchedEffect
            withFrameNanos { }
            shellFocus.discoverListState.revealFocusRow(row, motion)
        }

        fun discoverRow(index: Int) = Modifier.onFocusChanged {
            if (it.hasFocus) focusedDiscoverRow = index
            else if (focusedDiscoverRow == index) focusedDiscoverRow = null
        }.focusGroup()

        fun trackCard(requester: FocusRequester, row: Int) = Modifier
            .onPlaced { cardCoordinates[requester] = it }
            .onFocusChanged { state ->
                if (state.isFocused) {
                    focusedShelfCard = requester
                    shellFocus.discoverFocusMemory.value = requester to row
                    discoverRowMemory[row] = requester
                } else if (focusedShelfCard === requester) {
                    focusedShelfCard = null
                }
            }

        fun centerX(requester: FocusRequester): Float? = cardCoordinates[requester]
            ?.takeIf { it.isAttached }?.let { it.positionInRoot().x + it.size.width / 2f }

        fun revealRecommendation(target: FocusAnchor, fallback: FocusAnchor) {
            focusScope.coroutineContext.cancelChildren()
            focusScope.launch {
                shellFocus.discoverListState.scrollToItem(0)
                repeat(4) { withFrameNanos { } }
                if (!target.requestIfAttached()) fallback.requestIfAttached()
            }
        }

        val belowUpReveals = Modifier.onPreviewKeyEvent { event ->
            if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp &&
                recommendationSource != null && activity.discoverySession.recommendations.isEmpty() &&
                !shellFocus.recommendEntryFocus.attached
            ) {
                revealRecommendation(shellFocus.recommendFirstCardFocus, shellFocus.recommendEntryFocus)
                true
            } else {
                false
            }
        }

        val artistsFirst = savedArtists.isNotEmpty()
        val recommendCards = if (recommendationSource != null) {
            activity.discoverySession.recommendations.map {
                shellFocus.detailFocus("recommend:${recommendationSource.id}:${it.optString("id")}")
            }
        } else {
            emptyList()
        }
        val seedCards = artistSeeds.map { shellFocus.detailFocus("seed:${it.key}") }
        val artistCards = savedArtists.map { shellFocus.detailFocus("${it.kind}:${it.pluginId}:${it.data.optString("id")}") }
        val albumCards = savedAlbums.map { shellFocus.detailFocus("${it.kind}:${it.pluginId}:${it.data.optString("id")}") }
        val chartCardRows = activity.discoverySession.charts.chunked(chartCols).map { group ->
            group.map { shellFocus.detailFocus("chart:${it.optString("id").ifBlank { it.optString("title") }}") }
        }
        val seedListRow = if (recommendationSource == null) 1 else 2
        val artistListRow = seedListRow + if (seedCards.isEmpty()) 0 else 2
        val albumListRow = artistListRow + if (artistCards.isEmpty()) 0 else 2
        val shelfRows = buildList {
            if (recommendCards.isNotEmpty()) add(CardFocusRow(recommendCards, shellFocus.recommendationRow) to 0)
            if (seedCards.isNotEmpty()) add(CardFocusRow(seedCards, shellFocus.seedRow) to seedListRow)
            if (artistCards.isNotEmpty()) add(CardFocusRow(artistCards, shellFocus.artistRow) to artistListRow)
            if (albumCards.isNotEmpty()) add(CardFocusRow(albumCards, shellFocus.albumRow) to albumListRow)
            chartCardRows.forEachIndexed { index, cards ->
                add(CardFocusRow(cards) to (discoverChartsOffset + index))
            }
        }

        fun keepHorizontalFocus(index: Int, count: Int) = Modifier.focusProperties {
            if (index == 0) left = FocusRequester.Cancel
            if (index == count - 1) right = FocusRequester.Cancel
        }

        fun stepRow(direction: Key, row: List<FocusRequester>, column: Int): Modifier {
            val ordinal = shelfRows.indexOfFirst { it.first.cards === row }
            if (ordinal < 0) return Modifier
            val (target, targetRow) = shelfRows.getOrNull(ordinal + if (direction == Key.DirectionUp) -1 else 1)
                ?: return Modifier.focusProperties {
                    if (direction == Key.DirectionUp) {
                        up = if (shellFocus.recommendEntryFocus.attached) shellFocus.recommendEntryFocus.requester else navTabFocus
                    } else {
                        down = shellFocus.miniFocus
                    }
                }
            return Modifier.onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown || event.key != direction) return@onPreviewKeyEvent false
                val x = row.getOrNull(column)?.let(::centerX)
                focusScope.coroutineContext.cancelChildren()
                fun nearest(): FocusRequester? {
                    val visible = target.horizontal?.layoutInfo?.visibleItemsInfo?.map { it.index }
                        ?: target.cards.indices.toList()
                    return visible.mapNotNull { index ->
                        target.cards.getOrNull(index)?.let { card ->
                            centerX(card)?.let { cardX ->
                                card to if (x == null) abs(index - column).toFloat() else abs(cardX - x)
                            }
                        }
                    }.minByOrNull { it.second }?.first
                }
                val previous = if (target.horizontal != null) discoverRowMemory[targetRow] else null
                val fallback = if (target.horizontal == null && target.cards.isNotEmpty()) {
                    target.cards.getOrNull(column.coerceAtMost(target.cards.lastIndex))
                } else {
                    null
                }
                val immediate = previous?.takeIf { it in target.cards } ?: nearest() ?: fallback
                if (immediate != null && runCatching { immediate.requestFocus() }.getOrDefault(false)) {
                    return@onPreviewKeyEvent true
                }
                focusScope.launch {
                    shellFocus.discoverListState.revealFocusRow(targetRow, motion)
                    val index = target.cards.indexOf(previous)
                    if (index >= 0 && previous != null && previous.requestAfterScroll {
                            target.horizontal?.scrollToItem(index)
                        }
                    ) return@launch
                    repeat(6) {
                        withFrameNanos { }
                        val candidate = nearest() ?: if (it >= 2) fallback else null
                        val requester = candidate ?: return@repeat
                        if (runCatching { requester.requestFocus() }.getOrDefault(false)) return@launch
                    }
                }
                true
            }
        }

        val defaultReveal = LocalBringIntoViewSpec.current
        val verticalReveal = remember(defaultReveal) {
            FocusRowRevealSpec(defaultReveal) { focusedDiscoverRow != null }
        }
        CompositionLocalProvider(LocalBringIntoViewSpec provides verticalReveal) {
            LazyColumn(
                state = shellFocus.discoverListState,
                modifier = Modifier.fillMaxSize().padding(bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(22.dp),
                contentPadding = PaddingValues(top = 6.dp, bottom = 20.dp),
            ) {
                if (recommendationSource != null) {
                    item(key = "discover-recommendations") {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides defaultReveal) {
                            RecommendationShelf(
                                recommendationSource.displayName,
                                activity.discoverySession.recommendations,
                                activity.discoverySession.recommendationTags,
                                activity.discoverySession.recommendationPinnedCount,
                                activity.discoverySession.recommendationTagGroups,
                                activity.discoverySession.recommendationTag,
                                activity.discoverySession.recommendationLoading,
                                activity.discoverySession.recommendationMore,
                                activity.discoverySession.recommendationStatus,
                                onSelectTag = { activity.discoverySession.recommendationTag = it },
                                onMore = {
                                    activity.lifecycleScope.launch {
                                        activity.discoverySession.loadRecommendations(recommendationSource, append = true)
                                    }
                                },
                                up = navTabFocus,
                                entry = shellFocus.recommendEntryFocus,
                                firstCard = shellFocus.recommendFirstCardFocus,
                                below = shellFocus.discoverBelowFocus,
                                cardFocus = { sheet -> shellFocus.detailFocus("recommend:${recommendationSource.id}:${sheet.optString("id")}") },
                                edges = { index ->
                                    trackCard(recommendCards[index], 0).then(stepRow(Key.DirectionDown, recommendCards, index))
                                },
                                rowState = shellFocus.recommendationRow,
                                modifier = discoverRow(0),
                                onMenu = { item, focus -> onShowSubjectMenu(recommendationSource, "sheet", item, focus) },
                            ) {
                                activity.openBrowse(recommendationSource, it, "sheet", "recommend:${recommendationSource.id}:${it.optString("id")}")
                            }
                        }
                    }
                }
                if (artistSeeds.isNotEmpty()) {
                    item(key = "discover-seeds-title") { PrismShelfHeader("从常听歌手继续", null, "", {}) }
                    item(key = "discover-seeds") {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides defaultReveal) {
                            LazyRow(
                                state = shellFocus.seedRow,
                                modifier = discoverRow(seedListRow),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp),
                            ) {
                                itemsIndexed(artistSeeds) { index, seed ->
                                    PrismSheetCard(
                                        seed.artist,
                                        seed.data.optString("artistArtwork"),
                                        "歌手作品 · ${seed.sourceLabel}",
                                        portrait = true,
                                        modifier = Modifier.focusRequester(seedCards[index])
                                            .then(trackCard(seedCards[index], seedListRow))
                                            .then(keepHorizontalFocus(index, seedCards.size))
                                            .then(if (index == 0) Modifier.focusAnchor(shellFocus.discoverBelowFocus) else Modifier)
                                            .then(stepRow(Key.DirectionUp, seedCards, index))
                                            .then(stepRow(Key.DirectionDown, seedCards, index))
                                            .then(belowUpReveals),
                                        shelfFocused = focusedShelfCard === seedCards[index],
                                        onLongPress = { onOpenSubject(seed, "artist", "seed:${seed.key}", true) },
                                    ) {
                                        onOpenSubject(seed, "artist", "seed:${seed.key}", false)
                                    }
                                }
                            }
                        }
                    }
                }
                if (artistsFirst) {
                    item(key = "discover-artists-title") { PrismShelfHeader("歌手", null, "", {}) }
                    item(key = "discover-artists") {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides defaultReveal) {
                            LazyRow(
                                state = shellFocus.artistRow,
                                modifier = discoverRow(artistListRow),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp),
                            ) {
                                itemsIndexed(savedArtists) { index, subject ->
                                    PrismSheetCard(
                                        subject.title,
                                        subject.artwork,
                                        "${subject.kindLabel} · ${subject.sourceName.ifBlank { "已收藏" }}",
                                        portrait = subject.kind == "artist",
                                        modifier = Modifier.focusRequester(artistCards[index])
                                            .then(trackCard(artistCards[index], artistListRow))
                                            .then(keepHorizontalFocus(index, artistCards.size))
                                            .then(if (artistSeeds.isEmpty() && index == 0) Modifier.focusAnchor(shellFocus.discoverBelowFocus) else Modifier)
                                            .then(stepRow(Key.DirectionUp, artistCards, index))
                                            .then(stepRow(Key.DirectionDown, artistCards, index))
                                            .then(if (artistSeeds.isEmpty()) belowUpReveals else Modifier),
                                        shelfFocused = focusedShelfCard === artistCards[index],
                                        onLongPress = {
                                            overlays.menuReturnFocus = shellFocus.detailFocus("${subject.kind}:${subject.pluginId}:${subject.data.optString("id")}")
                                            overlays.subjectMenu = subject
                                        },
                                    ) {
                                        allPlugins.firstOrNull { it.id == subject.pluginId }?.let {
                                            activity.openBrowse(it, subject.data, subject.kind)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (savedAlbums.isNotEmpty()) {
                    item(key = "discover-albums-title") { PrismShelfHeader("专辑", null, "", {}) }
                    item(key = "discover-albums") {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides defaultReveal) {
                            LazyRow(
                                state = shellFocus.albumRow,
                                modifier = discoverRow(albumListRow),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp),
                            ) {
                                itemsIndexed(savedAlbums) { index, subject ->
                                    PrismSheetCard(
                                        subject.title,
                                        subject.artwork,
                                        "${subject.kindLabel} · ${subject.sourceName.ifBlank { "已收藏" }}",
                                        portrait = subject.kind == "artist",
                                        modifier = Modifier.focusRequester(albumCards[index])
                                            .then(trackCard(albumCards[index], albumListRow))
                                            .then(keepHorizontalFocus(index, albumCards.size))
                                            .then(
                                                if (artistSeeds.isEmpty() && savedArtists.isEmpty() && index == 0) {
                                                    Modifier.focusAnchor(shellFocus.discoverBelowFocus)
                                                } else {
                                                    Modifier
                                                }
                                            )
                                            .then(stepRow(Key.DirectionUp, albumCards, index))
                                            .then(stepRow(Key.DirectionDown, albumCards, index))
                                            .then(if (artistSeeds.isEmpty() && savedArtists.isEmpty()) belowUpReveals else Modifier),
                                        shelfFocused = focusedShelfCard === albumCards[index],
                                        onLongPress = {
                                            overlays.menuReturnFocus = shellFocus.detailFocus("${subject.kind}:${subject.pluginId}:${subject.data.optString("id")}")
                                            overlays.subjectMenu = subject
                                        },
                                    ) {
                                        allPlugins.firstOrNull { it.id == subject.pluginId }?.let {
                                            activity.openBrowse(it, subject.data, subject.kind)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                item(key = "discover-charts-title") { PrismShelfHeader("音乐榜单", null, "", {}) }
                if (activity.discoverySession.charts.isEmpty()) {
                    item(key = "chart-loading-or-empty") {
                        if (activity.discoverySession.chartLoading && (recommendationSource != null || shelfRows.isNotEmpty())) {
                            RecommendationSkeleton()
                        } else if (recommendationSource == null && shelfRows.isEmpty()) {
                            PrismEmptyState(
                                activity.discoverySession.chartStatus,
                                "发现设置",
                                {
                                    activity.settingsViewModel.open("推荐")
                                    activity.page = "plugins"
                                },
                                Modifier.focusAnchor(shellFocus.discoverEntryFocus).focusProperties {
                                    up = navTabFocus
                                    down = shellFocus.miniFocus
                                },
                            )
                        } else {
                            LoadingStatus(activity.discoverySession.chartStatus, 13)
                        }
                    }
                } else {
                    itemsIndexed(
                        activity.discoverySession.charts.chunked(chartCols),
                        key = { index, group -> "chart-row:$index:${group.first().optString("id")}" },
                    ) { chunkIndex, group ->
                        val rowCards = chartCardRows.getOrNull(chunkIndex).orEmpty()
                        val cardRow = discoverChartsOffset + chunkIndex
                        Row(
                            discoverRow(cardRow).fillMaxWidth().padding(horizontal = 8.dp, vertical = 5.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            group.forEachIndexed { column, chart ->
                                val chartId = chart.optString("id")
                                val chartKey = chartId.ifBlank { chart.optString("title") }
                                val cardFocus = shellFocus.detailFocus("chart:$chartKey")
                                PrismChartCard(
                                    chart.optString("title").ifBlank { "榜单" },
                                    chart.optString("coverImg").ifBlank { chart.optString("artwork") },
                                    activity.discoverySession.chartPreviews[chartId].orEmpty(),
                                    Modifier.weight(1f)
                                        .focusRequester(cardFocus)
                                        .then(trackCard(cardFocus, cardRow))
                                        .focusProperties {
                                            left = rowCards.getOrNull(column - 1) ?: FocusRequester.Cancel
                                            right = rowCards.getOrNull(column + 1) ?: FocusRequester.Cancel
                                        }
                                        .then(
                                            if (artistSeeds.isEmpty() && savedArtists.isEmpty() && savedAlbums.isEmpty() &&
                                                chart === activity.discoverySession.charts.firstOrNull()
                                            ) {
                                                Modifier.focusAnchor(shellFocus.discoverBelowFocus)
                                            } else {
                                                Modifier
                                            }
                                        )
                                        .then(stepRow(Key.DirectionUp, rowCards, column))
                                        .then(stepRow(Key.DirectionDown, rowCards, column))
                                        .then(
                                            if (artistSeeds.isEmpty() && savedArtists.isEmpty() && savedAlbums.isEmpty() && chunkIndex == 0) {
                                                belowUpReveals
                                            } else {
                                                Modifier
                                            }
                                        ),
                                    onLongPress = {
                                        overlays.menuReturnFocus = cardFocus
                                        chartSource?.let {
                                            overlays.subjectMenu = SavedSubject(it.id, "chart", chart, it.displayName)
                                        }
                                    },
                                ) {
                                    chartSource?.let {
                                        onClearHomeChartOrigin()
                                        activity.discoverySession.openChart(it, chart)
                                    }
                                }
                            }
                            repeat(chartCols - group.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }
}
