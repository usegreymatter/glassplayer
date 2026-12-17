package com.glassplayer.tv

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi

/**
 * Evidence about the pixels the display will receive for a selected video [format].
 * DV via its HDR10 base is PQ; native DV is DV; otherwise only explicit colour info counts
 * (absent colour info = UNKNOWN, never SDR).
 */
@OptIn(UnstableApi::class)
internal fun frameRateEvidenceOf(context: Context, format: Format): ContentHdrEvidence {
    if (format.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION) {
        val decision = dolbyVisionDecision(
            format.sampleMimeType,
            format.codecs,
            displayDv = { displaySupportsDolbyVision(context) },
            decoders = MediaCodecDecoderCapability
        )
        return if (decision == DvDecision.PLAY_BASE_LAYER) ContentHdrEvidence.PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE
        else ContentHdrEvidence.DV
    }
    return evidenceFromColorTransfer(format.colorInfo?.colorTransfer)
}
