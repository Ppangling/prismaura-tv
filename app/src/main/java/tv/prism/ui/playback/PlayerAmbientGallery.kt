package tv.prism.ui.playback

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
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
import tv.prism.playback.effectivePlaybackArtwork
import tv.prism.playback.fallbackPlaybackArtwork
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.AuraOrbit
import tv.prism.ui.widgets.CoverArt
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.NowPlayingBars
import tv.prism.ui.widgets.PrismPrimaryFirstRow
import tv.prism.ui.widgets.ProvideAuraFrameClockIfAbsent
import tv.prism.ui.widgets.rememberAmbience
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal enum class GalleryStyle(
    val id: String,
    val label: String,
    val subtitle: String,
    val focusHint: String,
) {
    Architect("architect", "建筑画框", "客厅时钟、方正封面", "氛围画框 · 建筑画框"),
    Vinyl("vinyl", "黑胶唱机", "慢转唱片、唱臂落针", "氛围画框 · 黑胶唱机"),
    Poster("poster", "静夜画报", "隐去时钟、封面与词", "氛围画框 · 静夜画报"),
}

internal fun galleryStyleOf(id: String?): GalleryStyle =
    GalleryStyle.entries.firstOrNull { it.id == id } ?: GalleryStyle.Architect

/* Living-room gallery mode: bridges the gap between scrolling lyrics and full screen-off. */
@Composable
internal fun AmbientGallery(
    song: Song?, lyrics: List<LyricLine>, active: Int,
    clock: State<Long>, duration: Long,
    playing: Boolean, phase: PlaybackPhase,
    level: Int, barVisible: Boolean, motion: Boolean, focus: FocusRequester,
    onPlay: () -> Unit, onInteraction: () -> Unit, seekHint: String, message: String,
    lyricStatus: LyricStatus = LyricStatus.Empty(),
    canSeek: Boolean = false, onSeek: (Long) -> Unit = {},
    onScrubPreview: (Long?) -> Unit = {},
    onScrubDragging: (Boolean) -> Unit = {},
    skipHud: Pair<String, String>? = null,
    oledPixelShift: Boolean = true,
    galleryStyle: String = GalleryStyle.Architect.id,
    onExit: () -> Unit = {},
    showQuietBack: Boolean = false,
    onPrevious: (() -> Unit)? = null,
    onNext: (() -> Unit)? = null,
    touchUi: Boolean? = null,
    streamTitle: String = "",
) = ProvideAuraFrameClockIfAbsent(active = true) {
    val c = LocalPrismColors.current
    val style = galleryStyleOf(galleryStyle)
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
    val transportPaused = paused || (!playing && phase.holdControls)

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
    val albumName = song?.album.orEmpty().takeIf { it.isNotBlank() && it != song?.title }.orEmpty()
    val currentLyric = if (lyrics.isEmpty()) streamTitle else lyrics.getOrNull(active)?.text.orEmpty().trim()

    val density = LocalDensity.current
    val safePad = safeInsets?.asPaddingValues()
    val insetTop = safePad?.calculateTopPadding() ?: 0.dp
    val insetBottom = safePad?.calculateBottomPadding() ?: 0.dp
    val currentOnInteraction by rememberUpdatedState(onInteraction)
    BoxWithConstraints(
        Modifier.fillMaxSize().background(if (isLight) c.background else Color(0xFF060709))
            .focusRequester(focus).focusable()
            .pointerInput(Unit) { detectTapGestures { currentOnInteraction() } },
    ) {
        val w = maxWidth
        val h = maxHeight
        val barMessage = seekHint.ifEmpty { message }
        val bottomHint = when {
            barMessage.isNotEmpty() -> barMessage
            inTouchMode -> if (canSeek) "点按进度条跳转 · 左上角返回" else "轻点唤醒 · 左上角返回"
            canSeek -> "确定${if (transportPaused) "播放" else "暂停"} · ↑ ↓ 切歌 · ← → 调进度 · 返回退出画框"
            else -> "确定${if (transportPaused) "播放" else "暂停"} · ↑ ↓ 切歌 · 返回退出画框"
        }
        val stageMetrics = computeFullVisualStageMetrics(
            stageHeight = h,
            insetTop = insetTop,
            insetBottom = insetBottom,
            touchFirst = touchFirst,
            fontScale = density.fontScale,
            reserveTopHeader = false,
            showTouchDeck = touchFirst,
            barVisible = barVisible,
            hasBottomHint = bottomHint.isNotBlank(),
        )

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
            val edgePadX = if (w < 460.dp) 16.dp else 32.dp
            Crossfade(
                targetState = style,
                animationSpec = tween(if (motion) 340 else 0, easing = FastOutSlowInEasing),
                label = "gallery style stage",
                modifier = Modifier.fillMaxSize()
                    .padding(top = stageMetrics.topReserve, bottom = stageMetrics.bottomReserve)
                    .graphicsLayer { alpha = galleryDimAlpha },
            ) { targetStyle ->
                when (targetStyle) {
                    GalleryStyle.Architect -> ArchitectGalleryStage(
                        song = song,
                        artistName = artistName,
                        currentLyric = currentLyric,
                        timeText = timeText,
                        dateText = dateText,
                        playing = playing,
                        motion = motion,
                        isLight = isLight,
                        stageWidth = w,
                        stageHeight = h,
                        usableHeight = stageMetrics.usableHeight,
                        horizontalChromeInsets = horizontalChromeInsets,
                    )
                    GalleryStyle.Vinyl -> VinylTurntableStage(
                        song = song,
                        artistName = artistName,
                        albumName = albumName,
                        currentLyric = currentLyric,
                        timeText = timeText,
                        dateText = dateText,
                        clock = clock,
                        duration = duration,
                        playing = playing,
                        paused = transportPaused,
                        motion = motion,
                        isLight = isLight,
                        stageWidth = w,
                        stageHeight = h,
                        usableHeight = stageMetrics.usableHeight,
                        horizontalChromeInsets = horizontalChromeInsets,
                    )
                    GalleryStyle.Poster -> PosterGalleryStage(
                        song = song,
                        artistName = artistName,
                        albumName = albumName,
                        currentLyric = currentLyric,
                        hasLyrics = lyrics.isNotEmpty() || streamTitle.isNotBlank(),
                        lyricStatus = lyricStatus,
                        playing = playing,
                        phase = phase,
                        motion = motion,
                        isLight = isLight,
                        stageWidth = w,
                        stageHeight = h,
                        stageMetrics = stageMetrics,
                        horizontalChromeInsets = horizontalChromeInsets,
                    )
                }
            }

            // Quiet bottom progress + wake hint (fades smoothly across levels 0 -> 1 -> 2).
            ImmersionBottomDeck(
                songKey = song?.key,
                clock = clock,
                duration = duration,
                paused = transportPaused,
                failed = phase == PlaybackPhase.Failed,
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
                labelPrefix = "gallery",
            )
            Row(
                Modifier.align(Alignment.TopStart)
                    .fillMaxWidth()
                    .then(topChromeInsets)
                    .padding(start = edgePadX, end = edgePadX, top = stageMetrics.topChromePadding),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                if (showQuietBack) {
                    PlayerQuietBackButton(
                        onClick = onExit,
                        enabled = barVisible,
                        modifier = Modifier.graphicsLayer { alpha = barAlpha },
                    )
                } else {
                    Spacer(Modifier.width(1.dp))
                }
                ImmersionTopRightControls(
                    paused = paused,
                    resuming = stateHud != null && !paused,
                    touchFirst = touchFirst,
                    motion = motion,
                    onPlay = onPlay,
                    compact = w < 300.dp,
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

@Composable
private fun ArchitectGalleryStage(
    song: Song?,
    artistName: String,
    currentLyric: String,
    timeText: String,
    dateText: String,
    playing: Boolean,
    motion: Boolean,
    isLight: Boolean,
    stageWidth: Dp,
    stageHeight: Dp,
    usableHeight: Dp,
    horizontalChromeInsets: Modifier,
) {
    val c = LocalPrismColors.current
    val portraitArchitect = stageHeight > stageWidth && stageWidth < 540.dp
    val shortPortrait = portraitArchitect && usableHeight < 300.dp
    val shortCar = !portraitArchitect && usableHeight <= 210.dp
    val titleDisplay = song?.title.orEmpty().ifBlank { "等待播放" }
    val longTitle = titleDisplay.length > 16
    val orbitMargin = when {
        shortPortrait -> 12.dp
        shortCar -> 14.dp
        usableHeight < 280.dp || portraitArchitect -> 20.dp
        else -> 36.dp
    }
    val artSize = if (portraitArchitect) {
        minOf(
            stageWidth * .40f,
            (usableHeight * (if (shortPortrait) .28f else .33f)).coerceAtLeast(64.dp),
        ).coerceAtMost(148.dp)
    } else {
        minOf(
            stageWidth * .24f,
            stageHeight * .44f,
            (usableHeight - orbitMargin).coerceAtLeast(if (shortCar) 64.dp else 72.dp),
        )
    }
    val widthScale = if (portraitArchitect) {
        (stageWidth / 520.dp).coerceIn(0.45f, 0.78f)
    } else if (stageWidth >= 760.dp) 1f else (stageWidth / 760.dp)
    val heightScale = when {
        shortCar -> (usableHeight / (if (longTitle) 420.dp else 370.dp))
        usableHeight >= 340.dp -> 1f
        else -> (usableHeight / 340.dp)
    }
    val clockScale = minOf(widthScale, heightScale).coerceIn(if (shortCar) 0.34f else 0.45f, 1f)
    val compactGallery = clockScale < 0.99f
    val artWithOrbit = @Composable {
        Box(
            Modifier.size(artSize + orbitMargin),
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
                    .padding(if (shortPortrait || shortCar) 4.dp else 6.dp),
            ) {
                CoverArt(
                    song = song,
                    modifier = Modifier.fillMaxSize(),
                    radius = 13.dp,
                    sampleSize = 1080,
                    artwork = effectivePlaybackArtwork(song),
                    fallbackArtwork = fallbackPlaybackArtwork(song),
                )
            }
        }
    }
    val textBlock = @Composable { colMod: Modifier, centerAlign: Boolean ->
        Column(
            colMod,
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = if (centerAlign) Alignment.CenterHorizontally else Alignment.Start,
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
            Spacer(Modifier.height(if (shortCar) 2.dp else if (!compactGallery) 10.dp else (10.dp * clockScale).coerceAtLeast(3.dp)))
            Text(
                dateText,
                color = c.muted.copy(alpha = .82f),
                fontSize = if (shortCar) 11.5.sp else if (!compactGallery) 18.sp else (18f * clockScale).coerceAtLeast(12.5f).sp,
                letterSpacing = if (shortCar) 1.0.sp else 1.6.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(if (shortCar) 5.dp else if (!compactGallery) 28.dp else (28.dp * clockScale).coerceAtLeast(6.dp)))
            Box(Modifier.width(42.dp).height(1.dp).background(c.accent.copy(alpha = .32f)))
            Spacer(Modifier.height(if (shortCar) 4.dp else if (!compactGallery) 18.dp else (18.dp * clockScale).coerceAtLeast(5.dp)))
            if (centerAlign) {
                Column(
                    Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        NowPlayingBars(
                            color = c.accent.copy(alpha = .78f),
                            height = 12.dp,
                            barWidth = 2.5.dp,
                            active = playing,
                        )
                        Text(
                            titleDisplay,
                            color = c.foreground.copy(alpha = .86f),
                            fontSize = when {
                                shortPortrait -> 14.5.sp
                                titleDisplay.length > 28 -> 15.5.sp
                                else -> 17.sp
                            },
                            lineHeight = if (shortPortrait) 19.sp else 22.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                            style = TextStyle(lineBreak = LineBreak.Heading),
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    if (artistName.isNotBlank()) {
                        Text(
                            artistName,
                            color = c.muted.copy(alpha = .82f),
                            fontSize = if (shortPortrait) 12.sp else 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            } else if (longTitle) {
                Column(
                    Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(if (shortCar) 2.dp else 4.dp),
                    horizontalAlignment = Alignment.Start,
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(if (shortCar) 8.dp else 10.dp),
                    ) {
                        NowPlayingBars(
                            color = c.accent.copy(alpha = .78f),
                            height = if (shortCar) 10.dp else 12.dp,
                            barWidth = 2.5.dp,
                            active = playing,
                            modifier = Modifier.padding(top = if (shortCar) 4.dp else 5.dp),
                        )
                        Text(
                            titleDisplay,
                            color = c.foreground.copy(alpha = .88f),
                            fontSize = when {
                                shortCar -> 14.sp
                                titleDisplay.length > 34 -> 15.5.sp
                                else -> 17.sp
                            },
                            lineHeight = when {
                                shortCar -> 18.sp
                                titleDisplay.length > 34 -> 21.sp
                                else -> 23.sp
                            },
                            fontWeight = FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(lineBreak = LineBreak.Heading),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (artistName.isNotBlank()) {
                        Text(
                            artistName,
                            color = c.muted.copy(alpha = .82f),
                            fontSize = if (shortCar) 12.sp else 13.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = if (shortCar) 20.dp else 22.dp),
                        )
                    }
                }
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    NowPlayingBars(
                        color = c.accent.copy(alpha = .78f),
                        height = 12.dp,
                        barWidth = 2.5.dp,
                        active = playing,
                    )
                    PrismPrimaryFirstRow(
                        modifier = Modifier.weight(1f),
                        gap = 8.dp,
                        minPrimaryWidth = 96.dp,
                        minSecondaryWidth = 48.dp,
                        foldThreshold = 165.dp,
                        primary = {
                            Text(
                                titleDisplay,
                                color = c.foreground.copy(alpha = .86f),
                                fontSize = if (shortCar) 15.5.sp else 18.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        separator = if (artistName.isNotBlank()) {
                            { Text("·", color = c.muted.copy(alpha = .45f), fontSize = if (shortCar) 13.sp else 15.sp) }
                        } else null,
                        secondary = if (artistName.isNotBlank()) {
                            {
                                Text(
                                    artistName,
                                    color = c.muted.copy(alpha = .82f),
                                    fontSize = if (shortCar) 12.5.sp else 14.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        } else null,
                    )
                }
            }
            Box(
                Modifier.fillMaxWidth()
                    .padding(top = if (shortCar) 2.dp else if (!compactGallery) 10.dp else 4.dp)
                    .height(if (shortCar) 17.dp else 20.dp),
                contentAlignment = if (centerAlign) Alignment.Center else Alignment.CenterStart,
            ) {
                Crossfade(
                    targetState = currentLyric,
                    animationSpec = tween(if (motion) 380 else 0, easing = FastOutSlowInEasing),
                    label = "gallery lyric whisper",
                ) { line ->
                    if (line.isNotBlank()) {
                        Text(
                            line,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = if (centerAlign) TextAlign.Center else TextAlign.Start,
                            color = c.muted.copy(alpha = if (isLight) (if (playing) .82f else .58f) else (if (playing) .58f else .38f)),
                            fontSize = if (shortCar) 11.5.sp else 13.sp,
                            letterSpacing = .6.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
    Box(Modifier.fillMaxSize()) {
        if (portraitArchitect) {
            Column(
                Modifier.align(Alignment.Center)
                    .then(horizontalChromeInsets)
                    .fillMaxWidth(.88f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (shortPortrait) 8.dp else 16.dp),
            ) {
                artWithOrbit()
                textBlock(Modifier.fillMaxWidth(), true)
            }
        } else {
            Row(
                Modifier.align(Alignment.Center)
                    .then(horizontalChromeInsets)
                    .fillMaxWidth(.84f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (!compactGallery) 56.dp else (56.dp * clockScale).coerceAtLeast(20.dp)),
            ) {
                textBlock(Modifier.weight(1.15f), false)
                artWithOrbit()
            }
        }
    }
}

@Composable
private fun PosterGalleryStage(
    song: Song?,
    artistName: String,
    albumName: String,
    currentLyric: String,
    hasLyrics: Boolean,
    lyricStatus: LyricStatus,
    playing: Boolean,
    phase: PlaybackPhase,
    motion: Boolean,
    isLight: Boolean,
    stageWidth: Dp,
    stageHeight: Dp,
    stageMetrics: FullVisualStageMetrics,
    horizontalChromeInsets: Modifier,
) {
    val c = LocalPrismColors.current
    val compact = stageMetrics.compactStage
    val shortCar = stageMetrics.usableHeight <= 210.dp
    val subMeta = listOf(artistName, albumName).filter(String::isNotBlank).joinToString(" · ")
    val posterTitle = song?.title.orEmpty().ifBlank { "等待播放" }
    val posterTitleSize = when {
        shortCar && posterTitle.length > 20 -> 14.5.sp
        shortCar -> 16.sp
        compact && posterTitle.length > 26 -> 16.5.sp
        compact -> 19.sp
        posterTitle.length > 34 -> 18.sp
        posterTitle.length > 20 -> 20.5.sp
        else -> 23.sp
    }
    val titleMaxLines = if (posterTitle.length > 34 && !compact) 3 else 2
    val reservedTitleLines = when {
        titleMaxLines >= 3 && posterTitle.length > 34 -> 3
        posterTitle.length > 12 || shortCar || stageWidth < 460.dp -> 2
        else -> 1
    }
    val gapTitle = if (shortCar) 6.dp else if (compact) 10.dp else 22.dp
    val gapLyric = if (shortCar) 4.dp else if (compact) 8.dp else 16.dp
    val subMetaGap = if (shortCar) 2.dp else if (compact) 4.dp else 6.dp
    val lyricBoxMinH = if (shortCar) 18.dp else 26.dp
    val titleBudget = (posterTitleSize.value * 1.28f * reservedTitleLines).dp * stageMetrics.fontScale
    val subMetaBudget = if (subMeta.isNotBlank()) subMetaGap + (17.dp * stageMetrics.fontScale) else 0.dp
    val lyricBudget = maxOf(lyricBoxMinH, (if (shortCar) 18.dp else 26.dp) * stageMetrics.fontScale)
    val nonArtBudget = gapTitle + titleBudget + subMetaBudget + gapLyric + lyricBudget + (if (shortCar) 4.dp else 8.dp)
    val minArt = if (shortCar) 48.dp else 68.dp
    val maxArtByHeight = (stageMetrics.usableHeight - nonArtBudget).coerceAtLeast(minArt)
    val artSize = minOf(stageWidth * .28f, stageHeight * .47f, maxArtByHeight).coerceIn(minArt, 286.dp)
    val frameShape = RoundedCornerShape(if (shortCar) 14.dp else if (compact) 18.dp else 22.dp)
    Box(Modifier.fillMaxSize()) {
        QuietBreathingAura(
            song = song,
            active = playing,
            intensity = .92f,
            modifier = Modifier.align(Alignment.Center).size(artSize * 2.35f),
        )
        Column(
            Modifier.align(Alignment.Center)
                .then(horizontalChromeInsets)
                .fillMaxWidth(.82f),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier.size(artSize)
                    .clip(frameShape)
                    .background(c.panel.copy(alpha = if (isLight) .65f else .42f))
                    .border(
                        1.dp,
                        Brush.linearGradient(
                            0f to Color.White.copy(alpha = if (isLight) .68f else .24f),
                            .5f to c.accent.copy(alpha = .28f),
                            1f to c.line,
                        ),
                        frameShape,
                    )
                    .padding(if (shortCar) 4.dp else if (compact) 5.dp else 7.dp),
            ) {
                CoverArt(
                    song = song,
                    modifier = Modifier.fillMaxSize(),
                    radius = if (shortCar) 10.dp else if (compact) 13.dp else 16.dp,
                    sampleSize = 1080,
                    artwork = effectivePlaybackArtwork(song),
                    fallbackArtwork = fallbackPlaybackArtwork(song),
                )
            }
            Spacer(Modifier.height(gapTitle))
            Text(
                posterTitle,
                color = c.foreground.copy(alpha = .92f),
                fontSize = posterTitleSize,
                lineHeight = posterTitleSize * 1.28f,
                fontWeight = FontWeight.Medium,
                letterSpacing = .4.sp,
                maxLines = titleMaxLines,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                style = TextStyle(lineBreak = LineBreak.Heading),
                modifier = Modifier.fillMaxWidth(.82f),
            )
            if (subMeta.isNotBlank()) {
                Spacer(Modifier.height(subMetaGap))
                Text(
                    subMeta,
                    color = c.muted.copy(alpha = .80f),
                    fontSize = if (shortCar) 12.sp else 13.sp,
                    letterSpacing = 1.2.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(gapLyric))
            Box(
                Modifier.fillMaxWidth(.86f).heightIn(min = lyricBoxMinH),
                contentAlignment = Alignment.Center,
            ) {
                if (hasLyrics) {
                    Crossfade(
                        targetState = currentLyric,
                        animationSpec = tween(if (motion) 420 else 0, easing = FastOutSlowInEasing),
                        label = "poster lyric stage",
                    ) { line ->
                        if (line.isNotBlank()) {
                            // Center each line independently while Crossfade keeps both lines laid out.
                            Text(
                                line,
                                modifier = Modifier.fillMaxWidth(),
                                color = lerp(c.foreground, c.accent, .22f).copy(alpha = if (playing) .90f else .60f),
                                fontSize = if (shortCar) 13.sp else if (compact) 15.sp else 18.sp,
                                letterSpacing = .8.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                } else if (song != null && lyricStatus != LyricStatus.Loading) {
                    val posterStatus = remember(song.title, lyricStatus, phase, playing) {
                        resolvePlayerStageStatus(
                            song = song,
                            phase = phase,
                            playing = playing,
                            playbackDetail = "",
                            lyricPending = false,
                            lyricStatus = lyricStatus,
                            includePlaybackMessages = false,
                        )
                    }
                    if (!posterStatus.isEmpty) {
                        PlayerStageStatusView(
                            status = posterStatus,
                            playing = playing,
                            centered = true,
                        )
                    }
                }
            }
        }
    }
}
