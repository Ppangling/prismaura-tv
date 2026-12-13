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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.AuraBrand
import tv.prism.ui.widgets.AuraClock
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismPagePadding
import tv.prism.ui.widgets.prismOpticalSurface
import tv.prism.ui.widgets.rememberVisualFocusActive

internal enum class MvFocusedSlot {
    Rail,
    Back,
    PrevMv,
    Rewind,
    Play,
    Forward,
    NextMv,
    Restart,
    More,
}

internal fun deriveMvFocusHint(
    slot: MvFocusedSlot?,
    inTouchMode: Boolean,
    canSeek: Boolean,
    ended: Boolean,
    playIntent: Boolean,
    seekNotice: Boolean,
    repeatingSeek: Boolean,
    dragging: Boolean,
): String {
    val livePlayLabel = if (ended) "重新播放" else if (playIntent) "暂停" else "播放"
    return when {
        seekNotice -> "当前 MV 暂不支持跳转"
        repeatingSeek || dragging -> "松开即可跳转"
        ended -> if (inTouchMode) "播放结束 · 轻点播放重播" else "播放结束 · 按确定重新播放"
        inTouchMode -> ""
        else -> when (slot) {
            MvFocusedSlot.Rail -> if (canSeek) {
                "← → 快进快退 · 长按连续拖动 · 确定$livePlayLabel"
            } else {
                "确定$livePlayLabel · ↓ 更多控制"
            }
            MvFocusedSlot.Back -> "返回音乐播放页"
            MvFocusedSlot.PrevMv -> "上一个 MV"
            MvFocusedSlot.Rewind -> "快退 10 秒"
            MvFocusedSlot.Play -> livePlayLabel
            MvFocusedSlot.Forward -> "快进 10 秒"
            MvFocusedSlot.NextMv -> "下一个 MV"
            MvFocusedSlot.Restart -> "从头播放"
            MvFocusedSlot.More -> "更多 · 倍速、画面比例与循环"
            null -> ""
        }
    }
}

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
    val viewport = LocalPrismViewport.current
    val lyricBottomInset by animateDpAsState(
        if (chrome && !hasError) (if (viewport.isShortHeight) 142.dp else 198.dp) else (if (viewport.isShortHeight) 28.dp else 44.dp),
        tween(if (motion) 220 else 0, easing = FastOutSlowInEasing),
        label = "mv lyric offset",
    )
    AnimatedVisibility(
        visible = activeLine != null && firstFrame,
        enter = fadeIn(tween(if (motion) 180 else 0)),
        exit = fadeOut(tween(if (motion) 180 else 0)),
        modifier = Modifier.align(Alignment.BottomCenter)
            .then(bottomHudInsets)
            .padding(horizontal = if (viewport.isCompactWidth) 20.dp else 64.dp)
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
    val viewport = LocalPrismViewport.current
    val compactError = viewport.isShortHeight || viewport.isCompactWidth
    val errorShape = RoundedCornerShape(20.dp)
    Column(
        Modifier.align(Alignment.Center)
            .then(allHudInsets)
            .then(if (!isTv) Modifier.padding(horizontal = 16.dp) else Modifier)
            .widthIn(min = if (isTv && !compactError) 420.dp else 0.dp, max = 560.dp)
            .fillMaxWidth()
            .prismOpticalSurface(errorShape, c, isDialog = true)
            .padding(if (compactError) 18.dp else 28.dp),
        verticalArrangement = Arrangement.spacedBy(if (compactError) 12.dp else 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(c.accent.copy(alpha = .12f)),
                contentAlignment = Alignment.Center,
            ) {
                Glyph("mv", Modifier.size(22.dp), c.accent)
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("MV 暂不可用", color = c.foreground, fontSize = if (compactError) 18.sp else 20.sp, fontWeight = FontWeight.Medium)
                if (title.isNotBlank()) {
                    Text(title, color = c.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Text(error, color = c.muted, fontSize = 14.sp, lineHeight = 20.sp, maxLines = if (compactError) 2 else 4, overflow = TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PrismAction("重试", onRetry, Modifier.heightIn(min = if (compactError) 40.dp else 46.dp).focusRequester(retryFocus), primary = true, icon = "refresh", compact = compactError)
            PrismAction("返回音乐", onLeave, Modifier.heightIn(min = if (compactError) 40.dp else 46.dp), icon = "back", compact = compactError)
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
    val viewport = LocalPrismViewport.current
    AnimatedVisibility(
        visible,
        enter = fadeIn(tween(if (motion) 180 else 0)),
        exit = fadeOut(tween(if (motion) 180 else 0)),
        modifier = Modifier.align(Alignment.TopCenter),
    ) {
        BoxWithConstraints(
            Modifier.fillMaxWidth().heightIn(min = if (viewport.isShortHeight) 72.dp else 124.dp)
                .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .82f), Color.Black.copy(alpha = .32f), Color.Transparent))),
        ) {
            val narrowHeader = !viewport.isExpandedWidth || maxWidth < 840.dp
            val iconOnlyBrand = maxWidth < 380.dp || viewport.isUltraNarrowWidth
            val headerPadX = when {
                maxWidth < 360.dp -> 12.dp
                maxWidth < 460.dp -> 16.dp
                maxWidth < 600.dp -> 20.dp
                else -> PrismPagePadding
            }
            val headerPadY = when {
                viewport.isShortHeight -> 10.dp
                narrowHeader -> 14.dp
                else -> 20.dp
            }
            Row(
                Modifier.fillMaxWidth()
                    .then(topHudInsets)
                    .padding(
                        start = headerPadX,
                        end = headerPadX,
                        top = headerPadY,
                        bottom = headerPadY,
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (narrowHeader) 8.dp else 12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (iconOnlyBrand) 6.dp else 8.dp),
                ) {
                    AuraBrand(compact = true, iconOnly = iconOnlyBrand)
                    Text(
                        "MV",
                        color = c.accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.sp,
                        maxLines = 1,
                        modifier = Modifier.clip(RoundedCornerShape(50))
                            .background(c.accent.copy(alpha = .12f))
                            .border(1.dp, c.accent.copy(alpha = .32f), RoundedCornerShape(50))
                            .padding(horizontal = if (iconOnlyBrand) 7.dp else 9.dp, vertical = 3.dp),
                    )
                }
                Row(
                    Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (narrowHeader) 6.dp else 10.dp, Alignment.End),
                ) {
                    if (!narrowHeader && loopOne) MvHeaderPill("单曲循环", c.accent)
                    if (speed != 1.0f && (!iconOnlyBrand || qualityBadge == null)) MvHeaderPill(mvSpeedLabel(speed), c.accent)
                    if (!narrowHeader && fillScreen) MvHeaderPill("铺满", c.foreground.copy(alpha = .85f))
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
                            .padding(horizontal = if (narrowHeader) 8.dp else 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            Modifier.size(6.dp).clip(CircleShape)
                                .background(if (advancing && !ended) c.accent else c.muted.copy(alpha = .6f)),
                        )
                        Text(
                            statusSummary,
                            color = c.foreground.copy(alpha = .9f),
                            fontSize = if (narrowHeader) 11.sp else 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (!narrowHeader) {
                        Box(Modifier.width(1.dp).height(10.dp).background(Color.White.copy(alpha = .16f)))
                        AuraClock()
                    }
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
    val viewport = LocalPrismViewport.current
    // Crisp floating scrub timestamp & delta pill anchored above the progress rail (zero frame mismatch, zero jump).
    var lastPreviewTarget by remember(progressKey) { mutableStateOf<Long?>(null) }
    if (preview != null) lastPreviewTarget = preview
    val pillEdgePad = when {
        viewport.isUltraNarrowWidth -> 12.dp
        viewport.isCompactWidth -> 16.dp
        else -> PrismPagePadding
    }
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(if (motion) 120 else 0)) + scaleIn(tween(if (motion) 140 else 0), initialScale = .94f),
        exit = fadeOut(tween(if (motion) 140 else 0)) + scaleOut(tween(if (motion) 140 else 0), targetScale = .96f),
        modifier = Modifier.align(Alignment.BottomCenter)
            .fillMaxWidth()
            .then(bottomHudInsets)
            .padding(
                start = pillEdgePad,
                end = pillEdgePad,
                bottom = if (viewport.isShortHeight) 132.dp else 178.dp,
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
            val pillWidth = 136.dp.coerceAtMost(maxWidth)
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
    focusedSlot: MvFocusedSlot?,
    focusTargets: MvFocusTargets,
    bottomHudInsets: Modifier,
    hasPrevMv: Boolean,
    hasNextMv: Boolean,
    onSlotFocusChanged: (MvFocusedSlot, Boolean, FocusRequester) -> Unit,
    onSeekTo: (Long) -> Unit,
    onScrubPreview: (Long?) -> Unit,
    onScrubDragging: (Boolean) -> Unit,
    onInteraction: () -> Unit,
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
    val viewport = LocalPrismViewport.current
    val inTouchMode = rememberInTouchMode()
    val controlsEnabled = chrome && !closing && !menuOpen
    val visualRailFocused = rememberVisualFocusActive(railFocused)
    val currentCanSeek by rememberUpdatedState(canSeek && controlsEnabled)
    val currentDuration by rememberUpdatedState(duration)
    val currentOnSeekTo by rememberUpdatedState(onSeekTo)
    val currentOnScrubPreview by rememberUpdatedState(onScrubPreview)
    val currentOnScrubDragging by rememberUpdatedState(onScrubDragging)
    val currentOnInteraction by rememberUpdatedState(onInteraction)
    AnimatedVisibility(
        visible,
        enter = fadeIn(tween(if (motion) 180 else 0)),
        exit = fadeOut(tween(if (motion) 180 else 0)),
        modifier = Modifier.align(Alignment.BottomCenter),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val deckWidth = maxWidth
            val shortDeck = viewport.isShortHeight
            val deckPadX = when {
                deckWidth < 360.dp -> 12.dp
                deckWidth < 460.dp -> 16.dp
                deckWidth < 600.dp -> 20.dp
                else -> PrismPagePadding
            }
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
                        start = deckPadX,
                        end = deckPadX,
                        top = if (shortDeck) 22.dp else 52.dp,
                        bottom = if (shortDeck) 10.dp else 20.dp,
                    ),
            ) {
                // Song identity row
                Row(
                    Modifier.fillMaxWidth().padding(bottom = if (shortDeck) 4.dp else 10.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (shortDeck) 1.dp else 3.dp)) {
                        Text(
                            title.ifBlank { "MV" },
                            color = c.foreground,
                            fontSize = if (shortDeck || deckWidth < 360.dp) 18.sp else 22.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (artist.isNotBlank() && !viewport.isUltraShortHeight) {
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
                    Modifier.fillMaxWidth().height(if (shortDeck) 24.dp else 28.dp).focusRequester(focusTargets.railFocus)
                        .focusProperties { canFocus = chrome && !closing; down = focusTargets.playFocus }
                        .onFocusChanged { onSlotFocusChanged(MvFocusedSlot.Rail, it.isFocused, focusTargets.railFocus) }
                        .then(if (canSeek) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
                        .seekRailPointerInput(
                            key1 = duration,
                            key2 = canSeek,
                            canScrub = { currentCanSeek },
                            durationMs = { currentDuration },
                            onTapWhenDisabled = { currentOnInteraction() },
                            onPreview = { currentOnScrubPreview(it) },
                            onDraggingChange = { currentOnScrubDragging(it) },
                            onInteraction = { currentOnInteraction() },
                            onCommitSeek = { currentOnSeekTo(it) },
                        )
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
                        focused = visualRailFocused,
                        playing = advancing && chrome,
                        modifier = Modifier.fillMaxWidth(),
                        buffered = { if (duration > 0) buffered.toFloat() / duration else 0f },
                    )
                }

                // Timestamps + live derived contextual center hint (Invariant 4)
                val centerHint = deriveMvFocusHint(
                    slot = focusedSlot,
                    inTouchMode = inTouchMode,
                    canSeek = canSeek,
                    ended = ended,
                    playIntent = playIntent,
                    seekNotice = seekNotice,
                    repeatingSeek = repeatingSeek,
                    dragging = dragging,
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(time, color = c.foreground.copy(alpha = .85f), fontSize = 12.sp, style = TextStyle(fontFeatureSettings = "tnum"))
                    Text(
                        centerHint,
                        color = if (seekNotice || repeatingSeek || dragging) c.accent else c.accent.copy(alpha = .72f),
                        fontSize = 11.sp,
                        letterSpacing = .8.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f).padding(horizontal = if (deckWidth < 360.dp) 8.dp else 16.dp),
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
                BoxWithConstraints(Modifier.fillMaxWidth().padding(top = if (shortDeck) 6.dp else 10.dp)) {
                    val availRowW = maxWidth
                    val narrowDeck = availRowW < 660.dp
                    val iconCount = 5 + (if (hasPrevMv) 1 else 0) + (if (hasNextMv) 1 else 0)
                    val narrowGap = when {
                        availRowW < 290.dp -> 2.dp
                        availRowW < 360.dp -> 4.dp
                        else -> 6.dp
                    }
                    val playExtra = if (availRowW < 340.dp) 6.dp else 10.dp
                    val fitIconSize = ((availRowW - narrowGap * (iconCount + 1) - playExtra) / (iconCount + 1))
                        .coerceAtLeast(24.dp)
                    val deckButtonSize = when {
                        !narrowDeck && !shortDeck -> if (deviceProfile.touchFirst) 48.dp else 44.dp
                        availRowW < 340.dp -> minOf(36.dp, fitIconSize)
                        availRowW < 400.dp -> minOf(36.dp, fitIconSize)
                        else -> minOf(38.dp, fitIconSize)
                    }
                    val playButtonSize = when {
                        !narrowDeck && !shortDeck -> 58.dp
                        else -> deckButtonSize + playExtra
                    }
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
                                    onSlotFocusChanged(MvFocusedSlot.Back, it.isFocused, focusTargets.backFocus)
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
                                            onSlotFocusChanged(MvFocusedSlot.PrevMv, it.isFocused, focusTargets.prevMvFocus)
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
                                        onSlotFocusChanged(MvFocusedSlot.Rewind, it.isFocused, focusTargets.rewindFocus)
                                    },
                            )
                            PlayButton(
                                playing = playIntent && !ended,
                                onClick = onTogglePlayback,
                                enabled = controlsEnabled,
                                cinemaSurface = true,
                                size = playButtonSize,
                                modifier = Modifier.focusRequester(focusTargets.playFocus)
                                    .then(rowFocusProps(focusTargets.playFocus))
                                    .onFocusChanged {
                                        onSlotFocusChanged(MvFocusedSlot.Play, it.isFocused, focusTargets.playFocus)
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
                                        onSlotFocusChanged(MvFocusedSlot.Forward, it.isFocused, focusTargets.forwardFocus)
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
                                            onSlotFocusChanged(MvFocusedSlot.NextMv, it.isFocused, focusTargets.nextMvFocus)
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
                                        onSlotFocusChanged(MvFocusedSlot.Restart, it.isFocused, focusTargets.restartFocus)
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
                                        onSlotFocusChanged(MvFocusedSlot.More, it.isFocused, focusTargets.moreFocus)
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
                            transportCluster(narrowGap)
                            rightCluster(Modifier, narrowGap)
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
}

@Composable
private fun MvHeaderPill(text: String, tint: Color) {
    Text(
        text,
        color = tint,
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(6.dp))
            .background(Color.White.copy(alpha = .08f))
            .border(1.dp, tint.copy(alpha = .28f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}
