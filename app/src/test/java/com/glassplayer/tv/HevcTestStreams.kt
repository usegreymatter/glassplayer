package com.glassplayer.tv

import java.io.ByteArrayOutputStream

/**
 * Byte fixtures for the HEVC config probe tests. No real media is needed: SPS NALs are synthesised with [BitWriter]
 * following H.265 7.3.2.2 (profile_tier_level, ue(v) fields, st_ref_pic_set, VUI colour description), then
 * emulation-prevention bytes are inserted exactly like an encoder would.
 */
internal class BitWriter {
    private val bits = ArrayList<Int>()

    /** Writes [n] (<= 31) bits of [v], MSB first. */
    fun u(n: Int, v: Int): BitWriter {
        for (i in n - 1 downTo 0) bits.add((v shr i) and 1)
        return this
    }

    fun flag(b: Boolean): BitWriter = u(1, if (b) 1 else 0)

    fun ue(v: Int): BitWriter {
        val x = v + 1
        val len = 32 - Integer.numberOfLeadingZeros(x)
        repeat(len - 1) { bits.add(0) }
        return u(len, x)
    }

    fun se(v: Int): BitWriter = ue(if (v > 0) 2 * v - 1 else -2 * v)

    /** rbsp_trailing_bits (stop bit + zero pad) and pack. */
    fun toBytes(): ByteArray {
        val b = ArrayList(bits)
        b.add(1)
        while (b.size % 8 != 0) b.add(0)
        return ByteArray(b.size / 8) { i ->
            var v = 0
            for (k in 0 until 8) v = (v shl 1) or b[i * 8 + k]
            v.toByte()
        }
    }
}

internal object HevcTestStreams {
    const val T_BT709 = 1
    const val T_PQ = 16
    const val T_HLG = 18

    /** Inserts emulation-prevention bytes (00 00 0x, x <= 3 -> 00 00 03 0x). */
    fun escape(rbsp: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var zeros = 0
        for (b in rbsp) {
            val v = b.toInt() and 0xFF
            if (zeros >= 2 && v <= 3) {
                out.write(3)
                zeros = 0
            }
            out.write(v)
            zeros = if (v == 0) zeros + 1 else 0
        }
        return out.toByteArray()
    }

    /**
     * A Main10 4K SPS NAL (header 42 01 + escaped RBSP). [transfer] null = VUI present but no colour description.
     * [vui] false = no VUI at all. [interRps] adds an inter-predicted st_ref_pic_set, [longTerm] long-term pics,
     * [aspect255] an extended-SAR aspect ratio, [maxSubLayersMinus1] sub-layer profile/level flags.
     */
    fun sps(
        transfer: Int?,
        vui: Boolean = true,
        interRps: Boolean = false,
        longTerm: Boolean = false,
        aspect255: Boolean = false,
        maxSubLayersMinus1: Int = 0,
        primaries: Int = 9
    ): ByteArray {
        val w = BitWriter()
        w.u(4, 0).u(3, maxSubLayersMinus1).u(1, 1)
        // profile_tier_level: 2+1+5 profile, 32 compat flags, 4 source flags, 44 reserved, 8 level = 96 bits
        w.u(2, 0).u(1, 0).u(5, 2).u(16, 0x6000).u(16, 0).u(4, 0x9).u(31, 0).u(13, 0).u(8, 153)
        for (i in 0 until maxSubLayersMinus1) w.u(1, 0).u(1, 0)
        if (maxSubLayersMinus1 > 0) for (i in maxSubLayersMinus1 until 8) w.u(2, 0)
        w.ue(0) // sps_seq_parameter_set_id
        w.ue(1) // chroma_format_idc 4:2:0
        w.ue(3840).ue(2160)
        w.flag(false) // conformance_window_flag
        w.ue(2).ue(2) // 10-bit luma / chroma
        w.ue(4) // log2_max_pic_order_cnt_lsb_minus4 -> 8 bits
        w.flag(true) // sub_layer_ordering_info_present_flag
        for (i in 0..maxSubLayersMinus1) w.ue(4).ue(2).ue(0)
        w.ue(0).ue(3).ue(0).ue(3) // coding / transform block sizes
        w.ue(2).ue(2) // max_transform_hierarchy_depth_inter / intra
        w.flag(false) // scaling_list_enabled_flag
        w.flag(true).flag(true) // amp, sao
        w.flag(false) // pcm_enabled_flag
        if (interRps) {
            w.ue(3)
            // set 0: two negative pics (-1, -3)
            w.ue(2).ue(0).ue(0).flag(true).ue(1).flag(true)
            // set 1: inter-predicted from set 0, deltaRps = +1, all three entries used
            w.flag(true).u(1, 0).ue(0).flag(true).flag(true).flag(true)
            // set 2: explicit, one negative one positive
            w.flag(false).ue(1).ue(1).ue(0).flag(true).ue(2).flag(true)
        } else {
            w.ue(1).ue(1).ue(0).ue(0).flag(true)
        }
        w.flag(longTerm)
        if (longTerm) {
            w.ue(2)
            w.u(8, 5).flag(true).u(8, 9).flag(false)
        }
        w.flag(true).flag(true) // temporal mvp, strong intra smoothing
        w.flag(vui)
        if (vui) {
            if (aspect255) w.flag(true).u(8, 255).u(16, 1).u(16, 1) else w.flag(false)
            w.flag(false) // overscan_info_present_flag
            if (transfer != null) {
                w.flag(true).u(3, 5).u(1, 0).flag(true) // video_signal_type, format 5, limited range, colour desc present
                w.u(8, primaries).u(8, transfer).u(8, 9)
            } else {
                w.flag(false)
            }
        }
        return escape(byteArrayOf(0x42, 0x01) + w.toBytes())
    }

    fun annexB(vararg nals: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (n in nals) {
            out.write(0); out.write(0); out.write(0); out.write(1)
            out.write(n)
        }
        return out.toByteArray()
    }

    /** Minimal hvcC: 22-byte header (lengthSizeMinusOne in byte 21) + one SPS array. */
    fun hvcC(lengthSize: Int, sps: ByteArray?): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(1)
        for (i in 1..20) out.write(0)
        out.write(0xFC or (lengthSize - 1))
        if (sps == null) {
            out.write(0)
        } else {
            out.write(1) // numOfArrays
            out.write(0x80 or 33) // array_completeness | SPS
            out.write(0); out.write(1) // numNalus
            out.write(sps.size shr 8); out.write(sps.size and 0xFF)
            out.write(sps)
        }
        return out.toByteArray()
    }
}
