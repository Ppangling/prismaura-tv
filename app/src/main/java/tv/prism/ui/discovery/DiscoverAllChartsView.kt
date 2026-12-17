package tv.prism.ui.discovery

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import tv.prism.LoadingStatus
import tv.prism.MainActivity
import tv.prism.catalog.Discovery
import tv.prism.library.SavedSubject
import tv.prism.sources.Plugin
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.LocalShellTabActive
import tv.prism.ui.PrismOverlayState
import tv.prism.ui.PrismShellChromeMode
import tv.prism.ui.PrismShellFocusState
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.widgets.AuraIconButton
import tv.prism.ui.widgets.ChoicePopup
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalMiniPlayerClearance
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismInteractiveSurface
import tv.prism.ui.widgets.RestoreFocusAfterDialog
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.viewportScrollFade

/**
 * Room 06.3 "全部榜单" subpage (`chartPage`):
 * - Displays all real charts from [chartSource] with real plugin group filtering via [ChoicePopup]
 *   and single-axis vertical scrolling with exact per-card focus restoration from [ChartDetailView].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ColumnScope.AllChartsView(
    chartSource: Plugin,
    selectedChartGroup: String,
    onSelectChartGroup: (String) -> Unit,
    discoverChartCols: Int,
    navTabFocus: FocusRequester,
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    onBack: () -> Unit,
) {
    val c = LocalPrismColors.current
    val activity = LocalContext.current as MainActivity
    val viewport = LocalPrismViewport.current
    val deviceProfile = LocalDeviceProfile.current
    val inputMode = LocalInputModeManager.current
    val tabActive = LocalShellTabActive.current
    val inTouchMode = rememberInTouchMode()
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val session = activity.discoverySession

    val allCharts = session.charts
    val chartGroupsMap = session.chartGroupTitles
    val chartGroupNames = remember(allCharts, chartGroupsMap) { Discovery.chartGroupNames(allCharts, chartGroupsMap) }
    val includeAllTab = remember(allCharts, chartGroupsMap, chartGroupNames) {
        chartGroupNames.size > 1 && Discovery.hasUngroupedCharts(allCharts, chartGroupsMap)
    }
    val showGroups = chartGroupNames.size > 1
    val activeChartGroup = remember(selectedChartGroup, allCharts, chartGroupsMap) {
        Discovery.resolveActiveChartGroup(selectedChartGroup, allCharts, chartGroupsMap)
    }
    val visibleCharts = remember(allCharts, chartGroupsMap, activeChartGroup) {
        Discovery.visibleCharts(allCharts, chartGroupsMap, activeChartGroup)
    }
    val groupOptions = remember(showGroups, includeAllTab, chartGroupNames) {
        if (!showGroups) emptyList()
        else if (includeAllTab) listOf("" to "全部") + chartGroupNames.map { it to it }
        else chartGroupNames.map { it to it }
    }
    val activeGroupLabel = remember(groupOptions, activeChartGroup) {
        groupOptions.firstOrNull { it.first == activeChartGroup }?.second ?: "全部"
    }

    val cols = if (viewport.isCompactBody) 1 else discoverChartCols.coerceAtLeast(1)
    val compactBody = viewport.isCompactBody
    val short = viewport.isShortHeight
    val listState = shellFocus.allChartsListState
    val firstCardAnchor = remember { FocusAnchor() }
    val groupButtonAnchor = remember { FocusAnchor() }
    val refreshFocus = remember { FocusRequester() }
    var groupMenuOpen by remember { mutableStateOf(false) }
    var groupMenuRect by remember { mutableStateOf(Rect.Zero) }
    var didInitialFocus by remember(chartSource.id) { mutableStateOf(false) }
    var pendingGroupFocus by remember { mutableStateOf(false) }

    RestoreFocusAfterDialog(
        open = groupMenuOpen,
        origin = groupButtonAnchor.requester,
        fallback = { if (firstCardAnchor.attached) firstCardAnchor.requester else refreshFocus },
        enabled = !inTouchMode && tabActive && !pendingGroupFocus,
    )

    LaunchedEffect(tabActive, windowFocused, inTouchMode, didInitialFocus, pendingGroupFocus, chartSource.id, activeChartGroup, visibleCharts.isNotEmpty()) {
        if (!tabActive || !windowFocused) return@LaunchedEffect
        if (inTouchMode) { pendingGroupFocus = false; return@LaunchedEffect }
        if (activity.pendingReturnFocus.isNotBlank()) { didInitialFocus = true; return@LaunchedEffect }
        if (didInitialFocus && !pendingGroupFocus) return@LaunchedEffect
        if (pendingGroupFocus) {
            inputMode.requestKeyboardModeIfRemote(deviceProfile)
            runCatching { listState.scrollToItem(0) }
            var focused = false
            for (attempt in 0 until 6) {
                withFrameNanos { }
                if (firstCardAnchor.requestIfAttached()) { focused = true; break }
            }
            if (!focused && !groupButtonAnchor.requestIfAttached()) runCatching { refreshFocus.requestFocus() }
            pendingGroupFocus = false
            didInitialFocus = true
            return@LaunchedEffect
        }
        repeat(6) {
            withFrameNanos { }
            if (firstCardAnchor.requestIfAttached()) { didInitialFocus = true; return@LaunchedEffect }
        }
        if (!session.chartLoading && (groupButtonAnchor.requestIfAttached() || runCatching { refreshFocus.requestFocus() }.getOrDefault(false))) {
            didInitialFocus = true
        }
    }

    val showFloatingNowPlaying = activity.queue.isNotEmpty() &&
        (viewport.shellChromeMode == PrismShellChromeMode.HandsetBottomDock || viewport.isShortHeight)
    DetailFloatingTopBar(
        onBack = onBack,
        showNowPlaying = showFloatingNowPlaying,
        onOpenPlayer = { overlays.playerOrigin = activity.page to firstCardAnchor.requester; activity.playerOpen = true },
        showBackOnTv = false,
        upFocus = navTabFocus,
    )

    val allChartsScope = rememberCoroutineScope()
    fun focusVisibleOrTopChart(): Boolean {
        if (firstCardAnchor.requestIfAttached()) return true
        if (visibleCharts.isEmpty()) return false
        for (info in listState.layoutInfo.visibleItemsInfo) {
            val chart = visibleCharts.getOrNull(info.index * cols) ?: continue
            if (runCatching { shellFocus.detailFocus("chart:${Discovery.chartIdentityKey(chart)}").requestFocus() }.getOrDefault(false)) {
                return true
            }
        }
        allChartsScope.launch {
            firstCardAnchor.requester.requestAfterScroll { listState.scrollToItem(0) }
        }
        return true
    }
    val headerDownToChart = Modifier.onPreviewKeyEvent { event ->
        if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown && !firstCardAnchor.attached && visibleCharts.isNotEmpty()) {
            focusVisibleOrTopChart()
        } else {
            false
        }
    }

    Row(
        Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = if (short) 2.dp else 6.dp, bottom = if (short) 8.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "音乐榜单",
                color = c.foreground,
                fontFamily = FontFamily.Serif,
                fontSize = if (compactBody) 20.sp else 24.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
            )
            if (chartSource.displayName.isNotBlank() && !viewport.isUltraTightBody) {
                Text(
                    chartSource.displayName,
                    color = c.muted,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
        }
        val headerHostsEntry = visibleCharts.isEmpty() || !firstCardAnchor.attached
        if (showGroups) {
            Box(Modifier.onGloballyPositioned { groupMenuRect = it.boundsInWindow() }) {
                PrismInteractiveSurface(
                    onClick = { groupMenuOpen = true },
                    modifier = Modifier
                        .focusAnchor(groupButtonAnchor)
                        .then(if (headerHostsEntry) Modifier.focusAnchor(shellFocus.discoverEntryFocus) else Modifier)
                        .onFocusChanged { if (it.isFocused) { didInitialFocus = true; shellFocus.discoverFocusMemory.value = groupButtonAnchor.requester to 0 } }
                        .then(headerDownToChart)
                        .focusProperties {
                            up = navTabFocus
                            right = refreshFocus
                            if (firstCardAnchor.attached) down = firstCardAnchor.requester
                            else if (visibleCharts.isEmpty() && shellFocus.miniAnchor.attached) down = shellFocus.miniFocus
                        },
                    shape = RoundedCornerShape(8.dp),
                    selected = groupMenuOpen,
                    focusScale = 1f,
                    focusRing = c.focus,
                    revealOnFocus = false,
                    backgroundColor = if (groupMenuOpen) c.accent.copy(alpha = 0.12f) else Color.Transparent,
                    role = Role.Button,
                    contentDescription = "榜单分组：$activeGroupLabel",
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                ) { focused ->
                    val ink = when { groupMenuOpen -> c.accent; focused -> c.foreground; else -> c.muted }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(activeGroupLabel, color = ink, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Glyph("chevR", Modifier.size(12.dp), ink)
                    }
                }
                if (groupMenuOpen) {
                    ChoicePopup(
                        options = groupOptions,
                        selectedIndex = groupOptions.indexOfFirst { it.first == activeChartGroup },
                        label = { it.second },
                        onDismiss = { groupMenuOpen = false },
                        onSelect = { chosen ->
                            groupMenuOpen = false
                            if (!inTouchMode) pendingGroupFocus = true
                            onSelectChartGroup(chosen.first)
                        },
                        icon = {},
                        anchor = groupMenuRect,
                        showMissingSelectionHint = false,
                        title = "榜单分组",
                    )
                }
            }
        }
        AuraIconButton(
            icon = "refresh",
            description = "刷新榜单",
            onClick = {
                activity.lifecycleScope.launch {
                    session.loadCharts(chartSource, force = true)
                    session.loadChartPreviews(chartSource)
                }
            },
            modifier = Modifier
                .focusRequester(refreshFocus)
                .then(if (headerHostsEntry && !showGroups) Modifier.focusAnchor(shellFocus.discoverEntryFocus) else Modifier)
                .onFocusChanged { if (it.isFocused) { didInitialFocus = true; shellFocus.discoverFocusMemory.value = refreshFocus to 0 } }
                .then(headerDownToChart)
                .focusProperties {
                    up = navTabFocus
                    left = if (showGroups && groupButtonAnchor.attached) groupButtonAnchor.requester else FocusRequester.Cancel
                    right = FocusRequester.Cancel
                    if (firstCardAnchor.attached) down = firstCardAnchor.requester
                    else if (visibleCharts.isEmpty() && shellFocus.miniAnchor.attached) down = shellFocus.miniFocus
                },
            size = 34.dp,
        )
    }

    Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))

    val revealSpec = rememberEdgeBringIntoViewSpec(12.dp)
    CompositionLocalProvider(
        LocalBringIntoViewSpec provides revealSpec,
        LocalFocusRevealInScroll provides true,
    ) {
        if (visibleCharts.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth().padding(top = 14.dp)) {
                if (session.chartLoading) {
                    DiscoverChartsSkeleton(cols = cols, short = short, compactBody = compactBody)
                } else {
                    LoadingStatus(session.chartStatus.ifBlank { "该分组暂无榜单" }, 13)
                }
            }
        } else {
            val chartPreviews = session.chartPreviews
            val chartPreviewLoadingIds = session.chartPreviewLoadingIds
            val rows = remember(visibleCharts, cols) { visibleCharts.chunked(cols) }
            val chartIndexByKey = remember(visibleCharts) {
                visibleCharts.mapIndexed { idx, chart -> Discovery.chartIdentityKey(chart) to idx }.toMap()
            }
            val topHeaderTarget = if (showGroups && groupButtonAnchor.attached) groupButtonAnchor.requester else refreshFocus
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth().viewportScrollFade(listState),
                contentPadding = PaddingValues(top = 12.dp, bottom = maxOf(22.dp, LocalMiniPlayerClearance.current)),
                verticalArrangement = Arrangement.spacedBy(if (short) 10.dp else 14.dp),
            ) {
                itemsIndexed(
                    rows,
                    key = { idx, group -> "all-chart-row:$activeChartGroup:$idx:${Discovery.chartIdentityKey(group.first())}" },
                ) { rowIdx, group ->
                    val rowRequesters = group.map { shellFocus.detailFocus("chart:${Discovery.chartIdentityKey(it)}") }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(if (compactBody) 12.dp else 16.dp),
                    ) {
                        group.forEachIndexed { colIdx, chart ->
                            val chartId = chart.optString("id")
                            val chartKey = Discovery.chartIdentityKey(chart)
                            val cardFocus = rowRequesters[colIdx]
                            val rankNumber = (chartIndexByKey[chartKey] ?: (rowIdx * cols + colIdx)) + 1
                            PrismChartCard(
                                title = chart.optString("title").ifBlank { "榜单" },
                                artwork = chart.optString("coverImg").ifBlank { chart.optString("artwork") },
                                preview = chartPreviews[chartId].orEmpty(),
                                groupTitle = chartGroupsMap[chartKey].orEmpty(),
                                subtitle = chartSubtitleOf(chart),
                                inlinePreview = inlineChartPreviewLines(chart),
                                loadingPreview = chartId in chartPreviewLoadingIds,
                                rankNumber = rankNumber,
                                pureMode = true,
                                modifier = Modifier
                                    .weight(1f)
                                    .keepFocusVisible()
                                    .focusRequester(cardFocus)
                                    .then(if (rowIdx == 0 && colIdx == 0) Modifier.focusAnchor(firstCardAnchor).focusAnchor(shellFocus.discoverEntryFocus) else Modifier)
                                    .onFocusChanged { if (it.isFocused) { didInitialFocus = true; shellFocus.discoverFocusMemory.value = cardFocus to rowIdx } }
                                    .focusProperties {
                                        left = rowRequesters.getOrNull(colIdx - 1) ?: FocusRequester.Cancel
                                        right = rowRequesters.getOrNull(colIdx + 1) ?: FocusRequester.Cancel
                                        if (rowIdx == 0) up = topHeaderTarget
                                        if (rowIdx == rows.lastIndex && shellFocus.miniAnchor.attached) down = shellFocus.miniFocus
                                    },
                                onLongPress = {
                                    overlays.menuReturnFocus = cardFocus
                                    overlays.subjectMenu = SavedSubject(chartSource.id, "chart", chart, chartSource.displayName)
                                },
                            ) {
                                session.openChart(chartSource, chart)
                            }
                        }
                        repeat(cols - group.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}
