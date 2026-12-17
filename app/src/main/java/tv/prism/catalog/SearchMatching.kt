package tv.prism.catalog

import android.icu.text.Transliterator
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.collection.LruCache
import java.net.URI
import java.text.Collator
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import tv.prism.sources.Plugin

internal data class SearchTextKey(
    val lower: String,
    val fullPinyin: String,
    val initials: String,
) {
    fun matchesNormalized(normalizedQuery: String): Boolean {
        if (normalizedQuery.isEmpty() || lower.contains(normalizedQuery)) return true
        if (fullPinyin.isNotEmpty() && fullPinyin.contains(normalizedQuery)) return true
        if (initials.isNotEmpty() && (fullPinyin.isNotEmpty() || normalizedQuery.any { it in 'a'..'z' }) &&
            initials.startsWith(normalizedQuery)
        ) return true
        return false
    }
}

internal fun buildSearchTextKey(value: String): SearchTextKey {
    val lower = value.lowercase(Locale.ROOT)
    val (full, initials) = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            PinyinMatcher.pinyinKeys(value)
        } else {
            "" to LegacyInitials.initialsOf(value)
        }
    }.getOrDefault("" to "")
    return SearchTextKey(lower = lower, fullPinyin = full, initials = initials)
}

internal fun matchesSearchHistory(value: String, query: String): Boolean {
    val q = query.trim().lowercase(Locale.ROOT)
    if (q.isEmpty() || value.lowercase(Locale.ROOT).contains(q)) return true
    return runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) PinyinMatcher.matches(value, q)
        else LegacyInitials.matches(value, q)
    }.getOrDefault(false)
}

internal fun Plugin.matchesQuickFind(query: String, position: Int): Boolean {
    val trimmedQuery = query.trim()
    if (trimmedQuery.isEmpty() || trimmedQuery.toIntOrNull() == position) return true
    val detected = platform
    val fields = listOf(
        displayName, detected.name, detected.label, metadata.optString("platform"),
        metadata.optString("version"), metadata.optString("author"),
    )
    if (fields.any { matchesSearchHistory(it, trimmedQuery) }) return true
    // 只保留脚本名，避免域名、公共仓库路径和鉴权参数命中整批音源。
    val rawPath = runCatching { URI(url).path }.getOrNull()
        ?: url.substringBefore('?').substringBefore('#').let { cleaned ->
            val schemeIdx = cleaned.indexOf("://")
            if (schemeIdx >= 0) {
                val pathStart = cleaned.indexOf('/', schemeIdx + 3)
                if (pathStart >= 0) cleaned.substring(pathStart) else ""
            } else {
                cleaned
            }
        }
    val file = rawPath.trimEnd('/').substringAfterLast('/')
    val script = if (file.endsWith(".js", ignoreCase = true)) file.dropLast(3) else file
    return script.isNotEmpty() && matchesSearchHistory(script, trimmedQuery)
}

internal fun warmSearchMatcher() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        runCatching { PinyinMatcher.warm() }
    }
}

// 老系统没有 Transliterator。只在系统中文排序确实按拼音排列时推断常用字首字母。
private object LegacyInitials {
    private val collator = Collator.getInstance(Locale.CHINA)
    private const val letters = "abcdefghjklmnopqrstwxyz"
    // 同音字的先后在 Android ICU 和桌面 JVM 上有差异，取每组最靠前的字。
    private val starts = listOf(
        "啊阿", "芭八", "擦", "搭", "蛾饿", "发", "噶", "哈", "击机", "喀", "垃拉", "妈",
        "拿", "哦", "啪", "期七", "然", "撒", "塌", "挖哇", "昔西", "压鸭", "匝",
    ).map { group -> group.map { it.toString() }.minWith(collator) }
    private val supported = starts.zipWithNext().all { (a, b) -> collator.compare(a, b) < 0 } &&
        collator.compare("中", "国") > 0 && collator.compare("阿", "周") < 0
    private val cache = LruCache<Char, Char>(1024)

    private fun initial(ch: Char): Char {
        if (ch !in '\u4E00'..'\u9FFF') return ch.lowercaseChar()
        return cache[ch] ?: synchronized(collator) {
            val index = starts.binarySearch(ch.toString(), collator)
            val result = letters.getOrNull(if (index >= 0) index else -index - 2) ?: ch
            cache.put(ch, result)
            result
        }
    }

    fun initialsOf(value: String): String {
        if (!supported) return ""
        val buf = StringBuilder(value.length)
        for (ch in value) {
            if (!ch.isWhitespace()) buf.append(initial(ch))
        }
        return buf.toString()
    }

    fun matches(value: String, query: String): Boolean {
        if (!supported || query.none { it in 'a'..'z' }) return false
        var i = 0
        for (ch in value) {
            if (ch.isWhitespace()) continue
            if (initial(ch) != query[i]) return false
            if (++i == query.length) return true
        }
        return false
    }
}

@RequiresApi(Build.VERSION_CODES.Q)
private object PinyinMatcher {
    private const val MAX_CHAR_CACHE_SIZE = 16_384
    private val transliteratorLock = Any()
    private val transliterator: Transliterator by lazy {
        Transliterator.getInstance("Han-Latin; Latin-ASCII; Lower")
    }
    // Cache per Unicode character rather than per whole song title/artist string:
    // common CJK characters fit in a few thousand entries and never thrash when scanning large libraries.
    private val charCache = ConcurrentHashMap<Char, String>(4096)

    fun warm() {
        synchronized(transliteratorLock) { transliterator }
    }

    private fun transliterateChar(ch: Char): String {
        if (ch.code < 128) {
            return if (ch.isWhitespace()) "" else ch.lowercaseChar().toString()
        }
        charCache[ch]?.let { return it }
        val part = synchronized(transliteratorLock) {
            charCache[ch]?.let { return it }
            transliterator.transliterate(ch.toString()).trim()
        }
        if (charCache.size < MAX_CHAR_CACHE_SIZE) {
            charCache.putIfAbsent(ch, part)
        }
        return part
    }

    fun pinyinKeys(value: String): Pair<String, String> {
        val fullBuf = StringBuilder(value.length * 3)
        val initBuf = StringBuilder(value.length)
        for (ch in value) {
            val part = transliterateChar(ch)
            if (part.isNotEmpty()) {
                fullBuf.append(part)
                initBuf.append(part[0])
            }
        }
        return fullBuf.toString() to initBuf.toString()
    }

    fun matches(value: String, query: String): Boolean {
        val (full, initials) = pinyinKeys(value)
        return full.contains(query) || initials.startsWith(query)
    }
}
