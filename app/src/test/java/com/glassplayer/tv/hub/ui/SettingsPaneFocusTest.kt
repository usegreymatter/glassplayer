package com.glassplayer.tv.hub.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Settings D-pad contract. The mapping is pure; the source checks prove the screen is wired to it. */
class SettingsPaneFocusTest {
    private fun ui(name: String): String =
        listOf(File("src/main/java/com/glassplayer/tv/hub/ui/$name"), File("app/src/main/java/com/glassplayer/tv/hub/ui/$name"))
            .first { it.isFile }.readText()

    @Test
    fun chainLinksNeighboursAndStopsAtBothEnds() {
        val chain = paneChain(listOf("primary", "status", "reset"))
        assertEquals(PaneLink(null, "status"), chain["primary"])
        assertEquals(PaneLink("primary", "reset"), chain["status"])
        assertEquals(PaneLink("status", null), chain["reset"])
        assertEquals(PaneLink<String>(null, null), paneChain(listOf("only"))["only"])
        assertTrue(paneChain(emptyList<String>()).isEmpty())
    }

    @Test
    fun onlyTheStartwardKeyLeavesAPaneForTheSidebar() {
        fun exits(rtl: Boolean) = PaneMove.entries.associateWith { paneExit(it, rtl, sidebarAbove = false) }
        val ltr = mapOf(
            PaneMove.UP to PaneExit.STAY, PaneMove.DOWN to PaneExit.STAY,
            PaneMove.LEFT to PaneExit.SIDEBAR, PaneMove.RIGHT to PaneExit.STAY,
            PaneMove.OTHER to PaneExit.DEFAULT
        )
        assertEquals(ltr, exits(rtl = false))
        assertEquals(ltr + (PaneMove.LEFT to PaneExit.STAY) + (PaneMove.RIGHT to PaneExit.SIDEBAR), exits(rtl = true))
    }

    @Test
    fun compactChipRowAboveThePaneStaysReachable() {
        PaneMove.entries.forEach { assertEquals(PaneExit.DEFAULT, paneExit(it, rtl = false, sidebarAbove = true)) }
    }

    @Test
    fun everyPaneIsHostedUnderTheContract() {
        val screen = ui("HubSettingsScreen.kt")
        val body = screen.substringAfter("val paneBody").substringBefore("val activePaneContent")
        listOf("SetupQrPane(", "ProfilesPinPane(", "AccountsAddonsPane(", "PlaybackAppPane(").forEach {
            assertTrue(it, body.contains(it))
        }
        assertTrue(screen.contains("SettingsPaneHost(activeSidebarFocus, isCompact, paneBody)"))
        assertEquals("paneBody is only drawn through the host", 2, Regex("""\bpaneBody\b""").findAll(screen).count())
    }

    @Test
    fun sidebarNamesItsVerticalNeighbours() {
        assertTrue(ui("HubSettingsScreen.kt").contains(".paneChainItem(sidebarChain.getValue("))
    }

    /** The host owns the one pane-to-sidebar rule; a control that names its own neighbour is a second rule. */
    @Test
    fun paneControlsHaveNoFocusWiringOfTheirOwn() {
        listOf(
            "HubSettingsPlaybackPane.kt", "SettingsEverydayRows.kt", "SettingsLookRows.kt",
            "SettingsPhoneHeader.kt", "SettingsPhoneLink.kt"
        ).forEach { assertFalse(it, ui(it).contains("focusProperties")) }
        assertFalse(ui("HubSettingsScreen.kt").contains("focusProperties"))
    }
}
