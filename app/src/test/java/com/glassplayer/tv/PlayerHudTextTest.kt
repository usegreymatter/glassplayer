package com.glassplayer.tv

import java.time.LocalTime
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerHudTextTest {
    private val hm = "%d h %d m left · ends %s"
    private val m = "%d m left · ends %s"

    @Test
    fun title_skipsPlaceholdersAndFallsBackToKnownTitle() {
        val t = resolveHudTitle(listOf(null, "Now Playing", "Dune Part Two"), maxYear = 2030)
        assertEquals("Dune Part Two", t.title)
        assertNull(t.year)
    }

    @Test
    fun title_splitsTrailingYear_butKeepsFutureLookingNumbers() {
        val withYear = resolveHudTitle(listOf("Dune (2024)"), maxYear = 2030)
        assertEquals("Dune", withYear.title)
        assertEquals("2024", withYear.year)
        val blade = resolveHudTitle(listOf("Blade Runner 2049"), maxYear = 2026)
        assertTrue(blade.title.contains("2049"))
        assertNull(blade.year)
    }

    @Test
    fun title_neverShowsHostOrQuery() {
        assertEquals("", resolveHudTitle(listOf("https://cdn.example.com/x?token=abc", "Now Playing")).title)
        assertEquals("", resolveHudTitle(listOf("cdn.example.com", "192.168.1.5:8080")).title)
        assertEquals("", cleanFileNameForHud("cdn.example.com"))
        val cleaned = cleanFileNameForHud("https://cdn.example.com/movies/Dune.Part.Two.2024.2160p.mkv?token=SECRET#frag")
        assertTrue(cleaned.contains("Dune"))
        for (bad in listOf("token", "SECRET", "cdn", "?", "://", ".mkv", "frag")) {
            assertFalse("leaked $bad in '$cleaned'", cleaned.contains(bad))
        }
    }

    @Test
    fun looksLikeHost_doesNotFlagReleaseNames() {
        assertTrue(looksLikeHostOrQuery("www.example.com"))
        assertTrue(looksLikeHostOrQuery("example.com"))
        assertFalse(looksLikeHostOrQuery("Spider.Man"))
        assertFalse(looksLikeHostOrQuery("Dune Part Two"))
    }

    @Test
    fun timeLeft_hoursAndMinutes_12h() {
        val s = formatTimeLeftLine(4320.0, 1.0, LocalTime.of(22, 36), false, hm, m, Locale.US)
        assertTrue(s, Regex("""1 h 12 m left · ends 11:48[\s  ]?(?i:pm)""").matches(s))
    }

    @Test
    fun timeLeft_minutesOnly_24h_andRoundsUp() {
        assertEquals("10 m left · ends 22:46", formatTimeLeftLine(600.0, 1.0, LocalTime.of(22, 36), true, hm, m, Locale.US))
        assertTrue(formatTimeLeftLine(61.0, 1.0, LocalTime.of(10, 0), true, hm, m, Locale.US).startsWith("2 m left"))
    }

    @Test
    fun timeLeft_usesWallClockAtSpeed() {
        val s = formatTimeLeftLine(7200.0, 2.0, LocalTime.of(20, 0), true, hm, m, Locale.US)
        assertEquals("1 h 0 m left · ends 21:00", s)
    }

    @Test
    fun qualityFacts_joinsAndDropsBlanks() {
        assertEquals("4K · HDR10 · Atmos", hudQualityFacts("4K", "HDR10", "ATMOS", "Surround", "Atmos"))
        assertEquals("4K · Atmos-lokalisiert", hudQualityFacts("4K", "", "ATMOS", "Surround", "Atmos-lokalisiert"))
        assertEquals("1080p · 5.1 sound", hudQualityFacts("1080P", "", "DD+", "5.1 sound", "Atmos"))
        assertEquals("720p", hudQualityFacts("720P", "", "AAC", "Surround", "Atmos"))
        assertEquals("", hudQualityFacts("", "", "", "", ""))
    }

    @Test
    fun trackChoices_showCurrentChoice() {
        val track = MediaTrack(id = 1, type = "audio", title = "", lang = "eng", codec = "eac3", channels = 6)
        assertEquals("English 5.1", hudAudioChoice(track, "Sound", "Mono", "Stereo", Locale.US))
        assertEquals("Sound", hudAudioChoice(null, "Sound", "Mono", "Stereo", Locale.US))
        val aac = MediaTrack(id = 2, type = "audio", title = "", lang = "", codec = "aac", channels = 2)
        assertEquals("Stereo", hudAudioChoice(aac, "Sound", "Mono", "Stereo", Locale.US))
        assertEquals("Mono", hudAudioChoice(aac.copy(channels = 1), "Sound", "Mono", "Stereo", Locale.US))
        assertEquals("5.1", hudAudioChoice(aac.copy(channels = 6, lang = "und"), "Sound", "Mono", "Stereo", Locale.US))
        assertEquals("7.1", hudAudioChoice(aac.copy(channels = 8), "Sound", "Mono", "Stereo", Locale.US))
        assertEquals("Sound", hudAudioChoice(aac.copy(channels = 0), "Sound", "Mono", "Stereo", Locale.US))
        assertEquals("English", hudAudioChoice(aac.copy(lang = "en"), "Sound", "Mono", "Stereo", Locale.US))
        assertEquals("English", hudSubtitleChoice(track.copy(type = "sub", channels = 0), "Off", "On", Locale.US))
        assertEquals("Off", hudSubtitleChoice(null, "Off", "On", Locale.US))
        assertEquals("On", hudSubtitleChoice(track.copy(type = "sub", lang = "und", title = ""), "Off", "On", Locale.US))
        assertEquals("", languageDisplayName("und", Locale.US))
    }
}
