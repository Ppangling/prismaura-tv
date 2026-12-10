package tv.prism.ui.library

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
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
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tv.prism.MainActivity
import tv.prism.library.LibraryState
import tv.prism.library.Song
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.Input
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PhoneFillButton
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.prismDialogMotion
import tv.prism.ui.widgets.prismOpticalSurface
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberPrismDialogReveal
import tv.prism.ui.widgets.rowFocus
import tv.prism.ui.widgets.tvClickable

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MainActivity.PlaylistPickerPanel(song: Song, libraryState: LibraryState, onDismiss: () -> Unit) {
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
                library.create(trimmed, listOf(song))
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
    val inputMode = LocalInputModeManager.current
    var returnFocusToNewButton by remember { mutableStateOf(false) }
    var pendingUpToPlaylistList by remember { mutableStateOf(false) }
    LaunchedEffect(creating, playlists.size) {
        if (deviceProfile.touchFirst && inputMode.inputMode == InputMode.Touch) return@LaunchedEffect
        repeat(3) { withFrameNanos { } }
        /* 默认名已经写好，先把焦点放在「创建并添加」；从新建退回已有歌单列表时回到「新建歌单」按钮。 */
        val target = when {
            creating -> newFocus
            returnFocusToNewButton -> {
                returnFocusToNewButton = false
                newFocus
            }
            else -> rowFocus.firstOrNull() ?: newFocus
        }
        runCatching { target.requestFocus() }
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
            runCatching { rowFocus.lastOrNull()?.requestFocus() }
        }
    }

    val shape = RoundedCornerShape(20.dp)
    val reveal by rememberPrismDialogReveal()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val availHeight = (maxHeight - tvImeBottomDp).coerceAtLeast(140.dp)
        val hasMeasuredIme = imeVisible || tvImeBottomDp > 0.dp
        val compactLifted = lifted && (if (hasMeasuredIme) availHeight < 268.dp else maxHeight < 500.dp)
        val topPad = when {
            compactLifted -> 6.dp
            lifted -> 12.dp
            else -> 0.dp
        }
        val cardMaxHeight = if (compactLifted) {
            val rawAvail = (availHeight - topPad - 6.dp).coerceAtLeast(140.dp)
            if (deviceProfile.isTv && !hasMeasuredIme) {
                minOf(rawAvail, (maxHeight * 0.43f).coerceAtLeast(150.dp))
            } else rawAvail
        } else {
            (availHeight - topPad - 24.dp).coerceAtLeast(minOf(220.dp, availHeight))
        }
        Box(
            Modifier.fillMaxSize().padding(top = topPad, bottom = tvImeBottomDp),
            contentAlignment = if (lifted) Alignment.TopCenter else Alignment.Center,
        ) {
            Column(
                Modifier.padding(horizontal = 16.dp)
                    .widthIn(max = 600.dp)
                    .fillMaxWidth()
                    .heightIn(max = cardMaxHeight)
                    .focusGroup()
                    .prismDialogMotion(reveal)
                    .prismOpticalSurface(shape, c, isDialog = true)
                    .padding(
                        horizontal = if (compactLifted) 20.dp else 24.dp,
                        vertical = if (compactLifted) 10.dp else 22.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(if (compactLifted) 8.dp else 12.dp),
            ) {
                if (compactLifted) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("添加到歌单", color = c.foreground, fontSize = 17.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                        Text("新建歌单", color = c.muted, fontSize = 12.sp, maxLines = 1)
                        Text(
                            "${song.title} · ${song.artist}",
                            color = c.muted.copy(alpha = .8f),
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.End,
                            modifier = Modifier.weight(1f),
                        )
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("添加到歌单", color = c.foreground, fontSize = 20.sp, fontWeight = FontWeight.Medium)
                        Text("${song.title} · ${song.artist}", color = c.muted, fontSize = 12.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (playlists.isNotEmpty() && !lifted) {
                    val listRevealSpec = rememberEdgeBringIntoViewSpec(12.dp)
                    CompositionLocalProvider(
                        LocalBringIntoViewSpec provides listRevealSpec,
                        LocalFocusRevealInScroll provides true,
                    ) {
                        Column(
                            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).focusGroup(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            playlists.forEachIndexed { index, playlist ->
                                val contains = playlist.songs.any { it.key == song.key }
                                PlaylistPickRow(
                                    title = playlist.name,
                                    meta = "${playlist.songs.size} 首",
                                    checked = contains,
                                    busy = pending == playlist.id,
                                    modifier = Modifier.focusRequester(rowFocus[index]),
                                ) {
                                    if (pending.isBlank()) {
                                        pending = playlist.id
                                        lifecycleScope.launch {
                                            try {
                                                if (contains) library.removeSong(playlist.id, song) else library.add(playlist.id, song)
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
                            Modifier.then(if (lifted) Modifier.weight(1f, fill = false) else Modifier)
                                .verticalScroll(formScroll),
                            verticalArrangement = Arrangement.spacedBy(if (compactLifted) 6.dp else 10.dp),
                        ) {
                            if (!compactLifted) {
                                Text("新建歌单", color = c.muted, fontSize = 12.sp)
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
                                        onReturn = { uiScope.launch { repeat(2) { withFrameNanos { } }; runCatching { nameFocus.requestFocus() } } },
                                    ) { values -> draft = values["name"].orEmpty().take(60) }
                                })
                            }
                            if (lifted && notice.isNotBlank()) {
                                Text(notice, color = c.accent, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                if (!lifted && (notice.isNotBlank() || !creating)) {
                    Text(
                        notice.ifBlank {
                            if (deviceProfile.touchFirst) "点击歌单加入或移出，可连续勾选。"
                            else "确定键加入或移出，可连续勾选。"
                        },
                        color = if (notice.isBlank()) c.muted.copy(alpha = .7f) else c.accent,
                        fontSize = 12.sp, lineHeight = 17.sp)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (creating) {
                        PrismAction(if (creatingNow) "创建中…" else "创建并添加", {
                            create(draft)
                        }, Modifier.focusRequester(newFocus), icon = "plus", primary = true)
                        Spacer(Modifier.weight(1f))
                        PrismAction("取消", {
                            returnFocusToNewButton = true
                            creating = false
                            draft = ""
                            notice = ""
                        })
                    } else {
                        PrismAction("新建歌单", { startCreating() }, Modifier.focusRequester(newFocus), icon = "plus")
                        Spacer(Modifier.weight(1f))
                        PrismAction("完成", onDismiss, Modifier.focusRequester(doneFocus), primary = true)
                    }
                }
            }
        }
    }
}

/* 重命名走和新建同一套写法：名字直接写在输入框里，旁边是「手机代填」。
   想用遥控器改就在电视上改，懒得打字就扫码到手机上接着改。 */
@OptIn(ExperimentalFoundationApi::class)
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
    val inputMode = LocalInputModeManager.current
    LaunchedEffect(playlistId) {
        if (deviceProfile.touchFirst && inputMode.inputMode == InputMode.Touch) return@LaunchedEffect
        repeat(3) { withFrameNanos { } }
        /* 名字已经填好，焦点先落在输入框上；键盘不会自动弹出，按确定键才开始输入。 */
        runCatching { nameFocus.requestFocus() }
    }

    /* 键盘弹出来会盖住底部按钮，这时把面板整体上移，保存/取消始终露在键盘上方。
       对话框窗口里不一定收得到 IME 的 insets，所以结合编辑态与根窗口 IME 高度同步收缩可用区。 */
    var editing by remember(playlistId) { mutableStateOf(false) }
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val tvImeBottomDp = rememberTvDialogImeBottomDp(deviceProfile.isTv, editing)
    val lifted = editing || imeVisible || tvImeBottomDp > 0.dp
    val shape = RoundedCornerShape(20.dp)
    val reveal by rememberPrismDialogReveal()
    val formScroll = rememberScrollState()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val availHeight = (maxHeight - tvImeBottomDp).coerceAtLeast(140.dp)
        val hasMeasuredIme = imeVisible || tvImeBottomDp > 0.dp
        val compactLifted = lifted && (if (hasMeasuredIme) availHeight < 268.dp else maxHeight < 500.dp)
        val topPad = when {
            compactLifted -> 6.dp
            lifted -> 12.dp
            else -> 0.dp
        }
        val cardMaxHeight = if (compactLifted) {
            val rawAvail = (availHeight - topPad - 6.dp).coerceAtLeast(140.dp)
            if (deviceProfile.isTv && !hasMeasuredIme) {
                minOf(rawAvail, (maxHeight * 0.43f).coerceAtLeast(150.dp))
            } else rawAvail
        } else {
            (availHeight - topPad - 24.dp).coerceAtLeast(minOf(200.dp, availHeight))
        }
        Box(
            Modifier.fillMaxSize().padding(top = topPad, bottom = tvImeBottomDp),
            contentAlignment = if (lifted) Alignment.TopCenter else Alignment.Center,
        ) {
            Column(
                Modifier.padding(horizontal = 16.dp)
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .heightIn(max = cardMaxHeight)
                    .focusGroup()
                    .prismDialogMotion(reveal)
                    .prismOpticalSurface(shape, c, isDialog = true)
                    .padding(
                        horizontal = if (compactLifted) 20.dp else 24.dp,
                        vertical = if (compactLifted) 10.dp else 22.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(if (compactLifted) 8.dp else 12.dp),
            ) {
                val renameRevealSpec = rememberEdgeBringIntoViewSpec(if (compactLifted) 8.dp else 12.dp)
                CompositionLocalProvider(
                    LocalBringIntoViewSpec provides renameRevealSpec,
                    LocalFocusRevealInScroll provides true,
                ) {
                    Column(
                        Modifier.weight(1f, fill = false).verticalScroll(formScroll),
                        verticalArrangement = Arrangement.spacedBy(if (compactLifted) 6.dp else 12.dp),
                    ) {
                        if (compactLifted) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text("重命名歌单", color = c.foreground, fontSize = 17.sp, fontWeight = FontWeight.Medium, maxLines = 1)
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
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text("重命名歌单", color = c.foreground, fontSize = 20.sp, fontWeight = FontWeight.Medium)
                                Text(currentName, color = c.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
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
                                    onReturn = { uiScope.launch { repeat(2) { withFrameNanos { } }; runCatching { nameFocus.requestFocus() } } },
                                ) { values -> draft = values["name"].orEmpty().take(60) }
                            })
                        }
                        if (!compactLifted || notice.isNotBlank()) {
                            Text(
                                notice.ifBlank {
                                    when {
                                        draft.trim() == currentName -> "改好后按保存。"
                                        deviceProfile.touchFirst -> "输入新名称后点保存，也可点右侧扫码代填。"
                                        else -> "确定键开始输入，右方向键可转到手机代填。"
                                    }
                                },
                                color = if (notice.isBlank()) c.muted.copy(alpha = .7f) else c.accent,
                                fontSize = 12.sp,
                                lineHeight = if (compactLifted) 16.sp else 17.sp,
                                maxLines = if (compactLifted) 2 else Int.MAX_VALUE,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PrismAction(
                        if (saving) "保存中…" else "保存",
                        { save(draft) },
                        Modifier.focusRequester(saveFocus),
                        icon = "check",
                        primary = true,
                    )
                    Spacer(Modifier.weight(1f))
                    PrismAction("取消", onCancel)
                }
            }
        }
    }
}

@Composable
private fun PlaylistPickRow(
    title: String, meta: String, checked: Boolean, busy: Boolean,
    modifier: Modifier = Modifier, onClick: () -> Unit,
) {
    val c = LocalPrismColors.current
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp)
        .keepFocusVisible()
        .background(c.foreground.copy(alpha = .035f), RoundedCornerShape(10.dp))
        .rowFocus(cornerRadius = 10.dp)
        .tvClickable(onClick = onClick)
        .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(22.dp).clip(RoundedCornerShape(6.dp))
            .background(if (checked) c.accent else c.foreground.copy(alpha = .08f))
            .border(1.dp, if (checked) c.accent else c.line.copy(alpha = .7f), RoundedCornerShape(6.dp)),
            contentAlignment = Alignment.Center) {
            if (checked) Glyph("check", Modifier.size(14.dp), c.onAccent)
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = c.foreground, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(meta, color = c.muted, fontSize = 12.sp, maxLines = 1)
        }
        if (busy) Text("保存中…", color = c.muted, fontSize = 12.sp)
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
