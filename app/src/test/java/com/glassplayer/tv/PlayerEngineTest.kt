package com.glassplayer.tv

import org.junit.Assert.*
import org.junit.Test

class PlayerEngineTest {
    @Test fun cleansReleaseNames() {
        for (tag in listOf("MULTI", "TRUEFRENCH", "VFF", "VOSTFR", "10bit", "DDP5.1", "Atmos")) {
            assertEquals("Up", cleanTitle("Up.$tag.mkv"))
        }
        assertEquals("Atmosphere", cleanTitle("Atmosphere.mp4"))
        assertEquals("", cleanTitle("https://example.org/token"))
    }

    @Test fun filtersAliasesAndKeepsExternalTracks() {
        val english = MediaTrack(1, "sub", "", "eng", "")
        val french = english.copy(id = 2, lang = "fra")
        val external = french.copy(id = 3, external = true)
        assertEquals(listOf(english, external), filterTracksByLanguage(listOf(english, french, external), setOf("en")))
        assertEquals(listOf(french), filterTracksByLanguage(listOf(french), setOf("en")))
    }

    @Test fun togglesAndClearsLanguages() {
        val picks = toggledLanguages(setOf("en"), "ar")
        assertEquals(setOf("en", "ar"), picks)
        assertEquals(setOf("ar"), toggledLanguages(picks, "en"))
        assertTrue(toggledLanguages(picks, null).isEmpty())
        assertEquals(picks, toggledLanguages(picks, "unknown"))
    }

    @Test fun formatsLanguageFilter() {
        assertEquals("All Languages", formatLanguageFilter(emptySet()))
        assertEquals("EN · AR", formatLanguageFilter(setOf("ar", "en")))
        assertEquals("EN · AR +2", formatLanguageFilter(setOf("ar", "en", "fr", "es")))
    }

    @Test fun parsesContentDisposition() {
        assertEquals("Movie; Part 2.mkv", MkvProbe.dispositionFilename("attachment; filename=\"Movie; Part 2.mkv\""))
        assertEquals("Café+A.mkv", MkvProbe.dispositionFilename("attachment; filename=a.mkv; filename*=UTF-8''Caf%C3%A9+A.mkv"))
        assertEquals("plain.mkv", MkvProbe.dispositionFilename("attachment; filename*=UTF-8''%ZZ; filename=plain.mkv"))
        assertNull(MkvProbe.dispositionFilename(null))
    }
}
