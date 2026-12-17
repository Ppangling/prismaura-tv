package tv.prism.library

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import org.json.JSONObject

/**
 * Lightweight per-collection (playlist / album / remote sheet) playback cursor store.
 *
 * - Stores only the last played song identity + index + position per collectionId (capped at 64 collections).
 * - Resolves safely across track deletions, reorders, and duplicate tracks without making network calls.
 * - Never auto-resumes on page entry; UI only offers an explicit "继续播放 · 第 N 首" action when a valid
 *   non-first track cursor exists.
 */
data class CollectionProgress(
    val songKey: String,
    val index: Int,
    val positionMs: Long = 0L,
    val updatedAtMs: Long = 0L,
)

internal class CollectionProgressStore private constructor(
    private val prefs: android.content.SharedPreferences?,
) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
    )

    private val lock = Any()
    private val entries = LinkedHashMap<String, CollectionProgress>()

    /** Observable state counter so Compose detail headers re-evaluate when progress updates. */
    var revision by mutableIntStateOf(0)
        private set

    init {
        loadFromPrefs()
    }

    private fun loadFromPrefs() {
        val raw = prefs?.getString(KEY_ENTRIES, null).orEmpty()
        if (raw.isBlank()) return
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return
        synchronized(lock) {
            entries.clear()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val id = keys.next().trim()
                val item = obj.optJSONObject(id) ?: continue
                val songKey = item.optString("songKey").trim()
                val index = item.optInt("index", -1)
                if (id.isNotEmpty() && songKey.isNotEmpty() && index >= 0) {
                    entries[id] = CollectionProgress(
                        songKey = songKey,
                        index = index,
                        positionMs = item.optLong("positionMs", 0L).coerceAtLeast(0L),
                        updatedAtMs = item.optLong("updatedAtMs", 0L).coerceAtLeast(0L),
                    )
                }
            }
        }
    }

    fun record(collectionId: String, songKey: String, index: Int, positionMs: Long = 0L) {
        val cleanId = collectionId.trim()
        val cleanKey = songKey.trim()
        if (cleanId.isEmpty() || cleanKey.isEmpty() || index < 0) return
        val next = CollectionProgress(
            songKey = cleanKey,
            index = index,
            positionMs = positionMs.coerceAtLeast(0L),
            updatedAtMs = System.currentTimeMillis(),
        )
        val serialized = synchronized(lock) {
            val prev = entries[cleanId]
            if (prev != null && prev.songKey == next.songKey && prev.index == next.index) {
                return
            }
            entries.remove(cleanId)
            entries[cleanId] = next
            while (entries.size > MAX_COLLECTIONS) {
                val oldestKey = entries.entries.minByOrNull { it.value.updatedAtMs }?.key ?: break
                entries.remove(oldestKey)
            }
            toJsonLocked().toString()
        }
        prefs?.edit { putString(KEY_ENTRIES, serialized) }
        revision++
    }

    /**
     * Resolves a safe resumable track index for [collectionId] within [songs]:
     * - Requires at least 3 tracks and a saved target beyond track #0 (index > 0).
     * - Prefers exact (index, songKey) match so duplicate songs resume at the exact occurrence.
     * - Falls back to first matching songKey after playlist reordering.
     * - Returns null if the saved song was removed from the collection.
     */
    fun resolveIndex(collectionId: String, songs: List<Song>): Int? {
        val cleanId = collectionId.trim()
        if (cleanId.isEmpty() || songs.size < MIN_COLLECTION_SIZE) return null
        val saved = synchronized(lock) { entries[cleanId] } ?: return null
        val exact = saved.index.takeIf { it in songs.indices && songs[it].key == saved.songKey }
        val resolved = exact ?: songs.indexOfFirst { it.key == saved.songKey }.takeIf { it >= 0 }
        return resolved?.takeIf { it > 0 }
    }

    fun remove(collectionId: String) {
        val cleanId = collectionId.trim()
        if (cleanId.isEmpty()) return
        val serialized = synchronized(lock) {
            if (entries.remove(cleanId) == null) return
            toJsonLocked().toString()
        }
        prefs?.edit { putString(KEY_ENTRIES, serialized) }
        revision++
    }

    fun clearAll() {
        synchronized(lock) {
            if (entries.isEmpty()) return
            entries.clear()
        }
        prefs?.edit { remove(KEY_ENTRIES) }
        revision++
    }

    private fun toJsonLocked(): JSONObject = JSONObject().apply {
        entries.forEach { (id, progress) ->
            put(
                id,
                JSONObject()
                    .put("songKey", progress.songKey)
                    .put("index", progress.index)
                    .put("positionMs", progress.positionMs)
                    .put("updatedAtMs", progress.updatedAtMs),
            )
        }
    }

    companion object {
        internal fun inMemoryForTest(): CollectionProgressStore = CollectionProgressStore(prefs = null)
        private const val PREFS_NAME = "collection_progress"
        private const val KEY_ENTRIES = "entries"
        private const val MAX_COLLECTIONS = 64
        private const val MIN_COLLECTION_SIZE = 3
    }
}
