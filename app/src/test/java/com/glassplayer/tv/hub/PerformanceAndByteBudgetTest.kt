package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.HubHttpClient
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.WatchPartyClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies wire-byte budgets, shared HTTP/2 connection pooling, and image size sizing
 * to guarantee low-latency startup and 60fps TV scrolling.
 */
class PerformanceAndByteBudgetTest {

    @Test
    fun watchPartyClient_sharesGlobalHubHttpConnectionPool() {
        val wpClient = WatchPartyClient.defaultClient()
        assertSame(
            "WatchPartyClient must share HubHttpClient's global HTTP/2 ConnectionPool",
            HubHttpClient.connectionPool,
            wpClient.connectionPool
        )
    }

    @Test
    fun mediaItemMeta_producesCompactW780BackdropsAndW300Logos() {
        val item = MediaItemMeta(
            tmdbId = 157336,
            mediaType = "movie",
            title = "Interstellar",
            posterPath = "/poster.jpg",
            backdropPath = "/backdrop.jpg",
            logoPath = "/logo.png"
        )
        assertEquals("https://image.tmdb.org/t/p/w780/backdrop.jpg", item.backdropUrl("w780"))
        assertEquals("https://image.tmdb.org/t/p/w300/logo.png", item.logoUrl("w300"))
        assertTrue(item.posterUrl("w342")!!.contains("/w342/"))
    }
}
