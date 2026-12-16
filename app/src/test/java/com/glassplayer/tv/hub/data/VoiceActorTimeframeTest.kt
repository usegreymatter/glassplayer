package com.glassplayer.tv.hub.data

import android.view.KeyEvent
import com.glassplayer.tv.hub.ui.isDedicatedVoiceHardwareKeyCode
import com.glassplayer.tv.hub.ui.isVoiceShortcutKeyCode
import com.glassplayer.tv.hub.ui.shouldHandleVoiceShortcutKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceActorTimeframeTest {

    @Test
    fun parsesAllMoviesByActor() {
        val parsed = TmdbClient.parsePersonQuery("Show me all the movies by Daniel Radcliffe", currentYear = 2026)
        assertTrue(parsed.isExplicitPersonIntent)
        assertEquals("Daniel Radcliffe", parsed.personName)
        assertEquals("movie", parsed.mediaTypeFilter)
        assertNull(parsed.minYear)
        assertNull(parsed.maxYear)
    }

    @Test
    fun parsesOtherMoviesByActor() {
        val parsed = TmdbClient.parsePersonQuery("Show me other movies by Brad Pitt", currentYear = 2026)
        assertTrue(parsed.isExplicitPersonIntent)
        assertEquals("Brad Pitt", parsed.personName)
        assertEquals("movie", parsed.mediaTypeFilter)
        assertNull(parsed.minYear)
    }

    @Test
    fun parsesActorMoviesInLastFourYears() {
        val parsed = TmdbClient.parsePersonQuery("Show me Daniel Radcliffe movies in the last 4 years", currentYear = 2026)
        assertTrue(parsed.isExplicitPersonIntent)
        assertEquals("Daniel Radcliffe", parsed.personName)
        assertEquals("movie", parsed.mediaTypeFilter)
        assertEquals(2022, parsed.minYear)
        assertNull(parsed.maxYear)
        assertEquals("Last 4 Years", parsed.timeframeLabel)
    }

    @Test
    fun parsesActorMoviesWithWordNumberAndRanges() {
        val wordParsed = TmdbClient.parsePersonQuery("Brad Pitt movies in the past three years", currentYear = 2026)
        assertEquals("Brad Pitt", wordParsed.personName)
        assertEquals(2023, wordParsed.minYear)
        assertEquals("Last 3 Years", wordParsed.timeframeLabel)

        val rangeParsed = TmdbClient.parsePersonQuery("Show me Tom Hanks films from 2015 to 2020", currentYear = 2026)
        assertEquals("Tom Hanks", rangeParsed.personName)
        assertEquals(2015, rangeParsed.minYear)
        assertEquals(2020, rangeParsed.maxYear)
        assertEquals("2015–2020", rangeParsed.timeframeLabel)

        val sinceParsed = TmdbClient.parsePersonQuery("movies with Cillian Murphy since 2021", currentYear = 2026)
        assertEquals("Cillian Murphy", sinceParsed.personName)
        assertEquals(2021, sinceParsed.minYear)
        assertEquals("Since 2021", sinceParsed.timeframeLabel)

        val showsParsed = TmdbClient.parsePersonQuery("other shows with Bryan Cranston", currentYear = 2026)
        assertEquals("Bryan Cranston", showsParsed.personName)
        assertEquals("tv", showsParsed.mediaTypeFilter)
    }

    @Test
    fun googleTvStreamerStarMacro1ButtonTriggersVoice() {
        assertTrue(isDedicatedVoiceHardwareKeyCode(KeyEvent.KEYCODE_MACRO_1))
        assertTrue(isVoiceShortcutKeyCode(KeyEvent.KEYCODE_MACRO_1))
        assertTrue(shouldHandleVoiceShortcutKey(KeyEvent.KEYCODE_MACRO_1, isTextInputActive = true))
        assertTrue(shouldHandleVoiceShortcutKey(KeyEvent.KEYCODE_MACRO_1, isTextInputActive = false))
        assertFalse(isDedicatedVoiceHardwareKeyCode(KeyEvent.KEYCODE_DPAD_CENTER))
    }
}
