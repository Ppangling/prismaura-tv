package tv.prism.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismSwitchRow
import tv.prism.ui.widgets.SettingsCard
import tv.prism.ui.widgets.SettingsDivider
import tv.prism.ui.widgets.SettingsRow
import tv.prism.ui.widgets.rememberFocus

/**
 * Top-of-page Room-04「更新与订阅」maintenance section rendered directly below the Sources
 * vinyl banner and above the 57+ installed sources list, guaranteeing one-step access to:
 * - 全部更新
 * - 自动更新已安装音源
 * - 订阅源管理
 * - 批量管理 (expanding inline into [SourcesBatchToolbar] when active)
 */
@Composable
internal fun SourcesMaintenancePanel(
    totalPlugins: Int,
    updatableCount: Int,
    subscriptionsCount: Int,
    busy: Boolean,
    sourceNotice: String,
    autoUpdateSubscriptions: Boolean,
    batchManaging: Boolean,
    activeReorder: Boolean,
    updateSourcesFocus: FocusRequester,
    subscriptionsRowFocus: FocusRequester,
    batchToggleFocus: FocusRequester,
    edgeToRail: Modifier,
    bodyFocusMemory: MutableState<FocusRequester?>,
    onUpdateAll: () -> Unit,
    onToggleAutoUpdate: (Boolean) -> Unit,
    onOpenSubscriptions: () -> Unit,
    onEnterBatchManage: () -> Unit,
    batchToolbar: @Composable () -> Unit,
    includeBannerActions: Boolean = false,
) {
    val c = LocalPrismColors.current
    val hint = when {
        totalPlugins == 0 -> null
        updatableCount > 0 -> "已安装 $totalPlugins 个 · 可检查 $updatableCount 个"
        else -> "已安装 $totalPlugins 个"
    }

    SettingsCard("更新与订阅", hint = hint) {
        if (includeBannerActions) {
            if (sourceNotice.isNotBlank()) {
                Text(
                    text = sourceNotice,
                    color = c.accent,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 6.dp),
                )
            }
            SettingsRow(
                label = if (busy) "更新中…" else "全部更新",
                description = if (busy) "正在检查并更新已安装音源…" else "检查已安装音源，跳过版本锁定与已停用项",
                leadingIcon = "refresh",
                modifier = Modifier
                    .focusRequester(updateSourcesFocus)
                    .then(edgeToRail)
                    .rememberFocus(bodyFocusMemory),
                onActivate = onUpdateAll,
            ) {
                Glyph("chevR", Modifier.size(16.dp), c.muted)
            }
            SettingsDivider()
        }
        PrismSwitchRow(
            label = "自动更新已安装音源",
            checked = autoUpdateSubscriptions,
            onCheckedChange = onToggleAutoUpdate,
            modifier = edgeToRail.rememberFocus(bodyFocusMemory),
            description = "后台定期检查更新，自动跳过已锁定和已停用的音源",
        )
        if (subscriptionsCount > 0) {
            SettingsDivider()
            SettingsRow(
                label = "订阅源管理",
                description = "已保存 $subscriptionsCount 个订阅地址，可同步新插件或移除订阅",
                leadingIcon = "link",
                modifier = Modifier
                    .focusRequester(subscriptionsRowFocus)
                    .then(edgeToRail)
                    .rememberFocus(bodyFocusMemory),
                onActivate = onOpenSubscriptions,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        "$subscriptionsCount 个订阅",
                        color = c.muted,
                        fontSize = 12.sp,
                        maxLines = 1,
                    )
                    Spacer(Modifier.width(2.dp))
                    Glyph("chevR", Modifier.size(16.dp), c.muted)
                }
            }
        }
        if (includeBannerActions && totalPlugins > 0) {
            SettingsDivider()
            if (batchManaging) {
                batchToolbar()
            } else if (!activeReorder) {
                SettingsRow(
                    label = "批量管理",
                    description = "批量启用、停用或移除已安装音源",
                    leadingIcon = "checklist",
                    modifier = Modifier
                        .focusRequester(batchToggleFocus)
                        .then(edgeToRail)
                        .rememberFocus(bodyFocusMemory),
                    onActivate = onEnterBatchManage,
                ) {
                    Glyph("chevR", Modifier.size(16.dp), c.muted)
                }
            }
        }
    }
}
