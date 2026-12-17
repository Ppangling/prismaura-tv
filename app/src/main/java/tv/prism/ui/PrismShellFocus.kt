package tv.prism.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.FocusRequester
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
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
    val miniAnchor: FocusAnchor,
    val queuePlaybackFocus: FocusRequester,
    val queueRootFocus: FocusRequester,
    val updatePromptFocus: FocusAnchor,
    val heroFocus: FocusAnchor,
    val homeBodyFocus: FocusAnchor,
    val homePlayerFocus: FocusAnchor,
    val homePlayerButtonFocus: FocusAnchor,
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
    val allChartsListState: LazyListState,
    val seedRow: LazyListState,
    val artistRow: LazyListState,
    val albumRow: LazyListState,
    val libraryPlaylistListState: LazyListState,
    val searchNavigationScope: CoroutineScope,
) {
    val miniFocus: FocusRequester get() = miniAnchor.requester

    val navTabs: List<Pair<String, FocusRequester>> = listOf(
        "home" to homeFocus,
        "search" to searchFocus,
        "library" to libraryFocus,
        "discover" to discoverFocus,
        "plugins" to pluginsFocus,
    )

    val homeRowStates = mutableMapOf<String, LazyListState>()
    val sourceConfigFocus = mutableMapOf<String, FocusAnchor>()
    val homeFocusMemory: MutableState<FocusRequester?> = mutableStateOf(null)
    val discoverFocusMemory: MutableState<Pair<FocusRequester, Int>?> = mutableStateOf(null)
    val detailFocusMemory: MutableState<Pair<FocusRequester, Int>?> = mutableStateOf(null)
    val bodyFocusMemory: MutableState<FocusRequester?> = mutableStateOf(null)

    var detailHeaderFocused by mutableStateOf(false)
    var focusedBrowseGeneration by mutableIntStateOf(-1)
    var discoverAllChartsOpen by mutableStateOf(false)
    var discoverReturnToAllCharts by mutableStateOf(false)
    val activeDiscoverList: LazyListState
        get() = if (discoverAllChartsOpen) allChartsListState else discoverListState

    var navFocused by mutableStateOf(false)
    var navPreviewPage by mutableStateOf<String?>(null)
    // The first home row hosts the full player. Never route Down to an unmounted mini player.
    val homeHeaderVisible get() = homeListState.firstVisibleItemIndex == 0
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

    private fun isRememberedFocus(requester: FocusRequester): Boolean =
        homeFocusMemory.value === requester ||
            discoverFocusMemory.value?.first === requester ||
            detailFocusMemory.value?.first === requester ||
            bodyFocusMemory.value === requester ||
            searchFocusMemory.value?.first === requester ||
            libraryCloudFocusMemory.value?.first === requester ||
            accountFeedFocusMemory.value?.first === requester

    val detailCardFocus: MutableMap<String, FocusRequester> = boundedFocusMap(isProtected = ::isRememberedFocus)
    val trackRowFocus: MutableMap<String, FocusRequester> = boundedFocusMap(isProtected = ::isRememberedFocus)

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

    fun focusActiveTab(currentPage: String): Boolean =
        runCatching { activeTabFocus(currentPage).requestFocus() }.getOrDefault(false)
}

internal fun boundedFocusMap(
    maxEntries: Int = 1024,
    isProtected: (FocusRequester) -> Boolean = { false },
): MutableMap<String, FocusRequester> =
    object : LinkedHashMap<String, FocusRequester>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FocusRequester>?): Boolean {
            if (size <= maxEntries || eldest == null) return false
            if (!isProtected(eldest.value)) return true
            val iterator = entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (!isProtected(entry.value)) {
                    iterator.remove()
                    break
                }
            }
            return false
        }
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
    val allChartsListState = rememberLazyListState()
    val seedRow = rememberLazyListState()
    val artistRow = rememberLazyListState()
    val albumRow = rememberLazyListState()
    val libraryPlaylistListState = rememberLazyListState()
    val searchNavigationScope = rememberCoroutineScope()

    val state = remember(
        homeListState,
        discoverListState,
        allChartsListState,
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
            miniAnchor = FocusAnchor(),
            queuePlaybackFocus = FocusRequester(),
            queueRootFocus = FocusRequester(),
            updatePromptFocus = FocusAnchor(),
            heroFocus = FocusAnchor(),
            homeBodyFocus = FocusAnchor(),
            homePlayerFocus = FocusAnchor(),
            homePlayerButtonFocus = FocusAnchor(),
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
            settingsSections = listOf(
                "音源",
                "云端账号",
                "推荐",
                "播放",
                "歌词",
                "外观",
                "手机遥控与聚会",
                "关于",
            ),
            sectionFocus = mapOf(
                "音源" to FocusAnchor(),
                "更新与订阅" to FocusAnchor(),
                "云端账号" to FocusAnchor(),
                "推荐" to FocusAnchor(),
                "播放" to FocusAnchor(),
                "歌词" to FocusAnchor(),
                "外观" to FocusAnchor(),
                "手机遥控与聚会" to FocusAnchor(),
                "关于" to FocusAnchor(),
                "开发者诊断" to FocusAnchor(),
            ),
            sourceActionFocus = sourceActionFocus,
            sectionEntryFocus = mapOf(
                "音源" to sourceActionFocus,
                "更新与订阅" to FocusAnchor(),
                "云端账号" to FocusAnchor(),
                "推荐" to FocusAnchor(),
                "播放" to FocusAnchor(),
                "歌词" to FocusAnchor(),
                "外观" to FocusAnchor(),
                "手机遥控与聚会" to FocusAnchor(),
                "关于" to FocusAnchor(),
                "开发者诊断" to FocusAnchor(),
            ),
            configEntryFocus = FocusAnchor(),
            accountFeedEntryFocus = FocusAnchor(),
            homeListState = homeListState,
            discoverListState = discoverListState,
            allChartsListState = allChartsListState,
            seedRow = seedRow,
            artistRow = artistRow,
            albumRow = albumRow,
            libraryPlaylistListState = libraryPlaylistListState,
            searchNavigationScope = searchNavigationScope,
        )
    }

    state.recommendationRow = rememberSaveable(recommendationSourceId, saver = LazyListState.Saver) { LazyListState() }
    state.browseAlbumRowState = remember(browseGeneration, browsePluginId) { LazyListState() }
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

    // The map is bounded. Clearing it after composition detaches lookups from live rows.
    LaunchedEffect(browseItem == null) {
        if (browseItem == null) state.focusedBrowseGeneration = -1
    }

    return state
}
