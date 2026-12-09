package tv.prism.library

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.prism.sources.Plugin

class MusicFreeBackupUnitTest {

    private fun testPlugin(
        id: String,
        platform: String,
        name: String = "",
        enabled: Boolean = true,
    ): Plugin = Plugin(
        id = id,
        url = "https://example.com/$id.js",
        source = "",
        metadata = JSONObject().apply {
            put("platform", platform)
            if (name.isNotBlank()) put("name", name)
        },
        variables = JSONObject(),
        enabled = enabled,
    )

    @Test
    fun parsesV1BackupWithFavoritesCustomSheetsAndPlatformMatching() {
        val enabledQq = testPlugin(id = "qq-enabled", platform = "QQ音乐", enabled = true)
        val disabledQq = testPlugin(id = "qq-disabled", platform = "QQ音乐", enabled = false)
        val raw = """
            {
              "musicSheets": [
                {
                  "id": "favorite",
                  "title": "我喜欢",
                  "musicList": [
                    {
                      "id": 1001,
                      "title": "晴天",
                      "artist": [{"name": "周杰伦"}],
                      "album": "叶惠美",
                      "duration": 269000,
                      "platform": "QQ音乐"
                    }
                  ]
                },
                {
                  "id": "sheet-roadtrip",
                  "title": "夜晚兜风",
                  "musicList": [
                    {
                      "id": "ne-42",
                      "name": "富士山下",
                      "singer": "陈奕迅",
                      "duration": "04:19",
                      "platform": "网易云"
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        // Pass disabled plugin before enabled plugin to ensure enabled plugin takes precedence.
        val parsed = MusicFreeBackup.parse(raw, listOf(disabledQq, enabledQq))

        assertEquals(1, parsed.favorites.size)
        val fav = parsed.favorites.single()
        assertTrue(fav.matched)
        assertEquals("qq-enabled", fav.song.pluginId)
        assertEquals("1001", fav.song.data.getString("id"))
        assertEquals("周杰伦", fav.song.artist)
        assertEquals(269L, fav.song.data.getLong("duration"))

        assertEquals(1, parsed.playlists.size)
        assertEquals("夜晚兜风", parsed.playlists.single().name)
        val roadSong = parsed.playlists.single().songs.single()
        assertFalse(roadSong.matched)
        assertEquals("musicfree:网易云", roadSong.song.pluginId)
        assertEquals("网易云", roadSong.platformTag)
        assertEquals("富士山下", roadSong.song.title)
        assertEquals("陈奕迅", roadSong.song.artist)
        assertEquals(259L, roadSong.song.data.getLong("duration"))
    }

    @Test
    fun parsesV2EnvelopeWithMusicSheetsAndStarredPlaylists() {
        val qq = testPlugin(id = "p-qq", platform = "QQ音乐")
        val raw = """
            {
              "format": "musicfree-backup",
              "version": 2,
              "sections": {
                "musicSheets": [
                  {
                    "id": "default",
                    "title": "我喜欢",
                    "musicList": [
                      { "id": "s1", "title": "七里香", "artist": ["周杰伦", "合声"], "duration": "00:04:59", "platform": "QQ音乐" }
                    ]
                  }
                ],
                "starredPlaylists": [
                  {
                    "id": 9001,
                    "name": "华语精选",
                    "platform": "QQ音乐",
                    "coverImg": "https://img.example.com/cover.jpg",
                    "createAt": 1700000000000,
                    "musicList": "not-an-array"
                  },
                  {
                    "id": "local-1",
                    "title": "本地歌单",
                    "platform": "本地音乐"
                  },
                  {
                    "id": "ext-7",
                    "title": "外站收藏",
                    "platform": "Mystery Source!"
                  }
                ]
              }
            }
        """.trimIndent()

        val parsed = MusicFreeBackup.parse(raw, listOf(qq))

        assertEquals(1, parsed.favorites.size)
        assertEquals("周杰伦 / 合声", parsed.favorites.single().song.artist)
        assertEquals(299L, parsed.favorites.single().song.data.getLong("duration"))

        // Local starred playlist must be ignored; matched & unmatched external ones preserved.
        assertEquals(2, parsed.starredPlaylists.size)
        val firstStarred = parsed.starredPlaylists[0]
        assertTrue(firstStarred.matched)
        assertEquals("p-qq", firstStarred.subject.pluginId)
        assertEquals("sheet", firstStarred.subject.kind)
        assertEquals("9001", firstStarred.subject.data.getString("id"))
        assertEquals("华语精选", firstStarred.subject.title)
        assertEquals("https://img.example.com/cover.jpg", firstStarred.subject.artwork)
        assertEquals(1700000000000L, firstStarred.subject.data.getLong("createdAt"))
        assertFalse(firstStarred.subject.data.has("coverImg"))
        assertFalse(firstStarred.subject.data.has("musicList"))

        val secondStarred = parsed.starredPlaylists[1]
        assertFalse(secondStarred.matched)
        assertTrue(secondStarred.subject.pluginId.startsWith("musicfree:mystery_source_"))
        assertEquals("Mystery Source!", secondStarred.platformTag)
    }

    @Test
    fun hybridExportDeduplicatesIdenticalSheetIdAcrossMusicSheetsAndPlaylists() {
        val raw = """
            {
              "musicSheets": [
                {
                  "id": "same-id",
                  "title": "歌单A",
                  "musicList": [{ "id": "1", "title": "Song 1", "platform": "qq" }]
                }
              ],
              "playlists": [
                {
                  "id": "same-id",
                  "title": "歌单A",
                  "musicList": [{ "id": "1", "title": "Song 1", "platform": "qq" }]
                },
                {
                  "id": "second-id",
                  "title": "歌单B",
                  "musicList": [{ "id": "2", "title": "Song 2", "platform": "qq" }]
                }
              ]
            }
        """.trimIndent()

        val parsed = MusicFreeBackup.parse(raw, emptyList())
        assertEquals(listOf("歌单A", "歌单B"), parsed.playlists.map { it.name })
    }

    @Test
    fun handlesUtf8BomAndTruncatesLongPlaylistNameByCodePoints() {
        val emojiTitle = "🎵".repeat(70)
        val raw = "\uFEFF" + JSONObject()
            .put(
                "musicSheets",
                JSONArray().put(
                    JSONObject()
                        .put("id", "s1")
                        .put("title", emojiTitle)
                        .put("musicList", JSONArray().put(JSONObject().put("id", "1").put("title", "Track"))),
                ),
            )
            .toString()

        val parsed = MusicFreeBackup.parse(raw, emptyList())
        val name = parsed.playlists.single().name
        assertEquals(60, name.codePointCount(0, name.length))
        assertEquals("🎵".repeat(60), name)
    }

    @Test
    fun songDedupIdentityUsesKeyWhenIdPresentAndDeterministicHashWhenMissing() {
        val withId = Song("p1", JSONObject().put("id", "abc").put("title", "Hello"))
        assertEquals(withId.key, MusicFreeBackup.songDedupIdentity(withId))

        val noIdA = Song("p1", JSONObject().put("title", " Hello ").put("artist", "Alice").put("album", "A1"))
        val noIdB = Song("p1", JSONObject().put("title", "hello").put("artist", "ALICE").put("album", "a1"))
        val noIdOther = Song("p1", JSONObject().put("title", "Other").put("artist", "Alice").put("album", "A1"))

        val idA = MusicFreeBackup.songDedupIdentity(noIdA)
        assertTrue(idA.startsWith("p1#noid:"))
        assertEquals(idA, MusicFreeBackup.songDedupIdentity(noIdB))
        assertNotEquals(idA, MusicFreeBackup.songDedupIdentity(noIdOther))
    }

    @Test
    fun unmatchedPluginIdNormalizesSlugsAndHashesSpecialCharacters() {
        assertEquals("musicfree:unknown", MusicFreeBackup.unmatchedPluginId("   "))
        assertEquals("musicfree:netease", MusicFreeBackup.unmatchedPluginId("NetEase"))
        assertEquals("musicfree:酷狗音乐", MusicFreeBackup.unmatchedPluginId("酷狗音乐"))

        val specialA = MusicFreeBackup.unmatchedPluginId("Custom Source / v2")
        val specialB = MusicFreeBackup.unmatchedPluginId("Custom Source / v2")
        val specialC = MusicFreeBackup.unmatchedPluginId("Custom Source / v3")
        assertTrue(specialA.startsWith("musicfree:custom_source_v2_"))
        assertEquals(specialA, specialB)
        assertNotEquals(specialA, specialC)
    }

    @Test
    fun rejectsMalformedOversizedAndPrismAuraNativeBackups() {
        fun assertRejected(raw: String, expectedFragment: String) {
            try {
                MusicFreeBackup.parse(raw, emptyList())
                throw AssertionError("Expected IllegalArgumentException containing '$expectedFragment'")
            } catch (e: IllegalArgumentException) {
                assertTrue(
                    "Unexpected message: ${e.message}",
                    e.message.orEmpty().contains(expectedFragment),
                )
            }
        }

        assertRejected("   ", "备份内容为空")
        assertRejected("[1,2,3]", "有效的 JSON 对象")
        assertRejected("{invalid", "有效的 JSON 格式")
        assertRejected("""{"app":"PrismAura","playlists":[]}""", "PrismAura 原生备份")
        assertRejected("""{"schemaVersion":2,"playlists":[]}""", "PrismAura 原生备份")
        assertRejected("""{"playlists":[{"name":"p","songs":[]}]}""", "PrismAura 原生备份")
        assertRejected("""{"format":"musicfree-backup","version":1,"sections":{}}""", "不支持的 MusicFree 备份版本")
        assertRejected("""{"format":"musicfree-backup","version":2}""", "缺少 sections")
        assertRejected("""{"musicSheets":[{"id":"1","title":"空","musicList":[]}]}""", "没有可导入的歌曲")

        // > 4 MiB payload size cap
        val oversized = "{\"musicSheets\":[\"${"x".repeat(MusicFreeBackup.MAX_BACKUP_BYTES)}\"]}"
        assertRejected(oversized, "超过 4 MB")

        // > MAX_SHEETS (501 sheets)
        val tooManySheets = JSONArray().apply {
            repeat(MusicFreeBackup.MAX_SHEETS + 1) { i ->
                put(JSONObject().put("id", "s$i").put("musicList", JSONArray()))
            }
        }
        assertRejected(JSONObject().put("musicSheets", tooManySheets).toString(), "歌单数量超过上限")

        // > MAX_SONGS_PER_SHEET (10,001 items)
        val tooManySongs = JSONArray().apply {
            repeat(MusicFreeBackup.MAX_SONGS_PER_SHEET + 1) { put(JSONObject()) }
        }
        val sheetObj = JSONObject().put("id", "big").put("musicList", tooManySongs)
        assertRejected(
            JSONObject().put("musicSheets", JSONArray().put(sheetObj)).toString(),
            "单个歌单歌曲数量超过上限",
        )
    }

    @Test
    fun v2EnvelopeWithSectionsIsNotMisclassifiedAsNativeBackup() {
        val v2 = JSONObject()
            .put("format", "musicfree-backup")
            .put("version", 2)
            .put("sections", JSONObject().put("starredPlaylists", JSONArray()))
        assertFalse(MusicFreeBackup.isPrismAuraNativeBackup(v2))
    }

    @Test
    fun importResultSummaryMessageAndJsonCoverEmptyAndUnmatchedTruncation() {
        val allSkipped = MusicFreeImportResult(
            favoritesAdded = 0,
            playlistsCreated = 0,
            playlistsMerged = 0,
            playlistsImported = 0,
            songsImported = 0,
            duplicatesSkipped = 5,
            unmatchedSongs = 0,
            unmatchedPlatforms = emptyList(),
        )
        assertTrue(allSkipped.summaryMessage().contains("无需重复添加"))

        val rich = MusicFreeImportResult(
            favoritesAdded = 3,
            playlistsCreated = 2,
            playlistsMerged = 1,
            playlistsImported = 3,
            songsImported = 18,
            duplicatesSkipped = 2,
            unmatchedSongs = 4,
            unmatchedPlatforms = listOf("A", "B", "C", "D", "E"),
            starredAdded = 2,
        )
        val summary = rich.summaryMessage()
        assertTrue(summary.contains("新增收藏 3 首"))
        assertTrue(summary.contains("新建歌单 2 个、合并歌单 1 个"))
        assertTrue(summary.contains("新增收藏歌单 2 个"))
        assertTrue(summary.contains("A、B、C、D 等"))

        val json = rich.toJson()
        assertTrue(json.getBoolean("ok"))
        assertEquals(18, json.getInt("songsImported"))
        assertEquals(2, json.getInt("starredAdded"))
        assertEquals(5, json.getJSONArray("unmatchedPlatforms").length())
    }
}
