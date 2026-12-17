package tv.prism.ui.home

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.palette.graphics.Palette
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Precision
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import tv.prism.library.Song
import tv.prism.playback.effectivePlaybackArtwork
import tv.prism.playback.fallbackPlaybackArtwork
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.isMonoPalette
import tv.prism.ui.widgets.isValidArtworkUrl
import tv.prism.ui.widgets.rememberCoverArtworkSource
import tv.prism.ui.widgets.resolveEditorialTone

internal val LocalHomeArtworkFailed = compositionLocalOf { false }

internal enum class BackdropFraming {
    Standard,
    Wide,
    Tall,
    Printed,
    Bordered,
}

private data class BackdropAnalysis(
    val framing: BackdropFraming = BackdropFraming.Standard,
    val enlargeScale: Float = 1f,
    val tooSmall: Boolean = false,
    val ambientColor: Color? = null,
)

private object BackdropAnalysisCache {
    private val cache = object : LinkedHashMap<String, BackdropAnalysis>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, BackdropAnalysis>?) = size > 24
    }

    @Synchronized
    fun get(url: String): BackdropAnalysis? = cache[url]

    @Synchronized
    fun put(url: String, analysis: BackdropAnalysis) {
        cache[url] = analysis
    }
}

private data class BackdropTargetState(
    val key: String,
    val songKey: String?,
    val title: String,
    val artwork: String,
    val useRecordFallback: Boolean,
)

/**
 * Clamps cover-derived ambience colors in HSV space so vivid warm/red/amber jackets never tint
 * the `#151415` warm charcoal base into muddy brown:
 * - Saturation capped at `<= 0.36f` (tighter `<= 0.30f` for warm red/orange/amber hues).
 * - Dark-mode brightness (Value) capped at `<= 0.32f`.
 */
internal fun calibrateHomeAmbienceColor(raw: Color, isLight: Boolean): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(raw.toArgb(), hsv)
    val hue = hsv[0]
    val isWarmHue = hue <= 62f || hue >= 332f
    val maxSat = when {
        isLight -> if (isWarmHue) 0.28f else 0.34f
        isWarmHue -> 0.30f
        else -> 0.36f
    }
    val clampedSat = hsv[1].coerceAtMost(maxSat)
    val clampedVal = if (isLight) {
        hsv[2].coerceIn(0.42f, 0.72f)
    } else {
        hsv[2].coerceAtMost(0.32f)
    }
    return Color.hsv(hue, clampedSat, clampedVal)
}

/**
 * Room 06.4 full-bleed editorial Home backdrop host mounted inside `PrismShellLayout`:
 * - Spans edge-to-edge behind the top nav bar and Hero section.
 * - Falls back to [HomeEmptyVinylBackdrop] whenever `song == null`, artwork URL is missing/invalid,
 *   artwork fails to load, or decoded natural dimensions are `< 220px` (low-res protection).
 * - Uses pure `c.background` linear/radial gradient overlays (never `CompositingStrategy.Offscreen`
 *   + `BlendMode.DstIn`) so Android 9 (`AuraVisualTier.Lite` / `FrameBuilder`) stays at 60 FPS.
 * - Scroll-reactive dimming reads [LazyListState] in the draw phase (`graphicsLayer`) without
 *   recomposing the backdrop.
 */
@Composable
internal fun HomeShellBackdropHost(
    song: Song?,
    list: LazyListState,
    onFailed: () -> Unit,
) {
    val tier = LocalAuraVisualTier.current
    val lite = tier == AuraVisualTier.Lite
    val reduceMotion = !LocalAuraMotion.current
    val density = LocalDensity.current
    val fadeDistancePx = remember(density) { with(density) { 180.dp.toPx().coerceAtLeast(1f) } }

    val scrollVeil: () -> Float = remember(list, fadeDistancePx) {
        {
            if (list.firstVisibleItemIndex > 0) {
                0f
            } else {
                (1f - list.firstVisibleItemScrollOffset / fadeDistancePx).coerceIn(0f, 1f)
            }
        }
    }

    val primary = effectivePlaybackArtwork(song)
    val fallback = fallbackPlaybackArtwork(song)
    val hasValidPrimary = song != null && isValidArtworkUrl(primary)
    val hasValidFallback = song != null && isValidArtworkUrl(fallback) && fallback != primary
    val primaryCached = remember(primary) {
        if (hasValidPrimary) BackdropAnalysisCache.get(primary) else null
    }
    var primaryFailed by remember(song?.key, primary) { mutableStateOf(false) }
    var primaryTooSmall by remember(song?.key, primary) {
        mutableStateOf(primaryCached?.tooSmall == true)
    }

    val usingFallback = (!hasValidPrimary || primaryFailed || primaryTooSmall) && hasValidFallback
    val activeArtwork = when {
        usingFallback -> fallback
        hasValidPrimary -> primary
        else -> ""
    }
    val hasActiveUrl = song != null && activeArtwork.isNotEmpty()
    val fallbackCached = remember(fallback) {
        if (hasValidFallback) BackdropAnalysisCache.get(fallback) else null
    }
    var fallbackFailed by remember(song?.key, fallback) { mutableStateOf(false) }
    var fallbackTooSmall by remember(song?.key, fallback) {
        mutableStateOf(fallbackCached?.tooSmall == true)
    }

    val activeFailed = if (usingFallback) fallbackFailed else primaryFailed
    val activeTooSmall = if (usingFallback) fallbackTooSmall else primaryTooSmall
    val latestOnFailed by rememberUpdatedState(onFailed)

    LaunchedEffect(song?.key, primary, fallback, usingFallback, activeTooSmall, activeFailed, hasValidFallback) {
        val exhausted = if (usingFallback) {
            activeTooSmall || activeFailed
        } else {
            (activeTooSmall || activeFailed) && !hasValidFallback
        }
        if (exhausted) {
            latestOnFailed()
        }
    }

    val useRecordFallback = song == null || !hasActiveUrl || activeFailed || activeTooSmall
    val targetState = remember(song?.key, song?.title, activeArtwork, useRecordFallback) {
        if (useRecordFallback) {
            BackdropTargetState(
                key = if (song != null) "__song_vinyl__|${song.key}" else "__record__",
                songKey = song?.key,
                title = song?.title.orEmpty(),
                artwork = "",
                useRecordFallback = true,
            )
        } else {
            BackdropTargetState(
                key = "${song!!.key}|$activeArtwork",
                songKey = song.key,
                title = song.title,
                artwork = activeArtwork,
                useRecordFallback = false,
            )
        }
    }

    val crossfadeDuration = if (reduceMotion || lite) 0 else 380

    Box(Modifier.fillMaxSize()) {
        Crossfade(
            targetState = targetState,
            animationSpec = tween(durationMillis = crossfadeDuration, easing = FastOutSlowInEasing),
            label = "home backdrop crossfade",
            modifier = Modifier.fillMaxSize(),
        ) { target ->
            if (target.useRecordFallback) {
                if (target.songKey != null) {
                    HomeSongVinylBackdrop(
                        songKey = target.songKey,
                        title = target.title,
                        scrollVeil = scrollVeil,
                    )
                } else {
                    HomeEmptyVinylBackdrop(scrollVeil = scrollVeil)
                }
            } else {
                HomeEditorialPhotoBackdrop(
                    songKey = target.songKey,
                    title = target.title,
                    trimmedArtwork = target.artwork,
                    scrollVeil = scrollVeil,
                    onFallbackToRecord = { isTooSmall ->
                        when (target.artwork) {
                            primary -> if (isTooSmall) primaryTooSmall = true else primaryFailed = true
                            fallback -> if (isTooSmall) fallbackTooSmall = true else fallbackFailed = true
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun HomeEditorialPhotoBackdrop(
    songKey: String?,
    title: String,
    trimmedArtwork: String,
    scrollVeil: () -> Float,
    onFallbackToRecord: (tooSmall: Boolean) -> Unit,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val tier = LocalAuraVisualTier.current
    val lite = tier == AuraVisualTier.Lite
    val reduceMotion = !LocalAuraMotion.current
    val isMono = c.isMonoPalette()
    val isPortrait = viewport.isPortrait
    val isPortraitPhone = isPortrait && viewport.isCompactWidth
    val isShort = viewport.isShortHeight
    val context = LocalContext.current.applicationContext

    val latestFallback by rememberUpdatedState(onFallbackToRecord)
    val source = rememberCoverArtworkSource(trimmedArtwork, sampleSize = if (lite) 720 else 960)
    var analysis by remember(trimmedArtwork) {
        mutableStateOf(BackdropAnalysisCache.get(trimmedArtwork) ?: BackdropAnalysis())
    }
    var decodedSize by remember(trimmedArtwork) { mutableStateOf<Pair<Int, Int>?>(null) }

    val fallbackTone = remember(songKey, title, c) {
        resolveEditorialTone(title, c)
    }
    val calibratedAmbient = remember(analysis.ambientColor, fallbackTone, c.isLight) {
        calibrateHomeAmbienceColor(analysis.ambientColor ?: fallbackTone, c.isLight)
    }
    val ambientTone by animateColorAsState(
        targetValue = calibratedAmbient,
        animationSpec = tween(
            durationMillis = if (reduceMotion || lite) 0 else 520,
            easing = FastOutSlowInEasing,
        ),
        label = "home ambient fog",
    )

    // Off-main-thread 64x64 pixel inspection (top printed banner, white margins, ambient swatch).
    LaunchedEffect(trimmedArtwork, source.url, decodedSize) {
        if (BackdropAnalysisCache.get(trimmedArtwork) != null) return@LaunchedEffect
        val dims = decodedSize ?: return@LaunchedEffect
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val request = ImageRequest.Builder(context)
                    .data(source.url)
                    .size(64)
                    .precision(Precision.INEXACT)
                    .allowHardware(false)
                    .build()
                val bmp = ((context.imageLoader.execute(request) as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap
                analyzeBackdropBitmap(
                    bitmap = bmp,
                    naturalWidth = dims.first,
                    naturalHeight = dims.second,
                    extractPalette = !lite && !isMono,
                )
            }.onFailure { if (it is CancellationException) throw it }.getOrNull()
        }
        if (!isActive || result == null) return@LaunchedEffect
        BackdropAnalysisCache.put(trimmedArtwork, result)
        analysis = result
        if (result.tooSmall) {
            latestFallback(true)
        }
    }

    val monoFilter = remember(isMono) {
        if (isMono) ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) else null
    }

    val backdropRequest = remember(context, source.url, source.cacheIdentityUrl, source.placeholderCacheKey, lite) {
        val targetPx = if (lite) 720 else 960
        ImageRequest.Builder(context)
            .data(source.url)
            .memoryCacheKey("${source.cacheIdentityUrl}#home_hero_$targetPx")
            .apply {
                source.placeholderCacheKey?.let { placeholderMemoryCacheKey(it) }
                size(targetPx)
                precision(Precision.INEXACT)
                crossfade(false)
            }
            .build()
    }

    val framing = analysis.framing
    val enlarge = if (framing == BackdropFraming.Bordered) analysis.enlargeScale else 1f

    val stillWidthFraction = when {
        isPortrait -> 1f
        framing == BackdropFraming.Wide -> if (isShort) 0.57f else 0.74f
        framing == BackdropFraming.Tall -> 0.48f
        framing == BackdropFraming.Bordered -> if (isShort) 0.47f else 0.49f
        else -> if (isShort) 0.47f else 0.54f
    }
    val stillHeightFraction = when {
        isPortraitPhone -> 0.44f
        isPortrait -> 0.56f
        isShort -> 0.88f
        else -> 0.76f
    }
    val imageAlignment = when {
        isPortraitPhone -> when (framing) {
            BackdropFraming.Bordered -> BiasAlignment(0f, -1f)
            BackdropFraming.Printed -> BiasAlignment(0.76f, -0.40f)
            BackdropFraming.Wide -> BiasAlignment(0f, -0.28f)
            else -> BiasAlignment(0f, -0.24f)
        }
        isPortrait -> when (framing) {
            BackdropFraming.Bordered -> BiasAlignment(0f, -1f)
            BackdropFraming.Printed -> BiasAlignment(0.76f, -0.40f)
            BackdropFraming.Wide -> BiasAlignment(0f, -0.20f)
            else -> BiasAlignment(-0.70f, -0.32f)
        }
        else -> when (framing) {
            BackdropFraming.Wide -> BiasAlignment(0f, -0.20f)
            BackdropFraming.Printed -> BiasAlignment(0f, 0.34f)
            BackdropFraming.Bordered -> BiasAlignment(0f, -1f)
            BackdropFraming.Tall -> BiasAlignment(0f, -0.24f)
            BackdropFraming.Standard -> BiasAlignment(0f, -0.80f)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = scrollVeil() },
    ) {
        // 1. Positioned high-res editorial artwork + local edge-dissolve scrims (zero Offscreen/DstIn)
        val stillModifier = if (isPortrait) {
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .fillMaxHeight(stillHeightFraction)
        } else {
            Modifier
                .align(Alignment.TopEnd)
                .then(
                    if (framing == BackdropFraming.Tall) Modifier.padding(end = 18.dp) else Modifier,
                )
                .fillMaxWidth(stillWidthFraction)
                .fillMaxHeight(stillHeightFraction)
        }

        Box(stillModifier.clipToBounds()) {
            AsyncImage(
                model = backdropRequest,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alignment = imageAlignment,
                colorFilter = monoFilter,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        if (enlarge > 1.01f) {
                            scaleX = enlarge
                            scaleY = enlarge
                            transformOrigin = TransformOrigin(0.5f, 0f)
                        }
                    },
                onSuccess = { success ->
                    val drawable = success.result.drawable
                    val bmp = (drawable as? BitmapDrawable)?.bitmap
                    val natW = bmp?.width ?: drawable.intrinsicWidth
                    val natH = bmp?.height ?: drawable.intrinsicHeight
                    if (natW > 0 && natH > 0) {
                        if (minOf(natW, natH) < 220) {
                            val smallResult = BackdropAnalysis(tooSmall = true)
                            BackdropAnalysisCache.put(trimmedArtwork, smallResult)
                            analysis = smallResult
                            latestFallback(true)
                        } else {
                            val ar = natW.toFloat() / natH.toFloat()
                            val quickFraming = when {
                                ar > 1.28f -> BackdropFraming.Wide
                                ar < 0.79f -> BackdropFraming.Tall
                                else -> analysis.framing
                            }
                            if (BackdropAnalysisCache.get(trimmedArtwork) == null && quickFraming != analysis.framing) {
                                analysis = analysis.copy(framing = quickFraming)
                            }
                            decodedSize = natW to natH
                        }
                    }
                },
                onError = {
                    if (!source.fallbackOnError()) {
                        latestFallback(false)
                    }
                },
            )

            // Local seamless edge feathering painted with c.background (60 FPS on Android 9 FrameBuilder)
            Spacer(
                Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val bg = c.background
                        val horizontalFade = if (isPortrait) {
                            null
                        } else when (framing) {
                            BackdropFraming.Wide -> Brush.horizontalGradient(
                                0.00f to bg,
                                0.04f to bg,
                                0.16f to bg.copy(alpha = 0.84f),
                                0.34f to bg.copy(alpha = 0.34f),
                                0.50f to Color.Transparent,
                            )
                            BackdropFraming.Tall -> Brush.horizontalGradient(
                                0.00f to bg,
                                0.04f to bg,
                                0.26f to Color.Transparent,
                                0.78f to Color.Transparent,
                                1.00f to bg,
                            )
                            BackdropFraming.Bordered -> Brush.horizontalGradient(
                                0.00f to bg,
                                0.04f to bg,
                                0.16f to bg.copy(alpha = 0.76f),
                                0.38f to Color.Transparent,
                            )
                            else -> Brush.horizontalGradient(
                                0.00f to bg,
                                0.04f to bg,
                                0.14f to bg.copy(alpha = 0.72f),
                                0.32f to Color.Transparent,
                            )
                        }
                        val bottomFade = if (isPortrait) {
                            Brush.verticalGradient(
                                0.00f to bg.copy(alpha = 0.86f),
                                0.14f to bg.copy(alpha = 0.24f),
                                0.28f to Color.Transparent,
                                0.42f to bg.copy(alpha = 0.48f),
                                0.62f to bg.copy(alpha = 0.88f),
                                0.84f to bg,
                                1.00f to bg,
                            )
                        } else {
                            Brush.verticalGradient(
                                0.00f to Color.Transparent,
                                0.46f to Color.Transparent,
                                0.62f to bg.copy(alpha = 0.22f),
                                0.84f to bg.copy(alpha = 0.86f),
                                1.00f to bg,
                            )
                        }
                        onDrawBehind {
                            horizontalFade?.let { drawRect(it) }
                            drawRect(bottomFade)
                        }
                    },
            )
        }

        // 2. Global readability scrim protecting top nav bar, left editorial typography, and bottom floor
        if (!isPortrait) {
            Spacer(
                Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val bg = c.background
                        val topScrim = Brush.verticalGradient(
                            0.00f to bg.copy(alpha = if (c.isLight) 0.90f else 0.88f),
                            0.10f to bg.copy(alpha = if (c.isLight) 0.58f else 0.60f),
                            0.25f to bg.copy(alpha = 0.06f),
                            0.42f to Color.Transparent,
                        )
                        val leftScrim = Brush.horizontalGradient(
                            0.00f to bg.copy(alpha = 0.72f),
                            0.42f to bg.copy(alpha = 0.32f),
                            0.64f to Color.Transparent,
                        )
                        val floorScrim = Brush.verticalGradient(
                            0.55f to Color.Transparent,
                            0.76f to bg.copy(alpha = 0.86f),
                            0.94f to bg,
                            1.00f to bg,
                        )
                        onDrawBehind {
                            drawRect(leftScrim)
                            drawRect(topScrim)
                            drawRect(floorScrim)
                        }
                    },
            )
        }

        // 3. Subtle full-bleed ambient fog wash painted OVER the dissolved seam so there is never a
        // vertical tonal boundary where the artwork box meets the flat left ground (skipped on Lite/Mono).
        if (!lite && !isMono) {
            val fogPeak = when {
                c.isLight -> if (framing == BackdropFraming.Bordered) 0.06f else 0.10f
                framing == BackdropFraming.Bordered -> 0.11f
                else -> 0.18f
            }
            Spacer(
                Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val center = if (isPortrait) {
                            Offset(size.width * 0.50f, size.height * 0.18f)
                        } else {
                            Offset(size.width * 0.66f, size.height * 0.16f)
                        }
                        val radius = maxOf(size.width * 0.68f, size.height * 0.70f).coerceAtLeast(1f)
                        val fogBrush = Brush.radialGradient(
                            0.00f to ambientTone.copy(alpha = fogPeak),
                            0.44f to ambientTone.copy(alpha = fogPeak * 0.45f),
                            0.78f to ambientTone.copy(alpha = fogPeak * 0.10f),
                            1.00f to Color.Transparent,
                            center = center,
                            radius = radius,
                        )
                        onDrawBehind { drawRect(fogBrush) }
                    },
            )
        }
    }
}

/**
 * Lightweight 64×64 pixel inspection running off the main thread:
 * - Natural resolution `< 220px` -> triggers vinyl turntable fallback.
 * - Aspect ratio `> 1.28f` -> Wide banner framing; `< 0.79f` -> Tall portrait framing.
 * - Sharp horizontal contrast edge in top 8%..26% (`y in 5..16`) -> Printed top banner framing.
 * - Symmetric white left/right margins (`pad in 3..11`) -> Bordered framing with mild enlarge scale.
 * - Optional muted/vibrant swatch extraction via [Palette] for ambient fog.
 */
private fun analyzeBackdropBitmap(
    bitmap: Bitmap?,
    naturalWidth: Int,
    naturalHeight: Int,
    extractPalette: Boolean,
): BackdropAnalysis {
    if (minOf(naturalWidth, naturalHeight) < 220) {
        return BackdropAnalysis(tooSmall = true)
    }
    val ar = naturalWidth.toFloat() / naturalHeight.toFloat()
    var framing = when {
        ar > 1.28f -> BackdropFraming.Wide
        ar < 0.79f -> BackdropFraming.Tall
        else -> BackdropFraming.Standard
    }
    var enlargeScale = 1f
    var ambientColor: Color? = null

    if (bitmap != null && !bitmap.isRecycled &&
        (Build.VERSION.SDK_INT < 26 || bitmap.config != Bitmap.Config.HARDWARE)
    ) {
        val sample = if (bitmap.width == 64 && bitmap.height == 64) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, 64, 64, true)
        }
        try {
            val pixels = IntArray(64 * 64)
            sample.getPixels(pixels, 0, 64, 0, 0, 64, 64)

            if (framing == BackdropFraming.Standard) {
                var topStripe = false
                for (y in 5 until 17) {
                    var sharp = 0
                    val rowOffset = y * 64
                    val nextOffset = (y + 1) * 64
                    for (x in 0 until 64) {
                        val p0 = pixels[rowOffset + x]
                        val p1 = pixels[nextOffset + x]
                        val luma0 = (android.graphics.Color.red(p0) * 77 +
                            android.graphics.Color.green(p0) * 150 +
                            android.graphics.Color.blue(p0) * 29) shr 8
                        val luma1 = (android.graphics.Color.red(p1) * 77 +
                            android.graphics.Color.green(p1) * 150 +
                            android.graphics.Color.blue(p1) * 29) shr 8
                        if (abs(luma1 - luma0) > 60) sharp++
                    }
                    if (sharp > 49) {
                        topStripe = true
                        break
                    }
                }
                if (topStripe) {
                    framing = BackdropFraming.Printed
                }
            }

            fun isWhiteEdgeColumn(x: Int): Boolean {
                var whiteCount = 0
                for (y in 0 until 64) {
                    val px = pixels[y * 64 + x]
                    val minChannel = minOf(
                        android.graphics.Color.red(px),
                        android.graphics.Color.green(px),
                        android.graphics.Color.blue(px),
                    )
                    if (minChannel > 242) whiteCount++
                }
                return whiteCount >= 62
            }

            var pad = 0
            while (pad < 12 && isWhiteEdgeColumn(pad) && isWhiteEdgeColumn(63 - pad)) {
                pad++
            }
            if (pad in 3..11) {
                framing = BackdropFraming.Bordered
                enlargeScale = (64f / (62f - 2f * pad)).coerceIn(1.06f, 1.22f)
            }

            if (extractPalette) {
                val palette = Palette.from(sample).generate()
                val rgb = palette.mutedSwatch?.rgb
                    ?: palette.vibrantSwatch?.rgb
                    ?: palette.darkMutedSwatch?.rgb
                    ?: palette.dominantSwatch?.rgb
                ambientColor = rgb?.let(::Color)
            }
        } finally {
            if (sample !== bitmap) {
                sample.recycle()
            }
        }
    }

    return BackdropAnalysis(
        framing = framing,
        enlargeScale = enlargeScale,
        tooSmall = false,
        ambientColor = ambientColor,
    )
}
