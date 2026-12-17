package tv.prism.lyrics

import java.util.Locale

enum class LyricDuetRole {
    /** Primary / first singer (left-aligned in wide duet layout). */
    PRIMARY,

    /** Secondary / second singer (right-aligned in wide duet layout). */
    SECONDARY,

    /** Chorus / all singers together (center-aligned in wide duet layout). */
    CHORUS,
}

private val artistSplitRegex = Regex(
    """\s*(?:[/、,&，+×]|\b(?:feat\.?|ft\.?|featuring|and)\b|\s+[xX]\s+|\s+与\s+|\s+和\s+)\s*""",
    RegexOption.IGNORE_CASE,
)
private val inlineSpeakerRegex = Regex("""^([^(（:：\s]{1,12})\s*[:：]\s*(.+)$""")
private val genericVoiceIdRegex = Regex("""^(?:v\d+|\d+)$""", RegexOption.IGNORE_CASE)

private val chorusTokens = setOf("合", "合唱", "齐唱", "男女", "男女合", "男女合唱", "众", "all", "both", "chorus", "duet")
private val genericSoloSpeakerTokens = setOf("男", "女", "男声", "女声", "男唱", "女唱", "男合", "女合")

private data class ParsedSpeakerToken(
    val canonicalKey: String,
    val displayLabel: String,
    val isChorus: Boolean,
)

private class DuetTokenMatcher(artist: String) {
    private val exactArtistMap = mutableMapOf<String, String>()
    private val uniqueFirstCharMap = mutableMapOf<String, String>()

    init {
        val normalizedArtist = artist.replace("&amp;", "&", ignoreCase = true)
        val rawArtists = normalizedArtist.split(artistSplitRegex)
            .map { it.trim().trim('(', ')', '（', '）') }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase(Locale.ROOT) }
        if (rawArtists.size >= 2) {
            val firstCharCounts = mutableMapOf<String, Int>()
            for (name in rawArtists) {
                val lower = name.lowercase(Locale.ROOT)
                exactArtistMap[lower] = name
                val first = name.firstOrNull()
                if (first != null && isCjkChar(first)) {
                    val key = first.toString()
                    firstCharCounts[key] = (firstCharCounts[key] ?: 0) + 1
                }
            }
            for (name in rawArtists) {
                val first = name.firstOrNull()
                if (first != null && isCjkChar(first)) {
                    val key = first.toString()
                    if (firstCharCounts[key] == 1) {
                        uniqueFirstCharMap[key] = key
                    }
                }
            }
        }
    }

    fun match(rawToken: String): ParsedSpeakerToken? {
        val cleaned = rawToken.trim()
            .trim(':', '：', '(', ')', '（', '）', '[', ']', '【', '】', ' ')
        if (cleaned.isEmpty() || cleaned.length > 12) return null
        val lower = cleaned.lowercase(Locale.ROOT)
        if (lower in chorusTokens) {
            return ParsedSpeakerToken(canonicalKey = "__chorus__", displayLabel = "合", isChorus = true)
        }
        if (cleaned in genericSoloSpeakerTokens) {
            val canonical = when {
                cleaned.startsWith("男") -> "男"
                cleaned.startsWith("女") -> "女"
                else -> cleaned
            }
            return ParsedSpeakerToken(canonicalKey = "g:$canonical", displayLabel = canonical, isChorus = false)
        }
        exactArtistMap[lower]?.let { canonicalName ->
            val shortLabel = uniqueFirstCharMap[canonicalName.firstOrNull()?.toString().orEmpty()] ?: canonicalName
            return ParsedSpeakerToken(
                canonicalKey = "a:${canonicalName.lowercase(Locale.ROOT)}",
                displayLabel = shortLabel,
                isChorus = false,
            )
        }
        uniqueFirstCharMap[cleaned]?.let { firstChar ->
            val fullOwner = exactArtistMap.values.firstOrNull { it.startsWith(firstChar) } ?: firstChar
            return ParsedSpeakerToken(
                canonicalKey = "a:${fullOwner.lowercase(Locale.ROOT)}",
                displayLabel = firstChar,
                isChorus = false,
            )
        }
        return null
    }
}

private fun isCjkChar(ch: Char): Boolean {
    val block = Character.UnicodeBlock.of(ch)
    return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
        block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A ||
        block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS
}

/**
 * Annotates duet / multi-singer tracks with spatial alignment roles ([LyricDuetRole]) and subtle
 * turn-start [LyricLine.speakerLabel] markers, folding standalone LRC speaker-tag lines (such as
 * Kuwo's single-character `卢` / `王` / `合` cue rows) onto the following lyric line.
 *
 * Strictly conservative: ordinary solo tracks are returned untouched.
 */
internal fun List<LyricLine>.withDuetAnnotations(artist: String): List<LyricLine> {
    if (size < 2) return this

    // Path 1: Structured lyrics carrying explicit multi-voice metadata (MusicFree#706 / TTML).
    // When every line shares a single uniform voice (e.g. "v1"), fall through to Path 2 so inline
    // or standalone speaker markers can still be recognized.
    if (any { !it.voice.isNullOrBlank() }) {
        annotateStructuredVoices()?.let { return it }
    }

    // Path 2: LRC / plain lyrics with standalone speaker cue lines or inline `男：/卢：` prefixes.
    val matcher = DuetTokenMatcher(artist)
    val standaloneTokens = arrayOfNulls<ParsedSpeakerToken>(size)
    val inlineTokens = arrayOfNulls<Pair<ParsedSpeakerToken, String>>(size)
    val nonChorusOrder = LinkedHashSet<String>()
    var markerCount = 0

    for (i in indices) {
        val line = this[i]
        val trimmed = line.text.trim()
        if (trimmed.isEmpty()) continue
        val canBeStandalone = line.supportingLines.isEmpty() && !line.isBackground
        if (canBeStandalone) {
            val standalone = matcher.match(trimmed)
            if (standalone != null) {
                standaloneTokens[i] = standalone
                markerCount++
                if (!standalone.isChorus) nonChorusOrder += standalone.canonicalKey
                continue
            }
        }
        val inlineMatch = inlineSpeakerRegex.matchEntire(trimmed)
        if (inlineMatch != null) {
            val token = matcher.match(inlineMatch.groupValues[1])
            val remainder = inlineMatch.groupValues[2].trim()
            if (token != null && remainder.isNotEmpty()) {
                inlineTokens[i] = token to remainder
                markerCount++
                if (!token.isChorus) nonChorusOrder += token.canonicalKey
            }
        }
    }

    // Require at least 2 distinct non-chorus singers and >= 2 markers to avoid false positives.
    if (nonChorusOrder.size < 2 || markerCount < 2) return this

    val useLeftRightSplit = nonChorusOrder.size == 2
    val primaryKey = nonChorusOrder.first()
    val secondaryKey = if (useLeftRightSplit) nonChorusOrder.elementAt(1) else null

    fun roleFor(token: ParsedSpeakerToken?): LyricDuetRole? = when {
        token == null -> null
        token.isChorus -> LyricDuetRole.CHORUS
        !useLeftRightSplit -> null
        token.canonicalKey == primaryKey -> LyricDuetRole.PRIMARY
        token.canonicalKey == secondaryKey -> LyricDuetRole.SECONDARY
        else -> null
    }

    val output = ArrayList<LyricLine>(size)
    var activeToken: ParsedSpeakerToken? = null
    var pendingLabel: String? = null

    for (i in indices) {
        val standalone = standaloneTokens[i]
        if (standalone != null) {
            val changed = activeToken?.canonicalKey != standalone.canonicalKey
            activeToken = standalone
            if (changed || pendingLabel == null) pendingLabel = standalone.displayLabel
            continue
        }
        val line = this[i]
        val inline = inlineTokens[i]
        if (inline != null) {
            val (token, remainder) = inline
            val changed = activeToken?.canonicalKey != token.canonicalKey
            activeToken = token
            val labelToShow = if (changed || pendingLabel != null) token.displayLabel else null
            pendingLabel = null
            val cleanedWords = stripLeadingSpeakerWords(line.words, line.text, remainder)
            output += line.copy(
                text = remainder,
                words = cleanedWords,
                duetRole = roleFor(token),
                speakerLabel = labelToShow,
            )
            continue
        }
        val current = activeToken
        val labelToShow = pendingLabel
        if (!line.isBackground) pendingLabel = null
        output += if (current != null || labelToShow != null) {
            line.copy(
                duetRole = roleFor(current),
                speakerLabel = if (!line.isBackground) labelToShow else null,
            )
        } else {
            line
        }
    }
    return if (output.isEmpty()) this else output
}

private fun stripLeadingSpeakerWords(
    words: List<LyricWord>?,
    originalText: String,
    remainder: String,
): List<LyricWord>? {
    if (words.isNullOrEmpty()) return words
    val rawJoined = words.joinToString(separator = "") { it.text }
    val leadingWs = rawJoined.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) rawJoined.length else it }
    val joined = rawJoined.trim()
    if (joined == remainder) return words
    val trimmedOrig = originalText.trim()
    val prefixLen = trimmedOrig.length - remainder.length
    if (prefixLen <= 0 || !trimmedOrig.endsWith(remainder)) return words
    val prefix = trimmedOrig.substring(0, prefixLen)
    if (!joined.startsWith(prefix)) return words
    val totalToConsume = leadingWs + prefix.length
    var consumed = 0
    val trimmed = ArrayList<LyricWord>(words.size)
    for (w in words) {
        if (consumed < totalToConsume) {
            val needed = totalToConsume - consumed
            if (w.text.length <= needed) {
                consumed += w.text.length
                continue
            } else {
                val sliced = w.text.substring(needed).trimStart()
                consumed = totalToConsume
                if (sliced.isNotEmpty()) trimmed += w.copy(text = sliced)
                continue
            }
        }
        trimmed += w
    }
    return trimmed.ifEmpty { null }
}

private fun List<LyricLine>.annotateStructuredVoices(): List<LyricLine>? {
    val nonChorusOrder = LinkedHashSet<String>()
    for (line in this) {
        val raw = line.voice?.trim().orEmpty()
        if (raw.isEmpty()) continue
        val lower = raw.lowercase(Locale.ROOT)
        if (lower !in chorusTokens) nonChorusOrder += lower
    }
    if (nonChorusOrder.size != 2) return null
    val primaryKey = nonChorusOrder.first()
    val secondaryKey = nonChorusOrder.elementAt(1)

    var lastKey: String? = null
    return map { line ->
        val raw = line.voice?.trim().orEmpty()
        if (raw.isEmpty()) return@map line
        val lower = raw.lowercase(Locale.ROOT)
        val role = when {
            lower in chorusTokens -> LyricDuetRole.CHORUS
            lower == primaryKey -> LyricDuetRole.PRIMARY
            lower == secondaryKey -> LyricDuetRole.SECONDARY
            else -> null
        }
        val showLabel = if (lower != lastKey && !line.isBackground) {
            when {
                lower in chorusTokens -> "合"
                !genericVoiceIdRegex.matches(raw) -> raw
                else -> null
            }
        } else null
        if (!line.isBackground) lastKey = lower
        line.copy(duetRole = role, speakerLabel = showLabel)
    }
}

/**
 * Returns true when [index] is a distinct duet singer's main line whose explicit [LyricLine.knownEndMs]
 * overlaps the current playback timestamp [nowMs] alongside the primary scroll-anchor [stageIndex]
 * (e.g. overlapping male/female counter-melodies such as 《铁血丹心》).
 */
internal fun isOverlappingDuetLineActive(
    lyrics: List<LyricLine>,
    index: Int,
    stageIndex: Int,
    nowMs: Long,
): Boolean {
    if (index == stageIndex || index !in lyrics.indices || stageIndex !in lyrics.indices) return false
    val line = lyrics[index]
    val stage = lyrics[stageIndex]
    if (line.isBackground || stage.isBackground) return false
    val role = line.duetRole ?: return false
    val stageRole = stage.duetRole ?: return false
    if (role == stageRole) return false
    val endMs = line.knownEndMs ?: return false
    return endMs > line.timeMs && nowMs >= line.timeMs && nowMs < endMs
}

/**
 * Fallback turn-start speaker label when ultra-narrow layouts suppress left/right duet alignment
 * and structured `v1`/`v2` lyrics do not carry readable singer names.
 */
internal fun compactFallbackSpeakerLabel(lyrics: List<LyricLine>, index: Int): String? {
    val line = lyrics.getOrNull(index) ?: return null
    if (line.isBackground) return null
    if (line.speakerLabel != null) return line.speakerLabel
    val role = line.duetRole ?: return null
    val prevRole = ((index - 1) downTo 0).firstOrNull { !lyrics[it].isBackground }?.let { lyrics[it].duetRole }
    if (prevRole == role) return null
    return when (role) {
        LyricDuetRole.PRIMARY -> "声部一"
        LyricDuetRole.SECONDARY -> "声部二"
        LyricDuetRole.CHORUS -> "合"
    }
}
