package tv.prism

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tv.prism.library.LibraryBackup
import tv.prism.library.MusicFreeBackup
import tv.prism.library.MusicLibrary
import tv.prism.library.SavedSubject
import tv.prism.library.Song
import tv.prism.remote.PhoneInput
import tv.prism.remote.PhoneRemoteCommands
import tv.prism.sources.Plugin
import tv.prism.sources.PluginClient
import tv.prism.sources.Plugins
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class MusicFreeBackupTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun isolatedContext(): Context = object : ContextWrapper(context) {
        private val dir = File(context.cacheDir, "musicfree-backup-test-${UUID.randomUUID()}").apply { mkdirs() }
        override fun getFilesDir(): File = dir
    }

    private fun plugin(id: String, platform: String, enabled: Boolean = true): Plugin = Plugin(
        id = id,
        url = "",
        source = "module.exports = { platform: ${JSONObject.quote(platform)} };",
        metadata = JSONObject().put("platform", platform).put("version", "1.0.0"),
        variables = JSONObject(),
        enabled = enabled,
    )

    private fun testCommands(
        isRestoring: () -> Boolean = { false },
        isPartyMode: () -> Boolean = { false },
        library: MusicLibrary,
        installedPlugins: List<Plugin>,
    ): PhoneRemoteCommands = PhoneRemoteCommands(
        isRestoring = isRestoring,
        isPartyMode = isPartyMode,
        playback = PhoneRemoteCommands.Playback(
            toggle = {},
            step = {},
            favorite = {},
            seek = {},
            playQueueItem = { _, _ -> },
            queuePage = {},
            quality = {},
        ),
        search = PhoneRemoteCommands.Search(
            start = { _, _ -> },
            select = { _, _, _, _, _, _ -> },
            more = {},
            type = {},
            source = { _, _ -> },
            subscription = {},
        ),
        sources = PhoneRemoteCommands.Sources(
            plugins = Plugins(isolatedContext(), PluginClient(context)),
            runContentTask = { _, _, _ -> "" },
            importPlaylist = { _, _ -> "" },
            resolveReplacement = { _, _, _ -> },
        ),
        app = PhoneRemoteCommands.App(
            preference = { _, _ -> },
            toggleMiniLyrics = {},
            homeShelf = { _, _ -> },
            showPlayer = {},
            page = {},
            backup = { "{}" },
            restore = {},
            importMusicFree = { raw -> MusicFreeBackup.importInto(library, installedPlugins, raw) },
        ),
    )

    @Test
    fun importsFavoriteAndCustomSheetsNonDestructivelyWithDedup() = runBlocking {
        val storage = isolatedContext()
        val library = MusicLibrary(storage)
        val netease = plugin("plugin-netease", "网易云")
        val bili = plugin("plugin-bili", "bilibili")

        // Pre-populate existing library data that must never be wiped.
        val existingFav = Song(
            netease.id,
            JSONObject().put("id", "1001").put("platform", "网易云").put("title", "晴天").put("artist", "周杰伦"),
            netease.name,
        )
        val existingRecent = Song(
            netease.id,
            JSONObject().put("id", "9999").put("platform", "网易云").put("title", "夜曲").put("artist", "周杰伦"),
            netease.name,
        )
        val existingPlaylistSong = Song(
            bili.id,
            JSONObject().put("id", "BV1existing").put("platform", "bilibili").put("title", "起风了").put("artist", "买辣椒也用券"),
            bili.name,
        )
        library.toggleFavorite(existingFav)
        library.record(existingRecent)
        library.create("跑步歌单", listOf(existingPlaylistSong))
        library.toggleSubject(SavedSubject(netease.id, "artist", JSONObject().put("id", "ar1").put("name", "周杰伦"), netease.name))

        val backupJson = JSONObject()
            .put(
                "musicSheets",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("id", "favorite")
                            .put("title", "我喜欢")
                            .put(
                                "musicList",
                                JSONArray()
                                    // Duplicate of existingFav
                                    .put(JSONObject().put("id", "1001").put("platform", "网易云").put("title", "晴天").put("artist", "周杰伦"))
                                    // New matched track with ms duration + extra fields
                                    .put(
                                        JSONObject()
                                            .put("id", "2002")
                                            .put("platform", " 网易云 ")
                                            .put("title", "稻香")
                                            .put("artist", "周杰伦")
                                            .put("album", "魔杰座")
                                            .put("duration", 223000)
                                            .put("songmid", "mid_2002")
                                            .put("rawLrc", "[00:01.00]对这个世界如果你有太多的抱怨"),
                                    ),
                            ),
                    )
                    // Existing custom playlist name -> merge non-duplicate songs
                    .put(
                        JSONObject()
                            .put("id", "sheet-run")
                            .put("title", "跑步歌单")
                            .put(
                                "musicList",
                                JSONArray()
                                    .put(JSONObject().put("id", "BV1existing").put("platform", "BILIBILI").put("title", "起风了").put("artist", "买辣椒也用券"))
                                    .put(
                                        JSONObject()
                                            .put("id", "BV1new")
                                            .put("platform", "BiliBili")
                                            .put("title", "孤勇者")
                                            .put("artist", "陈奕迅")
                                            .put("bvid", "BV1new")
                                            .put("cid", 8848123)
                                            .put("duration", 256),
                                    ),
                            ),
                    )
                    // Brand new custom playlist with an internal duplicate
                    .put(
                        JSONObject()
                            .put("id", "sheet-night")
                            .put("name", "深夜循环")
                            .put(
                                "musicList",
                                JSONArray()
                                    .put(JSONObject().put("id", "3001").put("platform", "网易云").put("title", "七里香").put("artist", "周杰伦"))
                                    .put(JSONObject().put("id", "3001").put("platform", "网易云").put("title", "七里香").put("artist", "周杰伦")),
                            ),
                    )
                    // User custom playlist titled "我喜欢" with a custom id must NOT be misclassified as default favorite
                    .put(
                        JSONObject()
                            .put("id", "custom-sheet-99")
                            .put("title", "我喜欢")
                            .put(
                                "musicList",
                                JSONArray()
                                    .put(JSONObject().put("id", "4001").put("platform", "网易云").put("title", "搁浅").put("artist", "周杰伦")),
                            ),
                    ),
            )
            .put("unknownTopLevelField", "ignored-safely")
            .toString()

        val first = MusicFreeBackup.importInto(library, listOf(netease, bili), backupJson)
        assertEquals(1, first.favoritesAdded)
        assertEquals(2, first.playlistsCreated)
        assertEquals(1, first.playlistsMerged)
        assertEquals(3, first.playlistsImported)
        assertEquals(4, first.songsImported)
        assertEquals(3, first.duplicatesSkipped)
        assertEquals(0, first.unmatchedSongs)
        assertTrue(first.unmatchedPlatforms.isEmpty())

        // Verify persisted state via a fresh MusicLibrary instance
        val reloaded = MusicLibrary(storage).state.value
        assertEquals(2, reloaded.favorites.size)
        assertEquals(1, reloaded.recent.size)
        assertEquals("9999", reloaded.recent.single().data.getString("id"))
        assertEquals(1, reloaded.subjects.size)
        assertEquals(3, reloaded.playlists.size)

        val importedFav = reloaded.favorites.first { it.data.getString("id") == "2002" }
        assertEquals(netease.id, importedFav.pluginId)
        assertEquals("mid_2002", importedFav.data.getString("songmid"))
        assertEquals("[00:01.00]对这个世界如果你有太多的抱怨", importedFav.data.getString("rawLrc"))
        assertEquals(223L, importedFav.data.getLong("duration"))

        val mergedRun = reloaded.playlists.first { it.name == "跑步歌单" }
        assertEquals(2, mergedRun.songs.size)
        val biliTrack = mergedRun.songs.first { it.data.getString("id") == "BV1new" }
        assertEquals(bili.id, biliTrack.pluginId)
        assertEquals("BV1new", biliTrack.data.getString("bvid"))
        assertEquals(8848123, biliTrack.data.getInt("cid"))

        val customLike = reloaded.playlists.first { it.name == "我喜欢" }
        assertEquals(1, customLike.songs.size)
        assertEquals("4001", customLike.songs.single().data.getString("id"))

        // Re-importing the exact same backup must be idempotent
        val second = MusicFreeBackup.importInto(library, listOf(netease, bili), backupJson)
        assertEquals(0, second.favoritesAdded)
        assertEquals(0, second.playlistsImported)
        assertEquals(0, second.songsImported)
        assertEquals(7, second.duplicatesSkipped)
    }

    @Test
    fun matchesInstalledPluginsAndPreservesUnmatchedPlatformMetadata() = runBlocking {
        val storage = isolatedContext()
        val library = MusicLibrary(storage)
        val disabledQq = plugin("plugin-qq-disabled", "QQ音乐", enabled = false)
        val enabledQq = plugin("plugin-qq-enabled", "QQ音乐", enabled = true)

        val backupJson = JSONObject()
            .put(
                "playlists",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("id", "default")
                            .put("title", "我喜欢")
                            .put(
                                "musicList",
                                JSONArray()
                                    .put(
                                        JSONObject()
                                            .put("id", "qq-1")
                                            .put("platform", "qq音乐")
                                            .put("title", "反方向的钟")
                                            .put("artist", "周杰伦")
                                            .put("songmid", "001ABC")
                                            .put("qualities", JSONObject().put("super", JSONObject().put("size", 12345))),
                                    )
                                    .put(
                                        JSONObject()
                                            .put("id", "kg-1")
                                            .put("platform", "酷狗")
                                            .put("title", "富士山下")
                                            .put("artist", "陈奕迅")
                                            .put("hash", "ABCDEF123456"),
                                    )
                                    .put(
                                        JSONObject()
                                            .put("id", "custom-1")
                                            .put("platform", "MyCustomSource")
                                            .put("title", "未知电台曲")
                                            .put("artist", "独立乐队"),
                                    ),
                            ),
                    ),
            )
            .toString()

        val result = MusicFreeBackup.importInto(library, listOf(disabledQq, enabledQq), backupJson)
        assertEquals(3, result.favoritesAdded)
        assertEquals(3, result.songsImported)
        assertEquals(2, result.unmatchedSongs)
        assertEquals(listOf("酷狗", "MyCustomSource"), result.unmatchedPlatforms)

        val favs = library.state.value.favorites
        val qqSong = favs.first { it.data.getString("id") == "qq-1" }
        assertEquals(enabledQq.id, qqSong.pluginId)
        assertEquals("QQ音乐", qqSong.sourceName)
        assertEquals("001ABC", qqSong.data.getString("songmid"))
        assertTrue(qqSong.data.getJSONObject("qualities").has("super"))

        val kgSong = favs.first { it.data.getString("id") == "kg-1" }
        assertTrue(kgSong.pluginId.startsWith("musicfree:"))
        assertEquals("酷狗", kgSong.sourceName)
        assertEquals("ABCDEF123456", kgSong.data.getString("hash"))
        assertEquals("酷狗音乐", kgSong.sourceLabel)

        val customSong = favs.first { it.data.getString("id") == "custom-1" }
        assertEquals("musicfree:mycustomsource", customSong.pluginId)
        assertEquals("MyCustomSource", customSong.sourceName)
        assertEquals("MyCustomSource", customSong.sourceLabel)
    }

    @Test
    fun rejectsPrismAuraNativeBackupMalformedJsonAndEmptyBackups() = runBlocking {
        val storage = isolatedContext()
        val library = MusicLibrary(storage)
        val plugins = Plugins(storage, PluginClient(context))

        fun assertRejected(payload: String, expectedFragment: String) {
            val error = runCatching { MusicFreeBackup.parse(payload, emptyList()) }.exceptionOrNull()
            assertTrue("Expected failure for payload: $payload", error is IllegalArgumentException)
            assertTrue(
                "Expected '$expectedFragment' in '${error?.message}'",
                error?.message?.contains(expectedFragment) == true,
            )
        }

        // 1) Actual PrismAura native backup from LibraryBackup.build
        val nativeBackup = LibraryBackup.build(storage, library, plugins).toString()
        assertRejected(nativeBackup, "这是 PrismAura 原生备份，请使用「恢复备份」")

        // 2) Schema-versioned PrismAura backup
        assertRejected(
            JSONObject().put("schemaVersion", 2).put("playlists", JSONArray()).toString(),
            "这是 PrismAura 原生备份，请使用「恢复备份」",
        )

        // 3) Flat playlists + plugins PrismAura shape
        assertRejected(
            JSONObject()
                .put("playlists", JSONArray().put(JSONObject().put("id", "1").put("name", "A").put("songs", JSONArray())))
                .put("plugins", JSONArray())
                .toString(),
            "这是 PrismAura 原生备份，请使用「恢复备份」",
        )

        // 4) Malformed JSON
        assertRejected("{not valid json", "有效的 JSON")
        assertRejected("[]", "JSON 对象")
        assertRejected("   ", "为空")

        // 5) Missing sheets / empty backup
        assertRejected("""{"foo":"bar"}""", "缺少 musicSheets、sections 或 playlists")
        assertRejected("""{"musicSheets":[{"id":"favorite","title":"我喜欢","musicList":[]}]}""", "没有可导入的歌曲")
        assertRejected(
            JSONObject().put("format", "musicfree-backup").put("version", 2).toString(),
            "缺少 sections",
        )
        assertRejected(
            JSONObject().put("format", "musicfree-backup").put("version", 2)
                .put("sections", JSONObject().put("plugins", JSONObject()))
                .toString(),
            "仅支持导入歌单与收藏",
        )
    }

    @Test
    fun remoteEndpointEnforcesTokenAuthPartyMode403RestoreBusy409AndReturnsSummary() = runBlocking {
        val storage = isolatedContext()
        val library = MusicLibrary(storage)
        val netease = plugin("plugin-netease", "网易云")
        var partyMode = false
        var restoring = false
        val commands = testCommands(
            isRestoring = { restoring },
            isPartyMode = { partyMode },
            library = library,
            installedPlugins = listOf(netease),
        )
        val phone = PhoneInput(
            context = context,
            snapshot = { "{}" },
            command = commands::execute,
            importMusicFree = { _, raw -> commands.importMusicFreeBackup(raw) },
        )
        try {
            val client = OkHttpClient()
            val mediaJson = "application/json; charset=utf-8".toMediaType()
            val sampleBackup = JSONObject()
                .put(
                    "musicSheets",
                    JSONArray()
                        .put(
                            JSONObject()
                                .put("id", "favorite")
                                .put("title", "我喜欢")
                                .put(
                                    "musicList",
                                    JSONArray()
                                        .put(JSONObject().put("id", "s1").put("platform", "网易云").put("title", "晴天").put("artist", "周杰伦"))
                                        .put(JSONObject().put("id", "s2").put("platform", "酷我").put("title", "海阔天空").put("artist", "Beyond")),
                                ),
                        )
                        .put(
                            JSONObject()
                                .put("id", "sheet-1")
                                .put("title", "通勤")
                                .put(
                                    "musicList",
                                    JSONArray()
                                        .put(JSONObject().put("id", "s3").put("platform", "网易云").put("title", "青花瓷").put("artist", "周杰伦")),
                                ),
                        ),
                )
                .toString()

            val baseOrigin = phone.url.substringBeforeLast('/')
            val token = phone.url.substringAfterLast('/')

            // 1) Missing token -> 403
            client.newCall(
                Request.Builder()
                    .url("$baseOrigin/api/backup/import-musicfree")
                    .post(sampleBackup.toRequestBody(mediaJson))
                    .build(),
            ).execute().use { res ->
                assertEquals(403, res.code)
                val body = JSONObject(res.body!!.string())
                assertFalse(body.getBoolean("ok"))
                assertEquals("SESSION_EXPIRED", body.getString("code"))
            }

            // 2) Wrong token -> 403
            client.newCall(
                Request.Builder()
                    .url("$baseOrigin/wrongtoken/api/backup/import-musicfree")
                    .post(sampleBackup.toRequestBody(mediaJson))
                    .build(),
            ).execute().use { res ->
                assertEquals(403, res.code)
            }

            // 3) GET on endpoint -> 405
            client.newCall(
                Request.Builder().url("${phone.url}/api/backup/import-musicfree").get().build(),
            ).execute().use { res ->
                assertEquals(405, res.code)
            }

            // 4) Non-JSON form POST -> 400 (CSRF protection)
            client.newCall(
                Request.Builder()
                    .url("${phone.url}/api/backup/import-musicfree")
                    .post(FormBody.Builder().add("data", sampleBackup).build())
                    .build(),
            ).execute().use { res ->
                assertEquals(400, res.code)
            }

            // 5) Party mode -> 403 rejection
            partyMode = true
            client.newCall(
                Request.Builder()
                    .url("${phone.url}/api/backup/import-musicfree")
                    .post(sampleBackup.toRequestBody(mediaJson))
                    .build(),
            ).execute().use { res ->
                assertEquals(403, res.code)
                val body = JSONObject(res.body!!.string())
                assertFalse(body.getBoolean("ok"))
                assertEquals("PARTY_MODE", body.getString("code"))
            }
            partyMode = false

            // 6) Mutual exclusion with restoreBusy -> 409
            restoring = true
            client.newCall(
                Request.Builder()
                    .url("${phone.url}/api/backup/import-musicfree")
                    .post(sampleBackup.toRequestBody(mediaJson))
                    .build(),
            ).execute().use { res ->
                assertEquals(409, res.code)
                val body = JSONObject(res.body!!.string())
                assertFalse(body.getBoolean("ok"))
                assertEquals("RESTORE_BUSY", body.getString("code"))
            }
            restoring = false

            // 7) Successful import via token-prefixed URL -> 200 + summary JSON
            client.newCall(
                Request.Builder()
                    .url("${phone.url}/api/backup/import-musicfree")
                    .post(sampleBackup.toRequestBody(mediaJson))
                    .build(),
            ).execute().use { res ->
                assertEquals(200, res.code)
                val body = JSONObject(res.body!!.string())
                assertTrue(body.getBoolean("ok"))
                assertEquals(2, body.getInt("favoritesAdded"))
                assertEquals(1, body.getInt("playlistsImported"))
                assertEquals(3, body.getInt("songsImported"))
                assertEquals(1, body.getInt("unmatchedSongs"))
                val unmatched = body.getJSONArray("unmatchedPlatforms")
                assertEquals(1, unmatched.length())
                assertEquals("酷我", unmatched.getString(0))
                assertTrue(body.getString("message").contains("酷我"))
            }
            assertEquals(2, library.state.value.favorites.size)
            assertEquals(1, library.state.value.playlists.size)

            // 8) Header-token auth on /api/backup/import-musicfree also succeeds (idempotent re-import)
            client.newCall(
                Request.Builder()
                    .url("$baseOrigin/api/backup/import-musicfree")
                    .header("X-Remote-Token", token)
                    .post(sampleBackup.toRequestBody(mediaJson))
                    .build(),
            ).execute().use { res ->
                assertEquals(200, res.code)
                val body = JSONObject(res.body!!.string())
                assertTrue(body.getBoolean("ok"))
                assertEquals(0, body.getInt("songsImported"))
            }
        } finally {
            phone.close()
        }
    }

    private fun isolatedPrefsContext(): Context {
        val dir = File(context.cacheDir, "musicfree-pref-test-${UUID.randomUUID()}").apply { mkdirs() }
        val prefix = "test_${UUID.randomUUID()}"
        return object : ContextWrapper(context) {
            override fun getFilesDir(): File = dir
            override fun getSharedPreferences(name: String, mode: Int) =
                context.getSharedPreferences("$prefix-$name", mode)
        }
    }

    @Test
    fun libraryBackupSanitizesMalformedPrefTypesAndColdStartLoadsSafely() = runBlocking {
        val storage = isolatedPrefsContext()
        val library = MusicLibrary(storage)
        val plugins = Plugins(storage, PluginClient(context))
        val base = LibraryBackup.build(storage, library, plugins)
        val prefs = base.getJSONObject("preferences")
        prefs.put(
            "appearance",
            JSONObject()
                .put("theme", 1)
                .put("custom_theme_hue", 195.5)
                .put("mini_lyrics", "true")
                .put("reduce_motion", true)
                .put("player_idle_minutes", 99)
                .put("player_idle_action", "invalid_action")
                .put("unknown_key", "drop_me"),
        )
        prefs.put(
            "playback",
            JSONObject()
                .put("quality", "flac")
                .put("auto_resume", 123)
                .put("mode", "bogus_mode"),
        )
        prefs.put(
            "home",
            JSONObject()
                .put("hidden_shelves", JSONArray().put("recent").put(42))
                .put("recommendation_plugin", "p2"),
        )
        prefs.put(
            "source_platforms",
            JSONObject()
                .put("p1", "not_a_real_platform")
                .put("p2", "netease"),
        )
        prefs.put(
            "pinned_sources",
            JSONObject()
                .put("k1", "not-json")
                .put("k2", JSONObject().put("pluginId", "p2").put("data", JSONObject().put("id", "1")).toString()),
        )

        LibraryBackup.apply(storage, library, plugins, base)

        val appearance = storage.getSharedPreferences("appearance", Context.MODE_PRIVATE)
        assertFalse(appearance.contains("theme"))
        assertFalse(appearance.contains("custom_theme_hue"))
        assertFalse(appearance.contains("mini_lyrics"))
        assertFalse(appearance.contains("player_idle_minutes"))
        assertFalse(appearance.contains("player_idle_action"))
        assertFalse(appearance.contains("unknown_key"))
        assertTrue(appearance.getBoolean("reduce_motion", false))

        val playback = storage.getSharedPreferences("playback", Context.MODE_PRIVATE)
        assertEquals("flac", playback.getString("quality", ""))
        assertFalse(playback.contains("auto_resume"))
        assertFalse(playback.contains("mode"))

        val home = storage.getSharedPreferences("home", Context.MODE_PRIVATE)
        assertFalse(home.contains("hidden_shelves"))
        assertEquals("p2", home.getString("recommendation_plugin", ""))

        val platforms = storage.getSharedPreferences("source_platforms", Context.MODE_PRIVATE)
        assertFalse(platforms.contains("p1"))
        assertEquals("netease", platforms.getString("p2", ""))

        val pinned = storage.getSharedPreferences("pinned_sources", Context.MODE_PRIVATE)
        assertFalse(pinned.contains("k1"))
        assertTrue(pinned.contains("k2"))

        // Out-of-range hue in backup must also be skipped
        val outOfRangeBackup = LibraryBackup.build(storage, library, plugins)
        outOfRangeBackup.getJSONObject("preferences").getJSONObject("appearance").put("custom_theme_hue", 400)
        LibraryBackup.apply(storage, library, plugins, outOfRangeBackup)
        assertFalse(appearance.contains("custom_theme_hue"))

        // Corrupt values directly on disk must never crash AppPreferences.load() with ClassCastException
        appearance.edit()
            .putInt("theme", 1)
            .putFloat("custom_theme_hue", 195.5f)
            .putString("mini_lyrics", "yes")
            .commit()
        home.edit().putInt("hidden_shelves", 42).commit()
        playback.edit().putInt("mode", 7).putString("party_mode", "yes").commit()

        val loaded = AppPreferences.load(storage, persistPlaybackMode = false)
        assertEquals("gold", loaded.theme)
        assertEquals(tv.prism.ui.DEFAULT_CUSTOM_THEME_HUE, loaded.customThemeHue)
        assertFalse(loaded.showMiniLyrics)
        assertTrue(loaded.homeShelfHidden.isEmpty())
        assertFalse(loaded.partyMode)
        assertEquals(tv.prism.playback.PlaybackMode.SEQUENTIAL, loaded.playMode)
    }

    @Test
    fun libraryBackupRedactsCredentialsByDefaultAndIncludesWhenOptedIn() = runBlocking {
        val storage = isolatedPrefsContext()
        val library = MusicLibrary(storage)
        val plugins = Plugins(storage, PluginClient(context))
        val script = """
            module.exports = {
              platform: 'CredTest',
              userVariables: [
                { key: 'cookie', name: 'Cookie' },
                { key: 'token', name: 'Token' },
                { key: 'region', name: 'Region' }
              ],
              getMediaSource() { return {}; }
            };
        """.trimIndent()
        assertFalse(plugins.importSource(script).failed)
        val id = plugins.state.value.plugins.single().id
        plugins.setVariables(
            id,
            JSONObject().put("cookie", "SECRET_COOKIE_XYZ").put("token", "SECRET_TOKEN_XYZ").put("region", "hk"),
        )

        val defaultBackup = LibraryBackup.build(storage, library, plugins)
        val defaultVars = defaultBackup.getJSONObject("plugins").getJSONArray("plugins").getJSONObject(0).getJSONObject("variables")
        assertFalse("Default backup must strip cookie", defaultVars.has("cookie"))
        assertFalse("Default backup must strip token", defaultVars.has("token"))
        assertEquals("hk", defaultVars.getString("region"))
        // Live plugin variables in memory must stay untouched
        assertEquals("SECRET_COOKIE_XYZ", plugins.state.value.plugins.single().variables.getString("cookie"))

        val fullBackup = LibraryBackup.build(storage, library, plugins, includeCredentials = true)
        val fullVars = fullBackup.getJSONObject("plugins").getJSONArray("plugins").getJSONObject(0).getJSONObject("variables")
        assertEquals("SECRET_COOKIE_XYZ", fullVars.getString("cookie"))
        assertEquals("SECRET_TOKEN_XYZ", fullVars.getString("token"))
        assertEquals("hk", fullVars.getString("region"))
    }

    @Test
    fun importsOfficialMusicFreeV2EnvelopeWithStarredPlaylistsAndFutureVersion() = runBlocking {
        val storage = isolatedContext()
        val library = MusicLibrary(storage)
        val netease = plugin("plugin-netease", "网易云")
        val existingArtist = SavedSubject(netease.id, "artist", JSONObject().put("id", "ar1").put("name", "林俊杰"), netease.name)
        library.toggleSubject(existingArtist)

        val v2Backup = JSONObject()
            .put("format", "musicfree-backup")
            .put("version", 2)
            .put("createdAt", 1_765_000_000_000L)
            .put("origin", JSONObject().put("platform", "android").put("appVersion", "1.0.1").put("installationId", "inst-1"))
            .put(
                "sections",
                JSONObject()
                    .put(
                        "musicSheets",
                        JSONArray()
                            .put(
                                JSONObject()
                                    .put("id", "favorite")
                                    .put("title", "我喜欢")
                                    .put(
                                        "musicList",
                                        JSONArray().put(
                                            JSONObject()
                                                .put("id", 7788)
                                                .put("platform", "网易云")
                                                .put("title", "江南")
                                                .put("artist", "林俊杰")
                                                .put("duration", 268),
                                        ),
                                    ),
                            )
                            .put(
                                JSONObject()
                                    .put("id", "custom-v2-1")
                                    .put("title", "v2 自建歌单")
                                    .put("sortMode", "addedAtDesc")
                                    .put(
                                        "musicList",
                                        JSONArray().put(
                                            JSONObject()
                                                .put("id", "v2-song-1")
                                                .put("platform", "酷狗")
                                                .put("title", "光辉岁月")
                                                .put("artist", "Beyond"),
                                        ),
                                    ),
                            ),
                    )
                    .put(
                        "starredPlaylists",
                        JSONArray()
                            .put(
                                JSONObject()
                                    .put("id", 9001)
                                    .put("platform", "网易云")
                                    .put("title", "夜间开车")
                                    .put("coverImg", "https://img.example.test/cover.jpg")
                                    .put("createAt", 1_700_000_000_000L)
                                    .put("musicList", JSONArray()),
                            )
                            // Local starred entry should be ignored just like upstream MusicFree
                            .put(
                                JSONObject()
                                    .put("id", "local-sheet")
                                    .put("platform", "local")
                                    .put("title", "本地"),
                            ),
                    )
                    .put("plugins", JSONObject().put("installed", JSONArray()).put("subscriptions", JSONArray()))
                    .put("settings", JSONObject().put("values", JSONObject())),
            )
            .toString()

        val first = MusicFreeBackup.importInto(library, listOf(netease), v2Backup)
        assertEquals(1, first.favoritesAdded)
        assertEquals(1, first.playlistsCreated)
        assertEquals(1, first.starredAdded)
        assertEquals(2, first.songsImported)
        assertEquals(1, first.unmatchedSongs)
        assertEquals(listOf("酷狗"), first.unmatchedPlatforms)

        val state = MusicLibrary(storage).state.value
        val favSong = state.favorites.single()
        assertEquals(netease.id, favSong.pluginId)
        assertEquals("7788", favSong.data.getString("id"))
        val customSheet = state.playlists.single { it.name == "v2 自建歌单" }
        assertEquals(1, customSheet.songs.size)
        assertEquals(2, state.subjects.size)
        val starred = state.subjects.first { it.kind == "sheet" }
        assertEquals(netease.id, starred.pluginId)
        assertEquals("9001", starred.data.getString("id"))
        assertEquals("夜间开车", starred.title)
        assertEquals("https://img.example.test/cover.jpg", starred.artwork)

        // Selective v2 / future v3 with only starredPlaylists and empty favorite sheet
        val futureStarredOnly = JSONObject()
            .put("format", "musicfree-backup")
            .put("version", 3)
            .put("origin", JSONObject().put("platform", "desktop").put("appVersion", "1.0.1"))
            .put(
                "sections",
                JSONObject()
                    .put("musicSheets", JSONArray().put(JSONObject().put("id", "favorite").put("title", "我喜欢").put("musicList", JSONArray())))
                    .put(
                        "starredPlaylists",
                        JSONArray().put(
                            JSONObject()
                                .put("id", "star-2")
                                .put("platform", "网易云")
                                .put("title", "民谣精选"),
                        ),
                    ),
            )
            .toString()
        val futureRes = MusicFreeBackup.importInto(library, listOf(netease), futureStarredOnly)
        assertEquals(0, futureRes.songsImported)
        assertEquals(1, futureRes.starredAdded)
        assertTrue(futureRes.summaryMessage().contains("新增收藏歌单 1 个"))

        // Idempotent re-import
        val repeat = MusicFreeBackup.importInto(library, listOf(netease), v2Backup)
        assertEquals(0, repeat.songsImported)
        assertEquals(0, repeat.starredAdded)
        assertEquals(3, repeat.duplicatesSkipped)
    }
}
