package tv.prism.ui.playback

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import tv.prism.ui.LocalPrismViewport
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.tv.material3.Text
import tv.prism.playback.PlaybackPhase
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismActionMenu
import tv.prism.ui.widgets.PrismMenuAction
import tv.prism.ui.widgets.pointerTapWithPress
import tv.prism.ui.widgets.tvClickable

/**
 * Room-04 borderless icon + optional label action button used by the player top bar
 * and the bottom-right playback mode toggle (zero capsule fill or border at rest).
 */
@Composable
internal fun PlayerBorderlessAction(
    icon: String,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    text: String? = null,
    height: Dp = 40.dp,
    enabled: Boolean = true,
    onFocused: () -> Unit = {},
    iconOnlyCircle: Boolean = false,
    alert: Boolean = false,
) {
    val c = LocalPrismColors.current
    var focused by remember { mutableStateOf(false) }
    val anim = rememberTransportButtonMotion(
        focused = focused,
        enabled = enabled,
        animDurationMs = 150,
        label = "borderless action focus",
    )
    val focusAmt = anim.focusAmt.value
    val liftAmt = anim.liftAmt.value
    val hasText = !text.isNullOrBlank()
    val shape = if (!hasText && iconOnlyCircle) CircleShape else RoundedCornerShape(10.dp)
    val ringAlpha = if (anim.anchoredFocus) .24f else liftAmt
    val washAlpha = if (anim.anchoredFocus) .03f else (if (c.isLight) .055f else .075f) * focusAmt
    val tint = lerp(if (alert) playerAlertTextColor(c) else c.foreground.copy(alpha = .80f), c.focus, focusAmt)
    Box(
        modifier
            .height(height)
            .widthIn(min = height)
            .then(if (!enabled) Modifier.focusProperties { canFocus = false } else Modifier)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused && enabled) onFocused()
            }
            .graphicsLayer {
                scaleX = anim.press.value
                scaleY = anim.press.value
            }
            .clip(shape)
            .background(c.focus.copy(alpha = washAlpha))
            .then(
                if (ringAlpha > .01f) Modifier.border(if (anim.anchoredFocus) 1.dp else 2.dp, c.focus.copy(alpha = ringAlpha), shape)
                else Modifier,
            )
            .then(
                if (enabled) {
                    Modifier.hoverable(anim.hoverInteraction)
                        .tvClickable(
                            onClick = {
                                anim.triggerPress()
                                onClick()
                            },
                            role = Role.Button,
                        )
                        .semantics { contentDescription = label }
                } else {
                    Modifier.clearAndSetSemantics { }
                },
            )
            .padding(horizontal = if (hasText) 10.dp else 0.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (hasText) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Glyph(icon, Modifier.size(16.dp), tint)
                Text(
                    text = text!!,
                    color = tint,
                    fontSize = 13.sp,
                    fontFamily = FontFamily.SansSerif,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
        } else {
            val glyphSize = when {
                height < 36.dp -> 16.dp
                iconOnlyCircle -> 20.dp
                else -> 19.dp
            }
            Glyph(icon, Modifier.size(glyphSize), tint)
        }
    }
}

@Composable
internal fun PlayerTopChrome(
    isTv: Boolean,
    touchFirst: Boolean,
    innerWidth: Dp,
    ultraShort: Boolean = false,
    narrowChrome: Boolean,
    effPadX: Dp,
    effPadTop: Dp,
    topChromeInsets: Modifier,
    controlsAlpha: () -> Float,
    controlSemantics: Modifier,
    controlFocus: Modifier,
    chromeEnabled: Boolean,
    queueIndex: Int,
    queueSize: Int,
    playing: Boolean,
    phase: PlaybackPhase,
    centerHint: String,
    centerHintIsAlert: Boolean,
    suppressDefaultStatus: Boolean = false,
    hasMv: Boolean,
    mvResolving: Boolean,
    mvFailed: Boolean,
    mvFocus: FocusRequester,
    immersiveFocus: FocusRequester,
    galleryFocus: FocusRequester,
    dotsFocus: FocusRequester,
    railFocus: FocusRequester,
    rememberControl: (FocusRequester) -> Modifier,
    onBack: () -> Unit,
    onQueue: () -> Unit,
    onMv: () -> Unit,
    onOpenImmersion: () -> Unit,
    onOpenGallery: () -> Unit,
    onOpenMoreMenu: () -> Unit,
    onTopControl: (String) -> Unit,
    onSlotFocusChanged: (PlayerFocusedSlot, Boolean) -> Unit,
    showTopFavorite: Boolean = false,
    favorite: Boolean = false,
    favFocus: FocusRequester? = null,
    onFavorite: (() -> Unit)? = null,
    showPortraitLyricToggle: Boolean = false,
    showingLyrics: Boolean = false,
    portraitToggleFocus: FocusRequester? = null,
    onTogglePortraitLyrics: (() -> Unit)? = null,
    onOpenViews: (() -> Unit)? = null,
    viewsFocus: FocusRequester = immersiveFocus,
    downTargetFocus: FocusRequester = railFocus,
) {
    val c = LocalPrismColors.current
    val touchTarget = LocalPrismViewport.current.playerTouchTarget
    val ultraNarrow = innerWidth < 460.dp
    val tightChrome = ultraNarrow || narrowChrome
    val showTextLabels = !tightChrome && !ultraShort
    val showBackLabel = !ultraNarrow
    val showTopFavAction = showTopFavorite && onFavorite != null
    val showQueueCount = !showTopFavAction && !(tightChrome && centerHint.isNotBlank()) && queueSize > 0 && innerWidth >= (if (hasMv) 380.dp else 320.dp)
    val showPortraitToggle = showPortraitLyricToggle && onTogglePortraitLyrics != null
    val useUnifiedViews = onOpenViews != null
    val rightActionCount = (if (hasMv) 1 else 0) +
        (if (showPortraitToggle) 1 else 0) +
        (if (useUnifiedViews) 1 else 2) + 1
    val totalTopActions = 1 + (if (showTopFavAction) 1 else 0) + rightActionCount
    val crowdedNarrowTouch = touchFirst && innerWidth <= 340.dp && totalTopActions >= 5
    val topActionHeight = when {
        crowdedNarrowTouch -> 36.dp
        touchFirst -> 44.dp
        ultraShort -> 38.dp
        else -> 40.dp
    }
    /* Design spec: `更多` minimum 40x40dp (48dp on touch-first/car) with 5dp outer ring clearance. */
    val moreButtonSize = when {
        crowdedNarrowTouch -> 38.dp
        touchFirst -> touchTarget
        else -> maxOf(40.dp, topActionHeight)
    }
    val topActionGap = when {
        crowdedNarrowTouch -> 2.dp
        innerWidth < 340.dp -> 4.dp
        ultraNarrow -> 6.dp
        narrowChrome -> 6.dp
        else -> 8.dp
    }
    val backSlotWidth = when {
        showBackLabel -> 72.dp
        crowdedNarrowTouch -> 38.dp
        touchFirst -> touchTarget
        else -> 40.dp
    }
    val resolvedCenterStatus = when {
        centerHint.isNotBlank() -> centerHint
        suppressDefaultStatus || tightChrome -> ""
        phase.loading -> "缓冲中"
        !playing -> "已暂停"
        else -> "正在播放"
    }
    val centerColor = when {
        centerHintIsAlert -> c.foreground
        centerHint.isNotBlank() -> c.accent
        else -> c.muted.copy(alpha = .82f)
    }
    val firstRightFocus: FocusRequester = when {
        hasMv -> mvFocus
        showPortraitToggle && portraitToggleFocus != null -> portraitToggleFocus
        useUnifiedViews -> viewsFocus
        else -> immersiveFocus
    }
    val leftOfViews: FocusRequester = when {
        showPortraitToggle && portraitToggleFocus != null -> portraitToggleFocus
        hasMv -> mvFocus
        showTopFavAction && favFocus != null -> favFocus
        else -> FocusRequester.Cancel
    }

    Box(
        Modifier
            .fillMaxWidth()
            .zIndex(2f)
            .then(topChromeInsets)
            .padding(start = effPadX, end = effPadX, top = effPadTop, bottom = effPadTop)
            .graphicsLayer { alpha = controlsAlpha() }
            .then(controlSemantics),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (ultraNarrow) 4.dp else 8.dp),
            ) {
                Box(
                    Modifier.widthIn(min = backSlotWidth).height(moreButtonSize),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    PlayerQuietBackButton(
                        onClick = onBack,
                        enabled = chromeEnabled,
                        showLabel = showBackLabel,
                        touchTarget = touchFirst && !crowdedNarrowTouch,
                    )
                }
                if (showTopFavAction) {
                    val topFavMod = Modifier
                        .then(if (favFocus != null) Modifier.focusRequester(favFocus).then(rememberControl(favFocus)) else Modifier)
                        .then(controlFocus)
                        .onFocusChanged { onSlotFocusChanged(PlayerFocusedSlot.Favorite, it.isFocused) }
                        .focusProperties {
                            left = FocusRequester.Cancel
                            right = firstRightFocus
                            down = downTargetFocus
                        }
                    PlayerIcon(
                        icon = if (favorite) "heartFilled" else "heart",
                        label = if (favorite) "取消收藏" else "收藏",
                        onClick = onFavorite,
                        active = favorite,
                        onFocused = { onTopControl("fav") },
                        size = moreButtonSize,
                        enabled = chromeEnabled,
                        modifier = topFavMod,
                    )
                } else if (showQueueCount) {
                    val queueClickable = !isTv && chromeEnabled
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .then(
                                if (queueClickable) {
                                    Modifier.focusProperties { canFocus = false }
                                        .semantics(mergeDescendants = true) {
                                            role = Role.Button
                                            contentDescription = "播放队列 ${queueIndex + 1} / $queueSize"
                                            onClick { onQueue(); true }
                                        }
                                        .pointerTapWithPress { onQueue() }
                                        .padding(horizontal = 6.dp, vertical = 4.dp)
                                } else Modifier,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (!narrowChrome) {
                            Glyph("queue", Modifier.size(14.dp), c.foreground.copy(alpha = .66f))
                        }
                        val spaciousTv = !tightChrome && !ultraShort
                        Text(
                            "${queueIndex + 1} / $queueSize",
                            color = c.foreground.copy(alpha = if (spaciousTv) .78f else .70f),
                            fontSize = if (spaciousTv) 14.sp else 12.5.sp,
                            fontFamily = FontFamily.SansSerif,
                            fontWeight = FontWeight.Medium,
                            letterSpacing = .5.sp,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                            maxLines = 1,
                        )
                    }
                }
            }
            Box(
                Modifier
                    .weight(1f)
                    .padding(horizontal = if (ultraNarrow) 2.dp else 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (!ultraNarrow && resolvedCenterStatus.isNotBlank()) {
                    val spaciousCenter = !tightChrome && !ultraShort
                    Text(
                        text = resolvedCenterStatus,
                        color = centerColor,
                        fontSize = if (spaciousCenter) 15.sp else 14.sp,
                        fontFamily = FontFamily.SansSerif,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = .6.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            Row(
                Modifier.padding(end = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(topActionGap),
            ) {
                if (hasMv) {
                    PlayerBorderlessAction(
                        icon = "mv",
                        label = when {
                            mvResolving -> "正在解析 MV"
                            mvFailed -> "MV 暂不可用，重试"
                            else -> "MV"
                        },
                        alert = mvFailed,
                        onClick = onMv,
                        text = if (showTextLabels) (if (mvResolving) "…" else "MV") else null,
                        height = topActionHeight,
                        enabled = chromeEnabled,
                        onFocused = { onTopControl("mv") },
                        modifier = Modifier
                            .focusRequester(mvFocus)
                            .then(rememberControl(mvFocus))
                            .then(controlFocus)
                            .onFocusChanged { onSlotFocusChanged(PlayerFocusedSlot.Mv, it.isFocused) }
                            .focusProperties {
                                left = if (showTopFavAction && favFocus != null) favFocus else FocusRequester.Cancel
                                down = downTargetFocus
                                right = when {
                                    showPortraitToggle && portraitToggleFocus != null -> portraitToggleFocus
                                    useUnifiedViews -> viewsFocus
                                    else -> immersiveFocus
                                }
                            },
                    )
                }
                if (showPortraitToggle) {
                    val toggleMod = Modifier
                        .then(if (portraitToggleFocus != null) Modifier.focusRequester(portraitToggleFocus).then(rememberControl(portraitToggleFocus)) else Modifier)
                        .then(controlFocus)
                        .onFocusChanged { onSlotFocusChanged(PlayerFocusedSlot.PortraitLyricsToggle, it.isFocused) }
                        .focusProperties {
                            down = downTargetFocus
                            left = when {
                                hasMv -> mvFocus
                                showTopFavAction && favFocus != null -> favFocus
                                else -> FocusRequester.Cancel
                            }
                            right = if (useUnifiedViews) viewsFocus else immersiveFocus
                        }
                    PlayerBorderlessAction(
                        icon = if (showingLyrics) "album" else "lyric",
                        label = "切换封面与歌词",
                        onClick = onTogglePortraitLyrics,
                        text = null,
                        height = topActionHeight,
                        enabled = chromeEnabled,
                        iconOnlyCircle = true,
                        onFocused = { onTopControl("toggle") },
                        modifier = toggleMod,
                    )
                }
                if (useUnifiedViews) {
                    PlayerBorderlessAction(
                        icon = "gallery",
                        label = "视图",
                        onClick = onOpenViews,
                        text = if (showTextLabels) "视图" else null,
                        height = topActionHeight,
                        enabled = chromeEnabled,
                        iconOnlyCircle = !showTextLabels,
                        onFocused = { onTopControl("views") },
                        modifier = Modifier
                            .focusRequester(viewsFocus)
                            .then(rememberControl(viewsFocus))
                            .then(controlFocus)
                            .onFocusChanged { onSlotFocusChanged(PlayerFocusedSlot.Views, it.isFocused) }
                            .focusProperties {
                                down = downTargetFocus
                                left = leftOfViews
                                right = dotsFocus
                            },
                    )
                } else {
                    PlayerBorderlessAction(
                        icon = "immersion",
                        label = "沉浸",
                        onClick = onOpenImmersion,
                        text = if (showTextLabels) "沉浸" else null,
                        height = topActionHeight,
                        enabled = chromeEnabled,
                        onFocused = { onTopControl("immersive") },
                        modifier = Modifier
                            .focusRequester(immersiveFocus)
                            .then(rememberControl(immersiveFocus))
                            .then(controlFocus)
                            .onFocusChanged { onSlotFocusChanged(PlayerFocusedSlot.Immersion, it.isFocused) }
                            .focusProperties {
                                down = downTargetFocus
                                left = leftOfViews
                                right = galleryFocus
                            },
                    )
                    PlayerBorderlessAction(
                        icon = "gallery",
                        label = "画框",
                        onClick = onOpenGallery,
                        text = if (showTextLabels) "画框" else null,
                        height = topActionHeight,
                        enabled = chromeEnabled,
                        onFocused = { onTopControl("gallery") },
                        modifier = Modifier
                            .focusRequester(galleryFocus)
                            .then(rememberControl(galleryFocus))
                            .then(controlFocus)
                            .onFocusChanged { onSlotFocusChanged(PlayerFocusedSlot.Gallery, it.isFocused) }
                            .focusProperties {
                                down = downTargetFocus
                                left = immersiveFocus
                                right = dotsFocus
                            },
                    )
                }
                PlayerBorderlessAction(
                    icon = "more",
                    label = "更多",
                    onClick = onOpenMoreMenu,
                    text = null,
                    height = moreButtonSize,
                    enabled = chromeEnabled,
                    iconOnlyCircle = true,
                    onFocused = { onTopControl("more") },
                    modifier = Modifier
                        .focusRequester(dotsFocus)
                        .then(rememberControl(dotsFocus))
                        .then(controlFocus)
                        .onFocusChanged { onSlotFocusChanged(PlayerFocusedSlot.More, it.isFocused) }
                        .focusProperties {
                            down = downTargetFocus
                            left = if (useUnifiedViews) viewsFocus else galleryFocus
                            right = FocusRequester.Cancel
                        },
                )
            }
        }
        if (ultraNarrow && resolvedCenterStatus.isNotBlank()) {
            Text(
                text = resolvedCenterStatus,
                modifier = Modifier.fillMaxWidth().padding(top = moreButtonSize),
                color = centerColor,
                fontSize = 14.sp,
                lineHeight = 18.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
internal fun PlayerViewsMenu(
    galleryStyle: String,
    onDismiss: () -> Unit,
    onOpenImmersion: () -> Unit,
    onOpenGallery: () -> Unit,
    onScreenOff: () -> Unit,
) {
    PrismActionMenu(
        title = "视图",
        subtitle = "选择播放画面模式",
        onDismiss = onDismiss,
        actions = listOf(
            PrismMenuAction(
                label = "标准播放",
                icon = "album",
                active = true,
            ) {
                onDismiss()
            },
            PrismMenuAction(
                label = "沉浸歌词",
                icon = "immersion",
                description = "全屏居中歌词",
                navigates = true,
            ) {
                onDismiss()
                onOpenImmersion()
            },
            PrismMenuAction(
                label = "氛围画框",
                icon = "gallery",
                description = galleryStyleOf(galleryStyle).label,
                navigates = true,
            ) {
                onDismiss()
                onOpenGallery()
            },
            PrismMenuAction(
                label = "纯黑熄屏",
                icon = "bulbOff",
                description = "纯黑省电 · 任意键唤醒",
                navigates = true,
            ) {
                onDismiss()
                onScreenOff()
            },
        ),
    )
}
