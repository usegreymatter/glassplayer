package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.LanguageCodes
import com.glassplayer.tv.hub.data.TimeFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class V72OptimizationTest {

    @Test
    fun languageCodes_normalize_resolvesIso639AliasesAndBcp47Tags() {
        // Arabic
        assertEquals("ar", LanguageCodes.normalize("ar"))
        assertEquals("ar", LanguageCodes.normalize("ara"))
        assertEquals("ar", LanguageCodes.normalize("Arabic"))
        assertEquals("ar", LanguageCodes.normalize("ar-SA"))
        assertEquals("ar", LanguageCodes.normalize("AR_EG"))

        // English
        assertEquals("en", LanguageCodes.normalize("en"))
        assertEquals("en", LanguageCodes.normalize("eng"))
        assertEquals("en", LanguageCodes.normalize("English"))
        assertEquals("en", LanguageCodes.normalize("en-US"))

        // French (ISO-639-1, ISO-639-2/T, ISO-639-2/B, name)
        assertEquals("fr", LanguageCodes.normalize("fr"))
        assertEquals("fr", LanguageCodes.normalize("fra"))
        assertEquals("fr", LanguageCodes.normalize("fre"))
        assertEquals("fr", LanguageCodes.normalize("French"))
        assertEquals("fr", LanguageCodes.normalize("fr-CA"))

        // Spanish, German, Turkish, Japanese, Chinese
        assertEquals("es", LanguageCodes.normalize("es"))
        assertEquals("es", LanguageCodes.normalize("spa"))
        assertEquals("es", LanguageCodes.normalize("Spanish"))
        assertEquals("de", LanguageCodes.normalize("deu"))
        assertEquals("de", LanguageCodes.normalize("ger"))
        assertEquals("tr", LanguageCodes.normalize("tur"))
        assertEquals("ja", LanguageCodes.normalize("jpn"))
        assertEquals("zh", LanguageCodes.normalize("zho"))
        assertEquals("zh", LanguageCodes.normalize("chi"))
        assertEquals("zh", LanguageCodes.normalize("zh_CN"))

        // Unmapped / sentinel / blank values
        assertEquals("orig", LanguageCodes.normalize("orig"))
        assertEquals("off", LanguageCodes.normalize("OFF"))
        assertEquals("sv", LanguageCodes.normalize("sv-SE"))
        assertEquals("", LanguageCodes.normalize(null))
        assertEquals("", LanguageCodes.normalize("   "))
    }

    @Test
    fun languageCodes_matches_handlesTrackLangAndTitleFallbacks() {
        // Direct trackLang matching across ISO-639-1 / ISO-639-2 / names
        assertTrue(LanguageCodes.matches("ara", "Arabic (SDH)", "ar"))
        assertTrue(LanguageCodes.matches("ar-EG", null, "Arabic"))
        assertTrue(LanguageCodes.matches("eng", null, "en"))
        assertTrue(LanguageCodes.matches("fre", "VFF", "fr"))
        assertTrue(LanguageCodes.matches("fra", null, "French"))
        assertTrue(LanguageCodes.matches("spa", null, "es"))
        assertFalse(LanguageCodes.matches("eng", "Arabic Commentary", "ar"))

        // Undetermined or blank trackLang falls back to trackTitle
        assertTrue(LanguageCodes.matches("und", "Arabic [Forced]", "ar"))
        assertTrue(LanguageCodes.matches(null, "English (CC)", "en"))
        assertTrue(LanguageCodes.matches("", "French TrueHD", "fra"))
        assertTrue(LanguageCodes.matches("unknown", "Spanish (Latin America)", "es"))

        // Short 2-letter substrings inside unrelated words must NOT false-positive
        assertFalse(LanguageCodes.matches("und", "Commentary Track", "ar"))
        assertFalse(LanguageCodes.matches("und", "Stereo 2.0", "es"))

        // Disabled/original targets never match
        assertFalse(LanguageCodes.matches("en", "English", "off"))
        assertFalse(LanguageCodes.matches("en", "English", "orig"))
        assertFalse(LanguageCodes.matches("en", "English", ""))
    }

    @Test
    fun timeFormat_formatPlaybackTimestamp_coversAllRangesAndClamping() {
        // Sub-minute (Double & Int)
        assertEquals("00:00", TimeFormat.formatPlaybackTimestamp(0.0))
        assertEquals("00:00", TimeFormat.formatPlaybackTimestamp(0))
        assertEquals("00:05", TimeFormat.formatPlaybackTimestamp(5.9))
        assertEquals("00:42", TimeFormat.formatPlaybackTimestamp(42))
        assertEquals("00:59", TimeFormat.formatPlaybackTimestamp(59.4))

        // Multi-minute under 1 hour
        assertEquals("01:00", TimeFormat.formatPlaybackTimestamp(60.0))
        assertEquals("01:05", TimeFormat.formatPlaybackTimestamp(65))
        assertEquals("12:34", TimeFormat.formatPlaybackTimestamp(754.2))
        assertEquals("59:59", TimeFormat.formatPlaybackTimestamp(3599))

        // Hour+
        assertEquals("1:00:00", TimeFormat.formatPlaybackTimestamp(3600.0))
        assertEquals("1:02:03", TimeFormat.formatPlaybackTimestamp(3723))
        assertEquals("2:35:09", TimeFormat.formatPlaybackTimestamp(9309.8))
        assertEquals("10:00:01", TimeFormat.formatPlaybackTimestamp(36001))

        // Negative / NaN / Infinite clamping
        assertEquals("00:00", TimeFormat.formatPlaybackTimestamp(-1))
        assertEquals("00:00", TimeFormat.formatPlaybackTimestamp(-120.5))
        assertEquals("00:00", TimeFormat.formatPlaybackTimestamp(Double.NaN))
        assertEquals("00:00", TimeFormat.formatPlaybackTimestamp(Double.NEGATIVE_INFINITY))
        assertEquals("00:00", TimeFormat.formatPlaybackTimestamp(Double.POSITIVE_INFINITY))
    }

    @Test
    fun media3Engine_usesSharedHubHttpClientPool() {
        val candidates = listOf(
            File("src/main/java/com/glassplayer/tv/Media3Engine.kt"),
            File("app/src/main/java/com/glassplayer/tv/Media3Engine.kt")
        )
        val sourceFile = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate Media3Engine.kt from ${File(".").absolutePath}")
        val source = sourceFile.readText()

        assertTrue(
            "Media3Engine.kt must build streamOkHttpClient from HubHttpClient.newBuilder()",
            source.contains("HubHttpClient.newBuilder()")
        )
        assertFalse(
            "Media3Engine.kt must not instantiate a standalone OkHttpClient.Builder()",
            source.contains("OkHttpClient.Builder()")
        )
    }
}
