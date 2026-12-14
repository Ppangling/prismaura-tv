package tv.prism.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.MusicArtwork
import tv.prism.ui.widgets.MusicCollageArtwork
import tv.prism.ui.widgets.PrismCardShape
import tv.prism.ui.widgets.PrismCheckmark
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.focusedMarquee
import tv.prism.ui.widgets.isValidArtworkUrl
import tv.prism.ui.widgets.prismSheetCaptionHeight
import tv.prism.ui.widgets.rememberVisualFocusActive
import tv.prism.ui.widgets.rememberVisualHoverActive
import tv.prism.ui.widgets.tvClickable

/**
 * Room-04 collection grid card for Library Artists, Albums, Local/Saved Playlists, and Cloud Playlists.
 *
 * - Eliminates unfocused card borders/boxes; hierarchy comes from typography, spacing, and crisp covers.
 * - For artists (`portrait = true`), renders an 88%-width circular avatar and explicitly calls
 *   [MusicArtwork] with `circular = true` so coverless artist avatars show centered monograms with
 *   concentric grooves and zero corner clipping (fixing Room-04 `p2.png`).
 * - Preserves single-window focus cursor dimming, batch-manage selection checkmarks, and Role semantics.
 */
@Composable
internal fun LibraryCollectionCard(
    title: String,
    artwork: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean? = null,
    portrait: Boolean = false,
    onLongPress: (() -> Unit)? = null,
    collageArtworks: List<String> = emptyList(),
    cardWidth: Dp? = 132.dp,
) {
    val c = LocalPrismColors.current
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val rawHovered by interaction.collectIsHoveredAsState()
    val hovered = rememberVisualHoverActive(rawHovered)
    val activeFocused = rememberVisualFocusActive(focused)
    val anchoredFocused = focused && !windowFocused && !activeFocused
    val artworkShape = if (portrait) CircleShape else RoundedCornerShape(12.dp)
    val captionHeight = prismSheetCaptionHeight()

    Column(
        modifier
            .then(if (cardWidth != null) Modifier.width(cardWidth) else Modifier)
            .auraFocus(PrismCardShape)
            .hoverable(interaction)
            .onFocusChanged { focused = it.isFocused }
            .clip(PrismCardShape)
            .background(
                when {
                    activeFocused || selected == true -> c.accent.copy(alpha = if (c.isLight) .09f else .11f)
                    anchoredFocused -> c.accent.copy(alpha = .035f)
                    hovered -> c.lift
                    else -> Color.Transparent
                },
            )
            .then(
                if (selected == true) Modifier.border(1.dp, c.accent, PrismCardShape)
                else Modifier
            )
            .semantics { if (selected != null) this.selected = selected }
            .tvClickable(onClick, onLongPress, role = if (selected != null) Role.Checkbox else Role.Button)
            .padding(6.dp),
        horizontalAlignment = if (portrait) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .fillMaxWidth(if (portrait) 0.88f else 1f)
                    .aspectRatio(1f)
                    .clip(artworkShape),
            ) {
                if (portrait) {
                    MusicArtwork(
                        title = title,
                        artwork = artwork,
                        modifier = Modifier.fillMaxSize(),
                        sampleSize = 280,
                        circular = true,
                    )
                } else {
                    val effectiveArtworks = when {
                        isValidArtworkUrl(artwork) -> listOf(artwork.trim())
                        else -> collageArtworks
                    }
                    MusicCollageArtwork(
                        title = title,
                        artworkUrls = effectiveArtworks,
                        modifier = Modifier.fillMaxSize(),
                        sampleSize = 280,
                        circular = false,
                    )
                }
            }
            if (selected != null) {
                PrismCheckmark(
                    checked = selected,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp),
                    size = 22.dp,
                )
            }
        }
        Spacer(Modifier.height(9.dp))
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(min = if (portrait) 0.dp else captionHeight),
            horizontalAlignment = if (portrait) Alignment.CenterHorizontally else Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = title,
                color = if (activeFocused) c.accent else c.foreground,
                fontSize = if (portrait) 14.5.sp else 14.sp,
                fontWeight = FontWeight.Medium,
                lineHeight = if (portrait) 19.sp else 18.sp,
                textAlign = if (portrait) TextAlign.Center else TextAlign.Start,
                maxLines = if (portrait) 1 else 2,
                overflow = TextOverflow.Ellipsis,
                modifier = if (portrait) Modifier.focusedMarquee(activeFocused) else Modifier,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    color = c.muted,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    textAlign = if (portrait) TextAlign.Center else TextAlign.Start,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
