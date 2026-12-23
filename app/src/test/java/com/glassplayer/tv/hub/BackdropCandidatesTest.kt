package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.ui.BoundedUrlSet
import com.glassplayer.tv.hub.ui.backdropCandidates
import org.junit.Assert.assertEquals
import org.junit.Test

class BackdropCandidatesTest {
    private fun u(size: String) = "https://image.tmdb.org/t/p/$size/b.jpg"

    @Test
    fun tierByKnownBadByInput_table() {
        for (input in listOf("w780", "w1280", "w1920", "original")) {
            val bad = BoundedUrlSet(8)
            // High & Compact both normalize to the single documented w1280 CDN tier (no undocumented w1920 404).
            assertEquals(input, listOf(u("w1280")), backdropCandidates(u(input), false, bad))
            assertEquals(input, listOf(u("w1280")), backdropCandidates(u(input), true, bad))
            bad.add(u("w1920"))
            assertEquals(input, listOf(u("w1280")), backdropCandidates(u(input), false, bad))
            assertEquals(input, listOf(u("w1280")), backdropCandidates(u(input), true, bad))
        }
    }

    @Test
    fun neverEmpty_andEdgeInputs() {
        val bad = BoundedUrlSet(8).apply { add(u("w1920")); add(u("w1280")) }
        assertEquals(listOf(u("w1280")), backdropCandidates(u("w1920"), false, bad))
        assertEquals(emptyList<String>(), backdropCandidates(null, false))
        assertEquals(emptyList<String>(), backdropCandidates("  ", true))
        assertEquals(listOf("https://x.example/a.jpg"), backdropCandidates("https://x.example/a.jpg", false))
    }
}
