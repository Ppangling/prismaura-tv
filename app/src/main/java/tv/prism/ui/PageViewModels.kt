package tv.prism.ui

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import tv.prism.library.Song
import tv.prism.catalog.SearchEntity
import tv.prism.catalog.SearchResultsPage
import tv.prism.sources.AccountFeedType

internal data class SearchUiState(
    val draft: String = "",
    val filtersOpen: Boolean = false,
    val term: String = "",
    val songs: List<Song> = emptyList(),
    val entities: List<SearchEntity> = emptyList(),
    val hasMore: Boolean = false,
    val type: String = "music",
    val sources: Set<String> = emptySet(),
    val failureSummary: String = "",
)

internal data class SearchNavigationState(
    val term: String,
    val type: String,
    val sources: Set<String>,
    val hasResults: Boolean,
    val editing: Boolean,
)

internal fun SearchUiState.navigation() =
    SearchNavigationState(
        term,
        type,
        sources,
        songs.isNotEmpty() || entities.isNotEmpty(),
        draft.isBlank() || draft.trim() != term.trim(),
    )

internal class SearchViewModel : ViewModel() {
    private val mutableState = MutableStateFlow(SearchUiState())
    val state = mutableState.asStateFlow()

    var nextPages: Map<String, Int> = emptyMap()
        private set

    fun setType(type: String) = mutableState.update { it.copy(type = type) }

    fun setSources(sources: Set<String>) = mutableState.update { it.copy(sources = sources) }

    fun editDraft(draft: String) = mutableState.update { it.copy(draft = draft) }

    fun showFilters(open: Boolean) = mutableState.update { it.copy(filtersOpen = open) }

    fun setTerm(term: String) =
        mutableState.update { if (it.term == term) it else it.copy(term = term, draft = term) }

    fun setPage(page: SearchResultsPage) {
        nextPages = page.nextPages
        mutableState.update {
            it.copy(
                songs = page.songs,
                entities = page.entities,
                hasMore = page.nextPages.isNotEmpty(),
                failureSummary = page.failureSummary,
            )
        }
    }

    fun clearResults() = setPage(SearchResultsPage())
}

internal data class LibraryUiState(
    val list: String = "favorites",
    val managing: Boolean = false,
    val selected: Set<String> = emptySet(),
    val openingPlaylist: String? = null,
    val returningPlaylist: String? = null,
    val cloudSourceId: String? = null,
    val cloudRefreshNonce: Int = 0,
    val returningCloudFocus: String? = null,
)

internal class LibraryViewModel : ViewModel() {
    private val mutableState = MutableStateFlow(LibraryUiState())
    val state = mutableState.asStateFlow()

    fun open(list: String, autoFocus: Boolean = true) =
        mutableState.update {
            if (it.list == list) it
            else LibraryUiState(
                list = list,
                openingPlaylist = list.removePrefix("playlist:").takeIf { autoFocus && list.startsWith("playlist:") },
                cloudSourceId = it.cloudSourceId,
                cloudRefreshNonce = it.cloudRefreshNonce,
            )
        }

    fun finishPlaylistOpen(id: String) =
        mutableState.update {
            if (it.openingPlaylist == id) it.copy(openingPlaylist = null) else it
        }

    fun closePlaylist(id: String) {
        mutableState.update {
            LibraryUiState(
                list = "playlists",
                returningPlaylist = id,
                cloudSourceId = it.cloudSourceId,
                cloudRefreshNonce = it.cloudRefreshNonce,
            )
        }
    }

    fun finishPlaylistReturn(id: String) =
        mutableState.update {
            if (it.returningPlaylist == id) it.copy(returningPlaylist = null) else it
        }

    fun selectCloudSource(id: String?) =
        mutableState.update { it.copy(cloudSourceId = id) }

    fun bumpCloudRefresh() =
        mutableState.update { it.copy(cloudRefreshNonce = it.cloudRefreshNonce + 1) }

    fun setReturningCloudFocus(key: String?) =
        mutableState.update { it.copy(returningCloudFocus = key) }

    fun finishCloudFocusReturn() =
        mutableState.update { if (it.returningCloudFocus != null) it.copy(returningCloudFocus = null) else it }

    fun manage(managing: Boolean) =
        mutableState.update { it.copy(managing = managing, selected = emptySet()) }

    fun select(keys: Set<String>) = mutableState.update { it.copy(selected = keys) }

    fun toggle(key: String) =
        mutableState.update {
            it.copy(selected = if (key in it.selected) it.selected - key else it.selected + key)
        }
}

internal enum class AccountFeedOrigin {
    PLUGIN_CONFIG,
    LIBRARY_CLOUD,
}

internal data class AccountFeedRoute(
    val pluginId: String,
    val type: AccountFeedType,
    val origin: AccountFeedOrigin = AccountFeedOrigin.PLUGIN_CONFIG,
    val returnFocusKey: String? = null,
)

internal data class PluginUiState(
    val configuredId: String? = null,
    val activeFeed: AccountFeedRoute? = null,
    val returningFeed: AccountFeedType? = null,
    val feedRefreshNonce: Int = 0,
    val adding: Boolean = false,
    val addressError: String = "",
    val address: String = "",
    val collapsed: Set<String> = emptySet(),
)

internal class PluginViewModel : ViewModel() {
    private val mutableState = MutableStateFlow(PluginUiState())
    val state = mutableState.asStateFlow()

    fun configure(id: String?) =
        mutableState.update {
            val clearPluginFeed = it.activeFeed?.origin == AccountFeedOrigin.PLUGIN_CONFIG
            it.copy(
                configuredId = id,
                activeFeed = if (clearPluginFeed) null else it.activeFeed,
                returningFeed = null,
            )
        }

    fun openAccountFeed(
        pluginId: String,
        type: AccountFeedType,
        origin: AccountFeedOrigin = AccountFeedOrigin.PLUGIN_CONFIG,
        returnFocusKey: String? = null,
    ) =
        mutableState.update {
            it.copy(
                configuredId = if (origin == AccountFeedOrigin.PLUGIN_CONFIG) pluginId else it.configuredId,
                activeFeed = AccountFeedRoute(pluginId, type, origin, returnFocusKey),
                returningFeed = null,
            )
        }

    fun closeAccountFeed(rememberReturn: Boolean = true) =
        mutableState.update {
            val previous = it.activeFeed
            it.copy(
                activeFeed = null,
                returningFeed =
                    if (rememberReturn && previous?.origin == AccountFeedOrigin.PLUGIN_CONFIG) previous.type
                    else null,
            )
        }

    fun finishFeedReturn(type: AccountFeedType) =
        mutableState.update {
            if (it.returningFeed == type) it.copy(returningFeed = null) else it
        }

    fun bumpFeedRefresh() =
        mutableState.update { it.copy(feedRefreshNonce = it.feedRefreshNonce + 1) }

    fun editAddress(address: String) =
        mutableState.update { it.copy(address = address, addressError = "") }

    fun showAdd(adding: Boolean) =
        mutableState.update { it.copy(adding = adding, addressError = "") }

    fun showAddressError(error: String) = mutableState.update { it.copy(addressError = error) }

    fun toggleSubscription(url: String) =
        mutableState.update {
            it.copy(collapsed = if (url in it.collapsed) it.collapsed - url else it.collapsed + url)
        }
}

internal data class SettingsUiState(val section: String = "外观")

internal class SettingsViewModel : ViewModel() {
    private val mutableState = MutableStateFlow(SettingsUiState())
    val state = mutableState.asStateFlow()

    fun open(section: String) {
        mutableState.value = SettingsUiState(section)
    }
}
