package tv.prism.ui

import android.view.ViewTreeObserver
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import tv.prism.ui.widgets.LocalPageBodyWidth

/**
 * Horizontal viewport buckets aligned with [docs/UI_SPEC.md].
 */
enum class PrismWidthClass {
    /** < 480.dp: Portrait phones and narrow 1/3 split strips. */
    Compact,

    /** 480.dp..<840.dp: Car 1/2 split-screen (540dp), small portrait tablets, compact landscape phones. */
    Medium,

    /** >= 840.dp: TV (960dp), mainstream full-screen 16:9 & 16:10 Car Head-Units (~1024dp), landscape tablets. */
    Expanded,
}

/**
 * Vertical available-height buckets (evaluated after safe insets and active IME inset).
 */
enum class PrismHeightClass {
    /** < 380.dp: 8:3 ultra-wide strip Car screens (300dp), Car split-screen (300dp), or post-IME short viewports. */
    Short,

    /** 380.dp..<600.dp: TV (540dp), full-screen Car Head-Units (540dp), landscape phones (393dp), 4" phones (480dp). */
    Medium,

    /** >= 600.dp: Mainstream portrait phones (640-932dp), portrait tablets, and rotating portrait Car displays. */
    Expanded,
}

/**
 * 3-tier viewport geometry SLA defined in [docs/UI_SPEC.md].
 * Determined strictly from logical dp geometry + fontScale, never from device marketing names.
 */
enum class PrismSupportTier {
    /** Core pixel-perfect tier: Landscape Spacious (>=840x480dp) or Portrait Mainstream (>=360x640dp) at <=1.15x fontScale. */
    L1,

    /** Compatible functional tier: >=320x280dp and <=1.30x fontScale outside L1 (Car strip/split, landscape phone, 320dp/1.25x). */
    L2,

    /** Out-of-scope extreme micro PiP (<320x280dp) or >1.30x magnification: crash-safe floor only. */
    L3,
}

/**
 * Top-level shell navigation chrome topology.
 */
enum class PrismShellChromeMode {
    /** Top navigation rail + floating bottom-start mini player (TV, Car full/split, Tablet, Landscape Phone). */
    TopRail,

    /** Top page title bar + bottom docked mini player + 5-tab bottom bar (Portrait Handset < 540dp). */
    HandsetBottomDock,
}

fun classifyPrismWidth(width: Dp): PrismWidthClass = when {
    width < 480.dp -> PrismWidthClass.Compact
    width < 840.dp -> PrismWidthClass.Medium
    else -> PrismWidthClass.Expanded
}

fun classifyPrismHeight(height: Dp): PrismHeightClass = when {
    height < 380.dp -> PrismHeightClass.Short
    height < 600.dp -> PrismHeightClass.Medium
    else -> PrismHeightClass.Expanded
}

fun classifyPrismSupportTier(
    windowWidth: Dp,
    windowHeight: Dp,
    fontScale: Float = 1f,
): PrismSupportTier {
    if (windowWidth < 320.dp || windowHeight < 280.dp || fontScale > 1.305f) {
        return PrismSupportTier.L3
    }
    val landscapeSpacious = windowWidth >= 840.dp && windowHeight >= 480.dp
    val portraitMainstream = windowWidth >= 360.dp && windowHeight >= 640.dp
    if (fontScale <= 1.155f && (landscapeSpacious || portraitMainstream)) {
        return PrismSupportTier.L1
    }
    return PrismSupportTier.L2
}

/**
 * Single source of truth for viewport geometry and semantic layout tokens.
 * Provided at the root of [PrismApp] and refined per-window in [tv.prism.ui.widgets.PrismDialog]
 * without using `SubcomposeLayout` / `BoxWithConstraints` inside intrinsic-measured subtrees.
 */
@Immutable
data class PrismViewport(
    val windowWidth: Dp = 960.dp,
    val windowHeight: Dp = 540.dp,
    val availableHeight: Dp = windowHeight,
    val pageBodyWidth: Dp = 864.dp,
    val pagePaddingX: Dp = 48.dp,
    val pagePaddingY: Dp = 20.dp,
    val fontScale: Float = 1f,
    val imeOpen: Boolean = false,
    val shellChromeMode: PrismShellChromeMode = PrismShellChromeMode.TopRail,
    val isTv: Boolean = true,
) {
    val playerTouchTarget: Dp get() = 48.dp
    val playerTouchPlay: Dp get() = 56.dp
    val playerTouchRail: Dp get() = 40.dp

    val widthClass: PrismWidthClass
        get() = classifyPrismWidth(windowWidth)

    val heightClass: PrismHeightClass
        get() = classifyPrismHeight(availableHeight)

    val supportTier: PrismSupportTier
        get() = classifyPrismSupportTier(windowWidth, windowHeight, fontScale)

    // --- Semantic Width Tokens (replace scattered magic dp thresholds) ---

    /** >= 840.dp: Full desktop/TV/full-screen Car spacious horizontal layout. */
    val isExpandedWidth: Boolean
        get() = windowWidth >= 840.dp

    /** < 480.dp: Compact window width for dialogs, overlays, and full-bleed stages. */
    val isCompactWidth: Boolean
        get() = windowWidth < 480.dp

    /** < 360.dp: 320dp legacy handset or narrow 1/3 split-screen window. */
    val isUltraNarrowWidth: Boolean
        get() = windowWidth < 360.dp

    /** < 540.dp page body width: compact search input + underline tabs, single-column headers/cards. */
    val isCompactBody: Boolean
        get() = pageBodyWidth < 540.dp

    /** < 420.dp page body width: tightened chip/tab horizontal paddings and compact metadata badges. */
    val isTightBody: Boolean
        get() = pageBodyWidth < 420.dp

    /** < 340.dp page body width (~320dp window): fold optional secondary badges to protect primary labels. */
    val isUltraTightBody: Boolean
        get() = pageBodyWidth < 340.dp

    /** >= 560.dp page body width: enough room for Settings left rail + right detail pane side-by-side. */
    val isTwoColumnSettingsCapable: Boolean
        get() = pageBodyWidth >= 560.dp

    /** >= 600.dp page body width: enough room for Home PrismHero + 2-card side rail without squeezing Hero < 300.dp. */
    val isTwoColumnHomeHeroCapable: Boolean
        get() = pageBodyWidth >= 600.dp

    /** >= 760.dp window width: enough room to dock side drawers (e.g., Queue) without suffocating the stage. */
    val canDockSideSheet: Boolean
        get() = windowWidth >= 760.dp

    /** Home shelf card columns: portrait 2/3/5, landscape 4/6/7/8 (TV 960dp = 7). */
    val homeShelfColumns: Int
        get() = when {
            isPortrait && windowWidth < 355.dp -> 2
            isPortrait && windowWidth < 680.dp -> 3
            isPortrait -> 5
            windowWidth > 1100.dp -> 8
            windowWidth >= 940.dp -> 7
            windowWidth >= 800.dp -> 6
            else -> 4
        }

    /** Gap between home shelf cards. */
    val homeShelfGap: Dp
        get() = when {
            isPortrait && isCompactWidth -> 12.dp
            windowWidth >= 1200.dp -> 20.dp
            windowWidth >= 800.dp -> 16.dp
            else -> 12.dp
        }

    /** < 600.dp window width: shell mini player drops prev/center lyric and keeps play + next/queue only. */
    val isNarrowMiniTransport: Boolean
        get() = windowWidth < 600.dp

    /** >= 420.dp window width: handset docked mini player has room for a previous button. */
    val canShowDockedMiniPrevious: Boolean
        get() = windowWidth >= 420.dp

    /** >= 380.dp window width: handset docked mini player can show queue alongside next. */
    val canShowDockedMiniQueueWithNext: Boolean
        get() = windowWidth >= 380.dp

    /** < 660.dp window width: Home hero player button collapses to icon-only. */
    val isIconOnlyHeroPlayer: Boolean
        get() = windowWidth < 660.dp

    /** Wide but height-limited landscape (e.g. 16:9 car / tablet landscape): tighten Home hero rhythm. */
    val isTightWideLandscape: Boolean
        get() = !isPortrait && availableHeight <= 560.dp && pageBodyWidth > 900.dp

    /** < 720.dp window width: album/artist detail header actions fold to compact pills. */
    val isCompactDetailActions: Boolean
        get() = windowWidth < 720.dp

    /** < 760.dp window width: album detail header uses the medium cover/type scale. */
    val isMediumDetailHeader: Boolean
        get() = windowWidth < 760.dp

    /** Spacious wide landscape (>= 760dp width, non-short): artist detail uses full-height left portrait + right works split. */
    val isArtistWideSplitCapable: Boolean
        get() = !isPortrait && !isCompactBody && !isShortHeight && windowWidth >= 760.dp

    /** Short wide landscape (e.g. 540x300 car 1/2 split or 960x300 strip): player menu uses left transport + right 2x2 quick actions. */
    val isCarSplitMenuCapable: Boolean
        get() = isShortHeight && windowWidth >= 480.dp

    // Keep recommended playlists and all three chart titles visible above the TV mini player.
    val compactDiscoveryShelves: Boolean
        get() = isExpandedWidth && heightClass == PrismHeightClass.Medium

    // --- Semantic Height & IME Tokens ---

    /** < 380.dp available height: 8:3 strip Car screens, Car 1/2 split, or IME-compressed height. */
    val isShortHeight: Boolean
        get() = availableHeight < 380.dp

    /** < 330.dp available height: 300dp ultra-short strip/split height requiring minimal vertical chrome. */
    val isUltraShortHeight: Boolean
        get() = availableHeight < 330.dp

    /** < 440.dp available height: compact vertical stage rhythm for Fullscreen Player, Immersion, Gallery, and MV. */
    val isCompactStageHeight: Boolean
        get() = availableHeight < 440.dp

    /** Portrait aspect where vertical stacking is preferred over side-by-side split stages. */
    val isPortrait: Boolean
        get() = windowHeight > windowWidth

    /** Accessibility enlarged font scale (>= 1.15x). */
    val isLargeFont: Boolean
        get() = fontScale >= 1.15f

    /**
     * Global Shell IME rule (Invariant 5): collapse outer top rail / title bar and bottom mini-player / nav dock
     * whenever the soft keyboard leaves insufficient vertical height for the active input + suggestions.
     */
    val shouldCollapseShellChromeForIme: Boolean
        get() {
            if (isTv) return false
            val threshold = if (shellChromeMode == PrismShellChromeMode.HandsetBottomDock) 340.dp else 320.dp
            return (imeOpen && availableHeight < threshold) || availableHeight < 220.dp
        }
}

private val DefaultPrismViewport = computePrismViewport(
    windowWidth = 960.dp,
    windowHeight = 540.dp,
    isTv = true,
)

val LocalPrismViewport = compositionLocalOf { DefaultPrismViewport }

/**
 * Resolves the active [PrismViewport], seamlessly reconciling standalone component previews/tests
 * that override [LocalPageBodyWidth] or [LocalDeviceProfile] without mounting [PrismApp].
 */
@Composable
fun currentPrismViewport(): PrismViewport {
    val vp = LocalPrismViewport.current
    if (vp !== DefaultPrismViewport) return vp
    val bodyWidth = LocalPageBodyWidth.current
    val profile = LocalDeviceProfile.current
    val fontScale = LocalDensity.current.fontScale
    if (bodyWidth == 960.dp && profile.isTv && fontScale == 1f) return vp
    val inferredWindowWidth = when {
        bodyWidth == 960.dp -> 960.dp
        bodyWidth < 412.dp -> bodyWidth + 28.dp
        bodyWidth < 640.dp -> bodyWidth + 40.dp
        else -> bodyWidth + 64.dp
    }
    val computed = computePrismViewport(
        windowWidth = inferredWindowWidth,
        windowHeight = vp.windowHeight,
        availableHeight = vp.availableHeight,
        fontScale = fontScale,
        isTv = profile.isTv,
        isHandset = profile.isHandset,
        touchFirst = profile.touchFirst,
    )
    return if (bodyWidth == 960.dp) computed else computed.copy(pageBodyWidth = bodyWidth)
}

/**
 * Pure factory computing standardized shell padding, body width, and chrome topology from safe window dimensions.
 */
fun computePrismViewport(
    windowWidth: Dp,
    windowHeight: Dp,
    availableHeight: Dp = windowHeight,
    defaultPagePaddingX: Dp = 48.dp,
    fontScale: Float = 1f,
    imeOpen: Boolean = false,
    isTv: Boolean = true,
    isHandset: Boolean = false,
    touchFirst: Boolean = isHandset,
): PrismViewport {
    val safeWidth = windowWidth.coerceAtLeast(0.dp)
    val safeHeight = windowHeight.coerceAtLeast(0.dp)
    val safeAvailHeight = availableHeight.coerceAtLeast(0.dp)
    val padX = when {
        safeWidth < 440.dp -> 14.dp
        safeWidth < 680.dp -> 20.dp
        else -> defaultPagePaddingX
    }
    val padY = if (safeWidth < 440.dp) 12.dp else 20.dp
    val bodyWidth = (safeWidth - padX * 2).coerceAtLeast(240.dp)
    val useBottomDock = !isTv && safeWidth < 540.dp &&
        (isHandset || (touchFirst && safeHeight > safeWidth))
    val chromeMode = if (useBottomDock) {
        PrismShellChromeMode.HandsetBottomDock
    } else {
        PrismShellChromeMode.TopRail
    }
    return PrismViewport(
        windowWidth = safeWidth,
        windowHeight = safeHeight,
        availableHeight = safeAvailHeight,
        pageBodyWidth = bodyWidth,
        pagePaddingX = padX,
        pagePaddingY = padY,
        fontScale = fontScale.coerceAtLeast(0.5f),
        imeOpen = imeOpen,
        shellChromeMode = chromeMode,
        isTv = isTv,
    )
}

/**
 * Orthogonal Input Modality Query (Invariant 1):
 * Returns `true` ONLY when the user is currently interacting via touch (not D-pad, rotary knob, or hardware keyboard).
 *
 * Observes [ViewTreeObserver.OnTouchModeChangeListener] so Android view touch-mode transitions trigger immediate
 * Compose recomposition alongside [LocalInputModeManager].
 */
@Composable
fun rememberInTouchMode(): Boolean {
    val profile = LocalDeviceProfile.current
    val view = LocalView.current
    val inputMode = LocalInputModeManager.current
    var viewInTouchMode by remember(view) { mutableStateOf(view.isInTouchMode) }
    if (viewInTouchMode != view.isInTouchMode) {
        viewInTouchMode = view.isInTouchMode
    }
    DisposableEffect(view) {
        val listener = ViewTreeObserver.OnTouchModeChangeListener { isTouch ->
            viewInTouchMode = isTouch
        }
        val observer = view.viewTreeObserver
        observer.addOnTouchModeChangeListener(listener)
        onDispose {
            if (observer.isAlive) {
                observer.removeOnTouchModeChangeListener(listener)
            } else {
                view.viewTreeObserver.removeOnTouchModeChangeListener(listener)
            }
        }
    }
    return viewInTouchMode || (profile.touchFirst && inputMode.inputMode == InputMode.Touch)
}

/**
 * Returns `true` when programmatic initial focus (`FocusRequester.requestFocus()`) should be requested
 * on page/dialog entry without stealing touch state or showing unwanted focus rings on touch screens.
 */
@Composable
fun rememberShouldAutoFocus(): Boolean = !rememberInTouchMode()
