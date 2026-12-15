package tv.prism.ui.settings

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.tv.material3.Text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import tv.prism.sources.*
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.PluginViewModel
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.widgets.*

private const val SOURCES_HEADER_ITEM_COUNT = 2

private data class SourceSlotBounds(val top: Float, val height: Float) {
    val center: Float get() = top + height / 2f
}

private data class PendingSourceRemovalFocus(
    val removedId: String,
    val neighborIds: List<String>,
)

@Composable
internal fun SourcesPage(
    pluginViewModel: PluginViewModel,
    plugins: Plugins,
    state: PluginsState,
    busyState: MutableState<Boolean>,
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
    autoUpdateSubscriptions: Boolean? = null,
    onToggleAutoUpdate: ((Boolean) -> Unit)? = null,
    subscriptionUpdateProgress: MutableState<Pair<String, String>?>? = null,
    listState: LazyListState = rememberLazyListState(),
    sourceRow: @Composable (Plugin, Boolean, () -> Unit, () -> Unit, Modifier, SourceRowReorderState) -> Unit,
) {
    val ui by pluginViewModel.state.collectAsState()
    var busy by busyState
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val sourcesContext = LocalContext.current
    val accountCache by plugins.accountInfoState(sourcesContext).collectAsState()
    val expiredAccountCount = state.plugins.count {
        it.enabled && it.capabilities.has("accountInfo") && accountCache[it.id]?.status == AccountStatus.EXPIRED
    }
    DisposableEffect(Unit) { onDispose { pluginViewModel.showAdd(false) } }
    var findOpen by remember { mutableStateOf(false) }
    var sortOpen by remember { mutableStateOf(false) }
    var batchOpen by remember { mutableStateOf(false) }
    var manageMenuOpen by remember { mutableStateOf(false) }
    var subscriptionsOpen by remember { mutableStateOf(false) }
    val localSubProgress = remember { mutableStateOf<Pair<String, String>?>(null) }
    val effectiveSubProgress = subscriptionUpdateProgress ?: localSubProgress
    var fallbackAutoUpdate by remember(sourcesContext) {
        mutableStateOf(
            runCatching {
                sourcesContext.getSharedPreferences(AppPlugins.PREFS, Context.MODE_PRIVATE)
                    .getBoolean(AppPlugins.AUTO_UPDATE_PREF, false)
            }.getOrDefault(false),
        )
    }
    val effectiveAutoUpdate = autoUpdateSubscriptions ?: fallbackAutoUpdate
    val toggleAutoUpdate: (Boolean) -> Unit = { enabled ->
        if (onToggleAutoUpdate != null) {
            onToggleAutoUpdate(enabled)
        } else {
            fallbackAutoUpdate = enabled
            sourcesContext.getSharedPreferences(AppPlugins.PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(AppPlugins.AUTO_UPDATE_PREF, enabled).apply()
            operationScope.launch(Dispatchers.IO) { AppPlugins.schedule(sourcesContext) }
        }
    }
    LaunchedEffect(SourcesMaintenanceBridge.openSubscriptionsOnEnter) {
        if (SourcesMaintenanceBridge.openSubscriptionsOnEnter) {
            SourcesMaintenanceBridge.openSubscriptionsOnEnter = false
            subscriptionsOpen = true
        }
    }
    var pendingJumpPluginId by remember { mutableStateOf<String?>(null) }
    var pendingRemovalFocus by remember { mutableStateOf<PendingSourceRemovalFocus?>(null) }
    var focusedPluginId by remember { mutableStateOf<String?>(null) }
    var focusedNeighborIds by remember { mutableStateOf<List<String>>(emptyList()) }
    val rowAnchors = remember { mutableMapOf<String, FocusAnchor>() }
    val listScope = rememberCoroutineScope()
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
    val deviceProfile = LocalDeviceProfile.current
    val inputMode = LocalInputModeManager.current
    val view = LocalView.current
    val touchFirst = deviceProfile.touchFirst
    val inTouchMode = rememberInTouchMode()
    val latestInTouchMode by rememberUpdatedState(inTouchMode)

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
    val tabActive = LocalShellTabActive.current
    val addressFocus = remember { FocusRequester() }
    val updateAllButtonAnchor = remember { FocusAnchor() }
    val manageButtonAnchor = remember { FocusAnchor() }
    val findButtonAnchor = remember { FocusAnchor() }
    val subsButtonAnchor = remember { FocusAnchor() }
    val dialogFallback: () -> FocusRequester? = {
        when {
            sourceActionFocus.attached -> sourceActionFocus.requester
            railFocus.attached -> railFocus.requester
            else -> pluginsFocus
        }
    }
    LaunchedEffect(batchOpen, findOpen, sortOpen, manageMenuOpen, state.plugins.size, displayPlugins.size) {
        if (state.plugins.isEmpty()) { batchOpen = false; findOpen = false; manageMenuOpen = false }
        if (displayPlugins.isEmpty()) { findOpen = false; manageMenuOpen = false }
        if (sortOpen && displayPlugins.size <= 1) sortOpen = false
    }
    val anyToolDialogOpen = manageMenuOpen || batchOpen || sortOpen || findOpen
    var wasToolDialogOpen by remember { mutableStateOf(false) }
    var lastToolAnchor by remember { mutableStateOf<FocusAnchor?>(null) }
    LaunchedEffect(manageMenuOpen, batchOpen, sortOpen, findOpen) {
        if (anyToolDialogOpen) {
            wasToolDialogOpen = true
            lastToolAnchor = if (findOpen) findButtonAnchor else manageButtonAnchor
        }
    }
    LaunchedEffect(anyToolDialogOpen, windowInfo.isWindowFocused, tabActive, pendingJumpPluginId) {
        if (!tabActive) {
            if (!anyToolDialogOpen) { wasToolDialogOpen = false; lastToolAnchor = null }
            return@LaunchedEffect
        }
        if (!anyToolDialogOpen && wasToolDialogOpen && windowInfo.isWindowFocused) {
            wasToolDialogOpen = false
            val target = lastToolAnchor.also { lastToolAnchor = null }
            if (target != null && pendingJumpPluginId == null && !target.attached && !latestInTouchMode) {
                inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                val scrollIdx = if (state.plugins.isEmpty()) 0 else 1
                val focused = target.requester.requestAfterScroll { listState.scrollToItem(scrollIdx) } ||
                    sourceActionFocus.requester.requestAfterScroll { listState.scrollToItem(0) } ||
                    railFocus.requestIfAttached()
                if (!focused) runCatching { pluginsFocus.requestFocus() }
            }
        }
    }
    RestoreFocusAfterDialog(ui.adding, sourceActionFocus.requester, fallback = dialogFallback, enabled = tabActive)
    RestoreFocusAfterDialog(manageMenuOpen, manageButtonAnchor.requester, fallback = dialogFallback, enabled = tabActive && !batchOpen && !sortOpen && manageButtonAnchor.attached)
    RestoreFocusAfterDialog(batchOpen, manageButtonAnchor.requester, fallback = dialogFallback, enabled = tabActive && manageButtonAnchor.attached)
    RestoreFocusAfterDialog(sortOpen, manageButtonAnchor.requester, fallback = dialogFallback, enabled = tabActive && manageButtonAnchor.attached)
    RestoreFocusAfterDialog(subscriptionsOpen, subsButtonAnchor.requester, fallback = dialogFallback, enabled = tabActive && !ui.adding)
    RestoreFocusAfterDialog(findOpen, findButtonAnchor.requester, fallback = dialogFallback, enabled = tabActive && pendingJumpPluginId == null && findButtonAnchor.attached)
    LaunchedEffect(pendingJumpPluginId, windowInfo.isWindowFocused, displayPlugins) {
        val targetId = pendingJumpPluginId ?: return@LaunchedEffect
        if (findOpen || !windowInfo.isWindowFocused) return@LaunchedEffect
        val targetIndex = displayPlugins.indexOfFirst { it.id == targetId }
        if (targetIndex < 0) {
            pendingJumpPluginId = null
            return@LaunchedEffect
        }
        inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
        val anchor = rowAnchors.getOrPut(targetId) { FocusAnchor() }
        anchor.requester.requestAfterScroll {
            listState.scrollToItem(SOURCES_HEADER_ITEM_COUNT + targetIndex)
        }
        pendingJumpPluginId = null
    }
    LaunchedEffect(reorderingId, displayPlugins) {
        val id = reorderingId ?: return@LaunchedEffect
        val idx = displayPlugins.indexOfFirst { it.id == id }
        if (idx < 0) return@LaunchedEffect
        val lazyIdx = SOURCES_HEADER_ITEM_COUNT + idx
        val info = listState.layoutInfo
        val visible = info.visibleItemsInfo.firstOrNull { it.index == lazyIdx }
        if (visible == null || visible.offset < info.viewportStartOffset || visible.offset + visible.size > info.viewportEndOffset) {
            listState.animateScrollToItem((lazyIdx - 1).coerceAtLeast(0))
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
        suspend fun requestRemovalFallback(): Boolean {
            for (neighborId in removal.neighborIds) {
                val idx = displayPlugins.indexOfFirst { it.id == neighborId }
                if (idx >= 0) {
                    val anchor = rowAnchors.getOrPut(neighborId) { FocusAnchor() }
                    if (anchor.requestIfAttached()) return true
                    if (anchor.requester.requestAfterScroll { listState.scrollToItem(SOURCES_HEADER_ITEM_COUNT + idx) }) return true
                }
            }
            val firstRemainingId = displayPlugins.firstOrNull()?.id
            if (firstRemainingId != null) {
                val anchor = rowAnchors.getOrPut(firstRemainingId) { FocusAnchor() }
                if (anchor.requestIfAttached()) return true
                if (anchor.requester.requestAfterScroll { listState.scrollToItem(SOURCES_HEADER_ITEM_COUNT) }) return true
            }
            if (sourceActionFocus.requestIfAttached()) return true
            if (sourceActionFocus.requester.requestAfterScroll { listState.scrollToItem(0) }) return true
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

    fun updateAllInstalledSources() {
        if (busy) return
        cancelReorder()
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

    val enabledCount = state.plugins.count { it.enabled }
    val disabledCount = state.plugins.size - enabledCount
    val hasMultipleSources = displayPlugins.size > 1
    val compactActions = viewport.isCompactWidth || viewport.isShortHeight
    val topSectionStrip = !viewport.isTwoColumnSettingsCapable
    val sectionGap = if (topSectionStrip) 18.dp else 26.dp
    val bottomPad = maxOf(16.dp, LocalMiniPlayerClearance.current)
    val lazyEntryUpScrollsBack = Modifier.onPreviewKeyEvent { event ->
        if (
            event.type == KeyEventType.KeyDown &&
            event.key == Key.DirectionUp &&
            (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0)
        ) {
            listScope.launch { listState.animateScrollToItem(0) }
            true
        } else false
    }
    val bannerDownFallback = Modifier.onPreviewKeyEvent { event ->
        if (
            event.type == KeyEventType.KeyDown &&
            event.key == Key.DirectionDown &&
            displayPlugins.isNotEmpty() &&
            !findButtonAnchor.attached
        ) {
            listScope.launch {
                findButtonAnchor.requester.requestAfterScroll { listState.scrollToItem(1) }
            }
            true
        } else false
    }
    val reorderHint = if (!inTouchMode && reorderingId != null) {
        "方向键上下移动 · 确定键保存 · 返回取消"
    } else {
        null
    }
    val firstRowAnchorProvider: () -> FocusAnchor? = {
        displayPlugins.firstOrNull()?.id?.let { rowAnchors.getOrPut(it) { FocusAnchor() } }
    }

    SideEffect {
        val activeIds = displayPlugins.mapTo(HashSet()) { it.id }
        rowAnchors.keys.retainAll(activeIds)
        slotBounds.keys.retainAll(displayPlugins.indices.toSet())
    }

    CompositionLocalProvider(
        LocalListScrolling provides { listState.isScrollInProgress },
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .viewportScrollFade(listState),
            contentPadding = PaddingValues(
                end = if (topSectionStrip) 0.dp else 6.dp,
                bottom = bottomPad,
            ),
        ) {
            if (state.plugins.isEmpty()) {
                item(key = "empty-banner") {
                    Box(Modifier.fillMaxWidth().padding(bottom = sectionGap)) {
                        SettingsCategoryBanner(
                            title = "连接你的音乐",
                            subtitle = "添加可信的 MusicFree 插件或订阅。",
                            brandVinylHero = true,
                            hideSubtitleOnShort = true,
                            actions = {
                                SourcesBannerActionButton(
                                    label = "添加音源",
                                    onClick = { pluginViewModel.showAdd(true) },
                                    modifier = Modifier
                                        .focusAnchor(sourceActionFocus)
                                        .then(entryEdge)
                                        .then(lazyEntryUpScrollsBack)
                                        .focusProperties { rightTo(subsButtonAnchor) }
                                        .rememberFocus(bodyFocusMemory),
                                    primary = true,
                                    icon = "plus",
                                    compact = compactActions,
                                )
                                SourcesBannerActionButton(
                                    label = "订阅与更新",
                                    onClick = { subscriptionsOpen = true },
                                    modifier = Modifier
                                        .focusAnchor(subsButtonAnchor)
                                        .then(lazyEntryUpScrollsBack)
                                        .focusProperties {
                                            up = if (topSectionStrip && railFocus.attached) railFocus.requester else pluginsFocus
                                            leftTo(sourceActionFocus)
                                            right = FocusRequester.Cancel
                                        }
                                        .rememberFocus(bodyFocusMemory),
                                    icon = "link",
                                    compact = compactActions,
                                )
                            },
                        )
                    }
                }
                item(key = "empty-hint") {
                    Text(
                        text = "音源是连接音乐服务的插件。搜索、播放、歌单导入和登录等功能由插件提供。\n一个插件可连接一个服务，订阅可一次添加多个插件。",
                        color = c.muted,
                        fontSize = 13.5.sp,
                        lineHeight = 22.sp,
                        modifier = Modifier
                            .padding(horizontal = 14.dp, vertical = 4.dp)
                            .then(if (state.subscriptions.isNotEmpty()) Modifier.padding(bottom = sectionGap) else Modifier),
                    )
                }
                if (state.subscriptions.isNotEmpty()) {
                    item(key = "empty-subs") {
                        SettingsCard {
                            SettingsRow(
                                label = "订阅管理",
                                description = "${state.subscriptions.size} 个已保存订阅 · 可立即同步",
                                leadingIcon = "link",
                                modifier = edgeToRail.rememberFocus(bodyFocusMemory),
                                onActivate = { subscriptionsOpen = true },
                            ) {
                                Glyph("chevR", Modifier.size(16.dp), c.muted)
                            }
                        }
                    }
                }
            } else {
                val summaryParts = buildList {
                    add("$enabledCount 个已启用")
                    if (disabledCount > 0) add("$disabledCount 个已停用")
                    if (expiredAccountCount > 0) add("$expiredAccountCount 个登录已失效")
                }.joinToString("  ·  ")
                item(key = "banner") {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(bottom = sectionGap),
                        verticalArrangement = Arrangement.spacedBy(sectionGap),
                    ) {
                        SettingsCategoryBanner(
                            title = "个音源",
                            countHighlight = state.plugins.size.toString(),
                            subtitle = summaryParts,
                            brandVinylHero = true,
                            hideSubtitleOnShort = true,
                            actions = {
                                SourcesBannerActionButton(
                                    label = "添加音源",
                                    onClick = { pluginViewModel.showAdd(true) },
                                    modifier = Modifier
                                        .focusAnchor(sourceActionFocus)
                                        .then(entryEdge)
                                        .then(lazyEntryUpScrollsBack)
                                        .then(bannerDownFallback)
                                        .focusProperties {
                                            rightTo(updateAllButtonAnchor)
                                            if (displayPlugins.isNotEmpty()) downTo(findButtonAnchor)
                                        }
                                        .rememberFocus(bodyFocusMemory),
                                    primary = true,
                                    icon = "plus",
                                    compact = compactActions,
                                )
                                SourcesBannerActionButton(
                                    label = if (busy) "更新中…" else "全部更新",
                                    onClick = ::updateAllInstalledSources,
                                    modifier = Modifier
                                        .focusAnchor(updateAllButtonAnchor)
                                        .then(lazyEntryUpScrollsBack)
                                        .then(bannerDownFallback)
                                        .focusProperties {
                                            up = if (topSectionStrip && railFocus.attached) railFocus.requester else pluginsFocus
                                            leftTo(sourceActionFocus)
                                            right = FocusRequester.Cancel
                                            if (displayPlugins.isNotEmpty()) downTo(findButtonAnchor)
                                        }
                                        .rememberFocus(bodyFocusMemory),
                                    icon = "refresh",
                                    enabled = !busy,
                                    compact = compactActions,
                                )
                            },
                        )
                        if (sourceNotice.isNotBlank()) {
                            Text(
                                text = sourceNotice,
                                color = c.accent,
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 14.dp),
                            )
                        }
                    }
                }
                item(key = "toolbar") {
                    Column(Modifier.fillMaxWidth()) {
                        SourcesListToolbar(
                            compact = compactActions,
                            stacked = viewport.isCompactWidth,
                            busy = busy,
                            edgeToRail = edgeToRail,
                            bodyFocusMemory = bodyFocusMemory,
                            bannerPrimaryAnchor = sourceActionFocus,
                            bannerSecondaryAnchor = updateAllButtonAnchor,
                            findButtonAnchor = findButtonAnchor,
                            manageButtonAnchor = manageButtonAnchor,
                            subsButtonAnchor = subsButtonAnchor,
                            firstRowAnchor = firstRowAnchorProvider,
                            onScrollToBanner = { target ->
                                listScope.launch {
                                    target.requester.requestAfterScroll { listState.animateScrollToItem(0) }
                                }
                            },
                            onScrollToFirstRow = {
                                val target = firstRowAnchorProvider() ?: return@SourcesListToolbar
                                listScope.launch {
                                    target.requester.requestAfterScroll { listState.scrollToItem(SOURCES_HEADER_ITEM_COUNT) }
                                }
                            },
                            onFind = {
                                cancelReorder()
                                findOpen = true
                            },
                            onManage = {
                                cancelReorder()
                                if (hasMultipleSources) manageMenuOpen = true
                                else batchOpen = true
                            },
                            onSubscriptions = {
                                cancelReorder()
                                subscriptionsOpen = true
                            },
                        )
                        Spacer(Modifier.height(10.dp))
                        if (reorderHint != null) {
                            SettingsCard(title = "调整顺序", hint = reorderHint) {}
                        }
                    }
                }
                itemsIndexed(displayPlugins, key = { _, p -> p.id }) { index, plugin ->
                    val rowAnchor = remember(plugin.id) { rowAnchors.getOrPut(plugin.id) { FocusAnchor() } }
                    val isTouchDraggingThis = touchDraggingId == plugin.id
                    val isTvReorderingThis = reorderingId == plugin.id
                    val currentSlot = slotBounds[index]
                    val dragOffsetY = if (isTouchDraggingThis && currentSlot != null) {
                        (touchFingerRootY - touchGrabOffsetY) - currentSlot.top
                    } else 0f
                    Column(Modifier.fillMaxWidth()) {
                        if (index > 0) SettingsDivider()
                        Box(
                            Modifier
                                .zIndex(if (isTouchDraggingThis || isTvReorderingThis) 10f else 0f)
                                .onGloballyPositioned { coords ->
                                    slotBounds[index] = SourceSlotBounds(
                                        top = coords.positionInRoot().y,
                                        height = coords.size.height.toFloat(),
                                    )
                                },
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
                                Modifier.focusAnchor(rowAnchor)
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
                                    .then(
                                        if (index == 0 && !isTvReorderingThis) {
                                            Modifier
                                                .focusProperties { upTo(findButtonAnchor, sourceActionFocus) }
                                                .onPreviewKeyEvent { event ->
                                                    if (
                                                        event.type == KeyEventType.KeyDown &&
                                                        event.key == Key.DirectionUp &&
                                                        !findButtonAnchor.attached
                                                    ) {
                                                        listScope.launch {
                                                            findButtonAnchor.requester.requestAfterScroll {
                                                                listState.animateScrollToItem(0)
                                                            }
                                                        }
                                                        true
                                                    } else false
                                                }
                                        } else {
                                            Modifier
                                        },
                                    )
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
                                    onJumpToTopTools = {
                                        if (!findButtonAnchor.requestIfAttached()) {
                                            listScope.launch {
                                                if (!findButtonAnchor.requester.requestAfterScroll { listState.scrollToItem(0) }) {
                                                    sourceActionFocus.requester.requestAfterScroll { listState.scrollToItem(0) }
                                                }
                                            }
                                        }
                                    },
                                ),
                            )
                        }
                    }
                }
            }
        }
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

    if (manageMenuOpen && displayPlugins.isNotEmpty()) {
        PrismActionMenu(
            title = "管理音源",
            subtitle = "批量启停移除或调整音源顺序",
            onDismiss = { manageMenuOpen = false },
            actions = buildList {
                add(
                    PrismMenuAction(
                        label = "批量管理",
                        icon = "checklist",
                        description = "勾选后批量启用、停用或移除",
                        navigates = true,
                    ) {
                        manageMenuOpen = false
                        batchOpen = true
                    },
                )
                if (hasMultipleSources) {
                    add(
                        PrismMenuAction(
                            label = "调整顺序",
                            icon = "layers",
                            description = "设置音源在搜索和列表中的优先顺序",
                            navigates = true,
                        ) {
                            manageMenuOpen = false
                            sortOpen = true
                        },
                    )
                }
            },
        )
    }

    if (batchOpen && state.plugins.isNotEmpty()) {
        SourcesBatchManageDialog(
            installedPlugins = state.plugins,
            plugins = plugins,
            busyState = busyState,
            operationScope = operationScope,
            onStatus = onStatus,
            onDismiss = { batchOpen = false },
        )
    }

    if (subscriptionsOpen) {
        SourcesSubscriptionsAndUpdateDialog(
            subscriptions = state.subscriptions,
            plugins = plugins,
            busyState = busyState,
            updateProgress = effectiveSubProgress,
            operationScope = operationScope,
            autoUpdateSubscriptions = effectiveAutoUpdate,
            onToggleAutoUpdate = toggleAutoUpdate,
            onAddSubscription = {
                subscriptionsOpen = false
                pluginViewModel.showAdd(true)
            },
            onSourceNotice = { sourceNotice = it },
            onImport = onImport,
            onStatus = onStatus,
            onDismiss = { subscriptionsOpen = false },
        )
    }

    if (findOpen && displayPlugins.isNotEmpty()) {
        SourcesQuickFindDialog(
            plugins = displayPlugins,
            onJumpToPlugin = { targetId ->
                pendingJumpPluginId = targetId
                findOpen = false
            },
            onDismiss = { findOpen = false },
        )
    }

    if (sortOpen && displayPlugins.size > 1) {
        SourcesQuickSortDialog(
            plugins = displayPlugins,
            onCommitOrder = { nextOrder -> persistOrder(nextOrder) },
            onDismiss = { sortOpen = false },
        )
    }
}

/**
 * Second-tier list toolbar sitting directly above the installed sources list:
 * - Left: muted section heading (`已安装音源`).
 * - Right: lightweight high-frequency actions (`查找` · `管理` · `订阅与更新`), wrapping safely on narrow screens.
 * - Full TV D-pad focus chain: Banner ⇄ Toolbar ⇄ First source row, and leftmost tool Left → Settings rail.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourcesListToolbar(
    compact: Boolean,
    stacked: Boolean,
    busy: Boolean,
    edgeToRail: Modifier,
    bodyFocusMemory: MutableState<FocusRequester?>,
    bannerPrimaryAnchor: FocusAnchor,
    bannerSecondaryAnchor: FocusAnchor,
    findButtonAnchor: FocusAnchor,
    manageButtonAnchor: FocusAnchor,
    subsButtonAnchor: FocusAnchor,
    firstRowAnchor: () -> FocusAnchor?,
    onScrollToBanner: (FocusAnchor) -> Unit,
    onScrollToFirstRow: () -> Unit,
    onFind: () -> Unit,
    onManage: () -> Unit,
    onSubscriptions: () -> Unit,
) {
    val c = LocalPrismColors.current
    fun toolbarVerticalFallback(bannerTarget: FocusAnchor): Modifier = Modifier.onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        when (event.key) {
            Key.DirectionUp -> if (!bannerTarget.attached) {
                onScrollToBanner(bannerTarget)
                true
            } else false
            Key.DirectionDown -> if (firstRowAnchor()?.attached != true) {
                onScrollToFirstRow()
                true
            } else false
            else -> false
        }
    }
    val heading: @Composable (Modifier) -> Unit = { titleMod ->
        Text(
            text = "已安装音源",
            color = c.muted,
            fontFamily = FontFamily.SansSerif,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            lineHeight = 18.sp,
            letterSpacing = 0.4.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = titleMod,
        )
    }
    val actionsRow: @Composable () -> Unit = {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            SourcesListToolbarButton(
                label = "查找",
                icon = "search",
                onClick = onFind,
                compact = compact,
                modifier = Modifier
                    .focusAnchor(findButtonAnchor)
                    .then(edgeToRail)
                    .then(toolbarVerticalFallback(bannerPrimaryAnchor))
                    .focusProperties {
                        upTo(bannerPrimaryAnchor)
                        rightTo(manageButtonAnchor)
                        downTo(firstRowAnchor())
                    }
                    .rememberFocus(bodyFocusMemory),
            )
            SourcesListToolbarButton(
                label = "管理",
                icon = "checklist",
                onClick = onManage,
                enabled = !busy,
                compact = compact,
                modifier = Modifier
                    .focusAnchor(manageButtonAnchor)
                    .then(toolbarVerticalFallback(bannerSecondaryAnchor))
                    .focusProperties {
                        upTo(bannerSecondaryAnchor, bannerPrimaryAnchor)
                        leftTo(findButtonAnchor)
                        rightTo(subsButtonAnchor)
                        downTo(firstRowAnchor())
                    }
                    .rememberFocus(bodyFocusMemory),
            )
            SourcesListToolbarButton(
                label = "订阅与更新",
                icon = "link",
                onClick = onSubscriptions,
                compact = compact,
                modifier = Modifier
                    .focusAnchor(subsButtonAnchor)
                    .then(toolbarVerticalFallback(bannerSecondaryAnchor))
                    .focusProperties {
                        upTo(bannerSecondaryAnchor, bannerPrimaryAnchor)
                        leftTo(manageButtonAnchor)
                        right = FocusRequester.Cancel
                        downTo(firstRowAnchor())
                    }
                    .rememberFocus(bodyFocusMemory),
            )
        }
    }

    if (stacked) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            heading(Modifier.padding(start = 8.dp))
            actionsRow()
        }
    } else {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            heading(Modifier.weight(1f))
            actionsRow()
        }
    }
}

@Composable
private fun SourcesListToolbarButton(
    label: String,
    icon: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    compact: Boolean = false,
) {
    val c = LocalPrismColors.current
    val shape = RoundedCornerShape(999.dp)
    PrismInteractiveSurface(
        onClick = onClick,
        modifier = modifier.heightIn(min = if (compact) 30.dp else 32.dp),
        shape = shape,
        enabled = enabled,
        focusScale = 1f,
        focusRing = c.focus,
        revealOnFocus = true,
        role = Role.Button,
        contentDescription = label,
        backgroundColor = c.lift,
        borderColor = c.line,
        borderWidth = 0.75.dp,
        contentPadding = PaddingValues(
            horizontal = if (compact) 10.dp else 12.dp,
            vertical = if (compact) 5.dp else 6.dp,
        ),
    ) { focused ->
        Row(
            horizontalArrangement = Arrangement.spacedBy(if (compact) 4.5.dp else 5.5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Glyph(
                kind = icon,
                modifier = Modifier.size(if (compact) 13.dp else 14.dp),
                color = if (focused) c.foreground else c.muted,
            )
            Text(
                text = label,
                color = if (focused) c.foreground else c.foreground.copy(alpha = 0.88f),
                fontFamily = FontFamily.SansSerif,
                fontSize = if (compact) 12.sp else 12.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Room 06.3 studio banner action pill for SourcesPage:
 * - Strictly uses warm-white `--focus` ring (`#FFFDF6`) on the dark studio backdrop (never champagne gold).
 * - Offsets the outer focus ring on the bright ivory primary CTA so contrast stays crisp on focus.
 * - Keeps Banner limited to the 2 primary actions (`+ 添加音源`, `全部更新`) so the right vinyl record and
 *   red label remain completely unobstructed.
 */
@Composable
private fun SourcesBannerActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    icon: String? = null,
    enabled: Boolean = true,
    compact: Boolean = false,
) {
    val c = LocalPrismColors.current
    val isMono = c.isMonoPalette()
    val shape = RoundedCornerShape(999.dp)
    val bg = when {
        primary && isMono -> Color(0xFFEBEBF0)
        primary -> Color(0xFFFCE7C9)
        else -> Color(0x28FFFFFF)
    }
    val ink = when {
        primary && isMono -> Color(0xFF141417)
        primary -> Color(0xFF302217)
        else -> Color.White
    }
    val focusRing = Color(0xFFFFFDF6)
    val hPad = if (compact) 12.dp else 15.dp
    val vPad = if (compact) 7.dp else 8.dp
    val minHeight = if (compact) 34.dp else 38.dp
    val iconSize = if (compact) 14.5.dp else 15.5.dp
    val itemGap = if (compact) 5.dp else 6.5.dp
    val fontSize = if (compact) 13.sp else 14.sp

    val pillContent: @Composable RowScope.() -> Unit = {
        if (icon != null) Glyph(icon, Modifier.size(iconSize), ink)
        Text(
            text = label,
            color = ink,
            fontFamily = FontFamily.SansSerif,
            fontSize = fontSize,
            fontWeight = if (primary) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
    Box(
        modifier
            .then(if (primary) Modifier else Modifier.heightIn(min = minHeight + 4.dp))
            .keepFocusVisible()
            .auraFocus(shape = shape, scale = 1f, ring = focusRing)
            .alpha(if (enabled) 1f else 0.44f)
            .clip(shape)
            .then(if (primary) Modifier else Modifier.background(bg))
            .tvClickable(onClick = { if (enabled) onClick() }, role = Role.Button)
            .semantics { if (!enabled) disabled() }
            .then(if (primary) Modifier.padding(2.5.dp) else Modifier.padding(horizontal = hPad, vertical = vPad)),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = if (primary) {
                Modifier.heightIn(min = minHeight).clip(shape).background(bg).padding(horizontal = hPad, vertical = vPad)
            } else {
                Modifier
            },
            horizontalArrangement = Arrangement.spacedBy(itemGap),
            verticalAlignment = Alignment.CenterVertically,
            content = pillContent,
        )
    }
}
