package com.glassplayer.tv

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi

/**
 * Raw static signals for a selected video [format] (`containerTransfer` / `bitstreamTransfer` / `nativeDv`; no verdict).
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
    // SPS VUI from the codec config, parsed once (no live buffers); non-HEVC has no such source.
    val spsCode = if (format.sampleMimeType == MimeTypes.VIDEO_H265) {
        HevcBitstreamProbe.spsTransferFromConfig(format.initializationData)
    } else null
    return EvidenceSignals(
        containerTransfer = transferOfMedia3(format.colorInfo?.colorTransfer),
        bitstreamTransfer = transferOfSpsCode(spsCode),
        lumaBitDepth = format.colorInfo?.lumaBitdepth?.takeIf { it != Format.NO_VALUE && it > 0 }
    )
}
