package com.glassplayer.tv.hub.versions

import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.ui.isLikelyCachedOrDirect
import com.glassplayer.tv.hub.versions.VersionTestFixtures.caps1080
import com.glassplayer.tv.hub.versions.VersionTestFixtures.items500
import com.glassplayer.tv.hub.versions.VersionTestFixtures.ranked500
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AvailabilityResolverTest {
    private fun s(title: String, source: String = "", directUrl: String? = null, hash: String = "abc") =
        ScraperStream(infoHash = hash, title = title, source = source, directUrl = directUrl)

    /** The pre-D4 rule: a Boolean "has a positive marker"; absence of a marker meant "Needs Download". */
    private val legacyInstantRegex = Regex("(?i)(?:\\[?(?:RD|AD|PM|TB|DL|EN)\\+\\]?|⚡|\\bcached\\b|\\binstant\\b)")
    private fun legacyNeedsDownloadBadge(st: ScraperStream) =
        !(!st.directUrl.isNullOrBlank() || legacyInstantRegex.containsMatchIn("${st.title} ${st.source}"))

    @Test
    fun explicitMarkersDecide() {
        assertEquals(Availability.READY, AvailabilityResolver.resolve(s("Movie 1080p [RD+]")))
        assertEquals(Availability.READY, AvailabilityResolver.resolve(s("Movie 1080p", source = "⚡ Torrentio")))
        assertEquals(Availability.READY, AvailabilityResolver.resolve(s("Movie 1080p", directUrl = "https://example.invalid/x.mkv")))
        assertEquals(Availability.NEEDS_DOWNLOAD, AvailabilityResolver.resolve(s("Movie 1080p \u23F3 RD download")))
        assertEquals(Availability.NEEDS_DOWNLOAD, AvailabilityResolver.resolve(s("Movie 1080p uncached")))
    }

    @Test
    fun absenceOfAnyMarkerIsUnknown_notNeedsDownload() {
        val plain = s("Movie.2024.1080p.WEB-DL.x264-GRP")
        // Root cause: the legacy Boolean turned "no marker" into "Needs Download" on every card of a marker-less addon.
        assertTrue("legacy rule mislabels an unmarked copy", legacyNeedsDownloadBadge(plain))
        assertEquals(Availability.UNKNOWN, AvailabilityResolver.resolve(plain))
        assertFalse(AvailabilityResolver.canOrder(plain))
    }

    @Test
    fun cachedMarkerBeatsUncachedLookingEmoji() {
        assertEquals(Availability.READY, AvailabilityResolver.resolve(s("Movie 1080p [RD+] \u23F3")))
    }

    @Test
    fun orderOnlyForExplicitlyUncachedWithAHash() {
        assertTrue(AvailabilityResolver.canOrder(s("Movie \u23F3 not cached", hash = "h1")))
        assertFalse(AvailabilityResolver.canOrder(s("Movie \u23F3 not cached", hash = "")))
        assertFalse(AvailabilityResolver.canOrder(s("Movie [RD+]")))
    }

    @Test
    fun unknownCopiesShowNoAvailabilityLabelAndNoOrderAction() {
        val unknown = VersionTestFixtures.vi("u", availability = Availability.UNKNOWN)
        assertNull(VersionLabels.availabilityLabel(unknown.availability, LabelLang.EN))
        assertNull(VersionLabels.availabilityLabel(unknown.availability, LabelLang.AR))
        assertFalse(AvailabilityResolver.canOrder(unknown))
    }

    @Test
    fun singleSourceOfTruthAcross500Items_noCopyIsBothInstantAndNeedsDownload() {
        val ranked: List<RankedStream> = ranked500()
        val items = items500(caps1080)
        val byId = items.associateBy { it.id }
        assertEquals(500, byId.size)
        var ready = 0
        var needs = 0
        var unknown = 0
        for (r in ranked) {
            val a = AvailabilityResolver.resolve(r)
            // The existing Instant badge helper must agree exactly with the resolver (it now delegates).
            assertEquals(a == Availability.READY, isLikelyCachedOrDirect(r))
            when (a) {
                Availability.READY -> ready++
                Availability.NEEDS_DOWNLOAD -> needs++
                Availability.UNKNOWN -> unknown++
            }
        }
        assertTrue("fixture must exercise all three states", ready > 0 && needs > 0 && unknown > 0)
        for (item in items) {
            val label = VersionLabels.availabilityLabel(item.availability, LabelLang.EN)
            // never both the "ready" and the "get this copy" wording; unknown has neither
            assertEquals(item.availability == Availability.READY, label == "Ready to play")
            assertEquals(item.availability == Availability.NEEDS_DOWNLOAD, label?.startsWith("Get this copy") == true)
            assertEquals(item.availability == Availability.NEEDS_DOWNLOAD, AvailabilityResolver.canOrder(item))
        }
    }
}
