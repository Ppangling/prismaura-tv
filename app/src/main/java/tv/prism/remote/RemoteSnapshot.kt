package tv.prism.remote

import org.json.JSONArray
import org.json.JSONObject
import tv.prism.canSearchLyrics
import tv.prism.catalog.SearchEntity
import tv.prism.catalog.availableSearchTypes
import tv.prism.library.SavedSubject
import tv.prism.library.Song
import tv.prism.playback.nextQueuePosition
import tv.prism.playback.partyDurationsBefore
import tv.prism.playback.partyWaitLabel
import tv.prism.playback.queueRemainingLabel
import tv.prism.playback.queueTailMs
import tv.prism.playback.PlaybackPhase
import tv.prism.playback.audioQualityLabel
import tv.prism.playback.playbackArtworkCandidates
import tv.prism.sources.AccountFeedEntryEligibility
import tv.prism.sources.ArtworkUrls
import tv.prism.sources.MusicPlatform
import tv.prism.sources.PlaylistCovers
import tv.prism.sources.Plugin
import tv.prism.sources.PluginReplacement
import tv.prism.sources.Plugins
import tv.prism.sources.SourcePlatforms
import tv.prism.sources.accountFeedEligibility
import tv.prism.sources.accountFeedSessionRevision
import tv.prism.sources.accountFeedStateVersion
import tv.prism.sources.cachedAccountInfo
import tv.prism.sources.isCredentialKey
import tv.prism.ui.qualityTagOf

/** Apply the same URL policy as imported covers before exposing plugin metadata to the phone. */
private fun validatedArtworkUrl(rawUrl: String): String {
    val trimmed = rawUrl.trim()
    if (trimmed.length !in 1..1024 || trimmed.any { it <= ' ' || it in "\"'<>" }) return ""
    return PlaylistCovers.validUrl(trimmed)
}

internal fun remoteThumbnailUrl(rawUrl: String): String =
    remoteArtworkCandidates(listOf(rawUrl), ArtworkUrls.Size.THUMBNAIL).firstOrNull().orEmpty()

/** Try each source's resized cover, then its validated original, before switching sources. */
private fun remoteArtworkCandidates(urls: List<String>, size: ArtworkUrls.Size): Set<String> {
    val candidates = linkedSetOf<String>()
    for (raw in urls) {
        val original = validatedArtworkUrl(raw)
        if (original.isEmpty()) continue
        ArtworkUrls.resizeOrNull(original, size)?.let { candidates.add(it) }
        candidates.add(original)
    }
    return candidates
}

internal fun JSONObject.putRemoteArtwork(urls: List<String>, size: ArtworkUrls.Size): JSONObject = apply {
    val candidates = remoteArtworkCandidates(urls, size)
    if (candidates.isEmpty() && size == ArtworkUrls.Size.THUMBNAIL) return@apply
    put("artwork", candidates.firstOrNull().orEmpty())
    if (candidates.size > 1 || size == ArtworkUrls.Size.PLAYER) {
        put("artworkFallback", candidates.elementAtOrNull(1).orEmpty())
    }
    if (candidates.size > 2) put("artworkAlternates", JSONArray(candidates.drop(2)))
}

private fun JSONObject.putPlatformIcon(platform: MusicPlatform?): JSONObject = apply {
    if (platform?.icon != null) put("platformIcon", platform.id)
}

private const val QUEUE_WINDOW = 200

private const val GUEST_PAGE_SIZE = QUEUE_WINDOW - 1

internal data class PhoneQueueWindow(
    val rows: JSONArray,
    val guestWaits: Map<Int, Long?>,
    val tailMs: Long?,
    val earlierOffset: Int?,
    val laterOffset: Int?,
)

/** Reserve space for the guest's pending requests before filling the usual neighbourhood. */
private fun queuePositions(start: Int, size: Int, cursor: Int, mine: List<Int>): List<Int> {
    val end = minOf(start + QUEUE_WINDOW, size)
    if (mine.isEmpty() || mine.last() < end) return (start until end).toList()
    val selected = mutableSetOf(cursor)
    selected.addAll(mine)
    for (pos in cursor + 1 until end) {
        if (selected.size == QUEUE_WINDOW) break
        selected.add(pos)
    }
    for (pos in cursor - 1 downTo start) {
        if (selected.size == QUEUE_WINDOW) break
        selected.add(pos)
    }
    return selected.sorted()
}

internal class PhoneSnapshotMemo {
    private val queueMemos = object : LinkedHashMap<Any, PhoneQueueWindow>(12, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Any, PhoneQueueWindow>?): Boolean = size > 8
    }
    private val searchMemos = object : LinkedHashMap<Any, JSONArray>(12, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Any, JSONArray>?): Boolean = size > 8
    }
    var sourcesKey: Any? = null
    var sourcesArray: JSONArray = JSONArray()

    fun getQueue(key: Any): PhoneQueueWindow? = queueMemos[key]
    fun putQueue(key: Any, array: PhoneQueueWindow) { queueMemos[key] = array }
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
        streamTitle: String = "",
        mvResolving: Boolean = false,
    ) {
        val song = queue.getOrNull(queueIndex)
        val cursor = order.indexOf(queueIndex).coerceAtLeast(0)
        val start = when {
            partyMode -> (cursor - 60).coerceAtLeast(0).coerceAtMost((order.size - QUEUE_WINDOW).coerceAtLeast(0))
            offset < 0 -> (cursor - 100).coerceIn(0, (order.size - QUEUE_WINDOW).coerceAtLeast(0))
            else -> offset.coerceIn(0, (order.size - 1).coerceAtLeast(0))
        }
        val qMemoKey = listOf(
            System.identityHashCode(queue),
            queue.size,
            order,
            start,
            queueEntryIds,
            SourcePlatforms.snapshot(),
            partyMode,
            if (partyMode) clientId else "",
            cursor,
            if (partyMode) offset else -1,
            partyRequesters,
            partyRequesterClients,
        )
        val window = memo?.getQueue(qMemoKey) ?: run {
            fun idAt(index: Int) = queueEntryIds.getOrNull(index).orEmpty()
            val mine = if (partyMode && clientId.isNotBlank() && clientId in partyRequesterClients.values) {
                (cursor + 1 until order.size).filter { pos ->
                    val index = order[pos]
                    partyRequesterClients[idAt(index).ifEmpty { queue[index].key }] == clientId
                }
            } else emptyList()
            val built = JSONArray()
            // Cache only the static part. Remaining playback time changes on each poll.
            // Count backwards so the default window includes the latest request at the tail.
            val skip = offset.takeIf { partyMode && it in 1 until mine.size && it % GUEST_PAGE_SIZE == 0 } ?: 0
            val end = mine.size - skip
            val shown = mine.subList((end - GUEST_PAGE_SIZE).coerceAtLeast(0), end)
            val positions = if (mine.size > GUEST_PAGE_SIZE) listOf(cursor) + shown
                else queuePositions(start, order.size, cursor, shown)
            val waits = partyDurationsBefore(queue, order, cursor, shown)
            for (pos in positions) {
                val index = order[pos]
                val item = queue[index]
                val entryId = idAt(index)
                val partyKey = entryId.ifEmpty { item.key }
                val requester = partyRequesters[partyKey].orEmpty()
                val ownerClient = partyRequesterClients[partyKey].orEmpty()
                built.put(JSONObject().put("title", item.title).put("artist", item.artist).put("index", index)
                    .putRemoteArtwork(listOf(item.artwork), ArtworkUrls.Size.THUMBNAIL)
                    .put("position", pos).put("key", item.key)
                    .put("source", item.sourceLabel.take(120))
                    .put("duration", if (item.hasDurationLabel) item.durationLabel else "")
                    .apply {
                        if (entryId.isNotEmpty()) put("entryId", entryId)
                        if (requester.isNotEmpty()) put("guest", requester)
                        if (partyMode && clientId.isNotEmpty() && ownerClient == clientId) put("mine", true)
                    })
            }
            PhoneQueueWindow(
                built, waits, queueTailMs(queue, order, cursor),
                earlierOffset = (skip + GUEST_PAGE_SIZE).takeIf { it < mine.size },
                laterOffset = (skip - GUEST_PAGE_SIZE).takeIf { it >= 0 },
            ).also { memo?.putQueue(qMemoKey, it) }
        }
        if (!radioActive && !personalRadarActive && !mvActive && phase == PlaybackPhase.Ready) {
            val remaining = queueRemainingLabel(window.tailMs, duration, position, mode)
            if (remaining.isNotEmpty()) json.put("queueRemaining", remaining)
        }
        if (window.guestWaits.isNotEmpty()) {
            val labels = JSONObject()
            val repeat = mode == "repeat_one" && !radioActive
            val estimate = if (!mvActive && advancing && phase == PlaybackPhase.Ready) duration else 0L
            for ((pos, queuedMs) in window.guestWaits) {
                val ahead = if (repeat) null else pos - cursor - 1
                labels.put(pos.toString(), partyWaitLabel(ahead, queuedMs, estimate, position))
            }
            json.put("partyWaitLabels", labels)
            window.earlierOffset?.let { json.put("partyEarlierOffset", it) }
            window.laterOffset?.let { json.put("partyLaterOffset", it) }
        }
        val activeSongKey = if (mvActive) mvSongKey.ifBlank { song?.key.orEmpty() } else song?.key.orEmpty()
        val activeEntryId = if (mvActive) "" else queueEntryIds.getOrNull(queueIndex).orEmpty()
        val (nextSong, nextIsRepeatOne) = predictNextPlaybackSong(
            queue = queue,
            order = order,
            cursor = cursor,
            mode = mode,
            radioActive = radioActive,
            radarActive = personalRadarActive,
        )
        json.put("nextQueuePosition", nextQueuePosition(cursor, order.size, mode, radioActive, personalRadarActive))
        json.put("songKey", activeSongKey)
            .put("queueEntryId", activeEntryId)
            .put("partyMode", partyMode)
            .put("playbackPhase", phase.name)
            .put("playbackMessage", phase.message)
            .put("advancing", advancing)
            .put("seekable", if (mvActive) seekable else (duration >= 0 && seekable && !phase.holdControls))
            .put("hasMv", hasMv)
            .put("mvActive", mvActive)
            .put("mvResolving", mvResolving)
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
            .putRemoteArtwork(playbackArtworkCandidates(song, stream), ArtworkUrls.Size.PLAYER)
            .put("nextTitle", nextSong?.title.orEmpty())
            .put("nextArtist", nextSong?.artist.orEmpty())
            .put("nextMode", if (nextIsRepeatOne) "repeat_one" else "")
            .put("source", stream?.sourceLabel.orEmpty())
            .putPlatformIcon(stream?.platform)
            .put("playing", playing)
            .put("position", if (duration < 0) 0L else position)
            .put("duration", duration)
            .put("quality", quality)
            .put("qualityLabel", audioQualityLabel(quality))
            .put("streamFormat", streamFormat)
            .put("streamTitle", streamTitle)
            .put("mode", mode)
            .put("radioActive", radioActive)
            .put("personalRadarActive", personalRadarActive)
            .put("personalRadarSource", personalRadarSource)
            .put("personalRadarLoading", personalRadarLoading)
            .put("favorite", favorite)
            .put("queueSize", queue.size)
            .put("queueIndex", if (queue.isEmpty()) 0 else cursor + 1)
            .put("queueSongs", window.rows)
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
                    .put("supportsSearch", plugin.supportsSearchType("music"))
            }))
            return
        }
        val platformOverrides = SourcePlatforms.snapshot()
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
                val searchTypes = availableSearchTypes(listOf(plugin)).map { it.first }
                val supportsAccountInfo = capabilities.has("accountInfo")
                val cachedAccount = if (supportsAccountInfo) plugins.cachedAccountInfo(plugin.id) else null
                val feedEligibility = plugins.accountFeedEligibility(plugin, cachedAccount)
                val capabilityLabels = capabilities.labels + if (supportsAccountInfo) listOf("账号信息") else emptyList()
                val health = if (plugin.enabled) healthById[plugin.id] else null
                val platformOverride = platformOverrides[plugin.id]
                JSONObject().put("id", plugin.id).put("name", plugin.displayName)
                    .putPlatformIcon(plugin.platform)
                    .put("supportsRecommendations", capabilities.recommendations)
                    .put("supportsCharts", capabilities.charts)
                    .put("supportsLyricSearch", plugin.canSearchLyrics())
                    .put("supportsSearch", searchTypes.isNotEmpty())
                    .put("searchTypes", JSONArray(searchTypes))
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
                .forEach { p ->
                    put(JSONObject().put("id", p.id).put("label", p.label).putPlatformIcon(p))
                }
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
        songs: List<Song>, entities: List<SearchEntity>, currentKey: String?, choices: List<Pair<String, String>>,
        sources: Set<String>,
        error: String = "",
        hot: Map<String, List<tv.prism.catalog.SearchSuggestion>> = emptyMap(),
        queue: List<Song> = emptyList(), order: List<Int> = emptyList(), queueIndex: Int = -1,
        queueEntryIds: List<String> = emptyList(),
    ) {
        if (hot.isNotEmpty()) json.put("searchHot", JSONObject().apply {
            hot.forEach { (type, items) ->
                put(type, JSONArray(items.map { JSONObject().put("title", it.title).put("keyword", it.keyword) }))
            }
        })
        val music = type == "music"
        val rows = if (music) songs else entities
        val sKey = listOf(type, System.identityHashCode(rows), rows.size, generation, currentKey, term, SourcePlatforms.snapshot(),
            System.identityHashCode(queue), order, queueIndex, queueEntryIds)
        val resultsArray = memo?.getSearch(sKey) ?: (if (!music) {
            JSONArray(entities.take(200).map { entry ->
                val subject = SavedSubject(entry.pluginId, type, entry.data, entry.sourceName)
                val creator = sequenceOf("artist", "author", "creator")
                    .mapNotNull { entry.data.opt(it) as? String }.firstOrNull { it.isNotBlank() }
                JSONObject().put("key", subject.key).put("pluginId", entry.pluginId)
                    .put("title", subject.title.take(300)).put("artist", creator.orEmpty().take(200))
                    .put("source", entry.sourceName.take(120))
                    .putPlatformIcon(MusicPlatform.forSong(entry.pluginId, entry.sourceName, entry.data))
                    .putRemoteArtwork(listOf(subject.artwork), ArtworkUrls.Size.THUMBNAIL)
            })
        } else {
            // Match enqueueEntry's first upcoming occurrence even outside the phone's queue window.
            val upcoming = mutableMapOf<String, Int>()
            for (pos in order.indexOf(queueIndex) + 1 until order.size) {
                upcoming.getOrPut(queue[order[pos]].key) { pos }
            }
            JSONArray(songs.take(200).map { track ->
                val position = upcoming[track.key]
                val qBadge = qualityTagOf(track).orEmpty()
                JSONObject().put("key", track.key).put("title", track.title.take(300))
                    .put("artist", track.artist.take(200)).put("album", track.album.take(200))
                    .put("source", track.sourceLabel.take(120)).put("duration", track.durationLabel)
                    .putPlatformIcon(track.platform)
                    .put("current", track.key == currentKey)
                    .put("queuePosition", position)
                    .put("queueEntryId", position?.let { queueEntryIds.getOrNull(order[it]) })
                    .apply {
                        putRemoteArtwork(listOf(track.artwork), ArtworkUrls.Size.THUMBNAIL)
                        if (track.isVip) put("vip", true)
                        if (track.hasMv) put("mv", true)
                        if (qBadge.isNotEmpty()) put("qualityBadge", qBadge)
                    }
            })
        }).also { memo?.putSearch(sKey, it) }
        json.put("searchType", type)
            .put("searchTerm", term)
            .put("searchGeneration", generation)
            .put("searchBusy", running)
            .put("searchHasMore", hasMore)
            .put("searchError", error)
            .put("searchResultCount", rows.size)
            .put("searchResults", if (music) resultsArray else JSONArray())
            .apply { if (!music) put("searchEntities", resultsArray) }
            .put("searchTypeOptions", JSONArray(choices.map { (id, label) ->
                JSONObject().put("id", id).put("label", label)
            }))
            .put("searchSources", JSONArray(sources))
    }

    fun lyricSources(override: String?, active: String, label: String, probes: Map<String, String>) {
        json.put("lyricOverride", override.orEmpty())
            .put("lyricActive", active)
            .put("lyricLabel", label.take(100))
            .put("lyricProbes", JSONObject(probes))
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
    radarActive: Boolean = false,
): Pair<Song?, Boolean> {
    if (order.isEmpty() || queue.isEmpty()) return null to false
    if (mode == "repeat_one" && !radioActive) {
        val current = order.getOrNull(cursor)?.let(queue::getOrNull)
        return current to (current != null)
    }
    val next = nextQueuePosition(cursor, order.size, mode, radioActive, radarActive)
    return next?.let { queue.getOrNull(order[it]) } to false
}
