package tv.prism.ui.search

import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.ui.EASTER_EGG_ARTWORK_ICON
import tv.prism.ui.ShellvonAvatar
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.MusicArtwork
import tv.prism.ui.widgets.PrismCardShape
import tv.prism.ui.widgets.PrismInteractiveSurface
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.focusedMarquee
import tv.prism.ui.widgets.prismSheetCaptionHeight
import tv.prism.ui.widgets.rememberVisualFocusActive
import tv.prism.ui.widgets.rememberVisualHoverActive
import tv.prism.ui.widgets.tvClickable

/**
 * Room-04 lightweight source filter button placed beside the search input.
 * Uses soft [PrismColors.lift] fill when idle and a subtle accent tint when active/filtered,
 * with a clean single focus ring and zero double borders.
 */
@Composable
internal fun SearchSourceFilterButton(
    label: String,
    active: Boolean,
    chevronRotation: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val shape = RoundedCornerShape(12.dp)
    val fill = if (active) {
        c.accent.copy(alpha = if (c.isLight) .13f else .16f)
    } else {
        c.lift
    }
    PrismInteractiveSurface(
        onClick = onClick,
        modifier = modifier
            .height(44.dp)
            .widthIn(max = 184.dp),
        shape = shape,
        selected = active,
        focusScale = 1f,
        focusRing = c.accent,
        revealOnFocus = false,
        role = Role.Button,
        backgroundColor = fill,
        contentPadding = PaddingValues(horizontal = 14.dp),
    ) { focused ->
        val ink = when {
            active -> c.accent
            focused -> c.foreground
            else -> c.foreground.copy(alpha = .86f)
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Glyph("fader", Modifier.size(15.dp), ink)
            Text(
                text = label,
                color = ink,
                fontSize = 14.sp,
                fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Glyph(
                kind = "chev",
                modifier = Modifier
                    .size(12.dp)
                    .graphicsLayer { rotationZ = chevronRotation },
                color = if (active) c.accent else c.muted,
            )
        }
    }
}

/**
 * Room-04 search entity card for albums, playlists, and artists.
 * Removes heavy unfocused card frames, enlarges rounded artwork subjects (`12.dp` for covers,
 * `CircleShape` with explicit `circular = true` for artist portraits), and centers artist captions.
 */
@Composable
internal fun SearchEntityCard(
    title: String,
    artwork: String,
    subtitle: String,
    portrait: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongPress: (() -> Unit)? = null,
    artworkIcon: String? = null,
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
                    activeFocused -> c.accent.copy(alpha = if (c.isLight) .09f else .11f)
                    anchoredFocused -> c.accent.copy(alpha = .035f)
                    hovered -> c.lift
                    else -> Color.Transparent
                },
            )
            .tvClickable(onClick, onLongPress, role = Role.Button)
            .padding(6.dp),
        horizontalAlignment = if (portrait) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        Box(
            Modifier
                .fillMaxWidth(if (portrait) 0.90f else 1f)
                .aspectRatio(1f)
                .clip(artworkShape),
            contentAlignment = Alignment.Center,
        ) {
            when (artworkIcon) {
                null -> MusicArtwork(
                    title = title,
                    artwork = artwork,
                    modifier = Modifier.fillMaxSize(),
                    sampleSize = 280,
                    circular = portrait,
                )
                EASTER_EGG_ARTWORK_ICON -> ShellvonAvatar(Modifier.fillMaxSize())
                else -> Box(
                    Modifier
                        .fillMaxSize()
                        .background(c.lift),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph(artworkIcon, Modifier.size(30.dp), c.accent)
                }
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
