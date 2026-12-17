package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.TmdbDiskCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TmdbDiskCacheTest {
    @get:Rule val tmp = TemporaryFolder()

    private var now = 1_000_000L

    private fun cache(maxBytes: Long = 1_000_000L, maxEntries: Int = 100) =
        TmdbDiskCache(tmp.newFolder(), maxBytes, maxEntries) { now }

    @Test fun freshHitThenExpiresByEndpointClass() {
        val c = cache()
        c.put("/trending/movie/week?page=1", "{\"a\":1}")
        c.put("/movie/42", "{\"d\":1}")
        assertEquals("{\"a\":1}", c.getFresh("/trending/movie/week?page=1"))
        now += TmdbDiskCache.LIST_TTL_MS + 1
        assertNull(c.getFresh("/trending/movie/week?page=1"))
        assertEquals("{\"d\":1}", c.getFresh("/movie/42")) // details live longer
        assertNotNull(c.getStale("/trending/movie/week?page=1"))
        now += TmdbDiskCache.STALE_IF_ERROR_MS
        assertNull(c.getStale("/trending/movie/week?page=1"))
    }

    @Test fun searchIsNeverPersisted() {
        val c = cache()
        c.put("/search/multi?query=dune", "{}")
        assertFalse(TmdbDiskCache.isCacheable("/search/multi?query=dune"))
        assertNull(c.get("/search/multi?query=dune"))
    }

    @Test fun noCredentialOrKeyMaterialOnDisk() {
        val dir = tmp.newFolder()
        val c = TmdbDiskCache(dir) { now }
        c.put("/trending/all/week?page=1", "{\"results\":[]}")
        dir.listFiles()!!.forEach { f ->
            assertTrue(f.name.matches(Regex("[0-9a-f]{64}\\.json")))
            assertFalse(f.readText().contains("api_key"))
        }
    }

    @Test fun boundedByEntryCountEvictingOldest() {
        val dir = tmp.newFolder()
        val c = TmdbDiskCache(dir, maxEntries = 3) { now }
        for (i in 1..6) {
            now += 10
            c.put("/movie/$i", "{\"i\":$i}")
            // file mtime granularity on some FS is coarse; make order explicit
            dir.listFiles()!!.maxByOrNull { it.lastModified() }?.setLastModified(now)
        }
        assertTrue(dir.listFiles()!!.size <= 3)
        assertNotNull(c.get("/movie/6"))
    }

    @Test fun corruptEntryIsMiss() {
        val dir = tmp.newFolder()
        val c = TmdbDiskCache(dir) { now }
        c.put("/movie/9", "{}")
        dir.listFiles()!!.single().writeText("garbage-without-newline")
        assertNull(c.get("/movie/9"))
    }
}
