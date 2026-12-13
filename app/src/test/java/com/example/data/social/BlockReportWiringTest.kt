package com.example.data.social

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Source checks that block and report are wired from the screens to Firebase, and that firestore.rules enforces them. */
class BlockReportWiringTest {

    private fun root(): File = listOf(File("."), File("..")).first { File(it, "firestore.rules").exists() }
    private fun appSource(path: String): String {
        val dir = listOf("src/main/java/com/example", "app/src/main/java/com/example").map { File(it) }.first { it.exists() }
        return File(dir, path).readLines().filterNot { it.trim().startsWith("//") || it.trim().startsWith("*") }.joinToString("\n")
    }
    private fun rules(): String = File(root(), "firestore.rules").readLines().filterNot { it.trim().startsWith("//") }.joinToString("\n")

    @Test
    fun theRulesDefineBlocksAndReportsAndKeepReportsUnreadable() {
        val r = rules()
        assertTrue(r.contains("match /blocks/{blockId}"))
        assertTrue(r.contains("match /reports/{reportId}"))
        assertTrue("reports can only be created from the app", r.contains("allow read, update, delete: if false;"))
        assertTrue("a block is readable only by the blocker", r.contains("allow read: if request.auth != null && resource.data.blockerUid == request.auth.uid;"))
        assertTrue("a report is keyed by reporter and reported", r.contains("reportId == request.auth.uid + '_' + request.resource.data.reportedUid"))
    }

    @Test
    fun blockedPeopleAreRefusedEverywhereTheyCouldReachYou() {
        val r = rules()
        // one definition of eitherBlocked(...) plus one use each in: friend_stats read, friendship create, kudos create, direct message create
        val uses = Regex("eitherBlocked\\(").findAll(r).count() - 1
        assertEquals("friend progress, friend request, kudos and direct message each check the block", 4, uses)
    }

    @Test
    fun theReasonsInTheRulesAreExactlyTheReasonsTheAppSends() {
        val r = rules()
        fun listAfter(key: String): Set<String> {
            val line = r.lines().first { it.contains(key) && it.contains(" in [") }
            return Regex("'([a-z]+)'").findAll(line.substringAfter(" in [")).map { it.groupValues[1] }.toSet()
        }
        assertEquals(BlockReport.Reason.values().map { it.id }.toSet(), listAfter("data.reason"))
        assertEquals(BlockReport.Source.values().map { it.id }.toSet(), listAfter("data.source"))
        assertTrue(r.contains("note.size() <= ${BlockReport.MAX_NOTE_LENGTH}"))
        assertTrue(r.contains("blockedName.size() <= ${BlockReport.MAX_NAME_LENGTH}"))
    }

    @Test
    fun firebaseWritesTheFieldsTheRulesAccept() {
        val f = appSource("data/repository/FirebaseManager.kt")
        assertTrue(f.contains("suspend fun blockUser("))
        assertTrue(f.contains("suspend fun unblockUser("))
        assertTrue(f.contains("suspend fun getBlockedUsers()"))
        assertTrue(f.contains("suspend fun reportUser("))
        for (field in listOf("\"blockerUid\" to", "\"blockedUid\" to", "\"blockedName\" to", "\"reporterUid\" to", "\"reportedUid\" to", "\"reason\" to", "\"note\" to", "\"source\" to")) {
            assertTrue("missing $field", f.contains(field))
        }
        assertTrue("a friend request to a blocked person is stopped before it is sent", f.contains("You blocked this person. Unblock them first"))
        assertTrue("account deletion removes the blocks the account wrote", f.contains("db.collection(\"blocks\").whereEqualTo(\"blockerUid\", uid)"))
    }

    @Test
    fun everyPlaceYouCanMeetSomeoneOffersReportAndBlock() {
        for (screen in listOf("presentation/social/FriendsScreen.kt", "presentation/social/DirectMessageScreen.kt", "presentation/social/LeaderboardScreen.kt")) {
            assertTrue("$screen must show the report/block menu or buttons", appSource(screen).contains("SafetyTarget("))
            assertTrue("$screen must show the dialogs", appSource(screen).contains("SafetyDialogs("))
        }
        assertTrue("unblock lives in the Requests tab", appSource("presentation/social/FriendsScreen.kt").contains("blockedPeopleItems("))
    }

    @Test
    fun blockedPeopleAreLeftOutOfTheLists() {
        val vm = appSource("presentation/viewmodel/ShasthoViewModel.kt")
        assertTrue(vm.contains("FirebaseManager.getLeaderboard(), blocked.map"))
        assertTrue(vm.contains("BlockReport.hideBlocked(FirebaseManager.getMyChallenges()"))
    }
}
