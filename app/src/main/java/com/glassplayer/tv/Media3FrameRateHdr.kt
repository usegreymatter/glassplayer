package com.glassplayer.tv

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi

/**
 * Raw container-side signals for a selected video [format] (only `containerTransfer` / `nativeDv` are set; no verdict).
 * DV via its HDR10 base reads as a PQ transfer; native DV sets `nativeDv`; otherwise only the explicit colour info counts
 * (absent colour info = ABSENT, unspecified = UNSPECIFIED, never SDR).
 */
@OptIn(UnstableApi::class)
internal fun containerSignalsOf(context: Context, format: Format): EvidenceSignals {
    if (format.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION) {
        val decision = dolbyVisionDecision(
            format.sampleMimeType,
            format.codecs,
            displayDv = { displaySupportsDolbyVision(context) },
            decoders = MediaCodecDecoderCapability
        )
        return if (decision == DvDecision.PLAY_BASE_LAYER) EvidenceSignals(containerTransfer = Transfer.PQ)
        else EvidenceSignals(nativeDv = true)
    }
    return EvidenceSignals(containerTransfer = transferOfMedia3(format.colorInfo?.colorTransfer))
}
