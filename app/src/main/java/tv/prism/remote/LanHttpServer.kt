package tv.prism.remote

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import tv.prism.BuildConfig
import tv.prism.library.MusicFreeBackup
import tv.prism.sources.MusicPlatform
import tv.prism.sources.isCredentialKey
import tv.prism.ui.widgets.platformBadgePng

/**
 * A short lived, token protected page on the LAN.
 *
 * Two modes share one server: a one-shot form (plugin configuration, which still needs a
 * keyboard) and a live remote panel. The remote panel polls [snapshot] and posts commands to
 * [command]; both are marshalled to the main thread because they touch playback and Compose state.
 */
class PhoneInput(
    private val context: Context,
    private val fields: List<Pair<String, String>> = emptyList(),
    private val snapshot: ((clientId: String) -> String)? = null,
    private val snapshotEncoder: ((clientId: String) -> (() -> String))? = null,
    private val command: (suspend (clientId: String, String) -> String)? = null,
    private val initialValues: Map<String, String> = emptyMap(),
    private val formTitle: String = "填写配置",
    private val formMessage: String = "留空的配置项不修改。填写后回到电视确认并保存。",
    private val theme: String = "gold",
    private val allowRepeatSubmit: Boolean = false,
    private val onClientActivity: ((clientId: String, kind: String) -> Unit)? = null,
    private val importMusicFree: (suspend (clientId: String, String) -> PhoneHttpResponse)? = null,
    private val restoreBackup: (suspend (clientId: String, String) -> PhoneHttpResponse)? = null,
    private val diagnostics: (suspend () -> String)? = null,
    private val isPartyMode: () -> Boolean = { false },
    private val allowLoopbackFallback: Boolean = false,
    private val submit: (Map<String, String>) -> Unit = {},
) : AutoCloseable {
    init { require(fields.size <= 30) { "扫码输入最多支持 30 个字段" } }
    private val lanAddress = resolveLanIpv4Address(context)
    internal val loopbackOnly: Boolean = lanAddress == null && allowLoopbackFallback
    private val address = lanAddress
        ?: if (allowLoopbackFallback) {
            "127.0.0.1"
        } else {
            throw IllegalStateException(
                if (isCellularOnlyNetwork(context)) {
                    "当前设备仅通过移动网络联网，手机无法直连。请用手机开热点供当前设备连接，或开启当前设备热点让手机连入"
                } else {
                    "当前设备未接入局域网，请与手机连接同一 Wi-Fi 或热点后重试"
                },
            )
        }
    private val remote = snapshot != null || snapshotEncoder != null
    @Volatile
    private var currentFormValues: Map<String, String> = initialValues
    // Debug sessions have separate, stable ADB ports; a form never interrupts the remote.
    private val socket = ServerSocket().apply {
        try {
            reuseAddress = true
            val port = if (BuildConfig.DEBUG) { if (remote) DEBUG_REMOTE_PORT else DEBUG_FORM_PORT } else 0
            val bindAddr = if (loopbackOnly) {
                InetSocketAddress(InetAddress.getByName("127.0.0.1"), port)
            } else {
                InetSocketAddress(port)
            }
            bind(bindAddr)
            soTimeout = 1000
        } catch (e: Exception) { close(); throw e }
    }
    /* Dedicated acceptor + bounded workers so speculative browser preconnect sockets or Slowloris floods cannot starve /state polling or exhaust memory. */
    private val acceptor = Executors.newSingleThreadExecutor()
    private val workers = ThreadPoolExecutor(
        4,
        MAX_WORKERS,
        30L,
        TimeUnit.SECONDS,
        ArrayBlockingQueue(MAX_QUEUED_CONNECTIONS),
    )
    private val main = Handler(Looper.getMainLooper())
    private val used = AtomicBoolean(false)
    private val revoked = AtomicBoolean(false)
    private val template = loadTemplate(context, if (remote) "phone_remote.html" else "phone_input.html")
    private val token = randomHex(24)
    private val cspNonce = randomHex(16)
    val url = "http://$address:${socket.localPort}/$token"

    init { acceptor.execute {
        while (!socket.isClosed) {
            try {
                val client = socket.accept()
                try {
                    workers.execute { runCatching { handle(client) } }
                } catch (_: RejectedExecutionException) {
                    runCatching { client.close() }
                }
            } catch (_: java.net.SocketTimeoutException) {
            } catch (_: Exception) { if (socket.isClosed) break }
        }
    } }

    private fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            check(!socket.isClosed) { "会话已结束" }
            return block()
        }
        val latch = CountDownLatch(1)
        @Suppress("UNCHECKED_CAST") val holder = arrayOfNulls<Any>(1) as Array<T?>
        var error: Throwable? = null
        main.post {
            try {
                check(!socket.isClosed) { "会话已结束" }
                holder[0] = block()
            } catch (t: Throwable) { error = t } finally { latch.countDown() }
        }
        check(latch.await(3, TimeUnit.SECONDS)) { "电视未响应" }
        error?.let { throw it }
        @Suppress("UNCHECKED_CAST") return holder[0] as T
    }

    private fun handle(socket: Socket) {
        socket.use { client ->
        var authorized = false
        var receivedAnyByte = false
        try {
            val headerDeadlineNs = System.nanoTime() + HEADER_READ_DEADLINE_MS * 1_000_000L
            val input = client.getInputStream().buffered()
            fun applyHeaderTimeout() {
                val remainingMs = (headerDeadlineNs - System.nanoTime()) / 1_000_000L
                if (remainingMs <= 0L) throw java.net.SocketTimeoutException("请求头读取超时")
                client.soTimeout = remainingMs.toInt().coerceIn(1, CLIENT_READ_TIMEOUT_MS)
            }
            fun line(): String {
                applyHeaderTimeout()
                val bytes = java.io.ByteArrayOutputStream()
                while (bytes.size() < 8192) {
                    val b = input.read()
                    if (b < 0) break
                    receivedAnyByte = true
                    if (b == 10) break
                    if (b != 13) bytes.write(b)
                    if (System.nanoTime() > headerDeadlineNs) throw java.net.SocketTimeoutException("请求头读取超时")
                }
                require(bytes.size() < 8192) { "请求过大" }
                return bytes.toString("UTF-8")
            }
            fun body(length: Int): String {
                val bytes = ByteArray(length); var offset = 0
                while (offset < length) {
                    val n = input.read(bytes, offset, length - offset)
                    require(n > 0) { "请求中断" }
                    receivedAnyByte = true
                    offset += n
                }
                return bytes.toString(Charsets.UTF_8)
            }
            val requestLine = line()
            if (!receivedAnyByte) return
            val request = requestLine.split(' ')
            val rawPath = request.getOrNull(1) ?: ""
            val path = rawPath.substringBefore('?')
            require(request.size >= 2) { "无效请求" }
            val headers = mutableMapOf<String, String>()
            while (true) { val h = line(); if (h.isEmpty()) break; require(headers.size < 64) { "请求头过多" }; val i = h.indexOf(':'); if (i > 0) headers[h.substring(0, i).lowercase()] = h.substring(i + 1).trim() }
            client.soTimeout = CLIENT_READ_TIMEOUT_MS
            val hostHeader = headers["host"]
            val forwarded = client.inetAddress.isLoopbackAddress && hostHeader in setOf("127.0.0.1:${socket.localPort}", "localhost:${socket.localPort}")
            require(hostHeader == "$address:${socket.localPort}" || forwarded) { "无效主机" }
            val origin = headers["origin"]
            require(origin == null || origin == "http://$hostHeader") { "无效来源" }
            // A stable local entry for an explicitly opened debug session. LAN clients and
            // release builds still need the random token; only GET may use this alias.
            val debugEntry = BuildConfig.DEBUG && forwarded && path == "/" && request[0] == "GET"
            val headerToken = headers["x-remote-token"]
                ?: headers["authorization"]?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }?.substring(7)?.trim()
            val headerTokenMatches = headerToken != null &&
                java.security.MessageDigest.isEqual(headerToken.toByteArray(Charsets.UTF_8), token.toByteArray(Charsets.UTF_8))
            val isImportMusicFreePath = path == "/$token/api/backup/import-musicfree" ||
                (path == "/api/backup/import-musicfree" && headerTokenMatches)
            val isRestoreBackupPath = path == "/$token/api/backup/restore" ||
                (path == "/api/backup/restore" && headerTokenMatches)
            val isDiagnostics = path == "/$token/api/diagnostics"
            val iconPlatform = if (remote && request[0] == "GET" && path.startsWith("/$token/icons/")) {
                MusicPlatform.entries.firstOrNull { it.icon != null && path == "/$token/icons/${it.id}.png" }
            } else null
            val validPath = !revoked.get() && (
                debugEntry ||
                    iconPlatform != null ||
                    path == "/$token" ||
                    path == "/$token/state" ||
                    path == "/$token/action" ||
                    isImportMusicFreePath ||
                    isRestoreBackupPath ||
                    (remote && isDiagnostics)
                )
            if (!validPath) {
                if (remote && (path.endsWith("/state") || path.endsWith("/action") || path.endsWith("/api/backup/import-musicfree") || path.endsWith("/api/backup/restore") || path.endsWith("/api/diagnostics"))) {
                    reply(
                        client,
                        403,
                        "application/json; charset=utf-8",
                        JSONObject()
                            .put("ok", false)
                            .put("code", "SESSION_EXPIRED")
                            .put("error", "会话已失效，请在电视重新扫码连接")
                            .toString(),
                    )
                } else {
                    reply(client, 403, "text/plain; charset=utf-8", "会话已失效，请在电视重新扫码连接")
                }
                return
            }
            authorized = true

            val queryString = rawPath.substringAfter('?', "")
            val cidParam = queryString.split('&').firstNotNullOfOrNull { part ->
                val pair = part.split('=', limit = 2)
                if (pair.size == 2 && pair[0] == "cid") runCatching { URLDecoder.decode(pair[1], "UTF-8") }.getOrNull() else null
            }?.takeIf { CLIENT_ID_PATTERN.matches(it) }
            val fallbackClientId = "${client.inetAddress.hostAddress.orEmpty()}|${headers["user-agent"].orEmpty().take(80)}"
            val clientId = cidParam ?: fallbackClientId
            val isState = path == "/$token/state"
            val isAction = path == "/$token/action"
            val isImportMusicFree = isImportMusicFreePath
            val isRestoreBackup = isRestoreBackupPath
            val rawLength = headers["content-length"]?.trim()
            val parsedLength = if (rawLength.isNullOrEmpty()) 0L else rawLength.toLongOrNull() ?: -1L
            if (isImportMusicFree && parsedLength > MusicFreeBackup.MAX_BACKUP_BYTES.toLong()) {
                reply(
                    client,
                    413,
                    "application/json; charset=utf-8",
                    JSONObject().put("ok", false).put("error", "备份文件超过 4 MB").toString(),
                )
                return
            }
            if (isRestoreBackup && parsedLength > tv.prism.library.LibraryBackup.MAX_BACKUP_BYTES.toLong()) {
                reply(
                    client,
                    413,
                    "application/json; charset=utf-8",
                    JSONObject().put("ok", false).put("error", "备份文件超过 32 MB").toString(),
                )
                return
            }
            /* A restore upload carries a whole backup JSON (up to 32 MB raw on /api/backup/restore);
               form inputs support up to 30 fields of 4 KiB each. */
            val bodyLimit = when {
                isRestoreBackup -> tv.prism.library.LibraryBackup.MAX_BACKUP_BYTES
                isAction -> 6 * 1024 * 1024
                isImportMusicFree -> MusicFreeBackup.MAX_BACKUP_BYTES
                else -> 131_072
            }
            require(parsedLength in 0L..bodyLimit.toLong()) { "请求过大" }
            val length = parsedLength.toInt()

            when {
                iconPlatform != null -> {
                    val png = platformBadgePng(context, iconPlatform)
                    reply(client, 200, "image/png", png, "private, max-age=86400")
                }
                request[0] == "GET" && isState -> {
                    onClientActivity?.let { cb -> main.post { cb(clientId, "state") } }
                    val json = when {
                        snapshotEncoder != null -> {
                            val encodeOffMain = onMain { snapshotEncoder.invoke(clientId) }
                            encodeOffMain()
                        }
                        snapshot != null -> onMain { snapshot.invoke(clientId) }
                        else -> error("遥控不可用")
                    }
                    reply(client, 200, "application/json; charset=utf-8", json)
                }
                request[0] == "GET" && isDiagnostics -> {
                    if (isPartyMode()) {
                        reply(
                            client,
                            403,
                            "application/json; charset=utf-8",
                            JSONObject()
                                .put("ok", false)
                                .put("error", "聚会点歌模式已开启，不支持导出诊断报告")
                                .toString(),
                        )
                    } else {
                        val provider = diagnostics
                        if (provider == null) {
                            reply(
                                client,
                                403,
                                "application/json; charset=utf-8",
                                JSONObject().put("ok", false).put("error", "诊断报告不可用").toString(),
                            )
                        } else {
                            onClientActivity?.let { cb -> main.post { cb(clientId, "diagnostics") } }
                            val report = runBlocking {
                                withTimeout(15_000) {
                                    withContext(Dispatchers.Main) {
                                        check(!this@PhoneInput.socket.isClosed) { "会话已结束" }
                                        provider()
                                    }
                                }
                            }
                            reply(client, 200, "text/markdown; charset=utf-8", report)
                        }
                    }
                }
                request[0] == "GET" && !isAction && !isImportMusicFree && !isRestoreBackup && !isDiagnostics -> {
                    onClientActivity?.let { cb -> main.post { cb(clientId, "page") } }
                    val html = if (remote) {
                        template.replace("{{base}}", JSONObject.quote("/$token")).replace("{{nonce}}", cspNonce)
                    } else {
                        val inputs = fields.mapIndexed { index, (key, label) ->
                            val secret = isCredentialKey(key)
                            val isUrl = key.equals("url", ignoreCase = true)
                            val initial = if (secret) "" else currentFormValues[key].orEmpty().take(4096)
                            val placeholder = when {
                                isUrl -> "粘贴链接，支持直接粘贴整段分享文案"
                                secret -> "粘贴或输入凭据内容"
                                else -> "输入${escape(label)}"
                            }
                            "<div class=\"field-block\">" +
                                "<div class=\"field-head\"><label for=\"field-$index\">${escape(label)}</label>" +
                                "<span class=\"field-tools\">" +
                                (if (secret) "<button type=\"button\" class=\"chip-btn\" data-secret-toggle=\"field-$index\" aria-pressed=\"false\">显示</button>" else "") +
                                "<button type=\"button\" class=\"chip-btn\" data-clear-field=\"field-$index\"${if (initial.isEmpty()) " hidden" else ""}>清空</button>" +
                                "</span></div>" +
                                "<input id=\"field-$index\" type=\"${if (secret) "password" else if (isUrl) "url" else "text"}\" name=\"${escape(key)}\" maxlength=\"4096\" autocomplete=\"off\" placeholder=\"$placeholder\"${if (isUrl) " data-url-field=\"1\"" else ""} value=\"${escape(initial)}\">" +
                                "<p class=\"field-hint\" data-hint-for=\"field-$index\" hidden></p>" +
                                "</div>"
                        }.joinToString("")
                        inputPage(formTitle, formMessage,
                            "<form method=\"post\" action=\"/$token\">$inputs<button type=\"submit\">填写到电视</button></form>")
                    }
                    reply(client, 200, "text/html; charset=utf-8", html)
                }
                request[0] == "POST" && isAction -> {
                    require(command != null) { "遥控不可用" }
                    /* JSON is not a simple form content type, so a cross-site form cannot reach this. */
                    require(headers["content-type"]?.startsWith("application/json") == true) { "无效请求" }
                    /* Commands are tiny; the large case is the backup restore upload. */
                    require(length in 1..(6 * 1024 * 1024)) { "请求过大" }
                    if (headers["expect"]?.equals("100-continue", ignoreCase = true) == true) {
                        client.getOutputStream().apply { write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray()); flush() }
                    }
                    val payload = body(length)
                    val actionCid = runCatching { JSONObject(payload).optString("cid") }.getOrNull()
                        ?.takeIf { CLIENT_ID_PATTERN.matches(it) } ?: clientId
                    onClientActivity?.let { cb -> main.post { cb(actionCid, "action") } }
                    // Only the HTTP worker waits; commands parse/serialize off-Main and hop to Main only for fast state mutations.
                    val result = runBlocking {
                        withTimeout(30_000) {
                            withContext(Dispatchers.Default) {
                                check(!this@PhoneInput.socket.isClosed) { "会话已结束" }
                                command!!.invoke(actionCid, payload)
                            }
                        }
                    }
                    reply(client, 200, "application/json; charset=utf-8", result)
                }
                request[0] == "POST" && isImportMusicFree -> {
                    val handler = importMusicFree ?: error("当前不支持导入 MusicFree 备份")
                    /* JSON is not a simple form content type, so a cross-site form cannot reach this. */
                    require(headers["content-type"]?.startsWith("application/json", ignoreCase = true) == true) { "无效请求" }
                    require(length in 1..MusicFreeBackup.MAX_BACKUP_BYTES) { "备份内容为空" }
                    if (headers["expect"]?.equals("100-continue", ignoreCase = true) == true) {
                        client.getOutputStream().apply { write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray()); flush() }
                    }
                    val payload = body(length)
                    onClientActivity?.let { cb -> main.post { cb(clientId, "action") } }
                    val response = runBlocking {
                        withTimeout(30_000) {
                            withContext(Dispatchers.Default) {
                                check(!this@PhoneInput.socket.isClosed) { "会话已结束" }
                                handler(clientId, payload)
                            }
                        }
                    }
                    reply(client, response.status, "application/json; charset=utf-8", response.body)
                }
                request[0] == "POST" && isRestoreBackup -> {
                    val handler = restoreBackup ?: error("当前不支持恢复备份")
                    require(headers["content-type"]?.startsWith("application/json", ignoreCase = true) == true) { "无效请求" }
                    require(length in 1..tv.prism.library.LibraryBackup.MAX_BACKUP_BYTES) { "备份内容为空" }
                    if (headers["expect"]?.equals("100-continue", ignoreCase = true) == true) {
                        client.getOutputStream().apply { write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray()); flush() }
                    }
                    val payload = body(length)
                    onClientActivity?.let { cb -> main.post { cb(clientId, "action") } }
                    val response = runBlocking {
                        withTimeout(30_000) {
                            withContext(Dispatchers.Default) {
                                check(!this@PhoneInput.socket.isClosed) { "会话已结束" }
                                handler(clientId, payload)
                            }
                        }
                    }
                    reply(client, response.status, "application/json; charset=utf-8", response.body)
                }
                request[0] == "POST" && !isState && !isDiagnostics -> {
                    require(fields.isNotEmpty()) { "无效请求" }
                    require(headers["content-type"]?.startsWith("application/x-www-form-urlencoded") == true) { "无效请求" }
                    require(length in 1..131_072) { "请求过大" }
                    if (headers["expect"]?.equals("100-continue", ignoreCase = true) == true) {
                        client.getOutputStream().apply { write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray()); flush() }
                    }
                    val data = body(length).split('&').mapNotNull { part ->
                        val pair = part.split('=', limit = 2); if (pair.size != 2) null else URLDecoder.decode(pair[0], "UTF-8") to URLDecoder.decode(pair[1], "UTF-8")
                    }.toMap().filterKeys { key -> fields.any { it.first == key } }
                    require(data.values.all { it.length <= 4096 })
                    if (!allowRepeatSubmit) require(used.compareAndSet(false, true)) { "输入已完成" }
                    if (allowRepeatSubmit) {
                        currentFormValues = currentFormValues + data
                    }
                    try {
                        val doneHtml = if (allowRepeatSubmit) {
                            "<div class=\"result-mark\" aria-hidden=\"true\"><svg viewBox=\"0 0 24 24\"><path d=\"m5 12 4 4 10-10\"/></svg></div>" +
                                "<a class=\"button\" href=\"/$token\">继续修改或重新填写</a>"
                        } else {
                            "<div class=\"result-mark\" aria-hidden=\"true\"><svg viewBox=\"0 0 24 24\"><path d=\"m5 12 4 4 10-10\"/></svg></div>"
                        }
                        reply(client, 200, "text/html; charset=utf-8", inputPage("已发送到电视", "已回填电视输入框，尚未执行操作。请回到电视确认。", doneHtml))
                    } finally {
                        // The submit callback shuts the input service down: send the result
                        // page first; a dropped connection still submits what was received.
                        main.post { submit(data) }
                    }
                }
                else -> reply(client, 405, "text/plain; charset=utf-8", "Method Not Allowed")
            }
        } catch (e: Exception) {
            // Speculative browser preconnect sockets close or time out before sending any bytes;
            // silently drop them instead of writing an HTTP 400 error into a pooled connection.
            if (!receivedAnyByte) return
            val errorMessage = when (e) {
                is java.net.SocketTimeoutException -> "连接超时，请返回重试"
                else -> e.message
            }
            runCatching {
                if (!remote && authorized) {
                    val content = if (used.get()) "<p>此输入已完成，请回到电视继续操作。</p>"
                        else "<a class=\"button\" href=\"/$token\">返回填写</a>"
                    reply(client, 400, "text/html; charset=utf-8", inputPage("未能发送", errorMessage ?: "请检查填写内容后重试。", content))
                } else if (remote && authorized) {
                    reply(client, 400, "application/json; charset=utf-8", JSONObject().put("ok", false).put("error", errorMessage ?: "请求失败").toString())
                } else reply(client, 400, "text/plain; charset=utf-8", errorMessage ?: "Bad Request")
            }
        }
        }
    }

    private fun inputPage(title: String, message: String, content: String): String = template
        .replace("{{nonce}}", cspNonce)
        .replace("{{theme}}", escape(theme))
        .replace("{{title}}", escape(title))
        .replace("{{message}}", escape(message))
        .replace("{{content}}", content)

    private fun reply(client: Socket, code: Int, type: String, body: String) {
        reply(client, code, type, body.toByteArray(Charsets.UTF_8), "no-store")
    }

    private fun reply(client: Socket, code: Int, type: String, bytes: ByteArray, cacheControl: String) {
        val status = when (code) {
            200 -> "OK"
            403 -> "Forbidden"
            405 -> "Method Not Allowed"
            409 -> "Conflict"
            413 -> "Payload Too Large"
            else -> "Bad Request"
        }
        // Native form POSTs under no-referrer can send Origin: null. Keep the strict
        // Origin check and allow a referrer only back to the form's own origin.
        val referrerPolicy = if (!remote && type.startsWith("text/html")) "same-origin" else "no-referrer"
        val csp = if (remote)
            "default-src 'none'; style-src 'unsafe-inline'; script-src 'nonce-$cspNonce'; connect-src 'self'; img-src 'self' data: https: http:; form-action 'self'; base-uri 'none'; frame-ancestors 'none'"
        else
            "default-src 'none'; style-src 'unsafe-inline'; script-src 'nonce-$cspNonce'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'"
        client.getOutputStream().apply {
            write("HTTP/1.1 $code $status\r\nContent-Type: $type\r\nCache-Control: $cacheControl\r\nReferrer-Policy: $referrerPolicy\r\nX-Content-Type-Options: nosniff\r\nContent-Security-Policy: $csp\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
            write(bytes); flush()
        }
    }

    /**
     * Immediately stop accepting new connections and invalidate this token while letting any
     * already-dispatched in-flight response finish writing cleanly.
     */
    fun revoke() {
        revoked.set(true)
        runCatching { socket.close() }
        acceptor.shutdownNow()
        workers.shutdown()
        main.postDelayed({ workers.shutdownNow() }, 500L)
    }

    override fun close() {
        revoked.set(true)
        runCatching { socket.close() }
        acceptor.shutdownNow()
        workers.shutdownNow()
    }
    companion object {
        private const val CLIENT_READ_TIMEOUT_MS = 15_000
        private const val HEADER_READ_DEADLINE_MS = 5_000L
        private const val MAX_WORKERS = 12
        private const val MAX_QUEUED_CONNECTIONS = 24
        private const val DEBUG_REMOTE_PORT = 8765
        private const val DEBUG_FORM_PORT = 8766
        private val CLIENT_ID_PATTERN = Regex("^[A-Za-z0-9_-]{1,32}$")
        private val templateCache = ConcurrentHashMap<String, String>()
        private val secureRandom = SecureRandom()

        private fun randomHex(byteCount: Int): String =
            ByteArray(byteCount).also(secureRandom::nextBytes).joinToString("") { "%02x".format(it.toInt() and 255) }

        private fun loadTemplate(context: Context, assetName: String): String =
            templateCache.getOrPut(assetName) {
                context.applicationContext.assets.open(assetName).bufferedReader().use { it.readText() }
            }

        private fun escape(s: String) = s
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&#39;")
    }
}

/** Rendered locally with crisp rounded modules and high error correction for instant phone scanning. */
fun qrCodeBitmap(text: String, size: Int = 320, reserveCenter: Boolean = false): Bitmap {
    val hints = mapOf(EncodeHintType.CHARACTER_SET to "UTF-8")
    val qr = Encoder.encode(text, ErrorCorrectionLevel.H, hints)
    val matrix = qr.matrix ?: error("二维码生成失败")
    val modules = matrix.width
    val quiet = 2
    val total = modules + quiet * 2
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(android.graphics.Color.WHITE)
    val cell = size.toFloat() / total.toFloat()
    val darkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF101114.toInt() }
    val lightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE }

    fun inFinder(x: Int, y: Int): Boolean =
        (x < 7 && y < 7) || (x >= modules - 7 && y < 7) || (x < 7 && y >= modules - 7)

    fun drawFinder(mx: Int, my: Int) {
        val left = (mx + quiet) * cell
        val top = (my + quiet) * cell
        val outer = cell * 7f
        val midInset = cell
        val innerInset = cell * 2f
        canvas.drawRoundRect(RectF(left, top, left + outer, top + outer), cell * 1.6f, cell * 1.6f, darkPaint)
        canvas.drawRoundRect(RectF(left + midInset, top + midInset, left + outer - midInset, top + outer - midInset), cell * 1.05f, cell * 1.05f, lightPaint)
        canvas.drawRoundRect(RectF(left + innerInset, top + innerInset, left + outer - innerInset, top + outer - innerInset), cell * 0.8f, cell * 0.8f, darkPaint)
    }

    drawFinder(0, 0)
    drawFinder(modules - 7, 0)
    drawFinder(0, modules - 7)

    val inset = cell * 0.08f
    val radius = cell * 0.36f
    val halfClear = if (reserveCenter) (modules * 0.105f).toInt().coerceIn(3, 4) else -1
    val mid = modules / 2
    val rect = RectF()
    for (y in 0 until modules) {
        for (x in 0 until modules) {
            if (inFinder(x, y) || matrix.get(x, y).toInt() != 1) continue
            if (halfClear >= 0 && kotlin.math.abs(x - mid) <= halfClear && kotlin.math.abs(y - mid) <= halfClear) continue
            val l = (x + quiet) * cell + inset
            val t = (y + quiet) * cell + inset
            rect.set(l, t, l + cell - inset * 2f, t + cell - inset * 2f)
            canvas.drawRoundRect(rect, radius, radius, darkPaint)
        }
    }
    return bitmap
}
