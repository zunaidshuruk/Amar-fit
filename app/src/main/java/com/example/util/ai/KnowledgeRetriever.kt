package com.example.util.ai

import com.example.data.local.CoachTopic

data class KnowledgeHit(val topic: CoachTopic, val score: Int)

object KnowledgeRetriever {
    const val DOCTOR_LINE = MedicalNotes.DOCTOR_LINE

    private val STOP_WORDS = setOf(
        "the", "a", "an", "to", "for", "of", "and", "or", "is", "are",
        "what", "should", "i", "my", "me", "do", "does", "how", "can",
        "in", "on", "with", "better", "best", "good",
        "আমি", "আমার", "কি", "কী", "কেন", "কিভাবে", "কীভাবে", "করব", "করবো", "করি", "করা", "হবে", "আছে", "এর", "ও", "আর",
        "এবং", "জন্য", "থেকে", "না", "এটা", "ভালো"
    ).map { BanglaText.fold(it) }.toSet()

    private val SYNONYM_GROUPS = mapOf(
        "sleep" to setOf("sleep", "slept", "insomnia", "sleepless", "bedtime", "night", "nap", "melatonin", "magnesium", "relax", "rest", "ঘুম", "অনিদ্রা"),
        "drink" to setOf("drink", "tea", "tonic", "juice", "latte", "shot", "elixir", "coffee", "milk", "water", "shake", "smoothie", "পানীয়", "চা", "শরবত", "জুস"),
        "sugar" to setOf("sugar", "glucose", "insulin", "diabetes", "diabetic", "carb", "carbs", "postprandial", "spike", "চিনি", "সুগার", "ডায়াবেটিস", "শর্করা", "গ্লুকোজ"),
        "weight" to setOf("weight", "fat", "visceral", "belly", "obesity", "lose", "slim", "ওজন", "মোটা", "মেদ", "ভুঁড়ি"),
        "heart" to setOf("heart", "artery", "arterial", "cardio", "cardiovascular", "cholesterol", "pressure", "bp", "হার্ট", "কোলেস্টেরল", "রক্তচাপ", "প্রেসার"),
        "gut" to setOf("gut", "digestion", "bloating", "constipation", "fiber", "fibre", "leaky", "হজম", "গ্যাস", "কোষ্ঠকাঠিন্য", "পেট"),
        "fasting" to setOf("fast", "fasting", "intermittent", "omad", "autophagy", "রোজা", "উপবাস", "সিয়াম"),
        "energy" to setOf("energy", "tired", "fatigue", "alert", "alertness", "caffeine", "coffee", "ক্লান্ত", "ক্লান্তি", "দুর্বল", "শক্তি"),
        "stress" to setOf("stress", "anxiety", "anxious", "vagus", "breathing", "calm", "স্ট্রেস", "দুশ্চিন্তা", "টেনশন", "মানসিক"),
        "exercise" to setOf("exercise", "workout", "hiit", "walk", "walking", "yoga", "sprint", "zone", "ব্যায়াম", "হাঁটা", "যোগব্যায়াম"),
        "hormone" to setOf("hormone", "hormonal", "testosterone", "sexual", "হরমোন")
    ).mapValues { (_, words) -> words.map { BanglaText.fold(it) }.toSet() }

    fun search(query: String, topics: List<CoachTopic>, max: Int = 4): List<KnowledgeHit> {
        val lowerQuery = BanglaText.fold(query)
        val words = BanglaText.WORD.findAll(lowerQuery).map { it.value }.filter { it !in STOP_WORDS }.toList()
        if (words.isEmpty()) return emptyList()

        val wordGroupMap = mutableMapOf<String, Set<String>>()
        for (w in words) {
            var group = setOf(w)
            for ((_, synonyms) in SYNONYM_GROUPS) {
                if (synonyms.any { it == w || (it.length >= 3 && BanglaText.hasBangla(it) && w.startsWith(it)) }) {
                    group = group + synonyms
                }
            }
            wordGroupMap[w] = group
        }

        val hits = mutableListOf<KnowledgeHit>()

        for (topic in topics) {
            val condLower = BanglaText.fold(topic.condition)
            val habitLower = BanglaText.fold(topic.habit)
            val benLower = BanglaText.fold(topic.benefits)

            var totalScore = 0

            for ((queryWord, group) in wordGroupMap) {
                var wordScore = 0

                val condHit = group.any { g -> isWordOrPrefixMatch(g, condLower) }
                if (condHit) {
                    wordScore += 3
                    if (isWordOrPrefixMatch(queryWord, condLower)) {
                        wordScore += 3
                    }
                }

                val habitHit = group.any { g -> isWordOrPrefixMatch(g, habitLower) }
                if (habitHit) {
                    wordScore += 2
                    if (isWordOrPrefixMatch(queryWord, habitLower)) {
                        wordScore += 2
                    }
                }

                val benHit = group.any { g -> isWordOrPrefixMatch(g, benLower) }
                if (benHit) {
                    wordScore += 1
                    if (isWordOrPrefixMatch(queryWord, benLower)) {
                        wordScore += 1
                    }
                }

                totalScore += wordScore
            }

            if (totalScore >= 2) {
                hits.add(KnowledgeHit(topic, totalScore))
            }
        }

        return hits.sortedByDescending { it.score }.take(max)
    }

    private fun isWordOrPrefixMatch(term: String, text: String): Boolean {
        if (term.isBlank() || text.isBlank()) return false
        val textWords = BanglaText.WORD.findAll(text).map { it.value }
        return textWords.any { textWord -> textWord == term || textWord.startsWith(term) }
    }

    fun formatBlock(hits: List<KnowledgeHit>): String {
        if (hits.isEmpty()) return ""
        val sb = StringBuilder()
        sb.append("KARDIQ PROTOCOL (entries from the app's lifestyle protocol; answer from these, name the entry you use, and do not invent recipes, ingredients or amounts):\n")
        hits.forEachIndexed { index, hit ->
            val num = index + 1
            val cond = hit.topic.condition
            val habitTrimmed = hit.topic.habit.take(400)
            val benTrimmed = hit.topic.benefits.take(220)
            sb.append("$num. [$cond] $habitTrimmed - $benTrimmed\n")
        }
        return sb.toString().trimEnd()
    }

    fun protocolNames(hits: List<KnowledgeHit>): List<String> {
        return hits.map { hit ->
            val habit = hit.topic.habit
            val idxColon = habit.indexOf(':')
            val idxParen = habit.indexOf('(')
            val cutIdx = listOf(idxColon, idxParen).filter { it >= 0 }.minOrNull() ?: habit.length
            habit.substring(0, cutIdx).trim().take(40)
        }
    }

    fun needsDoctorNote(hits: List<KnowledgeHit>, message: String): Boolean {
        val texts = mutableListOf<String?>()
        texts.add(message)
        for (hit in hits) {
            texts.add(hit.topic.condition)
            texts.add(hit.topic.habit)
        }
        return MedicalNotes.needsDoctorNote(*texts.toTypedArray())
    }
}
