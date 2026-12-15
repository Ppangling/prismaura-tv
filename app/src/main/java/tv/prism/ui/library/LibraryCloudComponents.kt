package tv.prism.ui.library

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import tv.prism.sources.AccountEntitlementStatus
import tv.prism.sources.AccountFeedEntryEligibility
import tv.prism.sources.AccountFeedType
import tv.prism.sources.AccountStatus
import tv.prism.sources.Plugin
import tv.prism.sources.PluginAccountInfo
import tv.prism.sources.Plugins
import tv.prism.sources.accountFeedEligibility
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.widgets.AuraIconButton
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.MusicArtwork
import tv.prism.ui.widgets.PlatformIcon
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismEmptyState
import tv.prism.ui.widgets.artworkMonogramInitial
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.downTo
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.focusedMarquee
import tv.prism.ui.widgets.horizontalStripWheelScroll
import tv.prism.ui.widgets.isValidArtworkUrl
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberVisualFocusActive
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

@Composable
internal fun CloudSunIcon(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val s = size.minDimension
        val w = 1.5.dp.toPx()
        val c = Offset(size.width / 2f, size.height / 2f)
        drawCircle(color, radius = s * .21f, center = c, style = Stroke(w))
        for (i in 0 until 8) {
            val rad = i * PI / 4.0
            val dx = cos(rad).toFloat()
            val dy = sin(rad).toFloat()
            drawLine(
                color = color,
                start = Offset(c.x + dx * s * .33f, c.y + dy * s * .33f),
                end = Offset(c.x + dx * s * .44f, c.y + dy * s * .44f),
                strokeWidth = w,
                cap = StrokeCap.Round,
            )
        }
    }
}

private val CloudAvatarPalettes = listOf(
    Color(0xFFE7B38B) to Color(0xFF874350),
    Color(0xFF7693CF) to Color(0xFF3B4366),
    Color(0xFF78A89B) to Color(0xFF355450),
)

@Composable
private fun CloudAccountAvatar(
    title: String,
    avatarUrl: String,
    index: Int,
    size: Dp = 38.dp,
) {
    val trimmedUrl = avatarUrl.trim()
    if (isValidArtworkUrl(trimmedUrl)) {
        Box(Modifier.size(size).clip(CircleShape)) {
            MusicArtwork(
                title = title,
                artwork = trimmedUrl,
                modifier = Modifier.fillMaxSize(),
                sampleSize = 128,
                circular = true,
            )
        }
    } else {
        val (topColor, bottomColor) = CloudAvatarPalettes[index.mod(CloudAvatarPalettes.size)]
        val initial = remember(title) { artworkMonogramInitial(title) }
        Box(
            Modifier
                .size(size)
                .clip(CircleShape)
                .background(Brush.linearGradient(listOf(topColor, bottomColor))),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                initial,
                color = Color(0xFFFFF2DF),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun LibraryCloudProfileCard(
    plugin: Plugin,
    accountInfo: PluginAccountInfo?,
    index: Int,
    isSelected: Boolean,
    interactive: Boolean,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val compact = LocalPrismViewport.current.isTightBody
    val shape = RoundedCornerShape(14.dp)
    val nickname = accountInfo?.profile?.nickname?.trim().orEmpty()
    val avatarUrl = accountInfo?.profile?.avatar?.trim().orEmpty()
    val badge = remember(accountInfo) { accountBadgeText(accountInfo) }
    val primaryLabel = nickname.ifBlank { plugin.displayName }
    val secondaryLabel = remember(nickname, plugin.displayName, badge) {
        if (nickname.isNotBlank()) {
            listOf(plugin.displayName, badge).filter { it.isNotBlank() }.joinToString(" · ")
        } else {
            badge.ifBlank { "已登录" }
        }
    }
    val chosenBrush = remember(c) {
        Brush.linearGradient(
            listOf(
                c.accent.copy(alpha = if (c.isLight) .14f else .20f),
                c.accent.copy(alpha = if (c.isLight) .04f else .05f),
            ),
        )
    }
    val chosenBorder = c.accent.copy(alpha = if (c.isLight) .48f else .42f)

    Row(
        modifier
            .heightIn(min = if (compact) 58.dp else 64.dp)
            .then(
                if (interactive) {
                    Modifier.keepFocusVisible()
                        .auraFocus(shape, scale = 1f, ring = c.focus)
                } else Modifier,
            )
            .clip(shape)
            .then(
                if (isSelected) {
                    Modifier.background(chosenBrush).border(1.dp, chosenBorder, shape)
                } else {
                    Modifier.background(c.lift)
                },
            )
            .then(
                if (interactive && onClick != null) {
                    Modifier.semantics { selected = isSelected }
                        .tvClickable(onClick = onClick, role = Role.Button)
                } else Modifier,
            )
            .padding(
                horizontal = if (compact) 12.dp else 14.dp,
                vertical = if (compact) 10.dp else 12.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 12.dp),
    ) {
        CloudAccountAvatar(
            title = primaryLabel,
            avatarUrl = avatarUrl,
            index = index,
            size = if (compact) 34.dp else 38.dp,
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                primaryLabel,
                color = c.foreground,
                fontSize = if (compact) 14.sp else 14.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                secondaryLabel,
                color = c.muted,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (isSelected) {
            Glyph("check", Modifier.size(16.dp), c.accent)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LibraryCloudSourceStrip(
    readyPlugins: List<Plugin>,
    accountInfos: Map<String, PluginAccountInfo>,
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
    val twoUpGrid = readyPlugins.size == 2 && !viewport.isCompactWidth
    val topPad = if (viewport.isShortHeight) 8.dp else 14.dp
    val bottomPad = if (viewport.isShortHeight) 6.dp else 8.dp
    CompositionLocalProvider(
        LocalBringIntoViewSpec provides revealSpec,
        LocalFocusRevealInScroll provides true,
    ) {
        val rowModifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { state -> onSourceBarFocusChanged(state.hasFocus) }
            .then(
                if (twoUpGrid) Modifier
                else Modifier.horizontalStripWheelScroll(sourceScrollState, scope)
                    .horizontalScroll(sourceScrollState),
            )
            .padding(start = 4.dp, end = 4.dp, top = topPad, bottom = bottomPad)
        Row(
            rowModifier,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            readyPlugins.forEachIndexed { idx, candidate ->
                val isSelected = candidate.id == selectedPluginId
                val pillAnchor = sourceFocuses.getValue(candidate.id)
                val sizeModifier = if (twoUpGrid) {
                    Modifier.weight(1f)
                } else {
                    Modifier.widthIn(min = 200.dp, max = 260.dp)
                }
                LibraryCloudProfileCard(
                    plugin = candidate,
                    accountInfo = accountInfos[candidate.id],
                    index = idx,
                    isSelected = isSelected,
                    interactive = true,
                    onClick = { if (!isSelected) onSelectSource(candidate.id) },
                    modifier = sizeModifier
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
    val viewport = LocalPrismViewport.current
    Box(
        Modifier
            .fillMaxWidth()
            .padding(bottom = if (viewport.isShortHeight) 8.dp else 12.dp),
    ) {
        LibraryCloudProfileCard(
            plugin = plugin,
            accountInfo = accountInfo,
            index = 0,
            isSelected = true,
            interactive = false,
            onClick = null,
            modifier = Modifier.widthIn(max = 360.dp).fillMaxWidth(),
        )
    }
}

@Composable
internal fun CloudFeatureRow(
    title: String,
    icon: @Composable (tint: Color) -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    meta: String = "",
    compactTile: Boolean = false,
) {
    val c = LocalPrismColors.current
    val compact = LocalPrismViewport.current.isTightBody
    var focused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(focused)
    val shape = RoundedCornerShape(12.dp)
    val fill = when {
        visualFocused -> c.lift
        compactTile -> c.lift.copy(alpha = c.lift.alpha * 0.85f)
        else -> Color.Transparent
    }
    Row(
        modifier
            .heightIn(min = if (compact || compactTile) 48.dp else 54.dp)
            .keepFocusVisible()
            .onFocusChanged { focused = it.isFocused }
            .auraFocus(shape, scale = 1f, ring = c.focus)
            .clip(shape)
            .background(fill)
            .tvClickable(onClick = onClick, role = Role.Button)
            .padding(
                horizontal = if (compact) 10.dp else 14.dp,
                vertical = if (compact || compactTile) 10.dp else 12.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 14.dp),
    ) {
        icon(if (visualFocused) c.focus else c.foreground.copy(alpha = .85f))
        Text(
            title,
            color = if (visualFocused) c.focus else c.foreground,
            fontSize = if (compact) 14.5.sp else 15.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (meta.isNotBlank()) {
            Text(
                meta,
                color = c.muted,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(2.dp))
        }
        Glyph("chevR", Modifier.size(15.dp), if (visualFocused) c.focus else c.muted)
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

/**
 * Room-06.3 `.cloudTop` header row for the Cloud panel:
 * - Left: optional compact category trigger (narrow/portrait only) + active cloud source name.
 *   When >= 2 account-ready sources exist, the source name acts as a focusable dropdown button
 *   (`{sourceName} ▾`) opening the source switcher popup; with a single source it renders as a
 *   calm non-focusable title.
 * - Right: lightweight refresh icon button.
 */
@Composable
internal fun LibraryCloudTopBar(
    selectedPlugin: Plugin,
    multiSource: Boolean,
    sourceSwitchFocus: FocusAnchor,
    refreshFocus: FocusAnchor,
    onOpenSourcePicker: () -> Unit,
    onRefresh: () -> Unit,
    onSourceAnchorBounds: (Rect) -> Unit = {},
    onDownFromTopBar: () -> Boolean = { false },
    onControlFocused: (FocusRequester) -> Unit = {},
    leftRailFocus: FocusAnchor? = null,
    navFocus: FocusRequester? = null,
    categoryTrigger: (@Composable (Modifier) -> Unit)? = null,
    categoryTriggerFocus: FocusAnchor? = null,
    downFallbackTargets: List<FocusAnchor> = emptyList(),
    statusBadge: String = "",
    statusError: Boolean = false,
    topBarAnchor: FocusAnchor? = null,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val isTv = LocalDeviceProfile.current.isTv
    val compact = viewport.isCompactWidth
    val narrow = categoryTrigger != null

    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = if (compact) 42.dp else 46.dp)
            .padding(start = 6.dp, end = 4.dp, top = 2.dp, bottom = if (viewport.isShortHeight) 4.dp else 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp),
    ) {
        Row(
            Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp),
        ) {
            if (categoryTrigger != null) {
                categoryTrigger(
                    Modifier
                        .onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
                                onDownFromTopBar()
                            } else false
                        }
                        .focusProperties {
                            left = FocusRequester.Cancel
                            right = when {
                                multiSource && sourceSwitchFocus.attached -> sourceSwitchFocus.requester
                                refreshFocus.attached -> refreshFocus.requester
                                else -> FocusRequester.Cancel
                            }
                            if (navFocus != null) up = navFocus
                            downFallbackTargets.firstOrNull { it.attached }?.let { down = it.requester }
                        },
                )
            }

            if (multiSource) {
                var focused by remember { mutableStateOf(false) }
                val visualFocused = rememberVisualFocusActive(focused)
                val triggerShape = RoundedCornerShape(if (isTv) 10.dp else 14.dp)
                val triggerBg = when {
                    !isTv -> c.lift
                    visualFocused -> c.lift
                    else -> Color.Transparent
                }
                Row(
                    Modifier
                        .weight(1f, fill = false)
                        .heightIn(min = if (isTv) 42.dp else 44.dp)
                        .onGloballyPositioned { onSourceAnchorBounds(it.boundsInWindow()) }
                        .focusAnchor(sourceSwitchFocus)
                        .then(if (topBarAnchor != null) Modifier.focusAnchor(topBarAnchor) else Modifier)
                        .onFocusChanged {
                            focused = it.isFocused
                            if (it.isFocused) onControlFocused(sourceSwitchFocus.requester)
                        }
                        .onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
                                onDownFromTopBar()
                            } else false
                        }
                        .focusProperties {
                            left = when {
                                categoryTriggerFocus?.attached == true -> categoryTriggerFocus.requester
                                leftRailFocus?.attached == true -> leftRailFocus.requester
                                else -> FocusRequester.Cancel
                            }
                            right = if (refreshFocus.attached) refreshFocus.requester else FocusRequester.Cancel
                            if (navFocus != null) up = navFocus
                            downFallbackTargets.firstOrNull { it.attached }?.let { down = it.requester }
                        }
                        .auraFocus(triggerShape, scale = 1f, ring = c.focus)
                        .clip(triggerShape)
                        .background(triggerBg)
                        .semantics { contentDescription = "切换云端音源 · ${selectedPlugin.displayName}" }
                        .tvClickable(onClick = onOpenSourcePicker, role = Role.Button)
                        .padding(
                            horizontal = if (isTv) 6.dp else if (compact) 10.dp else 13.dp,
                            vertical = if (isTv) 4.dp else 8.dp,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp),
                ) {
                    Text(
                        text = selectedPlugin.displayName,
                        color = if (narrow) c.accent else if (visualFocused) c.focus else c.foreground,
                        fontSize = when {
                            narrow -> 15.sp
                            isTv -> 23.sp
                            else -> 21.sp
                        },
                        fontWeight = if (narrow) FontWeight.Medium else FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false).focusedMarquee(visualFocused),
                    )
                    Glyph("chev", Modifier.size(if (compact) 14.dp else 16.dp), c.accent)
                }
            } else {
                Text(
                    text = selectedPlugin.displayName,
                    color = if (narrow) c.accent else c.foreground,
                    fontSize = when {
                        narrow -> 15.sp
                        isTv -> 23.sp
                        else -> 21.sp
                    },
                    fontWeight = if (narrow) FontWeight.Medium else FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).padding(horizontal = if (narrow) 4.dp else 2.dp),
                )
            }
            if (statusBadge.isNotBlank() && !compact) {
                val badgeTint = if (statusError) c.danger else c.muted
                val badgeBg = if (statusError) c.danger.copy(alpha = 0.14f) else c.lift
                val badgeBorder = if (statusError) c.danger.copy(alpha = 0.36f) else c.line
                Box(
                    Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(badgeBg)
                        .border(1.dp, badgeBorder, RoundedCornerShape(999.dp))
                        .padding(horizontal = 9.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = statusBadge,
                        color = badgeTint,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
        }

        AuraIconButton(
            icon = "refresh",
            description = "刷新云端内容",
            onClick = onRefresh,
            size = if (compact) 36.dp else 38.dp,
            modifier = Modifier
                .focusAnchor(refreshFocus)
                .then(if (!multiSource && topBarAnchor != null) Modifier.focusAnchor(topBarAnchor) else Modifier)
                .onFocusChanged { if (it.isFocused) onControlFocused(refreshFocus.requester) }
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
                        onDownFromTopBar()
                    } else false
                }
                .focusProperties {
                    left = when {
                        multiSource && sourceSwitchFocus.attached -> sourceSwitchFocus.requester
                        categoryTriggerFocus?.attached == true -> categoryTriggerFocus.requester
                        leftRailFocus?.attached == true -> leftRailFocus.requester
                        else -> FocusRequester.Cancel
                    }
                    right = FocusRequester.Cancel
                    if (navFocus != null) up = navFocus
                    downFallbackTargets.firstOrNull { it.attached }?.let { down = it.requester }
                },
        )
    }
}

/**
 * Room-06.3 side-by-side Cloud recommendation hero card (`.cloudcard` for 每日推荐 & 私人雷达).
 * Uses a guaranteed dark atmospheric scrim over soft artwork/ambient waves so white title text
 * and focus ring stay high-contrast legible across dark, porcelain light, and monochrome themes.
 */
@Composable
internal fun CloudRecommendationCard(
    title: String,
    subtitle: String,
    kind: AccountFeedType,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    artwork: String = "",
    secondaryStyle: Boolean = false,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val compact = viewport.isCompactWidth
    val cardHeight = when {
        viewport.isUltraShortHeight -> 74.dp
        compact -> 88.dp
        else -> 91.dp
    }
    var focused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(focused)
    val shape = RoundedCornerShape(10.dp)
    val isRadar = kind == AccountFeedType.PERSONAL_RADAR
    val hasArtwork = isValidArtworkUrl(artwork)

    val gradientColors = remember(isRadar, secondaryStyle, c.glow, c.accent) {
        val accentHint = lerp(c.glow, c.accent, 0.35f)
        when {
            !isRadar && !secondaryStyle -> listOf(
                lerp(Color(0xFF33201B), accentHint, 0.14f),
                lerp(Color(0xFF47251B), accentHint, 0.22f),
                Color(0xFF211715),
            )
            isRadar && !secondaryStyle -> listOf(
                lerp(Color(0xFF17112B), accentHint, 0.10f),
                lerp(Color(0xFF231D46), accentHint, 0.16f),
                Color(0xFF151223),
            )
            !isRadar -> listOf(
                lerp(Color(0xFF0E1D2B), accentHint, 0.12f),
                lerp(Color(0xFF193245), accentHint, 0.18f),
                Color(0xFF101922),
            )
            else -> listOf(
                lerp(Color(0xFF2C1317), accentHint, 0.12f),
                lerp(Color(0xFF431D24), accentHint, 0.18f),
                Color(0xFF1E1215),
            )
        }
    }
    val motifTint = remember(isRadar, secondaryStyle, c.accent) {
        if (isRadar) lerp(Color(0xFFAAB4FF), c.accent, 0.35f)
        else lerp(Color(0xFFFFD8A8), c.accent, 0.45f)
    }

    Box(
        modifier
            .height(cardHeight)
            .keepFocusVisible()
            .onFocusChanged { focused = it.isFocused }
            .auraFocus(shape, scale = 1.015f, ring = c.focus)
            .clip(shape)
            .background(Brush.horizontalGradient(gradientColors))
            .tvClickable(onClick = onClick, role = Role.Button),
    ) {
        // Optional ambient artwork from already-cached feed (zero extra network requests).
        if (hasArtwork) {
            MusicArtwork(
                title = title,
                artwork = artwork,
                modifier = Modifier.fillMaxSize().alpha(0.36f),
                sampleSize = 240,
                contentDescription = null,
            )
        }
        // Subtle atmospheric motif on the right edge.
        Canvas(Modifier.fillMaxSize()) {
            val cx = size.width * 0.86f
            val cy = size.height * 0.52f
            val r = size.height * 0.85f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(motifTint.copy(alpha = if (visualFocused) 0.24f else 0.16f), Color.Transparent),
                    center = Offset(cx, cy),
                    radius = r,
                ),
                radius = r,
                center = Offset(cx, cy),
            )
            val strokeW = 1.2.dp.toPx()
            val arcColor = motifTint.copy(alpha = if (visualFocused) 0.24f else 0.14f)
            if (isRadar) {
                for (scale in listOf(0.32f, 0.56f, 0.80f)) {
                    val ar = size.height * scale
                    drawCircle(
                        color = arcColor,
                        radius = ar,
                        center = Offset(cx, cy),
                        style = Stroke(strokeW),
                    )
                }
            } else {
                drawCircle(
                    color = arcColor,
                    radius = size.height * 0.42f,
                    center = Offset(cx, cy),
                    style = Stroke(strokeW),
                )
                drawCircle(
                    color = arcColor.copy(alpha = arcColor.alpha * 0.6f),
                    radius = size.height * 0.68f,
                    center = Offset(cx, cy),
                    style = Stroke(strokeW),
                )
            }
        }
        // Protective directional dark scrim guaranteeing crisp white text contrast.
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        0f to Color(0xD8120E0B),
                        0.55f to Color(0x8A120E0B),
                        1f to Color(0x40120E0B),
                    ),
                ),
        )
        Box(
            Modifier
                .fillMaxSize()
                .border(0.75.dp, Color.White.copy(alpha = if (visualFocused) 0.22f else 0.11f), shape),
        )
        Row(
            Modifier
                .fillMaxSize()
                .padding(horizontal = if (compact) 14.dp else 21.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 5.dp),
            ) {
                Text(
                    text = title,
                    color = if (visualFocused) Color.White else Color(0xFFFFF8EF),
                    fontSize = if (compact) 17.sp else 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.focusedMarquee(visualFocused),
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        color = Color(0xDCFFF9EF),
                        fontSize = if (compact) 12.sp else 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!compact) {
                Glyph(
                    "chevR",
                    Modifier.size(16.dp),
                    Color(0xFFFFF8EF).copy(alpha = if (visualFocused) 0.98f else 0.72f),
                )
            }
        }
    }
}

@Composable
internal fun LibraryCloudUnavailableCard(
    plugin: Plugin,
    isEntryTarget: Boolean,
    upModifier: Modifier,
    entryFocus: FocusAnchor,
    miniFocus: FocusRequester,
    leftFocus: FocusAnchor? = null,
    onOpenConfig: () -> Unit,
    onActionFocused: (FocusRequester) -> Unit,
) {
    val actionFocus = remember(plugin.id) { FocusAnchor() }
    PrismEmptyState(
        hint = "暂不支持云端同步",
        action = "管理音源",
        onAction = onOpenConfig,
        actionModifier = Modifier
            .keepFocusVisible()
            .focusAnchor(actionFocus)
            .then(if (isEntryTarget) Modifier.focusAnchor(entryFocus) else Modifier)
            .then(upModifier)
            .downToMiniSafely(miniFocus, cancelWhenUnavailable = false)
            .focusProperties {
                left = leftFocus?.takeIf { it.attached }?.requester ?: FocusRequester.Cancel
                right = FocusRequester.Cancel
                down = FocusRequester.Cancel
            }
            .onFocusChanged { if (it.isFocused) onActionFocused(actionFocus.requester) },
        centered = true,
        icon = "cloud",
        subtitle = "「${plugin.displayName}」当前不提供云端歌单或个性化推荐",
    )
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
    leftFocus: FocusAnchor? = null,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val compact = viewport.isCompactWidth
    val configFocus = remember(plugin.id) { FocusRequester() }
    val looksExpired = remember(error) {
        error.contains("过期") || error.contains("失效") || error.contains("登录")
    }
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(c.lift)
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
                    .then(errorUp).downToMiniSafely(miniFocus, cancelWhenUnavailable = false)
                    .focusProperties {
                        left = leftFocus?.takeIf { it.attached }?.requester ?: FocusRequester.Cancel
                        right = configFocus
                        down = FocusRequester.Cancel
                    }
                    .onFocusChanged { if (it.isFocused) onActionFocused(playlistRetryFocus.requester) },
                primary = true,
                icon = "refresh",
                compact = compact,
            )
            PrismAction(
                if (looksExpired) "重新登录" else "管理音源",
                onOpenConfig,
                Modifier.keepFocusVisible()
                    .focusRequester(configFocus)
                    .then(errorUp).downToMiniSafely(miniFocus, cancelWhenUnavailable = false)
                    .focusProperties {
                        left = playlistRetryFocus.requester
                        right = FocusRequester.Cancel
                        down = FocusRequester.Cancel
                    }
                    .onFocusChanged { if (it.isFocused) onActionFocused(configFocus) },
                icon = if (looksExpired) "qr" else "settings",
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
    leftFocus: FocusAnchor? = null,
) {
    PrismEmptyState(
        hint = "当前账号暂无歌单",
        action = if (loading) "加载中…" else "重新加载",
        onAction = onReload,
        actionModifier = Modifier.keepFocusVisible()
            .focusAnchor(playlistRetryFocus)
            .then(if (isEntryTarget) Modifier.focusAnchor(entryFocus) else Modifier)
            .then(upModifier).downToMiniSafely(miniFocus, cancelWhenUnavailable = false)
            .focusProperties {
                left = leftFocus?.takeIf { it.attached }?.requester ?: FocusRequester.Cancel
                down = FocusRequester.Cancel
            }
            .onFocusChanged { if (it.isFocused) onActionFocused(playlistRetryFocus.requester) },
        centered = true,
        icon = "playlist",
        subtitle = "在对应音乐平台创建或收藏歌单后，可刷新同步到这里",
    )
}

internal fun cloudSourcePickerOrder(
    plugin: Plugin,
    info: PluginAccountInfo?,
    plugins: Plugins,
    readyPluginIds: Set<String>,
): Int {
    if (info?.status == AccountStatus.EXPIRED) return 1
    val loggedIn = when {
        plugin.id in readyPluginIds -> true
        plugin.capabilities.has("accountInfo") && info?.status == AccountStatus.AUTHENTICATED -> true
        plugin.capabilities.has("accountInfo") && info?.status == AccountStatus.UNAUTHENTICATED -> false
        plugin.capabilities.hasAccountFeeds ->
            plugins.accountFeedEligibility(plugin, info) == AccountFeedEntryEligibility.READY
        else -> false
    }
    return if (loggedIn) 0 else 2
}

internal fun cloudSourcePickerDescription(
    plugin: Plugin,
    info: PluginAccountInfo?,
    plugins: Plugins,
    readyPluginIds: Set<String>,
): String {
    val nickname = info?.profile?.nickname?.trim().orEmpty()
    val badge = accountBadgeText(info)
    return when (cloudSourcePickerOrder(plugin, info, plugins, readyPluginIds)) {
        0 -> listOf("已登录", nickname, badge).filter { it.isNotBlank() }.joinToString(" · ")
        1 -> listOf("登录已过期", nickname).filter { it.isNotBlank() }.joinToString(" · ")
        else -> "未登录"
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LibraryCloudAuthGateCard(
    plugin: Plugin,
    expired: Boolean,
    canLoginQr: Boolean,
    upModifier: Modifier,
    entryFocus: FocusAnchor,
    loginActionFocus: FocusAnchor,
    miniFocus: FocusRequester,
    leftFocus: FocusAnchor? = null,
    onLogin: () -> Unit,
    onOpenConfig: () -> Unit,
    onActionFocused: (FocusRequester) -> Unit,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val compact = viewport.isCompactWidth
    val configFocus = remember(plugin.id) { FocusRequester() }
    val primaryEdges = Modifier
        .keepFocusVisible()
        .focusAnchor(loginActionFocus)
        .focusAnchor(entryFocus)
        .then(upModifier).downToMiniSafely(miniFocus, cancelWhenUnavailable = false)
        .focusProperties {
            left = leftFocus?.takeIf { it.attached }?.requester ?: FocusRequester.Cancel
            if (!canLoginQr) right = FocusRequester.Cancel
            down = FocusRequester.Cancel
        }
        .onFocusChanged { if (it.isFocused) onActionFocused(loginActionFocus.requester) }
    val secondaryEdges = Modifier
        .keepFocusVisible()
        .focusRequester(configFocus)
        .then(upModifier).downToMiniSafely(miniFocus, cancelWhenUnavailable = false)
        .focusProperties {
            right = FocusRequester.Cancel
            down = FocusRequester.Cancel
        }
        .onFocusChanged { if (it.isFocused) onActionFocused(configFocus) }

    if (expired) {
        PrismEmptyState(
            hint = "登录已过期",
            action = "重新登录",
            onAction = onLogin,
            actionModifier = primaryEdges,
            centered = true,
            icon = "cloud",
            subtitle = "重新登录后即可继续浏览同步歌单与推荐",
            secondaryActionLabel = if (canLoginQr) "账号配置" else null,
            onSecondaryAction = if (canLoginQr) onOpenConfig else null,
            secondaryActionEdges = secondaryEdges,
        )
        return
    }

    val capabilitySummary = remember(plugin) {
        val parts = buildList {
            if (plugin.capabilities.dailyRecommend) add("每日推荐")
            if (plugin.capabilities.personalRadar) add("私人雷达")
            if (plugin.capabilities.userPlaylists) add("账号歌单")
        }
        if (parts.isEmpty()) "云端账号内容" else parts.joinToString("、")
    }
    val body = if (canLoginQr) {
        "${plugin.displayName} 支持同步$capabilitySummary，扫码登录后即可直接在此浏览。"
    } else {
        "${plugin.displayName} 支持同步$capabilitySummary，配置账号凭据后即可直接在此浏览。"
    }

    Box(
        Modifier.fillMaxWidth().padding(vertical = if (viewport.isShortHeight) 8.dp else 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(c.lift)
                .border(1.dp, c.line, RoundedCornerShape(18.dp))
                .padding(horizontal = if (compact) 16.dp else 28.dp, vertical = if (viewport.isShortHeight) 16.dp else 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(c.panel).border(1.dp, c.line, RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center,
            ) {
                PlatformIcon(plugin.platform, Modifier.size(30.dp))
            }
            Text(
                text = "登录「${plugin.displayName}」",
                color = c.foreground,
                fontSize = if (compact) 16.sp else 17.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(text = body, color = c.muted, fontSize = 13.sp, lineHeight = 19.sp)
            FlowRow(
                Modifier.padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PrismAction(
                    label = "去登录",
                    onClick = onLogin,
                    modifier = primaryEdges.focusProperties { if (canLoginQr) right = configFocus },
                    primary = true,
                    icon = if (canLoginQr) "qr" else "settings",
                    compact = compact,
                )
                if (canLoginQr) {
                    PrismAction(
                        label = "账号配置",
                        onClick = onOpenConfig,
                        modifier = secondaryEdges.focusProperties { left = loginActionFocus.requester },
                        icon = "settings",
                        compact = compact,
                    )
                }
            }
        }
    }
}
