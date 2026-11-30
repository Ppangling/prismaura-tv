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
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import tv.prism.sources.MusicPlatform
import tv.prism.sources.Plugin
import tv.prism.sources.Plugins

internal fun primaryKeys(root: JSONObject): List<String> {
    val keys = root.optJSONArray("primaryKey") ?: return listOf("id")
    return (0 until keys.length()).mapNotNull { keys.opt(it) as? String }.filter { it.isNotBlank() }.distinct().ifEmpty { listOf("id") }
}

private fun itemIdentity(data: JSONObject, keys: List<String>, fallback: String): String =
    if (keys == listOf("id") || keys.all { data.isNull(it) || data.optString(it).isBlank() })
        data.optString("id").takeUnless { data.isNull("id") || it.isBlank() } ?: fallback
    else "composite:" + JSONArray().apply { keys.forEach { put(JSONArray().put(it).put(data.opt(it) ?: JSONObject.NULL)) } }

data class Song(val pluginId: String, val data: JSONObject, val sourceName: String = "", val primaryKey: List<String> = listOf("id")) {
    val title get() = data.optString("title").ifBlank { "未知歌曲" }
    val artist get() = data.optString("artist").ifBlank { "未知歌手" }
    /* MusicFree's field is artwork, but a few plugins only fill coverImg. */
    val artwork get() = data.optString("artwork").ifBlank { data.optString("coverImg") }
    /* Prism MV contract: mvId marks a track, getMvSource resolves it. Some sources in the wild
       emit the same id as mv, so that alias is accepted too. Numeric ids count; "0" means none. */
    val mvId get() = sequenceOf("mvId", "mv")
        .mapNotNull { key ->
            when (val raw = data.opt(key)) {
                is String -> raw.trim()
                is Number -> raw.toString()
                else -> null
            }
        }
        .firstOrNull { it.isNotBlank() && it != "0" }
        .orEmpty()
    val hasMv get() = mvId.isNotBlank()
    val album get() = data.optString("album")
    /* Prism extension, not part of MusicFree: sources that expose a platform pay flag may mark
       an item VIP. It is a hint for the list, never a licence check and never an unlock. */
    val isVip get() = data.optBoolean("vip")
    val platform get() = MusicPlatform.forSong(pluginId, sourceName, data)
    val sourceLabel get() = if (platform != MusicPlatform.OTHER) platform.label else sourceName.ifBlank { data.optString("platform").ifBlank { data.optString("source").ifBlank { "未知音源" } } }
    val key get() = "$pluginId:${itemIdentity(data, primaryKey, data.toString())}"
    /* MusicFree's IMusicItem.duration is seconds. A few plugins hand back milliseconds
       instead; anything past 10 hours is certainly ms, so treat it as such. */
    internal val durationSeconds get() = data.optDouble("duration", 0.0).let { if (it > 36_000) it / 1000 else it }
    val durationLabel get() = if (durationSeconds > 0) "%d:%02d".format(durationSeconds.toInt() / 60, durationSeconds.toInt() % 60) else "—"
}

data class MusicPlaylist(val id: String, val name: String, val songs: List<Song>, val platform: String = "custom")
/** An artist, album or sheet kept for later. MusicFree calls these entities; they are not songs. */
data class SavedSubject(val pluginId: String, val kind: String, val data: JSONObject, val sourceName: String = "", val primaryKey: List<String> = listOf("id")) {
    val title get() = data.optString("title").ifBlank { data.optString("name").ifBlank { "未命名" } }
    val artwork get() = data.optString("artwork").ifBlank { data.optString("coverImg") }
        .ifBlank { if (kind == "artist") data.optString("avatar") else "" }
    val key get() = "$pluginId:$kind:${itemIdentity(data, primaryKey, title)}"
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
    fun frequent(now: Long): List<Song> = listens.map { track ->
        track to track.days.filterKeys { it in (now / DAY_MS - 27)..(now / DAY_MS) }.values.sum()
    }.filter { it.second > 0 }.sortedWith(compareByDescending<Pair<ListenedTrack, Int>> { it.second }
        .thenByDescending { it.first.lastPlayed }).take(20).map { it.first.song }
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
        val lists = root.backupArray("playlists")
        val subjects = root.backupArray("subjects")
        val history = root.backupArray("listens")
        return LibraryState(
            songs(root.backupArray("favorites")), songs(root.backupArray("recent")),
            (0 until lists.length()).map { i ->
                val item = lists.getJSONObject(i)
                MusicPlaylist(item.getString("id"), item.getString("name"), songs(item.backupArray("songs")), item.optString("platform", "custom"))
            },
            (0 until subjects.length()).map { i ->
                val item = subjects.getJSONObject(i)
                SavedSubject(item.getString("pluginId"), item.getString("kind"), item.getJSONObject("data"), item.optString("sourceName"), primaryKeys(item))
            },
            listens = (0 until history.length()).map { index ->
                val entry = history.getJSONObject(index)
                val days = entry.getJSONObject("days")
                ListenedTrack(readSong(entry), days.keys().asSequence().associate { it.toLong() to days.getInt(it) },
                    entry.getLong("lastPlayed"))
            },
        )
    }

    private fun songs(array: JSONArray?): List<Song> = if (array == null) emptyList() else
        (0 until array.length()).map { index -> readSong(array.getJSONObject(index)) }

    private fun readSong(it: JSONObject) = Song(it.getString("pluginId"), it.getJSONObject("data"), it.optString("sourceName"), primaryKeys(it))

    private fun json(songs: List<Song>) = JSONArray().also { out ->
        songs.forEach { out.put(songJson(it)) }
    }

    private fun songJson(song: Song) = JSONObject().put("pluginId", song.pluginId).put("data", song.data)
        .put("sourceName", song.sourceName).put("primaryKey", JSONArray(song.primaryKey))

    private suspend fun change(transform: (LibraryState) -> LibraryState) = mutex.withLock {
        val old = mutable.value
        check(old.error == null) { old.error ?: "曲库读取失败" }
        val next = transform(old)
        if (next == old) return@withLock
        val lists = JSONArray()
        next.playlists.forEach { lists.put(JSONObject().put("id", it.id).put("name", it.name).put("songs", json(it.songs)).put("platform", it.platform)) }
        val subjects = JSONArray().also { out ->
            next.subjects.forEach { out.put(JSONObject().put("pluginId", it.pluginId).put("kind", it.kind).put("data", it.data).put("sourceName", it.sourceName).put("primaryKey", JSONArray(it.primaryKey))) }
        }
        val root = JSONObject().put("favorites", json(next.favorites)).put("recent", json(next.recent)).put("playlists", lists).put("subjects", subjects)
        root.put("listens", JSONArray(next.listens.map { songJson(it.song).put("days", JSONObject(it.days.mapKeys { day -> day.key.toString() })).put("lastPlayed", it.lastPlayed) }))
        withContext(Dispatchers.IO) {
            val stream = file.startWrite()
            try { stream.write(root.toString().toByteArray(Charsets.UTF_8)); file.finishWrite(stream) }
            catch (e: Exception) { file.failWrite(stream); throw e }
        }
        mutable.value = next
    }

    /* 备份导出/恢复共用磁盘上的原始 JSON：插件的自定义字段必须原样保留，
       重新拼装一次只会丢掉应用不认识的东西。 */
    suspend fun backupJson(): JSONObject = mutex.withLock {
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

    /** Existing entries keep their raw fields, so declared compound IDs can be restored in place. */
    suspend fun alignPrimaryKeys(plugins: List<Plugin>) = change { state ->
        val definitions = plugins.associate { it.id to primaryKeys(it.metadata) }
        fun songs(items: List<Song>) = items.map { song ->
            definitions[song.pluginId]?.takeIf { it != song.primaryKey }?.let { song.copy(primaryKey = it) } ?: song
        }.distinctBy { it.key }
        state.copy(favorites = songs(state.favorites), recent = songs(state.recent),
            playlists = state.playlists.map { it.copy(songs = songs(it.songs)) },
            subjects = state.subjects.map { subject ->
                definitions[subject.pluginId]?.takeIf { it != subject.primaryKey }?.let { subject.copy(primaryKey = it) } ?: subject
            }.distinctBy { it.key })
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
    suspend fun create(name: String, songs: List<Song> = emptyList(), platform: String = "custom") = change { state ->
        val clean = name.trim()
        require(clean.isNotEmpty() && clean.length <= 60) { "歌单名需为 1 至 60 个字符" }
        state.copy(playlists = state.playlists + MusicPlaylist(UUID.randomUUID().toString(), clean, songs.distinctBy { it.key }, platform))
    }
    suspend fun add(playlistId: String, song: Song) = change { state ->
        require(state.playlists.any { it.id == playlistId }) { "歌单不存在" }
        state.copy(playlists = state.playlists.map { if (it.id == playlistId && it.songs.none { s -> s.key == song.key }) it.copy(songs = it.songs + song) else it })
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
        require(clean.isNotEmpty() && clean.length <= 60) { "歌单名需为 1 至 60 个字符" }
        require(state.playlists.any { it.id == playlistId }) { "歌单不存在" }
        state.copy(playlists = state.playlists.map { if (it.id == playlistId) it.copy(name = clean) else it })
    }
}

/** 本地备份：曲库、音源（源码 + 配置变量 + 订阅地址）与可迁移的偏好设置。
    自动保存的登录 Cookie 由 Android Keystore 加密，换设备无法解密，因此不写入备份。
    电视上没有文件选择器，导出与恢复走手机遥控页面（H5）。 */
object LibraryBackup {
    private val prefFiles = listOf("appearance", "playback", "search", "home", "source_platforms", "lyric_calibration", "lyrics", "pinned_sources")

    suspend fun build(context: Context, library: MusicLibrary, plugins: Plugins): JSONObject {
        val preferences = JSONObject()
        prefFiles.forEach { name ->
            val values = context.getSharedPreferences(name, Context.MODE_PRIVATE).all
            val out = JSONObject()
            values.forEach { (key, value) ->
                when (value) {
                    is Boolean, is String, is Int, is Long -> out.put(key, value)
                    is Float -> out.put(key, value.toDouble())
                    is Set<*> -> out.put(key, JSONArray(value.filterIsInstance<String>()))
                    else -> Unit
                }
            }
            preferences.put(name, out)
        }
        return JSONObject()
            .put("app", "PrismAura")
            .put("format", 1)
            .put("exportedAt", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(Date()))
            .put("library", library.backupJson())
            .put("plugins", plugins.backupRoot())
            .put("preferences", preferences)
    }

    suspend fun apply(context: Context, library: MusicLibrary, plugins: Plugins, root: JSONObject) {
        require(root.optString("app") == "PrismAura") { "这不是 PrismAura 的备份文件" }
        require(root.optInt("format", 0) in 1..1) { "备份格式版本不受支持" }
        val libraryRoot = root.getJSONObject("library")
        val pluginRoot = root.getJSONObject("plugins")
        val nextLibrary = library.parseBackup(libraryRoot)
        val nextPlugins = plugins.parseBackup(pluginRoot)
        val preferences = root.backupObject("preferences")
        val changes = prefFiles.mapNotNull { name ->
            if (!preferences.has(name)) return@mapNotNull null
            val values = preferences.getJSONObject(name)
            val entries = values.keys().asSequence().associateWith { key ->
                when (val value = values.get(key)) {
                    is Boolean, is Int, is Long, is String -> value
                    is Double -> value.toFloat()
                    is JSONArray -> (0 until value.length()).map { i ->
                        requireNotNull(value.opt(i) as? String) { "设置格式无效：$name/$key" }
                    }.toSet()
                    else -> error("设置格式无效：$name/$key")
                }
            }
            context.getSharedPreferences(name, Context.MODE_PRIVATE) to entries
        }
        withContext(Dispatchers.IO + NonCancellable) {
            library.restoreBackup(libraryRoot, nextLibrary) {
                plugins.restoreBackup(pluginRoot, nextPlugins) {
                    val previous = mutableListOf<Pair<SharedPreferences, Map<String, *>>>()
                    try {
                        for ((prefs, entries) in changes) {
                            previous += prefs to prefs.all
                            writePreferences(prefs, entries)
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
        check(edit.commit()) { "无法写入设置" }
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
