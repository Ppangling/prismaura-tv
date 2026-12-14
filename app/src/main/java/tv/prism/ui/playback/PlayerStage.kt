package tv.prism.ui.playback

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.tv.material3.Text
import tv.prism.library.Song
import tv.prism.lyrics.LyricLine
import tv.prism.sources.MusicPlatform
import tv.prism.ui.widgets.AuraOrbit
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalPrismColors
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
    priorityStatusDetail: String = "",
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
    val topChromeReserve = effPadTop + (if (ultraNarrow || ultraShort) 38.dp else if (touchFirst) 44.dp else 40.dp) + (if (ultraShort) 4.dp else 8.dp)
    val bottomChromeReserve = (if (ultraShort) 84.dp else if (ultraNarrow) 102.dp else if (touchFirst) 114.dp else 108.dp) + effPadBottom
    val stageTop = insetTop + topChromeReserve
    val stageBottom = h - insetBottom - bottomChromeReserve
    val stageH = (stageBottom - stageTop).coerceAtLeast(88.dp)
    val portraitStack = ultraNarrow && stageH >= 190.dp
    val canTogglePortraitCover = portraitStack && stageH >= 240.dp && touchFirst && showLyricPane
    // On mainstream portrait phones (>= ~640dp height, stageH >= 390dp), open directly into the
    // Room-04 centered cover + 3-line lyric preview layout (phone5.png); on short portrait boxes
    // keep full lyrics first so compact toggling preserves existing behavior.
    val defaultPortraitCoverOnly = canTogglePortraitCover && stageH >= 390.dp
    val effectivePortraitCoverOnly = portraitCoverOnlyOverride ?: defaultPortraitCoverOnly
    val effectiveShowLyricPane = showLyricPane && !(canTogglePortraitCover && effectivePortraitCoverOnly)
    val centeredCover = !effectiveShowLyricPane
    val compactLyricsHeader = ultraNarrow && effectiveShowLyricPane
    val carHorizontalSplit = !portraitStack && !compactLyricsHeader && effectiveShowLyricPane && (ultraShort || stageH < 205.dp)
    val compactIdentity = stageH < 215.dp
    val identityGap = if (compactHeight) 10.dp else 14.dp
    val sleeveBig = when {
        portraitStack -> {
            val reserveBelowCover = if (canTogglePortraitCover) 172.dp else 148.dp
            val maxPortraitArt = if (stageH < 410.dp) 224.dp else 296.dp
            minOf(innerW * .72f, (stageH - reserveBelowCover).coerceAtLeast(76.dp)).coerceIn(76.dp, maxPortraitArt)
        }
        compactHeight -> minOf(innerW * .29f, (stageH - 12.dp).coerceAtLeast(96.dp))
        else -> minOf(innerW * .30f, innerH * .52f)
    }
    val sleeveSmall = when {
        carHorizontalSplit -> (stageH - 14.dp).coerceIn(72.dp, 128.dp)
        compactHeight -> minOf(innerW * .30f, (stageH - 64.dp - identityGap).coerceAtLeast(96.dp))
        else -> minOf(innerW * .305f, innerH * .54f, (stageH - 64.dp - identityGap).coerceAtLeast(96.dp))
    }
    val columnWidth = when {
        carHorizontalSplit -> minOf(innerW * .43f, sleeveSmall + 16.dp + 220.dp)
        compactHeight -> minOf(innerW * .34f, maxOf(sleeveSmall + 16.dp, 196.dp))
        else -> maxOf(sleeveSmall, minOf(innerW * .34f, sleeveSmall + 28.dp))
    }
    val splitLockupHeight = if (carHorizontalSplit) sleeveSmall else sleeveSmall + identityGap + 56.dp
    val identityTop = stageTop + ((stageH - splitLockupHeight) / 2).coerceAtLeast(0.dp)
    val artSize by animateDpAsState(
        if (centeredCover) sleeveBig else sleeveSmall,
        tween(if (motion) 460 else 0, easing = FastOutSlowInEasing), label = "sleeve",
    )
    val textMax = minOf(innerW * .36f, 420.dp)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val centeredTitleStyle = TextStyle(
        fontSize = if (compactIdentity) 20.sp else 26.sp,
        lineHeight = if (compactIdentity) 25.sp else 32.sp,
        fontWeight = FontWeight.SemiBold,
    )
    val lockupText = remember(
        measurer, density, title, artistName, qualityText, hasPlatform,
        priorityStatusHeadline, priorityStatusDetail, textMax, compactIdentity, centeredCover,
    ) {
        with(density) {
            val constraints = Constraints(maxWidth = textMax.roundToPx())
            val titleWidth = measurer.measure(title, centeredTitleStyle, maxLines = if (compactIdentity) 1 else 2, constraints = constraints).size.width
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
            val statusWidth = if (centeredCover && (priorityStatusHeadline.isNotBlank() || priorityStatusDetail.isNotBlank())) {
                val headlineW = if (priorityStatusHeadline.isNotBlank()) {
                    measurer.measure(priorityStatusHeadline, TextStyle(fontSize = 12.5.sp, fontWeight = FontWeight.Medium), maxLines = 2, constraints = constraints).size.width + 38.dp.roundToPx()
                } else 0
                val detailW = if (priorityStatusDetail.isNotBlank()) {
                    measurer.measure(priorityStatusDetail, TextStyle(fontSize = 12.5.sp), maxLines = 2, constraints = constraints).size.width
                } else 0
                maxOf(headlineW, detailW)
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
        compactLyricsHeader -> (stageH - 60.dp).coerceAtLeast(72.dp)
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
    onTogglePortraitCover: (() -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val isLight = c.background.luminance() > .5f
    val quietBreathing = centeredCover && stageStatus.isQuietBreathing
    val auraAlpha by animateFloatAsState(
        if (quietBreathing) 1f else 0f,
        tween(if (motion) 560 else 0, easing = FastOutSlowInEasing),
        label = "standard quiet aura",
    )
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val breathPhase = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(quietBreathing, playing, motion, tier, lifecycle) {
        if (!quietBreathing || !playing || !motion || tier == AuraVisualTier.Lite) return@LaunchedEffect
        val stepNanos = 1_000_000_000L / 24L
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var start = 0L
            var last = 0L
            while (true) {
                withFrameNanos { now ->
                    if (start == 0L) start = now
                    if (last == 0L || now - last >= stepNanos) {
                        last = now
                        breathPhase.floatValue = ((now - start) / 1_000_000_000f) * (2f * PI.toFloat() / 7.8f)
                    }
                }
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
    if (compactLyricsHeader) {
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
            CoverPlate(song, Modifier.size(48.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    title,
                    color = c.foreground,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.25).sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val sub = if (stageStatus.tone == PlayerStatusTone.Alert && stageStatus.detail.isNotBlank()) {
                    stageStatus.detail
                } else {
                    listOfNotNull(
                        artistName,
                        sourceLabel.ifBlank { qualityText }.takeIf(String::isNotBlank),
                    ).joinToString(" · ")
                }
                if (sub.isNotBlank()) {
                    Text(sub, color = c.muted, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (onTogglePortraitCover != null) {
                Box(
                    Modifier.clip(RoundedCornerShape(999.dp))
                        .background(c.lift)
                        .border(0.75.dp, c.line, RoundedCornerShape(999.dp))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text("封面", color = c.muted, fontSize = 11.sp, maxLines = 1)
                }
            }
        }
        return
    }

    // 2) Narrow portrait / split-screen cover centerpiece (phone5.png): large cover + title/meta + 3-line lyric preview.
    if (portraitStack && centeredCover) {
        val showInlinePreview = onTogglePortraitCover != null && lyrics.isNotEmpty() && stageStatus.tone != PlayerStatusTone.Alert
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
                    modifier = Modifier.size(artSize * 1.85f),
                )
            }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                CoverPlate(
                    song,
                    Modifier.size(artSize)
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
                            val pulse = if (quietBreathing && playing && motion && tier != AuraVisualTier.Lite) {
                                1f + .014f * sin(breathPhase.floatValue) * auraAlpha
                            } else 1f
                            scaleX = pulse
                            scaleY = pulse
                        },
                )
                Spacer(Modifier.height(if (showInlinePreview) 16.dp else 12.dp))
                IdentityText(
                    title = title,
                    artistName = artistName,
                    stream = qualityText,
                    platform = platform,
                    status = "",
                    stacked = true,
                    textAlpha = textAlpha,
                    stageStatus = if (onTogglePortraitCover != null && !stageStatus.isPlaybackPriority) null else stageStatus,
                    playing = playing,
                    compact = true,
                    centeredAlign = true,
                    sourceLabel = sourceLabel,
                    showStreamBadge = !showInlinePreview,
                )
                if (showInlinePreview) {
                    Spacer(Modifier.height(if (availStageHeight >= 390.dp) 18.dp else 10.dp))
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
                        )
                    }
                } else if (onTogglePortraitCover != null) {
                    Spacer(Modifier.height(10.dp))
                    Box(
                        Modifier.focusProperties { canFocus = false }
                            .clip(RoundedCornerShape(999.dp))
                            .background(c.lift)
                            .border(0.75.dp, c.accent.copy(alpha = .34f), RoundedCornerShape(999.dp))
                            .semantics(mergeDescendants = true) {
                                role = Role.Button
                                contentDescription = "查看歌词"
                                onClick { currentToggleCover?.invoke(); true }
                            }
                            .pointerTapWithPress { currentToggleCover?.invoke() }
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Text("查看歌词", color = c.accent, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                    }
                }
            }
        }
        return
    }

    // 2.5) Short landscape car split WITH lyrics (car5.png): compact left cover beside title/meta, never crushing height.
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
            CoverPlate(song, Modifier.size(artSize))
            IdentityText(
                title = title,
                artistName = artistName,
                stream = qualityText,
                platform = platform,
                status = "",
                stacked = false,
                textAlpha = textAlpha,
                stageStatus = stageStatus,
                compact = true,
                sourceLabel = sourceLabel,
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
        val pulse = if (quietBreathing && playing && motion && tier != AuraVisualTier.Lite) {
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
            active = playing && motion && tier != AuraVisualTier.Lite,
        )
    }

    Box(Modifier.offset { IntOffset(identityX.roundToPx(), identityY.roundToPx()) }.size(artSize).then(sleeveMotion).then(occludedSemantics)) {
        CoverPlate(song, Modifier.fillMaxSize())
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
            )
        }
    } else {
        IdentityText(
            title = title, artistName = artistName, stream = qualityText,
            platform = platform, status = "", stacked = false, textAlpha = textAlpha,
            stageStatus = stageStatus,
            sourceLabel = sourceLabel,
            modifier = Modifier.offset { IntOffset(identityX.roundToPx(), (identityY + artSize + identityGap).roundToPx()) }
                .width(columnWidth)
                .then(identityTextMotion)
                .then(occludedSemantics),
        )
    }
}
