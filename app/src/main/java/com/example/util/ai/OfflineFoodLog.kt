package com.example.util.ai

import com.squareup.moshi.Moshi
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Food logging on the phone model (sprint AP-7). Pure Kotlin so it can be tested on a computer.
 *
 * The phone model only has to read the message and write a JSON list; this file then checks every number before anything is shown:
 * known deshi foods are corrected from [REFERENCE] (a small model is bad at calories), nonsense values are clamped, and a
 * missing meal type is taken from the words in the message or the time of day. The user still confirms every item on the
 * same review card the cloud assistant uses.
 */
object OfflineFoodLog {

    data class Item(
        val name: String,
        val calories: Int,
        val carbsG: Float,
        val proteinG: Float,
        val fatG: Float,
        val mealType: String,
        /** True when the numbers come from [REFERENCE] and not from the model's guess. */
        val fromReference: Boolean = false
    )

    const val MAX_ITEMS = 12
    const val MAX_ITEM_CALORIES = 2500
    const val MAX_MESSAGE_LENGTH = 600
    const val NOTE_ESTIMATED = "These numbers are estimates made on this phone. Please check them before saving."

    // ---- 1. Is this message a food log? ----

    private val ENGLISH_LOG = listOf(
        "i ate", "i had ", "i've had", "i have had", "i drank", "just ate", "just had", "for breakfast", "for lunch", "for dinner",
        "for snack", "log my", "log a ", "log an ", "add to my food"
    )
    private val ATE_WORD = Regex("""\bate\b""")
    private val BANGLA_LOG = listOf(
        "খেয়েছি", "খেলাম", "খেয়েছিলাম", "খাইছি", "খাইলাম", "খাইসি", "খাইছিলাম", "খেয়েছিলাম", "পান করেছি", "খাচ্ছি", "খাইতেছি",
        "খেয়ে নিয়েছি", "খেয়ে এসেছি", "খাওয়া হয়েছে"
    )
    /** Bangla written in English letters: "ami 2 ta dim khaisi". */
    private val BANGLISH_LOG = Regex("""\b(?:khaisi|khaichi|khailam|khaiyachi|khaiyechi|khaiyesi|kheyechi|kheyesi|kheyechilam|khelam|khacchi|khaitesi|khaitechi)\b""")

    /** True when the message says the person ate or drank something (English or Bangla), and is not a long essay. */
    fun looksLikeFoodLog(message: String): Boolean {
        val trimmed = message.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_MESSAGE_LENGTH) return false
        val lower = BanglaText.fold(trimmed)
        if (lower.endsWith("?") || lower.startsWith("what ") || lower.startsWith("should ") || lower.startsWith("how ")) return false
        return ENGLISH_LOG.any { lower.contains(it) } || ATE_WORD.containsMatchIn(lower) || BANGLISH_LOG.containsMatchIn(lower) ||
            BanglaText.containsAny(lower, BANGLA_LOG)
    }

    // ---- 2. The instruction for the phone model ----

    val SYSTEM_PROMPT: String = """
You are a food diary reader for a Bangladeshi health app. The user tells you what they ate or drank. Reply with ONLY a JSON array. No words before or after it, no markdown.
Each item has: "name" (the food with its quantity, in English letters, e.g. "2 boiled eggs", "1 cup rice", "3 parata"), "calories" (whole number for exactly that quantity), "carbs", "protein", "fat" (grams, numbers), "mealType" (one of Breakfast, Lunch, Dinner, Snack, or "").
The user may write English, Bangla, or Bangla in English letters. After a Bangla food word its English meaning may be shown in brackets. Always write "name" in English letters.
Rules: one item per food or drink, never skip one; keep the quantity the user said (if none, use 1 normal serving); use typical Bangladeshi portion sizes; set "mealType" only when the user says or clearly shows the meal, otherwise use "".
Example input: I ate 2 eggs and 3 parata for breakfast
Example output: [{"name":"2 boiled eggs","calories":156,"carbs":1,"protein":13,"fat":11,"mealType":"Breakfast"},{"name":"3 parata","calories":780,"carbs":108,"protein":15,"fat":30,"mealType":"Breakfast"}]
Example input: দুপুরে 1 প্লেট ভাত (rice) আর মাছ (fish) খেয়েছি
Example output: [{"name":"1 plate rice","calories":410,"carbs":90,"protein":8,"fat":1,"mealType":"Lunch"},{"name":"1 piece fish curry","calories":150,"carbs":3,"protein":17,"fat":8,"mealType":"Lunch"}]
Example input: ami 2 ta ruti ar 1 cup dal khaisi
Example output: [{"name":"2 roti","calories":200,"carbs":36,"protein":6,"fat":5,"mealType":""},{"name":"1 cup dal","calories":230,"carbs":40,"protein":18,"fat":1,"mealType":""}]
""".trim()

    /** What the phone model gets to read: Bangla digits as 0-9, number words as digits ("দুইটা ডিম" -> "2 ডিম"), English meaning after common Bangla food words. */
    fun prepare(message: String): String =
        BanglaText.addFoodGloss(BanglaText.numberWordsToDigits(BanglaText.fold(message.trim()))).take(MAX_MESSAGE_LENGTH + 120)

    // ---- 3. Read the model's answer ----

    /** Finds the JSON in the model's text (it may add words or a code fence) and returns the checked items; empty when nothing usable. */
    fun parse(modelText: String, userMessage: String, hourOfDay: Int): List<Item> {
        val json = extractJson(modelText) ?: return emptyList()
        val root: Any? = try {
            Moshi.Builder().build().adapter(Any::class.java).fromJson(json)
        } catch (e: Exception) {
            null
        }
        val rows: List<*> = when (root) {
            is List<*> -> root
            is Map<*, *> -> listOf(root)
            else -> return emptyList()
        }
        val fallbackMeal = mealFor(userMessage, hourOfDay)
        return rows.mapNotNull { row ->
            val m = row as? Map<*, *> ?: return@mapNotNull null
            val name = (m["name"] as? String)?.trim().orEmpty().take(80)
            if (name.isBlank()) return@mapNotNull null
            check(
                name = name,
                calories = number(m["calories"]),
                carbs = number(m["carbs"]),
                protein = number(m["protein"]),
                fat = number(m["fat"]),
                mealType = normalizeMeal(m["mealType"] as? String) ?: fallbackMeal
            )
        }.take(MAX_ITEMS)
    }

    private fun number(v: Any?): Double = when (v) {
        is Number -> v.toDouble()
        is String -> BanglaText.fold(v).trim().replace(",", ".").takeWhile { it in '0'..'9' || it == '.' }.toDoubleOrNull() ?: 0.0
        else -> 0.0
    }.let { if (it.isNaN() || it.isInfinite() || it < 0.0) 0.0 else it }

    /** The first JSON array (or single object) in [text], or null. */
    fun extractJson(text: String): String? {
        val clean = text.replace("```json", "").replace("```", "")
        val arrayStart = clean.indexOf('[')
        val arrayEnd = clean.lastIndexOf(']')
        if (arrayStart >= 0 && arrayEnd > arrayStart) return clean.substring(arrayStart, arrayEnd + 1)
        val objStart = clean.indexOf('{')
        val objEnd = clean.lastIndexOf('}')
        if (objStart >= 0 && objEnd > objStart) return clean.substring(objStart, objEnd + 1)
        return null
    }

    // ---- 4. Check every number ----

    /** Clamps nonsense, corrects known foods from [REFERENCE], and fills missing calories from the macros. */
    fun check(name: String, calories: Double, carbs: Double, protein: Double, fat: Double, mealType: String): Item {
        var kcal = calories
        var c = carbs.coerceAtMost(400.0)
        var p = protein.coerceAtMost(200.0)
        var f = fat.coerceAtMost(200.0)
        val ref = lookup(name)
        var fromRef = false
        if (ref != null) {
            val count = quantityOf(name, ref)
            val expected = ref.kcal * count
            val off = kcal <= 0.0 || kcal < expected * 0.6 || kcal > expected * 1.6
            if (off) {
                kcal = expected
                c = ref.carbs * count
                p = ref.protein * count
                f = ref.fat * count
                fromRef = true
            }
        }
        if (kcal <= 0.0 && (c > 0.0 || p > 0.0 || f > 0.0)) kcal = 4 * c + 4 * p + 9 * f
        kcal = kcal.coerceIn(0.0, MAX_ITEM_CALORIES.toDouble())
        return Item(name.trim(), kcal.roundToInt(), c.toFloat(), p.toFloat(), f.toFloat(), mealType, fromRef)
    }

    // ---- 5. Meal type ----

    fun normalizeMeal(raw: String?): String? = when (raw?.trim()?.lowercase(Locale.US)) {
        "breakfast" -> "Breakfast"
        "lunch" -> "Lunch"
        "dinner" -> "Dinner"
        "snack", "snacks" -> "Snack"
        else -> null
    }

    /** The meal named in the message, else a guess from the time of day (the hour is passed in so tests do not depend on the clock). */
    private val BREAKFAST_WORDS = listOf("breakfast", "নাস্তা", "নাশতা", "সকালে", "সকালের", "ব্রেকফাস্ট")
    private val LUNCH_WORDS = listOf("lunch", "দুপুর", "লাঞ্চ")
    private val DINNER_WORDS = listOf("dinner", "রাতে", "রাতের", "ডিনার")
    private val SNACK_WORDS = listOf("snack", "বিকেল", "বিকাল", "স্ন্যাক", "সন্ধ্যায়")

    fun mealFor(message: String, hourOfDay: Int): String {
        val f = BanglaText.fold(message)
        return when {
            BanglaText.containsAny(f, BREAKFAST_WORDS) -> "Breakfast"
            BanglaText.containsAny(f, LUNCH_WORDS) -> "Lunch"
            BanglaText.containsAny(f, DINNER_WORDS) -> "Dinner"
            BanglaText.containsAny(f, SNACK_WORDS) -> "Snack"
            hourOfDay in 5..10 -> "Breakfast"
            hourOfDay in 11..15 -> "Lunch"
            hourOfDay in 19..22 -> "Dinner"
            else -> "Snack"
        }
    }

    // ---- 6. Reference table: common deshi foods, per one unit ----

    /** [excludes]: words that make the name a different food (eggplant is not an egg, milk tea is not a glass of milk). */
    data class Ref(
        val keys: List<String>,
        val kcal: Double,
        val carbs: Double,
        val protein: Double,
        val fat: Double,
        val excludes: List<String> = emptyList()
    )

    /** Typical values for one unit (one egg, one cup of cooked rice, ...). Rough, rounded, for sanity checking only. */
    val REFERENCE: List<Ref> = listOf(
        Ref(listOf("egg", "dim", "ডিম"), 78.0, 0.6, 6.3, 5.3, listOf("eggplant", "egg plant", "roll", "dimsum", "dim sum", "noodle")),
        Ref(listOf("rice", "bhat", "ভাত"), 205.0, 45.0, 4.3, 0.4, listOf("fried", "polao", "pulao", "khichuri", "khichdi", "biryani", "pudding", "payesh", "cake", "flour", "puffed", "muri", "tehari", "kacchi", "ভাজা", "ফ্রাইড", "পোলাও", "খিচুড়ি", "খিচুরি", "বিরিয়ানি", "বিরিয়ানী", "পায়েস", "পুডিং", "মুড়ি", "কাচ্চি", "তেহারি")),
        Ref(listOf("paratha", "parata", "পরোটা", "পরটা"), 260.0, 36.0, 5.0, 10.0, listOf("roll")),
        Ref(listOf("roti", "ruti", "chapati", "রুটি"), 100.0, 18.0, 3.0, 2.5, listOf("roll", "sandwich", "pauruti", "pau ruti", "bread", "পাউরুটি", "পাউ রুটি", "রোল")),
        Ref(listOf("dal", "daal", "lentil", "ডাল"), 230.0, 40.0, 18.0, 1.0, listOf("puri", "vada", "dalia", "dalim", "soup", "ডালপুরি", "ডালিয়া", "ডালিম", "স্যুপ")),
        Ref(listOf("chicken curry", "chicken", "murgi", "মুরগি", "মুরগী"), 190.0, 4.0, 20.0, 10.0, listOf("biryani", "roll", "burger", "sandwich", "soup", "salad", "nugget", "fried", "fry", "kacchi", "tehari", "বিরিয়ানি", "বিরিয়ানী", "বার্গার", "রোল", "ফ্রাই", "ভাজা", "স্যুপ", "নাগেট", "কাচ্চি", "তেহারি", "ফ্রাইড")),
        Ref(listOf("fish", "ilish", "hilsa", "মাছ", "ইলিশ", "রুই"), 150.0, 3.0, 17.0, 8.0, listOf("finger", "burger", "oil", "fry", "fried", "ফ্রাই", "ভাজা", "তেল", "বার্গার")),
        Ref(listOf("banana", "kola", "কলা"), 105.0, 27.0, 1.3, 0.4, listOf("cake", "shake", "juice", "chips", "bread")),
        Ref(listOf("apple", "আপেল"), 95.0, 25.0, 0.5, 0.3, listOf("pie", "juice", "cake", "shake", "pineapple", "জুস", "কেক", "শেক", "আনারস")),
        Ref(listOf("milk", "dudh", "দুধ"), 150.0, 12.0, 8.0, 8.0, listOf("tea", "coffee", "chocolate", "shake", "sweet", "payesh", "rice", "cha", "চা", "কফি", "শেক", "মিষ্টি", "পায়েস", "সেমাই")),
        Ref(listOf("singara", "samosa", "samucha", "সিঙ্গারা", "সমুচা"), 260.0, 24.0, 4.0, 17.0),
        Ref(listOf("biryani", "kacchi", "tehari", "বিরিয়ানি", "বিরিয়ানী", "কাচ্চি", "তেহারি"), 450.0, 55.0, 20.0, 16.0),
        Ref(listOf("khichuri", "khichdi", "খিচুড়ি", "খিচুরি"), 400.0, 60.0, 14.0, 12.0)
    )

    /** [REFERENCE] with the words folded once, so Bangla spellings match however they were typed. */
    private val FOLDED_REFERENCE: List<Triple<Ref, List<String>, List<String>>> =
        REFERENCE.map { Triple(it, it.keys.map { k -> BanglaText.fold(k) }, it.excludes.map { e -> BanglaText.fold(e) }) }

    fun lookup(name: String): Ref? {
        val f = BanglaText.fold(name)
        return FOLDED_REFERENCE.firstOrNull { (_, keys, excludes) -> keys.any { f.contains(it) } && excludes.none { f.contains(it) } }?.first
    }

    /** How many units the name says: "2 boiled eggs" -> 2, "1.5 cup rice" -> 1.5, no number -> 1. A plate of rice counts as 2 cups. */
    fun quantityOf(name: String, ref: Ref): Double {
        val lower = BanglaText.fold(name)
        val n = Regex("""(\d+(?:\.\d+)?)""").find(lower)?.groupValues?.get(1)?.toDoubleOrNull()?.takeIf { it in 0.25..20.0 } ?: 1.0
        val plateOfRice = lower.contains("plate") && ref.keys.contains("rice")
        return if (plateOfRice) n * 2.0 else n
    }

    // ---- 7. Text for the chat ----

    fun summary(items: List<Item>): String {
        val n = items.size
        val head = if (n == 1) "I've prepared 1 food entry for you to review below." else "I've prepared $n food entries for you to review below."
        return "$head\n\n*$NOTE_ESTIMATED*" + AssistantRouter.ON_DEVICE_FOOTER
    }

    const val COULD_NOT_READ =
        "I couldn't read the foods from that message on this phone. Try a shorter message like \"I ate 2 eggs and 1 cup rice for breakfast\", or switch the AI engine to Auto or Cloud in Settings."
}
