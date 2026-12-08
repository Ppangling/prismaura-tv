package tv.prism.sources

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.WeakHashMap

/**
 * Prism plugin account status & profile snapshot (Prism extension, optional `getAccountInfo()`).
 *
 * CRITICAL CONSTRAINT — DISPLAY-ONLY:
 * Account status, profile, user level, and membership entitlements are strictly for informational
 * display in Provider settings/rows and Phone Remote. NEVER use any field in this file to gate
 * playback, quality selection, search, or plugin invocation.
 */
enum class AccountStatus(val wireValue: String, val label: String, val shortLabel: String) {
    AUTHENTICATED("authenticated", "已验证登录", "已登录"),
    UNAUTHENTICATED("unauthenticated", "未登录", "未登录"),
    EXPIRED("expired", "登录已失效", "已失效"),
    UNKNOWN("unknown", "暂时无法确认", "待确认");

    companion object {
        fun parse(raw: String?, loggedInFallback: Boolean? = null): AccountStatus {
            val normalized = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return when (normalized) {
                "authenticated", "logged_in", "logged-in", "loggedin", "login", "valid", "ok", "active" -> AUTHENTICATED
                "unauthenticated", "logged_out", "logged-out", "loggedout", "logout", "guest", "anonymous", "none" -> UNAUTHENTICATED
                "expired", "invalid", "revoked", "token_expired", "cookie_expired" -> EXPIRED
                "unknown", "error", "failed" -> UNKNOWN
                "" -> when (loggedInFallback) {
                    true -> AUTHENTICATED
                    false -> UNAUTHENTICATED
                    null -> UNKNOWN
                }
                else -> UNKNOWN
            }
        }
    }
}

/** Status of a single membership / entitlement entry (separate from user level). */
enum class AccountEntitlementStatus(val wireValue: String, val label: String) {
    ACTIVE("active", "生效中"),
    EXPIRED("expired", "已过期"),
    INACTIVE("inactive", "未开通"),
    UNKNOWN("unknown", "状态未知");

    companion object {
        fun parse(raw: String?, activeFallback: Boolean? = null): AccountEntitlementStatus {
            val normalized = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return when (normalized) {
                "active", "valid", "ok", "enabled" -> ACTIVE
                "expired" -> EXPIRED
                "inactive", "none", "disabled" -> INACTIVE
                "unknown" -> UNKNOWN
                "" -> when (activeFallback) {
                    true -> ACTIVE
                    false -> INACTIVE
                    null -> UNKNOWN
                }
                else -> UNKNOWN
            }
        }
    }
}

/** A single membership/entitlement item, structurally and visually separate from user level. */
data class AccountEntitlement(
    val name: String,
    val status: AccountEntitlementStatus = AccountEntitlementStatus.UNKNOWN,
    val expiresAtMs: Long? = null,
    val expiresAtText: String = "",
) {
    fun expiryDisplay(): String {
        if (expiresAtText.isNotBlank()) return expiresAtText
        val ms = expiresAtMs ?: return ""
        return if (ms > 0L) formatAccountDate(ms) else ""
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("name", name)
        put("status", status.wireValue)
        put("statusLabel", status.label)
        if (expiresAtMs != null && expiresAtMs > 0L) put("expiresAtMs", expiresAtMs)
        val display = expiryDisplay()
        if (display.isNotBlank()) put("expiresAt", display)
    }
}

/** Optional user profile fields returned by `getAccountInfo()`. */
data class AccountProfile(
    val nickname: String = "",
    val id: String = "",
    val avatar: String = "",
) {
    val isEmpty: Boolean get() = nickname.isBlank() && id.isBlank() && avatar.isBlank()

    fun toJson(): JSONObject = JSONObject().apply {
        if (nickname.isNotBlank()) put("nickname", nickname)
        if (id.isNotBlank()) put("id", id)
        if (avatar.isNotBlank()) put("avatar", avatar)
    }
}

/**
 * Display-only account snapshot with host-recorded [checkedAt] timestamp.
 *
 * NEVER use this snapshot to restrict playback, quality tiers, or plugin calls.
 */
data class PluginAccountInfo(
    val status: AccountStatus,
    val message: String = "",
    val profile: AccountProfile = AccountProfile(),
    val entitlements: List<AccountEntitlement> = emptyList(),
    /** Optional user level label (e.g. "Lv.9", "音乐人"), kept separate from [entitlements]. */
    val level: String = "",
    /** Epoch ms recorded by host when this check finished; never trusted from plugin response. */
    val checkedAt: Long,
    /** Fingerprint of plugin source & saved variables when checked, used only for UI staleness hints. */
    val credentialsFingerprint: String = "",
) {
    /** Compact pill text for Provider list rows. */
    fun compactSummary(): String = when (status) {
        AccountStatus.AUTHENTICATED -> profile.nickname.takeIf { it.isNotBlank() } ?: status.shortLabel
        AccountStatus.EXPIRED -> status.label
        AccountStatus.UNAUTHENTICATED -> status.shortLabel
        AccountStatus.UNKNOWN -> status.shortLabel
    }

    fun toJson(nowMs: Long = System.currentTimeMillis()): JSONObject = JSONObject().apply {
        put("status", status.wireValue)
        put("statusLabel", status.label)
        put("shortLabel", compactSummary())
        if (message.isNotBlank()) put("message", message)
        if (!profile.isEmpty) put("profile", profile.toJson())
        if (entitlements.isNotEmpty()) {
            put("entitlements", JSONArray().apply { entitlements.forEach { put(it.toJson()) } })
        }
        if (level.isNotBlank()) put("level", level)
        put("checkedAt", checkedAt)
        put("checkedAtLabel", formatCheckedAt(checkedAt, nowMs))
        if (credentialsFingerprint.isNotBlank()) put("credentialsFingerprint", credentialsFingerprint)
    }
}

private fun JSONObject.optCleanString(vararg keys: String, maxLength: Int = 160): String {
    for (key in keys) {
        if (!has(key) || isNull(key)) continue
        val raw = opt(key)
        val text = when (raw) {
            is String -> raw.trim()
            is Number -> {
                val asDouble = raw.toDouble()
                if (!asDouble.isFinite()) ""
                else if (raw is Int || raw is Long || asDouble == asDouble.toLong().toDouble()) raw.toLong().toString()
                else raw.toString()
            }
            else -> ""
        }
        if (text.isNotBlank()) return text.take(maxLength)
    }
    return ""
}

private fun JSONObject.optBooleanOrNull(vararg keys: String): Boolean? {
    for (key in keys) {
        if (!has(key) || isNull(key)) continue
        val raw = opt(key)
        if (raw is Boolean) return raw
    }
    return null
}

private fun parseEpochMs(raw: Any?): Pair<Long?, String> {
    if (raw == null || raw === JSONObject.NULL) return null to ""
    when (raw) {
        is Number -> {
            val d = raw.toDouble()
            if (!d.isFinite() || d <= 0.0) return null to ""
            val v = d.toLong()
            val ms = if (v < 10_000_000_000L) v * 1000L else v
            return ms to ""
        }
        is String -> {
            val trimmed = raw.trim().take(48)
            if (trimmed.isBlank()) return null to ""
            if (trimmed.all { it.isDigit() } && trimmed.length in 9..13) {
                val v = trimmed.toLongOrNull()
                if (v != null && v > 0L) {
                    val ms = if (v < 10_000_000_000L) v * 1000L else v
                    return ms to ""
                }
            }
            return null to trimmed
        }
        else -> return null to ""
    }
}

private fun parseLevel(raw: Any?): String {
    if (raw == null || raw === JSONObject.NULL) return ""
    return when (raw) {
        is String -> raw.trim().take(32)
        is Number -> {
            val d = raw.toDouble()
            if (!d.isFinite()) ""
            else if (raw is Int || raw is Long || d == d.toLong().toDouble()) "Lv.${raw.toLong()}"
            else "Lv.$raw"
        }
        is JSONObject -> raw.optCleanString("label", "name", "title", maxLength = 32)
        else -> ""
    }
}

private fun sanitizeAvatarUrl(raw: String): String {
    val trimmed = raw.trim().take(1024)
    return if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
        trimmed
    } else ""
}

/**
 * Parse the raw value returned by plugin `getAccountInfo()`.
 * Resilient to partial/optional fields and common aliases; always stamps host-side [checkedAt].
 */
fun parsePluginAccountInfo(
    raw: Any?,
    checkedAt: Long = System.currentTimeMillis(),
    credentialsFingerprint: String = "",
): PluginAccountInfo {
    if (raw !is JSONObject) {
        return PluginAccountInfo(
            status = AccountStatus.UNKNOWN,
            message = "插件未返回账号信息",
            checkedAt = checkedAt,
            credentialsFingerprint = credentialsFingerprint,
        )
    }
    val status = AccountStatus.parse(
        raw = raw.optCleanString("status", maxLength = 32).ifBlank { null },
        loggedInFallback = raw.optBooleanOrNull("loggedIn", "isLoggedIn", "isLogin", "authenticated"),
    )
    val profileObj = raw.optJSONObject("profile") ?: raw.optJSONObject("user")
    val nickname = (profileObj?.optCleanString("nickname", "name", "userName", "username", maxLength = 80).orEmpty())
        .ifBlank { raw.optCleanString("nickname", "name", "userName", "username", maxLength = 80) }
    val id = (profileObj?.optCleanString("id", "uid", "accountId", "userId", maxLength = 64).orEmpty())
        .ifBlank { raw.optCleanString("id", "uid", "accountId", "userId", maxLength = 64) }
    val avatar = sanitizeAvatarUrl(
        (profileObj?.optCleanString("avatar", "avatarUrl", "headImg", "photo", maxLength = 1024).orEmpty())
            .ifBlank { raw.optCleanString("avatar", "avatarUrl", "headImg", "photo", maxLength = 1024) },
    )
    val entitlementsArr = raw.optJSONArray("entitlements") ?: raw.optJSONArray("memberships")
    val entitlements = buildList {
        if (entitlementsArr != null) {
            val count = entitlementsArr.length().coerceAtMost(12)
            for (i in 0 until count) {
                val item = entitlementsArr.optJSONObject(i) ?: continue
                val name = item.optCleanString("name", "label", "title", maxLength = 48)
                if (name.isBlank()) continue
                val entStatus = AccountEntitlementStatus.parse(
                    raw = item.optCleanString("status", maxLength = 32).ifBlank { null },
                    activeFallback = item.optBooleanOrNull("active", "valid", "enabled"),
                )
                val (expiresAtMs, expiresAtText) = parseEpochMs(
                    if (item.has("expiresAt")) item.opt("expiresAt") else item.opt("expireAt"),
                )
                add(AccountEntitlement(name, entStatus, expiresAtMs, expiresAtText))
            }
        }
    }
    val level = parseLevel(raw.opt("level"))
    val message = raw.optCleanString("message", maxLength = 160)
    return PluginAccountInfo(
        status = status,
        message = message,
        profile = AccountProfile(nickname = nickname, id = id, avatar = avatar),
        entitlements = entitlements,
        level = level,
        checkedAt = checkedAt,
        credentialsFingerprint = credentialsFingerprint,
    )
}

private fun parseCachedAccountInfo(obj: JSONObject): PluginAccountInfo? {
    val checkedAt = obj.optLong("checkedAt", 0L)
    if (checkedAt <= 0L) return null
    val status = AccountStatus.parse(obj.optCleanString("status", maxLength = 32).ifBlank { null })
    val profileObj = obj.optJSONObject("profile")
    val profile = AccountProfile(
        nickname = profileObj?.optCleanString("nickname", maxLength = 80).orEmpty(),
        id = profileObj?.optCleanString("id", maxLength = 64).orEmpty(),
        avatar = sanitizeAvatarUrl(profileObj?.optCleanString("avatar", maxLength = 1024).orEmpty()),
    )
    val arr = obj.optJSONArray("entitlements")
    val entitlements = buildList {
        if (arr != null) {
            for (i in 0 until arr.length().coerceAtMost(12)) {
                val item = arr.optJSONObject(i) ?: continue
                val name = item.optCleanString("name", maxLength = 48)
                if (name.isBlank()) continue
                val entStatus = AccountEntitlementStatus.parse(item.optCleanString("status", maxLength = 32).ifBlank { null })
                val ms = item.optLong("expiresAtMs", 0L).takeIf { it > 0L }
                val text = if (ms == null) item.optCleanString("expiresAt", maxLength = 48) else ""
                add(AccountEntitlement(name, entStatus, ms, text))
            }
        }
    }
    return PluginAccountInfo(
        status = status,
        message = obj.optCleanString("message", maxLength = 160),
        profile = profile,
        entitlements = entitlements,
        level = obj.optCleanString("level", maxLength = 32),
        checkedAt = checkedAt,
        credentialsFingerprint = obj.optCleanString("credentialsFingerprint", maxLength = 64),
    )
}

/** Format an account ID for display, subtly masking overly long identifiers. */
fun formatAccountId(id: String): String {
    val trimmed = id.trim()
    if (trimmed.isBlank()) return ""
    return if (trimmed.length > 16) "${trimmed.take(6)}…${trimmed.takeLast(4)}" else trimmed
}

/** Format a Unix ms expiry date cleanly as YYYY-MM-DD. */
fun formatAccountDate(epochMs: Long): String =
    SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(epochMs))

/** Format host-recorded [checkedAtMs] relative to [nowMs] to show check freshness. */
fun formatCheckedAt(checkedAtMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    if (checkedAtMs <= 0L) return ""
    val diff = nowMs - checkedAtMs
    if (diff < 60_000L) return "刚刚检查"
    if (diff < 3_600_000L) return "${diff / 60_000L} 分钟前检查"
    val nowCal = Calendar.getInstance().apply { timeInMillis = nowMs }
    val checkedCal = Calendar.getInstance().apply { timeInMillis = checkedAtMs }
    val sameDay = nowCal.get(Calendar.YEAR) == checkedCal.get(Calendar.YEAR) &&
        nowCal.get(Calendar.DAY_OF_YEAR) == checkedCal.get(Calendar.DAY_OF_YEAR)
    val pattern = if (sameDay) "HH:mm" else "MM-dd HH:mm"
    return "${SimpleDateFormat(pattern, Locale.ROOT).format(Date(checkedAtMs))} 检查"
}

/** Fingerprint of plugin source and saved variables for detecting config changes since last check. */
fun Plugin.accountCredentialsFingerprint(): String {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest("$id|${source.hashCode()}|$variables".toByteArray(Charsets.UTF_8))
    return digest.take(8).joinToString("") { "%02x".format(it.toInt() and 255) }
}

private class AccountInfoStore {
    val state = MutableStateFlow<Map<String, PluginAccountInfo>>(emptyMap())
    @Volatile var diskLoaded = false
    @Volatile var cacheFile: File? = null
    private val ioLock = Any()
    private val ioMutex = Mutex()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loadScheduled = false
    private var persistSeq = 0L
    private var latestPersistedSeq = 0L
    private val generations = mutableMapOf<String, Long>()

    fun ensureLoaded(context: Context?) {
        val appContext = context?.applicationContext ?: return
        if (diskLoaded) return
        val shouldLaunch = synchronized(ioLock) {
            if (cacheFile == null) cacheFile = File(appContext.cacheDir, CACHE_FILE_NAME)
            if (diskLoaded || loadScheduled) false else {
                loadScheduled = true
                true
            }
        }
        if (shouldLaunch) {
            ioScope.launch {
                ioMutex.withLock {
                    loadFromDisk(appContext)
                }
            }
        }
    }

    private fun loadFromDisk(appContext: Context) {
        if (diskLoaded) return
        val file = cacheFile ?: File(appContext.cacheDir, CACHE_FILE_NAME).also { cacheFile = it }
        val loaded = runCatching {
            if (!file.isFile) emptyMap()
            else {
                val text = AtomicFile(file).openRead().use { it.readBytes().toString(Charsets.UTF_8) }
                val root = JSONObject(text)
                buildMap {
                    root.keys().forEach { pluginId ->
                        root.optJSONObject(pluginId)?.let(::parseCachedAccountInfo)?.let { put(pluginId, it) }
                    }
                }
            }
        }.getOrDefault(emptyMap())
        synchronized(ioLock) {
            if (loaded.isNotEmpty()) {
                val merged = loaded.toMutableMap()
                // Never resurrect entries already touched (fetched, updated, or cleared) in memory.
                generations.keys.forEach { touchedId ->
                    val current = state.value[touchedId]
                    if (current == null) merged.remove(touchedId) else merged[touchedId] = current
                }
                state.value.forEach { (id, info) ->
                    val existing = merged[id]
                    if (existing == null || info.checkedAt >= existing.checkedAt) merged[id] = info
                }
                state.value = merged
            }
            diskLoaded = true
        }
    }

    /** Claim a monotonic per-plugin generation token before starting an async `getAccountInfo()` call. */
    fun beginFetch(pluginId: String): Long = synchronized(ioLock) {
        val next = (generations[pluginId] ?: 0L) + 1L
        generations[pluginId] = next
        next
    }

    /** Directly set or clear [pluginId], advancing its generation so any in-flight fetch is invalidated. */
    fun update(pluginId: String, info: PluginAccountInfo?, context: Context?) {
        ensureLoaded(context)
        synchronized(ioLock) {
            generations[pluginId] = (generations[pluginId] ?: 0L) + 1L
            val next = if (info == null) state.value - pluginId else state.value + (pluginId to info)
            state.value = next
        }
        schedulePersist(context)
    }

    /**
     * Commit a completed fetch ONLY if [token] is still the latest generation for [pluginId] and
     * [stillValid] holds under the store lock. Returns true if committed, false if superseded/stale.
     */
    fun commitFetch(
        pluginId: String,
        token: Long,
        info: PluginAccountInfo,
        context: Context?,
        stillValid: () -> Boolean,
    ): Boolean {
        ensureLoaded(context)
        val committed = synchronized(ioLock) {
            if (generations[pluginId] != token) return@synchronized false
            if (!stillValid()) return@synchronized false
            val next = state.value + (pluginId to info)
            state.value = next
            true
        }
        if (committed) schedulePersist(context)
        return committed
    }

    private fun schedulePersist(context: Context?) {
        val appContext = context?.applicationContext
        val seq = synchronized(ioLock) {
            if (cacheFile == null && appContext != null) {
                cacheFile = File(appContext.cacheDir, CACHE_FILE_NAME)
            }
            ++persistSeq
        }
        ioScope.launch {
            ioMutex.withLock {
                if (!diskLoaded && appContext != null) {
                    loadFromDisk(appContext)
                }
                val targetPair = synchronized(ioLock) {
                    if (seq <= latestPersistedSeq) null
                    else {
                        latestPersistedSeq = persistSeq
                        val targetFile = cacheFile ?: appContext?.let { File(it.cacheDir, CACHE_FILE_NAME) }
                            ?.also { cacheFile = it }
                        if (targetFile == null) null else (state.value to targetFile)
                    }
                }
                if (targetPair != null) {
                    persistSnapshot(targetPair.first, targetPair.second)
                }
            }
        }
    }

    private fun persistSnapshot(snapshot: Map<String, PluginAccountInfo>, file: File) {
        runCatching {
            val root = JSONObject()
            snapshot.forEach { (id, info) -> root.put(id, info.toJson()) }
            val atomic = AtomicFile(file)
            val out = atomic.startWrite()
            try {
                out.write(root.toString().toByteArray(Charsets.UTF_8))
                atomic.finishWrite(out)
            } catch (e: Exception) {
                atomic.failWrite(out)
                throw e
            }
        }
    }

    companion object {
        private const val CACHE_FILE_NAME = "plugin-account-info.json"
    }
}

private object PluginAccountStores {
    private val stores = WeakHashMap<Plugins, AccountInfoStore>()

    fun of(plugins: Plugins, context: Context? = null): AccountInfoStore {
        val store = synchronized(stores) { stores.getOrPut(plugins) { AccountInfoStore() } }
        store.ensureLoaded(context)
        return store
    }
}

/** Reactive map of cached account snapshots (`pluginId -> PluginAccountInfo`) for this [Plugins] instance. */
fun Plugins.accountInfoState(context: Context? = null): StateFlow<Map<String, PluginAccountInfo>> =
    PluginAccountStores.of(this, context).state

/** Latest cached display-only account info for [pluginId], if any. */
fun Plugins.cachedAccountInfo(pluginId: String, context: Context? = null): PluginAccountInfo? =
    PluginAccountStores.of(this, context).state.value[pluginId]

/** Remove cached account info for [pluginId] (e.g., on configuration reset or plugin removal). */
fun Plugins.clearAccountInfo(pluginId: String, context: Context? = null) {
    PluginAccountStores.of(this, context).update(pluginId, null, context)
}

/** Store a display-only account snapshot directly into the cache (used by tests and internal updates). */
internal fun Plugins.putAccountInfo(pluginId: String, info: PluginAccountInfo, context: Context? = null) {
    PluginAccountStores.of(this, context).update(pluginId, info, context)
}

/**
 * Invoke optional `getAccountInfo()` on [plugin], record host check timestamp, and commit to cache
 * only if no newer fetch, clear, update, plugin removal, capability change, or credential change
 * superseded this call while it was in flight.
 *
 * If superseded or invalidated before completion, the store is NOT mutated and the latest cached
 * snapshot (if any) or the uncached [PluginAccountInfo] is returned.
 *
 * Degrades gracefully to [AccountStatus.UNKNOWN] on null/invalid return or network/plugin error.
 * Strictly display-only — NEVER gate playback, quality selection, or plugin invocation on this result.
 */
suspend fun Plugins.fetchAccountInfo(
    plugin: Plugin,
    context: Context? = null,
    timeoutMs: Long = 15_000L,
): PluginAccountInfo {
    val fingerprint = plugin.accountCredentialsFingerprint()
    if (!plugin.capabilities.has("accountInfo")) {
        return PluginAccountInfo(
            status = AccountStatus.UNKNOWN,
            message = "该音源不支持账号信息查询",
            checkedAt = System.currentTimeMillis(),
            credentialsFingerprint = fingerprint,
        )
    }
    val store = PluginAccountStores.of(this, context)
    val token = store.beginFetch(plugin.id)
    val callResult = runCatching {
        client.call(
            source = plugin.source,
            variables = plugin.variables,
            method = "getAccountInfo",
            args = JSONArray(),
            pluginId = plugin.id,
            timeoutMs = timeoutMs,
        )
    }.onFailure { if (it is CancellationException) throw it }

    val checkedAt = System.currentTimeMillis()
    val info = callResult.fold(
        onSuccess = { value ->
            parsePluginAccountInfo(
                raw = value,
                checkedAt = checkedAt,
                credentialsFingerprint = fingerprint,
            )
        },
        onFailure = { error ->
            PluginAccountInfo(
                status = AccountStatus.UNKNOWN,
                message = error.message?.trim()?.take(120).orEmpty().ifBlank { "检查账号状态失败" },
                checkedAt = checkedAt,
                credentialsFingerprint = fingerprint,
            )
        },
    )
    val committed = withContext(Dispatchers.IO) {
        store.commitFetch(
            pluginId = plugin.id,
            token = token,
            info = info,
            context = context,
            stillValid = {
                val current = state.value.plugins.firstOrNull { it.id == plugin.id }
                current != null &&
                    current.capabilities.has("accountInfo") &&
                    current.accountCredentialsFingerprint() == fingerprint
            },
        )
    }
    return if (committed) info else (store.state.value[plugin.id] ?: info)
}
