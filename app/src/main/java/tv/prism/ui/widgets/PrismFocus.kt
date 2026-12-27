package tv.prism.ui.widgets

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.Indication
import androidx.compose.foundation.indication
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.focus.FocusProperties
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.BeyondBoundsLayout
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ObserverModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.findNearestBeyondBoundsLayoutAncestor
import androidx.compose.ui.node.observeReads
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.relocation.bringIntoView
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.round
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.runtime.withFrameNanos
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.shouldSuppressAutoFocus

/** Whether the enclosing warm shell tab is currently active; inactive tabs release FocusAnchors and skip focus restores. */
val LocalShellTabActive = compositionLocalOf { true }

/** True while an in-window full-screen layer (player / MV) covers the shell; decorative loops should pause. */
val LocalShellObscured = compositionLocalOf { false }

/* Long titles scroll only on the focused tile: a shelf of moving text is noise, and the
   focused item is the one being read. Motion-off users get the ellipsized static version. */
@Composable
fun Modifier.focusedMarquee(active: Boolean): Modifier {
    val marqueeSuspended = LocalMarqueeSuspended.current
    return if (active && LocalAuraMotion.current && !marqueeSuspended()) {
        basicMarquee(iterations = 3, initialDelayMillis = 1200, repeatDelayMillis = 1200)
    } else this
}

/* A FocusRequester that knows whether anything is bound to it. Compose throws when a
   directional move is routed to a requester whose node has left composition, and every
   focusProperties target here points across pages, so the target has to be checked first. */
class FocusAnchor {
    val requester = FocusRequester()
    private var holders by mutableIntStateOf(0)
    val attached: Boolean get() = holders > 0
    internal fun hold() { holders += 1 }
    internal fun release() { holders -= 1 }
}

fun Modifier.focusAnchor(anchor: FocusAnchor): Modifier =
    then(FocusAnchorElement(anchor)).focusRequester(anchor.requester)

private data class FocusAnchorElement(val anchor: FocusAnchor) : ModifierNodeElement<FocusAnchorNode>() {
    override fun create() = FocusAnchorNode(anchor)
    override fun update(node: FocusAnchorNode) = node.update(anchor)
    override fun InspectorInfo.inspectableProperties() { name = "focusAnchor" }
}

private class FocusAnchorNode(private var anchor: FocusAnchor) :
    Modifier.Node(),
    CompositionLocalConsumerModifierNode,
    ObserverModifierNode {
    private var held = false

    private fun syncHold() {
        if (!isAttached) return
        var active = true
        observeReads {
            active = currentValueOf(LocalShellTabActive)
        }
        if (active && !held) {
            anchor.hold()
            held = true
        } else if (!active && held) {
            anchor.release()
            held = false
        }
    }

    override fun onAttach() {
        syncHold()
    }

    override fun onDetach() {
        if (held) {
            anchor.release()
            held = false
        }
    }

    override fun onObservedReadsChanged() {
        syncHold()
    }

    fun update(next: FocusAnchor) {
        if (anchor === next) return
        if (held) {
            anchor.release()
            held = false
        }
        anchor = next
        syncHold()
    }
}

fun FocusAnchor?.requestIfAttached(): Boolean {
    val anchor = this ?: return false
    if (!anchor.attached) return false
    return runCatching { anchor.requester.requestFocus() }.getOrDefault(false)
}

@Composable
internal fun RestoreFocusAfterDialog(
    open: Boolean,
    origin: FocusRequester?,
    fallback: FocusRequester?,
    enabled: Boolean = true,
) = RestoreFocusAfterDialog(open = open, origin = origin, fallback = { fallback }, enabled = enabled)

/** Restore only after the dialog has released its window; the opener owns the return target. */
@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
internal fun RestoreFocusAfterDialog(
    open: Boolean,
    origin: FocusRequester?,
    fallback: () -> FocusRequester? = { null },
    enabled: Boolean = true,
) {
    val profile = LocalDeviceProfile.current
    val view = LocalView.current
    val windowInfo = LocalWindowInfo.current
    val windowFocused = windowInfo.isWindowFocused
    val inputMode = LocalInputModeManager.current
    val tabActive = LocalShellTabActive.current
    val currentOrigin by rememberUpdatedState(origin)
    val currentFallback by rememberUpdatedState(fallback)
    val currentTabActive by rememberUpdatedState(tabActive)
    var wasOpen by remember { mutableStateOf(false) }
    var sawWindowBlur by remember { mutableStateOf(false) }
    LaunchedEffect(open, windowFocused, enabled, tabActive) {
        if (open) {
            wasOpen = true
            if (!windowFocused) sawWindowBlur = true
            return@LaunchedEffect
        }
        if (!wasOpen) return@LaunchedEffect
        if (!enabled || !tabActive) {
            wasOpen = false
            sawWindowBlur = false
            return@LaunchedEffect
        }
        if (!windowFocused) {
            sawWindowBlur = true
            return@LaunchedEffect
        }

        try {
            inputMode.requestKeyboardModeIfRemote(profile, view.isInTouchMode)
            if (shouldSuppressAutoFocus(profile, inputMode, view.isInTouchMode)) {
                return@LaunchedEffect
            }
            if (!sawWindowBlur) {
                /* Dialog closed while parent windowFocused stayed true (in-window overlay or
                   pre-blur dismiss): yield 2 frames and verify window focus before restoring. */
                repeat(2) { withFrameNanos { } }
                if (!windowInfo.isWindowFocused) {
                    sawWindowBlur = true
                    return@LaunchedEffect
                }
                if (!currentTabActive) return@LaunchedEffect
                inputMode.requestKeyboardModeIfRemote(profile, view.isInTouchMode)
                if (shouldSuppressAutoFocus(profile, inputMode, view.isInTouchMode)) {
                    return@LaunchedEffect
                }
            }

            /* Request the exact target BEFORE calling view.requestFocus() so AndroidComposeView
               does not briefly focus child #0 (e.g. first list card) before snapping back to origin. */
            fun requestTargetSafely(target: FocusRequester): Boolean {
                val ok = runCatching { target.requestFocus() }.getOrDefault(false)
                if (!view.hasFocus()) {
                    view.requestFocus()
                    return runCatching { target.requestFocus() }.getOrDefault(ok)
                }
                return ok
            }
            val frame0Origin = currentOrigin
            if (frame0Origin != null) {
                requestTargetSafely(frame0Origin)
            } else {
                currentFallback()?.let { requestTargetSafely(it) }
            }

            /* ALWAYS yield at least 1 frame and re-verify/re-request (up to 4 frames):
               if Frame 0 was a Compose Active no-op or recomposition ran on Frame 1, this catches it. */
            var restored = false
            if (currentOrigin != null) {
                for (attempt in 0 until 4) {
                    withFrameNanos { }
                    if (!windowInfo.isWindowFocused) {
                        sawWindowBlur = true
                        return@LaunchedEffect
                    }
                    if (!currentTabActive) return@LaunchedEffect
                    inputMode.requestKeyboardModeIfRemote(profile, view.isInTouchMode)
                    if (shouldSuppressAutoFocus(profile, inputMode, view.isInTouchMode)) {
                        return@LaunchedEffect
                    }
                    val target = currentOrigin
                    if (target != null && requestTargetSafely(target)) {
                        restored = true
                        break
                    }
                }
            }
            if (!restored) {
                val resolvedFallback = currentFallback()
                if (resolvedFallback != null) {
                    requestTargetSafely(resolvedFallback)
                    for (attempt in 0 until 4) {
                        withFrameNanos { }
                        if (!windowInfo.isWindowFocused) {
                            sawWindowBlur = true
                            return@LaunchedEffect
                        }
                        if (!currentTabActive) return@LaunchedEffect
                        inputMode.requestKeyboardModeIfRemote(profile, view.isInTouchMode)
                        if (shouldSuppressAutoFocus(profile, inputMode, view.isInTouchMode)) {
                            return@LaunchedEffect
                        }
                        val target = currentFallback()
                        if (target != null && requestTargetSafely(target)) {
                            break
                        }
                    }
                }
            }
        } finally {
            if (!open && windowInfo.isWindowFocused) {
                wasOpen = false
                sawWindowBlur = false
            }
        }
    }
}

/** Reveal the card plus the focus border. */
internal fun Modifier.keepFocusVisible(): Modifier = then(FocusRevealElement(includeDescendants = false))

/** Keep a form label and its focused control visible together. */
internal fun Modifier.revealRow(): Modifier = then(FocusRevealElement(includeDescendants = true))

private data class FocusRevealElement(val includeDescendants: Boolean) : ModifierNodeElement<FocusRevealNode>() {
    override fun create() = FocusRevealNode(includeDescendants)
    override fun update(node: FocusRevealNode) { node.includeDescendants = includeDescendants }
    override fun InspectorInfo.inspectableProperties() { name = "focusReveal" }
}

/** True inside a vertical scroller whose BringIntoViewSpec already pads focused items. */
internal val LocalFocusRevealInScroll = compositionLocalOf { false }

private class FocusRevealNode(var includeDescendants: Boolean) : Modifier.Node(),
    FocusEventModifierNode, LayoutAwareModifierNode, CompositionLocalConsumerModifierNode {
    private var itemSize = IntSize.Zero
    private var focused = false
    private var scrollJob: Job? = null

    override fun onRemeasured(size: IntSize) { itemSize = size }

    override fun onFocusEvent(focusState: FocusState) {
        val active = if (includeDescendants) focusState.hasFocus else focusState.isFocused
        if (focused == active) return
        focused = active
        scrollJob?.cancel()
        scrollJob = if (active) {
            val specPadsMargin = !includeDescendants && currentValueOf(LocalFocusRevealInScroll)
            coroutineScope.launch {
                withFrameNanos { }
                bringIntoView {
                    val margin = if (specPadsMargin) 0f else with(requireDensity()) { (if (includeDescendants) 8.dp else 12.dp).toPx() }
                    Rect(-margin, -margin, itemSize.width + margin, itemSize.height + margin)
                }
            }
        } else null
    }

    override fun onDetach() {
        focused = false
        scrollJob = null
    }
}

private class BeyondBoundsCaptureHolder {
    private val attached = LinkedHashSet<BeyondBoundsCaptureNode>()
    fun attach(node: BeyondBoundsCaptureNode) {
        attached.add(node)
    }
    fun detach(node: BeyondBoundsCaptureNode) {
        attached.remove(node)
    }
    fun resolve(): BeyondBoundsLayout? =
        attached.firstOrNull { it.isAttached }?.findNearestBeyondBoundsLayoutAncestor()
}

private data class BeyondBoundsCaptureElement(
    val holder: BeyondBoundsCaptureHolder,
) : ModifierNodeElement<BeyondBoundsCaptureNode>() {
    override fun create() = BeyondBoundsCaptureNode(holder)
    override fun update(node: BeyondBoundsCaptureNode) = node.update(holder)
    override fun InspectorInfo.inspectableProperties() { name = "beyondBoundsCapture" }
}

private class BeyondBoundsCaptureNode(
    private var holder: BeyondBoundsCaptureHolder,
) : Modifier.Node() {
    override fun onAttach() = holder.attach(this)
    override fun onDetach() = holder.detach(this)

    fun update(next: BeyondBoundsCaptureHolder) {
        if (holder === next) return
        if (isAttached) holder.detach(this)
        holder = next
        if (isAttached) holder.attach(this)
    }
}

/** Mount without moving the viewport. Apply the modifier outside any nested horizontal list. */
@Composable
internal fun rememberVerticalFocusSearch(): Pair<Modifier, (Key, () -> FocusRequester?) -> Boolean> {
    val holder = remember { BeyondBoundsCaptureHolder() }
    val modifier = remember(holder) { BeyondBoundsCaptureElement(holder) }
    val request: (Key, () -> FocusRequester?) -> Boolean = remember(holder) {
        { direction, target ->
            fun focus() = target()?.let { runCatching { it.requestFocus() }.getOrDefault(false) } ?: false
            val searchDirection = when (direction) {
                Key.DirectionUp -> BeyondBoundsLayout.LayoutDirection.Above
                Key.DirectionDown -> BeyondBoundsLayout.LayoutDirection.Below
                else -> null
            }
            when {
                searchDirection == null -> false
                focus() -> true
                else -> holder.resolve()?.layout(searchDirection) {
                    when {
                        focus() -> true
                        !hasMoreContent -> false
                        else -> null
                    }
                } == true
            }
        }
    }
    return modifier to request
}

/** Edge-align focused controls in one pass with breathing margin so focus rings stay clear without double-scroll bounce. */
@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun rememberEdgeBringIntoViewSpec(
    edgeMargin: Dp = 12.dp,
    topMargin: Dp = edgeMargin,
    bottomMargin: Dp = edgeMargin,
): BringIntoViewSpec {
    val density = LocalDensity.current
    val topMarginPx = with(density) { topMargin.toPx() }
    val bottomMarginPx = with(density) { bottomMargin.toPx() }
    return remember(topMarginPx, bottomMarginPx) {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                if (containerSize <= 0f) return 0f
                val slack = (containerSize - size).coerceAtLeast(0f)
                val totalRequested = (topMarginPx + bottomMarginPx).coerceAtLeast(0f)
                val scale = if (totalRequested > slack && totalRequested > 0f) slack / totalRequested else 1f
                val top = (topMarginPx * scale).coerceAtLeast(0f)
                val bottom = (bottomMarginPx * scale).coerceAtLeast(0f)
                val leading = offset - top
                val trailing = offset + size + bottom
                val delta = when {
                    leading < 0f && trailing > containerSize -> 0f
                    leading < 0f -> leading
                    trailing > containerSize -> trailing - containerSize
                    else -> 0f
                }
                val clamped = if (size > containerSize && offset > 0f && delta > offset) offset else delta
                return round(clamped)
            }
        }
    }
}

/** A card row has one vertical reveal when entered. Child requests belong to its own axis. */
@OptIn(ExperimentalFoundationApi::class)
internal class FocusRowRevealSpec(
    private val delegate: BringIntoViewSpec,
    private val isRowFocused: () -> Boolean,
) : BringIntoViewSpec by delegate {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
        if (isRowFocused()) 0f else delegate.calculateScrollDistance(offset, size, containerSize)
}

internal suspend fun LazyListState.revealFocusRow(index: Int, motion: Boolean) {
    val layout = layoutInfo
    val shelf = layout.visibleItemsInfo.firstOrNull { it.index == index }
    if (shelf == null) {
        if (motion) animateScrollToItem(index) else scrollToItem(index)
        return
    }
    // viewportStartOffset is -beforeContentPadding (the top clip edge) while offset 0 sits
    // right below beforeContentPadding. Reserve clearance inside both clip boundaries so card
    // focus scale, lift, and outer glow never touch the LazyColumn clip edge.
    val fallbackInset = ((layout.viewportEndOffset - layout.viewportStartOffset) * .03f).toInt().coerceIn(20, 32)
    val topInset = if (layout.beforeContentPadding > 0) layout.beforeContentPadding else fallbackInset
    val bottomInset = if (layout.afterContentPadding > 0) {
        layout.afterContentPadding.coerceAtMost(maxOf(layout.beforeContentPadding, fallbackInset))
    } else fallbackInset
    val safeStart = if (index == 0) 0 else layout.viewportStartOffset + topInset
    val safeEnd = layout.viewportEndOffset - bottomInset
    val distance = when {
        shelf.offset < safeStart -> shelf.offset - safeStart
        shelf.offset + shelf.size > safeEnd ->
            (shelf.offset + shelf.size - safeEnd)
                .coerceAtMost((shelf.offset - safeStart).coerceAtLeast(0))
        else -> 0
    }
    if (distance != 0) {
        if (motion) animateScrollBy(distance.toFloat())
        else scrollBy(distance.toFloat())
    }
}

/** Keep a removed card's slot until its dialog closes or another control takes focus. */
internal class DynamicListFocusMemory {
    var focusedKey: String? = null
        private set
    var pendingIndex by mutableStateOf<Int?>(null)

    fun onFocused(key: String?) {
        focusedKey = key
        pendingIndex = null
    }
}

@Composable
internal fun DynamicListFocusRecoveryEffect(
    itemKeys: List<String>,
    memory: DynamicListFocusMemory,
    tabActive: Boolean,
    windowFocused: Boolean,
    blocked: Boolean,
    shouldAutoFocus: () -> Boolean,
    hasHostFocus: () -> Boolean,
    focusItem: suspend (index: Int, key: String) -> Boolean,
    focusFallback: () -> Boolean,
) {
    val windowInfo = LocalWindowInfo.current
    val latestShouldAutoFocus by rememberUpdatedState(shouldAutoFocus)
    val latestHasFocus by rememberUpdatedState(hasHostFocus)
    val latestFocusItem by rememberUpdatedState(focusItem)
    val latestFallback by rememberUpdatedState(focusFallback)

    // Read the outgoing focus before Compose detaches the old row. Only commit after composition.
    val previousKeys = remember(memory) { mutableStateOf(itemKeys) }
    val removedIndex = remember(memory, itemKeys) {
        val key = memory.focusedKey
        if (key != null && tabActive && hasHostFocus() && key !in itemKeys) {
            previousKeys.value.indexOf(key).takeIf { it >= 0 }
        } else null
    }
    SideEffect {
        if (previousKeys.value != itemKeys) {
            previousKeys.value = itemKeys
            if (removedIndex != null && memory.focusedKey !in itemKeys) {
                memory.onFocused(null)
                memory.pendingIndex = removedIndex
            }
        }
    }

    val pending = memory.pendingIndex
    LaunchedEffect(memory, itemKeys, pending, tabActive, windowFocused, blocked) {
        if (pending == null) return@LaunchedEffect
        if (!tabActive) {
            memory.pendingIndex = null
            return@LaunchedEffect
        }
        if (!windowFocused || blocked) return@LaunchedEffect
        repeat(3) { withFrameNanos {} }
        if (!windowInfo.isWindowFocused || memory.pendingIndex != pending) return@LaunchedEffect
        if (latestShouldAutoFocus() && !latestHasFocus()) {
            val index = pending.coerceAtMost(itemKeys.lastIndex)
            if (index < 0 || !latestFocusItem(index, itemKeys[index])) latestFallback()
        }
        memory.pendingIndex = null
    }
}

/** Reveal a lazy item before retrying; leave composition changes time to attach its target. */
internal suspend fun FocusRequester.requestAfterScroll(
    maxFrames: Int = 30,
    timeoutMs: Long = 1000L,
    scroll: suspend () -> Unit,
): Boolean {
    if (runCatching { requestFocus() }.getOrDefault(false)) return true
    return withTimeoutOrNull(timeoutMs) {
        scroll()
        repeat(maxFrames) {
            withFrameNanos { }
            if (runCatching { requestFocus() }.getOrDefault(false)) return@withTimeoutOrNull true
        }
        false
    } ?: false
}

/* A named edge may only point at a node that is still composed: when the user presses the
   key, Compose dereferences the stored requester inside moveFocus and throws
   "FocusRequester is not initialized" for a ghost — killing the whole activity, because the
   exception escapes from the key dispatch, not from our handler. Anchors know whether they
   own a node, so edges are named through these helpers: the first live candidate wins, and
   when none is alive the edge stays unnamed and the geometric search takes over. */
fun FocusProperties.upTo(vararg candidates: FocusAnchor?) {
    candidates.firstOrNull { it != null && it.attached }?.let { up = it.requester }
}

fun FocusProperties.downTo(vararg candidates: FocusAnchor?) {
    candidates.firstOrNull { it != null && it.attached }?.let { down = it.requester }
}

fun FocusProperties.leftTo(vararg candidates: FocusAnchor?) {
    candidates.firstOrNull { it != null && it.attached }?.let { left = it.requester }
}

fun FocusProperties.rightTo(vararg candidates: FocusAnchor?) {
    candidates.firstOrNull { it != null && it.attached }?.let { right = it.requester }
}

/* Remembers the last focused node in a shared slot so a later key (the mini player's Up)
   can hand focus back to the body control the remote came from. The slot may hold a
   requester whose node has left composition; the read side must tolerate that. */
@Composable
fun Modifier.rememberFocus(memory: MutableState<FocusRequester?>): Modifier {
    val requester = remember { FocusRequester() }
    return then(Modifier.focusRequester(requester).onFocusChanged { if (it.isFocused) memory.value = requester })
}

/**
 * Scrolls a [LazyListState] back to `(0, 0)` once whenever focus enters the top-most focusable
 * header/row from below, ensuring non-focusable titles, covers, and banners above that control
 * never stay clipped off the top edge on TV remotes.
 */
@Composable
internal fun Modifier.revealTopOnFocus(
    listState: LazyListState,
    enabled: Boolean = true,
): Modifier {
    val motion = LocalAuraMotion.current
    var hasFocus by remember(listState) { mutableStateOf(false) }
    LaunchedEffect(hasFocus, enabled, listState) {
        if (!hasFocus || !enabled) return@LaunchedEffect
        withFrameNanos { }
        if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0) {
            if (motion) listState.animateScrollToItem(0) else listState.scrollToItem(0)
        }
    }
    return onFocusChanged { hasFocus = it.hasFocus }
}

/** [ScrollState] counterpart to [revealTopOnFocus] for non-lazy vertical panels with top banners. */
@Composable
internal fun Modifier.revealTopOnFocus(
    scrollState: ScrollState,
    enabled: Boolean = true,
): Modifier {
    val motion = LocalAuraMotion.current
    var hasFocus by remember(scrollState) { mutableStateOf(false) }
    LaunchedEffect(hasFocus, enabled, scrollState) {
        if (!hasFocus || !enabled) return@LaunchedEffect
        withFrameNanos { }
        if (scrollState.value > 0) {
            if (motion) scrollState.animateScrollTo(0) else scrollState.scrollTo(0)
        }
    }
    return onFocusChanged { hasFocus = it.hasFocus }
}

private class PointerPressLatch(var pressed: Boolean = false)

/**
 * Pointer/touch tap handler that renders [LocalIndication] press feedback WITHOUT attaching a
 * Compose FocusTargetNode (`isFocusable == false` in both Compose focus and Accessibility trees).
 */
@Composable
internal fun Modifier.pointerTapWithPress(
    key: Any? = Unit,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    onTap: () -> Unit,
): Modifier {
    val currentOnTap by rememberUpdatedState(onTap)
    return this
        .indication(interactionSource, LocalIndication.current)
        .pointerInput(key, interactionSource) {
            detectTapGestures(
                onPress = { offset ->
                    val press = PressInteraction.Press(offset)
                    interactionSource.tryEmit(press)
                    val released = tryAwaitRelease()
                    interactionSource.tryEmit(
                        if (released) PressInteraction.Release(press) else PressInteraction.Cancel(press),
                    )
                },
                onTap = { currentOnTap() },
            )
        }
}

internal val PrismConfirmKeys = setOf(
    Key.DirectionCenter,
    Key.Enter,
    Key.NumPadEnter,
    Key.ButtonA,
    Key.ButtonSelect,
)

/** Remote and pointer activation share one gesture owner, including cancellation and key release. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun Modifier.tvClickable(
    onClick: () -> Unit,
    onLongPress: (() -> Unit)? = null,
    role: Role? = null,
    focusOnClick: Boolean = true,
    onMenu: (() -> Unit)? = onLongPress,
    interactionSource: MutableInteractionSource? = null,
    indication: Indication? = LocalIndication.current,
): Modifier {
    val click by rememberUpdatedState(onClick)
    var focused by remember { mutableStateOf(false) }
    val pointerPress = remember { PointerPressLatch() }
    val selfFocus = remember { FocusRequester() }
    val inputMode = LocalInputModeManager.current
    val pointerPressTracker = if (focusOnClick) {
        Modifier.pointerInput(Unit) {
            try {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        when (event.type) {
                            PointerEventType.Press -> pointerPress.pressed = true
                            PointerEventType.Exit -> if (event.changes.none { it.pressed }) {
                                pointerPress.pressed = false
                            }
                            else -> Unit
                        }
                    }
                }
            } finally {
                pointerPress.pressed = false
            }
        }
    } else {
        Modifier
    }
    if (onLongPress == null && onMenu == null) {
        val resolvedInteractionSource = interactionSource ?: remember { MutableInteractionSource() }
        var activeKeyPress by remember { mutableStateOf<PressInteraction.Press?>(null) }
        var pressedKey by remember { mutableIntStateOf(-1) }
        return pointerHoverIcon(PointerIcon.Hand)
            .then(pointerPressTracker)
            .focusRequester(selfFocus)
            .onFocusChanged {
                focused = it.isFocused
                if (!it.isFocused) {
                    activeKeyPress?.let { press -> resolvedInteractionSource.tryEmit(PressInteraction.Cancel(press)) }
                    activeKeyPress = null
                    pressedKey = -1
                }
            }
            .onPreviewKeyEvent { event ->
                if (event.key !in PrismConfirmKeys) return@onPreviewKeyEvent false
                val code = event.nativeKeyEvent.keyCode
                when (event.type) {
                    KeyEventType.KeyDown -> {
                        if (event.nativeKeyEvent.repeatCount == 0) {
                            pressedKey = code
                            activeKeyPress?.let { prev -> resolvedInteractionSource.tryEmit(PressInteraction.Cancel(prev)) }
                            val nextPress = PressInteraction.Press(Offset.Zero)
                            activeKeyPress = nextPress
                            resolvedInteractionSource.tryEmit(nextPress)
                        }
                    }
                    KeyEventType.KeyUp -> {
                        val held = pressedKey == code
                        activeKeyPress?.let { press ->
                            resolvedInteractionSource.tryEmit(
                                if (event.nativeKeyEvent.isCanceled) PressInteraction.Cancel(press) else PressInteraction.Release(press),
                            )
                        }
                        activeKeyPress = null
                        pressedKey = -1
                        if (held && !event.nativeKeyEvent.isCanceled) {
                            click()
                        }
                    }
                    else -> Unit
                }
                true
            }
            .clickable(
                interactionSource = resolvedInteractionSource,
                indication = indication,
                role = role,
            ) {
                val fromPointer = pointerPress.pressed
                pointerPress.pressed = false
                if (focusOnClick && fromPointer && !focused && inputMode.inputMode == InputMode.Keyboard) {
                    runCatching { selfFocus.requestFocus() }
                }
                click()
            }
    }
    val longPressAction by rememberUpdatedState(onLongPress)
    val menuAction by rememberUpdatedState(onMenu)
    val resolvedInteractionSource = interactionSource ?: remember { MutableInteractionSource() }
    var activeKeyPress by remember { mutableStateOf<PressInteraction.Press?>(null) }
    var pressedAt by remember { mutableLongStateOf(0L) }
    var pressedKey by remember { mutableIntStateOf(-1) }
    var nativeLong by remember { mutableStateOf(false) }
    return pointerHoverIcon(PointerIcon.Hand)
        .then(pointerPressTracker)
        .focusRequester(selfFocus)
        .onFocusChanged {
            focused = it.isFocused
            if (!it.isFocused) {
                activeKeyPress?.let { press -> resolvedInteractionSource.tryEmit(PressInteraction.Cancel(press)) }
                activeKeyPress = null
                pressedAt = 0L
                pressedKey = -1
                nativeLong = false
            }
        }
        .onPreviewKeyEvent { event ->
            val isConfirm = event.key in PrismConfirmKeys
            val isMenu = event.key == Key.Menu && menuAction != null
            if (!isConfirm && !isMenu) return@onPreviewKeyEvent false
            val code = event.nativeKeyEvent.keyCode
            if (event.type == KeyEventType.KeyDown) {
                if (event.nativeKeyEvent.repeatCount == 0) {
                    pressedAt = android.os.SystemClock.uptimeMillis(); pressedKey = code; nativeLong = false
                    activeKeyPress?.let { prev -> resolvedInteractionSource.tryEmit(PressInteraction.Cancel(prev)) }
                    val nextPress = PressInteraction.Press(Offset.Zero)
                    activeKeyPress = nextPress
                    resolvedInteractionSource.tryEmit(nextPress)
                }
                if (event.nativeKeyEvent.isLongPress) nativeLong = true
            } else if (event.type == KeyEventType.KeyUp) {
                val held = pressedKey == code && pressedAt > 0L
                val long = nativeLong || android.os.SystemClock.uptimeMillis() - pressedAt >= android.view.ViewConfiguration.getLongPressTimeout()
                activeKeyPress?.let { press ->
                    resolvedInteractionSource.tryEmit(if (event.nativeKeyEvent.isCanceled) PressInteraction.Cancel(press) else PressInteraction.Release(press))
                }
                activeKeyPress = null
                pressedAt = 0L; pressedKey = -1; nativeLong = false
                if (held && !event.nativeKeyEvent.isCanceled) {
                    when {
                        event.key == Key.Menu -> menuAction?.invoke()
                        long && longPressAction != null -> longPressAction?.invoke()
                        else -> click()
                    }
                }
            }
            true
        }
        .combinedClickable(
            interactionSource = resolvedInteractionSource,
            indication = indication,
            role = role,
            onClick = {
                val fromPointer = pointerPress.pressed
                pointerPress.pressed = false
                if (focusOnClick && fromPointer && !focused && inputMode.inputMode == InputMode.Keyboard) {
                    runCatching { selfFocus.requestFocus() }
                }
                click()
            },
            onLongClick = longPressAction?.let { action ->
                {
                    val fromPointer = pointerPress.pressed
                    pointerPress.pressed = false
                    if (focusOnClick && fromPointer && !focused && inputMode.inputMode == InputMode.Keyboard) {
                        runCatching { selfFocus.requestFocus() }
                    }
                    action()
                }
            },
        )
}

/** Wheel scroll for standalone horizontal strips NOT inside a vertical LazyColumn. */
@Composable
fun Modifier.horizontalStripWheelScroll(state: ScrollableState, scope: CoroutineScope): Modifier {
    val stepPx = with(LocalDensity.current) { 64.dp.toPx() }
    return pointerInput(state, scope, stepPx) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type == PointerEventType.Scroll) {
                    val delta = event.changes.firstOrNull()?.scrollDelta ?: Offset.Zero
                    if (abs(delta.x) <= 0.001f && delta.y != 0f) {
                        event.changes.forEach { it.consume() }
                        scope.launch { state.scrollBy(delta.y * stepPx) }
                    }
                }
            }
        }
    }
}

/* The ring is painted after the content, not as a border before it, so it always sits cleanly
   above any filled surface. Focus rings uniformly use `c.focus` (warm off-white on dark, espresso
   on porcelain) while destructive actions pass `c.danger`, keeping `c.accent` reserved for active,
   selected, playing, and favorite states. */
internal const val FOCUS_TRANSITION_MS = 90
internal const val CARD_FOCUS_SCALE = 1.02f
internal val CARD_FOCUS_RING_WIDTH = 2.dp
internal val CARD_ANCHORED_RING_WIDTH = 1.dp
internal const val CARD_ANCHORED_RING_ALPHA = 0.28f
internal const val CARD_HOVER_RING_ALPHA = 0.22f

@Composable
internal fun Modifier.cardFocusScale(
    active: Boolean,
    scale: Float = CARD_FOCUS_SCALE,
): Modifier {
    val motion = LocalAuraMotion.current
    val marqueeSuspended = LocalMarqueeSuspended.current
    val listScrolling = LocalListScrolling.current
    // Pure GPU graphicsLayer scale is lightweight (no shadows, gradients, or offscreen layers),
    // so keep tactile card focus zoom enabled on AuraVisualTier.Lite (e.g. Android 9 TVs) and
    // only suppress when the user disables motion.
    val suppressZoom = !motion
    val zoom by animateFloatAsState(
        targetValue = if (active && !suppressZoom) 1f else 0f,
        animationSpec = tween(if (suppressZoom) 0 else FOCUS_TRANSITION_MS, easing = FastOutSlowInEasing),
        label = "card focus scale",
    )
    return graphicsLayer {
        val effective = if (suppressZoom || marqueeSuspended() || listScrolling()) 0f else zoom
        val s = 1f + (scale - 1f) * effective
        scaleX = s
        scaleY = s
    }
}
internal object PointerHoverGate {
    var active by mutableStateOf(false)
        private set
    var touchActive by mutableStateOf(false)
        private set
    private var lastMousePosition: Offset = Offset.Unspecified

    fun recordKeyDown() {
        if (active) active = false
        if (touchActive) touchActive = false
        lastMousePosition = Offset.Unspecified
    }

    fun recordTouchPress() {
        if (active) active = false
        if (!touchActive) touchActive = true
        lastMousePosition = Offset.Unspecified
    }

    fun recordMouseEnter(position: Offset) {
        lastMousePosition = position
    }

    fun recordMouseMove(position: Offset) {
        val prev = lastMousePosition
        if (prev == Offset.Unspecified) {
            lastMousePosition = position
            return
        }
        val dx = position.x - prev.x
        val dy = position.y - prev.y
        if (dx * dx + dy * dy > 1.5f) {
            lastMousePosition = position
            if (!active) active = true
            if (touchActive) touchActive = false
        }
    }
}

internal fun Modifier.trackPointerHoverGate(): Modifier = this
    .onPreviewKeyEvent { event ->
        if (event.type == KeyEventType.KeyDown) PointerHoverGate.recordKeyDown()
        false
    }
    .pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                when (event.type) {
                    PointerEventType.Enter -> {
                        event.changes.firstOrNull {
                            it.type == PointerType.Mouse || it.type == PointerType.Stylus
                        }?.let { PointerHoverGate.recordMouseEnter(it.position) }
                    }
                    PointerEventType.Move -> {
                        event.changes.firstOrNull {
                            it.type == PointerType.Mouse || it.type == PointerType.Stylus
                        }?.let { PointerHoverGate.recordMouseMove(it.position) }
                    }
                    PointerEventType.Press -> {
                        if (event.changes.any { it.type == PointerType.Touch }) {
                            PointerHoverGate.recordTouchPress()
                        }
                    }
                    else -> Unit
                }
            }
        }
    }

internal val PrismCardShape = RoundedCornerShape(16.dp)

/**
 * Avoids allocating a [MutableInteractionSource], [collectIsHoveredAsState] coroutine, and
 * [Modifier.hoverable] node on every row/card when no mouse/stylus pointer has entered the window
 * (e.g. TV remote, phone touch, car touch/rotary). Activates seamlessly once [PointerHoverGate.active] flips true.
 */
@Composable
internal fun rememberPointerHoverState(): Pair<Boolean, Modifier> {
    if (!PointerHoverGate.active) return false to Modifier
    val interaction = remember { MutableInteractionSource() }
    val rawHovered by interaction.collectIsHoveredAsState()
    val hovered = rawHovered && LocalWindowInfo.current.isWindowFocused
    return hovered to Modifier.hoverable(interaction)
}

@Composable internal fun Modifier.auraFocus(
    shape: RoundedCornerShape = PrismCardShape,
    scale: Float = CARD_FOCUS_SCALE,
    ring: Color? = null,
    outset: Dp = 0.dp,
): Modifier {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val suppressForTouch = PointerHoverGate.touchActive && LocalInputModeManager.current.inputMode == InputMode.Touch
    val ringColor = ring ?: c.focus
    var focused by remember { mutableStateOf(false) }
    val activeFocus = focused && windowFocused && !suppressForTouch
    val anchoredFocus = focused && !windowFocused && !suppressForTouch
    val (hovered, hoverModifier) = rememberPointerHoverState()
    val hasScale = scale != 1f
    val zoomModifier = if (hasScale) {
        val motion = LocalAuraMotion.current
        val marqueeSuspended = LocalMarqueeSuspended.current
        val listScrolling = LocalListScrolling.current
        val suppressZoom = !motion
        if (suppressZoom) {
            Modifier
        } else {
            val lift by animateFloatAsState(if (activeFocus) 1f else 0f, tween(FOCUS_TRANSITION_MS, easing = FastOutSlowInEasing), label = "focus lift")
            Modifier.graphicsLayer {
                val zoom = if (marqueeSuspended() || listScrolling()) 0f else lift
                scaleX = 1f + (scale - 1f) * zoom
                scaleY = scaleX
                translationY = if (scale > 1f) -1.dp.toPx() * zoom else 0f
            }
        }
    } else {
        Modifier
    }
    return this.then(hoverModifier)
        .onFocusChanged { focused = it.isFocused }
        .then(zoomModifier)
        .drawWithContent {
            val outsetPx = outset.toPx()
            val frameTopLeft = Offset(-outsetPx, -outsetPx)
            val frameSize = Size(size.width + outsetPx * 2f, size.height + outsetPx * 2f)
            val radius = CornerRadius(shape.topStart.toPx(size, this) + outsetPx)
            val washAmount = when {
                activeFocus -> 1f
                anchoredFocus -> 0.32f
                hovered -> 0.35f
                else -> 0f
            }
            if (washAmount > 0.005f) {
                drawRoundRect(
                    color = c.focus.copy(alpha = washAmount * if (c.isLight) 0.055f else 0.075f),
                    topLeft = frameTopLeft,
                    size = frameSize,
                    cornerRadius = radius,
                )
            }
            drawContent()
            if (anchoredFocus) {
                val stroke = 1.dp.toPx()
                drawRoundRect(
                    color = ringColor.copy(alpha = .24f),
                    topLeft = Offset(frameTopLeft.x + stroke / 2f, frameTopLeft.y + stroke / 2f),
                    size = Size(frameSize.width - stroke, frameSize.height - stroke),
                    cornerRadius = radius,
                    style = Stroke(stroke),
                )
            } else if (activeFocus) {
                val stroke = 2.dp.toPx()
                if (tier != AuraVisualTier.Lite) {
                    val haloPad = 2.dp.toPx()
                    val haloStroke = 1.5.dp.toPx()
                    drawRoundRect(
                        color = ringColor.copy(alpha = if (c.isLight) 0.09f else 0.11f),
                        topLeft = Offset(frameTopLeft.x - haloPad, frameTopLeft.y - haloPad),
                        size = Size(frameSize.width + haloPad * 2f, frameSize.height + haloPad * 2f),
                        cornerRadius = CornerRadius(radius.x + haloPad),
                        style = Stroke(haloStroke),
                    )
                }
                drawRoundRect(
                    color = ringColor.copy(alpha = if (tier == AuraVisualTier.Lite) 1f else 0.96f),
                    topLeft = Offset(frameTopLeft.x + stroke / 2f, frameTopLeft.y + stroke / 2f),
                    size = Size(frameSize.width - stroke, frameSize.height - stroke),
                    cornerRadius = radius,
                    style = Stroke(stroke),
                )
            }
        }
}

@Composable internal fun Modifier.rowFocus(
    destructive: Boolean = false,
    cornerRadius: Dp = 10.dp,
): Modifier {
    var focused by remember { mutableStateOf(false) }
    return onFocusChanged { focused = it.isFocused }
        .prismRowVisual(focused = focused, destructive = destructive, cornerRadius = cornerRadius)
}

@Composable internal fun Modifier.prismRowVisual(
    focused: Boolean,
    persistentLight: Float = 0f,
    destructive: Boolean = false,
    cornerRadius: Dp = 10.dp,
): Modifier {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    val tier = LocalAuraVisualTier.current
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val suppressForTouch = PointerHoverGate.touchActive && LocalInputModeManager.current.inputMode == InputMode.Touch
    val activeFocus = focused && windowFocused && !suppressForTouch
    val anchoredFocus = focused && !windowFocused && !suppressForTouch
    val marqueeSuspended = LocalMarqueeSuspended.current
    val (hovered, hoverModifier) = rememberPointerHoverState()
    val focusTint = if (destructive) c.danger else c.focus
    val hoverWash = when {
        activeFocus -> 1f
        anchoredFocus -> 0.32f
        hovered -> 0.30f
        else -> 0f
    }
    val animateWash = tier != AuraVisualTier.Lite && motion
    val focusWashEmphasis = if (animateWash) {
        animateFloatAsState(
            hoverWash,
            tween(if (activeFocus) 0 else 80, easing = FastOutSlowInEasing),
            label = "row wash",
        ).value
    } else {
        hoverWash
    }
    val shape = RoundedCornerShape(cornerRadius)
    return this.then(hoverModifier)
        .clip(shape)
        .drawWithContent {
            val focusAmt = if (activeFocus) 1f else 0f
            val focusWashAmt = if (!animateWash || activeFocus || marqueeSuspended()) hoverWash else focusWashEmphasis
            val radius = CornerRadius(cornerRadius.toPx())
            if (persistentLight > 0.005f) {
                val activeTint = if (destructive) c.danger else c.accent
                drawRoundRect(
                    color = activeTint.copy(alpha = (if (c.isLight) 0.09f else 0.11f) * persistentLight),
                    cornerRadius = radius,
                )
            }
            if (focusWashAmt > 0.005f) {
                val washAlpha = if (destructive) 0.10f else if (c.isLight) 0.055f else 0.075f
                drawRoundRect(
                    color = focusTint.copy(alpha = washAlpha * focusWashAmt),
                    cornerRadius = radius,
                )
            }
            drawContent()
            if (anchoredFocus) {
                val anchorStroke = 1.dp.toPx()
                drawRoundRect(
                    color = focusTint.copy(alpha = .24f),
                    topLeft = Offset(anchorStroke / 2f, anchorStroke / 2f),
                    size = Size(size.width - anchorStroke, size.height - anchorStroke),
                    cornerRadius = radius,
                    style = Stroke(anchorStroke),
                )
                return@drawWithContent
            }
            if (focusAmt <= 0.005f) return@drawWithContent
            /* The bar lives inside the row's left padding so focused text never shifts —
               focusable and read-only rows in one card must stay aligned. */
            val barW = 2.5.dp.toPx()
            val barH = 18.dp.toPx().coerceAtMost(size.height * .72f)
            drawRoundRect(
                color = focusTint.copy(alpha = focusAmt),
                topLeft = Offset(3.dp.toPx(), (size.height - barH) / 2f),
                size = Size(barW, barH),
                cornerRadius = CornerRadius(barW / 2f),
            )
            val stroke = 2.dp.toPx()
            drawRoundRect(
                color = focusTint.copy(alpha = (if (tier == AuraVisualTier.Lite) 0.96f else 0.94f) * focusAmt),
                topLeft = Offset(stroke / 2f, stroke / 2f),
                size = Size(size.width - stroke, size.height - stroke),
                cornerRadius = radius,
                style = Stroke(stroke),
            )
        }
}

/**
 * Guarantees unique Compose LazyList item keys while keeping unique items' keys unchanged.
 * Prevents IllegalArgumentException crashes when third-party plugins or migrated lists contain duplicate ids.
 */
internal fun <T> uniqueComposeKeys(items: List<T>, baseKey: (T) -> String): List<String> {
    val seen = HashMap<String, Int>(items.size)
    return items.map { item ->
        val base = baseKey(item)
        val count = seen[base] ?: 0
        seen[base] = count + 1
        if (count == 0) base else "$base#$count"
    }
}
