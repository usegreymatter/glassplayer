package com.glassplayer.tv

/**
 * The ONE HUD / pause-line HDR chip, derived from the same [ContentHdrEvidence] verdict the frame-rate policy uses
 * (container colorInfo, SPS VUI and decoder output merged by [evidenceOf]), never from container colorInfo alone:
 * PQ -> "HDR10"; PQ + HDR10+ (decoder info or hub tag) -> "HDR10+"; HLG -> "HLG"; DV on a DV decoder -> "Dolby Vision".
 * A DV file played through its HEVC base layer is PQ/HLG to the display, so it never claims DV.
 * A display without HDR10+ shows HDR10+ content as "HDR10". The wording comes from [ResolvedFormatLabel].
 * No/unknown/SDR evidence -> "". MPV derives its evidence from `video-params/gamma` ([mpvHdrChip]) and uses this same chip.
 */
internal fun hdrChipOf(
    evidence: ContentHdrEvidence,
    hdrTag: ContentHdrTag = ContentHdrTag.UNKNOWN,
    hdrTypes: Set<Int> = emptySet()
): String = ResolvedFormatLabel.ofPlayback(evidence, hdrTag, hdrTypes).badge

/** MPV chip: libmpv `video-params/gamma` -> evidence -> the one [hdrChipOf] (pq/st2084 -> HDR10, hlg -> HLG, else ""). */
internal fun mpvHdrChip(
    gamma: String?,
    hdrTag: ContentHdrTag = ContentHdrTag.UNKNOWN,
    hdrTypes: Set<Int> = emptySet()
): String = hdrChipOf(evidenceOf(EvidenceSignals(containerTransfer = transferOfMpvGamma(gamma))), hdrTag, hdrTypes)
