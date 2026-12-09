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
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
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
import tv.prism.ui.formatDisplayDiagnostics
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.widgets.ApplyPrismDialogWindow
import tv.prism.ui.widgets.AuraIconButton
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismQrFrame
import tv.prism.ui.widgets.PrismQrState
import tv.prism.ui.widgets.PrismDialog
import tv.prism.ui.widgets.PrismSwitchRow
import tv.prism.ui.widgets.SettingsButton
import tv.prism.ui.widgets.SettingsCard
import tv.prism.ui.widgets.SettingsDivider
import tv.prism.ui.widgets.SettingsRow
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.prismDialogMotion
import tv.prism.ui.widgets.prismOpticalSurface
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberFocus
import tv.prism.ui.widgets.rememberPrismDialogReveal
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
    entry: FocusAnchor,
    entryEdge: Modifier,
    edgeToRail: Modifier,
    bodyFocusMemory: MutableState<FocusRequester?>,
    onExportReport: (displayProfile: String) -> Unit,
    onToggleLocalConsoleCapture: (Boolean) -> Unit,
    onClearLocalConsole: () -> Unit,
    onDisableDeveloperMode: () -> Unit,
) {
    val context = LocalContext.current
    val c = LocalPrismColors.current
    val profile = LocalDeviceProfile.current
    val effectiveDensity = LocalDensity.current
    val containerSize = LocalWindowInfo.current.containerSize
    val displayMetrics = context.resources.displayMetrics
    val baseDensity = Density(displayMetrics.density, effectiveDensity.fontScale)
    val rawPx = if (containerSize.width > 0 && containerSize.height > 0) {
        containerSize
    } else {
        IntSize(displayMetrics.widthPixels, displayMetrics.heightPixels)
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

    val consoleSwitchFocus = remember { FocusRequester() }
    var consoleSubFocused by remember { mutableStateOf(false) }
    LaunchedEffect(consoleCaptureEnabled) {
        if (!consoleCaptureEnabled && consoleSubFocused) {
            consoleSubFocused = false
            withFrameNanos { }
            runCatching { consoleSwitchFocus.requestFocus() }
        }
    }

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

    // Group 3: Plugin Runtime Health
    SettingsCard("音源运行时健康", "共 ${plugins.size} 个 · 已启用 ${plugins.count { it.enabled }} 个") {
        if (plugins.isEmpty()) {
            DiagEmptyNote("尚未安装音源插件")
        } else {
            plugins.forEachIndexed { index, plugin ->
                if (index > 0) SettingsDivider()
                val health = healthMap[plugin.id] ?: RuntimeDiagnostics.healthOf(plugin.id)
                val capsCount = DiagnosticsCollector.extractAllowlistedCapabilities(plugin.metadata).size
                val detail = buildList {
                    plugin.metadata.optString("version").takeIf { it.isNotBlank() }?.let { add("v$it") }
                    add(if (plugin.enabled) "已启用" else "已停用")
                    add("$capsCount 项能力")
                    if (health.lastErrorCode.isNotBlank()) add("异常：${health.lastErrorCode}")
                    if (health.lastLoadFailure.isNotBlank()) add(health.lastLoadFailure)
                }.joinToString(" · ")
                SettingsRow(plugin.displayName, detail) {
                    if (health.status != PluginHealthStatus.IDLE) {
                        PluginHealthPill(health)
                    } else {
                        Text("未使用", color = c.muted, fontSize = 12.sp, maxLines = 1)
                    }
                }
            }
        }
    }

    // Group 4: Playback & Audio Chain
    SettingsCard("播放器音频链路") {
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

    // Group 5: Memory & Cache Snapshot
    SettingsCard("内存与缓存快照") {
        val mem = memSnapshot
        DiagReadOnlyRow("JVM 堆内存", mem?.let { "${it.heapUsedMb} MB / ${it.heapMaxMb} MB" } ?: "…")
        SettingsDivider()
        DiagReadOnlyRow("图片缓存", mem?.let { formatDiagnosticBytes(it.imageCacheBytes) } ?: "…")
        SettingsDivider()
        DiagReadOnlyRow("播放地址缓存", mem?.let { formatDiagnosticBytes(it.mediaSourceCacheBytes) } ?: "…")
        SettingsDivider()
        DiagReadOnlyRow("临时与日志缓存", mem?.let { formatDiagnosticBytes(it.tempAndLogBytes) } ?: "…")
    }

    // Group 6: Recent Structured Events (capped at 30)
    SettingsCard("近期运行事件", "${events.size} / $MAX_DIAGNOSTIC_EVENTS 条") {
        if (events.isEmpty()) {
            DiagEmptyNote("暂无运行事件记录")
        } else {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                events.asReversed().forEach { ev ->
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
    SettingsCard("本机控制台异常（不导出）", if (consoleCaptureEnabled) "${consoleEntries.size} / $MAX_LOCAL_CONSOLE_ENTRIES 条" else "已关闭") {
        PrismSwitchRow(
            "本机记录插件控制台异常",
            consoleCaptureEnabled,
            onToggleLocalConsoleCapture,
            edgeToRail.focusRequester(consoleSwitchFocus).rememberFocus(bodyFocusMemory),
            description = "仅在内存中记录 console.warn / error（上限 $MAX_LOCAL_CONSOLE_ENTRIES 条，每条 ≤200 字）",
        )
        SettingsDivider()
        val light = c.panel.luminance() > .5f
        val warnTint = if (light) Color(0xFF9C6214) else Color(0xFFE5B567)
        Text(
            DIAGNOSTIC_CONSOLE_WARNING,
            color = warnTint,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
        )
        if (consoleCaptureEnabled) {
            Column(Modifier.onFocusChanged { consoleSubFocused = it.hasFocus }) {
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
                    consoleEntries.asReversed().forEach { item ->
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
}

@Composable
private fun DiagReadOnlyRow(label: String, value: String) {
    val c = LocalPrismColors.current
    SettingsRow(label) {
        Text(
            value,
            color = c.muted,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 380.dp),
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

    var lanUrl by remember { mutableStateOf<String?>(null) }
    var lanError by remember { mutableStateOf("") }

    DisposableEffect(reportMarkdown) {
        if (reportMarkdown == null) {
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
        val deviceProfile = LocalDeviceProfile.current
        val inputMode = LocalInputModeManager.current
        LaunchedEffect(Unit) {
            repeat(2) { withFrameNanos { } }
            inputMode.requestKeyboardModeIfRemote(deviceProfile)
            if (deviceProfile.touchFirst && inputMode.inputMode == InputMode.Touch) return@LaunchedEffect
            runCatching { doneFocus.requestFocus() }
        }
        val shape = RoundedCornerShape(20.dp)
        val qrPixels = with(LocalDensity.current) { 172.dp.roundToPx() }
        val qrBitmap = remember(lanUrl, qrPixels) {
            lanUrl?.let { runCatching { qrCodeBitmap(it, qrPixels, reserveCenter = true) }.getOrNull() }
        }
        val light = c.panel.luminance() > .5f
        val warnTint = if (light) Color(0xFF9C6214) else Color(0xFFE5B567)

        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val stackQr = maxWidth < 620.dp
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
                        .heightIn(max = (maxHeight - 24.dp).coerceAtLeast(260.dp))
                        .prismDialogMotion(reveal)
                        .prismOpticalSurface(shape, c, isDialog = true)
                        .verticalScroll(dialogScroll)
                        .padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text("导出脱敏诊断报告", color = c.foreground, fontSize = 20.sp, fontWeight = FontWeight.Medium)
                            Text("同一 Wi-Fi 下用手机扫码即可一键复制或下载 .md 报告", color = c.muted, fontSize = 12.sp)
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
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                    ) {
                        Text(DIAGNOSTIC_PRIVACY_DISCLAIMER, color = warnTint, fontSize = 12.sp, lineHeight = 17.sp)
                    }

                    val qrPanel = @Composable {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PrismQrFrame(
                                state = if (qrBitmap != null) PrismQrState.Waiting else PrismQrState.Loading,
                                showCenterBadge = qrBitmap != null,
                            ) {
                                Box(
                                    Modifier.size(184.dp)
                                        .background(if (qrBitmap != null) Color.White else c.background.copy(alpha = .75f))
                                        .padding(6.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (qrBitmap != null) {
                                        Image(
                                            qrBitmap.asImageBitmap(),
                                            contentDescription = "手机扫码查看并导出诊断报告",
                                            modifier = Modifier.size(172.dp),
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
                            mod.heightIn(min = 140.dp, max = 230.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(c.background.copy(alpha = .58f))
                                .border(1.dp, c.line.copy(alpha = .5f), RoundedCornerShape(12.dp))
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
                                modifier = Modifier.fillMaxWidth().verticalScroll(previewScroll).padding(12.dp),
                            )
                        }
                    }

                    if (stackQr) {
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
                            horizontalArrangement = Arrangement.spacedBy(18.dp),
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
                        PrismAction(
                            "关闭",
                            onDismiss,
                            Modifier.focusRequester(doneFocus).focusProperties { up = previewFocus; right = refreshFocus },
                            primary = true,
                        )
                        PrismAction(
                            "重新生成",
                            onRefresh,
                            Modifier.focusRequester(refreshFocus).focusProperties { up = previewFocus; left = doneFocus },
                            icon = "refresh",
                        )
                    }
                }
            }
        }
    }
}
