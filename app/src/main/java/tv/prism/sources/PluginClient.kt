package tv.prism.sources

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import tv.prism.diagnostics.RuntimeDiagnostics

/** How many JS sandboxes may run at once. 0 in prefs means "decide from the device". */
object PluginWorkers {
    const val MAX = 4
    private const val PREFS = "plugins"
    private const val KEY = "workers"

    /* Sandbox count trades memory for search latency: every worker is another WebView frame
       and another in-flight call. A renderer costs 80–170MB, so a TV that looks roomy on paper
       still loses one to the low-memory killer — and a killed renderer is far more expensive
       than waiting a little longer for the second source. */
    fun automatic(context: Context): Int {
        val memoryClass = (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).memoryClass
        val cores = Runtime.getRuntime().availableProcessors()
        return when {
            cores >= 8 && memoryClass >= 384 -> 4
            cores >= 6 && memoryClass >= 256 -> 3
            cores >= 2 && memoryClass >= 128 -> 2
            else -> 1
        }
    }

    /** Raw preference: 0 means automatic. */
    fun saved(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY, 0)

    fun resolve(context: Context): Int {
        val saved = saved(context)
        return if (saved in 1..MAX) saved else automatic(context)
    }

    /** 0 stores "automatic"; the service is told the resolved number with every call. */
    fun save(context: Context, count: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY, if (count in 1..MAX) count else 0).apply()
    }

    /** Bounded parallel concurrency for BACKGROUND prefetch (hot search, chart previews):
        1 on 2-worker TVs so the interactive worker stays free, up to 2 on 3–4 worker devices. */
    fun backgroundConcurrency(workers: Int): Int = (workers - 1).coerceIn(1, 2)

    fun backgroundConcurrency(context: Context): Int = backgroundConcurrency(resolve(context))
}

enum class CallPriority { PLAYBACK, CATALOG, BACKGROUND }

internal fun priorityForMethod(method: String): CallPriority = when (method) {
    "getMediaSource", "getMvSource", "getLyric", "clearCookies",
    "getLoginSession", "pollLoginStatus" -> CallPriority.PLAYBACK
    "getHotSearch" -> CallPriority.BACKGROUND
    else -> CallPriority.CATALOG
}

/**
 * Cancellation-safe 3-tier permit gate (`PLAYBACK > CATALOG > BACKGROUND`).
 * When `limit >= 2`, `BACKGROUND` prefetch calls must leave at least 1 interactive-reserved permit
 * free (`available > reservedInteractive`), ensuring user-initiated search and playback never find
 * every WebView worker monopolized by background chart/preload jobs.
 */
internal class PriorityGate(limit: Int) {
    private class Waiter(val ready: CompletableDeferred<Unit> = CompletableDeferred())

    private val lock = Any()
    private val totalLimit = limit.coerceAtLeast(1)
    private val reservedInteractive = if (totalLimit >= 2) 1 else 0
    private var available = totalLimit
    private val highQueue = ArrayDeque<Waiter>()
    private val normalQueue = ArrayDeque<Waiter>()
    private val backgroundQueue = ArrayDeque<Waiter>()

    suspend fun <T> withPermit(priority: CallPriority, block: suspend () -> T): T {
        acquire(priority)
        return try {
            block()
        } finally {
            release()
        }
    }

    private suspend fun acquire(priority: CallPriority) {
        currentCoroutineContext().ensureActive()
        val waiter = Waiter()
        val acquiredImmediately = synchronized(lock) {
            val canAcquire = when (priority) {
                CallPriority.PLAYBACK -> available > 0
                CallPriority.CATALOG -> available > 0 && highQueue.isEmpty()
                CallPriority.BACKGROUND ->
                    available > reservedInteractive && highQueue.isEmpty() && normalQueue.isEmpty()
            }
            if (canAcquire) {
                available--
                true
            } else {
                queueFor(priority).addLast(waiter)
                false
            }
        }
        if (acquiredImmediately) return
        try {
            waiter.ready.await()
        } catch (t: Throwable) {
            val permitWasGranted = synchronized(lock) { !queueFor(priority).remove(waiter) }
            if (permitWasGranted) release()
            throw t
        }
    }

    private fun release() {
        val next = synchronized(lock) {
            available++
            val chosen = highQueue.removeFirstOrNull()
                ?: normalQueue.removeFirstOrNull()
                ?: if (available > reservedInteractive) backgroundQueue.removeFirstOrNull() else null
            if (chosen != null) available--
            chosen
        }
        next?.ready?.complete(Unit)
    }

    private fun queueFor(priority: CallPriority) = when (priority) {
        CallPriority.PLAYBACK -> highQueue
        CallPriority.CATALOG -> normalQueue
        CallPriority.BACKGROUND -> backgroundQueue
    }

    internal fun availablePermits(): Int = synchronized(lock) { available }
}

class PluginInvalidatedException(message: String = "音源配置已更新") : IllegalStateException(message)

/** Any number of calls may be in flight; the service runs them on its sandbox workers. */
class PluginClient(
    private val context: Context,
    private val workerLimitOverride: Int? = null,
) {
    private var remote: Messenger? = null
    private var binding: CompletableDeferred<Messenger>? = null
    /* Keyed by call id: several plugins can now be queried at once, so there is no single
       "current" reply slot to overwrite. */
    private val ipcReplyNamePattern = Regex("^ipc_reply_[0-9a-fA-F-]+\\.json$")
    private val appCacheRootCanonical by lazy {
        runCatching { context.applicationContext.cacheDir.canonicalPath }.getOrNull()
    }
    private val localCacheRootCanonical by lazy {
        runCatching { context.cacheDir.canonicalPath }.getOrNull()
    }

    private fun isTrustedIpcReplyFile(file: File): Boolean {
        if (!ipcReplyNamePattern.matches(file.name)) return false
        val canonical = runCatching { file.canonicalPath }.getOrNull() ?: return false
        return listOfNotNull(appCacheRootCanonical, localCacheRootCanonical).any { root ->
            canonical.startsWith("$root${File.separator}")
        }
    }

    private class CallReply(val raw: String, val loadFailed: Boolean = false)

    private val pending = mutableMapOf<String, CompletableDeferred<CallReply>>()
    private var pluginPid = 0
    private val handler = Handler(Looper.getMainLooper()) { msg ->
        when (msg.what) {
            0 -> { pluginPid = msg.data.getInt("pid"); remote?.let { binding?.complete(it) } }
            2 -> {
                val id = msg.data.getString("id")
                val resultFile = msg.data.getString("resultFile")
                val loadFailed = msg.data.getBoolean("loadFailed", false)
                val deferred = id?.let { pending.remove(it) }
                if (resultFile != null) {
                    ipcIo.execute {
                        val file = File(resultFile)
                        if (!isTrustedIpcReplyFile(file)) {
                            deferred?.complete(
                                CallReply(
                                    JSONObject().put("ok", false)
                                        .put("error", "插件返回临时文件路径非法")
                                        .toString(),
                                    loadFailed = loadFailed,
                                ),
                            )
                            return@execute
                        }
                        try {
                            if (deferred != null) {
                                deferred.complete(CallReply(file.readText(Charsets.UTF_8), loadFailed = loadFailed))
                            }
                        } catch (e: Exception) {
                            deferred?.complete(
                                CallReply(
                                    JSONObject().put("ok", false)
                                        .put("error", "插件返回数据读取失败：${e.message ?: "未知错误"}")
                                        .toString(),
                                    loadFailed = loadFailed,
                                ),
                            )
                        } finally {
                            runCatching { file.delete() }
                        }
                    }
                } else {
                    deferred?.complete(CallReply(msg.data.getString("result") ?: "", loadFailed = loadFailed))
                }
            }
            4 -> {
                val level = msg.data.getString("level").orEmpty()
                val pluginId = msg.data.getString("pluginId").orEmpty()
                val message = msg.data.getString("message").orEmpty()
                RuntimeDiagnostics.recordLocalConsoleMessage(level, pluginId, message)
            }
        }
        true
    }
    private val replies = Messenger(handler)
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (binder == null) { binding?.completeExceptionally(IllegalStateException("插件服务未连接")); return }
            remote = Messenger(binder)
            runCatching { remote?.send(Message.obtain(null, 0).apply { replyTo = replies }) }
                .onFailure { binding?.completeExceptionally(it) }
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            remote = null
            pluginPid = 0
            val waiter = binding
            binding = null
            waiter?.completeExceptionally(IllegalStateException("插件进程已退出"))
            pending.values.forEach { it.completeExceptionally(IllegalStateException("插件进程已退出")) }
            pending.clear()
        }
        override fun onBindingDied(name: ComponentName?) {
            runCatching { context.unbindService(this) }
            onServiceDisconnected(name)
        }
    }

    /* Waiting for a slot here keeps the timeout tied to actual execution instead of to time
       spent queued behind other plugins. Replacing the gate when the setting changes is
       safe: calls already holding the old one finish and release it on their own. */
    private var slots = PriorityGate(3)
    private var slotsFor = 3
    private val pluginEpochs = ConcurrentHashMap<String, AtomicLong>()

    private fun epochOf(pluginId: String): Long = pluginEpochs[pluginId]?.get() ?: 0L

    internal fun invalidatePlugin(pluginId: String) {
        if (pluginId.isBlank()) return
        val counter = pluginEpochs[pluginId] ?: AtomicLong(0L).let { created ->
            pluginEpochs.putIfAbsent(pluginId, created) ?: created
        }
        counter.incrementAndGet()
    }

    private fun gate(limit: Int): PriorityGate = synchronized(this) {
        if (limit != slotsFor) { slots = PriorityGate(limit); slotsFor = limit }
        slots
    }

    suspend fun call(
        source: String,
        variables: JSONObject,
        method: String,
        args: JSONArray = JSONArray(),
        pluginId: String = "",
        /* A playlist import pages through track details, so one call can legitimately run far
           longer than a search; bulk methods get their own budget. */
        timeoutMs: Long = if (method == "importMusicSheet" || method == "importPlaylist") 180_000 else 35_000,
        priority: CallPriority = priorityForMethod(method),
    ): Any? {
        val limit = workerLimitOverride ?: PluginWorkers.resolve(context)
        val trackEpoch = pluginId.isNotBlank() && method != "clearCookies"
        val epoch = if (trackEpoch) epochOf(pluginId) else 0L
        return gate(limit).withPermit(priority) {
            if (trackEpoch && epochOf(pluginId) != epoch) throw PluginInvalidatedException()
            callInSlot(source, variables, method, args, pluginId, timeoutMs, limit)
        }
    }

    /** Acquire a slot per page so high-priority playback calls can preempt between empty pages,
     *  while enforcing one shared batch timeout budget starting when page 1 acquires a slot. */
    internal suspend fun callPage(
        plugin: Plugin,
        method: String,
        firstPage: Int,
        itemsKey: String,
        batchTimeoutMs: Long = 35_000L,
        onPermitAcquired: (() -> Unit)? = null,
        priority: CallPriority = priorityForMethod(method),
        args: (Int) -> JSONArray,
    ): PluginPage {
        val limit = workerLimitOverride ?: PluginWorkers.resolve(context)
        val currentGate = gate(limit)
        val trackEpoch = plugin.id.isNotBlank() && method != "clearCookies"
        val epoch = if (trackEpoch) epochOf(plugin.id) else 0L
        var deadline = 0L
        val firstResponse = currentGate.withPermit(priority) {
            if (trackEpoch && epochOf(plugin.id) != epoch) throw PluginInvalidatedException()
            onPermitAcquired?.invoke()
            val batchStart = SystemClock.elapsedRealtime()
            deadline = batchStart + batchTimeoutMs
            callInSlot(plugin.source, plugin.variables, method, args(firstPage), plugin.id, batchTimeoutMs, limit) as? JSONObject
                ?: error("音源未返回有效分页结果")
        }
        val remainingBatch = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L)
        return loadPluginPage(firstPage, itemsKey, firstResponse = firstResponse, timeoutMs = remainingBatch) { page ->
            currentGate.withPermit(priority) {
                if (trackEpoch && epochOf(plugin.id) != epoch) throw PluginInvalidatedException()
                val remaining = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L)
                callInSlot(plugin.source, plugin.variables, method, args(page), plugin.id, remaining, limit) as? JSONObject
                    ?: error("音源未返回有效分页结果")
            }
        }
    }

    internal fun setLocalConsoleCapture(enabled: Boolean) {
        RuntimeDiagnostics.setLocalConsoleCaptureEnabled(enabled)
        val service = remote ?: return
        runCatching {
            service.send(Message.obtain(null, 4).apply {
                data = Bundle().apply { putBoolean("captureConsole", enabled) }
            })
        }
    }

    private suspend fun callInSlot(
        source: String,
        variables: JSONObject,
        method: String,
        args: JSONArray,
        pluginId: String,
        timeoutMs: Long,
        limit: Int,
    ): Any? {
        val startedAt = SystemClock.elapsedRealtime()
        val variablesJson = variables.toString()
        val argsJson = args.toString()
        val reply = withContext(Dispatchers.Main) {
            val id = UUID.randomUUID().toString()
            val result = CompletableDeferred<CallReply>()
            var sourceHash: String? = null
            try {
                // Finish acquiring the file reference even if this call is cancelled mid-write.
                sourceHash = withContext(NonCancellable) { PluginSources.acquire(context, source) }
                val service = connect()
                pending[id] = result
                service.send(Message.obtain(null, 1).apply {
                    replyTo = replies
                    data = Bundle().apply {
                        putString("id", id); putString("sourceHash", sourceHash); putString("variables", variablesJson)
                        putString("method", method); putString("args", argsJson); putString("pluginId", pluginId)
                        /* The service process has its own SharedPreferences cache, so the
                           resolved count travels with the call instead of being read there. */
                        putInt("workers", limit)
                        putBoolean("captureConsole", RuntimeDiagnostics.isLocalConsoleCaptureEnabled())
                    }
                })
                withTimeout(timeoutMs) { result.await() }
            } catch (e: TimeoutCancellationException) {
                /* Only this call is abandoned. Killing the process here would take down the
                   other searches that share it. */
                cancel(id)
                if (!currentCoroutineContext().isActive) {
                    // Outer caller timed out or cancelled before our execution budget expired;
                    // do not falsely brand the plugin as timed-out / unhealthy.
                    throw e
                }
                RuntimeDiagnostics.recordPluginCallFailure(
                    pluginId = pluginId,
                    method = method,
                    durationMs = SystemClock.elapsedRealtime() - startedAt,
                    errorMessage = "插件执行超时",
                    throwable = e,
                )
                throw IllegalStateException("插件执行超时", e)
            } catch (e: CancellationException) {
                cancel(id)
                throw e
            } catch (e: Exception) {
                RuntimeDiagnostics.recordPluginCallFailure(
                    pluginId = pluginId,
                    method = method,
                    durationMs = SystemClock.elapsedRealtime() - startedAt,
                    errorMessage = e.message,
                    throwable = e,
                )
                throw e
            } finally {
                pending.remove(id)
                sourceHash?.let(PluginSources::release)
            }
        }
        val raw = reply.raw
        val response = if (raw.length > 4_096) {
            withContext(Dispatchers.Default) { JSONObject(raw) }
        } else {
            JSONObject(raw)
        }
        val elapsedMs = SystemClock.elapsedRealtime() - startedAt
        /* 错误报文一律原样透出。它多半是 V8 的原话（"Invalid or unexpected token"），
           看着不友好，但只有它能让用户和我们据此查问题：改写成「可能语法太新」之类的
           推断句，会把「到底是哪种失败」这条线索一起抹掉，而插件报错的原因太多
           （语法、下了一半、代理塞了 HTML、编码不对……），猜错的代价比原文更高。 */
        if (!response.optBoolean("ok")) {
            val errorMsg = response.optString("error", "插件执行失败")
            RuntimeDiagnostics.recordPluginCallFailure(
                pluginId = pluginId,
                method = method,
                durationMs = elapsedMs,
                errorMessage = errorMsg,
                isLoadFailure = reply.loadFailed,
            )
            error(errorMsg)
        }
        val describedName = if (pluginId.isBlank() && method == "describe") {
            response.optJSONObject("value")?.let { meta ->
                val rawPlatform = meta.optString("platform").trim()
                val rawName = meta.optString("name").trim()
                val detected = MusicPlatform.identify(rawPlatform, rawName, meta.optString("srcUrl"))
                when {
                    detected != MusicPlatform.OTHER && detected != MusicPlatform.AGGREGATE -> detected.label
                    rawName.isNotEmpty() -> rawName
                    else -> rawPlatform
                }
            }?.takeIf { it.isNotBlank() }
        } else null
        RuntimeDiagnostics.recordPluginCallSuccess(
            pluginId = pluginId,
            method = method,
            durationMs = elapsedMs,
            pluginNameOverride = describedName,
        )
        return if (response.isNull("value")) null else response.get("value")
    }

    internal val cancelDispatchCount = java.util.concurrent.atomic.AtomicInteger(0)

    private fun cancel(id: String) {
        val service = remote ?: return
        cancelDispatchCount.incrementAndGet()
        runCatching {
            service.send(Message.obtain(null, 3).apply {
                data = Bundle().apply { putString("id", id) }
            })
        }
    }

    private suspend fun connect(): Messenger {
        if (remote != null && pluginPid > 0) return remote!!
        val wait = binding ?: CompletableDeferred<Messenger>().also {
            binding = it
            if (!context.bindService(Intent(context, PluginService::class.java), connection, Context.BIND_AUTO_CREATE)) {
                it.completeExceptionally(IllegalStateException("无法启动插件服务"))
            }
        }
        return try {
            withTimeout(15_000) { wait.await() }
        } catch (t: Throwable) {
            if (t !is CancellationException || t is TimeoutCancellationException) {
                if (binding === wait) {
                    binding = null
                    remote = null
                    pluginPid = 0
                    runCatching { context.unbindService(connection) }
                }
            }
            throw t
        }
    }

    companion object {
        private val ipcIo = Executors.newCachedThreadPool()
    }
}
