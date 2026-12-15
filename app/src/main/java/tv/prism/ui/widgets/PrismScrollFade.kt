package tv.prism.ui.widgets

import android.os.Build
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Bidirectional viewport edge feathering for [LazyListState].
 *
 * Allocates zero offscreen GPU buffers while resting unclipped (`CompositingStrategy.Auto`), and
 * smoothly dissolves scrolled content at the top and/or bottom edges via `BlendMode.DstIn` so
 * bright cards and titles never clip with a harsh razor line under headers or above MiniPlayer.
 *
 * Bypassed on [AuraVisualTier.Lite] and Android <= 9 (API < 29, legacy OpenGL FrameBuilder
 * pipeline where full-viewport `CompositingStrategy.Offscreen` + `DstIn` gradient masks thrash
 * the 1 MB `GradientCache` and raise frame times to ~69 ms on TV hardware).
 */
@Composable
internal fun Modifier.viewportScrollFade(
    listState: LazyListState,
    topFade: Dp = 24.dp,
    bottomFade: Dp = 20.dp,
): Modifier {
    if (LocalAuraVisualTier.current == AuraVisualTier.Lite || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return this
    return this
        .graphicsLayer {
            val hasTop = listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0
            val hasBottom = listState.canScrollForward
            compositingStrategy = if (hasTop || hasBottom) CompositingStrategy.Offscreen else CompositingStrategy.Auto
        }
        .drawWithContent {
            drawContent()
            val height = size.height
            if (height <= 1f) return@drawWithContent
            val maxTopPx = topFade.toPx().coerceAtMost(height * 0.22f)
            val maxBottomPx = bottomFade.toPx().coerceAtMost(height * 0.22f)
            val topPx = when {
                maxTopPx <= 0.5f -> 0f
                listState.firstVisibleItemIndex > 0 -> maxTopPx
                else -> listState.firstVisibleItemScrollOffset.toFloat().coerceIn(0f, maxTopPx)
            }
            val bottomPx = if (maxBottomPx > 0.5f && listState.canScrollForward) maxBottomPx else 0f
            drawEdgeFadeMask(height, topPx, bottomPx)
        }
}

/**
 * Bidirectional viewport edge feathering for [ScrollState].
 * MUST be placed **before** `.verticalScroll(scrollState)` in the modifier chain so the gradient
 * stays anchored to the outer viewport bounds rather than translating with inner content.
 */
@Composable
internal fun Modifier.viewportScrollFade(
    scrollState: ScrollState,
    topFade: Dp = 24.dp,
    bottomFade: Dp = 20.dp,
): Modifier {
    if (LocalAuraVisualTier.current == AuraVisualTier.Lite || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return this
    return this
        .graphicsLayer {
            val hasTop = scrollState.value > 0
            val hasBottom = scrollState.value < scrollState.maxValue && scrollState.maxValue < Int.MAX_VALUE
            compositingStrategy = if (hasTop || hasBottom) CompositingStrategy.Offscreen else CompositingStrategy.Auto
        }
        .drawWithContent {
            drawContent()
            val height = size.height
            if (height <= 1f) return@drawWithContent
            val maxTopPx = topFade.toPx().coerceAtMost(height * 0.22f)
            val maxBottomPx = bottomFade.toPx().coerceAtMost(height * 0.22f)
            val topPx = if (maxTopPx > 0.5f) scrollState.value.toFloat().coerceIn(0f, maxTopPx) else 0f
            val remaining = if (scrollState.maxValue < Int.MAX_VALUE) (scrollState.maxValue - scrollState.value).coerceAtLeast(0) else 0
            val bottomPx = if (maxBottomPx > 0.5f) remaining.toFloat().coerceIn(0f, maxBottomPx) else 0f
            drawEdgeFadeMask(height, topPx, bottomPx)
        }
}

private fun ContentDrawScope.drawEdgeFadeMask(
    height: Float,
    topPx: Float,
    bottomPx: Float,
) {
    val fadeTop = topPx > 0.5f
    val fadeBottom = bottomPx > 0.5f
    if (!fadeTop && !fadeBottom) return
    val topStop = (topPx / height).coerceIn(0.001f, 0.25f)
    val bottomStop = (1f - bottomPx / height).coerceIn(0.75f, 0.999f)
    val brush = when {
        fadeTop && fadeBottom -> Brush.verticalGradient(
            0f to Color.Transparent,
            topStop to Color.Black,
            bottomStop to Color.Black,
            1f to Color.Transparent,
        )
        fadeTop -> Brush.verticalGradient(
            0f to Color.Transparent,
            topStop to Color.Black,
            1f to Color.Black,
        )
        else -> Brush.verticalGradient(
            0f to Color.Black,
            bottomStop to Color.Black,
            1f to Color.Transparent,
        )
    }
    drawRect(brush = brush, blendMode = BlendMode.DstIn)
}
