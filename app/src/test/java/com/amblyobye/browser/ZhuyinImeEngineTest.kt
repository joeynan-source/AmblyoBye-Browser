package com.amblyobye.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZhuyinImeEngineTest {

    private fun sampleEngine(): ZhuyinImeEngine {
        val dict = mapOf(
            "ㄅㄚ" to "八巴芭",
            "ㄅㄚˊ" to "拔跋",
            "ㄉㄜ˙" to "的",
            "ㄏㄠˇ" to "好",
            "ㄋㄧˇ" to "你妳",
            "ㄊㄨˊ" to "\uD840\uDC00圖" // includes non-BMP CJK Extension B surrogate pair
        )
        val assoc = mapOf(
            "你好" to (1..20).map { "雙字詞$it" },
            "好" to listOf("單字詞1", "單字詞2")
        )
        return ZhuyinImeEngine(dict, assoc)
    }

    @Test
    fun firstToneSpaceAndAutoCommit_workByDaqianRules() {
        val ime = sampleEngine()
        ime.inputZhuyinChar('ㄅ')
        ime.inputZhuyinChar('ㄚ')
        assertTrue(ime.isComposing())

        // First space locks 1st tone
        val lock = ime.inputSpace()
        assertEquals("", lock.committedText)
        assertEquals(listOf("八", "巴", "芭"), ime.getCandidates())

        // Starting next syllable auto-commits top candidate ("八")
        val next = ime.inputZhuyinChar('ㄏ')
        assertEquals("八", next.committedText)
        assertEquals("ㄏ", ime.getComposingBase())
    }

    @Test
    fun prefixNeutralTone_composesDeCorrectly() {
        val ime = sampleEngine()
        ime.inputZhuyinChar('˙')
        ime.inputZhuyinChar('ㄉ')
        ime.inputZhuyinChar('ㄜ')
        assertEquals(listOf("的"), ime.getCandidates())
        assertEquals("的", ime.flushTopCandidate())
        assertFalse(ime.isComposing())
    }

    @Test
    fun backspace_unwindsSlotsThenDelegatesToCaller() {
        val ime = sampleEngine()
        ime.inputZhuyinChar('ㄅ')
        ime.inputZhuyinChar('ㄚ')
        ime.inputZhuyinChar('ˊ')

        assertTrue(ime.inputBackspace().handledByIme) // removes ˊ
        assertEquals("ㄅㄚ", ime.getComposingDisplay())
        assertTrue(ime.inputBackspace().handledByIme) // removes ㄚ
        assertEquals("ㄅ", ime.getComposingDisplay())
        assertTrue(ime.inputBackspace().handledByIme) // removes ㄅ
        assertFalse(ime.isComposing())
        assertFalse(ime.inputBackspace().handledByIme) // idle -> caller deletes char
    }

    @Test
    fun associativeCandidates_respect16ItemCap() {
        val ime = sampleEngine()
        ime.syncContextFromText("你好")
        val cands = ime.getCandidates()
        assertEquals(16, cands.size)
        assertEquals("雙字詞1", cands.first())
    }

    @Test
    fun candidates_preserveNonBmpSurrogatePairs() {
        val ime = sampleEngine()
        ime.inputZhuyinChar('ㄊ')
        ime.inputZhuyinChar('ㄨ')
        ime.inputZhuyinChar('ˊ')
        val cands = ime.getCandidates()
        assertEquals(2, cands.size)
        assertEquals("\uD840\uDC00", cands[0])
        assertEquals("圖", cands[1])
    }
}
