package com.glassplayer.tv

import androidx.media3.common.C
import com.glassplayer.tv.hub.data.mpvSpdifList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PassthroughEncodingsTest {

    private val keyOf = mapOf(
        C.ENCODING_AC3 to "ac3",
        C.ENCODING_E_AC3 to "eac3",
        C.ENCODING_E_AC3_JOC to "eac3-joc",
        C.ENCODING_DTS to "dts",
        C.ENCODING_DTS_HD to "dts-hd",
        C.ENCODING_DOLBY_TRUEHD to "truehd"
    )

    @Test
    fun dolbyOnlySet_cannotBitstreamDtsOrTruehd() {
        val enc = PassthroughEncodings.encodingsFor(setOf("ac3", "eac3", "eac3-joc"))
        assertEquals(listOf(C.ENCODING_AC3, C.ENCODING_E_AC3, C.ENCODING_E_AC3_JOC), enc)
        assertFalse(C.ENCODING_DTS in enc)
        assertFalse(C.ENCODING_DTS_HD in enc)
        assertFalse(C.ENCODING_DOLBY_TRUEHD in enc)
    }

    @Test
    fun emptySet_isPcmOnly() {
        assertTrue(PassthroughEncodings.encodingsFor(emptySet()).isEmpty())
        assertEquals(listOf(C.ENCODING_PCM_16BIT), PassthroughEncodings.advertised(emptySet()) { true }.toList())
    }

    @Test
    fun advertised_isIntersectionWithSystem() {
        val adv = PassthroughEncodings.advertised(setOf("ac3", "dts")) { it == C.ENCODING_AC3 }
        assertEquals(listOf(C.ENCODING_PCM_16BIT, C.ENCODING_AC3), adv.toList())
    }

    @Test
    fun normalizesKeys() {
        assertEquals(listOf(C.ENCODING_DOLBY_TRUEHD), PassthroughEncodings.encodingsFor(setOf("true-hd")))
        assertEquals(listOf(C.ENCODING_DTS_HD), PassthroughEncodings.encodingsFor(setOf("DTS_HD")))
    }

    @Test
    fun parity_media3AllowedIffMpvSpdifAllows() {
        val sets = listOf(
            emptySet(), setOf("ac3"), setOf("eac3"), setOf("eac3-joc"), setOf("ac3", "eac3", "eac3-joc"),
            setOf("dts"), setOf("dts-hd"), setOf("truehd"), setOf("ac3", "eac3", "dts", "dts-hd", "truehd")
        )
        for (set in sets) {
            val mpv = mpvSpdifList(true, set).split(",").filter { it.isNotEmpty() }.toSet()
            val media3 = PassthroughEncodings.encodingsFor(set).map { keyOf.getValue(it) }.toSet()
            // mpv has no eac3-joc name; it rides on eac3.
            assertEquals("set=$set", mpv, media3 - "eac3-joc")
            for (enc in PassthroughEncodings.ALL) {
                val key = keyOf.getValue(enc)
                val mpvAllows = key in mpv || (key == "eac3-joc" && "eac3-joc" in set)
                assertEquals("set=$set enc=$key", mpvAllows, enc in PassthroughEncodings.encodingsFor(set))
            }
        }
    }

    @Test
    fun routeLine_codecLabelsFromMedia3() {
        val dd = setOf("ac3", "eac3", "eac3-joc")
        assertEquals(
            "Source: Atmos 5.1 -> Output: TV (Dolby Atmos bitstream)",
            AudioRouteLine.format("EAC3-JOC", 6, "", AudioOutputClass.TV_SPEAKERS, dd, 8)
        )
        assertEquals(
            "Source: DTS-HD 5.1 -> Output: Receiver (\u20665.1 PCM\u2069)",
            AudioRouteLine.format("DTS-HD", 6, "", AudioOutputClass.RECEIVER_EARC, dd, 6)
        )
    }

    @Test
    fun routeLine_normalizedTruehd() {
        assertEquals(
            "Source: TrueHD 7.1 -> Output: Receiver (Dolby TrueHD bitstream)",
            AudioRouteLine.format("TRUE-HD", 8, "", AudioOutputClass.RECEIVER_EARC, setOf("true_hd"), 8)
        )
        assertEquals(
            "Source: Atmos (TrueHD) 7.1 -> Output: Receiver (Dolby Atmos bitstream)",
            AudioRouteLine.format("true_hd", 8, "Atmos", AudioOutputClass.RECEIVER_EARC, setOf("truehd"), 8)
        )
    }
}
