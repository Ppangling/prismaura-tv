package tv.prism.diagnostics

import android.content.Context
import android.os.Build
import android.webkit.WebView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import tv.prism.BuildConfig
import tv.prism.sources.Plugin
import tv.prism.ui.DeviceProfile
import tv.prism.ui.formatDisplayDiagnostics
import tv.prism.ui.physicalDisplayPixels
import tv.prism.ui.resolveDeviceProfile
import tv.prism.ui.resolveEffectiveDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

const val DIAGNOSTIC_PRIVACY_DISCLAIMER =
    "仅采集结构化运行摘要并已过滤凭据字段，但插件异常消息仍可能含第三方文本，公开提交 Issue 前请快速核对。"

const val DIAGNOSTIC_CONSOLE_WARNING =
    "注意：本机控制台记录仅用于临时排障，原始输出可能包含账号凭据、Cookie 或令牌，不包含在默认导出的诊断报告中，请勿截屏或公开分享。"

const val SLOW_SOURCE_LATENCY_MS = 2_000L
const val MAX_DIAGNOSTIC_EVENTS = 30
const val MAX_LOCAL_CONSOLE_ENTRIES = 50
const val MAX_LOCAL_CONSOLE_CHARS = 200

enum class PluginHealthStatus(val label: String) {
    HEALTHY("正常"),
    SLOW("偏慢"),
    FAILING("近期异常"),
    IDLE("未使用"),
}

data class PluginHealthSnapshot(
    val pluginId: String,
    val status: PluginHealthStatus = PluginHealthStatus.IDLE,
    val recentLatencyMs: Long? = null,
    val consecutiveFailures: Int = 0,
    val lastErrorCategory: String = "",
    val lastErrorCode: String = "",
    val lastLoadFailure: String = "",
    val lastUpdatedAtMs: Long = 0L,
) {
    fun badgeLabel(): String? = when (status) {
        PluginHealthStatus.IDLE -> null
        PluginHealthStatus.FAILING -> status.label
        PluginHealthStatus.SLOW -> recentLatencyMs?.let { "${status.label} · ${formatLatencyMs(it)}" } ?: status.label
        PluginHealthStatus.HEALTHY -> recentLatencyMs?.let { "${status.label} · ${formatLatencyMs(it)}" } ?: status.label
    }

    fun alertBadgeLabel(): String? =
        if (status == PluginHealthStatus.FAILING) status.label else null

    fun diagnosticsLabel(): String = badgeLabel() ?: status.label
}

enum class DiagnosticEventCategory(val wireName: String) {
    PLUGIN_LOAD("PLUGIN_LOAD"),
    PLUGIN_CALL("PLUGIN_CALL"),
    PLAYBACK_STATE("PLAYBACK_STATE"),
    SOURCE_RECOVERY("SOURCE_RECOVERY"),
    AUDIO_FOCUS("AUDIO_FOCUS"),
    NETWORK("NETWORK"),
}

data class DiagnosticEvent(
    val timestampMs: Long,
    val category: DiagnosticEventCategory,
    val pluginName: String,
    val action: String,
    val durationMs: Long? = null,
    val errorCode: String = "",
    val loadFailureSummary: String = "",
) {
    fun detailSuffix(): String = buildString {
        durationMs?.let { append(" · ").append(formatLatencyMs(it)) }
        if (errorCode.isNotBlank()) append(" · err=").append(errorCode)
        if (loadFailureSummary.isNotBlank()) append(" · 加载失败摘要：").append(loadFailureSummary)
    }
}

data class ConsoleErrorEntry(
    val timestampMs: Long,
    val level: String,
    val pluginName: String,
    val message: String,
)

data class WebViewPackageSnapshot(
    val packageName: String,
    val versionName: String,
) {
    val summary: String
        get() = if (packageName.isBlank() && versionName.isBlank()) {
            "未检测到 WebView"
        } else {
            listOf(packageName, versionName).filter { it.isNotBlank() }.joinToString(" ")
        }
}

data class EnvironmentDiagnosticsSnapshot(
    val appVersionName: String,
    val appVersionCode: Int,
    val androidRelease: String,
    val androidSdkInt: Int,
    val manufacturer: String,
    val model: String,
    val screenResolutionPx: String,
    val screenDpi: Int,
    val displayProfile: String,
    val webViewPackage: String,
    val webViewVersion: String,
)

data class AudioFormatSnapshot(
    val sampleMimeType: String = "",
    val sampleRate: Int = -1,
    val channelCount: Int = -1,
    val bitrate: Int = -1,
    val codecs: String = "",
    val summaryLabel: String = "",
)

data class PlaybackDiagnosticsSnapshot(
    val phase: String = "Idle",
    val isPlaying: Boolean = false,
    val isSubstituteSource: Boolean = false,
    val sourceRoute: String = "无",
    val qualityTier: String = "",
    val audioFormat: AudioFormatSnapshot? = null,
    val loudness: tv.prism.playback.LoudnessProcessingSnapshot? = null,
)

data class MemoryCacheSnapshot(
    val heapUsedMb: Long,
    val heapMaxMb: Long,
    val imageCacheBytes: Long,
    val mediaSourceCacheBytes: Long,
    val tempAndLogBytes: Long,
    val totalCacheBytes: Long,
)

data class PluginDiagnosticSummary(
    val name: String,
    val version: String,
    val enabled: Boolean,
    val capabilityKeys: List<String>,
    val health: PluginHealthSnapshot,
)

fun formatLatencyMs(ms: Long): String {
    val clamped = ms.coerceAtLeast(1L)
    return if (clamped < 1_000L) {
        "${clamped}ms"
    } else {
        String.format(Locale.US, "%.1fs", clamped / 1_000.0)
    }
}

fun formatDiagnosticBytes(bytes: Long): String = when {
    bytes >= 1L shl 30 -> String.format(Locale.US, "%.1f GB", bytes / 1_073_741_824.0)
    bytes >= 1L shl 20 -> String.format(Locale.US, "%.1f MB", bytes / 1_048_576.0)
    bytes >= 1L shl 10 -> String.format(Locale.US, "%d KB", bytes / 1_024L)
    else -> "${bytes.coerceAtLeast(0L)} B"
}

object DiagnosticSanitizer {
    private val urlPattern = Regex("https?://[^\\s\"'<>()\\[\\]{}]+", RegexOption.IGNORE_CASE)
    private val queryParamPattern = Regex("[?&][A-Za-z0-9_.-]{1,40}=[^\\s&\"'<>]+")
    private val headerDumpPattern = Regex(
        "(?i)\\b(cookie|set-cookie|authorization|proxy-authorization)[\"']?\\s*[:=].*",
    )
    private val credentialPairPattern = Regex(
        // Quoted values may contain escaped delimiters. Stop at the closing quote or end of line.
        """(?i)\b(bearer|(?<!unexpected )token|token(?=[:=])|access_token|refresh_token|secret|password|passwd|sessdata|musickey|authst|keyst|apikey|api_key|cardkey|x-api-key|key|ck)["']?\s*[:=]\s*""" +
            """(?:"(?:\\[^\r\n]|[^"\\\r\n])*+"?|'(?:\\[^\r\n]|[^'\\\r\n])*+'?|[^\s,;"'<>]+)""",
    )
    private val longOpaqueTokenPattern = Regex("[A-Za-z0-9+/_=-]{32,}")
    private val httpStatusPattern = Regex("\\b(?:HTTP\\s*|status\\s*(?:code)?\\s*[:=]?\\s*|Response code:\\s*)([45]\\d{2})\\b", RegexOption.IGNORE_CASE)
    private val jsErrorTypePattern = Regex("\\b(SyntaxError|ReferenceError|TypeError|RangeError|URIError|EvalError)\\b")

    fun classifyError(
        rawMessage: String?,
        throwable: Throwable? = null,
        isLoadFailure: Boolean = false,
    ): Pair<String, String> {
        val text = rawMessage.orEmpty().trim()
        val lower = text.lowercase(Locale.ROOT)
        httpStatusPattern.find(text)?.groupValues?.getOrNull(1)?.let { code ->
            val category = if (code.startsWith("5")) "HTTP_5XX" else "HTTP_4XX"
            return category to "HTTP_$code"
        }
        if (isLoadFailure || jsErrorTypePattern.containsMatchIn(text) ||
            lower.contains("unexpected token") || lower.contains("syntax") ||
            text.contains("预检失败") || text.contains("加载失败") ||
            text.contains("插件格式无效") || text.contains("音源格式无效")
        ) {
            val jsType = jsErrorTypePattern.find(text)?.groupValues?.getOrNull(1)
            val code = jsType?.uppercase(Locale.ROOT) ?: "LOAD_FAILED"
            return "SYNTAX_OR_LOAD" to code
        }
        if (throwable is java.net.SocketTimeoutException || lower.contains("timeout") || text.contains("超时")) {
            return "TIMEOUT" to "TIMEOUT"
        }
        if (throwable is javax.net.ssl.SSLException || throwable is java.security.cert.CertificateException ||
            text.contains("系统时间") || lower.contains("ssl") || lower.contains("handshake") || lower.contains("cert")
        ) {
            return "SSL_CLOCK" to "SSL_ERROR"
        }
        if (text.contains("WebView") || text.contains("运行环境无法启动")) {
            return "WEBVIEW" to "WEBVIEW_UNAVAILABLE"
        }
        if (text.contains("沙箱") || text.contains("插件进程已退出")) {
            return "SANDBOX" to "SANDBOX_RECYCLED"
        }
        if (text.contains("数据过大") || text.contains("请求体过大") || text.contains("响应过大")) {
            return "IPC_LIMIT" to "PAYLOAD_LIMIT"
        }
        if (text.contains("网络") || lower.contains("network") || lower.contains("econn") ||
            lower.contains("enotfound") || lower.contains("dns") || lower.contains("host") ||
            throwable is java.io.IOException
        ) {
            return "NETWORK" to "NETWORK_ERROR"
        }
        if (text.contains("DRM") || text.contains("加密") || text.contains("解码") || text.contains("音频")) {
            return "DRM_OR_CODEC" to "MEDIA_ERROR"
        }
        if (text.contains("不支持") || text.contains("未返回")) {
            return "UNSUPPORTED" to "UNSUPPORTED_OR_EMPTY"
        }
        return "PLUGIN_ERROR" to "EXECUTION_FAILED"
    }

    /** Produces a short, redacted summary safe for load/syntax diagnostics without leaking URLs or credentials. */
    fun sanitizeLoadFailureSummary(rawMessage: String?): String {
        val raw = rawMessage.orEmpty().trim()
        if (raw.isEmpty()) return ""
        val jsType = jsErrorTypePattern.find(raw)?.groupValues?.getOrNull(1)
        val cleaned = raw
            .replace(urlPattern, "[URL]")
            .replace(headerDumpPattern, "$1=[REDACTED]")
            .replace(queryParamPattern, "")
            .replace(credentialPairPattern, "$1=[REDACTED]")
            .replace(longOpaqueTokenPattern, "[REDACTED]")
            .replace(Regex("[\\r\\n\\t]+"), " ")
            .replace(Regex("\\s{2,}"), " ")
            .trim()
            .take(80)
        return when {
            cleaned.isBlank() -> jsType ?: "LOAD_FAILED"
            jsType != null && !cleaned.contains(jsType) -> "$jsType: $cleaned".take(80)
            else -> cleaned
        }
    }

    fun sanitizeSafeIdentifier(raw: String?, maxLen: Int = 48): String {
        val text = raw.orEmpty()
            .replace(urlPattern, "")
            .replace(headerDumpPattern, "")
            .replace(queryParamPattern, "")
            .replace(credentialPairPattern, "")
            .replace(longOpaqueTokenPattern, "[REDACTED]")
            .replace(Regex("[\\r\\n\\t]+"), " ")
            .replace(Regex("\\s{2,}"), " ")
            .trim()
        return text.take(maxLen).ifBlank { "-" }
    }
}

fun classifyPluginHealth(
    recentLatencyMs: Long?,
    consecutiveFailures: Int,
    lastLoadFailure: String = "",
    slowThresholdMs: Long = SLOW_SOURCE_LATENCY_MS,
): PluginHealthStatus = when {
    lastLoadFailure.isNotBlank() || consecutiveFailures >= 1 -> PluginHealthStatus.FAILING
    recentLatencyMs == null || recentLatencyMs <= 0L -> PluginHealthStatus.IDLE
    recentLatencyMs > slowThresholdMs -> PluginHealthStatus.SLOW
    else -> PluginHealthStatus.HEALTHY
}

/**
 * Passive runtime diagnostics tracker (in-memory only, zero synthetic probing).
 * Collects allowlisted operational telemetry from real plugin loads, calls, and playback transitions.
 */
class DiagnosticsTracker(
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private val pluginNames = HashMap<String, String>()
    private val disabledPluginIds = HashSet<String>()
    private val healthById = LinkedHashMap<String, PluginHealthSnapshot>()
    private val eventBuffer = ArrayDeque<DiagnosticEvent>(MAX_DIAGNOSTIC_EVENTS + 1)
    private val consoleBuffer = ArrayDeque<ConsoleErrorEntry>(MAX_LOCAL_CONSOLE_ENTRIES + 1)

    private val _pluginHealth = MutableStateFlow<Map<String, PluginHealthSnapshot>>(emptyMap())
    val pluginHealth: StateFlow<Map<String, PluginHealthSnapshot>> = _pluginHealth.asStateFlow()

    private val _events = MutableStateFlow<List<DiagnosticEvent>>(emptyList())
    val events: StateFlow<List<DiagnosticEvent>> = _events.asStateFlow()

    private val _localConsoleCaptureEnabled = MutableStateFlow(false)
    val localConsoleCaptureEnabled: StateFlow<Boolean> = _localConsoleCaptureEnabled.asStateFlow()

    private val _localConsoleEntries = MutableStateFlow<List<ConsoleErrorEntry>>(emptyList())
    val localConsoleEntries: StateFlow<List<ConsoleErrorEntry>> = _localConsoleEntries.asStateFlow()

    fun isLocalConsoleCaptureEnabled(): Boolean = _localConsoleCaptureEnabled.value

    fun setLocalConsoleCaptureEnabled(enabled: Boolean) {
        synchronized(lock) {
            _localConsoleCaptureEnabled.value = enabled
            if (!enabled) {
                consoleBuffer.clear()
                _localConsoleEntries.value = emptyList()
            }
        }
    }

    fun clearLocalConsoleEntries() {
        synchronized(lock) {
            consoleBuffer.clear()
            _localConsoleEntries.value = emptyList()
        }
    }

    fun updatePluginNames(plugins: List<Plugin>) {
        synchronized(lock) {
            pluginNames.clear()
            disabledPluginIds.clear()
            plugins.forEach {
                pluginNames[it.id] = it.displayName
                if (!it.enabled) disabledPluginIds.add(it.id)
            }
            val enabledIds = plugins.filter { it.enabled }.mapTo(HashSet()) { it.id }
            val removed = healthById.keys.retainAll(enabledIds)
            if (removed) _pluginHealth.value = LinkedHashMap(healthById)
        }
    }

    /** Seed historical passive search latencies without marking plugins as failing. */
    fun seedLatencies(latencies: Map<String, Long>) {
        if (latencies.isEmpty()) return
        synchronized(lock) {
            var changed = false
            latencies.forEach { (pluginId, rawMs) ->
                if (pluginId.isBlank() || rawMs <= 0L || pluginId in disabledPluginIds) return@forEach
                val existing = healthById[pluginId]
                if (existing == null || (existing.status == PluginHealthStatus.IDLE && existing.recentLatencyMs == null)) {
                    val status = classifyPluginHealth(rawMs, consecutiveFailures = 0)
                    healthById[pluginId] = PluginHealthSnapshot(
                        pluginId = pluginId,
                        status = status,
                        recentLatencyMs = rawMs,
                        lastUpdatedAtMs = clockMs(),
                    )
                    changed = true
                }
            }
            if (changed) _pluginHealth.value = LinkedHashMap(healthById)
        }
    }

    fun healthOf(pluginId: String): PluginHealthSnapshot =
        synchronized(lock) { healthById[pluginId] ?: PluginHealthSnapshot(pluginId) }

    fun recordPluginCallSuccess(
        pluginId: String,
        method: String,
        durationMs: Long,
        pluginNameOverride: String? = null,
    ) {
        val now = clockMs()
        val safeDuration = durationMs.coerceAtLeast(1L)
        val safeMethod = DiagnosticSanitizer.sanitizeSafeIdentifier(method, 32)
        val category = if (method == "describe") DiagnosticEventCategory.PLUGIN_LOAD else DiagnosticEventCategory.PLUGIN_CALL
        synchronized(lock) {
            val resolvedName = resolvePluginNameLocked(pluginId, pluginNameOverride)
            if (pluginId.isNotBlank() && method != "clearCookies" && pluginId !in disabledPluginIds) {
                val previous = healthById[pluginId]
                val smoothed = previous?.recentLatencyMs?.let { (it * 2L + safeDuration) / 3L } ?: safeDuration
                val nextStatus = classifyPluginHealth(smoothed, consecutiveFailures = 0, lastLoadFailure = "")
                healthById[pluginId] = PluginHealthSnapshot(
                    pluginId = pluginId,
                    status = nextStatus,
                    recentLatencyMs = smoothed,
                    consecutiveFailures = 0,
                    lastErrorCategory = "",
                    lastErrorCode = "",
                    lastLoadFailure = "",
                    lastUpdatedAtMs = now,
                )
                _pluginHealth.value = LinkedHashMap(healthById)
            }
            appendEventLocked(
                DiagnosticEvent(
                    timestampMs = now,
                    category = category,
                    pluginName = resolvedName,
                    action = safeMethod,
                    durationMs = safeDuration,
                    errorCode = "",
                ),
            )
        }
    }

    fun recordPluginCallFailure(
        pluginId: String,
        method: String,
        durationMs: Long,
        errorMessage: String?,
        throwable: Throwable? = null,
        isLoadFailure: Boolean = false,
        pluginNameOverride: String? = null,
    ) {
        val now = clockMs()
        val safeDuration = durationMs.coerceAtLeast(1L)
        val safeMethod = DiagnosticSanitizer.sanitizeSafeIdentifier(method, 32)
        val effectiveLoadFailure = isLoadFailure || method == "describe"
        val (errorCategory, errorCode) = DiagnosticSanitizer.classifyError(errorMessage, throwable, effectiveLoadFailure)
        val loadSummary = if (effectiveLoadFailure || errorCategory == "SYNTAX_OR_LOAD") {
            DiagnosticSanitizer.sanitizeLoadFailureSummary(errorMessage)
        } else ""
        val eventCategory = when {
            effectiveLoadFailure || errorCategory == "SYNTAX_OR_LOAD" -> DiagnosticEventCategory.PLUGIN_LOAD
            errorCategory in setOf("NETWORK", "TIMEOUT", "SSL_CLOCK", "HTTP_4XX", "HTTP_5XX") -> DiagnosticEventCategory.NETWORK
            else -> DiagnosticEventCategory.PLUGIN_CALL
        }
        synchronized(lock) {
            val resolvedName = resolvePluginNameLocked(pluginId, pluginNameOverride)
            if (pluginId.isNotBlank() && method != "clearCookies" && pluginId !in disabledPluginIds) {
                val previous = healthById[pluginId]
                val nextFailures = (previous?.consecutiveFailures ?: 0) + 1
                val keptLoadFailure = loadSummary.ifBlank { previous?.lastLoadFailure.orEmpty() }
                healthById[pluginId] = PluginHealthSnapshot(
                    pluginId = pluginId,
                    status = classifyPluginHealth(previous?.recentLatencyMs, nextFailures, keptLoadFailure),
                    recentLatencyMs = previous?.recentLatencyMs,
                    consecutiveFailures = nextFailures,
                    lastErrorCategory = errorCategory,
                    lastErrorCode = errorCode,
                    lastLoadFailure = keptLoadFailure,
                    lastUpdatedAtMs = now,
                )
                _pluginHealth.value = LinkedHashMap(healthById)
            }
            appendEventLocked(
                DiagnosticEvent(
                    timestampMs = now,
                    category = eventCategory,
                    pluginName = resolvedName,
                    action = safeMethod,
                    durationMs = safeDuration,
                    errorCode = errorCode,
                    loadFailureSummary = loadSummary,
                ),
            )
        }
    }

    fun recordEvent(
        category: DiagnosticEventCategory,
        pluginName: String = "-",
        action: String,
        durationMs: Long? = null,
        errorCode: String = "",
    ) {
        val now = clockMs()
        val safePlugin = DiagnosticSanitizer.sanitizeSafeIdentifier(pluginName, 40)
        val safeAction = DiagnosticSanitizer.sanitizeSafeIdentifier(action, 40)
        val safeError = if (errorCode.isBlank()) "" else DiagnosticSanitizer.sanitizeSafeIdentifier(errorCode, 32)
        synchronized(lock) {
            appendEventLocked(
                DiagnosticEvent(
                    timestampMs = now,
                    category = category,
                    pluginName = safePlugin,
                    action = safeAction,
                    durationMs = durationMs?.coerceAtLeast(0L),
                    errorCode = safeError,
                ),
            )
        }
    }

    /**
     * Opt-in ONLY local console capture for Developer Mode.
     * Accepts ONLY WARN/ERROR when enabled, truncates to <= 200 chars, caps at 50 entries.
     * NEVER included in the default exported diagnostic report.
     */
    fun recordLocalConsoleMessage(level: String, pluginId: String, rawMessage: String) {
        val normalizedLevel = level.trim().uppercase(Locale.ROOT)
        if (normalizedLevel != "WARN" && normalizedLevel != "ERROR") return
        val cleaned = rawMessage
            .replace(Regex("[\\r\\n\\t]+"), " ")
            .trim()
            .take(MAX_LOCAL_CONSOLE_CHARS)
        if (cleaned.isEmpty()) return
        val now = clockMs()
        synchronized(lock) {
            if (!_localConsoleCaptureEnabled.value) return
            val resolvedName = resolvePluginNameLocked(pluginId, null)
            consoleBuffer.addLast(
                ConsoleErrorEntry(
                    timestampMs = now,
                    level = normalizedLevel,
                    pluginName = resolvedName,
                    message = cleaned,
                ),
            )
            while (consoleBuffer.size > MAX_LOCAL_CONSOLE_ENTRIES) {
                consoleBuffer.removeFirst()
            }
            _localConsoleEntries.value = consoleBuffer.toList()
        }
    }

    fun eventsSnapshot(): List<DiagnosticEvent> = synchronized(lock) { eventBuffer.toList() }

    fun localConsoleSnapshot(): List<ConsoleErrorEntry> = synchronized(lock) { consoleBuffer.toList() }

    fun resetForTest() {
        synchronized(lock) {
            pluginNames.clear()
            healthById.clear()
            eventBuffer.clear()
            consoleBuffer.clear()
            _localConsoleCaptureEnabled.value = false
            _pluginHealth.value = emptyMap()
            _events.value = emptyList()
            _localConsoleEntries.value = emptyList()
        }
    }

    private fun resolvePluginNameLocked(pluginId: String, overrideName: String?): String {
        val candidate = overrideName?.takeIf { it.isNotBlank() }
            ?: pluginNames[pluginId]?.takeIf { it.isNotBlank() }
            ?: if (pluginId.isBlank()) "未命名音源" else pluginId.take(12)
        return DiagnosticSanitizer.sanitizeSafeIdentifier(candidate, 40)
    }

    private fun appendEventLocked(event: DiagnosticEvent) {
        eventBuffer.addLast(event)
        while (eventBuffer.size > MAX_DIAGNOSTIC_EVENTS) {
            eventBuffer.removeFirst()
        }
        _events.value = eventBuffer.toList()
    }
}

val RuntimeDiagnostics = DiagnosticsTracker()

object DiagnosticsCollector {
    private val ALLOWLISTED_CAPABILITY_KEYS = listOf(
        "search",
        "recommendSheets",
        "topLists",
        "topDetail",
        "artistWorks",
        "albumInfo",
        "sheetInfo",
        "lyric",
        "mvSource",
        "importSheet",
        "importItem",
        "loginQr",
        "renewLogin",
        "hotSearch",
        "accountInfo",
        "userPlaylists",
        "dailyRecommend",
        "personalRadar",
    )

    fun resolveWebViewPackage(context: Context): WebViewPackageSnapshot = runCatching {
        val provider = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WebView.getCurrentWebViewPackage()
        } else {
            listOf("com.google.android.webview", "com.android.webview", "com.android.chrome")
                .firstNotNullOfOrNull { pkg ->
                    runCatching { context.packageManager.getPackageInfo(pkg, 0) }.getOrNull()
                }
        }
        WebViewPackageSnapshot(
            packageName = provider?.packageName.orEmpty(),
            versionName = provider?.versionName.orEmpty(),
        )
    }.getOrDefault(WebViewPackageSnapshot("", ""))

    fun collectEnvironment(
        context: Context,
        displayProfileOverride: String? = null,
    ): EnvironmentDiagnosticsSnapshot {
        val dm = context.resources.displayMetrics
        val physicalPx = physicalDisplayPixels(context)
        val profile: DeviceProfile = resolveDeviceProfile(context)
        val baseDensity = Density(dm.density, context.resources.configuration.fontScale)
        val effectiveDensity = resolveEffectiveDensity(context, profile, baseDensity, physicalPx)
        val windowDp = IntSize(
            (dm.widthPixels / effectiveDensity.density).roundToInt(),
            (dm.heightPixels / effectiveDensity.density).roundToInt(),
        )
        val displayProfile = displayProfileOverride?.takeIf { it.isNotBlank() }
            ?: formatDisplayDiagnostics(profile, baseDensity, effectiveDensity, windowDp)
        val pkgInfo = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
        val versionName = pkgInfo?.versionName?.takeIf { it.isNotBlank() } ?: BuildConfig.VERSION_NAME
        @Suppress("DEPRECATION")
        val versionCode = if (pkgInfo != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pkgInfo.longVersionCode.toInt()
        } else {
            pkgInfo?.versionCode ?: BuildConfig.VERSION_CODE
        }
        val webView = resolveWebViewPackage(context)
        return EnvironmentDiagnosticsSnapshot(
            appVersionName = versionName,
            appVersionCode = versionCode,
            androidRelease = Build.VERSION.RELEASE.orEmpty(),
            androidSdkInt = Build.VERSION.SDK_INT,
            manufacturer = Build.MANUFACTURER.orEmpty(),
            model = Build.MODEL.orEmpty(),
            screenResolutionPx = "${physicalPx.width}×${physicalPx.height}",
            screenDpi = dm.densityDpi,
            displayProfile = displayProfile,
            webViewPackage = webView.packageName,
            webViewVersion = webView.versionName,
        )
    }

    fun collectMemoryAndCache(context: Context): MemoryCacheSnapshot {
        val runtime = Runtime.getRuntime()
        val usedMb = ((runtime.totalMemory() - runtime.freeMemory()).coerceAtLeast(0L)) / (1024L * 1024L)
        val maxMb = (runtime.maxMemory().coerceAtLeast(0L)) / (1024L * 1024L)
        val cacheDir = context.cacheDir
        val imageDir = File(cacheDir, "image_cache")
        val mediaDir = File(cacheDir, "media-sources")
        val imageBytes = safeDirSize(imageDir)
        val mediaBytes = safeDirSize(mediaDir)
        val totalCache = safeDirSize(cacheDir)
        val crashLogBytes = runCatching {
            context.filesDir.listFiles()
                ?.filter { it.isFile && it.name.startsWith("crash-") && it.name.endsWith(".txt") }
                ?.sumOf { it.length() } ?: 0L
        }.getOrDefault(0L)
        val otherCacheBytes = (totalCache - imageBytes - mediaBytes).coerceAtLeast(0L)
        return MemoryCacheSnapshot(
            heapUsedMb = usedMb,
            heapMaxMb = maxMb,
            imageCacheBytes = imageBytes,
            mediaSourceCacheBytes = mediaBytes,
            tempAndLogBytes = otherCacheBytes + crashLogBytes,
            totalCacheBytes = totalCache,
        )
    }

    fun extractAllowlistedCapabilities(metadata: JSONObject): List<String> =
        ALLOWLISTED_CAPABILITY_KEYS.filter { metadata.optBoolean(it) }

    /**
     * Allowlist-only plugin summary extraction.
     * Deliberately NEVER reads plugin.variables, plugin.url, plugin.origin, plugin.source, or metadata.srcUrl.
     */
    fun summarizePlugins(
        plugins: List<Plugin>,
        tracker: DiagnosticsTracker = RuntimeDiagnostics,
    ): List<PluginDiagnosticSummary> = plugins.map { plugin ->
        PluginDiagnosticSummary(
            name = DiagnosticSanitizer.sanitizeSafeIdentifier(plugin.displayName, 48),
            version = DiagnosticSanitizer.sanitizeSafeIdentifier(plugin.metadata.optString("version"), 24)
                .let { if (it == "-") "未知" else it },
            enabled = plugin.enabled,
            capabilityKeys = extractAllowlistedCapabilities(plugin.metadata),
            health = if (plugin.enabled) tracker.healthOf(plugin.id) else PluginHealthSnapshot(plugin.id),
        )
    }

    private fun safeDirSize(dir: File): Long = runCatching {
        if (!dir.exists()) 0L
        else dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }.getOrDefault(0L)
}

/**
 * Pure allowlist Markdown report generator.
 * Takes ONLY structured safe snapshots; never accepts user variables, cookies, URLs, song titles,
 * search queries, or local developer console buffers.
 */
object DiagnosticReportBuilder {
    fun buildMarkdown(
        environment: EnvironmentDiagnosticsSnapshot,
        plugins: List<PluginDiagnosticSummary>,
        playback: PlaybackDiagnosticsSnapshot,
        memory: MemoryCacheSnapshot,
        events: List<DiagnosticEvent>,
        generatedAtMs: Long = System.currentTimeMillis(),
    ): String {
        val timeFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US)
        val eventTimeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)
        return buildString {
            appendLine("# PrismAura TV 诊断报告")
            appendLine()
            appendLine("> $DIAGNOSTIC_PRIVACY_DISCLAIMER")
            appendLine()
            appendLine("- 生成时间：${timeFmt.format(Date(generatedAtMs))}")
            appendLine()

            appendLine("## 1. 设备与 WebView 环境")
            appendLine("- 应用版本：${environment.appVersionName} (${environment.appVersionCode})")
            appendLine("- 系统版本：Android ${environment.androidRelease} (API ${environment.androidSdkInt})")
            appendLine("- 设备型号：${environment.manufacturer} ${environment.model}".trim())
            appendLine("- 屏幕参数：${environment.screenResolutionPx} @ ${environment.screenDpi}dpi")
            appendLine("- 显示配置：${environment.displayProfile}")
            val webViewText = listOf(environment.webViewPackage, environment.webViewVersion)
                .filter { it.isNotBlank() }
                .joinToString(" ")
                .ifBlank { "未检测到 WebView" }
            appendLine("- WebView 内核：$webViewText")
            appendLine()

            appendLine("## 2. 音源运行时健康（共 ${plugins.size} 个，已启用 ${plugins.count { it.enabled }} 个）")
            if (plugins.isEmpty()) {
                appendLine("- 未安装音源插件")
            } else {
                plugins.forEach { plugin ->
                    val enabledText = if (plugin.enabled) "已启用" else "已停用"
                    val capsText = plugin.capabilityKeys.ifEmpty { listOf("无声明") }.joinToString(", ")
                    val healthText = if (plugin.enabled) plugin.health.diagnosticsLabel() else "已停用"
                    val errorDetail = buildList {
                        if (plugin.health.lastErrorCategory.isNotBlank() || plugin.health.lastErrorCode.isNotBlank()) {
                            val code = listOf(plugin.health.lastErrorCategory, plugin.health.lastErrorCode)
                                .filter { it.isNotBlank() }
                                .distinct()
                                .joinToString("/")
                            add("最近异常：$code")
                        }
                        if (plugin.health.lastLoadFailure.isNotBlank()) {
                            add("加载失败摘要：${plugin.health.lastLoadFailure}")
                        }
                    }.joinToString("；")
                    append("- **${plugin.name}** (v${plugin.version}) · $enabledText · 健康状态：$healthText")
                    if (errorDetail.isNotBlank()) append(" · $errorDetail")
                    appendLine()
                    appendLine("  - 能力键：`[$capsText]`")
                }
            }
            appendLine()

            appendLine("## 3. 播放器音频链路")
            appendLine("- 播放阶段：${playback.phase}（${if (playback.isPlaying) "播放中" else "未播放"}）")
            appendLine("- 音源链路：${playback.sourceRoute}${if (playback.isSubstituteSource) "（替代源）" else ""}")
            appendLine("- 音质档位：${playback.qualityTier.ifBlank { "无" }}")
            val format = playback.audioFormat
            if (format != null && (format.sampleMimeType.isNotBlank() || format.sampleRate > 0 || format.summaryLabel.isNotBlank())) {
                val parts = buildList {
                    if (format.sampleMimeType.isNotBlank()) add("mime=${format.sampleMimeType}")
                    if (format.sampleRate > 0) add("sampleRate=${format.sampleRate}Hz")
                    if (format.channelCount > 0) add("channels=${format.channelCount}")
                    if (format.bitrate > 0) add("bitrate=${format.bitrate}bps")
                    if (format.codecs.isNotBlank()) add("codecs=${format.codecs}")
                }.joinToString(", ")
                appendLine("- 音频解码格式：${parts.ifBlank { format.summaryLabel }}")
            } else {
                appendLine("- 音频解码格式：无活跃音频轨")
            }
            playback.loudness?.let { l ->
                val lufsStr = l.originalLoudnessLufs?.let { String.format(Locale.US, "%.1f LUFS", it) } ?: "无"
                val peakStr = l.originalPeakDbfs?.let { String.format(Locale.US, "%+.1f dBTP", it) } ?: "无"
                val gainStr = String.format(Locale.US, "%+.1f dB", l.appliedGainDb)
                appendLine("- 音量均衡：${l.status.label}（来源=${l.source.label}，原始=$lufsStr，目标=${l.targetLufs} LUFS，峰值=$peakStr，增益=$gainStr，峰值限制=${if (l.peakLimited) "已触发" else "未触发"}）")
            }
            appendLine()

            appendLine("## 4. 内存与缓存快照")
            appendLine("- JVM 堆内存：${memory.heapUsedMb} MB / ${memory.heapMaxMb} MB")
            appendLine("- 图片缓存：${formatDiagnosticBytes(memory.imageCacheBytes)}")
            appendLine("- 播放地址缓存：${formatDiagnosticBytes(memory.mediaSourceCacheBytes)}")
            appendLine("- 临时与日志缓存：${formatDiagnosticBytes(memory.tempAndLogBytes)}")
            appendLine("- 缓存目录总计：${formatDiagnosticBytes(memory.totalCacheBytes)}")
            appendLine()

            val boundedEvents = events.takeLast(MAX_DIAGNOSTIC_EVENTS)
            appendLine("## 5. 近期运行事件（${boundedEvents.size} / $MAX_DIAGNOSTIC_EVENTS）")
            if (boundedEvents.isEmpty()) {
                appendLine("- 暂无事件记录")
            } else {
                boundedEvents.forEach { ev ->
                    val ts = eventTimeFmt.format(Date(ev.timestampMs))
                    appendLine("- `[$ts]` `${ev.category.wireName}` · ${ev.pluginName} · `${ev.action}`${ev.detailSuffix()}")
                }
            }
        }.trimEnd() + "\n"
    }
}
