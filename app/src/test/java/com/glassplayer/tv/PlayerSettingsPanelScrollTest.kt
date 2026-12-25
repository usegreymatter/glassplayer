package com.glassplayer.tv

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guard for the viewport-aware player settings scroll: it must wait only for the list to have
 * visible rows, never use revealItem, and only scroll when the focused row is off screen.
 */
class PlayerSettingsPanelScrollTest {

    private fun panelSource(): String {
        val userDir = System.getProperty("user.dir") ?: "."
        val candidates = listOf(
            "src/main/java/com/glassplayer/tv/PlayerSettingsPanel.kt",
            "app/src/main/java/com/glassplayer/tv/PlayerSettingsPanel.kt",
        ).map { File(userDir, it) }
        val file = candidates.firstOrNull { it.isFile }
            ?: error("PlayerSettingsPanel.kt not found under $userDir")
        return file.readText()
    }

    @Test
    fun emptyListReturnsNoTarget() {
        assertNull(computeViewportScrollTarget(focusItem = 0, visibleIndices = emptyList(), totalItems = 0))
        assertNull(computeViewportScrollTarget(focusItem = 2, visibleIndices = listOf(0, 1), totalItems = 0))
    }

    @Test
    fun invalidOrEmptyVisibleReturnsNoTarget() {
        assertNull(computeViewportScrollTarget(focusItem = -1, visibleIndices = listOf(0, 1), totalItems = 5))
        assertNull(computeViewportScrollTarget(focusItem = 5, visibleIndices = listOf(0, 1), totalItems = 5))
        assertNull(computeViewportScrollTarget(focusItem = 2, visibleIndices = emptyList(), totalItems = 5))
    }

    @Test
    fun alreadyVisibleReturnsNoTarget() {
        assertNull(computeViewportScrollTarget(focusItem = 3, visibleIndices = listOf(2, 3, 4), totalItems = 8))
        assertNull(computeViewportScrollTarget(focusItem = 2, visibleIndices = listOf(2, 3, 4), totalItems = 8))
        assertNull(computeViewportScrollTarget(focusItem = 4, visibleIndices = listOf(2, 3, 4), totalItems = 8))
    }

    @Test
    fun aboveViewportScrollsToFocusItem() {
        assertEquals(1, computeViewportScrollTarget(focusItem = 1, visibleIndices = listOf(4, 5, 6), totalItems = 10))
        assertEquals(0, computeViewportScrollTarget(focusItem = 0, visibleIndices = listOf(3, 4), totalItems = 10))
    }

    @Test
    fun belowViewportAlignsFocusWithBottomVisibleRow() {
        assertEquals(7, computeViewportScrollTarget(focusItem = 9, visibleIndices = listOf(4, 5, 6), totalItems = 10))
        assertEquals(3, computeViewportScrollTarget(focusItem = 5, visibleIndices = listOf(2, 3, 4), totalItems = 8))
    }

    @Test
    fun sourceWaitsForVisibleItemsWithEmptyGuard() {
        val src = panelSource()
        assertTrue(src.contains("LaunchedEffect(focusItem, items.size)"))
        assertTrue(src.contains("if (items.isEmpty()) return@LaunchedEffect"))
        assertTrue(src.contains("snapshotFlow { listState.layoutInfo.visibleItemsInfo.isNotEmpty() }.first { it }"))
        assertTrue(src.contains("computeViewportScrollTarget("))
        assertTrue(src.contains("listState.animateScrollToItem(target)"))
        assertTrue(!src.contains("revealItem"))
        assertTrue(!src.contains("focusItem - 4"))
    }
}
