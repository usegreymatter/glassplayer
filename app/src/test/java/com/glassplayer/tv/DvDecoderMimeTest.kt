package com.glassplayer.tv

import org.junit.Assert.assertEquals
import org.junit.Test

class DvDecoderMimeTest {
    private val profiles = listOf(
        "dvhe.05.06" to 5,
        "dvhe.07.06" to 7,
        "dvh1.08.01" to 8, // P8.1 (HDR10 base)
        "dvh1.08.04" to 8  // P8.4 (HLG base)
    )

    private fun expected(profile: Int, display: Boolean, decoder: Boolean): DvDecoderChoice = when {
        display && decoder -> DvDecoderChoice.DV
        profile == 5 -> DvDecoderChoice.NONE
        else -> DvDecoderChoice.HEVC
    }

    @Test fun fullTable() {
        for ((codecs, profile) in profiles) for (display in listOf(true, false)) for (dec in listOf(true, false)) {
            assertEquals("$codecs display=$display decoder=$dec",
                expected(profile, display, dec), dvDecoderMimeFor(codecs, display, { dec }))
        }
    }

    @Test fun decisionIsPerProfileNotGlobal() {
        // DV TV whose decoder handles P5/P8 only: P8 stays native, P7 uses HEVC base, P5 stays native.
        val supports: (Int) -> Boolean = { it == 5 || it == 8 }
        assertEquals(DvDecoderChoice.DV, dvDecoderMimeFor("dvh1.08.01", true, supports))
        assertEquals(DvDecoderChoice.DV, dvDecoderMimeFor("dvhe.05.06", true, supports))
        assertEquals(DvDecoderChoice.HEVC, dvDecoderMimeFor("dvhe.07.06", true, supports))
    }

    @Test fun p5NeverGetsHevc() {
        assertEquals(DvDecoderChoice.NONE, dvDecoderMimeFor("dvhe.05.06", false, { true }))
        assertEquals(DvDecoderChoice.NONE, dvDecoderMimeFor("dvhe.05.06", true, { false }))
    }

    @Test fun unparsableCodecsAssumesP5() {
        assertEquals(DvDecoderChoice.NONE, dvDecoderMimeFor(null, false, { true }))
        assertEquals(DvDecoderChoice.DV, dvDecoderMimeFor("", true, { it == 5 }))
    }

    @Test fun agreesWithPolicyAndUnsupportedMediaReason() {
        for ((codecs, profile) in profiles) for (display in listOf(true, false)) for (dec in listOf(true, false)) {
            val decision = DolbyVisionPolicy.decide(profile, display, dec)
            val choice = dvDecoderMimeFor(codecs, display, { dec })
            val handoff = decision == DvDecision.HANDOFF_MPV
            assertEquals("$codecs $display $dec", handoff, choice == DvDecoderChoice.NONE)
            assertEquals(decision, dvDecisionForCodecs(codecs, display) { dec })
        }
    }
}
