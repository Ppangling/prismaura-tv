package tv.prism.ui.discovery

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import androidx.tv.material3.Text
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import org.json.JSONObject
import tv.prism.CardFocusRow
import tv.prism.LoadingStatus
import tv.prism.MainActivity
import tv.prism.catalog.Discovery
import tv.prism.library.LibraryState
import tv.prism.library.SavedSubject
import tv.prism.library.Song
import tv.prism.sources.Plugin
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.PrismOverlayState
import tv.prism.ui.PrismShellFocusState
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.FocusRowRevealSpec
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalMiniPlayerClearance
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismEmptyState
import tv.prism.ui.widgets.PrismPrimaryFirstRow
import tv.prism.ui.widgets.PrismSheetCard
import tv.prism.ui.widgets.PrismUnderlineTab
import tv.prism.ui.widgets.RecommendationSkeleton
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.revealFocusRow
import tv.prism.ui.widgets.viewportScrollFade

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MainActivity.DiscoverTabHost(
    allPlugins: List<Plugin>,
    recommendationSource: Plugin?,
    chartSource: Plugin?,
    artistSeeds: List<Song>,
    savedArtists: List<SavedSubject>,
    savedAlbums: List<SavedSubject>,
    discoverChartsOffset: Int,
    discoverChartCols: Int,
    libraryState: LibraryState,
    mvCapableIds: Set<String>,
    navTabFocus: FocusRequester,
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    pageScope: CoroutineScope,
    onResetDiscoveryRoot: () -> Unit,
    onCloseChartDetail: () -> Unit,
    onClearHomeChartOrigin: () -> Unit,
    onOpenAppearanceSettings: () -> Unit,
    onOpenPhoneThemeHub: (FocusRequester?) -> Unit,
    onShowSubjectMenu: (Plugin, String, JSONObject, FocusRequester) -> Unit,
    onOpenSubject: (Song, String, String, Boolean) -> Unit,
) {
    var selectedChartGroup by rememberSaveable(chartSource?.id) { mutableStateOf("") }

    Column(Modifier.fillMaxSize()) {
        val selectedChart = discoverySession.chartSelection
        val headUp = Modifier.focusProperties { up = navTabFocus }
        val item = browseItem
        if (item != null) {
            BrowseSubjectDetailView(
                columnScope = this,
                item = item,
                allPlugins = allPlugins,
                libraryState = libraryState,
                mvCapableIds = mvCapableIds,
                navTabFocus = navTabFocus,
                shellFocus = shellFocus,
                overlays = overlays,
                pageScope = pageScope,
                onResetDiscoveryRoot = onResetDiscoveryRoot,
                onOpenAppearanceSettings = onOpenAppearanceSettings,
                onOpenPhoneThemeHub = onOpenPhoneThemeHub,
                onShowSubjectMenu = onShowSubjectMenu,
            )
        } else if (selectedChart != null) {
            ChartDetailView(
                selectedChart = selectedChart,
                libraryState = libraryState,
                mvCapableIds = mvCapableIds,
                headUp = headUp,
                navTabFocus = navTabFocus,
                shellFocus = shellFocus,
                overlays = overlays,
                onCloseChartDetail = onCloseChartDetail,
            )
        } else {
            DiscoverShelvesView(
                allPlugins = allPlugins,
                recommendationSource = recommendationSource,
                chartSource = chartSource,
                selectedChartGroup = selectedChartGroup,
                onSelectChartGroup = { selectedChartGroup = it },
                artistSeeds = artistSeeds,
                savedArtists = savedArtists,
                savedAlbums = savedAlbums,
                discoverChartsOffset = discoverChartsOffset,
                discoverChartCols = discoverChartCols,
                navTabFocus = navTabFocus,
                shellFocus = shellFocus,
                overlays = overlays,
                onClearHomeChartOrigin = onClearHomeChartOrigin,
                onShowSubjectMenu = onShowSubjectMenu,
                onOpenSubject = onOpenSubject,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.DiscoverShelvesView(
    allPlugins: List<Plugin>,
    recommendationSource: Plugin?,
    chartSource: Plugin?,
    selectedChartGroup: String,
    onSelectChartGroup: (String) -> Unit,
    artistSeeds: List<Song>,
    savedArtists: List<SavedSubject>,
    savedAlbums: List<SavedSubject>,
    discoverChartsOffset: Int,
    discoverChartCols: Int,
    navTabFocus: FocusRequester,
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    onClearHomeChartOrigin: () -> Unit,
    onShowSubjectMenu: (Plugin, String, JSONObject, FocusRequester) -> Unit,
    onOpenSubject: (Song, String, String, Boolean) -> Unit,
) {
    val activity = LocalContext.current as MainActivity
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val recommendSources = remember(allPlugins) {
        allPlugins.filter { it.enabled && it.capabilities.recommendations }
    }
    val chartSources = remember(allPlugins) {
        allPlugins.filter { it.enabled && it.capabilities.charts }
    }

    Box(Modifier.weight(1f).fillMaxWidth()) {
        val chartCols = if (viewport.isCompactBody) 1 else discoverChartCols.coerceAtLeast(1)
        val focusScope = rememberCoroutineScope()
        val cardCoordinates = remember { mutableMapOf<FocusRequester, LayoutCoordinates>() }
        var focusedShelfCard by remember { mutableStateOf<FocusRequester?>(null) }
        var focusedDiscoverRow by remember { mutableStateOf<Int?>(null) }
        val discoverRowMemory = remember { mutableMapOf<Int, FocusRequester>() }
        val motion = LocalAuraMotion.current

        LaunchedEffect(focusedDiscoverRow) {
            val row = focusedDiscoverRow ?: return@LaunchedEffect
            withFrameNanos { }
            shellFocus.discoverListState.revealFocusRow(row, motion)
        }

        fun discoverRow(index: Int) = Modifier.onFocusChanged {
            if (it.hasFocus) focusedDiscoverRow = index
            else if (focusedDiscoverRow == index) focusedDiscoverRow = null
        }.focusGroup()

        fun trackCard(requester: FocusRequester, row: Int) = Modifier
            .onPlaced { cardCoordinates[requester] = it }
            .onFocusChanged { state ->
                if (state.isFocused) {
                    focusedShelfCard = requester
                    shellFocus.discoverFocusMemory.value = requester to row
                    discoverRowMemory[row] = requester
                } else if (focusedShelfCard === requester) {
                    focusedShelfCard = null
                }
            }

        fun centerX(requester: FocusRequester): Float? = cardCoordinates[requester]
            ?.takeIf { it.isAttached }?.let { it.positionInRoot().x + it.size.width / 2f }

        fun revealRecommendation(target: FocusAnchor, fallback: FocusAnchor) {
            focusScope.coroutineContext.cancelChildren()
            focusScope.launch {
                shellFocus.discoverListState.scrollToItem(0)
                repeat(4) { withFrameNanos { } }
                if (!target.requestIfAttached()) fallback.requestIfAttached()
            }
        }

        val belowUpReveals = Modifier.onPreviewKeyEvent { event ->
            if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp &&
                recommendationSource != null && activity.discoverySession.recommendations.isEmpty() &&
                !shellFocus.recommendEntryFocus.attached
            ) {
                revealRecommendation(shellFocus.recommendFirstCardFocus, shellFocus.recommendEntryFocus)
                true
            } else {
                false
            }
        }

        val allCharts = activity.discoverySession.charts
        val chartGroupsMap = activity.discoverySession.chartGroupTitles
        val chartGroupNames = remember(allCharts, chartGroupsMap) {
            val seen = LinkedHashSet<String>()
            for (chart in allCharts) {
                val g = chartGroupsMap[Discovery.chartIdentityKey(chart)].orEmpty().trim()
                if (g.isNotEmpty()) seen.add(g)
            }
            seen.toList()
        }
        val activeChartGroup = remember(selectedChartGroup, chartGroupNames) {
            if (selectedChartGroup.isNotEmpty() && selectedChartGroup in chartGroupNames) selectedChartGroup else ""
        }
        val visibleCharts = remember(allCharts, chartGroupsMap, activeChartGroup) {
            if (activeChartGroup.isEmpty()) allCharts
            else allCharts.filter { chartGroupsMap[Discovery.chartIdentityKey(it)].orEmpty().trim() == activeChartGroup }
        }
        val chartIndexByKey = remember(allCharts) {
            allCharts.mapIndexed { idx, chart -> Discovery.chartIdentityKey(chart) to idx }.toMap()
        }

        val artistsFirst = savedArtists.isNotEmpty()
        val recommendCards = if (recommendationSource != null) {
            activity.discoverySession.recommendations.map {
                shellFocus.detailFocus("recommend:${recommendationSource.id}:${it.optString("id")}")
            }
        } else {
            emptyList()
        }
        val seedCards = artistSeeds.map { shellFocus.detailFocus("seed:${it.key}") }
        val artistCards = savedArtists.map { shellFocus.detailFocus("${it.kind}:${it.pluginId}:${it.data.optString("id")}") }
        val albumCards = savedAlbums.map { shellFocus.detailFocus("${it.kind}:${it.pluginId}:${it.data.optString("id")}") }
        val chartCardRows = visibleCharts.chunked(chartCols).map { group ->
            group.map { shellFocus.detailFocus("chart:${Discovery.chartIdentityKey(it)}") }
        }
        val seedListRow = if (recommendationSource == null) 1 else 2
        val artistListRow = seedListRow + if (seedCards.isEmpty()) 0 else 2
        val albumListRow = artistListRow + if (artistCards.isEmpty()) 0 else 2
        val shelfRows = buildList {
            if (recommendCards.isNotEmpty()) add(CardFocusRow(recommendCards, shellFocus.recommendationRow) to 0)
            if (seedCards.isNotEmpty()) add(CardFocusRow(seedCards, shellFocus.seedRow) to seedListRow)
            if (artistCards.isNotEmpty()) add(CardFocusRow(artistCards, shellFocus.artistRow) to artistListRow)
            if (albumCards.isNotEmpty()) add(CardFocusRow(albumCards, shellFocus.albumRow) to albumListRow)
            chartCardRows.forEachIndexed { index, cards ->
                add(CardFocusRow(cards) to (discoverChartsOffset + index))
            }
        }
        val isPureChartPage = recommendationSource == null && artistSeeds.isEmpty() && savedArtists.isEmpty() && savedAlbums.isEmpty()

        fun keepHorizontalFocus(index: Int, count: Int) = Modifier.focusProperties {
            if (index == 0) left = FocusRequester.Cancel
            if (index == count - 1) right = FocusRequester.Cancel
        }

        fun stepRow(direction: Key, row: List<FocusRequester>, column: Int): Modifier {
            val ordinal = shelfRows.indexOfFirst { it.first.cards === row }
            if (ordinal < 0) return Modifier
            val (target, targetRow) = shelfRows.getOrNull(ordinal + if (direction == Key.DirectionUp) -1 else 1)
                ?: return Modifier.focusProperties {
                    if (direction == Key.DirectionUp) {
                        up = if (shellFocus.recommendEntryFocus.attached) shellFocus.recommendEntryFocus.requester else navTabFocus
                    } else {
                        down = shellFocus.miniFocus
                    }
                }
            return Modifier.onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown || event.key != direction) return@onPreviewKeyEvent false
                val x = row.getOrNull(column)?.let(::centerX)
                focusScope.coroutineContext.cancelChildren()
                fun nearest(): FocusRequester? {
                    val visible = target.horizontal?.layoutInfo?.visibleItemsInfo?.map { it.index }
                        ?: target.cards.indices.toList()
                    return visible.mapNotNull { index ->
                        target.cards.getOrNull(index)?.let { card ->
                            centerX(card)?.let { cardX ->
                                card to if (x == null) abs(index - column).toFloat() else abs(cardX - x)
                            }
                        }
                    }.minByOrNull { it.second }?.first
                }
                val previous = if (target.horizontal != null) discoverRowMemory[targetRow] else null
                val fallback = if (target.horizontal == null && target.cards.isNotEmpty()) {
                    target.cards.getOrNull(column.coerceAtMost(target.cards.lastIndex))
                } else {
                    null
                }
                val immediate = previous?.takeIf { it in target.cards } ?: nearest() ?: fallback
                if (immediate != null && runCatching { immediate.requestFocus() }.getOrDefault(false)) {
                    return@onPreviewKeyEvent true
                }
                focusScope.launch {
                    shellFocus.discoverListState.revealFocusRow(targetRow, motion)
                    val index = target.cards.indexOf(previous)
                    if (index >= 0 && previous != null && previous.requestAfterScroll {
                            target.horizontal?.scrollToItem(index)
                        }
                    ) return@launch
                    repeat(6) {
                        withFrameNanos { }
                        val candidate = nearest() ?: if (it >= 2) fallback else null
                        val requester = candidate ?: return@repeat
                        if (runCatching { requester.requestFocus() }.getOrDefault(false)) return@launch
                    }
                }
                true
            }
        }

        val defaultReveal = LocalBringIntoViewSpec.current
        val verticalReveal = remember(defaultReveal) {
            FocusRowRevealSpec(defaultReveal) { focusedDiscoverRow != null }
        }
        val compactBody = viewport.isCompactBody
        val short = viewport.isShortHeight
        val sectionGap = if (short) 12.dp else 16.dp
        val sharedSeedSource = remember(artistSeeds) {
            val labels = artistSeeds.map { it.sourceLabel.trim() }
            if (labels.isNotEmpty() && labels.all { it.isNotEmpty() } && labels.distinct().size == 1) {
                labels.first()
            } else {
                ""
            }
        }
        val sharedArtistSource = remember(savedArtists) {
            val labels = savedArtists.map { it.sourceName.trim() }
            if (labels.isNotEmpty() && labels.all { it.isNotEmpty() } && labels.distinct().size == 1) {
                labels.first()
            } else {
                ""
            }
        }
        val sharedAlbumSource = remember(savedAlbums) {
            val labels = savedAlbums.map { it.sourceName.trim() }
            if (labels.isNotEmpty() && labels.all { it.isNotEmpty() } && labels.distinct().size == 1) {
                labels.first()
            } else {
                ""
            }
        }

        CompositionLocalProvider(LocalBringIntoViewSpec provides verticalReveal) {
            LazyColumn(
                state = shellFocus.discoverListState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = 10.dp)
                    .viewportScrollFade(shellFocus.discoverListState),
                verticalArrangement = Arrangement.Top,
                contentPadding = PaddingValues(top = 4.dp, bottom = maxOf(22.dp, LocalMiniPlayerClearance.current)),
            ) {
                if (recommendationSource != null) {
                    item(key = "discover-recommendations") {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides defaultReveal) {
                            RecommendationShelf(
                                sourceName = recommendationSource.displayName,
                                recommendations = activity.discoverySession.recommendations,
                                recommendationTags = activity.discoverySession.recommendationTags,
                                recommendationPinnedCount = activity.discoverySession.recommendationPinnedCount,
                                recommendationTag = activity.discoverySession.recommendationTag,
                                recommendationLoading = activity.discoverySession.recommendationLoading,
                                recommendationMore = activity.discoverySession.recommendationMore,
                                recommendationStatus = activity.discoverySession.recommendationStatus,
                                onSelectTag = { activity.discoverySession.recommendationTag = it },
                                onMore = {
                                    activity.lifecycleScope.launch {
                                        activity.discoverySession.loadRecommendations(recommendationSource, append = true)
                                    }
                                },
                                up = navTabFocus,
                                entry = shellFocus.recommendEntryFocus,
                                firstCard = shellFocus.recommendFirstCardFocus,
                                below = shellFocus.discoverBelowFocus,
                                cardFocus = { sheet -> shellFocus.detailFocus("recommend:${recommendationSource.id}:${sheet.optString("id")}") },
                                edges = { index ->
                                    trackCard(recommendCards[index], 0).then(stepRow(Key.DirectionDown, recommendCards, index))
                                },
                                rowState = shellFocus.recommendationRow,
                                onMenu = { item, focus -> onShowSubjectMenu(recommendationSource, "sheet", item, focus) },
                                modifier = discoverRow(0),
                                availableSources = recommendSources,
                                currentSource = recommendationSource,
                                onSelectSource = { id -> runCatching { activity.updatePreference("recommendationSource", id) } },
                            ) {
                                activity.openBrowse(recommendationSource, it, "sheet", "recommend:${recommendationSource.id}:${it.optString("id")}")
                            }
                        }
                    }
                }
                if (artistSeeds.isNotEmpty()) {
                    item(key = "discover-seeds-title") {
                        DiscoverShelfHeader(
                            title = "从常听歌手继续",
                            sourceLabel = sharedSeedSource,
                            topPadding = if (recommendationSource != null) sectionGap else 0.dp,
                            compactBody = compactBody,
                            short = short,
                        )
                    }
                    item(key = "discover-seeds") {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides defaultReveal) {
                            LazyRow(
                                state = shellFocus.seedRow,
                                modifier = discoverRow(seedListRow),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 4.dp, bottom = 6.dp),
                            ) {
                                itemsIndexed(artistSeeds) { index, seed ->
                                    PrismSheetCard(
                                        seed.artist,
                                        seed.data.optString("artistArtwork").ifBlank { seed.artwork },
                                        if (sharedSeedSource.isNotEmpty()) "" else seed.sourceLabel.trim(),
                                        portrait = true,
                                        modifier = Modifier.focusRequester(seedCards[index])
                                            .then(trackCard(seedCards[index], seedListRow))
                                            .then(keepHorizontalFocus(index, seedCards.size))
                                            .then(if (index == 0) Modifier.focusAnchor(shellFocus.discoverBelowFocus) else Modifier)
                                            .then(stepRow(Key.DirectionUp, seedCards, index))
                                            .then(stepRow(Key.DirectionDown, seedCards, index))
                                            .then(belowUpReveals),
                                        shelfFocused = focusedShelfCard === seedCards[index],
                                        onLongPress = { onOpenSubject(seed, "artist", "seed:${seed.key}", true) },
                                    ) {
                                        onOpenSubject(seed, "artist", "seed:${seed.key}", false)
                                    }
                                }
                            }
                        }
                    }
                }
                if (artistsFirst) {
                    item(key = "discover-artists-title") {
                        DiscoverShelfHeader(
                            title = "歌手",
                            sourceLabel = sharedArtistSource,
                            topPadding = if (recommendationSource != null || artistSeeds.isNotEmpty()) sectionGap else 0.dp,
                            compactBody = compactBody,
                            short = short,
                        )
                    }
                    item(key = "discover-artists") {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides defaultReveal) {
                            LazyRow(
                                state = shellFocus.artistRow,
                                modifier = discoverRow(artistListRow),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 4.dp, bottom = 6.dp),
                            ) {
                                itemsIndexed(savedArtists) { index, subject ->
                                    PrismSheetCard(
                                        subject.title,
                                        subject.artwork,
                                        if (sharedArtistSource.isNotEmpty()) "" else subject.sourceName.trim().ifBlank { "已收藏" },
                                        portrait = subject.kind == "artist",
                                        modifier = Modifier.focusRequester(artistCards[index])
                                            .then(trackCard(artistCards[index], artistListRow))
                                            .then(keepHorizontalFocus(index, artistCards.size))
                                            .then(if (artistSeeds.isEmpty() && index == 0) Modifier.focusAnchor(shellFocus.discoverBelowFocus) else Modifier)
                                            .then(stepRow(Key.DirectionUp, artistCards, index))
                                            .then(stepRow(Key.DirectionDown, artistCards, index))
                                            .then(if (artistSeeds.isEmpty()) belowUpReveals else Modifier),
                                        shelfFocused = focusedShelfCard === artistCards[index],
                                        onLongPress = {
                                            overlays.menuReturnFocus = shellFocus.detailFocus("${subject.kind}:${subject.pluginId}:${subject.data.optString("id")}")
                                            overlays.subjectMenu = subject
                                        },
                                    ) {
                                        activity.openSavedSubject(subject)
                                    }
                                }
                            }
                        }
                    }
                }
                if (savedAlbums.isNotEmpty()) {
                    item(key = "discover-albums-title") {
                        DiscoverShelfHeader(
                            title = "专辑",
                            sourceLabel = sharedAlbumSource,
                            topPadding = if (recommendationSource != null || artistSeeds.isNotEmpty() || artistsFirst) sectionGap else 0.dp,
                            compactBody = compactBody,
                            short = short,
                        )
                    }
                    item(key = "discover-albums") {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides defaultReveal) {
                            LazyRow(
                                state = shellFocus.albumRow,
                                modifier = discoverRow(albumListRow),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 4.dp, bottom = 6.dp),
                            ) {
                                itemsIndexed(savedAlbums) { index, subject ->
                                    PrismSheetCard(
                                        subject.title,
                                        subject.artwork,
                                        if (sharedAlbumSource.isNotEmpty()) "" else subject.sourceName.trim().ifBlank { "已收藏" },
                                        portrait = subject.kind == "artist",
                                        modifier = Modifier.focusRequester(albumCards[index])
                                            .then(trackCard(albumCards[index], albumListRow))
                                            .then(keepHorizontalFocus(index, albumCards.size))
                                            .then(
                                                if (artistSeeds.isEmpty() && savedArtists.isEmpty() && index == 0) {
                                                    Modifier.focusAnchor(shellFocus.discoverBelowFocus)
                                                } else {
                                                    Modifier
                                                },
                                            )
                                            .then(stepRow(Key.DirectionUp, albumCards, index))
                                            .then(stepRow(Key.DirectionDown, albumCards, index))
                                            .then(if (artistSeeds.isEmpty() && savedArtists.isEmpty()) belowUpReveals else Modifier),
                                        shelfFocused = focusedShelfCard === albumCards[index],
                                        onLongPress = {
                                            overlays.menuReturnFocus = shellFocus.detailFocus("${subject.kind}:${subject.pluginId}:${subject.data.optString("id")}")
                                            overlays.subjectMenu = subject
                                        },
                                    ) {
                                        activity.openSavedSubject(subject)
                                    }
                                }
                            }
                        }
                    }
                }
                item(key = "discover-charts-title") {
                    DiscoverChartsHeaderRow(
                        chartSource = chartSource,
                        chartSources = chartSources,
                        groupNames = chartGroupNames,
                        activeGroup = activeChartGroup,
                        compactBody = compactBody,
                        short = short,
                        upFocus = if (isPureChartPage) navTabFocus else null,
                        onSelectSource = { id -> runCatching { activity.updatePreference("chartSource", id) } },
                        onSelectGroup = onSelectChartGroup,
                        modifier = Modifier.padding(
                            top = if (!isPureChartPage) sectionGap else 0.dp,
                            bottom = if (short) 6.dp else 10.dp,
                        ),
                    )
                }
                if (visibleCharts.isEmpty()) {
                    item(key = "chart-loading-or-empty") {
                        if (activity.discoverySession.chartLoading && (recommendationSource != null || shelfRows.isNotEmpty())) {
                            RecommendationSkeleton()
                        } else if (recommendationSource == null && shelfRows.isEmpty()) {
                            PrismEmptyState(
                                activity.discoverySession.chartStatus.ifBlank { "当前音源暂不提供歌单推荐或榜单" },
                                "发现设置",
                                {
                                    activity.settingsViewModel.open("推荐")
                                    activity.page = "plugins"
                                },
                                Modifier.focusAnchor(shellFocus.discoverEntryFocus).focusProperties {
                                    up = navTabFocus
                                    down = shellFocus.miniFocus
                                },
                            )
                        } else {
                            LoadingStatus(activity.discoverySession.chartStatus.ifBlank { "该分组暂无榜单" }, 13)
                        }
                    }
                } else {
                    val chartPreviews = activity.discoverySession.chartPreviews
                    itemsIndexed(
                        visibleCharts.chunked(chartCols),
                        key = { index, group -> "chart-row:$activeChartGroup:$index:${group.first().optString("id")}" },
                    ) { chunkIndex, group ->
                        val rowCards = chartCardRows.getOrNull(chunkIndex).orEmpty()
                        val cardRow = discoverChartsOffset + chunkIndex
                        val rowHasPreview = (chunkIndex == 0 && activity.discoverySession.chartLoading) || group.any { candidate ->
                            val cid = candidate.optString("id")
                            chartPreviews[cid].orEmpty().isNotEmpty() || inlineChartPreviewLines(candidate).isNotEmpty()
                        }
                        Row(
                            discoverRow(cardRow)
                                .fillMaxWidth()
                                .padding(
                                    start = 6.dp,
                                    end = 6.dp,
                                    top = if (chunkIndex == 0) 2.dp else if (short) 10.dp else 14.dp,
                                    bottom = 2.dp,
                                ),
                            horizontalArrangement = Arrangement.spacedBy(if (compactBody) 12.dp else 16.dp),
                        ) {
                            group.forEachIndexed { column, chart ->
                                val chartId = chart.optString("id")
                                val chartKey = Discovery.chartIdentityKey(chart)
                                val cardFocus = shellFocus.detailFocus("chart:$chartKey")
                                val rankNumber = (chartIndexByKey[chartKey] ?: (chunkIndex * chartCols + column)) + 1
                                PrismChartCard(
                                    title = chart.optString("title").ifBlank { "榜单" },
                                    artwork = chart.optString("coverImg").ifBlank { chart.optString("artwork") },
                                    preview = chartPreviews[chartId].orEmpty(),
                                    groupTitle = chartGroupsMap[chartKey].orEmpty(),
                                    subtitle = chartSubtitleOf(chart),
                                    inlinePreview = inlineChartPreviewLines(chart),
                                    compact = !rowHasPreview && !isPureChartPage,
                                    rankNumber = rankNumber,
                                    pureMode = isPureChartPage,
                                    modifier = Modifier
                                        .weight(1f)
                                        .focusRequester(cardFocus)
                                        .then(trackCard(cardFocus, cardRow))
                                        .focusProperties {
                                            left = rowCards.getOrNull(column - 1) ?: FocusRequester.Cancel
                                            right = rowCards.getOrNull(column + 1) ?: FocusRequester.Cancel
                                        }
                                        .then(
                                            if (artistSeeds.isEmpty() && savedArtists.isEmpty() && savedAlbums.isEmpty() &&
                                                chart === visibleCharts.firstOrNull()
                                            ) {
                                                Modifier.focusAnchor(shellFocus.discoverBelowFocus)
                                            } else {
                                                Modifier
                                            },
                                        )
                                        .then(stepRow(Key.DirectionUp, rowCards, column))
                                        .then(stepRow(Key.DirectionDown, rowCards, column))
                                        .then(
                                            if (artistSeeds.isEmpty() && savedArtists.isEmpty() && savedAlbums.isEmpty() && chunkIndex == 0) {
                                                belowUpReveals
                                            } else {
                                                Modifier
                                            },
                                        ),
                                    onLongPress = {
                                        overlays.menuReturnFocus = cardFocus
                                        chartSource?.let {
                                            overlays.subjectMenu = SavedSubject(it.id, "chart", chart, it.displayName)
                                        }
                                    },
                                ) {
                                    chartSource?.let {
                                        onClearHomeChartOrigin()
                                        activity.discoverySession.openChart(it, chart)
                                    }
                                }
                            }
                            repeat(chartCols - group.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiscoverShelfHeader(
    title: String,
    sourceLabel: String = "",
    topPadding: Dp = 0.dp,
    compactBody: Boolean = false,
    short: Boolean = false,
) {
    val c = LocalPrismColors.current
    PrismPrimaryFirstRow(
        primary = {
            Text(
                text = title,
                color = c.foreground,
                fontSize = if (compactBody) 17.sp else if (short) 18.sp else 19.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        secondary = sourceLabel.takeIf { it.isNotBlank() }?.let { badge ->
            {
                Text(
                    text = badge,
                    color = c.muted,
                    fontSize = 12.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = 4.dp,
                end = 4.dp,
                top = topPadding,
                bottom = if (short) 2.dp else 4.dp,
            ),
        gap = 10.dp,
        fillMaxWidth = true,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DiscoverChartsHeaderRow(
    chartSource: Plugin?,
    chartSources: List<Plugin>,
    groupNames: List<String>,
    activeGroup: String,
    compactBody: Boolean,
    short: Boolean,
    upFocus: FocusRequester?,
    onSelectSource: (String) -> Unit,
    onSelectGroup: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val showGroups = groupNames.size > 1
    val titleRow: @Composable () -> Unit = {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "音乐榜单",
                color = c.foreground,
                fontSize = if (compactBody) 19.sp else if (short) 20.sp else 23.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
            DiscoverSourcePickerButton(
                currentSource = chartSource,
                availableSources = chartSources,
                onSelectSource = onSelectSource,
                modifier = if (upFocus != null) Modifier.focusProperties { up = upFocus } else Modifier,
                upFocus = upFocus,
                contentDescriptionPrefix = "切换榜单音源",
            )
        }
    }
    val tabsRow: @Composable () -> Unit = {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(if (compactBody) 4.dp else 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            PrismUnderlineTab(
                label = "全部",
                selected = activeGroup.isEmpty(),
                onClick = { onSelectGroup("") },
                modifier = if (upFocus != null) Modifier.focusProperties { up = upFocus } else Modifier,
                compact = compactBody || short,
                revealOnFocus = false,
                accentSelected = true,
            )
            groupNames.forEach { groupName ->
                PrismUnderlineTab(
                    label = groupName,
                    selected = activeGroup == groupName,
                    onClick = { onSelectGroup(groupName) },
                    modifier = if (upFocus != null) Modifier.focusProperties { up = upFocus } else Modifier,
                    compact = compactBody || short,
                    revealOnFocus = false,
                    accentSelected = true,
                )
            }
        }
    }

    if (compactBody) {
        Column(
            modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            titleRow()
            if (showGroups) tabsRow()
        }
    } else {
        Row(
            modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            titleRow()
            Spacer(Modifier.weight(1f))
            if (showGroups) tabsRow()
        }
    }
}
