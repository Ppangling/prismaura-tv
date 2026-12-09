package tv.prism.ui.playback

import android.app.Activity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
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
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.os.ConfigurationCompat
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import tv.prism.library.Song
import tv.prism.lyrics.LyricLine
import tv.prism.lyrics.LyricStatus
import tv.prism.playback.PlaybackPhase
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.widgets.AuraOrbit
import tv.prism.ui.widgets.AuraProgress
import tv.prism.ui.widgets.CoverArt
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.NowPlayingBars
import tv.prism.ui.widgets.rememberAmbience
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.exp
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
private fun rememberOledPixelShift(enabled: Boolean, motion: Boolean): Pair<Dp, Dp> {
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
private fun rememberTrackSpotlight(songKey: String?, holdMs: Long): Boolean {
    var trackSpotlight by remember { mutableStateOf(false) }
    var lastSongKey by remember { mutableStateOf(songKey) }
    LaunchedEffect(songKey) {
        if (songKey != null && lastSongKey != null && songKey != lastSongKey) {
            trackSpotlight = true
            delay(holdMs)
            trackSpotlight = false
        }
        lastSongKey = songKey
    }
    return trackSpotlight
}

@Composable
private fun rememberDebouncedPauseHud(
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
                delay(1_000)
                stateHud = null
            } else {
                stateHud = null
            }
        }
    }
    return paused to stateHud
}

/**
 * Shared bottom progress deck for [Immersion] and [AmbientGallery]:
 * renders the scrubbable [AuraProgress] rail, play/pause indicator, forward/remaining [ClockText],
 * and contextual bottom hint that fades gracefully across idle levels 0 -> 1 -> 2.
 */
@Composable
private fun BoxScope.ImmersionBottomDeck(
    songKey: String?,
    clock: State<Long>,
    duration: Long,
    paused: Boolean,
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
    enterAlpha: () -> Float = { 1f },
    labelPrefix: String = "immersion",
) {
    val c = LocalPrismColors.current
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
    Column(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .then(bottomChromeInsets)
            .padding(start = 32.dp, end = 32.dp, bottom = 24.dp)
            .graphicsLayer { alpha = railAlpha * enterAlpha() },
    ) {
        Box(
            Modifier.fillMaxWidth().height(if (touchFirst) 32.dp else 20.dp)
                .then(if (barVisible && canSeek) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
                .pointerInput(canSeek, duration, barVisible) {
                    detectTapGestures {
                        if (barVisible && canSeek && duration > 0 && size.width > 0) {
                            currentOnSeek((duration * (it.x / size.width).coerceIn(0f, 1f)).toLong())
                        } else currentOnInteraction()
                    }
                }
                .pointerInput(songKey) {
                    var scrubTarget: Long? = null
                    try {
                        detectHorizontalDragGestures(
                            onDragStart = { start ->
                                val dur = currentDuration
                                if (currentBarVisible && currentCanSeek && dur > 0L && size.width > 0) {
                                    val target = (dur * (start.x / size.width).coerceIn(0f, 1f)).toLong()
                                    scrubTarget = target
                                    currentOnScrubDragging(true)
                                    currentOnScrubPreview(target)
                                    currentOnInteraction()
                                }
                            },
                            onHorizontalDrag = { change, _ ->
                                if (scrubTarget != null) {
                                    val dur = currentDuration
                                    if (!currentBarVisible || !currentCanSeek || dur <= 0L || size.width <= 0) {
                                        scrubTarget = null
                                        currentOnScrubPreview(null)
                                        currentOnScrubDragging(false)
                                    } else {
                                        change.consume()
                                        val target = (dur * (change.position.x / size.width).coerceIn(0f, 1f)).toLong()
                                        scrubTarget = target
                                        currentOnScrubPreview(target)
                                    }
                                }
                            },
                            onDragEnd = {
                                val target = scrubTarget
                                if (target != null) {
                                    scrubTarget = null
                                    val dur = currentDuration
                                    if (currentBarVisible && currentCanSeek && dur > 0L) {
                                        currentOnSeek(target.coerceIn(0L, dur))
                                    }
                                    currentOnScrubPreview(null)
                                    currentOnScrubDragging(false)
                                    currentOnInteraction()
                                }
                            },
                            onDragCancel = {
                                if (scrubTarget != null) {
                                    scrubTarget = null
                                    currentOnScrubPreview(null)
                                    currentOnScrubDragging(false)
                                    currentOnInteraction()
                                }
                            },
                        )
                    } finally {
                        if (scrubTarget != null) {
                            scrubTarget = null
                            currentOnScrubPreview(null)
                            currentOnScrubDragging(false)
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            AuraProgress(
                progress = { if (duration > 0) (clock.value.toFloat() / duration).coerceIn(0f, 1f) else 0f },
                height = barHeight,
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 4.dp).graphicsLayer { alpha = metaAlpha },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Glyph(if (paused) "play" else "pause", Modifier.size(11.dp), c.accent.copy(alpha = .85f))
                ClockText(clock, duration, forward = true)
            }
            Text(
                if (barVisible) bottomHint else "",
                color = if (hasBarMessage) c.accent else c.muted.copy(alpha = .75f),
                fontSize = 11.sp,
                letterSpacing = 1.1.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f).padding(horizontal = 16.dp),
            )
            ClockText(clock, duration, forward = false)
        }
    }
}

/**
 * Shared centered pause/resume emblem and track-skip glass pill for [Immersion] and [AmbientGallery].
 */
@Composable
private fun BoxScope.ImmersionCenterHudOverlay(
    skipHud: Pair<String, String>?,
    stateHud: Pair<String, String>?,
    paused: Boolean,
    motion: Boolean,
    onPlay: () -> Unit,
) {
    // Calm center status indicator: pure-icon translucent circle when paused/resuming
    // (pixel-locked at center) or glass text pill when skipping tracks (does not capture focus).
    val activeHud = skipHud ?: if (paused) ("pause" to "") else stateHud
    var lastHud by remember { mutableStateOf<Pair<String, String>?>(null) }
    if (activeHud != null) lastHud = activeHud
    AnimatedVisibility(
        visible = activeHud != null,
        enter = fadeIn(tween(if (motion) 160 else 0)) + scaleIn(tween(if (motion) 180 else 0), initialScale = .92f),
        exit = fadeOut(tween(if (motion) 220 else 0)) + scaleOut(tween(if (motion) 200 else 0), targetScale = .96f),
        modifier = Modifier.align(Alignment.Center),
    ) {
        val shown = activeHud ?: lastHud ?: ("play" to "")
        PlaybackCenterHud(
            icon = shown.first,
            label = shown.second,
            contentDescription = if (shown.second.isBlank()) (if (paused) "播放" else "暂停") else null,
            onClick = onPlay,
        )
    }
}

internal fun immersionBottomHint(
    barMessage: String,
    touchFirst: Boolean,
    canSeek: Boolean,
    hasLyrics: Boolean,
    paused: Boolean,
): String = when {
    barMessage.isNotEmpty() -> barMessage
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
) {
    val c = LocalPrismColors.current
    val deviceProfile = LocalDeviceProfile.current
    val touchFirst = deviceProfile.touchFirst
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
    val showLyricNote = !showLyricPane && lyricStatus != LyricStatus.Loading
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
            delay(if (motion) 320 else 0)
            lamp.animateTo(1f, tween(if (motion) 700 else 0))
        } else lamp.animateTo(0f, tween(if (motion) 260 else 0))
    }
    val breathPhase = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(showLyricNote, motion, playing) {
        if (!showLyricNote || !motion || !playing) return@LaunchedEffect
        val stepNanos = 1_000_000_000L / 30L
        var start = 0L
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                if (start == 0L) start = now
                if (last == 0L || now - last >= stepNanos) {
                    last = now
                    breathPhase.floatValue = ((now - start) / 1_000_000_000f) * (2f * PI.toFloat() / 8f)
                }
            }
        }
    }

    val currentOnInteraction by rememberUpdatedState(onInteraction)
    Box(
        Modifier.fillMaxSize().background(c.background)
            .focusRequester(focus).focusable()
            .pointerInput(Unit) { detectTapGestures { currentOnInteraction() } },
    ) {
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
                drawRect(base)
                drawRect(g0)
                drawRect(g1)
                drawRect(g2)
            }
        })
        if (lamp.value > 0f) {
            Canvas(Modifier.fillMaxSize()) {
                val pulse = if (motion && playing) sin(breathPhase.floatValue) else 0f
                val centre = Offset(size.width * .5f, size.height * .45f)
                val r = size.minDimension * .34f * (1f + .035f * pulse)
                val warm = lerp(if (isLight) c.accent else Color(0xFFF0D9A8), c.accent, .35f)
                val tail = exp(-5.6f)
                val peakAlpha = (if (isLight) .30f else .75f) * lamp.value * (1f + .06f * pulse)
                val stops = List(13) { i ->
                    val t = i / 12f
                    warm.copy(alpha = (((exp(-5.6f * t * t) - tail) / (1f - tail)) * peakAlpha).coerceIn(0f, 1f))
                }
                drawCircle(Brush.radialGradient(stops, center = centre, radius = r), radius = r, center = centre)
            }
        }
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
                val guard = 1f - .55f * lamp.value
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
            Row(
                Modifier.align(Alignment.TopStart)
                    .then(topChromeInsets)
                    .padding(start = 32.dp, top = 24.dp)
                    .fillMaxWidth(.72f)
                    .graphicsLayer { alpha = identityAlpha * beat(.55f, 1f) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val backHitSize = if (deviceProfile.touchFirst) 48.dp else 44.dp
                if (isTv || showQuietBack) {
                    Box(Modifier.size(backHitSize)) {
                        if (showQuietBack) {
                            PlayerQuietBackButton(
                                onClick = onExit,
                                enabled = barVisible,
                                modifier = Modifier.graphicsLayer { alpha = barAlpha },
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    song?.title.orEmpty(), color = c.foreground.copy(alpha = .84f), fontSize = 14.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                )
                if (meta.isNotBlank()) {
                    Spacer(Modifier.width(12.dp))
                    Box(Modifier.size(3.dp).clip(CircleShape).background(c.foreground.copy(alpha = .28f)))
                    Spacer(Modifier.width(12.dp))
                    Text(meta, color = c.muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            if (showLyricNote) {
                // Ambient centered breathing artwork companion when there are no lyrics / instrumental.
                Column(
                    Modifier.align(Alignment.Center).offset(y = (-12).dp).graphicsLayer {
                        val a = lamp.value
                        val pulse = if (motion && playing) 1f + .022f * sin(breathPhase.floatValue) else 1f
                        alpha = a
                        scaleX = (.94f + .06f * a) * pulse
                        scaleY = (.94f + .06f * a) * pulse
                    },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    if (song != null) {
                        Box(
                            Modifier.size(168.dp).clip(RoundedCornerShape(20.dp))
                                .border(1.dp, c.accent.copy(alpha = .28f), RoundedCornerShape(20.dp))
                        ) {
                            CoverArt(song, Modifier.fillMaxSize(), radius = 20.dp, sampleSize = 1080)
                        }
                    }
                    Text(
                        lyricStatus.message.ifBlank { "暂无歌词" },
                        color = c.muted, fontSize = 13.sp, letterSpacing = 1.6.sp,
                    )
                }
            } else if (showLyricPane) {
                RollingLyrics(
                    lyrics, active, lyricStatus, lyricClock,
                    sizes.text, sizes.line, sizes.support, subLyrics,
                    Modifier.align(Alignment.Center).fillMaxWidth(.72f).fillMaxHeight(.62f)
                        .graphicsLayer {
                            val e = beat(.16f, 1f)
                            alpha = e
                            translationY = 24.dp.toPx() * (1f - e)
                        },
                    centered = true, fade = .36f,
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

            val barMessage = seekHint.ifEmpty { message }
            val bottomHint = immersionBottomHint(
                barMessage = barMessage,
                touchFirst = touchFirst,
                canSeek = canSeek,
                hasLyrics = lyrics.isNotEmpty(),
                paused = paused,
            )
            ImmersionBottomDeck(
                songKey = song?.key,
                clock = clock,
                duration = duration,
                paused = paused,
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
                enterAlpha = { beat(.34f, 1f) },
                labelPrefix = "immersion",
            )
            ImmersionCenterHudOverlay(
                skipHud = skipHud,
                stateHud = stateHud,
                paused = paused,
                motion = motion,
                onPlay = onPlay,
            )
        }
    }
}

/* Living-room gallery clock mode: bridges the gap between scrolling lyrics and full screen-off. */
@Composable
internal fun AmbientGallery(
    song: Song?, lyrics: List<LyricLine>, active: Int,
    clock: State<Long>, duration: Long,
    playing: Boolean, phase: PlaybackPhase,
    level: Int, barVisible: Boolean, motion: Boolean, focus: FocusRequester,
    onPlay: () -> Unit, onInteraction: () -> Unit, seekHint: String, message: String,
    canSeek: Boolean = false, onSeek: (Long) -> Unit = {},
    onScrubPreview: (Long?) -> Unit = {},
    onScrubDragging: (Boolean) -> Unit = {},
    skipHud: Pair<String, String>? = null,
    oledPixelShift: Boolean = true,
    onExit: () -> Unit = {},
    showQuietBack: Boolean = false,
) {
    val c = LocalPrismColors.current
    val deviceProfile = LocalDeviceProfile.current
    val touchFirst = deviceProfile.touchFirst
    val isTv = deviceProfile.isTv
    val safeInsets = if (!isTv) WindowInsets.systemBars.union(WindowInsets.displayCutout) else null
    val topChromeInsets = if (safeInsets != null) {
        Modifier.windowInsetsPadding(safeInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
    } else Modifier
    val bottomChromeInsets = if (safeInsets != null) {
        Modifier.windowInsetsPadding(safeInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
    } else Modifier
    val horizontalChromeInsets = if (safeInsets != null) {
        Modifier.windowInsetsPadding(safeInsets.only(WindowInsetsSides.Horizontal))
    } else Modifier
    val isLight = c.background.luminance() > .5f
    val (shiftX, shiftY) = rememberOledPixelShift(oledPixelShift, motion)
    val enter = remember { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(Unit) { if (motion) enter.animateTo(1f, tween(780, easing = FastOutSlowInEasing)) }

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            val current = System.currentTimeMillis()
            nowMs = current
            // Align ticks to the next minute boundary so the clock updates precisely on :00.
            val waitMs = (60_000L - (current % 60_000L)).coerceIn(1_000L, 60_000L)
            delay(waitMs)
        }
    }
    val locale = ConfigurationCompat.getLocales(LocalConfiguration.current)[0] ?: Locale.CHINA
    val timeFormatter = remember(locale) { SimpleDateFormat("HH:mm", locale) }
    val dateFormatter = remember(locale) { SimpleDateFormat("M月d日 · EEEE", locale) }
    val timeText = remember(nowMs, timeFormatter) { timeFormatter.format(Date(nowMs)) }
    val dateText = remember(nowMs, dateFormatter) { dateFormatter.format(Date(nowMs)) }

    val trackSpotlight = rememberTrackSpotlight(song?.key, holdMs = 3_200L)
    val galleryDimAlpha by animateFloatAsState(
        if (level > 1 && !trackSpotlight) .74f else 1f,
        tween(if (motion) 1100 else 0),
        label = "gallery dim",
    )

    val (paused, stateHud) = rememberDebouncedPauseHud(song?.key, playing, phase)

    val wash = rememberAmbience(song)
    val light = remember(wash, isLight) {
        val base = wash.map {
            val raw = Color(it)
            if (isLight) lerp(raw, c.background, .62f) else dimTo(raw, .13f)
        }.ifEmpty {
            if (isLight) listOf(lerp(c.accent, c.background, .68f), lerp(c.accent, Color.White, .72f))
            else listOf(dimTo(c.accent, .13f), dimTo(lerp(c.accent, Color.Black, .55f), .10f))
        }
        List(2) { base[it % base.size] }
    }
    val artistName = song?.artist.orEmpty().takeIf { it.isNotBlank() && it != "未知歌手" }.orEmpty()
    val currentLyric = lyrics.getOrNull(active)?.text.orEmpty().trim()

    val currentOnInteraction by rememberUpdatedState(onInteraction)
    BoxWithConstraints(
        Modifier.fillMaxSize().background(if (isLight) c.background else Color(0xFF060709))
            .focusRequester(focus).focusable()
            .pointerInput(Unit) { detectTapGestures { currentOnInteraction() } },
    ) {
        val w = maxWidth
        val h = maxHeight
        val artSize = minOf(w * .24f, h * .44f)

        // Quiet low-saturation gallery wall wash (cached once per song).
        Spacer(Modifier.fillMaxSize().drawWithCache {
            val gain = if (isLight) .44f else .82f
            val rightWash = Brush.radialGradient(
                listOf(light[0].copy(alpha = .42f * gain), Color.Transparent),
                center = Offset(size.width * .68f, size.height * .46f),
                radius = size.width * .56f,
            )
            val leftWash = Brush.radialGradient(
                listOf(light[1].copy(alpha = .28f * gain), Color.Transparent),
                center = Offset(size.width * .24f, size.height * .54f),
                radius = size.width * .52f,
            )
            onDrawBehind {
                drawRect(rightWash)
                drawRect(leftWash)
            }
        })

        // Foreground shifted smoothly every minute when OLED pixel shift is enabled.
        val barAlpha by animateFloatAsState(
            if (barVisible) 1f else 0f,
            tween(if (motion) 260 else 0, easing = FastOutSlowInEasing),
            label = "gallery bar alpha",
        )
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                translationX = shiftX.toPx()
                translationY = shiftY.toPx()
                alpha = enter.value
            },
        ) {
            if (showQuietBack) {
                PlayerQuietBackButton(
                    onClick = onExit,
                    enabled = barVisible,
                    modifier = Modifier.align(Alignment.TopStart)
                        .then(topChromeInsets)
                        .padding(start = 32.dp, top = 24.dp)
                        .graphicsLayer { alpha = barAlpha },
                )
            }
            val compactGallery = w < 760.dp
            val clockScale = if (!compactGallery) 1f else (w / 760.dp).coerceIn(0.45f, 1f)
            Row(
                Modifier.align(Alignment.Center)
                    .then(horizontalChromeInsets)
                    .fillMaxWidth(.84f)
                    .offset(y = (-14).dp)
                    .graphicsLayer { alpha = galleryDimAlpha },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (!compactGallery) 56.dp else (56.dp * clockScale).coerceAtLeast(20.dp)),
            ) {
                // Left column: low-glare architectural living-room clock + subtle lyric whisper.
                Column(
                    Modifier.weight(1.15f),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        timeText,
                        color = c.foreground.copy(alpha = if (isLight) .84f else .88f),
                        fontSize = if (!compactGallery) 112.sp else (112f * clockScale).sp,
                        lineHeight = if (!compactGallery) 116.sp else (116f * clockScale).sp,
                        fontWeight = FontWeight.Light,
                        letterSpacing = if (!compactGallery) 3.sp else (3f * clockScale).sp,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(if (!compactGallery) 10.dp else (10.dp * clockScale).coerceAtLeast(4.dp)))
                    Text(
                        dateText,
                        color = c.muted.copy(alpha = .82f),
                        fontSize = if (!compactGallery) 18.sp else (18f * clockScale).coerceAtLeast(13f).sp,
                        letterSpacing = 1.6.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(if (!compactGallery) 28.dp else (28.dp * clockScale).coerceAtLeast(10.dp)))
                    Box(Modifier.width(42.dp).height(1.dp).background(c.accent.copy(alpha = .32f)))
                    Spacer(Modifier.height(if (!compactGallery) 18.dp else (18.dp * clockScale).coerceAtLeast(8.dp)))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        NowPlayingBars(
                            color = c.accent.copy(alpha = .78f),
                            height = 12.dp,
                            barWidth = 2.5.dp,
                            active = playing,
                        )
                        Text(
                            song?.title.orEmpty().ifBlank { "等待播放" },
                            color = c.foreground.copy(alpha = .86f),
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (artistName.isNotBlank()) {
                            Text("·", color = c.muted.copy(alpha = .45f), fontSize = 15.sp)
                            Text(
                                artistName,
                                color = c.muted.copy(alpha = .82f),
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    // Fixed-height lyric whisper slot so the architectural clock never shifts vertically
                    // on pause/resume or instrumental breaks, with gentle line-to-line dissolve.
                    Box(
                        Modifier.fillMaxWidth().padding(top = 10.dp).height(22.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Crossfade(
                            targetState = currentLyric,
                            animationSpec = tween(if (motion) 380 else 0, easing = FastOutSlowInEasing),
                            label = "gallery lyric whisper",
                        ) { line ->
                            if (line.isNotBlank()) {
                                Text(
                                    line,
                                    color = c.muted.copy(alpha = if (playing) .58f else .38f),
                                    fontSize = 13.sp,
                                    letterSpacing = .6.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                // Right column: framed square artwork with subtle vinyl-halo plinth.
                Box(
                    Modifier.size(artSize + 36.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    AuraOrbit(
                        Modifier.fillMaxSize().alpha(if (isLight) .55f else .85f),
                        active = playing && motion,
                    )
                    Box(
                        Modifier.size(artSize)
                            .clip(RoundedCornerShape(18.dp))
                            .background(c.panel.copy(alpha = .45f))
                            .border(1.dp, c.accent.copy(alpha = .24f), RoundedCornerShape(18.dp))
                            .padding(6.dp),
                    ) {
                        CoverArt(song, Modifier.fillMaxSize(), radius = 13.dp, sampleSize = 1080)
                    }
                }
            }

            // Quiet bottom progress + wake hint (fades smoothly across levels 0 -> 1 -> 2).
            val barMessage = seekHint.ifEmpty { message }
            val bottomHint = when {
                barMessage.isNotEmpty() -> barMessage
                touchFirst -> if (canSeek) "点按进度条跳转 · 左上角返回" else "轻点唤醒 · 左上角返回"
                canSeek -> "确定${if (paused) "播放" else "暂停"} · ↑ ↓ 切歌 · ← → 调进度 · 返回退出画框"
                else -> "确定${if (paused) "播放" else "暂停"} · ↑ ↓ 切歌 · 返回退出画框"
            }
            ImmersionBottomDeck(
                songKey = song?.key,
                clock = clock,
                duration = duration,
                paused = paused,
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
                labelPrefix = "gallery",
            )
            ImmersionCenterHudOverlay(
                skipHud = skipHud,
                stateHud = stateHud,
                paused = paused,
                motion = motion,
                onPlay = onPlay,
            )
        }
    }
}

@Composable
internal fun PrismScreenOff(
    active: Boolean = true,
    keepAwake: Boolean, motion: Boolean, settled: Boolean, onWake: () -> Unit,
) {
    val window = (LocalContext.current as? Activity)?.window
    val focus = remember { FocusRequester() }
    val wake by rememberUpdatedState(onWake)
    val currentActive by rememberUpdatedState(active)
    val touchFirst = LocalDeviceProfile.current.touchFirst
    val ember = remember { Animatable(0f) }
    val entryBrightness = remember { window?.attributes?.screenBrightness }

    DisposableEffect(window, entryBrightness) {
        onDispose {
            if (window != null && entryBrightness != null) {
                window.attributes = window.attributes.apply { screenBrightness = entryBrightness }
            }
        }
    }
    LaunchedEffect(active) {
        if (active) {
            withFrameNanos { }
            focus.requestFocus()
        } else if (window != null && entryBrightness != null) {
            window.attributes = window.attributes.apply { screenBrightness = entryBrightness }
        }
    }
    /* Wait briefly for the descending black curtain to take hold before lighting the bedside lamp,
       and fade the ember smoothly when waking so it never snaps off. */
    LaunchedEffect(active, motion) {
        if (!active) {
            if (motion) ember.animateTo(0f, tween(180, easing = EaseOutCubic)) else ember.snapTo(0f)
        } else {
            if (motion) {
                delay(180)
                ember.animateTo(1f, tween(680, easing = EaseOutCubic))
            } else ember.snapTo(1f)
        }
    }
    LaunchedEffect(active, settled, motion) {
        if (!active || !settled) return@LaunchedEffect
        delay(2000)
        if (motion) ember.animateTo(0f, tween(1700, easing = EaseInQuad)) else ember.snapTo(0f)
        if (window != null) window.attributes = window.attributes.apply { screenBrightness = 0f }
    }
    val colors = LocalPrismColors.current
    // Even if the app uses the porcelain light theme, screen-off draws on pure black and needs bright warm gold legibility.
    val accent = if (colors.background.luminance() > .5f) Color(0xFFE8C78D) else colors.accent
    BoxWithConstraints(Modifier.fillMaxSize()
        .then(if (keepAwake) Modifier.keepScreenOn() else Modifier)
        .focusRequester(focus)
        .focusProperties { canFocus = active }
        .focusable()
        .pointerInput(Unit) { detectTapGestures { if (currentActive) wake() } }) {
        /* 呼吸：灯亮着就应该有起伏。9 秒一轮、幅度只有几个百分点——看得见「活着」，
           看不出在「闪」。相位只写在 draw 里读，所以不重组。 */
        val breath = remember { mutableFloatStateOf(0f) }
        LaunchedEffect(motion, active) {
            if (!motion) return@LaunchedEffect
            var start = 0L
            var lit = false
            while (true) {
                withFrameNanos { now ->
                    if (start == 0L) start = now
                    breath.floatValue = ((now - start) / 1_000_000_000f) * (2f * PI.toFloat() / 9f)
                }
                if (ember.value > 0f) lit = true else if (lit || !active) break
            }
        }
        /* 半径收在 0.24 屏高：铺到 0.32 时它不再是灯，而是一块背景板；提示语跟着灯心走，
           不再甩到屏幕下方另起一行。 */
        val glowR = maxHeight * .26f
        Canvas(Modifier.fillMaxSize()) {
            val a = ember.value
            if (a <= 0f) return@Canvas
            val pulse = if (motion) sin(breath.floatValue) else 0f
            /* One gradient from core to edge. Two overlapping gradients — a bright disc
               inside a wider halo — is what left the ring: the inner stop fell to a level
               brighter than the halo under it. 往下压一点，它就是洒在屋里的一片暖光，
               而不是悬在空中的一颗球。 */
            val r = size.height * .26f * (1f + .035f * pulse)
            val warm = Color(0xFFF0D9A8)
            val tail = exp(-5.2f)
            val stops = (0..30).map { i ->
                val t = i / 30f
                val g = (exp(-5.2f * t * t) - tail) / (1f - tail)
                lerp(warm, accent, (t / .62f).coerceIn(0f, 1f))
                    .copy(alpha = (g * .84f * a * (1f + .07f * pulse)).coerceIn(0f, 1f))
            }
            scale(1f, .84f, pivot = center) {
                drawCircle(Brush.radialGradient(stops, center = center, radius = r), radius = r, center = center)
            }
        }
        Text(
            if (touchFirst) "播放继续 · 轻点屏幕亮屏" else "播放继续 · 确定或返回亮屏",
            color = accent.copy(alpha = .58f),
            fontSize = 13.sp, letterSpacing = 1.4.sp,
            modifier = Modifier.align(Alignment.Center).offset(y = glowR * .76f)
                .graphicsLayer { alpha = ember.value * (.88f + .12f * sin(breath.floatValue)) },
        )
    }
}
