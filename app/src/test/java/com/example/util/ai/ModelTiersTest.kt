package com.example.util.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelTiersTest {

    private val gib = 1024L * 1024L * 1024L

    @Test
    fun theTwoTiersPointAtDifferentFilesAndOnlyLiteNeedsTheLicenseNotice() {
        assertEquals(ModelTier.STANDARD, ModelTiers.STANDARD.tier)
        assertEquals(ModelTier.LITE, ModelTiers.LITE.tier)
        assertTrue(ModelTiers.STANDARD.url.startsWith("https://") && ModelTiers.STANDARD.url.endsWith(".litertlm"))
        assertTrue(ModelTiers.LITE.url.startsWith("https://") && ModelTiers.LITE.url.endsWith(".litertlm"))
        assertTrue(ModelTiers.STANDARD.url != ModelTiers.LITE.url)
        assertTrue(ModelTiers.STANDARD.fileName != ModelTiers.LITE.fileName)
        assertFalse(ModelTiers.STANDARD.needsLicenseNotice)
        assertTrue(ModelTiers.LITE.needsLicenseNotice)
        assertTrue(ModelTiers.LITE.approxBytes < ModelTiers.STANDARD.approxBytes / 3)
    }

    @Test
    fun theLiteFileIsHostedOnAReleaseThatCannotStartAnAppBuild() {
        // the app release workflow starts only for tags that are plain numbers
        val tag = ModelTiers.LITE.url.substringAfter("/releases/download/").substringBefore("/")
        assertFalse("tag '$tag' must not be a number", Regex("[0-9]+").matches(tag))
        assertTrue(ModelTiers.LITE.url.contains("zunaidshuruk/Amar-fit"))
        // and the file must fit GitHub's 2 GiB release asset limit
        assertTrue(ModelTiers.LITE.approxBytes < 2 * gib)
    }

    @Test
    fun theSuggestionFollowsPhoneMemory() {
        // while Lite is not available, every phone is suggested Standard
        if (!ModelTiers.LITE.available) {
            assertEquals(ModelTier.STANDARD, ModelTiers.suggest(4 * gib))
        } else {
            assertEquals(ModelTier.LITE, ModelTiers.suggest(4 * gib))
            assertEquals(ModelTier.LITE, ModelTiers.suggest(6 * gib))
        }
        assertEquals(ModelTier.STANDARD, ModelTiers.suggest(8 * gib))
        assertEquals(ModelTier.STANDARD, ModelTiers.suggest(7 * gib))
        assertEquals(ModelTier.STANDARD, ModelTiers.suggest(12 * gib))
        assertEquals("unknown memory is never treated as small", ModelTier.STANDARD, ModelTiers.suggest(0))
    }

    @Test
    fun anEightGigabytePhoneThatReportsSlightlyLessStillCountsAsStandard() {
        val reported = (7.4 * gib).toLong()
        assertEquals(ModelTier.STANDARD, ModelTiers.suggest(reported))
        assertTrue(reported >= ModelTiers.STANDARD_MIN_RAM_BYTES)
    }

    @Test
    fun aLinkIsMatchedToItsTierAndACustomLinkIsNot() {
        assertEquals(ModelTier.STANDARD, ModelTiers.tierForUrl(ModelTiers.STANDARD_URL))
        assertEquals(ModelTier.LITE, ModelTiers.tierForUrl("  " + ModelTiers.LITE_URL + " "))
        assertNull(ModelTiers.tierForUrl("https://example.com/my-model.litertlm"))
        assertEquals(ModelTiers.LITE, ModelTiers.info(ModelTier.LITE))
        assertEquals(ModelTiers.STANDARD, ModelTiers.info(ModelTier.STANDARD))
    }

    @Test
    fun speculativeDecodingStaysOffForModelsWithoutADrafter() {
        assertTrue(ModelTiers.supportsMtp("gemma-4-E2B-it.litertlm"))
        assertTrue(ModelTiers.supportsMtp("Gemma-4-E4B-it.litertlm"))
        assertFalse(ModelTiers.supportsMtp("gemma3-1b-it-int4.litertlm"))
        assertFalse(ModelTiers.supportsMtp("my-custom-model.litertlm"))
        assertTrue(ModelTiers.supportsMtp(ModelTiers.STANDARD.fileName))
        assertFalse(ModelTiers.supportsMtp(ModelTiers.LITE.fileName))
    }

    @Test
    fun theMemoryLabelHasOneDecimal() {
        assertEquals("7.4 GB", ModelTiers.ramLabel((7.4 * gib).toLong()))
        assertEquals("8.0 GB", ModelTiers.ramLabel(8 * gib))
        assertEquals("unknown", ModelTiers.ramLabel(0))
    }

    @Test
    fun theLicenseNoticeNamesTheTermsAndThePolicy() {
        assertTrue(ModelTiers.LICENSE_NOTICE.contains("ai.google.dev/gemma/terms"))
        assertTrue(ModelTiers.LICENSE_NOTICE.contains("Prohibited Use Policy"))
        assertTrue(ModelTiers.LICENSE_NOTICE.contains("not medical advice"))
    }
}
