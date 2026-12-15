package tv.prism.ui.library

import android.app.Activity
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.tv.material3.Text
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import tv.prism.MainActivity
import tv.prism.library.LibraryState
import tv.prism.library.Song
import tv.prism.ui.DeviceProfile
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.shouldSuppressAutoFocus
import tv.prism.ui.widgets.CoverArt
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.Input
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.MusicCollageArtwork
import tv.prism.ui.widgets.PhoneFillButton
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.Room05CloseButton
import tv.prism.ui.widgets.Room05DrawerHeader
import tv.prism.ui.widgets.Room05InlineNotice
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.prismSafeDrawingPadding
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberPrismDialogReveal
import tv.prism.ui.widgets.resolveCollectionArtworks
import tv.prism.ui.widgets.resolveRoom05DrawerLayout
import tv.prism.ui.widgets.room05DrawerMotion
import tv.prism.ui.widgets.room05DrawerSurface
import tv.prism.ui.widgets.room05OptionVisual
import tv.prism.ui.widgets.tvClickable
import tv.prism.ui.widgets.viewportScrollFade

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun MainActivity.PlaylistPickerPanel(
    songs: List<Song>,
    libraryState: LibraryState,
    onDismiss: () -> Unit,
    collectionTitle: String? = null,
) {
    val song = songs.first()
    val subtitle = if (collectionTitle == null) "${song.title} · ${song.artist}" else "$collectionTitle · ${songs.size} 首"
    val keys = remember(songs) { songs.mapTo(HashSet()) { it.key } }
    val c = LocalPrismColors.current
    val playlists = libraryState.playlists
    var pending by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    var creating by remember { mutableStateOf(playlists.isEmpty()) }
    var draft by remember {
        mutableStateOf(
            if (playlists.isEmpty()) {
                var index = playlists.size + 1
                while (playlists.any { it.name == "我的歌单 $index" }) index++
                "我的歌单 $index"
            } else ""
        )
    }
    var creatingNow by remember { mutableStateOf(false) }
    val rowFocus = remember(playlists.size) { List(playlists.size) { FocusRequester() } }
    val nameFocus = remember { FocusRequester() }
    val newFocus = remember { FocusRequester() }
    val doneFocus = remember { FocusRequester() }
    val uiScope = rememberCoroutineScope()

    fun suggestedName(): String {
        var index = playlists.size + 1
        while (playlists.any { it.name == "我的歌单 $index" }) index++
        return "我的歌单 $index"
    }

    fun startCreating() {
        if (draft.isBlank()) draft = suggestedName()
        creating = true
    }

    fun create(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) { notice = "名字不能为空"; return }
        if (creatingNow) return
        creatingNow = true
        lifecycleScope.launch {
            try {
                library.create(trimmed, songs)
                notice = "已新建「$trimmed」"
                creating = false
            } catch (e: Exception) {
                notice = e.message ?: "创建失败"
            } finally {
                creatingNow = false
            }
        }
    }

    val deviceProfile = LocalDeviceProfile.current
    val viewport = LocalPrismViewport.current
    val windowInfo = LocalWindowInfo.current
    val windowFocused = windowInfo.isWindowFocused
    val inputMode = LocalInputModeManager.current
    val view = LocalView.current
    var returnFocusToNewButton by remember { mutableStateOf(false) }
    var pendingUpToPlaylistList by remember { mutableStateOf(false) }
    var focusedStateKey by remember { mutableStateOf<Pair<Boolean, Int>?>(null) }
    val currentFocusStateKey = creating to playlists.size
    LaunchedEffect(currentFocusStateKey, windowFocused) {
        if (!windowFocused || focusedStateKey == currentFocusStateKey) return@LaunchedEffect
        inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
        if (shouldSuppressAutoFocus(deviceProfile, inputMode, view.isInTouchMode)) {
            focusedStateKey = currentFocusStateKey
            return@LaunchedEffect
        }
        /* 默认名已经写好，先把焦点放在「创建并添加」；从新建退回已有歌单列表时回到「新建歌单」按钮。 */
        val target = when {
            creating -> newFocus
            returnFocusToNewButton -> {
                returnFocusToNewButton = false
                newFocus
            }
            else -> rowFocus.firstOrNull() ?: newFocus
        }
        repeat(4) {
            withFrameNanos { }
            if (!windowInfo.isWindowFocused) return@LaunchedEffect
            inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
            if (shouldSuppressAutoFocus(deviceProfile, inputMode, view.isInTouchMode)) {
                focusedStateKey = currentFocusStateKey
                return@LaunchedEffect
            }
            if (!view.hasFocus()) view.requestFocus()
            if (runCatching { target.requestFocus() }.getOrDefault(false)) {
                focusedStateKey = currentFocusStateKey
                return@LaunchedEffect
            }
        }
    }

    /* 电视上按确定键才开始输入。键盘一出来会占掉半屏，这时先把歌单列表收起来，
       只留新建这一块，输入框和按钮才不会钻到键盘底下；收起键盘后再恢复列表。 */
    var editingName by remember { mutableStateOf(false) }
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val tvImeBottomDp = rememberTvDialogImeBottomDp(deviceProfile.isTv, creating && editingName)
    val lifted = creating && (editingName || imeVisible || tvImeBottomDp > 0.dp)

    BackHandler(enabled = creating && playlists.isNotEmpty()) {
        editingName = false
        pendingUpToPlaylistList = false
        returnFocusToNewButton = true
        creating = false
        notice = ""
    }

    LaunchedEffect(lifted, pendingUpToPlaylistList) {
        if (pendingUpToPlaylistList && !lifted) {
            pendingUpToPlaylistList = false
            withFrameNanos { }
            inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
            if (!shouldSuppressAutoFocus(deviceProfile, inputMode, view.isInTouchMode)) {
                runCatching { rowFocus.lastOrNull()?.requestFocus() }
            }
        }
    }

    val layout = resolveRoom05DrawerLayout(viewport, liftedForIme = lifted)
    val reveal by rememberPrismDialogReveal()
    val currentDismiss by rememberUpdatedState(onDismiss)
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { event ->
                if (event.key == Key.Menu) {
                    if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) {
                        currentDismiss()
                    }
                    true
                } else {
                    false
                }
            },
    ) {
        val availHeight = (maxHeight - tvImeBottomDp).coerceAtLeast(140.dp)
        val hasMeasuredIme = imeVisible || tvImeBottomDp > 0.dp
        val compactChrome = viewport.isShortHeight ||
            availHeight < 268.dp ||
            (lifted && !hasMeasuredIme && maxHeight < 500.dp)
        val compactWidth = viewport.isCompactWidth
        val topPad = when {
            layout.isBottomSheet -> 0.dp
            lifted && compactChrome -> 6.dp
            lifted -> 12.dp
            else -> 0.dp
        }
        val cardMaxHeight = if (layout.isBottomSheet) {
            (availHeight * 0.86f).coerceAtLeast(minOf(160.dp, availHeight))
        } else if (compactChrome) {
            val rawAvail = (availHeight - topPad - if (lifted) 6.dp else 12.dp).coerceAtLeast(140.dp)
            if (lifted && deviceProfile.isTv && !hasMeasuredIme) {
                minOf(rawAvail, (maxHeight * 0.43f).coerceAtLeast(150.dp))
            } else rawAvail
        } else {
            (availHeight - topPad - layout.outerVerticalMargin * 2).coerceAtLeast(minOf(220.dp, availHeight))
        }
        val cardModifier = if (layout.isBottomSheet) {
            Modifier.fillMaxWidth().heightIn(max = cardMaxHeight)
        } else {
            Modifier
                .padding(
                    horizontal = layout.outerHorizontalMargin,
                    vertical = if (lifted) 0.dp else layout.outerVerticalMargin,
                )
                .widthIn(max = 388.dp)
                .fillMaxWidth()
                .heightIn(max = cardMaxHeight)
        }
        Box(
            Modifier.fillMaxSize().padding(top = topPad, bottom = tvImeBottomDp),
            contentAlignment = layout.alignment,
        ) {
            Column(
                cardModifier
                    .focusGroup()
                    .room05DrawerMotion(reveal, layout.isBottomSheet)
                    .room05DrawerSurface(layout.shape, c)
                    .then(
                        if (layout.isBottomSheet) {
                            Modifier.prismSafeDrawingPadding(WindowInsetsSides.Bottom)
                        } else {
                            Modifier
                        },
                    )
                    .padding(
                        horizontal = if (compactWidth) 16.dp else layout.innerHorizontalPad,
                        vertical = if (compactChrome) 12.dp else layout.innerVerticalPad,
                    ),
                verticalArrangement = Arrangement.spacedBy(if (compactChrome) 8.dp else 12.dp),
            ) {
                if (compactChrome) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "添加到歌单",
                            color = c.foreground,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = if (compactWidth) Modifier.weight(1f) else Modifier,
                        )
                        if (creating) {
                            Text("新建歌单", color = c.muted, fontSize = 12.sp, maxLines = 1)
                        }
                        if (!compactWidth) {
                            Text(
                                subtitle,
                                color = c.muted.copy(alpha = .8f),
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.End,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Room05CloseButton(onClick = onDismiss, contentDescription = "关闭")
                    }
                } else {
                    Room05DrawerHeader(
                        title = "添加到歌单",
                        subtitle = subtitle,
                        onClose = onDismiss,
                        compact = layout.compact,
                        closeContentDescription = "关闭",
                        leading = {
                            val artShape = RoundedCornerShape(7.dp)
                            CoverArt(
                                song = song,
                                modifier = Modifier
                                    .size(36.dp)
                                    .border(0.5.dp, c.foreground.copy(alpha = 0.10f), artShape),
                                radius = 7.dp,
                                sampleSize = 128,
                            )
                        },
                    )
                }
                if (playlists.isNotEmpty() && !lifted) {
                    val listRevealSpec = rememberEdgeBringIntoViewSpec(if (compactChrome) 8.dp else 12.dp)
                    val listScroll = rememberScrollState()
                    CompositionLocalProvider(
                        LocalBringIntoViewSpec provides listRevealSpec,
                        LocalFocusRevealInScroll provides true,
                    ) {
                        Column(
                            Modifier
                                .weight(1f, fill = false)
                                .fillMaxWidth()
                                .viewportScrollFade(listScroll, topFade = 12.dp, bottomFade = 12.dp)
                                .verticalScroll(listScroll)
                                .padding(horizontal = 4.dp, vertical = 4.dp)
                                .focusGroup(),
                            verticalArrangement = Arrangement.spacedBy(if (compactChrome) 6.dp else 7.dp),
                        ) {
                            playlists.forEachIndexed { index, playlist ->
                                val contains = remember(playlist.songs, keys) {
                                    playlist.songs.mapTo(HashSet()) { it.key }.containsAll(keys)
                                }
                                val artworkUrls = remember(playlist.id, playlist.songs) {
                                    resolveCollectionArtworks("", playlist.songs)
                                }
                                PlaylistPickRow(
                                    title = playlist.name,
                                    count = playlist.songs.size,
                                    artworkUrls = artworkUrls,
                                    checked = contains,
                                    busy = pending == playlist.id,
                                    compact = compactChrome,
                                    modifier = Modifier.focusRequester(rowFocus[index]),
                                ) {
                                    if (contains && collectionTitle != null) {
                                        notice = "所选曲目均已加入「${playlist.name}」"
                                    } else if (pending.isBlank()) {
                                        pending = playlist.id
                                        lifecycleScope.launch {
                                            try {
                                                if (contains) library.removeSong(playlist.id, song) else library.add(playlist.id, songs)
                                                notice = if (contains) "已移出「${playlist.name}」" else "已添加到「${playlist.name}」"
                                            } catch (e: Exception) {
                                                notice = e.message ?: "操作失败"
                                            } finally {
                                                pending = ""
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (creating) {
                    val formRevealSpec = rememberEdgeBringIntoViewSpec(8.dp)
                    val formScroll = rememberScrollState()
                    CompositionLocalProvider(
                        LocalBringIntoViewSpec provides formRevealSpec,
                        LocalFocusRevealInScroll provides true,
                    ) {
                        Column(
                            Modifier.then(
                                if (lifted || playlists.isEmpty()) Modifier.weight(1f, fill = false) else Modifier,
                            ).verticalScroll(formScroll).padding(horizontal = 4.dp, vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(if (compactChrome) 6.dp else 8.dp),
                        ) {
                            if (!compactChrome) {
                                Text("新建歌单", color = c.muted, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                            }
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Input(
                                    value = draft,
                                    onChange = { draft = it },
                                    hint = "歌单名称",
                                    modifier = Modifier.weight(1f)
                                        .focusRequester(nameFocus)
                                        .onPreviewKeyEvent { event ->
                                            if (lifted && playlists.isNotEmpty() &&
                                                event.type == KeyEventType.KeyDown &&
                                                event.key == Key.DirectionUp
                                            ) {
                                                pendingUpToPlaylistList = true
                                            }
                                            false
                                        },
                                    /* 聚焦只落到输入框，不直接弹键盘：这样右方向键可以先去
                                       「手机代填」，想用遥控器改字再按确定键开始输入。 */
                                    manualKeyboard = true,
                                    onSubmit = { create(draft) },
                                    onEditingChange = { editingName = it },
                                )
                                /* 名字就在输入框里，手机代填也贴着输入框：先给一个好改的默认值，
                                   再决定是在电视上删改，还是扫码到手机上接着改。 */
                                PhoneFillButton("手机代填歌单名称", {
                                    phoneSessions.openForm(
                                        listOf("name" to "歌单名称"),
                                        mapOf("name" to draft.ifBlank { suggestedName() }),
                                        title = "新建歌单",
                                        message = "提交后回到电视确认歌单名称。",
                                        onReturn = {
                                            uiScope.restoreFocusOnWindowActive(
                                                windowInfo = windowInfo,
                                                profile = deviceProfile,
                                                inputMode = inputMode,
                                                view = view,
                                                target = nameFocus,
                                            )
                                        },
                                    ) { values -> draft = values["name"].orEmpty().take(60) }
                                })
                            }
                            if (lifted && notice.isNotBlank()) {
                                Room05InlineNotice(notice = notice)
                            }
                        }
                    }
                }
                if (!lifted && notice.isNotBlank()) {
                    Room05InlineNotice(notice = notice)
                }
                val compactActions = compactChrome || compactWidth
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(if (compactWidth) 8.dp else 10.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (creating) {
                        PrismAction(
                            "取消",
                            {
                                if (playlists.isEmpty()) {
                                    onDismiss()
                                } else {
                                    returnFocusToNewButton = true
                                    creating = false
                                    draft = ""
                                    notice = ""
                                }
                            },
                            compact = compactActions,
                        )
                        PrismAction(
                            if (creatingNow) "创建中…" else "创建并添加",
                            { create(draft) },
                            Modifier.focusRequester(newFocus),
                            icon = "plus",
                            primary = true,
                            compact = compactActions,
                        )
                    } else {
                        PrismAction(
                            "新建歌单",
                            { startCreating() },
                            Modifier.focusRequester(newFocus),
                            icon = "plus",
                            compact = compactActions,
                        )
                        PrismAction(
                            "完成",
                            onDismiss,
                            Modifier.focusRequester(doneFocus),
                            primary = true,
                            compact = compactActions,
                        )
                    }
                }
            }
        }
    }
}

/* 重命名走和新建同一套写法：名字直接写在输入框里，旁边是「手机代填」。
   想用遥控器改就在电视上改，懒得打字就扫码到手机上接着改。 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun MainActivity.RenamePlaylistPanel(
    playlistId: String,
    currentName: String,
    onDone: () -> Unit,
    onCancel: () -> Unit,
) {
    val c = LocalPrismColors.current
    var draft by remember(playlistId) { mutableStateOf(currentName) }
    var notice by remember(playlistId) { mutableStateOf("") }
    var saving by remember(playlistId) { mutableStateOf(false) }
    val nameFocus = remember { FocusRequester() }
    val saveFocus = remember { FocusRequester() }
    val uiScope = rememberCoroutineScope()

    fun save(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) { notice = "名字不能为空"; return }
        if (trimmed == currentName) { notice = "名字没有变化"; return }
        if (saving) return
        saving = true
        notice = "正在保存…"
        lifecycleScope.launch {
            try {
                library.rename(playlistId, trimmed)
                status = "已重命名为「$trimmed」"
                onDone()
            } catch (e: Exception) {
                notice = e.message ?: "重命名失败"
            } finally {
                saving = false
            }
        }
    }

    val deviceProfile = LocalDeviceProfile.current
    val viewport = LocalPrismViewport.current
    val windowInfo = LocalWindowInfo.current
    val windowFocused = windowInfo.isWindowFocused
    val inputMode = LocalInputModeManager.current
    val view = LocalView.current
    var didInitialFocus by remember(playlistId) { mutableStateOf(false) }
    LaunchedEffect(playlistId, windowFocused) {
        if (!windowFocused || didInitialFocus) return@LaunchedEffect
        inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
        if (shouldSuppressAutoFocus(deviceProfile, inputMode, view.isInTouchMode)) {
            didInitialFocus = true
            return@LaunchedEffect
        }
        repeat(4) {
            withFrameNanos { }
            if (!windowInfo.isWindowFocused) return@LaunchedEffect
            inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
            if (shouldSuppressAutoFocus(deviceProfile, inputMode, view.isInTouchMode)) {
                didInitialFocus = true
                return@LaunchedEffect
            }
            if (!view.hasFocus()) view.requestFocus()
            /* 名字已经填好，焦点先落在输入框上；键盘不会自动弹出，按确定键才开始输入。 */
            if (runCatching { nameFocus.requestFocus() }.getOrDefault(false)) {
                didInitialFocus = true
                return@LaunchedEffect
            }
        }
    }

    /* 键盘弹出来会盖住底部按钮，这时把面板整体上移，保存/取消始终露在键盘上方。
       对话框窗口里不一定收得到 IME 的 insets，所以结合编辑态与根窗口 IME 高度同步收缩可用区。 */
    var editing by remember(playlistId) { mutableStateOf(false) }
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val tvImeBottomDp = rememberTvDialogImeBottomDp(deviceProfile.isTv, editing)
    val lifted = editing || imeVisible || tvImeBottomDp > 0.dp
    val layout = resolveRoom05DrawerLayout(viewport, liftedForIme = lifted)
    val reveal by rememberPrismDialogReveal()
    val formScroll = rememberScrollState()
    val currentCancel by rememberUpdatedState(onCancel)
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { event ->
                if (event.key == Key.Menu) {
                    if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) {
                        currentCancel()
                    }
                    true
                } else {
                    false
                }
            },
    ) {
        val availHeight = (maxHeight - tvImeBottomDp).coerceAtLeast(140.dp)
        val hasMeasuredIme = imeVisible || tvImeBottomDp > 0.dp
        val compactChrome = viewport.isShortHeight ||
            availHeight < 268.dp ||
            (lifted && !hasMeasuredIme && maxHeight < 500.dp)
        val compactWidth = viewport.isCompactWidth
        val topPad = when {
            layout.isBottomSheet -> 0.dp
            lifted && compactChrome -> 6.dp
            lifted -> 12.dp
            else -> 0.dp
        }
        val cardMaxHeight = if (layout.isBottomSheet) {
            (availHeight * 0.84f).coerceAtLeast(minOf(160.dp, availHeight))
        } else if (compactChrome) {
            val rawAvail = (availHeight - topPad - if (lifted) 6.dp else 12.dp).coerceAtLeast(140.dp)
            if (lifted && deviceProfile.isTv && !hasMeasuredIme) {
                minOf(rawAvail, (maxHeight * 0.43f).coerceAtLeast(150.dp))
            } else rawAvail
        } else {
            (availHeight - topPad - layout.outerVerticalMargin * 2).coerceAtLeast(minOf(200.dp, availHeight))
        }
        val cardModifier = if (layout.isBottomSheet) {
            Modifier.fillMaxWidth().heightIn(max = cardMaxHeight)
        } else {
            Modifier
                .padding(
                    horizontal = layout.outerHorizontalMargin,
                    vertical = if (lifted) 0.dp else layout.outerVerticalMargin,
                )
                .widthIn(max = 388.dp)
                .fillMaxWidth()
                .heightIn(max = cardMaxHeight)
        }
        Box(
            Modifier.fillMaxSize().padding(top = topPad, bottom = tvImeBottomDp),
            contentAlignment = layout.alignment,
        ) {
            Column(
                cardModifier
                    .focusGroup()
                    .room05DrawerMotion(reveal, layout.isBottomSheet)
                    .room05DrawerSurface(layout.shape, c)
                    .then(
                        if (layout.isBottomSheet) {
                            Modifier.prismSafeDrawingPadding(WindowInsetsSides.Bottom)
                        } else {
                            Modifier
                        },
                    )
                    .padding(
                        horizontal = if (compactWidth) 16.dp else layout.innerHorizontalPad,
                        vertical = if (compactChrome) 12.dp else layout.innerVerticalPad,
                    ),
                verticalArrangement = Arrangement.spacedBy(if (compactChrome) 8.dp else 12.dp),
            ) {
                val renameRevealSpec = rememberEdgeBringIntoViewSpec(if (compactChrome) 8.dp else 12.dp)
                CompositionLocalProvider(
                    LocalBringIntoViewSpec provides renameRevealSpec,
                    LocalFocusRevealInScroll provides true,
                ) {
                    Column(
                        Modifier.weight(1f, fill = false).verticalScroll(formScroll).padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(if (compactChrome) 6.dp else 12.dp),
                    ) {
                        if (compactChrome) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    "重命名歌单",
                                    color = c.foreground,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = if (compactWidth) Modifier.weight(1f) else Modifier,
                                )
                                if (!compactWidth) {
                                    Text(
                                        currentName,
                                        color = c.muted,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        textAlign = TextAlign.End,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        } else {
                            Room05DrawerHeader(
                                title = "重命名歌单",
                                subtitle = currentName,
                                onClose = onCancel,
                                compact = layout.compact,
                                closeContentDescription = "关闭",
                            )
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Input(
                                value = draft,
                                onChange = { draft = it },
                                hint = "歌单名称",
                                modifier = Modifier.weight(1f).focusRequester(nameFocus),
                                manualKeyboard = true,
                                onSubmit = { save(draft) },
                                onEditingChange = { editing = it },
                            )
                            PhoneFillButton("手机代填歌单名称", {
                                phoneSessions.openForm(
                                    listOf("name" to "歌单名称"),
                                    mapOf("name" to draft.ifBlank { currentName }),
                                    title = "重命名歌单",
                                    message = "提交后回到电视确认歌单名称。",
                                    onReturn = {
                                        uiScope.restoreFocusOnWindowActive(
                                            windowInfo = windowInfo,
                                            profile = deviceProfile,
                                            inputMode = inputMode,
                                            view = view,
                                            target = nameFocus,
                                        )
                                    },
                                ) { values -> draft = values["name"].orEmpty().take(60) }
                            })
                        }
                        if (notice.isNotBlank()) {
                            Room05InlineNotice(notice = notice)
                        }
                    }
                }
                val compactActions = compactChrome || compactWidth
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PrismAction("取消", onCancel, compact = compactActions)
                    PrismAction(
                        if (saving) "保存中…" else "保存",
                        { save(draft) },
                        Modifier.focusRequester(saveFocus),
                        icon = "check",
                        primary = true,
                        compact = compactActions,
                    )
                }
            }
        }
    }
}

@Composable
private fun PlaylistPickRow(
    title: String,
    count: Int,
    artworkUrls: List<String>,
    checked: Boolean,
    busy: Boolean,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val c = LocalPrismColors.current
    var focused by remember { mutableStateOf(false) }
    val rowShape = RoundedCornerShape(10.dp)
    val thumbShape = RoundedCornerShape(6.dp)
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = if (compact) 46.dp else 54.dp)
            .keepFocusVisible()
            .onFocusChanged { focused = it.isFocused }
            .room05OptionVisual(
                focused = focused,
                selected = checked,
                cornerRadius = 10.dp,
            )
            .clip(rowShape)
            .semantics { selected = checked }
            .tvClickable(onClick = onClick, role = Role.Checkbox)
            .padding(horizontal = 11.dp, vertical = if (compact) 7.dp else 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        MusicCollageArtwork(
            title = title,
            artworkUrls = artworkUrls,
            modifier = Modifier
                .size(if (compact) 30.dp else 34.dp)
                .clip(thumbShape)
                .border(0.5.dp, c.foreground.copy(alpha = 0.10f), thumbShape),
            sampleSize = 128,
            tileSampleSize = 96,
        )
        Text(
            text = title,
            color = c.foreground,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        when {
            busy -> Text("保存中…", color = c.muted, fontSize = 12.sp, maxLines = 1)
            checked -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Glyph("check", Modifier.size(13.dp), c.accent)
                Text("已加入", color = c.accent, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            }
            else -> Text("$count 首", color = c.muted, fontSize = 12.sp, maxLines = 1)
        }
    }
}

@Composable
private fun rememberTvDialogImeBottomDp(isTv: Boolean, active: Boolean): Dp {
    if (!isTv) return 0.dp
    val density = LocalDensity.current
    val dialogView = LocalView.current
    val activityView = (LocalContext.current as? Activity)?.window?.decorView
    val composeImePx = WindowInsets.ime.getBottom(density)
    var rootImePx by remember { mutableIntStateOf(0) }
    fun filterAlreadyResized(rawImePx: Int): Int {
        if (rawImePx <= 0) return 0
        val hostHeight = activityView?.height?.takeIf { it > 0 }
            ?: dialogView.resources.displayMetrics.heightPixels
        val dialogHeight = dialogView.height
        return if (dialogHeight in 1 until (hostHeight - rawImePx / 2)) 0 else rawImePx
    }
    LaunchedEffect(active, dialogView, activityView) {
        fun sample(): Int {
            val dialogIme = ViewCompat.getRootWindowInsets(dialogView)
                ?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
            val hostIme = activityView?.let(ViewCompat::getRootWindowInsets)
                ?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
            return filterAlreadyResized(maxOf(dialogIme, hostIme))
        }
        rootImePx = sample()
        if (!active && rootImePx == 0) return@LaunchedEffect
        var fastPolls = 0
        while (active || rootImePx > 0) {
            delay(if (fastPolls < 16) 50L else 200L)
            fastPolls++
            val next = sample()
            if (next != rootImePx) rootImePx = next
            if (!active && next == 0) break
        }
    }
    return with(density) { filterAlreadyResized(maxOf(composeImePx, rootImePx)).toDp() }
}

private fun CoroutineScope.restoreFocusOnWindowActive(
    windowInfo: WindowInfo,
    profile: DeviceProfile,
    inputMode: InputModeManager,
    view: View,
    target: FocusRequester,
) {
    launch {
        val focused = withTimeoutOrNull(1500) {
            snapshotFlow { windowInfo.isWindowFocused }.first { it }
        } == true
        if (!focused) return@launch
        inputMode.requestKeyboardModeIfRemote(profile, view.isInTouchMode)
        if (shouldSuppressAutoFocus(profile, inputMode, view.isInTouchMode)) {
            return@launch
        }
        if (!view.hasFocus()) view.requestFocus()
        runCatching { target.requestFocus() }
        repeat(4) {
            withFrameNanos { }
            if (!windowInfo.isWindowFocused) return@launch
            inputMode.requestKeyboardModeIfRemote(profile, view.isInTouchMode)
            if (shouldSuppressAutoFocus(profile, inputMode, view.isInTouchMode)) {
                return@launch
            }
            if (!view.hasFocus()) view.requestFocus()
            if (runCatching { target.requestFocus() }.getOrDefault(false)) {
                return@launch
            }
        }
    }
}
