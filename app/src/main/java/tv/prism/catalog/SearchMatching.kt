package tv.prism.catalog

import android.icu.text.Transliterator
import android.os.Build
import android.util.LruCache
import androidx.annotation.RequiresApi

internal fun matchesSearchHistory(value: String, query: String): Boolean {
    val q = query.trim().lowercase()
    if (q.isEmpty() || value.lowercase().contains(q)) return true
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
    return runCatching { PinyinMatcher.matches(value, q) }.getOrDefault(false)
}

internal fun warmSearchMatcher() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        runCatching { PinyinMatcher.warm() }
    }
}

@RequiresApi(Build.VERSION_CODES.Q)
private object PinyinMatcher {
    private val transliterator = object : ThreadLocal<Transliterator>() {
        override fun initialValue() = Transliterator.getInstance("Han-Latin; Latin-ASCII; Lower")
    }
    private val cache = LruCache<String, Pair<String, String>>(512)

    fun warm() {
        transliterator.get()
    }

    fun matches(value: String, query: String): Boolean {
        val (full, initials) = synchronized(cache) { cache.get(value) } ?: run {
            val converter = checkNotNull(transliterator.get())
            val fullBuf = StringBuilder(value.length * 3)
            val initBuf = StringBuilder(value.length)
            for (ch in value) {
                val part = converter.transliterate(ch.toString()).trim()
                if (part.isNotEmpty()) {
                    fullBuf.append(part)
                    initBuf.append(part[0])
                }
            }
            (fullBuf.toString() to initBuf.toString()).also { computed ->
                synchronized(cache) { cache.put(value, computed) }
            }
        }
        return full.contains(query) || initials.startsWith(query)
    }
}
