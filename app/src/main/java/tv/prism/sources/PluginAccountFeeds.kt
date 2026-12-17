package tv.prism.sources

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import tv.prism.catalog.PluginCapabilities
import tv.prism.library.Song
import java.util.WeakHashMap

/** Eligibility of a plugin's account-scoped feeds for conditional Library ("我的 → 云端") surfaces. */
enum class AccountFeedEntryEligibility {
    READY,
    NEEDS_LOGIN,
    UNSUPPORTED,
}

/** Thrown when append pagination cannot continue because the base feed page expired or was invalidated. */
class AccountFeedCacheExpiredException(
    message: String = "列表缓存已过期，请刷新",
) : IllegalStateException(message)

/**
 * Prism extension account-scoped read-only feeds:
 * - `getUserPlaylists(page)` (`userPlaylists`, requires `sheetInfo` to open)
 * - `getDailyRecommendations(page?)` (`dailyRecommend`)
 * - `getPersonalRadar(page)` (`personalRadar`)
 *
 * Strictly read-only and never gated by display-only `getAccountInfo()`.
 * Unauthenticated errors thrown by plugins propagate verbatim with no silent fallback.
 */
enum class AccountFeedType(
    val wireValue: String,
    val capabilityKey: String,
    val methodName: String,
    val title: String,
    val isPlaylistFeed: Boolean,
) {
    USER_PLAYLISTS("userPlaylists", "userPlaylists", "getUserPlaylists", "我的歌单", true),
    DAILY_RECOMMEND("dailyRecommend", "dailyRecommend", "getDailyRecommendations", "每日推荐", false),
    PERSONAL_RADAR("personalRadar", "personalRadar", "getPersonalRadar", "私人雷达", false);

    fun isSupportedBy(capabilities: PluginCapabilities): Boolean = when (this) {
        USER_PLAYLISTS -> capabilities.userPlaylists
        DAILY_RECOMMEND -> capabilities.dailyRecommend
        PERSONAL_RADAR -> capabilities.personalRadar
    }

    companion object {
        fun parse(raw: String?): AccountFeedType? {
            val normalized = raw?.trim().orEmpty()
            if (normalized.isEmpty()) return null
            return entries.firstOrNull { it.wireValue.equals(normalized, ignoreCase = true) }
        }
    }
}

private fun JSONObject.optCleanField(key: String): String {
    if (!has(key) || isNull(key)) return ""
    return when (val raw = opt(key)) {
        is String -> raw.trim()
        is Number -> {
            val d = raw.toDouble()
            if (!d.isFinite()) ""
            else if (raw is Int || raw is Long || d == d.toLong().toDouble()) raw.toLong().toString()
            else raw.toString()
        }
        else -> ""
    }
}

private fun parseWorksNum(data: JSONObject): Int? {
    if (!data.has("worksNum") || data.isNull("worksNum")) return null
    val parsed = when (val raw = data.opt("worksNum")) {
        is Number -> {
            val d = raw.toDouble()
            if (!d.isFinite()) return null
            d.toLong()
        }
        is String -> raw.trim().toLongOrNull() ?: return null
        else -> return null
    }
    return if (parsed >= 0L) parsed.coerceAtMost(Int.MAX_VALUE.toLong()).toInt() else null
}

private fun JSONObject.hasNonBlankValue(): Boolean {
    val keys = keys()
    while (keys.hasNext()) {
        val key = keys.next()
        if (isNull(key)) continue
        val raw = opt(key) ?: continue
        if (raw === JSONObject.NULL) continue
        val nonBlank = when (raw) {
            is String -> raw.isNotBlank()
            else -> raw.toString().isNotBlank()
        }
        if (nonBlank) return true
    }
    return false
}

/**
 * Account playlist entity returned by `getUserPlaylists(page)`.
 * Keeps the plugin's full original JSON payload intact (including private fields such as
 * `_ssrc`, `_srcOrder`) so opening it via `getMusicSheetInfo(item, page)` preserves them verbatim.
 */
data class AccountPlaylistItem(
    val pluginId: String,
    val sourceName: String,
    val data: JSONObject,
) {
    val id: String = data.optCleanField("id")
    val title: String = data.optCleanField("title").ifBlank { data.optCleanField("name").ifBlank { "未命名歌单" } }
    val artwork: String = data.optCleanField("artwork")
        .ifBlank { data.optCleanField("coverImg") }
        .ifBlank { data.optCleanField("coverImgUrl") }
        .ifBlank { data.optCleanField("picUrl") }
    val description: String = data.optCleanField("description")
    val artist: String = data.optCleanField("artist")
    val worksNum: Int? = parseWorksNum(data)
    val dedupKey: String = id.ifBlank {
        "anon:${PluginSources.digest("${title}|${artist}|${data}".toByteArray(Charsets.UTF_8)).take(16)}"
    }

    /** Return a defensive copy preserving all plugin-defined private fields verbatim. */
    fun copyRaw(): JSONObject = JSONObject(data.toString())
}

/** Accumulated in-memory snapshot for one plugin's account feed. */
data class AccountFeedPage(
    val pluginId: String,
    val type: AccountFeedType,
    val playlists: List<AccountPlaylistItem> = emptyList(),
    val songs: List<Song> = emptyList(),
    val loadedPage: Int = 0,
    val hasMore: Boolean = false,
    val loadedAtMs: Long = 0L,
    val revision: String = "",
) {
    val isEmpty: Boolean get() = if (type.isPlaylistFeed) playlists.isEmpty() else songs.isEmpty()
    val itemCount: Int get() = if (type.isPlaylistFeed) playlists.size else songs.size
}

/** Single uncached page batch returned by `getPersonalRadar(page)` for endless queue playback. */
data class PersonalRadarBatch(
    val songs: List<Song>,
    val loadedPage: Int,
    val hasMore: Boolean,
)

/**
 * Per-[Plugins] in-memory LRU cache & generation tracker for account feeds.
 * Never persisted to disk or included in [tv.prism.library.LibraryBackup].
 */
internal class AccountFeedStore {
    private data class CacheKey(val pluginId: String, val type: AccountFeedType)

    private data class EpochSnapshot(
        val globalAuthEpoch: Long,
        val pluginAuthEpoch: Long,
        val globalCacheEpoch: Long,
        val pluginCacheEpoch: Long,
    )

    private data class RevisionMemoKey(
        val pluginId: String,
        val sourceHash: String,
        val varsRaw: String,
        val globalAuthEpoch: Long,
        val pluginAuthEpoch: Long,
    )

    private data class RevisionMemoValue(
        val sessionRevision: String,
        val globalCacheEpoch: Long,
        val pluginCacheEpoch: Long,
        val fullRevision: String,
    )

    private val lock = Any()
    private val sourceDigests = WeakHashMap<String, String>()
    private val authResetEpochs = mutableMapOf<String, Long>()
    private val cacheClearEpochs = mutableMapOf<String, Long>()
    private val generations = mutableMapOf<CacheKey, Long>()
    private val entries = LinkedHashMap<CacheKey, AccountFeedPage>(32, 0.75f, false)
    private val revisionMemo = LinkedHashMap<RevisionMemoKey, RevisionMemoValue>(64, 0.75f, false)
    private val confirmedSessions = mutableSetOf<String>()
    private val verifiedRevisions = mutableMapOf<String, String>()
    private val mutableStateVersion = MutableStateFlow(0L)
    val stateVersion: StateFlow<Long> = mutableStateVersion
    private var globalAuthEpoch = 0L
    private var globalCacheEpoch = 0L

    private fun bumpStateVersionLocked() {
        mutableStateVersion.value = mutableStateVersion.value + 1L
    }

    fun markSessionConfirmed(pluginId: String) = synchronized(lock) {
        if (confirmedSessions.add(pluginId)) bumpStateVersionLocked()
    }

    fun hasConfirmedSession(pluginId: String): Boolean = synchronized(lock) {
        pluginId in confirmedSessions
    }

    fun isVerified(pluginId: String, sessionRevision: String): Boolean = synchronized(lock) {
        verifiedRevisions[pluginId] == sessionRevision
    }

    private fun sourceDigest(source: String): String = synchronized(sourceDigests) {
        sourceDigests[source] ?: PluginSources.digest(source.toByteArray(Charsets.UTF_8)).also {
            sourceDigests[source] = it
        }
    }

    private fun canonicalVariables(variables: JSONObject): String {
        if (variables.length() == 0) return "{}"
        val keys = variables.keys().asSequence().toList().sorted()
        return keys.joinToString(",", "{", "}") { key ->
            val value = if (variables.isNull(key)) "null" else JSONObject.quote(variables.opt(key)?.toString().orEmpty())
            "${JSONObject.quote(key)}:$value"
        }
    }

    private fun resolveRevisions(plugin: Plugin): RevisionMemoValue {
        val srcHash = sourceDigest(plugin.source)
        val varsRaw = if (plugin.variables.length() == 0) "{}" else plugin.variables.toString()
        val epochs = synchronized(lock) {
            EpochSnapshot(
                globalAuthEpoch = globalAuthEpoch,
                pluginAuthEpoch = authResetEpochs[plugin.id] ?: 0L,
                globalCacheEpoch = globalCacheEpoch,
                pluginCacheEpoch = cacheClearEpochs[plugin.id] ?: 0L,
            )
        }
        val key = RevisionMemoKey(plugin.id, srcHash, varsRaw, epochs.globalAuthEpoch, epochs.pluginAuthEpoch)
        val cached = synchronized(lock) { revisionMemo[key] }
        if (cached != null &&
            cached.globalCacheEpoch == epochs.globalCacheEpoch &&
            cached.pluginCacheEpoch == epochs.pluginCacheEpoch
        ) {
            return cached
        }
        val sessionRev = cached?.sessionRevision ?: run {
            val varsCanonical = canonicalVariables(plugin.variables)
            PluginSources.digest(
                "${plugin.id}|$srcHash|$varsCanonical|${epochs.globalAuthEpoch}|${epochs.pluginAuthEpoch}"
                    .toByteArray(Charsets.UTF_8),
            )
        }
        val fullRev = PluginSources.digest(
            "$sessionRev|${epochs.globalCacheEpoch}|${epochs.pluginCacheEpoch}".toByteArray(Charsets.UTF_8),
        )
        val computed = RevisionMemoValue(sessionRev, epochs.globalCacheEpoch, epochs.pluginCacheEpoch, fullRev)
        synchronized(lock) {
            revisionMemo.remove(key)
            revisionMemo[key] = computed
            while (revisionMemo.size > MAX_REVISION_MEMO) {
                val eldest = revisionMemo.entries.iterator().next().key
                revisionMemo.remove(eldest)
            }
        }
        return computed
    }

    /** Auth/session revision excluding cache-clear epochs (unaffected by cache-only clears). */
    fun sessionRevision(plugin: Plugin): String = resolveRevisions(plugin).sessionRevision

    /** Full cache revision including both auth-reset and cache-clear epochs. */
    fun revision(plugin: Plugin): String = resolveRevisions(plugin).fullRevision

    /** Pure read-only lookup with zero cache mutation or eviction side effects. */
    fun peek(plugin: Plugin, type: AccountFeedType, nowMs: Long): AccountFeedPage? {
        val expectedRevision = revision(plugin)
        val key = CacheKey(plugin.id, type)
        return synchronized(lock) {
            val cached = entries[key] ?: return@synchronized null
            val age = nowMs - cached.loadedAtMs
            if (cached.revision != expectedRevision || age < 0L || age >= CACHE_TTL_MS) {
                return@synchronized null
            }
            cached
        }
    }

    fun beginFetch(pluginId: String, type: AccountFeedType): Long = synchronized(lock) {
        val key = CacheKey(pluginId, type)
        val next = (generations[key] ?: 0L) + 1L
        generations[key] = next
        next
    }

    fun isCurrentToken(pluginId: String, type: AccountFeedType, token: Long): Boolean = synchronized(lock) {
        generations[CacheKey(pluginId, type)] == token
    }

    fun commitFetch(
        pluginId: String,
        type: AccountFeedType,
        token: Long,
        expectedRevision: String,
        expectedSessionRevision: String,
        page: AccountFeedPage,
        stillValid: () -> Boolean,
    ): Boolean = synchronized(lock) {
        val key = CacheKey(pluginId, type)
        if (generations[key] != token) return@synchronized false
        if (page.revision != expectedRevision) return@synchronized false
        if (!stillValid()) return@synchronized false
        putLocked(key, page, page.loadedAtMs)
        verifiedRevisions[pluginId] = expectedSessionRevision
        bumpStateVersionLocked()
        true
    }

    fun updateCachedIfValid(
        pluginId: String,
        type: AccountFeedType,
        expectedRevision: String,
        page: AccountFeedPage,
        nowMs: Long,
    ) = synchronized(lock) {
        val key = CacheKey(pluginId, type)
        val existing = entries[key] ?: return@synchronized
        if (existing.revision == expectedRevision) putLocked(key, page, nowMs)
    }

    fun clearPlugin(pluginId: String, preserveAuthSession: Boolean = false) = synchronized(lock) {
        cacheClearEpochs[pluginId] = (cacheClearEpochs[pluginId] ?: 0L) + 1L
        if (!preserveAuthSession) {
            authResetEpochs[pluginId] = (authResetEpochs[pluginId] ?: 0L) + 1L
            confirmedSessions.remove(pluginId)
            verifiedRevisions.remove(pluginId)
        }
        AccountFeedType.entries.forEach { type ->
            val key = CacheKey(pluginId, type)
            entries.remove(key)
            generations[key] = (generations[key] ?: 0L) + 1L
        }
        bumpStateVersionLocked()
    }

    fun clearAll(preserveAuthSession: Boolean = false) = synchronized(lock) {
        globalCacheEpoch++
        entries.clear()
        if (!preserveAuthSession) {
            globalAuthEpoch++
            confirmedSessions.clear()
            verifiedRevisions.clear()
            authResetEpochs.keys.toList().forEach { id ->
                authResetEpochs[id] = (authResetEpochs[id] ?: 0L) + 1L
            }
        }
        cacheClearEpochs.keys.toList().forEach { id ->
            cacheClearEpochs[id] = (cacheClearEpochs[id] ?: 0L) + 1L
        }
        generations.keys.toList().forEach { key ->
            generations[key] = (generations[key] ?: 0L) + 1L
        }
        revisionMemo.clear()
        bumpStateVersionLocked()
    }

    private fun putLocked(key: CacheKey, page: AccountFeedPage, nowMs: Long) {
        entries.remove(key)
        entries[key] = page
        if (entries.size > MAX_CACHE_ENTRIES) {
            val iterator = entries.entries.iterator()
            while (iterator.hasNext() && entries.size > MAX_CACHE_ENTRIES) {
                val entry = iterator.next()
                if (entry.key == key) continue
                val age = nowMs - entry.value.loadedAtMs
                if (age < 0L || age >= CACHE_TTL_MS) iterator.remove()
            }
            while (entries.size > MAX_CACHE_ENTRIES) {
                val eldest = entries.entries.iterator().next().key
                entries.remove(eldest)
            }
        }
    }

    companion object {
        const val CACHE_TTL_MS = 300_000L
        const val MAX_CACHE_ENTRIES = 24
        const val MAX_REVISION_MEMO = 64
        const val MAX_PAGE_ITEMS = 200
        const val MAX_PLAYLISTS = 200
        const val MAX_SONGS = 500
        const val PERSONAL_RADAR_INITIAL_MIN_SONGS = 9
        const val PERSONAL_RADAR_INITIAL_MAX_PAGES = 3
    }
}

/**
 * SHA-256 auth/session revision binding plugin id, source, variables, and auth-reset epoch.
 * Unaffected by cache-only clears (`clearAllAccountFeeds(preserveAuthSession = true)`).
 */
fun Plugins.accountFeedSessionRevision(plugin: Plugin): String = accountFeeds.sessionRevision(plugin)

/** SHA-256 cache revision binding plugin id, source, variables, auth-reset epoch, and cache-clear epoch. */
fun Plugins.accountFeedRevision(plugin: Plugin): String = accountFeeds.revision(plugin)

/** Pure read-only lookup returning a fresh, revision-matched in-memory cached feed page if available. */
fun Plugins.cachedAccountFeed(
    plugin: Plugin,
    type: AccountFeedType,
    nowMs: Long = System.currentTimeMillis(),
): AccountFeedPage? = accountFeeds.peek(plugin, type, nowMs)

/**
 * Evict all cached account feeds for [pluginId] and invalidate any in-flight fetches.
 * When [preserveAuthSession] is false (default), also clears confirmed/verified session state and bumps auth epoch.
 */
fun Plugins.clearAccountFeeds(pluginId: String, preserveAuthSession: Boolean = false) {
    accountFeeds.clearPlugin(pluginId, preserveAuthSession)
}

/**
 * Evict all cached account feeds across all plugins and invalidate any in-flight fetches.
 * When [preserveAuthSession] is true (e.g., Settings → 清理缓存), keeps confirmed/verified session state and auth epochs intact.
 */
fun Plugins.clearAllAccountFeeds(preserveAuthSession: Boolean = false) {
    accountFeeds.clearAll(preserveAuthSession)
}

/** Reactive monotonic counter incremented whenever cached feeds or confirmed sessions change. */
fun Plugins.accountFeedStateVersion(): StateFlow<Long> = accountFeeds.stateVersion

/**
 * Mark [pluginId] as having an in-memory confirmed login session (e.g., cookie-only QR login).
 * Automatically cleared on `clearAccountFeeds(pluginId)` / `clearAllAccountFeeds()` (unless `preserveAuthSession = true`).
 * Call AFTER `setVariables` / `clearAccountFeeds` when completing QR login.
 */
fun Plugins.markAccountFeedSessionConfirmed(pluginId: String) {
    accountFeeds.markSessionConfirmed(pluginId)
}

/**
 * Pure read-only deterministic eligibility of [plugin] for conditional Library ("我的 → 云端") surfaces.
 * Display/routing hint only — never mutates cache and never blocks explicit plugin invocation in PluginConfig.
 */
fun Plugins.accountFeedEligibility(
    plugin: Plugin,
    accountInfo: PluginAccountInfo? = cachedAccountInfo(plugin.id),
    @Suppress("UNUSED_PARAMETER") nowMs: Long = System.currentTimeMillis(),
): AccountFeedEntryEligibility {
    if (!plugin.enabled || !plugin.capabilities.hasAccountFeeds) {
        return AccountFeedEntryEligibility.UNSUPPORTED
    }
    if (plugin.capabilities.has("accountInfo")) {
        when (accountInfo?.status) {
            AccountStatus.UNAUTHENTICATED, AccountStatus.EXPIRED -> return AccountFeedEntryEligibility.NEEDS_LOGIN
            AccountStatus.AUTHENTICATED -> return AccountFeedEntryEligibility.READY
            AccountStatus.UNKNOWN, null -> Unit
        }
    }
    if (accountFeeds.hasConfirmedSession(plugin.id) ||
        accountFeeds.isVerified(plugin.id, accountFeedSessionRevision(plugin))
    ) {
        return AccountFeedEntryEligibility.READY
    }
    return if (plugin.variables.hasNonBlankValue()) {
        AccountFeedEntryEligibility.READY
    } else {
        AccountFeedEntryEligibility.NEEDS_LOGIN
    }
}

/** Enabled plugins from [pluginsList] whose account feeds are ready to display in Library Cloud. */
fun Plugins.readyAccountFeedPlugins(
    pluginsList: List<Plugin> = state.value.plugins,
    accountInfoById: Map<String, PluginAccountInfo> = emptyMap(),
    nowMs: Long = System.currentTimeMillis(),
): List<Plugin> = pluginsList.filter { plugin ->
    accountFeedEligibility(
        plugin = plugin,
        accountInfo = accountInfoById[plugin.id] ?: cachedAccountInfo(plugin.id),
        nowMs = nowMs,
    ) == AccountFeedEntryEligibility.READY
}

/** Enabled plugins from [pluginsList] that support account feeds but currently need login. */
fun Plugins.needsLoginAccountFeedPlugins(
    pluginsList: List<Plugin> = state.value.plugins,
    accountInfoById: Map<String, PluginAccountInfo> = emptyMap(),
    nowMs: Long = System.currentTimeMillis(),
): List<Plugin> = pluginsList.filter { plugin ->
    accountFeedEligibility(
        plugin = plugin,
        accountInfo = accountInfoById[plugin.id] ?: cachedAccountInfo(plugin.id),
        nowMs = nowMs,
    ) == AccountFeedEntryEligibility.NEEDS_LOGIN
}

private suspend fun Plugins.loadAccountFeedPageRaw(
    plugin: Plugin,
    type: AccountFeedType,
    firstPage: Int,
    priority: CallPriority = CallPriority.CATALOG,
): PluginPage = loadPluginPage(firstPage.coerceAtLeast(1), "data") { pageNumber ->
    val raw = client.call(
        source = plugin.source,
        variables = plugin.variables,
        method = type.methodName,
        args = JSONArray().put(pageNumber),
        pluginId = plugin.id,
        priority = priority,
    )
    val obj = raw as? JSONObject ?: error("音源未返回有效分页结果")
    if (!obj.has("data") || obj.isNull("data") || obj.opt("data") !is JSONArray) {
        error("音源返回的数据格式无效（缺少 data 数组）")
    }
    obj
}

private fun parseAccountFeedSongs(plugin: Plugin, dataArray: JSONArray): List<Song> {
    val sliceCount = minOf(dataArray.length(), AccountFeedStore.MAX_PAGE_ITEMS)
    return (0 until sliceCount).mapNotNull { index ->
        dataArray.optJSONObject(index)?.let { item ->
            plugin.song(JSONObject(item.toString()))
        }
    }
}

/**
 * Fetch one uncached `getPersonalRadar(page)` batch without hitting the 500-song UI cache cap.
 * Used by endless Personal Radar queue playback to extend the tail indefinitely.
 */
suspend fun Plugins.fetchPersonalRadarBatch(
    plugin: Plugin,
    page: Int,
    priority: CallPriority = CallPriority.CATALOG,
): PersonalRadarBatch {
    val type = AccountFeedType.PERSONAL_RADAR
    check(type.isSupportedBy(plugin.capabilities)) { "该音源不支持${type.title}" }
    val loaded = loadAccountFeedPageRaw(plugin, type, page, priority = priority)
    val response = loaded.response
    val dataArray = response.opt("data") as? JSONArray ?: error("音源返回的数据格式无效（缺少 data 数组）")
    val songs = parseAccountFeedSongs(plugin, dataArray).distinctBy { it.key }
    val isEnd = response.optBoolean("isEnd", true)
    return PersonalRadarBatch(
        songs = songs,
        loadedPage = loaded.number,
        hasMore = !isEnd,
    )
}

/**
 * Fetch an account feed page from [plugin] without gating on `getAccountInfo()`.
 *
 * - Throws plugin errors (including unauthenticated messages) verbatim — no silent fallback.
 * - Strictly requires a `JSONObject` response containing a `JSONArray` under `"data"`.
 * - Auto-skips up to 5 empty pages when `isEnd == false` within a 35s budget (`isEnd` defaults to `true`).
 * - On `append = true`, merges onto the fresh cached page (or matching-revision [basePage]) and refreshes TTL;
 *   throws [AccountFeedCacheExpiredException] if neither is available instead of silently resetting to page 1.
 * - For `PERSONAL_RADAR` initial loads (`!append`), primes up to [AccountFeedStore.PERSONAL_RADAR_INITIAL_MAX_PAGES]
 *   pages until at least [minInitialItems] unique songs are available (single call when page 1 already qualifies).
 * - Preserves plugin private fields on both [AccountPlaylistItem.data] and [Song.data].
 * - Race-safe: discards cache writes if invalidated, superseded, disabled, removed, or changed in-flight.
 */
suspend fun Plugins.fetchAccountFeed(
    plugin: Plugin,
    type: AccountFeedType,
    append: Boolean = false,
    forceRefresh: Boolean = false,
    clock: () -> Long = System::currentTimeMillis,
    minInitialItems: Int = if (type == AccountFeedType.PERSONAL_RADAR) AccountFeedStore.PERSONAL_RADAR_INITIAL_MIN_SONGS else 0,
    basePage: AccountFeedPage? = null,
    priority: CallPriority = CallPriority.CATALOG,
): AccountFeedPage {
    check(type.isSupportedBy(plugin.capabilities)) { "该音源不支持${type.title}" }
    val now = clock()
    val expectedRevision = accountFeeds.revision(plugin)
    val expectedSessionRevision = accountFeeds.sessionRevision(plugin)
    val cached = accountFeeds.peek(plugin, type, now)

    if (!append && !forceRefresh && cached != null) {
        return cached
    }

    val maxItems = if (type.isPlaylistFeed) AccountFeedStore.MAX_PLAYLISTS else AccountFeedStore.MAX_SONGS
    val effectiveBase: AccountFeedPage?
    val nextPage: Int
    if (append) {
        effectiveBase = cached ?: basePage?.takeIf {
            it.pluginId == plugin.id && it.type == type && it.revision == expectedRevision
        }
        if (effectiveBase == null) {
            throw AccountFeedCacheExpiredException()
        }
        if (!effectiveBase.hasMore || effectiveBase.itemCount >= maxItems) {
            return if (effectiveBase.hasMore && effectiveBase.itemCount >= maxItems) {
                effectiveBase.copy(hasMore = false).also { capped ->
                    accountFeeds.updateCachedIfValid(plugin.id, type, expectedRevision, capped, now)
                }
            } else {
                effectiveBase
            }
        }
        nextPage = (effectiveBase.loadedPage + 1).coerceAtLeast(1)
    } else {
        effectiveBase = null
        nextPage = 1
    }

    val wasInstalled = state.value.plugins.any { it.id == plugin.id }
    val token = accountFeeds.beginFetch(plugin.id, type)

    val loaded = loadAccountFeedPageRaw(plugin, type, nextPage, priority = priority)

    val response = loaded.response
    val dataArray = response.opt("data") as? JSONArray ?: error("音源返回的数据格式无效（缺少 data 数组）")
    var currentLoadedPage = loaded.number
    val initialUpstreamHasMore = !response.optBoolean("isEnd", true)

    val resultPage = if (type.isPlaylistFeed) {
        val sliceCount = minOf(dataArray.length(), AccountFeedStore.MAX_PAGE_ITEMS)
        val incoming = (0 until sliceCount).mapNotNull { index ->
            dataArray.optJSONObject(index)?.let { item ->
                AccountPlaylistItem(
                    pluginId = plugin.id,
                    sourceName = plugin.displayName,
                    data = JSONObject(item.toString()),
                )
            }
        }
        val mergedResult = mergePagedItems(
            existing = effectiveBase?.playlists ?: emptyList(),
            incoming = incoming,
            append = append && effectiveBase != null,
            upstreamHasMore = initialUpstreamHasMore,
            keyOf = { it.dedupKey },
            maxItems = AccountFeedStore.MAX_PLAYLISTS,
        )
        val finishedAt = clock()
        AccountFeedPage(
            pluginId = plugin.id,
            type = type,
            playlists = mergedResult.items,
            loadedPage = currentLoadedPage,
            hasMore = mergedResult.hasMore,
            loadedAtMs = finishedAt,
            revision = expectedRevision,
        )
    } else {
        val incoming = parseAccountFeedSongs(plugin, dataArray)
        val initialMerge = mergePagedItems(
            existing = effectiveBase?.songs ?: emptyList(),
            incoming = incoming,
            append = append && effectiveBase != null,
            upstreamHasMore = initialUpstreamHasMore,
            keyOf = { it.key },
            maxItems = AccountFeedStore.MAX_SONGS,
        )
        var merged = initialMerge.items
        var hasMoreAfterMerge = initialMerge.hasMore
        val targetItems = minInitialItems.coerceAtMost(AccountFeedStore.MAX_SONGS)
        if (!append && type == AccountFeedType.PERSONAL_RADAR && targetItems > 0) {
            var pagesFetched = 1
            while (
                merged.size < targetItems &&
                hasMoreAfterMerge &&
                pagesFetched < AccountFeedStore.PERSONAL_RADAR_INITIAL_MAX_PAGES &&
                accountFeeds.isCurrentToken(plugin.id, type, token)
            ) {
                val extraLoaded = try {
                    loadAccountFeedPageRaw(plugin, type, currentLoadedPage + 1, priority = priority)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (merged.isNotEmpty()) {
                        hasMoreAfterMerge = true
                        break
                    }
                    throw e
                }
                val extraResponse = extraLoaded.response
                val extraData = extraResponse.opt("data") as? JSONArray
                if (extraData == null) {
                    if (merged.isNotEmpty()) {
                        hasMoreAfterMerge = true
                        break
                    }
                    error("音源返回的数据格式无效（缺少 data 数组）")
                }
                val extraSongs = parseAccountFeedSongs(plugin, extraData)
                val extraMerge = mergePagedItems(
                    existing = merged,
                    incoming = extraSongs,
                    append = true,
                    upstreamHasMore = !extraResponse.optBoolean("isEnd", true),
                    keyOf = { it.key },
                    maxItems = AccountFeedStore.MAX_SONGS,
                )
                currentLoadedPage = extraLoaded.number
                pagesFetched++
                merged = extraMerge.items
                hasMoreAfterMerge = extraMerge.hasMore
                if (extraMerge.added.isEmpty()) break
            }
        }
        val finishedAt = clock()
        AccountFeedPage(
            pluginId = plugin.id,
            type = type,
            songs = merged,
            loadedPage = currentLoadedPage,
            hasMore = hasMoreAfterMerge,
            loadedAtMs = finishedAt,
            revision = expectedRevision,
        )
    }

    val committed = accountFeeds.commitFetch(
        pluginId = plugin.id,
        type = type,
        token = token,
        expectedRevision = expectedRevision,
        expectedSessionRevision = expectedSessionRevision,
        page = resultPage,
        stillValid = {
            if (!wasInstalled) {
                accountFeeds.revision(plugin) == expectedRevision
            } else {
                val current = state.value.plugins.firstOrNull { it.id == plugin.id }
                current != null &&
                    type.isSupportedBy(current.capabilities) &&
                    accountFeeds.revision(current) == expectedRevision
            }
        },
    )
    return if (committed) resultPage else (accountFeeds.peek(plugin, type, resultPage.loadedAtMs) ?: resultPage)
}
