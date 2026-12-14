package tv.prism.ui.discovery

import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.library.Song
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.widgets.CoverArt
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.NowPlayingBars
import tv.prism.ui.widgets.PrismInteractiveSurface
import tv.prism.ui.widgets.focusedMarquee
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.pointerTapWithPress
import tv.prism.ui.widgets.prismRowVisual
import tv.prism.ui.widgets.rememberVisualFocusActive
import tv.prism.ui.widgets.rememberVisualHoverActive
import tv.prism.ui.widgets.tvClickable

/**
 * Room-04 floating detail top bar ("< 返回" + optional "正在播放").
 * Visible on non-TV / handset or when user wants quick back/now-playing access without cluttering TV chrome.
 */
@Composable
internal fun DetailFloatingTopBar(
    onBack: () -> Unit,
    showNowPlaying: Boolean,
    onOpenPlayer: () -> Unit,
    modifier: Modifier = Modifier,
    overDarkBackdrop: Boolean = false,
    showBackOnTv: Boolean = false,
    upFocus: FocusRequester? = null,
    downFocus: FocusRequester? = null,
) {
    val c = LocalPrismColors.current
    val isTv = LocalDeviceProfile.current.isTv
    val showBack = !isTv || showBackOnTv
    if (!showBack && !showNowPlaying) return

    val ink = if (overDarkBackdrop) Color.White else c.foreground
    val mutedInk = if (overDarkBackdrop) Color.White.copy(alpha = 0.82f) else c.muted
    Row(
        modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showBack) {
            PrismInteractiveSurface(
                onClick = onBack,
                modifier = Modifier.focusProperties {
                    if (upFocus != null) up = upFocus
                    if (downFocus != null) down = downFocus
                },
                shape = RoundedCornerShape(999.dp),
                focusScale = 1f,
                focusRing = c.accent,
                revealOnFocus = false,
                role = Role.Button,
                contentDescription = "返回",
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
            ) { focused ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Glyph("back", Modifier.size(15.dp), if (focused) c.accent else ink)
                    Text(
                        text = "返回",
                        color = if (focused) c.accent else ink,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
        }
        Spacer(Modifier.weight(1f))
        if (showNowPlaying) {
            PrismInteractiveSurface(
                onClick = onOpenPlayer,
                modifier = Modifier.focusProperties {
                    if (upFocus != null) up = upFocus
                    if (downFocus != null) down = downFocus
                },
                shape = RoundedCornerShape(999.dp),
                focusScale = 1f,
                focusRing = c.accent,
                revealOnFocus = false,
                role = Role.Button,
                contentDescription = "正在播放",
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            ) { focused ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    NowPlayingBars(if (focused) c.accent else mutedInk, height = 12.dp, barWidth = 2.dp)
                    Text(
                        text = "正在播放",
                        color = if (focused) c.foreground else mutedInk,
                        fontSize = 13.sp,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * Room-04 editorial solid primary pill button (`.recMain`: `c.foreground` fill, `c.background` ink).
 */
@Composable
internal fun DetailPrimaryPlayButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    compact: Boolean = false,
    icon: String = "play",
) {
    val c = LocalPrismColors.current
    PrismInteractiveSurface(
        onClick = onClick,
        modifier = modifier.heightIn(min = if (compact) 38.dp else 44.dp),
        shape = RoundedCornerShape(999.dp),
        enabled = enabled,
        focusScale = 1.02f,
        focusRing = c.accent,
        revealOnFocus = false,
        role = Role.Button,
        contentDescription = label,
        backgroundColor = c.foreground,
        contentPadding = PaddingValues(
            horizontal = if (compact) 16.dp else 22.dp,
            vertical = if (compact) 8.dp else 10.dp,
        ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
        ) {
            Glyph(icon, Modifier.size(if (compact) 15.dp else 17.dp), c.background)
            Text(
                text = label,
                color = c.background,
                fontSize = if (compact) 14.sp else 15.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

/**
 * Room-04 borderless circular icon action (`.recActions .circle`):
 * No filled background circle at rest, crisp accent focus ring on D-pad focus, golden heart when active.
 */
@Composable
internal fun DetailCircleIconAction(
    icon: String,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    enabled: Boolean = true,
    compact: Boolean = false,
) {
    val c = LocalPrismColors.current
    val buttonSize = if (compact) 38.dp else 42.dp
    val interaction = remember { MutableInteractionSource() }
    val rawHovered by interaction.collectIsHoveredAsState()
    val hovered = rememberVisualHoverActive(rawHovered)

    PrismInteractiveSurface(
        onClick = onClick,
        modifier = modifier
            .size(buttonSize)
            .hoverable(interaction),
        shape = CircleShape,
        enabled = enabled,
        selected = active,
        focusScale = 1.04f,
        focusRing = c.accent,
        revealOnFocus = false,
        role = Role.Button,
        contentDescription = description,
        backgroundColor = if (hovered) c.lift else Color.Transparent,
    ) { focused ->
        val tint = when {
            active -> c.accent
            focused -> c.foreground
            else -> c.foreground.copy(alpha = 0.84f)
        }
        Box(
            Modifier
                .size(buttonSize)
                .background(if (focused) c.lift else Color.Transparent, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Glyph(icon, Modifier.size(if (compact) 18.dp else 20.dp), tint)
        }
    }
}

/**
 * Room-04 borderless editorial track row used across Artist, Album, Sheet, and Chart detail views.
 * - Clean hairline divider (`c.line`) between items, no heavy cards or borders.
 * - Optional square cover thumbnail (enabled on Artist/Sheet/Chart; omitted on Album detail where cover is on the left sleeve).
 */
@Composable
internal fun DetailEditorialTrackRow(
    song: Song,
    index: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    current: Boolean = false,
    showCover: Boolean = true,
    showArtist: Boolean = false,
    showDuration: Boolean = true,
    showDivider: Boolean = true,
    favorite: Boolean = false,
    qualityTag: String? = null,
    showMv: Boolean = false,
    onFocus: () -> Unit = {},
    onMore: (() -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val touchFirst = LocalDeviceProfile.current.touchFirst
    var focused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(focused)
    val interaction = remember { MutableInteractionSource() }
    val rawHovered by interaction.collectIsHoveredAsState()
    val hovered = rememberVisualHoverActive(rawHovered)
    val compact = viewport.isCompactBody

    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier
                .fillMaxWidth()
                .heightIn(min = if (showCover) (if (compact) 58.dp else 56.dp) else (if (compact) 52.dp else 50.dp))
                .keepFocusVisible()
                .hoverable(interaction)
                .onFocusChanged {
                    focused = it.isFocused
                    if (it.isFocused) onFocus()
                }
                .prismRowVisual(
                    focused = focused,
                    persistentLight = if (current) 0.45f else 0f,
                    cornerRadius = 10.dp,
                )
                .semantics {
                    if (current) stateDescription = "正在播放"
                }
                .tvClickable(onClick = onClick, onLongPress = onMore, role = Role.Button)
                .padding(horizontal = if (compact) 6.dp else 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 14.dp),
        ) {
            Box(Modifier.width(24.dp), contentAlignment = Alignment.CenterStart) {
                if (current) {
                    NowPlayingBars(c.accent, height = 13.dp, barWidth = 2.5.dp)
                } else {
                    Text(
                        text = "%02d".format(index + 1),
                        color = if (visualFocused) c.accent else c.muted,
                        fontSize = 12.sp,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                    )
                }
            }
            if (showCover) {
                CoverArt(
                    song = song,
                    modifier = Modifier.size(if (compact) 40.dp else 42.dp),
                    radius = 6.dp,
                    sampleSize = 128,
                )
            }
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = song.title,
                        color = if (current) c.accent else c.foreground,
                        fontSize = if (compact) 14.5.sp else 15.sp,
                        fontWeight = if (current || visualFocused) FontWeight.Medium else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .focusedMarquee(visualFocused),
                    )
                    if (song.isVip) {
                        DetailInlineBadge("VIP")
                    }
                    if (showMv && song.hasMv) {
                        DetailInlineBadge("MV")
                    }
                    if (!compact && qualityTag != null) {
                        DetailInlineBadge(qualityTag)
                    }
                }
                if (showArtist && song.artist.isNotBlank() && song.artist != "未知歌手") {
                    Text(
                        text = song.artist,
                        color = c.muted,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (favorite) {
                Glyph(
                    "heartFilled",
                    Modifier.size(14.dp).semantics { contentDescription = "已收藏" },
                    c.accent,
                )
            }
            if (showDuration && song.durationSeconds > 0) {
                Text(
                    text = song.durationLabel,
                    color = c.muted,
                    fontSize = 12.sp,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    textAlign = TextAlign.End,
                    maxLines = 1,
                )
            }
            if (onMore != null && (touchFirst || hovered || visualFocused)) {
                val currentMore by rememberUpdatedState(onMore)
                Box(
                    Modifier
                        .size(30.dp)
                        .focusProperties { canFocus = false }
                        .clip(CircleShape)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            contentDescription = "更多 · ${song.title}"
                            onClick { currentMore(); true }
                        }
                        .pointerTapWithPress { currentMore() },
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph(
                        "more",
                        Modifier.size(15.dp),
                        if (hovered || visualFocused) c.foreground.copy(alpha = 0.85f) else c.muted.copy(alpha = 0.65f),
                    )
                }
            }
        }
        if (showDivider) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (compact) 6.dp else 10.dp)
                    .height(1.dp)
                    .background(c.line),
            )
        }
    }
}

@Composable
private fun DetailInlineBadge(label: String) {
    val c = LocalPrismColors.current
    Box(
        Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(c.accent.copy(alpha = if (c.isLight) 0.12f else 0.14f))
            .padding(horizontal = 4.5.dp, vertical = 1.dp),
    ) {
        Text(
            text = label,
            color = c.accent,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

internal fun formatTotalDurationMinutes(songs: List<Song>): String {
    if (songs.isEmpty()) return ""
    val known = songs.filter { it.durationSeconds > 0 }
    if (known.size < songs.size) return ""
    val totalMin = (known.sumOf { it.durationSeconds.toLong() } / 60L).coerceAtLeast(1L)
    return "$totalMin 分钟"
}
