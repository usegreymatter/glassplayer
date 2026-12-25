package com.glassplayer.tv.hub.versions

import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.SourceSearchQuery
import com.glassplayer.tv.hub.data.buildAlternateTitleQueries
import com.glassplayer.tv.hub.data.buildSourceLookupIds
import com.glassplayer.tv.hub.data.normalizeSearchTitle
import com.glassplayer.tv.hub.data.resolveStreamsImdbFirst
import com.glassplayer.tv.hub.versions.VersionTestFixtures.vi
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceSearchAndQualityTierTest {
    private fun stream(id: String) = ScraperStream(infoHash = "h$id", title = "Title $id")

    // ---- normalized alternate-title queries ----

    @Test
    fun normalizesDiacriticsPunctuationSeparatorsCaseAndWhitespace() {
        assertEquals("amelie", normalizeSearchTitle("  Amélie  "))
        assertEquals(
            "spider man across the spider verse",
            normalizeSearchTitle("Spider-Man: Across the Spider-Verse!")
        )
        assertEquals("dune part two", normalizeSearchTitle("Dune___Part\t\tTwo"))
        assertEquals("", normalizeSearchTitle("   "))
        assertEquals("الرسالة", SourceSearchQuery.normalizeSearchTitle("الرسالة"))
    }

    @Test
    fun alternateQueriesAreNormalizedDeduplicatedAndKeepPriorityOrder() {
        val queries = buildAlternateTitleQueries(
            primary = "  Amélie ",
            alternates = listOf("Amelie", "Le Fabuleux Destin d'Amélie Poulain", "  ", "AMELIE!")
        )
        assertEquals(
            listOf("amelie", "le fabuleux destin d amelie poulain"),
            queries
        )
        assertEquals(emptyList<String>(), buildAlternateTitleQueries("  ", listOf("...", " ")))
    }

    @Test
    fun lookupIdsPutNormalizedImdbFirstThenPositiveTmdbFallback() {
        assertEquals(listOf("tt1234567", "tmdb:550"), buildSourceLookupIds(" tt1234567 ", 550))
        assertEquals(listOf("tt1234567", "tmdb:550"), SourceSearchQuery.buildSourceLookupIds("TT1234567", 550))
        assertEquals(listOf("tt1234567"), buildSourceLookupIds("1234567", null))
        assertEquals(listOf("tmdb:550"), buildSourceLookupIds("  ", 550))
        assertEquals(emptyList<String>(), buildSourceLookupIds(null, 0))
        assertEquals(emptyList<String>(), buildSourceLookupIds("", -3))
    }

    @Test
    fun imdbFirstLookupShortCircuitsWhenImdbReturnsStreams() = runBlocking {
        val calls = mutableListOf<String>()
        val result = resolveStreamsImdbFirst("tt1234567", 550) { id ->
            calls += id
            if (id == "tt1234567") listOf(stream("imdb")) else listOf(stream("tmdb"))
        }
        assertEquals(listOf("imdb"), result.map { it.infoHash.removePrefix("h") })
        assertEquals(listOf("tt1234567"), calls)
    }

    @Test
    fun fallsBackToTmdbOnlyWhenImdbLookupIsEmpty() = runBlocking {
        val calls = mutableListOf<String>()
        val result = resolveStreamsImdbFirst("tt1234567", 550) { id ->
            calls += id
            if (id == "tt1234567") emptyList() else listOf(stream("tmdb"))
        }
        assertEquals(listOf("tmdb"), result.map { it.infoHash.removePrefix("h") })
        assertEquals(listOf("tt1234567", "tmdb:550"), calls)

        val tmdbOnlyCalls = mutableListOf<String>()
        val tmdbOnly = resolveStreamsImdbFirst(null, 550) { id ->
            tmdbOnlyCalls += id
            listOf(stream(id))
        }
        assertEquals(1, tmdbOnly.size)
        assertEquals(listOf("tmdb:550"), tmdbOnlyCalls)

        assertTrue(resolveStreamsImdbFirst(null, null) { error("must not fetch") }.isEmpty())
    }

    // ---- quality tiers ----

    private fun tierItems() = listOf(
        vi("uhd-remux-dv", gb = 70.0, res = ResolutionTier.UHD_4K, source = SourceType.REMUX, hdr = HdrType.DV, score = 60),
        vi("uhd-remux-hdr", gb = 62.0, res = ResolutionTier.UHD_4K, source = SourceType.REMUX, hdr = HdrType.HDR10, score = 80),
        vi("uhd-web", gb = 18.0, res = ResolutionTier.UHD_4K, source = SourceType.WEB, hdr = HdrType.HDR10, score = 70),
        vi("uhd-web-low", gb = 14.0, res = ResolutionTier.UHD_4K, source = SourceType.WEB, hdr = HdrType.SDR, score = 40),
        vi("fhd-fast", gb = 6.0, res = ResolutionTier.FHD, source = SourceType.WEB, score = 55),
        vi("fhd-remux-slow", gb = 45.0, res = ResolutionTier.FHD, source = SourceType.REMUX, audio = AudioClass.CINEMA, score = 65),
        vi("arabic-fast", gb = 8.0, res = ResolutionTier.FHD, source = SourceType.WEB, arabic = true, score = 50),
        vi("arabic-subs", gb = 2.0, res = ResolutionTier.HD, source = SourceType.WEB, score = 30)
            .copy(hasArabicSubs = true),
        vi("hd-other", gb = 1.5, res = ResolutionTier.HD, source = SourceType.WEB, score = 20)
    )

    @Test
    fun groupsIntoOrderedNonEmptyQualityTiersWithExactLabels() {
        val groups = VersionGrouping.groupByQualityTier(tierItems())
        assertEquals(
            listOf(
                QualityTier.UHD_DV_HDR_REMUX,
                QualityTier.UHD_WEB,
                QualityTier.FHD_FAST,
                QualityTier.ARABIC_AUDIO_SUBS,
                QualityTier.OTHER
            ),
            groups.map { it.tier }
        )
        assertEquals(
            listOf("4K DV/HDR Remux", "4K Web", "1080p Fast", "Arabic Audio/Subs", "Other"),
            groups.map { it.label }
        )
        assertEquals(setOf("uhd-remux-dv", "uhd-remux-hdr"), groups[0].items.map { it.id }.toSet())
        assertEquals(setOf("uhd-web", "uhd-web-low"), groups[1].items.map { it.id }.toSet())
        assertEquals(listOf("fhd-fast"), groups[2].items.map { it.id })
        assertEquals(setOf("arabic-fast", "arabic-subs"), groups[3].items.map { it.id }.toSet())
        assertEquals(setOf("fhd-remux-slow", "hd-other"), groups[4].items.map { it.id }.toSet())
    }

    @Test
    fun qualityTiersSortEachGroupBestFirstAndSkipEmptyGroups() {
        val groups = VersionGrouping.groupByQualityTier(
            listOf(
                vi("low", gb = 12.0, res = ResolutionTier.UHD_4K, source = SourceType.WEB, score = 40),
                vi("high", gb = 18.0, res = ResolutionTier.UHD_4K, source = SourceType.WEB, score = 90)
            )
        )
        assertEquals(listOf(QualityTier.UHD_WEB), groups.map { it.tier })
        assertEquals(listOf("high", "low"), groups.single().items.map { it.id })

        val onlyOther = VersionGrouping.groupByQualityTier(listOf(vi("sd", res = ResolutionTier.SD)))
        assertEquals(listOf(QualityTier.OTHER), onlyOther.map { it.tier })
        assertEquals("Other", onlyOther.single().label)
        assertTrue(VersionGrouping.groupByQualityTier(emptyList()).isEmpty())
    }

    // ---- best instant play ----

    @Test
    fun bestInstantPlayPrefersReadyQuickStartWebOverOversizedReadyCopy() {
        val oversized = vi("oversized", gb = 70.0, res = ResolutionTier.FHD, source = SourceType.REMUX, score = 95)
        val webUnknownSize = vi("web-nosize", gb = null, res = ResolutionTier.FHD, source = SourceType.WEB, score = 40)
        val quick = vi("quick", gb = 8.0, res = ResolutionTier.FHD, source = SourceType.OTHER, score = 60)
        val pick = VersionPicker.bestInstantPlay(listOf(oversized, webUnknownSize, quick))
        assertNotNull(pick)
        // READY quick/web candidates outrank the oversized remux; best score among them wins.
        assertEquals("quick", pick!!.id)
        assertEquals("web-nosize", VersionPicker.bestInstantPlay(listOf(oversized, webUnknownSize))!!.id)
    }

    @Test
    fun bestInstantPlayRejectsCamBrokenColourAndCappedCopiesWhenFittingReadyExists() {
        val cam = vi("cam", score = 99).copy(isCam = true)
        val broken = vi("broken", score = 98).copy(
            fit = DisplayFit(resolutionCapped = true, hdrUnsupported = true, effectiveHdr = HdrType.SDR, brokenColour = true)
        )
        val capped = vi("capped", score = 97).copy(
            fit = DisplayFit(resolutionCapped = true, hdrUnsupported = false, effectiveHdr = HdrType.SDR)
        )
        val unknown = vi("unknown", score = 90, availability = Availability.UNKNOWN)
        val needs = vi("needs", score = 95, availability = Availability.NEEDS_DOWNLOAD)
        val ready = vi("ready", score = 30, availability = Availability.READY)
        val pick = VersionPicker.bestInstantPlay(listOf(cam, broken, capped, unknown, needs, ready))
        assertEquals("ready", pick!!.id)
        // Only non-CAM is broken; fallback still avoids CAM and returns the least-bad copy.
        assertEquals("broken", VersionPicker.bestInstantPlay(listOf(cam, broken))!!.id)
        assertNull(VersionPicker.bestInstantPlay(listOf(cam.copy(id = "cam-only"), cam.copy(id = "cam-two"))))
        assertNull(VersionPicker.bestInstantPlay(emptyList()))
    }

    @Test
    fun bestInstantPlayFallsBackDeterministicallyWhenNoReadyCopyExists() {
        val needsHigh = vi("needs-high", gb = 70.0, score = 95, availability = Availability.NEEDS_DOWNLOAD)
        val unknownLow = vi("unknown-low", gb = 10.0, score = 20, availability = Availability.UNKNOWN)
        val unknownHigh = vi("unknown-high", gb = 12.0, score = 60, availability = Availability.UNKNOWN)
        val pick = VersionPicker.bestInstantPlay(listOf(needsHigh, unknownLow, unknownHigh))
        assertEquals("unknown-high", pick!!.id)
        // Same inputs in a different order give the same answer.
        assertEquals(
            "unknown-high",
            VersionPicker.bestInstantPlay(listOf(unknownHigh, needsHigh, unknownLow))!!.id
        )
        // When only NEEDS_DOWNLOAD copies remain, the highest-scored fitting one is returned.
        assertEquals(
            "needs-high",
            VersionPicker.bestInstantPlay(listOf(needsHigh, unknownLow.copy(availability = Availability.NEEDS_DOWNLOAD)))!!.id
        )
    }

    @Test
    fun bestInstantPlayPrefersFittingUnknownOverBrokenReadyFallback() {
        val brokenReady = vi("broken-ready", score = 99, availability = Availability.READY).copy(
            fit = DisplayFit(resolutionCapped = false, hdrUnsupported = true, effectiveHdr = HdrType.SDR, brokenColour = true)
        )
        val fittingUnknown = vi("fit-unknown", score = 40, availability = Availability.UNKNOWN)
        assertEquals("fit-unknown", VersionPicker.bestInstantPlay(listOf(brokenReady, fittingUnknown))!!.id)
    }
}
