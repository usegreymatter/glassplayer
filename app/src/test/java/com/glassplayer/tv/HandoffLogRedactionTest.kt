package com.glassplayer.tv

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HandoffLogRedactionTest {
    private val handoff = EngineHandoff(
        positionMs = 12_345L,
        audioLang = "eng",
        subLang = "spa",
        externalAudioUrl = "https://cdn.example.org/a.m4a?token=SECRETTOKEN123",
        externalAudioLabel = "Commentary",
        addedExternalSubtitles = listOf(
            ExternalSubtitleSpec("https://subs.example.net/x.srt?api_key=SECRETKEY456", "English", "eng")
        )
    )

    @Test fun logSummaryContainsNoSchemeHostOrQuery() {
        val s = handoff.toLogSummary()
        assertFalse(s, s.contains("http"))
        assertFalse(s, s.contains("://"))
        assertFalse(s, s.contains("example"))
        assertFalse(s, s.contains("SECRET"))
        assertFalse(s, s.contains("?"))
    }

    @Test fun logSummaryKeepsUsefulStructuredFields() {
        val s = handoff.toLogSummary()
        assertTrue(s, s.contains("pos=12345ms"))
        assertTrue(s, s.contains("extAudio=true"))
        assertTrue(s, s.contains("extSubs=1"))
    }

    @Test fun logSummaryRedactsUrlSmuggledIntoLanguageFields() {
        val s = handoff.copy(subLang = "https://evil.example.com/p?token=abcdef1234567890").toLogSummary()
        assertFalse(s, s.contains("token=abcdef"))
        assertFalse(s, s.contains("/p?"))
    }
}
