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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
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
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismDialog
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.prismSafeDrawingPadding
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.uniqueComposeKeys
import tv.prism.ui.widgets.viewportScrollFade

internal fun resolveInitialQueueCursor(
    orderEntryIds: List<String>,
    savedEntryId: String?,
    savedCursor: Int?,
    fallbackIndex: Int,
): Int {
    if (orderEntryIds.isEmpty()) return -1
    val matched = savedEntryId?.let { orderEntryIds.indexOf(it) } ?: -1
    if (matched >= 0) return matched
    return (savedCursor ?: fallbackIndex).coerceIn(-1, orderEntryIds.lastIndex)
}

@Suppress("UNUSED_PARAMETER")
@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun QueueDialog(
    queue: List<Song>,
    order: List<Int>,
    queueIndex: Int,
    following: Int?,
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
    initialListIndex: Int = order.indexOf(queueIndex).coerceAtLeast(0),
    listState: LazyListState = rememberLazyListState(initialFirstVisibleItemIndex = initialListIndex),
    savedCursor: MutableState<Int>? = null,
    savedEntryId: MutableState<String?>? = null,
    skipEntranceAnimation: Boolean = false,
    remaining: String = "",
    onClose: () -> Unit,
    onSongMenu: (Song, String, FocusRequester) -> Unit,
    onPlay: (Int) -> Unit,
) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val palette = rememberPlaybackDrawerPalette(c)
    val animatePanel = motionEnabled && tier != AuraVisualTier.Lite
    val favoriteKeys = remember(favorites) { favorites.map { it.key }.toSet() }
    val currentQueueFocus = queuePlaybackFocus
    val queueFocusIndex = order.indexOf(queueIndex).coerceAtLeast(0)
    val queueListState = listState
    val fallbackEntryIds = remember(queue) { uniqueComposeKeys(queue) { it.key } }
    val queueEntryIds = if (ActiveQueue.songs === queue) ActiveQueue.entryIds else emptyList()
    fun entryIdFor(index: Int): String =
        queueEntryIds.getOrNull(index)
            ?: fallbackEntryIds.getOrNull(index)
            ?: "queue-idx:$index"
    fun rowFocusFor(entryId: String): FocusRequester = detailFocus("queue:$entryId")
    val orderEntryIds = remember(order, queueEntryIds, fallbackEntryIds) {
        order.map { idx -> entryIdFor(idx) }
    }
    val initialCursor = resolveInitialQueueCursor(
        orderEntryIds = orderEntryIds,
        savedEntryId = savedEntryId?.value,
        savedCursor = savedCursor?.value,
        fallbackIndex = queueFocusIndex,
    )
    val reveal = remember { Animatable(if (animatePanel && !skipEntranceAnimation) 0f else 1f) }
    var cursor by remember { mutableIntStateOf(initialCursor) }
    var focusedEntryId by remember { mutableStateOf(orderEntryIds.getOrNull(initialCursor)) }
    fun syncCursor(position: Int) {
        val id = orderEntryIds.getOrNull(position)
        cursor = position
        focusedEntryId = id
        savedCursor?.value = position
        savedEntryId?.value = id
    }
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
        LaunchedEffect(Unit) {
            if (animatePanel && reveal.value < 1f) reveal.animateTo(1f, tween(210, easing = FastOutSlowInEasing))
        }
        val window = LocalWindowInfo.current
        val inputMode = LocalInputModeManager.current
        fun tryFocusRowSynchronously(position: Int): Boolean {
            if (position < 0) return queueCloseFocus.requestIfAttached()
            val entryId = orderEntryIds.getOrNull(position) ?: return false
            if (queueListState.layoutInfo.visibleItemsInfo.none { it.index == position }) return false
            val target = rowFocusFor(entryId)
            return runCatching { target.requestFocus() }.getOrDefault(false)
        }
        fun requestRow(position: Int) {
            focusMove?.cancel()
            syncCursor(position)
            if (tryFocusRowSynchronously(position)) return
            focusMove = panelScope.launch {
                if (position < 0) {
                    queueCloseFocus.requestIfAttached()
                    return@launch
                }
                val entryId = orderEntryIds.getOrNull(position) ?: return@launch
                val target = rowFocusFor(entryId)
                target.requestAfterScroll {
                    if (queueListState.layoutInfo.visibleItemsInfo.isEmpty()) {
                        withFrameNanos { }
                    }
                    val info = queueListState.layoutInfo
                    val visible = info.visibleItemsInfo
                    if (visible.none { it.index == position }) {
                        if (visible.isNotEmpty() && position > visible.last().index) {
                            val viewportHeight = (info.viewportEndOffset - info.viewportStartOffset -
                                info.beforeContentPadding - info.afterContentPadding).coerceAtLeast(1)
                            val maxRowStep = (visible.maxOf { it.size } + info.mainAxisItemSpacing).coerceAtLeast(1)
                            val fitCount = (viewportHeight / maxRowStep).coerceAtLeast(1)
                            val targetFirst = (position - fitCount + 1).coerceAtLeast(0)
                            queueListState.scrollToItem(targetFirst)
                        } else {
                            queueListState.scrollToItem(position)
                        }
                    }
                }
            }
        }
        LaunchedEffect(queueIndex, queueFocusIndex, order.isEmpty(), inTouchMode) {
            snapshotFlow { window.isWindowFocused }.first { it }
            inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
            if (!navigated && !inTouchMode) {
                navigated = true
                requestRow(if (order.isEmpty()) -1 else cursor.coerceIn(-1, order.lastIndex))
            }
        }
        val windowFocused = window.isWindowFocused
        var hadWindowFocus by remember { mutableStateOf(false) }
        LaunchedEffect(windowFocused, orderEntryIds, inTouchMode) {
            if (!windowFocused) {
                hadWindowFocus = false
                return@LaunchedEffect
            }
            val regained = !hadWindowFocus
            hadWindowFocus = true
            if (closing || !navigated) return@LaunchedEffect
            val trackedId = focusedEntryId
            val trackedPos = trackedId?.let { orderEntryIds.indexOf(it) } ?: -1
            if (regained) {
                inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                if (!inTouchMode) {
                    val targetPosition = when {
                        orderEntryIds.isEmpty() -> -1
                        trackedPos >= 0 -> trackedPos
                        else -> cursor.coerceIn(-1, orderEntryIds.lastIndex)
                    }
                    if (trackedPos >= 0 && trackedPos != cursor) syncCursor(trackedPos)
                    if (!tryFocusRowSynchronously(targetPosition)) {
                        withFrameNanos { }
                        if (!closing) {
                            requestRow(targetPosition)
                        }
                    }
                }
            } else if (orderEntryIds.isEmpty() && cursor >= 0) {
                requestRow(-1)
            } else if (trackedId != null && trackedPos >= 0 && trackedPos != cursor) {
                // Keep cursor anchored to the same queue entry when items are inserted/removed ahead of it.
                syncCursor(trackedPos)
                if (!inTouchMode && !tryFocusRowSynchronously(trackedPos)) {
                    requestRow(trackedPos)
                }
            } else if (trackedId != null && trackedPos < 0) {
                // Focused entry was removed; land on the neighbor that shifted into this slot (or previous/close).
                val fallbackPosition = if (orderEntryIds.isEmpty()) -1 else cursor.coerceIn(0, orderEntryIds.lastIndex)
                if (!inTouchMode) {
                    requestRow(fallbackPosition)
                } else {
                    syncCursor(fallbackPosition)
                }
            } else if (orderEntryIds.isNotEmpty() && cursor > orderEntryIds.lastIndex) {
                requestRow(orderEntryIds.lastIndex)
            }
        }
        val currentClose by rememberUpdatedState(closeQueue)
        var menuKeyDown by remember { mutableIntStateOf(-1) }
        LaunchedEffect(closing) {
            if (closing) menuKeyDown = -1
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val isBottomSheet = viewport.isCompactWidth || (viewport.isPortrait && maxWidth < 560.dp)
            val compact = maxWidth < 420.dp || viewport.isCompactWidth
            val ultraCompact = maxWidth < 340.dp || viewport.isUltraNarrowWidth
            val short = maxHeight < 380.dp || viewport.isShortHeight
            val sheetWidth = minOf(430.dp, (maxWidth * 0.64f).coerceAtLeast(minOf(300.dp, maxWidth)))
            val sheetShape = if (isBottomSheet) {
                RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
            } else {
                RectangleShape
            }
            val rowSpacing = if (short) 6.dp else 8.dp
            val headerGap = if (short) 10.dp else 14.dp
            val sheetContainerModifier = if (isBottomSheet) {
                Modifier
                    .fillMaxWidth()
                    .then(
                        if (queue.isEmpty()) Modifier.heightIn(max = maxHeight * 0.90f)
                        else Modifier.fillMaxHeight(0.90f),
                    )
                    .then(
                        if (tier != AuraVisualTier.Lite) {
                            Modifier.shadow(
                                elevation = 20.dp,
                                shape = sheetShape,
                                ambientColor = Color.Black.copy(alpha = .24f),
                                spotColor = Color.Black.copy(alpha = .40f),
                            )
                        } else Modifier,
                    )
                    .clip(sheetShape)
                    .background(palette.panelBg)
                    .border(1.dp, palette.panelBorder, sheetShape)
                    .pointerInput(Unit) { detectTapGestures { } }
                    .prismSafeDrawingPadding(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
                    .padding(horizontal = if (ultraCompact) 12.dp else 16.dp, vertical = 16.dp)
            } else {
                Modifier
                    .width(sheetWidth)
                    .fillMaxHeight()
                    .then(
                        if (tier != AuraVisualTier.Lite) {
                            Modifier.shadow(
                                elevation = 22.dp,
                                shape = sheetShape,
                                ambientColor = Color.Black.copy(alpha = .26f),
                                spotColor = Color.Black.copy(alpha = .44f),
                            )
                        } else Modifier,
                    )
                    .background(palette.panelBg)
                    .drawBehind {
                        val stroke = 1.dp.toPx()
                        drawLine(
                            color = palette.panelBorder,
                            start = Offset(stroke / 2f, 0f),
                            end = Offset(stroke / 2f, size.height),
                            strokeWidth = stroke,
                        )
                    }
                    .pointerInput(Unit) { detectTapGestures { } }
                    .prismSafeDrawingPadding(WindowInsetsSides.Vertical + WindowInsetsSides.End)
                    .padding(
                        start = 24.dp,
                        end = if (compact) 20.dp else 28.dp,
                        top = if (short) 16.dp else 26.dp,
                        bottom = if (short) 16.dp else 24.dp,
                    )
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = reveal.value }
                    .background(palette.scrim)
                    .pointerInput(Unit) { detectTapGestures { currentClose() } },
            )
            Column(
                Modifier
                    .align(if (isBottomSheet) Alignment.BottomCenter else Alignment.CenterEnd)
                    .graphicsLayer {
                        val v = reveal.value
                        alpha = v
                        if (isBottomSheet) {
                            translationY = 44.dp.toPx() * (1f - v)
                        } else {
                            translationX = 44.dp.toPx() * (1f - v)
                        }
                    }
                    .then(sheetContainerModifier)
                    .focusProperties {
                        onEnter = {
                            val target = when {
                                order.isEmpty() || initialCursor < 0 -> queueCloseFocus.requester
                                !navigated && queueListState.layoutInfo.visibleItemsInfo.any { it.index == initialCursor } -> {
                                    val entryId = orderEntryIds.getOrNull(initialCursor)
                                    if (entryId != null) rowFocusFor(entryId) else currentQueueFocus
                                }
                                else -> null
                            }
                            if (target != null) {
                                runCatching { target.requestFocus() }
                            }
                        }
                    }
                    .focusGroup()
                    .onKeyEvent { event ->
                        if (event.key == Key.Menu) {
                            val code = event.nativeKeyEvent.keyCode
                            if (event.type == KeyEventType.KeyDown) {
                                if (event.nativeKeyEvent.repeatCount == 0) menuKeyDown = code
                            } else if (event.type == KeyEventType.KeyUp) {
                                val held = menuKeyDown == code
                                menuKeyDown = -1
                                if (held && !event.nativeKeyEvent.isCanceled) currentClose()
                            }
                            return@onKeyEvent true
                        }
                        false
                    }
                    .onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown || order.isEmpty() ||
                            (event.key != Key.DirectionUp && event.key != Key.DirectionDown)
                        ) {
                            return@onPreviewKeyEvent false
                        }
                        val from = if (navigated) cursor else initialCursor
                        navigated = true
                        requestRow((from + if (event.key == Key.DirectionDown) 1 else -1).coerceIn(-1, order.lastIndex))
                        true
                    },
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FlowRow(
                        Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "播放队列",
                            color = c.foreground,
                            fontSize = if (compact) 18.sp else 20.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.3).sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.semantics { contentDescription = "接下来播放" },
                        )
                        if (order.isNotEmpty()) {
                            Text(
                                "${queueFocusIndex + 1} / ${order.size}",
                                color = c.muted,
                                fontSize = 12.5.sp,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            // Wrap the estimate as a unit, leaving the title and cursor together.
                            if (remaining.isNotBlank()) {
                                Text(
                                    remaining,
                                    color = c.muted,
                                    fontSize = 12.5.sp,
                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (personalRadarActive || radio) {
                            Row(
                                Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(c.accent.copy(alpha = if (c.isLight) .12f else .14f))
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Glyph("radio", Modifier.size(11.dp), c.accent)
                                Text(
                                    if (personalRadarActive) "私人雷达" else "极光电台",
                                    color = c.accent,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    PlaybackDrawerCloseButton(
                        description = "关闭播放列表",
                        onClick = closeQueue,
                        modifier = Modifier
                            .focusRequester(queueRootFocus)
                            .focusAnchor(queueCloseFocus),
                        ultraCompact = ultraCompact,
                        onFocusState = { focused ->
                            if (focused && focusMove?.isActive != true) syncCursor(-1)
                        },
                    )
                }
                Spacer(Modifier.height(headerGap))
                if (queue.isEmpty()) {
                    Text(
                        "队列为空",
                        color = c.muted,
                        fontSize = 13.5.sp,
                        modifier = Modifier.padding(vertical = 10.dp),
                    )
                } else {
                    val queueRevealSpec = rememberEdgeBringIntoViewSpec(10.dp)
                    CompositionLocalProvider(
                        LocalBringIntoViewSpec provides queueRevealSpec,
                        LocalFocusRevealInScroll provides true,
                    ) {
                        LazyColumn(
                            Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .viewportScrollFade(queueListState, topFade = 14.dp, bottomFade = 14.dp),
                            state = queueListState,
                            verticalArrangement = Arrangement.spacedBy(rowSpacing),
                            contentPadding = PaddingValues(horizontal = 3.dp, vertical = 4.dp),
                        ) {
                            itemsIndexed(order, key = { position, index -> orderEntryIds.getOrElse(position) { entryIdFor(index) } }) { position, index ->
                                val item = queue[index]
                                val entryId = orderEntryIds.getOrElse(position) { entryIdFor(index) }
                                val rowFocus = rowFocusFor(entryId)
                                val isCurrent = index == queueIndex
                                val rowModifier = Modifier
                                    .focusRequester(rowFocus)
                                    .then(if (isCurrent) Modifier.focusRequester(currentQueueFocus) else Modifier)
                                    .then(
                                        if (position == 0) {
                                            Modifier.focusProperties {
                                                if (queueCloseFocus.attached) up = queueCloseFocus.requester
                                            }
                                        } else {
                                            Modifier
                                        },
                                    )
                                val activePartyKey = queueEntryIds.getOrNull(index)
                                val requester = (activePartyKey?.let { partyRequesters[it] } ?: partyRequesters[item.key]).orEmpty()
                                val marker = when {
                                    isCurrent -> "当前曲目"
                                    position == following -> "下一首"
                                    else -> ""
                                }
                                val subtitle = listOf(item.artist, item.sourceLabel, requester)
                                    .filter { it.isNotBlank() }.joinToString(" · ")
                                PlaybackDrawerSongRow(
                                    song = item,
                                    current = isCurrent,
                                    number = position + 1,
                                    subtitle = subtitle,
                                    trailingText = item.durationLabel.takeIf { item.durationSeconds > 0 }.orEmpty(),
                                    marker = marker,
                                    modifier = rowModifier,
                                    favorite = item.key in favoriteKeys,
                                    showMv = item.pluginId in mvCapableIds,
                                    compact = compact,
                                    ultraCompact = ultraCompact,
                                    trailingAccent = marker.isNotEmpty(),
                                    onLongPress = {
                                        syncCursor(position)
                                        onSongMenu(item, entryId, rowFocus)
                                    },
                                    onFocusChanged = { focused ->
                                        if (focused && navigated && focusMove?.isActive != true) syncCursor(position)
                                    },
                                    onClick = {
                                        closeQueue()
                                        onPlay(index)
                                    },
                                )
                            }
                            if (personalRadarActive || radio) {
                                item(key = "queue-endless-tail") {
                                    val tailText = when {
                                        personalRadarActive && personalRadarLoading -> "私人雷达续曲中…"
                                        personalRadarActive ->
                                            "${personalRadarSource.takeIf { it.isNotBlank() }?.let { "$it · " }.orEmpty()}自动续曲"
                                        else -> "极光电台 · 自动续曲"
                                    }
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(top = 4.dp, bottom = 2.dp, start = 4.dp, end = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Glyph("radio", Modifier.size(13.dp), c.accent.copy(alpha = .82f))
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
                }
            }
        }
    }
}
