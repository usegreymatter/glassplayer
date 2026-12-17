package com.glassplayer.tv

import com.glassplayer.tv.ContentHdrType.*
import com.glassplayer.tv.FrameRatePolicy.*
import com.glassplayer.tv.hub.data.TvProfile
import org.junit.Assert.assertEquals
import org.junit.Test

class FrameRatePolicyTest {

    private fun tv(vararg rates: Float) = TvProfile.UNKNOWN.copy(known = true, refreshRatesHz = rates.toList())

    private val movie = 100L * 60_000L
    private val pal = tv(25f, 50f)
    private val ntsc = tv(23.976f, 29.97f, 47.952f, 59.94f)
    private val film = tv(24f, 48f, 60f)

    private class Case(
        val name: String,
        val fps: Float,
        val hdr: ContentHdrType,
        val durationMs: Long,
        val tv: TvProfile,
        val mode: MatchFrameRateMode,
        val expect: FrameRatePolicy,
        val dvBase: Boolean = false
    )

    private val cases = listOf(
        Case("pref OFF wins", 23.976f, SDR, movie, ntsc, MatchFrameRateMode.OFF, OFF),
        Case("pref SEAMLESS_ONLY wins", 23.976f, SDR, movie, ntsc, MatchFrameRateMode.SEAMLESS_ONLY, SEAMLESS_ONLY),
        Case("SDR 23.976 exact", 23.976f, SDR, movie, ntsc, MatchFrameRateMode.MOVIES, ALWAYS),
        Case("SDR 23.976 via 47.952 only", 23.976f, SDR, movie, tv(47.952f, 60f), MatchFrameRateMode.MOVIES, ALWAYS),
        Case("HDR10 24 exact", 24f, HDR10, movie, film, MatchFrameRateMode.MOVIES, ALWAYS),
        Case("HDR10 24 via 48 only", 24f, HDR10, movie, tv(48f, 60f), MatchFrameRateMode.MOVIES, ALWAYS),
        Case("HLG 25 via 50", 25f, HLG, movie, tv(50f, 60f), MatchFrameRateMode.MOVIES, ALWAYS),
        Case("SDR 29.97 via 59.94", 29.97f, SDR, movie, tv(59.94f), MatchFrameRateMode.MOVIES, ALWAYS),
        Case("within +-0.01 tolerance", 23.976f, SDR, movie, tv(23.985f), MatchFrameRateMode.MOVIES, ALWAYS),
        Case("outside tolerance 24 vs 23.976", 24f, SDR, movie, tv(23.976f, 60f), MatchFrameRateMode.MOVIES, SEAMLESS_ONLY),
        Case("24 on a 60-only panel (2.5x)", 24f, SDR, movie, tv(60f), MatchFrameRateMode.MOVIES, SEAMLESS_ONLY),
        Case("25 on 24/60 panel", 25f, SDR, movie, film, MatchFrameRateMode.MOVIES, SEAMLESS_ONLY),
        Case("unknown tv (no rates)", 24f, SDR, movie, TvProfile.UNKNOWN, MatchFrameRateMode.MOVIES, SEAMLESS_ONLY),
        Case("duration exactly 20 min", 24f, SDR, 20L * 60_000L, film, MatchFrameRateMode.MOVIES, ALWAYS),
        Case("duration 19:59", 24f, SDR, 20L * 60_000L - 1, film, MatchFrameRateMode.MOVIES, SEAMLESS_ONLY),
        Case("unknown duration", 24f, SDR, 0L, film, MatchFrameRateMode.MOVIES, SEAMLESS_ONLY),
        Case("HDR10+ stays seamless", 24f, HDR10_PLUS, movie, film, MatchFrameRateMode.MOVIES, SEAMLESS_ONLY),
        Case("native DV stays seamless", 24f, DV, movie, film, MatchFrameRateMode.MOVIES, SEAMLESS_ONLY),
        Case("DV played as HDR10 base -> ALWAYS", 24f, DV, movie, film, MatchFrameRateMode.MOVIES, ALWAYS, dvBase = true),
        Case("DV base but short", 24f, DV, 600_000L, film, MatchFrameRateMode.MOVIES, SEAMLESS_ONLY, dvBase = true),
        Case("dvBase flag ignored for non-DV HDR10+", 24f, HDR10_PLUS, movie, film, MatchFrameRateMode.MOVIES, SEAMLESS_ONLY, dvBase = true),
        Case("invalid fps", 0f, SDR, movie, film, MatchFrameRateMode.MOVIES, SEAMLESS_ONLY),
        Case("NaN fps", Float.NaN, SDR, movie, film, MatchFrameRateMode.MOVIES, SEAMLESS_ONLY)
    )

    @Test
    fun policyTable() {
        for (c in cases) {
            val got = frameRatePolicy(FrameRateContent(c.fps, c.hdr, c.durationMs, c.dvBase), c.tv, c.mode)
            assertEquals(c.name, c.expect, got)
        }
    }

    @Test
    fun pal25MatchesOnlyFiftyNotSixty() {
        assertEquals(ALWAYS, frameRatePolicy(FrameRateContent(25f, SDR, movie), pal, MatchFrameRateMode.MOVIES))
    }

    @Test
    fun badgeMapping() {
        assertEquals(DV, contentHdrTypeFromBadge("DV"))
        assertEquals(HDR10, contentHdrTypeFromBadge("HDR10"))
        assertEquals(HLG, contentHdrTypeFromBadge("HLG"))
        assertEquals(HDR10_PLUS, contentHdrTypeFromBadge("HDR10+"))
        assertEquals(SDR, contentHdrTypeFromBadge(""))
        assertEquals(SDR, contentHdrTypeFromBadge("HDR→SDR"))
        assertEquals(SDR, contentHdrTypeFromBadge(null))
    }

    @Test
    fun cinemaStrategyConstantUntouched() {
        assertEquals(android.view.Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS, CINEMA_FRAME_RATE_CHANGE_STRATEGY)
    }
}
