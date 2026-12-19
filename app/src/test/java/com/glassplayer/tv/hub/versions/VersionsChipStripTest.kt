package com.glassplayer.tv.hub.versions

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The chip strip is an ordinary first row of the list, so plain D-pad focus search walks into and along it. */
class VersionsChipStripTest {
    private fun source(name: String): String =
        listOf("", "app/").map { File("${it}src/main/java/com/glassplayer/tv/hub/versions/$name") }
            .first { it.isFile }.readText()

    @Test
    fun theStripScrollsWithTheRowsAndHasNoKeyHandlingOfItsOwn() {
        val views = source("VersionsRowViews.kt")
        assertFalse(views.contains("stickyHeader"))
        assertTrue(views.contains("VersionsRow.Chips -> VersionsChipStrip(panel)"))
        val strip = views.substringAfter("internal fun VersionsChipStrip")
        assertFalse(strip.contains("onPreviewKeyEvent"))
        assertFalse(strip.contains("LazyRow"))
        assertTrue(strip.contains(".horizontalScroll("))
        assertTrue(strip.contains(".reach(\"version_chip_\$key\")"))
    }
}
