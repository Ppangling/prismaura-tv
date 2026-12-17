package tv.prism.ui.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import tv.prism.library.LibraryState
import tv.prism.library.Song
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.DynamicListFocusMemory
import tv.prism.ui.widgets.DynamicListFocusRecoveryEffect
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalListScrolling
import tv.prism.ui.widgets.LocalMiniPlayerClearance
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.LocalShellTabActive
import tv.prism.ui.widgets.downTo
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.viewportScrollFade

internal data class HomePageState(
    val library: LibraryState,
    val hiddenShelves: Set<String>,
    val hasActiveSources: Boolean,
    val hasInstalledSources: Boolean,
    val hasCloudAccountSources: Boolean = false,
    val hasSearchSources: Boolean = true,
    val hasDiscoverSources: Boolean = true,
    val hasImportSources: Boolean = true,
    val hasQueue: Boolean,
    val song: Song?,
    val playing: Boolean,
    val updateVersion: String?,
    val radioActive: Boolean,
    val radioLoading: Boolean,
    val radioStatus: String,
    val playbackFailed: Boolean = false,
    val resumePositionMs: Long,
    val canOpenArtist: Boolean = false,
    val sessionRestored: Boolean = false,
)

internal data class HomePageFocus(
    val nav: FocusRequester,
    val mini: FocusRequester?,
    val hero: FocusAnchor,
    val guideHelp: FocusRequester,
    val body: FocusAnchor,
    val player: FocusAnchor,
    val playerButton: FocusAnchor = FocusAnchor(),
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
    val toggleRadio: () -> Unit,
    val openRadioMenu: () -> Unit,
    val discover: () -> Unit,
    val openPlaylists: (HomePlaylistOrigin) -> Unit,
    val playSong: (Song) -> Unit,
    val openTrackMenu: (Song, String?, FocusRequester, String) -> Unit,
    val toggleFavorite: ((Song) -> Unit)? = null,
    val openQueue: (() -> Unit)? = null,
    val togglePlayback: (() -> Unit)? = null,
    val openPlayer: ((FocusRequester?) -> Unit)? = null,
    val openArtist: ((Song) -> Unit)? = null,
    val openSearch: (() -> Unit)? = null,
    val previousTrack: (() -> Unit)? = null,
    val nextTrack: (() -> Unit)? = null,
    val importPlaylist: (() -> Unit)? = null,
    val openCloudAccounts: (() -> Unit)? = null,
    val openFavorites: (() -> Unit)? = null,
)

internal const val HOME_PLAYLISTS = "playlists"
internal data class HomePlaylistOrigin(val playlistId: String? = null)
internal val homeSectionOptions = listOf(
    "frequent" to "常听",
    "favorites" to "收藏",
    HOME_PLAYLISTS to "歌单",
    "recent" to "最近播放",
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HomePage(
    state: HomePageState,
    focus: HomePageFocus,
    actions: HomePageActions,
    returnToPlaylist: HomePlaylistOrigin?,
    onPlaylistFocusRestored: () -> Unit,
    onCardFocused: (FocusRequester) -> Unit,
    isPlayerOverlayOpen: () -> Boolean,
) {
    val viewport = LocalPrismViewport.current
    val isShort = viewport.isShortHeight
    val isShortLandscape = isShort && !viewport.isPortrait
    val isPortrait = viewport.isPortrait
    val isPortraitPhone = isPortrait && viewport.isCompactWidth
    val useHorizontalStrip = !isPortrait
    val latestInTouchMode by rememberUpdatedState(rememberInTouchMode())
    val tabActive = LocalShellTabActive.current
    val latestTabActive by rememberUpdatedState(tabActive)
    val latestIsPlayerOverlayOpen by rememberUpdatedState(isPlayerOverlayOpen)
    val windowInfo = LocalWindowInfo.current
    val windowFocused = windowInfo.isWindowFocused
    val scope = rememberCoroutineScope()

    val hiddenShelves = state.hiddenShelves
    val frequent = remember(state.library.listens, state.song?.key) {
        state.library.frequent(System.currentTimeMillis(), state.song?.key)
    }
    val visibleShelves = remember(state.library, frequent, hiddenShelves) {
        homeSectionOptions.mapNotNull { (id, title) ->
            if (id in hiddenShelves) return@mapNotNull null
            when (id) {
                "frequent" -> HomeShelf(id, title, frequent)
                "favorites" -> HomeShelf(id, title, state.library.favorites)
                HOME_PLAYLISTS -> HomeShelf(id, title, playlists = state.library.playlists)
                "recent" -> HomeShelf(id, title, state.library.recent)
                else -> null
            }?.takeIf { it.cardKeys.isNotEmpty() }
        }
    }

    val layoutMode = remember(
        state.hasActiveSources,
        state.hasInstalledSources,
        state.hasQueue,
        state.song,
        visibleShelves,
    ) {
        resolveHomeLayoutMode(
            hasActiveSources = state.hasActiveSources,
            hasInstalledSources = state.hasInstalledSources,
            hasQueue = state.hasQueue,
            song = state.song,
            visibleShelves = visibleShelves,
        )
    }
    val isFullEmptyCanvas = layoutMode == HomeLayoutMode.NoSourcesFullCanvas
    val isSparseMode = layoutMode == HomeLayoutMode.SparseExplore ||
        layoutMode == HomeLayoutMode.FreshStarterGuide

    var selectedShelfId by rememberSaveable { mutableStateOf("") }
    val activeShelf = remember(layoutMode, visibleShelves, selectedShelfId) {
        if (layoutMode != HomeLayoutMode.RichShelves) {
            null
        } else {
            visibleShelves.firstOrNull { it.id == selectedShelfId }
                ?: visibleShelves.firstOrNull { it.cardKeys.size >= 3 }
                ?: visibleShelves.firstOrNull()
        }
    }
    val activeShelfId = activeShelf?.id.orEmpty()
    val showHomePlayer = state.hasActiveSources || state.hasQueue
    val useShortWideSplit = isShortLandscape &&
        viewport.isExpandedWidth &&
        layoutMode == HomeLayoutMode.RichShelves &&
        activeShelf != null &&
        showHomePlayer &&
        state.hasActiveSources &&
        state.updateVersion == null
    val gridCols = homeShelfVisibleColumns(viewport)
    val gridRowCount = remember(activeShelf?.cardKeys?.size, gridCols, useHorizontalStrip) {
        if (useHorizontalStrip) {
            0
        } else {
            val count = activeShelf?.cardKeys?.size ?: 0
            if (count == 0) 0 else (count + gridCols - 1) / gridCols
        }
    }
    val shelfRowState = remember(focus.rows, activeShelfId) {
        focus.rows.getOrPut("home-strip:$activeShelfId") { LazyListState() }
    }

    val shelfCardRequesters = remember(activeShelf, focus.card) {
        activeShelf?.cardKeys?.mapIndexed { index, key ->
            // Starting a frequent track moves it to the hero. Restore its slot on return.
            val target = if (activeShelf.id == "frequent") index.toString() else key
            focus.card("home:${activeShelf.id}:$target")
        }.orEmpty()
    }
    val tabRequesters = remember(layoutMode, visibleShelves, focus.card) {
        if (layoutMode == HomeLayoutMode.RichShelves && visibleShelves.size > 1) {
            visibleShelves.associate { it.id to focus.card("home:tab:${it.id}") }
        } else {
            emptyMap()
        }
    }

    val sparseEntries = remember(
        layoutMode,
        state.song,
        visibleShelves,
        state.hasActiveSources,
        state.hasCloudAccountSources,
        state.hasSearchSources,
        state.hasDiscoverSources,
        state.hasImportSources,
        state.canOpenArtist,
        state.radioActive,
        state.radioLoading,
        state.radioStatus,
        state.library.favorites.size,
        state.library.recent.size,
        hiddenShelves,
    ) {
        if (!isSparseMode) {
            emptyList()
        } else {
            buildSparseExploreEntries(
                song = state.song,
                shelves = visibleShelves,
                hasActiveSources = state.hasActiveSources,
                hasCloudAccountSources = state.hasCloudAccountSources,
                hasDiscoverSources = state.hasDiscoverSources,
                hasImportSources = state.hasImportSources,
                heroShowsDiscover = state.song == null && state.hasActiveSources && state.hasDiscoverSources,
                canOpenArtist = state.canOpenArtist,
                radioActive = state.radioActive,
                radioLoading = state.radioLoading,
                radioStatus = state.radioStatus,
                favoritesCount = state.library.favorites.size,
                recentCount = state.library.recent.size,
                hiddenShelves = hiddenShelves,
            )
        }
    }
    val sparseEntryRequesters = remember(sparseEntries, focus.card, focus.radio) {
        sparseEntries.map { entry ->
            if (entry is HomeSparseEntry.RadioEntry) focus.radio.requester else focus.card(entry.focusKey)
        }
    }

    val rowMemory = remember { mutableMapOf<String, Pair<String, Int>>() }
    var lastShelfHeaderFromRadio by remember { mutableStateOf(false) }
    var lastHeroFocus by remember { mutableStateOf<FocusRequester?>(null) }
    var focusMove by remember { mutableStateOf<Job?>(null) }
    var bodyHasFocus by remember { mutableStateOf(false) }
    val latestBodyHasFocus by rememberUpdatedState(bodyHasFocus)
    val shelfFocus = remember(activeShelfId) { DynamicListFocusMemory() }
    val captureNonShelfFocus: (FocusRequester) -> Unit = { req ->
        shelfFocus.onFocused(null)
        onCardFocused(req)
    }
    val hadBodyFocusBeforeChange = remember(layoutMode, visibleShelves.size, activeShelfId) {
        bodyHasFocus
    }

    LaunchedEffect(layoutMode, visibleShelves.size, activeShelfId, tabActive, windowFocused) {
        if (!tabActive || !windowFocused || latestIsPlayerOverlayOpen() || latestInTouchMode || !hadBodyFocusBeforeChange) {
            return@LaunchedEffect
        }
        repeat(2) { withFrameNanos {} }
        if (!latestTabActive || !windowInfo.isWindowFocused || latestIsPlayerOverlayOpen() || latestInTouchMode || latestBodyHasFocus) {
            return@LaunchedEffect
        }
        val recovered = focus.radio.requestIfAttached() ||
            (tabRequesters[activeShelfId]?.let { runCatching { it.requestFocus() }.getOrDefault(false) } == true) ||
            focus.hero.requestIfAttached() ||
            focus.player.requestIfAttached() ||
            focus.entry().requestIfAttached()
        if (!recovered) {
            runCatching { focus.nav.requestFocus() }
        }
    }

    LaunchedEffect(returnToPlaylist, tabActive) {
        if (!tabActive) return@LaunchedEffect
        val origin = returnToPlaylist ?: return@LaunchedEffect
        val shouldAutoFocus = !latestInTouchMode
        val playlistShelf = visibleShelves.firstOrNull { it.id == HOME_PLAYLISTS }
        var restored = false
        if (playlistShelf != null && layoutMode == HomeLayoutMode.RichShelves) {
            selectedShelfId = HOME_PLAYLISTS
            val playlistRowState = focus.rows.getOrPut("home-strip:$HOME_PLAYLISTS") { LazyListState() }
            val cardIndex = playlistShelf.cardKeys.indexOf(origin.playlistId)
            val target = if (cardIndex >= 0) {
                focus.card("home:$HOME_PLAYLISTS:${playlistShelf.cardKeys[cardIndex]}")
            } else {
                tabRequesters[HOME_PLAYLISTS] ?: focus.radio.requester
            }
            val listIndex = when {
                useShortWideSplit -> 0
                cardIndex < 0 -> 1
                useHorizontalStrip -> 2
                else -> 2 + cardIndex / gridCols
            }
            withFrameNanos {}
            withFrameNanos {}
            if (!latestTabActive) return@LaunchedEffect
            if (shouldAutoFocus) {
                restored = target.requestAfterScroll {
                    focus.list.scrollToItem(listIndex)
                    if (useHorizontalStrip && cardIndex >= 0) {
                        playlistRowState.scrollToItem(cardIndex)
                    }
                }
            } else {
                focus.list.scrollToItem(listIndex)
                if (useHorizontalStrip && cardIndex >= 0) {
                    playlistRowState.scrollToItem(cardIndex)
                }
                restored = true
            }
        } else if (isSparseMode && origin.playlistId != null) {
            val matchingEntry = sparseEntries.firstOrNull {
                it is HomeSparseEntry.PlaylistEntry && it.playlist.id == origin.playlistId
            }
            if (matchingEntry != null) {
                val target = focus.card(matchingEntry.focusKey)
                withFrameNanos {}
                withFrameNanos {}
                if (!latestTabActive) return@LaunchedEffect
                if (shouldAutoFocus) {
                    restored = target.requestAfterScroll {
                        focus.list.scrollToItem(1)
                    }
                } else {
                    focus.list.scrollToItem(1)
                    restored = true
                }
            }
        }
        if (!restored && shouldAutoFocus && !focus.entry().requestIfAttached()) {
            runCatching { focus.nav.requestFocus() }
        }
        onPlaylistFocusRestored()
    }

    fun scrollHeaderIntoViewIfNeeded() {
        scope.launch {
            withFrameNanos {}
            if (focus.list.firstVisibleItemIndex > 0 || focus.list.firstVisibleItemScrollOffset > 0) {
                focus.list.scrollToItem(0)
            }
        }
    }

    fun focusHeader(): Boolean {
        focusMove?.cancel()
        focusMove = scope.launch {
            if (focus.list.firstVisibleItemIndex > 0 || focus.list.firstVisibleItemScrollOffset > 0) {
                focus.list.scrollToItem(0)
                withFrameNanos {}
            }
            if (!runCatching { lastHeroFocus?.requestFocus() == true }.getOrDefault(false) &&
                !focus.player.requestIfAttached() &&
                !focus.hero.requestIfAttached() &&
                !focus.update.requestIfAttached()
            ) {
                runCatching { focus.nav.requestFocus() }
            }
        }
        return true
    }

    fun focusActiveShelfTab(): Boolean {
        val tabReq = tabRequesters[activeShelfId] ?: return false
        focusMove?.cancel()
        if (runCatching { tabReq.requestFocus() }.getOrDefault(false)) return true
        val targetListIndex = if (useShortWideSplit) 0 else 1
        focusMove = scope.launch {
            if (!tabReq.requestAfterScroll { focus.list.scrollToItem(targetListIndex) }) {
                focus.entry().requestIfAttached()
            }
        }
        return true
    }

    suspend fun requestShelfCard(index: Int): Boolean {
        val target = shelfCardRequesters.getOrNull(index) ?: return false
        return target.requestAfterScroll {
            val listIndex = when {
                useShortWideSplit -> 0
                useHorizontalStrip -> 2
                else -> 2 + index / gridCols
            }
            focus.list.scrollToItem(listIndex)
            if (useHorizontalStrip) shelfRowState.scrollToItem(index)
        }
    }

    DynamicListFocusRecoveryEffect(
        itemKeys = activeShelf?.cardKeys.orEmpty(),
        memory = shelfFocus,
        tabActive = tabActive,
        windowFocused = windowFocused,
        blocked = returnToPlaylist != null,
        shouldAutoFocus = { !latestInTouchMode && !latestIsPlayerOverlayOpen() },
        hasHostFocus = { bodyHasFocus },
        focusItem = { index, _ -> requestShelfCard(index) },
        focusFallback = { focus.entry().requestIfAttached() },
    )

    fun focusShelfCard(targetIndex: Int): Boolean {
        if (shelfCardRequesters.isEmpty()) return false
        val index = targetIndex.coerceIn(0, shelfCardRequesters.lastIndex)
        focusMove?.cancel()
        if (runCatching { shelfCardRequesters[index].requestFocus() }.getOrDefault(false)) return true
        focusMove = scope.launch {
            if (!requestShelfCard(index)) focus.entry().requestIfAttached()
        }
        return true
    }

    fun focusRememberedShelfCard(): Boolean {
        val shelf = activeShelf ?: return focus.radio.requestIfAttached()
        val remembered = rowMemory[shelf.id]?.let { (key, oldIndex) ->
            shelf.cardKeys.indexOf(key).takeIf { it >= 0 } ?: oldIndex
        } ?: 0
        return focusShelfCard(remembered)
    }

    fun focusShelfHeaderFromCards(): Boolean {
        val headerTarget = when {
            visibleShelves.size > 1 && lastShelfHeaderFromRadio -> focus.radio.requester
            visibleShelves.size > 1 ->
                tabRequesters[activeShelfId] ?: focus.radio.requester
            else -> focus.radio.requester
        }
        focusMove?.cancel()
        if (runCatching { headerTarget.requestFocus() }.getOrDefault(false)) return true
        val targetListIndex = if (useShortWideSplit) 0 else 1
        focusMove = scope.launch {
            if (!headerTarget.requestAfterScroll { focus.list.scrollToItem(targetListIndex) }) {
                focusHeader()
            }
        }
        return true
    }

    fun focusFirstSparseEntry(): Boolean {
        val target = sparseEntryRequesters.firstOrNull() ?: return false
        focusMove?.cancel()
        if (runCatching { target.requestFocus() }.getOrDefault(false)) return true
        focusMove = scope.launch {
            if (!target.requestAfterScroll { focus.list.scrollToItem(1) }) {
                focus.entry().requestIfAttached()
            }
        }
        return true
    }

    val openSearchAction: () -> Unit = {
        actions.openSearch?.invoke()
            ?: (actions.togglePlayback ?: actions.continuePlayback).invoke()
    }

    val heroAnchor = if (!state.hasActiveSources) focus.player else focus.hero
    val songIsFavorite = remember(state.song?.key, state.library.favorites) {
        state.song?.let { current -> state.library.favorites.any { it.key == current.key } } == true
    }
    val edgeReveal = rememberEdgeBringIntoViewSpec(12.dp)
    val renderHero: @Composable (Boolean) -> Unit = { splitPane ->
        val heroUpTarget = {
            when {
                !state.hasActiveSources && focus.hero.attached -> focus.hero.requester
                state.updateVersion != null && focus.update.attached -> focus.update.requester
                else -> focus.nav
            }
        }
        HomeHeroSection(
            song = state.song,
            playing = state.playing,
            playbackFailed = state.playbackFailed,
            resumePositionMs = state.resumePositionMs,
            radioActive = state.radioActive,
            hasSources = state.hasActiveSources,
            hasSearchSources = state.hasSearchSources,
            favorite = songIsFavorite,
            heroAnchor = heroAnchor,
            playerButtonAnchor = focus.playerButton,
            isSparse = isSparseMode,
            upTarget = heroUpTarget,
            downTarget = {
                if (splitPane) {
                    focus.mini?.let { runCatching { it.requestFocus() }.getOrDefault(false) } ?: false
                } else {
                    when (layoutMode) {
                        HomeLayoutMode.RichShelves ->
                            focusActiveShelfTab() || focusRememberedShelfCard()
                        HomeLayoutMode.SparseExplore, HomeLayoutMode.FreshStarterGuide ->
                            focusFirstSparseEntry()
                        HomeLayoutMode.NoSourcesFullCanvas -> false
                    }
                }
            },
            fillStoryWidth = splitPane,
            rightTarget = if (splitPane) {
                { focusRememberedShelfCard() || focusActiveShelfTab() }
            } else null,
            onContinue = actions.togglePlayback ?: actions.continuePlayback,
            onPrevious = actions.previousTrack,
            onNext = actions.nextTrack,
            onOpenPlayer = actions.openPlayer ?: { actions.continuePlayback() },
            onOpenSearch = openSearchAction,
            onDiscover = actions.discover.takeIf { state.hasDiscoverSources },
            sessionRestored = state.sessionRestored,
            onFavoriteClick = {
                val current = state.song ?: return@HomeHeroSection
                val toggle = actions.toggleFavorite
                if (toggle != null) {
                    toggle(current)
                } else {
                    actions.openTrackMenu(current, null, heroAnchor.requester, "home:hero")
                }
            },
            onQueueClick = {
                val openQ = actions.openQueue
                if (openQ != null) openQ() else actions.continuePlayback()
            },
            onMoreClick = { originReq ->
                state.song?.let { current ->
                    actions.openTrackMenu(current, "home-hero", originReq, "home:hero")
                }
            },
            onHeroFocusChanged = { req ->
                lastHeroFocus = req
                captureNonShelfFocus(req)
                scrollHeaderIntoViewIfNeeded()
            },
        )
    }

    val renderShelfSwitcher: @Composable (HomeShelf, Boolean) -> Unit = { shelf, splitPane ->
        HomeShelfSwitcherRow(
            shelves = visibleShelves,
            selectedShelfId = shelf.id,
            tabRequesters = tabRequesters,
            actionFocus = focus.radio.requester,
            onSelectShelf = { id -> selectedShelfId = id },
            onUp = {
                if (splitPane) runCatching { focus.nav.requestFocus() }.getOrDefault(false)
                else focusHeader()
            },
            onDownFromTab = {
                lastShelfHeaderFromRadio = false
                focusRememberedShelfCard()
            },
            onLeftFromFirstTab = if (splitPane) { { focusHeader() } } else null,
            onFocusCaptured = { req -> captureNonShelfFocus(req) },
            modifier = Modifier.padding(bottom = if (isShort) 6.dp else 8.dp),
            trailingSlot = { lastTabReq ->
                HomeRadioButton(
                    radioActive = state.radioActive,
                    radioLoading = state.radioLoading,
                    radioStatus = state.radioStatus,
                    compact = isShort || viewport.isCompactWidth,
                    iconOnly = isPortraitPhone,
                    onClick = actions.toggleRadio,
                    onLongPress = actions.openRadioMenu,
                    modifier = Modifier
                        .focusAnchor(focus.radio)
                        .keepFocusVisible()
                        .onFocusChanged { if (it.isFocused) captureNonShelfFocus(focus.radio.requester) }
                        .focusProperties {
                            if (lastTabReq != null) {
                                left = lastTabReq
                            } else if (!splitPane) {
                                left = FocusRequester.Cancel
                            }
                            right = FocusRequester.Cancel
                        }
                        .onPreviewKeyEvent { event ->
                            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (event.key) {
                                Key.DirectionUp ->
                                    if (splitPane) runCatching { focus.nav.requestFocus() }.getOrDefault(false)
                                    else focusHeader()
                                Key.DirectionDown -> {
                                    lastShelfHeaderFromRadio = true
                                    focusRememberedShelfCard()
                                }
                                Key.DirectionLeft -> if (splitPane && lastTabReq == null) focusHeader() else false
                                else -> false
                            }
                        },
                )
            },
        )
    }

    val renderShelfStrip: @Composable (HomeShelf, Boolean) -> Unit = { shelf, splitPane ->
        HomeShelfHorizontalStrip(
            shelf = shelf,
            rowState = shelfRowState,
            cardRequesters = shelfCardRequesters,
            currentSongKey = state.song?.key,
            onCardFocused = { key, index, req ->
                shelfFocus.onFocused(key)
                rowMemory[shelf.id] = key to index
                onCardFocused(req)
            },
            onMoveUp = { focusShelfHeaderFromCards() },
            onMoveDown = {
                focus.mini?.let { runCatching { it.requestFocus() }.getOrDefault(false) } ?: false
            },
            onLeftFromFirstCard = if (splitPane) { { focusHeader() } } else null,
            availableWidth = if (splitPane) homeShortWideShelfWidth(viewport.pageBodyWidth) else null,
            visibleColumnsOverride = if (splitPane) 3 else null,
            maxTileWidth = if (splitPane) homeShortWideMaxTileWidth(viewport) else null,
            onMoveHorizontal = { targetIdx -> focusShelfCard(targetIdx) },
            onPlaySong = actions.playSong,
            onOpenTrackMenu = { song, shelfId, cardFocus ->
                actions.openTrackMenu(song, shelfId, cardFocus, "home:hero")
            },
            onOpenPlaylist = { playlistId ->
                actions.openPlaylists(HomePlaylistOrigin(playlistId))
            },
        )
    }

    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(
            LocalBringIntoViewSpec provides edgeReveal,
            LocalFocusRevealInScroll provides true,
            LocalListScrolling provides { focus.list.isScrollInProgress },
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .viewportScrollFade(
                        focus.list,
                        topFade = if (isShort || isFullEmptyCanvas || !isPortraitPhone) 0.dp else 8.dp,
                        bottomFade = if (isFullEmptyCanvas) 0.dp else if (isShortLandscape) 8.dp else 12.dp,
                    )
                    .focusAnchor(focus.body)
                    .onFocusChanged { bodyHasFocus = it.hasFocus }
                    .focusGroup(),
                state = focus.list,
                contentPadding = PaddingValues(
                    top = 0.dp,
                    bottom = when {
                        isFullEmptyCanvas -> 0.dp
                        focus.mini != null -> LocalMiniPlayerClearance.current
                        else -> 8.dp
                    },
                ),
            ) {
                val splitShelf = activeShelf.takeIf { useShortWideSplit }
                if (splitShelf != null) {
                    item(key = "home-short-wide-stage") {
                        val minStageHeight = (viewport.availableHeight - 72.dp).coerceAtLeast(156.dp)
                        HomeShortWideStage(
                            hero = { renderHero(true) },
                            shelfSwitcher = { renderShelfSwitcher(splitShelf, true) },
                            shelfStrip = { renderShelfStrip(splitShelf, true) },
                            modifier = Modifier.heightIn(min = minStageHeight),
                        )
                    }
                } else {
                item(key = "home-header") {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .then(
                                if (isFullEmptyCanvas && state.updateVersion == null) Modifier.fillParentMaxHeight()
                                else Modifier,
                            ),
                        verticalArrangement = Arrangement.Top,
                    ) {
                        if (state.updateVersion != null) {
                            HomeUpdateBanner(
                                version = state.updateVersion,
                                focus = focus,
                                actions = actions,
                                onCardFocused = captureNonShelfFocus,
                                onSkipped = {
                                    scope.launch {
                                        withFrameNanos {}
                                        focus.hero.requestIfAttached()
                                    }
                                },
                            )
                        }

                        if (!state.hasActiveSources) {
                            val installed = state.hasInstalledSources
                            val upFromGuide =
                                if (state.updateVersion != null && focus.update.attached) {
                                    focus.update.requester
                                } else {
                                    focus.nav
                                }
                            val downFromGuide = Modifier.onPreviewKeyEvent { event ->
                                if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
                                    when {
                                        showHomePlayer -> focus.player.requestIfAttached()
                                        layoutMode == HomeLayoutMode.RichShelves ->
                                            focusActiveShelfTab() || focusRememberedShelfCard()
                                        isSparseMode -> focusFirstSparseEntry()
                                        else -> false
                                    }
                                } else {
                                    false
                                }
                            }

                            if (isFullEmptyCanvas) {
                                val emptyBtnCenterY = remember { FloatArray(2) { Float.NaN } }
                                val emptyWrapTolPx = with(LocalDensity.current) { 12.dp.toPx() }
                                fun isEmptyBtnsStacked(): Boolean =
                                    !emptyBtnCenterY[0].isNaN() &&
                                        !emptyBtnCenterY[1].isNaN() &&
                                        emptyBtnCenterY[1] > emptyBtnCenterY[0] + emptyWrapTolPx
                                val primaryEmptyMod = Modifier
                                    .focusAnchor(focus.hero)
                                    .onPlaced { coords ->
                                        emptyBtnCenterY[0] = coords.positionInParent().y + coords.size.height / 2f
                                    }
                                    .onFocusChanged {
                                        if (it.isFocused) {
                                            captureNonShelfFocus(focus.hero.requester)
                                            scrollHeaderIntoViewIfNeeded()
                                        }
                                    }
                                    .focusProperties {
                                        up = upFromGuide
                                        left = FocusRequester.Cancel
                                        right = focus.guideHelp
                                        down = focus.guideHelp
                                    }
                                val secondaryEmptyMod = Modifier
                                    .focusRequester(focus.guideHelp)
                                    .onPlaced { coords ->
                                        emptyBtnCenterY[1] = coords.positionInParent().y + coords.size.height / 2f
                                    }
                                    .onFocusChanged {
                                        if (it.isFocused) {
                                            captureNonShelfFocus(focus.guideHelp)
                                            scrollHeaderIntoViewIfNeeded()
                                        }
                                    }
                                    .focusProperties {
                                        up = if (isEmptyBtnsStacked()) focus.hero.requester else upFromGuide
                                        left = focus.hero.requester
                                        right = FocusRequester.Cancel
                                        if (showHomePlayer) downTo(focus.player)
                                    }
                                    .then(downFromGuide)

                                HomeEmptySourceCanvas(
                                    installed = installed,
                                    primaryModifier = primaryEmptyMod,
                                    secondaryModifier = secondaryEmptyMod,
                                    onPrimary = { actions.openSources(!installed) },
                                    onSecondary = {
                                        if (installed) actions.showGuide() else actions.openSources(false)
                                    },
                                    modifier = if (state.updateVersion == null) Modifier.weight(1f) else Modifier,
                                )
                            } else {
                                val primaryBannerMod = Modifier
                                    .focusAnchor(focus.hero)
                                    .onFocusChanged {
                                        if (it.isFocused) {
                                            captureNonShelfFocus(focus.hero.requester)
                                            scrollHeaderIntoViewIfNeeded()
                                        }
                                    }
                                    .focusProperties {
                                        up = upFromGuide
                                        left = FocusRequester.Cancel
                                        right = focus.guideHelp
                                        if (showHomePlayer) downTo(focus.player)
                                    }
                                    .then(downFromGuide)
                                val secondaryBannerMod = Modifier
                                    .focusRequester(focus.guideHelp)
                                    .onFocusChanged {
                                        if (it.isFocused) {
                                            captureNonShelfFocus(focus.guideHelp)
                                            scrollHeaderIntoViewIfNeeded()
                                        }
                                    }
                                    .focusProperties {
                                        up = upFromGuide
                                        left = focus.hero.requester
                                        right = FocusRequester.Cancel
                                        if (showHomePlayer) downTo(focus.player)
                                    }
                                    .then(downFromGuide)
                                HomeDisabledSourceBanner(
                                    installed = installed,
                                    primaryModifier = primaryBannerMod,
                                    secondaryModifier = secondaryBannerMod,
                                    onManageSources = { actions.openSources(!installed) },
                                    onHelp = actions.showGuide,
                                )
                            }
                            if (showHomePlayer || visibleShelves.isNotEmpty()) {
                                Spacer(Modifier.height(if (isShort) 6.dp else 10.dp))
                            }
                        }

                        if (showHomePlayer) {
                            renderHero(false)
                        }
                    }
                }

                if (layoutMode == HomeLayoutMode.RichShelves && activeShelf != null) {
                    item(key = "home-shelf-switcher") {
                        renderShelfSwitcher(activeShelf, false)
                    }

                    if (useHorizontalStrip) {
                        item(key = "home-strip:${activeShelf.id}") {
                            renderShelfStrip(activeShelf, false)
                        }
                    } else {
                        val gridRowKeys = tv.prism.ui.widgets.uniqueComposeKeys((0 until gridRowCount).toList()) { rowIndex ->
                            val headKey = activeShelf.cardKeys.getOrNull(rowIndex * gridCols) ?: rowIndex.toString()
                            "home-grid:${activeShelf.id}:$headKey"
                        }
                        items(
                            count = gridRowCount,
                            key = { rowIndex -> gridRowKeys[rowIndex] },
                        ) { rowIndex ->
                            HomeShelfGridRow(
                                shelf = activeShelf,
                                rowIndex = rowIndex,
                                columns = gridCols,
                                totalRows = gridRowCount,
                                cardRequesters = shelfCardRequesters,
                                currentSongKey = state.song?.key,
                                onCardFocused = { key, index, req ->
                                    shelfFocus.onFocused(key)
                                    rowMemory[activeShelf.id] = key to index
                                    onCardFocused(req)
                                },
                                onMoveUp = { r, col ->
                                    if (r == 0) {
                                        focusShelfHeaderFromCards()
                                    } else {
                                        focusShelfCard((r - 1) * gridCols + col)
                                    }
                                },
                                onMoveDown = { r, col ->
                                    if (r + 1 < gridRowCount) {
                                        focusShelfCard((r + 1) * gridCols + col)
                                    } else {
                                        focus.mini?.let { runCatching { it.requestFocus() }.getOrDefault(false) } ?: false
                                    }
                                },
                                onPlaySong = actions.playSong,
                                onOpenTrackMenu = { song, shelfId, cardFocus ->
                                    actions.openTrackMenu(song, shelfId, cardFocus, "home:hero")
                                },
                                onOpenPlaylist = { playlistId ->
                                    actions.openPlaylists(HomePlaylistOrigin(playlistId))
                                },
                            )
                        }
                    }
                } else if (isSparseMode && sparseEntries.isNotEmpty()) {
                    item(key = "home-sparse-entrances") {
                        HomeSparseEntrancesSection(
                            entries = sparseEntries,
                            entryRequesters = sparseEntryRequesters,
                            radioAnchor = focus.radio,
                            currentSongKey = state.song?.key,
                            onUpToHeader = { focusHeader() },
                            onOpenPlaylist = { playlistId ->
                                actions.openPlaylists(HomePlaylistOrigin(playlistId))
                            },
                            onOpenFavorites = {
                                actions.openFavorites?.invoke()
                                    ?: actions.openPlaylists(HomePlaylistOrigin())
                            },
                            onPlaySong = actions.playSong,
                            onOpenTrackMenu = { song, shelfId, cardFocus ->
                                actions.openTrackMenu(song, shelfId, cardFocus, "home:hero")
                            },
                            onOpenArtist = { currentSong ->
                                val openArtist = actions.openArtist
                                if (openArtist != null) openArtist(currentSong) else actions.discover()
                            },
                            onRadioClick = actions.toggleRadio,
                            onRadioLongPress = actions.openRadioMenu,
                            onImportPlaylist = {
                                actions.importPlaylist?.invoke()
                                    ?: actions.openPlaylists(HomePlaylistOrigin())
                            },
                            onOpenCloudAccounts = {
                                actions.openCloudAccounts?.invoke()
                                    ?: actions.openSources(false)
                            },
                            onDiscoverClick = actions.discover,
                            onFocusCaptured = captureNonShelfFocus,
                        )
                    }
                }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HomeUpdateBanner(
    version: String,
    focus: HomePageFocus,
    actions: HomePageActions,
    onCardFocused: (FocusRequester) -> Unit,
    onSkipped: () -> Unit,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val compactUpdate = viewport.isCompactWidth || viewport.isShortHeight
    val skipUpdateFocus = remember { FocusRequester() }
    val promptEdges = Modifier.focusProperties {
        up = focus.nav
        downTo(focus.hero)
    }

    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = if (compactUpdate) 6.dp else 10.dp),
        horizontalArrangement = Arrangement.spacedBy(if (compactUpdate) 8.dp else 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "新版本 $version",
            color = c.foreground,
            fontFamily = FontFamily.SansSerif,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.CenterVertically),
        )
        HomeSecondaryActionPill(
            label = "查看更新",
            icon = null,
            compact = true,
            onClick = actions.showUpdate,
            modifier = Modifier
                .align(Alignment.CenterVertically)
                .focusAnchor(focus.update)
                .focusProperties {
                    left = FocusRequester.Cancel
                    right = skipUpdateFocus
                }
                .onFocusChanged { if (it.hasFocus) onCardFocused(focus.update.requester) }
                .then(promptEdges),
        )
        HomeSecondaryActionPill(
            label = "忽略",
            icon = null,
            compact = true,
            onClick = {
                actions.skipUpdate()
                onSkipped()
            },
            modifier = Modifier
                .align(Alignment.CenterVertically)
                .focusRequester(skipUpdateFocus)
                .focusProperties {
                    left = focus.update.requester
                    right = FocusRequester.Cancel
                }
                .onFocusChanged { if (it.hasFocus) onCardFocused(skipUpdateFocus) }
                .then(promptEdges),
        )
    }
}
