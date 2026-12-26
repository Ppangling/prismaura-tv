package tv.prism.remote

import java.io.Reader
import tv.prism.library.LibraryDocument
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import tv.prism.library.MusicFreeBackup
import tv.prism.library.MusicFreeImportResult
import tv.prism.library.SavedSubject
import tv.prism.library.Song
import tv.prism.playback.collectionSummary
import tv.prism.sources.MAX_SUBJECT_PAGE_SONGS
import tv.prism.sources.AccountFeedCacheExpiredException
import tv.prism.sources.AccountFeedPage
import tv.prism.sources.AccountFeedType
import tv.prism.sources.AccountPlaylistItem
import tv.prism.sources.ArtworkUrls
import tv.prism.sources.Plugin
import tv.prism.sources.Plugins
import tv.prism.sources.SyncResult
import tv.prism.sources.clearAccountInfo
import tv.prism.sources.fetchAccountInfo
import tv.prism.sources.isCredentialKey
import tv.prism.sources.mergePagedItems

internal class PhoneRemoteCommands(
    private val isRestoring: () -> Boolean,
    private val isPartyMode: () -> Boolean = { false },
    private val playback: Playback,
    private val search: Search,
    private val sources: Sources,
    private val app: App,
    val accountFeeds: AccountFeeds? = null,
    private val lyricSearch: PhoneLyricSearch? = null,
) {
    data class Playback(
        val toggle: () -> Unit,
        val step: (Int) -> Unit,
        val favorite: () -> Unit,
        val seek: (Long) -> Unit,
        val favoriteTarget: ((key: String, entryId: String, mvActive: Boolean) -> Unit)? = null,
        val seekTarget: ((positionMs: Long, key: String, entryId: String, mvActive: Boolean) -> Unit)? = null,
        val playQueueItem: (index: Int, key: String) -> Unit,
        val queuePage: (Int) -> Unit,
        val removeQueue: (clientId: String, index: Int, key: String) -> Unit = { _, _, _ -> },
        val moveQueueEntry: ((index: Int, key: String, entryId: String, next: Boolean) -> Unit)? = null,
        val playQueueEntry: ((index: Int, key: String, entryId: String) -> Unit)? = null,
        val removeQueueEntry: ((clientId: String, index: Int, key: String, entryId: String) -> Unit)? = null,
        val availableQualities: () -> List<String> = { emptyList() },
        val quality: (String) -> Unit,
        val mv: ((Boolean) -> Unit)? = null,
        val mvAction: ((String) -> Unit)? = null,
        val queuePageForClient: ((clientId: String, offset: Int) -> Unit)? = null,
    )

    data class Search(
        val start: (clientId: String, query: String) -> Unit,
        val select: (clientId: String, generation: Int, key: String, play: Boolean, next: Boolean, guest: String) -> Unit,
        val more: (clientId: String) -> Unit,
        val type: (String) -> Unit,
        val source: (clientId: String, id: String) -> Unit,
        val selectWithResult: ((clientId: String, generation: Int, key: String, play: Boolean, next: Boolean, guest: String, entryId: String?) -> JSONObject?)? = null,
        val submit: ((clientId: String, request: JSONObject) -> Int)? = null,
        val resolveSubject: ((request: JSONObject) -> SavedSubject?)? = null,
    )

    data class App(
        val preference: (key: String, value: String) -> Unit,
        val toggleMiniLyrics: () -> Unit,
        val homeShelf: (id: String, visible: Boolean) -> Unit,
        val showPlayer: (Boolean) -> Unit,
        val page: (String) -> Unit,
        val backup: suspend (includeCredentials: Boolean) -> LibraryDocument,
        val requestRestore: suspend (Reader) -> String?,
        val importMusicFree: (suspend (String) -> MusicFreeImportResult)? = null,
    )

    data class AccountSheetPage(
        val title: String,
        val subtitle: String,
        val artwork: String,
        val songs: List<Song>,
        val page: Int,
        val hasMore: Boolean,
        val truncated: Boolean = false,
        val total: Int = 0,
    )

    data class AccountFeeds(
        val resolvePlugin: (pluginId: String) -> Plugin?,
        val revisionOf: (plugin: Plugin) -> String,
        val sessionRevisionOf: (plugin: Plugin) -> String = revisionOf,
        val fetchFeed: suspend (plugin: Plugin, type: AccountFeedType, append: Boolean, forceRefresh: Boolean, basePage: AccountFeedPage?) -> AccountFeedPage,
        val fetchSubjectPage: suspend (plugin: Plugin, kind: String, rawItem: JSONObject, page: Int) -> AccountSheetPage,
        val openSubjectOnTv: (plugin: Plugin, kind: String, rawItem: JSONObject) -> Unit,
        val playSingle: (song: Song) -> Unit,
        val playCollection: (songs: List<Song>, shuffle: Boolean) -> Unit,
        val enqueueSong: (song: Song, next: Boolean) -> Boolean,
        val playSubject: (Plugin, String, JSONObject, AccountSheetPage, Boolean) -> Unit =
            { _, _, _, page, shuffle -> playCollection(page.songs, shuffle) },
        val playPersonalRadar: (plugin: Plugin, songs: List<Song>, startIndex: Int, loadedPage: Int, hasMore: Boolean, shuffle: Boolean) -> Unit = { _, songs, startIndex, _, _, shuffle ->
            if (shuffle || startIndex <= 0) playCollection(songs, shuffle) else playSingle(songs[startIndex])
        },
    )

    private sealed class FeedTokenEntry {
        abstract val pluginId: String
        abstract val revision: String
        abstract val feedPage: AccountFeedPage?

        class Playlists(
            override val pluginId: String,
            override val revision: String,
            val playlists: List<AccountPlaylistItem>,
            override val feedPage: AccountFeedPage? = null,
        ) : FeedTokenEntry()

        class Tracks(
            override val pluginId: String,
            override val revision: String,
            val songs: List<Song>,
            val sourceRawItem: JSONObject? = null,
            val subjectKind: String = "sheet",
            val title: String = "",
            val subtitle: String = "",
            val artwork: String = "",
            val feedType: AccountFeedType? = null,
            val loadedPage: Int = 1,
            val hasMore: Boolean = false,
            val partial: Boolean = false,
            val total: Int = 0,
            override val feedPage: AccountFeedPage? = null,
        ) : FeedTokenEntry()
    }

    private val feedTokenLock = Any()
    private val feedTokenRandom = SecureRandom()
    private val feedTokens = LinkedHashMap<String, FeedTokenEntry>(64, 0.75f, true)

    private sealed class TokenLookup {
        class Found(val plugin: Plugin, val entry: FeedTokenEntry) : TokenLookup()
        class Failed(val errorJson: String) : TokenLookup()
    }

    private fun storeFeedToken(entry: FeedTokenEntry, existingToken: String? = null): String = synchronized(feedTokenLock) {
        val token = existingToken?.takeIf { it.isNotBlank() } ?: ByteArray(12).also { feedTokenRandom.nextBytes(it) }
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        feedTokens[token] = entry
        // Large single-page sources must not increase the aggregate retention budget.
        fun retainedSongs() = feedTokens.values.sumOf { (it as? FeedTokenEntry.Tracks)?.songs?.size ?: 0 }
        while (feedTokens.size > MAX_FEED_TOKENS || retainedSongs() > MAX_FEED_TOKENS * SHEET_WINDOW) {
            val eldest = feedTokens.entries.iterator().next().key
            feedTokens.remove(eldest)
        }
        token
    }

    private fun getFeedToken(token: String): FeedTokenEntry? = synchronized(feedTokenLock) {
        feedTokens[token]
    }

    private fun removeFeedToken(token: String) = synchronized(feedTokenLock) {
        feedTokens.remove(token)
    }

    private fun feedError(message: String, code: String? = null): String =
        JSONObject()
            .put("ok", false)
            .apply { if (!code.isNullOrBlank()) put("code", code) }
            .put("error", message)
            .put("message", message)
            .toString()

    private fun resolveValidToken(feeds: AccountFeeds, token: String): TokenLookup {
        if (token.isBlank()) return TokenLookup.Failed(feedError(TOKEN_EXPIRED_ERROR, CODE_TOKEN_EXPIRED))
        val entry = getFeedToken(token)
            ?: return TokenLookup.Failed(feedError(TOKEN_EXPIRED_ERROR, CODE_TOKEN_EXPIRED))
        val plugin = feeds.resolvePlugin(entry.pluginId)
        if (plugin == null || !plugin.enabled || feeds.sessionRevisionOf(plugin) != entry.revision) {
            removeFeedToken(token)
            return TokenLookup.Failed(feedError(STALE_FEED_ERROR, CODE_SESSION_CHANGED))
        }
        return TokenLookup.Found(plugin, entry)
    }

    private fun playlistItemsJson(playlists: List<AccountPlaylistItem>): JSONArray =
        JSONArray().also { arr ->
            playlists.forEachIndexed { index, item ->
                arr.put(
                    JSONObject()
                        .put("index", index)
                        .put("id", item.id)
                        .put("title", item.title)
                        .put("artist", item.artist)
                        .putRemoteArtwork(listOf(item.artwork), ArtworkUrls.Size.PLAYLIST)
                        .put("worksNum", item.worksNum ?: JSONObject.NULL)
                        .put("description", item.description),
                )
            }
        }

    private fun trackItemsJson(songs: List<Song>, offset: Int = 0): JSONArray =
        JSONArray().also { arr ->
            songs.forEachIndexed { index, song ->
                arr.put(
                    JSONObject()
                        .put("index", offset + index)
                        .put("key", song.key)
                        .put("title", song.title)
                        .put("artist", song.artist)
                        .put("album", song.album)
                        .putRemoteArtwork(listOf(song.artwork), ArtworkUrls.Size.THUMBNAIL)
                        .put("duration", song.durationLabel)
                        .put("hasMv", song.hasMv),
                )
            }
        }

    private suspend fun handleAccountFeed(value: String): String {
        val feeds = accountFeeds ?: return feedError("当前暂不支持账号内容")
        val payload = withContext(Dispatchers.Default) { JSONObject(value) }
        val pluginId = payload.optString("id").trim()
        val type = AccountFeedType.parse(payload.optString("kind")) ?: return feedError("未知账号内容类型")
        val append = payload.optBoolean("append", false)
        val refresh = payload.optBoolean("refresh", false)
        val existingToken = payload.optString("token").trim()
        val preflight = withContext(Dispatchers.Main) {
            val plugin = feeds.resolvePlugin(pluginId)
                ?: return@withContext Result.failure<Triple<Plugin, Pair<String, String>, AccountFeedPage?>>(IllegalStateException("音源不存在"))
            if (!plugin.enabled) {
                return@withContext Result.failure(IllegalStateException("该音源已停用，请先启用"))
            }
            if (!type.isSupportedBy(plugin.capabilities)) {
                return@withContext Result.failure(IllegalStateException("该音源不支持${type.title}"))
            }
            val expectedSessionRevision = feeds.sessionRevisionOf(plugin)
            val expectedCacheRevision = feeds.revisionOf(plugin)
            val basePage = if (append && existingToken.isNotEmpty()) {
                getFeedToken(existingToken)?.feedPage?.takeIf { it.pluginId == plugin.id && it.type == type }
            } else null
            Result.success(Triple(plugin, expectedSessionRevision to expectedCacheRevision, basePage))
        }
        val (plugin, revisions, basePage) = preflight.getOrElse {
            return feedError(it.message ?: "加载失败", CODE_SESSION_CHANGED)
        }
        val (expectedSessionRevision, expectedCacheRevision) = revisions
        val page = try {
            feeds.fetchFeed(plugin, type, append, refresh, basePage)
        } catch (e: CancellationException) {
            throw e
        } catch (e: AccountFeedCacheExpiredException) {
            return feedError(e.message?.takeIf { it.isNotBlank() } ?: CACHE_EXPIRED_ERROR, CODE_CACHE_EXPIRED)
        } catch (e: Exception) {
            return feedError(e.message?.takeIf { it.isNotBlank() } ?: "加载失败")
        }
        val commit = withContext(Dispatchers.Main) {
            val latest = feeds.resolvePlugin(plugin.id)
            if (latest == null || !latest.enabled || !type.isSupportedBy(latest.capabilities) ||
                feeds.sessionRevisionOf(latest) != expectedSessionRevision
            ) {
                return@withContext Pair<String, String?>(STALE_FEED_ERROR, CODE_SESSION_CHANGED)
            }
            if (feeds.revisionOf(latest) != expectedCacheRevision ||
                (page.revision.isNotBlank() && page.revision != expectedCacheRevision)
            ) {
                return@withContext Pair<String, String?>(CACHE_EXPIRED_ERROR, CODE_CACHE_EXPIRED)
            }
            val token = if (type.isPlaylistFeed) {
                storeFeedToken(
                    FeedTokenEntry.Playlists(
                        pluginId = latest.id,
                        revision = expectedSessionRevision,
                        playlists = page.playlists,
                        feedPage = page,
                    ),
                )
            } else {
                storeFeedToken(
                    FeedTokenEntry.Tracks(
                        pluginId = latest.id,
                        revision = expectedSessionRevision,
                        songs = page.songs,
                        title = type.title,
                        feedType = type,
                        loadedPage = page.loadedPage,
                        hasMore = page.hasMore,
                        feedPage = page,
                    ),
                )
            }
            Pair(token, latest.displayName)
        }
        if (commit.second == CODE_SESSION_CHANGED || commit.second == CODE_CACHE_EXPIRED) {
            return feedError(commit.first, commit.second)
        }
        val token = commit.first
        val latestDisplayName = commit.second.orEmpty()
        return withContext(Dispatchers.Default) {
            JSONObject()
                .put("ok", true)
                .put("kind", type.wireValue)
                .put("title", type.title)
                .put("pluginId", plugin.id)
                .put("pluginName", latestDisplayName)
                .put("isPlaylist", type.isPlaylistFeed)
                .put("token", token)
                .put("page", page.loadedPage)
                .put("isEnd", !page.hasMore)
                .put("items", if (type.isPlaylistFeed) playlistItemsJson(page.playlists) else trackItemsJson(page.songs))
                .toString()
        }
    }

    // Only the host may supply the raw plugin item. A phone sends a search reference or an existing token.
    private fun resolveSubject(feeds: AccountFeeds, payload: JSONObject): TokenLookup {
        val sheetToken = payload.optString("sheetToken").trim()
        if (sheetToken.isNotEmpty()) return resolveValidToken(feeds, sheetToken)
        val reference = payload.optJSONObject("search")
        if (reference != null) {
            val subject = search.resolveSubject?.invoke(reference)
                ?: return TokenLookup.Failed(feedError("搜索结果已更新，请重新搜索"))
            val plugin = feeds.resolvePlugin(subject.pluginId)?.takeIf { it.enabled }
                ?: return TokenLookup.Failed(feedError("音源已停用或移除"))
            val capability = when (subject.kind) {
                "artist" -> "artistWorks"
                "album" -> "albumInfo"
                else -> "sheetInfo"
            }
            if (!plugin.capabilities.has(capability)) {
                return TokenLookup.Failed(feedError("此音源不支持查看${subject.kindLabel}曲目"))
            }
            return TokenLookup.Found(plugin, FeedTokenEntry.Tracks(
                pluginId = plugin.id, revision = feeds.sessionRevisionOf(plugin), songs = emptyList(),
                sourceRawItem = subject.data, subjectKind = subject.kind, title = subject.title,
                artwork = subject.artwork, loadedPage = 0,
            ))
        }
        return resolveValidToken(feeds, payload.optString("token").trim())
    }

    private suspend fun handleAccountFeedSheet(value: String): String {
        val feeds = accountFeeds ?: return feedError("当前暂不支持账号内容")
        val payload = withContext(Dispatchers.Default) { JSONObject(value) }
        val sheetToken = payload.optString("sheetToken").trim()
        val resolved = when (val lookup = withContext(Dispatchers.Main) { resolveSubject(feeds, payload) }) {
            is TokenLookup.Found -> lookup
            is TokenLookup.Failed -> return lookup.errorJson
        }
        val plugin = resolved.plugin
        val entry = when (val source = resolved.entry) {
            is FeedTokenEntry.Tracks -> {
                if (sheetToken.isEmpty() && !payload.has("search")) return feedError(TOKEN_EXPIRED_ERROR, CODE_TOKEN_EXPIRED)
                source
            }
            is FeedTokenEntry.Playlists -> {
                if (sheetToken.isNotEmpty()) return feedError(TOKEN_EXPIRED_ERROR, CODE_TOKEN_EXPIRED)
                val item = source.playlists.getOrNull(payload.optInt("itemIndex", -1)) ?: return feedError("歌单已失效，请刷新")
                FeedTokenEntry.Tracks(
                    pluginId = plugin.id, revision = source.revision, songs = emptyList(),
                    sourceRawItem = withContext(Dispatchers.Default) { item.copyRaw() },
                    title = item.title, subtitle = item.artist, total = item.worksNum ?: 0,
                    artwork = item.artwork, loadedPage = 0,
                )
            }
        }
        val original = entry.sourceRawItem ?: return feedError(TOKEN_EXPIRED_ERROR, CODE_TOKEN_EXPIRED)
        val offset = payload.optInt("offset", 0)
        if (offset !in 0..entry.songs.size) return feedError("歌单已变化，请重新打开")
        if (sheetToken.isNotEmpty() && payload.has("offset") && offset < entry.songs.size) {
            return withContext(Dispatchers.Default) { sheetResponse(entry, sheetToken, offset) }
        }
        val page = entry.loadedPage + 1
        if (entry.loadedPage > 0 && !entry.hasMore) return feedError("没有更多歌曲")
        val result = try {
            val raw = withContext(Dispatchers.Default) { JSONObject(original.toString()) }
            feeds.fetchSubjectPage(plugin, entry.subjectKind, raw, page)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return feedError(e.message?.takeIf { it.isNotBlank() } ?: "加载曲目失败")
        }
        val valid = withContext(Dispatchers.Main) {
            val latest = feeds.resolvePlugin(plugin.id)
            !isPartyMode() && latest != null && latest.enabled && feeds.sessionRevisionOf(latest) == entry.revision
        }
        if (!valid) {
            removeFeedToken(sheetToken.ifEmpty { payload.optString("token").trim() })
            return feedError(STALE_FEED_ERROR, CODE_SESSION_CHANGED)
        }
        return withContext(Dispatchers.Default) {
            val merged = mergePagedItems(entry.songs, result.songs, page > 1 && entry.loadedPage > 0,
                result.hasMore, keyOf = { it.key }, maxItems = MAX_SUBJECT_PAGE_SONGS)
            val tracks = FeedTokenEntry.Tracks(
                pluginId = plugin.id, revision = entry.revision, songs = merged.items,
                sourceRawItem = original, subjectKind = entry.subjectKind,
                title = result.title.ifBlank { entry.title }, subtitle = result.subtitle.ifBlank { entry.subtitle },
                artwork = result.artwork.ifBlank { entry.artwork }, loadedPage = result.page, hasMore = merged.hasMore,
                partial = entry.partial || result.truncated || merged.truncated,
                total = result.total.takeIf { it > 0 } ?: entry.total,
            )
            sheetResponse(tracks, storeFeedToken(tracks, sheetToken), offset)
        }
    }

    private fun sheetResponse(tracks: FeedTokenEntry.Tracks, token: String, offset: Int): String {
        val end = minOf(tracks.songs.size, offset + SHEET_WINDOW)
        val summary = collectionSummary(tracks.songs, tracks.hasMore || tracks.partial, tracks.total)
        return JSONObject().put("ok", true)
            .put("sheetToken", token)
            .put("title", tracks.title).put("subtitle", tracks.subtitle).put("summary", summary)
            .putRemoteArtwork(listOf(tracks.artwork), ArtworkUrls.Size.PLAYLIST)
            .put("page", tracks.loadedPage).put("isEnd", end == tracks.songs.size && !tracks.hasMore)
            .put("offset", offset).put("items", trackItemsJson(tracks.songs.subList(offset, end), offset))
            .toString()
    }

    private fun handleAccountFeedOpenSheet(value: String): String {
        val feeds = accountFeeds ?: return feedError("当前暂不支持账号内容")
        val payload = JSONObject(value)
        val sheetToken = payload.optString("sheetToken").trim()
        if (sheetToken.isNotEmpty()) {
            val resolved = when (val lookup = resolveValidToken(feeds, sheetToken)) {
                is TokenLookup.Found -> lookup
                is TokenLookup.Failed -> return lookup.errorJson
            }
            val entry = resolved.entry
            if (entry !is FeedTokenEntry.Tracks || entry.sourceRawItem == null) {
                return feedError(TOKEN_EXPIRED_ERROR, CODE_TOKEN_EXPIRED)
            }
            feeds.openSubjectOnTv(resolved.plugin, entry.subjectKind, JSONObject(entry.sourceRawItem.toString()))
            return JSONObject().put("ok", true).put("message", "已在电视打开详情").toString()
        }
        val token = payload.optString("token").trim()
        val itemIndex = payload.optInt("itemIndex", -1)
        val resolved = when (val lookup = resolveValidToken(feeds, token)) {
            is TokenLookup.Found -> lookup
            is TokenLookup.Failed -> return lookup.errorJson
        }
        val entry = resolved.entry
        if (entry !is FeedTokenEntry.Playlists) return feedError(TOKEN_EXPIRED_ERROR, CODE_TOKEN_EXPIRED)
        val item = entry.playlists.getOrNull(itemIndex) ?: return feedError("歌单已失效，请刷新")
        feeds.openSubjectOnTv(resolved.plugin, "sheet", item.copyRaw())
        return JSONObject().put("ok", true).put("message", "已在电视打开详情").toString()
    }

    private fun handleAccountFeedPlay(value: String): String {
        val feeds = accountFeeds ?: return feedError("当前暂不支持账号内容")
        val payload = JSONObject(value)
        val token = payload.optString("token").trim()
        val resolved = when (val lookup = resolveValidToken(feeds, token)) {
            is TokenLookup.Found -> lookup
            is TokenLookup.Failed -> return lookup.errorJson
        }
        val plugin = resolved.plugin
        val entry = resolved.entry
        if (entry !is FeedTokenEntry.Tracks) return feedError(TOKEN_EXPIRED_ERROR, CODE_TOKEN_EXPIRED)
        if (payload.optBoolean("playAll", false)) {
            if (entry.songs.isEmpty()) return feedError("暂无可播放歌曲")
            val shuffle = payload.optBoolean("shuffle", false)
            if (entry.feedType == AccountFeedType.PERSONAL_RADAR) {
                feeds.playPersonalRadar(
                    plugin,
                    entry.songs,
                    if (shuffle) entry.songs.indices.random() else 0,
                    entry.loadedPage,
                    entry.hasMore,
                    shuffle,
                )
                return JSONObject()
                    .put("ok", true)
                    .put("message", if (shuffle) "已开始随机播放私人雷达" else "已开始播放私人雷达（自动续曲）")
                    .toString()
            }
            if (entry.sourceRawItem != null) {
                val page = AccountSheetPage(
                    entry.title, entry.subtitle, entry.artwork, entry.songs, entry.loadedPage,
                    hasMore = entry.hasMore, truncated = entry.partial, total = entry.total,
                )
                feeds.playSubject(plugin, entry.subjectKind, entry.sourceRawItem, page, shuffle)
            } else feeds.playCollection(entry.songs, shuffle)
            val message = when {
                entry.hasMore || entry.partial -> "已加入 ${entry.songs.size} 首" + if (shuffle) " · 随机播放" else ""
                shuffle -> "已开始随机播放"
                else -> "已开始播放全部"
            }
            return JSONObject().put("ok", true).put("message", message).toString()
        }
        val index = payload.optInt("index", -1)
        val song = entry.songs.getOrNull(index) ?: return feedError("歌曲已失效，请刷新")
        if (entry.feedType == AccountFeedType.PERSONAL_RADAR) {
            feeds.playPersonalRadar(plugin, entry.songs, index, entry.loadedPage, entry.hasMore, false)
            return JSONObject().put("ok", true).put("message", "正在播放私人雷达：${song.title}").toString()
        }
        feeds.playSingle(song)
        return JSONObject().put("ok", true).put("message", "正在播放：${song.title}").toString()
    }

    private fun handleAccountFeedQueue(value: String): String {
        val feeds = accountFeeds ?: return feedError("当前暂不支持账号内容")
        val payload = JSONObject(value)
        val token = payload.optString("token").trim()
        val resolved = when (val lookup = resolveValidToken(feeds, token)) {
            is TokenLookup.Found -> lookup
            is TokenLookup.Failed -> return lookup.errorJson
        }
        val entry = resolved.entry
        if (entry !is FeedTokenEntry.Tracks) return feedError(TOKEN_EXPIRED_ERROR, CODE_TOKEN_EXPIRED)
        val index = payload.optInt("index", -1)
        val song = entry.songs.getOrNull(index) ?: return feedError("歌曲已失效，请刷新")
        val next = payload.optBoolean("next", false)
        val added = feeds.enqueueSong(song, next)
        val msg = when {
            !added -> "这首歌已是当前曲目"
            next -> "已设为下一首：${song.title}"
            else -> "已添加到播放队列：${song.title}"
        }
        return JSONObject().put("ok", true).put("message", msg).toString()
    }

    suspend fun execute(clientId: String, raw: String): String = try {
        val request = withContext(Dispatchers.Default) { JSONObject(raw) }
        val type = request.optString("type")
        val value = request.optString("value").trim()
        checkAllowed(type)
        dispatch(clientId, type, value)
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        JSONObject().put("ok", false).put("error", error.message ?: "操作失败").toString()
    }

    private suspend fun checkAllowed(type: String) = withContext(Dispatchers.Main) {
        check(!isRestoring()) { "正在恢复备份，请稍候" }
        if (isPartyMode() && type !in partyAllowedCommands) {
            error("聚会点歌模式已开启，仅支持搜索点歌与查看队列")
        }
    }

    suspend fun exportBackup(value: String): LibraryDocument {
        checkAllowed("backup")
        val includeCredentials = when (value) {
            "", "0", "false" -> false
            "1", "true" -> true
            else -> JSONObject(value).optBoolean("includeCredentials", false)
        }
        val root = app.backup(includeCredentials)
        checkAllowed("backup")
        return root
    }

    suspend fun execute(raw: String): String = execute("", raw)

    private suspend fun requestRestore(input: Reader): String {
        val message = app.requestRestore(input)
        return JSONObject().put("ok", true).apply {
            if (!message.isNullOrBlank()) {
                put("pendingConfirmation", true)
                put("message", message)
            }
        }.toString()
    }

    suspend fun restoreNativeBackup(raw: Reader): PhoneHttpResponse {
        val blockedResponse = withContext(Dispatchers.Main) {
            when {
                isPartyMode() -> PhoneHttpResponse(
                    403,
                    JSONObject()
                        .put("ok", false)
                        .put("code", "PARTY_MODE")
                        .put("error", "聚会点歌模式已开启，禁止恢复备份")
                        .toString(),
                )
                isRestoring() -> PhoneHttpResponse(
                    409,
                    JSONObject()
                        .put("ok", false)
                        .put("code", "RESTORE_BUSY")
                        .put("error", "正在处理备份，请稍候")
                        .toString(),
                )
                else -> null
            }
        }
        if (blockedResponse != null) return blockedResponse
        // PhoneInput has checked Content-Length and exposes only those bytes.
        return try {
            PhoneHttpResponse(200, requestRestore(raw))
        } catch (error: CancellationException) {
            throw error
        } catch (error: IllegalStateException) {
            val status = if (withContext(Dispatchers.Main) { isRestoring() }) 409 else 400
            PhoneHttpResponse(
                status,
                JSONObject().put("ok", false).put("error", error.message ?: "无法恢复备份").toString(),
            )
        } catch (error: Exception) {
            PhoneHttpResponse(
                400,
                JSONObject().put("ok", false).put("error", error.message ?: "恢复失败").toString(),
            )
        }
    }

    suspend fun importMusicFreeBackup(raw: String): PhoneHttpResponse {
        val blockedResponse = withContext(Dispatchers.Main) {
            when {
                isPartyMode() -> PhoneHttpResponse(
                    403,
                    JSONObject()
                        .put("ok", false)
                        .put("code", "PARTY_MODE")
                        .put("error", "聚会点歌模式已开启，禁止导入备份")
                        .toString(),
                )
                isRestoring() -> PhoneHttpResponse(
                    409,
                    JSONObject()
                        .put("ok", false)
                        .put("code", "RESTORE_BUSY")
                        .put("error", "正在处理备份，请稍候")
                        .toString(),
                )
                else -> null
            }
        }
        if (blockedResponse != null) return blockedResponse
        val importer = app.importMusicFree ?: return PhoneHttpResponse(
            400,
            JSONObject().put("ok", false).put("error", "当前不支持导入 MusicFree 备份").toString(),
        )
        val tooLarge = withContext(Dispatchers.Default) {
            when {
                raw.isBlank() -> PhoneHttpResponse(
                    400,
                    JSONObject().put("ok", false).put("error", "备份内容为空").toString(),
                )
                raw.toByteArray(Charsets.UTF_8).size > MusicFreeBackup.MAX_BACKUP_BYTES -> PhoneHttpResponse(
                    413,
                    JSONObject().put("ok", false).put("error", "备份文件超过 4 MB").toString(),
                )
                else -> null
            }
        }
        if (tooLarge != null) return tooLarge
        return try {
            val result = withContext(Dispatchers.Main) { importer(raw) }
            withContext(Dispatchers.Default) {
                PhoneHttpResponse(200, result.toJson().toString())
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: IllegalStateException) {
            val status = if (withContext(Dispatchers.Main) { isRestoring() }) 409 else 400
            PhoneHttpResponse(
                status,
                JSONObject().put("ok", false).put("error", error.message ?: "无法导入备份").toString(),
            )
        } catch (error: Exception) {
            PhoneHttpResponse(
                400,
                JSONObject().put("ok", false).put("error", error.message ?: "导入失败").toString(),
            )
        }
    }

    private suspend fun dispatch(clientId: String, type: String, value: String): String {
        when (type) {
            "accountFeed" -> return handleAccountFeed(value)
            "accountFeedSheet" -> return handleAccountFeedSheet(value)
            "restore" -> {
                require(value.isNotEmpty()) { "备份内容为空" }
                return requestRestore(value.reader())
            }
            "importFile" -> {
                val (fileName, source) = withContext(Dispatchers.Default) {
                    val payload = JSONObject(value)
                    val name = payload.optString("name").trim()
                    val rawSource = payload.getString("source")
                    val maxBytes = if (name.lowercase().endsWith(".json")) Plugins.MAX_MANIFEST else Plugins.MAX_SCRIPT
                    require(rawSource.toByteArray(Charsets.UTF_8).size <= maxBytes) {
                        "文件超过 ${maxBytes / 1024} KiB 上限"
                    }
                    name to rawSource
                }
                return withContext(Dispatchers.Main) { sources.executeImportFile(fileName, source) }
            }
        }
        return withContext(Dispatchers.Main) {
            when (type) {
                "lyricSearch" -> return@withContext lyricSearch?.execute(value) ?: error("无法搜索歌词")
                "playPause" -> playback.toggle()
                "next" -> playback.step(1)
                "prev" -> playback.step(-1)
                "favorite" -> {
                    val trimmed = value.trim()
                    if (trimmed.startsWith("{") && playback.favoriteTarget != null) {
                        val payload = JSONObject(trimmed)
                        playback.favoriteTarget.invoke(
                            payload.optString("key"),
                            payload.optString("entryId"),
                            payload.optBoolean("mvActive", false),
                        )
                    } else {
                        playback.favorite()
                    }
                }
                "seek" -> {
                    val trimmed = value.trim()
                    if (trimmed.startsWith("{")) {
                        val payload = JSONObject(trimmed)
                        val pos = payload.optLong("position", -1L)
                        require(pos >= 0L) { "位置无效" }
                        playback.seekTarget?.invoke(
                            pos,
                            payload.optString("key"),
                            payload.optString("entryId"),
                            payload.optBoolean("mvActive", false),
                        ) ?: playback.seek(pos)
                    } else {
                        playback.seek(trimmed.toLongOrNull() ?: error("位置无效"))
                    }
                }
                "queuePlay" -> {
                    val payload = JSONObject(value)
                    val index = payload.getInt("index")
                    val key = payload.getString("key")
                    val entryId = payload.optString("entryId")
                    playback.playQueueEntry?.invoke(index, key, entryId) ?: playback.playQueueItem(index, key)
                }
                "queueMove" -> {
                    val payload = JSONObject(value)
                    val entryId = payload.getString("entryId")
                    val placement = payload.getString("placement")
                    require(entryId.isNotBlank() && placement in setOf("next", "last")) { "无效的队列操作" }
                    playback.moveQueueEntry?.invoke(payload.getInt("index"), payload.getString("key"), entryId, placement == "next")
                        ?: error("当前不支持移动队列曲目")
                }
                "queueRemove" -> {
                    val payload = JSONObject(value)
                    val index = payload.getInt("index")
                    val key = payload.getString("key")
                    val entryId = payload.optString("entryId")
                    playback.removeQueueEntry?.invoke(clientId, index, key, entryId)
                        ?: playback.removeQueue(clientId, index, key)
                }
                "queuePage" -> {
                    val offset = value.toIntOrNull() ?: error("页码无效")
                    playback.queuePageForClient?.invoke(clientId, offset) ?: playback.queuePage(offset)
                }
                "quality" -> {
                    val allowed = playback.availableQualities().ifEmpty { defaultQualityTiers }
                    require(value in allowed) { "未知音质" }
                    playback.quality(value)
                }
                "openMv", "closeMv" -> playback.mv?.invoke(type == "openMv") ?: error("当前不支持 MV 控制")
                "mvRestart", "mvLoop", "mvSpeed", "mvFill" -> playback.mvAction?.invoke(type) ?: error("当前未在播放 MV")
                "theme", "mode" -> app.preference(type, value)
                "miniLyrics" -> app.toggleMiniLyrics()
                "preference" -> {
                    val payload = JSONObject(value)
                    val key = payload.getString("key")
                    require(key != "developerMode") { "请在主机上切换开发者模式" }
                    app.preference(key, payload.getString("value"))
                }
                "homeShelf" -> {
                    val payload = JSONObject(value)
                    app.homeShelf(payload.getString("id"), payload.getBoolean("visible"))
                }
                "searchQuery" -> {
                    val generation = search.submit?.invoke(clientId, JSONObject(value)) ?: error("无法搜索")
                    return@withContext JSONObject().put("ok", true).put("generation", generation).toString()
                }
                "search" -> {
                    require(value.isNotEmpty()) { "请输入搜索内容" }
                    search.start(clientId, value)
                }
                "playSearchResult", "queueSearchResult" -> {
                    val payload = JSONObject(value)
                    val play = type == "playSearchResult"
                    val placement = if (play) "next" else payload.getString("placement")
                    require(placement == "next" || placement == "last") { "未知队列操作" }
                    val guest = truncateCodePoints(payload.optString("guest").trim(), 12)
                    val entryId = if (payload.has("entryId")) payload.getString("entryId") else null
                    if (entryId != null) {
                        require(!play && !isPartyMode() && entryId.isNotBlank() && search.selectWithResult != null) { "无效的队列操作" }
                    }
                    val custom = search.selectWithResult?.invoke(
                        clientId,
                        payload.getInt("generation"),
                        payload.getString("key"),
                        play,
                        placement == "next",
                        guest,
                        entryId,
                    )
                    if (custom != null) return@withContext custom.toString()
                    if (search.selectWithResult == null) {
                        search.select(clientId, payload.getInt("generation"), payload.getString("key"), play, placement == "next", guest)
                    }
                }
                "searchMore" -> search.more(clientId)
                "searchType" -> search.type(value)
                "searchSource" -> search.source(clientId, value)
                "import", "importSheet", "sourceToggle", "sourcePinVersion", "sourceUpdate", "sourceRemove",
                "sourceBatch", "sourceConfig", "sourceResetConfig", "sourcePlatform", "sourceAccountRefresh", "sourceReorder",
                "subscriptionUpdate", "subscriptionRemove", "sourcesUpdate" ->
                    return@withContext sources.execute(type, value)
                "accountFeedOpenSheet" -> return@withContext handleAccountFeedOpenSheet(value)
                "accountFeedPlay" -> return@withContext handleAccountFeedPlay(value)
                "accountFeedQueue" -> return@withContext handleAccountFeedQueue(value)
                "importReplace" -> {
                    val payload = JSONObject(value)
                    sources.dispatchReplacement(
                        payload.getString("id"),
                        "replace",
                        payload.getString("targetId"),
                        payload.optBoolean("applyAll", false),
                    )
                }
                "importCancel", "importNew" -> {
                    val trimmed = value.trim()
                    val (reqId, applyAll) = if (trimmed.startsWith("{")) {
                        val payload = JSONObject(trimmed)
                        payload.getString("id") to payload.optBoolean("applyAll", false)
                    } else {
                        value to false
                    }
                    sources.dispatchReplacement(reqId, if (type == "importNew") "new" else "cancel", null, applyAll)
                }
                "player", "closePlayer" -> app.showPlayer(type == "player")
                "page" -> {
                    require(value in pages) { "未知页面" }
                    app.page(value)
                }
                else -> error("未知操作")
            }
            JSONObject().put("ok", true).toString()
        }
    }

    class Sources(
        private val plugins: Plugins,
        private val runContentTask: (String, String, suspend ((String) -> Unit) -> SyncResult) -> String,
        private val importPlaylist: (name: String, url: String, sourceId: String?) -> String,
        val resolveReplacement: (id: String, action: String, targetId: String?) -> Unit,
        val resolveReplacementBatch: ((id: String, action: String, targetId: String?, applyAll: Boolean) -> Unit)? = null,
    ) {
        fun dispatchReplacement(id: String, action: String, targetId: String?, applyAll: Boolean) {
            val batchHandler = resolveReplacementBatch
            if (batchHandler != null) batchHandler(id, action, targetId, applyAll)
            else resolveReplacement(id, action, targetId)
        }
        fun executeImportFile(name: String, source: String): String {
            val lowerName = name.trim().lowercase()
            val isJson = lowerName.endsWith(".json")
            val isJs = lowerName.endsWith(".js") || lowerName.endsWith(".mjs") || lowerName.endsWith(".cjs")
            require(isJs || isJson) { "仅支持导入 .js 插件脚本或 .json 订阅文件" }
            val trimmed = source.removePrefix("\uFEFF")
            require(trimmed.isNotBlank()) { "插件文件为空" }
            require(!looksLikeBinaryText(trimmed)) { "文件包含二进制内容，请确认上传的是 .js 或 .json 文本文件" }
            val byteCount = source.toByteArray(Charsets.UTF_8).size
            val maxBytes = if (isJson) Plugins.MAX_MANIFEST else Plugins.MAX_SCRIPT
            require(byteCount <= maxBytes) { "文件超过 ${maxBytes / 1024} KiB 上限" }
            return runContentTask("import", if (isJson) "正在导入订阅文件…" else "正在导入插件文件…") { progress ->
                if (isJson) {
                    plugins.importSubscriptionJson(source) { done, total, label -> progress("正在导入 $done/$total：$label") }
                } else {
                    plugins.importSource(source)
                }
            }
        }

        suspend fun execute(type: String, value: String): String = when (type) {
            "import" -> {
                val url = value.trim()
                require(url.isNotEmpty()) { "请输入插件或订阅地址" }
                runContentTask("import", "正在导入音源…") { progress ->
                    plugins.importUrl(url) { done, total, label -> progress("正在导入 $done/$total：$label") }
                }
            }
            "importFile" -> {
                val payload = JSONObject(value)
                executeImportFile(payload.optString("name").trim(), payload.getString("source"))
            }
            "importSheet" -> {
                val payload = JSONObject(value)
                val url = payload.optString("url").trim()
                require(url.isNotEmpty()) { "请输入歌单或单曲链接" }
                val sourceId = if (payload.has("sourceId")) payload.optString("sourceId").trim() else null
                importPlaylist(payload.optString("name"), url, sourceId)
            }
            "sourceReorder" -> {
                val array = JSONArray(value)
                val ids = (0 until array.length()).mapNotNull { array.optString(it).takeIf { s -> s.isNotBlank() } }
                plugins.reorder(ids)
                JSONObject().put("ok", true).put("message", "已更新音源顺序").toString()
            }
            "sourceToggle" -> {
                val plugin = plugins.state.value.plugins.firstOrNull { it.id == value } ?: error("音源不存在")
                val nextEnabled = !plugin.enabled
                plugins.setEnabled(plugin.id, nextEnabled)
                JSONObject().put("ok", true)
                    .put("message", if (nextEnabled) "已启用 ${plugin.displayName}" else "已停用 ${plugin.displayName}")
                    .toString()
            }
            "sourceBatch" -> {
                val payload = JSONObject(value)
                val action = payload.optString("action").trim()
                val rawIds = payload.optJSONArray("ids") ?: JSONArray()
                val requested = (0 until rawIds.length()).mapNotNull { rawIds.optString(it).takeIf { s -> s.isNotBlank() } }.toSet()
                val existing = plugins.state.value.plugins.filter { it.id in requested }
                require(existing.isNotEmpty()) { "请先选择音源" }
                val targetIds = existing.map { it.id }
                val message = when (action) {
                    "enable" -> {
                        plugins.setEnabled(targetIds, true)
                        "已启用 ${targetIds.size} 个音源"
                    }
                    "disable" -> {
                        plugins.setEnabled(targetIds, false)
                        "已停用 ${targetIds.size} 个音源"
                    }
                    "remove" -> {
                        val removedCount = plugins.remove(targetIds)
                        "已移除 $removedCount 个音源"
                    }
                    else -> error("未知批量操作")
                }
                JSONObject().put("ok", true).put("message", message).toString()
            }
            "sourcePinVersion" -> {
                val plugin = plugins.state.value.plugins.firstOrNull { it.id == value } ?: error("音源不存在")
                val nextPinned = !plugin.pinnedVersion
                plugins.setPinnedVersion(plugin.id, nextPinned)
                val msg = if (nextPinned) {
                    "已锁定 ${plugin.displayName} 当前版本，将跳过自动与批量更新"
                } else {
                    "已取消 ${plugin.displayName} 版本锁定"
                }
                JSONObject().put("ok", true).put("message", msg).toString()
            }
            "sourcePlatform" -> {
                val payload = JSONObject(value)
                val id = payload.getString("id")
                val plugin = plugins.state.value.plugins.firstOrNull { it.id == id } ?: error("音源不存在")
                val platformId = payload.optString("platform").trim()
                val targetPlatform = if (platformId.isEmpty()) {
                    null
                } else {
                    tv.prism.sources.MusicPlatform.entries.firstOrNull {
                        it.id == platformId &&
                            it !in setOf(
                                tv.prism.sources.MusicPlatform.LOCAL,
                                tv.prism.sources.MusicPlatform.CUSTOM,
                                tv.prism.sources.MusicPlatform.OTHER,
                            )
                    } ?: error("未知平台")
                }
                tv.prism.sources.SourcePlatforms.set(plugin.id, targetPlatform)
                val label = targetPlatform?.label ?: "自动识别"
                JSONObject().put("ok", true).put("message", "已将 ${plugin.displayName} 平台归属设为：$label").toString()
            }
            "sourceUpdate", "sourceRemove", "sourceConfig", "sourceResetConfig", "sourceAccountRefresh" -> changeSource(type, value)
            "subscriptionUpdate", "subscriptionRemove", "sourcesUpdate" -> changeSubscription(type, value)
            else -> error("未知音源操作")
        }

        private fun changeSource(type: String, value: String): String {
            val payload = if (type == "sourceConfig") JSONObject(value) else null
            val id = payload?.getString("id") ?: value
            val state = plugins.state.value
            val plugin = state.plugins.firstOrNull { it.id == id } ?: error("音源不存在")
            val values = payload?.getJSONObject("values")
            val clearKeysArr = payload?.optJSONArray("clearKeys")
            val clearKeys = if (clearKeysArr != null) {
                (0 until clearKeysArr.length()).mapNotNull { clearKeysArr.optString(it).takeIf { k -> k.isNotBlank() } }.toSet()
            } else emptySet()
            if (values != null) {
                val allowed = plugin.metadata.optJSONArray("userVariables") ?: JSONArray()
                val keys = (0 until allowed.length()).mapNotNull { allowed.optJSONObject(it)?.optString("key") }.toSet()
                require(values.keys().asSequence().all {
                    it in keys && values.opt(it) is String && values.getString(it).length <= 4096
                } && clearKeys.all { it in keys }) { "配置项无效" }
            }
            val progressMsg = when (type) {
                "sourceAccountRefresh" -> "正在检查 ${plugin.displayName} 账号状态…"
                "sourceResetConfig" -> "正在重置 ${plugin.displayName} 配置…"
                else -> "正在处理 ${plugin.displayName}…"
            }
            return runContentTask("source:$id", progressMsg) {
                when (type) {
                    "sourceUpdate" -> plugins.refresh(id)
                    "sourceResetConfig" -> {
                        val failures = plugins.resetConfiguration(id)
                        plugins.clearAccountInfo(id)
                        if (failures.isEmpty()) {
                            SyncResult("已重置 ${plugin.displayName} 的参数与登录信息")
                        } else {
                            SyncResult("${plugin.displayName} 重置部分未完成：${failures.joinToString("；")}", failed = true)
                        }
                    }
                    "sourceRemove" -> {
                        plugins.remove(id)
                        plugins.clearAccountInfo(id)
                        SyncResult("已删除音源：${plugin.displayName}")
                    }
                    "sourceAccountRefresh" -> {
                        val info = plugins.fetchAccountInfo(plugin)
                        val nick = info.profile.nickname.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
                        SyncResult("${plugin.displayName}：${info.status.label}$nick")
                    }
                    else -> {
                        val merged = JSONObject(plugin.variables.toString())
                        values?.keys()?.forEach { key ->
                            val submitted = values.getString(key)
                            val isSecret = isCredentialKey(key)
                            when {
                                key in clearKeys -> merged.put(key, "")
                                isSecret && submitted.isEmpty() -> Unit // Preserve stored secret when form input left blank.
                                else -> merged.put(key, submitted)
                            }
                        }
                        clearKeys.forEach { key -> merged.put(key, "") }
                        plugins.setVariables(id, merged)
                        if (plugin.capabilities.has("accountInfo") && plugin.source.isNotBlank()) {
                            val info = plugins.fetchAccountInfo(plugin.copy(variables = merged))
                            SyncResult("已保存 ${plugin.displayName} 的配置；账号状态：${info.status.label}")
                        } else {
                            SyncResult("已保存 ${plugin.displayName} 的配置；尚未验证登录或播放")
                        }
                    }
                }
            }
        }

        private fun changeSubscription(type: String, value: String): String {
            if (type != "sourcesUpdate") require(value in plugins.state.value.subscriptions) { "订阅已不存在" }
            val prompt = when (type) {
                "subscriptionRemove" -> "正在移除订阅…"
                "sourcesUpdate" -> "正在更新已安装音源…"
                else -> "正在同步订阅…"
            }
            return runContentTask("sources", prompt) { progress ->
                when (type) {
                    "subscriptionRemove" -> {
                        plugins.removeSubscription(value)
                        SyncResult("已移除订阅（已安装的音源保持不变）")
                    }
                    "subscriptionUpdate" -> plugins.importUrl(value) { done, total, label -> progress("正在同步 $done/$total：$label") }
                    else -> plugins.updateAllInstalled { done, total, label -> progress("正在更新 $done/$total：$label") }
                }
            }
        }
    }

    private companion object {
        const val MAX_FEED_TOKENS = 48
        const val SHEET_WINDOW = 500
        const val CODE_TOKEN_EXPIRED = "token_expired"
        const val CODE_CACHE_EXPIRED = "cache_expired"
        const val CODE_SESSION_CHANGED = "session_changed"
        const val TOKEN_EXPIRED_ERROR = "列表会话已过期，正在刷新"
        const val CACHE_EXPIRED_ERROR = "列表缓存已过期，请刷新"
        const val STALE_FEED_ERROR = "登录状态或音源配置已变更，请刷新"
        val defaultQualityTiers = listOf("low", "standard", "high", "super")
        val pages = setOf("home", "search", "library", "discover", "plugins")
        val partyAllowedCommands = setOf("search", "searchQuery", "queueSearchResult", "searchMore", "searchSource", "queueRemove", "queuePage")

        private fun truncateCodePoints(text: String, maxCodePoints: Int): String {
            if (text.codePointCount(0, text.length) <= maxCodePoints) return text
            return text.substring(0, text.offsetByCodePoints(0, maxCodePoints))
        }
    }
}

internal fun looksLikeBinaryText(text: String): Boolean {
    val sampleLen = minOf(text.length, 4096)
    var controlCount = 0
    for (i in 0 until sampleLen) {
        val ch = text[i]
        if (ch == '\u0000') return true
        if (ch < ' ' && ch != '\n' && ch != '\r' && ch != '\t' && ch != '\u000C') {
            controlCount++
        }
    }
    return sampleLen > 0 && controlCount * 20 > sampleLen
}
