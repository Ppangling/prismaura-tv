package tv.prism.sources

import org.json.JSONObject

internal data class PagedMergeResult<T>(
    val items: List<T>,
    val added: List<T>,
    val hasMore: Boolean,
)

internal fun jsonPagedItemKey(item: JSONObject, fallbackTitle: Boolean = true): String {
    val id = item.optString("id").trim()
    if (id.isNotEmpty()) return id
    if (!fallbackTitle) return ""
    return item.optString("title").trim().ifBlank { item.optString("name").trim() }
}

/**
 * Deduplicates an incoming page against [existing] (when [append] is true) and within itself,
 * applies an optional [maxItems] cap, and stops pagination when an append page yields no new items.
 */
internal fun <T> mergePagedItems(
    existing: List<T>,
    incoming: List<T>,
    append: Boolean,
    upstreamHasMore: Boolean,
    keyOf: (T) -> String,
    maxItems: Int = Int.MAX_VALUE,
): PagedMergeResult<T> {
    val base = if (append) existing else emptyList()
    val remaining = (maxItems.coerceAtLeast(0) - base.size).coerceAtLeast(0)
    val seen = base.mapTo(HashSet(base.size + incoming.size)) { keyOf(it) }.apply { remove("") }
    val added = if (remaining == 0) {
        emptyList()
    } else {
        incoming.filter { item ->
            val key = keyOf(item)
            key.isEmpty() || seen.add(key)
        }.take(remaining)
    }
    val merged = if (added.isEmpty()) base else base + added
    val hasMore = upstreamHasMore && merged.size < maxItems && (!append || added.isNotEmpty())
    return PagedMergeResult(items = merged, added = added, hasMore = hasMore)
}
