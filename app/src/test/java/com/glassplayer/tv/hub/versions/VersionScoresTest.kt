package com.glassplayer.tv.hub.versions

import com.glassplayer.tv.SwitchableSource
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.ui.rankedSourceId
import com.glassplayer.tv.hub.versions.VersionTestFixtures.caps1080
import com.glassplayer.tv.hub.versions.VersionTestFixtures.caps4kDv
import com.glassplayer.tv.hub.versions.VersionTestFixtures.caps4kHdr10Plus
import com.glassplayer.tv.hub.versions.VersionTestFixtures.capsSdr1080
import com.glassplayer.tv.hub.versions.VersionTestFixtures.mapped
import com.glassplayer.tv.hub.versions.VersionTestFixtures.stream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionScoresTest {
    private val dv4kTitle = "Dune.2021.2160p.UHD.BluRay.REMUX.DV.HDR10.HEVC.TrueHD.Atmos.7.1-GRP"
    private val hd1080Title = "Dune.2021.1080p.BluRay.REMUX.HDR10.AVC.TrueHD.Atmos.7.1-GRP"

    @Test
    fun fourKDolbyVisionOn1080pNonDvTvIsNotTenAndBelowThe1080pEquivalent() {
        val dv4k = mapped(dv4kTitle, "2160p", "HDR+DV", "TrueHD Atmos", 70.0, caps1080)
        val hd = mapped(hd1080Title, "1080p", "HDR10", "TrueHD Atmos", 25.0, caps1080)
        assertTrue(dv4k.fit.resolutionCapped)
        assertEquals(HdrType.HDR10, dv4k.fit.effectiveHdr) // DV with HDR10 base plays as HDR10 here
        assertTrue("4K DV on a 1080p non-DV TV must not reach 10, was ${dv4k.pictureScore}", dv4k.pictureScore < 10)
        assertTrue(dv4k.pictureScore < hd.pictureScore)
        assertTrue(dv4k.combinedScore < hd.combinedScore)
    }

    @Test
    fun sameFourKDvCopyScoresTenOnAFourKDolbyVisionTv() {
        val dv4k = mapped(dv4kTitle, "2160p", "HDR+DV", "TrueHD Atmos", 70.0, caps4kDv)
        assertEquals(10, dv4k.pictureScore)
        assertFalse(dv4k.fit.resolutionCapped)
        assertEquals(HdrType.DV, dv4k.fit.effectiveHdr)
    }

    @Test
    fun dolbyVisionOnlyWithoutHdr10BaseOnNonDvTvIsCappedLow() {
        val dvOnly = mapped("Dune.2021.2160p.REMUX.DV.HEVC.TrueHD-GRP", "2160p", "DV", "TrueHD", 70.0, caps4kHdr10Plus)
        assertTrue(dvOnly.fit.brokenColour)
        assertTrue(dvOnly.pictureScore <= VersionScores.BROKEN_COLOUR_CAP)
    }

    @Test
    fun hdrTheTvCannotShowGivesNoBonus() {
        val hdr = mapped("Movie.2021.1080p.WEB-DL.HDR10.H265-GRP", "1080p", "HDR10", "DDP5.1", 8.0, capsSdr1080)
        val sdr = mapped("Movie.2021.1080p.WEB-DL.H265-GRP", "1080p", null, "DDP5.1", 8.0, capsSdr1080)
        assertTrue(hdr.fit.hdrUnsupported)
        assertEquals(HdrType.SDR, hdr.fit.effectiveHdr)
        assertTrue(hdr.pictureScore <= sdr.pictureScore)
        assertTrue("HDR copy must rank below the equal SDR copy on an SDR TV", hdr.combinedScore < sdr.combinedScore)
        // and on an HDR10 TV the same HDR copy earns its bonus
        val hdrOnHdrTv = mapped("Movie.2021.1080p.WEB-DL.HDR10.H265-GRP", "1080p", "HDR10", "DDP5.1", 8.0, caps1080)
        assertTrue(hdrOnHdrTv.combinedScore > hdr.combinedScore)
    }

    @Test
    fun hdr10PlusIsOnlyWorthItOnAnHdr10PlusDisplay() {
        val plusTitle = "Movie.2021.2160p.WEB-DL.HDR10+.HEVC.DDP5.1-GRP"
        val onPlus = mapped(plusTitle, "2160p", "HDR10+", "DDP5.1", 20.0, caps4kHdr10Plus)
        val onPlain = mapped(plusTitle, "2160p", "HDR10+", "DDP5.1", 20.0, caps4kDv)
        assertEquals(HdrType.HDR10_PLUS, onPlus.fit.effectiveHdr)
        assertEquals(HdrType.HDR10, onPlain.fit.effectiveHdr)
        assertTrue(onPlus.combinedScore >= onPlain.combinedScore)
    }

    @Test
    fun smallerStarvedFilesScoreBelowHealthyBitrate() {
        val healthy = mapped("Movie.2021.2160p.WEB-DL.HDR10.HEVC.DDP5.1-GRP", "2160p", "HDR10", "DDP5.1", 25.0, caps4kDv)
        val starved = mapped("Movie.2021.2160p.WEB-DL.HDR10.HEVC.DDP5.1-GRP2", "2160p", "HDR10", "DDP5.1", 3.0, caps4kDv)
        assertTrue(starved.combinedScore < healthy.combinedScore)
    }

    @Test
    fun soundOrderIsAtmosTrueHdThenAtmosLossyThenSevenOneThenFiveOneThenStereo() {
        fun snd(title: String, audio: String) = mapped(title, "1080p", null, audio, 10.0, caps1080).soundScore
        val trueHdAtmos = snd("Movie.1080p.BluRay.REMUX.TrueHD.Atmos.7.1-GRP", "TrueHD Atmos")
        val lossyAtmos = snd("Movie.1080p.WEB-DL.DDP.Atmos-GRP", "DDP Atmos")
        val sevenOne = snd("Movie.1080p.WEB-DL.DD+.7.1-GRP", "DD+ 7.1")
        val fiveOne = snd("Movie.1080p.WEB-DL.DDP5.1-GRP", "DDP5.1")
        val stereo = snd("Movie.1080p.WEB-DL.AAC2.0-GRP", "AAC 2.0")
        assertTrue("$trueHdAtmos > $lossyAtmos", trueHdAtmos > lossyAtmos)
        assertTrue("$lossyAtmos > $sevenOne", lossyAtmos > sevenOne)
        assertTrue("$sevenOne > $fiveOne", sevenOne > fiveOne)
        assertTrue("$fiveOne > $stereo", fiveOne > stereo)
        assertTrue(trueHdAtmos in 0..10 && stereo in 0..10)
    }

    @Test
    fun arabicAudioBonusOnlyWhenPreferred() {
        val title = "Movie.1080p.WEB-DL.DDP5.1.ARA-GRP"
        val off = mapped(title, "1080p", null, "DDP5.1", 8.0, caps1080, languages = listOf("ar"), preferArabic = false)
        val on = mapped(title, "1080p", null, "DDP5.1", 8.0, caps1080, languages = listOf("ar"), preferArabic = true)
        assertTrue(on.hasArabicAudio)
        assertTrue(on.soundScore > off.soundScore)
    }

    @Test
    fun scoresAlwaysStayInZeroToTen() {
        for (caps in listOf(caps1080, caps4kDv, caps4kHdr10Plus, capsSdr1080, VersionDisplayCaps.UNLIMITED)) {
            for (it in VersionTestFixtures.items500(caps)) {
                assertTrue(it.pictureScore in 0..10 && it.soundScore in 0..10 && it.combinedScore in 0..100)
            }
        }
    }

    // ---- mapper ----

    @Test
    fun rankedItemIdIsTheSameIdThePlayerUses() {
        val r = RankedStream(stream("1", "Movie.2021.1080p.WEB-DL-GRP", "1080p", null, "DDP5.1", 8.0), score = 5)
        assertEquals(rankedSourceId(r), VersionMapper.fromRanked(r, caps1080).id)
    }

    @Test
    fun switchableSourceMapsToTheSameFacts() {
        val src = SwitchableSource(
            id = "src-1", label = "Dune REMUX", qualityBadge = "2160P HDR+DV", sizeBadge = "68.2 GB", audioBadge = "TrueHD Atmos"
        )
        val item = VersionMapper.fromSwitchable(src, caps4kDv)
        assertEquals("src-1", item.id)
        assertEquals(ResolutionTier.UHD_4K, item.resolution)
        assertEquals(HdrType.DV, item.hdr)
        assertTrue(item.hdr10Fallback)
        assertEquals(SourceType.REMUX, item.source)
        assertEquals(AudioClass.CINEMA, item.audio)
        assertEquals(Availability.UNKNOWN, item.availability)
        assertEquals(68.2, item.sizeGb!!, 0.01)
        val lan = SwitchableSource("lan", "Local", "LAN", "", "")
        assertEquals(Availability.READY, VersionMapper.fromSwitchable(lan, caps1080).availability)
    }

    @Test
    fun hdrFamilyParsingDoesNotConfuseHdr10PlusWithHdr10() {
        assertEquals(HdrType.HDR10_PLUS to true, VersionMapper.hdrOf(null, "Movie.2160p.HDR10+.HEVC"))
        assertEquals(HdrType.HDR10 to true, VersionMapper.hdrOf(null, "Movie.2160p.HDR10.HEVC"))
        assertEquals(HdrType.DV to true, VersionMapper.hdrOf(null, "Movie.2160p.DV.HDR10.HEVC"))
        assertEquals(HdrType.DV to false, VersionMapper.hdrOf(null, "Movie.2160p.DoVi.HEVC"))
        assertEquals(HdrType.SDR to false, VersionMapper.hdrOf(null, "Movie.1080p.DVDRip.x264"))
    }
}
