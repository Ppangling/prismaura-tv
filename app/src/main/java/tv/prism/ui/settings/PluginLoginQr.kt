package tv.prism.ui.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import tv.prism.remote.qrCodeBitmap
import tv.prism.sources.Plugin
import tv.prism.sources.PluginClient
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.widgets.ApplyPrismDialogWindow
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismDialog
import tv.prism.ui.widgets.PrismQrFrame
import tv.prism.ui.widgets.PrismQrState
import tv.prism.ui.widgets.prismDialogMotion
import tv.prism.ui.widgets.prismOpticalSurface
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberPrismDialogReveal

/* 弹窗只留四行给提示，而平台原话可能是一整个响应体；这里裁短，完整文本留在 logcat。 */
private fun loginReason(why: String) = if (why.length <= 60) why else why.take(60) + "…"

/* 扫码登录是 Prism 的扩展能力（非 MusicFree 标准）：插件负责取二维码、报状态，界面只管展示与写入。
任何一步失败都只停在这个弹窗里，音源已有的 Cookie 和手填路径不受影响。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PluginLoginQr(
    plugin: Plugin,
    client: PluginClient,
    onClose: () -> Unit,
    onApplied: suspend (JSONObject) -> Unit,
) {
    val c = LocalPrismColors.current
    /* Prism 扩展：插件可以声明同一个登录入口里的几种出码方式（QQ/微信、桌面端/网页端）。
    这是登录流程中的临时选择，所以画在二维码上方，不占配置项；没有声明的插件这一行不存在。 */
    val methods = plugin.metadata.optJSONArray("loginMethods") ?: JSONArray()
    val choosable = methods.length() > 1
    var methodKey by
        remember(plugin.id) { mutableStateOf(methods.optJSONObject(0)?.optString("key").orEmpty()) }
    var methodSwitch by remember(plugin.id) { mutableStateOf(false) }
    val methodFocus = remember { FocusRequester() }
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
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            message = "登录已确认，但保存失败：${loginReason(e.message ?: "请重试保存")}"
            qrState = PrismQrState.Failed
        }
    }
    /* A dialog opens with no focus owner, so the remote would be dead until Back. */
    PrismDialog(
        onDismissRequest = { if (qrState != PrismQrState.Saving) onClose() },
    ) {
        ApplyPrismDialogWindow()
        val reveal by rememberPrismDialogReveal()
        val qrDeviceProfile = LocalDeviceProfile.current
        val qrWindowFocused = LocalWindowInfo.current.isWindowFocused
        val qrInputMode = LocalInputModeManager.current
        var wasSaving by remember { mutableStateOf(false) }
        LaunchedEffect(qrState, qrWindowFocused) {
            if (qrState == PrismQrState.Saving) {
                wasSaving = true
                return@LaunchedEffect
            }
            if (!qrWindowFocused) return@LaunchedEffect
            if (qrState == PrismQrState.Confirmed || (wasSaving && qrState == PrismQrState.Failed)) {
                wasSaving = false
                qrInputMode.requestKeyboardModeIfRemote(qrDeviceProfile)
                if (qrDeviceProfile.touchFirst && qrInputMode.inputMode == InputMode.Touch) return@LaunchedEffect
                repeat(4) {
                    withFrameNanos {}
                    qrInputMode.requestKeyboardModeIfRemote(qrDeviceProfile)
                    if (qrDeviceProfile.touchFirst && qrInputMode.inputMode == InputMode.Touch) return@LaunchedEffect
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
            /* 换登录方式是自己按的，重新出码后焦点必须还停在那一行上；
            把它推回「刷新二维码」会让人以为界面在抢操作。
            出码也不算用户操作，所以这里不监听出码状态：以前码一出现焦点就跳到「关闭」，
            那一刻整张卡片像是自己动了一下。 */
            val target =
                if (methodSwitch && choosable) {
                    methodSwitch = false
                    methodFocus
                } else refreshFocus
            qrInputMode.requestKeyboardModeIfRemote(qrDeviceProfile)
            if (qrDeviceProfile.touchFirst && qrInputMode.inputMode == InputMode.Touch) return@LaunchedEffect
            /* 按钮比弹窗晚一帧合成，第一次要焦点可能落在还没挂载的节点上，重试到挂上为止。 */
            repeat(4) {
                withFrameNanos {}
                qrInputMode.requestKeyboardModeIfRemote(qrDeviceProfile)
                if (qrDeviceProfile.touchFirst && qrInputMode.inputMode == InputMode.Touch) return@LaunchedEffect
                if (runCatching { target.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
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
            val session =
                runCatching {
                        client.call(
                            plugin.source,
                            plugin.variables,
                            "getLoginSession",
                            JSONArray().put(methodKey),
                            plugin.id,
                        ) as? JSONObject
                    }
                    .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            val opened = session.getOrNull()
            if (opened == null) {
                /* The plugin's own error usually names the platform response (风控、参数错误、超时),
                which is the only clue the user can act on, so show it instead of a generic phrase. */
                val why = session.exceptionOrNull()?.message ?: "该音源没有返回登录会话"
                android.util.Log.w("PrismLogin", "获取二维码失败：$why")
                message = "获取二维码失败：" + loginReason(why)
                qrState = PrismQrState.Failed
                return@LaunchedEffect
            }
            fun renderQr(payload: JSONObject) {
                link = payload.optString("qrText")
                image =
                    if (link.isNotBlank()) runCatching { qrCodeBitmap(link, reserveCenter = true) }.getOrNull()
                    else
                        payload
                            .optString("qrImageBase64")
                            .takeIf { it.isNotBlank() }
                            ?.let { encoded ->
                                runCatching {
                                        val bytes =
                                            android.util.Base64.decode(
                                                encoded,
                                                android.util.Base64.NO_WRAP,
                                            )
                                        android.graphics.BitmapFactory.decodeByteArray(
                                            bytes,
                                            0,
                                            bytes.size,
                                        )
                                    }
                                    .getOrNull()
                            }
            }
            renderQr(opened)
            message =
                if (image == null) "该音源没有返回可用的二维码"
                else loginReason(opened.optString("hint")).ifBlank { "用手机 App 扫码，并在手机上确认登录" }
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
                return if (seconds > 0)
                    android.os.SystemClock.elapsedRealtime() + seconds.coerceAtMost(86400) * 1000
                else Long.MAX_VALUE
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
                val poll =
                    runCatching {
                            client.call(
                                plugin.source,
                                plugin.variables,
                                "pollLoginStatus",
                                JSONArray().put(sessionKey),
                                plugin.id,
                            ) as? JSONObject
                        }
                        .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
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
                /* 平台对某一类登录接口风控时，插件可以在轮询里直接换一张二维码（新的 session + qrText），
                界面必须接受并重画，否则用户只能关掉弹窗自己去改配置——那等于没有扫码登录。 */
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
                        message =
                            loginReason(state.optString("message")).ifBlank { "请重新获取二维码后扫码登录" }
                        android.util.Log.w("PrismLogin", "二维码失效：$message")
                        return@LaunchedEffect
                    }
                    "failed" -> {
                        qrState = PrismQrState.Failed
                        message =
                            loginReason(state.optString("message")).ifBlank { "本次登录未完成，请重新获取二维码" }
                        return@LaunchedEffect
                    }
                    else -> {
                        qrState = PrismQrState.Failed
                        /* A plugin that threw, or one that answers with a state we don't know, must still
                        tell the user why — the platform's own wording is what makes 风控 actionable. */
                        val why = state.optString("message").takeIf { it.isNotBlank() } ?: failure
                        message =
                            "无法确认登录状态" +
                                (why?.let { "：" + loginReason(it) } ?: "") +
                                "，也可以直接填写 Cookie"
                        android.util.Log.w(
                            "PrismLogin",
                            "登录状态未知：${state.optString("message")} / ${failure ?: "无"}",
                        )
                        return@LaunchedEffect
                    }
                }
            }
        }
        val dialogShape = RoundedCornerShape(20.dp)
        @OptIn(ExperimentalLayoutApi::class)
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val stackQr = maxWidth < 560.dp
            val shortWindow = maxHeight < 420.dp
            val qrImageSize = if (shortWindow) 148.dp else if (stackQr) 172.dp else 190.dp
            val qrOuterSize = qrImageSize + 16.dp
            val qrPanel = @Composable {
                /* 码到不到都画同一个槽位：等待时是一块浅底方框，明确留着这块地方；码出现时淡入填进
                同一个位置，不是凭空多出一个元素——原来的空框到二维码是硬切，看着像闪了一下。 */
                PrismQrFrame(state = qrState, showCenterBadge = link.isNotBlank() && image != null, onConfirmationFinished = onClose) {
                    Box(
                        Modifier.size(qrOuterSize)
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                c.line.copy(alpha = .30f),
                                RoundedCornerShape(12.dp),
                            )
                            .border(
                                1.dp,
                                c.line.copy(alpha = .75f),
                                RoundedCornerShape(12.dp),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        val qr = image
                        val qrFade by
                            animateFloatAsState(
                                if (qr != null || link.isNotBlank()) 1f else 0f,
                                tween(if (LocalAuraMotion.current) 220 else 0),
                                label = "二维码淡入",
                            )
                        if (qr != null)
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
                        else if (link.isNotBlank())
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
            val statusAndActions = @Composable { infoMod: Modifier ->
                Column(infoMod, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (choosable)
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
                                    (if (selected) Modifier.focusRequester(methodFocus)
                                        else Modifier)
                                        .focusProperties { down = refreshFocus },
                                    primary = selected,
                                    enabled =
                                        qrState != PrismQrState.Saving &&
                                            qrState != PrismQrState.Confirmed,
                                )
                            }
                        }
                    // Reserve the whole status slot so neither the card nor its focus rows jump.
                    val statusHeight = with(LocalDensity.current) { 88.sp.toDp() }
                    Box(
                        Modifier.fillMaxWidth().height(statusHeight).semantics {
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
                                fontSize = 16.sp,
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
                        val retryQr =
                            qrState == PrismQrState.Expired || qrState == PrismQrState.Failed
                        PrismAction(
                            when {
                                complete -> "完成"
                                savingLogin -> "保存中…"
                                retrySave -> "重试保存"
                                retryQr -> "重新获取"
                                else -> "刷新二维码"
                            },
                            {
                                when {
                                    complete -> onClose()
                                    retrySave ->
                                        confirmedVariables?.let { returned ->
                                            scope.launch { applyLogin(returned) }
                                        }
                                    else -> attempt++
                                }
                            },
                            Modifier.focusRequester(refreshFocus).focusProperties {
                                if (choosable && !complete) up = methodFocus
                                if (!complete) right = closeFocus
                            },
                            primary = complete || retryQr,
                            enabled = !savingLogin,
                        )
                        if (!complete)
                            PrismAction(
                                "返回配置",
                                onClose,
                                Modifier.focusRequester(closeFocus).focusProperties {
                                    if (choosable) up = methodFocus
                                    left = refreshFocus
                                },
                                enabled = !savingLogin,
                            )
                    }
                }
            }
            val loginRevealSpec = rememberEdgeBringIntoViewSpec(12.dp)
            val loginScroll = rememberScrollState()
            CompositionLocalProvider(
                LocalBringIntoViewSpec provides loginRevealSpec,
                LocalFocusRevealInScroll provides true,
            ) {
                Column(
                    Modifier.padding(horizontal = 16.dp)
                        .widthIn(max = 680.dp)
                        .fillMaxWidth()
                        .heightIn(max = (maxHeight - 24.dp).coerceAtLeast(240.dp))
                        .prismDialogMotion(reveal)
                        .prismOpticalSurface(dialogShape, c, isDialog = true)
                        .verticalScroll(loginScroll)
                        .padding(if (stackQr || shortWindow) 20.dp else 24.dp),
                    verticalArrangement = Arrangement.spacedBy(if (shortWindow) 14.dp else 18.dp),
                ) {
                    Text(
                        "扫码登录 · ${plugin.displayName}",
                        color = c.foreground,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (stackQr) {
                        Column(
                            Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            qrPanel()
                            statusAndActions(Modifier.fillMaxWidth())
                        }
                    } else {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(24.dp),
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
}
