package tv.prism.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tv.prism.ui.widgets.AuraBrand
import tv.prism.ui.widgets.AuraClock
import tv.prism.ui.widgets.AuraRemotePill
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismNav

/**
 * Quiet window before mounting a previewed tab while browsing the top bar.
 * Kept above fast human remote tapping (~115–170ms/click) so rapid sweeps skip
 * intermediate pages, and combined with underline-settle gating so page composition
 * never collides with a moving underline.
 */
private const val TAB_PREVIEW_QUIET_MS = 190L

private val TabUnderlineSpring = spring(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = 2800f,
    visibilityThreshold = Offset(0.5f, 0.5f),
)

private class TopNavPreviewController {
    var navBarFocused: Boolean = false
    var pendingTab: String? = null
    var previewJob: Job? = null

    fun clear() {
        previewJob?.cancel()
        previewJob = null
        pendingTab = null
    }
}

@Composable
internal fun TopNavigation(
    page: String,
    navTabs: List<Pair<String, FocusRequester>>,
    pageEntryFocus: () -> FocusAnchor?,
    onPreviewPage: (String) -> Unit,
    onEnterPage: (String) -> Unit,
    onNavFocusChanged: (Boolean) -> Unit,
    onOpenPhone: (FocusRequester) -> Unit,
    restoreHomeOnDown: Boolean,
    onReenterBody: () -> Unit = {},
    onCancelBodyFocus: () -> Unit = {},
    partyMode: Boolean = false,
    overHeroArtwork: Boolean = false,
) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val motion = LocalAuraMotion.current
    val density = LocalDensity.current
    val viewport = currentPrismViewport()
    val bodyWidth = viewport.pageBodyWidth
    val compact = !viewport.isExpandedWidth
    val dotDiameterPx = with(density) { (if (compact) 4.dp else 4.5.dp).toPx() }
    val pageScope = rememberCoroutineScope()
    val remotePillFocus = remember { FocusRequester() }
    val controller = remember { TopNavPreviewController() }
    var focusedTab by remember { mutableStateOf<String?>(null) }
    var remotePillFocused by remember { mutableStateOf(false) }
    var previewHoldTab by remember { mutableStateOf<String?>(null) }
    val tabMetrics = remember { mutableStateMapOf<String, Pair<Float, Float>>() }
    val activeTab = focusedTab ?: previewHoldTab ?: page
    val activeMetric = tabMetrics[activeTab]
    val barGeometry = remember { Animatable(Offset.Zero, Offset.VectorConverter, Offset(0.5f, 0.5f)) }
    LaunchedEffect(activeTab, activeMetric, dotDiameterPx, tier, motion) {
        val (tx, tw) = activeMetric ?: return@LaunchedEffect
        val target = Offset(tx + tw / 2f, dotDiameterPx)
        if (barGeometry.value.y <= 0f || tier == AuraVisualTier.Lite || !motion) {
            barGeometry.snapTo(target)
        } else {
            barGeometry.animateTo(target, TabUnderlineSpring)
        }
    }
    fun clearTabPreview() {
        controller.clear()
        if (previewHoldTab != null) previewHoldTab = null
    }
    fun commitPage(target: String) {
        clearTabPreview()
        if (controller.navBarFocused && focusedTab != null && focusedTab != target) {
            navTabs.firstOrNull { it.first == target }?.second?.let { requester ->
                runCatching { requester.requestFocus() }
            }
        }
        onEnterPage(target)
    }
    fun navModifier(index: Int): Modifier {
        val (tab, requester) = navTabs[index]
        return Modifier.focusRequester(requester)
            .onPlaced { coords ->
                val nextMetric = coords.positionInParent().x to coords.size.width.toFloat()
                if (tabMetrics[tab] != nextMetric) tabMetrics[tab] = nextMetric
            }
            .onFocusChanged {
                if (it.isFocused) focusedTab = tab
                else if (focusedTab == tab) focusedTab = null
            }
            .focusProperties { pageEntryFocus()?.takeIf { it.attached }?.let { down = it.requester } }
    }

    val tabScrollState = rememberScrollState()
    val tabLabels = remember {
        mapOf(
            "home" to "首页",
            "search" to "搜索",
            "library" to "我的",
            "discover" to "发现",
            "plugins" to "设置",
        )
    }

    val showBrand = bodyWidth >= 600.dp
    val showClock = viewport.isExpandedWidth
    val compactRemote = bodyWidth < 560.dp
    val deviceProfile = LocalDeviceProfile.current
    val showRemotePill = !deviceProfile.isHandset || partyMode
    val inputMode = LocalInputModeManager.current
    val protectUtilityContrast = overHeroArtwork || page == "home"
    Row(
        Modifier.fillMaxWidth()
            .onFocusChanged { state ->
                controller.navBarFocused = state.hasFocus
                if (!state.hasFocus) clearTabPreview()
                onNavFocusChanged(state.hasFocus)
            }
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                if (event.key == Key.DirectionDown) {
                    inputMode.requestKeyboardModeIfRemote(deviceProfile)
                    if (!remotePillFocused) {
                        val targetTab = controller.pendingTab ?: previewHoldTab ?: focusedTab?.takeIf { it != page }
                        if (targetTab != null) {
                            commitPage(targetTab)
                            return@onPreviewKeyEvent true
                        }
                        if (focusedTab == "home" && restoreHomeOnDown) {
                            commitPage("home")
                            return@onPreviewKeyEvent true
                        }
                        if (focusedTab == page) {
                            onReenterBody()
                            return@onPreviewKeyEvent true
                        }
                    } else {
                        val pending = controller.pendingTab ?: previewHoldTab
                        if (pending != null && pending != page) {
                            onPreviewPage(pending)
                        }
                        clearTabPreview()
                        if (pageEntryFocus()?.attached != true) {
                            onReenterBody()
                            return@onPreviewKeyEvent true
                        }
                    }
                }
                val step = when (event.key) { Key.DirectionLeft -> -1; Key.DirectionRight -> 1; else -> return@onPreviewKeyEvent false }
                inputMode.requestKeyboardModeIfRemote(deviceProfile)
                /* The remote pill is the bar's right end but an action, not a page:
                   Left returns to the current tab without previewing; Right is a wall. */
                if (remotePillFocused) {
                    if (step < 0) {
                        onCancelBodyFocus()
                        val returnTab = previewHoldTab ?: page
                        navTabs.firstOrNull { it.first == returnTab }?.second?.let { runCatching { it.requestFocus() } }
                    }
                    return@onPreviewKeyEvent true
                }
                val index = navTabs.indexOfFirst { it.first == (focusedTab ?: page) }
                val next = navTabs.getOrNull(index + step)
                if (next == null) {
                    if (showRemotePill && step > 0 && index == navTabs.lastIndex) {
                        onCancelBodyFocus()
                        val pending = controller.pendingTab
                        if (pending != null && pending != page) {
                            previewHoldTab = pending
                        }
                        runCatching { remotePillFocus.requestFocus() }
                    }
                    return@onPreviewKeyEvent index >= 0
                }
                onCancelBodyFocus()
                clearTabPreview()
                if (runCatching { next.second.requestFocus() }.getOrDefault(false)) {
                    if (next.first != page) {
                        controller.pendingTab = next.first
                        controller.previewJob = pageScope.launch {
                            delay(TAB_PREVIEW_QUIET_MS)
                            while (barGeometry.isRunning) {
                                withFrameNanos { }
                            }
                            withFrameNanos { }
                            if (controller.navBarFocused &&
                                (focusedTab == next.first || (remotePillFocused && previewHoldTab == next.first))
                            ) {
                                onPreviewPage(next.first)
                            }
                            if (controller.pendingTab == next.first) controller.pendingTab = null
                            if (previewHoldTab == next.first) previewHoldTab = null
                        }
                    } else {
                        onPreviewPage(next.first)
                    }
                }
                true
            }
            .focusGroup(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showBrand) {
            AuraBrand(compact = compact, showSubtitle = false)
            Spacer(Modifier.width(if (compact) 14.dp else 38.dp))
        }
        Box(
            modifier = if (compact) Modifier.weight(1f).horizontalScroll(tabScrollState) else Modifier,
            contentAlignment = Alignment.CenterStart,
        ) {
            Spacer(
                Modifier.matchParentSize()
                    .graphicsLayer { }
                    .drawWithCache {
                        val bottomInset = 5.5.dp.toPx()
                        val accent = c.accent
                        onDrawBehind {
                            val geom = barGeometry.value
                            if (geom.y > 0f) {
                                val radius = geom.y / 2f
                                val centerY = (size.height - bottomInset - radius).coerceAtLeast(radius)
                                drawCircle(
                                    color = accent,
                                    radius = radius,
                                    center = Offset(geom.x, centerY),
                                )
                            }
                        }
                    },
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                navTabs.forEachIndexed { index, (tab, _) ->
                    if (tab == "plugins" && index > 0) {
                        val divGap = if (compact) 5.dp else 8.dp
                        Spacer(Modifier.width(divGap))
                        Box(Modifier.width(1.dp).height(11.dp).background(c.line))
                        Spacer(Modifier.width(divGap))
                    }
                    PrismNav(
                        label = tabLabels[tab] ?: tab,
                        selected = page == tab,
                        onClick = { commitPage(tab) },
                        modifier = navModifier(index),
                        focused = focusedTab == tab,
                        previewed = activeTab == tab,
                        showIndicator = false,
                        compact = compact,
                    )
                }
            }
        }
        if (showRemotePill || showClock) {
            Spacer(if (compact) Modifier.width(8.dp) else Modifier.weight(1f))
            val utilityShape = RoundedCornerShape(999.dp)
            Row(
                modifier = if (protectUtilityContrast) {
                    Modifier
                        .clip(utilityShape)
                        .background(c.background.copy(alpha = if (c.isLight) .78f else .36f))
                        .padding(horizontal = if (compact) 4.dp else 8.dp, vertical = 2.dp)
                } else {
                    Modifier
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showRemotePill) {
                    AuraRemotePill(
                        Modifier.focusRequester(remotePillFocus)
                            .onFocusChanged { remotePillFocused = it.isFocused }
                            .focusProperties { pageEntryFocus()?.takeIf { it.attached }?.let { down = it.requester } },
                        partyMode = partyMode,
                        compact = compactRemote,
                        onClick = {
                            val pending = controller.pendingTab ?: previewHoldTab
                            if (pending != null && pending != page) {
                                onPreviewPage(pending)
                            }
                            clearTabPreview()
                            onOpenPhone(remotePillFocus)
                        },
                    )
                }
                if (showClock) {
                    if (showRemotePill) {
                        Spacer(Modifier.width(10.dp))
                        Box(Modifier.width(0.75.dp).height(10.dp).background(c.line))
                        Spacer(Modifier.width(10.dp))
                    }
                    AuraClock()
                }
            }
        } else if (!compact) {
            Spacer(Modifier.weight(1f))
        }
    }
}
