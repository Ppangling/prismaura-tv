package tv.prism.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import tv.prism.ui.PrismViewport

/**
 * 47:53 side-by-side stage for ultra-wide short landscape viewports (e.g. 960×300dp 8:3 car strip):
 * reuses the exact [HomeHeroSection], [HomeShelfSwitcherRow], and [HomeShelfHorizontalStrip] slots
 * without duplicating rendering or state logic, letting the switcher bar + 3 full shelf cards appear
 * above the fold beside the hero.
 */
internal val HOME_SHORT_WIDE_GAP: Dp = 20.dp
internal const val HOME_SHORT_WIDE_HERO_WEIGHT: Float = 0.47f
internal const val HOME_SHORT_WIDE_SHELF_WEIGHT: Float = 0.53f

internal fun homeShortWideShelfWidth(pageBodyWidth: Dp): Dp =
    ((pageBodyWidth - HOME_SHORT_WIDE_GAP) * HOME_SHORT_WIDE_SHELF_WEIGHT).coerceAtLeast(240.dp)

/**
 * Caps square card size inside [HomeShortWideStage] so the switcher row + square cover + 2-line
 * caption fit completely inside the visible short-landscape viewport without vertical clipping.
 */
internal fun homeShortWideMaxTileWidth(viewport: PrismViewport): Dp {
    val availBodyH = (viewport.availableHeight - viewport.pagePaddingY * 2 - 46.dp).coerceAtLeast(156.dp)
    val verticalOverhead = 54.dp + (38.dp * viewport.fontScale)
    return (availBodyH - verticalOverhead).coerceIn(86.dp, 136.dp)
}

@Composable
internal fun HomeShortWideStage(
    hero: @Composable () -> Unit,
    shelfSwitcher: @Composable () -> Unit,
    shelfStrip: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(HOME_SHORT_WIDE_GAP),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.weight(HOME_SHORT_WIDE_HERO_WEIGHT),
            contentAlignment = Alignment.CenterStart,
        ) {
            hero()
        }
        Column(
            modifier = Modifier.weight(HOME_SHORT_WIDE_SHELF_WEIGHT),
            verticalArrangement = Arrangement.Center,
        ) {
            shelfSwitcher()
            shelfStrip()
        }
    }
}
