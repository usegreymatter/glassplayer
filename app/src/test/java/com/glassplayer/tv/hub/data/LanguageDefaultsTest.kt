package com.glassplayer.tv.hub.data

import com.glassplayer.tv.PlayerPrefs
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LanguageDefaultsTest {

    private val offered = PlayerPrefs.SUBTITLE_LANGUAGE_CODES

    @Test
    fun unchosenSubtitles_followTheUiLanguage_elseEnglish() {
        assertEquals("ar", defaultSubtitleLang("ar", offered))
        assertEquals("en", defaultSubtitleLang("en", offered))
        assertEquals("en", defaultSubtitleLang("nl", offered))
        assertEquals("en", defaultSubtitleLang("", offered))
    }

    @Test
    fun englishBacksUpOnlyTheUnchosenDefault() {
        assertEquals("en", subtitleFallbackLang(userChose = false, preferred = "ar"))
        assertNull(subtitleFallbackLang(userChose = false, preferred = "en"))
        assertNull(subtitleFallbackLang(userChose = true, preferred = "ar"))
    }

    @Test
    fun unchosenAudio_isUiLanguageThenOriginal() {
        assertEquals(listOf("ar", "ja"), audioLanguageOrder(null, "ar", "ja"))
        assertEquals(listOf("en"), audioLanguageOrder(null, "en", "en"))
        assertEquals(listOf("ar"), audioLanguageOrder(null, "ar", null))
        assertEquals(listOf("ar"), audioLanguageOrder(null, "ar", ""))
    }

    @Test
    fun aChosenAudioLanguageWins() {
        assertEquals(listOf("fr"), audioLanguageOrder("fr", "ar", "ja"))
        assertEquals(emptyList<String>(), audioLanguageOrder("orig", "ar", "ja"))
    }

    @Test
    fun download_fallsBackToTheNextLanguageOnlyWhenTheFirstFails() = runBlocking {
        val file = File.createTempFile("sub", ".srt").apply { deleteOnExit() }
        val asked = mutableListOf<String>()
        val got = firstDownloaded(listOf("ar", "en")) { lang -> asked += lang; file.takeIf { lang == "en" } }
        assertEquals(file to "en", got)
        assertEquals(listOf("ar", "en"), asked)

        asked.clear()
        assertEquals(file to "ar", firstDownloaded(listOf("ar", "en")) { lang -> asked += lang; file })
        assertEquals(listOf("ar"), asked)
        assertNull(firstDownloaded(listOf("ar")) { null })
    }
}
