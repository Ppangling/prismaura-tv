package tv.prism.ui.playback

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.library.Song
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.PrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.CoverArt
import tv.prism.ui.widgets.FavoriteHeartBadge
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PlatformIcon
import tv.prism.ui.widgets.PrismColors
import tv.prism.ui.widgets.focusedMarquee
import tv.prism.ui.widgets.isMonoPalette
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.pointerTapWithPress
import tv.prism.ui.widgets.prismSafeDrawingPadding
import tv.prism.ui.widgets.rememberVisualFocusActive
import tv.prism.ui.widgets.rememberVisualHoverActive
import tv.prism.ui.widgets.tvClickable

@Immutable
internal data class PlaybackDrawerPalette(
    val scrim: Color,
    val panelBg: Color,
    val panelBorder: Color,
    val rowBg: Color,
    val rowHoverBg: Color,
    val rowFocusBg: Color,
    val rowActiveBg: Color,
    val rowActiveBorder: Color,
    val rowFocusBorder: Color,
    val rowAnchoredBg: Color,
    val rowAnchoredBorder: Color,
    val sectionCaption: Color,
)

@Composable
internal fun rememberPlaybackDrawerPalette(c: PrismColors = LocalPrismColors.current): PlaybackDrawerPalette =
    remember(c) {
        val panelBg = when {
            c.isLight -> lerp(c.panel, Color.White, .76f).copy(alpha = 1f)
            c.isMonoPalette() -> lerp(c.panel, Color.White, .03f)
            else -> lerp(c.panel, Color.White, .035f)
        }
        PlaybackDrawerPalette(
            scrim = if (c.isLight) Color(0x6114100E) else Color(0x66070711),
            panelBg = panelBg,
            panelBorder = c.foreground.copy(alpha = if (c.isLight) .10f else .08f),
            rowBg = if (c.isLight) c.foreground.copy(alpha = .048f) else Color.White.copy(alpha = .055f),
            rowHoverBg = if (c.isLight) c.foreground.copy(alpha = .082f) else Color.White.copy(alpha = .095f),
            rowFocusBg = c.focus.copy(alpha = if (c.isLight) .09f else .11f),
            rowActiveBg = c.accent.copy(alpha = if (c.isLight) .09f else .085f),
            rowActiveBorder = c.accent.copy(alpha = if (c.isLight) .26f else .24f),
            rowFocusBorder = c.focus,
            rowAnchoredBg = c.focus.copy(alpha = .04f),
            rowAnchoredBorder = c.focus.copy(alpha = .24f),
            sectionCaption = c.accent.copy(alpha = if (c.isLight) .88f else .84f),
        )
    }

@Immutable
internal data class PlaybackDrawerMetrics(
    val isPortraitPhone: Boolean,
    val compact: Boolean,
    val ultraCompact: Boolean,
    val short: Boolean,
    val outerPadX: Dp,
    val outerPadY: Dp,
    val drawerWidth: Dp,
    val maxDrawerHeight: Dp,
    val alignment: Alignment,
    val safeInsetSides: WindowInsetsSides,
    val innerPadX: Dp,
    val innerPadY: Dp,
    val cornerRadius: Dp,
    val rowSpacing: Dp,
    val headerGap: Dp,
)

@Composable
internal fun rememberPlaybackDrawerMetrics(
    maxWidth: Dp,
    maxHeight: Dp,
    viewport: PrismViewport,
    preferredTvWidth: Dp = 368.dp,
): PlaybackDrawerMetrics = remember(maxWidth, maxHeight, viewport, preferredTvWidth) {
    val isPortraitPhone = viewport.isCompactWidth && viewport.isPortrait
    val compact = maxWidth < 420.dp || viewport.isCompactWidth
    val ultraCompact = maxWidth < 340.dp || viewport.isUltraNarrowWidth
    val short = maxHeight < 380.dp || viewport.isShortHeight
    val outerPadX = when {
        ultraCompact -> 8.dp
        compact -> 12.dp
        else -> 20.dp
    }
    val outerPadY = when {
        short -> 10.dp
        compact -> 14.dp
        else -> 20.dp
    }
    val availWidth = (maxWidth - outerPadX * 2).coerceAtLeast(0.dp)
    val drawerWidth = if (isPortraitPhone) availWidth else minOf(preferredTvWidth, availWidth)
    val rawMaxHeight = (maxHeight - outerPadY * 2).coerceAtLeast(minOf(180.dp, maxHeight))
    val maxDrawerHeight = if (isPortraitPhone) {
        (rawMaxHeight * .84f).coerceAtLeast(minOf(200.dp, rawMaxHeight))
    } else {
        rawMaxHeight
    }
    PlaybackDrawerMetrics(
        isPortraitPhone = isPortraitPhone,
        compact = compact,
        ultraCompact = ultraCompact,
        short = short,
        outerPadX = outerPadX,
        outerPadY = outerPadY,
        drawerWidth = drawerWidth,
        maxDrawerHeight = maxDrawerHeight,
        alignment = if (isPortraitPhone) Alignment.BottomCenter else Alignment.CenterEnd,
        safeInsetSides = if (isPortraitPhone) {
            WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom
        } else {
            WindowInsetsSides.Vertical + WindowInsetsSides.End
        },
        innerPadX = when {
            ultraCompact -> 12.dp
            compact -> 16.dp
            else -> 20.dp
        },
        innerPadY = when {
            short -> 14.dp
            compact -> 16.dp
            else -> 20.dp
        },
        cornerRadius = 16.dp,
        rowSpacing = if (short) 6.dp else 8.dp,
        headerGap = if (short) 10.dp else 14.dp,
    )
}

@Composable
internal fun Modifier.playbackDrawerContainer(
    metrics: PlaybackDrawerMetrics,
    palette: PlaybackDrawerPalette,
    tier: AuraVisualTier = LocalAuraVisualTier.current,
): Modifier {
    val shape = RoundedCornerShape(metrics.cornerRadius)
    return this
        .prismSafeDrawingPadding(metrics.safeInsetSides)
        .padding(horizontal = metrics.outerPadX, vertical = metrics.outerPadY)
        .widthIn(max = metrics.drawerWidth)
        .fillMaxWidth()
        .heightIn(max = metrics.maxDrawerHeight)
        .then(
            if (tier != AuraVisualTier.Lite) {
                Modifier.shadow(
                    elevation = 18.dp,
                    shape = shape,
                    ambientColor = Color.Black.copy(alpha = .24f),
                    spotColor = Color.Black.copy(alpha = .38f),
                )
            } else {
                Modifier
            },
        )
        .clip(shape)
        .background(palette.panelBg)
        .border(1.dp, palette.panelBorder, shape)
        .pointerInput(Unit) { detectTapGestures { } }
        .padding(horizontal = metrics.innerPadX, vertical = metrics.innerPadY)
}

@Composable
internal fun Modifier.playbackDrawerRowSurface(
    focused: Boolean,
    active: Boolean = false,
    destructive: Boolean = false,
    dim: Boolean = false,
    hovered: Boolean = false,
    cornerRadius: Dp = 10.dp,
): Modifier {
    val c = LocalPrismColors.current
    val palette = rememberPlaybackDrawerPalette(c)
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val inTouchMode = rememberInTouchMode()
    val activeFocus = rememberVisualFocusActive(focused)
    val anchoredFocus = focused && !windowFocused && !inTouchMode
    val shape = RoundedCornerShape(cornerRadius)
    val fillColor = when {
        activeFocus -> if (destructive) c.danger.copy(alpha = .12f) else palette.rowFocusBg
        anchoredFocus -> if (destructive) c.danger.copy(alpha = .05f) else palette.rowAnchoredBg
        hovered && !dim -> palette.rowHoverBg
        active -> palette.rowActiveBg
        else -> palette.rowBg
    }
    val strokeColor = when {
        activeFocus -> if (destructive) c.danger else palette.rowFocusBorder
        anchoredFocus -> if (destructive) c.danger.copy(alpha = .24f) else palette.rowAnchoredBorder
        active -> palette.rowActiveBorder
        else -> Color.Transparent
    }
    val strokeWidth = when {
        activeFocus -> 1.5.dp
        anchoredFocus || active -> 1.dp
        else -> 0.dp
    }
    return this
        .clip(shape)
        .drawWithContent {
            val radius = CornerRadius(cornerRadius.toPx())
            drawRoundRect(color = fillColor, cornerRadius = radius)
            drawContent()
            if (strokeWidth > 0.dp && strokeColor.alpha > 0f) {
                val strokePx = strokeWidth.toPx()
                val half = strokePx / 2f
                drawRoundRect(
                    color = strokeColor,
                    topLeft = Offset(half, half),
                    size = Size(
                        (size.width - strokePx).coerceAtLeast(0f),
                        (size.height - strokePx).coerceAtLeast(0f),
                    ),
                    cornerRadius = CornerRadius((radius.x - half).coerceAtLeast(0f)),
                    style = Stroke(strokePx),
                )
            }
        }
}

@Composable
internal fun PlaybackDrawerCloseButton(
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    ultraCompact: Boolean = false,
    onFocusState: ((Boolean) -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    val palette = rememberPlaybackDrawerPalette(c)
    val touchFirst = LocalDeviceProfile.current.touchFirst
    val inTouchMode = rememberInTouchMode()
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    var focused by remember { mutableStateOf(false) }
    val activeFocus = rememberVisualFocusActive(focused)
    val anchoredFocus = focused && !windowFocused && !inTouchMode
    val hoverInteraction = remember { MutableInteractionSource() }
    val rawHovered by hoverInteraction.collectIsHoveredAsState()
    val hovered = rememberVisualHoverActive(rawHovered)
    val hitSize = when {
        ultraCompact -> 36.dp
        touchFirst -> 42.dp
        else -> 36.dp
    }
    Box(
        modifier
            .size(hitSize)
            .clip(CircleShape)
            .hoverable(hoverInteraction)
            .onFocusChanged {
                focused = it.isFocused
                onFocusState?.invoke(it.isFocused)
            }
            .then(
                when {
                    activeFocus -> Modifier
                        .background(palette.rowFocusBg, CircleShape)
                        .border(1.5.dp, c.focus, CircleShape)
                    anchoredFocus -> Modifier
                        .background(palette.rowAnchoredBg, CircleShape)
                        .border(1.dp, palette.rowAnchoredBorder, CircleShape)
                    hovered -> Modifier.background(palette.rowHoverBg, CircleShape)
                    else -> Modifier
                },
            )
            .semantics { contentDescription = description }
            .tvClickable(
                onClick = onClick,
                onLongPress = onClick,
                role = Role.Button,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Glyph("close", Modifier.size(18.dp), if (activeFocus) c.foreground else c.muted)
    }
}

@Composable
internal fun PlaybackDrawerSectionCaption(
    title: String,
    modifier: Modifier = Modifier,
    topPadding: Dp = 6.dp,
) {
    val palette = rememberPlaybackDrawerPalette()
    Text(
        title,
        color = palette.sectionCaption,
        fontSize = 11.5.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(start = 4.dp, top = topPadding, bottom = 2.dp),
    )
}

@Composable
internal fun PlaybackDrawerSongRow(
    song: Song,
    current: Boolean,
    trailingText: String,
    modifier: Modifier = Modifier,
    subtitle: String = "",
    number: Int? = null,
    marker: String = "",
    showPlatform: Boolean = false,
    favorite: Boolean = false,
    showMv: Boolean = false,
    compact: Boolean = false,
    ultraCompact: Boolean = false,
    trailingAccent: Boolean = false,
    trailingCheck: Boolean = false,
    onLongPress: (() -> Unit)? = null,
    onMenu: (() -> Unit)? = onLongPress,
    onFocusChanged: ((Boolean) -> Unit)? = null,
    onClick: () -> Unit,
) {
    val c = LocalPrismColors.current
    val touchFirst = LocalDeviceProfile.current.touchFirst
    var focused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(focused)
    val hoverInteraction = remember { MutableInteractionSource() }
    val rawHovered by hoverInteraction.collectIsHoveredAsState()
    val hovered = rememberVisualHoverActive(rawHovered)
    val showTrailingMore = onLongPress != null && (touchFirst || hovered)
    val coverSize = if (ultraCompact) 30.dp else 34.dp
    val metaMaxWidth = when {
        ultraCompact -> 68.dp
        compact -> 88.dp
        else -> 112.dp
    }
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = if (touchFirst) 52.dp else 50.dp)
            .keepFocusVisible()
            .hoverable(hoverInteraction)
            .onFocusChanged {
                focused = it.isFocused
                onFocusChanged?.invoke(it.isFocused)
            }
            .playbackDrawerRowSurface(
                focused = focused,
                active = current,
                hovered = hovered,
                cornerRadius = 10.dp,
            )
            .semantics { if (current) stateDescription = "正在播放" }
            .tvClickable(onClick = onClick, onLongPress = onLongPress, onMenu = onMenu, role = Role.Button)
            .padding(
                start = if (ultraCompact) 8.dp else 10.dp,
                end = if (showTrailingMore) 6.dp else if (ultraCompact) 8.dp else 12.dp,
                top = 7.dp,
                bottom = 7.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (number != null) {
            Text(
                number.toString(), fontSize = 11.sp, color = if (current) c.accent else c.muted,
                maxLines = 1, modifier = Modifier.widthIn(min = 25.dp).padding(end = 5.dp),
            )
        }
        CoverArt(
            song,
            Modifier
                .size(coverSize)
                .border(.75.dp, c.foreground.copy(alpha = .08f), RoundedCornerShape(6.dp)),
            radius = 6.dp,
            sampleSize = 128,
        )
        Spacer(Modifier.width(if (ultraCompact) 8.dp else 10.dp))
        Column(
            Modifier.weight(1f).padding(end = if (ultraCompact) 6.dp else 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    song.title,
                    color = if (current) c.accent else c.foreground,
                    fontSize = if (ultraCompact) 13.5.sp else 14.5.sp,
                    fontWeight = if (current) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).focusedMarquee(visualFocused),
                )
                if (showMv && song.hasMv && !ultraCompact) {
                    Spacer(Modifier.width(5.dp))
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(c.accent.copy(alpha = if (c.isLight) .12f else .14f))
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    ) {
                        Text(
                            "MV",
                            color = c.accent,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                }
            }
            if (subtitle.isNotBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (showPlatform) {
                        PlatformIcon(song.platform, Modifier.size(11.dp))
                    }
                    Text(
                        subtitle,
                        color = c.muted,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        FavoriteHeartBadge(
            favorite = favorite,
            itemKey = song.key,
            color = c.accent,
            size = 13.dp,
            modifier = Modifier.padding(end = 6.dp),
            contentDescription = "已收藏",
        )
        if (marker.isNotBlank() || trailingText.isNotBlank()) {
            Text(
                listOf(marker, trailingText).filter { it.isNotBlank() }.joinToString("\n"),
                color = if (trailingAccent) c.accent else c.muted,
                fontSize = 12.sp,
                fontWeight = if (trailingAccent) FontWeight.Medium else FontWeight.Normal,
                maxLines = if (marker.isEmpty()) 1 else 2,
                textAlign = androidx.compose.ui.text.style.TextAlign.End,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = metaMaxWidth),
            )
        }
        if (trailingCheck) {
            Spacer(Modifier.width(5.dp))
            Glyph("check", Modifier.size(13.dp), c.accent)
        }
        if (showTrailingMore) {
            val currentLongPress by rememberUpdatedState(onLongPress)
            Box(
                Modifier
                    .padding(start = 4.dp)
                    .size(32.dp)
                    .focusProperties { canFocus = false }
                    .clip(CircleShape)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .semantics(mergeDescendants = true) {
                        role = Role.Button
                        contentDescription = "更多操作"
                        onClick { currentLongPress(); true }
                    }
                    .pointerTapWithPress { currentLongPress() },
                contentAlignment = Alignment.Center,
            ) {
                Glyph(
                    "more",
                    Modifier.size(15.dp),
                    if (hovered) c.foreground.copy(alpha = .85f) else c.muted.copy(alpha = .68f),
                )
            }
        }
    }
}
