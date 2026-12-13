package com.example.data.social

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BlockReportTest {

    @Test
    fun idsAreBuiltFromBothUidsInOrder() {
        assertEquals("a_b", BlockReport.blockId("a", "b"))
        assertEquals("b_a", BlockReport.blockId("b", "a"))
        assertEquals("a_b", BlockReport.reportId("a", "b"))
    }

    @Test
    fun youCannotBlockOrReportYourselfOrNobody() {
        assertFalse(BlockReport.isValidTarget("a", "a"))
        assertFalse(BlockReport.isValidTarget(null, "a"))
        assertFalse(BlockReport.isValidTarget("a", ""))
        assertTrue(BlockReport.isValidTarget("a", "b"))
    }

    @Test
    fun notesAreTrimmedAndCutToTheRulesLimit() {
        assertEquals("rude", BlockReport.cleanNote("  rude \n"))
        assertEquals("", BlockReport.cleanNote(null))
        assertEquals(BlockReport.MAX_NOTE_LENGTH, BlockReport.cleanNote("x".repeat(900)).length)
    }

    @Test
    fun namesAreNeverBlankAndNeverTooLong() {
        assertEquals("Unknown", BlockReport.cleanName("   "))
        assertEquals("Unknown", BlockReport.cleanName(null))
        assertEquals(BlockReport.MAX_NAME_LENGTH, BlockReport.cleanName("n".repeat(200)).length)
        assertEquals("Rafi", BlockReport.cleanName(" Rafi "))
    }

    @Test
    fun theOtherPersonIsFoundFromTheFriendshipPairId() {
        assertEquals("zed", BlockReport.otherUidOfPair("abc_zed", "abc"))
        assertEquals("abc", BlockReport.otherUidOfPair("abc_zed", "zed"))
        assertNull(BlockReport.otherUidOfPair("abc_zed", "someoneElse"))
        assertNull(BlockReport.otherUidOfPair("abc", "abc"))
        assertNull(BlockReport.otherUidOfPair("abc_zed", null))
    }

    @Test
    fun blockedPeopleAreHiddenFromAnyList() {
        data class P(val uid: String)
        val people = listOf(P("a"), P("b"), P("c"))
        assertEquals(listOf(P("a"), P("c")), BlockReport.hideBlocked(people, setOf("b")) { it.uid })
        assertEquals(people, BlockReport.hideBlocked(people, emptySet()) { it.uid })
    }

    @Test
    fun everyReasonHasAnIdTheRulesAccept() {
        val ids = BlockReport.Reason.values().map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(ids.containsAll(listOf("harassment", "spam", "inappropriate", "impersonation", "other")))
        assertEquals(setOf("friend", "message", "request", "leaderboard"), BlockReport.Source.values().map { it.id }.toSet())
    }

    @Test
    fun everyReportResultHasAMessage() {
        BlockReport.ReportResult.values().forEach { assertTrue(BlockReport.message(it).isNotBlank()) }
    }
}
