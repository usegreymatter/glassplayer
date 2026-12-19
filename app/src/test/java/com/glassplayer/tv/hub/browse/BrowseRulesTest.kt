package com.glassplayer.tv.hub.browse

import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.TmdbClient.DiscoveryVibe
import com.glassplayer.tv.hub.data.WatchProgressEntry
import com.glassplayer.tv.hub.ui.gridRestoreIndex
import java.io.File
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowseRulesTest {
    private val today = LocalDate.of(2026, 12, 20)
    private val feelGood = BrowseTile.Mood(DiscoveryVibe.FEEL_GOOD)

    private fun film(id: Int, rating: Double = 7.0, votes: Int = 100, certification: String? = "PG") =
        MediaItemMeta(
            tmdbId = id, mediaType = "movie", title = "F$id", rating = rating, voteCount = votes,
            certification = certification
        )

    private fun progress(id: Int, percent: Int, type: String = "movie") = WatchProgressEntry(
        tmdbId = id, mediaType = type, title = "F$id", positionMs = percent * 1_000L, durationMs = 100_000L
    )

    @Test fun onlyWellVotedPoorTitlesAreHidden() {
        assertTrue(isPoorlyRated(film(1, rating = 4.9, votes = 50)))
        assertFalse(isPoorlyRated(film(1, rating = 4.9, votes = 49)))
        assertFalse(isPoorlyRated(film(1, rating = 5.0, votes = 5_000)))
    }

    @Test fun picksSkipWatchedAndContinueWatching() {
        val excluded = excludedFromPicks(
            entries = listOf(progress(1, 90), progress(2, 89), progress(3, 95, "tv")),
            continueWatching = listOf(progress(4, 30)),
            watchedKeys = setOf("movie:5")
        )
        assertEquals(setOf("movie:1", "movie:4", "movie:5"), excluded)
        val picks = eligiblePicks((1..6).map { film(it) } + film(6) + film(7, rating = 3.0), excluded, kidsOnly = false)
        assertEquals(listOf(2, 3, 6), picks.map { it.tmdbId })
    }

    @Test fun kidsPicksDropAnythingNotKidSafe() {
        val items = listOf(film(1), film(2, certification = "R"), film(3, certification = null))
        assertEquals(listOf(1), eligiblePicks(items, emptySet(), kidsOnly = true).map { it.tmdbId })
    }

    @Test fun runtimeAnswerBoundsTheFilm() {
        assertTrue(PickTime.UNDER_90.accepts(89))
        assertFalse(PickTime.UNDER_90.accepts(90))
        assertFalse(PickTime.UNDER_90.accepts(null))
        assertTrue(PickTime.ABOUT_2H.accepts(90))
        assertTrue(PickTime.ABOUT_2H.accepts(150))
        assertFalse(PickTime.ABOUT_2H.accepts(151))
        assertTrue(PickTime.ANY.accepts(null))
    }

    @Test fun answersBecomeAMovieQuery() {
        val answers = PickAnswers(feelGood, PickTime.UNDER_90, PickWho.ME)
        val params = pickQuery(answers, 1, today, kidsViewer = false)!!.params
        assertEquals("89", params["with_runtime.lte"])
        assertEquals("35,10751", params["with_genres"])
        assertNull(params["certification.lte"])
        val family = pickQuery(answers.copy(who = PickWho.FAMILY), 1, today, false)!!.params
        assertEquals("PG-13", family["certification.lte"])
        assertEquals("US", family["certification_country"])
        assertEquals("10751|16", pickQuery(answers.copy(who = PickWho.KIDS), 1, today, false)!!.kidsGenres)
        assertNull(pickQuery(PickAnswers(feelGood), 1, today, false))
    }

    @Test fun kidsNeverGetAnAdultMood() {
        assertTrue(pickMoodOptions(kidsViewer = true).all { BrowseCatalog.allows(it, kids = true) })
        assertTrue(pickQuery(PickAnswers(feelGood, PickTime.ANY, PickWho.KIDS), 1, today, true) == null)
        val cartoon = PickAnswers(BrowseTile.Genre(16), PickTime.ANY, PickWho.ME)
        assertNull(pickQuery(cartoon, 1, today, kidsViewer = true))
        assertEquals("16", pickQuery(cartoon.copy(who = PickWho.KIDS), 1, today, true)!!.kidsGenres)
    }

    @Test fun backStepsOneQuestionAtATime() {
        var answers: PickAnswers? = PickAnswers(feelGood, PickTime.ANY, PickWho.ME)
        val steps = mutableListOf<PickStep>()
        while (answers != null) {
            steps += answers.step
            answers = answers.back(kidsViewer = false)
        }
        assertEquals(listOf(PickStep.DONE, PickStep.WHO, PickStep.TIME, PickStep.MOOD), steps)

        val kid = PickAnswers(BrowseTile.Genre(16)).withTime(PickTime.ANY, kidsViewer = true)
        assertEquals(PickStep.DONE, kid.step)
        assertEquals(PickStep.TIME, kid.back(kidsViewer = true)!!.step)
    }

    @Test fun reasonUsesOnlyWhatTheTitleHas() {
        val runtime = { h: Int, m: Int -> "$h h $m m" }
        val full = film(1, rating = 7.8).copy(runtimeMin = 102, year = 2019)
        assertEquals("Feel-Good · 1 h 42 m · ★ 7.8 · 2019", pickReason(full, "Feel-Good", runtime))
        assertEquals("", pickReason(film(1, rating = 0.0), null, runtime))
    }

    @Test fun backLandsOnTheTileThatWasOpened() {
        val rows = BrowseCatalog.rows(kids = false)
        assertEquals(BrowseFocusTarget(1, 2), browseRestoreTarget(rows, BrowseTile.Decade(2000).id))
        assertEquals(BrowseFocusTarget(-1, 1), browseRestoreTarget(rows, QuickAction.HELP_PICK.name))
        assertEquals(BrowseFocusTarget(-1, 0), browseRestoreTarget(rows, null))
        assertEquals(BrowseFocusTarget(-1, 0), browseRestoreTarget(BrowseCatalog.rows(kids = true), "decade_2000"))
    }

    @Test fun backLandsOnTheCardThatWasOpened() {
        val items = (1..8).map { film(it) }
        assertEquals(4, gridRestoreIndex(items, "movie_5"))
        assertEquals(0, gridRestoreIndex(items, "movie_99"))
        assertEquals(0, gridRestoreIndex(items, null))
    }

    @Test fun browseHasExactlyOneFilledPrimary() {
        assertEquals(listOf(QuickAction.JUST_PLAY), QuickAction.entries.filter { it.filled })
        val rel = "main/java/com/glassplayer/tv/hub/ui/BrowseScreen.kt"
        val source = listOf(File("src/$rel"), File("app/src/$rel")).first { it.isFile }.readText()
        assertEquals(1, source.split("background(palette.accent)").size - 1)
        assertFalse(source.contains("primary = true"))
    }
}
