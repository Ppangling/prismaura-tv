package tv.prism.library

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import android.content.SharedPreferences
import java.io.FileNotFoundException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import tv.prism.AppPreferences
import tv.prism.sources.MusicPlatform
import tv.prism.sources.PlaylistCovers
import tv.prism.sources.Plugins
import tv.prism.sources.SourcePlatforms
import tv.prism.sources.isCredentialKey
import tv.prism.updates.AppUpdates

private fun itemIdentity(data: JSONObject, fallback: String): String =
    data.optString("id").takeUnless { data.isNull("id") || it.isBlank() } ?: fallback

private fun formatItemKey(baseKey: String, legacyDisambiguator: String): String =
    if (legacyDisambiguator.isBlank()) baseKey else "$baseKey#legacy:$legacyDisambiguator"

private fun canonicalJson(value: Any?): String = when (value) {
    null, JSONObject.NULL -> "null"
    is JSONObject -> {
        val keys = value.keys().asSequence().toList().sorted()
        keys.joinToString(",", "{", "}") { k -> "${JSONObject.quote(k)}:${canonicalJson(value.opt(k))}" }
    }
    is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { i -> canonicalJson(value.opt(i)) }
    is String -> JSONObject.quote(value)
    else -> value.toString()
}

private fun shortSha256(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        .take(6).joinToString("") { "%02x".format(it) }

private fun legacyPrimaryDisambiguator(entry: JSONObject, data: JSONObject): String {
    entry.optString("legacyKey").takeIf { it.isNotBlank() }?.let { return it }
    val keys = entry.optJSONArray("primaryKey") ?: return ""
    val names = (0 until keys.length()).mapNotNull { keys.opt(it) as? String }.filter { it.isNotBlank() }.distinct()
    if (names.isEmpty()) return ""
    val preferred = names.filterNot { it == "id" }.ifEmpty { names }
    return preferred.mapNotNull { field ->
        if (data.isNull(field)) null
        else data.optString(field).takeIf { it.isNotBlank() }?.let { "$field=$it" }
    }.joinToString("&")
}

data class Song(
    val pluginId: String,
    val data: JSONObject,
    val sourceName: String = "",
    internal val legacyDisambiguator: String = "",
) {
    val title get() = data.optString("title").ifBlank { "未知歌曲" }
    val artist get() = data.optString("artist").ifBlank { "未知歌手" }
    /* MusicFree's field is artwork, but a few plugins only fill coverImg. */
    val artwork get() = data.optString("artwork").ifBlank { data.optString("coverImg") }
    /* Prism MV contract: mvId marks a track, getMvSource resolves it. Some sources in the wild
       emit the same id as mv, so that alias is accepted too. Numeric ids count; "0" means none. */
    val mvId: String get() = extractMvId(data.opt("mvId")) ?: extractMvId(data.opt("mv")) ?: ""
    val hasMv get() = mvId.isNotBlank()
    val album get() = data.optString("album")
    /* Prism extension, not part of MusicFree: sources that expose a platform pay flag may mark
       an item VIP. It is a hint for the list, never a licence check and never an unlock. */
    val isVip get() = data.optBoolean("vip")
    @Transient private var cachedBaseKey: String? = null
    @Transient private var cachedKey: String? = null
    @Transient private var cachedExplicitPlatform: MusicPlatform? = null
    @Transient private var cachedSourceNamePlatform: MusicPlatform? = null

    private val explicitPlatform get() = cachedExplicitPlatform ?: MusicPlatform.identify(
        data.optString("source"),
        data.optString("platform"),
        data.optJSONObject("_rawData")?.optString("source").orEmpty(),
        data.optString("url"),
    ).also { cachedExplicitPlatform = it }
    private val sourceNamePlatform get() = cachedSourceNamePlatform
        ?: MusicPlatform.identify(sourceName).also { cachedSourceNamePlatform = it }
    val platform get() = explicitPlatform.takeUnless { it == MusicPlatform.OTHER }
        ?: SourcePlatforms.get(pluginId) ?: sourceNamePlatform
    private val labelPlatform get() = explicitPlatform.takeUnless { it == MusicPlatform.OTHER }
        ?: SourcePlatforms.forLabel(pluginId, sourceNamePlatform)
    val sourceLabel get() = when (val detected = labelPlatform) {
        MusicPlatform.OTHER, MusicPlatform.SUBSONIC -> sourceName
            .ifBlank { data.optString("platform") }
            .ifBlank { data.optString("source") }
            .ifBlank { if (detected == MusicPlatform.OTHER) "未知音源" else detected.label }
        else -> detected.label
    }
    internal val baseKey: String get() = cachedBaseKey ?: "$pluginId:${itemIdentity(data, data.toString())}".also { cachedBaseKey = it }
    val key: String get() = cachedKey ?: formatItemKey(baseKey, legacyDisambiguator).also { cachedKey = it }
    /* MusicFree's IMusicItem.duration is seconds. A few plugins hand back milliseconds
       instead; anything past 10 hours is certainly ms, so treat it as such. */
    internal val durationSeconds get() = data.optDouble("duration", 0.0).let { if (it > 36_000) it / 1000 else it }
    val durationLabel: String get() {
        val total = durationSeconds.toInt()
        if (total <= 0) return "—"
        val mins = total / 60
        val secs = total % 60
        return if (secs < 10) "$mins:0$secs" else "$mins:$secs"
    }
}

private fun extractMvId(raw: Any?): String? {
    val s = when (raw) {
        is String -> raw.trim()
        is Number -> raw.toString()
        else -> return null
    }
    return s.takeIf { it.isNotBlank() && it != "0" }
}

data class MusicPlaylist(
    val id: String,
    val name: String,
    val songs: List<Song>,
    val platform: String = "custom",
    val artwork: String = "",
)

private const val PLAYLIST_NAME_LIMIT = 60

// Match create()'s UTF-16 limit without splitting a surrogate pair.
internal fun importedPlaylistTitle(raw: Any?): String {
    if (raw !is String) return ""
    val title = raw.trim { it.isWhitespace() || it.isISOControl() }.take(PLAYLIST_NAME_LIMIT)
    return buildString {
        for (ch in title) append(if (ch.isISOControl()) ' ' else ch)
    }.trimEnd { it.isWhitespace() || it.isHighSurrogate() }
}

/** An artist, album or sheet kept for later. MusicFree calls these entities; they are not songs. */
data class SavedSubject(
    val pluginId: String,
    val kind: String,
    val data: JSONObject,
    val sourceName: String = "",
    internal val legacyDisambiguator: String = "",
) {
    val title get() = data.optString("title").ifBlank { data.optString("name").ifBlank { "未命名" } }
    val artwork get() = data.optString("artwork").ifBlank { data.optString("coverImg") }
        .ifBlank { if (kind == "artist") data.optString("avatar") else "" }
    internal val baseKey get() = "$pluginId:$kind:${itemIdentity(data, title)}"
    val key get() = formatItemKey(baseKey, legacyDisambiguator)
    val kindLabel get() = when (kind) { "artist" -> "歌手"; "album" -> "专辑"; else -> "歌单" }
}
private const val DAY_MS = 86_400_000L
data class ListenedTrack(val song: Song, val days: Map<Long, Int>, val lastPlayed: Long)

data class LibraryState(
    val favorites: List<Song> = emptyList(),
    val recent: List<Song> = emptyList(),
    val playlists: List<MusicPlaylist> = emptyList(),
    val subjects: List<SavedSubject> = emptyList(),
    val error: String? = null,
    val listens: List<ListenedTrack> = emptyList(),
) {
    fun frequent(now: Long, currentKey: String?): List<Song> {
        val today = now / DAY_MS
        val window = (today - 27)..today
        return listens.mapNotNull { track ->
            if (track.song.key == currentKey) return@mapNotNull null
            val plays = track.days.entries.sumOf { (day, count) -> if (day in window) count else 0 }
            if (plays >= 2) track to plays else null
        }.sortedWith(
            compareByDescending<Pair<ListenedTrack, Int>> { it.second }.thenByDescending { it.first.lastPlayed },
        ).take(20).map { it.first.song }
    }
}

/** Process-wide MusicLibrary singleton so Activity recreation never creates competing writers on music-library.json. */
object AppLibrary {
    private var instance: MusicLibrary? = null

    fun get(context: Context): MusicLibrary = synchronized(this) {
        instance ?: MusicLibrary(context.applicationContext).also { instance = it }
    }

    internal fun resetForTesting() = synchronized(this) {
        instance = null
    }
}

/** MusicFree's original item JSON must survive storage because plugins may add their own fields. */
class MusicLibrary(context: Context) {
    private val file = AtomicFile(File(context.filesDir, "music-library.json"))
    private val mutex = Mutex()
    private val mutable = MutableStateFlow(read())
    val state: StateFlow<LibraryState> = mutable

    private fun read(): LibraryState = try {
        readBackupFile(file)?.let { parse(JSONObject(it.toString(Charsets.UTF_8))) } ?: LibraryState()
    } catch (e: Exception) { LibraryState(error = "曲库读取失败，已停止写入：${e.message}") }

    private fun parse(root: JSONObject): LibraryState {
        val favoritesRaw = jsonObjects(root.backupArray("favorites"))
        val recentRaw = jsonObjects(root.backupArray("recent"))
        val listsRaw = jsonObjects(root.backupArray("playlists"))
        val playlistSongRaw = listsRaw.map { jsonObjects(it.backupArray("songs")) }
        val subjectsRaw = jsonObjects(root.backupArray("subjects"))
        val historyRaw = jsonObjects(root.backupArray("listens"))

        val allSongEntries = favoritesRaw + recentRaw + playlistSongRaw.flatten() + historyRaw
        val collidedSongBaseKeys = detectCollidedBaseKeys(allSongEntries) { entry ->
            val data = entry.getJSONObject("data")
            "${entry.getString("pluginId")}:${itemIdentity(data, data.toString())}"
        }
        val collidedSubjectBaseKeys = detectCollidedBaseKeys(subjectsRaw) { entry ->
            val data = entry.getJSONObject("data")
            val title = data.optString("title").ifBlank { data.optString("name").ifBlank { "未命名" } }
            "${entry.getString("pluginId")}:${entry.getString("kind")}:${itemIdentity(data, title)}"
        }

        val favorites = resolveSongs(favoritesRaw, collidedSongBaseKeys)
        val recent = resolveSongs(recentRaw, collidedSongBaseKeys)
        val playlists = listsRaw.mapIndexed { index, item ->
            MusicPlaylist(
                item.getString("id"),
                item.getString("name"),
                resolveSongs(playlistSongRaw[index], collidedSongBaseKeys),
                item.optString("platform", "custom"),
                PlaylistCovers.validUrl(item.opt("artwork") as? String),
            )
        }
        val subjects = resolveSubjects(subjectsRaw, collidedSubjectBaseKeys)
        val listenSongs = resolveSongs(historyRaw, collidedSongBaseKeys, deduplicate = false)
        val listens = historyRaw.mapIndexed { index, entry ->
            val days = entry.getJSONObject("days")
            ListenedTrack(
                listenSongs[index],
                days.keys().asSequence().associate { it.toLong() to days.getInt(it) },
                entry.getLong("lastPlayed"),
            )
        }.distinctBy { it.song.key }

        return LibraryState(favorites, recent, playlists, subjects, listens = listens)
    }

    private fun jsonObjects(array: JSONArray?): List<JSONObject> =
        if (array == null) emptyList() else (0 until array.length()).map { array.getJSONObject(it) }

    private fun detectCollidedBaseKeys(
        entries: List<JSONObject>,
        baseKeyOf: (JSONObject) -> String,
    ): Set<String> {
        val byBaseKey = HashMap<String, MutableSet<String>>()
        entries.forEach { entry ->
            val data = entry.getJSONObject("data")
            val disambiguator = legacyPrimaryDisambiguator(entry, data)
            if (disambiguator.isNotBlank()) {
                byBaseKey.getOrPut(baseKeyOf(entry)) { linkedSetOf() }.add(disambiguator)
            }
        }
        return byBaseKey.filterValues { it.size > 1 }.keys
    }

    private fun resolveSongs(
        entries: List<JSONObject>,
        collidedBaseKeys: Set<String>,
        deduplicate: Boolean = true,
    ): List<Song> {
        val initial = entries.map { entry ->
            val pluginId = entry.getString("pluginId")
            val data = entry.getJSONObject("data")
            val sourceName = entry.optString("sourceName")
            val baseKey = "$pluginId:${itemIdentity(data, data.toString())}"
            val persisted = entry.optString("legacyKey")
            val disambiguator = when {
                persisted.isNotBlank() -> persisted
                baseKey in collidedBaseKeys -> legacyPrimaryDisambiguator(entry, data)
                    .ifBlank { "hash=${shortSha256(canonicalJson(data))}" }
                else -> ""
            }
            entry to Song(pluginId, data, sourceName, disambiguator)
        }
        val counts = initial.groupingBy { it.second.key }.eachCount()
        val resolved = initial.map { (entry, song) ->
            if ((counts[song.key] ?: 0) <= 1) song
            else {
                val extra = legacyPrimaryDisambiguator(entry, song.data)
                    .takeIf { it.isNotBlank() && it != song.legacyDisambiguator }
                    ?: "hash=${shortSha256(canonicalJson(song.data))}"
                song.copy(legacyDisambiguator = extra)
            }
        }
        return if (deduplicate) resolved.distinctBy { it.key } else resolved
    }

    private fun resolveSubjects(
        entries: List<JSONObject>,
        collidedBaseKeys: Set<String>,
    ): List<SavedSubject> {
        val initial = entries.map { entry ->
            val pluginId = entry.getString("pluginId")
            val kind = entry.getString("kind")
            val data = entry.getJSONObject("data")
            val sourceName = entry.optString("sourceName")
            val title = data.optString("title").ifBlank { data.optString("name").ifBlank { "未命名" } }
            val baseKey = "$pluginId:$kind:${itemIdentity(data, title)}"
            val persisted = entry.optString("legacyKey")
            val disambiguator = when {
                persisted.isNotBlank() -> persisted
                baseKey in collidedBaseKeys -> legacyPrimaryDisambiguator(entry, data)
                    .ifBlank { "hash=${shortSha256(canonicalJson(data))}" }
                else -> ""
            }
            entry to SavedSubject(pluginId, kind, data, sourceName, disambiguator)
        }
        val counts = initial.groupingBy { it.second.key }.eachCount()
        return initial.map { (entry, subject) ->
            if ((counts[subject.key] ?: 0) <= 1) subject
            else {
                val extra = legacyPrimaryDisambiguator(entry, subject.data)
                    .takeIf { it.isNotBlank() && it != subject.legacyDisambiguator }
                    ?: "hash=${shortSha256(canonicalJson(subject.data))}"
                subject.copy(legacyDisambiguator = extra)
            }
        }.distinctBy { it.key }
    }

    private fun json(songs: List<Song>) = JSONArray().also { out ->
        songs.forEach { out.put(songJson(it)) }
    }

    private fun songJson(song: Song) = JSONObject().put("pluginId", song.pluginId).put("data", song.data)
        .put("sourceName", song.sourceName)
        .apply { if (song.legacyDisambiguator.isNotBlank()) put("legacyKey", song.legacyDisambiguator) }

    private fun subjectJson(subject: SavedSubject) = JSONObject().put("pluginId", subject.pluginId)
        .put("kind", subject.kind).put("data", subject.data).put("sourceName", subject.sourceName)
        .apply { if (subject.legacyDisambiguator.isNotBlank()) put("legacyKey", subject.legacyDisambiguator) }

    private suspend fun change(transform: (LibraryState) -> LibraryState) = mutex.withLock {
        val old = mutable.value
        check(old.error == null) { old.error ?: "曲库读取失败" }
        val next = transform(old)
        if (next == old) return@withLock
        withContext(Dispatchers.IO) {
            val lists = JSONArray()
            next.playlists.forEach { list ->
                val item = JSONObject().put("id", list.id).put("name", list.name)
                    .put("songs", json(list.songs)).put("platform", list.platform)
                if (list.artwork.isNotEmpty()) item.put("artwork", list.artwork)
                lists.put(item)
            }
            val subjects = JSONArray().also { out ->
                next.subjects.forEach { out.put(subjectJson(it)) }
            }
            val root = JSONObject().put("favorites", json(next.favorites)).put("recent", json(next.recent)).put("playlists", lists).put("subjects", subjects)
            root.put("listens", JSONArray(next.listens.map { songJson(it.song).put("days", JSONObject(it.days.mapKeys { day -> day.key.toString() })).put("lastPlayed", it.lastPlayed) }))
            val stream = file.startWrite()
            try { stream.write(root.toString().toByteArray(Charsets.UTF_8)); file.finishWrite(stream) }
            catch (e: Exception) { file.failWrite(stream); throw e }
        }
        mutable.value = next
    }

    /* 备份导出/恢复共用磁盘上的原始 JSON：插件的自定义字段必须原样保留，
       重新拼装一次只会丢掉应用不认识的东西。 */
    suspend fun backupJson(): JSONObject = mutex.withLock {
        check(mutable.value.error == null) { mutable.value.error ?: "曲库数据读取失败，无法导出备份" }
        withContext(Dispatchers.IO) {
            readBackupFile(file)?.let { JSONObject(it.toString(Charsets.UTF_8)) } ?: JSONObject()
        }
    }

    internal fun parseBackup(root: JSONObject): LibraryState = parse(root)

    internal suspend fun restoreBackup(root: JSONObject, next: LibraryState, afterWrite: suspend () -> Unit) = mutex.withLock {
        replaceBackupFile(file, root, afterWrite)
        mutable.value = next
    }

    suspend fun toggleFavorite(song: Song) = change { state ->
        state.copy(favorites = if (state.favorites.any { it.key == song.key }) state.favorites.filterNot { it.key == song.key } else state.favorites + song)
    }

    suspend fun recordListen(song: Song, now: Long) = change { state ->
        val retained = state.listens.mapNotNull { track ->
            val days = track.days.filterKeys { it in (now / DAY_MS - 27)..(now / DAY_MS) }
            if (days.isEmpty()) null else track.copy(days = days)
        }
        val previous = retained.firstOrNull { it.song.key == song.key }
        state.copy(listens = retained.filterNot { it.song.key == song.key } +
            ListenedTrack(song, previous?.days.orEmpty() + (now / DAY_MS to ((previous?.days?.get(now / DAY_MS) ?: 0) + 1)), now))
    }

    suspend fun record(song: Song) = change { state ->
        state.copy(recent = (listOf(song) + state.recent.filterNot { it.key == song.key }).take(100))
    }
    suspend fun removeRecent(song: Song) = change { state ->
        state.copy(recent = state.recent.filterNot { it.key == song.key })
    }
    suspend fun toggleSubject(subject: SavedSubject) = change { state ->
        state.copy(subjects = if (state.subjects.any { it.key == subject.key }) state.subjects.filterNot { it.key == subject.key } else listOf(subject) + state.subjects)
    }
    /* Batch removals for 我的 的管理模式: the selection is a set of keys, so one rewrite
       covers the whole operation instead of one file write per item. */
    suspend fun removeFavorites(keys: Set<String>) = change { state ->
        state.copy(favorites = state.favorites.filterNot { it.key in keys })
    }
    suspend fun removeRecent(keys: Set<String>) = change { state ->
        state.copy(recent = state.recent.filterNot { it.key in keys })
    }
    suspend fun removeSubjects(keys: Set<String>) = change { state ->
        state.copy(subjects = state.subjects.filterNot { it.key in keys })
    }
    suspend fun removePlaylists(ids: Set<String>) = change { state ->
        state.copy(playlists = state.playlists.filterNot { it.id in ids })
    }
    suspend fun create(
        name: String,
        songs: List<Song> = emptyList(),
        platform: String = "custom",
        artwork: String = "",
    ) = change { state ->
        val clean = name.trim()
        require(clean.isNotEmpty() && clean.length <= PLAYLIST_NAME_LIMIT) { "歌单名需为 1 至 60 个字符" }
        val playlist = MusicPlaylist(
            UUID.randomUUID().toString(), clean, songs.distinctBy { it.key }, platform, PlaylistCovers.validUrl(artwork),
        )
        state.copy(playlists = state.playlists + playlist)
    }
    suspend fun add(playlistId: String, song: Song) = add(playlistId, listOf(song))

    suspend fun add(playlistId: String, songs: List<Song>) = change { state ->
        require(state.playlists.any { it.id == playlistId }) { "歌单不存在" }
        state.copy(playlists = state.playlists.map { playlist ->
            if (playlist.id != playlistId) playlist else {
                val known = playlist.songs.mapTo(HashSet()) { it.key }
                playlist.copy(songs = playlist.songs + songs.filter { known.add(it.key) })
            }
        })
    }
    suspend fun removeSong(playlistId: String, song: Song) = change { state ->
        state.copy(playlists = state.playlists.map { if (it.id == playlistId) it.copy(songs = it.songs.filterNot { s -> s.key == song.key }) else it })
    }
    suspend fun removeSongsFrom(playlistId: String, keys: Set<String>) = change { state ->
        state.copy(playlists = state.playlists.map { if (it.id == playlistId) it.copy(songs = it.songs.filterNot { s -> s.key in keys }) else it })
    }
    suspend fun delete(playlistId: String) = change { state ->
        state.copy(playlists = state.playlists.filterNot { it.id == playlistId })
    }
    suspend fun rename(playlistId: String, name: String) = change { state ->
        val clean = name.trim()
        require(clean.isNotEmpty() && clean.length <= PLAYLIST_NAME_LIMIT) { "歌单名需为 1 至 60 个字符" }
        require(state.playlists.any { it.id == playlistId }) { "歌单不存在" }
        state.copy(playlists = state.playlists.map { if (it.id == playlistId) it.copy(name = clean) else it })
    }

    internal suspend fun mergeMusicFree(parsed: ParsedMusicFreeBackup): MusicFreeImportResult {
        var result: MusicFreeImportResult? = null
        change { state ->
            var favoritesAdded = 0
            var customSongsAdded = 0
            var duplicatesSkipped = 0
            var unmatchedSongs = 0
            val unmatchedPlatforms = linkedSetOf<String>()

            val favSeen = state.favorites.mapTo(hashSetOf()) { MusicFreeBackup.songDedupIdentity(it) }
            val nextFavorites = state.favorites.toMutableList()
            for (entry in parsed.favorites) {
                if (favSeen.add(entry.fallbackIdentity)) {
                    nextFavorites += entry.song
                    favoritesAdded++
                    if (!entry.matched) {
                        unmatchedSongs++
                        unmatchedPlatforms += entry.platformTag
                    }
                } else {
                    duplicatesSkipped++
                }
            }

            val nextPlaylists = state.playlists.toMutableList()
            val createdIds = linkedSetOf<String>()
            val mergedIds = linkedSetOf<String>()
            for (sheet in parsed.playlists) {
                val existingIndex = nextPlaylists.indexOfFirst { it.name.trim() == sheet.name }
                if (existingIndex >= 0) {
                    val existing = nextPlaylists[existingIndex]
                    val seen = existing.songs.mapTo(hashSetOf()) { MusicFreeBackup.songDedupIdentity(it) }
                    val toAppend = mutableListOf<Song>()
                    for (entry in sheet.songs) {
                        if (seen.add(entry.fallbackIdentity)) {
                            toAppend += entry.song
                            customSongsAdded++
                            if (!entry.matched) {
                                unmatchedSongs++
                                unmatchedPlatforms += entry.platformTag
                            }
                        } else {
                            duplicatesSkipped++
                        }
                    }
                    if (toAppend.isNotEmpty()) {
                        nextPlaylists[existingIndex] = existing.copy(songs = existing.songs + toAppend)
                        if (existing.id !in createdIds) mergedIds += existing.id
                    }
                } else {
                    val seen = hashSetOf<String>()
                    val deduped = mutableListOf<Song>()
                    for (entry in sheet.songs) {
                        if (seen.add(entry.fallbackIdentity)) {
                            deduped += entry.song
                            customSongsAdded++
                            if (!entry.matched) {
                                unmatchedSongs++
                                unmatchedPlatforms += entry.platformTag
                            }
                        } else {
                            duplicatesSkipped++
                        }
                    }
                    if (deduped.isNotEmpty()) {
                        val created = MusicPlaylist(UUID.randomUUID().toString(), sheet.name, deduped, "custom")
                        nextPlaylists += created
                        createdIds += created.id
                    }
                }
            }

            var starredAdded = 0
            val subjectSeen = state.subjects.mapTo(hashSetOf()) { it.key }
            val nextSubjects = state.subjects.toMutableList()
            for (entry in parsed.starredPlaylists) {
                if (subjectSeen.add(entry.subject.key)) {
                    nextSubjects += entry.subject
                    starredAdded++
                } else {
                    duplicatesSkipped++
                }
            }

            result = MusicFreeImportResult(
                favoritesAdded = favoritesAdded,
                playlistsCreated = createdIds.size,
                playlistsMerged = mergedIds.size,
                playlistsImported = createdIds.size + mergedIds.size,
                songsImported = favoritesAdded + customSongsAdded,
                duplicatesSkipped = duplicatesSkipped,
                unmatchedSongs = unmatchedSongs,
                unmatchedPlatforms = unmatchedPlatforms.toList(),
                starredAdded = starredAdded,
            )
            if (favoritesAdded == 0 && createdIds.isEmpty() && mergedIds.isEmpty() && starredAdded == 0) {
                state
            } else {
                state.copy(favorites = nextFavorites, playlists = nextPlaylists, subjects = nextSubjects)
            }
        }
        return requireNotNull(result)
    }
}

/** 本地备份：曲库、音源（源码 + 配置变量 + 订阅地址）与可迁移的偏好设置。
    自动保存的登录 Cookie 由 Android Keystore 加密，换设备无法解密，因此不写入备份。
    电视上没有文件选择器，导出与恢复走手机遥控页面（H5）。 */
object LibraryBackup {
    const val MAX_BACKUP_BYTES = 32 * 1024 * 1024

    private val prefFiles = listOf(
        "appearance",
        "playback",
        "search",
        "home",
        "source_platforms",
        "lyric_calibration",
        "lyrics",
        "pinned_sources",
        "plugins",
    )
    private val clearWhenAbsentPrefFiles = setOf("source_platforms", "pinned_sources")
    private const val MV_PROGRESS_PREFS = "mv_progress"
    private const val MV_QUALITY_KEY = "pref_mv_quality"
    private const val MV_VOLUME_DB_KEY = "pref_mv_volume_db"
    private const val MV_FILL_SCREEN_KEY = "pref_fill_screen"
    private val mvManagedKeys = setOf(MV_QUALITY_KEY, MV_VOLUME_DB_KEY, MV_FILL_SCREEN_KEY)
    private const val UPDATES_BACKUP_KEY = "updates"
    private val legacyIgnoredAppearanceKeys = setOf("ui_scale", "edge_padding", "control_mode")

    private data class PreferenceChange(
        val prefs: SharedPreferences,
        val entries: Map<String, Any>,
        val managedKeys: Set<String>? = null,
    )

    suspend fun build(
        context: Context,
        library: MusicLibrary,
        plugins: Plugins,
        includeCredentials: Boolean = false,
    ): JSONObject {
        val preferences = JSONObject()
        prefFiles.forEach { name ->
            val values = context.getSharedPreferences(name, Context.MODE_PRIVATE).all
            val out = JSONObject()
            values.forEach { (key, value) ->
                if (name == "appearance" && key in legacyIgnoredAppearanceKeys) return@forEach
                when (value) {
                    is Boolean, is String, is Int, is Long -> out.put(key, value)
                    is Float -> out.put(key, value.toDouble())
                    is Set<*> -> out.put(key, JSONArray(value.filterIsInstance<String>()))
                    else -> Unit
                }
            }
            if (name == "search") stripSearchCaches(out)
            preferences.put(name, out)
        }
        val mvPrefs = context.getSharedPreferences(MV_PROGRESS_PREFS, Context.MODE_PRIVATE)
        val mvQuality = AppPreferences.safeString(mvPrefs, MV_QUALITY_KEY, "")
        val mvOut = JSONObject()
        if (mvQuality.isNotBlank() && mvQuality.length <= 32) {
            mvOut.put(MV_QUALITY_KEY, mvQuality)
        }
        (mvPrefs.all[MV_VOLUME_DB_KEY] as? Number)?.toInt()
            ?.takeIf { it in tv.prism.ui.playback.mvVolumeDbOptions }
            ?.let { mvOut.put(MV_VOLUME_DB_KEY, it) }
        (mvPrefs.all[MV_FILL_SCREEN_KEY] as? Boolean)
            ?.let { mvOut.put(MV_FILL_SCREEN_KEY, it) }
        preferences.put(MV_PROGRESS_PREFS, mvOut)
        preferences.put(
            UPDATES_BACKUP_KEY,
            JSONObject().put(AppUpdates.REMIND_PREFERENCE, AppUpdates.readRemindPreference(context)),
        )
        val rawPluginsRoot = plugins.backupRoot()
        val exportedPluginsRoot = if (includeCredentials) rawPluginsRoot else stripPluginCredentials(rawPluginsRoot)
        return JSONObject()
            .put("app", "PrismAura")
            .put("format", 1)
            .put("exportedAt", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(Date()))
            .put("library", library.backupJson())
            .put("plugins", exportedPluginsRoot)
            .put("preferences", preferences)
    }

    // 只精简导出副本。最近歌手仍需保留音源、头像及插件用于打开详情的扩展字段。
    private fun stripSearchCaches(search: JSONObject) {
        search.remove("latency")
        val raw = search.opt("recent_artists") as? String ?: return
        val artists = try {
            JSONArray(raw)
        } catch (_: JSONException) {
            return
        }
        val descriptions = listOf("description", "intro", "briefDesc", "desc")
        var changed = false
        for (i in 0 until artists.length()) {
            val data = artists.optJSONObject(i)?.optJSONObject("data") ?: continue
            for (key in descriptions) {
                if (data.opt(key) is String) {
                    data.remove(key)
                    changed = true
                }
            }
        }
        if (changed) search.put("recent_artists", artists.toString())
    }

    private fun stripPluginCredentials(root: JSONObject): JSONObject {
        val copy = JSONObject(root.toString())
        val pluginsArr = copy.optJSONArray("plugins") ?: return copy
        for (i in 0 until pluginsArr.length()) {
            val pluginObj = pluginsArr.optJSONObject(i) ?: continue
            val vars = pluginObj.optJSONObject("variables") ?: continue
            val filtered = JSONObject()
            vars.keys().forEach { key ->
                if (!isCredentialKey(key)) filtered.put(key, vars.opt(key))
            }
            pluginObj.put("variables", filtered)
        }
        return copy
    }

    suspend fun apply(context: Context, library: MusicLibrary, plugins: Plugins, root: JSONObject) {
        require(root.optString("app") == "PrismAura") { "这不是 PrismAura 的备份文件" }
        require(root.optInt("format", 0) in 1..1) { "备份格式版本不受支持" }
        val libraryRoot = root.getJSONObject("library")
        val pluginRoot = root.getJSONObject("plugins")
        val nextLibrary = library.parseBackup(libraryRoot)
        val nextPlugins = plugins.parseBackup(pluginRoot)
        val preferences = root.optJSONObject("preferences") ?: JSONObject()
        val changes = mutableListOf<PreferenceChange>()
        prefFiles.forEach { name ->
            if (!preferences.has(name)) {
                if (name in clearWhenAbsentPrefFiles) {
                    changes += PreferenceChange(context.getSharedPreferences(name, Context.MODE_PRIVATE), emptyMap())
                }
                return@forEach
            }
            val values = preferences.optJSONObject(name) ?: return@forEach
            val entries = AppPreferences.sanitizeBackupPreferences(name, values)
            changes += PreferenceChange(context.getSharedPreferences(name, Context.MODE_PRIVATE), entries)
        }
        if (preferences.has(MV_PROGRESS_PREFS)) {
            preferences.optJSONObject(MV_PROGRESS_PREFS)?.let { values ->
                val entries = AppPreferences.sanitizeBackupPreferences(MV_PROGRESS_PREFS, values)
                changes += PreferenceChange(
                    prefs = context.getSharedPreferences(MV_PROGRESS_PREFS, Context.MODE_PRIVATE),
                    entries = entries,
                    managedKeys = mvManagedKeys,
                )
            }
        }
        if (preferences.has(UPDATES_BACKUP_KEY)) {
            preferences.optJSONObject(UPDATES_BACKUP_KEY)?.let { values ->
                val entries = AppPreferences.sanitizeBackupPreferences(UPDATES_BACKUP_KEY, values)
                changes += PreferenceChange(
                    prefs = context.getSharedPreferences(AppUpdates.prefsName(), Context.MODE_PRIVATE),
                    entries = entries,
                    managedKeys = setOf(AppUpdates.REMIND_PREFERENCE),
                )
            }
        }
        withContext(Dispatchers.IO + NonCancellable) {
            library.restoreBackup(libraryRoot, nextLibrary) {
                plugins.restoreBackup(pluginRoot, nextPlugins) {
                    val previous = mutableListOf<Pair<SharedPreferences, Map<String, *>>>()
                    try {
                        for (change in changes) {
                            previous += change.prefs to HashMap(change.prefs.all)
                            if (change.managedKeys == null) {
                                writePreferences(change.prefs, change.entries)
                            } else {
                                mergePreferences(change.prefs, change.entries, change.managedKeys)
                            }
                        }
                    } catch (failure: Exception) {
                        for ((prefs, entries) in previous.asReversed()) {
                            runCatching { writePreferences(prefs, entries) }.exceptionOrNull()?.let { failure.addSuppressed(it) }
                        }
                        throw failure
                    }
                }
            }
        }
    }

    private fun writePreferences(prefs: SharedPreferences, entries: Map<String, *>) {
        val edit = prefs.edit().clear()
        putPreferenceEntries(edit, entries)
        check(edit.commit()) { "无法写入设置" }
    }

    private fun mergePreferences(
        prefs: SharedPreferences,
        entries: Map<String, *>,
        managedKeys: Set<String>,
    ) {
        val edit = prefs.edit()
        managedKeys.forEach { key ->
            if (!entries.containsKey(key)) edit.remove(key)
        }
        putPreferenceEntries(edit, entries.filterKeys { it in managedKeys })
        check(edit.commit()) { "无法写入设置" }
    }

    private fun putPreferenceEntries(edit: SharedPreferences.Editor, entries: Map<String, *>) {
        entries.forEach { (key, value) ->
            when (value) {
                is Boolean -> edit.putBoolean(key, value)
                is Int -> edit.putInt(key, value)
                is Long -> edit.putLong(key, value)
                is Float -> edit.putFloat(key, value)
                is String -> edit.putString(key, value)
                is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
            }
        }
    }
}

internal fun JSONObject.backupArray(key: String): JSONArray = if (has(key)) getJSONArray(key) else JSONArray()
internal fun JSONObject.backupObject(key: String): JSONObject = if (has(key)) getJSONObject(key) else JSONObject()

internal fun readBackupFile(file: AtomicFile): ByteArray? = try {
    file.openRead().use { it.readBytes() }
} catch (e: FileNotFoundException) {
    if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) throw e
    null
}

internal suspend fun replaceBackupFile(file: AtomicFile, root: JSONObject, afterWrite: suspend () -> Unit) {
    val previous = readBackupFile(file)
    fun write(bytes: ByteArray) {
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
        // AtomicFile reports some rename failures through the log.
        check(readBackupFile(file)?.contentEquals(bytes) == true) { "无法写入备份数据" }
    }
    try {
        write(root.toString().toByteArray(Charsets.UTF_8))
        afterWrite()
    } catch (failure: Exception) {
        runCatching {
            if (previous != null) write(previous) else {
                file.delete()
                check(readBackupFile(file) == null) { "无法撤销备份写入" }
            }
        }.exceptionOrNull()?.let { failure.addSuppressed(it) }
        throw failure
    }
}
