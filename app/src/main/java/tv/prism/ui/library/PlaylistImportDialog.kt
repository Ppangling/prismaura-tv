package tv.prism.ui.library

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import tv.prism.MainActivity
import tv.prism.sources.MusicPlatform
import tv.prism.sources.Plugin
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.settings.importHints
import tv.prism.ui.widgets.ApplyPrismDialogWindow
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.Input
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PhoneFillButton
import tv.prism.ui.widgets.PlatformIcon
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismDialog
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.prismDialogMotion
import tv.prism.ui.widgets.prismOpticalSurface
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberPrismDialogReveal
import tv.prism.ui.widgets.rowFocus
import tv.prism.ui.widgets.tvClickable
import tv.prism.ui.widgets.viewportScrollFade

internal class PlaylistImportDraft {
    var url by mutableStateOf("")
    var name by mutableStateOf("")
    var sourceId by mutableStateOf<String?>(null)
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun MainActivity.PlaylistImportDialog(
    draft: PlaylistImportDraft,
    onDismiss: () -> Unit,
    onReopen: () -> Unit,
    onStarted: () -> Unit,
    onError: (String) -> Unit,
) {
    val c = LocalPrismColors.current
    val urlFocus = remember { FocusRequester() }
    val phoneFocus = remember { FocusRequester() }
    val doorFocus = remember { FocusRequester() }
    val nameFocus = remember { FocusRequester() }
    val primaryFocus = remember { FocusRequester() }
    val firstRowFocus = remember { FocusRequester() }
    var picker by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    /* 链接先认平台，平台再给提示：认不出来就不猜，免得把别家的说明挂在你的链接上。
       同平台常有多个源，优先用写了导入说明的那一个——否则同一首链接的提示会时有时无。
       state 要用 collectAsState 订阅：直接取 .value 不会重组，弹窗开着时装好的插件
       不会出现在可选列表里。 */
    val pluginList = plugins.state.collectAsState().value.plugins
    val pageScope = rememberCoroutineScope()
    val capable = pluginList.filter {
        it.enabled && (it.metadata.optBoolean("importSheet") || it.metadata.optBoolean("importItem"))
    }
    val detectedPlatform = MusicPlatform.identify(shareUrlOf(draft.url))
    val samePlatform = capable.filter { it.platform == detectedPlatform }
    val detected = if (detectedPlatform == MusicPlatform.OTHER) null
    else samePlatform.firstOrNull { importHints(it).isNotEmpty() } ?: samePlatform.firstOrNull()
    val chosen = draft.sourceId?.let { id -> capable.firstOrNull { it.id == id } }
    /* 默认跟随识别结果；用户点名之后才覆盖。点名不等于必须先选，只是「我就用这一个」。 */
    val effective = chosen ?: detected
    val hints = effective?.let { importHints(it) }.orEmpty()
    var dialogInTouchMode by remember { mutableStateOf(false) }
    /* 换页前先把焦点交给入口行：它不随换页离场，否则新页上再 request 全部失效。 */
    fun leavePicker() {
        if (!dialogInTouchMode) runCatching { doorFocus.requestFocus() }
        picker = false
    }

    PrismDialog(onDismissRequest = { if (picker) leavePicker() else onDismiss() }) {
        ApplyPrismDialogWindow()
        val reveal by rememberPrismDialogReveal()
        val shape = RoundedCornerShape(20.dp)
        val dialogWindowFocused = LocalWindowInfo.current.isWindowFocused
        val dialogProfile = LocalDeviceProfile.current
        val viewport = LocalPrismViewport.current
        val dialogView = LocalView.current
        val dialogInputMode = LocalInputModeManager.current
        val inTouchMode = rememberInTouchMode()
        dialogInTouchMode = inTouchMode
        val latestInTouchMode by rememberUpdatedState(inTouchMode)
        LaunchedEffect(dialogWindowFocused) {
            if (!dialogWindowFocused) return@LaunchedEffect
            dialogInputMode.requestKeyboardModeIfRemote(dialogProfile, dialogView.isInTouchMode)
            if (latestInTouchMode) return@LaunchedEffect
            repeat(4) {
                withFrameNanos { }
                if (latestInTouchMode) return@LaunchedEffect
                if (runCatching { urlFocus.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
            }
        }
        LaunchedEffect(picker, dialogWindowFocused) {
            if (picker && dialogWindowFocused) {
                dialogInputMode.requestKeyboardModeIfRemote(dialogProfile, dialogView.isInTouchMode)
                if (latestInTouchMode) return@LaunchedEffect
                repeat(4) {
                    withFrameNanos { }
                    if (latestInTouchMode) return@LaunchedEffect
                    if (runCatching { firstRowFocus.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
                }
            }
        }
        val availHeight = viewport.availableHeight
        val compactDialog = viewport.isShortHeight || availHeight < 268.dp
        val compactWidth = viewport.isCompactWidth
        val formScroll = rememberScrollState()
        CompositionLocalProvider(
            LocalBringIntoViewSpec provides rememberEdgeBringIntoViewSpec(if (compactDialog) 8.dp else 12.dp),
            LocalFocusRevealInScroll provides true,
        ) {
            Column(
                Modifier.padding(horizontal = 16.dp)
                    .widthIn(max = 620.dp)
                    .fillMaxWidth()
                    .heightIn(max = (availHeight - if (compactDialog) 12.dp else 24.dp).coerceAtLeast(140.dp))
                    .focusGroup()
                    .prismDialogMotion(reveal)
                    .prismOpticalSurface(shape, c, isDialog = true)
                    .then(
                        if (!picker) {
                            Modifier.viewportScrollFade(formScroll).verticalScroll(formScroll)
                        } else {
                            Modifier
                        },
                    )
                    .padding(
                        horizontal = if (compactWidth) 16.dp else if (compactDialog) 22.dp else 28.dp,
                        vertical = if (compactDialog) 12.dp else 22.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(if (compactDialog) 8.dp else 12.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(if (compactDialog) 2.dp else 3.dp)) {
                    Text(
                        "导入歌单或单曲",
                        color = c.foreground,
                        fontSize = if (compactDialog || compactWidth) 18.sp else 20.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        if (picker) {
                            if (inTouchMode) "选中的音源会记住，手机导入也沿用"
                            else "按确定选中的音源会记住，手机导入也沿用"
                        } else {
                            "粘贴分享链接，自动识别音源"
                        },
                        color = c.muted,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        maxLines = if (compactDialog) 1 else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ImportDoorRow(
                    picker = picker,
                    plugin = effective,
                    explicit = chosen != null,
                    count = capable.size,
                    focus = doorFocus,
                    compact = compactDialog,
                    onOpen = { if (picker) leavePicker() else if (capable.isNotEmpty()) picker = true },
                )
                if (!picker) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Input(
                            draft.url,
                            { draft.url = it },
                            "歌单、单曲链接或编号",
                            Modifier.weight(1f).focusRequester(urlFocus).keepFocusVisible().focusProperties {
                                up = doorFocus
                                down = nameFocus
                                if (!dialogProfile.isHandset) right = phoneFocus
                            },
                            keyboardType = KeyboardType.Uri,
                            manualKeyboard = true,
                            onSubmit = { nameFocus.requestFocus() },
                        )
                        PhoneFillButton(
                            "手机代填歌单链接",
                            {
                                phoneSessions.openForm(
                                    listOf("url" to "歌单、单曲链接或编号", "name" to "歌单名称（选填）"),
                                    mapOf("url" to draft.url, "name" to draft.name),
                                    title = "填写歌单导入",
                                    message = "填写后回到电视确认并开始导入。",
                                    onReturn = {
                                        pageScope.launch {
                                            repeat(2) { withFrameNanos { } }
                                            runCatching { phoneFocus.requestFocus() }
                                        }
                                    },
                                ) { values ->
                                    draft.url = values["url"].orEmpty()
                                    draft.name = values["name"].orEmpty().take(60)
                                }
                            },
                            Modifier.focusRequester(phoneFocus).keepFocusVisible().focusProperties {
                                left = urlFocus
                                up = doorFocus
                                down = nameFocus
                            },
                        )
                    }
                    /* 说明至少留两行高（紧凑态收紧）：输入时识别结果会变，同时允许大字号下自适应撑开。 */
                    Column(
                        Modifier.fillMaxWidth()
                            .heightIn(min = if (compactDialog) 20.dp else 36.dp)
                            .padding(horizontal = if (compactWidth) 8.dp else 14.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        if (hints.isNotEmpty()) {
                            hints.take(if (compactDialog) 1 else 2).forEach { line ->
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("·", color = c.accent.copy(alpha = .7f), fontSize = 11.sp, lineHeight = 16.sp)
                                    Text(
                                        line,
                                        Modifier.weight(1f),
                                        color = c.muted,
                                        fontSize = 11.sp,
                                        lineHeight = 16.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        } else {
                            Text(
                                if (capable.isEmpty()) "还没有支持链接导入的音源，请先添加音源"
                                else "自动 · 将按顺序尝试 ${capable.size} 个音源",
                                color = c.muted,
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                            )
                        }
                    }
                    Input(
                        draft.name,
                        { draft.name = it },
                        "歌单名称（选填）",
                        Modifier.fillMaxWidth().focusRequester(nameFocus).keepFocusVisible().focusProperties {
                            up = urlFocus
                            down = primaryFocus
                        },
                        manualKeyboard = true,
                        onSubmit = { primaryFocus.requestFocus() },
                    )
                    val compactActions = compactDialog || compactWidth
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(if (compactWidth) 8.dp else 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PrismAction(
                            "取消",
                            onDismiss,
                            Modifier.keepFocusVisible().focusProperties {
                                up = nameFocus
                                left = FocusRequester.Cancel
                                right = primaryFocus
                            },
                            compact = compactActions,
                        )
                        PrismAction(
                            if (busy) "导入中…" else "开始导入",
                            {
                                val url = draft.url
                                onDismiss()
                                runCatching { importPlaylist(draft.name, url, chosen) }
                                    .onSuccess { onStarted() }
                                    .onFailure { onError(it.message ?: "无法开始导入"); onReopen() }
                            },
                            Modifier.focusRequester(primaryFocus).keepFocusVisible().focusProperties {
                                up = nameFocus
                                right = FocusRequester.Cancel
                            },
                            primary = true,
                            enabled = !busy,
                            compact = compactActions,
                        )
                    }
                    if (!compactDialog) {
                        Text(
                            "导入后保存在「我的 → 歌单」。私有歌单请先登录对应音源。",
                            color = c.muted,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                        )
                    }
                } else {
                    var focusRow by remember { mutableIntStateOf(0) }
                    LazyColumn(
                        Modifier.weight(1f, fill = false)
                            .fillMaxWidth()
                            .heightIn(max = 260.dp)
                            .viewportScrollFade(listState),
                        state = listState,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        item(key = "import-source:auto") {
                            ImportOptionRow(
                                selected = chosen == null,
                                title = "自动",
                                meta = "依次尝试全部",
                                compact = compactDialog,
                                modifier = Modifier.focusRequester(firstRowFocus)
                                    .focusProperties { up = doorFocus },
                                onClick = { draft.sourceId = null; leavePicker() },
                                onFocus = { focusRow = 0 },
                            )
                        }
                        itemsIndexed(capable, key = { _, plugin -> "import-source:${plugin.id}" }) { index, plugin ->
                            ImportOptionRow(
                                selected = chosen?.id == plugin.id,
                                title = plugin.displayName,
                                platform = plugin.platform,
                                compact = compactDialog,
                                meta = when {
                                    detected?.id == plugin.id -> "已识别"
                                    plugin.subscriptionManaged -> ""
                                    else -> "单独添加"
                                },
                                onClick = { draft.sourceId = plugin.id; leavePicker() },
                                onFocus = { focusRow = index + 1 },
                            )
                        }
                    }
                    /* 说明只在焦点那一行，至少留两行高：文字长短不再决定常规行高，大字号也不裁切。 */
                    Column(
                        Modifier.fillMaxWidth()
                            .heightIn(min = if (compactDialog) 20.dp else 36.dp)
                            .padding(horizontal = if (compactWidth) 8.dp else 12.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        val rowHints = if (focusRow == 0) {
                            listOf("从第一个可用音源开始，读到歌单就停")
                        } else {
                            capable.getOrNull(focusRow - 1)?.let { importHints(it) }.orEmpty()
                        }
                        if (rowHints.isEmpty()) {
                            Text("这个音源没有可用的导入说明", color = c.muted, fontSize = 11.sp, lineHeight = 16.sp)
                        } else {
                            rowHints.take(if (compactDialog) 1 else 2).forEach { line ->
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("·", color = c.accent.copy(alpha = .7f), fontSize = 11.sp, lineHeight = 16.sp)
                                    Text(
                                        line,
                                        Modifier.weight(1f),
                                        color = c.muted,
                                        fontSize = 11.sp,
                                        lineHeight = 16.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/* 入口行兼返回行：同一条槽位只换文案，节点不离开组合，换页时焦点才留得住。 */
@Composable
private fun ImportDoorRow(
    picker: Boolean,
    plugin: Plugin?,
    explicit: Boolean,
    count: Int,
    focus: FocusRequester,
    compact: Boolean = false,
    onOpen: () -> Unit,
) {
    val c = LocalPrismColors.current
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = if (compact) 46.dp else 54.dp)
            .focusRequester(focus)
            .keepFocusVisible()
            .rowFocus()
            .semantics { contentDescription = if (picker) "返回导入" else "选择导入音源" }
            .tvClickable(onOpen, role = Role.Button)
            .padding(horizontal = 12.dp, vertical = if (compact) 6.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (picker) {
            Glyph("back", Modifier.size(14.dp), c.muted)
            Text("返回导入", Modifier.weight(1f), color = c.foreground, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            Text("$count 个音源", color = c.muted, fontSize = 12.sp, maxLines = 1)
        } else {
            if (plugin != null) PlatformIcon(plugin.platform, Modifier.size(26.dp))
            else Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) { Glyph("layers", Modifier.size(19.dp), c.muted) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    when {
                        plugin == null -> "导入音源"
                        explicit -> "指定音源"
                        else -> "识别为"
                    },
                    color = c.muted,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                )
                Text(
                    plugin?.displayName ?: "自动 · 依次尝试 $count 个",
                    color = c.foreground,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    lineHeight = 20.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("更换", color = c.muted, fontSize = 12.sp, maxLines = 1)
                Glyph("chevR", Modifier.size(12.dp), c.muted)
            }
        }
    }
}

/* 音源列表的一行：图标 + 名称 + 标记 + 选中勾。行高固定，说明放到列表下方单独一栏。 */
@Composable
private fun ImportOptionRow(
    selected: Boolean,
    title: String,
    meta: String,
    onClick: () -> Unit,
    onFocus: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    platform: MusicPlatform? = null,
) {
    val c = LocalPrismColors.current
    Row(
        modifier.fillMaxWidth()
            .heightIn(min = if (compact) 44.dp else 52.dp)
            .keepFocusVisible()
            .rowFocus()
            .onFocusChanged { if (it.isFocused) onFocus() }
            .semantics { this.selected = selected }
            .tvClickable(onClick, role = Role.Button)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (platform != null) PlatformIcon(platform, Modifier.size(24.dp))
        else Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) { Glyph("layers", Modifier.size(18.dp), c.muted) }
        Text(
            title,
            Modifier.weight(1f),
            color = c.foreground,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (meta.isNotBlank()) Text(meta, color = c.muted, fontSize = 12.sp, maxLines = 1)
        Box(Modifier.size(14.dp), contentAlignment = Alignment.Center) {
            if (selected) Glyph("check", Modifier.size(13.dp), c.accent)
        }
    }
}
