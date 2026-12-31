package com.skydive.mobile.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class WakeWordMatcherTest {

    @Test
    fun matchesExactChineseAndEnglishWakePhrases() {
        val zh = WakeWordMatcher.match("你好 Landsoar")
        assertNotNull(zh)
        assertEquals("", zh!!.trailingCommand)

        val zhNoSpace = WakeWordMatcher.match("你好Landsoar")
        assertNotNull(zhNoSpace)
        assertEquals("", zhNoSpace!!.trailingCommand)

        val hey = WakeWordMatcher.match("Hey Landsoar")
        assertNotNull(hey)
        assertEquals("", hey!!.trailingCommand)

        val hi = WakeWordMatcher.match("Hi Landsoar")
        assertNotNull(hi)
        assertEquals("", hi!!.trailingCommand)

        val hello = WakeWordMatcher.match("Hello Landsoar")
        assertNotNull(hello)
        assertEquals("", hello!!.trailingCommand)

        val ok = WakeWordMatcher.match("OK Landsoar")
        assertNotNull(ok)
        assertEquals("", ok!!.trailingCommand)
    }

    @Test
    fun matchesSherpaZipformerPhoneticVariants() {
        val variants = listOf(
            "你好 land soar",
            "你好 LAND SORE",
            "你好 land saw",
            "你好 land sort",
            "你好 lansoar",
            "你好 lanso",
            "你好 lancer",
            "你好 lance",
            "你好 landsor",
            "你好兰索",
            "你好蓝索",
            "你好兰搜",
            "你好蓝搜",
            "你好兰瑟",
            "你好蓝瑟",
            "你好兰斯",
            "你好蓝斯",
            "你好朗索",
            "你好兰德索",
            "你好拉索",
            "你好来索",
            "你好兰森",
            "hey land sore",
            "hello land soer",
            "你好 landsoer"
        )
        for (phrase in variants) {
            val res = WakeWordMatcher.match(phrase)
            assertNotNull("Expected wake match for '$phrase'", res)
            assertEquals("Expected empty trailing for '$phrase'", "", res!!.trailingCommand)
        }
    }

    @Test
    fun extractsOneShotTrailingCommandsCleanly() {
        val m1 = WakeWordMatcher.match("你好 landsoar 打开淘宝帮我选支红笔")
        assertNotNull(m1)
        assertEquals("打开淘宝帮我选支红笔", m1!!.trailingCommand)

        val m2 = WakeWordMatcher.match("你好兰索，打开设置")
        assertNotNull(m2)
        assertEquals("打开设置", m2!!.trailingCommand)

        val m3 = WakeWordMatcher.match("Hey Landsoar, Open Wi-Fi settings")
        assertNotNull(m3)
        assertEquals("Open Wi-Fi settings", m3!!.trailingCommand)

        val m4 = WakeWordMatcher.match("你好 land soar 往下滑")
        assertNotNull(m4)
        assertEquals("往下滑", m4!!.trailingCommand)

        val m5 = WakeWordMatcher.match("你好兰德索打开B站搜科技")
        assertNotNull(m5)
        assertEquals("打开B站搜科技", m5!!.trailingCommand)
    }

    @Test
    fun rejectsNonWakeDailySpeechAndBareGreetings() {
        val negatives = listOf(
            "",
            "你好",
            "您好",
            "你好吗",
            "你好漂亮",
            "你好请问一下",
            "你好世界",
            "hello world",
            "hi there",
            "hey google",
            "ok google",
            "hey siri",
            "hello london",
            "hi laptop",
            "打开微信",
            "打开淘宝帮我选购一支红笔",
            "返回",
            "往下滑",
            "今天天气真不错"
        )
        for (phrase in negatives) {
            val res = WakeWordMatcher.match(phrase)
            assertNull("Must NOT trigger wake word for '$phrase'", res)
        }
    }
}
