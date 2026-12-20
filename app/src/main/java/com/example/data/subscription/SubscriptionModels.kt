package com.example.data.subscription

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class SubscriptionTier(
    val id: String,
    val displayName: String,
    val monthlyPriceBdt: Int,
    val monthlyAiCredits: Int?,
    val hasAds: Boolean,
    val hasOfflineAi: Boolean,
    val hasDeepReview: Boolean,
    val playProductId: String?,
    val summary: String
) {
    BASIC(
        id = "basic",
        displayName = "Basic",
        monthlyPriceBdt = 0,
        monthlyAiCredits = 15,
        hasAds = true,
        hasOfflineAi = false,
        hasDeepReview = false,
        playProductId = null,
        summary = "Free plan with ads and 15 AI credits/month."
    ),
    PRO(
        id = "pro",
        displayName = "Pro",
        monthlyPriceBdt = 150,
        monthlyAiCredits = 150,
        hasAds = false,
        hasOfflineAi = false,
        hasDeepReview = true,
        playProductId = "kardiq_pro_monthly",
        summary = "Ad-free with 150 AI credits/month and Deep Health Review."
    ),
    MAX(
        id = "max",
        displayName = "Max",
        monthlyPriceBdt = 250,
        monthlyAiCredits = null,
        hasAds = false,
        hasOfflineAi = true,
        hasDeepReview = true,
        playProductId = "kardiq_max_monthly",
        summary = "Ad-free, unlimited AI credits, Offline AI, and full access."
    );

    companion object {
        fun fromId(id: String?): SubscriptionTier =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: BASIC
    }
}

data class UserSubscription(
    val uid: String = "",
    val email: String = "",
    val displayName: String = "",
    val tier: String = SubscriptionTier.BASIC.id,
    val status: String = "active",
    val source: String = "default",
    val playProductId: String = "",
    val expiresAt: Long = 0L,
    val updatedAt: Long = 0L,
    val updatedBy: String = "",
    val adminNote: String = ""
)

data class AiUsage(
    val monthKey: String = "",
    val creditsUsed: Int = 0,
    val updatedAt: Long = 0L
)

data class AdminSubscriptionRow(
    val uid: String,
    val displayName: String,
    val email: String,
    val friendCode: String,
    val subscription: UserSubscription?,
    val effectiveTier: SubscriptionTier,
    val creditsUsedThisMonth: Int,
    val hasPendingVerification: Boolean = false
)

data class AiContentReport(
    val id: String = "",
    val reporterUid: String = "",
    val reason: String = "",
    val note: String = "",
    val snippet: String = "",
    val source: String = "assistant",
    val status: String = "open",
    val createdAt: Long = 0L
)

object SubscriptionRules {
    const val OWNER_ADMIN_EMAIL = "zunaid.shuruk@gmail.com"
    val VALID_STATUSES = listOf("active", "grace", "canceled", "expired")

    fun currentMonthKey(nowMillis: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("yyyy-MM", Locale.US).format(Date(nowMillis))

    fun effectiveTier(sub: UserSubscription?, nowMillis: Long = System.currentTimeMillis()): SubscriptionTier {
        if (sub == null) return SubscriptionTier.BASIC
        val tier = SubscriptionTier.fromId(sub.tier)
        if (tier == SubscriptionTier.BASIC) return SubscriptionTier.BASIC
        val status = sub.status.lowercase(Locale.US)
        if (status == "expired" || status == "canceled") return SubscriptionTier.BASIC
        if (sub.expiresAt > 0L && sub.expiresAt < nowMillis) return SubscriptionTier.BASIC
        return tier
    }

    /** The best plan among the product ids Google Play reports as purchased (Max beats Pro, nothing is Basic). */
    fun tierFromPurchasedProducts(productIds: Collection<String>): SubscriptionTier =
        SubscriptionTier.entries.filter { t -> t.playProductId != null && t.playProductId in productIds }
            .maxByOrNull { it.ordinal } ?: SubscriptionTier.BASIC

    /** Plan the app uses: the better of what an admin granted and what Google Play says the user owns. */
    fun combineTiers(adminGranted: SubscriptionTier, playOwned: SubscriptionTier): SubscriptionTier =
        if (playOwned.ordinal > adminGranted.ordinal) playOwned else adminGranted

    fun remainingAiCredits(tier: SubscriptionTier, creditsUsed: Int): Int? {
        val cap = tier.monthlyAiCredits ?: return null
        return (cap - creditsUsed.coerceAtLeast(0)).coerceAtLeast(0)
    }

    fun canSendAiMessage(tier: SubscriptionTier, creditsUsed: Int): Boolean {
        val remaining = remainingAiCredits(tier, creditsUsed)
        return remaining == null || remaining > 0
    }

    fun canUseOfflineAi(tier: SubscriptionTier): Boolean = tier.hasOfflineAi

    fun canUseDeepReview(tier: SubscriptionTier): Boolean = tier.hasDeepReview

    fun shouldShowAds(tier: SubscriptionTier): Boolean = tier.hasAds

    fun isVerifiedOwnerAdmin(email: String?, isEmailVerified: Boolean): Boolean =
        isEmailVerified && !email.isNullOrBlank() && email.equals(OWNER_ADMIN_EMAIL, ignoreCase = true)

    fun formatBdtPrice(monthlyPriceBdt: Int): String =
        if (monthlyPriceBdt <= 0) "Free" else String.format(Locale.US, "BDT %d/month", monthlyPriceBdt)

    fun estimateMrrBdt(rows: List<AdminSubscriptionRow>): Int =
        rows.sumOf { it.effectiveTier.monthlyPriceBdt }
}
