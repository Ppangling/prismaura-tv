package tv.prism.ui.widgets

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOutCubic
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val HeartSparkAngles = floatArrayOf(15f, 75f, 135f, 195f, 255f, 315f)

@Stable
internal class FavoriteHeartMotion {
    val scale = Animatable(1f)
    val ringProgress = Animatable(0f)
    private var pendingUntil = 0L

    fun onUserToggle() {
        pendingUntil = SystemClock.elapsedRealtime() + 1_500L
    }

    // Only animate a confirmed icon change shortly after a local click.
    fun consumeToggle(): Boolean {
        val pending = SystemClock.elapsedRealtime() < pendingUntil
        pendingUntil = 0L
        return pending
    }
}

@Composable
internal fun rememberFavoriteHeartMotion(
    icon: String,
    motion: Boolean = LocalAuraMotion.current,
): FavoriteHeartMotion? {
    if (!motion || (icon != "heart" && icon != "heartFilled")) return null
    val heart = remember { FavoriteHeartMotion() }
    LaunchedEffect(icon) {
        val animate = heart.consumeToggle()
        val scale = heart.scale
        val ringProgress = heart.ringProgress
        ringProgress.snapTo(0f)
        if (!animate) {
            scale.snapTo(1f)
        } else if (icon == "heartFilled") {
            launch {
                scale.snapTo(0.86f)
                scale.animateTo(1.18f, tween(115, easing = EaseOutCubic))
                scale.animateTo(0.96f, tween(70, easing = FastOutSlowInEasing))
                scale.animateTo(1f, tween(95, easing = FastOutSlowInEasing))
            }
            launch {
                ringProgress.animateTo(1f, tween(280, easing = EaseOutCubic))
            }
        } else {
            scale.snapTo(0.88f)
            scale.animateTo(1f, tween(150, easing = FastOutSlowInEasing))
        }
    }
    return heart
}

internal fun Modifier.favoriteHeartBurst(
    heartMotion: FavoriteHeartMotion?,
    accentColor: Color,
    sparks: Boolean = true,
    radiusScale: Float = 1f,
): Modifier = if (heartMotion == null) this else drawBehind {
    val p = heartMotion.ringProgress.value
    if (p > .005f && p < .995f) {
        val baseR = (size.minDimension / 2f) * radiusScale
        val ringR = baseR * (.86f + .46f * p)
        val ringAlpha = .58f * (1f - p) * (1f - p)
        val strokeW = (1.6f - .9f * p).coerceAtLeast(.5f).dp.toPx()
        drawCircle(
            color = accentColor.copy(alpha = ringAlpha),
            radius = ringR,
            style = Stroke(strokeW),
        )
        if (sparks) {
            val sparkAlpha = .70f * (1f - p)
            val sparkStart = baseR * .88f
            for (i in HeartSparkAngles.indices) {
                val rad = HeartSparkAngles[i] * (PI.toFloat() / 180f)
                val sparkEnd = baseR * (1.24f + if (i % 2 == 0) .08f else 0f)
                val dist = sparkStart + (sparkEnd - sparkStart) * p
                val dotR = (if (i % 2 == 0) 1.5f else 1.1f).dp.toPx() * (1f - .55f * p)
                drawCircle(
                    color = accentColor.copy(alpha = sparkAlpha),
                    radius = dotR,
                    center = Offset(center.x + cos(rad) * dist, center.y + sin(rad) * dist),
                )
            }
        }
    }
}

internal fun Modifier.favoriteHeartScale(
    heartMotion: FavoriteHeartMotion?,
): Modifier = if (heartMotion == null) {
    this
} else {
    graphicsLayer {
        val s = heartMotion.scale.value
        scaleX = s
        scaleY = s
    }
}

/**
 * Animated heart badge for track rows and headers.
 * Only animates when the SAME item transitions `false -> true` while mounted (never on scroll reuse).
 */
@Composable
internal fun FavoriteHeartBadge(
    favorite: Boolean,
    itemKey: Any?,
    color: Color,
    size: Dp,
    modifier: Modifier = Modifier,
    contentDescription: String? = "已收藏",
) {
    val motion = LocalAuraMotion.current
    val badgeMotion = remember { FavoriteHeartMotion() }
    val scale = badgeMotion.scale
    val ring = badgeMotion.ringProgress
    var lastKey by remember { mutableStateOf(itemKey) }
    var lastFav by remember { mutableStateOf(favorite) }

    LaunchedEffect(itemKey, favorite) {
        val sameItem = itemKey == lastKey
        val newlyFavorited = sameItem && !lastFav && favorite
        lastKey = itemKey
        lastFav = favorite
        if (newlyFavorited && motion) {
            launch {
                scale.snapTo(0.72f)
                scale.animateTo(1.22f, tween(120, easing = EaseOutCubic))
                scale.animateTo(1f, tween(120, easing = FastOutSlowInEasing))
            }
            launch {
                ring.snapTo(0f)
                ring.animateTo(1f, tween(260, easing = EaseOutCubic))
            }
        } else {
            if (scale.value != 1f) scale.snapTo(1f)
            if (ring.value != 0f) ring.snapTo(0f)
        }
    }

    if (!favorite) return
    Box(
        modifier = modifier
            .size(size)
            .favoriteHeartBurst(badgeMotion, accentColor = color, sparks = false, radiusScale = 1.2f)
            .then(
                if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription }
                else Modifier,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(
            "heartFilled",
            Modifier.size(size).favoriteHeartScale(badgeMotion),
            color,
        )
    }
}
