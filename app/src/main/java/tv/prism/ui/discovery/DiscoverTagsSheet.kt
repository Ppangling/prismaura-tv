package tv.prism.ui.discovery

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import org.json.JSONObject
import tv.prism.sources.Plugin
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.widgets.ApplyPrismDialogWindow
import tv.prism.ui.widgets.AuraIconButton
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.ChoicePopup
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PlatformIcon
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismDialog
import tv.prism.ui.widgets.PrismInteractiveSurface
import tv.prism.ui.widgets.PrismPillChip
import tv.prism.ui.widgets.RestoreFocusAfterDialog
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.prismDialogMotion
import tv.prism.ui.widgets.prismOpticalSurface
import tv.prism.ui.widgets.prismSafeDrawingPadding
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberPrismDialogReveal
import tv.prism.ui.widgets.viewportScrollFade

private val SCENE_KEYWORDS = listOf(
    "通勤", "放松", "专注", "夜晚", "深夜", "夜深", "晨跑", "清晨", "自驾", "驾驶", "开车",
    "健身", "运动", "跑步", "下雨", "雨天", "旅行", "独处", "睡前", "助眠", "午后", "漫步",
    "学习", "工作", "阅读", "咖啡", "酒吧", "校园", "聚会", "派对", "游戏", "散步", "夜晚",
)
private val GENRE_KEYWORDS = listOf(
    "华语", "流行", "民谣", "摇滚", "电子", "电音", "国风", "古风", "爵士", "古典", "嘻哈",
    "说唱", "灵魂", "纯音乐", "轻音乐", "蓝调", "欧美", "日韩", "日语", "韩语", "粤语", "日语",
    "金属", "朋克", "r&b", "acg", "二次元", "影视", "舞曲", "乡村", "后摇", "独立", "英伦",
    "世界音乐", "拉丁", "雷鬼", "朋克", "新世纪", "器乐", "钢琴", "吉他", "翻唱", "现场",
)
private val MOOD_KEYWORDS = listOf(
    "治愈", "怀旧", "想念", "思念", "浪漫", "温柔", "快乐", "开心", "安静", "舒缓", "轻松",
    "热血", "伤感", "孤独", "励志", "温暖", "清冷", "甜蜜", "兴奋", "迷幻", "慵懒", "丧",
)
private val ERA_KEYWORDS = listOf(
    "年代", "千禧", "复古", "经典", "老歌", "金曲", "70", "80", "90", "00", "八十", "九十",
)

internal data class DiscoverTagGroup(
    val title: String,
    val tags: List<Pair<String, JSONObject>>,
)

internal fun groupDiscoveryTags(
    choices: List<Pair<String, JSONObject>>,
    pinnedCount: Int,
): List<DiscoverTagGroup> {
    if (choices.isEmpty()) return emptyList()
    val usedIds = HashSet<String>()
    val groups = mutableListOf<DiscoverTagGroup>()
    val clampedPinned = pinnedCount.coerceIn(0, choices.size)
    val pinnedItems = choices.take(clampedPinned).filter { (_, tag) ->
        usedIds.add(tag.optString("id"))
    }
    if (pinnedItems.isNotEmpty()) {
        groups += DiscoverTagGroup("置顶", pinnedItems)
    }

    val remaining = choices.filter { (_, tag) -> tag.optString("id") !in usedIds }
    fun takeMatching(title: String, keywords: List<String>) {
        val matched = remaining.filter { (label, tag) ->
            val id = tag.optString("id")
            if (id in usedIds) return@filter false
            val lower = label.lowercase()
            keywords.any { lower.contains(it) }
        }
        if (matched.isNotEmpty()) {
            matched.forEach { usedIds.add(it.second.optString("id")) }
            groups += DiscoverTagGroup(title, matched)
        }
    }

    takeMatching("场景", SCENE_KEYWORDS)
    takeMatching("曲风", GENRE_KEYWORDS)
    takeMatching("心情", MOOD_KEYWORDS)
    takeMatching("年代", ERA_KEYWORDS)

    val others = choices.filter { (_, tag) -> tag.optString("id") !in usedIds }
    if (others.isNotEmpty()) {
        groups += DiscoverTagGroup(if (groups.isEmpty()) "分类" else "其他", others)
    }
    return groups
}

/**
 * Minimal inline source switcher placed next to "歌单推荐" or "音乐榜单" section titles,
 * aligning with Room-04's `.dxProvider`.
 */
@Composable
internal fun DiscoverSourcePickerButton(
    currentSource: Plugin?,
    availableSources: List<Plugin>,
    onSelectSource: (String) -> Unit,
    modifier: Modifier = Modifier,
    upFocus: FocusRequester? = null,
    contentDescriptionPrefix: String = "切换音源",
) {
    val c = LocalPrismColors.current
    val inTouchMode = rememberInTouchMode()
    val name = currentSource?.displayName.orEmpty()
    if (name.isBlank()) return
    if (availableSources.size <= 1) {
        Text(
            text = name,
            color = c.muted,
            fontSize = 13.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier,
        )
        return
    }

    var open by remember { mutableStateOf(false) }
    var anchor by remember { mutableStateOf(Rect.Zero) }
    val triggerAnchor = remember { FocusAnchor() }
    val tier = LocalAuraVisualTier.current
    val motion = LocalAuraMotion.current
    val chevDeg by animateFloatAsState(
        if (open) 180f else 0f,
        tween(if (tier == AuraVisualTier.Lite || !motion) 0 else 180, easing = FastOutSlowInEasing),
        label = "discover source chev",
    )

    RestoreFocusAfterDialog(
        open = open,
        origin = triggerAnchor.requester,
        fallback = { upFocus },
        enabled = !inTouchMode,
    )

    Box(modifier.onGloballyPositioned { anchor = it.boundsInWindow() }) {
        PrismInteractiveSurface(
            onClick = { open = true },
            modifier = Modifier.focusAnchor(triggerAnchor),
            shape = RoundedCornerShape(8.dp),
            focusScale = 1f,
            focusRing = c.accent,
            revealOnFocus = false,
            role = Role.Button,
            contentDescription = "$contentDescriptionPrefix：$name",
            contentPadding = PaddingValues(horizontal = 7.dp, vertical = 4.dp),
        ) { focused ->
            val ink = if (focused || open) c.foreground else c.muted
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = name,
                    color = ink,
                    fontSize = 13.5.sp,
                    fontWeight = if (focused || open) FontWeight.Medium else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 152.dp),
                )
                Glyph(
                    "chev",
                    Modifier.size(12.dp).graphicsLayer { rotationZ = chevDeg },
                    ink,
                )
            }
        }
        if (open) {
            ChoicePopup(
                options = availableSources,
                selectedIndex = availableSources.indexOfFirst { it.id == currentSource?.id },
                label = { it.displayName },
                onDismiss = { open = false },
                onSelect = { chosen ->
                    open = false
                    if (chosen.id != currentSource?.id) onSelectSource(chosen.id)
                },
                icon = { plugin -> PlatformIcon(plugin.platform, Modifier.size(18.dp)) },
                anchor = anchor,
                showMissingSelectionHint = false,
            )
        }
    }
}

/**
 * Room-04 right-docked grouped category drawer ("全部分类") displaying Pinned / Scene / Genre / Mood / Era / Other tags.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun DiscoverTagsSheet(
    sourceName: String,
    choices: List<Pair<String, JSONObject>>,
    pinnedCount: Int,
    selectedTagId: String,
    onSelect: (JSONObject) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalPrismColors.current
    val currentDismiss by rememberUpdatedState(onDismiss)
    val groups = remember(choices, pinnedCount) { groupDiscoveryTags(choices, pinnedCount) }

    PrismDialog(onDismissRequest = onDismiss, applyEdgeInsets = false) {
        ApplyPrismDialogWindow(dimAmount = 0.56f, blurRadius = 10)
        val reveal by rememberPrismDialogReveal()
        val viewport = LocalPrismViewport.current
        val deviceProfile = LocalDeviceProfile.current
        val inTouchMode = rememberInTouchMode()
        val latestInTouchMode by rememberUpdatedState(inTouchMode)
        val windowFocused = LocalWindowInfo.current.isWindowFocused
        val inputMode = LocalInputModeManager.current
        val view = LocalView.current

        val dockRight = viewport.canDockSideSheet
        val sheetShape = if (dockRight) {
            RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp)
        } else {
            RoundedCornerShape(20.dp)
        }
        val firstSelectedFocus = remember { FocusRequester() }
        val firstAnyFocus = remember { FocusRequester() }
        val hasSelectedMatch = remember(choices, selectedTagId) {
            selectedTagId.isNotEmpty() && choices.any { it.second.optString("id") == selectedTagId }
        }

        LaunchedEffect(windowFocused, hasSelectedMatch) {
            if (!windowFocused) return@LaunchedEffect
            inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
            if (latestInTouchMode) return@LaunchedEffect
            val target = if (hasSelectedMatch) firstSelectedFocus else firstAnyFocus
            repeat(8) {
                withFrameNanos { }
                if (runCatching { target.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
            }
        }

        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .matchParentSize()
                    .pointerInput(Unit) { detectTapGestures { currentDismiss() } },
            )
            val containerModifier = if (dockRight) {
                Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .widthIn(min = 340.dp, max = 420.dp)
                    .fillMaxWidth(0.42f)
            } else {
                Modifier
                    .align(Alignment.Center)
                    .prismSafeDrawingPadding()
                    .padding(horizontal = 16.dp, vertical = 16.dp)
                    .widthIn(max = 460.dp)
                    .fillMaxWidth()
                    .heightIn(max = (viewport.availableHeight - 32.dp).coerceAtLeast(180.dp))
            }
            val scrollState = rememberScrollState()
            val compact = viewport.isCompactWidth || viewport.isShortHeight

            CompositionLocalProvider(
                LocalBringIntoViewSpec provides rememberEdgeBringIntoViewSpec(12.dp),
                LocalFocusRevealInScroll provides true,
            ) {
                Column(
                    containerModifier
                        .prismDialogMotion(reveal)
                        .prismOpticalSurface(sheetShape, c, isDialog = true)
                        .then(if (dockRight && !deviceProfile.isTv) Modifier.prismSafeDrawingPadding() else Modifier)
                        .focusGroup()
                        .padding(horizontal = if (compact) 18.dp else 24.dp, vertical = if (compact) 16.dp else 22.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                text = "全部分类",
                                color = c.foreground,
                                fontSize = if (compact) 19.sp else 21.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                            Text(
                                text = listOfNotNull(
                                    sourceName.takeIf { it.isNotBlank() },
                                    "${choices.size} 个分类",
                                ).joinToString(" · "),
                                color = c.muted,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        AuraIconButton("close", "关闭分类", onDismiss, size = 34.dp)
                    }
                    Spacer(Modifier.height(if (compact) 12.dp else 16.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
                    Spacer(Modifier.height(if (compact) 10.dp else 14.dp))
                    Column(
                        Modifier
                            .weight(1f, fill = dockRight)
                            .fillMaxWidth()
                            .viewportScrollFade(scrollState, topFade = 14.dp, bottomFade = 18.dp)
                            .verticalScroll(scrollState)
                            .padding(vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(if (compact) 14.dp else 18.dp),
                    ) {
                        var assignedFirstAny = false
                        if (selectedTagId.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                PrismPillChip(
                                    label = "恢复默认推荐",
                                    onClick = {
                                        onSelect(JSONObject().put("id", "").put("title", "推荐"))
                                        onDismiss()
                                    },
                                    selected = false,
                                    compact = compact,
                                    role = Role.Button,
                                )
                            }
                        }
                        groups.forEach { group ->
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = group.title,
                                    color = c.muted,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    group.tags.forEach { (label, tag) ->
                                        val id = tag.optString("id")
                                        val isSelected = id == selectedTagId
                                        val requesterModifier = when {
                                            isSelected -> Modifier.focusRequester(firstSelectedFocus)
                                            !assignedFirstAny -> {
                                                assignedFirstAny = true
                                                Modifier.focusRequester(firstAnyFocus)
                                            }
                                            else -> Modifier
                                        }
                                        PrismPillChip(
                                            label = label,
                                            onClick = {
                                                onSelect(tag)
                                                onDismiss()
                                            },
                                            modifier = requesterModifier,
                                            selected = isSelected,
                                            compact = compact,
                                            role = Role.Button,
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
        }
    }
}

/**
 * Room-04 catalog sheet opened from "全部歌单 >" in the Discovery recommendations header.
 * Displays a 2-column grid of wide recommendation banners plus a pagination trigger.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DiscoverCatalogSheet(
    title: String,
    sourceName: String,
    recommendations: List<JSONObject>,
    loading: Boolean,
    hasMore: Boolean,
    onMore: () -> Unit,
    onOpen: (JSONObject) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalPrismColors.current
    val currentDismiss by rememberUpdatedState(onDismiss)

    PrismDialog(onDismissRequest = onDismiss, applyEdgeInsets = false) {
        ApplyPrismDialogWindow(dimAmount = 0.56f, blurRadius = 10)
        val reveal by rememberPrismDialogReveal()
        val viewport = LocalPrismViewport.current
        val deviceProfile = LocalDeviceProfile.current
        val inTouchMode = rememberInTouchMode()
        val latestInTouchMode by rememberUpdatedState(inTouchMode)
        val windowFocused = LocalWindowInfo.current.isWindowFocused
        val inputMode = LocalInputModeManager.current
        val view = LocalView.current

        val dockRight = viewport.canDockSideSheet
        val sheetShape = if (dockRight) {
            RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp)
        } else {
            RoundedCornerShape(20.dp)
        }
        val firstCardFocus = remember { FocusRequester() }
        val closeFocus = remember { FocusRequester() }
        val listState = rememberLazyListState()
        val compact = viewport.isCompactWidth || viewport.isShortHeight

        LaunchedEffect(windowFocused, recommendations.isNotEmpty()) {
            if (!windowFocused) return@LaunchedEffect
            inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
            if (latestInTouchMode) return@LaunchedEffect
            val target = if (recommendations.isNotEmpty()) firstCardFocus else closeFocus
            repeat(8) {
                withFrameNanos { }
                if (runCatching { target.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
            }
        }

        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .matchParentSize()
                    .pointerInput(Unit) { detectTapGestures { currentDismiss() } },
            )
            val containerModifier = if (dockRight) {
                Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .widthIn(min = 420.dp, max = 520.dp)
                    .fillMaxWidth(0.52f)
            } else {
                Modifier
                    .align(Alignment.Center)
                    .prismSafeDrawingPadding()
                    .padding(horizontal = 14.dp, vertical = 14.dp)
                    .widthIn(max = 520.dp)
                    .fillMaxWidth()
                    .heightIn(max = (viewport.availableHeight - 28.dp).coerceAtLeast(200.dp))
            }
            CompositionLocalProvider(
                LocalBringIntoViewSpec provides rememberEdgeBringIntoViewSpec(12.dp),
                LocalFocusRevealInScroll provides true,
            ) {
                Column(
                    containerModifier
                        .prismDialogMotion(reveal)
                        .prismOpticalSurface(sheetShape, c, isDialog = true)
                        .then(if (dockRight && !deviceProfile.isTv) Modifier.prismSafeDrawingPadding() else Modifier)
                        .focusGroup()
                        .padding(horizontal = if (compact) 16.dp else 22.dp, vertical = if (compact) 16.dp else 22.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                text = title.ifBlank { "推荐歌单" },
                                color = c.foreground,
                                fontSize = if (compact) 18.sp else 21.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (sourceName.isNotBlank()) {
                                Text(
                                    text = "$sourceName · 已加载 ${recommendations.size} 个",
                                    color = c.muted,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        AuraIconButton("close", "关闭全部歌单", onDismiss, Modifier.focusRequester(closeFocus), size = 34.dp)
                    }
                    Spacer(Modifier.height(12.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
                    Spacer(Modifier.height(12.dp))
                    val columns = if (viewport.isUltraNarrowWidth) 1 else 2
                    val rows = remember(recommendations, columns) { recommendations.chunked(columns) }
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .viewportScrollFade(listState, topFade = 12.dp, bottomFade = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        contentPadding = PaddingValues(vertical = 4.dp, horizontal = 2.dp),
                    ) {
                        itemsIndexed(
                            rows,
                            key = { rowIdx, chunk -> "row:$rowIdx:${chunk.first().optString("id")}" },
                        ) { rowIdx, chunk ->
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                chunk.forEachIndexed { colIdx, sheet ->
                                    val globalIdx = rowIdx * columns + colIdx
                                    DiscoverWideSheetCard(
                                        sheet = sheet,
                                        fallbackSubtitle = sourceName,
                                        toneIndex = globalIdx,
                                        compact = true,
                                        showChevronBadge = false,
                                        modifier = Modifier
                                            .weight(1f)
                                            .then(if (globalIdx == 0) Modifier.focusRequester(firstCardFocus) else Modifier),
                                        onClick = {
                                            onDismiss()
                                            onOpen(sheet)
                                        },
                                    )
                                }
                                repeat(columns - chunk.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                        if (hasMore || loading) {
                            item(key = "catalog-more") {
                                Box(
                                    Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    PrismAction(
                                        label = if (loading) "正在加载…" else "更多歌单",
                                        onClick = { if (!loading && hasMore) onMore() },
                                        enabled = !loading && hasMore,
                                        trailingIcon = if (loading) null else "chev",
                                        compact = compact,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
