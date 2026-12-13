package tv.prism.ui.playback

import tv.prism.ui.requestKeyboardModeIfRemote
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
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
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
import tv.prism.ui.widgets.pointerTapWithPress
import tv.prism.ui.widgets.prismOpticalSurface
import tv.prism.ui.widgets.prismRowVisual
import tv.prism.ui.widgets.prismSafeDrawingPadding
import tv.prism.ui.widgets.viewportScrollFade

/* 一行只做一件事，控件形状说出是哪件：Step = 左右键改值（‹ v ›），Open = OK 进下一层（›），
   Toggle = 开关（胶囊），Select = 单选（确定即生效，不画箭头）。 */
private enum class RowKind { Step, Open, Toggle, Select }
internal enum class MenuHeaderFocus { None, Back, Close }

internal const val LYRIC_HEADING_HINT = "略过开头重复的歌名和歌手"

private fun calibrationText(ms: Long): String =
    if (ms == 0L) "0.0s" else "%+.1fs".format(ms / 1000f)

private data class MenuEntry(
    /* 行的身份。列表按能力增减行，位置不再稳定，按键只能按身份分发。 */
    val id: String,
    val label: String, val value: String, val dim: Boolean, val kind: RowKind,
    val on: Boolean = false, val icon: String = "",
    /* 步进行在两端是走不动的。箭头按方向单独画：没有下一档就不画那个箭头，
       比「画着箭头但按了没反应」诚实。 */
    val canUp: Boolean = true, val canDown: Boolean = true,
    /* 这一行为什么不能动。放在行尾当理由，不靠用户猜。 */
    val note: String = "",
    val group: Int = 0,
    val pendingConfirm: Boolean = false,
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
    onSongActions: (() -> Unit)? = null,
    onArtist: () -> Unit, onAlbum: () -> Unit,
    onOtherSources: (() -> Unit)?, onMv: (() -> Unit)? = null,
    onFontLevel: (String) -> Unit, onSubLyrics: (Boolean) -> Unit, onCalibration: (Long) -> Unit,
    onMode: () -> Unit, onModeStep: (Int) -> Unit, onRadio: () -> Unit,
    startRowId: String? = null,
    lyricSearch: tv.prism.LyricSearch? = null, lyricPluginSearch: Boolean = false,
) {
    val c = LocalPrismColors.current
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
    val informationHeight = with(LocalDensity.current) { 34.sp.toDp() }
    var focusedRowId by remember { mutableStateOf(startRowId ?: "quality") }
    // Returning from lyric settings restores the parent row.
    var parentRowId by remember { mutableStateOf("lyric") }
    var searchingLyrics by remember(lyricSearch) { mutableStateOf(false) }
    var sourceRowId by remember { mutableStateOf("source") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(inTouchMode) {
        if (inTouchMode) dpadActive = false
    }
    val enter = remember { Animatable(if (animateMenu) 0f else 1f) }
    LaunchedEffect(Unit) { if (animateMenu) enter.animateTo(1f, tween(220, easing = FastOutSlowInEasing)) }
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
    fun back() {
        when (level) {
            2 -> { level = 1; focusedRowId = parentRowId }
            3 -> { level = 2; focusedRowId = sourceRowId }
            else -> dismiss()
        }
    }
    LaunchedEffect(closing) {
        if (closing) {
            if (animateMenu) enter.animateTo(0f, tween(150))
            onClose(afterClose)
        }
    }

    /* Exclude tiers already found unavailable for this song. 被过滤掉的那一档不再出现在
       步进里 —— 能滚到的每一档都真的能播，比「滚过去才发现不支持」少一次失望。 */
    val rungs = ladder.ifEmpty { tiers }
    val usable = if (qualityEnabled) rungs.filter { tiers.isEmpty() || it in tiers } else emptyList()
    val current = playingTier.ifBlank { usable.lastOrNull().orEmpty() }
    val previewQuality = draftQuality?.takeIf { it in usable } ?: current
    val stepping = qualitySwitching.isNotBlank()
    val hasPendingQuality = !stepping && draftQuality != null && previewQuality != current
    val at = usable.indexOfFirst { it == previewQuality }
    /* 当前播放的档位可能不在这首歌的可用列表里（音源回退过一档）。那时两个方向都还能换，
       取那一侧最近的一档；否则按位置判断两端。 */
    val canUp = if (at < 0) usable.isNotEmpty() else at < usable.lastIndex
    val canDown = if (at < 0) usable.isNotEmpty() else at > 0
    /* 取流途中把箭头收掉：这一段按键确实不生效，画着箭头等于承诺下一次按下会动。
       行本身不压灰 —— 「切换中…」要是灰色的，看起来像失败了。 */
    val qualityNote = when {
        stepping -> audioQualityLabel(qualitySwitching)
        hasPendingQuality -> if (inTouchMode) "点击应用切换" else "按确定切换"
        !qualityEnabled -> "本地文件"
        usable.isEmpty() -> "本音源未提供音质"
        usable.size < 2 -> "仅此一档"
        else -> ""
    }
    val qualityValue = when {
        stepping -> "切换中…"
        hasPendingQuality -> "待切换：${audioQualityLabel(previewQuality)}"
        current.isBlank() -> "—"
        else -> audioQualityLabel(current)
    }

    val previewRadio = draftRadio ?: radioActive
    val hasPendingRadio = !radioLoading && draftRadio != null && draftRadio != radioActive

    /* 拿不到的歌手/专辑直接不出这一行：一行灰字既没有信息量，也挡着下面的入口。
       头部本来就在显示歌手和专辑名，删掉这两行不丢信息。 */
    val level1 = buildList {
        add(MenuEntry("quality", "音源档位", qualityValue, !stepping && !canUp && !canDown && !hasPendingQuality, RowKind.Step,
            icon = "fader", canUp = canUp && !stepping, canDown = canDown && !stepping, note = qualityNote, group = 0, pendingConfirm = hasPendingQuality))
        if (song != null && onSongActions != null) {
            add(MenuEntry("songActions", "添加到歌单 / 更多", "", false, RowKind.Open, icon = "plus", group = 1))
        }
        if (canArtist) add(MenuEntry("artist", "查看歌手", "", false, RowKind.Open, icon = "artist", group = 1))
        if (canAlbum) add(MenuEntry("album", "查看专辑", "", false, RowKind.Open, icon = "album", group = 1))
        if (onOtherSources != null) add(MenuEntry("sources", "其他音源", "", false, RowKind.Open, icon = "layers", group = 1))
        if (onMv != null) add(MenuEntry("mv", "观看 MV", "", false, RowKind.Open, icon = "mv", group = 1))
        add(MenuEntry("lyric", "歌词", fontLevel, false, RowKind.Open, icon = "lyric", group = 2))
        /* 播放模式是行内步进（左右键直接切模式），和音频质量一样，不是二级菜单。 */
        add(MenuEntry("mode", "播放模式", playMode.label, false, RowKind.Step, icon = when (playMode) {
            PlaybackMode.SEQUENTIAL -> "list"
            PlaybackMode.REPEAT_ALL -> "repeat"
            PlaybackMode.REPEAT_ONE -> "repeatOne"
            PlaybackMode.SHUFFLE -> "shuffle"
        }, group = 2))
        add(MenuEntry(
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
            note = if (hasPendingRadio) {
                if (inTouchMode) "点击应用确认" else "按确定确认"
            } else "",
            group = 2,
        ))
    }
    /* Coming back from 歌手/专辑 should land on the row that opened it, not row one. */
    LaunchedEffect(startRowId) {
        if (startRowId != null && level1.any { it.id == startRowId }) {
            focusedRowId = startRowId
        }
    }
    val level2 = buildList {
        val fontIdx = lyricFontLevels.indexOf(fontLevel).coerceAtLeast(0)
        add(
            MenuEntry(
                "font",
                "字号",
                fontLevel,
                false,
                RowKind.Step,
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
        val stateNote = when (lyricStatus) {
            LyricStatus.Loading -> "加载中…"
            LyricStatus.Ready -> "已加载"
            LyricStatus.Error -> "加载失败"
            is LyricStatus.Empty -> "暂无歌词"
        }
        if (lyricSearch != null)
            add(MenuEntry("searchLyric", "搜索歌词", "", false, RowKind.Open, icon = "lyric"))
        if (lrclibEnabled || kugouEnabled || neteaseEnabled || lyricPluginSearch || lyricSource.isNotBlank())
            add(MenuEntry("source", "歌词来源", currentSource, false, RowKind.Open,
            note = stateNote, icon = "list"))
        if (lyricStatus == LyricStatus.Error || lyricStatus is LyricStatus.Empty)
            add(MenuEntry("retryLyric", "重新获取歌词", "", false, RowKind.Select, icon = "history"))
        /* 没有歌词就没有可校准的东西，这一行不出现。 */
        if (canCalibrate) add(
            MenuEntry(
                "calibrate",
                "时间校准",
                calibrationText(offsetMs),
                false,
                RowKind.Step,
                icon = "history",
                canDown = offsetMs > -5_000L,
                canUp = offsetMs < 5_000L,
            ),
        )
    }
    /* 打开来源列表时才请求，每行说清自己处在哪一步：查询中、可用、无结果、连接失败。
       「使用中」是选择，不是可进入的入口，所以这些行一律不画 ›。 */
    val enabledSources = buildList {
        if (lrclibEnabled) add(LyricSources.LRCLIB to "LRCLIB")
        if (kugouEnabled) add(LyricSources.KUGOU to "酷狗音乐")
        if (neteaseEnabled) add(LyricSources.NETEASE to "网易云音乐")
    }
    val settled = probes.isNotEmpty() && probes.values.none { it.state == LyricProbeState.LOADING }
    /* 固定顺序，结果回来也不重排，否则行位置和焦点都会跳；最佳来源只用文案标出。 */
    val bestId = if (settled) {
        enabledSources.map { it.first }
            .filter { probes[it]?.state == LyricProbeState.READY }
            .maxByOrNull { probes[it]?.payload?.score ?: Int.MIN_VALUE }
    } else null
    val activeId = lyricSource.ifBlank { lyricActiveSource }
    val level3 = buildList {
        if (lyricSource.isNotBlank()) add(MenuEntry("restore", "恢复自动选择", "",
            false, RowKind.Select, icon = "lyric", note = "插件优先"))
        fun addSource(id: String, name: String) {
            val state = probes[id]?.state ?: LyricProbeState.LOADING
            add(MenuEntry(id, name, when {
                activeId == id -> "使用中"
                state == LyricProbeState.LOADING -> "查询中…"
                state == LyricProbeState.READY && id == bestId -> "最佳匹配"
                state == LyricProbeState.READY -> "可用"
                state == LyricProbeState.EMPTY -> "无结果"
                state == LyricProbeState.FAILED -> "连接失败"
                else -> "不支持歌词"
            }, state == LyricProbeState.EMPTY || state == LyricProbeState.UNSUPPORTED,
                RowKind.Select, icon = "layers",
                note = if (state == LyricProbeState.FAILED) {
                    if (inTouchMode) "轻点重试" else "按确定重试"
                } else ""))
        }
        addSource(LyricSources.PLUGIN, "音源插件")
        enabledSources.forEach { (id, name) -> addSource(id, name) }
    }
    val rows = when (level) { 1 -> level1; 2 -> level2; else -> level3 }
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
    LaunchedEffect(level, index, rowIds) {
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
        /* 正在取流时不接受按键；左右键仅更新待切换草稿，按确定键才真正切换音源档位。 */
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
        /* 置灰的行用确定键也不该有动作 —— 箭头可以不动，回车更不该假装能动。 */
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
            "songActions" -> dismiss(onSongActions)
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
            /* 选源是最后一步：切换后收起菜单，回歌词页看效果。 */
            "restore" -> { onLyricSource(null); dismiss() }
            /* 连接失败说明「这次没问到」，不是「这首歌没有」：
               确定键先重试一轮，不切源也不收起菜单。 */
            "plugin", "lrclib", "kugou", "netease" ->
                if (probes[entry.id]?.state == LyricProbeState.FAILED) onProbe()
                else { onLyricSource(entry.id); dismiss() }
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
            /* 画了 › 的行，右键就该和确定键做同一件事：那个箭头的含义
               就是「往右能进去」。只有确定能进的行，不该有箭头。 */
            "songActions", "artist", "album", "lyric", "source", "searchLyric", "sources", "mv", "error" -> if (dir > 0) activate(at)
            /* 别的行不认左右：一级页按左不该把整个面板收掉——那和
               「退出」是两件事，却被同一个键做了。 */
            else -> Unit
        }
    }

    // Gesture handlers survive recomposition; each tap must use the current menu values.
    val currentActivate by rememberUpdatedState<(Int) -> Unit> { activate(it) }
    val currentAdjust by rememberUpdatedState<(Int, Int) -> Unit> { at, dir -> adjustRow(at, dir) }
    val currentBack by rememberUpdatedState<() -> Unit> { back() }
    val currentDismiss by rememberUpdatedState<(() -> Unit) -> Unit> { dismiss(it) }

    PrismDialog(onDismissRequest = { currentBack() }, applyEdgeInsets = false) {
        ApplyPrismDialogWindow(dimAmount = .22f)
        val dialogWindowFocused = LocalWindowInfo.current.isWindowFocused
        LaunchedEffect(dialogWindowFocused, inTouchMode) {
            if (dialogWindowFocused) {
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
        val menuShape = RoundedCornerShape(18.dp)
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val viewport = LocalPrismViewport.current
            val compactMenu = maxWidth < 380.dp || viewport.isCompactWidth
            val ultraCompactMenu = maxWidth < 310.dp || viewport.isUltraNarrowWidth
            val outerPadX = if (ultraCompactMenu) 8.dp else 16.dp
            val outerPadTop = if (maxHeight < 360.dp) 8.dp else 20.dp
            val outerPadBottom = if (maxHeight < 360.dp) 8.dp else 24.dp
            val showKeyboardChrome = LocalWindowInfo.current.isWindowFocused && (!inTouchMode || dpadActive)
            Box(
                Modifier.fillMaxSize()
                    .graphicsLayer { alpha = enter.value }
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .26f))))
                    .pointerInput(Unit) { detectTapGestures { currentDismiss {} } },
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
                            if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) {
                                if (event.key == Key.Menu) dismiss {} else back()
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
                            /* 歌词那条曾经在这里硬编码 index == 3 抢在 adjust 前面，
                               现在所有 Open 行都由 adjust 统一按 OK 处理。 */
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
                            event.key in PrismConfirmKeys -> {
                                dpadActive = true
                                when (headerFocus) {
                                    MenuHeaderFocus.Close -> dismiss {}
                                    MenuHeaderFocus.Back -> back()
                                    MenuHeaderFocus.None -> activate(currentIndex())
                                }
                                true
                            }
                            else -> false
                        }
                    }
                    .focusable().padding(4.dp),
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
                    informationHeight = informationHeight,
                    headerFocus = if (showKeyboardChrome) headerFocus else MenuHeaderFocus.None,
                    onBack = { currentBack() },
                    onDismiss = { currentDismiss {} },
                )
                Box(Modifier.weight(1f, fill = false)) {
                    Column(
                        Modifier.fillMaxWidth()
                            .viewportScrollFade(scrollState, topFade = 16.dp, bottomFade = 16.dp)
                            .verticalScroll(scrollState)
                            .padding(horizontal = if (compactMenu) 6.dp else 10.dp, vertical = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        rows.forEachIndexed { i, entry ->
                            if (i > 0 && entry.group != rows[i - 1].group) {
                                Box(
                                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp)
                                        .height(1.dp).background(c.foreground.copy(alpha = .08f)),
                                )
                            }
                            PlayerMenuRow(
                                index = i,
                                totalCount = rows.size,
                                entry = entry,
                                focused = headerFocus == MenuHeaderFocus.None && entry.id == rows.getOrNull(index)?.id && showKeyboardChrome,
                                inTouchMode = inTouchMode,
                                touchFirst = menuProfile.touchFirst,
                                compactMenu = compactMenu,
                                ultraCompactMenu = ultraCompactMenu,
                                enterProgress = { enter.value },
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
                if (showKeyboardChrome) {
                    Text(
                        "↑ ↓ 选择 · ← → 调整 · 确定执行 · 返回${if (level == 1) "关闭" else "上一级"}",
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
    if (searchingLyrics && lyricSearch != null) {
        LyricSearchDialog(lyricSearch, onDismiss = { searchingLyrics = false }) {
            searchingLyrics = false
            dismiss()
        }
    }
}

@Composable
private fun PlayerMenuHeader(
    level: Int, song: Song?, artistName: String?, albumName: String?, sourceLabel: String,
    stream: String, platform: MusicPlatform?, qualityNotice: String, informationHeight: Dp,
    headerFocus: MenuHeaderFocus, onBack: () -> Unit, onDismiss: () -> Unit,
) {
    val c = LocalPrismColors.current
    Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 4.dp)) {
        if (level == 1) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (song != null) {
                    CoverArt(
                        song,
                        Modifier.size(44.dp).border(1.dp, c.foreground.copy(alpha = .10f), RoundedCornerShape(10.dp)),
                        radius = 10.dp, sampleSize = 128,
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        song?.title?.ifBlank { artistName ?: "未知歌曲" } ?: (artistName ?: "未知歌手"),
                        color = c.foreground, fontSize = 16.5.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    // Feedback replaces a fixed metadata slot instead of moving any focus row.
                    Box(Modifier.fillMaxWidth().height(informationHeight), contentAlignment = Alignment.CenterStart) {
                        if (qualityNotice.isNotBlank()) {
                            Text(
                                qualityNotice, color = c.accent.copy(alpha = .9f), fontSize = 12.sp, lineHeight = 16.sp,
                                fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            )
                        } else Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (platform != null) {
                                    PlatformIcon(platform, Modifier.size(13.dp))
                                    Spacer(Modifier.width(5.dp))
                                }
                                val metaLine = listOfNotNull(
                                    artistName?.takeIf { it.isNotBlank() },
                                    albumName?.takeIf { it.isNotBlank() }?.let { "《$it》" },
                                    sourceLabel.takeIf { it.isNotBlank() },
                                ).joinToString(" · ").ifBlank { "未知信息" }
                                Text(metaLine, color = c.muted, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text(
                                stream.ifBlank { "正在读取音频格式…" },
                                color = c.accent.copy(alpha = .78f), fontSize = 11.5.sp, lineHeight = 15.sp,
                                style = TextStyle(fontFeatureSettings = "tnum"), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                PlaybackMenuHeaderIcon("close", "关闭菜单", c.muted, focused = headerFocus == MenuHeaderFocus.Close, onClick = onDismiss)
            }
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.foreground.copy(alpha = .08f)))
        } else {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PlaybackMenuHeaderIcon("back", "返回上一级", c.foreground, focused = headerFocus == MenuHeaderFocus.Back, onClick = onBack)
                Text(if (level == 3) "歌词 · 来源" else "歌词", color = c.foreground, fontSize = 16.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                PlaybackMenuHeaderIcon("close", "关闭菜单", c.muted, focused = headerFocus == MenuHeaderFocus.Close, onClick = onDismiss)
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.foreground.copy(alpha = .09f)))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PlayerMenuRow(
    index: Int, totalCount: Int, entry: MenuEntry, focused: Boolean,
    inTouchMode: Boolean, touchFirst: Boolean,
    compactMenu: Boolean = false, ultraCompactMenu: Boolean = false,
    enterProgress: () -> Float, requester: BringIntoViewRequester,
    onActivate: () -> Unit, onSemanticClick: () -> Unit, onStep: (Int) -> Unit,
) {
    val c = LocalPrismColors.current
    val mark = when {
        entry.dim -> .2f
        focused -> .85f
        inTouchMode -> .65f
        else -> .28f
    }
    val rowInteraction = remember { MutableInteractionSource() }
    val currentOnActivate by rememberUpdatedState(onActivate)
    val isOpenOrSelect = entry.kind == RowKind.Open || entry.kind == RowKind.Select
    val showTrailingNote = isOpenOrSelect && entry.note.isNotEmpty() && (!compactMenu || entry.value.isEmpty())
    val showSubtitleNote = entry.note.isNotEmpty() && (
        entry.kind == RowKind.Step || entry.kind == RowKind.Toggle || (isOpenOrSelect && !showTrailingNote)
    )
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = if (touchFirst) 48.dp else 42.dp)
            .padding(horizontal = if (ultraCompactMenu) 2.dp else 4.dp)
            .semantics(mergeDescendants = true) {
                role = if (entry.kind == RowKind.Toggle) Role.Switch else Role.Button
                stateDescription = if (entry.kind == RowKind.Toggle) {
                    if (entry.on) "已开启" else "已关闭"
                } else listOf(entry.value, entry.note).filter { it.isNotBlank() }.joinToString("，")
                if (entry.dim) disabled() else onClick(label = entry.label) { onSemanticClick(); true }
            }
            .graphicsLayer {
                val gap = .5f * index / (totalCount - 1).coerceAtLeast(1)
                val a = ((enterProgress() - gap) / (1f - gap)).coerceIn(0f, 1f)
                alpha = a
                translationY = 12.dp.toPx() * (1f - a)
            }
            .bringIntoViewRequester(requester)
            .prismRowVisual(focused = focused, cornerRadius = 10.dp)
            .then(
                if (!entry.dim) {
                    Modifier.pointerHoverIcon(PointerIcon.Hand)
                        .pointerTapWithPress(key = index to entry.id, interactionSource = rowInteraction) { currentOnActivate() }
                } else {
                    Modifier.pointerInput(index, entry.id) { detectTapGestures { } }
                },
            )
            .padding(horizontal = if (compactMenu) 8.dp else 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (entry.icon.isNotEmpty()) {
            val iconBoxSize = if (ultraCompactMenu) 24.dp else 28.dp
            Box(
                Modifier.size(iconBoxSize).clip(RoundedCornerShape(8.dp))
                    .background(if (entry.dim) c.foreground.copy(alpha = .04f) else c.accent.copy(alpha = if (focused) .18f else .10f)),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(
                    entry.icon, Modifier.size(if (ultraCompactMenu) 14.dp else 17.dp),
                    if (entry.dim) c.muted.copy(alpha = .35f) else c.accent.copy(alpha = if (focused) 1f else .84f),
                )
            }
            Spacer(Modifier.width(if (compactMenu) 8.dp else 12.dp))
        }
        Column(Modifier.weight(1f).padding(end = if (compactMenu) 4.dp else 8.dp)) {
            Text(
                entry.label, color = if (entry.dim) c.muted.copy(alpha = .4f) else c.foreground,
                fontSize = if (ultraCompactMenu) 14.sp else 15.5.sp, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (entry.id == "heading") {
                Text(
                    LYRIC_HEADING_HINT, color = c.muted, fontSize = 11.5.sp, lineHeight = 15.sp,
                    maxLines = if (compactMenu) 1 else 2, overflow = TextOverflow.Ellipsis,
                )
            } else if (showSubtitleNote) {
                Text(
                    entry.note,
                    color = if (entry.pendingConfirm) c.accent.copy(alpha = .85f) else c.muted.copy(alpha = .65f),
                    fontSize = 11.5.sp, lineHeight = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val settle = when {
            entry.dim -> c.muted.copy(alpha = .4f)
            entry.pendingConfirm || focused || (entry.kind == RowKind.Toggle && entry.on) || entry.value == "使用中" -> c.accent
            else -> c.muted
        }
        val displayValue = if (compactMenu && entry.value.contains("待切换：")) {
            if (entry.kind == RowKind.Toggle) "" else entry.value.removePrefix("待切换：")
        } else {
            entry.value
        }
        if (entry.kind == RowKind.Toggle) {
            if (displayValue.isNotEmpty()) {
                Text(
                    displayValue, color = settle, fontSize = if (compactMenu) 12.5.sp else 13.5.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = if (ultraCompactMenu) 52.dp else if (compactMenu) 76.dp else 128.dp),
                )
                Spacer(Modifier.width(if (compactMenu) 6.dp else 10.dp))
            }
            PrismCapsule(entry.on)
        } else if (entry.kind == RowKind.Step) {
            val stepArrowHit = if (ultraCompactMenu) 26.dp else if (compactMenu) 32.dp else null
            val stepValueMax = if (ultraCompactMenu) 52.dp else if (compactMenu) 84.dp else 132.dp
            Row(verticalAlignment = Alignment.CenterVertically) {
                PlaybackMenuStepArrow(
                    symbol = "‹", description = "${entry.label} 减小",
                    color = if (entry.canDown && !entry.dim) c.accent.copy(alpha = mark) else c.muted.copy(alpha = .22f),
                    enabled = entry.canDown && !entry.dim, key = index to entry.id, minHitSize = stepArrowHit,
                ) { onStep(-1) }
                Spacer(Modifier.width(if (ultraCompactMenu) 1.dp else 2.dp))
                if (displayValue.isNotEmpty()) {
                    Text(
                        displayValue, color = settle, fontSize = if (compactMenu) 12.5.sp else 13.5.sp,
                        fontWeight = if (entry.pendingConfirm) FontWeight.Medium else FontWeight.Normal,
                        style = TextStyle(fontFeatureSettings = "tnum"), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = stepValueMax),
                    )
                }
                Spacer(Modifier.width(if (ultraCompactMenu) 1.dp else 2.dp))
                PlaybackMenuStepArrow(
                    symbol = "›", description = "${entry.label} 增大",
                    color = if (entry.canUp && !entry.dim) c.accent.copy(alpha = mark) else c.muted.copy(alpha = .22f),
                    enabled = entry.canUp && !entry.dim, key = index to entry.id, minHitSize = stepArrowHit,
                ) { onStep(1) }
            }
        } else {
            val upArrow = entry.kind == RowKind.Open && !entry.dim
            val openValueMax = if (ultraCompactMenu) 68.dp else if (compactMenu) 88.dp else 148.dp
            if (displayValue.isNotEmpty()) {
                Text(
                    displayValue, color = settle, fontSize = if (compactMenu) 13.sp else 14.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = openValueMax),
                )
            }
            if (showTrailingNote) {
                Spacer(Modifier.width(if (compactMenu) 6.dp else 8.dp))
                Text(
                    entry.note, color = c.muted.copy(alpha = .55f), fontSize = 11.5.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = if (compactMenu) 60.dp else 96.dp),
                )
            }
            if (upArrow) {
                Spacer(Modifier.width(if (compactMenu) 6.dp else 10.dp))
                Text("›", color = c.accent.copy(alpha = mark), fontSize = 18.sp)
            }
        }
    }
}
