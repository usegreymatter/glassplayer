package com.glassplayer.tv.hub.versions

import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.StreamScraperClient
import org.junit.Assert.assertEquals
import org.junit.Test

/** The cached marker lives in the addon `name`; dropping it let a decorative glyph mean "Needs Download". */
class AddonNameAvailabilityTest {
    private fun parsed(name: String, title: String) = StreamScraperClient.parseStreamMetadata(
        title = title, name = name, infoHash = "", directUrl = "https://example.invalid/play/1"
    )

    private val description = "Dune.2021.2160p.REMUX.DV.HDR10.mkv\n💾 80 GB 🔎 SomeIndexer"

    @Test
    fun lightningNameBeatsTheIndexerGlyph() {
        assertEquals(Availability.READY, AvailabilityResolver.resolve(parsed("[RD⚡] Addon 2160p", description)))
        assertEquals(Availability.READY, AvailabilityResolver.resolve(parsed("[RD+] Addon 4k", description)))
    }

    @Test
    fun parserKeepsTheName() {
        assertEquals("[RD+] Addon 4k", parsed("[RD+] Addon 4k", description).name)
    }

    @Test
    fun explicitUncachedStatementWinsOverUrlAndCachedMarker() {
        assertEquals(Availability.NEEDS_DOWNLOAD, AvailabilityResolver.resolve(parsed("[RD download] Addon", "Movie")))
        assertEquals(Availability.NEEDS_DOWNLOAD, AvailabilityResolver.resolve(parsed("[RD+] Addon", "Movie uncached")))
    }

    @Test
    fun nameAloneMarksAHashOnlyCopyReady() {
        val s = ScraperStream(infoHash = "abc", title = "Movie 1080p", name = "[RD+] Addon")
        assertEquals(Availability.READY, AvailabilityResolver.resolve(s))
    }
}
