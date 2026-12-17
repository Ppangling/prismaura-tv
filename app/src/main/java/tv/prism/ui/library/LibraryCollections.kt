package tv.prism.ui.library

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import java.util.Locale
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import org.json.JSONObject
import tv.prism.catalog.Discovery
import tv.prism.library.MusicPlaylist
import tv.prism.library.SavedSubject
import tv.prism.library.Song
import tv.prism.sources.Plugin
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.LocalShellTabActive
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalMiniPlayerClearance
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismEmptyState
import tv.prism.ui.widgets.PrismTrackRow
import tv.prism.ui.widgets.downTo
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.isValidArtworkUrl
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.leftTo
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberVerticalFocusSearch
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.resolveCollectionArtworks
import tv.prism.ui.widgets.uniqueComposeKeys
import tv.prism.ui.widgets.upTo
import tv.prism.ui.widgets.viewportScrollFade

private fun parsePositiveCount(data: JSONObject, vararg keys: String): Int? {
    for (key in keys) {
        if (!data.has(key) || data.isNull(key)) continue
        val parsed = when (val raw = data.opt(key)) {
            is Number -> raw.toDouble().takeIf { it.isFinite() }?.toLong()
            is String -> raw.trim().toLongOrNull()
            else -> null
        }
        if (parsed != null && parsed > 0L) return parsed.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
    return null
}

private fun savedSubjectSubtitle(subject: SavedSubject): String {
    val worksCount = when (subject.kind) {
        "artist" -> parsePositiveCount(subject.data, "worksNum", "musicSize", "songCount", "musicCount")
        else -> parsePositiveCount(subject.data, "worksNum", "songCount", "trackCount", "musicCount", "size")
    }
    if (worksCount != null) return "$worksCount 首"
    return when (subject.kind) {
        "album" -> subject.data.optString("artist").trim().ifBlank { subject.sourceName.trim() }
        // Room 06.3: artist portrait tiles keep only the artist name unless track count is known.
        "artist" -> ""
        else -> subject.sourceName.trim().ifBlank { "已收藏" }
    }
}

private data class RecentArtistEntry(
    val key: String,
    val name: String,
    val artwork: String,
    val subject: SavedSubject,
    val hasReliableDetail: Boolean,
    val songs: List<Song>,
)

private val UNKNOWN_ARTIST_NAMES = setOf("未知歌手", "unknown", "unknown artist", "various artists", "群星")

private fun buildRecentArtistEntries(
    recentSongs: List<Song>,
    activePlugins: List<Plugin>,
): List<RecentArtistEntry> {
    if (recentSongs.isEmpty()) return emptyList()
    val artistCapable = activePlugins.filter { it.enabled && it.capabilities.artist }.associateBy { it.id }
    val grouped = LinkedHashMap<String, MutableList<Song>>()
    val displayNames = LinkedHashMap<String, String>()
    for (song in recentSongs) {
        val rawName = Discovery.primaryArtistName(song.artist).trim()
        val normalized = rawName.lowercase(Locale.ROOT)
        if (rawName.isBlank() || normalized in UNKNOWN_ARTIST_NAMES) continue
        grouped.getOrPut(normalized) { ArrayList() }.add(song)
        if (normalized !in displayNames) displayNames[normalized] = rawName
    }
    return grouped.entries.take(18).map { (normKey, artistSongs) ->
        val name = displayNames.getValue(normKey)
        val avatar = artistSongs.firstOrNull { isValidArtworkUrl(it.artwork) }?.artwork?.trim().orEmpty()
        val directSong = artistSongs.firstOrNull { s ->
            s.data.optString("artistId").trim().isNotBlank() && s.pluginId in artistCapable
        }
        val hasReliableDetail = directSong != null
        val subject = if (directSong != null) {
            val artistId = directSong.data.optString("artistId").trim()
            SavedSubject(
                pluginId = directSong.pluginId,
                kind = "artist",
                data = JSONObject()
                    .put("id", artistId)
                    .put("name", name)
                    .put("title", name)
                    .apply { if (avatar.isNotBlank()) put("avatar", avatar) },
                sourceName = directSong.sourceName,
            )
        } else {
            // Empty pluginId routes openSavedSubjectImpl to searchSavedSubjectFallbackImpl by artist name.
            SavedSubject(
                pluginId = "",
                kind = "artist",
                data = JSONObject()
                    .put("name", name)
                    .put("title", name)
                    .apply { if (avatar.isNotBlank()) put("avatar", avatar) },
                sourceName = "",
            )
        }
        RecentArtistEntry(
            key = "recent-artist:$normKey",
            name = name,
            artwork = avatar,
            subject = subject,
            hasReliableDetail = hasReliableDetail,
            songs = artistSongs,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ColumnScope.LibraryCollections(
    subjectKind: String?,
    visibleSubjects: List<SavedSubject>,
    filterInput: FocusAnchor?,
    playlists: List<MusicPlaylist>,
    savedSheets: List<SavedSubject>,
    managing: Boolean,
    selectedKeys: Set<String>,
    listState: LazyListState,
    libraryContentFocus: FocusAnchor,
    libraryHeaderFocus: FocusAnchor,
    tab: FocusAnchor,
    miniFocus: FocusRequester,
    emptyActionEdges: Modifier,
    detailFocus: (String) -> FocusRequester,
    onFocus: (FocusRequester) -> Unit,
    onItemFocus: (String) -> Unit,
    registerPlaylist: (MusicPlaylist, FocusRequester) -> Unit,
    onDiscover: () -> Unit,
    onImport: () -> Unit,
    onPickSubject: (SavedSubject) -> Unit,
    onSubjectMenu: (SavedSubject, FocusRequester) -> Unit,
    onPickPlaylist: (MusicPlaylist) -> Unit,
    onPlaylistMenu: (MusicPlaylist, FocusRequester) -> Unit,
    gridColumns: Int = 6,
    recentSongs: List<Song> = emptyList(),
    activePlugins: List<Plugin> = emptyList(),
    onPlayRecentSong: ((Song) -> Unit)? = null,
    onRecentSongMenu: ((Song) -> Unit)? = null,
    currentSongKey: String? = null,
    mvCapableIds: Set<String> = emptySet(),
    favoriteKeys: Set<String> = emptySet(),
    leftFocus: FocusAnchor? = null,
    upFocus: FocusAnchor? = null,
    navFocus: FocusRequester? = null,
    onSearchSubject: (() -> Unit)? = null,
    onCreatePlaylist: (() -> Unit)? = null,
    emptySecondaryActionEdges: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val compact = viewport.isCompactWidth
    val shortHeight = viewport.isShortHeight
    val isArtistGrid = subjectKind == "artist"
    val horizontalGap = when {
        compact -> 10.dp
        isArtistGrid -> 18.dp
        else -> 14.dp
    }
    val verticalGap = when {
        shortHeight -> 12.dp
        compact -> 14.dp
        isArtistGrid -> 16.dp
        else -> 18.dp
    }
    val topPadding = if (shortHeight) 6.dp else 10.dp
    val revealSpec = rememberEdgeBringIntoViewSpec(12.dp)
    val firstSubject = visibleSubjects.firstOrNull()
    val (libraryRowLayout, focusLibraryRow) = rememberVerticalFocusSearch()
    val navScope = rememberCoroutineScope()
    DisposableEffect(subjectKind) {
        onDispose { navScope.coroutineContext.cancelChildren() }
    }
    fun firstRowUpModifier(): Modifier = Modifier.focusProperties {
        when {
            filterInput != null && filterInput.attached -> up = filterInput.requester
            upFocus != null && upFocus.attached -> up = upFocus.requester
            managing && libraryHeaderFocus.attached -> up = libraryHeaderFocus.requester
            leftFocus == null && tab.attached -> up = tab.requester
            navFocus != null -> up = navFocus
            tab.attached -> up = tab.requester
        }
    }

    Box(Modifier.weight(1f).fillMaxWidth()) {
        val cols = gridColumns.coerceAtLeast(1)
        val subjectRows = remember(visibleSubjects, cols) { visibleSubjects.chunked(cols) }
        val playlistRows = remember(playlists, cols) { playlists.chunked(cols) }
        val savedSheetRows = remember(savedSheets, cols) { savedSheets.chunked(cols) }
        val localRows = playlistRows.size
        val totalCardRows = when {
            subjectKind != null -> subjectRows.size
            managing -> localRows
            else -> localRows + savedSheetRows.size
        }
        // Resolve card FocusRequesters lazily by (row, column) so large collections never churn
        // the bounded LRU focus cache with offscreen items during recomposition.
        fun libraryCardFocusAt(rowIndex: Int, column: Int): FocusRequester? = when {
            subjectKind != null -> subjectRows.getOrNull(rowIndex)?.let { row ->
                detailFocus("subject:${row[column.coerceAtMost(row.lastIndex)].key}")
            }
            rowIndex < localRows -> playlistRows.getOrNull(rowIndex)?.let { row ->
                detailFocus("playlist:${row[column.coerceAtMost(row.lastIndex)].id}")
            }
            !managing -> savedSheetRows.getOrNull(rowIndex - localRows)?.let { row ->
                detailFocus("sheet:${row[column.coerceAtMost(row.lastIndex)].key}")
            }
            else -> null
        }
        fun libraryCardEdges(row: Int, column: Int) =
            Modifier.onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val delta =
                    when (event.key) {
                        Key.DirectionUp -> -1
                        Key.DirectionDown -> 1
                        else -> return@onPreviewKeyEvent false
                    }
                val next = row + delta
                if (next < 0) return@onPreviewKeyEvent false
                if (next >= totalCardRows) {
                    return@onPreviewKeyEvent focusLibraryRow(event.key) { miniFocus }
                }
                val target = libraryCardFocusAt(next, column) ?: return@onPreviewKeyEvent false
                val targetListIndex = if (subjectKind != null || next < localRows) next else next + 1
                navScope.coroutineContext.cancelChildren()
                if (!focusLibraryRow(event.key) { target }) {
                    navScope.launch {
                        target.requestAfterScroll { listState.scrollToItem(targetListIndex) }
                    }
                }
                true
            }

        if (subjectKind != null) {
            val recentArtists = remember(isArtistGrid, visibleSubjects.isEmpty(), managing, recentSongs, activePlugins) {
                if (isArtistGrid && visibleSubjects.isEmpty() && !managing) {
                    buildRecentArtistEntries(recentSongs, activePlugins)
                } else {
                    emptyList()
                }
            }
            if (subjectRows.isEmpty() && recentArtists.isNotEmpty()) {
                RecentListenedArtistsSection(
                    entries = recentArtists,
                    cols = cols,
                    horizontalGap = horizontalGap,
                    verticalGap = verticalGap,
                    topPadding = topPadding,
                    listState = listState,
                    libraryContentFocus = libraryContentFocus,
                    leftFocus = leftFocus,
                    upFocus = upFocus,
                    tab = tab,
                    navFocus = navFocus,
                    miniFocus = miniFocus,
                    detailFocus = detailFocus,
                    onFocus = onFocus,
                    onPickSubject = onPickSubject,
                    onDiscover = onSearchSubject ?: onDiscover,
                    onPlayRecentSong = onPlayRecentSong,
                    onRecentSongMenu = onRecentSongMenu,
                    currentSongKey = currentSongKey,
                    mvCapableIds = mvCapableIds,
                    favoriteKeys = favoriteKeys,
                )
            } else if (subjectRows.isEmpty()) {
                when {
                    subjectKind == "artist" -> PrismEmptyState(
                        hint = "还没有收藏的歌手",
                        action = "去全网搜歌手",
                        onAction = onSearchSubject ?: onDiscover,
                        actionModifier = emptyActionEdges,
                        centered = true,
                        icon = "person",
                        subtitle = "收藏喜欢的歌手后，就能在这里快速浏览作品与专辑",
                    )
                    else -> PrismEmptyState(
                        hint = "还没有收藏的专辑",
                        action = "去全网搜专辑",
                        onAction = onSearchSubject ?: onDiscover,
                        actionModifier = emptyActionEdges,
                        centered = true,
                        icon = "disc",
                        subtitle = "收藏整张专辑后，可以按唱片曲序完整回味",
                    )
                }
            } else {
                CompositionLocalProvider(
                    LocalBringIntoViewSpec provides revealSpec,
                    LocalFocusRevealInScroll provides true,
                ) {
                    val subjectRowKeys = remember(subjectRows) { uniqueComposeKeys(subjectRows) { "subject-row:${it.first().key}" } }
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().padding(bottom = 10.dp).viewportScrollFade(listState),
                        verticalArrangement = Arrangement.spacedBy(verticalGap),
                        contentPadding = PaddingValues(start = 4.dp, end = 4.dp, top = topPadding, bottom = maxOf(24.dp, LocalMiniPlayerClearance.current)),
                    ) {
                        itemsIndexed(subjectRows, key = { index, _ -> subjectRowKeys[index] }) { rowIndex, row ->
                            Row(
                                libraryRowLayout.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(horizontalGap),
                            ) {
                                row.forEachIndexed { column, subject ->
                                    key(subject.key) {
                                        val cardFocus = detailFocus("subject:${subject.key}")
                                        val subtitle = remember(subject) { savedSubjectSubtitle(subject) }
                                        LibraryCollectionCard(
                                            title = subject.title,
                                            artwork = subject.artwork,
                                            subtitle = subtitle,
                                            portrait = subject.kind == "artist",
                                            modifier =
                                                Modifier.weight(1f)
                                                    .focusRequester(cardFocus)
                                                    .keepFocusVisible()
                                                    .then(libraryCardEdges(rowIndex, column))
                                                    .then(
                                                        if (subject === firstSubject)
                                                            Modifier.focusAnchor(libraryContentFocus)
                                                        else Modifier
                                                    )
                                                    .then(if (rowIndex == 0) firstRowUpModifier() else Modifier)
                                                    .focusProperties {
                                                        if (column == 0) {
                                                            left = leftFocus?.takeIf { it.attached }?.requester ?: FocusRequester.Cancel
                                                        } else {
                                                            left = detailFocus("subject:${row[column - 1].key}")
                                                        }
                                                        if (column == row.lastIndex) {
                                                            right = FocusRequester.Cancel
                                                        }
                                                    }
                                                    .onFocusChanged {
                                                        if (it.isFocused) {
                                                            onFocus(cardFocus)
                                                            onItemFocus("subject:${subject.key}")
                                                        }
                                                    },
                                            onLongPress =
                                                if (managing) null
                                                else {
                                                    { onSubjectMenu(subject, cardFocus) }
                                                },
                                            selected = if (managing) subject.key in selectedKeys else null,
                                            onClick = { onPickSubject(subject) },
                                        )
                                    }
                                }
                                if (row.size < cols) {
                                    repeat(cols - row.size) {
                                        Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            /* 空歌单的提示以前在列表里（多一层 6dp/8dp 的 contentPadding），
            和歌手 tab 的提示差了几个像素，切 tab 时会跳；现在两处同一个组件。 */
            if (playlists.isEmpty() && savedSheets.isEmpty()) {
                when {
                    onCreatePlaylist != null -> PrismEmptyState(
                        hint = "还没有本机歌单",
                        action = "创建歌单",
                        onAction = onCreatePlaylist,
                        actionModifier = emptyActionEdges,
                        centered = true,
                        icon = "playlist",
                        subtitle = "创建专属歌单，或从链接与备份导入曲目",
                        secondaryActionLabel = "导入歌单",
                        onSecondaryAction = onImport,
                        secondaryActionEdges = emptySecondaryActionEdges,
                    )
                    else -> PrismEmptyState(
                        hint = "还没有本机歌单",
                        action = "导入歌单",
                        onAction = onImport,
                        actionModifier = emptyActionEdges,
                        centered = true,
                        icon = "playlist",
                        subtitle = "创建专属歌单，或从链接与备份导入曲目",
                    )
                }
            } else {
                CompositionLocalProvider(
                    LocalBringIntoViewSpec provides revealSpec,
                    LocalFocusRevealInScroll provides true,
                ) {
                    val savedSheetRowKeys = remember(savedSheetRows) { uniqueComposeKeys(savedSheetRows) { "saved:${it.first().key}" } }
                    LazyColumn(
                        Modifier.fillMaxSize().padding(bottom = 10.dp).viewportScrollFade(listState),
                        state = listState,
                        verticalArrangement = Arrangement.spacedBy(verticalGap),
                        contentPadding = PaddingValues(start = 4.dp, end = 4.dp, top = topPadding, bottom = maxOf(24.dp, LocalMiniPlayerClearance.current)),
                    ) {
                        itemsIndexed(playlistRows, key = { _, row -> "local:${row.first().id}" }) { rowIndex, row ->
                            Row(
                                libraryRowLayout.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(horizontalGap),
                            ) {
                                row.forEachIndexed { column, list ->
                                    key(list.id) {
                                        val cardFocus = detailFocus("playlist:${list.id}")
                                        val collageArtworks = remember(list.songs) {
                                            resolveCollectionArtworks("", list.songs)
                                        }
                                        val singleArtwork = if (collageArtworks.size >= 4) "" else collageArtworks.firstOrNull().orEmpty()
                                        if (LocalShellTabActive.current) registerPlaylist(list, cardFocus)
                                        LibraryCollectionCard(
                                            title = list.name,
                                            artwork = singleArtwork,
                                            subtitle = "${list.songs.size} 首",
                                            collageArtworks = collageArtworks,
                                            modifier =
                                                Modifier.weight(1f)
                                                    .focusRequester(cardFocus)
                                                    .keepFocusVisible()
                                                    .then(libraryCardEdges(rowIndex, column))
                                                    .then(
                                                        if (list == playlists.first())
                                                            Modifier.focusAnchor(libraryContentFocus)
                                                        else Modifier
                                                    )
                                                    .then(if (rowIndex == 0) firstRowUpModifier() else Modifier)
                                                    .focusProperties {
                                                        if (column == 0) {
                                                            left = leftFocus?.takeIf { it.attached }?.requester ?: FocusRequester.Cancel
                                                        } else {
                                                            left = detailFocus("playlist:${row[column - 1].id}")
                                                        }
                                                        if (column == row.lastIndex) {
                                                            right = FocusRequester.Cancel
                                                        }
                                                    }
                                                    .onFocusChanged {
                                                        if (it.isFocused) {
                                                            onFocus(cardFocus)
                                                            onItemFocus("playlist:${list.id}")
                                                        }
                                                    },
                                            selected = if (managing) list.id in selectedKeys else null,
                                            onLongPress =
                                                if (managing) null
                                                else {
                                                    { onPlaylistMenu(list, cardFocus) }
                                                },
                                            onClick = { onPickPlaylist(list) },
                                        )
                                    }
                                }
                                if (row.size < cols) {
                                    repeat(cols - row.size) {
                                        Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                        if (!managing && savedSheets.isNotEmpty()) {
                            item(key = "saved-sheets") {
                                Column(Modifier.fillMaxWidth()) {
                                    if (playlists.isNotEmpty()) {
                                        Box(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 12.dp).height(1.dp).background(c.line))
                                    }
                                    Text(
                                        "收藏的歌单",
                                        color = c.muted,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        letterSpacing = .6.sp,
                                        modifier = Modifier.padding(start = 4.dp, top = if (playlists.isNotEmpty()) 2.dp else 4.dp),
                                    )
                                }
                            }
                            itemsIndexed(
                                savedSheetRows,
                                key = { index, _ -> savedSheetRowKeys[index] },
                            ) { rowIndex, row ->
                                val combinedRowIndex = localRows + rowIndex
                                Row(
                                    libraryRowLayout.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(horizontalGap),
                                ) {
                                    row.forEachIndexed { column, subject ->
                                        key(subject.key) {
                                            val cardFocus = detailFocus("sheet:${subject.key}")
                                            val subtitle = remember(subject) { savedSubjectSubtitle(subject) }
                                            LibraryCollectionCard(
                                                title = subject.title,
                                                artwork = subject.artwork,
                                                subtitle = subtitle,
                                                modifier =
                                                    Modifier.weight(1f)
                                                        .focusRequester(cardFocus)
                                                        .keepFocusVisible()
                                                        .then(libraryCardEdges(combinedRowIndex, column))
                                                        .then(
                                                            if (playlists.isEmpty() && subject == savedSheets.first())
                                                                Modifier.focusAnchor(libraryContentFocus)
                                                            else Modifier
                                                        )
                                                        .then(
                                                            if (playlists.isEmpty() && rowIndex == 0) firstRowUpModifier()
                                                            else Modifier
                                                        )
                                                        .focusProperties {
                                                            if (column == 0) {
                                                                left = leftFocus?.takeIf { it.attached }?.requester ?: FocusRequester.Cancel
                                                            } else {
                                                                left = detailFocus("sheet:${row[column - 1].key}")
                                                            }
                                                            if (column == row.lastIndex) {
                                                                right = FocusRequester.Cancel
                                                            }
                                                        }
                                                        .onFocusChanged {
                                                            if (it.isFocused) {
                                                                onFocus(cardFocus)
                                                                onItemFocus("sheet:${subject.key}")
                                                            }
                                                        },
                                                onLongPress = { onSubjectMenu(subject, cardFocus) },
                                                onClick = { onPickSubject(subject) },
                                            )
                                        }
                                    }
                                    if (row.size < cols) {
                                        repeat(cols - row.size) {
                                            Spacer(Modifier.weight(1f))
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RecentListenedArtistsSection(
    entries: List<RecentArtistEntry>,
    cols: Int,
    horizontalGap: androidx.compose.ui.unit.Dp,
    verticalGap: androidx.compose.ui.unit.Dp,
    topPadding: androidx.compose.ui.unit.Dp,
    listState: LazyListState,
    libraryContentFocus: FocusAnchor,
    leftFocus: FocusAnchor?,
    upFocus: FocusAnchor?,
    tab: FocusAnchor,
    navFocus: FocusRequester?,
    miniFocus: FocusRequester,
    detailFocus: (String) -> FocusRequester,
    onFocus: (FocusRequester) -> Unit,
    onPickSubject: (SavedSubject) -> Unit,
    onDiscover: () -> Unit,
    onPlayRecentSong: ((Song) -> Unit)?,
    onRecentSongMenu: ((Song) -> Unit)?,
    currentSongKey: String?,
    mvCapableIds: Set<String>,
    favoriteKeys: Set<String>,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val revealSpec = rememberEdgeBringIntoViewSpec(12.dp)
    val searchBtnFocus = remember { FocusAnchor() }
    val (rowLayout, focusRow) = rememberVerticalFocusSearch()
    val navScope = rememberCoroutineScope()

    CompositionLocalProvider(
        LocalBringIntoViewSpec provides revealSpec,
        LocalFocusRevealInScroll provides true,
    ) {
        if (entries.size == 1) {
            val single = entries.first()
            val avatarFocus = detailFocus(single.key)
            val avatarAnchor = remember(single.key) { FocusAnchor() }
            val actionBtnFocus = remember { FocusAnchor() }
            val firstSongFocus = remember { FocusAnchor() }
            val previewSongs = remember(single.songs) { single.songs.take(12) }
            val showDuration = remember(viewport.isCompactBody, previewSongs) {
                !viewport.isCompactBody && previewSongs.any { it.durationSeconds > 0 }
            }
            val sideBySide = !viewport.isCompactBody && previewSongs.isNotEmpty() && onPlayRecentSong != null

            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().padding(bottom = 10.dp).viewportScrollFade(listState),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                contentPadding = PaddingValues(
                    start = 4.dp,
                    end = 4.dp,
                    top = topPadding,
                    bottom = maxOf(24.dp, LocalMiniPlayerClearance.current),
                ),
            ) {
                item(key = "recent-artists-head") {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "最近听过的歌手",
                            color = c.muted,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f),
                        )
                        LibraryToolbarAction(
                            "去全网搜歌手",
                            onDiscover,
                            Modifier
                                .focusAnchor(searchBtnFocus)
                                .keepFocusVisible()
                                .focusProperties {
                                    left = leftFocus?.takeIf { it.attached }?.requester ?: FocusRequester.Cancel
                                    right = FocusRequester.Cancel
                                    when {
                                        upFocus != null && upFocus.attached -> up = upFocus.requester
                                        leftFocus == null && tab.attached -> up = tab.requester
                                        navFocus != null -> up = navFocus
                                        tab.attached -> up = tab.requester
                                    }
                                    downTo(avatarAnchor)
                                }
                                .onFocusChanged { if (it.isFocused) onFocus(searchBtnFocus.requester) },
                            style = LibraryActionStyle.Quiet,
                            icon = "chevR",
                        )
                    }
                }
                if (sideBySide) {
                    item(key = "recent-single-artist-split") {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(28.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Column(
                                Modifier.weight(0.34f),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                LibraryCollectionCard(
                                    title = single.name,
                                    artwork = single.artwork,
                                    subtitle = "",
                                    portrait = true,
                                    cardWidth = 122.dp,
                                    modifier = Modifier
                                        .focusRequester(avatarFocus)
                                        .focusAnchor(avatarAnchor)
                                        .focusAnchor(libraryContentFocus)
                                        .keepFocusVisible()
                                        .focusProperties {
                                            left = leftFocus?.takeIf { it.attached }?.requester ?: FocusRequester.Cancel
                                            if (firstSongFocus.attached) right = firstSongFocus.requester
                                            up = if (searchBtnFocus.attached) searchBtnFocus.requester else navFocus ?: FocusRequester.Default
                                            if (actionBtnFocus.attached) down = actionBtnFocus.requester
                                        }
                                        .onFocusChanged { if (it.isFocused) onFocus(avatarFocus) },
                                    onClick = { onPickSubject(single.subject) },
                                )
                                PrismAction(
                                    label = if (single.hasReliableDetail) "查看作品" else "搜索歌曲",
                                    onClick = { onPickSubject(single.subject) },
                                    modifier = Modifier
                                        .focusAnchor(actionBtnFocus)
                                        .keepFocusVisible()
                                        .downToMiniSafely(miniFocus, cancelWhenUnavailable = false)
                                        .focusProperties {
                                            left = leftFocus?.takeIf { it.attached }?.requester ?: FocusRequester.Cancel
                                            if (firstSongFocus.attached) right = firstSongFocus.requester
                                            upTo(avatarAnchor)
                                            down = FocusRequester.Cancel
                                        }
                                        .onFocusChanged { if (it.isFocused) onFocus(actionBtnFocus.requester) },
                                    compact = true,
                                )
                            }
                            Column(
                                Modifier.weight(0.66f),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    "听过的歌曲",
                                    color = c.muted,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(start = 6.dp, bottom = 2.dp),
                                )
                                previewSongs.forEachIndexed { idx, song ->
                                    val songFocus = detailFocus("recent-artist-song:${song.key}")
                                    PrismTrackRow(
                                        song = song,
                                        index = idx,
                                        onClick = { onPlayRecentSong?.invoke(song) },
                                        modifier = Modifier
                                            .focusRequester(songFocus)
                                            .then(if (idx == 0) Modifier.focusAnchor(firstSongFocus) else Modifier)
                                            .downToMiniSafely(miniFocus, enabled = idx == previewSongs.lastIndex, cancelWhenUnavailable = false)
                                            .focusProperties {
                                                leftTo(avatarAnchor)
                                                right = FocusRequester.Cancel
                                                if (idx == 0 && searchBtnFocus.attached) up = searchBtnFocus.requester
                                                if (idx == previewSongs.lastIndex) down = FocusRequester.Cancel
                                            }
                                            .onFocusChanged { if (it.isFocused) onFocus(songFocus) },
                                        current = currentSongKey == song.key,
                                        showMv = song.pluginId in mvCapableIds,
                                        favorite = song.key in favoriteKeys,
                                        showDuration = showDuration,
                                        onLongPress = onRecentSongMenu?.let { menu -> { menu(song) } },
                                    )
                                }
                            }
                        }
                    }
                } else {
                    item(key = "recent-single-artist-stacked") {
                        Column(
                            Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            LibraryCollectionCard(
                                title = single.name,
                                artwork = single.artwork,
                                subtitle = "",
                                portrait = true,
                                cardWidth = 112.dp,
                                modifier = Modifier
                                    .focusRequester(avatarFocus)
                                    .focusAnchor(avatarAnchor)
                                    .focusAnchor(libraryContentFocus)
                                    .keepFocusVisible()
                                    .focusProperties {
                                        left = leftFocus?.takeIf { it.attached }?.requester ?: FocusRequester.Cancel
                                        when {
                                            searchBtnFocus.attached -> up = searchBtnFocus.requester
                                            upFocus != null && upFocus.attached -> up = upFocus.requester
                                            tab.attached -> up = tab.requester
                                            navFocus != null -> up = navFocus
                                        }
                                        if (actionBtnFocus.attached) down = actionBtnFocus.requester
                                    }
                                    .onFocusChanged { if (it.isFocused) onFocus(avatarFocus) },
                                onClick = { onPickSubject(single.subject) },
                            )
                            PrismAction(
                                label = if (single.hasReliableDetail) "查看作品" else "搜索歌曲",
                                onClick = { onPickSubject(single.subject) },
                                modifier = Modifier
                                    .focusAnchor(actionBtnFocus)
                                    .keepFocusVisible()
                                    .downToMiniSafely(miniFocus, enabled = !firstSongFocus.attached, cancelWhenUnavailable = false)
                                    .focusProperties {
                                        left = leftFocus?.takeIf { it.attached }?.requester ?: FocusRequester.Cancel
                                        upTo(avatarAnchor)
                                        down = if (firstSongFocus.attached) firstSongFocus.requester else FocusRequester.Cancel
                                    }
                                    .onFocusChanged { if (it.isFocused) onFocus(actionBtnFocus.requester) },
                                compact = true,
                            )
                        }
                    }
                    if (previewSongs.isNotEmpty() && onPlayRecentSong != null) {
                        val previewSongKeys = uniqueComposeKeys(previewSongs) { "recent-song:${it.key}" }
                        item(key = "recent-single-songs-head") {
                            Text(
                                "听过的歌曲",
                                color = c.muted,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(start = 6.dp, top = 4.dp),
                            )
                        }
                        itemsIndexed(previewSongs, key = { idx, _ -> previewSongKeys[idx] }) { idx, song ->
                            val songFocus = detailFocus("recent-artist-song:${previewSongKeys[idx]}")
                            PrismTrackRow(
                                song = song,
                                index = idx,
                                onClick = { onPlayRecentSong(song) },
                                modifier = Modifier
                                    .focusRequester(songFocus)
                                    .then(if (idx == 0) Modifier.focusAnchor(firstSongFocus) else Modifier)
                                    .focusProperties {
                                        if (leftFocus?.attached == true) left = leftFocus.requester
                                        right = FocusRequester.Cancel
                                        if (idx == 0 && actionBtnFocus.attached) up = actionBtnFocus.requester
                                    }
                                    .onFocusChanged { if (it.isFocused) onFocus(songFocus) },
                                current = currentSongKey == song.key,
                                showMv = song.pluginId in mvCapableIds,
                                favorite = song.key in favoriteKeys,
                                showDuration = showDuration,
                                onLongPress = onRecentSongMenu?.let { menu -> { menu(song) } },
                            )
                        }
                    }
                }
            }
        } else {
            val rows = remember(entries, cols) { entries.chunked(cols) }
            val recentArtistRowKeys = remember(rows) { uniqueComposeKeys(rows) { "recent-artist-row:${it.first().key}" } }
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().padding(bottom = 10.dp).viewportScrollFade(listState),
                verticalArrangement = Arrangement.spacedBy(verticalGap),
                contentPadding = PaddingValues(
                    start = 4.dp,
                    end = 4.dp,
                    top = topPadding,
                    bottom = maxOf(24.dp, LocalMiniPlayerClearance.current),
                ),
            ) {
                item(key = "recent-artists-head") {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "最近听过的歌手",
                            color = c.muted,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f),
                        )
                        LibraryToolbarAction(
                            "去全网搜歌手",
                            onDiscover,
                            Modifier
                                .focusAnchor(searchBtnFocus)
                                .keepFocusVisible()
                                .focusProperties {
                                    left = leftFocus?.takeIf { it.attached }?.requester ?: FocusRequester.Cancel
                                    right = FocusRequester.Cancel
                                    when {
                                        upFocus != null && upFocus.attached -> up = upFocus.requester
                                        leftFocus == null && tab.attached -> up = tab.requester
                                        navFocus != null -> up = navFocus
                                        tab.attached -> up = tab.requester
                                    }
                                    if (libraryContentFocus.attached) down = libraryContentFocus.requester
                                }
                                .onFocusChanged { if (it.isFocused) onFocus(searchBtnFocus.requester) },
                            style = LibraryActionStyle.Quiet,
                            icon = "chevR",
                        )
                    }
                }
                itemsIndexed(rows, key = { idx, _ -> recentArtistRowKeys[idx] }) { rowIndex, row ->
                    Row(
                        rowLayout.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(horizontalGap),
                    ) {
                        row.forEachIndexed { column, entry ->
                            key(entry.key) {
                                val cardFocus = detailFocus(entry.key)
                                LibraryCollectionCard(
                                    title = entry.name,
                                    artwork = entry.artwork,
                                    subtitle = "",
                                    portrait = true,
                                    modifier = Modifier
                                        .weight(1f)
                                        .focusRequester(cardFocus)
                                        .keepFocusVisible()
                                        .then(
                                            if (rowIndex == 0 && column == 0) Modifier.focusAnchor(libraryContentFocus)
                                            else Modifier
                                        )
                                        .onPreviewKeyEvent { event ->
                                            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                            val delta = when (event.key) {
                                                Key.DirectionUp -> -1
                                                Key.DirectionDown -> 1
                                                else -> return@onPreviewKeyEvent false
                                            }
                                            val next = rowIndex + delta
                                            if (next < 0) return@onPreviewKeyEvent false
                                            if (next >= rows.size) {
                                                return@onPreviewKeyEvent focusRow(event.key) { miniFocus }
                                            }
                                            val targetRow = rows[next]
                                            val target = detailFocus(targetRow[column.coerceAtMost(targetRow.lastIndex)].key)
                                            navScope.coroutineContext.cancelChildren()
                                            if (!focusRow(event.key) { target }) {
                                                navScope.launch {
                                                    target.requestAfterScroll { listState.scrollToItem(next + 1) }
                                                }
                                            }
                                            true
                                        }
                                        .focusProperties {
                                            if (column == 0) {
                                                left = leftFocus?.takeIf { it.attached }?.requester ?: FocusRequester.Cancel
                                            } else {
                                                left = detailFocus(row[column - 1].key)
                                            }
                                            if (column == row.lastIndex) right = FocusRequester.Cancel
                                            if (rowIndex == 0) {
                                                when {
                                                    searchBtnFocus.attached -> up = searchBtnFocus.requester
                                                    upFocus != null && upFocus.attached -> up = upFocus.requester
                                                    leftFocus == null && tab.attached -> up = tab.requester
                                                    navFocus != null -> up = navFocus
                                                }
                                            }
                                        }
                                        .onFocusChanged { if (it.isFocused) onFocus(cardFocus) },
                                    onClick = { onPickSubject(entry.subject) },
                                )
                            }
                        }
                        if (row.size < cols) {
                            repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }
}
