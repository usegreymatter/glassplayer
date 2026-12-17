package com.glassplayer.tv.hub.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class P1bPercentOnlyTest {
    private fun entry(pos: Long, dur: Long, updated: Long, flag: Boolean?) = WatchProgressEntry(
        tmdbId = 7, mediaType = "movie", title = "T", positionMs = pos, durationMs = dur,
        updatedAtMs = updated, percentOnly = flag
    )

    // 4c
    @Test
    fun flaggedRealEntryWithHundredSecondsIsNotPercentOnly() {
        assertFalse(entry(10_000L, TRAKT_PERCENT_ONLY_DURATION_MS, 1L, false).isPercentOnly)
    }

    @Test
    fun unflaggedLegacyHundredSecondsStillPercentOnly() {
        assertTrue(entry(10_000L, TRAKT_PERCENT_ONLY_DURATION_MS, 1L, null).isPercentOnly)
        assertFalse(entry(10_000L, 7_200_000L, 1L, null).isPercentOnly)
    }

    @Test
    fun flaggedTraktEntryIsPercentOnlyAndResumesByFraction() {
        val e = entry(50_000L, TRAKT_PERCENT_ONLY_DURATION_MS, 1L, true)
        assertTrue(e.isPercentOnly)
        assertEquals(0.5f, planResume(e, 15_000L).fraction!!, 0.0001f)
    }

    @Test
    fun jsonRoundTripKeepsFlag_andLegacyJsonHasNone() {
        val items = listOf(
            entry(1L, 100_000L, 2L, true),
            entry(3L, 100_000L, 4L, false),
            entry(5L, 100_000L, 6L, null)
        )
        val json = WatchProgressStore.encodeEntriesJson(items)
        assertEquals(listOf<Boolean?>(true, false, null), WatchProgressStore.decodeEntriesJson(json).map { it.percentOnly })
        val legacy = """[{"tmdbId":1,"mediaType":"movie","title":"T","positionMs":1,"durationMs":100000,"updatedAtMs":2}]"""
        val decoded = WatchProgressStore.decodeEntriesJson(legacy).single()
        assertNull(decoded.percentOnly)
        assertTrue(decoded.isPercentOnly)
    }

    // R3
    @Test
    fun stagedOlderTimestampIsRejectedWhenNewerEntryExists() {
        val dir = Files.createTempDirectory("glassplayer_p1b").toFile()
        try {
            val store = WatchProgressStore(File(dir, "hub_watch_progress.json"))
            store.upsertProgress(entry(900_000L, 1_000_000L, 2_000L, false))
            store.upsertProgress(entry(100L, 1_000_000L, 1_000L, false)) // staged, older capture time
            assertEquals(900_000L, store.getEntry(7, "movie")!!.positionMs)
            // With no newer entry present an older-stamped write is accepted
            store.upsertProgress(entry(50L, 1_000_000L, 1L, false).copy(tmdbId = 8))
            assertEquals(50L, store.getEntry(8, "movie")!!.positionMs)
        } finally {
            dir.deleteRecursively()
        }
    }
}
