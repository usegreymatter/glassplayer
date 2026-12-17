package com.glassplayer.tv

import androidx.media3.common.C

/**
 * Pure mapping from the resolved passthrough set (resolvePassthroughFormats) to Media3 encodings.
 * Same set the mpv `audio-spdif` list is built from, so both engines bitstream exactly the same formats.
 * Mirrors mpvSpdifList: "eac3-joc" also carries on plain E-AC-3.
 */
object PassthroughEncodings {
    private val KEY_TO_ENCODING = listOf(
        "ac3" to C.ENCODING_AC3,
        "eac3" to C.ENCODING_E_AC3,
        "eac3-joc" to C.ENCODING_E_AC3_JOC,
        "dts" to C.ENCODING_DTS,
        "dts-hd" to C.ENCODING_DTS_HD,
        "truehd" to C.ENCODING_DOLBY_TRUEHD
    )

    /** Every encoding this mapping can ever allow; Media3 must reject all of these not returned below. */
    val ALL: List<Int> = KEY_TO_ENCODING.map { it.second }

    /** Encodings to advertise to the sink: PCM16 + system-supported encodings that are also in [set]. */
    fun advertised(set: Set<String>, systemSupports: (Int) -> Boolean): IntArray =
        (listOf(C.ENCODING_PCM_16BIT) + encodingsFor(set).filter(systemSupports)).toIntArray()

    /** Encodings Media3 may bitstream for [set]. Empty set -> empty list (PCM only). */
    fun encodingsFor(set: Set<String>): List<Int> {
        val keys = set.map { AudioRouteLine.normalize(it) }.toMutableSet()
        if ("eac3-joc" in keys) keys += "eac3"
        return KEY_TO_ENCODING.filter { it.first in keys }.map { it.second }
    }
}
