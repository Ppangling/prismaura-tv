package tv.prism.ui.home

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import tv.prism.library.Song
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.widgets.AuraMark
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.NowPlayingBars
import tv.prism.ui.widgets.PrismPrimaryFirstRow
import tv.prism.ui.widgets.VinylSleeveDeck
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.coverRequest
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.focusedMarquee
import tv.prism.ui.widgets.isMonoPalette
import tv.prism.ui.widgets.isValidArtworkUrl
import tv.prism.ui.widgets.rememberAmbience
import tv.prism.ui.widgets.rememberCoverArtworkSource
import tv.prism.ui.widgets.rememberVisualFocusActive
import tv.prism.ui.widgets.resolveRoom04Tone
import tv.prism.ui.widgets.tvClickable

internal enum class HeroPresentationMode {
    Stage,
    Record,
    Idle,
}

internal data class HeroTitleParts(
    val mainTitle: String,
    val italicTag: String?,
)

private val LIVE_SUFFIX_REGEX = Regex(
    """(?i)(?:\s*[\[(（【]\s*(live|现场|现场版|unplugged)\s*[\])）】]|\s+[-–—]\s*(live|现场)|\s+(live))$""",
)

private val STAGE_KEYWORD_REGEX = Regex(
    """(?i)\b(live|unplugged|concert)\b|现场|演唱会|音乐会""",
)

internal fun parseHeroTitle(rawTitle: String): HeroTitleParts {
    val trimmed = rawTitle.trim()
    val match = LIVE_SUFFIX_REGEX.find(trimmed)
    if (match != null) {
        val base = trimmed.substring(0, match.range.first).trim()
        if (base.isNotEmpty()) {
            val captured = match.groupValues.drop(1).firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            val badge = if (captured.equals("live", ignoreCase = true) || captured.contains("现场")) {
                "Live"
            } else {
                captured.replaceFirstChar { it.uppercaseChar() }
            }
            return HeroTitleParts(base, badge)
        }
    }
    return HeroTitleParts(trimmed, null)
}

internal fun resolveHeroPresentationMode(song: Song?): HeroPresentationMode {
    if (song == null) return HeroPresentationMode.Idle
    val hasArt = isValidArtworkUrl(song.artwork)
    val isLiveOrStage = parseHeroTitle(song.title).italicTag != null ||
        STAGE_KEYWORD_REGEX.containsMatchIn(song.title) ||
        STAGE_KEYWORD_REGEX.containsMatchIn(song.album)
    return if (hasArt && isLiveOrStage) HeroPresentationMode.Stage else HeroPresentationMode.Record
}

/**
 * Soft dual-tone radial ambience driven by [rememberAmbience] for the Home Hero.
 * - Dark Gold: restrained warm/cool dual radial wash melting smoothly into the room background.
 * - Light Porcelain: airy translucent wash keeping high typography legibility.
 * - Mono: grayscale-only tonal light without color bleed.
 * - [AuraVisualTier.Lite]: completely bypassed to save GPU fill-rate on low-end devices.
 */
@Composable
internal fun HomeAmbienceBackdrop(
    song: Song?,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val motion = LocalAuraMotion.current
    if (tier == AuraVisualTier.Lite) return

    val ambience = rememberAmbience(song)
    val isMono = c.isMonoPalette()
    val fallbackTone = remember(song?.key, c) {
        song?.let { resolveRoom04Tone(it.title, c) } ?: c.glow
    }
    val rawToneA = remember(song?.key, ambience, isMono, fallbackTone) {
        val picked = ambience.getOrNull(0)?.let(::Color) ?: fallbackTone
        if (isMono) Color(0xFF707076) else picked
    }
    val rawToneB = remember(song?.key, ambience, isMono, c.glow) {
        val picked = ambience.getOrNull(1)?.let(::Color) ?: c.glow
        if (isMono) Color(0xFF4A4A50) else picked
    }
    val duration = if (motion) 620 else 0
    val toneA by animateColorAsState(
        targetValue = rawToneA,
        animationSpec = tween(duration, easing = FastOutSlowInEasing),
        label = "home ambience A",
    )
    val toneB by animateColorAsState(
        targetValue = rawToneB,
        animationSpec = tween(duration, easing = FastOutSlowInEasing),
        label = "home ambience B",
    )

    val alphaA = when {
        c.isLight -> 0.11f
        isMono -> 0.11f
        else -> 0.22f
    }
    val alphaB = when {
        c.isLight -> 0.04f
        isMono -> 0.04f
        else -> 0.08f
    }

    Spacer(
        modifier
            .fillMaxSize()
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithCache {
                val radiusA = minOf(size.width * 0.36f, size.height * 0.78f).coerceAtLeast(1f)
                val radialA = Brush.radialGradient(
                    0.00f to toneA.copy(alpha = alphaA),
                    0.38f to toneA.copy(alpha = alphaA * 0.44f),
                    0.72f to toneA.copy(alpha = alphaA * 0.10f),
                    1.00f to Color.Transparent,
                    center = Offset(size.width * 0.77f, size.height * 0.26f),
                    radius = radiusA,
                )
                val radiusB = minOf(size.width * 0.30f, size.height * 0.62f).coerceAtLeast(1f)
                val radialB = Brush.radialGradient(
                    0.00f to toneB.copy(alpha = alphaB),
                    0.44f to toneB.copy(alpha = alphaB * 0.34f),
                    0.78f to toneB.copy(alpha = alphaB * 0.06f),
                    1.00f to Color.Transparent,
                    center = Offset(size.width * 0.56f, size.height * 0.30f),
                    radius = radiusB,
                )
                val verticalMask = Brush.verticalGradient(
                    0.00f to Color.Transparent,
                    0.20f to Color.Black,
                    0.74f to Color.Black,
                    1.00f to Color.Transparent,
                )
                val horizontalMask = Brush.horizontalGradient(
                    0.00f to Color.Transparent,
                    0.18f to Color.Black,
                    0.88f to Color.Black,
                    1.00f to Color.Transparent,
                )
                onDrawBehind {
                    drawRect(radialA)
                    drawRect(radialB)
                    drawRect(brush = verticalMask, blendMode = BlendMode.DstIn)
                    drawRect(brush = horizontalMask, blendMode = BlendMode.DstIn)
                }
            },
    )
}

/**
 * Room-04 Editorial Home Hero supporting two visual presentations:
 * - Stage mode (`home4.png` / `pstage.png`): soft-feathered wide backdrop on the right (or top on phone)
 * - Record mode (`disc4.png`): physical [VinylSleeveDeck] sleeve + peeking black vinyl on the right
 * - Idle mode (no active song yet): clean editorial greeting with subtle [AuraMark]
 */
@Composable
internal fun HomeHeroSection(
    song: Song?,
    playing: Boolean,
    radioActive: Boolean,
    hasSources: Boolean,
    favorite: Boolean,
    heroAnchor: FocusAnchor,
    upTarget: () -> FocusRequester?,
    downTarget: () -> Boolean,
    onContinue: () -> Unit,
    onFavoriteClick: () -> Unit,
    onQueueClick: () -> Unit,
    onMoreClick: (FocusRequester) -> Unit,
    onHeroFocusChanged: (FocusRequester) -> Unit,
    modifier: Modifier = Modifier,
    playbackFailed: Boolean = false,
) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val viewport = LocalPrismViewport.current
    val isShort = viewport.isShortHeight
    val isUltraShort = viewport.isUltraShortHeight
    val isPhone = viewport.isCompactWidth
    val isExpanded = viewport.isExpandedWidth
    val mode = remember(song?.key, song?.title, song?.album, song?.artwork) {
        resolveHeroPresentationMode(song)
    }
    val titleParts = remember(song?.title) {
        if (song != null) parseHeroTitle(song.title) else HeroTitleParts("让音乐，有光。", null)
    }
    val ambience = rememberAmbience(song)
    val vinylAccent = remember(song?.key, ambience, c) {
        ambience.firstOrNull()?.let(::Color)
            ?: song?.let { resolveRoom04Tone(it.title, c) }
            ?: c.glow
    }

    val favoriteFocus = remember { FocusRequester() }
    val queueFocus = remember { FocusRequester() }
    val moreFocus = remember { FocusRequester() }
    var primaryFocused by remember { mutableStateOf(false) }
    val primaryVisualFocused = rememberVisualFocusActive(primaryFocused)

    val heroHeight: Dp = when {
        isUltraShort -> 108.dp
        isShort -> 122.dp
        isPhone -> 228.dp
        isExpanded -> 178.dp
        else -> 160.dp
    }

    val titleFontSize: TextUnit = resolveHeroTitleFontSize(
        length = titleParts.mainTitle.length,
        hasTag = titleParts.italicTag != null,
        isUltraShort = isUltraShort,
        isShort = isShort,
        isPhone = isPhone,
        isExpanded = isExpanded,
    )
    val titleLineHeight: TextUnit = titleFontSize * 1.18f

    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = heroHeight),
    ) {
        // Stage backdrop layer (feathered into room background, zero hard rectangular seam)
        if (mode == HeroPresentationMode.Stage && song != null) {
            HeroStageBackdrop(
                song = song,
                isPhone = isPhone,
                isShort = isShort,
                lite = tier == AuraVisualTier.Lite,
                modifier = Modifier
                    .align(if (isPhone) Alignment.TopEnd else Alignment.CenterEnd)
                    .fillMaxWidth(if (isPhone) 0.92f else if (isShort) 0.48f else 0.58f)
                    .height(heroHeight),
            )
        }

        // Record mode vinyl sleeve deck (right on TV/Tablet/Car, top-end on Phone)
        if (mode == HeroPresentationMode.Record && song != null) {
            val deckHeight = when {
                isUltraShort -> 96.dp
                isShort -> 108.dp
                isPhone -> 108.dp
                isExpanded -> 164.dp
                else -> 138.dp
            }
            Box(
                modifier = Modifier
                    .align(if (isPhone) Alignment.TopEnd else Alignment.CenterEnd)
                    .padding(
                        end = if (isPhone) 2.dp else 8.dp,
                        top = if (isPhone) 2.dp else 0.dp,
                    )
                    .height(deckHeight)
                    .aspectRatio(1.5f),
            ) {
                VinylSleeveDeck(
                    title = song.title,
                    artwork = song.artwork,
                    accentHue = vinylAccent,
                    modifier = Modifier.fillMaxSize(),
                    sampleSize = 480,
                )
            }
        } else if (mode == HeroPresentationMode.Idle && !isPhone) {
            val markSize = if (isShort) 72.dp else if (isExpanded) 128.dp else 104.dp
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = if (isShort) 14.dp else 28.dp)
                    .size(markSize),
                contentAlignment = Alignment.Center,
            ) {
                AuraMark(Modifier.fillMaxSize())
            }
        }

        // Left editorial typography & action cluster
        val copyWidthFraction = when {
            isPhone -> 1f
            mode == HeroPresentationMode.Record && isShort -> 0.62f
            mode == HeroPresentationMode.Record -> 0.56f
            else -> 0.58f
        }
        Column(
            modifier = Modifier
                .align(if (isPhone) Alignment.BottomStart else Alignment.CenterStart)
                .fillMaxWidth(copyWidthFraction)
                .padding(
                    start = 4.dp,
                    end = if (isPhone) 4.dp else 12.dp,
                    top = when {
                        isPhone && mode == HeroPresentationMode.Record -> 96.dp
                        isPhone && mode == HeroPresentationMode.Stage -> 84.dp
                        isShort -> 2.dp
                        else -> 6.dp
                    },
                    bottom = if (isShort) 2.dp else 6.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(if (isUltraShort) 3.dp else if (isShort) 4.dp else 7.dp),
        ) {
            // Eyebrow row: live bars + status + optional duration
            HeroEyebrowRow(
                song = song,
                playing = playing,
                playbackFailed = playbackFailed,
                radioActive = radioActive,
                hasSources = hasSources,
                compact = isShort || isPhone,
            )

            // Main Hero Title + optional italic serif Live tag
            val annotatedTitle = remember(titleParts, c.foreground, c.accent, titleFontSize) {
                buildAnnotatedString {
                    append(titleParts.mainTitle)
                    val tag = titleParts.italicTag
                    if (tag != null) {
                        append("  ")
                        withStyle(
                            SpanStyle(
                                color = c.accent,
                                fontFamily = FontFamily.Serif,
                                fontStyle = FontStyle.Italic,
                                fontWeight = FontWeight.Normal,
                                fontSize = titleFontSize * 0.60f,
                                letterSpacing = (-0.4).sp,
                            ),
                        ) {
                            append(tag)
                        }
                    }
                }
            }
            Text(
                text = annotatedTitle,
                color = c.foreground,
                fontSize = titleFontSize,
                lineHeight = titleLineHeight,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.6).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.focusedMarquee(song != null && primaryVisualFocused),
            )

            // Metadata row: Artist / Source (single-pass PrimaryFirst so long artist never crushes source)
            if (song != null) {
                val artistText = song.artist.ifBlank { "未知歌手" }
                val sourceText = song.sourceLabel.takeIf { it.isNotBlank() && it != artistText }
                PrismPrimaryFirstRow(
                    primary = {
                        Text(
                            text = artistText,
                            color = c.foreground.copy(alpha = 0.92f),
                            fontSize = if (isShort) 12.5.sp else if (isPhone) 14.sp else 15.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    separator = if (sourceText != null) {
                        {
                            Text(
                                text = "/",
                                color = c.muted.copy(alpha = 0.48f),
                                fontSize = if (isShort) 12.sp else 13.5.sp,
                                fontWeight = FontWeight.Light,
                                maxLines = 1,
                            )
                        }
                    } else null,
                    secondary = if (sourceText != null) {
                        {
                            Text(
                                text = sourceText,
                                color = c.muted,
                                fontSize = if (isShort) 12.sp else 13.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else null,
                    gap = 7.dp,
                    minPrimaryWidth = 96.dp,
                    minSecondaryWidth = 48.dp,
                    foldThreshold = 156.dp,
                    fillMaxWidth = false,
                )
            } else {
                Text(
                    text = "把喜欢的声音，留给此刻的自己。",
                    color = c.muted,
                    fontSize = if (isShort) 12.sp else 13.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.height(if (isUltraShort) 2.dp else if (isShort) 4.dp else 8.dp))

            // Primary Hero CTA + borderless circular icon actions
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (isShort) 6.dp else 10.dp),
            ) {
                val primaryLabel = when {
                    song != null && playing -> "正在播放"
                    song != null && playbackFailed -> "重新播放"
                    song != null -> "继续播放"
                    hasSources -> "探索音乐"
                    else -> "连接音乐世界"
                }
                val primaryIcon = when {
                    song != null && playbackFailed -> "refresh"
                    song != null -> "play"
                    else -> "compass"
                }
                val primaryDesc = when {
                    song != null -> "$primaryLabel ${song.title}"
                    hasSources -> "探索音乐"
                    else -> "连接音乐世界"
                }
                HeroPrimaryPill(
                    label = primaryLabel,
                    icon = primaryIcon,
                    playing = song != null && playing,
                    compact = isShort,
                    contentDesc = primaryDesc,
                    onClick = onContinue,
                    onLongPress = song?.let { { onMoreClick(heroAnchor.requester) } },
                    onFocusStateChanged = { focused ->
                        primaryFocused = focused
                        if (focused) onHeroFocusChanged(heroAnchor.requester)
                    },
                    modifier = Modifier
                        .focusAnchor(heroAnchor)
                        .focusProperties {
                            left = FocusRequester.Cancel
                            if (song != null) right = favoriteFocus else right = FocusRequester.Cancel
                            upTarget()?.let { up = it }
                        }
                        .heroVerticalKeys(upTarget, downTarget),
                )

                if (song != null) {
                    HeroMinimalIconButton(
                        icon = if (favorite) "heartFilled" else "heart",
                        description = if (favorite) "已收藏，打开操作" else "收藏歌曲",
                        active = favorite,
                        compact = isShort,
                        onClick = onFavoriteClick,
                        modifier = Modifier
                            .focusRequester(favoriteFocus)
                            .onFocusChanged { if (it.isFocused) onHeroFocusChanged(favoriteFocus) }
                            .focusProperties {
                                left = heroAnchor.requester
                                right = queueFocus
                                upTarget()?.let { up = it }
                            }
                            .heroVerticalKeys(upTarget, downTarget),
                    )
                    HeroMinimalIconButton(
                        icon = "list",
                        description = "播放队列",
                        active = false,
                        compact = isShort,
                        onClick = onQueueClick,
                        modifier = Modifier
                            .focusRequester(queueFocus)
                            .onFocusChanged { if (it.isFocused) onHeroFocusChanged(queueFocus) }
                            .focusProperties {
                                left = favoriteFocus
                                right = moreFocus
                                upTarget()?.let { up = it }
                            }
                            .heroVerticalKeys(upTarget, downTarget),
                    )
                    HeroMinimalIconButton(
                        icon = "more",
                        description = "更多操作",
                        active = false,
                        compact = isShort,
                        onClick = { onMoreClick(moreFocus) },
                        modifier = Modifier
                            .focusRequester(moreFocus)
                            .onFocusChanged { if (it.isFocused) onHeroFocusChanged(moreFocus) }
                            .focusProperties {
                                left = queueFocus
                                right = FocusRequester.Cancel
                                upTarget()?.let { up = it }
                            }
                            .heroVerticalKeys(upTarget, downTarget),
                    )
                }
            }
        }
    }
}

private fun resolveHeroTitleFontSize(
    length: Int,
    hasTag: Boolean,
    isUltraShort: Boolean,
    isShort: Boolean,
    isPhone: Boolean,
    isExpanded: Boolean,
): TextUnit = when {
    isUltraShort -> when {
        length > 13 -> 17.sp
        length > 8 && !hasTag -> 20.sp
        else -> 22.sp
    }
    isShort -> when {
        length > 13 -> 19.sp
        length > 8 && !hasTag -> 22.sp
        else -> 25.sp
    }
    isPhone -> when {
        length > 13 -> 21.sp
        length > 8 && !hasTag -> 25.sp
        else -> 32.sp
    }
    isExpanded -> when {
        length > 13 -> 26.sp
        length > 8 && !hasTag -> 34.sp
        else -> 42.sp
    }
    else -> when {
        length > 13 -> 22.sp
        length > 8 && !hasTag -> 28.sp
        else -> 34.sp
    }
}

@Composable
private fun HeroEyebrowRow(
    song: Song?,
    playing: Boolean,
    playbackFailed: Boolean,
    radioActive: Boolean,
    hasSources: Boolean,
    compact: Boolean,
) {
    val c = LocalPrismColors.current
    val failed = song != null && playbackFailed && !playing
    val statusText = when {
        song == null -> if (hasSources) "为你播放" else "欢迎来到 PrismAura"
        playing -> if (radioActive) "极光电台 · 正在播放" else "正在播放"
        failed -> "播放失败"
        radioActive -> "极光电台"
        else -> "上次听到"
    }
    val statusTint = if (failed) c.danger else c.accent
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        if (song != null && !failed) {
            NowPlayingBars(
                color = statusTint,
                height = if (compact) 10.dp else 12.dp,
                barWidth = 2.dp,
                active = playing,
            )
        } else {
            Spacer(Modifier.size(5.dp).background(statusTint, CircleShape))
        }
        Text(
            text = statusText,
            color = statusTint,
            fontSize = if (compact) 11.sp else 12.5.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.6.sp,
            maxLines = 1,
        )
        if (song != null && song.durationSeconds > 0 && !compact) {
            Text(
                text = song.durationLabel,
                color = c.muted.copy(alpha = 0.85f),
                fontSize = 12.sp,
                style = TextStyle(fontFeatureSettings = "tnum"),
                letterSpacing = 0.4.sp,
                maxLines = 1,
            )
        }
    }
}

/**
 * High-contrast Room-04 Hero primary CTA pill.
 * - Dark Gold: luminous warm-white pill at rest -> warm gold on focus (matching `home4.png` / `disc4.png`).
 * - Light Porcelain: deep warm terracotta (`c.accent`) with white ink (matching `pstage.png`).
 * - Mono: pure white with obsidian ink.
 */
@Composable
private fun HeroPrimaryPill(
    label: String,
    icon: String,
    playing: Boolean,
    compact: Boolean,
    contentDesc: String,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)?,
    onFocusStateChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    var rawFocused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(rawFocused)
    val shape = RoundedCornerShape(50)

    val bgColor = when {
        c.isLight -> c.accent
        c.isMonoPalette() -> c.foreground
        visualFocused -> c.accent
        else -> c.foreground
    }
    val inkColor = when {
        c.isLight -> c.onAccent
        c.isMonoPalette() -> c.onAccent
        visualFocused -> c.onAccent
        else -> c.background
    }
    val ringColor = if (c.isLight) c.foreground else c.accent

    Box(
        modifier = modifier
            .heightIn(min = if (compact) 32.dp else 40.dp)
            .onFocusChanged {
                rawFocused = it.isFocused
                onFocusStateChanged(it.isFocused)
            }
            .auraFocus(shape = shape, scale = 1f, ring = ringColor)
            .clip(shape)
            .background(bgColor)
            .semantics { contentDescription = contentDesc }
            .tvClickable(onClick = onClick, onLongPress = onLongPress, role = Role.Button)
            .padding(
                horizontal = if (compact) 14.dp else 18.dp,
                vertical = if (compact) 6.dp else 9.dp,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 7.dp),
        ) {
            if (playing) {
                NowPlayingBars(inkColor, height = if (compact) 11.dp else 13.dp, barWidth = 2.dp, active = true)
            } else {
                Glyph(icon, Modifier.size(if (compact) 13.dp else 15.dp), inkColor)
            }
            Text(
                text = label,
                color = inkColor,
                fontSize = if (compact) 12.5.sp else 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Borderless, background-free minimalist circular icon button matching Room-04 `.heroBtns .circle`.
 * Reveals only a crisp focus ring and subtle lift tint when focused.
 */
@Composable
private fun HeroMinimalIconButton(
    icon: String,
    description: String,
    active: Boolean,
    compact: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    var rawFocused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(rawFocused)
    val tint = when {
        active -> c.accent
        visualFocused -> c.accent
        else -> c.foreground.copy(alpha = 0.86f)
    }

    Box(
        modifier = modifier
            .size(if (compact) 32.dp else 38.dp)
            .onFocusChanged { rawFocused = it.isFocused }
            .auraFocus(shape = CircleShape, scale = 1f)
            .clip(CircleShape)
            .background(if (visualFocused) c.lift else Color.Transparent)
            .semantics {
                contentDescription = description
                if (active) selected = true
            }
            .tvClickable(onClick = onClick, role = Role.Button),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(icon, Modifier.size(if (compact) 16.dp else 19.dp), tint)
    }
}

@Composable
private fun HeroStageBackdrop(
    song: Song,
    isPhone: Boolean,
    isShort: Boolean,
    lite: Boolean,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    val isMono = c.isMonoPalette()
    val source = rememberCoverArtworkSource(song.artwork, sampleSize = null)
    val monoFilter = remember(isMono) {
        if (isMono) ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) else null
    }
    var loaded by remember(song.artwork) { mutableStateOf(false) }

    val featherModifier = if (!lite) {
        Modifier
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                // Left wide soft fade so Hero typography always breathes cleanly
                drawRect(
                    brush = Brush.horizontalGradient(
                        0.00f to Color.Transparent,
                        (if (isPhone) 0.14f else 0.08f) to Color.Transparent,
                        (if (isPhone) 0.48f else 0.42f) to Color.Black,
                        0.86f to Color.Black,
                        1.00f to Color.Transparent,
                    ),
                    blendMode = BlendMode.DstIn,
                )
                // Soft top & bottom fade into the room background
                drawRect(
                    brush = Brush.verticalGradient(
                        0.00f to Color.Transparent,
                        (if (isShort) 0.12f else 0.14f) to Color.Black,
                        (if (isPhone) 0.62f else 0.72f) to Color.Black,
                        1.00f to Color.Transparent,
                    ),
                    blendMode = BlendMode.DstIn,
                )
            }
    } else {
        Modifier
    }

    Box(modifier.then(featherModifier)) {
        if (!loaded) {
            val quietTone = remember(song.key, c) { resolveRoom04Tone(song.title, c) }
            Box(Modifier.matchParentSize().background(lerp(c.background, quietTone, 0.14f)))
        }
        AsyncImage(
            model = coverRequest(
                url = source.url,
                sampleSize = null,
                placeholderCacheKey = source.placeholderCacheKey,
                cacheKeyBase = source.cacheIdentityUrl,
            ),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            colorFilter = monoFilter,
            modifier = Modifier.matchParentSize(),
            onSuccess = { loaded = true },
            onError = { source.fallbackOnError() },
        )
        if (lite) {
            // Lite devices skip offscreen compositing and use lightweight background scrims
            Canvas(Modifier.matchParentSize()) {
                drawRect(
                    Brush.horizontalGradient(
                        0.0f to c.background,
                        0.45f to c.background.copy(alpha = 0.65f),
                        0.88f to Color.Transparent,
                        1.0f to c.background,
                    ),
                )
                drawRect(
                    Brush.verticalGradient(
                        0.0f to c.background.copy(alpha = 0.75f),
                        0.25f to Color.Transparent,
                        0.72f to Color.Transparent,
                        1.0f to c.background,
                    ),
                )
            }
        }
    }
}

private fun Modifier.heroVerticalKeys(
    upTarget: () -> FocusRequester?,
    downTarget: () -> Boolean,
): Modifier = onPreviewKeyEvent { event ->
    if (event.type != KeyEventType.KeyDown) {
        return@onPreviewKeyEvent false
    }
    when (event.key) {
        Key.DirectionUp -> {
            upTarget()?.let { runCatching { it.requestFocus() }.getOrDefault(false) } ?: false
        }
        Key.DirectionDown -> downTarget()
        else -> false
    }
}
