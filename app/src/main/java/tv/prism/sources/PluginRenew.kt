package tv.prism.sources

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Prism 扩展能力：登录态续期（`renewLogin`）。
 *
 * 分工：平台私有刷新（refresh token 交换、cookie 轮换、重新握手…）全部由插件在 `renewLogin()`
 * 里完成；宿主只做三件事——运行期定时调用、把返回的凭据写回音源配置、失败退避。宿主不解析
 * 任何平台字段，也不会因为续期失败把登录态判成"已失效"，避免静默登出。
 *
 * 插件返回值约定：
 * - `{ "variables": { "cookie": "…" } }`：写回这些键（宿主只写音源已声明/已有的键）
 * - `{ "cookie": "…" }`：等价于只写回 cookie
 * - 空对象或没有凭据字段：本次无需更新（算成功，可能平台侧没什么可换）
 * - `{ "state": "expired" | "unauthenticated" | "failed" }`：本次续期失败，按失败退避
 *
 * "已失效"和"没得续"是两回事：账号快照说已失效时，插件回空对象只能说明没有可换的票，
 * 不能当成"无需续期"回报给用户，这种情况下统一升级成 [RenewOutcome.NEEDS_LOGIN]。
 *
 * 写回优先级：续期结果直接写进音源配置的同名项，所以对请求生效值来说高于用户手填值——手填值
 * 会被服务端认可的新值替代，设置页显示的值也和实际请求用的值保持一致（不再"看着过期其实能用"）。
 */
object PluginRenew {
    private const val TAG = "PrismRenew"
    private const val PREFS = "plugin_renew"

    /** 基础周期：一小时检查一次（同一轮里逐个音源串行）。 */
    const val BASE_INTERVAL_MS = 60 * 60 * 1000L
    /* 冷启动先歇两分钟，别和首屏加载抢 WebView 和网络。 */
    private const val FIRST_DELAY_MS = 2 * 60 * 1000L
    private const val MAX_BACKOFF_MS = 6 * 60 * 60 * 1000L
        private const val RENEW_TIMEOUT_MS = 30_000L

    /* 认作"登录态"的变量名；只是用来判断这个音源是否值得调用 renewLogin，不参与任何解析。 */
    private val credentialKey = Regex("(?i)cookie|token|skey|keyst|session|auth|credential|music_u")
    private val deadStates = setOf("expired", "unauthenticated", "failed", "invalid", "revoked")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gate = Mutex()
    private val failures = ConcurrentHashMap<String, Int>()

    @Volatile private var started = false

    /** 一次续期的结果：换到新凭据 / 平台说不用换 / 这次没续上 / 需要用户重新登录。 */
    enum class RenewOutcome { ROTATED, SKIPPED, FAILED, NEEDS_LOGIN }

    data class RenewResult(val outcome: RenewOutcome, val message: String? = null)

    /** 进程级调度：只在 App 运行期间存在，退到后台/退出即随进程停掉，不做常驻保活。 */
    fun start(context: Context) {
        if (started) return
        synchronized(this) {
            if (started) return
            started = true
            val appContext = context.applicationContext
            scope.launch {
                delay(FIRST_DELAY_MS)
                while (isActive) {
                    runCatching { pass(appContext) }
                        .onFailure {
                            if (it is CancellationException) throw it
                            Log.w(TAG, "续期轮次异常：${it.message}")
                        }
                    delay(BASE_INTERVAL_MS)
                }
            }
            Log.i(TAG, "登录态续期已启动：每 ${BASE_INTERVAL_MS / 60_000} 分钟检查一次已登录音源")
        }
    }

    /**
     * 用户主动触发的一次续期（配置页「刷新账号状态」会先走这里再查账号状态）。
     * 与后台轮次唯一的区别：不看 `next:` 闸门——用户点了就试一次；
     * 插件内部的票龄闸门照旧生效，所以连点几次也不会反复换票。
     */
    suspend fun renewNow(plugins: Plugins, plugin: Plugin, context: Context): RenewResult {
        if (!plugin.capabilities.has("renewLogin") || plugin.source.isBlank()) {
            return RenewResult(RenewOutcome.SKIPPED)
        }
        if (!isLoggedIn(plugins, plugin)) {
            /* 未登录 / 已登出：这里不是"无需续期"，是"得重新登录"。 */
            return RenewResult(RenewOutcome.NEEDS_LOGIN, "登录态不存在，需要重新登录")
        }
        return renewOnce(plugins, plugin, context.getSharedPreferences(PREFS, Context.MODE_PRIVATE))
    }

    /** 跑一轮续期；重叠调用直接跳过，避免和上一轮抢同一个 WebView worker。 */
    suspend fun pass(context: Context) {
        if (!gate.tryLock()) return
        try {
            runPass(context)
        } finally {
            gate.unlock()
        }
    }

    /** 上次结果摘要，给设置页/诊断看，不参与任何判断。 */
    fun lastOutcome(context: Context, pluginId: String): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("err:$pluginId", null)
            ?: context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getLong("okAt:$pluginId", 0L)
                .takeIf { it > 0L }
                ?.let { "上次续期成功" }

    private suspend fun runPass(context: Context) {
        val plugins = AppPlugins.get(context)
        val snapshot = plugins.state.value.plugins
        if (snapshot.isEmpty()) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        for (plugin in snapshot) {
            if (!plugin.enabled || plugin.source.isBlank()) continue
            if (!plugin.capabilities.has("renewLogin")) continue
            if (!isLoggedIn(plugins, plugin)) continue
            if (prefs.getLong("next:${plugin.id}", 0L) > now) continue
            renewOnce(plugins, plugin, prefs)
        }
    }

    /* 已登录才续期：优先看宿主的账号状态快照，取不到再退回"配置里有凭据"这个弱判断。
       注意 EXPIRED 也放行——登录态刚失效时 refresh token / 票据往往还能换出新票，这正是最该
       续的时刻；插件自己会回 `{ state: "expired" }`，宿主如实记一次失败并退避，不会刷屏。 */
    private fun isLoggedIn(plugins: Plugins, plugin: Plugin): Boolean =
        when (plugins.cachedAccountInfo(plugin.id)?.status) {
            AccountStatus.AUTHENTICATED, AccountStatus.EXPIRED -> true
            /* 未登录：连凭据都没有，没有续的意义。 */
            AccountStatus.UNAUTHENTICATED -> false
            AccountStatus.UNKNOWN, null -> hasCredentialVariable(plugin)
        }

    private fun hasCredentialVariable(plugin: Plugin): Boolean {
        val variables = plugin.variables
        return variables.keys().asSequence().any { key ->
            credentialKey.containsMatchIn(key) && variables.optString(key).isNotBlank()
        }
    }

    /* 账号快照说"没登录 / 已失效"：此时插件回空对象只能说明没有可换的票，
       不能再对用户说"无需续期"，统一升级成"需要重新登录"。 */
    private fun snapshotSaysDead(plugins: Plugins, id: String): Boolean =
        when (plugins.cachedAccountInfo(id)?.status) {
            AccountStatus.UNAUTHENTICATED, AccountStatus.EXPIRED -> true
            else -> false
        }

    private suspend fun renewOnce(plugins: Plugins, plugin: Plugin, prefs: SharedPreferences): RenewResult {
        val id = plugin.id
        val raw = try {
            plugins.client.call(
                plugin.source,
                plugin.variables,
                "renewLogin",
                JSONArray(),
                id,
                timeoutMs = RENEW_TIMEOUT_MS,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val why = e.message ?: "续期调用失败"
            fail(prefs, id, why)
            return RenewResult(RenewOutcome.FAILED, why)
        }

        val payload = raw as? JSONObject
        val deadState = payload?.optString("state").orEmpty().lowercase()
        if (deadState in deadStates) {
            val why = payload?.optString("message").takeIf { !it.isNullOrBlank() } ?: "平台回报登录态已失效"
            /* 平台明确说失效：退避照记（别每小时重试），但给用户的结论是"重新登录"，不是"续期失败"。 */
            fail(prefs, id, why)
            return RenewResult(RenewOutcome.NEEDS_LOGIN, why)
        }

        val returned = credentialsOf(payload)
        if (returned == null) {
            succeed(prefs, id, rotated = false)
            return if (snapshotSaysDead(plugins, id)) {
                RenewResult(RenewOutcome.NEEDS_LOGIN, "没有可换的新凭据，登录态已失效，请重新登录")
            } else {
                RenewResult(RenewOutcome.SKIPPED, "平台没有可换的新凭据")
            }
        }

        val live = plugins.state.value.plugins.firstOrNull { it.id == id }
            ?: return RenewResult(RenewOutcome.SKIPPED)
        val writable = declaredCredentialKeys(live)
        val merged = JSONObject(live.variables.toString())
        var changed = 0
        returned.keys().forEach { key ->
            if (key.isBlank() || key !in writable) return@forEach
            val value = returned.optString(key)
            if (value.isBlank() || value == live.variables.optString(key)) return@forEach
            merged.put(key, value)
            changed++
        }
        if (changed == 0) {
            succeed(prefs, id, rotated = false)
            return if (snapshotSaysDead(plugins, id)) {
                RenewResult(RenewOutcome.NEEDS_LOGIN, "凭据未变化但账号已失效，请重新登录")
            } else {
                RenewResult(RenewOutcome.SKIPPED, "凭据未变化")
            }
        }
        try {
            /* 走正式写回通道：清账号缓存、失效脚本缓存、刷新能力，和用户手填保存后的行为一致。
               写回后配置里的值就是服务端认可的新值，因此对请求来说它天然优先于旧的手填值。 */
            plugins.setVariables(id, merged)
            succeed(prefs, id, rotated = true)
            Log.i(TAG, "已写回 $changed 项续期凭据：${plugin.displayName}")
            return RenewResult(RenewOutcome.ROTATED, "已写回 $changed 项续期凭据")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val why = e.message ?: "写回续期凭据失败"
            fail(prefs, id, why)
            return RenewResult(RenewOutcome.FAILED, why)
        }
    }

    /** 收口插件返回：优先 `variables`，其次 `credentials`/`data`，最后裸 `cookie`。 */
    private fun credentialsOf(payload: JSONObject?): JSONObject? {
        if (payload == null) return null
        listOf("variables", "credentials", "data").forEach { key ->
            payload.optJSONObject(key)?.let { if (it.length() > 0) return it }
        }
        val cookie = payload.optString("cookie")
        if (cookie.isNotBlank()) return JSONObject().put("cookie", cookie)
        return null
    }

    /** 可写回的键：音源已有的键，或插件在 userVariables 里声明过的键。 */
    private fun declaredCredentialKeys(plugin: Plugin): Set<String> = buildSet {
        plugin.variables.keys().forEach { add(it) }
        val declared = plugin.metadata.optJSONArray("userVariables") ?: JSONArray()
        for (i in 0 until declared.length()) {
            declared.optJSONObject(i)?.optString("key")?.takeIf { it.isNotBlank() }?.let { add(it) }
        }
    }

    private fun succeed(prefs: SharedPreferences, id: String, rotated: Boolean) {
        failures.remove(id)
        prefs.edit()
            .putLong("okAt:$id", System.currentTimeMillis())
            .putLong("next:$id", System.currentTimeMillis() + BASE_INTERVAL_MS)
            .remove("err:$id")
            .apply()
        Log.i(TAG, "$id 续期完成（${if (rotated) "已换新凭据" else "无需更新"}）")
    }

    private fun fail(prefs: SharedPreferences, id: String, why: String) {
        val count = (failures[id] ?: 0) + 1
        failures[id] = count
        val backoff = (BASE_INTERVAL_MS shl (count - 1).coerceAtMost(4)).coerceAtMost(MAX_BACKOFF_MS)
        prefs.edit()
            .putLong("next:$id", System.currentTimeMillis() + backoff)
            .putString("err:$id", why)
            .apply()
        Log.w(TAG, "$id 续期失败（第 $count 次，${backoff / 60_000} 分钟后重试）：$why")
    }
}
