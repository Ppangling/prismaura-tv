package tv.prism.ui.playback

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import tv.prism.ui.LocalPrismViewport
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.library.Song
import tv.prism.lyrics.LyricLine
import tv.prism.lyrics.lineIndexAt
import tv.prism.ui.widgets.AuraProgress
import tv.prism.ui.widgets.CoverArt
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.NowPlayingBars
import tv.prism.ui.widgets.PointerHoverGate
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.focusedMarquee
import tv.prism.ui.widgets.rememberVisualFocusActive
import tv.prism.ui.widgets.tvClickable
import kotlin.math.PI
import kotlin.math.sin

/* One target, one verdict: this capsule says what is playing and opens the player. Every
   transport button that used to live here split focus into five stops for one job. */
@Composable
fun PrismMiniPlayer(
    song: Song?, playing: Boolean, progress: () -> Float, lyrics: List<LyricLine>, lyricPosition: () -> Long, showLyric: Boolean,
    onOpen: () -> Unit, onToggle: () -> Unit,
    openFocus: FocusRequester,
    upTarget: () -> FocusAnchor? = { null },
    upMemory: MutableState<FocusRequester?>? = null,
    upRestore: (() -> Boolean)? = null,
    playbackSource: Song? = null,
    visible: Boolean = true,
    playbackMessage: String = "",
    playbackFailed: Boolean = false,
    openAnchor: FocusAnchor? = null,
) {
    val spacious = LocalPrismViewport.current.isExpandedWidth && !LocalPrismViewport.current.isShortHeight
    val readLyricPosition by rememberUpdatedState(lyricPosition)
    val line by remember(lyrics, showLyric, visible) {
        derivedStateOf(structuralEqualityPolicy()) {
            if (showLyric && visible) lyrics.lineIndexAt(readLyricPosition()) else -1
        }
    }
    val lyric = lyrics.getOrNull(line)?.text.orEmpty()
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val suppressForTouch = PointerHoverGate.touchActive &&
        LocalInputModeManager.current.inputMode == InputMode.Touch
    var focused by remember { mutableStateOf(false) }
    val activeFocused = rememberVisualFocusActive(focused)
    val quietAnchor = focused && !windowFocused && !suppressForTouch
    val light by animateFloatAsState(if (activeFocused) 1f else 0f, tween(if (motion) 180 else 0), label = "capsule light")
    val shape = RoundedCornerShape(50)
    val toPageEntry = Modifier.focusProperties { upTarget()?.takeIf { it.attached }?.let { up = it.requester } }
    val upMemoryRoute = Modifier.onPreviewKeyEvent { event ->
        if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp) {
            if (upRestore?.invoke() == true) return@onPreviewKeyEvent true
            val target = upMemory?.value
            if (target != null && runCatching { target.requestFocus() }.getOrDefault(false)) return@onPreviewKeyEvent true
        }
        false
    }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
        Box(
            Modifier.widthIn(max = if (showLyric) 520.dp else 300.dp).fillMaxWidth().height(48.dp)
                .graphicsLayer { translationY = -2.dp.toPx() * light }
                .drawWithContent {
                    drawContent()
                    if (quietAnchor) {
                        val stroke = 1.dp.toPx()
                        drawRoundRect(
                            c.accent.copy(alpha = .24f),
                            topLeft = Offset(stroke / 2f, stroke / 2f),
                            size = Size(size.width - stroke, size.height - stroke),
                            cornerRadius = CornerRadius(size.height / 2f),
                            style = Stroke(stroke),
                        )
                        return@drawWithContent
                    }
                    if (light <= 0f) {
                        val rim = 0.75.dp.toPx()
                        drawRoundRect(
                            c.line,
                            topLeft = Offset(rim / 2f, rim / 2f),
                            size = Size(size.width - rim, size.height - rim),
                            cornerRadius = CornerRadius(size.height / 2f),
                            style = Stroke(rim),
                        )
                        return@drawWithContent
                    }
                    val stroke = 1.25.dp.toPx()
                    drawRoundRect(
                        c.accent.copy(alpha = .68f * light),
                        topLeft = Offset(stroke / 2f, stroke / 2f),
                        size = Size(size.width - stroke, size.height - stroke),
                        cornerRadius = CornerRadius(size.height / 2f), style = Stroke(stroke),
                    )
                    for (k in 1..2) {
                        val pad = 2.dp.toPx() * k
                        drawRoundRect(
                            c.accent.copy(alpha = .08f * light / k),
                            topLeft = Offset(-pad, -pad),
                            size = Size(size.width + pad * 2, size.height + pad * 2),
                            cornerRadius = CornerRadius(size.height / 2f + pad),
                            style = Stroke(1.8.dp.toPx()),
                        )
                    }
                }
                .then(if (openAnchor != null) Modifier.focusAnchor(openAnchor) else Modifier.focusRequester(openFocus))
                .then(toPageEntry)
                .onFocusChanged { focused = it.isFocused }
                /* No menu of its own: the Menu key must not fall through to 暂停. */
                .onPreviewKeyEvent { it.key == Key.Menu && it.type == KeyEventType.KeyDown }
                .then(upMemoryRoute)
                .clip(shape).background(c.panel.copy(alpha = if (c.isLight) .96f else .95f))
                .semantics { contentDescription = if (song == null) "搜索音乐" else "打开正在播放" }
                .tvClickable(
                    onClick = onOpen,
                    onLongPress = if (song == null) null else onToggle,
                    role = Role.Button,
                ),
        ) {
            Row(
                Modifier.fillMaxSize().padding(start = 6.dp, end = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CoverArt(song, Modifier.size(36.dp), 18.dp, sampleSize = 128)
                Spacer(Modifier.width(12.dp))
                if (song == null) {
                    Text("此刻，适合听点什么？", color = c.foreground, fontSize = 14.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                } else if (playbackMessage.isEmpty() && showLyric && lyric.isNotBlank()) {
                    Text(
                        lyric, color = c.foreground.copy(alpha = .92f), fontSize = 14.sp, maxLines = 1,
                        modifier = Modifier.weight(1f).focusedMarquee(activeFocused),
                    )
                } else {
                    Column(Modifier.weight(1f)) {
                        Text(song.title, color = c.foreground, fontSize = 14.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                        Text(
                            playbackMessage.ifBlank { song.artist.ifBlank { (playbackSource ?: song).sourceLabel } },
                            color = if (playbackFailed) playerAlertTextColor(c) else c.muted,
                            fontSize = when {
                                playbackFailed -> 14.sp
                                spacious -> 13.sp
                                else -> 11.sp
                            },
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (song != null) {
                    Spacer(Modifier.width(12.dp))
                    NowPlayingBars(c.accent, Modifier.height(13.dp), barWidth = 2.5.dp, active = playing)
                    Spacer(Modifier.width(10.dp))
                    Glyph("chevR", Modifier.size(11.dp), c.accent.copy(alpha = .28f + .62f * light))
                }
            }
            AuraProgress(progress = progress, height = 2.dp, modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 24.dp))
        }
    }
}

/* Room-04 纤细进度条（对齐 listen.css .transport .track）：
   未播段柔和半透明直轨，已播段高对比主题前景色（焦态切换暖金/陶土强调色），圆润流畅滑块。 */
@Composable
internal fun ProgressRail(
    progress: () -> Float,
    focused: Boolean,
    playing: Boolean,
    modifier: Modifier = Modifier,
    buffered: (() -> Float)? = null,
) {
    val c = LocalPrismColors.current
    val motion = LocalAuraMotion.current
    val activeFocused = rememberVisualFocusActive(focused)
    val thick by animateDpAsState(if (activeFocused) 3.5.dp else 2.25.dp, tween(if (motion) 160 else 0), label = "rail thickness")
    val knob by animateDpAsState(if (activeFocused) 12.dp else 8.dp, tween(if (motion) 160 else 0), label = "rail knob")
    Spacer(modifier.fillMaxHeight().graphicsLayer().drawWithCache {
        val playedColor = if (activeFocused) c.accent else c.foreground
        val unplayedColor = c.foreground.copy(alpha = if (activeFocused) .28f else .21f)
        val bufferedColor = c.foreground.copy(alpha = .34f)
        val glowColors = listOf(c.accent.copy(alpha = .32f), c.accent.copy(alpha = .08f), Color.Transparent)
        onDrawBehind {
            val y = size.height / 2f
            val w = thick.toPx()
            val knobR = knob.toPx() / 2f
            val trackStart = knobR
            val trackEnd = (size.width - knobR).coerceAtLeast(trackStart)
            val span = (trackEnd - trackStart).coerceAtLeast(0f)
            val end = trackStart + span * progress().coerceIn(0f, 1f)

            drawLine(unplayedColor, Offset(trackStart, y), Offset(trackEnd, y), w, StrokeCap.Round)
            buffered?.let { read ->
                val available = trackStart + span * read().coerceIn(0f, 1f)
                if (available > end) {
                    drawLine(bufferedColor, Offset(end, y), Offset(available, y), w, StrokeCap.Round)
                }
            }
            if (end > trackStart + 0.5f) {
                drawLine(playedColor, Offset(trackStart, y), Offset(end, y), w, StrokeCap.Round)
            }
            if (activeFocused) {
                val glowR = knobR * 2.1f
                drawCircle(
                    Brush.radialGradient(glowColors, center = Offset(end, y), radius = glowR),
                    radius = glowR,
                    center = Offset(end, y),
                )
            }
            drawCircle(playedColor, radius = knobR, center = Offset(end, y))
        }
    })
}
