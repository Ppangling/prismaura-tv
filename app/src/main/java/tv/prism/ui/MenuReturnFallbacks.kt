package tv.prism.ui

import tv.prism.catalog.Discovery
import tv.prism.library.LibraryState
import tv.prism.library.MusicPlaylist
import tv.prism.library.Song
import tv.prism.sources.Plugin
import tv.prism.ui.discovery.mergeDiscoverArtists
import tv.prism.ui.widgets.uniqueComposeKeys

/**
 * Captures neighboring focus candidates when a content menu opens so that if the menu action
 * deletes the origin item, focus can land smoothly on the next/previous/first surviving item.
 *
 * Each candidate resolves its scroll target lazily against the live post-deletion [LibraryState]
 * by business key rather than storing pre-deletion indices that shift after removal.
 */
internal fun captureMenuReturnFallbacks(
    page: String,
    overlays: PrismOverlayState,
    shellFocus: PrismShellFocusState,
    selectedList: String,
    selectedPlaylist: MusicPlaylist?,
    sheetGridCols: Int,
    currentLibrary: () -> LibraryState,
    currentPlugins: () -> List<Plugin>,
): List<MenuReturnCandidate> {
    fun neighborIndices(size: Int, index: Int): List<Int> = buildList {
        if (index + 1 < size) add(index + 1)
        if (index - 1 >= 0) add(index - 1)
        if (size > 0 && index != 0 && 0 !in this) add(0)
    }

    val libraryState = currentLibrary()
    val cols = sheetGridCols.coerceAtLeast(1)

    return when (page) {
        "library" -> {
            val track = overlays.trackMenu
            val collection = overlays.collectionMenu
            val subject = overlays.subjectMenu
            when {
                track != null && (selectedList == "favorites" || selectedList == "recent" || selectedList.startsWith("playlist:")) -> {
                    val playlistId = selectedPlaylist?.id
                    fun liveSongs(lib: LibraryState) = when {
                        selectedList == "recent" -> lib.recent
                        playlistId != null -> lib.playlists.firstOrNull { it.id == playlistId }?.songs.orEmpty()
                        else -> lib.favorites
                    }
                    val songs = liveSongs(libraryState)
                    val keys = uniqueComposeKeys(songs) { it.key }
                    val originKey = track.originFocus.removePrefix("song:")
                    val idx = keys.indexOf(originKey).takeIf { it >= 0 }
                        ?: songs.indexOfFirst { it.key == track.song.key }
                    if (idx >= 0) {
                        neighborIndices(songs.size, idx).map { nextIdx ->
                            val neighborRowKey = keys[nextIdx]
                            val neighborSongKey = songs[nextIdx].key
                            val req = shellFocus.trackFocus(neighborRowKey)
                            MenuReturnCandidate(req) {
                                val updatedSongs = liveSongs(currentLibrary())
                                val updatedKeys = uniqueComposeKeys(updatedSongs) { it.key }
                                val liveIdx = updatedKeys.indexOf(neighborRowKey).takeIf { it >= 0 }
                                    ?: updatedSongs.indexOfFirst { it.key == neighborSongKey }
                                if (liveIdx >= 0) shellFocus.librarySongListState.scrollToItem(liveIdx)
                            }
                        }
                    } else emptyList()
                }
                collection != null && selectedList == "playlists" -> {
                    val playlists = libraryState.playlists
                    val savedSheets = libraryState.subjects.filter { it.kind == "sheet" }
                    val idx = playlists.indexOfFirst { it.id == collection.playlistId }
                    buildList {
                        if (idx >= 0) {
                            neighborIndices(playlists.size, idx).forEach { nextIdx ->
                                val targetId = playlists[nextIdx].id
                                val req = shellFocus.detailFocus("playlist:$targetId")
                                add(
                                    MenuReturnCandidate(req) {
                                        val liveIdx = currentLibrary().playlists.indexOfFirst { it.id == targetId }
                                        if (liveIdx >= 0) shellFocus.libraryPlaylistListState.scrollToItem(liveIdx / cols)
                                    },
                                )
                            }
                        }
                        savedSheets.firstOrNull()?.let { sheet ->
                            val targetKey = sheet.key
                            val req = shellFocus.detailFocus("sheet:$targetKey")
                            add(
                                MenuReturnCandidate(req) {
                                    val liveLib = currentLibrary()
                                    val liveLocalRows = (liveLib.playlists.size + cols - 1) / cols
                                    val headerOffset = if (liveLib.playlists.isNotEmpty()) liveLocalRows + 1 else 1
                                    val liveIdx = liveLib.subjects.filter { it.kind == "sheet" }.indexOfFirst { it.key == targetKey }
                                    if (liveIdx >= 0) shellFocus.libraryPlaylistListState.scrollToItem(headerOffset + liveIdx / cols)
                                },
                            )
                        }
                    }
                }
                subject != null && selectedList == "playlists" && subject.kind == "sheet" -> {
                    val playlists = libraryState.playlists
                    val savedSheets = libraryState.subjects.filter { it.kind == "sheet" }
                    val idx = savedSheets.indexOfFirst { it.key == subject.key }
                    buildList {
                        if (idx >= 0) {
                            neighborIndices(savedSheets.size, idx).forEach { nextIdx ->
                                val targetKey = savedSheets[nextIdx].key
                                val req = shellFocus.detailFocus("sheet:$targetKey")
                                add(
                                    MenuReturnCandidate(req) {
                                        val liveLib = currentLibrary()
                                        val liveLocalRows = (liveLib.playlists.size + cols - 1) / cols
                                        val headerOffset = if (liveLib.playlists.isNotEmpty()) liveLocalRows + 1 else 1
                                        val liveIdx = liveLib.subjects.filter { it.kind == "sheet" }.indexOfFirst { it.key == targetKey }
                                        if (liveIdx >= 0) {
                                            shellFocus.libraryPlaylistListState.scrollToItem(headerOffset + liveIdx / cols)
                                        }
                                    },
                                )
                            }
                        }
                        playlists.lastOrNull()?.let { pl ->
                            val targetId = pl.id
                            val req = shellFocus.detailFocus("playlist:$targetId")
                            add(
                                MenuReturnCandidate(req) {
                                    val liveIdx = currentLibrary().playlists.indexOfFirst { it.id == targetId }
                                    if (liveIdx >= 0) shellFocus.libraryPlaylistListState.scrollToItem(liveIdx / cols)
                                },
                            )
                        }
                    }
                }
                subject != null && (selectedList == "artists" || selectedList == "albums") -> {
                    val kind = if (selectedList == "artists") "artist" else "album"
                    val subjects = libraryState.subjects.filter { it.kind == kind }
                    val idx = subjects.indexOfFirst { it.key == subject.key }
                    if (idx >= 0) {
                        neighborIndices(subjects.size, idx).map { nextIdx ->
                            val targetKey = subjects[nextIdx].key
                            val req = shellFocus.detailFocus("subject:$targetKey")
                            MenuReturnCandidate(req) {
                                val liveIdx = currentLibrary().subjects
                                    .filter { it.kind == kind }
                                    .indexOfFirst { it.key == targetKey }
                                if (liveIdx >= 0) shellFocus.librarySubjectListState.scrollToItem(liveIdx / cols)
                            }
                        }
                    } else emptyList()
                }
                else -> emptyList()
            }
        }
        "home" -> {
            val track = overlays.trackMenu
            val shelfId = track?.list
            if (track != null && shelfId in setOf("favorites", "recent")) {
                fun liveShelfSongs(lib: LibraryState) =
                    (if (shelfId == "favorites") lib.favorites else lib.recent)
                        .distinctBy(Song::key)
                        .take(20)
                val songs = liveShelfSongs(libraryState)
                val idx = songs.indexOfFirst { it.key == track.song.key }
                buildList {
                    if (idx >= 0) {
                        neighborIndices(songs.size, idx).forEach { nextIdx ->
                            val targetKey = songs[nextIdx].key
                            val req = shellFocus.detailFocus("home:$shelfId:$targetKey")
                            add(
                                MenuReturnCandidate(req) {
                                    val liveIdx = liveShelfSongs(currentLibrary())
                                        .indexOfFirst { it.key == targetKey }
                                    if (liveIdx >= 0) {
                                        shellFocus.homeRowStates["home-strip:$shelfId"]?.scrollToItem(liveIdx)
                                    }
                                },
                            )
                        }
                    }
                    add(MenuReturnCandidate(shellFocus.detailFocus("home:tab:$shelfId")))
                }
            } else emptyList()
        }
        "discover" -> {
            val subject = overlays.subjectMenu
            when (subject?.kind) {
                "album" -> {
                    val albums = libraryState.subjects.filter { it.kind == "album" }
                    val idx = albums.indexOfFirst { it.key == subject.key }
                    if (idx >= 0) {
                        neighborIndices(albums.size, idx).map { nextIdx ->
                            val targetKey = albums[nextIdx].key
                            val req = shellFocus.detailFocus("discover-album:$targetKey")
                            MenuReturnCandidate(req) {
                                val liveIdx = currentLibrary().subjects
                                    .filter { it.kind == "album" }
                                    .indexOfFirst { it.key == targetKey }
                                if (liveIdx >= 0) shellFocus.albumRow.scrollToItem(liveIdx)
                            }
                        }
                    } else emptyList()
                }
                "artist" -> {
                    fun liveMergedArtists(lib: LibraryState) = mergeDiscoverArtists(
                        savedArtists = lib.subjects.filter { it.kind == "artist" },
                        artistSeeds = Discovery.artists(lib, currentPlugins()),
                    ).entries
                    val merged = liveMergedArtists(libraryState)
                    val originKey = "discover-artist:${subject.key}"
                    val idx = merged.indexOfFirst { it.focusKey == originKey }
                    if (idx >= 0) {
                        neighborIndices(merged.size, idx).map { nextIdx ->
                            val targetFocusKey = merged[nextIdx].focusKey
                            val req = shellFocus.detailFocus(targetFocusKey)
                            MenuReturnCandidate(req) {
                                val liveIdx = liveMergedArtists(currentLibrary())
                                    .indexOfFirst { it.focusKey == targetFocusKey }
                                if (liveIdx >= 0) shellFocus.artistRow.scrollToItem(liveIdx)
                            }
                        }
                    } else emptyList()
                }
                else -> emptyList()
            }
        }
        else -> emptyList()
    }
}
