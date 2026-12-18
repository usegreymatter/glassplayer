package com.glassplayer.tv.hub.versions

import com.glassplayer.tv.hub.versions.VersionTestFixtures.caps1080
import com.glassplayer.tv.hub.versions.VersionTestFixtures.caps4kDv
import com.glassplayer.tv.hub.versions.VersionTestFixtures.caps4kHdr10Plus
import com.glassplayer.tv.hub.versions.VersionTestFixtures.items500
import com.glassplayer.tv.hub.versions.VersionTestFixtures.vi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionGroupingTest {

    @Test
    fun groupsAreResolutionBySourceCollapsedToThreeWithShowAllCount() {
        val groups = VersionGrouping.build(items500())
        assertTrue(groups.isNotEmpty())
        for (g in groups) {
            assertTrue(g.visibleItems.size <= VersionGrouping.COLLAPSED_COUNT)
            if (g.items.size > VersionGrouping.COLLAPSED_COUNT) {
                assertEquals(VersionGrouping.COLLAPSED_COUNT, g.visibleItems.size)
                assertEquals(g.items.size, g.showAllCount)
            } else {
                assertNull(g.showAllCount)
            }
        }
        val uhdRemux = groups.first { it.key == GroupKey.UHD_REMUX }
        assertTrue("4K remux cluster should be big", uhdRemux.items.size > 3)
        assertTrue(uhdRemux.items.all { it.resolution == ResolutionTier.UHD_4K && it.source == SourceType.REMUX })
        assertTrue(uhdRemux.minSizeBytes!! >= 60L * VersionItem.GB)
    }

    @Test
    fun expandingAGroupShowsEverything() {
        val groups = VersionGrouping.build(items500(), expandedGroups = setOf(GroupKey.UHD_REMUX))
        val g = groups.first { it.key == GroupKey.UHD_REMUX }
        assertTrue(g.expanded)
        assertEquals(g.items, g.visibleItems)
        assertNull(g.showAllCount)
        assertTrue(groups.first { it.key == GroupKey.FHD_ENCODE }.visibleItems.size <= 3)
    }

    @Test
    fun groupsOrderedWithNotReadyLastAndHoldingOnlyNeedsDownloadCopies() {
        val groups = VersionGrouping.build(items500())
        val keys = groups.map { it.key }
        assertEquals(keys.sortedBy { it.ordinal }, keys)
        assertTrue("fixture must contain a Not ready yet group", GroupKey.NOT_READY in keys)
        assertEquals(GroupKey.NOT_READY, keys.last())
        assertTrue("NOT_READY must be the only group of uncached copies", keys.count { it == GroupKey.NOT_READY } == 1)
        for (g in groups) {
            val allNeeds = g.items.all { it.availability == Availability.NEEDS_DOWNLOAD }
            assertEquals(g.key == GroupKey.NOT_READY, allNeeds)
        }
    }

    @Test
    fun noCopyIsLostByGrouping_headerCountsAddUpTo500() {
        val groups = VersionGrouping.build(items500())
        assertEquals(500, groups.sumOf { it.copyCount })
        assertTrue("near-duplicates must have been folded", groups.sumOf { it.items.size } < 500)
    }

    @Test
    fun nearDuplicatesWithin5PercentCollapseToOneRepresentative() {
        val items = listOf(
            vi("a", gb = 10.0, score = 60),
            vi("b", gb = 10.4, score = 55),   // 3.8% from a  -> folded
            vi("c", gb = 10.9, score = 50),   // 8.3% from a  -> own representative
            vi("d", gb = 10.1, hdr = HdrType.HDR10, score = 50), // different HDR -> never folded
            vi("e", gb = null, score = 40),   // unknown size never folds
            vi("f", gb = null, score = 39)
        )
        val out = VersionGrouping.collapseNearDuplicates(items).associateBy { it.id }
        assertEquals(setOf("a", "c", "d", "e", "f"), out.keys)
        assertEquals(1, out.getValue("a").similarCount)
        assertEquals(0, out.getValue("c").similarCount)
    }

    @Test
    fun readyCopyBecomesTheRepresentativeOfItsDuplicates() {
        val items = listOf(
            vi("needs", gb = 10.0, score = 90, availability = Availability.NEEDS_DOWNLOAD),
            vi("ready", gb = 10.1, score = 50, availability = Availability.READY)
        )
        val out = VersionGrouping.collapseNearDuplicates(items)
        assertEquals(listOf("ready"), out.map { it.id })
        assertEquals(1, out.single().similarCount)
    }

    @Test
    fun groupKeysFollowResolutionAndSource() {
        fun key(res: ResolutionTier, src: SourceType, a: Availability = Availability.READY) =
            VersionGrouping.groupKeyOf(vi("x", res = res, source = src, availability = a))
        assertEquals(GroupKey.UHD_REMUX, key(ResolutionTier.UHD_4K, SourceType.REMUX))
        assertEquals(GroupKey.UHD_ENCODE, key(ResolutionTier.UHD_4K, SourceType.WEB))
        assertEquals(GroupKey.UHD_ENCODE, key(ResolutionTier.UHD_4K, SourceType.OTHER))
        assertEquals(GroupKey.FHD_REMUX, key(ResolutionTier.FHD, SourceType.REMUX))
        assertEquals(GroupKey.FHD_ENCODE, key(ResolutionTier.FHD, SourceType.WEB))
        assertEquals(GroupKey.HD_AND_LOWER, key(ResolutionTier.HD, SourceType.REMUX))
        assertEquals(GroupKey.HD_AND_LOWER, key(ResolutionTier.UNKNOWN, SourceType.WEB))
        assertEquals(GroupKey.NOT_READY, key(ResolutionTier.UHD_4K, SourceType.REMUX, Availability.NEEDS_DOWNLOAD))
        assertEquals(GroupKey.FHD_ENCODE, key(ResolutionTier.FHD, SourceType.WEB, Availability.UNKNOWN))
    }

    // ---- filters ----

    private val pool = listOf(
        vi("uhd-dv", gb = 70.0, res = ResolutionTier.UHD_4K, source = SourceType.REMUX, hdr = HdrType.DV, audio = AudioClass.CINEMA),
        vi("uhd-web", gb = 18.0, res = ResolutionTier.UHD_4K, hdr = HdrType.HDR10, audio = AudioClass.SURROUND),
        vi("fhd-ar", gb = 6.0, audio = AudioClass.STEREO, arabic = true),
        vi("fhd-big", gb = 45.0, source = SourceType.REMUX, audio = AudioClass.CINEMA),
        vi("hd", gb = 2.0, res = ResolutionTier.HD, audio = AudioClass.STEREO)
    )

    private fun ids(f: VersionFilterState) = f.apply(pool).map { it.id }.toSet()

    @Test
    fun filtersByQualityHdrSizeAudioAndArabic() {
        assertEquals(setOf("uhd-dv", "uhd-web"), ids(VersionFilterState(qualities = setOf(ResolutionTier.UHD_4K))))
        assertEquals(setOf("uhd-dv"), ids(VersionFilterState(hdrTypes = setOf(HdrType.DV))))
        assertEquals(setOf("fhd-ar", "hd"), ids(VersionFilterState(sizes = setOf(SizeBucket.UNDER_10))))
        assertEquals(setOf("uhd-web"), ids(VersionFilterState(sizes = setOf(SizeBucket.FROM_10_TO_30))))
        assertEquals(setOf("fhd-big"), ids(VersionFilterState(sizes = setOf(SizeBucket.FROM_30_TO_60))))
        assertEquals(setOf("uhd-dv"), ids(VersionFilterState(sizes = setOf(SizeBucket.OVER_60))))
        assertEquals(setOf("uhd-dv", "fhd-big"), ids(VersionFilterState(audio = setOf(AudioClass.CINEMA))))
        assertEquals(setOf("fhd-ar", "hd"), ids(VersionFilterState(audio = setOf(AudioClass.STEREO))))
        assertEquals(setOf("fhd-ar"), ids(VersionFilterState(arabicOnly = true)))
        assertEquals(pool.map { it.id }.toSet(), ids(VersionFilterState.DEFAULT))
        // combined filters are an AND
        assertEquals(setOf("uhd-dv"), ids(VersionFilterState(qualities = setOf(ResolutionTier.UHD_4K), audio = setOf(AudioClass.CINEMA))))
    }

    @Test
    fun sizeFilterExcludesCopiesWithUnknownSize() {
        val unknown = vi("nosize", gb = null)
        assertTrue(VersionFilterState(sizes = setOf(SizeBucket.UNDER_10)).apply(listOf(unknown)).isEmpty())
    }

    @Test
    fun sortsBestSmallestLargestMostSources() {
        val items = listOf(
            vi("a", gb = 30.0, score = 60, sources = 5, res = ResolutionTier.FHD),
            vi("b", gb = 5.0, score = 90, sources = 50),
            vi("c", gb = 130.0, score = 70, sources = 20)
        )
        fun order(sort: VersionSort) = VersionGrouping.build(items, VersionFilterState(sort = sort)).single().items.map { it.id }
        assertEquals(listOf("b", "c", "a"), order(VersionSort.BEST))
        assertEquals(listOf("b", "a", "c"), order(VersionSort.SMALLEST))
        assertEquals(listOf("c", "a", "b"), order(VersionSort.LARGEST))
        assertEquals(listOf("b", "c", "a"), order(VersionSort.MOST_SOURCES))
    }

    @Test
    fun filtersAndSortsApplyOnTheBigFixture() {
        val items = items500()
        val only4k = VersionGrouping.build(items, VersionFilterState(qualities = setOf(ResolutionTier.UHD_4K)))
        assertTrue(only4k.flatMap { it.items }.all { it.resolution == ResolutionTier.UHD_4K })
        val smallest = VersionGrouping.build(items, VersionFilterState(sort = VersionSort.SMALLEST), setOf(GroupKey.FHD_ENCODE))
        val sizes = smallest.first { it.key == GroupKey.FHD_ENCODE }.items.map { it.sizeBytes!! }
        assertEquals(sizes.sorted(), sizes)
        val largest = VersionGrouping.build(items, VersionFilterState(sort = VersionSort.LARGEST), setOf(GroupKey.FHD_ENCODE))
        val big = largest.first { it.key == GroupKey.FHD_ENCODE }.items.map { it.sizeBytes!! }
        assertEquals(big.sortedDescending(), big)
    }

    @Test
    fun defaultHdrChipsOfferOnlyTypesTheDisplaySupports() {
        assertEquals(listOf(HdrType.SDR, HdrType.HDR10), VersionFilterState.offeredHdrTypes(caps1080))
        assertEquals(listOf(HdrType.SDR, HdrType.HDR10, HdrType.DV), VersionFilterState.offeredHdrTypes(caps4kDv))
        assertEquals(listOf(HdrType.SDR, HdrType.HDR10, HdrType.HDR10_PLUS), VersionFilterState.offeredHdrTypes(caps4kHdr10Plus))
        // an old saved DV filter is dropped on a TV that cannot show DV, so it never hides every copy
        val saved = VersionFilterState(hdrTypes = setOf(HdrType.DV, HdrType.HDR10))
        assertEquals(setOf(HdrType.HDR10), saved.withSupportedHdr(caps1080).hdrTypes)
    }

    // ---- serializer ----

    @Test
    fun filterStateRoundTripsThroughAPlainString() {
        val state = VersionFilterState(
            qualities = setOf(ResolutionTier.UHD_4K, ResolutionTier.FHD),
            hdrTypes = setOf(HdrType.DV),
            sizes = setOf(SizeBucket.UNDER_10, SizeBucket.OVER_60),
            audio = setOf(AudioClass.CINEMA),
            arabicOnly = true,
            sort = VersionSort.SMALLEST
        )
        val text = state.serialize()
        assertTrue(text.none { it == '\n' })
        assertEquals(state, VersionFilterState.parse(text))
        assertEquals("", VersionFilterState.DEFAULT.serialize())
        assertEquals(VersionFilterState.DEFAULT, VersionFilterState.parse(""))
        assertEquals(VersionFilterState.DEFAULT, VersionFilterState.parse(null))
    }

    @Test
    fun parserIgnoresGarbageAndUnknownNames() {
        val parsed = VersionFilterState.parse("q=UHD_4K,NOPE;zzz;h=;o=WHATEVER;ar=0;x=1")
        assertEquals(VersionFilterState(qualities = setOf(ResolutionTier.UHD_4K)), parsed)
    }
}
