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

    /** PQ transfer (HDR10, or DV via its HDR10 base). Media3 cannot see HDR10+ metadata, so HDR10+ is possible. */
    PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE,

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

private val MPV_SDR_GAMMAS = setOf("bt.1886", "srgb", "gamma1.8", "gamma2.0", "gamma2.2", "gamma2.4", "gamma2.6", "gamma2.8", "prophoto", "linear")
