package com.glassplayer.tv.hub.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.unit.LayoutDirection
import com.glassplayer.tv.hub.versions.VersionsText
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class RtlMirroringTest {
    private fun main(rel: String): String =
        listOf(File("src/main/java/com/glassplayer/tv/hub/$rel"), File("app/src/main/java/com/glassplayer/tv/hub/$rel"))
            .first { it.isFile }.readText()

    @Test
    fun startwardKeyIsTheOppositeOfEndwardKey() {
        assertEquals(Key.DirectionLeft, startwardKey(rtl = false))
        assertEquals(Key.DirectionRight, startwardKey(rtl = true))
    }

    @Test
    fun gradientStopZeroSitsOnTheStartEdge() {
        assertEquals(0f to Float.POSITIVE_INFINITY, startToEndX(LayoutDirection.Ltr))
        assertEquals(Float.POSITIVE_INFINITY to 0f, startToEndX(LayoutDirection.Rtl))
    }

    @Test
    fun chevronsAreBidiMirroredGlyphsSoTheyAreNeverSwappedByHand() {
        assertEquals("\u203A", VersionsText.FORWARD_CHEVRON)
        assertEquals("\u2039", VersionsText.BACK_CHEVRON)
        assertEquals(true, Character.isMirrored(VersionsText.FORWARD_CHEVRON.single()))
        assertEquals(true, Character.isMirrored(VersionsText.BACK_CHEVRON.single()))
    }

    @Test
    fun searchBarFocusLinksFollowTheLayoutDirection() {
        val search = listOf("HubSearchScreen", "SearchHeader", "SearchFilterRow", "SearchResults")
            .joinToString("\n") { main("ui/$it.kt") }
        assertFalse(Regex("\\b(left|right) = (searchFieldFocus|clearButtonFocus|voiceMicFocus|focus\\.|FocusRequester)").containsMatchIn(search))
        assertFalse(search.contains("Key.DirectionRight ->"))
        assertFalse(search.contains("Key.DirectionLeft ->"))
    }
}
