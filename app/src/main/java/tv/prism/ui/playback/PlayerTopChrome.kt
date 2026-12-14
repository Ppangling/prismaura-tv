package tv.prism.ui.playback

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.playback.PlaybackPhase
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalPrismColors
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
    val shape = RoundedCornerShape(10.dp)
    val ringAlpha = if (anim.anchoredFocus) .24f else liftAmt
    val washAlpha = if (anim.anchoredFocus) .05f else .14f * focusAmt
    val tint = lerp(c.foreground.copy(alpha = .78f), c.accent, focusAmt)
    val hasText = !text.isNullOrBlank()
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
                val lift = if (anim.tier != AuraVisualTier.Lite && anim.motion) 1f + .035f * liftAmt else 1f
                val total = lift * anim.press.value
                scaleX = total
                scaleY = total
            }
            .clip(shape)
            .background(c.accent.copy(alpha = washAlpha))
            .then(
                if (ringAlpha > .01f) Modifier.border((1f + .75f * liftAmt).dp, c.accent.copy(alpha = ringAlpha), shape)
                else Modifier,
            )
            .then(
                if (enabled) {
                    Modifier.hoverable(anim.hoverInteraction)
                        .then(
                            if (!hasText || text != label) {
                                Modifier.semantics { contentDescription = label }
                            } else {
                                Modifier
                            },
                        )
                        .tvClickable(
                            onClick = {
                                anim.triggerPress()
                                onClick()
                            },
                            role = Role.Button,
                        )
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
                    fontWeight = FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            Glyph(icon, Modifier.size(if (height < 36.dp) 16.dp else 19.dp), tint)
        }
    }
}

@Composable
internal fun PlayerTopChrome(
    isTv: Boolean,
    touchFirst: Boolean,
    showQuietBack: Boolean,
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
    hasMv: Boolean,
    mvResolving: Boolean,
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
) {
    val c = LocalPrismColors.current
    val ultraNarrow = innerWidth < 460.dp
    val showTextLabels = !narrowChrome
    val showBackLabel = !ultraNarrow
    val showQueueCount = queueSize > 0 && innerWidth >= (if (hasMv) 420.dp else 360.dp)
    val topActionHeight = when {
        innerWidth < 310.dp -> 34.dp
        ultraNarrow || ultraShort -> 36.dp
        touchFirst -> 42.dp
        else -> 38.dp
    }
    val topActionGap = when {
        innerWidth < 310.dp -> 2.dp
        ultraNarrow -> 4.dp
        narrowChrome -> 6.dp
        else -> 8.dp
    }
    val backSlotWidth = when {
        showBackLabel -> 72.dp
        innerWidth < 310.dp -> 34.dp
        ultraNarrow || ultraShort -> 38.dp
        touchFirst -> 44.dp
        else -> 40.dp
    }
    val resolvedCenterStatus = when {
        centerHint.isNotBlank() -> centerHint
        ultraNarrow -> ""
        phase.loading -> "缓冲中"
        !playing -> "已暂停"
        else -> "正在播放"
    }
    val centerColor = when {
        centerHintIsAlert -> c.foreground
        centerHint.isNotBlank() -> c.accent
        else -> c.muted.copy(alpha = .82f)
    }

    Box(
        Modifier
            .fillMaxWidth()
            .then(topChromeInsets)
            .padding(start = effPadX, end = effPadX, top = effPadTop, bottom = effPadTop)
            .graphicsLayer { alpha = controlsAlpha() }
            .then(controlSemantics),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isTv || showQuietBack) {
                Box(
                    Modifier.widthIn(min = backSlotWidth).height(topActionHeight),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (showQuietBack) {
                        PlayerQuietBackButton(
                            onClick = onBack,
                            enabled = chromeEnabled,
                            showLabel = showBackLabel,
                        )
                    }
                }
                Spacer(Modifier.width(if (ultraNarrow) 4.dp else 8.dp))
            }
            if (showQueueCount) {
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
                    if (!isTv && !narrowChrome) {
                        Glyph("list", Modifier.size(14.dp), c.foreground.copy(alpha = .66f))
                    }
                    Text(
                        "${queueIndex + 1} / $queueSize",
                        color = c.foreground.copy(alpha = .70f),
                        fontSize = 12.5.sp,
                        letterSpacing = .5.sp,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            if (hasMv) {
                PlayerBorderlessAction(
                    icon = "mv",
                    label = if (mvResolving) "正在解析 MV" else "MV",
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
                            left = FocusRequester.Cancel
                            down = railFocus
                            right = immersiveFocus
                        },
                )
                Spacer(Modifier.width(topActionGap))
            }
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
                        down = railFocus
                        left = if (hasMv) mvFocus else FocusRequester.Cancel
                        right = galleryFocus
                    },
            )
            Spacer(Modifier.width(topActionGap))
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
                        down = railFocus
                        left = immersiveFocus
                        right = dotsFocus
                    },
            )
            Spacer(Modifier.width(topActionGap))
            PlayerBorderlessAction(
                icon = "more",
                label = "更多",
                onClick = onOpenMoreMenu,
                text = if (showTextLabels && isTv) "更多" else null,
                height = topActionHeight,
                enabled = chromeEnabled,
                onFocused = { onTopControl("more") },
                modifier = Modifier
                    .focusRequester(dotsFocus)
                    .then(rememberControl(dotsFocus))
                    .then(controlFocus)
                    .onFocusChanged { onSlotFocusChanged(PlayerFocusedSlot.More, it.isFocused) }
                    .focusProperties {
                        down = railFocus
                        left = galleryFocus
                        right = FocusRequester.Cancel
                    },
            )
        }

        if (resolvedCenterStatus.isNotBlank()) {
            Text(
                text = resolvedCenterStatus,
                color = centerColor,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = .6.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .align(Alignment.Center)
                    .widthIn(max = (innerWidth * 0.36f).coerceAtLeast(120.dp)),
            )
        }
    }
}
