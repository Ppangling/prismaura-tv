package tv.prism.sources

import java.util.Locale

/**
 * Best-effort high-resolution artwork upgrade for large display surfaces (player sleeve,
 * immersion companion, ambient gallery, detail hero).
 *
 * Why this lives in the `sources` compatibility layer instead of UI widgets:
 * - The MusicFree plugin protocol defines a single `artwork` field per item and does not
 *   expose host form-factor info to plugins. Many community plugins written for compact
 *   mobile views return tiny thumbnails (e.g. Kuwo search returns 120×120, QQ returns
 *   300×300), and users' saved `music-library.json` already persists those URLs.
 * - Asking every community plugin author to maintain TV-specific branches is unrealistic,
 *   yet stretching 120px art onto a 1080p/4K TV sleeve looks severely blurry.
 *
 * Strict boundaries:
 * - Does NOT replace the plugin contract: `docs/PLUGIN_API.md` still encourages plugins
 *   to return ≥500px artwork directly (list views downsample thumbnails automatically).
 * - Only rewrite CDNs verified to return HTTP 4xx when a larger variant is missing
 *   (Kuwo, QQ, Netease). CDNs that return HTTP 200 default placeholders (e.g. Kugou)
 *   are intentionally excluded because `onError` fallback cannot detect a 200 placeholder.
 * - Callers MUST only apply this to large surfaces (`sampleSize == null`) and MUST fall
 *   back to the original URL automatically if the upgraded asset fails to load.
 * - Isolated in one compatibility file so UI layers stay decoupled from CDN URL schemes
 *   and this fallback can be tuned or removed cleanly at any time.
 */
internal object ArtworkUrls {
    private val KUWO_SMALL = Regex("(/star/(?:albumcover|starheads)/)(?:70|120|240|300)(/)", RegexOption.IGNORE_CASE)
    private val QQ_SMALL = Regex("(T00[12]R)(90|150|180|300|500)x\\2(M000)", RegexOption.IGNORE_CASE)
    private val NETEASE_PARAM = Regex("([?&]param=)(\\d+)y(\\d+)", RegexOption.IGNORE_CASE)

    /** Returns an upgraded high-res URL for known thumbnail patterns, or `null` when unchanged. */
    fun highResOrNull(url: String): String? {
        val trimmed = url.trim()
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) return null
        val host = trimmed.substringAfter("://").substringBefore('/').substringBefore('?').lowercase(Locale.ROOT)
        val upgraded = when {
            host.endsWith(".kuwo.cn") || host == "kuwo.cn" ->
                KUWO_SMALL.find(trimmed)?.let { m ->
                    trimmed.replaceRange(m.range, "${m.groupValues[1]}500${m.groupValues[2]}")
                } ?: trimmed
            host == "y.gtimg.cn" || host == "y.qq.com" || host.endsWith(".gtimg.cn") ->
                QQ_SMALL.find(trimmed)?.let { m ->
                    trimmed.replaceRange(m.range, "${m.groupValues[1]}800x800${m.groupValues[3]}")
                } ?: trimmed
            host.endsWith(".music.126.net") ->
                NETEASE_PARAM.find(trimmed)?.let { m ->
                    val w = m.groupValues[2].toIntOrNull()
                    val h = m.groupValues[3].toIntOrNull()
                    if (w != null && h != null && maxOf(w, h) < 800) {
                        trimmed.replaceRange(m.range, "${m.groupValues[1]}800y800")
                    } else trimmed
                } ?: trimmed
            else -> trimmed
        }
        return upgraded.takeIf { it != trimmed }
    }
}
