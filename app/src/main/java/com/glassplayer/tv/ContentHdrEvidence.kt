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

    /** PQ transfer (HDR10, or DV via its HDR10 base) that has NOT been fully bitstream-scanned: HDR10+ is possible. */
    PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE,

    /** PQ and the HEVC bitstream scan (or decoder output) positively saw HDR10+ dynamic metadata. */
    PQ_HDR10PLUS_PRESENT,

    /** PQ and the HEVC bitstream scan COMPLETED (>= [HevcStreamScanner.MIN_ACCESS_UNITS] consecutive AUs) without any HDR10+ SEI. */
    PQ_HDR10PLUS_ABSENT,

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

/** HDR10+ (ST 2094-40) SEI observation. [SCANNED_NONE] says nothing else; the AU count lives in [EvidenceSignals.scanAuCount]. */
enum class Hdr10PlusSei { SEEN, SCANNED_NONE, NOT_SCANNED }

enum class ScanOutcome { COMPLETE, TIMEOUT, ERROR, SKIPPED }

/** All raw inputs of the evidence verdict. */
data class EvidenceSignals(
    val containerTransfer: Transfer = Transfer.ABSENT,
    val bitstreamTransfer: Transfer = Transfer.ABSENT,
    val decoderTransfer: Transfer = Transfer.ABSENT,
    val hdr10Plus: Hdr10PlusSei = Hdr10PlusSei.NOT_SCANNED,
    val scan: ScanOutcome = ScanOutcome.SKIPPED,
    val scanAuCount: Int = 0,
    val nativeDv: Boolean = false
)

/**
 * THE only place a [ContentHdrEvidence] verdict is constructed. Total over [EvidenceSignals].
 * - native DV -> DV; an HDR10+ SEI sighting is sticky and wins over everything else.
 * - Decoder output is never positive evidence for SDR (codecs default "unspecified" to SDR_VIDEO); it may only add PQ/HLG.
 * - SDR_CONFIRMED needs an explicit SDR from the container or the bitstream and no PQ/HLG anywhere; conflicts -> UNKNOWN.
 * - PQ is ABSENT only after a COMPLETE scan of >= [HevcStreamScanner.MIN_ACCESS_UNITS] AUs that saw no SEI; otherwise "possible".
 */
fun evidenceOf(s: EvidenceSignals): ContentHdrEvidence {
    if (s.nativeDv) return ContentHdrEvidence.DV
    if (s.hdr10Plus == Hdr10PlusSei.SEEN) return ContentHdrEvidence.PQ_HDR10PLUS_PRESENT
    val all = listOf(s.containerTransfer, s.bitstreamTransfer, s.decoderTransfer)
    val pq = Transfer.PQ in all
    val hlg = Transfer.HLG in all
    val sdr = s.containerTransfer == Transfer.SDR_EXPLICIT || s.bitstreamTransfer == Transfer.SDR_EXPLICIT
    return when {
        (pq && (hlg || sdr)) || (hlg && sdr) -> ContentHdrEvidence.UNKNOWN
        pq ->
            if (s.scan == ScanOutcome.COMPLETE && s.hdr10Plus == Hdr10PlusSei.SCANNED_NONE &&
                s.scanAuCount >= HevcStreamScanner.MIN_ACCESS_UNITS
            ) ContentHdrEvidence.PQ_HDR10PLUS_ABSENT else ContentHdrEvidence.PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE
        hlg -> ContentHdrEvidence.HLG
        sdr -> ContentHdrEvidence.SDR_CONFIRMED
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

/** True for HEVC elementary streams: plain HEVC, or Dolby Vision profiles whose base layer is HEVC (dvhe/dvh1). */
fun isHevcBitstream(sampleMimeType: String?, codecs: String?): Boolean =
    sampleMimeType == "video/hevc" ||
        (sampleMimeType == "video/dolby-vision" && codecs?.trim()?.lowercase()?.startsWith("dvh") == true)

/**
 * Whether the bitstream scan can change the verdict: HEVC with unknown colour (it may reveal SDR/PQ), or
 * unscanned PQ on an HDR10+ display (it may reveal HDR10+ absent/present). Everything else is already settled.
 */
fun hevcScanNeeded(
    sampleMimeType: String?,
    codecs: String?,
    evidence: ContentHdrEvidence,
    displaySupportsHdr10Plus: Boolean
): Boolean = isHevcBitstream(sampleMimeType, codecs) && when (evidence) {
    ContentHdrEvidence.UNKNOWN -> true
    ContentHdrEvidence.PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE -> displaySupportsHdr10Plus
    else -> false
}

private val MPV_SDR_GAMMAS = setOf("bt.1886", "srgb", "gamma1.8", "gamma2.0", "gamma2.2", "gamma2.4", "gamma2.6", "gamma2.8", "prophoto")
