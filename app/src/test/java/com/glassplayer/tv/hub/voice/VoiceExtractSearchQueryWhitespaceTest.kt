package com.glassplayer.tv.hub.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceExtractSearchQueryWhitespaceTest {

    @Test
    fun collapsesMultiSpaceSearchForPrefix() {
        assertEquals("Dune", LocalVoiceCommandParser.extractSearchQuery("search   for   Dune"))
    }

    @Test
    fun collapsesTabAndMultiSpaceFindMePrefix() {
        assertEquals(
            "The Godfather",
            LocalVoiceCommandParser.extractSearchQuery("find\t\tme   The Godfather")
        )
    }

    @Test
    fun collapsesMultiSpaceLookUpPrefix() {
        assertEquals(
            "Christopher Nolan",
            LocalVoiceCommandParser.extractSearchQuery("look   up   Christopher Nolan")
        )
    }

    @Test
    fun collapsesMultiSpacePlayPrefix() {
        assertEquals("Inception", LocalVoiceCommandParser.extractSearchQuery("play    Inception"))
    }

    @Test
    fun prefixOnlyTranscriptFallsBackToCollapsedOriginal() {
        assertEquals("search", LocalVoiceCommandParser.extractSearchQuery("search   "))
        assertEquals("play", LocalVoiceCommandParser.extractSearchQuery("  play\t"))
    }

    @Test
    fun preservesOriginalCasingAfterCollapsingWhitespace() {
        assertEquals(
            "The Dark Knight",
            LocalVoiceCommandParser.extractSearchQuery("SEARCH   FOR   The Dark Knight")
        )
    }
}
