package tv.prism.remote

import org.json.JSONArray
import org.json.JSONObject
import tv.prism.canSearchLyrics
import tv.prism.library.Song
import tv.prism.playback.PlaybackPhase
import tv.prism.playback.audioQualityLabel
import tv.prism.playback.effectivePlaybackArtwork
import tv.prism.playback.fallbackPlaybackArtwork
import tv.prism.sources.AccountFeedEntryEligibility
import tv.prism.sources.ArtworkUrls
import tv.prism.sources.Plugin
import tv.prism.sources.PluginReplacement
import tv.prism.sources.Plugins
import tv.prism.sources.accountFeedEligibility
import tv.prism.sources.accountFeedSessionRevision
import tv.prism.sources.accountFeedStateVersion
import tv.prism.sources.cachedAccountInfo
import tv.prism.sources.isCredentialKey
import tv.prism.ui.qualityTagOf
import java.util.Locale

private val IPV4_PRIVATE_172_RE = Regex("^172\\.(1[6-9]|2\\d|3[0-1])\\..*")

/**
 * Sanitizes and downsizes public HTTP(S) artwork URLs for the phone H5 remote.
 * Rejects private/loopback/link-local hosts so plugin metadata cannot probe LAN endpoints via `<img>`.
 */
internal fun remoteThumbnailUrl(rawUrl: String): String {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty() || trimmed.length > 1024) return ""
    if (!trimmed.startsWith("https://", ignoreCase = true) && !trimmed.startsWith("http://", ignoreCase = true)) return ""
    if (trimmed.any { it <= ' ' || it == '"' || it == '\'' || it == '<' || it == '>' }) return ""
    val authority = trimmed.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
    val host = authority.substringAfterLast('@').let { h ->
        if (h.startsWith('[')) return "" // Reject IPv6 literals (loopback/ULA) for simplicity
        h.substringBefore(':').lowercase(Locale.ROOT)
    }
    if (host.isEmpty() || '.' !in host ||
        host == "localhost" || host.endsWith(".local") || host.endsWith(".lan") ||
        host.startsWith("127.") || host.startsWith("10.") || host.startsWith("192.168.") ||
        host.startsWith("169.254.") || host.startsWith("0.") || IPV4_PRIVATE_172_RE.matches(host)
    ) return ""
    return ArtworkUrls.thumbnailOrNull(trimmed, 240) ?: trimmed
}

internal class PhoneSnapshotMemo {
    private val queueMemos = object : LinkedHashMap<Any, JSONArray>(12, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Any, JSONArray>?): Boolean = size > 8
    }
    private val searchMemos = object : LinkedHashMap<Any, JSONArray>(12, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Any, JSONArray>?): Boolean = size > 8
    }
    var sourcesKey: Any? = null
    var sourcesArray: JSONArray = JSONArray()

    fun getQueue(key: Any): JSONArray? = queueMemos[key]
    fun putQueue(key: Any, array: JSONArray) { queueMemos[key] = array }
    fun getSearch(key: Any): JSONArray? = searchMemos[key]
    fun putSearch(key: Any, array: JSONArray) { searchMemos[key] = array }
}

/** The H5 contract stays here. The Activity supplies live values for each poll. */
internal class PhoneRemoteSnapshot(private val memo: PhoneSnapshotMemo? = null) {
    private val json = JSONObject()

    fun playback(
        queue: List<Song>, queueIndex: Int, order: List<Int>, offset: Int, stream: Song?,
        playing: Boolean, position: Long, duration: Long, quality: String, streamFormat: String,
        mode: String, radioActive: Boolean, favorite: Boolean, qualities: List<String>,
        phase: PlaybackPhase, advancing: Boolean, seekable: Boolean,
        hasMv: Boolean = false, mvActive: Boolean = false, mvTitle: String = "",
        mvArtist: String = "", mvSongKey: String = "",
        mvQuality: String = "", mvLoop: Boolean = false, mvSpeed: Float = 1f,
        mvFill: Boolean = false, mvCanPrev: Boolean = false, mvCanNext: Boolean = false,
        mvStatus: String = "",
        partyMode: Boolean = false,
        clientId: String = "",
        partyRequesters: Map<String, String> = emptyMap(),
        partyRequesterClients: Map<String, String> = emptyMap(),
        personalRadarActive: Boolean = false,
        personalRadarSource: String = "",
        personalRadarLoading: Boolean = false,
        queueEntryIds: List<String> = emptyList(),
    ) {
        val song = queue.getOrNull(queueIndex)
        val cursor = order.indexOf(queueIndex).coerceAtLeast(0)
        val start = when {
            partyMode -> (cursor - 60).coerceAtLeast(0).coerceAtMost((order.size - 200).coerceAtLeast(0))
            offset < 0 -> (cursor - 100).coerceIn(0, (order.size - 200).coerceAtLeast(0))
            else -> offset.coerceIn(0, (order.size - 1).coerceAtLeast(0))
        }
        val qMemoKey = listOf(
            System.identityHashCode(queue),
            queue.size,
            order,
            start,
            queueEntryIds,
            partyMode,
            if (partyMode) clientId else "",
            partyRequesters,
            partyRequesterClients,
        )
        val cachedQueue = memo?.getQueue(qMemoKey)
        val items = cachedQueue ?: JSONArray().also { built ->
            // Keep the 1.2 s poll bounded even when a playlist contains thousands of songs.
            order.drop(start).take(200).forEachIndexed { relative, index ->
                val item = queue[index]
                val entryId = queueEntryIds.getOrNull(index).orEmpty()
                val partyKey = entryId.ifEmpty { item.key }
                val requester = partyRequesters[partyKey].orEmpty()
                val ownerClient = partyRequesterClients[partyKey].orEmpty()
                built.put(JSONObject().put("title", item.title).put("artist", item.artist).put("index", index)
                    .put("position", start + relative).put("key", item.key)
                    .apply {
                        if (entryId.isNotEmpty()) put("entryId", entryId)
                        if (requester.isNotEmpty()) put("guest", requester)
                        if (partyMode && clientId.isNotEmpty() && ownerClient == clientId) put("mine", true)
                    })
            }
            memo?.putQueue(qMemoKey, built)
        }
        val activeSongKey = if (mvActive) mvSongKey.ifBlank { song?.key.orEmpty() } else song?.key.orEmpty()
        val activeEntryId = if (mvActive) "" else queueEntryIds.getOrNull(queueIndex).orEmpty()
        val (nextSong, nextIsRepeatOne) = predictNextPlaybackSong(
            queue = queue,
            order = order,
            cursor = cursor,
            mode = mode,
            radioActive = radioActive,
        )
        val primaryArtwork = remoteThumbnailUrl(effectivePlaybackArtwork(song, stream))
        val fallbackArtwork = remoteThumbnailUrl(fallbackPlaybackArtwork(song, stream))
        val resolvedArtwork = primaryArtwork.ifEmpty { fallbackArtwork }
        val resolvedArtworkFallback = if (primaryArtwork.isEmpty() || fallbackArtwork == primaryArtwork) "" else fallbackArtwork
        json.put("songKey", activeSongKey)
            .put("queueEntryId", activeEntryId)
            .put("partyMode", partyMode)
            .put("playbackPhase", phase.name)
            .put("playbackMessage", phase.message)
            .put("advancing", advancing)
            .put("seekable", if (mvActive) seekable else (seekable && !phase.holdControls))
            .put("hasMv", hasMv)
            .put("mvActive", mvActive)
            .put("mvTitle", mvTitle)
            .put("mvArtist", mvArtist)
            .put("mvQuality", mvQuality)
            .put("mvLoop", mvLoop)
            .put("mvSpeed", mvSpeed.toDouble())
            .put("mvFill", mvFill)
            .put("mvCanPrev", mvCanPrev)
            .put("mvCanNext", mvCanNext)
            .put("mvStatus", mvStatus)
            .put("title", song?.title.orEmpty())
            .put("artist", song?.artist.orEmpty())
            .put("artwork", resolvedArtwork)
            .put("artworkFallback", resolvedArtworkFallback)
            .put("nextTitle", nextSong?.title.orEmpty())
            .put("nextArtist", nextSong?.artist.orEmpty())
            .put("nextMode", if (nextIsRepeatOne) "repeat_one" else "")
            .put("source", stream?.sourceLabel.orEmpty())
            .put("playing", playing)
            .put("position", position)
            .put("duration", duration)
            .put("quality", quality)
            .put("qualityLabel", audioQualityLabel(quality))
            .put("streamFormat", streamFormat)
            .put("mode", mode)
            .put("radioActive", radioActive)
            .put("personalRadarActive", personalRadarActive)
            .put("personalRadarSource", personalRadarSource)
            .put("personalRadarLoading", personalRadarLoading)
            .put("favorite", favorite)
            .put("queueSize", queue.size)
            .put("queueIndex", if (queue.isEmpty()) 0 else cursor + 1)
            .put("queueSongs", items)
            .put("qualities", JSONArray(qualities.map { tier ->
                JSONObject().put("id", tier).put("label", audioQualityLabel(tier))
            }))
    }

    fun preferences(
        miniLyrics: Boolean, theme: String, reduceMotion: Boolean, autoSourceFallback: Boolean,
        preferredQuality: String,
        hideHeading: Boolean, lyricLrclib: Boolean, lyricKugou: Boolean, lyricNetease: Boolean,
        lyricFontLevel: String, subLyrics: Boolean, pluginWorkerLimit: Int, automaticWorkers: Int,
        recommendationSource: String, chartSource: String, shelves: List<Pair<String, String>>, hiddenShelves: Set<String>,
        radioSources: Set<String> = emptySet(),
        oledPixelShift: Boolean = true, galleryStyle: String = "architect",
        playerIdleEnabled: Boolean = false,
        playerIdleMinutes: Int = 5, playerIdleAction: String = "gallery",
        partyMode: Boolean = false,
        autoResume: Boolean = false,
        loudnessNormalization: Boolean = false,
        loudnessTargetLufs: Int = tv.prism.playback.DEFAULT_LOUDNESS_TARGET_LUFS,
        autoUpdateSubscriptions: Boolean = false,
        customThemeUnlocked: Boolean = false,
        customThemeHue: Int = tv.prism.ui.DEFAULT_CUSTOM_THEME_HUE,
        developerMode: Boolean = false,
        lyricPluginSearch: Boolean = false,
    ) {
        json.put("theme", theme)
            .put("customThemeUnlocked", customThemeUnlocked)
            .put("customThemeHue", customThemeHue)
            .put("reduceMotion", reduceMotion)
            .put("partyMode", partyMode)
        if (partyMode) return
        json.put("preferredQuality", preferredQuality)
            .put("developerMode", developerMode)
            .put("hideHeading", hideHeading)
            .put("lyricPluginSearch", lyricPluginSearch)
            .put("lyricLrclib", lyricLrclib)
            .put("lyricKugou", lyricKugou)
            .put("lyricNetease", lyricNetease)
            .put("miniLyrics", miniLyrics)
            .put("galleryStyle", galleryStyle)
            .put("oledPixelShift", oledPixelShift)
            .put("playerIdleEnabled", playerIdleEnabled)
            .put("playerIdleMinutes", playerIdleMinutes)
            .put("playerIdleAction", playerIdleAction)
            .put("autoResume", autoResume)
            .put("loudnessNormalization", loudnessNormalization)
            .put("loudnessTargetLufs", loudnessTargetLufs)
            .put("autoUpdateSubscriptions", autoUpdateSubscriptions)
            .put("autoSourceFallback", autoSourceFallback)
            .put("lyricFontLevel", lyricFontLevel)
            .put("subLyrics", subLyrics)
            .put("pluginWorkerLimit", pluginWorkerLimit)
            .put("automaticWorkers", automaticWorkers)
            .put("recommendationSource", recommendationSource)
            .put("chartSource", chartSource)
            .put("radioSources", JSONArray(radioSources.toList()))
            .put("homeShelves", JSONArray(shelves.map { (id, name) ->
                JSONObject().put("id", id).put("name", name).put("visible", id !in hiddenShelves)
            }))
    }

    fun sources(
        plugins: Plugins,
        importTarget: String,
        importCapableCount: Int,
        replacement: PluginReplacement?,
        partyMode: Boolean = false,
        healthById: Map<String, tv.prism.diagnostics.PluginHealthSnapshot> = emptyMap(),
        replacementTotalCount: Int = if (replacement != null) 1 else 0,
    ) {
        val state = plugins.state.value
        if (partyMode) {
            // Party guests may only filter search sources; never expose credentials or subscription URLs.
            json.put("sources", JSONArray(state.plugins.map { plugin ->
                JSONObject().put("id", plugin.id)
                    .put("name", plugin.displayName)
                    .put("enabled", plugin.enabled)
                    .put("supportsSearch", plugin.capabilities.has("search"))
            }))
            return
        }
        val platformOverrides = state.plugins.map { tv.prism.sources.SourcePlatforms.get(it.id)?.id.orEmpty() }
        val srcMemoKey = listOf(
            state,
            plugins.accountFeedStateVersion().value,
            state.plugins.map { plugins.cachedAccountInfo(it.id) },
            state.plugins.map { healthById[it.id] },
            platformOverrides,
        )
        val builtSources = if (memo != null && memo.sourcesKey == srcMemoKey) {
            memo.sourcesArray
        } else {
            JSONArray(state.plugins.map { plugin ->
                val canUpdate = plugin.updateCandidates().isNotEmpty()
                val capabilities = plugin.capabilities
                val supportsAccountInfo = capabilities.has("accountInfo")
                val cachedAccount = if (supportsAccountInfo) plugins.cachedAccountInfo(plugin.id) else null
                val feedEligibility = plugins.accountFeedEligibility(plugin, cachedAccount)
                val capabilityLabels = capabilities.labels + if (supportsAccountInfo) listOf("账号信息") else emptyList()
                val health = if (plugin.enabled) healthById[plugin.id] else null
                val platformOverride = tv.prism.sources.SourcePlatforms.get(plugin.id)
                JSONObject().put("id", plugin.id).put("name", plugin.displayName)
                    .put("supportsRecommendations", capabilities.recommendations)
                    .put("supportsCharts", capabilities.charts)
                    .put("supportsLyricSearch", plugin.canSearchLyrics())
                    .put("supportsSearch", capabilities.has("search"))
                    .put("supportsImport", plugin.metadata.optBoolean("importSheet") || plugin.metadata.optBoolean("importItem"))
                    .put("importHints", JSONArray(capabilities.importHints().take(4)))
                    .put("supportsAccountInfo", supportsAccountInfo)
                    .put("supportsUserPlaylists", capabilities.userPlaylists)
                    .put("supportsDailyRecommend", capabilities.dailyRecommend)
                    .put("supportsPersonalRadar", capabilities.personalRadar)
                    .put("accountFeedReady", feedEligibility == AccountFeedEntryEligibility.READY)
                    .put("accountFeedNeedsLogin", feedEligibility == AccountFeedEntryEligibility.NEEDS_LOGIN)
                    .put("accountSessionRevision", plugins.accountFeedSessionRevision(plugin))
                    .put("author", plugin.metadata.optString("author"))
                    .put("enabled", plugin.enabled)
                    .put("version", plugin.metadata.optString("version"))
                    .put("capabilities", JSONArray(capabilityLabels))
                    .put("canUpdate", canUpdate)
                    .put("pinnedVersion", plugin.pinnedVersion)
                    .put("canPinVersion", plugin.subscriptionManaged || canUpdate)
                    .put("canRemove", true)
                    .put("platformOverride", platformOverride?.id.orEmpty())
                    .put("platformLabel", platformOverride?.label ?: "自动识别（${plugin.platform.label}）")
                    .put("healthStatus", health?.status?.name ?: "IDLE")
                    .put("healthLabel", health?.alertBadgeLabel().orEmpty())
                    .put("fields", fields(plugin))
                    .apply {
                        cachedAccount?.let { put("accountInfo", it.toJson()) }
                    }
            }).also { built ->
                if (memo != null) {
                    memo.sourcesKey = srcMemoKey
                    memo.sourcesArray = built
                }
            }
        }
        val platformChoices = JSONArray().apply {
            put(JSONObject().put("id", "").put("label", "自动识别"))
            tv.prism.sources.MusicPlatform.entries
                .filterNot {
                    it in setOf(
                        tv.prism.sources.MusicPlatform.LOCAL,
                        tv.prism.sources.MusicPlatform.CUSTOM,
                        tv.prism.sources.MusicPlatform.OTHER,
                    )
                }
                .forEach { p -> put(JSONObject().put("id", p.id).put("label", p.label)) }
        }
        json.put("maxPluginBytes", Plugins.MAX_SCRIPT)
            .put("maxManifestBytes", Plugins.MAX_MANIFEST)
            .put("platformChoices", platformChoices)
            .put("subscriptions", JSONArray(state.subscriptions))
            .put("subscriptionDescriptions", JSONObject(state.subscriptionDescriptions))
            .put("importTarget", importTarget)
            .put("importCapableCount", importCapableCount)
            .put("pluginReplacement", replacement?.let {
                val total = replacementTotalCount.coerceAtLeast(1)
                JSONObject().put("id", it.incoming.id).put("name", it.incoming.name)
                    .put("author", it.incoming.metadata.optString("author"))
                    .put("newVersion", it.incoming.metadata.optString("version"))
                    .put("reason", it.reason)
                    .put("allowIndependentInstall", it.allowIndependentInstall)
                    .put("totalCount", total)
                    .put("remainingCount", (total - 1).coerceAtLeast(0))
                    .put("candidates", JSONArray(it.candidates.map { candidate ->
                        JSONObject().put("id", candidate.id).put("name", candidate.name)
                            .put("author", candidate.metadata.optString("author"))
                            .put("version", candidate.metadata.optString("version"))
                            .put("blocker", it.replacementBlocker(candidate).orEmpty())
                    }))
            })
            .put("sources", builtSources)
    }

    private fun fields(plugin: Plugin): JSONArray {
        val fields = JSONArray()
        val variables = plugin.metadata.optJSONArray("userVariables") ?: return fields
        for (i in 0 until variables.length()) {
            val field = variables.optJSONObject(i) ?: continue
            val key = field.optString("key")
            if (key.isBlank()) continue
            val isSecret = isCredentialKey(key)
            val raw = plugin.variables.optString(key)
            fields.put(JSONObject().put("key", key)
                .put("title", field.optString("title").ifBlank { field.optString("name").ifBlank { key } })
                .put("hint", field.optString("hint"))
                .put("secret", isSecret)
                .put("hasValue", raw.isNotEmpty())
                .put("value", if (isSecret) "" else raw))
        }
        return fields
    }

    fun search(
        type: String, term: String, generation: Int, running: Boolean, hasMore: Boolean,
        songs: List<Song>, entityCount: Int, currentKey: String?, choices: List<Pair<String, String>>,
        sources: Set<String>,
        error: String = "",
    ) {
        val resultsArray = if (type != "music") {
            JSONArray()
        } else {
            val sKey = listOf(System.identityHashCode(songs), songs.size, generation, currentKey, term)
            val cachedSearch = memo?.getSearch(sKey)
            cachedSearch ?: JSONArray(songs.take(200).map { track ->
                val art = remoteThumbnailUrl(track.artwork)
                val qBadge = qualityTagOf(track).orEmpty()
                JSONObject().put("key", track.key).put("title", track.title.take(300))
                    .put("artist", track.artist.take(200)).put("album", track.album.take(200))
                    .put("source", track.sourceLabel.take(120)).put("duration", track.durationLabel)
                    .put("current", track.key == currentKey)
                    .apply {
                        if (art.isNotEmpty()) put("artwork", art)
                        if (track.isVip) put("vip", true)
                        if (track.hasMv) put("mv", true)
                        if (qBadge.isNotEmpty()) put("qualityBadge", qBadge)
                    }
            }).also { built ->
                memo?.putSearch(sKey, built)
            }
        }
        json.put("searchType", type)
            .put("searchTerm", term)
            .put("searchGeneration", generation)
            .put("searchBusy", running)
            .put("searchHasMore", hasMore)
            .put("searchError", error)
            .put("searchResultCount", if (type == "music") songs.size else entityCount)
            .put("searchResults", resultsArray)
            .put("searchTypeOptions", JSONArray(choices.map { (id, label) ->
                JSONObject().put("id", id).put("label", label)
            }))
            .put("searchSources", JSONArray(sources))
    }

    fun activity(
        status: String, page: String, playerOpen: Boolean, busy: Boolean,
        restoring: Boolean, restoreMessage: String, restoreFailed: Boolean,
        tasks: Map<String, ContentTask>,
        hostLabel: String = "电视",
    ) {
        json.put("status", status)
            .put("page", page)
            .put("hostLabel", hostLabel)
            .put("playerOpen", playerOpen)
            .put("importBusy", busy)
            .put("restoreBusy", restoring)
            .put("restoreMessage", restoreMessage)
            .put("restoreFailed", restoreFailed)
            .put("tasks", JSONObject().also { output ->
                tasks.forEach { (key, task) ->
                    output.put(key, JSONObject().put("revision", task.revision).put("message", task.message)
                        .put("running", task.running).put("failed", task.failed))
                }
            })
    }

    fun encode(): String = json.toString()
}

/**
 * Predicts the natural auto-advance track matching [tv.prism.finishCurrentTrack]:
 * - `repeat_one` (non-radio) repeats the current song;
 * - otherwise advances to `cursor + 1`, wrapping to `order.first()` for `repeat_all` and `shuffle`.
 */
internal fun predictNextPlaybackSong(
    queue: List<Song>,
    order: List<Int>,
    cursor: Int,
    mode: String,
    radioActive: Boolean,
): Pair<Song?, Boolean> {
    if (order.isEmpty() || queue.isEmpty()) return null to false
    if (mode == "repeat_one" && !radioActive) {
        val current = order.getOrNull(cursor)?.let(queue::getOrNull)
        return current to (current != null)
    }
    if (order.size <= 1) return null to false
    val upcoming = order.getOrNull(cursor + 1)?.let(queue::getOrNull)
        ?: if (mode == "repeat_all" || mode == "shuffle") order.firstOrNull()?.let(queue::getOrNull) else null
    return upcoming to false
}
