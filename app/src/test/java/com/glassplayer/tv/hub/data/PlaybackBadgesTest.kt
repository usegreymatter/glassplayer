package com.glassplayer.tv.hub.data

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackBadgesTest {

    @Test
    fun frameRate_reportsTruthfullyWithoutClaimingMatch() {
        assertEquals("23.976 content · TV 60 Hz", formatFrameRateBadge(23.976f, 60f))
        assertEquals("24 content · TV 24 Hz", formatFrameRateBadge(24f, 24f))
        assertEquals("23.976 content · TV 120 Hz", formatFrameRateBadge(23.976f, 120f))
        assertEquals("29.97 content · TV 59.94 Hz", formatFrameRateBadge(29.97f, 59.94f))
        assertEquals("25 content · TV 50 Hz", formatFrameRateBadge(25f, 50f))
    }

    @Test
    fun frameRate_blankWhenContentUnknown() {
        assertEquals("", formatFrameRateBadge(0f, 60f))
        assertEquals("", formatFrameRateBadge(-1f, 60f))
        assertEquals("", formatFrameRateBadge(Float.NaN, 60f))
    }

    @Test
    fun frameRate_contentOnlyWhenDisplayUnknown() {
        assertEquals("23.976 content", formatFrameRateBadge(23.976f, 0f))
    }

    @Test
    fun mpvHdr_pqAndHlgAreToneMappedToSdr() {
        assertEquals("HDR→SDR", mpvHdrBadge("pq", "bt.2020", false))
        assertEquals("HDR→SDR", mpvHdrBadge("st2084", "", false))
        assertEquals("HLG→SDR", mpvHdrBadge("hlg", "bt.2020", false))
    }

    @Test
    fun mpvHdr_nonHdrIsBlank() {
        assertEquals("", mpvHdrBadge("bt.1886", "bt.709", false))
        assertEquals("", mpvHdrBadge("", "", false))
        assertEquals("", mpvHdrBadge("bt.1886", "bt.2020", false))
    }

    @Test
    fun mpvHdr_activeHdrOutputKeepsNativeLabels() {
        assertEquals("HDR10", mpvHdrBadge("pq", "bt.2020", true))
        assertEquals("HLG", mpvHdrBadge("hlg", "bt.2020", true))
        assertEquals("HDR", mpvHdrBadge("", "bt.2020", true))
    }
}
