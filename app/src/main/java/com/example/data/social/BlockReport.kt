package com.example.data.social

/**
 * Block and report rules that need no Firebase, so they can be tested on a computer.
 *
 * Block: one document `blocks/{blockerUid}_{blockedUid}` written by the blocker. The Firestore rules look it up to refuse friend requests,
 * messages, kudos and progress reads from the blocked person. It is readable only by the blocker, so the blocked person is never told.
 * Report: one document `reports/{reporterUid}_{reportedUid}`, create-only for the app; only the project owner reads it in the Firebase console.
 */
object BlockReport {

    const val MAX_NOTE_LENGTH = 500
    const val MAX_NAME_LENGTH = 60

    /** The reasons offered in the report dialog. [id] is what is stored and what firestore.rules accepts. */
    enum class Reason(val id: String, val label: String) {
        HARASSMENT("harassment", "Harassment or bullying"),
        SPAM("spam", "Spam or a scam"),
        INAPPROPRIATE("inappropriate", "Inappropriate name or content"),
        IMPERSONATION("impersonation", "Pretending to be someone else"),
        OTHER("other", "Something else")
    }

    /** Where the report was started from. Stored with the report; accepted by firestore.rules. */
    enum class Source(val id: String) {
        FRIEND("friend"),
        MESSAGE("message"),
        REQUEST("request"),
        LEADERBOARD("leaderboard")
    }

    fun blockId(blockerUid: String, blockedUid: String): String = "${blockerUid}_${blockedUid}"

    fun reportId(reporterUid: String, reportedUid: String): String = "${reporterUid}_${reportedUid}"

    /** A person cannot block or report themselves, and both ids must be present. */
    fun isValidTarget(myUid: String?, targetUid: String?): Boolean =
        !myUid.isNullOrBlank() && !targetUid.isNullOrBlank() && myUid != targetUid

    /** Trimmed, cut to the limit; never longer than the rules allow. */
    fun cleanNote(note: String?): String = (note ?: "").trim().take(MAX_NOTE_LENGTH)

    fun cleanName(name: String?): String = (name ?: "").trim().ifBlank { "Unknown" }.take(MAX_NAME_LENGTH)

    /** The friendship pair id is the two uids sorted and joined with "_" (see FirebaseManager.pairIdFor). */
    fun otherUidOfPair(pairId: String, myUid: String?): String? {
        if (myUid.isNullOrBlank()) return null
        val parts = pairId.split('_')
        if (parts.size != 2 || myUid !in parts) return null
        return parts.first { it != myUid }.takeIf { it.isNotBlank() }
    }

    /** Drops everything that belongs to a blocked person. */
    fun <T> hideBlocked(items: List<T>, blockedUids: Set<String>, uidOf: (T) -> String): List<T> =
        if (blockedUids.isEmpty()) items else items.filterNot { uidOf(it) in blockedUids }

    fun message(result: ReportResult): String = when (result) {
        ReportResult.SENT -> "Thanks. We have received your report."
        ReportResult.ALREADY_REPORTED -> "You have already reported this person."
        ReportResult.FAILED -> "Couldn't send the report. Check your connection and try again."
    }

    enum class ReportResult { SENT, ALREADY_REPORTED, FAILED }
}
