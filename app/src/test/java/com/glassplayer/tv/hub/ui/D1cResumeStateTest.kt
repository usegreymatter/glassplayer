package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.ResumePlan
import com.glassplayer.tv.hub.data.TvEpisodeMeta
import com.glassplayer.tv.hub.data.WatchProgressEntry
import com.glassplayer.tv.hub.data.WatchProgressStore
import com.glassplayer.tv.hub.data.isResumableProgress
import com.glassplayer.tv.hub.data.planResume
import com.glassplayer.tv.hub.data.resumePlanFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** D1c items A + B: Start over never deletes the bookmark; one resumability rule; percent-only label. */
class D1cResumeStateTest {
    private fun entry(pos: Long, dur: Long, percentOnly: Boolean? = false, season: Int? = null, episode: Int? = null) =
        WatchProgressEntry(
            tmdbId = 7, mediaType = if (season != null) "tv" else "movie", title = "T",
            season = season, episode = episode, positionMs = pos, durationMs = dur, percentOnly = percentOnly
        )

    private fun tempStore(): WatchProgressStore {
        val dir = File(System.getProperty("java.io.tmpdir"), "gp_d1c_${System.nanoTime()}").apply { mkdirs() }
        return WatchProgressStore(File(dir, "hub_watch_progress.json"))
    }

    // --- A: Start over ---

    @Test
    fun startOver_planStartsAtZeroEvenWithSavedPosition() {
        val saved = entry(1_800_000L, 7_200_000L)
        assertEquals(ResumePlan.NONE, resumePlanFor(saved, startFromBeginning = true, rewindMs = 3_000L))
        assertEquals(1_797_000L, resumePlanFor(saved, startFromBeginning = false, rewindMs = 3_000L).startPosMs)
    }

    @Test
    fun startOver_decisionLeavesStoredEntryIntactWhenResolutionNeverRuns() {
        val store = tempStore()
        val saved = entry(1_800_000L, 7_200_000L)
        assertTrue(store.upsertProgress(saved))
        // Resolution failed / was cancelled: all that ran is the pure decision; nothing writes the store.
        resumePlanFor(store.getEntry(7, "movie"), startFromBeginning = true, rewindMs = 0L)
        val after = store.getEntry(7, "movie")
        assertNotNull(after)
        assertEquals(1_800_000L, after!!.positionMs)
        assertTrue(WatchProgressStore.isResumable(after))
    }

    // --- B: one rule ---

    @Test
    fun shortClipUnderFifteenSecondsIsNotResumableAnywhere() {
        // 10 s into a 60 s clip = 16.7% (old store rule said resumable) but playback would start at 0:00
        val clip = entry(10_000L, 60_000L)
        assertFalse(isResumableProgress(clip))
        assertFalse(WatchProgressStore.isResumable(clip))
        assertNull(resumableProgressOrNull(clip))
        assertEquals(ResumePlan.NONE, planResume(clip, 15_000L))
    }

    @Test
    fun labelStoreAndPlanAgreeOnEveryBoundary() {
        val cases = listOf(
            entry(14_999L, 7_200_000L), entry(15_000L, 7_200_000L), entry(15_001L, 7_200_000L),
            entry(60_000L, 0L), entry(7_000_000L, 7_200_000L),
            entry(50_000L, 100_000L, percentOnly = true), entry(2_000L, 100_000L, percentOnly = true),
            entry(3_000L, 100_000L, percentOnly = true)
        )
        for (c in cases) {
            val resumable = isResumableProgress(c)
            assertEquals("store $c", resumable, WatchProgressStore.isResumable(c))
            assertEquals("label $c", resumable, resumableProgressOrNull(c) != null)
            assertEquals("plan $c", resumable, planResume(c, 15_000L) != ResumePlan.NONE)
        }
    }

    @Test
    fun detailSelection_movieAndEpisodeUseSharedRule() {
        val movie = MediaItemMeta(tmdbId = 7, mediaType = "movie", title = "M")
        assertNotNull(resumableForSelection(movie, null, emptyMap(), entry(60_000L, 7_200_000L)))
        assertNull(resumableForSelection(movie, null, emptyMap(), entry(5_000L, 7_200_000L)))
        assertNull(resumableForSelection(movie, null, emptyMap(), null))

        val show = MediaItemMeta(tmdbId = 7, mediaType = "tv", title = "S")
        val ep = TvEpisodeMeta(seasonNumber = 1, episodeNumber = 2, title = "E")
        val map = mapOf(2 to entry(60_000L, 3_000_000L, season = 1, episode = 2))
        assertNotNull(resumableForSelection(show, ep, map, null))
        // another season's entry never labels this episode
        assertNull(resumableForSelection(show, ep.copy(seasonNumber = 2), map, null))
        assertNull(resumableForSelection(show, null, map, null))
        assertNull(resumableForSelection(null, ep, map, null))
    }

    @Test
    fun resumeStateFollowsStoreAfterRemoveAndMarkWatched() {
        val store = tempStore()
        val meta = MediaItemMeta(tmdbId = 7, mediaType = "movie", title = "M", runtimeMin = 120)
        store.upsertProgress(entry(1_800_000L, 7_200_000L))
        assertNotNull(resumableForSelection(meta, null, emptyMap(), store.getEntry(7, "movie")))
        store.markTitleWatched(meta)
        assertNull(resumableForSelection(meta, null, emptyMap(), store.getEntry(7, "movie")))
        store.removeTitleProgress(7, "movie")
        assertNull(resumableForSelection(meta, null, emptyMap(), store.getEntry(7, "movie")))
    }

    // --- B: percent-only label ---

    @Test
    fun percentOnlyEntryShowsPercentNotBogusTime() {
        val pulled = entry(45_000L, 100_000L, percentOnly = true)
        assertEquals(45, resumePercentOrNull(pulled))
        assertNotNull(resumableProgressOrNull(pulled))
        assertNull(resumePercentOrNull(entry(120_000L, 7_200_000L)))
        assertEquals(1, resumePercentOrNull(entry(500L, 100_000L, percentOnly = true)))
    }
}
