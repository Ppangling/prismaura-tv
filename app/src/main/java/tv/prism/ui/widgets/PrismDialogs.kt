package tv.prism.ui.widgets

import android.os.SystemClock
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import tv.prism.PartyRequestNotice
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.shouldSuppressAutoFocus

/** Bottom scroll clearance dynamically raised when the floating MiniPlayer is visible. */
internal val LocalMiniPlayerClearance = compositionLocalOf { 18.dp }

/** Horizontal inset shared by the page shell and playback controls. */
val PrismPagePadding = 32.dp

@Composable internal fun PrismNav(
    label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier,
    focused: Boolean, previewed: Boolean = selected, showIndicator: Boolean = true,
    compact: Boolean = false,
) {
    val c = LocalPrismColors.current
    val idle = c.muted
    val interaction = remember { MutableInteractionSource() }
    val rawHovered by interaction.collectIsHoveredAsState()
    val hovered = rememberVisualHoverActive(rawHovered)
    val visualFocused = rememberVisualFocusActive(focused)
    val textSize = if (compact) 14.5.sp else 16.sp
    Column(modifier.widthIn(min = if (compact) 48.dp else 64.dp)
        .keepFocusVisible()
        .hoverable(interaction)
        .auraFocus(RoundedCornerShape(50), 1f)
        .clip(RoundedCornerShape(50))
        .tvClickable(onClick = onClick, role = Role.Button, focusOnClick = false)
        .semantics { this.selected = selected }
        .padding(horizontal = if (compact) 11.dp else 18.dp, vertical = if (compact) 7.dp else 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        val innerModifier = if (showIndicator) Modifier.width(IntrinsicSize.Max) else Modifier
        Column(innerModifier, horizontalAlignment = Alignment.CenterHorizontally) {
            Box(contentAlignment = Alignment.Center) {
                Text(label, fontSize = textSize, fontWeight = FontWeight.Medium, maxLines = 1, modifier = Modifier.alpha(0f).clearAndSetSemantics { })
                Text(label, color = if (selected || visualFocused || hovered) c.foreground else idle, fontSize = textSize, fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal, maxLines = 1)
            }
            Spacer(Modifier.height(if (compact) 4.dp else 5.dp))
            if (showIndicator) {
                Box(Modifier.fillMaxWidth().height(2.dp).background(if (previewed) c.accent else Color.Transparent, CircleShape))
            } else {
                Spacer(Modifier.height(2.dp))
            }
        }
    }
}

@Composable internal fun AuraOrbit(modifier: Modifier = Modifier, active: Boolean = true) {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    val tier = LocalAuraVisualTier.current
    val orbiting = active && motion && tier != AuraVisualTier.Lite
    val frameTime = rememberAuraFrameTimeMs(active = orbiting, targetFps = decorativeMotionFps(tier))
    val orbitState = remember {
        object {
            var lastMs = 0L
            var angle = 0f
        }
    }
    Box(modifier) {
        Spacer(Modifier.fillMaxSize().drawWithCache {
            val r = size.minDimension * .49f
            val mid = Offset(size.width * .5f, size.height * .5f)
            val halo = Brush.radialGradient(
                listOf(Color.Transparent, c.glow.copy(alpha = .18f), Color.Transparent),
                center = mid,
                radius = r,
            )
            onDrawBehind { drawCircle(halo, radius = r) }
        })
        Spacer(Modifier.fillMaxSize().graphicsLayer {
            if (orbiting) {
                val now = frameTime.value
                if (orbitState.lastMs != 0L) {
                    val dtSec = ((now - orbitState.lastMs) / 1_000f).coerceIn(0f, 0.25f)
                    orbitState.angle = (orbitState.angle + dtSec * 4f) % 360f
                }
                orbitState.lastMs = now
            } else {
                orbitState.lastMs = 0L
            }
            rotationZ = orbitState.angle
        }.drawWithCache {
            val r = size.minDimension * .49f
            val mid = Offset(size.width * .5f, size.height * .5f)
            val light = Brush.sweepGradient(
                listOf(c.accent.copy(alpha = .02f), c.accent.copy(alpha = .65f), c.glow.copy(alpha = .12f), Color.Transparent, c.accent.copy(alpha = .02f)),
                mid,
            )
            val mainStroke = Stroke(1.dp.toPx())
            val outerStroke = Stroke(.5.dp.toPx())
            val outerColor = c.accent.copy(alpha = .08f)
            onDrawBehind {
                drawCircle(light, radius = r * .87f, style = mainStroke)
                drawCircle(outerColor, radius = r * .96f, style = outerStroke)
            }
        })
    }
}

@Composable
internal fun rememberSkeletonPulse(active: Boolean): State<Float> {
    val tier = LocalAuraVisualTier.current
    val motion = LocalAuraMotion.current
    val marqueeSuspended = LocalMarqueeSuspended.current
    if (!active || !motion || tier == AuraVisualTier.Lite) {
        return remember { mutableFloatStateOf(.075f) }
    }
    val transition = rememberInfiniteTransition(label = "skeleton breath")
    val animated = transition.animateFloat(
        initialValue = .055f,
        targetValue = .115f,
        animationSpec = infiniteRepeatable(
            tween(2200, easing = FastOutSlowInEasing),
            RepeatMode.Reverse,
        ),
        label = "skeleton alpha",
    )
    return remember(animated, marqueeSuspended) {
        derivedStateOf { if (marqueeSuspended()) .075f else animated.value }
    }
}

@Composable
internal fun PartyRequestOverlay(
    notice: () -> PartyRequestNotice?,
    hidden: () -> Boolean,
    endPadding: Dp = 32.dp,
    bottomPadding: Dp = 92.dp,
) {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    val current = notice()
    var shown by remember { mutableStateOf<PartyRequestNotice?>(null) }
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(current?.token) {
        if (current == null) {
            visible = false
            return@LaunchedEffect
        }
        shown = current
        visible = true
        delay(4500)
        visible = false
    }
    val item = shown
    Box(Modifier.fillMaxSize()) {
        androidx.compose.animation.AnimatedVisibility(
            visible = visible && item != null && !hidden(),
            enter = androidx.compose.animation.fadeIn(tween(if (motion) 220 else 0)),
            exit = androidx.compose.animation.fadeOut(tween(if (motion) 320 else 0)),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .prismSafeDrawingPadding(WindowInsetsSides.End + WindowInsetsSides.Bottom)
                .padding(end = endPadding, bottom = bottomPadding),
        ) {
            if (item != null) {
                val waitSuffix = when (val ahead = item.songsAhead) {
                    null -> ""
                    0 -> if (item.next) "" else " · 下一首播放"
                    else -> " · 前面还有 $ahead 首"
                }
                val badge = when {
                    item.guest.isNotBlank() && item.next -> "${item.guest} 插播下一首"
                    item.guest.isNotBlank() -> "${item.guest} 点歌$waitSuffix"
                    item.next -> "插播下一首"
                    else -> "新点歌$waitSuffix"
                }
                val meta = item.artist.takeIf { it.isNotBlank() && it != "未知歌手" }.orEmpty()
                Row(
                    Modifier.widthIn(min = 200.dp, max = 420.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.panel.copy(alpha = .94f))
                        .border(1.dp, c.accent.copy(alpha = .38f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 16.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(11.dp),
                ) {
                    Box(
                        Modifier.size(30.dp).clip(CircleShape).background(c.accent.copy(alpha = .14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Glyph("party", Modifier.size(16.dp), c.accent)
                    }
                    Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(badge, color = c.accent, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            if (meta.isNotEmpty()) "${item.title} · $meta" else item.title,
                            color = c.foreground,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun BoxScope.StatusOverlay(
    status: () -> String,
    keepVisible: () -> Boolean,
    token: () -> Int = { 0 },
    suppressed: () -> Boolean = { false },
    endPadding: Dp = 32.dp,
    bottomPadding: Dp = 26.dp,
) {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    val notice = status().takeUnless {
        it.startsWith("正在播放") || it.startsWith("正在解析") ||
            it.startsWith("已暂停") || it.startsWith("上次听到") || it == "播放完毕"
    }.orEmpty()
    val noticeToken = token()
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(notice, noticeToken) {
        visible = notice.isNotBlank()
        if (visible) {
            delay(4500)
            visible = false
        }
    }
    val isError = notice.contains("失败") || notice.contains("不可用") || notice.contains("无法") || notice.contains("错误")
    androidx.compose.animation.AnimatedVisibility(
        visible = notice.isNotBlank() && !suppressed() && (visible || keepVisible()),
        enter = androidx.compose.animation.fadeIn(tween(if (motion) 160 else 0)),
        exit = androidx.compose.animation.fadeOut(tween(if (motion) 220 else 0)),
        modifier = Modifier
            .align(Alignment.BottomEnd)
            .prismSafeDrawingPadding(WindowInsetsSides.Bottom + WindowInsetsSides.End)
            .padding(bottom = bottomPadding, end = endPadding),
    ) {
        Row(
            Modifier.widthIn(max = 520.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(c.panel.copy(alpha = .95f))
                .border(1.dp, if (isError) c.danger.copy(alpha = .45f) else c.line, RoundedCornerShape(10.dp))
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(if (isError) c.danger else c.accent))
            Text(notice, color = c.foreground, fontSize = 12.sp, maxLines = 2)
        }
    }
}

@Composable
internal fun PrismSkeletonLine(label: String, modifier: Modifier = Modifier) {
    val c = LocalPrismColors.current
    val pulse = rememberSkeletonPulse(active = true)
    val description = if (label.isEmpty()) Modifier else Modifier.semantics { contentDescription = label }
    Box(modifier.then(description).clip(RoundedCornerShape(7.dp)).drawBehind {
        drawRect(c.foreground.copy(alpha = pulse.value))
    })
}

@Composable
@OptIn(
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    ExperimentalLayoutApi::class,
)
internal fun PrismConfirmDialog(
    title: String, message: String, confirmLabel: String,
    onDismiss: () -> Unit, onConfirm: () -> Unit,
    confirmIcon: String? = null,
    destructive: Boolean = false,
) {
    val c = LocalPrismColors.current
    val cancelFocus = remember { FocusRequester() }
    val currentDismiss by rememberUpdatedState(onDismiss)
    PrismDialog(onDismissRequest = onDismiss, applyEdgeInsets = false) {
        ApplyPrismDialogWindow(dimAmount = 0f, blurRadius = 10, allowBlur = true)
        val reveal by rememberPrismDialogReveal()
        val deviceProfile = LocalDeviceProfile.current
        val viewport = LocalPrismViewport.current
        val layout = resolveDrawerLayout(viewport, liftedForIme = viewport.imeOpen)
        val windowFocused = LocalWindowInfo.current.isWindowFocused
        val inputMode = LocalInputModeManager.current
        val view = androidx.compose.ui.platform.LocalView.current
        LaunchedEffect(windowFocused) {
            if (!windowFocused) return@LaunchedEffect
            for (attempt in 0 until 4) {
                withFrameNanos { }
                inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                if (shouldSuppressAutoFocus(deviceProfile, inputMode, view.isInTouchMode)) return@LaunchedEffect
                if (runCatching { cancelFocus.requestFocus() }.getOrDefault(false)) break
            }
        }
        val scroll = rememberScrollState()
        Box(Modifier.fillMaxSize()) {
            DrawerScrim(
                reveal = reveal,
                isBottomSheet = layout.isBottomSheet,
                onDismiss = { currentDismiss() },
            )
            BoxWithConstraints(
                Modifier
                    .fillMaxSize()
                    .then(
                        if (layout.isBottomSheet) {
                            Modifier.prismSafeDrawingPadding(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                        } else {
                            Modifier.prismSafeDrawingPadding()
                        },
                    ),
                contentAlignment = layout.alignment,
            ) {
                val cardMaxHeight = if (layout.isBottomSheet) {
                    (maxHeight * 0.80f).coerceAtLeast(minOf(140.dp, maxHeight))
                } else {
                    (maxHeight - layout.outerVerticalMargin * 2)
                        .coerceAtLeast(minOf(112.dp, (maxHeight - 16.dp).coerceAtLeast(0.dp)))
                }
                val cardModifier = if (layout.isBottomSheet) {
                    Modifier.fillMaxWidth().heightIn(max = cardMaxHeight)
                } else {
                    Modifier
                        .padding(horizontal = layout.outerHorizontalMargin, vertical = layout.outerVerticalMargin)
                        .widthIn(max = 376.dp)
                        .fillMaxWidth()
                        .heightIn(max = cardMaxHeight)
                }
                CompositionLocalProvider(
                    LocalBringIntoViewSpec provides rememberEdgeBringIntoViewSpec(12.dp),
                    LocalFocusRevealInScroll provides true,
                ) {
                    Column(
                        cardModifier
                            .drawerMotion(reveal, layout.isBottomSheet)
                            .drawerSurface(layout.shape, c)
                            .then(
                                if (layout.isBottomSheet) {
                                    Modifier.prismBottomSheetInset()
                                } else {
                                    Modifier
                                },
                            )
                            .focusProperties {
                                onEnter = { runCatching { cancelFocus.requestFocus() } }
                            }
                            .focusGroup()
                            .viewportScrollFade(scroll)
                            .verticalScroll(scroll)
                            .padding(
                                horizontal = layout.innerHorizontalPad,
                                vertical = if (layout.compact) 16.dp else 22.dp,
                            ),
                    ) {
                        Text(
                            text = title,
                            color = c.foreground,
                            fontSize = if (layout.compact) 18.5.sp else 20.5.sp,
                            lineHeight = if (layout.compact) 23.sp else 26.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.25).sp,
                        )
                        Text(
                            text = message,
                            color = c.muted,
                            fontSize = 13.5.sp,
                            lineHeight = 20.sp,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                        FlowRow(
                            Modifier.fillMaxWidth().padding(top = if (layout.compact) 16.dp else 22.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PrismAction(
                                "取消",
                                onDismiss,
                                Modifier.widthIn(min = if (layout.compact) 84.dp else 94.dp).focusRequester(cancelFocus),
                                compact = layout.compact,
                            )
                            PrismAction(
                                confirmLabel,
                                onConfirm,
                                Modifier.widthIn(min = if (layout.compact) 84.dp else 94.dp),
                                primary = true,
                                icon = confirmIcon,
                                destructive = destructive,
                                compact = layout.compact,
                            )
                        }
                    }
                }
            }
        }
    }
}

/* subtitle 为空时整行不画：只有一个动作的菜单，标题下面再补一句说明只会把弹窗撑高。 */
@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
fun PrismContentDialog(
    title: String, subtitle: String, onDismiss: () -> Unit, initialFocus: FocusRequester? = null,
    width: Dp = 520.dp, closeFocus: FocusRequester? = null,
    scrollable: Boolean = true,
    compactForIme: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalPrismColors.current
    val currentDismiss by rememberUpdatedState(onDismiss)
    PrismDialog(onDismissRequest = onDismiss, applyEdgeInsets = false) {
        ApplyPrismDialogWindow(dimAmount = 0f, blurRadius = 10, allowBlur = true)
        val reveal by rememberPrismDialogReveal()
        val deviceProfile = LocalDeviceProfile.current
        val viewport = LocalPrismViewport.current
        val layout = resolveDrawerLayout(viewport, liftedForIme = viewport.imeOpen || compactForIme)
        val windowFocused = LocalWindowInfo.current.isWindowFocused
        val inputMode = LocalInputModeManager.current
        val view = androidx.compose.ui.platform.LocalView.current
        val effectiveInitial = initialFocus ?: closeFocus
        var didInitialFocus by remember(effectiveInitial) { mutableStateOf(false) }
        var dialogHasFocus by remember { mutableStateOf(false) }
        LaunchedEffect(effectiveInitial, windowFocused) {
            if (windowFocused && effectiveInitial != null) {
                inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                if (shouldSuppressAutoFocus(deviceProfile, inputMode, view.isInTouchMode)) return@LaunchedEffect
                if (!didInitialFocus) {
                    didInitialFocus = true
                    if (!runCatching { effectiveInitial.requestFocus() }.getOrDefault(false)) {
                        withFrameNanos { }
                        inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                        if (!shouldSuppressAutoFocus(deviceProfile, inputMode, view.isInTouchMode)) {
                            effectiveInitial.requestAfterScroll { }
                        }
                    }
                } else {
                    repeat(2) { withFrameNanos { } }
                    inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                    if (!dialogHasFocus && !shouldSuppressAutoFocus(deviceProfile, inputMode, view.isInTouchMode)) {
                        effectiveInitial.requestAfterScroll { }
                    }
                }
            }
        }
        val shortDialog = viewport.isCompactStageHeight || layout.compact
        val dialogScroll = rememberScrollState()
        val revealSpec = rememberEdgeBringIntoViewSpec(12.dp)
        Box(Modifier.fillMaxSize()) {
            DrawerScrim(
                reveal = reveal,
                isBottomSheet = layout.isBottomSheet,
                onDismiss = { currentDismiss() },
            )
            BoxWithConstraints(
                Modifier
                    .fillMaxSize()
                    .then(
                        if (layout.isBottomSheet) {
                            Modifier.prismSafeDrawingPadding(
                                sides = WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
                                includeIme = true,
                            )
                        } else {
                            Modifier.prismSafeDrawingPadding(includeIme = true)
                        },
                    ),
                contentAlignment = layout.alignment,
            ) {
                val imeCramped = (viewport.imeOpen || compactForIme) &&
                    (maxHeight < 185.dp || (compactForIme && viewport.isShortHeight))
                val effectiveOuterVert = if (imeCramped) 4.dp else layout.outerVerticalMargin
                val targetWidth = if (width <= 520.dp) minOf(width, 432.dp) else minOf(width, 480.dp)
                val cardMaxHeight = if (layout.isBottomSheet) {
                    (maxHeight * if (imeCramped) 0.96f else 0.86f).coerceAtLeast(minOf(if (imeCramped) 72.dp else 160.dp, maxHeight))
                } else {
                    (maxHeight - effectiveOuterVert * 2)
                        .coerceAtLeast(minOf(if (imeCramped) 72.dp else 112.dp, (maxHeight - 8.dp).coerceAtLeast(0.dp)))
                }
                val cardModifier = if (layout.isBottomSheet) {
                    Modifier.fillMaxWidth().heightIn(max = cardMaxHeight)
                } else {
                    Modifier
                        .padding(horizontal = layout.outerHorizontalMargin, vertical = effectiveOuterVert)
                        .widthIn(max = targetWidth)
                        .fillMaxWidth()
                        .heightIn(max = cardMaxHeight)
                }
                val innerVertPad = when {
                    imeCramped -> 8.dp
                    shortDialog -> 15.dp
                    else -> 20.dp
                }
                val innerSpacing = when {
                    imeCramped -> 6.dp
                    shortDialog -> 10.dp
                    else -> 14.dp
                }
                CompositionLocalProvider(
                    LocalBringIntoViewSpec provides revealSpec,
                    LocalFocusRevealInScroll provides true,
                ) {
                    Column(
                        cardModifier
                            .onFocusChanged { dialogHasFocus = it.hasFocus }
                            .drawerMotion(reveal, layout.isBottomSheet)
                            .drawerSurface(layout.shape, c)
                            .then(
                                if (layout.isBottomSheet) {
                                    Modifier.prismBottomSheetInset()
                                } else {
                                    Modifier
                                },
                            )
                            .padding(
                                horizontal = if (imeCramped) 12.dp else layout.innerHorizontalPad,
                                vertical = innerVertPad,
                            ),
                        verticalArrangement = Arrangement.spacedBy(innerSpacing),
                    ) {
                        if (!imeCramped) {
                            DrawerHeader(
                                title = title,
                                subtitle = subtitle,
                                onClose = onDismiss,
                                compact = shortDialog,
                                closeContentDescription = "关闭",
                                closeFocusRequester = closeFocus,
                            )
                        }
                        if (scrollable) {
                            Box(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .viewportScrollFade(dialogScroll, topFade = 12.dp, bottomFade = 12.dp)
                                        .verticalScroll(dialogScroll)
                                        .padding(vertical = 2.dp),
                                    verticalArrangement = Arrangement.spacedBy(if (shortDialog) 10.dp else 13.dp),
                                    content = content,
                                )
                            }
                        } else {
                            content()
                        }
                    }
                }
            }
        }
    }
}
