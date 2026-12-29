package tv.prism.ui.widgets

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.imageLoader
import coil.memory.MemoryCache
import coil.request.ImageRequest
import coil.size.Precision
import java.util.Locale
import tv.prism.PrismApplication
import tv.prism.library.MusicPlaylist
import tv.prism.library.Song
import tv.prism.sources.ArtworkUrls
import tv.prism.sources.CachedCover
import tv.prism.sources.playbackCover
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.PrismViewport

private val LEADING_MONOGRAM_PUNCT_RE = Regex("^[\\s\\[【(（《\"'#「『]+")

internal fun artworkMonogramInitial(title: String): String {
    val cleaned = title.replace(LEADING_MONOGRAM_PUNCT_RE, "").trim()
    val source = cleaned.ifEmpty { title.trim() }
    if (source.isEmpty()) return "♪"
    return String(Character.toChars(source.codePointAt(0))).uppercase(Locale.ROOT)
}

internal fun PrismViewport.tvCoverPx(tier: AuraVisualTier): Int? =
    if (isTv && isExpandedWidth && !isPortrait) {
        if (tier == AuraVisualTier.Lite) 1080 else 1280
    } else null

internal data class CoverArtworkSource(
    val url: String,
    val cacheIdentityUrl: String,
    val placeholderCacheKey: String?,
    val fallbackOnError: () -> Boolean,
)

@Composable
internal fun rememberCoverArtworkSource(
    artwork: String,
    sampleSize: Int?,
    highResPx: Int = ArtworkUrls.Size.PLAYER.px,
): CoverArtworkSource {
    val isHighResTarget = sampleSize == null || sampleSize >= 720
    val preferred = remember(artwork, sampleSize, highResPx) {
        when {
            isHighResTarget -> ArtworkUrls.highResOrNull(artwork, highResPx)
            sampleSize in 1..360 -> ArtworkUrls.thumbnailOrNull(artwork, sampleSize)
            else -> null
        }
    }
    var fellBack by remember(artwork, sampleSize, highResPx) { mutableStateOf(false) }
    val usingPreferred = preferred != null && !fellBack
    return CoverArtworkSource(
        url = if (usingPreferred) preferred!! else artwork,
        cacheIdentityUrl = artwork,
        placeholderCacheKey = if (isHighResTarget && usingPreferred) "$artwork#s128" else null,
        fallbackOnError = {
            if (usingPreferred) {
                fellBack = true
                true
            } else {
                false
            }
        },
    )
}

@Composable
internal fun coverRequest(
    url: String,
    sampleSize: Int? = 280,
    crossfadeMs: Int = 180,
    placeholderCacheKey: String? = null,
    cacheKeyBase: String = url,
): ImageRequest {
    val context = LocalContext.current
    val motion = LocalAuraMotion.current
    val tier = LocalAuraVisualTier.current
    val fade = if (motion && tier != AuraVisualTier.Lite) crossfadeMs else 0
    val tvPx = LocalPrismViewport.current.tvCoverPx(tier)
    return remember(context, url, cacheKeyBase, sampleSize, fade, placeholderCacheKey, tvPx) {
        ImageRequest.Builder(context)
            .apply {
                if (placeholderCacheKey != null) placeholderMemoryCacheKey(placeholderCacheKey)
                if (sampleSize == null || sampleSize >= 1080) {
                    playbackCover(url, sampleSize ?: 1080)
                } else {
                    data(url)
                    memoryCacheKey("$cacheKeyBase#s$sampleSize")
                    if (sampleSize <= 360 && url != cacheKeyBase) {
                        fetcherFactory(CachedCover(cacheKeyBase, tvPx ?: ArtworkUrls.Size.PLAYER.px))
                    }
                    size(sampleSize)
                    precision(if (sampleSize <= 320) Precision.INEXACT else Precision.EXACT)
                }
                if (fade > 0) crossfade(fade) else crossfade(false)
            }
            .build()
    }
}

@Composable
internal fun CoverArt(
    song: Song?,
    modifier: Modifier = Modifier,
    radius: Dp = 12.dp,
    sampleSize: Int? = 280,
    artwork: String = song?.artwork.orEmpty(),
    fallbackArtwork: String = "",
    fallback: (@Composable () -> Unit)? = null,
) {
    MusicArtwork(
        title = song?.title.orEmpty(),
        artwork = artwork,
        modifier = modifier.clip(RoundedCornerShape(radius)),
        sampleSize = sampleSize,
        fallbackArtwork = fallbackArtwork,
        fallback = fallback,
    )
}

internal fun isValidArtworkUrl(url: String): Boolean {
    val trimmed = url.trim()
    return trimmed.startsWith("http://") || trimmed.startsWith("https://") || trimmed.startsWith("content://")
}

/**
 * Pure UI-derived cover rule for playlists and song collections:
 * - Valid explicit cover wins (renders single cover unchanged).
 * - Otherwise scans [songs] in order for up to 4 distinct valid artwork URLs:
 *   - 0 URLs -> empty list (default placeholder)
 *   - 1..3 URLs -> first URL only (full-bleed single cover, never a half-empty 2x2 grid)
 *   - >= 4 URLs -> first 4 distinct URLs in order (2x2 collage)
 */
internal fun resolveCollectionArtworks(
    explicitArtwork: String,
    songs: List<Song>,
    excluded: String = "",
): List<String> {
    val explicit = explicitArtwork.trim()
    if (isValidArtworkUrl(explicit)) return listOf(explicit)
    val distinct = ArrayList<String>(4)
    for (song in songs) {
        val candidate = song.artwork.trim()
        if (candidate != excluded && isValidArtworkUrl(candidate) && candidate !in distinct) {
            distinct.add(candidate)
            if (distinct.size == 4) break
        }
    }
    return when {
        distinct.isEmpty() -> emptyList()
        distinct.size < 4 -> listOf(distinct.first())
        else -> distinct
    }
}

@Composable
internal fun MusicCollageArtwork(
    title: String,
    artworkUrls: List<String>,
    modifier: Modifier = Modifier,
    sampleSize: Int? = 280,
    tileSampleSize: Int = 160,
    circular: Boolean = false,
) {
    if (artworkUrls.size < 4 || circular) {
        MusicArtwork(
            title = title,
            artwork = artworkUrls.firstOrNull().orEmpty(),
            modifier = modifier,
            sampleSize = sampleSize,
            circular = circular,
        )
        return
    }
    val c = LocalPrismColors.current
    val gap = 1.dp
    Column(
        modifier = modifier
            .background(c.background.copy(alpha = 0.5f))
            .semantics { contentDescription = "${title}封面" },
        verticalArrangement = Arrangement.spacedBy(gap),
    ) {
        Row(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(gap),
        ) {
            MusicArtwork(
                title = title,
                artwork = artworkUrls[0],
                modifier = Modifier.weight(1f).fillMaxHeight(),
                sampleSize = tileSampleSize,
                contentDescription = null,
            )
            MusicArtwork(
                title = title,
                artwork = artworkUrls[1],
                modifier = Modifier.weight(1f).fillMaxHeight(),
                sampleSize = tileSampleSize,
                contentDescription = null,
            )
        }
        Row(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(gap),
        ) {
            MusicArtwork(
                title = title,
                artwork = artworkUrls[2],
                modifier = Modifier.weight(1f).fillMaxHeight(),
                sampleSize = tileSampleSize,
                contentDescription = null,
            )
            MusicArtwork(
                title = title,
                artwork = artworkUrls[3],
                modifier = Modifier.weight(1f).fillMaxHeight(),
                sampleSize = tileSampleSize,
                contentDescription = null,
            )
        }
    }
}

@Composable
internal fun PlaylistArtwork(
    playlist: MusicPlaylist,
    modifier: Modifier = Modifier,
    sampleSize: Int = 280,
    tileSampleSize: Int = 160,
    fallback: (@Composable () -> Unit)? = null,
) {
    val songCovers: @Composable () -> Unit = fallback ?: {
        val urls = remember(playlist.artwork, playlist.songs) {
            // Some plugins copy the first song's URL. Do not retry a failed cover via the default loader.
            resolveCollectionArtworks("", playlist.songs, excluded = playlist.artwork)
        }
        MusicCollageArtwork(playlist.name, urls, modifier, sampleSize, tileSampleSize)
    }
    if (playlist.artwork.isEmpty()) {
        songCovers()
    } else {
        val app = LocalContext.current.applicationContext as PrismApplication
        MusicArtwork(
            title = playlist.name,
            artwork = playlist.artwork,
            modifier = modifier,
            sampleSize = sampleSize,
            imageLoader = app.playlistImageLoader,
            fallback = songCovers,
        )
    }
}

@Composable
internal fun MusicArtwork(
    title: String,
    artwork: String,
    modifier: Modifier = Modifier,
    sampleSize: Int? = 280,
    contentDescription: String? = "${title}封面",
    circular: Boolean = false,
    imageLoader: ImageLoader = LocalContext.current.imageLoader,
    fallbackArtwork: String = "",
    fallback: (@Composable () -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    val lite = LocalAuraVisualTier.current == AuraVisualTier.Lite
    val trimmedPrimary = artwork.trim()
    val trimmedFallback = fallbackArtwork.trim()
    val hasPrimary = isValidArtworkUrl(trimmedPrimary)
    val hasFallback = isValidArtworkUrl(trimmedFallback) && trimmedFallback != trimmedPrimary
    var primaryFailed by remember(trimmedPrimary) { mutableStateOf(false) }
    val useFallback = (!hasPrimary || primaryFailed) && hasFallback
    val activeArtwork = when {
        useFallback -> trimmedFallback
        hasPrimary -> trimmedPrimary
        else -> ""
    }
    val hasArtwork = activeArtwork.isNotEmpty()
    val tvPx = if (sampleSize == 1080) LocalPrismViewport.current.tvCoverPx(LocalAuraVisualTier.current) else null
    val decodePx = tvPx ?: sampleSize
    val source = rememberCoverArtworkSource(activeArtwork, decodePx, tvPx ?: ArtworkUrls.Size.PLAYER.px)
    var loaded by remember(activeArtwork) { mutableStateOf(false) }
    var loadFailed by remember(activeArtwork) { mutableStateOf(false) }
    val showTintedMonogram = !hasArtwork || loadFailed
    if (showTintedMonogram && fallback != null) {
        fallback()
        return
    }
    val marqueeSuspended = LocalMarqueeSuspended.current
    val rapidNavigation = if (loaded || !hasArtwork) false else marqueeSuspended()
    val skeletonAlpha = rememberSkeletonPulse(active = hasArtwork && !loaded && !showTintedMonogram)

    val initial = remember(title) { artworkMonogramInitial(title) }
    val monogramPalette = remember(c, title, circular, showTintedMonogram) {
        if (showTintedMonogram) resolveArtworkMonogramPalette(title, c, circular) else null
    }
    val tintedGradient = remember(monogramPalette) {
        monogramPalette?.let { Brush.linearGradient(listOf(it.topColor, it.bottomColor)) }
    }
    val measure = rememberTextMeasurer(cacheSize = 1)
    val backdropModifier = if (!loaded) {
        Modifier.drawWithCache {
            val isPorcelainPaper = monogramPalette?.isPorcelainPaper == true
            val fontScale = when {
                isPorcelainPaper -> 0.32f
                circular -> 0.34f
                else -> 0.38f
            }
            val label = if (monogramPalette != null) {
                measure.measure(
                    initial,
                    TextStyle(
                        fontFamily = if (isPorcelainPaper && isAsciiLatinInitial(initial)) {
                            FontFamily.Serif
                        } else {
                            FontFamily.Default
                        },
                        fontSize = (size.minDimension * fontScale).coerceAtLeast(10f).toSp(),
                        fontWeight = if (isPorcelainPaper) FontWeight.Medium else FontWeight.SemiBold,
                    ),
                    maxLines = 1,
                )
            } else {
                null
            }
            val labelOffset = if (label != null) {
                Offset(
                    (size.width - label.size.width) / 2f,
                    (size.height - label.size.height) / 2f,
                )
            } else {
                Offset.Zero
            }
            val rimStroke = if (isPorcelainPaper) 0.75.dp.toPx() else 0.85.dp.toPx()
            val grooveStroke = if (isPorcelainPaper) 0.70.dp.toPx() else 0.75.dp.toPx()
            val minDimPx = size.minDimension
            val drawGrooves = monogramPalette != null && minDimPx >= 52.dp.toPx()
            val grooveOrigin = if (circular) {
                Offset(size.width * 0.5f, size.height * 0.5f)
            } else {
                Offset(size.width * 0.14f, size.height * 1.02f)
            }
            val maxGrooveR = when {
                isPorcelainPaper -> minDimPx * 0.465f
                circular -> minDimPx * 0.48f
                else -> size.maxDimension * 1.18f
            }
            val grooveStep = when {
                isPorcelainPaper -> (minDimPx * 0.055f).coerceIn(5.dp.toPx(), 9.dp.toPx())
                lite -> (minDimPx * 0.14f).coerceAtLeast(7.dp.toPx())
                else -> (minDimPx * 0.085f).coerceIn(4.5.dp.toPx(), 10.dp.toPx())
            }
            val rimColor = monogramPalette?.rimColor ?: c.line
            onDrawBehind {
                if (monogramPalette != null && tintedGradient != null && label != null) {
                    drawRect(tintedGradient)
                    if (drawGrooves) {
                        var r = when {
                            isPorcelainPaper -> minDimPx * 0.365f
                            circular -> minDimPx * 0.20f
                            else -> grooveStep * 1.2f
                        }
                        while (r < maxGrooveR) {
                            drawCircle(
                                color = monogramPalette.grooveColor,
                                radius = r,
                                center = grooveOrigin,
                                style = Stroke(width = grooveStroke),
                            )
                            r += grooveStep
                        }
                    }
                    // Soft radial contrast cushion behind dark-mode circular monogram only
                    if (circular && !isPorcelainPaper) {
                        drawCircle(
                            brush = Brush.radialGradient(
                                0f to Color.Black.copy(alpha = 0.14f),
                                1f to Color.Transparent,
                                center = center,
                                radius = minDimPx * 0.34f,
                            ),
                            radius = minDimPx * 0.34f,
                            center = center,
                        )
                    }
                    drawText(label, color = monogramPalette.inkColor, topLeft = labelOffset)
                } else {
                    // Valid artwork URL is still loading: keep a quiet skeleton shimmer without
                    // flashing a monogram letter before the real cover image arrives.
                    drawRect(c.panel)
                    drawRect(c.foreground.copy(alpha = skeletonAlpha.value * .48f))
                }
                if (minDimPx > rimStroke * 6f) {
                    if (circular) {
                        drawCircle(
                            color = rimColor,
                            radius = (minDimPx - rimStroke) / 2f,
                            center = center,
                            style = Stroke(rimStroke),
                        )
                    } else {
                        drawRect(
                            color = rimColor,
                            topLeft = Offset(rimStroke / 2f, rimStroke / 2f),
                            size = Size(size.width - rimStroke, size.height - rimStroke),
                            style = Stroke(rimStroke),
                        )
                    }
                }
            }
        }
    } else {
        Modifier
    }

    Box(modifier.then(backdropModifier)) {
        if (hasArtwork && (!rapidNavigation || loaded)) {
            // Reuse only this cover's decoded shelf/row image, including during a URL fallback.
            val thumbnail = remember(imageLoader, activeArtwork, decodePx) {
                if (decodePx == null || decodePx >= 720) {
                    imageLoader.memoryCache?.let { cache ->
                        listOf(280, 180, 128).firstNotNullOfOrNull { px ->
                            cache[MemoryCache.Key("$activeArtwork#s$px")]?.bitmap
                        }?.let { BitmapPainter(it.asImageBitmap()) }
                    }
                } else null
            }
            AsyncImage(
                imageLoader = imageLoader,
                model = coverRequest(
                    url = source.url,
                    sampleSize = decodePx,
                    cacheKeyBase = source.cacheIdentityUrl,
                ),
                placeholder = thumbnail,
                error = thumbnail,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                onSuccess = {
                    if (!useFallback) primaryFailed = false
                    loaded = true
                    loadFailed = false
                },
                onError = {
                    if (!source.fallbackOnError()) {
                        if (!useFallback && hasFallback) {
                            primaryFailed = true
                        } else {
                            loaded = thumbnail != null
                            loadFailed = thumbnail == null
                        }
                    }
                },
            )
        }
    }
}
