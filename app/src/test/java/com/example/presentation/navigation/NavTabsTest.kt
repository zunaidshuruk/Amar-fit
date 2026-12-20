package com.example.presentation.navigation

import org.junit.Assert.assertEquals
import org.junit.Test

class NavTabsTest {

    @Test
    fun testParse() {
        assertEquals(NavTabs.DEFAULT_BAR, NavTabs.parse(null))
        assertEquals(NavTabs.DEFAULT_BAR, NavTabs.parse(""))
        assertEquals(NavTabs.DEFAULT_BAR, NavTabs.parse("junk,foo"))
        assertEquals(listOf("sleep", "friends", "health"), NavTabs.parse("sleep, FRIENDS ,sleep,health,nutrition,fitness"))
    }

    @Test
    fun testToCsv() {
        assertEquals("sleep,health", NavTabs.toCsv(listOf("sleep", "health")))
    }

    @Test
    fun testHidden() {
        assertEquals(listOf("sleep", "mind_body", "friends", "settings"), NavTabs.hidden(NavTabs.DEFAULT_BAR))
    }

    @Test
    fun testToggle() {
        assertEquals(listOf("nutrition", "health"), NavTabs.toggle(NavTabs.DEFAULT_BAR, "fitness"))
        assertEquals(NavTabs.DEFAULT_BAR, NavTabs.toggle(NavTabs.DEFAULT_BAR, "sleep")) // bar full
        assertEquals(listOf("fitness"), NavTabs.toggle(listOf("fitness"), "fitness")) // never empty
        assertEquals(listOf("fitness", "sleep"), NavTabs.toggle(listOf("fitness"), "sleep"))
        assertEquals(listOf("fitness"), NavTabs.toggle(listOf("fitness"), "unknown"))
    }

    @Test
    fun testMindBodyIsChooseable() {
        assertEquals(listOf("mind_body", "health"), NavTabs.toggle(listOf("mind_body"), "health"))
        assertEquals(listOf("sleep", "mind_body"), NavTabs.parse("sleep,mind_body"))
    }

    @Test
    fun testTabRoutes() {
        assertEquals(true, NavTabs.isTabRoute("today"))
        assertEquals(true, NavTabs.isTabRoute("mind_body"))
        assertEquals(true, NavTabs.isTabRoute("settings"))
        assertEquals(false, NavTabs.isTabRoute("profile"))
        assertEquals(false, NavTabs.isTabRoute(null))
        assertEquals(true, NavTabs.showsTopBar("health"))
        assertEquals(true, NavTabs.showsTopBar("mind_body"))
        assertEquals(false, NavTabs.showsTopBar("friends"))
        assertEquals(false, NavTabs.showsTopBar("settings"))
    }

    @Test
    fun testMove() {
        val bar = listOf("fitness", "nutrition", "health")
        assertEquals(listOf("fitness", "health", "nutrition"), NavTabs.moveUp(bar, "health"))
        assertEquals(bar, NavTabs.moveUp(bar, "fitness")) // first item
        assertEquals(listOf("nutrition", "fitness", "health"), NavTabs.moveDown(bar, "fitness"))
        assertEquals(bar, NavTabs.moveDown(bar, "health")) // last item
    }

    @Test
    fun testDmRouteEncodingAndAllowlist() {
        val slashed = NavTabs.dmRoute("u1_u2", "Ali / Khan?x=1")
        org.junit.Assert.assertTrue(NavTabs.isAllowedNotificationRoute(slashed))
        org.junit.Assert.assertFalse(slashed.removePrefix("dm/u1_u2/").contains("/"))

        val longName = "Amina " + "x/".repeat(50)
        val encodedLong = NavTabs.dmRoute("pair_123", longName)
        org.junit.Assert.assertTrue(NavTabs.isAllowedNotificationRoute(encodedLong))
        org.junit.Assert.assertTrue(encodedLong.removePrefix("dm/pair_123/").length <= 80)
        org.junit.Assert.assertFalse(encodedLong.endsWith("%"))
        org.junit.Assert.assertFalse(Regex(".*%[0-9A-Fa-f]$").matches(encodedLong))
    }
}
