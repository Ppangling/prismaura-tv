package tv.prism.ui.discovery

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import tv.prism.MainActivity
import tv.prism.library.LibraryState
import tv.prism.library.SavedSubject
import tv.prism.sources.Plugin
import tv.prism.ui.PrismOverlayState
import tv.prism.ui.PrismShellFocusState
import tv.prism.ui.ShellvonEasterEggDetailView
import tv.prism.ui.isShellvonEntity
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.revealFocusRow
import tv.prism.ui.widgets.uniqueComposeKeys

@Composable
internal fun MainActivity.BrowseSubjectDetailView(
    columnScope: ColumnScope,
    item: JSONObject,
    allPlugins: List<Plugin>,
    libraryState: LibraryState,
    mvCapableIds: Set<String>,
    navTabFocus: FocusRequester,
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    pageScope: CoroutineScope,
    onResetDiscoveryRoot: () -> Unit,
    onOpenAppearanceSettings: () -> Unit,
    onOpenPhoneThemeHub: (FocusRequester?) -> Unit,
    onShowSubjectMenu: (Plugin, String, JSONObject, FocusRequester) -> Unit,
) {
    val inTouchMode = rememberInTouchMode()
    val latestInTouchMode by rememberUpdatedState(inTouchMode)
    val detailMotion = LocalAuraMotion.current

    var browseMoreFocused by remember(browseGeneration, browsePluginId) { mutableStateOf(false) }
    var browseAppendFromCount by remember(browseGeneration, browsePluginId) { mutableIntStateOf(-1) }
    var browseCountAtMoreFocus by remember(browseGeneration, browsePluginId) { mutableIntStateOf(-1) }
    var pendingBrowseFocusIndex by remember(browseGeneration, browsePluginId) { mutableIntStateOf(-1) }
    val showBrowseMore =
        browseMore || browseMoreFocused || browseAppendFromCount >= 0 || pendingBrowseFocusIndex >= 0

    val isEasterEgg = isShellvonEntity(browsePluginId, browseKind, item)
    if (isEasterEgg) {
        ShellvonEasterEggDetailView(
            modifier = with(columnScope) { Modifier.weight(1f).fillMaxWidth() },
            title = browseTitle,
            theme = theme,
            customThemeUnlocked = customThemeUnlocked,
            customThemeHue = customThemeHue,
            hasQueue = queue.isNotEmpty(),
            navTabFocus = navTabFocus,
            shellFocus = shellFocus,
            pageScope = pageScope,
            onBack = ::leaveBrowse,
            onUnlockCustomTheme = { unlockCustomTheme(applyNow = it) },
            onUpdatePreference = ::updatePreference,
            onOpenAppearanceSettings = onOpenAppearanceSettings,
            onOpenPhoneThemeHub = onOpenPhoneThemeHub,
        )
        return
    }

    val plugin = remember(allPlugins, browsePluginId) {
        allPlugins.firstOrNull { it.id == browsePluginId }
    }
    val sourceName = plugin?.displayName.orEmpty()
    val artwork = browseInfo?.optString("artwork").orEmpty()
        .ifBlank { item.optString("artwork") }
        .ifBlank { browseInfo?.optString("coverImg").orEmpty().ifBlank { item.optString("coverImg") } }
        .ifBlank {
            if (browseKind == "artist") {
                browseInfo?.optString("avatar").orEmpty().ifBlank { item.optString("avatar") }
            } else {
                ""
            }
        }
    val publish = browseInfo?.optString("publishDate").orEmpty().ifBlank {
        browseInfo?.optLong("publishTime", 0L)?.takeIf { it > 0 }
            ?.let { SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date(it)) }.orEmpty()
    }.ifBlank {
        item.optString("publishDate").ifBlank { item.optString("date") }
    }
    val songs = browseSongs
    val albums = browseAlbums
    val albumArtistName = remember(browseInfo, item, songs) {
        browseInfo?.optString("artist").orEmpty()
            .ifBlank { item.optString("artist") }
            .ifBlank { songs.firstOrNull { it.artist.isNotBlank() && it.artist != "未知歌手" }?.artist.orEmpty() }
            .trim()
    }
    val subjectMeta = buildList {
        when (browseKind) {
            "artist" -> {
                add("歌手")
                if (sourceName.isNotBlank()) add(sourceName)
                if (songs.isNotEmpty()) add("${songs.size} 首")
                if (albums.isNotEmpty()) {
                    add(if (browseAlbumMore) "${albums.size}+ 张专辑" else "${albums.size} 张专辑")
                }
            }
            "album" -> {
                add("专辑")
                if (sourceName.isNotBlank()) add(sourceName)
                if (songs.isNotEmpty()) add("${songs.size} 首")
                if (publish.isNotBlank()) add(publish)
            }
            else -> {
                add("歌单")
                if (sourceName.isNotBlank()) add(sourceName)
                if (songs.isNotEmpty()) add("${songs.size} 首")
            }
        }
    }.joinToString(" · ")

    val description = browseInfo?.optString("description").orEmpty().ifBlank {
        if (browseKind == "artist") "" else item.optString("description")
    }
    val libraryFavoriteKeys = remember(libraryState.favorites) {
        libraryState.favorites.mapTo(HashSet()) { it.key }
    }
    val saved = remember(libraryState.subjects, browsePluginId, browseKind, item) {
        libraryState.subjects.any { it.key == SavedSubject(browsePluginId, browseKind, item).key }
    }
    val browseSongKeys = remember(songs) { uniqueComposeKeys(songs) { it.key } }
    val browseAlbumKeys = remember(albums, browsePluginId) {
        uniqueComposeKeys(albums) { "album:$browsePluginId:${it.optString("id")}" }
    }

    suspend fun focusBrowseSongAt(rawIndex: Int): Boolean {
        if (browseSongs.isEmpty()) return shellFocus.detailHeaderFocus.requestIfAttached()
        val idx = rawIndex.coerceIn(0, browseSongs.lastIndex)
        val rowKey = browseSongKeys.getOrNull(idx) ?: browseSongs[idx].key
        val targetRequester = shellFocus.trackFocus(rowKey)
        repeat(4) {
            if (runCatching { targetRequester.requestFocus() }.getOrDefault(false)) {
                return true
            }
            withFrameNanos { }
        }
        val approxRow = (idx + 2).coerceAtMost(shellFocus.browseSongListState.layoutInfo.totalItemsCount.coerceAtLeast(1) - 1)
        shellFocus.browseSongListState.revealFocusRow(approxRow, detailMotion)
        repeat(8) {
            withFrameNanos { }
            if (runCatching { targetRequester.requestFocus() }.getOrDefault(false)) {
                return true
            }
        }
        return false
    }

    LaunchedEffect(browseAppendFromCount, browseCountAtMoreFocus, browseSongs.size, browseLoading, browseMore, browseMoreFocused) {
        val baseline =
            if (browseAppendFromCount >= 0) browseAppendFromCount
            else if (browseMoreFocused) browseCountAtMoreFocus
            else -1
        if (baseline >= 0 && browseSongs.size > baseline) {
            pendingBrowseFocusIndex = baseline
            browseAppendFromCount = -1
            browseCountAtMoreFocus = -1
        } else if (
            !browseLoading &&
            ((browseAppendFromCount >= 0 && browseSongs.size <= browseAppendFromCount) ||
                (!browseMore && browseMoreFocused && pendingBrowseFocusIndex < 0))
        ) {
            pendingBrowseFocusIndex = (browseSongs.size - 1).coerceAtLeast(0)
            browseAppendFromCount = -1
            browseCountAtMoreFocus = -1
        }
    }

    LaunchedEffect(pendingBrowseFocusIndex, playerOpen) {
        val target = pendingBrowseFocusIndex
        if (target < 0 || playerOpen) return@LaunchedEffect
        try {
            if (!latestInTouchMode) {
                focusBrowseSongAt(target)
            }
        } finally {
            if (pendingBrowseFocusIndex == target) {
                pendingBrowseFocusIndex = -1
                browseMoreFocused = false
            }
        }
    }

    val handleMoreFocusChanged: (Boolean) -> Unit = { focused ->
        browseMoreFocused = focused
        if (focused) {
            if (browseCountAtMoreFocus < 0) browseCountAtMoreFocus = browseSongs.size
        } else if (!browseLoading && browseAppendFromCount < 0 && pendingBrowseFocusIndex < 0) {
            browseCountAtMoreFocus = -1
        }
    }
    val handleRequestMoreSongs: () -> Unit = {
        if (!browseLoading && browseMore) {
            browseAppendFromCount = browseSongs.size
            loadBrowse(true)
        }
    }
    val handleFocusLastSong: () -> Unit = {
        browseAppendFromCount = -1
        browseCountAtMoreFocus = -1
        pendingBrowseFocusIndex = -1
        pageScope.launch { focusBrowseSongAt(browseSongs.lastIndex) }
    }

    val hostModifier = with(columnScope) { Modifier.weight(1f).fillMaxWidth() }

    if (browseKind == "artist") {
        ArtistDetailView(
            item = item,
            plugin = plugin,
            sourceName = sourceName,
            artwork = artwork,
            meta = subjectMeta,
            saved = saved,
            songs = songs,
            albums = albums,
            songKeys = browseSongKeys,
            albumKeys = browseAlbumKeys,
            favoriteKeys = libraryFavoriteKeys,
            mvCapableIds = mvCapableIds,
            navTabFocus = navTabFocus,
            shellFocus = shellFocus,
            overlays = overlays,
            pageScope = pageScope,
            showBrowseMore = showBrowseMore,
            browseMoreFocused = browseMoreFocused,
            onBrowseMoreFocusChanged = handleMoreFocusChanged,
            onRequestLoadMoreSongs = handleRequestMoreSongs,
            onFocusLastSong = handleFocusLastSong,
            onResetDiscoveryRoot = onResetDiscoveryRoot,
            onShowSubjectMenu = onShowSubjectMenu,
            modifier = hostModifier,
        )
    } else {
        AlbumOrSheetDetailView(
            isAlbum = browseKind == "album",
            item = item,
            plugin = plugin,
            sourceName = sourceName,
            artwork = artwork,
            meta = subjectMeta,
            description = description,
            artistName = albumArtistName,
            saved = saved,
            songs = songs,
            songKeys = browseSongKeys,
            favoriteKeys = libraryFavoriteKeys,
            mvCapableIds = mvCapableIds,
            navTabFocus = navTabFocus,
            shellFocus = shellFocus,
            overlays = overlays,
            showBrowseMore = showBrowseMore,
            onBrowseMoreFocusChanged = handleMoreFocusChanged,
            onRequestLoadMoreSongs = handleRequestMoreSongs,
            onFocusLastSong = handleFocusLastSong,
            onResetDiscoveryRoot = onResetDiscoveryRoot,
            onShowSubjectMenu = onShowSubjectMenu,
            modifier = hostModifier,
        )
    }
}
