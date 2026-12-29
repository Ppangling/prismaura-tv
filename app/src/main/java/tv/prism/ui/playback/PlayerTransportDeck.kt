package tv.prism.ui.playback

import androidx.compose.foundation.background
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
import tv.prism.ui.LocalPrismViewport
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import tv.prism.playback.PlaybackMode
import tv.prism.playback.PlaybackPhase
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.rememberVisualFocusActive

internal enum class PlayerFocusedSlot {
    Mv,
    Immersion,
    Gallery,
    Views,
    PortraitLyricsToggle,
    Rail,
    Quality,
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
    PlaybackMode.SEQUENTIAL -> "sequential"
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
        PlayerFocusedSlot.Views -> "视图 · 切换沉浸歌词、氛围画框或熄屏"
        PlayerFocusedSlot.PortraitLyricsToggle -> "切换封面与歌词"
        PlayerFocusedSlot.Rail -> if (supportsSeek) {
            "← → 调进度 · 确定$playAction"
        } else {
            "确定$playAction"
        }
        PlayerFocusedSlot.Quality -> "音源档位 · 切换首选音质"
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
    phase: PlaybackPhase,
    playMode: PlaybackMode,
    visible: Boolean,
    controlsVisible: Boolean,
    favorite: Boolean,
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
    mobileLayout: Boolean = narrowChrome,
    qualityLabel: String = "",
    onQualityClick: (() -> Unit)? = null,
    stageActionFocus: FocusRequester? = null,
    topViewsFocus: FocusRequester = immersiveFocus,
    topPortraitToggleFocus: FocusRequester? = null,
    topFavoriteFocus: FocusRequester? = null,
) {
    val viewport = LocalPrismViewport.current
    val visualProgressFocused = rememberVisualFocusActive(progressFocused)
    var lastBottomControl by remember(mobileLayout) { mutableStateOf("play") }
    val showQualityButton = !mobileLayout && onQualityClick != null && qualityLabel.isNotBlank()
    val showLegacySource = !mobileLayout && !showQualityButton && onOtherSources != null
    val hasLeftLeading = showQualityButton || showLegacySource
    val railDownTarget: FocusRequester = when (lastBottomControl) {
        "quality", "sources" -> if (hasLeftLeading) otherSourceFocus else playFocus
        "fav" -> if (!mobileLayout) favFocus else playFocus
        "prev" -> prevFocus
        "next" -> nextFocus
        "mode" -> modeFocus
        "queue" -> queueFocus
        else -> playFocus
    }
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
        val railHitHeight = when {
            touchFirst -> viewport.playerTouchRail
            ultraShort -> 24.dp
            else -> 26.dp
        }
        val clockGap = if (innerWidth < 380.dp) 8.dp else 14.dp
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (duration >= 0) {
                ClockText(transportClock, duration, forward = true)
                Spacer(Modifier.width(clockGap))
            }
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
                        down = railDownTarget
                        up = when {
                            stageActionFocus != null -> stageActionFocus
                            topControl == "mv" && hasMv -> mvFocus
                            topControl == "toggle" && topPortraitToggleFocus != null -> topPortraitToggleFocus
                            topControl == "fav" && topFavoriteFocus != null -> topFavoriteFocus
                            topControl == "views" -> topViewsFocus
                            topControl == "gallery" -> galleryFocus
                            topControl == "more" -> dotsFocus
                            else -> topViewsFocus
                        }
                    }
                    .semantics {
                        onClick(label = playAction) { onPlay(); true }
                        if (duration < 0) {
                            contentDescription = "直播"
                            return@semantics
                        }
                        contentDescription = "播放进度"
                        if (duration > 0) stateDescription = "${formatPlayerClock(position().coerceAtLeast(0L))} / ${formatPlayerClock(duration)}"
                        progressBarRangeInfo = ProgressBarRangeInfo(
                            if (duration > 0) (position().toFloat() / duration).coerceIn(0f, 1f) else 0f, 0f..1f,
                        )
                        setProgress { v ->
                            if (chromeEnabled && supportsSeek) { commitSeek((duration * v.coerceIn(0f, 1f)).toLong()); true } else false
                        }
                    }
                    .focusable(),
                contentAlignment = Alignment.Center,
            ) {
                if (duration < 0) {
                    // Keep the remote's play/pause focus target without a seek thumb or range.
                    val colors = LocalPrismColors.current
                    Spacer(Modifier.fillMaxWidth().height(1.dp)
                        .background(if (visualProgressFocused) colors.accent.copy(alpha = .65f) else colors.line.copy(alpha = .45f)))
                } else ProgressRail(
                    progress = { if (duration > 0) (transportClock.value.toFloat() / duration).coerceIn(0f, 1f) else 0f },
                    focused = visualProgressFocused,
                    playing = playing && visible && controlsVisible,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.width(clockGap))
            ClockText(transportClock, duration, forward = false, liveActive = chromeEnabled && playing && phase == PlaybackPhase.Ready)
        }
        val availRowW = (innerWidth - effPadX * 2).coerceAtLeast(180.dp)
        val buttonRowTopPad = if (ultraShort) 2.dp else 8.dp
        if (mobileLayout) {
            /* Room 06.3 `.foot.mobile`: 5 weighted columns (1 : 1 : 1.25 : 1 : 1) so the 56dp
               Play/Pause orb aligns dead-center on the horizontal midline regardless of song title,
               favorite state, error state, or mode icon changes. */
            val mobilePlaySize = when {
                touchFirst -> viewport.playerTouchPlay
                availRowW < 280.dp -> 48.dp
                ultraShort -> 48.dp
                else -> 56.dp
            }
            val mobileIconSize = when {
                touchFirst -> viewport.playerTouchTarget
                availRowW < 280.dp -> 40.dp
                ultraShort -> 42.dp
                else -> 44.dp
            }
            Row(
                Modifier.fillMaxWidth().padding(top = buttonRowTopPad),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    PlayerIcon(
                        icon = playbackModeIcon(playMode),
                        label = "播放模式 · ${playMode.label}",
                        onClick = { onInteraction(); onCycleMode() },
                        modifier = Modifier
                            .focusRequester(modeFocus)
                            .then(rememberControl(modeFocus))
                            .then(controlFocus)
                            .onFocusChanged {
                                if (it.isFocused) lastBottomControl = "mode"
                                onSlotFocusChanged(PlayerFocusedSlot.PlayMode, it.isFocused)
                            }
                            .focusProperties {
                                left = FocusRequester.Cancel
                                right = prevFocus
                                up = railFocus
                            },
                        size = mobileIconSize,
                    )
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    PlayerIcon(
                        icon = "prev",
                        label = "上一首",
                        onClick = onPrevious,
                        modifier = Modifier
                            .focusRequester(prevFocus)
                            .then(rememberControl(prevFocus))
                            .then(controlFocus)
                            .onFocusChanged {
                                if (it.isFocused) lastBottomControl = "prev"
                                onSlotFocusChanged(PlayerFocusedSlot.Previous, it.isFocused)
                            }
                            .focusProperties {
                                left = modeFocus
                                right = playFocus
                                up = railFocus
                            },
                        size = mobileIconSize,
                    )
                }
                Box(Modifier.weight(1.25f), contentAlignment = Alignment.Center) {
                    PlayButton(
                        playing = playing,
                        onClick = onPlay,
                        retry = phase == PlaybackPhase.Failed,
                        modifier = Modifier
                            .focusRequester(playFocus)
                            .then(rememberControl(playFocus))
                            .then(controlFocus)
                            .onFocusChanged {
                                if (it.isFocused) lastBottomControl = "play"
                                onPlayFocusedChange(it.isFocused)
                                onSlotFocusChanged(PlayerFocusedSlot.Play, it.isFocused)
                            }
                            .focusProperties {
                                left = prevFocus
                                right = nextFocus
                                up = railFocus
                            },
                        size = mobilePlaySize,
                    )
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    PlayerIcon(
                        icon = "next",
                        label = "下一首",
                        onClick = onNext,
                        modifier = Modifier
                            .focusRequester(nextFocus)
                            .then(rememberControl(nextFocus))
                            .then(controlFocus)
                            .onFocusChanged {
                                if (it.isFocused) lastBottomControl = "next"
                                onSlotFocusChanged(PlayerFocusedSlot.Next, it.isFocused)
                            }
                            .focusProperties {
                                left = playFocus
                                right = queueFocus
                                up = railFocus
                            },
                        size = mobileIconSize,
                    )
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    PlayerIcon(
                        icon = "queue",
                        label = "接下来播放",
                        onClick = onQueue,
                        modifier = Modifier
                            .focusRequester(queueFocus)
                            .then(rememberControl(queueFocus))
                            .then(controlFocus)
                            .onFocusChanged {
                                if (it.isFocused) lastBottomControl = "queue"
                                onSlotFocusChanged(PlayerFocusedSlot.Queue, it.isFocused)
                            }
                            .focusProperties {
                                left = nextFocus
                                right = FocusRequester.Cancel
                                up = railFocus
                            },
                        size = mobileIconSize,
                    )
                }
            }
        } else {
            /* Room 06.3 `.foot.transport`: 3-section symmetric bar — equal weight(1f) wings
               around an independently centered transport trio. */
            val showModeLabel = !ultraShort && innerWidth >= 660.dp
            val clusterGap = when {
                availRowW < 520.dp -> 10.dp
                else -> 16.dp
            }
            val utilGap = when {
                availRowW < 520.dp -> 8.dp
                else -> 12.dp
            }
            val iconBtnSize = when {
                touchFirst -> viewport.playerTouchTarget
                ultraShort -> 42.dp
                else -> 44.dp
            }
            val playBtnSize = when {
                ultraShort && touchFirst -> viewport.playerTouchPlay
                ultraShort -> 50.dp
                else -> 62.dp
            }
            Row(
                Modifier.fillMaxWidth().padding(top = buttonRowTopPad),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(utilGap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (showQualityButton) {
                        PlayerBorderlessAction(
                            icon = "fader",
                            label = "音源档位 · $qualityLabel",
                            onClick = { onInteraction(); onQualityClick?.invoke() },
                            text = if (innerWidth >= 640.dp) qualityLabel else null,
                            height = iconBtnSize,
                            enabled = chromeEnabled,
                            modifier = Modifier
                                .focusRequester(otherSourceFocus)
                                .then(rememberControl(otherSourceFocus))
                                .then(controlFocus)
                                .onFocusChanged {
                                    if (it.isFocused) lastBottomControl = "quality"
                                    onSlotFocusChanged(PlayerFocusedSlot.Quality, it.isFocused)
                                }
                                .focusProperties {
                                    left = FocusRequester.Cancel
                                    right = favFocus
                                    up = railFocus
                                },
                        )
                    } else if (showLegacySource) {
                        PlayerBorderlessAction(
                            icon = "layers",
                            label = "其他音源",
                            onClick = { onInteraction(); onOtherSources?.invoke() },
                            text = null,
                            height = iconBtnSize,
                            enabled = chromeEnabled,
                            iconOnlyCircle = true,
                            modifier = Modifier
                                .focusRequester(otherSourceFocus)
                                .then(rememberControl(otherSourceFocus))
                                .then(controlFocus)
                                .onFocusChanged {
                                    if (it.isFocused) lastBottomControl = "sources"
                                    onSlotFocusChanged(PlayerFocusedSlot.OtherSources, it.isFocused)
                                }
                                .focusProperties {
                                    left = FocusRequester.Cancel
                                    right = favFocus
                                    up = railFocus
                                },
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
                            .onFocusChanged {
                                if (it.isFocused) lastBottomControl = "fav"
                                onSlotFocusChanged(PlayerFocusedSlot.Favorite, it.isFocused)
                            }
                            .focusProperties {
                                left = if (hasLeftLeading) otherSourceFocus else FocusRequester.Cancel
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
                            .onFocusChanged {
                                if (it.isFocused) lastBottomControl = "prev"
                                onSlotFocusChanged(PlayerFocusedSlot.Previous, it.isFocused)
                            }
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
                        retry = phase == PlaybackPhase.Failed,
                        modifier = Modifier
                            .focusRequester(playFocus)
                            .then(rememberControl(playFocus))
                            .then(controlFocus)
                            .onFocusChanged {
                                if (it.isFocused) lastBottomControl = "play"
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
                            .onFocusChanged {
                                if (it.isFocused) lastBottomControl = "next"
                                onSlotFocusChanged(PlayerFocusedSlot.Next, it.isFocused)
                            }
                            .focusProperties {
                                left = playFocus
                                right = modeFocus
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
                                .onFocusChanged {
                                    if (it.isFocused) lastBottomControl = "mode"
                                    onSlotFocusChanged(PlayerFocusedSlot.PlayMode, it.isFocused)
                                }
                                .focusProperties {
                                    left = nextFocus
                                    right = queueFocus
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
                                .onFocusChanged {
                                    if (it.isFocused) lastBottomControl = "mode"
                                    onSlotFocusChanged(PlayerFocusedSlot.PlayMode, it.isFocused)
                                }
                                .focusProperties {
                                    left = nextFocus
                                    right = queueFocus
                                    up = railFocus
                                },
                            size = iconBtnSize,
                        )
                    }
                    PlayerIcon(
                        icon = "queue",
                        label = "接下来播放",
                        onClick = onQueue,
                        modifier = Modifier
                            .focusRequester(queueFocus)
                            .then(rememberControl(queueFocus))
                            .then(controlFocus)
                            .onFocusChanged {
                                if (it.isFocused) lastBottomControl = "queue"
                                onSlotFocusChanged(PlayerFocusedSlot.Queue, it.isFocused)
                            }
                            .focusProperties {
                                left = modeFocus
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
