package tv.prism.ui.home

import java.util.Locale

internal data class HeroTitleParts(
    val mainTitle: String,
    val versionTag: String? = null,
    val versionNote: String? = null,
)

private val TRAILING_BRACKET_RE = Regex(
    """^(.*?)[\s·\-—\u3000]*(?:\(([^()]+)\)|（([^（）]+)）|\[([^\[\]]+)]|【([^【】]+)】)\s*$""",
)

private val TRAILING_PLAIN_VERSION_RE = Regex(
    """^(.*?)[\s·\-—\u3000]+(Live(?:版|\s*Ver(?:sion)?\.?)?|Unplugged(?:版)?|Acoustic(?:版|\s*Ver(?:sion)?\.?)?|现场版?|不插电版?)\s*$""",
    RegexOption.IGNORE_CASE,
)

private val LIVE_TOKEN_RE = Regex(
    """(?<![A-Za-z])live(?![A-Za-z])(?:版|\s*ver(?:sion)?\.?)?""",
    RegexOption.IGNORE_CASE,
)

private val UNPLUGGED_TOKEN_RE = Regex(
    """(?<![A-Za-z])unplugged(?![A-Za-z])(?:版|\s*ver(?:sion)?\.?)?""",
    RegexOption.IGNORE_CASE,
)

private val ACOUSTIC_TOKEN_RE = Regex(
    """(?<![A-Za-z])acoustic(?![A-Za-z])(?:版|\s*ver(?:sion)?\.?)?""",
    RegexOption.IGNORE_CASE,
)

private val LIVE_CN_TOKEN_RE = Regex("""现场版?""")
private val UNPLUGGED_CN_TOKEN_RE = Regex("""不插电版?""")
private val REDUNDANT_CONNECTOR_PREFIX_RE = Regex("""^(?:at|in|from|on|@)\s+""", RegexOption.IGNORE_CASE)
private val REDUNDANT_VERSION_SUFFIX_RE = Regex("""^(?:ver(?:sion)?\.?|版|音源)$""", RegexOption.IGNORE_CASE)

/**
 * Splits a trailing live/unplugged/acoustic qualifier from [rawTitle] so hero headings can style
 * the short version tag in warm italic serif while preserving any concert/venue details in
 * [HeroTitleParts.versionNote].
 *
 * Supports ASCII and CJK parentheses/brackets (`()`, `（）`, `[]`, `【】`), short plain suffixes
 * (`微风细雨 Live`), and descriptive concert brackets (`富士山下 (DUO陈奕迅2010演唱会 Live)`).
 */
internal fun splitHeroTitleVersionTag(rawTitle: String, isLiveStream: Boolean = false): HeroTitleParts {
    val trimmed = rawTitle.trim()
    // A station name can end in "Live" without describing a concert recording.
    if (isLiveStream || trimmed.isEmpty()) return HeroTitleParts(trimmed)

    TRAILING_BRACKET_RE.matchEntire(trimmed)?.let { match ->
        val main = match.groupValues[1].trimEnd(' ', '·', '-', '—', '\u3000')
        val inner = (2..5).firstNotNullOfOrNull { idx -> match.groupValues[idx].takeIf { it.isNotEmpty() } }?.trim()
        if (main.isNotEmpty() && !inner.isNullOrEmpty()) {
            parseVersionBracketInner(inner)?.let { (tag, note) ->
                return HeroTitleParts(mainTitle = main, versionTag = tag, versionNote = note)
            }
        }
    }

    TRAILING_PLAIN_VERSION_RE.matchEntire(trimmed)?.let { match ->
        val main = match.groupValues[1].trimEnd(' ', '·', '-', '—', '\u3000')
        val rawTag = match.groupValues[2].trim()
        if (main.isNotEmpty() && rawTag.isNotEmpty()) {
            return HeroTitleParts(mainTitle = main, versionTag = normalizeShortVersionTag(rawTag))
        }
    }

    return HeroTitleParts(trimmed)
}

private fun parseVersionBracketInner(inner: String): Pair<String, String?>? {
    val (tag, matchedRegex) = when {
        LIVE_TOKEN_RE.containsMatchIn(inner) -> "Live" to LIVE_TOKEN_RE
        UNPLUGGED_TOKEN_RE.containsMatchIn(inner) -> "Unplugged" to UNPLUGGED_TOKEN_RE
        ACOUSTIC_TOKEN_RE.containsMatchIn(inner) -> "Acoustic" to ACOUSTIC_TOKEN_RE
        UNPLUGGED_CN_TOKEN_RE.containsMatchIn(inner) -> "不插电" to UNPLUGGED_CN_TOKEN_RE
        LIVE_CN_TOKEN_RE.containsMatchIn(inner) -> {
            val found = LIVE_CN_TOKEN_RE.find(inner)?.value ?: "现场"
            val label = if (found == "现场版" && inner.trim() == "现场版") "现场版" else "现场"
            label to LIVE_CN_TOKEN_RE
        }
        else -> return null
    }

    var remainder = matchedRegex.replace(inner, " ")
    if (tag == "Live") {
        // Deduplicate mixed forms like "(Live 现场版)" so note stays empty instead of "现场版".
        remainder = LIVE_CN_TOKEN_RE.replace(remainder, " ")
    }
    remainder = remainder
        .replace(Regex("""\s+"""), " ")
        .trim(' ', '·', '-', '—', ':', '：', '/', '|', '、', ',', '，', '\u3000')
        .replace(REDUNDANT_CONNECTOR_PREFIX_RE, "")
        .trim(' ', '·', '-', '—', ':', '：', '/', '|', '、', ',', '，', '\u3000')

    val note = remainder.takeIf { it.isNotEmpty() && !REDUNDANT_VERSION_SUFFIX_RE.matches(it) }
    return tag to note
}

private fun normalizeShortVersionTag(rawTag: String): String {
    val lower = rawTag.lowercase(Locale.ROOT)
    return when {
        lower.startsWith("live") -> "Live"
        lower.startsWith("unplugged") -> "Unplugged"
        lower.startsWith("acoustic") -> "Acoustic"
        rawTag.startsWith("不插电") -> "不插电"
        else -> rawTag
    }
}
