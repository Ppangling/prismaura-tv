package tv.prism.ui.playback

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.playback.PlaybackMode
import tv.prism.playback.PlaybackPhase
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.rememberVisualFocusActive

internal enum class PlayerFocusedSlot {
    Mv,
    Immersion,
    Gallery,
    Rail,
    Favorite,
    Previous,
    Play,
    Next,
    OtherSources,
    Queue,
    PlayMode,
    More,
}

internal fun playbackModeIcon(mode: PlaybackMode): String = when (mode) {
    PlaybackMode.SEQUENTIAL -> "list"
    PlaybackMode.REPEAT_ALL -> "repeat"
    PlaybackMode.REPEAT_ONE -> "repeatOne"
    PlaybackMode.SHUFFLE -> "shuffle"
}

internal fun derivePlayerFocusHint(
    slot: PlayerFocusedSlot?,
    inTouchMode: Boolean,
    supportsSeek: Boolean,
    playAction: String,
    favorite: Boolean,
    playMode: PlaybackMode = PlaybackMode.SEQUENTIAL,
    mvResolving: Boolean,
    galleryStyle: String,
    plainLyrics: Boolean,
): String {
    if (inTouchMode) return ""
    return when (slot) {
        PlayerFocusedSlot.Mv -> if (mvResolving) "正在解析 MV" else "观看 MV"
        PlayerFocusedSlot.Immersion -> if (plainLyrics) "沉浸播放 · 可用 ↑ ↓ 浏览歌词" else "沉浸播放 · 纯享居中歌词"
        PlayerFocusedSlot.Gallery -> galleryStyleOf(galleryStyle).focusHint
        PlayerFocusedSlot.Rail -> if (supportsSeek) {
            "← → 调进度 · 确定$playAction"
        } else {
            "确定$playAction"
        }
        PlayerFocusedSlot.Favorite -> if (favorite) "取消收藏" else "收藏"
        PlayerFocusedSlot.Previous -> "上一首"
        PlayerFocusedSlot.Play -> playAction
        PlayerFocusedSlot.Next -> "下一首"
        PlayerFocusedSlot.OtherSources -> "其他音源 · 切换可播放来源"
        PlayerFocusedSlot.Queue -> "接下来播放 · 查看队列"
        PlayerFocusedSlot.PlayMode -> "播放模式 · ${playMode.label}"
        PlayerFocusedSlot.More -> "更多 · 歌手、专辑、音质与歌词"
        null -> ""
    }
}

@Composable
internal fun BoxScope.PlayerTransportDeck(
    songKey: String?,
    visualModeKey: Any,
    touchFirst: Boolean,
    touchUi: Boolean,
    innerWidth: Dp,
    ultraShort: Boolean = false,
    narrowChrome: Boolean,
    effPadX: Dp,
    effPadBottom: Dp,
    bottomChromeInsets: Modifier,
    controlsAlpha: () -> Float,
    controlSemantics: Modifier,
    controlFocus: Modifier,
    chromeEnabled: Boolean,
    supportsSeek: Boolean,
    streamSeekable: Boolean,
    duration: Long,
    position: () -> Long,
    transportClock: State<Long>,
    preview: MutableState<Long?>,
    seekKey: Key?,
    draggingRail: Boolean,
    onDraggingRailChange: (Boolean) -> Unit,
    progressFocused: Boolean,
    onProgressFocusedChange: (Boolean) -> Unit,
    onPlayFocusedChange: (Boolean) -> Unit,
    playing: Boolean,
    playMode: PlaybackMode,
    visible: Boolean,
    controlsVisible: Boolean,
    favorite: Boolean,
    phase: PlaybackPhase,
    playbackDetail: String,
    playAction: String,
    topControl: String,
    hasMv: Boolean,
    railFocus: FocusRequester,
    favFocus: FocusRequester,
    prevFocus: FocusRequester,
    playFocus: FocusRequester,
    nextFocus: FocusRequester,
    otherSourceFocus: FocusRequester,
    queueFocus: FocusRequester,
    modeFocus: FocusRequester,
    dotsFocus: FocusRequester,
    mvFocus: FocusRequester,
    immersiveFocus: FocusRequester,
    galleryFocus: FocusRequester,
    rememberControl: (FocusRequester) -> Modifier,
    commitSeek: (Long) -> Unit,
    onInteraction: () -> Unit,
    onSlotFocusChanged: (PlayerFocusedSlot, Boolean) -> Unit,
    onPlay: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onFavorite: () -> Unit,
    onQueue: () -> Unit,
    onCycleMode: () -> Unit,
    onOtherSources: (() -> Unit)?,
) {
    val c = LocalPrismColors.current
    val visualProgressFocused = rememberVisualFocusActive(progressFocused)
    val currentDuration by rememberUpdatedState(duration)
    val currentChromeEnabled by rememberUpdatedState(chromeEnabled)
    val currentSupportsSeek by rememberUpdatedState(supportsSeek)
    val currentSeekKey by rememberUpdatedState(seekKey)
    val currentCommitSeek by rememberUpdatedState(commitSeek)
    val currentOnDraggingRailChange by rememberUpdatedState(onDraggingRailChange)
    val currentOnInteraction by rememberUpdatedState(onInteraction)
    LaunchedEffect(chromeEnabled, supportsSeek) {
        if ((!chromeEnabled || !supportsSeek) && draggingRail) {
            onDraggingRailChange(false)
            preview.value = null
        }
    }
    Column(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .graphicsLayer { alpha = controlsAlpha() }.then(controlSemantics)
            .then(bottomChromeInsets)
            .padding(start = effPadX, end = effPadX, bottom = effPadBottom),
    ) {
        val railHitHeight = if (ultraShort) 24.dp else if (touchFirst || touchUi) 32.dp else 26.dp
        val clockGap = if (innerWidth < 380.dp) 8.dp else 14.dp
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ClockText(transportClock, duration, forward = true)
            Spacer(Modifier.width(clockGap))
            Box(
                Modifier.weight(1f).height(railHitHeight)
                    .focusRequester(railFocus).then(rememberControl(railFocus)).then(controlFocus)
                    .then(if (chromeEnabled && supportsSeek) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
                    .onFocusChanged {
                        onProgressFocusedChange(it.isFocused)
                        onSlotFocusChanged(PlayerFocusedSlot.Rail, it.isFocused)
                    }
                    .seekRailPointerInput(
                        key1 = songKey,
                        key2 = visualModeKey,
                        canScrub = { currentChromeEnabled && currentSupportsSeek && currentSeekKey == null },
                        durationMs = { currentDuration },
                        onPreview = { preview.value = it },
                        onDraggingChange = { currentOnDraggingRailChange(it) },
                        onInteraction = { currentOnInteraction() },
                        onCommitSeek = { currentCommitSeek(it) },
                    )
                    .focusProperties {
                        down = playFocus
                        up = when {
                            topControl == "mv" && hasMv -> mvFocus
                            topControl == "gallery" -> galleryFocus
                            topControl == "more" -> dotsFocus
                            else -> immersiveFocus
                        }
                    }
                    .semantics {
                        contentDescription = "播放进度"
                        if (duration > 0) stateDescription = "${formatPlayerClock(position().coerceAtLeast(0L))} / ${formatPlayerClock(duration)}"
                        onClick(label = playAction) { onPlay(); true }
                        progressBarRangeInfo = ProgressBarRangeInfo(
                            if (duration > 0) (position().toFloat() / duration).coerceIn(0f, 1f) else 0f, 0f..1f,
                        )
                        setProgress { v ->
                            if (chromeEnabled && streamSeekable && duration > 0) { commitSeek((duration * v.coerceIn(0f, 1f)).toLong()); true } else false
                        }
                    }
                    .focusable(),
                contentAlignment = Alignment.Center,
            ) {
                ProgressRail(
                    progress = { if (duration > 0) (transportClock.value.toFloat() / duration).coerceIn(0f, 1f) else 0f },
                    focused = visualProgressFocused,
                    playing = playing && visible && controlsVisible,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.width(clockGap))
            ClockText(transportClock, duration, forward = false)
        }
        if (phase == PlaybackPhase.Failed && playbackDetail.isNotBlank()) {
            Text(
                playbackDetail,
                color = c.muted,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            )
        }
        val showSourceAction = onOtherSources != null
        val showModeLabel = !narrowChrome && innerWidth >= 660.dp
        val availRowW = (innerWidth - effPadX * 2).coerceAtLeast(180.dp)
        val clusterGap = when {
            availRowW < 270.dp -> 2.dp
            availRowW < 340.dp -> 4.dp
            narrowChrome -> 8.dp
            else -> 16.dp
        }
        val utilGap = when {
            availRowW < 270.dp -> 2.dp
            availRowW < 340.dp -> 4.dp
            narrowChrome -> 6.dp
            else -> 12.dp
        }
        val playExtra = if (availRowW < 340.dp) 8.dp else 12.dp
        val fitIconSize = ((availRowW - clusterGap * 4 - utilGap * 2 - playExtra) / 7).coerceAtLeast(28.dp)
        val iconBtnSize = when {
            availRowW < 340.dp -> minOf(38.dp, fitIconSize)
            ultraShort -> 38.dp
            availRowW < 440.dp -> 40.dp
            narrowChrome -> 42.dp
            touchFirst -> 46.dp
            else -> 42.dp
        }
        val playBtnSize = when {
            availRowW < 340.dp -> iconBtnSize + playExtra
            ultraShort -> 48.dp
            availRowW < 440.dp -> 54.dp
            narrowChrome -> 56.dp
            else -> 62.dp
        }
        val buttonRowTopPad = if (ultraShort) 4.dp else 8.dp
        Row(
            Modifier.fillMaxWidth().padding(top = buttonRowTopPad),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(utilGap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showSourceAction) {
                    PlayerIcon(
                        icon = "layers",
                        label = "其他音源",
                        onClick = { onInteraction(); onOtherSources?.invoke() },
                        modifier = Modifier
                            .focusRequester(otherSourceFocus)
                            .then(rememberControl(otherSourceFocus))
                            .then(controlFocus)
                            .onFocusChanged { onSlotFocusChanged(PlayerFocusedSlot.OtherSources, it.isFocused) }
                            .focusProperties {
                                left = FocusRequester.Cancel
                                right = favFocus
                                up = railFocus
                            },
                        size = iconBtnSize,
                    )
                }
                PlayerIcon(
                    icon = if (favorite) "heartFilled" else "heart",
                    label = if (favorite) "取消收藏" else "收藏",
                    onClick = onFavorite,
                    active = favorite,
                    modifier = Modifier
                        .focusRequester(favFocus)
                        .then(rememberControl(favFocus))
                        .then(controlFocus)
                        .onFocusChanged { onSlotFocusChanged(PlayerFocusedSlot.Favorite, it.isFocused) }
                        .focusProperties {
                            left = if (showSourceAction) otherSourceFocus else FocusRequester.Cancel
                            right = prevFocus
                            up = railFocus
                        },
                    size = iconBtnSize,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(clusterGap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PlayerIcon(
                    icon = "prev",
                    label = "上一首",
                    onClick = onPrevious,
                    modifier = Modifier
                        .focusRequester(prevFocus)
                        .then(rememberControl(prevFocus))
                        .then(controlFocus)
                        .onFocusChanged { onSlotFocusChanged(PlayerFocusedSlot.Previous, it.isFocused) }
                        .focusProperties {
                            left = favFocus
                            right = playFocus
                            up = railFocus
                        },
                    size = iconBtnSize,
                )
                PlayButton(
                    playing = playing,
                    onClick = onPlay,
                    modifier = Modifier
                        .focusRequester(playFocus)
                        .then(rememberControl(playFocus))
                        .then(controlFocus)
                        .onFocusChanged {
                            onPlayFocusedChange(it.isFocused)
                            onSlotFocusChanged(PlayerFocusedSlot.Play, it.isFocused)
                        }
                        .focusProperties {
                            left = prevFocus
                            right = nextFocus
                            up = railFocus
                        },
                    size = playBtnSize,
                )
                PlayerIcon(
                    icon = "next",
                    label = "下一首",
                    onClick = onNext,
                    modifier = Modifier
                        .focusRequester(nextFocus)
                        .then(rememberControl(nextFocus))
                        .then(controlFocus)
                        .onFocusChanged { onSlotFocusChanged(PlayerFocusedSlot.Next, it.isFocused) }
                        .focusProperties {
                            left = playFocus
                            right = queueFocus
                            up = railFocus
                        },
                    size = iconBtnSize,
                )
            }
            Row(
                Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(utilGap, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PlayerIcon(
                    icon = "list",
                    label = "接下来播放",
                    onClick = onQueue,
                    modifier = Modifier
                        .focusRequester(queueFocus)
                        .then(rememberControl(queueFocus))
                        .then(controlFocus)
                        .onFocusChanged { onSlotFocusChanged(PlayerFocusedSlot.Queue, it.isFocused) }
                        .focusProperties {
                            left = nextFocus
                            right = modeFocus
                            up = railFocus
                        },
                    size = iconBtnSize,
                )
                if (showModeLabel) {
                    PlayerBorderlessAction(
                        icon = playbackModeIcon(playMode),
                        label = "播放模式 · ${playMode.label}",
                        onClick = { onInteraction(); onCycleMode() },
                        text = playMode.label,
                        height = iconBtnSize,
                        enabled = chromeEnabled,
                        modifier = Modifier
                            .focusRequester(modeFocus)
                            .then(rememberControl(modeFocus))
                            .then(controlFocus)
                            .onFocusChanged { onSlotFocusChanged(PlayerFocusedSlot.PlayMode, it.isFocused) }
                            .focusProperties {
                                left = queueFocus
                                right = FocusRequester.Cancel
                                up = railFocus
                            },
                    )
                } else {
                    PlayerIcon(
                        icon = playbackModeIcon(playMode),
                        label = "播放模式 · ${playMode.label}",
                        onClick = { onInteraction(); onCycleMode() },
                        modifier = Modifier
                            .focusRequester(modeFocus)
                            .then(rememberControl(modeFocus))
                            .then(controlFocus)
                            .onFocusChanged { onSlotFocusChanged(PlayerFocusedSlot.PlayMode, it.isFocused) }
                            .focusProperties {
                                left = queueFocus
                                right = FocusRequester.Cancel
                                up = railFocus
                            },
                        size = iconBtnSize,
                    )
                }
            }
        }
    }
}
