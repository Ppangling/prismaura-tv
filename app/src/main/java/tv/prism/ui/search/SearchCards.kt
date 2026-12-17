package tv.prism.ui.search

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import kotlin.math.abs
import tv.prism.library.Song
import tv.prism.ui.EASTER_EGG_ARTWORK_ICON
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.ShellvonAvatar
import tv.prism.ui.currentPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.CARD_ANCHORED_RING_ALPHA
import tv.prism.ui.widgets.CARD_FOCUS_SCALE
import tv.prism.ui.widgets.FavoriteHeartBadge
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PhoneFillButton
import tv.prism.ui.widgets.PrismCardShape
import tv.prism.ui.widgets.PrismInteractiveSurface
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.cardFocusScale
import tv.prism.ui.widgets.coverRequest
import tv.prism.ui.widgets.focusedMarquee
import tv.prism.ui.widgets.isMonoPalette
import tv.prism.ui.widgets.isValidArtworkUrl
import tv.prism.ui.widgets.prismSheetCaptionHeight
import tv.prism.ui.widgets.rememberCoverArtworkSource
import tv.prism.ui.widgets.rememberDelayedFocusHint
import tv.prism.ui.widgets.rememberSkeletonPulse
import tv.prism.ui.widgets.rememberVisualFocusActive
import tv.prism.ui.widgets.rememberVisualHoverActive
import tv.prism.ui.widgets.tvClickable

internal fun searchTypeLabel(
    type: String,
    options: List<Pair<String, String>> = emptyList(),
): String =
    options.firstOrNull { it.first == type }?.second ?: when (type) {
        "artist" -> "歌手"
        "album" -> "专辑"
        "sheet", "playlist" -> "歌单"
        else -> "歌曲"
    }

internal fun searchInputPlaceholder(type: String): String = when (type) {
    "artist" -> "输入歌手名"
    "album" -> "输入专辑名"
    "sheet", "playlist" -> "输入歌单名"
    else -> "输入歌名或歌手"
}

internal fun searchTypeGlyphKind(type: String): String = when (type) {
    "artist" -> "artist"
    "album" -> "album"
    "sheet", "playlist" -> "queue"
    else -> "lyric"
}

/**
 * Room 06.3 search type selector button (`.unitSearch .typePick` / `.smallPicks`).
 * Placed to the left of the input on wide/TV viewports and at the start of `.smallPicks` on narrow viewports.
 */
@Composable
internal fun SearchTypePickerButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    interactive: Boolean = true,
    onBoundsChanged: ((Rect) -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    val viewport = currentPrismViewport()
    val nonTvSurface = !viewport.isTv
    val shape = RoundedCornerShape(if (nonTvSurface) 14.dp else 10.dp)
    val height = if (compact) 38.dp else 46.dp
    val positionedModifier = if (onBoundsChanged != null) {
        modifier.onGloballyPositioned { coords -> onBoundsChanged(coords.boundsInWindow()) }
    } else {
        modifier
    }

    if (!interactive) {
        Row(
            positionedModifier
                .height(height)
                .padding(horizontal = if (compact) 6.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                color = c.foreground,
                fontSize = if (compact) 13.5.sp else 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
        return
    }

    PrismInteractiveSurface(
        onClick = onClick,
        modifier = positionedModifier.height(height),
        shape = shape,
        focusScale = 1f,
        focusRing = c.focus,
        revealOnFocus = false,
        role = Role.Button,
        contentDescription = "搜索类型 · $label",
        backgroundColor = if (nonTvSurface) c.lift else Color.Transparent,
        contentPadding = PaddingValues(
            start = if (compact) 8.dp else if (nonTvSurface) 13.dp else 8.dp,
            end = if (compact) 8.dp else 12.dp,
        ),
    ) { focused ->
        val ink = if (focused) c.foreground else c.foreground.copy(alpha = 0.94f)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 7.dp),
        ) {
            Text(
                text = label,
                color = ink,
                fontFamily = FontFamily.SansSerif,
                fontSize = if (compact) 13.5.sp else 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            Glyph(
                kind = "chev",
                modifier = Modifier.size(12.dp),
                color = ink.copy(alpha = 0.7f),
            )
        }
    }
}

/**
 * Room 06.3 source scope trigger button (`.sourcePick` / `.sourcePick.filtered`).
 * Placed at the trailing end of `.unitSearch` (after the primary Search button) on wide/TV viewports,
 * and on the right of `.smallPicks` on narrow viewports.
 * When [filtered] is true, displays a warm gold leading dot and accented label.
 */
@Composable
internal fun SearchSourceFilterButton(
    label: String,
    active: Boolean,
    chevronRotation: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    filtered: Boolean = active,
) {
    val c = LocalPrismColors.current
    val viewport = currentPrismViewport()
    val nonTvSurface = !viewport.isTv
    val shape = RoundedCornerShape(if (nonTvSurface) 14.dp else 10.dp)
    val fill = when {
        filtered -> c.accent.copy(alpha = if (c.isLight) .12f else .14f)
        active -> c.lift
        nonTvSurface -> c.lift
        else -> Color.Transparent
    }
    val height = when {
        compact -> 38.dp
        else -> 46.dp
    }
    PrismInteractiveSurface(
        onClick = onClick,
        modifier = modifier
            .height(height)
            .widthIn(
                max = when {
                    compact -> 148.dp
                    !viewport.isExpandedWidth -> 152.dp
                    else -> 176.dp
                },
            ),
        shape = shape,
        selected = filtered,
        focusScale = 1f,
        focusRing = c.focus,
        revealOnFocus = false,
        role = Role.Button,
        contentDescription = "搜索音源 · $label",
        backgroundColor = fill,
        contentPadding = PaddingValues(horizontal = if (compact) 9.dp else 12.dp),
    ) { focused ->
        val ink = when {
            filtered -> c.accent
            focused -> c.foreground
            else -> c.foreground.copy(alpha = .92f)
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 7.dp),
        ) {
            if (filtered) {
                Box(
                    Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(c.accent),
                )
            }
            Text(
                text = label,
                color = ink,
                fontSize = if (compact) 13.sp else 14.sp,
                fontWeight = if (filtered) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Glyph(
                kind = "chev",
                modifier = Modifier
                    .size(12.dp)
                    .graphicsLayer { rotationZ = chevronRotation },
                color = if (filtered) c.accent else ink.copy(alpha = 0.7f),
            )
        }
    }
}

/**
 * Search bar phone-input entry placed beside the search controls.
 * - Wide / TV (`windowWidth >= 780.dp`, non-compact, non-tight): displays a `[QR] 手机输入` capsule
 *   aligned to [height] (`46.dp`) with `c.focus` ring, clearly distinct from top-bar「手机遥控」.
 * - Narrow / compact viewports: keeps the icon-only QR button with `"手机输入搜索词"` semantics.
 */
@Composable
internal fun SearchPhoneInputButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    height: Dp = if (compact) 42.dp else 46.dp,
) {
    if (LocalDeviceProfile.current.isHandset) return
    val c = LocalPrismColors.current
    val viewport = currentPrismViewport()
    val showTextCapsule = !compact && viewport.windowWidth >= 780.dp && !viewport.isTightBody
    if (!showTextCapsule) {
        PhoneFillButton(
            description = "手机输入搜索词",
            onClick = onClick,
            modifier = modifier,
        )
        return
    }
    val shape = RoundedCornerShape(if (viewport.isTv) 10.dp else 12.dp)
    PrismInteractiveSurface(
        onClick = onClick,
        modifier = modifier.height(height),
        shape = shape,
        focusScale = 1f,
        focusRing = c.focus,
        revealOnFocus = false,
        role = Role.Button,
        contentDescription = "手机代填搜索词",
        backgroundColor = c.lift,
        borderColor = c.line.copy(alpha = 0.55f),
        contentPadding = PaddingValues(horizontal = 12.dp),
    ) { focused ->
        val ink = if (focused) c.foreground else c.foreground.copy(alpha = 0.90f)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Glyph("qr", Modifier.size(16.dp), ink)
            Text(
                text = "手机输入",
                color = ink,
                fontFamily = FontFamily.SansSerif,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * Search artwork container:
 * - Valid artwork: quiet single-stage fade-in (centered crop for circular artist avatars, upper-center face-safe for covers).
 * - Albums & playlists: crisp square covers.
 * - Missing artwork (or error): deterministic HSL tonal gradient with type-specific graphic mark.
 */
@Composable
internal fun SearchArtworkMark(
    title: String,
    artwork: String,
    entityType: String,
    modifier: Modifier = Modifier,
    sampleSize: Int = 280,
    seedKey: String = title,
) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val motion = LocalAuraMotion.current
    val lite = tier == AuraVisualTier.Lite
    val isArtist = entityType == "artist"
    val isSheet = entityType == "sheet"
    val isTrack = entityType == "music"
    val artworkShape = when {
        isArtist -> CircleShape
        isTrack -> RoundedCornerShape(7.dp)
        else -> RoundedCornerShape(10.dp)
    }

    val trimmed = artwork.trim()
    val hasArtwork = isValidArtworkUrl(trimmed)
    val source = rememberCoverArtworkSource(trimmed, sampleSize = sampleSize)
    var loaded by remember(trimmed) { mutableStateOf(false) }
    var loadFailed by remember(trimmed) { mutableStateOf(false) }
    val showMark = !hasArtwork || loadFailed
    val skeletonPulse = rememberSkeletonPulse(active = hasArtwork && !loaded && !loadFailed)
    val imageAlpha by animateFloatAsState(
        targetValue = if (loaded) 1f else 0f,
        animationSpec = tween(if (lite || !motion) 0 else 160, easing = FastOutSlowInEasing),
        label = "search artwork reveal",
    )

    val kindIndex = when (entityType) {
        "sheet" -> 1
        "album" -> 2
        "artist" -> 3
        else -> 0
    }
    val hue = remember(seedKey, kindIndex) {
        val raw = abs(seedKey.hashCode()) % 360
        ((raw * 71 + kindIndex * 33 + 182) % 360).toFloat()
    }
    val mono = c.isMonoPalette()
    val markTop = remember(hue, mono) {
        if (mono) Color(0xFF525256) else Color.hsl(hue, 0.38f, 0.43f)
    }
    val markBottom = remember(hue, mono) {
        if (mono) Color(0xFF1F1F23) else Color.hsl(hue, 0.34f, 0.16f)
    }
    val markGlyphColor = remember(hue, mono) {
        if (mono) Color(0xFFE0E0E4) else Color.hsl(hue, 0.68f, 0.88f)
    }

    Box(
        modifier
            .clip(artworkShape)
            .background(lerp(markTop, markBottom, 0.55f)),
        contentAlignment = Alignment.Center,
    ) {
        if (showMark) {
            Canvas(Modifier.fillMaxSize()) {
                drawRect(
                    Brush.linearGradient(
                        colors = listOf(markTop, markBottom),
                        start = Offset.Zero,
                        end = Offset(size.width * 0.85f, size.height),
                    ),
                )
                if (isSheet) {
                    val side = minOf(size.width, size.height) * 0.64f
                    val left = (size.width - side) / 2f
                    val top = (size.height - side) / 2f
                    rotate(degrees = -24f, pivot = center) {
                        val clipRegion = Path().apply {
                            moveTo(left, top)
                            lineTo(left + side * 0.94f, top)
                            lineTo(left + side * 0.94f, top + side * 0.38f)
                            lineTo(left + side * 0.80f, top + side * 0.38f)
                            lineTo(left + side * 0.80f, top + side * 0.70f)
                            lineTo(left + side * 0.58f, top + side * 0.70f)
                            lineTo(left + side * 0.58f, top + side)
                            lineTo(left, top + side)
                            close()
                        }
                        clipPath(clipRegion) {
                            val step = (side * 0.14f).coerceAtLeast(3.dp.toPx())
                            val barH = step * 0.34f
                            var y = top
                            while (y < top + side) {
                                drawRect(
                                    color = markGlyphColor.copy(alpha = 0.78f),
                                    topLeft = Offset(left, y),
                                    size = Size(side, barH),
                                )
                                y += step
                            }
                        }
                    }
                } else if (!isArtist) {
                    val maxR = minOf(size.width, size.height) * 0.34f
                    val minR = maxR * 0.28f
                    val ringCount = if (isTrack) 5 else 8
                    val ringStep = (maxR - minR) / ringCount
                    val strokeW = if (isTrack) 1.dp.toPx() else 1.25.dp.toPx()
                    for (i in 0 until ringCount) {
                        drawCircle(
                            color = markGlyphColor.copy(alpha = if (i % 2 == 0) 0.78f else 0.44f),
                            radius = minR + i * ringStep,
                            center = center,
                            style = Stroke(strokeW),
                        )
                    }
                }
            }
            if (isArtist) {
                val initial = remember(title) {
                    title.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "♪"
                }
                Text(
                    text = initial,
                    color = Color.White.copy(alpha = 0.92f),
                    fontSize = if (sampleSize <= 160) 18.sp else 34.sp,
                    fontWeight = FontWeight.Normal,
                    maxLines = 1,
                )
            }
        } else {
            if (!loaded) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(c.panel)
                        .background(c.foreground.copy(alpha = skeletonPulse.value * 0.38f)),
                )
            }
            AsyncImage(
                model = coverRequest(
                    url = source.url,
                    sampleSize = sampleSize,
                    placeholderCacheKey = source.placeholderCacheKey,
                    cacheKeyBase = source.cacheIdentityUrl,
                ),
                contentDescription = title,
                contentScale = ContentScale.Crop,
                alignment = if (isArtist) Alignment.Center else BiasAlignment(0f, -0.25f),
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = imageAlpha },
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
        if (!isTrack) {
            Box(
                Modifier
                    .fillMaxSize()
                    .border(0.75.dp, Color.White.copy(alpha = if (c.isLight) 0.08f else 0.10f), artworkShape),
            )
        }
    }
}

/**
 * Room 06.3 search entity card for artists (circular portrait with focus ring tightly following the avatar),
 * albums (square cover card), and playlists (square cover card).
 */
@Composable
internal fun SearchEntityCard(
    title: String,
    artwork: String,
    subtitle: String,
    portrait: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    entityType: String = if (portrait) "artist" else "album",
    onLongPress: (() -> Unit)? = null,
    artworkIcon: String? = null,
    cardWidth: Dp? = null,
    horizontal: Boolean = false,
    seedKey: String = title,
) {
    val c = LocalPrismColors.current
    val inTouchMode = rememberInTouchMode()
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val rawHovered by interaction.collectIsHoveredAsState()
    val hovered = rememberVisualHoverActive(rawHovered)
    val activeFocused = rememberVisualFocusActive(focused)
    val anchoredFocused = focused && !windowFocused && !inTouchMode
    val artworkShape = if (portrait) CircleShape else RoundedCornerShape(10.dp)
    val cardBg = when {
        activeFocused -> c.focus.copy(alpha = if (c.isLight) .07f else .09f)
        anchoredFocused -> c.focus.copy(alpha = .03f)
        hovered -> c.lift
        else -> Color.Transparent
    }

    val renderArtwork: @Composable (Modifier, Int) -> Unit = { artModifier, artSample ->
        when (artworkIcon) {
            null -> SearchArtworkMark(
                title = title,
                artwork = artwork,
                entityType = entityType,
                modifier = artModifier,
                sampleSize = artSample,
                seedKey = seedKey,
            )
            EASTER_EGG_ARTWORK_ICON -> Box(artModifier.clip(artworkShape)) {
                ShellvonAvatar(Modifier.fillMaxSize())
            }
            else -> Box(
                artModifier
                    .clip(artworkShape)
                    .background(c.lift),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(artworkIcon, Modifier.size(if (horizontal) 22.dp else 28.dp), c.accent)
            }
        }
    }

    if (horizontal) {
        Row(
            modifier
                .then(if (cardWidth != null) Modifier.width(cardWidth) else Modifier)
                .auraFocus(PrismCardShape, scale = CARD_FOCUS_SCALE, ring = c.focus)
                .hoverable(interaction)
                .onFocusChanged { focused = it.isFocused }
                .clip(PrismCardShape)
                .background(cardBg)
                .tvClickable(onClick, onLongPress, role = Role.Button)
                .padding(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            renderArtwork(Modifier.size(58.dp), 160)
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = title,
                    color = c.foreground,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 18.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.focusedMarquee(activeFocused),
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        color = c.muted,
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        return
    }

    // Artist circular portrait card: circular focus ring follows ONLY the circular avatar (no outer box).
    if (portrait) {
        val pressInteraction = remember { MutableInteractionSource() }
        Column(
            modifier
                .then(if (cardWidth != null) Modifier.width(cardWidth) else Modifier)
                .hoverable(interaction)
                .onFocusChanged { focused = it.isFocused }
                .tvClickable(
                    onClick = onClick,
                    onLongPress = onLongPress,
                    role = Role.Button,
                    interactionSource = pressInteraction,
                    indication = null,
                )
                .padding(horizontal = 4.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier
                    .fillMaxWidth(0.90f)
                    .aspectRatio(1f)
                    .cardFocusScale(activeFocused)
                    .drawBehind {
                        val ringColor = when {
                            activeFocused -> c.focus
                            anchoredFocused -> c.focus.copy(alpha = CARD_ANCHORED_RING_ALPHA)
                            hovered -> c.foreground.copy(alpha = CARD_ANCHORED_RING_ALPHA)
                            else -> Color.Transparent
                        }
                        if (ringColor != Color.Transparent) {
                            val strokePx = if (activeFocused) 2.5.dp.toPx() else 1.5.dp.toPx()
                            val offsetPx = 3.dp.toPx()
                            drawCircle(
                                color = ringColor,
                                radius = size.minDimension / 2f + offsetPx,
                                center = center,
                                style = Stroke(width = strokePx),
                            )
                        }
                    },
            ) {
                renderArtwork(
                    Modifier
                        .fillMaxSize()
                        .clip(artworkShape)
                        .indication(pressInteraction, LocalIndication.current),
                    280,
                )
            }
            Spacer(Modifier.height(9.dp))
            Text(
                text = title,
                color = c.foreground,
                fontSize = 14.sp,
                fontWeight = if (activeFocused) FontWeight.SemiBold else FontWeight.Medium,
                lineHeight = 18.sp,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusedMarquee(activeFocused),
            )
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    color = c.muted,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        return
    }

    // Album / Playlist square cover card
    val captionHeight = prismSheetCaptionHeight()
    Column(
        modifier
            .then(if (cardWidth != null) Modifier.width(cardWidth) else Modifier)
            .auraFocus(PrismCardShape, scale = CARD_FOCUS_SCALE, ring = c.focus)
            .hoverable(interaction)
            .onFocusChanged { focused = it.isFocused }
            .clip(PrismCardShape)
            .background(cardBg)
            .tvClickable(onClick, onLongPress, role = Role.Button)
            .padding(6.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        renderArtwork(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
            280,
        )
        Spacer(Modifier.height(8.dp))
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(min = captionHeight),
            horizontalAlignment = Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = title,
                color = c.foreground,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                lineHeight = 18.sp,
                textAlign = TextAlign.Start,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    color = c.muted,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    textAlign = TextAlign.Start,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun formatTrackDuration(seconds: Int): String {
    if (seconds <= 0) return ""
    val m = seconds / 60
    val s = seconds % 60
    return "%02d:%02d".format(m, s)
}

/**
 * Room 06.3 search track row (`.songrow`).
 * - Shows square cover, title with optional keyword highlight, `artist · source` subtitle.
 * - Preserves title, artist, and duration at all times; on TV focus (`!inTouchMode && onMore != null`),
 *   softly fades in a trailing「长按更多」hint after 450ms dwell (0ms disappear on blur) when row
 *   width has ample room (`!compact` and `>= 520.dp`), omitting it automatically on narrower rows.
 * - On touch/hover, displays the trailing `⋯` trigger button when [onMore] is provided.
 */
@Composable
internal fun SearchTrackRow(
    song: Song,
    onClick: () -> Unit,
    onMore: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    current: Boolean = false,
    local: Boolean = false,
    favorite: Boolean = false,
    showMv: Boolean = false,
    showDuration: Boolean = false,
    highlight: String = "",
    compact: Boolean = false,
    showAlbumColumn: Boolean = !compact,
    inlineLongPressHint: Boolean = true,
) {
    val c = LocalPrismColors.current
    val viewport = currentPrismViewport()
    val density = LocalDensity.current
    val inTouchMode = rememberInTouchMode()
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    var focused by remember { mutableStateOf(false) }
    var measuredRowWidth by remember { mutableStateOf<Dp?>(null) }
    val interaction = remember { MutableInteractionSource() }
    val rawHovered by interaction.collectIsHoveredAsState()
    val hovered = rememberVisualHoverActive(rawHovered)
    val activeFocused = rememberVisualFocusActive(focused)
    val anchoredFocused = focused && !windowFocused && !inTouchMode
    val rowShape = RoundedCornerShape(10.dp)
    val effectiveRowWidth = measuredRowWidth ?: viewport.pageBodyWidth
    val reserveInlineHintSlot = inlineLongPressHint &&
        !inTouchMode &&
        onMore != null &&
        !compact &&
        viewport.pageBodyWidth >= 520.dp &&
        effectiveRowWidth >= 520.dp
    val longPressHintAlpha = rememberDelayedFocusHint(
        activeFocused = activeFocused,
        enabled = reserveInlineHintSlot,
        delayMs = 450L,
    )
    val albumFitsWithHint = !reserveInlineHintSlot || effectiveRowWidth >= 680.dp

    val subtitle = remember(song.artist, song.sourceLabel) {
        listOf(song.artist.trim(), song.sourceLabel.trim())
            .filter { it.isNotBlank() }
            .joinToString(" · ")
    }
    val albumText = remember(song.album) {
        song.album.trim().takeIf { it.isNotBlank() && it != "未知专辑" }.orEmpty()
    }
    val durationLabel = remember(song.durationSeconds, showDuration) {
        if (showDuration) formatTrackDuration(song.durationSeconds.toInt()) else ""
    }
    val annotatedTitle = remember(song.title, highlight, current, activeFocused, c.accent) {
        val term = highlight.trim()
        val matchIdx = if (term.isNotEmpty() && !current) {
            song.title.indexOf(term, ignoreCase = true)
        } else -1
        if (matchIdx < 0) null
        else buildAnnotatedString {
            append(song.title.substring(0, matchIdx))
            withStyle(SpanStyle(color = c.accent, fontWeight = FontWeight.SemiBold)) {
                append(song.title.substring(matchIdx, matchIdx + term.length))
            }
            append(song.title.substring(matchIdx + term.length))
        }
    }

    val rowFill = when {
        activeFocused -> c.focus.copy(alpha = if (c.isLight) .07f else .09f)
        anchoredFocused -> c.focus.copy(alpha = .03f)
        current -> c.accent.copy(alpha = if (c.isLight) .09f else .10f)
        hovered -> c.lift
        else -> Color.Transparent
    }
    val titleColor = if (current) c.accent else c.foreground

    Row(
        modifier
            .heightIn(min = if (compact) 46.dp else 50.dp)
            .onSizeChanged { measuredRowWidth = with(density) { it.width.toDp() } }
            .hoverable(interaction)
            .auraFocus(rowShape, scale = 1f, ring = c.focus)
            .onFocusChanged { focused = it.isFocused }
            .clip(rowShape)
            .background(rowFill)
            .tvClickable(onClick = onClick, onLongPress = onMore, role = Role.Button)
            .padding(
                horizontal = if (compact) 6.dp else 8.dp,
                vertical = if (compact) 4.dp else 5.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 12.dp),
    ) {
        SearchArtworkMark(
            title = song.title,
            artwork = song.artwork,
            entityType = "music",
            modifier = Modifier.size(if (compact) 38.dp else 42.dp),
            sampleSize = 144,
            seedKey = song.key,
        )
        Column(
            Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (annotatedTitle != null) {
                Text(
                    text = annotatedTitle,
                    color = titleColor,
                    fontSize = if (compact) 13.5.sp else 14.5.sp,
                    fontWeight = if (current) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.focusedMarquee(activeFocused),
                )
            } else {
                Text(
                    text = song.title,
                    color = titleColor,
                    fontSize = if (compact) 13.5.sp else 14.5.sp,
                    fontWeight = if (current) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.focusedMarquee(activeFocused),
                )
            }
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    color = c.muted,
                    fontSize = if (compact) 11.5.sp else 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        // Secondary album column: keeps stable geometry (no focus-time shift).
        if (showAlbumColumn && albumText.isNotEmpty() && albumFitsWithHint) {
            Text(
                text = albumText,
                color = c.muted,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                modifier = Modifier.widthIn(max = if (effectiveRowWidth >= 680.dp) 168.dp else 140.dp),
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (local) {
                Text(
                    text = "本机",
                    color = c.muted,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(c.lift)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            if (showMv) {
                Text(
                    text = "MV",
                    color = c.muted,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .border(0.75.dp, c.line, RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                )
            }
            FavoriteHeartBadge(
                favorite = favorite,
                itemKey = song.key,
                color = c.accent,
                size = 12.dp,
            )
            if (current) {
                Row(
                    Modifier.height(12.dp),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Box(Modifier.width(2.dp).height(7.dp).clip(CircleShape).background(c.accent))
                    Box(Modifier.width(2.dp).height(12.dp).clip(CircleShape).background(c.accent))
                    Box(Modifier.width(2.dp).height(9.dp).clip(CircleShape).background(c.accent))
                }
            }
            if (durationLabel.isNotEmpty()) {
                Text(
                    text = durationLabel,
                    color = c.muted,
                    fontSize = 12.sp,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    softWrap = false,
                )
            }
            if (reserveInlineHintSlot) {
                // Minimum width scales with fontScale so duration stays aligned without clipping at 1.15x/1.30x.
                val hintSlotMinWidth = (52f * LocalDensity.current.fontScale.coerceAtLeast(1f)).dp
                Box(Modifier.widthIn(min = hintSlotMinWidth), contentAlignment = Alignment.CenterEnd) {
                    if (longPressHintAlpha > 0.001f) {
                        Text(
                            text = "长按更多",
                            color = c.muted.copy(alpha = 0.88f),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Normal,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.graphicsLayer { alpha = longPressHintAlpha },
                        )
                    }
                }
            }
            if ((inTouchMode || hovered) && onMore != null) {
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onMore),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph("more", Modifier.size(14.dp), c.muted)
                }
            }
        }
    }
}
