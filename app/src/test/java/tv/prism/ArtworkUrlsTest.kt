package tv.prism

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.prism.catalog.Discovery
import tv.prism.remote.putRemoteArtwork
import tv.prism.remote.remoteThumbnailUrl
import tv.prism.sources.ArtworkUrls
import tv.prism.ui.discovery.chartSubtitleOf
import tv.prism.ui.discovery.inlineChartPreviewLines
import tv.prism.ui.widgets.artworkMonogramInitial
import tv.prism.ui.widgets.buildNoteInlineText
import tv.prism.ui.widgets.prismColors

class ArtworkUrlsTest {

    @Test
    fun thumbnailOrNullRewritesRawAndOversizedNeteaseQqAndKuwoCovers() {
        // Raw NetEase playlist covers without ?param= upgrade to https + 300y300
        assertEquals(
            "https://p1.music.126.net/bSiDuk_4o0H5XlZKXNqN9w==/109951174237008932.jpg?param=300y300",
            ArtworkUrls.thumbnailOrNull("http://p1.music.126.net/bSiDuk_4o0H5XlZKXNqN9w==/109951174237008932.jpg", 280),
        )
        assertEquals(
            "https://p2.music.126.net/abc/123.jpg?param=300y300",
            ArtworkUrls.thumbnailOrNull("https://p2.music.126.net/abc/123.jpg", 280),
        )
        // Preserves existing query params and #fragment when appending param=300y300
        assertEquals(
            "https://p3.music.126.net/abc/123.jpg?v=1&param=300y300#cover",
            ArtworkUrls.thumbnailOrNull("https://p3.music.126.net/abc/123.jpg?v=1#cover", 280),
        )
        // Downsizes oversized NetEase param=1080y1080 while keeping compact param=200y200 untouched
        assertEquals(
            "https://p1.music.126.net/abc/123.jpg?param=300y300",
            ArtworkUrls.thumbnailOrNull("https://p1.music.126.net/abc/123.jpg?param=1080y1080", 280),
        )
        assertNull(
            ArtworkUrls.thumbnailOrNull("https://p1.music.126.net/abc/123.jpg?param=200y200", 280),
        )

        // QQ 800x800 / 500x500 downsized to 300x300 for grid thumbnails; 300x300 left untouched
        assertEquals(
            "https://y.gtimg.cn/music/photo_new/T002R300x300M000001UU6t44MTqcq.jpg",
            ArtworkUrls.thumbnailOrNull("https://y.gtimg.cn/music/photo_new/T002R800x800M000001UU6t44MTqcq.jpg", 280),
        )
        assertNull(
            ArtworkUrls.thumbnailOrNull("https://y.gtimg.cn/music/photo_new/T002R300x300M000001UU6t44MTqcq.jpg", 280),
        )

        // Kuwo 500 downsized to 300; Kugou and unknown hosts untouched; large sampleSize > 360 returns null
        assertEquals(
            "https://img2.kuwo.cn/star/albumcover/300/s4s55/27/258803629.jpg",
            ArtworkUrls.thumbnailOrNull("https://img2.kuwo.cn/star/albumcover/500/s4s55/27/258803629.jpg", 280),
        )
        assertNull(ArtworkUrls.thumbnailOrNull("https://imge.kugou.com/stdmusic/400/20200101/test.jpg", 280))
        assertNull(ArtworkUrls.thumbnailOrNull("https://p2.music.126.net/abc/123.jpg", 720))
    }

    @Test
    fun artworkMonogramInitialStripsLeadingBracketsAndQuotes() {
        assertEquals("雪", artworkMonogramInitial("《雪花女神龙》"))
        assertEquals("2", artworkMonogramInitial("[2022] 年度歌单"))
        assertEquals("S", artworkMonogramInitial("shellvon喜欢的音乐"))
        assertEquals("♪", artworkMonogramInitial("   "))
    }

    @Test
    fun remoteArtworkUsesSizedThenOriginalCoversWithoutExposingFilteredUrls() {
        val qq = "https://y.gtimg.cn/music/photo_new/T002R300x300M000abc.jpg"
        val netease = "https://p1.music.126.net/abc/123.jpg?v=1"
        val filtered = listOf("$qq?token=private", "http://127.0.0.1/cover.jpg")
        val player = JSONObject().putRemoteArtwork(filtered + listOf(qq, netease), ArtworkUrls.Size.PLAYER)
        assertEquals(qq.replace("300x300", "800x800"), player.getString("artwork"))
        assertEquals(qq, player.getString("artworkFallback"))
        assertEquals(JSONArray(listOf("$netease&param=800y800", netease)).toString(), player.getJSONArray("artworkAlternates").toString())

        val tile = JSONObject().putRemoteArtwork(listOf(netease), ArtworkUrls.Size.PLAYLIST)
        assertEquals("$netease&param=500y500", tile.getString("artwork"))
        assertEquals(netease, tile.getString("artworkFallback"))
        val row = JSONObject().putRemoteArtwork(listOf(qq), ArtworkUrls.Size.THUMBNAIL)
        assertEquals(qq, row.getString("artwork"))
        assertFalse(row.has("artworkFallback"))
        assertTrue(JSONObject().putRemoteArtwork(filtered, ArtworkUrls.Size.THUMBNAIL).length() == 0)
        assertNull(ArtworkUrls.highResOrNull(netease))
        assertNull(ArtworkUrls.highResOrNull("$netease&param=1200y1200"))
    }

    @Test
    fun remoteThumbnailUrlDownsizesPublicUrlsAndRejectsPrivateHosts() {
        assertEquals(
            "https://p1.music.126.net/abc/123.jpg?param=300y300",
            remoteThumbnailUrl("http://p1.music.126.net/abc/123.jpg"),
        )
        assertEquals("", remoteThumbnailUrl("http://192.168.5.106:8080/cover.jpg"))
        assertEquals("", remoteThumbnailUrl("http://127.0.0.1/cover.jpg"))
        assertEquals("", remoteThumbnailUrl("http://10.0.0.8/cover.jpg"))
        assertEquals("", remoteThumbnailUrl("http://172.18.0.2/cover.jpg"))
        assertEquals("", remoteThumbnailUrl("http://localhost:3000/cover.jpg"))
        assertEquals("", remoteThumbnailUrl("http://[::1]/cover.jpg"))
        assertEquals("", remoteThumbnailUrl("javascript:alert(1)"))
    }

    @Test
    fun flattenDistinctChartsDeduplicatesSinglePlatformAndPreservesAggregateGroups() {
        val groups = JSONArray()
            .put(
                JSONObject().put("title", "热门榜单").put(
                    "data",
                    JSONArray()
                        .put(JSONObject().put("id", "hot").put("title", "热歌榜").put("period", "每日更新"))
                        .put(JSONObject().put("id", "new").put("title", "新歌榜")),
                )
            )
            .put(
                JSONObject().put("title", "巅峰榜").put(
                    "data",
                    JSONArray()
                        .put(JSONObject().put("id", "hot").put("title", "热歌榜"))
                        .put(JSONObject().put("id", "hot-dup").put("title", "热歌榜"))
                        .put(JSONObject().put("id", "soar").put("title", "飙升榜")),
                )
            )

        val single = Discovery.flattenDistinctCharts(groups, dedupeTitleAcrossGroups = true)
        assertEquals(listOf("热歌榜", "新歌榜", "飙升榜"), single.charts.map { it.optString("title") })
        assertEquals("热门榜单", single.groupTitles["hot"])
        assertEquals("巅峰榜", single.groupTitles["soar"])
        assertEquals("每日更新", chartSubtitleOf(single.charts.first()))

        // Aggregate plugins retain same-named charts across different platform groups while still deduping identical IDs
        val aggGroups = JSONArray()
            .put(JSONObject().put("title", "QQ音乐").put("data", JSONArray().put(JSONObject().put("id", "qq_hot").put("title", "热歌榜"))))
            .put(JSONObject().put("title", "网易云音乐").put("data", JSONArray().put(JSONObject().put("id", "wy_hot").put("title", "热歌榜"))))
        val agg = Discovery.flattenDistinctCharts(aggGroups, dedupeTitleAcrossGroups = false)
        assertEquals(2, agg.charts.size)
        assertEquals("QQ音乐", agg.groupTitles["qq_hot"])
        assertEquals("网易云音乐", agg.groupTitles["wy_hot"])

        val chartWithTop3 = JSONObject().put(
            "top3",
            JSONArray()
                .put(JSONObject().put("title", "夜曲").put("artist", "周杰伦"))
                .put(JSONObject().put("title", "富士山下").put("artist", "陈奕迅")),
        )
        assertEquals(listOf("1  夜曲 · 周杰伦", "2  富士山下 · 陈奕迅"), inlineChartPreviewLines(chartWithTop3))
    }

    @Test
    fun buildNoteInlineTextParsesNestedCodeInsideBoldAndParenthesesCleanly() {
        val colors = prismColors("gold")
        val rendered = buildNoteInlineText(
            "**独立插件调试 CLI（`prismaura@0.1.1`）**：兼容 v2（`1.0.x`）与中文`importPlaylist`接口",
            colors,
        )
        assertFalse("Must strip all backticks", rendered.text.contains('`'))
        assertFalse("Must strip bold markers", rendered.text.contains("**"))
        assertEquals(
            "独立插件调试 CLI（prismaura@0.1.1）：兼容 v2（1.0.x）与中文\u00A0importPlaylist\u00A0接口",
            rendered.text,
        )
        assertTrue(
            "Expected bold span on heading",
            rendered.spanStyles.any { it.item.fontWeight == FontWeight.SemiBold },
        )
        assertEquals(
            "Expected 3 monospace code spans (including one nested inside bold)",
            3,
            rendered.spanStyles.count { it.item.fontFamily == FontFamily.Monospace },
        )

        val globAndUrlInCode = buildNoteInlineText(
            "**路径匹配（`src/**/*.kt`）**：示例 `https://example.com/sub.json` 保留",
            colors,
        )
        assertEquals("路径匹配（src/**/*.kt）：示例 https://example.com/sub.json 保留", globAndUrlInCode.text)

        assertEquals("弋川", Discovery.primaryArtistName("弋川, 陈奕楠, 张三"))
        assertEquals("周杰伦", Discovery.primaryArtistName("周杰伦 / 费玉清"))
        assertEquals("Taylor Swift", Discovery.primaryArtistName("Taylor Swift feat. Bon Iver"))
    }
}
