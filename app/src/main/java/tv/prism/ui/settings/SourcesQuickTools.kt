package tv.prism.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import java.util.Locale
import kotlinx.coroutines.launch
import tv.prism.catalog.matchesQuickFind
import tv.prism.sources.Plugin
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.Input
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.LocalShellTabActive
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismConfirmKeys
import tv.prism.ui.widgets.PrismContentDialog
import tv.prism.ui.widgets.PrismInteractiveSurface
import tv.prism.ui.widgets.SettingsDivider
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.downTo
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.isMonoPalette
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.rowFocus
import tv.prism.ui.widgets.tvClickable
import tv.prism.ui.widgets.viewportScrollFade

private sealed interface QuickFindEntry {
    data class JumpBucket(
        val key: String,
        val icon: String,
        val title: String,
        val subtitle: String,
        val targetPluginId: String,
    ) : QuickFindEntry

    data class PluginMatch(
        val index: Int,
        val plugin: Plugin,
    ) : QuickFindEntry
}

/**
 * Room-04 Quick Find & Jump dialog for 57+ sources:
 * - Type a name, platform keyword, or 1-based number (e.g. `12`) to filter live and jump directly.
 * - When empty and `plugins.size > 10`, surfaces instant shortcuts (`列表末尾`, `列表开头`, and
 *   10-item ranges `01 – 10`, `11 – 20`...) so D-pad users can leap across 57+ sources in 2 clicks.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SourcesQuickFindDialog(
    plugins: List<Plugin>,
    onJumpToPlugin: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val compact = viewport.isCompactWidth || viewport.isShortHeight
    val scope = rememberCoroutineScope()
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    var query by remember { mutableStateOf("") }
    var inputEditing by remember { mutableStateOf(false) }
    val imeSoloMode = (viewport.imeOpen || inputEditing) && viewport.isShortHeight
    val inputFocus = remember { FocusRequester() }
    val firstRowAnchor = remember { FocusAnchor() }
    val closeFocus = remember { FocusRequester() }
    val listState = rememberLazyListState()

    val entries: List<QuickFindEntry> = remember(plugins, query) {
        val q = query.trim()
        if (q.isNotEmpty() || plugins.size <= 10) {
            plugins.mapIndexedNotNull { idx, plugin ->
                if (plugin.matchesQuickFind(q, idx + 1)) QuickFindEntry.PluginMatch(idx, plugin) else null
            }
        } else {
            buildList {
                val lastIdx = plugins.lastIndex
                add(
                    QuickFindEntry.JumpBucket(
                        key = "jump-last",
                        icon = "chev",
                        title = "列表末尾（第 ${plugins.size} 个）",
                        subtitle = plugins[lastIdx].displayName,
                        targetPluginId = plugins[lastIdx].id,
                    ),
                )
                add(
                    QuickFindEntry.JumpBucket(
                        key = "jump-first",
                        icon = "trendUp",
                        title = "列表开头（第 01 个）",
                        subtitle = plugins[0].displayName,
                        targetPluginId = plugins[0].id,
                    ),
                )
                var start = 0
                while (start < plugins.size) {
                    val end = (start + 9).coerceAtMost(lastIdx)
                    val startLabel = String.format(Locale.US, "%02d", start + 1)
                    val endLabel = String.format(Locale.US, "%02d", end + 1)
                    add(
                        QuickFindEntry.JumpBucket(
                            key = "jump-$start",
                            icon = "list",
                            title = "$startLabel – $endLabel",
                            subtitle = if (start == end) {
                                plugins[start].displayName
                            } else {
                                "${plugins[start].displayName} … ${plugins[end].displayName}"
                            },
                            targetPluginId = plugins[start].id,
                        ),
                    )
                    start += 10
                }
            }
        }
    }

    PrismContentDialog(
        title = "查找音源",
        subtitle = "支持拼音首字母、脚本名、版本和作者，也可按分段跳转",
        onDismiss = onDismiss,
        initialFocus = inputFocus,
        width = 580.dp,
        closeFocus = closeFocus,
        scrollable = false,
        compactForIme = imeSoloMode,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Input(
                value = query,
                onChange = { query = it },
                hint = "名称、平台、拼音首字母或序号（1 – ${plugins.size}）",
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(inputFocus)
                    .onPreviewKeyEvent { event ->
                        if (
                            event.type == KeyEventType.KeyDown &&
                            event.key == Key.DirectionDown &&
                            !imeSoloMode &&
                            entries.isNotEmpty() &&
                            !firstRowAnchor.attached
                        ) {
                            scope.launch {
                                firstRowAnchor.requester.requestAfterScroll { listState.scrollToItem(0) }
                            }
                            true
                        } else false
                    }
                    .focusProperties {
                        if (!imeSoloMode && entries.isNotEmpty()) downTo(firstRowAnchor)
                    },
                manualKeyboard = true,
                onEditingChange = { inputEditing = it },
                onSubmit = {
                    inputEditing = false
                    keyboard?.hide()
                    val first = entries.firstOrNull()
                    if (first is QuickFindEntry.PluginMatch && entries.size == 1) {
                        onJumpToPlugin(first.plugin.id)
                    } else if (entries.isNotEmpty()) {
                        if (!firstRowAnchor.requestIfAttached()) {
                            scope.launch {
                                firstRowAnchor.requester.requestAfterScroll { listState.scrollToItem(0) }
                            }
                        }
                    }
                },
            )
            if (imeSoloMode) {
                PrismAction(
                    label = "完成",
                    onClick = {
                        inputEditing = false
                        keyboard?.hide()
                        focusManager.clearFocus()
                    },
                    primary = true,
                    compact = true,
                )
            }
        }
        if (imeSoloMode) {
            return@PrismContentDialog
        }
        if (entries.isEmpty()) {
            Text(
                text = "没有匹配的音源",
                color = c.muted,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 12.dp),
            )
        } else {
            val revealSpec = rememberEdgeBringIntoViewSpec(12.dp)
            CompositionLocalProvider(
                LocalBringIntoViewSpec provides revealSpec,
                LocalFocusRevealInScroll provides true,
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(max = if (compact) 210.dp else 320.dp)
                        .viewportScrollFade(listState, topFade = 14.dp, bottomFade = 14.dp),
                ) {
                    itemsIndexed(
                        items = entries,
                        key = { _, item ->
                            when (item) {
                                is QuickFindEntry.JumpBucket -> item.key
                                is QuickFindEntry.PluginMatch -> "plugin-${item.plugin.id}"
                            }
                        },
                    ) { rowIdx, item ->
                        if (rowIdx > 0) SettingsDivider()
                        val firstMod = if (rowIdx == 0) {
                            Modifier.focusAnchor(firstRowAnchor).focusProperties { up = inputFocus }
                        } else {
                            Modifier
                        }
                        when (item) {
                            is QuickFindEntry.JumpBucket -> {
                                Row(
                                    firstMod
                                        .fillMaxWidth()
                                        .heightIn(min = 50.dp)
                                        .keepFocusVisible()
                                        .rowFocus()
                                        .tvClickable(
                                            onClick = { onJumpToPlugin(item.targetPluginId) },
                                            role = Role.Button,
                                        )
                                        .padding(horizontal = 14.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Glyph(item.icon, Modifier.size(17.dp), c.accent)
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            item.title,
                                            color = c.foreground,
                                            fontSize = 14.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            item.subtitle,
                                            color = c.muted,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Glyph("chevR", Modifier.size(15.dp), c.muted)
                                }
                            }
                            is QuickFindEntry.PluginMatch -> {
                                val plugin = item.plugin
                                val version = plugin.metadata.optString("version").takeIf { it.isNotBlank() }?.let { "v$it" }.orEmpty()
                                val statusText = when {
                                    !plugin.enabled -> "已停用"
                                    plugin.pinnedVersion -> "版本锁定"
                                    else -> "第 ${item.index + 1} 个"
                                }
                                Row(
                                    firstMod
                                        .fillMaxWidth()
                                        .heightIn(min = 50.dp)
                                        .keepFocusVisible()
                                        .rowFocus()
                                        .tvClickable(
                                            onClick = { onJumpToPlugin(plugin.id) },
                                            role = Role.Button,
                                        )
                                        .padding(horizontal = 14.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Text(
                                        String.format(Locale.US, "%02d", item.index + 1),
                                        color = c.muted,
                                        fontSize = 12.5.sp,
                                        style = TextStyle(fontFeatureSettings = "tnum"),
                                        modifier = Modifier.width(24.dp),
                                    )
                                    Row(
                                        Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            plugin.displayName,
                                            color = if (plugin.enabled) c.foreground else c.muted,
                                            fontSize = 14.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        if (version.isNotBlank()) {
                                            Text(
                                                version,
                                                color = c.muted,
                                                fontSize = 12.sp,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                    Text(
                                        statusText,
                                        color = c.muted,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                    )
                                    Glyph("chevR", Modifier.size(15.dp), c.muted)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Room-04 Quick Sort dialog for adjusting source priority order across 57+ plugins via TV D-pad,
 * car rotary knob, or touchscreen:
 * - Select any source to enter grab mode (↑/↓ moves in real time, OK drops, Back cancels grab).
 * - Quick "移至顶部" action jumps the grabbed source straight to #01.
 * - "保存顺序" commits the updated order once.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun SourcesQuickSortDialog(
    plugins: List<Plugin>,
    onCommitOrder: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val compact = viewport.isCompactWidth || viewport.isShortHeight
    val inTouchMode = rememberInTouchMode()
    val touchFirst = LocalDeviceProfile.current.touchFirst
    val scope = rememberCoroutineScope()
    val pluginMap = remember(plugins) { plugins.associateBy { it.id } }
    var order by remember(plugins) { mutableStateOf(plugins.map { it.id }) }
    var grabbedId by remember { mutableStateOf<String?>(null) }
    var sawConfirmDown by remember(grabbedId) { mutableStateOf(false) }
    val initialOrder = remember(plugins) { plugins.map { it.id } }
    val changed = order != initialOrder

    val listState = rememberLazyListState()
    val rowRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val saveFocus = remember { FocusRequester() }
    val cancelFocus = remember { FocusRequester() }
    val closeFocus = remember { FocusRequester() }
    val initialItemFocus = remember { FocusRequester() }
    SideEffect {
        rowRequesters.keys.retainAll(order.toSet())
    }

    fun moveId(id: String, delta: Int) {
        val idx = order.indexOf(id)
        val to = (idx + delta).coerceIn(0, order.lastIndex)
        if (idx < 0 || idx == to) return
        val next = order.toMutableList()
        next.removeAt(idx)
        next.add(to, id)
        order = next
        scope.launch {
            listState.animateScrollToItem((to - 1).coerceAtLeast(0))
        }
    }

    fun moveToTop(id: String) {
        val idx = order.indexOf(id)
        if (idx <= 0) return
        val next = order.toMutableList()
        next.removeAt(idx)
        next.add(0, id)
        order = next
        scope.launch {
            listState.animateScrollToItem(0)
        }
    }

    BackHandler(enabled = LocalShellTabActive.current && grabbedId != null) {
        grabbedId = null
    }

    LaunchedEffect(grabbedId, order) {
        val id = grabbedId ?: return@LaunchedEffect
        if (!inTouchMode) {
            withFrameNanos { }
            rowRequesters[id]?.let { runCatching { it.requestFocus() } }
        }
    }

    val subtitle = when {
        grabbedId != null && !inTouchMode -> "正在移动：↑ ↓ 调整位置 · 确定放置 · 返回取消选中"
        grabbedId != null -> "轻点上移、下移或置顶调整优先级"
        inTouchMode -> "轻点音源选中，使用上移、下移或置顶调整优先级"
        else -> "按确定键抓取音源，方向键上下调整优先级，完成后保存"
    }

    PrismContentDialog(
        title = "调整音源顺序",
        subtitle = subtitle,
        onDismiss = {
            if (grabbedId != null) grabbedId = null else onDismiss()
        },
        initialFocus = initialItemFocus,
        width = 580.dp,
        closeFocus = closeFocus,
        scrollable = false,
    ) {
        val revealSpec = rememberEdgeBringIntoViewSpec(12.dp)
        CompositionLocalProvider(
            LocalBringIntoViewSpec provides revealSpec,
            LocalFocusRevealInScroll provides true,
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(max = if (compact) 180.dp else 290.dp)
                    .viewportScrollFade(listState, topFade = 14.dp, bottomFade = 14.dp),
            ) {
                itemsIndexed(order, key = { _, id -> id }) { idx, id ->
                    val plugin = pluginMap[id] ?: return@itemsIndexed
                    if (idx > 0) SettingsDivider()
                    val isGrabbed = grabbedId == id
                    val anyGrabbed = grabbedId != null
                    val req = remember(id) { rowRequesters.getOrPut(id) { FocusRequester() } }
                    val rowShape = RoundedCornerShape(10.dp)
                    val keyMod = if (isGrabbed && !touchFirst) {
                        Modifier.onPreviewKeyEvent { event ->
                            when (event.key) {
                                Key.DirectionUp -> {
                                    if (event.type == KeyEventType.KeyDown) moveId(id, -1)
                                    true
                                }
                                Key.DirectionDown -> {
                                    if (event.type == KeyEventType.KeyDown) moveId(id, 1)
                                    true
                                }
                                Key.DirectionLeft, Key.DirectionRight -> true
                                Key.Back, Key.Escape -> {
                                    if (event.type == KeyEventType.KeyUp) grabbedId = null
                                    true
                                }
                                in PrismConfirmKeys -> {
                                    if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                                        sawConfirmDown = true
                                    } else if (event.type == KeyEventType.KeyUp && sawConfirmDown) {
                                        sawConfirmDown = false
                                        grabbedId = null
                                    }
                                    true
                                }
                                else -> false
                            }
                        }
                    } else {
                        Modifier
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .then(if (idx == 0) Modifier.focusRequester(initialItemFocus) else Modifier)
                            .focusRequester(req)
                            .then(
                                if (isGrabbed && !touchFirst) {
                                    Modifier.focusProperties {
                                        up = FocusRequester.Cancel
                                        down = FocusRequester.Cancel
                                        left = FocusRequester.Cancel
                                        right = FocusRequester.Cancel
                                    }
                                } else {
                                    Modifier
                                },
                            )
                            .then(keyMod)
                            .keepFocusVisible()
                            .graphicsLayer {
                                alpha = if (anyGrabbed && !isGrabbed) 0.55f else 1f
                            }
                            .then(
                                if (isGrabbed) {
                                    Modifier
                                        .clip(rowShape)
                                        .background(c.accent.copy(alpha = 0.14f))
                                        .border(1.dp, c.accent.copy(alpha = 0.72f), rowShape)
                                } else {
                                    Modifier
                                },
                            )
                            .rowFocus()
                            .tvClickable(
                                onClick = {
                                    grabbedId = if (isGrabbed) null else id
                                },
                                role = Role.Button,
                            )
                            .padding(horizontal = 14.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            String.format(Locale.US, "%02d", idx + 1),
                            color = if (isGrabbed) c.accent else c.muted,
                            fontSize = 12.5.sp,
                            fontWeight = if (isGrabbed) FontWeight.SemiBold else FontWeight.Normal,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                            modifier = Modifier.width(24.dp),
                        )
                        Text(
                            plugin.displayName,
                            color = if (plugin.enabled || isGrabbed) c.foreground else c.muted,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (isGrabbed && !inTouchMode) {
                            Text(
                                buildList {
                                    if (idx > 0) add("↑")
                                    if (idx < order.lastIndex) add("↓")
                                }.joinToString(" ") + " 移动 · 确定放置",
                                color = c.accent,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                            )
                        } else if (!plugin.enabled) {
                            Text("已停用", color = c.muted, fontSize = 11.5.sp, maxLines = 1)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(2.dp))
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val activeId = grabbedId
            if (activeId != null && inTouchMode) {
                val idx = order.indexOf(activeId)
                PrismAction(
                    "上移",
                    { moveId(activeId, -1) },
                    enabled = idx > 0,
                    compact = true,
                )
                PrismAction(
                    "下移",
                    { moveId(activeId, 1) },
                    enabled = idx in 0 until order.lastIndex,
                    compact = true,
                )
                PrismAction(
                    "置顶",
                    { moveToTop(activeId) },
                    enabled = idx > 0,
                    compact = true,
                )
            }
            PrismAction(
                "取消",
                onDismiss,
                Modifier
                    .focusRequester(cancelFocus)
                    .focusProperties { right = saveFocus },
                compact = compact,
            )
            PrismAction(
                if (changed) "保存顺序" else "完成",
                {
                    if (changed) onCommitOrder(order)
                    onDismiss()
                },
                Modifier
                    .focusRequester(saveFocus)
                    .then(if (order.isEmpty()) Modifier.focusRequester(initialItemFocus) else Modifier)
                    .focusProperties { left = cancelFocus },
                primary = true,
                icon = "check",
                compact = compact,
            )
        }
    }
}

@Composable
internal fun SourcesListToolbarButton(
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
internal fun SourcesBannerActionButton(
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
