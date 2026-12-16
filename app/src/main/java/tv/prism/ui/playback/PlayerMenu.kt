package tv.prism.ui.playback

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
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
import androidx.compose.ui.semantics.disabled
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
import tv.prism.library.Song
import tv.prism.lyrics.LyricCalibration
import tv.prism.lyrics.LyricProbe
import tv.prism.lyrics.LyricProbeState
import tv.prism.lyrics.LyricSources
import tv.prism.lyrics.LyricStatus
import tv.prism.playback.PlaybackMode
import tv.prism.playback.audioQualityLabel
import tv.prism.sources.MusicPlatform
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.widgets.ApplyPrismDialogWindow
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.CoverArt
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PlatformIcon
import tv.prism.ui.widgets.PrismCapsule
import tv.prism.ui.widgets.PrismConfirmKeys
import tv.prism.ui.widgets.PrismDialog
import tv.prism.ui.widgets.RestoreFocusAfterDialog
import tv.prism.ui.widgets.focusedMarquee
import tv.prism.ui.widgets.headlineVisualUnits
import tv.prism.ui.widgets.pointerTapWithPress
import tv.prism.ui.widgets.rememberVisualHoverActive
import tv.prism.ui.widgets.viewportScrollFade

/* 一行只做一件事，控件形状说出是哪件：Step = 左右键改值（‹ v ›），Open = OK 进下一层（›），
   Toggle = 开关（胶囊），Select = 单选（确定即生效，不画箭头）。 */
internal enum class RowKind { Step, Open, Toggle, Select }
internal enum class MenuHeaderFocus { None, Back, Close }

internal const val LYRIC_HEADING_HINT = "略过开头重复的歌名和歌手"

private fun calibrationText(ms: Long): String =
    if (ms == 0L) "0.0s" else "%+.1fs".format(ms / 1000f)

internal data class MenuEntry(
    val id: String,
    val label: String,
    val value: String,
    val dim: Boolean,
    val kind: RowKind,
    val on: Boolean = false,
    val active: Boolean = false,
    val icon: String = "",
    val subtitle: String = "",
    val canUp: Boolean = true,
    val canDown: Boolean = true,
    val group: Int = 0,
    val pendingConfirm: Boolean = false,
    val destructive: Boolean = false,
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PlayerMenu(
    song: Song?,
    artistName: String?, albumName: String?, sourceLabel: String, stream: String, playingTier: String,
    platform: MusicPlatform?,
    ladder: List<String>, tiers: List<String>,
    qualityEnabled: Boolean, qualitySwitching: String, qualityNotice: String,
    playMode: PlaybackMode, radioActive: Boolean, radioLoading: Boolean,
    canArtist: Boolean, canAlbum: Boolean,
    hideHeading: Boolean, onHideHeading: (Boolean) -> Unit,
    fontLevel: String, subLyrics: Boolean, offsetMs: Long, canCalibrate: Boolean,
    lyricSource: String, lyricSourceLabel: String, lyricActiveSource: String,
    lrclibEnabled: Boolean, kugouEnabled: Boolean, neteaseEnabled: Boolean,
    lyricStatus: LyricStatus, probes: Map<String, LyricProbe>, onProbe: () -> Unit,
    onLyricSource: (String?) -> Unit,
    onClose: ((() -> Unit)?) -> Unit, onQuality: (String) -> Unit,
    onAddToPlaylist: (() -> Unit)? = null,
    onRemoveFromQueue: (() -> Unit)? = null,
    onArtist: () -> Unit, onAlbum: () -> Unit,
    onOtherSources: (() -> Unit)?, onMv: (() -> Unit)? = null,
    onFontLevel: (String) -> Unit, onSubLyrics: (Boolean) -> Unit, onCalibration: (Long) -> Unit,
    onMode: () -> Unit, onModeStep: (Int) -> Unit, onRadio: () -> Unit,
    startRowId: String? = null,
    lyricSearch: tv.prism.LyricSearch? = null, lyricPluginSearch: Boolean = false,
    playing: Boolean = false,
    favorite: Boolean = false,
    onTogglePlay: (() -> Unit)? = null,
    onPrevious: (() -> Unit)? = null,
    onNext: (() -> Unit)? = null,
    onToggleFavorite: (() -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    val palette = rememberPlaybackDrawerPalette(c)
    val motion = LocalAuraMotion.current
    val tier = LocalAuraVisualTier.current
    val menuProfile = LocalDeviceProfile.current
    val menuInputMode = LocalInputModeManager.current
    val view = LocalView.current
    val inTouchMode = rememberInTouchMode()
    var dpadActive by remember { mutableStateOf(!inTouchMode) }
    val animateMenu = motion && tier != AuraVisualTier.Lite
    var level by remember { mutableIntStateOf(1) }
    var headerFocus by remember(level) { mutableStateOf(MenuHeaderFocus.None) }
    // Returning from lyric settings restores the parent row.
    var parentRowId by remember { mutableStateOf("lyric") }
    var searchingLyrics by remember(lyricSearch) { mutableStateOf(false) }
    var sourceRowId by remember { mutableStateOf("source") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(inTouchMode) {
        if (inTouchMode) dpadActive = false
    }
    val enter = remember { Animatable(if (animateMenu) 0f else 1f) }
    LaunchedEffect(Unit) { if (animateMenu) enter.animateTo(1f, tween(210, easing = FastOutSlowInEasing)) }
    var closing by remember { mutableStateOf(false) }
    var afterClose by remember { mutableStateOf<(() -> Unit)?>(null) }
    var draftQuality by remember(song?.key, playingTier, qualitySwitching) { mutableStateOf<String?>(null) }
    var draftRadio by remember(radioActive, radioLoading) { mutableStateOf<Boolean?>(null) }
    fun dismiss(action: (() -> Unit)? = null) {
        if (!closing) {
            draftQuality = null
            draftRadio = null
            afterClose = action
            closing = true
        }
    }
    LaunchedEffect(closing) {
        if (closing) {
            if (animateMenu) enter.animateTo(0f, tween(150))
            onClose(afterClose)
        }
    }

    val rungs = ladder.ifEmpty { tiers }
    val usable = if (qualityEnabled) rungs.filter { tiers.isEmpty() || it in tiers } else emptyList()
    val current = playingTier.ifBlank { usable.lastOrNull().orEmpty() }
    val previewQuality = draftQuality?.takeIf { it in usable } ?: current
    val stepping = qualitySwitching.isNotBlank()
    val hasPendingQuality = !stepping && draftQuality != null && previewQuality != current
    val at = usable.indexOfFirst { it == previewQuality }
    val canUp = if (at < 0) usable.isNotEmpty() else at < usable.lastIndex
    val canDown = if (at < 0) usable.isNotEmpty() else at > 0
    val qualityValue = when {
        stepping -> "切换中…"
        hasPendingQuality -> "待切换：${audioQualityLabel(previewQuality)}"
        !qualityEnabled -> "本地"
        usable.isEmpty() -> "不支持"
        current.isBlank() -> "—"
        else -> audioQualityLabel(current)
    }

    val previewRadio = draftRadio ?: radioActive
    val hasPendingRadio = !radioLoading && draftRadio != null && draftRadio != radioActive

    val shortMenuViewport = LocalPrismViewport.current.isShortHeight
    val level1 = buildList {
        add(
            MenuEntry(
                id = "quality",
                label = "音源档位",
                value = qualityValue,
                dim = !stepping && !canUp && !canDown && !hasPendingQuality,
                kind = RowKind.Step,
                icon = "fader",
                subtitle = if (shortMenuViewport && stream.isNotBlank()) stream else "",
                canUp = canUp && !stepping,
                canDown = canDown && !stepping,
                group = 0,
                pendingConfirm = hasPendingQuality,
            ),
        )
        if (song != null && onAddToPlaylist != null) {
            add(MenuEntry("addToPlaylist", "添加到歌单", "", false, RowKind.Open, icon = "queueAdd", group = 1))
        }
        if (canArtist) add(MenuEntry("artist", "查看歌手", "", false, RowKind.Open, icon = "artist", group = 1))
        if (canAlbum) add(MenuEntry("album", "查看专辑", "", false, RowKind.Open, icon = "album", group = 1))
        if (onOtherSources != null) add(MenuEntry("sources", "其他音源", "", false, RowKind.Open, icon = "layers", group = 1))
        if (onMv != null) add(MenuEntry("mv", "观看 MV", "", false, RowKind.Open, icon = "mv", group = 1))
        add(MenuEntry("lyric", "歌词", fontLevel, false, RowKind.Open, icon = "lyric", group = 2))
        add(MenuEntry("mode", "播放模式", playMode.label, false, RowKind.Step, icon = playbackModeIcon(playMode), group = 2))
        add(
            MenuEntry(
                id = "radio",
                label = "极光电台",
                value = when {
                    radioLoading -> "准备中"
                    hasPendingRadio -> if (previewRadio) "‹ 待切换：开启 ›" else "‹ 待切换：关闭 ›"
                    else -> ""
                },
                dim = radioLoading,
                kind = RowKind.Toggle,
                on = previewRadio,
                icon = "radio",
                group = 2,
                pendingConfirm = hasPendingRadio,
            ),
        )
        if (song != null && onRemoveFromQueue != null) {
            add(
                MenuEntry(
                    id = "removeFromQueue",
                    label = "移出播放队列",
                    value = "",
                    dim = false,
                    kind = RowKind.Select,
                    icon = "trash",
                    group = 3,
                    destructive = true,
                ),
            )
        }
    }
    val defaultLevel1RowId = level1.firstOrNull { !it.dim && !it.destructive }?.id
        ?: level1.firstOrNull { !it.destructive }?.id
        ?: level1.firstOrNull()?.id
        ?: "quality"
    var focusedRowId by remember {
        mutableStateOf(
            startRowId?.takeIf { id -> level1.any { it.id == id } } ?: defaultLevel1RowId,
        )
    }
    fun back() {
        when (level) {
            2 -> {
                level = 1
                focusedRowId = parentRowId
            }
            3 -> {
                level = 2
                focusedRowId = sourceRowId
            }
            else -> dismiss()
        }
    }
    LaunchedEffect(startRowId) {
        if (startRowId != null && level1.any { it.id == startRowId }) {
            focusedRowId = startRowId
        }
    }
    LaunchedEffect(song?.key) {
        if (level == 1 && level1.firstOrNull { it.id == focusedRowId }?.destructive == true) {
            focusedRowId = defaultLevel1RowId
        }
    }
    val level2 = buildList {
        val fontIdx = lyricFontLevels.indexOf(fontLevel).coerceAtLeast(0)
        add(
            MenuEntry(
                id = "font",
                label = "字号",
                value = fontLevel,
                dim = false,
                kind = RowKind.Step,
                icon = "fontSize",
                canDown = fontIdx > 0,
                canUp = fontIdx < lyricFontLevels.lastIndex,
            ),
        )
        add(MenuEntry("heading", "隐藏片头信息", "", false, RowKind.Toggle, on = hideHeading, icon = "eyeOff"))
        add(MenuEntry("sub", "翻译与注音", "", false, RowKind.Toggle, on = subLyrics, icon = "layers"))
        val currentSource = lyricSourceLabel.ifBlank {
            if (lyricSource.isBlank()) "自动" else LyricSources.label(lyricSource)
        }
        val sourceValue = when (lyricStatus) {
            LyricStatus.Loading -> "$currentSource · 加载中"
            LyricStatus.Error -> "$currentSource · 失败"
            else -> currentSource
        }
        if (lyricSearch != null) {
            add(MenuEntry("searchLyric", "搜索歌词", "", false, RowKind.Open, icon = "search"))
        }
        if (lrclibEnabled || kugouEnabled || neteaseEnabled || lyricPluginSearch || lyricSource.isNotBlank()) {
            add(MenuEntry("source", "歌词来源", sourceValue, false, RowKind.Open, icon = "list"))
        }
        if (lyricStatus == LyricStatus.Error || lyricStatus is LyricStatus.Empty) {
            add(MenuEntry("retryLyric", "重新获取歌词", "", false, RowKind.Select, icon = "refresh"))
        }
        if (canCalibrate) {
            add(
                MenuEntry(
                    id = "calibrate",
                    label = "时间校准",
                    value = calibrationText(offsetMs),
                    dim = false,
                    kind = RowKind.Step,
                    icon = "history",
                    canDown = offsetMs > -5_000L,
                    canUp = offsetMs < 5_000L,
                ),
            )
        }
    }
    val enabledSources = buildList {
        if (lrclibEnabled) add(LyricSources.LRCLIB to "LRCLIB")
        if (kugouEnabled) add(LyricSources.KUGOU to "酷狗音乐")
        if (neteaseEnabled) add(LyricSources.NETEASE to "网易云音乐")
    }
    val settled = probes.isNotEmpty() && probes.values.none { it.state == LyricProbeState.LOADING }
    val bestId = if (settled) {
        enabledSources.map { it.first }
            .filter { probes[it]?.state == LyricProbeState.READY }
            .maxByOrNull { probes[it]?.payload?.score ?: Int.MIN_VALUE }
    } else null
    val activeId = lyricSource.ifBlank { lyricActiveSource }
    val level3 = buildList {
        if (lyricSource.isNotBlank()) {
            add(MenuEntry("restore", "恢复自动选择", "", false, RowKind.Select, icon = "lyric"))
        }
        fun addSource(id: String, name: String) {
            val state = probes[id]?.state ?: LyricProbeState.LOADING
            val isActive = activeId == id
            add(
                MenuEntry(
                    id = id,
                    label = name,
                    value = when {
                        isActive -> "使用中"
                        state == LyricProbeState.LOADING -> "查询中…"
                        state == LyricProbeState.READY && id == bestId -> "最佳匹配"
                        state == LyricProbeState.READY -> "可用"
                        state == LyricProbeState.EMPTY -> "无结果"
                        state == LyricProbeState.FAILED -> "重试"
                        else -> "不支持"
                    },
                    dim = state == LyricProbeState.EMPTY || state == LyricProbeState.UNSUPPORTED,
                    kind = RowKind.Select,
                    active = isActive,
                    icon = "layers",
                ),
            )
        }
        addSource(LyricSources.PLUGIN, "音源插件")
        enabledSources.forEach { (id, name) -> addSource(id, name) }
    }
    val rows = when (level) {
        1 -> level1
        2 -> level2
        else -> level3
    }
    val rowIds = rows.map { it.id }
    var lastRowIndex by remember(level) { mutableIntStateOf(0) }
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
    val scrollState = rememberScrollState()
    val rowRequesters = remember(level, rowIds) { List(rows.size) { BringIntoViewRequester() } }
    LaunchedEffect(level, index, rowIds, song?.key, scrollState.maxValue) {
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

    fun stepFont(dir: Int) {
        val options = lyricFontLevels
        val i = options.indexOf(fontLevel).coerceAtLeast(0)
        onFontLevel(options[(i + dir).coerceIn(0, options.lastIndex)])
    }

    fun stepQuality(dir: Int) {
        if (!qualityEnabled || stepping || usable.isEmpty()) return
        val activeTier = draftQuality?.takeIf { it in usable } ?: current
        val here = usable.indexOfFirst { it == activeTier }
        val next = if (here >= 0) usable.getOrNull(here + dir)
        else if (dir > 0) usable.firstOrNull { it != activeTier } else usable.lastOrNull { it != activeTier }
        if (next != null) {
            draftQuality = if (next == current) null else next
        }
    }

    fun activate(at: Int) {
        val entry = rows.getOrNull(at) ?: return
        if (entry.dim) return
        when (entry.id) {
            "quality" -> if (qualityEnabled && !stepping) {
                val pending = draftQuality?.takeIf { it in usable && it != current }
                if (pending != null) {
                    draftQuality = null
                    onQuality(pending)
                } else if (usable.size > 1) {
                    val here = usable.indexOfFirst { it == current }
                    val next = if (here >= 0) usable.getOrNull(here + 1) else usable.firstOrNull { it != current }
                    if (next != null && next != current) onQuality(next)
                }
            }
            "addToPlaylist" -> dismiss(onAddToPlaylist)
            "removeFromQueue" -> dismiss(onRemoveFromQueue)
            "artist" -> dismiss(onArtist)
            "album" -> dismiss(onAlbum)
            "sources" -> dismiss(onOtherSources)
            "mv" -> dismiss(onMv)
            "lyric" -> {
                parentRowId = entry.id
                level = 2
                focusedRowId = level2.firstOrNull()?.id.orEmpty()
            }
            "mode" -> onMode()
            "radio" -> if (!radioLoading) {
                val target = draftRadio ?: !radioActive
                draftRadio = null
                if (target != radioActive) onRadio()
            }
            "font" -> {
                val i = lyricFontLevels.indexOf(fontLevel).coerceAtLeast(0)
                if (i < lyricFontLevels.lastIndex) onFontLevel(lyricFontLevels[i + 1])
            }
            "heading" -> onHideHeading(!hideHeading)
            "sub" -> onSubLyrics(!subLyrics)
            "searchLyric" -> searchingLyrics = true
            "retryLyric" -> onLyricSource(null)
            "source" -> {
                sourceRowId = entry.id
                onProbe()
                level = 3
                focusedRowId = level3.firstOrNull()?.id.orEmpty()
            }
            "restore" -> {
                onLyricSource(null)
                dismiss()
            }
            "plugin", "lrclib", "kugou", "netease" ->
                if (probes[entry.id]?.state == LyricProbeState.FAILED) onProbe()
                else {
                    onLyricSource(entry.id)
                    dismiss()
                }
            "calibrate" -> onCalibration((offsetMs + 100).coerceIn(-LyricCalibration.LIMIT_MS, LyricCalibration.LIMIT_MS))
        }
    }

    fun adjustRow(at: Int, dir: Int) {
        val entry = rows.getOrNull(at) ?: return
        if (entry.dim) return
        when (entry.id) {
            "quality" -> stepQuality(dir)
            "mode" -> onModeStep(dir)
            "radio" -> if (!radioLoading) {
                val target = dir > 0
                draftRadio = if (target == radioActive) null else target
            }
            "font" -> stepFont(dir)
            "heading" -> onHideHeading(dir > 0)
            "sub" -> onSubLyrics(dir > 0)
            "calibrate" -> onCalibration((offsetMs + dir * 100L).coerceIn(-LyricCalibration.LIMIT_MS, LyricCalibration.LIMIT_MS))
            "addToPlaylist", "artist", "album", "lyric", "source", "searchLyric", "sources", "mv", "error" -> if (dir > 0) activate(at)
            else -> Unit
        }
    }

    val currentActivate by rememberUpdatedState<(Int) -> Unit> { activate(it) }
    val currentAdjust by rememberUpdatedState<(Int, Int) -> Unit> { at, dir -> adjustRow(at, dir) }
    val currentBack by rememberUpdatedState<() -> Unit> { back() }
    val currentDismiss by rememberUpdatedState<(() -> Unit) -> Unit> { dismiss(it) }

    PrismDialog(onDismissRequest = { currentBack() }, applyEdgeInsets = false) {
        ApplyPrismDialogWindow(dimAmount = 0f, allowBlur = false)
        val dialogWindowFocused = LocalWindowInfo.current.isWindowFocused
        val dialogViewport = LocalPrismViewport.current
        val useCarQuickMenu = dialogViewport.isCarSplitMenuCapable && level == 1 && startRowId == null
        LaunchedEffect(dialogWindowFocused, inTouchMode, useCarQuickMenu) {
            if (dialogWindowFocused && !useCarQuickMenu) {
                menuInputMode.requestKeyboardModeIfRemote(menuProfile, view.isInTouchMode)
                if (!inTouchMode) {
                    repeat(4) {
                        withFrameNanos { }
                        if (runCatching { focus.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
                    }
                }
            }
        }
        RestoreFocusAfterDialog(open = searchingLyrics, origin = focus, fallback = focus)
        if (useCarQuickMenu) {
            val quickMoreEntries = remember(level1) {
                level1.filterNot { it.id == "quality" || it.id == "addToPlaylist" || it.id == "mode" }
            }
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = enter.value }) {
                CarPlayerQuickMenu(
                    song = song,
                    artistName = artistName,
                    playing = playing,
                    favorite = favorite,
                    playMode = playMode,
                    qualityLabel = qualityValue,
                    usableTiers = usable,
                    currentTier = current,
                    qualityEnabled = qualityEnabled,
                    qualitySwitching = qualitySwitching,
                    qualityNotice = qualityNotice,
                    moreEntries = quickMoreEntries,
                    onTogglePlay = onTogglePlay,
                    onPrevious = onPrevious,
                    onNext = onNext,
                    onToggleFavorite = onToggleFavorite,
                    onAddToPlaylist = onAddToPlaylist?.let { action -> { dismiss(action) } },
                    onSelectQuality = onQuality,
                    onCycleMode = onMode,
                    onActivateMoreEntry = { entry ->
                        val idx = level1.indexOfFirst { it.id == entry.id }
                        if (idx >= 0) activate(idx)
                    },
                    onDismiss = { dismiss {} },
                )
            }
            return@PrismDialog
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
            LaunchedEffect(level, closing) {
                confirmKeyDown = -1
                if (closing) menuKeyDown = -1
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = enter.value }
                    .background(palette.scrim)
                    .pointerInput(Unit) { detectTapGestures { currentDismiss {} } },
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
                            if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) {
                                back()
                            }
                            return@onPreviewKeyEvent true
                        }
                        if (event.key == Key.Menu) {
                            val code = event.nativeKeyEvent.keyCode
                            if (event.type == KeyEventType.KeyDown) {
                                if (event.nativeKeyEvent.repeatCount == 0) menuKeyDown = code
                            } else if (event.type == KeyEventType.KeyUp) {
                                val held = menuKeyDown == code
                                menuKeyDown = -1
                                if (held && !event.nativeKeyEvent.isCanceled) dismiss {}
                            }
                            return@onPreviewKeyEvent true
                        }
                        if (event.key in PrismConfirmKeys) {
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
                                    when (headerFocus) {
                                        MenuHeaderFocus.Close -> dismiss {}
                                        MenuHeaderFocus.Back -> back()
                                        MenuHeaderFocus.None -> activate(currentIndex())
                                    }
                                }
                            }
                            return@onPreviewKeyEvent true
                        }
                        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when {
                            event.key == Key.DirectionUp -> {
                                dpadActive = true
                                if (headerFocus == MenuHeaderFocus.None) {
                                    val cur = currentIndex()
                                    if (cur > 0) {
                                        focusedRowId = rows[cur - 1].id
                                    } else {
                                        headerFocus = if (level > 1) MenuHeaderFocus.Back else MenuHeaderFocus.Close
                                    }
                                }
                                true
                            }
                            event.key == Key.DirectionDown -> {
                                dpadActive = true
                                if (headerFocus != MenuHeaderFocus.None) {
                                    headerFocus = MenuHeaderFocus.None
                                    rows.firstOrNull()?.let { focusedRowId = it.id }
                                } else {
                                    val cur = currentIndex()
                                    focusedRowId = rows[(cur + 1).coerceAtMost(rows.lastIndex)].id
                                }
                                true
                            }
                            event.key == Key.DirectionLeft -> {
                                dpadActive = true
                                if (headerFocus != MenuHeaderFocus.None) {
                                    if (level > 1 && headerFocus == MenuHeaderFocus.Close) {
                                        headerFocus = MenuHeaderFocus.Back
                                    }
                                } else {
                                    adjustRow(currentIndex(), -1)
                                }
                                true
                            }
                            event.key == Key.DirectionRight -> {
                                dpadActive = true
                                if (headerFocus != MenuHeaderFocus.None) {
                                    if (level > 1 && headerFocus == MenuHeaderFocus.Back) {
                                        headerFocus = MenuHeaderFocus.Close
                                    }
                                } else {
                                    adjustRow(currentIndex(), 1)
                                }
                                true
                            }
                            else -> false
                        }
                    }
                    .focusable(),
            ) {
                PlayerMenuHeader(
                    level = level,
                    song = song,
                    artistName = artistName,
                    albumName = albumName,
                    sourceLabel = sourceLabel,
                    stream = stream,
                    platform = platform,
                    qualityNotice = qualityNotice,
                    compact = metrics.compact,
                    short = metrics.short,
                    headerFocus = if (showKeyboardChrome) headerFocus else MenuHeaderFocus.None,
                    onBack = { currentBack() },
                    onDismiss = { currentDismiss {} },
                )
                Spacer(Modifier.height(metrics.headerGap))
                Box(Modifier.weight(1f, fill = false)) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .viewportScrollFade(scrollState, topFade = 14.dp, bottomFade = 14.dp)
                            .verticalScroll(scrollState)
                            .padding(top = 2.dp, bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(metrics.rowSpacing),
                    ) {
                        rows.forEachIndexed { i, entry ->
                            if (level == 1 && i > 0 && entry.group != rows[i - 1].group) {
                                val caption = when (entry.group) {
                                    1 -> "歌曲"
                                    2 -> "播放"
                                    3 -> "管理"
                                    else -> ""
                                }
                                if (caption.isNotEmpty()) {
                                    PlaybackDrawerSectionCaption(caption, topPadding = if (metrics.short) 2.dp else 4.dp)
                                }
                            }
                            PlayerMenuRow(
                                index = i,
                                entry = entry,
                                focused = headerFocus == MenuHeaderFocus.None && entry.id == rows.getOrNull(index)?.id && showKeyboardChrome,
                                inTouchMode = inTouchMode,
                                touchFirst = menuProfile.touchFirst,
                                compactMenu = metrics.compact,
                                ultraCompactMenu = metrics.ultraCompact,
                                requester = rowRequesters[i],
                                onActivate = {
                                    dpadActive = false
                                    headerFocus = MenuHeaderFocus.None
                                    focusedRowId = entry.id
                                    currentActivate(i)
                                },
                                onSemanticClick = {
                                    headerFocus = MenuHeaderFocus.None
                                    focusedRowId = entry.id
                                    activate(i)
                                },
                                onStep = { dir ->
                                    dpadActive = false
                                    headerFocus = MenuHeaderFocus.None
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
    if (searchingLyrics && lyricSearch != null) {
        LyricSearchDialog(lyricSearch, onDismiss = { searchingLyrics = false }) {
            searchingLyrics = false
            dismiss()
        }
    }
}

@Composable
private fun PlayerMenuHeader(
    level: Int,
    song: Song?,
    artistName: String?,
    albumName: String?,
    sourceLabel: String,
    stream: String,
    platform: MusicPlatform?,
    qualityNotice: String,
    compact: Boolean,
    short: Boolean,
    headerFocus: MenuHeaderFocus,
    onBack: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalPrismColors.current
    if (level == 1) {
        val displayTitle = song?.title?.ifBlank { artistName ?: "未知歌曲" } ?: (artistName ?: "未知歌手")
        val titleUnits = remember(displayTitle) { headlineVisualUnits(displayTitle) }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (song != null) {
                val thumbSize = if (short) 32.dp else 38.dp
                CoverArt(
                    song = song,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(thumbSize)
                        .border(.75.dp, c.foreground.copy(alpha = .08f), RoundedCornerShape(7.dp)),
                    radius = 7.dp,
                    sampleSize = 128,
                    artwork = tv.prism.playback.effectivePlaybackArtwork(song),
                    fallbackArtwork = tv.prism.playback.fallbackPlaybackArtwork(song),
                    fallback = {
                        tv.prism.ui.widgets.SongVinylDisc(
                            songKey = song.key,
                            title = song.title,
                            modifier = Modifier.padding(top = 2.dp).size(thumbSize),
                        )
                    },
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (short) 2.dp else 3.dp)) {
                Text(
                    displayTitle,
                    modifier = if (short) Modifier.fillMaxWidth().focusedMarquee(true) else Modifier,
                    color = c.foreground,
                    fontSize = when {
                        short -> 15.sp
                        titleUnits > 28 -> 15.5.sp
                        compact -> 17.sp
                        else -> 18.sp
                    },
                    lineHeight = when {
                        short -> 19.sp
                        titleUnits > 28 -> 21.sp
                        else -> 23.sp
                    },
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.2).sp,
                    maxLines = if (short) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Box(Modifier.fillMaxWidth().heightIn(min = if (short) 16.dp else 18.dp), contentAlignment = Alignment.CenterStart) {
                    if (qualityNotice.isNotBlank()) {
                        Text(
                            qualityNotice,
                            color = c.accent,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        val metaLine = if (short) {
                            artistName?.takeIf { it.isNotBlank() } ?: sourceLabel
                        } else {
                            listOfNotNull(
                                artistName?.takeIf { it.isNotBlank() },
                                albumName?.takeIf { it.isNotBlank() && it != artistName && it != displayTitle },
                                sourceLabel.takeIf { it.isNotBlank() },
                                stream.takeIf { it.isNotBlank() },
                            ).joinToString(" · ")
                        }
                        if (metaLine.isNotBlank() || platform != null) {
                            Row(
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                if (platform != null) {
                                    PlatformIcon(platform, Modifier.padding(top = 2.dp).size(12.dp))
                                }
                                if (metaLine.isNotBlank()) {
                                    Text(
                                        metaLine,
                                        color = c.muted,
                                        fontSize = 12.sp,
                                        lineHeight = 16.sp,
                                        style = TextStyle(fontFeatureSettings = "tnum"),
                                        maxLines = if (short || compact) 1 else 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            PlaybackMenuHeaderIcon(
                icon = "close",
                description = "关闭菜单",
                color = c.muted,
                focused = headerFocus == MenuHeaderFocus.Close,
                onClick = onDismiss,
            )
        }
    } else {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PlaybackMenuHeaderIcon(
                icon = "back",
                description = "返回上一级",
                color = c.foreground,
                focused = headerFocus == MenuHeaderFocus.Back,
                onClick = onBack,
            )
            Text(
                if (level == 3) "歌词来源" else "歌词",
                color = c.foreground,
                fontSize = if (compact) 18.sp else 19.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.3).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            PlaybackMenuHeaderIcon(
                icon = "close",
                description = "关闭菜单",
                color = c.muted,
                focused = headerFocus == MenuHeaderFocus.Close,
                onClick = onDismiss,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PlayerMenuRow(
    index: Int,
    entry: MenuEntry,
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
    val mark = when {
        entry.dim -> .2f
        focused -> .92f
        inTouchMode -> .70f
        else -> .38f
    }
    val rowInteraction = remember { MutableInteractionSource() }
    val hoverInteraction = remember { MutableInteractionSource() }
    val rawHovered by hoverInteraction.collectIsHoveredAsState()
    val hovered = rememberVisualHoverActive(rawHovered)
    val currentOnActivate by rememberUpdatedState(onActivate)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = if (touchFirst) 48.dp else 44.dp)
            .semantics(mergeDescendants = true) {
                role = if (entry.kind == RowKind.Toggle) Role.Switch else Role.Button
                stateDescription = if (entry.kind == RowKind.Toggle) {
                    if (entry.on) "已开启" else "已关闭"
                } else entry.value
                if (entry.dim) disabled() else onClick(label = entry.label) { onSemanticClick(); true }
            }
            .bringIntoViewRequester(requester)
            .hoverable(hoverInteraction)
            .playbackDrawerRowSurface(
                focused = focused,
                active = entry.active,
                destructive = entry.destructive,
                dim = entry.dim,
                hovered = hovered,
                cornerRadius = 10.dp,
            )
            .then(
                if (!entry.dim) {
                    Modifier
                        .pointerHoverIcon(PointerIcon.Hand)
                        .pointerTapWithPress(key = index to entry.id, interactionSource = rowInteraction) {
                            currentOnActivate()
                        }
                } else {
                    Modifier.pointerInput(index, entry.id) { detectTapGestures { } }
                },
            )
            .padding(
                horizontal = if (ultraCompactMenu) 10.dp else 12.dp,
                vertical = 7.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (entry.icon.isNotEmpty()) {
            Glyph(
                entry.icon,
                Modifier.size(if (ultraCompactMenu) 16.dp else 18.dp),
                when {
                    entry.dim -> c.muted.copy(alpha = .35f)
                    entry.destructive -> c.danger
                    else -> c.accent
                },
            )
            Spacer(Modifier.width(if (ultraCompactMenu) 8.dp else 10.dp))
        }
        Column(Modifier.weight(1f).padding(end = if (compactMenu) 6.dp else 8.dp)) {
            Text(
                entry.label,
                color = when {
                    entry.dim -> c.muted.copy(alpha = .42f)
                    entry.destructive -> c.danger
                    else -> c.foreground
                },
                fontSize = if (ultraCompactMenu) 13.5.sp else 14.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (entry.subtitle.isNotBlank()) {
                Text(
                    entry.subtitle,
                    modifier = Modifier.focusedMarquee(focused || (inTouchMode && entry.id == "quality")),
                    color = c.muted,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val settle = when {
            entry.dim -> c.muted.copy(alpha = .42f)
            entry.pendingConfirm || entry.active || focused || (entry.kind == RowKind.Toggle && entry.on) || entry.value == "使用中" -> c.accent
            else -> c.muted
        }
        val displayValue = if (compactMenu && entry.value.contains("待切换：")) {
            if (entry.kind == RowKind.Toggle) "" else entry.value.removePrefix("待切换：")
        } else {
            entry.value
        }
        when (entry.kind) {
            RowKind.Toggle -> {
                if (displayValue.isNotEmpty()) {
                    Text(
                        displayValue,
                        color = settle,
                        fontSize = if (compactMenu) 12.sp else 12.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = if (ultraCompactMenu) 52.dp else if (compactMenu) 76.dp else 120.dp),
                    )
                    Spacer(Modifier.width(if (compactMenu) 6.dp else 8.dp))
                }
                PrismCapsule(entry.on)
            }
            RowKind.Step -> {
                val stepArrowHit = if (ultraCompactMenu) 24.dp else if (compactMenu) 28.dp else 30.dp
                val stepValueMax = if (ultraCompactMenu) 52.dp else if (compactMenu) 80.dp else 124.dp
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PlaybackMenuStepArrow(
                        symbol = "‹",
                        description = "${entry.label} 减小",
                        color = if (entry.canDown && !entry.dim) c.accent.copy(alpha = mark) else c.muted.copy(alpha = .22f),
                        enabled = entry.canDown && !entry.dim,
                        key = index to entry.id,
                        minHitSize = stepArrowHit,
                    ) { onStep(-1) }
                    Spacer(Modifier.width(2.dp))
                    if (displayValue.isNotEmpty()) {
                        Text(
                            displayValue,
                            color = settle,
                            fontSize = if (compactMenu) 12.sp else 13.sp,
                            fontWeight = if (entry.pendingConfirm) FontWeight.Medium else FontWeight.Normal,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = stepValueMax),
                        )
                    }
                    Spacer(Modifier.width(2.dp))
                    PlaybackMenuStepArrow(
                        symbol = "›",
                        description = "${entry.label} 增大",
                        color = if (entry.canUp && !entry.dim) c.accent.copy(alpha = mark) else c.muted.copy(alpha = .22f),
                        enabled = entry.canUp && !entry.dim,
                        key = index to entry.id,
                        minHitSize = stepArrowHit,
                    ) { onStep(1) }
                }
            }
            RowKind.Open, RowKind.Select -> {
                val showChevron = entry.kind == RowKind.Open && !entry.dim
                val openValueMax = if (ultraCompactMenu) 64.dp else if (compactMenu) 84.dp else 132.dp
                if (displayValue.isNotEmpty()) {
                    Text(
                        displayValue,
                        color = settle,
                        fontSize = if (compactMenu) 12.sp else 12.5.sp,
                        fontWeight = if (entry.active) FontWeight.Medium else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = openValueMax),
                    )
                }
                if (entry.active) {
                    Spacer(Modifier.width(6.dp))
                    Glyph("check", Modifier.size(13.dp), c.accent)
                } else if (showChevron) {
                    Spacer(Modifier.width(6.dp))
                    Glyph("chevR", Modifier.size(12.dp), c.muted.copy(alpha = if (focused) .90f else .60f))
                }
            }
        }
    }
}
