package com.glassplayer.tv

/**
 * The ONE HUD / pause-line HDR chip, derived from the same [ContentHdrEvidence] verdict the frame-rate policy uses
 * (container colorInfo, SPS VUI and decoder output merged by [evidenceOf]), never from container colorInfo alone:
 * PQ -> "HDR10"; PQ + HDR10+ (decoder info or hub tag) -> "HDR10+"; HLG -> "HLG"; DV on a DV decoder -> "Dolby Vision".
 * A DV file played through its HEVC base layer is PQ/HLG to the display, so it never claims DV.
 * No/unknown/SDR evidence -> "". MPV derives its evidence from `video-params/gamma` ([mpvHdrChip]) and uses this same chip.
 */
internal fun hdrChipOf(evidence: ContentHdrEvidence, hdrTag: ContentHdrTag = ContentHdrTag.UNKNOWN): String = when (evidence) {
    ContentHdrEvidence.DV -> "Dolby Vision"
    ContentHdrEvidence.PQ_HDR10PLUS_PRESENT -> "HDR10+"
    ContentHdrEvidence.PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE -> if (hdrTag == ContentHdrTag.HDR10_PLUS) "HDR10+" else "HDR10"
    ContentHdrEvidence.HLG -> "HLG"
    ContentHdrEvidence.SDR_CONFIRMED, ContentHdrEvidence.UNKNOWN -> ""
}

/** MPV chip: libmpv `video-params/gamma` -> evidence -> the one [hdrChipOf] (pq/st2084 -> HDR10, hlg -> HLG, else ""). */
internal fun mpvHdrChip(gamma: String?, hdrTag: ContentHdrTag = ContentHdrTag.UNKNOWN): String =
    hdrChipOf(evidenceOf(EvidenceSignals(containerTransfer = transferOfMpvGamma(gamma))), hdrTag)
