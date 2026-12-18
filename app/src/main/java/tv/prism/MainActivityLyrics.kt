package tv.prism

import androidx.lifecycle.lifecycleScope
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import tv.prism.library.Song
import tv.prism.lyrics.LyricLine
import tv.prism.lyrics.LyricLookup
import tv.prism.lyrics.LyricPayload
import tv.prism.lyrics.LyricProbe
import tv.prism.lyrics.LyricProbeState
import tv.prism.lyrics.LyricSources
import tv.prism.lyrics.LyricStatus
import tv.prism.lyrics.Lyrics
import tv.prism.lyrics.isInstrumentalLyric
import tv.prism.playback.RaceOutcome
import tv.prism.playback.RaceResult
import tv.prism.playback.headStartRace
import tv.prism.sources.CallPriority
import tv.prism.sources.Plugin

internal fun MainActivity.statusForLyric(payload: LyricPayload?, parsed: List<LyricLine>): LyricStatus = when {
    payload == null || !payload.hasContent -> LyricStatus.Empty()
    parsed.isNotEmpty() -> LyricStatus.Ready
    payload.text.trimStart('\uFEFF', ' ', '\t', '\r', '\n').startsWith("<") -> LyricStatus.Empty("暂无可用歌词")
    isInstrumentalLyric(payload.text) -> LyricStatus.Empty("纯音乐 · 暂无歌词")
    else -> LyricStatus.Empty()
}

internal suspend fun MainActivity.primaryLyricRacer(
    plugin: Plugin?,
    song: Song,
    priority: CallPriority = CallPriority.PLAYBACK,
): RaceOutcome<LyricPayload> = try {
    val payload = withTimeout(15_000L) { pluginLyric(plugin, song, priority = priority) }
    val valid = payload != null && payload.hasContent && (
        (payload.text.isNotBlank() && isInstrumentalLyric(payload.text)) ||
            withContext(Dispatchers.Default) { payload.lines().isNotEmpty() }
    )
    if (valid) RaceOutcome.Hit(payload!!) else RaceOutcome.Miss
} catch (_: TimeoutCancellationException) {
    RaceOutcome.Failed()
} catch (e: kotlinx.coroutines.CancellationException) {
    if (!currentCoroutineContext().isActive) throw e
    RaceOutcome.Failed(e)
} catch (e: Exception) {
    RaceOutcome.Failed(e)
}

internal suspend fun externalLyricRacer(song: Song, externalSources: Set<String>): RaceOutcome<LyricPayload> =
    when (val external = LyricSources.fetchExternal(song, externalSources)) {
        is LyricLookup.Found -> RaceOutcome.Hit(external.payload)
        LyricLookup.Missing -> RaceOutcome.Miss
        LyricLookup.Failed -> RaceOutcome.Failed()
    }

internal fun shouldTreatExhaustedLyricRaceAsError(
    hasPrimaryLyric: Boolean,
    primary: RaceOutcome<*>,
    fallback: RaceOutcome<*>?,
): Boolean = primary is RaceOutcome.Failed || (!hasPrimaryLyric && fallback is RaceOutcome.Failed)

internal enum class LyricPayloadTier {
    EMPTY,
    UNTIMED,
    TIMED_OR_INSTRUMENTAL,
}

internal enum class LyricQualityTier {
    EMPTY,
    INSTRUMENTAL,
    UNTIMED,
    TIMED,
    WORD_TIMED,
}

internal data class LyricQualityRank(
    val tier: LyricQualityTier,
    val hasSupportingText: Boolean = false,
) : Comparable<LyricQualityRank> {
    override fun compareTo(other: LyricQualityRank): Int {
        val tierDiff = tier.ordinal.compareTo(other.tier.ordinal)
        if (tierDiff != 0) return tierDiff
        return hasSupportingText.compareTo(other.hasSupportingText)
    }
}

internal fun lyricQualityRank(
    lines: List<LyricLine>,
    rawText: String = "",
    status: LyricStatus? = null,
): LyricQualityRank {
    if (lines.isEmpty()) {
        val instrumental = (rawText.isNotBlank() && isInstrumentalLyric(rawText)) ||
            (status is LyricStatus.Empty && status.message.contains("纯音乐"))
        return LyricQualityRank(
            tier = if (instrumental) LyricQualityTier.INSTRUMENTAL else LyricQualityTier.EMPTY,
        )
    }
    val hasWords = lines.any { !it.isCredit && !it.words.isNullOrEmpty() }
    val hasTimed = lines.any { it.isTimed }
    val hasSupporting = lines.any { !it.isCredit && it.supportingLines.isNotEmpty() }
    val tier = when {
        hasWords -> LyricQualityTier.WORD_TIMED
        hasTimed -> LyricQualityTier.TIMED
        else -> LyricQualityTier.UNTIMED
    }
    return LyricQualityRank(tier, hasSupportingText = hasSupporting)
}

internal fun classifyLyricPayload(payload: LyricPayload?): LyricPayloadTier {
    if (payload == null || !payload.hasContent) return LyricPayloadTier.EMPTY
    if (payload.text.isNotBlank() && isInstrumentalLyric(payload.text)) {
        return LyricPayloadTier.TIMED_OR_INSTRUMENTAL
    }
    val lines = payload.lines()
    return when {
        lines.isEmpty() -> LyricPayloadTier.EMPTY
        lines.any { it.isTimed } -> LyricPayloadTier.TIMED_OR_INSTRUMENTAL
        else -> LyricPayloadTier.UNTIMED
    }
}

/**
 * Races [primary] against [fallback] using [headStartRace] while preferring timed scrolling lyrics:
 * - Timed (or pure instrumental) primary lyrics win immediately without triggering fallback.
 * - Untimed plain-text primary lyrics are preserved as a guaranteed fallback while yielding
 *   [RaceOutcome.Miss] so enabled fallback sources can upgrade the song to timed scrolling lyrics.
 * - Untimed fallback lyrics never cancel an in-flight primary or replace untimed primary lyrics,
 *   and are only returned when neither primary nor any fallback provides timed lyrics.
 */
internal suspend fun resolveLyricRaceWithTimedPreference(
    headStartMs: Long,
    hasPrimaryLyric: Boolean,
    primary: suspend () -> RaceOutcome<LyricPayload>,
    fallback: suspend () -> RaceOutcome<LyricPayload>,
    classify: suspend (LyricPayload) -> LyricPayloadTier = { payload ->
        withContext(Dispatchers.Default) { classifyLyricPayload(payload) }
    },
): LyricPayload? {
    val untimedPrimary = AtomicReference<LyricPayload?>(null)
    val untimedFallback = AtomicReference<LyricPayload?>(null)
    return when (val race = headStartRace(
        headStartMs = headStartMs,
        primary = {
            when (val out = primary()) {
                is RaceOutcome.Hit -> when (classify(out.value)) {
                    LyricPayloadTier.TIMED_OR_INSTRUMENTAL -> out
                    LyricPayloadTier.UNTIMED -> {
                        untimedPrimary.compareAndSet(null, out.value)
                        RaceOutcome.Miss
                    }
                    LyricPayloadTier.EMPTY -> RaceOutcome.Miss
                }
                else -> out
            }
        },
        fallback = {
            when (val out = fallback()) {
                is RaceOutcome.Hit -> when (classify(out.value)) {
                    LyricPayloadTier.TIMED_OR_INSTRUMENTAL -> out
                    LyricPayloadTier.UNTIMED -> {
                        untimedFallback.compareAndSet(null, out.value)
                        RaceOutcome.Miss
                    }
                    LyricPayloadTier.EMPTY -> RaceOutcome.Miss
                }
                else -> out
            }
        },
    )) {
        is RaceResult.Won -> race.value
        is RaceResult.Exhausted -> {
            untimedPrimary.get()
                ?: untimedFallback.get()
                ?: if (shouldTreatExhaustedLyricRaceAsError(hasPrimaryLyric, race.primary, race.fallback)) {
                    error("歌词获取失败")
                } else {
                    null
                }
        }
    }
}

internal suspend fun MainActivity.resolveLyricsForTrack(
    plugin: Plugin?,
    song: Song,
    priority: CallPriority = CallPriority.PLAYBACK,
): LyricPayload? {
    val external = enabledExternalLyricSources()
    val hasOtherLyricSearch = lyricPluginSearch &&
        plugins.state.value.plugins.any { it.id != song.pluginId && it.canSearchLyrics() }
    if (!hasOtherLyricSearch && external.isEmpty()) return pluginLyric(plugin, song, priority)
    val hasPrimaryLyric = plugin != null && plugin.capabilities.has("lyric")
    return resolveLyricRaceWithTimedPreference(
        headStartMs = lyricHeadStartMs,
        hasPrimaryLyric = hasPrimaryLyric,
        primary = { primaryLyricRacer(plugin, song, priority) },
        fallback = {
            when {
                !hasOtherLyricSearch -> externalLyricRacer(song, external)
                external.isEmpty() -> searchOtherLyrics(song, priority)
                else -> {
                    val untimedAlt = AtomicReference<LyricPayload?>(null)
                    suspend fun timedOnly(racer: suspend () -> RaceOutcome<LyricPayload>): RaceOutcome<LyricPayload> =
                        when (val out = racer()) {
                            is RaceOutcome.Hit -> when (withContext(Dispatchers.Default) { classifyLyricPayload(out.value) }) {
                                LyricPayloadTier.TIMED_OR_INSTRUMENTAL -> out
                                LyricPayloadTier.UNTIMED -> {
                                    untimedAlt.compareAndSet(null, out.value)
                                    RaceOutcome.Miss
                                }
                                LyricPayloadTier.EMPTY -> RaceOutcome.Miss
                            }
                            else -> out
                        }
                    when (val alternatives = headStartRace(
                        headStartMs = 0,
                        primary = { timedOnly { searchOtherLyrics(song, priority) } },
                        fallback = { timedOnly { externalLyricRacer(song, external) } },
                    )) {
                        is RaceResult.Won -> RaceOutcome.Hit(alternatives.value)
                        is RaceResult.Exhausted -> {
                            untimedAlt.get()?.let { RaceOutcome.Hit(it) }
                                ?: if (alternatives.bothFailed()) RaceOutcome.Failed() else RaceOutcome.Miss
                        }
                    }
                }
            }
        },
    )
}

private fun RaceResult.Exhausted.bothFailed() = primary is RaceOutcome.Failed && fallback is RaceOutcome.Failed

internal fun inlineSuppliedLyric(song: Song): String {
    val raw = (song.data.opt("rawLrc") as? String)?.trim().orEmpty()
    if (raw.isNotBlank()) return raw
    val lrc = (song.data.opt("lrc") as? String)?.trim().orEmpty()
    if (lrc.isBlank()) return ""
    if (lrc.startsWith("http://", ignoreCase = true) || lrc.startsWith("https://", ignoreCase = true)) return ""
    return lrc
}

internal fun MainActivity.applyPreloadedLyrics(pre: PreloadedTrack) {
    if (pre.lyricResolved && pre.lyricPreferencesRevision == lyricPreferencesRevision) {
        lyricJob?.cancel()
        lyricToken++
        lyricSourceOverride = null
        lyricOverrideKey = pre.streamSong.key
        if (lyricProbeKey != pre.streamSong.key) {
            lyricProbeJob?.cancel()
            lyricProbes = emptyMap()
            lyricProbeKey = ""
        }
        lyricSongKey = pre.streamSong.key
        lyrics = pre.parsedLyrics
        lyricSourceLabel = pre.lyrics?.source.orEmpty()
        lyricActiveSource = pre.lyrics?.sourceId.orEmpty()
        lyricStatus = pre.lyricStatus
    } else {
        loadLyrics(pre.plugin, pre.streamSong)
    }
}

internal fun shouldKeepManualSearchedLyrics(
    keepExistingIfBetter: Boolean,
    existingRank: LyricQualityRank,
    lyricSourceOverride: String?,
): Boolean = keepExistingIfBetter &&
    existingRank.tier > LyricQualityTier.EMPTY &&
    lyricSourceOverride == SEARCHED_LYRIC

internal fun MainActivity.loadLyricsImpl(
    plugin: Plugin?,
    song: Song,
    keepExistingIfBetter: Boolean = false,
) {
    val existingLyrics = lyrics
    val existingStatus = lyricStatus
    val existingRank = lyricQualityRank(existingLyrics, status = existingStatus)
    if (shouldKeepManualSearchedLyrics(keepExistingIfBetter, existingRank, lyricSourceOverride)) {
        lyricJob?.cancel()
        ++lyricToken
        return
    }
    val preserveCurrent = keepExistingIfBetter && existingRank.tier > LyricQualityTier.EMPTY
    lyricJob?.cancel()
    val token = ++lyricToken
    if (!preserveCurrent) {
        lyricSongKey = song.key
        if (lyricOverrideKey != song.key || lyricSourceOverride == SEARCHED_LYRIC) {
            lyricSourceOverride = null
            lyricOverrideKey = song.key
        }
        if (lyricProbeKey != song.key) {
            lyricProbeJob?.cancel()
            lyricProbes = emptyMap()
            lyricProbeKey = ""
        }
    }
    lyricJob = lifecycleScope.launch {
        if (!preserveCurrent) {
            if (keepExistingIfBetter) {
                lyricCalibrationMs = tv.prism.lyrics.LyricCalibration.load(this@loadLyricsImpl, song.key)
            }
            lyrics = emptyList()
            lyricSourceLabel = ""
            lyricActiveSource = ""
            lyricStatus = LyricStatus.Loading
        }
        try {
            val externalSources = enabledExternalLyricSources()
            val override = lyricSourceOverride
                ?.takeIf { !preserveCurrent || lyricOverrideKey == song.key }
                ?.takeIf { it == LyricSources.PLUGIN || it in externalSources }
            val payload = when (override) {
                null -> resolveLyricsForTrack(plugin, song)
                LyricSources.PLUGIN -> pluginLyric(plugin, song)
                else -> when (val found = LyricSources.lookup(override, song)) {
                    is LyricLookup.Found -> found.payload
                    LyricLookup.Missing -> null
                    LyricLookup.Failed -> error("歌词源连接失败")
                }
            }
            if (token != lyricToken) return@launch
            if (payload == null || !payload.hasContent) {
                if (!preserveCurrent) {
                    lyrics = emptyList()
                    lyricStatus = if (song.pluginId == "local" && externalSources.isEmpty() && !lyricPluginSearch) {
                        LyricStatus.Empty("本地文件暂无歌词", local = true)
                    } else {
                        LyricStatus.Empty()
                    }
                }
                return@launch
            }
            val parsed = withContext(Dispatchers.Default) { payload.lines() }
            if (token != lyricToken) return@launch
            if (preserveCurrent) {
                val newRank = lyricQualityRank(parsed, rawText = payload.text)
                if (newRank <= existingRank) return@launch
                lyricSongKey = song.key
                if (lyricOverrideKey != song.key || lyricSourceOverride == SEARCHED_LYRIC) {
                    lyricSourceOverride = null
                    lyricOverrideKey = song.key
                }
                if (lyricProbeKey != song.key) {
                    lyricProbeJob?.cancel()
                    lyricProbes = emptyMap()
                    lyricProbeKey = ""
                }
                lyricCalibrationMs = tv.prism.lyrics.LyricCalibration.load(this@loadLyricsImpl, song.key)
            }
            publishParsedLyric(payload, parsed, token)
        } catch (e: kotlinx.coroutines.CancellationException) {
            if (!currentCoroutineContext().isActive) throw e
            if (token == lyricToken && !preserveCurrent) { lyrics = emptyList(); lyricStatus = LyricStatus.Error }
        } catch (_: Exception) {
            if (token == lyricToken && !preserveCurrent) { lyrics = emptyList(); lyricStatus = LyricStatus.Error }
        }
    }
}

private fun MainActivity.publishParsedLyric(payload: LyricPayload, parsed: List<LyricLine>, token: Int) {
    if (token != lyricToken) return
    lyrics = parsed
    lyricSourceLabel = payload.source
    lyricActiveSource = payload.sourceId
    lyricStatus = statusForLyric(payload, parsed)
}

private suspend fun MainActivity.publishLyric(payload: LyricPayload, token: Int) {
    val parsed = withContext(Dispatchers.Default) { payload.lines() }
    publishParsedLyric(payload, parsed, token)
}

private suspend fun MainActivity.pluginLyric(
    plugin: Plugin?,
    song: Song,
    priority: CallPriority = CallPriority.PLAYBACK,
): LyricPayload? {
    val supplied = inlineSuppliedLyric(song)
    val embedded = supplied.takeIf { it.isNotBlank() }?.let {
        LyricPayload(it, source = LyricSources.label(LyricSources.PLUGIN), sourceId = LyricSources.PLUGIN)
    }
    if (plugin == null || !plugin.capabilities.has("lyric")) return embedded
    val payload = try {
        getPluginLyric(plugin, song, priority)
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException && !currentCoroutineContext().isActive) throw e
        return embedded ?: throw e
    } ?: return embedded
    if (embedded != null && !isInstrumentalLyric(payload.text) &&
        withContext(Dispatchers.Default) { payload.lines().isEmpty() }) return embedded
    return payload
}

internal suspend fun MainActivity.getPluginLyric(
    plugin: Plugin,
    song: Song,
    priority: CallPriority,
): LyricPayload? {
    val result = plugins.client.call(
        plugin.source,
        plugin.variables,
        "getLyric",
        JSONArray().put(song.data),
        plugin.id,
        priority = priority,
    ) as? JSONObject
        ?: return null
    val rawLrc = (result.opt("rawLrc") as? String).orEmpty()
    val translation = (result.opt("translation") as? String).orEmpty()
    val romanization = (result.opt("romanization") as? String).orEmpty()
    val linesArray = result.optJSONArray("lines")
    val structured = if (linesArray != null) {
        withContext(Dispatchers.Default) {
            Lyrics.parseStructured(linesArray, translation, romanization)
        }.takeIf { lines -> lines.any { !it.isCredit } }
    } else null
    if (structured == null && rawLrc.isBlank()) return null
    return LyricPayload(
        text = rawLrc,
        translation = translation,
        source = LyricSources.label(LyricSources.PLUGIN),
        sourceId = LyricSources.PLUGIN,
        timedLines = structured,
        romanization = romanization,
    )
}

internal fun MainActivity.enabledExternalLyricSourcesImpl(): Set<String> = buildSet {
    if (lyricLrclib) add(LyricSources.LRCLIB)
    if (lyricKugou) add(LyricSources.KUGOU)
    if (lyricNetease) add(LyricSources.NETEASE)
}

internal fun MainActivity.refreshLyricSources() {
    lyricPreferencesRevision++
    lyricProbeJob?.cancel()
    lyricProbeKey = ""
    lyricProbes = emptyMap()
    if (lyricSourceOverride != LyricSources.PLUGIN && lyricSourceOverride !in enabledExternalLyricSources())
        lyricSourceOverride = null
    val song = playbackSong() ?: return
    val plugin = plugins.state.value.plugins.firstOrNull { it.id == song.pluginId }
    loadLyrics(plugin, song)
}

internal fun MainActivity.selectLyricSourceImpl(source: String?) {
    if (source != null && source != LyricSources.PLUGIN && source !in enabledExternalLyricSources()) return
    val song = playbackSong() ?: return
    val plugin = plugins.state.value.plugins.firstOrNull { it.id == song.pluginId }
    lyricSourceOverride = source
    lyricOverrideKey = song.key
    val cached = source?.takeIf { lyricProbeKey == song.key }?.let { id ->
        lyricProbes[id]?.takeIf { it.state == LyricProbeState.READY }?.payload
    }
    if (cached == null) { loadLyrics(plugin, song); return }
    lyricJob?.cancel()
    val token = ++lyricToken
    lyricSongKey = song.key
    lyricJob = lifecycleScope.launch {
        lyrics = emptyList()
        lyricSourceLabel = ""
        lyricActiveSource = ""
        lyricStatus = LyricStatus.Loading
        publishLyric(cached, token)
    }
}

private fun MainActivity.setLyricProbe(source: String, probe: LyricProbe) {
    val song = playbackSong() ?: return
    if (lyricProbeKey != song.key) return
    lyricProbes = lyricProbes + (source to probe)
}

internal fun MainActivity.probeLyricSourcesImpl() {
    val external = enabledExternalLyricSources()
    val song = playbackSong() ?: return
    val sameSong = lyricProbeKey == song.key
    val settled = sameSong && lyricProbes.isNotEmpty() &&
        lyricProbes.values.none { it.state == LyricProbeState.LOADING || it.state == LyricProbeState.FAILED }
    if (settled || (sameSong && lyricProbeJob?.isActive == true)) return
    lyricProbeJob?.cancel()
    lyricProbeKey = song.key
    val plugin = plugins.state.value.plugins.firstOrNull { it.id == song.pluginId }
    lyricProbes = (listOf(LyricSources.PLUGIN) + external).associateWith { id ->
        /* 重试只补没问到的源：已经拿到的结果留着，列表不会整体闪回「查询中」。 */
        (if (sameSong) lyricProbes[id]?.takeIf {
            it.state == LyricProbeState.READY || it.state == LyricProbeState.EMPTY ||
                it.state == LyricProbeState.UNSUPPORTED
        } else null) ?: LyricProbe(LyricProbeState.LOADING)
    }
    val pending = lyricProbes.filterValues { it.state == LyricProbeState.LOADING }.keys
    lyricProbeJob = lifecycleScope.launch {
        if (LyricSources.PLUGIN in pending) launch {
            val probe = if (inlineSuppliedLyric(song).isNotBlank() || plugin?.capabilities?.has("lyric") == true) {
                try {
                    val payload = pluginLyric(plugin, song)
                    if (payload != null && withContext(Dispatchers.Default) { payload.lines().isNotEmpty() })
                        LyricProbe(LyricProbeState.READY, payload)
                    else LyricProbe(LyricProbeState.EMPTY)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    if (!currentCoroutineContext().isActive) throw e
                    LyricProbe(LyricProbeState.FAILED)
                } catch (_: Exception) {
                    LyricProbe(LyricProbeState.FAILED)
                }
            } else {
                LyricProbe(LyricProbeState.UNSUPPORTED)
            }
            setLyricProbe(LyricSources.PLUGIN, probe)
        }
        external.forEach { id ->
            if (id !in pending) return@forEach
            launch {
                val probe = when (val result = LyricSources.lookup(id, song)) {
                    is LyricLookup.Found -> LyricProbe(LyricProbeState.READY, result.payload)
                    LyricLookup.Missing -> LyricProbe(LyricProbeState.EMPTY)
                    LyricLookup.Failed -> LyricProbe(LyricProbeState.FAILED)
                }
                setLyricProbe(id, probe)
            }
        }
    }
}
