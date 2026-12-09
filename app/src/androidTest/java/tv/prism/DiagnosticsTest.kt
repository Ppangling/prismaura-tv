package tv.prism

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tv.prism.diagnostics.AudioFormatSnapshot
import tv.prism.diagnostics.DIAGNOSTIC_PRIVACY_DISCLAIMER
import tv.prism.diagnostics.DiagnosticEventCategory
import tv.prism.diagnostics.DiagnosticReportBuilder
import tv.prism.diagnostics.DiagnosticsCollector
import tv.prism.diagnostics.DiagnosticsTracker
import tv.prism.diagnostics.EnvironmentDiagnosticsSnapshot
import tv.prism.diagnostics.MAX_DIAGNOSTIC_EVENTS
import tv.prism.diagnostics.MAX_LOCAL_CONSOLE_CHARS
import tv.prism.diagnostics.MAX_LOCAL_CONSOLE_ENTRIES
import tv.prism.diagnostics.MemoryCacheSnapshot
import tv.prism.diagnostics.PlaybackDiagnosticsSnapshot
import tv.prism.diagnostics.PluginHealthStatus
import tv.prism.library.LibraryBackup
import tv.prism.library.MusicLibrary
import tv.prism.remote.PhoneInput
import tv.prism.sources.Plugin
import tv.prism.sources.PluginClient
import tv.prism.sources.Plugins
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class DiagnosticsTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun isolatedContext(): Context = object : ContextWrapper(context) {
        private val dir = File(context.cacheDir, "diag-test-${UUID.randomUUID()}").apply { mkdirs() }
        override fun getFilesDir(): File = dir
    }

    @Test
    fun diagnosticReportEnforcesAllowlistAndNeverLeaksSecretsOrLocalConsole() {
        val tracker = DiagnosticsTracker(clockMs = { 1_735_000_000_000L })
        val plugin = Plugin(
            id = "plugin-secret-1",
            url = "https://private-sub.example.test/plugin.js?token=url_secret_111",
            source = "module.exports = { platform: 'TestSource' };",
            metadata = JSONObject()
                .put("platform", "Netease")
                .put("version", "1.2.3")
                .put("srcUrl", "https://private-sub.example.test/src-secret.js")
                .put("search", true)
                .put("lyric", true)
                .put("mvSource", false),
            variables = JSONObject()
                .put("cookie", "VAR_SECRET_COOKIE=abc123")
                .put("token", "VAR_TOKEN_12345")
                .put("api_key", "VAR_API_KEY_999"),
            enabled = true,
            origin = "https://private-sub.example.test/my-feed.json",
        )
        tracker.updatePluginNames(listOf(plugin))
        tracker.recordPluginCallFailure(
            pluginId = plugin.id,
            method = "describe",
            durationMs = 480L,
            errorMessage = "SyntaxError at https://secret-cdn.example.test/track.flac?query=secret_param&token=tok_leak_999 Cookie: SESSDATA=secret_cookie_val; auth=xyz",
            isLoadFailure = true,
        )
        // Enable opt-in local console buffer and record sensitive output; must NEVER appear in exported report.
        tracker.setLocalConsoleCaptureEnabled(true)
        tracker.recordLocalConsoleMessage("ERROR", plugin.id, "CONSOLE_SECRET_BEARER_XYZ SESSDATA=console_leak")
        assertEquals(1, tracker.localConsoleSnapshot().size)

        val env = EnvironmentDiagnosticsSnapshot(
            appVersionName = "0.14.0",
            appVersionCode = 140,
            androidRelease = "14",
            androidSdkInt = 34,
            manufacturer = "TestOEM",
            model = "TVBox",
            screenResolutionPx = "1920×1080",
            screenDpi = 320,
            displayProfile = "电视/大屏 · 视口 960×540dp · 密度 2.00x",
            webViewPackage = "com.google.android.webview",
            webViewVersion = "130.0.6723.58",
        )
        val playback = PlaybackDiagnosticsSnapshot(
            phase = "Ready",
            isPlaying = true,
            isSubstituteSource = true,
            sourceRoute = "网易云音乐 -> 酷狗音乐",
            qualityTier = "flac",
            audioFormat = AudioFormatSnapshot(
                sampleMimeType = "audio/flac",
                sampleRate = 48000,
                channelCount = 2,
                bitrate = 950000,
                codecs = "flac",
                summaryLabel = "FLAC · 48 kHz · 双声道",
            ),
        )
        val memory = MemoryCacheSnapshot(
            heapUsedMb = 64,
            heapMaxMb = 512,
            imageCacheBytes = 12L * 1024L * 1024L,
            mediaSourceCacheBytes = 512L * 1024L,
            tempAndLogBytes = 8L * 1024L,
            totalCacheBytes = 12L * 1024L * 1024L + 520L * 1024L,
        )
        val report = DiagnosticReportBuilder.buildMarkdown(
            environment = env,
            plugins = DiagnosticsCollector.summarizePlugins(listOf(plugin), tracker),
            playback = playback,
            memory = memory,
            events = tracker.eventsSnapshot(),
            generatedAtMs = 1_735_000_000_000L,
        )

        // Safe structured metadata & honest disclaimer must be present.
        assertTrue(report.contains(DIAGNOSTIC_PRIVACY_DISCLAIMER))
        assertTrue(report.contains("0.14.0 (140)"))
        assertTrue(report.contains("com.google.android.webview 130.0.6723.58"))
        assertTrue(report.contains("网易云音乐 -> 酷狗音乐"))
        assertTrue(report.contains("mime=audio/flac"))
        assertTrue(report.contains("search, lyric"))

        // Privacy allowlist invariants: NONE of these may ever appear in the default exported report.
        val forbidden = listOf(
            "VAR_SECRET_COOKIE",
            "VAR_TOKEN_12345",
            "VAR_API_KEY_999",
            "private-sub.example.test",
            "src-secret.js",
            "my-feed.json",
            "url_secret_111",
            "secret-cdn.example.test",
            "query=secret_param",
            "tok_leak_999",
            "secret_cookie_val",
            "CONSOLE_SECRET_BEARER_XYZ",
            "console_leak",
        )
        forbidden.forEach { secret ->
            assertFalse("Diagnostic report leaked forbidden secret '$secret':\n$report", report.contains(secret))
        }
    }

    @Test
    fun passiveHealthClassifiesStatesAndCapsRingBuffers() {
        var now = 1_735_000_000_000L
        val tracker = DiagnosticsTracker(clockMs = { now })

        // 1. Idle before any real call
        val idle = tracker.healthOf("p1")
        assertEquals(PluginHealthStatus.IDLE, idle.status)
        assertNull(idle.badgeLabel())
        assertNull(idle.alertBadgeLabel())
        assertEquals("未使用", idle.diagnosticsLabel())

        // 2. Fast call -> HEALTHY
        tracker.recordPluginCallSuccess("p1", "search", 420L, pluginNameOverride = "音源A")
        val healthy = tracker.healthOf("p1")
        assertEquals(PluginHealthStatus.HEALTHY, healthy.status)
        assertEquals("正常 · 420ms", healthy.badgeLabel())
        assertNull(healthy.alertBadgeLabel())

        // 3. Slow call -> SLOW (fresh plugin p2)
        tracker.recordPluginCallSuccess("p2", "search", 3_200L, pluginNameOverride = "音源B")
        val slow = tracker.healthOf("p2")
        assertEquals(PluginHealthStatus.SLOW, slow.status)
        assertEquals("偏慢 · 3.2s", slow.badgeLabel())
        assertNull(slow.alertBadgeLabel())

        // 4. Failure -> FAILING
        tracker.recordPluginCallFailure("p1", "getMediaSource", 1_500L, "HTTP 403 Forbidden", pluginNameOverride = "音源A")
        val failing = tracker.healthOf("p1")
        assertEquals(PluginHealthStatus.FAILING, failing.status)
        assertEquals("近期异常", failing.badgeLabel())
        assertEquals("近期异常", failing.alertBadgeLabel())
        assertEquals("HTTP_4XX", failing.lastErrorCategory)
        assertEquals("HTTP_403", failing.lastErrorCode)

        // 5. Subsequent fast success heals back to HEALTHY
        tracker.recordPluginCallSuccess("p1", "getMediaSource", 300L, pluginNameOverride = "音源A")
        assertEquals(PluginHealthStatus.HEALTHY, tracker.healthOf("p1").status)

        // 6. Event ring buffer caps at MAX_DIAGNOSTIC_EVENTS (30)
        repeat(45) { i ->
            now += 100L
            tracker.recordEvent(DiagnosticEventCategory.PLAYBACK_STATE, "音源A", "step_$i")
        }
        val events = tracker.eventsSnapshot()
        assertEquals(MAX_DIAGNOSTIC_EVENTS, events.size)
        assertEquals("step_15", events.first().action)
        assertEquals("step_44", events.last().action)

        // 7. Local console buffer is opt-in ONLY, WARN/ERROR ONLY, <= 200 chars, max 50 entries
        tracker.recordLocalConsoleMessage("ERROR", "p1", "ignored_while_off")
        assertTrue(tracker.localConsoleSnapshot().isEmpty())

        tracker.setLocalConsoleCaptureEnabled(true)
        tracker.recordLocalConsoleMessage("LOG", "p1", "console_log_must_be_ignored")
        tracker.recordLocalConsoleMessage("INFO", "p1", "console_info_must_be_ignored")
        assertTrue(tracker.localConsoleSnapshot().isEmpty())

        val longMsg = "X".repeat(350)
        tracker.recordLocalConsoleMessage("WARN", "p1", longMsg)
        assertEquals(1, tracker.localConsoleSnapshot().size)
        assertEquals(MAX_LOCAL_CONSOLE_CHARS, tracker.localConsoleSnapshot().single().message.length)

        repeat(65) { idx ->
            tracker.recordLocalConsoleMessage("ERROR", "p1", "err_$idx")
        }
        val consoleList = tracker.localConsoleSnapshot()
        assertEquals(MAX_LOCAL_CONSOLE_ENTRIES, consoleList.size)
        assertEquals("err_64", consoleList.last().message)

        // Disabling immediately clears the in-memory console buffer
        tracker.setLocalConsoleCaptureEnabled(false)
        assertTrue(tracker.localConsoleSnapshot().isEmpty())
    }

    @Test
    fun libraryBackupRoundTripsDeveloperModePreference() = runBlocking {
        val isolated = isolatedContext()
        val library = MusicLibrary(isolated)
        val plugins = Plugins(isolated, PluginClient(isolated))
        val appearance = isolated.getSharedPreferences("appearance", Context.MODE_PRIVATE)
        val hadPrev = appearance.contains("developer_mode")
        val prevVal = appearance.getBoolean("developer_mode", false)
        try {
            assertTrue(appearance.edit().putBoolean("developer_mode", true).commit())
            val exported = LibraryBackup.build(isolated, library, plugins)
            assertTrue(exported.getJSONObject("preferences").getJSONObject("appearance").getBoolean("developer_mode"))

            assertTrue(appearance.edit().putBoolean("developer_mode", false).commit())
            assertFalse(appearance.getBoolean("developer_mode", false))

            LibraryBackup.apply(isolated, library, plugins, exported)
            assertTrue(appearance.getBoolean("developer_mode", false))
        } finally {
            appearance.edit().apply {
                if (hadPrev) putBoolean("developer_mode", prevVal) else remove("developer_mode")
            }.commit()
        }
    }

    @Test
    fun diagnosticsEndpointEnforcesTokenAuthAndPartyMode403() {
        var partyMode = false
        val sampleReport = "# PrismAura TV 诊断报告\n\n> $DIAGNOSTIC_PRIVACY_DISCLAIMER\n"
        val phone = PhoneInput(
            context = context,
            snapshot = { _ -> JSONObject().put("partyMode", partyMode).toString() },
            command = { _, _ -> JSONObject().put("ok", true).toString() },
            diagnostics = { sampleReport },
            isPartyMode = { partyMode },
        )
        try {
            val client = OkHttpClient()
            val baseOrigin = phone.url.substringBeforeLast('/')

            // 1. Missing token -> 403
            client.newCall(Request.Builder().url("$baseOrigin/api/diagnostics").build()).execute().use { res ->
                assertEquals(403, res.code)
            }
            // 2. Invalid token -> 403
            client.newCall(Request.Builder().url("$baseOrigin/deadbeef/api/diagnostics").build()).execute().use { res ->
                assertEquals(403, res.code)
            }
            // 3. Valid token + normal mode -> 200 text/markdown with report
            client.newCall(Request.Builder().url("${phone.url}/api/diagnostics").build()).execute().use { res ->
                assertEquals(200, res.code)
                assertTrue(res.header("Content-Type").orEmpty().startsWith("text/markdown"))
                assertEquals(sampleReport, res.body!!.string())
            }
            // 4. POST not allowed -> 405
            client.newCall(
                Request.Builder()
                    .url("${phone.url}/api/diagnostics")
                    .post("{}".toRequestBody("application/json".toMediaType()))
                    .build(),
            ).execute().use { res ->
                assertEquals(405, res.code)
            }
            // 5. Valid token + partyMode = true -> 403 and report body never leaked
            partyMode = true
            client.newCall(Request.Builder().url("${phone.url}/api/diagnostics").build()).execute().use { res ->
                assertEquals(403, res.code)
                val body = res.body!!.string()
                assertFalse(body.contains("# PrismAura TV 诊断报告"))
            }
        } finally {
            phone.close()
        }
    }

    @Test
    fun sanitizeSafeIdentifierRedactsHeaderDumpsQueryParamsAndOpaqueTokens() {
        val headerDump = tv.prism.diagnostics.DiagnosticSanitizer.sanitizeSafeIdentifier(
            "Cookie: SESSDATA=secret_cookie_val; other=1",
        )
        assertFalse(headerDump.contains("secret_cookie_val"))
        assertFalse(headerDump.contains("SESSDATA"))

        val authDump = tv.prism.diagnostics.DiagnosticSanitizer.sanitizeSafeIdentifier(
            "Authorization: Bearer abcdef0123456789abcdef0123456789abcdef",
        )
        assertFalse(authDump.contains("abcdef0123456789"))

        val withQuery = tv.prism.diagnostics.DiagnosticSanitizer.sanitizeSafeIdentifier(
            "MySource?token=leak_123&uid=99",
        )
        assertEquals("MySource", withQuery)
        assertFalse(withQuery.contains("leak_123"))

        val withOpaque = tv.prism.diagnostics.DiagnosticSanitizer.sanitizeSafeIdentifier(
            "Plugin abcdef0123456789abcdef0123456789abcdef",
            maxLen = 64,
        )
        assertFalse(withOpaque.contains("abcdef0123456789"))
        assertTrue(withOpaque.contains("[REDACTED]"))

        assertEquals(
            "网易云音乐",
            tv.prism.diagnostics.DiagnosticSanitizer.sanitizeSafeIdentifier("网易云音乐"),
        )
    }
}
