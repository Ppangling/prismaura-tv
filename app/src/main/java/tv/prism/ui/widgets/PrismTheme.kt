package tv.prism.ui.widgets

import android.app.ActivityManager
import android.content.Context
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.palette.graphics.Palette
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import tv.prism.library.Song
import tv.prism.playback.playbackArtworkCandidates

enum class AuraVisualTier { Lite, Standard, Rich }

internal val LocalAuraVisualTier = compositionLocalOf { AuraVisualTier.Standard }

@Composable
internal fun rememberAuraVisualTier(): AuraVisualTier {
    val context = LocalContext.current.applicationContext
    return remember(context) {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val lowRam = am?.isLowRamDevice == true
        val lowHeap = (am?.memoryClass ?: 256) < 128
        when {
            // Android 9 (API 28) and below run the legacy OpenGL FrameBuilder HWUI pipeline
            // (no Skia Vulkan), where multi-radial backdrops, shadow tessellation, and offscreen
            // optical gradients thrash the 1 MB GradientCache / TessellationCache on TV hardware.
            lowRam || lowHeap || Build.VERSION.SDK_INT <= 28 -> AuraVisualTier.Lite
            Build.VERSION.SDK_INT >= 31 -> AuraVisualTier.Rich
            else -> AuraVisualTier.Standard
        }
    }
}

data class PrismColors(
    val background: Color, val panel: Color, val foreground: Color, val muted: Color,
    val accent: Color, val onAccent: Color, val line: Color, val glow: Color,
) {
    val isLight: Boolean get() = background.luminance() > 0.5f
    val lift: Color get() = if (isLight) Color(0x0C422800) else Color(0x0FFFFFFF)
    val danger: Color = if (panel.luminance() > .5f) Color(0xFFAA2823) else Color(0xFFFF9990)
    /** Room 06.3 high-contrast focus ring (`--focus`: warm off-white on dark, espresso on porcelain). */
    val focus: Color get() = if (isLight) Color(0xFF211D19) else Color(0xFFFFFDF6)
    /** Room 06.3 solid primary orb / CTA surface (`--strong`). */
    val strong: Color
        get() = when {
            isLight -> Color(0xFF34231D)
            isMonoPalette() -> Color(0xFFF7F7F7)
            else -> Color(0xFFFFF5E6)
        }
    /** Room 06.3 subtle inner artwork rim (`--rim`). */
    val rim: Color get() = if (isLight) Color(0x1C100900) else Color(0x17FFFFFF)
}

@Composable
internal fun rememberAnimatedPrismColors(
    theme: String,
    animate: Boolean,
    customHue: Int = tv.prism.ui.DEFAULT_CUSTOM_THEME_HUE,
): PrismColors {
    val target = prismColors(theme, customHue)
    val spec = tween<Color>(if (animate) 380 else 0, easing = FastOutSlowInEasing)
    val background by animateColorAsState(target.background, spec, label = "theme bg")
    val panel by animateColorAsState(target.panel, spec, label = "theme panel")
    val foreground by animateColorAsState(target.foreground, spec, label = "theme fg")
    val muted by animateColorAsState(target.muted, spec, label = "theme muted")
    val accent by animateColorAsState(target.accent, spec, label = "theme accent")
    val onAccent by animateColorAsState(target.onAccent, spec, label = "theme onAccent")
    val line by animateColorAsState(target.line, spec, label = "theme line")
    val glow by animateColorAsState(target.glow, spec, label = "theme glow")
    return remember(background, panel, foreground, muted, accent, onAccent, line, glow) {
        PrismColors(background, panel, foreground, muted, accent, onAccent, line, glow)
    }
}

fun prismColors(
    theme: String,
    customHue: Int = tv.prism.ui.DEFAULT_CUSTOM_THEME_HUE,
): PrismColors = when (theme) {
    "porcelain" -> PrismColors(
        background = Color(0xFFF6F3EE),
        panel = Color(0xFFFFFDF9),
        foreground = Color(0xFF241E1B),
        muted = Color(0xFF695F59),
        accent = Color(0xFF96431C),
        onAccent = Color(0xFFFFF8F1),
        line = Color(0x24231303),
        glow = Color(0xFFCEB477),
    )
    "mono" -> PrismColors(
        background = Color(0xFF101112),
        panel = Color(0xFF232325),
        foreground = Color(0xFFFAFAFA),
        muted = Color(0xFFC1C2C5),
        accent = Color(0xFFF3F3F3),
        onAccent = Color(0xFF111111),
        line = Color(0x20FFFFFF),
        glow = Color(0xFF777777),
    )
    "custom" -> {
        val h = tv.prism.ui.normalizeThemeHue(customHue).toFloat()
        PrismColors(
            background = Color.hsl(h, 0.32f, 0.045f),
            panel = Color.hsl(h, 0.28f, 0.10f),
            foreground = Color.hsl(h, 0.18f, 0.94f),
            muted = Color.hsl(h, 0.14f, 0.63f),
            accent = Color.hsl(h, 0.44f, 0.68f),
            onAccent = Color.hsl(h, 0.40f, 0.08f),
            line = Color.hsl(h, 0.24f, 0.20f),
            glow = Color.hsl(h, 0.34f, 0.52f),
        )
    }
    else -> PrismColors(
        background = Color(0xFF151415),
        panel = Color(0xFF262324),
        foreground = Color(0xFFFFF8F0),
        muted = Color(0xFFC8BFBA),
        accent = Color(0xFFEAC18B),
        onAccent = Color(0xFF211915),
        line = Color(0x20FFFFFF),
        glow = Color(0xFFBD863C),
    )
}

/* Cover colours, one palette per URL; concurrent requests share one pending task. */
private object AmbienceCache {
    private val cache = object : LinkedHashMap<String, List<Int>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Int>>?) = size > 24
    }
    private val pending = HashMap<String, Deferred<List<Int>>>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Synchronized fun lookup(url: String): List<Int>? = cache[url]
    @Synchronized private fun store(url: String, colors: List<Int>) { cache[url] = colors }
    suspend fun resolve(url: String, extract: suspend () -> List<Int>): List<Int> {
        lookup(url)?.let { return it }
        val job = synchronized(this) {
            cache[url]?.let { return it }
            pending.getOrPut(url) {
                scope.async(start = CoroutineStart.LAZY) { extract().also { if (it.isNotEmpty()) store(url, it) } }
            }.also { task ->
                task.invokeOnCompletion {
                    synchronized(this@AmbienceCache) { if (pending[url] === task) pending.remove(url) }
                }
            }
        }
        job.start()
        return job.await()
    }
}

/** Typography families: crisp sans-serif for TV body/captions (<= 16.sp); serif reserved for display headlines. */
internal val PrismSansFont: FontFamily = FontFamily.SansSerif
internal val PrismDisplayFont: FontFamily = FontFamily.Serif

/**
 * Calibrates cover-extracted colors so local ambience stays restrained and readable while preserving
 * the room base (`#151415` on dark, `#F6F3EE` on porcelain):
 * - Dark themes: caps HSV saturation (<= 0.38f; <= 0.34f in warm orange/red-brown hues 5..48 deg
 *   so warm covers never turn the stage muddy brown) and value (`0.16f..0.34f`).
 * - Light porcelain theme: caps saturation (<= 0.32f) and lifts value (`0.64f..0.84f`) into an
 *   airy watercolor tint that keeps dark ink high-contrast.
 */
internal fun calibrateAmbienceColor(color: Color, isLight: Boolean): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(color.toArgb(), hsv)
    val hue = hsv[0]
    if (isLight) {
        hsv[1] = hsv[1].coerceAtMost(0.32f)
        hsv[2] = hsv[2].coerceIn(0.64f, 0.84f)
    } else {
        val isWarmBrownHue = hue in 5f..48f
        val maxSat = if (isWarmBrownHue) 0.34f else 0.38f
        val maxVal = if (isWarmBrownHue) 0.32f else 0.34f
        hsv[1] = hsv[1].coerceAtMost(maxSat)
        hsv[2] = hsv[2].coerceIn(0.16f, maxVal)
    }
    return Color(android.graphics.Color.HSVToColor(hsv))
}

@Composable
internal fun rememberAmbience(song: Song?): List<Int> {
    if (LocalAuraVisualTier.current == AuraVisualTier.Lite) return emptyList()
    val c = LocalPrismColors.current
    if (c.isMonoPalette()) return emptyList()
    val context = LocalContext.current.applicationContext
    val candidates = playbackArtworkCandidates(song).filter(::isValidArtworkUrl)
    if (candidates.isEmpty()) return emptyList()
    val cachedInitial = candidates.firstNotNullOfOrNull(AmbienceCache::lookup).orEmpty()
    val raw = produceState(initialValue = cachedInitial, candidates) {
        for (url in candidates) {
            val colors = AmbienceCache.resolve(url) {
                runCatching {
                    val request = ImageRequest.Builder(context)
                        .data(url)
                        .size(96)
                        .allowHardware(false)
                        .build()
                    val bitmap = ((context.imageLoader.execute(request) as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap
                    if (bitmap == null) emptyList() else {
                        val palette = Palette.from(bitmap).generate()
                        listOfNotNull(
                            palette.mutedSwatch?.rgb, palette.vibrantSwatch?.rgb, palette.darkMutedSwatch?.rgb,
                        ).distinct().ifEmpty { listOfNotNull(palette.dominantSwatch?.rgb) }
                    }
                }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())
            }
            if (colors.isNotEmpty()) {
                value = colors
                return@produceState
            }
        }
        value = emptyList()
    }.value
    return remember(raw, c.isLight) {
        raw.map { calibrateAmbienceColor(Color(it), c.isLight).toArgb() }
    }
}

val LocalPrismColors = compositionLocalOf { prismColors("gold") }
val LocalAuraMotion = staticCompositionLocalOf { true }
/** Read via lambda so key-repeat start/stop doesn't recompose unfocused cards and rows. */
internal val LocalMarqueeSuspended = staticCompositionLocalOf<() -> Boolean> { { false } }
/** Read in the focus layer so list motion doesn't invalidate the card composition. */
internal val LocalListScrolling = compositionLocalOf<() -> Boolean> { { false } }

internal val LocalPlaybackActive = staticCompositionLocalOf { false }
internal val LocalPageBodyWidth = compositionLocalOf { 960.dp }
