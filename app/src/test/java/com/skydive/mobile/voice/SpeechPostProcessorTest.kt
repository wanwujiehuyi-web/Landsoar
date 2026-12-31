package com.skydive.mobile.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SpeechPostProcessorTest {

    @Test
    fun stripsSenseVoiceMetaTagsAndNormalizesSpacing() {
        val raw = "<|zh|><|NEUTRAL|><|Speech|><|withitn|> 打 开 淘 宝 帮 我 选 购 购 购 一 支 红 笔 。"
        val cleaned = SpeechPostProcessor.process(raw)
        assertEquals("打开淘宝帮我选购一支红笔", cleaned)
    }

    @Test
    fun repairsBrandAppAndBrainHomophones() {
        assertEquals("打开淘宝", SpeechPostProcessor.process("打开淘报。"))
        assertEquals("打开微信", SpeechPostProcessor.process("打开微辛！"))
        assertEquals("打开B站搜科技", SpeechPostProcessor.process("打开必站搜科技"))
        assertEquals("打开高德地图", SpeechPostProcessor.process("打开高得地图"))
        assertEquals("打开美团点外卖", SpeechPostProcessor.process("打开每团点外卖"))
        assertEquals("打开小红书", SpeechPostProcessor.process("打开小宏书"))
        assertEquals("打开支付宝", SpeechPostProcessor.process("打开支富宝"))
        assertEquals("Open Wi-Fi settings", SpeechPostProcessor.process("Open wifi settings."))
        assertEquals("切换大脑到DeepSeek", SpeechPostProcessor.process("切换大脑到地普西克"))
        assertEquals("切换大脑到 DeepSeek", SpeechPostProcessor.process("切换大脑到 deep seek"))
        assertEquals("切换大脑到通义千问", SpeechPostProcessor.process("切换大脑到通意千问"))
    }

    @Test
    fun repairsShoppingPenHomophoneWithoutBreakingNotebook() {
        assertEquals(
            "打开淘宝帮我选购一支红笔",
            SpeechPostProcessor.process("<|zh|><|Speech|>打开淘报帮我选购一支红笔记。")
        )
        assertEquals(
            "买红笔",
            SpeechPostProcessor.process("买红笔记")
        )
        // Must NOT corrupt legitimate "笔记本" / "笔记" outside pen context
        assertEquals(
            "买一本笔记本",
            SpeechPostProcessor.process("买一本笔记本")
        )
        assertEquals(
            "打开笔记",
            SpeechPostProcessor.process("打开笔记")
        )
    }

    @Test
    fun normalizesWakeWordVariantsAndChainsCleanlyWithWakeWordMatcher() {
        val cleaned = SpeechPostProcessor.process("<|zh|><|Speech|>你好兰索打开淘报帮我选购一只红笔记。")
        assertEquals("你好 Landsoar 打开淘宝帮我选购一只红笔", cleaned)

        val match = WakeWordMatcher.match(cleaned)
        assertNotNull(match)
        assertEquals("打开淘宝帮我选购一只红笔", match!!.trailingCommand)

        val enCleaned = SpeechPostProcessor.process("<|en|><|Speech|>Hey land sore, open wifi settings.")
        val enMatch = WakeWordMatcher.match(enCleaned)
        assertNotNull(enMatch)
        assertEquals("open Wi-Fi settings", enMatch!!.trailingCommand)
    }

    @Test
    fun pcmPreprocessRemovesDcOffsetAndNormalizesQuietAudioSafely() {
        // Quiet sine-like wave with +0.1 DC bias and 0.1 amplitude
        val raw = FloatArray(1000) { idx ->
            0.10f + if (idx % 2 == 0) 0.08f else -0.08f
        }
        val processed = AudioFocusAecHelper.preprocessPcmForAsr(raw)

        // DC mean should be ~0
        val mean = processed.average().toFloat()
        assertTrue("Expected DC offset removed, got mean=$mean", abs(mean) < 0.005f)

        // Quiet 0.08 peak should be gently boosted (<= 4.5x gain -> ~0.36, never clipping > 0.95)
        val peak = processed.maxOf { abs(it) }
        assertTrue("Expected quiet audio boosted cleanly, peak=$peak", peak in 0.30f..0.75f)
    }
}
