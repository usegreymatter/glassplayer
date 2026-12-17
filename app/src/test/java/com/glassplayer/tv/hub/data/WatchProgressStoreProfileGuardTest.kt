package com.glassplayer.tv.hub.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class WatchProgressStoreProfileGuardTest {

    private fun entry(tmdbId: Int, title: String) = WatchProgressEntry(
        tmdbId = tmdbId,
        mediaType = "movie",
        title = title,
        positionMs = 45 * 60_000L,
        durationMs = 100 * 60_000L,
        updatedAtMs = 5_000L
    )

    private fun withStore(block: (WatchProgressStore) -> Unit) {
        val dir = Files.createTempDirectory("hub_profile_guard").toFile()
        try {
            block(WatchProgressStore(File(dir, "hub_watch_progress.json")))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun lateWriteFromPreviousProfileIsDroppedAndDoesNotLeak() = withStore { store ->
        store.setActiveProfileId("A")
        assertTrue(store.upsertProgress(entry(1, "A movie"), expectedProfileId = "A"))

        store.setActiveProfileId("B")
        assertFalse(store.upsertProgress(entry(2, "Late A write"), expectedProfileId = "A"))

        assertNull(store.getEntry(2, "movie"))
        assertTrue(store.getAllEntries().isEmpty())
        assertTrue(store.getContinueWatching().none { it.tmdbId == 2 })

        // B accepts its own writes.
        assertTrue(store.upsertProgress(entry(3, "B movie"), expectedProfileId = "B"))

        store.setActiveProfileId("A")
        assertNotNull(store.getEntry(1, "movie"))
        assertNull(store.getEntry(2, "movie"))
        assertNull(store.getEntry(3, "movie"))
        assertEquals(listOf(1), store.getAllEntries().map { it.tmdbId })
    }

    @Test fun nullExpectedProfileKeepsLegacyBehaviour() = withStore { store ->
        store.setActiveProfileId("B")
        assertTrue(store.upsertProgress(entry(7, "Legacy")))
        assertNotNull(store.getEntry(7, "movie"))
    }

    @Test fun removeAndMarkWatchedAreGuardedToo() = withStore { store ->
        store.setActiveProfileId("A")
        assertTrue(store.upsertProgress(entry(1, "A movie"), expectedProfileId = "A"))
        store.setActiveProfileId("B")
        assertTrue(store.upsertProgress(entry(1, "B movie"), expectedProfileId = "B"))

        assertFalse(store.removeTitleProgress(1, "movie", expectedProfileId = "A"))
        assertNotNull(store.getEntry(1, "movie"))
        assertFalse(
            store.markTitleWatched(
                MediaItemMeta(tmdbId = 9, mediaType = "movie", title = "Ghost"),
                expectedProfileId = "A"
            )
        )
        assertNull(store.getEntry(9, "movie"))

        assertTrue(store.removeTitleProgress(1, "movie", expectedProfileId = "B"))
        assertNull(store.getEntry(1, "movie"))
        store.setActiveProfileId("A")
        assertNotNull(store.getEntry(1, "movie"))
    }
}
