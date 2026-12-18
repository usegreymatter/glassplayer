package com.glassplayer.tv

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** One language mapping feeds LANGUAGE_OPTIONS, the HUD pills, the sound-track list and the Settings row. */
class LanguageNamesTest {
    @Test fun languageOptionAliases_comeFromTheSharedMapping() {
        fun aliases(code: String) = LANGUAGE_OPTIONS.first { it.code == code }.aliases
        assertEquals(setOf("en", "eng", "english"), aliases("en"))
        assertEquals(setOf("fr", "fra", "fre", "french"), aliases("fr"))
        assertEquals(setOf("de", "deu", "ger", "german"), aliases("de"))
        assertEquals(setOf("zh", "zho", "chi", "chinese"), aliases("zh"))
        // Every 3-letter alias maps back to its option's own code through the one table.
        LANGUAGE_OPTIONS.forEach { option ->
            option.aliases.filter { it.length == 3 && it != option.label.lowercase(Locale.ROOT) }
                .forEach { assertEquals(option.code, ISO_639_2_TO_1[it]) }
        }
    }

    @Test fun displayName_handlesTwoAndThreeLetterCodes() {
        assertEquals("English", languageDisplayName("eng", Locale.US))
        assertEquals("English", languageDisplayName("en-US", Locale.US))
        assertEquals("Arabic", languageDisplayName("ara", Locale.US))
        assertEquals("", languageDisplayName("und", Locale.US))
        assertEquals("", languageDisplayName("", Locale.US))
        assertEquals("", languageDisplayName(null, Locale.US))
    }

    @Test fun friendlyAudioTrack_usesTheSameNames_evenForLanguagesOutsideTheFilterList() {
        fun title(lang: String) = formatFriendlyAudioTrack(
            MediaTrack(id = 1, type = "audio", lang = lang, title = "", codec = "aac", channels = 2, selected = false)
        ).first
        assertTrue(title("pol"), title("pol").startsWith("Polish"))
        assertTrue(title("fre"), title("fre").startsWith("French"))
        assertTrue(title(""), title("").startsWith("Original Audio"))
    }
}
