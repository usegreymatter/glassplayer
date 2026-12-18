package com.glassplayer.tv.hub.versions

import com.glassplayer.tv.hub.versions.VersionTestFixtures.caps1080
import com.glassplayer.tv.hub.versions.VersionTestFixtures.caps4kDv
import com.glassplayer.tv.hub.versions.VersionTestFixtures.items500
import com.glassplayer.tv.hub.versions.VersionTestFixtures.vi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionPicksTest {

    @Test
    fun fixtureHas500ItemsAnd4kRemuxClustersAt60To90Gb() {
        val items = items500()
        assertEquals(500, items.size)
        val bigRemux = items.filter {
            it.resolution == ResolutionTier.UHD_4K && it.source == SourceType.REMUX && it.sizeGb!! in 60.0..90.0
        }
        assertTrue("expected a big 4K remux cluster, got ${bigRemux.size}", bigRemux.size >= 60)
    }

    @Test
    fun threePicksAreDistinctAndDisplayAwareOn1080pNonDvTv() {
        val picks = VersionPicker.pick(items500(caps1080))
        assertNotNull(picks.bestPicture)
        val best = picks.bestPicture!!
        val quick = picks.quickStart!!
        val saver = picks.dataSaver!!

        assertEquals("picks must be distinct", 3, setOf(best.id, quick.id, saver.id).size)
        // Best picture: never a copy the 1080p non-DV TV cannot show properly.
        assertTrue(best.resolution.height <= 1080)
        assertTrue(!best.fit.resolutionCapped && !best.fit.brokenColour)
        assertEquals(Availability.READY, best.availability)
        // Quick start: <= 25 GB.
        assertTrue(quick.sizeBytes!! <= VersionPicker.QUICK_START_MAX_BYTES)
        // Data saver: smallest plausible >=1080p READY copy that fits this TV.
        assertTrue(saver.resolution.height >= 1080 && !saver.fit.resolutionCapped)
        val smallest = items500(caps1080).filter {
            it.availability == Availability.READY && it.resolution.height >= 1080 &&
                !it.fit.resolutionCapped && (it.sizeBytes ?: 0L) >= VersionPicker.MIN_PLAUSIBLE_HD_BYTES
        }.minOf { it.sizeBytes!! }
        assertEquals(smallest, saver.sizeBytes)
    }

    @Test
    fun sameFixtureOn4kDvTvPicksTheUhdCopy_provingDisplayCapsChangeTheAnswer() {
        val best = VersionPicker.pick(items500(caps4kDv)).bestPicture!!
        assertEquals(ResolutionTier.UHD_4K, best.resolution)
        // And the 1080p-TV winner is a different, lower-resolution copy.
        val best1080 = VersionPicker.pick(items500(caps1080)).bestPicture!!
        assertTrue(best1080.resolution.height < best.resolution.height)
    }

    @Test
    fun neverReturnsUncapped4kDvAsBestPictureOn1080pNonDvTvEvenIfOnlyItIsReady() {
        val dv4k = vi("dv4k", gb = 70.0, res = ResolutionTier.UHD_4K, source = SourceType.REMUX, hdr = HdrType.DV, score = 99)
            .let { it.copy(fit = DisplayFit(resolutionCapped = true, hdrUnsupported = true, effectiveHdr = HdrType.SDR, brokenColour = true)) }
        val hd = vi("hd1080", gb = 8.0, availability = Availability.NEEDS_DOWNLOAD, score = 40)
        val best = VersionPicker.pick(listOf(dv4k, hd)).bestPicture!!
        assertEquals("hd1080", best.id)
    }

    @Test
    fun readyBeatsUnknownBeatsNeedsDownloadForBestPicture() {
        val ready = vi("ready", score = 40, availability = Availability.READY)
        val unknown = vi("unknown", score = 70, availability = Availability.UNKNOWN)
        val needs = vi("needs", score = 90, availability = Availability.NEEDS_DOWNLOAD)
        assertEquals("ready", VersionPicker.pick(listOf(needs, unknown, ready)).bestPicture!!.id)
        assertEquals("unknown", VersionPicker.pick(listOf(needs, unknown)).bestPicture!!.id)
    }

    @Test
    fun fewItemsStillGiveAsManyDistinctPicksAsPossible() {
        val one = VersionPicker.pick(listOf(vi("only")))
        assertEquals(3, one.all.size) // nothing else exists, so the same copy repeats
        assertEquals(setOf("only"), one.all.map { it.id }.toSet())
        val two = VersionPicker.pick(listOf(vi("a", gb = 30.0, score = 80), vi("b", gb = 5.0, score = 50)))
        assertEquals(2, two.all.map { it.id }.toSet().size)
        assertEquals(VersionPicks(null, null, null), VersionPicker.pick(emptyList()))
    }

    @Test
    fun camCopiesAreNeverPickedWhenAnythingElseExists() {
        val cam = vi("cam", score = 99).copy(isCam = true)
        val ok = vi("ok", score = 10)
        assertEquals("ok", VersionPicker.pick(listOf(cam, ok)).bestPicture!!.id)
    }
}
