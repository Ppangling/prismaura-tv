package tv.prism.sources

import android.content.Context
import android.content.SharedPreferences
import tv.prism.library.RestoreJournal
import android.util.AtomicFile
import androidx.work.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.WeakHashMap
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import tv.prism.catalog.PluginCapabilities
import tv.prism.library.backupArray
import tv.prism.library.backupObject
import tv.prism.library.Song
import tv.prism.updates.compareVersions
import tv.prism.playback.MediaCacheTtl
import tv.prism.playback.MediaSourceCache
import tv.prism.playback.requireSupportedAudioEncryption
import tv.prism.playback.resolveMediaSourceCacheTtl
import tv.prism.playback.VideoSource
import tv.prism.playback.videoSource
import tv.prism.playback.pluginVideoQualities
import tv.prism.playback.videoQualityRank

/** The original JSON song object and plugin code are kept intact for later plugin calls. */
data class Plugin(
    val id: String, val url: String, val source: String, val metadata: JSONObject, val variables: JSONObject,
    val enabled: Boolean = true,
    /* Which subscription produced this plugin. Empty means it was imported from a local file
       and can be deleted outright; a subscription-owned plugin is only disabled, because
       deleting it would just come back on the next sync. */
    val origin: String = "",
    /* When true, background auto-update and batch subscription sync skip this plugin;
       explicit single-plugin manual refresh still works. */
    val pinnedVersion: Boolean = false,
) {
    val capabilities get() = PluginCapabilities(metadata)
    /** MusicFree 1.0 renamed search type `'sheet'` to `'playlist'`; treat both as equivalent.
     *  `'lyric'` is opt-in and must be explicitly declared in `supportedSearchType`. */
    fun supportsSearchType(type: String): Boolean {
        if (!capabilities.has("search")) return false
        val supported = metadata.optJSONArray("supportedSearchType") ?: return type != "lyric"
        val isPlaylist = type == "sheet" || type == "playlist"
        return (0 until supported.length()).any { i ->
            val declared = supported.optString(i)
            if (isPlaylist) declared == "sheet" || declared == "playlist" else declared == type
        }
    }
    // origin == url is a standalone online JS; a different origin is its JSON subscription.
    val subscriptionManaged get() = origin.isNotBlank() && origin != url
    fun song(data: JSONObject) = Song(id, data, displayName)
    val updateUrl: String get() {
        val declared = metadata.optString("srcUrl").ifBlank { url }
        return runCatching {
            if (url.isBlank()) declared.toHttpUrl().toString()
            else url.toHttpUrl().resolve(declared)?.toString().orEmpty()
        }.getOrDefault("")
    }
    /** Subscription-managed plugins update from their subscription channel URL first (falling back
        to plugin-declared srcUrl); standalone plugins follow MusicFree srcUrl first. */
    internal fun updateCandidates(): List<String> =
        (if (subscriptionManaged) listOf(url, updateUrl) else listOf(updateUrl, url))
            .filter { it.isNotBlank() }
            .distinct()
    val name get() = metadata.optString("platform", "未知插件")
    private val identifiedPlatform get() = MusicPlatform.identify(name, metadata.optString("name"), url)
    val platform get() = SourcePlatforms.get(id) ?: identifiedPlatform
    val displayName: String get() {
        val detected = SourcePlatforms.forLabel(id, identifiedPlatform)
        val title = when (detected) {
            MusicPlatform.AGGREGATE, MusicPlatform.SUBSONIC -> metadata.optString("name").ifBlank { name }
            MusicPlatform.OTHER -> name
            else -> return detected.label
        }
        return title.replace('_', ' ').replace('-', ' ').replace(Regex("\\s+"), " ").trim().ifBlank { "未命名音源" }
    }
}

internal const val MIN_PLAUSIBLE_WALL_CLOCK_MS = 1_704_067_200_000L // 2024-01-01T00:00:00Z
internal const val CLOCK_SKEW_SSL_MESSAGE = "设备系统时间不正确，请检查网络自动校时设置"

internal fun clockSkewSslMessageOrNull(
    error: Throwable?,
    nowMs: Long = System.currentTimeMillis(),
): String? {
    if (error == null || nowMs >= MIN_PLAUSIBLE_WALL_CLOCK_MS) return null
    val isSsl = generateSequence(error) { it.cause }
        .take(8)
        .any { it is javax.net.ssl.SSLException || it is java.security.cert.CertificateException }
    return if (isSsl) CLOCK_SKEW_SSL_MESSAGE else null
}

/* Mask potentially sensitive configuration fields in the TV and phone interfaces. */
private val credentialSubstrings = listOf(
    "password", "passwd", "cookie", "token", "secret", "sessdata",
    "session", "authst", "keyst", "musickey", "api_key", "apikey", "cardkey",
)
private val shortCkPattern = Regex("(^|[_-])ck($|[_-])", RegexOption.IGNORE_CASE)
fun isCredentialKey(key: String): Boolean =
    credentialSubstrings.any { key.contains(it, ignoreCase = true) } ||
        shortCkPattern.containsMatchIn(key) ||
        key.endsWith("Ck")
data class PluginsState(
    val plugins: List<Plugin> = emptyList(),
    val subscriptions: List<String> = emptyList(),
    val error: String? = null,
    /* address → id of a removed source. Favorites and history are keyed by plugin id, so
       re-importing the same address reuses the old id and those entries attach again. */
    val removed: Map<String, String> = emptyMap(),
    val subscriptionDescriptions: Map<String, String> = emptyMap(),
) {
    internal val pluginSignature by lazy {
        plugins.joinToString("|") { "${it.id}:${it.enabled}:${it.source.hashCode()}:${it.metadata}:${it.variables}" }
    }
}
/** A confirmation binds the exact code and the installed revision, never a re-download. */
data class PluginReplacement(
    val candidates: List<Plugin>,
    val incoming: Plugin,
    val reason: String = "",
    val allowSubscriptionUpdate: Boolean = false,
    val allowIndependentInstall: Boolean = true,
) {
    fun replacementBlocker(target: Plugin): String? = when {
        target.subscriptionManaged && !allowSubscriptionUpdate -> "此音源由订阅管理，请通过原订阅更新"
        (compareVersions(incoming.metadata.optString("version"), target.metadata.optString("version")) ?: 0) < 0 -> "已安装版本较新，不能降级覆盖"
        else -> null
    }
}
data class SyncResult(
    val message: String,
    val failed: Boolean = false,
    val replacements: List<PluginReplacement> = emptyList(),
    internal val skippedLocked: Int = 0,
    internal val skippedDisabled: Int = 0,
    internal val updatedCount: Int = 0,
    internal val totalCount: Int = 0,
    internal val errorMessages: List<String> = emptyList(),
    internal val subscriptionUrl: String? = null,
)

/** (done, total, label) for a long sync: the screen says "正在更新 3/6：酷狗音乐" with it. */
typealias Progress = (done: Int, total: Int, label: String) -> Unit

internal data class MediaSourceResolution(val source: JSONObject?, val fromCache: Boolean)

class Plugins(private val context: Context, val client: PluginClient) {
    private data class ManifestEntry(val url: String, val sha256: String? = null)
    private data class DownloadedPayload(val text: String, val sha256: String, val finalUrl: String)
    private data class DownloadedSource(val source: String, val metadata: JSONObject?, val downloadedFromUrl: String)

    private val mutex = Mutex()
    private val updateMutex = Mutex()
    private val storage = PluginStorage(context)
    private val mediaCache = MediaSourceCache(File(context.cacheDir, "media-sources"))
    internal val accountFeeds = AccountFeedStore()
    internal var mediaCacheClock: () -> Long = System::currentTimeMillis
    internal var downloadCallTimeoutMs: Long = 60_000L
    internal var httpOverride: OkHttpClient? = null
    internal fun newHttpBuilderForTest(): OkHttpClient.Builder = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .addNetworkInterceptor(rejectHttpsDowngradeInterceptor())
    private val http by lazy { newHttpBuilderForTest().build() }
    private val mutable = MutableStateFlow(read())
    val state: StateFlow<PluginsState> = mutable
    /* Tier refreshes outlive the screen or task that saved the configuration; one job per plugin, latest wins. */
    private val tierScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val tierJobs = mutableMapOf<String, Job>()
    private var schemaRefreshJob: Job? = null

    init {
        scheduleStaleMetadataRefresh(mutable.value.plugins)
    }

    private fun read(): PluginsState = try {
        RestoreJournal.beforeFirstRead(context)
        storage.read()?.let(::parse) ?: PluginsState()
    } catch (e: Exception) { PluginsState(error = "插件数据读取失败，已停止写入：${e.message}") }

    private fun parse(root: JSONObject): PluginsState {
        val arr = root.backupArray("plugins")
        val plugins = (0 until arr.length()).map { i ->
            val p = arr.getJSONObject(i)
            Plugin(p.getString("id"), p.optString("url"), p.getString("source"), p.getJSONObject("metadata"), p.backupObject("variables"),
                p.optBoolean("enabled", true), p.optString("origin"), p.optBoolean("pinnedVersion", false))
        }
        require(plugins.mapTo(hashSetOf()) { it.id }.size == plugins.size) { "音源标识重复" }
        val subscriptions = root.backupArray("subscriptions")
        val removed = root.backupObject("removed").let { obj ->
            obj.keys().asSequence().associateWith { obj.getString(it) }
        }
        val rawUrls = (0 until subscriptions.length()).map { subscriptions.getString(it) }.distinct()
        val descriptions = root.backupObject("subscriptionDescriptions")
        val urls = rawUrls.filterNot { subUrl ->
            val isStandaloneScriptUrl = plugins.any { it.url == subUrl && !it.subscriptionManaged } || subUrl in removed
            val hasManagedChild = plugins.any { it.subscriptionManaged && it.origin == subUrl }
            val hasDescription = (descriptions.opt(subUrl) as? String)?.trim()?.isNotBlank() == true
            isStandaloneScriptUrl && !hasManagedChild && !hasDescription
        }
        return PluginsState(plugins, urls, removed = removed, subscriptionDescriptions = urls.mapNotNull { url ->
            (descriptions.opt(url) as? String)?.trim()?.take(1024)?.takeIf { it.isNotBlank() }?.let { url to it }
        }.toMap())
    }

    private fun write(state: PluginsState) {
        check(mutable.value.error == null) { mutable.value.error ?: "数据读取失败" }
        storage.write(state)
        mutable.value = state
    }

    /* 备份保留插件源码、配置变量和订阅地址；恢复时整份替换，不做合并。 */
    fun backupRoot(includeCredentials: Boolean): JSONObject {
        val state = mutable.value
        check(state.error == null) { state.error ?: "插件数据读取失败，无法导出备份" }
        val plugins = JSONArray()
        state.plugins.forEach { p ->
            val variables = JSONObject()
            p.variables.keys().forEach { key ->
                if (includeCredentials || !isCredentialKey(key)) variables.put(key, p.variables.get(key))
            }
            plugins.put(JSONObject().put("id", p.id).put("url", p.url).put("source", p.source)
                .put("metadata", p.metadata).put("variables", variables).put("enabled", p.enabled)
                .put("origin", p.origin).put("pinnedVersion", p.pinnedVersion))
        }
        val removed = JSONObject().apply { state.removed.forEach { (url, id) -> put(url, id) } }
        return JSONObject().put("plugins", plugins).put("subscriptions", JSONArray(state.subscriptions)).put("removed", removed)
            .put("subscriptionDescriptions", JSONObject(state.subscriptionDescriptions))
    }

    internal fun parseBackup(root: JSONObject): PluginsState {
        root.getJSONArray("plugins")
        return parse(root)
    }

    internal suspend fun restoreBackup(
        next: PluginsState,
        journal: RestoreJournal,
        preferences: Map<String, SharedPreferences>,
        afterWrite: suspend () -> Unit,
    ) = mutex.withLock {
        val previousIds = mutable.value.plugins.map { it.id }
        storage.replace(next, journal, preferences, afterWrite)
        mutable.value = next
        val affectedIds = (previousIds + next.plugins.map { it.id }).distinct()
        cleanupRemovedPlugins(affectedIds)
        withContext(Dispatchers.IO) {
            runCatching { mediaCache.clearAll() }
                .onFailure { if (it is CancellationException) throw it }
        }
        clearAllAccountFeeds()
        scheduleStaleMetadataRefresh(next.plugins)
        next.plugins.filter { it.variables.length() > 0 }.forEach(::scheduleTierRefresh)
    }

    suspend fun importSource(source: String, url: String = "", origin: String = ""): SyncResult =
        updateMutex.withLock { storeSource(source, url, origin) }

    private fun parseManifestEntries(
        manifest: JSONObject,
        baseUrl: HttpUrl?,
        missingPluginsMessage: String = "订阅文件缺少 plugins 列表",
    ): List<ManifestEntry> {
        val list = manifest.optJSONArray("plugins") ?: error(missingPluginsMessage)
        require(list.length() in 1..200) { "订阅应包含 1 至 200 个插件" }
        val byUrl = LinkedHashMap<String, ManifestEntry>()
        for (i in 0 until list.length()) {
            val obj = list.getJSONObject(i)
            val resolved = if (baseUrl == null) {
                val link = obj.optString("url").trim()
                try { normalizeUrl(link) } catch (_: Exception) {
                    error("本地订阅 JSON 中的插件地址必须为完整 http/https 链接")
                }
            } else {
                val link = obj.getString("url")
                val rawResolved = baseUrl.resolve(link)?.toString() ?: error("无效的插件地址")
                normalizeUrl(rawResolved)
            }
            val rawSha = (obj.opt("sha256") as? String)?.trim()?.removePrefix("sha256:")?.lowercase(Locale.ROOT).orEmpty()
            val sha256 = if (rawSha.isNotEmpty()) {
                require(SHA256_HEX_PATTERN.matches(rawSha)) { "订阅中的 sha256 格式无效" }
                rawSha
            } else null
            val previous = byUrl[resolved]
            if (previous != null) {
                require(previous.sha256 == null || sha256 == null || previous.sha256 == sha256) {
                    "订阅中同一插件的 sha256 校验值冲突"
                }
                if (previous.sha256 == null && sha256 != null) byUrl[resolved] = ManifestEntry(resolved, sha256)
            } else {
                byUrl[resolved] = ManifestEntry(resolved, sha256)
            }
        }
        return byUrl.values.toList()
    }

    suspend fun importSubscriptionJson(raw: String, onProgress: Progress? = null): SyncResult =
        updateMutex.withLock {
            val trimmed = raw.removePrefix("\uFEFF").trim()
            require(trimmed.startsWith("{")) { "订阅 JSON 格式无效" }
            require(trimmed.toByteArray(Charsets.UTF_8).size <= MAX_MANIFEST) { "订阅文件过大（上限 ${MAX_MANIFEST / 1024} KiB）" }
            val manifest = JSONObject(trimmed)
            val entries = parseManifestEntries(
                manifest = manifest,
                baseUrl = null,
                missingPluginsMessage = "这不是有效的插件订阅文件（缺少 plugins 列表）；如为备份文件请前往「设置 → 数据与反馈」恢复",
            )
            syncUrls(entries, origin = "", onProgress = onProgress, describePriority = CallPriority.CATALOG, background = false)
        }

    private suspend fun storeSource(
        rawSource: String,
        url: String,
        origin: String,
        replacingId: String? = null,
        manifestUrls: Set<String>? = null,
        precomputedMetadata: JSONObject? = null,
        describePriority: CallPriority = CallPriority.CATALOG,
        downloadedFromUrl: String? = null,
        respectBatchSkips: Boolean = false,
        background: Boolean = false,
    ): SyncResult {
        val source = rawSource.removePrefix("\uFEFF")
        require(source.isNotBlank()) { "插件文件为空" }
        require(!tv.prism.remote.looksLikeBinaryText(source)) { "文件包含二进制内容，仅支持 .js 插件脚本" }
        val head = source.trimStart().take(64).lowercase(Locale.ROOT)
        require(!head.startsWith("<!doctype html") && !head.startsWith("<html")) { "内容是网页 HTML，不是有效的 .js 插件脚本" }
        require(source.toByteArray(Charsets.UTF_8).size <= MAX_SCRIPT) { "插件文件过大（单个上限 ${MAX_SCRIPT / 1024} KiB）" }
        val installed = state.value.plugins
        val targets = if (replacingId != null) installed.filter { it.id == replacingId }
            else installed.filter { url.isNotBlank() && (it.url == url || it.updateUrl == url) }
        require(targets.size <= 1) { "多个音源使用同一更新地址，无法确定更新对象" }
        val previous = targets.singleOrNull()
        check(replacingId == null || previous != null) { "音源已移除，已取消更新" }
        // A selected update belongs to its UUID; another independent instance must not swallow it.
        // If a subscription moved an unchanged script to a new versioned URL, let it update the URL below.
        val duplicate = if (previous != null) previous.takeIf { it.source.removePrefix("\uFEFF") == source && it.url == url }
            else installed.firstOrNull {
                it.source.removePrefix("\uFEFF") == source &&
                    !(origin.isNotBlank() && origin != url && manifestUrls != null && it.origin == origin && it.url !in manifestUrls)
            }
        duplicate?.let { return SyncResult("插件已安装：${it.displayName}") }
        // Initial inspection before installation runs with empty variables and no Cookie identity.
        val describeBaseUrl = downloadedFromUrl?.takeIf { it.isNotBlank() } ?: url
        val metadata = precomputedMetadata ?: describeSource(source, describeBaseUrl, describePriority, previous?.displayName)
        val incoming = Plugin(UUID.randomUUID().toString(), url, source, metadata, JSONObject(), origin = origin)
        return mutex.withLock {
            val state = mutable.value
            check(state.error == null) { state.error ?: "插件数据读取失败" }
            val migratedFromSameSubscription = previous == null && incoming.subscriptionManaged && manifestUrls != null
            val old = if (previous != null) {
                state.plugins.firstOrNull { it.id == previous.id }.also { checkRevision(previous, it) }
            } else if (migratedFromSameSubscription) {
                state.plugins.singleOrNull {
                    it.origin == origin && it.name == incoming.name && it.url !in manifestUrls!!
                }
            } else null
            if (respectBatchSkips && old != null) {
                if (old.pinnedVersion) {
                    return@withLock SyncResult("已跳过锁定版本：${old.displayName}", skippedLocked = 1)
                }
                if (background && !old.enabled) {
                    return@withLock SyncResult("已跳过停用音源：${old.displayName}", skippedDisabled = 1)
                }
            }
            val existing = if (old != null) old.takeIf { it.source.removePrefix("\uFEFF") == source && it.url == url }
                else state.plugins.firstOrNull { it.source.removePrefix("\uFEFF") == source }
            existing?.let { return@withLock SyncResult("插件已安装：${it.displayName}") }
            val named = if (old == null) state.plugins.filter { it.name == incoming.name } else emptyList()
            check(old == null || old.name == incoming.name || state.plugins.none { it.id != old.id && it.name == incoming.name }) {
                "插件名称与另一个已安装音源冲突，已保留原插件"
            }
            if (old == null && named.isNotEmpty()) {
                SyncResult("发现同名音源「${incoming.displayName}」，请选择覆盖或并存安装", replacements = listOf(PluginReplacement(named, incoming)))
            } else {
                val allowManifestHostSwitch = old != null &&
                    old.subscriptionManaged &&
                    incoming.subscriptionManaged &&
                    manifestUrls != null &&
                    old.origin == origin &&
                    downloadedFromUrl != null &&
                    downloadedFromUrl in manifestUrls &&
                    runCatching { downloadedFromUrl.trim().toHttpUrl().isHttps }.getOrDefault(false)
                val safetyIssue = old?.let { updateSafetyIssue(it, incoming, downloadedFromUrl, allowManifestHostSwitch) }
                if (old != null && safetyIssue != null) {
                    SyncResult(
                        "音源「${old.displayName}」${safetyIssue}，已保留原音源等待手动确认",
                        replacements = listOf(
                            PluginReplacement(
                                candidates = listOf(old),
                                incoming = incoming,
                                reason = safetyIssue,
                                allowSubscriptionUpdate = old.subscriptionManaged,
                                allowIndependentInstall = false,
                            ),
                        ),
                    )
                } else {
                    checkVersion(incoming, old)
                    val removedId = state.removed[url]
                    val identified = if (old == null && removedId != null && state.plugins.none { it.id == removedId }) {
                        incoming.copy(id = removedId)
                    } else incoming
                    val sameSubscriptionChannelMoved = old != null &&
                        incoming.subscriptionManaged &&
                        manifestUrls != null &&
                        old.origin == origin &&
                        old.url != url &&
                        old.url !in manifestUrls &&
                        url in manifestUrls
                    savePlugin(state, identified, old, adoptRemoteChannel = sameSubscriptionChannelMoved)
                }
            }
        }
    }

    suspend fun confirmReplacement(replacement: PluginReplacement, targetId: String = replacement.candidates.single().id): SyncResult = updateMutex.withLock {
        mutex.withLock {
            val state = mutable.value
            val expected = replacement.candidates.firstOrNull { it.id == targetId } ?: error("请选择已有音源作为替换对象")
            val current = state.plugins.firstOrNull { it.id == targetId } ?: error("音源已移除，请重新导入")
            checkRevision(expected, current)
            replacement.replacementBlocker(current)?.let { error(it) }
            savePlugin(state, replacement.incoming, current, adoptRemoteChannel = true)
        }
    }

    suspend fun installIndependent(replacement: PluginReplacement): SyncResult = updateMutex.withLock {
        mutex.withLock install@{
            require(replacement.allowIndependentInstall) { "音源更新确认不支持并存安装，请选择覆盖更新或取消" }
            val state = mutable.value
            require(replacement.incoming.url.isBlank() || state.plugins.none { it.url == replacement.incoming.url }) {
                "已存在相同更新地址的音源，请选择覆盖更新"
            }
            state.plugins.firstOrNull { it.source.removePrefix("\uFEFF") == replacement.incoming.source }?.let {
                return@install SyncResult("插件已安装：${it.displayName}")
            }
            // A separate install must never revive a removed UUID and its old Cookie namespace.
            savePlugin(state, replacement.incoming.copy(id = UUID.randomUUID().toString()), null)
        }
    }

    private fun checkRevision(expected: Plugin, current: Plugin?) {
        check(current != null && current.source == expected.source && current.url == expected.url && current.origin == expected.origin) {
            "音源已移除或更新，请重新导入"
        }
    }

    private fun checkVersion(incoming: Plugin, previous: Plugin?) {
        if (previous != null) require((compareVersions(incoming.metadata.optString("version"), previous.metadata.optString("version")) ?: 0) >= 0) {
            "插件版本低于已安装版本，已保留 ${previous.metadata.optString("version")}"
        }
    }

    private suspend fun describeSource(
        source: String,
        url: String,
        priority: CallPriority = CallPriority.CATALOG,
        diagnosticName: String? = null,
    ): JSONObject {
        val metadata = client.call(source, JSONObject(), "describe", priority = priority, diagnosticName = diagnosticName)
            as? JSONObject ?: error("音源格式无效，请选择 MusicFree 插件文件。")
        if (url.isNotBlank() && metadata.optString("srcUrl").isNotBlank()) {
            url.toHttpUrl().resolve(metadata.optString("srcUrl"))?.let { metadata.put("srcUrl", it.toString()) }
        }
        return metadata
    }

    private fun rejectHttpsDowngradeInterceptor() = okhttp3.Interceptor { chain ->
        val original = chain.call().request().url
        val current = chain.request().url
        if (original.isHttps && !current.isHttps) {
            throw java.io.IOException("不允许从 HTTPS 降级重定向到 HTTP")
        }
        chain.proceed(chain.request())
    }

    private fun isProtocolDowngrade(previousUrl: String, nextUrl: String): Boolean {
        val prev = runCatching { previousUrl.trim().toHttpUrl() }.getOrNull() ?: return false
        val next = runCatching { nextUrl.trim().toHttpUrl() }.getOrNull() ?: return false
        return prev.isHttps && !next.isHttps
    }

    private fun isSameOriginOrUpgrade(previousUrl: String, nextUrl: String): Boolean {
        val prev = runCatching { previousUrl.trim().toHttpUrl() }.getOrNull() ?: return true
        val next = runCatching { nextUrl.trim().toHttpUrl() }.getOrNull() ?: return true
        if (prev.isHttps && !next.isHttps) return false
        if (!prev.host.equals(next.host, ignoreCase = true)) return false
        if (prev.port == next.port) return true
        return !prev.isHttps && next.isHttps && prev.port == 80 && next.port == 443
    }

    private fun updateSafetyIssue(
        old: Plugin,
        incoming: Plugin,
        downloadedFromUrl: String?,
        allowManifestHostSwitch: Boolean = false,
    ): String? {
        val newSrcUrl = incoming.metadata.optString("srcUrl").trim()
            .takeIf { it.isNotBlank() }
            ?.let { incoming.updateUrl }
            .orEmpty()
        val baselineUrls = listOf(old.url, old.updateUrl).filter { it.isNotBlank() }.distinct()
        if (old.url.isNotBlank()) {
            if (downloadedFromUrl != null && isProtocolDowngrade(old.url, downloadedFromUrl)) {
                return "更新地址从 HTTPS 降级为 HTTP"
            }
            if (incoming.url.isNotBlank() && isProtocolDowngrade(old.url, incoming.url)) {
                return "更新地址从 HTTPS 降级为 HTTP"
            }
            if (newSrcUrl.isNotBlank() && isProtocolDowngrade(old.url, newSrcUrl)) {
                return "插件 srcUrl 从 HTTPS 降级为 HTTP"
            }
        }
        if (old.updateUrl.isNotBlank()) {
            if (downloadedFromUrl != null && isProtocolDowngrade(old.updateUrl, downloadedFromUrl)) {
                return "更新地址从 HTTPS 降级为 HTTP"
            }
            if (newSrcUrl.isNotBlank() && isProtocolDowngrade(old.updateUrl, newSrcUrl)) {
                return "插件 srcUrl 从 HTTPS 降级为 HTTP"
            }
        }
        if (newSrcUrl.isNotBlank() && baselineUrls.isNotEmpty() && baselineUrls.none { isSameOriginOrUpgrade(it, newSrcUrl) }) {
            val newHost = runCatching { newSrcUrl.toHttpUrl().host }.getOrDefault(newSrcUrl)
            return "插件 srcUrl 切换到了不同来源（$newHost）"
        }
        if (!allowManifestHostSwitch && downloadedFromUrl != null && baselineUrls.isNotEmpty() && baselineUrls.none { isSameOriginOrUpgrade(it, downloadedFromUrl) }) {
            val newHost = runCatching { downloadedFromUrl.toHttpUrl().host }.getOrDefault(downloadedFromUrl)
            return "更新来源切换到了不同主机（$newHost）"
        }
        return null
    }

    private fun mergeTierMetadata(base: JSONObject, refreshed: JSONObject): JSONObject {
        val merged = JSONObject(base.toString())
        for (key in TIER_METADATA_KEYS) {
            if (refreshed.has(key)) merged.put(key, refreshed.get(key))
            else merged.remove(key)
        }
        return merged
    }

    private fun sameTierMetadata(a: JSONObject, b: JSONObject): Boolean =
        TIER_METADATA_KEYS.all { key -> a.opt(key)?.toString() == b.opt(key)?.toString() }

    private fun mergeSchemaMetadata(base: JSONObject, refreshed: JSONObject): JSONObject {
        val merged = JSONObject(base.toString())
        for (key in SCHEMA_METADATA_KEYS) {
            if (refreshed.has(key) && !refreshed.isNull(key)) merged.put(key, refreshed.get(key))
            else merged.remove(key)
        }
        return merged
    }

    private fun sameSchemaMetadata(a: JSONObject, b: JSONObject): Boolean =
        SCHEMA_METADATA_KEYS.all { key -> a.opt(key)?.toString() == b.opt(key)?.toString() }

    /**
     * Re-describes persisted plugins whose metadata was captured by an older runtime schema
     * (e.g. before MusicFree 1.0 `playlist` capability detection). Runs anonymously with empty
     * variables and merges only schema/capability/searchType/hints fields so identity (`platform`,
     * `version`, `srcUrl`) and variable-dependent quality ladders are never clobbered.
     */
    private fun scheduleStaleMetadataRefresh(plugins: List<Plugin>) {
        if (mutable.value.error != null) return
        val stale = plugins.filter {
            it.source.isNotBlank() && it.metadata.optInt("metadataSchema", 0) < CURRENT_METADATA_SCHEMA
        }
        synchronized(tierJobs) {
            schemaRefreshJob?.cancel()
            if (stale.isEmpty()) {
                schemaRefreshJob = null
                return
            }
            val job = tierScope.launch(start = CoroutineStart.LAZY) { refreshStaleMetadata(stale) }
            schemaRefreshJob = job
            job.invokeOnCompletion { synchronized(tierJobs) { if (schemaRefreshJob === job) schemaRefreshJob = null } }
            job.start()
        }
    }

    private suspend fun refreshStaleMetadata(stale: List<Plugin>) {
        for (plugin in stale) {
            val snapshot = mutable.value.plugins.firstOrNull { it.id == plugin.id } ?: continue
            if (snapshot.source != plugin.source || snapshot.metadata.optInt("metadataSchema", 0) >= CURRENT_METADATA_SCHEMA) continue
            val refreshed = withTimeoutOrNull(TIER_REFRESH_BUDGET_MS) {
                runCatching {
                    client.call(plugin.source, JSONObject(), "describe", pluginId = plugin.id, timeoutMs = TIER_REFRESH_BUDGET_MS, priority = CallPriority.BACKGROUND) as? JSONObject
                }.onFailure { if (it is CancellationException) throw it }.getOrNull()
            } ?: continue
            mutex.withLock {
                val state = mutable.value
                if (state.error != null) return@withLock
                val current = state.plugins.firstOrNull { it.id == plugin.id } ?: return@withLock
                if (current.source != plugin.source || current.metadata.optInt("metadataSchema", 0) >= CURRENT_METADATA_SCHEMA) return@withLock
                val merged = mergeSchemaMetadata(current.metadata, refreshed)
                if (sameSchemaMetadata(current.metadata, merged)) return@withLock
                withContext(Dispatchers.IO) {
                    write(state.copy(plugins = state.plugins.map { if (it.id == plugin.id) it.copy(metadata = merged) else it }))
                }
            }
        }
    }

    /**
     * Some plugins declare quality ladders from their saved variables (e.g. a Bilibili Cookie unlocks
     * 1080P/4K and Hi-Res), so the ladder captured at install time goes stale after login or logout.
     * Re-evaluate only those tier fields in the background with the saved variables; identity fields
     * such as `platform` and `version` stay as accepted. The caller never waits: a slow worker must
     * not hold the content-task lock or the configuration screen.
     */
    private fun scheduleTierRefresh(plugin: Plugin) {
        val source = plugin.source
        val variables = JSONObject(plugin.variables.toString())
        synchronized(tierJobs) {
            tierJobs.remove(plugin.id)?.cancel()
            val job = tierScope.launch(start = CoroutineStart.LAZY) { refreshTiers(plugin.id, source, variables) }
            tierJobs[plugin.id] = job
            job.invokeOnCompletion { synchronized(tierJobs) { if (tierJobs[plugin.id] === job) tierJobs.remove(plugin.id) } }
            job.start()
        }
    }

    /** Lets tests wait for pending ladder and metadata-schema refreshes to settle. */
    internal suspend fun awaitTierRefresh() {
        val jobs = synchronized(tierJobs) { tierJobs.values.toList() + listOfNotNull(schemaRefreshJob) }
        jobs.joinAll()
    }

    /** Lets tests wait specifically for pending stale metadata-schema refreshes to settle. */
    internal suspend fun awaitMetadataRefresh() {
        synchronized(tierJobs) { schemaRefreshJob }?.join()
    }

    private suspend fun refreshTiers(pluginId: String, expectedSource: String, expectedVariables: JSONObject) {
        val expectedVarText = expectedVariables.toString()
        val refreshed = withTimeoutOrNull(TIER_REFRESH_BUDGET_MS) {
            runCatching {
                client.call(expectedSource, expectedVariables, "describe", pluginId = pluginId, timeoutMs = TIER_REFRESH_BUDGET_MS, priority = CallPriority.BACKGROUND) as? JSONObject
            }.onFailure { if (it is CancellationException) throw it }.getOrNull()
        } ?: return
        mutex.withLock {
            val state = mutable.value
            val current = state.plugins.firstOrNull { it.id == pluginId } ?: return@withLock
            // A newer save or update owns the next refresh; never apply a ladder computed for older inputs.
            if (current.source != expectedSource || current.variables.toString() != expectedVarText) return@withLock
            val merged = mergeTierMetadata(current.metadata, refreshed)
            if (sameTierMetadata(current.metadata, merged)) return@withLock
            withContext(Dispatchers.IO) {
                write(state.copy(plugins = state.plugins.map { if (it.id == pluginId) it.copy(metadata = merged) else it }))
            }
        }
    }

    /** Caller holds mutex. File replacement retains the installed online channel, if any. */
    private suspend fun savePlugin(
        state: PluginsState,
        incoming: Plugin,
        previous: Plugin?,
        adoptRemoteChannel: Boolean = false,
    ): SyncResult {
        val keepChannel = previous != null && (!adoptRemoteChannel || incoming.url.isBlank())
        val variables = previous?.variables ?: JSONObject()
        val plugin = incoming.copy(
            id = previous?.id ?: incoming.id,
            url = if (keepChannel) previous!!.url.ifBlank { incoming.url } else incoming.url,
            origin = if (keepChannel) previous!!.origin.ifBlank { incoming.origin } else incoming.origin,
            variables = variables,
            enabled = previous?.enabled ?: true,
            pinnedVersion = previous?.pinnedVersion ?: incoming.pinnedVersion,
        )
        val updated = if (previous == null) state.plugins + plugin else state.plugins.map { if (it.id == previous.id) plugin else it }
        // A different remote import switches channel only after confirmation; an obsolete single-URL
        // subscription must not later try to reinstall the old channel. Shared manifests stay intact.
        val obsolete = previous?.origin?.takeIf { it == previous.url && it != plugin.origin && updated.none { p -> p.origin == it } }
        val newSubscription = plugin.origin.takeIf { plugin.subscriptionManaged }
        val subscriptions = (state.subscriptions.filterNot { it == obsolete } + listOfNotNull(newSubscription)).distinct()
        withContext(Dispatchers.IO) { write(state.copy(plugins = updated, subscriptions = subscriptions, removed = state.removed - plugin.url,
            subscriptionDescriptions = state.subscriptionDescriptions.filterKeys { it in subscriptions })) }
        if (previous != null) {
            client.invalidatePlugin(plugin.id)
            clearAccountFeeds(plugin.id)
        }
        // The new script was described anonymously; a configured plugin needs its own ladder again.
        if (variables.length() > 0) scheduleTierRefresh(plugin)
        return SyncResult("已${if (previous == null) "导入" else "更新"}插件：${plugin.displayName}")
    }

    /** Progress is (done, total, label) — "更新第 3 个，共 6 个，名字是酷狗音乐". */
    suspend fun importUrl(url: String, onProgress: Progress? = null): SyncResult =
        importUrlInternal(url, onProgress, describePriority = CallPriority.CATALOG, background = false)

    private suspend fun importUrlInternal(
        url: String,
        onProgress: Progress? = null,
        describePriority: CallPriority = CallPriority.CATALOG,
        background: Boolean = false,
    ): SyncResult = updateMutex.withLock {
        val normalized = normalizeUrl(url)
        val payload = download(normalized, MAX_SCRIPT)
        val raw = payload.text
        if (raw.trimStart().startsWith("{")) {
            require(raw.toByteArray(Charsets.UTF_8).size <= MAX_MANIFEST) { "订阅文件过大（上限 ${MAX_MANIFEST / 1024} KiB）" }
            val manifest = JSONObject(raw)
            val entries = parseManifestEntries(manifest, normalized.toHttpUrl())
            // Keep the explicitly added subscription even if every child is temporarily unavailable.
            mutex.withLock {
                val state = mutable.value
                // desc is optional display metadata, never the subscription's identity.
                val description = (manifest.opt("desc") as? String)?.trim()?.take(1024).orEmpty()
                val descriptions = state.subscriptionDescriptions - normalized +
                    if (description.isNotBlank()) mapOf(normalized to description) else emptyMap()
                withContext(Dispatchers.IO) { write(state.copy(subscriptions = (state.subscriptions + normalized).distinct(), subscriptionDescriptions = descriptions)) }
            }
            return@withLock syncUrls(entries, normalized, onProgress, describePriority = describePriority, background = background)
        }
        storeSource(
            raw,
            normalized,
            normalized,
            describePriority = describePriority,
            downloadedFromUrl = normalized,
        )
    }

    suspend fun updateAllInstalled(background: Boolean = false, onProgress: Progress? = null): SyncResult {
        val snapshot = state.value
        val installed = snapshot.plugins
        if (installed.isEmpty()) return SyncResult("还没有已安装的音源")
        val priority = if (background) CallPriority.BACKGROUND else CallPriority.CATALOG
        val activeSubscriptions = snapshot.subscriptions.toSet()
        val eligible = installed.filter { plugin ->
            !plugin.pinnedVersion && (!background || plugin.enabled) &&
                ((plugin.subscriptionManaged && plugin.origin in activeSubscriptions) || plugin.updateCandidates().isNotEmpty())
        }
        val skippedLocked = installed.count { it.pinnedVersion }
        if (eligible.isEmpty()) {
            val msg = if (skippedLocked > 0) "已跳过 $skippedLocked 个锁定版本音源，暂无可更新项" else "没有可更新的音源"
            return SyncResult(msg)
        }
        var updatedCount = 0
        var failedCount = 0
        val replacements = mutableListOf<PluginReplacement>()
        var overflow = false
        var pendingBytes = 0
        val errors = mutableListOf<String>()
        var progressDone = 0
        val progressTotal = eligible.size

        fun collectResult(result: SyncResult) {
            if (result.failed) {
                failedCount++
                errors += result.message
            } else if (result.replacements.isEmpty()) {
                updatedCount++
            }
            for (replacement in result.replacements) {
                val size = replacement.incoming.source.toByteArray(Charsets.UTF_8).size
                if (pendingBytes + size > MAX_PENDING_SCRIPTS) {
                    failedCount++
                    overflow = true
                    continue
                }
                pendingBytes += size
                replacements += replacement
            }
        }

        val (subManagedEligible, standaloneEligible) = eligible.partition {
            it.subscriptionManaged && it.origin in activeSubscriptions
        }
        for ((subUrl, subPlugins) in subManagedEligible.groupBy { it.origin }) {
            updateMutex.withLock {
                val entries = try {
                    val normalizedSub = normalizeUrl(subUrl)
                    val payload = download(normalizedSub, MAX_MANIFEST)
                    val trimmed = payload.text.trimStart()
                    require(trimmed.startsWith("{")) { "订阅地址未返回有效的 JSON 清单" }
                    val manifest = JSONObject(trimmed)
                    val parsed = parseManifestEntries(manifest, normalizedSub.toHttpUrl())
                    val description = (manifest.opt("desc") as? String)?.trim()?.take(1024).orEmpty()
                    mutex.withLock {
                        val current = mutable.value
                        if (current.error == null && normalizedSub in current.subscriptions) {
                            val nextDescriptions = current.subscriptionDescriptions - normalizedSub +
                                if (description.isNotBlank()) mapOf(normalizedSub to description) else emptyMap()
                            if (nextDescriptions != current.subscriptionDescriptions) {
                                withContext(Dispatchers.IO) { write(current.copy(subscriptionDescriptions = nextDescriptions)) }
                            }
                        }
                    }
                    parsed
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    for (plugin in subPlugins) {
                        progressDone++
                        onProgress?.invoke(progressDone, progressTotal, plugin.displayName)
                        failedCount++
                    }
                    errors += "${subscriptionLabel(subUrl)}：${e.message}"
                    null
                } ?: return@withLock

                val entriesByUrl = entries.associateBy { it.url }
                val manifestSet = entriesByUrl.keys
                val allOwnedUrls = state.value.plugins.filter { it.origin == subUrl }.mapTo(HashSet()) { it.url }
                val unmatchedPlugins = mutableListOf<Plugin>()

                for (plugin in subPlugins) {
                    val current = state.value.plugins.firstOrNull { it.id == plugin.id } ?: continue
                    if (current.pinnedVersion || (background && !current.enabled)) continue
                    val entry = entriesByUrl[current.url]
                    if (entry == null) {
                        unmatchedPlugins += current
                        continue
                    }
                    progressDone++
                    onProgress?.invoke(progressDone, progressTotal, current.displayName)
                    val result = try {
                        val currentSource = current.source.removePrefix("\uFEFF")
                        val candidates = listOfNotNull(
                            entry.url.takeIf { it.isNotBlank() },
                            current.updateUrl.takeIf { it.isNotBlank() && it != entry.url },
                        )
                        val downloaded = downloadWithFallback(
                            candidates = candidates,
                            limit = MAX_SCRIPT,
                            currentSource = currentSource,
                            expectedSha256 = entry.sha256,
                            describePriority = priority,
                            background = background,
                            previous = current,
                        )
                        if (downloaded.source == currentSource) {
                            SyncResult("已是最新版本：${current.displayName}")
                        } else {
                            storeSource(
                                rawSource = downloaded.source,
                                url = entry.url,
                                origin = subUrl,
                                replacingId = current.id,
                                manifestUrls = manifestSet,
                                precomputedMetadata = downloaded.metadata,
                                describePriority = priority,
                                downloadedFromUrl = downloaded.downloadedFromUrl,
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        SyncResult("${current.displayName}：${e.message}", failed = true)
                    }
                    collectResult(result)
                }

                if (unmatchedPlugins.isNotEmpty()) {
                    val migratedIds = HashSet<String>()
                    var lastCandidateError: Exception? = null
                    val candidateEntries = entries.filter { it.url !in allOwnedUrls && it.url !in state.value.removed }
                    for (candEntry in candidateEntries) {
                        if (migratedIds.size >= unmatchedPlugins.size) break
                        val (downloaded, metadata) = try {
                            val dl = downloadWithFallback(
                                candidates = listOf(candEntry.url),
                                limit = MAX_SCRIPT,
                                expectedSha256 = candEntry.sha256,
                                describePriority = priority,
                                background = background,
                            )
                            val meta = dl.metadata
                                ?: describeSource(dl.source, candEntry.url, priority = priority)
                            dl to meta
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            lastCandidateError = e
                            continue
                        }
                        val incomingName = metadata.optString("platform").trim()
                        val matched = unmatchedPlugins.singleOrNull { it.id !in migratedIds && it.name == incomingName }
                            ?: continue
                        migratedIds += matched.id
                        progressDone++
                        onProgress?.invoke(progressDone, progressTotal, matched.displayName)
                        val result = try {
                            storeSource(
                                rawSource = downloaded.source,
                                url = candEntry.url,
                                origin = subUrl,
                                replacingId = matched.id,
                                manifestUrls = manifestSet,
                                precomputedMetadata = metadata,
                                describePriority = priority,
                                downloadedFromUrl = downloaded.downloadedFromUrl,
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            SyncResult("${matched.displayName}：${e.message}", failed = true)
                        }
                        collectResult(result)
                    }
                    for (remaining in unmatchedPlugins) {
                        if (remaining.id in migratedIds) continue
                        progressDone++
                        onProgress?.invoke(progressDone, progressTotal, remaining.displayName)
                        if (remaining.metadata.optString("srcUrl").isNotBlank()) {
                            val result = try {
                                refreshInternalUnlocked(remaining.id, describePriority = priority, background = background)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                SyncResult("${remaining.displayName}：${e.message}", failed = true)
                            }
                            collectResult(result)
                        } else if (lastCandidateError != null) {
                            collectResult(SyncResult("${remaining.displayName}：${lastCandidateError.message}", failed = true))
                        } else {
                            updatedCount++
                        }
                    }
                }
            }
        }

        for (plugin in standaloneEligible) {
            progressDone++
            onProgress?.invoke(progressDone, progressTotal, plugin.displayName)
            val result = try {
                refreshInternal(plugin.id, describePriority = priority, background = background)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SyncResult("${plugin.displayName}：${e.message}", failed = true)
            }
            collectResult(result)
        }
        val summaryCounts = buildList {
            add("成功 $updatedCount")
            if (replacements.isNotEmpty()) add("待确认 ${replacements.size}")
            if (failedCount > 0) add("失败 $failedCount")
        }.joinToString("，")
        val parts = buildList {
            add("已检查 ${eligible.size} 个音源（$summaryCounts）")
            if (skippedLocked > 0) add("已跳过 $skippedLocked 个锁定版本")
            if (errors.isNotEmpty()) add(errors.take(2).joinToString("；"))
            if (overflow) add("待确认文件过多，请分批更新")
        }
        return SyncResult(parts.joinToString(" · "), failed = failedCount > 0 || overflow, replacements = replacements)
    }

    /* Follow the plugin's update channel while retaining install identity and configuration. */
    suspend fun refresh(id: String): SyncResult =
        refreshInternal(id, describePriority = CallPriority.CATALOG, background = false)

    private suspend fun refreshInternal(
        id: String,
        describePriority: CallPriority,
        background: Boolean,
    ): SyncResult = updateMutex.withLock {
        refreshInternalUnlocked(id, describePriority = describePriority, background = background)
    }

    private suspend fun refreshInternalUnlocked(
        id: String,
        describePriority: CallPriority,
        background: Boolean,
    ): SyncResult {
        val plugin = state.value.plugins.firstOrNull { it.id == id } ?: error("音源不存在")
        val candidates = plugin.updateCandidates()
        require(candidates.isNotEmpty()) { "该音源没有更新地址" }
        val currentSource = plugin.source.removePrefix("\uFEFF")
        val downloaded = downloadWithFallback(
            candidates = candidates,
            limit = MAX_SCRIPT,
            currentSource = currentSource,
            describePriority = describePriority,
            background = background,
            previous = plugin,
        )
        return if (downloaded.source == currentSource) SyncResult("已是最新版本：${plugin.displayName}")
        else storeSource(
            downloaded.source,
            plugin.url,
            plugin.origin,
            plugin.id,
            precomputedMetadata = downloaded.metadata,
            describePriority = describePriority,
            downloadedFromUrl = downloaded.downloadedFromUrl,
        )
    }

    private suspend fun downloadWithFallback(
        candidates: List<String>,
        limit: Int,
        currentSource: String? = null,
        expectedSha256: String? = null,
        describePriority: CallPriority = CallPriority.CATALOG,
        background: Boolean = false,
        previous: Plugin? = null,
    ): DownloadedSource {
        require(candidates.isNotEmpty()) { "该音源没有更新地址" }
        var lastError: Exception? = null
        for (candidate in candidates) {
            try {
                val normalizedCandidate = normalizeUrl(candidate)
                if (background && previous?.url.orEmpty().startsWith("https://", ignoreCase = true) &&
                    normalizedCandidate.startsWith("http://", ignoreCase = true)
                ) {
                    error("后台更新不允许从 HTTPS 降级为明文 HTTP")
                }
                val payload = download(normalizedCandidate, limit)
                if (expectedSha256 != null && !payload.sha256.equals(expectedSha256, ignoreCase = true)) {
                    error("插件校验失败（SHA-256 不匹配）")
                }
                val raw = payload.text
                val trimmed = raw.trim()
                require(trimmed.isNotEmpty()) { "插件文件为空" }
                /* Mirrors/proxies occasionally answer HTTP 200 with an HTML challenge/error page
                   or JSON object/array error payload; fast-reject before spinning up WebView. */
                require(!trimmed.startsWith("<")) { "返回的不是有效的插件脚本" }
                if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
                    require(runCatching { JSONObject(trimmed) }.isFailure) { "返回的不是有效的插件脚本" }
                }
                if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                    require(runCatching { JSONArray(trimmed) }.isFailure) { "返回的不是有效的插件脚本" }
                }
                if (currentSource != null && raw == currentSource) {
                    return DownloadedSource(raw, null, normalizedCandidate)
                }
                /* When fallback URLs remain, validate the script via describeSource inside the loop
                   so truncated/corrupted HTTP 200 responses still fall back to the next candidate. */
                val metadata = if (candidates.size > 1) {
                    describeSource(raw, normalizedCandidate, describePriority, previous?.displayName)
                } else null
                return DownloadedSource(raw, metadata, normalizedCandidate)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = clockSkewSslMessageOrNull(e)?.let { IllegalStateException(it, e) } ?: e
            }
        }
        throw lastError ?: IllegalStateException("下载失败")
    }

    internal suspend fun mediaSourceResult(
        plugin: Plugin,
        song: Song,
        quality: String,
        refresh: Boolean = false,
        priority: CallPriority = CallPriority.PLAYBACK,
    ): MediaSourceResolution {
        val cacheRevision = mediaCache.revision(plugin.id)
        if (!refresh) {
            mediaCache.read(plugin, song, quality, mediaCacheClock())?.let { cached ->
                requireSupportedAudioEncryption(cached)
                return MediaSourceResolution(cached, fromCache = true)
            }
        }
        val result = client.call(
            plugin.source,
            plugin.variables,
            "getMediaSource",
            JSONArray().put(song.loadData()).put(quality),
            plugin.id,
            priority = priority,
        ) as? JSONObject
        result?.let(::requireSupportedAudioEncryption)
        // Playback keys are session data, never persistent URL-cache entries.
        val hasPlaybackKey = !(result?.opt("ekey") as? String).isNullOrBlank() || !(result?.opt("cek") as? String).isNullOrBlank()
        try {
            if (result != null && !hasPlaybackKey && result.optString("url").isNotBlank()) {
                when (val ttl = resolveMediaSourceCacheTtl(result)) {
                    MediaCacheTtl.NoStore -> mediaCache.remove(plugin, song, quality)
                    MediaCacheTtl.Permanent -> mediaCache.write(plugin, song, quality, result, cacheRevision, expiresAtMs = -1L)
                    is MediaCacheTtl.Finite -> {
                        val now = mediaCacheClock()
                        val expiresAt = if (ttl.ttlMs >= Long.MAX_VALUE - now) Long.MAX_VALUE else now + ttl.ttlMs
                        mediaCache.write(plugin, song, quality, result, cacheRevision, expiresAtMs = expiresAt)
                    }
                }
            } else if (refresh || hasPlaybackKey) {
                mediaCache.remove(plugin, song, quality)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            /* A cache failure must not prevent a resolved stream playing. */
        }
        return MediaSourceResolution(result, fromCache = false)
    }

    suspend fun mediaSource(
        plugin: Plugin,
        song: Song,
        quality: String,
        refresh: Boolean = false,
        priority: CallPriority = CallPriority.PLAYBACK,
    ): JSONObject? =
        mediaSourceResult(plugin, song, quality, refresh, priority = priority).source

    internal suspend fun evictMediaSourceCache(song: Song, quality: String, failedUrl: String? = null) {
        if (quality.isBlank()) return
        val owner = mutable.value.plugins.firstOrNull { it.id == song.pluginId } ?: return
        runCatching { mediaCache.remove(owner, song, quality, failedUrl) }
            .onFailure { if (it is CancellationException) throw it }
    }

    internal fun evictMediaSourceCacheAsync(song: Song, quality: String, failedUrl: String? = null) {
        if (quality.isBlank()) return
        // Enqueue the eviction before the next resolve. The cache moves file I/O to Dispatchers.IO.
        tierScope.launch(start = CoroutineStart.UNDISPATCHED) {
            evictMediaSourceCache(song, quality, failedUrl)
        }
    }

    /** [selectedQuality] is a key offered for this MV. [preferredQuality] may come from another source. */
    suspend fun resolveVideo(
        song: Song,
        preferredQuality: String? = null,
        selectedQuality: String? = null,
    ): VideoSource? {
        val plugin = state.value.plugins.firstOrNull { it.id == song.pluginId && it.enabled } ?: return null
        if (!song.hasMv || !plugin.capabilities.has("mvSource")) return null
        val declared = pluginVideoQualities(plugin.metadata)
        val wanted = preferredQuality?.trim().orEmpty()
        val targetKey = selectedQuality?.takeIf { it.isNotBlank() } ?: when {
            wanted.isNotBlank() && declared.isNotEmpty() -> {
                val wantedRank = videoQualityRank(wanted)
                declared.firstOrNull { it.key.equals(wanted, ignoreCase = true) }?.key
                    ?: declared.lastOrNull { (if (it.height > 0) it.height else videoQualityRank(it.key)) <= wantedRank }?.key
                    ?: declared.firstOrNull()?.key
                    ?: wanted
            }
            wanted.isNotBlank() -> wanted
            else -> declared.lastOrNull()?.key.orEmpty()
        }
        val item = song.loadData()
        val raw = if (targetKey.isNotBlank()) {
            runCatching {
                client.call(plugin.source, plugin.variables, "getMvSource", JSONArray().put(item).put(targetKey), plugin.id)
            }.onFailure { if (it is CancellationException) throw it }.getOrNull()
                ?: client.call(plugin.source, plugin.variables, "getMvSource", JSONArray().put(item), plugin.id)
        } else {
            client.call(plugin.source, plugin.variables, "getMvSource", JSONArray().put(item), plugin.id)
        }
        return videoSource(raw, declared, targetKey)
    }

    /** A progress label should read like a name: the installed plugin's, or the file name minus its version. */
    private fun progressLabel(url: String): String =
        state.value.plugins.firstOrNull { it.url == url }?.displayName
            ?: url.substringAfterLast('/').ifBlank { url }.removeSuffix(".js").substringBefore(".plugin.v")

    internal fun subscriptionLabel(url: String): String =
        state.value.subscriptionDescriptions[url]?.takeIf { it.isNotBlank() }
            ?: state.value.plugins.firstOrNull { it.origin == url && it.url == url }?.displayName
            ?: url.substringAfter("://").substringBefore('/').ifBlank { url }

    private suspend fun syncUrls(
        entries: List<ManifestEntry>,
        origin: String,
        onProgress: Progress? = null,
        describePriority: CallPriority = CallPriority.CATALOG,
        background: Boolean = false,
    ): SyncResult {
        var ok = 0
        var lockedSkipped = 0
        var disabledSkipped = 0
        val errors = mutableListOf<String>()
        val replacements = mutableListOf<PluginReplacement>()
        var pendingBytes = 0
        val manifestSet = entries.mapTo(HashSet()) { it.url }
        val completed = AtomicInteger(0)
        // Download and apply in small batches of 4 so a large manifest (up to 200 scripts × 1 MiB)
        // never retains every downloaded script string in memory at once.
        for (batch in entries.chunked(4)) {
            val activeBatch = mutableListOf<ManifestEntry>()
            for (entry in batch) {
                val existing = state.value.plugins.firstOrNull { it.url == entry.url || it.updateUrl == entry.url }
                when {
                    existing?.pinnedVersion == true -> {
                        lockedSkipped++
                        onProgress?.invoke(completed.incrementAndGet(), entries.size, progressLabel(entry.url))
                    }
                    background && existing != null && !existing.enabled -> {
                        disabledSkipped++
                        onProgress?.invoke(completed.incrementAndGet(), entries.size, progressLabel(entry.url))
                    }
                    else -> activeBatch += entry
                }
            }
            if (activeBatch.isEmpty()) continue
            val downloaded = coroutineScope {
                activeBatch.map { entry ->
                    async {
                        val url = entry.url
                        val existing = state.value.plugins.firstOrNull { it.url == url || it.updateUrl == url }
                        val currentSource = existing?.source?.removePrefix("\uFEFF")
                        val candidates = listOfNotNull(
                            url.takeIf { it.isNotBlank() },
                            existing?.updateUrl?.takeIf { it.isNotBlank() && it != url },
                        )
                        val fetched = try {
                            Result.success(
                                downloadWithFallback(
                                    candidates = candidates,
                                    limit = MAX_SCRIPT,
                                    currentSource = currentSource,
                                    expectedSha256 = entry.sha256,
                                    describePriority = describePriority,
                                    background = background,
                                    previous = existing,
                                ),
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Result.failure(e)
                        }
                        onProgress?.invoke(completed.incrementAndGet(), entries.size, progressLabel(url))
                        entry to fetched
                    }
                }.awaitAll()
            }
            for ((entry, fetched) in downloaded) {
                val url = entry.url
                try {
                    val downloadedSource = fetched.getOrThrow()
                    val rawSource = downloadedSource.source
                    val metadata = downloadedSource.metadata
                    val current = state.value.plugins.firstOrNull { it.url == url || it.updateUrl == url }
                    if (current?.pinnedVersion == true) {
                        lockedSkipped++
                        continue
                    }
                    if (background && current != null && !current.enabled) {
                        disabledSkipped++
                        continue
                    }
                    // Skip expensive WebView describe() + disk write when the script is byte-for-byte unchanged.
                    if (current != null && current.url == url && rawSource == current.source.removePrefix("\uFEFF")) {
                        ok++
                        continue
                    }
                    val result = storeSource(
                        rawSource = rawSource,
                        url = url,
                        origin = origin,
                        manifestUrls = manifestSet,
                        precomputedMetadata = metadata,
                        describePriority = describePriority,
                        downloadedFromUrl = downloadedSource.downloadedFromUrl,
                        respectBatchSkips = true,
                        background = background,
                    )
                    when {
                        result.skippedLocked > 0 -> lockedSkipped += result.skippedLocked
                        result.skippedDisabled > 0 -> disabledSkipped += result.skippedDisabled
                        result.replacements.isEmpty() -> ok++
                        else -> for (replacement in result.replacements) {
                            val size = replacement.incoming.source.toByteArray(Charsets.UTF_8).size
                            if (pendingBytes + size > MAX_PENDING_SCRIPTS) errors += "待确认文件过多，请分批导入"
                            else { pendingBytes += size; replacements += replacement }
                        }
                    }
                }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { errors.add("${url.substringAfterLast('/').take(40)}：${e.message}") }
            }
        }
        val skippedNotes = buildList {
            if (lockedSkipped > 0) add("已跳过 $lockedSkipped 个锁定版本")
            if (disabledSkipped > 0) add("已跳过 $disabledSkipped 个停用音源")
        }
        val message = "更新成功 $ok/${entries.size}" +
            (if (skippedNotes.isEmpty()) "" else "（${skippedNotes.joinToString("，")}）") +
            (if (replacements.isEmpty()) "" else "；${replacements.size} 个同名/变更插件待确认") +
            (if (errors.isEmpty()) "" else "；失败：${errors.joinToString("、")}")
        return SyncResult(
            message = message,
            failed = errors.isNotEmpty(),
            replacements = replacements,
            skippedLocked = lockedSkipped,
            skippedDisabled = disabledSkipped,
            updatedCount = ok,
            totalCount = entries.size,
            errorMessages = errors.toList(),
            subscriptionUrl = origin.ifBlank { null },
        )
    }

    suspend fun setVariables(id: String, variables: JSONObject) = mutex.withLock {
        val state = mutable.value
        val target = state.plugins.firstOrNull { it.id == id } ?: return@withLock
        withContext(Dispatchers.IO) {
            write(state.copy(plugins = state.plugins.map { if (it.id == id) it.copy(variables = variables) else it }))
            runCatching { mediaCache.clearFor(id) }
                .onFailure { if (it is CancellationException) throw it }
        }
        client.invalidatePlugin(id)
        clearAccountFeeds(id)
        // Login, logout and reset all change what the plugin may declare; refresh both directions.
        scheduleTierRefresh(target.copy(variables = variables))
    }
    suspend fun setEnabled(id: String, enabled: Boolean) = setEnabled(listOf(id), enabled)
    /* 整组开关写一次文件：逐个 setEnabled 会把 plugins.json 连写二十遍。 */
    suspend fun setEnabled(ids: Collection<String>, enabled: Boolean) = mutex.withLock {
        val state = mutable.value
        val target = ids.toSet()
        withContext(Dispatchers.IO) { write(state.copy(plugins = state.plugins.map { if (it.id in target) it.copy(enabled = enabled) else it })) }
        if (!enabled) target.forEach(::clearAccountFeeds)
    }

    suspend fun setPinnedVersion(id: String, pinned: Boolean) = mutex.withLock {
        val state = mutable.value
        if (state.plugins.none { it.id == id }) return@withLock
        withContext(Dispatchers.IO) {
            write(state.copy(plugins = state.plugins.map { if (it.id == id) it.copy(pinnedVersion = pinned) else it }))
        }
    }

    /** Reset this plugin's saved parameters, cookies and resolved URLs, reporting each failed step. */
    suspend fun resetConfiguration(id: String): List<String> {
        val plugin = state.value.plugins.firstOrNull { it.id == id } ?: return listOf("音源不存在")
        clearAccountFeeds(id)
        val failures = mutableListOf<String>()
        /* Clear saved variables BEFORE resetting cookies/sandboxes so concurrent searches cannot
           read the old credentials and spin up a fresh worker with them during the reset window. */
        runCatching { setVariables(id, JSONObject()) }
            .onFailure {
                if (it is CancellationException) throw it
                failures += "配置未清除：${it.message ?: "未知错误"}"
            }
        client.invalidatePlugin(id)
        /* Cookies live in the plugin process, a different store from plugins.json,
           and fail differently. */
        runCatching { client.call("", JSONObject(), "clearCookies", pluginId = plugin.id) }
            .onFailure {
                if (it is CancellationException) throw it
                failures += "登录信息未清除：${it.message ?: "未知错误"}"
            }
        runCatching { mediaCache.clearFor(id) }
            .onFailure {
                if (it is CancellationException) throw it
                failures += "播放地址缓存未清除：${it.message ?: "未知错误"}"
            }
        clearAccountFeeds(id)
        return failures
    }
    private suspend fun cleanupRemovedPlugins(ids: List<String>) {
        for (pluginId in ids) {
            if (pluginId.isBlank()) continue
            client.invalidatePlugin(pluginId)
            clearAccountFeeds(pluginId)
            runCatching { clearAccountInfo(pluginId, context) }
                .onFailure { if (it is CancellationException) throw it }
            runCatching { client.call("", JSONObject(), "clearCookies", pluginId = pluginId) }
                .onFailure { if (it is CancellationException) throw it }
            withContext(Dispatchers.IO) {
                runCatching { mediaCache.clearFor(pluginId) }
                    .onFailure { if (it is CancellationException) throw it }
            }
        }
    }

    suspend fun reorder(orderedIds: List<String>) = mutex.withLock {
        val current = mutable.value
        val reordered = reorderPlugins(current.plugins, orderedIds)
        if (reordered.map { it.id } == current.plugins.map { it.id }) return@withLock
        withContext(Dispatchers.IO) { write(current.copy(plugins = reordered)) }
    }

    suspend fun remove(id: String) {
        remove(listOf(id))
    }

    suspend fun remove(ids: Collection<String>): Int = mutex.withLock {
        val target = ids.filter { it.isNotBlank() }.toSet()
        if (target.isEmpty()) return@withLock 0
        val state = mutable.value
        val gone = state.plugins.filter { it.id in target }
        if (gone.isEmpty()) return@withLock 0
        /* Keep the address → id mapping. The library entries stay, and importing the same
           address again gives the source its old id back. */
        val removed = state.removed + gone.filter { it.url.isNotBlank() }.associate { it.url to it.id }
        val goneIds = gone.map { it.id }
        val goneIdSet = goneIds.toSet()
        withContext(Dispatchers.IO) {
            write(state.copy(plugins = state.plugins.filterNot { it.id in goneIdSet }, removed = removed))
        }
        cleanupRemovedPlugins(goneIds)
        gone.size
    }
    suspend fun removeSubscription(url: String, removeOwnedPlugins: Boolean = false) = updateMutex.withLock {
        mutex.withLock {
            val state = mutable.value
            val matched = state.plugins.filter { it.origin == url || (it.origin.isBlank() && it.url == url) }
            val nextPlugins = if (removeOwnedPlugins) {
                state.plugins.filterNot { it.origin == url || (it.origin.isBlank() && it.url == url) }
            } else {
                state.plugins.map { if (it.origin == url) it.copy(origin = "") else it }
            }
            val removed = if (removeOwnedPlugins) {
                state.removed + matched.filter { it.url.isNotBlank() }.associate { it.url to it.id }
            } else {
                state.removed
            }
            withContext(Dispatchers.IO) {
                write(state.copy(
                    subscriptions = state.subscriptions.filterNot { it == url },
                    subscriptionDescriptions = state.subscriptionDescriptions - url,
                    plugins = nextPlugins,
                    removed = removed,
                ))
            }
            if (removeOwnedPlugins) cleanupRemovedPlugins(matched.map { it.id })
        }
    }

    private suspend fun download(url: String, limit: Int): DownloadedPayload = withContext(Dispatchers.IO) {
        try {
            val activeHttp = httpOverride ?: http
            val call = activeHttp.newCall(Request.Builder().url(url).header("User-Agent", "PrismTV/1.0").build())
            if (downloadCallTimeoutMs != 60_000L) {
                call.timeout().timeout(downloadCallTimeoutMs, TimeUnit.MILLISECONDS)
            }
            call.execute().use { response ->
                check(response.isSuccessful) { "HTTP ${response.code}" }
                validateRemotePluginResponse(response.request.url.encodedPath, response.header("Content-Type"))
                val body = response.body ?: error("空响应")
                require(body.contentLength() <= limit) { "文件过大（上限 ${limit / 1024} KiB）" }
                val bytes = body.byteStream().use { input ->
                    val output = java.io.ByteArrayOutputStream(); val buffer = ByteArray(8192)
                    while (true) { val n = input.read(buffer); if (n < 0) break; require(output.size() + n <= limit) { "文件过大（上限 ${limit / 1024} KiB）" }; output.write(buffer, 0, n) }
                    output.toByteArray()
                }
                val text = bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
                require(!tv.prism.remote.looksLikeBinaryText(text)) { "返回内容为二进制文件，仅支持 .js 插件脚本或 .json 订阅清单" }
                val head = text.trimStart().take(64).lowercase(Locale.ROOT)
                require(!head.startsWith("<!doctype html") && !head.startsWith("<html")) { "返回的是网页 HTML，不是有效的 .js 插件或 .json 订阅" }
                DownloadedPayload(
                    text = text,
                    sha256 = PluginSources.digest(bytes),
                    finalUrl = response.request.url.toString(),
                )
            }
        } catch (e: java.io.InterruptedIOException) {
            if (e is java.net.SocketTimeoutException || e.message?.contains("timeout", ignoreCase = true) == true) {
                throw java.io.IOException("下载超时，请检查电视网络或更换音源地址", e)
            }
            throw e
        }
    }
    private fun normalizeUrl(url: String): String {
        val parsed = url.trim().toHttpUrl()
        require(parsed.scheme == "http" || parsed.scheme == "https") { "只支持 HTTP(S)" }
        validateRemotePluginPath(parsed.encodedPath)
        return parsed.toString()
    }
    companion object {
        /* Third-party MusicFree-format sources run 390–620 KiB each (padao's six-pack
           tops out at ~600 KiB), so the script cap is 1 MiB. */
        const val MAX_SCRIPT = 1024 * 1024
        const val MAX_MANIFEST = 384 * 1024
        const val MAX_PENDING_SCRIPTS = 8 * 1024 * 1024
        internal val BLOCKED_PLUGIN_EXTENSIONS = setOf(
            ".png", ".jpg", ".jpeg", ".gif", ".webp", ".heic", ".bmp", ".ico", ".svg",
            ".mp4", ".mkv", ".mov", ".avi", ".webm", ".mp3", ".flac", ".wav", ".aac", ".ogg",
            ".pdf", ".zip", ".rar", ".7z", ".tar", ".gz", ".apk", ".exe", ".dmg", ".doc", ".docx",
        )

        internal fun validateRemotePluginPath(encodedPath: String) {
            val lower = encodedPath.substringAfterLast('/').lowercase(Locale.ROOT)
            val blocked = BLOCKED_PLUGIN_EXTENSIONS.firstOrNull { lower.endsWith(it) }
            require(blocked == null) { "仅支持 .js 插件脚本或 .json 订阅地址（不支持 $blocked 文件）" }
        }

        internal fun validateRemotePluginResponse(encodedPath: String, contentType: String?) {
            validateRemotePluginPath(encodedPath)
            val mime = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (mime.isEmpty()) return
            val blocked = mime.startsWith("image/") ||
                mime.startsWith("video/") ||
                mime.startsWith("audio/") ||
                mime.startsWith("font/") ||
                mime == "text/html" ||
                mime == "application/xhtml+xml" ||
                mime == "application/pdf" ||
                mime == "application/zip" ||
                mime == "application/gzip" ||
                mime == "application/x-rar-compressed" ||
                mime == "application/vnd.android.package-archive"
            require(!blocked) { "目标地址返回了非脚本类型（$mime），仅支持 .js 插件或 .json 订阅" }
        }

        internal const val CURRENT_METADATA_SCHEMA = 2
        private val SHA256_HEX_PATTERN = Regex("[0-9a-f]{64}")
        /* Background only: covers queue wait plus loading a ~600 KiB script on an old TV WebView. */
        private const val TIER_REFRESH_BUDGET_MS = 15_000L
        private val TIER_METADATA_KEYS = listOf("supportedQualities", "supportedVideoQualities")
        private val SCHEMA_METADATA_KEYS = listOf(
            "metadataSchema",
            "capabilities",
            "supportedSearchType",
            "recommendTags",
            "recommendSheets",
            "sheetInfo",
            "albumInfo",
            "artistWorks",
            "topLists",
            "topDetail",
            "search",
            "media",
            "lyric",
            "importSheet",
            "importItem",
            "mvSource",
            "hints",
            "hotSearch",
            "accountInfo",
            "userPlaylists",
            "dailyRecommend",
            "personalRadar",
            "loginQr",
            "loginMethods",
            "renewLogin",
        )
    }
}

object AppPlugins {
    const val PREFS = "plugins"
    const val AUTO_UPDATE_PREF = "auto_update_subscriptions"
    private const val AUTO_UPDATE_WORK_STATE_PREF = "auto_update_work_state"
    private const val WORK_STATE_CLEAN = -1
    private const val WORK_STATE_LEGACY_UNKNOWN = 0
    private const val WORK_STATE_SCHEDULED = 1
    internal const val WORK_NAME = "plugin-subscriptions"
    internal const val AUTO_UPDATE_INTERVAL_HOURS = 24L
    internal const val AUTO_UPDATE_INITIAL_DELAY_MINUTES = 15L
    internal const val COLD_START_GUARD_MS = 90_000L

    @Volatile private var instance: Plugins? = null
    fun get(context: Context): Plugins = instance ?: synchronized(this) {
        instance ?: Plugins(context.applicationContext, PluginClient(context.applicationContext)).also { instance = it }
    }

    fun isAutoUpdateEnabled(context: Context): Boolean =
        (context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all[AUTO_UPDATE_PREF] as? Boolean) ?: false

    fun setAutoUpdateEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(AUTO_UPDATE_PREF, enabled).apply()
        schedule(context)
    }

    internal fun shouldDeferBackgroundSync(
        nowElapsedMs: Long = android.os.SystemClock.elapsedRealtime(),
        processStartedAtMs: Long = tv.prism.PrismApplication.processStartedAtMs,
    ): Boolean = processStartedAtMs > 0L && (nowElapsedMs - processStartedAtMs) in 0L until COLD_START_GUARD_MS

    fun schedule(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val enabled = (prefs.all[AUTO_UPDATE_PREF] as? Boolean) ?: false
        if (!enabled) {
            val workState = (prefs.all[AUTO_UPDATE_WORK_STATE_PREF] as? Number)?.toInt() ?: WORK_STATE_LEGACY_UNKNOWN
            if (workState == WORK_STATE_CLEAN) return
            val hasLegacyDb = workState == WORK_STATE_LEGACY_UNKNOWN &&
                context.getDatabasePath("androidx.work.workdb").exists()
            if (workState == WORK_STATE_SCHEDULED || hasLegacyDb) {
                runCatching { WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME) }
            }
            prefs.edit().putInt(AUTO_UPDATE_WORK_STATE_PREF, WORK_STATE_CLEAN).apply()
            return
        }
        val manager = WorkManager.getInstance(context)
        val request = PeriodicWorkRequestBuilder<SubscriptionWorker>(AUTO_UPDATE_INTERVAL_HOURS, TimeUnit.HOURS)
            .setInitialDelay(AUTO_UPDATE_INITIAL_DELAY_MINUTES, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        manager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        prefs.edit().putInt(AUTO_UPDATE_WORK_STATE_PREF, WORK_STATE_SCHEDULED).apply()
    }
}
class SubscriptionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (!AppPlugins.isAutoUpdateEnabled(applicationContext)) return Result.success()
        if (AppPlugins.shouldDeferBackgroundSync()) return Result.success()
        return try {
            // Never return Result.retry() on broken third-party links; wait for the next scheduled cycle.
            AppPlugins.get(applicationContext).updateAllInstalled(background = true)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.success()
        }
    }
}

internal fun reorderPlugins(current: List<Plugin>, orderedIds: List<String>): List<Plugin> {
    if (current.size <= 1 || orderedIds.isEmpty()) return current
    val byId = current.associateBy { it.id }
    val seen = LinkedHashSet<String>(current.size)
    return buildList(current.size) {
        orderedIds.forEach { id ->
            val plugin = byId[id]
            if (plugin != null && seen.add(id)) add(plugin)
        }
        current.forEach { plugin ->
            if (seen.add(plugin.id)) add(plugin)
        }
    }
}

internal data class PluginPage(val number: Int, val response: JSONObject)

/** Skip empty pages within one call budget, retaining the actual page and detail metadata.
 *  At the five-page limit, isEnd remains false so the user can continue explicitly. */
internal suspend fun loadPluginPage(
    firstPage: Int,
    itemsKey: String,
    firstResponse: JSONObject? = null,
    timeoutMs: Long = 35_000,
    request: suspend (Int) -> JSONObject,
): PluginPage = withTimeoutOrNull(timeoutMs) {
    val merged = JSONObject()
    var page = firstPage
    repeat(5) { attempt ->
        val response = if (attempt == 0 && firstResponse != null) firstResponse else request(page)
        response.keys().forEach { key -> if (!response.isNull(key)) merged.put(key, response.get(key)) }
        val items = response.optJSONArray(itemsKey) ?: JSONArray()
        val isEnd = response.optBoolean("isEnd", true)
        merged.put(itemsKey, items).put("isEnd", isEnd)
        if (items.length() > 0 || isEnd || attempt == 4) return@withTimeoutOrNull PluginPage(page, merged)
        page++
    }
    error("无法读取插件分页")
} ?: error("插件分页加载超时")

/** Immutable execution copies shared by the app and its private plugin process. */
internal object PluginSources {
    private val ioMutex = Mutex()
    private val stateLock = Any()
    private val hashes = WeakHashMap<String, String>()
    private val verifiedFiles = mutableMapOf<String, Long>()
    private val active = mutableMapOf<String, Int>()
    private val hashPattern = Regex("[0-9a-f]{64}")
    private val hexChars = "0123456789abcdef".toCharArray()
    private const val MAX_BYTES = 16L * 1024 * 1024
    private const val MAX_FILES = 64
    private const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
    private const val TOUCH_INTERVAL_MS = 60L * 60 * 1000

    private fun directory(context: Context) = File(context.filesDir, "plugin-sources")

    internal fun digest(bytes: ByteArray): String {
        val raw = MessageDigest.getInstance("SHA-256").digest(bytes)
        val out = CharArray(raw.size * 2)
        for (i in raw.indices) {
            val v = raw[i].toInt() and 0xff
            out[i * 2] = hexChars[v ushr 4]
            out[i * 2 + 1] = hexChars[v and 0x0f]
        }
        return String(out)
    }

    internal fun digestString(value: String): String = synchronized(stateLock) {
        hashes[value] ?: digest(value.toByteArray(Charsets.UTF_8)).also { hashes[value] = it }
    }

    suspend fun acquire(context: Context, source: String): String {
        val directory = directory(context)
        val dirPath = directory.path
        val now = System.currentTimeMillis()
        synchronized(stateLock) {
            val known = hashes[source]
            if (known != null) {
                val verifiedAt = verifiedFiles["$dirPath/$known"]
                if (verifiedAt != null && now - verifiedAt < TOUCH_INTERVAL_MS) {
                    active[known] = (active[known] ?: 0) + 1
                    return known
                }
            }
        }
        return withContext(Dispatchers.IO) {
            val known = synchronized(stateLock) { hashes[source] }
            val bytes = if (known == null) source.toByteArray(Charsets.UTF_8).also {
                require(it.size <= Plugins.MAX_SCRIPT) { "插件文件过大" }
            } else null
            val hash = known ?: digest(checkNotNull(bytes))
            ioMutex.withLock {
                check(directory.isDirectory || directory.mkdirs()) { "无法保存插件源码" }
                val file = File(directory, "$hash.js")
                var created = false
                if (!file.isFile) {
                    val data = bytes ?: source.toByteArray(Charsets.UTF_8)
                    require(data.size <= Plugins.MAX_SCRIPT) { "插件文件过大" }
                    val atomic = AtomicFile(file)
                    val output = atomic.startWrite()
                    try { output.write(data); atomic.finishWrite(output) }
                    catch (e: Exception) { atomic.failWrite(output); throw e }
                    created = true
                }
                val touchedAt = System.currentTimeMillis()
                if (touchedAt - file.lastModified() > TOUCH_INTERVAL_MS) file.setLastModified(touchedAt)
                synchronized(stateLock) {
                    hashes[source] = hash
                    verifiedFiles["$dirPath/$hash"] = touchedAt
                    active[hash] = (active[hash] ?: 0) + 1
                }
                if (created) runCatching { prune(directory, touchedAt) }
                hash
            }
        }
    }

    fun release(hash: String) {
        synchronized(stateLock) {
            val count = active[hash] ?: return
            if (count <= 1) active.remove(hash) else active[hash] = count - 1
        }
    }

    // Called on the service's IO executor. A hash is never interpreted as an arbitrary path.
    fun read(context: Context, hash: String): String {
        require(hashPattern.matches(hash)) { "插件源码标识无效" }
        val directory = directory(context).canonicalFile
        val file = File(directory, "$hash.js")
        require(file.canonicalFile == file.absoluteFile) { "插件源码路径无效" }
        val bytes = ByteArrayOutputStream()
        AtomicFile(file).openRead().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(bytes.size() + count <= Plugins.MAX_SCRIPT) { "插件文件过大" }
                bytes.write(buffer, 0, count)
            }
        }
        val data = bytes.toByteArray()
        require(digest(data) == hash) { "插件源码校验失败" }
        return data.toString(Charsets.UTF_8)
    }

    private fun prune(directory: File, now: Long) {
        val dirPath = directory.path
        val files = directory.listFiles().orEmpty().filter {
            it.extension == "js" && hashPattern.matches(it.nameWithoutExtension)
        }.sortedBy { it.lastModified() }
        var bytes = files.sumOf { it.length() }
        var count = files.size
        for (file in files) {
            val hash = file.nameWithoutExtension
            if (count <= MAX_FILES && bytes <= MAX_BYTES && now - file.lastModified() <= MAX_AGE_MS) continue
            val canDelete = synchronized(stateLock) {
                if (hash in active) false else {
                    verifiedFiles.remove("$dirPath/$hash")
                    hashes.entries.removeAll { it.value == hash }
                    true
                }
            }
            if (!canDelete) continue
            val size = file.length()
            AtomicFile(file).delete()
            if (!file.exists()) {
                count--; bytes -= size
            }
        }
    }
}

internal fun Plugin.requestRevision() = "$id|${source.hashCode()}|$metadata|$variables"

/** Cookies belong to a plugin, not to every script, and are encrypted at rest. */
class PluginCookies(context: Context, private val pluginId: String) : CookieJar {
    private val prefs = context.getSharedPreferences("plugin_cookies", Context.MODE_PRIVATE)
    private var cookies: MutableList<Cookie>? = null
    private var retired = false
    @Volatile private var corruptedReset = false

    fun consumeCorruptionWarning(): Boolean {
        if (!corruptedReset) return false
        synchronized(this) {
            if (!corruptedReset) return false
            corruptedReset = false
            return true
        }
    }

    @Synchronized override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (retired) return emptyList()
        val now = System.currentTimeMillis()
        return load().filter { it.expiresAt > now && it.matches(url) }
    }

    @Synchronized override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (retired || cookies.isEmpty()) return
        val all = load()
        for (cookie in cookies) {
            all.removeAll { it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path }
            if (cookie.expiresAt > System.currentTimeMillis()) all.add(cookie)
        }
        persist(all)
    }

    @Synchronized fun clear() {
        check(prefs.edit().remove(pluginId).commit()) { "无法清除登录状态" }
        cookies = mutableListOf()
    }

    /** Responses from requests started before a reset must not restore the old cookies. */
    @Synchronized fun retire() {
        clear()
        retired = true
    }

    private fun load(): MutableList<Cookie> {
        cookies?.let { return it }
        val encrypted = prefs.getString(pluginId, null)
        val list = if (encrypted == null) mutableListOf() else try {
            val bytes = Base64.decode(encrypted, Base64.NO_WRAP)
            require(bytes.size > 12) { "登录状态损坏" }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            val data = JSONArray(String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8))
            (0 until data.length()).mapNotNull { index ->
                val item = data.getJSONObject(index)
                val builder = Cookie.Builder().name(item.getString("name")).value(item.getString("value"))
                    .path(item.getString("path")).expiresAt(item.getLong("expires"))
                if (item.getBoolean("hostOnly")) builder.hostOnlyDomain(item.getString("domain"))
                else builder.domain(item.getString("domain"))
                if (item.getBoolean("secure")) builder.secure()
                if (item.getBoolean("httpOnly")) builder.httpOnly()
                builder.build().takeIf { it.expiresAt > System.currentTimeMillis() }
            }.toMutableList()
        } catch (e: Exception) {
            when (e) {
                is java.security.GeneralSecurityException,
                is java.security.ProviderException,
                is org.json.JSONException,
                is IllegalArgumentException -> {
                    android.util.Log.w("PrismCookies", "Clearing corrupted cookies for plugin=$pluginId", e)
                    runCatching { prefs.edit().remove(pluginId).commit() }
                    corruptedReset = true
                    mutableListOf()
                }
                else -> throw e
            }
        }
        return list.also { cookies = it }
    }

    private fun persist(all: List<Cookie>) {
        val data = JSONArray()
        all.forEach { cookie ->
            data.put(JSONObject().put("name", cookie.name).put("value", cookie.value)
                .put("domain", cookie.domain).put("path", cookie.path).put("expires", cookie.expiresAt)
                .put("hostOnly", cookie.hostOnly).put("secure", cookie.secure).put("httpOnly", cookie.httpOnly))
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = Base64.encodeToString(cipher.iv + cipher.doFinal(data.toString().toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        check(prefs.edit().putString(pluginId, encrypted).commit()) { "无法保存登录状态" }
    }

    private fun key(): SecretKey = synchronized(KEY_LOCK) {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return@synchronized it }
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    companion object {
        private const val KEY_ALIAS = "prism.plugin.cookies.v1"
        private val KEY_LOCK = Any()
    }
}
