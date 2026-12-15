package tv.prism.ui.widgets

import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.library.Song
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.currentPrismViewport
import tv.prism.ui.rememberInTouchMode

/* A pay hint from the source, not a lock: it says why a track may refuse to resolve without
   the listener's own Cookie. Sources that do not expose a pay flag show nothing. */
@Composable
private fun VipBadge(modifier: Modifier = Modifier) {
    val c = LocalPrismColors.current
    Box(modifier.clip(RoundedCornerShape(4.dp)).background(c.accent.copy(alpha = if (c.isLight) .12f else .15f))
        .padding(horizontal = 4.5.dp, vertical = 1.dp)) {
        Text("VIP", color = c.accent, fontSize = 10.sp, fontWeight = FontWeight.Medium, letterSpacing = .5.sp, maxLines = 1)
    }
}

@Composable fun PrismSongRow(song: Song, index: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = LocalPrismColors.current
    var focused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(focused)
    Row(modifier.fillMaxWidth().height(52.dp)
        .onFocusChanged { focused = it.isFocused }
        .prismRowVisual(focused = focused, cornerRadius = 8.dp)
        .tvClickable(onClick = onClick, role = Role.Button).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("%02d".format(index + 1), color = c.muted, fontSize = 12.sp, style = TextStyle(fontFeatureSettings = "tnum"), modifier = Modifier.width(35.dp))
        CoverArt(song, Modifier.size(42.dp), sampleSize = 128)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(song.title, color = c.foreground, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).focusedMarquee(visualFocused))
                if (song.isVip) { Spacer(Modifier.width(6.dp)); VipBadge() }
            }
            Text(song.artist, color = c.muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        PlatformIcon(song.platform, Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        if (!currentPrismViewport().isCompactBody) {
            Text(
                song.album,
                color = c.muted,
                fontSize = 12.sp,
                maxLines = 1,
                modifier = Modifier.width(130.dp).focusedMarquee(visualFocused),
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun PrismQueueRow(song: Song, index: Int, current: Boolean, modifier: Modifier = Modifier, onLongPress: (() -> Unit)? = null, favorite: Boolean = false, showMv: Boolean = false, subtitle: String = song.artist, onClick: () -> Unit) {
    val c = LocalPrismColors.current
    val touchFirst = LocalDeviceProfile.current.touchFirst
    var focused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(focused)
    val rowHoverInteraction = remember { MutableInteractionSource() }
    val rawRowHovered by rowHoverInteraction.collectIsHoveredAsState()
    val rowHovered = rememberVisualHoverActive(rawRowHovered)
    Row(modifier.fillMaxWidth().height(52.dp).hoverable(rowHoverInteraction).onFocusChanged { focused = it.isFocused }
        .prismRowVisual(focused = focused, persistentLight = if (current) .48f else 0f, cornerRadius = 8.dp)
        .semantics { if (current) stateDescription = "正在播放" }
        .tvClickable(onClick, onLongPress, role = Role.Button).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (current) Box(Modifier.width(28.dp)) { NowPlayingBars(c.accent) }
        else Text("%02d".format(index + 1), Modifier.width(28.dp), color = if (visualFocused) c.accent else c.muted, fontSize = 12.sp, style = TextStyle(fontFeatureSettings = "tnum"))
        CoverArt(song, Modifier.size(38.dp), 6.dp, sampleSize = 128)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(song.title, color = if (current) c.accent else c.foreground, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).focusedMarquee(visualFocused))
                if (showMv && song.hasMv) {
                    Spacer(Modifier.width(6.dp))
                    Row(Modifier.clip(RoundedCornerShape(4.dp))
                        .background(c.accent.copy(alpha = if (c.isLight) .12f else .14f))
                        .padding(horizontal = 4.5.dp, vertical = 1.dp), verticalAlignment = Alignment.CenterVertically) {
                        Glyph("mv", Modifier.size(10.dp), c.accent)
                        Spacer(Modifier.width(2.dp))
                        Text("MV", color = c.accent, fontSize = 10.sp, fontWeight = FontWeight.Medium, letterSpacing = .3.sp, maxLines = 1, softWrap = false)
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                PlatformIcon(song.platform, Modifier.size(12.dp))
                Text(subtitle, Modifier.weight(1f), color = c.muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Box(Modifier.width(24.dp), contentAlignment = Alignment.Center) {
            if (favorite) Glyph("heartFilled", Modifier.size(18.dp).semantics { contentDescription = "已收藏" }, c.accent)
        }
        Text(song.durationLabel, Modifier.width(40.dp), color = c.muted, fontSize = 11.sp, style = TextStyle(fontFeatureSettings = "tnum"), textAlign = TextAlign.End, maxLines = 1)
        if (onLongPress != null && (touchFirst || rowHovered)) {
            val currentLongPress by rememberUpdatedState(onLongPress)
            Box(
                Modifier.padding(start = 4.dp)
                    .size(36.dp)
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
                    Modifier.size(16.dp),
                    if (rowHovered) c.foreground.copy(alpha = .85f) else c.muted.copy(alpha = .62f),
                )
            }
        }
    }
}

/* ─────────────────────────────────────────────────────────────────────────────
   Table primitives.

   The library used to be `PrismSongRow` with no columns: a title, an artist, a
   platform icon and an album squeezed into whatever space was left. You could
   not scan down a column, which is the only reason a table exists. These three
   composables share one set of column widths so the header and the rows line up
   — the alignment is the feature, not the decoration.
   ───────────────────────────────────────────────────────────────────────────── */

private val ColIndex = 34.dp
private val ColCover = 38.dp
private val ColGap = 10.dp
private val ColFav = 26.dp
private val ColDuration = 42.dp
private val ColSource = 68.dp
/* 音质标签固定槽位：标签出现或消失都不挤窄标题列。 */
private val ColQuality = 46.dp
private val ColMore = 28.dp

/* Duration column is opt-in (e.g. search results where plugins actually report duration on
   wide screens), keeping the freed width for titles when plugins omit duration or space is tight. */
@Composable
fun PrismTrackHeader(
    modifier: Modifier = Modifier,
    managing: Boolean = false,
    showAlbum: Boolean = true,
    showDuration: Boolean = false,
    allSelected: Boolean = false,
    onToggleSelectAll: (() -> Unit)? = null,
    selectAllModifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val compactMobile = currentPrismViewport().isCompactBody
    if (compactMobile) {
        if (!managing) return
        Row(
            modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val boxShape = RoundedCornerShape(8.dp)
            Row(
                selectAllModifier
                    .auraFocus(boxShape, 1f)
                    .clip(boxShape)
                    .then(
                        if (onToggleSelectAll != null) {
                            Modifier.semantics {
                                selected = allSelected
                                contentDescription = if (allSelected) "取消全选" else "全选"
                            }.tvClickable(onClick = onToggleSelectAll, role = Role.Checkbox)
                        } else Modifier,
                    )
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PrismCheckmark(allSelected, size = 16.dp)
                Text(if (allSelected) "取消全选" else "全选", color = c.foreground, fontSize = 13.sp)
            }
        }
        return
    }
    Row(modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (managing) {
            Box(Modifier.width(ColIndex), contentAlignment = Alignment.CenterStart) {
                if (onToggleSelectAll != null) {
                    val boxShape = RoundedCornerShape(8.dp)
                    Box(
                        selectAllModifier
                            .size(28.dp)
                            .auraFocus(boxShape, 1f)
                            .clip(boxShape)
                            .semantics {
                                selected = allSelected
                                contentDescription = if (allSelected) "取消全选" else "全选"
                            }
                            .tvClickable(onClick = onToggleSelectAll, role = Role.Checkbox),
                        contentAlignment = Alignment.Center,
                    ) {
                        PrismCheckmark(allSelected, size = 16.dp)
                    }
                } else {
                    PrismCheckmark(allSelected, Modifier.align(Alignment.CenterStart), 16.dp)
                }
            }
        } else Text("#", Modifier.width(ColIndex), color = c.muted, fontSize = 10.sp)
        Spacer(Modifier.width(ColCover + ColGap))
        Text("标题", Modifier.weight(1.5f), color = c.muted, fontSize = 10.sp)
        if (showAlbum) {
            Text("专辑", Modifier.weight(1f), color = c.muted, fontSize = 10.sp, maxLines = 1)
        }
        Spacer(Modifier.width(ColFav))
        if (showDuration) {
            Text("时长", Modifier.width(ColDuration).padding(end = 6.dp), color = c.muted, fontSize = 10.sp, textAlign = TextAlign.End, maxLines = 1)
        }
        Text("来源", Modifier.width(ColSource), color = c.muted, fontSize = 10.sp)
        Spacer(Modifier.width(ColQuality))
        Spacer(Modifier.width(ColMore))
    }
}

/** One row of a real table. `index` is the position in THIS list. */
@Composable
fun PrismTrackRow(song: Song, index: Int, onClick: () -> Unit, modifier: Modifier = Modifier, current: Boolean = false,
                  qualityTag: String? = null, showMv: Boolean = true, favorite: Boolean = false, onFocus: () -> Unit = {}, onLongPress: (() -> Unit)? = null,
                  selected: Boolean? = null, showAlbum: Boolean = true, showDuration: Boolean = false, highlight: String = "") {
    val c = LocalPrismColors.current
    val touchFirst = LocalDeviceProfile.current.touchFirst
    val viewport = currentPrismViewport()
    val compactMobile = viewport.isCompactBody
    var focused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(focused)
    val rowInteraction = remember { MutableInteractionSource() }
    val rawRowHovered by rowInteraction.collectIsHoveredAsState()
    val rowHovered = rememberVisualHoverActive(rawRowHovered)
    val lit = visualFocused || current || selected == true
    val rowRole = if (selected != null) Role.Checkbox else Role.Button
    if (compactMobile) {
        Row(
            modifier.fillMaxWidth().height(64.dp)
                .hoverable(rowInteraction)
                .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocus() }
                .prismRowVisual(
                    focused = focused,
                    persistentLight = if (selected == true) .85f else if (current) .45f else 0f,
                    cornerRadius = 12.dp,
                )
                .semantics {
                    if (selected != null) this.selected = selected
                    if (current) stateDescription = "正在播放"
                }
                .tvClickable(onClick, onLongPress, role = rowRole)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(24.dp), contentAlignment = Alignment.Center) {
                when {
                    selected != null -> PrismCheckmark(selected)
                    current -> NowPlayingBars(c.accent)
                    else -> Text(
                        "${index + 1}",
                        color = if (lit) c.accent else c.muted,
                        fontSize = 12.sp,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                    )
                }
            }
            Spacer(Modifier.width(4.dp))
            CoverArt(song, Modifier.size(44.dp), 9.dp, sampleSize = 128)
            Spacer(Modifier.width(10.dp))
            Column(
                Modifier.weight(1f).padding(end = 6.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        trackMatchText(song.title, highlight, c.accent),
                        color = if (current) c.accent else c.foreground,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false).focusedMarquee(visualFocused),
                    )
                    if (song.isVip) {
                        Spacer(Modifier.width(5.dp))
                        VipBadge()
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    PlatformIcon(song.platform, Modifier.size(13.dp))
                    if (qualityTag != null) {
                        Box(
                            Modifier.clip(RoundedCornerShape(4.dp))
                                .background(c.accent.copy(alpha = if (c.isLight) .12f else .14f))
                                .padding(horizontal = 4.5.dp, vertical = 1.dp),
                        ) {
                            Text(qualityTag, color = c.accent, fontSize = 9.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                        }
                    }
                    if (showMv && song.hasMv) {
                        Box(
                            Modifier.clip(RoundedCornerShape(4.dp))
                                .background(c.accent.copy(alpha = if (c.isLight) .12f else .14f))
                                .padding(horizontal = 4.5.dp, vertical = 1.dp),
                        ) {
                            Text("MV", color = c.accent, fontSize = 9.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                        }
                    }
                    val artistAlbum = remember(song.artist, song.album, showAlbum) {
                        val artist = song.artist.ifBlank { "未知" }
                        val album = song.album.takeIf { showAlbum && it.isNotBlank() && it != artist }
                        if (album != null) "$artist · $album" else artist
                    }
                    Text(
                        trackMatchText(artistAlbum, highlight, c.accent),
                        color = c.muted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false).focusedMarquee(visualFocused),
                    )
                }
            }
            if (song.durationSeconds > 0) {
                Text(
                    song.durationLabel,
                    color = c.muted.copy(alpha = .82f),
                    fontSize = 11.sp,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    modifier = Modifier.padding(end = 4.dp),
                )
            }
            if (favorite) {
                Glyph(
                    "heartFilled",
                    Modifier.padding(horizontal = 3.dp).size(15.dp).semantics { contentDescription = "已收藏" },
                    c.accent,
                )
            }
            if (onLongPress != null && selected == null && (touchFirst || rowHovered)) {
                val currentLongPress by rememberUpdatedState(onLongPress)
                Box(
                    Modifier.size(34.dp)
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
                    Glyph("more", Modifier.size(16.dp), c.muted.copy(alpha = .78f))
                }
            }
        }
        return
    }
    Row(
        modifier.fillMaxWidth().height(56.dp)
            .hoverable(rowInteraction)
            .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocus() }
            .drawBehind {
                if (!visualFocused) {
                    val inset = 12.dp.toPx()
                    val stroke = 0.75.dp.toPx()
                    drawLine(
                        color = c.line,
                        start = Offset(inset, size.height - stroke / 2f),
                        end = Offset(size.width - inset, size.height - stroke / 2f),
                        strokeWidth = stroke,
                    )
                }
            }
            .prismRowVisual(
                focused = focused,
                persistentLight = if (selected == true) .85f else if (current) .45f else 0f,
                cornerRadius = 10.dp,
            )
            .semantics {
                if (selected != null) this.selected = selected
                if (current) stateDescription = "正在播放"
            }
            .tvClickable(onClick, onLongPress, role = rowRole)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selected != null) Box(Modifier.width(ColIndex)) { PrismCheckmark(selected, Modifier.align(Alignment.CenterStart)) }
        else if (current) Box(Modifier.width(ColIndex)) { NowPlayingBars(c.accent) }
        else Text("%02d".format(index + 1), Modifier.width(ColIndex), color = if (lit) c.accent else c.muted, fontSize = 11.sp, style = TextStyle(fontFeatureSettings = "tnum"))
        CoverArt(song, Modifier.size(ColCover), 8.dp, sampleSize = 128)
        Spacer(Modifier.width(ColGap))
        Column(Modifier.weight(1.5f).padding(end = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(trackMatchText(song.title, highlight, c.accent), color = c.foreground, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).focusedMarquee(visualFocused))
                if (song.isVip) { Spacer(Modifier.width(6.dp)); VipBadge() }
            }
            Text(trackMatchText(song.artist.ifBlank { "未知" }, highlight, c.accent), color = c.muted, fontSize = 12.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (showAlbum) {
            Text(
                song.album.ifBlank { "—" },
                Modifier.weight(1f).focusedMarquee(visualFocused),
                color = c.muted,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(Modifier.width(ColFav), contentAlignment = Alignment.Center) {
            if (favorite) {
                Glyph(
                    "heartFilled",
                    Modifier.size(15.dp).semantics { contentDescription = "已收藏" },
                    c.accent.copy(alpha = if (visualFocused) 1f else .85f),
                )
            }
        }
        if (showDuration) {
            Text(
                song.durationLabel,
                Modifier.width(ColDuration).padding(end = 6.dp),
                color = c.muted,
                fontSize = 11.sp,
                style = TextStyle(fontFeatureSettings = "tnum"),
                textAlign = TextAlign.End,
                maxLines = 1,
            )
        }
        Box(Modifier.width(ColSource), contentAlignment = Alignment.CenterStart) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PlatformIcon(song.platform, Modifier.size(18.dp))
                if (showMv && song.hasMv) {
                    Spacer(Modifier.width(5.dp))
                    Row(Modifier.clip(RoundedCornerShape(4.dp))
                        .background(c.accent.copy(alpha = if (c.isLight) .12f else .14f))
                        .padding(horizontal = 4.dp, vertical = 1.dp), verticalAlignment = Alignment.CenterVertically) {
                        Glyph("mv", Modifier.size(10.dp), c.accent)
                        Spacer(Modifier.width(2.dp))
                        Text("MV", color = c.accent, fontSize = 10.sp, fontWeight = FontWeight.Medium, letterSpacing = .3.sp, maxLines = 1, softWrap = false)
                    }
                }
            }
        }
        if (qualityTag != null || onLongPress != null) {
            val inTouchMode = rememberInTouchMode()
            val showMoreButton = onLongPress != null && selected == null && (touchFirst || rowHovered)
            val longPressHintAlpha = rememberDelayedFocusHint(
                activeFocused = visualFocused,
                enabled = !inTouchMode && !viewport.isTightBody && !showMoreButton && onLongPress != null && selected == null,
                delayMs = 450L,
            )
            Box(Modifier.width(ColQuality + ColMore).fillMaxHeight()) {
                if (qualityTag != null) {
                    Box(
                        Modifier
                            .align(Alignment.CenterStart)
                            .width(ColQuality)
                            .graphicsLayer { alpha = 1f - longPressHintAlpha },
                        contentAlignment = Alignment.CenterEnd,
                    ) {
                        Box(
                            Modifier.clip(RoundedCornerShape(4.dp))
                                .background(c.accent.copy(alpha = if (c.isLight) .12f else .14f))
                                .padding(horizontal = 5.dp, vertical = 2.dp),
                        ) {
                            Text(qualityTag, color = c.accent, fontSize = 10.sp, fontWeight = FontWeight.Medium, letterSpacing = .4.sp, maxLines = 1)
                        }
                    }
                }
                if (showMoreButton) {
                    val currentLongPress by rememberUpdatedState(onLongPress!!)
                    Box(
                        Modifier
                            .align(Alignment.CenterEnd)
                            .width(ColMore),
                        contentAlignment = Alignment.CenterEnd,
                    ) {
                        Box(
                            Modifier.wrapContentSize(Alignment.Center, unbounded = true)
                                .size(48.dp)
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
                                Modifier.size(16.dp),
                                if (rowHovered) c.foreground.copy(alpha = .85f) else c.muted.copy(alpha = .5f),
                            )
                        }
                    }
                } else if (longPressHintAlpha > 0.01f) {
                    Text(
                        text = "长按更多",
                        color = c.muted.copy(alpha = 0.86f),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Normal,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .graphicsLayer { alpha = longPressHintAlpha },
                    )
                }
            }
        } else {
            Spacer(Modifier.width(ColQuality + ColMore))
        }
    }
}

@Composable
private fun trackMatchText(value: String, term: String, accent: Color) = remember(value, term, accent) {
    buildAnnotatedString {
        append(value)
        if (term.isNotBlank()) {
            val start = value.indexOf(term, ignoreCase = true)
            if (start >= 0) addStyle(SpanStyle(color = accent), start, start + term.length)
        }
    }
}
