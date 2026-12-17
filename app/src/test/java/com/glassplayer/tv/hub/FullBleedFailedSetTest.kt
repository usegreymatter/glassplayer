package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.ui.BoundedUrlSet
import com.glassplayer.tv.hub.ui.fullBleedPrimaryUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FullBleedFailedSetTest {
    private val w1280 = "https://image.tmdb.org/t/p/w1280/b.jpg"
    private val w1920 = "https://image.tmdb.org/t/p/w1920/b.jpg"

    @Test
    fun knownBadW1920GoesStraightToW1280() {
        val bad = BoundedUrlSet(64)
        assertEquals(w1920, fullBleedPrimaryUrl(w1280, false, bad))
        bad.add(w1920)
        assertEquals(w1280, fullBleedPrimaryUrl(w1280, false, bad))
        assertEquals(w1280, fullBleedPrimaryUrl("https://image.tmdb.org/t/p/w780/b.jpg", false, bad))
    }

    @Test
    fun setIsBounded() {
        val set = BoundedUrlSet(4)
        repeat(20) { set.add("u$it") }
        assertTrue(set.size <= 4)
        assertTrue(set.contains("u19"))
    }
}
