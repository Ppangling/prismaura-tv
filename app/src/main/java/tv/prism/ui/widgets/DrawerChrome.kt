package tv.prism.ui.widgets

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.PrismViewport

/**
 * Resolved Room-05 edge-docked drawer geometry adapted to the active [PrismViewport].
 * - TV / Car / Tablet / Landscape: right-edge floating rounded card hugging content height.
 * - Portrait compact handset: bottom-edge sheet with top rounded corners.
 */
@Immutable
internal data class DrawerLayoutSpec(
    val isBottomSheet: Boolean,
    val compact: Boolean,
    val alignment: Alignment,
    val shape: RoundedCornerShape,
    val outerHorizontalMargin: Dp,
    val outerVerticalMargin: Dp,
    val innerHorizontalPad: Dp,
    val innerVerticalPad: Dp,
)

internal fun resolveDrawerLayout(
    viewport: PrismViewport,
    liftedForIme: Boolean = false,
): DrawerLayoutSpec {
    val isBottomSheet = viewport.isCompactWidth && viewport.isPortrait
    val compact = viewport.isCompactWidth || viewport.isShortHeight
    return if (isBottomSheet) {
        DrawerLayoutSpec(
            isBottomSheet = true,
            compact = true,
            alignment = Alignment.BottomCenter,
            shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = 0.dp, bottomEnd = 0.dp),
            outerHorizontalMargin = 0.dp,
            outerVerticalMargin = 0.dp,
            innerHorizontalPad = 18.dp,
            innerVerticalPad = 16.dp,
        )
    } else {
        DrawerLayoutSpec(
            isBottomSheet = false,
            compact = compact,
            alignment = if (liftedForIme) Alignment.TopEnd else Alignment.CenterEnd,
            shape = RoundedCornerShape(if (compact) 15.dp else 18.dp),
            outerHorizontalMargin = if (compact) 12.dp else 20.dp,
            outerVerticalMargin = if (compact) 10.dp else 20.dp,
            innerHorizontalPad = if (compact) 16.dp else 20.dp,
            innerVerticalPad = if (compact) 14.dp else 20.dp,
        )
    }
}

/**
 * Directional translucent backdrop scrim matching Room-05 `.shade`:
 * lighter over the open stage on the far side, gently deepening toward the docked drawer edge.
 */
@Composable
internal fun DrawerScrim(
    reveal: Float,
    isBottomSheet: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    lightweight: Boolean = false,
) = DrawerScrim(
    reveal = { reveal },
    isBottomSheet = isBottomSheet,
    onDismiss = onDismiss,
    modifier = modifier,
    lightweight = lightweight,
)

@Composable
internal fun DrawerScrim(
    reveal: () -> Float,
    isBottomSheet: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    lightweight: Boolean = false,
) {
    val c = LocalPrismColors.current
    val currentDismiss by androidx.compose.runtime.rememberUpdatedState(onDismiss)
    Box(
        modifier
            .fillMaxSize()
            .graphicsLayer { alpha = reveal().coerceIn(0f, 1f) }
            .drawWithCache {
                val base = Color(0xFF070711)
                val farAlpha = when {
                    lightweight -> if (c.isLight) 0.16f else 0.24f
                    c.isLight -> 0.26f
                    else -> 0.38f
                }
                val nearAlpha = when {
                    lightweight -> if (c.isLight) 0.30f else 0.42f
                    c.isLight -> 0.48f
                    else -> 0.66f
                }
                val brush = if (isBottomSheet) {
                    Brush.verticalGradient(
                        0f to base.copy(alpha = farAlpha),
                        1f to base.copy(alpha = nearAlpha),
                    )
                } else {
                    Brush.horizontalGradient(
                        0f to base.copy(alpha = farAlpha),
                        0.62f to base.copy(alpha = (farAlpha + nearAlpha) * 0.52f),
                        1f to base.copy(alpha = nearAlpha),
                    )
                }
                onDrawBehind { drawRect(brush) }
            }
            .pointerInput(Unit) { detectTapGestures { currentDismiss() } },
    )
}

/** Smooth edge-entry motion: glides in from right on landscape/TV, rises from bottom on portrait phone. */
internal fun Modifier.drawerMotion(progress: Float, isBottomSheet: Boolean): Modifier =
    drawerMotion({ progress }, isBottomSheet)

internal fun Modifier.drawerMotion(progress: () -> Float, isBottomSheet: Boolean): Modifier = graphicsLayer {
    val p = progress().coerceIn(0f, 1f)
    alpha = p
    if (isBottomSheet) {
        translationY = 26.dp.toPx() * (1f - p)
    } else {
        translationX = 28.dp.toPx() * (1f - p)
        val s = 0.985f + 0.015f * p
        scaleX = s
        scaleY = s
    }
}

/**
 * Room-05 / Room-04 translucent directional gradient drawer surface with crisp top-to-bottom hairline rim.
 * Absorbs pointer taps so tapping blank interior space never dismisses the drawer.
 */
@Composable
internal fun Modifier.drawerSurface(
    shape: RoundedCornerShape,
    c: PrismColors = LocalPrismColors.current,
    tier: AuraVisualTier = LocalAuraVisualTier.current,
): Modifier = this
    .clip(shape)
    .then(
        remember(shape, c, tier) {
            Modifier.drawWithCache {
                val isLight = c.isLight
                val isMono = c.isMonoPalette()
                val lite = tier == AuraVisualTier.Lite
                val topAlpha = if (isLight) 1.0f else if (lite) 0.98f else 0.94f
                val bottomAlpha = if (isLight) 1.0f else if (lite) 0.99f else 0.97f

                val topStartColor = when {
                    isLight -> Color(0xFFFAF8F4).copy(alpha = topAlpha)
                    isMono -> Color(0xFF212124).copy(alpha = topAlpha)
                    else -> lerp(c.panel, Color(0xFF2B2A34), 0.56f).copy(alpha = topAlpha)
                }
                val midColor = when {
                    isLight -> Color(0xFFF6F3EC).copy(alpha = topAlpha)
                    isMono -> Color(0xFF19191C).copy(alpha = topAlpha)
                    else -> lerp(c.panel, Color(0xFF212028), 0.50f).copy(alpha = (topAlpha + bottomAlpha) * 0.5f)
                }
                val bottomEndColor = when {
                    isLight -> Color(0xFFF0ECE3).copy(alpha = bottomAlpha)
                    isMono -> Color(0xFF121214).copy(alpha = bottomAlpha)
                    else -> lerp(c.background, c.panel, 0.36f).copy(alpha = bottomAlpha)
                }

                val surfaceBrush = Brush.linearGradient(
                    0.0f to topStartColor,
                    0.48f to midColor,
                    1.0f to bottomEndColor,
                    start = Offset(0f, 0f),
                    end = Offset(size.width * 0.42f, size.height),
                )
                val warmSheen = if (!lite && !isMono) {
                    Brush.radialGradient(
                        colors = listOf(
                            c.accent.copy(alpha = if (isLight) 0.055f else 0.042f),
                            Color.Transparent,
                        ),
                        center = Offset(size.width * 0.18f, 0f),
                        radius = size.maxDimension.coerceAtLeast(1f) * 0.68f,
                    )
                } else null

                val strokePx = 1.dp.toPx()
                val half = strokePx / 2f
                val rectSize = Size(
                    (size.width - strokePx).coerceAtLeast(0f),
                    (size.height - strokePx).coerceAtLeast(0f),
                )
                val outline = shape.createOutline(rectSize, layoutDirection, this)
                val rimBrush = if (lite) null else Brush.verticalGradient(
                    0.0f to if (isLight) Color.White.copy(alpha = 0.72f) else Color.White.copy(alpha = 0.14f),
                    0.42f to if (isLight) Color(0x2459270E) else Color.White.copy(alpha = 0.065f),
                    1.0f to if (isLight) Color(0x1659270E) else Color.White.copy(alpha = 0.03f),
                )
                val flatRimColor = if (isLight) Color(0x2459270E) else Color.White.copy(alpha = 0.10f)

                onDrawBehind {
                    drawRect(surfaceBrush)
                    if (warmSheen != null) drawRect(warmSheen)
                    translate(left = half, top = half) {
                        if (rimBrush != null) {
                            drawOutline(
                                outline = outline,
                                brush = rimBrush,
                                style = Stroke(strokePx),
                            )
                        } else {
                            drawOutline(
                                outline = outline,
                                color = flatRimColor,
                                style = Stroke(strokePx),
                            )
                        }
                    }
                }
            }
        },
    )
    .pointerInput(Unit) { detectTapGestures {} }

/**
 * Room-05 minimal transparent close button (`×`): no heavy opaque fill at rest,
 * soft focus wash + crisp outer circular focus ring on remote/keyboard focus.
 */
@Composable
internal fun DrawerCloseButton(
    onClick: () -> Unit,
    contentDescription: String = "关闭",
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    size: Dp = 32.dp,
    onFocusedChanged: ((Boolean) -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    val visualSize = size
    val touchFirst = LocalDeviceProfile.current.touchFirst
    val hitSize = if (touchFirst) maxOf(visualSize, 42.dp) else visualSize
    var rawFocused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(rawFocused)
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val suppressForTouch = PointerHoverGate.touchActive &&
        LocalInputModeManager.current.inputMode == InputMode.Touch
    val anchoredFocus = rawFocused && !windowFocused && !suppressForTouch
    val (hovered, hoverModifier) = rememberPointerHoverState()

    val fill = when {
        visualFocused -> c.focus.copy(alpha = if (c.isLight) 0.11f else 0.12f)
        anchoredFocus -> c.focus.copy(alpha = 0.05f)
        hovered -> c.foreground.copy(alpha = 0.08f)
        else -> Color.Transparent
    }
    val glyphColor = when {
        visualFocused -> c.focus
        hovered -> c.foreground
        else -> c.foreground.copy(alpha = 0.78f)
    }
    Box(
        modifier
            .size(hitSize)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .then(hoverModifier)
            .onFocusChanged {
                rawFocused = it.isFocused
                onFocusedChanged?.invoke(it.isFocused)
            }
            .drawWithContent {
                val circleR = (visualSize.toPx() / 2f).coerceAtMost(this.size.minDimension / 2f)
                if (fill != Color.Transparent) {
                    drawCircle(color = fill, radius = circleR, center = center)
                }
                drawContent()
                if (visualFocused) {
                    val stroke = 1.5.dp.toPx()
                    drawCircle(
                        color = c.focus,
                        radius = circleR + 1.5.dp.toPx(),
                        center = center,
                        style = Stroke(stroke),
                    )
                } else if (anchoredFocus) {
                    drawCircle(
                        color = c.focus.copy(alpha = 0.24f),
                        radius = circleR,
                        center = center,
                        style = Stroke(1.dp.toPx()),
                    )
                }
            }
            .clip(CircleShape)
            .semantics { this.contentDescription = contentDescription }
            .tvClickable(onClick = onClick, role = Role.Button),
        contentAlignment = Alignment.Center,
    ) {
        Glyph("close", Modifier.size(17.dp), glyphColor)
    }
}

/**
 * Room-05 drawer header: clean `21.sp` SemiBold title, optional leading artwork,
 * transparent `×` close action on the right, and optional muted subtitle directly below
 * with zero heavy divider lines.
 */
@Composable
internal fun DrawerHeader(
    title: String,
    subtitle: String = "",
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    closeContentDescription: String = "关闭",
    closeFocusRequester: FocusRequester? = null,
    closeModifier: Modifier = Modifier,
    onCloseFocusedChanged: ((Boolean) -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 6.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            leading?.invoke()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    color = c.foreground,
                    fontSize = if (compact) 18.5.sp else 21.sp,
                    lineHeight = if (compact) 23.sp else 26.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.25).sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (leading != null && subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        color = c.muted,
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            DrawerCloseButton(
                onClick = onClose,
                contentDescription = closeContentDescription,
                modifier = closeModifier,
                focusRequester = closeFocusRequester,
                onFocusedChanged = onCloseFocusedChanged,
            )
        }
        if (leading == null && subtitle.isNotBlank()) {
            Text(
                text = subtitle,
                color = c.muted,
                fontSize = if (compact) 12.5.sp else 13.5.sp,
                lineHeight = if (compact) 18.sp else 20.sp,
                maxLines = if (compact) 2 else 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Room-05 glass option row visual (`room.css` `.drawer .opt` + `.opt.focus` + `button.focus:after`):
 * - Resting: translucent glass tile (`#ffffff0e` dark / `#ffffff9e` light) with ultra-subtle hairline.
 * - Selected: warm translucent accent wash + delicate accent border.
 * - Focused: warm translucent gradient wash (`var(--wash)`) + crisp `1.5.dp` outer gold/danger outline
 *   offset outside the tile (`-2.5.dp`), with NO left vertical bar and quiet anchor dimming when unfocused.
 *
 * Place BEFORE `clip(shape)` and `tvClickable`/`selectable`/`toggleable` so the outer ring is never clipped
 * while press ripples remain clipped to the inner tile.
 */
@Composable
internal fun Modifier.drawerOptionVisual(
    focused: Boolean,
    selected: Boolean = false,
    destructive: Boolean = false,
    enabled: Boolean = true,
    cornerRadius: Dp = 10.dp,
): Modifier {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    val tier = LocalAuraVisualTier.current
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val suppressForTouch = PointerHoverGate.touchActive &&
        LocalInputModeManager.current.inputMode == InputMode.Touch
    val activeFocus = enabled && focused && windowFocused && !suppressForTouch
    val anchoredFocus = enabled && focused && !windowFocused && !suppressForTouch
    val marqueeSuspended = LocalMarqueeSuspended.current
    val (rawPointerHovered, hoverModifier) = rememberPointerHoverState()
    val hovered = enabled && rawPointerHovered
    val tint = if (destructive) c.danger else c.accent

    val washTarget = when {
        activeFocus -> 1f
        anchoredFocus -> 0.35f
        hovered -> 0.45f
        selected -> 0.55f
        else -> 0f
    }
    val animateWash = tier != AuraVisualTier.Lite && motion
    val washAnim = if (animateWash) {
        animateFloatAsState(
            washTarget,
            tween(if (activeFocus) 0 else 90, easing = FastOutSlowInEasing),
            label = "drawer option wash",
        ).value
    } else {
        washTarget
    }

    return this.then(hoverModifier)
        .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
        .drawWithContent {
            val innerR = CornerRadius(cornerRadius.toPx())
            val washAmt = if (!animateWash || activeFocus || marqueeSuspended()) washTarget else washAnim

            // 1. Resting glass tile fill (`var(--glass)`)
            val restingFill = when {
                destructive -> c.danger.copy(alpha = if (c.isLight) 0.065f else 0.06f)
                c.isLight -> Color.White.copy(alpha = 0.68f)
                else -> Color.White.copy(alpha = 0.055f)
            }
            drawRoundRect(color = restingFill, cornerRadius = innerR)

            // 2. Focus / hover / selected translucent gradient wash (`var(--wash)`)
            if (washAmt > 0.005f) {
                val startAlpha = (if (c.isLight) 0.13f else 0.145f) * washAmt
                val endAlpha = (if (c.isLight) 0.06f else 0.07f) * washAmt
                if (tier == AuraVisualTier.Lite) {
                    drawRoundRect(color = tint.copy(alpha = startAlpha), cornerRadius = innerR)
                } else {
                    drawRoundRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(tint.copy(alpha = startAlpha), tint.copy(alpha = endAlpha)),
                            startX = 0f,
                            endX = size.width.coerceAtLeast(1f),
                        ),
                        cornerRadius = innerR,
                    )
                }
            }

            // 3. Subtle inner tile edge
            val hairlinePx = 0.75.dp.toPx()
            val innerStrokeColor = when {
                activeFocus -> Color.Transparent
                selected -> tint.copy(alpha = if (c.isLight) 0.34f else 0.28f)
                destructive -> c.danger.copy(alpha = if (c.isLight) 0.20f else 0.14f)
                c.isLight -> Color(0x1659270E)
                else -> Color.White.copy(alpha = 0.055f)
            }
            if (innerStrokeColor != Color.Transparent) {
                drawRoundRect(
                    color = innerStrokeColor,
                    topLeft = Offset(hairlinePx / 2f, hairlinePx / 2f),
                    size = Size((size.width - hairlinePx).coerceAtLeast(0f), (size.height - hairlinePx).coerceAtLeast(0f)),
                    cornerRadius = innerR,
                    style = Stroke(hairlinePx),
                )
            }

            drawContent()

            // 4. Crisp outer focus outline (`inset: -.36cqw; border: .19cqw solid var(--gold)`)
            if (activeFocus) {
                val offset = 2.5.dp.toPx()
                val outerR = CornerRadius(innerR.x + offset)
                val ringStroke = 1.6.dp.toPx()
                if (tier != AuraVisualTier.Lite) {
                    val glowPad = 4.dp.toPx()
                    drawRoundRect(
                        color = tint.copy(alpha = if (c.isLight) 0.10f else 0.13f),
                        topLeft = Offset(-glowPad, -glowPad),
                        size = Size(size.width + glowPad * 2f, size.height + glowPad * 2f),
                        cornerRadius = CornerRadius(innerR.x + glowPad),
                        style = Stroke(2.dp.toPx()),
                    )
                }
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(-offset, -offset),
                    size = Size(size.width + offset * 2f, size.height + offset * 2f),
                    cornerRadius = outerR,
                    style = Stroke(ringStroke),
                )
            } else if (anchoredFocus) {
                val anchorStroke = 1.dp.toPx()
                drawRoundRect(
                    color = tint.copy(alpha = 0.28f),
                    topLeft = Offset(anchorStroke / 2f, anchorStroke / 2f),
                    size = Size((size.width - anchorStroke).coerceAtLeast(0f), (size.height - anchorStroke).coerceAtLeast(0f)),
                    cornerRadius = innerR,
                    style = Stroke(anchorStroke),
                )
            }
        }
}

/** Room-05 section separator + quiet label inside grouped drawers. */
@Composable
internal fun DrawerSectionLabel(
    title: String,
    showTopDivider: Boolean,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    Column(modifier = modifier.fillMaxWidth()) {
        if (showTopDivider) {
            Spacer(Modifier.height(4.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp)
                    .height(0.75.dp)
                    .background(
                        Brush.horizontalGradient(
                            listOf(
                                Color.Transparent,
                                c.line.copy(alpha = if (c.isLight) 0.72f else 0.65f),
                                Color.Transparent,
                            ),
                        ),
                    ),
            )
            Spacer(Modifier.height(6.dp))
        }
        Text(
            text = title,
            color = c.muted.copy(alpha = 0.78f),
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.6.sp,
            maxLines = 1,
            modifier = Modifier.padding(start = 6.dp, top = 1.dp, bottom = 2.dp),
        )
    }
}

/**
 * Ephemeral inline status pill shown inside a drawer only when a live feedback notice is active
 * (e.g., "已收藏", "已添加到「山野公路」"). Takes zero space when blank.
 */
@Composable
internal fun DrawerInlineNotice(
    notice: String,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
) {
    if (notice.isBlank()) return
    val c = LocalPrismColors.current
    val tint = if (isError) c.danger else c.accent
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(tint.copy(alpha = if (c.isLight) 0.11f else 0.12f))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(tint),
        )
        Text(
            text = notice,
            color = c.foreground,
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
