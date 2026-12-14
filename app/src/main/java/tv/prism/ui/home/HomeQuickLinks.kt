package tv.prism.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.rememberVisualFocusActive
import tv.prism.ui.widgets.tvClickable

internal data class HomeQuickLinkItem(
    val id: String,
    val icon: String,
    val title: String,
    val subtitle: String,
    val stateDesc: String? = null,
    val onClick: () -> Unit,
    val onLongPress: (() -> Unit)? = null,
)

/**
 * Room-04 4 borderless quick-entry shortcuts (`home4.png` / `disc4.png` / `phonestage.png`).
 * - Zero card borders or background capsules at rest; `c.accent` icon + crisp 2-line copy.
 * - On `viewport.isShortHeight` (Car strip / split), collapses to a compact single-line strip
 *   so Screen 1 cleanly hosts Hero + 4 quick links without crowding the shelf below.
 * - On `viewport.isCompactWidth` (Phone portrait), arranges into a balanced 2x2 grid.
 */
@Composable
internal fun HomeQuickLinksBar(
    items: List<HomeQuickLinkItem>,
    radioAnchor: FocusAnchor,
    hotChartFocus: FocusRequester,
    extraFocusRequesters: List<FocusRequester>,
    upTarget: () -> FocusRequester?,
    onDown: () -> Boolean,
    onItemFocused: (FocusRequester) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    val viewport = LocalPrismViewport.current
    val isShort = viewport.isShortHeight
    val isPhone = viewport.isCompactWidth

    fun requesterFor(index: Int): FocusRequester = when (index) {
        0 -> radioAnchor.requester
        1 -> hotChartFocus
        else -> extraFocusRequesters.getOrElse(index - 2) { FocusRequester.Default }
    }

    fun modifierFor(index: Int, total: Int, twoByTwo: Boolean): Modifier {
        val requester = requesterFor(index)
        val anchorMod = if (index == 0) Modifier.focusAnchor(radioAnchor) else Modifier.focusRequester(requester)
        return anchorMod
            .onFocusChanged { if (it.isFocused) onItemFocused(requester) }
            .focusProperties {
                if (twoByTwo) {
                    val row = index / 2
                    val col = index % 2
                    left = if (col > 0) requesterFor(index - 1) else FocusRequester.Cancel
                    right = if (col == 0 && index + 1 < total) requesterFor(index + 1) else FocusRequester.Cancel
                    if (row == 0) {
                        upTarget()?.let { up = it }
                        if (index + 2 < total) down = requesterFor(index + 2)
                    } else {
                        up = requesterFor(index - 2)
                    }
                } else {
                    left = if (index > 0) requesterFor(index - 1) else FocusRequester.Cancel
                    right = if (index + 1 < total) requesterFor(index + 1) else FocusRequester.Cancel
                    upTarget()?.let { up = it }
                }
            }
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.DirectionDown -> {
                        if (twoByTwo && index < 2 && index + 2 < total) {
                            runCatching { requesterFor(index + 2).requestFocus() }.getOrDefault(false)
                        } else {
                            onDown()
                        }
                    }
                    Key.DirectionUp -> {
                        if (twoByTwo && index >= 2) {
                            runCatching { requesterFor(index - 2).requestFocus() }.getOrDefault(false)
                        } else {
                            upTarget()?.let { runCatching { it.requestFocus() }.getOrDefault(false) } ?: false
                        }
                    }
                    else -> false
                }
            }
    }

    if (isPhone && items.size >= 4) {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                QuickLinkCell(
                    item = items[0],
                    singleLine = false,
                    compact = true,
                    modifier = Modifier.weight(1f).then(modifierFor(0, items.size, twoByTwo = true)),
                )
                QuickLinkCell(
                    item = items[1],
                    singleLine = false,
                    compact = true,
                    modifier = Modifier.weight(1f).then(modifierFor(1, items.size, twoByTwo = true)),
                )
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                QuickLinkCell(
                    item = items[2],
                    singleLine = false,
                    compact = true,
                    modifier = Modifier.weight(1f).then(modifierFor(2, items.size, twoByTwo = true)),
                )
                QuickLinkCell(
                    item = items[3],
                    singleLine = false,
                    compact = true,
                    modifier = Modifier.weight(1f).then(modifierFor(3, items.size, twoByTwo = true)),
                )
            }
        }
    } else {
        Row(
            modifier = modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(if (isShort) 6.dp else 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEachIndexed { index, item ->
                QuickLinkCell(
                    item = item,
                    singleLine = isShort,
                    compact = isShort || !viewport.isExpandedWidth,
                    modifier = Modifier.weight(1f).then(modifierFor(index, items.size, twoByTwo = false)),
                )
            }
        }
    }
}

@Composable
private fun QuickLinkCell(
    item: HomeQuickLinkItem,
    singleLine: Boolean,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    var rawFocused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(rawFocused)
    val shape = RoundedCornerShape(10.dp)

    Row(
        modifier = modifier
            .heightIn(min = if (singleLine) 34.dp else if (compact) 44.dp else 48.dp)
            .onFocusChanged { rawFocused = it.isFocused }
            .auraFocus(shape = shape, scale = 1f)
            .clip(shape)
            .background(if (visualFocused) c.lift else Color.Transparent)
            .semantics {
                item.stateDesc?.let { stateDescription = it }
            }
            .tvClickable(onClick = item.onClick, onLongPress = item.onLongPress, role = Role.Button)
            .padding(
                horizontal = if (singleLine) 6.dp else 6.dp,
                vertical = if (singleLine) 5.dp else 6.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (singleLine) 7.dp else 10.dp),
    ) {
        Glyph(
            kind = item.icon,
            modifier = Modifier.size(if (singleLine) 16.dp else if (compact) 19.dp else 22.dp),
            color = c.accent,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(if (singleLine) 0.dp else 2.dp),
        ) {
            Text(
                text = item.title,
                color = if (visualFocused) c.foreground else c.foreground.copy(alpha = 0.94f),
                fontSize = if (singleLine) 12.5.sp else if (compact) 13.5.sp else 14.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!singleLine && item.subtitle.isNotBlank()) {
                Text(
                    text = item.subtitle,
                    color = c.muted,
                    fontSize = if (compact) 11.sp else 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
