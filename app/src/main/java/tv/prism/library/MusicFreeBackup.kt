package tv.prism.library

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale
import tv.prism.sources.Plugin

/**
 * Non-destructive importer for official MusicFree (Android & Desktop, v0.x legacy / v1 / v2 1.0+) backup JSON.
 *
 * Parses v1 top-level `musicSheets`/`playlists` and v2 `format = "musicfree-backup"` envelopes
 * (`sections.musicSheets` + `sections.starredPlaylists`), matches each item's `platform` against
 * currently installed PrismAura plugins, preserves the full original JSON object in [Song.data] /
 * [SavedSubject.data] so matched plugins can play or browse directly, and merges everything into
 * [MusicLibrary] without overwriting existing favorites, playlists, subjects, plugins, or preferences.
 */
data class MusicFreeImportResult(
    val favoritesAdded: Int,
    val playlistsCreated: Int,
    val playlistsMerged: Int,
    val playlistsImported: Int,
    val songsImported: Int,
    val duplicatesSkipped: Int,
    val unmatchedSongs: Int,
    val unmatchedPlatforms: List<String>,
    val starredAdded: Int = 0,
) {
    fun summaryMessage(): String {
        if (songsImported == 0 && playlistsCreated == 0 && starredAdded == 0) {
            return "导入完成：备份中的歌曲与收藏歌单均已在曲库中，无需重复添加"
        }
        val parts = mutableListOf<String>()
        if (favoritesAdded > 0) parts += "新增收藏 $favoritesAdded 首"
        when {
            playlistsCreated > 0 && playlistsMerged > 0 ->
                parts += "新建歌单 $playlistsCreated 个、合并歌单 $playlistsMerged 个"
            playlistsCreated > 0 ->
                parts += "导入歌单 $playlistsCreated 个"
            playlistsMerged > 0 ->
                parts += "合并歌单 $playlistsMerged 个"
        }
        if (starredAdded > 0) parts += "新增收藏歌单 $starredAdded 个"
        if (playlistsImported > 0 || (favoritesAdded == 0 && starredAdded == 0)) {
            parts += "共新增 $songsImported 首歌曲"
        }
        val unmatchedNote = if (unmatchedSongs > 0) {
            val shown = unmatchedPlatforms.take(4).joinToString("、") +
                if (unmatchedPlatforms.size > 4) " 等" else ""
            if (shown.isNotBlank()) "（其中 $unmatchedSongs 首来自未安装音源：$shown，播放时可换源）"
            else "（其中 $unmatchedSongs 首来自未安装音源，播放时可换源）"
        } else ""
        return "已导入 MusicFree 备份：${parts.joinToString("，")}$unmatchedNote"
    }

    fun toJson(): JSONObject = JSONObject()
        .put("ok", true)
        .put("message", summaryMessage())
        .put("favoritesAdded", favoritesAdded)
        .put("playlistsCreated", playlistsCreated)
        .put("playlistsMerged", playlistsMerged)
        .put("playlistsImported", playlistsImported)
        .put("starredAdded", starredAdded)
        .put("songsImported", songsImported)
        .put("duplicatesSkipped", duplicatesSkipped)
        .put("unmatchedSongs", unmatchedSongs)
        .put("unmatchedPlatforms", JSONArray(unmatchedPlatforms))
}

internal data class ParsedMusicFreeSong(
    val song: Song,
    val matched: Boolean,
    val platformTag: String,
    val fallbackIdentity: String,
)

internal data class ParsedMusicFreeSheet(
    val name: String,
    val songs: List<ParsedMusicFreeSong>,
)

internal data class ParsedMusicFreeStarredSheet(
    val subject: SavedSubject,
    val matched: Boolean,
    val platformTag: String,
)

internal data class ParsedMusicFreeBackup(
    val favorites: List<ParsedMusicFreeSong>,
    val playlists: List<ParsedMusicFreeSheet>,
    val starredPlaylists: List<ParsedMusicFreeStarredSheet> = emptyList(),
)

object MusicFreeBackup {
    const val MAX_BACKUP_BYTES = 4 * 1024 * 1024
    const val MAX_SHEETS = 500
    const val MAX_SONGS_PER_SHEET = 10_000
    const val MAX_TOTAL_SONGS = 30_000
    private const val MAX_PLAYLIST_NAME_CODE_POINTS = 60

    suspend fun importInto(
        library: MusicLibrary,
        installedPlugins: List<Plugin>,
        rawJson: String,
    ): MusicFreeImportResult {
        val parsed = parse(rawJson, installedPlugins)
        return library.mergeMusicFree(parsed)
    }

    internal fun parse(rawJson: String, installedPlugins: List<Plugin>): ParsedMusicFreeBackup {
        val stripped = rawJson.removePrefix("\uFEFF")
        require(stripped.isNotBlank()) { "备份内容为空" }
        require(stripped.toByteArray(Charsets.UTF_8).size <= MAX_BACKUP_BYTES) { "备份文件超过 4 MB" }

        val trimmed = stripped.trim()
        require(trimmed.startsWith("{")) { "备份文件不是有效的 JSON 对象" }
        val root = try {
            JSONObject(trimmed)
        } catch (_: JSONException) {
            throw IllegalArgumentException("备份文件不是有效的 JSON 格式")
        }

        if (isPrismAuraNativeBackup(root)) {
            throw IllegalArgumentException("这是 PrismAura 原生备份，请使用「恢复备份」")
        }

        val isV2Envelope = cleanString(root, "format").equals("musicfree-backup", ignoreCase = true)
        val sections = if (isV2Envelope) {
            val version = (root.opt("version") as? Number)?.toDouble()
            require(version != null && version >= 2.0 && version % 1.0 == 0.0) {
                "不支持的 MusicFree 备份版本"
            }
            root.optJSONObject("sections")
                ?: throw IllegalArgumentException("未找到可识别的 MusicFree v2 备份内容（缺少 sections）")
        } else {
            null
        }

        val sheetContainer = sections ?: root
        val rawSheets = extractSheetObjects(sheetContainer)
        val rawStarred = sheetContainer.optJSONArray("starredPlaylists")
        require(rawSheets != null || rawStarred != null) {
            if (isV2Envelope) {
                "未找到可识别的 MusicFree 歌单或收藏数据（当前仅支持导入歌单与收藏）"
            } else {
                "未找到可识别的 MusicFree 歌单数据（缺少 musicSheets、sections 或 playlists）"
            }
        }
        val sheetList = rawSheets.orEmpty()
        require(sheetList.size <= MAX_SHEETS) { "歌单数量超过上限（最多 $MAX_SHEETS 个）" }
        if (rawStarred != null) {
            require(rawStarred.length() <= MAX_SHEETS) { "收藏歌单数量超过上限（最多 $MAX_SHEETS 个）" }
        }

        val orderedPlugins = installedPlugins.sortedBy { if (it.enabled) 0 else 1 }
        val favorites = mutableListOf<ParsedMusicFreeSong>()
        val customSheets = mutableListOf<ParsedMusicFreeSheet>()
        var totalSongs = 0

        for ((sheetIndex, sheetObj) in sheetList.withIndex()) {
            val id = cleanString(sheetObj, "id")
            val title = cleanString(sheetObj, "title").ifBlank { cleanString(sheetObj, "name") }
            val musicList = sheetObj.optJSONArray("musicList") ?: continue
            require(musicList.length() <= MAX_SONGS_PER_SHEET) {
                "单个歌单歌曲数量超过上限（最多 $MAX_SONGS_PER_SHEET 首）"
            }

            val parsedSongs = mutableListOf<ParsedMusicFreeSong>()
            for (i in 0 until musicList.length()) {
                val item = musicList.optJSONObject(i) ?: continue
                val parsed = parseSongItem(item, orderedPlugins) ?: continue
                totalSongs++
                require(totalSongs <= MAX_TOTAL_SONGS) {
                    "备份歌曲总数超过上限（最多 $MAX_TOTAL_SONGS 首）"
                }
                parsedSongs += parsed
            }
            if (parsedSongs.isEmpty()) continue

            if (isFavoriteSheet(id, title)) {
                favorites += parsedSongs
            } else {
                val fallbackSheetName = "MusicFree 歌单 ${sheetIndex + 1}"
                val cleanName = truncateCodePoints(
                    title.ifBlank { fallbackSheetName },
                    MAX_PLAYLIST_NAME_CODE_POINTS,
                ).trim().ifBlank { fallbackSheetName }
                customSheets += ParsedMusicFreeSheet(cleanName, parsedSongs)
            }
        }

        val starredSheets = mutableListOf<ParsedMusicFreeStarredSheet>()
        if (rawStarred != null) {
            for (i in 0 until rawStarred.length()) {
                val item = rawStarred.optJSONObject(i) ?: continue
                parseStarredSheet(item, orderedPlugins)?.let(starredSheets::add)
            }
        }

        require(totalSongs > 0 || starredSheets.isNotEmpty()) { "备份中没有可导入的歌曲或收藏歌单" }
        return ParsedMusicFreeBackup(favorites, customSheets, starredSheets)
    }

    internal fun isPrismAuraNativeBackup(root: JSONObject): Boolean {
        if (cleanString(root, "format").equals("musicfree-backup", ignoreCase = true) &&
            root.optJSONObject("sections") != null
        ) {
            return false
        }
        if (cleanString(root, "app").equals("PrismAura", ignoreCase = true)) return true
        if (root.has("schemaVersion")) return true
        val hasLibraryObj = root.optJSONObject("library") != null
        val hasPluginsObj = root.optJSONObject("plugins") != null
        val hasPreferencesObj = root.optJSONObject("preferences") != null
        if (hasLibraryObj && (hasPluginsObj || hasPreferencesObj || root.has("format"))) return true
        if (hasPluginsObj && (root.optJSONArray("playlists") != null || root.optJSONArray("favorites") != null)) {
            return true
        }
        val musicSheets = root.optJSONArray("musicSheets")
        val playlists = root.optJSONArray("playlists")
        if (musicSheets == null && playlists != null) {
            var hasMusicList = false
            var hasPrismSongs = false
            for (i in 0 until playlists.length()) {
                val entry = playlists.optJSONObject(i) ?: continue
                if (entry.optJSONArray("musicList") != null) hasMusicList = true
                if (entry.optJSONArray("songs") != null) hasPrismSongs = true
            }
            if (hasPrismSongs && !hasMusicList) return true
            if (root.has("plugins") && !hasMusicList) return true
        }
        return false
    }

    private fun extractSheetObjects(root: JSONObject): List<JSONObject>? {
        val sheetsArr = root.optJSONArray("musicSheets")
        val playlistsArr = root.optJSONArray("playlists")
        if (sheetsArr == null && playlistsArr == null) return null

        val result = mutableListOf<JSONObject>()
        val seenIds = mutableSetOf<String>()
        fun collect(array: JSONArray?) {
            if (array == null) return
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = cleanString(obj, "id")
                // Avoid double-importing if a hybrid export writes the exact same sheet id into both keys.
                if (id.isNotEmpty() && !seenIds.add(id)) continue
                result += obj
            }
        }
        collect(sheetsArr)
        collect(playlistsArr)
        return result
    }

    private fun isFavoriteSheet(id: String, title: String): Boolean {
        val normId = id.trim().lowercase(Locale.ROOT)
        if (normId == "favorite") return true
        if (normId == "default" && title.trim() == "我喜欢") return true
        return false
    }

    private fun parseSongItem(item: JSONObject, orderedPlugins: List<Plugin>): ParsedMusicFreeSong? {
        val data = JSONObject(item.toString())
        val title = cleanString(data, "title").ifBlank { cleanString(data, "name") }
        val id = cleanString(data, "id")
        if (title.isBlank() && id.isBlank()) return null
        if (id.isNotBlank() && data.opt("id") !is String) {
            data.put("id", id)
        }
        for (field in listOf("title", "artist", "album", "artwork")) {
            if (field != "artist" && data.has(field) && data.opt(field) !is String) {
                data.remove(field)
            }
        }
        if (cleanString(data, "title").isBlank() && title.isNotBlank()) {
            data.put("title", title)
        }

        normalizeArtist(data)
        normalizeDuration(data)

        val rawPlatform = cleanString(data, "platform").ifBlank { cleanString(data, "source") }
        val matched = matchPlugin(rawPlatform, orderedPlugins)
        val song = if (matched != null) {
            Song(
                pluginId = matched.id,
                data = data,
                sourceName = matched.name.ifBlank { matched.displayName },
            )
        } else {
            Song(
                pluginId = unmatchedPluginId(rawPlatform),
                data = data,
                sourceName = rawPlatform.ifBlank { "MusicFree" },
            )
        }
        return ParsedMusicFreeSong(
            song = song,
            matched = matched != null,
            platformTag = rawPlatform.ifBlank { "未知音源" },
            fallbackIdentity = songDedupIdentity(song),
        )
    }

    private fun parseStarredSheet(item: JSONObject, orderedPlugins: List<Plugin>): ParsedMusicFreeStarredSheet? {
        val data = JSONObject(item.toString())
        val rawPlatform = cleanString(data, "platform").ifBlank { cleanString(data, "source") }
        val id = cleanString(data, "id")
        if (rawPlatform.isBlank() || id.isBlank()) return null
        if (rawPlatform.equals("local", ignoreCase = true) || rawPlatform == "本地" || rawPlatform == "本地音乐") {
            return null
        }
        if (data.opt("id") !is String) data.put("id", id)
        val title = cleanString(data, "title").ifBlank { cleanString(data, "name") }
        if (title.isNotBlank() && cleanString(data, "title").isBlank()) data.put("title", title)
        val artwork = cleanString(data, "artwork").ifBlank { cleanString(data, "coverImg") }
        if (artwork.isNotBlank()) data.put("artwork", artwork)
        data.remove("coverImg")
        if (!data.has("createdAt") && data.opt("createAt") is Number) {
            data.put("createdAt", data.opt("createAt"))
        }
        for (field in listOf("title", "artwork", "description")) {
            if (data.has(field) && data.opt(field) !is String) data.remove(field)
        }
        normalizeArtist(data)
        // Strip heavy/malformed embedded song arrays so SavedSubject storage remains lightweight.
        if (data.has("musicList")) {
            data.remove("musicList")
        }

        val matched = matchPlugin(rawPlatform, orderedPlugins)
        val subject = if (matched != null) {
            SavedSubject(
                pluginId = matched.id,
                kind = "sheet",
                data = data,
                sourceName = matched.name.ifBlank { matched.displayName },
            )
        } else {
            SavedSubject(
                pluginId = unmatchedPluginId(rawPlatform),
                kind = "sheet",
                data = data,
                sourceName = rawPlatform,
            )
        }
        return ParsedMusicFreeStarredSheet(
            subject = subject,
            matched = matched != null,
            platformTag = rawPlatform,
        )
    }

    private fun matchPlugin(rawPlatform: String, orderedPlugins: List<Plugin>): Plugin? {
        if (rawPlatform.isBlank()) return null
        orderedPlugins.firstOrNull { plugin ->
            plugin.name.trim().equals(rawPlatform, ignoreCase = true)
        }?.let { return it }
        orderedPlugins.firstOrNull { plugin ->
            plugin.displayName.trim().equals(rawPlatform, ignoreCase = true) ||
                cleanString(plugin.metadata, "name").equals(rawPlatform, ignoreCase = true)
        }?.let { return it }
        return null
    }

    internal fun unmatchedPluginId(rawPlatform: String): String {
        val clean = rawPlatform.trim().lowercase(Locale.ROOT)
        if (clean.isEmpty()) return "musicfree:unknown"
        val slug = clean.replace(Regex("[^a-z0-9\\u4e00-\\u9fa5_-]+"), "_").trim('_').take(32)
        return if (slug.isNotEmpty() && slug == clean) {
            "musicfree:$slug"
        } else {
            "musicfree:${slug.ifEmpty { "platform" }}_${shortHash(clean)}"
        }
    }

    internal fun songDedupIdentity(song: Song): String {
        val id = cleanString(song.data, "id")
        if (id.isNotBlank()) return song.key
        val title = song.title.trim().lowercase(Locale.ROOT)
        val artist = song.artist.trim().lowercase(Locale.ROOT)
        val album = song.album.trim().lowercase(Locale.ROOT)
        return "${song.pluginId}#noid:${shortHash("$title|$artist|$album")}"
    }

    private fun normalizeArtist(data: JSONObject) {
        val raw = data.opt("artist")
        if (raw is JSONArray) {
            val names = (0 until raw.length()).mapNotNull { idx ->
                when (val entry = raw.opt(idx)) {
                    is String -> entry.trim().takeIf { it.isNotBlank() }
                    is JSONObject -> cleanString(entry, "name").ifBlank { cleanString(entry, "title") }
                        .takeIf { it.isNotBlank() }
                    else -> null
                }
            }
            if (names.isNotEmpty()) data.put("artist", names.joinToString(" / "))
            else data.remove("artist")
        } else if (cleanString(data, "artist").isBlank()) {
            val singer = cleanString(data, "singer")
            if (singer.isNotBlank()) data.put("artist", singer)
        }
    }

    private fun normalizeDuration(data: JSONObject) {
        if (!data.has("duration") || data.isNull("duration")) return
        val parsedSeconds = when (val raw = data.opt("duration")) {
            is Number -> raw.toDouble()
            is String -> parseDurationString(raw)
            else -> null
        }
        if (parsedSeconds == null || !parsedSeconds.isFinite() || parsedSeconds <= 0.0) {
            data.remove("duration")
            return
        }
        val seconds = if (parsedSeconds > 36_000.0) parsedSeconds / 1000.0 else parsedSeconds
        if (!seconds.isFinite() || seconds <= 0.0) {
            data.remove("duration")
            return
        }
        if (seconds % 1.0 == 0.0 && seconds <= Long.MAX_VALUE.toDouble()) {
            data.put("duration", seconds.toLong())
        } else {
            data.put("duration", seconds)
        }
    }

    private fun parseDurationString(raw: String): Double? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        trimmed.toDoubleOrNull()?.let { return it }
        val parts = trimmed.split(':')
        if (parts.size == 2 || parts.size == 3) {
            val numbers = parts.map { it.trim().toDoubleOrNull() ?: return null }
            return if (numbers.size == 2) numbers[0] * 60.0 + numbers[1]
            else numbers[0] * 3600.0 + numbers[1] * 60.0 + numbers[2]
        }
        return null
    }

    private fun cleanString(obj: JSONObject, key: String): String {
        if (!obj.has(key) || obj.isNull(key)) return ""
        return when (val value = obj.opt(key)) {
            is String -> value.trim()
            is Number, is Boolean -> value.toString().trim()
            else -> ""
        }
    }

    private fun shortHash(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .take(6)
            .joinToString("") { "%02x".format(it) }

    private fun truncateCodePoints(text: String, maxCodePoints: Int): String {
        if (text.codePointCount(0, text.length) <= maxCodePoints) return text
        return text.substring(0, text.offsetByCodePoints(0, maxCodePoints))
    }
}
