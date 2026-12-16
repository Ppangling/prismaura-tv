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
import androidx.compose.ui.draw.clip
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import tv.prism.MainActivity
import tv.prism.sources.MusicPlatform
import tv.prism.sources.Plugin
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.shouldSuppressAutoFocus
import tv.prism.ui.settings.importHints
import tv.prism.ui.widgets.ApplyPrismDialogWindow
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.Input
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PlatformIcon
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismDialog
import tv.prism.ui.widgets.Room05DrawerHeader
import tv.prism.ui.widgets.Room05DrawerScrim
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.prismBottomSheetInset
import tv.prism.ui.widgets.prismSafeDrawingPadding
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberPrismDialogReveal
import tv.prism.ui.widgets.resolveRoom05DrawerLayout
import tv.prism.ui.widgets.room05DrawerMotion
import tv.prism.ui.widgets.room05DrawerSurface
import tv.prism.ui.widgets.room05OptionVisual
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
    onOpenSources: () -> Unit = {},
) {
    val c = LocalPrismColors.current
    val urlFocus = remember { FocusRequester() }
    val phoneFocus = remember { FocusRequester() }
    val doorFocus = remember { FocusRequester() }
    val nameFocus = remember { FocusRequester() }
    val primaryFocus = remember { FocusRequester() }
    val firstRowFocus = remember { FocusRequester() }
    var picker by remember { mutableStateOf(false) }
    var urlEditing by remember { mutableStateOf(false) }
    var nameEditing by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    /* 链接先认平台，平台再给提示：认不出来就不猜，免得把别家的说明挂在你的链接上。
       同平台常有多个源，优先用写了导入说明的那一个——否则同一首链接的提示会时有时无。
       state 要用 collectAsState 订阅：直接取 .value 不会重组，弹窗开着时装好的插件
       不会出现在可选列表里。 */
    val pluginList = plugins.state.collectAsState().value.plugins
    val capable = pluginList.filter {
        it.enabled && (it.metadata.optBoolean("importSheet") || it.metadata.optBoolean("importItem"))
    }
    val hasSheetImport = capable.any { it.metadata.optBoolean("importSheet") }
    val hasItemImport = capable.any { it.metadata.optBoolean("importItem") }
    val capabilityNotice = when {
        capable.isEmpty() -> "还没有支持链接导入的音源，请先添加或管理音源"
        !hasSheetImport && hasItemImport -> "当前音源仅支持导入单曲链接"
        hasSheetImport && !hasItemImport -> "当前音源仅支持导入歌单链接"
        else -> ""
    }
    val detectedPlatform = MusicPlatform.identify(shareUrlOf(draft.url))
    val samePlatform = capable.filter { it.platform == detectedPlatform }
    val detected = if (detectedPlatform == MusicPlatform.OTHER) null
    else samePlatform.firstOrNull { importHints(it).isNotEmpty() } ?: samePlatform.firstOrNull()
    val chosen = draft.sourceId?.let { id -> capable.firstOrNull { it.id == id } }
    /* 默认跟随识别结果；用户点名之后才覆盖。点名不等于必须先选，只是「我就用这一个」。 */
    val effective = chosen ?: detected
    val hints = effective?.let { importHints(it) }.orEmpty()
    var dialogSuppressAutoFocus by remember { mutableStateOf(false) }
    /* 换页前先把焦点交给入口行：它不随换页离场，否则新页上再 request 全部失效。 */
    fun leavePicker() {
        if (!dialogSuppressAutoFocus) runCatching { doorFocus.requestFocus() }
        picker = false
    }
    val handleBack: () -> Unit = { if (picker) leavePicker() else onDismiss() }
    val currentBack by rememberUpdatedState(handleBack)

    PrismDialog(onDismissRequest = { currentBack() }, applyEdgeInsets = false) {
        ApplyPrismDialogWindow(dimAmount = 0f, blurRadius = 10, allowBlur = true)
        val reveal by rememberPrismDialogReveal()
        val dialogWindowInfo = LocalWindowInfo.current
        val dialogWindowFocused = dialogWindowInfo.isWindowFocused
        val dialogProfile = LocalDeviceProfile.current
        val viewport = LocalPrismViewport.current
        val layout = resolveRoom05DrawerLayout(viewport, liftedForIme = !picker && (urlEditing || nameEditing || viewport.imeOpen))
        val dialogView = LocalView.current
        val dialogInputMode = LocalInputModeManager.current
        val dialogScope = rememberCoroutineScope()
        dialogSuppressAutoFocus = shouldSuppressAutoFocus(dialogProfile, dialogInputMode, dialogView.isInTouchMode)
        var didInitialFocus by remember { mutableStateOf(false) }
        LaunchedEffect(dialogWindowFocused, picker) {
            if (!dialogWindowFocused || didInitialFocus || picker) return@LaunchedEffect
            dialogInputMode.requestKeyboardModeIfRemote(dialogProfile, dialogView.isInTouchMode)
            if (shouldSuppressAutoFocus(dialogProfile, dialogInputMode, dialogView.isInTouchMode)) {
                didInitialFocus = true
                return@LaunchedEffect
            }
            repeat(4) {
                withFrameNanos { }
                if (!dialogWindowInfo.isWindowFocused || picker) return@LaunchedEffect
                dialogInputMode.requestKeyboardModeIfRemote(dialogProfile, dialogView.isInTouchMode)
                if (shouldSuppressAutoFocus(dialogProfile, dialogInputMode, dialogView.isInTouchMode)) {
                    didInitialFocus = true
                    return@LaunchedEffect
                }
                if (!dialogView.hasFocus()) dialogView.requestFocus()
                if (runCatching { urlFocus.requestFocus() }.getOrDefault(false)) {
                    didInitialFocus = true
                    return@LaunchedEffect
                }
            }
        }
        LaunchedEffect(picker, dialogWindowFocused) {
            if (picker && dialogWindowFocused) {
                dialogInputMode.requestKeyboardModeIfRemote(dialogProfile, dialogView.isInTouchMode)
                if (shouldSuppressAutoFocus(dialogProfile, dialogInputMode, dialogView.isInTouchMode)) return@LaunchedEffect
                repeat(4) {
                    withFrameNanos { }
                    if (!dialogWindowInfo.isWindowFocused || !picker) return@LaunchedEffect
                    dialogInputMode.requestKeyboardModeIfRemote(dialogProfile, dialogView.isInTouchMode)
                    if (shouldSuppressAutoFocus(dialogProfile, dialogInputMode, dialogView.isInTouchMode)) return@LaunchedEffect
                    if (!dialogView.hasFocus()) dialogView.requestFocus()
                    if (runCatching { firstRowFocus.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
                }
            }
        }
        val availHeight = viewport.availableHeight
        val compactDialog = viewport.isShortHeight || availHeight < 268.dp
        val compactWidth = viewport.isCompactWidth
        val formScroll = rememberScrollState()
        val showPhoneFill = !dialogProfile.isHandset

        Box(Modifier.fillMaxSize()) {
            Room05DrawerScrim(
                reveal = reveal,
                isBottomSheet = layout.isBottomSheet,
                onDismiss = { currentBack() },
            )
            BoxWithConstraints(
                Modifier
                    .fillMaxSize()
                    .then(
                        if (layout.isBottomSheet) {
                            Modifier.prismSafeDrawingPadding(
                                sides = WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
                                includeIme = true,
                            )
                        } else {
                            Modifier.prismSafeDrawingPadding(includeIme = true)
                        },
                    ),
                contentAlignment = layout.alignment,
            ) {
                val cardMaxHeight = if (layout.isBottomSheet) {
                    (maxHeight * 0.88f).coerceAtLeast(minOf(180.dp, maxHeight))
                } else {
                    (maxHeight - layout.outerVerticalMargin * 2)
                        .coerceAtLeast(minOf(140.dp, (maxHeight - 16.dp).coerceAtLeast(0.dp)))
                }
                val cardModifier = if (layout.isBottomSheet) {
                    Modifier.fillMaxWidth().heightIn(max = cardMaxHeight)
                } else {
                    Modifier
                        .padding(horizontal = layout.outerHorizontalMargin, vertical = layout.outerVerticalMargin)
                        .widthIn(max = 420.dp)
                        .fillMaxWidth()
                        .heightIn(max = cardMaxHeight)
                }
                CompositionLocalProvider(
                    LocalBringIntoViewSpec provides rememberEdgeBringIntoViewSpec(if (compactDialog) 8.dp else 12.dp),
                    LocalFocusRevealInScroll provides true,
                ) {
                    Column(
                        cardModifier
                            .focusGroup()
                            .room05DrawerMotion(reveal, layout.isBottomSheet)
                            .room05DrawerSurface(layout.shape, c)
                            .then(
                                if (layout.isBottomSheet) {
                                    Modifier.prismBottomSheetInset()
                                } else {
                                    Modifier
                                },
                            )
                            .then(
                                if (!picker) {
                                    Modifier
                                        .viewportScrollFade(formScroll, topFade = 12.dp, bottomFade = 12.dp)
                                        .verticalScroll(formScroll)
                                } else {
                                    Modifier
                                },
                            )
                            .padding(
                                horizontal = if (compactWidth) 16.dp else layout.innerHorizontalPad,
                                vertical = if (compactDialog) 14.dp else layout.innerVerticalPad,
                            ),
                        verticalArrangement = Arrangement.spacedBy(if (compactDialog) 9.dp else 13.dp),
                    ) {
                        Room05DrawerHeader(
                            title = "导入歌单或单曲",
                            subtitle = if (picker) {
                                "选中的音源会记住，手机导入也沿用"
                            } else {
                                "导入后保存在「我的 · 歌单」"
                            },
                            onClose = { currentBack() },
                            compact = compactDialog || compactWidth,
                            closeContentDescription = "关闭",
                        )

                        if (!picker) {
                            Column(
                                Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Text(
                                    text = "歌单、单曲链接或编号",
                                    color = c.muted,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Input(
                                    value = draft.url,
                                    onChange = { draft.url = it },
                                    hint = "粘贴分享链接，或填写编号",
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .focusRequester(urlFocus)
                                        .keepFocusVisible()
                                        .focusProperties {
                                            down = nameFocus
                                        },
                                    keyboardType = KeyboardType.Uri,
                                    manualKeyboard = true,
                                    onSubmit = { runCatching { nameFocus.requestFocus() } },
                                    onEditingChange = { urlEditing = it },
                                )
                                if (hints.isNotEmpty() || capabilityNotice.isNotEmpty()) {
                                    Column(
                                        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 1.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        if (hints.isNotEmpty()) {
                                            hints.take(if (compactDialog) 1 else 2).forEach { line ->
                                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    Text("·", color = c.accent.copy(alpha = 0.78f), fontSize = 11.5.sp, lineHeight = 16.sp)
                                                    Text(
                                                        line,
                                                        Modifier.weight(1f),
                                                        color = c.muted,
                                                        fontSize = 11.5.sp,
                                                        lineHeight = 16.sp,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                            }
                                        } else {
                                            Text(
                                                capabilityNotice,
                                                color = if (capable.isEmpty()) c.accent else c.muted,
                                                fontSize = 11.5.sp,
                                                lineHeight = 16.sp,
                                            )
                                        }
                                    }
                                }
                            }

                            Column(
                                Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Text(
                                    text = "歌单名称（选填）",
                                    color = c.muted,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Input(
                                    value = draft.name,
                                    onChange = { draft.name = it },
                                    hint = "留空沿用原名",
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .focusRequester(nameFocus)
                                        .keepFocusVisible()
                                        .focusProperties {
                                            up = urlFocus
                                            down = doorFocus
                                        },
                                    manualKeyboard = true,
                                    onSubmit = { runCatching { primaryFocus.requestFocus() } },
                                    onEditingChange = { nameEditing = it },
                                )
                            }
                        }

                        ImportDoorRow(
                            picker = picker,
                            plugin = effective,
                            explicit = chosen != null,
                            count = capable.size,
                            focus = doorFocus,
                            compact = compactDialog,
                            modifier = Modifier
                                .padding(horizontal = 2.dp)
                                .focusProperties {
                                    if (!picker) {
                                        up = nameFocus
                                        down = if (showPhoneFill) phoneFocus else primaryFocus
                                    } else {
                                        down = firstRowFocus
                                    }
                                },
                            onOpen = {
                                when {
                                    picker -> leavePicker()
                                    capable.isNotEmpty() -> picker = true
                                    else -> onOpenSources()
                                }
                            },
                        )

                        if (!picker) {
                            if (showPhoneFill) {
                                ImportPhoneFillRow(
                                    compact = compactDialog,
                                    modifier = Modifier
                                        .padding(horizontal = 2.dp)
                                        .focusRequester(phoneFocus)
                                        .focusProperties {
                                            up = doorFocus
                                            down = primaryFocus
                                        },
                                    onClick = {
                                        phoneSessions.openForm(
                                            listOf("url" to "歌单、单曲链接或编号", "name" to "歌单名称（选填）"),
                                            mapOf("url" to draft.url, "name" to draft.name),
                                            title = "填写歌单导入",
                                            message = "填写后回到电视确认并开始导入。",
                                            onReturn = {
                                                dialogScope.launch {
                                                    val focused = withTimeoutOrNull(1500) {
                                                        snapshotFlow { dialogWindowInfo.isWindowFocused }.first { it }
                                                    } == true
                                                    if (!focused || picker) return@launch
                                                    dialogInputMode.requestKeyboardModeIfRemote(dialogProfile, dialogView.isInTouchMode)
                                                    if (shouldSuppressAutoFocus(dialogProfile, dialogInputMode, dialogView.isInTouchMode)) {
                                                        return@launch
                                                    }
                                                    if (!dialogView.hasFocus()) dialogView.requestFocus()
                                                    runCatching { phoneFocus.requestFocus() }
                                                    repeat(4) {
                                                        withFrameNanos { }
                                                        if (!dialogWindowInfo.isWindowFocused || picker) return@launch
                                                        dialogInputMode.requestKeyboardModeIfRemote(dialogProfile, dialogView.isInTouchMode)
                                                        if (shouldSuppressAutoFocus(dialogProfile, dialogInputMode, dialogView.isInTouchMode)) {
                                                            return@launch
                                                        }
                                                        if (!dialogView.hasFocus()) dialogView.requestFocus()
                                                        if (runCatching { phoneFocus.requestFocus() }.getOrDefault(false)) {
                                                            return@launch
                                                        }
                                                    }
                                                }
                                            },
                                        ) { values ->
                                            draft.url = values["url"].orEmpty()
                                            draft.name = values["name"].orEmpty().take(60)
                                        }
                                    },
                                )
                            }

                            val compactActions = compactDialog || compactWidth
                            val actionUpTarget = if (showPhoneFill) phoneFocus else doorFocus
                            FlowRow(
                                Modifier.fillMaxWidth().padding(top = 2.dp),
                                horizontalArrangement = Arrangement.spacedBy(if (compactWidth) 8.dp else 10.dp, Alignment.End),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                PrismAction(
                                    "取消",
                                    onDismiss,
                                    Modifier.keepFocusVisible().focusProperties {
                                        up = actionUpTarget
                                        left = FocusRequester.Cancel
                                        right = primaryFocus
                                    },
                                    compact = compactActions,
                                )
                                PrismAction(
                                    when {
                                        busy -> "导入中…"
                                        capable.isEmpty() -> "添加或管理音源"
                                        else -> "开始导入"
                                    },
                                    {
                                        if (capable.isEmpty()) {
                                            onOpenSources()
                                        } else {
                                            val url = draft.url
                                            onDismiss()
                                            runCatching { importPlaylist(draft.name, url, chosen) }
                                                .onSuccess { onStarted() }
                                                .onFailure { onError(it.message ?: "无法开始导入"); onReopen() }
                                        }
                                    },
                                    Modifier.focusRequester(primaryFocus).keepFocusVisible().focusProperties {
                                        up = actionUpTarget
                                        right = FocusRequester.Cancel
                                    },
                                    icon = when {
                                        busy -> null
                                        capable.isEmpty() -> "layers"
                                        else -> "import"
                                    },
                                    primary = true,
                                    enabled = !busy,
                                    compact = compactActions,
                                )
                            }
                            if (!compactDialog) {
                                Text(
                                    "私有歌单请先登录对应音源。",
                                    color = c.muted.copy(alpha = 0.78f),
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.sp,
                                )
                            }
                        } else {
                            var focusRow by remember { mutableIntStateOf(0) }
                            LazyColumn(
                                Modifier
                                    .weight(1f, fill = false)
                                    .fillMaxWidth()
                                    .heightIn(max = 280.dp)
                                    .viewportScrollFade(listState, topFade = 12.dp, bottomFade = 12.dp),
                                state = listState,
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                item(key = "import-source:auto") {
                                    ImportOptionRow(
                                        selected = chosen == null,
                                        title = "自动",
                                        meta = "依次尝试全部",
                                        compact = compactDialog,
                                        modifier = Modifier
                                            .focusRequester(firstRowFocus)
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
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = if (compactDialog) 20.dp else 34.dp)
                                    .padding(horizontal = 6.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                val rowHints = if (focusRow == 0) {
                                    listOf("从第一个可用音源开始，读到歌单就停")
                                } else {
                                    capable.getOrNull(focusRow - 1)?.let { importHints(it) }.orEmpty()
                                }
                                if (rowHints.isEmpty()) {
                                    Text("这个音源没有可用的导入说明", color = c.muted, fontSize = 11.5.sp, lineHeight = 16.sp)
                                } else {
                                    rowHints.take(if (compactDialog) 1 else 2).forEach { line ->
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text("·", color = c.accent.copy(alpha = 0.78f), fontSize = 11.5.sp, lineHeight = 16.sp)
                                            Text(
                                                line,
                                                Modifier.weight(1f),
                                                color = c.muted,
                                                fontSize = 11.5.sp,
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
    modifier: Modifier = Modifier,
    onOpen: () -> Unit,
) {
    val c = LocalPrismColors.current
    var focused by remember { mutableStateOf(false) }
    val rowShape = RoundedCornerShape(10.dp)
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = if (compact) 46.dp else 54.dp)
            .focusRequester(focus)
            .keepFocusVisible()
            .onFocusChanged { focused = it.isFocused }
            .room05OptionVisual(focused = focused, cornerRadius = 10.dp)
            .clip(rowShape)
            .semantics { contentDescription = if (picker) "返回导入" else "选择导入音源" }
            .tvClickable(onOpen, role = Role.Button)
            .padding(horizontal = 13.dp, vertical = if (compact) 8.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (picker) {
            Glyph("back", Modifier.size(16.dp), c.accent)
            Text(
                "返回导入",
                Modifier.weight(1f),
                color = c.foreground,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
            Text("$count 个音源", color = c.muted, fontSize = 12.sp, maxLines = 1)
        } else {
            if (plugin != null) {
                PlatformIcon(plugin.platform, Modifier.size(24.dp))
            } else {
                Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                    Glyph("layers", Modifier.size(19.dp), c.accent.copy(alpha = 0.9f))
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    when {
                        plugin == null -> "导入音源"
                        explicit -> "指定音源"
                        else -> "已识别音源"
                    },
                    color = c.foreground,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Medium,
                    lineHeight = 19.sp,
                    maxLines = 1,
                )
                Text(
                    when {
                        plugin != null -> plugin.displayName
                        count == 0 -> "暂无支持链接导入的音源"
                        else -> "自动 · 依次尝试 $count 个音源"
                    },
                    color = c.muted,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Glyph("chevR", Modifier.size(13.dp), c.muted.copy(alpha = 0.8f))
        }
    }
}

@Composable
private fun ImportPhoneFillRow(
    compact: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val c = LocalPrismColors.current
    var focused by remember { mutableStateOf(false) }
    val rowShape = RoundedCornerShape(10.dp)
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = if (compact) 44.dp else 48.dp)
            .keepFocusVisible()
            .onFocusChanged { focused = it.isFocused }
            .room05OptionVisual(focused = focused, cornerRadius = 10.dp)
            .clip(rowShape)
            .semantics { contentDescription = "手机代填歌单链接" }
            .tvClickable(onClick, role = Role.Button)
            .padding(horizontal = 13.dp, vertical = if (compact) 8.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            Glyph("qr", Modifier.size(19.dp), c.accent.copy(alpha = 0.9f))
        }
        Text(
            text = "手机扫码代填",
            color = c.foreground,
            fontSize = 14.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        Glyph("chevR", Modifier.size(13.dp), c.muted.copy(alpha = 0.8f))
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
    var focused by remember { mutableStateOf(false) }
    val rowShape = RoundedCornerShape(10.dp)
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = if (compact) 44.dp else 50.dp)
            .keepFocusVisible()
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocus()
            }
            .room05OptionVisual(
                focused = focused,
                selected = selected,
                cornerRadius = 10.dp,
            )
            .clip(rowShape)
            .semantics { this.selected = selected }
            .tvClickable(onClick, role = Role.Button)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        if (platform != null) {
            PlatformIcon(platform, Modifier.size(22.dp))
        } else {
            Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
                Glyph("layers", Modifier.size(18.dp), c.accent.copy(alpha = 0.9f))
            }
        }
        Text(
            title,
            Modifier.weight(1f),
            color = if (selected) c.accent else c.foreground,
            fontSize = 14.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (meta.isNotBlank()) Text(meta, color = c.muted, fontSize = 12.sp, maxLines = 1)
        if (selected) {
            Glyph("check", Modifier.size(14.dp), c.accent)
        }
    }
}
