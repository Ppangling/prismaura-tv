package tv.prism.ui.playback

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.lyrics.LyricLine
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalPrismColors

internal fun mergeNormalizedLyricBounds(bounds: List<Rect>): Rect {
    if (bounds.isEmpty()) return Rect.Zero
    val left = bounds.minOf { minOf(it.left, it.right) }
    val right = bounds.maxOf { maxOf(it.left, it.right) }
    val top = bounds.minOf { minOf(it.top, it.bottom) }
    val bottom = bounds.maxOf { maxOf(it.top, it.bottom) }
    return Rect(left, top, maxOf(left, right), maxOf(top, bottom))
}

/**
 * Computes scroll delta for the active lyric item:
 * - Normal-height lines stay vertically centered in the lyric viewport.
 * - Tall lines (taller than viewport minus vertical margins) enter from their top edge instead of
 *   clipping both head and tail off-screen; when [activeWordYCenterPx] is provided (word-synced
 *   lyrics), follows the active word's line clamped within the item's top and bottom bounds.
 */
internal fun computeLyricScrollDelta(
    itemOffset: Int,
    itemSize: Int,
    viewportStart: Int,
    viewportEnd: Int,
    topMarginPx: Float,
    activeWordYCenterPx: Float? = null,
): Float {
    val viewportH = (viewportEnd - viewportStart).coerceAtLeast(1)
    val safeMargin = topMarginPx.coerceIn(0f, viewportH * 0.25f)
    if (itemSize <= viewportH - safeMargin * 2f) {
        val center = (viewportStart + viewportEnd) / 2f
        return itemOffset + itemSize / 2f - center
    }
    if (activeWordYCenterPx == null) {
        return itemOffset - (viewportStart + safeMargin)
    }
    val minTargetOffset = viewportEnd - safeMargin - itemSize
    val maxTargetOffset = viewportStart + safeMargin
    val anchorY = viewportStart + viewportH * 0.42f
    val desiredOffset = (anchorY - activeWordYCenterPx).coerceIn(minTargetOffset, maxTargetOffset)
    return itemOffset - desiredOffset
}

internal fun clampLyricRegionFill(
    progress: Float,
    wordWidth: Float,
    before: Float,
    boxWidth: Float,
): Float {
    val safeMax = boxWidth.coerceAtLeast(0f)
    if (safeMax <= 0f) return 0f
    return (progress * wordWidth - before).coerceIn(0f, safeMax)
}

private data class LyricRegion(
    val word: Int,
    val lineIndex: Int,
    val rect: Rect,
    val before: Float,
    val width: Float,
    val rtl: Boolean,
)

/** Keep shaping and accessibility in Text; only the paint mask changes with playback. */
@Composable
internal fun LyricText(
    line: LyricLine, position: () -> Long, modifier: Modifier = Modifier,
    fontSize: TextUnit = 26.sp, lineHeight: TextUnit = 35.sp, textAlign: TextAlign = TextAlign.Start,
    onActiveWordCenterY: ((Float?) -> Unit)? = null,
) {
    val colors = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val motion = LocalAuraMotion.current
    // Keep soft glow shadow on Standard/Rich when animations are enabled; disable on Lite or when user disables animations.
    val useHalo = tier != AuraVisualTier.Lite && motion
    val playback = rememberUpdatedState(position)
    val currentWordCenterCallback = rememberUpdatedState(onActiveWordCenterY)
    val words = line.words.orEmpty()
    val text = remember(line) { line.displayText() }
    var layout by remember(text, fontSize, lineHeight) { mutableStateOf<TextLayoutResult?>(null) }
    val fontPx = with(LocalDensity.current) { fontSize.toPx() }
    val regions = remember(words, layout) {
        val measured = layout
        if (measured == null) emptyList() else buildList {
            var offset = 0
            words.forEachIndexed { index, word ->
                val boxes = (offset until offset + word.text.length).groupBy {
                    measured.getLineForOffset(it) to measured.getBidiRunDirection(it)
                }.mapNotNull { (direction, offsets) ->
                    val rect = mergeNormalizedLyricBounds(offsets.map { measured.getBoundingBox(it) })
                    if (rect.width > 0f && rect.height > 0f) Triple(direction.first, rect, direction.second) else null
                }
                val width = boxes.sumOf { it.second.width.toDouble() }.toFloat()
                if (width > 0f) {
                    var before = 0f
                    boxes.forEach { (lineIdx, rect, direction) ->
                        add(LyricRegion(index, lineIdx, rect, before, width, direction == ResolvedTextDirection.Rtl))
                        before += rect.width
                    }
                }
                offset += word.text.length
            }
        }
    }
    // Monotonic single-direction lines complete contiguously from line start, so per-line clipRect
    // replaces expensive anti-aliased clipPath while mixed-Bidi / out-of-order words keep clipPath.
    val canUseLineClipRect = remember(words, regions) {
        if (regions.isEmpty()) {
            true
        } else {
            val firstRtl = regions[0].rtl
            val uniformDirection = regions.all { it.rtl == firstRtl }
            if (!uniformDirection) {
                false
            } else {
                var monotonic = true
                var prevEnd = Long.MIN_VALUE
                for (i in words.indices) {
                    val w = words[i]
                    if (i > 0 && w.startMs < words[i - 1].startMs) {
                        monotonic = false
                        break
                    }
                    val end = w.endMs ?: words.getOrNull(i + 1)?.startMs ?: (w.startMs + 400L)
                    if (end < prevEnd) {
                        monotonic = false
                        break
                    }
                    prevEnd = end
                }
                monotonic
            }
        }
    }
    val maxLineCount = remember(regions) {
        (regions.maxOfOrNull { it.lineIndex } ?: -1) + 1
    }
    if (onActiveWordCenterY != null && words.isNotEmpty() && regions.isNotEmpty()) {
        val activeWordY by remember(words, regions) {
            derivedStateOf {
                val now = playback.value()
                val activeIdx = words.indexOfLast { it.startMs <= now }.coerceAtLeast(0)
                val rect = regions.firstOrNull { it.word == activeIdx }?.rect
                rect?.let { (it.top + it.bottom) / 2f }
            }
        }
        LaunchedEffect(activeWordY) {
            currentWordCenterCallback.value?.invoke(activeWordY)
        }
    }
    val paint = remember(regions, words, colors, fontPx, useHalo, canUseLineClipRect, maxLineCount) {
        Modifier.drawWithCache {
            val halo = if (useHalo) Shadow(colors.foreground.copy(alpha = .14f), Offset.Zero, fontPx * .15f) else null
            val completed = Path()
            val fadeColors = listOf(colors.foreground, colors.foreground.copy(alpha = 0f))
            val feather = fontPx * .24f
            val slots = maxLineCount.coerceAtLeast(1)
            val lineMinX = FloatArray(slots)
            val lineMaxX = FloatArray(slots)
            val lineMinY = FloatArray(slots)
            val lineMaxY = FloatArray(slots)
            val lineHas = BooleanArray(slots)
            onDrawWithContent {
                drawContent()
                val measured = layout ?: return@onDrawWithContent
                val now = playback.value()
                if (canUseLineClipRect) {
                    lineHas.fill(false)
                    var highestLine = -1
                    for (i in regions.indices) {
                        val region = regions[i]
                        val rectW = region.rect.width.coerceAtLeast(0f)
                        if (rectW <= 0f) continue
                        val word = words[region.word]
                        val progress = lyricWordProgress(word, words.getOrNull(region.word + 1)?.startMs, now, words.getOrNull(region.word - 1)?.endMs)
                        val filled = clampLyricRegionFill(progress, region.width, region.before, rectW)
                        if (filled >= rectW) {
                            val li = region.lineIndex
                            if (li in 0 until slots) {
                                if (li > highestLine) highestLine = li
                                if (!lineHas[li]) {
                                    lineHas[li] = true
                                    lineMinX[li] = region.rect.left
                                    lineMaxX[li] = region.rect.right
                                    lineMinY[li] = region.rect.top
                                    lineMaxY[li] = region.rect.bottom
                                } else {
                                    if (region.rect.left < lineMinX[li]) lineMinX[li] = region.rect.left
                                    if (region.rect.right > lineMaxX[li]) lineMaxX[li] = region.rect.right
                                    if (region.rect.top < lineMinY[li]) lineMinY[li] = region.rect.top
                                    if (region.rect.bottom > lineMaxY[li]) lineMaxY[li] = region.rect.bottom
                                }
                            }
                        }
                    }
                    for (li in 0..highestLine) {
                        if (lineHas[li]) {
                            clipRect(lineMinX[li], lineMinY[li], lineMaxX[li], lineMaxY[li]) {
                                drawText(measured, color = colors.foreground, shadow = halo)
                            }
                        }
                    }
                } else {
                    completed.rewind()
                    var hasCompleted = false
                    for (i in regions.indices) {
                        val region = regions[i]
                        val rectW = region.rect.width.coerceAtLeast(0f)
                        if (rectW <= 0f) continue
                        val word = words[region.word]
                        val progress = lyricWordProgress(word, words.getOrNull(region.word + 1)?.startMs, now, words.getOrNull(region.word - 1)?.endMs)
                        val filled = clampLyricRegionFill(progress, region.width, region.before, rectW)
                        if (filled >= rectW) {
                            completed.addRect(region.rect)
                            hasCompleted = true
                        }
                    }
                    if (hasCompleted) {
                        clipPath(completed) { drawText(measured, color = colors.foreground, shadow = halo) }
                    }
                }
                for (i in regions.indices) {
                    val region = regions[i]
                    val rectW = region.rect.width.coerceAtLeast(0f)
                    if (rectW <= 0f) continue
                    val word = words[region.word]
                    val end = word.endMs ?: words.getOrNull(region.word + 1)?.startMs
                    if (end != null && now >= end) continue
                    val progress = lyricWordProgress(word, end, now, words.getOrNull(region.word - 1)?.endMs)
                    val filled = clampLyricRegionFill(progress, region.width, region.before, rectW)
                    if (filled <= 0f || filled >= rectW) continue
                    val edge = if (region.rtl) region.rect.right - filled else region.rect.left + filled
                    val direction = if (region.rtl) -1f else 1f
                    val brush = Brush.linearGradient(
                        fadeColors,
                        Offset(edge - feather * direction, 0f),
                        Offset(edge + feather * direction, 0f),
                    )
                    clipRect(region.rect.left, region.rect.top, region.rect.right, region.rect.bottom) {
                        drawText(measured, brush = brush, alpha = 1f, shadow = halo)
                    }
                }
            }
        }
    }
    val resting = when {
        colors.isLight -> .52f
        colors.background == Color(0xFF070707) || colors.background == Color(0xFF0A0A0A) -> .38f
        else -> .48f
    }
    Text(text, color = colors.foreground.copy(alpha = if (words.isEmpty()) 1f else resting),
        fontSize = fontSize, lineHeight = lineHeight, fontWeight = FontWeight.Bold,
        letterSpacing = (-0.5).sp,
        textAlign = textAlign,
        onTextLayout = { layout = it }, modifier = modifier.then(paint))
}
