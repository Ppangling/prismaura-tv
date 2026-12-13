package tv.prism.ui.library

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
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
import tv.prism.sources.MusicPlatform
import tv.prism.sources.Plugin
import tv.prism.ui.currentPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.*

/* Selected is a quiet fill, not gold: on this page gold means focus or the primary action. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PrismLibraryTab(
    label: String,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showNoticeDot: Boolean = false,
    onLongPress: (() -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    val compactTab = currentPrismViewport().isTightBody
    val shape = RoundedCornerShape(50)
    val tabBringIntoView = remember { BringIntoViewRequester() }
    LaunchedEffect(selected) {
        if (selected) {
            withFrameNanos { }
            runCatching { tabBringIntoView.bringIntoView() }
        }
    }
    Row(
        modifier
            .height(if (compactTab) 36.dp else 40.dp)
            .bringIntoViewRequester(tabBringIntoView)
            .auraFocus(shape, 1f)
            .clip(shape)
            .background(if (selected) c.foreground.copy(alpha = .10f) else Color.Transparent)
            .semantics { this.selected = selected }
            .tvClickable(onClick, onLongPress, role = Role.Button)
            .padding(horizontal = if (compactTab) 10.dp else 15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compactTab) 4.dp else 6.dp),
    ) {
        Text(
            label,
            color = if (selected) c.foreground else c.muted,
            fontSize = if (compactTab) 13.5.sp else 15.sp,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
        )
        if (count > 0) {
            Text(
                "$count",
                color = if (selected) c.accent else c.muted.copy(alpha = .7f),
                fontSize = 11.sp,
                maxLines = 1,
            )
        } else if (showNoticeDot) {
            Box(
                Modifier.size(5.dp).background(
                    c.accent.copy(alpha = if (selected) .92f else .68f),
                    CircleShape,
                )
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
 * Compact secondary toolbar capsule sized proportionally to [PrismLibraryTab] so multiple actions
 * fit comfortably alongside category tabs without overpowering or clipping on 960dp TV viewports.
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
    var focused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(focused)
    val isPrimary = style == LibraryActionStyle.Primary && !destructive
    val isAccentSoft = (style == LibraryActionStyle.AccentSoft || active) && !isPrimary && !destructive
    val isQuiet = style == LibraryActionStyle.Quiet && !isPrimary && !isAccentSoft && !destructive

    val ink = when {
        destructive -> c.danger
        isPrimary -> c.onAccent
        active -> c.accent
        isQuiet && !visualFocused -> c.muted
        else -> c.foreground
    }
    val iconTint = when {
        destructive -> c.danger
        isPrimary -> c.onAccent
        isQuiet && !visualFocused -> c.muted
        else -> c.accent
    }
    val borderMod = when {
        isPrimary -> Modifier
        destructive -> Modifier.border(1.dp, c.danger.copy(alpha = .35f), RoundedCornerShape(50))
        isAccentSoft -> Modifier.border(1.dp, c.accent.copy(alpha = .38f), RoundedCornerShape(50))
        isQuiet -> Modifier.border(1.dp, c.foreground.copy(alpha = .12f), RoundedCornerShape(50))
        else -> Modifier.border(1.dp, c.line, RoundedCornerShape(50))
    }
    val fill = when {
        destructive -> c.danger.copy(alpha = .12f)
        isPrimary -> c.accent
        isAccentSoft -> c.accent.copy(alpha = .11f)
        isQuiet -> c.foreground.copy(alpha = .028f)
        else -> c.foreground.copy(alpha = .052f)
    }

    Box(
        modifier
            .heightIn(min = 38.dp)
            .onFocusChanged { focused = it.isFocused }
            .auraFocus(
                RoundedCornerShape(50),
                scale = 1f,
                ring = if (destructive) c.danger else if (isPrimary) c.foreground else null,
            )
            .alpha(if (enabled) 1f else .42f)
            .clip(RoundedCornerShape(50))
            .then(borderMod)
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
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Glyph(icon, Modifier.size(16.dp), iconTint)
            }
            Text(
                label,
                color = ink,
                fontSize = 14.sp,
                fontWeight = if (isPrimary || isAccentSoft) FontWeight.Medium else FontWeight.Normal,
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
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AdaptiveLibraryToolbar(
    tabs: @Composable RowScope.() -> Unit,
    actions: @Composable FlowRowScope.() -> Unit,
    onTabsFocusCleared: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tabsScrollState = rememberScrollState()
    Layout(
        modifier = modifier.fillMaxWidth(),
        content = {
            Row(
                Modifier.onFocusChanged { if (!it.hasFocus) onTabsFocusCleared() }
                    .horizontalScroll(tabsScrollState),
                verticalAlignment = Alignment.CenterVertically,
                content = tabs,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                content = actions,
            )
        },
    ) { measurables, constraints ->
        val padX = 6.dp.roundToPx()
        val padY = 4.dp.roundToPx()
        val minGap = 20.dp.roundToPx()
        val stackedGap = 8.dp.roundToPx()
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
) {
    val c = LocalPrismColors.current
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
                    .prismOpticalSurface(RoundedCornerShape(20.dp), c)
                    .padding(
                        horizontal = if (viewport.isCompactWidth) 16.dp else 32.dp,
                        vertical = 22.dp,
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CloudPlatformConstellation(
                    platforms = platforms,
                    extraCount = extraPlatformCount,
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    "登录同步云端曲库",
                    color = c.foreground,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "$namesSummary 支持同步账号歌单、每日推荐与私人雷达，扫码或配置凭据后即可在此浏览",
                    color = c.muted,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(18.dp))
                PrismAction(
                    "登录同步云端",
                    onOpenLogin,
                    actionModifier
                        .keepFocusVisible()
                        .onFocusChanged { if (it.isFocused) onFocused(emptyRequester) },
                    primary = true,
                    icon = "qr",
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
                .background(c.accent.copy(alpha = .12f), RoundedCornerShape(13.dp))
                .border(1.dp, c.accent.copy(alpha = .32f), RoundedCornerShape(13.dp)),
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
                            c.line.copy(alpha = 0.65f),
                            c.accent.copy(alpha = 0.38f),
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
                    .background(c.foreground.copy(alpha = .05f), RoundedCornerShape(13.dp))
                    .border(1.dp, c.line.copy(alpha = .7f), RoundedCornerShape(13.dp))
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
) {
    val c = LocalPrismColors.current
    val viewport = currentPrismViewport()
    val inTouchMode = rememberInTouchMode()
    val stackHeader = viewport.isCompactBody || viewport.isLargeFont
    val playlistArtworks = remember(selectedPlaylist.songs) {
        resolveCollectionArtworks("", selectedPlaylist.songs)
    }
    Spacer(Modifier.height(16.dp))
    val infoContent = @Composable { rowMod: Modifier, allowTrailingHint: Boolean ->
        Row(rowMod, verticalAlignment = Alignment.CenterVertically) {
            if (playlistArtworks.isNotEmpty()) {
                MusicCollageArtwork(
                    title = selectedPlaylist.name,
                    artworkUrls = playlistArtworks,
                    modifier = Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)),
                    sampleSize = 128,
                    tileSampleSize = 96,
                )
                Spacer(Modifier.width(10.dp))
            } else {
                PlatformIcon(MusicPlatform.identify(selectedPlaylist.platform), Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
            }
            if (libraryManage) {
                Text(
                    "管理",
                    color = c.accent,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (librarySelectedCount == 0) "选中条目后再处理"
                    else "已选 $librarySelectedCount / $manageTargetsCount $batchUnit",
                    color = c.muted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                PrismPrimaryFirstRow(
                    modifier = Modifier.weight(1f),
                    fillMaxWidth = false,
                    gap = 14.dp,
                    minPrimaryWidth = 140.dp,
                    minSecondaryWidth = 72.dp,
                    foldThreshold = 230.dp,
                    primary = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                listName,
                                color = c.foreground,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "$songsCount 首",
                                color = c.muted,
                                fontSize = 11.sp,
                                maxLines = 1,
                            )
                        }
                    },
                    secondary = if (allowTrailingHint && manageTargetsCount > 0) {
                        {
                            Text(
                                if (inTouchMode) "点 ⋯ 或长按打开菜单" else "长按确定键打开菜单",
                                color = c.muted,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else null,
                )
            }
        }
    }
    val actionsContent = @Composable {
        if (libraryManage) {
            LibraryToolbarAction(
                if (allChosen) "取消全选" else "全选",
                onToggleSelectAll,
                headerEdges,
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
                style = LibraryActionStyle.Primary,
                enabled = detailCanAct,
                icon = "play",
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
                style = LibraryActionStyle.Quiet,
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
    if (stackHeader) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            infoContent(Modifier.fillMaxWidth(), false)
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                actionsContent()
            }
        }
    } else {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            infoContent(Modifier.weight(1f), true)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                actionsContent()
            }
        }
    }
}
