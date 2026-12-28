package tv.prism.library

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.runBlocking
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
import java.util.UUID
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import tv.prism.AppPreferences
import tv.prism.sources.MusicPlatform
import tv.prism.sources.PlaylistCovers
import tv.prism.sources.Plugins
import tv.prism.sources.SourcePlatforms
import tv.prism.updates.AppUpdates

internal inline fun itemIdentity(data: JSONObject, fallback: () -> String): String =
    data.optString("id").takeUnless { data.isNull("id") || it.isBlank() } ?: fallback()

private fun formatItemKey(baseKey: String, legacyDisambiguator: String): String =
    if (legacyDisambiguator.isBlank()) baseKey else "$baseKey#legacy:$legacyDisambiguator"

// Everything needed to render and navigate the library without disk access.
internal data class TrackSummary(
    val title: String,
    val artist: String,
    val album: String,
    val artwork: String,
    val artistId: String,
    val artistArtwork: String,
    val durationSeconds: Double,
    val details: String,
)

private class StoredSong(
    val baseKey: String,
    val summary: TrackSummary,
    val ref: TrackPayloads.Ref? = null,
    // Only the legacy and backup decoders use this until their transaction completes.
    val pending: ImportPayloads.Item? = null,
) {
    fun details(): JSONObject = ref?.displayData(summary.details) ?: JSONObject(summary.details)
}

class Song private constructor(
    val pluginId: String,
    private val original: JSONObject?,
    val sourceName: String,
    internal val legacyDisambiguator: String,
    private val stored: StoredSong?,
) {
    constructor(pluginId: String, data: JSONObject, sourceName: String = "", legacyDisambiguator: String = "") :
        this(pluginId, data, sourceName, legacyDisambiguator, null)

    internal val stagedSize get() = stored?.pending?.size
    internal val ref get() = stored?.ref
    internal val displayData: JSONObject get() = original ?: checkNotNull(stored).details()
    internal val hasEmbeddedLyric get() = if (stored == null) embeddedLyric(data).isNotEmpty()
        else displayData.optBoolean("_hasLyrics")

    // Synchronous serialization is reserved for worker-side backup and resume writers.
    val data: JSONObject get() = original ?: JSONObject((stored?.pending?.bytes() ?: checkNotNull(ref).readBlocking()).toString(Charsets.UTF_8))
    internal suspend fun loadData(): JSONObject = ref?.load() ?: data

    internal fun copy(data: JSONObject) = Song(pluginId, data, sourceName, legacyDisambiguator)
    internal fun withLegacyKey(key: String) = Song(pluginId, original, sourceName, key, stored)

    internal suspend fun encoded(): ByteArray = ref?.copyBytes() ?: stored?.pending?.bytes() ?: data.toString().toByteArray()
    internal fun summary() = stored?.summary ?: TrackSummary(
        title, artist, album, artwork, artistId, artistArtwork, durationSeconds, trackDetails(data),
    )
    internal fun stage(payloads: ImportPayloads): Song = if (stored != null) this else Song(
        pluginId, null, sourceName, legacyDisambiguator, StoredSong(baseKey, summary(), pending = payloads.append(data.toString().toByteArray())),
    )

    internal companion object {
        fun stored(info: TrackInfo, ref: TrackPayloads.Ref): Song {
            val baseKey = if (info.legacyKey.isBlank()) info.songKey else info.songKey.removeSuffix("#legacy:${info.legacyKey}")
            return Song(info.pluginId, null, info.sourceName, info.legacyKey, StoredSong(baseKey, info.summary, ref))
        }
    }

    val title get() = stored?.summary?.title ?: data.optString("title").ifBlank { "未知歌曲" }
    val artist get() = stored?.summary?.artist ?: data.optString("artist").ifBlank { "未知歌手" }
    internal val artistId get() = stored?.summary?.artistId ?: data.optString("artistId")
    internal val artistArtwork get() = stored?.summary?.artistArtwork ?: data.optString("artistArtwork")
    /* MusicFree's field is artwork, but a few plugins only fill coverImg. */
    val artwork get() = stored?.summary?.artwork ?: data.optString("artwork").ifBlank { data.optString("coverImg") }
    /* Prism MV contract: mvId marks a track, getMvSource resolves it. Some sources in the wild
       emit the same id as mv, so that alias is accepted too. Numeric ids count; "0" means none. */
    val mvId: String get() = extractMvId(displayData.opt("mvId")) ?: extractMvId(displayData.opt("mv")) ?: ""
    val hasMv get() = mvId.isNotBlank()
    val album get() = stored?.summary?.album ?: data.optString("album")
    /* Prism extension, not part of MusicFree: sources that expose a platform pay flag may mark
       an item VIP. It is a hint for the list, never a licence check and never an unlock. */
    val isVip get() = displayData.optBoolean("vip")
    @Transient private var cachedBaseKey: String? = null
    @Transient private var cachedKey: String? = null
    @Transient private var cachedExplicitPlatform: MusicPlatform? = null
    @Transient private var cachedSourceNamePlatform: MusicPlatform? = null

    private val explicitPlatform get() = cachedExplicitPlatform ?: run {
        if (stored == null) detectTrackPlatform(data) else {
            val name = displayData.optString("_detected")
            MusicPlatform.entries.firstOrNull { it.name == name } ?: MusicPlatform.OTHER
        }
    }.also { cachedExplicitPlatform = it }
    private val sourceNamePlatform get() = cachedSourceNamePlatform
        ?: MusicPlatform.identify(sourceName).also { cachedSourceNamePlatform = it }
    val platform get() = explicitPlatform.takeUnless { it == MusicPlatform.OTHER }
        ?: SourcePlatforms.get(pluginId) ?: sourceNamePlatform
    private val labelPlatform get() = explicitPlatform.takeUnless { it == MusicPlatform.OTHER }
        ?: SourcePlatforms.forLabel(pluginId, sourceNamePlatform)
    val sourceLabel get() = when (val detected = labelPlatform) {
        MusicPlatform.OTHER, MusicPlatform.SUBSONIC -> sourceName
            .ifBlank { displayData.optString("platform") }
            .ifBlank { displayData.opt("source") as? String ?: "" }
            .ifBlank { if (detected == MusicPlatform.OTHER) "未知音源" else detected.label }
        else -> detected.label
    }
    internal val baseKey: String get() = stored?.baseKey ?: cachedBaseKey ?: "$pluginId:${itemIdentity(data) { missingSongId(data.toString()) }}".also { cachedBaseKey = it }
    val key: String get() = cachedKey ?: formatItemKey(baseKey, legacyDisambiguator).also { cachedKey = it }
    /* MusicFree's IMusicItem.duration is seconds. A few plugins hand back milliseconds
       instead; anything past 10 hours is certainly ms, so treat it as such. */
    internal val durationSeconds get() = stored?.summary?.durationSeconds ?: data.optDouble("duration", 0.0).let {
        when {
            !it.isFinite() -> 0.0
            it > 36_000 -> it / 1000
            else -> it
        }
    }
    internal val hasLiveDuration get() = durationSeconds < 0
    internal val hasDurationLabel get() = durationSeconds != 0.0
    val durationLabel: String get() {
        if (hasLiveDuration) return "直播"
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
    internal val baseKey get() = "$pluginId:$kind:${itemIdentity(data) { title }}"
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

/** One writer and one published snapshot across Activity recreation. */
object AppLibrary {
    private var instance: MusicLibrary? = null

    fun get(context: Context): MusicLibrary = synchronized(this) {
        instance ?: MusicLibrary(context.applicationContext, coldStart = true).also { instance = it }
    }

    internal fun resetForTesting() = synchronized(this) {
        instance?.close()
        instance = null
    }
}

/** MusicFree's original item JSON must survive storage because plugins may add their own fields. */
class MusicLibrary(private val context: Context, coldStart: Boolean = false) {
    private var store = LibraryStore(context)
    private val mutex = Mutex()
    // AppLibrary is constructed on the startup IO dispatcher. Do not publish an empty library
    // while an upgrade is pending: playback and remote commands can write immediately.
    private val mutable = MutableStateFlow(try {
        runBlocking(Dispatchers.IO) {
            if (coldStart) RestoreJournal.beforeFirstRead(context)
            store.open(coldStart)
        }
    } catch (e: Exception) {
        LibraryState(error = "曲库读取失败，已停止写入：${e.message}")
    })
    val state: StateFlow<LibraryState> = mutable

    internal fun close() = store.close()

    private suspend fun change(transform: (LibraryState) -> LibraryState) = mutex.withLock {
        val old = mutable.value
        check(old.error == null) { old.error ?: "曲库读取失败" }
        withContext(Dispatchers.IO) {
            val next = transform(old)
            if (next != old) withContext(NonCancellable) {
                mutable.value = store.commit(old, next)
            }
        }
    }

    internal suspend fun snapshotForBackup(): LibraryState = mutex.withLock {
        val snapshot = mutable.value
        check(snapshot.error == null) { snapshot.error ?: "曲库数据读取失败，无法导出备份" }
        snapshot
    }

    // Select the recovery target before publishing the journal. After a process death
    // recovery must be able to read the commit token even if the original DB is corrupt.
    internal suspend fun prepareRestore() = mutex.withLock {
        if (store.damaged) {
            store.close()
            LibraryDatabase.selectFreshDatabase(context)
            store = LibraryStore(context)
        }
    }

    internal suspend fun restoreBackup(next: LibraryState, token: String? = null, afterWrite: suspend () -> Unit) = mutex.withLock {
        mutable.value = store.replace(mutable.value, next, token, afterWrite)
    }

    suspend fun toggleFavorite(song: Song) = change { state ->
        state.copy(favorites = if (state.favorites.any { it.key == song.key }) state.favorites.filterNot { it.key == song.key } else state.favorites + song)
    }

    private fun LibraryState.withRecent(song: Song) =
        copy(recent = (listOf(song) + recent.filterNot { it.key == song.key }).take(500))

    suspend fun record(song: Song) = change { it.withRecent(song) }

    // A qualified play updates both lists in the same Room transaction.
    suspend fun recordListen(song: Song, now: Long) = change { state ->
        val retained = state.listens.mapNotNull { track ->
            val days = track.days.filterKeys { it in (now / DAY_MS - 27)..(now / DAY_MS) }
            when {
                days.isEmpty() -> null
                days.size == track.days.size -> track
                else -> track.copy(days = days)
            }
        }
        val previous = retained.firstOrNull { it.song.key == song.key }
        state.withRecent(song).copy(listens = retained.filterNot { it.song.key == song.key } +
            ListenedTrack(song, previous?.days.orEmpty() + (now / DAY_MS to ((previous?.days?.get(now / DAY_MS) ?: 0) + 1)), now))
    }

    suspend fun removeRecent(song: Song) = change { state ->
        state.copy(recent = state.recent.filterNot { it.key == song.key })
    }
    suspend fun toggleSubject(subject: SavedSubject) = change { state ->
        state.copy(subjects = if (state.subjects.any { it.key == subject.key }) state.subjects.filterNot { it.key == subject.key } else listOf(subject) + state.subjects)
    }
    // Batch removals are committed in one transaction, even across SQLite bind batches.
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
            if (playlist.id != playlistId) playlist else if (songs.size == 1) {
                val song = songs.single()
                if (playlist.songs.any { it.key == song.key }) playlist else playlist.copy(songs = playlist.songs + song)
            } else {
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
        val name: String,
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
        val document = document(context, library, plugins, includeCredentials)
        return withContext(Dispatchers.IO) { document.header.put("library", document.library.toBackupJson()) }
    }

    internal suspend fun document(
        context: Context,
        library: MusicLibrary,
        plugins: Plugins,
        includeCredentials: Boolean,
    ): LibraryDocument {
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
        val exportedPluginsRoot = plugins.backupRoot(includeCredentials)
        val header = JSONObject()
            .put("app", "PrismAura")
            .put("format", 1)
            .put("exportedAt", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(Date()))
            .put("plugins", exportedPluginsRoot)
            .put("preferences", preferences)
        return LibraryDocument(header, library.snapshotForBackup())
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

    suspend fun apply(context: Context, library: MusicLibrary, plugins: Plugins, root: JSONObject) =
        apply(context, library, plugins, LibraryDocument(root, decodeLibrary(root.getJSONObject("library"))))

    internal suspend fun apply(context: Context, library: MusicLibrary, plugins: Plugins, document: LibraryDocument) =
        document.use { applyDocument(context, library, plugins, it) }

    private suspend fun applyDocument(context: Context, library: MusicLibrary, plugins: Plugins, document: LibraryDocument) {
        val root = document.header
        require(root.optString("app") == "PrismAura") { "这不是 PrismAura 的备份文件" }
        require(root.optInt("format", 0) in 1..1) { "备份格式版本不受支持" }
        val pluginRoot = root.getJSONObject("plugins")
        val nextLibrary = document.library
        val nextPlugins = plugins.parseBackup(pluginRoot)
        val preferences = root.optJSONObject("preferences") ?: JSONObject()
        val changes = mutableListOf<PreferenceChange>()
        prefFiles.forEach { name ->
            if (!preferences.has(name)) {
                if (name in clearWhenAbsentPrefFiles) {
                    changes += PreferenceChange(name, context.getSharedPreferences(name, Context.MODE_PRIVATE), emptyMap())
                }
                return@forEach
            }
            val values = preferences.optJSONObject(name) ?: return@forEach
            val entries = AppPreferences.sanitizeBackupPreferences(name, values)
            changes += PreferenceChange(name, context.getSharedPreferences(name, Context.MODE_PRIVATE), entries)
        }
        if (preferences.has(MV_PROGRESS_PREFS)) {
            preferences.optJSONObject(MV_PROGRESS_PREFS)?.let { values ->
                val entries = AppPreferences.sanitizeBackupPreferences(MV_PROGRESS_PREFS, values)
                changes += PreferenceChange(
                    name = MV_PROGRESS_PREFS,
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
                    name = AppUpdates.prefsName(),
                    prefs = context.getSharedPreferences(AppUpdates.prefsName(), Context.MODE_PRIVATE),
                    entries = entries,
                    managedKeys = setOf(AppUpdates.REMIND_PREFERENCE),
                )
            }
        }
        withContext(Dispatchers.IO + NonCancellable) {
            // Keep the plugin rollback available until the database has actually committed.
            library.prepareRestore()
            val journal = RestoreJournal(context)
            plugins.restoreBackup(nextPlugins, journal, changes.associate { it.name to it.prefs }) {
                val previous = mutableListOf<Pair<SharedPreferences, Map<String, *>>>()
                try {
                    library.restoreBackup(nextLibrary, journal.token) {
                        for (change in changes) {
                            previous += change.prefs to HashMap(change.prefs.all)
                            if (change.managedKeys == null) {
                                writePreferences(change.prefs, change.entries)
                            } else {
                                mergePreferences(change.prefs, change.entries, change.managedKeys)
                            }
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
