package com.glassplayer.tv.hub.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TraktProgressTest {
    private fun entry(pos: Long, dur: Long, updated: Long) = WatchProgressEntry(
        tmdbId = 1, mediaType = "movie", title = "T", positionMs = pos, durationMs = dur, updatedAtMs = updated
    )

    @Test
    fun fiftyPercentOfTwoHourFilmResumesAtOneHour() {
        val pulled = entry(pos = 50_000L, dur = TRAKT_PERCENT_ONLY_DURATION_MS, updated = 0L)
        val plan = planResume(pulled, 15_000L)
        assertEquals(0L, plan.startPosMs)
        assertEquals(3_600_000L, resumePositionForFraction(plan.fraction!!, 7_200_000L))
    }

    @Test
    fun legacySyntheticEntryIsReinterpretedAsPercentage() {
        // v8.9.1 stored Trakt progress as ms against a fake 100 s duration with updatedAt = now.
        val legacy = entry(pos = 25_000L, dur = 100_000L, updated = 1_700_000_000_000L)
        assertTrue(legacy.isPercentOnly)
        val plan = planResume(legacy, 15_000L)
        assertEquals(0L, plan.startPosMs)
        assertEquals(0.25f, plan.fraction!!, 0.0001f)
        assertEquals(1_800_000L, resumePositionForFraction(plan.fraction!!, 7_200_000L))
    }

    @Test
    fun realEntriesKeepAbsolutePosition() {
        val real = entry(pos = 1_200_000L, dur = 7_200_000L, updated = 5L)
        assertFalse(real.isPercentOnly)
        val plan = planResume(real, 15_000L)
        assertEquals(1_200_000L, plan.startPosMs)
        assertNull(plan.fraction)
    }

    @Test
    fun completedOrMissingEntriesDoNotResume() {
        assertEquals(ResumePlan.NONE, planResume(null, 5_000L))
        assertEquals(ResumePlan.NONE, planResume(entry(95_000L, 100_000L, 0L), 5_000L))
    }

    @Test
    fun localNewerThanTraktPausedAtIsKept() {
        val local = entry(1_000_000L, 7_200_000L, updated = 2_000L)
        assertFalse(shouldAcceptTraktEntry(local, entry(50_000L, 100_000L, updated = 1_000L)))
        // No paused_at -> updatedAt 0 -> local always wins
        assertFalse(shouldAcceptTraktEntry(local, entry(50_000L, 100_000L, updated = 0L)))
        assertTrue(shouldAcceptTraktEntry(local, entry(50_000L, 100_000L, updated = 3_000L)))
        assertTrue(shouldAcceptTraktEntry(null, entry(50_000L, 100_000L, updated = 0L)))
    }

    @Test
    fun pausedAtParsing() {
        assertEquals(1_700_000_000_000L, parseTraktPausedAtMs("2023-11-14T22:13:20.000Z"))
        assertNull(parseTraktPausedAtMs(""))
        assertNull(parseTraktPausedAtMs("null"))
        assertNull(parseTraktPausedAtMs("garbage"))
    }
}
