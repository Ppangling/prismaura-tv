@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package tv.prism

import android.content.Context
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import tv.prism.catalog.SearchResultsPage
import tv.prism.catalog.availableSearchTypes
import tv.prism.catalog.isAlbumShaped
import tv.prism.catalog.mergeBrowseDetailMetadata
import tv.prism.diagnostics.DiagnosticReportBuilder
import tv.prism.diagnostics.DiagnosticsCollector
import tv.prism.diagnostics.PlaybackDiagnosticsSnapshot
import tv.prism.diagnostics.RuntimeDiagnostics
import tv.prism.library.SavedSubject
import tv.prism.library.Song
import tv.prism.lyrics.LyricCalibration
import tv.prism.lyrics.LyricSourcePrefs
import tv.prism.playback.ActiveQueue
import tv.prism.playback.PlaybackMode
import tv.prism.sources.CallPriority
import tv.prism.sources.MusicPlatform
import tv.prism.sources.Plugin
import tv.prism.sources.PluginWorkers
import tv.prism.sources.SourcePlatforms
import tv.prism.sources.SyncResult
import tv.prism.sources.jsonPagedItemKey
import tv.prism.sources.mergePagedItems

internal fun MainActivity.searchUsingSourcesImpl(ids: Set<String>) {
    check(!busy) { "请等待当前操作完成后再切换音源" }
    val sources = plugins.state.value.plugins.filter { it.id in ids && it.enabled && it.capabilities.has("search") }
    // An empty filter means ALL sources; never turn a disabled/removed group into that scope.
    require(sources.isNotEmpty()) { "没有已启用且支持搜索的音源" }
    searchSources = sources.mapTo(linkedSetOf()) { it.id }
    selectedPlugin = sources.first().id
    val types = searchTypeChoices(sources)
    if (types.none { it.first == searchType }) searchType = types.firstOrNull()?.first ?: "music"
    searchViewModel.clearResults()
    page = "search"; playerOpen = false; focusSearchResults = false
    if (searchTerm.isNotBlank()) search(searchTerm, focusResults = false)
}

internal fun MainActivity.searchImpl(query: String, append: Boolean = false, focusResults: Boolean = true, navigating: Boolean = false) {
    val requestedType = searchType
    val sources = searchSources
    searchSession.search(
        query, requestedType,
        plugins.state.value.plugins.filter { it.enabled && (sources.isEmpty() || it.id in sources) },
        append, navigating, deferSubmission = false,
        initialPage = SearchResultsPage(results, entities, searchViewModel.nextPages),
        onAccepted = {
            if (!append) {
                val term = query.trim()
                val previous = searchHistory[requestedType].orEmpty()
                val updated = (listOf(term) + previous.filterNot { it.equals(term, ignoreCase = true) }).take(30)
                if (updated != previous) {
                    searchHistory = searchHistory + (requestedType to updated)
                    saveSearchHistory()
                }
                focusSearchResults = focusResults
            }
        },
    )
}

internal fun shouldReloadBrowseSongs(snapshot: BrowseSnapshot): Boolean =
    snapshot.songsLoading || (snapshot.songs.isEmpty() && snapshot.status == "正在加载…")

internal fun shouldReloadBrowseAlbums(snapshot: BrowseSnapshot): Boolean =
    snapshot.kind == "artist" && snapshot.albumsLoading

internal fun MainActivity.captureBrowseImpl(
    songsLoading: Boolean = browseLoading,
    albumsLoading: Boolean = browseAlbumLoading,
): BrowseSnapshot? = browseItem?.let { item ->
    BrowseSnapshot(
        browseTitle, browseKind, item, browsePluginId, browseSongs, browsePage,
        browseMore, browseStatus, browseAlbums, browseInfo, browseAlbumPage, browseAlbumMore,
        songsLoading = songsLoading, albumsLoading = albumsLoading,
        artistSubView = browseArtistSubView,
    )
}

internal fun MainActivity.restoreBrowseImpl(snapshot: BrowseSnapshot) {
    browseTitle = snapshot.title
    browseKind = snapshot.kind
    browseItem = snapshot.item
    browsePluginId = snapshot.pluginId
    browseSongs = snapshot.songs
    browsePage = snapshot.page
    browseMore = snapshot.more
    browseStatus = snapshot.status
    browseAlbums = snapshot.albums
    browseAlbumPage = snapshot.albumPage
    browseAlbumMore = snapshot.albumMore
    browseInfo = snapshot.info
    browseArtistSubView = snapshot.artistSubView
    browseAlbumStatus = ""
    browseLoading = false
    browseAlbumLoading = false
}

/* Back leaves the detail, not the page the detail happened to live on: the snapshot is
   whatever the user was looking at when the detail opened. */
internal fun MainActivity.clearBrowseImpl() {
    browseJob?.cancel()
    browseAlbumJob?.cancel()
    browseGeneration++
    browseLoading = false
    browseAlbumLoading = false
    browseItem = null
    browseAlbums = emptyList()
    browseAlbumPage = 1
    browseAlbumMore = false
    browseInfo = null
    browseArtistSubView = null
    browseStack.clear()
    playerMenuRestoreRow = null
    pendingReturnFocus = ""
}

internal fun MainActivity.leaveBrowseImpl() {
    browseJob?.cancel()
    browseAlbumJob?.cancel()
    browseGeneration++
    browseLoading = false
    browseAlbumLoading = false
    val previous = browseStack.removeLastOrNull()
    browseItem = null
    browseAlbums = emptyList()
    browseAlbumPage = 1
    browseAlbumMore = false
    browseInfo = null
    browseAlbumStatus = ""
    browseArtistSubView = null
    pendingReturnFocus = previous?.focusKey.orEmpty()
    if (previous == null) { page = browseReturnPage; return }
    val restored = previous.browse
    restored?.let { restoreBrowse(it) }
    playerMenuRestoreRow = previous.playerMenuRow
    page = previous.page
    playerOpen = previous.playerOpen
    if (restored != null) {
        if (shouldReloadBrowseSongs(restored)) loadBrowse(restored.songs.isNotEmpty())
        if (shouldReloadBrowseAlbums(restored)) loadBrowseAlbums(restored.albums.isNotEmpty())
    }
}

internal fun MainActivity.openShellvonEasterEggImpl(originFocus: String) {
    val prevSongsLoading = browseLoading
    val prevAlbumsLoading = browseAlbumLoading
    browseJob?.cancel()
    browseAlbumJob?.cancel()
    browseGeneration++
    browseLoading = false
    browseAlbumLoading = false
    val nested = page == "discover" && browseItem != null
    pendingReturnFocus = ""
    if (nested) browseStack.addLast(BrowseReturn(page, playerOpen, captureBrowse(prevSongsLoading, prevAlbumsLoading), originFocus, null))
    else {
        browseStack.clear()
        browseStack.addLast(BrowseReturn(page, playerOpen, null, originFocus, null))
    }
    if (!nested) browseReturnPage = page
    playerOpen = false
    val entity = tv.prism.ui.shellvonSearchEntity()
    browseTitle = tv.prism.ui.EASTER_EGG_ARTIST_ID
    browseKind = "artist"
    browseItem = entity.data
    browsePluginId = entity.pluginId
    browseSongs = emptyList()
    browseAlbums = emptyList()
    browseAlbumPage = 1
    browseAlbumMore = false
    browseInfo = entity.data
    browseArtistSubView = null
    browsePage = 1
    browseMore = false
    browseLoading = false
    browseStatus = ""
    browseAlbumStatus = ""
    page = "discover"
}

internal fun MainActivity.unlockCustomThemeImpl(applyNow: Boolean = true) {
    val wasUnlocked = customThemeUnlocked
    customThemeUnlocked = true
    val editor = getSharedPreferences("appearance", Context.MODE_PRIVATE)
        .edit()
        .putBoolean("custom_theme_unlocked", true)
        .putInt("custom_theme_hue", customThemeHue)
    if (applyNow) {
        theme = tv.prism.ui.CUSTOM_THEME_ID
        editor.putString("theme", tv.prism.ui.CUSTOM_THEME_ID)
    }
    editor.apply()
    status = if (!wasUnlocked) "已解锁「私藏配色」主题，可在外观与手机遥控调色" else "已切换为「私藏配色」主题"
}

internal fun MainActivity.openBrowseImpl(plugin: Plugin, item: JSONObject, kind: String, originFocus: String? = null, playerMenuRow: String? = null) {
    val prevSongsLoading = browseLoading
    val prevAlbumsLoading = browseAlbumLoading
    browseJob?.cancel()
    browseAlbumJob?.cancel()
    browseGeneration++
    browseLoading = false
    browseAlbumLoading = false
    val nested = page == "discover" && browseItem != null
    /* Whatever opened this detail is the card Back should return to. A detail opened from
       the player is different: Back restores the player, not a card. A detail opened from a
       song row passes that row's key so Back lands on the row instead of a card that may
       not even be in the parent list. */
    val returnFocus = when {
        playerOpen -> ""
        originFocus != null -> originFocus
        else -> "$kind:${plugin.id}:${item.optString("id")}"
    }
    pendingReturnFocus = ""
    if (nested) browseStack.addLast(BrowseReturn(page, playerOpen, captureBrowse(prevSongsLoading, prevAlbumsLoading), returnFocus, if (playerOpen) playerMenuRow else null))
    else {
        browseStack.clear()
        browseStack.addLast(BrowseReturn(page, playerOpen, null, returnFocus, if (playerOpen) playerMenuRow else null))
    }
    if (!nested) browseReturnPage = page
    playerOpen = false
    val resolvedItem = if (kind == "artist") {
        artistMetadataCache.enrich(
            pluginId = plugin.id,
            item = item,
            savedSubjects = library.state.value.subjects,
            recentArtists = recentArtists,
            isValidDescription = { tv.prism.ui.discovery.sanitizeSubjectDescription(it).isNotEmpty() },
        )
    } else item
    browseTitle = resolvedItem.optString("title").ifBlank { resolvedItem.optString("name").ifBlank { "详情" } }
    browseKind = kind
    browseItem = resolvedItem
    browsePluginId = plugin.id
    browseSongs = emptyList()
    browseAlbums = emptyList()
    browseAlbumPage = 1
    browseAlbumMore = false
    browseInfo = null
    browseArtistSubView = null
    browsePage = 1
    browseMore = false
    browseLoading = true
    browseStatus = "正在加载…"
    browseAlbumStatus = if (kind == "artist") "正在加载专辑…" else ""
    page = "discover"
    if (kind == "artist") loadBrowseAlbums(false)
    loadBrowse(false)
}

internal fun MainActivity.loadBrowseImpl(append: Boolean) {
    val item = browseItem ?: return
    val plugin = plugins.state.value.plugins.firstOrNull { it.id == browsePluginId } ?: run {
        browseLoading = false
        browseStatus = "音源已移除"
        return
    }
    if (browseJob?.isActive == true) return
    val generation = browseGeneration
    browseJob = lifecycleScope.launch {
        browseLoading = true
        browseStatus = "正在加载…"
        try {
            val nextPage = if (append) browsePage + 1 else 1
            val method = when (browseKind) { "artist" -> "getArtistWorks"; "album" -> "getAlbumInfo"; else -> "getMusicSheetInfo" }
            val loaded = plugins.client.callPage(plugin, method, nextPage, if (browseKind == "artist") "data" else "musicList") { page ->
                val args = JSONArray().put(item).put(page)
                if (browseKind == "artist") args.put("music")
                args
            }
            if (generation != browseGeneration) return@launch
            val result = loaded.response
            val items = if (browseKind == "artist") result.optJSONArray("data") else result.optJSONArray("musicList")
            val count = items?.length() ?: 0
            val songs = (0 until minOf(count, 200)).mapNotNull { items?.optJSONObject(it)?.let(plugin::song) }
            val merged = mergePagedItems(
                browseSongs, songs, append,
                upstreamHasMore = !result.optBoolean("isEnd", true),
                keyOf = { it.key },
            )
            browseSongs = merged.items
            if (!append) {
                val info = mergeBrowseDetailMetadata(browseKind, item, result)
                browseItem = info
                browseInfo = info
                browseTitle = info.optString("title").ifBlank { info.optString("name").ifBlank { browseTitle } }
                if (browseKind == "artist") {
                    artistMetadataCache.remember(
                        pluginId = plugin.id,
                        data = info,
                        isValidDescription = { tv.prism.ui.discovery.sanitizeSubjectDescription(it).isNotEmpty() },
                    )
                }
            }
            browsePage = loaded.number
            browseMore = merged.hasMore
            browseStatus = if (browseSongs.isEmpty()) { if (browseMore) "本页暂无歌曲，可继续加载" else "暂无歌曲" } else ""
            if (append && songs.isNotEmpty() && merged.added.isEmpty()) {
                status = "暂无更多新歌曲（音源翻页返回重复内容）"
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { browseStatus = "加载失败：${e.message ?: "未知错误"}" }
        finally { if (generation == browseGeneration) browseLoading = false }
    }
}

internal const val MAX_COLLECT_ALL_BROWSE_PAGES = 5
internal const val MAX_COLLECT_ALL_BROWSE_SONGS = 300
internal const val PLAY_ALL_PAGE_PACING_MS = 500L

/**
 * Starts playback IMMEDIATELY with the currently loaded browse page (artist / album / playlist),
 * then gently appends up to [MAX_COLLECT_ALL_BROWSE_PAGES] additional pages in the background at
 * [CallPriority.BACKGROUND] with [PLAY_ALL_PAGE_PACING_MS] inter-page pacing to avoid upstream
 * rate limits. Automatically cancels the moment any new playback intent occurs.
 */
internal fun MainActivity.playBrowseCollectionAndFill(
    shuffle: Boolean = false,
    startIndex: Int = 0,
    collectionId: String = "",
) {
    val initialSongs = browseSongs.toList()
    if (initialSongs.isEmpty()) return
    val item = browseItem
    val kind = browseKind
    val startPage = browsePage
    val hasMore = browseMore
    val detailGen = browseGeneration
    val plugin = plugins.state.value.plugins.firstOrNull { it.id == browsePluginId }
    playCollection(initialSongs, shuffle = shuffle, startIndex = startIndex, collectionId = collectionId)
    if (hasMore && item != null && plugin != null) {
        startBrowseQueueBackgroundFill(
            plugin = plugin,
            kind = kind,
            item = item,
            startPage = startPage,
            detailGeneration = detailGen,
        )
    }
}

/**
 * Gently appends subsequent pages of an artist / album / playlist directly to the live [ActiveQueue]
 * after page 1 has already begun playing. Runs at [CallPriority.BACKGROUND] with [PLAY_ALL_PAGE_PACING_MS]
 * pacing between pages, stops silently on error / end / cap, and aborts immediately if
 * [MainActivity.playbackIntentGeneration] changes.
 */
internal fun MainActivity.startBrowseQueueBackgroundFill(
    plugin: Plugin,
    kind: String,
    item: JSONObject,
    startPage: Int,
    detailGeneration: Int? = null,
    maxPages: Int = MAX_COLLECT_ALL_BROWSE_PAGES,
    maxSongs: Int = MAX_COLLECT_ALL_BROWSE_SONGS,
    pacingMs: Long = PLAY_ALL_PAGE_PACING_MS,
) {
    browseQueueFillJob?.cancel()
    val intentGen = playbackIntentGeneration
    val method = when (kind) {
        "artist" -> "getArtistWorks"
        "album" -> "getAlbumInfo"
        else -> "getMusicSheetInfo"
    }
    val listKey = if (kind == "artist") "data" else "musicList"
    browseQueueFillJob = lifecycleScope.launch {
        var pageNum = startPage
        var hasMore = true
        var pagesFetched = 0
        try {
            while (hasMore && pagesFetched < maxPages && queue.size < maxSongs) {
                if (pacingMs > 0L) delay(pacingMs)
                if (playbackIntentGeneration != intentGen || queue.isEmpty()) return@launch
                val nextPage = pageNum + 1
                val loaded = plugins.client.callPage(
                    plugin = plugin,
                    method = method,
                    firstPage = nextPage,
                    itemsKey = listKey,
                    priority = CallPriority.BACKGROUND,
                ) { p ->
                    val args = JSONArray().put(item).put(p)
                    if (kind == "artist") args.put("music")
                    args
                }
                if (playbackIntentGeneration != intentGen || queue.isEmpty()) return@launch
                val result = loaded.response
                val items = result.optJSONArray(listKey)
                val count = items?.length() ?: 0
                val incoming = (0 until minOf(count, 200)).mapNotNull { items?.optJSONObject(it)?.let(plugin::song) }
                val upstreamHasMore = !result.optBoolean("isEnd", true)
                val mergedQueue = mergePagedItems(
                    ActiveQueue.songs, incoming, append = true,
                    upstreamHasMore = upstreamHasMore,
                    keyOf = { it.key }, maxItems = maxSongs,
                )
                pageNum = loaded.number
                pagesFetched++
                hasMore = mergedQueue.hasMore
                if (mergedQueue.added.isNotEmpty()) {
                    val oldSize = ActiveQueue.songs.size
                    ActiveQueue.songs = mergedQueue.items
                    if (playMode == PlaybackMode.SHUFFLE && !ActiveQueue.radio) {
                        val appendedIndices = (oldSize until ActiveQueue.songs.size).toSet()
                        ActiveQueue.order = ActiveQueue.order.shuffleRange(appendedIndices)
                    }
                    syncSessionQueueState()
                    saveResume()
                }
                if (detailGeneration != null && browseGeneration == detailGeneration) {
                    val mergedDetail = mergePagedItems(
                        browseSongs, incoming, append = true,
                        upstreamHasMore = upstreamHasMore,
                        keyOf = { it.key },
                    )
                    if (mergedDetail.added.isNotEmpty()) browseSongs = mergedDetail.items
                    if (pageNum > browsePage) {
                        browsePage = pageNum
                        browseMore = if (mergedDetail.added.isEmpty() && upstreamHasMore && browseJob?.isActive == true) {
                            browseMore
                        } else {
                            mergedDetail.hasMore
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Silent stop: never disrupt active playback if a background fill page fails or is rate-limited.
        }
    }
}

/**
 * Loads remaining pages of the active detail screen (artist / album / playlist) before
 * running a bulk non-playback action ("加入歌单"), with [PLAY_ALL_PAGE_PACING_MS] inter-page
 * pacing and a [MAX_COLLECT_ALL_BROWSE_PAGES] / [MAX_COLLECT_ALL_BROWSE_SONGS] cap to avoid
 * upstream rate limits.
 */
internal fun MainActivity.loadAllBrowseSongsAndRun(
    actionLabel: String,
    cancelOnPlaybackChange: Boolean = false,
    onReady: (List<Song>) -> Unit,
) {
    if (!browseMore && !browseLoading) {
        val current = browseSongs.toList()
        if (current.isNotEmpty()) onReady(current)
        return
    }
    val item = browseItem ?: return
    val plugin = plugins.state.value.plugins.firstOrNull { it.id == browsePluginId } ?: run {
        val current = browseSongs.toList()
        if (current.isNotEmpty()) onReady(current)
        return
    }
    browseJob?.cancel()
    val generation = browseGeneration
    val startPlaybackIntent = playbackIntentGeneration
    val kind = browseKind
    browseJob = lifecycleScope.launch {
        browseLoading = true
        var accumulated = browseSongs.distinctBy { it.key }
        var pageNum = browsePage
        var hasMore = browseMore
        var pagesFetched = 0
        var failedPartial = false
        var capped = false
        try {
            val method = when (kind) {
                "artist" -> "getArtistWorks"
                "album" -> "getAlbumInfo"
                else -> "getMusicSheetInfo"
            }
            val listKey = if (kind == "artist") "data" else "musicList"
            while (hasMore && pagesFetched < MAX_COLLECT_ALL_BROWSE_PAGES && accumulated.size < MAX_COLLECT_ALL_BROWSE_SONGS) {
                if (cancelOnPlaybackChange && playbackIntentGeneration != startPlaybackIntent) return@launch
                if (pagesFetched > 0) delay(PLAY_ALL_PAGE_PACING_MS)
                if (generation != browseGeneration) return@launch
                if (cancelOnPlaybackChange && playbackIntentGeneration != startPlaybackIntent) return@launch
                status = "正在准备$actionLabel（已加载 ${accumulated.size} 首）…"
                val nextPage = pageNum + 1
                val loaded = plugins.client.callPage(plugin, method, nextPage, listKey) { p ->
                    val args = JSONArray().put(item).put(p)
                    if (kind == "artist") args.put("music")
                    args
                }
                if (generation != browseGeneration) return@launch
                val result = loaded.response
                val items = result.optJSONArray(listKey)
                val count = items?.length() ?: 0
                val incoming = (0 until minOf(count, 200)).mapNotNull { items?.optJSONObject(it)?.let(plugin::song) }
                val merged = mergePagedItems(
                    accumulated, incoming, append = true,
                    upstreamHasMore = !result.optBoolean("isEnd", true),
                    keyOf = { it.key }, maxItems = MAX_COLLECT_ALL_BROWSE_SONGS,
                )
                accumulated = merged.items
                pageNum = loaded.number
                pagesFetched++
                if (accumulated.size >= MAX_COLLECT_ALL_BROWSE_SONGS) capped = true
                hasMore = merged.hasMore
                browseSongs = accumulated
                browsePage = pageNum
                browseMore = hasMore
                if (cancelOnPlaybackChange && playbackIntentGeneration != startPlaybackIntent) return@launch
            }
            if (hasMore && !capped) capped = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failedPartial = true
        } finally {
            if (generation == browseGeneration) {
                browseLoading = false
            }
        }
        if (generation != browseGeneration) return@launch
        if (cancelOnPlaybackChange && playbackIntentGeneration != startPlaybackIntent) return@launch
        val resultSongs = accumulated
        status = when {
            resultSongs.isEmpty() -> "暂无可操作歌曲"
            failedPartial -> "后续分页加载中断，已使用已加载的 ${resultSongs.size} 首歌"
            capped -> "歌曲较多，已使用前 ${resultSongs.size} 首歌"
            else -> ""
        }
        if (resultSongs.isNotEmpty()) onReady(resultSongs)
    }
}

internal fun MainActivity.playRemoteSheetImpl(plugin: Plugin, sheet: JSONObject) {
    val intentGen = bumpPlaybackIntent()
    val sheetTitle = sheet.optString("title").trim().ifBlank { sheet.optString("name").trim().ifBlank { "歌单" } }
    status = "正在加载「$sheetTitle」…"
    lifecycleScope.launch {
        try {
            val loaded = plugins.client.callPage(plugin, "getMusicSheetInfo", 1, "musicList") { page ->
                JSONArray().put(sheet).put(page)
            }
            if (playbackIntentGeneration != intentGen) return@launch
            val items = loaded.response.optJSONArray("musicList")
            val count = items?.length() ?: 0
            val rawSongs = (0 until minOf(count, 200)).mapNotNull { items?.optJSONObject(it)?.let(plugin::song) }
            val merged = mergePagedItems(
                existing = emptyList(),
                incoming = rawSongs,
                append = false,
                upstreamHasMore = !loaded.response.optBoolean("isEnd", true),
                keyOf = { it.key },
                maxItems = MAX_COLLECT_ALL_BROWSE_SONGS,
            )
            if (merged.items.isEmpty()) {
                status = "「$sheetTitle」暂无可播放曲目"
            } else {
                playCollection(merged.items)
                if (merged.hasMore) {
                    startBrowseQueueBackgroundFill(
                        plugin = plugin,
                        kind = "sheet",
                        item = sheet,
                        startPage = loaded.number,
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (playbackIntentGeneration == intentGen) {
                status = "加载歌单失败：${e.message ?: "未知错误"}"
            }
        }
    }
}

internal fun MainActivity.loadBrowseAlbumsImpl(append: Boolean = false) {
    val item = browseItem ?: return
    if (browseKind != "artist" || browseAlbumLoading) return
    val plugin = plugins.state.value.plugins.firstOrNull { it.id == browsePluginId } ?: return
    val generation = browseGeneration
    browseAlbumLoading = true
    if (append) browseAlbumStatus = ""
    browseAlbumJob = lifecycleScope.launch {
        try {
            val nextPage = if (append) browseAlbumPage + 1 else 1
            val loaded = plugins.client.callPage(plugin, "getArtistWorks", nextPage, "data") { page ->
                JSONArray().put(item).put(page).put("album")
            }
            if (generation != browseGeneration) return@launch
            val result = loaded.response
            val data = result.optJSONArray("data") ?: JSONArray()
            val raw = (0 until minOf(data.length(), 200)).mapNotNull { data.optJSONObject(it) }
            val albums = raw.filter(::isAlbumShaped)
            val misclassifiedSongs = !append && albums.isEmpty() && raw.isNotEmpty()
            val merged = mergePagedItems(
                browseAlbums, albums, append,
                upstreamHasMore = !result.optBoolean("isEnd", true),
                keyOf = { jsonPagedItemKey(it, fallbackTitle = false) },
            )
            browseAlbums = merged.items
            browseAlbumPage = loaded.number
            browseAlbumMore = if (misclassifiedSongs) false else merged.hasMore
            browseAlbumStatus = if (misclassifiedSongs) {
                "该音源把歌曲当作歌手作品返回，未显示为专辑"
            } else ""
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) {
            if (generation != browseGeneration) return@launch
            if (append) {
                browseAlbumStatus = "加载更多专辑失败：${e.message ?: "未知错误"}"
            } else {
                /* A source without album works is not an error on this page; the row disappears. */
                browseAlbums = emptyList()
                browseAlbumMore = false
                browseAlbumStatus = ""
            }
        } finally { if (generation == browseGeneration) browseAlbumLoading = false }
    }
}

internal fun MainActivity.toggleFavoriteImpl(song: Song?, onSuccess: () -> Unit = {}, onFailure: (String) -> Unit = { status = it }) {
    if (song == null) return
    if (song.pluginId == "local" && !song.data.optBoolean("persisted")) onFailure("本地文件未获得长期授权，不能保存")
    else lifecycleScope.launch {
        try { library.toggleFavorite(song); onSuccess() }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { onFailure(e.message ?: "保存失败") }
    }
}

internal fun MainActivity.toggleSubjectImpl(
    pluginId: String, kind: String, item: JSONObject, sourceName: String,
    onSuccess: (String) -> Unit = { status = it }, onFailure: (String) -> Unit = { status = it },
) {
    lifecycleScope.launch {
        try {
            val subject = SavedSubject(pluginId, kind, item, sourceName)
            val wasSaved = library.state.value.subjects.any { it.key == subject.key }
            library.toggleSubject(subject)
            onSuccess(if (wasSaved) "已取消收藏" else "已收藏")
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { onFailure(e.message ?: "保存失败") }
    }
}

internal fun resolveImportCandidates(
    capable: List<Plugin>,
    url: String,
    target: Plugin? = null,
): List<Plugin> {
    if (target != null) {
        val samePlatformFallbacks = if (target.platform.isConcreteService) {
            capable.filter { it.id != target.id && it.platform == target.platform }
        } else {
            emptyList()
        }
        return listOf(target) + samePlatformFallbacks
    }
    val urlPlatform = MusicPlatform.identify(url)
    if (urlPlatform.isConcreteService) {
        val matched = capable.filter { it.platform == urlPlatform }
        if (matched.isNotEmpty()) return matched
    }
    return capable
}

internal fun MainActivity.importCandidatesImpl(url: String): List<Plugin> {
    val capable = plugins.state.value.plugins.filter { it.enabled && (it.metadata.optBoolean("importSheet") || it.metadata.optBoolean("importItem")) }
    return resolveImportCandidates(capable, url, target = null)
}

/* 标准协议的 importMusicSheet 只返回歌曲数组，没有歌单标题，所以留空时按音源名自动命名。 */
internal fun autoPlaylistNameImpl(plugin: Plugin, existing: Set<String>): String {
    val base = plugin.displayName.ifBlank { plugin.name }.take(56)
    var candidate = base
    var index = 2
    while (candidate in existing) { candidate = "$base $index"; index++ }
    return candidate
}

/* 手机分享出来的是整段文本（「分享歌单: 名字 https://… (@网易云音乐)」），先抽出
   第一个链接再交给插件：音源识别和插件拿到的都是干净的 URL，而不是分享文案。 */
internal fun shareUrlOfImpl(input: String): String {
    val match = Regex("""https?://[^\s"'<>，。；：！？、（）【】]+""").find(input) ?: return input.trim()
    return match.value.trimEnd(')', '】', ']', '}', ',', '.', ';', ':', '!', '?')
}

internal fun MainActivity.importPlaylistImpl(name: String, input: String, target: Plugin? = null): String {
    val url = shareUrlOf(input)
    require(url.isNotBlank()) { "请填写歌单或单曲链接" }
    val capable = plugins.state.value.plugins.filter { it.enabled && (it.metadata.optBoolean("importSheet") || it.metadata.optBoolean("importItem")) }
    val candidates = resolveImportCandidates(capable, url, target)
    require(candidates.isNotEmpty()) { "没有音源支持链接导入：请先启用支持歌单或单曲导入的音源" }
    return runContentTask("importSheet", "正在导入歌单…") { progress ->
        val reasons = mutableListOf<String>()
        try {
            for ((position, plugin) in candidates.withIndex()) {
                progress("正在用 ${plugin.displayName} 导入…")
                var sheet: JSONArray? = null
                var sheetTitle = ""
                var failure = ""
                val methods = buildList {
                    if (plugin.metadata.optBoolean("importSheet")) add("importMusicSheet")
                    if (plugin.metadata.optBoolean("importItem")) add("importMusicItem")
                }
                /* 点名的音源给足预算；自动模式下靠后的只试 20s。 */
                val budget = if (position == 0) 180_000L else 20_000L
                for (method in methods) {
                    try {
                        val imported = plugins.client.call(plugin.source, plugin.variables, method, JSONArray().put(url), plugin.id, budget)
                        /* importMusicSheet 在 MusicFree 的类型里是 MusicItem[]，但那是历史写法
                           （它自己的 plugin.d.ts 还留着「数据结构应该是 IMusicSheetItem」的 todo）。
                           新一代插件返回整个歌单对象 {title, artwork, worksNum, musicList}，
                           BakaMusic 也按两种都收处理并写进了插件文档。只认数组的话这些音源
                           一律报「没有返回歌曲」，所以数组优先、其次取对象里的 musicList。 */
                        val tracks = when {
                            method == "importMusicItem" -> (imported as? JSONObject)?.let { JSONArray().put(it) }
                            imported is JSONArray -> imported
                            imported is JSONObject -> imported.optJSONArray("musicList")
                            else -> null
                        }
                        if (tracks != null && tracks.length() > 0) {
                            sheet = tracks
                            sheetTitle = (imported as? JSONObject)?.optString("title").orEmpty().trim()
                            break
                        }
                        failure = "插件没有返回歌曲"
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                      catch (e: Exception) { failure = e.message ?: "没有读到歌曲" }
                }
                val result = sheet
                if (result == null) { reasons += "${plugin.displayName}：$failure"; continue }
                val installed = plugins.state.value.plugins
                val songs = (0 until result.length()).mapNotNull { i -> result.optJSONObject(i)?.let { data ->
                    val owner = installed.firstOrNull { it.name.equals(data.optString("platform"), ignoreCase = true) } ?: plugin
                    owner.song(data)
                } }
                if (songs.isEmpty()) { reasons += "${plugin.displayName}：歌单里没有可导入的曲目"; continue }
                /* 超出上限的部分不能悄悄丢掉：导入前 5000 首，并把真实数量说清楚。 */
                val kept = songs.take(5000)
                val source = MusicPlatform.identify(url, kept.first().data.optString("source"), kept.first().data.optString("platform"), plugin.displayName)
                /* 插件自己报的歌单名比「网易云音乐 2」有用，但用户填了名字就听用户的。 */
                val title = name.trim().ifBlank { sheetTitle.ifBlank { autoPlaylistName(plugin, library.state.value.playlists.map { it.name }.toSet()) } }
                library.create(title, kept, source.id)
                /* create appends, so the list just written is the last one. Handing its id to 我的
                   is what makes an import findable instead of a number in a status line. */
                playlistToShow = library.state.value.playlists.lastOrNull()?.id
                val message = "已导入「$title」${kept.size} 首歌曲 · 我的 → 歌单" +
                    if (songs.size > kept.size) "（歌单共 ${songs.size} 首，超出 5000 首上限的部分未导入）" else ""
                return@runContentTask SyncResult(message)
            }
            val detail = reasons.take(2).joinToString("；").ifBlank { "音源没有返回歌曲" }
            SyncResult("链接导入失败：$detail" + when {
                target != null -> "；可以换个音源再试"
                reasons.size > 2 -> "（共尝试 ${reasons.size} 个音源）"
                else -> ""
            }, failed = true)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { SyncResult("链接导入失败：${e.message}", failed = true) }
    }
}

internal fun MainActivity.updatePreferenceImpl(key: String, value: String) {
    when (key) {
        "mode" -> {
            val mode = PlaybackMode.fromId(value) ?: error("未知播放模式")
            leaveRadio()
            if (ActiveQueue.personalRadar != null &&
                mode != PlaybackMode.SEQUENTIAL &&
                mode != PlaybackMode.SHUFFLE
            ) {
                leavePersonalRadar()
                reportPlayback("已切换至${mode.label}，停止私人雷达续播")
            }
            clearPreload()
            if (mode == PlaybackMode.SHUFFLE && playMode != PlaybackMode.SHUFFLE)
                ActiveQueue.order = ActiveQueue.order.randomized(queueIndex)
            playMode = mode
            getSharedPreferences("playback", Context.MODE_PRIVATE).edit { putString("mode", mode.id) }
            saveResume()
        }
        "quality" -> {
            require(value in AppPreferences.ALLOWED_QUALITIES) { "未知音质" }
            quality = value
            clearPreload()
            getSharedPreferences("playback", Context.MODE_PRIVATE).edit().putString("quality", value).apply()
        }
        "autoSourceFallback" -> setAutoSourceFallback(value.toBooleanStrictOrNull() ?: error("开关值无效"))
        "autoResume" -> {
            val enabled = value.toBooleanStrictOrNull() ?: error("开关值无效")
            autoResume = enabled
            getSharedPreferences("playback", Context.MODE_PRIVATE).edit().putBoolean("auto_resume", enabled).apply()
        }
        "loudnessNormalization" -> {
            val enabled = value.toBooleanStrictOrNull() ?: error("开关值无效")
            loudnessNormalization = enabled
            getSharedPreferences("playback", Context.MODE_PRIVATE).edit()
                .putBoolean("loudness_normalization", enabled)
                .apply()
            syncSessionLoudnessConfig()
        }
        "loudnessTargetLufs" -> {
            val target = value.toIntOrNull() ?: error("目标响度无效")
            require(target in tv.prism.playback.ALLOWED_LOUDNESS_TARGET_LUFS) { "目标响度仅支持 -14、-16 或 -18 LUFS" }
            loudnessTargetLufs = target
            getSharedPreferences("playback", Context.MODE_PRIVATE).edit()
                .putInt("loudness_target_lufs", target)
                .apply()
            syncSessionLoudnessConfig()
        }
        "theme" -> {
            val allowed = value in AppPreferences.BASE_THEMES || (value == tv.prism.ui.CUSTOM_THEME_ID && customThemeUnlocked)
            require(allowed) { "未知主题" }
            theme = value
            getSharedPreferences("appearance", Context.MODE_PRIVATE).edit().putString("theme", value).apply()
        }
        "galleryStyle" -> {
            require(value in AppPreferences.ALLOWED_GALLERY_STYLES) { "未知氛围画框风格" }
            galleryStyle = value
            getSharedPreferences("appearance", Context.MODE_PRIVATE).edit().putString("gallery_style", value).apply()
        }
        "customThemeHue" -> {
            require(customThemeUnlocked) { "请先解锁私藏配色主题" }
            val parsed = value.toIntOrNull() ?: error("色相值无效")
            val normalized = tv.prism.ui.normalizeThemeHue(parsed)
            customThemeHue = normalized
            getSharedPreferences("appearance", Context.MODE_PRIVATE).edit().putInt("custom_theme_hue", normalized).apply()
        }
        "miniLyrics", "reduceMotion", "subLyrics", "hideHeading", "oledPixelShift" -> {
            val enabled = value.toBooleanStrictOrNull() ?: error("开关值无效")
            val preference = when (key) {
                "miniLyrics" -> { showMiniLyrics = enabled; "mini_lyrics" }
                "reduceMotion" -> { reduceMotion = enabled; "reduce_motion" }
                "hideHeading" -> { hideHeading = enabled; "hide_heading" }
                "oledPixelShift" -> { oledPixelShift = enabled; "oled_pixel_shift" }
                else -> { subLyrics = enabled; "sub_lyrics" }
            }
            getSharedPreferences("appearance", Context.MODE_PRIVATE).edit().putBoolean(preference, enabled).apply()
        }
        "playerIdleEnabled" -> {
            val enabled = value.toBooleanStrictOrNull() ?: error("开关值无效")
            playerIdleEnabled = enabled
            getSharedPreferences("appearance", Context.MODE_PRIVATE).edit()
                .putBoolean("player_idle_enabled", enabled)
                .putInt("player_idle_duration", playerIdleMinutes)
                .putInt("player_idle_minutes", if (enabled) playerIdleMinutes else 0)
                .apply()
        }
        "playerIdleMinutes" -> {
            val minutes = value.toIntOrNull() ?: error("时长无效")
            require(minutes in AppPreferences.ALLOWED_IDLE_MINUTES_WITH_OFF) { "等待时长仅支持 3、5 或 10 分钟" }
            if (minutes == 0) {
                playerIdleEnabled = false
                getSharedPreferences("appearance", Context.MODE_PRIVATE).edit()
                    .putBoolean("player_idle_enabled", false)
                    .putInt("player_idle_minutes", 0)
                    .apply()
            } else {
                playerIdleMinutes = minutes
                getSharedPreferences("appearance", Context.MODE_PRIVATE).edit()
                    .putInt("player_idle_duration", minutes)
                    .putInt("player_idle_minutes", if (playerIdleEnabled) minutes else 0)
                    .apply()
            }
        }
        "playerIdleAction" -> {
            require(value in AppPreferences.ALLOWED_IDLE_ACTIONS) { "未知护屏模式" }
            playerIdleAction = value
            getSharedPreferences("appearance", Context.MODE_PRIVATE).edit().putString("player_idle_action", value).apply()
        }
        "developerMode" -> {
            val enabled = value.toBooleanStrictOrNull() ?: error("开关值无效")
            developerMode = enabled
            getSharedPreferences("appearance", Context.MODE_PRIVATE).edit().putBoolean("developer_mode", enabled).apply()
            if (!enabled) {
                plugins.client.setLocalConsoleCapture(false)
                if (settingsViewModel.state.value.section == "开发者诊断") {
                    settingsViewModel.open("关于")
                }
            }
        }
        "partyMode" -> {
            val enabled = value.toBooleanStrictOrNull() ?: error("开关值无效")
            val changed = partyMode != enabled
            partyMode = enabled
            if (enabled) {
                // Keep active Aurora Radio alive so guest requests interleave ahead of radio tracks.
                if (ActiveQueue.personalRadar != null) leavePersonalRadar()
            } else {
                partySearches.values.forEach { it.session.cancel() }
                partySearches.clear()
                partyRequesters.clear()
                partyRequesterClients.clear()
            }
            getSharedPreferences("playback", Context.MODE_PRIVATE).edit().putBoolean("party_mode", enabled).apply()
            if (changed) phoneSessions.onPartyModeChanged(enabled)
        }
        "lyricFontLevel" -> {
            require(value in AppPreferences.ALLOWED_LYRIC_FONT_LEVELS) { "未知歌词字号" }
            lyricFontLevel = value
            getSharedPreferences("appearance", Context.MODE_PRIVATE).edit().putString("lyric_font_level", value).apply()
        }
        "lyricLrclib", "lyricKugou", "lyricNetease", "lyricPluginSearch" -> {
            val enabled = value.toBooleanStrictOrNull() ?: error("开关值无效")
            val preference = when (key) {
                "lyricPluginSearch" -> { lyricPluginSearch = enabled; "plugin_search" }
                "lyricLrclib" -> { lyricLrclib = enabled; "lrclib" }
                "lyricKugou" -> { lyricKugou = enabled; "kugou" }
                else -> { lyricNetease = enabled; "netease" }
            }
            getSharedPreferences(LyricSourcePrefs.PREFS, Context.MODE_PRIVATE).edit().putBoolean(preference, enabled).apply()
            refreshLyricSources()
        }
        "pluginWorkerLimit" -> {
            val limit = value.toIntOrNull() ?: error("并发数无效")
            require(limit in 0..AppPreferences.MAX_WORKER_LIMIT) { "并发数应为 0～${AppPreferences.MAX_WORKER_LIMIT}" }
            pluginWorkerLimit = limit
            PluginWorkers.save(this, limit)
        }
        "autoUpdateSubscriptions" -> {
            val enabled = value.toBooleanStrictOrNull() ?: error("开关值无效")
            autoUpdateSubscriptions = enabled
            getSharedPreferences(tv.prism.sources.AppPlugins.PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(tv.prism.sources.AppPlugins.AUTO_UPDATE_PREF, enabled).apply()
            lifecycleScope.launch(Dispatchers.IO) { tv.prism.sources.AppPlugins.schedule(this@updatePreferenceImpl) }
        }
        "recommendationSource", "chartSource" -> {
            val plugin = plugins.state.value.plugins.firstOrNull { it.id == value && it.enabled } ?: error("音源不存在或已停用")
            val preference = if (key == "recommendationSource") {
                require(plugin.capabilities.recommendations) { "该音源不支持推荐" }
                recommendationPluginId = value
                "recommendation_plugin"
            } else {
                require(plugin.capabilities.charts) { "该音源不支持榜单" }
                chartPluginId = value
                "chart_plugin"
            }
            getSharedPreferences("home", Context.MODE_PRIVATE).edit().putString(preference, value).apply()
        }
        "radioSources" -> {
            val requested = value.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            val next = if (requested.isEmpty()) {
                emptySet()
            } else {
                val eligibleIds = plugins.state.value.plugins
                    .filter { it.enabled && it.supportsRadioSources() }
                    .mapTo(HashSet()) { it.id }
                val valid = requested.intersect(eligibleIds)
                require(valid.isNotEmpty()) { "所选音源不存在、已停用或不支持电台内容" }
                valid
            }
            radioSourceIds = next
            radioSheets.clear()
            discoverySession.radioCoordinator.resetSession()
            getSharedPreferences("home", Context.MODE_PRIVATE).edit()
                .putStringSet("radio_sources", next.toHashSet()).apply()
        }
        else -> error("未知设置项")
    }
}

internal fun MainActivity.toggleHomeShelfImpl(id: String) {
    homeShelfHidden = if (id in homeShelfHidden) homeShelfHidden - id else homeShelfHidden + id
    getSharedPreferences("home", Context.MODE_PRIVATE).edit()
        .putStringSet("hidden_shelves", homeShelfHidden.toHashSet()).apply()
}

internal fun MainActivity.setLocalConsoleCaptureImpl(enabled: Boolean) {
    val effective = developerMode && enabled
    plugins.client.setLocalConsoleCapture(effective)
}

internal fun MainActivity.buildPlaybackDiagnosticsSnapshotImpl(): PlaybackDiagnosticsSnapshot {
    val original = queue.getOrNull(queueIndex)
    val active = playbackSong()
    val isSub = original != null && active != null && active.key != original.key
    val route = when {
        original == null -> "无"
        isSub && active!!.pluginId != original.pluginId -> "${original.sourceLabel} -> ${active.sourceLabel}"
        isSub -> "${original.sourceLabel} (替代曲目)"
        else -> original.sourceLabel
    }
    val tier = playingQuality.ifBlank { if (original != null) tierFor(active) else "" }
    val loudnessSnap = loudnessDiagnostics ?: tv.prism.playback.LoudnessProcessingSnapshot(
        enabled = loudnessNormalization,
        status = if (loudnessNormalization) tv.prism.playback.LoudnessDiagnosticStatus.WAITING_METADATA
        else tv.prism.playback.LoudnessDiagnosticStatus.DISABLED,
        targetLufs = loudnessTargetLufs,
    )
    return PlaybackDiagnosticsSnapshot(
        phase = playbackPhase.name,
        isPlaying = playing && playbackState != Player.STATE_IDLE && playbackState != Player.STATE_ENDED,
        isSubstituteSource = isSub,
        sourceRoute = route,
        qualityTier = tier,
        audioFormat = audioFormatSnapshot,
        loudness = loudnessSnap,
    )
}

internal suspend fun MainActivity.buildDiagnosticsReportMarkdownImpl(displayProfileOverride: String? = null): String {
    val playbackSnap = buildPlaybackDiagnosticsSnapshot()
    val pluginList = plugins.state.value.plugins
    return withContext(Dispatchers.IO) {
        val env = DiagnosticsCollector.collectEnvironment(applicationContext, displayProfileOverride)
        val mem = DiagnosticsCollector.collectMemoryAndCache(applicationContext)
        val pluginSummaries = DiagnosticsCollector.summarizePlugins(pluginList, RuntimeDiagnostics)
        DiagnosticReportBuilder.buildMarkdown(
            environment = env,
            plugins = pluginSummaries,
            playback = playbackSnap,
            memory = mem,
            events = RuntimeDiagnostics.eventsSnapshot(),
        )
    }
}

internal fun MainActivity.applyAppPreferencesImpl(prefs: AppPreferencesSnapshot, onPartyChanged: Boolean) {
    quality = prefs.quality
    setAutoSourceFallback(prefs.autoSourceFallback, persist = false)
    autoResume = prefs.autoResume
    loudnessNormalization = prefs.loudnessNormalization
    loudnessTargetLufs = prefs.loudnessTargetLufs
    syncSessionLoudnessConfig()
    playMode = prefs.playMode
    customThemeHue = prefs.customThemeHue
    customThemeUnlocked = prefs.customThemeUnlocked
    theme = prefs.theme
    galleryStyle = prefs.galleryStyle
    showMiniLyrics = prefs.showMiniLyrics
    reduceMotion = prefs.reduceMotion
    oledPixelShift = prefs.oledPixelShift
    playerIdleEnabled = prefs.playerIdleEnabled
    playerIdleMinutes = prefs.playerIdleMinutes
    playerIdleAction = prefs.playerIdleAction
    developerMode = prefs.developerMode
    if (!developerMode && isPluginsInitialized) {
        plugins.client.setLocalConsoleCapture(false)
        if (settingsViewModel.state.value.section == "开发者诊断") {
            settingsViewModel.open("关于")
        }
    }
    val previousPartyMode = partyMode
    partyMode = prefs.partyMode
    if (!partyMode) {
        partySearches.values.forEach { it.session.cancel() }
        partySearches.clear()
        partyRequesters.clear()
        partyRequesterClients.clear()
    }
    if (onPartyChanged && previousPartyMode != partyMode) {
        phoneSessions.onPartyModeChanged(partyMode)
    }
    lyricFontLevel = prefs.lyricFontLevel
    hideHeading = prefs.hideHeading
    subLyrics = prefs.subLyrics
    lyricPluginSearch = prefs.lyricPluginSearch
    lyricLrclib = prefs.lyricLrclib
    lyricKugou = prefs.lyricKugou
    lyricNetease = prefs.lyricNetease
    pluginWorkerLimit = prefs.pluginWorkerLimit
    autoUpdateSubscriptions = prefs.autoUpdateSubscriptions
    homeShelfHidden = prefs.homeShelfHidden
    recommendationPluginId = prefs.recommendationPluginId
    chartPluginId = prefs.chartPluginId
    radioSourceIds = prefs.radioSourceIds
}

/* After a backup restore the phone session must survive, so instead of recreate()
   the preference-backed state is read again in place. */
internal fun MainActivity.reloadBackedStateImpl() {
    val previousPlayMode = playMode
    clearPreload()
    recoveryMemory = null
    songTier.clear()
    unsupportedTiers.clear()
    pinnedSources.reload()
    collectionProgress.clearAll()
    AppPreferences.purgeLegacyDisplayPreferences(this)
    applyAppPreferences(AppPreferences.load(this), onPartyChanged = true)
    if (playMode !in setOf(tv.prism.playback.PlaybackMode.SEQUENTIAL, tv.prism.playback.PlaybackMode.SHUFFLE)) {
        leavePersonalRadar()
    }
    if (partyMode) {
        leavePersonalRadar()
    }
    if (!ActiveQueue.radio && queue.isNotEmpty()) {
        if (playMode == tv.prism.playback.PlaybackMode.SHUFFLE && previousPlayMode != tv.prism.playback.PlaybackMode.SHUFFLE) {
            ActiveQueue.order = ActiveQueue.order.randomized(queueIndex)
        } else if (playMode != tv.prism.playback.PlaybackMode.SHUFFLE && previousPlayMode == tv.prism.playback.PlaybackMode.SHUFFLE) {
            ActiveQueue.order = tv.prism.playback.PlaybackOrder().updated(
                queue.map { it.key },
                queue.indices.map { ActiveQueue.entryIdAt(it).orEmpty() },
            )
        }
    }
    syncSessionQueueState()
    refreshLyricSources()
    lyricCalibrationMs = playbackSong()?.let { LyricCalibration.load(this, it.key) } ?: 0L
    searchHistory = loadSearchHistory()
    recentArtists = loadRecentArtists()
    artistMetadataCache.clear()
    searchSession.reloadLatencies()
    SourcePlatforms.initialize(this)
    lifecycleScope.launch(Dispatchers.IO) { tv.prism.sources.AppPlugins.schedule(this@reloadBackedStateImpl) }
}

/* History is kept per search type so 歌手 searches don't suggest 歌曲 terms.
   One JSON object under the old "history" key; a plain array there is the
   pre-type history, which belongs to 歌曲. */
internal fun MainActivity.loadSearchHistoryImpl(): Map<String, List<String>> = runCatching {
    val stored = AppPreferences.safeString(searchPreferences, "history", "[]")
    runCatching {
        val root = JSONObject(stored)
        root.keys().asSequence().associateWith { key ->
            root.optJSONArray(key)?.let { a ->
                (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }.take(30)
            } ?: emptyList()
        }
    }.getOrElse {
        val legacy = JSONArray(stored)
        mapOf("music" to (0 until legacy.length()).map { legacy.optString(it) }.filter { it.isNotBlank() }.take(30))
    }
}.getOrDefault(emptyMap())

internal fun MainActivity.loadRecentArtistsImpl(): List<SavedSubject> = runCatching {
    val rows = JSONArray(AppPreferences.safeString(searchPreferences, "recent_artists", "[]"))
    (0 until minOf(rows.length(), 8)).mapNotNull { i ->
        val row = rows.optJSONObject(i) ?: return@mapNotNull null
        val data = row.optJSONObject("data") ?: return@mapNotNull null
        SavedSubject(row.getString("pluginId"), "artist", data, row.optString("sourceName"))
    }
}.getOrDefault(emptyList())

internal fun MainActivity.saveRecentArtistsImpl(artists: List<SavedSubject>) {
    recentArtists = artists
    val rows = JSONArray()
    artists.forEach { rows.put(JSONObject().put("pluginId", it.pluginId).put("data", it.data)
        .put("sourceName", it.sourceName)) }
    searchPreferences.edit().putString("recent_artists", rows.toString()).apply()
}

internal fun MainActivity.saveSearchHistoryImpl() {
    val root = JSONObject()
    searchHistory.forEach { (type, terms) -> root.put(type, JSONArray(terms)) }
    searchPreferences.edit().putString("history", root.toString()).apply()
}

internal fun searchTypeChoicesImpl(active: List<Plugin>): List<Pair<String, String>> =
    availableSearchTypes(active)

internal fun MainActivity.searchSavedSubjectFallbackImpl(subject: SavedSubject) {
    val title = subject.title.trim()
    if (title.isBlank()) {
        status = "所属音源未安装，无法打开详情"
        return
    }
    val active = plugins.state.value.plugins.filter { it.enabled }
    if (active.isEmpty()) {
        status = "当前没有已启用的音源，请先在设置中启用音源"
        return
    }
    val desiredType = when (subject.kind) {
        "artist" -> "artist"
        "album" -> "album"
        else -> "sheet"
    }
    val resolvedType = if (active.any { it.supportsSearchType(desiredType) }) {
        desiredType
    } else {
        availableSearchTypes(active).firstOrNull()?.first ?: "music"
    }
    val artistHint = subject.data.optString("artist").trim()
    val query = if (subject.kind == "album" && artistHint.isNotBlank() && artistHint != "未知歌手") {
        "$artistHint $title"
    } else {
        title
    }
    playerOpen = false
    searchViewModel.editDraft(query)
    searchType = resolvedType
    page = "search"
    status = "原音源不可用，已切换为搜索「$title」"
    if (!busy || searchSession.isRunning) search(query, navigating = true)
}

internal fun MainActivity.openSavedSubjectImpl(subject: SavedSubject, originFocus: String = "") {
    val installed = plugins.state.value.plugins.firstOrNull { it.id == subject.pluginId }
    if (installed != null && !installed.enabled) {
        status = "音源「${installed.displayName}」已停用，请先在设置中启用"
        return
    }
    if (installed != null) {
        openBrowse(installed, subject.data, subject.kind, originFocus = originFocus)
        return
    }
    searchSavedSubjectFallbackImpl(subject)
}
