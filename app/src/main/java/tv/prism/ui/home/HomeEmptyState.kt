package tv.prism.ui.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.LocalTextStyle
import androidx.tv.material3.Text
import tv.prism.R
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismDisplayFont
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.isMonoPalette
import tv.prism.ui.widgets.rememberVisualFocusActive
import tv.prism.ui.widgets.tvClickable

/**
 * Room 06.4 full-bleed photorealistic vinyl turntable backdrop (`07-空队列.png`, `08-未添加音源.png`,
 * `09-缺图.png`).
 *
 * Spans edge-to-edge behind the top nav bar and Hero (`top = 0`), dissolving smoothly into
 * `c.background` using pure gradient overlays (no `CompositingStrategy.Offscreen` / `DstIn`)
 * so Android 9 `FrameBuilder` stays locked at 60 FPS across Dark, Porcelain, and Mono themes.
 */
@Composable
internal fun HomeEmptyVinylBackdrop(
    modifier: Modifier = Modifier,
    scrollVeil: (() -> Float)? = null,
) {
    val c = LocalPrismColors.current
    val isMono = c.isMonoPalette()
    val viewport = LocalPrismViewport.current
    val isPortrait = viewport.isPortrait
    val isShort = viewport.isShortHeight

    val monoFilter = remember(isMono) {
        if (isMono) ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) else null
    }

    Box(
        modifier
            .fillMaxSize()
            .then(
                if (scrollVeil != null) {
                    Modifier.graphicsLayer { alpha = scrollVeil() }
                } else {
                    Modifier
                },
            ),
    ) {
        val artModifier = if (isPortrait) {
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .fillMaxHeight(0.58f)
        } else {
            Modifier
                .align(Alignment.TopEnd)
                .fillMaxWidth(if (isShort) 0.74f else 0.76f)
                .fillMaxHeight(if (isShort) 0.96f else 0.88f)
        }

        Box(artModifier.clipToBounds()) {
            Image(
                painter = painterResource(R.drawable.home_empty_vinyl),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alignment = if (isPortrait) {
                    BiasAlignment(horizontalBias = 0.0f, verticalBias = -0.15f)
                } else {
                    BiasAlignment(horizontalBias = 0.24f, verticalBias = -0.06f)
                },
                colorFilter = monoFilter,
                modifier = Modifier.fillMaxSize(),
            )
            // Seamless edge dissolve painted directly with c.background (zero Offscreen/DstIn)
            Spacer(
                Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val bg = c.background
                        val horizontalFade = if (isPortrait) {
                            null
                        } else {
                            Brush.horizontalGradient(
                                0.00f to bg,
                                0.16f to bg.copy(alpha = 0.82f),
                                0.38f to bg.copy(alpha = 0.24f),
                                0.56f to Color.Transparent,
                            )
                        }
                        val verticalFade = if (isPortrait) {
                            Brush.verticalGradient(
                                0.00f to bg.copy(alpha = 0.84f),
                                0.16f to Color.Transparent,
                                0.36f to Color.Transparent,
                                0.60f to bg.copy(alpha = 0.52f),
                                0.82f to bg.copy(alpha = 0.94f),
                                1.00f to bg,
                            )
                        } else {
                            Brush.verticalGradient(
                                0.00f to bg.copy(alpha = if (c.isLight) 0.84f else 0.78f),
                                0.12f to bg.copy(alpha = if (c.isLight) 0.44f else 0.42f),
                                0.28f to Color.Transparent,
                                0.58f to Color.Transparent,
                                0.82f to bg.copy(alpha = 0.76f),
                                1.00f to bg,
                            )
                        }
                        onDrawBehind {
                            horizontalFade?.let { drawRect(it) }
                            drawRect(verticalFade)
                        }
                    },
            )
        }

        if (!isPortrait) {
            Spacer(
                Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val bg = c.background
                        val leftReadability = Brush.horizontalGradient(
                            0.00f to bg.copy(alpha = 0.72f),
                            0.40f to bg.copy(alpha = 0.28f),
                            0.62f to Color.Transparent,
                        )
                        val bottomFloor = Brush.verticalGradient(
                            0.62f to Color.Transparent,
                            0.84f to bg.copy(alpha = 0.86f),
                            1.00f to bg,
                        )
                        onDrawBehind {
                            drawRect(leftReadability)
                            drawRect(bottomFloor)
                        }
                    },
            )
        }
    }
}

/**
 * Room 06.5 unified missing-cover vinyl backdrop for Home when a real song is loaded without
 * valid artwork: reuses [tv.prism.ui.widgets.SongVinylDisc] with the exact same deterministic
 * center-label tone shown on Player and PlayerMenu.
 */
@Composable
internal fun HomeSongVinylBackdrop(
    songKey: String?,
    title: String,
    modifier: Modifier = Modifier,
    scrollVeil: (() -> Float)? = null,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val isPortrait = viewport.isPortrait
    val isShort = viewport.isShortHeight

    Box(
        modifier
            .fillMaxSize()
            .then(
                if (scrollVeil != null) {
                    Modifier.graphicsLayer { alpha = scrollVeil() }
                } else {
                    Modifier
                },
            ),
    ) {
        if (isPortrait) {
            val discSize = (viewport.windowWidth * 0.68f).coerceIn(184.dp, 286.dp)
            tv.prism.ui.widgets.SongVinylDisc(
                songKey = songKey,
                title = title,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 56.dp)
                    .size(discSize),
            )
            Spacer(
                Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val bg = c.background
                        val fade = Brush.verticalGradient(
                            0.42f to Color.Transparent,
                            0.62f to bg.copy(alpha = 0.72f),
                            0.76f to bg,
                        )
                        onDrawBehind { drawRect(fade) }
                    },
            )
        } else {
            val discSize = (viewport.availableHeight * if (isShort) 0.74f else 0.66f).coerceIn(148.dp, 320.dp)
            val endPad = (viewport.windowWidth * 0.08f).coerceIn(28.dp, 88.dp)
            val topPad = if (isShort) 14.dp else 44.dp
            tv.prism.ui.widgets.SongVinylDisc(
                songKey = songKey,
                title = title,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = topPad, end = endPad)
                    .size(discSize),
            )
            Spacer(
                Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val bg = c.background
                        val topReadability = Brush.verticalGradient(
                            0.00f to bg.copy(alpha = if (c.isLight) 0.90f else 0.88f),
                            0.10f to bg.copy(alpha = if (c.isLight) 0.58f else 0.60f),
                            0.25f to bg.copy(alpha = 0.06f),
                            0.42f to Color.Transparent,
                        )
                        val leftReadability = Brush.horizontalGradient(
                            0.00f to bg.copy(alpha = 0.65f),
                            0.38f to bg.copy(alpha = 0.22f),
                            0.58f to Color.Transparent,
                        )
                        val bottomFloor = Brush.verticalGradient(
                            0.64f to Color.Transparent,
                            0.84f to bg.copy(alpha = 0.84f),
                            1.00f to bg,
                        )
                        onDrawBehind {
                            drawRect(leftReadability)
                            drawRect(topReadability)
                            drawRect(bottomFloor)
                        }
                    },
            )
        }
    }
}

/**
 * Room 06.4 editorial zero-source welcome foreground matching `08-未添加音源.png`:
 * - Serif headline `从音源开始` (or `启用音源，继续听歌` when installed sources are all disabled).
 * - Concise muted intro copy.
 * - Primary solid pill `+ 添加音源` paired beside quiet inline link `我还没有音源 ›`.
 * - Preserves full L2 `320×480 @ 1.30x` & short car strip safety.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HomeEmptySourceCanvas(
    installed: Boolean,
    primaryModifier: Modifier,
    secondaryModifier: Modifier,
    onPrimary: () -> Unit,
    onSecondary: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val isPortraitPhone = viewport.isCompactWidth && viewport.isPortrait
    val isShort = viewport.isShortHeight
    val isUltraShort = viewport.isUltraShortHeight
    val compact = viewport.isCompactWidth || isShort

    val title = if (installed) "启用音源，继续听歌" else "从音源开始"
    val primaryLabel = if (installed) "管理音源" else "添加音源"
    val primaryIcon = if (installed) "layers" else "plus"
    val secondaryLabel = if (installed) "查看使用指南" else "我还没有音源"

    val bodyText = when {
        installed && (isPortraitPhone || isShort) ->
            "已安装的音源均已停用。重新启用后，即可继续搜索和播放。"
        installed ->
            "已安装的音源均已停用。\n重新启用后，即可继续搜索和播放。"
        viewport.isTv ->
            "添加可信的音乐插件或订阅，就能搜索和播放。\n可以用手机扫码填写地址。"
        isPortraitPhone || isShort ->
            "音源是连接音乐服务的插件。添加可信的插件或订阅，就能搜索和播放。"
        else ->
            "音源是连接音乐服务的插件。\n添加可信的插件或订阅，就能搜索和播放。"
    }

    val titleSize = when {
        isUltraShort -> 23.sp
        isShort -> 26.sp
        isPortraitPhone && viewport.isUltraNarrowWidth -> 26.sp
        isPortraitPhone -> 34.sp
        viewport.isExpandedWidth -> 46.sp
        else -> 36.sp
    }
    val titleLineHeight = titleSize * 1.20f
    val bodySize = when {
        isUltraShort -> 12.5.sp
        isShort -> 13.sp
        isPortraitPhone -> 14.sp
        else -> 15.5.sp
    }
    val bodyLineHeight = when {
        isUltraShort -> 18.sp
        isShort -> 19.sp
        isPortraitPhone -> 22.sp
        else -> 25.sp
    }
    val portraitMinHeight = (viewport.availableHeight - 140.dp).coerceIn(220.dp, 420.dp)
    val topPad = when {
        !isPortraitPhone -> if (isShort) 6.dp else 10.dp
        viewport.availableHeight < 560.dp || (viewport.isUltraNarrowWidth && viewport.fontScale > 1.15f) ->
            ((viewport.availableHeight - 360.dp).coerceAtLeast(0.dp) * 0.22f).coerceIn(12.dp, 64.dp)
        else -> ((viewport.availableHeight - 200.dp).coerceAtLeast(0.dp) * 0.28f).coerceIn(64.dp, 168.dp)
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(
                min = when {
                    isUltraShort -> 196.dp
                    isShort -> 212.dp
                    isPortraitPhone -> portraitMinHeight
                    else -> 356.dp
                },
            ),
    ) {
        Column(
            modifier = Modifier
                .align(if (isPortraitPhone) Alignment.BottomStart else Alignment.CenterStart)
                .fillMaxWidth(
                    when {
                        isPortraitPhone -> 1f
                        isShort -> 0.62f
                        viewport.isExpandedWidth -> 0.48f
                        else -> 0.56f
                    },
                )
                .padding(
                    start = if (isPortraitPhone) 4.dp else 0.dp,
                    end = if (isPortraitPhone) 4.dp else 12.dp,
                    top = topPad,
                    bottom = if (isPortraitPhone) 16.dp else if (isShort) 6.dp else 22.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(if (isUltraShort) 6.dp else if (isShort) 8.dp else 12.dp),
        ) {
            Text(
                text = title,
                color = c.foreground,
                fontFamily = PrismDisplayFont,
                fontSize = titleSize,
                lineHeight = titleLineHeight,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.2.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            Text(
                text = bodyText,
                style = LocalTextStyle.current.copy(
                    color = c.muted,
                    fontFamily = FontFamily.SansSerif,
                    fontSize = bodySize,
                    lineHeight = bodyLineHeight,
                    lineBreak = LineBreak.Heading,
                ),
            )

            Spacer(Modifier.height(if (isUltraShort) 2.dp else if (isShort) 4.dp else 6.dp))

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                HomePrimaryPill(
                    label = primaryLabel,
                    icon = primaryIcon,
                    playing = false,
                    compact = compact,
                    contentDesc = primaryLabel,
                    onClick = onPrimary,
                    onLongPress = null,
                    onFocusStateChanged = {},
                    modifier = primaryModifier,
                )
                HomeSubtleHelpLink(
                    label = secondaryLabel,
                    compact = compact,
                    leadingIcon = null,
                    onClick = onSecondary,
                    modifier = secondaryModifier,
                )
            }
        }
    }
}

/**
 * Secondary translucent pill used by inline notices (`查看更新` / `忽略`).
 */
@Composable
internal fun HomeSecondaryActionPill(
    label: String,
    icon: String?,
    compact: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    var rawFocused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(rawFocused)
    val shape = RoundedCornerShape(50)
    val bgColor = when {
        c.isLight && visualFocused -> c.foreground.copy(alpha = 0.14f)
        c.isLight -> c.foreground.copy(alpha = 0.08f)
        visualFocused -> c.foreground.copy(alpha = 0.16f)
        else -> c.panel.copy(alpha = 0.90f)
    }
    val inkColor = if (visualFocused) c.foreground else c.foreground.copy(alpha = 0.90f)

    Box(
        modifier = modifier
            .heightIn(min = if (compact) 34.dp else 40.dp)
            .onFocusChanged { rawFocused = it.isFocused }
            .auraFocus(shape = shape, scale = 1f, ring = c.focus)
            .clip(shape)
            .background(bgColor)
            .semantics { contentDescription = label }
            .tvClickable(onClick = onClick, role = Role.Button)
            .padding(
                horizontal = if (compact) 14.dp else 18.dp,
                vertical = if (compact) 6.dp else 9.dp,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
        ) {
            if (!icon.isNullOrBlank()) {
                Glyph(icon, Modifier.size(if (compact) 14.dp else 16.dp), inkColor)
            }
            Text(
                text = label,
                color = inkColor,
                fontFamily = FontFamily.SansSerif,
                fontSize = if (compact) 12.5.sp else 14.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Quiet, borderless inline link (`音源管理 ›` / `去发现 ›` / `查看使用指南 ›`) placed beside
 * primary pills so it stays accessible by D-pad and touch using `c.focus`.
 */
@Composable
internal fun HomeSubtleHelpLink(
    label: String,
    compact: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: String? = "info",
) {
    val c = LocalPrismColors.current
    var rawFocused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(rawFocused)
    val shape = RoundedCornerShape(8.dp)
    val ink = if (visualFocused) c.foreground else c.foreground.copy(alpha = 0.88f)
    val iconTint = if (visualFocused) c.foreground else c.muted.copy(alpha = 0.82f)

    Row(
        modifier = modifier
            .heightIn(min = if (compact) 36.dp else 42.dp)
            .onFocusChanged { rawFocused = it.isFocused }
            .auraFocus(shape = shape, scale = 1f, ring = c.focus)
            .clip(shape)
            .background(if (visualFocused) c.lift else Color.Transparent)
            .semantics { contentDescription = label }
            .tvClickable(onClick = onClick, role = Role.Button)
            .padding(horizontal = if (compact) 10.dp else 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (!leadingIcon.isNullOrBlank()) {
            Glyph(leadingIcon, Modifier.size(if (compact) 13.dp else 14.dp), iconTint)
        }
        Text(
            text = label,
            color = ink,
            fontFamily = FontFamily.SansSerif,
            fontSize = if (compact) 13.5.sp else 15.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Glyph("chevR", Modifier.size(if (compact) 11.dp else 12.dp), iconTint)
    }
}

/**
 * Compact, borderless notice strip shown above the Hero when all installed sources are currently
 * disabled, while the user still has a local queue or library shelves on Home.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HomeDisabledSourceBanner(
    installed: Boolean = true,
    primaryModifier: Modifier,
    secondaryModifier: Modifier,
    onManageSources: () -> Unit,
    onHelp: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val compact = viewport.isCompactWidth || viewport.isShortHeight
    val shape = RoundedCornerShape(14.dp)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.lift)
            .padding(
                horizontal = if (compact) 14.dp else 18.dp,
                vertical = if (compact) 10.dp else 12.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Spacer(Modifier.size(6.dp).background(c.muted, CircleShape))
            Text(
                text = if (installed) "音源已全部停用" else "还没有添加音源",
                color = c.foreground,
                fontFamily = FontFamily.SansSerif,
                fontSize = if (compact) 14.sp else 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!viewport.isCompactWidth) {
                Text(
                    text = if (installed) "· 重新启用后即可继续搜索与在线播放" else "· 添加音源后即可继续搜索与在线播放",
                    color = c.muted,
                    fontFamily = FontFamily.SansSerif,
                    fontSize = 12.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            HomePrimaryPill(
                label = if (installed) "管理音源" else "添加音源",
                icon = if (installed) "layers" else "plus",
                playing = false,
                compact = true,
                contentDesc = if (installed) "管理音源" else "添加音源",
                onClick = onManageSources,
                onLongPress = null,
                onFocusStateChanged = {},
                modifier = primaryModifier,
            )
            HomeSubtleHelpLink(
                label = "查看使用指南",
                compact = compact,
                onClick = onHelp,
                modifier = secondaryModifier,
            )
        }
    }
}
