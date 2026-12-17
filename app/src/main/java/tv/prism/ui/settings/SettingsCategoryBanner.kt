package tv.prism.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.R
import tv.prism.ui.currentPrismViewport
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.VinylTurntableBanner
import tv.prism.ui.widgets.isMonoPalette

/**
 * Editorial Room-04/05 studio header for Settings categories.
 *
 * - When [brandVinylHero] is true (Sources management): renders the Room-05 brand vinyl turntable
 *   photograph (`home_empty_vinyl`) with warm walnut studio scrim, optional emphasized numeric
 *   [countHighlight] headline (e.g. `57 个音源`), and action pills (`+ 添加`, `⇅ 排序`, `🔍 查找`).
 * - Otherwise renders [VinylTurntableBanner] with slate/warm vinyl ambience, collapsing subtitle
 *   copy on short car viewports (`viewport.isShortHeight`).
 * - When [compactEditorialFallback] is true on narrow/stacked viewports (e.g. split-screen Appearance
 *   cards), renders a restrained editorial title bar instead of a tall banner so interactive cards
 *   remain immediately visible.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsCategoryBanner(
    title: String,
    subtitle: String = "",
    modifier: Modifier = Modifier,
    warmVinyl: Boolean = false,
    brandVinylHero: Boolean = false,
    countHighlight: String? = null,
    hideSubtitleOnShort: Boolean = false,
    compactEditorialFallback: Boolean = false,
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    val viewport = currentPrismViewport()
    val effectiveSubtitle = if (hideSubtitleOnShort && viewport.isShortHeight) "" else subtitle

    if (compactEditorialFallback) {
        Column(
            modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = if (countHighlight != null) "$countHighlight $title" else title,
                color = c.foreground,
                fontSize = 20.sp,
                lineHeight = 25.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (effectiveSubtitle.isNotBlank()) {
                Text(
                    text = effectiveSubtitle,
                    color = c.muted,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                Modifier
                    .padding(top = 6.dp)
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(c.line),
            )
        }
        return
    }

    if (brandVinylHero) {
        BrandVinylStudioBanner(
            title = title,
            countHighlight = countHighlight,
            subtitle = effectiveSubtitle,
            modifier = modifier,
            actions = actions,
        )
        return
    }

    val bannerMinHeight = when {
        viewport.isShortHeight && actions == null -> 70.dp
        viewport.isShortHeight -> 94.dp
        actions == null && viewport.isCompactWidth -> 88.dp
        actions == null -> 104.dp
        else -> 136.dp
    }

    VinylTurntableBanner(
        title = title,
        subtitle = effectiveSubtitle,
        modifier = modifier.heightIn(min = bannerMinHeight),
        warmVinyl = warmVinyl,
        actionSpacing = 8.dp,
        actions = actions,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BrandVinylStudioBanner(
    title: String,
    countHighlight: String?,
    subtitle: String,
    modifier: Modifier = Modifier,
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    val isMono = c.isMonoPalette()
    val viewport = currentPrismViewport()
    val compactWidth = viewport.isCompactWidth
    val shortHeight = viewport.isShortHeight
    val shape = RoundedCornerShape(if (compactWidth) 16.dp else 14.dp)
    val minBannerHeight = when {
        shortHeight -> 54.dp
        compactWidth -> 148.dp
        else -> 148.dp
    }
    val baseColor = if (isMono) Color(0xFF17171A) else Color(0xFF34291F)
    val monoFilter = remember(isMono) {
        if (isMono) ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) else null
    }
    val scrimLeft = if (isMono) Color(0xFF151518) else Color(0xFF251F1D)
    val scrimMid = if (isMono) Color(0xFF1D1D21) else Color(0xFF36281F)
    val scrimSoft = if (isMono) Color(0xBA1E1E22) else Color(0xBA382A21)

    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = minBannerHeight)
            .clip(shape)
            .background(baseColor),
    ) {
        Box(
            Modifier
                .matchParentSize()
                .align(Alignment.CenterEnd),
            contentAlignment = Alignment.CenterEnd,
        ) {
            Image(
                painter = painterResource(R.drawable.home_empty_vinyl),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alignment = if (compactWidth) Alignment.Center else BiasAlignment(0f, 0.22f),
                colorFilter = monoFilter,
                modifier = Modifier
                    .fillMaxWidth(if (compactWidth) 0.78f else 0.70f)
                    .fillMaxHeight(),
            )
        }
        Box(
            Modifier
                .matchParentSize()
                .background(
                    Brush.horizontalGradient(
                        0.03f to scrimLeft,
                        (if (compactWidth) 0.24f else 0.31f) to scrimMid,
                        (if (compactWidth) 0.44f else 0.42f) to scrimSoft,
                        (if (compactWidth) 0.88f else 0.66f) to Color.Transparent,
                    ),
                ),
        )
        if (compactWidth) {
            Box(
                Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            0.18f to Color.Transparent,
                            1.0f to Color(0xAE060609),
                        ),
                    ),
            )
        }
        Box(
            Modifier
                .matchParentSize()
                .drawBehind {
                    val stroke = 1.dp.toPx()
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.09f),
                        topLeft = Offset(stroke / 2f, stroke / 2f),
                        size = Size(size.width - stroke, size.height - stroke),
                        cornerRadius = CornerRadius((if (compactWidth) 16.dp else 14.dp).toPx()),
                        style = Stroke(stroke),
                    )
                },
        )
        if (shortHeight) {
            FlowRow(
                Modifier
                    .fillMaxWidth()
                    .align(Alignment.CenterStart)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (countHighlight != null) {
                    Text(
                        text = buildAnnotatedString {
                            withStyle(
                                SpanStyle(
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = (-0.4).sp,
                                ),
                            ) {
                                append(countHighlight)
                            }
                            append(" ")
                            withStyle(
                                SpanStyle(
                                    fontSize = 15.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            ) {
                                append(title)
                            }
                        },
                        color = Color.White,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        lineHeight = 22.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Text(
                        text = title,
                        color = Color.White,
                        fontSize = 16.sp,
                        lineHeight = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (actions != null) {
                    actions()
                }
            }
        } else {
            Column(
                Modifier
                    .fillMaxWidth(if (compactWidth) 0.94f else if (actions != null) 0.78f else 0.64f)
                    .align(Alignment.CenterStart)
                    .padding(
                        horizontal = if (compactWidth) 18.dp else 24.dp,
                        vertical = 16.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                val baseTitleSize = if (compactWidth) 23.sp else 25.sp
                val baseLineHeight = if (compactWidth) 28.sp else 31.sp
                val countSize = if (compactWidth) 29.sp else 32.sp
                val countLineHeight = if (compactWidth) 34.sp else 37.sp
                if (countHighlight != null) {
                    Text(
                        text = buildAnnotatedString {
                            withStyle(
                                SpanStyle(
                                    fontSize = countSize,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = (-0.5).sp,
                                ),
                            ) {
                                append(countHighlight)
                            }
                            append(" ")
                            withStyle(
                                SpanStyle(
                                    fontSize = baseTitleSize,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            ) {
                                append(title)
                            }
                        },
                        color = Color.White,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        lineHeight = countLineHeight,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Text(
                        text = title,
                        color = Color.White,
                        fontSize = baseTitleSize,
                        lineHeight = baseLineHeight,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        color = Color(0xDBEEE2D2),
                        fontSize = if (compactWidth) 13.sp else 13.5.sp,
                        lineHeight = 19.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (actions != null) {
                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        content = actions,
                    )
                }
            }
        }
    }
}
