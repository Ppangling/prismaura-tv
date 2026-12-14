package tv.prism.ui.widgets

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import kotlin.math.abs

/**
 * Curated Room-04 editorial color palette for coverless records, chart posters,
 * and artist backdrops. Kept muted and tonal so typography stays legible in all themes.
 */
internal val Room04EditorialTones: List<Color> = listOf(
    Color(0xFFCD765B), // Terracotta clay
    Color(0xFF5795BD), // Slate azure
    Color(0xFF837CB5), // Dusk violet
    Color(0xFF478580), // Deep teal
    Color(0xFF9C7B56), // Warm ochre
    Color(0xFF7B6378), // Plum mist
    Color(0xFF5E7E66), // Moss sage
    Color(0xFF8F5E62), // Rosewood
)

/**
 * Porcelain-theme dyed-paper swatches for coverless circular artist portraits and
 * light-mode editorial accents. Each pair aligns by index with [Room04EditorialTones].
 */
internal data class PorcelainPaperSwatch(
    val paper: Color,
    val ink: Color,
)

internal val Room04PorcelainPaperSwatches: List<PorcelainPaperSwatch> = listOf(
    PorcelainPaperSwatch(paper = Color(0xFFEEDBD1), ink = Color(0xFF82472F)), // 陶土
    PorcelainPaperSwatch(paper = Color(0xFFDCE8ED), ink = Color(0xFF345D73)), // 雾蓝
    PorcelainPaperSwatch(paper = Color(0xFFE5E1EE), ink = Color(0xFF594D76)), // 灰紫
    PorcelainPaperSwatch(paper = Color(0xFFD9E8E3), ink = Color(0xFF315F59)), // 青瓷
    PorcelainPaperSwatch(paper = Color(0xFFECE3CF), ink = Color(0xFF705630)), // 麦纸
    PorcelainPaperSwatch(paper = Color(0xFFE9DFE5), ink = Color(0xFF65485E)), // 梅灰
    PorcelainPaperSwatch(paper = Color(0xFFDFE8D9), ink = Color(0xFF405E43)), // 苔绿
    PorcelainPaperSwatch(paper = Color(0xFFEEDDDD), ink = Color(0xFF794747)), // 豆沙
)

internal val Room04MonoPorcelainPaperSwatch = PorcelainPaperSwatch(
    paper = Color(0xFFE6E6E8),
    ink = Color(0xFF48484D),
)

internal data class ArtworkMonogramPalette(
    val topColor: Color,
    val bottomColor: Color,
    val inkColor: Color,
    val grooveColor: Color,
    val rimColor: Color,
    val isPorcelainPaper: Boolean,
)

internal fun PrismColors.isAchromaticPalette(): Boolean =
    abs(accent.red - accent.green) < 0.02f &&
        abs(accent.green - accent.blue) < 0.02f &&
        abs(glow.red - glow.green) < 0.02f &&
        abs(glow.green - glow.blue) < 0.02f

internal fun PrismColors.isMonoPalette(): Boolean =
    !isLight && isAchromaticPalette()

internal fun room04ToneIndex(seed: String, size: Int = Room04EditorialTones.size): Int =
    ((seed.hashCode() % size) + size) % size

internal fun resolveRoom04Tone(seed: String, colors: PrismColors): Color {
    if (colors.isMonoPalette()) return Color(0xFF58585C)
    return Room04EditorialTones[room04ToneIndex(seed, Room04EditorialTones.size)]
}

internal fun resolveToneForTheme(tone: Color, colors: PrismColors): Color =
    if (colors.isMonoPalette()) Color(0xFF5A5A5E) else tone

internal fun resolvePorcelainPaperSwatch(seed: String, colors: PrismColors): PorcelainPaperSwatch {
    if (colors.isMonoPalette() || colors.isAchromaticPalette()) return Room04MonoPorcelainPaperSwatch
    return Room04PorcelainPaperSwatches[room04ToneIndex(seed, Room04PorcelainPaperSwatches.size)]
}

internal fun resolvePorcelainInkForAccent(
    seed: String,
    accent: Color,
    colors: PrismColors,
): Color {
    if (colors.isMonoPalette() || colors.isAchromaticPalette()) return Room04MonoPorcelainPaperSwatch.ink
    val idx = Room04EditorialTones.indexOf(accent)
    if (idx in Room04PorcelainPaperSwatches.indices) {
        return Room04PorcelainPaperSwatches[idx].ink
    }
    return lerp(accent, Color(0xFF1F1A17), 0.42f)
}

internal fun isAsciiLatinInitial(initial: String): Boolean {
    if (initial.isEmpty()) return false
    val ch = initial[0]
    return (ch in 'A'..'Z') || (ch in 'a'..'z')
}

internal fun resolveArtworkMonogramPalette(
    title: String,
    colors: PrismColors,
    circular: Boolean,
): ArtworkMonogramPalette {
    if (circular && colors.isLight) {
        val swatch = resolvePorcelainPaperSwatch(title, colors)
        return ArtworkMonogramPalette(
            topColor = lerp(swatch.paper, Color.White, 0.20f),
            bottomColor = lerp(swatch.paper, swatch.ink, 0.05f),
            inkColor = swatch.ink,
            grooveColor = swatch.ink.copy(alpha = 0.06f),
            rimColor = swatch.ink.copy(alpha = 0.14f),
            isPorcelainPaper = true,
        )
    }

    val tone = resolveRoom04Tone(title, colors)
    if (colors.isLight) {
        val top = lerp(tone, Color(0xFF1F2028), 0.06f)
        val bottom = lerp(tone, Color(0xFF1F2028), 0.18f)
        val midLuminance = lerp(top, bottom, 0.5f).luminance()
        val useDarkInk = midLuminance > 0.48f
        return ArtworkMonogramPalette(
            topColor = top,
            bottomColor = bottom,
            inkColor = if (useDarkInk) Color(0xFF1C1917).copy(alpha = 0.88f) else Color.White.copy(alpha = 0.94f),
            grooveColor = if (useDarkInk) Color(0xFF1C1917).copy(alpha = 0.08f) else Color.White.copy(alpha = 0.13f),
            rimColor = Color(0xFF1C1917).copy(alpha = 0.08f),
            isPorcelainPaper = false,
        )
    }

    val top = lerp(tone, Color(0xFF1A1B22), 0.24f)
    val bottom = lerp(tone, Color(0xFF0E0F14), 0.58f)
    return ArtworkMonogramPalette(
        topColor = top,
        bottomColor = bottom,
        inkColor = Color.White.copy(alpha = 0.90f),
        grooveColor = Color.White.copy(alpha = if (circular) 0.12f else 0.14f),
        rimColor = colors.line,
        isPorcelainPaper = false,
    )
}

internal val TurntableBannerDarkColors = PrismColors(
    background = Color(0xFF241D18),
    panel = Color(0xFF30261F),
    foreground = Color(0xFFFBF9F7),
    muted = Color(0xFFD8CFC5),
    accent = Color(0xFFFCE7C9),
    onAccent = Color(0xFF211815),
    line = Color(0x26FFFFFF),
    glow = Color(0xFFBD863C),
)

internal val TurntableBannerMonoColors = PrismColors(
    background = Color(0xFF151517),
    panel = Color(0xFF222226),
    foreground = Color(0xFFFFFFFF),
    muted = Color(0xFFC2C2C6),
    accent = Color(0xFFFFFFFF),
    onAccent = Color(0xFF111111),
    line = Color(0x22FFFFFF),
    glow = Color(0xFF777777),
)
