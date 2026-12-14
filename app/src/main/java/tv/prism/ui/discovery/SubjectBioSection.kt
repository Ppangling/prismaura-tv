package tv.prism.ui.discovery

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.widgets.ApplyPrismDialogWindow
import tv.prism.ui.widgets.AuraIconButton
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismDialog
import tv.prism.ui.widgets.PrismInteractiveSurface
import tv.prism.ui.widgets.RestoreFocusAfterDialog
import tv.prism.ui.widgets.prismDialogMotion
import tv.prism.ui.widgets.prismOpticalSurface
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberPrismDialogReveal
import tv.prism.ui.widgets.viewportScrollFade

private val BIO_PREVIEW_BREAKS = Regex("""\s*\n+\s*""")

/**
 * Shared editorial subject biography section for Artist, Album, and Sheet detail views.
 * - Hidden completely when [description] is blank (no placeholder text, no reserved whitespace).
 * - Short-height viewports (e.g., 8:3 car screens): renders a compact single-line `简介 ›` trigger.
 * - Wide / TV / Tablet: up to 2 lines (`13.5.sp`, line-height `20.sp`, `c.muted`, borderless, no heading).
 *   Becomes focusable with a tight `展开 ›` cue only when text actually visually overflows.
 * - Portrait / stacked handset: up to 3 lines below the action row, opening a scrollable dialog on tap/Enter.
 */
@Composable
internal fun SubjectBioSection(
    title: String,
    kindLabel: String,
    description: String,
    bioFocus: FocusRequester,
    short: Boolean,
    stacked: Boolean,
    modifier: Modifier = Modifier,
    focusModifier: Modifier = Modifier,
    enabled: Boolean = true,
    onOverflowChanged: (Boolean) -> Unit = {},
    fallbackFocus: () -> FocusRequester? = { null },
) {
    val c = LocalPrismColors.current
    val inTouchMode = rememberInTouchMode()
    var dialogOpen by remember(title, description) { mutableStateOf(false) }

    RestoreFocusAfterDialog(
        open = dialogOpen,
        origin = bioFocus,
        fallback = fallbackFocus,
        enabled = !inTouchMode,
    )

    val latestOnOverflowChanged by rememberUpdatedState(onOverflowChanged)
    LaunchedEffect(description, short, stacked) {
        if (description.isBlank() || short) {
            latestOnOverflowChanged(false)
        }
    }

    if (description.isBlank()) {
        return
    }

    if (short) {
        PrismInteractiveSurface(
            onClick = { dialogOpen = true },
            modifier = modifier
                .heightIn(min = 30.dp)
                .focusRequester(bioFocus)
                .then(focusModifier),
            shape = RoundedCornerShape(8.dp),
            enabled = enabled,
            focusScale = 1f,
            focusRing = c.accent,
            revealOnFocus = false,
            role = Role.Button,
            contentDescription = "查看${kindLabel}简介",
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            contentAlignment = Alignment.CenterStart,
        ) { focused ->
            val ink = if (focused) c.foreground else c.muted
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = "简介",
                    color = ink,
                    fontSize = 13.sp,
                    fontWeight = if (focused) FontWeight.Medium else FontWeight.Normal,
                    maxLines = 1,
                )
                Glyph("chevR", Modifier.size(11.dp), if (focused) c.accent else ink)
            }
        }
    } else {
        val maxLines = if (stacked) 3 else 2
        val previewText = remember(description) {
            description.replace(BIO_PREVIEW_BREAKS, " ").trim()
        }
        var overflows by remember(previewText, maxLines) { mutableStateOf(false) }
        LaunchedEffect(previewText, maxLines) {
            latestOnOverflowChanged(overflows)
        }
        val innerPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)

        val bioContent: @Composable (Boolean) -> Unit = { focused ->
            Column(
                Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = previewText,
                    color = if (focused) c.foreground.copy(alpha = 0.90f) else c.muted,
                    fontSize = 13.5.sp,
                    lineHeight = 20.sp,
                    maxLines = maxLines,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { result ->
                        if (result.hasVisualOverflow != overflows) {
                            overflows = result.hasVisualOverflow
                            onOverflowChanged(result.hasVisualOverflow)
                        }
                    },
                )
                if (overflows) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "展开",
                            color = c.accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                        Glyph("chevR", Modifier.size(11.dp), c.accent)
                    }
                }
            }
        }

        if (overflows) {
            PrismInteractiveSurface(
                onClick = { dialogOpen = true },
                modifier = modifier
                    .fillMaxWidth()
                    .focusRequester(bioFocus)
                    .then(focusModifier),
                shape = RoundedCornerShape(8.dp),
                enabled = enabled,
                focusScale = 1f,
                focusRing = c.accent,
                revealOnFocus = stacked,
                role = Role.Button,
                contentDescription = "展开完整${kindLabel}简介",
                contentPadding = innerPadding,
                contentAlignment = Alignment.TopStart,
            ) { focused ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .background(
                            if (focused) c.accent.copy(alpha = 0.08f) else Color.Transparent,
                            RoundedCornerShape(6.dp),
                        ),
                ) {
                    bioContent(focused)
                }
            }
        } else {
            Box(
                modifier
                    .fillMaxWidth()
                    .padding(innerPadding),
            ) {
                bioContent(false)
            }
        }
    }

    if (dialogOpen) {
        SubjectBioDialog(
            title = title,
            kindLabel = kindLabel,
            description = description,
            onDismiss = { dialogOpen = false },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SubjectBioDialog(
    title: String,
    kindLabel: String,
    description: String,
    onDismiss: () -> Unit,
) {
    val c = LocalPrismColors.current
    val closeFocus = remember { FocusRequester() }
    val shape = RoundedCornerShape(20.dp)
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    PrismDialog(onDismissRequest = onDismiss) {
        ApplyPrismDialogWindow()
        val reveal by rememberPrismDialogReveal()
        val deviceProfile = LocalDeviceProfile.current
        val viewport = LocalPrismViewport.current
        val windowFocused = LocalWindowInfo.current.isWindowFocused
        val inputMode = LocalInputModeManager.current
        val inTouchMode = rememberInTouchMode()
        val latestInTouchMode by rememberUpdatedState(inTouchMode)
        val view = LocalView.current

        LaunchedEffect(windowFocused) {
            if (!windowFocused) return@LaunchedEffect
            for (attempt in 0 until 4) {
                withFrameNanos { }
                inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                if (latestInTouchMode) return@LaunchedEffect
                if (runCatching { closeFocus.requestFocus() }.getOrDefault(false)) break
            }
        }

        val compactDialog = viewport.isCompactWidth || viewport.isShortHeight
        val dialogPad = if (compactDialog) 18.dp else 24.dp
        val scroll = rememberScrollState()
        val scrollStepPx = remember(density) { with(density) { 104.dp.roundToPx() } }
        val pageStepPx = remember(density) { with(density) { 260.dp.roundToPx() } }
        var viewportHeightPx by remember { mutableStateOf(0) }

        CompositionLocalProvider(
            LocalBringIntoViewSpec provides rememberEdgeBringIntoViewSpec(12.dp),
            LocalFocusRevealInScroll provides true,
        ) {
            Column(
                Modifier
                    .padding(horizontal = 16.dp)
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .heightIn(max = (viewport.availableHeight - 24.dp).coerceAtLeast(140.dp))
                    .prismDialogMotion(reveal)
                    .prismOpticalSurface(shape, c, isDialog = true)
                    .pointerInput(Unit) { detectTapGestures { } }
                    .onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (event.key) {
                            Key.DirectionDown -> {
                                if (scroll.maxValue > 0) {
                                    val target = (scroll.value + scrollStepPx).coerceAtMost(scroll.maxValue)
                                    scope.launch { scroll.animateScrollTo(target) }
                                    true
                                } else {
                                    true
                                }
                            }
                            Key.DirectionUp -> {
                                if (scroll.maxValue > 0) {
                                    val target = (scroll.value - scrollStepPx).coerceAtLeast(0)
                                    scope.launch { scroll.animateScrollTo(target) }
                                    true
                                } else {
                                    true
                                }
                            }
                            Key.PageDown -> {
                                if (scroll.maxValue > 0) {
                                    val target = (scroll.value + pageStepPx).coerceAtMost(scroll.maxValue)
                                    scope.launch { scroll.animateScrollTo(target) }
                                }
                                true
                            }
                            Key.PageUp -> {
                                if (scroll.maxValue > 0) {
                                    val target = (scroll.value - pageStepPx).coerceAtLeast(0)
                                    scope.launch { scroll.animateScrollTo(target) }
                                }
                                true
                            }
                            else -> false
                        }
                    }
                    .focusGroup()
                    .padding(dialogPad),
                verticalArrangement = Arrangement.spacedBy(if (compactDialog) 10.dp else 14.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = title.ifBlank { "${kindLabel}简介" },
                            color = c.foreground,
                            fontSize = if (compactDialog) 17.sp else 19.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${kindLabel}简介",
                            color = c.muted,
                            fontSize = 12.sp,
                            maxLines = 1,
                        )
                    }
                    AuraIconButton(
                        icon = "close",
                        description = "关闭",
                        onClick = onDismiss,
                        modifier = Modifier.focusRequester(closeFocus),
                    )
                }

                Box(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .onSizeChanged { viewportHeightPx = it.height },
                ) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(end = if (scroll.maxValue > 0) 10.dp else 0.dp)
                            .viewportScrollFade(scroll)
                            .verticalScroll(scroll)
                            .padding(vertical = 4.dp),
                    ) {
                        Text(
                            text = description,
                            color = c.foreground.copy(alpha = 0.90f),
                            fontSize = if (compactDialog) 14.sp else 14.5.sp,
                            lineHeight = if (compactDialog) 22.sp else 24.sp,
                        )
                    }
                    if (scroll.maxValue > 0 && viewportHeightPx > 0) {
                        val trackHeightDp = with(density) { viewportHeightPx.toDp() }
                        val totalContentPx = (viewportHeightPx + scroll.maxValue).coerceAtLeast(1)
                        val thumbFraction = (viewportHeightPx.toFloat() / totalContentPx.toFloat()).coerceIn(0.14f, 0.85f)
                        val thumbHeightPx = (viewportHeightPx * thumbFraction).toInt().coerceAtLeast(1)
                        val maxThumbOffsetPx = (viewportHeightPx - thumbHeightPx).coerceAtLeast(0)
                        val progress = (scroll.value.toFloat() / scroll.maxValue.toFloat()).coerceIn(0f, 1f)
                        val thumbOffsetPx = (maxThumbOffsetPx * progress).toInt()
                        Box(
                            Modifier
                                .align(Alignment.TopEnd)
                                .width(3.dp)
                                .height(trackHeightDp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(c.line),
                        ) {
                            Box(
                                Modifier
                                    .offset { IntOffset(0, thumbOffsetPx) }
                                    .fillMaxWidth()
                                    .height(with(density) { thumbHeightPx.toDp() })
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(c.accent.copy(alpha = 0.72f)),
                            )
                        }
                    }
                }

                if (!inTouchMode) {
                    Text(
                        text = if (scroll.maxValue > 0) "↑ ↓ 滚动阅读 · 返回或确定关闭" else "返回或确定关闭",
                        color = c.muted,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
