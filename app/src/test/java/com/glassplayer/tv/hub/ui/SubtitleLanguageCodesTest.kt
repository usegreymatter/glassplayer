package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.LANGUAGE_OPTIONS
import org.junit.Assert.assertEquals
import org.junit.Test

class SubtitleLanguageCodesTest {
    @Test fun legacyTenLanguages_keepTheirCodes() {
        val legacy = mapOf(
            "arabic" to "ar", "english" to "en", "spanish" to "es", "french" to "fr", "german" to "de",
            "japanese" to "ja", "korean" to "ko", "italian" to "it", "portuguese" to "pt", "turkish" to "tr"
        )
        legacy.forEach { (name, code) ->
            assertEquals(code, mapLanguageNameToCode(name))
            assertEquals(code, mapLanguageNameToCode(code))
            assertEquals(code, mapLanguageNameToCode("  ${name.uppercase()} "))
        }
    }

    @Test fun everyLanguageOption_resolvesByCodeAndLabel() {
        LANGUAGE_OPTIONS.forEach {
            assertEquals(it.code, mapLanguageNameToCode(it.label))
            assertEquals(it.code, mapLanguageNameToCode(it.code))
        }
    }

    @Test fun threeLetterCodes_useTheSharedMapping() {
        assertEquals("ar", mapLanguageNameToCode("ara"))
        assertEquals("fr", mapLanguageNameToCode("fre"))
    }

    @Test fun unknownAndBlank_fallBack() {
        assertEquals("sw", mapLanguageNameToCode("Swahili"))
        assertEquals("en", mapLanguageNameToCode("   "))
    }
}
