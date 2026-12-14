package tv.prism.ui.library

import android.os.Build
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tv.prism.library.Song
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Input
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalMiniPlayerClearance
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PhoneFillButton
import tv.prism.ui.widgets.PrismEmptyState
import tv.prism.ui.widgets.PrismTrackHeader
import tv.prism.ui.widgets.PrismTrackRow
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.uniqueComposeKeys
import tv.prism.ui.widgets.upTo
import tv.prism.ui.widgets.viewportScrollFade

@Composable
internal fun ColumnScope.LibraryTrackList(
    songs: List<Song>,
    highlight: String,
    filterInput: FocusAnchor?,
    managing: Boolean,
    selectedKeys: Set<String>,
    allSelected: Boolean = false,
    onToggleSelectAll: (() -> Unit)? = null,
    currentSongKey: String?,
    mvCapableIds: Set<String>,
    favoriteKeys: Set<String> = emptySet(),
    emptyMessage: String,
    emptyAction: (() -> Unit)?,
    emptyActionEdges: Modifier,
    listState: LazyListState,
    entry: FocusAnchor,
    tab: FocusAnchor?,
    header: FocusAnchor,
    trackFocus: (String) -> FocusRequester,
    onFocus: (FocusRequester) -> Unit,
    registerTrack: (Song, FocusRequester) -> Unit,
    onPick: (Song) -> Unit,
    onMenu: (Song) -> Unit,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val selectAllAnchor = remember { FocusAnchor() }
    Spacer(Modifier.height(8.dp))
    val showLibraryDuration = remember(viewport.isCompactBody, songs) {
        !viewport.isCompactBody && songs.any { it.durationSeconds > 0 }
    }
    PrismTrackHeader(
        managing = managing,
        showDuration = showLibraryDuration,
        allSelected = allSelected,
        onToggleSelectAll = if (managing && songs.isNotEmpty()) onToggleSelectAll else null,
        selectAllModifier = Modifier
            .focusAnchor(selectAllAnchor)
            .focusProperties {
                left = FocusRequester.Cancel
                when {
                    filterInput != null -> upTo(filterInput)
                    tab != null -> upTo(tab)
                    else -> upTo(header)
                }
                if (entry.attached) down = entry.requester
            }
            .onFocusChanged { if (it.isFocused) onFocus(selectAllAnchor.requester) },
    )
    if (managing || !viewport.isCompactBody) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
    }
    if (songs.isEmpty()) {
        PrismEmptyState(
            emptyMessage,
            if (emptyAction != null) "去发现" else null,
            { emptyAction?.invoke() },
            emptyActionEdges,
            centered = true,
        )
    } else {
        val rowKeys = remember(songs) { uniqueComposeKeys(songs) { it.key } }
        val revealSpec = rememberEdgeBringIntoViewSpec(12.dp)
        @OptIn(ExperimentalFoundationApi::class)
        CompositionLocalProvider(
            LocalBringIntoViewSpec provides revealSpec,
            LocalFocusRevealInScroll provides true,
        ) {
            LazyColumn(
                Modifier.weight(1f).padding(top = 4.dp, bottom = 10.dp).viewportScrollFade(listState),
                state = listState,
                contentPadding = PaddingValues(top = 6.dp, bottom = maxOf(6.dp, LocalMiniPlayerClearance.current)),
            ) {
                itemsIndexed(songs, key = { index, _ -> rowKeys[index] }) { index, song ->
                    val rowFocus = if (index == 0) entry.requester else trackFocus(song.key)
                    registerTrack(song, rowFocus)
                    val rowMenu: (() -> Unit)? = if (managing) null else { -> onMenu(song) }
                    PrismTrackRow(
                        song,
                        index,
                        { onPick(song) },
                        modifier =
                            (if (index == 0)
                                    Modifier.focusAnchor(entry).focusProperties {
                                        when {
                                            managing && selectAllAnchor.attached -> upTo(selectAllAnchor)
                                            filterInput != null -> upTo(filterInput)
                                            tab != null -> upTo(tab)
                                            else -> upTo(header)
                                        }
                                    }
                                else Modifier.focusRequester(rowFocus))
                                /* 迷你条按上回到离开时的那一行，而不是页首 tab。 */
                                .onFocusChanged { if (it.isFocused) onFocus(rowFocus) },
                        current = currentSongKey == song.key,
                        showMv = song.pluginId in mvCapableIds,
                        favorite = song.key in favoriteKeys,
                        showDuration = showLibraryDuration,
                        onLongPress = rowMenu,
                        selected = if (managing) song.key in selectedKeys else null,
                        highlight = highlight,
                    )
                }
            }
        }
    }
}

@Composable
internal fun LibraryFilterField(
    query: String,
    onQuery: (String) -> Unit,
    field: String,
    input: FocusAnchor,
    button: FocusRequester,
    results: FocusAnchor,
    mini: FocusRequester,
    fillOnPhone: (field: String, query: String, onReturn: () -> Unit, onQuery: (String) -> Unit) -> Unit,
) {
    val c = LocalPrismColors.current
    val inputColors = remember(c) {
        c.copy(
            panel = c.lift,
            line = c.line.copy(alpha = c.line.alpha * 0.65f),
        )
    }
    val phone = remember { FocusAnchor() }
    val scope = rememberCoroutineScope()
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 6.dp, end = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(LocalPrismColors provides inputColors) {
            Input(
                query, onQuery,
                if (Build.VERSION.SDK_INT >= 29) "${field}或拼音首字母" else field,
                Modifier.weight(1f).focusAnchor(input).focusProperties {
                    up = button
                    down = if (results.attached) results.requester else mini
                    if (phone.attached) right = phone.requester
                },
                manualKeyboard = true,
                downTarget = results,
                onSubmit = { if (!results.requestIfAttached()) mini.requestFocus() },
            )
        }
        PhoneFillButton(
            "手机代填查找关键词",
            {
                fillOnPhone(field, query, {
                    scope.launch {
                        repeat(2) { withFrameNanos {} }
                        phone.requestIfAttached()
                    }
                }, onQuery)
            },
            Modifier.focusAnchor(phone).focusProperties {
                if (input.attached) left = input.requester
                up = button
                down = if (results.attached) results.requester else mini
            },
        )
    }
}

@Composable
internal fun <T> filteredLibraryItems(
    items: List<T>,
    term: String,
    matches: (T, String) -> Boolean,
): List<T>? = key(items, term) {
    produceState<List<T>?>(if (term.isEmpty()) items else null) {
        if (term.isNotEmpty()) {
            value = withContext(Dispatchers.Default) {
                items.filter {
                    currentCoroutineContext().ensureActive()
                    matches(it, term)
                }
            }
        }
    }.value
}
