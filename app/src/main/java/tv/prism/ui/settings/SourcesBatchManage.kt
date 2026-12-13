package tv.prism.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismConfirmDialog
import tv.prism.ui.widgets.rememberFocus

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SourcesBatchToolbar(
    totalCount: Int,
    selectedCount: Int,
    disabledCount: Int,
    canEnableSelected: Boolean,
    canDisableSelected: Boolean,
    busy: Boolean,
    selectAllFocus: FocusRequester,
    doneFocus: FocusRequester,
    edgeToRail: Modifier,
    bodyFocusMemory: MutableState<FocusRequester?>,
    onToggleSelectAll: () -> Unit,
    onSelectDisabled: () -> Unit,
    onEnableSelected: () -> Unit,
    onDisableSelected: () -> Unit,
    onRequestRemoveSelected: () -> Unit,
    onDone: () -> Unit,
) {
    val c = LocalPrismColors.current
    val compactWidth = LocalPrismViewport.current.isCompactWidth
    val inTouchMode = rememberInTouchMode()
    val latestInTouchMode by rememberUpdatedState(inTouchMode)
    val allSelected = totalCount > 0 && selectedCount >= totalCount
    val hasSelection = selectedCount > 0
    var enableFocused by remember { mutableStateOf(false) }
    var disableFocused by remember { mutableStateOf(false) }
    LaunchedEffect(canEnableSelected, canDisableSelected, hasSelection) {
        if ((enableFocused && !canEnableSelected) || (disableFocused && !canDisableSelected)) {
            enableFocused = false
            disableFocused = false
            if (!latestInTouchMode) {
                runCatching { selectAllFocus.requestFocus() }
                    .onFailure { runCatching { doneFocus.requestFocus() } }
            }
        }
    }
    val hintText = when {
        inTouchMode && hasSelection -> "轻点下方音源调整勾选"
        inTouchMode -> "轻点下方音源进行勾选"
        hasSelection -> "按确定键调整勾选 · 返回键退出"
        else -> "按确定键勾选下方音源 · 返回键退出"
    }
    Column(
        Modifier.fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(if (compactWidth) 8.dp else 10.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                if (hasSelection) "已选 $selectedCount / $totalCount" else "批量管理",
                color = if (hasSelection) c.accent else c.foreground,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = if (compactWidth) Modifier.weight(1f) else Modifier,
            )
            if (!compactWidth) {
                Text(
                    hintText,
                    color = c.muted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            PrismAction(
                "完成",
                onDone,
                Modifier.focusRequester(doneFocus)
                    .then(edgeToRail)
                    .rememberFocus(bodyFocusMemory),
                primary = !hasSelection,
                compact = compactWidth,
            )
        }
        if (compactWidth) {
            Text(
                hintText,
                color = c.muted,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PrismAction(
                if (allSelected) "取消全选" else "全选",
                onToggleSelectAll,
                Modifier.focusRequester(selectAllFocus)
                    .then(edgeToRail)
                    .rememberFocus(bodyFocusMemory),
                icon = "check",
                active = allSelected,
                compact = compactWidth,
            )
            if (disabledCount > 0) {
                PrismAction(
                    "选已停用 ($disabledCount)",
                    onSelectDisabled,
                    Modifier.rememberFocus(bodyFocusMemory),
                    compact = compactWidth,
                )
            }
            if (!hasSelection) {
                Box(Modifier.height(36.dp), contentAlignment = Alignment.CenterStart) {
                    Text(
                        "勾选后可批量启停或移除",
                        color = c.muted,
                        fontSize = 12.sp,
                        maxLines = 1,
                    )
                }
            } else {
                if (canEnableSelected) {
                    PrismAction(
                        "启用",
                        { if (!busy) onEnableSelected() },
                        Modifier.onFocusChanged { enableFocused = it.isFocused }
                            .rememberFocus(bodyFocusMemory),
                        compact = compactWidth,
                    )
                }
                if (canDisableSelected) {
                    PrismAction(
                        "停用",
                        { if (!busy) onDisableSelected() },
                        Modifier.onFocusChanged { disableFocused = it.isFocused }
                            .rememberFocus(bodyFocusMemory),
                        compact = compactWidth,
                    )
                }
                PrismAction(
                    "移除 ($selectedCount)",
                    { if (!busy) onRequestRemoveSelected() },
                    Modifier.rememberFocus(bodyFocusMemory),
                    destructive = true,
                    icon = "trash",
                    compact = compactWidth,
                )
            }
        }
    }
}

@Composable
internal fun SourcesBatchRemoveConfirmDialog(
    count: Int,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    PrismConfirmDialog(
        title = "移除已选的 $count 个音源？",
        message = "移除后将清理这些音源的登录配置与缓存；歌单、收藏和播放记录都会保留。",
        confirmLabel = if (busy) "正在移除…" else "确认移除",
        destructive = true,
        onDismiss = onDismiss,
        onConfirm = { if (!busy) onConfirm() },
    )
}
