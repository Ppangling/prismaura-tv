package tv.prism.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import tv.prism.remote.qrCodeBitmap
import tv.prism.ui.widgets.ApplyPrismDialogWindow
import tv.prism.ui.widgets.AuraIconButton
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismDialog
import tv.prism.ui.widgets.PrismQrFrame
import tv.prism.ui.widgets.PrismQrState
import tv.prism.ui.widgets.PrismSwitchRow
import tv.prism.ui.widgets.prismDialogMotion
import tv.prism.ui.widgets.prismOpticalSurface
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberPrismDialogReveal
import tv.prism.ui.widgets.viewportScrollFade

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun PhoneConnectionDialog(
    url: String,
    phoneRemoteMode: Boolean,
    phoneRemoteEntry: String,
    phoneFormTitle: String,
    partyMode: Boolean = false,
    onTogglePartyMode: () -> Unit = {},
    connectedCount: Int = 0,
    pulseToken: Int = 0,
    autoDismissOnConnect: Boolean = false,
    formOpened: Boolean = false,
    formSubmitted: Boolean = false,
    onDismiss: () -> Unit,
    onEndRemote: () -> Unit,
    onOpenInBrowser: (Boolean) -> Unit = {},
    onBrowserLaunchFailed: (String) -> Unit = {},
) {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    /* Same reason as the queue panel: a dialog opens with no focus owner, so its
       only button would be dead on a remote until Back. */
    val phoneCloseFocus = remember { FocusRequester() }
    val endRemoteFocus = remember { FocusRequester() }
    val partySwitchFocus = remember { FocusRequester() }
    val topCloseIconFocus = remember { FocusRequester() }
    var lastBottomFocus by remember { mutableStateOf(phoneCloseFocus) }
    val qrState = when {
        phoneRemoteMode && autoDismissOnConnect && connectedCount > 0 -> PrismQrState.Confirmed
        phoneRemoteMode && connectedCount > 0 -> PrismQrState.Connected
        !phoneRemoteMode && formSubmitted -> PrismQrState.Confirmed
        !phoneRemoteMode && formOpened -> PrismQrState.Scanned
        else -> PrismQrState.Waiting
    }
    val isHandset = LocalDeviceProfile.current.isHandset
    val hideQrOnHandset = isHandset && !partyMode
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    LaunchedEffect(hideQrOnHandset, phoneRemoteMode, autoDismissOnConnect, connectedCount) {
        if (hideQrOnHandset && phoneRemoteMode && autoDismissOnConnect && connectedCount > 0) {
            delay(320)
            latestOnDismiss()
        }
    }
    val liveStatus = when {
        phoneRemoteMode && autoDismissOnConnect && connectedCount > 0 -> "手机已连接 · 正在收起弹窗…"
        phoneRemoteMode && connectedCount > 0 ->
            if (partyMode) "已接入 $connectedCount 台点歌手机 · 其他朋友扫码即可加入"
            else if (hideQrOnHandset) "已连接本地网页管理（$connectedCount 个会话）"
            else "已连接 $connectedCount 台手机 · 其他手机扫码也可加入"
        phoneRemoteMode -> when {
            partyMode -> "等待朋友扫码点歌…"
            hideQrOnHandset -> "本地网页管理已就绪"
            else -> "等待手机扫码连接…"
        }
        formSubmitted -> "已收到手机填写内容…"
        formOpened -> "手机已打开输入页，等待提交…"
        else -> "等待手机扫码…"
    }
    val liveDotTarget = when (qrState) {
        PrismQrState.Confirmed, PrismQrState.Connected -> Color(0xFF6DD486)
        PrismQrState.Scanned -> c.accent
        else -> c.muted.copy(alpha = .7f)
    }
    val liveDotColor by animateColorAsState(liveDotTarget, tween(if (motion) 260 else 0), label = "qr dot")
    val switchBorderColor by animateColorAsState(
        if (partyMode) c.accent.copy(alpha = .45f) else c.line.copy(alpha = .55f),
        tween(if (motion) 240 else 0),
        label = "party switch border",
    )
    PrismDialog(onDismissRequest = { onDismiss() }) {
        ApplyPrismDialogWindow()
        val reveal by rememberPrismDialogReveal()
        val deviceProfile = LocalDeviceProfile.current
        val viewport = LocalPrismViewport.current
        val inTouchMode = rememberInTouchMode()
        val inputMode = LocalInputModeManager.current
        val view = LocalView.current
        val windowInfo = LocalWindowInfo.current
        val windowFocused = windowInfo.isWindowFocused
        val dialogCtx = LocalContext.current
        val hostLabel = if (deviceProfile.isTv) "电视" else resolveHostDeviceLabel(dialogCtx)
        var didInitialFocus by remember { mutableStateOf(false) }
        LaunchedEffect(windowFocused) {
            if (!windowFocused || didInitialFocus) return@LaunchedEffect
            inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
            if (shouldSuppressAutoFocus(deviceProfile, inputMode, view.isInTouchMode)) {
                didInitialFocus = true
                return@LaunchedEffect
            }
            for (attempt in 0 until 4) {
                withFrameNanos { }
                if (!windowInfo.isWindowFocused) return@LaunchedEffect
                inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                if (shouldSuppressAutoFocus(deviceProfile, inputMode, view.isInTouchMode)) {
                    didInitialFocus = true
                    return@LaunchedEffect
                }
                if (runCatching { phoneCloseFocus.requestFocus() }.getOrDefault(false)) {
                    didInitialFocus = true
                    return@LaunchedEffect
                }
            }
            if (windowInfo.isWindowFocused &&
                !shouldSuppressAutoFocus(deviceProfile, inputMode, view.isInTouchMode) &&
                runCatching { topCloseIconFocus.requestFocus() }.getOrDefault(false)
            ) {
                didInitialFocus = true
            }
        }
        val shape = RoundedCornerShape(20.dp)
        val effectiveEntry = if (partyMode) "search" else phoneRemoteEntry
        val link = if (phoneRemoteMode) "$url#$effectiveEntry" else url

        val stackQr = viewport.windowWidth < 500.dp || viewport.isPortrait
        val shortWindow = viewport.isCompactStageHeight
        val qrSize = when {
            viewport.isShortHeight && !stackQr -> 116.dp
            shortWindow || viewport.isUltraNarrowWidth -> 148.dp
            stackQr -> 168.dp
            viewport.windowWidth < 680.dp -> 148.dp
            else -> 216.dp
        }
        val qrPixels = with(LocalDensity.current) { qrSize.roundToPx() }
        val qr = remember(link, qrPixels, hideQrOnHandset) {
            if (hideQrOnHandset) null else qrCodeBitmap(link, qrPixels, reserveCenter = true)
        }
        val qrContent = @Composable {
            if (qr != null) {
                PrismQrFrame(
                    state = qrState,
                    pulseToken = pulseToken,
                    showCenterBadge = true,
                    onConfirmationFinished = if (phoneRemoteMode && autoDismissOnConnect) onDismiss else null,
                ) {
                    Box(Modifier.clip(RoundedCornerShape(12.dp)).background(Color.White).padding(6.dp)) {
                        Image(
                            qr.asImageBitmap(),
                            contentDescription = if (phoneRemoteMode) {
                                if (partyMode) "聚会点歌二维码" else "手机遥控二维码"
                            } else "手机输入二维码",
                            modifier = Modifier.size(qrSize),
                        )
                    }
                }
            }
        }
        val infoContent = @Composable { infoMod: Modifier ->
            Column(
                infoMod,
                verticalArrangement = Arrangement.spacedBy(if (viewport.isShortHeight) 8.dp else 12.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (phoneRemoteMode) {
                            when {
                                partyMode -> "聚会点歌台"
                                hideQrOnHandset -> "本地网页管理与点歌"
                                else -> "手机遥控"
                            }
                        } else phoneFormTitle,
                        color = c.foreground,
                        fontSize = if (viewport.isShortHeight || viewport.isCompactWidth) 18.sp else 20.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f),
                    )
                    AuraIconButton(
                        "close",
                        "关闭",
                        { onDismiss() },
                        Modifier.focusRequester(topCloseIconFocus).focusProperties {
                            down = if (phoneRemoteMode) partySwitchFocus else phoneCloseFocus
                        },
                    )
                }
                Row(
                    Modifier.clip(RoundedCornerShape(999.dp))
                        .background(c.background.copy(alpha = .55f))
                        .border(1.dp, liveDotColor.copy(alpha = .35f), RoundedCornerShape(999.dp))
                        .padding(horizontal = 11.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(liveDotColor))
                    Text(liveStatus, color = c.foreground, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
                Text(
                    if (phoneRemoteMode) {
                        when {
                            partyMode -> "同一 Wi-Fi 下扫码即可搜索点歌、插播下一首\n自动隐藏切歌、${hostLabel}设置与音源管理，防止误操作"
                            hideQrOnHandset -> "可直接在浏览器打开管理面板导出或恢复备份；开启下方「聚会点歌模式」后可展示二维码供朋友点歌。"
                            else -> "同一网络扫码即可遥控，支持多台手机同时接入\n首次连入自动收起，重开即可让其他手机扫码"
                        }
                    } else "同一网络扫码代填，只接收一次提交\n有效 5 分钟，提交后自动回填${hostLabel}",
                    color = c.muted,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                )
                if (phoneRemoteMode) {
                    Box(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(c.background.copy(alpha = .42f))
                            .border(1.dp, switchBorderColor, RoundedCornerShape(12.dp)),
                    ) {
                        PrismSwitchRow(
                            label = "聚会点歌模式",
                            checked = partyMode,
                            onCheckedChange = { onTogglePartyMode() },
                            modifier = Modifier.focusRequester(partySwitchFocus)
                                .focusProperties {
                                    up = topCloseIconFocus
                                    down = lastBottomFocus
                                },
                            description = if (partyMode) "已开启 · 客人仅可点歌接龙" else "开启后仅允许客人点歌，不切歌",
                        )
                    }
                }
                FlowRow(
                    modifier = if (stackQr) Modifier.fillMaxWidth() else Modifier,
                    horizontalArrangement = Arrangement.spacedBy(
                        10.dp,
                        if (stackQr) Alignment.CenterHorizontally else Alignment.Start,
                    ),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (hideQrOnHandset && link.isNotBlank()) {
                        PrismAction(
                            "在浏览器打开",
                            {
                                onOpenInBrowser(true)
                                val localLink = link.replace(Regex("^http://[^/:]+"), "http://127.0.0.1")
                                val launched = runCatching {
                                    dialogCtx.startActivity(
                                        android.content.Intent(
                                            android.content.Intent.ACTION_VIEW,
                                            android.net.Uri.parse(localLink),
                                        ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                                    )
                                }
                                if (launched.isFailure) {
                                    onOpenInBrowser(false)
                                    onBrowserLaunchFailed("未找到可用浏览器，请先安装系统浏览器后重试")
                                }
                            },
                            primary = true,
                            compact = viewport.isShortHeight,
                        )
                    }
                    PrismAction(
                        if (phoneRemoteMode) "后台运行" else if (inTouchMode) "关闭" else "返回${hostLabel}输入",
                        { onDismiss() },
                        Modifier.focusRequester(phoneCloseFocus)
                            .onFocusChanged { if (it.isFocused) lastBottomFocus = phoneCloseFocus }
                            .focusProperties {
                                if (phoneRemoteMode) {
                                    up = partySwitchFocus
                                    right = endRemoteFocus
                                } else {
                                    up = topCloseIconFocus
                                }
                            },
                        primary = !hideQrOnHandset,
                        compact = viewport.isShortHeight,
                    )
                    if (phoneRemoteMode) {
                        PrismAction(
                            "结束遥控",
                            onEndRemote,
                            Modifier.focusRequester(endRemoteFocus)
                                .onFocusChanged { if (it.isFocused) lastBottomFocus = endRemoteFocus }
                                .focusProperties {
                                    up = partySwitchFocus
                                    left = phoneCloseFocus
                                },
                            destructive = true,
                            compact = viewport.isShortHeight,
                        )
                    }
                }
            }
        }
        val maxDialogHeight = (viewport.availableHeight - if (viewport.isShortHeight) 16.dp else 24.dp).coerceAtLeast(160.dp)
        val dialogModifier = Modifier.padding(horizontal = 16.dp)
            .widthIn(max = 680.dp)
            .fillMaxWidth()
            .heightIn(max = maxDialogHeight)
            .prismDialogMotion(reveal)
            .prismOpticalSurface(shape, c, isDialog = true)
        val revealSpec = rememberEdgeBringIntoViewSpec(12.dp)
        val dialogScroll = rememberScrollState()
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (hideQrOnHandset) {
                CompositionLocalProvider(
                    LocalBringIntoViewSpec provides revealSpec,
                    LocalFocusRevealInScroll provides true,
                ) {
                    Column(
                        dialogModifier
                            .viewportScrollFade(dialogScroll)
                            .verticalScroll(dialogScroll)
                            .padding(if (viewport.isShortHeight) 16.dp else 20.dp),
                    ) {
                        infoContent(Modifier.fillMaxWidth())
                    }
                }
            } else if (stackQr) {
                CompositionLocalProvider(
                    LocalBringIntoViewSpec provides revealSpec,
                    LocalFocusRevealInScroll provides true,
                ) {
                    Column(
                        dialogModifier
                            .viewportScrollFade(dialogScroll)
                            .verticalScroll(dialogScroll)
                            .padding(if (viewport.isShortHeight) 16.dp else 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(if (viewport.isShortHeight) 12.dp else 18.dp),
                    ) {
                        qrContent()
                        infoContent(Modifier.fillMaxWidth())
                    }
                }
            } else {
                val compactRow = viewport.isShortHeight || viewport.windowWidth < 680.dp
                CompositionLocalProvider(
                    LocalBringIntoViewSpec provides revealSpec,
                    LocalFocusRevealInScroll provides true,
                ) {
                    Row(
                        dialogModifier
                            .viewportScrollFade(dialogScroll)
                            .verticalScroll(dialogScroll)
                            .padding(if (viewport.isShortHeight) 16.dp else if (shortWindow || compactRow) 18.dp else 28.dp),
                        horizontalArrangement = Arrangement.spacedBy(if (compactRow) 18.dp else 26.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        qrContent()
                        infoContent(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}
