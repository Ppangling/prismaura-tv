package tv.prism.ui.widgets

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.shouldSuppressAutoFocus

/** Shared selection surface: centered rounded modal card on wide screens, bottom sheet on narrow portrait; focus starts on the current option; Back dismisses without choosing. */
@Suppress("UNUSED_PARAMETER")
@Composable
internal fun <T> ChoicePopup(
    options: List<T>,
    selectedIndex: Int,
    label: (T) -> String,
    onDismiss: () -> Unit,
    onSelect: (T) -> Unit,
    description: ((T) -> String)? = null,
    checked: ((T) -> Boolean)? = null,
    icon: @Composable (T) -> Unit,
    /* Retained for call-site compatibility; Room 06.3 presents vertical choices as a clean centered card (or bottom sheet on narrow portrait). */
    anchor: Rect = Rect.Zero,
    showMissingSelectionHint: Boolean = true,
    title: String = "",
    labelMaxLines: Int = 1,
) {
    val c = LocalPrismColors.current
    val currentDismiss by rememberUpdatedState(onDismiss)
    PrismDialog(onDismissRequest = onDismiss, applyEdgeInsets = false) {
        ApplyPrismDialogWindow(dimAmount = 0f, blurRadius = 10, allowBlur = true)
        val reveal by rememberPrismDialogReveal()
        val profile = LocalDeviceProfile.current
        val viewport = LocalPrismViewport.current
        val layout = resolveDrawerLayout(viewport)
        val isBottomSheet = layout.isBottomSheet
        val scrimColor = if (c.isLight) Color(0x5214100E) else Color(0x80050505)
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = reveal.coerceIn(0f, 1f) }
                    .background(scrimColor)
                    .pointerInput(Unit) { detectTapGestures { currentDismiss() } },
            )
            BoxWithConstraints(
                Modifier
                    .fillMaxSize()
                    .then(
                        if (isBottomSheet) {
                            Modifier.prismSafeDrawingPadding(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                        } else {
                            Modifier.prismSafeDrawingPadding()
                        },
                    ),
            ) {
                // Keep requesters on their rows. An external selection updates the checkmark,
                // without detaching the focused node or interrupting the user's browsing.
                val rowFocus = remember(options.size) { List(options.size) { FocusRequester() } }
                val emptyFocus = remember { FocusRequester() }
                val targetIndex = selectedIndex.takeIf { it in options.indices } ?: 0
                /* Which row actually owns the remote, not which one we asked for: the dialog
                   can report its window before its rows accept focus, and that first request is
                   sometimes dropped. Keep asking until the selected row really holds it. */
                var focusedIndex by remember { mutableIntStateOf(-1) }
                var emptyFocused by remember { mutableStateOf(false) }
                var userMoved by remember { mutableStateOf(false) }
                var initialTargetSettled by remember(options.size, targetIndex) {
                    mutableStateOf(options.isEmpty() || targetIndex == 0)
                }
                val windowFocused = LocalWindowInfo.current.isWindowFocused
                /* A fresh window starts in touch mode on this TV image: the first OK only
                   switches input mode and is swallowed, so put the window in keyboard mode. */
                val view = androidx.compose.ui.platform.LocalView.current
                val inputMode = LocalInputModeManager.current
                LaunchedEffect(Unit) {
                    inputMode.requestKeyboardModeIfRemote(profile, view.isInTouchMode)
                    withFrameNanos {}
                    inputMode.requestKeyboardModeIfRemote(profile, view.isInTouchMode)
                }
                LaunchedEffect(rowFocus, options.size, targetIndex, windowFocused) {
                    if (!windowFocused) return@LaunchedEffect
                    if (options.isEmpty()) {
                        focusedIndex = -1
                        userMoved = false
                        initialTargetSettled = true
                        repeat(30) {
                            inputMode.requestKeyboardModeIfRemote(profile, view.isInTouchMode)
                            if (shouldSuppressAutoFocus(profile, inputMode, view.isInTouchMode)) return@LaunchedEffect
                            if (userMoved || emptyFocused) return@LaunchedEffect
                            if (runCatching { emptyFocus.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
                            withFrameNanos {}
                        }
                        return@LaunchedEffect
                    }
                    emptyFocused = false
                    if (focusedIndex !in options.indices) userMoved = false
                    try {
                        repeat(30) {
                            inputMode.requestKeyboardModeIfRemote(profile, view.isInTouchMode)
                            if (shouldSuppressAutoFocus(profile, inputMode, view.isInTouchMode)) return@LaunchedEffect
                            if (userMoved || focusedIndex == targetIndex) {
                                initialTargetSettled = true
                                return@LaunchedEffect
                            }
                            if (runCatching { (rowFocus.getOrNull(targetIndex) ?: emptyFocus).requestFocus() }.getOrDefault(false)) {
                                if (focusedIndex == targetIndex) {
                                    initialTargetSettled = true
                                    return@LaunchedEffect
                                }
                            }
                            withFrameNanos {}
                        }
                    } finally {
                        initialTargetSettled = true
                    }
                }
                val availableWidth = (maxWidth - 32.dp).coerceAtLeast(180.dp)
                val availableHeight = (maxHeight - 36.dp).coerceAtLeast(112.dp)
                val cardWidth = minOf(if (description != null) 416.dp else 368.dp, availableWidth)
                val cardMaxHeight = if (isBottomSheet) {
                    (maxHeight * 0.78f).coerceAtLeast(minOf(140.dp, maxHeight))
                } else {
                    minOf(availableHeight, 480.dp)
                }
                val shape = if (isBottomSheet) {
                    RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)
                } else {
                    RoundedCornerShape(16.dp)
                }
                val revealSpec = rememberEdgeBringIntoViewSpec()
                val scrollState = rememberScrollState()
                val boxAlign = if (isBottomSheet) Alignment.BottomCenter else Alignment.Center
                val panelModifier = if (isBottomSheet) {
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = cardMaxHeight)
                        .drawerMotion(reveal, isBottomSheet = true)
                } else {
                    Modifier
                        .width(cardWidth)
                        .heightIn(max = cardMaxHeight)
                        .prismDialogMotion(reveal)
                }
                Box(Modifier.align(boxAlign)) {
                    @OptIn(ExperimentalFoundationApi::class)
                    CompositionLocalProvider(
                        LocalBringIntoViewSpec provides revealSpec,
                        LocalFocusRevealInScroll provides true,
                    ) {
                        Column(
                            panelModifier
                                .onPreviewKeyEvent { event ->
                                    /* Once the user starts walking the list, stop steering the cursor. */
                                    if (event.type == KeyEventType.KeyDown &&
                                        event.key in setOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight)
                                    ) {
                                        userMoved = true
                                        initialTargetSettled = true
                                    }
                                    false
                                }
                                .focusProperties {
                                    onEnter = {
                                        if (!userMoved && options.isNotEmpty()) {
                                            runCatching { (rowFocus.getOrNull(targetIndex) ?: emptyFocus).requestFocus() }
                                        }
                                    }
                                }
                                .focusGroup()
                                .drawerSurface(shape, c)
                                .then(
                                    if (isBottomSheet) {
                                        Modifier.prismBottomSheetInset()
                                    } else {
                                        Modifier
                                    },
                                )
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (title.isNotBlank()) {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = title,
                                        color = c.foreground,
                                        fontSize = if (layout.compact) 17.sp else 18.5.sp,
                                        lineHeight = if (layout.compact) 22.sp else 24.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    DrawerCloseButton(
                                        onClick = { currentDismiss() },
                                        contentDescription = "关闭选择",
                                        modifier = Modifier.focusProperties { canFocus = false },
                                    )
                                }
                            }
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .weight(1f, fill = false)
                                    .viewportScrollFade(scrollState, topFade = 12.dp, bottomFade = 12.dp)
                                    .verticalScroll(scrollState)
                                    .padding(horizontal = 4.dp, vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                            if (showMissingSelectionHint && checked == null && options.isNotEmpty() && selectedIndex !in options.indices) {
                                Text(
                                    "当前值不可用，请重新选择",
                                    color = c.muted,
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp,
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                            if (options.isEmpty()) {
                                SettingsButton(
                                    "暂无可选项 · 返回",
                                    onDismiss,
                                    Modifier
                                        .fillMaxWidth()
                                        .focusRequester(emptyFocus)
                                        .onFocusChanged { emptyFocused = it.isFocused },
                                )
                            }
                            val rowShape = RoundedCornerShape(10.dp)
                            val multiSelect = checked != null
                            options.forEachIndexed { index, option ->
                                val chosen = checked?.invoke(option) ?: (index == selectedIndex)
                                var confirmKeyDown by remember { mutableIntStateOf(-1) }
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 46.dp)
                                        .keepFocusVisible()
                                        .focusRequester(rowFocus[index])
                                        .onFocusChanged {
                                            if (it.isFocused) {
                                                focusedIndex = index
                                                if (index == targetIndex) initialTargetSettled = true
                                            } else {
                                                confirmKeyDown = -1
                                            }
                                        }
                                        .onPreviewKeyEvent { event ->
                                            if (event.key !in PrismConfirmKeys) return@onPreviewKeyEvent false
                                            val code = event.nativeKeyEvent.keyCode
                                            if (event.type == KeyEventType.KeyDown) {
                                                if (event.nativeKeyEvent.repeatCount == 0) {
                                                    confirmKeyDown = code
                                                }
                                                true
                                            } else if (event.type == KeyEventType.KeyUp) {
                                                val held = confirmKeyDown == code
                                                confirmKeyDown = -1
                                                if (held && !event.nativeKeyEvent.isCanceled) {
                                                    onSelect(option)
                                                }
                                                true
                                            } else {
                                                false
                                            }
                                        }
                                        .auraFocus(
                                            shape = rowShape,
                                            scale = 1f,
                                            ring = if (initialTargetSettled || index == targetIndex) c.focus else Color.Transparent,
                                        )
                                        .drawerOptionVisual(
                                            focused = false,
                                            selected = chosen,
                                            cornerRadius = 10.dp,
                                        )
                                        .clip(rowShape)
                                        .then(
                                            if (!multiSelect) {
                                                Modifier.selectable(chosen, role = Role.RadioButton, onClick = { onSelect(option) })
                                            } else {
                                                Modifier.toggleable(chosen, role = Role.Checkbox) { onSelect(option) }
                                            },
                                        )
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    icon(option)
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            text = label(option),
                                            color = if (chosen) c.accent else c.foreground,
                                            fontSize = 14.5.sp,
                                            fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Medium,
                                            lineHeight = 19.sp,
                                            maxLines = labelMaxLines,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        description?.let {
                                            Text(
                                                text = it(option),
                                                color = c.muted,
                                                fontSize = 12.sp,
                                                lineHeight = 16.sp,
                                            )
                                        }
                                    }
                                    if (multiSelect) {
                                        val checkBoxShape = RoundedCornerShape(5.dp)
                                        Box(
                                            Modifier
                                                .size(18.dp)
                                                .clip(checkBoxShape)
                                                .background(if (chosen) c.accent else c.foreground.copy(alpha = 0.06f))
                                                .border(
                                                    1.dp,
                                                    if (chosen) c.accent else c.muted.copy(alpha = 0.45f),
                                                    checkBoxShape,
                                                ),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            if (chosen) Glyph("check", Modifier.size(11.dp), c.onAccent)
                                        }
                                    } else if (chosen) {
                                        Glyph("check", Modifier.size(15.dp), c.accent)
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
}
