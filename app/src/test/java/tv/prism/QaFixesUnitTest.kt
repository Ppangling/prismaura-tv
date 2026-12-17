package tv.prism

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.prism.catalog.Discovery
import tv.prism.catalog.availableSearchTypes
import tv.prism.library.MusicPlaylist
import tv.prism.library.Song
import tv.prism.playback.ActiveQueue
import tv.prism.playback.PlayingSource
import tv.prism.playback.effectivePlaybackArtwork
import tv.prism.playback.fallbackPlaybackArtwork
import tv.prism.playback.playbackArtworkCandidates
import tv.prism.sources.Plugin
import tv.prism.ui.discovery.sanitizePublishDate
import tv.prism.ui.home.HOME_PLAYLISTS
import tv.prism.ui.home.HomeShelf
import tv.prism.ui.home.HomeSparseEntry
import tv.prism.ui.home.buildSparseExploreEntries
import tv.prism.ui.playback.computeLyricScrollDelta
import tv.prism.ui.search.searchPluginCapabilitiesLabel

class QaFixesUnitTest {

    @Test
    fun sanitizePublishDateRejectsPlaceholderAndZeroDates() {
        assertEquals("", sanitizePublishDate(null))
        assertEquals("", sanitizePublishDate(""))
        assertEquals("", sanitizePublishDate("   "))
        assertEquals("", sanitizePublishDate("0000-00-00"))
        assertEquals("", sanitizePublishDate("0000-00-00 00:00:00"))
        assertEquals("", sanitizePublishDate("0000/00/00"))
        assertEquals("", sanitizePublishDate("0"))
        assertEquals("", sanitizePublishDate("null"))
        assertEquals("", sanitizePublishDate("undefined"))
        assertEquals("", sanitizePublishDate("--"))
        assertEquals("", sanitizePublishDate("1800-01-01"))

        assertEquals("2007-07-13", sanitizePublishDate("2007-07-13"))
        assertEquals("2024", sanitizePublishDate(" 2024 "))
        assertEquals("2004.08.03", sanitizePublishDate("2004.08.03"))
    }

    @Test
    fun buildSparseExploreEntriesOnlyShowsCloudAccountWhenActiveSourcesSupportCloud() {
        val withoutCloud = buildSparseExploreEntries(
            song = null,
            shelves = emptyList(),
            hasActiveSources = true,
            hasCloudAccountSources = false,
            canOpenArtist = false,
            radioActive = false,
            radioLoading = false,
            radioStatus = "",
        )
        assertFalse(withoutCloud.any { it is HomeSparseEntry.CloudAccountEntry })
        assertTrue(withoutCloud.any { it is HomeSparseEntry.ImportPlaylistEntry })
        assertTrue(withoutCloud.any { it is HomeSparseEntry.DiscoverEntry })

        val withCloud = buildSparseExploreEntries(
            song = null,
            shelves = emptyList(),
            hasActiveSources = true,
            hasCloudAccountSources = true,
            canOpenArtist = false,
            radioActive = false,
            radioLoading = false,
            radioStatus = "",
        )
        assertTrue(withCloud.any { it is HomeSparseEntry.CloudAccountEntry })
        assertTrue(withCloud.any { it is HomeSparseEntry.ImportPlaylistEntry })

        val withoutDiscoverOrImport = buildSparseExploreEntries(
            song = null,
            shelves = emptyList(),
            hasActiveSources = true,
            hasCloudAccountSources = false,
            hasDiscoverSources = false,
            hasImportSources = false,
            canOpenArtist = false,
            radioActive = false,
            radioLoading = false,
            radioStatus = "",
        )
        assertFalse(withoutDiscoverOrImport.any { it is HomeSparseEntry.DiscoverEntry })
        assertFalse(withoutDiscoverOrImport.any { it is HomeSparseEntry.ImportPlaylistEntry })

        // When Hero already displays Discover on an empty queue, sparse strip must not duplicate DiscoverEntry.
        val heroAlreadyDiscover = buildSparseExploreEntries(
            song = null,
            shelves = emptyList(),
            hasActiveSources = true,
            hasCloudAccountSources = false,
            hasDiscoverSources = true,
            hasImportSources = false,
            heroShowsDiscover = true,
            canOpenArtist = false,
            radioActive = false,
            radioLoading = false,
            radioStatus = "",
        )
        assertFalse(heroAlreadyDiscover.any { it is HomeSparseEntry.DiscoverEntry })

        // Exactly two playlists in sparse mode must BOTH appear instead of disappearing.
        val twoPlaylists = listOf(
            MusicPlaylist(id = "pl-1", name = "歌单甲", songs = emptyList()),
            MusicPlaylist(id = "pl-2", name = "歌单乙", songs = emptyList()),
        )
        val withTwoPlaylists = buildSparseExploreEntries(
            song = null,
            shelves = listOf(HomeShelf(id = HOME_PLAYLISTS, title = "歌单", playlists = twoPlaylists)),
            hasActiveSources = true,
            hasCloudAccountSources = false,
            hasDiscoverSources = true,
            hasImportSources = false,
            heroShowsDiscover = true,
            canOpenArtist = false,
            radioActive = false,
            radioLoading = false,
            radioStatus = "",
        )
        val playlistIds = withTwoPlaylists.filterIsInstance<HomeSparseEntry.PlaylistEntry>().map { it.playlist.id }
        assertEquals(listOf("pl-1", "pl-2"), playlistIds)
    }

    @Test
    fun sheetOnlySearchPluginYieldsSheetAsPrimaryAvailableSearchType() {
        val sheetOnlyPlugin = Plugin(
            id = "p-sheet-only",
            url = "https://example.com/sheet.js",
            source = "",
            metadata = JSONObject()
                .put("platform", "仅歌单源")
                .put("search", true)
                .put("supportedSearchType", org.json.JSONArray().put("sheet")),
            variables = JSONObject(),
        )
        val types = availableSearchTypes(listOf(sheetOnlyPlugin))
        assertEquals(listOf("sheet" to "歌单"), types)
        assertEquals("sheet", types.first().first)
    }

    @Test
    fun selectMatchingSubjectCandidateRejectsWrongArtistSameNameAlbum() {
        val normalize: (String) -> String = { it.trim().lowercase() }
        val titleOf: (JSONObject) -> String = { it.optString("title") }
        val otherArtistAlbum = JSONObject().put("id", "a1").put("title", "同名专辑").put("artist", "歌手乙")
        val targetArtistAlbum = JSONObject().put("id", "a2").put("title", "同名专辑").put("artist", "歌手甲")
        val collabAlbum = JSONObject().put("id", "a3").put("title", "同名专辑").put("artist", "歌手甲 / 合唱嘉宾")

        // When only another artist's album exists with the same name, must return null (fall back to search).
        assertNull(
            Discovery.selectMatchingSubjectCandidate(
                kind = "album",
                wantedName = "同名专辑",
                songArtist = "歌手甲",
                candidates = listOf(otherArtistAlbum),
                titleOf = titleOf,
                normalize = normalize,
            ),
        )

        // When both exist, picks the one matching songArtist.
        assertEquals(
            "a2",
            Discovery.selectMatchingSubjectCandidate(
                kind = "album",
                wantedName = "同名专辑",
                songArtist = "歌手甲",
                candidates = listOf(otherArtistAlbum, targetArtistAlbum),
                titleOf = titleOf,
                normalize = normalize,
            )?.optString("id"),
        )

        // Supports collaborations via artist overlap.
        assertEquals(
            "a3",
            Discovery.selectMatchingSubjectCandidate(
                kind = "album",
                wantedName = "同名专辑",
                songArtist = "歌手甲",
                candidates = listOf(otherArtistAlbum, collabAlbum),
                titleOf = titleOf,
                normalize = normalize,
            )?.optString("id"),
        )

        // Ambiguous candidates with blank songArtist return null instead of guessing firstOrNull.
        assertNull(
            Discovery.selectMatchingSubjectCandidate(
                kind = "album",
                wantedName = "同名专辑",
                songArtist = "",
                candidates = listOf(otherArtistAlbum, targetArtistAlbum),
                titleOf = titleOf,
                normalize = normalize,
            ),
        )
    }

    @Test
    fun pluginWithoutSearchCapabilityReportsUnsupportedForAllSearchTypes() {
        val noSearchPlugin = Plugin(
            id = "p-no-search",
            url = "https://example.com/no-search.js",
            source = "",
            metadata = JSONObject().put("platform", "无搜索源").put("search", false),
            variables = JSONObject(),
        )
        assertFalse(noSearchPlugin.supportsSearchType("music"))
        assertFalse(noSearchPlugin.supportsSearchType("artist"))
        assertFalse(noSearchPlugin.supportsSearchType("album"))
        assertFalse(noSearchPlugin.supportsSearchType("sheet"))
        assertEquals("不支持搜索", searchPluginCapabilitiesLabel(noSearchPlugin))

        val searchPlugin = Plugin(
            id = "p-search",
            url = "https://example.com/search.js",
            source = "",
            metadata = JSONObject().put("platform", "有搜索源").put("search", true),
            variables = JSONObject(),
        )
        assertTrue(searchPlugin.supportsSearchType("music"))
        assertTrue(searchPlugin.supportsSearchType("artist"))
        assertTrue(searchPlugin.supportsSearchType("album"))
        assertTrue(searchPlugin.supportsSearchType("sheet"))
        assertEquals("歌曲、歌手、专辑、歌单", searchPluginCapabilitiesLabel(searchPlugin))
    }

    @Test
    fun computeLyricScrollDeltaCentersNormalLinesAndTopAlignsTallLines() {
        // Normal 80px line in 400px viewport -> centers at y = 200 (itemOffset = 0 -> itemCenter = 40 -> delta = -160)
        assertEquals(
            -160f,
            computeLyricScrollDelta(
                itemOffset = 0,
                itemSize = 80,
                viewportStart = 0,
                viewportEnd = 400,
                topMarginPx = 24f,
                activeWordYCenterPx = null,
            ),
            0.01f,
        )

        // Tall 700px line in 400px viewport without word-sync -> enters from top with 24px margin (not stuck in middle)
        assertEquals(
            -24f,
            computeLyricScrollDelta(
                itemOffset = 0,
                itemSize = 700,
                viewportStart = 0,
                viewportEnd = 400,
                topMarginPx = 24f,
                activeWordYCenterPx = null,
            ),
            0.01f,
        )

        // Tall 700px line with word-sync at y = 300 -> tracks word to 42% anchor (168px) -> delta = 132px
        assertEquals(
            132f,
            computeLyricScrollDelta(
                itemOffset = 0,
                itemSize = 700,
                viewportStart = 0,
                viewportEnd = 400,
                topMarginPx = 24f,
                activeWordYCenterPx = 300f,
            ),
            0.01f,
        )

        // Tall 700px line with word-sync near end (y = 500) -> clamped to item bottom + safeMargin (delta = 324px)
        assertEquals(
            324f,
            computeLyricScrollDelta(
                itemOffset = 0,
                itemSize = 700,
                viewportStart = 0,
                viewportEnd = 400,
                topMarginPx = 24f,
                activeWordYCenterPx = 500f,
            ),
            0.01f,
        )
    }

    @Test
    fun browseSnapshotReloadFlagsAndArtistSubViewRoundTrip() {
        val item = JSONObject().put("id", "artist-1").put("name", "周杰伦")
        val loadingSongs = BrowseSnapshot(
            title = "周杰伦", kind = "artist", item = item, pluginId = "p1",
            songs = emptyList(), page = 1, more = false, status = "正在加载…",
            albums = listOf(JSONObject().put("id", "alb-1")), info = null,
            songsLoading = true, albumsLoading = false, artistSubView = "albums",
        )
        assertTrue(shouldReloadBrowseSongs(loadingSongs))
        assertFalse(shouldReloadBrowseAlbums(loadingSongs))
        assertEquals("albums", loadingSongs.artistSubView)

        val statusFallback = loadingSongs.copy(songsLoading = false, status = "正在加载…")
        assertTrue(shouldReloadBrowseSongs(statusFallback))

        val loadingAlbumsOnly = loadingSongs.copy(
            songsLoading = false, albumsLoading = true, status = "", artistSubView = null,
        )
        assertFalse(shouldReloadBrowseSongs(loadingAlbumsOnly))
        assertTrue(shouldReloadBrowseAlbums(loadingAlbumsOnly))
        assertNull(loadingAlbumsOnly.artistSubView)

        val albumKindNotArtist = loadingAlbumsOnly.copy(kind = "album")
        assertFalse(shouldReloadBrowseAlbums(albumKindNotArtist))
    }

    @Test
    fun playbackArtworkHelpersResolvePrimaryAndSwitchedSourceFallback() {
        fun song(pluginId: String, id: String, artwork: String): Song = Song(
            pluginId = pluginId,
            data = JSONObject().put("id", id).put("title", "Song $id").put("artwork", artwork),
        )

        val emptyPrimary = song("p1", "1", "   ")
        val altWithArt = song("p2", "1-alt", "  https://cdn.example.com/alt.jpg  ")
        assertEquals(listOf("https://cdn.example.com/alt.jpg"), playbackArtworkCandidates(emptyPrimary, altWithArt))
        assertEquals("https://cdn.example.com/alt.jpg", effectivePlaybackArtwork(emptyPrimary, altWithArt))
        assertEquals("", fallbackPlaybackArtwork(emptyPrimary, altWithArt))

        val primaryWithArt = song("p1", "2", "https://cdn.example.com/primary.jpg")
        val differentAlt = song("p2", "2-alt", "https://cdn.example.com/fallback.jpg")
        assertEquals(
            listOf("https://cdn.example.com/primary.jpg", "https://cdn.example.com/fallback.jpg"),
            playbackArtworkCandidates(primaryWithArt, differentAlt),
        )
        assertEquals("https://cdn.example.com/primary.jpg", effectivePlaybackArtwork(primaryWithArt, differentAlt))
        assertEquals("https://cdn.example.com/fallback.jpg", fallbackPlaybackArtwork(primaryWithArt, differentAlt))

        val identicalAlt = song("p2", "2-same", "  https://cdn.example.com/primary.jpg ")
        assertEquals(listOf("https://cdn.example.com/primary.jpg"), playbackArtworkCandidates(primaryWithArt, identicalAlt))
        assertEquals("https://cdn.example.com/primary.jpg", effectivePlaybackArtwork(primaryWithArt, identicalAlt))
        assertEquals("", fallbackPlaybackArtwork(primaryWithArt, identicalAlt))

        val emptyAlt = song("p2", "3-alt", "")
        assertEquals(emptyList<String>(), playbackArtworkCandidates(emptyPrimary, emptyAlt))
        assertEquals("", effectivePlaybackArtwork(emptyPrimary, emptyAlt))
        assertEquals("", fallbackPlaybackArtwork(emptyPrimary, emptyAlt))
        assertEquals(emptyList<String>(), playbackArtworkCandidates(null))
        assertEquals("", effectivePlaybackArtwork(null))
        assertEquals("", fallbackPlaybackArtwork(null))

        val previousSource = ActiveQueue.source
        try {
            ActiveQueue.source = PlayingSource(originalKey = emptyPrimary.key, song = altWithArt)
            assertEquals(listOf("https://cdn.example.com/alt.jpg"), playbackArtworkCandidates(emptyPrimary))
            assertEquals("https://cdn.example.com/alt.jpg", effectivePlaybackArtwork(emptyPrimary))
            assertEquals("", fallbackPlaybackArtwork(emptyPrimary))

            ActiveQueue.source = PlayingSource(originalKey = primaryWithArt.key, song = differentAlt)
            assertEquals(
                listOf("https://cdn.example.com/primary.jpg", "https://cdn.example.com/fallback.jpg"),
                playbackArtworkCandidates(primaryWithArt),
            )
            assertEquals("https://cdn.example.com/primary.jpg", effectivePlaybackArtwork(primaryWithArt))
            assertEquals("https://cdn.example.com/fallback.jpg", fallbackPlaybackArtwork(primaryWithArt))

            // Non-matching ActiveQueue.source must not leak onto another song
            assertEquals(emptyList<String>(), playbackArtworkCandidates(emptyPrimary))
            assertEquals("", effectivePlaybackArtwork(emptyPrimary))
            assertEquals("", fallbackPlaybackArtwork(emptyPrimary))
        } finally {
            ActiveQueue.source = previousSource
        }
    }

    @Test
    fun artistMetadataCacheReusesExactPluginAndIdOnlyWithPriority() {
        val cache = tv.prism.catalog.ArtistMetadataCache()
        val validDesc: (String) -> Boolean = { tv.prism.ui.discovery.sanitizeSubjectDescription(it).isNotEmpty() }

        // Session search cache for (p1, a1) and same-name artist on another plugin (p2, a1)
        cache.remember(
            "p1",
            JSONObject()
                .put("id", "a1")
                .put("name", "周杰伦")
                .put("avatar", "https://cdn.example/session-p1.jpg")
                .put("description", "会话搜索简介"),
            isValidDescription = validDesc,
        )
        cache.remember(
            "p2",
            JSONObject()
                .put("id", "a1")
                .put("name", "周杰伦")
                .put("avatar", "https://cdn.example/other-plugin.jpg")
                .put("description", "跨源简介不应复用"),
            isValidDescription = validDesc,
        )

        val savedP1 = tv.prism.library.SavedSubject(
            pluginId = "p1",
            kind = "artist",
            data = JSONObject()
                .put("id", "a1")
                .put("name", "周杰伦")
                .put("avatar", "https://cdn.example/saved-p1.jpg")
                .put("description", "暂无简介"),
        )
        val recentP1 = tv.prism.library.SavedSubject(
            pluginId = "p1",
            kind = "artist",
            data = JSONObject()
                .put("id", "a1")
                .put("name", "周杰伦")
                .put("avatar", "https://cdn.example/recent-p1.jpg")
                .put("description", "最近浏览简介"),
        )

        // Priority: saved favorite avatar wins; invalid placeholder description in saved falls through to recent
        val bareP1 = JSONObject().put("id", "a1").put("name", "周杰伦")
        val enriched = cache.enrich("p1", bareP1, listOf(savedP1), listOf(recentP1), isValidDescription = validDesc)
        assertEquals("https://cdn.example/saved-p1.jpg", enriched.optString("avatar"))
        assertEquals("https://cdn.example/saved-p1.jpg", enriched.optString("artwork"))
        assertEquals("最近浏览简介", enriched.optString("description"))

        // Without saved/recent, session search result is reused for same (pluginId, artistId)
        val fromSession = cache.enrich("p1", bareP1, emptyList(), emptyList(), isValidDescription = validDesc)
        assertEquals("https://cdn.example/session-p1.jpg", fromSession.optString("avatar"))
        assertEquals("会话搜索简介", fromSession.optString("description"))

        // Never cross-plugin reuse (p3 has no entry for a1)
        val crossPlugin = cache.enrich("p3", bareP1, listOf(savedP1), listOf(recentP1), isValidDescription = validDesc)
        assertEquals("", crossPlugin.optString("avatar"))
        assertEquals("", crossPlugin.optString("description"))

        // Never match by artist name when id is blank or differs
        val noId = JSONObject().put("name", "周杰伦")
        val sameNameDiffId = JSONObject().put("id", "a2").put("name", "周杰伦")
        assertEquals("", cache.enrich("p1", noId, listOf(savedP1), listOf(recentP1), validDesc).optString("description"))
        assertEquals("", cache.enrich("p1", sameNameDiffId, listOf(savedP1), listOf(recentP1), validDesc).optString("description"))

        // Existing valid fields on incoming item are never overwritten
        val alreadyRich = JSONObject()
            .put("id", "a1")
            .put("name", "周杰伦")
            .put("avatar", "https://cdn.example/direct.jpg")
            .put("description", "自带简介")
        val preserved = cache.enrich("p1", alreadyRich, listOf(savedP1), listOf(recentP1), validDesc)
        assertEquals("https://cdn.example/direct.jpg", preserved.optString("avatar"))
        assertEquals("自带简介", preserved.optString("description"))

        // Song-shaped payloads must never pollute the cache
        cache.remember(
            "p1",
            JSONObject()
                .put("id", "song-as-artist")
                .put("album", "叶惠美")
                .put("duration", 240)
                .put("artwork", "https://cdn.example/song-cover.jpg")
                .put("description", "歌曲描述"),
            isValidDescription = validDesc,
        )
        val songTarget = JSONObject().put("id", "song-as-artist").put("name", "歌手")
        assertEquals("", cache.enrich("p1", songTarget, emptyList(), emptyList(), validDesc).optString("description"))
    }
}
