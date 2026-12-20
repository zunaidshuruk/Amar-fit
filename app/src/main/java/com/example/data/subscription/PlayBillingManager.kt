package com.example.data.subscription

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Wraps Google Play Billing for KardIQ Pro (kardiq_pro_monthly, BDT 150/mo) and
 * KardIQ Max (kardiq_max_monthly, BDT 250/mo).
 *
 * There is no server, so the plan comes straight from Google Play on the phone: every time the app
 * starts or comes back to the front it asks Play which subscriptions this Google account owns
 * (queryPurchasesAsync). Buying, renewing, cancelling and expiry therefore apply by themselves.
 * Purchase tokens are never copied to Firestore.
 */
class PlayBillingManager(
    context: Context,
    private val onStatusMessage: (String) -> Unit
) : PurchasesUpdatedListener {

    private val prefs = context.applicationContext.getSharedPreferences("kardiq_billing", Context.MODE_PRIVATE)

    /** Plan Google Play says this device's Google account owns. The last answer is remembered for a week so offline use keeps the plan. */
    private val _ownedTier = MutableStateFlow(readCachedTier())
    val ownedTier: StateFlow<SubscriptionTier> = _ownedTier.asStateFlow()

    @Volatile private var connecting = false

    private fun readCachedTier(): SubscriptionTier {
        val at = prefs.getLong(KEY_TIER_AT, 0L)
        if (System.currentTimeMillis() - at > CACHE_MAX_AGE_MS) return SubscriptionTier.BASIC
        return SubscriptionTier.fromId(prefs.getString(KEY_TIER, null))
    }

    private fun storeTier(tier: SubscriptionTier) {
        prefs.edit().putString(KEY_TIER, tier.id).putLong(KEY_TIER_AT, System.currentTimeMillis()).apply()
        _ownedTier.value = tier
    }

    private val _productDetails = MutableStateFlow<Map<String, ProductDetails>>(emptyMap())
    val productDetails: StateFlow<Map<String, ProductDetails>> = _productDetails.asStateFlow()

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val billingClient: BillingClient = BillingClient.newBuilder(context.applicationContext)
        .setListener(this)
        .enablePendingPurchases(
            PendingPurchasesParams.newBuilder().enableOneTimeProducts().build()
        )
        .build()

    fun connect() {
        if (billingClient.isReady) {
            querySubscriptionProducts()
            refreshEntitlements()
            return
        }
        if (connecting) return
        connecting = true
        try {
            billingClient.startConnection(object : BillingClientStateListener {
                override fun onBillingSetupFinished(result: BillingResult) {
                    connecting = false
                    if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                        _isConnected.value = true
                        querySubscriptionProducts()
                        refreshEntitlements()
                    } else {
                        _isConnected.value = false
                    }
                }

                override fun onBillingServiceDisconnected() {
                    connecting = false
                    _isConnected.value = false
                }
            })
        } catch (_: Exception) {
            connecting = false
            _isConnected.value = false
        }
    }

    /** Asks Google Play which plan is active right now (call on app start and on resume). */
    fun refresh() = connect()

    private fun refreshEntitlements() {
        if (!billingClient.isReady) return
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.SUBS)
            .build()
        billingClient.queryPurchasesAsync(params) { result, purchases ->
            // on any error keep the last known plan instead of dropping a paying user to Basic
            if (result.responseCode != BillingClient.BillingResponseCode.OK) return@queryPurchasesAsync
            purchases.forEach { acknowledgeIfNeeded(it) }
            storeTier(SubscriptionRules.tierFromPurchasedProducts(
                purchases.filter { it.purchaseState == Purchase.PurchaseState.PURCHASED }
                    .flatMap { it.products }
            ))
        }
    }

    fun querySubscriptionProducts() {
        val productIds = listOfNotNull(
            SubscriptionTier.PRO.playProductId,
            SubscriptionTier.MAX.playProductId
        )
        val products = productIds.map { id ->
            QueryProductDetailsParams.Product.newBuilder()
                .setProductId(id)
                .setProductType(BillingClient.ProductType.SUBS)
                .build()
        }
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(products)
            .build()
        billingClient.queryProductDetailsAsync(params) { result, detailsList ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                _productDetails.value = detailsList.associateBy { it.productId }
            }
        }
    }

    fun formattedPriceFor(tier: SubscriptionTier): String {
        val id = tier.playProductId ?: return SubscriptionRules.formatBdtPrice(tier.monthlyPriceBdt)
        val details = _productDetails.value[id]
        val offerPrice = details?.subscriptionOfferDetails
            ?.firstOrNull()
            ?.pricingPhases
            ?.pricingPhaseList
            ?.firstOrNull()
            ?.formattedPrice
        return offerPrice?.let { "$it/month" } ?: SubscriptionRules.formatBdtPrice(tier.monthlyPriceBdt)
    }

    fun launchPurchase(activity: Activity, tier: SubscriptionTier) {
        val productId = tier.playProductId ?: return
        if (!_isConnected.value || !billingClient.isReady) {
            onStatusMessage("Google Play Billing isn't available on this device right now. Once published on Google Play, you can subscribe here.")
            return
        }
        val details = _productDetails.value[productId]
        val offerToken = details?.subscriptionOfferDetails?.firstOrNull()?.offerToken
        if (details == null || offerToken.isNullOrBlank()) {
            onStatusMessage("Subscription plan \"$productId\" isn't active in Google Play Console yet. Create it under Monetize > Subscriptions.")
            return
        }
        val productParams = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(details)
            .setOfferToken(offerToken)
            .build()
        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(productParams))
            .build()
        val result = billingClient.launchBillingFlow(activity, flowParams)
        if (result.responseCode != BillingClient.BillingResponseCode.OK) {
            onStatusMessage("Could not open Google Play checkout: ${result.debugMessage.ifBlank { "Please try again." }}")
        }
    }

    override fun onPurchasesUpdated(result: BillingResult, purchases: MutableList<Purchase>?) {
        when (result.responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                purchases.orEmpty().forEach { handlePurchase(it) }
            }
            BillingClient.BillingResponseCode.USER_CANCELED -> {
                onStatusMessage("Purchase canceled.")
            }
            else -> {
                onStatusMessage("Billing error: ${result.debugMessage.ifBlank { "Please try again later." }}")
            }
        }
    }

    private fun handlePurchase(purchase: Purchase) {
        if (purchase.purchaseState != Purchase.PurchaseState.PURCHASED) {
            onStatusMessage("Your purchase is pending in Google Play. The plan turns on as soon as Google confirms the payment.")
            return
        }
        acknowledgeIfNeeded(purchase)
        // Play is the source of truth: ask it again so the plan switches on right away
        refreshEntitlements()
        onStatusMessage("Thank you! Your plan is active.")
    }

    // Google refunds a subscription that is not acknowledged within 3 days
    private fun acknowledgeIfNeeded(purchase: Purchase) {
        if (purchase.purchaseState != Purchase.PurchaseState.PURCHASED || purchase.isAcknowledged) return
        val ack = AcknowledgePurchaseParams.newBuilder().setPurchaseToken(purchase.purchaseToken).build()
        billingClient.acknowledgePurchase(ack) { }
    }

    fun endConnection() {
        try {
            billingClient.endConnection()
        } catch (_: Exception) {
        }
    }

    private companion object {
        const val KEY_TIER = "owned_tier"
        const val KEY_TIER_AT = "owned_tier_at"
        const val CACHE_MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
    }
}
