package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.versions.safeScrollDistance
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** TV focus scrolling must not push the detail title art off the top of a 1080p screen (960x540dp). */
class DetailHeroScrollTest {
    private val container = 540f
    private val inset = 27f

    /** The TV platform rule: the focused item's leading edge goes to 30% of the height. */
    private fun scroll(offset: Float, size: Float): Float =
        safeScrollDistance(offset - 0.3f * container, offset, size, container, inset)

    @Test
    fun scrollingForTheWholeHeroKeepsTheTop() {
        // The Play pill alone would scroll the list down, past the title at the top of the hero.
        assertTrue(scroll(offset = 300f, size = 40f) > 0f)
        // The whole hero (at the list top) only ever asks to scroll back up.
        for (top in listOf(28f, 66f)) assertTrue(scroll(offset = top, size = 330f) <= 0f)
    }

    @Test
    fun detailHeroRowRequestsItsWholeBounds() {
        val root = listOf(File("src/main/java/com/glassplayer/tv"), File("app/src/main/java/com/glassplayer/tv"))
            .first { it.isDirectory }
        val detail = File(root, "hub/ui/HubDetailScreen.kt").readText()
        assertTrue(detail.contains("Modifier.fillMaxWidth().wholeBoundsIntoView()"))
    }
}
