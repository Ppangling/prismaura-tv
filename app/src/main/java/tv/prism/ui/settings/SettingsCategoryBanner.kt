package tv.prism.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.ui.currentPrismViewport
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.VinylTurntableBanner
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.tvClickable

/**
 * Editorial Room-04 studio header for Settings categories.
 *
 * - On TV, Tablet, Landscape Car, and Sources page: renders Wave 1's tactile [VinylTurntableBanner]
 *   with pure-Canvas grooved vinyl platter & tonearm, collapsing non-essential subtitle copy on
 *   short car viewports (`viewport.isShortHeight`) so primary actions and rows stay above the fold.
 * - When [compactEditorialFallback] is true on narrow/stacked viewports (e.g. split-screen Appearance
 *   cards), renders a restrained editorial title bar instead of a tall banner so interactive cards
 *   remain immediately visible.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsCategoryBanner(
    title: String,
    subtitle: String = "",
    modifier: Modifier = Modifier,
    warmVinyl: Boolean = false,
    hideSubtitleOnShort: Boolean = false,
    compactEditorialFallback: Boolean = false,
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    val viewport = currentPrismViewport()
    val effectiveSubtitle = if (hideSubtitleOnShort && viewport.isShortHeight) "" else subtitle

    if (compactEditorialFallback) {
        Column(
            modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = title,
                color = c.foreground,
                fontSize = 20.sp,
                lineHeight = 25.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (effectiveSubtitle.isNotBlank()) {
                Text(
                    text = effectiveSubtitle,
                    color = c.muted,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                Modifier
                    .padding(top = 6.dp)
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(c.line),
            )
        }
        return
    }

    val bannerMinHeight = when {
        viewport.isShortHeight && actions == null -> 82.dp
        viewport.isShortHeight -> 104.dp
        actions == null && viewport.isCompactWidth -> 92.dp
        actions == null -> 112.dp
        else -> 148.dp
    }

    VinylTurntableBanner(
        title = title,
        subtitle = effectiveSubtitle,
        modifier = modifier.heightIn(min = bannerMinHeight),
        warmVinyl = warmVinyl,
        actions = {
            if (actions != null) {
                if (viewport.isCompactWidth) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            content = actions,
                        )
                    }
                } else {
                    actions()
                }
            }
        },
    )
}

/**
 * Room-04 studio banner pill action designed for the dark warm/slate [VinylTurntableBanner] canvas.
 * Includes `.keepFocusVisible()` internally — callers must NOT stack `.keepFocusVisible()` again.
 */
@Composable
internal fun StudioBannerButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    icon: String? = null,
    enabled: Boolean = true,
    compact: Boolean = false,
) {
    val c = LocalPrismColors.current
    val shape = RoundedCornerShape(999.dp)
    val bg = if (primary) c.accent else Color(0x28FFFFFF)
    val ink = if (primary) c.onAccent else Color.White
    val focusRing = if (primary) Color.White else c.accent

    Box(
        modifier
            .heightIn(min = if (compact) 36.dp else 40.dp)
            .keepFocusVisible()
            .auraFocus(shape = shape, scale = 1f, ring = focusRing)
            .alpha(if (enabled) 1f else 0.44f)
            .clip(shape)
            .background(bg)
            .tvClickable(onClick = { if (enabled) onClick() }, role = Role.Button)
            .semantics { if (!enabled) disabled() }
            .padding(
                horizontal = if (compact) 13.dp else 16.dp,
                vertical = if (compact) 7.dp else 9.dp,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Glyph(icon, Modifier.size(if (compact) 15.dp else 16.dp), ink)
            }
            Text(
                text = label,
                color = ink,
                fontSize = if (compact) 13.5.sp else 14.5.sp,
                fontWeight = if (primary) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
