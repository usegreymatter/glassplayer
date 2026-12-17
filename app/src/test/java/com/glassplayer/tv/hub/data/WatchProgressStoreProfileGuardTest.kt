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

    private fun wl(id: Int) = WatchlistItem(tmdbId = id, mediaType = "movie", title = "W$id")
    private fun radar(id: Int) = QualityRadarItem(tmdbId = id, mediaType = "movie", title = "R$id")

    @Test fun lateWatchlistWritesFromPreviousProfileAreDropped() = withStore { store ->
        store.setActiveProfileId("A")
        assertTrue(store.addToWatchlist(wl(1), "A"))
        store.setActiveProfileId("B")
        assertTrue(store.addToWatchlist(wl(2), "B"))

        assertFalse(store.addToWatchlist(wl(3), "A"))
        assertFalse(store.removeFromWatchlist(2, "movie", "A"))
        assertEquals(listOf(2), store.getWatchlist().map { it.tmdbId })
        store.setActiveProfileId("A")
        assertEquals(listOf(1), store.getWatchlist().map { it.tmdbId })
        // B-expected remove while A active is also dropped
        assertFalse(store.removeFromWatchlist(1, "movie", "B"))
        assertEquals(listOf(1), store.getWatchlist().map { it.tmdbId })
    }

    @Test fun lateRadarWritesFromPreviousProfileAreDropped() = withStore { store ->
        store.setActiveProfileId("A")
        assertTrue(store.addRadarItem(radar(1), "A"))
        store.setActiveProfileId("B")
        assertTrue(store.addRadarItem(radar(2), "B"))

        assertFalse(store.addRadarItem(radar(3), "A"))
        assertFalse(store.removeRadarItem(2, "movie", "A"))
        assertEquals(listOf(2), store.getRadarItems().map { it.tmdbId })
        store.setActiveProfileId("A")
        assertEquals(listOf(1), store.getRadarItems().map { it.tmdbId })
    }

    @Test fun lateHiddenWritesFromPreviousProfileAreDropped() = withStore { store ->
        store.setActiveProfileId("A")
        assertTrue(store.hideItem(1, "movie", "A"))
        store.setActiveProfileId("B")
        assertTrue(store.hideItem(2, "movie", "B"))

        assertFalse(store.hideItem(3, "movie", "A"))
        assertFalse(store.unhideItem(2, "movie", "A"))
        assertEquals(1, store.getHiddenKeys().size)
        assertTrue(store.isHidden(2, "movie"))
        assertFalse(store.isHidden(3, "movie"))
        store.setActiveProfileId("A")
        assertTrue(store.isHidden(1, "movie"))
        assertFalse(store.isHidden(2, "movie"))
        assertFalse(store.isHidden(3, "movie"))
    }

    @Test fun nullExpectedProfileKeepsLegacyBehaviourForListWriters() = withStore { store ->
        store.setActiveProfileId("B")
        assertTrue(store.addToWatchlist(wl(1)))
        assertTrue(store.addRadarItem(radar(1)))
        assertTrue(store.hideItem(1, "movie"))
        assertEquals(1, store.getWatchlist().size)
        assertEquals(1, store.getRadarItems().size)
        assertTrue(store.isHidden(1, "movie"))
        assertTrue(store.removeFromWatchlist(1, "movie"))
        assertTrue(store.removeRadarItem(1, "movie"))
        assertTrue(store.unhideItem(1, "movie"))
        assertTrue(store.getWatchlist().isEmpty())
        assertTrue(store.getRadarItems().isEmpty())
        assertFalse(store.isHidden(1, "movie"))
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
