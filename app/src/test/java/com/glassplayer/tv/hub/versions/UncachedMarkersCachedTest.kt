package com.glassplayer.tv.hub.versions

import com.glassplayer.tv.hub.data.ScraperStream
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A queue or status glyph must not mark a copy uncached when the same text says it is ready. */
class UncachedMarkersCachedTest {
    private fun uncached(name: String) = UncachedMarkers.isUncached(ScraperStream(infoHash = "h", name = name, title = "Film 2160p"))

    @Test
    fun debridPlusAndInstantCountAsCached() {
        for (cached in listOf("[DL+] 🔄", "[EN+] ⬇️", "Instant 🔎")) assertFalse(cached, uncached(cached))
    }

    @Test
    fun negatedOrExplicitTextStaysUncached() {
        for (text in listOf("not instant ⏳", "[dl] Film", "RD download · instant")) assertTrue(text, uncached(text))
    }
}
