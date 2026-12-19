package com.glassplayer.tv.hub.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class TheatricalWindowTest {
    private val today = LocalDate.of(2026, 6, 15)

    private fun rel(type: Int, daysAgo: Long, country: String = "US") =
        ReleaseDate(country, type, today.minusDays(daysAgo))

    private fun badge(vararg r: ReleaseDate, region: String = "US") =
        TheatricalWindow.isInTheaters(r.toList(), today, region)

    @Test
    fun recentTheatricalWithoutHomeReleaseShows() {
        assertTrue(badge(rel(3, 30)))
        assertTrue(badge(rel(3, 0)))
        assertTrue(badge(rel(3, 120)))
    }

    @Test
    fun oldOrFutureTheatricalHides() {
        assertFalse(badge(rel(3, 121)))
        assertFalse(badge(rel(3, 130)))
        assertFalse(badge(rel(3, -5)))
        // A re-release does not make an old film new again.
        assertFalse(badge(rel(3, 3000), rel(3, 10)))
    }

    @Test
    fun releasedHomeCopyHides() {
        for (type in listOf(4, 5, 6)) {
            assertFalse("type $type", badge(rel(3, 30), rel(type, 1)))
            assertFalse("type $type today", badge(rel(3, 30), rel(type, 0)))
        }
    }

    @Test
    fun futureDigitalStillShows() {
        assertTrue(badge(rel(3, 30), rel(4, -10)))
    }

    @Test
    fun missingDataHides() {
        assertFalse(badge())
        assertFalse(badge(rel(1, 30)))
        assertFalse(TheatricalWindow.isInTheaters(TheatricalWindow.parse(null), today))
        assertFalse(TheatricalWindow.isInTheaters(TheatricalWindow.parse(JSONObject("{}")), today))
    }

    @Test
    fun tvShowsHide() {
        assertFalse(TheatricalWindow.isInTheaters(listOf(rel(3, 30)), today, isTv = true))
    }

    @Test
    fun regionWinsThenUsThenAny() {
        // The viewer's own future digital date outranks an earlier US one.
        assertTrue(badge(rel(3, 30, "SA"), rel(4, -10, "SA"), rel(4, 2, "US"), region = "SA"))
        // No home date for the region: US decides.
        assertFalse(badge(rel(3, 30, "SA"), rel(4, 2, "US"), region = "SA"))
        // Neither region nor US: any country decides.
        assertFalse(badge(rel(3, 30, "SA"), rel(4, 2, "FR"), region = "SA"))
        assertTrue(badge(rel(3, 30, "FR"), region = "SA"))
    }

    @Test
    fun parsesTmdbShapeAndSkipsBadDates() {
        val json = JSONObject(
            """{"results":[{"iso_3166_1":"US","release_dates":[
                {"type":3,"release_date":"2026-05-16T00:00:00.000Z"},
                {"type":4,"release_date":""}]}]}"""
        )
        assertEquals(listOf(ReleaseDate("US", 3, LocalDate.of(2026, 5, 16))), TheatricalWindow.parse(json))
    }
}
