package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.StreamingProvider
import com.glassplayer.tv.hub.ui.SpatialDeckKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V76SpatialInfiniteDecksTest {

    @Test
    fun spatialDeckKinds_coverCoreGenresAndStreamingServicesWithUniqueKeys() {
        val all = SpatialDeckKind.entries
        assertEquals(all.size, all.map { it.deckKey }.toSet().size)

        val lazyGenres = all.filter { it.deckKey.startsWith("genre_") }
        val lazyProviders = all.filter { it.deckKey.startsWith("provider_") }

        assertTrue("Expected at least 7 curated genre decks", lazyGenres.size >= 7)
        assertTrue("Expected at least 5 streaming service decks", lazyProviders.size >= 5)

        lazyGenres.forEach { deck ->
            assertTrue(deck.isLazyRemote)
            val genreId = deck.deckKey.removePrefix("genre_").toIntOrNull()
            assertNotNull("Invalid genreId in ${deck.deckKey}", genreId)
            assertTrue(genreId!! > 0)
        }

        lazyProviders.forEach { deck ->
            assertTrue(deck.isLazyRemote)
            val providerName = deck.deckKey.removePrefix("provider_")
            val parsed = StreamingProvider.valueOf(providerName)
            assertNotNull("Provider ${parsed.name} must have a TMDB ID", parsed.tmdbProviderId)
        }

        assertFalse(SpatialDeckKind.CONTINUE_WATCHING.isLazyRemote)
        assertFalse(SpatialDeckKind.MY_LIBRARY.isLazyRemote)
        assertFalse(SpatialDeckKind.TRENDING_MOVIES.isLazyRemote)
        assertFalse(SpatialDeckKind.TRENDING_SHOWS.isLazyRemote)
    }
}
