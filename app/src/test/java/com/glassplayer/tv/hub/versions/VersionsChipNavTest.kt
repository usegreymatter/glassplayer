package com.glassplayer.tv.hub.versions

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.unit.LayoutDirection
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** UP from the first list row reaches the chip strip, and LEFT/RIGHT walk it. */
class VersionsChipNavTest {
    private val chips = listOf("chip:simple", "chip:sort", "chip:4k")

    private fun source(name: String): String =
        listOf("", "app/").map { File("${it}src/main/java/com/glassplayer/tv/hub/versions/$name") }
            .first { it.isFile }.readText()

    @Test
    fun upFromTheRowUnderTheStripGoesToTheChips() {
        val rows = listOf(VersionsRow.Chips, VersionsRow.NoMatch, VersionsRow.NoMatch)
        assertTrue(VersionsChipNav.isFirstRowUnderChips(rows, 1))
        assertFalse(VersionsChipNav.isFirstRowUnderChips(rows, 2))
        assertFalse("no strip in Simple view", VersionsChipNav.isFirstRowUnderChips(listOf(VersionsRow.SeeAll(3)), 1))
        assertEquals(
            RowKeyAction.TO_CHIPS,
            rowKeyAction(Key.DirectionUp, LayoutDirection.Ltr, false, false, underChips = true)
        )
        assertEquals(RowKeyAction.PASS, rowKeyAction(Key.DirectionUp, LayoutDirection.Ltr, false, false))
    }

    @Test
    fun leftAndRightWalkTheChipsInReadingOrder() {
        fun go(from: String, key: Key, dir: LayoutDirection = LayoutDirection.Ltr) =
            VersionsChipNav.neighbour(chips, from, key, dir)
        assertEquals("chip:simple", go("chip:sort", Key.DirectionLeft))
        assertEquals("chip:4k", go("chip:sort", Key.DirectionRight))
        assertEquals("chip:4k", go("chip:sort", Key.DirectionLeft, LayoutDirection.Rtl))
        assertEquals("chip:simple", go("chip:sort", Key.DirectionRight, LayoutDirection.Rtl))
        assertNull("end of the strip", go("chip:simple", Key.DirectionLeft))
        assertNull(go("chip:4k", Key.DirectionRight))
        assertNull(go("chip:sort", Key.DirectionDown))
        assertNull(go("chip:gone", Key.DirectionRight))
    }

    @Test
    fun rowsAndChipsAreWiredToTheMoves() {
        val panel = source("VersionsPanel.kt")
        assertTrue(panel.contains("launchFocus(VersionsRow.KEY_CHIPS)"))
        assertTrue(panel.contains("VersionsChipNav.neighbour("))
        assertTrue(source("VersionsRowViews.kt").contains("panel.onChipKey(it, focusKey)"))
    }
}
