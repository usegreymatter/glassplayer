package com.glassplayer.tv

/** True when [evidence] positively says the decoded stream is HDR (anything but SDR_CONFIRMED / UNKNOWN). Uncapped by the display. */
internal fun isHdrContentEvidence(evidence: ContentHdrEvidence): Boolean =
    evidence != ContentHdrEvidence.SDR_CONFIRMED && evidence != ContentHdrEvidence.UNKNOWN

/**
 * Whether the mood-accent PixelCopy probe may be scheduled.
 *
 * The probe must never read an HDR-decoded Media3 surface. That is a property of the STREAM ([contentHdr], uncapped
 * content evidence), not of the display: `PlayerUiState.hdrBadge` is capped to the display by
 * [ResolvedFormatLabel.ofPlayback], so a known-SDR TV playing an HDR stream has an empty badge and was wrongly
 * probed. The display is deliberately NOT an input: a display
 * that cannot show HDR does not make the decoded surface SDR, so unknown, SDR and HDR displays share one verdict.
 */
internal fun moodProbeAllowed(engineName: String, contentHdr: Boolean): Boolean =
    !(engineName == ENGINE_MEDIA3 && contentHdr)
