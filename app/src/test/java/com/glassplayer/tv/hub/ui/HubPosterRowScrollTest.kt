package com.glassplayer.tv.hub.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A poster row never scrolls for a fully visible card, and the player pills keep their focus outline. */
class HubPosterRowScrollTest {
    private fun scroll(offset: Float) = rowScrollDistance(offset, size = 112f, container = 960f, inset = 48f)

    @Test
    fun visibleCardsDoNotScrollTheRow() {
        // First card, a card past the TV pivot, and the last position that still fits.
        listOf(48f, 432f, 800f).forEach { assertEquals(0f, scroll(it), 0f) }
    }

    @Test
    fun cardsOutsideTheInsetsScrollJustEnough() {
        assertEquals(88f, scroll(888f), 0f)
        assertEquals(-128f, scroll(-80f), 0f)
    }

    @Test
    fun playerSheetPillsUseFillFocusNotOutline() {
        val candidates = listOf(File("src/main/java/com/glassplayer/tv"), File("app/src/main/java/com/glassplayer/tv"))
        val sheets = File(candidates.first { it.isDirectory }, "PlayerSheets.kt").readText()
        assertTrue("PlayerSheets must not use the outline-widening focus", !sheets.contains("HubFocus.OutlineWidth"))
        assertTrue("PlayerSheets must use fill focus", sheets.contains("rememberPlayerFocus"))
    }
}
