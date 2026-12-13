package tv.prism.ui.playback

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.withTimeoutOrNull
import tv.prism.library.Song
import tv.prism.playback.AlternateSong
import tv.prism.playback.findAlternateSongs
import tv.prism.sources.Plugin
import tv.prism.sources.Plugins
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismContentDialog
import tv.prism.ui.widgets.PrismQueueRow
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.uniqueComposeKeys
import tv.prism.ui.widgets.viewportScrollFade

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun OtherSourcesDialog(
    original: Song,
    sources: List<Plugin>,
    plugins: Plugins,
    favoriteKeys: Set<String>,
    activeSourceKey: String = original.key,
    canRestoreOriginal: Boolean = false,
    onDismiss: () -> Unit,
    onPlay: (AlternateSong) -> Unit,
) {
    val closeFocus = remember { FocusRequester() }
    var candidates by remember(original.key, sources) { mutableStateOf(emptyList<AlternateSong>()) }
    var complete by remember(original.key, sources) { mutableIntStateOf(0) }
    var failed by remember(original.key, sources) { mutableIntStateOf(0) }
    var loading by remember(original.key, sources) { mutableStateOf(sources.isNotEmpty()) }

    LaunchedEffect(original.key, sources) {
        if (sources.isEmpty()) {
            loading = false
            return@LaunchedEffect
        }
        val collected = linkedMapOf<String, AlternateSong>()
        withTimeoutOrNull(15_000) {
            findAlternateSongs(original, sources, plugins) { result ->
                if (result == null) {
                    failed++
                } else {
                    result.forEach { if (it.song.key != original.key) collected.getOrPut(it.song.key) { it } }
                    candidates = collected.values.toList()
                }
                complete++
            }
        }
        failed += sources.size - complete
        loading = false
    }

    val c = LocalPrismColors.current
    val inTouchMode = rememberInTouchMode()
    val tapHint = if (inTouchMode) "点击" else "确定键"
    val showRestoreOriginal = canRestoreOriginal && activeSourceKey != original.key
    val restoreList = remember(original, showRestoreOriginal) {
        if (showRestoreOriginal) listOf(AlternateSong(original, matchesRecording = true)) else emptyList()
    }
    val (matched, uncertain) = candidates.partition { it.matchesRecording }
    val hasAnyOption = restoreList.isNotEmpty() || candidates.isNotEmpty()
    val firstOptionFocus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    var autoHandedOff by remember(original.key, sources) { mutableStateOf(false) }

    LaunchedEffect(hasAnyOption, inTouchMode) {
        if (!hasAnyOption || autoHandedOff || inTouchMode) return@LaunchedEffect
        repeat(4) {
            withFrameNanos { }
            if (runCatching { firstOptionFocus.requestFocus() }.getOrDefault(false)) {
                autoHandedOff = true
                return@LaunchedEffect
            }
        }
    }

    PrismContentDialog(
        "其他音源",
        "${original.title} · ${original.artist}",
        onDismiss,
        initialFocus = if (hasAnyOption) firstOptionFocus else closeFocus,
        closeFocus = closeFocus,
    ) {
        val viewport = LocalPrismViewport.current
        val isShort = viewport.isShortHeight
        val listMaxHeight = if (isShort) 148.dp else 226.dp
        if (loading || hasAnyOption) {
            val status = when {
                loading && hasAnyOption -> "可立即播放 · 仍在查找 $complete/${sources.size}"
                loading -> "正在查找音源 $complete/${sources.size}"
                failed > 0 && sources.isNotEmpty() -> "$failed 个音源未返回结果"
                matched.isEmpty() && uncertain.isNotEmpty() -> "相似版本 · ${tapHint}试听"
                else -> "${tapHint}播放所选来源"
            }
            val displayStatus = if (failed > 0 && !loading && matched.isEmpty() && uncertain.isNotEmpty()) {
                "$status · 仅找到相似版本"
            } else status
            Text(displayStatus, color = c.muted, fontSize = 12.sp)
        }
        when {
            hasAnyOption -> {
                Box(Modifier.fillMaxWidth().heightIn(max = listMaxHeight), contentAlignment = Alignment.TopStart) {
                    val revealSpec = rememberEdgeBringIntoViewSpec(12.dp)
                    CompositionLocalProvider(
                        LocalBringIntoViewSpec provides revealSpec,
                        LocalFocusRevealInScroll provides true,
                    ) {
                        LazyColumn(
                            Modifier.fillMaxWidth()
                                .heightIn(max = listMaxHeight)
                                .viewportScrollFade(listState, topFade = 14.dp, bottomFade = 14.dp),
                            state = listState,
                        ) {
                            if (restoreList.isNotEmpty()) {
                                alternateSourceGroup(
                                    candidates = restoreList,
                                    heading = "原音源",
                                    startIndex = 0,
                                    firstOptionFocus = firstOptionFocus,
                                    closeFocus = closeFocus,
                                    favoriteKeys = favoriteKeys,
                                    activeSourceKey = activeSourceKey,
                                    restoreOriginalRow = true,
                                    onPlay = onPlay,
                                )
                            }
                            alternateSourceGroup(
                                candidates = matched,
                                heading = "相同版本".takeIf { matched.isNotEmpty() },
                                startIndex = restoreList.size,
                                firstOptionFocus = firstOptionFocus,
                                closeFocus = closeFocus,
                                favoriteKeys = favoriteKeys,
                                activeSourceKey = activeSourceKey,
                                onPlay = onPlay,
                            )
                            alternateSourceGroup(
                                candidates = uncertain,
                                heading = "相似版本".takeIf { uncertain.isNotEmpty() },
                                startIndex = restoreList.size + matched.size,
                                firstOptionFocus = firstOptionFocus,
                                closeFocus = closeFocus,
                                favoriteKeys = favoriteKeys,
                                activeSourceKey = activeSourceKey,
                                onPlay = onPlay,
                            )
                        }
                    }
                }
            }
            loading -> {
                Box(
                    Modifier.fillMaxWidth()
                        .heightIn(max = listMaxHeight)
                        .padding(vertical = if (isShort) 8.dp else 14.dp),
                    contentAlignment = Alignment.TopStart,
                ) {
                    PrismLoadingSkeleton("正在查找其他音源")
                }
            }
            else -> {
                val allFailed = failed >= sources.size && sources.isNotEmpty()
                Column(
                    Modifier.fillMaxWidth()
                        .heightIn(min = if (isShort) 108.dp else 148.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.panel.copy(alpha = .45f))
                        .border(1.dp, c.line.copy(alpha = .55f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 24.dp, vertical = if (isShort) 16.dp else 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                ) {
                    Box(
                        Modifier.size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(c.foreground.copy(alpha = .06f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Glyph(if (allFailed) "alert" else "search", Modifier.size(20.dp), c.muted)
                    }
                    Text(
                        if (allFailed) "暂时无法查询其他音源" else "未找到其他可用音源",
                        color = c.foreground.copy(alpha = .9f),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        when {
                            allFailed -> "已尝试查询 ${sources.size} 个启用音源均未返回结果，请稍后重试"
                            failed > 0 -> "已查询 ${sources.size} 个音源（其中 $failed 个未响应），未匹配到同名同歌手曲目"
                            else -> "已查询 ${sources.size} 个启用音源，未匹配到同名同歌手曲目"
                        },
                        color = c.muted,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

private fun LazyListScope.alternateSourceGroup(
    candidates: List<AlternateSong>,
    heading: String?,
    startIndex: Int,
    firstOptionFocus: FocusRequester,
    closeFocus: FocusRequester,
    favoriteKeys: Set<String>,
    activeSourceKey: String,
    restoreOriginalRow: Boolean = false,
    onPlay: (AlternateSong) -> Unit,
) {
    if (heading != null) item(key = "heading:$heading") {
        Text(heading, Modifier.padding(start = 12.dp, top = 8.dp, bottom = 4.dp),
            color = LocalPrismColors.current.muted, fontSize = 12.sp)
    }
    val candidateKeys = uniqueComposeKeys(candidates) { it.song.key }
    itemsIndexed(candidates, key = { index, _ -> "${heading.orEmpty()}:${candidateKeys[index]}" }) { index, candidate ->
        val song = candidate.song
        val position = startIndex + index
        PrismQueueRow(
            song, position, current = song.key == activeSourceKey,
            modifier = Modifier
                .then(if (position == 0) Modifier.focusRequester(firstOptionFocus) else Modifier)
                .focusProperties { if (position == 0) up = closeFocus },
            favorite = song.key in favoriteKeys,
            subtitle = if (restoreOriginalRow) {
                listOf("切回原曲并解除换源绑定", song.sourceLabel, song.artist)
                    .filter { it.isNotBlank() }.joinToString(" · ")
            } else {
                listOf(song.sourceLabel, song.artist, song.album)
                    .filter { it.isNotBlank() }.joinToString(" · ")
            },
        ) { onPlay(candidate) }
    }
}
