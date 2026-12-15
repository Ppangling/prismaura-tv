package tv.prism.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import androidx.tv.material3.Text
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import tv.prism.MainActivity
import tv.prism.diagnostics.PluginHealthSnapshot
import tv.prism.diagnostics.PluginHealthStatus
import tv.prism.diagnostics.RuntimeDiagnostics
import tv.prism.sources.AccountStatus
import tv.prism.sources.Plugin
import tv.prism.sources.accountInfoState
import tv.prism.sources.clearAccountInfo
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismActionMenu
import tv.prism.ui.widgets.PrismCheckmark
import tv.prism.ui.widgets.PrismConfirmDialog
import tv.prism.ui.widgets.PrismConfirmKeys
import tv.prism.ui.widgets.PrismMenuAction
import tv.prism.ui.widgets.PrismMenuSection
import tv.prism.ui.widgets.RestoreFocusAfterDialog
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.rowFocus
import tv.prism.ui.widgets.tvClickable

internal data class SourceRowReorderState(
    val canReorder: Boolean = false,
    val isReordering: Boolean = false,
    val isTouchDragging: Boolean = false,
    val anyReordering: Boolean = false,
    val dragOffsetY: Float = 0f,
    val index: Int = 0,
    val total: Int = 0,
    val onStart: () -> Unit = {},
    val onMove: (Int) -> Unit = {},
    val onCommit: () -> Unit = {},
    val onCancel: () -> Unit = {},
    val onTouchDragStart: (Float) -> Unit = {},
    val onTouchDragMove: (Float) -> Unit = {},
    val onTouchDragEnd: (Boolean) -> Unit = {},
    val batchSelected: Boolean? = null,
    val onToggleBatch: () -> Unit = {},
    val onJumpToTopTools: (() -> Unit)? = null,
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MainActivity.PluginSourceRow(
    plugin: Plugin,
    owned: Boolean,
    onConfigure: () -> Unit,
    onWillRemove: () -> Unit,
    onRemoveFailed: () -> Unit = {},
    configureFocus: FocusAnchor,
    edge: Modifier = Modifier,
    reorder: SourceRowReorderState = SourceRowReorderState(),
) {
    val c = LocalPrismColors.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val motion = LocalAuraMotion.current
    val touchFirst = LocalDeviceProfile.current.touchFirst
    val inTouchMode = rememberInTouchMode()
    val panelWidth = minOf(LocalSettingsPanelWidth.current, LocalPrismViewport.current.pageBodyWidth)
    val compactSourceRow = panelWidth < 440.dp
    val accountCache by plugins.accountInfoState(context).collectAsState()
    val account = if (plugin.capabilities.has("accountInfo")) accountCache[plugin.id] else null
    val healthMap by RuntimeDiagnostics.pluginHealth.collectAsState()
    val health = if (plugin.enabled) healthMap[plugin.id] else null
    var menuOpen by remember(plugin.id) { mutableStateOf(false) }
    var confirmRemoval by remember(plugin.id) { mutableStateOf(false) }
    var configuredNavigation by remember(plugin.id) { mutableStateOf(false) }
    var updating by remember(plugin.id) { mutableStateOf(false) }
    var rowFocused by remember(plugin.id) { mutableStateOf(false) }
    var rowSize by remember(plugin.id) { mutableStateOf(IntSize.Zero) }
    var sawConfirmDown by remember(reorder.isReordering) { mutableStateOf(false) }
    val bringIntoViewRequester = remember(plugin.id) { BringIntoViewRequester() }
    val handleCoords = remember(plugin.id) { mutableStateOf<LayoutCoordinates?>(null) }
    val latestReorder by rememberUpdatedState(reorder)
    val scope = rememberCoroutineScope()
    RestoreFocusAfterDialog(
        open = menuOpen || confirmRemoval,
        origin = configureFocus.requester,
        fallback = configureFocus.requester,
        enabled = !configuredNavigation,
    )
    fun closeMenu() {
        menuOpen = false
        confirmRemoval = false
    }
    BackHandler(enabled = tv.prism.ui.LocalShellTabActive.current && !touchFirst && reorder.isReordering) { reorder.onCancel() }
    LaunchedEffect(reorder.isReordering, reorder.index, touchFirst) {
        if (reorder.isReordering && !touchFirst) {
            withFrameNanos { }
            configureFocus.requestIfAttached()
            val w = rowSize.width.toFloat().coerceAtLeast(1f)
            val h = rowSize.height.toFloat().coerceAtLeast(1f)
            val lookAhead = h.coerceAtLeast(with(density) { 68.dp.toPx() })
            bringIntoViewRequester.bringIntoView(
                Rect(left = 0f, top = -lookAhead, right = w, bottom = h + lookAhead),
            )
        }
    }
    LaunchedEffect(reorder.isReordering, rowFocused, menuOpen, touchFirst) {
        if (reorder.isReordering && !touchFirst && !menuOpen && !rowFocused) {
            withFrameNanos { }
            configureFocus.requestIfAttached()
        }
    }
    val wobbleDeg = if (!touchFirst && reorder.isReordering && motion) {
        val transition = rememberInfiniteTransition(label = "sourceReorderWobble")
        val angle by transition.animateFloat(
            initialValue = -0.55f,
            targetValue = 0.55f,
            animationSpec = infiniteRepeatable(
                animation = tween(175, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "wobbleAngle",
        )
        angle
    } else 0f
    val canUp = reorder.index > 0
    val canDown = reorder.index < reorder.total - 1
    val isLifted = reorder.isReordering || reorder.isTouchDragging
    val reorderKeyModifier = if (!touchFirst && reorder.isReordering) {
        Modifier.onPreviewKeyEvent { event ->
            when (event.key) {
                Key.DirectionUp -> {
                    if (event.type == KeyEventType.KeyDown && canUp) reorder.onMove(-1)
                    true
                }
                Key.DirectionDown -> {
                    if (event.type == KeyEventType.KeyDown && canDown) reorder.onMove(1)
                    true
                }
                Key.DirectionLeft, Key.DirectionRight -> true
                Key.Back, Key.Escape -> {
                    if (event.type == KeyEventType.KeyUp) reorder.onCancel()
                    true
                }
                in PrismConfirmKeys -> {
                    if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                        sawConfirmDown = true
                    } else if (event.type == KeyEventType.KeyUp && sawConfirmDown) {
                        sawConfirmDown = false
                        reorder.onCommit()
                    }
                    true
                }
                else -> false
            }
        }
    } else Modifier
    val reorderFocusModifier = when {
        !touchFirst && reorder.isReordering -> Modifier.focusProperties {
            up = FocusRequester.Cancel
            down = FocusRequester.Cancel
            left = FocusRequester.Cancel
            right = FocusRequester.Cancel
        }
        !touchFirst && reorder.anyReordering -> Modifier.focusProperties {
            canFocus = false
        }
        else -> Modifier
    }
    val dragHandleModifier = if (touchFirst && reorder.canReorder) {
        Modifier
            .pointerHoverIcon(PointerIcon.Hand)
            .onGloballyPositioned { handleCoords.value = it }
            .pointerInput(plugin.id, reorder.canReorder) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val startCoords = handleCoords.value
                    if (startCoords == null || !startCoords.isAttached) return@awaitEachGesture
                    val startRootY = startCoords.localToRoot(down.position).y
                    down.consume()
                    latestReorder.onTouchDragStart(startRootY)
                    var committed = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Main)
                            val change = event.changes.firstOrNull { it.id == down.id }
                                ?: event.changes.firstOrNull()
                                ?: break
                            if (!change.pressed) {
                                change.consume()
                                committed = true
                                break
                            }
                            change.consume()
                            val currentCoords = handleCoords.value
                            if (currentCoords != null && currentCoords.isAttached) {
                                val fingerRootY = currentCoords.localToRoot(change.position).y
                                latestReorder.onTouchDragMove(fingerRootY)
                            }
                        }
                    } finally {
                        latestReorder.onTouchDragEnd(committed)
                    }
                }
            }
    } else Modifier
    val inBatchMode = reorder.batchSelected != null
    val isBatchChecked = reorder.batchSelected == true
    val rowShape = RoundedCornerShape(10.dp)
    val jumpToolsKeyModifier = if (!inBatchMode && !reorder.anyReordering && reorder.onJumpToTopTools != null) {
        Modifier.onPreviewKeyEvent { event ->
            if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionRight) {
                latestReorder.onJumpToTopTools?.invoke()
                true
            } else {
                false
            }
        }
    } else {
        Modifier
    }
    Row(
        reorderFocusModifier
            .then(if (!touchFirst && reorder.isReordering) Modifier else edge)
            .then(if (reorder.anyReordering) Modifier else Modifier.keepFocusVisible())
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .onSizeChanged { rowSize = it }
            .bringIntoViewRequester(bringIntoViewRequester)
            .graphicsLayer {
                translationY = if (reorder.isTouchDragging) reorder.dragOffsetY else 0f
                rotationZ = wobbleDeg
                val s = if (isLifted) 1.015f else 1f
                scaleX = s
                scaleY = s
                alpha = when {
                    reorder.isTouchDragging || reorder.isReordering -> 1f
                    reorder.anyReordering && !touchFirst -> .52f
                    reorder.anyReordering -> .76f
                    else -> 1f
                }
            }
            .then(
                when {
                    isLifted -> Modifier.clip(rowShape)
                        .background(c.accent.copy(alpha = .14f))
                        .border(1.5.dp, c.accent.copy(alpha = .85f), rowShape)
                    isBatchChecked -> Modifier.clip(rowShape)
                        .background(c.accent.copy(alpha = .09f))
                        .border(1.dp, c.accent.copy(alpha = .35f), rowShape)
                    else -> Modifier
                },
            )
            .focusAnchor(configureFocus)
            .then(reorderKeyModifier)
            .then(jumpToolsKeyModifier)
            .onFocusChanged { rowFocused = it.isFocused }
            .rowFocus()
            .then(if (inBatchMode) Modifier.semantics { selected = isBatchChecked } else Modifier)
            .tvClickable(
                onClick = {
                    when {
                        inBatchMode -> latestReorder.onToggleBatch()
                        reorder.isReordering -> reorder.onCommit()
                        !reorder.anyReordering -> {
                            configuredNavigation = false
                            confirmRemoval = false
                            menuOpen = true
                        }
                    }
                },
                onLongPress = if (!inBatchMode && !touchFirst && reorder.canReorder) {
                    { if (!latestReorder.anyReordering) latestReorder.onStart() }
                } else null,
                role = if (inBatchMode) Role.Checkbox else Role.Button,
                onMenu = if (inBatchMode) {
                    { latestReorder.onToggleBatch() }
                } else {
                    {
                        if (!latestReorder.anyReordering) {
                            configuredNavigation = false
                            confirmRemoval = false
                            menuOpen = true
                        }
                    }
                },
            )
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(if (compactSourceRow) 10.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (inBatchMode) {
            PrismCheckmark(checked = isBatchChecked, size = 20.dp)
        } else if (touchFirst && reorder.canReorder) {
            Box(
                Modifier.size(36.dp)
                    .semantics { contentDescription = "拖动调整顺序" }
                    .then(dragHandleModifier),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(
                    "list",
                    Modifier.size(16.dp),
                    if (reorder.isTouchDragging) c.accent else c.muted.copy(alpha = .7f),
                )
            }
        }
        if (!inBatchMode) {
            Text(
                String.format(Locale.US, "%02d", reorder.index + 1),
                color = if (isLifted) c.accent else c.muted.copy(alpha = .78f),
                fontSize = 12.5.sp,
                fontWeight = if (isLifted) FontWeight.SemiBold else FontWeight.Normal,
                letterSpacing = 0.6.sp,
                style = TextStyle(fontFeatureSettings = "tnum"),
                maxLines = 1,
                modifier = Modifier.width(26.dp),
            )
        }
        val versionText = plugin.metadata.optString("version").takeIf { it.isNotBlank() }?.let { "v$it" }.orEmpty()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    plugin.displayName,
                    color = if (plugin.enabled || isLifted) c.foreground else c.muted,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (plugin.pinnedVersion) {
                    Glyph("lock", Modifier.size(12.dp), c.accent)
                }
                if (versionText.isNotBlank()) {
                    Text(
                        versionText,
                        color = c.muted.copy(alpha = .78f),
                        fontSize = 12.5.sp,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                    )
                }
            }
            if (compactSourceRow && !(!touchFirst && reorder.isReordering) &&
                (health?.status == PluginHealthStatus.FAILING || account?.status == AccountStatus.EXPIRED)
            ) {
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (account?.status == AccountStatus.EXPIRED) PluginAccountStatusPill(account)
                    if (health?.status == PluginHealthStatus.FAILING) PluginHealthPill(health)
                }
            }
        }
        if (!touchFirst && !inTouchMode && reorder.isReordering) {
            Row(
                Modifier.clip(RoundedCornerShape(999.dp))
                    .background(c.accent.copy(alpha = .18f))
                    .border(1.dp, c.accent.copy(alpha = .45f), RoundedCornerShape(999.dp))
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    listOfNotNull(
                        "↑".takeIf { canUp },
                        "↓".takeIf { canDown },
                    ).joinToString(" "),
                    color = c.accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text("上下移动 · 确定保存", color = c.foreground, fontSize = 11.sp)
            }
        } else {
            val signedIn = account != null && account.status == AccountStatus.AUTHENTICATED
            val signedInDotColor = if (signedIn) accountStatusColor(AccountStatus.AUTHENTICATED, c) else null
            val trailingStatus: Triple<String, Color, FontWeight>? = when {
                updating -> Triple("更新中…", c.accent, FontWeight.Medium)
                !plugin.enabled -> Triple("已停用", c.muted.copy(alpha = .66f), FontWeight.Normal)
                plugin.pinnedVersion -> Triple("版本锁定", c.muted.copy(alpha = .78f), FontWeight.Normal)
                account != null && account.status != AccountStatus.EXPIRED -> {
                    val nickname = account.profile?.nickname?.takeIf { it.isNotBlank() }
                    when {
                        signedIn && nickname != null -> Triple(nickname, c.foreground.copy(alpha = .88f), FontWeight.Medium)
                        signedIn -> Triple("已登录", c.foreground.copy(alpha = .86f), FontWeight.Medium)
                        account.status == AccountStatus.UNAUTHENTICATED && plugin.metadata.optBoolean("loginQr") ->
                            Triple("待登录", c.muted.copy(alpha = .54f), FontWeight.Normal)
                        account.status == AccountStatus.UNAUTHENTICATED ->
                            Triple(account.compactSummary(), c.muted.copy(alpha = .54f), FontWeight.Normal)
                        else -> Triple(account.compactSummary(), c.muted.copy(alpha = .72f), FontWeight.Normal)
                    }
                }
                plugin.metadata.optBoolean("loginQr") -> Triple("待登录", c.muted.copy(alpha = .54f), FontWeight.Normal)
                !plugin.capabilities.has("search") -> Triple("不支持搜索", c.muted.copy(alpha = .64f), FontWeight.Normal)
                else -> null
            }
            if (!compactSourceRow && health?.status == PluginHealthStatus.FAILING) {
                PluginHealthPill(health)
            }
            if (!compactSourceRow && account?.status == AccountStatus.EXPIRED) {
                PluginAccountStatusPill(account)
            } else if (trailingStatus != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.widthIn(max = if (compactSourceRow) 92.dp else 148.dp),
                ) {
                    if (signedInDotColor != null && !updating && plugin.enabled && !plugin.pinnedVersion) {
                        Box(
                            Modifier
                                .size(5.dp)
                                .clip(androidx.compose.foundation.shape.CircleShape)
                                .background(signedInDotColor),
                        )
                    }
                    Text(
                        trailingStatus.first,
                        color = trailingStatus.second,
                        fontSize = 12.5.sp,
                        fontWeight = trailingStatus.third,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!inBatchMode) Glyph("chevR", Modifier.size(15.dp), c.muted.copy(alpha = .78f))
        }
    }
    if (menuOpen && !inBatchMode) {
        PrismActionMenu(
            plugin.displayName,
            listOfNotNull(
                plugin.metadata.optString("version").takeIf { it.isNotBlank() }?.let { "v$it" },
                if (plugin.enabled) "已启用" else "已停用",
                plugin.metadata.optString("author").takeIf { it.isNotBlank() },
                account?.let { "账号：${it.compactSummary()}" },
            ).joinToString(" · ").ifBlank { "未提供版本与作者" },
            onDismiss = { closeMenu() },
            actions = buildList {
                // COMMON group: daily operations (update, enable/disable, configure, search)
                if (plugin.updateCandidates().isNotEmpty()) {
                    add(
                        PrismMenuAction(
                            if (updating) "正在更新…" else "更新插件",
                            "refresh",
                            enabled = !busy && !updating,
                            section = PrismMenuSection.COMMON,
                        ) {
                            closeMenu()
                            if (busy || updating) return@PrismMenuAction
                            updating = true
                            busy = true
                            status = "正在更新 ${plugin.displayName}…"
                            lifecycleScope.launch {
                                try {
                                    showPluginImport(plugins.refresh(plugin.id))
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    status = "更新失败：${e.message}"
                                } finally {
                                    updating = false
                                    busy = false
                                }
                            }
                        },
                    )
                }
                // The label describes the next action; the description states the current status.
                add(
                    PrismMenuAction(
                        if (plugin.enabled) "停用音源" else "启用音源",
                        if (plugin.enabled) "disabled" else "enabled",
                        description = if (plugin.enabled) "当前：已启用" else "当前：已停用",
                        keepOpen = true,
                        section = PrismMenuSection.COMMON,
                    ) {
                        scope.launch {
                            try {
                                plugins.setEnabled(plugin.id, !plugin.enabled)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                status = e.message ?: "操作失败"
                            }
                        }
                    },
                )
                /* 进去的都是同一页（变量、登录、平台、音源信息），没有「有没有可改的」这个分岔。 */
                add(
                    PrismMenuAction(
                        "配置音源",
                        "settings",
                        navigates = true,
                        section = PrismMenuSection.COMMON,
                    ) {
                        configuredNavigation = true
                        menuOpen = false
                        onConfigure()
                    },
                )
                /* 这一行常驻、只置灰：菜单开着时条目数量一变，焦点请求会撞上还没挂好的
                   FocusRequester。开关项不关菜单，就必须让列表长度稳定。 */
                if (plugin.capabilities.has("search")) {
                    add(
                        PrismMenuAction(
                            "使用此音源搜索",
                            "search",
                            navigates = true,
                            enabled = plugin.enabled && !busy,
                            section = PrismMenuSection.COMMON,
                        ) {
                            configuredNavigation = true
                            menuOpen = false
                            runCatching { searchUsingSources(setOf(plugin.id)) }.onFailure {
                                configuredNavigation = false
                                status = it.message ?: "无法切换音源"
                            }
                        },
                    )
                }
                // MANAGEMENT group: ordering, version pin, and destructive removal strictly at bottom
                if (!touchFirst && reorder.canReorder) {
                    add(
                        PrismMenuAction(
                            "调整顺序",
                            "list",
                            description = "也可在列表长按确定键调整顺序",
                            enabled = !busy,
                            section = PrismMenuSection.MANAGEMENT,
                        ) {
                            closeMenu()
                            reorder.onStart()
                        },
                    )
                }
                if (owned || plugin.updateCandidates().isNotEmpty()) {
                    add(
                        PrismMenuAction(
                            if (plugin.pinnedVersion) "取消版本锁定" else "锁定当前版本",
                            if (plugin.pinnedVersion) "unlock" else "lock",
                            description = if (plugin.pinnedVersion) "当前：已锁定，跳过自动与批量更新" else "当前：跟随更新",
                            keepOpen = true,
                            section = PrismMenuSection.MANAGEMENT,
                        ) {
                            scope.launch {
                                try {
                                    plugins.setPinnedVersion(plugin.id, !plugin.pinnedVersion)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    status = e.message ?: "操作失败"
                                }
                            }
                        },
                    )
                }
                add(
                    PrismMenuAction(
                        label = "移除音源",
                        icon = "trash",
                        destructive = true,
                        enabled = !busy,
                        keepOpen = true,
                        section = PrismMenuSection.MANAGEMENT,
                    ) { confirmRemoval = true },
                )
            },
        )
        if (confirmRemoval) {
            PrismConfirmDialog(
                "移除 ${plugin.displayName}？",
                "本机歌单和收藏会保留",
                "移除音源",
                onDismiss = { confirmRemoval = false },
                onConfirm = {
                    configuredNavigation = true
                    onWillRemove()
                    closeMenu()
                    lifecycleScope.launch {
                        try {
                            plugins.remove(plugin.id)
                            plugins.clearAccountInfo(plugin.id, context)
                            status = "已移除音源"
                        } catch (e: Exception) {
                            onRemoveFailed()
                            status = e.message ?: "移除失败"
                        }
                    }
                },
                destructive = true,
                confirmIcon = "trash",
            )
        }
    }
}

@Composable
internal fun PluginHealthPill(health: PluginHealthSnapshot, modifier: Modifier = Modifier) {
    val label = health.badgeLabel() ?: return
    val c = LocalPrismColors.current
    val light = c.panel.luminance() > .5f
    val tint = when (health.status) {
        PluginHealthStatus.HEALTHY -> if (light) Color(0xFF2D7A4D) else Color(0xFF7FD19A)
        PluginHealthStatus.SLOW -> if (light) Color(0xFF9C6214) else Color(0xFFE5B567)
        PluginHealthStatus.FAILING -> c.danger
        PluginHealthStatus.IDLE -> c.muted
    }
    val shape = RoundedCornerShape(999.dp)
    Row(
        modifier
            .clip(shape)
            .background(tint.copy(alpha = if (light) .10f else .12f))
            .border(0.75.dp, tint.copy(alpha = .28f), shape)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(Modifier.size(5.dp).clip(CircleShape).background(tint))
        Text(
            label,
            color = tint,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
