package tv.prism.ui.playback

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import tv.prism.library.Song
import tv.prism.playback.ActiveQueue
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.widgets.ApplyPrismDialogWindow
import tv.prism.ui.widgets.AuraMark
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismDialog
import tv.prism.ui.widgets.PrismQueueRow
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.prismSafeDrawingPadding
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.tvClickable
import tv.prism.ui.widgets.viewportScrollFade

@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun QueueDialog(
    queue: List<Song>,
    order: List<Int>,
    queueIndex: Int,
    following: Song?,
    radio: Boolean,
    favorites: List<Song>,
    queuePlaybackFocus: FocusRequester,
    queueRootFocus: FocusRequester,
    detailFocus: (String) -> FocusRequester,
    motionEnabled: Boolean,
    mvCapableIds: Set<String> = emptySet(),
    partyRequesters: Map<String, String> = emptyMap(),
    personalRadarActive: Boolean = false,
    personalRadarSource: String = "",
    personalRadarLoading: Boolean = false,
    onClose: () -> Unit,
    onSongMenu: (Song, Int, FocusRequester) -> Unit,
    onPlay: (Int) -> Unit,
) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val animatePanel = motionEnabled && tier != AuraVisualTier.Lite
    val favoriteKeys = remember(favorites) { favorites.map { it.key }.toSet() }
    val currentQueueFocus = queuePlaybackFocus
    val queueFocusIndex = order.indexOf(queueIndex).coerceAtLeast(0)
    val queueListState = rememberLazyListState(initialFirstVisibleItemIndex = queueFocusIndex)
    val reveal = remember { Animatable(if (animatePanel) 0f else 1f) }
    var cursor by remember { mutableIntStateOf(queueFocusIndex) }
    var navigated by remember { mutableStateOf(false) }
    var focusMove by remember { mutableStateOf<Job?>(null) }
    val panelScope = rememberCoroutineScope()
    val queueCloseFocus = remember { FocusAnchor() }
    var closing by remember { mutableStateOf(false) }
    val closeQueue: () -> Unit = {
        if (!closing) {
            closing = true
            panelScope.launch {
                if (animatePanel) reveal.animateTo(0f, tween(150))
                onClose()
            }
        }
    }
    PrismDialog(onDismissRequest = closeQueue, applyEdgeInsets = false) {
        // Keep system dim and blur off so our animated scrim tracks the drawer smoothly without an abrupt snap.
        ApplyPrismDialogWindow(dimAmount = 0f, allowBlur = false)
        val deviceProfile = LocalDeviceProfile.current
        val viewport = LocalPrismViewport.current
        val view = LocalView.current
        val inTouchMode = rememberInTouchMode()
        val isLight = c.background.luminance() > .5f
        LaunchedEffect(Unit) {
            if (animatePanel) reveal.animateTo(1f, tween(220, easing = FastOutSlowInEasing))
        }
        val window = LocalWindowInfo.current
        val inputMode = LocalInputModeManager.current
        fun requestRow(position: Int) {
            focusMove?.cancel()
            cursor = position
            focusMove = panelScope.launch {
                if (position < 0) { queueCloseFocus.requestIfAttached(); return@launch }
                val index = order.getOrNull(position) ?: return@launch
                val item = queue.getOrNull(index) ?: return@launch
                val target = detailFocus("queue:${item.key}:$index")
                if (queueListState.layoutInfo.visibleItemsInfo.none { it.index == position })
                    queueListState.scrollToItem(position)
                target.requestAfterScroll { queueListState.scrollToItem(position) }
            }
        }
        LaunchedEffect(queueIndex, queueFocusIndex, order.isEmpty(), inTouchMode) {
            snapshotFlow { window.isWindowFocused }.first { it }
            inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
            if (!navigated && !inTouchMode) {
                navigated = true
                requestRow(if (order.isEmpty()) -1 else queueFocusIndex)
            }
        }
        val windowFocused = window.isWindowFocused
        var hadWindowFocus by remember { mutableStateOf(false) }
        LaunchedEffect(windowFocused, order.size, inTouchMode) {
            if (!windowFocused) {
                hadWindowFocus = false
                return@LaunchedEffect
            }
            val regained = !hadWindowFocus
            hadWindowFocus = true
            if (closing || !navigated) return@LaunchedEffect
            if (regained) {
                inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                if (!inTouchMode) {
                    withFrameNanos { }
                    if (!closing) {
                        requestRow(if (order.isEmpty()) -1 else cursor.coerceIn(-1, order.lastIndex))
                    }
                }
            } else if (order.isEmpty() && cursor >= 0) {
                requestRow(-1)
            } else if (order.isNotEmpty() && cursor > order.lastIndex) {
                requestRow(order.lastIndex)
            }
        }
        val currentClose by rememberUpdatedState(closeQueue)
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
            val compactDrawer = viewport.isCompactWidth || maxWidth < 480.dp
            val ultraNarrowDrawer = viewport.isUltraNarrowWidth || maxWidth < 360.dp
            val shortDrawer = viewport.isShortHeight || maxHeight < 380.dp
            val panelWidth = if (ultraNarrowDrawer) {
                (maxWidth - 8.dp).coerceAtLeast(0.dp)
            } else {
                maxOf(maxWidth * .46f, minOf(420.dp, (maxWidth - 24.dp).coerceAtLeast(0.dp)))
            }
            Box(
                Modifier.fillMaxSize()
                    .graphicsLayer { alpha = reveal.value }
                    .background(Color.Black.copy(alpha = .44f))
                    .pointerInput(Unit) { detectTapGestures { currentClose() } },
            )
            Column(
                Modifier.width(panelWidth).fillMaxHeight()
                    .graphicsLayer {
                        val v = reveal.value
                        alpha = v
                        translationX = 24.dp.toPx() * (1f - v)
                    }
                    .focusProperties {
                        enter = {
                            when {
                                order.isEmpty() -> queueCloseFocus.requester
                                !navigated && queueListState.layoutInfo.visibleItemsInfo.any { it.index == queueFocusIndex } -> currentQueueFocus
                                else -> FocusRequester.Default
                            }
                        }
                    }
                    .focusGroup()
                    .onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown || order.isEmpty() ||
                            (event.key != Key.DirectionUp && event.key != Key.DirectionDown)) return@onPreviewKeyEvent false
                        val from = if (navigated) cursor else queueFocusIndex
                        navigated = true
                        requestRow((from + if (event.key == Key.DirectionDown) 1 else -1).coerceIn(-1, order.lastIndex))
                        true
                    }
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                c.panel.copy(alpha = if (tier == AuraVisualTier.Rich) .92f else .98f),
                                c.background.copy(alpha = if (tier == AuraVisualTier.Rich) .92f else .98f),
                            ),
                        ),
                    )
                    .drawBehind {
                        val rimW = 1.dp.toPx()
                        if (tier != AuraVisualTier.Lite) {
                            drawRect(
                                Brush.verticalGradient(
                                    0f to Color.White.copy(alpha = if (isLight) .65f else .16f),
                                    .45f to c.line,
                                    1f to c.line.copy(alpha = c.line.alpha * .45f),
                                ),
                                topLeft = Offset.Zero,
                                size = Size(rimW, size.height),
                            )
                        } else {
                            drawRect(c.line, topLeft = Offset.Zero, size = Size(rimW, size.height))
                        }
                    }
                    .prismSafeDrawingPadding(WindowInsetsSides.Vertical + WindowInsetsSides.End)
                    .pointerInput(Unit) { detectTapGestures { } }
                    .padding(
                        horizontal = if (compactDrawer) 16.dp else 24.dp,
                        vertical = if (shortDrawer) 16.dp else 28.dp,
                    ),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    AuraMark(Modifier.size(if (compactDrawer) 28.dp else 34.dp))
                    Spacer(Modifier.width(if (compactDrawer) 8.dp else 12.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        @OptIn(ExperimentalLayoutApi::class)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                "接下来播放",
                                color = c.foreground,
                                fontSize = if (compactDrawer) 18.sp else 20.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (personalRadarActive || radio) {
                                Row(
                                    Modifier.clip(RoundedCornerShape(999.dp))
                                        .background(c.accent.copy(alpha = .13f))
                                        .border(1.dp, c.accent.copy(alpha = .34f), RoundedCornerShape(999.dp))
                                        .padding(horizontal = 8.dp, vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Glyph("radio", Modifier.size(12.dp), c.accent)
                                    Text(
                                        if (personalRadarActive) "私人雷达 · 无限续播" else "极光电台 · 无限续播",
                                        color = c.accent,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        Text(
                            following?.let { "下一曲 · ${it.title}" }
                                ?: when {
                                    personalRadarActive -> if (personalRadarLoading) "私人雷达正在续曲…" else "等待雷达续播"
                                    radio -> "等待电台续播"
                                    queue.isEmpty() -> "队列为空"
                                    else -> "已到队列末尾"
                                },
                            color = c.muted,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    /* Same close affordance as every menu: a bare X in the corner. */
                    val closeHitSize = when {
                        ultraNarrowDrawer -> 40.dp
                        deviceProfile.touchFirst -> 48.dp
                        else -> 38.dp
                    }
                    Box(
                        Modifier.size(closeHitSize)
                            .focusRequester(queueRootFocus)
                            .focusAnchor(queueCloseFocus)
                            .onFocusChanged { if (it.isFocused && focusMove?.isActive != true) cursor = -1 }
                            .auraFocus(RoundedCornerShape(50), 1f)
                            .clip(CircleShape)
                            .semantics { contentDescription = "关闭播放列表" }
                            .tvClickable(
                                onClick = closeQueue,
                                onLongPress = closeQueue,
                                role = Role.Button,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Glyph("close", Modifier.size(20.dp), c.muted)
                    }
                }
                Spacer(Modifier.height(if (shortDrawer) 8.dp else 14.dp))
                if (queue.isEmpty()) Text("播放歌曲后显示队列", color = c.muted)
                val queueRevealSpec = rememberEdgeBringIntoViewSpec(12.dp)
                CompositionLocalProvider(
                    LocalBringIntoViewSpec provides queueRevealSpec,
                    LocalFocusRevealInScroll provides true,
                ) {
                    LazyColumn(
                        Modifier.weight(1f).fillMaxWidth().viewportScrollFade(queueListState),
                        state = queueListState,
                    ) {
                        itemsIndexed(order, key = { _, index -> index }) { position, index ->
                            val item = queue[index]
                            val rowFocus = detailFocus("queue:${item.key}:$index")
                            val rowModifier = Modifier.focusRequester(rowFocus)
                                .then(if (index == queueIndex) Modifier.focusRequester(currentQueueFocus) else Modifier)
                                .onFocusChanged {
                                    if (it.isFocused && navigated && focusMove?.isActive != true) cursor = position
                                }
                            val activePartyKey = ActiveQueue.takeIf { it.songs === queue }?.entryIdAt(index)
                            val requester = (activePartyKey?.let { partyRequesters[it] } ?: partyRequesters[item.key]).orEmpty()
                            PrismQueueRow(
                                item,
                                position,
                                index == queueIndex,
                                if (position == 0) rowModifier.focusProperties { if (queueCloseFocus.attached) up = queueCloseFocus.requester } else rowModifier,
                                onLongPress = { onSongMenu(item, index, rowFocus) },
                                favorite = item.key in favoriteKeys,
                                showMv = item.pluginId in mvCapableIds,
                                subtitle = if (requester.isNotBlank()) "${item.artist} · 点歌：$requester" else item.artist,
                            ) { closeQueue(); onPlay(index) }
                        }
                        if (queue.isNotEmpty() && (personalRadarActive || radio)) {
                            item(key = "queue-endless-tail") {
                                val tailText = when {
                                    personalRadarActive && personalRadarLoading -> "私人雷达正在续曲…"
                                    personalRadarActive ->
                                        "${if (personalRadarSource.isNotBlank()) "$personalRadarSource · " else ""}播至队尾自动续播，无限发现新歌"
                                    else -> "极光电台 · 临近队尾自动续曲"
                                }
                                Row(
                                    Modifier.fillMaxWidth()
                                        .padding(top = 10.dp, bottom = 6.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(c.accent.copy(alpha = .08f))
                                        .border(1.dp, c.accent.copy(alpha = .20f), RoundedCornerShape(10.dp))
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Glyph("radio", Modifier.size(14.dp), c.accent)
                                    Text(
                                        tailText,
                                        color = c.muted,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
                if (queue.isNotEmpty()) {
                    Spacer(Modifier.height(if (shortDrawer) 6.dp else 10.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(c.foreground.copy(alpha = .08f)))
                    Text(
                        if (inTouchMode) "轻点切歌 · 点按右侧更多管理曲目" else "确定播放 · 长按管理曲目 · 返回关闭",
                        color = c.muted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = if (shortDrawer) 6.dp else 10.dp),
                    )
                }
            }
        }
    }
}
