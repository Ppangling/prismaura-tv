package tv.prism

import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.prism.playback.sourceHeaders
import tv.prism.sources.buildPluginHttpCall
import tv.prism.sources.normalizePluginAcceptEncoding
import tv.prism.sources.readPluginHttpResponse
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.Deflater
import java.util.zip.GZIPOutputStream

class PluginHttpBridgeUnitTest {

    private fun gzipBytes(data: ByteArray): ByteArray = ByteArrayOutputStream().use { bos ->
        GZIPOutputStream(bos).use { gz -> gz.write(data) }
        bos.toByteArray()
    }

    private fun deflateBytes(data: ByteArray, nowrap: Boolean): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, nowrap)
        return try {
            deflater.setInput(data)
            deflater.finish()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(1024)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                if (n > 0) out.write(buf, 0, n)
            }
            out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    @Test
    fun normalizePluginAcceptEncodingHandlesBrowserBrIdentityDeflateAndRange() {
        assertNull(normalizePluginAcceptEncoding(null))
        assertNull(normalizePluginAcceptEncoding(""))
        assertNull(normalizePluginAcceptEncoding("gzip, deflate, br"))
        assertNull(normalizePluginAcceptEncoding("gzip, deflate, br, zstd"))
        assertNull(normalizePluginAcceptEncoding("br"))
        assertNull(normalizePluginAcceptEncoding("*"))
        assertEquals("identity", normalizePluginAcceptEncoding("identity"))
        assertEquals("identity", normalizePluginAcceptEncoding("identity;q=1.0, *;q=0"))
        assertEquals("identity", normalizePluginAcceptEncoding("gzip;q=0, br;q=0, identity"))
        assertEquals("identity", normalizePluginAcceptEncoding("identity", hasRange = true))
        assertNull(normalizePluginAcceptEncoding("gzip, deflate, br", hasRange = true))
        assertNull(normalizePluginAcceptEncoding("deflate", hasRange = true))
        assertEquals("deflate", normalizePluginAcceptEncoding("deflate"))
    }

    @Test
    fun acceptEncodingWithBrNegotiatesGzipAndTransparentlyDecompressesJsonForIssue23() {
        val server = MockWebServer()
        val seenAcceptEncoding = AtomicReference<String?>()
        val seenReferer = AtomicReference<String?>()
        val expectedPayload = """{"code":0,"message":"0","data":{"result":[{"bvid":"BV1xx411c7mD","title":"晴天 - 周杰伦"}]}}"""
        val gzippedPayload = gzipBytes(expectedPayload.toByteArray(Charsets.UTF_8))

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val ae = request.getHeader("Accept-Encoding").orEmpty()
                seenAcceptEncoding.set(ae)
                seenReferer.set(request.getHeader("Referer"))
                return if (ae.contains("br", ignoreCase = true)) {
                    // Simulates api.bilibili.com returning raw Brotli binary stream when plugin sends "gzip, deflate, br"
                    MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "application/json; charset=utf-8")
                        .setHeader("Content-Encoding", "br")
                        .setBody(Buffer().write(byteArrayOf(0x1b, 0x2f, 0x00, 0x7f, 0x55)))
                } else {
                    MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "application/json; charset=utf-8")
                        .setHeader("Content-Encoding", "gzip")
                        .setBody(Buffer().write(gzippedPayload))
                }
            }
        }
        server.start()
        try {
            val baseHttp = OkHttpClient()
            val spec = JSONObject()
                .put("url", server.url("/x/web-interface/search/type?keyword=jay").toString())
                .put("method", "get")
                .put(
                    "headers",
                    JSONObject()
                        .put("accept-encoding", "gzip, deflate, br")
                        .put("referer", "https://www.bilibili.com/"),
                )
            val (call, binary) = buildPluginHttpCall(
                spec = spec,
                baseHttp = baseHttp,
                jar = CookieJar.NO_COOKIES,
                maxBodyBytes = 4 * 1024 * 1024,
                isBlockedAddress = { false },
            )
            val result = call.execute().use { resp ->
                readPluginHttpResponse(
                    resp = resp,
                    binary = binary,
                    maxBodyBytes = 4 * 1024 * 1024,
                    encodeBase64 = { Base64.getEncoder().encodeToString(it) },
                )
            }
            assertEquals("gzip", seenAcceptEncoding.get())
            assertEquals("https://www.bilibili.com/", seenReferer.get())
            assertTrue(result.getBoolean("ok"))
            assertEquals(200, result.getInt("status"))
            assertEquals(expectedPayload, result.getString("body"))
            val respHeaders = result.getJSONObject("headers")
            assertFalse("Decompressed response must omit content-encoding", respHeaders.has("content-encoding"))
            assertFalse("Decompressed response must omit compressed content-length", respHeaders.has("content-length"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun deflateZlibRawDeflateXGzipHeadAndZipBombAreHandledCorrectly() {
        val plainText = """{"lyric":"[00:00.00]PrismAura TV 压缩编码测试 - 重复文本确保压缩生效 重复文本确保压缩生效"}"""
        val plainBytes = plainText.toByteArray(Charsets.UTF_8)
        val zlibDeflated = deflateBytes(plainBytes, nowrap = false)
        val rawDeflated = deflateBytes(plainBytes, nowrap = true)
        val xGzipped = gzipBytes(plainBytes)
        val oversizedGzip = gzipBytes(ByteArray(32 * 1024) { 'A'.code.toByte() })

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/zlib-deflate" -> MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setHeader("Content-Encoding", "deflate")
                    .setBody(Buffer().write(zlibDeflated))
                "/raw-deflate" -> MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setHeader("Content-Encoding", "deflate")
                    .setBody(Buffer().write(rawDeflated))
                "/x-gzip" -> MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setHeader("Content-Encoding", "x-gzip")
                    .setBody(Buffer().write(xGzipped))
                "/empty-gzip" -> MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Encoding", "gzip")
                    .setBody("")
                "/head-gzip" -> MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Encoding", "gzip")
                    .setHeader("Content-Length", "123456")
                "/bomb" -> MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Encoding", "x-gzip")
                    .setBody(Buffer().write(oversizedGzip))
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val baseHttp = OkHttpClient()
            fun runSpec(path: String, method: String = "get", headers: JSONObject = JSONObject(), maxBytes: Int = 1024 * 1024): JSONObject {
                val spec = JSONObject()
                    .put("url", server.url(path).toString())
                    .put("method", method)
                    .put("headers", headers)
                val (call, binary) = buildPluginHttpCall(spec, baseHttp, CookieJar.NO_COOKIES, maxBytes) { false }
                return call.execute().use { resp ->
                    readPluginHttpResponse(resp, binary, maxBytes) { Base64.getEncoder().encodeToString(it) }
                }
            }

            for (path in listOf("/zlib-deflate", "/raw-deflate", "/x-gzip")) {
                val res = runSpec(path, headers = JSONObject().put("Accept-Encoding", "deflate"))
                assertEquals(plainText, res.getString("body"))
                assertFalse(res.getJSONObject("headers").has("content-encoding"))
                assertFalse(res.getJSONObject("headers").has("content-length"))
            }

            val emptyRes = runSpec("/empty-gzip", headers = JSONObject().put("Range", "bytes=0-0"))
            assertEquals("", emptyRes.getString("body"))

            val headRes = runSpec("/head-gzip", method = "head")
            assertEquals("123456", headRes.getJSONObject("headers").optString("content-length"))

            val bombAttempt = runCatching {
                runSpec("/bomb", maxBytes = 4096)
            }
            assertTrue("Decompressed payload exceeding maxBodyBytes must be rejected", bombAttempt.isFailure)
            assertTrue(bombAttempt.exceptionOrNull()?.message.orEmpty().contains("响应过大"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun sourceHeadersStripsAcceptEncodingAndDeduplicatesUserAgent() {
        val raw = JSONObject()
            .put("url", "https://cdn.example.test/audio.m4s")
            .put("userAgent", "BiliOverrideUA/2.0")
            .put(
                "headers",
                JSONObject()
                    .put("accept-encoding", "gzip, deflate, br")
                    .put("Accept-Encoding", "br")
                    .put("user-agent", "OldUA/1.0")
                    .put("referer", "https://www.bilibili.com/"),
            )
        val parsed = sourceHeaders(raw)
        assertFalse(parsed.keys.any { it.equals("Accept-Encoding", ignoreCase = true) })
        assertEquals("https://www.bilibili.com/", parsed["referer"])
        assertEquals(1, parsed.keys.count { it.equals("User-Agent", ignoreCase = true) })
        assertEquals("BiliOverrideUA/2.0", parsed["User-Agent"])
    }
}
