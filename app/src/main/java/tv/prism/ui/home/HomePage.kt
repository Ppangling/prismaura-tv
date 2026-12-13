package tv.prism.ui.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import tv.prism.library.LibraryState
import tv.prism.library.MusicPlaylist
import tv.prism.library.Song
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.FocusRowRevealSpec
import tv.prism.ui.widgets.LocalMiniPlayerClearance
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalMarqueeSuspended
import tv.prism.ui.widgets.revealFocusRow
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.downTo
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.HomeSourceGuide
import tv.prism.ui.widgets.PrismHero
import tv.prism.ui.widgets.AuraRadioCard
import tv.prism.ui.widgets.AuraHotCard
import tv.prism.ui.widgets.upTo
import tv.prism.ui.widgets.PrismShelfHeader
import tv.prism.ui.widgets.LocalListScrolling
import tv.prism.ui.widgets.PrismCoverCard
import tv.prism.ui.widgets.PrismSheetCard
import tv.prism.ui.widgets.resolveCollectionArtworks
import tv.prism.ui.widgets.uniqueComposeKeys
import tv.prism.ui.widgets.viewportScrollFade

internal data class HomePageState(
    val library: LibraryState,
    val hiddenShelves: Set<String>,
    val hasActiveSources: Boolean,
    val hasInstalledSources: Boolean,
    val hasQueue: Boolean,
    val song: Song?,
    val playing: Boolean,
    val updateVersion: String?,
    val radioActive: Boolean,
    val radioLoading: Boolean,
    val radioStatus: String,
    val hasChartSource: Boolean,
    val chartLoading: Boolean,
    val chartTitle: String,
    val chartStatus: String,
)

internal data class HomePageFocus(
    val nav: FocusRequester,
    val mini: FocusRequester,
    val hero: FocusAnchor,
    val guideHelp: FocusRequester,
    val body: FocusAnchor,
    val player: FocusAnchor,
    val update: FocusAnchor,
    val radio: FocusAnchor,
    val list: LazyListState,
    val rows: MutableMap<String, LazyListState>,
    val card: (String) -> FocusRequester,
    val entry: () -> FocusAnchor?,
)

internal data class HomePageActions(
    val showUpdate: () -> Unit,
    val skipUpdate: () -> Unit,
    val openSources: (Boolean) -> Unit,
    val showGuide: () -> Unit,
    val continuePlayback: () -> Unit,
    val startRadio: () -> Unit,
    val openRadioMenu: () -> Unit,
    val openChart: () -> Unit,
    val discover: () -> Unit,
    val manageShelves: () -> Unit,
    val openPlaylists: (HomePlaylistOrigin) -> Unit,
    val playShelf: (List<Song>) -> Unit,
    val playSong: (Song) -> Unit,
    val openTrackMenu: (Song, String?, FocusRequester, String) -> Unit,
)

private data class HomeShelf(
    val id: String, val title: String, val songs: List<Song> = emptyList(),
    val playlists: List<MusicPlaylist> = emptyList(),
) {
    val covers = songs.distinctBy(Song::key).take(20)
    val cardKeys = if (playlists.isEmpty()) covers.map(Song::key) else playlists.map(MusicPlaylist::id)
}

internal const val HOME_PLAYLISTS = "playlists"
internal data class HomePlaylistOrigin(val playlistId: String? = null)
internal val homeSectionOptions = listOf(
    "favorites" to "我的收藏", "recent" to "最近播放", "frequent" to "近四周常听",
    HOME_PLAYLISTS to "我的歌单",
)

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun HomePage(
    state: HomePageState,
    focus: HomePageFocus,
    actions: HomePageActions,
    returnToPlaylist: HomePlaylistOrigin?,
    onPlaylistFocusRestored: () -> Unit,
    onCardFocused: (FocusRequester) -> Unit,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val inTouchMode = rememberInTouchMode()
    val latestInTouchMode by rememberUpdatedState(inTouchMode)
    val scope = rememberCoroutineScope()
    val hiddenShelves = state.hiddenShelves
    val showPlaylists = HOME_PLAYLISTS !in hiddenShelves && state.library.playlists.isNotEmpty()
    val frequent =
        remember(state.library.listens) { state.library.frequent(System.currentTimeMillis()) }
    val homeShelves =
        remember(state.library, frequent, hiddenShelves) {
            buildList {
                if (frequent.isNotEmpty() && "frequent" !in hiddenShelves)
                    add(HomeShelf("frequent", "近四周常听", frequent))
                if ("favorites" !in hiddenShelves)
                    add(HomeShelf("favorites", "我的收藏", state.library.favorites))
                if ("recent" !in hiddenShelves)
                    add(HomeShelf("recent", "最近播放", state.library.recent))
                if (showPlaylists)
                    add(HomeShelf(HOME_PLAYLISTS, "我的歌单", playlists = state.library.playlists))
            }
        }
    /* 首页每一行都是独立的横向行，而几何搜索只看得到视口里的节点：下一行
    还在屏幕外时按「下」，它找不到正下方的候选，就横向落到同排最右侧
    那张卡片上——方向键看起来"崩了"。所以行与行之间的上下落点在这里
    点名：列号相同，下一行更短时取它的最后一列。 */
    val visibleShelves = remember(homeShelves) { homeShelves.filter { it.cardKeys.isNotEmpty() } }
    val shelfCards =
        remember(visibleShelves, focus.card) {
            visibleShelves.map { shelf -> shelf.cardKeys.map { focus.card("home:${shelf.id}:$it") } }
        }
    val allPlaylistsFocus = focus.card("home:$HOME_PLAYLISTS:view-all")
    LaunchedEffect(returnToPlaylist) {
        val origin = returnToPlaylist ?: return@LaunchedEffect
        val shouldAutoFocus = !latestInTouchMode
        val shelfIndex = visibleShelves.indexOfFirst { it.id == HOME_PLAYLISTS }
        var restored = false
        if (shelfIndex >= 0) {
            val shelf = visibleShelves[shelfIndex]
            val cardIndex = shelf.cardKeys.indexOf(origin.playlistId)
            val rowState = focus.rows.getOrPut(HOME_PLAYLISTS) { LazyListState() }
            val target = shelfCards[shelfIndex].getOrNull(cardIndex) ?: allPlaylistsFocus
            withFrameNanos {}
            if (shouldAutoFocus) {
                restored = target.requestAfterScroll {
                    focus.list.revealFocusRow(shelfIndex + 1, motion = false)
                    if (cardIndex >= 0) rowState.scrollToItem(cardIndex)
                }
            } else {
                focus.list.revealFocusRow(shelfIndex + 1, motion = false)
                if (cardIndex >= 0) rowState.scrollToItem(cardIndex)
                restored = true
            }
        }
        if (!restored && shouldAutoFocus && !focus.entry().requestIfAttached()) focus.nav.requestFocus()
        onPlaylistFocusRestored()
    }
    val rowMemory = remember { mutableMapOf<String, Pair<String, Int>>() }
    val focusScope = rememberCoroutineScope()
    val motion = LocalAuraMotion.current
    val marqueeSuspended = LocalMarqueeSuspended.current
    val currentMotion by rememberUpdatedState(motion)
    fun effectiveMotion() = currentMotion && !marqueeSuspended()
    var holdReveal by remember { mutableStateOf(false) }
    var holdRevealJob by remember { mutableStateOf<Job?>(null) }
    var focusMove by remember { mutableStateOf<Job?>(null) }
    var focusMoveRow by remember { mutableStateOf(-1) }
    fun focusHeader() {
        focusMove?.cancel()
        holdRevealJob?.cancel()
        focusMoveRow = -1
        holdReveal = false
        focusMove = focusScope.launch {
            focus.list.scrollToItem(0)
            // Resolve the target after the lazy header has been brought back into view.
            withFrameNanos {}
            if (!focus.update.requestIfAttached() && !focus.hero.requestIfAttached() &&
                !focus.player.requestIfAttached()
            ) focus.nav.requestFocus()
        }
    }

    fun focusCard(row: Int, column: Int) {
        val cards = shelfCards.getOrNull(row).orEmpty()
        if (cards.isEmpty()) return
        val shelf = visibleShelves[row]
        val remembered = rowMemory[shelf.id]?.let { (key, oldIndex) ->
            shelf.cardKeys.indexOf(key).takeIf { it >= 0 } ?: oldIndex
        }
        val col = (remembered ?: column).coerceIn(0, cards.lastIndex)
        val rowState = focus.rows.getOrPut(shelf.id) { LazyListState() }
        holdRevealJob?.cancel()
        holdReveal = false
        // Move focus immediately when the target card is already mounted; LaunchedEffect(focusedShelfId)
        // scrolls the shelf in parallel instead of holding the focus ring behind the scroll animation.
        if (runCatching { cards[col].requestFocus() }.getOrDefault(false)) {
            focusMove?.cancel()
            focusMoveRow = -1
            return
        }
        if (focusMove?.isActive == true && focusMoveRow == row) return
        focusMove?.cancel()
        focusMoveRow = row
        focusMove = focusScope.launch {
            try {
                focus.list.revealFocusRow(row + 1, effectiveMotion())
                if (!cards[col].requestAfterScroll { rowState.scrollToItem(col) }) {
                    focus.entry().requestIfAttached()
                }
            } finally {
                if (focusMoveRow == row) focusMoveRow = -1
            }
        }
    }
    fun downToCard(row: Int, column: Int) =
        Modifier.onPreviewKeyEvent { event ->
            if (
                event.type == KeyEventType.KeyDown &&
                    event.key == Key.DirectionDown &&
                    row in shelfCards.indices
            ) {
                focusCard(row, column)
                true
            } else false
        }
    var focusedShelfId by remember { mutableStateOf<String?>(null) }
    val defaultReveal = LocalBringIntoViewSpec.current
    val verticalReveal = remember(defaultReveal) {
        FocusRowRevealSpec(defaultReveal) { focusedShelfId != null || holdReveal }
    }
    LaunchedEffect(focusedShelfId) {
        val id = focusedShelfId ?: return@LaunchedEffect
        if (!marqueeSuspended()) withFrameNanos {}
        val index = visibleShelves.indexOfFirst { it.id == id }
        if (index >= 0) focus.list.revealFocusRow(index + 1, effectiveMotion())
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides verticalReveal) {
    LazyColumn(
        modifier =
            Modifier.fillMaxSize()
                .padding(bottom = 10.dp)
                .viewportScrollFade(focus.list)
                .focusAnchor(focus.body)
                .focusRestorer()
                .focusGroup(),
        state = focus.list,
        contentPadding = PaddingValues(top = 6.dp, bottom = maxOf(16.dp, LocalMiniPlayerClearance.current)),
    ) {
        item(key = "home-header") {
            Column {
                if (state.updateVersion != null) {
                    val skipUpdateFocus = remember { FocusRequester() }
                    val compactUpdate = viewport.isCompactWidth
                    FlowRow(
                        Modifier.fillMaxWidth().padding(bottom = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(if (compactUpdate) 8.dp else 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val promptEdges =
                            Modifier.focusProperties {
                                up = focus.nav
                                downTo(focus.hero)
                            }
                        Text(
                            "新版本 ${state.updateVersion}",
                            color = c.accent,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.align(Alignment.CenterVertically),
                        )
                        PrismAction(
                            "查看更新",
                            actions.showUpdate,
                            modifier =
                                Modifier.align(Alignment.CenterVertically)
                                    .focusAnchor(focus.update)
                                    .focusProperties {
                                        left = FocusRequester.Cancel
                                        right = skipUpdateFocus
                                    }
                                    .onFocusChanged {
                                        if (it.hasFocus) onCardFocused(focus.update.requester)
                                    }
                                    .then(promptEdges),
                            compact = compactUpdate,
                        )
                        PrismAction(
                            "忽略",
                            {
                                actions.skipUpdate()
                                scope.launch {
                                    withFrameNanos {}
                                    focus.hero.requestIfAttached()
                                }
                            },
                            Modifier.align(Alignment.CenterVertically)
                                .focusRequester(skipUpdateFocus)
                                .focusProperties {
                                    left = focus.update.requester
                                    right = FocusRequester.Cancel
                                }
                                .onFocusChanged {
                                    if (it.hasFocus) onCardFocused(skipUpdateFocus)
                                }
                                .then(promptEdges),
                            compact = compactUpdate,
                        )
                    }
                }
                val showHomePlayer = state.hasActiveSources || state.hasQueue
                if (!state.hasActiveSources) {
                    val installed = state.hasInstalledSources
                    val guideEdges =
                        Modifier.onFocusChanged {
                                if (it.isFocused) {
                                    onCardFocused(focus.hero.requester)
                                    scope.launch { focus.list.scrollToItem(0) }
                                }
                            }
                            .focusProperties {
                                up =
                                    if (state.updateVersion != null && focus.update.attached)
                                        focus.update.requester
                                    else focus.nav
                                if (showHomePlayer) downTo(focus.player)
                            }
                    val helpEdges =
                        Modifier.focusRequester(focus.guideHelp)
                            .onFocusChanged {
                                if (it.isFocused) {
                                    onCardFocused(focus.guideHelp)
                                    scope.launch { focus.list.scrollToItem(0) }
                                }
                            }
                            .focusProperties {
                                up =
                                    if (state.updateVersion != null && focus.update.attached)
                                        focus.update.requester
                                    else focus.nav
                                if (showHomePlayer) downTo(focus.player)
                            }
                    val downFromGuide = if (!showHomePlayer) downToCard(0, 0) else Modifier
                    HomeSourceGuide(
                        installed,
                        Modifier.focusAnchor(focus.hero).then(guideEdges).then(downFromGuide),
                        helpEdges.then(downFromGuide),
                        onAdd = { actions.openSources(!installed) },
                        onHelp = actions.showGuide,
                        showOnboardingSteps = !installed && visibleShelves.isEmpty() && !showHomePlayer,
                    )
                    Spacer(Modifier.height(14.dp))
                }
                if (showHomePlayer) {
                    val heroAnchor = if (!state.hasActiveSources) focus.player else focus.hero
                    val hotCardFocus = focus.card("home:hot-chart")
                    Box(Modifier.fillMaxWidth()) {
                        val discoverActionAnchor = remember { FocusAnchor() }
                        val manageShelvesFocus = remember { FocusRequester() }
                        val wide = viewport.isTwoColumnHomeHeroCapable
                        val currentWide by rememberUpdatedState(wide)
                        val railWidth = if (viewport.isExpandedWidth) {
                            288.dp
                        } else {
                            minOf(288.dp, viewport.pageBodyWidth * .42f)
                        }
                        val heroCompact = !viewport.isExpandedWidth
                        val compactWidth = viewport.isCompactWidth
                        Column(Modifier.fillMaxWidth()) {
                        /* Single-tree adaptive layout: wide (isTwoColumnHomeHeroCapable) places PrismHero
                           on the left and the two rail cards stacked on the right; compact stacks full-width
                           152.dp PrismHero above a 2-column 84.dp row without unmounting FocusRequesters. */
                        Layout(
                            modifier = Modifier.fillMaxWidth(),
                            content = {
                                PrismHero(
                                    song = state.song,
                                    onContinue = actions.continuePlayback,
                                    continueAnchor = heroAnchor,
                                    compactOverride = heroCompact,
                                    /* Keep the card clear of the clipped page edge so the focus
                                    ring reads as a frame, not as something the screen cut. */
                                    modifier =
                                        Modifier.onFocusChanged {
                                                if (it.hasFocus) {
                                                    onCardFocused(heroAnchor.requester)
                                                    if (focus.list.firstVisibleItemIndex == 0 && focus.list.firstVisibleItemScrollOffset > 0) {
                                                        scope.launch { focus.list.scrollToItem(0) }
                                                    }
                                                }
                                            }
                                            .focusProperties {
                                                left = FocusRequester.Cancel
                                                if (wide) {
                                                    if (focus.radio.attached) right = focus.radio.requester
                                                    if (0 !in shelfCards.indices && discoverActionAnchor.attached) {
                                                        down = discoverActionAnchor.requester
                                                    }
                                                } else {
                                                    right = FocusRequester.Cancel
                                                    if (focus.radio.attached) down = focus.radio.requester
                                                }
                                            }
                                            .onPreviewKeyEvent { event ->
                                                if (event.type != KeyEventType.KeyDown)
                                                    return@onPreviewKeyEvent false
                                                when (event.key) {
                                                    Key.DirectionUp ->
                                                        (!state.hasActiveSources && focus.hero.requestIfAttached()) ||
                                                            focus.update.requestIfAttached() || focus.nav.requestFocus()
                                                    Key.DirectionDown ->
                                                        if (currentWide && 0 in shelfCards.indices) {
                                                            focusCard(0, 0)
                                                            true
                                                        } else if (currentWide && 0 !in shelfCards.indices && discoverActionAnchor.requestIfAttached()) {
                                                            true
                                                        } else false
                                                    else -> false
                                                }
                                            },
                                    hasSources = state.hasActiveSources,
                                    favorite =
                                        state.song?.let { s ->
                                            state.library.favorites.any { it.key == s.key }
                                        } == true,
                                    playing = state.playing,
                                    onLongPress =
                                        state.song?.let { current ->
                                            {
                                                actions.openTrackMenu(
                                                    current,
                                                    null,
                                                    heroAnchor.requester,
                                                    "home:hero",
                                                )
                                            }
                                        },
                                )
                                /* The rail carries what the hero cannot: the strand you were just
                                listening to, and what is moving right now. The padding keeps
                                the cards' focus scale inside the page clip, like the hero. */
                                AuraRadioCard(
                                    state.radioActive,
                                    state.radioLoading,
                                    state.radioStatus,
                                    actions.startRadio,
                                    Modifier.focusAnchor(focus.radio)
                                        .onFocusChanged {
                                            if (it.hasFocus) onCardFocused(focus.radio.requester)
                                        }
                                        .focusProperties {
                                            val topUp =
                                                if (!state.hasActiveSources && focus.hero.attached)
                                                    focus.hero.requester
                                                else if (
                                                    state.updateVersion != null && focus.update.attached
                                                )
                                                    focus.update.requester
                                                else focus.nav
                                            if (wide) {
                                                up = topUp
                                                down = hotCardFocus
                                                if (heroAnchor.attached) left = heroAnchor.requester
                                                right = FocusRequester.Cancel
                                            } else {
                                                up = if (heroAnchor.attached) heroAnchor.requester else topUp
                                                left = FocusRequester.Cancel
                                                right = hotCardFocus
                                            }
                                        }
                                        .onPreviewKeyEvent { event ->
                                            if (
                                                !currentWide &&
                                                    event.type == KeyEventType.KeyDown &&
                                                    event.key == Key.DirectionDown
                                            ) {
                                                when {
                                                    0 in shelfCards.indices -> {
                                                        focusCard(0, 0)
                                                        true
                                                    }
                                                    discoverActionAnchor.requestIfAttached() -> true
                                                    else -> false
                                                }
                                            } else false
                                        },
                                    onLongPress = actions.openRadioMenu,
                                )
                                AuraHotCard(
                                    title = state.chartTitle,
                                    onOpen = actions.openChart,
                                    status =
                                        if (!state.hasChartSource) "添加支持榜单的音源"
                                        else state.chartStatus.ifBlank {
                                            if (inTouchMode) "暂未获取榜单，轻点重试" else "暂未获取榜单，确定重试"
                                        },
                                    loading = state.chartLoading,
                                    modifier =
                                        Modifier.focusRequester(hotCardFocus)
                                            .onFocusChanged {
                                                if (it.hasFocus) onCardFocused(hotCardFocus)
                                            }
                                            .focusProperties {
                                                val topUp =
                                                    if (!state.hasActiveSources && focus.hero.attached)
                                                        focus.hero.requester
                                                    else if (
                                                        state.updateVersion != null && focus.update.attached
                                                    )
                                                        focus.update.requester
                                                    else focus.nav
                                                if (wide) {
                                                    upTo(focus.radio)
                                                    if (heroAnchor.attached) left = heroAnchor.requester
                                                } else {
                                                    up = if (heroAnchor.attached) heroAnchor.requester else topUp
                                                    if (focus.radio.attached) left = focus.radio.requester
                                                }
                                                if (0 !in shelfCards.indices && discoverActionAnchor.attached) {
                                                    down = discoverActionAnchor.requester
                                                }
                                                right = FocusRequester.Cancel
                                            }
                                            .onPreviewKeyEvent { event ->
                                                if (
                                                    event.type == KeyEventType.KeyDown &&
                                                        event.key == Key.DirectionDown &&
                                                        0 !in shelfCards.indices &&
                                                        discoverActionAnchor.requestIfAttached()
                                                ) {
                                                    true
                                                } else false
                                            }
                                            .then(downToCard(0, 0)),
                                )
                            },
                        ) { measurables, constraints ->
                            val totalW = constraints.maxWidth
                            val sideInset = 10.dp.roundToPx()
                            if (wide) {
                                val rowGap = 14.dp.roundToPx()
                                val railOuterW = railWidth.roundToPx().coerceAtMost(totalW)
                                val heroOuterW = (totalW - rowGap - railOuterW).coerceAtLeast(0)
                                val heroW = (heroOuterW - sideInset).coerceAtLeast(0)
                                val railH = 172.dp.roundToPx()
                                val railVertPad = 4.dp.roundToPx()
                                val railGap = 12.dp.roundToPx()
                                val cardW = (railOuterW - sideInset * 2).coerceAtLeast(0)
                                val cardH = ((railH - railVertPad * 2 - railGap) / 2).coerceAtLeast(0)
                                val heroPlaceable = measurables[0].measure(
                                    Constraints(
                                        minWidth = heroW,
                                        maxWidth = heroW,
                                        minHeight = railH,
                                        maxHeight = Constraints.Infinity,
                                    ),
                                )
                                val radioPlaceable = measurables[1].measure(Constraints.fixed(cardW, cardH))
                                val hotPlaceable = measurables[2].measure(Constraints.fixed(cardW, cardH))
                                val totalH = maxOf(heroPlaceable.height, railH)
                                val railX = heroOuterW + rowGap + sideInset
                                layout(totalW, totalH) {
                                    heroPlaceable.placeRelative(sideInset, 0)
                                    radioPlaceable.placeRelative(railX, railVertPad)
                                    hotPlaceable.placeRelative(railX, railVertPad + cardH + railGap)
                                }
                            } else {
                                val innerW = (totalW - sideInset * 2).coerceAtLeast(0)
                                val minHeroH = 152.dp.roundToPx()
                                val stackGap = 12.dp.roundToPx()
                                val colGap = (if (compactWidth) 8.dp else 12.dp).roundToPx()
                                val cardH = (84.dp * fontScale.coerceIn(1f, 1.32f)).roundToPx()
                                val bottomPad = 4.dp.roundToPx()
                                val leftCardW = ((innerW - colGap) / 2).coerceAtLeast(0)
                                val rightCardW = (innerW - colGap - leftCardW).coerceAtLeast(0)
                                val heroPlaceable = measurables[0].measure(
                                    Constraints(minWidth = innerW, maxWidth = innerW, minHeight = minHeroH, maxHeight = Constraints.Infinity),
                                )
                                val radioPlaceable = measurables[1].measure(Constraints.fixed(leftCardW, cardH))
                                val hotPlaceable = measurables[2].measure(Constraints.fixed(rightCardW, cardH))
                                val cardsY = heroPlaceable.height + stackGap
                                val totalH = cardsY + cardH + bottomPad
                                layout(totalW, totalH) {
                                    heroPlaceable.placeRelative(sideInset, 0)
                                    radioPlaceable.placeRelative(sideInset, cardsY)
                                    hotPlaceable.placeRelative(sideInset + leftCardW + colGap, cardsY)
                                }
                            }
                        }
                        if (visibleShelves.isEmpty() && state.hasActiveSources) {
                            Spacer(Modifier.height(14.dp))
                            Column(Modifier.padding(horizontal = 10.dp)) {
                                Text("把喜欢的音乐留在首页，随时接着听", color = c.muted, fontSize = 13.sp)
                                Spacer(Modifier.height(8.dp))
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    PrismAction(
                                        "去发现挑选音乐",
                                        actions.discover,
                                        Modifier.focusAnchor(discoverActionAnchor)
                                            .focusProperties {
                                                up = if (heroAnchor.attached) heroAnchor.requester else focus.nav
                                                left = FocusRequester.Cancel
                                                right = manageShelvesFocus
                                            }
                                            .onFocusChanged {
                                                if (it.hasFocus) onCardFocused(discoverActionAnchor.requester)
                                            },
                                        primary = true,
                                        compact = compactWidth,
                                    )
                                    PrismAction(
                                        "管理首页内容",
                                        actions.manageShelves,
                                        Modifier.focusRequester(manageShelvesFocus)
                                            .focusProperties {
                                                up = if (heroAnchor.attached) heroAnchor.requester else focus.nav
                                                left = discoverActionAnchor.requester
                                                right = FocusRequester.Cancel
                                            }
                                            .onFocusChanged {
                                                if (it.hasFocus) onCardFocused(manageShelvesFocus)
                                            },
                                        compact = compactWidth,
                                    )
                                }
                            }
                        }
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
            }
        }
        itemsIndexed(visibleShelves, key = { _, shelf -> "shelf:${shelf.id}" }) { shelfIndex, shelf
            ->
            Column {
                val playlistShelf = shelf.id == HOME_PLAYLISTS
                val shelfActionFocus = if (playlistShelf) allPlaylistsFocus else remember(shelf.id) { FocusRequester() }
                var returnCard by remember(shelf.id) { mutableStateOf<Pair<String, Int>?>(null) }
                val rowState =
                    rememberSaveable(shelf.id, saver = LazyListState.Saver) {
                        focus.rows[shelf.id] ?: LazyListState()
                    }
                LaunchedEffect(shelf.id, rowState) { focus.rows[shelf.id] = rowState }
                PrismShelfHeader(
                    shelf.title,
                    if (playlistShelf) shelf.playlists.size else shelf.songs.size,
                    if (playlistShelf) "查看全部" else "播放全部",
                    { if (playlistShelf) actions.openPlaylists(HomePlaylistOrigin()) else actions.playShelf(shelf.songs) },
                    actionFocus = shelfActionFocus,
                    actionIcon = if (playlistShelf) null else "play",
                    primaryAction = false,
                    countUnit = if (playlistShelf) "个歌单" else "首",
                    actionEdges = Modifier
                        .onFocusChanged {
                            if (it.isFocused) onCardFocused(shelfActionFocus)
                            else returnCard = null
                        }
                        .onPreviewKeyEvent { event ->
                            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (event.key) {
                                Key.DirectionDown -> {
                                    val index = returnCard?.let { (key, oldIndex) ->
                                        shelf.cardKeys.indexOf(key)
                                            .takeIf { it >= 0 } ?: oldIndex
                                    } ?: 0
                                    focusCard(shelfIndex, index)
                                    true
                                }
                                Key.DirectionUp -> {
                                    if (shelfIndex > 0) focusCard(shelfIndex - 1, 0)
                                    else focusHeader()
                                    true
                                }
                                else -> false
                            }
                        },
                )
                CompositionLocalProvider(
                    LocalBringIntoViewSpec provides defaultReveal,
                    LocalListScrolling provides
                        {
                            rowState.isScrollInProgress || focus.list.isScrollInProgress
                        }
                ) {
                    val shelfCardKeys = uniqueComposeKeys(shelf.cardKeys) { it }
                    LazyRow(
                        Modifier
                            .onFocusChanged {
                                if (it.hasFocus) focusedShelfId = shelf.id
                                else if (focusedShelfId == shelf.id) focusedShelfId = null
                            }
                            .focusRestorer()
                            .focusGroup(),
                        state = rowState,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp),
                    ) {
                        itemsIndexed(shelf.cardKeys, key = { index, _ -> shelfCardKeys[index] }) { index, key ->
                            val cardFocus = shelfCards[shelfIndex][index]
                            val cardModifier = Modifier.focusRequester(cardFocus)
                                    .focusProperties {
                                        up = shelfActionFocus
                                        if (shelfIndex == shelfCards.lastIndex && state.hasQueue)
                                            down = focus.mini
                                    }
                                    .onPreviewKeyEvent { event ->
                                        if (event.type != KeyEventType.KeyDown || event.key != Key.DirectionUp)
                                            return@onPreviewKeyEvent false
                                        returnCard = key to index
                                        holdRevealJob?.cancel()
                                        holdReveal = true
                                        val moved = shelfActionFocus.requestFocus()
                                        if (!moved) {
                                            returnCard = null
                                            holdReveal = false
                                            if (shelfIndex > 0) focusCard(shelfIndex - 1, 0) else focusHeader()
                                        } else {
                                            holdRevealJob = focusScope.launch {
                                                val layout = focus.list.layoutInfo
                                                val shelfItem = layout.visibleItemsInfo.firstOrNull { it.index == shelfIndex + 1 }
                                                if (shelfItem == null || shelfItem.offset < layout.viewportStartOffset + layout.beforeContentPadding) {
                                                    focus.list.revealFocusRow(shelfIndex + 1, effectiveMotion())
                                                }
                                                withFrameNanos {}
                                                withFrameNanos {}
                                                withFrameNanos {}
                                                holdReveal = false
                                            }
                                        }
                                        true
                                    }
                                    .then(downToCard(shelfIndex + 1, index))
                                    .onFocusChanged {
                                        if (it.isFocused) {
                                            rowMemory[shelf.id] = key to index
                                            onCardFocused(cardFocus)
                                        }
                                    }
                            if (playlistShelf) {
                                val playlist = shelf.playlists[index]
                                val artworks = remember(playlist.songs) { resolveCollectionArtworks("", playlist.songs) }
                                PrismSheetCard(
                                    title = playlist.name,
                                    artwork = "",
                                    subtitle = "${playlist.songs.size} 首",
                                    modifier = cardModifier,
                                    collageArtworks = artworks,
                                    onClick = { actions.openPlaylists(HomePlaylistOrigin(playlist.id)) },
                                )
                            } else {
                                val song = shelf.covers[index]
                                PrismCoverCard(
                                    song, index, { actions.playSong(song) }, cardModifier,
                                    current = state.song?.key == song.key,
                                    onLongPress = { actions.openTrackMenu(song, shelf.id, cardFocus, "home:hero") },
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
    }
}
