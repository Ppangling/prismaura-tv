package tv.prism.ui.widgets

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import tv.prism.ui.currentPrismViewport

/**
 * Shared pure-Canvas vinyl disc renderer used by [VinylSleeveDeck], [VinylTurntableBanner],
 * [VinylChartPoster], and [EditorialEmptyCanvas].
 */
private fun DrawScope.drawVinylDisc(
    center: Offset,
    radius: Float,
    labelColor: Color,
    lite: Boolean,
    drawDropShadow: Boolean = true,
    grooveAlphaScale: Float = 1f,
) {
    if (radius <= 2f) return
    if (drawDropShadow && !lite) {
        drawCircle(
            brush = Brush.radialGradient(
                0f to Color.Black.copy(alpha = 0.42f),
                0.76f to Color.Black.copy(alpha = 0.24f),
                1f to Color.Transparent,
                center = center.copy(y = center.y + radius * 0.04f),
                radius = radius * 1.12f,
            ),
            radius = radius * 1.12f,
            center = center.copy(y = center.y + radius * 0.04f),
        )
    }

    // Anisotropic glossy black vinyl platter body
    val bodyBrush = if (lite) {
        Brush.radialGradient(
            0f to Color(0xFF232327),
            0.85f to Color(0xFF121215),
            1f to Color(0xFF0A0A0D),
            center = center,
            radius = radius,
        )
    } else {
        Brush.sweepGradient(
            colorStops = arrayOf(
                0.00f to Color(0xFF14151A),
                0.11f to Color(0xFF4C4C50),
                0.18f to Color(0xFF131418),
                0.34f to Color(0xFF1B1C20),
                0.42f to Color(0xFF5A5758),
                0.49f to Color(0xFF111216),
                0.68f to Color(0xFF15161B),
                0.86f to Color(0xFF3B3A3E),
                1.00f to Color(0xFF14151A),
            ),
            center = center,
        )
    }
    drawCircle(brush = bodyBrush, radius = radius, center = center)

    // Subtle radial depth vignette over the sheen
    if (!lite) {
        drawCircle(
            brush = Brush.radialGradient(
                0.32f to Color.Black.copy(alpha = 0.32f),
                0.55f to Color.Transparent,
                0.93f to Color.Black.copy(alpha = 0.28f),
                1.00f to Color.Black.copy(alpha = 0.48f),
                center = center,
                radius = radius,
            ),
            radius = radius,
            center = center,
        )
    }

    // Concentric micro-grooves
    val grooveStart = radius * 0.39f
    val grooveEnd = radius * 0.955f
    val grooveCount = if (lite) 7 else ((radius / 4.2f).toInt()).coerceIn(10, 34)
    val step = (grooveEnd - grooveStart) / grooveCount.coerceAtLeast(1)
    val strokeW = (radius * 0.0055f).coerceIn(0.6f, 1.3f)
    for (i in 0 until grooveCount) {
        val r = grooveStart + i * step
        val isTrackBreak = !lite && (i == grooveCount / 3 || i == (grooveCount * 2) / 3)
        val alpha = (if (isTrackBreak) 0.16f else if (i % 2 == 0) 0.085f else 0.045f) * grooveAlphaScale
        drawCircle(
            color = if (i % 3 == 0) Color.Black.copy(alpha = (alpha * 2.2f).coerceAtMost(0.35f)) else Color.White.copy(alpha = alpha),
            radius = r,
            center = center,
            style = Stroke(width = if (isTrackBreak) strokeW * 1.6f else strokeW),
        )
    }

    // Crisp outer vinyl rim highlight
    drawCircle(
        color = Color.White.copy(alpha = 0.22f),
        radius = radius - strokeW * 0.5f,
        center = center,
        style = Stroke(width = (strokeW * 1.1f).coerceAtLeast(0.8f)),
    )

    // Lead-out dead wax ring
    val labelRadius = radius * 0.33f
    drawCircle(
        color = Color(0xFF101014),
        radius = labelRadius * 1.07f,
        center = center,
    )

    // Colored center record label
    drawCircle(
        brush = Brush.radialGradient(
            0f to lerp(labelColor, Color.White, 0.14f),
            0.72f to labelColor,
            1f to lerp(labelColor, Color.Black, 0.28f),
            center = center.copy(x = center.x - labelRadius * 0.16f, y = center.y - labelRadius * 0.16f),
            radius = labelRadius * 1.35f,
        ),
        radius = labelRadius,
        center = center,
    )
    // Inner decorative hairline on the label
    drawCircle(
        color = Color.Black.copy(alpha = 0.22f),
        radius = labelRadius * 0.84f,
        center = center,
        style = Stroke(width = (radius * 0.0045f).coerceIn(0.6f, 1.1f)),
    )
    drawCircle(
        color = Color.White.copy(alpha = 0.24f),
        radius = labelRadius * 0.42f,
        center = center,
        style = Stroke(width = (radius * 0.0045f).coerceIn(0.6f, 1.1f)),
    )

    // Center spindle rim & hole
    drawCircle(
        color = Color(0xFFD5B07B).copy(alpha = 0.78f),
        radius = (radius * 0.056f).coerceAtLeast(2.2f),
        center = center,
    )
    drawCircle(
        color = Color(0xFF141418),
        radius = (radius * 0.040f).coerceAtLeast(1.5f),
        center = center,
    )
}

/**
 * Pure-Canvas metallic tonearm + angled headshell rendered over a turntable platter.
 */
private fun DrawScope.drawTonearm(
    pivot: Offset,
    tip: Offset,
    armThickness: Float,
    warmAccent: Color,
    lite: Boolean,
) {
    val dx = tip.x - pivot.x
    val dy = tip.y - pivot.y
    val angleRad = kotlin.math.atan2(dy.toDouble(), dx.toDouble())
    val angleDeg = (angleRad * 180.0 / PI).toFloat()

    // Soft cast shadow under tonearm
    if (!lite) {
        val shadowShift = Offset(armThickness * 0.65f, armThickness * 1.05f)
        drawLine(
            color = Color.Black.copy(alpha = 0.36f),
            start = pivot + shadowShift,
            end = tip + shadowShift,
            strokeWidth = armThickness * 1.25f,
            cap = StrokeCap.Round,
        )
    }

    // Pivot collar ring (visible when pivot falls inside bounds)
    drawCircle(
        color = Color(0xFF282524),
        radius = armThickness * 2.1f,
        center = pivot,
    )
    drawCircle(
        color = Color(0xFFD6C8B4).copy(alpha = 0.55f),
        radius = armThickness * 1.45f,
        center = pivot,
        style = Stroke(width = armThickness * 0.3f),
    )

    // Brushed metallic arm tube
    val normal = Offset((-sin(angleRad)).toFloat(), cos(angleRad).toFloat())
    val tubeBrush = Brush.linearGradient(
        colors = listOf(Color(0xFF5D5750), Color(0xFFF3EAE0), Color(0xFFA79C8F), Color(0xFF3D3833)),
        start = pivot + normal * (armThickness * 0.6f),
        end = pivot - normal * (armThickness * 0.6f),
    )
    drawLine(
        brush = tubeBrush,
        start = pivot,
        end = tip,
        strokeWidth = armThickness,
        cap = StrokeCap.Round,
    )

    // Headshell & cartridge assembly rotated along arm direction
    val shellLen = armThickness * 4.4f
    val shellW = armThickness * 2.15f
    rotate(degrees = angleDeg + 10f, pivot = tip) {
        // Collar sleeve
        drawRoundRect(
            color = Color(0xFF8C8277),
            topLeft = Offset(tip.x - armThickness * 1.2f, tip.y - armThickness * 0.72f),
            size = Size(armThickness * 1.6f, armThickness * 1.44f),
            cornerRadius = CornerRadius(armThickness * 0.35f),
        )
        // Matte black headshell body
        drawRoundRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color(0xFF2F2F34), Color(0xFF151519), Color(0xFF0C0C0F)),
                startY = tip.y - shellW / 2f,
                endY = tip.y + shellW / 2f,
            ),
            topLeft = Offset(tip.x - armThickness * 0.2f, tip.y - shellW / 2f),
            size = Size(shellLen, shellW),
            cornerRadius = CornerRadius(armThickness * 0.55f),
        )
        drawRoundRect(
            color = Color.White.copy(alpha = 0.22f),
            topLeft = Offset(tip.x - armThickness * 0.2f, tip.y - shellW / 2f),
            size = Size(shellLen, shellW),
            cornerRadius = CornerRadius(armThickness * 0.55f),
            style = Stroke(width = (armThickness * 0.14f).coerceAtLeast(0.8f)),
        )
        // Cartridge accent nose & mounting screws
        drawCircle(
            color = warmAccent,
            radius = armThickness * 0.36f,
            center = Offset(tip.x + shellLen * 0.90f, tip.y),
        )
        drawCircle(
            color = Color(0xFFDCD6CC),
            radius = armThickness * 0.22f,
            center = Offset(tip.x + shellLen * 0.58f, tip.y - shellW * 0.24f),
        )
        drawCircle(
            color = Color(0xFFDCD6CC),
            radius = armThickness * 0.22f,
            center = Offset(tip.x + shellLen * 0.58f, tip.y + shellW * 0.24f),
        )
        // Finger lift wire
        val liftPath = Path().apply {
            moveTo(tip.x + shellLen * 0.45f, tip.y + shellW * 0.48f)
            lineTo(tip.x + shellLen * 0.72f, tip.y + shellW * 1.02f)
            lineTo(tip.x + shellLen * 0.98f, tip.y + shellW * 0.95f)
        }
        drawPath(
            path = liftPath,
            color = Color(0xFFB8AEA2),
            style = Stroke(width = (armThickness * 0.22f).coerceAtLeast(1f), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/**
 * Room-04 Square record sleeve on the left with a finely grooved vinyl disc peeking out to the right.
 * Used by Home "唱片" mode and Album Detail hero. Pure Compose Canvas, zero external images.
 */
@Composable
fun VinylSleeveDeck(
    title: String,
    artwork: String,
    accentHue: Color,
    modifier: Modifier = Modifier,
    sampleSize: Int? = 512,
) {
    val c = LocalPrismColors.current
    val lite = LocalAuraVisualTier.current == AuraVisualTier.Lite
    val resolvedLabel = remember(accentHue, c) { resolveToneForTheme(accentHue, c) }
    val sleeveShape = RoundedCornerShape(8.dp)

    Box(modifier) {
        // Right-peeking vinyl record rendered behind the square sleeve
        Canvas(Modifier.fillMaxSize()) {
            val sleeveSide = min(size.height, size.width * 0.70f)
            val discRadius = sleeveSide * 0.468f
            val discCenterX = (size.width - discRadius - 2.dp.toPx())
                .coerceAtLeast(sleeveSide * 0.56f)
                .coerceAtMost(sleeveSide + discRadius * 0.14f)
            val discCenter = Offset(discCenterX, size.height * 0.5f)
            drawVinylDisc(
                center = discCenter,
                radius = discRadius,
                labelColor = resolvedLabel,
                lite = lite,
                drawDropShadow = true,
            )
            // Soft cast shadow dropped by the front cardboard sleeve onto the vinyl disc
            if (!lite) {
                val shadowW = (sleeveSide * 0.12f).coerceAtLeast(10f)
                drawRect(
                    brush = Brush.horizontalGradient(
                        0f to Color.Black.copy(alpha = 0.46f),
                        0.45f to Color.Black.copy(alpha = 0.16f),
                        1f to Color.Transparent,
                        startX = sleeveSide - 2f,
                        endX = sleeveSide + shadowW,
                    ),
                    topLeft = Offset(sleeveSide - 2f, (size.height - sleeveSide) * 0.5f + 2f),
                    size = Size(shadowW, sleeveSide - 4f),
                )
            }
        }

        // Front square sleeve artwork with subtle cardboard spine crease & inner edge sheen
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .fillMaxHeight()
                .aspectRatio(1f)
                .clip(sleeveShape),
        ) {
            MusicArtwork(
                title = title,
                artwork = artwork,
                modifier = Modifier.fillMaxSize(),
                sampleSize = sampleSize,
                contentDescription = "${title}唱片封面",
            )
            if (!lite) {
                Canvas(Modifier.fillMaxSize()) {
                    // Cardboard spine crease along the left 4% edge (matching Room-04 record.css)
                    drawRect(
                        brush = Brush.horizontalGradient(
                            0.00f to Color.White.copy(alpha = 0.22f),
                            0.014f to Color.Transparent,
                            0.025f to Color.Black.copy(alpha = 0.24f),
                            0.036f to Color.White.copy(alpha = 0.14f),
                            0.055f to Color.Transparent,
                        ),
                    )
                    val rim = 1.dp.toPx()
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.18f),
                        topLeft = Offset(rim / 2f, rim / 2f),
                        size = Size(size.width - rim, size.height - rim),
                        cornerRadius = CornerRadius(8.dp.toPx()),
                        style = Stroke(width = rim),
                    )
                }
            }
        }
    }
}

/**
 * Room-04 Studio material header banner used by Settings categories (音源管理, 更新与订阅, 云端账号).
 * Features a dark warm/slate studio backdrop, pure-Canvas vinyl turntable + tonearm on the right,
 * left gradient scrim, bold title/subtitle, and an actions slot.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VinylTurntableBanner(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    warmVinyl: Boolean = true,
    photoUrl: String? = null,
    actionSpacing: Dp = 7.dp,
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    val lite = LocalAuraVisualTier.current == AuraVisualTier.Lite
    val isMono = c.isMonoPalette()
    val viewport = currentPrismViewport()
    val compact = viewport.isCompactWidth || viewport.isShortHeight
    val hasActions = actions != null
    val shape = RoundedCornerShape(18.dp)

    val baseDark = when {
        isMono -> Color(0xFF17171A)
        warmVinyl -> Color(0xFF2E231B)
        else -> Color(0xFF1F222A)
    }
    val plinthRight = when {
        isMono -> Color(0xFF28282C)
        warmVinyl -> Color(0xFF4A3729)
        else -> Color(0xFF2F3542)
    }
    val labelTint = when {
        isMono -> Color(0xFF66666A)
        warmVinyl -> Color(0xFFC84D20)
        else -> Color(0xFF4B7394)
    }
    val validPhoto = photoUrl?.trim()?.takeIf(::isValidArtworkUrl)
    val bannerColors = when {
        isMono -> TurntableBannerMonoColors
        c.isLight -> TurntableBannerDarkColors
        else -> c
    }

    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = if (compact) 70.dp else 80.dp)
            .clip(shape)
            .background(baseDark),
    ) {
        // Right-side tactile turntable canvas (or optional photo)
        if (validPhoto != null) {
            AsyncImage(
                model = coverRequest(validPhoto, sampleSize = 720),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
        } else {
            Canvas(Modifier.matchParentSize()) {
                // Subtle warm walnut / anodized aluminum plinth wash on the right
                drawRect(
                    brush = Brush.horizontalGradient(
                        0.0f to baseDark,
                        0.45f to lerp(baseDark, plinthRight, 0.55f),
                        1.0f to plinthRight,
                    ),
                )
                val discCenter = Offset(size.width * 0.72f, size.height * 0.54f)
                val discRadius = (size.height * 0.88f).coerceAtLeast(size.width * 0.24f)

                // Outer metallic turntable platter lip
                drawCircle(
                    color = Color.White.copy(alpha = 0.14f),
                    radius = discRadius * 1.045f,
                    center = discCenter,
                    style = Stroke(width = (size.height * 0.022f).coerceIn(1.5f, 4f)),
                )
                drawVinylDisc(
                    center = discCenter,
                    radius = discRadius,
                    labelColor = labelTint,
                    lite = lite,
                    drawDropShadow = true,
                    grooveAlphaScale = 1.15f,
                )
                // Tonearm sweeping from top-right onto the record grooves
                drawTonearm(
                    pivot = Offset(size.width * 0.91f, -size.height * 0.08f),
                    tip = Offset(size.width * 0.815f, size.height * 0.56f),
                    armThickness = (size.height * 0.052f).coerceIn(4.5f, 9.5f),
                    warmAccent = if (isMono) Color(0xFFB4B4B8) else Color(0xFFD55A2A),
                    lite = lite,
                )
            }
        }

        // Left-to-right editorial dark gradient scrim guaranteeing crisp foreground legibility
        Box(
            Modifier
                .matchParentSize()
                .background(
                    Brush.horizontalGradient(
                        0.00f to baseDark,
                        0.32f to baseDark.copy(alpha = 0.94f),
                        (if (hasActions) 0.62f else 0.54f) to baseDark.copy(alpha = if (hasActions) 0.72f else 0.62f),
                        (if (hasActions) 0.88f else 0.82f) to Color.Transparent,
                    ),
                ),
        )

        // Subtle inner rim highlight
        Box(
            Modifier
                .matchParentSize()
                .drawBehind {
                    val stroke = 1.dp.toPx()
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.10f),
                        topLeft = Offset(stroke / 2f, stroke / 2f),
                        size = Size(size.width - stroke, size.height - stroke),
                        cornerRadius = CornerRadius(18.dp.toPx()),
                        style = Stroke(stroke),
                    )
                },
        )

        // Left copy + wrapping actions slot (widened when multi-action toolbar is present so
        // 5 compact buttons fit cleanly on TV 960dp and wrap gracefully on narrower viewports)
        val contentFraction = when {
            compact && hasActions -> 0.94f
            compact -> 0.86f
            hasActions -> 0.78f
            else -> 0.64f
        }
        Column(
            Modifier
                .fillMaxWidth(contentFraction)
                .align(Alignment.CenterStart)
                .padding(
                    start = if (compact) 16.dp else 22.dp,
                    end = if (compact) 16.dp else if (hasActions) 14.dp else 24.dp,
                    top = if (compact) 12.dp else 14.dp,
                    bottom = if (compact) 12.dp else 14.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 6.dp),
        ) {
            Text(
                text = title,
                color = Color.White,
                fontSize = if (compact) 21.sp else 27.sp,
                lineHeight = if (compact) 26.sp else 33.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    color = Color(0xFFEEE2D2).copy(alpha = 0.84f),
                    fontSize = if (compact) 12.5.sp else 13.5.sp,
                    lineHeight = if (compact) 18.sp else 20.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (actions != null) {
                Spacer(Modifier.height(if (compact) 4.dp else 6.dp))
                CompositionLocalProvider(LocalPrismColors provides bannerColors) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(actionSpacing),
                        verticalArrangement = Arrangement.spacedBy(actionSpacing),
                        content = actions,
                    )
                }
            }
        }
    }
}

/**
 * Room-04 Discover chart left poster card.
 * - With valid artwork: full-bleed cover + soft bottom dark vignette + bold white title.
 * - Without artwork (or on error): tonal sleeve + oversized italic serif rank watermark
 *   (e.g. "01") + top-right peeking vinyl disc.
 */
@Composable
fun VinylChartPoster(
    rankLabel: String,
    title: String,
    artwork: String,
    toneColor: Color,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val lite = LocalAuraVisualTier.current == AuraVisualTier.Lite
    val trimmed = artwork.trim()
    val hasArtwork = isValidArtworkUrl(trimmed)
    val source = rememberCoverArtworkSource(trimmed, sampleSize = 360)
    var loaded by remember(trimmed) { mutableStateOf(false) }
    var loadFailed by remember(trimmed) { mutableStateOf(false) }
    val showVinylPoster = !hasArtwork || loadFailed
    val resolvedTone = remember(toneColor, c) { resolveToneForTheme(toneColor, c) }
    val textMeasurer = rememberTextMeasurer(cacheSize = 2)

    Box(modifier.background(lerp(resolvedTone, Color(0xFF14151B), 0.35f))) {
        if (showVinylPoster) {
            Spacer(
                Modifier
                    .matchParentSize()
                    .drawWithCache {
                        val darkTone = lerp(resolvedTone, Color(0xFF0E1016), 0.42f)
                        val bgBrush = Brush.linearGradient(
                            colors = listOf(resolvedTone, darkTone),
                            start = Offset.Zero,
                            end = Offset(size.width * 0.85f, size.height),
                        )
                        val rankText = rankLabel.trim()
                        val rankLayout = if (rankText.isNotEmpty()) {
                            textMeasurer.measure(
                                text = rankText,
                                style = TextStyle(
                                    fontFamily = FontFamily.Serif,
                                    fontStyle = FontStyle.Italic,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = (size.height * 0.56f).coerceIn(28f, 128f).toSp(),
                                    letterSpacing = (-2).sp,
                                ),
                                maxLines = 1,
                            )
                        } else {
                            null
                        }
                        onDrawBehind {
                            drawRect(bgBrush)
                            // Top-right peeking vinyl disc (matches Room-04 discover.css .dxRecord i)
                            val discRadius = (size.width * 0.37f).coerceAtLeast(size.height * 0.34f)
                            val discCenter = Offset(size.width * 0.72f, size.height * 0.22f)
                            drawVinylDisc(
                                center = discCenter,
                                radius = discRadius,
                                labelColor = resolvedTone,
                                lite = lite,
                                drawDropShadow = true,
                            )
                            if (rankLayout != null) {
                                drawText(
                                    textLayoutResult = rankLayout,
                                    color = Color.White.copy(alpha = 0.28f),
                                    topLeft = Offset(size.width * 0.06f, -size.height * 0.04f),
                                )
                            }
                        }
                    },
            )
        } else {
            // Single-stage loading: quiet tonal canvas until the real poster arrives
            if (!loaded) {
                Box(Modifier.matchParentSize().background(lerp(c.panel, resolvedTone, 0.22f)))
            }
            AsyncImage(
                model = coverRequest(
                    url = source.url,
                    sampleSize = 360,
                    placeholderCacheKey = source.placeholderCacheKey,
                    cacheKeyBase = source.cacheIdentityUrl,
                ),
                contentDescription = title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
                onSuccess = {
                    loaded = true
                    loadFailed = false
                },
                onError = {
                    if (!source.fallbackOnError()) {
                        loaded = false
                        loadFailed = true
                    }
                },
            )
        }

        // Bottom dark vignette ensuring white poster title reads crisply on every image/tone
        Box(
            Modifier
                .matchParentSize()
                .background(
                    Brush.verticalGradient(
                        0.0f to Color.Transparent,
                        0.45f to Color(0x44060A12),
                        1.0f to Color(0xE0060B15),
                    ),
                ),
        )

        Text(
            text = title,
            color = Color.White,
            fontSize = 16.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(horizontal = 12.dp, vertical = 11.dp),
        )
    }
}

/**
 * Room-04 Editorial empty-source welcome canvas (no demo library, pure Compose vinyl turntable
 * art on the right, clean typography + action slot on the left).
 */
@Composable
fun EditorialEmptyCanvas(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit,
) {
    val c = LocalPrismColors.current
    val lite = LocalAuraVisualTier.current == AuraVisualTier.Lite
    val isMono = c.isMonoPalette()
    val viewport = currentPrismViewport()
    val compact = viewport.isCompactWidth
    val short = viewport.isShortHeight
    val labelTint = if (isMono) Color(0xFF66666A) else Color(0xFFC84D20)

    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = if (short) 220.dp else if (compact) 340.dp else 360.dp),
    ) {
        // Large atmospheric vinyl turntable & tonearm canvas, feathered into c.background
        Canvas(
            Modifier
                .matchParentSize()
                .then(
                    if (!lite) {
                        Modifier
                            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                            .drawWithContent {
                                drawContent()
                                if (compact) {
                                    drawRect(
                                        brush = Brush.verticalGradient(
                                            0.0f to Color.Transparent,
                                            0.18f to Color.Black,
                                            0.62f to Color.Black,
                                            0.90f to Color.Transparent,
                                        ),
                                        blendMode = BlendMode.DstIn,
                                    )
                                } else {
                                    drawRect(
                                        brush = Brush.horizontalGradient(
                                            0.0f to Color.Transparent,
                                            0.34f to Color.Transparent,
                                            0.66f to Color.Black,
                                            1.0f to Color.Black,
                                        ),
                                        blendMode = BlendMode.DstIn,
                                    )
                                    drawRect(
                                        brush = Brush.verticalGradient(
                                            0.0f to Color.Transparent,
                                            0.20f to Color.Black,
                                            0.76f to Color.Black,
                                            1.0f to Color.Transparent,
                                        ),
                                        blendMode = BlendMode.DstIn,
                                    )
                                }
                            }
                    } else {
                        Modifier
                    },
                ),
        ) {
            val discCenter = if (compact) {
                Offset(size.width * 0.52f, size.height * 0.28f)
            } else {
                Offset(size.width * 0.72f, size.height * 0.48f)
            }
            val discRadius = if (compact) {
                min(size.width * 0.44f, size.height * 0.36f)
            } else {
                min(size.width * 0.34f, size.height * 0.62f)
            }
            // Subtle warm plinth aura behind the record
            drawCircle(
                brush = Brush.radialGradient(
                    0f to c.glow.copy(alpha = if (c.isLight) 0.16f else 0.22f),
                    0.75f to c.glow.copy(alpha = 0.04f),
                    1f to Color.Transparent,
                    center = discCenter,
                    radius = discRadius * 1.45f,
                ),
                radius = discRadius * 1.45f,
                center = discCenter,
            )
            // Platter metallic ring
            drawCircle(
                color = c.foreground.copy(alpha = if (c.isLight) 0.16f else 0.12f),
                radius = discRadius * 1.05f,
                center = discCenter,
                style = Stroke(width = (discRadius * 0.025f).coerceIn(1.5f, 4f)),
            )
            drawVinylDisc(
                center = discCenter,
                radius = discRadius,
                labelColor = labelTint,
                lite = lite,
                drawDropShadow = true,
            )
            val pivot = Offset(discCenter.x + discRadius * 0.92f, discCenter.y - discRadius * 0.88f)
            val tip = Offset(discCenter.x + discRadius * 0.46f, discCenter.y + discRadius * 0.12f)
            drawTonearm(
                pivot = pivot,
                tip = tip,
                armThickness = (discRadius * 0.068f).coerceIn(4.5f, 10f),
                warmAccent = if (isMono) Color(0xFFB4B4B8) else Color(0xFFD55A2A),
                lite = lite,
            )
            if (lite) {
                // Lightweight scrim fallback on Lite devices without offscreen compositing
                drawRect(
                    brush = if (compact) {
                        Brush.verticalGradient(
                            0.0f to Color.Transparent,
                            0.46f to c.background.copy(alpha = 0.72f),
                            0.72f to c.background,
                        )
                    } else {
                        Brush.horizontalGradient(
                            0.0f to c.background,
                            0.48f to c.background.copy(alpha = 0.88f),
                            0.74f to Color.Transparent,
                        )
                    },
                )
            }
        }

        // Foreground editorial title, body, and actions
        Column(
            Modifier
                .align(if (compact) Alignment.BottomStart else Alignment.CenterStart)
                .fillMaxWidth(if (compact) 1f else 0.64f)
                .padding(
                    start = if (compact) 6.dp else 12.dp,
                    end = if (compact) 6.dp else 20.dp,
                    top = if (compact) 156.dp else 18.dp,
                    bottom = if (compact) 12.dp else 18.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(if (short) 8.dp else 12.dp),
        ) {
            Text(
                text = title,
                color = c.foreground,
                fontSize = when {
                    short -> 24.sp
                    compact -> 27.sp
                    else -> 36.sp
                },
                lineHeight = when {
                    short -> 30.sp
                    compact -> 34.sp
                    else -> 44.sp
                },
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.5).sp,
            )
            Text(
                text = body,
                color = c.muted,
                fontSize = if (short) 13.sp else 15.sp,
                lineHeight = if (short) 20.sp else 24.sp,
            )
            Spacer(Modifier.height(if (short) 4.dp else 8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                content = actions,
            )
        }
    }
}

/**
 * Room-04 Artist Detail left atmospheric backdrop.
 * - With valid portrait artwork: full-bleed photo feathered smoothly on all edges into
 *   the room background, with subtle legibility scrims.
 * - Without artwork (or on error):
 *   - Light (Porcelain) theme: organic elliptical radial color mist centered in the upper-middle
 *     of the left column, decaying cleanly to transparent before any edge or 72% height so the
 *     bottom bio/actions rest on pure porcelain paper; restrained same-hue rings and upright CJK
 *     (or italic ASCII Latin) watermark.
 *   - Dark themes: tonal field + concentric record rings + translucent monogram feathered into background.
 */
@Composable
fun ArtistMonogramBackdrop(
    artistName: String,
    artwork: String,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val lite = LocalAuraVisualTier.current == AuraVisualTier.Lite
    val trimmed = artwork.trim()
    val hasArtwork = isValidArtworkUrl(trimmed)
    val source = rememberCoverArtworkSource(trimmed, sampleSize = null)
    var loaded by remember(trimmed) { mutableStateOf(false) }
    var loadFailed by remember(trimmed) { mutableStateOf(false) }
    val showMonogram = !hasArtwork || loadFailed
    val resolvedAccent = remember(accentColor, c) { resolveToneForTheme(accentColor, c) }
    val porcelainInk = remember(artistName, resolvedAccent, c) {
        resolvePorcelainInkForAccent(artistName, resolvedAccent, c)
    }
    val initial = remember(artistName) { artworkMonogramInitial(artistName) }
    val isLatinInitial = remember(initial) { isAsciiLatinInitial(initial) }
    val textMeasurer = rememberTextMeasurer(cacheSize = 2)
    val porcelainMonogram = c.isLight && showMonogram

    val featherModifier = if (!lite && !porcelainMonogram) {
        Modifier
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                // Horizontal fade out on right edge + subtle left softening so light themes never show a hard edge
                drawRect(
                    brush = Brush.horizontalGradient(
                        0.00f to Color.Transparent,
                        (if (c.isLight) 0.10f else 0.06f) to Color.Black,
                        (if (c.isLight) 0.56f else 0.64f) to Color.Black,
                        1.00f to Color.Transparent,
                    ),
                    blendMode = BlendMode.DstIn,
                )
                // Vertical fade out toward bottom edge + subtle top softening
                drawRect(
                    brush = Brush.verticalGradient(
                        0.00f to Color.Transparent,
                        (if (c.isLight) 0.10f else 0.07f) to Color.Black,
                        (if (c.isLight) 0.36f else 0.42f) to Color.Black,
                        (if (c.isLight) 0.80f else 0.93f) to Color.Transparent,
                    ),
                    blendMode = BlendMode.DstIn,
                )
            }
    } else {
        Modifier
    }

    Box(modifier.then(featherModifier)) {
        if (porcelainMonogram) {
            Spacer(
                Modifier
                    .matchParentSize()
                    .drawWithCache {
                        val mistPeak = lerp(c.background, resolvedAccent, 0.24f)
                        val mistCenter = Offset(size.width * 0.46f, size.height * 0.34f)
                        val rx = (size.width * 0.46f).coerceAtLeast(1f)
                        val ry = (size.height * 0.34f).coerceAtLeast(1f)
                        val mistBrush = Brush.radialGradient(
                            0.00f to mistPeak,
                            0.42f to mistPeak.copy(alpha = 0.62f),
                            0.74f to mistPeak.copy(alpha = 0.18f),
                            1.00f to Color.Transparent,
                            center = mistCenter,
                            radius = rx,
                        )
                        val glyphSizePx = min(size.width * 0.46f, size.height * 0.38f).coerceIn(56f, 240f)
                        val monogramLayout = textMeasurer.measure(
                            text = initial,
                            style = TextStyle(
                                fontFamily = if (isLatinInitial) FontFamily.Serif else FontFamily.Default,
                                fontStyle = if (isLatinInitial) FontStyle.Italic else FontStyle.Normal,
                                fontWeight = FontWeight.Medium,
                                fontSize = glyphSizePx.toSp(),
                            ),
                            maxLines = 1,
                        )
                        val glyphOffset = Offset(
                            (mistCenter.x - monogramLayout.size.width / 2f).coerceAtLeast(8f),
                            (mistCenter.y - monogramLayout.size.height / 2f).coerceAtLeast(4f),
                        )
                        val ringCenter = Offset(size.width * 0.46f, size.height * 0.33f)
                        val maxRing = min(size.width * 0.42f, size.height * 0.32f)
                        val ringStart = maxRing * 0.28f
                        val ringStep = if (lite) {
                            (maxRing * 0.16f).coerceAtLeast(8.dp.toPx())
                        } else {
                            (maxRing * 0.09f).coerceIn(5.5.dp.toPx(), 11.dp.toPx())
                        }
                        val ringStroke = 0.75.dp.toPx()
                        val bottomCleanBrush = Brush.verticalGradient(
                            0.58f to Color.Transparent,
                            0.72f to c.background,
                            1.00f to c.background,
                        )

                        onDrawBehind {
                            // Elliptical radial mist inscribed inside [0, 0.92W] x [0, 0.68H] so
                            // all four edges melt organically into #F6F4EF with zero rectangular rim.
                            withTransform({
                                scale(scaleX = 1f, scaleY = ry / rx, pivot = mistCenter)
                            }) {
                                drawCircle(
                                    brush = mistBrush,
                                    radius = rx,
                                    center = mistCenter,
                                )
                            }
                            if (maxRing > ringStart + ringStep) {
                                val span = (maxRing - ringStart).coerceAtLeast(1f)
                                var r = ringStart
                                while (r < maxRing) {
                                    val progress = ((r - ringStart) / span).coerceIn(0f, 1f)
                                    val ringAlpha = (0.085f * (1f - progress * 0.78f)).coerceAtLeast(0.015f)
                                    drawCircle(
                                        color = porcelainInk.copy(alpha = ringAlpha),
                                        radius = r,
                                        center = ringCenter,
                                        style = Stroke(width = ringStroke),
                                    )
                                    r += ringStep
                                }
                            }
                            drawText(
                                textLayoutResult = monogramLayout,
                                color = porcelainInk.copy(alpha = 0.11f),
                                topLeft = glyphOffset,
                            )
                            // Guarantee bottom bio + action strip (>= 72% height) stays pure porcelain
                            drawRect(bottomCleanBrush)
                        }
                    },
            )
        } else if (showMonogram) {
            Spacer(
                Modifier
                    .matchParentSize()
                    .drawWithCache {
                        val fieldBrush = Brush.radialGradient(
                            0.0f to lerp(resolvedAccent, Color.White, 0.04f),
                            0.72f to lerp(resolvedAccent, Color(0xFF15151C), 0.38f),
                            1.0f to lerp(resolvedAccent, c.background, 0.58f),
                            center = Offset(size.width * 0.42f, size.height * 0.46f),
                            radius = size.maxDimension * 0.92f,
                        )
                        val glyphSizePx = (size.minDimension * 0.60f).coerceIn(64f, 320f)
                        val monogramLayout = textMeasurer.measure(
                            text = initial,
                            style = TextStyle(
                                fontFamily = if (isLatinInitial) FontFamily.Serif else FontFamily.Default,
                                fontStyle = if (isLatinInitial) FontStyle.Italic else FontStyle.Normal,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = glyphSizePx.toSp(),
                            ),
                            maxLines = 1,
                        )
                        val glyphOffset = Offset(
                            (size.width * 0.46f - monogramLayout.size.width / 2f).coerceAtLeast(8f),
                            (size.height * 0.42f - monogramLayout.size.height / 2f).coerceAtLeast(4f),
                        )
                        val ringCenter = Offset(size.width * 0.48f, size.height * 0.60f)
                        val ringStep = (size.minDimension * 0.028f).coerceIn(5.dp.toPx(), 12.dp.toPx())
                        val maxRing = size.maxDimension * 0.95f
                        val ringStroke = 0.85.dp.toPx()

                        onDrawBehind {
                            drawRect(fieldBrush)
                            var r = ringStep
                            while (r < maxRing) {
                                drawCircle(
                                    color = Color.White.copy(alpha = 0.085f),
                                    radius = r,
                                    center = ringCenter,
                                    style = Stroke(width = ringStroke),
                                )
                                r += ringStep
                            }
                            drawText(
                                textLayoutResult = monogramLayout,
                                color = Color.White.copy(alpha = 0.36f),
                                topLeft = glyphOffset,
                            )
                        }
                    },
            )
        } else {
            if (!loaded) {
                Box(Modifier.matchParentSize().background(lerp(c.panel, resolvedAccent, 0.18f)))
            }
            AsyncImage(
                model = coverRequest(
                    url = source.url,
                    sampleSize = null,
                    placeholderCacheKey = source.placeholderCacheKey,
                    cacheKeyBase = source.cacheIdentityUrl,
                ),
                contentDescription = artistName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
                onSuccess = {
                    loaded = true
                    loadFailed = false
                },
                onError = {
                    if (!source.fallbackOnError()) {
                        loaded = false
                        loadFailed = true
                    }
                },
            )
            // Subtle top & bottom dark scrim over photo for header/title legibility
            Box(
                Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            0.00f to Color(0x88060608),
                            0.22f to Color.Transparent,
                            0.58f to Color.Transparent,
                            1.00f to Color(0x9E080812),
                        ),
                    ),
            )
        }

        if (lite && !porcelainMonogram) {
            // Lite fallback feathering on all 4 edges (top/left/right/bottom) without offscreen buffer
            Box(
                Modifier
                    .matchParentSize()
                    .background(
                        Brush.horizontalGradient(
                            0.00f to c.background,
                            0.12f to Color.Transparent,
                            0.58f to Color.Transparent,
                            1.00f to c.background,
                        ),
                    ),
            )
            Box(
                Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            0.00f to c.background,
                            0.14f to Color.Transparent,
                            (if (c.isLight) 0.44f else 0.50f) to Color.Transparent,
                            (if (c.isLight) 0.72f else 1.00f) to c.background,
                        ),
                    ),
            )
        }
    }
}
