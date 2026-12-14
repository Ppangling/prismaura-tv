package tv.prism.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.widgets.EditorialEmptyCanvas
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismAction

/**
 * Room-04 full-canvas editorial welcome state when no music sources are installed
 * (or when all installed sources are disabled and there is no active queue/shelf content).
 * Pure Compose vinyl turntable art on the right via [EditorialEmptyCanvas], zero demo library.
 */
@Composable
internal fun HomeEmptySourceCanvas(
    installed: Boolean,
    primaryModifier: Modifier,
    secondaryModifier: Modifier,
    onPrimary: () -> Unit,
    onSecondary: () -> Unit,
    modifier: Modifier = Modifier,
    tertiaryLabel: String? = null,
    tertiaryIcon: String? = null,
    tertiaryModifier: Modifier = Modifier,
    onTertiary: (() -> Unit)? = null,
) {
    val viewport = LocalPrismViewport.current
    val compact = viewport.isCompactWidth || viewport.isShortHeight

    val title = if (installed) "启用音源，继续听歌" else "从添加音源开始"
    val body = when {
        installed -> "已安装的音源均已停用。前往音源管理重新启用后，即可继续搜索、播放与同步歌单。"
        viewport.isShortHeight -> "PrismAura 不自带曲库。音源是连接音乐服务的插件，可提供搜索、播放与歌单功能。"
        else -> "PrismAura 不自带曲库。音源是连接音乐服务的插件，可以提供搜索、播放、歌单等功能。\n\n添加可信的 MusicFree 插件，或用订阅地址一次添加多个音源。"
    }
    val primaryLabel = if (installed) "管理音源" else "添加音源"
    val primaryIcon = if (installed) "layers" else "plus"
    val secondaryLabel = if (installed) "查看使用指南" else "我还没有音源"
    val secondaryIcon = "info"

    EditorialEmptyCanvas(
        title = title,
        body = body,
        modifier = modifier,
    ) {
        PrismAction(
            label = primaryLabel,
            onClick = onPrimary,
            modifier = primaryModifier,
            primary = true,
            icon = primaryIcon,
            compact = compact,
        )
        PrismAction(
            label = secondaryLabel,
            onClick = onSecondary,
            modifier = secondaryModifier,
            primary = false,
            icon = secondaryIcon,
            compact = compact,
        )
        if (!tertiaryLabel.isNullOrBlank() && onTertiary != null) {
            PrismAction(
                label = tertiaryLabel,
                onClick = onTertiary,
                modifier = tertiaryModifier,
                primary = false,
                icon = tertiaryIcon,
                compact = compact,
            )
        }
    }
}

/**
 * Compact, borderless Room-04 notice strip shown above the Hero when all installed sources are
 * currently disabled, while the user still has a local queue or library shelves on Home.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HomeDisabledSourceBanner(
    primaryModifier: Modifier,
    secondaryModifier: Modifier,
    primaryFocus: FocusRequester,
    secondaryFocus: FocusRequester,
    onManageSources: () -> Unit,
    onHelp: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val compact = viewport.isCompactWidth || viewport.isShortHeight
    val shape = RoundedCornerShape(14.dp)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.lift)
            .padding(
                horizontal = if (compact) 14.dp else 18.dp,
                vertical = if (compact) 10.dp else 12.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Spacer(Modifier.size(6.dp).background(c.accent, CircleShape))
            Text(
                text = "音源已全部停用",
                color = c.foreground,
                fontSize = if (compact) 14.sp else 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!viewport.isCompactWidth) {
                Text(
                    text = "· 重新启用后即可继续搜索与在线播放",
                    color = c.muted,
                    fontSize = 12.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PrismAction(
                label = "管理音源",
                onClick = onManageSources,
                modifier = primaryModifier.focusProperties {
                    left = FocusRequester.Cancel
                    right = secondaryFocus
                },
                primary = true,
                icon = "layers",
                compact = true,
            )
            PrismAction(
                label = "查看使用指南",
                onClick = onHelp,
                modifier = secondaryModifier.focusProperties {
                    left = primaryFocus
                    right = FocusRequester.Cancel
                },
                primary = false,
                icon = "info",
                compact = true,
            )
        }
    }
}
