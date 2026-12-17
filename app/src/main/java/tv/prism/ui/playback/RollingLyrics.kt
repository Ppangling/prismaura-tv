package tv.prism.ui.playback

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import tv.prism.clock
import tv.prism.lyrics.LyricCue
import tv.prism.lyrics.LyricDuetRole
import tv.prism.lyrics.LyricLine
import tv.prism.lyrics.LyricStatus
import tv.prism.lyrics.LyricWord
import tv.prism.lyrics.compactFallbackSpeakerLabel
import tv.prism.lyrics.isOverlappingDuetLineActive
import tv.prism.lyrics.lyricCues
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.viewportScrollFade
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt

internal val lyricFontLevels = listOf("小", "标准", "大", "特大")

internal data class LyricSizes(val text: Int, val line: Int, val support: Int)

internal fun lyricSizes(level: String, immersion: Boolean): LyricSizes = when (level) {
    "小" -> if (immersion) LyricSizes(38, 48, 15) else LyricSizes(28, 37, 12)
    "大" -> if (immersion) LyricSizes(68, 84, 22) else LyricSizes(46, 60, 17)
    "特大" -> if (immersion) LyricSizes(80, 98, 24) else LyricSizes(54, 70, 19)
    else -> if (immersion) LyricSizes(54, 68, 19) else LyricSizes(38, 52, 15)
}

private const val LYRIC_GAP_EXIT_MS = 350L
private const val LYRIC_GAP_COLLAPSE_MS = 500L
private const val LYRIC_GAP_LEAD_MS = 200L // Static cue with reduced motion.
private const val LYRIC_GAP_PEAK_SCALE = 1.2f
private const val LYRIC_GAP_BREATH_MIN_SCALE = .85f
private const val LYRIC_GAP_BREATH_MAX_SCALE = 1.12f
private const val LYRIC_GAP_BREATH_HALF_CYCLE_MS = 4000L

private fun lyricGapHandoffStart(gap: LyricCue.Gap, motion: Boolean): Long =
    gap.endMs - if (motion) LYRIC_GAP_COLLAPSE_MS else LYRIC_GAP_LEAD_MS

private fun lyricGapExitStart(gap: LyricCue.Gap, motion: Boolean): Long =
    lyricGapHandoffStart(gap, motion) - if (motion) LYRIC_GAP_EXIT_MS else 0L

private fun smoothGapFraction(fraction: Float): Float {
    val t = fraction.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private fun lyricGapExitProgress(gap: LyricCue.Gap, position: Long): Float =
    ((position - lyricGapExitStart(gap, true)).toFloat() / LYRIC_GAP_EXIT_MS).coerceIn(0f, 1f)

private fun lyricGapFade(exit: Float) = smoothGapFraction((exit - .35f) / .65f)

private fun lyricGapScale(exit: Float): Float =
    if (exit < .35f) LYRIC_GAP_BREATH_MIN_SCALE + (LYRIC_GAP_PEAK_SCALE - LYRIC_GAP_BREATH_MIN_SCALE) *
        smoothGapFraction(exit / .35f)
    else LYRIC_GAP_PEAK_SCALE * (1f - lyricGapFade(exit))

private fun lyricGapBreathScale(gap: LyricCue.Gap, position: Long): Float {
    // End the breath at its small size so the final swell starts without a scale jump.
    val phase = (position - lyricGapExitStart(gap, true)) % (LYRIC_GAP_BREATH_HALF_CYCLE_MS * 2)
    val mix = ((1.0 - cos(phase.toDouble() * PI / LYRIC_GAP_BREATH_HALF_CYCLE_MS)) * .5).toFloat()
    return LYRIC_GAP_BREATH_MIN_SCALE + (LYRIC_GAP_BREATH_MAX_SCALE - LYRIC_GAP_BREATH_MIN_SCALE) * mix
}

private fun lyricGapDotProgress(gap: LyricCue.Gap, dot: Int, position: Long, motion: Boolean): Float {
    val finish = lyricGapExitStart(gap, motion)
    return (((position - gap.timeMs).toFloat() / (finish - gap.timeMs)) * 3f - dot).coerceIn(0f, 1f)
}

internal fun lyricSeekTargetMs(lineTimeMs: Long, lyricOffsetMs: Long, durationMs: Long): Long {
    val adjusted = (lineTimeMs + lyricOffsetMs).coerceAtLeast(0L)
    return if (durationMs > 0L) adjusted.coerceAtMost(durationMs) else adjusted
}

internal fun isSequentialLyricAdvance(
    cues: List<LyricCue>,
    lyrics: List<LyricLine>,
    previous: Int,
    target: Int,
): Boolean {
    if (previous < 0 || target <= previous || target !in cues.indices) return false
    if (target == previous + 1) return true
    val prevTimeMs = (cues[previous] as? LyricCue.Line)?.let { lyrics[it.index].timeMs }
    for (i in (previous + 1) until target) {
        val cue = cues[i]
        val skippable = when (cue) {
            is LyricCue.Gap -> true
            is LyricCue.Line -> {
                val line = lyrics[cue.index]
                line.isBackground || (prevTimeMs != null && line.timeMs == prevTimeMs)
            }
        }
        if (!skippable) return false
    }
    return true
}

@Composable
internal fun RollingLyrics(
    lyrics: List<LyricLine>, active: Int, status: LyricStatus, position: State<Long>,
    textSp: Int, lineSp: Int, supportSp: Int, subLyrics: Boolean,
    modifier: Modifier = Modifier, centered: Boolean = false, fade: Float = .12f,
    animateLoading: Boolean = true,
    canSeek: Boolean = false,
    chromeVisible: Boolean = true,
    lyricOffsetMs: Long = 0L,
    durationMs: Long = 0L,
    externalSeekVersion: Int = 0,
    onSeekLine: ((Long) -> Unit)? = null,
    onSeekUnavailable: (() -> Unit)? = null,
    onWakeChrome: (() -> Unit)? = null,
    onBrowseActivity: (() -> Unit)? = null,
    plainReader: LazyListState? = null,
    externalScrollTick: Int = 0,
) {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    if (lyrics.isEmpty()) {
        Box(modifier, contentAlignment = Alignment.Center) {
            if (status == LyricStatus.Loading) PrismLoadingSkeleton("歌词加载中", motion && animateLoading)
            else Text(status.message.ifBlank { "暂无歌词" }, color = c.muted, fontSize = if (centered) 20.sp else 15.sp,
                textAlign = TextAlign.Center, maxLines = 8, overflow = TextOverflow.Ellipsis)
        }
        return
    }
    if (!lyrics.first().isTimed) {
        val reader = plainReader ?: remember(lyrics) { LazyListState() }
        val wakeChrome by rememberUpdatedState(onWakeChrome)
        val onBrowse by rememberUpdatedState(onBrowseActivity)
        LaunchedEffect(reader) {
            snapshotFlow { reader.isScrollInProgress }.collect { if (it) onBrowse?.invoke() }
        }
        val allowDuetSpatial = !LocalPrismViewport.current.isUltraNarrowWidth
        val defaultAlign = if (centered) TextAlign.Center else TextAlign.Start
        LazyColumn(
            modifier = modifier.focusProperties { canFocus = false }.viewportScrollFade(reader)
                .pointerInput(Unit) { detectTapGestures { wakeChrome?.invoke() } },
            state = reader,
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            contentPadding = PaddingValues(vertical = 8.dp),
        ) {
            itemsIndexed(lyrics) { idx, line ->
                val effectiveRole = if (allowDuetSpatial) line.duetRole else null
                val align = duetTextAlign(effectiveRole, defaultAlign)
                val horiz = duetHorizontalAlignment(effectiveRole, centered)
                val duetWidthFraction = if (effectiveRole == LyricDuetRole.PRIMARY || effectiveRole == LyricDuetRole.SECONDARY) .90f else 1f
                val effectiveLabel = if (allowDuetSpatial) line.speakerLabel else compactFallbackSpeakerLabel(lyrics, idx)
                Column(Modifier.fillMaxWidth(), horizontalAlignment = horiz) {
                    Column(Modifier.fillMaxWidth(duetWidthFraction), horizontalAlignment = horiz) {
                        effectiveLabel?.let { label ->
                            LyricSpeakerCueLabel(label = label, isChorus = line.duetRole == LyricDuetRole.CHORUS, active = true)
                        }
                        Text(line.text, color = c.foreground, fontWeight = FontWeight.Medium,
                            fontSize = textSp.sp, lineHeight = lineSp.sp, textAlign = align, modifier = Modifier.fillMaxWidth())
                        if (subLyrics) line.supportingLines.takeIf { it.isNotEmpty() }?.let { supporting ->
                            Text(supporting.joinToString("\n"), color = c.foreground.copy(alpha = .72f),
                                fontSize = supportSp.sp, lineHeight = (supportSp + 5).sp, textAlign = align,
                                modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                        }
                    }
                }
            }
        }
        return
    }
    val cues = remember(lyrics) { lyricCues(lyrics) }
    val firstLineCueIndex = if (cues.first() is LyricCue.Gap) 1 else 0
    val playingCueIndex by remember(cues, lyrics, position) {
        derivedStateOf(structuralEqualityPolicy()) {
            val now = position.value
            val found = cues.binarySearch { it.timeMs.compareTo(now) }
            var raw = (if (found >= 0) found else -found - 2).coerceAtLeast(0)
            // Binary search on duplicate timestamps can land on any match; advance to the latest
            // cue at <= now so overlapping/duet lines transition monotonically.
            while (raw + 1 < cues.size && cues[raw + 1].timeMs <= now) raw++
            if (cues[raw] is LyricCue.Gap) raw
            else {
                // Background vocals never become the scroll/focus anchor; stay on the preceding main line.
                var main = raw
                while (main > 0) {
                    val cue = cues[main]
                    if (cue is LyricCue.Gap) break
                    if (cue is LyricCue.Line && !lyrics[cue.index].isBackground) break
                    main--
                }
                val resolved = cues[main]
                if (resolved is LyricCue.Line && lyrics[resolved.index].isBackground) 0 else main
            }
        }
    }
    val targetIndex by remember(cues, lyrics, position, motion) {
        derivedStateOf(structuralEqualityPolicy()) {
            val gap = cues[playingCueIndex] as? LyricCue.Gap
            // Let the dots grow and hold in place. Move the lyrics only as they shrink away.
            if (gap != null && position.value >= lyricGapHandoffStart(gap, motion)) playingCueIndex + 1
            else playingCueIndex
        }
    }
    val inGap = cues[playingCueIndex] is LyricCue.Gap
    val atOpening = targetIndex <= firstLineCueIndex
    // New lyrics get their own scroll state instead of inheriting the previous song's index.
    val state = plainReader ?: remember(lyrics) { LazyListState(firstVisibleItemIndex = if (atOpening) 0 else targetIndex) }
    val cut = remember(lyrics) { Animatable(0f) }
    var initialized by remember(lyrics) { mutableStateOf(false) }
    var previousTarget by remember(lyrics) { mutableIntStateOf(targetIndex) }
    var manualBrowse by remember(lyrics) { mutableStateOf(false) }
    var manualBrowseTick by remember(lyrics) { mutableIntStateOf(0) }
    var seenExternalScroll by remember(lyrics) { mutableIntStateOf(externalScrollTick) }
    LaunchedEffect(externalScrollTick) {
        if (externalScrollTick != seenExternalScroll) {
            seenExternalScroll = externalScrollTick
            manualBrowse = true
            manualBrowseTick++
        }
    }
    var userDragging by remember(lyrics) { mutableStateOf(false) }
    var flingCatchDown by remember(lyrics) { mutableStateOf(false) }
    var hoveredLineTimeMs by remember(lyrics) { mutableStateOf<Long?>(null) }
    var smoothCenterNext by remember(lyrics) { mutableStateOf(false) }

    val currentChromeVisible by rememberUpdatedState(chromeVisible)
    val currentManualBrowse by rememberUpdatedState(manualBrowse)
    val currentCanSeek by rememberUpdatedState(canSeek)
    val currentOffsetMs by rememberUpdatedState(lyricOffsetMs)
    val currentDurationMs by rememberUpdatedState(durationMs)
    val currentOnSeekLine by rememberUpdatedState(onSeekLine)
    val currentOnSeekUnavailable by rememberUpdatedState(onSeekUnavailable)
    val currentOnWakeChrome by rememberUpdatedState(onWakeChrome)
    val currentOnBrowseActivity by rememberUpdatedState(onBrowseActivity)

    LaunchedEffect(state) {
        state.interactionSource.interactions.collect { itemInteraction ->
            when (itemInteraction) {
                is DragInteraction.Start -> {
                    userDragging = true
                    manualBrowse = true
                    manualBrowseTick++
                    currentOnBrowseActivity?.invoke()
                }
                is DragInteraction.Stop, is DragInteraction.Cancel -> {
                    userDragging = false
                    manualBrowseTick++
                    currentOnBrowseActivity?.invoke()
                }
            }
        }
    }
    LaunchedEffect(manualBrowse, manualBrowseTick, userDragging) {
        if (!manualBrowse || userDragging) return@LaunchedEffect
        // Wait for any inertial fling to settle without reading state.isScrollInProgress in composition.
        snapshotFlow { state.isScrollInProgress }.first { !it }
        delay(3_500L)
        if (manualBrowse && !userDragging && !state.isScrollInProgress) {
            smoothCenterNext = true
            manualBrowse = false
        }
    }
    var seenExternalSeek by remember(lyrics) { mutableIntStateOf(externalSeekVersion) }
    LaunchedEffect(externalSeekVersion) {
        if (externalSeekVersion == seenExternalSeek) return@LaunchedEffect
        seenExternalSeek = externalSeekVersion
        if (manualBrowse && !userDragging) {
            smoothCenterNext = true
            manualBrowse = false
        }
    }

    val topMarginPx = with(LocalDensity.current) { 14.dp.toPx() }
    var activeWordYCenterPx by remember(lyrics, targetIndex) { mutableStateOf<Float?>(null) }

    val seekAllowed = canSeek && onSeekLine != null
    val directSeekActive = seekAllowed && (chromeVisible || manualBrowse)
    Box(modifier) {
        BoxWithConstraints(
            Modifier.fillMaxSize().clipToBounds()
                .graphicsLayer { alpha = cut.value },
        ) {
            val fadeModifier = if (tv.prism.ui.widgets.LocalAuraVisualTier.current == tv.prism.ui.widgets.AuraVisualTier.Lite || android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) {
                Modifier
            } else if (fade <= .22f) {
                Modifier.viewportScrollFade(
                    listState = state,
                    topFade = (maxHeight * fade).coerceIn(18.dp, 88.dp),
                    bottomFade = (maxHeight * fade).coerceIn(18.dp, 88.dp),
                )
            } else {
                Modifier
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithCache {
                        val fullFadeBrush = Brush.verticalGradient(
                            0f to Color.Transparent, fade to Color.Black, 1f - fade to Color.Black, 1f to Color.Transparent,
                        )
                        val openFadeBrush = Brush.verticalGradient(
                            0f to Color.Black, 1f - fade to Color.Black, 1f to Color.Transparent,
                        )
                        onDrawWithContent {
                            drawContent()
                            val topFade = if (state.firstVisibleItemIndex > 0) fade
                                else (state.firstVisibleItemScrollOffset / size.height.coerceAtLeast(1f)).coerceAtMost(fade)
                            val mask = when {
                                topFade <= 0f -> openFadeBrush
                                topFade >= fade -> fullFadeBrush
                                else -> Brush.verticalGradient(
                                    0f to Color.Transparent, topFade to Color.Black, 1f - fade to Color.Black, 1f to Color.Transparent,
                                )
                            }
                            drawRect(mask, blendMode = BlendMode.DstIn)
                        }
                    }
            }
            LazyColumn(
                state = state,
                // Strictly pointer/touch scrollable only: never join D-Pad focus traversal.
                modifier = Modifier.fillMaxSize()
                    .then(fadeModifier)
                    .focusProperties { canFocus = false }
                    .pointerInput(lyrics) {
                        var lastScrollReportMs = 0L
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                if (event.type == PointerEventType.Press) {
                                    flingCatchDown = currentManualBrowse && !userDragging && state.isScrollInProgress
                                } else if (event.type == PointerEventType.Scroll) {
                                    manualBrowse = true
                                    manualBrowseTick++
                                    val now = SystemClock.uptimeMillis()
                                    if (now - lastScrollReportMs >= 400L) {
                                        lastScrollReportMs = now
                                        currentOnBrowseActivity?.invoke()
                                    }
                                }
                            }
                        }
                    },
                // The start boundary holds the first rows in place until their measured
                // centres pass mid-screen. Bottom padding lets the final row settle there too.
                contentPadding = PaddingValues(top = 8.dp, bottom = maxHeight / 2),
                userScrollEnabled = true,
            ) {
                itemsIndexed(cues, key = { _, cue -> when (cue) {
                    is LyricCue.Line -> "line-${cue.index}"
                    is LyricCue.Gap -> "gap-${cue.endMs}"
                } }) { index, cue ->
                    when (cue) {
                        is LyricCue.Line -> {
                            val rowLine = lyrics[cue.index]
                            val attachedBg = rowLine.isBackground && cue.index > 0
                            val vertPad = if (attachedBg) {
                                PaddingValues(top = 2.dp, bottom = if (centered) 8.dp else 7.dp)
                            } else {
                                PaddingValues(vertical = if (centered) 10.dp else 11.dp)
                            }
                            var rowHovered by remember { mutableStateOf(false) }
                            DisposableEffect(rowLine.timeMs) {
                                onDispose {
                                    if (hoveredLineTimeMs == rowLine.timeMs) hoveredLineTimeMs = null
                                }
                            }
                            val rowTint = if (rowHovered && directSeekActive) {
                                c.foreground.copy(alpha = .07f)
                            } else Color.Transparent
                            Box(
                                Modifier.fillMaxWidth().padding(vertPad)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(rowTint)
                                    .then(if (directSeekActive) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
                                    .pointerInput(rowLine.timeMs) {
                                        awaitPointerEventScope {
                                            while (true) {
                                                val event = awaitPointerEvent(PointerEventPass.Main)
                                                if (event.changes.any { it.type == PointerType.Touch }) continue
                                                when (event.type) {
                                                    PointerEventType.Enter -> {
                                                        rowHovered = true
                                                        hoveredLineTimeMs = rowLine.timeMs
                                                    }
                                                    PointerEventType.Exit -> {
                                                        rowHovered = false
                                                        if (hoveredLineTimeMs == rowLine.timeMs) hoveredLineTimeMs = null
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    .pointerInput(rowLine.timeMs, cue.index) {
                                        var coastingCatch = false
                                        detectTapGestures(
                                            onPress = {
                                                coastingCatch = flingCatchDown
                                            },
                                            onTap = {
                                                if (coastingCatch) {
                                                    coastingCatch = false
                                                    manualBrowse = true
                                                    manualBrowseTick++
                                                    currentOnBrowseActivity?.invoke()
                                                } else if (!currentChromeVisible && !currentManualBrowse) {
                                                    currentOnWakeChrome?.invoke()
                                                } else if (currentCanSeek && currentOnSeekLine != null) {
                                                    hoveredLineTimeMs = null
                                                    smoothCenterNext = true
                                                    // Commit seek before exiting manualBrowse so targetIndex updates
                                                    // in the same frame and never flashes back to the pre-seek line.
                                                    currentOnSeekLine?.invoke(
                                                        lyricSeekTargetMs(rowLine.timeMs, currentOffsetMs, currentDurationMs),
                                                    )
                                                    manualBrowse = false
                                                } else {
                                                    currentOnSeekUnavailable?.invoke()
                                                }
                                            },
                                        )
                                    }
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                RollingLyricRow(
                                    lyrics = lyrics,
                                    line = rowLine,
                                    index = cue.index,
                                    active = active,
                                    position = position,
                                    textSp = textSp,
                                    lineSp = lineSp,
                                    supportSp = supportSp,
                                    subLyrics = subLyrics,
                                    centered = centered,
                                    focusCue = cues[targetIndex],
                                    playingCue = cues[playingCueIndex],
                                    nextLineStartMs = ((cue.index + 1) until lyrics.size)
                                        .firstOrNull { lyrics[it].timeMs > rowLine.timeMs }
                                        ?.let { lyrics[it].timeMs },
                                    browsing = manualBrowse,
                                    onActiveWordCenterY = if (index == targetIndex && !rowLine.isBackground && !rowLine.words.isNullOrEmpty()) {
                                        { y -> activeWordYCenterPx = y }
                                    } else null,
                                )
                            }
                        }
                        is LyricCue.Gap -> AnimatedVisibility(
                            visible = index == playingCueIndex,
                            enter = expandVertically(tween(if (motion) 400 else 0), expandFrom = Alignment.CenterVertically) +
                                fadeIn(tween(if (motion) 240 else 0)),
                            // The playhead completes the exit inside the row, ahead of the vocal.
                            exit = ExitTransition.None,
                        ) {
                            LyricWaitingDots(cue, position, textSp, lineSp, centered)
                        }
                    }
                }
            }
            LaunchedEffect(targetIndex, manualBrowse, lyrics, textSp, lineSp, subLyrics, maxHeight, motion) {
                while (state.layoutInfo.viewportSize.height == 0) withFrameNanos { }
                withFrameNanos { }
                if (manualBrowse) {
                    if (cut.value < 1f) cut.snapTo(1f)
                    return@LaunchedEffect
                }
                val gentleCenter = smoothCenterNext
                smoothCenterNext = false
                val firstMount = !initialized
                initialized = true
                val previous = previousTarget
                previousTarget = targetIndex
                val infoBefore = state.layoutInfo
                val visibleBefore = infoBefore.visibleItemsInfo
                val targetVisible = visibleBefore.any { it.index == targetIndex }
                val viewportCenter = (infoBefore.viewportStartOffset + infoBefore.viewportEndOffset) / 2f
                val centerIndex = visibleBefore.minByOrNull { abs(it.offset + it.size / 2f - viewportCenter) }?.index
                    ?: state.firstVisibleItemIndex
                val visualDistance = abs(targetIndex - centerIndex)
                val sequential = !firstMount && isSequentialLyricAdvance(cues, lyrics, previous, targetIndex)
                val gapResizing = !firstMount && (inGap || cues.getOrNull(previous) is LyricCue.Gap)
                // Only fade-cut on genuine far jumps off-screen; visible or nearby lines always scroll smoothly.
                val farJump = !firstMount && !targetVisible && visualDistance > 8
                if (farJump && motion) cut.animateTo(.06f, tween(90, easing = LinearEasing))
                // Keep the intro dots and first line at the top, including when seeking back.
                if (atOpening) {
                    if (state.firstVisibleItemIndex != 0 || state.firstVisibleItemScrollOffset != 0) {
                        if (!firstMount && motion && state.firstVisibleItemIndex <= 8) {
                            if (cut.value < 1f) cut.snapTo(1f)
                            state.animateScrollToItem(0)
                        } else {
                            state.scrollToItem(0)
                        }
                    }
                    if (cut.value < 1f) cut.animateTo(1f, tween(if (motion) 240 else 0, easing = FastOutSlowInEasing))
                    return@LaunchedEffect
                }
                if (firstMount || !motion || farJump) {
                    if (!targetVisible) {
                        state.scrollToItem(targetIndex)
                        withFrameNanos { }
                    }
                    val info = state.layoutInfo
                    info.visibleItemsInfo.firstOrNull { it.index == targetIndex }?.let { item ->
                        val delta = computeLyricScrollDelta(
                            itemOffset = item.offset,
                            itemSize = item.size,
                            viewportStart = info.viewportStartOffset,
                            viewportEnd = info.viewportEndOffset,
                            topMarginPx = topMarginPx,
                            activeWordYCenterPx = activeWordYCenterPx,
                        )
                        state.scrollBy(delta)
                    }
                    // This effect owns both fades, so a cancelled seek cannot leave lyrics dimmed.
                    if (cut.value < 1f) cut.animateTo(1f, tween(if (motion) 240 else 0, easing = FastOutSlowInEasing))
                    return@LaunchedEffect
                }
                if (cut.value < 1f) cut.snapTo(1f)
                if (!targetVisible) {
                    val viewportH = (infoBefore.viewportEndOffset - infoBefore.viewportStartOffset).coerceAtLeast(1)
                    val avgItemH = if (visibleBefore.isNotEmpty()) {
                        visibleBefore.sumOf { it.size } / visibleBefore.size
                    } else 64
                    val approxCenterOffset = -((viewportH - avgItemH) / 2).coerceAtLeast(0)
                    state.animateScrollToItem(targetIndex, approxCenterOffset)
                    withFrameNanos { }
                }
                val info = state.layoutInfo
                val item = info.visibleItemsInfo.firstOrNull { it.index == targetIndex } ?: return@LaunchedEffect
                val viewportH = (info.viewportEndOffset - info.viewportStartOffset).coerceAtLeast(1)
                val isTallActiveItem = item.size > viewportH - topMarginPx * 2f
                // When user finished manual scrolling inside the same tall timed paragraph (no word sync),
                // keep their reading position instead of snapping back to the top.
                if (gentleCenter && previous == targetIndex && isTallActiveItem && activeWordYCenterPx == null) {
                    return@LaunchedEffect
                }
                val initialDelta = computeLyricScrollDelta(
                    itemOffset = item.offset,
                    itemSize = item.size,
                    viewportStart = info.viewportStartOffset,
                    viewportEnd = info.viewportEndOffset,
                    topMarginPx = topMarginPx,
                    activeWordYCenterPx = activeWordYCenterPx,
                )
                if (abs(initialDelta) <= 1f && !gapResizing) return@LaunchedEffect
                val handoffGap = if (cues[targetIndex] is LyricCue.Line)
                    (cues[playingCueIndex] as? LyricCue.Gap) ?: (cues.getOrNull(previous) as? LyricCue.Gap)
                    else null
                val scrollMs = handoffGap?.let {
                    (it.endMs - position.value).coerceIn(0L, LYRIC_GAP_COLLAPSE_MS).toInt()
                } ?: when {
                    !targetVisible -> 220
                    gentleCenter -> 420
                    sequential || gapResizing -> 620
                    else -> 420
                }
                // Expansion/collapse changes row heights during the scroll. Re-read the layout
                // each frame so the target finishes at its intended anchor instead of drifting afterward.
                state.scroll {
                    var previousFraction = 0f
                    animate(0f, 1f, animationSpec = tween(scrollMs, easing = FastOutSlowInEasing)) { fraction, _ ->
                        val layout = state.layoutInfo
                        layout.visibleItemsInfo.firstOrNull { it.index == targetIndex }?.let { target ->
                            val error = computeLyricScrollDelta(
                                itemOffset = target.offset,
                                itemSize = target.size,
                                viewportStart = layout.viewportStartOffset,
                                viewportEnd = layout.viewportEndOffset,
                                topMarginPx = topMarginPx,
                                activeWordYCenterPx = activeWordYCenterPx,
                            )
                            val portion = (fraction - previousFraction) / (1f - previousFraction).coerceAtLeast(.00001f)
                            scrollBy(error * portion.coerceIn(0f, 1f))
                        }
                        previousFraction = fraction
                    }
                }
            }
            // Follow the active karaoke word inside a tall wrapped lyric paragraph as playback advances.
            LaunchedEffect(activeWordYCenterPx, targetIndex, manualBrowse) {
                val wordY = activeWordYCenterPx ?: return@LaunchedEffect
                if (manualBrowse || targetIndex !in cues.indices) return@LaunchedEffect
                val info = state.layoutInfo
                val target = info.visibleItemsInfo.firstOrNull { it.index == targetIndex } ?: return@LaunchedEffect
                val viewportH = (info.viewportEndOffset - info.viewportStartOffset).coerceAtLeast(1)
                if (target.size <= viewportH - topMarginPx * 2f) return@LaunchedEffect
                val delta = computeLyricScrollDelta(
                    itemOffset = target.offset,
                    itemSize = target.size,
                    viewportStart = info.viewportStartOffset,
                    viewportEnd = info.viewportEndOffset,
                    topMarginPx = topMarginPx,
                    activeWordYCenterPx = wordY,
                )
                if (abs(delta) > 6f) {
                    if (motion) state.animateScrollBy(delta, tween(260, easing = FastOutSlowInEasing))
                    else state.scrollBy(delta)
                }
            }
        }
        val hoverTarget = hoveredLineTimeMs
        val hintText = when {
            hoverTarget != null && directSeekActive -> "跳至 ${clock(lyricSeekTargetMs(hoverTarget, lyricOffsetMs, durationMs))}"
            manualBrowse && seekAllowed -> "轻点歌词直达"
            manualBrowse -> "滑动浏览歌词"
            else -> ""
        }
        AnimatedVisibility(
            visible = hintText.isNotEmpty(),
            enter = fadeIn(tween(if (motion) 160 else 0)),
            exit = fadeOut(tween(if (motion) 200 else 0)),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 6.dp),
        ) {
            Box(
                Modifier.clip(RoundedCornerShape(50))
                    .background(c.panel.copy(alpha = .82f))
                    .border(1.dp, c.foreground.copy(alpha = .12f), RoundedCornerShape(50))
                    .padding(horizontal = 12.dp, vertical = 5.dp),
            ) {
                Text(
                    hintText,
                    color = c.foreground.copy(alpha = .84f),
                    fontSize = 12.sp,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun LyricWaitingDots(
    gap: LyricCue.Gap, position: State<Long>, textSp: Int, lineSp: Int, centered: Boolean,
) {
    val color = LocalPrismColors.current.foreground
    val motion = LocalAuraMotion.current
    val density = LocalDensity.current
    val radius = with(density) { (textSp.sp.toPx() * .10f).coerceIn(6.dp.toPx(), 8.dp.toPx()) }
    val step = radius * 3f
    val minDotsHeight = with(density) { (radius * 2f * LYRIC_GAP_PEAK_SCALE).toDp() } + 8.dp
    val height = (with(density) { lineSp.sp.toDp() } + if (centered) 20.dp else 12.dp).coerceAtLeast(minDotsHeight)
    val exit = remember(gap, position, motion) {
        derivedStateOf(structuralEqualityPolicy()) {
            if (motion) lyricGapExitProgress(gap, position.value)
            else if (position.value >= lyricGapExitStart(gap, false)) 1f else 0f
        }
    }
    val collapse = remember(exit, gap, position, motion) {
        derivedStateOf(structuralEqualityPolicy()) {
            if (motion) smoothGapFraction((position.value - lyricGapHandoffStart(gap, true)).toFloat() / LYRIC_GAP_COLLAPSE_MS)
            else exit.value
        }
    }
    Canvas(Modifier.fillMaxWidth().padding(horizontal = if (centered) 0.dp else 10.dp).layout { measurable, constraints ->
        val child = measurable.measure(constraints)
        val remainingHeight = (child.height * (1f - collapse.value)).roundToInt()
        layout(child.width, remainingHeight) {
            child.placeRelative(0, (remainingHeight - child.height) / 2)
        }
    }.graphicsLayer {
        val scale = when {
            !motion -> if (collapse.value < 1f) 1f else 0f
            exit.value > 0f -> lyricGapScale(exit.value)
            else -> lyricGapBreathScale(gap, position.value)
        }
        scaleX = scale; scaleY = scale; alpha = 1f - lyricGapFade(exit.value)
        transformOrigin = TransformOrigin(if (centered) .5f else 0f, .5f)
        compositingStrategy = CompositingStrategy.ModulateAlpha
    }.height(height).semantics {
        contentDescription = if (gap.timeMs == 0L) "即将开唱" else "间奏"
    }) {
        // Use the existing calibrated playhead: pausing, seeking and lyric offsets all agree.
        // Only drawing observes the per-frame position; the list is not rebuilt for each dot.
        val leftInset = if (centered) 0f else 2.dp.toPx()
        val start = if (centered) center.x - step else radius + leftInset
        repeat(3) { dot ->
            val fill = lyricGapDotProgress(gap, dot, position.value, motion)
            drawCircle(color.copy(alpha = .25f + .75f * fill), radius, Offset(start + step * dot, center.y))
        }
    }
}

@Composable
private fun RollingLyricRow(
    lyrics: List<LyricLine>,
    line: LyricLine, index: Int, active: Int, position: State<Long>,
    textSp: Int, lineSp: Int, supportSp: Int, subLyrics: Boolean, centered: Boolean,
    focusCue: LyricCue, playingCue: LyricCue, nextLineStartMs: Long? = null,
    browsing: Boolean = false,
    onActiveWordCenterY: ((Float?) -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    val inGap = playingCue is LyricCue.Gap
    val stage = (focusCue as? LyricCue.Line)?.index ?: (active + 1).coerceAtLeast(0)
    val current = !line.isBackground && index == stage && focusCue is LyricCue.Line && active >= 0 && !inGap
    val duetOverlapActive by remember(lyrics, line, index, stage, active, inGap, focusCue, position) {
        derivedStateOf {
            if (current || inGap || active < 0 || focusCue !is LyricCue.Line || line.isBackground || line.duetRole == null || line.knownEndMs == null) {
                false
            } else {
                isOverlappingDuetLineActive(lyrics, index, stage, position.value)
            }
        }
    }
    val mainSinging = current || duetOverlapActive
    val bgActive by remember(line, nextLineStartMs, inGap, position) {
        derivedStateOf {
            if (!line.isBackground || inGap) false
            else {
                val now = position.value
                val end = line.knownEndMs ?: nextLineStartMs ?: (line.timeMs + 5_000L)
                now >= line.timeMs && now < end
            }
        }
    }
    val settleMs = if (!motion) 0 else if (inGap) LYRIC_GAP_COLLAPSE_MS.toInt() else 620
    val size = (if (line.isBackground) (textSp * .84f).toInt().coerceAtLeast(14) else textSp).sp
    val leading = (if (line.isBackground) (lineSp * .86f).toInt().coerceAtLeast(19) else lineSp).sp
    val distance = abs(index - stage)
    val isLight = c.isLight
    val targetScale = when {
        line.isBackground -> if (bgActive) .82f else .72f
        mainSinging -> 1f
        distance <= 1 -> .74f
        else -> .72f
    }
    val scale = animateFloatAsState(targetScale, tween(settleMs, easing = FastOutSlowInEasing), label = "lyric scale")
    val baseOpacity = when {
        line.isBackground -> when {
            bgActive -> .78f
            index < stage -> .22f
            else -> if (isLight) .44f else .34f
        }
        mainSinging -> 1f
        distance <= 1 -> if (isLight) .52f else .48f
        else -> if (isLight) .38f else .34f
    }
    val targetOpacity = if (browsing) {
        maxOf(baseOpacity, if (isLight) .64f else .58f)
    } else baseOpacity
    val opacity = animateFloatAsState(targetOpacity, tween(settleMs), label = "lyric opacity")
    val allowDuetSpatial = !LocalPrismViewport.current.isUltraNarrowWidth
    val effectiveRole = if (allowDuetSpatial) line.duetRole else null
    val align = duetTextAlign(effectiveRole, if (centered) TextAlign.Center else TextAlign.Start)
    val horiz = duetHorizontalAlignment(effectiveRole, centered)
    val pivotX = duetScalePivotX(effectiveRole, centered)
    val duetWidthFraction = if (effectiveRole == LyricDuetRole.PRIMARY || effectiveRole == LyricDuetRole.SECONDARY) .90f else 1f
    val effectiveLabel = if (allowDuetSpatial) line.speakerLabel else compactFallbackSpeakerLabel(lyrics, index)
    Column(Modifier.fillMaxWidth().graphicsLayer {
        scaleX = scale.value; scaleY = scale.value; alpha = opacity.value
        transformOrigin = TransformOrigin(pivotX, .5f)
    }, horizontalAlignment = horiz) {
        Column(Modifier.fillMaxWidth(duetWidthFraction), horizontalAlignment = horiz) {
            effectiveLabel?.let { label ->
                LyricSpeakerCueLabel(
                    label = label,
                    isChorus = line.duetRole == LyricDuetRole.CHORUS,
                    active = mainSinging || bgActive,
                )
            }
            if (mainSinging || bgActive) {
                ActiveLyricText(line, position, size, leading, align, onActiveWordCenterY = if (current) onActiveWordCenterY else null)
            }
            else Text(
                remember(line) { line.displayText() },
                color = c.foreground,
                fontSize = size,
                lineHeight = leading,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.5).sp,
                maxLines = if (distance <= 1) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = align,
                modifier = Modifier.fillMaxWidth(),
            )
            if (subLyrics) line.supportingLines.takeIf { it.isNotEmpty() }?.let { supporting ->
                Text(
                    supporting.joinToString("\n"),
                    color = c.foreground.copy(alpha = .66f),
                    fontSize = supportSp.sp,
                    lineHeight = (supportSp + 5).sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = align,
                    modifier = Modifier.fillMaxWidth().padding(top = if (line.isBackground) 4.dp else 8.dp),
                )
            }
        }
    }
}

private fun LyricLine.displayText(): String =
    words?.takeIf { it.isNotEmpty() }?.joinToString("") { it.text } ?: text

@Composable
private fun ActiveLyricText(
    line: LyricLine,
    position: State<Long>,
    textSize: TextUnit,
    lineHeight: TextUnit,
    align: TextAlign,
    onActiveWordCenterY: ((Float?) -> Unit)? = null,
) {
    LyricText(line, { position.value }, Modifier.fillMaxWidth(), textSize, lineHeight, align, onActiveWordCenterY)
}

internal fun lyricWordProgress(word: LyricWord, nextStart: Long?, position: Long, previousEnd: Long? = null): Float {
    val end = word.endMs ?: nextStart ?: (word.startMs + 400)
    val gap = previousEnd?.let { word.startMs - it }
    val lead = if (gap != null && gap in 1L..180L)
        minOf(gap, 100L, (end - word.startMs).coerceAtLeast(0) / 10) else 0L
    val visualStart = word.startMs - lead
    return ((position - visualStart).toFloat() / (end - visualStart).coerceAtLeast(1)).coerceIn(0f, 1f)
}

internal fun mergeNormalizedLyricBounds(bounds: List<Rect>): Rect {
    if (bounds.isEmpty()) return Rect.Zero
    val left = bounds.minOf { minOf(it.left, it.right) }
    val right = bounds.maxOf { maxOf(it.left, it.right) }
    val top = bounds.minOf { minOf(it.top, it.bottom) }
    val bottom = bounds.maxOf { maxOf(it.top, it.bottom) }
    return Rect(left, top, maxOf(left, right), maxOf(top, bottom))
}

/**
 * Computes scroll delta for the active lyric item:
 * - Normal-height lines stay vertically centered in the lyric viewport.
 * - Tall lines (taller than viewport minus vertical margins) enter from their top edge instead of
 *   clipping both head and tail off-screen; when [activeWordYCenterPx] is provided (word-synced
 *   lyrics), follows the active word's line clamped within the item's top and bottom bounds.
 */
internal fun computeLyricScrollDelta(
    itemOffset: Int,
    itemSize: Int,
    viewportStart: Int,
    viewportEnd: Int,
    topMarginPx: Float,
    activeWordYCenterPx: Float? = null,
): Float {
    val viewportH = (viewportEnd - viewportStart).coerceAtLeast(1)
    val safeMargin = topMarginPx.coerceIn(0f, viewportH * 0.25f)
    if (itemSize <= viewportH - safeMargin * 2f) {
        val center = (viewportStart + viewportEnd) / 2f
        return itemOffset + itemSize / 2f - center
    }
    if (activeWordYCenterPx == null) {
        return itemOffset - (viewportStart + safeMargin)
    }
    val minTargetOffset = viewportEnd - safeMargin - itemSize
    val maxTargetOffset = viewportStart + safeMargin
    val anchorY = viewportStart + viewportH * 0.42f
    val desiredOffset = (anchorY - activeWordYCenterPx).coerceIn(minTargetOffset, maxTargetOffset)
    return itemOffset - desiredOffset
}

internal fun clampLyricRegionFill(
    progress: Float,
    wordWidth: Float,
    before: Float,
    boxWidth: Float,
): Float {
    val safeMax = boxWidth.coerceAtLeast(0f)
    if (safeMax <= 0f) return 0f
    return (progress * wordWidth - before).coerceIn(0f, safeMax)
}

private data class LyricRegion(
    val word: Int,
    val lineIndex: Int,
    val rect: Rect,
    val before: Float,
    val width: Float,
    val rtl: Boolean,
)

/** Keep shaping and accessibility in Text; only the paint mask changes with playback. */
@Composable
internal fun LyricText(
    line: LyricLine, position: () -> Long, modifier: Modifier = Modifier,
    fontSize: TextUnit = 26.sp, lineHeight: TextUnit = 35.sp, textAlign: TextAlign = TextAlign.Start,
    onActiveWordCenterY: ((Float?) -> Unit)? = null,
) {
    val colors = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val motion = LocalAuraMotion.current
    // Keep soft glow shadow on Standard/Rich when animations are enabled; disable on Lite or when user disables animations.
    val useHalo = tier != AuraVisualTier.Lite && motion
    val playback = rememberUpdatedState(position)
    val currentWordCenterCallback = rememberUpdatedState(onActiveWordCenterY)
    val words = line.words.orEmpty()
    val text = remember(line) { line.displayText() }
    var layout by remember(text, fontSize, lineHeight) { mutableStateOf<TextLayoutResult?>(null) }
    val fontPx = with(LocalDensity.current) { fontSize.toPx() }
    val regions = remember(words, layout) {
        val measured = layout
        if (measured == null) emptyList() else buildList {
            var offset = 0
            words.forEachIndexed { index, word ->
                val boxes = (offset until offset + word.text.length).groupBy {
                    measured.getLineForOffset(it) to measured.getBidiRunDirection(it)
                }.mapNotNull { (direction, offsets) ->
                    val rect = mergeNormalizedLyricBounds(offsets.map { measured.getBoundingBox(it) })
                    if (rect.width > 0f && rect.height > 0f) Triple(direction.first, rect, direction.second) else null
                }
                val width = boxes.sumOf { it.second.width.toDouble() }.toFloat()
                if (width > 0f) {
                    var before = 0f
                    boxes.forEach { (lineIdx, rect, direction) ->
                        add(LyricRegion(index, lineIdx, rect, before, width, direction == ResolvedTextDirection.Rtl))
                        before += rect.width
                    }
                }
                offset += word.text.length
            }
        }
    }
    // Monotonic single-direction lines complete contiguously from line start, so per-line clipRect
    // replaces expensive anti-aliased clipPath while mixed-Bidi / out-of-order words keep clipPath.
    val canUseLineClipRect = remember(words, regions) {
        if (regions.isEmpty()) {
            true
        } else {
            val firstRtl = regions[0].rtl
            val uniformDirection = regions.all { it.rtl == firstRtl }
            if (!uniformDirection) {
                false
            } else {
                var monotonic = true
                var prevEnd = Long.MIN_VALUE
                for (i in words.indices) {
                    val w = words[i]
                    if (i > 0 && w.startMs < words[i - 1].startMs) {
                        monotonic = false
                        break
                    }
                    val end = w.endMs ?: words.getOrNull(i + 1)?.startMs ?: (w.startMs + 400L)
                    if (end < prevEnd) {
                        monotonic = false
                        break
                    }
                    prevEnd = end
                }
                monotonic
            }
        }
    }
    val maxLineCount = remember(regions) {
        (regions.maxOfOrNull { it.lineIndex } ?: -1) + 1
    }
    if (onActiveWordCenterY != null && words.isNotEmpty() && regions.isNotEmpty()) {
        val activeWordY by remember(words, regions) {
            derivedStateOf {
                val now = playback.value()
                val activeIdx = words.indexOfLast { it.startMs <= now }.coerceAtLeast(0)
                val rect = regions.firstOrNull { it.word == activeIdx }?.rect
                rect?.let { (it.top + it.bottom) / 2f }
            }
        }
        LaunchedEffect(activeWordY) {
            currentWordCenterCallback.value?.invoke(activeWordY)
        }
    }
    val paint = remember(regions, words, colors, fontPx, useHalo, canUseLineClipRect, maxLineCount) {
        Modifier.drawWithCache {
            val halo = if (useHalo) Shadow(colors.foreground.copy(alpha = .14f), Offset.Zero, fontPx * .15f) else null
            val completed = Path()
            val fadeColors = listOf(colors.foreground, colors.foreground.copy(alpha = 0f))
            val feather = fontPx * .24f
            val slots = maxLineCount.coerceAtLeast(1)
            val lineMinX = FloatArray(slots)
            val lineMaxX = FloatArray(slots)
            val lineMinY = FloatArray(slots)
            val lineMaxY = FloatArray(slots)
            val lineHas = BooleanArray(slots)
            onDrawWithContent {
                drawContent()
                val measured = layout ?: return@onDrawWithContent
                val now = playback.value()
                if (canUseLineClipRect) {
                    lineHas.fill(false)
                    var highestLine = -1
                    for (i in regions.indices) {
                        val region = regions[i]
                        val rectW = region.rect.width.coerceAtLeast(0f)
                        if (rectW <= 0f) continue
                        val word = words[region.word]
                        val progress = lyricWordProgress(word, words.getOrNull(region.word + 1)?.startMs, now, words.getOrNull(region.word - 1)?.endMs)
                        val filled = clampLyricRegionFill(progress, region.width, region.before, rectW)
                        if (filled >= rectW) {
                            val li = region.lineIndex
                            if (li in 0 until slots) {
                                if (li > highestLine) highestLine = li
                                if (!lineHas[li]) {
                                    lineHas[li] = true
                                    lineMinX[li] = region.rect.left
                                    lineMaxX[li] = region.rect.right
                                    lineMinY[li] = region.rect.top
                                    lineMaxY[li] = region.rect.bottom
                                } else {
                                    if (region.rect.left < lineMinX[li]) lineMinX[li] = region.rect.left
                                    if (region.rect.right > lineMaxX[li]) lineMaxX[li] = region.rect.right
                                    if (region.rect.top < lineMinY[li]) lineMinY[li] = region.rect.top
                                    if (region.rect.bottom > lineMaxY[li]) lineMaxY[li] = region.rect.bottom
                                }
                            }
                        }
                    }
                    for (li in 0..highestLine) {
                        if (lineHas[li]) {
                            clipRect(lineMinX[li], lineMinY[li], lineMaxX[li], lineMaxY[li]) {
                                drawText(measured, color = colors.foreground, shadow = halo)
                            }
                        }
                    }
                } else {
                    completed.rewind()
                    var hasCompleted = false
                    for (i in regions.indices) {
                        val region = regions[i]
                        val rectW = region.rect.width.coerceAtLeast(0f)
                        if (rectW <= 0f) continue
                        val word = words[region.word]
                        val progress = lyricWordProgress(word, words.getOrNull(region.word + 1)?.startMs, now, words.getOrNull(region.word - 1)?.endMs)
                        val filled = clampLyricRegionFill(progress, region.width, region.before, rectW)
                        if (filled >= rectW) {
                            completed.addRect(region.rect)
                            hasCompleted = true
                        }
                    }
                    if (hasCompleted) {
                        clipPath(completed) { drawText(measured, color = colors.foreground, shadow = halo) }
                    }
                }
                for (i in regions.indices) {
                    val region = regions[i]
                    val rectW = region.rect.width.coerceAtLeast(0f)
                    if (rectW <= 0f) continue
                    val word = words[region.word]
                    val end = word.endMs ?: words.getOrNull(region.word + 1)?.startMs
                    if (end != null && now >= end) continue
                    val progress = lyricWordProgress(word, end, now, words.getOrNull(region.word - 1)?.endMs)
                    val filled = clampLyricRegionFill(progress, region.width, region.before, rectW)
                    if (filled <= 0f) continue
                    val edge = if (region.rtl) region.rect.right - filled else region.rect.left + filled
                    val direction = if (region.rtl) -1f else 1f
                    val brush = Brush.linearGradient(
                        fadeColors,
                        Offset(edge - feather * direction, 0f),
                        Offset(edge + feather * direction, 0f),
                    )
                    clipRect(region.rect.left, region.rect.top, region.rect.right, region.rect.bottom) {
                        drawText(measured, brush = brush, alpha = 1f, shadow = halo)
                    }
                }
            }
        }
    }
    val resting = when {
        colors.isLight -> .52f
        colors.background == Color(0xFF070707) || colors.background == Color(0xFF0A0A0A) -> .38f
        else -> .48f
    }
    Text(text, color = colors.foreground.copy(alpha = if (words.isEmpty()) 1f else resting),
        fontSize = fontSize, lineHeight = lineHeight, fontWeight = FontWeight.Bold,
        letterSpacing = (-0.5).sp,
        textAlign = textAlign,
        onTextLayout = { layout = it }, modifier = modifier.then(paint))
}
