package tv.prism.lyrics

import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.composer.Composer
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.parser.ParserImpl
import org.yaml.snakeyaml.reader.StreamReader
import org.yaml.snakeyaml.resolver.Resolver

internal fun parseLyricsFile(raw: String): List<LyricLine>? {
    if (raw.length !in 1..524288 || !raw.contains("lines:")) return null
    val options = LoaderOptions().apply { maxAliasesForCollections = 0 }
    val document = try {
        val composer = Composer(ParserImpl(StreamReader(raw), options), Resolver(), options)
        SafeConstructor(options).apply { setComposer(composer) }.getSingleData(Any::class.java) as? Map<*, *>
    } catch (_: RuntimeException) {
        null
    } catch (_: LinkageError) {
        null
    } ?: return null
    val rows = document["lines"] as? List<*> ?: return null
    val lines = rows.map {
        val row = it as? Map<*, *> ?: return null
        val text = row["text"] as? String ?: return null
        val start = row.millis("start_ms") ?: return null
        val end = row.millis("end_ms")?.takeIf { it > start }
        val words = (row["words"] as? List<*>)?.mapNotNull { entry ->
            val word = entry as? Map<*, *> ?: return@mapNotNull null
            val time = word.millis("start_ms") ?: return@mapNotNull null
            val part = word["text"] as? String ?: return@mapNotNull null
            LyricWord(time, part, word.millis("end_ms")?.takeIf { it > time })
        }?.takeIf { parts ->
            parts.size > 1 && parts.first().startMs >= start &&
                (end == null || parts.last().startMs < end) &&
                parts.zipWithNext().all { (a, b) -> a.startMs < b.startMs } &&
                parts.joinToString("") { it.text }.trim() == text.trim()
        }
        LyricLine(start, text, words = words, endMs = end)
    }
    return lines.sortedBy { it.timeMs }.takeIf { lines.any { it.words != null } }
}

private fun Map<*, *>.millis(key: String) =
    (this[key] as? Number)?.toLong()?.takeIf { it >= 0 }
