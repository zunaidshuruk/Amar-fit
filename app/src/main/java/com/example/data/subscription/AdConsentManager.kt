package com.example.data.subscription

import android.app.Activity
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Ads consent through Google's User Messaging Platform. Ads are only requested once Google says
 * the app may ask for them (consent given, or no consent needed where the user is).
 * The message itself is created in AdMob > Privacy & messaging.
 */
object AdConsentManager {
    private val _canRequestAds = MutableStateFlow(false)
    val canRequestAds: StateFlow<Boolean> = _canRequestAds.asStateFlow()

    private val _privacyOptionsRequired = MutableStateFlow(false)
    val privacyOptionsRequired: StateFlow<Boolean> = _privacyOptionsRequired.asStateFlow()

    /** Call from MainActivity.onCreate. Shows Google's consent form when one is required. */
    fun gather(activity: Activity) {
        try {
            val info = UserMessagingPlatform.getConsentInformation(activity)
            // an earlier session may already have collected consent
            publish(info)
            info.requestConsentInfoUpdate(
                activity,
                ConsentRequestParameters.Builder().build(),
                {
                    UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) { publish(info) }
                },
                { publish(info) }
            )
        } catch (_: Exception) {
            // no ads rather than ads without consent
            _canRequestAds.value = false
        }
    }

    /** Lets the user change their ad choice later (only offered where Google requires it). */
    fun showPrivacyOptions(activity: Activity) {
        try {
            UserMessagingPlatform.showPrivacyOptionsForm(activity) {
                publish(UserMessagingPlatform.getConsentInformation(activity))
            }
        } catch (_: Exception) {
        }
    }

    private fun publish(info: ConsentInformation) {
        _canRequestAds.value = info.canRequestAds()
        _privacyOptionsRequired.value =
            info.privacyOptionsRequirementStatus == ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED
    }
}
