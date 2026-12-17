package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.WatchNextPlan
import com.glassplayer.tv.hub.data.WatchProgressEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchNextPlanTest {

    private fun entry(id: Int, pos: Long = 1_000L, updated: Long = id.toLong(), type: String = "movie") =
        WatchProgressEntry(
            tmdbId = id,
            mediaType = type,
            title = "T$id",
            posterPath = null,
            backdropPath = null,
            positionMs = pos,
            durationMs = 600_000L,
            updatedAtMs = updated
        )

    @Test
    fun providerId_includesProfile_andDiffersAcrossProfiles() {
        assertEquals("profile:a:movie:101", WatchNextPlan.providerId("a", "Movie", 101))
        assertNotEquals(
            WatchNextPlan.providerId("a", "movie", 101),
            WatchNextPlan.providerId("b", "movie", 101)
        )
    }

    @Test
    fun select_dropsUnstarted_sortsNewestFirst_andCaps() {
        val entries = (1..12).map { entry(it) } + entry(99, pos = 0L, updated = 1000L)
        val out = WatchNextPlan.select(entries)
        assertEquals(WatchNextPlan.MAX_ENTRIES, out.size)
        assertEquals(12, out.first().tmdbId)
        assertTrue(out.none { it.tmdbId == 99 })
    }

    @Test
    fun reconcile_removesOtherProfilesAndLegacyRows_keepsDesired() {
        val desired = listOf(WatchNextPlan.providerId("kid", "movie", 1))
        val existing = listOf(
            WatchNextPlan.providerId("kid", "movie", 1),
            WatchNextPlan.providerId("dad", "movie", 1),
            WatchNextPlan.providerId("dad", "tv", 7),
            "movie:1" // legacy un-prefixed id
        )
        val plan = WatchNextPlan.reconcile(desired, existing)
        assertEquals(
            setOf(WatchNextPlan.providerId("dad", "movie", 1), WatchNextPlan.providerId("dad", "tv", 7), "movie:1"),
            plan.remove
        )
        assertEquals(desired, plan.upsert)
    }

    @Test
    fun reconcile_emptyHistory_removesEverything() {
        val existing = listOf(WatchNextPlan.providerId("dad", "movie", 1), "tv:5")
        val plan = WatchNextPlan.reconcile(emptyList(), existing)
        assertEquals(existing.toSet(), plan.remove)
        assertTrue(plan.upsert.isEmpty())
    }
}
