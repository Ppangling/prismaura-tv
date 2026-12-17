package tv.prism.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import tv.prism.library.Song
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.focusAnchor

/**
 * Contextual right-pane header actions for non-cloud Library categories (favorites, albums,
 * artists, playlists, recent), extracted from [LibraryPage] to keep the page coordinator concise.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FlowRowScope.LibraryNonCloudHeaderActions(
    libraryManage: Boolean,
    allChosen: Boolean,
    selectedCount: Int,
    batchVerb: String,
    batchUnit: String,
    canCreatePlaylist: Boolean,
    canImport: Boolean,
    canFind: Boolean,
    canManage: Boolean,
    filterActive: Boolean,
    findLabel: String,
    useSideRail: Boolean,
    leftRailAnchor: FocusAnchor?,
    activeRailAnchor: FocusAnchor,
    headerEdges: Modifier,
    selectAllFocus: FocusAnchor,
    batchConfirmFocus: FocusAnchor,
    headerFocus: FocusAnchor,
    createPlaylistFocus: FocusAnchor,
    importPlaylistFocus: FocusAnchor,
    filterButtonFocus: FocusAnchor,
    onToggleSelectAll: () -> Unit,
    onConfirmSelection: () -> Unit,
    onExitManage: () -> Unit,
    onCreatePlaylist: ((FocusRequester) -> Unit)?,
    onImportPlaylist: (FocusRequester) -> Unit,
    onToggleFind: () -> Unit,
    onEnterManage: () -> Unit,
    onRecordFocus: (FocusRequester) -> Unit,
) {
    if (libraryManage) {
        LibraryToolbarAction(
            if (allChosen) "取消全选" else "全选",
            onToggleSelectAll,
            Modifier.focusAnchor(selectAllFocus)
                .then(headerEdges)
                .focusProperties {
                    left = leftRailAnchor?.takeIf { it.attached }?.requester
                        ?: activeRailAnchor.takeIf { !useSideRail && it.attached }?.requester
                        ?: FocusRequester.Cancel
                }
                .onFocusChanged { if (it.isFocused) onRecordFocus(selectAllFocus.requester) },
        )
        LibraryToolbarAction(
            if (selectedCount > 0) "$batchVerb $selectedCount $batchUnit" else batchVerb,
            onConfirmSelection,
            modifier = Modifier.focusAnchor(batchConfirmFocus)
                .then(headerEdges)
                .onFocusChanged { if (it.isFocused) onRecordFocus(batchConfirmFocus.requester) },
            style = if (selectedCount > 0) LibraryActionStyle.Primary else LibraryActionStyle.Standard,
            enabled = selectedCount > 0,
            destructive = true,
        )
        LibraryToolbarAction(
            "退出管理",
            onExitManage,
            Modifier.focusAnchor(headerFocus)
                .then(headerEdges)
                .focusProperties { right = FocusRequester.Cancel }
                .onFocusChanged { if (it.isFocused) onRecordFocus(headerFocus.requester) },
            style = LibraryActionStyle.Quiet,
        )
        return
    }

    val leftmostHeaderLeft = leftRailAnchor?.takeIf { it.attached }?.requester
        ?: activeRailAnchor.takeIf { !useSideRail && it.attached }?.requester
        ?: FocusRequester.Cancel

    if (canCreatePlaylist) {
        LibraryToolbarAction(
            "新建歌单",
            { onCreatePlaylist?.invoke(createPlaylistFocus.requester) },
            Modifier.focusAnchor(createPlaylistFocus)
                .then(headerEdges)
                .focusProperties {
                    left = leftmostHeaderLeft
                    right = when {
                        canImport && importPlaylistFocus.attached -> importPlaylistFocus.requester
                        canFind && filterButtonFocus.attached -> filterButtonFocus.requester
                        canManage && headerFocus.attached -> headerFocus.requester
                        else -> FocusRequester.Cancel
                    }
                }
                .onFocusChanged { if (it.isFocused) onRecordFocus(createPlaylistFocus.requester) },
            style = LibraryActionStyle.Standard,
            icon = "plus",
        )
    }
    if (canImport) {
        LibraryToolbarAction(
            "导入歌单",
            { onImportPlaylist(importPlaylistFocus.requester) },
            headerEdges
                .focusAnchor(importPlaylistFocus)
                .focusProperties {
                    left = if (canCreatePlaylist && createPlaylistFocus.attached) {
                        createPlaylistFocus.requester
                    } else {
                        leftmostHeaderLeft
                    }
                    right = when {
                        canFind && filterButtonFocus.attached -> filterButtonFocus.requester
                        canManage && headerFocus.attached -> headerFocus.requester
                        else -> FocusRequester.Cancel
                    }
                }
                .onFocusChanged { if (it.isFocused) onRecordFocus(importPlaylistFocus.requester) },
            style = LibraryActionStyle.AccentSoft,
            enabled = true,
            icon = "import",
        )
    }
    if (canFind) {
        LibraryToolbarAction(
            if (filterActive) "收起查找" else findLabel,
            onToggleFind,
            Modifier.focusAnchor(filterButtonFocus)
                .focusProperties {
                    left = when {
                        canImport && importPlaylistFocus.attached -> importPlaylistFocus.requester
                        canCreatePlaylist && createPlaylistFocus.attached -> createPlaylistFocus.requester
                        else -> leftmostHeaderLeft
                    }
                    right = if (canManage && headerFocus.attached) {
                        headerFocus.requester
                    } else {
                        FocusRequester.Cancel
                    }
                }
                .then(headerEdges)
                .onFocusChanged { if (it.isFocused) onRecordFocus(filterButtonFocus.requester) },
            active = filterActive,
            icon = if (filterActive) "close" else "search",
        )
    }
    if (canManage) {
        LibraryToolbarAction(
            "管理",
            onEnterManage,
            Modifier.focusAnchor(headerFocus)
                .then(headerEdges)
                .focusProperties {
                    right = FocusRequester.Cancel
                    left = when {
                        canFind && filterButtonFocus.attached -> filterButtonFocus.requester
                        canImport && importPlaylistFocus.attached -> importPlaylistFocus.requester
                        canCreatePlaylist && createPlaylistFocus.attached -> createPlaylistFocus.requester
                        else -> leftmostHeaderLeft
                    }
                }
                .onFocusChanged { if (it.isFocused) onRecordFocus(headerFocus.requester) },
            style = LibraryActionStyle.Standard,
            enabled = true,
            icon = "checklist",
        )
    }
}

/**
 * Quick play / shuffle bar shown above track lists (favorites / recent) when tracks are visible.
 */
@Composable
internal fun LibraryTrackQuickPlayBar(
    matches: List<Song>,
    hasListContent: Boolean,
    filterActive: Boolean,
    useSideRail: Boolean,
    leftRailAnchor: FocusAnchor?,
    activeRailAnchor: FocusAnchor,
    firstHeaderAction: FocusAnchor?,
    filterInput: FocusAnchor,
    playAllFocus: FocusAnchor,
    shuffleFocus: FocusAnchor,
    contentFocus: FocusAnchor,
    navFocus: FocusRequester,
    miniFocus: FocusRequester,
    onFocusContent: () -> Boolean,
    onPlayAll: (List<Song>) -> Unit,
    onPlayShuffle: ((List<Song>) -> Unit)?,
    onRecordFocus: (FocusRequester) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 6.dp, end = 4.dp, top = 2.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LibraryToolbarAction(
            label = "播放全部",
            onClick = { onPlayAll(matches) },
            modifier = Modifier
                .focusAnchor(playAllFocus)
                .downToListOrMini(
                    hasContent = hasListContent,
                    contentAttached = contentFocus.attached,
                    onFocusContent = onFocusContent,
                    mini = miniFocus,
                )
                .focusProperties {
                    left = leftRailAnchor?.takeIf { it.attached }?.requester ?: FocusRequester.Cancel
                    right = if (matches.size > 1 && shuffleFocus.attached) shuffleFocus.requester else FocusRequester.Cancel
                    up = when {
                        filterActive && filterInput.attached -> filterInput.requester
                        firstHeaderAction?.attached == true -> firstHeaderAction.requester
                        !useSideRail && activeRailAnchor.attached -> activeRailAnchor.requester
                        else -> navFocus
                    }
                    if (contentFocus.attached) down = contentFocus.requester
                }
                .onFocusChanged { if (it.isFocused) onRecordFocus(playAllFocus.requester) },
            style = LibraryActionStyle.Standard,
            icon = "playOutline",
        )
        if (matches.size > 1) {
            LibraryToolbarAction(
                label = "随机播放",
                onClick = { onPlayShuffle?.invoke(matches) ?: onPlayAll(matches.shuffled()) },
                modifier = Modifier
                    .focusAnchor(shuffleFocus)
                    .downToListOrMini(
                        hasContent = hasListContent,
                        contentAttached = contentFocus.attached,
                        onFocusContent = onFocusContent,
                        mini = miniFocus,
                    )
                    .focusProperties {
                        left = if (playAllFocus.attached) playAllFocus.requester else FocusRequester.Cancel
                        right = FocusRequester.Cancel
                        up = when {
                            filterActive && filterInput.attached -> filterInput.requester
                            firstHeaderAction?.attached == true -> firstHeaderAction.requester
                            !useSideRail && activeRailAnchor.attached -> activeRailAnchor.requester
                            else -> navFocus
                        }
                        if (contentFocus.attached) down = contentFocus.requester
                    }
                    .onFocusChanged { if (it.isFocused) onRecordFocus(shuffleFocus.requester) },
                style = LibraryActionStyle.Quiet,
                icon = "shuffle",
            )
        }
    }
}
