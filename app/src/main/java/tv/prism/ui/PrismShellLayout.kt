package tv.prism.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import androidx.tv.material3.Text
import coil.imageLoader
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import tv.prism.MainActivity
import tv.prism.catalog.subjectTitle
import tv.prism.library.MusicPlaylist
import tv.prism.library.SavedSubject
import tv.prism.library.Song
import tv.prism.lyrics.LyricLine
import tv.prism.playback.audioQualityLabel
import tv.prism.sources.*
import tv.prism.ui.widgets.ActiveInputSession
import tv.prism.ui.widgets.FocusAnchor
import tv.prism.ui.widgets.LocalMiniPlayerClearance
import tv.prism.ui.widgets.LocalPlaybackActive
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismBackground
import tv.prism.ui.widgets.StatusOverlay
import tv.prism.ui.widgets.prismSafeDrawingPadding

internal fun shouldCollapseChromeForIme(viewport: PrismViewport): Boolean =
    viewport.shouldCollapseShellChromeForIme ||
        (!viewport.isTv && viewport.availableHeight < 220.dp && ActiveInputSession.isEditing)

@Composable
internal fun MainActivity.PrismShellLayout(
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    pluginsError: String?,
    libraryError: String?,
    visibleLyrics: List<LyricLine>,
    hasSearchResults: Boolean,
    searchSuggestionsVisible: Boolean,
    libraryActiveFeed: AccountFeedRoute?,
    pluginActiveFeed: AccountFeedRoute?,
    configuredId: String?,
    selectedList: String,
    restoreHomeOnDown: Boolean,
    shellPlaybackActive: Boolean,
    pageScope: CoroutineScope,
    entryFocus: (String) -> FocusAnchor?,
    onEnterPage: (String) -> Unit,
    onOpenPhone: (FocusRequester?) -> Unit,
    onResetDiscoveryRoot: () -> Unit,
    onClearAppearanceOrigin: () -> Unit,
    pageContent: @Composable () -> Unit,
) {
    val c = LocalPrismColors.current
    val prismViewport = LocalPrismViewport.current
    val isBottomDock = prismViewport.shellChromeMode == PrismShellChromeMode.HandsetBottomDock
    val shortShell = prismViewport.isShortHeight
    val collapseChromeForIme = shouldCollapseChromeForIme(prismViewport)
    val hideMiniForIme = prismViewport.imeOpen || collapseChromeForIme
    var observedPlugins by remember { mutableStateOf(plugins) }
    if (observedPlugins !== plugins) observedPlugins = plugins
    val pluginsState by observedPlugins.state.collectAsState()
    val hasInstalledSources = pluginsState.plugins.isNotEmpty()
    val hideZeroSourceEmptyMini = page == "home" && !hasInstalledSources && queue.isEmpty()
    val errorMessage = pluginsError ?: libraryError
    val inSubPage = when (page) {
        "discover" -> browseItem != null || discoverySession.chartSelection != null
        "library" -> true
        "plugins" -> configuredId != null || pluginActiveFeed != null
        else -> false
    }

    CompositionLocalProvider(LocalPlaybackActive provides shellPlaybackActive) {
        Box(Modifier.fillMaxSize().focusProperties { canFocus = !playerOpen }) {
            PrismBackground {
                val stageTopPad = when {
                    collapseChromeForIme -> 6.dp
                    !isBottomDock && shortShell -> 8.dp
                    else -> prismViewport.pagePaddingY
                }
                val stageBottomPad = if (isBottomDock) 0.dp else stageTopPad
                val miniPlayerClearance = if (
                    !isBottomDock &&
                    !hideZeroSourceEmptyMini &&
                    queue.isNotEmpty() &&
                    !hideMiniForIme &&
                    !playerOpen &&
                    activeMv == null
                ) {
                    92.dp
                } else {
                    12.dp
                }
                Column(
                    Modifier.fillMaxSize()
                        .prismSafeDrawingPadding(includeIme = true),
                ) {
                    Column(
                        Modifier.weight(1f)
                            .fillMaxWidth()
                            .padding(
                                start = prismViewport.pagePaddingX,
                                end = prismViewport.pagePaddingX,
                                top = stageTopPad,
                                bottom = stageBottomPad,
                            ),
                    ) {
                        if (!collapseChromeForIme) {
                            if (isBottomDock) {
                                if (!inSubPage) {
                                    HandsetPageTitleBar(page = page)
                                }
                            } else {
                                PrismTopBarHost(
                                    shellFocus = shellFocus,
                                    overlays = overlays,
                                    libraryActiveFeed = libraryActiveFeed,
                                    pluginActiveFeed = pluginActiveFeed,
                                    selectedList = selectedList,
                                    searchSuggestionsVisible = searchSuggestionsVisible,
                                    restoreHomeOnDown = restoreHomeOnDown,
                                    pageScope = pageScope,
                                    entryFocus = entryFocus,
                                    onEnterPage = onEnterPage,
                                    onOpenPhone = { onOpenPhone(it) },
                                    onResetDiscoveryRoot = onResetDiscoveryRoot,
                                    onClearAppearanceOrigin = onClearAppearanceOrigin,
                                )
                                Spacer(
                                    Modifier.height(
                                        when {
                                            shortShell -> 8.dp
                                            prismViewport.windowWidth < 440.dp -> 12.dp
                                            else -> 18.dp
                                        },
                                    ),
                                )
                            }
                            if (errorMessage != null) {
                                Text(
                                    errorMessage,
                                    fontSize = 12.sp,
                                    color = c.danger,
                                    modifier = Modifier.padding(bottom = 8.dp),
                                    maxLines = 2,
                                )
                            }
                        }
                        CompositionLocalProvider(LocalMiniPlayerClearance provides miniPlayerClearance) {
                            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                                pageContent()
                            }
                        }
                        if (!isBottomDock && !hideMiniForIme && !hideZeroSourceEmptyMini) {
                            PrismMiniPlayerHost(
                                shellFocus = shellFocus,
                                overlays = overlays,
                                visibleLyrics = visibleLyrics,
                                hasSearchResults = hasSearchResults,
                                searchSuggestionsVisible = searchSuggestionsVisible,
                                libraryActiveFeed = libraryActiveFeed,
                                pluginActiveFeed = pluginActiveFeed,
                                selectedList = selectedList,
                                pageScope = pageScope,
                                entryFocus = entryFocus,
                                onEnterPage = onEnterPage,
                            )
                        }
                    }
                    if (isBottomDock && !hideMiniForIme && !playerOpen && activeMv == null) {
                        if (!hideZeroSourceEmptyMini) {
                            val miniSong = queue.getOrNull(queueIndex)
                            val miniTier = playingQuality.ifBlank { tierFor(miniSong) }
                            val miniQualityBadge = if (miniSong != null && miniSong.pluginId != "local") {
                                audioQualityLabel(miniTier)
                            } else {
                                ""
                            }
                            val currentNavRequester = shellFocus.navTabs.firstOrNull { it.first == page }?.second
                            HandsetDockedMiniPlayer(
                                song = miniSong,
                                playing = (if (resolving?.isActive == true) effectivePlayIntent() else playing) &&
                                    !playerOpen && activeMv == null,
                                qualityBadge = miniQualityBadge,
                                playbackMessage = playbackPhase.takeIf { it.holdControls }?.message.orEmpty(),
                                positionMs = { positionMs },
                                durationMs = { durationMs },
                                lyrics = visibleLyrics,
                                lyricPosition = { positionMs - lyricCalibrationMs },
                                showLyric = showMiniLyrics,
                                openFocus = shellFocus.miniFocus,
                                navRequester = currentNavRequester,
                                onOpen = {
                                    if (miniSong == null) {
                                        onEnterPage("search")
                                    } else {
                                        overlays.playerOrigin = page to shellFocus.miniFocus
                                        playerMenuRestoreRow = null
                                        playerOpen = true
                                    }
                                },
                                onTogglePlay = { togglePlayback() },
                                onOpenQueue = { queueOpen = true },
                            )
                        }
                        HandsetBottomNavBar(
                            currentPage = page,
                            navTabs = shellFocus.navTabs,
                            miniFocus = if (hideZeroSourceEmptyMini) null else shellFocus.miniFocus,
                            onSelectPage = onEnterPage,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun BoxScope.PrismShellStatusOverlay(
    activity: MainActivity,
    overlays: PrismOverlayState,
) {
    val prismViewport = LocalPrismViewport.current
    val isBottomDock = prismViewport.shellChromeMode == PrismShellChromeMode.HandsetBottomDock
    val collapseChromeForIme = shouldCollapseChromeForIme(prismViewport)
    val bottomDockVisible = isBottomDock &&
        !prismViewport.imeOpen &&
        !collapseChromeForIme &&
        !activity.playerOpen &&
        activity.activeMv == null
    StatusOverlay(
        status = { activity.status },
        keepVisible = { !activity.playerOpen && activity.page == "search" && activity.searchBusy },
        token = { activity.statusToken },
        suppressed = {
            activity.playerScreenOff || overlays.contentMenuOpen ||
                (!activity.playerOpen && activity.page == "search" && (
                    activity.status.startsWith("找到 ") ||
                        activity.status.startsWith("已查询 ") ||
                        activity.status.startsWith("正在搜索")
                    ))
        },
        endPadding = when {
            activity.queueOpen && prismViewport.canDockSideSheet -> 484.dp
            isBottomDock -> 16.dp
            else -> 32.dp
        },
        bottomPadding = when {
            activity.playerOpen -> 136.dp
            bottomDockVisible -> 136.dp
            else -> 26.dp
        },
    )
}

@OptIn(coil.annotation.ExperimentalCoilApi::class)
internal fun MainActivity.clearPrismShellCache(
    clearingCache: Boolean,
    chartSource: Plugin?,
    onClearingChanged: (Boolean) -> Unit,
) {
    if (clearingCache) return
    lifecycleScope.launch {
        onClearingChanged(true)
        try {
            withContext(Dispatchers.IO) {
                val images = imageLoader.diskCache
                val preserved = setOfNotNull(
                    images?.directory?.toFile(),
                    File(cacheDir, "app-updates"),
                )
                cacheDir.listFiles()?.forEach { entry ->
                    if (entry !in preserved) entry.deleteRecursively()
                }
                images?.clear()
            }
            getSharedPreferences("discovery", Context.MODE_PRIVATE).edit().clear().apply()
            hotSearchCache.clear()
            discoverySession.invalidateChartCache()
            plugins.clearAllAccountFeeds(preserveAuthSession = true)
            status = "缓存已清理"
            chartSource?.let { discoverySession.loadCharts(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            status = "清理缓存失败：${e.message ?: "未知错误"}"
        } finally {
            onClearingChanged(false)
        }
    }
}

private fun MainActivity.searchSubjectFromShell(
    overlays: PrismOverlayState,
    name: String,
    kind: String,
    song: Song,
    playerMenuRow: String?,
) {
    if (playerOpen) {
        val originPage = page
        val originBrowse = captureBrowse()
        val originStack = browseStack.toList()
        overlays.returnFromPlayerSearch = {
            browseStack.clear()
            browseStack.addAll(originStack)
            browseItem = null
            originBrowse?.let(::restoreBrowse)
            playerMenuRestoreRow = playerMenuRow
            page = originPage
            playerOpen = true
        }
    }
    playerOpen = false
    val albumCapable = plugins.state.value.plugins.any { it.enabled && supportsSubjectSearch(it, "album") }
    val query = if (kind == "album" && song.artist.isNotBlank() && song.artist != "未知歌手") {
        "${song.artist} $name"
    } else {
        name
    }
    searchViewModel.editDraft(query)
    searchType = if (kind == "album" && !albumCapable) "music" else kind
    page = "search"
    if (!busy || searchSession.isRunning) search(query, navigating = true)
}

internal fun MainActivity.openSubjectFromShell(
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    song: Song,
    kind: String,
    originFocus: String = "",
    menu: Boolean = false,
    playerMenuRow: String? = null,
) {
    subjectJob?.cancel()
    overlays.resolvingSubject = ""
    queueOpen = false
    val label = if (kind == "artist") "歌手" else "专辑"
    val name = (if (kind == "artist") song.artist else song.album).trim()
    if (name.isBlank() || name == "未知歌手") {
        status = "这首歌没有${label}信息"
        return
    }
    if (playerOpen) overlays.suppressMiniReturn = true
    val plugin = plugins.state.value.plugins.firstOrNull { it.id == song.pluginId && it.enabled }
    if (plugin == null) {
        searchSubjectFromShell(overlays, name, kind, song, playerMenuRow)
        return
    }
    fun acceptSubject(item: JSONObject) {
        if (menu) {
            overlays.menuReturnFocus = shellFocus.detailFocus(originFocus)
            overlays.subjectMenu = SavedSubject(plugin.id, kind, item, plugin.displayName)
        } else {
            openBrowse(plugin, item, kind, originFocus, playerMenuRow)
        }
    }
    val directId = (if (kind == "artist") song.data.optString("artistId") else song.data.optString("albumId")).trim()
    if (directId.isNotBlank()) {
        val subject = JSONObject()
            .put("id", directId)
            .put("title", name)
            .put("name", name)
            .put("artist", song.artist)
            .put("artwork", if (kind == "artist") song.data.optString("artistArtwork").ifBlank { song.artwork } else song.artwork)
        status = ""
        acceptSubject(subject)
        return
    }
    if (!supportsSubjectSearch(plugin, kind)) {
        searchSubjectFromShell(overlays, name, kind, song, playerMenuRow)
        return
    }
    val originPage = page
    val originPlayer = playerOpen
    val originItem = browseItem
    overlays.resolvingSubject = "正在查找$label · $name"
    subjectJob = lifecycleScope.launch {
        try {
            val response = plugins.client.call(
                plugin.source,
                plugin.variables,
                "search",
                JSONArray().put(name).put(1).put(kind),
                plugin.id,
            ) as? JSONObject ?: error("音源未返回搜索结果")
            val data = response.optJSONArray("data") ?: JSONArray()
            if (originPage != page || originPlayer != playerOpen || originItem !== browseItem) return@launch
            val candidates = (0 until minOf(data.length(), 50)).mapNotNull { data.optJSONObject(it) }
            val wanted = normalizedName(name)
            val exact = candidates.firstOrNull { normalizedName(subjectTitle(it)) == wanted }
            val best = exact ?: if (kind == "album") {
                candidates.firstOrNull {
                    val candidate = normalizedName(subjectTitle(it))
                    candidate.isNotBlank() && (candidate.contains(wanted) || wanted.contains(candidate))
                } ?: candidates.firstOrNull()
            } else {
                null
            }
            if (best == null) {
                status = "没有找到「$name」的$label，已改为搜索"
                searchSubjectFromShell(overlays, name, kind, song, playerMenuRow)
            } else {
                status = ""
                acceptSubject(best)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (originPage != page || originPlayer != playerOpen || originItem !== browseItem) return@launch
            status = "打开$label 失败：${e.message ?: "未知错误"}，已改为搜索"
            searchSubjectFromShell(overlays, name, kind, song, playerMenuRow)
        } finally {
            if (currentCoroutineContext().isActive) overlays.resolvingSubject = ""
        }
    }
}

internal fun MainActivity.runLibraryBatchFromShell(
    overlays: PrismOverlayState,
    selectedList: String,
    showingPlaylists: Boolean,
    selectedPlaylist: MusicPlaylist?,
    onExitLibraryManage: () -> Unit,
) {
    val keys = libraryViewModel.state.value.selected
    if (keys.isEmpty()) {
        status = "先用确定键选中要处理的条目"
        return
    }
    val playlistId = selectedPlaylist?.id
    if (overlays.batchRunning) return
    overlays.batchRunning = true
    lifecycleScope.launch {
        try {
            when {
                selectedList == "recent" -> {
                    library.removeRecent(keys)
                    status = "已删除 ${keys.size} 条播放记录"
                }
                selectedList in setOf("artists", "albums") -> {
                    library.removeSubjects(keys)
                    status = "已移除 ${keys.size} 个收藏"
                }
                showingPlaylists -> {
                    library.removePlaylists(keys)
                    status = "已删除 ${keys.size} 个歌单"
                }
                playlistId != null -> {
                    library.removeSongsFrom(playlistId, keys)
                    status = "已从歌单移出 ${keys.size} 首"
                }
                else -> {
                    library.removeFavorites(keys)
                    status = "已取消收藏 ${keys.size} 首"
                }
            }
            onExitLibraryManage()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            status = e.message ?: "操作失败"
            overlays.confirmBatchOpen = false
        } finally {
            overlays.batchRunning = false
        }
    }
}
