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
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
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
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.FocusRowRevealSpec
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalMarqueeSuspended
import tv.prism.ui.widgets.LocalMiniPlayerClearance
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.downTo
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.revealFocusRow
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
    val playbackFailed: Boolean = false,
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
    val toggleFavorite: ((Song) -> Unit)? = null,
    val openQueue: (() -> Unit)? = null,
    val openImport: (() -> Unit)? = null,
    val openCloud: (() -> Unit)? = null,
    val openRemote: (() -> Unit)? = null,
)

internal const val HOME_PLAYLISTS = "playlists"
internal data class HomePlaylistOrigin(val playlistId: String? = null)
internal val homeSectionOptions = listOf(
    "favorites" to "我的收藏",
    "recent" to "最近播放",
    "frequent" to "近四周常听",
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
    val isShort = viewport.isShortHeight
    val isUltraShort = viewport.isUltraShortHeight
    val isShortLandscape = isShort && !viewport.isPortrait
    val inTouchMode = rememberInTouchMode()
    val latestInTouchMode by rememberUpdatedState(inTouchMode)
    val scope = rememberCoroutineScope()

    val hiddenShelves = state.hiddenShelves
    val showPlaylists = HOME_PLAYLISTS !in hiddenShelves && state.library.playlists.isNotEmpty()
    val frequent = remember(state.library.listens) {
        state.library.frequent(System.currentTimeMillis())
    }
    val homeShelves = remember(state.library, frequent, hiddenShelves, showPlaylists) {
        buildList {
            if (frequent.isNotEmpty() && "frequent" !in hiddenShelves) {
                add(HomeShelf("frequent", "近四周常听", frequent))
            }
            if ("favorites" !in hiddenShelves) {
                add(HomeShelf("favorites", "我的收藏", state.library.favorites))
            }
            if ("recent" !in hiddenShelves) {
                add(HomeShelf("recent", "最近播放", state.library.recent))
            }
            if (showPlaylists) {
                add(HomeShelf(HOME_PLAYLISTS, "我的歌单", playlists = state.library.playlists))
            }
        }
    }
    val visibleShelves = remember(homeShelves) { homeShelves.filter { it.cardKeys.isNotEmpty() } }

    var selectedShelfId by rememberSaveable { mutableStateOf("") }
    val activeShelf = remember(visibleShelves, selectedShelfId) {
        visibleShelves.firstOrNull { it.id == selectedShelfId } ?: visibleShelves.firstOrNull()
    }
    val activeShelfId = activeShelf?.id.orEmpty()

    val shelfCardRequesters = remember(activeShelf, focus.card) {
        activeShelf?.cardKeys?.map { focus.card("home:${activeShelf.id}:$it") }.orEmpty()
    }
    val tabRequesters = remember(visibleShelves, focus.card) {
        visibleShelves.associate { it.id to focus.card("home:tab:${it.id}") }
    }
    val allPlaylistsFocus = focus.card("home:$HOME_PLAYLISTS:view-all")
    val songShelfActionFocus = remember { FocusRequester() }
    val activeShelfActionFocus = if (activeShelfId == HOME_PLAYLISTS) allPlaylistsFocus else songShelfActionFocus

    val hotChartFocus = focus.card("home:hot-chart")
    val quickLinkExtraRequesters = remember(focus.card) {
        listOf(focus.card("home:quick-discover"), focus.card("home:quick-sources"))
    }
    val discoverActionAnchor = remember { FocusAnchor() }
    val manageShelvesFocus = remember { FocusRequester() }

    val rowMemory = remember { mutableMapOf<String, Pair<String, Int>>() }
    var lastShelfHeaderFromAction by remember { mutableStateOf(false) }

    val focusScope = rememberCoroutineScope()
    val motion = LocalAuraMotion.current
    val marqueeSuspended = LocalMarqueeSuspended.current
    val currentMotion by rememberUpdatedState(motion)
    fun effectiveMotion() = currentMotion && !marqueeSuspended()

    var holdReveal by remember { mutableStateOf(false) }
    var holdRevealJob by remember { mutableStateOf<Job?>(null) }
    var focusMove by remember { mutableStateOf<Job?>(null) }
    var shelfRowHasFocus by remember { mutableStateOf(false) }
    var shelfSectionHasFocus by remember { mutableStateOf(false) }

    LaunchedEffect(returnToPlaylist) {
        val origin = returnToPlaylist ?: return@LaunchedEffect
        val shouldAutoFocus = !latestInTouchMode
        val playlistShelf = visibleShelves.firstOrNull { it.id == HOME_PLAYLISTS }
        var restored = false
        if (playlistShelf != null) {
            selectedShelfId = HOME_PLAYLISTS
            val cardIndex = playlistShelf.cardKeys.indexOf(origin.playlistId)
            val rowState = focus.rows.getOrPut(HOME_PLAYLISTS) { LazyListState() }
            val target = if (cardIndex >= 0) {
                focus.card("home:$HOME_PLAYLISTS:${playlistShelf.cardKeys[cardIndex]}")
            } else {
                allPlaylistsFocus
            }
            withFrameNanos {}
            withFrameNanos {}
            if (shouldAutoFocus) {
                restored = target.requestAfterScroll {
                    focus.list.revealFocusRow(1, motion = false)
                    if (cardIndex >= 0) rowState.scrollToItem(cardIndex)
                }
            } else {
                focus.list.revealFocusRow(1, motion = false)
                if (cardIndex >= 0) rowState.scrollToItem(cardIndex)
                restored = true
            }
        }
        if (!restored && shouldAutoFocus && !focus.entry().requestIfAttached()) {
            focus.nav.requestFocus()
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
        holdRevealJob?.cancel()
        holdReveal = false
        focusMove = focusScope.launch {
            focus.list.scrollToItem(0)
            withFrameNanos {}
            if (!focus.radio.requestIfAttached() &&
                !focus.hero.requestIfAttached() &&
                !focus.player.requestIfAttached() &&
                !focus.update.requestIfAttached()
            ) {
                focus.nav.requestFocus()
            }
        }
        return true
    }

    fun focusActiveShelfTab(): Boolean {
        val tabReq = tabRequesters[activeShelfId]
        if (tabReq == null) {
            return visibleShelves.isEmpty() && discoverActionAnchor.requestIfAttached()
        }
        holdRevealJob?.cancel()
        holdReveal = false
        focusMove?.cancel()
        if (runCatching { tabReq.requestFocus() }.getOrDefault(false)) {
            focusMove = focusScope.launch {
                focus.list.revealFocusRow(1, effectiveMotion())
            }
            return true
        }
        focusMove = focusScope.launch {
            if (!tabReq.requestAfterScroll { focus.list.revealFocusRow(1, effectiveMotion()) }) {
                focus.list.scrollToItem(1)
                if (!tabReq.requestAfterScroll { focus.list.scrollToItem(1) }) {
                    focus.entry().requestIfAttached()
                }
            }
        }
        return true
    }

    fun focusActiveShelfCard(column: Int = 0): Boolean {
        val shelf = activeShelf ?: return discoverActionAnchor.requestIfAttached()
        if (shelfCardRequesters.isEmpty()) return false
        val remembered = rowMemory[shelf.id]?.let { (key, oldIndex) ->
            shelf.cardKeys.indexOf(key).takeIf { it >= 0 } ?: oldIndex
        }
        val col = (remembered ?: column).coerceIn(0, shelfCardRequesters.lastIndex)
        val rowState = focus.rows.getOrPut(shelf.id) { LazyListState() }
        holdRevealJob?.cancel()
        holdReveal = false
        if (runCatching { shelfCardRequesters[col].requestFocus() }.getOrDefault(false)) {
            focusMove?.cancel()
            return true
        }
        focusMove?.cancel()
        focusMove = focusScope.launch {
            focus.list.revealFocusRow(1, effectiveMotion())
            if (!shelfCardRequesters[col].requestAfterScroll { rowState.scrollToItem(col) }) {
                focus.entry().requestIfAttached()
            }
        }
        return true
    }

    var headerHasFocus by remember { mutableStateOf(false) }
    val defaultReveal = LocalBringIntoViewSpec.current
    val verticalReveal = remember(defaultReveal) {
        FocusRowRevealSpec(defaultReveal) { shelfSectionHasFocus || shelfRowHasFocus || holdReveal || headerHasFocus }
    }
    val shelfFocused = shelfSectionHasFocus || shelfRowHasFocus
    LaunchedEffect(shelfFocused) {
        if (!shelfFocused) return@LaunchedEffect
        if (!marqueeSuspended()) withFrameNanos {}
        if (visibleShelves.isNotEmpty()) {
            focus.list.revealFocusRow(1, effectiveMotion())
        }
    }

    val showHomePlayer = state.hasActiveSources || state.hasQueue
    val heroAnchor = if (!state.hasActiveSources) focus.player else focus.hero
    val songIsFavorite = remember(state.song?.key, state.library.favorites) {
        state.song?.let { current -> state.library.favorites.any { it.key == current.key } } == true
    }

    val quickLinks = remember(state, actions, inTouchMode) {
        listOf(
            HomeQuickLinkItem(
                id = "radio",
                icon = "radio",
                title = "极光电台",
                subtitle = when {
                    state.radioLoading -> "电台准备中…"
                    state.radioActive -> "正在为你连播"
                    else -> state.radioStatus.ifBlank { "为你连续选曲" }
                },
                stateDesc = when {
                    state.radioLoading -> "准备中"
                    state.radioActive -> "播放中"
                    else -> null
                },
                onClick = actions.startRadio,
                onLongPress = actions.openRadioMenu,
            ),
            HomeQuickLinkItem(
                id = "hot-chart",
                icon = "trendUp",
                title = "平台热榜",
                subtitle = when {
                    !state.hasChartSource -> "添加支持榜单的音源"
                    state.chartLoading && state.chartTitle.isBlank() -> "榜单加载中…"
                    else -> state.chartTitle.ifBlank {
                        state.chartStatus.ifBlank {
                            if (inTouchMode) "轻点探索热门" else "发现当下热门"
                        }
                    }
                },
                onClick = actions.openChart,
            ),
            HomeQuickLinkItem(
                id = "import-or-discover",
                icon = if (actions.openImport != null) "import" else "compass",
                title = if (actions.openImport != null) "导入歌单" else "探索发现",
                subtitle = if (actions.openImport != null) "链接或扫码代填" else "精选歌单与推荐",
                onClick = actions.openImport ?: actions.discover,
            ),
            HomeQuickLinkItem(
                id = "cloud-or-sources",
                icon = if (actions.openCloud != null) "aurora" else "layers",
                title = if (actions.openCloud != null) "云端" else "音源管理",
                subtitle = when {
                    actions.openCloud != null -> "已登录音源云端内容"
                    state.hasActiveSources -> "管理与配置音源"
                    else -> "添加或启用音源"
                },
                onClick = actions.openCloud ?: { actions.openSources(false) },
            ),
        )
    }

    Box(Modifier.fillMaxSize()) {
        // Dynamic dual-tone radial ambience for active Home Hero
        if (showHomePlayer) {
            HomeAmbienceBackdrop(
                song = state.song,
                modifier = Modifier.matchParentSize(),
            )
        }

        CompositionLocalProvider(LocalBringIntoViewSpec provides verticalReveal) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = if (isShort) 4.dp else 10.dp)
                    .viewportScrollFade(
                        focus.list,
                        topFade = if (isShort) 0.dp else 14.dp,
                        bottomFade = if (isShortLandscape) 10.dp else 20.dp,
                    )
                    .focusAnchor(focus.body)
                    .focusRestorer()
                    .focusGroup(),
                state = focus.list,
                contentPadding = PaddingValues(
                    top = if (isShort) 2.dp else 6.dp,
                    bottom = maxOf(if (isShort) 8.dp else 16.dp, LocalMiniPlayerClearance.current),
                ),
            ) {
                item(key = "home-header") {
                    val shortHeaderMinHeight = if (showHomePlayer && isShortLandscape && activeShelf != null) {
                        (viewport.availableHeight - 102.dp).coerceAtLeast(184.dp)
                    } else {
                        0.dp
                    }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .then(if (shortHeaderMinHeight > 0.dp) Modifier.heightIn(min = shortHeaderMinHeight) else Modifier)
                            .onFocusChanged { headerHasFocus = it.hasFocus },
                    ) {
                        if (state.updateVersion != null) {
                            HomeUpdateBanner(
                                version = state.updateVersion,
                                focus = focus,
                                actions = actions,
                                onCardFocused = onCardFocused,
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
                                        visibleShelves.isNotEmpty() -> focusActiveShelfTab() || focusActiveShelfCard(0)
                                        state.hasQueue -> runCatching { focus.mini.requestFocus() }.getOrDefault(false)
                                        else -> false
                                    }
                                } else {
                                    false
                                }
                            }
                            val primaryGuideMod = Modifier
                                .focusAnchor(focus.hero)
                                .onFocusChanged {
                                    if (it.isFocused) {
                                        onCardFocused(focus.hero.requester)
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
                            val qrHelpFocus = remember { FocusRequester() }
                            val showQrAction = !installed && actions.openRemote != null
                            val secondaryGuideMod = Modifier
                                .focusRequester(focus.guideHelp)
                                .onFocusChanged {
                                    if (it.isFocused) {
                                        onCardFocused(focus.guideHelp)
                                        scrollHeaderIntoViewIfNeeded()
                                    }
                                }
                                .focusProperties {
                                    up = upFromGuide
                                    left = focus.hero.requester
                                    right = if (showQrAction) qrHelpFocus else FocusRequester.Cancel
                                    if (showHomePlayer) downTo(focus.player)
                                }
                                .then(downFromGuide)
                            val tertiaryQrMod = Modifier
                                .focusRequester(qrHelpFocus)
                                .onFocusChanged {
                                    if (it.isFocused) {
                                        onCardFocused(qrHelpFocus)
                                        scrollHeaderIntoViewIfNeeded()
                                    }
                                }
                                .focusProperties {
                                    up = upFromGuide
                                    left = focus.guideHelp
                                    right = FocusRequester.Cancel
                                    if (showHomePlayer) downTo(focus.player)
                                }
                                .then(downFromGuide)

                            if (!installed || (!showHomePlayer && visibleShelves.isEmpty())) {
                                HomeEmptySourceCanvas(
                                    installed = installed,
                                    primaryModifier = primaryGuideMod,
                                    secondaryModifier = secondaryGuideMod,
                                    onPrimary = { actions.openSources(!installed) },
                                    onSecondary = actions.showGuide,
                                    tertiaryLabel = if (showQrAction) "手机扫码代填" else null,
                                    tertiaryIcon = if (showQrAction) "qr" else null,
                                    tertiaryModifier = tertiaryQrMod,
                                    onTertiary = if (showQrAction) actions.openRemote else null,
                                )
                            } else {
                                HomeDisabledSourceBanner(
                                    primaryModifier = primaryGuideMod,
                                    secondaryModifier = secondaryGuideMod,
                                    primaryFocus = focus.hero.requester,
                                    secondaryFocus = focus.guideHelp,
                                    onManageSources = { actions.openSources(false) },
                                    onHelp = actions.showGuide,
                                )
                            }
                            if (showHomePlayer || visibleShelves.isNotEmpty()) {
                                Spacer(Modifier.height(if (isShort) 6.dp else 12.dp))
                            }
                        }

                        if (showHomePlayer) {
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
                                radioActive = state.radioActive,
                                hasSources = state.hasActiveSources,
                                favorite = songIsFavorite,
                                heroAnchor = heroAnchor,
                                upTarget = heroUpTarget,
                                downTarget = {
                                    focus.radio.requestIfAttached() ||
                                        focusActiveShelfTab() ||
                                        focusActiveShelfCard(0)
                                },
                                onContinue = actions.continuePlayback,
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
                                        actions.openTrackMenu(current, null, originReq, "home:hero")
                                    }
                                },
                                onHeroFocusChanged = { req ->
                                    onCardFocused(req)
                                    scrollHeaderIntoViewIfNeeded()
                                },
                            )

                            Spacer(Modifier.height(if (isUltraShort) 10.dp else 12.dp))

                            HomeQuickLinksBar(
                                items = quickLinks,
                                radioAnchor = focus.radio,
                                hotChartFocus = hotChartFocus,
                                extraFocusRequesters = quickLinkExtraRequesters,
                                upTarget = {
                                    if (heroAnchor.attached) heroAnchor.requester else heroUpTarget()
                                },
                                onDown = {
                                    focusActiveShelfTab() ||
                                        focusActiveShelfCard(0) ||
                                        (state.hasQueue && runCatching { focus.mini.requestFocus() }.getOrDefault(false))
                                },
                                onItemFocused = { req ->
                                    onCardFocused(req)
                                    scrollHeaderIntoViewIfNeeded()
                                },
                            )

                            Spacer(Modifier.height(if (isShortLandscape) 18.dp else if (isShort) 8.dp else 12.dp))
                        }
                    }
                }

                if (activeShelf != null) {
                    item(key = "home-active-shelf") {
                        val playlistShelf = activeShelf.id == HOME_PLAYLISTS
                        val rowState = rememberSaveable(activeShelf.id, saver = LazyListState.Saver) {
                            focus.rows[activeShelf.id] ?: LazyListState()
                        }
                        LaunchedEffect(activeShelf.id, rowState) {
                            focus.rows[activeShelf.id] = rowState
                        }

                        Column(
                            Modifier
                                .fillMaxWidth()
                                .onFocusChanged { shelfSectionHasFocus = it.hasFocus },
                        ) {
                            HomeShelfSwitcherRow(
                                shelves = visibleShelves,
                                selectedShelfId = activeShelf.id,
                                tabRequesters = tabRequesters,
                                actionFocus = activeShelfActionFocus,
                                actionLabel = if (playlistShelf) "查看全部" else "播放全部",
                                actionIcon = if (playlistShelf) null else "play",
                                actionTrailingIcon = if (playlistShelf) "chevR" else null,
                                onSelectShelf = { id -> selectedShelfId = id },
                                onAction = {
                                    if (playlistShelf) {
                                        actions.openPlaylists(HomePlaylistOrigin())
                                    } else {
                                        actions.playShelf(activeShelf.songs)
                                    }
                                },
                                onUp = { focusHeader() },
                                onDownFromTab = {
                                    lastShelfHeaderFromAction = false
                                    focusActiveShelfCard(0)
                                },
                                onDownFromAction = {
                                    lastShelfHeaderFromAction = true
                                    focusActiveShelfCard(0)
                                },
                                onFocusCaptured = { req -> onCardFocused(req) },
                            )

                            Spacer(Modifier.height(if (isShort) 2.dp else 4.dp))

                            HomeShelfCoverRow(
                                shelf = activeShelf,
                                cardRequesters = shelfCardRequesters,
                                rowState = rowState,
                                defaultReveal = defaultReveal,
                                listScrolling = { rowState.isScrollInProgress || focus.list.isScrollInProgress },
                                currentSongKey = state.song?.key,
                                hasQueue = state.hasQueue,
                                miniFocus = focus.mini,
                                onRowHasFocus = { hasFocus -> shelfRowHasFocus = hasFocus },
                                onCardFocused = { key, index, req ->
                                    rowMemory[activeShelf.id] = key to index
                                    onCardFocused(req)
                                },
                                onCardUp = { key, index ->
                                    rowMemory[activeShelf.id] = key to index
                                    holdRevealJob?.cancel()
                                    holdReveal = true
                                    val preferredHeader = if (lastShelfHeaderFromAction) {
                                        activeShelfActionFocus
                                    } else {
                                        tabRequesters[activeShelf.id] ?: activeShelfActionFocus
                                    }
                                    val moved = runCatching { preferredHeader.requestFocus() }.getOrDefault(false)
                                    if (!moved) {
                                        holdReveal = false
                                        focusHeader()
                                    } else {
                                        holdRevealJob = focusScope.launch {
                                            withFrameNanos {}
                                            withFrameNanos {}
                                            holdReveal = false
                                        }
                                    }
                                    true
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
                } else if (state.hasActiveSources) {
                    item(key = "home-empty-shelf") {
                        HomeEmptyShelfGuidance(
                            discoverAnchor = discoverActionAnchor,
                            manageShelvesFocus = manageShelvesFocus,
                            upTarget = {
                                when {
                                    focus.radio.attached -> focus.radio.requester
                                    heroAnchor.attached -> heroAnchor.requester
                                    else -> focus.nav
                                }
                            },
                            onDiscover = actions.discover,
                            onManageShelves = actions.manageShelves,
                            onFocusCaptured = onCardFocused,
                        )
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
            color = c.accent,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.CenterVertically),
        )
        PrismAction(
            label = "查看更新",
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
            compact = compactUpdate,
        )
        PrismAction(
            label = "忽略",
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
            compact = compactUpdate,
        )
    }
}
