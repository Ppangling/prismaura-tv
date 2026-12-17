package tv.prism.catalog

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import tv.prism.library.Song
import tv.prism.sources.AccountFeedEntryEligibility
import tv.prism.sources.AccountFeedType
import tv.prism.sources.CallPriority
import tv.prism.sources.PersonalRadarBatch
import tv.prism.sources.Plugin
import tv.prism.sources.Plugins
import tv.prism.sources.accountFeedEligibility
import tv.prism.sources.accountFeedSessionRevision
import tv.prism.sources.cachedAccountFeed
import tv.prism.sources.fetchAccountFeed
import tv.prism.sources.fetchPersonalRadarBatch
import tv.prism.sources.mergePagedItems

internal data class RadioCandidateBatch(
    val songs: List<Song>,
    val personalizedCount: Int,
    val anyFailed: Boolean,
)

internal interface RadioFeedGateway {
    fun eligibility(plugin: Plugin, nowMs: Long): AccountFeedEntryEligibility
    fun sessionRevision(plugin: Plugin): String
    fun cachedDaily(plugin: Plugin, nowMs: Long): List<Song>?
    suspend fun fetchDaily(plugin: Plugin, priority: CallPriority, nowMs: Long): List<Song>
    fun cachedRadar(plugin: Plugin, nowMs: Long): PersonalRadarBatch?
    suspend fun fetchRadar(plugin: Plugin, page: Int, priority: CallPriority): PersonalRadarBatch
}

internal class PluginsRadioFeedGateway(private val plugins: Plugins) : RadioFeedGateway {
    override fun eligibility(plugin: Plugin, nowMs: Long): AccountFeedEntryEligibility =
        plugins.accountFeedEligibility(plugin, nowMs = nowMs)

    override fun sessionRevision(plugin: Plugin): String =
        plugins.accountFeedSessionRevision(plugin)

    override fun cachedDaily(plugin: Plugin, nowMs: Long): List<Song>? =
        plugins.cachedAccountFeed(plugin, AccountFeedType.DAILY_RECOMMEND, nowMs)?.songs

    override suspend fun fetchDaily(plugin: Plugin, priority: CallPriority, nowMs: Long): List<Song> =
        plugins.fetchAccountFeed(
            plugin = plugin,
            type = AccountFeedType.DAILY_RECOMMEND,
            clock = { nowMs },
            priority = priority,
        ).songs

    override fun cachedRadar(plugin: Plugin, nowMs: Long): PersonalRadarBatch? =
        plugins.cachedAccountFeed(plugin, AccountFeedType.PERSONAL_RADAR, nowMs)?.let { page ->
            PersonalRadarBatch(songs = page.songs, loadedPage = page.loadedPage, hasMore = page.hasMore)
        }

    override suspend fun fetchRadar(plugin: Plugin, page: Int, priority: CallPriority): PersonalRadarBatch =
        plugins.fetchPersonalRadarBatch(plugin, page, priority = priority)
}

/**
 * Coordinates multi-source personalized candidates (Daily Recommend + Personal Radar) for Aurora Radio:
 * - Bounded concurrency ([MAX_CONCURRENCY]) and total deadline ([PERSONALIZED_BUDGET_MS]) across all ready plugins,
 *   filtering out cooling-down feeds up front so failing sources never starve healthy peers.
 * - Partial-timeout isolation: completed sources are retained even when a slow peer hits the deadline.
 * - Session-revision-scoped failure cooldown so unauthenticated plugins are not repeatedly polled on tail checks,
 *   while logging in immediately invalidates the cooldown via [RadioFeedGateway.sessionRevision].
 * - Stateful per-source radar pagination respecting `loadedPage` and `hasMore`.
 * - Round-robin interleaving across `(plugin, feedKind)` buckets so neither Radar nor a large source starves others.
 */
internal class RadioFeedCoordinator(
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private data class RadarCursor(
        val revision: String,
        val nextPage: Int,
        val hasMore: Boolean,
        val buffered: List<Song>,
    )

    private data class FailureCooldown(
        val revision: String,
        val expiresAtMs: Long,
    )

    private data class Bucket(
        val pluginOrder: Int,
        val kindOrder: Int,
        val songs: List<Song>,
    )

    private val radarCursors = ConcurrentHashMap<String, RadarCursor>()
    private val failureCooldowns = ConcurrentHashMap<String, FailureCooldown>()

    fun resetSession() {
        radarCursors.clear()
    }

    private fun isInFailureCooldown(pluginId: String, feedKey: String, revision: String, nowMs: Long): Boolean {
        val key = "$pluginId:$feedKey"
        val entry = failureCooldowns[key] ?: return false
        if (entry.revision != revision || nowMs >= entry.expiresAtMs) {
            failureCooldowns.remove(key, entry)
            return false
        }
        return true
    }

    private fun recordFailure(pluginId: String, feedKey: String, revision: String, nowMs: Long) {
        failureCooldowns["$pluginId:$feedKey"] = FailureCooldown(
            revision = revision,
            expiresAtMs = nowMs + FAILURE_COOLDOWN_MS,
        )
    }

    private fun clearFailure(pluginId: String, feedKey: String) {
        failureCooldowns.remove("$pluginId:$feedKey")
    }

    suspend fun collectPersonalized(
        installedPlugins: List<Plugin>,
        gateway: RadioFeedGateway,
        excludedIdentities: Set<String> = emptySet(),
        priority: CallPriority = CallPriority.CATALOG,
        budgetMs: Long = PERSONALIZED_BUDGET_MS,
        random: Random = Random.Default,
        allowedPluginIds: Set<String> = emptySet(),
    ): RadioCandidateBatch {
        val nowMs = clock()
        val eligible = installedPlugins.filter { plugin ->
            if (!plugin.enabled ||
                (allowedPluginIds.isNotEmpty() && plugin.id !in allowedPluginIds) ||
                !(plugin.capabilities.dailyRecommend || plugin.capabilities.personalRadar) ||
                gateway.eligibility(plugin, nowMs) == AccountFeedEntryEligibility.NEEDS_LOGIN
            ) {
                return@filter false
            }
            val revision = gateway.sessionRevision(plugin)
            val dailyReady = plugin.capabilities.dailyRecommend &&
                !isInFailureCooldown(plugin.id, "daily", revision, nowMs)
            val radarReady = plugin.capabilities.personalRadar &&
                !isInFailureCooldown(plugin.id, "radar", revision, nowMs)
            dailyReady || radarReady
        }

        if (eligible.isEmpty()) {
            return RadioCandidateBatch(songs = emptyList(), personalizedCount = 0, anyFailed = false)
        }

        val completedBuckets = CopyOnWriteArrayList<Bucket>()
        val semaphore = Semaphore(MAX_CONCURRENCY)
        val anyAttempted = AtomicBoolean(false)
        val anyFailed = AtomicBoolean(false)
        val activeFetchFeeds = ConcurrentHashMap<Pair<String, String>, String>()

        val finishedInTime = withTimeoutOrNull(budgetMs) {
            supervisorScope {
                eligible.forEachIndexed { pluginIndex, plugin ->
                    val revision = gateway.sessionRevision(plugin)
                    if (plugin.capabilities.dailyRecommend &&
                        !isInFailureCooldown(plugin.id, "daily", revision, nowMs)
                    ) {
                        anyAttempted.set(true)
                        launch {
                            val feedKey = plugin.id to "daily"
                            try {
                                val cached = gateway.cachedDaily(plugin, clock())
                                val rawSongs = cached ?: semaphore.withPermit {
                                    activeFetchFeeds[feedKey] = revision
                                    gateway.fetchDaily(plugin, priority, clock()).also {
                                        activeFetchFeeds.remove(feedKey)
                                    }
                                }
                                clearFailure(plugin.id, "daily")
                                val filtered = rawSongs
                                    .filter { it.pluginId == plugin.id && Discovery.radioIdentity(it) !in excludedIdentities }
                                    .take(MAX_BUCKET_SONGS)
                                if (filtered.isNotEmpty()) {
                                    completedBuckets += Bucket(
                                        pluginOrder = pluginIndex,
                                        kindOrder = KIND_DAILY,
                                        songs = filtered.shuffled(random),
                                    )
                                }
                            } catch (e: TimeoutCancellationException) {
                                if (currentCoroutineContext().isActive) {
                                    activeFetchFeeds.remove(feedKey)
                                    anyFailed.set(true)
                                    recordFailure(plugin.id, "daily", revision, clock())
                                } else {
                                    throw e
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                activeFetchFeeds.remove(feedKey)
                                anyFailed.set(true)
                                recordFailure(plugin.id, "daily", revision, clock())
                            }
                        }
                    }

                    if (plugin.capabilities.personalRadar &&
                        !isInFailureCooldown(plugin.id, "radar", revision, nowMs)
                    ) {
                        anyAttempted.set(true)
                        launch {
                            val feedKey = plugin.id to "radar"
                            try {
                                val songs = loadNextRadarSongs(
                                    plugin = plugin,
                                    revision = revision,
                                    gateway = gateway,
                                    excludedIdentities = excludedIdentities,
                                    priority = priority,
                                    semaphore = semaphore,
                                    onFetchStart = { activeFetchFeeds[feedKey] = revision },
                                    onFetchEnd = { activeFetchFeeds.remove(feedKey) },
                                )
                                clearFailure(plugin.id, "radar")
                                if (songs.isNotEmpty()) {
                                    completedBuckets += Bucket(
                                        pluginOrder = pluginIndex,
                                        kindOrder = KIND_RADAR,
                                        songs = songs.take(MAX_BUCKET_SONGS).shuffled(random),
                                    )
                                }
                            } catch (e: TimeoutCancellationException) {
                                if (currentCoroutineContext().isActive) {
                                    activeFetchFeeds.remove(feedKey)
                                    anyFailed.set(true)
                                    recordFailure(plugin.id, "radar", revision, clock())
                                } else {
                                    throw e
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                activeFetchFeeds.remove(feedKey)
                                anyFailed.set(true)
                                recordFailure(plugin.id, "radar", revision, clock())
                            }
                        }
                    }
                }
            }
            true
        } ?: false

        // Record cooldown only for feeds that actually held a fetch slot when our own budget expired
        // (caller cancellation rethrows before reaching here, and queued peers never started).
        if (!finishedInTime && activeFetchFeeds.isNotEmpty()) {
            val timeoutAtMs = clock()
            activeFetchFeeds.forEach { (key, revision) ->
                recordFailure(key.first, key.second, revision, timeoutAtMs)
            }
        }

        val activeIds = installedPlugins.filter { it.enabled }.mapTo(HashSet()) { it.id }
        val orderedBuckets = completedBuckets
            .sortedWith(compareBy<Bucket>({ it.pluginOrder }, { it.kindOrder }))
            .map { bucket -> bucket.songs.filter { it.pluginId in activeIds } }
            .filter { it.isNotEmpty() }

        val interleaved = interleaveRoundRobin(orderedBuckets)
        return RadioCandidateBatch(
            songs = interleaved,
            personalizedCount = interleaved.size,
            anyFailed = anyAttempted.get() && (anyFailed.get() || !finishedInTime),
        )
    }

    private suspend fun loadNextRadarSongs(
        plugin: Plugin,
        revision: String,
        gateway: RadioFeedGateway,
        excludedIdentities: Set<String>,
        priority: CallPriority,
        semaphore: Semaphore,
        onFetchStart: () -> Unit = {},
        onFetchEnd: () -> Unit = {},
    ): List<Song> {
        val current = radarCursors[plugin.id]?.takeIf { it.revision == revision }
        if (current == null) {
            val cached = gateway.cachedRadar(plugin, clock())
            val batch = cached ?: semaphore.withPermit {
                onFetchStart()
                gateway.fetchRadar(plugin, page = 1, priority = priority).also { onFetchEnd() }
            }
            val unconsumed = batch.songs.filter {
                it.pluginId == plugin.id && Discovery.radioIdentity(it) !in excludedIdentities
            }
            radarCursors[plugin.id] = RadarCursor(
                revision = revision,
                nextPage = (batch.loadedPage + 1).coerceAtLeast(2),
                hasMore = batch.hasMore,
                buffered = unconsumed,
            )
            return unconsumed
        }

        val remainingBuffered = current.buffered.filter {
            it.pluginId == plugin.id && Discovery.radioIdentity(it) !in excludedIdentities
        }
        if (remainingBuffered.size >= MIN_RADAR_BUFFER_SONGS || !current.hasMore) {
            radarCursors[plugin.id] = current.copy(buffered = remainingBuffered)
            return remainingBuffered
        }

        val pageToLoad = current.nextPage.coerceAtLeast(1)
        val batch = semaphore.withPermit {
            onFetchStart()
            gateway.fetchRadar(plugin, page = pageToLoad, priority = priority).also { onFetchEnd() }
        }
        val incoming = batch.songs.filter {
            it.pluginId == plugin.id && Discovery.radioIdentity(it) !in excludedIdentities
        }
        val mergedResult = mergePagedItems(
            existing = remainingBuffered,
            incoming = incoming,
            append = true,
            upstreamHasMore = batch.hasMore,
            keyOf = { it.key },
        )
        radarCursors[plugin.id] = RadarCursor(
            revision = revision,
            nextPage = (batch.loadedPage + 1).coerceAtLeast(pageToLoad + 1),
            hasMore = mergedResult.hasMore,
            buffered = mergedResult.items,
        )
        return mergedResult.items
    }

    companion object {
        internal const val MAX_CONCURRENCY = 2
        internal const val MAX_BUCKET_SONGS = 30
        internal const val MIN_RADAR_BUFFER_SONGS = 8
        internal const val MIN_PERSONALIZED_BEFORE_FALLBACK = 12
        internal const val PERSONALIZED_BUDGET_MS = 10_000L
        internal const val TOTAL_RADIO_BUDGET_MS = 12_000L
        internal const val FAILURE_COOLDOWN_MS = 10 * 60 * 1_000L

        private const val KIND_DAILY = 0
        private const val KIND_RADAR = 1

        internal fun interleaveRoundRobin(buckets: List<List<Song>>): List<Song> {
            if (buckets.isEmpty()) return emptyList()
            val maxLen = buckets.maxOf { it.size }
            return buildList {
                for (round in 0 until maxLen) {
                    for (bucket in buckets) {
                        if (round < bucket.size) add(bucket[round])
                    }
                }
            }
        }
    }
}
