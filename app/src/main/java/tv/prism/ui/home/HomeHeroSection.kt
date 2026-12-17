package tv.prism.ui.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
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
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import java.util.Locale
import tv.prism.library.Song
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.PrismShellChromeMode
import tv.prism.ui.PrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.BalancedHeadlineText
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.NowPlayingBars
import tv.prism.ui.widgets.PrismDisplayFont
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.balanceCjkHeadline
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.headlineVisualUnits
import tv.prism.ui.widgets.rememberVisualFocusActive
import tv.prism.ui.widgets.tvClickable

private data class HeroHeadlineState(
    val songKey: String?,
    val displayTitle: String,
    val subtitle: String,
    val isSong: Boolean,
)

private fun computeHeroStageMinHeight(
    viewport: PrismViewport,
    isSparse: Boolean,
): Dp {
    val isShort = viewport.isShortHeight
    val isPortrait = viewport.isPortrait
    val isPortraitPhone = isPortrait && viewport.isCompactWidth
    if (isPortraitPhone) {
        return if (isSparse) {
            (viewport.availableHeight * 0.54f).coerceIn(240.dp, 424.dp)
        } else {
            (viewport.availableHeight * 0.40f).coerceIn(180.dp, 326.dp)
        }
    }
    if (isPortrait) {
        return (viewport.availableHeight * 0.38f).coerceIn(230.dp, 370.dp)
    }
    val chromeReserve = when {
        viewport.shellChromeMode == PrismShellChromeMode.HandsetBottomDock -> 112.dp
        isShort -> 46.dp
        else -> 52.dp
    }
    val availBodyH = (viewport.availableHeight - viewport.pagePaddingY * 2 - chromeReserve).coerceAtLeast(156.dp)
    if (isShort) {
        return (availBodyH - 68.dp).coerceIn(128.dp, 182.dp)
    }
    if (isSparse) {
        return (availBodyH * 0.65f).coerceIn(216.dp, 320.dp)
    }
    val cols = homeShelfVisibleColumns(viewport)
    val gap = homeShelfGap(viewport)
    val tileDp = ((viewport.pageBodyWidth - gap * (cols - 1)) / cols).coerceAtLeast(88.dp)
    val bottomReserve = tileDp + 126.dp
    return (availBodyH - bottomReserve).coerceIn(176.dp, 310.dp)
}

/**
 * Room 06.4 single-column editorial Home Hero (`.story64`):
 * - Sits cleanly over the full-bleed [HomeShellBackdropHost] backdrop (no floating jacket/vinyl).
 * - Landscape: left-aligned story (`~48%` width on TV/wide, slightly wider on compact/car split so
 *   transport controls fit on one line), vertically centered inside the hero stage.
 * - Portrait phone (`11-手机.png`): bottom-left aligned over the upper hero artwork backdrop.
 * - TV (`isTv`): `[Orb]` `播放页 ›` `♡` `队列` `···`.
 * - Non-TV (`!isTv`): `⏮` `[Orb]` `⏭` `播放页 ›` (or screen icon `< 660dp` / end on portrait phone)
 *   `♡` `队列` `···`.
 * - Empty queue (`song == null`): serif `今天听点什么？` + muted subtitle + `🔍 搜索音乐` + `去发现 ›`.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HomeHeroSection(
    resumePositionMs: Long,
    song: Song?,
    playing: Boolean,
    radioActive: Boolean,
    hasSources: Boolean,
    hasSearchSources: Boolean = true,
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
    playerButtonAnchor: FocusAnchor? = null,
    isSparse: Boolean = false,
    playbackFailed: Boolean = false,
    onPrevious: (() -> Unit)? = null,
    onNext: (() -> Unit)? = null,
    onOpenPlayer: ((FocusRequester?) -> Unit)? = null,
    onOpenSearch: (() -> Unit)? = null,
    onDiscover: (() -> Unit)? = null,
    sessionRestored: Boolean = false,
    fillStoryWidth: Boolean = false,
    rightTarget: (() -> Boolean)? = null,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val tier = LocalAuraVisualTier.current
    val reduceMotion = !LocalAuraMotion.current
    val density = LocalDensity.current
    val inTouchMode = rememberInTouchMode()
    val isShort = viewport.isShortHeight
    val isUltraShort = viewport.isUltraShortHeight
    val isPortrait = viewport.isPortrait
    val isPortraitPhone = isPortrait && viewport.isCompactWidth
    val isCompact = viewport.isCompactWidth || isShort
    val isTv = viewport.isTv
    val showTransportPrevNext = !isTv && onPrevious != null && onNext != null
    val iconOnlyPlayerBtn = isPortraitPhone || viewport.isIconOnlyHeroPlayer
    val disableTrackMotion = reduceMotion || tier == AuraVisualTier.Lite

    val prevFocus = remember { FocusRequester() }
    val nextFocus = remember { FocusRequester() }
    val fallbackPlayerBtnFocus = remember { FocusRequester() }
    val playerBtnFocus = playerButtonAnchor?.requester ?: fallbackPlayerBtnFocus
    val playerBtnFocusModifier = if (playerButtonAnchor != null) {
        Modifier.focusAnchor(playerButtonAnchor)
    } else {
        Modifier.focusRequester(playerBtnFocus)
    }
    val favoriteFocus = remember { FocusRequester() }
    val queueFocus = remember { FocusRequester() }
    val moreFocus = remember { FocusRequester() }
    val discoverBtnFocus = remember { FocusRequester() }

    val storyWidthFraction = when {
        fillStoryWidth || isPortrait -> 1f
        isShort && viewport.pageBodyWidth < 620.dp -> 0.78f
        isShort -> 0.56f
        viewport.pageBodyWidth < 680.dp -> 0.64f
        else -> 0.48f
    }
    val titleColWidthDp = (
        viewport.pageBodyWidth.value * if (fillStoryWidth) HOME_SHORT_WIDE_HERO_WEIGHT else storyWidthFraction
    ).coerceAtLeast(180f)
    val headlineSlidePx = with(density) { 4.dp.roundToPx() }
    val displayTitle = song?.title?.trim().takeIf { !it.isNullOrBlank() } ?: "今天听点什么？"
    val headlineState = remember(song?.key, displayTitle, song?.artist) {
        HeroHeadlineState(
            songKey = song?.key,
            displayTitle = displayTitle,
            subtitle = song?.artist?.ifBlank { "未知歌手" } ?: "搜索喜欢的歌曲、歌手或专辑。",
            isSong = song != null,
        )
    }

    val tightWideLandscape = !isShort && !isPortrait && viewport.isTightWideLandscape
    val orbSize = when {
        isShort -> 44.dp
        isPortraitPhone -> 46.dp
        tightWideLandscape -> 46.dp
        !isTv && viewport.isExpandedWidth -> 54.dp
        else -> 50.dp
    }
    val iconBtnSize = when {
        isPortraitPhone && viewport.isUltraNarrowWidth -> 39.dp
        isPortraitPhone -> 42.dp
        isShort -> 38.dp
        inTouchMode -> 44.dp
        else -> 40.dp
    }
    val iconGlyphSize = when {
        isShort -> 19.dp
        isPortraitPhone -> 20.dp
        else -> 21.dp
    }
    val primaryDiscoverOnly = song == null && hasSources && !hasSearchSources && onDiscover != null
    val primaryActionDesc = when {
        song != null && playing -> "暂停 ${song.title}"
        song != null && playbackFailed -> "重新播放 ${song.title}"
        song != null -> "继续播放 ${song.title}"
        primaryDiscoverOnly -> "发现音乐"
        hasSources -> "搜索音乐"
        else -> "添加音源"
    }

    val stageMinHeight = computeHeroStageMinHeight(viewport = viewport, isSparse = isSparse)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = stageMinHeight)
            .padding(
                top = if (isShort || tightWideLandscape) 0.dp else if (isPortraitPhone) 4.dp else 6.dp,
                bottom = if (isShort || tightWideLandscape) 4.dp else if (isPortraitPhone) 12.dp else 10.dp,
            ),
        contentAlignment = if (isPortrait) Alignment.BottomStart else Alignment.CenterStart,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(storyWidthFraction)
                .then(
                    if (!fillStoryWidth && !isPortrait && isShort) Modifier.widthIn(min = 328.dp) else Modifier,
                ),
            horizontalAlignment = Alignment.Start,
        ) {
            if (song != null) {
                HeroEyebrowRow(
                    playing = playing,
                    radioActive = radioActive,
                    playbackFailed = playbackFailed,
                    resumePositionMs = resumePositionMs,
                    sessionRestored = sessionRestored,
                    compact = isCompact,
                )
                Spacer(Modifier.height(if (isShort) 4.dp else if (isPortraitPhone) 7.dp else 9.dp))
            }

            AnimatedContent(
                targetState = headlineState,
                modifier = Modifier.fillMaxWidth(),
                transitionSpec = {
                    if (disableTrackMotion) {
                        EnterTransition.None togetherWith ExitTransition.None
                    } else {
                        (fadeIn(tween(220, easing = FastOutSlowInEasing)) +
                            slideInVertically(tween(220, easing = FastOutSlowInEasing)) { headlineSlidePx }) togetherWith
                            fadeOut(tween(140, easing = FastOutSlowInEasing))
                    } using SizeTransform(
                        clip = false,
                        sizeAnimationSpec = { _, _ ->
                            tween(durationMillis = if (disableTrackMotion) 0 else 220, easing = FastOutSlowInEasing)
                        },
                    )
                },
                contentAlignment = Alignment.TopStart,
                contentKey = { "${it.songKey ?: "__empty__"}|${it.displayTitle}|${it.subtitle}" },
                label = "home hero headline",
            ) { target ->
                val (mainTitle, versionTag, versionNote) = remember(target.displayTitle, target.isSong) {
                    if (target.isSong) splitHeroTitleVersionTag(target.displayTitle)
                    else HeroTitleParts(target.displayTitle)
                }
                val targetUnits = remember(mainTitle) { headlineVisualUnits(mainTitle) }
                val baseFontSize = resolveHeroTitleFontSize(
                    visualUnits = targetUnits,
                    isTv = isTv && viewport.isExpandedWidth && !isShort,
                    isExpandedLandscape = viewport.isExpandedWidth && !isShort && !isPortrait,
                    isShort = isShort,
                    isUltraShort = isUltraShort,
                    isPortrait = isPortrait,
                    isUltraNarrow = viewport.isUltraNarrowWidth,
                    isEmptyHeadline = !target.isSong,
                )
                val targetLineHeight = baseFontSize * if (isShort) 1.15f else 1.20f
                val targetMaxLines = when {
                    isUltraShort -> 1
                    !isShort && !isPortraitPhone && targetUnits > 36 -> 3
                    else -> 2
                }
                val estimatedUnitsPerLine = (titleColWidthDp / (with(density) { baseFontSize.toDp().value } * 0.54f))
                    .toInt()
                    .coerceIn(12, 32)

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.Start,
                ) {
                    if (versionTag != null) {
                        val balancedMain = remember(mainTitle, targetMaxLines, estimatedUnitsPerLine) {
                            if (targetMaxLines == 2) balanceCjkHeadline(mainTitle, estimatedUnitsPerLine)
                            else mainTitle
                        }
                        val annotated = remember(balancedMain, versionTag, baseFontSize, c.foreground, c.accent) {
                            buildAnnotatedString {
                                append(balancedMain)
                                withStyle(
                                    SpanStyle(
                                        color = c.accent,
                                        fontFamily = FontFamily.Serif,
                                        fontStyle = FontStyle.Italic,
                                        fontWeight = FontWeight.Normal,
                                        fontSize = baseFontSize * 0.52f,
                                        letterSpacing = (-0.3).sp,
                                    ),
                                ) {
                                    append("  ")
                                    append(versionTag)
                                }
                            }
                        }
                        Text(
                            text = annotated,
                            color = c.foreground,
                            fontFamily = if (baseFontSize >= 24.sp) PrismDisplayFont else FontFamily.SansSerif,
                            fontSize = baseFontSize,
                            lineHeight = targetLineHeight,
                            fontWeight = FontWeight.Bold,
                            maxLines = targetMaxLines,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(lineBreak = LineBreak.Heading),
                        )
                    } else {
                        BalancedHeadlineText(
                            text = mainTitle,
                            color = c.foreground,
                            fontFamily = if (baseFontSize >= 24.sp) PrismDisplayFont else FontFamily.SansSerif,
                            fontSize = baseFontSize,
                            lineHeight = targetLineHeight,
                            fontWeight = FontWeight.Bold,
                            maxLines = targetMaxLines,
                            estimatedUnitsPerLine = estimatedUnitsPerLine,
                        )
                    }

                    Spacer(Modifier.height(if (isShort) 3.dp else if (isPortraitPhone) 5.dp else 7.dp))

                    if (target.isSong) {
                        val heroSubtitle = if (versionNote != null && !target.subtitle.contains(versionNote, ignoreCase = true)) {
                            listOf(target.subtitle, versionNote).filter { it.isNotBlank() }.joinToString(" · ")
                        } else {
                            target.subtitle
                        }
                        Text(
                            text = heroSubtitle,
                            color = c.muted,
                            fontFamily = FontFamily.SansSerif,
                            fontSize = when {
                                isShort -> 15.sp
                                isPortraitPhone -> 17.sp
                                viewport.isExpandedWidth -> 20.sp
                                else -> 17.sp
                            },
                            fontWeight = FontWeight.Normal,
                            letterSpacing = 0.6.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        Text(
                            text = target.subtitle,
                            color = c.muted,
                            fontFamily = FontFamily.SansSerif,
                            fontSize = if (isShort) 13.sp else if (isPortraitPhone) 14.sp else 15.5.sp,
                            lineHeight = if (isShort) 19.sp else 23.sp,
                            fontWeight = FontWeight.Normal,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Spacer(Modifier.height(if (isShort) 10.dp else if (tightWideLandscape) 12.dp else if (isPortraitPhone) 15.dp else 18.dp))

            if (song != null) {
                val openPlayerAction: () -> Unit = {
                    if (onOpenPlayer != null) onOpenPlayer.invoke(playerBtnFocus) else onContinue()
                }
                if (isPortraitPhone && showTransportPrevNext && orbSize + iconBtnSize * 6 <= viewport.pageBodyWidth) {
                    // Portrait phone (11-手机.png): ⏮ [Orb] ⏭ ♡ 队列 ··· [Screen]
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        HeroMinimalIconButton(
                            icon = "prev",
                            description = "上一首",
                            active = false,
                            buttonSize = iconBtnSize,
                            iconSize = iconGlyphSize,
                            onClick = { onPrevious?.invoke() },
                            modifier = Modifier
                                .focusRequester(prevFocus)
                                .onFocusChanged { if (it.isFocused) onHeroFocusChanged(prevFocus) }
                                .focusProperties {
                                    left = FocusRequester.Cancel
                                    right = heroAnchor.requester
                                    upTarget()?.let { up = it }
                                }
                                .heroVerticalKeys(upTarget, downTarget),
                        )
                        HeroOrbButton(
                            icon = when {
                                playing -> "pause"
                                playbackFailed -> "refresh"
                                else -> "play"
                            },
                            description = primaryActionDesc,
                            orbSize = orbSize,
                            onClick = onContinue,
                            onLongPress = { onMoreClick(heroAnchor.requester) },
                            modifier = Modifier
                                .focusAnchor(heroAnchor)
                                .onFocusChanged { if (it.isFocused) onHeroFocusChanged(heroAnchor.requester) }
                                .focusProperties {
                                    left = prevFocus
                                    right = nextFocus
                                    upTarget()?.let { up = it }
                                }
                                .heroVerticalKeys(upTarget, downTarget),
                        )
                        HeroMinimalIconButton(
                            icon = "next",
                            description = "下一首",
                            active = false,
                            buttonSize = iconBtnSize,
                            iconSize = iconGlyphSize,
                            onClick = { onNext?.invoke() },
                            modifier = Modifier
                                .focusRequester(nextFocus)
                                .onFocusChanged { if (it.isFocused) onHeroFocusChanged(nextFocus) }
                                .focusProperties {
                                    left = heroAnchor.requester
                                    right = favoriteFocus
                                    upTarget()?.let { up = it }
                                }
                                .heroVerticalKeys(upTarget, downTarget),
                        )
                        HeroMinimalIconButton(
                            icon = if (favorite) "heartFilled" else "heart",
                            description = if (favorite) "取消收藏" else "收藏歌曲",
                            active = favorite,
                            buttonSize = iconBtnSize,
                            iconSize = iconGlyphSize,
                            onClick = onFavoriteClick,
                            modifier = Modifier
                                .focusRequester(favoriteFocus)
                                .onFocusChanged { if (it.isFocused) onHeroFocusChanged(favoriteFocus) }
                                .focusProperties {
                                    left = nextFocus
                                    right = queueFocus
                                    upTarget()?.let { up = it }
                                }
                                .heroVerticalKeys(upTarget, downTarget),
                        )
                        HeroMinimalIconButton(
                            icon = "queue",
                            description = "播放队列",
                            active = false,
                            buttonSize = iconBtnSize,
                            iconSize = iconGlyphSize,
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
                            buttonSize = iconBtnSize,
                            iconSize = iconGlyphSize,
                            onClick = { onMoreClick(moreFocus) },
                            modifier = Modifier
                                .focusRequester(moreFocus)
                                .onFocusChanged { if (it.isFocused) onHeroFocusChanged(moreFocus) }
                                .focusProperties {
                                    left = queueFocus
                                    right = playerBtnFocus
                                    upTarget()?.let { up = it }
                                }
                                .heroVerticalKeys(upTarget, downTarget),
                        )
                        HeroPlayerEntryButton(
                            compact = true,
                            iconOnly = true,
                            minHeight = iconBtnSize,
                            onClick = openPlayerAction,
                            modifier = Modifier
                                .then(playerBtnFocusModifier)
                                .onFocusChanged { if (it.isFocused) onHeroFocusChanged(playerBtnFocus) }
                                .focusProperties {
                                    left = moreFocus
                                    right = FocusRequester.Cancel
                                    upTarget()?.let { up = it }
                                }
                                .heroVerticalKeys(upTarget, downTarget),
                        )
                    }
                } else {
                    // TV (TV.png) & Car/Tablet/UltraNarrow (13/14/15-车机.png)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(if (isShort) 6.dp else if (showTransportPrevNext) 8.dp else 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (showTransportPrevNext) {
                            HeroMinimalIconButton(
                                icon = "prev",
                                description = "上一首",
                                active = false,
                                buttonSize = iconBtnSize,
                                iconSize = iconGlyphSize,
                                onClick = { onPrevious?.invoke() },
                                modifier = Modifier
                                    .focusRequester(prevFocus)
                                    .onFocusChanged { if (it.isFocused) onHeroFocusChanged(prevFocus) }
                                    .focusProperties {
                                        left = FocusRequester.Cancel
                                        right = heroAnchor.requester
                                        upTarget()?.let { up = it }
                                    }
                                    .heroVerticalKeys(upTarget, downTarget),
                            )
                        }

                        HeroOrbButton(
                            icon = when {
                                playing -> "pause"
                                playbackFailed -> "refresh"
                                else -> "play"
                            },
                            description = primaryActionDesc,
                            orbSize = orbSize,
                            onClick = onContinue,
                            onLongPress = { onMoreClick(heroAnchor.requester) },
                            modifier = Modifier
                                .focusAnchor(heroAnchor)
                                .onFocusChanged { if (it.isFocused) onHeroFocusChanged(heroAnchor.requester) }
                                .focusProperties {
                                    left = if (showTransportPrevNext) prevFocus else FocusRequester.Cancel
                                    right = if (showTransportPrevNext) nextFocus else playerBtnFocus
                                    upTarget()?.let { up = it }
                                }
                                .heroVerticalKeys(upTarget, downTarget),
                        )

                        if (showTransportPrevNext) {
                            HeroMinimalIconButton(
                                icon = "next",
                                description = "下一首",
                                active = false,
                                buttonSize = iconBtnSize,
                                iconSize = iconGlyphSize,
                                onClick = { onNext?.invoke() },
                                modifier = Modifier
                                    .focusRequester(nextFocus)
                                    .onFocusChanged { if (it.isFocused) onHeroFocusChanged(nextFocus) }
                                    .focusProperties {
                                        left = heroAnchor.requester
                                        right = playerBtnFocus
                                        upTarget()?.let { up = it }
                                    }
                                    .heroVerticalKeys(upTarget, downTarget),
                            )
                        }

                        HeroPlayerEntryButton(
                            compact = isCompact,
                            iconOnly = iconOnlyPlayerBtn,
                            minHeight = iconBtnSize,
                            onClick = openPlayerAction,
                            modifier = Modifier
                                .then(playerBtnFocusModifier)
                                .onFocusChanged { if (it.isFocused) onHeroFocusChanged(playerBtnFocus) }
                                .focusProperties {
                                    left = if (showTransportPrevNext) nextFocus else heroAnchor.requester
                                    right = favoriteFocus
                                    upTarget()?.let { up = it }
                                }
                                .heroVerticalKeys(upTarget, downTarget),
                        )

                        HeroMinimalIconButton(
                            icon = if (favorite) "heartFilled" else "heart",
                            description = if (favorite) "取消收藏" else "收藏歌曲",
                            active = favorite,
                            buttonSize = iconBtnSize,
                            iconSize = iconGlyphSize,
                            onClick = onFavoriteClick,
                            modifier = Modifier
                                .focusRequester(favoriteFocus)
                                .onFocusChanged { if (it.isFocused) onHeroFocusChanged(favoriteFocus) }
                                .focusProperties {
                                    left = playerBtnFocus
                                    right = queueFocus
                                    upTarget()?.let { up = it }
                                }
                                .heroVerticalKeys(upTarget, downTarget),
                        )

                        HeroMinimalIconButton(
                            icon = "queue",
                            description = "播放队列",
                            active = false,
                            buttonSize = iconBtnSize,
                            iconSize = iconGlyphSize,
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
                            buttonSize = iconBtnSize,
                            iconSize = iconGlyphSize,
                            onClick = { onMoreClick(moreFocus) },
                            modifier = Modifier
                                .focusRequester(moreFocus)
                                .onFocusChanged { if (it.isFocused) onHeroFocusChanged(moreFocus) }
                                .focusProperties {
                                    left = queueFocus
                                    if (rightTarget == null) right = FocusRequester.Cancel
                                    upTarget()?.let { up = it }
                                }
                                .then(
                                    if (rightTarget != null) {
                                        Modifier.onPreviewKeyEvent { event ->
                                            event.type == KeyEventType.KeyDown &&
                                                event.key == Key.DirectionRight &&
                                                rightTarget()
                                        }
                                    } else Modifier,
                                )
                                .heroVerticalKeys(upTarget, downTarget),
                        )
                    }
                }
            } else {
                // Empty Queue with active sources (07-空队列.png): [🔍 搜索音乐]  去发现 ›
                // When active sources have no search capability (e.g. chart-only), lead with [发现音乐] instead.
                val showSecondaryDiscover = hasSources && onDiscover != null && !primaryDiscoverOnly
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(if (isCompact) 8.dp else 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    HomePrimaryPill(
                        label = when {
                            primaryDiscoverOnly -> "发现音乐"
                            hasSources -> "搜索音乐"
                            else -> "添加音源"
                        },
                        icon = when {
                            primaryDiscoverOnly -> "discover"
                            hasSources -> "search"
                            else -> "plus"
                        },
                        playing = false,
                        compact = isCompact,
                        contentDesc = primaryActionDesc,
                        onClick = {
                            if (primaryDiscoverOnly) onDiscover?.invoke()
                            else (onOpenSearch ?: onContinue).invoke()
                        },
                        onLongPress = null,
                        onFocusStateChanged = { if (it) onHeroFocusChanged(heroAnchor.requester) },
                        modifier = Modifier
                            .focusAnchor(heroAnchor)
                            .focusProperties {
                                left = FocusRequester.Cancel
                                if (showSecondaryDiscover) right = discoverBtnFocus
                                else if (rightTarget == null) right = FocusRequester.Cancel
                                upTarget()?.let { up = it }
                            }
                            .then(
                                if (!showSecondaryDiscover && rightTarget != null) {
                                    Modifier.onPreviewKeyEvent { event ->
                                        event.type == KeyEventType.KeyDown &&
                                            event.key == Key.DirectionRight &&
                                            rightTarget()
                                    }
                                } else Modifier,
                            )
                            .heroVerticalKeys(upTarget, downTarget),
                    )
                    if (showSecondaryDiscover) {
                        HomeSubtleHelpLink(
                            label = "去发现",
                            compact = isCompact,
                            leadingIcon = null,
                            onClick = onDiscover!!,
                            modifier = Modifier
                                .focusRequester(discoverBtnFocus)
                                .onFocusChanged { if (it.isFocused) onHeroFocusChanged(discoverBtnFocus) }
                                .focusProperties {
                                    left = heroAnchor.requester
                                    if (rightTarget == null) right = FocusRequester.Cancel
                                    upTarget()?.let { up = it }
                                }
                                .then(
                                    if (rightTarget != null) {
                                        Modifier.onPreviewKeyEvent { event ->
                                            event.type == KeyEventType.KeyDown &&
                                                event.key == Key.DirectionRight &&
                                                rightTarget()
                                        }
                                    } else Modifier,
                                )
                                .heroVerticalKeys(upTarget, downTarget),
                        )
                    }
                }
            }
        }
    }
}

private fun resolveHeroTitleFontSize(
    visualUnits: Int,
    isTv: Boolean,
    isExpandedLandscape: Boolean,
    isShort: Boolean,
    isUltraShort: Boolean,
    isPortrait: Boolean,
    isUltraNarrow: Boolean,
    isEmptyHeadline: Boolean,
): TextUnit {
    if (isEmptyHeadline) {
        return when {
            isUltraShort -> 23.sp
            isShort -> 26.sp
            isPortrait && isUltraNarrow -> 26.sp
            isPortrait -> 34.sp
            isExpandedLandscape -> 45.sp
            else -> 36.sp
        }
    }
    return when {
        isUltraShort -> when {
            visualUnits > 24 -> 20.sp
            visualUnits > 14 -> 24.sp
            else -> 30.sp
        }
        isShort -> when {
            visualUnits > 28 -> 21.sp
            visualUnits > 14 -> 27.sp
            else -> 35.sp
        }
        isPortrait -> when {
            visualUnits > 48 -> 20.sp
            visualUnits > 28 -> 24.sp
            visualUnits > 14 -> 29.sp
            else -> if (isUltraNarrow) 30.sp else 42.sp
        }
        isTv -> when {
            visualUnits > 52 -> 24.sp
            visualUnits > 36 -> 27.sp
            visualUnits > 24 -> 32.sp
            visualUnits > 14 -> 36.sp
            visualUnits > 10 -> 48.sp
            else -> 58.sp
        }
        isExpandedLandscape -> when {
            visualUnits > 52 -> 24.sp
            visualUnits > 36 -> 27.sp
            visualUnits > 24 -> 31.sp
            visualUnits > 14 -> 35.sp
            visualUnits > 10 -> 45.sp
            else -> 54.sp
        }
        else -> when {
            visualUnits > 48 -> 22.sp
            visualUnits > 28 -> 25.sp
            visualUnits > 14 -> 30.sp
            else -> 40.sp
        }
    }
}

internal fun formatHeroResumeClock(ms: Long): String {
    val totalSeconds = ms.coerceAtLeast(0L) / 1000L
    return String.format(Locale.US, "%02d:%02d", totalSeconds / 60L, totalSeconds % 60L)
}

internal fun resolveHeroEyebrowText(
    song: Song?,
    playing: Boolean,
    radioActive: Boolean,
    playbackFailed: Boolean,
    resumePositionMs: Long,
    sessionRestored: Boolean,
): String = when {
    song == null -> ""
    playbackFailed -> "播放中断"
    playing && radioActive -> "极光电台 · 正在播放"
    playing -> "正在播放"
    resumePositionMs > 0L && sessionRestored -> "上次听到  ${formatHeroResumeClock(resumePositionMs)}"
    resumePositionMs > 0L -> "已暂停  ${formatHeroResumeClock(resumePositionMs)}"
    else -> "继续收听"
}

@Composable
private fun HeroEyebrowRow(
    playing: Boolean,
    radioActive: Boolean,
    playbackFailed: Boolean,
    resumePositionMs: Long,
    sessionRestored: Boolean,
    compact: Boolean,
) {
    val c = LocalPrismColors.current
    val statusText = when {
        playbackFailed -> "播放中断"
        playing && radioActive -> "极光电台 · 正在播放"
        playing -> "正在播放"
        resumePositionMs > 0L && sessionRestored -> "上次听到  ${formatHeroResumeClock(resumePositionMs)}"
        resumePositionMs > 0L -> "已暂停  ${formatHeroResumeClock(resumePositionMs)}"
        else -> "继续收听"
    }
    val statusTint = if (playbackFailed) c.danger else c.accent
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 7.dp else 8.dp),
    ) {
        NowPlayingBars(
            centered = true,
            color = statusTint,
            height = if (compact) 11.dp else 13.dp,
            barWidth = if (compact) 1.8.dp else 2.dp,
            active = playing && !playbackFailed,
        )
        Text(
            text = statusText,
            color = statusTint,
            fontFamily = FontFamily.SansSerif,
            fontSize = if (compact) 12.5.sp else 13.5.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.4.sp,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1,
        )
    }
}

/**
 * Room 06.4 `.orb`: high-contrast solid circular Play/Pause primary button (`c.strong` fill,
 * `c.onAccent` glyph, offset `c.focus` focus ring).
 */
@Composable
private fun HeroOrbButton(
    icon: String,
    description: String,
    orbSize: Dp,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    Box(
        modifier = modifier
            .size(orbSize)
            .auraFocus(shape = CircleShape, scale = 1f, ring = c.focus)
            .padding(2.dp)
            .clip(CircleShape)
            .background(c.strong)
            .semantics { contentDescription = description }
            .tvClickable(onClick = onClick, onLongPress = onLongPress, role = Role.Button),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(
            kind = icon,
            modifier = Modifier.size(orbSize * 0.44f),
            color = c.onAccent,
        )
    }
}

/**
 * Room 06.4 `.open64` player entry button:
 * - Standard wide (`iconOnly = false`): `播放页 ›` inline label.
 * - Compact / Phone / Car split (`iconOnly = true`): crisp monitor/screen icon matching
 *   `11-手机.png` and `15-车机分屏.png`.
 */
@Composable
private fun HeroPlayerEntryButton(
    compact: Boolean,
    iconOnly: Boolean,
    minHeight: Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    var rawFocused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(rawFocused)
    val shape = if (iconOnly) CircleShape else RoundedCornerShape(7.dp)
    val ink = if (visualFocused) c.foreground else c.foreground.copy(alpha = 0.90f)

    if (iconOnly) {
        Box(
            modifier = modifier
                .size(minHeight)
                .onFocusChanged { rawFocused = it.isFocused }
                .auraFocus(shape = CircleShape, scale = 1f, ring = c.focus)
                .padding(2.dp)
                .clip(CircleShape)
                .background(if (visualFocused) c.lift else Color.Transparent)
                .semantics { contentDescription = "打开播放页" }
                .tvClickable(onClick = onClick, role = Role.Button),
            contentAlignment = Alignment.Center,
        ) {
            PlayerScreenGlyph(
                color = ink,
                modifier = Modifier.size(if (compact) 19.dp else 21.dp),
            )
        }
        return
    }

    Row(
        modifier = modifier
            .heightIn(min = minHeight)
            .onFocusChanged { rawFocused = it.isFocused }
            .auraFocus(shape = shape, scale = 1f, ring = c.focus)
            .clip(shape)
            .background(if (visualFocused) c.lift else Color.Transparent)
            .semantics { contentDescription = "打开播放页" }
            .tvClickable(onClick = onClick, role = Role.Button)
            .padding(horizontal = if (compact) 8.dp else 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(
            text = "播放页",
            color = ink,
            fontFamily = FontFamily.SansSerif,
            fontSize = if (compact) 14.sp else 15.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
        Glyph(
            kind = "chevR",
            modifier = Modifier.size(if (compact) 12.dp else 13.dp),
            color = if (visualFocused) c.foreground else c.muted,
        )
    }
}

@Composable
private fun PlayerScreenGlyph(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier) {
        val s = size.minDimension
        val stroke = Stroke(width = s * 0.082f, cap = StrokeCap.Round)
        drawRoundRect(
            color = color,
            topLeft = Offset(s * 0.12f, s * 0.16f),
            size = Size(s * 0.76f, s * 0.56f),
            cornerRadius = CornerRadius(s * 0.06f),
            style = stroke,
        )
        drawLine(
            color = color,
            start = Offset(s * 0.33f, s * 0.86f),
            end = Offset(s * 0.67f, s * 0.86f),
            strokeWidth = s * 0.082f,
            cap = StrokeCap.Round,
        )
    }
}

/**
 * Signature Home primary CTA pill shared by [HomeHeroSection] (empty-queue state) and
 * [HomeEmptySourceCanvas] (`+ 添加音源` / `管理音源`).
 */
@Composable
internal fun HomePrimaryPill(
    label: String,
    icon: String,
    playing: Boolean,
    compact: Boolean,
    contentDesc: String,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)?,
    onFocusStateChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    pillHeight: Dp = if (compact) 38.dp else 44.dp,
    minPillWidth: Dp = if (compact) 112.dp else 128.dp,
    fontSize: TextUnit = if (compact) 14.sp else 15.5.sp,
    iconSize: Dp = if (compact) 15.dp else 17.dp,
    horizontalPadding: Dp = if (compact) 16.dp else 20.dp,
) {
    val c = LocalPrismColors.current
    val shape = RoundedCornerShape(50)

    Box(
        modifier = modifier
            .onFocusChanged { onFocusStateChanged(it.isFocused) }
            .auraFocus(shape = shape, scale = 1f, ring = c.focus)
            .padding(if (compact) 2.dp else 3.dp)
            .heightIn(min = pillHeight)
            .widthIn(min = minPillWidth)
            .clip(shape)
            .background(c.strong)
            .semantics { contentDescription = contentDesc }
            .tvClickable(onClick = onClick, onLongPress = onLongPress, role = Role.Button)
            .padding(
                horizontal = horizontalPadding,
                vertical = if (compact) 6.dp else 8.dp,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
        ) {
            Glyph(if (playing) "pause" else icon, Modifier.size(iconSize), c.onAccent)
            Text(
                text = label,
                color = c.onAccent,
                fontFamily = FontFamily.SansSerif,
                fontSize = fontSize,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Borderless minimalist circular icon button matching Room 06.4 `.controls64 .sphere`.
 */
@Composable
private fun HeroMinimalIconButton(
    icon: String,
    description: String,
    active: Boolean,
    buttonSize: Dp,
    iconSize: Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalPrismColors.current
    var rawFocused by remember { mutableStateOf(false) }
    val visualFocused = rememberVisualFocusActive(rawFocused)
    val tint = when {
        active -> c.accent
        visualFocused -> c.foreground
        else -> c.foreground.copy(alpha = 0.86f)
    }

    Box(
        modifier = modifier
            .size(buttonSize)
            .onFocusChanged { rawFocused = it.isFocused }
            .auraFocus(shape = CircleShape, scale = 1f, ring = c.focus)
            .padding(2.dp)
            .clip(CircleShape)
            .background(if (visualFocused) c.lift else Color.Transparent)
            .semantics {
                contentDescription = description
                if (active) selected = true
            }
            .tvClickable(onClick = onClick, role = Role.Button),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(icon, Modifier.size(iconSize), tint)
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
