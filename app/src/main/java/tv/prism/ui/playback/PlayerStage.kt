package tv.prism.ui.playback

import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import tv.prism.ui.LocalPrismViewport
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import tv.prism.library.Song
import tv.prism.lyrics.LyricLine
import tv.prism.playback.PlaybackPhase
import tv.prism.playback.effectivePlaybackArtwork
import tv.prism.sources.MusicPlatform
import tv.prism.ui.widgets.AuraOrbit
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.focusedMarquee
import tv.prism.ui.widgets.headlineVisualUnits
import tv.prism.ui.widgets.pointerTapWithPress
import kotlin.math.PI
import kotlin.math.sin

internal data class PrismPlayerStageMetrics(
    val innerW: Dp,
    val innerH: Dp,
    val compactHeight: Boolean,
    val ultraShort: Boolean,
    val narrowChrome: Boolean,
    val ultraNarrow: Boolean,
    val effPadX: Dp,
    val effPadTop: Dp,
    val effPadBottom: Dp,
    val stageTop: Dp,
    val stageBottom: Dp,
    val stageH: Dp,
    val portraitStack: Boolean,
    val canTogglePortraitCover: Boolean,
    val defaultPortraitCoverOnly: Boolean,
    val effectiveShowLyricPane: Boolean,
    val centeredCover: Boolean,
    val compactLyricsHeader: Boolean,
    val carHorizontalSplit: Boolean,
    val compactIdentity: Boolean,
    val identityGap: Dp,
    val artSize: Dp,
    val lockupText: Dp,
    val columnWidth: Dp,
    val identityX: Dp,
    val identityY: Dp,
    val lyricLeft: Dp,
    val lyricTop: Dp,
    val lyricWidth: Dp,
    val lyricHeight: Dp,
)

@Composable
internal fun rememberPrismPlayerStageMetrics(
    w: Dp,
    h: Dp,
    insetStart: Dp,
    insetEnd: Dp,
    insetTop: Dp,
    insetBottom: Dp,
    padX: Dp,
    padTop: Dp,
    touchFirst: Boolean,
    showLyricPane: Boolean,
    portraitCoverOnlyOverride: Boolean?,
    motion: Boolean,
    title: String,
    artistName: String?,
    qualityText: String,
    hasPlatform: Boolean,
    priorityStatusHeadline: String = "",
    priorityStatusHasIndicator: Boolean = false,
    hasPlaybackStatusStage: Boolean = false,
): PrismPlayerStageMetrics {
    val innerW = if (insetStart == 0.dp && insetEnd == 0.dp) w else (w - insetStart - insetEnd).coerceAtLeast(240.dp)
    val innerH = if (insetTop == 0.dp && insetBottom == 0.dp) h else (h - insetTop - insetBottom).coerceAtLeast(180.dp)
    val compactHeight = innerH < 520.dp
    val ultraShort = innerH < 360.dp
    val narrowChrome = innerW < 600.dp
    val ultraNarrow = innerW < 460.dp
    val effPadX = when {
        ultraNarrow -> 16.dp
        narrowChrome -> 20.dp
        else -> padX
    }
    val effPadTop = when {
        ultraShort -> 6.dp
        compactHeight -> 10.dp
        else -> padTop
    }
    val effPadBottom = when {
        ultraShort -> 6.dp
        compactHeight -> 12.dp
        else -> 20.dp
    }
    val viewport = LocalPrismViewport.current
    val topTarget = if (touchFirst) viewport.playerTouchTarget else 40.dp
    // Keep the cover stationary when a narrow-screen action hint appears.
    val hintReserve = if (ultraNarrow) with(LocalDensity.current) { 18.sp.toDp() } else 0.dp
    val topChromeReserve = effPadTop * 2 + topTarget + hintReserve + (if (ultraShort) 4.dp else 8.dp)
    val bottomChromeReserve = effPadBottom + when {
        touchFirst -> viewport.playerTouchRail + (if (ultraShort) 2.dp else 8.dp) +
            (if (ultraShort || narrowChrome) viewport.playerTouchPlay else 62.dp) + 4.dp
        ultraShort -> 84.dp
        ultraNarrow -> 104.dp
        else -> 108.dp
    }
    val stageTop = insetTop + topChromeReserve
    val stageBottom = h - insetBottom - bottomChromeReserve
    val stageH = (stageBottom - stageTop).coerceAtLeast(88.dp)
    val portraitStack = ultraNarrow && stageH >= 190.dp
    val canTogglePortraitCover = portraitStack && stageH >= 240.dp && showLyricPane && !hasPlaybackStatusStage
    // On mainstream portrait phones (>= ~640dp height, stageH >= 390dp), open directly into the
    // Room-06.3 centered cover + .phoneTitle layout; on short portrait boxes
    // keep full lyrics first so compact toggling preserves existing behavior.
    val defaultPortraitCoverOnly = canTogglePortraitCover && stageH >= 360.dp
    val effectivePortraitCoverOnly = portraitCoverOnlyOverride ?: defaultPortraitCoverOnly
    val effectiveShowLyricPane = if (hasPlaybackStatusStage) {
        !portraitStack
    } else {
        showLyricPane && !(canTogglePortraitCover && effectivePortraitCoverOnly)
    }
    val centeredCover = if (hasPlaybackStatusStage) portraitStack else !effectiveShowLyricPane
    val compactLyricsHeader = !hasPlaybackStatusStage && ultraNarrow && effectiveShowLyricPane
    val carHorizontalSplit = !portraitStack && !compactLyricsHeader && effectiveShowLyricPane && (ultraShort || stageH < 205.dp)
    val compactIdentity = stageH < 215.dp
    val density = LocalDensity.current
    val fontScale = density.fontScale.coerceAtLeast(1f)
    val identityGap = if (compactHeight) 10.dp else 14.dp
    val sleeveBig = when {
        portraitStack -> {
            val baseReserve = if (canTogglePortraitCover) 172.dp else 148.dp
            val reserveBelowCover = baseReserve * fontScale
            val maxPortraitArt = if (stageH < 410.dp) 224.dp else 296.dp
            minOf(innerW * .72f, (stageH - reserveBelowCover).coerceAtLeast(76.dp)).coerceIn(76.dp, maxPortraitArt)
        }
        compactHeight -> minOf(innerW * .29f, (stageH - 12.dp).coerceAtLeast(96.dp))
        else -> minOf(innerW * .30f, innerH * .52f)
    }
    val longSplitTitle = remember(title) { headlineVisualUnits(title) > 18 }
    val splitTitleReserve = if (longSplitTitle) 84.dp else 64.dp
    val sleeveSmall = when {
        carHorizontalSplit -> (stageH - 14.dp).coerceIn(72.dp, 128.dp)
        compactHeight -> minOf(innerW * .30f, (stageH - splitTitleReserve - identityGap).coerceAtLeast(96.dp))
        else -> minOf(innerW * .305f, innerH * .54f, (stageH - splitTitleReserve - identityGap).coerceAtLeast(96.dp))
    }
    val columnWidth = when {
        carHorizontalSplit -> minOf(innerW * .43f, sleeveSmall + 16.dp + 220.dp)
        compactHeight -> minOf(innerW * .34f, maxOf(sleeveSmall + if (longSplitTitle) 36.dp else 16.dp, 196.dp))
        else -> maxOf(sleeveSmall, minOf(innerW * .34f, sleeveSmall + if (longSplitTitle) 48.dp else 28.dp))
    }
    val splitLockupHeight = when {
        carHorizontalSplit -> sleeveSmall
        longSplitTitle -> sleeveSmall + identityGap + 78.dp
        else -> sleeveSmall + identityGap + 56.dp
    }
    val identityTop = stageTop + ((stageH - splitLockupHeight) / 2).coerceAtLeast(0.dp)
    val artSize by animateDpAsState(
        if (centeredCover) sleeveBig else sleeveSmall,
        tween(if (motion) 460 else 0, easing = FastOutSlowInEasing), label = "sleeve",
    )
    val textMax = minOf(innerW * .42f, 480.dp)
    val measurer = rememberTextMeasurer()
    val centeredTitleTypo = remember(title, compactIdentity) {
        resolvePlayerTitleTypography(title = title, stacked = true, compact = compactIdentity)
    }
    val centeredTitleStyle = TextStyle(
        fontSize = centeredTitleTypo.fontSize,
        lineHeight = centeredTitleTypo.lineHeight,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.4).sp,
    )
    val lockupText = remember(
        measurer, density, title, artistName, qualityText, hasPlatform,
        priorityStatusHeadline, priorityStatusHasIndicator, textMax, compactIdentity, centeredCover, centeredTitleTypo,
    ) {
        with(density) {
            val constraints = Constraints(maxWidth = textMax.roundToPx())
            val titleWidth = measurer.measure(
                title, centeredTitleStyle, maxLines = centeredTitleTypo.maxLines, constraints = constraints,
            ).size.width
            val artistWidth = artistName?.let {
                measurer.measure(it, TextStyle(fontSize = if (compactIdentity) 12.5.sp else 14.5.sp), maxLines = 1, constraints = constraints).size.width
            } ?: 0
            val pillWidth = if (qualityText.isNotBlank()) {
                val basePill = minOf(
                    124.dp.roundToPx(),
                    measurer.measure(qualityText, TextStyle(fontSize = 11.sp), maxLines = 1, constraints = constraints).size.width +
                        (if (hasPlatform) 44.dp else 26.dp).roundToPx(),
                )
                if (compactIdentity && centeredCover) basePill + 108.dp.roundToPx() else basePill
            } else 0
            val statusWidth = if (centeredCover && priorityStatusHeadline.isNotBlank()) {
                val style = TextStyle(fontSize = if (compactIdentity) 11.5.sp else 13.sp)
                val textWidth = measurer.measure(priorityStatusHeadline, style, maxLines = 2, constraints = constraints).size.width
                textWidth + (if (priorityStatusHasIndicator) 14.dp else 4.dp).roundToPx()
            } else 0
            maxOf(titleWidth.toDp(), artistWidth.toDp(), pillWidth.toDp(), statusWidth.toDp(), 148.dp).coerceAtMost(textMax)
        }
    }
    val identityMargin = if (carHorizontalSplit) {
        insetStart + effPadX
    } else {
        insetStart + effPadX + (innerW * .022f).coerceIn(4.dp, 24.dp)
    }
    val layoutFraction by animateFloatAsState(
        if (centeredCover) 1f else 0f,
        tween(if (motion) 460 else 0, easing = FastOutSlowInEasing), label = "cover layout",
    )
    val centerX = (insetStart + (innerW - (sleeveBig + 40.dp + lockupText)) / 2).coerceAtLeast(insetStart + 16.dp)
    val identityX = if (portraitStack && centeredCover) {
        insetStart + (innerW - sleeveBig) / 2
    } else {
        identityMargin + (centerX - identityMargin) * layoutFraction
    }
    val identityY by animateDpAsState(
        if (centeredCover) {
            if (compactHeight) stageTop + ((stageH - sleeveBig) / 2).coerceAtLeast(0.dp)
            else stageTop + ((stageH - sleeveBig) / 2).coerceAtLeast(0.dp)
        } else identityTop,
        tween(if (motion) 460 else 0, easing = FastOutSlowInEasing), label = "identity y",
    )
    val splitGutter = if (carHorizontalSplit) 24.dp else (innerW * .045f).coerceIn(22.dp, 48.dp)
    val freeLeft = identityMargin + columnWidth + splitGutter
    val freeRight = w - insetEnd - effPadX
    val freeWidth = (freeRight - freeLeft).coerceAtLeast(160.dp)
    val lyricWidth = when {
        compactLyricsHeader -> (innerW - effPadX * 2).coerceAtLeast(160.dp)
        carHorizontalSplit -> freeWidth
        else -> minOf(freeWidth, innerW * .50f)
    }
    val lyricLeft = when {
        compactLyricsHeader -> insetStart + effPadX
        carHorizontalSplit -> freeLeft
        else -> freeLeft + ((freeWidth - lyricWidth) * .35f).coerceAtLeast(0.dp)
    }
    val lyricTop = when {
        compactLyricsHeader -> stageTop + 60.dp
        compactHeight || carHorizontalSplit -> stageTop
        else -> stageTop + (stageH * .04f)
    }
    val lyricHeight = when {
        compactLyricsHeader -> (stageH - 60.dp).coerceAtLeast(1.dp)
        compactHeight || carHorizontalSplit -> stageH
        else -> (stageH * .92f).coerceAtMost((stageBottom - lyricTop).coerceAtLeast(96.dp))
    }
    return PrismPlayerStageMetrics(
        innerW = innerW,
        innerH = innerH,
        compactHeight = compactHeight,
        ultraShort = ultraShort,
        narrowChrome = narrowChrome,
        ultraNarrow = ultraNarrow,
        effPadX = effPadX,
        effPadTop = effPadTop,
        effPadBottom = effPadBottom,
        stageTop = stageTop,
        stageBottom = stageBottom,
        stageH = stageH,
        portraitStack = portraitStack,
        canTogglePortraitCover = canTogglePortraitCover,
        defaultPortraitCoverOnly = defaultPortraitCoverOnly,
        effectiveShowLyricPane = effectiveShowLyricPane,
        centeredCover = centeredCover,
        compactLyricsHeader = compactLyricsHeader,
        carHorizontalSplit = carHorizontalSplit,
        compactIdentity = compactIdentity,
        identityGap = identityGap,
        artSize = artSize,
        lockupText = lockupText,
        columnWidth = columnWidth,
        identityX = identityX,
        identityY = identityY,
        lyricLeft = lyricLeft,
        lyricTop = lyricTop,
        lyricWidth = lyricWidth,
        lyricHeight = lyricHeight,
    )
}

@Composable
internal fun PlayerCoverAndIdentityStage(
    song: Song?,
    title: String,
    artistName: String?,
    sourceLabel: String = "",
    qualityText: String,
    platform: MusicPlatform?,
    lyrics: List<LyricLine> = emptyList(),
    activeLyric: Int = -1,
    stageStatus: PlayerStageStatus,
    centeredCover: Boolean,
    portraitStack: Boolean,
    compactLyricsHeader: Boolean,
    carHorizontalSplit: Boolean = false,
    compactIdentity: Boolean,
    playing: Boolean,
    motion: Boolean,
    occluded: Boolean = false,
    stageWidth: Dp,
    stageHeight: Dp,
    stageTop: Dp,
    availStageHeight: Dp,
    effPadX: Dp,
    identityX: Dp,
    identityY: Dp,
    artSize: Dp,
    identityGap: Dp,
    lockupText: Dp,
    columnWidth: Dp,
    entranceProgress: () -> Float,
    chromeEnabled: Boolean = true,
    onTogglePortraitCover: (() -> Unit)? = null,
    onOtherSources: (() -> Unit)? = null,
    phase: PlaybackPhase = PlaybackPhase.Ready,
    playbackDetail: String = "",
    favorite: Boolean = false,
    qualityLabel: String = "",
    favFocus: FocusRequester? = null,
    stagePrimaryFocus: FocusRequester? = null,
    stageSecondaryFocus: FocusRequester? = null,
    stageUpFocus: FocusRequester? = null,
    stageDownFocus: FocusRequester? = null,
    rememberControl: ((FocusRequester) -> Modifier)? = null,
    onFavorite: (() -> Unit)? = null,
    onRetryOrPlay: (() -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val isLight = c.background.luminance() > .5f
    val allowHardwareBreath = Build.VERSION.SDK_INT >= 29
    // Strictly Failed / Finished only — transient Buffering/Loading (e.g. during seek) must never flip
    // the stage layout or displace cover/lyrics with PlayerStatusPane.
    val isPlaybackStatusStage = phase == PlaybackPhase.Failed || phase == PlaybackPhase.Finished
    val quietBreathing = centeredCover && !isPlaybackStatusStage && stageStatus.isQuietBreathing
    val auraAlpha by animateFloatAsState(
        if (quietBreathing) 1f else 0f,
        tween(if (motion && tier != AuraVisualTier.Lite && allowHardwareBreath) 560 else 0, easing = FastOutSlowInEasing),
        label = "standard quiet aura",
    )
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val breathPhase = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(quietBreathing, playing, motion, tier, allowHardwareBreath, lifecycle) {
        if (!quietBreathing || !playing || !motion || tier == AuraVisualTier.Lite || !allowHardwareBreath) return@LaunchedEffect
        val stepMs = 1_000L / 24L
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val startMs = android.os.SystemClock.uptimeMillis()
            while (true) {
                val elapsedSec = (android.os.SystemClock.uptimeMillis() - startMs) / 1_000f
                breathPhase.floatValue = elapsedSec * (2f * PI.toFloat() / 7.8f)
                kotlinx.coroutines.delay(stepMs)
            }
        }
    }

    val textSettleProgress: () -> Float = {
        val s = ((entranceProgress() - .54f) / .46f).coerceIn(0f, 1f)
        s * s * (3f - 2f * s)
    }
    val textAlpha: () -> Float = {
        (textSettleProgress() * 1.18f).coerceIn(0f, 1f)
    }
    val identityTextMotion = Modifier.graphicsLayer {
        val s = textSettleProgress()
        translationY = 10.dp.toPx() * (1f - s)
    }
    val occludedSemantics = if (occluded) Modifier.clearAndSetSemantics {} else Modifier
    val currentToggleCover by rememberUpdatedState(onTogglePortraitCover)

    // 1) Ultra-narrow portrait window WITH full lyrics: compact horizontal track header above full-width RollingLyrics.
    if (compactLyricsHeader && !isPlaybackStatusStage) {
        Row(
            Modifier.offset { IntOffset(effPadX.roundToPx(), stageTop.roundToPx()) }
                .fillMaxWidth()
                .padding(end = effPadX * 2)
                .height(54.dp)
                .then(
                    if (onTogglePortraitCover != null) {
                        Modifier.focusProperties { canFocus = false }
                            .clip(RoundedCornerShape(12.dp))
                            .semantics(mergeDescendants = true) {
                                role = Role.Button
                                contentDescription = "封面"
                                onClick { currentToggleCover?.invoke(); true }
                            }
                            .pointerTapWithPress { currentToggleCover?.invoke() }
                    } else Modifier,
                )
                .then(identityTextMotion)
                .then(occludedSemantics),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PlayerStageCover(song = song, motion = motion, modifier = Modifier.size(48.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                AnimatedTrackTitle(trackKey = song?.key, title = title, motion = motion) { animatedTitle ->
                    Text(
                        animatedTitle,
                        modifier = Modifier.fillMaxWidth().focusedMarquee(true),
                        color = c.foreground,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.25).sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val sub = listOfNotNull(
                    artistName,
                    sourceLabel.ifBlank { qualityText }.takeIf(String::isNotBlank),
                ).joinToString(" · ")
                if (sub.isNotBlank()) {
                    Text(
                        sub,
                        color = c.muted,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        return
    }

    // 1.5) Portrait status stage (.statusSong + single status pane): error / loading / finished.
    if (portraitStack && isPlaybackStatusStage) {
        val statusCoverSize = minOf(
            (stageWidth - effPadX * 2) * 0.54f,
            (availStageHeight * 0.42f - 54.dp).coerceAtLeast(72.dp),
        ).coerceIn(72.dp, 200.dp)
        Column(
            Modifier.offset { IntOffset(0, stageTop.roundToPx()) }
                .fillMaxWidth()
                .height(availStageHeight)
                .padding(horizontal = effPadX)
                .then(occludedSemantics),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (availStageHeight < 380.dp) 12.dp else 20.dp, Alignment.CenterVertically),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                PlayerStageCover(song = song, motion = motion, modifier = Modifier.size(statusCoverSize))
                Spacer(Modifier.height(4.dp))
                AnimatedTrackTitle(
                    trackKey = song?.key,
                    title = title,
                    motion = motion,
                    contentAlignment = Alignment.Center,
                ) { animatedTitle ->
                    Text(
                        text = animatedTitle,
                        color = c.foreground,
                        fontSize = if (availStageHeight < 380.dp) 17.sp else 19.sp,
                        lineHeight = if (availStageHeight < 380.dp) 22.sp else 25.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
                if (!artistName.isNullOrBlank()) {
                    Text(
                        text = artistName,
                        color = c.muted,
                        fontSize = 13.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            PlayerStatusPane(
                phase = phase,
                playbackDetail = playbackDetail,
                playing = playing,
                compact = availStageHeight < 380.dp,
                chromeEnabled = chromeEnabled && !occluded,
                primaryFocus = stagePrimaryFocus,
                secondaryFocus = stageSecondaryFocus,
                upFocus = stageUpFocus,
                downFocus = stageDownFocus,
                rememberControl = rememberControl,
                onOtherSources = onOtherSources,
                onRetryOrPlay = onRetryOrPlay,
            )
        }
        return
    }

    // 2) Narrow portrait cover centerpiece (Room 06.3 `.phoneCover` + `.phoneTitle` with right-aligned favorite heart).
    if (portraitStack && centeredCover) {
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val showInlinePreview = onTogglePortraitCover != null && lyrics.isNotEmpty() && availStageHeight >= 400.dp
        val longPortraitTitle = remember(title) { headlineVisualUnits(title) > 26 }
        val fullPreviewReserve = (if (longPortraitTitle) 224.dp else 196.dp) * fontScale
        val compactPreviewReserve = (if (longPortraitTitle) 182.dp else 156.dp) * fontScale
        val noPreviewReserve = (if (longPortraitTitle) 136.dp else 116.dp) * fontScale
        val compactLyricPreview = showInlinePreview && (availStageHeight - fullPreviewReserve) < 180.dp
        val coverReserve = when {
            !showInlinePreview -> noPreviewReserve
            compactLyricPreview -> compactPreviewReserve
            else -> fullPreviewReserve
        }
        val phoneCoverSize = minOf(artSize, (availStageHeight - coverReserve).coerceAtLeast(112.dp))
        val stackGap = when {
            !showInlinePreview -> 18.dp
            compactLyricPreview -> 10.dp
            else -> 14.dp
        }
        val metaLine = listOfNotNull(
            sourceLabel.takeIf { it.isNotBlank() },
            qualityLabel.ifBlank { qualityText }.takeIf { it.isNotBlank() },
        ).joinToString(" · ")
        Box(
            Modifier.offset { IntOffset(0, stageTop.roundToPx()) }
                .fillMaxWidth()
                .height(availStageHeight)
                .padding(horizontal = effPadX)
                .then(occludedSemantics),
            contentAlignment = Alignment.Center,
        ) {
            if (auraAlpha > 0.01f) {
                QuietBreathingAura(
                    song = song,
                    active = playing,
                    intensity = auraAlpha * .82f,
                    modifier = Modifier.size(phoneCoverSize * 1.85f),
                )
            }
            Column(
                Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(stackGap, Alignment.CenterVertically),
            ) {
                Box(
                    Modifier.weight(1f, fill = false),
                    contentAlignment = Alignment.Center,
                ) {
                    PlayerStageCover(
                        song = song,
                        motion = motion,
                        modifier = Modifier
                            .sizeIn(maxWidth = phoneCoverSize, maxHeight = phoneCoverSize)
                            .aspectRatio(1f, matchHeightConstraintsFirst = true)
                            .then(
                                if (onTogglePortraitCover != null) {
                                    Modifier.focusProperties { canFocus = false }
                                        .semantics(mergeDescendants = true) {
                                            role = Role.Button
                                            contentDescription = "封面"
                                            onClick(label = "查看歌词") { currentToggleCover?.invoke(); true }
                                        }
                                        .pointerTapWithPress { currentToggleCover?.invoke() }
                                } else Modifier,
                            )
                            .graphicsLayer {
                                val pulse = if (quietBreathing && playing && motion && tier != AuraVisualTier.Lite && allowHardwareBreath) {
                                    1f + .014f * sin(breathPhase.floatValue) * auraAlpha
                                } else 1f
                                scaleX = pulse
                                scaleY = pulse
                            },
                    )
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp)
                        .then(identityTextMotion),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(
                        Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        AnimatedTrackTitle(trackKey = song?.key, title = title, motion = motion) { animatedTitle ->
                            val compactStage = availStageHeight < 360.dp
                            val longTitle = remember(animatedTitle) { headlineVisualUnits(animatedTitle) > 26 }
                            Text(
                                text = animatedTitle,
                                color = c.foreground,
                                fontSize = if (compactStage) (if (longTitle) 16.sp else 18.sp) else (if (longTitle) 18.sp else 21.sp),
                                lineHeight = if (compactStage) (if (longTitle) 21.sp else 23.sp) else (if (longTitle) 23.sp else 27.sp),
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = (-0.35).sp,
                                maxLines = if (compactStage) 2 else 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (!artistName.isNullOrBlank()) {
                            Text(
                                text = artistName,
                                color = c.foreground.copy(alpha = .82f),
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (metaLine.isNotBlank()) {
                            Text(
                                text = metaLine,
                                color = c.muted,
                                fontSize = 11.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (onFavorite != null) {
                        PlayerIcon(
                            icon = if (favorite) "heartFilled" else "heart",
                            label = if (favorite) "取消收藏" else "收藏",
                            onClick = onFavorite,
                            active = favorite,
                            size = 44.dp,
                            enabled = chromeEnabled && !occluded,
                            modifier = favFocus?.let { Modifier.focusRequester(it) } ?: Modifier,
                        )
                    }
                }
                if (showInlinePreview) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .focusProperties { canFocus = false }
                            .clip(RoundedCornerShape(12.dp))
                            .semantics(mergeDescendants = true) {
                                role = Role.Button
                                contentDescription = "查看歌词"
                                onClick(label = "查看歌词") { currentToggleCover?.invoke(); true }
                            }
                            .pointerTapWithPress { currentToggleCover?.invoke() }
                            .padding(vertical = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        PortraitLyricPreview(
                            lyrics = lyrics,
                            active = activeLyric,
                            compactSingleLine = compactLyricPreview,
                        )
                    }
                }
            }
        }
        return
    }

    // 2.5) Short landscape car split WITH lyrics / status pane: compact left cover beside title/meta, never crushing height.
    if (carHorizontalSplit) {
        Row(
            Modifier
                .offset { IntOffset(identityX.roundToPx(), stageTop.roundToPx()) }
                .width(columnWidth)
                .height(availStageHeight)
                .then(occludedSemantics),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            PlayerStageCover(song = song, motion = motion, modifier = Modifier.size(artSize))
            IdentityText(
                title = title,
                artistName = artistName,
                stream = if (isPlaybackStatusStage) "" else qualityText,
                platform = if (isPlaybackStatusStage) null else platform,
                status = "",
                stacked = false,
                textAlpha = textAlpha,
                stageStatus = if (isPlaybackStatusStage) null else stageStatus,
                compact = true,
                sourceLabel = if (isPlaybackStatusStage) "" else sourceLabel,
                showStreamBadge = !isPlaybackStatusStage,
                trackKey = song?.key,
                motion = motion,
                modifier = Modifier.weight(1f).then(identityTextMotion),
            )
        }
        return
    }

    // 3) Standard landscape TV / tablet / wide car layout (play4.png / p5.png / pad5.png).
    val sleeveMotion = Modifier.graphicsLayer {
        val e = entranceProgress()
        val appear = (e / .34f).coerceIn(0f, 1f)
        val settle = ((e - .22f) / .58f).coerceIn(0f, 1f)
        val eased = settle * settle * (3f - 2f * settle)
        translationX = (stageWidth / 2 - (identityX + artSize / 2)).toPx() * (1f - eased)
        translationY = (stageHeight / 2 - (identityY + artSize / 2)).toPx() * (1f - eased)
        val pulse = if (quietBreathing && playing && motion && tier != AuraVisualTier.Lite && allowHardwareBreath) {
            1f + .014f * sin(breathPhase.floatValue) * auraAlpha
        } else 1f
        val s = (.94f + .06f * appear) * pulse
        scaleX = s
        scaleY = s
        alpha = appear
    }

    if (auraAlpha > 0.01f) {
        val haloExtent = artSize * 2.05f
        val haloOffsetX = identityX + artSize / 2 - haloExtent / 2
        val haloOffsetY = identityY + artSize / 2 - haloExtent / 2
        QuietBreathingAura(
            song = song,
            active = playing,
            intensity = auraAlpha * .88f,
            modifier = Modifier
                .offset { IntOffset(haloOffsetX.roundToPx(), haloOffsetY.roundToPx()) }
                .size(haloExtent),
        )
        val orbitExtent = artSize + 34.dp
        val orbitOffsetX = identityX - 17.dp
        val orbitOffsetY = identityY - 17.dp
        AuraOrbit(
            Modifier
                .offset { IntOffset(orbitOffsetX.roundToPx(), orbitOffsetY.roundToPx()) }
                .size(orbitExtent)
                .alpha(auraAlpha * (if (isLight) .32f else .46f)),
            active = playing && motion && tier != AuraVisualTier.Lite && allowHardwareBreath,
        )
    }

    Box(Modifier.offset { IntOffset(identityX.roundToPx(), identityY.roundToPx()) }.size(artSize).then(sleeveMotion).then(occludedSemantics)) {
        PlayerStageCover(song = song, motion = motion, modifier = Modifier.fillMaxSize())
    }
    if (centeredCover) {
        // Use the full available stage height rather than clipping to artSize so ultra-wide short
        // car displays (e.g. 960x300 dp) never truncate the bottom quality or lyric status pill.
        val boxHeight = maxOf(artSize, availStageHeight)
        val boxTop = (identityY + artSize / 2 - boxHeight / 2).coerceAtLeast(stageTop)
        Box(
            Modifier.offset { IntOffset((identityX + artSize + 40.dp).roundToPx(), boxTop.roundToPx()) }
                .width(lockupText)
                .heightIn(min = artSize, max = boxHeight)
                .then(identityTextMotion)
                .then(occludedSemantics),
            contentAlignment = Alignment.CenterStart,
        ) {
            IdentityText(
                title = title, artistName = artistName, stream = qualityText,
                platform = platform,
                status = "",
                stacked = true, textAlpha = textAlpha,
                stageStatus = stageStatus,
                playing = playing,
                compact = compactIdentity,
                sourceLabel = sourceLabel,
                trackKey = song?.key,
                motion = motion,
            )
        }
    } else {
        IdentityText(
            title = title,
            artistName = artistName,
            stream = if (isPlaybackStatusStage) "" else qualityText,
            platform = if (isPlaybackStatusStage) null else platform,
            status = "",
            stacked = false,
            textAlpha = textAlpha,
            stageStatus = if (isPlaybackStatusStage) null else stageStatus,
            sourceLabel = if (isPlaybackStatusStage) "" else sourceLabel,
            showStreamBadge = !isPlaybackStatusStage,
            trackKey = song?.key,
            motion = motion,
            modifier = Modifier.offset { IntOffset(identityX.roundToPx(), (identityY + artSize + identityGap).roundToPx()) }
                .width(columnWidth)
                .then(identityTextMotion)
                .then(occludedSemantics),
        )
    }
}

private data class TrackCoverState(
    val key: String?,
    val artwork: String,
    val song: Song?,
) {
    override fun equals(other: Any?): Boolean =
        other is TrackCoverState && key == other.key && artwork == other.artwork

    override fun hashCode(): Int = 31 * (key?.hashCode() ?: 0) + artwork.hashCode()
}

private data class TrackTitleState(
    val key: String?,
    val title: String,
)

/**
 * 250ms cover crossfade keyed strictly on `(song.key, song.artwork)` (`0ms` on Lite / reduced motion).
 * Rapid track skipping automatically targets the latest track without lingering intermediate frames.
 */
@Composable
private fun PlayerStageCover(
    song: Song?,
    motion: Boolean,
    modifier: Modifier = Modifier,
) {
    val tier = LocalAuraVisualTier.current
    val durationMs = if (motion && tier != AuraVisualTier.Lite) 250 else 0
    Crossfade(
        targetState = TrackCoverState(
            key = song?.key,
            artwork = effectivePlaybackArtwork(song),
            song = song,
        ),
        animationSpec = tween(durationMillis = durationMs, easing = FastOutSlowInEasing),
        modifier = modifier,
        label = "player stage cover crossfade",
    ) { state ->
        CoverPlate(state.song, Modifier.fillMaxSize(), animateSwap = false)
    }
}

/**
 * 220ms gentle fade-in + subtle 4.dp upward slide for song title switches (`Lite` / reduced motion cuts instantly).
 */
@Composable
internal fun AnimatedTrackTitle(
    trackKey: String?,
    title: String,
    motion: Boolean,
    modifier: Modifier = Modifier,
    contentAlignment: Alignment = Alignment.CenterStart,
    content: @Composable (String) -> Unit,
) {
    val tier = LocalAuraVisualTier.current
    val animate = motion && tier != AuraVisualTier.Lite
    val slidePx = with(LocalDensity.current) { 4.dp.roundToPx() }
    AnimatedContent(
        targetState = TrackTitleState(key = trackKey ?: title, title = title),
        transitionSpec = {
            if (animate) {
                (fadeIn(tween(220, easing = FastOutSlowInEasing)) +
                    slideInVertically(tween(220, easing = FastOutSlowInEasing)) { slidePx })
                    .togetherWith(fadeOut(tween(140, easing = FastOutSlowInEasing)))
                    .using(SizeTransform(clip = false))
            } else {
                EnterTransition.None.togetherWith(ExitTransition.None)
                    .using(SizeTransform(clip = false))
            }
        },
        contentAlignment = contentAlignment,
        modifier = modifier,
        label = "player track title transition",
    ) { state ->
        content(state.title)
    }
}

/**
 * Returns a draw-phase alpha reader that gently fades lyrics in once the new track's lyrics are ready
 * after a track switch, avoiding a jarring flash on fast track skips (instant on Lite / reduced motion).
 */
@Composable
internal fun rememberLyricTrackRevealAlpha(
    trackKey: String?,
    hasLyrics: Boolean,
    lyricPending: Boolean,
    motion: Boolean,
): () -> Float {
    val tier = LocalAuraVisualTier.current
    val lyricsReady = hasLyrics && !lyricPending
    var lastTrackKey by remember { mutableStateOf(trackKey) }
    var awaitingReveal by remember { mutableStateOf(false) }
    val alpha = remember { Animatable(1f) }
    LaunchedEffect(trackKey, lyricsReady, lyricPending, motion, tier) {
        if (!motion || tier == AuraVisualTier.Lite) {
            lastTrackKey = trackKey
            awaitingReveal = false
            alpha.snapTo(1f)
            return@LaunchedEffect
        }
        if (trackKey != lastTrackKey) {
            lastTrackKey = trackKey
            awaitingReveal = true
            alpha.snapTo(0f)
        }
        if (awaitingReveal) {
            when {
                lyricsReady -> {
                    awaitingReveal = false
                    alpha.snapTo(0f)
                    alpha.animateTo(1f, tween(260, easing = FastOutSlowInEasing))
                }
                lyricPending -> {
                    delay(280L)
                    alpha.animateTo(1f, tween(180, easing = FastOutSlowInEasing))
                }
                else -> {
                    awaitingReveal = false
                    alpha.snapTo(1f)
                }
            }
        } else if (alpha.value < 1f) {
            alpha.animateTo(1f, tween(220, easing = FastOutSlowInEasing))
        }
    }
    return { alpha.value }
}

/**
 * Room 06.3 single-slot playback status pane: occupies the lyric area on wide screens
 * or sits directly beneath `.statusSong` on portrait screens. Never wrapped in a capsule
 * and never duplicated elsewhere on the screen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlayerStatusPane(
    phase: PlaybackPhase,
    playbackDetail: String,
    playing: Boolean,
    compact: Boolean,
    chromeEnabled: Boolean,
    primaryFocus: FocusRequester?,
    secondaryFocus: FocusRequester?,
    upFocus: FocusRequester?,
    downFocus: FocusRequester?,
    rememberControl: ((FocusRequester) -> Modifier)? = null,
    onOtherSources: (() -> Unit)?,
    onRetryOrPlay: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val headline = when {
        phase == PlaybackPhase.Failed -> {
            val formatted = formatPlaybackFailureReason(playbackDetail)
            if (formatted == "播放失败") "当前音源无法播放" else formatted
        }
        phase == PlaybackPhase.Finished -> "队列已播完"
        phase.loading -> playbackDetail.trim().ifBlank { phase.message.ifBlank { "正在缓冲…" } }
        else -> ""
    }
    if (headline.isBlank()) return
    val isAlert = phase == PlaybackPhase.Failed
    val headlineColor = if (isAlert) playerAlertTextColor(c) else c.muted
    val canSwitchSource = onOtherSources != null
    val hasSecondary = when {
        phase == PlaybackPhase.Failed -> canSwitchSource && onRetryOrPlay != null
        phase.loading -> canSwitchSource && onRetryOrPlay != null
        else -> false
    }
    val primaryModifier = Modifier
        .then(if (primaryFocus != null) Modifier.focusRequester(primaryFocus) else Modifier)
        .then(if (primaryFocus != null && rememberControl != null) rememberControl(primaryFocus) else Modifier)
        .focusProperties {
            canFocus = chromeEnabled
            if (upFocus != null) up = upFocus
            if (downFocus != null) down = downFocus
            left = FocusRequester.Cancel
            right = if (hasSecondary && secondaryFocus != null) secondaryFocus else FocusRequester.Cancel
        }
    val secondaryModifier = Modifier
        .then(if (secondaryFocus != null) Modifier.focusRequester(secondaryFocus) else Modifier)
        .then(if (secondaryFocus != null && rememberControl != null) rememberControl(secondaryFocus) else Modifier)
        .focusProperties {
            canFocus = chromeEnabled
            if (upFocus != null) up = upFocus
            if (downFocus != null) down = downFocus
            left = primaryFocus ?: FocusRequester.Cancel
            right = FocusRequester.Cancel
        }

    Column(
        modifier = modifier.widthIn(max = 420.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 16.dp, Alignment.CenterVertically),
    ) {
        Text(
            text = headline,
            color = headlineColor,
            fontSize = if (compact) 15.sp else 18.sp,
            lineHeight = if (compact) 21.sp else 25.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Keep Left slot strictly playback control (暂停/继续/重试/重新播放) and Right slot
            // strictly source switching (切换音源) so async loading->failed flips never swap OK meaning.
            when {
                phase == PlaybackPhase.Failed -> {
                    if (onRetryOrPlay != null) {
                        PrismAction(
                            label = "重试",
                            onClick = onRetryOrPlay,
                            modifier = primaryModifier,
                            primary = true,
                            icon = "refresh",
                            enabled = chromeEnabled,
                            compact = compact,
                        )
                    }
                    if (canSwitchSource) {
                        PrismAction(
                            label = "切换音源",
                            onClick = { onOtherSources?.invoke() },
                            modifier = if (onRetryOrPlay != null) secondaryModifier else primaryModifier,
                            primary = onRetryOrPlay == null,
                            icon = "layers",
                            enabled = chromeEnabled,
                            compact = compact,
                        )
                    }
                }
                phase == PlaybackPhase.Finished -> {
                    if (onRetryOrPlay != null) {
                        PrismAction(
                            label = "重新播放",
                            onClick = onRetryOrPlay,
                            modifier = primaryModifier,
                            primary = true,
                            icon = "refresh",
                            enabled = chromeEnabled,
                            compact = compact,
                        )
                    }
                }
                phase.loading -> {
                    if (onRetryOrPlay != null) {
                        PrismAction(
                            label = if (playing) "暂停" else "继续",
                            onClick = onRetryOrPlay,
                            modifier = primaryModifier,
                            primary = false,
                            enabled = chromeEnabled,
                            compact = compact,
                        )
                    }
                    if (canSwitchSource) {
                        PrismAction(
                            label = "切换音源",
                            onClick = { onOtherSources?.invoke() },
                            modifier = if (onRetryOrPlay != null) secondaryModifier else primaryModifier,
                            primary = false,
                            icon = "layers",
                            enabled = chromeEnabled,
                            compact = compact,
                        )
                    }
                }
            }
        }
    }
}
