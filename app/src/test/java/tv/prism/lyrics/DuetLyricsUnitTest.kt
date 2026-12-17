package tv.prism.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DuetLyricsUnitTest {
    @Test
    fun kuwoStandaloneSurnameAndChorusLinesFoldIntoDuetSpatialRoles() {
        val raw = listOf(
            LyricLine(10_000L, "卢"),
            LyricLine(10_500L, "是否很惊讶 讲不出说话"),
            LyricLine(15_000L, "没错我是说 你想分手吗"),
            LyricLine(20_000L, "王"),
            LyricLine(20_400L, "曾给你驯服到 就像绵羊"),
            LyricLine(25_000L, "何解会反咬你一下 你知吗"),
            LyricLine(30_000L, "合"),
            LyricLine(30_500L, "回头望 伴你走 从来未曾幸福过"),
            LyricLine(35_000L, "赴过汤 蹈过火 沿途为何没爱河"),
        )

        val annotated = raw.withDuetAnnotations("卢巧音 / 王力宏")
        assertEquals(6, annotated.size)

        assertEquals("是否很惊讶 讲不出说话", annotated[0].text)
        assertEquals(LyricDuetRole.PRIMARY, annotated[0].duetRole)
        assertEquals("卢", annotated[0].speakerLabel)

        assertEquals("没错我是说 你想分手吗", annotated[1].text)
        assertEquals(LyricDuetRole.PRIMARY, annotated[1].duetRole)
        assertNull("Consecutive lines by same singer must not repeat speakerLabel", annotated[1].speakerLabel)

        assertEquals("曾给你驯服到 就像绵羊", annotated[2].text)
        assertEquals(LyricDuetRole.SECONDARY, annotated[2].duetRole)
        assertEquals("王", annotated[2].speakerLabel)

        assertEquals("何解会反咬你一下 你知吗", annotated[3].text)
        assertEquals(LyricDuetRole.SECONDARY, annotated[3].duetRole)
        assertNull(annotated[3].speakerLabel)

        assertEquals("回头望 伴你走 从来未曾幸福过", annotated[4].text)
        assertEquals(LyricDuetRole.CHORUS, annotated[4].duetRole)
        assertEquals("合", annotated[4].speakerLabel)

        assertEquals("赴过汤 蹈过火 沿途为何没爱河", annotated[5].text)
        assertEquals(LyricDuetRole.CHORUS, annotated[5].duetRole)
        assertNull(annotated[5].speakerLabel)
    }

    @Test
    fun inlineGenderAndChorusPrefixesStripCleanlyAndAssignSpatialRoles() {
        val raw = listOf(
            LyricLine(1_000L, "女：海平面远方开始阴霾"),
            LyricLine(5_000L, "男：悲伤要怎么平静纯白"),
            LyricLine(9_000L, "合：转身离开 分手说不出来"),
        )

        val annotated = raw.withDuetAnnotations("周杰伦、梁心颐")
        assertEquals(3, annotated.size)
        assertEquals("海平面远方开始阴霾", annotated[0].text)
        assertEquals(LyricDuetRole.PRIMARY, annotated[0].duetRole)
        assertEquals("女", annotated[0].speakerLabel)

        assertEquals("悲伤要怎么平静纯白", annotated[1].text)
        assertEquals(LyricDuetRole.SECONDARY, annotated[1].duetRole)
        assertEquals("男", annotated[1].speakerLabel)

        assertEquals("转身离开 分手说不出来", annotated[2].text)
        assertEquals(LyricDuetRole.CHORUS, annotated[2].duetRole)
        assertEquals("合", annotated[2].speakerLabel)
    }

    @Test
    fun structuredVoiceMetadataAssignsSpatialAlignmentWithoutRedundantLabels() {
        val raw = listOf(
            LyricLine(1_000L, "Line A1", voice = "v1"),
            LyricLine(4_000L, "Line A2", voice = "v1"),
            LyricLine(8_000L, "Line B1", voice = "v2"),
            LyricLine(12_000L, "Chorus", voice = "all"),
        )

        val annotated = raw.withDuetAnnotations("Artist A & Artist B")
        assertEquals(4, annotated.size)
        assertEquals(LyricDuetRole.PRIMARY, annotated[0].duetRole)
        assertNull(annotated[0].speakerLabel)
        assertEquals(LyricDuetRole.PRIMARY, annotated[1].duetRole)
        assertEquals(LyricDuetRole.SECONDARY, annotated[2].duetRole)
        assertNull(annotated[2].speakerLabel)
        assertEquals(LyricDuetRole.CHORUS, annotated[3].duetRole)
        assertEquals("合", annotated[3].speakerLabel)
    }

    @Test
    fun soloSongAndAmbiguousSharedSurnameNeverTriggerFalsePositives() {
        val solo = listOf(
            LyricLine(1_000L, "王"),
            LyricLine(2_000L, "爱"),
            LyricLine(3_000L, "一个人唱完"),
        )
        val soloResult = solo.withDuetAnnotations("王力宏")
        assertEquals(solo, soloResult)

        // Two artists sharing surname "周" must NOT treat single-char "周" as a speaker cue.
        val sharedSurname = listOf(
            LyricLine(1_000L, "周"),
            LyricLine(2_000L, "第一句"),
            LyricLine(3_000L, "周"),
            LyricLine(4_000L, "第二句"),
        )
        assertEquals(sharedSurname, sharedSurname.withDuetAnnotations("周杰伦 / 周华健"))
    }

    @Test
    fun threeOrMoreSingersKeepUniformAlignmentWhileFoldingSpeakerLines() {
        val raw = listOf(
            LyricLine(1_000L, "周"),
            LyricLine(2_000L, "第一段"),
            LyricLine(5_000L, "林"),
            LyricLine(6_000L, "第二段"),
            LyricLine(9_000L, "蔡"),
            LyricLine(10_000L, "第三段"),
            LyricLine(13_000L, "合"),
            LyricLine(14_000L, "大家一起唱"),
        )

        val annotated = raw.withDuetAnnotations("周杰伦 / 林俊杰 / 蔡依林")
        assertEquals(4, annotated.size)
        assertNull(annotated[0].duetRole)
        assertEquals("周", annotated[0].speakerLabel)
        assertNull(annotated[1].duetRole)
        assertEquals("林", annotated[1].speakerLabel)
        assertNull(annotated[2].duetRole)
        assertEquals("蔡", annotated[2].speakerLabel)
        assertEquals(LyricDuetRole.CHORUS, annotated[3].duetRole)
        assertEquals("合", annotated[3].speakerLabel)
    }

    @Test
    fun wordTimedKaraokePreservesBodyWordSpansWhenStrippingInlinePrefix() {
        val body1 = LyricWord(1_200L, "你好", 2_000L)
        val body2 = LyricWord(3_200L, "再见", 4_000L)
        val raw = listOf(
            LyricLine(1_000L, "女：你好", words = listOf(LyricWord(1_000L, "女：", 1_200L), body1)),
            LyricLine(3_000L, "男：再见", words = listOf(LyricWord(3_000L, "男：", 3_200L), body2)),
        )

        val annotated = raw.withDuetAnnotations("A / B")
        assertEquals("你好", annotated[0].text)
        assertEquals(listOf(body1), annotated[0].words)
        assertEquals("女", annotated[0].speakerLabel)
        assertEquals(LyricDuetRole.PRIMARY, annotated[0].duetRole)
        assertEquals("再见", annotated[1].text)
        assertEquals(listOf(body2), annotated[1].words)
        assertEquals("男", annotated[1].speakerLabel)
        assertEquals(LyricDuetRole.SECONDARY, annotated[1].duetRole)
    }

    @Test
    fun kuwoWordTimedStandaloneCueLinesFoldIntoDuetSpatialRoles() {
        // Real Kuwo karaoke lyrics for 《谈情说爱》 (叶蒨文&郑秀文): standalone "郑："/"叶："/"合：" carry word spans.
        val raw = listOf(
            LyricLine(16_170L, "郑：", words = listOf(LyricWord(16_170L, "郑：", 16_500L))),
            LyricLine(21_560L, "但愿从没有文字", words = listOf(LyricWord(21_560L, "但愿", 22_500L), LyricWord(22_500L, "从没有文字", 25_000L))),
            LyricLine(29_150L, "叶：", words = listOf(LyricWord(29_150L, "叶：", 29_500L))),
            LyricLine(30_950L, "但愿从没有情", words = listOf(LyricWord(30_950L, "但愿", 32_000L), LyricWord(32_000L, "从没有情", 34_500L))),
            LyricLine(91_200L, "合：", words = listOf(LyricWord(91_200L, "合：", 91_500L))),
            LyricLine(92_630L, "现在也许太在意", words = listOf(LyricWord(92_630L, "现在也许太在意", 95_000L))),
        )

        val annotated = raw.withDuetAnnotations("叶蒨文&郑秀文")
        assertEquals(3, annotated.size)
        assertEquals("但愿从没有文字", annotated[0].text)
        assertEquals(LyricDuetRole.PRIMARY, annotated[0].duetRole)
        assertEquals("郑", annotated[0].speakerLabel)
        assertEquals("但愿从没有情", annotated[1].text)
        assertEquals(LyricDuetRole.SECONDARY, annotated[1].duetRole)
        assertEquals("叶", annotated[1].speakerLabel)
        assertEquals("现在也许太在意", annotated[2].text)
        assertEquals(LyricDuetRole.CHORUS, annotated[2].duetRole)
        assertEquals("合", annotated[2].speakerLabel)
    }

    @Test
    fun overlappingDualSingerDuetLinesStaySimultaneouslyActive() {
        // Classic counter-melody duet 《铁血丹心》: male & female sing different lyrics simultaneously.
        val raw = listOf(
            LyricLine(
                timeMs = 20_000L,
                text = "依稀往梦似曾见",
                endMs = 25_000L,
                voice = "v1",
                words = listOf(LyricWord(20_000L, "依稀往梦似曾见", 25_000L)),
            ),
            LyricLine(
                timeMs = 21_000L,
                text = "逐草四方 沙漠苍茫",
                endMs = 26_000L,
                voice = "v2",
                words = listOf(LyricWord(21_000L, "逐草四方 沙漠苍茫", 26_000L)),
            ),
            LyricLine(
                timeMs = 26_500L,
                text = "哪惧雪霜扑面",
                endMs = 30_000L,
                voice = "v2",
            ),
        ).withDuetAnnotations("罗文 / 甄妮")

        // At 22_000ms stageIndex is 1 (v2), while line 0 (v1, ends 25_000ms) is still actively sung.
        assertEquals(true, isOverlappingDuetLineActive(raw, index = 0, stageIndex = 1, nowMs = 22_000L))
        // Once line 0 finishes at 25_000ms, it is no longer simultaneously active.
        assertEquals(false, isOverlappingDuetLineActive(raw, index = 0, stageIndex = 1, nowMs = 25_200L))
        // Same voice (v2 -> v2) never triggers dual-singer overlap.
        assertEquals(false, isOverlappingDuetLineActive(raw, index = 1, stageIndex = 2, nowMs = 26_500L))
    }

    @Test
    fun compactFallbackSpeakerLabelMarksUnnamedStructuredVoiceSwitches() {
        val raw = listOf(
            LyricLine(1_000L, "Line A1", voice = "v1"),
            LyricLine(4_000L, "Line A2", voice = "v1"),
            LyricLine(8_000L, "Line B1", voice = "v2"),
            LyricLine(12_000L, "Line B2", voice = "v2"),
            LyricLine(16_000L, "Chorus", voice = "all"),
        ).withDuetAnnotations("Artist A / Artist B")

        assertEquals("声部一", compactFallbackSpeakerLabel(raw, 0))
        assertNull(compactFallbackSpeakerLabel(raw, 1))
        assertEquals("声部二", compactFallbackSpeakerLabel(raw, 2))
        assertNull(compactFallbackSpeakerLabel(raw, 3))
        assertEquals("合", compactFallbackSpeakerLabel(raw, 4))
    }

    @Test
    fun inlineSpeakerPrefixStrippedCleanlyEvenOnWordTimedLines() {
        val raw = listOf(
            // Case A: words already omit speaker prefix while text includes it
            LyricLine(
                10_000L,
                "女：依稀往梦似曾见",
                words = listOf(LyricWord(10_000L, "依稀往梦似曾见", 14_000L)),
            ),
            // Case B: words also start with speaker prefix tokens
            LyricLine(
                12_000L,
                "男：逐草四方",
                words = listOf(
                    LyricWord(12_000L, "男：", 12_200L),
                    LyricWord(12_200L, "逐草四方", 16_000L),
                ),
            ),
        ).withDuetAnnotations("罗文&甄妮")

        assertEquals("依稀往梦似曾见", raw[0].text)
        assertEquals("女", raw[0].speakerLabel)
        assertEquals(listOf("依稀往梦似曾见"), raw[0].words?.map { it.text })

        assertEquals("逐草四方", raw[1].text)
        assertEquals("男", raw[1].speakerLabel)
        assertEquals(listOf("逐草四方"), raw[1].words?.map { it.text })
    }

    @Test
    fun uniformSingleStructuredVoiceFallsThroughToInlineSpeakerDetection() {
        val raw = listOf(
            LyricLine(1_000L, "女：海平面远方开始阴霾", voice = "v1"),
            LyricLine(5_000L, "男：悲伤要怎么平静纯白", voice = "v1"),
            LyricLine(9_000L, "合：转身离开 分手说不出来", voice = "v1"),
        )

        val annotated = raw.withDuetAnnotations("周杰伦 / 梁心颐")
        assertEquals(3, annotated.size)
        assertEquals("海平面远方开始阴霾", annotated[0].text)
        assertEquals(LyricDuetRole.PRIMARY, annotated[0].duetRole)
        assertEquals("女", annotated[0].speakerLabel)

        assertEquals("悲伤要怎么平静纯白", annotated[1].text)
        assertEquals(LyricDuetRole.SECONDARY, annotated[1].duetRole)
        assertEquals("男", annotated[1].speakerLabel)

        assertEquals("转身离开 分手说不出来", annotated[2].text)
        assertEquals(LyricDuetRole.CHORUS, annotated[2].duetRole)
        assertEquals("合", annotated[2].speakerLabel)
    }

    @Test
    fun stripLeadingSpeakerWordsAccountsForLeadingWhitespaceInWordSpans() {
        val raw = listOf(
            LyricLine(
                10_000L,
                "  女：依稀往梦似曾见",
                words = listOf(
                    LyricWord(10_000L, "  女：依稀", 11_000L),
                    LyricWord(11_000L, "往梦似曾见", 14_000L),
                ),
            ),
            LyricLine(
                15_000L,
                "  男： 逐草四方",
                words = listOf(
                    LyricWord(15_000L, "  ", 15_100L),
                    LyricWord(15_100L, "男：", 15_300L),
                    LyricWord(15_300L, " 逐草四方", 18_000L),
                ),
            ),
        ).withDuetAnnotations("罗文 / 甄妮")

        assertEquals("依稀往梦似曾见", raw[0].text)
        assertEquals(listOf("依稀", "往梦似曾见"), raw[0].words?.map { it.text })

        assertEquals("逐草四方", raw[1].text)
        assertEquals(listOf("逐草四方"), raw[1].words?.map { it.text })
    }
}
