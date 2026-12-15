package tv.prism.ui.library

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.indication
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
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
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalListScrolling
import tv.prism.ui.widgets.LocalMarqueeSuspended
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.MusicArtwork
import tv.prism.ui.widgets.MusicCollageArtwork
import tv.prism.ui.widgets.PrismCheckmark
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.focusedMarquee
import tv.prism.ui.widgets.isValidArtworkUrl
import tv.prism.ui.widgets.rememberVisualFocusActive
import tv.prism.ui.widgets.rememberVisualHoverActive
import tv.prism.ui.widgets.tvClickable

/**
 * Room-06.3 collection grid card for Library Albums, Artists, Local/Saved Playlists, and Cloud Playlists.
 *
 * - Artist portraits (`portrait = true`): circular avatar (~98dp on TV 6-col grid) with focus ring
 *   strictly hugging the circular avatar edge (no outer rectangular box), artist name always legible.
 * - Local playlists with >= 4 distinct track artworks and no explicit cover render a 2x2 mosaic
 *   sleeve via [MusicCollageArtwork] to stay visually distinct from square album covers.
 * - Preserves single-window focus cursor dimming, batch-manage checkmarks, and Role semantics.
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
    cardWidth: Dp? = null,
) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val motion = LocalAuraMotion.current
    val marqueeSuspended = LocalMarqueeSuspended.current
    val listScrolling = LocalListScrolling.current
    val viewport = LocalPrismViewport.current
    val compact = viewport.isCompactWidth
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val pressInteraction = remember { MutableInteractionSource() }
    val rawHovered by interaction.collectIsHoveredAsState()
    val hovered = rememberVisualHoverActive(rawHovered)
    val activeFocused = rememberVisualFocusActive(focused)
    val anchoredFocused = focused && !windowFocused && !activeFocused
    val cardShape = RoundedCornerShape(14.dp)
    val artworkShape = if (portrait) CircleShape else RoundedCornerShape(10.dp)
    val coverRim = if (c.isLight) Color.Black.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.09f)
    val effectiveArtwork = remember(artwork, collageArtworks) {
        when {
            isValidArtworkUrl(artwork) -> artwork.trim()
            else -> collageArtworks.firstOrNull { isValidArtworkUrl(it) }?.trim().orEmpty()
        }
    }
    val useMosaic = !portrait && !isValidArtworkUrl(artwork) && collageArtworks.size >= 4
    val portraitZoom by animateFloatAsState(
        targetValue = if (portrait && activeFocused) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (tier == AuraVisualTier.Lite || !motion) 0 else 140,
            easing = FastOutSlowInEasing,
        ),
        label = "portrait focus lift",
    )

    val outerVisualModifier = if (portrait) {
        // Portrait cards keep focus strictly on the circular avatar rim (no rectangular outer box).
        Modifier
            .hoverable(interaction)
            .onFocusChanged { focused = it.isFocused }
            .semantics { if (selected != null) this.selected = selected }
            .tvClickable(
                onClick = onClick,
                onLongPress = onLongPress,
                role = if (selected != null) Role.Checkbox else Role.Button,
                interactionSource = pressInteraction,
                indication = null,
            )
            .padding(horizontal = if (compact) 2.dp else 3.dp, vertical = if (compact) 4.dp else 5.dp)
    } else {
        Modifier
            .auraFocus(cardShape, scale = 1.02f, ring = c.focus)
            .hoverable(interaction)
            .onFocusChanged { focused = it.isFocused }
            .clip(cardShape)
            .background(
                when {
                    selected == true -> c.accent.copy(alpha = if (c.isLight) .08f else .09f)
                    activeFocused -> c.lift
                    anchoredFocused -> c.lift.copy(alpha = 0.5f)
                    hovered -> c.lift
                    else -> Color.Transparent
                },
            )
            .then(
                if (selected == true) Modifier.border(1.dp, c.accent, cardShape)
                else Modifier
            )
            .semantics { if (selected != null) this.selected = selected }
            .tvClickable(onClick, onLongPress, role = if (selected != null) Role.Checkbox else Role.Button)
            .padding(if (compact) 4.dp else 5.dp)
    }

    Column(
        modifier
            .then(if (cardWidth != null) Modifier.width(cardWidth) else Modifier)
            .then(outerVisualModifier),
        horizontalAlignment = if (portrait) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
            contentAlignment = Alignment.Center,
        ) {
            val portraitRingModifier = if (portrait) {
                Modifier
                    .graphicsLayer {
                        val zoom = if (tier == AuraVisualTier.Lite || !motion || marqueeSuspended() || listScrolling()) {
                            0f
                        } else {
                            portraitZoom
                        }
                        val s = 1f + 0.025f * zoom
                        scaleX = s
                        scaleY = s
                    }
                    .drawWithContent {
                        drawContent()
                        val ringColor = c.focus
                        val radius = size.minDimension / 2f
                        when {
                            activeFocused -> {
                                val ringOffset = 2.5.dp.toPx()
                                if (tier == AuraVisualTier.Lite) {
                                    val stroke = 2.2.dp.toPx()
                                    drawCircle(
                                        color = ringColor,
                                        radius = radius + ringOffset,
                                        style = Stroke(stroke),
                                    )
                                } else {
                                    val glowStroke = 2.dp.toPx()
                                    drawCircle(
                                        color = ringColor.copy(alpha = 0.16f),
                                        radius = radius + ringOffset + 2.dp.toPx(),
                                        style = Stroke(glowStroke),
                                    )
                                    drawCircle(
                                        color = ringColor.copy(alpha = 0.065f),
                                        radius = radius + ringOffset + 4.dp.toPx(),
                                        style = Stroke(glowStroke),
                                    )
                                    val stroke = 2.4.dp.toPx()
                                    val strokeBrush = Brush.linearGradient(
                                        0f to lerp(ringColor, Color.White, .24f).copy(alpha = .98f),
                                        .55f to ringColor.copy(alpha = .92f),
                                        1f to ringColor.copy(alpha = .80f),
                                        start = Offset.Zero,
                                        end = Offset(size.width, size.height),
                                    )
                                    drawCircle(
                                        brush = strokeBrush,
                                        radius = radius + ringOffset,
                                        style = Stroke(stroke),
                                    )
                                }
                            }
                            anchoredFocused -> {
                                drawCircle(
                                    color = ringColor.copy(alpha = 0.24f),
                                    radius = radius + 1.5.dp.toPx(),
                                    style = Stroke(1.2.dp.toPx()),
                                )
                            }
                            selected == true -> {
                                drawCircle(
                                    color = c.accent,
                                    radius = radius + 1.5.dp.toPx(),
                                    style = Stroke(2.dp.toPx()),
                                )
                            }
                            hovered -> {
                                drawCircle(
                                    color = c.focus.copy(alpha = 0.34f),
                                    radius = radius + 1.5.dp.toPx(),
                                    style = Stroke(1.5.dp.toPx()),
                                )
                            }
                        }
                    }
            } else Modifier

            Box(
                Modifier
                    .fillMaxWidth(if (portrait) 0.92f else 1f)
                    .aspectRatio(1f)
                    .then(portraitRingModifier)
                    .clip(artworkShape)
                    .then(
                        if (portrait) Modifier.indication(pressInteraction, LocalIndication.current)
                        else Modifier,
                    ),
            ) {
                if (useMosaic) {
                    MusicCollageArtwork(
                        title = title,
                        artworkUrls = collageArtworks,
                        modifier = Modifier.fillMaxSize(),
                        sampleSize = 280,
                        tileSampleSize = 140,
                        circular = false,
                    )
                } else {
                    MusicArtwork(
                        title = title,
                        artwork = effectiveArtwork,
                        modifier = Modifier.fillMaxSize(),
                        sampleSize = 280,
                        circular = portrait,
                    )
                }
                Box(
                    Modifier
                        .fillMaxSize()
                        .border(0.75.dp, coverRim, artworkShape),
                )
            }
            if (selected != null) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(
                            if (selected) Color.Transparent
                            else c.background.copy(alpha = if (c.isLight) .72f else .56f),
                        ),
                ) {
                    PrismCheckmark(
                        checked = selected,
                        size = 22.dp,
                    )
                }
            }
        }
        Spacer(Modifier.height(if (portrait) 7.dp else if (compact) 7.dp else 9.dp))
        Column(
            Modifier.fillMaxWidth(),
            horizontalAlignment = if (portrait) Alignment.CenterHorizontally else Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                color = if (activeFocused) c.focus else c.foreground,
                fontSize = if (compact) 13.5.sp else 14.sp,
                fontWeight = if (portrait) {
                    if (activeFocused) FontWeight.SemiBold else FontWeight.Medium
                } else {
                    FontWeight.SemiBold
                },
                lineHeight = if (compact) 18.sp else 19.sp,
                textAlign = if (portrait) TextAlign.Center else TextAlign.Start,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.focusedMarquee(activeFocused),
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
