package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.MediaItemMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusAfterMutationTest {
    @Test fun tileRemoved_focusesTheFirstNewRow() {
        val old = listOf("continue_watching", "trending_movies", "explore")
        val new = listOf("continue_watching", "trending_movies", "provider_NETFLIX", "provider_MAX")
        assertEquals("provider_NETFLIX", FocusAfterMutation.target(old, new, "explore"))
    }

    @Test fun focusedKeyStillThere_staysPut() {
        assertEquals("b", FocusAfterMutation.target(listOf("a", "b"), listOf("new", "a", "b"), "b"))
    }

    @Test fun removedWithNothingNew_takesWhatNowSitsThere() {
        assertEquals("c", FocusAfterMutation.target(listOf("a", "b", "c"), listOf("a", "c"), "b"))
        assertEquals("b", FocusAfterMutation.target(listOf("a", "b", "c"), listOf("a", "b"), "c"))
    }

    @Test fun neverNullWhileSomethingIsLeft() {
        assertEquals("a", FocusAfterMutation.target(emptyList(), listOf("a"), null))
        assertEquals("a", FocusAfterMutation.target(listOf("a"), listOf("a"), "gone"))
        assertNull(FocusAfterMutation.target(listOf("a"), emptyList(), "a"))
    }

    @Test fun heroFacts_fillOnlyWhatAStoredEntryLacks() {
        val stored = MediaItemMeta(tmdbId = 7, mediaType = "movie", title = "Stored", posterPath = "/mine.jpg")
        val details = MediaItemMeta(
            tmdbId = 7, mediaType = "movie", title = "Details", year = 2021, rating = 7.4, overview = "Plot",
            posterPath = "/other.jpg", backdropPath = "/b.jpg"
        )
        assertTrue(needsHeroFacts(stored))
        val hero = stored.withHeroFacts(details)
        assertEquals(listOf("Stored", "/mine.jpg", "/b.jpg", "Plot"), listOf(hero.title, hero.posterPath, hero.backdropPath, hero.overview))
        assertEquals(2021, hero.year)
        assertEquals(7.4, hero.rating, 0.0)
        assertFalse(needsHeroFacts(hero))
    }
}
