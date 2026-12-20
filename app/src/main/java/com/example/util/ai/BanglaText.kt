package com.example.util.ai

import java.text.Normalizer
import java.util.Locale

/**
 * Small, pure helpers so Bangla messages are matched and read as reliably as English ones (sprint AP-8).
 *
 * Why this exists: the same Bangla word can be typed with different Unicode (the letter য় can be one character or two,
 * a hidden joiner can sit inside a word), people write digits as ২ or 2, and a small phone model reads "দুইটা ডিম" far
 * less reliably than "2 eggs". Everything here is plain Kotlin so it can be unit tested on a computer.
 */
object BanglaText {

    /** Letters, vowel signs (they are "marks" in Unicode, not letters) and digits make one word. */
    val WORD: Regex = Regex("""[\p{L}\p{M}\p{N}]+""")

    /**
     * One canonical form for matching: standard Unicode composition, no zero-width characters,
     * Bangla digits turned into 0-9, lower case. It never trims or reorders, so keywords such as " bp" keep working.
     */
    fun fold(text: String): String {
        val composed = Normalizer.normalize(text, Normalizer.Form.NFC)
        val sb = StringBuilder(composed.length)
        for (ch in composed) {
            when {
                ch in '০'..'৯' -> sb.append('0' + (ch - '০'))
                ch == '​' || ch == '‌' || ch == '‍' || ch == '﻿' -> Unit
                else -> sb.append(ch)
            }
        }
        return sb.toString().lowercase(Locale.US)
    }

    /** True when the folded [text] contains any of the [keywords] (the keywords are folded too, so either spelling works). */
    fun containsAny(foldedText: String, keywords: Collection<String>): Boolean =
        keywords.any { foldedText.contains(fold(it)) }

    fun hasBangla(text: String): Boolean = text.any { it in 'ঀ'..'৿' }

    // ---- number words: "দুইটা ডিম" -> "2 ডিম" ----

    private val NUMBER_WORDS: Map<String, String> = mapOf(
        "এক" to "1", "দুই" to "2", "দুটো" to "2", "দুটি" to "2", "দুটা" to "2", "তিন" to "3", "চার" to "4",
        "পাঁচ" to "5", "পাচ" to "5", "ছয়" to "6", "সাত" to "7", "আট" to "8", "নয়" to "9", "দশ" to "10",
        "আধা" to "0.5", "আধ" to "0.5", "অর্ধেক" to "0.5", "দেড়" to "1.5", "আড়াই" to "2.5"
    ).mapKeys { fold(it.key) }

    /** Endings that count things: "তিনটা" = three (of them). */
    private val COUNT_SUFFIXES: List<String> = listOf("টা", "টি", "টো", "খানা", "খানি").map { fold(it) }

    /** A bare number word ("এক", "আধা") is a quantity only when a serving word follows ("এক প্লেট ভাত"). */
    private val SERVING_WORDS: Set<String> = listOf(
        "কাপ", "প্লেট", "বাটি", "গ্লাস", "পিস", "চামচ", "টুকরা", "টুকরো", "মুঠো", "বোল", "মগ", "ফালি", "লিটার", "কেজি"
    ).map { fold(it) }.toSet()

    /** These already mean "two of them" without an ending. */
    private val ALWAYS_COUNT: Set<String> = listOf("দুটো", "দুটি", "দুটা").map { fold(it) }.toSet()

    /** "2টা" -> "2", but not "2টাকা" (2 taka): the ending only counts when no letter follows it. */
    private val DIGIT_COUNT: Regex = Regex("""(\d+(?:\.\d+)?)(?:${COUNT_SUFFIXES.joinToString("|")})(?![\p{L}\p{M}])""")

    /** Replaces Bangla number words that mean a quantity with digits. Expects folded text. */
    fun numberWordsToDigits(foldedText: String): String {
        val text = DIGIT_COUNT.replace(foldedText) { it.groupValues[1] }
        return WORD.replace(text) { m ->
            val word = m.value
            val suffix = COUNT_SUFFIXES.firstOrNull { word.length > it.length && word.endsWith(it) && NUMBER_WORDS.containsKey(word.removeSuffix(it)) }
            when {
                word in ALWAYS_COUNT -> NUMBER_WORDS.getValue(word)
                suffix != null -> NUMBER_WORDS.getValue(word.removeSuffix(suffix))
                NUMBER_WORDS.containsKey(word) && isFollowedByServing(text, m.range.last + 1) -> NUMBER_WORDS.getValue(word)
                else -> word
            }
        }
    }

    private fun isFollowedByServing(text: String, from: Int): Boolean {
        val next = WORD.find(text, from)?.value ?: return false
        return next in SERVING_WORDS
    }

    // ---- food words: give the phone model the English word next to the Bangla one ----

    private val FOOD_GLOSS: Map<String, String> = mapOf(
        "ডিম" to "egg", "ভাত" to "rice", "রুটি" to "roti", "পরোটা" to "paratha", "পরটা" to "paratha", "ডাল" to "dal lentils",
        "মুরগি" to "chicken", "মুরগী" to "chicken", "মাছ" to "fish", "ইলিশ" to "hilsa fish", "রুই" to "rui fish",
        "মাংস" to "meat", "দুধ" to "milk", "চা" to "tea",
        "কলা" to "banana", "আপেল" to "apple", "আম" to "mango", "পেঁপে" to "papaya", "সিঙ্গারা" to "singara samosa",
        "সমুচা" to "samosa", "বিরিয়ানি" to "biryani", "বিরিয়ানী" to "biryani", "খিচুড়ি" to "khichuri", "খিচুরি" to "khichuri",
        "আলু" to "potato", "সবজি" to "vegetables", "ভর্তা" to "bhorta mash", "দই" to "yogurt", "মুড়ি" to "puffed rice",
        "চিড়া" to "flattened rice", "লুচি" to "luchi", "পায়েস" to "payesh rice pudding", "হালিম" to "haleem",
        "কাচ্চি" to "kacchi biryani", "ফুচকা" to "fuchka", "চটপটি" to "chotpoti", "নুডলস" to "noodles",
        "বার্গার" to "burger", "পিৎজা" to "pizza", "মিষ্টি" to "sweets", "ফল" to "fruit", "ডাব" to "coconut water"
    ).mapKeys { fold(it.key) }

    private val FOOD_SUFFIXES: List<String> = listOf("গুলো", "গুলা", "টা", "টি", "ের", "ও").map { fold(it) }

    /** "ডিম" -> "ডিম (egg)". Only whole words (with a common ending such as টা or ের) are matched, so "চাল" is never read as "চা". */
    fun addFoodGloss(foldedText: String): String =
        WORD.replace(foldedText) { m ->
            val word = m.value
            val english = FOOD_GLOSS[word]
                ?: FOOD_SUFFIXES.firstNotNullOfOrNull { s -> if (word.endsWith(s) && word.length > s.length) FOOD_GLOSS[word.removeSuffix(s)] else null }
            if (english != null) "$word ($english)" else word
        }
}
