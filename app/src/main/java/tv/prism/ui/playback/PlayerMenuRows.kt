package tv.prism.ui.playback

import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.library.Song
import tv.prism.playback.effectivePlaybackArtwork
import tv.prism.playback.fallbackPlaybackArtwork
import tv.prism.sources.MusicPlatform
import tv.prism.ui.widgets.CoverArt
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PlatformIcon
import tv.prism.ui.widgets.PrismCapsule
import tv.prism.ui.widgets.SongVinylDisc
import tv.prism.ui.widgets.focusedMarquee
import tv.prism.ui.widgets.headlineVisualUnits
import tv.prism.ui.widgets.pointerTapWithPress
import tv.prism.ui.widgets.rememberVisualHoverActive

@Composable
internal fun PlayerMenuHeader(
    level: Int,
    song: Song?,
    artistName: String?,
    albumName: String?,
    sourceLabel: String,
    stream: String,
    platform: MusicPlatform?,
    qualityNotice: String,
    compact: Boolean,
    short: Boolean,
    headerFocus: MenuHeaderFocus,
    onBack: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalPrismColors.current
    if (level == 1) {
        val displayTitle = song?.title?.ifBlank { artistName ?: "未知歌曲" } ?: (artistName ?: "未知歌手")
        val titleUnits = remember(displayTitle) { headlineVisualUnits(displayTitle) }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (song != null) {
                val thumbSize = if (short) 32.dp else 38.dp
                CoverArt(
                    song = song,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(thumbSize)
                        .border(.75.dp, c.foreground.copy(alpha = .08f), RoundedCornerShape(7.dp)),
                    radius = 7.dp,
                    sampleSize = 128,
                    artwork = effectivePlaybackArtwork(song),
                    fallbackArtwork = fallbackPlaybackArtwork(song),
                    fallback = {
                        SongVinylDisc(
                            songKey = song.key,
                            title = song.title,
                            modifier = Modifier.padding(top = 2.dp).size(thumbSize),
                        )
                    },
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (short) 2.dp else 3.dp)) {
                Text(
                    displayTitle,
                    modifier = if (short) Modifier.fillMaxWidth().focusedMarquee(true) else Modifier,
                    color = c.foreground,
                    fontSize = when {
                        short -> 15.sp
                        titleUnits > 28 -> 15.5.sp
                        compact -> 17.sp
                        else -> 18.sp
                    },
                    lineHeight = when {
                        short -> 19.sp
                        titleUnits > 28 -> 21.sp
                        else -> 23.sp
                    },
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.2).sp,
                    maxLines = if (short) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Box(Modifier.fillMaxWidth().heightIn(min = if (short) 16.dp else 18.dp), contentAlignment = Alignment.CenterStart) {
                    if (qualityNotice.isNotBlank()) {
                        Text(
                            qualityNotice,
                            color = c.accent,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        val metaLine = if (short) {
                            artistName?.takeIf { it.isNotBlank() } ?: sourceLabel
                        } else {
                            listOfNotNull(
                                artistName?.takeIf { it.isNotBlank() },
                                albumName?.takeIf { it.isNotBlank() && it != artistName && it != displayTitle },
                                sourceLabel.takeIf { it.isNotBlank() },
                                stream.takeIf { it.isNotBlank() },
                            ).joinToString(" · ")
                        }
                        if (metaLine.isNotBlank() || platform != null) {
                            Row(
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                if (platform != null) {
                                    PlatformIcon(platform, Modifier.padding(top = 2.dp).size(12.dp))
                                }
                                if (metaLine.isNotBlank()) {
                                    Text(
                                        metaLine,
                                        color = c.muted,
                                        fontSize = 12.sp,
                                        lineHeight = 16.sp,
                                        style = TextStyle(fontFeatureSettings = "tnum"),
                                        maxLines = if (short || compact) 1 else 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            PlaybackMenuHeaderIcon(
                icon = "close",
                description = "关闭菜单",
                color = c.muted,
                focused = headerFocus == MenuHeaderFocus.Close,
                onClick = onDismiss,
            )
        }
    } else {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PlaybackMenuHeaderIcon(
                icon = "back",
                description = "返回上一级",
                color = c.foreground,
                focused = headerFocus == MenuHeaderFocus.Back,
                onClick = onBack,
            )
            Text(
                if (level == 3) "歌词来源" else "歌词",
                color = c.foreground,
                fontSize = if (compact) 18.sp else 19.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.3).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            PlaybackMenuHeaderIcon(
                icon = "close",
                description = "关闭菜单",
                color = c.muted,
                focused = headerFocus == MenuHeaderFocus.Close,
                onClick = onDismiss,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PlayerMenuRow(
    index: Int,
    entry: MenuEntry,
    focused: Boolean,
    inTouchMode: Boolean,
    touchFirst: Boolean,
    compactMenu: Boolean = false,
    ultraCompactMenu: Boolean = false,
    requester: BringIntoViewRequester,
    onActivate: () -> Unit,
    onSemanticClick: () -> Unit,
    onStep: (Int) -> Unit,
) {
    val c = LocalPrismColors.current
    val mark = when {
        entry.dim -> .2f
        focused -> .92f
        inTouchMode -> .70f
        else -> .38f
    }
    val rowInteraction = remember { MutableInteractionSource() }
    val hoverInteraction = remember { MutableInteractionSource() }
    val rawHovered by hoverInteraction.collectIsHoveredAsState()
    val hovered = rememberVisualHoverActive(rawHovered)
    val currentOnActivate by rememberUpdatedState(onActivate)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = if (touchFirst) 48.dp else 44.dp)
            .semantics(mergeDescendants = true) {
                role = if (entry.kind == RowKind.Toggle) Role.Switch else Role.Button
                stateDescription = if (entry.kind == RowKind.Toggle) {
                    if (entry.on) "已开启" else "已关闭"
                } else entry.value
                if (entry.dim) disabled() else onClick(label = entry.label) { onSemanticClick(); true }
            }
            .bringIntoViewRequester(requester)
            .hoverable(hoverInteraction)
            .playbackDrawerRowSurface(
                focused = focused,
                active = entry.active,
                destructive = entry.destructive,
                dim = entry.dim,
                hovered = hovered,
                cornerRadius = 10.dp,
            )
            .then(
                if (!entry.dim) {
                    Modifier
                        .pointerHoverIcon(PointerIcon.Hand)
                        .pointerTapWithPress(key = index to entry.id, interactionSource = rowInteraction) {
                            currentOnActivate()
                        }
                } else {
                    Modifier.pointerInput(index, entry.id) { detectTapGestures { } }
                },
            )
            .padding(
                horizontal = if (ultraCompactMenu) 10.dp else 12.dp,
                vertical = 7.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (entry.icon.isNotEmpty()) {
            Glyph(
                entry.icon,
                Modifier.size(if (ultraCompactMenu) 16.dp else 18.dp),
                when {
                    entry.dim -> c.muted.copy(alpha = .35f)
                    entry.destructive -> c.danger
                    else -> c.accent
                },
            )
            Spacer(Modifier.width(if (ultraCompactMenu) 8.dp else 10.dp))
        }
        Column(Modifier.weight(1f).padding(end = if (compactMenu) 6.dp else 8.dp)) {
            Text(
                entry.label,
                color = when {
                    entry.dim -> c.muted.copy(alpha = .42f)
                    entry.destructive -> c.danger
                    else -> c.foreground
                },
                fontSize = if (ultraCompactMenu) 13.5.sp else 14.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (entry.subtitle.isNotBlank()) {
                Text(
                    entry.subtitle,
                    modifier = Modifier.focusedMarquee(focused || (inTouchMode && entry.id == "quality")),
                    color = c.muted,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val settle = when {
            entry.dim -> c.muted.copy(alpha = .42f)
            entry.pendingConfirm || entry.active || focused || (entry.kind == RowKind.Toggle && entry.on) || entry.value == "使用中" -> c.accent
            else -> c.muted
        }
        val displayValue = if (compactMenu && entry.value.contains("待切换：")) {
            if (entry.kind == RowKind.Toggle) "" else entry.value.removePrefix("待切换：")
        } else {
            entry.value
        }
        when (entry.kind) {
            RowKind.Toggle -> {
                if (displayValue.isNotEmpty()) {
                    Text(
                        displayValue,
                        color = settle,
                        fontSize = if (compactMenu) 12.sp else 12.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = if (ultraCompactMenu) 52.dp else if (compactMenu) 76.dp else 120.dp),
                    )
                    Spacer(Modifier.width(if (compactMenu) 6.dp else 8.dp))
                }
                PrismCapsule(entry.on)
            }
            RowKind.Step -> {
                val stepArrowHit = if (ultraCompactMenu) 24.dp else if (compactMenu) 28.dp else 30.dp
                val stepValueMax = if (ultraCompactMenu) 52.dp else if (compactMenu) 80.dp else 124.dp
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PlaybackMenuStepArrow(
                        symbol = "‹",
                        description = "${entry.label} 减小",
                        color = if (entry.canDown && !entry.dim) c.accent.copy(alpha = mark) else c.muted.copy(alpha = .22f),
                        enabled = entry.canDown && !entry.dim,
                        key = index to entry.id,
                        minHitSize = stepArrowHit,
                    ) { onStep(-1) }
                    Spacer(Modifier.width(2.dp))
                    if (displayValue.isNotEmpty()) {
                        Text(
                            displayValue,
                            color = settle,
                            fontSize = if (compactMenu) 12.sp else 13.sp,
                            fontWeight = if (entry.pendingConfirm) FontWeight.Medium else FontWeight.Normal,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = stepValueMax),
                        )
                    }
                    Spacer(Modifier.width(2.dp))
                    PlaybackMenuStepArrow(
                        symbol = "›",
                        description = "${entry.label} 增大",
                        color = if (entry.canUp && !entry.dim) c.accent.copy(alpha = mark) else c.muted.copy(alpha = .22f),
                        enabled = entry.canUp && !entry.dim,
                        key = index to entry.id,
                        minHitSize = stepArrowHit,
                    ) { onStep(1) }
                }
            }
            RowKind.Open, RowKind.Select -> {
                val showChevron = entry.kind == RowKind.Open && !entry.dim
                val openValueMax = if (ultraCompactMenu) 64.dp else if (compactMenu) 84.dp else 132.dp
                if (displayValue.isNotEmpty()) {
                    Text(
                        displayValue,
                        color = settle,
                        fontSize = if (compactMenu) 12.sp else 12.5.sp,
                        fontWeight = if (entry.active) FontWeight.Medium else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = openValueMax),
                    )
                }
                if (entry.active) {
                    Spacer(Modifier.width(6.dp))
                    Glyph("check", Modifier.size(13.dp), c.accent)
                } else if (showChevron) {
                    Spacer(Modifier.width(6.dp))
                    Glyph("chevR", Modifier.size(12.dp), c.muted.copy(alpha = if (focused) .90f else .60f))
                }
            }
        }
    }
}
