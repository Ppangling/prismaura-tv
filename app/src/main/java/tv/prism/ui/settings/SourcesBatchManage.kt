package tv.prism.ui.settings

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import tv.prism.sources.Plugin
import tv.prism.sources.Plugins
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.LocalShellTabActive
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismCheckmark
import tv.prism.ui.widgets.PrismConfirmDialog
import tv.prism.ui.widgets.PrismContentDialog
import tv.prism.ui.widgets.RestoreFocusAfterDialog
import tv.prism.ui.widgets.SettingsDivider
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberFocus
import tv.prism.ui.widgets.tvClickable
import tv.prism.ui.widgets.viewportScrollFade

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
    val showSelectDisabled = disabledCount > 0
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val tabActive = LocalShellTabActive.current
    var selectDisabledFocused by remember { mutableStateOf(false) }
    var enableFocused by remember { mutableStateOf(false) }
    var disableFocused by remember { mutableStateOf(false) }
    var removeFocused by remember { mutableStateOf(false) }
    val latestShowSelectDisabled by rememberUpdatedState(showSelectDisabled)
    val latestCanEnable by rememberUpdatedState(canEnableSelected)
    val latestCanDisable by rememberUpdatedState(canDisableSelected)
    val latestHasSelection by rememberUpdatedState(hasSelection)
    LaunchedEffect(showSelectDisabled, canEnableSelected, canDisableSelected, hasSelection, windowFocused, tabActive) {
        val lost = (selectDisabledFocused && !showSelectDisabled) ||
            (enableFocused && !canEnableSelected) ||
            (disableFocused && !canDisableSelected) ||
            (removeFocused && !hasSelection)
        if (lost && windowFocused && tabActive) {
            if (!showSelectDisabled) selectDisabledFocused = false
            if (!canEnableSelected) enableFocused = false
            if (!canDisableSelected) disableFocused = false
            if (!hasSelection) removeFocused = false
            if (!latestInTouchMode) {
                withFrameNanos { }
                if (!runCatching { selectAllFocus.requestFocus() }.getOrDefault(false)) {
                    runCatching { doneFocus.requestFocus() }
                }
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
            if (showSelectDisabled) {
                PrismAction(
                    "选已停用 ($disabledCount)",
                    onSelectDisabled,
                    Modifier.onFocusChanged { if (it.hasFocus || latestShowSelectDisabled) selectDisabledFocused = it.hasFocus }
                        .rememberFocus(bodyFocusMemory),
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
                        Modifier.onFocusChanged { if (it.hasFocus || latestCanEnable) enableFocused = it.hasFocus }
                            .rememberFocus(bodyFocusMemory),
                        compact = compactWidth,
                    )
                }
                if (canDisableSelected) {
                    PrismAction(
                        "停用",
                        { if (!busy) onDisableSelected() },
                        Modifier.onFocusChanged { if (it.hasFocus || latestCanDisable) disableFocused = it.hasFocus }
                            .rememberFocus(bodyFocusMemory),
                        compact = compactWidth,
                    )
                }
                PrismAction(
                    "移除 ($selectedCount)",
                    { if (!busy) onRequestRemoveSelected() },
                    Modifier.onFocusChanged { if (it.hasFocus || latestHasSelection) removeFocused = it.hasFocus }
                        .rememberFocus(bodyFocusMemory),
                    destructive = true,
                    icon = "trash",
                    compact = compactWidth,
                )
            }
        }
    }
}

/**
 * Room-04/05 batch management drawer opened from「更新与订阅 → 批量管理」.
 * Supports select-all, select-disabled, batch enable/disable, and confirmed destructive removal.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun SourcesBatchManageDialog(
    installedPlugins: List<Plugin>,
    plugins: Plugins,
    busyState: MutableState<Boolean>,
    operationScope: CoroutineScope,
    onStatus: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val compact = viewport.isCompactWidth || viewport.isShortHeight
    val inTouchMode = rememberInTouchMode()
    val latestInTouchMode by rememberUpdatedState(inTouchMode)
    var busy by busyState
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var confirmRemove by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf("") }
    val selectAllFocus = remember { FocusRequester() }
    val closeFocus = remember { FocusRequester() }
    val listState = rememberLazyListState()

    LaunchedEffect(installedPlugins) {
        val activeIds = installedPlugins.mapTo(HashSet()) { it.id }
        if (selectedIds.any { it !in activeIds }) {
            selectedIds = selectedIds.intersect(activeIds)
        }
        if (installedPlugins.isEmpty()) {
            confirmRemove = false
            onDismiss()
        }
    }

    val selectedPlugins = remember(installedPlugins, selectedIds) {
        installedPlugins.filter { it.id in selectedIds }
    }
    val disabledIds = remember(installedPlugins) {
        installedPlugins.filterNot { it.enabled }.mapTo(LinkedHashSet()) { it.id }
    }
    val allSelected = installedPlugins.isNotEmpty() && selectedIds.size >= installedPlugins.size
    val canEnableSelected = selectedPlugins.any { !it.enabled }
    val canDisableSelected = selectedPlugins.any { it.enabled }

    PrismContentDialog(
        title = "批量管理",
        subtitle = feedback.ifBlank { "勾选后批量启用、停用或移除已安装音源" },
        onDismiss = onDismiss,
        initialFocus = selectAllFocus,
        width = 580.dp,
        closeFocus = closeFocus,
        scrollable = false,
    ) {
        val dialogWindowFocused = LocalWindowInfo.current.isWindowFocused
        val showSelectDisabled = disabledIds.isNotEmpty()
        val hasSelection = selectedPlugins.isNotEmpty()
        var selectDisabledFocused by remember { mutableStateOf(false) }
        var enableFocused by remember { mutableStateOf(false) }
        var disableFocused by remember { mutableStateOf(false) }
        var removeFocused by remember { mutableStateOf(false) }
        val latestShowSelectDisabled by rememberUpdatedState(showSelectDisabled)
        val latestCanEnable by rememberUpdatedState(canEnableSelected)
        val latestCanDisable by rememberUpdatedState(canDisableSelected)
        val latestHasSelection by rememberUpdatedState(hasSelection)
        LaunchedEffect(
            showSelectDisabled,
            canEnableSelected,
            canDisableSelected,
            hasSelection,
            confirmRemove,
            dialogWindowFocused,
        ) {
            val lost = (selectDisabledFocused && !showSelectDisabled) ||
                (enableFocused && !canEnableSelected) ||
                (disableFocused && !canDisableSelected) ||
                (removeFocused && !hasSelection)
            if (lost && !confirmRemove && dialogWindowFocused) {
                if (!showSelectDisabled) selectDisabledFocused = false
                if (!canEnableSelected) enableFocused = false
                if (!canDisableSelected) disableFocused = false
                if (!hasSelection) removeFocused = false
                if (!latestInTouchMode) {
                    withFrameNanos { }
                    if (!runCatching { selectAllFocus.requestFocus() }.getOrDefault(false)) {
                        runCatching { closeFocus.requestFocus() }
                    }
                }
            }
        }
        RestoreFocusAfterDialog(confirmRemove, selectAllFocus, closeFocus)
        Column(
            Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "已选 ${selectedPlugins.size} / ${installedPlugins.size}",
                color = if (selectedPlugins.isNotEmpty()) c.accent else c.muted,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
            )
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PrismAction(
                    label = if (allSelected) "取消全选" else "全选",
                    onClick = {
                        feedback = ""
                        selectedIds = if (allSelected) emptySet() else installedPlugins.mapTo(LinkedHashSet()) { it.id }
                    },
                    modifier = Modifier.focusRequester(selectAllFocus),
                    icon = "check",
                    active = allSelected,
                    compact = compact,
                )
                if (showSelectDisabled) {
                    PrismAction(
                        label = "选已停用 ${disabledIds.size}",
                        onClick = {
                            feedback = ""
                            selectedIds = disabledIds
                        },
                        modifier = Modifier.onFocusChanged { if (it.hasFocus || latestShowSelectDisabled) selectDisabledFocused = it.hasFocus },
                        compact = compact,
                    )
                }
                if (canEnableSelected) {
                    PrismAction(
                        label = "启用",
                        onClick = {
                            if (busy) return@PrismAction
                            val ids = selectedPlugins.filter { !it.enabled }.map { it.id }
                            if (ids.isEmpty()) return@PrismAction
                            operationScope.launch {
                                busy = true
                                try {
                                    plugins.setEnabled(ids, true)
                                    feedback = "已启用 ${ids.size} 个音源"
                                    selectedIds = emptySet()
                                    onStatus(feedback)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    feedback = e.message ?: "批量启用失败"
                                    onStatus(feedback)
                                } finally {
                                    busy = false
                                }
                            }
                        },
                        modifier = Modifier.onFocusChanged { if (it.hasFocus || latestCanEnable) enableFocused = it.hasFocus },
                        enabled = !busy,
                        compact = compact,
                    )
                }
                if (canDisableSelected) {
                    PrismAction(
                        label = "停用",
                        onClick = {
                            if (busy) return@PrismAction
                            val ids = selectedPlugins.filter { it.enabled }.map { it.id }
                            if (ids.isEmpty()) return@PrismAction
                            operationScope.launch {
                                busy = true
                                try {
                                    plugins.setEnabled(ids, false)
                                    feedback = "已停用 ${ids.size} 个音源"
                                    selectedIds = emptySet()
                                    onStatus(feedback)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    feedback = e.message ?: "批量停用失败"
                                    onStatus(feedback)
                                } finally {
                                    busy = false
                                }
                            }
                        },
                        modifier = Modifier.onFocusChanged { if (it.hasFocus || latestCanDisable) disableFocused = it.hasFocus },
                        enabled = !busy,
                        compact = compact,
                    )
                }
                if (hasSelection) {
                    PrismAction(
                        label = "移除 (${selectedPlugins.size})",
                        onClick = { if (!busy) confirmRemove = true },
                        modifier = Modifier.onFocusChanged { if (it.hasFocus || latestHasSelection) removeFocused = it.hasFocus },
                        destructive = true,
                        icon = "trash",
                        enabled = !busy,
                        compact = compact,
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            val revealSpec = rememberEdgeBringIntoViewSpec(10.dp)
            CompositionLocalProvider(
                LocalBringIntoViewSpec provides revealSpec,
                LocalFocusRevealInScroll provides true,
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth()
                        .heightIn(max = if (viewport.isShortHeight) 150.dp else 320.dp)
                        .viewportScrollFade(listState),
                ) {
                    itemsIndexed(installedPlugins, key = { _, p -> p.id }) { index, plugin ->
                        if (index > 0) SettingsDivider()
                        val checked = plugin.id in selectedIds
                        val rowShape = RoundedCornerShape(10.dp)
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .keepFocusVisible()
                                .auraFocus(shape = rowShape, scale = 1f, ring = c.focus)
                                .clip(rowShape)
                                .then(
                                    if (checked) {
                                        Modifier
                                            .background(c.accent.copy(alpha = 0.09f))
                                            .border(1.dp, c.accent.copy(alpha = 0.32f), rowShape)
                                    } else {
                                        Modifier
                                    },
                                )
                                .semantics { selected = checked }
                                .tvClickable(
                                    onClick = {
                                        feedback = ""
                                        selectedIds = if (checked) selectedIds - plugin.id else selectedIds + plugin.id
                                    },
                                    role = Role.Checkbox,
                                )
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            PrismCheckmark(checked = checked, size = 19.dp)
                            Text(
                                text = String.format(Locale.US, "%02d", index + 1),
                                color = c.muted.copy(alpha = 0.8f),
                                fontSize = 12.sp,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                                modifier = Modifier.width(24.dp),
                            )
                            Text(
                                text = plugin.displayName,
                                color = if (plugin.enabled) c.foreground else c.muted,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = if (plugin.enabled) "已启用" else "已停用",
                                color = if (plugin.enabled) c.muted else c.muted.copy(alpha = 0.72f),
                                fontSize = 12.sp,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }

    if (confirmRemove) {
        val targets = selectedPlugins.map { it.id }
        if (targets.isEmpty()) {
            confirmRemove = false
        } else {
            SourcesBatchRemoveConfirmDialog(
                count = targets.size,
                busy = busy,
                onDismiss = { confirmRemove = false },
                onConfirm = {
                    operationScope.launch {
                        busy = true
                        try {
                            val removedCount = plugins.remove(targets)
                            selectedIds = emptySet()
                            confirmRemove = false
                            feedback = "已移除 $removedCount 个音源"
                            onStatus(feedback)
                            if (plugins.state.value.plugins.isEmpty()) onDismiss()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            feedback = e.message ?: "批量移除失败"
                            onStatus(feedback)
                            confirmRemove = false
                        } finally {
                            busy = false
                        }
                    }
                },
            )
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
        "移除选中的 $count 个音源？",
        "会清除这些音源的配置和登录信息，本机歌单、收藏和播放记录都会保留。",
        if (busy) "移除中…" else "确认移除",
        onDismiss = onDismiss,
        onConfirm = { if (!busy) onConfirm() },
        destructive = true,
        confirmIcon = "trash",
    )
}
