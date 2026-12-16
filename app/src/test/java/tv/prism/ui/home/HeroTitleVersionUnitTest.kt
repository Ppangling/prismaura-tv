package tv.prism.ui.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HeroTitleVersionUnitTest {
    @Test
    fun matchesAsciiCjkAndSquareBracketsForShortTags() {
        assertEquals(HeroTitleParts("微风细雨", "Live", null), splitHeroTitleVersionTag("微风细雨 (Live)"))
        assertEquals(HeroTitleParts("微风细雨", "Live", null), splitHeroTitleVersionTag("微风细雨 [Live]"))
        assertEquals(HeroTitleParts("微风细雨", "Live", null), splitHeroTitleVersionTag("微风细雨【Live版】"))
        assertEquals(HeroTitleParts("微风细雨", "Live", null), splitHeroTitleVersionTag("微风细雨（Live Ver.）"))
        assertEquals(HeroTitleParts("微风细雨", "Live", null), splitHeroTitleVersionTag("微风细雨 (Live Version)"))
        assertEquals(HeroTitleParts("微风细雨", "现场版", null), splitHeroTitleVersionTag("微风细雨（现场版）"))
        assertEquals(HeroTitleParts("喜欢你", "不插电", null), splitHeroTitleVersionTag("喜欢你 [不插电版]"))
        assertEquals(HeroTitleParts("演员", "Acoustic", null), splitHeroTitleVersionTag("演员 (Acoustic Ver.)"))
        assertEquals(HeroTitleParts("红豆", "Live", null), splitHeroTitleVersionTag("红豆 - Live"))
    }

    @Test
    fun extractsLiveTagAndPreservesConcertNoteInsideBrackets() {
        assertEquals(
            HeroTitleParts("富士山下", "Live", "DUO陈奕迅2010演唱会"),
            splitHeroTitleVersionTag("富士山下 (DUO陈奕迅2010演唱会 Live)"),
        )
        assertEquals(
            HeroTitleParts("晴天", "Live", "台北小巨蛋"),
            splitHeroTitleVersionTag("晴天 (Live at 台北小巨蛋)"),
        )
        assertEquals(
            HeroTitleParts("十年", "Live", "Hong Kong"),
            splitHeroTitleVersionTag("十年 [Live in Hong Kong]"),
        )
        assertEquals(
            HeroTitleParts("海阔天空", "现场", "1991生命接触演唱会"),
            splitHeroTitleVersionTag("海阔天空（1991生命接触演唱会现场）"),
        )
        assertEquals(
            HeroTitleParts("红豆", "Live", null),
            splitHeroTitleVersionTag("红豆 (Live 现场版)"),
        )
    }

    @Test
    fun avoidsFalsePositivesOnRegularParenthesesAndSubstrings() {
        val alive = splitHeroTitleVersionTag("Stay Alive (Original)")
        assertEquals("Stay Alive (Original)", alive.mainTitle)
        assertNull(alive.versionTag)
        assertNull(alive.versionNote)

        val feat = splitHeroTitleVersionTag("说好不哭 (with 五月天阿信)")
        assertEquals("说好不哭 (with 五月天阿信)", feat.mainTitle)
        assertNull(feat.versionTag)

        val bare = splitHeroTitleVersionTag("(Live)")
        assertEquals("(Live)", bare.mainTitle)
        assertNull(bare.versionTag)
    }
}
