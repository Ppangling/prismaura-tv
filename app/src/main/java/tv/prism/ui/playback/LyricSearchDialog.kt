package tv.prism.ui.playback

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import tv.prism.LyricSearch
import tv.prism.LyricSearchMessageException
import tv.prism.LyricSearchPage
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.ChoicePopup
import tv.prism.ui.widgets.Input
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismContentDialog
import tv.prism.ui.widgets.PrismInteractiveSurface
import tv.prism.ui.widgets.RestoreFocusAfterDialog
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.viewportScrollFade

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LyricSearchDialog(lookup: LyricSearch, onDismiss: () -> Unit, onApplied: () -> Unit) {
    val c = LocalPrismColors.current
    val scope = rememberCoroutineScope()
    val sourceFocus = remember { FocusRequester() }
    val searchFocus = remember { FocusRequester() }
    val firstResult = remember { FocusRequester() }
    val listState = rememberLazyListState()
    var plugin by remember { mutableStateOf(lookup.sources.first()) }
    var query by remember { mutableStateOf(lookup.song.title.take(128)) }
    var choosing by remember { mutableStateOf(false) }
    var sourceAnchor by remember { mutableStateOf(Rect.Zero) }
    var page by remember { mutableStateOf<LyricSearchPage?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("选择音源后按歌名搜索，仅更换本次播放的歌词") }
    val inTouchMode by rememberUpdatedState(rememberInTouchMode())

    fun request(progress: String, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = progress
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                message = "请求超时，请重试"
            } catch (e: LyricSearchMessageException) {
                message = e.message?.takeIf { it.isNotBlank() } ?: "未能获取歌词，请重试或选择其他版本"
            } catch (_: Exception) {
                message = "未能获取歌词，请重试或选择其他版本"
            } finally {
                busy = false
            }
        }
    }

    fun search(number: Int = 1) {
        if (query.isBlank()) return
        request("正在搜索…") {
            val result = lookup.search(plugin, query, number)
            if (result.query != query.trim()) return@request
            page = result
            message = if (result.songs.isEmpty()) "没有找到匹配的歌词" else "选择与当前录音匹配的版本"
        }
    }

    PrismContentDialog("搜索歌词", message, onDismiss, initialFocus = searchFocus) {
        val viewport = LocalPrismViewport.current
        val compact = viewport.isCompactWidth || viewport.isCompactStageHeight
        val row = Modifier.fillMaxWidth().keepFocusVisible()
        if (lookup.sources.size > 1) {
            Box(Modifier.fillMaxWidth().onGloballyPositioned { sourceAnchor = it.boundsInWindow() }) {
                PrismAction(
                    plugin.displayName,
                    { choosing = true },
                    row.focusRequester(sourceFocus),
                    enabled = !busy,
                    trailingIcon = "chev",
                    compact = compact,
                )
                if (choosing) {
                    ChoicePopup(
                        options = lookup.sources,
                        selectedIndex = lookup.sources.indexOf(plugin).coerceAtLeast(0),
                        label = { it.displayName },
                        onSelect = {
                            plugin = it
                            page = null
                            choosing = false
                            message = "按歌名搜索歌词"
                        },
                        onDismiss = { choosing = false },
                        icon = {},
                        anchor = sourceAnchor,
                    )
                }
            }
            RestoreFocusAfterDialog(open = choosing, origin = sourceFocus, fallback = searchFocus)
        }
        Input(
            query,
            {
                query = it.take(128)
                page = null
                message = "按歌名搜索歌词"
            },
            "输入歌名",
            row,
            manualKeyboard = true,
            onSubmit = { search() },
        )
        PrismAction(
            "在 ${plugin.displayName} 搜索",
            { search() },
            row.focusRequester(searchFocus),
            primary = true,
            compact = compact,
            enabled = !busy && query.isNotBlank(),
        )
        LaunchedEffect(page) {
            val result = page ?: return@LaunchedEffect
            if (inTouchMode || choosing) return@LaunchedEffect
            if (result.songs.isNotEmpty()) runCatching { listState.scrollToItem(0) }
            val target = if (result.songs.isEmpty()) searchFocus else firstResult
            repeat(6) {
                withFrameNanos { }
                if (runCatching { target.requestFocus() }.isSuccess) return@LaunchedEffect
            }
        }
        page?.let { result ->
            if (result.songs.isNotEmpty() || result.next != null) {
                val listMaxHeight = if (viewport.isShortHeight) 144.dp else 232.dp
                val revealSpec = rememberEdgeBringIntoViewSpec(12.dp)
                CompositionLocalProvider(
                    LocalBringIntoViewSpec provides revealSpec,
                    LocalFocusRevealInScroll provides true,
                ) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxWidth()
                            .heightIn(max = listMaxHeight)
                            .viewportScrollFade(listState, topFade = 10.dp, bottomFade = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        contentPadding = PaddingValues(vertical = 4.dp),
                    ) {
                        itemsIndexed(result.songs, key = { i, item -> "${item.key}#$i" }) { i, candidate ->
                            val subtitle = listOf(candidate.artist, candidate.album, candidate.durationLabel)
                                .filter { it.isNotBlank() }
                                .joinToString(" · ")
                            PrismInteractiveSurface(
                                onClick = {
                                    request("正在加载歌词…") {
                                        lookup.select(result, i)
                                        onApplied()
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                                    .then(if (i == 0) Modifier.focusRequester(firstResult) else Modifier),
                                shape = RoundedCornerShape(10.dp),
                                enabled = !busy,
                                revealOnFocus = true,
                                role = Role.Button,
                                backgroundColor = c.panel.copy(alpha = .72f),
                                borderColor = c.line.copy(alpha = .55f),
                                contentPadding = PaddingValues(
                                    horizontal = if (compact) 12.dp else 14.dp,
                                    vertical = if (compact) 8.dp else 10.dp,
                                ),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        candidate.title,
                                        color = c.foreground,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (subtitle.isNotBlank()) {
                                        Text(
                                            subtitle,
                                            color = c.muted,
                                            fontSize = 11.5.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                        result.next?.let { next ->
                            item(key = "lyric-next-$next") {
                                PrismAction(
                                    "下一页",
                                    { search(next) },
                                    row,
                                    enabled = !busy,
                                    compact = compact,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
