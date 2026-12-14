package tv.prism.ui.discovery

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.*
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import org.json.JSONObject
import tv.prism.CardFocusRow
import tv.prism.LoadingStatus
import tv.prism.MainActivity
import tv.prism.library.LibraryState
import tv.prism.library.SavedSubject
import tv.prism.library.Song
import tv.prism.sources.Plugin
import tv.prism.ui.PrismOverlayState
import tv.prism.ui.PrismShellFocusState
import tv.prism.ui.widgets.*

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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ColumnScope.DiscoverShelvesView(
    allPlugins: List<Plugin>,
    recommendationSource: Plugin?,
    chartSource: Plugin?,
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
    val activity = androidx.compose.ui.platform.LocalContext.current as MainActivity
    Box(Modifier.weight(1f).fillMaxWidth()) {
        val chartCols = discoverChartCols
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
        val chartCardRows = activity.discoverySession.charts.chunked(chartCols).map { group ->
            group.map { shellFocus.detailFocus("chart:${tv.prism.catalog.Discovery.chartIdentityKey(it)}") }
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
        CompositionLocalProvider(LocalBringIntoViewSpec provides verticalReveal) {
            LazyColumn(
                state = shellFocus.discoverListState,
                modifier = Modifier.fillMaxSize().padding(bottom = 10.dp).viewportScrollFade(shellFocus.discoverListState),
                verticalArrangement = Arrangement.spacedBy(22.dp),
                contentPadding = PaddingValues(top = 6.dp, bottom = maxOf(20.dp, tv.prism.ui.widgets.LocalMiniPlayerClearance.current)),
            ) {
                if (recommendationSource != null) {
                    item(key = "discover-recommendations") {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides defaultReveal) {
                            RecommendationShelf(
                                recommendationSource.displayName,
                                activity.discoverySession.recommendations,
                                activity.discoverySession.recommendationTags,
                                activity.discoverySession.recommendationPinnedCount,
                                activity.discoverySession.recommendationTagGroups,
                                activity.discoverySession.recommendationTag,
                                activity.discoverySession.recommendationLoading,
                                activity.discoverySession.recommendationMore,
                                activity.discoverySession.recommendationStatus,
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
                                modifier = discoverRow(0),
                                onMenu = { item, focus -> onShowSubjectMenu(recommendationSource, "sheet", item, focus) },
                            ) {
                                activity.openBrowse(recommendationSource, it, "sheet", "recommend:${recommendationSource.id}:${it.optString("id")}")
                            }
                        }
                    }
                }
                if (artistSeeds.isNotEmpty()) {
                    item(key = "discover-seeds-title") { PrismShelfHeader("从常听歌手继续", null, "", {}) }
                    item(key = "discover-seeds") {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides defaultReveal) {
                            LazyRow(
                                state = shellFocus.seedRow,
                                modifier = discoverRow(seedListRow),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp),
                            ) {
                                itemsIndexed(artistSeeds) { index, seed ->
                                    PrismSheetCard(
                                        seed.artist,
                                        seed.data.optString("artistArtwork").ifBlank { seed.artwork },
                                        "歌手作品 · ${seed.sourceLabel}",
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
                    item(key = "discover-artists-title") { PrismShelfHeader("歌手", null, "", {}) }
                    item(key = "discover-artists") {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides defaultReveal) {
                            LazyRow(
                                state = shellFocus.artistRow,
                                modifier = discoverRow(artistListRow),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp),
                            ) {
                                itemsIndexed(savedArtists) { index, subject ->
                                    PrismSheetCard(
                                        subject.title,
                                        subject.artwork,
                                        "${subject.kindLabel} · ${subject.sourceName.ifBlank { "已收藏" }}",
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
                    item(key = "discover-albums-title") { PrismShelfHeader("专辑", null, "", {}) }
                    item(key = "discover-albums") {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides defaultReveal) {
                            LazyRow(
                                state = shellFocus.albumRow,
                                modifier = discoverRow(albumListRow),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp),
                            ) {
                                itemsIndexed(savedAlbums) { index, subject ->
                                    PrismSheetCard(
                                        subject.title,
                                        subject.artwork,
                                        "${subject.kindLabel} · ${subject.sourceName.ifBlank { "已收藏" }}",
                                        portrait = subject.kind == "artist",
                                        modifier = Modifier.focusRequester(albumCards[index])
                                            .then(trackCard(albumCards[index], albumListRow))
                                            .then(keepHorizontalFocus(index, albumCards.size))
                                            .then(
                                                if (artistSeeds.isEmpty() && savedArtists.isEmpty() && index == 0) {
                                                    Modifier.focusAnchor(shellFocus.discoverBelowFocus)
                                                } else {
                                                    Modifier
                                                }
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
                item(key = "discover-charts-title") { PrismShelfHeader("音乐榜单", null, "", {}) }
                if (activity.discoverySession.charts.isEmpty()) {
                    item(key = "chart-loading-or-empty") {
                        if (activity.discoverySession.chartLoading && (recommendationSource != null || shelfRows.isNotEmpty())) {
                            RecommendationSkeleton()
                        } else if (recommendationSource == null && shelfRows.isEmpty()) {
                            PrismEmptyState(
                                activity.discoverySession.chartStatus,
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
                            LoadingStatus(activity.discoverySession.chartStatus, 13)
                        }
                    }
                } else {
                    val chartGroups = activity.discoverySession.chartGroupTitles
                    val chartPreviews = activity.discoverySession.chartPreviews
                    itemsIndexed(
                        activity.discoverySession.charts.chunked(chartCols),
                        key = { index, group -> "chart-row:$index:${group.first().optString("id")}" },
                    ) { chunkIndex, group ->
                        val rowCards = chartCardRows.getOrNull(chunkIndex).orEmpty()
                        val cardRow = discoverChartsOffset + chunkIndex
                        val rowHasPreview = (chunkIndex == 0 && activity.discoverySession.chartLoading) || group.any { candidate ->
                            val cid = candidate.optString("id")
                            chartPreviews[cid].orEmpty().isNotEmpty() || inlineChartPreviewLines(candidate).isNotEmpty()
                        }
                        Row(
                            discoverRow(cardRow).fillMaxWidth().padding(horizontal = 8.dp, vertical = 5.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            group.forEachIndexed { column, chart ->
                                val chartId = chart.optString("id")
                                val chartKey = tv.prism.catalog.Discovery.chartIdentityKey(chart)
                                val cardFocus = shellFocus.detailFocus("chart:$chartKey")
                                PrismChartCard(
                                    title = chart.optString("title").ifBlank { "榜单" },
                                    artwork = chart.optString("coverImg").ifBlank { chart.optString("artwork") },
                                    preview = chartPreviews[chartId].orEmpty(),
                                    groupTitle = chartGroups[chartKey].orEmpty(),
                                    subtitle = chartSubtitleOf(chart),
                                    inlinePreview = inlineChartPreviewLines(chart),
                                    compact = !rowHasPreview,
                                    modifier = Modifier.weight(1f)
                                        .focusRequester(cardFocus)
                                        .then(trackCard(cardFocus, cardRow))
                                        .focusProperties {
                                            left = rowCards.getOrNull(column - 1) ?: FocusRequester.Cancel
                                            right = rowCards.getOrNull(column + 1) ?: FocusRequester.Cancel
                                        }
                                        .then(
                                            if (artistSeeds.isEmpty() && savedArtists.isEmpty() && savedAlbums.isEmpty() &&
                                                chart === activity.discoverySession.charts.firstOrNull()
                                            ) {
                                                Modifier.focusAnchor(shellFocus.discoverBelowFocus)
                                            } else {
                                                Modifier
                                            }
                                        )
                                        .then(stepRow(Key.DirectionUp, rowCards, column))
                                        .then(stepRow(Key.DirectionDown, rowCards, column))
                                        .then(
                                            if (artistSeeds.isEmpty() && savedArtists.isEmpty() && savedAlbums.isEmpty() && chunkIndex == 0) {
                                                belowUpReveals
                                            } else {
                                                Modifier
                                            }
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
