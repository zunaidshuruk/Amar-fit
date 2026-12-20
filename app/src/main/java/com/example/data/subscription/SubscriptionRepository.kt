package com.example.data.subscription

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await

object SubscriptionRepository {
    private val db: FirebaseFirestore get() = FirebaseFirestore.getInstance()
    private val auth: FirebaseAuth get() = FirebaseAuth.getInstance()

    private const val COL_SUBSCRIPTIONS = "subscriptions"
    private const val COL_AI_USAGE = "ai_usage"
    private const val COL_MONTHS = "months"
    private const val COL_ADMINS = "admins"
    private const val COL_PUBLIC_PROFILES = "public_profiles"
    private const val COL_PURCHASE_VERIFICATIONS = "purchase_verifications"
    private const val COL_AI_REPORTS = "ai_reports"

    fun observeSubscription(uid: String): Flow<UserSubscription?> = callbackFlow {
        if (uid.isBlank()) {
            trySend(null)
            close()
            return@callbackFlow
        }
        val reg: ListenerRegistration = db.collection(COL_SUBSCRIPTIONS)
            .document(uid)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    trySend(null)
                    return@addSnapshotListener
                }
                val sub = snapshot?.toObject(UserSubscription::class.java)?.copy(
                    uid = snapshot.id
                )
                trySend(sub)
            }
        awaitClose { reg.remove() }
    }

    fun observeAiUsage(uid: String, monthKey: String = SubscriptionRules.currentMonthKey()): Flow<AiUsage> = callbackFlow {
        if (uid.isBlank()) {
            trySend(AiUsage(monthKey = monthKey, creditsUsed = 0))
            close()
            return@callbackFlow
        }
        val reg = db.collection(COL_AI_USAGE)
            .document(uid)
            .collection(COL_MONTHS)
            .document(monthKey)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    trySend(AiUsage(monthKey = monthKey, creditsUsed = 0))
                    return@addSnapshotListener
                }
                val usage = snapshot?.toObject(AiUsage::class.java)
                    ?: AiUsage(monthKey = monthKey, creditsUsed = 0)
                trySend(usage.copy(monthKey = monthKey))
            }
        awaitClose { reg.remove() }
    }

    suspend fun checkIsAdmin(): Boolean {
        val user = auth.currentUser ?: return false
        if (SubscriptionRules.isVerifiedOwnerAdmin(user.email, user.isEmailVerified)) return true
        return try {
            db.collection(COL_ADMINS).document(user.uid).get().await().exists()
        } catch (_: Exception) {
            false
        }
    }

    suspend fun consumeAiCredit(uid: String, monthKey: String = SubscriptionRules.currentMonthKey()): Result<Int> =
        runCatching {
            require(uid.isNotBlank()) { "User not signed in" }
            val ref = db.collection(COL_AI_USAGE).document(uid).collection(COL_MONTHS).document(monthKey)
            val now = System.currentTimeMillis()
            db.runTransaction { tx ->
                val snap = tx.get(ref)
                val current = snap.getLong("creditsUsed")?.toInt() ?: 0
                val next = current + 1
                tx.set(
                    ref,
                    mapOf(
                        "monthKey" to monthKey,
                        "creditsUsed" to next,
                        "updatedAt" to now
                    ),
                    SetOptions.merge()
                )
                next
            }.await()
        }

    suspend fun submitAiReport(
        reason: String,
        note: String,
        snippet: String,
        source: String = "assistant"
    ): Result<Unit> = runCatching {
        val user = auth.currentUser ?: error("Please sign in to report AI responses.")
        val now = System.currentTimeMillis()
        val docRef = db.collection(COL_AI_REPORTS).document()
        docRef.set(
            mapOf(
                "reporterUid" to user.uid,
                "reason" to reason.take(40),
                "note" to note.trim().take(500),
                "snippet" to snippet.trim().take(600),
                "source" to source.take(40),
                "status" to "open",
                "createdAt" to now
            )
        ).await()
    }

    /** Removes everything the subscription system stores about this user (called by account deletion). */
    suspend fun deleteAllForUser(uid: String) {
        require(uid.isNotBlank())
        db.collection(COL_SUBSCRIPTIONS).document(uid).delete().await()
        val months = db.collection(COL_AI_USAGE).document(uid).collection(COL_MONTHS).get().await()
        for (doc in months.documents) doc.reference.delete().await()
        db.collection(COL_AI_USAGE).document(uid).delete().await()
        val purchases = db.collection(COL_PURCHASE_VERIFICATIONS).whereEqualTo("uid", uid).get().await()
        for (doc in purchases.documents) doc.reference.delete().await()
        val reports = db.collection(COL_AI_REPORTS).whereEqualTo("reporterUid", uid).get().await()
        for (doc in reports.documents) doc.reference.delete().await()
    }

    // --- Admin operations (enforced by firestore.rules isAdmin()) ---

    suspend fun fetchAdminSubscriptionRows(
        monthKey: String = SubscriptionRules.currentMonthKey()
    ): Result<List<AdminSubscriptionRow>> = runCatching {
        val profilesSnap = db.collection(COL_PUBLIC_PROFILES).get().await()
        val subsSnap = db.collection(COL_SUBSCRIPTIONS).get().await()
        val pendingSnap = runCatching {
            db.collection(COL_PURCHASE_VERIFICATIONS)
                .whereEqualTo("status", "pending")
                .get()
                .await()
        }.getOrNull()

        val subsByUid = subsSnap.documents.associate { doc ->
            doc.id to (doc.toObject(UserSubscription::class.java)?.copy(uid = doc.id) ?: UserSubscription(uid = doc.id))
        }
        val pendingUids = pendingSnap?.documents?.mapNotNull { it.getString("uid") }?.toSet() ?: emptySet()

        val profileRows = profilesSnap.documents.associateBy({ it.id }) { doc ->
            Triple(
                doc.getString("name").orEmpty().ifBlank { "Unnamed user" },
                doc.getString("email").orEmpty(),
                doc.getString("friendCode").orEmpty()
            )
        }

        val allUids = (profileRows.keys + subsByUid.keys).distinct()
        val now = System.currentTimeMillis()
        allUids.map { uid ->
            val profile = profileRows[uid]
            val sub = subsByUid[uid]
            val creditsUsed = runCatching {
                db.collection(COL_AI_USAGE).document(uid).collection(COL_MONTHS).document(monthKey)
                    .get().await().getLong("creditsUsed")?.toInt() ?: 0
            }.getOrDefault(0)
            AdminSubscriptionRow(
                uid = uid,
                displayName = (profile?.first?.takeIf { it.isNotBlank() } ?: sub?.displayName?.takeIf { it.isNotBlank() } ?: "User"),
                email = (sub?.email?.takeIf { it.isNotBlank() } ?: profile?.second.orEmpty()),
                friendCode = profile?.third.orEmpty(),
                subscription = sub,
                effectiveTier = SubscriptionRules.effectiveTier(sub, now),
                creditsUsedThisMonth = creditsUsed,
                hasPendingVerification = uid in pendingUids
            )
        }.sortedWith(
            compareByDescending<AdminSubscriptionRow> { it.hasPendingVerification }
                .thenByDescending { it.effectiveTier.monthlyPriceBdt }
                .thenBy { it.displayName.lowercase() }
        )
    }

    suspend fun updateUserSubscription(
        targetUid: String,
        email: String,
        displayName: String,
        tier: SubscriptionTier,
        status: String,
        expiresAt: Long,
        adminNote: String
    ): Result<Unit> = runCatching {
        require(targetUid.isNotBlank()) { "Target user ID is required" }
        val adminEmail = auth.currentUser?.email ?: SubscriptionRules.OWNER_ADMIN_EMAIL
        val normalizedStatus = status.lowercase().takeIf { it in SubscriptionRules.VALID_STATUSES } ?: "active"
        val now = System.currentTimeMillis()
        db.collection(COL_SUBSCRIPTIONS).document(targetUid).set(
            mapOf(
                "uid" to targetUid,
                "email" to email.trim().take(120),
                "displayName" to displayName.trim().take(80),
                "tier" to tier.id,
                "status" to normalizedStatus,
                "source" to "admin_override",
                "playProductId" to (tier.playProductId ?: ""),
                "expiresAt" to expiresAt.coerceAtLeast(0L),
                "updatedAt" to now,
                "updatedBy" to adminEmail.take(120),
                "adminNote" to adminNote.trim().take(500)
            )
        ).await()
    }

    suspend fun resetUserAiCredits(
        targetUid: String,
        monthKey: String = SubscriptionRules.currentMonthKey()
    ): Result<Unit> = runCatching {
        require(targetUid.isNotBlank()) { "Target user ID is required" }
        db.collection(COL_AI_USAGE).document(targetUid).collection(COL_MONTHS).document(monthKey)
            .set(
                mapOf(
                    "monthKey" to monthKey,
                    "creditsUsed" to 0,
                    "updatedAt" to System.currentTimeMillis()
                )
            ).await()
    }

    suspend fun fetchRecentAiReports(limit: Long = 50): Result<List<AiContentReport>> = runCatching {
        db.collection(COL_AI_REPORTS)
            .orderBy("createdAt", Query.Direction.DESCENDING)
            .limit(limit)
            .get()
            .await()
            .documents
            .map { doc ->
                AiContentReport(
                    id = doc.id,
                    reporterUid = doc.getString("reporterUid").orEmpty(),
                    reason = doc.getString("reason").orEmpty(),
                    note = doc.getString("note").orEmpty(),
                    snippet = doc.getString("snippet").orEmpty(),
                    source = doc.getString("source").orEmpty(),
                    status = doc.getString("status").orEmpty().ifBlank { "open" },
                    createdAt = doc.getLong("createdAt") ?: 0L
                )
            }
    }

    suspend fun markAiReportReviewed(reportId: String): Result<Unit> = runCatching {
        db.collection(COL_AI_REPORTS).document(reportId)
            .update("status", "reviewed")
            .await()
    }
}
