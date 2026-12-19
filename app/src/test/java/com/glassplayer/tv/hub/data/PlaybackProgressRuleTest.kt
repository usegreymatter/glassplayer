package com.glassplayer.tv.hub.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackProgressRuleTest {
    private val twoHours = 7_200_000L
    private val min = 60_000L

    private fun stored(positionMs: Long, durationMs: Long = twoHours, percentOnly: Boolean? = false) = WatchProgressEntry(
        tmdbId = 1, mediaType = "movie", title = "T", positionMs = positionMs, durationMs = durationMs, percentOnly = percentOnly
    )

    private val bookmark40 get() = stored(40 * min)

    @Test fun startOver_exitWhileBuffering_atZero_keepsBookmark() {
        assertFalse(shouldWriteProgress(bookmark40, 0L, twoHours, watchedMs = 0L, ended = false))
    }

    @Test fun startOver_watched10s_exitAt10s_keepsBookmark() {
        assertFalse(shouldWriteProgress(bookmark40, 10_000L, twoHours, watchedMs = 10_000L, ended = false))
    }

    @Test fun startOver_watched30sOrMore_exitAt1min_writes() {
        assertTrue(shouldWriteProgress(bookmark40, min, twoHours, watchedMs = 45_000L, ended = false))
        assertTrue(shouldWriteProgress(bookmark40, min, twoHours, watchedMs = MIN_SESSION_WATCHED_MS, ended = false))
        assertFalse(shouldWriteProgress(bookmark40, min, twoHours, watchedMs = MIN_SESSION_WATCHED_MS - 1, ended = false))
    }

    @Test fun resumeSeekNotSettled_pos2s_watched0_keepsBookmark() {
        assertFalse(shouldWriteProgress(bookmark40, 2_000L, twoHours, watchedMs = 0L, ended = false))
    }

    @Test fun ended_writesRegardless() {
        assertTrue(shouldWriteProgress(bookmark40, 0L, twoHours, watchedMs = 0L, ended = true))
    }

    @Test fun placeholderSlate_neverWrites_evenWhenEndedOrNoBookmark() {
        assertFalse(shouldWriteProgress(null, 60_000L, 120_000L, watchedMs = 60_000L, ended = false))
        assertFalse(shouldWriteProgress(null, 120_000L, 120_000L, watchedMs = 120_000L, ended = true))
        assertFalse(shouldWriteProgress(bookmark40, 60_000L, 120_000L, watchedMs = 60_000L, ended = false))
    }

    @Test fun noStoredBookmark_writesOnlyPastTheContinueWatchingThreshold() {
        assertFalse(shouldWriteProgress(null, 0L, twoHours, watchedMs = 0L, ended = false))
        assertTrue(shouldWriteProgress(null, 3 * min, twoHours, watchedMs = 0L, ended = false)) // 2.5 % of 2 h
    }

    @Test fun higherPositionThanStored_writes() {
        assertTrue(shouldWriteProgress(bookmark40, 41 * min, twoHours, watchedMs = 0L, ended = false))
    }

    @Test fun storedNotResumable_followsTheContinueWatchingThreshold() {
        assertFalse(shouldWriteProgress(stored(5_000L), 1_000L, twoHours, watchedMs = 0L, ended = false))
        assertTrue(shouldWriteProgress(stored(5_000L), 3 * min, twoHours, watchedMs = 0L, ended = false))
    }

    @Test fun percentOnlyTraktBookmark_isProtectedToo() {
        val trakt = stored(positionMs = 40_000L, durationMs = TRAKT_PERCENT_ONLY_DURATION_MS, percentOnly = true) // 40 %
        assertFalse(shouldWriteProgress(trakt, 2_000L, twoHours, watchedMs = 0L, ended = false))
        assertTrue(shouldWriteProgress(trakt, 60 * min, twoHours, watchedMs = 0L, ended = false)) // 50 % > 40 %
    }

    @Test fun invalidDuration_neverWrites() {
        assertFalse(shouldWriteProgress(null, 0L, 0L, watchedMs = 0L, ended = false))
    }

    // --- PlaybackWatchClock: real play time, not position ---

    @Test fun clock_countsOnlyBetweenConsecutivePlayingSamples() {
        val clock = PlaybackWatchClock().also { it.beginSession("movie:1:null:null") }
        clock.sample(0L, playing = false)      // buffering
        clock.sample(1_000L, playing = true)   // started: nothing credited yet
        clock.sample(2_000L, playing = true)
        clock.sample(3_000L, playing = true)
        assertEquals(2_000L, clock.watchedMs())
        clock.sample(4_000L, playing = false)  // paused / seeking: not counted
        clock.sample(5_000L, playing = false)
        clock.sample(6_000L, playing = true)
        assertEquals(2_000L, clock.watchedMs())
    }

    @Test fun clock_capsSuspendedGaps() {
        val clock = PlaybackWatchClock().also { it.beginSession("k") }
        clock.sample(0L, playing = true)
        clock.sample(600_000L, playing = true) // app was suspended for 10 minutes
        assertEquals(PlaybackWatchClock.MAX_SAMPLE_GAP_MS, clock.watchedMs())
    }

    @Test fun clock_sameKeyBeginSession_keepsAccumulatedTime() {
        val clock = PlaybackWatchClock().also { it.beginSession("a") }
        for (s in 0..40) clock.sample(s * 1_000L, true)
        val before = clock.watchedMs()
        assertTrue(before >= MIN_SESSION_WATCHED_MS)
        clock.beginSession("a") // remount / source switch within the same player session
        assertEquals(before, clock.watchedMs())
    }

    @Test fun clock_resetThenSameKey_startsFromZeroAndKeepsBookmark() {
        val clock = PlaybackWatchClock().also { it.beginSession("a") }
        for (s in 0..40) clock.sample(s * 1_000L, true)
        clock.reset() // player exit / profile switch
        clock.beginSession("a")
        assertEquals(0L, clock.watchedMs())
        assertFalse(shouldWriteProgress(bookmark40, 0L, twoHours, clock.watchedMs(), ended = false))
    }

    @Test fun clock_differentKey_alsoResets() {
        val clock = PlaybackWatchClock().also { it.beginSession("a") }
        clock.sample(0L, true); clock.sample(1_000L, true)
        clock.beginSession("b")
        assertEquals(0L, clock.watchedMs())
    }
}
