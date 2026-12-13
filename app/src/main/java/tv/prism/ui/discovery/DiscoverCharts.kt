package tv.prism.ui.discovery

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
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
import tv.prism.ui.widgets.*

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
    onLongPress: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val c = LocalPrismColors.current
    val tier = LocalAuraVisualTier.current
    val eyebrow = remember(groupTitle, title) {
        val clean = groupTitle.trim()
        if (clean.isNotEmpty() && !clean.equals(title.trim(), ignoreCase = true)) clean else "榜单"
    }
    val trackLines = remember(preview, inlinePreview) {
        if (preview.isNotEmpty()) {
            preview.take(3).mapIndexed { index, song ->
                val artist = song.artist.trim()
                if (artist.isNotEmpty()) "${index + 1}  ${song.title} · $artist"
                else "${index + 1}  ${song.title}"
            }
        } else {
            inlinePreview.take(3)
        }
    }

    Row(
        modifier
            .height(if (compact) 80.dp else 132.dp)
            .auraFocus(PrismCardShape)
            .prismOpticalSurface(PrismCardShape, c, tier)
            .tvClickable(onClick, onLongPress, role = Role.Button)
            .padding(horizontal = 12.dp, vertical = if (compact) 10.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (compact) {
            MusicCollageArtwork(
                title = title,
                explicitArtwork = artwork,
                songs = preview,
                modifier = Modifier.size(54.dp).clip(RoundedCornerShape(10.dp)),
                sampleSize = 192,
                tileSampleSize = 128,
            )
            Spacer(Modifier.width(12.dp))
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    eyebrow,
                    color = c.accent,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    title,
                    color = c.foreground,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle.isNotEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        subtitle,
                        color = c.muted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Glyph("chevR", Modifier.size(14.dp), c.muted)
        } else {
            MusicCollageArtwork(
                title = title,
                explicitArtwork = artwork,
                songs = preview,
                modifier = Modifier.size(76.dp).clip(RoundedCornerShape(10.dp)),
                sampleSize = 192,
                tileSampleSize = 128,
            )
            Spacer(Modifier.width(14.dp))
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    eyebrow,
                    color = c.accent,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    title,
                    color = c.foreground,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (trackLines.isNotEmpty()) {
                    Spacer(Modifier.height(5.dp))
                    trackLines.forEach { line ->
                        Text(
                            line,
                            color = c.muted,
                            fontSize = 10.sp,
                            lineHeight = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else if (subtitle.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        subtitle,
                        color = c.muted,
                        fontSize = 11.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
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
    PrismPageHead((session.chartInfo ?: selectedChart).optString("title").ifBlank { "榜单" }) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (chartSongs.isNotEmpty()) {
                PrismAction(
                    "播放全部",
                    { activity.playCollection(chartSongs) },
                    Modifier.focusAnchor(shellFocus.detailHeaderFocus).then(headUp),
                    primary = true,
                    icon = "play",
                )
                PrismAction(
                    "随机播放",
                    { activity.playCollection(chartSongs, shuffle = true) },
                    headUp,
                    icon = "shuffle",
                )
            }
            if (!isTv) {
                PrismAction(
                    "返回",
                    onCloseChartDetail,
                    headUp,
                    icon = "back",
                )
            }
        }
    }
    if (!session.chartHasEntry && appendFrom < 0) {
        Box(
            Modifier.size(0.dp)
                .focusAnchor(shellFocus.detailLoadingFocus)
                .focusProperties { up = navTabFocus }
                .focusable(),
        )
        LoadingStatus(session.chartDetailStatus, 13)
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
                // On an empty first batch the footer hands its entry anchor to the first song.
                val target = minOf(appendFrom, chartSongs.lastIndex)
                withFrameNanos { }
                if (target >= 0) rowRequester(target, chartSongKeys[target]).requestAfterScroll {
                    shellFocus.chartSongListState.scrollToItem(target)
                } else runCatching { navTabFocus.requestFocus() }
            }
            appendFrom = -1
        }
        val revealSpec = rememberEdgeBringIntoViewSpec(12.dp)
        if (chartSongs.isNotEmpty() && !viewport.isShortHeight && !viewport.isCompactBody) {
            PrismTrackHeader(showDuration = showChartDuration)
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.line.copy(alpha = .5f)))
        }
        CompositionLocalProvider(
            LocalBringIntoViewSpec provides revealSpec,
            LocalFocusRevealInScroll provides true,
        ) {
            LazyColumn(
                state = shellFocus.chartSongListState,
                modifier = Modifier.weight(1f).viewportScrollFade(shellFocus.chartSongListState),
                contentPadding = PaddingValues(top = 6.dp, bottom = maxOf(14.dp, LocalMiniPlayerClearance.current)),
            ) {
                itemsIndexed(chartSongs, key = { index, song -> chartSongKeys.getOrNull(index) ?: "${song.key}#$index" }) { index, song ->
                    val rowKey = chartSongKeys.getOrNull(index) ?: "${song.key}#$index"
                    val rowFocus = rowRequester(index, rowKey)
                    shellFocus.detailCardFocus["song:$rowKey"] = rowFocus
                    PrismTrackRow(
                        song,
                        index,
                        { activity.playSingle(song) },
                        modifier = if (index == 0) {
                            Modifier.focusAnchor(shellFocus.discoverEntryFocus).focusProperties {
                                if (shellFocus.detailHeaderFocus.attached) up = shellFocus.detailHeaderFocus.requester
                            }
                        } else {
                            Modifier.focusRequester(rowFocus)
                        },
                        current = activity.queue.getOrNull(activity.queueIndex)?.key == song.key,
                        qualityTag = qualityTagOf(song),
                        showMv = song.pluginId in mvCapableIds,
                        favorite = song.key in chartFavoriteKeys,
                        showDuration = showChartDuration,
                        onFocus = { shellFocus.detailFocusMemory.value = rowFocus to index },
                        onLongPress = { overlays.trackMenu = TrackMenuTarget(song, originFocus = "song:$rowKey") },
                    )
                }
                if (session.chartMore || appendFrom >= 0) {
                    item(key = "chart-more") {
                        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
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
                            )
                        }
                    }
                }
            }
        }
    }
}
