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
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import tv.prism.library.SavedSubject
import tv.prism.library.MusicPlaylist
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalMiniPlayerClearance
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberVerticalFocusSearch
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.PrismEmptyState
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.resolveCollectionArtworks
import tv.prism.ui.widgets.upTo
import tv.prism.ui.widgets.uniqueComposeKeys
import tv.prism.ui.widgets.viewportScrollFade
import tv.prism.sources.MusicPlatform

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ColumnScope.LibraryCollections(
    subjectKind: String?,
    visibleSubjects: List<SavedSubject>,
    filterInput: FocusAnchor?,
    filterMessage: String?,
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
    registerPlaylist: (MusicPlaylist, FocusRequester) -> Unit,
    onDiscover: () -> Unit,
    onImport: () -> Unit,
    onPickSubject: (SavedSubject) -> Unit,
    onSubjectMenu: (SavedSubject, FocusRequester) -> Unit,
    onPickPlaylist: (MusicPlaylist) -> Unit,
    onPlaylistMenu: (MusicPlaylist, FocusRequester) -> Unit,
    gridColumns: Int = 6,
) {
    val c = LocalPrismColors.current
    val flexGrid = LocalPrismViewport.current.isCompactWidth
    val sheetCardWidth = if (flexGrid) null else 132.dp
    val revealSpec = rememberEdgeBringIntoViewSpec(12.dp)
    val firstSubject = visibleSubjects.firstOrNull()
    val (libraryRowLayout, focusLibraryRow) = rememberVerticalFocusSearch()
    val navScope = rememberCoroutineScope()
    DisposableEffect(subjectKind) {
        onDispose { navScope.coroutineContext.cancelChildren() }
    }
    Spacer(Modifier.height(8.dp))
    Box(Modifier.weight(1f).fillMaxWidth()) {
        val cols = gridColumns.coerceAtLeast(1)
        val localRows = (playlists.size + cols - 1) / cols
        val subjectRows = visibleSubjects.chunked(cols)
        val libraryCardRows =
            when {
                subjectKind != null ->
                    subjectRows.map { row ->
                        row.map { detailFocus("subject:${it.key}") }
                    }
                else ->
                    playlists.chunked(cols).map { row -> row.map { detailFocus("playlist:${it.id}") } } +
                        if (managing) emptyList()
                        else
                            savedSheets.chunked(cols).map { row ->
                                row.map {
                                    detailFocus("sheet:${it.key}")
                                }
                            }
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
                if (next >= libraryCardRows.size) {
                    return@onPreviewKeyEvent focusLibraryRow(event.key) { miniFocus }
                }
                val target = libraryCardRows[next].let { it[column.coerceAtMost(it.lastIndex)] }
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
            if (subjectRows.isEmpty()) {
                PrismEmptyState(
                    filterMessage ?: "在${if (subjectKind == "artist") "歌手" else "专辑"}详情页按「收藏」，就会收进这里",
                    "去发现".takeIf { filterMessage == null },
                    onDiscover,
                    emptyActionEdges,
                    centered = true,
                )
            } else
                CompositionLocalProvider(
                    LocalBringIntoViewSpec provides revealSpec,
                    LocalFocusRevealInScroll provides true,
                ) {
                val subjectRowKeys = remember(subjectRows) { uniqueComposeKeys(subjectRows) { "subject-row:${it.first().key}" } }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().padding(bottom = 10.dp).viewportScrollFade(listState),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 12.dp, bottom = maxOf(24.dp, LocalMiniPlayerClearance.current)),
                ) {
                    itemsIndexed(subjectRows, key = { index, _ -> subjectRowKeys[index] }) {
                        rowIndex,
                        row ->
                        Row(
                            libraryRowLayout.then(if (flexGrid) Modifier.fillMaxWidth() else Modifier),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            row.forEachIndexed { column, subject ->
                                val cardFocus = detailFocus("subject:${subject.key}")
                                LibraryCollectionCard(
                                    title = subject.title,
                                    artwork = subject.artwork,
                                    subtitle = "${subject.kindLabel} · ${subject.sourceName.ifBlank { "已收藏" }}",
                                    portrait = subject.kind == "artist",
                                    cardWidth = sheetCardWidth,
                                    modifier =
                                        (if (flexGrid) Modifier.weight(1f) else Modifier)
                                            .focusRequester(cardFocus)
                                            .keepFocusVisible()
                                            .then(libraryCardEdges(rowIndex, column))
                                            .then(
                                                if (subject === firstSubject)
                                                    Modifier.focusAnchor(libraryContentFocus)
                                                else Modifier
                                            )
                                            .focusProperties {
                                                if (subject in visibleSubjects.take(cols)) {
                                                    if (filterInput != null) upTo(filterInput)
                                                    else if (managing) upTo(libraryHeaderFocus, tab)
                                                    else upTo(tab)
                                                }
                                            }
                                            .onFocusChanged { if (it.isFocused) onFocus(cardFocus) },
                                    onLongPress =
                                        if (managing) null
                                        else {
                                            { onSubjectMenu(subject, cardFocus) }
                                        },
                                    selected = if (managing) subject.key in selectedKeys else null,
                                    onClick = { onPickSubject(subject) },
                                )
                            }
                            if (flexGrid && row.size < cols) {
                                repeat(cols - row.size) {
                                    Spacer(Modifier.weight(1f))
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
                PrismEmptyState(
                    filterMessage ?: "导入平台歌单，或在歌单详情页收藏，就会出现在这里",
                    "导入歌单".takeIf { filterMessage == null },
                    onImport,
                    emptyActionEdges,
                    centered = true,
                )
            } else
                CompositionLocalProvider(
                    LocalBringIntoViewSpec provides revealSpec,
                    LocalFocusRevealInScroll provides true,
                ) {
                val savedSheetRows = remember(savedSheets, cols) { savedSheets.chunked(cols) }
                val savedSheetRowKeys = remember(savedSheetRows) { uniqueComposeKeys(savedSheetRows) { "saved:${it.first().key}" } }
                LazyColumn(
                    Modifier.fillMaxSize().padding(bottom = 10.dp).viewportScrollFade(listState),
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 12.dp, bottom = maxOf(24.dp, LocalMiniPlayerClearance.current)),
                ) {
                    itemsIndexed(playlists.chunked(cols), key = { _, row -> "local:${row.first().id}" }) {
                        rowIndex,
                        row ->
                        Row(
                            libraryRowLayout.then(if (flexGrid) Modifier.fillMaxWidth() else Modifier),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            row.forEachIndexed { column, list ->
                                val platform = MusicPlatform.identify(list.platform)
                                val cardFocus = detailFocus("playlist:${list.id}")
                                val artworks = remember(list.songs) { resolveCollectionArtworks("", list.songs) }
                                registerPlaylist(list, cardFocus)
                                LibraryCollectionCard(
                                    title = list.name,
                                    artwork = "",
                                    subtitle = "${list.songs.size} 首 · ${platform.label}",
                                    cardWidth = sheetCardWidth,
                                    modifier =
                                        (if (flexGrid) Modifier.weight(1f) else Modifier)
                                            .focusRequester(cardFocus)
                                            .keepFocusVisible()
                                            .then(libraryCardEdges(rowIndex, column))
                                            .then(
                                                if (list == playlists.first())
                                                    Modifier.focusAnchor(libraryContentFocus)
                                                else Modifier
                                            )
                                            .focusProperties {
                                                if (list in playlists.take(cols)) {
                                                    if (filterInput != null) upTo(filterInput)
                                                    else if (managing) upTo(libraryHeaderFocus, tab)
                                                    else upTo(tab)
                                                }
                                            }
                                            .onFocusChanged { if (it.isFocused) onFocus(cardFocus) },
                                    selected = if (managing) list.id in selectedKeys else null,
                                    onLongPress =
                                        if (managing) null
                                        else {
                                            { onPlaylistMenu(list, cardFocus) }
                                        },
                                    collageArtworks = artworks,
                                    onClick = { onPickPlaylist(list) },
                                )
                            }
                            if (flexGrid && row.size < cols) {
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
                                    Box(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 10.dp).height(1.dp).background(c.line))
                                }
                                Text(
                                    "收藏的歌单",
                                    color = c.muted,
                                    fontSize = 13.sp,
                                    letterSpacing = .4.sp,
                                    modifier = Modifier.padding(top = if (playlists.isNotEmpty()) 2.dp else 14.dp, bottom = 2.dp),
                                )
                            }
                        }
                        itemsIndexed(
                            savedSheetRows,
                            key = { index, _ -> savedSheetRowKeys[index] },
                        ) { rowIndex, row ->
                            Row(
                                libraryRowLayout.then(if (flexGrid) Modifier.fillMaxWidth() else Modifier),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                row.forEachIndexed { column, subject ->
                                    val cardFocus = detailFocus("sheet:${subject.key}")
                                    LibraryCollectionCard(
                                        title = subject.title,
                                        artwork = subject.artwork,
                                        subtitle = subject.sourceName.ifBlank { "已收藏" },
                                        cardWidth = sheetCardWidth,
                                        modifier =
                                            (if (flexGrid) Modifier.weight(1f) else Modifier)
                                                .focusRequester(cardFocus)
                                                .keepFocusVisible()
                                                .then(
                                                    libraryCardEdges(
                                                        (playlists.size + cols - 1) / cols + rowIndex,
                                                        column,
                                                    )
                                                )
                                                .then(
                                                    if (
                                                        playlists.isEmpty() &&
                                                            subject == savedSheets.first()
                                                    )
                                                        Modifier.focusAnchor(libraryContentFocus)
                                                    else Modifier
                                                )
                                                .focusProperties {
                                                    if (
                                                        playlists.isEmpty() &&
                                                            subject in savedSheets.take(cols)
                                                    ) {
                                                        if (filterInput != null) upTo(filterInput)
                                                        else if (managing) upTo(libraryHeaderFocus, tab)
                                                        else upTo(tab)
                                                    }
                                                }
                                                .onFocusChanged {
                                                    if (it.isFocused) onFocus(cardFocus)
                                                },
                                        onLongPress = { onSubjectMenu(subject, cardFocus) },
                                        onClick = { onPickSubject(subject) },
                                    )
                                }
                                if (flexGrid && row.size < cols) {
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
