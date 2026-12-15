package tv.prism

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.prism.playback.SourceRecovery
import tv.prism.ui.CUSTOM_THEME_ID
import tv.prism.updates.AppUpdates

class AppPreferencesUnitTest {

    @Test
    fun appearanceAcceptsValidValuesAndRejectsLegacyAndMalformedEntries() {
        val raw = JSONObject()
            .put("theme", CUSTOM_THEME_ID)
            .put("gallery_style", "vinyl")
            .put("custom_theme_hue", 195)
            .put("custom_theme_unlocked", true)
            .put("mini_lyrics", true)
            .put("reduce_motion", false)
            .put("oled_pixel_shift", true)
            .put("player_idle_enabled", true)
            .put("player_idle_duration", 10)
            .put("player_idle_minutes", 0)
            .put("player_idle_action", "screen_off")
            .put("developer_mode", false)
            .put("hide_heading", true)
            .put("sub_lyrics", true)
            .put("lyric_font_level", "特大")
            // Legacy keys that must always be rejected
            .put("ui_scale", 1.2)
            .put("edge_padding", 24)
            .put("control_mode", "dpad")
            // Unknown and null entries
            .put("unknown_key", "value")
            .put("null_key", JSONObject.NULL)

        val sanitized = AppPreferences.sanitizeBackupPreferences("appearance", raw)

        assertEquals(CUSTOM_THEME_ID, sanitized["theme"])
        assertEquals("vinyl", sanitized["gallery_style"])
        assertEquals(195, sanitized["custom_theme_hue"])
        assertEquals(true, sanitized["custom_theme_unlocked"])
        assertEquals(true, sanitized["mini_lyrics"])
        assertEquals(false, sanitized["reduce_motion"])
        assertEquals(true, sanitized["oled_pixel_shift"])
        assertEquals(true, sanitized["player_idle_enabled"])
        assertEquals(10, sanitized["player_idle_duration"])
        assertEquals(0, sanitized["player_idle_minutes"])
        assertEquals("screen_off", sanitized["player_idle_action"])
        assertEquals(false, sanitized["developer_mode"])
        assertEquals(true, sanitized["hide_heading"])
        assertEquals(true, sanitized["sub_lyrics"])
        assertEquals("特大", sanitized["lyric_font_level"])

        assertFalse("ui_scale" in sanitized)
        assertFalse("edge_padding" in sanitized)
        assertFalse("control_mode" in sanitized)
        assertFalse("unknown_key" in sanitized)
        assertFalse("null_key" in sanitized)
    }

    @Test
    fun appearanceRejectsOutOfRangeAndWrongTypeValues() {
        val invalid = JSONObject()
            .put("theme", "neon")
            .put("gallery_style", "coverflow_3d")
            .put("custom_theme_hue", 360)
            .put("mini_lyrics", "true")
            .put("player_idle_duration", 0) // 0 is only valid for legacy player_idle_minutes
            .put("player_idle_minutes", 15)
            .put("player_idle_action", "sleep")
            .put("lyric_font_level", "超大")

        val sanitized = AppPreferences.sanitizeBackupPreferences("appearance", invalid)
        assertTrue(sanitized.isEmpty())

        val negativeHue = JSONObject().put("custom_theme_hue", -1)
        assertTrue(AppPreferences.sanitizeBackupPreferences("appearance", negativeHue).isEmpty())

        val floatHue = JSONObject().put("custom_theme_hue", 195.5)
        assertTrue(AppPreferences.sanitizeBackupPreferences("appearance", floatHue).isEmpty())

        val longBoundaryHue = JSONObject().put("custom_theme_hue", 359L)
        assertEquals(359, AppPreferences.sanitizeBackupPreferences("appearance", longBoundaryHue)["custom_theme_hue"])
    }

    @Test
    fun galleryStyleAndQuietLyricCaptionResolveCleanly() {
        assertEquals(tv.prism.ui.playback.GalleryStyle.Architect, tv.prism.ui.playback.galleryStyleOf("architect"))
        assertEquals(tv.prism.ui.playback.GalleryStyle.Vinyl, tv.prism.ui.playback.galleryStyleOf("vinyl"))
        assertEquals(tv.prism.ui.playback.GalleryStyle.Poster, tv.prism.ui.playback.galleryStyleOf("poster"))
        assertEquals(tv.prism.ui.playback.GalleryStyle.Architect, tv.prism.ui.playback.galleryStyleOf("unknown"))
        assertEquals(tv.prism.ui.playback.GalleryStyle.Architect, tv.prism.ui.playback.galleryStyleOf(null))

        val normalSong = tv.prism.library.Song("p1", JSONObject().put("id", "1").put("title", "晴天"), "音源")
        val plainEmpty = tv.prism.ui.playback.resolveQuietLyricCaption(normalSong, tv.prism.lyrics.LyricStatus.Empty("暂无歌词"))
        assertTrue(plainEmpty.isQuietBreathing)
        assertEquals("静听此刻", plainEmpty.displayText)
        assertEquals("暂无歌词", plainEmpty.accessibilityText)

        val instByStatus = tv.prism.ui.playback.resolveQuietLyricCaption(normalSong, tv.prism.lyrics.LyricStatus.Empty("纯音乐 · 暂无歌词"))
        assertTrue(instByStatus.isQuietBreathing)
        assertEquals("纯音乐 · 静听此刻", instByStatus.displayText)
        assertEquals("纯音乐 · 暂无歌词", instByStatus.accessibilityText)

        val instSong = tv.prism.library.Song("p1", JSONObject().put("id", "2").put("title", "Merry Christmas Mr. Lawrence (Instrumental)"), "音源")
        val instByTitle = tv.prism.ui.playback.resolveQuietLyricCaption(instSong, tv.prism.lyrics.LyricStatus.Empty())
        assertTrue(instByTitle.isQuietBreathing)
        assertEquals("纯音乐 · 静听此刻", instByTitle.displayText)

        val localEmpty = tv.prism.ui.playback.resolveQuietLyricCaption(normalSong, tv.prism.lyrics.LyricStatus.Empty("本地文件暂无歌词", local = true))
        assertFalse(localEmpty.isQuietBreathing)
        assertEquals("本地文件暂无歌词", localEmpty.displayText)

        val errorStatus = tv.prism.ui.playback.resolveQuietLyricCaption(normalSong, tv.prism.lyrics.LyricStatus.Error)
        assertFalse(errorStatus.isQuietBreathing)
        assertEquals(tv.prism.lyrics.LyricStatus.Error.message, errorStatus.displayText)
    }

    @Test
    fun playbackValidatesQualityModeAndBooleans() {
        val valid = JSONObject()
            .put("quality", "flac")
            .put(SourceRecovery.PREFERENCE, true)
            .put("auto_resume", false)
            .put("loudness_normalization", true)
            .put("loudness_target_lufs", -14)
            .put("party_mode", true)
            .put("mode", "shuffle")
            .put("extra", "ignored")

        val sanitized = AppPreferences.sanitizeBackupPreferences("playback", valid)
        assertEquals(
            mapOf(
                "quality" to "flac",
                SourceRecovery.PREFERENCE to true,
                "auto_resume" to false,
                "loudness_normalization" to true,
                "loudness_target_lufs" to -14,
                "party_mode" to true,
                "mode" to "shuffle",
            ),
            sanitized,
        )

        val invalid = JSONObject()
            .put("quality", "999k")
            .put(SourceRecovery.PREFERENCE, 1)
            .put("auto_resume", "false")
            .put("loudness_normalization", "true")
            .put("loudness_target_lufs", -12)
            .put("party_mode", "yes")
            .put("mode", "random_invalid")

        assertTrue(AppPreferences.sanitizeBackupPreferences("playback", invalid).isEmpty())
    }

    @Test
    fun searchRequiresValidJsonStringPayloads() {
        val valid = JSONObject()
            .put("history", """["周杰伦","晴天"]""")
            .put("recent_artists", """[{"name":"周杰伦"}]""")
            .put("latency", """{"qq":320}""")

        val sanitized = AppPreferences.sanitizeBackupPreferences("search", valid)
        assertEquals(3, sanitized.size)

        val historyObject = JSONObject().put("history", """{"items":[]}""")
        assertEquals("""{"items":[]}""", AppPreferences.sanitizeBackupPreferences("search", historyObject)["history"])

        val invalid = JSONObject()
            .put("history", "not-json")
            .put("recent_artists", """{"not":"array"}""")
            .put("latency", """["not","object"]""")
            .put("unknown", "{}")
        assertTrue(AppPreferences.sanitizeBackupPreferences("search", invalid).isEmpty())
    }

    @Test
    fun homeValidatesHiddenShelvesStringArrayAndPluginIds() {
        val valid = JSONObject()
            .put("hidden_shelves", JSONArray().put("charts").put("recent"))
            .put("radio_sources", JSONArray().put("netease").put("qq"))
            .put("recommendation_plugin", "plugin-rec")
            .put("chart_plugin", "plugin-chart")
            .put("other", "drop")

        val sanitized = AppPreferences.sanitizeBackupPreferences("home", valid)
        assertEquals(setOf("charts", "recent"), sanitized["hidden_shelves"])
        assertEquals(setOf("netease", "qq"), sanitized["radio_sources"])
        assertEquals("plugin-rec", sanitized["recommendation_plugin"])
        assertEquals("plugin-chart", sanitized["chart_plugin"])
        assertEquals(4, sanitized.size)

        val mixedArray = JSONObject()
            .put("hidden_shelves", JSONArray().put("charts").put(42))
            .put("radio_sources", JSONArray().put("netease").put(false))
            .put("recommendation_plugin", 123)
            .put("chart_plugin", false)
        assertTrue(AppPreferences.sanitizeBackupPreferences("home", mixedArray).isEmpty())
    }

    @Test
    fun lyricsAndLyricCalibrationValidateTypes() {
        val lyrics = JSONObject()
            .put("lrclib", true)
            .put("kugou", false)
            .put("netease", true)
            .put("plugin_search", true)
            .put("bad_bool", "true")
            .put("unknown", true)
        assertEquals(
            mapOf("lrclib" to true, "kugou" to false, "netease" to true, "plugin_search" to true),
            AppPreferences.sanitizeBackupPreferences("lyrics", lyrics),
        )
        val badPluginSearch = JSONObject().put("plugin_search", "yes")
        assertTrue(AppPreferences.sanitizeBackupPreferences("lyrics", badPluginSearch).isEmpty())

        val calibrationValid = JSONObject().put("entries", """[["song:1",500]]""")
        assertEquals(
            mapOf("entries" to """[["song:1",500]]"""),
            AppPreferences.sanitizeBackupPreferences("lyric_calibration", calibrationValid),
        )
        val calibrationInvalid = JSONObject().put("entries", """{"not":"array"}""")
        assertTrue(AppPreferences.sanitizeBackupPreferences("lyric_calibration", calibrationInvalid).isEmpty())
    }

    @Test
    fun pluginsWorkersEnforcesZeroToMaxWorkerLimitBoundary() {
        assertEquals(
            0,
            AppPreferences.sanitizeBackupPreferences("plugins", JSONObject().put("workers", 0))["workers"],
        )
        assertEquals(
            AppPreferences.MAX_WORKER_LIMIT,
            AppPreferences.sanitizeBackupPreferences(
                "plugins",
                JSONObject().put("workers", AppPreferences.MAX_WORKER_LIMIT),
            )["workers"],
        )
        assertEquals(
            2,
            AppPreferences.sanitizeBackupPreferences("plugins", JSONObject().put("workers", 2L))["workers"],
        )

        val outOfBounds = listOf(-1, AppPreferences.MAX_WORKER_LIMIT + 1, 2.5, "2", Long.MAX_VALUE)
        for (bad in outOfBounds) {
            val res = AppPreferences.sanitizeBackupPreferences("plugins", JSONObject().put("workers", bad))
            assertTrue("Expected $bad to be rejected", res.isEmpty())
        }
        assertTrue(
            AppPreferences.sanitizeBackupPreferences("plugins", JSONObject().put("other_key", 1)).isEmpty(),
        )

        assertEquals(
            mapOf(tv.prism.sources.AppPlugins.AUTO_UPDATE_PREF to true),
            AppPreferences.sanitizeBackupPreferences(
                "plugins",
                JSONObject().put(tv.prism.sources.AppPlugins.AUTO_UPDATE_PREF, true),
            ),
        )
        assertEquals(
            mapOf(tv.prism.sources.AppPlugins.AUTO_UPDATE_PREF to false),
            AppPreferences.sanitizeBackupPreferences(
                "plugins",
                JSONObject().put(tv.prism.sources.AppPlugins.AUTO_UPDATE_PREF, false),
            ),
        )
        assertTrue(
            AppPreferences.sanitizeBackupPreferences(
                "plugins",
                JSONObject().put(tv.prism.sources.AppPlugins.AUTO_UPDATE_PREF, "true"),
            ).isEmpty(),
        )
    }

    @Test
    fun coldStartGuardDefersBackgroundPluginSyncDuringLaunchWindow() {
        assertFalse(tv.prism.sources.AppPlugins.shouldDeferBackgroundSync(nowElapsedMs = 5_000L, processStartedAtMs = 0L))
        assertTrue(tv.prism.sources.AppPlugins.shouldDeferBackgroundSync(nowElapsedMs = 10_000L, processStartedAtMs = 1_000L))
        assertTrue(
            tv.prism.sources.AppPlugins.shouldDeferBackgroundSync(
                nowElapsedMs = 1_000L + tv.prism.sources.AppPlugins.COLD_START_GUARD_MS - 1L,
                processStartedAtMs = 1_000L,
            ),
        )
        assertFalse(
            tv.prism.sources.AppPlugins.shouldDeferBackgroundSync(
                nowElapsedMs = 1_000L + tv.prism.sources.AppPlugins.COLD_START_GUARD_MS,
                processStartedAtMs = 1_000L,
            ),
        )
    }

    @Test
    fun mvProgressAllowsOnlyPrefMvQualityAndStripsRandomProgressKeys() {
        val maxLen = "a".repeat(32)
        val raw = JSONObject()
            .put("pref_mv_quality", maxLen)
            .put("mv:qq:1001", 42_000L)
            .put("mv:netease:2002", 95_500L)
            .put("resume_position", 1234)

        val sanitized = AppPreferences.sanitizeBackupPreferences("mv_progress", raw)
        assertEquals(mapOf("pref_mv_quality" to maxLen), sanitized)

        // Blank, >32 chars, or non-string pref_mv_quality must be rejected.
        assertTrue(
            AppPreferences.sanitizeBackupPreferences("mv_progress", JSONObject().put("pref_mv_quality", "   ")).isEmpty(),
        )
        assertTrue(
            AppPreferences.sanitizeBackupPreferences("mv_progress", JSONObject().put("pref_mv_quality", "a".repeat(33))).isEmpty(),
        )
        assertTrue(
            AppPreferences.sanitizeBackupPreferences("mv_progress", JSONObject().put("pref_mv_quality", 1080)).isEmpty(),
        )
    }

    @Test
    fun updatesAllowsOnlyBooleanRemindUpdates() {
        val validTrue = JSONObject()
            .put(AppUpdates.REMIND_PREFERENCE, true)
            .put("skip", "v1.0.0")
        assertEquals(
            mapOf(AppUpdates.REMIND_PREFERENCE to true),
            AppPreferences.sanitizeBackupPreferences("updates", validTrue),
        )

        val validFalse = JSONObject().put(AppUpdates.REMIND_PREFERENCE, false)
        assertEquals(
            mapOf(AppUpdates.REMIND_PREFERENCE to false),
            AppPreferences.sanitizeBackupPreferences("updates", validFalse),
        )

        val invalid = JSONObject().put(AppUpdates.REMIND_PREFERENCE, "true")
        assertTrue(AppPreferences.sanitizeBackupPreferences("updates", invalid).isEmpty())
    }

    @Test
    fun sourcePlatformsAndPinnedSourcesValidateDynamicKeysAndValues() {
        val platforms = JSONObject()
            .put("plugin-qq", "qqmusic")
            .put("plugin-ne", "netease")
            .put("plugin-other", "other") // MusicPlatform.OTHER excluded
            .put("plugin-bad", "unknown_platform")
            .put("   ", "qqmusic")
            .put("plugin-num", 1)

        assertEquals(
            mapOf("plugin-qq" to "qqmusic", "plugin-ne" to "netease"),
            AppPreferences.sanitizeBackupPreferences("source_platforms", platforms),
        )

        val pinned = JSONObject()
            .put("qq:song1", """{"pluginId":"ne","id":"2"}""")
            .put("qq:bad_arr", """[1,2,3]""")
            .put("qq:bad_text", "not-json")
            .put("", """{"pluginId":"ne"}""")
            .put("qq:non_str", 42)

        assertEquals(
            mapOf("qq:song1" to """{"pluginId":"ne","id":"2"}"""),
            AppPreferences.sanitizeBackupPreferences("pinned_sources", pinned),
        )
    }

    @Test
    fun unknownPreferenceFileReturnsEmptyMap() {
        val raw = JSONObject().put("anything", "value").put("theme", "gold")
        assertTrue(AppPreferences.sanitizeBackupPreferences("unknown_prefs_file", raw).isEmpty())
    }
}
