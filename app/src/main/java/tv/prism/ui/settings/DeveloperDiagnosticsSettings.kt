package tv.prism.ui.settings

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tv.prism.diagnostics.DIAGNOSTIC_CONSOLE_WARNING
import tv.prism.diagnostics.DIAGNOSTIC_PRIVACY_DISCLAIMER
import tv.prism.diagnostics.DiagnosticsCollector
import tv.prism.diagnostics.EnvironmentDiagnosticsSnapshot
import tv.prism.diagnostics.MAX_DIAGNOSTIC_EVENTS
import tv.prism.diagnostics.MAX_LOCAL_CONSOLE_ENTRIES
import tv.prism.diagnostics.MemoryCacheSnapshot
import tv.prism.diagnostics.PlaybackDiagnosticsSnapshot
import tv.prism.diagnostics.PluginHealthStatus
import tv.prism.diagnostics.RuntimeDiagnostics
import tv.prism.diagnostics.formatDiagnosticBytes
import tv.prism.diagnostics.formatLatencyMs
import tv.prism.remote.DiagnosticsReportServer
import tv.prism.remote.qrCodeBitmap
import tv.prism.sources.Plugin
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.formatDisplayDiagnostics
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.widgets.ApplyPrismDialogWindow
import tv.prism.ui.widgets.AuraIconButton
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.LocalShellTabActive
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismContentDialog
import tv.prism.ui.widgets.PrismDialog
import tv.prism.ui.widgets.PrismQrFrame
import tv.prism.ui.widgets.PrismQrState
import tv.prism.ui.widgets.PrismSwitchRow
import tv.prism.ui.widgets.RestoreFocusAfterDialog
import tv.prism.ui.widgets.SettingsButton
import tv.prism.ui.widgets.SettingsCard
import tv.prism.ui.widgets.SettingsDivider
import tv.prism.ui.widgets.SettingsRow
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.prismDialogMotion
import tv.prism.ui.widgets.prismOpticalSurface
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberFocus
import tv.prism.ui.widgets.rememberPrismDialogReveal
import tv.prism.ui.widgets.rowFocus
import tv.prism.ui.widgets.viewportScrollFade
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Settings -> 开发者诊断 (visible only when developerMode == true).
 * Fixed group order per AGENTS.md §2.4; wrapped by SettingsPage's
 * CompositionLocalProvider(LocalBringIntoViewSpec, LocalFocusRevealInScroll).
 */
@Composable
internal fun DeveloperDiagnosticsSettings(
    plugins: List<Plugin>,
    playbackSnapshot: PlaybackDiagnosticsSnapshot,
    loudnessTargetLufs: Int,
    pluginWorkerLimit: Int,
    automaticWorkers: Int,
    entry: FocusAnchor,
    entryEdge: Modifier,
    edgeToRail: Modifier,
    bodyFocusMemory: MutableState<FocusRequester?>,
    updatePreference: (String, String) -> Unit,
    onExportReport: (displayProfile: String) -> Unit,
    onToggleLocalConsoleCapture: (Boolean) -> Unit,
    onClearLocalConsole: () -> Unit,
    onDisableDeveloperMode: () -> Unit,
) {
    val context = LocalContext.current
    val c = LocalPrismColors.current
    val profile = LocalDeviceProfile.current
    val config = LocalConfiguration.current
    val effectiveDensity = LocalDensity.current
    val containerSize = LocalWindowInfo.current.containerSize
    val displayMetrics = context.resources.displayMetrics
    val baseDensity = Density(displayMetrics.density, effectiveDensity.fontScale)
    val rawPx = remember(config, containerSize) {
        val dm = context.resources.displayMetrics
        if (dm.widthPixels > 0 && dm.heightPixels > 0) {
            IntSize(dm.widthPixels, dm.heightPixels)
        } else {
            containerSize
        }
    }
    val windowDp = IntSize(
        (rawPx.width / effectiveDensity.density).roundToInt(),
        (rawPx.height / effectiveDensity.density).roundToInt(),
    )
    val displayDiagnostics = formatDisplayDiagnostics(profile, baseDensity, effectiveDensity, windowDp)

    var refreshNonce by remember { mutableIntStateOf(0) }
    var envSnapshot by remember { mutableStateOf<EnvironmentDiagnosticsSnapshot?>(null) }
    var memSnapshot by remember { mutableStateOf<MemoryCacheSnapshot?>(null) }

    LaunchedEffect(refreshNonce, displayDiagnostics) {
        val (env, mem) = withContext(Dispatchers.IO) {
            DiagnosticsCollector.collectEnvironment(context, displayDiagnostics) to
                DiagnosticsCollector.collectMemoryAndCache(context)
        }
        envSnapshot = env
        memSnapshot = mem
    }

    val healthMap by RuntimeDiagnostics.pluginHealth.collectAsState()
    val events by RuntimeDiagnostics.events.collectAsState()
    val consoleCaptureEnabled by RuntimeDiagnostics.localConsoleCaptureEnabled.collectAsState()
    val consoleEntries by RuntimeDiagnostics.localConsoleEntries.collectAsState()
    val eventTimeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }

    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val tabActive = LocalShellTabActive.current
    val inTouchMode = rememberInTouchMode()
    val latestInTouchMode by rememberUpdatedState(inTouchMode)
    val latestConsoleCapture by rememberUpdatedState(consoleCaptureEnabled)
    val consoleSwitchFocus = remember { FocusRequester() }
    var consoleSubFocused by remember { mutableStateOf(false) }
    LaunchedEffect(consoleCaptureEnabled, windowFocused, tabActive) {
        if (!consoleCaptureEnabled && consoleSubFocused && windowFocused && tabActive) {
            consoleSubFocused = false
            if (!latestInTouchMode) {
                withFrameNanos { }
                runCatching { consoleSwitchFocus.requestFocus() }
            }
        }
    }

    var pluginsInspectorOpen by remember { mutableStateOf(false) }
    var eventsInspectorOpen by remember { mutableStateOf(false) }
    var consoleInspectorOpen by remember { mutableStateOf(false) }
    val pluginsInspectorTrigger = remember { FocusRequester() }
    val eventsInspectorTrigger = remember { FocusRequester() }
    val consoleInspectorTrigger = remember { FocusRequester() }
    RestoreFocusAfterDialog(pluginsInspectorOpen, pluginsInspectorTrigger, fallback = { entry.requester }, enabled = tabActive)
    RestoreFocusAfterDialog(eventsInspectorOpen, eventsInspectorTrigger, fallback = { entry.requester }, enabled = tabActive)
    RestoreFocusAfterDialog(consoleInspectorOpen, consoleInspectorTrigger, fallback = { consoleSwitchFocus }, enabled = tabActive)

    SettingsCategoryBanner(
        title = "开发者诊断",
        subtitle = "运行环境、音源健康与脱敏诊断报告",
        warmVinyl = false,
        hideSubtitleOnShort = true,
    )
    // Group 1: Export & Refresh (fixed first focusable group)
    SettingsCard("诊断报告") {
        SettingsRow(
            "导出脱敏诊断报告",
            "仅包含结构化运行摘要，不含凭据、Cookie、歌名或本机控制台日志",
            modifier = Modifier.focusAnchor(entry).then(entryEdge).rememberFocus(bodyFocusMemory),
            onActivate = { onExportReport(displayDiagnostics) },
        ) {
            SettingsButton("查看 / 导出", { onExportReport(displayDiagnostics) }, icon = "qr", passive = true)
        }
        SettingsDivider()
        SettingsRow(
            "刷新运行快照",
            "重新统计 JVM 堆内存与缓存目录占用",
            modifier = edgeToRail.rememberFocus(bodyFocusMemory),
            onActivate = { refreshNonce++ },
        ) {
            SettingsButton("刷新", { refreshNonce++ }, icon = "refresh", passive = true)
        }
        SettingsDivider()
        Text(
            DIAGNOSTIC_PRIVACY_DISCLAIMER,
            color = c.muted,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
        )
    }

    // Group 2: Device & WebView Environment
    SettingsCard("设备与 WebView 环境") {
        DiagFocusableBlock(edgeToRail, bodyFocusMemory) {
            val env = envSnapshot
            DiagReadOnlyRow("应用版本", env?.let { "v${it.appVersionName} (${it.appVersionCode})" } ?: "…")
            SettingsDivider()
            DiagReadOnlyRow("系统与设备", env?.let { "${it.manufacturer} ${it.model} · Android ${it.androidRelease} (API ${it.androidSdkInt})" } ?: "…")
            SettingsDivider()
            DiagReadOnlyRow("屏幕与密度", env?.let { "${it.screenResolutionPx} @ ${it.screenDpi}dpi" } ?: "…")
            SettingsDivider()
            DiagReadOnlyRow("显示配置", env?.displayProfile ?: displayDiagnostics)
            SettingsDivider()
            DiagReadOnlyRow(
                "WebView 内核",
                env?.let { listOf(it.webViewPackage, it.webViewVersion).filter(String::isNotBlank).joinToString(" ").ifBlank { "未检测到 WebView" } } ?: "…",
            )
        }
    }

    // Group 3: Plugin Runtime Health
    val pluginHealthItems = remember(plugins, healthMap) {
        plugins.map { plugin ->
            val health = if (plugin.enabled) {
                healthMap[plugin.id] ?: RuntimeDiagnostics.healthOf(plugin.id)
            } else {
                tv.prism.diagnostics.PluginHealthSnapshot(plugin.id)
            }
            plugin to health
        }
    }
    val enabledCount = plugins.count { it.enabled }
    val disabledCount = plugins.size - enabledCount
    val healthyCount = pluginHealthItems.count { it.first.enabled && it.second.status == PluginHealthStatus.HEALTHY }
    val abnormalItems = remember(pluginHealthItems) {
        pluginHealthItems.filter { (plugin, health) ->
            plugin.enabled && (
                health.status == PluginHealthStatus.FAILING ||
                    health.status == PluginHealthStatus.SLOW ||
                    health.lastErrorCode.isNotBlank() ||
                    health.lastLoadFailure.isNotBlank()
                )
        }
    }
    val idleCount = (enabledCount - healthyCount - abnormalItems.count { it.first.enabled }).coerceAtLeast(0)
    SettingsCard("音源运行时健康", "共 ${plugins.size} 个 · 已启用 $enabledCount 个") {
        if (plugins.isEmpty()) {
            DiagFocusableBlock(edgeToRail, bodyFocusMemory) {
                DiagEmptyNote("尚未安装音源插件")
            }
        } else {
            SettingsRow(
                "查看全部音源状态（${plugins.size} 个）",
                buildList {
                    add("正常 $healthyCount")
                    add("异常/较慢 ${abnormalItems.size}")
                    add("未使用 $idleCount")
                    if (disabledCount > 0) add("已停用 $disabledCount")
                }.joinToString(" · "),
                modifier = edgeToRail.focusRequester(pluginsInspectorTrigger).rememberFocus(bodyFocusMemory),
                onActivate = { pluginsInspectorOpen = true },
            ) {
                SettingsButton("逐项查看", { pluginsInspectorOpen = true }, passive = true, trailingIcon = "chevR")
            }
            if (abnormalItems.isNotEmpty()) {
                abnormalItems.take(3).forEach { (plugin, health) ->
                    SettingsDivider()
                    SettingsRow(plugin.displayName, formatPluginDiagnosticDetail(plugin, health)) {
                        if (health.status != PluginHealthStatus.IDLE) {
                            PluginHealthPill(health)
                        } else {
                            Text("异常记录", color = c.danger, fontSize = 12.sp, maxLines = 1)
                        }
                    }
                }
            }
        }
    }

    // Group 4: Playback & Audio Chain
    SettingsCard("播放器音频链路") {
        DiagFocusableBlock(edgeToRail, bodyFocusMemory) {
            DiagReadOnlyRow("播放阶段", "${playbackSnapshot.phase}（${if (playbackSnapshot.isPlaying) "播放中" else "未播放"}）")
            SettingsDivider()
            DiagReadOnlyRow(
                "音源链路",
                playbackSnapshot.sourceRoute + if (playbackSnapshot.isSubstituteSource) "（替代源）" else "",
            )
            SettingsDivider()
            DiagReadOnlyRow("音质档位", playbackSnapshot.qualityTier.ifBlank { "无" })
            SettingsDivider()
            val fmt = playbackSnapshot.audioFormat
            val fmtText = if (fmt != null && (fmt.sampleMimeType.isNotBlank() || fmt.sampleRate > 0 || fmt.summaryLabel.isNotBlank())) {
                buildList {
                    if (fmt.sampleMimeType.isNotBlank()) add(fmt.sampleMimeType)
                    if (fmt.sampleRate > 0) add("${fmt.sampleRate}Hz")
                    if (fmt.channelCount > 0) add("${fmt.channelCount}ch")
                    if (fmt.bitrate > 0) add("${fmt.bitrate / 1000}kbps")
                    if (fmt.codecs.isNotBlank()) add(fmt.codecs)
                }.joinToString(" · ").ifBlank { fmt.summaryLabel }
            } else "无活跃音频轨"
            DiagReadOnlyRow("音频解码格式", fmtText)
        }
    }

    // Group 4.5: Current Loudness Processing (real :player audio pipeline state)
    SettingsCard("当前音频处理（响度）") {
        DiagFocusableBlock(edgeToRail, bodyFocusMemory) {
            val l = playbackSnapshot.loudness
            DiagReadOnlyRow("音量均衡", l?.status?.label ?: "功能关闭")
            SettingsDivider()
            DiagReadOnlyRow("数据来源", l?.source?.label ?: "无")
            SettingsDivider()
            DiagReadOnlyRow(
                "原始响度",
                l?.originalLoudnessLufs?.let { String.format(Locale.US, "%.1f LUFS", it) } ?: "无",
            )
            SettingsDivider()
            DiagReadOnlyRow("目标响度", "${l?.targetLufs ?: loudnessTargetLufs} LUFS")
            SettingsDivider()
            DiagReadOnlyRow(
                "原始峰值",
                l?.originalPeakDbfs?.let { String.format(Locale.US, "%+.1f dBTP", it) } ?: "无",
            )
            SettingsDivider()
            DiagReadOnlyRow(
                "实际应用增益",
                l?.let { String.format(Locale.US, "%+.1f dB", it.appliedGainDb) } ?: "+0.0 dB",
            )
            SettingsDivider()
            DiagReadOnlyRow("峰值限制", if (l?.peakLimited == true) "已触发" else "未触发")
        }
    }

    // Group 4.6: Developer Overrides (moved out of ordinary playback settings)
    SettingsCard("高级参数覆盖") {
        SettingsChoiceRow(
            "目标响度",
            tv.prism.playback.loudnessTargetLufsOptions,
            loudnessTargetLufs,
            { updatePreference("loudnessTargetLufs", it.toString()) },
            edgeToRail.rememberFocus(bodyFocusMemory),
            description = "音量均衡开启时的基准目标，默认 -16 LUFS",
        )
        SettingsDivider()
        val workerOptions = listOf(0 to "自动 · ${automaticWorkers} 个", 1 to "1 个", 2 to "2 个", 3 to "3 个", 4 to "4 个")
        SettingsChoiceRow(
            "搜索并发",
            workerOptions,
            pluginWorkerLimit,
            { updatePreference("pluginWorkerLimit", it.toString()) },
            edgeToRail.rememberFocus(bodyFocusMemory),
            description = "覆盖自动并发策略；调大更快，也更占内存",
        )
    }

    // Group 5: Memory & Cache Snapshot
    SettingsCard("内存与缓存快照") {
        DiagFocusableBlock(edgeToRail, bodyFocusMemory) {
            val mem = memSnapshot
            DiagReadOnlyRow("JVM 堆内存", mem?.let { "${it.heapUsedMb} MB / ${it.heapMaxMb} MB" } ?: "…")
            SettingsDivider()
            DiagReadOnlyRow("图片缓存", mem?.let { formatDiagnosticBytes(it.imageCacheBytes) } ?: "…")
            SettingsDivider()
            DiagReadOnlyRow("播放地址缓存", mem?.let { formatDiagnosticBytes(it.mediaSourceCacheBytes) } ?: "…")
            SettingsDivider()
            DiagReadOnlyRow("临时与日志缓存", mem?.let { formatDiagnosticBytes(it.tempAndLogBytes) } ?: "…")
        }
    }

    // Group 6: Recent Structured Events (capped at 30)
    SettingsCard("近期运行事件", "${events.size} / $MAX_DIAGNOSTIC_EVENTS 条") {
        if (events.isEmpty()) {
            DiagFocusableBlock(edgeToRail, bodyFocusMemory) {
                DiagEmptyNote("暂无运行事件记录")
            }
        } else {
            val reversedEvents = remember(events) { events.asReversed() }
            SettingsRow(
                "查看全部运行事件（${events.size} 条）",
                "按时间倒序逐条查看近期请求与播放事件明细",
                modifier = edgeToRail.focusRequester(eventsInspectorTrigger).rememberFocus(bodyFocusMemory),
                onActivate = { eventsInspectorOpen = true },
            ) {
                SettingsButton("查看明细", { eventsInspectorOpen = true }, passive = true, trailingIcon = "chevR")
            }
            SettingsDivider()
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                reversedEvents.take(5).forEach { ev ->
                    val ts = eventTimeFmt.format(Date(ev.timestampMs))
                    val dur = ev.durationMs?.let { " · ${formatLatencyMs(it)}" }.orEmpty()
                    val err = ev.errorCode.takeIf { it.isNotBlank() }?.let { " · err=$it" }.orEmpty()
                    Text(
                        "[$ts] ${ev.category.wireName} · ${ev.pluginName} · ${ev.action}$dur$err",
                        color = if (ev.errorCode.isNotBlank()) c.danger else c.foreground.copy(alpha = .85f),
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }

    // Group 7: Opt-in Local Plugin Console Errors (NEVER exported by default)
    val light = c.panel.luminance() > .5f
    val warnTint = if (light) Color(0xFF9C6214) else Color(0xFFE5B567)
    SettingsCard("本机控制台异常（不导出）", if (consoleCaptureEnabled) "${consoleEntries.size} / $MAX_LOCAL_CONSOLE_ENTRIES 条" else "已关闭") {
        PrismSwitchRow(
            "本机记录插件控制台异常",
            consoleCaptureEnabled,
            onToggleLocalConsoleCapture,
            edgeToRail.focusRequester(consoleSwitchFocus).rememberFocus(bodyFocusMemory),
            description = "仅在内存中记录 console.warn / error（上限 $MAX_LOCAL_CONSOLE_ENTRIES 条，每条 ≤200 字）",
        )
        SettingsDivider()
        Text(
            DIAGNOSTIC_CONSOLE_WARNING,
            color = warnTint,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
        )
        if (consoleCaptureEnabled) {
            Column(Modifier.onFocusChanged { if (it.hasFocus || latestConsoleCapture) consoleSubFocused = it.hasFocus }) {
                if (consoleEntries.isNotEmpty()) {
                    SettingsDivider()
                    SettingsRow(
                        "查看全部控制台记录（${consoleEntries.size} 条）",
                        "逐条浏览捕获到的 console.warn / console.error 输出",
                        modifier = edgeToRail.focusRequester(consoleInspectorTrigger).rememberFocus(bodyFocusMemory),
                        onActivate = { consoleInspectorOpen = true },
                    ) {
                        SettingsButton("查看记录", { consoleInspectorOpen = true }, passive = true, trailingIcon = "chevR")
                    }
                }
                SettingsDivider()
                SettingsRow(
                    "清空本机控制台记录",
                    "立即清空当前内存中的插件警告与错误",
                    modifier = edgeToRail.rememberFocus(bodyFocusMemory),
                    onActivate = onClearLocalConsole,
                ) {
                    SettingsButton("清空", onClearLocalConsole, icon = "trash", passive = true)
                }
            }
            SettingsDivider()
            if (consoleEntries.isEmpty()) {
                DiagEmptyNote("尚未捕获到 console.warn / console.error 输出")
            } else {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    consoleEntries.asReversed().take(5).forEach { item ->
                        val ts = eventTimeFmt.format(Date(item.timestampMs))
                        Text(
                            "[$ts] [${item.level}] ${item.pluginName}: ${item.message}",
                            color = if (item.level == "ERROR") c.danger else warnTint,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }

    // Group 8: Developer Mode Toggle
    SettingsCard("开发者模式") {
        PrismSwitchRow(
            "开发者模式",
            true,
            { enabled -> if (!enabled) onDisableDeveloperMode() },
            edgeToRail.rememberFocus(bodyFocusMemory),
            description = "关闭后隐藏本页面并清空本机控制台记录",
        )
    }

    if (pluginsInspectorOpen) {
        PluginHealthInspectorDialog(
            items = pluginHealthItems,
            abnormalItems = abnormalItems,
            healthyCount = healthyCount,
            onDismiss = { pluginsInspectorOpen = false },
        )
    }

    if (eventsInspectorOpen) {
        val inTouchMode = rememberInTouchMode()
        val lines = remember(events) {
            events.asReversed().map { ev ->
                val ts = eventTimeFmt.format(Date(ev.timestampMs))
                val dur = ev.durationMs?.let { " · ${formatLatencyMs(it)}" }.orEmpty()
                val err = ev.errorCode.takeIf { it.isNotBlank() }?.let { " · err=$it" }.orEmpty()
                "[$ts] ${ev.category.wireName} · ${ev.pluginName} · ${ev.action}$dur$err" to (ev.errorCode.isNotBlank())
            }
        }
        DiagnosticLogInspectorDialog(
            title = "近期运行事件",
            subtitle = "共 ${lines.size} 条" + if (inTouchMode) "" else " · 方向键上下逐条浏览",
            entries = lines,
            normalColor = c.foreground.copy(alpha = .90f),
            highlightColor = c.danger,
            onDismiss = { eventsInspectorOpen = false },
        )
    }

    if (consoleInspectorOpen) {
        val lines = remember(consoleEntries) {
            consoleEntries.asReversed().map { item ->
                val ts = eventTimeFmt.format(Date(item.timestampMs))
                "[$ts] [${item.level}] ${item.pluginName}: ${item.message}" to (item.level == "ERROR")
            }
        }
        DiagnosticLogInspectorDialog(
            title = "本机控制台记录",
            subtitle = "共 ${lines.size} 条 · 仅保存在内存中，不会随报告导出",
            entries = lines,
            normalColor = warnTint,
            highlightColor = c.danger,
            onDismiss = { consoleInspectorOpen = false },
        )
    }
}

private fun formatPluginDiagnosticDetail(
    plugin: Plugin,
    health: tv.prism.diagnostics.PluginHealthSnapshot,
): String {
    val capsCount = DiagnosticsCollector.extractAllowlistedCapabilities(plugin.metadata).size
    return buildList {
        plugin.metadata.optString("version").takeIf { it.isNotBlank() }?.let { add("v${it.removePrefix("v")}") }
        add(if (plugin.enabled) "已启用" else "已停用")
        add("$capsCount 项能力")
        if (health.lastErrorCode.isNotBlank()) add("异常：${health.lastErrorCode}")
        if (health.lastLoadFailure.isNotBlank()) add(health.lastLoadFailure)
    }.joinToString(" · ")
}

@Composable
private fun DiagFocusableBlock(
    edgeToRail: Modifier,
    bodyFocusMemory: MutableState<FocusRequester?>,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth()
            .then(edgeToRail)
            .rememberFocus(bodyFocusMemory)
            .keepFocusVisible()
            .rowFocus(cornerRadius = 12.dp)
            .focusable(),
        content = content,
    )
}

@Composable
private fun PluginHealthInspectorDialog(
    items: List<Pair<Plugin, tv.prism.diagnostics.PluginHealthSnapshot>>,
    abnormalItems: List<Pair<Plugin, tv.prism.diagnostics.PluginHealthSnapshot>>,
    healthyCount: Int,
    onDismiss: () -> Unit,
) {
    val c = LocalPrismColors.current
    val inTouchMode = rememberInTouchMode()
    var onlyAbnormal by remember { mutableStateOf(false) }
    val displayed = if (onlyAbnormal && abnormalItems.isNotEmpty()) abnormalItems else items
    val firstRowFocus = remember { FocusRequester() }
    val filterFocus = remember { FocusRequester() }
    val closeFocus = remember { FocusRequester() }
    PrismContentDialog(
        title = "音源运行时健康（${items.size} 个）",
        subtitle = "正常 $healthyCount · 异常/较慢 ${abnormalItems.size}" + if (inTouchMode) "" else " · 方向键上下逐项查看",
        onDismiss = onDismiss,
        initialFocus = if (displayed.isNotEmpty()) firstRowFocus else closeFocus,
        width = 680.dp,
        closeFocus = closeFocus,
    ) {
        if (abnormalItems.isNotEmpty()) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PrismAction(
                    if (onlyAbnormal) "显示全部（${items.size}）" else "仅看异常/较慢（${abnormalItems.size}）",
                    { onlyAbnormal = !onlyAbnormal },
                    Modifier.focusRequester(filterFocus),
                    primary = onlyAbnormal,
                )
            }
        }
        Column(
            Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            displayed.forEachIndexed { idx, (plugin, health) ->
                Row(
                    Modifier.fillMaxWidth()
                        .then(if (idx == 0) Modifier.focusRequester(firstRowFocus) else Modifier)
                        .keepFocusVisible()
                        .rowFocus(cornerRadius = 10.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(c.lift)
                        .border(1.dp, c.line, RoundedCornerShape(10.dp))
                        .focusable()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        "%02d".format(idx + 1),
                        color = c.muted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            plugin.displayName,
                            color = if (plugin.enabled) c.foreground else c.muted,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            formatPluginDiagnosticDetail(plugin, health),
                            color = c.muted,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (!plugin.enabled) {
                        Text("已停用", color = c.muted, fontSize = 12.sp, maxLines = 1)
                    } else if (health.status != PluginHealthStatus.IDLE) {
                        PluginHealthPill(health)
                    } else {
                        Text("未使用", color = c.muted, fontSize = 12.sp, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticLogInspectorDialog(
    title: String,
    subtitle: String,
    entries: List<Pair<String, Boolean>>,
    normalColor: Color,
    highlightColor: Color,
    onDismiss: () -> Unit,
) {
    val c = LocalPrismColors.current
    val firstRowFocus = remember { FocusRequester() }
    val closeFocus = remember { FocusRequester() }
    PrismContentDialog(
        title = title,
        subtitle = subtitle,
        onDismiss = onDismiss,
        initialFocus = if (entries.isNotEmpty()) firstRowFocus else closeFocus,
        width = 720.dp,
        closeFocus = closeFocus,
    ) {
        Column(
            Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            entries.forEachIndexed { idx, (line, highlighted) ->
                Box(
                    Modifier.fillMaxWidth()
                        .then(if (idx == 0) Modifier.focusRequester(firstRowFocus) else Modifier)
                        .keepFocusVisible()
                        .rowFocus(cornerRadius = 10.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(c.lift)
                        .border(1.dp, c.line, RoundedCornerShape(10.dp))
                        .focusable()
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                ) {
                    Text(
                        line,
                        color = if (highlighted) highlightColor else normalColor,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }
}

@Composable
private fun DiagReadOnlyRow(label: String, value: String) {
    val c = LocalPrismColors.current
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            label,
            color = c.foreground,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            lineHeight = 21.sp,
            maxLines = 1,
            softWrap = false,
        )
        Text(
            value,
            color = c.muted,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            textAlign = TextAlign.End,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun DiagEmptyNote(text: String) {
    val c = LocalPrismColors.current
    Text(
        text,
        color = c.muted,
        fontSize = 12.sp,
        lineHeight = 18.sp,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
    )
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun DiagnosticsExportDialog(
    reportMarkdown: String?,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalPrismColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val closeFocus = remember { FocusRequester() }
    val previewFocus = remember { FocusRequester() }
    val refreshFocus = remember { FocusRequester() }
    val doneFocus = remember { FocusRequester() }
    val previewScroll = rememberScrollState()

    val outerProfile = LocalDeviceProfile.current
    var lanUrl by remember { mutableStateOf<String?>(null) }
    var lanError by remember { mutableStateOf("") }
    var copiedReport by remember(reportMarkdown) { mutableStateOf(false) }

    DisposableEffect(reportMarkdown, outerProfile.isHandset) {
        if (reportMarkdown == null || outerProfile.isHandset) {
            lanUrl = null
            lanError = ""
            onDispose { }
        } else {
            val server = runCatching { DiagnosticsReportServer(context, reportMarkdown) }
                .onFailure { lanError = it.message ?: "局域网不可用" }
                .getOrNull()
            lanUrl = server?.url
            if (server != null) lanError = ""
            onDispose { runCatching { server?.close() } }
        }
    }

    PrismDialog(onDismissRequest = onDismiss) {
        ApplyPrismDialogWindow()
        val reveal by rememberPrismDialogReveal()
        val viewport = LocalPrismViewport.current
        val deviceProfile = LocalDeviceProfile.current
        val inputMode = LocalInputModeManager.current
        val inTouchMode = rememberInTouchMode()
        val latestInTouchMode by rememberUpdatedState(inTouchMode)
        val view = androidx.compose.ui.platform.LocalView.current
        val windowFocused = LocalWindowInfo.current.isWindowFocused
        var didInitialFocus by remember { mutableStateOf(false) }
        LaunchedEffect(windowFocused) {
            if (!windowFocused || didInitialFocus) return@LaunchedEffect
            inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
            if (latestInTouchMode) {
                didInitialFocus = true
                return@LaunchedEffect
            }
            repeat(4) {
                withFrameNanos { }
                inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                if (latestInTouchMode) {
                    didInitialFocus = true
                    return@LaunchedEffect
                }
                if (runCatching { doneFocus.requestFocus() }.getOrDefault(false)) {
                    didInitialFocus = true
                    return@LaunchedEffect
                }
            }
        }
        val shape = RoundedCornerShape(20.dp)
        val qrPixels = with(LocalDensity.current) { 172.dp.roundToPx() }
        val qrBitmap = remember(lanUrl, qrPixels) {
            lanUrl?.let { runCatching { qrCodeBitmap(it, qrPixels, reserveCenter = true) }.getOrNull() }
        }
        val light = c.panel.luminance() > .5f
        val warnTint = if (light) Color(0xFF9C6214) else Color(0xFFE5B567)

        val stackQr = viewport.windowWidth < 500.dp || viewport.isPortrait
        val shortWindow = viewport.isShortHeight
        val compactBtn = viewport.isCompactWidth || shortWindow
        val qrImageSize = when {
            !stackQr && shortWindow -> 112.dp
            !stackQr && viewport.windowWidth < 680.dp -> 136.dp
            stackQr -> if (shortWindow) 116.dp else 156.dp
            else -> 172.dp
        }
        val qrOuterSize = qrImageSize + 12.dp
        val dialogScroll = rememberScrollState()
        val revealSpec = rememberEdgeBringIntoViewSpec(12.dp)
        CompositionLocalProvider(
            LocalBringIntoViewSpec provides revealSpec,
            LocalFocusRevealInScroll provides true,
        ) {
            Column(
                Modifier.padding(horizontal = 16.dp)
                    .widthIn(max = 780.dp)
                    .fillMaxWidth()
                    .heightIn(max = (viewport.availableHeight - 16.dp).coerceAtLeast(112.dp))
                    .prismDialogMotion(reveal)
                    .prismOpticalSurface(shape, c, isDialog = true)
                    .viewportScrollFade(dialogScroll)
                    .verticalScroll(dialogScroll)
                    .padding(if (compactBtn) 18.dp else 22.dp),
                verticalArrangement = Arrangement.spacedBy(if (shortWindow) 10.dp else 14.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            "导出脱敏诊断报告",
                            color = c.foreground,
                            fontSize = if (compactBtn) 18.sp else 20.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            if (deviceProfile.isHandset) "脱敏诊断摘要已生成，可直接复制文本"
                            else "同一 Wi-Fi 下用手机扫码即可一键复制或下载 .md 报告",
                            color = c.muted,
                            fontSize = 12.sp,
                        )
                    }
                    AuraIconButton(
                        "close",
                        "关闭",
                        onDismiss,
                        Modifier.focusRequester(closeFocus).focusProperties { down = previewFocus },
                    )
                }

                Box(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(warnTint.copy(alpha = .10f))
                        .border(1.dp, warnTint.copy(alpha = .28f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = if (shortWindow) 7.dp else 9.dp),
                ) {
                    Text(DIAGNOSTIC_PRIVACY_DISCLAIMER, color = warnTint, fontSize = 12.sp, lineHeight = 17.sp)
                }

                val qrPanel = @Composable {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(if (shortWindow) 6.dp else 8.dp),
                    ) {
                        PrismQrFrame(
                            state = if (qrBitmap != null) PrismQrState.Waiting else PrismQrState.Loading,
                            showCenterBadge = qrBitmap != null,
                        ) {
                            Box(
                                Modifier.size(qrOuterSize)
                                    .background(if (qrBitmap != null) Color.White else c.background.copy(alpha = .75f))
                                    .padding(6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (qrBitmap != null) {
                                    Image(
                                        qrBitmap.asImageBitmap(),
                                        contentDescription = "手机扫码查看并导出诊断报告",
                                        modifier = Modifier.size(qrImageSize),
                                    )
                                } else {
                                    Text(
                                        if (reportMarkdown == null) "正在生成…" else lanError.ifBlank { "未连接局域网" },
                                        color = c.muted,
                                        fontSize = 12.sp,
                                        modifier = Modifier.padding(10.dp),
                                    )
                                }
                            }
                        }
                        Text(
                            if (lanUrl != null) "手机扫码复制或下载" else "也可在手机遥控 → 设置中导出",
                            color = c.muted,
                            fontSize = 11.sp,
                            maxLines = 1,
                        )
                    }
                }

                val previewBox = @Composable { mod: Modifier ->
                    Box(
                        mod.heightIn(min = if (shortWindow) 96.dp else 140.dp, max = if (shortWindow) 156.dp else 230.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(c.lift)
                            .border(1.dp, c.line, RoundedCornerShape(12.dp))
                            .focusRequester(previewFocus)
                            .focusProperties { up = closeFocus; down = doneFocus }
                            .auraFocus(RoundedCornerShape(12.dp), 1f)
                            .onPreviewKeyEvent { event ->
                                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                val delta = when (event.key) {
                                    Key.DirectionDown -> 88
                                    Key.DirectionUp -> -88
                                    else -> return@onPreviewKeyEvent false
                                }
                                if ((delta > 0 && previewScroll.canScrollForward) || (delta < 0 && previewScroll.canScrollBackward)) {
                                    scope.launch { previewScroll.scrollTo((previewScroll.value + delta).coerceIn(0, previewScroll.maxValue)) }
                                    true
                                } else false
                            }
                            .focusable(),
                    ) {
                        Text(
                            reportMarkdown ?: "正在生成结构化诊断摘要…",
                            color = c.foreground.copy(alpha = .88f),
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.fillMaxWidth()
                                .viewportScrollFade(previewScroll)
                                .verticalScroll(previewScroll)
                                .padding(12.dp),
                        )
                    }
                }

                if (deviceProfile.isHandset) {
                    previewBox(Modifier.fillMaxWidth())
                } else if (stackQr) {
                    Column(
                        Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        qrPanel()
                        previewBox(Modifier.fillMaxWidth())
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(if (shortWindow) 14.dp else 18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        qrPanel()
                        previewBox(Modifier.weight(1f))
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (deviceProfile.isHandset && !reportMarkdown.isNullOrBlank()) {
                        PrismAction(
                            if (copiedReport) "已复制报告" else "复制报告",
                            {
                                val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                cm?.setPrimaryClip(android.content.ClipData.newPlainText("prismaura_diagnostics", reportMarkdown))
                                copiedReport = true
                            },
                            primary = true,
                            compact = compactBtn,
                        )
                    }
                    PrismAction(
                        "关闭",
                        onDismiss,
                        Modifier.focusRequester(doneFocus).focusProperties { up = previewFocus; right = refreshFocus },
                        primary = !deviceProfile.isHandset,
                        compact = compactBtn,
                    )
                    PrismAction(
                        "重新生成",
                        onRefresh,
                        Modifier.focusRequester(refreshFocus).focusProperties { up = previewFocus; left = doneFocus },
                        icon = "refresh",
                        compact = compactBtn,
                    )
                }
            }
        }
    }
}
