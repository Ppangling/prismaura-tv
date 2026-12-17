package tv.prism.ui.widgets

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tv.prism.library.Song
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.requestKeyboardModeIfRemote

internal enum class PrismMenuSection(val title: String) {
    COMMON("常用"), RELATED("相关"), MANAGEMENT("管理"),
}

internal data class PrismMenuAction(
    val label: String, val icon: String, val active: Boolean = false,
    val description: String = "", val navigates: Boolean = false,
    val destructive: Boolean = false, val enabled: Boolean = true,
    val keepOpen: Boolean = false,
    val section: PrismMenuSection = if (destructive) PrismMenuSection.MANAGEMENT else PrismMenuSection.COMMON,
    val run: () -> Unit,
)

@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
internal fun PrismActionMenu(
    title: String, subtitle: String = "", song: Song? = null,
    actions: List<PrismMenuAction>, onDismiss: () -> Unit, notice: String = "",
    replacement: (@Composable () -> Unit)? = null,
    onBackFromReplacement: (() -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    val reveal = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var closing by remember { mutableStateOf(false) }
    val closeFocus = remember { FocusRequester() }
    val orderedActions = remember(actions) { actions.sortedBy { it.section.ordinal } }
    val rowFocus = remember(orderedActions.size) { List(orderedActions.size) { FocusRequester() } }
    val enabledRows = orderedActions.indices.filter { orderedActions[it].enabled }
    val first = enabledRows.firstOrNull { !orderedActions[it].destructive }
    val showSections = orderedActions.map { it.section }.distinct().size > 1
    var focusedRow by remember { mutableIntStateOf(-1) }
    var previousCount by remember { mutableIntStateOf(orderedActions.size) }
    val scroll = rememberScrollState()
    var visibleNotice by remember { mutableStateOf("") }
    LaunchedEffect(notice) {
        visibleNotice = notice
        if (notice.isNotBlank()) { delay(2200); visibleNotice = "" }
    }
    var hadReplacement by remember { mutableStateOf(false) }
    val dismiss: ((() -> Unit)?) -> Unit = { action ->
        if (!closing) {
            closing = true
            scope.launch {
                reveal.animateTo(0f, tween(if (motion) 140 else 0))
                if (action == null) onDismiss() else action()
            }
        }
    }
    fun back() {
        if (replacement != null && onBackFromReplacement != null) onBackFromReplacement()
        else dismiss(null)
    }
    // Wrap local function in a lambda so FunctionReference.equals does not drop updated captures.
    val currentBack by rememberUpdatedState<() -> Unit> { back() }
    PrismDialog(onDismissRequest = { currentBack() }, applyEdgeInsets = false) {
        ApplyPrismDialogWindow(dimAmount = 0f, blurRadius = 6, allowBlur = false)
        val tier = LocalAuraVisualTier.current
        val deviceProfile = LocalDeviceProfile.current
        val viewport = LocalPrismViewport.current
        val layout = resolveDrawerLayout(viewport)
        val isPopover = !layout.isBottomSheet && replacement == null
        val view = LocalView.current
        val windowFocused = LocalWindowInfo.current.isWindowFocused
        val inputMode = LocalInputModeManager.current
        var didInitialFocus by remember { mutableStateOf(false) }
        var menuHasFocus by remember { mutableStateOf(false) }
        val hasReplacement by rememberUpdatedState(replacement != null)
        LaunchedEffect(replacement != null) {
            if (replacement != null) hadReplacement = true
            else if (hadReplacement) {
                hadReplacement = false
                inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                if (view.isInTouchMode || (deviceProfile.touchFirst && inputMode.inputMode == InputMode.Touch)) return@LaunchedEffect
                val target = focusedRow.takeIf { it in orderedActions.indices }?.let { rowFocus[it] }
                    ?: first?.let { rowFocus.getOrNull(it) }
                    ?: closeFocus
                if (!runCatching { target.requestFocus() }.getOrDefault(false)) {
                    withFrameNanos { }
                    if (!target.requestAfterScroll { }) closeFocus.requestAfterScroll { }
                }
            }
        }
        LaunchedEffect(orderedActions.size, rowFocus) {
            val changed = previousCount != orderedActions.size
            previousCount = orderedActions.size
            if (!hasReplacement && !closing && changed && focusedRow >= 0) {
                repeat(2) { withFrameNanos { } }
                if (!hasReplacement && !closing && !view.isInTouchMode && !(deviceProfile.touchFirst && inputMode.inputMode == InputMode.Touch)) {
                    if (!menuHasFocus || focusedRow !in orderedActions.indices) {
                        runCatching { (first?.let { rowFocus.getOrNull(it) } ?: closeFocus).requestFocus() }
                    }
                }
            }
        }
        LaunchedEffect(windowFocused) {
            if (windowFocused && !closing && !hasReplacement) {
                inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                if (view.isInTouchMode || (deviceProfile.touchFirst && inputMode.inputMode == InputMode.Touch)) return@LaunchedEffect
                val target = when {
                    !didInitialFocus -> first?.let { rowFocus.getOrNull(it) } ?: closeFocus
                    focusedRow in orderedActions.indices -> rowFocus[focusedRow]
                    menuHasFocus -> return@LaunchedEffect
                    else -> first?.let { rowFocus.getOrNull(it) } ?: closeFocus
                }
                val wasInitial = !didInitialFocus
                didInitialFocus = true
                if (runCatching { target.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
                withFrameNanos { }
                if (closing || hasReplacement || view.isInTouchMode || (deviceProfile.touchFirst && inputMode.inputMode == InputMode.Touch)) return@LaunchedEffect
                when {
                    focusedRow in orderedActions.indices -> rowFocus[focusedRow].requestAfterScroll { }
                    wasInitial || !menuHasFocus -> runCatching { (first?.let { rowFocus.getOrNull(it) } ?: closeFocus).requestFocus() }
                }
            }
        }
        LaunchedEffect(Unit) {
            launch {
                reveal.animateTo(1f, tween(if (motion && tier != AuraVisualTier.Lite) 190 else 0, easing = FastOutSlowInEasing))
            }
            if (closing || hasReplacement) return@LaunchedEffect
            inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
            val touchMode = view.isInTouchMode || (deviceProfile.touchFirst && inputMode.inputMode == InputMode.Touch)
            if (!touchMode && !didInitialFocus) {
                val initialTarget = first?.let { rowFocus.getOrNull(it) } ?: closeFocus
                if (runCatching { initialTarget.requestFocus() }.getOrDefault(false)) {
                    didInitialFocus = true
                    return@LaunchedEffect
                }
            }
            repeat(2) { withFrameNanos {} }
            if (closing || hasReplacement) return@LaunchedEffect
            if (!view.isInTouchMode && !(deviceProfile.touchFirst && inputMode.inputMode == InputMode.Touch)) {
                if (!didInitialFocus || (!menuHasFocus && focusedRow !in orderedActions.indices)) {
                    didInitialFocus = true
                    runCatching { (first?.let { rowFocus.getOrNull(it) } ?: closeFocus).requestFocus() }
                }
            }
        }
        var menuKeyDown by remember { mutableIntStateOf(-1) }
        LaunchedEffect(closing) {
            if (closing) menuKeyDown = -1
        }
        Box(Modifier.fillMaxSize().onPreviewKeyEvent {
            if (it.key == Key.Menu) {
                val code = it.nativeKeyEvent.keyCode
                if (it.type == KeyEventType.KeyDown) {
                    if (it.nativeKeyEvent.repeatCount == 0) menuKeyDown = code
                } else if (it.type == KeyEventType.KeyUp) {
                    val held = menuKeyDown == code
                    menuKeyDown = -1
                    if (held && !it.nativeKeyEvent.isCanceled) back()
                }
                true
            } else false
        }) {
            DrawerScrim(
                reveal = reveal.value,
                isBottomSheet = layout.isBottomSheet,
                onDismiss = { currentBack() },
                lightweight = isPopover,
            )
            BoxWithConstraints(
                Modifier
                    .fillMaxSize()
                    .then(
                        if (layout.isBottomSheet) {
                            Modifier.prismSafeDrawingPadding(
                                sides = WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
                                includeIme = replacement != null,
                            )
                        } else {
                            Modifier.prismSafeDrawingPadding(includeIme = replacement != null)
                        },
                    ),
                contentAlignment = if (isPopover) Alignment.TopEnd else layout.alignment,
            ) {
                if (replacement != null) {
                    replacement()
                } else {
                    val hasDescriptions = remember(orderedActions) { orderedActions.any { it.description.isNotBlank() } }
                    val targetWidth = if (hasDescriptions) 338.dp else 322.dp
                    val popTopMargin = if (layout.compact) 12.dp else 26.dp
                    val popEndMargin = if (layout.compact) 12.dp else 28.dp
                    val popBottomMargin = if (layout.compact) 12.dp else 24.dp
                    val cardMaxHeight = if (layout.isBottomSheet) {
                        (maxHeight * 0.88f).coerceAtLeast(minOf(180.dp, maxHeight))
                    } else {
                        (maxHeight - popTopMargin - popBottomMargin)
                            .coerceAtLeast(minOf(120.dp, (maxHeight - 16.dp).coerceAtLeast(0.dp)))
                    }
                    val cardShape = if (layout.isBottomSheet) {
                        RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)
                    } else {
                        RoundedCornerShape(16.dp)
                    }
                    val cardModifier = if (layout.isBottomSheet) {
                        Modifier.fillMaxWidth().heightIn(max = cardMaxHeight)
                    } else {
                        Modifier
                            .padding(top = popTopMargin, end = popEndMargin, start = popEndMargin, bottom = popBottomMargin)
                            .widthIn(max = targetWidth)
                            .fillMaxWidth()
                            .heightIn(max = cardMaxHeight)
                    }
                    val motionModifier = if (layout.isBottomSheet) {
                        Modifier.drawerMotion(reveal.value, isBottomSheet = true)
                    } else {
                        Modifier.graphicsLayer {
                            val p = reveal.value.coerceIn(0f, 1f)
                            alpha = p
                            translationY = (-10).dp.toPx() * (1f - p)
                            val s = 0.965f + 0.035f * p
                            scaleX = s
                            scaleY = s
                        }
                    }
                    Column(
                        cardModifier
                            .onFocusChanged { menuHasFocus = it.hasFocus }
                            .then(motionModifier)
                            .drawerSurface(cardShape, c, tier)
                            .border(
                                width = 1.dp,
                                color = c.foreground.copy(alpha = if (c.isLight) 0.10f else 0.08f),
                                shape = cardShape,
                            )
                            .then(
                                if (layout.isBottomSheet) {
                                    Modifier.prismBottomSheetInset()
                                } else {
                                    Modifier
                                },
                            )
                            .padding(
                                horizontal = if (layout.isBottomSheet) 16.dp else 16.dp,
                                vertical = if (layout.isBottomSheet) 14.dp else 14.dp,
                            ),
                        verticalArrangement = Arrangement.spacedBy(if (layout.compact) 8.dp else 10.dp),
                    ) {
                        DrawerHeader(
                            title = title,
                            subtitle = subtitle,
                            onClose = { dismiss(null) },
                            compact = true,
                            closeContentDescription = "关闭菜单",
                            closeFocusRequester = closeFocus,
                            closeModifier = Modifier.focusProperties {
                                up = FocusRequester.Cancel
                                down = enabledRows.firstOrNull()?.let { rowFocus[it] } ?: FocusRequester.Cancel
                                left = FocusRequester.Cancel
                                right = FocusRequester.Cancel
                            },
                            onCloseFocusedChanged = { if (it) focusedRow = -1 },
                            leading = if (song != null) {
                                {
                                    val artShape = RoundedCornerShape(7.dp)
                                    CoverArt(
                                        song = song,
                                        modifier = Modifier
                                            .size(36.dp)
                                            .border(0.5.dp, c.foreground.copy(alpha = 0.10f), artShape),
                                        radius = 7.dp,
                                        sampleSize = 128,
                                    )
                                }
                            } else {
                                null
                            },
                        )
                        val revealSpec = rememberEdgeBringIntoViewSpec(
                            topMargin = if (showSections) 36.dp else 12.dp,
                            bottomMargin = 12.dp,
                        )
                        Box(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                            @OptIn(ExperimentalFoundationApi::class)
                            CompositionLocalProvider(
                                LocalBringIntoViewSpec provides revealSpec,
                                LocalFocusRevealInScroll provides true,
                            ) {
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .viewportScrollFade(scroll, topFade = 14.dp, bottomFade = 14.dp)
                                        .verticalScroll(scroll)
                                        .padding(horizontal = 4.dp, vertical = 4.dp),
                                    verticalArrangement = Arrangement.spacedBy(if (layout.compact) 6.dp else 7.dp),
                                ) {
                                    orderedActions.forEachIndexed { index, action ->
                                        val prevEnabled = enabledRows.lastOrNull { it < index }
                                        val nextEnabled = enabledRows.firstOrNull { it > index }
                                        if (showSections && (index == 0 || action.section != orderedActions[index - 1].section)) {
                                            DrawerSectionLabel(
                                                title = action.section.title,
                                                showTopDivider = index > 0,
                                            )
                                        }
                                        ActionMenuRow(
                                            action = action,
                                            compact = layout.compact,
                                            onClick = {
                                                focusedRow = index
                                                if (action.keepOpen) action.run() else dismiss(action.run)
                                            },
                                            modifier = Modifier
                                                .focusRequester(rowFocus[index])
                                                .onFocusChanged { if (it.isFocused) focusedRow = index }
                                                .focusProperties {
                                                    canFocus = action.enabled || focusedRow == index
                                                    up = prevEnabled?.let { rowFocus[it] } ?: closeFocus
                                                    down = nextEnabled?.let { rowFocus[it] } ?: FocusRequester.Cancel
                                                    left = FocusRequester.Cancel
                                                    right = FocusRequester.Cancel
                                                },
                                        )
                                    }
                                }
                            }
                        }
                        if (visibleNotice.isNotBlank()) {
                            DrawerInlineNotice(notice = visibleNotice)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ActionMenuRow(
    action: PrismMenuAction,
    compact: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    val tier = LocalAuraVisualTier.current
    val press = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    var focused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(focused)
    val rowShape = RoundedCornerShape(10.dp)
    val ink = if (action.destructive) c.danger else c.foreground
    val focusRingColor = if (action.destructive) c.danger else c.focus
    val iconColor = when {
        action.destructive -> c.danger
        action.active -> c.accent
        visualFocused -> c.foreground
        else -> c.foreground.copy(alpha = 0.82f)
    }
    val resolvedIcon = if (action.icon == "play") "playOutline" else action.icon
    val heartMotion = rememberFavoriteHeartMotion(resolvedIcon, motion = motion)
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = if (compact) 44.dp else 48.dp)
            .keepFocusVisible()
            .onFocusChanged { focused = it.isFocused }
            .semantics {
                if (!action.enabled) disabled()
                if (action.active) selected = true
            }
            .auraFocus(shape = rowShape, scale = 1f, ring = focusRingColor)
            .drawerOptionVisual(
                focused = false,
                selected = action.active,
                destructive = action.destructive,
                enabled = action.enabled,
                cornerRadius = 10.dp,
            )
            .clip(rowShape)
            .tvClickable(
                onClick = {
                    if (!action.enabled) return@tvClickable
                    heartMotion?.onUserToggle()
                    if (motion && tier != AuraVisualTier.Lite) {
                        scope.launch {
                            press.snapTo(.975f)
                            press.animateTo(1f, tween(160))
                        }
                    }
                    onClick()
                },
                role = Role.Button,
            )
            .graphicsLayer {
                alpha = if (action.enabled) 1f else .42f
                scaleX = press.value
                scaleY = press.value
            }
            .padding(horizontal = 13.dp, vertical = if (compact) 9.dp else 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Box(
            Modifier
                .size(20.dp)
                .favoriteHeartBurst(heartMotion, accentColor = c.accent, radiusScale = 1.25f),
            contentAlignment = Alignment.Center,
        ) {
            Glyph(
                resolvedIcon,
                Modifier
                    .size(18.dp)
                    .favoriteHeartScale(heartMotion),
                iconColor,
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = action.label,
                color = ink,
                fontSize = 15.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (action.description.isNotBlank()) {
                Text(
                    text = action.description,
                    color = c.muted,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (action.navigates) {
            Glyph("chevR", Modifier.size(12.dp), c.muted.copy(alpha = 0.78f))
        } else if (action.active) {
            Glyph("check", Modifier.size(15.dp), c.accent)
        }
    }
}
