package tv.prism.playback

import androidx.media3.common.Metadata
import androidx.media3.container.MdtaMetadataEntry
import androidx.media3.extractor.metadata.id3.CommentFrame
import androidx.media3.extractor.metadata.id3.InternalFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import java.nio.charset.StandardCharsets
import kotlin.math.log10
import kotlin.math.pow
import org.json.JSONObject
import tv.prism.library.Song

internal const val LOUDNESS_LUFS_EXTRA = "prism.audio.loudness_lufs"
internal const val LOUDNESS_PEAK_DBFS_EXTRA = "prism.audio.peak_dbfs"
internal const val DEFAULT_LOUDNESS_TARGET_LUFS = -16

internal val ALLOWED_LOUDNESS_TARGET_LUFS = setOf(-14, -16, -18)

/**
 * Platform-agnostic objective loudness metadata aligned with MusicFree #748:
 * - [loudnessLufs]: integrated loudness in LUFS (ITU-R BS.1770), valid range [-70, 0].
 * - [peakDbfs]: maximum absolute peak across channels in dBFS (true peak preferred), valid range [-60, +6].
 *   Note that `0.0` represents valid full-scale peak and is never treated as missing.
 */
internal data class AudioLoudnessMetadata(
    val loudnessLufs: Double? = null,
    val peakDbfs: Double? = null,
) {
    val isEmpty: Boolean get() = loudnessLufs == null && peakDbfs == null

    fun mergeWithFallback(fallback: AudioLoudnessMetadata?): AudioLoudnessMetadata? {
        if (fallback == null || fallback.isEmpty) return takeUnless { isEmpty }
        val merged = AudioLoudnessMetadata(
            loudnessLufs = loudnessLufs ?: fallback.loudnessLufs,
            peakDbfs = peakDbfs ?: fallback.peakDbfs,
        )
        return merged.takeUnless { it.isEmpty }
    }
}

internal object AudioLoudness {
    const val MIN_LOUDNESS_LUFS = -70.0
    const val MAX_LOUDNESS_LUFS = 0.0
    const val MIN_PEAK_DBFS = -60.0
    const val MAX_PEAK_DBFS = 6.0

    /** Standard -1.0 dBTP ceiling prevents DAC and resampler inter-sample clipping when boosting quiet tracks. */
    const val TRUE_PEAK_CEILING_DBFS = -1.0
    const val MAX_BOOST_DB = 12.0
    const val MAX_CUT_DB = -24.0

    private const val REPLAYGAIN_REFERENCE_LUFS = -18.0
    private const val R128_REFERENCE_LUFS = -23.0
    private const val SOUND_CHECK_REFERENCE_LUFS = -16.0
    private val gainDbPattern = Regex("^\\s*([+-]?\\d+(?:\\.\\d+)?)\\s*(?:dB)?\\s*$", RegexOption.IGNORE_CASE)

    fun sanitizeLoudnessLufs(value: Double?): Double? =
        value?.takeIf { it.isFinite() && it in MIN_LOUDNESS_LUFS..MAX_LOUDNESS_LUFS }

    fun sanitizePeakDbfs(value: Double?): Double? =
        value?.takeIf { it.isFinite() && it in MIN_PEAK_DBFS..MAX_PEAK_DBFS }

    fun sanitize(loudnessLufs: Double?, peakDbfs: Double?): AudioLoudnessMetadata? {
        val lufs = sanitizeLoudnessLufs(loudnessLufs)
        val peak = sanitizePeakDbfs(peakDbfs)
        return if (lufs == null && peak == null) null else AudioLoudnessMetadata(lufs, peak)
    }

    private fun parseFiniteJsonNumber(raw: Any?): Double? = when (raw) {
        is Number -> raw.toDouble().takeIf { it.isFinite() }
        else -> null
    }

    /** Parses optional MusicFree #748 `loudness` (LUFS) and `peak` (dBFS) fields from a MediaSource object. */
    fun parseMediaSource(source: JSONObject?): AudioLoudnessMetadata? {
        if (source == null) return null
        return sanitize(
            loudnessLufs = parseFiniteJsonNumber(source.opt("loudness")),
            peakDbfs = parseFiniteJsonNumber(source.opt("peak")),
        )
    }

    /**
     * Resolves loudness metadata for a resolved stream:
     * 1. Explicit fields on the `getMediaSource` result take precedence.
     * 2. Missing fields fall back to embedded `MusicItem.source[quality]` (MusicFree standard)
     *    or `MusicItem.qualities[quality]` for the exact matching quality tier only.
     */
    fun resolveForSong(song: Song, source: JSONObject, requestedQuality: String = ""): AudioLoudnessMetadata? {
        val direct = parseMediaSource(source)
        if (direct?.loudnessLufs != null && direct.peakDbfs != null) return direct
        val tierKey = source.optString("quality").trim().ifBlank { requestedQuality.trim() }
        if (tierKey.isBlank()) return direct
        val fromSourceMap = parseMediaSource(findTierObject(song.data.optJSONObject("source"), tierKey))
        val fromQualitiesMap = parseMediaSource(findTierObject(song.data.optJSONObject("qualities"), tierKey))
        val embedded = fromSourceMap?.mergeWithFallback(fromQualitiesMap) ?: fromQualitiesMap
        return direct?.mergeWithFallback(embedded) ?: embedded
    }

    private fun findTierObject(container: JSONObject?, quality: String): JSONObject? {
        if (container == null || quality.isBlank()) return null
        container.optJSONObject(quality)?.let { return it }
        val keys = container.keys()
        while (keys.hasNext()) {
            val candidate = keys.next()
            if (candidate.equals(quality, ignoreCase = true)) {
                return container.optJSONObject(candidate)
            }
        }
        return null
    }

    /**
     * Computes target linear gain in dB for the audio processor:
     * - When disabled or no metadata exists: 0.0 dB (unity pass-through).
     * - When loudness is present: `targetLufs - loudnessLufs`, clamped to [MAX_CUT_DB, MAX_BOOST_DB].
     * - When peak is present (including peak-only metadata): caps gain at `TRUE_PEAK_CEILING_DBFS - peakDbfs`
     *   so hot or boosted tracks never clip above the ceiling.
     */
    fun computeGainDb(
        enabled: Boolean,
        targetLufs: Double,
        metadata: AudioLoudnessMetadata?,
    ): Double {
        if (!enabled || metadata == null || metadata.isEmpty) return 0.0
        val safeTarget = targetLufs.coerceIn(-24.0, -8.0)
        val desiredDb = metadata.loudnessLufs?.let { lufs ->
            (safeTarget - lufs).coerceIn(MAX_CUT_DB, MAX_BOOST_DB)
        } ?: 0.0
        val peakLimitedDb = metadata.peakDbfs?.let { peak ->
            val maxSafeGain = TRUE_PEAK_CEILING_DBFS - peak
            minOf(desiredDb, maxSafeGain)
        } ?: desiredDb
        return peakLimitedDb.coerceIn(MAX_CUT_DB, MAX_BOOST_DB)
    }

    fun dbToLinear(gainDb: Double): Float =
        if (gainDb == 0.0) 1.0f else 10.0.pow(gainDb / 20.0).toFloat()

    /** Parses ReplayGain, RFC 7845 EBU R128 (`R128_TRACK_GAIN`), and Apple Sound Check (`iTunNORM`) tags. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun parseContainerMetadata(metadata: Metadata?): AudioLoudnessMetadata? {
        if (metadata == null || metadata.length() == 0) return null
        var r128Lufs: Double? = null
        var replayGainLufs: Double? = null
        var soundCheckLufs: Double? = null
        var replayGainPeak: Double? = null
        var soundCheckPeak: Double? = null

        fun inspectTag(rawKey: String, rawValue: String) {
            val key = rawKey.trim()
            val value = rawValue.trim()
            if (key.isEmpty() || value.isEmpty()) return
            when {
                key.equals("R128_TRACK_GAIN", ignoreCase = true) -> {
                    r128Lufs = parseR128TrackGainLufs(value) ?: r128Lufs
                }
                key.equals("REPLAYGAIN_TRACK_GAIN", ignoreCase = true) -> {
                    replayGainLufs = parseReplayGainLufs(value) ?: replayGainLufs
                }
                key.equals("REPLAYGAIN_TRACK_PEAK", ignoreCase = true) -> {
                    replayGainPeak = parseLinearPeakDbfs(value) ?: replayGainPeak
                }
                key.equals("iTunNORM", ignoreCase = true) -> {
                    parseSoundCheck(value)?.let { sc ->
                        soundCheckLufs = sc.loudnessLufs ?: soundCheckLufs
                        soundCheckPeak = sc.peakDbfs ?: soundCheckPeak
                    }
                }
            }
        }

        for (i in 0 until metadata.length()) {
            when (val entry = metadata.get(i)) {
                is VorbisComment -> inspectTag(entry.key, entry.value)
                is TextInformationFrame -> {
                    if (entry.id.equals("TXXX", ignoreCase = true)) {
                        inspectTag(entry.description.orEmpty(), entry.values.firstOrNull().orEmpty())
                    }
                }
                is InternalFrame -> {
                    if (entry.domain.equals("com.apple.iTunes", ignoreCase = true)) {
                        inspectTag(entry.description, entry.text)
                    }
                }
                is CommentFrame -> {
                    if (entry.description.equals("iTunNORM", ignoreCase = true)) {
                        inspectTag("iTunNORM", entry.text)
                    }
                }
                is MdtaMetadataEntry -> {
                    if (entry.typeIndicator == MdtaMetadataEntry.TYPE_INDICATOR_STRING) {
                        val text = String(entry.value, StandardCharsets.UTF_8)
                        val normalizedKey = entry.key.substringAfterLast(':').substringAfterLast('.')
                        inspectTag(normalizedKey, text)
                    }
                }
            }
        }

        return sanitize(
            loudnessLufs = r128Lufs ?: replayGainLufs ?: soundCheckLufs,
            peakDbfs = replayGainPeak ?: soundCheckPeak,
        )
    }

    internal fun parseR128TrackGainLufs(raw: String): Double? {
        val q78 = raw.trim().toIntOrNull() ?: return null
        val gainDb = q78 / 256.0
        return sanitizeLoudnessLufs(R128_REFERENCE_LUFS - gainDb)
    }

    internal fun parseReplayGainLufs(raw: String): Double? {
        val match = gainDbPattern.matchEntire(raw) ?: return null
        val gainDb = match.groupValues[1].toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
        return sanitizeLoudnessLufs(REPLAYGAIN_REFERENCE_LUFS - gainDb)
    }

    internal fun parseLinearPeakDbfs(raw: String): Double? {
        val linear = raw.trim().toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return null
        return sanitizePeakDbfs(20.0 * log10(linear))
    }

    internal fun parseSoundCheck(raw: String): AudioLoudnessMetadata? {
        val tokens = raw.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.size < 8) return null
        val left = tokens[0].toLongOrNull(16) ?: return null
        val right = tokens[1].toLongOrNull(16) ?: return null
        val level = maxOf(left, right)
        val lufs = if (level > 0L) {
            sanitizeLoudnessLufs(SOUND_CHECK_REFERENCE_LUFS + 10.0 * log10(level.toDouble() / 1000.0))
        } else null
        val peakLeft = tokens[6].toLongOrNull(16) ?: 0L
        val peakRight = tokens[7].toLongOrNull(16) ?: 0L
        val peakInt = maxOf(peakLeft, peakRight)
        val peakDbfs = if (peakInt > 0L) {
            sanitizePeakDbfs(20.0 * log10(peakInt.toDouble() / 32768.0))
        } else null
        return sanitize(lufs, peakDbfs)
    }
}

internal val loudnessTargetLufsOptions: List<Pair<Int, String>> = listOf(
    -14 to "响亮（-14 LUFS）",
    -16 to "标准（-16 LUFS）",
    -18 to "柔和（-18 LUFS）",
)
