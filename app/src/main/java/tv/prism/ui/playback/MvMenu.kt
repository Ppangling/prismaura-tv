package tv.prism.ui.playback

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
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
import tv.prism.ui.widgets.prismOpticalSurface
import tv.prism.ui.widgets.prismRowVisual
import tv.prism.ui.widgets.prismSafeDrawingPadding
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
    val note: String = "",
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
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(inTouchMode) {
        if (inTouchMode) dpadActive = false
    }
    LaunchedEffect(windowFocused, inTouchMode) {
        if (windowFocused) {
            inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
            if (!inTouchMode) {
                repeat(2) { withFrameNanos { } }
                runCatching { focus.requestFocus() }
            }
        }
    }
    val enter = remember { Animatable(if (animateMenu) 0f else 1f) }
    LaunchedEffect(Unit) { if (animateMenu) enter.animateTo(1f, tween(220, easing = FastOutSlowInEasing)) }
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
                note = "平衡 MV 与歌曲的音量差异",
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
                    note = when {
                        hasPendingQuality && inTouchMode -> "点击应用切换（无缝续接）"
                        hasPendingQuality -> "按确定切换（按当前位置无缝续接）"
                        inTouchMode -> "轻点 ‹ › 预选清晰度"
                        else -> "← → 预选 · 按确定切换"
                    },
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
                note = if (inTouchMode) "轻点 ‹ › 调整" else "← → 调整",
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
                note = if (fillScreen) "裁切黑边铺满屏幕" else "保留完整视频画面",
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
                    note = "沿用歌曲歌词，时间可能不同步",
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
    LaunchedEffect(index, rowIds) {
        withFrameNanos { }
        when (index) {
            0 -> scrollState.animateScrollTo(0)
            rows.lastIndex -> {
                rowRequesters.getOrNull(index)?.bringIntoView()
                if (scrollState.maxValue > scrollState.value) {
                    scrollState.animateScrollTo(scrollState.maxValue)
                }
            }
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
        ApplyPrismDialogWindow(dimAmount = .22f)
        val menuShape = RoundedCornerShape(18.dp)
        val informationHeight = with(LocalDensity.current) { 34.sp.toDp() }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val viewport = LocalPrismViewport.current
            val compactMenu = maxWidth < 380.dp || viewport.isCompactWidth
            val ultraCompactMenu = maxWidth < 310.dp || viewport.isUltraNarrowWidth
            val outerPadX = if (ultraCompactMenu) 8.dp else 16.dp
            val outerPadTop = if (maxHeight < 360.dp) 8.dp else 20.dp
            val outerPadBottom = if (maxHeight < 360.dp) 8.dp else 24.dp
            val showKeyboardChrome = !inTouchMode || dpadActive
            Box(
                Modifier.fillMaxSize()
                    .graphicsLayer { alpha = enter.value }
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .26f))))
                    .pointerInput(Unit) { detectTapGestures { currentDismiss() } },
            )
            Column(
                Modifier.align(Alignment.CenterEnd)
                    .prismSafeDrawingPadding(WindowInsetsSides.Vertical + WindowInsetsSides.End)
                    .padding(
                        start = outerPadX,
                        end = if (maxWidth >= 500.dp) 32.dp else outerPadX,
                        top = outerPadTop,
                        bottom = outerPadBottom,
                    )
                    .widthIn(max = 452.dp)
                    .fillMaxWidth()
                    .heightIn(max = (maxHeight - outerPadTop - outerPadBottom).coerceAtLeast(180.dp))
                    .graphicsLayer {
                        alpha = enter.value
                        translationY = 22.dp.toPx() * (1f - enter.value)
                    }
                    .prismOpticalSurface(menuShape, c, tier, isDialog = true)
                    .pointerInput(Unit) { detectTapGestures { } }
                    .focusRequester(focus)
                    .onPreviewKeyEvent { event ->
                        if (closing) return@onPreviewKeyEvent true
                        if (event.key == Key.Back || event.key == Key.Escape || event.key == Key.Menu) {
                            if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) dismiss()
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
                                if (event.type == KeyEventType.KeyDown) {
                                    dpadActive = true
                                    if (headerCloseFocused) dismiss() else activate(currentIndex())
                                }
                                true
                            }
                            else -> false
                        }
                    }
                    .focusable().padding(4.dp),
            ) {
                Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(
                            Modifier.size(42.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(c.accent.copy(alpha = .12f))
                                .border(1.dp, c.accent.copy(alpha = .24f), RoundedCornerShape(10.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Glyph("mv", Modifier.size(20.dp), c.accent)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                title,
                                color = c.foreground,
                                fontSize = 16.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val meta = listOfNotNull(
                                artist.takeIf { it.isNotBlank() && it != "未知歌手" },
                                mvSpeedLabel(speed),
                                if (fillScreen) "铺满屏幕" else "适应屏幕",
                            ).joinToString(" · ")
                            val activeBanner = if (qualitySwitching.isNotBlank()) {
                                "正在切换至 ${mvQualityLabel(qualitySwitching)}…"
                            } else notice
                            // Fixed 2-line metadata / feedback slot matching PlayerMenu so feedback is never occluded and rows never jump.
                            Column(Modifier.fillMaxWidth().height(informationHeight), verticalArrangement = Arrangement.Center) {
                                if (activeBanner.isNotBlank()) {
                                    Text(activeBanner, color = c.accent.copy(alpha = .9f), fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                } else if (meta.isNotBlank()) {
                                    Text(meta, color = c.muted, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Text(
                                    streamSpec.ifBlank { quality ?: "正在读取画面格式…" },
                                    color = c.accent.copy(alpha = .78f),
                                    fontSize = 11.5.sp,
                                    lineHeight = 15.sp,
                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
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
                    Spacer(Modifier.height(8.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(c.foreground.copy(alpha = .08f)))
                }
                Box(Modifier.weight(1f, fill = false)) {
                    Column(
                        Modifier.fillMaxWidth()
                            .viewportScrollFade(scrollState, topFade = 16.dp, bottomFade = 16.dp)
                            .verticalScroll(scrollState)
                            .padding(horizontal = if (compactMenu) 6.dp else 10.dp, vertical = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        rows.forEachIndexed { i, entry ->
                            if (i > 0 && entry.kind != rows[i - 1].kind) {
                                Box(
                                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp)
                                        .height(1.dp).background(c.foreground.copy(alpha = .08f)),
                                )
                            }
                            MvMenuRowItem(
                                index = i,
                                totalCount = rows.size,
                                entry = entry,
                                focused = !headerCloseFocused && entry.id == rows.getOrNull(index)?.id && showKeyboardChrome,
                                inTouchMode = inTouchMode,
                                compactMenu = compactMenu,
                                ultraCompactMenu = ultraCompactMenu,
                                enterProgress = { enter.value },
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
                if (showKeyboardChrome) {
                    Text(
                        "↑ ↓ 选择 · ← → 调整 · 确定执行 · 返回关闭",
                        color = c.muted,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = if (compactMenu) 12.dp else 18.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MvMenuRowItem(
    index: Int,
    totalCount: Int,
    entry: MvMenuRow,
    focused: Boolean,
    inTouchMode: Boolean,
    compactMenu: Boolean = false,
    ultraCompactMenu: Boolean = false,
    enterProgress: () -> Float,
    requester: BringIntoViewRequester,
    onActivate: () -> Unit,
    onSemanticClick: () -> Unit,
    onStep: (Int) -> Unit,
) {
    val c = LocalPrismColors.current
    val mark = if (focused) .85f else if (inTouchMode) .65f else .28f
    val rowInteraction = remember { MutableInteractionSource() }
    val currentOnActivate by rememberUpdatedState(onActivate)
    val displayValue = if (compactMenu && entry.value.startsWith("待切换：")) {
        entry.value.removePrefix("待切换：")
    } else {
        entry.value
    }
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(horizontal = if (ultraCompactMenu) 2.dp else 4.dp)
            .bringIntoViewRequester(requester)
            .semantics(mergeDescendants = true) {
                role = if (entry.kind == MvMenuRowKind.Toggle) Role.Switch else Role.Button
                stateDescription = if (entry.kind == MvMenuRowKind.Toggle) {
                    if (entry.on) "已开启" else "已关闭"
                } else listOf(entry.value, entry.note).filter { it.isNotBlank() }.joinToString("，")
                onClick(label = entry.label) { onSemanticClick(); true }
            }
            .graphicsLayer {
                val gap = .5f * index / (totalCount - 1).coerceAtLeast(1)
                val a = ((enterProgress() - gap) / (1f - gap)).coerceIn(0f, 1f)
                alpha = a
                translationY = 12.dp.toPx() * (1f - a)
            }
            .prismRowVisual(focused = focused, cornerRadius = 10.dp)
            .pointerHoverIcon(PointerIcon.Hand)
            .pointerTapWithPress(key = index to entry.id, interactionSource = rowInteraction) {
                currentOnActivate()
            }
            .padding(horizontal = if (compactMenu) 8.dp else 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val iconBoxSize = if (ultraCompactMenu) 24.dp else 28.dp
        Box(
            Modifier.size(iconBoxSize).clip(RoundedCornerShape(8.dp))
                .background(c.accent.copy(alpha = if (focused) .18f else .10f)),
            contentAlignment = Alignment.Center,
        ) {
            Glyph(
                entry.icon,
                Modifier.size(if (ultraCompactMenu) 14.dp else 17.dp),
                c.accent.copy(alpha = if (focused) 1f else .84f),
            )
        }
        Spacer(Modifier.width(if (compactMenu) 8.dp else 12.dp))
        Column(Modifier.weight(1f).padding(end = if (compactMenu) 4.dp else 8.dp)) {
            Text(
                entry.label,
                color = c.foreground,
                fontSize = if (ultraCompactMenu) 14.sp else 15.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (entry.note.isNotBlank()) {
                Text(
                    entry.note,
                    color = if (entry.pendingConfirm) c.accent.copy(alpha = .85f) else c.muted,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (entry.kind == MvMenuRowKind.Toggle) {
            PrismCapsule(entry.on)
        } else {
            val stepArrowHit = when {
                ultraCompactMenu -> 26.dp
                compactMenu -> 32.dp
                else -> null
            }
            val stepValueMax = when {
                ultraCompactMenu -> 52.dp
                compactMenu -> 84.dp
                else -> 128.dp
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
                Spacer(Modifier.width(if (ultraCompactMenu) 1.dp else 2.dp))
                Text(
                    displayValue,
                    color = if (entry.pendingConfirm || focused) c.accent else c.muted,
                    fontSize = if (compactMenu) 12.5.sp else 13.5.sp,
                    fontWeight = if (entry.pendingConfirm) FontWeight.Medium else FontWeight.Normal,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = stepValueMax),
                )
                Spacer(Modifier.width(if (ultraCompactMenu) 1.dp else 2.dp))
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
