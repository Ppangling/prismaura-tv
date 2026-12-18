package tv.prism.lyrics

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.roundToLong

sealed interface LyricStatus {
    val message: String

    data object Loading : LyricStatus { override val message = "歌词加载中…" }
    data object Ready : LyricStatus { override val message = "" }
    data class Empty(override val message: String = "暂无歌词", val local: Boolean = false) : LyricStatus
    data object Error : LyricStatus { override val message = "歌词加载失败" }
}

data class LyricWord(val startMs: Long, val text: String, val endMs: Long? = null)

private val instrumentalMarkers = setOf("纯音乐，请欣赏", "纯音乐", "Instrumental")
internal fun isInstrumentalLyric(text: String): Boolean =
    text.trim().removePrefix("\uFEFF").trim() in instrumentalMarkers

private const val UNTIMED = -1L

data class LyricLine(
    val timeMs: Long,
    val text: String,
    val translation: String? = null,
    val words: List<LyricWord>? = null,
    val additionalLines: List<String> = emptyList(),
    val endMs: Long? = null,
    val romanization: String? = null,
    val voice: String? = null,
    val isBackground: Boolean = false,
    val duetRole: LyricDuetRole? = null,
    val speakerLabel: String? = null,
) {
    // Classify during parsing. Keep the line so switching the display preference needs no new lookup.
    internal val isCredit = Lyrics.isCredit(text)

    /** A plain-text track has no playback position, even on its first line. */
    val isTimed: Boolean get() = timeMs != UNTIMED

    val supportingLines: List<String> get() = (listOfNotNull(translation, romanization) + additionalLines)
        .filter { it.isNotBlank() && it != text }.distinct()

    // Only source-provided timings count as a known vocal end.
    internal val knownEndMs: Long? get() = endMs ?: words
        ?.takeIf { it.lastOrNull()?.endMs != null }
        ?.maxOfOrNull { it.endMs ?: it.startMs }
}

/** Display cues keep instrumental intervals separate from the lyric text and translations. */
internal sealed interface LyricCue {
    val timeMs: Long
    data class Line(override val timeMs: Long, val index: Int) : LyricCue
    data class Gap(override val timeMs: Long, val endMs: Long) : LyricCue
}

internal fun lyricCues(lines: List<LyricLine>): List<LyricCue> = buildList {
    if (lines.firstOrNull()?.isTimed != true) return@buildList
    var latestKnownEnd = 0L
    var latestLineTime = 0L
    var precedingEndKnown = true
    var lastMainTimeMs = -1L
    lines.forEachIndexed { index, line ->
        if (!line.isBackground) {
            val gapFloor = maxOf(latestKnownEnd, latestLineTime)
            if (precedingEndKnown && line.timeMs - gapFloor >= 4_000L) {
                add(LyricCue.Gap(gapFloor, line.timeMs))
            }
            if (!precedingEndKnown && lastMainTimeMs >= 0L && line.timeMs - lastMainTimeMs >= 15_000L &&
                line.timeMs - gapFloor >= 4_000L) {
                // Plain LRC has no release time. Cue only the final four seconds of a long interval.
                add(LyricCue.Gap(line.timeMs - 4_000L, line.timeMs))
            }
            lastMainTimeMs = line.timeMs
        }
        add(LyricCue.Line(line.timeMs, index))
        latestLineTime = maxOf(latestLineTime, line.timeMs)
        val end = line.knownEndMs?.takeIf { it > line.timeMs }
        precedingEndKnown = end != null
        if (end != null) latestKnownEnd = maxOf(latestKnownEnd, end)
    }
}

/** Last non-background line whose timestamp is at or before [ms]; -1 before the first main line. */
internal fun List<LyricLine>.lineIndexAt(ms: Long): Int {
    if (isEmpty() || !first().isTimed || ms < first().timeMs) return -1
    var low = 0
    var high = lastIndex
    while (low < high) {
        val mid = (low + high + 1) ushr 1
        if (this[mid].timeMs <= ms) low = mid else high = mid - 1
    }
    while (low >= 0 && this[low].isBackground) low--
    return low
}

private val headingSeparator = Regex("""\s*[-－–—]\s*""")
private val performerAlias = Regex("""^(.+?)\s*[(（]([^()（）]+)[)）]$""")

internal fun List<LyricLine>.forDisplay(clean: Boolean, title: String, artist: String): List<LyricLine> {
    if (!clean) return this
    return mapNotNull { line ->
        if (line.isCredit) return@mapNotNull null
        val translation = line.translation?.takeUnless(Lyrics::isCredit)
        val romanization = line.romanization?.takeUnless(Lyrics::isCredit)
        val extra = line.additionalLines.filterNot(Lyrics::isCredit)
        if (translation == line.translation && romanization == line.romanization && extra == line.additionalLines) line
        else line.copy(translation = translation, romanization = romanization, additionalLines = extra)
    }.withoutOpeningHeading(title, artist)
}

internal fun List<LyricLine>.withoutOpeningHeading(title: String, artist: String): List<LyricLine> {
    val first = firstOrNull() ?: return this
    if (size < 2 || first.timeMs > 2000 || !first.words.isNullOrEmpty() ||
        title.isBlank() || artist.isBlank()) return this
    fun names(value: String): List<String> {
        val text = value.trim().lowercase()
        val alias = performerAlias.matchEntire(text) ?: return listOf(text)
        return alias.groupValues.map { it.trim() }
    }
    val performers = names(artist)
    val heading = headingSeparator.findAll(first.text).any { delimiter ->
        val left = first.text.substring(0, delimiter.range.first).trim()
        val right = first.text.substring(delimiter.range.last + 1).trim()
        (left.equals(title.trim(), true) && names(right).any { it in performers }) ||
            (right.equals(title.trim(), true) && names(left).any { it in performers })
    }
    return if (heading) drop(1) else this
}

object Lyrics {
    private val stamp = Regex("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?]")
    private val offset = Regex("\\[offset:([+-]?\\d+)]", RegexOption.IGNORE_CASE)
    private val wordTag = Regex("<(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?>")
    private val msHeader = Regex("^\\[(\\d+),(\\d+)]")
    private val yrcWord = Regex("\\((\\d+),(\\d+),\\d+\\)")
    private val qrcWord = Regex("\\((\\d+),(\\d+)\\)")
    /* Credit lines & platform watermarks are timestamped like lyrics but are not sung:
       "词：…" or "未经著作权人许可，不得翻唱…" on screen reads as a bug, not a lyric.
       Roles come in endless combinations ("歌曲统筹/监制：…"), so the test checks:
       1) legal copyright disclaimers & platform branding watermarks,
       2) English production credits (Lyrics by / Composed by / OP / SP ...), and
       3) slash-separated Chinese credit heads before `:` / `：` / `-`.
       Real lyrics like "曲终人散" have no role separator and stay intact. */
    private val roles = listOf(
        "作词", "填词", "作曲", "谱曲", "编曲", "制作人", "配唱制作人", "配唱", "人声", "监唱",
        "录音师", "混音师", "母带师", "母带后期", "母带工程", "母带处理", "和声编写",
        "词", "曲", "原唱", "演唱", "歌手", "翻唱", "专辑", "混音", "母带", "监制",
        "出品人", "联合出品", "出品", "录音", "和声", "吉他", "贝斯", "鼓", "钢琴", "键盘",
        "弦乐", "笛子", "古筝", "发行", "统筹", "策划", "宣传", "推广", "设计",
        "版权", "鸣谢", "特别鸣谢", "OP", "SP", "LRC", "KRC",
    )
    private val englishCreditRe = Regex(
        """^(?:Lyrics?|Composed?|Arranged?|Produced?|Mixed?|Mastered?|Written|Music|Words)\s+by\s*[:：\-]|^(?:OP|SP|LRC|KRC|Vocal|Recording|Mixing|Mastering)\s*[:：\-]""",
        RegexOption.IGNORE_CASE,
    )
    private val copyrightDisclaimerRe = Regex(
        """(?:未经著作权人许可|不得翻唱|翻录或使用|不得用于商业用途|商业用途|享有本翻译作品的著作权|腾讯音乐人\s*[·\-:：])""",
        RegexOption.IGNORE_CASE,
    )
    private val platformWatermarkRe = Regex(
        """^(?:酷狗音乐|QQ音乐|网易云音乐|汽水音乐|腾讯音乐人)(?:\s*[:：\-·\|]|$)|(?:酷狗音乐|QQ音乐|网易云音乐|汽水音乐|腾讯音乐人)\s*(?:出品|版权|歌词|制作|提供)""",
        RegexOption.IGNORE_CASE,
    )
    internal fun isCredit(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        if (copyrightDisclaimerRe.containsMatchIn(trimmed) || platformWatermarkRe.containsMatchIn(trimmed)) {
            return true
        }
        if (englishCreditRe.containsMatchIn(trimmed)) return true
        val sep = trimmed.indexOfFirst { it == ':' || it == '：' || it == '-' }
        if (sep <= 0 || sep > 22) return false
        val head = trimmed.substring(0, sep)
        if (trimmed[sep] == '-' && head.any { it in 'a'..'z' || it in 'A'..'Z' }) return false
        return head.split('/', '／', '、').all { part ->
            part.trim().let { role ->
                role.isNotEmpty() && roles.any { role.equals(it, ignoreCase = true) || role.endsWith(it) }
            }
        }
    }

    private const val MAX_LRC_RAW_LENGTH = 1_000_000
    private const val MAX_LRC_LINES = 5_000
    private const val MAX_STAMPS_PER_LINE = 32
    private const val MAX_WORDS_PER_LINE = 300
    private const val MAX_STRUCTURED_LINES = 3_000
    private const val MAX_STRUCTURED_SEGMENTS_PER_LINE = 300
    private const val MAX_STRUCTURED_TOTAL_SEGMENTS = 20_000
    private const val MAX_STRUCTURED_SCANNED_SEGMENTS = 60_000
    private const val MAX_STRUCTURED_TEXT_LENGTH = 1_000
    private const val MAX_STRUCTURED_TOTAL_TEXT_LENGTH = 300_000
    private const val MAX_VOICE_LENGTH = 100
    private const val MAX_SAFE_TIME_MS = 9_007_199_254_740_991.0
    private const val TOP_LEVEL_MATCH_TOLERANCE_MS = 300L
    private val lineTerminator = Regex("\\r\\n|[\\r\\n\\u2028\\u2029]")
    private val leadingTimeTag = Regex("^\\s*\\[\\d+:\\d+(?::\\d+)?(?:\\.\\d+)?]")
    private val lrcMetadata = Regex("""^\[[a-zA-Z]+:.*]$""")

    private class StructuredUsage {
        var segments = 0
        var length = 0
        var scanned = 0
    }

    private data class ValidatedText(val text: String, val words: List<LyricWord>?)

    fun parse(raw: String, translation: String = "", romanization: String = ""): List<LyricLine> {
        val translated = parseTrack(translation)
        val romanized = parseTrack(romanization)
        // Multiple LRC stamps on one source row share one plain-text translation.
        val ordinals = if (translated.firstOrNull()?.isTimed == false || romanized.firstOrNull()?.isTimed == false)
            mutableMapOf<Long, Int>() else null
        return alignLrcOverlay(parseTrack(raw, ordinals), translated, romanized, ordinals)
    }

    private fun parseTrack(raw: String, ordinals: MutableMap<Long, Int>? = null): List<LyricLine> {
        if (raw.length > MAX_LRC_RAW_LENGTH || raw.isBlank()) return emptyList()
        val timed = parseLines(raw, ordinals)
        if (timed.isNotEmpty()) return groupLines(timed)

        val text = raw.trim('\uFEFF', ' ', '\t', '\r', '\n')
        if (text.startsWith("<") || text.startsWith("{") || text.startsWith("[{") || text == "null" ||
            text.startsWith("krc1", ignoreCase = true) ||
            text.any { it.code < 0x20 && it != '\t' && it != '\r' && it != '\n' }
        ) {
            return emptyList()
        }
        val rows = mutableListOf<LyricLine>()
        for (line in lineTerminator.splitToSequence(text).take(MAX_LRC_LINES)) {
            val value = line.trim()
            if (value.isEmpty() || value.startsWith("{") || lrcMetadata.matches(value)) continue
            // Never expose rejected or over-limit timing markup as plain text.
            if (leadingTimeTag.containsMatchIn(value) || stamp.containsMatchIn(value) ||
                msHeader.containsMatchIn(value) || wordTag.containsMatchIn(value)) return emptyList()
            if (value.length <= MAX_STRUCTURED_TEXT_LENGTH) rows += LyricLine(UNTIMED, value)
        }
        val onlyVocal = rows.singleOrNull { !it.isCredit }
        if (onlyVocal != null && isInstrumentalLyric(onlyVocal.text)) return emptyList()
        return rows
    }

    /**
     * Parse finalized MusicFree 1.0.1+ structured `RawLyricLine[]` (`maotoumao/MusicFree#706`).
     * Enforces degradation-first validation (segments -> string -> drop field -> drop line -> abandon `lines`),
     * preserves verbatim segment whitespace, overlapping/duet lines (`voice`), and background vocals (`isBackground`),
     * and merges top-level `translation` / `romanization` (300ms 1-to-1 greedy LRC or ordinal plain text) when
     * no structured line supplies that track.
     */
    fun parseStructured(
        lines: JSONArray?,
        translation: String = "",
        romanization: String = "",
    ): List<LyricLine> {
        if (lines == null) return emptyList()
        val count = lines.length()
        if (count <= 0 || count > MAX_STRUCTURED_LINES) return emptyList()
        val usage = StructuredUsage()
        val parsed = ArrayList<LyricLine>(minOf(count, 128))

        for (i in 0 until count) {
            val item = lines.optJSONObject(i)
            val line = if (item != null) validateStructuredLine(item, usage) else null
            if (usage.length > MAX_STRUCTURED_TOTAL_TEXT_LENGTH || usage.scanned > MAX_STRUCTURED_SCANNED_SEGMENTS) {
                return emptyList()
            }
            if (line != null) parsed.add(line)
        }
        if (parsed.isEmpty()) return emptyList()

        val segmentNormalized = if (usage.segments > MAX_STRUCTURED_TOTAL_SEGMENTS) {
            parsed.map { if (it.words != null) it.copy(words = null) else it }
        } else {
            parsed
        }
        val sorted = segmentNormalized.sortedBy { it.timeMs }.toMutableList()
        // Background vocals never receive top-level overlays. Only promote them for navigation.
        if (sorted.all { it.isCredit || it.isBackground }) return sorted.map { it.copy(isBackground = false) }
        var remainingBudget = MAX_STRUCTURED_TOTAL_TEXT_LENGTH - sorted.sumOf {
            it.text.length + (it.translation?.length ?: 0) + (it.romanization?.length ?: 0)
        }
        val trimmedTrans = translation.trim()
        if (trimmedTrans.isNotEmpty() && sorted.none { !it.isCredit && it.translation != null }) {
            remainingBudget = mergeStructuredTopLevel(sorted, trimmedTrans, isRomanization = false, remainingBudget)
        }
        val trimmedRoma = romanization.trim()
        if (trimmedRoma.isNotEmpty() && sorted.none { !it.isCredit && it.romanization != null }) {
            mergeStructuredTopLevel(sorted, trimmedRoma, isRomanization = true, remainingBudget)
        }
        return sorted
    }

    private fun validateStructuredLine(item: JSONObject, usage: StructuredUsage): LyricLine? {
        val rawStart = parseTimeMsDouble(if (item.has("start") && !item.isNull("start")) item.opt("start") else null)
            ?: return null
        val rawEnd = parseTimeMsDouble(if (item.has("end") && !item.isNull("end")) item.opt("end") else null)
            ?.takeIf { it >= rawStart }
        val original = validateStructuredText(
            raw = if (item.has("original") && !item.isNull("original")) item.opt("original") else null,
            rawLineStart = rawStart,
            rawLineEnd = rawEnd,
            usage = usage,
            retainWords = true,
        ) ?: return null

        val startMs = rawStart.roundToLong()
        val endMs = rawEnd?.roundToLong()?.takeIf { it >= startMs }
        val lineTranslation = validateStructuredText(
            raw = if (item.has("translation") && !item.isNull("translation")) item.opt("translation") else null,
            rawLineStart = rawStart,
            rawLineEnd = rawEnd,
            usage = usage,
            retainWords = false,
        )?.text
        val lineRomanization = validateStructuredText(
            raw = if (item.has("romanization") && !item.isNull("romanization")) item.opt("romanization") else null,
            rawLineStart = rawStart,
            rawLineEnd = rawEnd,
            usage = usage,
            retainWords = false,
        )?.text
        val rawVoice = if (item.has("voice") && !item.isNull("voice")) item.opt("voice") as? String else null
        val voice = rawVoice?.takeIf { it.length in 1..MAX_VOICE_LENGTH }
        val isBackground = item.opt("isBackground") == true

        return LyricLine(
            timeMs = startMs,
            text = original.text,
            translation = lineTranslation,
            words = original.words,
            endMs = endMs,
            romanization = lineRomanization,
            voice = voice,
            isBackground = isBackground,
        )
    }

    private fun validateStructuredText(
        raw: Any?,
        rawLineStart: Double,
        rawLineEnd: Double?,
        usage: StructuredUsage,
        retainWords: Boolean,
    ): ValidatedText? {
        return when (raw) {
            is String -> {
                if (raw.length > MAX_STRUCTURED_TEXT_LENGTH || raw.isBlank()) null
                else {
                    usage.length += raw.length
                    ValidatedText(raw, null)
                }
            }
            is JSONArray -> {
                val segCount = raw.length()
                if (segCount > MAX_STRUCTURED_SEGMENTS_PER_LINE) return null
                val builder = StringBuilder()
                var keepSegments = usage.segments <= MAX_STRUCTURED_TOTAL_SEGMENTS
                val segWords = if (retainWords && keepSegments) ArrayList<LyricWord>(segCount) else null
                var earliestStart = rawLineStart
                for (j in 0 until segCount) {
                    usage.scanned++
                    val seg = raw.optJSONObject(j) ?: return null
                    val segText = (if (seg.has("text") && !seg.isNull("text")) seg.opt("text") else null) as? String
                        ?: return null
                    if (segText.isEmpty()) continue
                    if (builder.length + segText.length > MAX_STRUCTURED_TEXT_LENGTH) return null
                    builder.append(segText)
                    if (!keepSegments) continue
                    val rawSegStart = parseTimeMsDouble(if (seg.has("start") && !seg.isNull("start")) seg.opt("start") else null)
                    if (rawSegStart == null || rawSegStart < earliestStart || (rawLineEnd != null && rawSegStart > rawLineEnd)) {
                        keepSegments = false
                        continue
                    }
                    earliestStart = rawSegStart
                    val segStart = rawSegStart.roundToLong()
                    val segEnd = parseTimeMsDouble(if (seg.has("end") && !seg.isNull("end")) seg.opt("end") else null)
                        ?.takeIf { it >= rawSegStart }
                        ?.roundToLong()
                        ?.takeIf { it >= segStart }
                    segWords?.add(LyricWord(segStart, segText, segEnd))
                }
                val joined = builder.toString()
                if (joined.isBlank()) null
                else {
                    usage.length += joined.length
                    if (keepSegments) {
                        // Companion segment arrays also count toward the song-wide segment budget (MusicFree 1.0.1 parity).
                        val nonEmptySegs = segWords?.size ?: (0 until segCount).count { idx ->
                            (raw.optJSONObject(idx)?.opt("text") as? String)?.isNotEmpty() == true
                        }
                        usage.segments += nonEmptySegs
                    }
                    ValidatedText(joined, if (keepSegments && !segWords.isNullOrEmpty()) segWords else null)
                }
            }
            else -> null
        }
    }

    private fun parseTimeMsDouble(raw: Any?): Double? = when (raw) {
        is Int -> raw.toDouble().takeIf { it >= 0.0 }
        is Long -> raw.toDouble().takeIf { it >= 0.0 && it <= MAX_SAFE_TIME_MS }
        is Number -> raw.toDouble().takeIf { it.isFinite() && it >= 0.0 && it <= MAX_SAFE_TIME_MS }
        else -> null
    }

    private fun mergeStructuredTopLevel(
        lines: MutableList<LyricLine>,
        topLevel: String,
        isRomanization: Boolean,
        initialBudget: Int,
    ): Int {
        var remaining = initialBudget
        // Keep credit overlays paired with credits, never with a nearby vocal.
        val targets = lines.indices.filter { idx ->
            val line = lines[idx]
            !line.isBackground && (if (isRomanization) line.romanization else line.translation) == null
        }
        if (targets.isEmpty() || remaining <= 0) return remaining

        fun assign(lineIdx: Int, value: String): Boolean {
            if (value.length > remaining) return false
            remaining -= value.length
            val cur = lines[lineIdx]
            lines[lineIdx] = if (isRomanization) cur.copy(romanization = value) else cur.copy(translation = value)
            return true
        }

        val timedLines = parseLines(topLevel)
        val hasTagSyntax = topLevel.split(lineTerminator).any { leadingTimeTag.containsMatchIn(it) }
        if (timedLines.isEmpty() && !hasTagSyntax) {
            val (credits, vocals) = targets.partition { lines[it].isCredit }
            val creditTargets = credits.iterator()
            val vocalTargets = vocals.iterator()
            for (row in topLevel.splitToSequence(lineTerminator)) {
                val text = row.trim('\uFEFF', ' ', '\t')
                if (text.isEmpty() || text.startsWith("{") || lrcMetadata.matches(text)) continue
                val matching = if (isCredit(text)) creditTargets else vocalTargets
                if (!matching.hasNext()) continue
                val targetIdx = matching.next()
                if (text.length <= MAX_STRUCTURED_TEXT_LENGTH && !assign(targetIdx, text)) break
            }
            return remaining
        }

        val credits = mutableMapOf<Long, ArrayDeque<String>>()
        val vocals = mutableMapOf<Long, ArrayDeque<String>>()
        var unused = 0
        for (source in timedLines) {
            if (source.text.isBlank() || source.text.length > MAX_STRUCTURED_TEXT_LENGTH) continue
            val queues = if (source.isCredit) credits else vocals
            queues.getOrPut(source.timeMs) { ArrayDeque() }.addLast(source.text)
            unused++
        }

        var pending = targets
        for (gap in 0L..TOP_LEVEL_MATCH_TOLERANCE_MS) {
            if (pending.isEmpty() || unused <= 0) break
            val unmatched = ArrayList<Int>(pending.size)
            for (targetIdx in pending) {
                val line = lines[targetIdx]
                val queues = if (line.isCredit) credits else vocals
                val picked = queues[line.timeMs - gap]?.removeFirstOrNull()
                    ?: if (gap > 0L) queues[line.timeMs + gap]?.removeFirstOrNull() else null
                if (picked == null) {
                    unmatched.add(targetIdx)
                    continue
                }
                if (!assign(targetIdx, picked)) return remaining
                unused--
            }
            pending = unmatched
        }
        return remaining
    }

    private fun alignLrcOverlay(
        lines: List<LyricLine>,
        translated: List<LyricLine>,
        romanized: List<LyricLine>,
        ordinals: Map<Long, Int>?,
    ): List<LyricLine> {
        if (translated.isEmpty() && romanized.isEmpty()) return lines
        fun match(track: List<LyricLine>, line: LyricLine, index: Int): LyricLine? {
            if (track.isEmpty()) return null
            if (!line.isTimed || !track.first().isTimed) return track.getOrNull(index)
            return track.minByOrNull { kotlin.math.abs(it.timeMs - line.timeMs) }
                ?.takeIf { kotlin.math.abs(it.timeMs - line.timeMs) <= 150 }
        }
        // Credits never consume a translation or romanization intended for a vocal line.
        val (creditTranslations, translations) = translated.partition { it.isCredit }
        val (creditReadings, readings) = romanized.partition { it.isCredit }
        var creditIndex = 0
        var vocalIndex = 0
        return lines.map { line ->
            val index = if (line.isCredit) creditIndex++ else {
                val ordinal = vocalIndex++
                ordinals?.get(line.timeMs) ?: ordinal
            }
            val transMatch = match(if (line.isCredit) creditTranslations else translations, line, index)
            val romaMatch = match(if (line.isCredit) creditReadings else readings, line, index)
            val nextTranslation = transMatch?.text ?: line.translation
            val nextRomanization = romaMatch?.text ?: line.romanization
            val extra = (line.supportingLines +
                transMatch?.supportingLines.orEmpty() +
                romaMatch?.supportingLines.orEmpty())
                .filter { it.isNotBlank() && it != line.text && it != nextTranslation && it != nextRomanization }
                .distinct()
            line.copy(
                translation = nextTranslation,
                romanization = nextRomanization,
                additionalLines = extra,
            )
        }
    }

    private fun groupLines(lines: List<LyricLine>): List<LyricLine> = lines
        .filter { it.text.isNotBlank() }
        .sortedBy { it.timeMs }.groupBy { it.timeMs }.values.flatMap { rows ->
            // A credit at the same instant must never replace the sung line or become its translation.
            val (credits, vocals) = rows.partition { it.isCredit }
            if (vocals.isEmpty()) return@flatMap credits
            val main = vocals.firstOrNull { !it.words.isNullOrEmpty() } ?: vocals.first()
            credits + main.copy(endMs = vocals.mapNotNull { it.knownEndMs }.maxOrNull(),
                additionalLines = vocals.flatMap { listOf(it.text) + it.supportingLines }
                .filter { it != main.text && it != main.translation && it != main.romanization }.distinct())
        }

    private fun parseLines(raw: String, ordinals: MutableMap<Long, Int>? = null): List<LyricLine> {
        if (raw.length > MAX_LRC_RAW_LENGTH) return emptyList()
        val content = raw.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        if (content.startsWith("<")) return TtmlLyrics.parse(content)
        val adjustment = offset.find(raw)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val lines = mutableListOf<LyricLine>()
        var ordinal = 0
        raw.lineSequence().take(MAX_LRC_LINES).forEach { line ->
            val row = parseLine(line, adjustment)
            if (ordinals != null && row.any { it.text.isNotBlank() && !it.isCredit }) {
                var inserted = false
                row.forEach {
                    if (it.timeMs !in ordinals) {
                        ordinals[it.timeMs] = ordinal
                        inserted = true
                    }
                }
                if (inserted) ordinal++
            }
            lines.addAll(row)
        }
        // A bare LRC stamp closes the preceding vocal group. A sung line at the
        // same stamp takes precedence, and repeated blank stamps use the earliest.
        var nextBlank: Long? = null
        return lines.groupBy { it.timeMs }.toSortedMap(reverseOrder()).values.map { group ->
            val vocals = group.filter { it.text.isNotBlank() }
            val end = nextBlank
            nextBlank = if (vocals.isEmpty()) group.first().timeMs else null
            vocals.map { if (end != null && it.knownEndMs == null) it.copy(endMs = end) else it }
        }.asReversed().flatten()
    }

    private fun parseLine(line: String, adjustment: Long): List<LyricLine> {
        val content = line.replace("\uFEFF", "").trimStart()
        if (content.isEmpty() || content.startsWith("{")) return emptyList()
        if (wordTag.containsMatchIn(content)) return parseEnhanced(content, adjustment)
        if (msHeader.containsMatchIn(content)) return parseMsLine(content, adjustment)
        return parsePlain(content, adjustment)
    }

    private fun stampMs(match: MatchResult): Long {
        val minutes = match.groupValues[1].toLongOrNull() ?: return -1
        val seconds = match.groupValues[2].toLongOrNull() ?: return -1
        if (seconds >= 60) return -1
        val fraction = match.groupValues[3].padEnd(3, '0').take(3).toLongOrNull() ?: 0L
        return minutes * 60_000 + seconds * 1000 + fraction
    }

    private fun parsePlain(line: String, adjustment: Long): List<LyricLine> {
        val matches = stamp.findAll(line).take(MAX_STAMPS_PER_LINE + 1).toList()
        if (matches.isEmpty() || matches.size > MAX_STAMPS_PER_LINE) return emptyList()
        /* Some LRC files carry a BOM inside the line, right before the first timestamp;
           it used to leave "词：…" alive and push the credits on screen. */
        val text = stamp.replace(line, "").trim()
        val lines = mutableListOf<LyricLine>()
        matches.forEach timestamp@ { match ->
            val time = stampMs(match)
            if (time < 0) return@timestamp
            lines.add(LyricLine((time + adjustment).coerceAtLeast(0), text))
        }
        return lines
    }

    /* Enhanced LRC: words are separated by absolute <mm:ss.xx> tags inside the line; the text
       before the first tag starts with the line. A trailing tag after the last word only marks
       the line's end and carries no text. */
    private fun parseEnhanced(line: String, adjustment: Long): List<LyricLine> {
        val stamps = stamp.findAll(line).take(MAX_STAMPS_PER_LINE + 1).toList()
        if (stamps.isEmpty() || stamps.size > MAX_STAMPS_PER_LINE) return emptyList()
        val firstTime = stampMs(stamps.first())
        if (firstTime < 0) return emptyList()
        val tags = wordTag.findAll(line).take(MAX_WORDS_PER_LINE + 1).toList()
        if (tags.size > MAX_WORDS_PER_LINE) return emptyList()
        val parts = line.split(wordTag)
        if (parts.size != tags.size + 1) return emptyList()
        val times = tags.map { stampMs(it) }
        if (times.any { it < 0 }) return emptyList()
        val segments = mutableListOf(LyricWord(firstTime, parts[0].replace(stamp, ""), times.first()))
        for (i in tags.indices) {
            segments.add(LyricWord(times[i], parts[i + 1], times.getOrNull(i + 1)))
        }
        val trimmed = trimWords(segments)
        if (trimmed.isEmpty()) return emptyList()
        val text = trimmed.joinToString("") { it.text }
        return stamps.mapNotNull { match ->
            val time = stampMs(match)
            if (time < 0) return@mapNotNull null
            val shift = time - firstTime + adjustment
            val words = trimmed.map { word ->
                word.copy(startMs = (word.startMs + shift).coerceAtLeast(0),
                    endMs = word.endMs?.plus(shift)?.coerceAtLeast(0))
            }
            LyricLine((time + adjustment).coerceAtLeast(0), text, words = words)
        }
    }

    internal fun trimWords(words: List<LyricWord>): List<LyricWord> {
        val trimmed = words.dropWhile { it.text.isBlank() }.dropLastWhile { it.text.isBlank() }.toMutableList()
        if (trimmed.isEmpty()) return emptyList()
        trimmed[0] = trimmed.first().copy(text = trimmed.first().text.trimStart())
        trimmed[trimmed.lastIndex] = trimmed.last().copy(text = trimmed.last().text.trimEnd())
        return trimmed.filter { it.text.isNotEmpty() }
    }

    /* QRC and the three-number YRC share the [start,duration] ms header; QRC puts each word's
       text before its (start,dur) tag, YRC puts it after (start,dur,0). Both are absolute ms. */
    private fun parseMsLine(line: String, adjustment: Long): List<LyricLine> {
        val header = msHeader.find(line) ?: return emptyList()
        val lineStart = header.groupValues[1].toLongOrNull() ?: return emptyList()
        val rest = line.substring(header.value.length)
        val yrc = yrcWord.findAll(rest).take(MAX_WORDS_PER_LINE + 1).toList()
        if (yrc.size > MAX_WORDS_PER_LINE) return emptyList()
        val qrc = qrcWord.findAll(rest).take(MAX_WORDS_PER_LINE + 1).toList()
        if (qrc.size > MAX_WORDS_PER_LINE) return emptyList()
        val words = trimWords(when {
            yrc.isNotEmpty() -> parseYrcWords(rest, yrc)
            qrc.isNotEmpty() -> parseQrcWords(rest, qrc)
            else -> emptyList()
        })
        val text = if (yrc.isEmpty() && qrc.isEmpty()) rest.trim() else words.joinToString("") { it.text }
        if (text.isEmpty()) return emptyList()
        val adjusted = words.takeIf { it.isNotEmpty() }?.map { word ->
            LyricWord((word.startMs + adjustment).coerceAtLeast(0), word.text,
                word.endMs?.plus(adjustment)?.coerceAtLeast(0))
        }
        val lineEnd = header.groupValues[2].toLongOrNull()
            ?.takeIf { it > 0 && lineStart <= Long.MAX_VALUE - it }
            ?.let { runCatching { Math.addExact(lineStart + it, adjustment) }.getOrNull()?.coerceAtLeast(0) }
        return listOf(LyricLine((lineStart + adjustment).coerceAtLeast(0), text, words = adjusted,
            endMs = lineEnd.takeIf { adjusted == null }))
    }

    private fun parseYrcWords(rest: String, tags: List<MatchResult>): List<LyricWord> {
        val words = mutableListOf<LyricWord>()
        for (i in tags.indices) {
            val tag = tags[i]
            val start = tag.groupValues[1].toLongOrNull() ?: continue
            val duration = tag.groupValues[2].toLongOrNull() ?: continue
            val after = tag.range.last + 1
            val until = if (i + 1 < tags.size) tags[i + 1].range.first else rest.length
            /* Text before the first tag belongs to it, so the line stays complete. */
            val leading = if (i == 0) rest.substring(0, tag.range.first) else ""
            val segment = leading + rest.substring(after, until)
            if (segment.isEmpty()) continue
            words.add(LyricWord(start, segment, start + duration))
        }
        return words
    }

    private fun parseQrcWords(rest: String, tags: List<MatchResult>): List<LyricWord> {
        val words = mutableListOf<LyricWord>()
        for (i in tags.indices) {
            val tag = tags[i]
            val start = tag.groupValues[1].toLongOrNull() ?: continue
            val duration = tag.groupValues[2].toLongOrNull() ?: continue
            val from = if (i == 0) 0 else tags[i - 1].range.last + 1
            val segment = rest.substring(from, tag.range.first)
            if (segment.isEmpty()) continue
            words.add(LyricWord(start, segment, start + duration))
        }
        val trailing = rest.substring(tags.last().range.last + 1)
        if (trailing.isNotEmpty() && words.isNotEmpty()) {
            val last = words.last()
            words[words.size - 1] = last.copy(text = last.text + trailing)
        }
        return words
    }
}

/* 歌词时间校准：按「音源＋歌曲」记，正值=延后（歌词出现得更晚），负值=提前。
   判断当前行用 播放时间 − d。文件自身的 [offset:] 已在解析时应用，这里是额外修正。
   只保留最近 50 条，同名不同歌的 key 不同，不会串。 */
object LyricCalibration {
    const val LIMIT_MS = 5000L
    private const val MAX_ENTRIES = 50
    private const val PREFS = "lyric_calibration"

    private fun entries(context: Context): JSONArray = runCatching {
        JSONArray(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("entries", "[]"))
    }.getOrDefault(JSONArray())

    fun load(context: Context, key: String): Long {
        val array = entries(context)
        for (i in 0 until array.length()) {
            val pair = array.optJSONArray(i) ?: continue
            if (pair.optString(0) == key) return pair.optLong(1, 0L).coerceIn(-LIMIT_MS, LIMIT_MS)
        }
        return 0L
    }

    fun save(context: Context, key: String, ms: Long) {
        val clamped = ms.coerceIn(-LIMIT_MS, LIMIT_MS)
        val array = entries(context)
        val next = JSONArray()
        next.put(JSONArray().put(key).put(clamped))
        for (i in 0 until array.length()) {
            val pair = array.optJSONArray(i) ?: continue
            if (pair.optString(0) == key) continue
            next.put(pair)
            if (next.length() >= MAX_ENTRIES) break
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("entries", next.toString()).apply()
    }

    fun describe(ms: Long): String = when {
        ms > 0 -> "延后 %.1f 秒".format(ms / 1000f)
        ms < 0 -> "提前 %.1f 秒".format(-ms / 1000f)
        else -> "无校准"
    }
}

/** Apple/AMLL lyric content, normalized into the same model as LRC. */
internal object TtmlLyrics {
    private const val TTML = "http://www.w3.org/ns/ttml"
    private const val METADATA = "$TTML#metadata"
    private const val STYLING = "$TTML#styling"
    private const val XML = "http://www.w3.org/XML/1998/namespace"
    private val number = Regex("\\d+(?:\\.\\d+)?")

    private data class Note(val role: String, val text: String)
    private class Capture(val role: String, val key: String? = null) { val text = StringBuilder() }
    private class Line(val start: Long, val end: Long?, val key: String?) {
        val words = mutableListOf<LyricWord>()
        val notes = mutableListOf<Note>()
        var timed = false
    }
    private data class Frame(
        val name: String, val start: Long, val end: Long?, val body: Boolean,
        val wordStart: Long?, val wordEnd: Long?, val preserveSpace: Boolean,
        val capture: Capture?, val ownsCapture: Boolean,
    )

    fun parse(raw: String): List<LyricLine> = try {
        require(raw.length <= 1_000_000)
        val parser = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
            setInput(StringReader(raw))
        }
        val frames = mutableListOf<Frame>()
        val lines = mutableListOf<Line>()
        val sidecar = mutableMapOf<String, MutableList<Note>>()
        var line: Line? = null
        var absolute = false
        var events = 0
        while (parser.nextToken() != XmlPullParser.END_DOCUMENT) {
            require(++events <= 200_000)
            when (parser.eventType) {
                XmlPullParser.DOCDECL -> error("DTD is not supported")
                XmlPullParser.START_TAG -> {
                    require(parser.depth <= 64)
                    val name = parser.name
                    val parent = frames.lastOrNull()
                    if (parent == null) {
                        require(name == "tt" && parser.namespace in listOf("", TTML, "http://www.w3.org/2006/10/ttaf1"))
                        absolute = (0 until parser.getNamespaceCount(parser.depth)).any {
                            val uri = parser.getNamespaceUri(it)
                            uri.contains("apple.com/") || uri == "http://www.example.com/ns/amll" ||
                                uri == "http://lrc.red/lyric-ttml-internal"
                        }
                    }
                    fun attr(name: String): String? = parser.getAttributeValue(null, name)
                    val origin = if (absolute) 0L else parent?.start ?: 0L
                    val start = attr("begin")?.let { addTime(origin, time(it)) } ?: parent?.start ?: 0L
                    val explicitEnd = attr("end")?.let { addTime(origin, time(it)) }
                        ?: attr("dur")?.let { addTime(start, time(it)) }
                    val end = listOfNotNull(explicitEnd, parent?.end).minOrNull()
                    require(end == null || end >= start)
                    val body = parent?.body == true || name == "body"
                    if (body && name == "p") {
                        require(line == null && lines.size < 5000)
                        val key = (0 until parser.attributeCount).firstOrNull { parser.getAttributeName(it) == "key" }
                            ?.let { parser.getAttributeValue(it) } ?: parser.getAttributeValue(XML, "id")
                        line = Line(start, end, key)
                    }
                    val role = parser.getAttributeValue(METADATA, "role")
                    val ruby = parser.getAttributeValue(STYLING, "ruby")
                    val reference = attr("for")
                    val sideRole = when {
                        frames.any { it.name == "translation" } -> "x-translation"
                        frames.any { it.name == "transliteration" } -> "x-roman"
                        else -> null
                    }
                    val capture = when {
                        !body && name == "text" && reference != null && sideRole != null -> Capture(sideRole, reference)
                        body && role in listOf("x-translation", "x-roman", "x-bg") -> Capture(role!!)
                        body && ruby in listOf("text", "textContainer") && parent?.capture?.role != "ruby" -> Capture("ruby")
                        else -> parent?.capture
                    }
                    val wordTimed = body && name == "span" && attr("begin") != null && capture == null
                    if (wordTimed) line?.timed = true
                    frames.add(Frame(name, start, end, body,
                        if (wordTimed) start else parent?.wordStart,
                        if (wordTimed) explicitEnd else parent?.wordEnd,
                        when (parser.getAttributeValue(XML, "space")) { "preserve" -> true; "default" -> false; else -> parent?.preserveSpace == true },
                        capture, capture != null && capture !== parent?.capture))
                }
                XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF, XmlPullParser.IGNORABLE_WHITESPACE -> {
                    val frame = frames.lastOrNull() ?: continue
                    val value = parser.text ?: error("Unresolved XML entity")
                    // Ignore XML indentation, but retain actual spaces between timed words.
                    if (!frame.preserveSpace && value.isBlank() && value.any { it == '\n' || it == '\r' }) continue
                    if (frame.capture != null) frame.capture.text.append(value)
                    else line?.let { current ->
                        val word = LyricWord(frame.wordStart ?: current.start, value, frame.wordEnd)
                        val previous = current.words.lastOrNull()
                        if (previous != null && ((frame.wordStart == null && value.isBlank()) ||
                                previous.startMs == word.startMs && previous.endMs == word.endMs)) {
                            current.words[current.words.lastIndex] = previous.copy(text = previous.text + value)
                        } else current.words.add(word)
                    }
                }
                XmlPullParser.END_TAG -> {
                    val frame = frames.removeAt(frames.lastIndex)
                    if (frame.ownsCapture) {
                        val capture = frame.capture!!
                        val text = capture.text.toString().trim()
                        if (text.isNotEmpty()) {
                            val note = Note(capture.role, text)
                            if (capture.key != null) sidecar.getOrPut(capture.key) { mutableListOf() }.add(note)
                            else line?.notes?.add(note)
                        }
                    }
                    if (frame.body && frame.name == "p") {
                        lines.add(line!!)
                        line = null
                    }
                }
            }
        }
        require(frames.isEmpty())
        lines.mapNotNull { source ->
            val words = Lyrics.trimWords(source.words)
            if (words.isEmpty()) return@mapNotNull null
            val notes = source.notes + sidecar[source.key].orEmpty()
            val translations = notes.filter { it.role == "x-translation" }.map { it.text }
            val roman = notes.filter { it.role == "x-roman" }.map { it.text }
            val ruby = notes.filter { it.role == "ruby" }.joinToString("") { it.text }
            val background = notes.filter { it.role == "x-bg" }.map { it.text }
            LyricLine(source.start, words.joinToString("") { it.text }, translations.firstOrNull(),
                words.takeIf { source.timed }?.mapIndexed { index, word ->
                    word.copy(endMs = word.endMs ?: words.getOrNull(index + 1)?.startMs ?: source.end)
                }, (translations.drop(1) + roman + listOf(ruby) + background).filter { it.isNotBlank() }.distinct(),
                endMs = source.end.takeIf { !source.timed })
        }
    } catch (_: Exception) { emptyList() }

    private fun addTime(origin: Long, offset: Long): Long {
        require(origin <= Long.MAX_VALUE - offset)
        return origin + offset
    }

    private fun time(value: String): Long {
        require(value.length <= 32)
        val parts = value.split(':')
        val seconds = if (parts.size > 1) {
            require(parts.size in 2..3 && parts.dropLast(1).all { it.all(Char::isDigit) && it.isNotEmpty() })
            require(number.matches(parts.last()) && parts.last().toBigDecimal() < BigDecimal(60))
            require(parts[parts.lastIndex - 1].toBigDecimal() < BigDecimal(60))
            parts.fold(BigDecimal.ZERO) { total, part -> total * BigDecimal(60) + part.toBigDecimal() } * BigDecimal(1000)
        } else {
            val unit = when {
                value.endsWith("ms") -> "ms" to 1L
                value.endsWith("h") -> "h" to 3_600_000L
                value.endsWith("m") -> "m" to 60_000L
                value.endsWith("s") -> "s" to 1000L
                else -> "" to 1000L
            }
            val numeric = value.removeSuffix(unit.first)
            require(number.matches(numeric))
            numeric.toBigDecimal() * BigDecimal(unit.second)
        }
        return seconds.setScale(0, RoundingMode.DOWN).longValueExact()
    }
}
