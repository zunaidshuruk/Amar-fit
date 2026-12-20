package com.example.data.subscription

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionRulesTest {

    @Test
    fun tierPricingAndEntitlementsMatchSpec() {
        assertEquals(0, SubscriptionTier.BASIC.monthlyPriceBdt)
        assertEquals(150, SubscriptionTier.PRO.monthlyPriceBdt)
        assertEquals(250, SubscriptionTier.MAX.monthlyPriceBdt)

        assertTrue(SubscriptionRules.shouldShowAds(SubscriptionTier.BASIC))
        assertFalse(SubscriptionRules.shouldShowAds(SubscriptionTier.PRO))
        assertFalse(SubscriptionRules.shouldShowAds(SubscriptionTier.MAX))

        assertFalse(SubscriptionRules.canUseOfflineAi(SubscriptionTier.BASIC))
        assertFalse(SubscriptionRules.canUseOfflineAi(SubscriptionTier.PRO))
        assertTrue(SubscriptionRules.canUseOfflineAi(SubscriptionTier.MAX))

        assertFalse(SubscriptionRules.canUseDeepReview(SubscriptionTier.BASIC))
        assertTrue(SubscriptionRules.canUseDeepReview(SubscriptionTier.PRO))
        assertTrue(SubscriptionRules.canUseDeepReview(SubscriptionTier.MAX))
    }

    @Test
    fun expiredOrCanceledPaidSubscriptionsFallBackToBasic() {
        val now = 1_700_000_000_000L
        assertEquals(
            SubscriptionTier.PRO,
            SubscriptionRules.effectiveTier(UserSubscription(tier = "pro", status = "active", expiresAt = now + 60_000L), now)
        )
        assertEquals(
            SubscriptionTier.BASIC,
            SubscriptionRules.effectiveTier(UserSubscription(tier = "pro", status = "active", expiresAt = now - 1L), now)
        )
        assertEquals(
            SubscriptionTier.BASIC,
            SubscriptionRules.effectiveTier(UserSubscription(tier = "max", status = "canceled", expiresAt = 0L), now)
        )
        assertEquals(
            SubscriptionTier.BASIC,
            SubscriptionRules.effectiveTier(null, now)
        )
    }

    @Test
    fun aiCreditsAndMrrCalculationsWork() {
        assertEquals(10, SubscriptionRules.remainingAiCredits(SubscriptionTier.BASIC, 5))
        assertEquals(0, SubscriptionRules.remainingAiCredits(SubscriptionTier.BASIC, 99))
        assertFalse(SubscriptionRules.canSendAiMessage(SubscriptionTier.BASIC, 15))
        assertTrue(SubscriptionRules.canSendAiMessage(SubscriptionTier.PRO, 149))
        assertFalse(SubscriptionRules.canSendAiMessage(SubscriptionTier.PRO, 150))
        assertNull(SubscriptionRules.remainingAiCredits(SubscriptionTier.MAX, 999))
        assertTrue(SubscriptionRules.canSendAiMessage(SubscriptionTier.MAX, 999))

        val rows = listOf(
            AdminSubscriptionRow("u1", "A", "", "", null, SubscriptionTier.BASIC, 3),
            AdminSubscriptionRow("u2", "B", "", "", null, SubscriptionTier.PRO, 20),
            AdminSubscriptionRow("u3", "C", "", "", null, SubscriptionTier.MAX, 50)
        )
        assertEquals(400, SubscriptionRules.estimateMrrBdt(rows))
    }

    @Test
    fun ownerAdminCheckRequiresVerifiedEmail() {
        assertTrue(SubscriptionRules.isVerifiedOwnerAdmin("zunaid.shuruk@gmail.com", true))
        assertFalse(SubscriptionRules.isVerifiedOwnerAdmin("zunaid.shuruk@gmail.com", false))
        assertFalse(SubscriptionRules.isVerifiedOwnerAdmin("other@example.com", true))
    }

    @Test
    fun playPurchasesDecideThePlanAndMaxBeatsPro() {
        assertEquals(SubscriptionTier.BASIC, SubscriptionRules.tierFromPurchasedProducts(emptyList()))
        assertEquals(SubscriptionTier.PRO, SubscriptionRules.tierFromPurchasedProducts(listOf("kardiq_pro_monthly")))
        assertEquals(SubscriptionTier.MAX, SubscriptionRules.tierFromPurchasedProducts(listOf("kardiq_pro_monthly", "kardiq_max_monthly")))
        assertEquals(SubscriptionTier.BASIC, SubscriptionRules.tierFromPurchasedProducts(listOf("something_else")))
    }

    @Test
    fun adminGrantAndPlayPurchaseTakeTheBetterPlan() {
        assertEquals(SubscriptionTier.MAX, SubscriptionRules.combineTiers(SubscriptionTier.MAX, SubscriptionTier.BASIC))
        assertEquals(SubscriptionTier.MAX, SubscriptionRules.combineTiers(SubscriptionTier.BASIC, SubscriptionTier.MAX))
        assertEquals(SubscriptionTier.PRO, SubscriptionRules.combineTiers(SubscriptionTier.PRO, SubscriptionTier.PRO))
        assertEquals(SubscriptionTier.BASIC, SubscriptionRules.combineTiers(SubscriptionTier.BASIC, SubscriptionTier.BASIC))
    }
}
