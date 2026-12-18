package tv.prism.ui.widgets

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.Path
import androidx.core.graphics.createBitmap
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt
import tv.prism.sources.MusicPlatform
import tv.prism.ui.LocalDeviceProfile

private data class PlatformBadgeSpec(
    val backdrop: Color?,
    val scale: Float,
    val crop: Boolean = false,
)

private fun platformBadgeSpec(platform: MusicPlatform): PlatformBadgeSpec = when (platform) {
    MusicPlatform.SUBSONIC -> PlatformBadgeSpec(Color.White, 1f)
    MusicPlatform.NETEASE -> PlatformBadgeSpec(Color(0xFFD43C33), .70f)
    MusicPlatform.BILIBILI -> PlatformBadgeSpec(Color(0xFF00A1D6), .70f)
    MusicPlatform.SPOTIFY -> PlatformBadgeSpec(Color(0xFF0D1110), .94f)
    MusicPlatform.YOUTUBE -> PlatformBadgeSpec(Color(0xFF161618), .96f)
    MusicPlatform.LIZHI -> PlatformBadgeSpec(Color(0xFFD20B54), 1.40f, crop = true)
    MusicPlatform.HUAWEI -> PlatformBadgeSpec(Color(0xFF6981E9), 1.14f, crop = true)
    MusicPlatform.FIVESING -> PlatformBadgeSpec(Color.White, .82f)
    MusicPlatform.QIANQIAN -> PlatformBadgeSpec(Color(0xFFF8F9FA), .82f)
    MusicPlatform.FANQIE -> PlatformBadgeSpec(Color.White, 1.04f, crop = true)
    MusicPlatform.MISSEVAN -> PlatformBadgeSpec(Color.White, 1.08f, crop = true)
    else -> PlatformBadgeSpec(null, 1.04f, crop = true)
}

/** Rasterize the same vector or bitmap badge for the remote, off the UI thread. */
internal fun platformBadgePng(context: Context, platform: MusicPlatform): ByteArray {
    val size = 64
    val spec = platformBadgeSpec(platform)
    val icon = requireNotNull(context.getDrawable(requireNotNull(platform.icon))).mutate()
    val bitmap = createBitmap(size, size)
    spec.backdrop?.let { bitmap.eraseColor(it.toArgb()) }
    val canvas = AndroidCanvas(bitmap)
    val width = icon.intrinsicWidth.coerceAtLeast(1)
    val height = icon.intrinsicHeight.coerceAtLeast(1)
    val scale = size * spec.scale / (if (spec.crop) minOf(width, height) else maxOf(width, height))
    val dx = ((size - width * scale) / 2).roundToInt()
    val dy = ((size - height * scale) / 2).roundToInt()
    icon.setBounds(dx, dy, size - dx, size - dy)
    icon.draw(canvas)
    return ByteArrayOutputStream().apply {
        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, this))
    }.toByteArray()
}

@Composable fun PlatformIcon(platform: MusicPlatform, modifier: Modifier = Modifier) {
    val c = LocalPrismColors.current
    val shape = RoundedCornerShape(percent = 24)
    val spec = platformBadgeSpec(platform)
    val borderAlpha = if (c.background.luminance() > .5f) .16f else .10f
    Box(modifier.clip(shape).background(spec.backdrop ?: c.panel)
        .border(0.5.dp, c.foreground.copy(alpha = borderAlpha), shape)
        .semantics { contentDescription = platform.label }, contentAlignment = Alignment.Center) {
        if (platform.icon != null) {
            val artModifier = if (spec.crop) {
                Modifier.fillMaxSize().graphicsLayer {
                    scaleX = spec.scale
                    scaleY = spec.scale
                }
            } else {
                Modifier.fillMaxSize(spec.scale)
            }
            Image(
                painterResource(platform.icon),
                null,
                artModifier,
                contentScale = if (spec.crop) ContentScale.Crop else ContentScale.Fit,
            )
        } else Canvas(Modifier.fillMaxSize(.62f)) {
            val stroke = 2.dp.toPx()
            if (platform == MusicPlatform.AGGREGATE) {
                val nodes = listOf(Offset(size.width * .2f, size.height * .2f), Offset(size.width * .8f, size.height * .2f),
                    Offset(size.width * .2f, size.height * .8f), Offset(size.width * .8f, size.height * .8f))
                nodes.forEach { point ->
                    drawLine(c.accent.copy(alpha = .6f), center, point, stroke, StrokeCap.Round)
                    drawCircle(c.accent, radius = size.minDimension * .10f, center = point)
                }
                drawCircle(c.accent, radius = size.minDimension * .14f, center = center)
            } else if (platform != MusicPlatform.LOCAL && platform != MusicPlatform.CUSTOM) {
                drawLine(c.accent, Offset(size.width * .62f, size.height * .16f), Offset(size.width * .62f, size.height * .68f), stroke, StrokeCap.Round)
                drawLine(c.accent, Offset(size.width * .62f, size.height * .16f), Offset(size.width * .86f, size.height * .10f), stroke, StrokeCap.Round)
                drawCircle(c.accent, radius = size.minDimension * .16f, center = Offset(size.width * .46f, size.height * .72f))
            } else {
                val path = androidx.compose.ui.graphics.Path().apply {
                    moveTo(size.width * .5f, 0f); lineTo(size.width, size.height * .5f)
                    lineTo(size.width * .5f, size.height); lineTo(0f, size.height * .5f); close()
                }
                drawPath(path, c.accent, style = Stroke(stroke))
            }
        }
    }
}

@Composable fun PlatformAction(
    platform: MusicPlatform,
    label: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    onLongPress: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    PrismAction(
        label = label,
        onClick = onClick,
        modifier = modifier,
        active = active,
        onLongPress = onLongPress,
        leading = { PlatformIcon(platform, Modifier.size(20.dp)) },
        trailingIcon = if (active) "check" else null,
    )
}

@Composable
internal fun Glyph(kind: String, modifier: Modifier = Modifier, color: Color) {
    Canvas(modifier) {
        val s = size.minDimension
        val w = 1.5.dp.toPx()
        fun p(x: Float, y: Float) = Offset(x * s, y * s)
        fun path(block: Path.() -> Unit) = Path().apply(block)
        when (kind) {
            "back" -> drawPath(path { moveTo(s * .60f, s * .22f); lineTo(s * .38f, s * .5f); lineTo(s * .60f, s * .78f) },
                color, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
            "play" -> drawPath(path { moveTo(s * .34f, s * .18f); lineTo(s * .82f, s * .5f); lineTo(s * .34f, s * .82f); close() }, color)
            "playOutline" -> drawPath(
                path { moveTo(s * .34f, s * .20f); lineTo(s * .80f, s * .50f); lineTo(s * .34f, s * .80f); close() },
                color,
                style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
            "pause" -> {
                drawRoundRect(color, topLeft = p(.33f, .20f), size = Size(s * .11f, s * .60f), cornerRadius = CornerRadius(s * .02f))
                drawRoundRect(color, topLeft = p(.56f, .20f), size = Size(s * .11f, s * .60f), cornerRadius = CornerRadius(s * .02f))
            }
            "prev" -> {
                drawRoundRect(color, topLeft = p(.22f, .20f), size = Size(s * .07f, s * .60f), cornerRadius = CornerRadius(s * .02f))
                drawPath(path { moveTo(s * .80f, s * .20f); lineTo(s * .36f, s * .5f); lineTo(s * .80f, s * .80f); close() }, color)
            }
            "next" -> {
                drawRoundRect(color, topLeft = p(.71f, .20f), size = Size(s * .07f, s * .60f), cornerRadius = CornerRadius(s * .02f))
                drawPath(path { moveTo(s * .20f, s * .20f); lineTo(s * .64f, s * .5f); lineTo(s * .20f, s * .80f); close() }, color)
            }
            "rewind" -> {
                drawPath(path { moveTo(s * .50f, s * .22f); lineTo(s * .16f, s * .50f); lineTo(s * .50f, s * .78f); close() }, color)
                drawPath(path { moveTo(s * .84f, s * .22f); lineTo(s * .50f, s * .50f); lineTo(s * .84f, s * .78f); close() }, color)
            }
            "forward" -> {
                drawPath(path { moveTo(s * .16f, s * .22f); lineTo(s * .50f, s * .50f); lineTo(s * .16f, s * .78f); close() }, color)
                drawPath(path { moveTo(s * .50f, s * .22f); lineTo(s * .84f, s * .50f); lineTo(s * .50f, s * .78f); close() }, color)
            }
            "heart", "heartFilled" -> {
                val h = path {
                    moveTo(s * .50f, s * .88f)
                    lineTo(s * .20f, s * .58f)
                    cubicTo(s * -.10f, s * .28f, s * .24f, s * -.04f, s * .50f, s * .21f)
                    cubicTo(s * .76f, s * -.04f, s * 1.10f, s * .28f, s * .80f, s * .58f)
                    close()
                }
                val outline = Stroke(s * .08f, join = StrokeJoin.Round)
                if (kind == "heartFilled") drawPath(h, color)
                drawPath(h, color, style = outline)
            }
            "aurora" -> {
                val upper = path {
                    moveTo(s * .08f, s * .60f)
                    cubicTo(s * .30f, s * .16f, s * .46f, s * .86f, s * .92f, s * .36f)
                }
                val lower = path {
                    moveTo(s * .08f, s * .78f)
                    cubicTo(s * .30f, s * .34f, s * .46f, s * .98f, s * .92f, s * .54f)
                }
                drawPath(upper, color, style = Stroke(w, cap = StrokeCap.Round))
                drawPath(lower, color.copy(alpha = .45f), style = Stroke(w, cap = StrokeCap.Round))
            }
            "radio" -> {
                val line = Stroke(s * .08f, cap = StrokeCap.Round)
                drawCircle(color, s * .09f, p(.5f, .5f), style = line)
                for (r in listOf(.25f, .42f)) {
                    for (angle in listOf(-45f, 135f)) {
                        drawArc(color, angle, 90f, false, p(.5f - r, .5f - r), Size(s * r * 2, s * r * 2), style = line)
                    }
                }
            }
            "cloud" -> drawPath(path {
                moveTo(s * .36f, s * .79f)
                cubicTo(s * -.08f, s * .79f, s * .04f, s * .16f, s * .40f, s * .21f)
                cubicTo(s * .53f, s * .21f, s * .61f, s * .29f, s * .66f, s * .41f)
                lineTo(s * .73f, s * .41f)
                cubicTo(s * .98f, s * .41f, s * .98f, s * .79f, s * .73f, s * .79f)
                close()
            }, color, style = Stroke(s * .08f, join = StrokeJoin.Round))
            "keyboard" -> {
                drawRoundRect(color, p(.08f, .24f), Size(s * .84f, s * .52f), CornerRadius(s * .05f), style = Stroke(w))
                for (x in listOf(.25f, .42f, .59f, .76f)) for (y in listOf(.39f, .53f))
                    drawCircle(color, s * .025f, p(x, y))
                drawLine(color, p(.34f, .66f), p(.66f, .66f), w, StrokeCap.Round)
            }
            "checklist" -> {
                for (y in listOf(.32f, .66f)) {
                    drawLine(color, p(.15f, y), p(.25f, y + .09f), w, StrokeCap.Round)
                    drawLine(color, p(.25f, y + .09f), p(.40f, y - .08f), w, StrokeCap.Round)
                    drawLine(color, p(.54f, y), p(.86f, y), w, StrokeCap.Round)
                }
            }
            "trendUp" -> drawPath(path {
                moveTo(s * .14f, s * .74f)
                lineTo(s * .39f, s * .49f)
                lineTo(s * .55f, s * .62f)
                lineTo(s * .85f, s * .30f)
                moveTo(s * .60f, s * .30f)
                lineTo(s * .85f, s * .30f)
                lineTo(s * .85f, s * .55f)
            }, color, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
            "list" -> for (y in listOf(.28f, .5f, .72f)) drawLine(color, p(.22f, y), p(.78f, y), w, StrokeCap.Round)
            "queue", "queueAdd" -> {
                val line = s * .08f
                fun segment(x: Float, y: Float, endX: Float, endY: Float) =
                    drawLine(color, p(x, y), p(endX, endY), line, StrokeCap.Round)
                segment(.125f, .25f, .67f, .25f)
                segment(.125f, .50f, .46f, .50f)
                if (kind == "queue") {
                    segment(.125f, .75f, .50f, .75f)
                    segment(.875f, .25f, .875f, .645f)
                    drawCircle(color, s * .105f, p(.77f, .645f), style = Stroke(line))
                } else {
                    segment(.125f, .75f, .67f, .75f)
                    segment(.75f, .375f, .75f, .625f)
                    segment(.625f, .50f, .875f, .50f)
                }
            }
            /* 顺序播放：单向直行箭头，与列表循环、单曲循环、随机播放同属箭头家族，远距离与队列图标清晰区分。 */
            "sequential" -> {
                drawLine(color, p(.16f, .50f), p(.82f, .50f), w, StrokeCap.Round)
                drawPath(path {
                    moveTo(s * .58f, s * .26f)
                    lineTo(s * .82f, s * .50f)
                    lineTo(s * .58f, s * .74f)
                }, color, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            "queueNext" -> {
                drawLine(color, p(.12f, .23f), p(.55f, .23f), w, StrokeCap.Round)
                drawLine(color, p(.12f, .55f), p(.55f, .55f), w, StrokeCap.Round)
                drawLine(color, p(.12f, .80f), p(.82f, .80f), w, StrokeCap.Round)
                drawPath(path { moveTo(s * .76f, s * .10f); lineTo(s * .76f, s * .55f); lineTo(s * .61f, s * .40f)
                    moveTo(s * .76f, s * .55f); lineTo(s * .91f, s * .40f) }, color, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            "add", "plus" -> {
                drawLine(color, p(.5f, .2f), p(.5f, .8f), w, StrokeCap.Round)
                drawLine(color, p(.2f, .5f), p(.8f, .5f), w, StrokeCap.Round)
            }
            "shuffle" -> {
                drawLine(color, p(.15f, .30f), p(.32f, .30f), w, StrokeCap.Round)
                drawLine(color, p(.32f, .30f), p(.68f, .70f), w, StrokeCap.Round)
                drawLine(color, p(.68f, .70f), p(.85f, .70f), w, StrokeCap.Round)
                drawLine(color, p(.15f, .70f), p(.32f, .70f), w, StrokeCap.Round)
                drawLine(color, p(.32f, .70f), p(.68f, .30f), w, StrokeCap.Round)
                drawLine(color, p(.68f, .30f), p(.85f, .30f), w, StrokeCap.Round)
                drawLine(color, p(.74f, .20f), p(.85f, .30f), w, StrokeCap.Round)
                drawLine(color, p(.85f, .30f), p(.74f, .40f), w, StrokeCap.Round)
                drawLine(color, p(.74f, .60f), p(.85f, .70f), w, StrokeCap.Round)
                drawLine(color, p(.85f, .70f), p(.74f, .80f), w, StrokeCap.Round)
            }
            "repeat", "repeatOne" -> {
                drawLine(color, p(.2f, .32f), p(.8f, .32f), w, StrokeCap.Round)
                drawLine(color, p(.65f, .17f), p(.8f, .32f), w, StrokeCap.Round)
                drawLine(color, p(.8f, .32f), p(.65f, .47f), w, StrokeCap.Round)
                drawLine(color, p(.8f, .68f), p(.2f, .68f), w, StrokeCap.Round)
                drawLine(color, p(.35f, .53f), p(.2f, .68f), w, StrokeCap.Round)
                drawLine(color, p(.2f, .68f), p(.35f, .83f), w, StrokeCap.Round)
                if (kind == "repeatOne") {
                    drawLine(color, p(.46f, .44f), p(.51f, .40f), w, StrokeCap.Round)
                    drawLine(color, p(.51f, .40f), p(.51f, .60f), w, StrokeCap.Round)
                    drawLine(color, p(.46f, .60f), p(.56f, .60f), w, StrokeCap.Round)
                }
            }
            "diamond" -> drawPath(path {
                moveTo(s * .5f, s * .10f); lineTo(s * .90f, s * .5f); lineTo(s * .5f, s * .90f); lineTo(s * .10f, s * .5f); close()
            }, color, style = Stroke(w * .8f, join = StrokeJoin.Round))
            /* 音质不是信号强度：递增的柱子只会被读成 Wi-Fi 信号格。改成推子——三根暗轨各挂
               一个滑块，滑块高低错开，读作「在调声音的那一档」。轨道压到 w*.55 且不做端点，
               滑块才占主导，整块形状是横竖交织的，不会退化成柱状图。 */
            "settings", "fader" -> {
                val knobs = listOf(.60f, .30f, .47f)
                listOf(.24f, .50f, .76f).forEachIndexed { i, x ->
                    drawLine(color.copy(alpha = .34f), p(x, .13f), p(x, .87f), w * .55f, StrokeCap.Round)
                    drawRoundRect(
                        color, topLeft = Offset(s * (x - .095f), s * (knobs[i] - .05f)),
                        size = Size(s * .19f, s * .10f), cornerRadius = CornerRadius(s * .05f),
                    )
                }
            }
            "search" -> {
                drawCircle(color, radius = s * .27f, center = p(.44f, .44f), style = Stroke(w))
                drawLine(color, p(.64f, .64f), p(.84f, .84f), w, StrokeCap.Round)
            }
            "history" -> {
                drawCircle(color, radius = s * .30f, center = p(.5f, .52f), style = Stroke(w))
                drawLine(color, p(.5f, .52f), p(.5f, .34f), w, StrokeCap.Round)
                drawLine(color, p(.5f, .52f), p(.66f, .60f), w, StrokeCap.Round)
            }
            "undo" -> {
                drawArc(color, startAngle = -90f, sweepAngle = -300f, useCenter = false,
                    topLeft = p(.24f, .26f), size = Size(s * .52f, s * .52f), style = Stroke(w, cap = StrokeCap.Round))
                val tip = p(.5f, .26f)
                drawLine(color, tip, Offset(tip.x + s * .13f, tip.y - s * .06f), w, StrokeCap.Round)
                drawLine(color, tip, Offset(tip.x + s * .11f, tip.y + s * .10f), w, StrokeCap.Round)
            }
            "qr" -> {
                for (corner in listOf(p(.18f, .18f), p(.56f, .18f), p(.18f, .56f))) {
                    drawRoundRect(color, topLeft = corner, size = Size(s * .26f, s * .26f),
                        cornerRadius = CornerRadius(s * .04f), style = Stroke(w * .9f))
                }
                drawRoundRect(color, topLeft = p(.62f, .62f), size = Size(s * .08f, s * .08f))
                drawRoundRect(color, topLeft = p(.76f, .62f), size = Size(s * .08f, s * .08f))
                drawRoundRect(color, topLeft = p(.62f, .76f), size = Size(s * .08f, s * .08f))
            }
            "mv" -> {
                drawRoundRect(color, topLeft = p(.14f, .24f), size = Size(s * .72f, s * .52f),
                    cornerRadius = CornerRadius(s * .06f), style = Stroke(w))
                drawPath(path { moveTo(s * .42f, s * .38f); lineTo(s * .66f, s * .5f); lineTo(s * .42f, s * .62f); close() }, color)
            }
            "artist" -> {
                drawCircle(color, radius = s * .14f, center = p(.5f, .34f), style = Stroke(w))
                drawPath(path {
                    moveTo(s * .22f, s * .80f)
                    cubicTo(s * .24f, s * .58f, s * .38f, s * .53f, s * .5f, s * .53f)
                    cubicTo(s * .62f, s * .53f, s * .76f, s * .58f, s * .78f, s * .80f)
                }, color, style = Stroke(w, cap = StrokeCap.Round))
            }
            /* A microphone reads as "the singer" faster than a bust at 22dp. */
            "mic" -> {
                drawRoundRect(color, topLeft = p(.385f, .12f), size = Size(s * .23f, s * .36f),
                    cornerRadius = CornerRadius(s * .115f), style = Stroke(w))
                drawArc(color, startAngle = 0f, sweepAngle = 180f, useCenter = false,
                    topLeft = p(.30f, .30f), size = Size(s * .40f, s * .34f), style = Stroke(w, cap = StrokeCap.Round))
                drawLine(color, p(.5f, .64f), p(.5f, .80f), w, StrokeCap.Round)
                drawLine(color, p(.34f, .82f), p(.66f, .82f), w, StrokeCap.Round)
            }
            "album" -> {
                drawCircle(color, radius = s * .30f, center = p(.5f, .5f), style = Stroke(w))
                drawCircle(color, radius = s * .20f, center = p(.5f, .5f), style = Stroke(w * .7f))
                drawCircle(color, radius = s * .075f, center = p(.5f, .5f))
            }
            "trash" -> {
                drawLine(color, p(.2f, .30f), p(.8f, .30f), w, StrokeCap.Round)
                drawLine(color, p(.4f, .22f), p(.6f, .22f), w, StrokeCap.Round)
                drawPath(path {
                    moveTo(s * .3f, s * .3f); lineTo(s * .34f, s * .82f); lineTo(s * .66f, s * .82f); lineTo(s * .7f, s * .3f)
                }, color, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
                drawLine(color, p(.44f, .42f), p(.45f, .7f), w * .8f, StrokeCap.Round)
                drawLine(color, p(.56f, .42f), p(.55f, .7f), w * .8f, StrokeCap.Round)
            }
            "close" -> {
                drawLine(color, p(.28f, .28f), p(.72f, .72f), w, StrokeCap.Round)
                drawLine(color, p(.72f, .28f), p(.28f, .72f), w, StrokeCap.Round)
            }
            /* One stroke, no frame: the selection control already draws the box around it. */
            "disabled" -> {
                drawCircle(color, s * .35f, style = Stroke(w))
                drawLine(color, p(.34f, .5f), p(.66f, .5f), w, StrokeCap.Round)
            }
            "enabled", "check" -> drawPath(path {
                moveTo(s * .26f, s * .53f); lineTo(s * .43f, s * .71f); lineTo(s * .75f, s * .29f)
            }, color, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
            "lock" -> {
                drawRoundRect(
                    color,
                    topLeft = p(.21f, .44f),
                    size = Size(s * .58f, s * .42f),
                    cornerRadius = CornerRadius(s * .10f),
                    style = Stroke(w),
                )
                drawArc(
                    color,
                    startAngle = 180f,
                    sweepAngle = 180f,
                    useCenter = false,
                    topLeft = p(.31f, .16f),
                    size = Size(s * .38f, s * .42f),
                    style = Stroke(w, cap = StrokeCap.Round),
                )
                drawLine(color, p(.31f, .37f), p(.31f, .44f), w, StrokeCap.Round)
                drawLine(color, p(.69f, .37f), p(.69f, .44f), w, StrokeCap.Round)
                drawCircle(color, radius = s * .055f, center = p(.50f, .64f))
            }
            "unlock" -> {
                drawRoundRect(
                    color,
                    topLeft = p(.21f, .44f),
                    size = Size(s * .58f, s * .42f),
                    cornerRadius = CornerRadius(s * .10f),
                    style = Stroke(w),
                )
                drawArc(
                    color,
                    startAngle = 180f,
                    sweepAngle = 155f,
                    useCenter = false,
                    topLeft = p(.31f, .14f),
                    size = Size(s * .38f, s * .40f),
                    style = Stroke(w, cap = StrokeCap.Round),
                )
                drawLine(color, p(.31f, .34f), p(.31f, .44f), w, StrokeCap.Round)
                drawCircle(color, radius = s * .055f, center = p(.50f, .64f))
            }
            "github" -> {
                // Clean Octocat silhouette scaled to 0..1 viewBox (from standard 24x24 GitHub mark).
                val k = s / 24f
                drawPath(path {
                    moveTo(12f * k, 2.2f * k)
                    cubicTo(6.48f * k, 2.2f * k, 2f * k, 6.72f * k, 2f * k, 12.28f * k)
                    cubicTo(2f * k, 16.73f * k, 4.87f * k, 20.51f * k, 8.84f * k, 21.84f * k)
                    cubicTo(9.34f * k, 21.93f * k, 9.52f * k, 21.62f * k, 9.52f * k, 21.35f * k)
                    cubicTo(9.52f * k, 21.11f * k, 9.51f * k, 20.47f * k, 9.51f * k, 19.62f * k)
                    cubicTo(6.73f * k, 20.23f * k, 6.14f * k, 18.27f * k, 6.14f * k, 18.27f * k)
                    cubicTo(5.68f * k, 17.11f * k, 5.03f * k, 16.80f * k, 5.03f * k, 16.80f * k)
                    cubicTo(4.12f * k, 16.18f * k, 5.10f * k, 16.19f * k, 5.10f * k, 16.19f * k)
                    cubicTo(6.10f * k, 16.26f * k, 6.63f * k, 17.23f * k, 6.63f * k, 17.23f * k)
                    cubicTo(7.52f * k, 18.77f * k, 8.97f * k, 18.33f * k, 9.54f * k, 18.07f * k)
                    cubicTo(9.63f * k, 17.42f * k, 9.89f * k, 16.98f * k, 10.17f * k, 16.73f * k)
                    cubicTo(7.95f * k, 16.48f * k, 5.62f * k, 15.61f * k, 5.62f * k, 11.75f * k)
                    cubicTo(5.62f * k, 10.65f * k, 6.01f * k, 9.75f * k, 6.65f * k, 9.05f * k)
                    cubicTo(6.55f * k, 8.79f * k, 6.20f * k, 7.77f * k, 6.75f * k, 6.38f * k)
                    cubicTo(6.75f * k, 6.38f * k, 7.59f * k, 6.11f * k, 9.50f * k, 7.41f * k)
                    cubicTo(10.30f * k, 7.19f * k, 11.15f * k, 7.08f * k, 12f * k, 7.07f * k)
                    cubicTo(12.85f * k, 7.08f * k, 13.70f * k, 7.19f * k, 14.50f * k, 7.41f * k)
                    cubicTo(16.41f * k, 6.11f * k, 17.25f * k, 6.38f * k, 17.25f * k, 6.38f * k)
                    cubicTo(17.80f * k, 7.77f * k, 17.45f * k, 8.79f * k, 17.35f * k, 9.05f * k)
                    cubicTo(17.99f * k, 9.75f * k, 18.38f * k, 10.65f * k, 18.38f * k, 11.75f * k)
                    cubicTo(18.38f * k, 15.62f * k, 16.04f * k, 16.47f * k, 13.81f * k, 16.72f * k)
                    cubicTo(14.17f * k, 17.03f * k, 14.49f * k, 17.64f * k, 14.49f * k, 18.58f * k)
                    cubicTo(14.49f * k, 19.93f * k, 14.48f * k, 21.02f * k, 14.48f * k, 21.35f * k)
                    cubicTo(14.48f * k, 21.62f * k, 14.66f * k, 21.94f * k, 15.17f * k, 21.84f * k)
                    cubicTo(19.14f * k, 20.51f * k, 22f * k, 16.73f * k, 22f * k, 12.28f * k)
                    cubicTo(22f * k, 6.72f * k, 17.52f * k, 2.2f * k, 12f * k, 2.2f * k)
                    close()
                }, color)
            }
            /* Four corner brackets: "give this the whole screen". */
            "expand" -> {
                fun corner(x: Float, y: Float, dx: Float, dy: Float) {
                    drawLine(color, p(x, y), p(x + dx, y), w, StrokeCap.Round)
                    drawLine(color, p(x, y), p(x, y + dy), w, StrokeCap.Round)
                }
                corner(.18f, .18f, .16f, .16f)
                corner(.82f, .18f, -.16f, .16f)
                corner(.18f, .82f, .16f, -.16f)
                corner(.82f, .82f, -.16f, -.16f)
            }
            /* Centered lyric stanza flanked by quiet focus arcs: pure lyric immersion, distinct from fullscreen. */
            "immersion" -> {
                drawLine(color.copy(alpha = .48f), p(.32f, .24f), p(.68f, .24f), w * .95f, StrokeCap.Round)
                drawLine(color, p(.18f, .50f), p(.82f, .50f), w * 1.25f, StrokeCap.Round)
                drawLine(color.copy(alpha = .48f), p(.35f, .76f), p(.65f, .76f), w * .95f, StrokeCap.Round)
                drawArc(color.copy(alpha = .42f), startAngle = 135f, sweepAngle = 90f, useCenter = false,
                    topLeft = p(.06f, .22f), size = Size(s * .20f, s * .56f), style = Stroke(w * .85f, cap = StrokeCap.Round))
                drawArc(color.copy(alpha = .42f), startAngle = -45f, sweepAngle = 90f, useCenter = false,
                    topLeft = p(.74f, .22f), size = Size(s * .20f, s * .56f), style = Stroke(w * .85f, cap = StrokeCap.Round))
            }
            /* Gallery frame with a minimalist clock dial + artwork plinth: ambient living-room clock frame. */
            "gallery" -> {
                drawRoundRect(color, topLeft = p(.12f, .20f), size = Size(s * .76f, s * .60f),
                    cornerRadius = CornerRadius(s * .09f), style = Stroke(w))
                drawCircle(color.copy(alpha = .85f), radius = s * .13f, center = p(.35f, .50f), style = Stroke(w * .85f))
                drawLine(color, p(.35f, .50f), p(.35f, .42f), w * .8f, StrokeCap.Round)
                drawLine(color, p(.35f, .50f), p(.41f, .53f), w * .8f, StrokeCap.Round)
                drawRoundRect(color.copy(alpha = .75f), topLeft = p(.56f, .37f), size = Size(s * .21f, s * .21f),
                    cornerRadius = CornerRadius(s * .03f), style = Stroke(w * .85f))
                drawLine(color.copy(alpha = .5f), p(.56f, .66f), p(.77f, .66f), w * .75f, StrokeCap.Round)
            }
            /* Party jukebox badge: musical note with a subtle queue/spark mark. */
            "party" -> {
                drawLine(color, p(.42f, .20f), p(.42f, .68f), w, StrokeCap.Round)
                drawLine(color, p(.42f, .20f), p(.74f, .14f), w, StrokeCap.Round)
                drawLine(color, p(.74f, .14f), p(.74f, .56f), w, StrokeCap.Round)
                drawCircle(color, radius = s * .10f, center = p(.32f, .70f), style = Stroke(w))
                drawCircle(color, radius = s * .10f, center = p(.64f, .58f), style = Stroke(w))
                drawLine(color.copy(alpha = .7f), p(.16f, .32f), p(.28f, .32f), w * .85f, StrokeCap.Round)
                drawLine(color.copy(alpha = .7f), p(.22f, .26f), p(.22f, .38f), w * .85f, StrokeCap.Round)
            }
            /* Cinema 16:9 frame with opposing horizontal resize marks: aspect/fill ratio, distinct from expand. */
            "aspect" -> {
                drawRoundRect(color, topLeft = p(.12f, .24f), size = Size(s * .76f, s * .52f),
                    cornerRadius = CornerRadius(s * .07f), style = Stroke(w))
                drawLine(color, p(.26f, .50f), p(.74f, .50f), w * .85f, StrokeCap.Round)
                drawPath(path { moveTo(s * .35f, s * .40f); lineTo(s * .24f, s * .50f); lineTo(s * .35f, s * .60f) },
                    color, style = Stroke(w * .85f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                drawPath(path { moveTo(s * .65f, s * .40f); lineTo(s * .76f, s * .50f); lineTo(s * .65f, s * .60f) },
                    color, style = Stroke(w * .85f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            "bulbOff" -> {
                drawPath(path {
                    moveTo(s * .34f, s * .62f)
                    cubicTo(s * .34f, s * .51f, s * .22f, s * .47f, s * .22f, s * .34f)
                    cubicTo(s * .22f, s * .19f, s * .35f, s * .10f, s * .50f, s * .10f)
                    cubicTo(s * .65f, s * .10f, s * .78f, s * .19f, s * .78f, s * .34f)
                    cubicTo(s * .78f, s * .47f, s * .66f, s * .51f, s * .66f, s * .62f)
                }, color, style = Stroke(w, cap = StrokeCap.Round))
                drawLine(color, p(.34f, .72f), p(.66f, .72f), w, StrokeCap.Round)
                drawLine(color, p(.40f, .84f), p(.60f, .84f), w, StrokeCap.Round)
                drawLine(color, p(.14f, .14f), p(.86f, .86f), w, StrokeCap.Round)
            }
            /* A sung note over two text lines: the word being sung, not just text. */
            "lyric" -> {
                drawCircle(color, radius = s * .10f, center = p(.30f, .28f), style = Stroke(w))
                drawLine(color, p(.38f, .26f), p(.38f, .46f), w, StrokeCap.Round)
                drawLine(color, p(.38f, .46f), p(.55f, .41f), w, StrokeCap.Round)
                drawLine(color, p(.58f, .63f), p(.84f, .63f), w, StrokeCap.Round)
                drawLine(color, p(.50f, .82f), p(.84f, .82f), w, StrokeCap.Round)
            }
            /* A 字：只说「字号」，不借用歌词或均衡器的图形。 */
            "fontSize" -> {
                drawLine(color, p(.28f, .80f), p(.50f, .18f), w, StrokeCap.Round)
                drawLine(color, p(.50f, .18f), p(.72f, .80f), w, StrokeCap.Round)
                drawLine(color, p(.38f, .56f), p(.62f, .56f), w, StrokeCap.Round)
            }
            /* 眼睛加一道斜线：隐藏，而不是「灯关了」。 */
            "eyeOff" -> {
                drawPath(path {
                    moveTo(s * .14f, s * .50f)
                    cubicTo(s * .28f, s * .26f, s * .72f, s * .26f, s * .86f, s * .50f)
                    cubicTo(s * .72f, s * .74f, s * .28f, s * .74f, s * .14f, s * .50f)
                    close()
                }, color, style = Stroke(w, join = StrokeJoin.Round))
                drawCircle(color, radius = s * .085f, center = p(.50f, .50f), style = Stroke(w))
                drawLine(color, p(.18f, .18f), p(.82f, .82f), w, StrokeCap.Round)
            }
            "palette" -> {
                drawCircle(color, radius = s * .40f, center = p(.5f, .5f), style = Stroke(w))
                for (dot in listOf(p(.32f, .52f), p(.41f, .33f), p(.60f, .31f))) drawCircle(color, s * .05f, dot)
                drawCircle(color, radius = s * .07f, center = p(.62f, .63f), style = Stroke(w * .8f))
            }
            "compass" -> {
                drawCircle(color, radius = s * .42f, center = p(.5f, .5f), style = Stroke(w))
                drawPath(path {
                    moveTo(s * .66f, s * .34f); lineTo(s * .57f, s * .57f); lineTo(s * .34f, s * .66f); lineTo(s * .43f, s * .43f); close()
                }, color, style = Stroke(w * .9f, join = StrokeJoin.Round))
            }
            "layers" -> {
                drawPath(path {
                    moveTo(s * .5f, s * .14f); lineTo(s * .86f, s * .34f); lineTo(s * .5f, s * .54f); lineTo(s * .14f, s * .34f); close()
                }, color, style = Stroke(w, join = StrokeJoin.Round))
                drawPath(path { moveTo(s * .14f, s * .52f); lineTo(s * .5f, s * .72f); lineTo(s * .86f, s * .52f) },
                    color, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
                drawPath(path { moveTo(s * .14f, s * .68f); lineTo(s * .5f, s * .88f); lineTo(s * .86f, s * .68f) },
                    color, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            "info" -> {
                drawCircle(color, radius = s * .42f, center = p(.5f, .5f), style = Stroke(w))
                drawLine(color, p(.5f, .46f), p(.5f, .68f), w, StrokeCap.Round)
                drawCircle(color, s * .045f, p(.5f, .32f))
            }
            "chev" -> drawPath(path {
                moveTo(s * .26f, s * .38f); lineTo(s * .5f, s * .62f); lineTo(s * .74f, s * .38f)
            }, color, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
            /* 进页面的箭头朝右：⌄ 读作「向下展开」，而这个胶囊按下去是进入播放页。 */
            "chevR" -> drawPath(path {
                moveTo(s * .38f, s * .26f); lineTo(s * .62f, s * .5f); lineTo(s * .38f, s * .74f)
            }, color, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
            "refresh" -> {
                val arrow = Stroke(s * .09f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                drawArc(color, 0f, 315f, false, p(.125f, .125f), Size(s * .75f, s * .75f), style = arrow)
                drawPath(path {
                    moveTo(s * .765f, s * .235f)
                    lineTo(s * .875f, s * .345f)
                    lineTo(s * .875f, s * .125f)
                    moveTo(s * .875f, s * .345f)
                    lineTo(s * .655f, s * .345f)
                }, color, style = arrow)
            }
            /* 链条：两节互扣的环节，斜 45°。之前是两段反向圆弧，缩到 18dp 就只剩
               一个循环箭头——那是「回收」，不是「链接」。 */
            "link" -> {
                rotate(-45f) {
                    drawRoundRect(color, topLeft = p(.14f, .41f), size = Size(s * .44f, s * .18f),
                        cornerRadius = CornerRadius(s * .09f), style = Stroke(w))
                    drawRoundRect(color, topLeft = p(.44f, .41f), size = Size(s * .44f, s * .18f),
                        cornerRadius = CornerRadius(s * .09f), style = Stroke(w))
                }
            }
            /* 导入：托盘 + 落进去的箭头。动作是「把歌单收进来」，不是「连一个地址」。 */
            "import" -> {
                drawLine(color, p(.5f, .12f), p(.5f, .56f), w, StrokeCap.Round)
                drawLine(color, p(.34f, .42f), p(.5f, .57f), w, StrokeCap.Round)
                drawLine(color, p(.66f, .42f), p(.5f, .57f), w, StrokeCap.Round)
                drawPath(path {
                    moveTo(s * .20f, s * .56f); lineTo(s * .20f, s * .84f)
                    lineTo(s * .80f, s * .84f); lineTo(s * .80f, s * .56f)
                }, color, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            "remote" -> {
                drawRoundRect(color, topLeft = p(.30f, .08f), size = Size(s * .40f, s * .84f),
                    cornerRadius = CornerRadius(s * .09f), style = Stroke(w))
                drawRoundRect(color, topLeft = p(.35f, .20f), size = Size(s * .30f, s * .50f),
                    cornerRadius = CornerRadius(s * .03f), style = Stroke(w * .8f))
                drawLine(color, p(.44f, .80f), p(.56f, .80f), w, StrokeCap.Round)
            }
            "more" -> {
                for (x in listOf(.24f, .50f, .76f)) {
                    drawCircle(color, radius = s * .075f, center = p(x, .50f))
                }
            }
            "diagnostics" -> {
                drawRoundRect(color, topLeft = p(.12f, .18f), size = Size(s * .76f, s * .64f),
                    cornerRadius = CornerRadius(s * .10f), style = Stroke(w))
                drawPath(path {
                    moveTo(s * .22f, s * .52f)
                    lineTo(s * .36f, s * .52f)
                    lineTo(s * .44f, s * .34f)
                    lineTo(s * .54f, s * .66f)
                    lineTo(s * .62f, s * .46f)
                    lineTo(s * .78f, s * .46f)
                }, color, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

/* An icon is only legible when it is the only thing in the row; that is the point of replacing
   搜索 and 手机输入 with a magnifier and a QR mark. The ring carries focus so the glyph itself
   never has to change colour. */
@Composable fun AuraIconButton(
    icon: String,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    size: Dp = 38.dp,
    hitSize: Dp = if (LocalDeviceProfile.current.touchFirst) maxOf(size, 48.dp) else size,
) {
    val c = LocalPrismColors.current
    val resolvedHitSize = maxOf(size, hitSize)
    if (resolvedHitSize <= size) {
        Box(
            modifier.size(size).auraFocus(CircleShape, 1f)
                .clip(CircleShape).background(if (primary) c.accent else c.panel)
                .tvClickable(onClick, role = androidx.compose.ui.semantics.Role.Button).semantics { contentDescription = description },
            contentAlignment = Alignment.Center,
        ) {
            Glyph(icon, Modifier.size(size * .6f), if (primary) c.onAccent else c.foreground.copy(alpha = .82f))
        }
    } else {
        val pad = (resolvedHitSize - size) / 2
        Box(
            modifier.size(resolvedHitSize).auraFocus(CircleShape, 1f)
                .clip(CircleShape).tvClickable(onClick, role = androidx.compose.ui.semantics.Role.Button).semantics { contentDescription = description }
                .padding(pad).clip(CircleShape).background(if (primary) c.accent else c.panel),
            contentAlignment = Alignment.Center,
        ) {
            Glyph(icon, Modifier.size(size * .6f), if (primary) c.onAccent else c.foreground.copy(alpha = .82f))
        }
    }
}


/**
 * Restrained top-bar PrismAura emblem: clean geometric gold triangle lines with zero ambient
 * radial glow or outer halo ring, letting page display headlines lead the visual hierarchy.
 */
@Composable
internal fun PrismBrandMark(modifier: Modifier = Modifier) {
    val c = LocalPrismColors.current
    Canvas(modifier) {
        val s = size.minDimension
        val stroke = (s * 0.068f).coerceAtLeast(1.3.dp.toPx())
        val prism = Path().apply {
            moveTo(s * 0.50f, s * 0.16f)
            lineTo(s * 0.17f, s * 0.80f)
            lineTo(s * 0.83f, s * 0.80f)
            close()
        }
        drawPath(
            path = prism,
            color = c.accent.copy(alpha = 0.86f),
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        drawLine(
            color = c.accent.copy(alpha = 0.42f),
            start = Offset(s * 0.50f, s * 0.16f),
            end = Offset(s * 0.62f, s * 0.80f),
            strokeWidth = (stroke * 0.68f).coerceAtLeast(1.dp.toPx()),
            cap = StrokeCap.Round,
        )
    }
}

@Composable
internal fun PhoneFillButton(description: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    if (tv.prism.ui.LocalDeviceProfile.current.isHandset) return
    AuraIconButton("qr", description, onClick, modifier, size = 42.dp)
}
