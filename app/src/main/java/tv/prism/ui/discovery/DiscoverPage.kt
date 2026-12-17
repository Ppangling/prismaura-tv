package tv.prism.ui.discovery

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import androidx.tv.material3.Text
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import tv.prism.CardFocusRow
import tv.prism.MainActivity
import tv.prism.TrackMenuTarget
import tv.prism.startBrowseQueueBackgroundFill
import tv.prism.catalog.Discovery
import tv.prism.library.LibraryState
import tv.prism.library.SavedSubject
import tv.prism.library.Song
import tv.prism.sources.Plugin
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.LocalShellTabActive
import tv.prism.ui.PrismOverlayState
import tv.prism.ui.PrismShellFocusState
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.anyShellOverlayOpen
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.FocusRowRevealSpec
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalMiniPlayerClearance
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismEmptyState
import tv.prism.ui.widgets.PrismInteractiveSurface
import tv.prism.ui.widgets.PrismPrimaryFirstRow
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
    discoverChartCols: Int,
    libraryState: LibraryState,
    mvCapableIds: Set<String>,
    navTabFocus: FocusRequester,
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    pageScope: CoroutineScope,
    onResetDiscoveryRoot: () -> Unit,
    onCloseChartDetail: () -> Unit,
    onOpenAppearanceSettings: () -> Unit,
    onOpenPhoneThemeHub: (FocusRequester?) -> Unit,
    onShowSubjectMenu: (Plugin, String, JSONObject, FocusRequester) -> Unit,
    onOpenSubject: (Song, String, String, Boolean) -> Unit,
) {
    var sheetPlayJob by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(chartSource == null) {
        if (chartSource == null) shellFocus.discoverAllChartsOpen = false
    }

    val selectedChart = discoverySession.chartSelection
    val item = browseItem
    val canHandleAllChartsBack = shellFocus.discoverAllChartsOpen &&
        item == null &&
        selectedChart == null &&
        !playerOpen &&
        !overlays.contentMenuOpen &&
        !overlays.importDialog &&
        !overlays.guideOpen &&
        overlays.pendingSong == null &&
        overlays.playerSourceChooser == null &&
        !phoneSessions.dialogVisible

    BackHandler(enabled = LocalShellTabActive.current && canHandleAllChartsBack) {
        shellFocus.discoverAllChartsOpen = false
        shellFocus.discoverReturnToAllCharts = true
    }

    fun playRemoteSheet(plugin: Plugin, sheet: JSONObject) {
        sheetPlayJob?.cancel()
        val intentGen = bumpPlaybackIntent()
        val sheetTitle = editorialSheetTitle(sheet)
        status = "正在加载「$sheetTitle」…"
        sheetPlayJob = lifecycleScope.launch {
            try {
                val loaded = plugins.client.callPage(plugin, "getMusicSheetInfo", 1, "musicList") { page ->
                    JSONArray().put(sheet).put(page)
                }
                if (playbackIntentGeneration != intentGen) return@launch
                val items = loaded.response.optJSONArray("musicList")
                val count = items?.length() ?: 0
                val songs = (0 until minOf(count, 200)).mapNotNull { items?.optJSONObject(it)?.let(plugin::song) }
                if (songs.isEmpty()) {
                    status = "「$sheetTitle」暂无可播放曲目"
                } else {
                    playCollection(songs)
                    if (!loaded.response.optBoolean("isEnd", true)) {
                        startBrowseQueueBackgroundFill(
                            plugin = plugin,
                            kind = "sheet",
                            item = sheet,
                            startPage = loaded.number,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (playbackIntentGeneration == intentGen) {
                    status = "加载歌单失败：${e.message ?: "未知错误"}"
                }
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        val headUp = Modifier.focusProperties { up = navTabFocus }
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
                onRefreshChart = chartSource?.let { src ->
                    { discoverySession.openChart(src, selectedChart) }
                },
            )
        } else if (shellFocus.discoverAllChartsOpen && chartSource != null) {
            AllChartsView(
                chartSource = chartSource,
                selectedChartGroup = discoverySession.selectedChartGroup,
                onSelectChartGroup = { discoverySession.selectedChartGroup = it },
                discoverChartCols = discoverChartCols,
                navTabFocus = navTabFocus,
                shellFocus = shellFocus,
                overlays = overlays,
                onBack = {
                    shellFocus.discoverAllChartsOpen = false
                    shellFocus.discoverReturnToAllCharts = true
                },
            )
        } else {
            DiscoverShelvesView(
                recommendationSource = recommendationSource,
                chartSource = chartSource,
                artistSeeds = artistSeeds,
                savedArtists = savedArtists,
                savedAlbums = savedAlbums,
                navTabFocus = navTabFocus,
                shellFocus = shellFocus,
                overlays = overlays,
                returnToAllChartsLink = shellFocus.discoverReturnToAllCharts,
                onConsumedReturnToAllCharts = { shellFocus.discoverReturnToAllCharts = false },
                onOpenAllCharts = {
                    if (chartSource != null) {
                        shellFocus.discoverReturnToAllCharts = false
                        shellFocus.discoverAllChartsOpen = true
                    }
                },
                onPlayRemoteSheet = ::playRemoteSheet,
                onShowSubjectMenu = onShowSubjectMenu,
                onOpenSubject = onOpenSubject,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ColumnScope.DiscoverShelvesView(
    recommendationSource: Plugin?,
    chartSource: Plugin?,
    artistSeeds: List<Song>,
    savedArtists: List<SavedSubject>,
    savedAlbums: List<SavedSubject>,
    navTabFocus: FocusRequester,
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    returnToAllChartsLink: Boolean,
    onConsumedReturnToAllCharts: () -> Unit,
    onOpenAllCharts: () -> Unit,
    onPlayRemoteSheet: (Plugin, JSONObject) -> Unit,
    onShowSubjectMenu: (Plugin, String, JSONObject, FocusRequester) -> Unit,
    onOpenSubject: (Song, String, String, Boolean) -> Unit,
) {
    val activity = LocalContext.current as MainActivity
    val viewport = LocalPrismViewport.current
    val tabActive = LocalShellTabActive.current
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val inTouchMode = rememberInTouchMode()
    val session = activity.discoverySession
    val mergedArtists = remember(savedArtists, artistSeeds) {
        mergeDiscoverArtists(savedArtists = savedArtists, artistSeeds = artistSeeds)
    }

    Box(Modifier.weight(1f).fillMaxWidth()) {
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

        val hasRecommendations = recommendationSource != null
        val hasCharts = chartSource != null
        val recommendations = session.recommendations
        val leadSheet = if (hasRecommendations) recommendations.firstOrNull() else null
        val shelfRecommendations = remember(hasRecommendations, recommendations) {
            if (hasRecommendations) recommendations.drop(1) else emptyList()
        }
        val allCharts = session.charts
        val firstChart = if (hasCharts) allCharts.firstOrNull() else null
        val firstChartId = firstChart?.optString("id").orEmpty()
        val firstChartPreview = if (firstChartId.isNotEmpty()) {
            session.chartPreviews[firstChartId].orEmpty()
        } else {
            emptyList()
        }
        val firstChartPreviewLoading = firstChartId.isNotEmpty() && firstChartId in session.chartPreviewLoadingIds
        val tagId = session.recommendationTag.optString("id")
        val leadTagLabel = session.recommendationTag.optString("title").trim().takeIf { tagId.isNotEmpty() }.orEmpty()
        val hasRecommendTags = recommendationSource?.capabilities?.has("recommendTags") == true ||
            session.recommendationTags.isNotEmpty() ||
            session.recommendationTagGroups.isNotEmpty()

        val showSpread = hasRecommendations || hasCharts
        val showRecommendationShelf = hasRecommendations
        val showSettingsFallbackRow = !hasRecommendations && !hasCharts && (mergedArtists.isNotEmpty || savedAlbums.isNotEmpty())
        val hasAnyUtilityContent = hasRecommendations || hasCharts || mergedArtists.isNotEmpty || savedAlbums.isNotEmpty()

        var nextRow = 0
        val spreadRow = if (showSpread) nextRow++ else -1
        val shelfRow = if (showRecommendationShelf) nextRow++ else -1
        if (mergedArtists.isNotEmpty) nextRow++ // artists header
        val artistListRow = if (mergedArtists.isNotEmpty) nextRow++ else -1
        if (savedAlbums.isNotEmpty()) nextRow++ // albums header
        val albumListRow = if (savedAlbums.isNotEmpty()) nextRow++ else -1
        val fallbackSettingsRow = if (showSettingsFallbackRow) nextRow++ else -1

        val fallbackLeadFocus = remember { FocusRequester() }
        val leadFocus = if (leadSheet != null && recommendationSource != null) {
            shellFocus.detailFocus("recommend:${recommendationSource.id}:${leadSheet.optString("id")}")
        } else {
            fallbackLeadFocus
        }
        val allChartsFocus = remember { FocusRequester() }
        val rankPreviewSongs = remember(firstChartPreview) { firstChartPreview.take(3) }
        val rankFocusKeys = remember(firstChartId, rankPreviewSongs) {
            tv.prism.ui.widgets.uniqueComposeKeys(rankPreviewSongs) { song ->
                "discover-rank:$firstChartId:${song.key}"
            }
        }
        val rankFocuses = rankFocusKeys.map { shellFocus.detailFocus(it) }
        val fallbackChartFocus = if (firstChart != null) {
            shellFocus.detailFocus("chart:${Discovery.chartIdentityKey(firstChart)}")
        } else {
            remember { FocusRequester() }
        }
        val chartRetryFocus = remember { FocusRequester() }
        val tagBarSelectedFocus = remember { FocusAnchor() }
        val settingsFallbackFocus = remember { FocusRequester() }
        val settingsFallbackCards = remember(settingsFallbackFocus) { listOf(settingsFallbackFocus) }

        val shelfCards = if (hasRecommendations) {
            shelfRecommendations.map {
                shellFocus.detailFocus("recommend:${recommendationSource.id}:${it.optString("id")}")
            }
        } else {
            emptyList()
        }
        val artistCards = mergedArtists.entries.map { shellFocus.detailFocus(it.focusKey) }
        val albumFocusKeys = remember(savedAlbums) {
            savedAlbums.map { subject -> "discover-album:${subject.key}" }
        }
        val albumCards = albumFocusKeys.map { shellFocus.detailFocus(it) }

        val shelfRows = buildList {
            if (shelfCards.isNotEmpty() && shelfRow >= 0) {
                add(CardFocusRow(shelfCards, shellFocus.recommendationRow) to shelfRow)
            }
            if (artistCards.isNotEmpty() && artistListRow >= 0) {
                add(CardFocusRow(artistCards, shellFocus.artistRow) to artistListRow)
            }
            if (albumCards.isNotEmpty() && albumListRow >= 0) {
                add(CardFocusRow(albumCards, shellFocus.albumRow) to albumListRow)
            }
            if (showSettingsFallbackRow && fallbackSettingsRow >= 0) {
                add(CardFocusRow(settingsFallbackCards) to fallbackSettingsRow)
            }
        }

        val spreadPrimaryTarget: () -> FocusRequester? = {
            when {
                hasRecommendations && (leadSheet != null || !session.recommendationLoading) -> leadFocus
                hasCharts && firstChartPreview.isNotEmpty() -> rankFocuses.first()
                hasCharts && firstChart != null -> fallbackChartFocus
                hasCharts && !session.chartLoading -> chartRetryFocus
                else -> null
            }
        }

        val canRestoreLink = tabActive && windowFocused && !activity.anyShellOverlayOpen(overlays) &&
            overlays.pendingSong == null && overlays.playerSourceChooser == null && activity.pendingReturnFocus.isBlank()
        LaunchedEffect(returnToAllChartsLink, canRestoreLink, inTouchMode) {
            if (!returnToAllChartsLink || !canRestoreLink) return@LaunchedEffect
            if (!inTouchMode) {
                val restored = hasCharts && allCharts.isNotEmpty() && allChartsFocus.requestAfterScroll {
                    shellFocus.discoverListState.scrollToItem(0)
                }
                if (!restored && !shellFocus.discoverContentEntry().requestIfAttached()) {
                    runCatching { navTabFocus.requestFocus() }
                }
            }
            // Consuming this key before the suspended focus request cancels the effect.
            onConsumedReturnToAllCharts()
        }

        fun focusSpreadTop() {
            focusScope.coroutineContext.cancelChildren()
            val target = spreadPrimaryTarget()
            if (target != null && runCatching { target.requestFocus() }.getOrDefault(false)) return
            focusScope.launch {
                runCatching { shellFocus.discoverListState.scrollToItem(0) }
                repeat(4) {
                    withFrameNanos { }
                    val candidate = spreadPrimaryTarget()
                    if (candidate != null && runCatching { candidate.requestFocus() }.getOrDefault(false)) return@launch
                }
                runCatching { navTabFocus.requestFocus() }
            }
        }

        fun stepDownFromSpread() {
            focusScope.coroutineContext.cancelChildren()
            if (showRecommendationShelf && tagBarSelectedFocus.requestIfAttached()) return
            if (showRecommendationShelf && shellFocus.recommendFirstCardFocus.requestIfAttached()) return
            val targetRow: Int
            val targetFocus: FocusRequester
            when {
                showRecommendationShelf && shelfRow >= 0 && shelfCards.isNotEmpty() -> {
                    targetRow = shelfRow
                    targetFocus = discoverRowMemory[shelfRow]?.takeIf { it in shelfCards } ?: shelfCards.first()
                }
                artistCards.isNotEmpty() && artistListRow >= 0 -> {
                    targetRow = artistListRow
                    targetFocus = discoverRowMemory[artistListRow]?.takeIf { it in artistCards } ?: artistCards.first()
                }
                albumCards.isNotEmpty() && albumListRow >= 0 -> {
                    targetRow = albumListRow
                    targetFocus = discoverRowMemory[albumListRow]?.takeIf { it in albumCards } ?: albumCards.first()
                }
                showSettingsFallbackRow && fallbackSettingsRow >= 0 -> {
                    targetRow = fallbackSettingsRow
                    targetFocus = settingsFallbackFocus
                }
                else -> {
                    shellFocus.miniAnchor.requestIfAttached()
                    return
                }
            }
            if (runCatching { targetFocus.requestFocus() }.getOrDefault(false)) return
            focusScope.launch {
                shellFocus.discoverListState.revealFocusRow(targetRow, motion)
                repeat(6) {
                    withFrameNanos { }
                    if (showRecommendationShelf && targetRow == shelfRow && tagBarSelectedFocus.requestIfAttached()) return@launch
                    if (runCatching { targetFocus.requestFocus() }.getOrDefault(false)) return@launch
                }
                shellFocus.miniAnchor.requestIfAttached()
            }
        }

        val belowTargetKind = when {
            !hasRecommendations && hasCharts -> "chart-spread"
            !hasRecommendations && !hasCharts && artistCards.isNotEmpty() -> "artists"
            !hasRecommendations && !hasCharts && albumCards.isNotEmpty() -> "albums"
            hasRecommendations && artistCards.isNotEmpty() -> "artists"
            hasRecommendations && albumCards.isNotEmpty() -> "albums"
            else -> ""
        }

        fun keepHorizontalFocus(index: Int, count: Int) = Modifier.focusProperties {
            if (index == 0) left = FocusRequester.Cancel
            if (index == count - 1) right = FocusRequester.Cancel
        }

        fun stepToTargetRow(
            direction: Key,
            originRequester: FocusRequester?,
            column: Int,
            next: Pair<CardFocusRow, Int>,
        ): Modifier {
            val (target, targetRow) = next
            return Modifier.onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown || event.key != direction) return@onPreviewKeyEvent false
                val x = originRequester?.let(::centerX)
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

        fun stepRow(direction: Key, row: List<FocusRequester>, column: Int): Modifier {
            val ordinal = shelfRows.indexOfFirst { it.first.cards === row }
            if (ordinal < 0) return Modifier
            val next = shelfRows.getOrNull(ordinal + if (direction == Key.DirectionUp) -1 else 1)
            if (next == null) {
                if (direction == Key.DirectionUp) {
                    return Modifier.onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp) {
                            when {
                                showRecommendationShelf && row !== shelfCards && tagBarSelectedFocus.attached -> {
                                    tagBarSelectedFocus.requestIfAttached()
                                }
                                showSpread -> focusSpreadTop()
                                else -> runCatching { navTabFocus.requestFocus() }
                            }
                            true
                        } else {
                            false
                        }
                    }
                }
                return Modifier.focusProperties { if (shellFocus.miniAnchor.attached) down = shellFocus.miniFocus }
            }
            return stepToTargetRow(direction, row.getOrNull(column), column, next)
        }

        fun stepDownFromShelfMore(moreFocus: FocusRequester): Modifier {
            val next = shelfRows.firstOrNull { it.second > shelfRow }
            return trackCard(moreFocus, shelfRow).then(
                if (next != null) {
                    stepToTargetRow(Key.DirectionDown, moreFocus, shelfCards.size, next)
                } else {
                    Modifier.focusProperties { if (shellFocus.miniAnchor.attached) down = shellFocus.miniFocus }
                },
            )
        }

        val defaultReveal = LocalBringIntoViewSpec.current
        val verticalReveal = remember(defaultReveal) {
            FocusRowRevealSpec(defaultReveal) { focusedDiscoverRow != null }
        }
        val compactBody = viewport.isCompactBody
        val short = viewport.isShortHeight
        val sectionGap = if (short) 12.dp else if (compactBody) 18.dp else 24.dp
        val artistAvatarSize = if (compactBody) 82.dp else if (short) 86.dp else 98.dp
        val albumCols = when {
            viewport.isUltraNarrowWidth -> 2
            compactBody -> 3
            viewport.isExpandedWidth -> 7
            else -> 5
        }
        val albumGap = if (compactBody) 12.dp else 20.dp
        val albumCardWidth = ((viewport.pageBodyWidth - 12.dp - albumGap * (albumCols - 1)) / albumCols.toFloat())
            .coerceAtLeast(88.dp)

        val sharedArtistSource = remember(mergedArtists) {
            val labels = mergedArtists.entries.map { it.sourceLabel }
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
        val currentSongKey = activity.queue.getOrNull(activity.queueIndex)?.key

        val listBottomPad = if (short) 2.dp else 4.dp
        val listTopFade = when {
            short -> 10.dp
            viewport.isExpandedWidth -> 16.dp
            else -> 20.dp
        }
        val listBottomFade = when {
            short -> 8.dp
            viewport.isExpandedWidth -> 10.dp
            else -> 16.dp
        }

        CompositionLocalProvider(LocalBringIntoViewSpec provides verticalReveal) {
            LazyColumn(
                state = shellFocus.discoverListState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = listBottomPad)
                    .viewportScrollFade(
                        shellFocus.discoverListState,
                        topFade = listTopFade,
                        bottomFade = listBottomFade,
                    ),
                verticalArrangement = Arrangement.Top,
                contentPadding = PaddingValues(top = 2.dp, bottom = maxOf(16.dp, LocalMiniPlayerClearance.current)),
            ) {
                if (showSpread) {
                    item(key = "discover-spread") {
                        DiscoverEditorialSpread(
                            showLead = hasRecommendations,
                            showChart = hasCharts,
                            leadSheet = leadSheet,
                            leadTagLabel = leadTagLabel,
                            recommendSourceName = recommendationSource?.displayName.orEmpty(),
                            recommendationLoading = session.recommendationLoading,
                            recommendationStatus = session.recommendationStatus,
                            onOpenLead = { sheet ->
                                recommendationSource?.let { src ->
                                    activity.openBrowse(src, sheet, "sheet", "recommend:${src.id}:${sheet.optString("id")}")
                                }
                            },
                            onPlayLead = { sheet ->
                                recommendationSource?.let { src -> onPlayRemoteSheet(src, sheet) }
                            },
                            onMenuLead = { sheet, focus ->
                                recommendationSource?.let { src -> onShowSubjectMenu(src, "sheet", sheet, focus) }
                            },
                            onRetryLead = {
                                recommendationSource?.let { src ->
                                    activity.lifecycleScope.launch {
                                        session.loadRecommendations(src, reset = true)
                                    }
                                }
                            },
                            onResetTag = if (tagId.isNotEmpty()) {
                                { session.recommendationTag = JSONObject().put("id", "").put("title", "推荐") }
                            } else {
                                null
                            },
                            leadFocus = leadFocus,
                            leadEntryAnchor = shellFocus.recommendEntryFocus,
                            firstChart = firstChart,
                            hasAnyCharts = allCharts.isNotEmpty(),
                            chartPreviewSongs = firstChartPreview,
                            chartLoading = session.chartLoading,
                            chartPreviewLoading = firstChartPreviewLoading,
                            chartStatus = session.chartStatus,
                            currentSongKey = currentSongKey,
                            onPlayChartSong = { song -> activity.playSingle(song) },
                            onChartSongMenu = { song, idx ->
                                val originKey = rankFocusKeys.getOrNull(idx) ?: "discover-rank:$firstChartId:${song.key}"
                                overlays.menuReturnFocus = shellFocus.detailFocus(originKey)
                                overlays.trackMenu = TrackMenuTarget(song, originFocus = originKey)
                            },
                            onOpenFirstChart = { chart ->
                                chartSource?.let { src -> session.openChart(src, chart) }
                            },
                            onFirstChartMenu = { chart, focus ->
                                chartSource?.let { src ->
                                    overlays.menuReturnFocus = focus
                                    overlays.subjectMenu = SavedSubject(src.id, "chart", chart, src.displayName)
                                }
                            },
                            onOpenAllCharts = onOpenAllCharts,
                            onRetryCharts = {
                                chartSource?.let { src ->
                                    activity.lifecycleScope.launch {
                                        session.loadCharts(src, force = true)
                                    }
                                }
                            },
                            allChartsFocus = allChartsFocus,
                            rankFocuses = rankFocuses,
                            fallbackChartFocus = fallbackChartFocus,
                            chartRetryFocus = chartRetryFocus,
                            chartEntryAnchor = if (belowTargetKind == "chart-spread") shellFocus.discoverBelowFocus else null,
                            upFocus = navTabFocus,
                            onStepDownFromSpread = ::stepDownFromSpread,
                            onFocusTracked = { req ->
                                shellFocus.discoverFocusMemory.value = req to spreadRow
                            },
                            modifier = discoverRow(spreadRow),
                            tagFocus = tagBarSelectedFocus,
                        )
                    }
                }

                if (showRecommendationShelf) {
                    item(key = "discover-recommendations") {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides defaultReveal) {
                            RecommendationShelf(
                                sourceName = recommendationSource.displayName,
                                recommendations = recommendations,
                                recommendationTags = session.recommendationTags,
                                recommendationPinnedCount = session.recommendationPinnedCount,
                                recommendationTag = session.recommendationTag,
                                recommendationLoading = session.recommendationLoading,
                                recommendationMore = session.recommendationMore,
                                recommendationStatus = session.recommendationStatus,
                                onSelectTag = { session.recommendationTag = it },
                                onMore = {
                                    activity.lifecycleScope.launch {
                                        session.loadRecommendations(recommendationSource, append = true)
                                    }
                                },
                                up = leadFocus,
                                entry = shellFocus.recommendEntryFocus,
                                firstCard = shellFocus.recommendFirstCardFocus,
                                below = shellFocus.discoverBelowFocus,
                                cardFocus = { sheet -> shellFocus.detailFocus("recommend:${recommendationSource.id}:${sheet.optString("id")}") },
                                edges = { index ->
                                    val req = shelfCards.getOrNull(index)
                                    if (req != null) {
                                        trackCard(req, shelfRow).then(stepRow(Key.DirectionDown, shelfCards, index))
                                    } else {
                                        Modifier
                                    }
                                },
                                rowState = shellFocus.recommendationRow,
                                onMenu = { item, focus -> onShowSubjectMenu(recommendationSource, "sheet", item, focus) },
                                modifier = discoverRow(shelfRow).padding(top = if (short) 8.dp else 12.dp),
                                currentSource = recommendationSource,
                                recommendationTagGroups = session.recommendationTagGroups,
                                hasRecommendTags = hasRecommendTags,
                                skipLeadingItem = true,
                                tagBarSelectedFocus = tagBarSelectedFocus,
                                onUpFromTagBar = ::focusSpreadTop,
                                onUpFromShelf = ::focusSpreadTop,
                                moreEdges = ::stepDownFromShelfMore,
                                miniAnchor = shellFocus.miniAnchor,
                            ) {
                                activity.openBrowse(recommendationSource, it, "sheet", "recommend:${recommendationSource.id}:${it.optString("id")}")
                            }
                        }
                    }
                }

                if (mergedArtists.isNotEmpty) {
                    item(key = "discover-artists-title") {
                        DiscoverShelfHeader(
                            title = mergedArtists.sectionTitle,
                            sourceLabel = sharedArtistSource,
                            topPadding = if (showSpread || showRecommendationShelf) sectionGap else 0.dp,
                            compactBody = compactBody,
                            short = short,
                        )
                    }
                    item(key = "discover-artists") {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides defaultReveal) {
                            LazyRow(
                                state = shellFocus.artistRow,
                                modifier = discoverRow(artistListRow),
                                horizontalArrangement = Arrangement.spacedBy(if (compactBody) 14.dp else 20.dp),
                                contentPadding = PaddingValues(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 6.dp),
                            ) {
                                itemsIndexed(
                                    mergedArtists.entries,
                                    key = { _, entry -> entry.focusKey },
                                ) { index, entry ->
                                    val cardFocus = artistCards[index]
                                    val cardSubtitle = when {
                                        sharedArtistSource.isNotEmpty() -> ""
                                        entry.sourceLabel.isNotBlank() -> entry.sourceLabel
                                        else -> ""
                                    }
                                    DiscoverArtistAvatarCard(
                                        title = entry.title,
                                        artwork = entry.artwork,
                                        subtitle = cardSubtitle,
                                        avatarSize = artistAvatarSize,
                                        modifier = Modifier
                                            .focusRequester(cardFocus)
                                            .then(trackCard(cardFocus, artistListRow))
                                            .then(keepHorizontalFocus(index, artistCards.size))
                                            .then(
                                                if (belowTargetKind == "artists" && index == 0) {
                                                    Modifier.focusAnchor(shellFocus.discoverBelowFocus)
                                                } else {
                                                    Modifier
                                                },
                                            )
                                            .then(stepRow(Key.DirectionUp, artistCards, index))
                                            .then(stepRow(Key.DirectionDown, artistCards, index)),
                                        shelfFocused = focusedShelfCard === cardFocus,
                                        onLongPress = {
                                            when (entry) {
                                                is DiscoverArtistEntry.Saved -> {
                                                    overlays.menuReturnFocus = cardFocus
                                                    overlays.subjectMenu = entry.subject
                                                }
                                                is DiscoverArtistEntry.Seed -> {
                                                    onOpenSubject(entry.song, "artist", entry.focusKey, true)
                                                }
                                            }
                                        },
                                    ) {
                                        when (entry) {
                                            is DiscoverArtistEntry.Saved -> {
                                                activity.openSavedSubject(entry.subject, originFocus = entry.focusKey)
                                            }
                                            is DiscoverArtistEntry.Seed -> {
                                                onOpenSubject(entry.song, "artist", entry.focusKey, false)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (savedAlbums.isNotEmpty()) {
                    item(key = "discover-albums-title") {
                        DiscoverShelfHeader(
                            title = "收藏专辑",
                            sourceLabel = sharedAlbumSource,
                            topPadding = if (showSpread || showRecommendationShelf || mergedArtists.isNotEmpty) sectionGap else 0.dp,
                            compactBody = compactBody,
                            short = short,
                        )
                    }
                    item(key = "discover-albums") {
                        CompositionLocalProvider(LocalBringIntoViewSpec provides defaultReveal) {
                            LazyRow(
                                state = shellFocus.albumRow,
                                modifier = discoverRow(albumListRow),
                                horizontalArrangement = Arrangement.spacedBy(albumGap),
                                contentPadding = PaddingValues(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 6.dp),
                            ) {
                                itemsIndexed(
                                    savedAlbums,
                                    key = { index, _ -> albumFocusKeys[index] },
                                ) { index, subject ->
                                    val focusKey = albumFocusKeys[index]
                                    val cardFocus = albumCards[index]
                                    DiscoverEditorialSquareTile(
                                        title = subject.title,
                                        artwork = subject.artwork,
                                        subtitle = if (sharedAlbumSource.isNotEmpty()) "" else subject.sourceName.trim(),
                                        cardWidth = albumCardWidth,
                                        modifier = Modifier
                                            .focusRequester(cardFocus)
                                            .then(trackCard(cardFocus, albumListRow))
                                            .then(keepHorizontalFocus(index, albumCards.size))
                                            .then(
                                                if (belowTargetKind == "albums" && index == 0) {
                                                    Modifier.focusAnchor(shellFocus.discoverBelowFocus)
                                                } else {
                                                    Modifier
                                                },
                                            )
                                            .then(stepRow(Key.DirectionUp, albumCards, index))
                                            .then(stepRow(Key.DirectionDown, albumCards, index)),
                                        shelfFocused = focusedShelfCard === cardFocus,
                                        onLongPress = {
                                            overlays.menuReturnFocus = cardFocus
                                            overlays.subjectMenu = subject
                                        },
                                    ) {
                                        activity.openSavedSubject(subject, originFocus = focusKey)
                                    }
                                }
                            }
                        }
                    }
                }

                if (showSettingsFallbackRow) {
                    item(key = "discover-settings-fallback") {
                        DiscoverSettingsFallbackRow(
                            onOpenSettings = {
                                activity.settingsViewModel.open("推荐")
                                activity.page = "plugins"
                            },
                            modifier = discoverRow(fallbackSettingsRow)
                                .padding(top = sectionGap, start = 4.dp, end = 4.dp)
                                .focusRequester(settingsFallbackFocus)
                                .then(trackCard(settingsFallbackFocus, fallbackSettingsRow))
                                .focusProperties {
                                    left = FocusRequester.Cancel
                                    right = FocusRequester.Cancel
                                    if (shellFocus.miniAnchor.attached) down = shellFocus.miniFocus
                                }
                                .then(stepRow(Key.DirectionUp, settingsFallbackCards, 0)),
                        )
                    }
                }

                if (!hasAnyUtilityContent) {
                    item(key = "discover-empty") {
                        PrismEmptyState(
                            session.chartStatus.ifBlank { "需要提供推荐歌单或榜单的可用音源" },
                            "音源管理",
                            {
                                activity.settingsViewModel.open("音源")
                                activity.page = "plugins"
                            },
                            Modifier.focusAnchor(shellFocus.discoverEntryFocus).focusProperties {
                                up = navTabFocus
                                if (shellFocus.miniAnchor.attached) down = shellFocus.miniFocus
                            },
                        )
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
                fontFamily = FontFamily.Serif,
                fontSize = if (compactBody) 18.sp else if (short) 19.sp else 20.sp,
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
                    fontWeight = FontWeight.Medium,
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
                bottom = if (short) 4.dp else 8.dp,
            ),
        gap = 10.dp,
        fillMaxWidth = true,
    )
}

@Composable
private fun DiscoverSettingsFallbackRow(
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    PrismInteractiveSurface(
        onClick = onOpenSettings,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        focusScale = 1f,
        focusRing = c.focus,
        revealOnFocus = false,
        backgroundColor = c.lift,
        borderColor = c.line,
        role = Role.Button,
        contentDescription = "设置推荐音源",
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) { focused ->
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Glyph("fader", Modifier.size(18.dp), if (focused) c.focus else c.muted)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "设置推荐音源",
                    color = c.foreground,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
                Text(
                    text = "当前没有可用的推荐歌单或榜单",
                    color = c.muted,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Glyph("chevR", Modifier.size(14.dp), if (focused) c.focus else c.muted)
        }
    }
}
