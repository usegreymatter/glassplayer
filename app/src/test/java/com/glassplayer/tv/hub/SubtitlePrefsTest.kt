package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.effectiveSubtitleFetchLang
import com.glassplayer.tv.hub.data.normalizeSubtitlePref
import com.glassplayer.tv.hub.data.warmedSubtitleKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubtitlePrefsTest {

    @Test
    fun normalize_acceptsOffAndTwoLetterCodes() {
        assertEquals("off", normalizeSubtitlePref("off"))
        assertEquals("off", normalizeSubtitlePref("  OFF "))
        assertEquals("ar", normalizeSubtitlePref("AR"))
        assertEquals("en", normalizeSubtitlePref(" en "))
    }

    @Test
    fun normalize_rejectsInvalid() {
        assertNull(normalizeSubtitlePref(null))
        assertNull(normalizeSubtitlePref(""))
        assertNull(normalizeSubtitlePref("eng"))
        assertNull(normalizeSubtitlePref("e1"))
        assertNull(normalizeSubtitlePref("orig"))
    }

    @Test
    fun fetchLang_nullWhenOffOrAutoDownloadDisabled() {
        assertNull(effectiveSubtitleFetchLang("off", autoDownload = true))
        assertNull(effectiveSubtitleFetchLang("en", autoDownload = false))
        assertNull(effectiveSubtitleFetchLang("garbage", autoDownload = true))
        assertNull(effectiveSubtitleFetchLang(null, autoDownload = true))
    }

    @Test
    fun fetchLang_returnsLanguageWhenEnabled() {
        assertEquals("ar", effectiveSubtitleFetchLang("AR", autoDownload = true))
    }

    @Test
    fun warmedKey_includesLanguageAndEpisode() {
        val en = warmedSubtitleKey("tv", 1399, 1, 2, "en")
        val ar = warmedSubtitleKey("tv", 1399, 1, 2, "ar")
        assertNotEquals(en, ar)
        assertNotEquals(en, warmedSubtitleKey("tv", 1399, 1, 3, "en"))
        assertNotEquals(en, warmedSubtitleKey("movie", 1399, 1, 2, "en"))
        assertEquals(en, warmedSubtitleKey("TV", 1399, 1, 2, " EN "))
    }

    @Test
    fun warmedKey_movieUsesZeroSeasonEpisode() {
        assertEquals("movie:42:0:0:en", warmedSubtitleKey("movie", 42, null, null, "en"))
    }
}
