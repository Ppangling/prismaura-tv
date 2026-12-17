package tv.prism.ui.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.library.MusicPlaylist
import tv.prism.library.Song
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.MusicCollageArtwork
import tv.prism.ui.widgets.PlaylistArtwork
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.focusedMarquee
import tv.prism.ui.widgets.isMonoPalette
import tv.prism.ui.widgets.isValidArtworkUrl
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.rememberVisualFocusActive
import tv.prism.ui.widgets.tvClickable

/**
 * The four real-data Home presentation states:
 * 1. [NoSourcesFullCanvas]: zero active sources (no sources installed, or all disabled with no queue/shelves).
 * 2. [FreshStarterGuide]: active sources, no current playing song, and zero visible personal shelves (`07-空队列.png`).
 * 3. [SparseExplore]: sparse personal data (`0` visible shelves, or every visible shelf has `<= 2` items)
 *    -> Room 06.4 horizontal `.entrances64` route strip (`05-初次收听.png`, `06-只有一张歌单.png`).
 * 4. [RichShelves]: at least one visible shelf has `>= 3` real items -> switch bar + horizontal card strip (`TV.png`).
 */
internal enum class HomeLayoutMode {
    NoSourcesFullCanvas,
    FreshStarterGuide,
    SparseExplore,
    RichShelves,
}

internal fun resolveHomeLayoutMode(
    hasActiveSources: Boolean,
    hasInstalledSources: Boolean,
    hasQueue: Boolean,
    song: Song?,
    visibleShelves: List<HomeShelf>,
): HomeLayoutMode {
    val showHomePlayer = hasActiveSources || hasQueue
    val isFullEmptyCanvas = !showHomePlayer && visibleShelves.isEmpty()
    if (isFullEmptyCanvas) return HomeLayoutMode.NoSourcesFullCanvas

    if (hasActiveSources && song == null && visibleShelves.isEmpty()) {
        return HomeLayoutMode.FreshStarterGuide
    }

    val isSparsePersonalData = visibleShelves.isEmpty() ||
        visibleShelves.all { it.cardKeys.size <= 2 }
    if (isSparsePersonalData) return HomeLayoutMode.SparseExplore

    return HomeLayoutMode.RichShelves
}

internal sealed interface SparsePlaylistArt {
    data class Collage(val urls: List<String>) : SparsePlaylistArt
    data class Single(val url: String) : SparsePlaylistArt
    data class DiscEmblem(val seed: String) : SparsePlaylistArt
}

internal fun resolveSparsePlaylistArt(
    playlist: MusicPlaylist,
    currentSongArtwork: String?,
    excludedArtworks: Set<String> = emptySet(),
): SparsePlaylistArt {
    val heroArt = currentSongArtwork?.trim().orEmpty().takeIf(::isValidArtworkUrl)
    val excluded = buildSet {
        if (heroArt != null) add(heroArt)
        excludedArtworks.forEach { raw ->
            val trimmed = raw.trim()
            if (isValidArtworkUrl(trimmed)) add(trimmed)
        }
    }
    val distinct = ArrayList<String>(4)
    for (song in playlist.songs) {
        val url = song.artwork.trim()
        if (isValidArtworkUrl(url) && url != playlist.artwork && url !in distinct) {
            distinct.add(url)
            if (distinct.size == 4) break
        }
    }
    if (distinct.size >= 4) {
        val ordered = if (distinct.first() in excluded) {
            distinct.filter { it !in excluded } + distinct.filter { it in excluded }
        } else {
            distinct
        }
        return SparsePlaylistArt.Collage(ordered.take(4))
    }
    if (distinct.isEmpty()) {
        return SparsePlaylistArt.DiscEmblem(playlist.name)
    }
    val preferred = distinct.firstOrNull { it !in excluded }
    return if (preferred != null) {
        SparsePlaylistArt.Single(preferred)
    } else {
        SparsePlaylistArt.DiscEmblem(playlist.name)
    }
}

internal sealed interface HomeSparseEntry {
    val id: String
    val focusKey: String

    data class PlaylistEntry(
        val playlist: MusicPlaylist,
        val art: SparsePlaylistArt,
    ) : HomeSparseEntry {
        override val id: String = "playlist:${playlist.id}"
        override val focusKey: String = "home:$HOME_PLAYLISTS:${playlist.id}"
    }

    data class FavoritesEntry(
        val count: Int,
    ) : HomeSparseEntry {
        override val id: String = "favorites"
        override val focusKey: String = "home:sparse:favorites"
    }

    data class SongEntry(
        val song: Song,
        val shelfId: String,
    ) : HomeSparseEntry {
        override val id: String = "song:$shelfId:${song.key}"
        override val focusKey: String = "home:$shelfId:${song.key}"
    }

    data class ArtistEntry(
        val song: Song,
        val artistName: String,
        val canOpenArtist: Boolean,
    ) : HomeSparseEntry {
        override val id: String = "artist:$artistName"
        override val focusKey: String = "home:sparse:artist"
    }

    data class RadioEntry(
        val active: Boolean,
        val loading: Boolean,
        val status: String,
    ) : HomeSparseEntry {
        override val id: String = "radio"
        override val focusKey: String = "home:sparse:radio"
    }

    data object ImportPlaylistEntry : HomeSparseEntry {
        override val id: String = "import-playlist"
        override val focusKey: String = "home:sparse:import"
    }

    data object CloudAccountEntry : HomeSparseEntry {
        override val id: String = "cloud-account"
        override val focusKey: String = "home:sparse:cloud"
    }

    data object DiscoverEntry : HomeSparseEntry {
        override val id: String = "discover"
        override val focusKey: String = "home:sparse:discover"
    }
}

/**
 * Builds Room 06.4 `.entrances64` route entries matching `05-初次收听.png`, `06-只有一张歌单.png`,
 * and `07-空队列.png`:
 * - Playing + 1 playlist (`06`): `[Playlist] + [Artist] + [Aurora Radio]`.
 * - Playing + 0 playlists (`05`): optional `[Favorites]` (if favorites exist & recent <= 1) +
 *   `[Artist] + [Aurora Radio]`.
 * - Empty queue + active sources (`07`): optional single `[Playlist]` + `[Import Playlist] + [Cloud Account]`.
 */
internal fun buildSparseExploreEntries(
    song: Song?,
    shelves: List<HomeShelf>,
    hasActiveSources: Boolean,
    hasCloudAccountSources: Boolean = false,
    hasDiscoverSources: Boolean = true,
    hasImportSources: Boolean = true,
    heroShowsDiscover: Boolean = false,
    canOpenArtist: Boolean,
    radioActive: Boolean,
    radioLoading: Boolean,
    radioStatus: String,
    favoritesCount: Int = 0,
    recentCount: Int = 0,
    hiddenShelves: Set<String> = emptySet(),
): List<HomeSparseEntry> = buildList {
    val playlists = shelves.firstOrNull { it.id == HOME_PLAYLISTS }?.playlists.orEmpty()
    val validArtist = song?.artist?.trim()?.takeIf { it.isNotBlank() && it != "未知歌手" }

    if (playlists.size in 1..2 && HOME_PLAYLISTS !in hiddenShelves) {
        playlists.forEach { playlist ->
            val art = resolveSparsePlaylistArt(playlist, song?.artwork)
            add(HomeSparseEntry.PlaylistEntry(playlist = playlist, art = art))
        }
    }

    if (song != null) {
        if (favoritesCount > 0 && "favorites" !in hiddenShelves && recentCount <= 1 && isEmpty()) {
            add(HomeSparseEntry.FavoritesEntry(count = favoritesCount))
        }
        if (hasActiveSources && validArtist != null && size < 2) {
            add(
                HomeSparseEntry.ArtistEntry(
                    song = song,
                    artistName = validArtist,
                    canOpenArtist = canOpenArtist,
                ),
            )
        }
        if (hasActiveSources) {
            add(
                HomeSparseEntry.RadioEntry(
                    active = radioActive,
                    loading = radioLoading,
                    status = radioStatus,
                ),
            )
        } else if (isEmpty()) {
            // Offline fallback with sparse personal data so the user can still jump into saved items.
            playlists.take(2).forEach { playlist ->
                add(HomeSparseEntry.PlaylistEntry(playlist, resolveSparsePlaylistArt(playlist, song.artwork)))
            }
            if (isEmpty()) {
                shelves.firstOrNull { it.id != HOME_PLAYLISTS }?.covers
                    ?.filter { it.key != song.key }
                    ?.take(2)
                    ?.forEach { track ->
                        add(HomeSparseEntry.SongEntry(track, shelves.first().id))
                    }
            }
        }
    } else if (hasActiveSources) {
        if (hasImportSources) {
            add(HomeSparseEntry.ImportPlaylistEntry)
        }
        if (hasCloudAccountSources) {
            add(HomeSparseEntry.CloudAccountEntry)
        } else if (hasDiscoverSources && !heroShowsDiscover) {
            add(HomeSparseEntry.DiscoverEntry)
        }
    }

    if (isEmpty() && hasActiveSources && hasDiscoverSources && !heroShowsDiscover) {
        add(HomeSparseEntry.DiscoverEntry)
    }
}

/**
 * Room 06.4 `.entrances64` sparse route strip (`05-初次收听.png`, `06-只有一张歌单.png`, `07-空队列.png`):
 * - Clean `1.dp` horizontal `c.line` divider above `20.dp` (`10.dp` compact) padding.
 * - No section heading above the strip.
 * - Landscape (`pageBodyWidth >= 500.dp`): equal-width horizontal `Row` of borderless `.route64` buttons.
 * - Portrait compact (`pageBodyWidth < 500.dp`): vertical `Column` stack.
 */
@Composable
internal fun HomeSparseEntrancesSection(
    entries: List<HomeSparseEntry>,
    entryRequesters: List<FocusRequester>,
    radioAnchor: FocusAnchor,
    currentSongKey: String?,
    onUpToHeader: () -> Boolean,
    onOpenPlaylist: (String) -> Unit,
    onOpenFavorites: () -> Unit,
    onPlaySong: (Song) -> Unit,
    onOpenTrackMenu: (Song, String, FocusRequester) -> Unit,
    onOpenArtist: (Song) -> Unit,
    onRadioClick: () -> Unit,
    onRadioLongPress: () -> Unit,
    onImportPlaylist: () -> Unit,
    onOpenCloudAccounts: () -> Unit,
    onDiscoverClick: () -> Unit,
    onFocusCaptured: (FocusRequester) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (entries.isEmpty()) return
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val isShort = viewport.isShortHeight
    val isPhone = viewport.isPortrait && viewport.isCompactWidth
    val stacked = viewport.pageBodyWidth < 500.dp
    val badgeSize = when {
        isShort -> 36.dp
        isPhone -> 42.dp
        else -> 60.dp
    }
    val topGap = when {
        isShort -> 8.dp
        isPhone -> 10.dp
        else -> 20.dp
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(c.line),
        )

        if (stacked) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = topGap),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                entries.forEachIndexed { idx, entry ->
                    val req = entryRequesters[idx]
                    val prevReq = entryRequesters.getOrNull(idx - 1)
                    val nextReq = entryRequesters.getOrNull(idx + 1)
                    val routeMod = Modifier
                        .fillMaxWidth()
                        .then(
                            if (entry is HomeSparseEntry.RadioEntry) Modifier.focusAnchor(radioAnchor)
                            else Modifier.focusRequester(req),
                        )
                        .keepFocusVisible()
                        .onFocusChanged { if (it.isFocused) onFocusCaptured(req) }
                        .focusProperties {
                            left = FocusRequester.Cancel
                            right = FocusRequester.Cancel
                            if (prevReq != null) up = prevReq
                            if (nextReq != null) down = nextReq
                        }
                        .onPreviewKeyEvent { event ->
                            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (event.key) {
                                Key.DirectionUp -> if (idx == 0) onUpToHeader() else false
                                else -> false
                            }
                        }
                    HomeRouteEntryRow(
                        entry = entry,
                        requester = req,
                        currentSongKey = currentSongKey,
                        badgeSize = badgeSize,
                        compact = isShort || isPhone,
                        onOpenPlaylist = onOpenPlaylist,
                        onOpenFavorites = onOpenFavorites,
                        onPlaySong = onPlaySong,
                        onOpenTrackMenu = onOpenTrackMenu,
                        onOpenArtist = onOpenArtist,
                        onRadioClick = onRadioClick,
                        onRadioLongPress = onRadioLongPress,
                        onImportPlaylist = onImportPlaylist,
                        onOpenCloudAccounts = onOpenCloudAccounts,
                        onDiscoverClick = onDiscoverClick,
                        modifier = routeMod,
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = topGap),
                horizontalArrangement = Arrangement.spacedBy(homeShelfGap(viewport)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                entries.forEachIndexed { idx, entry ->
                    val req = entryRequesters[idx]
                    val leftReq = if (idx > 0) entryRequesters[idx - 1] else FocusRequester.Cancel
                    val rightReq = if (idx + 1 < entries.size) entryRequesters[idx + 1] else FocusRequester.Cancel
                    val widthMod = if (entries.size == 1) {
                        Modifier.fillMaxWidth(0.48f)
                    } else {
                        Modifier.weight(1f)
                    }
                    val routeMod = widthMod
                        .then(
                            if (entry is HomeSparseEntry.RadioEntry) Modifier.focusAnchor(radioAnchor)
                            else Modifier.focusRequester(req),
                        )
                        .keepFocusVisible()
                        .onFocusChanged { if (it.isFocused) onFocusCaptured(req) }
                        .focusProperties {
                            left = leftReq
                            right = rightReq
                        }
                        .onPreviewKeyEvent { event ->
                            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (event.key) {
                                Key.DirectionUp -> onUpToHeader()
                                else -> false
                            }
                        }
                    HomeRouteEntryRow(
                        entry = entry,
                        requester = req,
                        currentSongKey = currentSongKey,
                        badgeSize = badgeSize,
                        compact = isShort,
                        onOpenPlaylist = onOpenPlaylist,
                        onOpenFavorites = onOpenFavorites,
                        onPlaySong = onPlaySong,
                        onOpenTrackMenu = onOpenTrackMenu,
                        onOpenArtist = onOpenArtist,
                        onRadioClick = onRadioClick,
                        onRadioLongPress = onRadioLongPress,
                        onImportPlaylist = onImportPlaylist,
                        onOpenCloudAccounts = onOpenCloudAccounts,
                        onDiscoverClick = onDiscoverClick,
                        modifier = routeMod,
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeRouteEntryRow(
    entry: HomeSparseEntry,
    requester: FocusRequester,
    currentSongKey: String?,
    badgeSize: Dp,
    compact: Boolean,
    onOpenPlaylist: (String) -> Unit,
    onOpenFavorites: () -> Unit,
    onPlaySong: (Song) -> Unit,
    onOpenTrackMenu: (Song, String, FocusRequester) -> Unit,
    onOpenArtist: (Song) -> Unit,
    onRadioClick: () -> Unit,
    onRadioLongPress: () -> Unit,
    onImportPlaylist: () -> Unit,
    onOpenCloudAccounts: () -> Unit,
    onDiscoverClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val glyphSize = (badgeSize.value * 0.40f).coerceIn(17f, 25f).dp

    when (entry) {
        is HomeSparseEntry.PlaylistEntry -> {
            val subtitle = "${entry.playlist.songs.size} 首 · 我的歌单"
            HomeRouteButton(
                title = entry.playlist.name,
                subtitle = subtitle,
                active = false,
                compact = compact,
                onClick = { onOpenPlaylist(entry.playlist.id) },
                onLongPress = null,
                modifier = modifier,
            ) {
                PlaylistArtwork(
                    playlist = entry.playlist,
                    modifier = Modifier.size(badgeSize).clip(RoundedCornerShape(6.dp)),
                    sampleSize = 180,
                ) {
                    PlaylistRouteBadge(
                        playlistName = entry.playlist.name,
                        art = entry.art,
                        size = badgeSize,
                        glyphSize = glyphSize,
                    )
                }
            }
        }

        is HomeSparseEntry.FavoritesEntry -> {
            HomeRouteButton(
                title = "收藏歌曲",
                subtitle = "${entry.count} 首",
                active = false,
                compact = compact,
                onClick = onOpenFavorites,
                onLongPress = null,
                modifier = modifier,
            ) {
                val shape = RoundedCornerShape(6.dp)
                Box(
                    Modifier
                        .size(badgeSize)
                        .clip(shape)
                        .background(c.lift)
                        .border(1.dp, c.rim, shape),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph("heart", Modifier.size(glyphSize), c.foreground.copy(alpha = 0.90f))
                }
            }
        }

        is HomeSparseEntry.SongEntry -> {
            val isCurrent = currentSongKey == entry.song.key
            HomeRouteButton(
                title = entry.song.title,
                subtitle = entry.song.artist.ifBlank { entry.song.sourceLabel.ifBlank { "未知歌手" } },
                active = isCurrent,
                compact = compact,
                onClick = { onPlaySong(entry.song) },
                onLongPress = { onOpenTrackMenu(entry.song, entry.shelfId, requester) },
                modifier = modifier,
            ) {
                HomeSquareCover(
                    title = entry.song.title,
                    artwork = entry.song.artwork,
                    radius = 6.dp,
                    sampleSize = 180,
                    modifier = Modifier.size(badgeSize),
                )
            }
        }

        is HomeSparseEntry.ArtistEntry -> {
            HomeRouteButton(
                title = if (entry.canOpenArtist) "查看歌手作品" else "搜索歌手作品",
                subtitle = entry.artistName,
                active = false,
                compact = compact,
                onClick = { onOpenArtist(entry.song) },
                onLongPress = null,
                modifier = modifier,
            ) {
                CircleRouteBadge(
                    icon = "artist",
                    size = badgeSize,
                    glyphSize = glyphSize,
                )
            }
        }

        is HomeSparseEntry.RadioEntry -> {
            val subtitle = when {
                entry.active -> entry.status.ifBlank { if (entry.loading) "续曲中" else "正在续播" }
                entry.loading -> entry.status.ifBlank { "准备中…" }
                else -> "根据听歌记录续播"
            }
            HomeRouteButton(
                title = "极光电台",
                subtitle = subtitle,
                active = entry.active,
                compact = compact,
                onClick = onRadioClick,
                onLongPress = onRadioLongPress,
                modifier = modifier,
            ) {
                Box(
                    Modifier.size(badgeSize),
                    contentAlignment = Alignment.Center,
                ) {
                    RadioWaveSwatch(
                        modifier = Modifier.fillMaxSize(),
                        radius = 6.dp,
                    )
                    Glyph(
                        kind = "radio",
                        modifier = Modifier.size((badgeSize.value * 0.44f).coerceIn(18f, 27f).dp),
                        color = Color(0xFFFFFAF1),
                    )
                }
            }
        }

        HomeSparseEntry.ImportPlaylistEntry -> {
            HomeRouteButton(
                title = "导入歌单",
                subtitle = "从已有歌单开始",
                active = false,
                compact = compact,
                onClick = onImportPlaylist,
                onLongPress = null,
                modifier = modifier,
            ) {
                WarmAtmosphericRouteBadge(
                    icon = "queue",
                    size = badgeSize,
                    glyphSize = glyphSize,
                )
            }
        }

        HomeSparseEntry.CloudAccountEntry -> {
            HomeRouteButton(
                title = "云端账号",
                subtitle = "登录后查看云端音乐",
                active = false,
                compact = compact,
                onClick = onOpenCloudAccounts,
                onLongPress = null,
                modifier = modifier,
            ) {
                CircleRouteBadge(
                    icon = "cloud",
                    size = badgeSize,
                    glyphSize = glyphSize,
                )
            }
        }

        HomeSparseEntry.DiscoverEntry -> {
            HomeRouteButton(
                title = "发现音乐",
                subtitle = "榜单与精选歌单",
                active = false,
                compact = compact,
                onClick = onDiscoverClick,
                onLongPress = null,
                modifier = modifier,
            ) {
                CircleRouteBadge(
                    icon = "compass",
                    size = badgeSize,
                    glyphSize = glyphSize,
                )
            }
        }
    }
}

/**
 * Room 06.4 borderless `.route64` row button:
 * `[60dp badge]  <Title / Subtitle>  ›` with `c.focus` outline & subtle `c.lift` wash on focus.
 */
@Composable
private fun HomeRouteButton(
    title: String,
    subtitle: String,
    active: Boolean,
    compact: Boolean,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)?,
    modifier: Modifier = Modifier,
    leading: @Composable () -> Unit,
) {
    val c = LocalPrismColors.current
    var rawFocused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(rawFocused)
    val shape = RoundedCornerShape(8.dp)

    Row(
        modifier = modifier
            .heightIn(min = if (compact) 52.dp else 64.dp)
            .onFocusChanged { rawFocused = it.isFocused }
            .auraFocus(shape = shape, scale = 1f, ring = c.focus)
            .clip(shape)
            .background(if (visualFocused) c.lift else Color.Transparent)
            .semantics {
                contentDescription = "$title，$subtitle"
                if (active) selected = true
            }
            .tvClickable(onClick = onClick, onLongPress = onLongPress, role = Role.Button)
            .padding(start = 4.dp, end = 10.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 14.dp),
    ) {
        leading()
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 4.dp),
        ) {
            Text(
                text = title,
                color = if (active) c.accent else c.foreground,
                fontFamily = FontFamily.SansSerif,
                fontSize = if (compact) 14.sp else 15.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.focusedMarquee(visualFocused),
            )
            Text(
                text = subtitle,
                color = c.muted,
                fontFamily = FontFamily.SansSerif,
                fontSize = if (compact) 11.5.sp else 12.5.sp,
                fontWeight = FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Glyph(
            kind = "chevR",
            modifier = Modifier.size(if (compact) 12.dp else 14.dp),
            color = if (visualFocused) c.foreground.copy(alpha = 0.86f) else c.muted.copy(alpha = 0.54f),
        )
    }
}

@Composable
private fun CircleRouteBadge(
    icon: String,
    size: Dp,
    glyphSize: Dp,
) {
    val c = LocalPrismColors.current
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(c.lift),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(
            kind = icon,
            modifier = Modifier.size(glyphSize),
            color = c.foreground.copy(alpha = 0.90f),
        )
    }
}

@Composable
private fun PlaylistRouteBadge(
    playlistName: String,
    art: SparsePlaylistArt,
    size: Dp,
    glyphSize: Dp,
) {
    val c = LocalPrismColors.current
    val shape = RoundedCornerShape(6.dp)
    when (art) {
        is SparsePlaylistArt.Collage -> {
            Box(
                Modifier
                    .size(size)
                    .clip(shape)
                    .background(c.lift),
                contentAlignment = Alignment.Center,
            ) {
                MusicCollageArtwork(
                    title = playlistName,
                    artworkUrls = art.urls,
                    modifier = Modifier.fillMaxSize(),
                    sampleSize = 180,
                    tileSampleSize = 96,
                )
                Box(Modifier.fillMaxSize().background(Color(0x52100D08)))
                Glyph("queue", Modifier.size(glyphSize), Color(0xFFFFFAF1))
                Box(Modifier.fillMaxSize().border(1.dp, c.rim, shape))
            }
        }
        is SparsePlaylistArt.Single -> {
            Box(
                Modifier
                    .size(size)
                    .clip(shape),
                contentAlignment = Alignment.Center,
            ) {
                HomeSquareCover(
                    title = playlistName,
                    artwork = art.url,
                    radius = 6.dp,
                    sampleSize = 180,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(Modifier.fillMaxSize().background(Color(0x52100D08)))
                Glyph("queue", Modifier.size(glyphSize), Color(0xFFFFFAF1))
            }
        }
        is SparsePlaylistArt.DiscEmblem -> {
            WarmAtmosphericRouteBadge(
                icon = "queue",
                size = size,
                glyphSize = glyphSize,
            )
        }
    }
}

/**
 * Warm dusk atmospheric badge matching `.listMark` in `06-只有一张歌单.png` and `07-空队列.png`.
 */
@Composable
private fun WarmAtmosphericRouteBadge(
    icon: String,
    size: Dp,
    glyphSize: Dp,
) {
    val c = LocalPrismColors.current
    val isMono = c.isMonoPalette()
    val shape = RoundedCornerShape(6.dp)
    val skyColors = remember(isMono) {
        if (isMono) {
            listOf(Color(0xFF282A2E), Color(0xFF43454B), Color(0xFF1A1B1E))
        } else {
            listOf(Color(0xFF3E4A5C), Color(0xFFA87849), Color(0xFF2B221B))
        }
    }
    Box(
        Modifier
            .size(size)
            .clip(shape)
            .border(1.dp, c.rim, shape),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(
                brush = Brush.verticalGradient(
                    0.00f to skyColors[0],
                    0.56f to skyColors[1],
                    1.00f to skyColors[2],
                ),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    0.00f to (if (isMono) Color(0x55FFFFFF) else Color(0x70FFE1B2)),
                    1.00f to Color.Transparent,
                    center = Offset(this.size.width * 0.52f, this.size.height * 0.48f),
                    radius = this.size.maxDimension * 0.56f,
                ),
                radius = this.size.maxDimension * 0.56f,
                center = Offset(this.size.width * 0.52f, this.size.height * 0.48f),
            )
            drawRect(Color(0x40100D08))
        }
        Glyph(
            kind = icon,
            modifier = Modifier.size(glyphSize),
            color = Color(0xFFFFFAF1),
        )
    }
}
