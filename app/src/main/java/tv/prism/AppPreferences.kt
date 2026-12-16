package tv.prism

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import tv.prism.lyrics.LyricSourcePrefs
import tv.prism.playback.ALLOWED_LOUDNESS_TARGET_LUFS
import tv.prism.playback.DEFAULT_LOUDNESS_TARGET_LUFS
import tv.prism.playback.PlaybackMode
import tv.prism.playback.SourceRecovery
import tv.prism.sources.AppPlugins
import tv.prism.sources.MusicPlatform
import tv.prism.ui.CUSTOM_THEME_ID
import tv.prism.ui.DEFAULT_CUSTOM_THEME_HUE
import tv.prism.ui.normalizeThemeHue
import tv.prism.ui.playback.lyricFontLevels
import tv.prism.updates.AppUpdates

/** Typed snapshot of all user preferences loaded safely without throwing [ClassCastException]. */
internal data class AppPreferencesSnapshot(
    val quality: String,
    val autoSourceFallback: Boolean,
    val autoResume: Boolean,
    val loudnessNormalization: Boolean = false,
    val loudnessTargetLufs: Int = DEFAULT_LOUDNESS_TARGET_LUFS,
    val playMode: PlaybackMode,
    val partyMode: Boolean,
    val customThemeHue: Int,
    val customThemeUnlocked: Boolean,
    val theme: String,
    val galleryStyle: String,
    val showMiniLyrics: Boolean,
    val reduceMotion: Boolean,
    val oledPixelShift: Boolean,
    val playerIdleEnabled: Boolean,
    val playerIdleMinutes: Int,
    val playerIdleAction: String,
    val developerMode: Boolean,
    val lyricFontLevel: String,
    val hideHeading: Boolean,
    val subLyrics: Boolean,
    val lyricPluginSearch: Boolean = false,
    val lyricLrclib: Boolean,
    val lyricKugou: Boolean,
    val lyricNetease: Boolean,
    val pluginWorkerLimit: Int,
    val autoUpdateSubscriptions: Boolean = false,
    val homeShelfHidden: Set<String>,
    val recommendationPluginId: String,
    val chartPluginId: String,
    val radioSourceIds: Set<String> = emptySet(),
)

/**
 * Central schema, safe SharedPreferences readers, and backup sanitization for app preferences.
 *
 * Uses [SharedPreferences.getAll] with safe type checks instead of typed `getString`/`getBoolean`/`getInt`
 * calls so malformed values on disk or in untrusted backup files never crash startup with
 * [ClassCastException].
 */
internal object AppPreferences {
    val BASE_THEMES = setOf("gold", "porcelain", "mono")
    val ALLOWED_THEMES = BASE_THEMES + CUSTOM_THEME_ID
    val ALLOWED_GALLERY_STYLES = setOf("architect", "vinyl", "poster")
    val ALLOWED_QUALITIES = setOf(
        "low", "standard", "high", "super", "flac", "flac24bit", "hires",
        "dolby", "atmos", "atmos_plus", "master", "64k", "128k", "192k", "320k", "mgg",
    )
    val ALLOWED_IDLE_MINUTES = setOf(3, 5, 10)
    val ALLOWED_IDLE_MINUTES_WITH_OFF = setOf(0, 3, 5, 10)
    val ALLOWED_IDLE_ACTIONS = setOf("gallery", "immersion", "screen_off")
    val ALLOWED_LYRIC_FONT_LEVELS = lyricFontLevels.toSet()
    const val MAX_WORKER_LIMIT = 4
    private val LEGACY_DISPLAY_KEYS = setOf("ui_scale", "edge_padding", "control_mode")
    private val VALID_PLATFORM_IDS = MusicPlatform.entries
        .filterNot { it in setOf(MusicPlatform.LOCAL, MusicPlatform.CUSTOM, MusicPlatform.OTHER) }
        .map { it.id }
        .toSet()

    fun safeBoolean(prefs: SharedPreferences, key: String, default: Boolean): Boolean =
        (prefs.all[key] as? Boolean) ?: default

    fun safeString(prefs: SharedPreferences, key: String, default: String): String =
        (prefs.all[key] as? String) ?: default

    fun safeInt(prefs: SharedPreferences, key: String, default: Int): Int =
        when (val raw = prefs.all[key]) {
            is Int -> raw
            is Long -> if (raw in Int.MIN_VALUE..Int.MAX_VALUE) raw.toInt() else default
            else -> default
        }

    fun safeStringSet(prefs: SharedPreferences, key: String): Set<String> =
        (prefs.all[key] as? Set<*>)?.filterIsInstance<String>()?.toSet() ?: emptySet()

    fun loadSplashTheme(context: Context): Pair<String, Int> {
        val appearance = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
        val savedTheme = safeString(appearance, "theme", "gold")
        val rawHue = safeInt(appearance, "custom_theme_hue", DEFAULT_CUSTOM_THEME_HUE)
        val customThemeHue = normalizeThemeHue(if (rawHue in 0..359) rawHue else DEFAULT_CUSTOM_THEME_HUE)
        val theme = if (savedTheme in ALLOWED_THEMES) savedTheme else "gold"
        return theme to customThemeHue
    }

    fun purgeLegacyDisplayPreferences(context: Context) {
        val appearance = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
        if (LEGACY_DISPLAY_KEYS.any(appearance::contains)) {
            appearance.edit().apply {
                LEGACY_DISPLAY_KEYS.forEach(::remove)
            }.apply()
        }
    }

    fun readPlaybackMode(context: Context, persistNormalized: Boolean = true): PlaybackMode {
        val prefs = context.getSharedPreferences("playback", Context.MODE_PRIVATE)
        val stored = prefs.all["mode"] as? String
        val mode = PlaybackMode.fromId(stored) ?: PlaybackMode.SEQUENTIAL
        if (persistNormalized && stored != mode.id) {
            prefs.edit().putString("mode", mode.id).apply()
        }
        return mode
    }

    fun load(context: Context, persistPlaybackMode: Boolean = true): AppPreferencesSnapshot {
        val playback = context.getSharedPreferences("playback", Context.MODE_PRIVATE)
        val appearance = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
        val lyrics = context.getSharedPreferences(LyricSourcePrefs.PREFS, Context.MODE_PRIVATE)
        val plugins = context.getSharedPreferences("plugins", Context.MODE_PRIVATE)
        val home = context.getSharedPreferences("home", Context.MODE_PRIVATE)

        val quality = safeString(playback, "quality", "standard").let {
            if (it in ALLOWED_QUALITIES) it else "standard"
        }
        val autoSourceFallback = safeBoolean(playback, SourceRecovery.PREFERENCE, false)
        val autoResume = safeBoolean(playback, "auto_resume", false)
        val loudnessNormalization = safeBoolean(playback, "loudness_normalization", false)
        val loudnessTargetLufs = safeInt(playback, "loudness_target_lufs", DEFAULT_LOUDNESS_TARGET_LUFS).let {
            if (it in ALLOWED_LOUDNESS_TARGET_LUFS) it else DEFAULT_LOUDNESS_TARGET_LUFS
        }
        val playMode = readPlaybackMode(context, persistNormalized = persistPlaybackMode)
        val partyMode = safeBoolean(playback, "party_mode", false)

        val savedTheme = safeString(appearance, "theme", "gold")
        val rawHue = safeInt(appearance, "custom_theme_hue", DEFAULT_CUSTOM_THEME_HUE)
        val customThemeHue = normalizeThemeHue(if (rawHue in 0..359) rawHue else DEFAULT_CUSTOM_THEME_HUE)
        val customThemeUnlocked = safeBoolean(appearance, "custom_theme_unlocked", false) ||
            savedTheme == CUSTOM_THEME_ID
        val theme = if (savedTheme in ALLOWED_THEMES) savedTheme else "gold"
        val galleryStyle = safeString(appearance, "gallery_style", "architect").let {
            if (it in ALLOWED_GALLERY_STYLES) it else "architect"
        }

        val legacyIdleMinutes = safeInt(appearance, "player_idle_minutes", 0)
        val playerIdleMinutes = safeInt(appearance, "player_idle_duration", legacyIdleMinutes).let {
            if (it in ALLOWED_IDLE_MINUTES) it else 5
        }
        val rawIdleEnabled = appearance.all["player_idle_enabled"] as? Boolean
        val playerIdleEnabled = rawIdleEnabled ?: (legacyIdleMinutes in ALLOWED_IDLE_MINUTES)
        val playerIdleAction = safeString(appearance, "player_idle_action", "gallery").let {
            if (it in ALLOWED_IDLE_ACTIONS) it else "gallery"
        }

        val lyricFontLevel = safeString(appearance, "lyric_font_level", "标准").let {
            if (it in ALLOWED_LYRIC_FONT_LEVELS) it else "标准"
        }
        val workerLimit = safeInt(plugins, "workers", 0).let {
            if (it in 0..MAX_WORKER_LIMIT) it else 0
        }

        return AppPreferencesSnapshot(
            quality = quality,
            autoSourceFallback = autoSourceFallback,
            autoResume = autoResume,
            loudnessNormalization = loudnessNormalization,
            loudnessTargetLufs = loudnessTargetLufs,
            playMode = playMode,
            partyMode = partyMode,
            customThemeHue = customThemeHue,
            customThemeUnlocked = customThemeUnlocked,
            theme = theme,
            galleryStyle = galleryStyle,
            showMiniLyrics = safeBoolean(appearance, "mini_lyrics", false),
            reduceMotion = safeBoolean(appearance, "reduce_motion", false),
            oledPixelShift = safeBoolean(appearance, "oled_pixel_shift", true),
            playerIdleEnabled = playerIdleEnabled,
            playerIdleMinutes = playerIdleMinutes,
            playerIdleAction = playerIdleAction,
            developerMode = safeBoolean(appearance, "developer_mode", false),
            lyricFontLevel = lyricFontLevel,
            hideHeading = safeBoolean(appearance, "hide_heading", true),
            subLyrics = safeBoolean(appearance, "sub_lyrics", true),
            lyricPluginSearch = safeBoolean(lyrics, "plugin_search", false),
            lyricLrclib = safeBoolean(lyrics, "lrclib", false),
            lyricKugou = safeBoolean(lyrics, "kugou", false),
            lyricNetease = safeBoolean(lyrics, "netease", false),
            pluginWorkerLimit = workerLimit,
            autoUpdateSubscriptions = safeBoolean(plugins, AppPlugins.AUTO_UPDATE_PREF, false),
            // Preserve explicit shelf selections, including an empty set (show everything).
            homeShelfHidden = if (home.contains("hidden_shelves")) safeStringSet(home, "hidden_shelves") else setOf("recent"),
            recommendationPluginId = safeString(home, "recommendation_plugin", ""),
            chartPluginId = safeString(home, "chart_plugin", ""),
            radioSourceIds = safeStringSet(home, "radio_sources"),
        )
    }

    /**
     * Validates and sanitizes a backup preference file map against expected types and value ranges.
     * Any key that is unknown (except dynamic-key maps like `source_platforms` / `pinned_sources`),
     * wrong-typed, or out of range is skipped rather than written into SharedPreferences.
     */
    fun sanitizeBackupPreferences(fileName: String, values: JSONObject): Map<String, Any> {
        val sanitized = linkedMapOf<String, Any>()
        values.keys().forEach { key ->
            val raw = values.opt(key) ?: return@forEach
            if (raw === JSONObject.NULL) return@forEach
            val validated = validateEntry(fileName, key, raw) ?: return@forEach
            sanitized[key] = validated
        }
        return sanitized
    }

    private fun validateEntry(fileName: String, key: String, raw: Any): Any? = when (fileName) {
        "appearance" -> when (key) {
            in LEGACY_DISPLAY_KEYS -> null
            "theme" -> (raw as? String)?.takeIf { it in ALLOWED_THEMES }
            "gallery_style" -> (raw as? String)?.takeIf { it in ALLOWED_GALLERY_STYLES }
            "custom_theme_hue" -> exactInt(raw)?.takeIf { it in 0..359 }
            "custom_theme_unlocked", "mini_lyrics", "reduce_motion", "oled_pixel_shift",
            "player_idle_enabled", "developer_mode", "hide_heading", "sub_lyrics" -> raw as? Boolean
            "player_idle_duration" -> exactInt(raw)?.takeIf { it in ALLOWED_IDLE_MINUTES }
            "player_idle_minutes" -> exactInt(raw)?.takeIf { it in ALLOWED_IDLE_MINUTES_WITH_OFF }
            "player_idle_action" -> (raw as? String)?.takeIf { it in ALLOWED_IDLE_ACTIONS }
            "lyric_font_level" -> (raw as? String)?.takeIf { it in ALLOWED_LYRIC_FONT_LEVELS }
            else -> null
        }
        "playback" -> when (key) {
            "quality" -> (raw as? String)?.takeIf { it in ALLOWED_QUALITIES }
            SourceRecovery.PREFERENCE, "auto_resume", "party_mode", "loudness_normalization" -> raw as? Boolean
            "loudness_target_lufs" -> exactInt(raw)?.takeIf { it in ALLOWED_LOUDNESS_TARGET_LUFS }
            "mode" -> (raw as? String)?.takeIf { PlaybackMode.fromId(it) != null }
            else -> null
        }
        "search" -> when (key) {
            "history" -> (raw as? String)?.takeIf { isJsonObject(it) || isJsonArray(it) }
            "recent_artists" -> (raw as? String)?.takeIf(::isJsonArray)
            "latency" -> (raw as? String)?.takeIf(::isJsonObject)
            else -> null
        }
        "home" -> when (key) {
            "hidden_shelves", "radio_sources" -> stringSetFromJsonArray(raw)
            "recommendation_plugin", "chart_plugin" -> raw as? String
            else -> null
        }
        "source_platforms" -> {
            if (key.isBlank()) null
            else (raw as? String)?.takeIf { it in VALID_PLATFORM_IDS }
        }
        "lyric_calibration" -> when (key) {
            "entries" -> (raw as? String)?.takeIf(::isJsonArray)
            else -> null
        }
        "lyrics" -> when (key) {
            "lrclib", "kugou", "netease", "plugin_search" -> raw as? Boolean
            else -> null
        }
        "pinned_sources" -> {
            if (key.isBlank()) null
            else (raw as? String)?.takeIf(::isJsonObject)
        }
        "plugins" -> when (key) {
            "workers" -> exactInt(raw)?.takeIf { it in 0..MAX_WORKER_LIMIT }
            AppPlugins.AUTO_UPDATE_PREF -> raw as? Boolean
            else -> null
        }
        "mv_progress" -> when (key) {
            "pref_mv_quality" -> (raw as? String)?.takeIf { it.isNotBlank() && it.length <= 32 }
            "pref_mv_volume_db" -> exactInt(raw)?.takeIf { it in tv.prism.ui.playback.mvVolumeDbOptions }
            "pref_fill_screen" -> raw as? Boolean
            else -> null
        }
        "updates" -> when (key) {
            AppUpdates.REMIND_PREFERENCE -> raw as? Boolean
            else -> null
        }
        else -> null
    }

    private fun exactInt(raw: Any): Int? = when (raw) {
        is Int -> raw
        is Long -> if (raw in Int.MIN_VALUE..Int.MAX_VALUE) raw.toInt() else null
        else -> null
    }

    private fun stringSetFromJsonArray(raw: Any): Set<String>? {
        val arr = raw as? JSONArray ?: return null
        val out = LinkedHashSet<String>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.opt(i) as? String ?: return null
            out += item
        }
        return out
    }

    private fun isJsonObject(text: String): Boolean = runCatching { JSONObject(text) }.isSuccess
    private fun isJsonArray(text: String): Boolean = runCatching { JSONArray(text) }.isSuccess
}
