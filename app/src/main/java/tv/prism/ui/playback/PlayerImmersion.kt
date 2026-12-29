package tv.prism.ui.playback

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import tv.prism.library.Song
import tv.prism.lyrics.LyricLine
import tv.prism.lyrics.LyricStatus
import tv.prism.playback.PlaybackPhase
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.AuraOrbit
import tv.prism.ui.widgets.AuraProgress
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismPrimaryFirstRow
import tv.prism.ui.widgets.decorativeMotionFps
import tv.prism.ui.widgets.pointerTapWithPress
import tv.prism.ui.widgets.rememberAmbience
import tv.prism.ui.widgets.rememberAuraFrameTimeMs
import kotlin.math.PI
import kotlin.math.sin

private val oledShiftOrbit = listOf(
    0.dp to 0.dp,
    3.dp to (-2).dp,
    4.dp to 1.dp,
    2.dp to 4.dp,
    (-2).dp to 4.dp,
    (-4).dp to 1.dp,
    (-3).dp to (-3).dp,
    0.dp to (-4).dp,
)

@Composable
internal fun rememberOledPixelShift(enabled: Boolean, motion: Boolean): Pair<Dp, Dp> {
    var step by remember { mutableIntStateOf(0) }
    LaunchedEffect(enabled) {
        if (!enabled) {
            step = 0
            return@LaunchedEffect
        }
        while (true) {
            delay(60_000L)
            step = (step + 1) % oledShiftOrbit.size
        }
    }
    val target = if (enabled) oledShiftOrbit[step] else (0.dp to 0.dp)
    val duration = if (motion) 3000 else 0
    val x by animateDpAsState(target.first, tween(duration, easing = FastOutSlowInEasing), label = "oled shift x")
    val y by animateDpAsState(target.second, tween(duration, easing = FastOutSlowInEasing), label = "oled shift y")
    return x to y
}

@Composable
internal fun rememberTrackSpotlight(songKey: String?, holdMs: Long): Boolean {
    var trackSpotlight by remember { mutableStateOf(false) }
    var lastSongKey by remember { mutableStateOf(songKey) }
    LaunchedEffect(songKey) {
        trackSpotlight = songKey != null && lastSongKey != null && songKey != lastSongKey
        // A second skip cancels the delay, so commit the new identity before suspending.
        lastSongKey = songKey
        if (trackSpotlight) {
            delay(holdMs)
            trackSpotlight = false
        }
    }
    return trackSpotlight
}

@Composable
internal fun rememberDebouncedPauseHud(
    songKey: String?,
    playing: Boolean,
    phase: PlaybackPhase,
): Pair<Boolean, Pair<String, String>?> {
    val rawPaused = !playing && !phase.loading && !phase.holdControls
    var paused by remember(songKey) { mutableStateOf(false) }
    LaunchedEffect(songKey, rawPaused) {
        if (rawPaused) {
            delay(180) // Absorb transient false-pause frame during Media3 track transition.
            paused = true
        } else {
            paused = false
        }
    }
    var prevPaused by remember(songKey) { mutableStateOf(paused) }
    var stateHud by remember(songKey) { mutableStateOf<Pair<String, String>?>(null) }
    LaunchedEffect(songKey, paused) {
        if (paused != prevPaused) {
            prevPaused = paused
            if (!paused) {
                stateHud = "play" to ""
                delay(800)
                stateHud = null
            } else {
                stateHud = null
            }
        }
    }
    return paused to stateHud
}

internal data class FullVisualStageMetrics(
    val compactStage: Boolean,
    val fontScale: Float,
    val topChromePadding: Dp,
    val topReserve: Dp,
    val bottomDeckPadding: Dp,
    val bottomReserve: Dp,
    val usableHeight: Dp,
)

internal fun computeFullVisualStageMetrics(
    stageHeight: Dp,
    insetTop: Dp,
    insetBottom: Dp,
    touchFirst: Boolean,
    fontScale: Float,
    reserveTopHeader: Boolean,
    showTouchDeck: Boolean = touchFirst,
    barVisible: Boolean = true,
    hasBottomHint: Boolean = false,
): FullVisualStageMetrics {
    val compact = stageHeight < 440.dp
    val effFont = fontScale.coerceAtLeast(1f)
    val topPad = if (compact) 14.dp else 24.dp
    val topReserve = insetTop + when {
        reserveTopHeader -> topPad + (if (touchFirst) 44.dp else 36.dp)
        compact -> 18.dp
        else -> 32.dp
    }
    val bottomDeckPad = if (compact) 14.dp else 24.dp
    val railHitH = if (touchFirst) 32.dp else 20.dp
    val touchHintH = if (showTouchDeck && barVisible && hasBottomHint) (16.dp * effFont + 2.dp) else 0.dp
    val metaTextH = if (touchFirst) {
        if (compact) 38.dp else 46.dp
    } else {
        20.dp * effFont
    }
    val bottomReserve = insetBottom + bottomDeckPad + touchHintH + railHitH + 6.dp + metaTextH + 10.dp
    val usable = (stageHeight - topReserve - bottomReserve).coerceAtLeast(110.dp)
    return FullVisualStageMetrics(
        compactStage = compact,
        fontScale = effFont,
        topChromePadding = topPad,
        topReserve = topReserve,
        bottomDeckPadding = bottomDeckPad,
        bottomReserve = bottomReserve,
        usableHeight = usable,
    )
}

@Composable
private fun ImmersionTouchDeckButton(
    icon: String,
    label: String,
    primary: Boolean = false,
    compact: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val c = LocalPrismColors.current
    val currentOnClick by rememberUpdatedState(onClick)
    val size = when {
        compact && primary -> 38.dp
        compact -> 34.dp
        primary -> 46.dp
        else -> 40.dp
    }
    val iconSize = when {
        compact && primary -> 15.dp
        compact -> 14.dp
        primary -> 18.dp
        else -> 16.dp
    }
    Box(
        Modifier.size(size)
            .focusProperties { canFocus = false }
            .clip(CircleShape)
            .background(if (primary) c.accent.copy(alpha = .18f) else c.panel.copy(alpha = .62f))
            .border(1.dp, c.accent.copy(alpha = if (primary) .55f else .24f), CircleShape)
            .then(
                if (enabled) {
                    Modifier.pointerHoverIcon(PointerIcon.Hand)
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            contentDescription = label
                            onClick(label = label) { currentOnClick(); true }
                        }
                        .pointerTapWithPress { currentOnClick() }
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        val glyphColor = if (primary) c.accent else c.foreground.copy(alpha = .88f)
        if (icon == "refresh") {
            Glyph("refresh", Modifier.size(iconSize + 2.dp), glyphColor)
        } else {
            Glyph(icon, Modifier.size(iconSize), glyphColor)
        }
    }
}

@Composable
internal fun ImmersionTopRightControls(
    paused: Boolean,
    resuming: Boolean,
    touchFirst: Boolean,
    motion: Boolean,
    onPlay: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    inTouchMode: Boolean = rememberInTouchMode(),
) {
    ImmersionPausedBadge(
        paused = paused,
        resuming = resuming,
        touchFirst = touchFirst,
        motion = motion,
        onPlay = onPlay,
        modifier = modifier,
        compact = compact,
        inTouchMode = inTouchMode,
    )
}
@Composable
internal fun BoxScope.ImmersionBottomDeck(
    songKey: String?,
    clock: State<Long>,
    duration: Long,
    paused: Boolean,
    phase: PlaybackPhase,
    level: Int,
    barVisible: Boolean,
    motion: Boolean,
    touchFirst: Boolean,
    canSeek: Boolean,
    bottomHint: String,
    hasBarMessage: Boolean,
    bottomChromeInsets: Modifier,
    onSeek: (Long) -> Unit,
    onInteraction: () -> Unit,
    onScrubPreview: (Long?) -> Unit,
    onScrubDragging: (Boolean) -> Unit,
    onPlay: (() -> Unit)? = null,
    onPrevious: (() -> Unit)? = null,
    onNext: (() -> Unit)? = null,
    horizontalPadding: Dp = 32.dp,
    bottomPadding: Dp = 24.dp,
    enterAlpha: () -> Float = { 1f },
    labelPrefix: String = "immersion",
) {
    val c = LocalPrismColors.current
    val failed = phase == PlaybackPhase.Failed
    val liveActive = barVisible && level == 0 && !paused && phase == PlaybackPhase.Ready
    val railAlpha by animateFloatAsState(
        if (level > 1) 0f else 1f,
        tween(if (motion) 420 else 0, easing = FastOutSlowInEasing),
        label = "$labelPrefix rail alpha",
    )
    val metaAlpha by animateFloatAsState(
        if (level > 0) 0f else 1f,
        tween(if (motion) 300 else 0, easing = FastOutSlowInEasing),
        label = "$labelPrefix meta alpha",
    )
    val barHeight by animateDpAsState(
        if (barVisible) 3.dp else 2.dp,
        tween(if (motion) 240 else 0),
        label = "$labelPrefix bar height",
    )
    val currentBarVisible by rememberUpdatedState(barVisible)
    val currentCanSeek by rememberUpdatedState(canSeek)
    val currentDuration by rememberUpdatedState(duration)
    val currentOnSeek by rememberUpdatedState(onSeek)
    val currentOnInteraction by rememberUpdatedState(onInteraction)
    val currentOnScrubPreview by rememberUpdatedState(onScrubPreview)
    val currentOnScrubDragging by rememberUpdatedState(onScrubDragging)
    val showTouchDeck = touchFirst && onPlay != null
    val compactDeck = bottomPadding < 20.dp
    val deckButtonsAlpha by animateFloatAsState(
        if (barVisible && level == 0) 1f else 0f,
        tween(if (motion) 260 else 0, easing = FastOutSlowInEasing),
        label = "$labelPrefix touch deck alpha",
    )
    Column(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .then(bottomChromeInsets)
            .padding(start = horizontalPadding, end = horizontalPadding, bottom = bottomPadding)
            .graphicsLayer { alpha = railAlpha * enterAlpha() },
    ) {
        if (showTouchDeck && barVisible && bottomHint.isNotBlank()) {
            Text(
                bottomHint,
                color = when {
                    hasBarMessage && failed -> playerAlertTextColor(c)
                    hasBarMessage -> c.accent
                    else -> c.muted.copy(alpha = .78f)
                },
                fontSize = 11.sp,
                letterSpacing = 1.1.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp).graphicsLayer { alpha = metaAlpha },
            )
        }
        if (duration >= 0) Box(
            Modifier.fillMaxWidth().height(if (touchFirst) 32.dp else 20.dp)
                .then(if (barVisible && canSeek) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
                .seekRailPointerInput(
                    key1 = songKey,
                    key2 = labelPrefix,
                    canScrub = { currentBarVisible && currentCanSeek },
                    durationMs = { currentDuration },
                    onTapWhenDisabled = { currentOnInteraction() },
                    onPreview = { currentOnScrubPreview(it) },
                    onDraggingChange = { currentOnScrubDragging(it) },
                    onInteraction = { currentOnInteraction() },
                    onCommitSeek = { currentOnSeek(it) },
                ),
            contentAlignment = Alignment.Center,
        ) {
            AuraProgress(
                progress = { if (duration > 0) (clock.value.toFloat() / duration).coerceIn(0f, 1f) else 0f },
                height = barHeight,
            )
        }
        if (showTouchDeck) {
            Box(
                Modifier.fillMaxWidth().padding(top = if (compactDeck) 4.dp else 6.dp).graphicsLayer { alpha = metaAlpha },
            ) {
                Box(Modifier.align(Alignment.CenterStart)) {
                    ClockText(clock, duration, forward = true)
                }
                Row(
                    Modifier.align(Alignment.Center).graphicsLayer { alpha = deckButtonsAlpha },
                    horizontalArrangement = Arrangement.spacedBy(if (compactDeck) 12.dp else 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val buttonsInteractive = barVisible && level == 0
                    if (onPrevious != null) {
                        ImmersionTouchDeckButton(
                            icon = "prev",
                            label = "上一首",
                            compact = compactDeck,
                            enabled = buttonsInteractive,
                        ) {
                            currentOnInteraction()
                            onPrevious()
                        }
                    }
                    ImmersionTouchDeckButton(
                        icon = when {
                            failed -> "refresh"
                            paused -> "play"
                            else -> "pause"
                        },
                        label = when {
                            failed -> "重试"
                            paused -> "播放"
                            else -> "暂停"
                        },
                        primary = true,
                        compact = compactDeck,
                        enabled = buttonsInteractive,
                    ) {
                        currentOnInteraction()
                        onPlay?.invoke()
                    }
                    if (onNext != null) {
                        ImmersionTouchDeckButton(
                            icon = "next",
                            label = "下一首",
                            compact = compactDeck,
                            enabled = buttonsInteractive,
                        ) {
                            currentOnInteraction()
                            onNext()
                        }
                    }
                }
                Box(Modifier.align(Alignment.CenterEnd)) {
                    ClockText(clock, duration, forward = false, liveActive = liveActive)
                }
            }
        } else {
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp).graphicsLayer { alpha = metaAlpha },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (failed) {
                        Glyph("refresh", Modifier.size(13.dp), playerAlertTextColor(c))
                    } else {
                        Glyph(if (paused) "pause" else "play", Modifier.size(11.dp), c.accent.copy(alpha = .85f))
                    }
                    ClockText(clock, duration, forward = true)
                }
                Text(
                    if (barVisible) bottomHint else "",
                    color = when {
                        hasBarMessage && failed -> playerAlertTextColor(c)
                        hasBarMessage -> c.accent
                        else -> c.muted.copy(alpha = .75f)
                    },
                    fontSize = 11.sp,
                    letterSpacing = 1.1.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                )
                ClockText(clock, duration, forward = false, liveActive = liveActive)
            }
        }
    }
}

/**
 * Shared centered track-skip glass pill for [Immersion] and [AmbientGallery].
 * Pause and resume indicators stay in the top-right corner so they never occlude center lyrics.
 */
@Composable
internal fun BoxScope.ImmersionCenterHudOverlay(
    skipHud: Pair<String, String>?,
    paused: Boolean,
    motion: Boolean,
    onPlay: () -> Unit,
) {
    var lastHud by remember { mutableStateOf<Pair<String, String>?>(null) }
    if (skipHud != null) lastHud = skipHud
    AnimatedVisibility(
        visible = skipHud != null,
        enter = fadeIn(tween(if (motion) 160 else 0)) + scaleIn(tween(if (motion) 180 else 0), initialScale = .92f),
        exit = fadeOut(tween(if (motion) 220 else 0)) + scaleOut(tween(if (motion) 200 else 0), targetScale = .96f),
        modifier = Modifier.align(Alignment.Center),
    ) {
        val shown = skipHud ?: lastHud ?: return@AnimatedVisibility
        PlaybackCenterHud(
            icon = shown.first,
            label = shown.second,
            contentDescription = if (shown.second.isBlank()) (if (paused) "播放" else "暂停") else null,
            onClick = onPlay,
        )
    }
}

@Composable
internal fun ImmersionPausedBadge(
    paused: Boolean,
    resuming: Boolean = false,
    touchFirst: Boolean,
    motion: Boolean,
    onPlay: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    inTouchMode: Boolean = rememberInTouchMode(),
) {
    val c = LocalPrismColors.current
    val currentOnPlay by rememberUpdatedState(onPlay)
    var lastPausedMode by remember { mutableStateOf(true) }
    if (paused) lastPausedMode = true else if (resuming) lastPausedMode = false
    AnimatedVisibility(
        visible = paused || resuming,
        enter = fadeIn(tween(if (motion) 160 else 0)),
        exit = fadeOut(tween(if (motion) 200 else 0)),
        modifier = modifier,
    ) {
        if (paused || (lastPausedMode && !resuming)) {
            val pillShape = RoundedCornerShape(999.dp)
            Row(
                Modifier.clip(pillShape)
                    .background(c.panel.copy(alpha = .78f))
                    .border(1.dp, c.accent.copy(alpha = .42f), pillShape)
                    .focusProperties { canFocus = false }
                    .pointerHoverIcon(PointerIcon.Hand)
                    .semantics(mergeDescendants = true) {
                        role = Role.Button
                        contentDescription = "播放"
                        onClick(label = "播放") { currentOnPlay(); true }
                    }
                    .pointerTapWithPress { currentOnPlay() }
                    .padding(horizontal = if (compact) 10.dp else 13.dp, vertical = if (compact) 5.dp else 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 7.dp),
            ) {
                Glyph(if (compact) "play" else "pause", Modifier.size(if (compact) 11.dp else 12.dp), c.accent)
                Text(
                    when {
                        compact -> "已暂停"
                        inTouchMode -> "已暂停 · 轻点继续"
                        else -> "已暂停 · 按确定继续"
                    },
                    color = c.accent,
                    fontSize = if (compact) 11.5.sp else 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }
        } else {
            Box(
                Modifier.size(34.dp)
                    .clip(CircleShape)
                    .background(c.panel.copy(alpha = .78f))
                    .border(1.dp, c.accent.copy(alpha = .42f), CircleShape)
                    .focusProperties { canFocus = false }
                    .pointerHoverIcon(PointerIcon.Hand)
                    .semantics(mergeDescendants = true) {
                        role = Role.Button
                        contentDescription = "暂停"
                        onClick(label = "暂停") { currentOnPlay(); true }
                    }
                    .pointerTapWithPress { currentOnPlay() },
                contentAlignment = Alignment.Center,
            ) {
                Glyph("play", Modifier.size(14.dp), c.accent)
            }
        }
    }
}

internal fun immersionBottomHint(
    barMessage: String,
    touchFirst: Boolean,
    canSeek: Boolean,
    hasLyrics: Boolean,
    paused: Boolean,
    plainLyrics: Boolean = false,
): String = when {
    barMessage.isNotEmpty() -> barMessage
    plainLyrics && touchFirst -> "滑动阅读歌词 · 左上角退出沉浸"
    plainLyrics -> "确定${if (paused) "播放" else "暂停"} · ↑ ↓ 浏览歌词 · 返回退出沉浸"
    touchFirst -> when {
        canSeek && hasLyrics -> "滑动或点按歌词跳转 · 左上角退出沉浸"
        canSeek -> "点按或拖动进度条跳转 · 左上角退出沉浸"
        else -> "轻点唤醒 · 左上角退出沉浸"
    }
    canSeek -> "确定${if (paused) "播放" else "暂停"} · ↑ ↓ 切歌 · ← → 调进度"
    else -> "确定${if (paused) "播放" else "暂停"} · ↑ ↓ 切歌 · 返回退出沉浸"
}

@Composable
internal fun Immersion(
    song: Song?, lyrics: List<LyricLine>, lyricStatus: LyricStatus, showLyricPane: Boolean,
    clock: State<Long>, lyricClock: State<Long>, duration: Long,
    active: Int, sizes: LyricSizes, subLyrics: Boolean, playing: Boolean, phase: PlaybackPhase,
    level: Int, barVisible: Boolean, motion: Boolean, focus: FocusRequester, onPlay: () -> Unit,
    onInteraction: () -> Unit, seekHint: String, message: String,
    canSeek: Boolean = false, onSeek: (Long) -> Unit = {},
    onSeekLine: (Long) -> Unit = onSeek,
    onScrubPreview: (Long?) -> Unit = {},
    onScrubDragging: (Boolean) -> Unit = {},
    externalSeekVersion: Int = 0,
    skipHud: Pair<String, String>? = null,
    oledPixelShift: Boolean = true,
    onExit: () -> Unit = {},
    showQuietBack: Boolean = false,
    lyricOffsetMs: Long = 0L,
    onSeekUnavailable: () -> Unit = {},
    onBrowseActivity: () -> Unit = {},
    onPrevious: (() -> Unit)? = null,
    onNext: (() -> Unit)? = null,
    touchUi: Boolean? = null,
    plainReader: LazyListState? = null,
    externalScrollTick: Int = 0,
    streamTitle: String = "",
) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val viewport = LocalPrismViewport.current
    val deviceProfile = LocalDeviceProfile.current
    val touchFirst = touchUi ?: deviceProfile.touchFirst
    val inTouchMode = touchUi ?: rememberInTouchMode()
    val isTv = deviceProfile.isTv
    val safeInsets = if (!isTv) WindowInsets.systemBars.union(WindowInsets.displayCutout) else null
    val topChromeInsets = if (safeInsets != null) {
        Modifier.windowInsetsPadding(safeInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
    } else Modifier
    val bottomChromeInsets = if (safeInsets != null) {
        Modifier.windowInsetsPadding(safeInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
    } else Modifier
    val isLight = c.background.luminance() > .5f
    val (shiftX, shiftY) = rememberOledPixelShift(oledPixelShift, motion)
    val showLyricNote = !showLyricPane && (streamTitle.isNotBlank() || lyricStatus != LyricStatus.Loading)
    // Gently spotlight the top-left track title for 3s when a new track starts in dimmed immersion.
    val trackSpotlight = rememberTrackSpotlight(song?.key, holdMs = 3_000L)
    val identityAlpha by animateFloatAsState(
        if (level > 1 && !trackSpotlight) .38f else 1f,
        tween(if (motion) 900 else 0),
        label = "immersion identity",
    )
    val enter = remember { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(Unit) { if (motion) enter.animateTo(1f, tween(820, easing = LinearEasing)) }
    fun beat(from: Float, to: Float) =
        ((enter.value - from) / (to - from)).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }

    val (paused, stateHud) = rememberDebouncedPauseHud(song?.key, playing, phase)
    val transportPaused = paused || (!playing && phase.holdControls)

    /* The light *is* the cover: three clamped radials plus a vignette, on from the first frame
       whether or not the lyrics have landed. Nothing about the room waits for the text. */
    val wash = rememberAmbience(song)
    val light = remember(wash, isLight) {
        val base = wash.map {
            val raw = Color(it)
            if (isLight) lerp(raw, c.background, .55f) else dimTo(raw)
        }.ifEmpty {
            if (isLight) listOf(lerp(c.accent, c.background, .62f), lerp(c.accent, Color.White, .65f), lerp(c.accent, c.panel, .55f))
            else listOf(dimTo(c.accent), dimTo(lerp(c.accent, Color.Black, .5f)), dimTo(lerp(c.accent, Color.White, .3f)))
        }
        List(3) { base[it % base.size] }
    }
    val lamp = remember { Animatable(0f) }
    LaunchedEffect(showLyricNote, motion) {
        if (showLyricNote) {
            delay(if (motion) 180 else 0)
            lamp.animateTo(1f, tween(if (motion) 680 else 0, easing = FastOutSlowInEasing))
        } else lamp.animateTo(0f, tween(if (motion) 240 else 0))
    }
    val immersionBreathingActive = showLyricNote && motion && playing && tier != AuraVisualTier.Lite
    val breathFrameMs = rememberAuraFrameTimeMs(active = immersionBreathingActive, targetFps = decorativeMotionFps(tier))

    val density = LocalDensity.current
    val safePad = safeInsets?.asPaddingValues()
    val insetTop = safePad?.calculateTopPadding() ?: 0.dp
    val insetBottom = safePad?.calculateBottomPadding() ?: 0.dp
    val currentOnInteraction by rememberUpdatedState(onInteraction)
    BoxWithConstraints(
        Modifier.fillMaxSize().background(c.background)
            .focusRequester(focus).focusable()
            .pointerInput(Unit) { detectTapGestures { currentOnInteraction() } },
    ) {
        val stageW = maxWidth
        val stageH = maxHeight
        val barMessage = seekHint.ifEmpty { message }
        val bottomHint = immersionBottomHint(
            barMessage = barMessage,
            touchFirst = inTouchMode,
            canSeek = canSeek,
            hasLyrics = lyrics.isNotEmpty(),
            paused = transportPaused,
            plainLyrics = lyrics.firstOrNull()?.isTimed == false,
        )
        val stageMetrics = computeFullVisualStageMetrics(
            stageHeight = stageH,
            insetTop = insetTop,
            insetBottom = insetBottom,
            touchFirst = touchFirst,
            fontScale = density.fontScale,
            reserveTopHeader = !showLyricNote,
            showTouchDeck = touchFirst,
            barVisible = barVisible,
            hasBottomHint = bottomHint.isNotBlank(),
        )
        val compactStage = stageMetrics.compactStage
        val orbitPad = if (compactStage) 18.dp else 36.dp
        val quietGap = if (compactStage) 8.dp else 14.dp
        val hasTitleBlock = song != null && song.title.isNotBlank()
        val hasArtistLine = hasTitleBlock && song?.artist.orEmpty().let { it.isNotBlank() && it != "未知歌手" }
        val titleLineBudget = if (song != null && song.title.length > 14) 50.dp else 26.dp
        val nonArtBudget = orbitPad + quietGap +
            (if (hasTitleBlock) (titleLineBudget * stageMetrics.fontScale) + quietGap else 0.dp) +
            (if (hasArtistLine) 5.dp + (18.dp * stageMetrics.fontScale) else 0.dp) +
            (28.dp * stageMetrics.fontScale) + 10.dp
        val maxArtByHeight = (stageMetrics.usableHeight - nonArtBudget).coerceAtLeast(56.dp)
        val quietArtSize = minOf(stageW * .27f, stageH * .42f, maxArtByHeight).coerceIn(56.dp, 260.dp)

        // Cache the static ambient backdrop shaders so they aren't re-allocated on frame redraws.
        Spacer(Modifier.fillMaxSize().drawWithCache {
            fun makeGlow(color: Color, alpha: Float, cx: Float, cy: Float, r: Float) =
                Brush.radialGradient(
                    listOf(color.copy(alpha = alpha), color.copy(alpha = alpha * .5f), Color.Transparent),
                    center = Offset(size.width * cx, size.height * cy), radius = size.width * r,
                )
            val glowGain = if (isLight) .52f else 1f
            val base = Brush.radialGradient(
                listOf(light[0].copy(alpha = .45f * glowGain), c.background.copy(alpha = .92f)),
                center = Offset(size.width * .5f, size.height * .5f), radius = size.width * .85f,
            )
            val g0 = makeGlow(light[2], .55f * glowGain, .48f, .06f, .62f)
            val g1 = makeGlow(light[0], .50f * glowGain, .29f, .35f, .46f)
            val g2 = makeGlow(light[1], .38f * glowGain, .71f, .63f, .52f)
            onDrawBehind {
                // Dim the wide room backdrop when QuietBreathingAura is active so the cover's own
                // localized breathing halo glows against a deep dark listening room.
                val roomFade = (1f - .62f * lamp.value).coerceIn(.35f, 1f)
                drawRect(base, alpha = roomFade)
                drawRect(g0, alpha = roomFade)
                drawRect(g1, alpha = roomFade)
                drawRect(g2, alpha = roomFade)
            }
        })
        /* Vignette on the lyric column only: theme-aware so porcelain gets a soft warm paper veil
           instead of a muddy black cloud. */
        Spacer(Modifier.align(Alignment.Center).fillMaxWidth(.86f).fillMaxHeight(.66f).drawWithCache {
            val scrimBase = if (isLight) c.background else Color.Black
            val scrimPeak = if (isLight) .52f else .44f
            val mid = Offset(size.width * .5f, size.height * .5f)
            val vignette = Brush.radialGradient(
                (0..6).map { i ->
                    val t = i / 6f
                    scrimBase.copy(alpha = scrimPeak * (1f - t) * (1f - t))
                },
                center = mid, radius = size.minDimension * .62f,
            )
            onDrawBehind {
                val guard = 1f - .68f * lamp.value
                if (guard > 0.01f) drawRect(vignette, alpha = guard)
            }
        })

        val meta = song?.artist.orEmpty().takeIf { it.isNotBlank() && it != "未知歌手" }.orEmpty()
        val barAlpha by animateFloatAsState(
            if (barVisible) 1f else 0f,
            tween(if (motion) 260 else 0, easing = FastOutSlowInEasing),
            label = "immersion bar alpha",
        )
        Box(Modifier.fillMaxSize().graphicsLayer {
            translationX = shiftX.toPx()
            translationY = shiftY.toPx()
        }) {
            val edgePadX = if (stageW < 460.dp) 16.dp else 32.dp
            if (showLyricNote) {
                val immersionStatus = remember(song?.title, lyricStatus, phase, playing, streamTitle) {
                    resolvePlayerStageStatus(
                        song = song,
                        phase = phase,
                        playing = playing,
                        playbackDetail = "",
                        lyricPending = false,
                        lyricStatus = lyricStatus,
                        includePlaybackMessages = false,
                        streamTitle = streamTitle,
                    )
                }
                val quietBreathing = immersionStatus.isQuietBreathing
                Box(
                    Modifier.fillMaxSize()
                        .padding(top = stageMetrics.topReserve, bottom = stageMetrics.bottomReserve)
                        .graphicsLayer { alpha = lamp.value * identityAlpha },
                    contentAlignment = Alignment.Center,
                ) {
                    if (quietBreathing) {
                        QuietBreathingAura(
                            song = song,
                            active = playing,
                            intensity = lamp.value,
                            modifier = Modifier.size(quietArtSize * 2.25f),
                        )
                    }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            Modifier.size(quietArtSize + orbitPad),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (quietBreathing) {
                                AuraOrbit(
                                    Modifier.fillMaxSize().alpha(if (isLight) .38f else .56f),
                                    active = playing && motion && tier != AuraVisualTier.Lite,
                                )
                            }
                            if (song != null) {
                                CoverPlate(
                                    song,
                                    Modifier.size(quietArtSize).graphicsLayer {
                                        val a = lamp.value
                                        val pulse = if (quietBreathing && immersionBreathingActive) {
                                            val phase = ((breathFrameMs.value % 7_800L) / 1_000f) * (2f * PI.toFloat() / 7.8f)
                                            1f + .018f * sin(phase)
                                        } else 1f
                                        scaleX = (.95f + .05f * a) * pulse
                                        scaleY = (.95f + .05f * a) * pulse
                                    },
                                    playing = playing && !transportPaused && motion,
                                )
                            }
                        }
                        Spacer(Modifier.height(quietGap))
                        if (song != null && song.title.isNotBlank()) {
                            Text(
                                song.title,
                                color = c.foreground.copy(alpha = .92f),
                                fontSize = if (compactStage) 18.sp else 21.sp,
                                fontWeight = FontWeight.Medium,
                                letterSpacing = .3.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(.72f),
                            )
                            if (meta.isNotBlank()) {
                                Spacer(Modifier.height(if (compactStage) 3.dp else 5.dp))
                                Text(
                                    meta,
                                    color = c.muted.copy(alpha = .84f),
                                    fontSize = 13.sp,
                                    letterSpacing = .8.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth(.56f),
                                )
                            }
                            if (!immersionStatus.isEmpty) Spacer(Modifier.height(quietGap))
                        }
                        if (!immersionStatus.isEmpty) {
                            PlayerStageStatusView(
                                status = immersionStatus,
                                playing = playing,
                                centered = true,
                            )
                        }
                    }
                }
            } else if (showLyricPane) {
                RollingLyrics(
                    lyrics, active, lyricStatus, lyricClock,
                    sizes.text, sizes.line, sizes.support, subLyrics,
                    Modifier.align(Alignment.Center)
                        .fillMaxWidth(if (stageW < 480.dp) .86f else .72f)
                        .fillMaxHeight(if (compactStage) .54f else .62f)
                        .graphicsLayer {
                            val e = beat(.16f, 1f)
                            alpha = e
                            translationY = 24.dp.toPx() * (1f - e)
                        },
                    centered = true, fade = .36f,
                    plainReader = plainReader,
                    externalScrollTick = externalScrollTick,
                    canSeek = canSeek && phase != PlaybackPhase.Failed && phase != PlaybackPhase.Finished,
                    chromeVisible = barVisible,
                    lyricOffsetMs = lyricOffsetMs,
                    durationMs = duration,
                    externalSeekVersion = externalSeekVersion,
                    onSeekLine = { target ->
                        onSeekLine(target)
                        onInteraction()
                    },
                    onSeekUnavailable = onSeekUnavailable,
                    onWakeChrome = onInteraction,
                    onBrowseActivity = onBrowseActivity,
                )
            }

            ImmersionBottomDeck(
                songKey = song?.key,
                clock = clock,
                duration = duration,
                paused = transportPaused,
                phase = phase,
                level = level,
                barVisible = barVisible,
                motion = motion,
                touchFirst = touchFirst,
                canSeek = canSeek,
                bottomHint = bottomHint,
                hasBarMessage = barMessage.isNotEmpty(),
                bottomChromeInsets = bottomChromeInsets,
                onSeek = onSeek,
                onInteraction = onInteraction,
                onScrubPreview = onScrubPreview,
                onScrubDragging = onScrubDragging,
                onPlay = onPlay,
                onPrevious = onPrevious,
                onNext = onNext,
                horizontalPadding = edgePadX,
                bottomPadding = stageMetrics.bottomDeckPadding,
                enterAlpha = { beat(.34f, 1f) },
                labelPrefix = "immersion",
            )
            Row(
                Modifier.align(Alignment.TopStart)
                    .fillMaxWidth()
                    .then(topChromeInsets)
                    .padding(start = edgePadX, end = edgePadX, top = stageMetrics.topChromePadding),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Row(
                    Modifier.weight(1f)
                        .graphicsLayer { alpha = identityAlpha * beat(.55f, 1f) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val backHitSize = if (deviceProfile.touchFirst) 48.dp else 44.dp
                    val showBackLabel = stageW >= 460.dp
                    val backSlotWidth = if (showBackLabel) 72.dp else backHitSize
                    if (showQuietBack) {
                        Box(
                            Modifier.widthIn(min = backSlotWidth).height(backHitSize),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            PlayerQuietBackButton(
                                onClick = onExit,
                                enabled = barVisible,
                                showLabel = showBackLabel,
                                modifier = Modifier.graphicsLayer { alpha = barAlpha },
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                    }
                    val titleText = song?.title.orEmpty()
                    PrismPrimaryFirstRow(
                        primary = {
                            Text(
                                titleText,
                                color = c.foreground.copy(alpha = .84f),
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        separator = if (meta.isNotBlank()) {
                            { Box(Modifier.size(3.dp).clip(CircleShape).background(c.foreground.copy(alpha = .28f))) }
                        } else null,
                        secondary = if (meta.isNotBlank()) {
                            { Text(meta, color = c.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        } else null,
                        modifier = Modifier.weight(1f).graphicsLayer { alpha = (1f - lamp.value).coerceIn(0f, 1f) },
                    )
                }
                ImmersionTopRightControls(
                    paused = paused,
                    resuming = stateHud != null && !paused,
                    touchFirst = touchFirst,
                    motion = motion,
                    onPlay = onPlay,
                    compact = stageW < 420.dp || viewport.isCompactWidth,
                    inTouchMode = inTouchMode,
                )
            }
            ImmersionCenterHudOverlay(
                skipHud = skipHud,
                paused = paused,
                motion = motion,
                onPlay = onPlay,
            )
        }
    }
}
