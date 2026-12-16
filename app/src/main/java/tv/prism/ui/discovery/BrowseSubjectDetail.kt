package tv.prism.ui.discovery

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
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
import tv.prism.loadAllBrowseSongsAndRun
import tv.prism.library.LibraryState
import tv.prism.library.Song
import tv.prism.ui.library.PlaylistPickerPanel
import tv.prism.ui.widgets.PrismDialog
import tv.prism.ui.widgets.RestoreFocusAfterDialog
import tv.prism.library.SavedSubject
import tv.prism.sources.Plugin
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.PrismOverlayState
import tv.prism.ui.PrismShellFocusState
import tv.prism.ui.ShellvonEasterEggDetailView
import tv.prism.ui.isShellvonEntity
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.ApplyPrismDialogWindow
import tv.prism.ui.widgets.Room05DrawerScrim
import tv.prism.ui.widgets.prismSafeDrawingPadding
import tv.prism.ui.widgets.rememberPrismDialogReveal
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.resolveRoom05DrawerLayout
import tv.prism.ui.widgets.uniqueComposeKeys

private val ARTIST_SPLIT_REGEX = Regex("""[/、,，&]|(?:\s+feat\.?\s+)|(?:\s+ft\.?\s+)""", RegexOption.IGNORE_CASE)

private fun resolveLocalHeardSongsForArtist(
    artistName: String,
    libraryState: LibraryState,
): List<Song> {
    val target = artistName.trim()
    if (target.isEmpty() || target == "未知歌手") return emptyList()
    val seen = HashSet<String>()
    val matches = ArrayList<Song>()
    fun consider(song: Song) {
        if (!seen.add(song.key)) return
        val raw = song.artist.trim()
        if (raw.isEmpty() || raw == "未知歌手") return
        val matched = raw.equals(target, ignoreCase = true) ||
            raw.split(ARTIST_SPLIT_REGEX).any { it.trim().equals(target, ignoreCase = true) }
        if (matched) matches.add(song)
    }
    libraryState.listens.sortedByDescending { it.lastPlayed }.forEach { consider(it.song) }
    libraryState.recent.forEach(::consider)
    libraryState.favorites.forEach(::consider)
    return matches
}

private val HTML_COMMENT_REGEX = Regex("""<!--[\s\S]*?-->""")
private val HTML_BR_REGEX = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
private val HTML_BLOCK_END_REGEX = Regex("""</(?:p|div|li|tr|h[1-6])>""", RegexOption.IGNORE_CASE)
private val HTML_TAG_REGEX = Regex("""</?[a-zA-Z][^>]*>""")
private val HTML_ENTITY_REGEX = Regex("""&(#x[0-9a-fA-F]+|#\d+|[a-zA-Z]+);""")
private val INLINE_SPACES_REGEX = Regex("""[ \t\u00A0]+""")
private val PLACEHOLDER_DESCRIPTIONS = setOf(
    "null",
    "undefined",
    "none",
    "n/a",
    "暂无",
    "暂无简介",
    "暂无介绍",
    "暂无描述",
    "无简介",
    "无介绍",
    "无",
    "暂无歌手简介",
    "暂无专辑简介",
    "暂无歌单简介",
    "暂无相关简介",
    "暂无相关介绍",
)

/**
 * Cleans raw artist / album / playlist descriptions returned by plugins:
 * converts `<br>` and block-closing tags to newlines, strips remaining HTML tags,
 * decodes common HTML entities, collapses redundant whitespace/blank lines,
 * and filters placeholder or punctuation-only values.
 */
internal fun sanitizeSubjectDescription(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    val withoutTags = raw
        .replace("\r\n", "\n")
        .replace('\r', '\n')
        .replace(HTML_COMMENT_REGEX, "")
        .replace(HTML_BR_REGEX, "\n")
        .replace(HTML_BLOCK_END_REGEX, "\n")
        .replace(HTML_TAG_REGEX, "")
    val decoded = HTML_ENTITY_REGEX.replace(withoutTags) { match ->
        val token = match.groupValues[1]
        when (token.lowercase(Locale.ROOT)) {
            "nbsp" -> " "
            "amp" -> "&"
            "quot" -> "\""
            "apos" -> "'"
            "lt" -> "<"
            "gt" -> ">"
            "mdash" -> "—"
            "ndash" -> "–"
            "hellip" -> "…"
            "ldquo" -> "“"
            "rdquo" -> "”"
            "lsquo" -> "‘"
            "rsquo" -> "’"
            else -> {
                val codePoint = when {
                    token.startsWith("#x", ignoreCase = true) -> token.substring(2).toIntOrNull(16)
                    token.startsWith("#") -> token.substring(1).toIntOrNull(10)
                    else -> null
                }
                when {
                    codePoint == null || !Character.isValidCodePoint(codePoint) -> match.value
                    codePoint == 0xA0 -> " "
                    codePoint == '\n'.code || codePoint == '\t'.code || codePoint >= 0x20 ->
                        String(Character.toChars(codePoint))
                    else -> ""
                }
            }
        }
    }
    val lines = ArrayList<String>()
    var previousBlank = true
    for (rawLine in decoded.split('\n')) {
        val normalizedLine = rawLine
            .replace(INLINE_SPACES_REGEX, " ")
            .trim { it.isWhitespace() || it == '\u00A0' || it == '\u3000' }
        if (normalizedLine.isEmpty()) {
            if (!previousBlank) {
                lines += ""
                previousBlank = true
            }
        } else {
            lines += normalizedLine
            previousBlank = false
        }
    }
    while (lines.isNotEmpty() && lines.last().isEmpty()) {
        lines.removeAt(lines.lastIndex)
    }
    val cleaned = lines.joinToString("\n")
    if (cleaned.isEmpty() || cleaned.none { it.isLetterOrDigit() }) return ""
    val stripped = cleaned.trim { !it.isLetterOrDigit() }.lowercase(Locale.ROOT)
    if (stripped in PLACEHOLDER_DESCRIPTIONS) return ""
    return cleaned
}

private fun isLikelySongPayload(item: JSONObject): Boolean =
    item.optDouble("duration", 0.0) > 0.0 ||
        item.optString("album").isNotBlank() ||
        item.has("qualities") ||
        item.optString("rawLrc").isNotBlank() ||
        item.optString("lrc").isNotBlank() ||
        item.optString("songmid").isNotBlank()

internal fun extractSubjectDescription(
    kind: String,
    browseInfo: JSONObject?,
    item: JSONObject,
): String {
    val rawInfo = browseInfo?.optString("description").orEmpty()
    val rawItem = item.optString("description")
    val itemLooksLikeSong = kind == "artist" && isLikelySongPayload(item)
    val infoCopiedFromSong = itemLooksLikeSong &&
        browseInfo != null &&
        isLikelySongPayload(browseInfo) &&
        rawInfo == rawItem
    if (!infoCopiedFromSong) {
        val fromInfo = sanitizeSubjectDescription(rawInfo)
        if (fromInfo.isNotEmpty()) return fromInfo
    }
    if (itemLooksLikeSong) return ""
    return sanitizeSubjectDescription(rawItem)
}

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
    val publish = sanitizePublishDate(browseInfo?.optString("publishDate"))
        .ifBlank {
            browseInfo?.optLong("publishTime", 0L)?.takeIf { it > 0 }
                ?.let { sanitizePublishDate(SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date(it))) }
                .orEmpty()
        }
        .ifBlank { sanitizePublishDate(item.optString("publishDate")) }
        .ifBlank { sanitizePublishDate(item.optString("date")) }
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

    val description = remember(browseKind, browseInfo, item) {
        extractSubjectDescription(browseKind, browseInfo, item)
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

    val localHeardSongs = remember(browseKind, browseTitle, libraryState) {
        if (browseKind == "artist") resolveLocalHeardSongsForArtist(browseTitle, libraryState) else emptyList()
    }
    val sheetOriginLabel = remember(browseKind, sourceName, browseInfo, item) {
        when {
            browseKind == "album" -> "专辑"
            browseInfo?.optBoolean("chart") == true || item.optBoolean("chart") -> "音乐榜单"
            sourceName.isNotBlank() -> sourceName
            else -> "歌单"
        }
    }
    val launchKeywordSearch: (String) -> Unit = { rawQuery ->
        val query = rawQuery.trim()
        if (query.isNotBlank()) {
            playerOpen = false
            searchViewModel.editDraft(query)
            searchType = "music"
            page = "search"
            if (!busy || searchSession.isRunning) search(query, navigating = true)
        }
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
        val approxRow = (idx + 1).coerceAtMost(shellFocus.browseSongListState.layoutInfo.totalItemsCount.coerceAtLeast(1) - 1)
        return targetRequester.requestAfterScroll {
            shellFocus.browseSongListState.scrollToItem(approxRow)
        }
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

    val pickerFocus = remember(browseGeneration) { FocusRequester() }
    var pickedTracks by remember(browseGeneration) { mutableStateOf<List<Song>?>(null) }
    RestoreFocusAfterDialog(
        open = pickedTracks != null,
        origin = pickerFocus,
        fallback = shellFocus.detailHeaderFocus.requester,
        enabled = !inTouchMode,
    )
    pickedTracks?.let { tracks ->
        val close = { pickedTracks = null }
        PrismDialog(onDismissRequest = close, applyEdgeInsets = false) {
            ApplyPrismDialogWindow(dimAmount = 0f, blurRadius = 10, allowBlur = true)
            val reveal by rememberPrismDialogReveal()
            val viewport = LocalPrismViewport.current
            val layout = resolveRoom05DrawerLayout(viewport)
            Box(Modifier.fillMaxSize()) {
                Room05DrawerScrim(
                    reveal = reveal,
                    isBottomSheet = layout.isBottomSheet,
                    onDismiss = close,
                )
                Box(
                    Modifier
                        .fillMaxSize()
                        .then(
                            if (layout.isBottomSheet) {
                                Modifier.prismSafeDrawingPadding(
                                    sides = WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
                                    includeIme = true,
                                )
                            } else {
                                Modifier.prismSafeDrawingPadding(includeIme = true)
                            },
                        ),
                ) {
                    PlaylistPickerPanel(tracks, libraryState, close, browseTitle)
                }
            }
        }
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
            onShowSubjectMenu = onShowSubjectMenu,
            favoriteKeys = libraryFavoriteKeys,
            mvCapableIds = mvCapableIds,
            navTabFocus = navTabFocus,
            shellFocus = shellFocus,
            overlays = overlays,
            pageScope = pageScope,
            showBrowseMore = showBrowseMore,
            onBrowseMoreFocusChanged = handleMoreFocusChanged,
            onRequestLoadMoreSongs = handleRequestMoreSongs,
            onFocusLastSong = handleFocusLastSong,
            onResetDiscoveryRoot = onResetDiscoveryRoot,
            pickerFocus = pickerFocus,
            onPlayAll = { shuffle ->
                loadAllBrowseSongsAndRun(
                    actionLabel = if (shuffle) "随机播放" else "播放全部",
                    cancelOnPlaybackChange = true,
                ) { allSongs ->
                    playCollection(allSongs, shuffle = shuffle)
                }
            },
            onAddToPlaylist = {
                loadAllBrowseSongsAndRun("加入歌单") { allSongs ->
                    pickedTracks = allSongs
                }
            },
            modifier = hostModifier,
            description = description,
            localHeardSongs = localHeardSongs,
            onSearchArtist = { launchKeywordSearch(browseTitle) },
            artistSubView = browseArtistSubView,
            onArtistSubViewChange = { browseArtistSubView = it },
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
            pickerFocus = pickerFocus,
            onPlayAll = { shuffle ->
                loadAllBrowseSongsAndRun(
                    actionLabel = if (shuffle) "随机播放" else "播放全部",
                    cancelOnPlaybackChange = true,
                ) { allSongs ->
                    playCollection(allSongs, shuffle = shuffle)
                }
            },
            onAddToPlaylist = {
                loadAllBrowseSongsAndRun("加入歌单") { allSongs ->
                    pickedTracks = allSongs
                }
            },
            modifier = hostModifier,
            publishDate = publish,
            originLabel = sheetOriginLabel,
            onSearchFallback = {
                val query = if (browseKind == "album" && albumArtistName.isNotBlank() && albumArtistName != "未知歌手") {
                    "$albumArtistName $browseTitle"
                } else {
                    browseTitle
                }
                launchKeywordSearch(query)
            },
        )
    }
}

private val DATE_YEAR_PREFIX = Regex("""^(\d{4})(?:[-/.年]\d{1,2}(?:[-/.月]\d{1,2}日?)?)?""")

/** Filters placeholder/invalid album release dates such as `0000-00-00`, `0`, `null`, or years before 1900. */
internal fun sanitizePublishDate(raw: String?): String {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return ""
    val lower = trimmed.lowercase(Locale.ROOT)
    if (lower in setOf("0", "null", "undefined", "unknown", "none", "n/a", "-", "--", "---")) return ""
    if (trimmed.all { it == '0' || it == '-' || it == '/' || it == '.' || it == ':' || it == ' ' }) return ""
    val yearMatch = DATE_YEAR_PREFIX.find(trimmed)
    if (yearMatch != null) {
        val year = yearMatch.groupValues[1].toIntOrNull() ?: return ""
        if (year < 1900) return ""
    }
    return trimmed
}
