package com.glassplayer.tv

import kotlin.math.abs

/** Raw outcome of the bitstream scan: SPS transfer, HDR10+ SEI observation, how the scan ended and how many AUs it counted. No verdict. */
data class HevcScanResult(val transfer: Transfer, val hdr10Plus: Hdr10PlusSei, val outcome: ScanOutcome, val auCount: Int)

/**
 * Pure (no Android) HEVC bitstream probe. It reads only what the frame-rate guard needs:
 *  - SPS (NAL 33) up to the VUI colour description -> transfer_characteristics;
 *  - prefix SEI (NAL 39) payloadType 4 (ITU-T T.35) with country 0xB5, provider 0x003C, oriented code 0x0001,
 *    application id 4 -> HDR10+ dynamic metadata present.
 * Every entry point is total: malformed / truncated input yields null / false / UNKNOWN and never throws.
 */
object HevcBitstreamProbe {
    /** `lengthSize` value meaning "Annex-B start codes" instead of NAL length prefixes. */
    const val ANNEX_B = 0
    const val DEFAULT_LENGTH_SIZE = 4
    const val NAL_SPS = 33
    const val NAL_PREFIX_SEI = 39
    private const val SEI_USER_DATA_REGISTERED_ITU_T_T35 = 4
    private const val MAX_RPS_ENTRIES = 32

    /** ITU-T T.35 prefix of an HDR10+ SEI payload: country, provider, oriented code, application id. */
    private val HDR10_PLUS_T35 = intArrayOf(0xB5, 0x00, 0x3C, 0x00, 0x01, 0x04)

    /** The probe only ever sees the first [SAMPLE_WINDOW] bytes of an access unit (prefix NALs come first). */
    const val SAMPLE_WINDOW = 16 * 1024

    fun nalType(nal: ByteArray): Int = if (nal.isEmpty()) -1 else (nal[0].toInt() shr 1) and 0x3F

    fun looksLikeAnnexB(d: ByteArray): Boolean =
        d.size >= 4 && d[0] == 0.toByte() && d[1] == 0.toByte() &&
            (d[2] == 1.toByte() || (d[2] == 0.toByte() && d[3] == 1.toByte()))

    private fun looksLikeHvcC(d: ByteArray): Boolean = d.size >= 23 && d[0] == 1.toByte() && !looksLikeAnnexB(d)

    /** NAL length-field size (1..4) from the first hvcC blob in [initializationData]; [default] otherwise. */
    fun lengthSizeFromHvcC(initializationData: List<ByteArray>, default: Int = DEFAULT_LENGTH_SIZE): Int {
        val hvcc = initializationData.firstOrNull { looksLikeHvcC(it) } ?: return default
        return (hvcc[21].toInt() and 0x03) + 1
    }

    /** Splits an Annex-B buffer (00 00 01 / 00 00 00 01 start codes) into NAL units (header included). */
    fun splitAnnexB(d: ByteArray): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        var i = 0
        var start = -1
        while (i + 2 < d.size) {
            if (d[i] == 0.toByte() && d[i + 1] == 0.toByte() && d[i + 2] == 1.toByte()) {
                if (start >= 0) addNal(out, d, start, i)
                start = i + 3
                i += 3
            } else {
                i++
            }
        }
        if (start in 0..d.size) addNal(out, d, start, d.size)
        return out
    }

    private fun addNal(out: MutableList<ByteArray>, d: ByteArray, from: Int, toExclusive: Int) {
        var end = toExclusive
        while (end > from && d[end - 1] == 0.toByte()) end-- // zero_byte / trailing_zero_8bits
        if (end - from >= 2) out.add(d.copyOfRange(from, end))
    }

    /** Splits a length-prefixed buffer ([lengthSize] 1..4 big-endian bytes per NAL). A cut-off last NAL is kept truncated. */
    fun splitLengthPrefixed(d: ByteArray, lengthSize: Int): List<ByteArray> {
        if (lengthSize !in 1..4) return emptyList()
        val out = ArrayList<ByteArray>()
        var i = 0
        while (i + lengthSize <= d.size) {
            var len = 0L
            for (k in 0 until lengthSize) len = (len shl 8) or (d[i + k].toLong() and 0xFF)
            i += lengthSize
            if (len <= 0L) break
            val end = minOf(d.size.toLong(), i + len).toInt()
            if (end - i >= 2) out.add(d.copyOfRange(i, end))
            if (i + len > d.size) break
            i = end
        }
        return out
    }

    /** NAL units of one access unit: Annex-B when [lengthSize] == [ANNEX_B], else length-prefixed. */
    fun splitNals(sample: ByteArray, lengthSize: Int): List<ByteArray> =
        if (lengthSize == ANNEX_B) splitAnnexB(sample) else splitLengthPrefixed(sample, lengthSize)

    /**
     * True when [d] is a consistent chain of [lengthSize]-byte-prefixed NALs covering the whole buffer (a last NAL may
     * overshoot only when the buffer is a full [SAMPLE_WINDOW], i.e. cut by the probe).
     */
    fun lengthChainValid(d: ByteArray, lengthSize: Int): Boolean {
        if (lengthSize !in 1..4) return false
        var i = 0
        var nals = 0
        while (i < d.size) {
            if (i + lengthSize > d.size) return false
            var len = 0L
            for (k in 0 until lengthSize) len = (len shl 8) or (d[i + k].toLong() and 0xFF)
            i += lengthSize
            if (len < 2) return false
            nals++
            if (i + len > d.size) return d.size >= SAMPLE_WINDOW
            i += len.toInt()
        }
        return nals > 0
    }

    /**
     * NAL units of one sample whose framing is not trusted: [ANNEX_B] forces start codes; otherwise a valid length-prefix
     * chain wins (so `00 00 01 xx` is read as a length when the chain proves it), then Annex-B, then lenient length-prefixed.
     */
    fun splitSample(sample: ByteArray, lengthSize: Int): List<ByteArray> = when {
        lengthSize == ANNEX_B -> splitAnnexB(sample)
        lengthChainValid(sample, lengthSize) -> splitLengthPrefixed(sample, lengthSize)
        looksLikeAnnexB(sample) -> splitAnnexB(sample)
        else -> splitLengthPrefixed(sample, lengthSize)
    }

    /** NAL units out of codec initialization data: hvcC blobs (arrays of NALs) or Annex-B blobs. */
    fun nalsFromConfig(initializationData: List<ByteArray>): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        for (blob in initializationData) {
            if (looksLikeHvcC(blob)) out.addAll(hvcCNals(blob)) else out.addAll(splitAnnexB(blob))
        }
        return out
    }

    private fun hvcCNals(c: ByteArray): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        if (c.size < 23) return out
        var p = 22
        val arrays = c[p++].toInt() and 0xFF
        for (a in 0 until arrays) {
            if (p + 3 > c.size) return out
            p += 1 // array_completeness | reserved | NAL_unit_type
            val count = u16(c, p)
            p += 2
            for (n in 0 until count) {
                if (p + 2 > c.size) return out
                val len = u16(c, p)
                p += 2
                if (len <= 0 || p + len > c.size) return out
                out.add(c.copyOfRange(p, p + len))
                p += len
            }
        }
        return out
    }

    private fun u16(d: ByteArray, p: Int): Int = ((d[p].toInt() and 0xFF) shl 8) or (d[p + 1].toInt() and 0xFF)

    /** Removes emulation-prevention bytes (00 00 03 -> 00 00). */
    fun unescape(nal: ByteArray): ByteArray {
        val out = ByteArray(nal.size)
        var o = 0
        var zeros = 0
        for (b in nal) {
            val v = b.toInt() and 0xFF
            if (zeros >= 2 && v == 3) {
                zeros = 0
                continue
            }
            out[o++] = b
            zeros = if (v == 0) zeros + 1 else 0
        }
        return out.copyOf(o)
    }

    /** transfer_characteristics from an SPS NAL (header included), or null when absent/unparseable. */
    fun spsTransferCode(nal: ByteArray): Int? = try {
        parseSpsTransfer(nal)
    } catch (e: Exception) {
        null
    }

    /** True when [nal] is a prefix SEI carrying an HDR10+ (ST 2094-40) T.35 message. Never throws. */
    fun isHdr10PlusSei(nal: ByteArray): Boolean = try {
        parseHdr10PlusSei(nal)
    } catch (e: Exception) {
        false
    }

    private fun parseHdr10PlusSei(nal: ByteArray): Boolean {
        if (nal.size < 3 || nalType(nal) != NAL_PREFIX_SEI) return false
        val d = unescape(nal)
        var i = 2
        while (i < d.size - 1) {
            var type = 0
            while (i < d.size && d[i] == 0xFF.toByte()) { type += 255; i++ }
            if (i >= d.size) return false
            type += d[i++].toInt() and 0xFF
            var size = 0
            while (i < d.size && d[i] == 0xFF.toByte()) { size += 255; i++ }
            if (i >= d.size) return false
            size += d[i++].toInt() and 0xFF
            if (type == SEI_USER_DATA_REGISTERED_ITU_T_T35 && size >= HDR10_PLUS_T35.size && i + HDR10_PLUS_T35.size <= d.size) {
                var match = true
                for (k in HDR10_PLUS_T35.indices) if ((d[i + k].toInt() and 0xFF) != HDR10_PLUS_T35[k]) match = false
                if (match) return true
            }
            i += size
        }
        return false
    }

    private class Rps(val s0: IntArray, val s1: IntArray)

    private class BitReader(private val d: ByteArray, startByte: Int) {
        private var pos = startByte * 8

        fun bit(): Int {
            if (pos >= d.size * 8) throw IllegalStateException("end of data")
            val v = (d[pos shr 3].toInt() shr (7 - (pos and 7))) and 1
            pos++
            return v
        }

        fun bits(n: Int): Int {
            var v = 0
            for (k in 0 until n) v = (v shl 1) or bit()
            return v
        }

        fun skip(n: Int) {
            pos += n
            if (pos > d.size * 8) throw IllegalStateException("end of data")
        }

        fun ue(): Int {
            var zeros = 0
            while (bit() == 0) {
                zeros++
                if (zeros > 30) throw IllegalStateException("ue too long")
            }
            return if (zeros == 0) 0 else (1 shl zeros) - 1 + bits(zeros)
        }

        fun se(): Int {
            val k = ue()
            return if (k and 1 == 1) (k + 1) / 2 else -(k / 2)
        }
    }

    private fun parseSpsTransfer(nal: ByteArray): Int? {
        if (nal.size < 3 || nalType(nal) != NAL_SPS) return null
        val r = BitReader(unescape(nal), 2)
        r.skip(4) // sps_video_parameter_set_id
        val maxSubLayersMinus1 = r.bits(3)
        r.skip(1) // sps_temporal_id_nesting_flag
        profileTierLevel(r, maxSubLayersMinus1)
        r.ue() // sps_seq_parameter_set_id
        if (r.ue() == 3) r.skip(1) // chroma_format_idc, separate_colour_plane_flag
        r.ue() // pic_width_in_luma_samples
        r.ue() // pic_height_in_luma_samples
        if (r.bit() == 1) repeat(4) { r.ue() } // conformance window offsets
        r.ue() // bit_depth_luma_minus8
        r.ue() // bit_depth_chroma_minus8
        val log2PocLsb = r.ue() + 4
        if (log2PocLsb > 16) return null
        val orderingInfoForAll = r.bit() == 1
        for (i in (if (orderingInfoForAll) 0 else maxSubLayersMinus1)..maxSubLayersMinus1) {
            r.ue(); r.ue(); r.ue() // max_dec_pic_buffering, num_reorder, max_latency_increase
        }
        repeat(4) { r.ue() } // log2 min/diff coding block, min/diff transform block
        r.ue(); r.ue() // max_transform_hierarchy_depth_inter / intra
        if (r.bit() == 1 && r.bit() == 1) scalingListData(r) // scaling_list_enabled, sps_scaling_list_data_present
        r.skip(2) // amp_enabled_flag, sample_adaptive_offset_enabled_flag
        if (r.bit() == 1) { // pcm_enabled_flag
            r.skip(8); r.ue(); r.ue(); r.skip(1)
        }
        val numSets = r.ue()
        if (numSets > 64) return null
        val sets = ArrayList<Rps>()
        for (i in 0 until numSets) sets.add(stRefPicSet(r, i, sets))
        if (r.bit() == 1) { // long_term_ref_pics_present_flag
            val n = r.ue()
            if (n > 32) return null
            for (i in 0 until n) { r.skip(log2PocLsb); r.skip(1) }
        }
        r.skip(2) // sps_temporal_mvp_enabled_flag, strong_intra_smoothing_enabled_flag
        if (r.bit() == 0) return null // vui_parameters_present_flag
        if (r.bit() == 1) { // aspect_ratio_info_present_flag
            if (r.bits(8) == 255) r.skip(32)
        }
        if (r.bit() == 1) r.skip(1) // overscan_info_present_flag, overscan_appropriate_flag
        if (r.bit() == 0) return null // video_signal_type_present_flag
        r.skip(4) // video_format, video_full_range_flag
        if (r.bit() == 0) return null // colour_description_present_flag
        r.skip(8) // colour_primaries
        return r.bits(8) // transfer_characteristics
    }

    private fun profileTierLevel(r: BitReader, maxSubLayersMinus1: Int) {
        r.skip(96) // general profile (88 bits) + general_level_idc (8)
        val profilePresent = BooleanArray(maxSubLayersMinus1)
        val levelPresent = BooleanArray(maxSubLayersMinus1)
        for (i in 0 until maxSubLayersMinus1) {
            profilePresent[i] = r.bit() == 1
            levelPresent[i] = r.bit() == 1
        }
        if (maxSubLayersMinus1 > 0) for (i in maxSubLayersMinus1 until 8) r.skip(2)
        for (i in 0 until maxSubLayersMinus1) {
            if (profilePresent[i]) r.skip(88)
            if (levelPresent[i]) r.skip(8)
        }
    }

    private fun scalingListData(r: BitReader) {
        for (sizeId in 0..3) {
            var matrixId = 0
            while (matrixId < 6) {
                if (r.bit() == 0) {
                    r.ue() // scaling_list_pred_matrix_id_delta
                } else {
                    val coefNum = minOf(64, 1 shl (4 + (sizeId shl 1)))
                    if (sizeId > 1) r.se() // scaling_list_dc_coef_minus8
                    for (i in 0 until coefNum) r.se()
                }
                matrixId += if (sizeId == 3) 3 else 1
            }
        }
    }

    /** st_ref_pic_set(idx) as coded inside an SPS (idx < num_short_term_ref_pic_sets, so no delta_idx_minus1). */
    private fun stRefPicSet(r: BitReader, idx: Int, sets: List<Rps>): Rps {
        val inter = idx != 0 && r.bit() == 1
        if (inter) {
            val ref = sets[idx - 1]
            val sign = r.bit()
            val deltaRps = (1 - 2 * sign) * (r.ue() + 1)
            val numRefDelta = ref.s0.size + ref.s1.size
            val useDelta = BooleanArray(numRefDelta + 1)
            for (j in 0..numRefDelta) {
                val used = r.bit() == 1
                useDelta[j] = if (!used) r.bit() == 1 else true
            }
            val s0 = ArrayList<Int>()
            val s1 = ArrayList<Int>()
            for (j in ref.s1.size - 1 downTo 0) {
                val dPoc = ref.s1[j] + deltaRps
                if (dPoc < 0 && useDelta[ref.s0.size + j]) s0.add(dPoc)
            }
            if (deltaRps < 0 && useDelta[numRefDelta]) s0.add(deltaRps)
            for (j in ref.s0.indices) {
                val dPoc = ref.s0[j] + deltaRps
                if (dPoc < 0 && useDelta[j]) s0.add(dPoc)
            }
            for (j in ref.s0.size - 1 downTo 0) {
                val dPoc = ref.s0[j] + deltaRps
                if (dPoc > 0 && useDelta[j]) s1.add(dPoc)
            }
            if (deltaRps > 0 && useDelta[numRefDelta]) s1.add(deltaRps)
            for (j in ref.s1.indices) {
                val dPoc = ref.s1[j] + deltaRps
                if (dPoc > 0 && useDelta[ref.s0.size + j]) s1.add(dPoc)
            }
            if (s0.size > MAX_RPS_ENTRIES || s1.size > MAX_RPS_ENTRIES) throw IllegalStateException("rps too large")
            return Rps(s0.toIntArray(), s1.toIntArray())
        }
        val numNeg = r.ue()
        val numPos = r.ue()
        if (numNeg > 16 || numPos > 16) throw IllegalStateException("rps too large")
        val s0 = IntArray(numNeg)
        var acc = 0
        for (i in 0 until numNeg) {
            acc -= r.ue() + 1 // delta_poc_s0_minus1
            r.skip(1) // used_by_curr_pic_s0_flag
            s0[i] = acc
        }
        val s1 = IntArray(numPos)
        acc = 0
        for (i in 0 until numPos) {
            acc += r.ue() + 1 // delta_poc_s1_minus1
            r.skip(1) // used_by_curr_pic_s1_flag
            s1[i] = acc
        }
        return Rps(s0, s1)
    }
}

/**
 * Feeds access units (one [feed] per sample). COUNT-BASED only: COMPLETE needs [minAccessUnits] CONSECUTIVE access
 * units from one contiguous run that STARTS at an IRAP (NAL types 16..21; earlier AUs are not counted). The run restarts
 * on a flagged discontinuity, a large PTS jump (seek/resume; ordinary B-frame reordering stays far below
 * [MAX_PTS_JUMP_US]) and on [reset]. It settles immediately, with no wait, once the SPS says explicit SDR/HLG or an
 * HDR10+ SEI is seen. A seen SEI and the parsed transfer are sticky across [reset].
 * Thread-safe (renderer thread feeds, main thread may read/reset). Never throws.
 */
class HevcStreamScanner(private val minAccessUnits: Int = MIN_ACCESS_UNITS) {
    private var transfer = Transfer.ABSENT
    private var seen = false
    private var auCount = 0
    private var inRun = false
    private var lastUs = -1L
    private var decided: HevcScanResult? = null

    /** Parses the SPS carried in codec initialization data (hvcC or Annex-B) FIRST: explicit SDR/HLG settles here. */
    @Synchronized
    fun feedConfig(initializationData: List<ByteArray>) {
        try {
            consume(HevcBitstreamProbe.nalsFromConfig(initializationData))
            decide()
        } catch (e: Exception) {
            // malformed config: transfer stays as parsed so far
        }
    }

    /**
     * One access unit. [lengthSize] = [HevcBitstreamProbe.ANNEX_B] or the NAL length-field size (framing is validated, see
     * [HevcBitstreamProbe.splitSample]). [discontinuity] restarts the run. Returns the result once decided.
     */
    @Synchronized
    fun feed(sample: ByteArray, lengthSize: Int, timeUs: Long, discontinuity: Boolean = false): HevcScanResult? {
        decided?.let { return it }
        if (discontinuity || (timeUs >= 0L && lastUs >= 0L && abs(timeUs - lastUs) > MAX_PTS_JUMP_US)) restartRun()
        if (timeUs >= 0L) lastUs = timeUs
        try {
            val nals = HevcBitstreamProbe.splitSample(sample, lengthSize)
            consume(nals)
            if (inRun) {
                auCount++
            } else if (nals.any { HevcBitstreamProbe.nalType(it) in NAL_IRAP_FIRST..NAL_IRAP_LAST }) {
                inRun = true
                auCount = 1
            }
        } catch (e: Exception) {
            decided = snapshot(ScanOutcome.ERROR)
            return decided
        }
        return decide()
    }

    /** Restarts the consecutive-AU run (seek / resume / stream change). Keeps the sticky SEEN flag and the parsed transfer. */
    @Synchronized
    fun reset() {
        restartRun()
        lastUs = -1L
        decided = null
    }

    @Synchronized
    fun result(): HevcScanResult? = decided

    /** What is known right now, ended with [outcome] (engine timeout -> TIMEOUT). Carries no verdict. */
    @Synchronized
    fun snapshot(outcome: ScanOutcome): HevcScanResult =
        HevcScanResult(transfer, if (seen) Hdr10PlusSei.SEEN else Hdr10PlusSei.NOT_SCANNED, outcome, auCount)

    private fun restartRun() {
        inRun = false
        auCount = 0
    }

    private fun consume(nals: List<ByteArray>) {
        for (nal in nals) {
            when (HevcBitstreamProbe.nalType(nal)) {
                HevcBitstreamProbe.NAL_SPS ->
                    if (transfer == Transfer.ABSENT || transfer == Transfer.UNSPECIFIED) {
                        transfer = transferOfSpsCode(HevcBitstreamProbe.spsTransferCode(nal))
                    }
                HevcBitstreamProbe.NAL_PREFIX_SEI ->
                    if (!seen && HevcBitstreamProbe.isHdr10PlusSei(nal)) seen = true
            }
        }
    }

    private fun decide(): HevcScanResult? {
        decided?.let { return it }
        decided = when {
            seen || transfer == Transfer.SDR_EXPLICIT || transfer == Transfer.HLG -> snapshot(ScanOutcome.COMPLETE)
            auCount >= minAccessUnits -> HevcScanResult(transfer, Hdr10PlusSei.SCANNED_NONE, ScanOutcome.COMPLETE, auCount)
            else -> null
        }
        return decided
    }

    companion object {
        const val MIN_ACCESS_UNITS = 48
        const val MAX_PTS_JUMP_US = 5_000_000L
        private const val NAL_IRAP_FIRST = 16
        private const val NAL_IRAP_LAST = 21
    }
}
