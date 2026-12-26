package tv.prism.ui.playback

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import tv.prism.library.Song
import tv.prism.playback.AlternateSong
import tv.prism.playback.findAlternateSongs
import tv.prism.sources.Plugin
import tv.prism.sources.Plugins
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.requestKeyboardModeIfRemote
import tv.prism.ui.widgets.ApplyPrismDialogWindow
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.Glyph
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismDialog
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.requestIfAttached
import tv.prism.ui.widgets.uniqueComposeKeys
import tv.prism.ui.widgets.viewportScrollFade

@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
internal fun OtherSourcesDialog(
    original: Song,
    sources: List<Plugin>,
    plugins: Plugins,
    favoriteKeys: Set<String>,
    activeSourceKey: String = original.key,
    canRestoreOriginal: Boolean = false,
    keepProgress: Boolean = false,
    onDismiss: () -> Unit,
    onPlay: (AlternateSong) -> Unit,
) {
    val c = LocalPrismColors.current
    val palette = rememberPlaybackDrawerPalette(c)
    val motion = LocalAuraMotion.current
    val tier = LocalAuraVisualTier.current
    val animatePanel = motion && tier != AuraVisualTier.Lite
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

    val inTouchMode = rememberInTouchMode()
    val showRestoreOriginal = canRestoreOriginal && activeSourceKey != original.key
    val restoreList = remember(original, showRestoreOriginal) {
        if (showRestoreOriginal) listOf(AlternateSong(original, matchesRecording = true)) else emptyList()
    }
    val (matched, uncertain) = candidates.partition { it.matchesRecording }
    val hasAnyOption = restoreList.isNotEmpty() || candidates.isNotEmpty()
    val firstOptionAnchor = remember { FocusAnchor() }
    val listState = rememberLazyListState()
    var autoHandedOff by remember(original.key, sources) { mutableStateOf(false) }

    val reveal = remember { Animatable(if (animatePanel) 0f else 1f) }
    val panelScope = rememberCoroutineScope()
    var closing by remember { mutableStateOf(false) }
    val closeDialog: () -> Unit = {
        if (!closing) {
            closing = true
            panelScope.launch {
                if (animatePanel) reveal.animateTo(0f, tween(150))
                onDismiss()
            }
        }
    }
    val currentClose by rememberUpdatedState(closeDialog)

    PrismDialog(onDismissRequest = { currentClose() }, applyEdgeInsets = false) {
        ApplyPrismDialogWindow(dimAmount = 0f, allowBlur = false)
        val deviceProfile = LocalDeviceProfile.current
        val viewport = LocalPrismViewport.current
        val view = LocalView.current
        val windowFocused = LocalWindowInfo.current.isWindowFocused
        val inputMode = LocalInputModeManager.current

        LaunchedEffect(Unit) {
            if (animatePanel) reveal.animateTo(1f, tween(210, easing = FastOutSlowInEasing))
        }
        LaunchedEffect(windowFocused, hasAnyOption, inTouchMode) {
            if (!windowFocused || closing) return@LaunchedEffect
            inputMode.requestKeyboardModeIfRemote(deviceProfile, view.isInTouchMode)
            if (inTouchMode) return@LaunchedEffect
            if (hasAnyOption && !autoHandedOff) {
                repeat(4) {
                    withFrameNanos { }
                    if (firstOptionAnchor.requestIfAttached()) {
                        autoHandedOff = true
                        return@LaunchedEffect
                    }
                }
            } else if (!hasAnyOption && !autoHandedOff) {
                repeat(4) {
                    withFrameNanos { }
                    if (runCatching { closeFocus.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
                }
            }
        }

        var menuKeyDown by remember { mutableIntStateOf(-1) }
        LaunchedEffect(closing) {
            if (closing) menuKeyDown = -1
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val metrics = rememberPlaybackDrawerMetrics(
                maxWidth = maxWidth,
                maxHeight = maxHeight,
                viewport = viewport,
                preferredTvWidth = 388.dp,
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = reveal.value }
                    .background(palette.scrim)
                    .pointerInput(Unit) { detectTapGestures { currentClose() } },
            )
            Column(
                Modifier
                    .align(metrics.alignment)
                    .graphicsLayer {
                        val v = reveal.value
                        alpha = v
                        if (metrics.isPortraitPhone) {
                            translationY = 18.dp.toPx() * (1f - v)
                        } else {
                            translationX = 18.dp.toPx() * (1f - v)
                        }
                    }
                    .playbackDrawerContainer(metrics, palette, tier)
                    .focusGroup()
                    .onPreviewKeyEvent { event ->
                        if (event.key == Key.Menu) {
                            val code = event.nativeKeyEvent.keyCode
                            if (event.type == KeyEventType.KeyDown) {
                                if (event.nativeKeyEvent.repeatCount == 0) menuKeyDown = code
                            } else if (event.type == KeyEventType.KeyUp) {
                                val held = menuKeyDown == code
                                menuKeyDown = -1
                                if (held && !event.nativeKeyEvent.isCanceled) currentClose()
                            }
                            true
                        } else {
                            false
                        }
                    },
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            "其他音源",
                            color = c.foreground,
                            fontSize = if (metrics.compact) 18.sp else 20.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.3).sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val baseMeta = listOf(original.title, original.artist)
                            .filter { it.isNotBlank() }
                            .joinToString(" · ")
                        val statusSuffix = when {
                            loading -> "查找中 $complete/${sources.size}"
                            failed > 0 && hasAnyOption -> "$failed 个未返回"
                            else -> ""
                        }
                        val headerMeta = listOf(baseMeta, statusSuffix)
                            .filter { it.isNotBlank() }
                            .joinToString(" · ")
                        if (headerMeta.isNotBlank()) {
                            Text(
                                headerMeta,
                                color = if (loading) c.accent.copy(alpha = .88f) else c.muted,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    PlaybackDrawerCloseButton(
                        description = "关闭",
                        onClick = closeDialog,
                        modifier = Modifier
                            .focusRequester(closeFocus)
                            .focusProperties {
                                up = FocusRequester.Cancel
                                down = if (firstOptionAnchor.attached) firstOptionAnchor.requester else FocusRequester.Default
                                left = FocusRequester.Cancel
                                right = FocusRequester.Cancel
                            },
                        ultraCompact = metrics.ultraCompact,
                    )
                }
                Spacer(Modifier.height(metrics.headerGap))
                when {
                    hasAnyOption -> {
                        val revealSpec = rememberEdgeBringIntoViewSpec(10.dp)
                        CompositionLocalProvider(
                            LocalBringIntoViewSpec provides revealSpec,
                            LocalFocusRevealInScroll provides true,
                        ) {
                            LazyColumn(
                                Modifier
                                    .weight(1f, fill = false)
                                    .fillMaxWidth()
                                    .viewportScrollFade(listState, topFade = 14.dp, bottomFade = 14.dp),
                                state = listState,
                                verticalArrangement = Arrangement.spacedBy(metrics.rowSpacing),
                                contentPadding = PaddingValues(vertical = 2.dp),
                            ) {
                                if (restoreList.isNotEmpty()) {
                                    alternateSourceGroup(
                                        candidates = restoreList,
                                        heading = "原音源",
                                        startIndex = 0,
                                        firstOptionAnchor = firstOptionAnchor,
                                        closeFocus = closeFocus,
                                        favoriteKeys = favoriteKeys,
                                        activeSourceKey = activeSourceKey,
                                        compact = metrics.compact,
                                        ultraCompact = metrics.ultraCompact,
                                        restoreOriginalRow = true,
                                        onPlay = onPlay,
                                    )
                                }
                                alternateSourceGroup(
                                    candidates = matched,
                                    heading = if (matched.isEmpty()) null else if (keepProgress) {
                                        "相同版本 · 保留进度，播放成功后记住选择"
                                    } else "相同版本 · 播放成功后记住选择",
                                    startIndex = restoreList.size,
                                    firstOptionAnchor = firstOptionAnchor,
                                    closeFocus = closeFocus,
                                    favoriteKeys = favoriteKeys,
                                    activeSourceKey = activeSourceKey,
                                    compact = metrics.compact,
                                    ultraCompact = metrics.ultraCompact,
                                    onPlay = onPlay,
                                )
                                alternateSourceGroup(
                                    candidates = uncertain,
                                    heading = "相似版本 · 从头试听，不改变已记住的音源".takeIf { uncertain.isNotEmpty() },
                                    startIndex = restoreList.size + matched.size,
                                    firstOptionAnchor = firstOptionAnchor,
                                    closeFocus = closeFocus,
                                    favoriteKeys = favoriteKeys,
                                    activeSourceKey = activeSourceKey,
                                    compact = metrics.compact,
                                    ultraCompact = metrics.ultraCompact,
                                    onPlay = onPlay,
                                )
                            }
                        }
                    }
                    loading -> {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.rowBg)
                                .padding(horizontal = 16.dp, vertical = if (metrics.short) 14.dp else 20.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            PrismLoadingSkeleton("正在查找其他音源")
                        }
                    }
                    else -> {
                        val allFailed = failed >= sources.size && sources.isNotEmpty()
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(palette.rowBg)
                                .padding(horizontal = 20.dp, vertical = if (metrics.short) 16.dp else 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                        ) {
                            Glyph(if (allFailed) "alert" else "search", Modifier.size(20.dp), c.muted)
                            Text(
                                if (allFailed) "暂时无法查询其他音源" else "未找到其他可用音源",
                                color = c.foreground,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                when {
                                    allFailed -> "已尝试 ${sources.size} 个音源均未返回"
                                    failed > 0 -> "已查询 ${sources.size} 个音源，$failed 个未响应"
                                    else -> "已查询 ${sources.size} 个音源"
                                },
                                color = c.muted,
                                fontSize = 12.sp,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
private fun LazyListScope.alternateSourceGroup(
    candidates: List<AlternateSong>,
    heading: String?,
    startIndex: Int,
    firstOptionAnchor: FocusAnchor,
    closeFocus: FocusRequester,
    favoriteKeys: Set<String>,
    activeSourceKey: String,
    compact: Boolean,
    ultraCompact: Boolean,
    restoreOriginalRow: Boolean = false,
    onPlay: (AlternateSong) -> Unit,
) {
    if (heading != null) {
        item(key = "heading:$heading") {
            PlaybackDrawerSectionCaption(heading, topPadding = if (startIndex == 0) 0.dp else 4.dp)
        }
    }
    val candidateKeys = uniqueComposeKeys(candidates) { it.song.key }
    itemsIndexed(candidates, key = { index, _ -> "${heading.orEmpty()}:${candidateKeys[index]}" }) { index, candidate ->
        val song = candidate.song
        val position = startIndex + index
        val isCurrent = song.key == activeSourceKey
        val subtitle = if (restoreOriginalRow) {
            song.sourceLabel.ifBlank { "原音源" }
        } else {
            listOfNotNull(song.durationLabel.takeIf { song.durationSeconds > 0 }, song.artist, song.album).filter { it.isNotBlank() }.joinToString(" · ")
        }
        val trailingText = when {
            isCurrent -> "使用中"
            restoreOriginalRow -> "恢复原曲"
            else -> song.sourceLabel
        }
        PlaybackDrawerSongRow(
            song = song,
            current = isCurrent,
            trailingText = trailingText,
            modifier = Modifier
                .then(if (position == 0) Modifier.focusAnchor(firstOptionAnchor) else Modifier)
                .focusProperties {
                    if (position == 0) up = closeFocus
                    left = FocusRequester.Cancel
                    right = FocusRequester.Cancel
                },
            subtitle = subtitle,
            showPlatform = true,
            favorite = song.key in favoriteKeys,
            compact = compact,
            ultraCompact = ultraCompact,
            trailingAccent = isCurrent || restoreOriginalRow,
            trailingCheck = isCurrent,
            onClick = { onPlay(candidate) },
        )
    }
}
