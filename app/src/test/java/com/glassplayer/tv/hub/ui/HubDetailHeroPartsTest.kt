package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.CastMember
import com.glassplayer.tv.hub.data.WatchProgressEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HubDetailHeroPartsTest {
    private fun entry(pos: Long, dur: Long) =
        WatchProgressEntry(tmdbId = 1, mediaType = "movie", title = "T", positionMs = pos, durationMs = dur)

    @Test
    fun resumeTimeFormatsHoursMinutesSeconds() {
        assertEquals("1:33:56", formatResumeTime(5_636_000L))
        assertEquals("0:07:05", formatResumeTime(425_000L))
        assertEquals("0:00:00", formatResumeTime(-5L))
    }

    @Test
    fun resumableOnlyWhenStartedAndNotFinished() {
        assertNull(resumableProgressOrNull(null))
        assertNull(resumableProgressOrNull(entry(5_000L, 7_200_000L)))
        assertNull(resumableProgressOrNull(entry(7_000_000L, 7_200_000L)))
        assertNull(resumableProgressOrNull(entry(60_000L, 0L)))
        assertNotNull(resumableProgressOrNull(entry(60_000L, 7_200_000L)))
    }

    @Test
    fun castWithoutPhotosBecomesNamesLine() {
        val cast = listOf(CastMember(1, "Ada"), CastMember(2, " Bo "), CastMember(3, ""))
        assertFalse(castHasAnyPhoto(cast))
        assertEquals("Ada · Bo", castNamesLine(cast))
        assertEquals("Ada", castNamesLine(cast, max = 1))
    }

    @Test
    fun castWithAPhotoKeepsCards() {
        val cast = listOf(CastMember(1, "Ada", profilePath = "/a.jpg"), CastMember(2, "Bo"))
        assertTrue(castHasAnyPhoto(cast))
    }
}
