package tv.prism.sources

import android.app.Service
import android.content.Intent
import android.os.*
import androidx.annotation.RequiresApi
import android.util.LruCache
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.CookieJar
import okhttp3.Cookie
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.json.JSONArray
import java.io.ByteArrayInputStream
import java.io.File
import java.net.Inet4Address
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import tv.prism.BuildConfig

/** This private process runs user-supplied JavaScript with HTTP and per-plugin Cookie APIs.
 *
 *  A worker WebView hosts its own plugin runtime, so several
 *  sources can search at once instead of queueing behind one JS thread. Workers are created on
 *  demand and capped, because every WebView costs a renderer and a TV only has so much memory.
 */
class PluginService : Service() {
    private data class SlotMeta(var hits: Int = 1, var lastUsed: Long = 0L)

    private class Worker {
        lateinit var web: WebView
        var ready = false
        @Volatile var current: Message? = null
        var preparing: Message? = null
        val busy: Boolean get() = current != null || preparing != null
        @Volatile var pluginId = ""
        @Volatile var bridgeSecret = ""
        @Volatile var bridgeSecretBytes = ByteArray(0)
        /* Resident opaque-origin child-iframe slots "<pluginId>:<sourceHash>:<varsHash>" hosted inside this WebView.
           Each slot runs with sandbox="allow-scripts" (opaque origin) over a private MessagePort. */
        val residentSlots = LinkedHashMap<String, SlotMeta>()
        val pendingEvicts = mutableListOf<Pair<String, String?>>()
        var activeSlotKey: String? = null
        var pendingLoadedContextKey: String? = null
        var pendingMaxSlots = MAX_SLOTS_LOW_WORKERS
        var activeTransientAnonKey: String? = null
        var totalFrameLoads = 0
        var lastUsedAt = 0L
        var loadSeq = 0L
        var pageStartedSeq = 0L
        var initDispatchedSeq = 0L
        var watchdog: Runnable? = null
        val netLock = Any()
        var netGeneration = 0L
        var inFlightNetCount = 0
        val pendingNetQueue = ArrayDeque<PendingNetRequest>()
        val inFlightCalls = ConcurrentHashMap<String, okhttp3.Call>()
        val abortedRequests: MutableSet<String> = java.util.Collections.newSetFromMap(ConcurrentHashMap())

        fun hasResident(key: String): Boolean = residentSlots.containsKey(key)

        fun matchesPrefix(key: String?, prefix: String): Boolean =
            key != null && prefix.isNotEmpty() && (key == prefix || key.startsWith("$prefix:"))

        fun evictPrefix(prefix: String, keepKey: String? = null): Boolean {
            if (prefix.isEmpty()) return false
            val iter = residentSlots.entries.iterator()
            var removed = false
            while (iter.hasNext()) {
                val k = iter.next().key
                if ((k == prefix || k.startsWith("$prefix:")) && k != keepKey) {
                    iter.remove()
                    removed = true
                }
            }
            return removed
        }

        fun planEvictionVictim(nextKey: String, maxSlots: Int): String? {
            val prefix = nextKey.substringBefore(':')
            val remaining = residentSlots.entries.filter { (k, _) -> k != prefix && !k.startsWith("$prefix:") }
            if (remaining.size < maxSlots) return null
            val warmCount = remaining.count { it.value.hits >= 2 }
            val maxProtectedWarm = (maxSlots - 2).coerceAtLeast(1)
            val victim = (if (warmCount < maxProtectedWarm) {
                remaining.filter { it.value.hits < 2 }.minByOrNull { it.value.lastUsed }
            } else null) ?: remaining.minByOrNull { it.value.lastUsed }
            return victim?.key
        }

        fun recordSlotLoad(key: String, useTick: Long, maxSlots: Int, evictedKey: String? = null) {
            val prefix = key.substringBefore(':')
            evictPrefix(prefix)
            if (evictedKey != null) residentSlots.remove(evictedKey)
            while (residentSlots.size >= maxSlots) {
                val warmCount = residentSlots.values.count { it.hits >= 2 }
                val maxProtectedWarm = (maxSlots - 2).coerceAtLeast(1)
                val victim = (if (warmCount < maxProtectedWarm) {
                    residentSlots.entries.filter { it.value.hits < 2 }.minByOrNull { it.value.lastUsed }
                } else null) ?: residentSlots.entries.minByOrNull { it.value.lastUsed } ?: break
                residentSlots.remove(victim.key)
            }
            residentSlots[key] = SlotMeta(hits = 1, lastUsed = useTick)
            totalFrameLoads++
        }

        fun recordSlotHit(key: String, useTick: Long): Int {
            val meta = residentSlots[key] ?: return 0
            meta.hits++
            meta.lastUsed = useTick
            return meta.hits
        }
    }

    private class PendingNetRequest(
        val id: String,
        val requestKey: String,
        val owner: Message,
        val ownerId: String,
        val call: okhttp3.Call,
        val jar: PluginCookies?,
        val pluginId: String,
        val binary: Boolean,
        var timeoutTask: Runnable? = null,
    )

    private val bridgeRandom = SecureRandom()

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newFixedThreadPool(4)
    private val sharedConnectionPool = okhttp3.ConnectionPool()
    private val catalogDispatcher = okhttp3.Dispatcher().apply {
        maxRequests = 64
        maxRequestsPerHost = 32
    }
    private val playbackDispatcher = okhttp3.Dispatcher().apply {
        maxRequests = 32
        maxRequestsPerHost = 16
    }
    private val http = OkHttpClient.Builder()
        .connectionPool(sharedConnectionPool)
        .dispatcher(catalogDispatcher)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .dns(object : Dns {
            override fun lookup(hostname: String) =
                Dns.SYSTEM.lookup(hostname)
                    .filterNot { addr -> isBlockedPluginAddress(addr) }
                    .ifEmpty { throw java.net.UnknownHostException("目标地址不允许访问: $hostname") }
                    .sortedBy { if (it is Inet4Address) 0 else 1 }
        })
        .build()
    private val playbackHttp = http.newBuilder()
        .dispatcher(playbackDispatcher)
        .build()
    private val workers = mutableListOf<Worker>()
    private val queue = ArrayDeque<Message>()
    private var useSeq = 0L
    /* The host resolves the setting and sends it with every call; this process keeps its own
       copy because its SharedPreferences cache would not see the host's write. */
    private var workerCap = 3
    @Volatile private var captureConsoleEnabled = false
    @Volatile private var hostReplyMessenger: Messenger? = null
    private val cookieJars = ConcurrentHashMap<String, PluginCookies>()
    private val sources = object : LruCache<String, String>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: String) = value.length * 2
    }
    private val messenger = Messenger(Handler(Looper.getMainLooper()) { msg ->
        when (msg.what) {
            0 -> {
                hostReplyMessenger = msg.replyTo
                runCatching { msg.replyTo.send(Message.obtain(null, 0).apply { data = Bundle().apply { putInt("pid", Process.myPid()) } }) }
            }
            1 -> {
                val call = Message.obtain(msg)
                workerCap = call.data.getInt("workers", workerCap).coerceIn(1, MAX_WORKERS)
                captureConsoleEnabled = call.data.getBoolean("captureConsole", captureConsoleEnabled)
                if (call.data.getString("method") == "clearCookies") clearCookies(call)
                else { queue.addLast(call); dispatch() }
            }
            3 -> cancel(msg.data.getString("id") ?: "")
            4 -> captureConsoleEnabled = msg.data.getBoolean("captureConsole", false)
        }
        true
    })

    override fun onCreate() {
        super.onCreate()
        runCatching {
            android.webkit.CookieManager.getInstance().apply {
                setAcceptCookie(false)
                removeAllCookies(null)
            }
        }
        io.execute { cleanupStaleIpcReplies() }
    }

    override fun onBind(intent: Intent): IBinder = messenger.binder

    private fun cleanupStaleIpcReplies() {
        val cutoff = System.currentTimeMillis() - IPC_REPLY_STALE_MS
        runCatching {
            cacheDir.listFiles { file ->
                file.isFile && file.name.startsWith(IPC_REPLY_PREFIX) && file.name.endsWith(IPC_REPLY_SUFFIX)
            }?.forEach { file ->
                if (file.lastModified() < cutoff) file.delete()
            }
        }
    }

    private fun contextKeyFor(msg: Message): String? {
        val b = msg.data
        if (b.getString("method") == "describe") return null
        val pluginId = b.getString("pluginId").orEmpty()
        val hash = b.getString("sourceHash").orEmpty()
        if (pluginId.isBlank() || hash.isBlank()) return null
        val varsHash = PluginSources.digest((b.getString("variables") ?: "{}").toByteArray(Charsets.UTF_8))
        return "$pluginId:$hash:$varsHash"
    }

    private fun generateBridgeSecret(): String {
        val bytes = ByteArray(32)
        bridgeRandom.nextBytes(bytes)
        val hex = StringBuilder(64)
        for (b in bytes) {
            val v = b.toInt() and 0xff
            hex.append(HEX_DIGITS[v ushr 4]).append(HEX_DIGITS[v and 0x0f])
        }
        return hex.toString()
    }

    private fun maxSlotsForCap(): Int =
        if (workerCap <= 2) MAX_SLOTS_LOW_WORKERS else MAX_SLOTS_HIGH_WORKERS

    private fun cancelCallsOffMain(calls: List<okhttp3.Call>) {
        if (calls.isEmpty()) return
        val task = Runnable { calls.forEach { runCatching { it.cancel() } } }
        if (Looper.myLooper() != Looper.getMainLooper()) {
            task.run()
            return
        }
        try {
            io.execute(task)
        } catch (_: Throwable) {
            Thread(task, "prism-plugin-cancel").apply { isDaemon = true }.start()
        }
    }

    private fun cancelCallOffMain(call: okhttp3.Call) = cancelCallsOffMain(listOf(call))

    private fun cancelInFlightCalls(worker: Worker) {
        val pendingToCancel: List<PendingNetRequest>
        synchronized(worker.netLock) {
            worker.netGeneration++
            worker.inFlightNetCount = 0
            pendingToCancel = worker.pendingNetQueue.toList()
            worker.pendingNetQueue.clear()
        }
        val callsToCancel = ArrayList<okhttp3.Call>(pendingToCancel.size + worker.inFlightCalls.size)
        pendingToCancel.forEach { req ->
            req.timeoutTask?.let(main::removeCallbacks)
            callsToCancel.add(req.call)
        }
        callsToCancel.addAll(worker.inFlightCalls.values)
        worker.inFlightCalls.clear()
        worker.abortedRequests.clear()
        cancelCallsOffMain(callsToCancel)
    }

    private fun postNetComplete(worker: Worker, id: String, ownerId: String, result: JSONObject) {
        main.post {
            if (worker.current?.data?.getString("id") == ownerId) {
                worker.web.evaluateJavascript("PrismEngine.networkComplete(${JSONObject.quote(id)},$result)", null)
            }
        }
    }

    private fun notifyCookieCorruptionIfNeeded(worker: Worker, pluginId: String, jar: PluginCookies?) {
        if (jar == null || !jar.consumeCorruptionWarning()) return
        android.util.Log.w("PrismPlugin", "Reset corrupted cookie jar for plugin=$pluginId")
        val target = worker.current?.replyTo ?: hostReplyMessenger ?: return
        runCatching {
            target.send(Message.obtain(null, 4).apply {
                data = Bundle().apply {
                    putString("level", "WARN")
                    putString("pluginId", pluginId)
                    putString("message", "登录状态异常已自动清除，请重新登录")
                }
            })
        }
    }

    private fun releaseNetPermitAndDispatch(worker: Worker, generation: Long) {
        var nextReq: PendingNetRequest? = null
        var nextGen = generation
        val cancelledReqs = mutableListOf<PendingNetRequest>()
        synchronized(worker.netLock) {
            if (worker.netGeneration != generation) return
            if (worker.inFlightNetCount > 0) worker.inFlightNetCount--
            while (worker.pendingNetQueue.isNotEmpty() && worker.inFlightNetCount < MAX_WORKER_IN_FLIGHT_HTTP) {
                val candidate = worker.pendingNetQueue.removeFirst()
                if (worker.current !== candidate.owner || worker.abortedRequests.remove(candidate.requestKey)) {
                    cancelledReqs += candidate
                    continue
                }
                worker.inFlightNetCount++
                nextReq = candidate
                nextGen = worker.netGeneration
                break
            }
        }
        cancelledReqs.forEach { req ->
            req.timeoutTask?.let(main::removeCallbacks)
            postNetComplete(worker, req.id, req.ownerId, JSONObject().put("ok", false).put("error", "请求已取消"))
        }
        nextReq?.let { startNetCall(worker, it, nextGen) }
    }

    private fun startNetCall(worker: Worker, req: PendingNetRequest, generation: Long) {
        req.timeoutTask?.let(main::removeCallbacks)
        req.timeoutTask = null
        if (worker.abortedRequests.remove(req.requestKey) || worker.current !== req.owner) {
            postNetComplete(worker, req.id, req.ownerId, JSONObject().put("ok", false).put("error", "请求已取消"))
            releaseNetPermitAndDispatch(worker, generation)
            return
        }
        worker.inFlightCalls[req.requestKey] = req.call
        if (worker.abortedRequests.remove(req.requestKey) || worker.current !== req.owner) {
            worker.inFlightCalls.remove(req.requestKey, req.call)
            cancelCallOffMain(req.call)
            postNetComplete(worker, req.id, req.ownerId, JSONObject().put("ok", false).put("error", "请求已取消"))
            releaseNetPermitAndDispatch(worker, generation)
            return
        }
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        req.call.enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                if (!finished.compareAndSet(false, true)) return
                worker.inFlightCalls.remove(req.requestKey, call)
                val wasAborted = worker.abortedRequests.remove(req.requestKey)
                notifyCookieCorruptionIfNeeded(worker, req.pluginId, req.jar)
                releaseNetPermitAndDispatch(worker, generation)
                val errMsg = if (wasAborted) "请求已取消" else (clockSkewSslMessageOrNull(e) ?: e.message ?: "网络请求失败")
                postNetComplete(worker, req.id, req.ownerId, JSONObject().put("ok", false).put("error", errMsg))
            }

            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                if (!finished.compareAndSet(false, true)) {
                    response.close()
                    return
                }
                val result = try {
                    response.use { resp ->
                        val responseBody = resp.body ?: error("空响应")
                        require(responseBody.contentLength() <= MAX_BODY) { "响应过大" }
                        val bytes = responseBody.byteStream().use { stream ->
                            val output = java.io.ByteArrayOutputStream()
                            val buffer = ByteArray(8192)
                            while (true) {
                                val n = stream.read(buffer)
                                if (n < 0) break
                                require(output.size() + n <= MAX_BODY) { "响应过大" }
                                output.write(buffer, 0, n)
                            }
                            output.toByteArray()
                        }
                        require(bytes.size <= MAX_BODY) { "响应过大" }
                        val responseHeaders = JSONObject()
                        for (name in resp.headers.names()) {
                            val lowerName = name.lowercase(Locale.ROOT)
                            val values = resp.headers.values(name)
                            if (lowerName == "set-cookie") responseHeaders.put(lowerName, JSONArray(values))
                            else responseHeaders.put(lowerName, values.joinToString(", "))
                        }
                        val content = if (req.binary) {
                            android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                        } else {
                            val charset = runCatching { responseBody.contentType()?.charset(Charsets.UTF_8) }.getOrNull() ?: Charsets.UTF_8
                            String(bytes, charset)
                        }
                        /* response.request 是重定向之后的最后一次请求：手机分享出来的短链
                           （163cn.tv、c6.y.qq.com）只有在这里才能还原成带歌单 id 的真实地址。 */
                        JSONObject().put("ok", true).put("status", resp.code).put("statusText", resp.message)
                            .put("url", resp.request.url.toString())
                            .put("headers", responseHeaders).put("binary", req.binary).put("body", content)
                    }
                } catch (e: Exception) {
                    JSONObject().put("ok", false).put("error", clockSkewSslMessageOrNull(e) ?: e.message ?: "网络请求失败")
                } finally {
                    worker.inFlightCalls.remove(req.requestKey, call)
                    worker.abortedRequests.remove(req.requestKey)
                    notifyCookieCorruptionIfNeeded(worker, req.pluginId, req.jar)
                    releaseNetPermitAndDispatch(worker, generation)
                }
                postNetComplete(worker, req.id, req.ownerId, result)
            }
        })
    }

    private fun evictPluginFromWorker(worker: Worker, prefix: String, keepKey: String? = null) {
        if (prefix.isBlank()) return
        val hadSlot = worker.evictPrefix(prefix, keepKey = keepKey)
        if (!worker.ready) return
        val activeSamePlugin = worker.busy && (
            worker.matchesPrefix(worker.activeSlotKey, prefix) ||
                worker.preparing?.data?.getString("pluginId") == prefix
            )
        if (activeSamePlugin) {
            worker.pendingEvicts += (prefix to keepKey)
        } else if (hadSlot) {
            worker.web.evaluateJavascript(
                "PrismEngine.evict(${JSONObject.quote(prefix)},${keepKey?.let(JSONObject::quote) ?: "null"})",
                null,
            )
        }
    }

    private fun flushPendingEvicts(worker: Worker) {
        if (worker.pendingEvicts.isEmpty()) return
        val queuedEvicts = worker.pendingEvicts.toList()
        worker.pendingEvicts.clear()
        if (worker.ready) {
            queuedEvicts.forEach { (prefix, keepKey) ->
                worker.evictPrefix(prefix, keepKey = keepKey)
                worker.web.evaluateJavascript(
                    "PrismEngine.evict(${JSONObject.quote(prefix)},${keepKey?.let(JSONObject::quote) ?: "null"})",
                    null,
                )
            }
        }
    }

    private fun dispatch() {
        /* Lowering the setting releases idle sandboxes; busy ones finish their call first. */
        while (workers.size > workerCap) {
            val idle = workers.filter { !it.busy }.minByOrNull { it.lastUsedAt } ?: break
            workers.remove(idle)
            disarmWatchdog(idle)
            idle.ready = false
            cancelInFlightCalls(idle)
            idle.web.destroy()
        }
        while (queue.isNotEmpty()) {
            val next = queue.first()
            val nextKey = contextKeyFor(next)
            // 1. Exact resident slot hit on an idle ready worker, or a fresh idle empty worker
            //    so a single cold-start call or describe does not serially boot all workerCap WebViews.
            val preferred = (if (nextKey != null) {
                workers.firstOrNull { it.ready && !it.busy && it.hasResident(nextKey) }
            } else null) ?: workers.firstOrNull { it.ready && !it.busy && it.residentSlots.isEmpty() }
            if (preferred != null) {
                start(preferred, queue.removeFirst(), nextKey)
                continue
            }
            // 2. Grow pool on demand up to workerCap before sharing workers across plugins.
            val bootingEmpty = workers.count { !it.ready && !it.busy && it.residentSlots.isEmpty() }
            if (workers.size < workerCap && bootingEmpty < queue.size) {
                if (createWorker()) return
                if (workers.isEmpty()) {
                    failQueuedCalls(WEBVIEW_UNAVAILABLE_ERROR)
                    return
                }
            }
            // 3. Load into an isolated child-iframe slot inside the least-loaded ready worker
            //    without reloading plugin-host.html or re-parsing plugin-runtime.js.
            val candidate = workers
                .filter { it.ready && !it.busy }
                .minWithOrNull(
                    compareBy<Worker> { w -> w.residentSlots.values.count { it.hits >= 2 } }
                        .thenBy { it.residentSlots.size }
                        .thenBy { it.lastUsedAt },
                ) ?: return
            start(candidate, queue.removeFirst(), nextKey)
        }
    }

    private fun failQueuedCalls(message: String) {
        val error = JSONObject().put("ok", false).put("error", message).toString()
        while (queue.isNotEmpty()) reply(queue.removeFirst(), error)
    }

    private fun createWorker(): Boolean {
        val worker = Worker()
        var created: WebView? = null
        val web = try {
            WebView(this).also { created = it }.apply {
                settings.javaScriptEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.blockNetworkLoads = true
                settings.domStorageEnabled = false
                addJavascriptInterface(Bridge(worker), "PrismBridge")
                webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
                        if (!captureConsoleEnabled) return false
                        val level = when (consoleMessage.messageLevel()) {
                            ConsoleMessage.MessageLevel.WARNING -> "WARN"
                            ConsoleMessage.MessageLevel.ERROR -> "ERROR"
                            else -> return false
                        }
                        val text = consoleMessage.message().orEmpty()
                            .replace(Regex("[\\r\\n\\t]+"), " ")
                            .trim()
                            .take(200)
                        if (text.isEmpty()) return false
                        val target = worker.current?.replyTo ?: hostReplyMessenger ?: return false
                        val pluginId = worker.pluginId
                        runCatching {
                            target.send(Message.obtain(null, 4).apply {
                                data = Bundle().apply {
                                    putString("level", level)
                                    putString("pluginId", pluginId)
                                    putString("message", text)
                                }
                            })
                        }
                        return true
                    }
                }
                webViewClient = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) RecoveringClient(worker) else WorkClient(worker)
            }
        } catch (t: Throwable) {
            runCatching { created?.destroy() }
            android.util.Log.e("PrismPlugin", "Failed to create plugin WebView worker", t)
            return false
        }
        worker.web = web
        workers += worker
        loadSandbox(worker)
        return true
    }

    /* The renderer is a separate process, and a TV kills it under memory pressure. Nothing in a
       dead WebView ever completes, so a call would sit until the 35s budget and the worker would
       keep advertising itself as ready. Recycle instead, and let the host see a retryable error. */
    private fun loadSandbox(worker: Worker) {
        worker.ready = false
        worker.pluginId = ""
        val secret = generateBridgeSecret()
        worker.bridgeSecret = secret
        worker.bridgeSecretBytes = secret.toByteArray(Charsets.UTF_8)
        worker.residentSlots.clear()
        worker.pendingEvicts.clear()
        worker.activeSlotKey = null
        worker.pendingLoadedContextKey = null
        worker.activeTransientAnonKey = null
        worker.totalFrameLoads = 0
        cancelInFlightCalls(worker)
        worker.web.stopLoading()
        // Advance loadSeq and arm watchdog before loadUrl so onPageStarted records the new
        // navigation generation and stale stopLoading() callbacks from the old document are ignored.
        armWatchdog(worker)
        worker.web.loadUrl(HOST)
    }

    private fun disarmWatchdog(worker: Worker) {
        worker.watchdog?.let(main::removeCallbacks)
        worker.watchdog = null
    }

    private fun armWatchdog(worker: Worker) {
        disarmWatchdog(worker)
        val seq = ++worker.loadSeq
        val task = Runnable {
            worker.watchdog = null
            if (worker.loadSeq == seq && workers.contains(worker) && !worker.ready) {
                recycle(worker, "插件沙箱未能启动，已重试")
            }
        }
        worker.watchdog = task
        main.postDelayed(task, SANDBOX_STARTUP_TIMEOUT)
    }

    /** Drop one sandbox, fail whatever it was running, and optionally let dispatch() build a fresh one. */
    private fun recycle(worker: Worker, message: String, respawn: Boolean = true) {
        if (!workers.remove(worker)) return
        disarmWatchdog(worker)
        worker.ready = false
        worker.bridgeSecret = ""
        worker.bridgeSecretBytes = ByteArray(0)
        worker.residentSlots.clear()
        worker.pendingEvicts.clear()
        worker.activeSlotKey = null
        worker.pendingLoadedContextKey = null
        worker.activeTransientAnonKey = null
        val stranded = listOfNotNull(worker.current, worker.preparing)
        worker.current = null
        worker.preparing = null
        cancelInFlightCalls(worker)
        runCatching { worker.web.destroy() }
        val error = JSONObject().put("ok", false).put("error", message).toString()
        stranded.forEach { reply(it, error) }
        if (respawn) dispatch()
    }

    private open inner class WorkClient(protected val worker: Worker) : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
            !(!request.isForMainFrame && request.url?.toString() == SLOT_HOST)

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
            val path = request.url.toString()
            val asset = when (path) {
                HOST -> "plugin-host.html"
                HOST_SCRIPT -> "plugin-host.js"
                SLOT_HOST -> "plugin-slot.html"
                SLOT_SCRIPT -> "plugin-runtime.js"
                else -> null
            }
            return if (asset != null) WebResourceResponse(if (asset.endsWith(".js")) "text/javascript" else "text/html", "UTF-8", assets.open(asset))
            else WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
            if (url == HOST) {
                worker.pageStartedSeq = worker.loadSeq
            }
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (url != HOST || worker.ready) return
            val expectedSeq = worker.loadSeq
            if (worker.pageStartedSeq != expectedSeq || worker.initDispatchedSeq == expectedSeq) return
            worker.initDispatchedSeq = expectedSeq
            val secretQuoted = JSONObject.quote(worker.bridgeSecret)
            view.evaluateJavascript(
                "typeof PrismEngine === 'object' && typeof PrismEngine.initHost === 'function' && PrismEngine.initHost($secretQuoted)",
            ) { initialized ->
                if (!workers.contains(worker) || worker.loadSeq != expectedSeq || worker.ready) return@evaluateJavascript
                if (initialized == "true") {
                    disarmWatchdog(worker)
                    worker.ready = true
                    dispatch()
                } else {
                    // A missing/old WebView must give a useful error rather than a 35s timeout.
                    recycle(worker, WEBVIEW_UNAVAILABLE_ERROR, respawn = false)
                    if (workers.isEmpty()) failQueuedCalls(WEBVIEW_UNAVAILABLE_ERROR)
                    else dispatch()
                }
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private inner class RecoveringClient(worker: Worker) : WorkClient(worker) {
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            recycle(worker, "插件沙箱被系统回收，正在重建，请重试")
            return true
        }
    }

    private fun start(worker: Worker, msg: Message, nextKey: String?) {
        val b = msg.data
        val method = b.getString("method") ?: "describe"
        val hash = b.getString("sourceHash").orEmpty()
        worker.lastUsedAt = ++useSeq
        // Resident fast path: same plugin + script hash + variables hash already compiled in an opaque child-frame slot.
        if (method != "describe" && nextKey != null && worker.hasResident(nextKey)) {
            worker.pluginId = b.getString("pluginId") ?: ""
            worker.activeSlotKey = nextKey
            worker.pendingLoadedContextKey = null
            worker.activeTransientAnonKey = null
            worker.abortedRequests.clear()
            val args = b.getString("args") ?: "[]"
            val id = JSONObject.quote(b.getString("id") ?: "")
            val quotedKey = JSONObject.quote(nextKey)
            val tokenQuoted = JSONObject.quote(worker.bridgeSecret)
            val js = """(function(){try{PrismEngine.invoke($id,$quotedKey,${JSONObject.quote(method)},$args);}catch(e){PrismBridge.result($id,JSON.stringify({ok:false,error:String(e&&e.message||e),__hostToken:$tokenQuoted}));}})();"""
            worker.current = msg
            worker.web.evaluateJavascript(js, null)
            return
        }
        worker.preparing = msg
        io.execute {
            val source = runCatching {
                synchronized(sources) {
                    sources.get(hash) ?: JSONObject.quote(PluginSources.read(this, hash)).also {
                        sources.put(hash, it)
                    }
                }
            }
            main.post {
                if (worker.preparing !== msg) return@post
                worker.preparing = null
                if (source.isFailure) {
                    flushPendingEvicts(worker)
                    reply(msg, JSONObject().put("ok", false).put("error", source.exceptionOrNull()?.message ?: "插件源码读取失败").toString())
                    dispatch()
                    return@post
                }
                val rawPluginId = b.getString("pluginId").orEmpty()
                val variables = b.getString("variables") ?: "{}"
                val args = b.getString("args") ?: "[]"
                val id = JSONObject.quote(b.getString("id") ?: "")
                val tokenQuoted = JSONObject.quote(worker.bridgeSecret)
                val maxSlots = maxSlotsForCap()
                val js = if (method == "describe") {
                    if (rawPluginId.isNotBlank()) {
                        workers.forEach { evictPluginFromWorker(it, rawPluginId) }
                    }
                    worker.pluginId = ""
                    worker.activeSlotKey = null
                    worker.pendingLoadedContextKey = null
                    worker.activeTransientAnonKey = null
                    worker.abortedRequests.clear()
                    """(function(){try{PrismEngine.describe($id,${source.getOrThrow()},$variables,${JSONObject.quote(BuildConfig.VERSION_NAME)});}catch(e){PrismBridge.result($id,JSON.stringify({ok:false,error:String(e&&e.message||e),__loadFailed:true,__hostToken:$tokenQuoted}));}})();"""
                } else {
                    if (rawPluginId.isNotBlank()) {
                        worker.evictPrefix(rawPluginId)
                        workers.forEach { other ->
                            if (other !== worker) {
                                evictPluginFromWorker(other, rawPluginId, keepKey = nextKey)
                            }
                        }
                    }
                    val isTransient = nextKey == null
                    val effectiveSlot = nextKey ?: "__anon__:${b.getString("id").orEmpty()}"
                    val plannedEvict = if (!isTransient) worker.planEvictionVictim(effectiveSlot, maxSlots) else null
                    if (plannedEvict != null) worker.residentSlots.remove(plannedEvict)
                    worker.pluginId = rawPluginId
                    worker.activeSlotKey = effectiveSlot
                    worker.pendingLoadedContextKey = nextKey
                    worker.pendingMaxSlots = maxSlots
                    worker.activeTransientAnonKey = if (isTransient) effectiveSlot else null
                    worker.abortedRequests.clear()
                    val quotedSlot = JSONObject.quote(effectiveSlot)
                    val quotedEvict = plannedEvict?.let(JSONObject::quote) ?: "null"
                    """(function(){try{PrismEngine.loadAndInvoke($id,$quotedSlot,${source.getOrThrow()},$variables,${JSONObject.quote(BuildConfig.VERSION_NAME)},${JSONObject.quote(method)},$args,$maxSlots,$quotedEvict,$isTransient);}catch(e){PrismBridge.result($id,JSON.stringify({ok:false,error:String(e&&e.message||e),__loadFailed:true,__hostToken:$tokenQuoted}));}})();"""
                }
                worker.current = msg
                worker.web.evaluateJavascript(js, null)
            }
        }
    }

    private fun reply(msg: Message, value: String, loadFailed: Boolean = false) {
        val callId = msg.data.getString("id")
        val replyTo = msg.replyTo ?: return
        val safeValue = if (value.length > MAX_REPLY_CHARS) {
            JSONObject().put("ok", false).put("error", "插件返回数据过大").toString()
        } else value
        if (safeValue.length > IPC_SPILL_THRESHOLD_CHARS) {
            io.execute {
                val file = File(cacheDir, "$IPC_REPLY_PREFIX${UUID.randomUUID()}$IPC_REPLY_SUFFIX")
                var spilled: File? = null
                val response = try {
                    file.writeText(safeValue, Charsets.UTF_8)
                    spilled = file
                    Message.obtain(null, 2).apply {
                        data = Bundle().apply {
                            putString("id", callId)
                            putString("resultFile", file.absolutePath)
                            putBoolean("loadFailed", loadFailed)
                            putInt("pid", Process.myPid())
                        }
                    }
                } catch (e: Exception) {
                    runCatching { file.delete() }
                    Message.obtain(null, 2).apply {
                        data = Bundle().apply {
                            putString("id", callId)
                            putString("result", JSONObject().put("ok", false).put("error", "插件返回数据写入失败：${e.message ?: "未知错误"}").toString())
                            putBoolean("loadFailed", loadFailed)
                            putInt("pid", Process.myPid())
                        }
                    }
                }
                sendReply(replyTo, callId, response, spilled)
            }
        } else {
            val response = Message.obtain(null, 2).apply {
                data = Bundle().apply {
                    putString("id", callId)
                    putString("result", safeValue)
                    putBoolean("loadFailed", loadFailed)
                    putInt("pid", Process.myPid())
                }
            }
            sendReply(replyTo, callId, response, null)
        }
    }

    private fun sendReply(replyTo: Messenger, callId: String?, response: Message, spilledFile: File?) {
        try {
            replyTo.send(response)
        } catch (_: TransactionTooLargeException) {
            spilledFile?.let { runCatching { it.delete() } }
            val fallback = Message.obtain(null, 2).apply {
                data = Bundle().apply {
                    putString("id", callId)
                    putString("result", JSONObject().put("ok", false).put("error", "插件返回数据过大").toString())
                    putInt("pid", Process.myPid())
                }
            }
            runCatching { replyTo.send(fallback) }
        } catch (_: Exception) {
            spilledFile?.let { runCatching { it.delete() } }
        }
    }

    private fun clearCookies(msg: Message) {
        val pluginId = msg.data.getString("pluginId") ?: ""
        val result = runCatching {
            require(pluginId.isNotBlank()) { "未选择插件" }
            cookieJars.getOrPut(pluginId) { PluginCookies(this, pluginId) }.retire()
            val stale = queue.filter { it.data.getString("pluginId") == pluginId } +
                workers.mapNotNull { it.current ?: it.preparing }.filter { it.data.getString("pluginId") == pluginId }
            val error = JSONObject().put("ok", false).put("error", "音源配置已重置，请重试").toString()
            stale.forEach {
                cancel(it.data.getString("id") ?: "")
                reply(it, error)
            }
            /* Evict this plugin's child-frame slot from all workers so no timers or captured
               credential references survive a logout/reset, while keeping other resident plugins warm. */
            workers.forEach { evictPluginFromWorker(it, pluginId) }
            cookieJars[pluginId] = PluginCookies(this, pluginId)
            dispatch()
        }.fold(
            onSuccess = { JSONObject().put("ok", true).put("value", true) },
            onFailure = { JSONObject().put("ok", false).put("error", it.message ?: "清除失败") },
        )
        reply(msg, result.toString())
    }

    /** Calls still queued or reading source are dropped without touching any warm sandbox.
     *  Once JS has started, cancellation always reloads the sandbox so no dangling timers
     *  or promises can leak into the next call. */
    private fun cancel(id: String) {
        if (id.isEmpty()) return
        if (queue.removeAll { it.data.getString("id") == id }) return
        val preparingWorker = workers.firstOrNull { it.preparing?.data?.getString("id") == id }
        if (preparingWorker != null) {
            preparingWorker.preparing = null
            flushPendingEvicts(preparingWorker)
            dispatch()
            return
        }
        val worker = workers.firstOrNull { it.current?.data?.getString("id") == id } ?: return
        worker.current = null
        worker.activeSlotKey = null
        worker.pendingLoadedContextKey = null
        worker.activeTransientAnonKey = null
        worker.pendingEvicts.clear()
        loadSandbox(worker)
        dispatch()
    }

    private inner class Bridge(private val worker: Worker) {
        private fun isAuthorizedToken(provided: String?): Boolean {
            val expected = worker.bridgeSecretBytes
            if (provided.isNullOrEmpty() || expected.isEmpty()) return false
            return MessageDigest.isEqual(expected, provided.toByteArray(Charsets.UTF_8))
        }

        private fun unwrapAuthorizedResult(raw: String): Triple<String, Boolean, Boolean>? {
            if (raw.startsWith(TOKEN_JSON_PREFIX) &&
                raw.length > TOKEN_JSON_PREFIX.length + 66 &&
                raw[TOKEN_JSON_PREFIX.length + 64] == '"' &&
                raw[TOKEN_JSON_PREFIX.length + 65] == ','
            ) {
                val candidate = raw.substring(TOKEN_JSON_PREFIX.length, TOKEN_JSON_PREFIX.length + 64)
                if (!isAuthorizedToken(candidate)) return null
                var unwrapped = "{" + raw.substring(TOKEN_JSON_PREFIX.length + 66)
                var loadFailed = false
                var needReload = false
                if (unwrapped.startsWith("{\"ok\":false") &&
                    (unwrapped.contains("\"__loadFailed\":true") || unwrapped.contains("\"__needReload\":true"))
                ) {
                    runCatching {
                        val parsed = JSONObject(unwrapped)
                        loadFailed = parsed.optBoolean("__loadFailed", false)
                        needReload = parsed.optBoolean("__needReload", false)
                        if (loadFailed || needReload) {
                            parsed.remove("__loadFailed")
                            parsed.remove("__needReload")
                            unwrapped = parsed.toString()
                        }
                    }
                }
                return Triple(unwrapped, loadFailed, needReload)
            }
            val parsed = runCatching { JSONObject(raw) }.getOrNull() ?: return null
            if (!isAuthorizedToken(parsed.optString("__hostToken", ""))) return null
            parsed.remove("__hostToken")
            val loadFailed = parsed.optBoolean("__loadFailed", false)
            val needReload = parsed.optBoolean("__needReload", false)
            if (loadFailed) parsed.remove("__loadFailed")
            if (needReload) parsed.remove("__needReload")
            return Triple(parsed.toString(), loadFailed, needReload)
        }

        @JavascriptInterface fun result(id: String, value: String) {
            val authorized = unwrapAuthorizedResult(value) ?: return
            val (sanitizedValue, loadFailed, needReload) = authorized
            main.post {
                val msg = worker.current ?: return@post
                if (msg.data.getString("id") != id) return@post
                if (needReload && !msg.data.getBoolean("_reloadedOnce", false)) {
                    msg.data.putBoolean("_reloadedOnce", true)
                    val missedKey = worker.activeSlotKey
                    worker.current = null
                    worker.activeSlotKey = null
                    worker.pendingLoadedContextKey = null
                    worker.activeTransientAnonKey = null
                    if (missedKey != null) {
                        worker.residentSlots.remove(missedKey)
                    } else {
                        loadSandbox(worker)
                    }
                    flushPendingEvicts(worker)
                    queue.addFirst(msg)
                    dispatch()
                    return@post
                }
                val activeKey = worker.activeSlotKey
                val pendingKey = worker.pendingLoadedContextKey
                val anonKey = worker.activeTransientAnonKey
                worker.activeSlotKey = null
                worker.pendingLoadedContextKey = null
                worker.activeTransientAnonKey = null
                worker.current = null
                cancelInFlightCalls(worker)
                if (anonKey != null && worker.ready) {
                    worker.web.evaluateJavascript("PrismEngine.evict(${JSONObject.quote(anonKey)},null)", null)
                }
                if (loadFailed) {
                    if (activeKey != null) worker.residentSlots.remove(activeKey)
                    flushPendingEvicts(worker)
                    reply(msg, sanitizedValue, loadFailed = true)
                    dispatch()
                    return@post
                }
                var shouldResetWorker = false
                if (pendingKey != null) {
                    worker.recordSlotLoad(pendingKey, worker.lastUsedAt, worker.pendingMaxSlots)
                    shouldResetWorker = worker.totalFrameLoads >= MAX_WORKER_FRAME_LOADS
                } else if (activeKey != null && worker.hasResident(activeKey)) {
                    val hits = worker.recordSlotHit(activeKey, worker.lastUsedAt)
                    if (hits >= MAX_RESIDENT_REUSES) {
                        worker.residentSlots.remove(activeKey)
                        if (worker.ready) {
                            worker.web.evaluateJavascript("PrismEngine.evict(${JSONObject.quote(activeKey)},null)", null)
                        }
                    }
                }
                flushPendingEvicts(worker)
                reply(msg, sanitizedValue)
                if (shouldResetWorker) {
                    loadSandbox(worker)
                }
                dispatch()
            }
        }

        @JavascriptInterface fun abortRequest(id: String) {
            val sep = id.indexOf(':')
            if (sep <= 0) return
            val token = id.substring(0, sep)
            val hostNetId = id.substring(sep + 1)
            if (hostNetId.isEmpty() || !isAuthorizedToken(token)) return
            val ownerId = worker.current?.data?.getString("id") ?: return
            val requestKey = "$ownerId:$hostNetId"
            var queuedAborted: PendingNetRequest? = null
            synchronized(worker.netLock) {
                val iter = worker.pendingNetQueue.iterator()
                while (iter.hasNext()) {
                    val candidate = iter.next()
                    if (candidate.requestKey == requestKey) {
                        iter.remove()
                        queuedAborted = candidate
                        break
                    }
                }
            }
            queuedAborted?.let { req ->
                req.timeoutTask?.let(main::removeCallbacks)
                cancelCallOffMain(req.call)
                postNetComplete(worker, req.id, req.ownerId, JSONObject().put("ok", false).put("error", "请求已取消"))
                return
            }
            worker.abortedRequests.add(requestKey)
            worker.inFlightCalls.remove(requestKey)?.let(::cancelCallOffMain)
        }

        @JavascriptInterface fun request(id: String, data: String) {
            val o = runCatching { JSONObject(data) }.getOrNull() ?: return
            if (!isAuthorizedToken(o.optString("__hostToken", ""))) return
            o.remove("__hostToken")
            val owner = worker.current ?: return
            val ownerId = owner.data.getString("id") ?: return
            val ownerMethod = owner.data.getString("method") ?: ""
            if (ownerMethod == "describe") {
                val blocked = JSONObject().put("ok", false).put("error", "插件预检阶段禁止发起网络请求")
                postNetComplete(worker, id, ownerId, blocked)
                return
            }
            val requestKey = "$ownerId:$id"
            val pluginId = worker.pluginId
            val pluginJar = if (pluginId.isBlank()) null else {
                cookieJars.getOrPut(pluginId) { PluginCookies(this@PluginService, pluginId) }
            }
            val jar: CookieJar = pluginJar ?: CookieJar.NO_COOKIES
            if (worker.current !== owner) return
            val pendingReq = try {
                val url = o.getString("url")
                val method = o.optString("method", "get").uppercase()
                require(method in setOf("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE")) { "不支持的 HTTP 方法" }
                val builder = Request.Builder().url(url)
                val headers = o.optJSONObject("headers") ?: JSONObject()
                for (key in headers.keys()) {
                    val value = headers.opt(key)
                    if (value is String || value is Number) builder.header(key, value.toString())
                }
                val body = if (o.isNull("body")) "" else o.optString("body", "")
                require(body.toByteArray(Charsets.UTF_8).size <= MAX_BODY) { "请求体过大" }
                val requestBody = if (method == "GET" || method == "HEAD") null else body.toRequestBody(headers.optString("Content-Type").toMediaTypeOrNull())
                builder.method(method, requestBody)
                val request = builder.build()
                val explicitCookie = request.header("Cookie")
                val requestOrigin = request.url
                val followRedirects = o.optBoolean("followRedirects", true)
                val baseHttp = if (ownerMethod in PLAYBACK_METHODS) playbackHttp else http
                val client = baseHttp.newBuilder()
                    .followRedirects(followRedirects)
                    .followSslRedirects(followRedirects)
                    .cookieJar(jar)
                    .addNetworkInterceptor { chain ->
                        val next = chain.request()
                        val remoteAddress = chain.connection()?.route()?.socketAddress?.address
                        if (remoteAddress != null && isBlockedPluginAddress(remoteAddress)) {
                            throw java.io.IOException("目标地址不允许访问: ${next.url.host}")
                        }
                        val sameOrigin = next.url.scheme == requestOrigin.scheme && next.url.host == requestOrigin.host && next.url.port == requestOrigin.port
                        val safeRequest = when {
                            explicitCookie != null && sameOrigin -> {
                                val mergedCookie = mergePluginCookieHeader(jar.loadForRequest(next.url), explicitCookie)
                                next.newBuilder().header("Cookie", mergedCookie).build()
                            }
                            explicitCookie != null -> next.newBuilder().removeHeader("Cookie").build()
                            else -> next
                        }
                        chain.proceed(safeRequest)
                    }.build()
                val created = client.newCall(request)
                val timeout = o.optLong("timeout", 15000).coerceIn(1000, 30000)
                created.timeout().timeout(timeout, TimeUnit.MILLISECONDS)
                PendingNetRequest(
                    id = id,
                    requestKey = requestKey,
                    owner = owner,
                    ownerId = ownerId,
                    call = created,
                    jar = pluginJar,
                    pluginId = pluginId,
                    binary = o.optString("responseType") == "arraybuffer",
                )
            } catch (e: Exception) {
                postNetComplete(
                    worker,
                    id,
                    ownerId,
                    JSONObject().put("ok", false).put("error", clockSkewSslMessageOrNull(e) ?: e.message ?: "网络请求失败"),
                )
                return
            }

            var startNowGeneration: Long? = null
            var rejectMessage: String? = null
            synchronized(worker.netLock) {
                if (worker.abortedRequests.remove(requestKey) || worker.current !== owner) {
                    rejectMessage = "请求已取消"
                } else if (worker.inFlightNetCount < MAX_WORKER_IN_FLIGHT_HTTP) {
                    worker.inFlightNetCount++
                    startNowGeneration = worker.netGeneration
                } else if (worker.pendingNetQueue.size < MAX_WORKER_PENDING_HTTP) {
                    val waitGeneration = worker.netGeneration
                    val timeoutTask = Runnable {
                        val removed = synchronized(worker.netLock) {
                            worker.netGeneration == waitGeneration && worker.pendingNetQueue.remove(pendingReq)
                        }
                        if (removed) {
                            cancelCallOffMain(pendingReq.call)
                            postNetComplete(worker, id, ownerId, JSONObject().put("ok", false).put("error", "插件并发网络请求过多"))
                        }
                    }
                    pendingReq.timeoutTask = timeoutTask
                    worker.pendingNetQueue.addLast(pendingReq)
                    main.postDelayed(timeoutTask, PERMIT_WAIT_TIMEOUT_MS)
                } else {
                    rejectMessage = "插件并发网络请求过多"
                }
            }
            rejectMessage?.let { msg ->
                cancelCallOffMain(pendingReq.call)
                postNetComplete(worker, id, ownerId, JSONObject().put("ok", false).put("error", msg))
                return
            }
            startNowGeneration?.let { gen ->
                startNetCall(worker, pendingReq, gen)
            }
        }

        @JavascriptInterface fun cookies(action: String, data: String): String = try {
            val input = JSONObject(data)
            if (!isAuthorizedToken(input.optString("__hostToken", ""))) error("无权访问宿主桥接接口")
            input.remove("__hostToken")
            val owner = worker.current ?: error("插件调用已结束")
            val pluginId = worker.pluginId
            require(pluginId.isNotBlank()) { "未选择插件" }
            val jar = cookieJars.getOrPut(pluginId) { PluginCookies(this@PluginService, pluginId) }
            check(worker.current === owner) { "插件调用已结束" }
            val value: Any = when (action) {
                "clearAll" -> { jar.clear(); true }
                "get" -> {
                    val url = input.getString("url").toHttpUrl()
                    val result = JSONObject()
                    jar.loadForRequest(url).forEach { cookie ->
                        result.put(cookie.name, JSONObject().put("name", cookie.name).put("value", cookie.value)
                            .put("domain", cookie.domain).put("path", cookie.path).put("secure", cookie.secure).put("httpOnly", cookie.httpOnly))
                    }
                    result
                }
                "setFromResponse" -> {
                    val url = input.getString("url").toHttpUrl()
                    val header = input.getString("value")
                    require(header.length <= 4096) { "Cookie 过长" }
                    val cookie = Cookie.parse(url, header) ?: error("Cookie 无效")
                    jar.saveFromResponse(url, listOf(cookie)); true
                }
                "set" -> {
                    val url = input.getString("url").toHttpUrl()
                    val item = input.getJSONObject("cookie")
                    val domain = item.optString("domain")
                    val builder = Cookie.Builder().name(item.getString("name")).value(item.getString("value"))
                        .path(item.optString("path", "/").ifBlank { "/" })
                    if (domain.isBlank()) builder.hostOnlyDomain(url.host) else {
                        val probe = requireNotNull(Cookie.parse(url, "prism_probe=1; Domain=$domain")) { "Cookie 域名无效" }
                        builder.domain(probe.domain)
                    }
                    if (item.optBoolean("secure")) builder.secure()
                    if (item.optBoolean("httpOnly")) builder.httpOnly()
                    val expires = item.optString("expires")
                    if (expires.isNotBlank()) {
                        val patterns = listOf("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", "yyyy-MM-dd'T'HH:mm:ssXXX")
                        val date = patterns.firstNotNullOfOrNull { pattern -> runCatching {
                            SimpleDateFormat(pattern, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC"); isLenient = false }.parse(expires)
                        }.getOrNull() } ?: error("Cookie 过期时间无效")
                        builder.expiresAt(date.time)
                    }
                    jar.saveFromResponse(url, listOf(builder.build())); true
                }
                else -> error("不支持的 Cookie 操作")
            }
            notifyCookieCorruptionIfNeeded(worker, pluginId, jar)
            JSONObject().put("ok", true).put("value", value).toString()
        } catch (e: Exception) { JSONObject().put("ok", false).put("error", e.message ?: "Cookie 操作失败").toString() }
    }

    override fun onDestroy() {
        workers.forEach {
            disarmWatchdog(it)
            cancelInFlightCalls(it)
            it.current = null; it.preparing = null; it.ready = false; it.web.destroy()
        }
        workers.clear()
        io.shutdownNow()
        catalogDispatcher.executorService.shutdownNow()
        playbackDispatcher.executorService.shutdownNow()
        sources.evictAll()
        val pool = sharedConnectionPool
        Thread({ runCatching { pool.evictAll() } }, "prism-plugin-pool-evict").apply { isDaemon = true }.start()
        super.onDestroy()
    }

    companion object {
        private const val MAX_WORKER_IN_FLIGHT_HTTP = 8
        private const val MAX_WORKER_PENDING_HTTP = 64
        private const val PERMIT_WAIT_TIMEOUT_MS = 30_000L
        private val PLAYBACK_METHODS = setOf(
            "getMediaSource",
            "getMvSource",
            "getLyric",
            "getLoginSession",
            "pollLoginStatus",
        )
        private const val MAX_BODY = 4 * 1024 * 1024
        private const val MAX_REPLY_CHARS = 2 * 1024 * 1024
        private const val IPC_SPILL_THRESHOLD_CHARS = 128 * 1024
        private const val IPC_REPLY_PREFIX = "ipc_reply_"
        private const val IPC_REPLY_SUFFIX = ".json"
        private const val IPC_REPLY_STALE_MS = 5 * 60 * 1000L
        private const val MAX_WORKERS = 4
        private const val MAX_SLOTS_LOW_WORKERS = 8
        private const val MAX_SLOTS_HIGH_WORKERS = 6
        private const val MAX_RESIDENT_REUSES = 64
        private const val MAX_WORKER_FRAME_LOADS = 128
        private const val HOST = "https://prism.invalid/plugin-host.html"
        private const val HOST_SCRIPT = "https://prism.invalid/plugin-host.js"
        private const val SLOT_HOST = "https://prism.invalid/plugin-slot.html"
        private const val SLOT_SCRIPT = "https://prism.invalid/plugin-runtime.js"
        private const val TOKEN_JSON_PREFIX = "{\"__hostToken\":\""
        private val HEX_DIGITS = "0123456789abcdef".toCharArray()
        /* Generous: this only fires when the sandbox never reached onPageFinished at all. */
        private const val SANDBOX_STARTUP_TIMEOUT = 10_000L
        private const val WEBVIEW_UNAVAILABLE_ERROR =
            "插件运行环境无法启动，请启用或更新 Android System WebView 后重试"

        internal fun isBlockedPluginAddress(
            address: java.net.InetAddress,
            allowLoopback: Boolean = BuildConfig.DEBUG,
        ): Boolean = address.isAnyLocalAddress ||
            address.isLinkLocalAddress ||
            (!allowLoopback && address.isLoopbackAddress)
    }
}
