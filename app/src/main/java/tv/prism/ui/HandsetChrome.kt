package tv.prism.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.library.Song
import tv.prism.lyrics.LyricLine
import tv.prism.lyrics.lineIndexAt
import tv.prism.ui.widgets.CoverArt
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.tvClickable

private fun formatMiniClock(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L).toInt()
    val mins = totalSec / 60
    val secs = totalSec % 60
    return if (mins >= 60) "%d:%02d:%02d".format(mins / 60, mins % 60, secs) else "%d:%02d".format(mins, secs)
}

private data class HandsetTabSpec(
    val id: String,
    val label: String,
    val icon: String,
)

private val HandsetTabs = listOf(
    HandsetTabSpec("home", "首页", "aurora"),
    HandsetTabSpec("search", "搜索", "search"),
    HandsetTabSpec("library", "我的", "heart"),
    HandsetTabSpec("discover", "发现", "compass"),
    HandsetTabSpec("plugins", "设置", "settings"),
)

@Composable
internal fun HandsetPageTitleBar(
    page: String,
    modifier: Modifier = Modifier,
) {
    val title = when (page) {
        "home" -> "首页"
        "search" -> "搜索"
        "discover" -> "发现"
        "plugins" -> "设置"
        else -> null
    } ?: return
    val c = LocalPrismColors.current
    Row(
        modifier.fillMaxWidth().padding(bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            color = c.foreground,
            fontSize = 23.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
internal fun HandsetDockedMiniPlayer(
    song: Song?,
    playing: Boolean,
    qualityBadge: String,
    playbackMessage: String,
    positionMs: () -> Long,
    durationMs: () -> Long,
    lyrics: List<LyricLine>,
    lyricPosition: () -> Long,
    showLyric: Boolean,
    openFocus: FocusRequester,
    navRequester: FocusRequester? = null,
    onOpen: () -> Unit,
    onTogglePlay: () -> Unit,
    onOpenQueue: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val inTouchMode = rememberInTouchMode()
    val queueBtnFocus = remember { FocusRequester() }
    val playBtnFocus = remember { FocusRequester() }
    val readPos by rememberUpdatedState(positionMs)
    val readDur by rememberUpdatedState(durationMs)
    val readLyricPos by rememberUpdatedState(lyricPosition)
    val lineIndex by remember(lyrics, showLyric) {
        derivedStateOf(structuralEqualityPolicy()) {
            if (showLyric && lyrics.isNotEmpty()) lyrics.lineIndexAt(readLyricPos()) else -1
        }
    }
    val activeLyric = lyrics.getOrNull(lineIndex)?.text.orEmpty()
    val clockLabel by remember {
        derivedStateOf {
            val dur = readDur()
            val pos = readPos().coerceAtLeast(0L)
            if (dur > 0L) "${formatMiniClock(pos)} / ${formatMiniClock(dur)}" else ""
        }
    }

    Column(
        modifier
            .fillMaxWidth()
            .background(c.panel.copy(alpha = .97f)),
    ) {
        // Top-edge live progress line + accent playhead dot
        Box(
            Modifier.fillMaxWidth()
                .height(3.dp)
                .drawBehind {
                    val dur = readDur()
                    val fraction = if (dur > 0L) (readPos().toFloat() / dur).coerceIn(0f, 1f) else 0f
                    drawRect(c.line.copy(alpha = .55f))
                    if (fraction > 0f) {
                        val endX = size.width * fraction
                        drawRect(c.accent, size = Size(endX, size.height))
                        drawCircle(
                            color = c.accent,
                            radius = 3.5.dp.toPx(),
                            center = Offset(endX.coerceIn(3.5.dp.toPx(), (size.width - 3.5.dp.toPx()).coerceAtLeast(3.5.dp.toPx())), size.height / 2f),
                        )
                    }
                },
        )
        Row(
            Modifier.fillMaxWidth()
                .height(62.dp)
                .padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val openShape = RoundedCornerShape(12.dp)
            Row(
                Modifier.weight(1f)
                    .fillMaxHeight()
                    .focusRequester(openFocus)
                    .focusProperties {
                        if (song != null) right = queueBtnFocus
                        if (navRequester != null) down = navRequester
                    }
                    .auraFocus(shape = openShape, scale = 1f)
                    .clip(openShape)
                    .semantics { contentDescription = if (song == null) "搜索音乐" else "打开正在播放" }
                    .tvClickable(onClick = onOpen, role = Role.Button)
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CoverArt(song, Modifier.size(44.dp), 9.dp, sampleSize = 128)
                Spacer(Modifier.width(11.dp))
                Column(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        song?.title ?: "此刻，适合听点什么？",
                        color = c.foreground,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (song != null && qualityBadge.isNotBlank()) {
                            Box(
                                Modifier.clip(RoundedCornerShape(4.dp))
                                    .background(c.accent.copy(alpha = .16f))
                                    .border(0.75.dp, c.accent.copy(alpha = .38f), RoundedCornerShape(4.dp))
                                    .padding(horizontal = 5.dp, vertical = 1.dp),
                            ) {
                                Text(
                                    qualityBadge,
                                    color = c.accent,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                )
                            }
                        }
                        val subtitle = when {
                            song == null -> if (inTouchMode) "点此搜索歌曲、歌手或歌单" else "按确定搜索歌曲、歌手或歌单"
                            playbackMessage.isNotBlank() -> playbackMessage
                            showLyric && activeLyric.isNotBlank() -> activeLyric
                            else -> listOf(song.artist.ifBlank { "未知歌手" }, clockLabel)
                                .filter { it.isNotBlank() }
                                .joinToString(" · ")
                        }
                        Text(
                            subtitle,
                            color = if (playbackMessage.isNotBlank()) c.accent else c.muted,
                            fontSize = 11.sp,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (song != null) {
                Spacer(Modifier.width(4.dp))
                Box(
                    Modifier.size(42.dp)
                        .focusRequester(queueBtnFocus)
                        .focusProperties {
                            left = openFocus
                            right = playBtnFocus
                            if (navRequester != null) down = navRequester
                        }
                        .auraFocus(shape = CircleShape, scale = 1f)
                        .clip(CircleShape)
                        .semantics(mergeDescendants = true) {
                            contentDescription = "播放列表"
                        }
                        .tvClickable(onClick = onOpenQueue, role = Role.Button),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph("list", Modifier.size(18.dp), c.foreground.copy(alpha = .78f))
                }
                Spacer(Modifier.width(4.dp))
                Box(
                    Modifier.size(44.dp)
                        .focusRequester(playBtnFocus)
                        .focusProperties {
                            left = queueBtnFocus
                            right = FocusRequester.Cancel
                            if (navRequester != null) down = navRequester
                        }
                        .auraFocus(shape = CircleShape, scale = 1f, ring = c.foreground)
                        .clip(CircleShape)
                        .background(c.accent.copy(alpha = .16f))
                        .border(1.dp, c.accent.copy(alpha = .38f), CircleShape)
                        .semantics(mergeDescendants = true) {
                            contentDescription = if (playing) "暂停" else "播放"
                        }
                        .tvClickable(onClick = onTogglePlay, role = Role.Button),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph(
                        if (playing) "pause" else "play",
                        Modifier.size(16.dp),
                        c.accent,
                    )
                }
            }
        }
    }
}

@Composable
internal fun HandsetBottomNavBar(
    currentPage: String,
    navTabs: List<Pair<String, FocusRequester>>,
    onSelectPage: (String) -> Unit,
    modifier: Modifier = Modifier,
    miniFocus: FocusRequester? = null,
) {
    val c = LocalPrismColors.current
    val requesterMap = remember(navTabs) { navTabs.toMap() }
    Column(
        modifier
            .fillMaxWidth()
            .background(c.background.copy(alpha = .98f)),
    ) {
        Box(Modifier.fillMaxWidth().height(0.75.dp).background(c.line.copy(alpha = .55f)))
        Row(
            Modifier.fillMaxWidth()
                .height(60.dp)
                .padding(horizontal = 8.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HandsetTabs.forEachIndexed { index, tab ->
                val isSelected = currentPage == tab.id
                val pillShape = RoundedCornerShape(22.dp)
                val tabRequester = requesterMap[tab.id]
                val prevRequester = HandsetTabs.getOrNull(index - 1)?.let { requesterMap[it.id] }
                val nextRequester = HandsetTabs.getOrNull(index + 1)?.let { requesterMap[it.id] }
                Box(
                    Modifier.weight(1f)
                        .fillMaxHeight()
                        .then(if (tabRequester != null) Modifier.focusRequester(tabRequester) else Modifier)
                        .focusProperties {
                            left = prevRequester ?: FocusRequester.Cancel
                            right = nextRequester ?: FocusRequester.Cancel
                            if (miniFocus != null) up = miniFocus
                        }
                        .auraFocus(shape = pillShape, scale = 1f, ring = if (isSelected) c.foreground else c.accent)
                        .clip(pillShape)
                        .then(
                            if (isSelected) {
                                Modifier.background(
                                    Brush.verticalGradient(
                                        listOf(c.accent.copy(alpha = .20f), c.accent.copy(alpha = .07f)),
                                    ),
                                ).border(1.dp, c.accent.copy(alpha = .38f), pillShape)
                            } else Modifier,
                        )
                        .semantics { this.selected = isSelected }
                        .tvClickable(onClick = { onSelectPage(tab.id) }, role = Role.Button),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Glyph(
                            tab.icon,
                            Modifier.size(18.dp),
                            if (isSelected) c.accent else c.muted.copy(alpha = .82f),
                        )
                        Text(
                            tab.label,
                            color = if (isSelected) c.accent else c.muted.copy(alpha = .85f),
                            fontSize = 11.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
