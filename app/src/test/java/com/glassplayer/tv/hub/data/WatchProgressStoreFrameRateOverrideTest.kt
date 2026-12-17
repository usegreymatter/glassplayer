package com.glassplayer.tv.hub.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class WatchProgressStoreFrameRateOverrideTest {

    private fun withDir(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("hub_fr_override").toFile()
        try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun store(dir: File) = WatchProgressStore(File(dir, "hub_watch_progress.json"))

    @Test fun saveGetAndReloadFromDisk() = withDir { dir ->
        val s = store(dir)
        assertEquals("auto", s.getFrameRateOverride("movie_1"))
        assertTrue(s.saveFrameRateOverride("movie_1", "on"))
        assertTrue(s.saveFrameRateOverride("movie_2", "off"))
        assertEquals("on", s.getFrameRateOverride("movie_1"))
        assertEquals("off", store(dir).getFrameRateOverride("movie_2")) // decoded from disk

        s.saveFrameRateOverride("movie_1", "auto") // auto removes the entry
        assertEquals("auto", store(dir).getFrameRateOverride("movie_1"))
        assertEquals("auto", s.getFrameRateOverride("movie_1"))
    }

    @Test fun profilesAreIsolatedAndLateWriteIsDropped() = withDir { dir ->
        val s = store(dir)
        s.setActiveProfileId("A")
        assertTrue(s.saveFrameRateOverride("movie_1", "on", expectedProfileId = "A"))
        s.setActiveProfileId("B")
        assertEquals("auto", s.getFrameRateOverride("movie_1"))
        assertFalse(s.saveFrameRateOverride("movie_1", "off", expectedProfileId = "A"))
        assertEquals("auto", s.getFrameRateOverride("movie_1"))
        s.setActiveProfileId("A")
        assertEquals("on", s.getFrameRateOverride("movie_1"))
    }

    @Test fun clearAllWipesOverrides() = withDir { dir ->
        val s = store(dir)
        s.saveFrameRateOverride("movie_1", "on")
        s.clearAll()
        assertEquals("auto", s.getFrameRateOverride("movie_1"))
        assertEquals("auto", store(dir).getFrameRateOverride("movie_1"))
    }
}
