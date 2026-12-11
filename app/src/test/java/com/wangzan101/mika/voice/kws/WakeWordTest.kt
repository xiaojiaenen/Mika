package com.wangzan101.mika.voice.kws

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeWordTest {

    @Test fun defaultWakeWordLineMatchesPinyinTokens() {
        assertEquals("n ǐ h ǎo m ǐ k ǎ @你好米卡", WakeWord.DEFAULT.toKeywordLine())
    }

    @Test fun boostAndThresholdAreAppendedInline() {
        val w = WakeWord("测试", listOf("c", "è", "sh", "ì"), boost = 2.0f, threshold = 0.4f)
        assertEquals("c è sh ì :2.0 #0.4 @测试", w.toKeywordLine())
    }

    @Test fun spacesInLabelBecomeUnderscores() {
        // 关键词表一行的 @显示名不能含空格
        val w = WakeWord("hi mika", listOf("h", "i"))
        assertEquals("h i @hi_mika", w.toKeywordLine())
    }

    @Test fun alternativesAllProduceLines() {
        WakeWord.ALTERNATIVES.forEach { w ->
            assertTrue(w.toKeywordLine().contains("@"))
            assertTrue(w.tokens.isNotEmpty())
        }
    }

    @Test fun readableStripsAnnotation() {
        assertEquals("你好米卡", WakeWord.readable("n ǐ h ǎo m ǐ k ǎ @你好米卡"))
        assertEquals("米卡", WakeWord.readable("米卡"))
    }
}
