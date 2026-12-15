package tv.prism.ui.home

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.rememberVisualFocusActive
import tv.prism.ui.widgets.tvClickable

/**
 * Room 06.4 inline Aurora Radio button (`.aurora64`) anchored at the trailing end of the Home
 * shelf switcher bar.
 *
 * - Landscape: borderless button with radio glyph + `极光电台` / `电台已开启` / `准备中…`.
 * - Portrait phone (`iconOnly = true`): compact radio glyph only (`11-手机.png`).
 * - Click toggles Aurora Radio; long-press / Menu key opens the Aurora Radio menu.
 */
@Composable
internal fun HomeRadioButton(
    radioActive: Boolean,
    radioLoading: Boolean,
    radioStatus: String,
    compact: Boolean,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier,
    iconOnly: Boolean = false,
    pillHeight: Dp = if (compact) 36.dp else 40.dp,
    fontSize: TextUnit = if (compact) 13.5.sp else 15.sp,
    iconSize: Dp = if (compact) 19.dp else 21.dp,
    horizontalPadding: Dp = if (iconOnly) 8.dp else if (compact) 8.dp else 10.dp,
) {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    val tier = LocalAuraVisualTier.current
    var rawFocused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(rawFocused)
    val shape = RoundedCornerShape(7.dp)

    val label = when {
        radioActive -> "电台已开启"
        radioLoading -> "准备中…"
        else -> "极光电台"
    }
    val resolvedState = when {
        radioLoading && !radioActive -> radioStatus.ifBlank { "准备中" }
        radioActive -> radioStatus.ifBlank { if (radioLoading) "续曲中" else "正在自动续曲" }
        else -> radioStatus.takeIf { it.isNotBlank() }
    }

    val bgColor = when {
        visualFocused -> c.lift
        radioActive -> c.accent.copy(alpha = if (c.isLight) 0.08f else 0.10f)
        else -> Color.Transparent
    }
    val inkColor = when {
        radioActive -> c.accent
        visualFocused -> c.foreground
        else -> c.foreground.copy(alpha = 0.90f)
    }
    val iconColor = when {
        radioActive -> c.accent
        visualFocused -> c.foreground
        else -> c.foreground.copy(alpha = 0.86f)
    }

    val loadingPulseAlpha = if (radioLoading && !radioActive) {
        if (motion && tier != AuraVisualTier.Lite) {
            val transition = rememberInfiniteTransition(label = "home radio loading")
            val animated by transition.animateFloat(
                initialValue = 1f,
                targetValue = 0.40f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 760, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "home radio icon alpha",
            )
            animated
        } else {
            0.70f
        }
    } else {
        1f
    }

    Box(
        modifier = modifier
            .onFocusChanged { rawFocused = it.isFocused }
            .auraFocus(shape = shape, scale = 1f, ring = c.focus)
            .heightIn(min = pillHeight)
            .then(if (iconOnly) Modifier.widthIn(min = 40.dp) else Modifier)
            .clip(shape)
            .background(bgColor)
            .semantics {
                contentDescription = "极光电台"
                resolvedState?.let { stateDescription = it }
                if (radioActive) selected = true
            }
            .tvClickable(onClick = onClick, onLongPress = onLongPress, role = Role.Button)
            .padding(
                horizontal = horizontalPadding,
                vertical = if (compact) 6.dp else 8.dp,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (iconOnly) 0.dp else if (compact) 6.dp else 7.dp),
        ) {
            Glyph(
                kind = "radio",
                modifier = Modifier
                    .size(iconSize)
                    .graphicsLayer { alpha = loadingPulseAlpha },
                color = iconColor,
            )
            if (!iconOnly) {
                Text(
                    text = label,
                    color = inkColor,
                    fontFamily = FontFamily.SansSerif,
                    fontSize = fontSize,
                    fontWeight = if (radioActive || visualFocused) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
