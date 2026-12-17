package tv.prism.ui.discovery

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import org.json.JSONObject
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.MusicArtwork
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.coverRequest
import tv.prism.ui.widgets.focusedMarquee
import tv.prism.ui.widgets.isMonoPalette
import tv.prism.ui.widgets.isValidArtworkUrl
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.rememberCoverArtworkSource
import tv.prism.ui.widgets.rememberSkeletonPulse
import tv.prism.ui.widgets.rememberVisualFocusActive
import tv.prism.ui.widgets.rememberVisualHoverActive
import tv.prism.ui.widgets.tvClickable

/**
 * Room 06.5 Artist Detail identity hero:
 * - When a valid artist portrait exists and loads:
 *   - Wide landscape (TV / tablet via [tv.prism.ui.PrismViewport.isArtistWideSplitCapable]):
 *     full-height editorial portrait in the left column fading seamlessly into `c.background`,
 *     with artist display name and actions anchored at bottom-start.
 *   - Stacked / portrait phone: top editorial portrait banner fading downward into `c.background`,
 *     with artist name and actions anchored at bottom-start.
 * - Missing or failed portrait: reuse the circular monogram from artist cards.
 */
@Composable
internal fun ArtistEditorialIdentityBlock(
    artistName: String,
    artwork: String,
    stacked: Boolean,
    short: Boolean,
    isTwoColumn: Boolean,
    nameWithBioRow: @Composable () -> Unit,
    actions: @Composable (Boolean) -> Unit,
    onPortraitAvailabilityChanged: (Boolean) -> Unit = {},
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val tier = LocalAuraVisualTier.current
    val lite = tier == AuraVisualTier.Lite
    val isMono = c.isMonoPalette()

    val trimmed = artwork.trim()
    val hasValidUrl = isValidArtworkUrl(trimmed)
    val source = rememberCoverArtworkSource(trimmed, sampleSize = if (lite) 512 else 720)
    var loaded by remember(trimmed) { mutableStateOf(false) }
    var loadFailed by remember(trimmed) { mutableStateOf(false) }
    val showEditorialPhoto = hasValidUrl && !loadFailed

    androidx.compose.runtime.LaunchedEffect(showEditorialPhoto) {
        onPortraitAvailabilityChanged(showEditorialPhoto)
    }

    val monoFilter = remember(isMono) {
        if (isMono) ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) else null
    }

    if (!showEditorialPhoto) {
        val avatar: @Composable (Modifier) -> Unit = { modifier ->
            MusicArtwork(
                title = artistName,
                artwork = "",
                circular = true,
                contentDescription = null,
                modifier = modifier.clip(CircleShape),
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = if (stacked) 6.dp else 8.dp, bottom = if (stacked) 12.dp else 4.dp)
                .focusGroup(),
            verticalArrangement = Arrangement.spacedBy(if (short) 8.dp else 12.dp),
            horizontalAlignment = Alignment.Start,
        ) {
            if (stacked || short) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    avatar(Modifier.size(if (short) 44.dp else 64.dp))
                    Box(Modifier.weight(1f)) { nameWithBioRow() }
                }
            } else {
                // Let the name and controls take their height first, including on large fonts.
                avatar(Modifier.weight(1f, fill = false).sizeIn(maxWidth = 180.dp).aspectRatio(1f))
                nameWithBioRow()
            }
            actions(isTwoColumn)
        }
        return
    }

    val skeletonAlpha = rememberSkeletonPulse(active = !loaded)
    val useFullHeightSplit = isTwoColumn && viewport.isArtistWideSplitCapable

    if (useFullHeightSplit) {
        val frameShape = RoundedCornerShape(10.dp)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(frameShape)
                .background(c.background)
                .focusGroup(),
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.84f)
                    .align(Alignment.TopCenter)
                    .drawWithCache {
                        onDrawBehind {
                            if (!loaded) drawRect(c.foreground.copy(alpha = skeletonAlpha.value * 0.16f))
                        }
                    },
            ) {
                AsyncImage(
                    model = coverRequest(
                        url = source.url,
                        sampleSize = if (lite) 512 else 720,
                        placeholderCacheKey = source.placeholderCacheKey,
                        cacheKeyBase = source.cacheIdentityUrl,
                    ),
                    contentDescription = "${artistName}歌手写真",
                    contentScale = ContentScale.Crop,
                    alignment = BiasAlignment(0f, -0.25f),
                    colorFilter = monoFilter,
                    modifier = Modifier.fillMaxSize(),
                    onSuccess = { loaded = true },
                    onError = { if (!source.fallbackOnError()) loadFailed = true },
                )
            }
            // Seamless multi-edge dissolve into c.background (pure gradients, zero Offscreen/DstIn).
            Spacer(
                Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val bg = c.background
                        val bottomFade = Brush.verticalGradient(
                            0.00f to bg.copy(alpha = if (c.isLight) 0.18f else 0.14f),
                            0.36f to Color.Transparent,
                            0.58f to bg.copy(alpha = if (c.isLight) 0.62f else 0.52f),
                            0.78f to bg.copy(alpha = if (c.isLight) 0.94f else 0.90f),
                            0.92f to bg,
                            1.00f to bg,
                        )
                        val rightFade = Brush.horizontalGradient(
                            0.56f to Color.Transparent,
                            0.84f to bg.copy(alpha = if (c.isLight) 0.72f else 0.64f),
                            1.00f to bg,
                        )
                        onDrawBehind {
                            drawRect(bottomFade)
                            drawRect(rightFade)
                        }
                    },
            )
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(end = 10.dp, bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.Start,
            ) {
                nameWithBioRow()
                actions(true)
            }
        }
    } else if (stacked) {
        val bannerHeight = (viewport.windowHeight * 0.28f).coerceIn(160.dp, 232.dp)
        val bannerShape = RoundedCornerShape(12.dp)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(bannerHeight)
                .padding(top = 4.dp, bottom = 10.dp)
                .clip(bannerShape)
                .background(c.background)
                .focusGroup(),
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        onDrawBehind {
                            if (!loaded) drawRect(c.foreground.copy(alpha = skeletonAlpha.value * 0.16f))
                        }
                    },
            ) {
                AsyncImage(
                    model = coverRequest(
                        url = source.url,
                        sampleSize = if (lite) 480 else 640,
                        placeholderCacheKey = source.placeholderCacheKey,
                        cacheKeyBase = source.cacheIdentityUrl,
                    ),
                    contentDescription = "${artistName}歌手写真",
                    contentScale = ContentScale.Crop,
                    alignment = BiasAlignment(0f, -0.32f),
                    colorFilter = monoFilter,
                    modifier = Modifier.fillMaxSize(),
                    onSuccess = { loaded = true },
                    onError = { if (!source.fallbackOnError()) loadFailed = true },
                )
            }
            Spacer(
                Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val bg = c.background
                        val fade = Brush.verticalGradient(
                            0.00f to bg.copy(alpha = if (c.isLight) 0.14f else 0.12f),
                            0.28f to Color.Transparent,
                            0.55f to bg.copy(alpha = if (c.isLight) 0.72f else 0.62f),
                            0.80f to bg.copy(alpha = if (c.isLight) 0.95f else 0.92f),
                            1.00f to bg,
                        )
                        onDrawBehind { drawRect(fade) }
                    },
            )
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.Start,
            ) {
                nameWithBioRow()
                actions(false)
            }
        }
    } else {
        // Short / medium two-column landscape (e.g. car strip / split): keep compact portrait + title + actions.
        val portraitSize = if (short) 76.dp else 180.dp
        Column(
            Modifier
                .fillMaxWidth()
                .padding(bottom = if (short) 4.dp else 0.dp)
                .focusGroup(),
            horizontalAlignment = Alignment.Start,
        ) {
            DetailFitArtwork(
                title = artistName,
                artwork = artwork,
                modifier = Modifier.size(portraitSize),
                sampleSize = 360,
                cornerRadius = 6.dp,
                contentDescription = "${artistName}歌手图片",
                onLoadFailed = { loadFailed = true },
            )
            Spacer(Modifier.height(if (short) 6.dp else 14.dp))
            nameWithBioRow()
            Spacer(Modifier.height(if (short) 4.dp else 10.dp))
            actions(true)
        }
    }
}

/**
 * Room 06.5 horizontal album row used when an artist has exactly 1 album (and no pending pagination),
 * avoiding a lonely miniature square tile while preserving full D-pad & touch ergonomics.
 */
@Composable
internal fun ArtistSoloAlbumRow(
    album: JSONObject,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    onLongPress: (() -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    val shape = RoundedCornerShape(10.dp)
    val artShape = RoundedCornerShape(6.dp)
    var focused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(focused)
    val interaction = remember { MutableInteractionSource() }
    val rawHovered by interaction.collectIsHoveredAsState()
    val hovered = rememberVisualHoverActive(rawHovered)

    val title = album.optString("title").ifBlank { album.optString("name").ifBlank { "未知专辑" } }
    val artwork = album.optString("artwork").ifBlank { album.optString("coverImg") }
    val rawDate = album.optString("date").trim().takeIf {
        it.isNotBlank() && it != "0000-00-00" && it != "0" && it != "null"
    }
    val rawWorks = album.optInt("worksNum", -1).takeIf { it > 0 }
        ?: album.optInt("musicCount", -1).takeIf { it > 0 }
    val subtitle = listOfNotNull(
        rawDate,
        rawWorks?.let { "$it 首" },
    ).joinToString(" · ").ifBlank { "专辑" }

    val coverSize = if (compact) 54.dp else 64.dp
    Row(
        modifier = modifier
            .fillMaxWidth()
            .keepFocusVisible()
            .hoverable(interaction)
            .onFocusChanged { focused = it.isFocused }
            .auraFocus(shape, scale = 1f, ring = c.focus)
            .clip(shape)
            .background(
                when {
                    visualFocused -> c.focus.copy(alpha = if (c.isLight) 0.07f else 0.09f)
                    hovered -> c.lift
                    else -> c.panel.copy(alpha = if (c.isLight) 0.62f else 0.44f)
                },
            )
            .border(0.75.dp, c.line, shape)
            .tvClickable(onClick = onClick, onLongPress = onLongPress, role = Role.Button)
            .padding(horizontal = if (compact) 10.dp else 12.dp, vertical = if (compact) 8.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MusicArtwork(
            title = title,
            artwork = artwork,
            modifier = Modifier
                .size(coverSize)
                .clip(artShape)
                .border(0.75.dp, c.line, artShape),
            sampleSize = 200,
            contentDescription = "${title}专辑封面",
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = title,
                color = c.foreground,
                fontFamily = FontFamily.SansSerif,
                fontSize = if (compact) 14.sp else 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.focusedMarquee(visualFocused),
            )
            Text(
                text = subtitle,
                color = c.muted,
                fontFamily = FontFamily.SansSerif,
                fontSize = if (compact) 11.5.sp else 12.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Glyph(
            kind = "chevR",
            modifier = Modifier.size(16.dp),
            color = if (visualFocused) c.foreground else c.muted,
        )
    }
}
