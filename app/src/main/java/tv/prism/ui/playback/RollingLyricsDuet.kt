package tv.prism.ui.playback

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.lyrics.LyricDuetRole
import tv.prism.lyrics.LyricLine
import tv.prism.lyrics.compactFallbackSpeakerLabel
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.widgets.LocalPrismColors

internal fun duetTextAlign(role: LyricDuetRole?, defaultAlign: TextAlign): TextAlign = when (role) {
    LyricDuetRole.PRIMARY -> TextAlign.Start
    LyricDuetRole.SECONDARY -> TextAlign.End
    LyricDuetRole.CHORUS -> TextAlign.Center
    null -> defaultAlign
}

internal fun duetHorizontalAlignment(role: LyricDuetRole?, centered: Boolean): Alignment.Horizontal = when (role) {
    LyricDuetRole.PRIMARY -> Alignment.Start
    LyricDuetRole.SECONDARY -> Alignment.End
    LyricDuetRole.CHORUS -> Alignment.CenterHorizontally
    null -> if (centered) Alignment.CenterHorizontally else Alignment.Start
}

internal fun duetScalePivotX(role: LyricDuetRole?, centered: Boolean): Float = when (role) {
    LyricDuetRole.PRIMARY -> 0f
    LyricDuetRole.SECONDARY -> 1f
    LyricDuetRole.CHORUS -> .5f
    null -> if (centered) .5f else 0f
}

@Composable
internal fun LyricSpeakerCueLabel(
    label: String,
    isChorus: Boolean,
    active: Boolean,
) {
    val c = LocalPrismColors.current
    if (isChorus) {
        Box(
            Modifier
                .padding(bottom = 4.dp)
                .clip(RoundedCornerShape(50))
                .background(c.accent.copy(alpha = if (active) .15f else .10f))
                .border(.75.dp, c.accent.copy(alpha = if (active) .34f else .22f), RoundedCornerShape(50))
                .padding(horizontal = 8.dp, vertical = 1.5.dp),
        ) {
            Text(
                text = label,
                color = c.accent.copy(alpha = if (active) .94f else .72f),
                fontSize = 11.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.sp,
                maxLines = 1,
            )
        }
    } else {
        Text(
            text = label,
            color = if (active) c.accent.copy(alpha = .86f) else c.foreground.copy(alpha = .56f),
            fontSize = 11.5.sp,
            lineHeight = 15.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.8.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(bottom = 3.dp),
        )
    }
}

/**
 * Room-04 centered lyric preview shown under the large portrait cover.
 * Respects duet left/right/center spatial alignment and speaker cues on non-ultra-narrow viewports,
 * collapsing to the active line alone when [compactSingleLine] is true.
 */
@Composable
internal fun PortraitLyricPreview(
    lyrics: List<LyricLine>,
    active: Int,
    modifier: Modifier = Modifier,
    compactSingleLine: Boolean = false,
) {
    val c = LocalPrismColors.current
    if (lyrics.isEmpty()) return
    val mainIndexed = remember(lyrics) {
        lyrics.mapIndexedNotNull { idx, line ->
            if (!line.isBackground && line.text.isNotBlank()) idx to line else null
        }
    }
    if (mainIndexed.isEmpty()) return
    val currentMainIndex = remember(mainIndexed, active) {
        if (active < 0) {
            0
        } else {
            val atOrBefore = mainIndexed.indexOfLast { (origIdx, _) -> origIdx <= active }
            if (atOrBefore >= 0) atOrBefore else 0
        }
    }
    val allowDuetSpatial = !LocalPrismViewport.current.isUltraNarrowWidth
    val (currOrigIndex, currLine) = mainIndexed[currentMainIndex]
    val currText = currLine.text
    val currAlign = duetTextAlign(if (allowDuetSpatial) currLine.duetRole else null, TextAlign.Center)
    val currSpeaker = if (allowDuetSpatial) {
        currLine.speakerLabel
    } else {
        compactFallbackSpeakerLabel(lyrics, currOrigIndex)
    }
    val currDisplay = currSpeaker?.let { "$it · $currText" } ?: currText
    if (compactSingleLine) {
        Text(
            text = currDisplay,
            color = c.foreground,
            fontSize = 18.sp,
            lineHeight = 24.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.35).sp,
            textAlign = currAlign,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier.fillMaxWidth().padding(vertical = 2.dp),
        )
        return
    }
    val prevLine = mainIndexed.getOrNull(currentMainIndex - 1)?.second
    val nextLine = mainIndexed.getOrNull(currentMainIndex + 1)?.second
    val prevText = prevLine?.text.orEmpty()
    val nextText = nextLine?.text.orEmpty()
    val prevAlign = duetTextAlign(if (allowDuetSpatial) prevLine?.duetRole else null, TextAlign.Center)
    val nextAlign = duetTextAlign(if (allowDuetSpatial) nextLine?.duetRole else null, TextAlign.Center)
    val quietAlpha = if (c.isLight) 0.50f else 0.46f
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
    ) {
        Text(
            text = prevText.ifBlank { " " },
            color = c.foreground.copy(alpha = if (prevText.isNotBlank()) quietAlpha else 0f),
            fontSize = 14.sp,
            lineHeight = 19.sp,
            fontWeight = FontWeight.Medium,
            textAlign = prevAlign,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = currDisplay,
            color = c.foreground,
            fontSize = 20.sp,
            lineHeight = 26.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.4).sp,
            textAlign = currAlign,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = nextText.ifBlank { " " },
            color = c.foreground.copy(alpha = if (nextText.isNotBlank()) quietAlpha else 0f),
            fontSize = 14.sp,
            lineHeight = 19.sp,
            fontWeight = FontWeight.Medium,
            textAlign = nextAlign,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
