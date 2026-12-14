package tv.prism.ui.discovery

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import org.json.JSONObject
import tv.prism.LoadingStatus
import tv.prism.MainActivity
import tv.prism.TrackMenuTarget
import tv.prism.library.LibraryState
import tv.prism.library.Song
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismViewport
import tv.prism.ui.PrismOverlayState
import tv.prism.ui.PrismShellFocusState
import tv.prism.ui.qualityTagOf
import tv.prism.ui.rememberInTouchMode
import tv.prism.ui.widgets.LocalFocusRevealInScroll
import tv.prism.ui.widgets.LocalMiniPlayerClearance
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismAction
import tv.prism.ui.widgets.Room04EditorialTones
import tv.prism.ui.widgets.VinylChartPoster
import tv.prism.ui.widgets.auraFocus
import tv.prism.ui.widgets.focusAnchor
import tv.prism.ui.widgets.keepFocusVisible
import tv.prism.ui.widgets.rememberEdgeBringIntoViewSpec
import tv.prism.ui.widgets.rememberVisualHoverActive
import tv.prism.ui.widgets.requestAfterScroll
import tv.prism.ui.widgets.tvClickable
import tv.prism.ui.widgets.uniqueComposeKeys
import tv.prism.ui.widgets.viewportScrollFade

internal fun inlineChartPreviewLines(chart: JSONObject): List<String> {
    val array = chart.optJSONArray("top3")
        ?: chart.optJSONArray("musicList")
        ?: chart.optJSONArray("tracks")
        ?: return emptyList()
    val lines = ArrayList<String>(3)
    for (i in 0 until minOf(array.length(), 3)) {
        val obj = array.optJSONObject(i)
        if (obj != null) {
            val title = obj.optString("title").ifBlank { obj.optString("name") }.trim()
            val artist = obj.optString("artist").ifBlank { obj.optString("singer") }.trim()
            if (title.isNotEmpty()) {
                val suffix = if (artist.isNotEmpty()) " · $artist" else ""
                lines.add("${lines.size + 1}  $title$suffix")
            }
        } else {
            val raw = array.optString(i).trim()
            if (raw.isNotEmpty()) {
                lines.add("${lines.size + 1}  $raw")
            }
        }
    }
    return lines
}

internal fun chartSubtitleOf(chart: JSONObject): String {
    val title = chart.optString("title").trim()
    for (key in listOf("updateFrequency", "period", "updateTip", "description")) {
        val value = chart.optString(key).replace('\n', ' ').replace(Regex("\\s+"), " ").trim()
        if (value.isNotEmpty() && !value.equals(title, ignoreCase = true)) {
            return value
        }
    }
    return ""
}

private val INLINE_RANK_PREFIX_RE = Regex("^\\d+\\s+")

/**
 * Room-04 two-column chart card:
 * - Left (40% / 44% in pure mode): Wave 1's [VinylChartPoster] (cover photo or colored tonal plate + italic serif rank + vinyl disc)
 * - Right: Top 3 track previews with italic serif accent rank numbers `01/02/03` on quiet `c.lift` fill.
 */
@Composable
internal fun PrismChartCard(
    title: String,
    artwork: String,
    preview: List<Song>,
    modifier: Modifier = Modifier,
    groupTitle: String = "",
    subtitle: String = "",
    inlinePreview: List<String> = emptyList(),
    compact: Boolean = false,
    rankNumber: Int = 1,
    pureMode: Boolean = false,
    onLongPress: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val c = LocalPrismColors.current
    val viewport = LocalPrismViewport.current
    val short = viewport.isShortHeight
    val shape = RoundedCornerShape(14.dp)
    val interaction = remember { MutableInteractionSource() }
    val rawHovered by interaction.collectIsHoveredAsState()
    val hovered = rememberVisualHoverActive(rawHovered)

    val trackTitles = remember(preview, inlinePreview) {
        if (preview.isNotEmpty()) {
            preview.take(3).map { it.title }
        } else {
            inlinePreview.take(3).map { it.replace(INLINE_RANK_PREFIX_RE, "").trim() }.filter { it.isNotEmpty() }
        }
    }
    val toneColor = remember(rankNumber, title) {
        val idx = ((rankNumber - 1) % Room04EditorialTones.size + Room04EditorialTones.size) % Room04EditorialTones.size
        Room04EditorialTones[idx]
    }
    val rankLabel = remember(rankNumber) { "%02d".format(rankNumber.coerceAtLeast(1)) }
    val cardHeight = when {
        pureMode && short -> 124.dp
        pureMode -> 156.dp
        short -> 108.dp
        compact -> 114.dp
        else -> 130.dp
    }
    val posterFraction = if (pureMode) 0.44f else 0.40f

    Row(
        modifier
            .height(cardHeight)
            .hoverable(interaction)
            .auraFocus(shape, scale = 1.015f)
            .clip(shape)
            .background(if (hovered) c.accent.copy(alpha = 0.08f) else c.lift)
            .tvClickable(onClick = onClick, onLongPress = onLongPress, role = Role.Button),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VinylChartPoster(
            rankLabel = rankLabel,
            title = title,
            artwork = artwork,
            toneColor = toneColor,
            modifier = Modifier
                .fillMaxWidth(posterFraction)
                .fillMaxHeight(),
        )
        Column(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .padding(
                    horizontal = if (viewport.isCompactBody) 12.dp else 18.dp,
                    vertical = if (short) 10.dp else 14.dp,
                ),
            verticalArrangement = Arrangement.Center,
        ) {
            if (trackTitles.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(if (pureMode && !short) 10.dp else 7.dp)) {
                    trackTitles.forEachIndexed { idx, trackName ->
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "0${idx + 1}",
                                color = c.accent.copy(alpha = if (idx == 0) 1f else 0.68f),
                                fontSize = if (pureMode && idx == 0) 14.5.sp else 13.5.sp,
                                fontFamily = FontFamily.Serif,
                                fontStyle = FontStyle.Italic,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                            )
                            Text(
                                text = trackName,
                                color = if (idx == 0) c.foreground else c.foreground.copy(alpha = 0.86f),
                                fontSize = if (pureMode && idx == 0) 14.5.sp else 13.sp,
                                fontWeight = if (idx == 0) FontWeight.Medium else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            } else {
                val eyebrow = groupTitle.trim().takeIf { it.isNotEmpty() && !it.equals(title.trim(), ignoreCase = true) } ?: "音乐榜单"
                Text(
                    text = eyebrow,
                    color = c.accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = subtitle.ifBlank { "点击查看完整榜单曲目" },
                    color = c.muted,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun ColumnScope.ChartDetailView(
    selectedChart: JSONObject,
    libraryState: LibraryState,
    mvCapableIds: Set<String>,
    headUp: Modifier,
    navTabFocus: FocusRequester,
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    onCloseChartDetail: () -> Unit,
) {
    val c = LocalPrismColors.current
    val activity = LocalContext.current as MainActivity
    val isTv = LocalDeviceProfile.current.isTv
    val viewport = LocalPrismViewport.current
    val session = activity.discoverySession
    val chartSongs = session.chartSongs
    val inTouchMode = rememberInTouchMode()
    var appendFrom by remember(selectedChart) { mutableIntStateOf(-1) }

    val info = session.chartInfo ?: selectedChart
    val chartTitle = info.optString("title").ifBlank { "榜单" }
    val chartArtwork = info.optString("coverImg").ifBlank { info.optString("artwork") }
    val chartSub = chartSubtitleOf(info)
    val chartMeta = buildList {
        add("音乐榜单")
        if (chartSub.isNotBlank()) add(chartSub)
        if (chartSongs.isNotEmpty()) add("${chartSongs.size} 首")
    }.joinToString(" · ")
    val compact = viewport.isCompactBody || viewport.isShortHeight

    DetailFloatingTopBar(
        onBack = onCloseChartDetail,
        showNowPlaying = activity.queue.isNotEmpty(),
        onOpenPlayer = {
            overlays.playerOrigin = activity.page to shellFocus.detailHeaderFocus.requester
            activity.playerOpen = true
        },
        showBackOnTv = false,
        upFocus = navTabFocus,
    )

    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = if (compact) 4.dp else 8.dp, bottom = if (compact) 12.dp else 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 14.dp else 22.dp),
    ) {
        if (!viewport.isUltraTightBody) {
            VinylChartPoster(
                rankLabel = "01",
                title = chartTitle,
                artwork = chartArtwork,
                toneColor = Room04EditorialTones[0],
                modifier = Modifier
                    .width(if (compact) 104.dp else 148.dp)
                    .height(if (compact) 76.dp else 104.dp)
                    .clip(RoundedCornerShape(12.dp)),
            )
        }
        Column(
            Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 6.dp),
        ) {
            Text(
                text = chartMeta,
                color = c.muted,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = chartTitle,
                color = c.foreground,
                fontSize = if (compact) 22.sp else 30.sp,
                lineHeight = if (compact) 28.sp else 36.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (chartSongs.isNotEmpty() || !isTv) {
                Spacer(Modifier.height(2.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    if (chartSongs.isNotEmpty()) {
                        DetailPrimaryPlayButton(
                            label = "播放全部",
                            onClick = { activity.playCollection(chartSongs) },
                            modifier = Modifier.focusAnchor(shellFocus.detailHeaderFocus).then(headUp),
                            compact = compact,
                        )
                        DetailCircleIconAction(
                            icon = "shuffle",
                            description = "随机播放",
                            onClick = { activity.playCollection(chartSongs, shuffle = true) },
                            modifier = headUp,
                            compact = compact,
                        )
                    }
                }
            }
        }
    }

    Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))

    if (!session.chartHasEntry && appendFrom < 0) {
        Box(
            Modifier
                .size(0.dp)
                .focusAnchor(shellFocus.detailLoadingFocus)
                .focusProperties { up = navTabFocus }
                .focusable(),
        )
        Box(Modifier.padding(top = 16.dp)) {
            LoadingStatus(session.chartDetailStatus, 13)
        }
    } else {
        val chartFavoriteKeys = remember(libraryState.favorites) {
            libraryState.favorites.mapTo(HashSet()) { it.key }
        }
        val showChartDuration = remember(viewport.isCompactBody, chartSongs) {
            !viewport.isCompactBody && chartSongs.any { it.durationSeconds > 0 }
        }
        val chartSongKeys = remember(chartSongs) { uniqueComposeKeys(chartSongs) { it.key } }
        fun rowRequester(index: Int, key: String) = if (index == 0) shellFocus.discoverEntryFocus.requester
        else shellFocus.trackFocus(key)
        LaunchedEffect(appendFrom, session.chartDetailLoading) {
            if (appendFrom < 0 || session.chartDetailLoading) return@LaunchedEffect
            if (!inTouchMode && !activity.playerOpen && (chartSongs.size > appendFrom || !session.chartMore)) {
                val target = minOf(appendFrom, chartSongs.lastIndex)
                withFrameNanos { }
                if (target >= 0) rowRequester(target, chartSongKeys[target]).requestAfterScroll {
                    shellFocus.chartSongListState.scrollToItem(target)
                } else runCatching { navTabFocus.requestFocus() }
            }
            appendFrom = -1
        }
        val revealSpec = rememberEdgeBringIntoViewSpec(12.dp)
        CompositionLocalProvider(
            LocalBringIntoViewSpec provides revealSpec,
            LocalFocusRevealInScroll provides true,
        ) {
            LazyColumn(
                state = shellFocus.chartSongListState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .viewportScrollFade(shellFocus.chartSongListState),
                contentPadding = PaddingValues(top = 6.dp, bottom = maxOf(20.dp, LocalMiniPlayerClearance.current)),
            ) {
                itemsIndexed(
                    chartSongs,
                    key = { index, song -> chartSongKeys.getOrNull(index) ?: "${song.key}#$index" },
                ) { index, song ->
                    val rowKey = chartSongKeys.getOrNull(index) ?: "${song.key}#$index"
                    val rowFocus = rowRequester(index, rowKey)
                    shellFocus.detailCardFocus["song:$rowKey"] = rowFocus
                    DetailEditorialTrackRow(
                        song = song,
                        index = index,
                        onClick = { activity.playSingle(song) },
                        modifier = if (index == 0) {
                            Modifier.focusAnchor(shellFocus.discoverEntryFocus).focusProperties {
                                if (shellFocus.detailHeaderFocus.attached) up = shellFocus.detailHeaderFocus.requester
                            }
                        } else {
                            Modifier.focusRequester(rowFocus)
                        },
                        current = activity.queue.getOrNull(activity.queueIndex)?.key == song.key,
                        showCover = true,
                        showArtist = true,
                        showDuration = showChartDuration,
                        showDivider = index < chartSongs.lastIndex,
                        favorite = song.key in chartFavoriteKeys,
                        qualityTag = qualityTagOf(song),
                        showMv = song.pluginId in mvCapableIds,
                        onFocus = { shellFocus.detailFocusMemory.value = rowFocus to index },
                        onMore = { overlays.trackMenu = TrackMenuTarget(song, originFocus = "song:$rowKey") },
                    )
                }
                if (session.chartMore || appendFrom >= 0) {
                    item(key = "chart-more") {
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            if (session.chartDetailStatus.isNotBlank() && !session.chartDetailLoading) {
                                LoadingStatus(session.chartDetailStatus, 13)
                            }
                            PrismAction(
                                if (session.chartDetailLoading) "正在加载…" else "加载更多",
                                {
                                    if (session.chartMore && !session.chartDetailLoading) {
                                        if (!inTouchMode) appendFrom = chartSongs.size
                                        session.loadChartPage()
                                    }
                                },
                                Modifier.keepFocusVisible()
                                    .then(if (chartSongs.isEmpty()) Modifier.focusAnchor(shellFocus.discoverEntryFocus).then(headUp) else Modifier)
                                    .onFocusChanged {
                                        if (!it.isFocused && session.chartDetailLoading) appendFrom = -1
                                    },
                                compact = compact,
                            )
                        }
                    }
                }
            }
        }
    }
}
