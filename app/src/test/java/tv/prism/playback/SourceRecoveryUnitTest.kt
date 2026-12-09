package tv.prism.playback

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.prism.library.Song
import tv.prism.sources.Plugin

class SourceRecoveryUnitTest {

    private fun song(
        pluginId: String = "qq",
        id: String = "1",
        title: String = "晴天",
        artist: String = "周杰伦",
        album: String = "叶惠美",
        duration: Double = 269.0,
    ): Song = Song(
        pluginId = pluginId,
        data = JSONObject()
            .put("id", id)
            .put("title", title)
            .put("artist", artist)
            .put("album", album)
            .put("duration", duration),
    )

    private fun plugin(id: String): Plugin = Plugin(
        id = id,
        url = "https://example.com/$id.js",
        source = "",
        metadata = JSONObject().put("platform", id),
        variables = JSONObject(),
    )

    @Test
    fun sameRecordingMatchesExactStudioVersionWithNormalizedText() {
        val original = song(
            pluginId = "qq",
            title = "Love Story (Taylor's Version)",
            artist = "Taylor Swift",
            duration = 236.0,
        )
        val exactAlt = song(
            pluginId = "netease",
            title = "love story taylors version",
            artist = "TAYLOR SWIFT",
            duration = 237.5,
        )
        assertTrue(sameRecordingIdentity(original, exactAlt))
        assertTrue(sameRecording(original, exactAlt))
    }

    @Test
    fun sameRecordingRejectsPlaceholderIdentityDurationMismatchAndVariantMismatch() {
        val placeholderTitle = song(title = "未知歌曲", artist = "周杰伦")
        assertFalse(sameRecordingIdentity(placeholderTitle, placeholderTitle))

        val placeholderArtist = song(title = "晴天", artist = "Various Artists")
        assertFalse(sameRecordingIdentity(placeholderArtist, placeholderArtist))

        val studio = song(pluginId = "qq", title = "晴天", artist = "周杰伦", album = "叶惠美", duration = 269.0)

        // Duration off by > 3s fails strict cross-source matching.
        val wrongDuration = song(pluginId = "netease", title = "晴天", artist = "周杰伦", album = "叶惠美", duration = 274.0)
        assertFalse(sameRecording(studio, wrongDuration))

        // Variant mismatches (Live / Instrumental / Cover / Remix / Acoustic / Demo) must fail.
        val liveVariant = song(pluginId = "netease", title = "晴天 (Live)", artist = "周杰伦", album = "演唱会", duration = 269.0)
        val instrumentalVariant = song(pluginId = "netease", title = "晴天 (伴奏)", artist = "周杰伦", album = "叶惠美", duration = 269.0)
        val coverVariant = song(pluginId = "netease", title = "晴天 (翻唱)", artist = "周杰伦", album = "叶惠美", duration = 269.0)
        val remixVariant = song(pluginId = "netease", title = "晴天 (DJ Remix)", artist = "周杰伦", album = "叶惠美", duration = 269.0)
        assertFalse(sameRecording(studio, liveVariant))
        assertFalse(sameRecording(studio, instrumentalVariant))
        assertFalse(sameRecording(studio, coverVariant))
        assertFalse(sameRecording(studio, remixVariant))

        // Two Live recordings match only when their album identity also matches and is non-blank.
        val liveA = song(pluginId = "qq", title = "晴天 (Live)", artist = "周杰伦", album = "摩天伦演唱会", duration = 280.0)
        val liveSameAlbum = song(pluginId = "netease", title = "晴天 (Live)", artist = "周杰伦", album = "摩天伦演唱会", duration = 281.0)
        val liveDiffAlbum = song(pluginId = "netease", title = "晴天 (Live)", artist = "周杰伦", album = "地表最强演唱会", duration = 280.0)
        val liveBlankAlbum = song(pluginId = "netease", title = "晴天 (Live)", artist = "周杰伦", album = "", duration = 280.0)
        assertTrue(sameRecording(liveA, liveSameAlbum))
        assertFalse(sameRecording(liveA, liveDiffAlbum))
        assertFalse(sameRecording(liveA, liveBlankAlbum))
    }

    @Test
    fun durationToleranceAndPreviewClipDetectionDifferentiateSameSourceVsCrossSource() {
        val original = song(pluginId = "qq", duration = 240.0)
        val sameSource = song(pluginId = "qq", id = "1", duration = 240.0)
        val crossSource = song(pluginId = "netease", id = "2", duration = 240.0)

        // VIP preview clips (30s / 60s for a 240s track) are rejected even on original source.
        assertTrue(likelyPreviewClip(original, 30.0))
        assertTrue(likelyPreviewClip(original, 60.0))
        assertFalse(likelyPreviewClip(original, 120.0))
        assertFalse(recoveryDurationAccepted(original, sameSource, 30.0))

        // Minor metadata drift (250s vs 240s) passes on same source, rejected on cross source.
        assertTrue(recoveryDurationAccepted(original, sameSource, 250.0))
        assertFalse(recoveryDurationAccepted(original, crossSource, 250.0))
        assertTrue(recoveryDurationAccepted(original, crossSource, 242.5))

        // Short tracks (< 90s) are not falsely flagged as preview clips; 2% cap applies (100s -> ±2s).
        val shortTrack = song(pluginId = "qq", duration = 80.0)
        assertFalse(likelyPreviewClip(shortTrack, 35.0))
        assertTrue(recordingDurationMatches(song(duration = 100.0), 102.0))
        assertFalse(recordingDurationMatches(song(duration = 100.0), 102.5))
    }

    @Test
    fun rankAlternatePluginsOrdersByHealthTierPreservesTier1OrderAndDemotesPrimary() {
        val p1 = plugin("p1-configured-first")
        val p2 = plugin("p2-fast-healthy")
        val p3 = plugin("p3-pinned-healthy")
        val p4 = plugin("p4-untested")
        val p5 = plugin("p5-slow")
        val p6 = plugin("p6-demoted-even-if-pinned")

        val ranked = rankAlternatePlugins(
            candidates = listOf(p6, p5, p4, p1, p2, p3),
            pinnedCounts = mapOf(p3.id to 5, p6.id to 20),
            searchLatencies = mapOf(
                p1.id to 1_500L, // Tier 1 (configured before p2, must stay ahead of faster p2)
                p2.id to 200L,   // Tier 1
                p3.id to 900L,   // Tier 0 (pinned + healthy)
                p5.id to 4_500L, // Tier 3 (slow)
                p6.id to 100L,   // Demoted -> always last
            ),
            demotedPluginId = p6.id,
        )

        assertEquals(
            listOf(p3.id, p1.id, p2.id, p4.id, p5.id, p6.id),
            ranked.map { it.id },
        )
    }

    @Test
    fun qualityAttemptsAndRecoveryQualitiesFollowDowngradeLadder() {
        val options = listOf("low", "standard", "high", "super")

        assertEquals(listOf("high", "standard", "low"), qualityAttempts(options, "high"))
        // Preferring "low" still appends "standard" baseline so standard-only sources remain playable.
        assertEquals(listOf("low", "standard"), qualityAttempts(options, "low"))
        // Recovery appends remaining tiers after the downward ladder without duplicates.
        assertEquals(listOf("high", "standard", "low", "super"), recoveryQualities(options, "high"))
    }

    @Test
    fun resolveMediaSourceCacheTtlFollowsMusicFreeMaxAgeContract() {
        assertEquals(
            MediaCacheTtl.Finite(DEFAULT_MEDIA_SOURCE_MAX_AGE_SECONDS * 1_000L),
            resolveMediaSourceCacheTtl(JSONObject()),
        )
        assertEquals(
            MediaCacheTtl.Finite(120_000L),
            resolveMediaSourceCacheTtl(JSONObject().put("maxAge", 120)),
        )
        assertEquals(
            MediaCacheTtl.NoStore,
            resolveMediaSourceCacheTtl(JSONObject().put("maxAge", 0)),
        )
        assertEquals(
            MediaCacheTtl.Permanent,
            resolveMediaSourceCacheTtl(JSONObject().put("maxAge", -1)),
        )
    }
}
