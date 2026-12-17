package com.glassplayer.tv.hub.data

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioPassthroughPolicyTest {

    @Test
    fun samsungTv_acceptsAc3AndEac3Only() {
        assertEquals("ac3,eac3", mpvSpdifList(true, setOf("eac3", "ac3")))
    }

    @Test
    fun dtsCapableAvr_getsStableFullList() {
        assertEquals(
            "ac3,eac3,dts,dts-hd,truehd",
            mpvSpdifList(true, setOf("truehd", "dts-hd", "dts", "eac3", "ac3"))
        )
    }

    @Test
    fun noAcceptedFormats_isPcm() {
        assertEquals("", mpvSpdifList(true, emptySet()))
    }

    @Test
    fun disabled_isPcmEvenWhenAccepted() {
        assertEquals("", mpvSpdifList(false, setOf("ac3", "eac3")))
    }

    @Test
    fun unknownTv_isPcm() {
        assertEquals("", mpvSpdifList(true, TvProfile.UNKNOWN.acceptedPassthroughFormats))
    }

    @Test
    fun unrecognisedFormatsAreDropped() {
        assertEquals("ac3", mpvSpdifList(true, setOf("ac3", "mlp")))
    }
}
