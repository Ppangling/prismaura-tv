package tv.prism.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.FocusRequester
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import org.json.JSONObject
import tv.prism.sources.AccountFeedType
import tv.prism.ui.widgets.FocusAnchor

internal sealed interface SubpageFocusTarget {
    data class PluginConfig(val pluginId: String, val returningFeed: AccountFeedType? = null) : SubpageFocusTarget
    data class AccountFeed(val pluginId: String, val type: AccountFeedType, val origin: AccountFeedOrigin) : SubpageFocusTarget
    data class LibraryCloud(val returnFocusKey: String = "") : SubpageFocusTarget
    data class SettingsSection(val section: String) : SubpageFocusTarget
}

internal data class SubpageFocusHandoff(val token: Long, val target: SubpageFocusTarget)

internal fun SubpageFocusTarget.matchesPage(page: String): Boolean = when (this) {
    is SubpageFocusTarget.PluginConfig -> page == "plugins"
    is SubpageFocusTarget.SettingsSection -> page == "plugins"
    is SubpageFocusTarget.LibraryCloud -> page == "library"
    is SubpageFocusTarget.AccountFeed -> when (origin) {
        AccountFeedOrigin.PLUGIN_CONFIG -> page == "plugins"
        AccountFeedOrigin.LIBRARY_CLOUD -> page == "library"
    }
}

@Stable
internal class PrismShellFocusState(
    val homeFocus: FocusRequester,
    val discoverFocus: FocusRequester,
    val libraryFocus: FocusRequester,
    val searchFocus: FocusRequester,
    val pluginsFocus: FocusRequester,
    val addFocus: FocusRequester,
    val miniFocus: FocusRequester,
    val queuePlaybackFocus: FocusRequester,
    val queueRootFocus: FocusRequester,
    val updatePromptFocus: FocusAnchor,
    val heroFocus: FocusAnchor,
    val homeBodyFocus: FocusAnchor,
    val homePlayerFocus: FocusAnchor,
    val radioCardFocus: FocusAnchor,
    val searchInputFocus: FocusAnchor,
    val searchSourceFocus: FocusAnchor,
    val searchChipFocus: FocusAnchor,
    val searchResultsFocus: FocusAnchor,
    val searchMoreFocus: FocusAnchor,
    val libraryTabs: Map<String, FocusAnchor>,
    val libraryContentFocus: FocusAnchor,
    val libraryHeaderFocus: FocusAnchor,
    val libraryPlayAllFocus: FocusAnchor,
    val libraryImportFocus: FocusAnchor,
    val playlistBackFocus: FocusAnchor,
    val libraryEmptyFocus: FocusAnchor,
    val libraryBatchConfirmFocus: FocusAnchor,
    val discoverEntryFocus: FocusAnchor,
    val recommendEntryFocus: FocusAnchor,
    val recommendFirstCardFocus: FocusAnchor,
    val discoverBelowFocus: FocusAnchor,
    val detailHeaderFocus: FocusAnchor,
    val detailLoadingFocus: FocusAnchor,
    val settingsSections: List<String>,
    val sectionFocus: Map<String, FocusAnchor>,
    val sourceActionFocus: FocusAnchor,
    val sectionEntryFocus: Map<String, FocusAnchor>,
    val configEntryFocus: FocusAnchor,
    val accountFeedEntryFocus: FocusAnchor,
    val homeListState: LazyListState,
    val discoverListState: LazyListState,
    val seedRow: LazyListState,
    val artistRow: LazyListState,
    val albumRow: LazyListState,
    val libraryPlaylistListState: LazyListState,
    val searchNavigationScope: CoroutineScope,
) {
    val navTabs: List<Pair<String, FocusRequester>> = listOf(
        "home" to homeFocus,
        "search" to searchFocus,
        "library" to libraryFocus,
        "discover" to discoverFocus,
        "plugins" to pluginsFocus,
    )

    val homeRowStates = mutableMapOf<String, LazyListState>()
    val sourceConfigFocus = mutableMapOf<String, FocusAnchor>()
    val detailCardFocus: MutableMap<String, FocusRequester> = boundedFocusMap()
    val trackRowFocus: MutableMap<String, FocusRequester> = boundedFocusMap()

    val homeFocusMemory: MutableState<FocusRequester?> = mutableStateOf(null)
    val discoverFocusMemory: MutableState<Pair<FocusRequester, Int>?> = mutableStateOf(null)
    val detailFocusMemory: MutableState<Pair<FocusRequester, Int>?> = mutableStateOf(null)
    val bodyFocusMemory: MutableState<FocusRequester?> = mutableStateOf(null)

    var detailHeaderFocused by mutableStateOf(false)
    var focusedBrowseGeneration by mutableIntStateOf(-1)

    var navFocused by mutableStateOf(false)
    var navPreviewPage by mutableStateOf<String?>(null)
    var backToHomeTab by mutableStateOf(false)
    var pageFocusJob: Job? = null

    private var handoffSeq by mutableLongStateOf(0L)
    var focusHandoff by mutableStateOf<SubpageFocusHandoff?>(null)

    // Keyed LazyListStates and focus memories backed by Snapshot state so @Stable skippable
    // child hosts automatically recompose whenever a keyed list/memory instance rotates.
    var recommendationRow by mutableStateOf(LazyListState())
    var browseAlbumRowState by mutableStateOf(LazyListState())
    var browseSongListState by mutableStateOf(LazyListState())
    var chartSongListState by mutableStateOf(LazyListState())
    var searchListState by mutableStateOf(LazyListState())
    var searchFocusMemory by mutableStateOf<MutableState<Triple<FocusRequester, Int, Int>?>>(mutableStateOf(null))
    var librarySongListState by mutableStateOf(LazyListState())
    var librarySubjectListState by mutableStateOf(LazyListState())
    var libraryCloudListState by mutableStateOf(LazyListState())
    var libraryCloudFocusMemory by mutableStateOf<MutableState<Pair<FocusRequester, Int>?>>(mutableStateOf(null))
    var accountFeedListState by mutableStateOf(LazyListState())
    var accountFeedFocusMemory by mutableStateOf<MutableState<Pair<FocusRequester, Int>?>>(mutableStateOf(null))

    fun detailFocus(key: String): FocusRequester = detailCardFocus.getOrPut(key) { FocusRequester() }

    fun trackFocus(key: String): FocusRequester = trackRowFocus.getOrPut(key) { FocusRequester() }

    fun discoverContentEntry(): FocusAnchor = when {
        recommendEntryFocus.attached -> recommendEntryFocus
        discoverBelowFocus.attached -> discoverBelowFocus
        else -> discoverEntryFocus
    }

    fun isTopNavPreview(currentPage: String): Boolean = navFocused && navPreviewPage == currentPage

    fun requestSubpageFocus(target: SubpageFocusTarget) {
        navPreviewPage = null
        focusHandoff = SubpageFocusHandoff(++handoffSeq, target)
    }

    fun consumeFocusHandoff(token: Long) {
        if (focusHandoff?.token == token) focusHandoff = null
    }

    fun clearFocusHandoff() {
        focusHandoff = null
    }

    fun activeTabFocus(currentPage: String): FocusRequester =
        navTabs.firstOrNull { it.first == currentPage }?.second ?: homeFocus

    fun focusActiveTab(currentPage: String) {
        activeTabFocus(currentPage).requestFocus()
    }
}

private fun boundedFocusMap(maxEntries: Int = 512): MutableMap<String, FocusRequester> =
    object : LinkedHashMap<String, FocusRequester>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FocusRequester>?): Boolean =
            size > maxEntries
    }

@Composable
internal fun rememberPrismShellFocusState(
    selectedList: String,
    libraryCloudSourceId: String?,
    recommendationSourceId: String?,
    browseItem: JSONObject?,
    browsePluginId: String,
    browseGeneration: Int,
    chartSelection: JSONObject?,
    committedTerm: String,
    displayedSearchType: String,
    pluginSignature: String,
    displayedSearchSources: Set<String>,
    activeFeedPluginId: String?,
    activeFeedType: AccountFeedType?,
): PrismShellFocusState {
    val homeListState = rememberLazyListState()
    val discoverListState = rememberLazyListState()
    val seedRow = rememberLazyListState()
    val artistRow = rememberLazyListState()
    val albumRow = rememberLazyListState()
    val libraryPlaylistListState = rememberLazyListState()
    val searchNavigationScope = rememberCoroutineScope()

    val state = remember(
        homeListState,
        discoverListState,
        seedRow,
        artistRow,
        albumRow,
        libraryPlaylistListState,
        searchNavigationScope,
    ) {
        val sourceActionFocus = FocusAnchor()
        PrismShellFocusState(
            homeFocus = FocusRequester(),
            discoverFocus = FocusRequester(),
            libraryFocus = FocusRequester(),
            searchFocus = FocusRequester(),
            pluginsFocus = FocusRequester(),
            addFocus = FocusRequester(),
            miniFocus = FocusRequester(),
            queuePlaybackFocus = FocusRequester(),
            queueRootFocus = FocusRequester(),
            updatePromptFocus = FocusAnchor(),
            heroFocus = FocusAnchor(),
            homeBodyFocus = FocusAnchor(),
            homePlayerFocus = FocusAnchor(),
            radioCardFocus = FocusAnchor(),
            searchInputFocus = FocusAnchor(),
            searchSourceFocus = FocusAnchor(),
            searchChipFocus = FocusAnchor(),
            searchResultsFocus = FocusAnchor(),
            searchMoreFocus = FocusAnchor(),
            libraryTabs = listOf("favorites", "albums", "artists", "playlists", "recent", "cloud")
                .associateWith { FocusAnchor() },
            libraryContentFocus = FocusAnchor(),
            libraryHeaderFocus = FocusAnchor(),
            libraryPlayAllFocus = FocusAnchor(),
            libraryImportFocus = FocusAnchor(),
            playlistBackFocus = FocusAnchor(),
            libraryEmptyFocus = FocusAnchor(),
            libraryBatchConfirmFocus = FocusAnchor(),
            discoverEntryFocus = FocusAnchor(),
            recommendEntryFocus = FocusAnchor(),
            recommendFirstCardFocus = FocusAnchor(),
            discoverBelowFocus = FocusAnchor(),
            detailHeaderFocus = FocusAnchor(),
            detailLoadingFocus = FocusAnchor(),
            settingsSections = listOf("外观", "推荐", "音源", "播放", "关于"),
            sectionFocus = mapOf(
                "外观" to FocusAnchor(),
                "推荐" to FocusAnchor(),
                "音源" to FocusAnchor(),
                "播放" to FocusAnchor(),
                "关于" to FocusAnchor(),
                "开发者诊断" to FocusAnchor(),
            ),
            sourceActionFocus = sourceActionFocus,
            sectionEntryFocus = mapOf(
                "外观" to FocusAnchor(),
                "推荐" to FocusAnchor(),
                "音源" to sourceActionFocus,
                "播放" to FocusAnchor(),
                "关于" to FocusAnchor(),
                "开发者诊断" to FocusAnchor(),
            ),
            configEntryFocus = FocusAnchor(),
            accountFeedEntryFocus = FocusAnchor(),
            homeListState = homeListState,
            discoverListState = discoverListState,
            seedRow = seedRow,
            artistRow = artistRow,
            albumRow = albumRow,
            libraryPlaylistListState = libraryPlaylistListState,
            searchNavigationScope = searchNavigationScope,
        )
    }

    state.recommendationRow = rememberSaveable(recommendationSourceId, saver = LazyListState.Saver) { LazyListState() }
    state.browseAlbumRowState = remember(browseItem, browsePluginId) { LazyListState() }
    state.browseSongListState = remember(browseGeneration, browsePluginId) { LazyListState() }
    state.chartSongListState = remember(chartSelection) { LazyListState() }
    state.searchListState = rememberSaveable(committedTerm, displayedSearchType, saver = LazyListState.Saver) { LazyListState() }
    state.searchFocusMemory = remember(committedTerm, displayedSearchType, pluginSignature, displayedSearchSources) {
        mutableStateOf(null)
    }
    state.librarySongListState = rememberSaveable(selectedList, saver = LazyListState.Saver) { LazyListState() }
    state.librarySubjectListState = rememberSaveable(selectedList, saver = LazyListState.Saver) { LazyListState() }
    state.libraryCloudListState = remember(libraryCloudSourceId) { LazyListState() }
    state.libraryCloudFocusMemory = remember(libraryCloudSourceId) { mutableStateOf(null) }
    state.accountFeedListState = remember(activeFeedPluginId, activeFeedType) { LazyListState() }
    state.accountFeedFocusMemory = remember(activeFeedPluginId, activeFeedType) { mutableStateOf(null) }

    LaunchedEffect(
        browseItem != null,
        browseGeneration,
        chartSelection,
        selectedList,
        committedTerm,
        displayedSearchType,
        activeFeedPluginId,
        activeFeedType,
    ) {
        if (browseItem == null) state.focusedBrowseGeneration = -1
        state.trackRowFocus.clear()
    }

    return state
}
