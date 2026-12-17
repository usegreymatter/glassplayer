package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.HubHttpClient
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.WatchPartyClient
import com.glassplayer.tv.hub.data.cinemetaPosterUpgrade
import com.glassplayer.tv.hub.ui.CONTINUE_WATCHING_MAX_DECODE_WIDTH_PX
import com.glassplayer.tv.hub.ui.ImageDecodeSize
import com.glassplayer.tv.hub.ui.fullBleedDecodeSize
import com.glassplayer.tv.hub.ui.fullBleedFallbackUrl
import com.glassplayer.tv.hub.ui.fullBleedPrimaryUrl
import com.glassplayer.tv.hub.ui.optimizedDecodeSize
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

    private val w1280 = "https://image.tmdb.org/t/p/w1280/backdrop.jpg"

    @Test
    fun launchOverlayAndFullBleedPrefetch_shareUrlAndDecodeKey() {
        // Launch overlay and prefetchBackdrop(fullBleed = true) both go through these two functions.
        for (compact in listOf(false, true)) {
            val launchUrl = fullBleedPrimaryUrl(w1280, compact)
            val prefetchUrl = fullBleedPrimaryUrl(w1280, compact)
            assertEquals(prefetchUrl, launchUrl)
            assertEquals(
                fullBleedDecodeSize(compact),
                optimizedDecodeSize(w1280, 960, 540, highQuality = true, isCompact = compact, fullBleed = true)
            )
        }
    }

    @Test
    fun fullBleed_decodeSizes_highAndCompact() {
        assertEquals(ImageDecodeSize(1920, 1080), fullBleedDecodeSize(false))
        assertEquals(ImageDecodeSize(960, 540), fullBleedDecodeSize(true))
        assertEquals("https://image.tmdb.org/t/p/w1920/backdrop.jpg", fullBleedPrimaryUrl(w1280, false))
        assertEquals(w1280, fullBleedPrimaryUrl(w1280, true))
    }

    @Test
    fun fullBleed_w1920FallsBackToW1280() {
        val primary = fullBleedPrimaryUrl(w1280, false)
        assertEquals(w1280, fullBleedFallbackUrl(primary))
        assertEquals(null, fullBleedFallbackUrl(w1280))
    }

    @Test
    fun episodeStills_w780_decodeLandscapeUpTo780x440() {
        val url = "https://image.tmdb.org/t/p/w780/still.jpg"
        // 4K density: 236x118dp -> 708x354 raw -> 1.5x = 1062x531, capped at 780x440 (not 500 wide).
        assertEquals(ImageDecodeSize(780, 440), optimizedDecodeSize(url, 708, 354, false, false))
        assertEquals(ImageDecodeSize(640, 360), optimizedDecodeSize(url, 708, 354, false, true))
        // Portrait posters keep the 500x750 cap.
        assertEquals(ImageDecodeSize(500, 750), optimizedDecodeSize("https://x/w500/p.jpg", 600, 900, false, false))
    }

    @Test
    fun continueWatchingCards_decodeAtMost720Wide() {
        val cwUrl = "https://image.tmdb.org/t/p/w780/b.jpg"
        val size = optimizedDecodeSize(cwUrl, 708, 399, false, false, maxWidthPx = CONTINUE_WATCHING_MAX_DECODE_WIDTH_PX)
        assertTrue(size.width <= 720)
        // Even an old-style w1280 URL (backdrop sniff) is capped, not decoded at 1280x720.
        val legacy = optimizedDecodeSize(w1280, 708, 399, false, false, maxWidthPx = CONTINUE_WATCHING_MAX_DECODE_WIDTH_PX)
        assertTrue(legacy.width <= 720)
    }

    @Test
    fun cinemetaPoster_smallRewrittenToMedium() {
        assertEquals(
            "https://images.metahub.space/poster/medium/tt0816692/img",
            cinemetaPosterUpgrade("https://images.metahub.space/poster/small/tt0816692/img")
        )
        assertEquals(null, cinemetaPosterUpgrade(null))
    }
}
