package com.glassplayer.tv.hub

import com.glassplayer.tv.BingeGuard
import com.glassplayer.tv.PlayerPrefs
import com.glassplayer.tv.SleepTimerClock
import com.glassplayer.tv.StillWatchingSelection
import com.glassplayer.tv.hub.data.HiddenTitles
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.ReleaseContinuity
import com.glassplayer.tv.hub.data.ReleaseHint
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.WatchProgressEntry
import com.glassplayer.tv.hub.data.planResume
import com.glassplayer.tv.hub.data.rewoundResumePosition
import com.glassplayer.tv.SleepTimerMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Round U5-P1 regression tests (continuity, rewind, binge guard, sleep timer, hidden titles). */
class U5ContinuityTest {

    // --- Item 4: sleep timer survives session hand-offs ---

    @Test
    fun sleepTimerDeadlineSurvivesHandOff() {
        val clock = SleepTimerClock()
        clock.set(SleepTimerMode.MIN_30, nowMs = 1_000L)
        // 10 minutes into episode 1 the player is rebuilt (Next Episode); new composable reads the same clock.
        val now = 1_000L + 10 * 60_000L
        assertEquals(20 * 60_000L, clock.remainingMs(now))
        assertEquals(SleepTimerMode.MIN_30, clock.mode)
        assertEquals(20 * 60_000L, clock.remainingMs(now))
    }

    @Test
    fun sleepTimerPausedTimeIsNotCharged() {
        val clock = SleepTimerClock()
        clock.set(SleepTimerMode.MIN_30, 0L)
        clock.extendForPause(5 * 60_000L)
        assertEquals(35 * 60_000L, clock.remainingMs(0L))
    }

    @Test
    fun sleepTimerFiresAndCancelClears() {
        val clock = SleepTimerClock()
        clock.set(SleepTimerMode.MIN_30, 0L)
        assertFalse(clock.isExpired(29 * 60_000L))
        assertTrue(clock.isExpired(30 * 60_000L))
        clock.cancel()
        assertNull(clock.remainingMs(99_999_999L))
        assertEquals(SleepTimerMode.OFF, clock.mode)
    }

    @Test
    fun sleepTimerExpiredDuringHandOffStaysArmedSoItFires() {
        val clock = SleepTimerClock()
        clock.set(SleepTimerMode.MIN_30, 0L)
        // Re-attach after expiry must not silently drop it: countdown loop sees 0 and triggers exit.
        assertEquals(0L, clock.remainingMs(31 * 60_000L))
        assertTrue(clock.isExpired(31 * 60_000L))
        assertEquals(SleepTimerMode.MIN_30, clock.mode)
    }

    @Test
    fun stillWatchingHorizontalKeysSetSelectionExplicitly() {
        assertTrue(StillWatchingSelection.keepFocusedAfterHorizontal(isLeft = true))
        assertFalse(StillWatchingSelection.keepFocusedAfterHorizontal(isLeft = false))
    }

    @Test
    fun sampleDvOnlyAndNegativeScoreAreNeverPromoted() {
        val hint = ReleaseHint(tmdbId = 7, bingeGroup = "grp")
        fun r(hash: String, score: Int, badges: List<String>) = RankedStream(
            stream = ScraperStream(infoHash = hash, title = hash, filename = "Show.S01E02.$hash.mkv", bingeGroup = "grp"),
            score = score, badges = badges, isCam = false
        )
        val normal = rs("normal", "Show.S01E02.1080p.WEB-DL-NTb.mkv", binge = "other")
        for (bad in listOf(r("sample", 50, listOf("SAMPLE")), r("dv", 50, listOf("DV Only")), r("neg", -5, emptyList()))) {
            val ranked = listOf(normal, bad)
            assertSame(ranked, ReleaseContinuity.preferSameRelease(ranked, hint, 7))
        }
    }

    @Test
    fun sleepTimerEndOfEpisodeHasNoDeadlineButPersists() {
        val clock = SleepTimerClock()
        clock.set(SleepTimerMode.END_OF_EPISODE, 5L)
        assertNull(clock.remainingMs(1_000_000L))
        assertSame(SleepTimerMode.END_OF_EPISODE, clock.mode)
    }

    // --- Item 1: same release across episodes ---

    private fun rs(
        hash: String,
        file: String,
        binge: String? = null,
        title: String = file,
        cam: Boolean = false
    ) = RankedStream(
        stream = ScraperStream(infoHash = hash, title = title, filename = file, bingeGroup = binge),
        score = 100,
        isCam = cam
    )

    @Test
    fun bingeGroupMatchFloatsToFrontStably() {
        val hint = ReleaseHint(tmdbId = 7, bingeGroup = "addon-1080p-ntb")
        val a = rs("a", "Show.S01E02.2160p.WEB-DL-FLUX.mkv", binge = "addon-2160p-flux")
        val b = rs("b", "Show.S01E02.1080p.WEB-DL-NTb.mkv", binge = "addon-1080p-ntb")
        val c = rs("c", "Show.S01E02.1080p.WEB-DL-NTb.mkv", binge = "ADDON-1080P-NTB")
        val d = rs("d", "Show.S01E02.720p.HDTV-LOL.mkv", binge = "addon-720p-lol")
        val out = ReleaseContinuity.preferSameRelease(listOf(a, b, d, c), hint, 7)
        assertEquals(listOf("b", "c", "a", "d"), out.map { it.stream.infoHash })
    }

    @Test
    fun noMatchFallsBackToOriginalRanking() {
        val hint = ReleaseHint(tmdbId = 7, bingeGroup = "gone")
        val ranked = listOf(rs("a", "Show.S01E02.2160p.WEB-DL-FLUX.mkv", binge = "x"), rs("b", "Show.S01E02.1080p.WEB-DL-NTb.mkv"))
        assertSame(ranked, ReleaseContinuity.preferSameRelease(ranked, hint, 7))
        assertSame(ranked, ReleaseContinuity.preferSameRelease(ranked, null, 7))
        // A hint for another show never reorders this one
        val other = ReleaseHint(tmdbId = 8, bingeGroup = "x")
        assertSame(ranked, ReleaseContinuity.preferSameRelease(ranked, other, 7))
    }

    @Test
    fun camAndExplicitUncachedAreNeverPromoted() {
        val hint = ReleaseHint(tmdbId = 7, bingeGroup = "grp")
        val cam = rs("cam", "Show.S01E02.CAM.mkv", binge = "grp", cam = true)
        val dead = rs("dead", "Show.S01E02.1080p.mkv", binge = "grp", title = "Show S01E02 uncached")
        val normal = rs("normal", "Show.S01E02.1080p.WEB-DL-NTb.mkv", binge = "other")
        val ranked = listOf(normal, cam, dead)
        assertSame(ranked, ReleaseContinuity.preferSameRelease(ranked, hint, 7))
    }

    @Test
    fun releaseGroupFingerprintUsedWhenNoBingeGroup() {
        val prev = ScraperStream(infoHash = "p", title = "t", filename = "Show.S01E01.1080p.WEB-DL.DDP5.1.H264-NTb.mkv")
        val hint = ReleaseContinuity.hintFrom(7, prev)!!
        assertEquals("ntb", hint.releaseGroup)
        assertNull(hint.bingeGroup)
        val flux = rs("flux", "Show.S01E02.1080p.WEB-DL.DDP5.1.H264-FLUX.mkv")
        val ntb = rs("ntb", "Show.S01E02.1080p.WEB-DL.DDP5.1.H264-NTb.mkv")
        val ntb4k = rs("ntb4k", "Show.S01E02.2160p.WEB-DL.DDP5.1.H265-NTb.mkv")
        val out = ReleaseContinuity.preferSameRelease(listOf(flux, ntb4k, ntb), hint, 7)
        assertEquals(listOf("ntb", "flux", "ntb4k"), out.map { it.stream.infoHash })
    }

    @Test
    fun streamWithNoBingeGroupOrParsableGroupYieldsNoHint() {
        val s = ScraperStream(infoHash = "p", title = "Some Movie", filename = "plainname.mkv")
        assertNull(ReleaseContinuity.hintFrom(7, s))
        assertNull(ReleaseContinuity.hintFrom(0, s.copy(bingeGroup = "g")))
    }

    @Test
    fun hintPersistenceRoundTripIsBoundedAndPerShow() {
        var hints = emptyList<ReleaseHint>()
        for (id in 1..40) hints = ReleaseContinuity.upsert(hints, ReleaseHint(id, bingeGroup = "g$id", releaseGroup = "ntb", resolution = "1080p", sourceTag = "web-dl"))
        hints = ReleaseContinuity.upsert(hints, ReleaseHint(40, bingeGroup = "newer"))
        val decoded = ReleaseContinuity.decode(ReleaseContinuity.encode(hints))
        assertEquals(24, decoded.size)
        assertEquals("newer", ReleaseContinuity.find(decoded, 40)?.bingeGroup)
        assertEquals(1, decoded.count { it.tmdbId == 40 })
        assertNull(ReleaseContinuity.find(decoded, 1))
        assertTrue(ReleaseContinuity.decode("garbage\n\t\t\n").isEmpty())
    }

    // --- Item 2: rewind on resume (no existing back-up: planResume had none, only the 15 s/5 s minimum) ---

    private fun entry(pos: Long, dur: Long = 3_600_000L, percentOnly: Boolean? = false) =
        WatchProgressEntry(tmdbId = 1, mediaType = "movie", title = "T", positionMs = pos, durationMs = dur, percentOnly = percentOnly)

    @Test
    fun resumeRewindsThreeSecondsOnSavedPosition() {
        assertEquals(117_000L, planResume(entry(120_000L), 15_000L, 3_000L).startPosMs)
        assertEquals(120_000L, planResume(entry(120_000L), 15_000L).startPosMs) // default = no rewind
        assertEquals(120_000L, planResume(entry(120_000L), 15_000L, 0L).startPosMs)
    }

    @Test
    fun resumeRewindSkipsShortPositionsAndClampsAtZero() {
        // 8 s is above the 5 s minimum but below the 10 s rewind floor: untouched
        assertEquals(8_000L, planResume(entry(8_000L), 5_000L, 3_000L).startPosMs)
        assertEquals(7_000L, rewoundResumePosition(10_000L, 3_000L))
        assertEquals(0L, rewoundResumePosition(12_000L, 20_000L))
    }

    @Test
    fun resumeRewindNeverTouchesPercentOnlyPlans() {
        val plan = planResume(entry(50_000L, dur = 100_000L, percentOnly = true), 15_000L, 3_000L)
        assertEquals(0L, plan.startPosMs)
        assertEquals(0.5f, plan.fraction!!, 0.0001f)
    }

    // --- Item 3: "Still watching?" counter ---

    @Test
    fun bingeGuardAsksAfterThresholdUnattendedAdvances() {
        val g = BingeGuard()
        assertTrue(g.onAutoAdvanceDue(3, false))
        assertTrue(g.onAutoAdvanceDue(3, false))
        assertTrue(g.onAutoAdvanceDue(3, false))
        assertFalse(g.onAutoAdvanceDue(3, false)) // 4th due: prompt
        assertFalse(g.onAutoAdvanceDue(3, false)) // stays asking until confirmed
    }

    @Test
    fun anyInputOrKeepWatchingResetsTheCounter() {
        val g = BingeGuard()
        repeat(3) { g.onAutoAdvanceDue(3, false) }
        g.onUserInput()
        assertEquals(0, g.autoAdvances)
        assertTrue(g.onAutoAdvanceDue(3, false))
        repeat(2) { g.onAutoAdvanceDue(3, false) }
        g.reset()
        assertEquals(0, g.autoAdvances)
    }

    @Test
    fun bingeGuardOffOrSuppressedNeverPromptsNorCounts() {
        val g = BingeGuard()
        repeat(10) { assertTrue(g.onAutoAdvanceDue(0, false)) } // setting Off
        repeat(10) { assertTrue(g.onAutoAdvanceDue(2, true)) }  // Watch Party / END_OF_EPISODE
        assertEquals(0, g.autoAdvances)
        assertTrue(g.onAutoAdvanceDue(2, false))
        assertTrue(g.onAutoAdvanceDue(2, false))
        assertFalse(g.onAutoAdvanceDue(2, false))
    }

    @Test
    fun stillWatchingPrefOptionsAreOffTwoThreeFive() {
        assertEquals(listOf(0, 2, 3, 5), PlayerPrefs.STILL_WATCHING_OPTIONS)
        assertEquals(3, PlayerPrefs.DEFAULT_STILL_WATCHING_AFTER)
        assertEquals(listOf(0, 3, 5, 10), PlayerPrefs.RESUME_REWIND_OPTIONS)
        assertEquals(3, PlayerPrefs.DEFAULT_RESUME_REWIND_SEC)
    }

    // --- Item 5: hidden titles reach the AI recommender ---

    @Test
    fun hiddenKeysResolveToTitlesFromAllSources() {
        val hidden = setOf("movie:1", "tv_2", "movie:99")
        val sources = listOf(
            Triple("movie", 1, "Cats"),        // progress
            Triple("tv", 2, "Emily in Paris"), // watchlist (underscore key form)
            Triple("movie", 3, "Visible"),     // not hidden
            Triple("movie", 1, "Cats"),        // duplicate from home cache
            Triple("TV", 2, "  "),             // blank title ignored
            Triple("movie", 99, "Cached Only") // only in home cache
        )
        assertEquals(listOf("Cats", "Emily in Paris", "Cached Only"), HiddenTitles.resolve(hidden, sources))
    }

    @Test
    fun hiddenTitlesEmptyWhenNothingHiddenAndCapped() {
        assertTrue(HiddenTitles.resolve(emptySet(), listOf(Triple("movie", 1, "A"))).isEmpty())
        val many = (1..50).map { Triple("movie", it, "T$it") }
        assertEquals(30, HiddenTitles.resolve(many.map { "movie:${it.second}" }.toSet(), many).size)
    }
}
