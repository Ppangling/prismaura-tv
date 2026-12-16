package tv.prism.ui.discovery

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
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
import tv.prism.MainActivity
import tv.prism.TrackMenuTarget
import tv.prism.library.Song
import tv.prism.sources.Plugin
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.PrismOverlayState
import tv.prism.ui.PrismShellFocusState
import tv.prism.ui.qualityTagOf
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.viewportScrollFade

internal enum class ArtistWorksSubView { Songs, Albums }

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun MainActivity.ArtistWorksSubViewContent(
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
