package com.glassplayer.tv

import androidx.media3.common.C

/**
 * What we positively KNOW about the pixels the display will receive. Anything we merely guessed is [UNKNOWN];
 * a missing/unspecified colour description is never SDR. Verdicts are produced ONLY by [evidenceOf].
 */
enum class ContentHdrEvidence {
    /** An explicit colour description (container or bitstream) says a non-PQ, non-HLG transfer. */
    SDR_CONFIRMED,
    HLG,

    /** Dolby Vision decoded natively (display sees DV). */
    DV,

    /** PQ transfer (HDR10, or DV via its HDR10 base): HDR10+ cannot be ruled out statically. */
    PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE,

    /** PQ and the decoder output format positively reported HDR10+ dynamic metadata. */
    PQ_HDR10PLUS_PRESENT,

    /** No explicit colour evidence. */
    UNKNOWN
}

/** What one source says about the transfer function. Raw signal, never a verdict. */
enum class Transfer {
    /** An explicit non-PQ, non-HLG transfer was signalled. */
    SDR_EXPLICIT,
    PQ,
    HLG,

    /** The source carries a transfer field but it says "unspecified" / unknown / default. */
    UNSPECIFIED,

    /** The source carries no colour description (or could not be read). */
    ABSENT
}

/**
 * All raw inputs of the evidence verdict: container colorInfo, SPS VUI parsed once from the codec config
 * ([bitstreamTransfer]), the decoder output format, and its HDR10+ info flag ([decoderHdr10Plus]).
 */
data class EvidenceSignals(
    val containerTransfer: Transfer = Transfer.ABSENT,
    val bitstreamTransfer: Transfer = Transfer.ABSENT,
    val decoderTransfer: Transfer = Transfer.ABSENT,
    val decoderHdr10Plus: Boolean = false,
    val nativeDv: Boolean = false,
    /** Container luma bit depth (Media3 ColorInfo.lumaBitdepth; NO_VALUE -> null). 8 with no transfer anywhere = SDR. */
    val lumaBitDepth: Int? = null
)

/**
 * THE only place a [ContentHdrEvidence] verdict is constructed. Total over [EvidenceSignals].
 * - native DV -> DV; a decoder-reported HDR10+ info flag wins over everything else.
 * - Decoder output is never positive evidence for SDR (codecs default "unspecified" to SDR_VIDEO); it may only add PQ/HLG.
 * - SDR_CONFIRMED needs an explicit SDR from the container or the SPS VUI and no PQ/HLG anywhere; conflicts -> UNKNOWN.
 * - 8-bit luma is SDR_CONFIRMED only when all three transfers (container, bitstream, decoder) are ABSENT/UNSPECIFIED.
 * - Any PQ is "HDR10+ possible"; unspecified / absent everywhere = UNKNOWN.
 */
fun evidenceOf(s: EvidenceSignals): ContentHdrEvidence {
    if (s.nativeDv) return ContentHdrEvidence.DV
    if (s.decoderHdr10Plus) return ContentHdrEvidence.PQ_HDR10PLUS_PRESENT
    val all = listOf(s.containerTransfer, s.bitstreamTransfer, s.decoderTransfer)
    val pq = Transfer.PQ in all
    val hlg = Transfer.HLG in all
    val sdr = s.containerTransfer == Transfer.SDR_EXPLICIT || s.bitstreamTransfer == Transfer.SDR_EXPLICIT
    return when {
        (pq && (hlg || sdr)) || (hlg && sdr) -> ContentHdrEvidence.UNKNOWN
        pq -> ContentHdrEvidence.PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE
        hlg -> ContentHdrEvidence.HLG
        sdr -> ContentHdrEvidence.SDR_CONFIRMED
        // Transfer unset everywhere: only an 8-bit stream is positively SDR (HDR needs >= 10 bit). Unknown/>8 stays UNKNOWN.
        s.lumaBitDepth == 8 && all.all { it == Transfer.ABSENT || it == Transfer.UNSPECIFIED } -> ContentHdrEvidence.SDR_CONFIRMED
        else -> ContentHdrEvidence.UNKNOWN
    }
}

// ---- source adapters: raw ints/strings -> Transfer (no verdicts) ---------------------------------------------

/** Media3 `C.COLOR_TRANSFER_*`; null (no colorInfo) = ABSENT, [C.COLOR_TRANSFER_SDR]/SRGB/GAMMA_2_2 explicit SDR, everything else UNSPECIFIED. */
fun transferOfMedia3(transfer: Int?): Transfer = when (transfer) {
    null -> Transfer.ABSENT
    C.COLOR_TRANSFER_ST2084 -> Transfer.PQ
    C.COLOR_TRANSFER_HLG -> Transfer.HLG
    C.COLOR_TRANSFER_SDR, C.COLOR_TRANSFER_SRGB, C.COLOR_TRANSFER_GAMMA_2_2 -> Transfer.SDR_EXPLICIT
    else -> Transfer.UNSPECIFIED
}

/** MediaCodec output `KEY_COLOR_TRANSFER` (3 = SDR_VIDEO is the codec default and carries no information); missing key = ABSENT. */
fun transferOfDecoderOutput(colorTransfer: Int?): Transfer = when (colorTransfer) {
    null -> Transfer.ABSENT
    6 -> Transfer.PQ
    7 -> Transfer.HLG
    else -> Transfer.UNSPECIFIED
}

/** libmpv `video-params/gamma`; only an explicit gamma name is SDR_EXPLICIT, empty/"auto"/unknown = UNSPECIFIED. */
fun transferOfMpvGamma(gamma: String?): Transfer {
    val g = gamma?.trim()?.lowercase().orEmpty()
    return when {
        g.contains("pq") || g.contains("st2084") -> Transfer.PQ
        g.contains("hlg") -> Transfer.HLG
        g in MPV_SDR_GAMMAS -> Transfer.SDR_EXPLICIT
        else -> Transfer.UNSPECIFIED
    }
}

/** HEVC SPS VUI transfer_characteristics; null (no VUI / colour description / parse failure) = ABSENT. Primaries never imply SDR. */
fun transferOfSpsCode(code: Int?): Transfer = when (code) {
    null -> Transfer.ABSENT
    1, 6, 14, 15 -> Transfer.SDR_EXPLICIT
    16 -> Transfer.PQ
    18 -> Transfer.HLG
    else -> Transfer.UNSPECIFIED
}

private val MPV_SDR_GAMMAS = setOf("bt.1886", "srgb", "gamma1.8", "gamma2.0", "gamma2.2", "gamma2.4", "gamma2.6", "gamma2.8", "prophoto")
