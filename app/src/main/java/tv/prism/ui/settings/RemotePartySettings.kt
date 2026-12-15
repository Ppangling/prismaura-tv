package tv.prism.ui.settings

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.LocalShellTabActive
import tv.prism.ui.widgets.PrismSwitchRow
import tv.prism.ui.widgets.SettingsButton
import tv.prism.ui.widgets.SettingsCard
import tv.prism.ui.widgets.SettingsDivider
import tv.prism.ui.widgets.SettingsRow
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.rememberFocus

/**
 * Room-04/05「手机遥控与聚会」settings section.
 *
 * Uses live `partyMode` preference and `PhoneSessions` state — zero fake preview data.
 */
@Composable
internal fun RemotePartySettings(
    partyMode: Boolean,
    sessionActive: Boolean,
    connectedCount: Int,
    entry: FocusAnchor,
    entryEdge: Modifier,
    edgeToRail: Modifier,
    bodyFocusMemory: MutableState<FocusRequester?>,
    onTogglePartyMode: (Boolean) -> Unit,
    onOpenPhoneRemote: () -> Unit,
    onEndRemote: () -> Unit,
) {
    val c = LocalPrismColors.current
    val isHandset = LocalDeviceProfile.current.isHandset
    val inTouchMode = rememberInTouchMode()
    val latestInTouchMode by rememberUpdatedState(inTouchMode)
    val latestSessionActive by rememberUpdatedState(sessionActive)
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val tabActive = LocalShellTabActive.current
    val qrActionFocus = remember { FocusRequester() }
    var endRowFocused by remember { mutableStateOf(false) }

    LaunchedEffect(sessionActive, windowFocused, tabActive) {
        if (!sessionActive && endRowFocused && windowFocused && tabActive) {
            endRowFocused = false
            if (!latestInTouchMode) {
                withFrameNanos { }
                if (!runCatching { qrActionFocus.requestFocus() }.getOrDefault(false)) {
                    runCatching { entry.requester.requestFocus() }
                }
            }
        }
    }

    SettingsCategoryBanner(
        title = "手机遥控与聚会",
        subtitle = if (partyMode) {
            "聚会点歌台已开启 · 来宾仅可点歌或插播下一首，不可控制播放或修改配置"
        } else {
            "同一 Wi-Fi 下用手机相机扫码，打开网页遥控器"
        },
        warmVinyl = false,
        hideSubtitleOnShort = true,
    )

    SettingsCard("连接与模式") {
        PrismSwitchRow(
            label = "聚会点歌",
            checked = partyMode,
            onCheckedChange = onTogglePartyMode,
            modifier = Modifier
                .focusAnchor(entry)
                .then(entryEdge)
                .rememberFocus(bodyFocusMemory),
            description = "来宾仅可搜索歌曲、加入队列或插播下一首，不可切歌或修改设置",
        )
        SettingsDivider()
        val actionLabel = when {
            partyMode -> "打开聚会点歌二维码"
            isHandset -> "打开网页管理"
            else -> "打开手机遥控二维码"
        }
        val actionDesc = when {
            sessionActive && connectedCount > 0 ->
                if (partyMode) "已接入 $connectedCount 台点歌手机 · 点击查看二维码邀请更多朋友"
                else "已连接 $connectedCount 台设备 · 点击查看连接二维码"
            sessionActive ->
                if (partyMode) "聚会点歌台运行中 · 等待朋友扫码加入"
                else "遥控服务运行中 · 等待手机扫码连接"
            partyMode -> "生成局域网二维码，邀请同一 Wi-Fi 下的朋友扫码点歌"
            isHandset -> "通过网页管理曲库备份、恢复与导入 MusicFree 备份"
            else -> "扫码连接网页遥控器，支持播放控制、搜歌、音源与曲库备份"
        }
        SettingsRow(
            label = actionLabel,
            description = actionDesc,
            leadingIcon = if (partyMode) "party" else "qr",
            modifier = edgeToRail.focusRequester(qrActionFocus).rememberFocus(bodyFocusMemory),
            onActivate = onOpenPhoneRemote,
        ) {
            SettingsButton(
                label = if (sessionActive) "查看连接" else if (isHandset && !partyMode) "打开" else "扫码连接",
                onClick = onOpenPhoneRemote,
                icon = if (isHandset && !partyMode) null else "qr",
                passive = true,
            )
        }
        if (sessionActive) {
            SettingsDivider()
            SettingsRow(
                label = "结束当前连接",
                description = "关闭局域网服务并断开已接入的手机会话",
                leadingIcon = "close",
                modifier = edgeToRail
                    .onFocusChanged { if (it.hasFocus || latestSessionActive) endRowFocused = it.hasFocus }
                    .rememberFocus(bodyFocusMemory),
                onActivate = onEndRemote,
            ) {
                Text(
                    text = "断开",
                    color = c.danger,
                    fontSize = 13.sp,
                    maxLines = 1,
                )
            }
        }
    }

    SettingsCard(if (partyMode) "当前模式权限" else "手机端可用功能") {
        SettingsRow(
            label = if (partyMode) "来宾点歌" else "播放与曲库管理",
            description = if (partyMode) {
                "允许：搜索歌曲 · 加入播放队列 · 插播下一首"
            } else {
                "播放控制 · 搜索与点歌 · 管理音源 · 导入歌单 · 备份与恢复"
            },
            leadingIcon = if (partyMode) "queueNext" else "remote",
        ) {
            Glyph("info", Modifier.size(16.dp), c.muted.copy(alpha = 0.72f))
        }
    }
}
