package tv.prism.ui.playback

import android.view.SurfaceView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.tv.material3.Text
import tv.prism.lyrics.LyricLine
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.widgets.AuraBrand
import tv.prism.ui.widgets.AuraClock
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismPagePadding
import tv.prism.ui.widgets.prismOpticalSurface

internal class MvFocusTargets(
    val rootFocus: FocusRequester,
    val railFocus: FocusRequester,
    val backFocus: FocusRequester,
    val prevMvFocus: FocusRequester,
    val rewindFocus: FocusRequester,
    val playFocus: FocusRequester,
    val forwardFocus: FocusRequester,
    val nextMvFocus: FocusRequester,
    val restartFocus: FocusRequester,
    val moreFocus: FocusRequester,
    val retryFocus: FocusRequester,
)

@Composable
internal fun rememberMvFocusTargets(): MvFocusTargets = remember {
    MvFocusTargets(
        rootFocus = FocusRequester(),
        railFocus = FocusRequester(),
        backFocus = FocusRequester(),
        prevMvFocus = FocusRequester(),
        rewindFocus = FocusRequester(),
        playFocus = FocusRequester(),
        forwardFocus = FocusRequester(),
        nextMvFocus = FocusRequester(),
        restartFocus = FocusRequester(),
        moreFocus = FocusRequester(),
        retryFocus = FocusRequester(),
    )
}

@Composable
internal fun MvVideoSurface(
    player: ExoPlayer,
    videoSize: VideoSize?,
    fillScreen: Boolean,
    keepScreenOn: Boolean,
) {
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds(), contentAlignment = Alignment.Center) {
        val ratio = videoSize?.takeIf { it.width > 0 && it.height > 0 }?.let {
            val par = it.pixelWidthHeightRatio.takeIf { r -> r > 0f } ?: 1f
            it.width * par / it.height
        } ?: (16f / 9f)
        val containerRatio = if (maxHeight.value > 0f) maxWidth.value / maxHeight.value else 16f / 9f
        val useWidth = if (fillScreen) ratio < containerRatio else ratio >= containerRatio
        val targetW = if (useWidth) maxWidth else maxHeight * ratio
        val targetH = if (useWidth) maxWidth / ratio else maxHeight
        // fillScreen overflows one axis and relies on BoxWithConstraints.clipToBounds() to center-crop;
        // bounded width/height would get clamped to maxWidth/maxHeight and stretch the video aspect ratio.
        val video = if (fillScreen) Modifier.requiredSize(targetW, targetH) else Modifier.size(targetW, targetH)
        key(player) {
            AndroidView(
                factory = { SurfaceView(it).also(player::setVideoSurfaceView) },
                update = { it.keepScreenOn = keepScreenOn },
                onRelease = { player.clearVideoSurfaceView(it) },
                modifier = video,
            )
        }
    }
}

@Composable
internal fun BoxScope.MvSubtitleOverlay(
    activeLine: LyricLine?,
    subLyrics: Boolean,
    firstFrame: Boolean,
    chrome: Boolean,
    hasError: Boolean,
    bottomHudInsets: Modifier,
) {
    val motion = LocalAuraMotion.current
    val lyricBottomInset by animateDpAsState(
        if (chrome && !hasError) 198.dp else 44.dp,
        tween(if (motion) 220 else 0, easing = FastOutSlowInEasing),
        label = "mv lyric offset",
    )
    AnimatedVisibility(
        visible = activeLine != null && firstFrame,
        enter = fadeIn(tween(if (motion) 180 else 0)),
        exit = fadeOut(tween(if (motion) 180 else 0)),
        modifier = Modifier.align(Alignment.BottomCenter)
            .then(bottomHudInsets)
            .padding(horizontal = 64.dp)
            .padding(bottom = lyricBottomInset),
    ) {
        activeLine?.let { line ->
            Column(
                Modifier.clip(RoundedCornerShape(14.dp))
                    .background(Color.Black.copy(alpha = .54f))
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    line.text,
                    color = Color.White,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(shadow = Shadow(Color.Black.copy(alpha = .85f), Offset(0f, 2f), 6f)),
                )
                val sub = if (subLyrics) line.supportingLines.firstOrNull() else null
                if (!sub.isNullOrBlank()) {
                    Text(
                        sub,
                        color = Color.White.copy(alpha = .78f),
                        fontSize = 14.sp,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(shadow = Shadow(Color.Black.copy(alpha = .85f), Offset(0f, 1f), 4f)),
                    )
                }
            }
        }
    }
}

@Composable
internal fun BoxScope.MvBufferingOverlay(firstFrame: Boolean) {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    val spin = if (motion) rememberInfiniteTransition(label = "mv buffering").animateFloat(
        0f, 360f, infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "arc",
    ) else null
    Column(
        Modifier.align(Alignment.Center)
            .clip(RoundedCornerShape(18.dp))
            .background(Color.Black.copy(alpha = if (firstFrame) .58f else .35f))
            .border(1.dp, c.foreground.copy(alpha = .10f), RoundedCornerShape(18.dp))
            .padding(horizontal = 26.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Canvas(Modifier.size(34.dp)) {
            drawCircle(c.foreground.copy(alpha = .14f), style = Stroke(2.dp.toPx()))
            drawArc(c.accent, spin?.value ?: 0f, 96f, false, style = Stroke(2.2.dp.toPx(), cap = StrokeCap.Round))
        }
        Text(
            if (!firstFrame) "正在加载 MV…" else "正在缓冲…",
            color = c.foreground.copy(alpha = .88f),
            fontSize = 13.sp,
            letterSpacing = .6.sp,
        )
    }
}

@Composable
internal fun BoxScope.MvErrorCard(
    title: String,
    error: String,
    isTv: Boolean,
    allHudInsets: Modifier,
    retryFocus: FocusRequester,
    onRetry: () -> Unit,
    onLeave: () -> Unit,
) {
    val c = LocalPrismColors.current
    val errorShape = RoundedCornerShape(20.dp)
    Column(
        Modifier.align(Alignment.Center)
            .then(allHudInsets)
            .then(if (!isTv) Modifier.padding(horizontal = 16.dp) else Modifier)
            .widthIn(min = if (isTv) 420.dp else 0.dp, max = 560.dp)
            .fillMaxWidth()
            .prismOpticalSurface(errorShape, c, isDialog = true)
            .padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(c.accent.copy(alpha = .12f)),
                contentAlignment = Alignment.Center,
            ) {
                Glyph("mv", Modifier.size(22.dp), c.accent)
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("MV 暂不可用", color = c.foreground, fontSize = 20.sp, fontWeight = FontWeight.Medium)
                if (title.isNotBlank()) {
                    Text(title, color = c.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Text(error, color = c.muted, fontSize = 14.sp, lineHeight = 20.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PrismAction("重试", onRetry, Modifier.heightIn(min = 46.dp).focusRequester(retryFocus), primary = true, icon = "refresh")
            PrismAction("返回音乐", onLeave, Modifier.heightIn(min = 46.dp), icon = "back")
        }
    }
}

@Composable
internal fun BoxScope.MvTopHeaderBar(
    visible: Boolean,
    loopOne: Boolean,
    speed: Float,
    fillScreen: Boolean,
    ended: Boolean,
    buffering: Boolean,
    playIntent: Boolean,
    advancing: Boolean,
    qualityBadge: String?,
    topHudInsets: Modifier,
) {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    AnimatedVisibility(
        visible,
        enter = fadeIn(tween(if (motion) 180 else 0)),
        exit = fadeOut(tween(if (motion) 180 else 0)),
        modifier = Modifier.align(Alignment.TopCenter),
    ) {
        Box(
            Modifier.fillMaxWidth().heightIn(min = 124.dp)
                .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .82f), Color.Black.copy(alpha = .32f), Color.Transparent))),
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .then(topHudInsets)
                    .padding(
                        start = PrismPagePadding,
                        end = PrismPagePadding,
                        top = 20.dp,
                        bottom = 20.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AuraBrand(compact = true)
                Spacer(Modifier.width(12.dp))
                Text(
                    "MV",
                    color = c.accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.sp,
                    modifier = Modifier.clip(RoundedCornerShape(50))
                        .background(c.accent.copy(alpha = .12f))
                        .border(1.dp, c.accent.copy(alpha = .32f), RoundedCornerShape(50))
                        .padding(horizontal = 9.dp, vertical = 3.dp),
                )
                Spacer(Modifier.weight(1f))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (loopOne) MvHeaderPill("单曲循环", c.accent)
                    if (speed != 1.0f) MvHeaderPill(mvSpeedLabel(speed), c.accent)
                    if (fillScreen) MvHeaderPill("铺满", c.foreground.copy(alpha = .85f))
                    val statusLabel = when {
                        ended -> "播放结束"
                        buffering -> "缓冲中"
                        playIntent -> "正在播放"
                        else -> "已暂停"
                    }
                    val statusSummary = listOfNotNull(qualityBadge, statusLabel).joinToString(" · ")
                    Row(
                        Modifier.clip(RoundedCornerShape(8.dp))
                            .background(Color.White.copy(alpha = .09f))
                            .border(1.dp, Color.White.copy(alpha = .15f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        Box(
                            Modifier.size(6.dp).clip(CircleShape)
                                .background(if (advancing && !ended) c.accent else c.muted.copy(alpha = .6f)),
                        )
                        Text(
                            statusSummary,
                            color = c.foreground.copy(alpha = .9f),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    Box(Modifier.width(1.dp).height(10.dp).background(Color.White.copy(alpha = .16f)))
                    AuraClock()
                }
            }
        }
    }
}

@Composable
internal fun BoxScope.MvScrubPreviewPill(
    progressKey: String,
    visible: Boolean,
    preview: Long?,
    position: Long,
    duration: Long,
    dragging: Boolean,
    bottomHudInsets: Modifier,
) {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    // Crisp floating scrub timestamp & delta pill anchored above the progress rail (zero frame mismatch, zero jump).
    var lastPreviewTarget by remember(progressKey) { mutableStateOf<Long?>(null) }
    if (preview != null) lastPreviewTarget = preview
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(if (motion) 120 else 0)) + scaleIn(tween(if (motion) 140 else 0), initialScale = .94f),
        exit = fadeOut(tween(if (motion) 140 else 0)) + scaleOut(tween(if (motion) 140 else 0), targetScale = .96f),
        modifier = Modifier.align(Alignment.BottomCenter)
            .fillMaxWidth()
            .then(bottomHudInsets)
            .padding(
                start = PrismPagePadding,
                end = PrismPagePadding,
                bottom = 178.dp,
            ),
    ) {
        val target = lastPreviewTarget ?: 0L
        val fraction = if (duration > 0L) (target.toFloat() / duration).coerceIn(0f, 1f) else 0f
        val deltaSec = (target - position) / 1000L
        val deltaText = when {
            deltaSec > 0 -> "+${deltaSec}s"
            deltaSec < 0 -> "${deltaSec}s"
            else -> "0s"
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val pillWidth = 136.dp
            val desiredX = (maxWidth * fraction - pillWidth / 2).coerceIn(0.dp, (maxWidth - pillWidth).coerceAtLeast(0.dp))
            val pillOffsetX = animateDpAsState(
                targetValue = desiredX,
                animationSpec = tween(if (motion && !dragging) 100 else 0, easing = FastOutSlowInEasing),
                label = "mv scrub pill offset",
            )
            Row(
                Modifier.offset { IntOffset(pillOffsetX.value.roundToPx(), 0) }
                    .width(pillWidth)
                    .clip(RoundedCornerShape(50))
                    .background(Color(0xFF0E1014).copy(alpha = .92f))
                    .border(1.dp, c.accent.copy(alpha = .58f), RoundedCornerShape(50))
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    mvTime(target),
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
                Text(
                    deltaText,
                    color = c.accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
            }
        }
    }
}

@Composable
internal fun BoxScope.MvBottomControlDeck(
    visible: Boolean,
    title: String,
    artist: String,
    time: String,
    duration: Long,
    buffered: Long,
    displayPosition: () -> Long,
    chrome: Boolean,
    closing: Boolean,
    menuOpen: Boolean,
    canSeek: Boolean,
    railFocused: Boolean,
    seekNotice: Boolean,
    repeatingSeek: Boolean,
    dragging: Boolean,
    ended: Boolean,
    playIntent: Boolean,
    advancing: Boolean,
    focusedHint: String,
    focusTargets: MvFocusTargets,
    bottomHudInsets: Modifier,
    hasPrevMv: Boolean,
    hasNextMv: Boolean,
    onRailFocusChanged: (Boolean) -> Unit,
    onControlFocused: (FocusRequester, String) -> Unit,
    onSeekTo: (Long) -> Unit,
    onDragStart: (Float, Int) -> Unit,
    onDragMove: (Float, Int) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    onTogglePlayback: () -> Unit,
    onStepBy: (Long) -> Unit,
    onPrevMv: () -> Unit,
    onNextMv: () -> Unit,
    onRestart: () -> Unit,
    onOpenMenu: () -> Unit,
    onLeave: () -> Unit,
) {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    val deviceProfile = LocalDeviceProfile.current
    val controlsEnabled = chrome && !closing && !menuOpen
    val currentDragging by rememberUpdatedState(dragging)
    val currentOnSeekTo by rememberUpdatedState(onSeekTo)
    val currentOnDragStart by rememberUpdatedState(onDragStart)
    val currentOnDragMove by rememberUpdatedState(onDragMove)
    val currentOnDragEnd by rememberUpdatedState(onDragEnd)
    val currentOnDragCancel by rememberUpdatedState(onDragCancel)
    AnimatedVisibility(
        visible,
        enter = fadeIn(tween(if (motion) 180 else 0)),
        exit = fadeOut(tween(if (motion) 180 else 0)),
        modifier = Modifier.align(Alignment.BottomCenter),
    ) {
        Column(
            Modifier.fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        .22f to Color.Black.copy(alpha = .68f),
                        1f to Color.Black.copy(alpha = .94f),
                    ),
                )
                .then(bottomHudInsets)
                .padding(
                    start = PrismPagePadding,
                    end = PrismPagePadding,
                    top = 52.dp,
                    bottom = 20.dp,
                ),
        ) {
            // Song identity row
            Row(
                Modifier.fillMaxWidth().padding(bottom = 10.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        title.ifBlank { "MV" },
                        color = c.foreground,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (artist.isNotBlank()) {
                        Text(
                            artist,
                            color = c.muted,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // Interactive progress rail (matching PrismPlayerUi)
            Box(
                Modifier.fillMaxWidth().height(28.dp).focusRequester(focusTargets.railFocus)
                    .focusProperties { canFocus = chrome && !closing; down = focusTargets.playFocus }
                    .onFocusChanged { onRailFocusChanged(it.isFocused) }
                    .then(if (canSeek) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
                    .pointerInput(duration, canSeek) {
                        detectTapGestures { if (canSeek) currentOnSeekTo((duration * (it.x / size.width).coerceIn(0f, 1f)).toLong()) }
                    }
                    .pointerInput(duration, canSeek) {
                        detectDragGestures(
                            onDragStart = { if (canSeek) currentOnDragStart(it.x, size.width) },
                            onDragEnd = { currentOnDragEnd() },
                            onDragCancel = { currentOnDragCancel() },
                            onDrag = { change, _ -> if (currentDragging) { change.consume(); currentOnDragMove(change.position.x, size.width) } },
                        )
                    }
                    .semantics {
                        contentDescription = "MV 播放进度"
                        if (duration > 0) stateDescription = "${mvTime(displayPosition())} / ${mvTime(duration)}"
                        progressBarRangeInfo = ProgressBarRangeInfo(if (duration > 0) (displayPosition().toFloat() / duration).coerceIn(0f, 1f) else 0f, 0f..1f)
                        onClick(label = "播放或暂停") { onTogglePlayback(); true }
                        setProgress { value -> if (canSeek) { onSeekTo((duration * value.coerceIn(0f, 1f)).toLong()); true } else false }
                    }
                    .focusable(),
            ) {
                ProgressRail(
                    progress = { if (duration > 0) displayPosition().toFloat() / duration else 0f },
                    focused = railFocused,
                    playing = advancing && chrome,
                    modifier = Modifier.fillMaxWidth(),
                    buffered = { if (duration > 0) buffered.toFloat() / duration else 0f },
                )
            }

            // Timestamps + contextual center hint
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(time, color = c.foreground.copy(alpha = .85f), fontSize = 12.sp, style = TextStyle(fontFeatureSettings = "tnum"))
                Text(
                    when {
                        seekNotice -> "当前 MV 暂不支持跳转"
                        repeatingSeek || dragging -> "松开即可跳转"
                        ended -> "播放结束 · 按确定重新播放"
                        railFocused -> if (canSeek) "← → 快进快退 · 长按连续拖动 · 确定播放／暂停" else "确定播放／暂停 · ↓ 更多控制"
                        focusedHint.isNotBlank() -> focusedHint
                        else -> "↑ 返回进度条 · 返回键回音乐"
                    },
                    color = if (seekNotice || repeatingSeek || dragging) c.accent else c.accent.copy(alpha = .72f),
                    fontSize = 11.sp,
                    letterSpacing = .8.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f).padding(horizontal = 16.dp),
                )
                Text(mvTime(duration), color = c.muted, fontSize = 12.sp, style = TextStyle(fontFeatureSettings = "tnum"))
            }

            // Symmetrical circular transport row matching PrismPlayerUi
            val orderedControls = buildList {
                add(focusTargets.backFocus)
                if (hasPrevMv) add(focusTargets.prevMvFocus)
                if (canSeek) add(focusTargets.rewindFocus)
                add(focusTargets.playFocus)
                if (canSeek) add(focusTargets.forwardFocus)
                if (hasNextMv) add(focusTargets.nextMvFocus)
                add(focusTargets.restartFocus)
                add(focusTargets.moreFocus)
            }
            fun rowFocusProps(target: FocusRequester): Modifier {
                val idx = orderedControls.indexOf(target)
                return Modifier.focusProperties {
                    up = focusTargets.railFocus
                    if (idx > 0) left = orderedControls[idx - 1]
                    if (idx in 0 until orderedControls.lastIndex) right = orderedControls[idx + 1]
                }
            }
            BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                val narrowDeck = maxWidth < 660.dp
                val deckButtonSize = if (narrowDeck) 40.dp else if (deviceProfile.touchFirst) 48.dp else 44.dp
                val backCluster = @Composable {
                    MvCircleButton(
                        icon = "back",
                        label = "返回音乐",
                        onClick = onLeave,
                        enabled = controlsEnabled,
                        size = deckButtonSize,
                        modifier = Modifier.focusRequester(focusTargets.backFocus)
                            .then(rowFocusProps(focusTargets.backFocus))
                            .onFocusChanged {
                                if (it.isFocused) onControlFocused(focusTargets.backFocus, "返回音乐播放页")
                            },
                    )
                }
                val transportCluster = @Composable { spacing: Dp ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(spacing),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (hasPrevMv) {
                            MvCircleButton(
                                icon = "prev",
                                label = "上一个 MV",
                                onClick = onPrevMv,
                                enabled = controlsEnabled,
                                size = deckButtonSize,
                                modifier = Modifier.focusRequester(focusTargets.prevMvFocus)
                                    .then(rowFocusProps(focusTargets.prevMvFocus))
                                    .onFocusChanged {
                                        if (it.isFocused) onControlFocused(focusTargets.prevMvFocus, "上一个 MV")
                                    },
                            )
                        }
                        MvCircleButton(
                            icon = "rewind",
                            label = "快退 10 秒",
                            onClick = { onStepBy(-10_000) },
                            enabled = controlsEnabled && canSeek,
                            size = deckButtonSize,
                            modifier = Modifier.focusRequester(focusTargets.rewindFocus)
                                .then(rowFocusProps(focusTargets.rewindFocus))
                                .onFocusChanged {
                                    if (it.isFocused) onControlFocused(focusTargets.rewindFocus, "快退 10 秒")
                                },
                        )
                        PlayButton(
                            playing = playIntent && !ended,
                            onClick = onTogglePlayback,
                            enabled = controlsEnabled,
                            cinemaSurface = true,
                            modifier = Modifier.focusRequester(focusTargets.playFocus)
                                .then(rowFocusProps(focusTargets.playFocus))
                                .onFocusChanged {
                                    if (it.isFocused) {
                                        onControlFocused(
                                            focusTargets.playFocus,
                                            if (ended) "重新播放" else if (playIntent) "暂停" else "播放",
                                        )
                                    }
                                },
                        )
                        MvCircleButton(
                            icon = "forward",
                            label = "快进 10 秒",
                            onClick = { onStepBy(10_000) },
                            enabled = controlsEnabled && canSeek,
                            size = deckButtonSize,
                            modifier = Modifier.focusRequester(focusTargets.forwardFocus)
                                .then(rowFocusProps(focusTargets.forwardFocus))
                                .onFocusChanged {
                                    if (it.isFocused) onControlFocused(focusTargets.forwardFocus, "快进 10 秒")
                                },
                        )
                        if (hasNextMv) {
                            MvCircleButton(
                                icon = "next",
                                label = "下一个 MV",
                                onClick = onNextMv,
                                enabled = controlsEnabled,
                                size = deckButtonSize,
                                modifier = Modifier.focusRequester(focusTargets.nextMvFocus)
                                    .then(rowFocusProps(focusTargets.nextMvFocus))
                                    .onFocusChanged {
                                        if (it.isFocused) onControlFocused(focusTargets.nextMvFocus, "下一个 MV")
                                    },
                            )
                        }
                    }
                }
                val rightCluster = @Composable { rowModifier: Modifier, spacing: Dp ->
                    Row(
                        rowModifier,
                        horizontalArrangement = Arrangement.spacedBy(spacing, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MvCircleButton(
                            icon = "undo",
                            label = "从头播放",
                            onClick = onRestart,
                            enabled = controlsEnabled,
                            size = deckButtonSize,
                            modifier = Modifier.focusRequester(focusTargets.restartFocus)
                                .then(rowFocusProps(focusTargets.restartFocus))
                                .onFocusChanged {
                                    if (it.isFocused) onControlFocused(focusTargets.restartFocus, "从头播放")
                                },
                        )
                        MoreDots(
                            onClick = onOpenMenu,
                            enabled = controlsEnabled,
                            size = deckButtonSize,
                            cinemaSurface = true,
                            modifier = Modifier.focusRequester(focusTargets.moreFocus)
                                .then(rowFocusProps(focusTargets.moreFocus))
                                .onFocusChanged {
                                    if (it.isFocused) onControlFocused(focusTargets.moreFocus, "更多 · 倍速、画面比例与循环")
                                },
                        )
                    }
                }
                if (narrowDeck) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        backCluster()
                        transportCluster(6.dp)
                        rightCluster(Modifier, 6.dp)
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                            backCluster()
                        }
                        transportCluster(14.dp)
                        rightCluster(Modifier.weight(1f), 10.dp)
                    }
                }
            }
        }
    }
}

@Composable
private fun MvHeaderPill(text: String, tint: Color) {
    Text(
        text,
        color = tint,
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.clip(RoundedCornerShape(6.dp))
            .background(Color.White.copy(alpha = .08f))
            .border(1.dp, tint.copy(alpha = .28f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}
