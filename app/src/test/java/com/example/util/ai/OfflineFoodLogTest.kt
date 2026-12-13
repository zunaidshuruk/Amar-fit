package com.example.util.ai

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineFoodLogTest {

    private val modelAnswer = """[{"name":"2 boiled eggs","calories":156,"carbs":1,"protein":13,"fat":11,"mealType":"Breakfast"},""" +
        """{"name":"3 parata","calories":780,"carbs":108,"protein":15,"fat":30,"mealType":"Breakfast"}]"""

    // ---- is it a food message? ----

    @Test
    fun foodMessagesAreRecognisedInEnglishAndBangla() {
        assertTrue(OfflineFoodLog.looksLikeFoodLog("I ate 2 eggs and 3 parata for breakfast"))
        assertTrue(OfflineFoodLog.looksLikeFoodLog("i had rice and dal"))
        assertTrue(OfflineFoodLog.looksLikeFoodLog("For lunch: 1 cup rice, fish curry"))
        assertTrue(OfflineFoodLog.looksLikeFoodLog("Just ate a banana"))
        assertTrue(OfflineFoodLog.looksLikeFoodLog("আজ দুপুরে ভাত আর মাছ খেয়েছি"))
        assertTrue(OfflineFoodLog.looksLikeFoodLog("log my dinner: biryani"))
    }

    @Test
    fun questionsAndOtherMessagesAreNotFoodLogs() {
        assertFalse(OfflineFoodLog.looksLikeFoodLog("What should I eat for dinner?"))
        assertFalse(OfflineFoodLog.looksLikeFoodLog("I'm late for work, any tips to sleep earlier"))
        assertFalse(OfflineFoodLog.looksLikeFoodLog("How is my sleep this week"))
        assertFalse(OfflineFoodLog.looksLikeFoodLog("   "))
        assertFalse(OfflineFoodLog.looksLikeFoodLog("I ate " + "rice ".repeat(200)))
    }

    // ---- reading the model's answer ----

    @Test
    fun aCleanJsonListBecomesItems() {
        val items = OfflineFoodLog.parse(modelAnswer, "I ate 2 eggs and 3 parata for breakfast", 8)
        assertEquals(2, items.size)
        assertEquals("2 boiled eggs", items[0].name)
        assertEquals(156, items[0].calories)
        assertEquals("Breakfast", items[0].mealType)
        assertEquals(780, items[1].calories)
    }

    @Test
    fun wordsAndCodeFencesAroundTheJsonAreIgnored() {
        val text = "Sure! Here you go:\n```json\n$modelAnswer\n```\nHope that helps."
        assertEquals(2, OfflineFoodLog.parse(text, "x", 8).size)
    }

    @Test
    fun aSingleObjectIsAcceptedToo() {
        val items = OfflineFoodLog.parse("""{"name":"1 banana","calories":105,"carbs":27,"protein":1,"fat":0,"mealType":"Snack"}""", "x", 16)
        assertEquals(1, items.size)
        assertEquals("1 banana", items[0].name)
    }

    @Test
    fun garbageGivesNoItemsAndNeverCrashes() {
        assertTrue(OfflineFoodLog.parse("I cannot do that", "x", 8).isEmpty())
        assertTrue(OfflineFoodLog.parse("[{broken json", "x", 8).isEmpty())
        assertTrue(OfflineFoodLog.parse("[]", "x", 8).isEmpty())
        assertTrue(OfflineFoodLog.parse("""[{"calories":100}]""", "x", 8).isEmpty())
        assertTrue(OfflineFoodLog.parse("""["rice", 5, null]""", "x", 8).isEmpty())
    }

    @Test
    fun numbersWrittenAsTextAreReadAndNegativeOnesBecomeZero() {
        val items = OfflineFoodLog.parse("""[{"name":"1 mango","calories":"150 kcal","carbs":"36,5","protein":-2,"fat":null,"mealType":"Snack"}]""", "x", 12)
        assertEquals(150, items[0].calories)
        assertEquals(36.5f, items[0].carbsG, 0.01f)
        assertEquals(0f, items[0].proteinG, 0.01f)
    }

    @Test
    fun atMostTwelveItemsAreKept() {
        val many = (1..30).joinToString(",", "[", "]") { """{"name":"item $it","calories":50,"mealType":"Snack"}""" }
        assertEquals(OfflineFoodLog.MAX_ITEMS, OfflineFoodLog.parse(many, "x", 12).size)
    }

    // ---- checking the numbers ----

    @Test
    fun aKnownFoodWithAWrongGuessIsCorrectedFromTheReferenceTable() {
        val eggs = OfflineFoodLog.check("2 boiled eggs", 900.0, 0.0, 0.0, 0.0, "Breakfast")
        assertEquals(156, eggs.calories)
        assertTrue(eggs.fromReference)
        val rice = OfflineFoodLog.check("1 cup rice", 410.0, 90.0, 8.0, 1.0, "Lunch")
        assertEquals(205, rice.calories)
        val missing = OfflineFoodLog.check("3 parata", 0.0, 0.0, 0.0, 0.0, "Breakfast")
        assertEquals(780, missing.calories)
    }

    @Test
    fun aReasonableGuessForAKnownFoodIsKept() {
        val plate = OfflineFoodLog.check("1 plate rice", 410.0, 90.0, 8.0, 1.0, "Lunch")
        assertEquals(410, plate.calories)
        assertFalse(plate.fromReference)
        val egg = OfflineFoodLog.check("1 egg", 90.0, 1.0, 6.0, 7.0, "Breakfast")
        assertEquals(90, egg.calories)
    }

    @Test
    fun differentFoodsWithASimilarWordAreNotForcedToTheTableValue() {
        assertNull(OfflineFoodLog.lookup("1 cup eggplant curry"))
        assertNull(OfflineFoodLog.lookup("1 cup milk tea"))
        assertNull(OfflineFoodLog.lookup("1 plate fried rice"))
        assertNull(OfflineFoodLog.lookup("khichuri"))
        assertEquals("egg", OfflineFoodLog.lookup("2 boiled eggs")!!.keys.first())
        assertEquals(listOf("biryani", "বিরিয়ানি"), OfflineFoodLog.lookup("1 plate chicken biryani")!!.keys)
    }

    @Test
    fun unknownFoodsKeepTheModelsNumbersButAreClamped() {
        val unknown = OfflineFoodLog.check("1 bowl shemai", 320.0, 55.0, 6.0, 9.0, "Dinner")
        assertEquals(320, unknown.calories)
        assertEquals(2500, OfflineFoodLog.check("whole feast", 99999.0, 0.0, 0.0, 0.0, "Dinner").calories)
        assertEquals(0, OfflineFoodLog.check("water", -5.0, 0.0, 0.0, 0.0, "Snack").calories)
    }

    @Test
    fun missingCaloriesAreWorkedOutFromTheMacros() {
        val item = OfflineFoodLog.check("1 bowl shemai", 0.0, 50.0, 5.0, 10.0, "Dinner")
        assertEquals(4 * 50 + 4 * 5 + 9 * 10, item.calories)
    }

    @Test
    fun quantityIsReadFromTheName() {
        val egg = OfflineFoodLog.lookup("egg")!!
        val rice = OfflineFoodLog.lookup("rice")!!
        assertEquals(2.0, OfflineFoodLog.quantityOf("2 boiled eggs", egg), 0.001)
        assertEquals(1.0, OfflineFoodLog.quantityOf("an egg", egg), 0.001)
        assertEquals(1.5, OfflineFoodLog.quantityOf("1.5 cup rice", rice), 0.001)
        assertEquals(2.0, OfflineFoodLog.quantityOf("1 plate rice", rice), 0.001)
        assertEquals(1.0, OfflineFoodLog.quantityOf("500 eggs", egg), 0.001)
    }

    // ---- meal type ----

    @Test
    fun theMealComesFromTheWordsThenFromTheClock() {
        assertEquals("Breakfast", OfflineFoodLog.mealFor("I ate eggs for breakfast", 20))
        assertEquals("Lunch", OfflineFoodLog.mealFor("দুপুরে ভাত খেয়েছি", 8))
        assertEquals("Dinner", OfflineFoodLog.mealFor("রাতে রুটি খেয়েছি", 8))
        assertEquals("Breakfast", OfflineFoodLog.mealFor("i ate a banana", 8))
        assertEquals("Lunch", OfflineFoodLog.mealFor("i ate a banana", 13))
        assertEquals("Dinner", OfflineFoodLog.mealFor("i ate a banana", 20))
        assertEquals("Snack", OfflineFoodLog.mealFor("i ate a banana", 17))
        assertEquals("Snack", OfflineFoodLog.mealFor("i ate a banana", 2))
    }

    @Test
    fun aMissingOrOddMealTypeFromTheModelFallsBackToTheMessage() {
        val items = OfflineFoodLog.parse("""[{"name":"1 apple","calories":95,"mealType":"brunch"},{"name":"1 banana","calories":105}]""", "I ate fruit for lunch", 8)
        assertEquals(listOf("Lunch", "Lunch"), items.map { it.mealType })
    }

    // ---- text and prompt ----

    @Test
    fun theChatTextTellsThePersonTheNumbersAreEstimates() {
        val items = OfflineFoodLog.parse(modelAnswer, "x", 8)
        val text = OfflineFoodLog.summary(items)
        assertTrue(text.contains("2 food entries"))
        assertTrue(text.contains("estimates made on this phone"))
        assertTrue(text.endsWith(AssistantRouter.ON_DEVICE_FOOTER))
        assertTrue(OfflineFoodLog.summary(items.take(1)).contains("1 food entry"))
    }

    @Test
    fun thePromptAsksForJsonOnlyAndTheValuesTheCheckerReads() {
        val p = OfflineFoodLog.SYSTEM_PROMPT
        assertTrue(p.contains("ONLY a JSON array"))
        for (field in listOf("name", "calories", "carbs", "protein", "fat", "mealType")) assertTrue(field, p.contains("\"$field\""))
        assertTrue(p.contains("Breakfast, Lunch, Dinner, Snack"))
    }

    // ---- routing ----

    @Test
    fun onThePhoneOnlyModeFoodLoggingRunsOnThePhone() {
        assertEquals(AssistantRoute.ON_DEVICE_FOOD_LOG, AssistantRouter.route("I ate 2 eggs", AiEngineSetting.ON_DEVICE, modelReady = true, online = true))
        assertEquals(AssistantRoute.ON_DEVICE_FOOD_LOG, AssistantRouter.route("I ate 2 eggs", AiEngineSetting.ON_DEVICE, modelReady = true, online = false))
        assertEquals(AssistantRoute.NEEDS_SETUP, AssistantRouter.route("I ate 2 eggs", AiEngineSetting.ON_DEVICE, modelReady = false, online = true))
    }

    @Test
    fun inAutoModeTheCloudDoesItOnlineAndThePhoneDoesItOffline() {
        assertEquals(AssistantRoute.CLOUD, AssistantRouter.route("I ate 2 eggs", AiEngineSetting.AUTO, modelReady = true, online = true))
        assertEquals(AssistantRoute.ON_DEVICE_FOOD_LOG, AssistantRouter.route("I ate 2 eggs", AiEngineSetting.AUTO, modelReady = true, online = false))
        assertEquals(AssistantRoute.CLOUD, AssistantRouter.route("I ate 2 eggs", AiEngineSetting.AUTO, modelReady = false, online = false))
        assertEquals(AssistantRoute.CLOUD, AssistantRouter.route("I ate 2 eggs", AiEngineSetting.CLOUD, modelReady = true, online = false))
    }

    @Test
    fun otherCloudTopicsAreUnchanged() {
        assertEquals(AssistantRoute.NEEDS_INTERNET, AssistantRouter.route("give me a diet chart", AiEngineSetting.AUTO, modelReady = true, online = false))
        assertEquals(AssistantRoute.NEEDS_CLOUD_ENGINE, AssistantRouter.route("give me a diet chart", AiEngineSetting.ON_DEVICE, modelReady = true, online = true))
    }

    @Test
    fun theViewModelHandlesTheRouteAndNothingIsSavedBeforeTheCardIsConfirmed() {
        val dir = listOf("src/main/java/com/example", "app/src/main/java/com/example").map { File(it) }.first { it.exists() }
        val vm = File(dir, "presentation/viewmodel/ShasthoViewModel.kt").readText()
        assertTrue(vm.contains("AssistantRoute.ON_DEVICE_FOOD_LOG ->"))
        assertTrue(vm.contains("private suspend fun handleOfflineFoodLog("))
        val body = vm.substringAfter("private suspend fun handleOfflineFoodLog(").substringBefore("private suspend fun executeCloudAssistant(")
        assertTrue("it must show the review card", body.contains("_pendingFoodLogEntries.value ="))
        assertFalse("it must not log food by itself", body.contains("logFoodEntriesBatch") || body.contains("logScannedFood"))
    }
}
