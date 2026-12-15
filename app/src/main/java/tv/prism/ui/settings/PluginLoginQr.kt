package tv.prism.ui.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import tv.prism.remote.qrCodeBitmap
import tv.prism.sources.Plugin
import tv.prism.sources.PluginClient
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.widgets.ApplyPrismDialogWindow
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismDialog
import tv.prism.ui.widgets.PrismQrFrame
import tv.prism.ui.widgets.PrismQrState
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.prismDialogMotion
import tv.prism.ui.widgets.prismOpticalSurface
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberPrismDialogReveal
import tv.prism.ui.widgets.upTo
import tv.prism.ui.widgets.viewportScrollFade

/* 弹窗只留四行给提示，而平台原话可能是一整个响应体；这里裁短，完整文本留在 logcat。 */
private fun loginReason(why: String) = if (why.length <= 60) why else why.take(60) + "…"

/* 扫码登录是 Prism 的扩展能力（非 MusicFree 标准）：插件负责取二维码、报状态，界面只管展示与写入。
任何一步失败都只停在这个弹窗里，音源已有的 Cookie 和手填路径不受影响。 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun PluginLoginQr(
    plugin: Plugin,
    client: PluginClient,
    onClose: () -> Unit,
    onApplied: suspend (JSONObject) -> Unit,
) {
    val c = LocalPrismColors.current
    val methods = plugin.metadata.optJSONArray("loginMethods") ?: JSONArray()
    val choosable = methods.length() > 1
    var methodKey by remember(plugin.id) { mutableStateOf(methods.optJSONObject(0)?.optString("key").orEmpty()) }
    var methodSwitch by remember(plugin.id) { mutableStateOf(false) }
    val methodAnchor = remember { FocusAnchor() }
    var attempt by remember(plugin.id) { mutableStateOf(0) }
    var image by remember(plugin.id) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var link by remember(plugin.id) { mutableStateOf("") }
    var message by remember(plugin.id) { mutableStateOf("正在获取二维码…") }
    var qrState by remember(plugin.id) { mutableStateOf(PrismQrState.Loading) }
    var confirmedVariables by remember(plugin.id) { mutableStateOf<JSONObject?>(null) }
    val scope = rememberCoroutineScope()
    val refreshFocus = remember { FocusRequester() }
    val closeFocus = remember { FocusRequester() }
    suspend fun applyLogin(returned: JSONObject) {
        qrState = PrismQrState.Saving
        message = "已在手机确认，正在保存登录信息…"
        try {
            onApplied(returned)
            message = if (returned.length() > 0) "登录信息已保存，可以返回音源配置" else "登录状态已更新，可以返回音源配置"
            qrState = PrismQrState.Confirmed
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            message = "登录已确认，但保存失败：${loginReason(e.message ?: "请重试保存")}"
            qrState = PrismQrState.Failed
        }
    }
    PrismDialog(
        onDismissRequest = { if (qrState != PrismQrState.Saving) onClose() },
    ) {
        ApplyPrismDialogWindow()
        val reveal by rememberPrismDialogReveal()
        val viewport = LocalPrismViewport.current
        val qrDeviceProfile = LocalDeviceProfile.current
        val qrWindowFocused = LocalWindowInfo.current.isWindowFocused
        val qrInputMode = LocalInputModeManager.current
        val view = LocalView.current
        val inTouchMode = rememberInTouchMode()
        val latestInTouchMode by rememberUpdatedState(inTouchMode)
        var wasSaving by remember { mutableStateOf(false) }
        LaunchedEffect(qrState, qrWindowFocused) {
            if (qrState == PrismQrState.Saving) {
                wasSaving = true
                return@LaunchedEffect
            }
            if (!qrWindowFocused) return@LaunchedEffect
            if (qrState == PrismQrState.Confirmed || (wasSaving && qrState == PrismQrState.Failed)) {
                wasSaving = false
                qrInputMode.requestKeyboardModeIfRemote(qrDeviceProfile, view.isInTouchMode)
                if (latestInTouchMode) return@LaunchedEffect
                repeat(4) {
                    withFrameNanos {}
                    qrInputMode.requestKeyboardModeIfRemote(qrDeviceProfile, view.isInTouchMode)
                    if (latestInTouchMode) return@LaunchedEffect
                    if (runCatching { refreshFocus.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
                    if (qrState == PrismQrState.Failed &&
                        runCatching { closeFocus.requestFocus() }.getOrDefault(false)
                    ) {
                        return@LaunchedEffect
                    }
                }
            }
        }
        LaunchedEffect(attempt, methodKey, plugin.id, qrWindowFocused) {
            if (!qrWindowFocused) return@LaunchedEffect
            val preferMethod = methodSwitch && choosable && methodAnchor.attached
            methodSwitch = false
            val target = if (preferMethod) methodAnchor.requester else refreshFocus
            qrInputMode.requestKeyboardModeIfRemote(qrDeviceProfile, view.isInTouchMode)
            if (latestInTouchMode) return@LaunchedEffect
            repeat(4) {
                withFrameNanos {}
                qrInputMode.requestKeyboardModeIfRemote(qrDeviceProfile, view.isInTouchMode)
                if (latestInTouchMode) return@LaunchedEffect
                if (runCatching { target.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
                if (target !== refreshFocus && runCatching { refreshFocus.requestFocus() }.getOrDefault(false)) {
                    return@LaunchedEffect
                }
            }
        }
        LaunchedEffect(attempt, methodKey, plugin.id) {
            image = null
            link = ""
            qrState = PrismQrState.Loading
            confirmedVariables = null
            message = "正在获取二维码…"
            android.util.Log.i(
                "PrismLogin",
                "获取二维码：${plugin.displayName} 方式=${methodKey.ifBlank { "默认" }}",
            )
            val session = runCatching {
                client.call(
                    plugin.source,
                    plugin.variables,
                    "getLoginSession",
                    JSONArray().put(methodKey),
                    plugin.id,
                ) as? JSONObject
            }.onFailure { if (it is CancellationException) throw it }
            val opened = session.getOrNull()
            if (opened == null) {
                val why = session.exceptionOrNull()?.message ?: "该音源没有返回登录会话"
                android.util.Log.w("PrismLogin", "获取二维码失败：$why")
                message = "获取二维码失败：" + loginReason(why)
                qrState = PrismQrState.Failed
                return@LaunchedEffect
            }
            fun renderQr(payload: JSONObject) {
                link = payload.optString("qrText")
                image = if (link.isNotBlank()) {
                    runCatching { qrCodeBitmap(link, reserveCenter = true) }.getOrNull()
                } else {
                    payload.optString("qrImageBase64")
                        .takeIf { it.isNotBlank() }
                        ?.let { encoded ->
                            runCatching {
                                val bytes = android.util.Base64.decode(encoded, android.util.Base64.NO_WRAP)
                                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                            }.getOrNull()
                        }
                }
            }
            renderQr(opened)
            message = if (image == null) {
                "该音源没有返回可用的二维码"
            } else {
                loginReason(opened.optString("hint")).ifBlank {
                    if (qrDeviceProfile.isHandset && link.isBlank()) {
                        "可截屏保存二维码后在对应平台 App「扫一扫 → 相册」识别，或用另一台设备扫码"
                    } else {
                        "用手机 App 扫码，并在手机上确认登录"
                    }
                }
            }
            if (image == null) {
                qrState = PrismQrState.Failed
                return@LaunchedEffect
            }
            var sessionKey = opened.optString("session")
            if (sessionKey.isBlank()) {
                qrState = PrismQrState.Failed
                message = "该音源没有返回登录会话标识"
                return@LaunchedEffect
            }
            fun deadline(payload: JSONObject): Long {
                val seconds = payload.optLong("expiresIn", opened.optLong("expiresIn", 0))
                return if (seconds > 0) {
                    android.os.SystemClock.elapsedRealtime() + seconds.coerceAtMost(86400) * 1000
                } else Long.MAX_VALUE
            }
            var expiresAt = deadline(opened)
            qrState = PrismQrState.Waiting
            var consecutivePollErrors = 0
            android.util.Log.i("PrismLogin", "二维码已出，开始每 2 秒轮询")
            while (isActive) {
                delay(2000)
                if (android.os.SystemClock.elapsedRealtime() >= expiresAt) {
                    qrState = PrismQrState.Expired
                    message = "请重新获取二维码后扫码登录"
                    return@LaunchedEffect
                }
                val poll = runCatching {
                    client.call(
                        plugin.source,
                        plugin.variables,
                        "pollLoginStatus",
                        JSONArray().put(sessionKey),
                        plugin.id,
                    ) as? JSONObject
                }.onFailure { if (it is CancellationException) throw it }
                val failure = poll.exceptionOrNull()?.message
                val polledPayload = poll.getOrNull()
                if (polledPayload == null) {
                    consecutivePollErrors++
                    if (failure != null) android.util.Log.w("PrismLogin", "轮询调用失败（$consecutivePollErrors/3）：$failure")
                    if (consecutivePollErrors < 3 && android.os.SystemClock.elapsedRealtime() < expiresAt) {
                        continue
                    }
                } else {
                    consecutivePollErrors = 0
                }
                val state = polledPayload ?: JSONObject()
                if (state.optString("state") != "confirmed") {
                    val rotated = state.optString("session")
                    if (rotated.isNotBlank() && rotated != sessionKey) {
                        sessionKey = rotated
                        renderQr(state)
                        if (image == null) {
                            qrState = PrismQrState.Failed
                            message = "新的二维码无法显示，请重新获取"
                            return@LaunchedEffect
                        }
                        expiresAt = deadline(state)
                        android.util.Log.i("PrismLogin", "插件轮换二维码，继续轮询")
                    }
                }
                when (state.optString("state")) {
                    "pending" -> {
                        val next = state.optString("message")
                        if (next.isNotBlank()) {
                            message = loginReason(next)
                            if (next.contains("已扫") || next.contains("确认")) qrState = PrismQrState.Scanned
                        }
                    }
                    "scanned" -> {
                        qrState = PrismQrState.Scanned
                        val next = state.optString("message")
                        if (next.isNotBlank()) message = loginReason(next)
                    }
                    "confirmed" -> {
                        val returned = state.optJSONObject("variables") ?: JSONObject()
                        confirmedVariables = returned
                        android.util.Log.i("PrismLogin", "登录成功，写入配置键：${returned.names()}")
                        applyLogin(returned)
                        return@LaunchedEffect
                    }
                    "expired" -> {
                        qrState = PrismQrState.Expired
                        message = loginReason(state.optString("message")).ifBlank { "请重新获取二维码后扫码登录" }
                        android.util.Log.w("PrismLogin", "二维码失效：$message")
                        return@LaunchedEffect
                    }
                    "failed" -> {
                        qrState = PrismQrState.Failed
                        message = loginReason(state.optString("message")).ifBlank { "本次登录未完成，请重新获取二维码" }
                        return@LaunchedEffect
                    }
                    else -> {
                        qrState = PrismQrState.Failed
                        val why = state.optString("message").takeIf { it.isNotBlank() } ?: failure
                        message = "无法确认登录状态" + (why?.let { "：" + loginReason(it) } ?: "") + "，也可以直接填写 Cookie"
                        android.util.Log.w("PrismLogin", "登录状态未知：${state.optString("message")} / ${failure ?: "无"}")
                        return@LaunchedEffect
                    }
                }
            }
        }
        val dialogShape = RoundedCornerShape(20.dp)
        val stackQr = viewport.windowWidth < 500.dp || viewport.isPortrait
        val shortWindow = viewport.isShortHeight
        val compactBtn = viewport.isCompactWidth || shortWindow
        val qrImageSize = when {
            !stackQr && shortWindow -> 112.dp
            !stackQr && viewport.windowWidth < 640.dp -> 136.dp
            stackQr -> if (shortWindow) 116.dp else 164.dp
            viewport.isCompactStageHeight -> 148.dp
            else -> 190.dp
        }
        val qrOuterSize = qrImageSize + if (shortWindow) 12.dp else 16.dp
        val qrPanel = @Composable {
            PrismQrFrame(
                state = qrState,
                showCenterBadge = link.isNotBlank() && image != null,
                onConfirmationFinished = onClose,
            ) {
                Box(
                    Modifier.size(qrOuterSize)
                        .clip(RoundedCornerShape(12.dp))
                        .background(c.lift, RoundedCornerShape(12.dp))
                        .border(1.dp, c.line, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    val qr = image
                    val qrFade by animateFloatAsState(
                        if (qr != null || link.isNotBlank()) 1f else 0f,
                        tween(if (LocalAuraMotion.current) 220 else 0),
                        label = "二维码淡入",
                    )
                    if (qr != null) {
                        Box(
                            Modifier.fillMaxSize().background(Color.White),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                qr.asImageBitmap(),
                                contentDescription = "扫码登录二维码",
                                modifier = Modifier.size(qrImageSize).alpha(qrFade),
                            )
                        }
                    } else if (link.isNotBlank()) {
                        Text(
                            link,
                            color = c.muted,
                            fontSize = 10.sp,
                            maxLines = 5,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.alpha(qrFade),
                        )
                    }
                }
            }
        }
        val statusAndActions = @Composable { infoMod: Modifier ->
            Column(infoMod, verticalArrangement = Arrangement.spacedBy(if (shortWindow) 10.dp else 12.dp)) {
                if (choosable) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for (index in 0 until methods.length()) {
                            val item = methods.optJSONObject(index) ?: continue
                            val key = item.optString("key")
                            val selected = key == methodKey
                            PrismAction(
                                item.optString("name").ifBlank { key },
                                {
                                    if (!selected) {
                                        methodSwitch = true
                                        methodKey = key
                                        attempt++
                                    }
                                },
                                (if (selected) Modifier.focusAnchor(methodAnchor) else Modifier)
                                    .focusProperties { down = refreshFocus },
                                primary = selected,
                                enabled = qrState != PrismQrState.Saving && qrState != PrismQrState.Confirmed,
                                compact = compactBtn,
                            )
                        }
                    }
                }
                val statusHeight = with(LocalDensity.current) { (if (shortWindow) 64.sp else 88.sp).toDp() }
                Box(
                    Modifier.fillMaxWidth().heightIn(min = statusHeight).semantics {
                        liveRegion = LiveRegionMode.Polite
                    },
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            when (qrState) {
                                PrismQrState.Loading -> "正在获取二维码"
                                PrismQrState.Waiting -> "等待扫码登录"
                                PrismQrState.Scanned -> "已扫码，请在手机确认"
                                PrismQrState.Connected -> "已连接"
                                PrismQrState.Saving -> "正在保存登录信息"
                                PrismQrState.Confirmed -> "登录成功"
                                PrismQrState.Expired -> "二维码已失效"
                                PrismQrState.Failed ->
                                    if (confirmedVariables != null) "登录信息未保存" else "扫码登录未完成"
                            },
                            color = c.foreground,
                            fontSize = if (shortWindow) 15.sp else 16.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            message,
                            color = c.muted,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val complete = qrState == PrismQrState.Confirmed
                    val savingLogin = qrState == PrismQrState.Saving
                    val retrySave = qrState == PrismQrState.Failed && confirmedVariables != null
                    val retryQr = qrState == PrismQrState.Expired || qrState == PrismQrState.Failed
                    if (qrDeviceProfile.isHandset && link.isNotBlank() && !complete) {
                        val loginCtx = LocalContext.current
                        PrismAction(
                            "打开或复制登录链接",
                            {
                                val opened = runCatching {
                                    val intent = android.content.Intent(
                                        android.content.Intent.ACTION_VIEW,
                                        android.net.Uri.parse(link),
                                    ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                    loginCtx.startActivity(intent)
                                    true
                                }.getOrDefault(false)
                                if (!opened) {
                                    val cm = loginCtx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("login_link", link))
                                    message = "已复制登录链接，可在对应平台打开"
                                }
                            },
                            primary = true,
                            compact = compactBtn,
                        )
                    }
                    PrismAction(
                        when {
                            complete -> "完成"
                            savingLogin -> "保存中…"
                            retrySave -> "重试保存"
                            retryQr -> "重新获取"
                            qrDeviceProfile.isHandset -> "刷新会话"
                            else -> "刷新二维码"
                        },
                        {
                            when {
                                complete -> onClose()
                                retrySave -> confirmedVariables?.let { returned -> scope.launch { applyLogin(returned) } }
                                else -> attempt++
                            }
                        },
                        Modifier.focusRequester(refreshFocus).focusProperties {
                            if (choosable && !complete) upTo(methodAnchor)
                            if (!complete) right = closeFocus
                        },
                        primary = complete || retryQr,
                        enabled = !savingLogin,
                        compact = compactBtn,
                    )
                    if (!complete) {
                        PrismAction(
                            "返回配置",
                            onClose,
                            Modifier.focusRequester(closeFocus).focusProperties {
                                if (choosable) upTo(methodAnchor)
                                left = refreshFocus
                            },
                            enabled = !savingLogin,
                            compact = compactBtn,
                        )
                    }
                }
            }
        }
        val loginScroll = rememberScrollState()
        CompositionLocalProvider(
            LocalBringIntoViewSpec provides rememberEdgeBringIntoViewSpec(12.dp),
            LocalFocusRevealInScroll provides true,
        ) {
            Column(
                Modifier.padding(horizontal = 16.dp)
                    .widthIn(max = 680.dp)
                    .fillMaxWidth()
                    .heightIn(max = (viewport.availableHeight - 16.dp).coerceAtLeast(112.dp))
                    .prismDialogMotion(reveal)
                    .prismOpticalSurface(dialogShape, c, isDialog = true)
                    .viewportScrollFade(loginScroll)
                    .verticalScroll(loginScroll)
                    .padding(if (stackQr || shortWindow) 18.dp else 24.dp),
                verticalArrangement = Arrangement.spacedBy(if (shortWindow) 12.dp else 18.dp),
            ) {
                Text(
                    if (qrDeviceProfile.isHandset) "账号登录 · ${plugin.displayName}"
                    else "扫码登录 · ${plugin.displayName}",
                    color = c.foreground,
                    fontSize = if (viewport.isCompactWidth || shortWindow) 18.sp else 20.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (stackQr) {
                    Column(
                        Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        qrPanel()
                        statusAndActions(Modifier.fillMaxWidth())
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(if (shortWindow) 16.dp else 24.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        qrPanel()
                        statusAndActions(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}
