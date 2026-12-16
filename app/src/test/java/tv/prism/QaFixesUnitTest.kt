package tv.prism

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.prism.library.Song
import tv.prism.playback.ActiveQueue
import tv.prism.playback.PlayingSource
import tv.prism.playback.effectivePlaybackArtwork
import tv.prism.playback.fallbackPlaybackArtwork
import tv.prism.playback.playbackArtworkCandidates
import tv.prism.ui.discovery.sanitizePublishDate
import tv.prism.ui.home.HomeSparseEntry
import tv.prism.ui.home.buildSparseExploreEntries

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
}
