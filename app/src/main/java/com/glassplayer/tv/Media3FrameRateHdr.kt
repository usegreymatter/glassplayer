package com.glassplayer.tv

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi

/** HDR type the display will receive for a selected video [format], plus whether a DV file is played via its HDR10 base. */
@OptIn(UnstableApi::class)
internal fun frameRateHdrOf(context: Context, format: Format): Pair<ContentHdrType, Boolean> {
    if (format.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION) {
        val decision = dolbyVisionDecision(
            format.sampleMimeType,
            format.codecs,
            displayDv = { displaySupportsDolbyVision(context) },
            decoderDv = { DolbyVisionCapability.decoderSupportsProfile(it) }
        )
        return ContentHdrType.DV to (decision == DvDecision.PLAY_HEVC_BASE)
    }
    val type = when (format.colorInfo?.colorTransfer) {
        C.COLOR_TRANSFER_ST2084 -> ContentHdrType.HDR10
        C.COLOR_TRANSFER_HLG -> ContentHdrType.HLG
        else -> ContentHdrType.SDR
    }
    return type to false
}
