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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import tv.prism.MainActivity
import tv.prism.library.Song
import tv.prism.lyrics.LyricLine
import tv.prism.lyrics.lineIndexAt
import tv.prism.playback.effectivePlaybackArtwork
import tv.prism.playback.fallbackPlaybackArtwork
import tv.prism.ui.widgets.CoverArt
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.focusedMarquee
import tv.prism.ui.widgets.rememberVisualFocusActive
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.tvClickable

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

/**
 * Room 06.3 portrait stack header (`.head`): page title on the left, optional Phone Remote and
 * Play Queue circular utility buttons on the right.
 */
@Composable
internal fun HandsetPageTitleBar(
    page: String,
    modifier: Modifier = Modifier,
    onOpenPhone: (() -> Unit)? = null,
    onOpenQueue: (() -> Unit)? = null,
    showQueue: Boolean = false,
    partyMode: Boolean = false,
    connectedCount: Int = 0,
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
        modifier.fillMaxWidth().padding(bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = title,
            color = c.foreground,
            fontSize = 21.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (onOpenPhone != null) {
            val remoteDesc = when {
                partyMode && connectedCount > 0 -> "聚会点歌 · $connectedCount"
                partyMode -> "聚会点歌"
                connectedCount > 0 -> "手机遥控 · $connectedCount"
                else -> "手机遥控"
            }
            HandsetHeaderIconButton(
                icon = if (partyMode) "party" else "remote",
                description = remoteDesc,
                tint = if (partyMode || connectedCount > 0) c.accent else c.foreground.copy(alpha = 0.84f),
                onClick = onOpenPhone,
            )
        }
        if (showQueue && onOpenQueue != null) {
            HandsetHeaderIconButton(
                icon = "queue",
                description = "播放队列",
                tint = c.foreground.copy(alpha = 0.84f),
                onClick = onOpenQueue,
            )
        }
    }
}

@Composable
private fun HandsetHeaderIconButton(
    icon: String,
    description: String,
    tint: Color,
    onClick: () -> Unit,
) {
    val c = LocalPrismColors.current
    Box(
        Modifier
            .size(40.dp)
            .auraFocus(shape = CircleShape, scale = 1f, ring = c.focus)
            .clip(CircleShape)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .tvClickable(onClick = onClick, role = Role.Button),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(icon, Modifier.size(19.dp), tint)
    }
}

/**
 * Room 06.3 edge-docked `.mini` bar for portrait handset bottom-dock chrome:
 * light `1.dp` top hairline divider (with subtle live progress trace), left square cover +
 * title/subtitle (clicking opens Player), right play/pause (`.miniPlay`) + next / queue controls.
 */
@Composable
internal fun HandsetDockedMiniPlayer(
    song: Song?,
    playing: Boolean,
    @Suppress("UNUSED_PARAMETER") qualityBadge: String,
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
    onPrevious: (() -> Unit)? = null,
    onNext: (() -> Unit)? = null,
    openAnchor: FocusAnchor? = null,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val inTouchMode = rememberInTouchMode()
    val prevBtnFocus = remember { FocusRequester() }
    val playBtnFocus = remember { FocusRequester() }
    val nextBtnFocus = remember { FocusRequester() }
    val queueBtnFocus = remember { FocusRequester() }
    val readPos by rememberUpdatedState(positionMs)
    val readDur by rememberUpdatedState(durationMs)
    val readLyricPos by rememberUpdatedState(lyricPosition)
    val lineIndex by remember(lyrics, showLyric) {
        derivedStateOf(structuralEqualityPolicy()) {
            if (showLyric && lyrics.isNotEmpty()) lyrics.lineIndexAt(readLyricPos()) else -1
        }
    }
    val activeLyric = lyrics.getOrNull(lineIndex)?.text.orEmpty()
    val showPrev = song != null && onPrevious != null && viewport.canShowDockedMiniPrevious
    val showNext = song != null && onNext != null
    val showQueueBtn = song != null && (!showNext || viewport.canShowDockedMiniQueueWithNext)
    val coverShape = RoundedCornerShape(5.dp)

    Column(
        modifier
            .fillMaxWidth()
            .background(c.background.copy(alpha = 0.98f)),
    ) {
        // Subtle 1.5dp hairline divider with live accent playback progress trace
        Box(
            Modifier.fillMaxWidth()
                .height(1.5.dp)
                .drawBehind {
                    val dur = readDur()
                    val fraction = if (dur > 0L) (readPos().toFloat() / dur).coerceIn(0f, 1f) else 0f
                    drawRect(c.line)
                    if (fraction > 0f) {
                        drawRect(c.accent, size = Size(size.width * fraction, size.height))
                    }
                },
        )
        Row(
            Modifier.fillMaxWidth()
                .heightIn(min = 58.dp)
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val openShape = RoundedCornerShape(8.dp)
            Row(
                Modifier.weight(1f)
                    .heightIn(min = 50.dp)
                    .then(if (openAnchor != null) Modifier.focusAnchor(openAnchor) else Modifier.focusRequester(openFocus))
                    .focusProperties {
                        if (song != null) right = if (showPrev) prevBtnFocus else playBtnFocus
                        if (navRequester != null) down = navRequester
                    }
                    .auraFocus(shape = openShape, scale = 1f, ring = c.focus)
                    .clip(openShape)
                    .semantics { contentDescription = if (song == null) "搜索音乐" else "打开正在播放" }
                    .tvClickable(onClick = onOpen, role = Role.Button)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(40.dp)) {
                    CoverArt(
                        song = song,
                        modifier = Modifier.size(40.dp),
                        radius = 5.dp,
                        sampleSize = 128,
                        artwork = effectivePlaybackArtwork(song),
                        fallbackArtwork = fallbackPlaybackArtwork(song),
                    )
                    Box(Modifier.matchParentSize().border(1.dp, c.rim, coverShape))
                }
                Spacer(Modifier.width(10.dp))
                Column(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        song?.title ?: "此刻，适合听点什么？",
                        color = c.foreground,
                        fontFamily = FontFamily.SansSerif,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val subtitle = when {
                        song == null -> if (inTouchMode) "点此搜索歌曲、歌手或歌单" else "按确定搜索歌曲、歌手或歌单"
                        playbackMessage.isNotBlank() -> playbackMessage
                        showLyric && activeLyric.isNotBlank() -> activeLyric
                        else -> song.artist.ifBlank { "未知歌手" }
                    }
                    Text(
                        subtitle,
                        color = if (playbackMessage.isNotBlank()) c.accent else c.muted,
                        fontFamily = FontFamily.SansSerif,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (showPrev) {
                Box(
                    Modifier.size(44.dp)
                        .focusRequester(prevBtnFocus)
                        .focusProperties {
                            left = openFocus
                            right = playBtnFocus
                            if (navRequester != null) down = navRequester
                        }
                        .auraFocus(shape = CircleShape, scale = 1f, ring = c.focus)
                        .clip(CircleShape)
                        .semantics(mergeDescendants = true) { contentDescription = "上一首" }
                        .tvClickable(onClick = onPrevious, role = Role.Button),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph("prev", Modifier.size(19.dp), c.foreground.copy(alpha = 0.86f))
                }
            }

            if (song != null) {
                Box(
                    Modifier.size(44.dp)
                        .focusRequester(playBtnFocus)
                        .focusProperties {
                            left = if (showPrev) prevBtnFocus else openFocus
                            right = when {
                                showNext -> nextBtnFocus
                                showQueueBtn -> queueBtnFocus
                                else -> FocusRequester.Cancel
                            }
                            if (navRequester != null) down = navRequester
                        }
                        .auraFocus(shape = CircleShape, scale = 1f, ring = c.focus)
                        .clip(CircleShape)
                        .background(c.lift)
                        .semantics(mergeDescendants = true) {
                            contentDescription = if (playing) "暂停" else "播放"
                        }
                        .tvClickable(onClick = onTogglePlay, role = Role.Button),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph(
                        if (playing) "pause" else "play",
                        Modifier.size(18.dp),
                        c.foreground,
                    )
                }
            }

            if (showNext) {
                Box(
                    Modifier.size(44.dp)
                        .focusRequester(nextBtnFocus)
                        .focusProperties {
                            left = playBtnFocus
                            right = if (showQueueBtn) queueBtnFocus else FocusRequester.Cancel
                            if (navRequester != null) down = navRequester
                        }
                        .auraFocus(shape = CircleShape, scale = 1f, ring = c.focus)
                        .clip(CircleShape)
                        .semantics(mergeDescendants = true) { contentDescription = "下一首" }
                        .tvClickable(onClick = onNext, role = Role.Button),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph("next", Modifier.size(19.dp), c.foreground.copy(alpha = 0.86f))
                }
            }

            if (showQueueBtn) {
                Box(
                    Modifier.size(44.dp)
                        .focusRequester(queueBtnFocus)
                        .focusProperties {
                            left = if (showNext) nextBtnFocus else playBtnFocus
                            right = FocusRequester.Cancel
                            if (navRequester != null) down = navRequester
                        }
                        .auraFocus(shape = CircleShape, scale = 1f, ring = c.focus)
                        .clip(CircleShape)
                        .semantics(mergeDescendants = true) { contentDescription = "播放列表" }
                        .tvClickable(onClick = onOpenQueue, role = Role.Button),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph("queue", Modifier.size(19.dp), c.foreground.copy(alpha = 0.84f))
                }
            }
        }
    }
}

/**
 * Room 06.3 `.dock` bottom navigation bar for portrait handsets:
 * clean top hairline divider, 5 equal-width text+icon tabs, and a crisp `2.dp` warm-gold bottom
 * underline on the active tab (instead of a heavy filled pill).
 */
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
            .background(c.background.copy(alpha = 0.99f)),
    ) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        Row(
            Modifier.fillMaxWidth()
                .height(54.dp)
                .padding(horizontal = 6.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HandsetTabs.forEachIndexed { index, tab ->
                val isSelected = currentPage == tab.id
                val tabShape = RoundedCornerShape(8.dp)
                val tabRequester = requesterMap[tab.id]
                val prevRequester = HandsetTabs.getOrNull(index - 1)?.let { requesterMap[it.id] }
                val nextRequester = HandsetTabs.getOrNull(index + 1)?.let { requesterMap[it.id] }
                var rawFocused by remember { mutableStateOf(false) }
                val visualFocused = rememberVisualFocusActive(rawFocused)
                val inkColor = if (isSelected || visualFocused) c.foreground else c.muted.copy(alpha = 0.88f)
                Box(
                    Modifier.weight(1f)
                        .fillMaxHeight()
                        .then(if (tabRequester != null) Modifier.focusRequester(tabRequester) else Modifier)
                        .onFocusChanged { rawFocused = it.isFocused }
                        .focusProperties {
                            left = prevRequester ?: FocusRequester.Cancel
                            right = nextRequester ?: FocusRequester.Cancel
                            if (miniFocus != null) up = miniFocus
                        }
                        .auraFocus(shape = tabShape, scale = 1f, ring = c.focus)
                        .clip(tabShape)
                        .background(if (visualFocused) c.lift else Color.Transparent)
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
                            Modifier.size(17.dp),
                            inkColor,
                        )
                        Text(
                            tab.label,
                            color = inkColor,
                            fontFamily = FontFamily.SansSerif,
                            fontSize = 11.5.sp,
                            fontWeight = if (isSelected || visualFocused) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                    if (isSelected) {
                        Box(
                            Modifier
                                .align(Alignment.BottomCenter)
                                .width(22.dp)
                                .height(2.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(c.accent),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ShellTopNavTab(
    label: String,
    selected: Boolean,
    @Suppress("UNUSED_PARAMETER") previewed: Boolean,
    compact: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    ultraCompact: Boolean = false,
) {
    val c = LocalPrismColors.current
    var rawFocused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(rawFocused)
    val shape = RoundedCornerShape(7.dp)
    val ink = when {
        selected || visualFocused -> c.foreground
        else -> c.muted
    }
    Box(
        modifier = modifier
            .heightIn(
                min = when {
                    ultraCompact -> 32.dp
                    compact -> 36.dp
                    else -> 40.dp
                },
            )
            .onFocusChanged { rawFocused = it.isFocused }
            .auraFocus(shape = shape, scale = 1f, ring = c.focus)
            .clip(shape)
            .background(if (visualFocused) c.lift else Color.Transparent)
            .semantics { this.selected = selected }
            .tvClickable(onClick = onClick, role = Role.Button, focusOnClick = false)
            .padding(
                horizontal = when {
                    ultraCompact -> 4.dp
                    compact -> 8.dp
                    else -> 10.dp
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = ink,
            fontFamily = FontFamily.SansSerif,
            fontSize = when {
                ultraCompact -> 12.5.sp
                compact -> 14.5.sp
                else -> 16.sp
            },
            fontWeight = if (selected || visualFocused) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
        )
        if (selected) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .width(if (ultraCompact) 14.dp else if (compact) 16.dp else 20.dp)
                    .height(2.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(c.accent),
            )
        }
    }
}

@Composable
internal fun ShellTopIconButton(
    icon: String,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    var rawFocused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(rawFocused)
    Box(
        modifier = modifier
            .size(38.dp)
            .onFocusChanged { rawFocused = it.isFocused }
            .auraFocus(shape = CircleShape, scale = 1f, ring = c.focus)
            .clip(CircleShape)
            .background(if (visualFocused) c.lift else Color.Transparent)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .tvClickable(onClick = onClick, role = Role.Button),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(icon, Modifier.size(18.dp), if (visualFocused) c.foreground else c.foreground.copy(alpha = 0.86f))
    }
}

@Composable
internal fun ShellTopRemoteButton(
    icon: String,
    label: String,
    showLabel: Boolean,
    accent: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    connectedCount: Int = 0,
) {
    val c = LocalPrismColors.current
    var rawFocused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(rawFocused)
    val shape = RoundedCornerShape(7.dp)
    val ink = when {
        accent -> c.accent
        visualFocused -> c.foreground
        else -> c.muted
    }
    Row(
        modifier = modifier
            .heightIn(min = 38.dp)
            .onFocusChanged { rawFocused = it.isFocused }
            .auraFocus(shape = shape, scale = 1f, ring = c.focus)
            .clip(shape)
            .background(if (visualFocused) c.lift else Color.Transparent)
            .semantics(mergeDescendants = true) {
                contentDescription = label
                if (accent) selected = true
            }
            .tvClickable(onClick = onClick, role = Role.Button)
            .padding(horizontal = if (showLabel) 10.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (showLabel) 6.dp else 4.dp),
    ) {
        Glyph(icon, Modifier.size(16.dp), ink)
        if (showLabel) {
            Text(
                text = label,
                color = ink,
                fontFamily = FontFamily.SansSerif,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        } else if (connectedCount > 0) {
            Text(
                text = connectedCount.toString(),
                color = ink,
                fontFamily = FontFamily.SansSerif,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

/**
 * Room 06.3 `.mini` edge-docked bottom bar for non-home, non-settings, non-short viewports:
 * - Full-width top hairline (`1.dp`, `c.line`) with subtle live progress trace
 * - Left: cover + title/artist (clicks to Player; `Up` restores page body focus)
 * - Middle: live single-line lyric or playback status (`播放中断` / `队列已播完`)
 * - Right: TV shows Play/Pause + Queue; Touch / Car shows Prev + Play/Pause + Next + Queue with
 *   enlarged touch targets.
 */
@Composable
internal fun MainActivity.ShellMiniPlayerBar(
    song: Song?,
    playing: Boolean,
    statusText: String,
    statusIsError: Boolean,
    progress: () -> Float,
    lyrics: List<LyricLine>,
    lyricPosition: () -> Long,
    showLyric: Boolean,
    shellFocus: PrismShellFocusState,
    hasSearchResults: Boolean,
    searchSuggestionsVisible: Boolean,
    libraryActiveFeed: AccountFeedRoute?,
    pluginActiveFeed: AccountFeedRoute?,
    selectedList: String,
    pageScope: CoroutineScope,
    entryFocus: (String) -> FocusAnchor?,
    onOpenPlayer: () -> Unit,
    onPrevious: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onOpenQueue: () -> Unit,
) {
    if (song == null) return
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val deviceProfile = LocalDeviceProfile.current
    val inTouchMode = rememberInTouchMode()
    val readProgress by rememberUpdatedState(progress)
    val readLyricPos by rememberUpdatedState(lyricPosition)
    val lineIndex by remember(lyrics, showLyric) {
        derivedStateOf(structuralEqualityPolicy()) {
            if (showLyric && lyrics.isNotEmpty()) lyrics.lineIndexAt(readLyricPos()) else -1
        }
    }
    val activeLyric = lyrics.getOrNull(lineIndex)?.text.orEmpty()

    val isNarrow = viewport.isNarrowMiniTransport
    val showFullTransport = (!viewport.isTv || inTouchMode) && !isNarrow
    val isCarWide = !viewport.isTv && !deviceProfile.isHandset && viewport.isExpandedWidth
    val showNextOnly = !viewport.isTv && isNarrow
    val showQueue = !isNarrow

    val controlSize: Dp = when {
        isCarWide -> 56.dp
        !viewport.isTv || inTouchMode -> 48.dp
        else -> 40.dp
    }
    val controlIconSize: Dp = when {
        isCarWide -> 23.dp
        !viewport.isTv || inTouchMode -> 21.dp
        else -> 19.dp
    }

    val prevFocus = remember { FocusRequester() }
    val playFocus = remember { FocusRequester() }
    val nextFocus = remember { FocusRequester() }
    val queueFocus = remember { FocusRequester() }
    var titleFocused by remember { mutableStateOf(false) }
    val titleVisualFocused = rememberVisualFocusActive(titleFocused)

    fun restoreBodyFocus(): Boolean {
        val handled = when {
            page == "search" && !searchSuggestionsVisible -> {
                val memory = shellFocus.searchFocusMemory.value
                if (memory == null) false else {
                    shellFocus.searchNavigationScope.coroutineContext.cancelChildren()
                    shellFocus.searchNavigationScope.launch {
                        val (requester, index, _) = memory
                        if (!requester.requestAfterScroll { shellFocus.searchListState.scrollToItem(index) } &&
                            !shellFocus.searchResultsFocus.requestIfAttached()
                        ) {
                            shellFocus.searchInputFocus.requestIfAttached()
                        }
                    }
                    true
                }
            }
            page == "discover" && (browseItem != null || discoverySession.chartSelection != null) -> {
                val detailList = if (browseItem != null) shellFocus.browseSongListState else shellFocus.chartSongListState
                val memory = shellFocus.detailFocusMemory.value
                if (memory == null) false else {
                    pageScope.launch {
                        val (requester, row) = memory
                        if (!requester.requestAfterScroll { detailList.scrollToItem(row) } &&
                            !shellFocus.detailHeaderFocus.requestIfAttached()
                        ) {
                            shellFocus.focusActiveTab(page)
                        }
                    }
                    true
                }
            }
            page == "discover" -> {
                val memory = shellFocus.discoverFocusMemory.value
                if (memory == null) false else {
                    pageScope.launch {
                        val (requester, row) = memory
                        runCatching { shellFocus.activeDiscoverList.scrollToItem(row) }
                        repeat(4) { withFrameNanos { } }
                        if (!runCatching { requester.requestFocus() }.getOrDefault(false) &&
                            !shellFocus.discoverEntryFocus.requestIfAttached()
                        ) {
                            shellFocus.focusActiveTab(page)
                        }
                    }
                    true
                }
            }
            page == "library" && libraryActiveFeed != null -> {
                val memory = shellFocus.accountFeedFocusMemory.value
                if (memory == null) false else {
                    pageScope.launch {
                        val (requester, row) = memory
                        if (!requester.requestAfterScroll { shellFocus.accountFeedListState.scrollToItem(row) } &&
                            !shellFocus.accountFeedEntryFocus.requestIfAttached()
                        ) {
                            shellFocus.focusActiveTab(page)
                        }
                    }
                    true
                }
            }
            page == "library" && selectedList == "cloud" -> {
                val memory = shellFocus.libraryCloudFocusMemory.value
                if (memory == null) false else {
                    pageScope.launch {
                        val (requester, row) = memory
                        if (!requester.requestAfterScroll { shellFocus.libraryCloudListState.scrollToItem(row) } &&
                            !shellFocus.libraryContentFocus.requestIfAttached() &&
                            !shellFocus.libraryEmptyFocus.requestIfAttached()
                        ) {
                            shellFocus.focusActiveTab(page)
                        }
                    }
                    true
                }
            }
            page == "plugins" && pluginActiveFeed != null -> {
                val memory = shellFocus.accountFeedFocusMemory.value
                if (memory == null) false else {
                    pageScope.launch {
                        val (requester, row) = memory
                        if (!requester.requestAfterScroll { shellFocus.accountFeedListState.scrollToItem(row) } &&
                            !shellFocus.accountFeedEntryFocus.requestIfAttached()
                        ) {
                            shellFocus.focusActiveTab(page)
                        }
                    }
                    true
                }
            }
            else -> false
        }
        if (handled) return true
        val mem = shellFocus.bodyFocusMemory.value
        if (mem != null && runCatching { mem.requestFocus() }.getOrDefault(false)) return true
        val fallback = if (page == "search" && hasSearchResults) shellFocus.searchResultsFocus else entryFocus(page)
        return fallback?.requestIfAttached() == true
    }

    val upRoute = Modifier.onPreviewKeyEvent { event ->
        if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp) {
            restoreBodyFocus()
        } else {
            false
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .drawBehind {
                    drawRect(c.line)
                    val fraction = readProgress().coerceIn(0f, 1f)
                    if (fraction > 0f) {
                        drawRect(c.accent, size = Size(size.width * fraction, size.height))
                    }
                },
        )
        Spacer(Modifier.height(if (isCarWide) 4.dp else 8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (isCarWide) 6.dp else 8.dp),
        ) {
            val coverShape = RoundedCornerShape(5.dp)
            val titleShape = RoundedCornerShape(7.dp)
            val titleModifier = if (isNarrow) {
                Modifier.weight(1f)
            } else {
                Modifier.widthIn(min = 160.dp, max = (viewport.pageBodyWidth * 0.38f).coerceAtLeast(180.dp))
            }
            Row(
                modifier = titleModifier
                    .heightIn(min = 44.dp)
                    .focusAnchor(shellFocus.miniAnchor)
                    .onFocusChanged { titleFocused = it.isFocused }
                    .focusProperties {
                        left = FocusRequester.Cancel
                        right = if (showFullTransport) prevFocus else playFocus
                    }
                    .then(upRoute)
                    .auraFocus(shape = titleShape, scale = 1f, ring = c.focus)
                    .clip(titleShape)
                    .background(if (titleVisualFocused) c.lift else Color.Transparent)
                    .semantics { contentDescription = "打开正在播放 · ${song.title}" }
                    .tvClickable(onClick = onOpenPlayer, role = Role.Button)
                    .padding(horizontal = 4.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(Modifier.size(40.dp)) {
                    CoverArt(
                        song = song,
                        modifier = Modifier.size(40.dp),
                        radius = 5.dp,
                        sampleSize = 128,
                        artwork = effectivePlaybackArtwork(song),
                        fallbackArtwork = fallbackPlaybackArtwork(song),
                    )
                    Box(Modifier.matchParentSize().border(1.dp, c.rim, coverShape))
                }
                Column(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = song.title,
                        color = c.foreground,
                        fontFamily = FontFamily.SansSerif,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.focusedMarquee(titleVisualFocused),
                    )
                    Text(
                        text = if (isNarrow && statusText.isNotBlank()) statusText else song.artist.ifBlank { "未知歌手" },
                        color = if (isNarrow && statusIsError) c.danger else c.muted,
                        fontFamily = FontFamily.SansSerif,
                        fontSize = if (isNarrow && statusIsError) 14.sp else 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (!isNarrow) {
                val centerLabel = when {
                    statusText.isNotBlank() -> statusText
                    showLyric && playing && activeLyric.isNotBlank() -> activeLyric
                    else -> ""
                }
                val centerTint = when {
                    statusIsError -> c.danger
                    statusText.isNotBlank() -> c.accent
                    else -> c.muted
                }
                Text(
                    text = centerLabel,
                    color = centerTint,
                    fontFamily = FontFamily.SansSerif,
                    fontSize = if (statusIsError) 14.sp else 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 12.dp),
                )
            }

            if (showFullTransport) {
                ShellMiniControlButton(
                    icon = "prev",
                    description = "上一首",
                    size = controlSize,
                    iconSize = controlIconSize,
                    filled = false,
                    onClick = onPrevious,
                    modifier = Modifier
                        .focusRequester(prevFocus)
                        .focusProperties {
                            left = shellFocus.miniFocus
                            right = playFocus
                        }
                        .then(upRoute),
                )
            }

            ShellMiniControlButton(
                icon = if (playing) "pause" else "play",
                description = if (playing) "暂停" else "播放",
                size = controlSize,
                iconSize = controlIconSize,
                filled = true,
                onClick = onTogglePlay,
                modifier = Modifier
                    .focusRequester(playFocus)
                    .focusProperties {
                        left = if (showFullTransport) prevFocus else shellFocus.miniFocus
                        right = when {
                            showFullTransport || showNextOnly -> nextFocus
                            showQueue -> queueFocus
                            else -> FocusRequester.Cancel
                        }
                    }
                    .then(upRoute),
            )

            if (showFullTransport || showNextOnly) {
                ShellMiniControlButton(
                    icon = "next",
                    description = "下一首",
                    size = controlSize,
                    iconSize = controlIconSize,
                    filled = false,
                    onClick = onNext,
                    modifier = Modifier
                        .focusRequester(nextFocus)
                        .focusProperties {
                            left = playFocus
                            right = if (showQueue) queueFocus else FocusRequester.Cancel
                        }
                        .then(upRoute),
                )
            }

            if (showQueue) {
                ShellMiniControlButton(
                    icon = "queue",
                    description = "播放队列",
                    size = controlSize,
                    iconSize = controlIconSize,
                    filled = false,
                    onClick = onOpenQueue,
                    modifier = Modifier
                        .focusRequester(queueFocus)
                        .focusProperties {
                            left = if (showFullTransport || showNextOnly) nextFocus else playFocus
                            right = FocusRequester.Cancel
                        }
                        .then(upRoute),
                )
            }
        }
    }
}

@Composable
private fun ShellMiniControlButton(
    icon: String,
    description: String,
    size: Dp,
    iconSize: Dp,
    filled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    var rawFocused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(rawFocused)
    Box(
        modifier = modifier
            .size(size)
            .onFocusChanged { rawFocused = it.isFocused }
            .auraFocus(shape = CircleShape, scale = 1f, ring = c.focus)
            .clip(CircleShape)
            .background(
                when {
                    filled -> c.lift
                    visualFocused -> c.lift
                    else -> Color.Transparent
                },
            )
            .semantics(mergeDescendants = true) { contentDescription = description }
            .tvClickable(onClick = onClick, role = Role.Button),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(
            kind = icon,
            modifier = Modifier.size(iconSize),
            color = if (filled || visualFocused) c.foreground else c.foreground.copy(alpha = 0.86f),
        )
    }
}
