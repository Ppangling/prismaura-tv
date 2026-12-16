package tv.prism.ui.widgets

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text

/**
 * Returns `true` only when [rawFocused] represents the single active keyboard/remote cursor:
 * suppresses bright focus fills/tints/marquees when a child dialog owns window focus (`!isWindowFocused`)
 * or when the user is actively tapping on a touchscreen (`PointerHoverGate.touchActive`).
 */
@Composable
internal fun rememberVisualFocusActive(rawFocused: Boolean): Boolean {
    if (!rawFocused) return false
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val suppressForTouch = PointerHoverGate.touchActive &&
        LocalInputModeManager.current.inputMode == InputMode.Touch
    return windowFocused && !suppressForTouch
}

/**
 * Returns `true` when pointer hover visuals should be painted (active mouse/stylus in a focused window).
 */
@Composable
internal fun rememberVisualHoverActive(rawHovered: Boolean): Boolean =
    rawHovered && PointerHoverGate.active && LocalWindowInfo.current.isWindowFocused

/**
 * Zero-branch interactive container primitive enforcing [docs/UI_SPEC.md] Invariants 1 & 2:
 * - Always wires [.auraFocus] (single active window focus cursor + quiet anchor dimming + touch-focus suppression)
 * - Optional [.keepFocusVisible] scroll reveal without double-stacking
 * - Accessibility [Role], [selected], [disabled], and [contentDescription] semantics
 * - Unified D-pad / hardware keyboard / mouse / touch activation & long-press/Menu handling via [.tvClickable]
 */
@Composable
internal fun PrismInteractiveSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = PrismCardShape,
    enabled: Boolean = true,
    selected: Boolean? = null,
    destructive: Boolean = false,
    focusScale: Float = 1f,
    focusRing: Color? = null,
    revealOnFocus: Boolean = false,
    role: Role? = Role.Button,
    contentDescription: String? = null,
    onLongPress: (() -> Unit)? = null,
    onMenu: (() -> Unit)? = onLongPress,
    focusOnClick: Boolean = true,
    backgroundColor: Color = Color.Transparent,
    borderColor: Color? = null,
    borderWidth: Dp = 1.dp,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    contentAlignment: Alignment = Alignment.Center,
    onFocusedChanged: ((Boolean) -> Unit)? = null,
    keepFocusableWhenDisabled: Boolean = true,
    content: @Composable BoxScope.(focused: Boolean) -> Unit,
) {
    val c = LocalPrismColors.current
    var rawFocused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(rawFocused)
    val resolvedRing = when {
        focusRing != null -> focusRing
        destructive -> c.danger
        else -> c.focus
    }
    Box(
        modifier = modifier
            .then(if (revealOnFocus) Modifier.keepFocusVisible() else Modifier)
            .onFocusChanged {
                rawFocused = it.isFocused
                onFocusedChanged?.invoke(it.isFocused)
            }
            .auraFocus(shape = shape, scale = focusScale, ring = resolvedRing)
            .then(if (enabled) Modifier else Modifier.alpha(0.42f))
            .clip(shape)
            .then(
                if (borderColor != null && borderColor != Color.Transparent) {
                    Modifier.border(borderWidth, borderColor, shape)
                } else {
                    Modifier
                }
            )
            .then(
                if (backgroundColor != Color.Transparent) {
                    Modifier.background(backgroundColor)
                } else {
                    Modifier
                }
            )
            .semantics {
                if (!enabled) disabled()
                if (selected != null) this.selected = selected
                if (contentDescription != null) this.contentDescription = contentDescription
            }
            .then(
                if (enabled || keepFocusableWhenDisabled) {
                    Modifier.tvClickable(
                        onClick = { if (enabled) onClick() },
                        onLongPress = onLongPress?.let { lp -> { if (enabled) lp() } },
                        role = role,
                        focusOnClick = focusOnClick,
                        onMenu = onMenu?.let { m -> { if (enabled) m() } },
                    )
                } else {
                    Modifier
                }
            )
            .padding(contentPadding),
        contentAlignment = contentAlignment,
    ) {
        content(visualFocused)
    }
}

/**
 * Standardized selectable / filter / source capsule chip with distinct 4-state visuals:
 * - Unselected: quiet panel fill + muted label
 * - Selected: warm accent wash + accent border + highlighted label
 * - Focused (selected or unselected): crisp `c.focus` outer [auraFocus] ring (destructive uses `c.danger`)
 */
@Composable
internal fun PrismPillChip(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    enabled: Boolean = true,
    compact: Boolean = false,
    destructive: Boolean = false,
    revealOnFocus: Boolean = true,
    role: Role = Role.Checkbox,
    contentDescription: String? = null,
    onLongPress: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    val shape = RoundedCornerShape(999.dp)
    val fill = when {
        destructive -> c.danger.copy(alpha = if (selected) .16f else .09f)
        selected -> c.accent.copy(alpha = if (c.isLight) .13f else .16f)
        else -> c.lift
    }
    val border = when {
        destructive -> c.danger.copy(alpha = .38f)
        selected -> c.accent.copy(alpha = .36f)
        else -> null
    }
    val ink = when {
        destructive -> c.danger
        selected && leading != null -> c.foreground
        selected -> c.accent
        else -> c.muted
    }
    PrismInteractiveSurface(
        onClick = onClick,
        modifier = modifier.heightIn(min = if (compact) 30.dp else 32.dp),
        shape = shape,
        enabled = enabled,
        selected = selected,
        destructive = destructive,
        focusScale = 1f,
        focusRing = if (destructive) c.danger else c.focus,
        revealOnFocus = revealOnFocus,
        role = role,
        contentDescription = contentDescription,
        onLongPress = onLongPress,
        backgroundColor = fill,
        borderColor = border,
        contentPadding = PaddingValues(
            horizontal = if (compact) 10.dp else 12.dp,
            vertical = if (compact) 5.dp else 6.dp,
        ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 5.dp),
        ) {
            leading?.invoke()
            Text(
                label,
                color = ink,
                fontSize = if (compact) 11.5.sp else 12.sp,
                fontFamily = FontFamily.SansSerif,
                fontWeight = if (selected) {
                    if (leading != null) FontWeight.Medium else FontWeight.SemiBold
                } else {
                    FontWeight.Medium
                },
                maxLines = 1,
            )
            trailing?.invoke()
        }
    }
}

/**
 * Standardized underline category tab where directional keys browse via outer [auraFocus] ring
 * and Confirm / tap commits selection (indicated by the bottom accent bar).
 */
@Composable
internal fun PrismUnderlineTab(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    compact: Boolean = false,
    count: Int = 0,
    showNoticeDot: Boolean = false,
    revealOnFocus: Boolean = true,
    onLongPress: (() -> Unit)? = null,
    accentSelected: Boolean = false,
) {
    val c = LocalPrismColors.current
    val tabShape = RoundedCornerShape(10.dp)
    PrismInteractiveSurface(
        onClick = onClick,
        modifier = modifier,
        shape = tabShape,
        enabled = enabled,
        selected = selected,
        focusScale = 1f,
        focusRing = c.focus,
        revealOnFocus = revealOnFocus,
        role = Role.Button,
        onLongPress = onLongPress,
        contentPadding = PaddingValues(
            horizontal = if (compact) 8.dp else 10.dp,
            vertical = if (compact) 4.dp else 5.dp,
        ),
    ) { focused ->
        // Always derive ink from theme tokens (c.foreground / c.accent / c.muted) — never hardcoded white,
        // so active sub-tabs remain high-contrast on light Porcelain backgrounds.
        val labelColor = when {
            selected && accentSelected -> c.accent
            selected -> c.foreground
            focused -> c.foreground
            else -> c.muted
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 5.dp),
            ) {
                Text(
                    label,
                    color = labelColor,
                    fontSize = if (compact) 14.sp else 15.sp,
                    fontFamily = FontFamily.SansSerif,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                )
                if (count > 0) {
                    Text(
                        "$count",
                        color = if (selected) c.accent else c.muted.copy(alpha = .76f),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.SansSerif,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                } else if (showNoticeDot) {
                    Box(
                        Modifier.size(5.dp).background(
                            c.accent.copy(alpha = if (selected) .92f else .68f),
                            CircleShape,
                        ),
                    )
                }
            }
            Spacer(Modifier.height(if (compact) 4.dp else 5.dp))
            Box(
                Modifier.width(if (compact) 14.dp else 18.dp)
                    .height(2.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (selected) c.accent else Color.Transparent),
            )
        }
    }
}

/**
 * Single-pass primary-first horizontal row primitive enforcing [docs/UI_SPEC.md] Invariant 3:
 * - Guarantees [primary] reserves readable width (`max(availW * primaryMaxFraction, minPrimaryWidth)`)
 *   so an unbounded [secondary] label (e.g., multi-artist string or subtitle) can NEVER crush [primary] to `0px`.
 * - Gives unused width back to [primary] whenever [secondary] is naturally short.
 * - Cleanly folds both [separator] and [secondary] when total available width `< foldThreshold`
 *   or remaining width after [primary] `< minSecondaryWidth`.
 * - Uses intrinsic width pre-query so each `Measurable` is `.measure()`d AT MOST ONCE per pass
 *   (no `SubcomposeLayout`, safe inside `IntrinsicSize.Min` rows, zero double-measure exceptions).
 */
@Composable
internal fun PrismPrimaryFirstRow(
    primary: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    secondary: (@Composable () -> Unit)? = null,
    separator: (@Composable () -> Unit)? = null,
    gap: Dp = 10.dp,
    primaryMaxFraction: Float = 0.62f,
    minPrimaryWidth: Dp = 128.dp,
    minSecondaryWidth: Dp = 56.dp,
    foldThreshold: Dp = 185.dp,
    fillMaxWidth: Boolean = true,
) {
    val hasSecondarySlot = secondary != null
    val hasSeparatorSlot = hasSecondarySlot && separator != null
    Layout(
        modifier = modifier,
        content = {
            primary()
            if (hasSeparatorSlot) {
                separator?.invoke()
            }
            if (hasSecondarySlot) {
                secondary?.invoke()
            }
        },
    ) { measurables, constraints ->
        val bounded = constraints.hasBoundedWidth
        val availW = if (bounded) constraints.maxWidth.coerceAtLeast(0) else Constraints.Infinity
        val maxH = constraints.maxHeight
        val gapPx = gap.roundToPx()
        val minPrimaryPx = minPrimaryWidth.roundToPx()
        val minSecondaryPx = minSecondaryWidth.roundToPx()
        val foldThresholdPx = foldThreshold.roundToPx()

        val primaryMeasurable = measurables[0]
        if (!hasSecondarySlot || (bounded && availW < foldThresholdPx)) {
            val primaryPlaceable = primaryMeasurable.measure(
                Constraints(minWidth = 0, maxWidth = availW, minHeight = 0, maxHeight = maxH),
            )
            val outW = if (bounded && fillMaxWidth) {
                availW.coerceAtLeast(constraints.minWidth)
            } else {
                primaryPlaceable.width.coerceIn(constraints.minWidth, constraints.maxWidth)
            }
            val outH = primaryPlaceable.height.coerceIn(constraints.minHeight, constraints.maxHeight)
            return@Layout layout(outW, outH) {
                primaryPlaceable.placeRelative(0, (outH - primaryPlaceable.height) / 2)
            }
        }

        val separatorMeasurable = if (hasSeparatorSlot) measurables[1] else null
        val secondaryMeasurable = measurables[if (hasSeparatorSlot) 2 else 1]

        if (!bounded) {
            val p = primaryMeasurable.measure(Constraints(minHeight = 0, maxHeight = maxH))
            val sep = separatorMeasurable?.measure(Constraints(minHeight = 0, maxHeight = maxH))
            val s = secondaryMeasurable.measure(Constraints(minHeight = 0, maxHeight = maxH))
            val sepW = if (sep != null) sep.width + gapPx * 2 else gapPx
            val totalW = (p.width + sepW + s.width).coerceAtLeast(constraints.minWidth)
            val totalH = maxOf(p.height, sep?.height ?: 0, s.height).coerceIn(constraints.minHeight, constraints.maxHeight)
            return@Layout layout(totalW, totalH) {
                p.placeRelative(0, (totalH - p.height) / 2)
                var x = p.width + gapPx
                if (sep != null) {
                    sep.placeRelative(x, (totalH - sep.height) / 2)
                    x += sep.width + gapPx
                }
                s.placeRelative(x, (totalH - s.height) / 2)
            }
        }

        val sepPlaceable = separatorMeasurable?.measure(
            Constraints(minWidth = 0, maxWidth = availW, minHeight = 0, maxHeight = maxH),
        )
        val sepOverhead = if (sepPlaceable != null) sepPlaceable.width + gapPx * 2 else gapPx
        val candidatePrimaryCap = maxOf(
            (availW * primaryMaxFraction.coerceIn(0.35f, 0.9f)).toInt(),
            minOf(availW, minPrimaryPx),
        )
        val primaryNaturalW = primaryMeasurable.maxIntrinsicWidth(maxH).coerceAtLeast(0)
        val predictedPrimaryW = minOf(primaryNaturalW, candidatePrimaryCap)
        val predictedRemaining = availW - predictedPrimaryW - sepOverhead

        if (predictedRemaining < minSecondaryPx) {
            val primaryPlaceable = primaryMeasurable.measure(
                Constraints(minWidth = 0, maxWidth = availW, minHeight = 0, maxHeight = maxH),
            )
            val outW = if (fillMaxWidth) availW.coerceAtLeast(constraints.minWidth) else primaryPlaceable.width.coerceIn(constraints.minWidth, availW)
            val outH = primaryPlaceable.height.coerceIn(constraints.minHeight, constraints.maxHeight)
            return@Layout layout(outW, outH) {
                primaryPlaceable.placeRelative(0, (outH - primaryPlaceable.height) / 2)
            }
        }

        val secondaryNaturalW = secondaryMeasurable.maxIntrinsicWidth(maxH).coerceAtLeast(0)
        val primaryMaxW = when {
            primaryNaturalW + sepOverhead + secondaryNaturalW <= availW -> availW
            secondaryNaturalW < predictedRemaining ->
                (availW - secondaryNaturalW - sepOverhead).coerceIn(candidatePrimaryCap, availW)
            else -> candidatePrimaryCap
        }

        val primaryPlaceable = primaryMeasurable.measure(
            Constraints(minWidth = 0, maxWidth = primaryMaxW, minHeight = 0, maxHeight = maxH),
        )
        val remainingForSecondary = (availW - primaryPlaceable.width - sepOverhead).coerceAtLeast(0)
        val secondaryPlaceable = if (remainingForSecondary >= minSecondaryPx || (secondaryNaturalW in 1..remainingForSecondary)) {
            secondaryMeasurable.measure(
                Constraints(minWidth = 0, maxWidth = remainingForSecondary, minHeight = 0, maxHeight = maxH),
            )
        } else {
            null
        }

        val showSecondary = secondaryPlaceable != null && secondaryPlaceable.width > 0
        val contentW = if (showSecondary) {
            primaryPlaceable.width + sepOverhead + secondaryPlaceable!!.width
        } else {
            primaryPlaceable.width
        }
        val outW = if (fillMaxWidth) availW.coerceAtLeast(constraints.minWidth) else contentW.coerceIn(constraints.minWidth, availW)
        val outH = maxOf(
            primaryPlaceable.height,
            sepPlaceable?.takeIf { showSecondary }?.height ?: 0,
            secondaryPlaceable?.takeIf { showSecondary }?.height ?: 0,
        ).coerceIn(constraints.minHeight, constraints.maxHeight)

        layout(outW, outH) {
            primaryPlaceable.placeRelative(0, (outH - primaryPlaceable.height) / 2)
            if (showSecondary) {
                var x = primaryPlaceable.width + gapPx
                if (sepPlaceable != null) {
                    sepPlaceable.placeRelative(x, (outH - sepPlaceable.height) / 2)
                    x += sepPlaceable.width + gapPx
                }
                secondaryPlaceable!!.placeRelative(x, (outH - secondaryPlaceable.height) / 2)
            }
        }
    }
}
