package com.example.util.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BanglaTextTest {

    private fun prep(s: String) = BanglaText.numberWordsToDigits(BanglaText.fold(s))

    // ---- fold ----

    @Test
    fun differentWaysToTypeTheSameLetterBecomeEqual() {
        // য় as one character or as য + nukta, ড় likewise
        assertEquals(BanglaText.fold("ছয়"), BanglaText.fold("ছয়"))
        assertEquals(BanglaText.fold("খিচুড়ি"), BanglaText.fold("খিচুড়ি"))
    }

    @Test
    fun hiddenJoinersAreRemovedAndBanglaDigitsBecomeNormalDigits() {
        assertEquals(BanglaText.fold("ঘুম"), BanglaText.fold("ঘু‌ম"))
        assertEquals("2টা ডিম, 10 কাপ, 3.5", BanglaText.fold("২টা ডিম, ১০ কাপ, ৩.৫"))
    }

    @Test
    fun foldLowercasesButNeverTrims() {
        assertEquals(" bp ", BanglaText.fold(" BP "))
    }

    @Test
    fun containsAnyWorksWhateverSpellingEitherSideUses() {
        val text = BanglaText.fold("আমার ছয় টা ডিম")
        assertTrue(BanglaText.containsAny(text, listOf("ছয়")))
        assertFalse(BanglaText.containsAny(text, listOf("সাত")))
        assertTrue(BanglaText.hasBangla("abc ডিম"))
        assertFalse(BanglaText.hasBangla("abc 123"))
    }

    // ---- words ----

    @Test
    fun aBanglaWordWithVowelSignsIsOneWord() {
        assertEquals(listOf("ঘুম", "হার্ট", "রোজা"), BanglaText.WORD.findAll("ঘুম, হার্ট। রোজা").map { it.value }.toList())
    }

    // ---- number words ----

    @Test
    fun countedNumberWordsBecomeDigits() {
        assertEquals("2 ডিম", prep("দুইটা ডিম"))
        assertEquals("3 পরোটা", prep("তিনটা পরোটা"))
        assertEquals("1 আপেল", prep("একটি আপেল"))
        assertEquals("2 রুটি", prep("দুটো রুটি"))
        assertEquals("4 কলা", prep("চারটা কলা"))
        assertEquals("8 সিঙ্গারা", prep("আটটা সিঙ্গারা"))
    }

    @Test
    fun aBareNumberWordNeedsAServingWordAfterIt() {
        assertEquals("1 কাপ চা", prep("এক কাপ চা"))
        assertEquals("1 প্লেট ভাত", prep("এক প্লেট ভাত"))
        assertEquals("0.5 কাপ দুধ", prep("আধা কাপ দুধ"))
        assertEquals("1.5 প্লেট ভাত", prep("দেড় প্লেট ভাত"))
        assertEquals("এক সময় ডিম", prep("এক সময় ডিম"))
        assertEquals("আমি এক বন্ধুর সাথে", prep("আমি এক বন্ধুর সাথে"))
    }

    @Test
    fun digitsWithACountingEndingLoseTheEndingButTakaStaysTaka() {
        assertEquals("2 ডিম", prep("২টা ডিম"))
        assertEquals("3 রুটি", prep("৩টি রুটি"))
        assertEquals("2টাকা", prep("২টাকা"))
    }

    // ---- food words ----

    @Test
    fun commonFoodWordsGetTheirEnglishMeaning() {
        assertEquals("ডিম (egg)", BanglaText.addFoodGloss("ডিম"))
        assertEquals("ডিমের (egg)", BanglaText.addFoodGloss("ডিমের"))
        assertEquals("2 ডিম (egg) আর ভাত (rice)", BanglaText.addFoodGloss("2 ডিম আর ভাত"))
        assertEquals("চা (tea)", BanglaText.addFoodGloss("চা"))
        assertEquals("আমটা (mango)", BanglaText.addFoodGloss("আমটা"))
    }

    @Test
    fun otherWordsAreNeverMistakenForFood() {
        assertEquals("চাল", BanglaText.addFoodGloss("চাল"))
        assertEquals("চার", BanglaText.addFoodGloss("চার"))
        assertEquals("আমার", BanglaText.addFoodGloss("আমার"))
        assertEquals("hello world", BanglaText.addFoodGloss("hello world"))
    }
}
