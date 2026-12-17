package tv.prism.catalog

import org.json.JSONObject
import tv.prism.library.SavedSubject

/**
 * Lightweight, zero-network local cache for reusing already-fetched artist metadata
 * (avatar / artwork and description) strictly by exact `(pluginId, artistId)` identity.
 *
 * Guarantees:
 * - Never matches by artist name (requires non-blank `pluginId` and `id`).
 * - Never reuses across different plugins/sources.
 * - Prefers persisted library favorites and recent artists over the bounded in-memory session cache.
 * - Only fills missing/invalid fields on the incoming item without overwriting existing valid data.
 */
internal class ArtistMetadataCache(
    private val maxEntries: Int = MAX_ENTRIES,
) {
    private val lock = Any()
    private val entries = object : LinkedHashMap<Pair<String, String>, JSONObject>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, String>, JSONObject>?): Boolean =
            size > maxEntries
    }

    fun remember(
        pluginId: String,
        data: JSONObject,
        isValidDescription: (String) -> Boolean = { it.isNotBlank() },
    ) {
        val cleanPlugin = pluginId.trim()
        val artistId = data.optArtistId()
        if (cleanPlugin.isEmpty() || artistId.isEmpty() || isLikelySongObject(data)) return
        val avatar = data.optArtistAvatar()
        val description = data.optValidArtistDescription(isValidDescription)
        if (avatar.isEmpty() && description.isEmpty()) return

        val key = cleanPlugin to artistId
        synchronized(lock) {
            val merged = entries[key]?.let { JSONObject(it.toString()) } ?: JSONObject().put("id", artistId)
            if (avatar.isNotEmpty()) {
                merged.put("avatar", avatar)
                merged.put("artwork", avatar)
            }
            if (description.isNotEmpty()) {
                merged.put("description", description)
            }
            entries[key] = merged
        }
    }

    fun enrich(
        pluginId: String,
        item: JSONObject,
        savedSubjects: List<SavedSubject>,
        recentArtists: List<SavedSubject>,
        isValidDescription: (String) -> Boolean = { it.isNotBlank() },
    ): JSONObject {
        val cleanPlugin = pluginId.trim()
        val artistId = item.optArtistId()
        if (cleanPlugin.isEmpty() || artistId.isEmpty()) return item

        val needsAvatar = item.optArtistAvatar().isEmpty()
        val needsDescription = item.optValidArtistDescription(isValidDescription).isEmpty()
        if (!needsAvatar && !needsDescription) return item

        var resolvedAvatar = ""
        var resolvedDescription = ""

        fun inspect(candidate: JSONObject?) {
            if (candidate == null || isLikelySongObject(candidate)) return
            if (needsAvatar && resolvedAvatar.isEmpty()) {
                resolvedAvatar = candidate.optArtistAvatar()
            }
            if (needsDescription && resolvedDescription.isEmpty()) {
                resolvedDescription = candidate.optValidArtistDescription(isValidDescription)
            }
        }

        // Priority 1: Saved favorite artists with exact (pluginId, artistId)
        for (subject in savedSubjects) {
            if (subject.kind == "artist" && subject.pluginId == cleanPlugin && subject.data.optArtistId() == artistId) {
                inspect(subject.data)
                if ((!needsAvatar || resolvedAvatar.isNotEmpty()) && (!needsDescription || resolvedDescription.isNotEmpty())) break
            }
        }

        // Priority 2: Recently browsed artists with exact (pluginId, artistId)
        if ((needsAvatar && resolvedAvatar.isEmpty()) || (needsDescription && resolvedDescription.isEmpty())) {
            for (recent in recentArtists) {
                if (recent.kind == "artist" && recent.pluginId == cleanPlugin && recent.data.optArtistId() == artistId) {
                    inspect(recent.data)
                    if ((!needsAvatar || resolvedAvatar.isNotEmpty()) && (!needsDescription || resolvedDescription.isNotEmpty())) break
                }
            }
        }

        // Priority 3: Bounded in-memory session cache (e.g. from earlier artist search results)
        if ((needsAvatar && resolvedAvatar.isEmpty()) || (needsDescription && resolvedDescription.isEmpty())) {
            val cached = synchronized(lock) { entries[cleanPlugin to artistId]?.let { JSONObject(it.toString()) } }
            inspect(cached)
        }

        if (resolvedAvatar.isEmpty() && resolvedDescription.isEmpty()) return item

        val enriched = JSONObject(item.toString())
        if (resolvedAvatar.isNotEmpty()) {
            enriched.put("avatar", resolvedAvatar)
            if (enriched.optString("artwork").isBlank()) {
                enriched.put("artwork", resolvedAvatar)
            }
        }
        if (resolvedDescription.isNotEmpty()) {
            enriched.put("description", resolvedDescription)
        }
        return enriched
    }

    fun removePlugin(pluginId: String) {
        val cleanPlugin = pluginId.trim()
        if (cleanPlugin.isEmpty()) return
        synchronized(lock) {
            val iter = entries.keys.iterator()
            while (iter.hasNext()) {
                if (iter.next().first == cleanPlugin) iter.remove()
            }
        }
    }

    fun clear() {
        synchronized(lock) { entries.clear() }
    }

    private fun JSONObject.optArtistId(): String =
        if (isNull("id")) "" else optString("id").trim()

    private fun JSONObject.optArtistAvatar(): String =
        optString("avatar").trim()
            .ifBlank { optString("artwork").trim() }
            .ifBlank { optString("coverImg").trim() }

    private fun JSONObject.optValidArtistDescription(isValid: (String) -> Boolean): String {
        for (key in DESCRIPTION_KEYS) {
            val candidate = if (isNull(key)) "" else optString(key).trim()
            if (candidate.isNotEmpty() && isValid(candidate)) return candidate
        }
        return ""
    }

    private fun isLikelySongObject(data: JSONObject): Boolean =
        data.optDouble("duration", 0.0) > 0.0 ||
            data.optString("album").isNotBlank() ||
            data.has("qualities") ||
            data.optString("rawLrc").isNotBlank() ||
            data.optString("lrc").isNotBlank() ||
            data.optString("songmid").isNotBlank()

    companion object {
        private const val MAX_ENTRIES = 64
        private val DESCRIPTION_KEYS = arrayOf("description", "intro", "briefDesc", "desc")
    }
}
