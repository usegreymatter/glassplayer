package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.TmdbClient
import com.glassplayer.tv.hub.ui.SpatialDeckKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V77DiscoveryStressTest {

    @Test
    fun discoveryVibes_haveSaneRatingVoteAndRuntimeBounds() {
        val vibes = TmdbClient.DiscoveryVibe.entries
        assertEquals(6, vibes.size)

        val hiddenGems = TmdbClient.DiscoveryVibe.HIDDEN_GEMS
        assertTrue("Hidden Gems must filter out low-vote noise", hiddenGems.minVotes >= 300)
        assertNotNull("Hidden Gems must cap maxVotes to exclude overplayed blockbusters", hiddenGems.maxVotes)
        assertTrue(hiddenGems.maxVotes!! in 1_000..10_000)
        assertTrue(hiddenGems.minRating >= 7.5)

        val quickWatch = TmdbClient.DiscoveryVibe.QUICK_WATCH
        assertEquals(95, quickWatch.maxRuntimeMin)

        val critics = TmdbClient.DiscoveryVibe.CRITICS_8_PLUS
        assertTrue(critics.minRating >= 8.0)
        assertTrue(critics.minVotes >= 1_000)
    }

    @Test
    fun spatialDeckKind_includesLazyForYouDeck() {
        assertTrue(SpatialDeckKind.FOR_YOU.isLazyRemote)
        assertEquals("for_you", SpatialDeckKind.FOR_YOU.deckKey)
        assertEquals("For You", SpatialDeckKind.FOR_YOU.label)
    }
}
