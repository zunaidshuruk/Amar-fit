package com.example.util.ai

import com.example.data.local.CoachTopic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bangla messages must be understood as reliably as English ones: emergencies, routing, health topics, protocol search (sprint AP-8). */
class BanglaQualityTest {

    // ---- emergencies ----

    @Test
    fun banglaEmergenciesAreRecognised() {
        for (m in listOf(
            "আমার বুকে ব্যথা করছে", "বুকে চাপ লাগছে", "শ্বাস নিতে পারছি না", "শ্বাসকষ্ট হচ্ছে", "সে অজ্ঞান হয়ে গেছে",
            "মনে হচ্ছে স্ট্রোক হয়েছে", "হার্ট অ্যাটাক হলো কি", "প্রচুর রক্ত পড়ছে", "আমি আত্মহত্যা করতে চাই", "বাঁচতে চাই না",
            "buke betha hocche", "shash nite parchi na"
        )) assertTrue(m, AssistantRouter.isEmergency(m))
    }

    @Test
    fun everydayBanglaIsNotAnEmergency() {
        for (m in listOf("আমার ঘুম কম হচ্ছে", "আজ কত হেঁটেছি", "ওজন কমাতে কী করব", "ভাত খেয়েছি")) assertFalse(m, AssistantRouter.isEmergency(m))
    }

    @Test
    fun anEmergencyInBanglaStaysOnThePhoneInEveryMode() {
        val m = "আমার বুকে ব্যথা করছে"
        assertEquals(AssistantRoute.ON_DEVICE, AssistantRouter.route(m, AiEngineSetting.AUTO, modelReady = true, online = false))
        assertEquals(AssistantRoute.ON_DEVICE, AssistantRouter.route(m, AiEngineSetting.ON_DEVICE, modelReady = true, online = true))
    }

    // ---- routing ----

    @Test
    fun banglaTopicsThatNeedTheCloudAreSentThere() {
        for (m in listOf("ডায়াবেটিস কীভাবে কমাব", "আমার কোলেস্টেরল নিয়ে পরামর্শ দাও", "ওষুধের ডোজ কত", "একটা ডায়েট চার্ট বানিয়ে দাও", "আজ রাতে কী খাব", "ওয়ার্কআউট প্ল্যান দাও")) {
            assertTrue(m, AssistantRouter.isCloudOnlyTopic(m))
        }
    }

    @Test
    fun banglaQuestionsAboutMyOwnNumbersStayOnThePhone() {
        for (m in listOf("আজ আমার ঘুম কেমন ছিল", "আমার সুগার আজ কত ছিল", "গত সপ্তাহে আমার ওজন কত ছিল")) {
            assertFalse(m, AssistantRouter.isCloudOnlyTopic(m))
        }
    }

    @Test
    fun theSameBanglaWordTypedDifferentlyStillMatches() {
        // ডায়াবেটিস typed with the one-character য় instead of য + nukta
        assertTrue(AssistantRouter.isCloudOnlyTopic("ডা\u09DFাবেটিস কমাতে কী করব"))
        assertTrue(AssistantRouter.isCloudOnlyTopic("ডা\u09AF\u09BCাবেটিস কমাতে কী করব"))
    }

    @Test
    fun theOnPhonePromptTellsTheModelHowToWriteBangla() {
        assertTrue(AssistantRouter.ON_DEVICE_SYSTEM_PROMPT.contains("simple everyday Bangla"))
    }

    // ---- health topics ----

    @Test
    fun banglaHealthTopicsAreDetected() {
        assertTrue(HealthFactsBuilder.detectTopics("আমার ঘুম কেমন").contains(HealthTopic.SLEEP))
        assertTrue(HealthFactsBuilder.detectTopics("আজ কত হেঁটেছি").contains(HealthTopic.STEPS))
        assertTrue(HealthFactsBuilder.detectTopics("আমার রক্তচাপ কত").contains(HealthTopic.BLOOD_PRESSURE))
        assertTrue(HealthFactsBuilder.detectTopics("আমার হার্ট রেট কত").contains(HealthTopic.HEART))
        assertTrue(HealthFactsBuilder.detectTopics("আজ কত পানি খেয়েছি").contains(HealthTopic.WATER))
        assertTrue(HealthFactsBuilder.detectTopics("আজ কত প্রোটিন খেলাম").contains(HealthTopic.CALORIES))
        assertTrue(HealthFactsBuilder.detectTopics("আজ ব্যায়াম করেছি").contains(HealthTopic.ACTIVITY))
        assertTrue(HealthFactsBuilder.isPersonalDataQuestion("গতকাল আমার ঘুম কেমন ছিল"))
        assertFalse(HealthFactsBuilder.isPersonalDataQuestion("ঘুম ভালো করার উপায় কী"))
    }

    // ---- protocol search ----

    private val sleepTopic = CoachTopic("Sleep Initiation", "The Power Down Hour", "Relaxation before bed")
    private val teaTopic = CoachTopic("Magnesium Supplementation", "Banana Peel Tea", "Provides magnesium and relaxation")
    private val walkTopic = CoachTopic("Metabolic Health", "Walk After Meals", "Lowers glucose")
    private val weightTopic = CoachTopic("Weight Loss Basics", "Fasted Morning Walk", "Burns visceral fat")
    private val topics = listOf(sleepTopic, teaTopic, walkTopic, weightTopic)

    @Test
    fun aBanglaQuestionFindsTheEnglishProtocolEntry() {
        val sleep = KnowledgeRetriever.search("ঘুমের সমস্যা কী করব", topics).map { it.topic }
        assertTrue(sleep.contains(sleepTopic))
        assertFalse(sleep.contains(walkTopic))
        assertTrue(KnowledgeRetriever.search("ঘুম", topics).map { it.topic }.contains(sleepTopic))
        assertTrue(KnowledgeRetriever.search("ওজন কমাতে কী করব", topics).map { it.topic }.contains(weightTopic))
    }

    @Test
    fun shortBanglaWordsAreNotStretchedIntoOtherWords() {
        // চা (tea) must not match চাল, চার or চাই
        assertTrue(KnowledgeRetriever.search("চাল", topics).isEmpty())
        assertTrue(KnowledgeRetriever.search("চারটা", topics).isEmpty())
        assertTrue(KnowledgeRetriever.search("চা", topics).map { it.topic }.contains(teaTopic))
    }
}
