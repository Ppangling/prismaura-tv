package tv.prism.ui.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.withFrameNanos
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import org.json.JSONObject
import tv.prism.remote.PhoneInput
import tv.prism.remote.qrCodeBitmap
import tv.prism.sources.Plugin
import tv.prism.sources.isCredentialKey
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.widgets.ApplyPrismDialogWindow
import tv.prism.ui.widgets.AuraIconButton
import tv.prism.ui.widgets.Input
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PlatformIcon
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismContentDialog
import tv.prism.ui.widgets.PrismDialog
import tv.prism.ui.widgets.PrismQrFrame
import tv.prism.ui.widgets.PrismQrState
import tv.prism.ui.widgets.SettingsButton
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.prismDialogMotion
import tv.prism.ui.widgets.prismOpticalSurface
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberPrismDialogReveal
import tv.prism.ui.widgets.revealRow
import tv.prism.ui.widgets.viewportScrollFade

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun PluginManualConfigDialog(
    plugin: Plugin,
    entries: List<Pair<JSONObject, String>>,
    values: SnapshotStateMap<String, String>,
    saving: Boolean,
    error: String,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
) {
    val c = LocalPrismColors.current
    val scope = rememberCoroutineScope()
    val fieldFocuses = remember(plugin.id, entries.size) { List(entries.size) { FocusRequester() } }
    val manualCloseFocus = remember(plugin.id) { FocusRequester() }
    val manualSaveFocus = remember(plugin.id) { FocusRequester() }
    PrismDialog(onDismissRequest = onDismiss) {
        ApplyPrismDialogWindow()
        val reveal by rememberPrismDialogReveal()
        val context = LocalContext.current
        val motion = LocalAuraMotion.current
        val density = LocalDensity.current
        val viewport = LocalPrismViewport.current
        val deviceProfile = LocalDeviceProfile.current
        val inTouchMode = rememberInTouchMode()
        val latestInTouchMode by rememberUpdatedState(inTouchMode)
        val view = LocalView.current
        val qrPixels = with(density) { 176.dp.roundToPx() }
        val themeName = remember(c) {
            when {
                c.background.luminance() > .5f -> "porcelain"
                c.accent == c.foreground -> "mono"
                else -> "gold"
            }
        }
        val fieldPairs = remember(entries) {
            entries.map { (field, key) ->
                key to field.optString("title").ifBlank { field.optString("name").ifBlank { key } }
            }
        }
        var inlineUrl by remember(plugin.id) { mutableStateOf<String?>(null) }
        var inlineError by remember(plugin.id) { mutableStateOf("") }
        var formOpened by remember(plugin.id) { mutableStateOf(false) }
        var formSubmitted by remember(plugin.id) { mutableStateOf(false) }
        DisposableEffect(plugin.id, themeName, deviceProfile.isHandset) {
            formOpened = false
            formSubmitted = false
            inlineError = ""
            if (deviceProfile.isHandset) {
                inlineUrl = null
                return@DisposableEffect onDispose { }
            }
            val session = runCatching {
                PhoneInput(
                    context = context,
                    fields = fieldPairs,
                    initialValues = values.filterKeys { !isCredentialKey(it) },
                    formTitle = "配置 · ${plugin.displayName}",
                    formMessage = "留空的配置项不修改，发送后回到电视点「保存配置」。",
                    theme = themeName,
                    allowRepeatSubmit = true,
                    onClientActivity = { _, kind -> if (kind == "page") formOpened = true },
                ) { submitted ->
                    var anyChanged = false
                    submitted.forEach { (key, value) ->
                        if (value.isNotBlank() && key in values) {
                            values[key] = value
                            anyChanged = true
                        }
                    }
                    if (anyChanged) {
                        formSubmitted = true
                        if (!latestInTouchMode) {
                            scope.launch {
                                repeat(2) { withFrameNanos { } }
                                runCatching { manualSaveFocus.requestFocus() }
                            }
                        }
                    }
                }
            }.onFailure {
                inlineUrl = null
                inlineError = it.message ?: "局域网不可用"
            }.getOrNull()
            inlineUrl = session?.url
            onDispose { session?.close() }
        }
        val qrState = when {
            inlineUrl == null && inlineError.isNotBlank() -> PrismQrState.Failed
            inlineUrl == null -> PrismQrState.Loading
            formSubmitted -> PrismQrState.Confirmed
            formOpened -> PrismQrState.Scanned
            else -> PrismQrState.Waiting
        }
        val liveStatus = when (qrState) {
            PrismQrState.Confirmed -> "已回填配置 · 请保存"
            PrismQrState.Scanned -> "手机已打开 · 等待发送…"
            PrismQrState.Failed -> inlineError.ifBlank { "暂无法生成二维码" }
            else -> "手机扫码快捷粘贴填写"
        }
        val dotTarget = when (qrState) {
            PrismQrState.Confirmed -> Color(0xFF6DD486)
            PrismQrState.Scanned -> c.accent
            PrismQrState.Failed -> c.danger
            else -> c.muted.copy(alpha = .7f)
        }
        val dotColor by animateColorAsState(dotTarget, tween(if (motion) 240 else 0), label = "manual qr dot")
        val qrBitmap = remember(inlineUrl, qrPixels) {
            inlineUrl?.let { runCatching { qrCodeBitmap(it, qrPixels, reserveCenter = true) }.getOrNull() }
        }
        val manualWindowFocused = LocalWindowInfo.current.isWindowFocused
        val manualInputMode = LocalInputModeManager.current
        LaunchedEffect(plugin.id, manualWindowFocused) {
            if (!manualWindowFocused) return@LaunchedEffect
            manualInputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
            if (latestInTouchMode) return@LaunchedEffect
            repeat(4) {
                withFrameNanos {}
                manualInputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                if (latestInTouchMode) return@LaunchedEffect
                if (runCatching { fieldFocuses.first().requestFocus() }.getOrDefault(false)) return@LaunchedEffect
            }
        }
        var showQr by remember(plugin.id, deviceProfile.touchFirst) {
            mutableStateOf(!deviceProfile.touchFirst)
        }
        val qrToggleFocus = remember { FocusRequester() }
        val stackQr = viewport.windowWidth < 500.dp || viewport.isPortrait
        val shortWindow = viewport.isShortHeight
        val compactStage = viewport.isCompactStageHeight
        val compactTitle = viewport.isCompactWidth
        val hideWideQrForIme = !stackQr && viewport.imeOpen && viewport.availableHeight < 260.dp
        val qrOuterSize = when {
            !stackQr && shortWindow -> 120.dp
            !stackQr && viewport.windowWidth < 700.dp -> 132.dp
            stackQr -> 116.dp
            compactStage -> 148.dp
            else -> 188.dp
        }
        val qrInnerSize = qrOuterSize - 12.dp
        val dialogShape = RoundedCornerShape(20.dp)

        /* 状态胶囊的最大宽度：比二维码区域左右各宽一点，长错误文案只省略，不会把输入区挤窄。 */
        val statusCapsuleMax = maxOf(qrOuterSize, 188.dp) + 96.dp
        val qrBox = @Composable { boxMod: Modifier ->
            Column(
                boxMod,
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (shortWindow) 6.dp else 8.dp),
            ) {
                PrismQrFrame(
                    state = qrState,
                    showCenterBadge = qrBitmap != null,
                    onConfirmationFinished = null,
                ) {
                    Box(
                        Modifier.size(qrOuterSize)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (qrBitmap != null) Color.White else c.background.copy(alpha = .6f))
                            .padding(6.dp)
                            .semantics { contentDescription = "手机代填音源配置" },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (qrBitmap != null) {
                            Image(
                                qrBitmap.asImageBitmap(),
                                contentDescription = "手机代填音源配置",
                                modifier = Modifier.size(qrInnerSize),
                            )
                        } else {
                            Text(
                                inlineError.ifBlank { "局域网未连接" },
                                color = c.muted,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(8.dp),
                            )
                        }
                    }
                }
                if (!stackQr) {
                    Row(
                        Modifier.widthIn(max = statusCapsuleMax)
                            .clip(RoundedCornerShape(999.dp))
                            .background(c.background.copy(alpha = .55f))
                            .border(1.dp, dotColor.copy(alpha = .35f), RoundedCornerShape(999.dp))
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        Box(Modifier.size(6.dp).clip(CircleShape).background(dotColor))
                        Text(
                            liveStatus,
                            color = c.foreground,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                }
            }
        }
        val titleBar = @Composable {
            val filledCount = entries.count { values[it.second].orEmpty().isNotBlank() }
            Column(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "手动配置 · ${plugin.displayName}",
                        color = c.foreground,
                        fontSize = if (compactTitle || shortWindow || (stackQr && showQr)) 17.sp else 20.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (deviceProfile.touchFirst && !deviceProfile.isHandset) {
                        Spacer(Modifier.width(8.dp))
                        SettingsButton(
                            if (showQr) "收起扫码" else "扫码填写",
                            { showQr = !showQr },
                            Modifier.focusRequester(qrToggleFocus).focusProperties {
                                down = fieldFocuses.first()
                                right = manualCloseFocus
                            },
                            icon = "qr",
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    AuraIconButton(
                        "close",
                        "取消手动配置",
                        onDismiss,
                        Modifier.focusRequester(manualCloseFocus).focusProperties {
                            if (deviceProfile.touchFirst && !deviceProfile.isHandset) left = qrToggleFocus
                            down = fieldFocuses.first()
                        },
                    )
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = if (compactTitle || shortWindow) 3.dp else 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "${entries.size} 项 · 已填 $filledCount",
                        color = c.muted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (!inTouchMode && !stackQr && !compactTitle) {
                        Text("确定键开始输入，方向键离开", color = c.muted, fontSize = 11.sp, maxLines = 1)
                    } else if ((!showQr || hideWideQrForIme) && formSubmitted) {
                        Text("已回填配置 · 请保存", color = c.accent, fontSize = 11.sp, maxLines = 1)
                    }
                }
            }
        }
        val manualRevealSpec = rememberEdgeBringIntoViewSpec(12.dp)
        val narrowScroll = rememberScrollState()
        val wideFormScroll = rememberScrollState()
        var focusedFieldIndex by remember(entries.size) { mutableIntStateOf(-1) }
        val fieldBringIntoView = remember(entries.size) { List(entries.size) { BringIntoViewRequester() } }
        val imeBottom = WindowInsets.ime.getBottom(density)
        LaunchedEffect(imeBottom, viewport.imeOpen, focusedFieldIndex) {
            if ((imeBottom > 0 || viewport.imeOpen) && focusedFieldIndex in fieldBringIntoView.indices) {
                withFrameNanos { }
                runCatching { fieldBringIntoView[focusedFieldIndex].bringIntoView() }
            }
        }
        val formFieldsContent = @Composable {
            Column(
                Modifier.fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = if (shortWindow) 8.dp else 12.dp),
                verticalArrangement = Arrangement.spacedBy(if (shortWindow) 10.dp else 12.dp),
            ) {
                entries.forEachIndexed { position, (field, key) ->
                    val title = field.optString("title").ifBlank { field.optString("name").ifBlank { key } }
                    val secret = isCredentialKey(key)
                    val filled = values[key].orEmpty().isNotBlank()
                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .padding(vertical = 2.dp)
                            .bringIntoViewRequester(fieldBringIntoView[position])
                            .onFocusChanged { if (it.hasFocus) focusedFieldIndex = position }
                            .revealRow(),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                title,
                                color = c.foreground,
                                fontSize = 14.sp,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                if (filled) "已填写" else "未填写",
                                color = if (filled) c.accent else c.muted,
                                fontSize = 11.sp,
                            )
                        }
                        Input(
                            values[key].orEmpty(),
                            { values[key] = it },
                            field.optString("hint").ifBlank { "未填写" },
                            Modifier.fillMaxWidth()
                                .focusRequester(fieldFocuses[position])
                                .focusProperties {
                                    up = fieldFocuses.getOrNull(position - 1) ?: manualCloseFocus
                                    down = fieldFocuses.getOrNull(position + 1) ?: manualSaveFocus
                                },
                            secret = secret,
                            manualKeyboard = true,
                            onSubmit = {
                                (fieldFocuses.getOrNull(position + 1) ?: manualSaveFocus).requestFocus()
                            },
                        )
                    }
                }
            }
        }
        val formFooter = @Composable {
            if (error.isNotBlank()) {
                Text(
                    error,
                    color = c.accent,
                    fontSize = 12.sp,
                    maxLines = 2,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            Spacer(Modifier.height(if (shortWindow) 8.dp else 10.dp))
            Box(
                Modifier.fillMaxWidth()
                    .height(1.dp)
                    .background(c.foreground.copy(alpha = .10f)),
            )
            FlowRow(
                Modifier.fillMaxWidth().padding(top = if (shortWindow) 10.dp else 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PrismAction(
                    "取消",
                    onDismiss,
                    Modifier.focusProperties {
                        up = fieldFocuses.last()
                        right = manualSaveFocus
                    },
                    compact = compactTitle || shortWindow,
                )
                PrismAction(
                    if (saving) "保存中…" else "保存配置",
                    onSave,
                    Modifier.focusRequester(manualSaveFocus).focusProperties {
                        up = fieldFocuses.last()
                    },
                    primary = true,
                    compact = compactTitle || shortWindow,
                )
            }
        }
        val maxDialogHeight = (viewport.availableHeight - if (compactStage || compactTitle) 16.dp else 36.dp).coerceAtLeast(112.dp)
        CompositionLocalProvider(
            LocalBringIntoViewSpec provides manualRevealSpec,
            LocalFocusRevealInScroll provides true,
        ) {
            if (!showQr) {
                Column(
                    Modifier.padding(horizontal = 16.dp)
                        .widthIn(max = 620.dp)
                        .fillMaxWidth()
                        .heightIn(max = maxDialogHeight)
                        .prismDialogMotion(reveal)
                        .prismOpticalSurface(dialogShape, c, isDialog = true)
                        .viewportScrollFade(wideFormScroll)
                        .verticalScroll(wideFormScroll)
                        .padding(if (compactStage || compactTitle) 18.dp else 24.dp),
                ) {
                    titleBar()
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(c.foreground.copy(alpha = .10f)))
                    Spacer(Modifier.height(4.dp))
                    formFieldsContent()
                    formFooter()
                }
            } else if (stackQr) {
                Column(
                    Modifier.padding(horizontal = 16.dp)
                        .widthIn(max = 640.dp)
                        .fillMaxWidth()
                        .heightIn(max = (viewport.availableHeight - 16.dp).coerceAtLeast(112.dp))
                        .prismDialogMotion(reveal)
                        .prismOpticalSurface(dialogShape, c, isDialog = true)
                        .viewportScrollFade(narrowScroll)
                        .verticalScroll(narrowScroll)
                        .padding(16.dp),
                ) {
                    titleBar()
                    Spacer(Modifier.height(10.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        qrBox(Modifier)
                        Row(
                            Modifier.widthIn(max = statusCapsuleMax)
                                .clip(RoundedCornerShape(999.dp))
                                .background(c.background.copy(alpha = .55f))
                                .border(1.dp, dotColor.copy(alpha = .35f), RoundedCornerShape(999.dp))
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            Box(Modifier.size(6.dp).clip(CircleShape).background(dotColor))
                            Text(
                                liveStatus,
                                color = c.foreground,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(c.foreground.copy(alpha = .10f)))
                    formFieldsContent()
                    formFooter()
                }
            } else {
                Row(
                    Modifier.padding(horizontal = 16.dp)
                        .widthIn(max = 940.dp)
                        .fillMaxWidth(if (shortWindow) 1f else .92f)
                        .heightIn(max = maxDialogHeight)
                        .prismDialogMotion(reveal)
                        .prismOpticalSurface(dialogShape, c, isDialog = true)
                        .padding(if (compactStage) 16.dp else 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(if (shortWindow) 16.dp else 24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!hideWideQrForIme) {
                        qrBox(Modifier.weight(1f))
                    }
                    Column(
                        Modifier.weight(1.25f)
                            .viewportScrollFade(wideFormScroll)
                            .verticalScroll(wideFormScroll),
                    ) {
                        titleBar()
                        Spacer(Modifier.height(if (shortWindow) 8.dp else 10.dp))
                        Box(Modifier.fillMaxWidth().height(1.dp).background(c.foreground.copy(alpha = .10f)))
                        Spacer(Modifier.height(4.dp))
                        formFieldsContent()
                        formFooter()
                    }
                }
            }
        }
    }
}

internal class SourceAddress(val label: String, val url: String)

private fun sourceAddresses(plugin: Plugin): List<SourceAddress> {
    val update = plugin.updateUrl
    return buildList {
        if (plugin.url.isNotBlank() && plugin.url == update) {
            add(SourceAddress("插件／更新地址", plugin.url))
        } else {
            if (plugin.url.isNotBlank()) add(SourceAddress("插件地址", plugin.url))
            if (update.isNotBlank()) add(SourceAddress("更新地址", update))
        }
        if (plugin.subscriptionManaged) add(SourceAddress("订阅来源", plugin.origin))
    }
}

/* 音源信息、订阅信息是同一类东西：只读，都需要「先看概览、再往下读」。
外壳只做一份——钉住的概览卡、分段正文、真透明上下羽化、一次两行的滚动、底部动作，
两边只各自交代一张卡和几段内容，排版不会再各长一套。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PrismInfoDialog(
    title: String,
    subtitle: String,
    onDismiss: () -> Unit,
    header: @Composable () -> Unit,
    footer: (@Composable RowScope.() -> Unit)? = null,
    focusClose: Boolean = false,
    body: @Composable ColumnScope.() -> Unit,
) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val bodyFocus = remember { FocusRequester() }
    val closeFocus = remember { FocusRequester() }
    val scrollable = scroll.maxValue > 0
    val stepPx = with(LocalDensity.current) { 40.dp.toPx() }
    val holdStepPx = with(LocalDensity.current) { 24.dp.toPx() }
    PrismContentDialog(
        title = title,
        subtitle = subtitle,
        onDismiss = onDismiss,
        initialFocus = if (focusClose) closeFocus else bodyFocus,
        width = 560.dp,
        closeFocus = closeFocus,
        scrollable = false,
    ) {
        Column(
            Modifier.fillMaxWidth()
                .weight(1f, fill = false)
                .heightIn(max = 420.dp)
                .then(
                    if (!focusClose || scrollable) {
                        Modifier.focusRequester(bodyFocus)
                            .auraFocus(RoundedCornerShape(12.dp), scale = 1f)
                            .onPreviewKeyEvent { event ->
                                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                val direction = when {
                                    event.key == Key.DirectionDown && scroll.canScrollForward -> 1
                                    event.key == Key.DirectionUp && scroll.canScrollBackward -> -1
                                    else -> return@onPreviewKeyEvent false
                                }
                                if (event.nativeKeyEvent.repeatCount > 0) {
                                    scope.launch { scroll.scrollBy(direction * holdStepPx) }
                                } else {
                                    scope.launch {
                                        scroll.animateScrollBy(
                                            direction * stepPx,
                                            tween(150, easing = LinearOutSlowInEasing),
                                        )
                                    }
                                }
                                true
                            }
                            .focusable()
                    } else Modifier
                ),
        ) {
            header()
            Column(
                Modifier.fillMaxWidth()
                    .weight(1f, fill = false)
                    .viewportScrollFade(scroll)
                    .verticalScroll(scroll)
                    .padding(bottom = 2.dp),
            ) {
                body()
            }
        }
        if (footer != null) {
            FlowRow(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                footer()
            }
        }
    }
}

/* 概览卡两处共用：左边 34dp 图标位，中间两行说明，右边状态胶囊。 */
@Composable
internal fun InfoHeaderCard(
    primary: String,
    secondary: String,
    pill: String,
    pillColor: Color,
    icon: @Composable () -> Unit,
) {
    val c = LocalPrismColors.current
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(c.foreground.copy(alpha = .04f))
            .border(1.dp, c.line.copy(alpha = .55f), RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon()
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(
                primary,
                color = c.foreground,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    secondary,
                    Modifier.weight(1f),
                    color = c.muted,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (pill.isNotBlank()) {
                    Spacer(Modifier.width(12.dp))
                    Text(
                        pill,
                        color = pillColor,
                        fontSize = 11.sp,
                        maxLines = 1,
                        modifier = Modifier.clip(RoundedCornerShape(6.dp))
                            .background(pillColor.copy(alpha = .12f))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PluginInfoDialog(
    plugin: Plugin,
    busy: Boolean,
    onSearch: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalPrismColors.current
    val addresses = remember(plugin) { sourceAddresses(plugin) }
    val sizeKb = remember(plugin.source) { plugin.source.toByteArray(Charsets.UTF_8).size / 1024.0 }
    val version = plugin.metadata.optString("version").removePrefix("v").removePrefix("V")
    val author = plugin.metadata.optString("author")
    val description = plugin.metadata.optString("description")
    val searchHints = remember(plugin) {
        plugin.metadata
            .optJSONObject("hints")
            ?.optJSONArray("search")
            ?.let { lines -> (0 until lines.length()).map { lines.optString(it) } }
            ?.filter { it.isNotBlank() }
            .orEmpty()
    }
    val importLines = remember(plugin) { importHints(plugin) }
    PrismInfoDialog(
        plugin.displayName,
        "音源信息",
        onDismiss,
        header = {
            InfoHeaderCard(
                primary = listOfNotNull(
                    version.takeIf { it.isNotBlank() }?.let { "v$it" },
                    author.takeIf { it.isNotBlank() },
                ).joinToString(" · ").ifBlank { "未标注版本与作者" },
                secondary = "%.1f KiB".format(sizeKb),
                pill = if (plugin.enabled) "已启用" else "已停用",
                pillColor = if (plugin.enabled) c.accent else c.muted,
            ) {
                PlatformIcon(plugin.platform, Modifier.size(34.dp))
            }
        },
        footer = {
            if (plugin.enabled && plugin.capabilities.has("search")) {
                PrismAction("使用此音源搜索", onSearch, enabled = !busy, icon = "search", compact = LocalPrismViewport.current.isCompactWidth)
            }
        },
    ) {
        if (description.isNotBlank()) {
            InfoSection("简介") {
                Text(
                    description,
                    color = c.foreground.copy(alpha = .9f),
                    fontSize = 14.sp,
                    lineHeight = 22.sp,
                )
            }
        }
        InfoSection("支持能力") {
            val labels = plugin.capabilities.labels +
                if (plugin.capabilities.has("accountInfo")) listOf("账号信息") else emptyList()
            if (labels.isEmpty()) Text("未识别到支持的能力", color = c.muted, fontSize = 13.sp)
            else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    labels.forEach { CapabilityChip(it) }
                }
            }
        }
        if (searchHints.isNotEmpty()) InfoSection("搜索说明") { HintList(searchHints) }
        if (importLines.isNotEmpty()) InfoSection("导入说明") { HintList(importLines) }
        if (addresses.isNotEmpty()) InfoSection("地址") { SourceAddressList(addresses, full = true) }
    }
}

/* 段标题与正文之间（8dp）比段与段之间（20dp）更近，否则整屏看下来全是等距段落。 */
@Composable
internal fun InfoSection(label: String, content: @Composable ColumnScope.() -> Unit) {
    val c = LocalPrismColors.current
    Column(
        Modifier.fillMaxWidth().padding(top = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            label,
            color = c.muted.copy(alpha = .9f),
            fontSize = 11.sp,
            letterSpacing = 1.4.sp,
            fontWeight = FontWeight.Medium,
        )
        content()
    }
}

@Composable
private fun CapabilityChip(text: String) {
    val c = LocalPrismColors.current
    Text(
        text,
        color = c.foreground.copy(alpha = .86f),
        fontSize = 12.sp,
        modifier = Modifier.clip(RoundedCornerShape(7.dp))
            .background(c.accent.copy(alpha = .07f))
            .border(1.dp, c.accent.copy(alpha = .16f), RoundedCornerShape(7.dp))
            .padding(horizontal = 9.dp, vertical = 5.dp),
    )
}

/* 每条例句独立成行并带悬挂缩进：长句子换行后仍对齐正文，不会顶到项目符号下面。 */
@Composable
private fun HintList(lines: List<String>) {
    val c = LocalPrismColors.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        lines.forEach { line ->
            Row(Modifier.fillMaxWidth()) {
                Box(
                    Modifier.padding(top = 8.dp)
                        .size(3.dp)
                        .clip(CircleShape)
                        .background(c.accent.copy(alpha = .7f)),
                )
                Spacer(Modifier.width(9.dp))
                Text(
                    line,
                    Modifier.weight(1f),
                    color = c.foreground.copy(alpha = .88f),
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                )
            }
        }
    }
}

/* 地址只读：电视上没有粘贴的地方，所以按「可读的代码块」排版——等宽字体、只在路径段之间换行。 */
@Composable
internal fun SourceAddressList(addresses: List<SourceAddress>, full: Boolean = false) {
    val c = LocalPrismColors.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        addresses.forEach { address ->
            Column(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.foreground.copy(alpha = .04f))
                    .border(1.dp, c.line.copy(alpha = .5f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    address.label,
                    color = c.muted,
                    fontSize = 11.sp,
                    letterSpacing = 1.2.sp,
                    lineHeight = 15.sp,
                )
                Text(
                    address.url.breakableUrl(),
                    color = c.foreground.copy(alpha = .86f),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    maxLines = if (full) 4 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/* 等宽字体下长 URL 会在任意字符处折行，看起来像被截断；在分隔符后插一个零宽空格，
换行就只发生在路径段之间。 */
private fun String.breakableUrl(): String =
    buildString(length + 16) {
        for (ch in this@breakableUrl) {
            append(ch)
            if (ch == '/' || ch == '?' || ch == '&' || ch == '=') append('\u200B')
        }
    }
