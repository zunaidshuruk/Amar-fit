package com.example.presentation.subscription

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.WorkspacePremium
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.subscription.SubscriptionRules
import com.example.data.subscription.SubscriptionTier
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SubscriptionScreen(
    subscriptionViewModel: SubscriptionViewModel,
    onNavigateBack: () -> Unit,
    onOpenAdminPanel: () -> Unit
) {
    val state by subscriptionViewModel.uiState.collectAsState()
    val context = LocalContext.current
    val activity = context as? Activity
    val currentTier = state.effectiveTier
    val privacyOptionsRequired by com.example.data.subscription.AdConsentManager.privacyOptionsRequired.collectAsState()

    if (state.billingMessage != null) {
        AlertDialog(
            onDismissRequest = { subscriptionViewModel.clearBillingMessage() },
            title = { Text("Subscription") },
            text = { Text(state.billingMessage.orEmpty()) },
            confirmButton = {
                TextButton(onClick = { subscriptionViewModel.clearBillingMessage() }) {
                    Text("OK")
                }
            }
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onNavigateBack,
                    modifier = Modifier.testTag("subscription_back_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = MaterialTheme.colorScheme.onBackground
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "Plans & Subscription",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Current plan hero card
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(28.dp))
                    .background(MaterialTheme.colorScheme.primary)
                    .padding(20.dp)
                    .testTag("current_plan_hero_card")
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "Current Plan",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.8f)
                            )
                            Text(
                                text = "KardIQ ${currentTier.displayName}",
                                fontSize = 26.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.WorkspacePremium,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(34.dp)
                        )
                    }

                    val expiry = state.subscription?.expiresAt ?: 0L
                    if (currentTier != SubscriptionTier.BASIC && expiry > 0L) {
                        val dateText = SimpleDateFormat("dd MMM yyyy", Locale.US).format(Date(expiry))
                        Text(
                            text = "Active until $dateText",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f)
                        )
                    }

                    val cap = currentTier.monthlyAiCredits
                    if (cap != null) {
                        val remaining = state.creditsRemaining ?: 0
                        val progress = (state.creditsUsed.toFloat() / cap.toFloat()).coerceIn(0f, 1f)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "AI credits this month",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Text(
                                    text = String.format(Locale.US, "%d / %d left", remaining, cap),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                            }
                            LinearProgressIndicator(
                                progress = { progress },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(10.dp)
                                    .clip(RoundedCornerShape(8.dp)),
                                color = MaterialTheme.colorScheme.onPrimary,
                                trackColor = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.2f)
                            )
                        }
                    } else {
                        Text(
                            text = "Unlimited AI credits · Ad-free · Offline AI unlocked",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                }
            }
        }

        // Plan comparison cards
        SubscriptionTier.entries.forEach { tier ->
            item(key = tier.id) {
                val isCurrent = tier == currentTier
                val priceText = subscriptionViewModel.billingManager.formattedPriceFor(tier)
                TierCard(
                    tier = tier,
                    priceLabel = priceText,
                    isCurrent = isCurrent,
                    isHighlighted = tier == SubscriptionTier.MAX,
                    onSelect = {
                        if (activity != null && tier != SubscriptionTier.BASIC) {
                            subscriptionViewModel.launchUpgrade(activity, tier)
                        }
                    }
                )
            }
        }

        if (currentTier != SubscriptionTier.BASIC) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            val sku = currentTier.playProductId
                            val pkg = context.packageName.removeSuffix(".debug")
                            val url = if (sku != null) "https://play.google.com/store/account/subscriptions?sku=$sku&package=$pkg"
                            else "https://play.google.com/store/account/subscriptions"
                            openLink(context, url)
                        },
                        modifier = Modifier.fillMaxWidth().testTag("cancel_subscription_button"),
                        shape = RoundedCornerShape(16.dp)
                    ) { Text("Cancel subscription (opens Google Play)") }
                    OutlinedButton(
                        onClick = { openLink(context, "https://play.google.com/store/account/orderhistory") },
                        modifier = Modifier.fillMaxWidth().testTag("request_refund_button"),
                        shape = RoundedCornerShape(16.dp)
                    ) { Text("Request a refund (opens Google Play)") }
                    Text(
                        text = "In Google Play, open your KardIQ order and choose \"Request a refund\". Google usually decides within 48 hours of purchase. Once the refund goes through, your plan returns to Basic by itself. Need help? Email zunaid.shuruk@gmail.com.",
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        if (privacyOptionsRequired && activity != null) {
            item {
                OutlinedButton(
                    onClick = { com.example.data.subscription.AdConsentManager.showPrivacyOptions(activity) },
                    modifier = Modifier.fillMaxWidth().testTag("ad_privacy_choices_button"),
                    shape = RoundedCornerShape(16.dp)
                ) { Text("Ad privacy choices") }
            }
        }

        if (state.isAdmin) {
            item {
                OutlinedButton(
                    onClick = onOpenAdminPanel,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("open_admin_panel_button"),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.AdminPanelSettings,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Open Admin Subscription Panel")
                }
            }
        }

        // Google Play subscription disclosure
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(14.dp)
            ) {
                Text(
                    text = "Subscriptions renew automatically each month through Google Play unless canceled at least 24 hours before the end of the billing period. Manage or cancel anytime in Google Play Store > Payments & subscriptions. Prices are in BDT and may vary slightly with local taxes.",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun TierCard(
    tier: SubscriptionTier,
    priceLabel: String,
    isCurrent: Boolean,
    isHighlighted: Boolean,
    onSelect: () -> Unit
) {
    val shape = RoundedCornerShape(20.dp)
    val borderColor = when {
        isCurrent -> MaterialTheme.colorScheme.primary
        isHighlighted -> MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
        else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(if (isCurrent || isHighlighted) 1.5.dp else 1.dp, borderColor, shape)
            .padding(16.dp)
            .testTag("tier_card_${tier.id}")
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = tier.displayName,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = priceLabel,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                if (isCurrent) {
                    Text(
                        text = "Active",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.primary)
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            TierFeatureRow(
                text = when (val cap = tier.monthlyAiCredits) {
                    null -> "Unlimited AI Assistant credits"
                    else -> String.format(Locale.US, "%d AI Assistant credits per month", cap)
                },
                included = true
            )
            TierFeatureRow(
                text = if (tier.hasAds) "Includes banner ads" else "Ad-free experience",
                included = !tier.hasAds
            )
            TierFeatureRow(
                text = "Deep Health Review",
                included = tier.hasDeepReview
            )
            TierFeatureRow(
                text = "Offline AI (on-device model)",
                included = tier.hasOfflineAi
            )
            TierFeatureRow(
                text = "Health Connect, tracking, meal & sleep logs",
                included = true
            )

            if (!isCurrent && tier != SubscriptionTier.BASIC) {
                Spacer(modifier = Modifier.height(2.dp))
                Button(
                    onClick = onSelect,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("upgrade_${tier.id}_button"),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    )
                ) {
                    Text(
                        text = "Upgrade to ${tier.displayName} · $priceLabel",
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun TierFeatureRow(text: String, included: Boolean) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = if (included) Icons.Default.CheckCircle else Icons.Default.Lock,
            contentDescription = null,
            tint = if (included) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = text,
            fontSize = 13.sp,
            color = if (included) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun openLink(context: android.content.Context, url: String) {
    try {
        context.startActivity(
            android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (_: Exception) {
    }
}
