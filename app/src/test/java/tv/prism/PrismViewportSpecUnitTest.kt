package tv.prism

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.prism.ui.PrismHeightClass
import tv.prism.ui.PrismShellChromeMode
import tv.prism.ui.PrismSupportTier
import tv.prism.ui.PrismWidthClass
import tv.prism.ui.computePrismViewport

class PrismViewportSpecUnitTest {

    @Test
    fun canonicalSixViewportsMatchUiSpecTiersAndChromeTopology() {
        // 1. TV Standard (960x540 @ 1.0x) -> L1, Expanded x Medium, TopRail
        val tv = computePrismViewport(
            windowWidth = 960.dp,
            windowHeight = 540.dp,
            fontScale = 1.0f,
            isTv = true,
            isHandset = false,
            touchFirst = false,
        )
        assertEquals(PrismSupportTier.L1, tv.supportTier)
        assertEquals(PrismWidthClass.Expanded, tv.widthClass)
        assertEquals(PrismHeightClass.Medium, tv.heightClass)
        assertEquals(PrismShellChromeMode.TopRail, tv.shellChromeMode)
        assertTrue(tv.isExpandedWidth)
        assertTrue(tv.isTwoColumnSettingsCapable)
        assertTrue(tv.isTwoColumnHomeHeroCapable)
        assertTrue(tv.canDockSideSheet)
        assertFalse(tv.isCompactBody)
        assertFalse(tv.isShortHeight)

        // 2. Mainstream 16:9 / 16:10 Full-Screen Car Head-Unit (1024x540 @ 1.0x) -> L1, Expanded x Medium, TopRail
        val fullCar = computePrismViewport(
            windowWidth = 1024.dp,
            windowHeight = 540.dp,
            fontScale = 1.0f,
            isTv = false,
            isHandset = false,
            touchFirst = true,
        )
        assertEquals(PrismSupportTier.L1, fullCar.supportTier)
        assertEquals(PrismWidthClass.Expanded, fullCar.widthClass)
        assertEquals(PrismHeightClass.Medium, fullCar.heightClass)
        assertEquals(PrismShellChromeMode.TopRail, fullCar.shellChromeMode)
        assertTrue(fullCar.isTwoColumnSettingsCapable)

        // 3. Mainstream Portrait Phone (360x640 @ 1.0x) -> L1, Compact x Expanded, HandsetBottomDock
        val phone = computePrismViewport(
            windowWidth = 360.dp,
            windowHeight = 640.dp,
            fontScale = 1.0f,
            isTv = false,
            isHandset = true,
            touchFirst = true,
        )
        assertEquals(PrismSupportTier.L1, phone.supportTier)
        assertEquals(PrismWidthClass.Compact, phone.widthClass)
        assertEquals(PrismHeightClass.Expanded, phone.heightClass)
        assertEquals(PrismShellChromeMode.HandsetBottomDock, phone.shellChromeMode)
        assertTrue(phone.isCompactWidth)
        assertTrue(phone.isCompactBody)
        assertTrue(phone.isPortrait)
        assertFalse(phone.isTwoColumnSettingsCapable)

        // 4. Car 1/2 Split-Screen (540x300 @ 1.0x) -> L2, Medium x Short, TopRail
        val carSplit = computePrismViewport(
            windowWidth = 540.dp,
            windowHeight = 300.dp,
            fontScale = 1.0f,
            isTv = false,
            isHandset = false,
            touchFirst = true,
        )
        assertEquals(PrismSupportTier.L2, carSplit.supportTier)
        assertEquals(PrismWidthClass.Medium, carSplit.widthClass)
        assertEquals(PrismHeightClass.Short, carSplit.heightClass)
        assertEquals(PrismShellChromeMode.TopRail, carSplit.shellChromeMode)
        assertTrue(carSplit.isShortHeight)
        assertTrue(carSplit.isUltraShortHeight)
        assertTrue(carSplit.isCompactBody)
        assertFalse(carSplit.isTwoColumnHomeHeroCapable)

        val medium600 = computePrismViewport(windowWidth = 600.dp, windowHeight = 540.dp)
        assertTrue(medium600.isTwoColumnSettingsCapable)
        assertFalse(medium600.isTwoColumnHomeHeroCapable)

        // 5. 8:3 Ultra-Wide Strip Car Screen (960x300 @ 1.0x) -> L2, Expanded x Short, TopRail
        val carStrip = computePrismViewport(
            windowWidth = 960.dp,
            windowHeight = 300.dp,
            fontScale = 1.0f,
            isTv = false,
            isHandset = false,
            touchFirst = true,
        )
        assertEquals(PrismSupportTier.L2, carStrip.supportTier)
        assertEquals(PrismWidthClass.Expanded, carStrip.widthClass)
        assertEquals(PrismHeightClass.Short, carStrip.heightClass)
        assertEquals(PrismShellChromeMode.TopRail, carStrip.shellChromeMode)
        assertTrue(carStrip.isShortHeight)
        assertTrue(carStrip.isTwoColumnSettingsCapable)

        // 6. Small Phone + Large Font (320x480 @ 1.25x) -> L2, Compact x Medium, HandsetBottomDock
        val smallLargeFont = computePrismViewport(
            windowWidth = 320.dp,
            windowHeight = 480.dp,
            fontScale = 1.25f,
            isTv = false,
            isHandset = true,
            touchFirst = true,
        )
        assertEquals(PrismSupportTier.L2, smallLargeFont.supportTier)
        assertEquals(PrismWidthClass.Compact, smallLargeFont.widthClass)
        assertEquals(PrismHeightClass.Medium, smallLargeFont.heightClass)
        assertEquals(PrismShellChromeMode.HandsetBottomDock, smallLargeFont.shellChromeMode)
        assertTrue(smallLargeFont.isUltraNarrowWidth)
        assertTrue(smallLargeFont.isUltraTightBody)
        assertTrue(smallLargeFont.isLargeFont)
    }

    @Test
    fun foldableOrTabletPortraitSplitUsesBottomDockAndL3RejectsMicroPiP() {
        val tabletSplitPortrait = computePrismViewport(
            windowWidth = 400.dp,
            windowHeight = 800.dp,
            isTv = false,
            isHandset = false,
            touchFirst = true,
        )
        assertEquals(PrismSupportTier.L1, tabletSplitPortrait.supportTier)
        assertEquals(PrismShellChromeMode.HandsetBottomDock, tabletSplitPortrait.shellChromeMode)

        val microPip = computePrismViewport(
            windowWidth = 260.dp,
            windowHeight = 200.dp,
            isTv = false,
            isHandset = true,
        )
        assertEquals(PrismSupportTier.L3, microPip.supportTier)

        val extremeMagnification = computePrismViewport(
            windowWidth = 360.dp,
            windowHeight = 640.dp,
            fontScale = 1.45f,
            isTv = false,
            isHandset = true,
        )
        assertEquals(PrismSupportTier.L3, extremeMagnification.supportTier)
    }

    @Test
    fun imeCollapseFollowsGlobalShortHeightRuleExceptOnTv() {
        val carImeOpen = computePrismViewport(
            windowWidth = 540.dp,
            windowHeight = 300.dp,
            availableHeight = 160.dp,
            imeOpen = true,
            isTv = false,
            isHandset = false,
            touchFirst = true,
        )
        assertTrue(carImeOpen.shouldCollapseShellChromeForIme)

        val phoneNormalImeOpen = computePrismViewport(
            windowWidth = 390.dp,
            windowHeight = 844.dp,
            availableHeight = 480.dp,
            imeOpen = true,
            isTv = false,
            isHandset = true,
            touchFirst = true,
        )
        assertFalse(phoneNormalImeOpen.shouldCollapseShellChromeForIme)

        val phoneShortImeOpen = computePrismViewport(
            windowWidth = 360.dp,
            windowHeight = 640.dp,
            availableHeight = 310.dp,
            imeOpen = true,
            isTv = false,
            isHandset = true,
            touchFirst = true,
        )
        assertTrue(phoneShortImeOpen.shouldCollapseShellChromeForIme)

        val tvImeOpen = computePrismViewport(
            windowWidth = 960.dp,
            windowHeight = 540.dp,
            availableHeight = 280.dp,
            imeOpen = true,
            isTv = true,
        )
        assertFalse(tvImeOpen.shouldCollapseShellChromeForIme)
    }
}
