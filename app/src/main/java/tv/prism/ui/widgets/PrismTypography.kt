package tv.prism.ui.widgets

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import java.text.BreakIterator
import java.util.Locale

private const val OPENING_PUNCT = "（([{「『《〈【“‘"
private const val CLOSING_PUNCT = "）)]}」』》〉】”’，。、；：！？·—…"

/**
 * Returns `true` after [activeFocused] stays continuously true for [delayMs] ms
 * (and returns `false` immediately the instant focus leaves).
 * Used for TV discoverability hints such as "长按更多" so rapid D-pad navigation stays quiet.
 */
@Composable
internal fun rememberDelayedFocusHint(
    activeFocused: Boolean,
    enabled: Boolean = true,
    delayMs: Long = 450L,
): Float {
    var visible by remember { mutableStateOf(false) }
    val motion = LocalAuraMotion.current
    val tier = LocalAuraVisualTier.current
    LaunchedEffect(activeFocused, enabled) {
        if (!activeFocused || !enabled) {
            visible = false
        } else {
            delay(delayMs)
            visible = true
        }
    }
    val duration = if (!visible || !motion || tier == AuraVisualTier.Lite) 0 else 180
    val alpha by animateFloatAsState(
        targetValue = if (visible && activeFocused && enabled) 1f else 0f,
        animationSpec = tween(durationMillis = duration),
        label = "delayedFocusHint",
    )
    return alpha
}

/**
 * Computes approximate visual weight (CJK wide char = 2, ASCII/narrow = 1) for a headline string.
 */
internal fun headlineVisualUnits(text: String): Int {
    var units = 0
    var offset = 0
    while (offset < text.length) {
        val codePoint = text.codePointAt(offset)
        units += if (codePoint > 0x2E7F) 2 else 1
        offset += Character.charCount(codePoint)
    }
    return units
}

/**
 * Balances a single-paragraph display headline into 2 visually harmonious lines when it is expected
 * to wrap beyond [estimatedUnitsPerLine], following Chinese punctuation line-break rules (禁则):
 * - Never leaves a single opening bracket/quote dangling at the end of line 1.
 * - Never starts line 2 with closing punctuation or middle-dot separators.
 * - Avoids 1–2 orphan CJK characters on line 2.
 * - Prefers natural boundaries (after closing brackets, spaces, separators, or semantic midpoint).
 *
 * Returns the original string untouched when it fits on a single line, already contains a newline,
 * or exceeds two full lines (so normal TextOverflow.Ellipsis takes over cleanly).
 */
internal fun balanceCjkHeadline(
    raw: String,
    estimatedUnitsPerLine: Int,
): String {
    val text = raw.trim()
    if (text.isEmpty() || text.contains('\n') || estimatedUnitsPerLine < 10) return text
    val totalUnits = headlineVisualUnits(text)
    // Fits comfortably on 1 line, or is long enough to overflow 2 full lines (let Ellipsis clip naturally).
    if (totalUnits <= estimatedUnitsPerLine || totalUnits > estimatedUnitsPerLine * 2 - 2) {
        return text
    }

    // Let the text engine handle emoji sequences and combining marks as a whole,
    // including on older Android versions with less complete grapheme segmentation.
    if (text.any { it.isSurrogate() || it == '\u200D' || it.category == CharCategory.NON_SPACING_MARK }) return text
    val words = BreakIterator.getWordInstance(Locale.CHINA).apply { setText(text) }
    var leftUnits = 0
    var bestSplit = -1
    var bestScore = Int.MAX_VALUE
    val minLineUnits = maxOf(6, (totalUnits * 0.34).toInt())

    for (split in 1 until text.length) {
        leftUnits += if (text[split - 1].code > 0x2E7F) 2 else 1
        if (!words.isBoundary(split)) continue
        val rightUnits = totalUnits - leftUnits
        // Both lines must fit within the line budget and avoid tiny orphan tails (<= 2 CJK chars).
        if (leftUnits > estimatedUnitsPerLine || rightUnits > estimatedUnitsPerLine) continue
        if (leftUnits < minLineUnits || rightUnits < 6) continue

        val prev = text[split - 1]
        val next = text[split]

        // Chinese line-break prohibition rules (禁则):
        // 1. Do not break immediately after an opening bracket/quote.
        if (prev in OPENING_PUNCT) continue
        // 2. Do not start line 2 with closing punctuation or punctuation separators.
        if (next in CLOSING_PUNCT) continue

        var penalty = kotlin.math.abs(leftUnits - rightUnits) * 3
        // Gently prefer line 1 slightly fuller than line 2 (top-heavy editorial balance) unless natural boundary.
        if (leftUnits < rightUnits) penalty += 2

        // Reward natural phrase boundaries (spaces, closing bracket -> content, content -> opening bracket).
        when {
            prev.isWhitespace() || next.isWhitespace() -> penalty -= 14
            prev in CLOSING_PUNCT -> penalty -= 12
            next in OPENING_PUNCT -> penalty -= 10
            prev == '的' || prev == '与' || prev == '和' || prev == '·' -> penalty -= 4
        }

        if (penalty < bestScore) {
            bestScore = penalty
            bestSplit = split
        }
    }

    if (bestSplit <= 0) return text
    val line1 = text.substring(0, bestSplit).trimEnd()
    val line2 = text.substring(bestSplit).trimStart()
    if (line1.isEmpty() || line2.isEmpty()) return text
    return "$line1\n$line2"
}

/**
 * Display headline composable combining Compose's [LineBreak.Heading] with CJK balanced line breaking
 * for Home Hero, Discover Lead, Album, Playlist, and Artist display titles.
 */
@Composable
internal fun BalancedHeadlineText(
    text: String,
    color: Color,
    fontSize: TextUnit,
    lineHeight: TextUnit,
    modifier: Modifier = Modifier,
    fontFamily: FontFamily = PrismDisplayFont,
    fontWeight: FontWeight = FontWeight.Bold,
    maxLines: Int = 2,
    textAlign: TextAlign = TextAlign.Start,
    estimatedUnitsPerLine: Int = 20,
) {
    val display = remember(text, maxLines, estimatedUnitsPerLine) {
        if (maxLines == 2) balanceCjkHeadline(text, estimatedUnitsPerLine) else text
    }
    Text(
        text = display,
        color = color,
        fontFamily = fontFamily,
        fontSize = fontSize,
        lineHeight = lineHeight,
        fontWeight = fontWeight,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        textAlign = textAlign,
        style = TextStyle(
            lineBreak = LineBreak.Heading,
        ),
        modifier = modifier,
    )
}
