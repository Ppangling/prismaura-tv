package tv.prism

import androidx.lifecycle.lifecycleScope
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
    plugin: Plugin,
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

internal suspend fun MainActivity.resolveLyricsForTrack(
    plugin: Plugin,
    song: Song,
    priority: CallPriority = CallPriority.PLAYBACK,
): LyricPayload? {
    val externalSources = enabledExternalLyricSources()
    if (externalSources.isEmpty()) return pluginLyric(plugin, song, priority = priority)
    return when (val race = headStartRace(
        headStartMs = lyricHeadStartMs,
        enableFallback = true,
        primary = { primaryLyricRacer(plugin, song, priority = priority) },
        fallback = { externalLyricRacer(song, externalSources) },
    )) {
        is RaceResult.Won -> race.value.takeIf { it.hasContent }
        is RaceResult.Exhausted -> null
    }
}

internal fun MainActivity.applyPreloadedLyrics(pre: MainActivity.PreloadedTrack) {
    if (pre.lyricResolved) {
        lyricJob?.cancel()
        lyricToken++
        lyricSourceOverride = null
        lyricOverrideKey = pre.streamSong.key
        if (lyricProbeKey != pre.streamSong.key) {
            lyricProbeJob?.cancel()
            lyricProbes = emptyMap()
            lyricProbeKey = ""
        }
        lyrics = pre.parsedLyrics
        lyricSourceLabel = pre.lyrics?.source.orEmpty()
        lyricActiveSource = pre.lyrics?.sourceId.orEmpty()
        lyricStatus = pre.lyricStatus
    } else {
        loadLyrics(pre.plugin, pre.streamSong)
    }
}

internal fun MainActivity.loadLyricsImpl(plugin: Plugin?, song: Song) {
    lyricJob?.cancel()
    val token = ++lyricToken
    if (lyricOverrideKey != song.key) { lyricSourceOverride = null; lyricOverrideKey = song.key }
    if (lyricProbeKey != song.key) {
        lyricProbeJob?.cancel()
        lyricProbes = emptyMap()
        lyricProbeKey = ""
    }
    lyricJob = lifecycleScope.launch {
        lyrics = emptyList()
        lyricSourceLabel = ""
        lyricActiveSource = ""
        lyricStatus = LyricStatus.Loading
        try {
            val externalSources = enabledExternalLyricSources()
            val override = lyricSourceOverride?.takeIf { it == LyricSources.PLUGIN || it in externalSources }
            val supplied = song.data.optString("rawLrc").ifBlank { song.data.optString("lrc") }
            val payload = when {
                override == LyricSources.PLUGIN -> {
                    if (supplied.isNotBlank()) {
                        LyricPayload(supplied, source = LyricSources.label(LyricSources.PLUGIN), sourceId = LyricSources.PLUGIN)
                    } else if (plugin != null) {
                        pluginLyric(plugin, song)
                    } else null
                }
                override != null -> when (val found = LyricSources.lookup(override, song)) {
                    is LyricLookup.Found -> found.payload
                    LyricLookup.Missing -> null
                    LyricLookup.Failed -> error("歌词源连接失败")
                }
                plugin == null -> {
                    if (supplied.isNotBlank()) {
                        LyricPayload(supplied, source = LyricSources.label(LyricSources.PLUGIN), sourceId = LyricSources.PLUGIN)
                    } else if (externalSources.isNotEmpty()) {
                        when (val ext = externalLyricRacer(song, externalSources)) {
                            is RaceOutcome.Hit -> ext.value
                            is RaceOutcome.Failed -> error("歌词源连接失败")
                            RaceOutcome.Miss -> null
                        }
                    } else null
                }
                externalSources.isEmpty() -> pluginLyric(plugin, song)
                else -> when (val race = headStartRace(
                    headStartMs = lyricHeadStartMs,
                    enableFallback = true,
                    primary = { primaryLyricRacer(plugin, song) },
                    fallback = { externalLyricRacer(song, externalSources) },
                )) {
                    is RaceResult.Won -> race.value
                    is RaceResult.Exhausted -> when {
                        race.fallback is RaceOutcome.Failed -> error("歌词源连接失败")
                        race.fallback is RaceOutcome.Miss && race.primary is RaceOutcome.Failed -> error("插件歌词获取失败")
                        else -> null
                    }
                }
            }
            if (token != lyricToken) return@launch
            if (payload == null || !payload.hasContent) {
                lyrics = emptyList()
                lyricStatus = if (song.pluginId == "local" && externalSources.isEmpty()) {
                    LyricStatus.Empty("本地文件暂无歌词", local = true)
                } else {
                    LyricStatus.Empty()
                }
                return@launch
            }
            publishLyric(payload, token)
        } catch (e: kotlinx.coroutines.CancellationException) {
            if (!currentCoroutineContext().isActive) throw e
            if (token == lyricToken) { lyrics = emptyList(); lyricStatus = LyricStatus.Error }
        } catch (_: Exception) { if (token == lyricToken) { lyrics = emptyList(); lyricStatus = LyricStatus.Error } }
    }
}

private suspend fun MainActivity.publishLyric(payload: LyricPayload, token: Int) {
    val parsed = withContext(Dispatchers.Default) { payload.lines() }
    if (token != lyricToken) return
    lyrics = parsed
    lyricSourceLabel = payload.source
    lyricActiveSource = payload.sourceId
    lyricStatus = when {
        parsed.isNotEmpty() -> LyricStatus.Ready
        payload.text.trimStart('\uFEFF', ' ', '\t', '\r', '\n').startsWith("<") -> LyricStatus.Empty("暂无可用歌词")
        isInstrumentalLyric(payload.text) -> LyricStatus.Empty("纯音乐 · 暂无歌词")
        else -> LyricStatus.Empty()
    }
}

private fun isInstrumentalLyric(text: String): Boolean =
    text.trim() in setOf("纯音乐，请欣赏", "纯音乐", "Instrumental")

private suspend fun MainActivity.pluginLyric(
    plugin: Plugin,
    song: Song,
    priority: CallPriority = CallPriority.PLAYBACK,
): LyricPayload? {
    val supplied = song.data.optString("rawLrc").ifBlank { song.data.optString("lrc") }
    if (supplied.isNotBlank()) return LyricPayload(supplied,
        source = LyricSources.label(LyricSources.PLUGIN), sourceId = LyricSources.PLUGIN)
    if (!plugin.capabilities.has("lyric")) return null
    val result = plugins.client.call(
        plugin.source,
        plugin.variables,
        "getLyric",
        JSONArray().put(song.data),
        plugin.id,
        priority = priority,
    ) as? JSONObject
        ?: return null
    val rawLrc = if (result.isNull("rawLrc")) "" else result.optString("rawLrc")
    val translation = if (result.isNull("translation")) "" else result.optString("translation")
    val romanization = if (result.isNull("romanization")) "" else result.optString("romanization")
    val linesArray = result.optJSONArray("lines")
    val structured = if (linesArray != null) {
        withContext(Dispatchers.Default) {
            Lyrics.parseStructured(linesArray, translation, romanization)
        }.takeIf { it.isNotEmpty() }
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
    val cached = source?.let { id ->
        lyricProbes[id]?.takeIf { it.state == LyricProbeState.READY }?.payload
    }
    if (cached == null) { loadLyrics(plugin, song); return }
    lyricJob?.cancel()
    val token = ++lyricToken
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
    if (external.isEmpty()) return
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
            val supplied = song.data.optString("rawLrc").ifBlank { song.data.optString("lrc") }
            val probe = if (supplied.isNotBlank()) {
                LyricProbe(
                    LyricProbeState.READY,
                    LyricPayload(supplied, source = LyricSources.label(LyricSources.PLUGIN), sourceId = LyricSources.PLUGIN),
                )
            } else if (plugin != null && plugin.capabilities.has("lyric")) {
                try {
                    val payload = pluginLyric(plugin, song)
                    if (payload != null && payload.hasContent) LyricProbe(LyricProbeState.READY, payload)
                    else LyricProbe(LyricProbeState.EMPTY)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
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
