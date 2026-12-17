package tv.prism.ui.playback

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import tv.prism.playback.VideoQualityOption
import tv.prism.playback.mvQualityLabel
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.widgets.ApplyPrismDialogWindow
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismCapsule
import tv.prism.ui.widgets.PrismConfirmKeys
import tv.prism.ui.widgets.PrismDialog
import tv.prism.ui.widgets.pointerTapWithPress
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberVisualHoverActive
import tv.prism.ui.widgets.viewportScrollFade

internal val mvSpeedOptions = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
internal val mvVolumeDbOptions = listOf(-6, -4, -2, 0, 2, 4, 6)

internal fun mvVolumeLabel(db: Int): String = when {
    db == 0 -> "标准 (0 dB)"
    db > 0 -> "+$db dB"
    else -> "$db dB"
}

internal fun mvSpeedLabel(speed: Float): String = when (speed) {
    0.75f -> "0.75x"
    1.0f -> "1.0x"
    1.25f -> "1.25x"
    1.5f -> "1.5x"
    2.0f -> "2.0x"
    else -> "${speed}x"
}

private enum class MvMenuRowKind { Step, Toggle }

private data class MvMenuRow(
    val id: String,
    val label: String,
    val value: String,
    val icon: String,
    val kind: MvMenuRowKind,
    val on: Boolean = false,
    val canDown: Boolean = true,
    val canUp: Boolean = true,
    val pendingConfirm: Boolean = false,
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MvMenu(
    title: String,
    artist: String,
    quality: String?,
    streamSpec: String,
    notice: String,
    qualities: List<VideoQualityOption>,
    activeQuality: String,
    qualitySwitching: String,
    speedIndex: Int,
    volumeDb: Int,
    fillScreen: Boolean,
    loopOne: Boolean,
    hasLyrics: Boolean,
    showLyrics: Boolean,
    onStepQuality: (Int) -> Unit,
    onStepSpeed: (Int) -> Unit,
    onStepVolume: (Int) -> Unit,
    onToggleFill: (Boolean) -> Unit,
    onToggleLoop: (Boolean) -> Unit,
    onToggleLyrics: (Boolean) -> Unit,
    onClose: () -> Unit,
) {
    val c = LocalPrismColors.current
    val palette = rememberPlaybackDrawerPalette(c)
    val motion = LocalAuraMotion.current
    val tier = LocalAuraVisualTier.current
    val animateMenu = motion && tier != AuraVisualTier.Lite
    var focusedRowId by remember { mutableStateOf("volume") }
    var draftQualityKey by remember(activeQuality, qualities, qualitySwitching) { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    val deviceProfile = LocalDeviceProfile.current
    val inputMode = LocalInputModeManager.current
    val view = LocalView.current
    val inTouchMode = rememberInTouchMode()
    var dpadActive by remember { mutableStateOf(!inTouchMode) }
    LaunchedEffect(inTouchMode) {
        if (inTouchMode) dpadActive = false
    }
    val enter = remember { Animatable(if (animateMenu) 0f else 1f) }
    LaunchedEffect(Unit) { if (animateMenu) enter.animateTo(1f, tween(210, easing = FastOutSlowInEasing)) }
    var closing by remember { mutableStateOf(false) }
    fun dismiss() {
        if (!closing) {
            draftQualityKey = null
            closing = true
        }
    }
    LaunchedEffect(closing) {
        if (closing) {
            if (animateMenu) enter.animateTo(0f, tween(150))
            onClose()
        }
    }
    val speed = mvSpeedOptions[speedIndex]
    val volumeIdx = mvVolumeDbOptions.indexOf(volumeDb).takeIf { it >= 0 } ?: 3
    val qualityIdx = qualities.indexOfFirst { it.key.equals(activeQuality, ignoreCase = true) }
        .let { if (it >= 0) it else qualities.lastIndex }
    val previewQualityIdx = draftQualityKey?.let { key ->
        qualities.indexOfFirst { it.key.equals(key, ignoreCase = true) }.takeIf { it >= 0 }
    } ?: qualityIdx
    val hasPendingQuality = qualitySwitching.isBlank() && previewQualityIdx in qualities.indices && previewQualityIdx != qualityIdx
    val qualityLabelNow = when {
        qualitySwitching.isNotBlank() -> "切换中…"
        hasPendingQuality -> "待切换：${qualities[previewQualityIdx].label}"
        qualityIdx in qualities.indices -> qualities[qualityIdx].label
        else -> quality.orEmpty().ifBlank { "自动" }
    }
    val rows = buildList {
        add(
            MvMenuRow(
                id = "volume",
                label = "音量平衡",
                value = mvVolumeLabel(volumeDb),
                icon = "fader",
                kind = MvMenuRowKind.Step,
                canDown = volumeIdx > 0,
                canUp = volumeIdx < mvVolumeDbOptions.lastIndex,
            ),
        )
        if (qualities.size > 1) {
            add(
                MvMenuRow(
                    id = "quality",
                    label = "清晰度",
                    value = qualityLabelNow,
                    icon = "mv",
                    kind = MvMenuRowKind.Step,
                    canDown = qualitySwitching.isBlank() && previewQualityIdx > 0,
                    canUp = qualitySwitching.isBlank() && previewQualityIdx < qualities.lastIndex,
                    pendingConfirm = hasPendingQuality,
                ),
            )
        }
        add(
            MvMenuRow(
                id = "speed",
                label = "播放倍速",
                value = mvSpeedLabel(speed),
                icon = "play",
                kind = MvMenuRowKind.Step,
                canDown = speedIndex > 0,
                canUp = speedIndex < mvSpeedOptions.lastIndex,
            ),
        )
        add(
            MvMenuRow(
                id = "fill",
                label = "画面比例",
                value = if (fillScreen) "铺满屏幕" else "适应屏幕",
                icon = "aspect",
                kind = MvMenuRowKind.Step,
                canDown = fillScreen,
                canUp = !fillScreen,
            ),
        )
        add(
            MvMenuRow(
                id = "loop",
                label = "单曲循环",
                value = "",
                icon = "repeatOne",
                kind = MvMenuRowKind.Toggle,
                on = loopOne,
            ),
        )
        if (hasLyrics) {
            add(
                MvMenuRow(
                    id = "lyrics",
                    label = "参考歌词",
                    value = "",
                    icon = "lyric",
                    kind = MvMenuRowKind.Toggle,
                    on = showLyrics,
                ),
            )
        }
    }
    var lastRowIndex by remember { mutableIntStateOf(0) }
    val matchedIndex = rows.indexOfFirst { it.id == focusedRowId }
    val index = if (matchedIndex >= 0) matchedIndex else lastRowIndex.coerceIn(0, (rows.size - 1).coerceAtLeast(0))
    SideEffect {
        lastRowIndex = index
        rows.getOrNull(index)?.id?.let { resolvedId ->
            if (focusedRowId != resolvedId) focusedRowId = resolvedId
        }
    }
    fun currentIndex(): Int =
        rows.indexOfFirst { it.id == focusedRowId }.takeIf { it >= 0 }
            ?: lastRowIndex.coerceIn(0, (rows.size - 1).coerceAtLeast(0))
    val rowIds = rows.map { it.id }
    val scrollState = rememberScrollState()
    val rowRequesters = remember(rowIds) { List(rows.size) { BringIntoViewRequester() } }
    LaunchedEffect(index, rowIds, scrollState.maxValue) {
        withFrameNanos { }
        when (index) {
            0 -> scrollState.animateScrollTo(0)
            rows.lastIndex -> scrollState.animateScrollTo(scrollState.maxValue)
            else -> rowRequesters.getOrNull(index)?.bringIntoView()
        }
    }
    fun activate(at: Int) {
        val entry = rows.getOrNull(at) ?: return
        when (entry.id) {
            "volume" -> if (volumeIdx < mvVolumeDbOptions.lastIndex) onStepVolume(1)
            "quality" -> if (qualitySwitching.isBlank()) {
                if (hasPendingQuality) {
                    val delta = previewQualityIdx - qualityIdx
                    draftQualityKey = null
                    onStepQuality(delta)
                } else if (qualityIdx < qualities.lastIndex) {
                    onStepQuality(1)
                }
            }
            "speed" -> if (speedIndex < mvSpeedOptions.lastIndex) onStepSpeed(1)
            "fill" -> onToggleFill(!fillScreen)
            "loop" -> onToggleLoop(!loopOne)
            "lyrics" -> onToggleLyrics(!showLyrics)
        }
    }
    fun adjustRow(at: Int, dir: Int) {
        val entry = rows.getOrNull(at) ?: return
        when (entry.id) {
            "volume" -> onStepVolume(dir)
            "quality" -> if (qualitySwitching.isBlank() && qualities.size > 1) {
                val nextIdx = (previewQualityIdx + dir).coerceIn(0, qualities.lastIndex)
                if (nextIdx != previewQualityIdx) {
                    val nextKey = qualities[nextIdx].key
                    draftQualityKey = if (nextKey.equals(activeQuality, ignoreCase = true)) null else nextKey
                }
            }
            "speed" -> if ((dir > 0 && speedIndex < mvSpeedOptions.lastIndex) || (dir < 0 && speedIndex > 0)) onStepSpeed(dir)
            "fill" -> if ((dir > 0) != fillScreen) onToggleFill(dir > 0)
            "loop" -> if ((dir > 0) != loopOne) onToggleLoop(dir > 0)
            "lyrics" -> if ((dir > 0) != showLyrics) onToggleLyrics(dir > 0)
        }
    }
    var headerCloseFocused by remember { mutableStateOf(false) }
    val currentActivate by rememberUpdatedState<(Int) -> Unit> { activate(it) }
    val currentAdjust by rememberUpdatedState<(Int, Int) -> Unit> { at, dir -> adjustRow(at, dir) }
    val currentDismiss by rememberUpdatedState<() -> Unit> { dismiss() }

    PrismDialog(onDismissRequest = { currentDismiss() }, applyEdgeInsets = false) {
        ApplyPrismDialogWindow(dimAmount = 0f, allowBlur = false)
        val dialogWindowFocused = LocalWindowInfo.current.isWindowFocused
        LaunchedEffect(dialogWindowFocused, inTouchMode) {
            if (dialogWindowFocused) {
                inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
                if (!inTouchMode) {
                    repeat(4) {
                        withFrameNanos { }
                        if (runCatching { focus.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
                    }
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val viewport = LocalPrismViewport.current
            val metrics = rememberPlaybackDrawerMetrics(
                maxWidth = maxWidth,
                maxHeight = maxHeight,
                viewport = viewport,
                preferredTvWidth = 376.dp,
            )
            val showKeyboardChrome = !inTouchMode || dpadActive
            var confirmKeyDown by remember { mutableIntStateOf(-1) }
            var menuKeyDown by remember { mutableIntStateOf(-1) }
            LaunchedEffect(closing) {
                if (closing) {
                    confirmKeyDown = -1
                    menuKeyDown = -1
                }
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = enter.value }
                    .background(palette.scrim)
                    .pointerInput(Unit) { detectTapGestures { currentDismiss() } },
            )
            Column(
                Modifier
                    .align(metrics.alignment)
                    .graphicsLayer {
                        val v = enter.value
                        alpha = v
                        if (metrics.isPortraitPhone) {
                            translationY = 18.dp.toPx() * (1f - v)
                        } else {
                            translationX = 18.dp.toPx() * (1f - v)
                        }
                    }
                    .playbackDrawerContainer(metrics, palette, tier)
                    .focusRequester(focus)
                    .onPreviewKeyEvent { event ->
                        if (closing) return@onPreviewKeyEvent true
                        if (event.key == Key.Back || event.key == Key.Escape) {
                            if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) dismiss()
                            return@onPreviewKeyEvent true
                        }
                        if (event.key == Key.Menu) {
                            val code = event.nativeKeyEvent.keyCode
                            if (event.type == KeyEventType.KeyDown) {
                                if (event.nativeKeyEvent.repeatCount == 0) menuKeyDown = code
                            } else if (event.type == KeyEventType.KeyUp) {
                                val held = menuKeyDown == code
                                menuKeyDown = -1
                                if (held && !event.nativeKeyEvent.isCanceled) dismiss()
                            }
                            return@onPreviewKeyEvent true
                        }
                        when {
                            event.key == Key.DirectionUp -> {
                                if (event.type == KeyEventType.KeyDown) {
                                    dpadActive = true
                                    if (!headerCloseFocused) {
                                        val cur = currentIndex()
                                        if (cur > 0) focusedRowId = rows[cur - 1].id
                                        else headerCloseFocused = true
                                    }
                                }
                                true
                            }
                            event.key == Key.DirectionDown -> {
                                if (event.type == KeyEventType.KeyDown) {
                                    dpadActive = true
                                    if (headerCloseFocused) {
                                        headerCloseFocused = false
                                        rows.firstOrNull()?.let { focusedRowId = it.id }
                                    } else {
                                        focusedRowId = rows[(currentIndex() + 1).coerceAtMost(rows.lastIndex)].id
                                    }
                                }
                                true
                            }
                            event.key == Key.DirectionLeft -> {
                                if (event.type == KeyEventType.KeyDown) {
                                    dpadActive = true
                                    if (!headerCloseFocused) adjustRow(currentIndex(), -1)
                                }
                                true
                            }
                            event.key == Key.DirectionRight -> {
                                if (event.type == KeyEventType.KeyDown) {
                                    dpadActive = true
                                    if (!headerCloseFocused) adjustRow(currentIndex(), 1)
                                }
                                true
                            }
                            event.key in PrismConfirmKeys -> {
                                val code = event.nativeKeyEvent.keyCode
                                if (event.type == KeyEventType.KeyDown) {
                                    if (event.nativeKeyEvent.repeatCount == 0) {
                                        dpadActive = true
                                        confirmKeyDown = code
                                    }
                                } else if (event.type == KeyEventType.KeyUp) {
                                    val held = confirmKeyDown == code
                                    confirmKeyDown = -1
                                    if (held && !event.nativeKeyEvent.isCanceled) {
                                        dpadActive = true
                                        if (headerCloseFocused) dismiss() else activate(currentIndex())
                                    }
                                }
                                true
                            }
                            else -> false
                        }
                    }
                    .focusable(),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(c.accent.copy(alpha = if (c.isLight) .12f else .14f))
                            .border(.75.dp, c.accent.copy(alpha = .22f), RoundedCornerShape(8.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Glyph("mv", Modifier.size(18.dp), c.accent)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            title,
                            color = c.foreground,
                            fontSize = if (metrics.compact) 17.sp else 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.2).sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val activeBanner = if (qualitySwitching.isNotBlank()) {
                            "正在切换至 ${mvQualityLabel(qualitySwitching)}…"
                        } else notice
                        val meta = listOfNotNull(
                            artist.takeIf { it.isNotBlank() && it != "未知歌手" },
                            streamSpec.ifBlank { quality.orEmpty() }.takeIf { it.isNotBlank() },
                        ).joinToString(" · ")
                        // Fixed single-line metadata / feedback slot keeps rows anchored when status updates.
                        Box(Modifier.fillMaxWidth().height(18.dp), contentAlignment = Alignment.CenterStart) {
                            if (activeBanner.isNotBlank()) {
                                Text(
                                    activeBanner,
                                    color = c.accent,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            } else if (meta.isNotBlank()) {
                                Text(
                                    meta,
                                    color = c.muted,
                                    fontSize = 12.sp,
                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    PlaybackMenuHeaderIcon(
                        icon = "close",
                        description = "关闭菜单",
                        color = c.muted,
                        focused = headerCloseFocused && showKeyboardChrome,
                        onClick = { currentDismiss() },
                    )
                }
                Spacer(Modifier.height(metrics.headerGap))
                Box(Modifier.weight(1f, fill = false)) {
                    val edgeReveal = rememberEdgeBringIntoViewSpec(16.dp)
                    CompositionLocalProvider(LocalBringIntoViewSpec provides edgeReveal) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .viewportScrollFade(scrollState, topFade = 14.dp, bottomFade = 14.dp)
                                .verticalScroll(scrollState)
                                .padding(top = 2.dp, bottom = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(metrics.rowSpacing),
                        ) {
                        rows.forEachIndexed { i, entry ->
                            if (i > 0 && entry.kind != rows[i - 1].kind) {
                                PlaybackDrawerSectionCaption("播放", topPadding = if (metrics.short) 2.dp else 4.dp)
                            }
                            MvMenuRowItem(
                                index = i,
                                entry = entry,
                                focused = !headerCloseFocused && entry.id == rows.getOrNull(index)?.id && showKeyboardChrome,
                                inTouchMode = inTouchMode,
                                touchFirst = deviceProfile.touchFirst,
                                compactMenu = metrics.compact,
                                ultraCompactMenu = metrics.ultraCompact,
                                requester = rowRequesters[i],
                                onActivate = {
                                    dpadActive = false
                                    headerCloseFocused = false
                                    focusedRowId = entry.id
                                    currentActivate(i)
                                },
                                onSemanticClick = {
                                    headerCloseFocused = false
                                    focusedRowId = entry.id
                                    activate(i)
                                },
                                onStep = { dir ->
                                    dpadActive = false
                                    headerCloseFocused = false
                                    focusedRowId = entry.id
                                    currentAdjust(i, dir)
                                },
                            )
                        }
                    }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MvMenuRowItem(
    index: Int,
    entry: MvMenuRow,
    focused: Boolean,
    inTouchMode: Boolean,
    touchFirst: Boolean,
    compactMenu: Boolean = false,
    ultraCompactMenu: Boolean = false,
    requester: BringIntoViewRequester,
    onActivate: () -> Unit,
    onSemanticClick: () -> Unit,
    onStep: (Int) -> Unit,
) {
    val c = LocalPrismColors.current
    val mark = if (focused) .92f else if (inTouchMode) .70f else .38f
    val rowInteraction = remember { MutableInteractionSource() }
    val hoverInteraction = remember { MutableInteractionSource() }
    val rawHovered by hoverInteraction.collectIsHoveredAsState()
    val hovered = rememberVisualHoverActive(rawHovered)
    val currentOnActivate by rememberUpdatedState(onActivate)
    val displayValue = if (compactMenu && entry.value.startsWith("待切换：")) {
        entry.value.removePrefix("待切换：")
    } else {
        entry.value
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = if (touchFirst) 48.dp else 44.dp)
            .bringIntoViewRequester(requester)
            .semantics(mergeDescendants = true) {
                role = if (entry.kind == MvMenuRowKind.Toggle) Role.Switch else Role.Button
                stateDescription = if (entry.kind == MvMenuRowKind.Toggle) {
                    if (entry.on) "已开启" else "已关闭"
                } else entry.value
                onClick(label = entry.label) { onSemanticClick(); true }
            }
            .hoverable(hoverInteraction)
            .playbackDrawerRowSurface(
                focused = focused,
                hovered = hovered,
                cornerRadius = 10.dp,
            )
            .pointerHoverIcon(PointerIcon.Hand)
            .pointerTapWithPress(key = index to entry.id, interactionSource = rowInteraction) {
                currentOnActivate()
            }
            .padding(
                horizontal = if (ultraCompactMenu) 10.dp else 12.dp,
                vertical = 7.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(
            entry.icon,
            Modifier.size(if (ultraCompactMenu) 16.dp else 18.dp),
            c.accent,
        )
        Spacer(Modifier.width(if (ultraCompactMenu) 8.dp else 10.dp))
        Text(
            entry.label,
            color = c.foreground,
            fontSize = if (ultraCompactMenu) 13.5.sp else 14.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(end = if (compactMenu) 6.dp else 8.dp),
        )
        if (entry.kind == MvMenuRowKind.Toggle) {
            PrismCapsule(entry.on)
        } else {
            val stepArrowHit = when {
                ultraCompactMenu -> 24.dp
                compactMenu -> 28.dp
                else -> 30.dp
            }
            val stepValueMax = when {
                ultraCompactMenu -> 52.dp
                compactMenu -> 80.dp
                else -> 124.dp
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                PlaybackMenuStepArrow(
                    symbol = "‹",
                    description = "${entry.label} 减小",
                    color = if (entry.canDown) c.accent.copy(alpha = mark) else c.muted.copy(alpha = .22f),
                    enabled = entry.canDown,
                    key = index to entry.id,
                    minHitSize = stepArrowHit,
                    onStep = { onStep(-1) },
                )
                Spacer(Modifier.width(2.dp))
                Text(
                    displayValue,
                    color = if (entry.pendingConfirm || focused) c.accent else c.muted,
                    fontSize = if (compactMenu) 12.sp else 13.sp,
                    fontWeight = if (entry.pendingConfirm) FontWeight.Medium else FontWeight.Normal,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = stepValueMax),
                )
                Spacer(Modifier.width(2.dp))
                PlaybackMenuStepArrow(
                    symbol = "›",
                    description = "${entry.label} 增大",
                    color = if (entry.canUp) c.accent.copy(alpha = mark) else c.muted.copy(alpha = .22f),
                    enabled = entry.canUp,
                    key = index to entry.id,
                    minHitSize = stepArrowHit,
                    onStep = { onStep(1) },
                )
            }
        }
    }
}
