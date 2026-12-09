package tv.prism.playback

import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import tv.prism.library.Song
import tv.prism.sources.Plugin
import tv.prism.sources.Plugins

internal fun recoveryQualities(options: List<String>, preferred: String): List<String> =
    (qualityAttempts(options, preferred) + options).distinct()

private fun recordingText(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFKC)
    .lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

private val recordingVersions = listOf(
    Regex("\\blive\\b|演唱会|現場|现场", RegexOption.IGNORE_CASE),
    Regex("\\binstrumental\\b|\\bkaraoke\\b|伴奏|纯音乐|純音樂", RegexOption.IGNORE_CASE),
    Regex("\\bremix\\b|\\bdj\\b|混音", RegexOption.IGNORE_CASE),
    Regex("\\bcover\\b|翻唱", RegexOption.IGNORE_CASE),
    Regex("\\bacoustic\\b|\\bunplugged\\b|不插电|不插電", RegexOption.IGNORE_CASE),
    Regex("\\bre[-\\s]?master(?:ed)?\\b|重制|重製", RegexOption.IGNORE_CASE),
    Regex("\\bre[-\\s]?record(?:ed|ing)?\\b|重录|重錄", RegexOption.IGNORE_CASE),
    Regex("\\bdemo\\b|试唱|試唱", RegexOption.IGNORE_CASE),
)

internal fun recordingDurationMatches(original: Song, seconds: Double): Boolean {
    val expected = original.durationSeconds
    return expected.isFinite() && seconds.isFinite() && expected > 0 && seconds > 0 &&
        abs(expected - seconds) <= minOf(3.0, expected * .02)
}

/** Original-source streams are only rejected when they look like a short VIP preview clip
 *  (e.g. 15s/30s/45s/60s for a full-length song); multi-part videos and minor metadata drift pass. */
internal fun likelyPreviewClip(original: Song, actualSeconds: Double): Boolean {
    val expected = original.durationSeconds
    return expected.isFinite() && actualSeconds.isFinite() &&
        expected >= 90.0 && actualSeconds > 0 &&
        actualSeconds <= 65.0 && actualSeconds < expected * 0.5
}

internal fun recoveryDurationAccepted(
    original: Song,
    candidate: Song,
    actualSeconds: Double,
    ephemeralAudition: Boolean = false,
): Boolean {
    if (actualSeconds <= 0) return true
    if (ephemeralAudition) {
        val reference = if (candidate.durationSeconds > 0) candidate else original
        return reference.durationSeconds <= 0 || !likelyPreviewClip(reference, actualSeconds)
    }
    if (original.durationSeconds <= 0) return true
    return if (candidate.pluginId == original.pluginId) {
        !likelyPreviewClip(original, actualSeconds)
    } else {
        recordingDurationMatches(original, actualSeconds)
    }
}

internal fun sameRecordingIdentity(original: Song, candidate: Song): Boolean {
    val title = recordingText(original.title)
    val artist = recordingText(original.artist)
    if (title.isBlank() || title in setOf("未知歌曲", "unknown", "untitled") ||
        artist.isBlank() || artist in setOf("未知歌手", "unknown", "unknownartist", "variousartists", "群星")) return false
    return title == recordingText(candidate.title) && artist == recordingText(candidate.artist)
}

/** Missing identity or duration is insufficient evidence for an automatic replacement. */
internal fun sameRecording(original: Song, candidate: Song): Boolean {
    if (!sameRecordingIdentity(original, candidate)) return false
    if (!recordingDurationMatches(original, candidate.durationSeconds)) return false
    val version = "${original.title} ${original.album}"
    val otherVersion = "${candidate.title} ${candidate.album}"
    if (recordingVersions.any { it.containsMatchIn(version) != it.containsMatchIn(otherVersion) }) return false
    // Two live recordings can share both title and duration; retain their album identity too.
    return recordingVersions.none { it.containsMatchIn(version) } ||
        recordingText(original.album).let { it.isNotBlank() && it == recordingText(candidate.album) }
}

internal data class RecoveryStream(val plugin: Plugin, val song: Song, val quality: String, val source: JSONObject)

internal const val HEALTHY_SOURCE_LATENCY_CAP_MS = 2_000L

/**
 * Orders candidate backup plugins into coarse health tiers so proven working (`Tier 0`) and
 * healthy result-producing sources (`Tier 1`, `<= 2s`) run ahead of untested (`Tier 2`) and
 * slow/failing tail plugins (`Tier 3`, `> 2s`), while strictly preserving the user's configured
 * plugin order within `Tier 1` so fast-searching no-copyright sources never leapfrog preferred
 * full-catalog sources.
 */
internal fun rankAlternatePlugins(
    candidates: List<Plugin>,
    pinnedCounts: Map<String, Int> = emptyMap(),
    searchLatencies: Map<String, Long> = emptyMap(),
    demotedPluginId: String? = null,
): List<Plugin> {
    if (candidates.size <= 1) return candidates
    if (pinnedCounts.isEmpty() && searchLatencies.isEmpty() && demotedPluginId == null) return candidates
    return candidates.withIndex().sortedWith(
        Comparator { a, b ->
            val pa = a.value
            val pb = b.value
            val demoteA = if (demotedPluginId != null && pa.id == demotedPluginId) 1 else 0
            val demoteB = if (demotedPluginId != null && pb.id == demotedPluginId) 1 else 0
            if (demoteA != demoteB) return@Comparator demoteA.compareTo(demoteB)

            fun tierOf(p: Plugin): Int {
                val pins = pinnedCounts[p.id] ?: 0
                val lat = searchLatencies[p.id]
                return when {
                    pins > 0 && (lat == null || lat <= HEALTHY_SOURCE_LATENCY_CAP_MS) -> 0
                    lat != null && lat in 1..HEALTHY_SOURCE_LATENCY_CAP_MS -> 1
                    lat == null -> 2
                    else -> 3
                }
            }
            val tierA = tierOf(pa)
            val tierB = tierOf(pb)
            if (tierA != tierB) return@Comparator tierA.compareTo(tierB)

            if (tierA == 0) {
                val pinsA = pinnedCounts[pa.id] ?: 0
                val pinsB = pinnedCounts[pb.id] ?: 0
                if (pinsA != pinsB) return@Comparator pinsB.compareTo(pinsA)
            } else if (tierA == 3) {
                val latA = searchLatencies[pa.id]
                val latB = searchLatencies[pb.id]
                if (latA != null && latB != null && latA != latB) return@Comparator latA.compareTo(latB)
            }

            a.index.compareTo(b.index)
        },
    ).map { it.value }
}

/**
 * One track's finite recovery pass.
 *
 * - Same-source tiers are always exhausted on [primary] first; when [allowCrossSource] is `false`,
 *   recovery stops after [primary] (plus [original] if [primary] was a stale pinned source and
 *   [fallbackToOriginal] is `true`).
 * - When [allowCrossSource] is `true`, [primary] gets a [headStartMs] (2.5s) head start and is
 *   never killed prematurely (up to [PRIMARY_RESOLVE_MS] per tier), while a backup source starts
 *   racing concurrently after [headStartMs] if [primary] is still running.
 */
internal class SourceRecovery(
    private val plugins: Plugins,
    val original: Song,
    internal val primary: Song,
    private val preferred: String,
    val allowCrossSource: Boolean = true,
    initialTiers: List<String>? = null,
    private val headStartMs: Long = HEAD_START_MS,
    private val fallbackToOriginal: Boolean = false,
    private val pinnedCounts: Map<String, Int> = emptyMap(),
    private val searchLatencies: Map<String, Long> = emptyMap(),
    private val onPrimaryExhausted: (() -> Unit)? = null,
) {
    companion object {
        const val PREFERENCE = "auto_source_fallback"
        const val BUDGET_MS = 30_000L
        const val PREPARE_MS = 10_000L
        const val PRIMARY_RESOLVE_MS = 15_000L
        private const val FALLBACK_SEARCH_MS = 6_000L
        private const val FALLBACK_RESOLVE_MS = 8_000L
    }

    private val lock = Any()
    private val primaryPlugin = plugins.state.value.plugins.firstOrNull { it.id == primary.pluginId }
    private val primaryTiers = ArrayDeque(
        initialTiers ?: primaryPlugin?.let { recoveryQualities(qualityOptions(it, primary), preferred) }.orEmpty(),
    )
    private var primaryRefresh = false
    private var primaryCanRefresh = false
    private var primaryExhaustedNotified = false
    private var primaryDeferredToFallback = false

    private val directOriginalPlugin: Plugin? = if (
        primary.key != original.key &&
        original.pluginId != "local" &&
        (allowCrossSource || fallbackToOriginal)
    ) {
        plugins.state.value.plugins.firstOrNull {
            it.id == original.pluginId && it.enabled && it.capabilities.has("media")
        }
    } else null
    private var directOriginalConsumed = directOriginalPlugin == null

    private val backupSources: List<Plugin> = if (!allowCrossSource) emptyList() else {
        val eligible = plugins.state.value.plugins.filter { plugin ->
            val types = plugin.metadata.optJSONArray("supportedSearchType")
            plugin.id != original.pluginId &&
                plugin.enabled &&
                plugin.capabilities.has("search") &&
                plugin.capabilities.has("media") &&
                (types == null || (0 until types.length()).any { types.optString(it) == "music" })
        }.distinctBy { it.id }
        rankAlternatePlugins(
            candidates = eligible,
            pinnedCounts = pinnedCounts,
            searchLatencies = searchLatencies,
            demotedPluginId = primary.pluginId,
        )
    }
    private var backupIndex = 0
    private var fallbackOwner: Plugin? = null
    private var fallbackSong: Song? = null
    private val fallbackTiers = ArrayDeque<String>()
    private var fallbackRefresh = false
    private var fallbackCanRefresh = false

    private var lastFromPrimary = true
    private var crossSourceSearched = false
    private val streams = mutableSetOf<String>()

    var current: RecoveryStream? = null
        private set
    val unsupported = mutableMapOf<String, Set<String>>()
    var protectionFailure: String? = null
        private set
    var failureDetail: String? = null
        private set
    val triedCrossSource: Boolean
        get() = synchronized(lock) { crossSourceSearched }

    fun terminalFailureMessage(defaultMessage: String = "未找到可播放的同版本"): String {
        val protection = protectionFailure
        if (protection != null) {
            return if (triedCrossSource) "$protection；未找到可播放的同版本" else protection
        }
        return failureDetail ?: defaultMessage
    }

    private fun installed(owner: Plugin): Boolean = plugins.state.value.plugins.any {
        it.id == owner.id && it.enabled && it.source == owner.source && it.variables.toString() == owner.variables.toString()
    }

    private fun recordFailure(ownerId: String, message: String?) = synchronized(lock) {
        val clean = message?.takeIf { it.isNotBlank() } ?: return@synchronized
        if (failureDetail == null || ownerId == primary.pluginId || ownerId == original.pluginId) {
            failureDetail = clean
        }
    }

    private fun recordProtection(message: String?) = synchronized(lock) {
        if (!message.isNullOrBlank()) protectionFailure = message
    }

    private fun recordUnsupported(songKey: String, tier: String) = synchronized(lock) {
        unsupported[songKey] = unsupported[songKey].orEmpty() + tier
    }

    private fun isStreamClaimed(identity: String): Boolean = synchronized(lock) {
        identity in streams
    }

    private fun notifyPrimaryExhausted() {
        val fire = synchronized(lock) {
            if (primaryExhaustedNotified) false else {
                primaryExhaustedNotified = true
                true
            }
        }
        if (fire) onPrimaryExhausted?.invoke()
    }

    private fun primaryHasMore(): Boolean = synchronized(lock) {
        primaryPlugin != null && (primaryTiers.isNotEmpty() || primaryRefresh)
    }

    private fun fallbackHasMore(): Boolean = synchronized(lock) {
        !directOriginalConsumed ||
            (fallbackOwner != null && (fallbackTiers.isNotEmpty() || fallbackRefresh)) ||
            (sameRecording(original, original) && backupIndex < backupSources.size)
    }

    fun hasRemainingCandidates(): Boolean = primaryHasMore() || fallbackHasMore()

    fun failed(error: Throwable? = null) {
        val activeSong = current?.song ?: primary
        recordFailure(activeSong.pluginId, error?.message)
        val drmMessage = drmErrorMessageOrNull(error)
        if (drmMessage != null) {
            current?.let { recordUnsupported(it.song.key, it.quality) }
        }
        val protectionMsg = generateSequence(error) { it.cause }
            .take(8)
            .filterIsInstance<QmcDecryptionException>()
            .firstOrNull()?.message
            ?: drmMessage
        if (protectionMsg != null && (protectionFailure == null || activeSong.pluginId == primary.pluginId || activeSong.pluginId == original.pluginId)) {
            recordProtection(protectionMsg)
        }
        synchronized(lock) {
            if (lastFromPrimary) {
                primaryRefresh = primaryCanRefresh
                primaryCanRefresh = false
            } else {
                fallbackRefresh = fallbackCanRefresh
                fallbackCanRefresh = false
            }
        }
        if (lastFromPrimary && !primaryHasMore()) {
            notifyPrimaryExhausted()
        }
    }

    suspend fun next(): RecoveryStream? {
        // If a backup source already won an earlier race and still has remaining tiers on that
        // responsive plugin, finish its tiers before going back or searching further.
        if (primaryDeferredToFallback && synchronized(lock) { fallbackOwner != null && (fallbackTiers.isNotEmpty() || fallbackRefresh) }) {
            val candidate = nextFromFallback(onlyActiveOwner = true)
            if (candidate != null) {
                return commitCandidate(candidate, fromPrimary = false)
            }
            primaryDeferredToFallback = false
        }

        if (primaryHasMore()) {
            if (!fallbackHasMore()) {
                val candidate = nextFromPrimary()
                if (candidate != null) {
                    return commitCandidate(candidate, fromPrimary = true)
                }
                notifyPrimaryExhausted()
                return null
            }

            val race = headStartRace(
                headStartMs = headStartMs,
                enableFallback = true,
                primary = {
                    val candidate = nextFromPrimary()
                    if (candidate != null) {
                        RaceOutcome.Hit(candidate)
                    } else {
                        notifyPrimaryExhausted()
                        RaceOutcome.Miss
                    }
                },
                fallback = {
                    val candidate = nextFromFallback()
                    if (candidate != null) RaceOutcome.Hit(candidate) else RaceOutcome.Miss
                },
            )
            return when (race) {
                is RaceResult.Won -> {
                    if (!race.fromPrimary) primaryDeferredToFallback = true
                    commitCandidate(race.value, fromPrimary = race.fromPrimary)
                }
                is RaceResult.Exhausted -> {
                    notifyPrimaryExhausted()
                    null
                }
            }
        }

        notifyPrimaryExhausted()
        val candidate = nextFromFallback() ?: return null
        return commitCandidate(candidate, fromPrimary = false)
    }

    private data class Candidate(
        val stream: RecoveryStream,
        val identity: String,
        val tier: String,
        val fresh: Boolean,
        val fromCache: Boolean,
    )

    private fun commitCandidate(candidate: Candidate, fromPrimary: Boolean): RecoveryStream {
        synchronized(lock) {
            streams.add(candidate.identity)
            if (fromPrimary) {
                if (candidate.fresh) {
                    primaryRefresh = false
                } else if (primaryTiers.firstOrNull() == candidate.tier) {
                    primaryTiers.removeFirst()
                }
                primaryCanRefresh = !candidate.fresh && candidate.fromCache
            } else {
                if (candidate.fresh) {
                    fallbackRefresh = false
                } else if (fallbackTiers.firstOrNull() == candidate.tier) {
                    fallbackTiers.removeFirst()
                }
                fallbackCanRefresh = !candidate.fresh && candidate.fromCache
            }
            lastFromPrimary = fromPrimary
            current = candidate.stream
        }
        return candidate.stream
    }

    private suspend fun resolveTier(
        owner: Plugin,
        target: Song,
        tier: String,
        fresh: Boolean,
        timeoutMs: Long,
    ): Candidate? {
        var answered = false
        val resolution = try {
            withTimeout(timeoutMs) {
                plugins.mediaSourceResult(owner, target, tier, refresh = fresh).also { answered = true }
            }
        } catch (e: UnsupportedAudioEncryptionException) {
            recordProtection(e.message)
            return null
        } catch (e: QmcDecryptionException) {
            recordProtection(e.message)
            return null
        } catch (_: TimeoutCancellationException) {
            recordFailure(owner.id, "获取播放地址超时")
            return null
        } catch (e: CancellationException) {
            if (!currentCoroutineContext().isActive) throw e
            recordFailure(owner.id, e.message)
            return null
        } catch (e: Exception) {
            recordFailure(owner.id, e.message)
            return null
        }
        val source = resolution.source
        val uri = Uri.parse(source?.optString("url").orEmpty())
        if (uri.scheme !in listOf("http", "https") || uri.host.isNullOrBlank() || uri.userInfo != null) {
            if (answered) recordUnsupported(target.key, tier)
            else recordFailure(owner.id, "获取播放地址超时")
            return null
        }
        val identity = "${owner.id}\u0000$uri\u0000${sourceHeaders(source!!).toSortedMap()}"
        if (isStreamClaimed(identity)) return null
        return Candidate(
            stream = RecoveryStream(owner, target, tier, source),
            identity = identity,
            tier = tier,
            fresh = fresh,
            fromCache = resolution.fromCache,
        )
    }

    private suspend fun nextFromPrimary(): Candidate? {
        val owner = primaryPlugin ?: return null
        while (true) {
            if (!installed(owner)) {
                synchronized(lock) { primaryTiers.clear(); primaryRefresh = false; primaryCanRefresh = false }
                return null
            }
            val (fresh, tier) = synchronized(lock) {
                if (primaryRefresh) {
                    true to current?.takeIf { it.song.key == primary.key }?.quality
                } else {
                    false to primaryTiers.firstOrNull()
                }
            }
            if (tier == null) {
                synchronized(lock) { primaryRefresh = false }
                if (synchronized(lock) { primaryTiers.isEmpty() }) return null
                continue
            }
            val candidate = resolveTier(owner, primary, tier, fresh, PRIMARY_RESOLVE_MS)
            if (candidate != null) return candidate
            // Consume failed/duplicate steps only after resolveTier finishes without cancellation;
            // winning candidates are committed by next() so losing race branches remain retryable.
            synchronized(lock) {
                if (fresh) {
                    primaryRefresh = false
                } else if (primaryTiers.firstOrNull() == tier) {
                    primaryTiers.removeFirst()
                }
                primaryCanRefresh = false
            }
        }
    }

    private suspend fun nextFromFallback(onlyActiveOwner: Boolean = false): Candidate? {
        while (true) {
            val active = synchronized(lock) {
                val owner = fallbackOwner
                val target = fallbackSong
                if (owner != null && target != null && (fallbackTiers.isNotEmpty() || fallbackRefresh)) {
                    val fresh = fallbackRefresh
                    val tier = if (fresh) current?.takeIf { it.song.key == target.key }?.quality else fallbackTiers.firstOrNull()
                    Triple(owner, target, fresh to tier)
                } else {
                    if (onlyActiveOwner) {
                        fallbackOwner = null
                        fallbackSong = null
                    }
                    null
                }
            }
            if (active != null) {
                val (owner, target, step) = active
                val (fresh, tier) = step
                if (!installed(owner)) {
                    synchronized(lock) { fallbackTiers.clear(); fallbackRefresh = false; fallbackCanRefresh = false; fallbackOwner = null; fallbackSong = null }
                    continue
                }
                if (tier == null) {
                    synchronized(lock) { fallbackRefresh = false }
                    continue
                }
                val candidate = resolveTier(owner, target, tier, fresh, FALLBACK_RESOLVE_MS)
                if (candidate != null) return candidate
                synchronized(lock) {
                    if (fresh) {
                        fallbackRefresh = false
                    } else if (fallbackTiers.firstOrNull() == tier) {
                        fallbackTiers.removeFirst()
                    }
                    fallbackCanRefresh = false
                }
                continue
            }
            if (onlyActiveOwner) return null

            // If primary was a stale pinned source, try the original song's own plugin directly first.
            val directOwner = synchronized(lock) {
                if (!directOriginalConsumed) directOriginalPlugin else null
            }
            if (directOwner != null) {
                val origTiers = if (installed(directOwner)) {
                    if (allowCrossSource) {
                        recoveryQualities(qualityOptions(directOwner, original), preferred)
                    } else {
                        qualityAttempts(qualityOptions(directOwner, original), preferred)
                    }
                } else emptyList()
                synchronized(lock) {
                    directOriginalConsumed = true
                    if (origTiers.isNotEmpty()) {
                        fallbackOwner = directOwner
                        fallbackSong = original
                        fallbackTiers.clear()
                        fallbackTiers.addAll(origTiers)
                        fallbackRefresh = false
                        fallbackCanRefresh = false
                    }
                }
                if (origTiers.isNotEmpty()) continue
            }

            if (!allowCrossSource || !sameRecording(original, original)) return null
            val candidatePlugin = synchronized(lock) {
                backupSources.getOrNull(backupIndex)
            } ?: return null
            if (!installed(candidatePlugin)) {
                synchronized(lock) { backupIndex++ }
                continue
            }
            synchronized(lock) { crossSourceSearched = true }
            val response = try {
                withTimeoutOrNull(FALLBACK_SEARCH_MS) {
                    plugins.client.call(
                        candidatePlugin.source,
                        candidatePlugin.variables,
                        "search",
                        JSONArray().put("${original.title} ${original.artist}").put(1).put("music"),
                        candidatePlugin.id,
                        priority = tv.prism.sources.CallPriority.PLAYBACK,
                    )
                } as? JSONObject
            } catch (e: CancellationException) {
                if (!currentCoroutineContext().isActive) throw e
                null
            } catch (_: Exception) {
                null
            }
            // Advance backupIndex only after search completes (not on coroutine cancellation).
            val results = response?.optJSONArray("data")
            val match = (0 until minOf(results?.length() ?: 0, 100))
                .mapNotNull { i -> results?.optJSONObject(i)?.let(candidatePlugin::song) }
                .filter { it.key != primary.key && sameRecording(original, it) }
                .minByOrNull { abs(it.durationSeconds - original.durationSeconds) }
            synchronized(lock) {
                if (backupSources.getOrNull(backupIndex)?.id == candidatePlugin.id) {
                    backupIndex++
                }
                if (match != null) {
                    fallbackOwner = candidatePlugin
                    fallbackSong = match
                    fallbackTiers.clear()
                    fallbackTiers.addAll(recoveryQualities(qualityOptions(candidatePlugin, match), preferred))
                    fallbackRefresh = false
                    fallbackCanRefresh = false
                }
            }
        }
    }
}
