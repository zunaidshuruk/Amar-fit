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
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Wraps Google Play Billing for KardIQ Pro (kardiq_pro_monthly, BDT 150/mo) and
 * KardIQ Max (kardiq_max_monthly, BDT 250/mo). Never grants entitlements client-side
 * without server/admin verification of the purchase token.
 */
class PlayBillingManager(
    context: Context,
    private val scope: CoroutineScope,
    private val onStatusMessage: (String) -> Unit
) : PurchasesUpdatedListener {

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
            return
        }
        try {
            billingClient.startConnection(object : BillingClientStateListener {
                override fun onBillingSetupFinished(result: BillingResult) {
                    if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                        _isConnected.value = true
                        querySubscriptionProducts()
                    } else {
                        _isConnected.value = false
                    }
                }

                override fun onBillingServiceDisconnected() {
                    _isConnected.value = false
                }
            })
        } catch (_: Exception) {
            _isConnected.value = false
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
        val uid = FirebaseAuth.getInstance().currentUser?.uid
        val productId = purchase.products.firstOrNull().orEmpty()
        if (purchase.purchaseState != Purchase.PurchaseState.PURCHASED) {
            onStatusMessage("Purchase is pending confirmation from Google Play.")
            return
        }
        if (uid != null && productId.isNotBlank()) {
            scope.launch(Dispatchers.IO) {
                SubscriptionRepository.recordPendingPurchaseVerification(
                    uid = uid,
                    productId = productId,
                    purchaseToken = purchase.purchaseToken,
                    orderId = purchase.orderId.orEmpty()
                )
            }
        }
        if (!purchase.isAcknowledged) {
            val ack = AcknowledgePurchaseParams.newBuilder()
                .setPurchaseToken(purchase.purchaseToken)
                .build()
            billingClient.acknowledgePurchase(ack) { ackResult ->
                if (ackResult.responseCode == BillingClient.BillingResponseCode.OK) {
                    onStatusMessage("Purchase submitted for verification. Your plan updates automatically once verified.")
                } else {
                    onStatusMessage("Purchase recorded. Verification is pending.")
                }
            }
        } else {
            onStatusMessage("Purchase submitted for verification.")
        }
    }

    fun endConnection() {
        try {
            billingClient.endConnection()
        } catch (_: Exception) {
        }
    }
}
