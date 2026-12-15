package tv.prism.ui.library

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin
import tv.prism.library.MusicPlaylist
import tv.prism.sources.AccountStatus
import tv.prism.sources.MusicPlatform
import tv.prism.sources.Plugin
import tv.prism.sources.PluginAccountInfo
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.currentPrismViewport
import tv.prism.ui.widgets.*

/* Room-04 underline category tab aligned with lib.css / albums4.png / p2.png:
   clean label (plus optional leading icon for 云端, hidden on compact phone width),
   subtle lift surface on focus, and crisp bottom accent bar when active. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PrismLibraryTab(
    label: String,
    count: Int = 0,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: String? = null,
    showNoticeDot: Boolean = false,
    onLongPress: (() -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    val viewport = currentPrismViewport()
    val compactTab = viewport.isTightBody
    val hideIcon = viewport.isCompactWidth
    val tabBringIntoView = remember { BringIntoViewRequester() }
    LaunchedEffect(selected) {
        if (selected) {
            withFrameNanos { }
            runCatching { tabBringIntoView.bringIntoView() }
        }
    }
    val tabShape = RoundedCornerShape(10.dp)
    PrismInteractiveSurface(
        onClick = onClick,
        modifier = modifier.bringIntoViewRequester(tabBringIntoView),
        shape = tabShape,
        selected = selected,
        focusScale = 1f,
        focusRing = c.focus,
        revealOnFocus = true,
        role = Role.Button,
        onLongPress = onLongPress,
        contentPadding = PaddingValues(
            horizontal = if (compactTab) 7.dp else 10.dp,
            vertical = if (compactTab) 5.dp else 6.dp,
        ),
    ) { focused ->
        val labelColor = when {
            selected -> c.accent
            focused -> c.foreground
            else -> c.muted
        }
        Column(
            modifier = if (focused && !selected) {
                Modifier.clip(RoundedCornerShape(8.dp))
                    .background(c.lift)
                    .padding(horizontal = 2.dp)
            } else {
                Modifier
            },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (compactTab) 4.dp else 6.dp),
            ) {
                if (leadingIcon != null && !hideIcon) {
                    Glyph(leadingIcon, Modifier.size(if (compactTab) 14.dp else 16.dp), labelColor)
                }
                Text(
                    label,
                    color = labelColor,
                    fontSize = if (compactTab) 14.sp else 15.5.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                )
                if (count > 0) {
                    Text(
                        "$count",
                        color = if (selected) c.accent else c.muted.copy(alpha = .76f),
                        fontSize = 11.sp,
                        maxLines = 1,
                    )
                } else if (showNoticeDot) {
                    Box(
                        Modifier.size(5.dp).background(
                            c.accent.copy(alpha = if (selected) .92f else .68f),
                            CircleShape,
                        ),
                    )
                }
            }
            Spacer(Modifier.height(if (compactTab) 4.dp else 5.dp))
            Box(
                Modifier.width(if (compactTab) 16.dp else 20.dp)
                    .height(2.5.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (selected) c.accent else Color.Transparent),
            )
        }
    }
}

internal enum class LibraryActionStyle {
    Primary,
    AccentSoft,
    Standard,
    Quiet,
}

/**
 * Room-04 lightweight toolbar capsule aligned with lib.css / skins.css (`background: var(--lift)`):
 * calm translucent pills with crisp foreground ink so actions complement covers without visual clutter.
 */
@Composable
internal fun LibraryToolbarAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: LibraryActionStyle = LibraryActionStyle.Standard,
    enabled: Boolean = true,
    destructive: Boolean = false,
    active: Boolean = false,
    icon: String? = null,
) {
    val c = LocalPrismColors.current
    val viewport = currentPrismViewport()
    val compact = viewport.isCompactWidth
    var focused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(focused)
    val isPrimary = style == LibraryActionStyle.Primary && !destructive
    val isAccentSoft = style == LibraryActionStyle.AccentSoft && !isPrimary && !destructive
    val isActiveToggle = active && !isPrimary && !destructive
    val isQuiet = style == LibraryActionStyle.Quiet && !isPrimary && !isAccentSoft && !isActiveToggle && !destructive

    val ink = when {
        destructive -> c.danger
        isPrimary -> c.onAccent
        isActiveToggle -> c.accent
        isQuiet && !visualFocused -> c.foreground.copy(alpha = .86f)
        else -> c.foreground
    }
    val iconTint = when {
        destructive -> c.danger
        isPrimary -> c.onAccent
        isActiveToggle || isAccentSoft -> c.accent
        isQuiet && !visualFocused -> c.foreground.copy(alpha = .78f)
        else -> c.foreground.copy(alpha = .88f)
    }
    val focusedLift = c.lift.copy(alpha = (c.lift.alpha * 1.55f).coerceAtMost(if (c.isLight) .14f else .18f))
    val fill = when {
        destructive -> c.danger.copy(alpha = if (visualFocused) .18f else .13f)
        isPrimary -> c.accent
        isActiveToggle -> c.accent.copy(alpha = if (c.isLight) .13f else .16f)
        visualFocused -> focusedLift
        else -> c.lift
    }
    val pillShape = RoundedCornerShape(50)

    Box(
        modifier
            .heightIn(min = if (compact) 34.dp else 38.dp)
            .onFocusChanged { focused = it.isFocused }
            .auraFocus(
                pillShape,
                scale = 1f,
                ring = if (destructive) c.danger else c.focus,
            )
            .alpha(if (enabled) 1f else .42f)
            .clip(pillShape)
            .then(
                if (isActiveToggle) Modifier.border(1.dp, c.accent.copy(alpha = .36f), pillShape)
                else Modifier
            )
            .background(fill)
            .semantics {
                if (!enabled) {
                    role = Role.Button
                    disabled()
                }
                if (active) selected = true
            }
            .then(
                if (enabled) {
                    Modifier.tvClickable(onClick = onClick, role = Role.Button)
                } else {
                    Modifier
                },
            )
            .padding(
                horizontal = if (compact) 12.dp else 16.dp,
                vertical = if (compact) 6.dp else 8.dp,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null && !compact) {
                Glyph(icon, Modifier.size(15.dp), iconTint)
            }
            Text(
                label,
                color = ink,
                fontSize = if (compact) 13.sp else 14.sp,
                fontWeight = if (isPrimary || isActiveToggle) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

/**
 * Single-pass adaptive toolbar layout that keeps category tabs and contextual actions on one row
 * whenever they fit with at least [minGap] breathing room, and automatically drops the actions
 * onto a right-aligned second row if narrow viewports or large font scales would otherwise squeeze
 * or clip any button. Each slot is composed once so [FocusRequester] attachments never duplicate.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun AdaptiveLibraryToolbar(
    tabs: @Composable RowScope.() -> Unit,
    actions: @Composable FlowRowScope.() -> Unit,
    onTabsFocusCleared: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val viewport = currentPrismViewport()
    val tabsScrollState = rememberScrollState()
    val revealSpec = rememberEdgeBringIntoViewSpec(12.dp)
    Column(modifier.fillMaxWidth()) {
        Layout(
            modifier = Modifier.fillMaxWidth(),
            content = {
                CompositionLocalProvider(
                    LocalBringIntoViewSpec provides revealSpec,
                    LocalFocusRevealInScroll provides true,
                ) {
                    Row(
                        Modifier.onFocusChanged { if (!it.hasFocus) onTabsFocusCleared() }
                            .horizontalScroll(tabsScrollState),
                        verticalAlignment = Alignment.CenterVertically,
                        content = tabs,
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    content = actions,
                )
            },
        ) { measurables, constraints ->
            val padX = 4.dp.roundToPx()
            val padY = 4.dp.roundToPx()
            val minGap = 20.dp.roundToPx()
            val stackedGap = 10.dp.roundToPx()
            val innerMaxWidth = (constraints.maxWidth - padX * 2).coerceAtLeast(0)

            val actionsPlaceable = measurables[1].measure(
                Constraints(minWidth = 0, maxWidth = innerMaxWidth, minHeight = 0, maxHeight = Constraints.Infinity)
            )
            val hasActions = actionsPlaceable.width > 0 && actionsPlaceable.height > 0
            val tabsNaturalWidth = measurables[0].maxIntrinsicWidth(Constraints.Infinity)
            val remainingForTabs = innerMaxWidth - (if (hasActions) minGap + actionsPlaceable.width else 0)
            val singleRow = !hasActions || (remainingForTabs > 0 && tabsNaturalWidth <= remainingForTabs)

            if (singleRow) {
                val tabsMaxWidth = if (hasActions) remainingForTabs else innerMaxWidth
                val tabsPlaceable = measurables[0].measure(
                    Constraints(minWidth = 0, maxWidth = tabsMaxWidth, minHeight = 0, maxHeight = Constraints.Infinity)
                )
                val contentHeight = maxOf(tabsPlaceable.height, actionsPlaceable.height)
                val totalHeight = contentHeight + padY * 2
                layout(constraints.maxWidth, totalHeight) {
                    tabsPlaceable.placeRelative(padX, padY + (contentHeight - tabsPlaceable.height) / 2)
                    if (hasActions) {
                        actionsPlaceable.placeRelative(
                            constraints.maxWidth - padX - actionsPlaceable.width,
                            padY + (contentHeight - actionsPlaceable.height) / 2,
                        )
                    }
                }
            } else {
                val tabsPlaceable = measurables[0].measure(
                    Constraints(minWidth = 0, maxWidth = innerMaxWidth, minHeight = 0, maxHeight = Constraints.Infinity)
                )
                val totalHeight = tabsPlaceable.height + stackedGap + actionsPlaceable.height + padY * 2
                layout(constraints.maxWidth, totalHeight) {
                    tabsPlaceable.placeRelative(padX, padY)
                    actionsPlaceable.placeRelative(
                        constraints.maxWidth - padX - actionsPlaceable.width,
                        padY + tabsPlaceable.height + stackedGap,
                    )
                }
            }
        }
        Spacer(Modifier.height(if (viewport.isShortHeight) 6.dp else 10.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
    }
}

private fun Plugin.hasDistinctPlatformIcon(): Boolean =
    platform != MusicPlatform.OTHER &&
        platform != MusicPlatform.AGGREGATE &&
        platform != MusicPlatform.LOCAL &&
        platform != MusicPlatform.CUSTOM

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ColumnScope.LibraryCloudLoginPrompt(
    needsLoginPlugins: List<Plugin>,
    actionModifier: Modifier,
    onFocused: (FocusRequester) -> Unit,
    emptyRequester: FocusRequester,
    onOpenLogin: () -> Unit,
    accountInfos: Map<String, PluginAccountInfo> = emptyMap(),
    leftFocus: FocusAnchor? = null,
    categoryTrigger: (@Composable (Modifier) -> Unit)? = null,
    navFocus: FocusRequester? = null,
) {
    val c = LocalPrismColors.current
    val hasExpired = remember(needsLoginPlugins, accountInfos) {
        needsLoginPlugins.any { accountInfos[it.id]?.status == AccountStatus.EXPIRED }
    }
    val capabilityMissing = needsLoginPlugins.isEmpty()
    val (platforms, extraPlatformCount, namesSummary) = remember(needsLoginPlugins) {
        val uniquePlatforms = LinkedHashSet<MusicPlatform>()
        val uniqueNames = LinkedHashMap<String, String>()
        for (plugin in needsLoginPlugins) {
            if (plugin.hasDistinctPlatformIcon()) {
                uniquePlatforms.add(plugin.platform)
                uniqueNames.getOrPut("platform:${plugin.platform.id}") { plugin.platform.label }
            } else {
                val label = plugin.displayName.trim()
                if (label.isNotEmpty()) {
                    uniqueNames.getOrPut("custom:${label.lowercase(Locale.ROOT)}") { label }
                }
            }
        }
        val allPlatforms = uniquePlatforms.toList()
        val shownPlatforms = allPlatforms.take(7)
        val extraCount = (allPlatforms.size - shownPlatforms.size).coerceAtLeast(0)
        val names = uniqueNames.values.toList()
        val summary = when {
            names.isEmpty() -> "已安装的音源"
            names.size <= 3 -> names.joinToString("、")
            else -> "${names.take(3).joinToString("、")} 等 ${names.size} 个音源"
        }
        Triple(shownPlatforms, extraCount, summary)
    }

    val revealSpec = rememberEdgeBringIntoViewSpec(12.dp)
    val viewport = currentPrismViewport()
    if (categoryTrigger != null) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 42.dp)
                .padding(start = 4.dp, end = 4.dp, top = 2.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            categoryTrigger(
                Modifier.focusProperties {
                    left = FocusRequester.Cancel
                    right = FocusRequester.Cancel
                    if (navFocus != null) up = navFocus
                    down = emptyRequester
                },
            )
        }
    }
    val headingText = when {
        capabilityMissing -> "暂无账号内容"
        hasExpired -> "登录已过期"
        else -> "登录同步云端曲库"
    }
    val bodyText = when {
        capabilityMissing -> "当前音源不提供云端曲库，请在音源管理中添加或启用支持账号的音源。"
        hasExpired -> "$namesSummary 的登录凭据已失效，重新登录后即可同步账号歌单、每日推荐与私人雷达。"
        else -> "$namesSummary 支持同步账号歌单、每日推荐与私人雷达，扫码或配置凭据后即可在此浏览"
    }
    val buttonText = when {
        capabilityMissing -> "管理音源"
        hasExpired -> "重新登录"
        else -> "登录同步云端"
    }
    val buttonIcon = if (capabilityMissing) "settings" else "qr"
    CompositionLocalProvider(
        LocalBringIntoViewSpec provides revealSpec,
        LocalFocusRevealInScroll provides true,
    ) {
        Box(
            Modifier.weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.widthIn(max = 540.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(c.lift)
                    .border(1.dp, c.line, RoundedCornerShape(20.dp))
                    .padding(
                        horizontal = if (viewport.isCompactWidth) 16.dp else 32.dp,
                        vertical = 24.dp,
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CloudPlatformConstellation(
                    platforms = platforms,
                    extraCount = extraPlatformCount,
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    headingText,
                    color = c.foreground,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    bodyText,
                    color = c.muted,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(18.dp))
                PrismAction(
                    buttonText,
                    onOpenLogin,
                    actionModifier
                        .focusProperties {
                            if (leftFocus?.attached == true) left = leftFocus.requester
                        }
                        .keepFocusVisible()
                        .onFocusChanged { if (it.isFocused) onFocused(emptyRequester) },
                    primary = true,
                    icon = buttonIcon,
                    compact = viewport.isCompactWidth,
                )
            }
        }
    }
}

/**
 * Deduplicated platform icon showcase with a zero-recomposition Aura spotlight wave.
 * Animation reads occur strictly inside [graphicsLayer] and [drawBehind], respecting
 * [LocalAuraMotion] and [AuraVisualTier.Lite].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CloudPlatformConstellation(
    platforms: List<MusicPlatform>,
    extraCount: Int,
) {
    val c = LocalPrismColors.current
    val viewport = currentPrismViewport()
    val motion = LocalAuraMotion.current && LocalAuraVisualTier.current != AuraVisualTier.Lite
    val phaseState: State<Float> = if (motion) {
        val transition = rememberInfiniteTransition(label = "cloud constellation")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 4800, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "constellation phase",
        )
    } else {
        remember { mutableFloatStateOf(0.5f) }
    }

    if (platforms.isEmpty()) {
        Box(
            Modifier.size(44.dp)
                .graphicsLayer {
                    if (motion) {
                        val breath = 0.5f + 0.5f * sin(phaseState.value * 2.0 * PI).toFloat()
                        val s = 1f + 0.06f * breath
                        scaleX = s
                        scaleY = s
                        translationY = -2.dp.toPx() * breath
                    }
                }
                .drawBehind {
                    val breath = if (motion) 0.5f + 0.5f * sin(phaseState.value * 2.0 * PI).toFloat() else 0.5f
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(c.accent.copy(alpha = 0.24f * breath), Color.Transparent),
                            center = center,
                            radius = size.minDimension * 0.85f,
                        ),
                        radius = size.minDimension * 0.85f,
                    )
                }
                .background(c.accent.copy(alpha = .12f), RoundedCornerShape(13.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Glyph("qr", Modifier.size(21.dp), c.accent)
        }
        return
    }

    val total = platforms.size
    fun spotlightEnergy(index: Int, phase: Float): Float {
        if (!motion) {
            return if (index == total / 2) 0.65f else 0f
        }
        if (total == 1) {
            return 0.4f + 0.6f * (0.5f + 0.5f * sin(phase * 2.0 * PI).toFloat())
        }
        val waveCenter = phase * total
        val rawDist = abs(waveCenter - index)
        val circularDist = min(rawDist, total - rawDist)
        return exp(-(circularDist * circularDist) / 0.42f)
    }

    FlowRow(
        Modifier.padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(
            if (viewport.isCompactWidth) 8.dp else 10.dp,
            Alignment.CenterHorizontally,
        ),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        platforms.forEachIndexed { index, platform ->
            Box(
                Modifier.size(42.dp)
                    .graphicsLayer {
                        val phase = phaseState.value
                        val energy = spotlightEnergy(index, phase)
                        val ambient = if (motion && total > 1) {
                            sin(phase * 2.0 * PI + index * 0.9).toFloat() * 1.1.dp.toPx()
                        } else 0f
                        val scale = 1f + 0.13f * energy
                        scaleX = scale
                        scaleY = scale
                        translationY = -4.dp.toPx() * energy + ambient
                    }
                    .drawBehind {
                        val energy = spotlightEnergy(index, phaseState.value)
                        val corner = CornerRadius(13.dp.toPx())
                        if (energy > 0.04f) {
                            val glowRadius = size.minDimension * 0.92f
                            drawCircle(
                                brush = Brush.radialGradient(
                                    colors = listOf(
                                        c.accent.copy(alpha = 0.28f * energy),
                                        Color.Transparent,
                                    ),
                                    center = center,
                                    radius = glowRadius,
                                ),
                                radius = glowRadius,
                            )
                        }
                        drawRoundRect(
                            color = c.foreground.copy(alpha = 0.045f + 0.075f * energy),
                            cornerRadius = corner,
                        )
                        val rimColor = lerp(
                            c.line,
                            c.accent.copy(alpha = 0.34f),
                            energy,
                        )
                        val strokePx = 1.dp.toPx()
                        drawRoundRect(
                            color = rimColor,
                            topLeft = Offset(strokePx / 2f, strokePx / 2f),
                            size = Size(size.width - strokePx, size.height - strokePx),
                            cornerRadius = corner,
                            style = Stroke(strokePx),
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                PlatformIcon(platform, Modifier.size(28.dp))
            }
        }
        if (extraCount > 0) {
            Box(
                Modifier.height(42.dp)
                    .padding(horizontal = 2.dp)
                    .background(c.lift, RoundedCornerShape(13.dp))
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "+$extraCount",
                    color = c.muted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LibraryPlaylistDetailHeader(
    selectedPlaylist: MusicPlaylist,
    listName: String,
    songsCount: Int,
    libraryManage: Boolean,
    librarySelectedCount: Int,
    manageTargetsCount: Int,
    batchVerb: String,
    batchUnit: String,
    allChosen: Boolean,
    canFind: Boolean,
    filterActive: Boolean,
    findLabel: String,
    isTv: Boolean,
    headerEdges: Modifier,
    backFocus: FocusAnchor,
    headerFocus: FocusAnchor,
    batchConfirmFocus: FocusAnchor,
    filterButtonFocus: FocusAnchor,
    filterInputFocus: FocusAnchor,
    onToggleSelectAll: () -> Unit,
    onConfirmSelection: () -> Unit,
    onExitManage: () -> Unit,
    onPlayAll: () -> Unit,
    onToggleFind: () -> Unit,
    onEnterManage: () -> Unit,
    onClosePlaylist: () -> Unit,
    selectAllFocus: FocusAnchor? = null,
) {
    val c = LocalPrismColors.current
    val viewport = currentPrismViewport()
    val stackHeader = viewport.isCompactBody || viewport.isLargeFont
    val coverShape = RoundedCornerShape(10.dp)
    val coverRim = if (c.isLight) Color.Black.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.09f)
    Spacer(Modifier.height(12.dp))
    val infoContent = @Composable { rowMod: Modifier ->
        Row(rowMod, verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).clip(coverShape)) {
                MusicCollageArtwork(
                    title = selectedPlaylist.name,
                    explicitArtwork = "",
                    songs = selectedPlaylist.songs,
                    modifier = Modifier.fillMaxSize(),
                    sampleSize = 160,
                    tileSampleSize = 96,
                )
                Box(Modifier.fillMaxSize().border(0.75.dp, coverRim, coverShape))
            }
            Spacer(Modifier.width(12.dp))
            if (libraryManage) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "管理",
                        color = c.accent,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    Text(
                        if (librarySelectedCount == 0) "已选 0 / $manageTargetsCount $batchUnit"
                        else "已选 $librarySelectedCount / $manageTargetsCount $batchUnit",
                        color = c.muted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                Column(
                    Modifier.weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        listName,
                        color = c.foreground,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "$songsCount 首",
                        color = c.muted,
                        fontSize = 12.5.sp,
                        maxLines = 1,
                    )
                }
            }
        }
    }
    val actionsContent = @Composable {
        if (libraryManage) {
            LibraryToolbarAction(
                if (allChosen) "取消全选" else "全选",
                onToggleSelectAll,
                Modifier.then(if (selectAllFocus != null) Modifier.focusAnchor(selectAllFocus) else Modifier)
                    .then(headerEdges),
            )
            LibraryToolbarAction(
                if (librarySelectedCount > 0) "$batchVerb $librarySelectedCount $batchUnit" else batchVerb,
                onConfirmSelection,
                modifier = Modifier.focusAnchor(batchConfirmFocus).then(headerEdges),
                style = if (librarySelectedCount > 0) LibraryActionStyle.Primary else LibraryActionStyle.Standard,
                enabled = librarySelectedCount > 0,
                destructive = true,
            )
            LibraryToolbarAction(
                "退出管理",
                onExitManage,
                Modifier.focusAnchor(headerFocus).then(headerEdges),
                style = LibraryActionStyle.Quiet,
            )
        } else {
            val detailCanAct = manageTargetsCount > 0
            LibraryToolbarAction(
                "播放全部",
                onPlayAll,
                headerEdges.then(
                    if (detailCanAct) {
                        Modifier.focusAnchor(headerFocus).focusProperties {
                            left = if (!isTv && backFocus.attached) backFocus.requester else FocusRequester.Cancel
                        }
                    } else Modifier
                ),
                style = LibraryActionStyle.Standard,
                enabled = detailCanAct,
                icon = "playOutline",
            )
            if (canFind) {
                LibraryToolbarAction(
                    if (filterActive) "收起查找" else findLabel,
                    onToggleFind,
                    Modifier.focusAnchor(filterButtonFocus)
                        .focusProperties { if (filterInputFocus.attached) down = filterInputFocus.requester }
                        .then(headerEdges),
                    active = filterActive,
                    icon = if (filterActive) "close" else "search",
                )
            }
            LibraryToolbarAction(
                "管理",
                onEnterManage,
                headerEdges,
                style = LibraryActionStyle.Standard,
                enabled = detailCanAct,
                icon = "checklist",
            )
            if (!detailCanAct) {
                LibraryToolbarAction(
                    "返回歌单",
                    onClosePlaylist,
                    Modifier.focusAnchor(headerFocus).then(headerEdges),
                )
            }
        }
    }
    Column(Modifier.fillMaxWidth()) {
        if (stackHeader) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                infoContent(Modifier.fillMaxWidth())
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    actionsContent()
                }
            }
        } else {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                infoContent(Modifier.weight(1f))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    actionsContent()
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
    }
}

internal data class LibraryCategoryItem(
    val id: String,
    val label: String,
    val icon: String,
    val isCloud: Boolean = false,
    val showNoticeDot: Boolean = false,
)

/**
 * Room-06.3 `.libRail` left vertical category rail (`122.dp` rail + `1.dp` vertical hairline divider).
 * Keeps category order (`歌曲 / 专辑 / 歌手 / 歌单 / 最近` + `14.dp` divider + `云端`), warm gold
 * selected state with soft wash, single-window focus cursor dimming, and zero double-scroll bounce.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LibrarySideRail(
    items: List<LibraryCategoryItem>,
    selectedId: String,
    itemModifier: (LibraryCategoryItem, Int) -> Modifier,
    onSelect: (LibraryCategoryItem) -> Unit,
    onLongPress: (LibraryCategoryItem) -> (() -> Unit)?,
    onRailFocusChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val viewport = currentPrismViewport()
    val railScroll = rememberScrollState()
    val revealSpec = rememberEdgeBringIntoViewSpec(12.dp)
    val railWidth = if (viewport.isExpandedWidth) 122.dp else 112.dp
    val railPadEnd = if (viewport.isExpandedWidth) 16.dp else 12.dp

    Row(modifier.fillMaxHeight()) {
        CompositionLocalProvider(
            LocalBringIntoViewSpec provides revealSpec,
            LocalFocusRevealInScroll provides true,
        ) {
            Column(
                Modifier
                    .width(railWidth + railPadEnd)
                    .fillMaxHeight()
                    .onFocusChanged { onRailFocusChanged(it.hasFocus) }
                    .viewportScrollFade(railScroll, topFade = 12.dp, bottomFade = 16.dp)
                    .verticalScroll(railScroll)
                    .padding(
                        top = 4.dp,
                        end = railPadEnd,
                        bottom = maxOf(16.dp, LocalMiniPlayerClearance.current),
                    ),
                verticalArrangement = Arrangement.spacedBy(if (viewport.isUltraShortHeight) 4.dp else 6.dp),
            ) {
                items.forEachIndexed { index, item ->
                    if (item.isCloud && index > 0) {
                        Spacer(Modifier.height(6.dp))
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp)
                                .height(1.dp)
                                .background(c.line),
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                    LibraryRailItem(
                        item = item,
                        selected = item.id == selectedId,
                        onClick = { onSelect(item) },
                        onLongPress = onLongPress(item),
                        modifier = itemModifier(item, index),
                    )
                }
            }
        }
        Box(
            Modifier
                .fillMaxHeight()
                .padding(vertical = 4.dp)
                .width(1.dp)
                .background(c.line),
        )
    }
}

@Composable
private fun LibraryRailItem(
    item: LibraryCategoryItem,
    selected: Boolean,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val viewport = currentPrismViewport()
    val shape = RoundedCornerShape(8.dp)
    var focused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(focused)
    val ink = when {
        selected -> c.accent
        visualFocused -> c.foreground
        else -> c.muted
    }
    val bg = when {
        selected -> c.accent.copy(alpha = if (c.isLight) 0.11f else 0.12f)
        visualFocused -> c.lift
        else -> Color.Transparent
    }

    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = if (viewport.isUltraShortHeight) 36.dp else 42.dp)
            .keepFocusVisible()
            .onFocusChanged { focused = it.isFocused }
            .auraFocus(shape, scale = 1f, ring = c.focus)
            .clip(shape)
            .background(bg)
            .semantics {
                this.selected = selected
                contentDescription = item.label
            }
            .tvClickable(onClick = onClick, onLongPress = onLongPress, role = Role.Tab)
            .padding(horizontal = 10.dp, vertical = if (viewport.isUltraShortHeight) 6.dp else 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Glyph(item.icon, Modifier.size(17.dp), ink)
        Text(
            text = item.label,
            color = ink,
            fontSize = 15.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (item.showNoticeDot) {
            Box(
                Modifier
                    .size(5.dp)
                    .background(c.accent.copy(alpha = if (selected) 0.92f else 0.68f), CircleShape),
            )
        }
    }
}

/**
 * Room-06.3 `.catTrigger` compact category dropdown trigger used on narrow/portrait viewports
 * when the left vertical rail collapses.
 */
@Composable
internal fun LibraryCategoryTrigger(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onBoundsChanged: (Rect) -> Unit = {},
) {
    val c = LocalPrismColors.current
    val isTv = LocalDeviceProfile.current.isTv
    val compact = currentPrismViewport().isCompactWidth
    var focused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(focused)
    val shape = RoundedCornerShape(if (isTv) 10.dp else 14.dp)
    val bg = when {
        !isTv -> c.lift
        visualFocused -> c.lift
        else -> Color.Transparent
    }
    Row(
        modifier
            .heightIn(min = if (isTv) 40.dp else 44.dp)
            .onGloballyPositioned { onBoundsChanged(it.boundsInWindow()) }
            .onFocusChanged { focused = it.isFocused }
            .auraFocus(shape, scale = 1f, ring = c.focus)
            .clip(shape)
            .background(bg)
            .semantics { contentDescription = "切换曲库分类 · $label" }
            .tvClickable(onClick = onClick, role = Role.Button)
            .padding(
                horizontal = if (compact) 10.dp else 12.dp,
                vertical = if (isTv) 6.dp else 8.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(
            text = label,
            color = if (visualFocused) c.focus else c.foreground,
            fontSize = if (compact) 15.sp else 16.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
        Glyph("chev", Modifier.size(14.dp), c.accent)
    }
}

/**
 * Room-06.3 `.libHead` single-line right-pane header for non-cloud library categories:
 * displays the category heading on wide/TV (or compact category dropdown trigger on narrow)
 * alongside lightweight contextual actions on the trailing edge.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LibrarySectionHeader(
    title: String,
    leadingTrigger: (@Composable () -> Unit)? = null,
    actions: @Composable FlowRowScope.() -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val viewport = currentPrismViewport()
    val isTv = LocalDeviceProfile.current.isTv
    val compact = viewport.isCompactWidth
    val stack = viewport.isUltraTightBody || (viewport.isCompactBody && viewport.isLargeFont)

    if (stack) {
        Column(
            modifier.fillMaxWidth().padding(start = 6.dp, end = 4.dp, top = 2.dp, bottom = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (leadingTrigger != null) {
                leadingTrigger()
            } else if (title.isNotBlank()) {
                Text(
                    text = title,
                    color = c.foreground,
                    fontSize = if (compact) 19.sp else 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                content = actions,
            )
        }
    } else {
        Row(
            modifier
                .fillMaxWidth()
                .heightIn(min = if (compact) 42.dp else 46.dp)
                .padding(start = 6.dp, end = 4.dp, top = 2.dp, bottom = if (viewport.isShortHeight) 4.dp else 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (leadingTrigger != null) {
                    leadingTrigger()
                } else if (title.isNotBlank()) {
                    Text(
                        text = title,
                        color = c.foreground,
                        fontSize = if (isTv) 23.sp else if (compact) 19.sp else 21.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                content = actions,
            )
        }
    }
}

@Composable
internal fun LibraryCategoryPickerPopup(
    categories: List<LibraryCategoryItem>,
    selectedId: String,
    anchor: Rect,
    onDismiss: () -> Unit,
    onSelect: (LibraryCategoryItem) -> Unit,
) {
    val c = LocalPrismColors.current
    ChoicePopup(
        options = categories,
        selectedIndex = categories.indexOfFirst { it.id == selectedId }.coerceAtLeast(0),
        label = { it.label },
        onDismiss = onDismiss,
        onSelect = onSelect,
        icon = { item ->
            Glyph(
                item.icon,
                Modifier.size(18.dp),
                if (item.id == selectedId) c.accent else c.muted,
            )
        },
        anchor = anchor,
    )
}
