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
import androidx.compose.ui.platform.LocalContext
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
            lowRam || lowHeap || Build.VERSION.SDK_INT < 26 -> AuraVisualTier.Lite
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
    val lift: Color get() = if (isLight) Color(0x0B110908) else Color(0x0FFFFFFF)
    val danger: Color = if (panel.luminance() > .5f) Color(0xFF9B3C30) else Color(0xFFE3A098)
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
        background = Color(0xFFF6F4EF),
        panel = Color(0xFFECE8E0),
        foreground = Color(0xFF201F23),
        muted = Color(0xFF5D5A5A),
        accent = Color(0xFF8F451F),
        onAccent = Color(0xFFFFFFFF),
        line = Color(0x20141311),
        glow = Color(0xFFCEB477),
    )
    "mono" -> PrismColors(
        background = Color(0xFF070707),
        panel = Color(0xFF161616),
        foreground = Color(0xFFFFFFFF),
        muted = Color(0xFFBEBEBE),
        accent = Color(0xFFFFFFFF),
        onAccent = Color(0xFF111111),
        line = Color(0x1AFFFFFF),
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
        background = Color(0xFF101014),
        panel = Color(0xFF1A1A20),
        foreground = Color(0xFFFBF9F7),
        muted = Color(0xFFBCB9BF),
        accent = Color(0xFFFFDFA9),
        onAccent = Color(0xFF17120B),
        line = Color(0x17FFFFFF),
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

@Composable
internal fun rememberAmbience(song: Song?): List<Int> {
    if (LocalAuraVisualTier.current == AuraVisualTier.Lite) return emptyList()
    val context = LocalContext.current.applicationContext
    val artwork = song?.artwork.orEmpty()
    return produceState(initialValue = AmbienceCache.lookup(artwork).orEmpty(), artwork) {
        if (!artwork.startsWith("http")) return@produceState
        value = AmbienceCache.resolve(artwork) {
            runCatching {
                val request = ImageRequest.Builder(context)
                    .data(artwork)
                    .size(96)
                    .allowHardware(false)
                    .build()
                val bitmap = ((context.imageLoader.execute(request) as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap
                if (bitmap == null) emptyList() else {
                    val palette = Palette.from(bitmap).generate()
                    listOfNotNull(
                        palette.vibrantSwatch?.rgb, palette.mutedSwatch?.rgb, palette.darkMutedSwatch?.rgb,
                    ).ifEmpty { listOfNotNull(palette.dominantSwatch?.rgb) }
                }
            }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())
        }
    }.value
}

val LocalPrismColors = compositionLocalOf { prismColors("gold") }
val LocalAuraMotion = staticCompositionLocalOf { true }
/** Read via lambda so key-repeat start/stop doesn't recompose unfocused cards and rows. */
internal val LocalMarqueeSuspended = staticCompositionLocalOf<() -> Boolean> { { false } }
/** Read in the focus layer so list motion doesn't invalidate the card composition. */
internal val LocalListScrolling = compositionLocalOf<() -> Boolean> { { false } }

internal val LocalPlaybackActive = staticCompositionLocalOf { false }
internal val LocalPageBodyWidth = compositionLocalOf { 960.dp }
