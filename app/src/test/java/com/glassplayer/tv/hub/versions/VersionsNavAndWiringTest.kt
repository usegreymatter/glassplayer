package com.glassplayer.tv.hub.versions

import com.glassplayer.tv.SwitchableSource
import com.glassplayer.tv.hub.versions.VersionTestFixtures.items500
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionsNavAndWiringTest {

    private fun fullRows(): List<VersionsRow> {
        val items = items500()
        return VersionsRows.build(items, VersionPicker.pick(items), VersionsViewMode.FULL, VersionFilterState.DEFAULT, emptySet())
    }

    @Test
    fun defaultModeIsSimpleWithThreePicksAndOneSeeAll() {
        assertEquals(VersionsViewMode.SIMPLE, VersionsViewMode.DEFAULT)
        assertEquals(VersionsViewMode.SIMPLE, VersionsViewMode.parse(null))
        assertEquals(VersionsViewMode.SIMPLE, VersionsViewMode.parse("garbage"))
        val items = items500()
        val rows = VersionsRows.build(items, VersionPicker.pick(items), VersionsViewMode.SIMPLE, VersionFilterState.DEFAULT, emptySet())
        assertTrue(rows.size in 2..4)
        assertTrue(rows.last() is VersionsRow.SeeAll)
        assertEquals(items.size, (rows.last() as VersionsRow.SeeAll).total)
        assertTrue(rows.none { it is VersionsRow.Chips })
    }

    @Test
    fun fullModeStartsWithChipsThenHeaders() {
        val rows = fullRows()
        assertTrue(rows.first() is VersionsRow.Chips)
        assertTrue(rows[1] is VersionsRow.Header)
    }

    @Test
    fun leftJumpsToGroupHeaderAndDownJumpsToNextHeader() {
        val rows = fullRows()
        val firstEntry = rows.indexOfFirst { it is VersionsRow.Entry }
        val left = VersionsNav.leftTarget(rows, firstEntry)!!
        assertTrue(rows[left] is VersionsRow.Header)
        assertNull(VersionsNav.leftTarget(rows, left))
        val lastOfGroup = (firstEntry until rows.size).first { rows.getOrNull(it + 1) !is VersionsRow.Entry }
        val down = VersionsNav.downTarget(rows, lastOfGroup)
        if (down != null) assertTrue(rows[down] is VersionsRow.Header)
        // a non-last row lets normal focus movement happen
        if (rows.getOrNull(firstEntry + 1) is VersionsRow.Entry) assertNull(VersionsNav.downTarget(rows, firstEntry))
    }

    @Test
    fun pagingClampsAndPageKeysMap() {
        val rows = fullRows()
        assertEquals(rows.lastIndex, VersionsNav.pageTarget(rows, rows.lastIndex - 1, 1, 50))
        assertEquals(0, VersionsNav.pageTarget(rows, 2, -1, 50))
        assertEquals(1, VersionsNav.pageDirection(android.view.KeyEvent.KEYCODE_PAGE_DOWN))
        assertEquals(-1, VersionsNav.pageDirection(android.view.KeyEvent.KEYCODE_CHANNEL_UP))
        assertEquals(0, VersionsNav.pageDirection(android.view.KeyEvent.KEYCODE_DPAD_DOWN))
    }

    @Test
    fun focusIsRestoredWhenTheFocusedRowVanishes() {
        val rows = fullRows()
        assertEquals("chips", VersionsNav.restoreKey("item:gone", rows))
        assertEquals("chip:sort", VersionsNav.restoreKey("chip:sort", rows, setOf("chip:sort")))
        assertNull(VersionsNav.restoreKey("x", emptyList()))
    }

    @Test
    fun wakeKeyIsSwallowedOnceAndOkStillOpensTheTitle() {
        val gate = ScreensaverWakeGate()
        assertFalse(gate.swallowsWakeKey(isKeyDown = true, screensaverShowing = false, isOkKey = false))
        assertTrue(gate.swallowsWakeKey(isKeyDown = true, screensaverShowing = true, isOkKey = false))
        assertFalse(gate.swallowsWakeKey(isKeyDown = true, screensaverShowing = true, isOkKey = false))
        assertFalse(gate.swallowsWakeKey(isKeyDown = false, screensaverShowing = true, isOkKey = false))
        val okGate = ScreensaverWakeGate()
        assertFalse(okGate.swallowsWakeKey(isKeyDown = true, screensaverShowing = true, isOkKey = true))
    }

    @Test
    fun playerPickMapsBackToTheSwitchableSourceExceptTheActiveOne() {
        val a = SwitchableSource("a", "A", "1080p", "5 GB", "DD5.1")
        val b = SwitchableSource("b", "B", "2160p HDR10", "40 GB", "TrueHD")
        assertEquals(b, sourceToSwitch(listOf(a, b), "b", "a"))
        assertNull(sourceToSwitch(listOf(a, b), "a", "a"))
        assertNull(sourceToSwitch(listOf(a, b), "zzz", "a"))
    }
}
