package com.glassplayer.tv.hub.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class P2RdCacheKeyTest {
    private val hash = "ABCDEF0123456789ABCDEF0123456789ABCDEF01"

    @Test
    fun fileIdxZeroAndFileIdOneNeverShareAKey() {
        // idx 0 resolves to RD file id 1; the id-keyed write must not be readable as idx 1.
        val idxOne = RealDebridClient.fileIdxCacheKey(hash, 1, 1, 2)
        val idOne = RealDebridClient.fileIdCacheKey(hash, 1, 1, 2)
        assertNotEquals(idxOne, idOne)
    }

    @Test
    fun poisonedIdWriteDoesNotServeIndexLookup() {
        val cache = HashMap<String, String>()
        // stream with fileIdx=0 resolved to file id 1
        cache[RealDebridClient.fileIdxCacheKey(hash, 0, 1, 1)] = "episode1"
        cache[RealDebridClient.fileIdCacheKey(hash, 1, 1, 1)] = "episode1"
        // a different stream with fileIdx=1 must miss
        assertEquals(null, cache[RealDebridClient.fileIdxCacheKey(hash, 1, 1, 1)])
    }

    @Test
    fun keysAreCaseInsensitiveOnHashAndHandleNulls() {
        assertEquals(
            RealDebridClient.fileIdxCacheKey(hash, null, null, null),
            RealDebridClient.fileIdxCacheKey(hash.lowercase(), null, null, null)
        )
        assertNotEquals(
            RealDebridClient.fileIdxCacheKey(hash, 0, 1, 1),
            RealDebridClient.fileIdxCacheKey(hash, null, 1, 1)
        )
    }
}
