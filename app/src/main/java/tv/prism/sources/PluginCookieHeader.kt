package tv.prism.sources

import okhttp3.Cookie

/**
 * Merges cookies stored in [PluginCookies] for the target URL with an explicit `Cookie` request
 * header supplied by a plugin script (such as `os=pc; appver=2.9.7` or `os=pc; MUSIC_U=`).
 *
 * - Non-empty key/value pairs in [explicitCookie] override same-named entries from [jarCookies]
 *   (so manual user-configured `cookie` variables take precedence over older session cookies).
 * - Empty placeholders in [explicitCookie] (e.g. `MUSIC_U=` when variables are empty after a
 *   Cookie-only QR login) do NOT overwrite non-empty cookies stored in [jarCookies].
 * - Additional cookies in [jarCookies] (from `Set-Cookie` or `@react-native-cookies/cookies`) are
 *   preserved alongside device/flag cookies in [explicitCookie].
 */
internal fun mergePluginCookieHeader(jarCookies: List<Cookie>, explicitCookie: String): String {
    if (jarCookies.isEmpty()) return explicitCookie
    val merged = LinkedHashMap<String, String>()
    for (cookie in jarCookies) {
        if (cookie.name.isNotBlank()) {
            merged[cookie.name] = cookie.value
        }
    }
    val bareTokens = mutableListOf<String>()
    for (rawPart in explicitCookie.split(';')) {
        val part = rawPart.trim()
        if (part.isEmpty()) continue
        val eq = part.indexOf('=')
        if (eq <= 0) {
            bareTokens += part
            continue
        }
        val name = part.substring(0, eq).trim()
        val value = part.substring(eq + 1).trim()
        if (name.isEmpty()) continue
        val existing = merged[name]
        if (value.isNotEmpty() || existing.isNullOrEmpty()) {
            merged[name] = value
        }
    }
    val pairs = buildList(merged.size + bareTokens.size) {
        merged.forEach { (k, v) -> add("$k=$v") }
        addAll(bareTokens)
    }
    return if (pairs.isEmpty()) explicitCookie else pairs.joinToString("; ")
}
