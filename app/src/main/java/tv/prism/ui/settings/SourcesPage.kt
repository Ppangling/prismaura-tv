package tv.prism.ui.settings

import android.net.Uri
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.tv.material3.Text
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import tv.prism.remote.PhoneInput
import tv.prism.remote.qrCodeBitmap
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.PluginViewModel
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.sources.AccountStatus
import tv.prism.sources.Plugins
import tv.prism.sources.PluginsState
import tv.prism.sources.accountInfoState
import tv.prism.sources.clearAccountInfo
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.sources.SyncResult
import tv.prism.sources.Plugin
import tv.prism.sources.reorderPlugins
import tv.prism.ui.widgets.ApplyPrismDialogWindow
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismQrFrame
import tv.prism.ui.widgets.PrismQrState
import tv.prism.ui.widgets.prismDialogMotion
import tv.prism.ui.widgets.prismOpticalSurface
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberPrismDialogReveal
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.SettingsCard
import tv.prism.ui.widgets.SettingsButton
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.rememberFocus
import tv.prism.ui.widgets.leftTo
import tv.prism.ui.widgets.Input
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismConfirmDialog
import tv.prism.ui.widgets.PrismContentDialog
import tv.prism.ui.widgets.PrismDialog
import tv.prism.ui.widgets.PrismSwitchRow
import tv.prism.ui.widgets.SettingsDivider
import tv.prism.ui.widgets.SettingsRow
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.tvClickable
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.RestoreFocusAfterDialog

private data class SourceSlotBounds(val top: Float, val height: Float) {
    val center: Float get() = top + height / 2f
}

private data class PendingSourceRemovalFocus(
    val removedId: String,
    val neighborIds: List<String>,
)

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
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
    val subscription = ui.address
    var busy by busyState
    var subscriptionUpdateProgress by updateProgress
    val pageScope = rememberCoroutineScope()
    val c = LocalPrismColors.current
    val sourcesContext = LocalContext.current
    val accountCache by plugins.accountInfoState(sourcesContext).collectAsState()
    val expiredAccountCount = state.plugins.count {
        it.enabled && it.capabilities.has("accountInfo") && accountCache[it.id]?.status == AccountStatus.EXPIRED
    }
    DisposableEffect(Unit) { onDispose { pluginViewModel.showAdd(false) } }
    var subscriptionsOpen by remember { mutableStateOf(false) }
    var removingSubscription by remember { mutableStateOf<String?>(null) }
    var lastRemovingSubscriptionUrl by remember { mutableStateOf<String?>(null) }
    var pendingRemovalFocus by remember { mutableStateOf<PendingSourceRemovalFocus?>(null) }
    var focusedPluginId by remember { mutableStateOf<String?>(null) }
    var focusedNeighborIds by remember { mutableStateOf<List<String>>(emptyList()) }
    val rowRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val subRemoveFocusMap = remember { mutableMapOf<String, FocusRequester>() }
    val windowInfo = androidx.compose.ui.platform.LocalWindowInfo.current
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
    val deviceProfile = LocalDeviceProfile.current
    val inputMode = LocalInputModeManager.current
    val touchFirst = deviceProfile.touchFirst
    LaunchedEffect(state.plugins) {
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
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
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
        inputMode.requestKeyboardModeIfRemote(deviceProfile)
        if (deviceProfile.touchFirst && inputMode.inputMode == InputMode.Touch) {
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
                inputMode.requestKeyboardModeIfRemote(deviceProfile)
                if (deviceProfile.touchFirst && inputMode.inputMode == InputMode.Touch) break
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
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                pluginViewModel.showAddressError(e.message ?: "添加失败，请检查地址")
            } finally {
                busy = false
                addProgress = ""
            }
        }
    }
    SettingsCard("添加") {
        Row(
            Modifier.fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("添加音源", color = c.foreground, fontSize = 15.sp, fontWeight = FontWeight.Medium, lineHeight = 21.sp)
                Text("请只导入可信来源的插件", color = c.muted, fontSize = 12.sp, lineHeight = 17.sp)
            }
            PrismAction(
                "添加",
                { pluginViewModel.showAdd(true) },
                Modifier.focusAnchor(sourceActionFocus)
                    .then(entryEdge)
                    .focusProperties { right = updateSourcesFocus }
                    .rememberFocus(bodyFocusMemory),
                primary = true,
                icon = "plus",
            )
            PrismAction(
                if (busy) "更新中…" else "全部更新",
                {
                    if (!busy)
                        operationScope.launch {
                            busy = true
                            try {
                                val result = plugins.updateAllInstalled { done, total, label ->
                                    sourceNotice = "正在更新 $done/$total：$label"
                                }
                                sourceNotice = result.message
                                onImport(result)
                            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                            catch (e: Exception) {
                                sourceNotice = "更新失败：${e.message}"
                                onStatus(sourceNotice)
                            } finally {
                                busy = false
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
            )
        }
        if (sourceNotice.isNotBlank()) {
            Text(sourceNotice, color = c.muted, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 8.dp))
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
                Text("${state.subscriptions.size} 个订阅", color = c.muted, fontSize = 12.sp)
                Spacer(Modifier.width(6.dp))
                Glyph("chevR", Modifier.size(16.dp), c.muted)
            }
        }
    }
    val installedHint =
        "已启用 ${state.plugins.count { it.enabled }} / ${state.plugins.size}" +
            if (expiredAccountCount > 0) " · $expiredAccountCount 个登录已失效" else ""
    SettingsCard("已安装", installedHint) {
        if (state.plugins.isEmpty() && state.subscriptions.isEmpty())
            Text(
                "还没有音源。添加 MusicFree 插件或订阅后就能开始听歌",
                color = c.muted,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 16.dp),
            )

        if (ui.adding)
            PrismDialog(onDismissRequest = { closeAddSource() }) {
                ApplyPrismDialogWindow()
                val reveal by rememberPrismDialogReveal()
                val context = LocalContext.current
                val motion = LocalAuraMotion.current
                val qrPixels = with(LocalDensity.current) { 184.dp.roundToPx() }
                var qrAttempt by remember { mutableIntStateOf(0) }
                var inlineUrl by remember { mutableStateOf<String?>(null) }
                var inlineError by remember { mutableStateOf("") }
                var formOpened by remember { mutableStateOf(false) }
                var formSubmitted by remember { mutableStateOf(false) }
                val cancelFocus = remember { FocusRequester() }
                DisposableEffect(qrAttempt, theme) {
                    formOpened = false
                    formSubmitted = false
                    inlineError = ""
                    val session = runCatching {
                        PhoneInput(
                            context = context,
                            fields = listOf("url" to "插件或订阅地址"),
                            initialValues = mapOf("url" to pluginViewModel.state.value.address),
                            formTitle = "填写音源地址",
                            formMessage = "粘贴插件（.js）或订阅（.json）地址后发送，电视将自动填入。",
                            theme = theme,
                            allowRepeatSubmit = true,
                            onClientActivity = { _, kind ->
                                if (kind == "page") formOpened = true
                            },
                        ) { values ->
                            val raw = values["url"].orEmpty().trim()
                            val extracted = (Regex("https?://[^\\s\"'<>，。；：！？、（）【】《》]+", RegexOption.IGNORE_CASE)
                                .find(raw)?.value ?: raw).trimEnd(')', '】', ']', '}', ',', '.', ';', ':', '!', '?')
                            if (extracted.isNotBlank()) {
                                formSubmitted = true
                                pluginViewModel.editAddress(extracted)
                                pluginViewModel.showAddressError("")
                                pageScope.launch {
                                    repeat(2) { withFrameNanos { } }
                                    runCatching { addFocus.requestFocus() }
                                }
                            }
                        }
                    }.onFailure {
                        inlineUrl = null
                        inlineError = it.message ?: "局域网不可用，请直接输入"
                    }.getOrNull()
                    inlineUrl = session?.url
                    onDispose { session?.close() }
                }
                LaunchedEffect(ui.addressError) {
                    if (ui.addressError.isNotBlank() && formSubmitted) qrAttempt++
                }
                val dialogProfile = LocalDeviceProfile.current
                val dialogInputMode = LocalInputModeManager.current
                val shouldAutoFocus = !dialogProfile.touchFirst || dialogInputMode.inputMode != InputMode.Touch
                LaunchedEffect(Unit) {
                    if (!shouldAutoFocus) return@LaunchedEffect
                    repeat(2) { withFrameNanos {} }
                    if (subscription.isNotBlank()) runCatching { addFocus.requestFocus() }
                    else runCatching { addressFocus.requestFocus() }
                }
                val qrState = when {
                    inlineUrl == null && inlineError.isNotBlank() -> PrismQrState.Failed
                    inlineUrl == null -> PrismQrState.Loading
                    formSubmitted -> PrismQrState.Confirmed
                    formOpened -> PrismQrState.Scanned
                    else -> PrismQrState.Waiting
                }
                val liveStatus = when (qrState) {
                    PrismQrState.Confirmed -> "已填入地址 · 按确定添加"
                    PrismQrState.Scanned -> "手机已打开 · 等待发送…"
                    PrismQrState.Failed -> inlineError.ifBlank { "暂无法生成二维码" }
                    else -> "手机扫码直接粘贴地址"
                }
                val dotTarget = when (qrState) {
                    PrismQrState.Confirmed -> Color(0xFF6DD486)
                    PrismQrState.Scanned -> c.accent
                    PrismQrState.Failed -> c.danger
                    else -> c.muted.copy(alpha = .7f)
                }
                val dotColor by animateColorAsState(dotTarget, tween(if (motion) 240 else 0), label = "add qr dot")
                val qrBitmap = remember(inlineUrl, qrPixels) {
                    inlineUrl?.let { runCatching { qrCodeBitmap(it, qrPixels, reserveCenter = true) }.getOrNull() }
                }
                val dialogShape = RoundedCornerShape(20.dp)
                var showQr by remember(dialogProfile.touchFirst) {
                    mutableStateOf(!dialogProfile.touchFirst)
                }
                BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    val stackQr = maxWidth < 700.dp
                    val shortWindow = maxHeight < 420.dp
                    val qrImageSize = if (shortWindow) 140.dp else if (stackQr) 160.dp else 184.dp
                    val qrOuterSize = qrImageSize + 12.dp
                    val qrPanel = @Composable { panelMod: Modifier ->
                        Column(
                            panelMod,
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            PrismQrFrame(
                                state = qrState,
                                showCenterBadge = qrBitmap != null,
                                onConfirmationFinished = null,
                            ) {
                                Box(
                                    Modifier.size(qrOuterSize)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(if (qrBitmap != null) Color.White else c.background.copy(alpha = .6f))
                                        .padding(6.dp)
                                        .semantics { contentDescription = "手机代填音源地址" },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (qrBitmap != null) {
                                        Image(
                                            qrBitmap.asImageBitmap(),
                                            contentDescription = "手机代填音源地址",
                                            modifier = Modifier.size(qrImageSize),
                                        )
                                    } else {
                                        Text(
                                            inlineError.ifBlank { "局域网未连接" },
                                            color = c.muted,
                                            fontSize = 11.sp,
                                            modifier = Modifier.padding(12.dp),
                                        )
                                    }
                                }
                            }
                            Row(
                                /* 钉住宽度：错误文案很长时只省略，不再按固有宽度把整列撑宽、挤压输入框。
                                   下限 300dp ≈ 11sp 下 24 个汉字（扣掉圆点、间距与左右内边距），
                                   保证常见提示能读全；比二维码宽出来的部分居中承托。 */
                                Modifier.width(maxOf(qrOuterSize + 24.dp, 300.dp)).clip(RoundedCornerShape(999.dp))
                                    .background(c.background.copy(alpha = .55f))
                                    .border(1.dp, dotColor.copy(alpha = .35f), RoundedCornerShape(999.dp))
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                Box(Modifier.size(6.dp).clip(CircleShape).background(dotColor))
                                Text(liveStatus, color = c.foreground, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                    val formPanel = @Composable { formMod: Modifier ->
                        Column(
                            formMod,
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "添加音源",
                                    color = c.foreground,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1f),
                                )
                                if (dialogProfile.touchFirst) {
                                    Spacer(Modifier.width(8.dp))
                                    SettingsButton(
                                        if (showQr) "收起扫码" else "扫码填写",
                                        { showQr = !showQr },
                                        icon = "qr",
                                    )
                                }
                            }
                            Text(
                                if (!showQr) {
                                    "直接在此输入或粘贴插件（.js）或订阅（.json）地址；也可点右上角用手机扫码代填。"
                                } else {
                                    "同一 Wi-Fi 下用手机扫${if (stackQr) "上方" else "左侧"}二维码粘贴插件或订阅地址，提交后自动回填；也可直接在此输入。"
                                },
                                color = c.muted,
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                            )
                            Input(
                                subscription, { pluginViewModel.editAddress(it) }, "插件 .js 或订阅 .json 地址",
                                Modifier.fillMaxWidth().focusRequester(addressFocus).focusProperties { down = addFocus },
                                keyboardType = KeyboardType.Uri, manualKeyboard = true, onSubmit = { addFocus.requestFocus() },
                            )
                            if (addProgress.isNotBlank()) Text(addProgress, color = c.muted, fontSize = 12.sp, maxLines = 2)
                            if (ui.addressError.isNotBlank())
                                Text(
                                    ui.addressError,
                                    color = c.danger,
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                PrismAction(
                                    "取消",
                                    { closeAddSource() },
                                    Modifier.focusRequester(cancelFocus).focusProperties { up = addressFocus; right = addFocus },
                                )
                                PrismAction(
                                    if (addProgress.isNotBlank()) "添加中…" else if (ui.addressError.isNotBlank()) "重试添加" else "添加",
                                    { addSource() },
                                    Modifier.focusRequester(addFocus).focusProperties { up = addressFocus; left = cancelFocus },
                                    primary = true,
                                    icon = "plus",
                                )
                            }
                        }
                    }
                    val dialogModifier = Modifier.padding(horizontal = 16.dp)
                        .widthIn(max = if (!showQr) 560.dp else if (stackQr) 620.dp else 740.dp)
                        .fillMaxWidth()
                        .heightIn(max = (maxHeight - 24.dp).coerceAtLeast(240.dp))
                        .prismDialogMotion(reveal)
                        .prismOpticalSurface(dialogShape, c, isDialog = true)
                    val revealSpec = rememberEdgeBringIntoViewSpec(12.dp)
                    val dialogScroll = rememberScrollState()
                    CompositionLocalProvider(
                        LocalBringIntoViewSpec provides revealSpec,
                        LocalFocusRevealInScroll provides true,
                    ) {
                        if (!showQr) {
                            Column(
                                dialogModifier
                                    .verticalScroll(dialogScroll)
                                    .padding(if (shortWindow) 20.dp else 24.dp),
                            ) {
                                formPanel(Modifier.fillMaxWidth())
                            }
                        } else if (stackQr) {
                            Column(
                                dialogModifier.verticalScroll(dialogScroll).padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                qrPanel(Modifier.fillMaxWidth())
                                formPanel(Modifier.fillMaxWidth())
                            }
                        } else {
                            Row(
                                dialogModifier
                                    .verticalScroll(dialogScroll)
                                    .padding(if (shortWindow) 20.dp else 26.dp),
                                horizontalArrangement = Arrangement.spacedBy(if (shortWindow) 22.dp else 26.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                qrPanel(Modifier.weight(1f))
                                formPanel(Modifier.weight(1.2f))
                            }
                        }
                    }
                }
            }
        if (subscriptionsOpen) {
            val closeSubsFocus = remember { FocusRequester() }
            val firstSubFocus = remember { FocusRequester() }
            PrismContentDialog(
                title = "订阅源管理",
                subtitle = "移除订阅仅删除订阅地址，不会删除已安装的音源",
                onDismiss = { subscriptionsOpen = false },
                initialFocus = if (state.subscriptions.isNotEmpty()) firstSubFocus else closeSubsFocus,
                width = 620.dp,
                closeFocus = closeSubsFocus,
            ) {
                RestoreFocusAfterDialog(
                    open = removingSubscription != null,
                    origin = lastRemovingSubscriptionUrl?.let { subRemoveFocusMap[it] } ?: firstSubFocus,
                    fallback = {
                        val remainingFirst = state.subscriptions.firstOrNull()
                        if (remainingFirst != null) firstSubFocus else closeSubsFocus
                    },
                )
                if (state.subscriptions.isEmpty()) {
                    Text("还没有保存的订阅源", color = c.muted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp))
                } else {
                    CompositionLocalProvider(
                        LocalBringIntoViewSpec provides rememberEdgeBringIntoViewSpec(12.dp),
                        LocalFocusRevealInScroll provides true,
                    ) {
                        Column(
                            Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val currentSubUrls = state.subscriptions.toSet()
                            SideEffect {
                                subRemoveFocusMap.keys.retainAll(currentSubUrls)
                            }
                            state.subscriptions.forEachIndexed { idx, url ->
                                val title = plugins.subscriptionLabel(url)
                                val syncingThis = subscriptionUpdateProgress?.first == url
                                val syncBtnFocus = remember(url) { FocusRequester() }
                                val removeBtnFocus = remember(url) { FocusRequester().also { subRemoveFocusMap[url] = it } }
                                val syncReady = !busy && subscriptionUpdateProgress == null
                                Row(
                                    Modifier.fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(c.panel.copy(alpha = .55f))
                                        .border(1.dp, c.line.copy(alpha = .65f), RoundedCornerShape(12.dp))
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(title, color = c.foreground, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            subscriptionUpdateProgress?.takeIf { it.first == url }?.second ?: url,
                                            color = c.muted,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    PrismAction(
                                        if (syncingThis) "同步中…" else "同步",
                                        {
                                            if (!busy && subscriptionUpdateProgress == null) {
                                                operationScope.launch {
                                                    busy = true
                                                    subscriptionUpdateProgress = url to "同步中…"
                                                    try {
                                                        val result = plugins.importUrl(url) { current, total, _ ->
                                                            subscriptionUpdateProgress = url to "同步中 $current/$total"
                                                        }
                                                        sourceNotice = result.message
                                                        onImport(result)
                                                    } catch (e: kotlinx.coroutines.CancellationException) {
                                                        throw e
                                                    } catch (e: Exception) {
                                                        sourceNotice = "同步失败：${e.message}"
                                                        onStatus(sourceNotice)
                                                    } finally {
                                                        subscriptionUpdateProgress = null
                                                        busy = false
                                                    }
                                                }
                                            }
                                        },
                                        Modifier.keepFocusVisible()
                                            .alpha(if (syncReady) 1f else .42f)
                                            .focusRequester(if (idx == 0) firstSubFocus else syncBtnFocus)
                                            .focusProperties { right = removeBtnFocus },
                                    )
                                    PrismAction(
                                        "移除",
                                        {
                                            if (!busy) {
                                                lastRemovingSubscriptionUrl = url
                                                removingSubscription = url
                                            }
                                        },
                                        Modifier.keepFocusVisible()
                                            .alpha(if (!busy) 1f else .42f)
                                            .focusRequester(removeBtnFocus)
                                            .focusProperties { left = if (idx == 0) firstSubFocus else syncBtnFocus },
                                        destructive = true,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        removingSubscription?.let { url ->
            PrismConfirmDialog(
                "移除订阅？",
                "仅移除此订阅地址，已安装的音源、歌单和收藏都会保留",
                "移除订阅",
                destructive = true,
                onDismiss = { removingSubscription = null },
                onConfirm = {
                    val subsBefore = state.subscriptions
                    val removeIdx = subsBefore.indexOf(url)
                    val nextUrl = if (removeIdx >= 0) {
                        subsBefore.getOrNull(removeIdx + 1) ?: subsBefore.getOrNull(removeIdx - 1)
                    } else subsBefore.firstOrNull { it != url }
                    operationScope.launch {
                        try {
                            plugins.removeSubscription(url)
                            lastRemovingSubscriptionUrl = nextUrl
                            onStatus("已移除订阅")
                            if (plugins.state.value.subscriptions.isEmpty()) subscriptionsOpen = false
                        } catch (e: Exception) {
                            onStatus(e.message ?: "移除失败")
                        } finally {
                            removingSubscription = null
                        }
                    }
                },
            )
        }

        if (displayPlugins.size > 1) {
            Text(
                when {
                    touchFirst -> "拖动左侧手柄调整顺序，首页、云端、搜索及自动换源将同步生效"
                    reorderingId != null -> "正在调整顺序：方向键上下移动 · 确定键保存 · 返回取消"
                    else -> "长按音源可调整顺序，首页、云端、搜索及自动换源将同步生效"
                },
                color = if (!touchFirst && reorderingId != null) c.accent else c.muted,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            )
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
                            canReorder = displayPlugins.size > 1,
                            isReordering = isTvReorderingThis,
                            isTouchDragging = isTouchDraggingThis,
                            anyReordering = activeReorder,
                            dragOffsetY = dragOffsetY,
                            index = index,
                            total = displayPlugins.size,
                            onStart = { startReorder(plugin.id) },
                            onMove = ::moveReordering,
                            onCommit = ::commitReorder,
                            onCancel = ::cancelReorder,
                            onTouchDragStart = { startRootY -> startTouchDrag(plugin.id, startRootY) },
                            onTouchDragMove = ::moveTouchDrag,
                            onTouchDragEnd = ::endTouchDrag,
                        ),
                    )
                }
            }
        }
    }
}
