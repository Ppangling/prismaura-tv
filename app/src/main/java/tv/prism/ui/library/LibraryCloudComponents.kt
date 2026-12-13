package tv.prism.ui.library

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import java.util.Calendar
import tv.prism.sources.AccountEntitlementStatus
import tv.prism.sources.Plugin
import tv.prism.sources.PluginAccountInfo
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PlatformIcon
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismEmptyState
import tv.prism.ui.widgets.PrismPillChip
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.downTo
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.horizontalStripWheelScroll
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.prismOpticalSurface
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.tvClickable
import tv.prism.ui.widgets.upTo

internal fun accountBadgeText(info: PluginAccountInfo?): String {
    if (info == null) return ""
    val level = info.level.trim()
    val activeEntitlement = info.entitlements
        .firstOrNull { it.status == AccountEntitlementStatus.ACTIVE }
        ?.name
        ?.trim()
        .orEmpty()
    return listOf(level, activeEntitlement).filter { it.isNotBlank() }.distinct().joinToString(" · ")
}

internal fun todayCalendarBadge(): Pair<String, String> {
    val cal = Calendar.getInstance()
    val day = "%02d".format(cal.get(Calendar.DAY_OF_MONTH))
    val weekday = when (cal.get(Calendar.DAY_OF_WEEK)) {
        Calendar.SUNDAY -> "周日"
        Calendar.MONDAY -> "周一"
        Calendar.TUESDAY -> "周二"
        Calendar.WEDNESDAY -> "周三"
        Calendar.THURSDAY -> "周四"
        Calendar.FRIDAY -> "周五"
        else -> "周六"
    }
    return day to weekday
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LibraryCloudSourceStrip(
    readyPlugins: List<Plugin>,
    selectedPluginId: String,
    sourceFocuses: Map<String, FocusAnchor>,
    entryFocus: FocusAnchor,
    tabFocus: FocusAnchor,
    firstRecFocus: FocusAnchor,
    firstPlaylistFocus: FocusAnchor,
    playlistRetryFocus: FocusAnchor,
    moreFocus: FocusAnchor,
    sourceBarFocused: Boolean,
    onSourceBarFocusChanged: (Boolean) -> Unit,
    onPillFocused: (FocusRequester) -> Unit,
    onDownFromPill: () -> Boolean,
    onSelectSource: (String) -> Unit,
) {
    val viewport = LocalPrismViewport.current
    val compactPill = viewport.isTightBody
    val scope = rememberCoroutineScope()
    val revealSpec = rememberEdgeBringIntoViewSpec(12.dp)
    val sourceScrollState = rememberScrollState()
    val selectedSourceBringIntoView = remember { BringIntoViewRequester() }
    LaunchedEffect(selectedPluginId) {
        if (!sourceBarFocused) {
            withFrameNanos {}
            runCatching { selectedSourceBringIntoView.bringIntoView() }
        }
    }
    CompositionLocalProvider(
        LocalBringIntoViewSpec provides revealSpec,
        LocalFocusRevealInScroll provides true,
    ) {
        Row(
            Modifier.fillMaxWidth()
                .onFocusChanged { state -> onSourceBarFocusChanged(state.hasFocus) }
                .horizontalStripWheelScroll(sourceScrollState, scope)
                .horizontalScroll(sourceScrollState)
                .padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            readyPlugins.forEachIndexed { idx, candidate ->
                val isSelected = candidate.id == selectedPluginId
                val pillAnchor = sourceFocuses.getValue(candidate.id)
                PrismPillChip(
                    label = candidate.displayName,
                    onClick = { if (!isSelected) onSelectSource(candidate.id) },
                    selected = isSelected,
                    compact = compactPill,
                    role = Role.Button,
                    leading = {
                        PlatformIcon(
                            candidate.platform,
                            Modifier.size(if (compactPill) 15.dp else 16.dp),
                        )
                    },
                    modifier = Modifier
                        .focusAnchor(pillAnchor)
                        .then(
                            if (isSelected) {
                                Modifier.focusAnchor(entryFocus)
                                    .bringIntoViewRequester(selectedSourceBringIntoView)
                            } else Modifier,
                        )
                        .onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
                                onDownFromPill()
                            } else false
                        }
                        .focusProperties {
                            upTo(tabFocus)
                            downTo(firstRecFocus, firstPlaylistFocus, playlistRetryFocus, moreFocus)
                            left = readyPlugins.getOrNull(idx - 1)?.let { sourceFocuses.getValue(it.id).requester }
                                ?: FocusRequester.Cancel
                            right = readyPlugins.getOrNull(idx + 1)?.let { sourceFocuses.getValue(it.id).requester }
                                ?: FocusRequester.Cancel
                        }
                        .onFocusChanged { state ->
                            if (state.isFocused) {
                                onPillFocused(pillAnchor.requester)
                            }
                        },
                )
            }
        }
    }
}

@Composable
internal fun LibraryCloudSingleSourceStatusRow(
    plugin: Plugin,
    accountInfo: PluginAccountInfo?,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val badge = remember(accountInfo) { accountBadgeText(accountInfo) }
    Row(
        Modifier.fillMaxWidth().padding(start = 2.dp, end = 2.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PlatformIcon(plugin.platform, Modifier.size(16.dp))
        Text(
            plugin.displayName,
            color = c.foreground.copy(alpha = .9f),
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (badge.isNotBlank()) {
            Text(
                badge,
                color = c.accent,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 120.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(c.accent.copy(alpha = .12f))
                    .border(1.dp, c.accent.copy(alpha = .28f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 7.dp, vertical = 2.dp),
            )
        }
        if (!viewport.isCompactBody) {
            Text(
                "· 云端同步（仅浏览）",
                color = c.muted,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun CloudRecommendationCard(
    title: String,
    subtitle: String,
    badge: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val compact = LocalPrismViewport.current.isTightBody
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier
            .heightIn(min = if (compact) 68.dp else 76.dp)
            .keepFocusVisible()
            .auraFocus(shape, scale = 1.015f)
            .prismOpticalSurface(shape, c, tier)
            .tvClickable(onClick = onClick, role = Role.Button)
            .padding(
                horizontal = if (compact) 12.dp else 16.dp,
                vertical = if (compact) 10.dp else 12.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 11.dp else 14.dp),
    ) {
        badge()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                title,
                color = c.foreground,
                fontSize = if (compact) 15.sp else 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                subtitle,
                color = c.muted,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Glyph("chevR", Modifier.size(16.dp), c.accent)
    }
}

@Composable
internal fun LibraryCloudRefreshErrorBanner(error: String) {
    val c = LocalPrismColors.current
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(c.danger.copy(alpha = .12f))
            .border(1.dp, c.danger.copy(alpha = .35f), RoundedCornerShape(10.dp))
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Glyph("info", Modifier.size(16.dp), c.danger)
        Text(
            "刷新失败：$error（已保留当前列表）",
            color = c.foreground,
            fontSize = 12.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LibraryCloudPlaylistsErrorCard(
    plugin: Plugin,
    error: String,
    loading: Boolean,
    isEntryTarget: Boolean,
    errorUp: Modifier,
    playlistRetryFocus: FocusAnchor,
    entryFocus: FocusAnchor,
    miniFocus: FocusRequester,
    onRetry: () -> Unit,
    onOpenConfig: () -> Unit,
    onActionFocused: (FocusRequester) -> Unit,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val compact = viewport.isCompactWidth
    val configFocus = remember(plugin.id) { FocusRequester() }
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(c.foreground.copy(alpha = .04f))
            .border(1.dp, c.line.copy(alpha = .55f), RoundedCornerShape(16.dp))
            .padding(horizontal = if (compact) 16.dp else 22.dp, vertical = if (compact) 14.dp else 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Glyph("info", Modifier.size(19.dp), c.accent)
            Text(
                "无法加载「${plugin.displayName}」的账号歌单",
                color = c.foreground,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
            )
        }
        Text(
            error,
            color = c.muted,
            fontSize = 13.sp,
            lineHeight = 20.sp,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
        )
        FlowRow(
            Modifier.padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PrismAction(
                if (loading) "重试中…" else "重试",
                onRetry,
                Modifier.keepFocusVisible()
                    .focusAnchor(playlistRetryFocus)
                    .then(if (isEntryTarget) Modifier.focusAnchor(entryFocus) else Modifier)
                    .then(errorUp)
                    .focusProperties {
                        left = FocusRequester.Cancel
                        right = configFocus
                        down = miniFocus
                    }
                    .onFocusChanged {
                        if (it.isFocused) {
                            onActionFocused(playlistRetryFocus.requester)
                        }
                    },
                primary = true,
                icon = "refresh",
                compact = compact,
            )
            PrismAction(
                "去登录 / 检查配置",
                onOpenConfig,
                Modifier.keepFocusVisible()
                    .focusRequester(configFocus)
                    .then(errorUp)
                    .focusProperties {
                        left = playlistRetryFocus.requester
                        right = FocusRequester.Cancel
                        down = miniFocus
                    }
                    .onFocusChanged {
                        if (it.isFocused) {
                            onActionFocused(configFocus)
                        }
                    },
                icon = "settings",
                compact = compact,
            )
        }
    }
}

@Composable
internal fun LibraryCloudPlaylistsEmptyCard(
    loading: Boolean,
    isEntryTarget: Boolean,
    upModifier: Modifier,
    playlistRetryFocus: FocusAnchor,
    entryFocus: FocusAnchor,
    miniFocus: FocusRequester,
    onReload: () -> Unit,
    onActionFocused: (FocusRequester) -> Unit,
) {
    PrismEmptyState(
        hint = "当前账号暂无歌单。",
        action = if (loading) "加载中…" else "重新加载",
        onAction = onReload,
        actionModifier = Modifier.keepFocusVisible()
            .focusAnchor(playlistRetryFocus)
            .then(if (isEntryTarget) Modifier.focusAnchor(entryFocus) else Modifier)
            .then(upModifier)
            .focusProperties { down = miniFocus }
            .onFocusChanged {
                if (it.isFocused) {
                    onActionFocused(playlistRetryFocus.requester)
                }
            },
    )
}
