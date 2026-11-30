package tv.prism.playback

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import tv.prism.library.Song
import tv.prism.library.primaryKeys
import tv.prism.sources.Plugin

/**
 * Persistent LRU memory of exact-recording replacement sources (`originalSong.key -> replacement Song`).
 *
 * - Written only after a cross-source replacement (automatic recovery or user-chosen "相同版本")
 *   actually reaches `Player.STATE_READY`.
 * - Read on subsequent plays/preloads so previously broken tracks play straight from the working
 *   source while preserving the original track's queue, favorite, and playlist identity.
 * - Evicted automatically if the pinned source later fails or is disabled/uninstalled, allowing
 *   fresh recovery to bind a new working source.
 */
internal class PinnedSources(private val context: Context) {
    companion object {
        const val PREFS_NAME = "pinned_sources"
        const val MAX_ENTRIES = 500
    }

    private data class Entry(
        val pluginId: String,
        val sourceName: String,
        val primaryKey: List<String>,
        val dataJson: String,
        val songKey: String,
        val pinnedAt: Long,
    )

    private val lock = Any()
    private var loaded = false
    private val entries = LinkedHashMap<String, Entry>(64, 0.75f, false)

    private fun prefs() = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        entries.clear()
        val parsed = mutableListOf<Pair<String, Entry>>()
        prefs().all.forEach { (originalKey, raw) ->
            val text = raw as? String ?: return@forEach
            parseEntry(text)?.takeIf { it.songKey != originalKey }?.let { parsed += originalKey to it }
        }
        parsed.sortBy { it.second.pinnedAt }
        parsed.takeLast(MAX_ENTRIES).forEach { (k, v) -> entries[k] = v }
    }

    private fun parseEntry(raw: String): Entry? = runCatching {
        val obj = JSONObject(raw)
        val pluginId = obj.optString("pluginId").trim()
        val data = obj.optJSONObject("data") ?: return null
        if (pluginId.isBlank() || pluginId == "local") return null
        val sourceName = obj.optString("sourceName")
        val pks = primaryKeys(obj)
        val song = Song(pluginId, data, sourceName, pks)
        Entry(
            pluginId = pluginId,
            sourceName = sourceName,
            primaryKey = pks,
            dataJson = data.toString(),
            songKey = song.key,
            pinnedAt = obj.optLong("pinnedAt", 0L),
        )
    }.getOrNull()

    fun reload() = synchronized(lock) {
        loaded = false
        ensureLoadedLocked()
    }

    fun resolve(original: Song, plugins: List<Plugin>): Song? {
        if (original.pluginId == "local") return null
        val entry = synchronized(lock) {
            ensureLoadedLocked()
            entries[original.key]
        } ?: return null
        val owner = plugins.firstOrNull {
            it.id == entry.pluginId && it.enabled && it.capabilities.has("media")
        } ?: return null
        val data = runCatching { JSONObject(entry.dataJson) }.getOrNull() ?: return null
        val pks = primaryKeys(owner.metadata).ifEmpty { entry.primaryKey }
        val resolved = Song(
            pluginId = owner.id,
            data = data,
            sourceName = entry.sourceName.ifBlank { owner.displayName },
            primaryKey = pks,
        )
        return resolved.takeIf { it.key != original.key }
    }

    fun isPinnedTo(originalKey: String, candidateKey: String): Boolean = synchronized(lock) {
        ensureLoadedLocked()
        entries[originalKey]?.songKey == candidateKey
    }

    fun pin(originalKey: String, replacement: Song, nowMs: Long = System.currentTimeMillis()) {
        if (originalKey.isBlank() || replacement.pluginId == "local" || replacement.key == originalKey) {
            unpin(originalKey)
            return
        }
        val entry = Entry(
            pluginId = replacement.pluginId,
            sourceName = replacement.sourceName,
            primaryKey = replacement.primaryKey,
            dataJson = replacement.data.toString(),
            songKey = replacement.key,
            pinnedAt = nowMs,
        )
        val serialized = JSONObject()
            .put("pluginId", entry.pluginId)
            .put("sourceName", entry.sourceName)
            .put("primaryKey", JSONArray(entry.primaryKey))
            .put("data", JSONObject(entry.dataJson))
            .put("pinnedAt", entry.pinnedAt)
            .toString()
        val evicted = mutableListOf<String>()
        synchronized(lock) {
            ensureLoadedLocked()
            entries.remove(originalKey)
            entries[originalKey] = entry
            while (entries.size > MAX_ENTRIES) {
                val eldest = entries.entries.firstOrNull()?.key ?: break
                entries.remove(eldest)
                evicted += eldest
            }
        }
        prefs().edit().apply {
            evicted.forEach(::remove)
            putString(originalKey, serialized)
        }.apply()
    }

    fun unpin(originalKey: String): Boolean {
        if (originalKey.isBlank()) return false
        val removed = synchronized(lock) {
            ensureLoadedLocked()
            entries.remove(originalKey) != null
        }
        if (removed || prefs().contains(originalKey)) {
            prefs().edit().remove(originalKey).apply()
        }
        return removed
    }
}
