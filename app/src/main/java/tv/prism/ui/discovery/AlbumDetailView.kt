package tv.prism.ui.discovery

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import org.json.JSONObject
import tv.prism.LoadingStatus
import tv.prism.MainActivity
import tv.prism.playback.collectionSummary
import tv.prism.TrackMenuTarget
import tv.prism.playBrowseCollectionAndFill
import tv.prism.library.Song
import tv.prism.sources.Plugin
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.PrismOverlayState
import tv.prism.ui.PrismShellChromeMode
import tv.prism.ui.PrismShellFocusState
import tv.prism.ui.openSubjectFromShell
import tv.prism.ui.qualityTagOf
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.AuraVisualTier
import tv.prism.ui.widgets.BalancedHeadlineText
import tv.prism.ui.widgets.LocalAuraMotion
import tv.prism.ui.widgets.LocalAuraVisualTier
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalMiniPlayerClearance
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.PrismConfirmDialog
import tv.prism.ui.widgets.PrismDisplayFont
import tv.prism.ui.widgets.PrismLink
import tv.prism.ui.widgets.RestoreFocusAfterDialog
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.headlineVisualUnits
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.resolveCollectionArtworks
import tv.prism.ui.widgets.resolveEditorialTone
import tv.prism.ui.widgets.revealTopOnFocus
import tv.prism.ui.widgets.viewportScrollFade

/**
 * Room 06.3 book-spine Album & Sheet Detail view (`.albumSpread` & `.recCompact`):
 * - Wide/TV: Left ~37% square sleeve (max `320.dp`; single cover for albums, 2x2 `.mosaic` for
 *   coverless playlists with >= 4 distinct tracks), 6% book-spine gutter, right single scrolling
 *   column with `.release` heading + divider flowing directly into clean track rows.
 * - Albums render clean spine tracks (`01` + title + playing EQ + tabular duration, never repeating
 *   cover or artist); Sheets/Playlists keep small thumbnails and artist names.
 * - Narrow/Short: `.recCompact` compact horizontal cover + heading above the full-width track list.
 * - Un-favoriting a saved album opens a destructive confirmation dialog defaulting focus to Cancel (AGENTS.md §2.3).
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun MainActivity.AlbumOrSheetDetailView(
    isAlbum: Boolean,
    item: JSONObject,
    plugin: Plugin?,
    sourceName: String,
    artwork: String,
    meta: String,
    description: String = "",
    artistName: String,
    saved: Boolean,
    songs: List<Song>,
    songKeys: List<String>,
    favoriteKeys: Set<String>,
    mvCapableIds: Set<String>,
    navTabFocus: FocusRequester,
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    showBrowseMore: Boolean,
    onBrowseMoreFocusChanged: (Boolean) -> Unit,
    onRequestLoadMoreSongs: () -> Unit,
    onFocusLastSong: () -> Unit,
    onResetDiscoveryRoot: () -> Unit,
    pickerFocus: FocusRequester,
    onPlayAll: (Boolean) -> Unit = { shuffle -> playCollection(songs.toList(), shuffle = shuffle) },
    onAddToPlaylist: () -> Unit,
    modifier: Modifier = Modifier,
    publishDate: String = "",
    originLabel: String = "",
    onSearchFallback: (() -> Unit)? = null,
) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val motion = LocalAuraMotion.current
    val viewport = LocalPrismViewport.current
    val listScope = rememberCoroutineScope()
    val hasDock = viewport.shellChromeMode == PrismShellChromeMode.HandsetBottomDock
    val inTouchMode = rememberInTouchMode()
    val stacked = viewport.isCompactBody || viewport.isPortrait
    val short = viewport.isShortHeight
    val compactLayout = stacked || short
    val compactActions = compactLayout || viewport.isCompactDetailActions
    val showDuration = songs.any { it.hasDurationLabel }
    val bottomPad = maxOf(22.dp, LocalMiniPlayerClearance.current)
    val accentHue = remember(browseTitle, c) { resolveEditorialTone(browseTitle, c) }
    val fromPlayer = browseStack.any { it.playerOpen }

    val resolvedOriginLabel = originLabel.ifBlank {
        when {
            isAlbum -> "专辑"
            sourceName.isNotBlank() -> sourceName
            else -> "歌单"
        }
    }

    DisposableEffect(browseGeneration, browsePluginId, resolvedOriginLabel) {
        BrowseDetailTopBarState.originLabel = resolvedOriginLabel
        BrowseDetailTopBarState.subViewBackHandler = null
        BrowseDetailTopBarState.rightDownHandler = null
        onDispose {
            BrowseDetailTopBarState.originLabel = ""
            BrowseDetailTopBarState.subViewBackHandler = null
            BrowseDetailTopBarState.rightDownHandler = null
        }
    }

    val favoriteFocus = remember(browseGeneration, browsePluginId) { FocusRequester() }
    val artistLinkFocus = remember(browseGeneration, browsePluginId) { FocusRequester() }
    val bioFocus = remember(browseGeneration, browsePluginId) { FocusRequester() }
    val hasBio = description.isNotBlank()
    val bioKindLabel = if (isAlbum) "专辑" else "歌单"
    val hasArtistLink = isAlbum && artistName.isNotBlank() && artistName != "未知歌手"
    SideEffect {
        if (hasArtistLink) {
            shellFocus.detailCardFocus["album-artist"] = artistLinkFocus
        }
    }
    var confirmRemoveAlbumOpen by remember(browseGeneration, browsePluginId) { mutableStateOf(false) }

    val browseFailed = !browseLoading && songs.isEmpty() &&
        (browseStatus.contains("失败") || browseStatus.contains("错误") || browseStatus.contains("移除"))
    val browseAppendFailed = !browseLoading && songs.isNotEmpty() &&
        (browseStatus.contains("失败") || browseStatus.contains("错误"))

    RestoreFocusAfterDialog(
        open = confirmRemoveAlbumOpen,
        origin = favoriteFocus,
        fallback = { shellFocus.detailHeaderFocus.requester },
        enabled = !inTouchMode,
    )

    val openArtistFromAlbum: () -> Unit = {
        val sampleSong = songs.firstOrNull { it.artist.isNotBlank() && it.artist != "未知歌手" }
        val directArtistId = browseInfo?.optString("artistId").orEmpty()
            .ifBlank { item.optString("artistId") }
            .trim()
        if (directArtistId.isNotBlank() && plugin != null && plugin.capabilities.artist) {
            val artistJson = JSONObject()
                .put("id", directArtistId)
                .put("title", artistName)
                .put("name", artistName)
                .put("artwork", browseInfo?.optString("artistArtwork").orEmpty().ifBlank { item.optString("artistArtwork") })
            openBrowse(plugin, artistJson, "artist", originFocus = "album-artist")
        } else if (sampleSong != null) {
            openSubjectFromShell(
                shellFocus = shellFocus,
                overlays = overlays,
                song = sampleSong,
                kind = "artist",
                originFocus = "album-artist",
            )
        } else if (plugin != null && artistName.isNotBlank()) {
            val synthetic = Song(
                plugin.id,
                JSONObject()
                    .put("id", "album-artist-$artistName")
                    .put("title", browseTitle)
                    .put("artist", artistName)
                    .put("artwork", artwork),
            )
            openSubjectFromShell(
                shellFocus = shellFocus,
                overlays = overlays,
                song = synthetic,
                kind = "artist",
                originFocus = "album-artist",
            )
        }
    }

    val performSearchFallback: () -> Unit = {
        if (onSearchFallback != null) {
            onSearchFallback()
        } else {
            val query = buildString {
                if (isAlbum && artistName.isNotBlank() && artistName != "未知歌手") {
                    append(artistName).append(' ')
                }
                append(browseTitle.trim())
            }.trim()
            if (query.isNotBlank()) {
                playerOpen = false
                searchViewModel.editDraft(query)
                searchType = "music"
                page = "search"
                if (!busy || searchSession.isRunning) search(query, navigating = true)
            }
        }
    }

    val openPlayerNow: () -> Unit = {
        overlays.playerOrigin = page to shellFocus.detailHeaderFocus.requester
        playerOpen = true
    }

    val sheetArtworks = remember(artwork, songs, isAlbum) {
        if (isAlbum) emptyList() else resolveCollectionArtworks(artwork, songs)
    }

    val sleeveVisual: @Composable (Modifier) -> Unit = { sleeveModifier ->
        if (isAlbum) {
            DetailFitArtwork(
                title = browseTitle,
                artwork = artwork,
                modifier = sleeveModifier.aspectRatio(1f),
                sampleSize = 640,
                cornerRadius = 2.dp,
                contentDescription = "${browseTitle}专辑封面",
            )
        } else {
            DetailMosaicArtwork(
                title = browseTitle,
                artworkUrls = sheetArtworks,
                modifier = sleeveModifier.aspectRatio(1f),
                sampleSize = 640,
                tileSampleSize = 220,
                cornerRadius = 2.dp,
            )
        }
    }

    val reportedTotal = item.optInt("worksNum")
    val partial = browseMore || browsePartial
    val compactSummary = viewport.useCompactCollectionSummary
    val releaseSummaryText = remember(songs, partial, reportedTotal, publishDate, sourceName, isAlbum, compactSummary) {
        buildList {
            if (songs.isNotEmpty()) add(collectionSummary(songs, partial, reportedTotal, compact = compactSummary))
            if (isAlbum && !compactSummary && publishDate.isNotBlank()) add(publishDate)
            if (isAlbum && !compactSummary && sourceName.isNotBlank()) add(sourceName)
        }.joinToString(" · ")
    }

    // Keep the whole action row below the cover when the text column alone is too narrow.
    val stackActions = viewport.isTightBody
    val compactJacketSize = minOf(
        if (short && !stacked) 108.dp else 140.dp,
        (viewport.pageBodyWidth * 0.27f).coerceAtLeast(86.dp),
    )
    val releaseHeadingBlock: @Composable (Boolean) -> Unit = { compact ->
        val actionUpTarget = when {
            hasArtistLink -> artistLinkFocus
            hasBio -> bioFocus
            else -> navTabFocus
        }
        val actionEdge = Modifier.focusProperties {
            up = actionUpTarget
            canFocus = !browseLoading || songs.isNotEmpty()
        }
        val primaryEdge = actionEdge
            .onFocusChanged { shellFocus.detailHeaderFocused = it.isFocused }
            .focusAnchor(shellFocus.detailHeaderFocus)
        val hasPlayAll = songs.isNotEmpty()
        val hasShuffle = songs.size > 1

        val titleUnits = remember(browseTitle) { headlineVisualUnits(browseTitle) }
        val titleSize = when {
            short && !stacked -> if (titleUnits > 28) 18.sp else 20.sp
            compact -> when {
                titleUnits > 38 -> 17.5.sp
                titleUnits > 22 -> 19.sp
                else -> 22.sp
            }
            viewport.isMediumDetailHeader -> when {
                titleUnits > 40 -> 20.sp
                titleUnits > 22 -> 23.sp
                else -> 28.sp
            }
            titleUnits > 56 -> 20.sp
            titleUnits > 38 -> 23.sp
            titleUnits > 22 -> 27.sp
            else -> 35.sp
        }
        val titleLineHeight = when {
            short && !stacked -> if (titleUnits > 28) 23.sp else 25.sp
            compact -> when {
                titleUnits > 38 -> 23.sp
                titleUnits > 22 -> 25.sp
                else -> 28.sp
            }
            viewport.isMediumDetailHeader -> when {
                titleUnits > 40 -> 26.sp
                titleUnits > 22 -> 29.sp
                else -> 35.sp
            }
            titleUnits > 56 -> 26.sp
            titleUnits > 38 -> 29.sp
            titleUnits > 22 -> 34.sp
            else -> 44.sp
        }
        val titleLineUnits = when {
            short && !stacked -> if (titleUnits > 28) 26 else 22
            compact -> when {
                titleUnits > 38 -> 22
                titleUnits > 22 -> 20
                else -> 16
            }
            viewport.isMediumDetailHeader -> when {
                titleUnits > 40 -> 28
                titleUnits > 22 -> 24
                else -> 20
            }
            titleUnits > 56 -> 36
            titleUnits > 38 -> 32
            titleUnits > 22 -> 26
            else -> 22
        }

        val metadata: @Composable () -> Unit = {
            BalancedHeadlineText(
                text = browseTitle,
                color = c.foreground,
                fontFamily = PrismDisplayFont,
                fontSize = titleSize,
                lineHeight = titleLineHeight,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                estimatedUnitsPerLine = titleLineUnits,
            )
            if (hasArtistLink || releaseSummaryText.isNotBlank() || hasBio) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    if (hasArtistLink) {
                        PrismLink(
                            label = artistName,
                            onClick = openArtistFromAlbum,
                            modifier = Modifier
                                .widthIn(max = if (compact) 220.dp else 300.dp)
                                .keepFocusVisible()
                                .focusRequester(artistLinkFocus)
                                .focusProperties {
                                    up = navTabFocus
                                    if (hasBio) right = bioFocus
                                    if (shellFocus.detailHeaderFocus.attached) {
                                        down = shellFocus.detailHeaderFocus.requester
                                    }
                                },
                            trailingIcon = "chevR",
                        )
                    }
                    if (releaseSummaryText.isNotBlank()) {
                        Text(
                            text = releaseSummaryText,
                            color = c.muted,
                            fontSize = if (compact) 12.5.sp else 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (hasBio) {
                        SubjectBioSection(
                            title = browseTitle,
                            kindLabel = bioKindLabel,
                            description = description,
                            bioFocus = bioFocus,
                            short = true,
                            stacked = false,
                            focusModifier = Modifier.focusProperties {
                                up = navTabFocus
                                if (hasArtistLink) left = artistLinkFocus
                                if (shellFocus.detailHeaderFocus.attached) {
                                    down = shellFocus.detailHeaderFocus.requester
                                }
                                canFocus = !browseLoading || songs.isNotEmpty()
                            },
                            enabled = !browseLoading,
                            fallbackFocus = { shellFocus.detailHeaderFocus.requester },
                        )
                    }
                }
            }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .revealTopOnFocus(shellFocus.browseSongListState, enabled = !inTouchMode)
                .focusGroup(),
            verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 6.dp),
        ) {
            if (compact && stackActions) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    sleeveVisual(Modifier.size(compactJacketSize))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) { metadata() }
                }
            } else {
                metadata()
            }
            Spacer(Modifier.height(if (compact) 2.dp else 10.dp))
            val detailCollectionId = "$browseKind:$browsePluginId:${item.optString("id").ifBlank { browseTitle }}"
            val detailResumeIndex = remember(detailCollectionId, songs, collectionProgress.revision) {
                collectionProgress.resolveIndex(detailCollectionId, songs)
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(if (compactActions) 4.dp else 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (hasPlayAll) {
                    if (detailResumeIndex != null) {
                        DetailPrimaryPlayButton(
                            label = "继续播放 · 第 ${detailResumeIndex + 1} 首",
                            onClick = {
                                playBrowseCollectionAndFill(
                                    shuffle = false,
                                    startIndex = detailResumeIndex,
                                    resume = true,
                                    collectionId = detailCollectionId,
                                )
                            },
                            modifier = primaryEdge,
                            compact = compactActions,
                        )
                        PrismAction(
                            label = "从头播放",
                            onClick = {
                                playBrowseCollectionAndFill(
                                    shuffle = false,
                                    startIndex = 0,
                                    collectionId = detailCollectionId,
                                )
                            },
                            modifier = actionEdge,
                            compact = compactActions,
                        )
                    } else {
                        DetailPrimaryPlayButton(
                            label = "播放全部",
                            onClick = {
                                playBrowseCollectionAndFill(
                                    shuffle = false,
                                    startIndex = 0,
                                    collectionId = detailCollectionId,
                                )
                            },
                            modifier = primaryEdge,
                            compact = compactActions,
                        )
                    }
                }
                DetailCircleIconAction(
                    icon = if (saved) "heartFilled" else "heart",
                    description = if (saved) {
                        if (isAlbum) "取消专辑收藏" else "取消收藏"
                    } else {
                        if (isAlbum) "收藏专辑" else "收藏歌单"
                    },
                    onClick = {
                        if (isAlbum && saved) {
                            confirmRemoveAlbumOpen = true
                        } else {
                            toggleSubject(browsePluginId, browseKind, item, sourceName)
                        }
                    },
                    modifier = (if (!hasPlayAll && !browseLoading) primaryEdge else actionEdge)
                        .focusRequester(favoriteFocus),
                    active = saved,
                    compact = compactActions,
                )
                if (hasShuffle) {
                    DetailCircleIconAction(
                        icon = "shuffle",
                        description = "随机播放",
                        onClick = { onPlayAll(true) },
                        modifier = actionEdge,
                        compact = compactActions,
                    )
                }
                if (hasPlayAll) {
                    DetailCircleIconAction(
                        icon = "queueAdd",
                        description = "加入歌单",
                        onClick = onAddToPlaylist,
                        modifier = actionEdge.focusRequester(pickerFocus),
                        compact = compactActions,
                    )
                }
                if (fromPlayer && !hasDock) {
                    DetailCircleIconAction(
                        icon = "compass",
                        description = "发现主页",
                        onClick = onResetDiscoveryRoot,
                        modifier = actionEdge,
                        compact = compactActions,
                    )
                }
            }
        }
    }

    val appendTrackList: LazyListScope.() -> Unit = {
        when {
            browseFailed -> {
                item(key = "album-tracks-retry") {
                    DetailRetryRow(
                        label = "作品加载失败，重试",
                        subtitle = browseStatus,
                        onClick = { loadBrowse(false) },
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
            browseLoading && songs.isEmpty() -> {
                item(key = "album-tracks-loading") {
                    Box(Modifier.padding(vertical = 14.dp)) {
                        LoadingStatus(browseStatus.ifBlank { "正在加载…" }, 13)
                    }
                }
            }
            songs.isEmpty() -> {
                item(key = "album-tracks-empty") {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        horizontalAlignment = Alignment.Start,
                    ) {
                        Text(
                            text = "暂无曲目",
                            color = c.foreground,
                            fontFamily = FontFamily.Serif,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        PrismAction(
                            label = if (isAlbum) "搜索相关歌曲" else "去搜索",
                            onClick = performSearchFallback,
                            modifier = Modifier.keepFocusVisible(),
                            icon = "search",
                            compact = compactActions,
                        )
                    }
                }
            }
            else -> {
                itemsIndexed(
                    songs,
                    key = { index, song -> songKeys.getOrNull(index) ?: "${song.key}#$index" },
                ) { index, song ->
                    val rowKey = songKeys.getOrNull(index) ?: "${song.key}#$index"
                    val rowFocus = shellFocus.trackFocus(rowKey)
                    shellFocus.detailCardFocus["song:$rowKey"] = rowFocus
                    DetailEditorialTrackRow(
                        song = song,
                        index = index,
                        onClick = { playSingle(song) },
                        modifier = Modifier
                            .focusRequester(rowFocus)
                            .then(
                                if (index == 0) {
                                    Modifier.onPreviewKeyEvent { ev ->
                                        if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionUp) {
                                            listScope.launch {
                                                val target = shellFocus.detailHeaderFocus.requester
                                                val focused = target.requestAfterScroll {
                                                    shellFocus.browseSongListState.scrollToItem(0)
                                                }
                                                if (shellFocus.browseSongListState.firstVisibleItemIndex > 0 ||
                                                    shellFocus.browseSongListState.firstVisibleItemScrollOffset > 0
                                                ) {
                                                    if (motion) shellFocus.browseSongListState.animateScrollToItem(0)
                                                    else shellFocus.browseSongListState.scrollToItem(0)
                                                }
                                                if (!focused) {
                                                    runCatching { navTabFocus.requestFocus() }
                                                }
                                            }
                                            true
                                        } else {
                                            false
                                        }
                                    }
                                } else {
                                    Modifier
                                },
                            ),
                        current = queue.getOrNull(queueIndex)?.key == song.key,
                        showCover = !isAlbum,
                        showArtist = !isAlbum,
                        showDuration = showDuration,
                        showDivider = !isAlbum && index < songs.lastIndex,
                        favorite = song.key in favoriteKeys,
                        qualityTag = qualityTagOf(song),
                        showMv = song.pluginId in mvCapableIds,
                        onFocus = {
                            shellFocus.detailFocusMemory.value = rowFocus to index
                            if (index == songs.lastIndex && browseMore && !browseLoading) loadBrowse(true)
                        },
                        onMore = { overlays.trackMenu = TrackMenuTarget(song, originFocus = "song:$rowKey") },
                        dense = !isAlbum,
                        showLongPressHintOnTvFocus = true,
                    )
                }

                if (browseLoading && songs.isNotEmpty()) {
                    item(key = "album-loading-more") {
                        Text(
                            "正在加载更多…",
                            color = c.muted,
                            fontSize = 11.5.sp,
                            modifier = Modifier.padding(top = 10.dp, start = 8.dp),
                        )
                    }
                }
                if (browseAppendFailed) {
                    item(key = "album-append-retry") {
                        DetailRetryRow(
                            label = "加载更多失败，重试",
                            onClick = onRequestLoadMoreSongs,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                } else if (showBrowseMore && browseMore) {
                    item(key = "album-browse-more") {
                        Box(
                            Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            PrismAction(
                                label = if (browseLoading) "正在加载…" else "继续加载歌曲",
                                onClick = onRequestLoadMoreSongs,
                                modifier = Modifier
                                    .keepFocusVisible()
                                    .alpha(if (!browseLoading) 1f else 0.6f)
                                    .onFocusChanged { onBrowseMoreFocusChanged(it.isFocused) }
                                    .onPreviewKeyEvent { event ->
                                        if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp && songs.isNotEmpty()) {
                                            onFocusLastSong()
                                            true
                                        } else {
                                            false
                                        }
                                    }
                                    .focusProperties { if (shellFocus.miniAnchor.attached) down = shellFocus.miniFocus },
                                trailingIcon = if (!browseLoading) "chev" else null,
                                compact = compactActions,
                            )
                        }
                    }
                }
            }
        }
    }

    val edgeReveal = rememberEdgeBringIntoViewSpec(12.dp)
    val glowModifier = if (tier != AuraVisualTier.Lite) {
        Modifier.drawBehind {
            drawRect(
                Brush.radialGradient(
                    0f to accentHue.copy(alpha = if (c.isLight) 0.08f else 0.16f),
                    0.70f to Color.Transparent,
                    center = Offset(size.width * 0.18f, size.height * 0.28f),
                    radius = size.maxDimension * 0.58f,
                ),
            )
        }
    } else {
        Modifier
    }

    Box(modifier.fillMaxSize().then(glowModifier)) {
        if (browseLoading && songs.isEmpty()) {
            Box(
                Modifier
                    .size(0.dp)
                    .focusAnchor(shellFocus.detailLoadingFocus)
                    .focusProperties { up = navTabFocus }
                    .focusable(),
            )
        }

        if (compactLayout) {
            Column(Modifier.fillMaxSize()) {
                if (hasDock) {
                    DetailFloatingTopBar(
                        onBack = ::leaveBrowse,
                        showNowPlaying = false,
                        onOpenPlayer = openPlayerNow,
                        originLabel = resolvedOriginLabel,
                        upFocus = navTabFocus,
                    )
                }
                CompositionLocalProvider(
                    LocalBringIntoViewSpec provides edgeReveal,
                    LocalFocusRevealInScroll provides true,
                ) {
                    LazyColumn(
                        state = shellFocus.browseSongListState,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .viewportScrollFade(shellFocus.browseSongListState),
                        contentPadding = PaddingValues(bottom = bottomPad),
                    ) {
                        item(key = "album-compact-header") {
                            Column(Modifier.fillMaxWidth()) {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(top = 4.dp, bottom = 12.dp),
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (!stackActions) sleeveVisual(Modifier.size(compactJacketSize))
                                    Box(Modifier.weight(1f)) {
                                        releaseHeadingBlock(true)
                                    }
                                }
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 8.dp)
                                        .height(1.dp)
                                        .background(c.line),
                                )
                            }
                        }
                        appendTrackList()
                    }
                }
            }
        } else {
            val jacketSize = minOf(320.dp, (viewport.pageBodyWidth * 0.37f).coerceAtLeast(180.dp))
            val spineGap = (viewport.pageBodyWidth * 0.06f).coerceIn(24.dp, 52.dp)
            Row(Modifier.fillMaxSize()) {
                Box(
                    Modifier
                        .width(jacketSize)
                        .fillMaxHeight()
                        .padding(top = 8.dp),
                    contentAlignment = Alignment.TopStart,
                ) {
                    sleeveVisual(Modifier.fillMaxWidth())
                }
                Spacer(Modifier.width(spineGap))
                CompositionLocalProvider(
                    LocalBringIntoViewSpec provides edgeReveal,
                    LocalFocusRevealInScroll provides true,
                ) {
                    LazyColumn(
                        state = shellFocus.browseSongListState,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .viewportScrollFade(shellFocus.browseSongListState),
                        contentPadding = PaddingValues(
                            top = 4.dp,
                            bottom = bottomPad,
                            end = 6.dp,
                        ),
                    ) {
                        item(key = "album-release-header") {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp),
                            ) {
                                releaseHeadingBlock(false)
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(top = 18.dp, bottom = 10.dp)
                                        .height(1.dp)
                                        .background(c.line),
                                )
                            }
                        }
                        appendTrackList()
                    }
                }
            }
        }
    }

    if (confirmRemoveAlbumOpen) {
        PrismConfirmDialog(
            title = "取消整张专辑收藏？",
            message = browseTitle,
            confirmLabel = "确认取消收藏",
            onDismiss = { confirmRemoveAlbumOpen = false },
            onConfirm = {
                confirmRemoveAlbumOpen = false
                toggleSubject(browsePluginId, browseKind, item, sourceName)
            },
            destructive = true,
        )
    }
}
