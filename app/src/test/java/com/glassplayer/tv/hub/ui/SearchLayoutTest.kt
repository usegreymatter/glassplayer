package com.glassplayer.tv.hub.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchLayoutTest {

    /** 1920x1080 and 1280x720 TVs, and 1080p with the largest TV safe margin (28 dp a side). */
    private val tvScreens = listOf(960f to 540f, 961f to 541f, 904f to 484f)

    @Test
    fun headerTakesAtMost22PercentOfATvScreen() {
        tvScreens.forEach { (width, height) ->
            val layout = searchGridLayout(width, height)
            assertTrue("$width x $height: ${layout.headerHeight / height}", layout.headerHeight / height <= 0.22f)
        }
    }

    @Test
    fun a1080pScreenFitsSixColumnsAndTwoAndAHalfRows() {
        val layout = searchGridLayout(960f, 540f)
        assertEquals(6, layout.columns)
        val width = 2 * layout.sidePad + 6 * layout.cellWidth + 5 * SearchDimens.COLUMN_GAP
        assertTrue("columns need $width dp", width <= 960f)
        assertTrue(layout.posterWidth <= layout.cellWidth)
        val viewport = 540f - layout.headerHeight - SearchDimens.GRID_TOP
        assertTrue("two full rows", 2 * layout.rowHeight + SearchDimens.ROW_GAP <= viewport)
        assertTrue("and half a poster", 2 * layout.rowPitch + 0.5f * layout.posterHeight <= viewport)
    }

    @Test
    fun largeTextAndSafeMarginStillShowTwoFullRows() {
        val layout = searchGridLayout(904f, 484f, fontScale = 1.3f)
        val viewport = 484f - layout.headerHeight - SearchDimens.GRID_TOP
        assertEquals(6, layout.columns)
        assertTrue(2 * layout.rowHeight + SearchDimens.ROW_GAP <= viewport)
    }

    @Test
    fun phonesKeepThreeWidthBoundColumns() {
        val layout = searchGridLayout(392f, 800f)
        assertEquals(3, layout.columns)
        assertEquals(layout.cellWidth, layout.posterWidth, 1f)
    }

    @Test
    fun focusScrollRestsTheRowOnARowBoundary() {
        val top = 6f
        val pitch = 182f
        val size = 172f
        val container = 436f
        fun distance(offset: Float) = searchRowScrollDistance(offset, size, container, top, pitch)

        assertEquals("first row stays", 0f, distance(top), 0.01f)
        assertEquals("second row stays", 0f, distance(top + pitch), 0.01f)
        assertEquals("third row: scroll by exactly one row", pitch, distance(top + 2 * pitch), 0.01f)
        assertEquals("row above: comes to the top", -pitch, distance(top - pitch), 0.01f)
        // Halfway through the animation the target must not move, or the scroll stops with a cut row on top.
        assertEquals(pitch / 2, distance(top + 1.5f * pitch), 0.01f)
        assertEquals(-pitch / 2, distance(top - pitch / 2), 0.01f)
    }

    @Test
    fun aViewportWithRoomForOneRowPinsTheFocusedRowToTheTop() {
        assertEquals(182f, searchRowScrollDistance(188f, 172f, 260f, 6f, 182f), 0.01f)
    }

    @Test
    fun bottomPaddingLetsTheLastRowsRestAligned() {
        val layout = searchGridLayout(960f, 540f)
        val grid = 540f - layout.headerHeight
        val contentBelowSecondLast = SearchDimens.GRID_TOP + layout.rowPitch + layout.rowHeight + layout.bottomPad(grid)
        assertTrue(contentBelowSecondLast >= grid)
    }
}
