package tv.prism.ui.playback

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import tv.prism.library.Song
import tv.prism.lyrics.LyricLine
import tv.prism.lyrics.LyricStatus
import tv.prism.playback.PlaybackPhase
import tv.prism.playback.effectivePlaybackArtwork
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismAction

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
internal fun PlayerStageCover(
    song: Song?,
    playing: Boolean,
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
        CoverPlate(state.song, Modifier.fillMaxSize(), playing = playing && motion, animateSwap = false)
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

@Composable
internal fun PlayerStageRightPane(
    metrics: PrismPlayerStageMetrics,
    isPlaybackStatusStage: Boolean,
    fullVisualSettled: Boolean,
    fullVisual: Boolean,
    phase: PlaybackPhase,
    playbackDetail: String,
    playing: Boolean,
    chromeEnabled: Boolean,
    stagePrimaryFocus: FocusRequester,
    stageSecondaryFocus: FocusRequester,
    immersiveFocus: FocusRequester,
    railFocus: FocusRequester,
    rememberControl: (FocusRequester) -> Modifier,
    otherSourcesAction: (() -> Unit)?,
    onPlay: () -> Unit,
    lyrics: List<LyricLine>,
    active: Int,
    lyricStatus: LyricStatus,
    lyricPosition: State<Long>,
    sizes: LyricSizes,
    subLyrics: Boolean,
    entranceProgress: () -> Float,
    lyricRevealAlpha: () -> Float,
    supportsSeek: Boolean,
    controlsVisible: Boolean,
    lyricOffsetMs: Long,
    duration: Long,
    externalSeekVersion: Int,
    onSeekLine: (Long) -> Unit,
    onSeekUnavailable: () -> Unit,
    onWakeChrome: () -> Unit,
    onBrowseActivity: () -> Unit,
) {
    if (isPlaybackStatusStage && !metrics.portraitStack && !fullVisualSettled) {
        Box(
            Modifier.offset(x = metrics.lyricLeft, y = metrics.lyricTop)
                .width(metrics.lyricWidth)
                .height(metrics.lyricHeight),
            contentAlignment = Alignment.Center,
        ) {
            PlayerStatusPane(
                phase = phase,
                playbackDetail = playbackDetail,
                playing = playing,
                compact = metrics.ultraShort || metrics.compactHeight,
                chromeEnabled = chromeEnabled && !fullVisual,
                primaryFocus = stagePrimaryFocus,
                secondaryFocus = stageSecondaryFocus,
                upFocus = immersiveFocus,
                downFocus = railFocus,
                rememberControl = rememberControl,
                onOtherSources = otherSourcesAction,
                onRetryOrPlay = onPlay,
            )
        }
    } else if (metrics.effectiveShowLyricPane && !isPlaybackStatusStage && !fullVisualSettled) {
        val stageTextSp = when {
            metrics.carHorizontalSplit -> minOf(sizes.text, 28)
            metrics.compactLyricsHeader -> minOf(sizes.text, 30)
            else -> sizes.text
        }
        val stageLineSp = when {
            metrics.carHorizontalSplit -> minOf(sizes.line, 38)
            metrics.compactLyricsHeader -> minOf(sizes.line, 40)
            else -> sizes.line
        }
        val stageSupportSp = when {
            metrics.carHorizontalSplit -> minOf(sizes.support, 13)
            metrics.compactLyricsHeader -> minOf(sizes.support, 13)
            else -> sizes.support
        }
        RollingLyrics(
            lyrics, active, lyricStatus, lyricPosition,
            stageTextSp, stageLineSp, stageSupportSp, subLyrics,
            Modifier.offset(x = metrics.lyricLeft, y = metrics.lyricTop)
                .width(metrics.lyricWidth)
                .height(metrics.lyricHeight)
                .graphicsLayer {
                    val settle = ((entranceProgress() - .44f) / .56f).coerceIn(0f, 1f)
                    val eased = settle * settle * (3f - 2f * settle)
                    alpha = eased * lyricRevealAlpha()
                    translationX = 14.dp.toPx() * (1f - eased)
                    translationY = 18.dp.toPx() * (1f - eased)
                },
            centered = metrics.portraitStack, fade = .20f, animateLoading = !fullVisual,
            canSeek = supportsSeek && phase != PlaybackPhase.Failed && phase != PlaybackPhase.Finished,
            chromeVisible = controlsVisible,
            lyricOffsetMs = lyricOffsetMs,
            durationMs = duration,
            externalSeekVersion = externalSeekVersion,
            onSeekLine = onSeekLine,
            onSeekUnavailable = onSeekUnavailable,
            onWakeChrome = onWakeChrome,
            onBrowseActivity = onBrowseActivity,
        )
    }
}
