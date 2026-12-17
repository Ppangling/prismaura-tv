package tv.prism.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.library.MusicPlaylist
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.widgets.*

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LibraryPlaylistDetailHeader(
    selectedPlaylist: MusicPlaylist,
    listName: String,
    songsCount: Int,
    libraryManage: Boolean,
    librarySelectedCount: Int,
    manageTargetsCount: Int,
    batchVerb: String,
    batchUnit: String,
    allChosen: Boolean,
    canFind: Boolean,
    filterActive: Boolean,
    filterTerm: String = "",
    filteredSongsCount: Int? = null,
    filterPending: Boolean = false,
    findLabel: String,
    isTv: Boolean,
    headerEdges: Modifier,
    backFocus: FocusAnchor,
    headerFocus: FocusAnchor,
    batchConfirmFocus: FocusAnchor,
    filterButtonFocus: FocusAnchor,
    filterInputFocus: FocusAnchor,
    onToggleSelectAll: () -> Unit,
    onConfirmSelection: () -> Unit,
    onExitManage: () -> Unit,
    onPlayAll: () -> Unit,
    resumeIndex: Int? = null,
    onResumeFrom: ((Int) -> Unit)? = null,
    onToggleFind: () -> Unit,
    onEnterManage: () -> Unit,
    onClosePlaylist: () -> Unit,
    selectAllFocus: FocusAnchor,
    stackHeader: Boolean,
    navFocus: FocusRequester,
    downFocus: FocusAnchor?,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val shortHeight = viewport.isShortHeight
    val detailCanAct = manageTargetsCount > 0
    val filteringResults = filterActive && filterTerm.isNotBlank()
    val playableCount = if (filteringResults) (filteredSongsCount ?: 0) else songsCount
    val canPlayNow = !filterPending && playableCount > 0
    val resumable = !filteringResults && resumeIndex != null && resumeIndex > 0 && onResumeFrom != null
    val effectiveStackHeader = stackHeader ||
        (resumable && canFind && viewport.pageBodyWidth < 760.dp) ||
        (!libraryManage && canPlayNow && canFind && viewport.pageBodyWidth < 620.dp)
    val mergedBack = shortHeight && !isTv
    val inlineBack = mergedBack && !effectiveStackHeader
    val playAllLabel = when {
        filteringResults -> "播放结果 · $playableCount 首"
        resumable -> "继续播放 · 第 ${resumeIndex!! + 1} 首"
        else -> "播放全部"
    }
    val showEmptyBackAction = !detailCanAct && !mergedBack
    val manageFocus = remember { FocusAnchor() }
    val firstActionAnchor = when {
        libraryManage -> selectAllFocus
        canPlayNow -> headerFocus
        canFind -> filterButtonFocus
        detailCanAct -> manageFocus
        showEmptyBackAction -> headerFocus
        else -> null
    }
    val coverSize = if (shortHeight) 34.dp else 44.dp
    val coverShape = RoundedCornerShape(if (shortHeight) 8.dp else 10.dp)
    val coverRim = if (c.isLight) Color.Black.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.09f)
    if (!shortHeight) Spacer(Modifier.height(12.dp))
    val infoContent = @Composable { rowMod: Modifier ->
        Row(rowMod, verticalAlignment = Alignment.CenterVertically) {
            if (mergedBack) {
                val iconOnly = viewport.isTightBody
                PrismInteractiveSurface(
                    onClick = onClosePlaylist,
                    modifier = Modifier.heightIn(min = 34.dp).focusAnchor(backFocus).focusProperties {
                        left = FocusRequester.Cancel
                        up = navFocus
                        if (inlineBack) {
                            right = firstActionAnchor?.takeIf { it.attached }?.requester ?: FocusRequester.Cancel
                            down = downFocus?.takeIf { it.attached }?.requester ?: FocusRequester.Cancel
                        } else {
                            right = FocusRequester.Cancel
                            down = firstActionAnchor?.takeIf { it.attached }?.requester
                                ?: downFocus?.takeIf { it.attached }?.requester ?: FocusRequester.Cancel
                        }
                    },
                    shape = RoundedCornerShape(50),
                    focusScale = 1f,
                    focusRing = c.focus,
                    role = Role.Button,
                    contentDescription = "返回歌单",
                    backgroundColor = c.lift,
                    contentPadding = PaddingValues(horizontal = if (iconOnly) 10.dp else 11.dp, vertical = 6.dp),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Glyph("back", Modifier.size(15.dp), c.foreground.copy(alpha = .9f))
                        if (!iconOnly) Text("返回", color = c.foreground, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                    }
                }
                Spacer(Modifier.width(if (iconOnly) 8.dp else 10.dp))
            }
            Box(Modifier.size(coverSize).clip(coverShape)) {
                MusicCollageArtwork(
                    title = selectedPlaylist.name,
                    explicitArtwork = "",
                    songs = selectedPlaylist.songs,
                    modifier = Modifier.fillMaxSize(),
                    sampleSize = 160,
                    tileSampleSize = 96,
                )
                Box(Modifier.fillMaxSize().border(0.75.dp, coverRim, coverShape))
            }
            Spacer(Modifier.width(if (shortHeight) 10.dp else 12.dp))
            if (shortHeight) {
                val primaryText = if (libraryManage) "管理" else listName
                val secondaryText = if (libraryManage) "已选 $librarySelectedCount / $manageTargetsCount $batchUnit" else "$songsCount 首"
                PrismPrimaryFirstRow(
                    modifier = Modifier.weight(1f, fill = false),
                    gap = 6.dp,
                    primaryMaxFraction = 0.78f,
                    minPrimaryWidth = if (libraryManage) 36.dp else 96.dp,
                    minSecondaryWidth = if (libraryManage) 72.dp else 32.dp,
                    foldThreshold = if (libraryManage) 136.dp else 160.dp,
                    fillMaxWidth = false,
                    primary = {
                        Text(
                            primaryText,
                            color = if (libraryManage) c.accent else c.foreground,
                            fontSize = if (libraryManage) 15.sp else 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    separator = { Text("·", color = c.muted.copy(alpha = 0.7f), fontSize = 12.sp, maxLines = 1) },
                    secondary = {
                        Text(secondaryText, color = c.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                )
            } else if (libraryManage) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "管理",
                        color = c.accent,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    Text(
                        if (librarySelectedCount == 0) "已选 0 / $manageTargetsCount $batchUnit"
                        else "已选 $librarySelectedCount / $manageTargetsCount $batchUnit",
                        color = c.muted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                Column(
                    Modifier.weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        listName,
                        color = c.foreground,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "$songsCount 首",
                        color = c.muted,
                        fontSize = 12.5.sp,
                        maxLines = 1,
                    )
                }
            }
        }
    }
    val actionsContent = @Composable {
        if (libraryManage) {
            LibraryToolbarAction(
                if (allChosen) "取消全选" else "全选",
                onToggleSelectAll,
                Modifier.focusAnchor(selectAllFocus)
                    .then(headerEdges)
                    .focusProperties { if (inlineBack && backFocus.attached) left = backFocus.requester },
            )
            LibraryToolbarAction(
                if (librarySelectedCount > 0) "$batchVerb $librarySelectedCount $batchUnit" else batchVerb,
                onConfirmSelection,
                modifier = Modifier.focusAnchor(batchConfirmFocus).then(headerEdges),
                style = if (librarySelectedCount > 0) LibraryActionStyle.Primary else LibraryActionStyle.Standard,
                enabled = librarySelectedCount > 0,
                destructive = true,
            )
            LibraryToolbarAction(
                "退出管理",
                onExitManage,
                Modifier.focusAnchor(headerFocus).then(headerEdges),
                style = LibraryActionStyle.Quiet,
            )
        } else {
            val leftBackEdge = Modifier.focusProperties {
                left = if ((!shortHeight || inlineBack) && !isTv && backFocus.attached) {
                    backFocus.requester
                } else {
                    FocusRequester.Cancel
                }
            }
            LibraryToolbarAction(
                playAllLabel,
                if (resumable) ({ onResumeFrom!!.invoke(resumeIndex!!) }) else onPlayAll,
                headerEdges.then(
                    if (canPlayNow) {
                        Modifier.focusAnchor(headerFocus).then(leftBackEdge)
                    } else Modifier
                ),
                style = if (resumable) LibraryActionStyle.Primary else LibraryActionStyle.Standard,
                enabled = canPlayNow,
                icon = "playOutline",
            )
            if (resumable) {
                LibraryToolbarAction(
                    "从头播放",
                    onPlayAll,
                    headerEdges,
                    style = LibraryActionStyle.Standard,
                    enabled = canPlayNow,
                )
            }
            if (canFind) {
                LibraryToolbarAction(
                    if (filterActive) "收起查找" else findLabel,
                    onToggleFind,
                    Modifier.focusAnchor(filterButtonFocus)
                        .then(if (!canPlayNow) leftBackEdge else Modifier)
                        .focusProperties { if (filterInputFocus.attached) down = filterInputFocus.requester }
                        .then(headerEdges),
                    active = filterActive,
                    icon = if (filterActive) "close" else "search",
                )
            }
            LibraryToolbarAction(
                "管理",
                onEnterManage,
                Modifier
                    .then(if (detailCanAct) Modifier.focusAnchor(manageFocus) else Modifier)
                    .then(if (!canPlayNow && !canFind && detailCanAct) leftBackEdge else Modifier)
                    .then(headerEdges),
                style = LibraryActionStyle.Standard,
                enabled = detailCanAct,
                icon = "checklist",
            )
            if (showEmptyBackAction) {
                LibraryToolbarAction(
                    "返回歌单",
                    onClosePlaylist,
                    Modifier.focusAnchor(headerFocus)
                        .then(if (!canPlayNow && !canFind && !detailCanAct) leftBackEdge else Modifier)
                        .then(headerEdges),
                )
            }
        }
    }
    Column(Modifier.fillMaxWidth()) {
        if (effectiveStackHeader) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(if (shortHeight) 6.dp else 10.dp)) {
                infoContent(Modifier.fillMaxWidth())
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(if (shortHeight) 8.dp else 10.dp),
                    verticalArrangement = Arrangement.spacedBy(if (shortHeight) 6.dp else 8.dp),
                ) {
                    actionsContent()
                }
            }
        } else {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (shortHeight) 10.dp else 12.dp),
            ) {
                infoContent(Modifier.weight(1f))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (shortHeight) 8.dp else 10.dp),
                ) {
                    actionsContent()
                }
            }
        }
        Spacer(Modifier.height(if (shortHeight) 6.dp else 10.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
    }
}
