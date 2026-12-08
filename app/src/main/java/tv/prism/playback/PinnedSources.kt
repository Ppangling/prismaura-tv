package tv.prism.playback

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import tv.prism.library.Song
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
        private const val COMPOSITE_MARKER = ":composite:"
    }

    private data class Entry(
        val pluginId: String,
        val sourceName: String,
        val dataJson: String,
        val songKey: String,
        val pinnedAt: Long,
    )

    private data class LegacyCompositeMatcher(
        val pluginId: String,
        val pairs: List<Pair<String, Any?>>,
    ) {
        fun matches(song: Song): Boolean {
            if (song.pluginId != pluginId) return false
            return pairs.all { (field, expected) ->
                val actual = song.data.opt(field)
                if (expected == null || expected == JSONObject.NULL) {
                    actual == null || actual == JSONObject.NULL
                } else {
                    actual != null && actual != JSONObject.NULL && actual.toString() == expected.toString()
                }
            }
        }
    }

    private val lock = Any()
    private var loaded = false
    private val entries = LinkedHashMap<String, Entry>(64, 0.75f, true)
    private val legacyStorageKeys = mutableMapOf<String, MutableSet<String>>()
    private val legacyCompositeMatchers = mutableMapOf<String, LegacyCompositeMatcher>()
    private val legacyKeyAliases = mutableMapOf<String, String>()

    private fun prefs() = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun serializeEntry(entry: Entry): String = JSONObject()
        .put("pluginId", entry.pluginId)
        .put("sourceName", entry.sourceName)
        .put("data", JSONObject(entry.dataJson))
        .put("pinnedAt", entry.pinnedAt)
        .toString()

    private fun parseLegacyCompositeKey(rawKey: String): Pair<String, List<Pair<String, Any?>>>? {
        val markerIndex = rawKey.indexOf(COMPOSITE_MARKER)
        if (markerIndex <= 0) return null
        val pluginId = rawKey.substring(0, markerIndex)
        val payload = rawKey.substring(markerIndex + COMPOSITE_MARKER.length)
        return runCatching {
            val array = JSONArray(payload)
            val pairs = (0 until array.length()).mapNotNull { i ->
                val pair = array.optJSONArray(i)?.takeIf { it.length() >= 2 } ?: return@mapNotNull null
                val field = (pair.opt(0) as? String)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val value = pair.opt(1)
                field to (if (value == JSONObject.NULL) null else value)
            }
            if (pairs.isEmpty()) null else pluginId to pairs
        }.getOrNull()
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        entries.clear()
        legacyStorageKeys.clear()
        legacyCompositeMatchers.clear()
        legacyKeyAliases.clear()
        val parsed = mutableListOf<Triple<String, Entry, String>>()
        val pendingMatchers = mutableMapOf<String, LegacyCompositeMatcher>()
        prefs().all.forEach { (storageKey, raw) ->
            val text = raw as? String ?: return@forEach
            val entry = parseEntry(text) ?: return@forEach
            val composite = parseLegacyCompositeKey(storageKey)
            val normalizedKey = if (composite != null) {
                val (pluginId, pairs) = composite
                val idValue = pairs.firstOrNull { it.first == "id" }?.second?.toString()?.takeIf { it.isNotBlank() }
                if (idValue != null) {
                    "$pluginId:$idValue"
                } else {
                    pendingMatchers[storageKey] = LegacyCompositeMatcher(pluginId, pairs)
                    storageKey
                }
            } else {
                storageKey
            }
            if (entry.songKey != normalizedKey) {
                parsed += Triple(normalizedKey, entry, storageKey)
            }
        }
        parsed.sortBy { it.second.pinnedAt }
        parsed.takeLast(MAX_ENTRIES).forEach { (normalizedKey, entry, storageKey) ->
            entries[normalizedKey] = entry
            if (storageKey != normalizedKey) {
                legacyStorageKeys.getOrPut(normalizedKey) { mutableSetOf() }.add(storageKey)
            }
            pendingMatchers[normalizedKey]?.let { legacyCompositeMatchers[normalizedKey] = it }
        }
    }

    private fun parseEntry(raw: String): Entry? = runCatching {
        val obj = JSONObject(raw)
        val pluginId = obj.optString("pluginId").trim()
        val data = obj.optJSONObject("data") ?: return null
        if (pluginId.isBlank() || pluginId == "local") return null
        val sourceName = obj.optString("sourceName")
        val song = Song(pluginId, data, sourceName)
        Entry(
            pluginId = pluginId,
            sourceName = sourceName,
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
        val matched = synchronized(lock) {
            ensureLoadedLocked()
            entries.entries.firstOrNull { it.key == original.key }?.let { it.key to it.value } ?: run {
                val matchedLegacyKey = legacyCompositeMatchers.entries
                    .firstOrNull { (key, matcher) -> key in entries && matcher.matches(original) }
                    ?.key
                if (matchedLegacyKey != null) {
                    legacyKeyAliases[original.key] = matchedLegacyKey
                    entries.entries.firstOrNull { it.key == matchedLegacyKey }?.let { matchedLegacyKey to it.value }
                } else null
            }
        } ?: return null
        val (storageKey, entry) = matched
        val owner = plugins.firstOrNull {
            it.id == entry.pluginId && it.enabled && it.capabilities.has("media")
        } ?: return null
        val data = runCatching { JSONObject(entry.dataJson) }.getOrNull() ?: return null
        val resolved = Song(
            pluginId = owner.id,
            data = data,
            sourceName = entry.sourceName.ifBlank { owner.displayName },
        )
        if (resolved.key == original.key) return null
        val nowMs = System.currentTimeMillis()
        var persisted: String? = null
        synchronized(lock) {
            // Touch via entries[storageKey] to promote in access-order LinkedHashMap even within 1ms.
            val current = entries[storageKey]
            if (current === entry && nowMs > current.pinnedAt) {
                val refreshed = current.copy(pinnedAt = nowMs)
                entries[storageKey] = refreshed
                persisted = serializeEntry(refreshed)
            }
        }
        persisted?.let { prefs().edit().putString(storageKey, it).apply() }
        return resolved
    }

    fun isPinnedTo(originalKey: String, candidateKey: String): Boolean = synchronized(lock) {
        ensureLoadedLocked()
        val lookupKey = if (entries.containsKey(originalKey)) originalKey else legacyKeyAliases[originalKey]
        val entry = lookupKey?.let { key -> entries.entries.firstOrNull { it.key == key }?.value }
        entry?.songKey == candidateKey
    }

    /** Count of active pinned tracks per replacement `pluginId`, used to prioritize proven working sources. */
    fun pluginCounts(): Map<String, Int> = synchronized(lock) {
        ensureLoadedLocked()
        val counts = HashMap<String, Int>()
        entries.values.forEach { entry ->
            counts[entry.pluginId] = (counts[entry.pluginId] ?: 0) + 1
        }
        counts
    }

    fun pin(originalKey: String, replacement: Song, nowMs: Long = System.currentTimeMillis()) {
        if (originalKey.isBlank() || replacement.pluginId == "local" || replacement.key == originalKey) {
            unpin(originalKey)
            return
        }
        val entry = Entry(
            pluginId = replacement.pluginId,
            sourceName = replacement.sourceName,
            dataJson = replacement.data.toString(),
            songKey = replacement.key,
            pinnedAt = nowMs,
        )
        val serialized = serializeEntry(entry)
        val removedFromPrefs = mutableListOf<String>()
        synchronized(lock) {
            ensureLoadedLocked()
            entries.remove(originalKey)
            legacyStorageKeys.remove(originalKey)?.let(removedFromPrefs::addAll)
            legacyKeyAliases.remove(originalKey)?.let { aliased ->
                entries.remove(aliased)
                legacyCompositeMatchers.remove(aliased)
                removedFromPrefs += aliased
            }
            entries[originalKey] = entry
            while (entries.size > MAX_ENTRIES) {
                val eldest = entries.entries.firstOrNull()?.key ?: break
                entries.remove(eldest)
                legacyCompositeMatchers.remove(eldest)
                legacyStorageKeys.remove(eldest)?.let(removedFromPrefs::addAll)
                removedFromPrefs += eldest
            }
        }
        prefs().edit().apply {
            removedFromPrefs.distinct().forEach(::remove)
            putString(originalKey, serialized)
        }.apply()
    }

    fun unpin(originalKey: String): Boolean {
        if (originalKey.isBlank()) return false
        val removedFromPrefs = mutableListOf<String>()
        val removed = synchronized(lock) {
            ensureLoadedLocked()
            var any = entries.remove(originalKey) != null
            legacyCompositeMatchers.remove(originalKey)
            legacyStorageKeys.remove(originalKey)?.let {
                removedFromPrefs.addAll(it)
                any = true
            }
            legacyKeyAliases.remove(originalKey)?.let { aliased ->
                if (entries.remove(aliased) != null) any = true
                legacyCompositeMatchers.remove(aliased)
                removedFromPrefs += aliased
            }
            any
        }
        val toRemove = (removedFromPrefs + originalKey).distinct()
        if (removed || toRemove.any { prefs().contains(it) }) {
            prefs().edit().apply {
                toRemove.forEach(::remove)
            }.apply()
        }
        return removed
    }
}
