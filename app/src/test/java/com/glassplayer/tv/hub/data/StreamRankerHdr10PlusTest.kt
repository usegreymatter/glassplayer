package com.glassplayer.tv.hub.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamRankerHdr10PlusTest {

    private fun stream(hash: String, hdr: String?) = ScraperStream(
        infoHash = hash,
        title = "Movie.2024.2160p.$hdr",
        resolution = "2160p",
        hdrTag = hdr
    )

    private val hdr10Plus = stream("aaa1", "HDR10+")
    private val hdr10 = stream("aaa2", "HDR10")
    private val dv = stream("aaa3", "DV")

    private fun tv(vararg types: Int) = TvProfile.UNKNOWN.copy(known = true, hdrTypes = types.toSet())

    private fun score(s: ScraperStream, p: TvProfile) = StreamRanker.scoreStream(
        s,
        tvSupportsDolbyVision = p.supportsDolbyVision,
        tvSupportsHdr10Plus = p.supportsHdr10Plus
    )

    @Test
    fun hdr10PlusTv_keepsFullBonusAndBadge() {
        val r = score(hdr10Plus, tv(2, 3, 4))
        assertTrue(r.badges.contains("HDR10+"))
        val ranked = StreamRanker.rank(listOf(hdr10, hdr10Plus), tvSupportsHdr10Plus = true)
        assertEquals("aaa1", ranked.first().stream.infoHash)
        assertEquals(10, ranked[0].score - ranked[1].score)
    }

    @Test
    fun hdr10OnlyTv_getsHdr10BonusNotHdr10Plus() {
        val r = score(hdr10Plus, tv(2))
        assertFalse(r.badges.contains("HDR10+"))
        assertTrue(r.badges.contains("HDR10"))
        assertEquals(score(hdr10, tv(2)).score, r.score)
    }

    @Test
    fun defaultDoesNotGrantHdr10Plus() {
        val r = StreamRanker.scoreStream(hdr10Plus)
        assertFalse(r.badges.contains("HDR10+"))
        assertEquals(StreamRanker.scoreStream(hdr10).score, r.score)
    }

    @Test
    fun unknownTv_getsNoHdr10PlusAndDvIsPenalised() {
        val unknown = TvProfile.UNKNOWN
        assertFalse(score(hdr10Plus, unknown).badges.contains("HDR10+"))
        assertTrue(score(dv, unknown).badges.contains("DV Only"))
    }

    @Test
    fun dolbyVisionTv_rewardsDv() {
        val r = score(dv, tv(1, 2))
        assertTrue(r.badges.contains("DV"))
        assertFalse(r.badges.contains("DV Only"))
    }
}
