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
    fun wordTimedKaraokePreservesWordSpansWhenInlinePrefixPresent() {
        val words1 = listOf(LyricWord(1_000L, "女：", 1_200L), LyricWord(1_200L, "你好", 2_000L))
        val words2 = listOf(LyricWord(3_000L, "男：", 3_200L), LyricWord(3_200L, "再见", 4_000L))
        val raw = listOf(
            LyricLine(1_000L, "女：你好", words = words1),
            LyricLine(3_000L, "男：再见", words = words2),
        )

        val annotated = raw.withDuetAnnotations("A / B")
        assertEquals("女：你好", annotated[0].text)
        assertEquals(words1, annotated[0].words)
        assertEquals(LyricDuetRole.PRIMARY, annotated[0].duetRole)
        assertEquals(LyricDuetRole.SECONDARY, annotated[1].duetRole)
    }
}
