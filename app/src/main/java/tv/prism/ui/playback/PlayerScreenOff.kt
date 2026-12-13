package tv.prism.ui.playback

import android.app.Activity
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.LocalPrismColors
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

@Composable
internal fun PrismScreenOff(
    active: Boolean = true,
    keepAwake: Boolean, motion: Boolean, settled: Boolean, onWake: () -> Unit,
) {
    val window = (LocalContext.current as? Activity)?.window
    val focus = remember { FocusRequester() }
    val wake by rememberUpdatedState(onWake)
    val currentActive by rememberUpdatedState(active)
    val inTouchMode = rememberInTouchMode()
    val ember = remember { Animatable(0f) }
    val entryBrightness = remember { window?.attributes?.screenBrightness }

    DisposableEffect(window, entryBrightness) {
        onDispose {
            if (window != null && entryBrightness != null) {
                window.attributes = window.attributes.apply { screenBrightness = entryBrightness }
            }
        }
    }
    LaunchedEffect(active, inTouchMode) {
        if (active) {
            if (!inTouchMode) {
                withFrameNanos { }
                runCatching { focus.requestFocus() }
            }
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
    BoxWithConstraints(
        Modifier.fillMaxSize()
            .then(if (keepAwake) Modifier.keepScreenOn() else Modifier)
            .focusRequester(focus)
            .focusProperties { canFocus = active }
            .focusable()
            .pointerInput(Unit) { detectTapGestures { if (currentActive) wake() } },
    ) {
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
            if (inTouchMode) "播放继续 · 轻点屏幕亮屏" else "播放继续 · 确定或返回亮屏",
            color = accent.copy(alpha = .58f),
            fontSize = 13.sp,
            letterSpacing = 1.4.sp,
            modifier = Modifier.align(Alignment.Center).offset(y = glowR * .76f)
                .graphicsLayer { alpha = ember.value * (.88f + .12f * sin(breath.floatValue)) },
        )
    }
}
