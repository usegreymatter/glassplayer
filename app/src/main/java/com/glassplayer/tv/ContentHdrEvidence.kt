package com.glassplayer.tv

import androidx.media3.common.C
import androidx.media3.common.Format

/**
 * What we positively KNOW about the pixels the display will receive. Anything we merely guessed is [UNKNOWN];
 * a missing/absent colour description is never SDR.
 */
enum class ContentHdrEvidence {
    /** Explicit colour info (container or decoder output) says a non-PQ, non-HLG transfer. */
    SDR_CONFIRMED,
    HLG,

    /** Dolby Vision decoded natively (display sees DV). */
    DV,

    /** PQ transfer (HDR10, or DV via its HDR10 base) that has NOT been bitstream-scanned: HDR10+ is possible. */
    PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE,

    /** PQ and the HEVC bitstream scan (or decoder output) positively saw HDR10+ dynamic metadata. */
    PQ_HDR10PLUS_PRESENT,

    /** PQ and the HEVC bitstream scan completed (SPS read, >= 48 AUs / 2 s) without any HDR10+ SEI. */
    PQ_HDR10PLUS_ABSENT,

    /** No explicit colour evidence yet. */
    UNKNOWN
}

/** Evidence from a Media3 colour transfer; null / [Format.NO_VALUE] (colour info absent or unspecified) = UNKNOWN. */
fun evidenceFromColorTransfer(transfer: Int?): ContentHdrEvidence = when (transfer) {
    null, Format.NO_VALUE -> ContentHdrEvidence.UNKNOWN
    C.COLOR_TRANSFER_ST2084 -> ContentHdrEvidence.PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE
    C.COLOR_TRANSFER_HLG -> ContentHdrEvidence.HLG
    else -> ContentHdrEvidence.SDR_CONFIRMED
}

/** Evidence from libmpv `video-params/gamma`; empty/"auto"/unrecognised = UNKNOWN (never assume SDR). */
fun evidenceFromMpvGamma(gamma: String?): ContentHdrEvidence {
    val g = gamma?.trim()?.lowercase().orEmpty()
    return when {
        g.isEmpty() || g == "auto" -> ContentHdrEvidence.UNKNOWN
        g.contains("pq") || g.contains("st2084") -> ContentHdrEvidence.PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE
        g.contains("hlg") -> ContentHdrEvidence.HLG
        g in MPV_SDR_GAMMAS -> ContentHdrEvidence.SDR_CONFIRMED
        else -> ContentHdrEvidence.UNKNOWN
    }
}

/** Evidence from a finished [HevcStreamScanner] result; no result (timeout / failure) = UNKNOWN. HDR10+ SEI always wins. */
fun evidenceFromScan(result: HevcScanResult?): ContentHdrEvidence = when {
    result == null -> ContentHdrEvidence.UNKNOWN
    result.hdr10Plus -> ContentHdrEvidence.PQ_HDR10PLUS_PRESENT
    else -> when (result.transfer) {
        HevcTransfer.SDR -> ContentHdrEvidence.SDR_CONFIRMED
        HevcTransfer.HLG -> ContentHdrEvidence.HLG
        HevcTransfer.PQ -> ContentHdrEvidence.PQ_HDR10PLUS_ABSENT
        HevcTransfer.UNKNOWN -> ContentHdrEvidence.UNKNOWN
    }
}

/**
 * Evidence from the decoder's output MediaFormat (KEY_COLOR_TRANSFER, KEY_HDR10_PLUS_INFO present).
 * HDR10+ info present is positive; a PQ transfer alone cannot prove absence, so it stays unscanned PQ.
 */
fun evidenceFromDecoderOutput(colorTransfer: Int?, hdr10PlusInfoPresent: Boolean): ContentHdrEvidence =
    if (hdr10PlusInfoPresent) ContentHdrEvidence.PQ_HDR10PLUS_PRESENT else evidenceFromColorTransfer(colorTransfer)

/**
 * The one combine rule. Precedence: container colorInfo > bitstream scan > decoder output.
 * - Native DV stays DV.
 * - A positive HDR10+ sighting (scan or decoder output) wins over any non-DV container verdict:
 *   it can only block ALWAYS, never lift it (fail closed).
 * - Otherwise a container SDR/HLG verdict stands.
 * - Container PQ is "unscanned PQ" until the scan reports PRESENT/ABSENT.
 * - Container UNKNOWN takes the scan, then the decoder output, else stays UNKNOWN.
 * [scan] / [decoderOut] are null when that source never reported (timeout, non-HEVC, no scanner).
 */
fun combineHdrEvidence(
    container: ContentHdrEvidence,
    scan: ContentHdrEvidence?,
    decoderOut: ContentHdrEvidence?
): ContentHdrEvidence {
    if (container == ContentHdrEvidence.DV) return container
    if (scan == ContentHdrEvidence.PQ_HDR10PLUS_PRESENT || decoderOut == ContentHdrEvidence.PQ_HDR10PLUS_PRESENT) {
        return ContentHdrEvidence.PQ_HDR10PLUS_PRESENT
    }
    return when (container) {
        ContentHdrEvidence.PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE ->
            if (scan == ContentHdrEvidence.PQ_HDR10PLUS_ABSENT) ContentHdrEvidence.PQ_HDR10PLUS_ABSENT else container
        ContentHdrEvidence.UNKNOWN -> when {
            scan != null && scan != ContentHdrEvidence.UNKNOWN -> scan
            decoderOut != null && decoderOut != ContentHdrEvidence.UNKNOWN -> decoderOut
            else -> ContentHdrEvidence.UNKNOWN
        }
        else -> container
    }
}

/** True for HEVC elementary streams: plain HEVC, or Dolby Vision profiles whose base layer is HEVC (dvhe/dvh1). */
fun isHevcBitstream(sampleMimeType: String?, codecs: String?): Boolean =
    sampleMimeType == "video/hevc" ||
        (sampleMimeType == "video/dolby-vision" && codecs?.startsWith("dvh") == true)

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

private val MPV_SDR_GAMMAS = setOf("bt.1886", "srgb", "gamma1.8", "gamma2.0", "gamma2.2", "gamma2.4", "gamma2.6", "gamma2.8", "prophoto", "linear")
