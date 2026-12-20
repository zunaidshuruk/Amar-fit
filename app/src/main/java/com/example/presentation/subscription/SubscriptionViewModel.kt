package com.example.presentation.subscription

import android.app.Activity
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.subscription.AdminSubscriptionRow
import com.example.data.subscription.AiContentReport
import com.example.data.subscription.PlayBillingManager
import com.example.data.subscription.SubscriptionRepository
import com.example.data.subscription.SubscriptionRules
import com.example.data.subscription.SubscriptionTier
import com.example.data.subscription.UserSubscription
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

data class SubscriptionUiState(
    val uid: String = "",
    val subscription: UserSubscription? = null,
    val effectiveTier: SubscriptionTier = SubscriptionTier.BASIC,
    val creditsUsed: Int = 0,
    val creditsRemaining: Int? = SubscriptionTier.BASIC.monthlyAiCredits,
    val isAdmin: Boolean = false,
    val billingMessage: String? = null,
    val isLoadingAdmin: Boolean = false,
    val adminError: String? = null,
    val adminRows: List<AdminSubscriptionRow> = emptyList(),
    val aiReports: List<AiContentReport> = emptyList(),
    val adminActionMessage: String? = null
)

class SubscriptionViewModel(application: Application) : AndroidViewModel(application) {
    private val _uiState = MutableStateFlow(SubscriptionUiState())
    val uiState: StateFlow<SubscriptionUiState> = _uiState.asStateFlow()

    val billingManager = PlayBillingManager(
        context = application,
        onStatusMessage = { msg ->
            _uiState.value = _uiState.value.copy(billingMessage = msg)
        }
    )

    private var authListener: FirebaseAuth.AuthStateListener? = null
    private var subJob: Job? = null
    private var billingJob: Job? = null
    private var usageJob: Job? = null

    private fun applyTier() {
        val s = _uiState.value
        val tier = SubscriptionRules.combineTiers(
            SubscriptionRules.effectiveTier(s.subscription),
            billingManager.ownedTier.value
        )
        _uiState.value = s.copy(
            effectiveTier = tier,
            creditsRemaining = SubscriptionRules.remainingAiCredits(tier, s.creditsUsed)
        )
    }

    /** Re-asks Google Play for the active plan; MainActivity calls this whenever the app comes to the front. */
    fun refreshEntitlements() = billingManager.refresh()

    init {
        billingJob = viewModelScope.launch {
            billingManager.ownedTier.collect { applyTier() }
        }
        billingManager.connect()
        val auth = FirebaseAuth.getInstance()
        val listener = FirebaseAuth.AuthStateListener { firebaseAuth ->
            attachForUser(firebaseAuth.currentUser?.uid.orEmpty())
        }
        authListener = listener
        auth.addAuthStateListener(listener)
        attachForUser(auth.currentUser?.uid.orEmpty())
    }

    private fun attachForUser(uid: String) {
        subJob?.cancel()
        usageJob?.cancel()
        if (uid.isBlank()) {
            _uiState.value = SubscriptionUiState()
            return
        }
        _uiState.value = _uiState.value.copy(uid = uid)
        viewModelScope.launch {
            val admin = SubscriptionRepository.checkIsAdmin()
            _uiState.value = _uiState.value.copy(isAdmin = admin)
        }
        subJob = viewModelScope.launch {
            SubscriptionRepository.observeSubscription(uid)
                .catch { emit(null) }
                .collect { sub ->
                    _uiState.value = _uiState.value.copy(subscription = sub)
                    applyTier()
                }
        }
        usageJob = viewModelScope.launch {
            SubscriptionRepository.observeAiUsage(uid)
                .catch { }
                .collect { usage ->
                    val tier = _uiState.value.effectiveTier
                    _uiState.value = _uiState.value.copy(
                        creditsUsed = usage.creditsUsed,
                        creditsRemaining = SubscriptionRules.remainingAiCredits(tier, usage.creditsUsed)
                    )
                }
        }
    }

    fun consumeAiCreditIfLimited() {
        val state = _uiState.value
        if (state.uid.isBlank() || state.effectiveTier.monthlyAiCredits == null) return
        viewModelScope.launch {
            SubscriptionRepository.consumeAiCredit(state.uid)
        }
    }

    fun launchUpgrade(activity: Activity, tier: SubscriptionTier) {
        billingManager.launchPurchase(activity, tier)
    }

    fun clearBillingMessage() {
        _uiState.value = _uiState.value.copy(billingMessage = null)
    }

    fun clearAdminMessage() {
        _uiState.value = _uiState.value.copy(adminActionMessage = null)
    }

    fun loadAdminData() {
        if (!_uiState.value.isAdmin) return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoadingAdmin = true, adminError = null)
            val rowsResult = SubscriptionRepository.fetchAdminSubscriptionRows()
            val reportsResult = SubscriptionRepository.fetchRecentAiReports()
            rowsResult
                .onSuccess { rows ->
                    _uiState.value = _uiState.value.copy(
                        adminRows = rows,
                        aiReports = reportsResult.getOrDefault(emptyList()),
                        isLoadingAdmin = false
                    )
                }
                .onFailure { e ->
                    _uiState.value = _uiState.value.copy(
                        isLoadingAdmin = false,
                        adminError = e.message ?: "Could not load subscriptions."
                    )
                }
        }
    }

    fun adminUpdateSubscription(
        row: AdminSubscriptionRow,
        tier: SubscriptionTier,
        status: String,
        expiresAt: Long,
        note: String
    ) {
        if (!_uiState.value.isAdmin) return
        viewModelScope.launch {
            SubscriptionRepository.updateUserSubscription(
                targetUid = row.uid,
                email = row.email,
                displayName = row.displayName,
                tier = tier,
                status = status,
                expiresAt = expiresAt,
                adminNote = note
            ).onSuccess {
                _uiState.value = _uiState.value.copy(
                    adminActionMessage = "Updated ${row.displayName} to ${tier.displayName}."
                )
                loadAdminData()
            }.onFailure { e ->
                _uiState.value = _uiState.value.copy(
                    adminActionMessage = "Update failed: ${e.message ?: "Check Firestore rules."}"
                )
            }
        }
    }

    fun adminResetCredits(row: AdminSubscriptionRow) {
        if (!_uiState.value.isAdmin) return
        viewModelScope.launch {
            SubscriptionRepository.resetUserAiCredits(row.uid)
                .onSuccess {
                    _uiState.value = _uiState.value.copy(
                        adminActionMessage = "Reset AI credits for ${row.displayName}."
                    )
                    loadAdminData()
                }
                .onFailure { e ->
                    _uiState.value = _uiState.value.copy(
                        adminActionMessage = "Reset failed: ${e.message ?: "Check Firestore rules."}"
                    )
                }
        }
    }

    fun adminMarkReportReviewed(reportId: String) {
        if (!_uiState.value.isAdmin) return
        viewModelScope.launch {
            SubscriptionRepository.markAiReportReviewed(reportId)
                .onSuccess {
                    _uiState.value = _uiState.value.copy(adminActionMessage = "Report marked reviewed.")
                    loadAdminData()
                }
        }
    }

    override fun onCleared() {
        authListener?.let { FirebaseAuth.getInstance().removeAuthStateListener(it) }
        billingManager.endConnection()
        super.onCleared()
    }
}
