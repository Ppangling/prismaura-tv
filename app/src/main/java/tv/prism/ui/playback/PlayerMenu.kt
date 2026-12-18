package tv.prism.ui.playback

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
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
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismConfirmKeys
import tv.prism.ui.widgets.PrismDialog
import tv.prism.ui.widgets.RestoreFocusAfterDialog
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.viewportScrollFade

/* 一行只做一件事，控件形状说出是哪件：Step = 左右键改值（‹ v ›），Open = OK 进下一层（›），
   Toggle = 开关（胶囊），Select = 单选（确定即生效，不画箭头）。 */
internal enum class RowKind { Step, Open, Toggle, Select }
internal enum class MenuHeaderFocus { None, Back, Close }

internal const val CLEAN_LYRICS_HINT = "自动隐藏歌名、歌手、制作人员及版权声明等非歌词内容"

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
    var carQuickSubPage by remember { mutableStateOf(CarQuickSubPage.Quick) }
    var carQuickReturnTarget by remember { mutableStateOf("fav") }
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
        when {
            level == 3 -> {
                level = 2
                focusedRowId = sourceRowId
            }
            level == 2 -> {
                level = 1
                focusedRowId = parentRowId
            }
            carQuickSubPage != CarQuickSubPage.Quick -> {
                carQuickSubPage = CarQuickSubPage.Quick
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
        add(MenuEntry("heading", "纯净歌词", "", false, RowKind.Toggle, on = hideHeading,
            icon = "eyeOff", subtitle = "隐藏歌名、歌手、制作署名和版权声明"))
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
            rows.lastIndex -> scrollState.animateScrollTo(scrollState.maxValue)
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
                    subPage = carQuickSubPage,
                    onSubPageChange = { carQuickSubPage = it },
                    returnTarget = carQuickReturnTarget,
                    onReturnTargetChange = { carQuickReturnTarget = it },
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
    }
    if (searchingLyrics && lyricSearch != null) {
        LyricSearchDialog(lyricSearch, onDismiss = { searchingLyrics = false }) {
            searchingLyrics = false
            dismiss()
        }
    }
}
