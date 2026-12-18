package tv.prism.lyrics

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class LyricsUnitTest {
    private fun List<LyricLine>.cleaned() = forDisplay(clean = true, title = "", artist = "")

    @Test
    fun cleanLyricsSwitchRestoresCreditsHeadingAndWatermarkFromTheSamePayload() {
        val payload = LyricPayload("""
            [00:00]作词：甲
            [00:00]歌手甲 - 测试曲
            [00:01]未经著作权人许可，不得翻唱
            [00:05]作曲：乙
            [00:05]第一句
            [00:10]第二句
            [00:15]酷狗音乐 - 歌词提供
        """.trimIndent(), translation = "[00:05]Composed by: B\n[00:05]First\n[00:10]Second")
        val parsed = payload.lines()
        val clean = parsed.forDisplay(true, "测试曲", "歌手甲")
        assertEquals(listOf("第一句", "第二句"), clean.map { it.text })
        assertEquals(listOf("First", "Second"), clean.map { it.translation })
        val restored = parsed.forDisplay(false, "测试曲", "歌手甲")
        assertEquals(listOf("作词：甲", "歌手甲 - 测试曲", "未经著作权人许可，不得翻唱", "作曲：乙",
            "第一句", "第二句", "酷狗音乐 - 歌词提供"), restored.map { it.text })
        assertEquals("Composed by: B", restored[3].translation)
        assertEquals("第一句", restored[restored.lineIndexAt(5000)].text)
        assertEquals(clean, restored.forDisplay(true, "测试曲", "歌手甲"))
        assertTrue(LyricPayload("[00:00]作词：甲").lines().isEmpty())
    }

    @Test
    fun untimedLyricsRemainReadableWithoutPlaybackCuesOrActiveLines() {
        val lines = Lyrics.parse(
            "\uFEFF[ti:Demo]\r\n作词：Someone\r\n甲\n\n乙\n甲",
            translation = "First\nSecond\nThird",
            romanization = "jia\nyi\njia",
        ).cleaned()
        assertEquals(listOf("甲", "乙", "甲"), lines.map { it.text })
        assertEquals(listOf("Second", "yi"), lines[1].supportingLines)
        assertTrue(lines.none { it.isTimed })
        assertTrue(lyricCues(lines).isEmpty())
        assertEquals(-1, lines.lineIndexAt(0))
        assertEquals(-1, lines.lineIndexAt(10_000))
    }

    @Test
    fun plainAndTimedTracksCanBeMixedIndependently() {
        val lines = Lyrics.parse(
            "[00:00]作曲：Someone\n[00:01][00:03]甲\n[00:02]乙",
            translation = "First\nSecond",
            romanization = "[00:02.1]yi",
        ).cleaned()
        assertEquals(listOf("First", "Second", "First"), lines.map { it.translation })
        assertEquals(listOf(null, "yi", null), lines.map { it.romanization })
        assertEquals(2, lines.lineIndexAt(3_000L))
        val untimed = Lyrics.parse("甲\n乙", "[00:01]First\n[00:02]Second")
        assertTrue(untimed.none { it.isTimed })
        assertEquals("Second", untimed[1].translation)
    }

    @Test
    fun invalidTimingMetadataAndInstrumentalMarkersDoNotBecomePlainLyrics() {
        listOf(
            "[ti:No lyrics]\n[ar:Artist]\n[offset:250]", "\uFEFF{\"t\":0}", "[00:60]invalid",
            "[00:01.00]", "[1000,1000](1000,1000,0) ", "纯音乐，请欣赏", "纯音乐", "Instrumental",
        ).forEach { raw -> assertTrue(raw, Lyrics.parse(raw).isEmpty()) }
    }

    @Test
    fun parsePlainLrcSupportsMultiStampOffsetCreditsBareClosingAndOverlays() {
        val raw = """
            [offset:500]
            [00:00.00]作词/作曲：周杰伦
            [00:00.10]词：方文山
            [00:01.00]曲终人散
            [00:05.00][00:20.00]副歌第一句
            [00:10.00]
            [00:20.00]Chorus line alt
        """.trimIndent()
        val translation = "[00:01.55]Song ends and people part\n[00:20.50]Chorus translation"
        val romanization = "[00:01.50]qu zhong ren san"

        val lines = Lyrics.parse(raw, translation = translation, romanization = romanization).cleaned()

        // Credit lines filtered out, "曲终人散" kept with +500ms offset -> 1500ms.
        assertEquals(3, lines.size)

        val first = lines[0]
        assertEquals(1_500L, first.timeMs)
        assertEquals("曲终人散", first.text)
        assertEquals("Song ends and people part", first.translation)
        assertEquals("qu zhong ren san", first.romanization)
        assertEquals(listOf("Song ends and people part", "qu zhong ren san"), first.supportingLines)

        // Bare stamp [00:10.00] (+500ms = 10500ms) closes the [00:05.00] (+500ms = 5500ms) vocal line.
        val second = lines[1]
        assertEquals(5_500L, second.timeMs)
        assertEquals("副歌第一句", second.text)
        assertEquals(10_500L, second.endMs)

        // Same-timestamp lines grouped into additionalLines; translation overlay aligned at 20500ms.
        val third = lines[2]
        assertEquals(20_500L, third.timeMs)
        assertEquals("副歌第一句", third.text)
        assertEquals("Chorus translation", third.translation)
        assertEquals(listOf("Chorus line alt"), third.additionalLines)
    }

    @Test
    fun cleanLyricsStripsExpandedCreditsEnglishMetaAndPlatformWatermarksWithoutFalsePositives() {
        val raw = """
            [00:00.00]填词 - 方文山
            [00:00.10]谱曲：周杰伦
            [00:00.20]和声编写：张杰
            [00:00.30]母带后期：Chris Gehringer
            [00:00.40]笛子/古筝：某乐手
            [00:00.50]OP：杰威尔音乐
            [00:00.60]Lyrics by: Vincent Fang
            [00:00.70]Produced by - Jay Chou
            [00:00.80]腾讯音乐人 · 未经著作权人许可，不得翻唱、翻录或使用
            [00:00.90]QQ音乐版权所有，不得用于商业用途
            [00:01.00]酷狗音乐 - 歌词提供
            [00:01.10]特别鸣谢：所有乐迷
            [00:02.00]曲终人散后我依然记得
            [00:05.00]X-Men never fade away
            [00:08.00]一曲相思寄明月
        """.trimIndent()
        val lines = Lyrics.parse(raw).cleaned()
        assertEquals(
            listOf("曲终人散后我依然记得", "X-Men never fade away", "一曲相思寄明月"),
            lines.map { it.text },
        )
    }

    @Test
    fun parseEnhancedLrcParsesTimedWordsAndMultiStampShift() {
        val raw = "[00:01.00][00:11.00]Hello <00:01.50>world <00:02.00>"

        val lines = Lyrics.parse(raw)
        assertEquals(2, lines.size)

        val firstWords = lines[0].words
        assertNotNull(firstWords)
        assertEquals("Hello world", lines[0].text)
        assertEquals(2, firstWords!!.size)
        assertEquals(LyricWord(1_000L, "Hello ", 1_500L), firstWords[0])
        assertEquals(LyricWord(1_500L, "world", 2_000L), firstWords[1])
        assertEquals(2_000L, lines[0].knownEndMs)

        val secondWords = lines[1].words!!
        assertEquals(11_000L, lines[1].timeMs)
        assertEquals(11_000L, secondWords[0].startMs)
        assertEquals(11_500L, secondWords[0].endMs)
        assertEquals(11_500L, secondWords[1].startMs)
        assertEquals(12_000L, secondWords[1].endMs)
    }

    @Test
    fun parseYrcAndQrcWordTimingsAndPlainMsHeader() {
        val yrcRaw = "[offset:100]\n[1000,2000](1000,500,0)你(1500,600,0)好"
        val yrcLines = Lyrics.parse(yrcRaw)
        assertEquals(1, yrcLines.size)
        assertEquals(1_100L, yrcLines[0].timeMs)
        assertEquals("你好", yrcLines[0].text)
        assertEquals(
            listOf(LyricWord(1_100L, "你", 1_600L), LyricWord(1_600L, "好", 2_200L)),
            yrcLines[0].words,
        )

        val qrcRaw = "[2000,1500]晴(2000,500)天(2500,800)!"
        val qrcLines = Lyrics.parse(qrcRaw)
        assertEquals(1, qrcLines.size)
        assertEquals(2_000L, qrcLines[0].timeMs)
        assertEquals("晴天!", qrcLines[0].text)
        assertEquals(
            listOf(LyricWord(2_000L, "晴", 2_500L), LyricWord(2_500L, "天!", 3_300L)),
            qrcLines[0].words,
        )

        val plainMsRaw = "[4000,1200]Plain ms line"
        val plainMsLines = Lyrics.parse(plainMsRaw)
        assertEquals(1, plainMsLines.size)
        assertEquals(4_000L, plainMsLines[0].timeMs)
        assertEquals(5_200L, plainMsLines[0].endMs)
        assertNull(plainMsLines[0].words)
    }

    @Test
    fun parseStructuredPreservesSegmentsVoiceBackgroundAndDegradesInvalidSegments() {
        val structured = JSONArray()
            .put(
                JSONObject()
                    .put("start", 1_000)
                    .put("end", 3_000)
                    .put("voice", "v1")
                    .put(
                        "original",
                        JSONArray()
                            .put(JSONObject().put("text", "Hello ").put("start", 1_000).put("end", 1_800))
                            .put(JSONObject().put("text", "world").put("start", 1_800).put("end", 2_900)),
                    ),
            )
            .put(
                JSONObject()
                    .put("start", 2_500)
                    .put("end", 3_200)
                    .put("isBackground", true)
                    .put("voice", "bg")
                    .put("original", "(yeah yeah)"),
            )
            // Out-of-order segment timestamp degrades to plain string (words == null) while keeping text.
            .put(
                JSONObject()
                    .put("start", 4_000)
                    .put("end", 6_000)
                    .put(
                        "original",
                        JSONArray()
                            .put(JSONObject().put("text", "Second ").put("start", 4_500))
                            .put(JSONObject().put("text", "line").put("start", 4_100)),
                    ),
            )
            // Malformed line (negative start) is silently dropped without failing valid siblings.
            .put(JSONObject().put("start", -50).put("original", "invalid"))

        // Hybrid top-level translation (timed LRC within 300ms) + plain-text ordinal romanization.
        val topTranslation = "[00:01.20]你好世界\n[00:04.10]第二行"
        val topRomanization = "ni hao shi jie\ndi er hang"

        val lines = Lyrics.parseStructured(
            lines = structured,
            translation = topTranslation,
            romanization = topRomanization,
        )

        assertEquals(3, lines.size)

        val line0 = lines[0]
        assertEquals(1_000L, line0.timeMs)
        assertEquals(3_000L, line0.endMs)
        assertEquals("Hello world", line0.text)
        assertEquals("v1", line0.voice)
        assertFalse(line0.isBackground)
        assertEquals(
            listOf(LyricWord(1_000L, "Hello ", 1_800L), LyricWord(1_800L, "world", 2_900L)),
            line0.words,
        )
        assertEquals("你好世界", line0.translation)
        assertEquals("ni hao shi jie", line0.romanization)

        // Background line is skipped by top-level hybrid overlay alignment.
        val bgLine = lines[1]
        assertEquals(2_500L, bgLine.timeMs)
        assertTrue(bgLine.isBackground)
        assertEquals("bg", bgLine.voice)
        assertNull(bgLine.translation)
        assertNull(bgLine.romanization)

        // Degraded line preserves full text and gets second translation + romanization.
        val degraded = lines[2]
        assertEquals(4_000L, degraded.timeMs)
        assertEquals("Second line", degraded.text)
        assertNull(degraded.words)
        assertEquals("第二行", degraded.translation)
        assertEquals("di er hang", degraded.romanization)
    }

    @Test
    fun parseStructuredNormalizesAllBackgroundLinesToMainAndRespectsInlineTranslation() {
        val allBg = JSONArray()
            .put(JSONObject().put("start", 1_000).put("isBackground", true).put("original", "Line A").put("translation", "Inline A"))
            .put(JSONObject().put("start", 3_000).put("isBackground", true).put("original", "Line B"))

        val lines = Lyrics.parseStructured(allBg, translation = "[00:01.00]Ignored Top Level", romanization = "A\nB")
        assertTrue(lines.all { it.romanization == null })

        assertEquals(2, lines.size)
        assertTrue(lines.none { it.isBackground })
        // Top-level translation is not merged when any structured line already provides translation.
        assertEquals("Inline A", lines[0].translation)
        assertNull(lines[1].translation)
        assertTrue(Lyrics.parseStructured(null).isEmpty())
        assertTrue(Lyrics.parseStructured(JSONArray()).isEmpty())
    }

    @Test
    fun lineIndexAtSkipsBackgroundLinesAndHandlesBoundaries() {
        assertEquals(-1, emptyList<LyricLine>().lineIndexAt(1_000L))

        val lines = listOf(
            LyricLine(timeMs = 1_000L, text = "Intro bg", isBackground = true),
            LyricLine(timeMs = 2_000L, text = "Main 1"),
            LyricLine(timeMs = 3_500L, text = "Echo bg", isBackground = true),
            LyricLine(timeMs = 5_000L, text = "Main 2"),
        )

        assertEquals(-1, lines.lineIndexAt(500L))
        assertEquals(-1, lines.lineIndexAt(1_500L)) // only background line precedes 1500ms
        assertEquals(1, lines.lineIndexAt(2_000L))
        assertEquals(1, lines.lineIndexAt(3_500L)) // skips background line at index 2
        assertEquals(1, lines.lineIndexAt(4_999L))
        assertEquals(3, lines.lineIndexAt(5_000L))
        assertEquals(3, lines.lineIndexAt(99_000L))
    }

    @Test
    fun lyricCuesInsertsInstrumentalGapsForTimedAndPlainLrc() {
        val timedLines = listOf(
            LyricLine(timeMs = 6_000L, text = "First", endMs = 8_000L),
            LyricLine(timeMs = 9_000L, text = "Short gap", endMs = 10_000L),
            LyricLine(timeMs = 12_000L, text = "Bg echo", endMs = 13_000L, isBackground = true),
            LyricLine(timeMs = 18_000L, text = "After long gap", endMs = 20_000L),
        )
        val timedCues = lyricCues(timedLines)
        assertEquals(
            listOf(
                LyricCue.Gap(0L, 6_000L),
                LyricCue.Line(6_000L, 0),
                LyricCue.Line(9_000L, 1),
                LyricCue.Line(12_000L, 2),
                LyricCue.Gap(13_000L, 18_000L),
                LyricCue.Line(18_000L, 3),
            ),
            timedCues,
        )

        // Plain LRC without knownEndMs only cues the final 4s of a >= 15s interval.
        val plainLines = listOf(
            LyricLine(timeMs = 1_000L, text = "Line 1"),
            LyricLine(timeMs = 10_000L, text = "Line 2"), // 9s interval -> no gap
            LyricLine(timeMs = 26_000L, text = "Line 3"), // 16s interval -> trailing 4s gap [22000, 26000]
        )
        val plainCues = lyricCues(plainLines)
        assertEquals(
            listOf(
                LyricCue.Line(1_000L, 0),
                LyricCue.Line(10_000L, 1),
                LyricCue.Gap(22_000L, 26_000L),
                LyricCue.Line(26_000L, 2),
            ),
            plainCues,
        )
    }

    @Test
    fun withoutOpeningHeadingDropsMatchingTitleArtistBannerOnly() {
        val banner = listOf(
            LyricLine(timeMs = 0L, text = "晴天 - 周杰伦 (Jay Chou)"),
            LyricLine(timeMs = 5_000L, text = "故事的小黄花"),
        )
        val stripped = banner.withoutOpeningHeading("晴天", "周杰伦")
        assertEquals(1, stripped.size)
        assertEquals("故事的小黄花", stripped.single().text)

        // Late opening line (> 2000ms) is preserved.
        val lateBanner = listOf(
            LyricLine(timeMs = 2_500L, text = "晴天 - 周杰伦"),
            LyricLine(timeMs = 5_000L, text = "故事的小黄花"),
        )
        assertEquals(2, lateBanner.withoutOpeningHeading("晴天", "周杰伦").size)
    }

    @Test
    fun lyricsHttpHandlesSuccess404ErrorAndRejectsOver2MiBBodies() {
        val server = MockWebServer()
        try {
            server.start()

            // 1. Normal 200 JSON response + query encoding + headers
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"lyric":"[00:01.00]Hi"}"""))
            val url = LyricsHttp.url(
                server.url("/search").toString(),
                "track" to "晴天",
                "empty" to "   ",
                "missing" to null,
            )
            val json = LyricsHttp.json(url, referer = "https://music.example.com", appAgent = true)
            assertNotNull(json)
            assertEquals("[00:01.00]Hi", json!!.getString("lyric"))
            val recorded = server.takeRequest()
            assertEquals("https://music.example.com", recorded.getHeader("Referer"))
            assertEquals("application/json", recorded.getHeader("Accept"))
            assertTrue(recorded.getHeader("User-Agent").orEmpty().startsWith("PrismAura/"))
            assertTrue(recorded.path.orEmpty().contains("track="))
            assertFalse(recorded.path.orEmpty().contains("empty="))

            // 2. 404 returns null
            server.enqueue(MockResponse().setResponseCode(404).setBody("not found"))
            assertNull(LyricsHttp.get(server.url("/missing")))

            // 3. 500 throws IOException
            server.enqueue(MockResponse().setResponseCode(500).setBody("server error"))
            assertThrowsIoException { LyricsHttp.get(server.url("/err")) }

            // 4. Oversized body (> 2 MiB) with Content-Length header rejected immediately
            val oversized = "a".repeat(2 * 1024 * 1024 + 1024)
            server.enqueue(MockResponse().setResponseCode(200).setBody(oversized))
            val contentLengthErr = assertThrowsIoException { LyricsHttp.get(server.url("/huge-cl")) }
            assertTrue(contentLengthErr.message.orEmpty().contains("exceeds"))

            // 5. Oversized chunked body (> 2 MiB, unknown Content-Length) rejected while streaming
            server.enqueue(MockResponse().setResponseCode(200).setChunkedBody(oversized, 32 * 1024))
            val chunkedErr = assertThrowsIoException { LyricsHttp.get(server.url("/huge-chunked")) }
            assertTrue(chunkedErr.message.orEmpty().contains("exceeds"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun invertedOrNegativeWidthWordGlyphBoundsNeverThrowInKaraokeRegionClamp() {
        val inverted = androidx.compose.ui.geometry.Rect(100f, 12f, 99.875f, 42f) // width = -0.125f
        val normalized = tv.prism.ui.playback.mergeNormalizedLyricBounds(listOf(inverted))
        assertTrue("Normalized glyph rect width must be non-negative: $normalized", normalized.width >= 0f)
        assertEquals(0.125f, normalized.width, 0.0001f)
        assertEquals(0f, tv.prism.ui.playback.clampLyricRegionFill(0.5f, 120f, 0f, -0.125f), 0.0001f)
        assertEquals(0f, tv.prism.ui.playback.clampLyricRegionFill(0.5f, 120f, 0f, 0f), 0.0001f)
        assertEquals(30f, tv.prism.ui.playback.clampLyricRegionFill(0.5f, 60f, 0f, 40f), 0.0001f)
    }

    @Test
    fun inlineSuppliedLyricIgnoresHttpUrlsAndPreservesEmbeddedLrc() {
        val withUrl = tv.prism.library.Song(
            pluginId = "p1",
            data = JSONObject().put("id", "1").put("lrc", "https://example.com/song.lrc"),
        )
        assertEquals("", tv.prism.inlineSuppliedLyric(withUrl))

        val withHttpUrl = tv.prism.library.Song(
            pluginId = "p1",
            data = JSONObject().put("id", "2").put("lrc", "HTTP://example.com/song.lrc"),
        )
        assertEquals("", tv.prism.inlineSuppliedLyric(withHttpUrl))

        val withInlineLrc = tv.prism.library.Song(
            pluginId = "p1",
            data = JSONObject().put("id", "3").put("lrc", "[00:01.00]Hello"),
        )
        assertEquals("[00:01.00]Hello", tv.prism.inlineSuppliedLyric(withInlineLrc))

        val withRawAndUrl = tv.prism.library.Song(
            pluginId = "p1",
            data = JSONObject()
                .put("id", "4")
                .put("rawLrc", "[00:02.00]Priority")
                .put("lrc", "https://example.com/ignored.lrc"),
        )
        assertEquals("[00:02.00]Priority", tv.prism.inlineSuppliedLyric(withRawAndUrl))
    }

    @Test
    fun parseRejectsEncryptedKrcAndControlCharPayloadsAsPlainText() {
        assertTrue(Lyrics.parse("krc1encryptedPayloadBytes").isEmpty())
        assertTrue(Lyrics.parse("KRC1\u0001\u0002payload").isEmpty())
        assertTrue(Lyrics.parse("Hello\u0000World").isEmpty())
    }

    @Test
    fun parseDuplicateTimestampLrcKeepsPlainTranslationOrdinalsAligned() {
        val raw = """
            [00:01.00]Line A
            [00:01.00]Line A Harmony
            [00:05.00]Line B
        """.trimIndent()
        val translation = "第一句译文\n第二句译文"
        val parsed = Lyrics.parse(raw, translation = translation)
        assertEquals(2, parsed.size)
        assertEquals("第一句译文", parsed[0].translation)
        assertEquals("第二句译文", parsed[1].translation)
    }

    @Test
    fun lyricSearchTypeRequiresExplicitDeclarationInSupportedSearchType() {
        val omitted = tv.prism.sources.Plugin(
            id = "p-omit",
            url = "",
            source = "",
            metadata = JSONObject().put("platform", "Legacy").put("search", true).put("lyric", true),
            variables = JSONObject(),
        )
        assertTrue(omitted.supportsSearchType("music"))
        assertTrue(omitted.supportsSearchType("playlist"))
        assertFalse(omitted.supportsSearchType("lyric"))

        val declared = tv.prism.sources.Plugin(
            id = "p-lyric",
            url = "",
            source = "",
            metadata = JSONObject()
                .put("platform", "LyricCapable")
                .put("search", true)
                .put("lyric", true)
                .put("supportedSearchType", org.json.JSONArray().put("music").put("lyric")),
            variables = JSONObject(),
        )
        assertTrue(declared.supportsSearchType("lyric"))
    }

    @Test
    fun fallbackFailureDoesNotPoisonCleanPrimaryMissIntoLyricError() {
        assertFalse(
            tv.prism.shouldTreatExhaustedLyricRaceAsError(
                hasPrimaryLyric = true,
                primary = tv.prism.playback.RaceOutcome.Miss,
                fallback = tv.prism.playback.RaceOutcome.Failed(),
            ),
        )
        assertTrue(
            tv.prism.shouldTreatExhaustedLyricRaceAsError(
                hasPrimaryLyric = true,
                primary = tv.prism.playback.RaceOutcome.Failed(),
                fallback = tv.prism.playback.RaceOutcome.Miss,
            ),
        )
        assertFalse(
            tv.prism.shouldTreatExhaustedLyricRaceAsError(
                hasPrimaryLyric = false,
                primary = tv.prism.playback.RaceOutcome.Miss,
                fallback = tv.prism.playback.RaceOutcome.Miss,
            ),
        )
        assertTrue(
            tv.prism.shouldTreatExhaustedLyricRaceAsError(
                hasPrimaryLyric = false,
                primary = tv.prism.playback.RaceOutcome.Miss,
                fallback = tv.prism.playback.RaceOutcome.Failed(),
            ),
        )
        assertTrue(
            tv.prism.shouldTreatExhaustedLyricRaceAsError(
                hasPrimaryLyric = true,
                primary = tv.prism.playback.RaceOutcome.Failed(),
                fallback = null,
            ),
        )
        assertFalse(
            tv.prism.shouldTreatExhaustedLyricRaceAsError(
                hasPrimaryLyric = false,
                primary = tv.prism.playback.RaceOutcome.Miss,
                fallback = null,
            ),
        )
    }

    @Test
    fun cleanStructuredLyricsFilterProductionCreditsAndWatermarks() {
        val raw = JSONArray()
            .put(JSONObject().put("start", 100).put("original", "作词：Kuang Yu / 王力宏"))
            .put(JSONObject().put("start", 500).put("original", "作曲：王力宏"))
            .put(JSONObject().put("start", 900).put("original", "编曲：吴庆隆"))
            .put(JSONObject().put("start", 1_200).put("original", "未经著作权人许可，不得翻唱"))
            .put(JSONObject().put("start", 3_000).put("original", "举头望无尽灰云"))
            .put(JSONObject().put("start", 7_000).put("original", "那季节叫做寂寞"))

        val lines = Lyrics.parseStructured(raw).cleaned()
        assertEquals(listOf("举头望无尽灰云", "那季节叫做寂寞"), lines.map { it.text })
    }

    @Test
    fun cleanStructuredLyricsFilterCreditsFromTopLevelPlainAndTimedOverlays() {
        val rawPlain = JSONArray()
            .put(JSONObject().put("start", 0).put("original", "作词：方文山"))
            .put(JSONObject().put("start", 500).put("original", "作曲：周杰伦"))
            .put(JSONObject().put("start", 3_000).put("original", "举头望无尽灰云"))
            .put(JSONObject().put("start", 7_000).put("original", "那季节叫做寂寞"))

        val plainTranslation = """
            [ti:Demo]
            作词：方文山
            Lyrics by: Vincent Fang
            Looking up at endless gray clouds
            That season is called loneliness
        """.trimIndent()
        val plainRomanization = """
            作词：方文山
            作曲：周杰伦
            ju tou wang wu jin hui yun
            na ji jie jiao zuo ji mo
        """.trimIndent()

        val withCredits = Lyrics.parseStructured(
            lines = rawPlain,
            translation = plainTranslation,
            romanization = plainRomanization,
        )
        assertEquals("Lyrics by: Vincent Fang", withCredits[1].translation)
        assertEquals("作曲：周杰伦", withCredits[1].romanization)
        val plainMerged = withCredits.cleaned()
        assertEquals(listOf("举头望无尽灰云", "那季节叫做寂寞"), plainMerged.map { it.text })
        assertEquals(
            listOf("Looking up at endless gray clouds", "That season is called loneliness"),
            plainMerged.map { it.translation },
        )
        assertEquals(
            listOf("ju tou wang wu jin hui yun", "na ji jie jiao zuo ji mo"),
            plainMerged.map { it.romanization },
        )

        // Timed credit at 00:00.00 must not attach to a first vocal line within 300ms tolerance.
        val rawTimed = JSONArray()
            .put(JSONObject().put("start", 0).put("original", "作词：方文山"))
            .put(JSONObject().put("start", 200).put("original", "故事的小黄花"))
            .put(JSONObject().put("start", 5_000).put("original", "从出生那年就飘着"))
        val timedTranslation = """
            [00:00.00]作词：方文山
            [00:05.00]Floating since the year I was born
        """.trimIndent()

        val timed = Lyrics.parseStructured(rawTimed, translation = timedTranslation)
        assertEquals("作词：方文山", timed.first().translation)
        val timedMerged = timed.cleaned()
        assertEquals(listOf("故事的小黄花", "从出生那年就飘着"), timedMerged.map { it.text })
        assertNull(timedMerged[0].translation)
        assertEquals("Floating since the year I was born", timedMerged[1].translation)
    }

    @Test
    fun combineExternalLookupsRequiresAllSourcesFailedBeforeReportingFailed() {
        val low = LyricLookup.Found(LyricPayload(text = "[00:01.00]low", score = 10))
        val high = LyricLookup.Found(LyricPayload(text = "[00:01.00]high", score = 50))
        assertEquals(high, LyricSources.combineExternalLookups(listOf(low, LyricLookup.Failed, high)))
        assertEquals(LyricLookup.Missing, LyricSources.combineExternalLookups(listOf(LyricLookup.Missing, LyricLookup.Failed)))
        assertEquals(LyricLookup.Failed, LyricSources.combineExternalLookups(listOf(LyricLookup.Failed, LyricLookup.Failed)))
        assertEquals(LyricLookup.Missing, LyricSources.combineExternalLookups(emptyList()))
    }

    @Test
    fun lyricQualityRankOrdersTiersAndSupportingTextTieBreakers() {
        val empty = tv.prism.lyricQualityRank(emptyList())
        val emptyLoading = tv.prism.lyricQualityRank(emptyList(), status = LyricStatus.Loading)
        val instrumentalFromRaw = tv.prism.lyricQualityRank(emptyList(), rawText = "纯音乐，请欣赏")
        val instrumentalFromStatus = tv.prism.lyricQualityRank(emptyList(), status = LyricStatus.Empty("纯音乐 · 暂无歌词"))
        val untimed = tv.prism.lyricQualityRank(listOf(LyricLine(timeMs = -1L, text = "Plain line")))
        val untimedWithSub = tv.prism.lyricQualityRank(
            listOf(LyricLine(timeMs = -1L, text = "Plain line", translation = "译文")),
        )
        val timedNoSub = tv.prism.lyricQualityRank(
            listOf(LyricLine(timeMs = 1_000L, text = "Timed line")),
        )
        val timedWithTranslation = tv.prism.lyricQualityRank(
            listOf(LyricLine(timeMs = 1_000L, text = "Timed line", translation = "时间轴译文")),
        )
        val wordTimedNoSub = tv.prism.lyricQualityRank(
            listOf(
                LyricLine(
                    timeMs = 1_000L,
                    text = "Word timed",
                    words = listOf(LyricWord(1_000L, "Word ", 1_400L), LyricWord(1_400L, "timed", 1_900L)),
                ),
            ),
        )
        val wordTimedWithRomanization = tv.prism.lyricQualityRank(
            listOf(
                LyricLine(
                    timeMs = 1_000L,
                    text = "你好",
                    words = listOf(LyricWord(1_000L, "你", 1_400L), LyricWord(1_400L, "好", 1_900L)),
                    romanization = "ni hao",
                ),
            ),
        )
        val wordTimedWithTranslation = tv.prism.lyricQualityRank(
            listOf(
                LyricLine(
                    timeMs = 1_000L,
                    text = "Hello",
                    words = listOf(LyricWord(1_000L, "Hello", 1_600L)),
                    translation = "你好",
                ),
            ),
        )

        assertEquals(tv.prism.LyricQualityRank(tv.prism.LyricQualityTier.EMPTY, false), empty)
        assertEquals(empty, emptyLoading)
        assertEquals(tv.prism.LyricQualityRank(tv.prism.LyricQualityTier.INSTRUMENTAL, false), instrumentalFromRaw)
        assertEquals(instrumentalFromRaw, instrumentalFromStatus)
        assertEquals(wordTimedWithRomanization, wordTimedWithTranslation)

        val ordered = listOf(
            empty,
            instrumentalFromRaw,
            untimed,
            untimedWithSub,
            timedNoSub,
            timedWithTranslation,
            wordTimedNoSub,
            wordTimedWithRomanization,
        )
        for (i in 0 until ordered.lastIndex) {
            assertTrue(
                "Expected ${ordered[i]} < ${ordered[i + 1]}",
                ordered[i] < ordered[i + 1],
            )
        }
    }

    private fun assertThrowsIoException(block: () -> Unit): IOException {
        try {
            block()
            throw AssertionError("Expected IOException")
        } catch (e: IOException) {
            return e
        }
    }
}
