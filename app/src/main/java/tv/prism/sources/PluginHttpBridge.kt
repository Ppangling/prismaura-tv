package tv.prism.sources

import android.util.Base64
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/**
 * Normalizes an explicit plugin `Accept-Encoding` header for OkHttp:
 * - Browser-copied headers such as `gzip, deflate, br` (or `br`, `zstd`, `*`) disable OkHttp's
 *   built-in `BridgeInterceptor` transparent gzip decompression and cause servers (e.g. Bilibili,
 *   Cloudflare) to return raw Brotli/compressed bytes that break JS text/JSON parsing. Returning
 *   `null` omits the explicit header so OkHttp negotiates `Accept-Encoding: gzip` and transparently
 *   decompresses the response.
 * - Explicit `identity`-only requests (e.g. `identity` or `identity;q=1, *;q=0`) are preserved.
 * - `Range` requests omit non-identity `Accept-Encoding` so partial byte ranges stay uncompressed.
 * - Explicit `deflate`-only requests (without `gzip`/`br`/`*`) forward `deflate` and rely on
 *   [readPluginHttpResponse] to inflate RFC 1950 / RFC 1951 streams.
 */
internal fun normalizePluginAcceptEncoding(rawAcceptEncoding: String?, hasRange: Boolean = false): String? {
    if (rawAcceptEncoding == null) return null
    val trimmed = rawAcceptEncoding.trim()
    if (trimmed.isEmpty()) return null

    var identityAllowed = false
    var deflateAllowed = false
    var otherCompressedAllowed = false

    for (entry in trimmed.split(',')) {
        val parts = entry.trim().split(';')
        val coding = parts.firstOrNull()?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (coding.isEmpty()) continue
        var qValue = 1.0
        for (i in 1 until parts.size) {
            val param = parts[i].trim()
            if (param.startsWith("q=", ignoreCase = true)) {
                qValue = param.substring(2).trim().toDoubleOrNull() ?: 1.0
            }
        }
        if (qValue <= 0.0) continue
        when (coding) {
            "identity" -> identityAllowed = true
            "deflate" -> deflateAllowed = true
            else -> otherCompressedAllowed = true
        }
    }

    return when {
        identityAllowed && !deflateAllowed && !otherCompressedAllowed -> "identity"
        hasRange -> null
        deflateAllowed && !otherCompressedAllowed -> "deflate"
        else -> null
    }
}

private fun hostHeaderFor(url: HttpUrl): String =
    if (url.port != HttpUrl.defaultPort(url.scheme)) "${url.host}:${url.port}" else url.host

private fun isForbiddenTransportHeader(name: String): Boolean =
    name.startsWith(":") ||
        name.equals("Connection", ignoreCase = true) ||
        name.equals("Keep-Alive", ignoreCase = true) ||
        name.equals("Proxy-Connection", ignoreCase = true) ||
        name.equals("Transfer-Encoding", ignoreCase = true) ||
        name.equals("Upgrade", ignoreCase = true) ||
        name.equals("Content-Length", ignoreCase = true)

internal fun buildPluginHttpCall(
    spec: JSONObject,
    baseHttp: OkHttpClient,
    jar: CookieJar,
    maxBodyBytes: Int,
    isBlockedAddress: (java.net.InetAddress) -> Boolean,
): Pair<Call, Boolean> {
    val targetUrl = spec.getString("url").toHttpUrl()
    val defaultHost = hostHeaderFor(targetUrl)
    val method = spec.optString("method", "get").uppercase(Locale.ROOT)
    require(method in ALLOWED_PLUGIN_HTTP_METHODS) { "不支持的 HTTP 方法" }
    val builder = Request.Builder().url(targetUrl)
    val headers = spec.optJSONObject("headers") ?: JSONObject()
    var rawAcceptEncoding: String? = null
    var contentTypeHeader: String? = null
    var hasRange = false
    var hasCustomHost = false
    for (key in headers.keys()) {
        val value = headers.opt(key)
        if (value is String || value is Number) {
            val text = value.toString()
            when {
                isForbiddenTransportHeader(key) -> Unit
                key.equals("Accept-Encoding", ignoreCase = true) -> rawAcceptEncoding = text
                key.equals("Host", ignoreCase = true) -> {
                    val trimmedHost = text.trim()
                    if (trimmedHost.isNotEmpty() &&
                        !trimmedHost.equals(targetUrl.host, ignoreCase = true) &&
                        !trimmedHost.equals(defaultHost, ignoreCase = true)
                    ) {
                        hasCustomHost = true
                        builder.header(key, trimmedHost)
                    }
                }
                else -> {
                    if (key.equals("Content-Type", ignoreCase = true)) contentTypeHeader = text
                    if (key.equals("Range", ignoreCase = true)) hasRange = true
                    builder.header(key, text)
                }
            }
        }
    }
    normalizePluginAcceptEncoding(rawAcceptEncoding, hasRange = hasRange)?.let { normalized ->
        builder.header("Accept-Encoding", normalized)
    }
    val body = if (spec.isNull("body")) "" else spec.optString("body", "")
    require(body.toByteArray(Charsets.UTF_8).size <= maxBodyBytes) { "请求体过大" }
    val requestBody = if (method == "GET" || method == "HEAD") {
        null
    } else {
        body.toRequestBody(contentTypeHeader?.toMediaTypeOrNull())
    }
    builder.method(method, requestBody)
    val request = builder.build()
    val explicitCookie = request.header("Cookie")
    val requestOrigin = request.url
    val followRedirects = spec.optBoolean("followRedirects", true)
    val client = baseHttp.newBuilder()
        .followRedirects(followRedirects)
        .followSslRedirects(followRedirects)
        .cookieJar(jar)
        .addNetworkInterceptor { chain ->
            val next = chain.request()
            val remoteAddress = chain.connection()?.route()?.socketAddress?.address
            if (remoteAddress != null && isBlockedAddress(remoteAddress)) {
                throw IOException("目标地址不允许访问: ${next.url.host}")
            }
            val sameOrigin = next.url.scheme == requestOrigin.scheme &&
                next.url.host == requestOrigin.host &&
                next.url.port == requestOrigin.port
            var safeRequest = when {
                explicitCookie != null && sameOrigin -> {
                    val mergedCookie = mergePluginCookieHeader(jar.loadForRequest(next.url), explicitCookie)
                    next.newBuilder().header("Cookie", mergedCookie).build()
                }
                explicitCookie != null -> next.newBuilder().removeHeader("Cookie").build()
                else -> next
            }
            if (hasCustomHost && !sameOrigin) {
                safeRequest = safeRequest.newBuilder().header("Host", hostHeaderFor(next.url)).build()
            }
            chain.proceed(safeRequest)
        }
        .build()
    val call = client.newCall(request)
    val timeout = spec.optLong("timeout", 15000).coerceIn(1000, 30000)
    call.timeout().timeout(timeout, TimeUnit.MILLISECONDS)
    val binary = spec.optString("responseType") == "arraybuffer"
    return call to binary
}

internal fun readPluginHttpResponse(
    resp: Response,
    binary: Boolean,
    maxBodyBytes: Int,
    encodeBase64: (ByteArray) -> String = { bytes -> Base64.encodeToString(bytes, Base64.NO_WRAP) },
): JSONObject {
    val responseBody = resp.body ?: error("空响应")
    require(responseBody.contentLength() <= maxBodyBytes) { "响应过大" }

    val encodings = resp.headers("Content-Encoding")
        .flatMap { it.split(',') }
        .map { it.trim().lowercase(Locale.ROOT) }
        .filter { it.isNotEmpty() && it != "identity" }
    val mayHaveBody = !resp.request.method.equals("HEAD", ignoreCase = true) &&
        resp.code !in 100..199 &&
        resp.code != 204 &&
        resp.code != 304
    val canDecodeAll = mayHaveBody &&
        encodings.isNotEmpty() &&
        encodings.all { it == "gzip" || it == "x-gzip" || it == "deflate" }

    val bytes = openDecodedStream(responseBody.byteStream(), if (canDecodeAll) encodings else emptyList()).use { stream ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = stream.read(buffer)
            if (n < 0) break
            require(output.size() + n <= maxBodyBytes) { "响应过大" }
            output.write(buffer, 0, n)
        }
        output.toByteArray()
    }
    require(bytes.size <= maxBodyBytes) { "响应过大" }

    val stripCompressionHeaders = canDecodeAll
    val responseHeaders = JSONObject()
    for (name in resp.headers.names()) {
        val lowerName = name.lowercase(Locale.ROOT)
        if (stripCompressionHeaders && (lowerName == "content-encoding" || lowerName == "content-length")) {
            continue
        }
        val values = resp.headers.values(name)
        if (lowerName == "set-cookie") responseHeaders.put(lowerName, JSONArray(values))
        else responseHeaders.put(lowerName, values.joinToString(", "))
    }
    val content = if (binary) {
        encodeBase64(bytes)
    } else {
        val charset = runCatching { responseBody.contentType()?.charset(Charsets.UTF_8) }.getOrNull() ?: Charsets.UTF_8
        String(bytes, charset)
    }
    /* response.request 是重定向之后的最后一次请求：手机分享出来的短链
       （163cn.tv、c6.y.qq.com）只有在这里才能还原成带歌单 id 的真实地址。 */
    return JSONObject()
        .put("ok", true)
        .put("status", resp.code)
        .put("statusText", resp.message)
        .put("url", resp.request.url.toString())
        .put("headers", responseHeaders)
        .put("binary", binary)
        .put("body", content)
}

private fun openDecodedStream(raw: InputStream, encodings: List<String>): InputStream {
    var current = raw
    for (encoding in encodings.asReversed()) {
        current = when (encoding) {
            "gzip", "x-gzip" -> wrapGzipIfNonEmpty(current)
            "deflate" -> wrapDeflateIfNonEmpty(current)
            else -> current
        }
    }
    return current
}

private fun wrapGzipIfNonEmpty(input: InputStream): InputStream {
    val pb = PushbackInputStream(input, 1)
    val first = pb.read()
    if (first < 0) return pb
    pb.unread(first)
    return GZIPInputStream(pb)
}

private fun wrapDeflateIfNonEmpty(input: InputStream): InputStream {
    val pb = PushbackInputStream(input, 2)
    val b0 = pb.read()
    if (b0 < 0) return pb
    val b1 = pb.read()
    if (b1 >= 0) pb.unread(b1)
    pb.unread(b0)
    // RFC 1950 zlib header check: CM == 8 (deflate), CINFO <= 7, and (CMF*256 + FLG) divisible by 31.
    // Servers that omit the 2-byte zlib wrapper (raw RFC 1951 deflate) require nowrap = true.
    val hasZlibHeader = b1 >= 0 &&
        (b0 and 0x0F) == 8 &&
        ((b0 ushr 4) and 0x0F) <= 7 &&
        (((b0 shl 8) or b1) % 31 == 0)
    return ManagedInflaterInputStream(pb, Inflater(!hasZlibHeader))
}

private class ManagedInflaterInputStream(
    input: InputStream,
    private val ownedInflater: Inflater,
) : InflaterInputStream(input, ownedInflater) {
    private var ended = false

    override fun close() {
        if (ended) return
        ended = true
        try {
            super.close()
        } finally {
            ownedInflater.end()
        }
    }
}

private val ALLOWED_PLUGIN_HTTP_METHODS = setOf("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE")
