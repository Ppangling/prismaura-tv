package tv.prism.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.tv.material3.Text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import tv.prism.sources.AccountStatus
import tv.prism.sources.Plugin
import tv.prism.sources.Plugins
import tv.prism.sources.PluginsState
import tv.prism.sources.SyncResult
import tv.prism.sources.accountInfoState
import tv.prism.sources.reorderPlugins
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.PluginViewModel
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismSwitchRow
import tv.prism.ui.widgets.RestoreFocusAfterDialog
import tv.prism.ui.widgets.SettingsCard
import tv.prism.ui.widgets.SettingsDivider
import tv.prism.ui.widgets.SettingsRow
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.leftTo
import tv.prism.ui.widgets.rememberFocus
import tv.prism.ui.widgets.requestIfAttached

private data class SourceSlotBounds(val top: Float, val height: Float) {
    val center: Float get() = top + height / 2f
}

private data class PendingSourceRemovalFocus(
    val removedId: String,
    val neighborIds: List<String>,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SourcesPage(
    pluginViewModel: PluginViewModel,
    plugins: Plugins,
    state: PluginsState,
    busyState: MutableState<Boolean>,
    updateProgress: MutableState<Pair<String, String>?>,
    operationScope: CoroutineScope,
    pluginsFocus: FocusRequester,
    railFocus: FocusAnchor,
    sourceActionFocus: FocusAnchor,
    addFocus: FocusRequester,
    entryEdge: Modifier,
    edgeToRail: Modifier,
    bodyFocusMemory: MutableState<FocusRequester?>,
    onImport: (SyncResult) -> Unit,
    onStatus: (String) -> Unit,
    theme: String = "gold",
    autoUpdateSubscriptions: Boolean = false,
    onToggleAutoUpdate: (Boolean) -> Unit = {},
    sourceRow: @Composable (Plugin, Boolean, () -> Unit, () -> Unit, Modifier, SourceRowReorderState) -> Unit,
) {
    val ui by pluginViewModel.state.collectAsState()
    var busy by busyState
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val panelWidth = minOf(LocalSettingsPanelWidth.current, viewport.pageBodyWidth)
    val sourcesContext = LocalContext.current
    val accountCache by plugins.accountInfoState(sourcesContext).collectAsState()
    val expiredAccountCount = state.plugins.count {
        it.enabled && it.capabilities.has("accountInfo") && accountCache[it.id]?.status == AccountStatus.EXPIRED
    }
    DisposableEffect(Unit) { onDispose { pluginViewModel.showAdd(false) } }
    var subscriptionsOpen by remember { mutableStateOf(false) }
    var pendingRemovalFocus by remember { mutableStateOf<PendingSourceRemovalFocus?>(null) }
    var focusedPluginId by remember { mutableStateOf<String?>(null) }
    var focusedNeighborIds by remember { mutableStateOf<List<String>>(emptyList()) }
    val rowRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val windowInfo = LocalWindowInfo.current
    var reorderingId by remember { mutableStateOf<String?>(null) }
    var touchDraggingId by remember { mutableStateOf<String?>(null) }
    var touchGrabOffsetY by remember { mutableFloatStateOf(0f) }
    var touchFingerRootY by remember { mutableFloatStateOf(0f) }
    var touchDraggedHeight by remember { mutableFloatStateOf(0f) }
    var draftOrder by remember { mutableStateOf<List<String>>(emptyList()) }
    var pendingOrder by remember { mutableStateOf<List<String>?>(null) }
    var persistGeneration by remember { mutableIntStateOf(0) }
    val slotBounds = remember { mutableStateMapOf<Int, SourceSlotBounds>() }
    var addProgress by remember { mutableStateOf("") }
    var sourceNotice by remember { mutableStateOf("") }
    var batchManaging by remember { mutableStateOf(false) }
    var batchSelectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var batchConfirmRemove by remember { mutableStateOf(false) }
    var batchWasOpen by remember { mutableStateOf(false) }
    val batchToggleFocus = remember { FocusRequester() }
    val batchSelectAllFocus = remember { FocusRequester() }
    val batchDoneFocus = remember { FocusRequester() }
    val deviceProfile = LocalDeviceProfile.current
    val inputMode = LocalInputModeManager.current
    val view = LocalView.current
    val touchFirst = deviceProfile.touchFirst
    val inTouchMode = rememberInTouchMode()
    val latestInTouchMode by rememberUpdatedState(inTouchMode)

    LaunchedEffect(state.plugins) {
        val activeIds = state.plugins.mapTo(HashSet()) { it.id }
        if (batchSelectedIds.any { it !in activeIds }) {
            batchSelectedIds = batchSelectedIds.intersect(activeIds)
        }
        if (batchManaging && state.plugins.isEmpty()) {
            batchManaging = false
            batchSelectedIds = emptySet()
            batchConfirmRemove = false
        }
        val activeId = reorderingId ?: touchDraggingId
        if (activeId != null && (state.plugins.none { it.id == activeId } || state.plugins.size <= 1)) {
            reorderingId = null
            touchDraggingId = null
            touchGrabOffsetY = 0f
            touchFingerRootY = 0f
            touchDraggedHeight = 0f
            draftOrder = emptyList()
        }
        val pending = pendingOrder
        if (pending != null && (state.plugins.size <= 1 || state.plugins.map { it.id } == reorderPlugins(state.plugins, pending).map { it.id })) {
            pendingOrder = null
        }
    }
    val activeReorder = reorderingId != null || touchDraggingId != null
    val effectiveOrder = when {
        activeReorder -> draftOrder
        pendingOrder != null -> pendingOrder
        else -> null
    }
    val displayPlugins = remember(state.plugins, effectiveOrder) {
        if (effectiveOrder != null) reorderPlugins(state.plugins, effectiveOrder) else state.plugins
    }
    fun persistOrder(targetOrder: List<String>) {
        if (targetOrder == state.plugins.map { it.id }) {
            pendingOrder = null
            return
        }
        val gen = ++persistGeneration
        pendingOrder = targetOrder
        operationScope.launch {
            try {
                plugins.reorder(targetOrder)
                onStatus("已保存音源顺序")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (persistGeneration == gen) pendingOrder = null
                onStatus(e.message ?: "保存顺序失败")
            } finally {
                if (persistGeneration == gen) pendingOrder = null
            }
        }
    }
    fun startReorder(id: String) {
        if (busy || touchFirst || displayPlugins.size <= 1) return
        touchDraggingId = null
        draftOrder = displayPlugins.map { it.id }
        reorderingId = id
    }
    fun moveReordering(delta: Int) {
        val id = reorderingId ?: return
        val list = displayPlugins.map { it.id }.toMutableList()
        val from = list.indexOf(id)
        val to = (from + delta).coerceIn(0, list.lastIndex)
        if (from < 0 || from == to) return
        list.removeAt(from)
        list.add(to, id)
        draftOrder = list
    }
    fun commitReorder() {
        val targetOrder = displayPlugins.map { it.id }
        reorderingId = null
        draftOrder = emptyList()
        persistOrder(targetOrder)
    }
    fun cancelReorder() {
        reorderingId = null
        draftOrder = emptyList()
    }
    fun startTouchDrag(id: String, startRootY: Float) {
        if (busy || displayPlugins.size <= 1) return
        val startIdx = displayPlugins.indexOfFirst { it.id == id }
        if (startIdx < 0) return
        val slot = slotBounds[startIdx] ?: return
        reorderingId = null
        draftOrder = displayPlugins.map { it.id }
        touchDraggingId = id
        touchGrabOffsetY = startRootY - slot.top
        touchFingerRootY = startRootY
        touchDraggedHeight = slot.height
    }
    fun moveTouchDrag(fingerRootY: Float) {
        val id = touchDraggingId ?: return
        touchFingerRootY = fingerRootY
        val list = displayPlugins.map { it.id }.toMutableList()
        var cur = list.indexOf(id)
        if (cur < 0) return
        val visualCenter = (fingerRootY - touchGrabOffsetY) + touchDraggedHeight / 2f
        var changed = false
        while (cur > 0) {
            val prevSlot = slotBounds[cur - 1] ?: break
            if (visualCenter < prevSlot.center) {
                list.removeAt(cur)
                list.add(cur - 1, id)
                cur -= 1
                changed = true
            } else break
        }
        while (cur < list.lastIndex) {
            val nextSlot = slotBounds[cur + 1] ?: break
            if (visualCenter > nextSlot.center) {
                list.removeAt(cur)
                list.add(cur + 1, id)
                cur += 1
                changed = true
            } else break
        }
        if (changed) draftOrder = list
    }
    fun endTouchDrag(commit: Boolean) {
        if (touchDraggingId == null) return
        val targetOrder = displayPlugins.map { it.id }
        touchDraggingId = null
        touchGrabOffsetY = 0f
        touchFingerRootY = 0f
        touchDraggedHeight = 0f
        draftOrder = emptyList()
        if (commit) persistOrder(targetOrder)
    }
    val addressFocus = remember { FocusRequester() }
    val updateSourcesFocus = remember { FocusRequester() }
    val subscriptionsRowFocus = remember { FocusRequester() }
    RestoreFocusAfterDialog(ui.adding, sourceActionFocus.requester, sourceActionFocus.requester)
    RestoreFocusAfterDialog(subscriptionsOpen, subscriptionsRowFocus, sourceActionFocus.requester)
    RestoreFocusAfterDialog(batchConfirmRemove, batchSelectAllFocus, sourceActionFocus.requester)
    BackHandler(enabled = batchManaging && !batchConfirmRemove && !ui.adding && !subscriptionsOpen) {
        batchManaging = false
        batchSelectedIds = emptySet()
    }
    LaunchedEffect(batchManaging) {
        if (batchManaging) {
            batchWasOpen = true
            if (!latestInTouchMode) {
                withFrameNanos { }
                if (!latestInTouchMode) runCatching { batchSelectAllFocus.requestFocus() }
            }
        } else if (batchWasOpen) {
            batchWasOpen = false
            if (!latestInTouchMode) {
                withFrameNanos { }
                if (!latestInTouchMode && !runCatching { batchToggleFocus.requestFocus() }.getOrDefault(false)) {
                    sourceActionFocus.requestIfAttached()
                }
            }
        }
    }
    fun closeAddSource() {
        pluginViewModel.showAdd(false)
    }
    LaunchedEffect(displayPlugins) {
        val currentFocused = focusedPluginId
        if (pendingRemovalFocus == null && currentFocused != null && displayPlugins.none { it.id == currentFocused }) {
            pendingRemovalFocus = PendingSourceRemovalFocus(currentFocused, focusedNeighborIds)
            focusedPluginId = null
        }
    }
    LaunchedEffect(pendingRemovalFocus, windowInfo.isWindowFocused, displayPlugins) {
        val removal = pendingRemovalFocus ?: return@LaunchedEffect
        if (displayPlugins.any { it.id == removal.removedId } || !windowInfo.isWindowFocused) return@LaunchedEffect
        inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
        if (latestInTouchMode) {
            pendingRemovalFocus = null
            return@LaunchedEffect
        }
        fun requestRemovalFallback(): Boolean {
            for (neighborId in removal.neighborIds) {
                val req = rowRequesters[neighborId]
                if (req != null && runCatching { req.requestFocus() }.getOrDefault(false)) return true
            }
            val firstRemaining = displayPlugins.firstOrNull()?.id?.let { rowRequesters[it] }
            if (firstRemaining != null && runCatching { firstRemaining.requestFocus() }.getOrDefault(false)) return true
            if (sourceActionFocus.requestIfAttached()) return true
            if (railFocus.requestIfAttached()) return true
            return false
        }
        if (!requestRemovalFallback()) {
            for (attempt in 0 until 8) {
                withFrameNanos {}
                inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                if (latestInTouchMode) break
                if (requestRemovalFallback()) break
            }
        }
        pendingRemovalFocus = null
    }
    fun addSource() {
        if (busy) return
        val address = pluginViewModel.state.value.address.trim()
        if (address.isBlank()) {
            pluginViewModel.showAddressError("请输入地址")
            return
        }
        operationScope.launch {
            busy = true
            pluginViewModel.showAddressError("")
            addProgress = "正在读取音源…"
            try {
                val result = plugins.importUrl(address) { done, total, label ->
                    addProgress = "正在导入 $done/$total：$label"
                }
                onImport(result)
                sourceNotice = result.message
                if (result.failed) pluginViewModel.showAddressError(result.message)
                else {
                    pluginViewModel.editAddress("")
                    closeAddSource()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                pluginViewModel.showAddressError(e.message ?: "添加失败，请检查地址")
            } finally {
                busy = false
                addProgress = ""
            }
        }
    }
    val stackAddHeader = panelWidth < 460.dp
    SettingsCard("添加") {
        val addActions = @Composable {
            PrismAction(
                "添加",
                { pluginViewModel.showAdd(true) },
                Modifier.focusAnchor(sourceActionFocus)
                    .then(entryEdge)
                    .focusProperties { right = updateSourcesFocus }
                    .rememberFocus(bodyFocusMemory),
                primary = true,
                icon = "plus",
                compact = viewport.isCompactWidth,
            )
            PrismAction(
                if (busy) "更新中…" else "全部更新",
                {
                    if (!busy) {
                        operationScope.launch {
                            busy = true
                            try {
                                val result = plugins.updateAllInstalled { done, total, label ->
                                    sourceNotice = "正在更新 $done/$total：$label"
                                }
                                sourceNotice = result.message
                                onImport(result)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                sourceNotice = "更新失败：${e.message}"
                                onStatus(sourceNotice)
                            } finally {
                                busy = false
                            }
                        }
                    }
                },
                Modifier.focusRequester(updateSourcesFocus)
                    .focusProperties {
                        up = pluginsFocus
                        leftTo(sourceActionFocus)
                    }
                    .rememberFocus(bodyFocusMemory),
                icon = "refresh",
                compact = viewport.isCompactWidth,
            )
        }
        val headerBoxModifier = Modifier.fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = 14.dp, vertical = 10.dp)
        if (stackAddHeader) {
            Column(
                headerBoxModifier,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("添加音源", color = c.foreground, fontSize = 15.sp, fontWeight = FontWeight.Medium, lineHeight = 21.sp, maxLines = 1)
                    Text("请只导入可信来源的插件", color = c.muted, fontSize = 12.sp, lineHeight = 17.sp)
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    addActions()
                }
            }
        } else {
            Row(
                headerBoxModifier,
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("添加音源", color = c.foreground, fontSize = 15.sp, fontWeight = FontWeight.Medium, lineHeight = 21.sp, maxLines = 1)
                    Text("请只导入可信来源的插件", color = c.muted, fontSize = 12.sp, lineHeight = 17.sp)
                }
                addActions()
            }
        }
        if (sourceNotice.isNotBlank()) {
            Text(
                sourceNotice,
                color = c.muted,
                fontSize = 12.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 8.dp),
            )
        }
        SettingsDivider()
        PrismSwitchRow(
            label = "自动更新已安装音源",
            checked = autoUpdateSubscriptions,
            onCheckedChange = onToggleAutoUpdate,
            modifier = edgeToRail.rememberFocus(bodyFocusMemory),
            description = "开启后定期后台更新，避开启动续播并跳过已锁定与已停用音源",
        )
        if (state.subscriptions.isNotEmpty()) {
            SettingsDivider()
            SettingsRow(
                label = "订阅源管理",
                description = "已保存 ${state.subscriptions.size} 个订阅地址，可同步新插件或移除订阅",
                modifier = Modifier.focusRequester(subscriptionsRowFocus).then(edgeToRail).rememberFocus(bodyFocusMemory),
                onActivate = { subscriptionsOpen = true },
            ) {
                Text("${state.subscriptions.size} 个订阅", color = c.muted, fontSize = 12.sp, maxLines = 1)
                Spacer(Modifier.width(6.dp))
                Glyph("chevR", Modifier.size(16.dp), c.muted)
            }
        }
    }
    val installedHint =
        "已启用 ${state.plugins.count { it.enabled }} / ${state.plugins.size}" +
            if (expiredAccountCount > 0) " · $expiredAccountCount 个登录已失效" else ""
    SettingsCard("已安装", installedHint) {
        if (state.plugins.isEmpty() && state.subscriptions.isEmpty()) {
            Text(
                "还没有音源。添加 MusicFree 插件或订阅后就能开始听歌",
                color = c.muted,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 16.dp),
            )
        }

        if (ui.adding) {
            SourceAddDialog(
                address = ui.address,
                addressError = ui.addressError,
                addProgress = addProgress,
                theme = theme,
                addressFocus = addressFocus,
                addFocus = addFocus,
                onEditAddress = pluginViewModel::editAddress,
                onClearAddressError = { pluginViewModel.showAddressError("") },
                onSubmitAdd = ::addSource,
                onDismiss = ::closeAddSource,
            )
        }

        if (subscriptionsOpen) {
            SourceSubscriptionsDialog(
                subscriptions = state.subscriptions,
                plugins = plugins,
                busyState = busyState,
                updateProgress = updateProgress,
                operationScope = operationScope,
                onSourceNotice = { sourceNotice = it },
                onImport = onImport,
                onStatus = onStatus,
                onDismiss = { subscriptionsOpen = false },
            )
        }

        if (batchConfirmRemove) {
            val targets = displayPlugins.filter { it.id in batchSelectedIds }.map { it.id }
            if (targets.isEmpty()) {
                batchConfirmRemove = false
            } else {
                SourcesBatchRemoveConfirmDialog(
                    count = targets.size,
                    busy = busy,
                    onDismiss = { batchConfirmRemove = false },
                    onConfirm = {
                        operationScope.launch {
                            busy = true
                            try {
                                val removedCount = plugins.remove(targets)
                                batchSelectedIds = emptySet()
                                batchConfirmRemove = false
                                sourceNotice = "已移除 $removedCount 个音源"
                                onStatus(sourceNotice)
                                if (plugins.state.value.plugins.isEmpty()) {
                                    batchManaging = false
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                sourceNotice = e.message ?: "批量移除失败"
                                onStatus(sourceNotice)
                                batchConfirmRemove = false
                            } finally {
                                busy = false
                            }
                        }
                    },
                )
            }
        }

        if (displayPlugins.isNotEmpty()) {
            if (batchManaging) {
                val selectedPlugins = displayPlugins.filter { it.id in batchSelectedIds }
                val disabledIds = displayPlugins.filterNot { it.enabled }.mapTo(LinkedHashSet()) { it.id }
                SourcesBatchToolbar(
                    totalCount = displayPlugins.size,
                    selectedCount = selectedPlugins.size,
                    disabledCount = disabledIds.size,
                    canEnableSelected = selectedPlugins.any { !it.enabled },
                    canDisableSelected = selectedPlugins.any { it.enabled },
                    busy = busy,
                    selectAllFocus = batchSelectAllFocus,
                    doneFocus = batchDoneFocus,
                    edgeToRail = edgeToRail,
                    bodyFocusMemory = bodyFocusMemory,
                    onToggleSelectAll = {
                        val allIds = displayPlugins.mapTo(LinkedHashSet()) { it.id }
                        batchSelectedIds = if (batchSelectedIds.size >= allIds.size) emptySet() else allIds
                    },
                    onSelectDisabled = { batchSelectedIds = disabledIds },
                    onEnableSelected = {
                        val ids = selectedPlugins.filter { !it.enabled }.map { it.id }
                        if (ids.isNotEmpty()) {
                            operationScope.launch {
                                busy = true
                                try {
                                    plugins.setEnabled(ids, true)
                                    sourceNotice = "已启用 ${ids.size} 个音源"
                                    onStatus(sourceNotice)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    sourceNotice = e.message ?: "批量启用失败"
                                    onStatus(sourceNotice)
                                } finally {
                                    busy = false
                                }
                            }
                        }
                    },
                    onDisableSelected = {
                        val ids = selectedPlugins.filter { it.enabled }.map { it.id }
                        if (ids.isNotEmpty()) {
                            operationScope.launch {
                                busy = true
                                try {
                                    plugins.setEnabled(ids, false)
                                    sourceNotice = "已停用 ${ids.size} 个音源"
                                    onStatus(sourceNotice)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    sourceNotice = e.message ?: "批量停用失败"
                                    onStatus(sourceNotice)
                                } finally {
                                    busy = false
                                }
                            }
                        }
                    },
                    onRequestRemoveSelected = { batchConfirmRemove = true },
                    onDone = {
                        batchManaging = false
                        batchSelectedIds = emptySet()
                    },
                )
            } else {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        when {
                            displayPlugins.size <= 1 ->
                                if (inTouchMode) "轻点音源管理启停、配置或移除"
                                else "按确定键或菜单键管理音源"
                            !inTouchMode && reorderingId != null ->
                                "正在调整顺序：方向键上下移动 · 确定键保存 · 返回取消"
                            inTouchMode ->
                                if (touchFirst) "拖动左侧手柄调整顺序，首页、云端、搜索及自动换源将同步生效"
                                else "轻点音源管理启停、配置或移除"
                            touchFirst -> "拖动左侧手柄调整顺序 · 按确定键管理音源"
                            else -> "长按确定键可调整顺序 · 菜单键打开音源操作"
                        },
                        color = if (!inTouchMode && reorderingId != null) c.accent else c.muted,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        modifier = Modifier.weight(1f),
                    )
                    if (!activeReorder) {
                        PrismAction(
                            "批量管理",
                            {
                                cancelReorder()
                                batchSelectedIds = emptySet()
                                batchManaging = true
                            },
                            Modifier.focusRequester(batchToggleFocus)
                                .then(edgeToRail)
                                .rememberFocus(bodyFocusMemory),
                            icon = "list",
                            compact = viewport.isCompactWidth,
                        )
                    }
                }
            }
            SettingsDivider()
        }
        SideEffect {
            val activeIds = displayPlugins.mapTo(HashSet()) { it.id }
            rowRequesters.keys.retainAll(activeIds)
        }
        displayPlugins.forEachIndexed { index, plugin ->
            if (index > 0) SettingsDivider()
            key(plugin.id) {
                val rowFocus = remember(plugin.id) { FocusRequester().also { rowRequesters[plugin.id] = it } }
                val isTouchDraggingThis = touchDraggingId == plugin.id
                val isTvReorderingThis = reorderingId == plugin.id
                val currentSlot = slotBounds[index]
                val dragOffsetY = if (isTouchDraggingThis && currentSlot != null) {
                    (touchFingerRootY - touchGrabOffsetY) - currentSlot.top
                } else 0f
                Box(
                    Modifier
                        .zIndex(if (isTouchDraggingThis || isTvReorderingThis) 10f else 0f)
                        .onGloballyPositioned { coords ->
                            slotBounds[index] = SourceSlotBounds(
                                top = coords.positionInRoot().y,
                                height = coords.size.height.toFloat(),
                            )
                        }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    sourceRow(
                        plugin,
                        plugin.subscriptionManaged || plugin.updateCandidates().isNotEmpty(),
                        {
                            pendingRemovalFocus = PendingSourceRemovalFocus(
                                removedId = plugin.id,
                                neighborIds = listOfNotNull(
                                    displayPlugins.getOrNull(index + 1)?.id,
                                    displayPlugins.getOrNull(index - 1)?.id,
                                ),
                            )
                        },
                        {
                            if (pendingRemovalFocus?.removedId == plugin.id) {
                                pendingRemovalFocus = null
                            }
                        },
                        Modifier.focusRequester(rowFocus)
                            .onFocusChanged {
                                if (it.isFocused) {
                                    focusedPluginId = plugin.id
                                    focusedNeighborIds = listOfNotNull(
                                        displayPlugins.getOrNull(index + 1)?.id,
                                        displayPlugins.getOrNull(index - 1)?.id,
                                    )
                                } else if (focusedPluginId == plugin.id && displayPlugins.any { p -> p.id == plugin.id }) {
                                    focusedPluginId = null
                                }
                            }
                            .then(edgeToRail)
                            .rememberFocus(bodyFocusMemory),
                        SourceRowReorderState(
                            canReorder = !batchManaging && displayPlugins.size > 1,
                            isReordering = !batchManaging && isTvReorderingThis,
                            isTouchDragging = !batchManaging && isTouchDraggingThis,
                            anyReordering = !batchManaging && activeReorder,
                            dragOffsetY = if (batchManaging) 0f else dragOffsetY,
                            index = index,
                            total = displayPlugins.size,
                            onStart = { startReorder(plugin.id) },
                            onMove = ::moveReordering,
                            onCommit = ::commitReorder,
                            onCancel = ::cancelReorder,
                            onTouchDragStart = { startRootY -> startTouchDrag(plugin.id, startRootY) },
                            onTouchDragMove = ::moveTouchDrag,
                            onTouchDragEnd = ::endTouchDrag,
                            batchSelected = if (batchManaging) plugin.id in batchSelectedIds else null,
                            onToggleBatch = {
                                batchSelectedIds = if (plugin.id in batchSelectedIds) {
                                    batchSelectedIds - plugin.id
                                } else {
                                    batchSelectedIds + plugin.id
                                }
                            },
                        ),
                    )
                }
            }
        }
    }
}
