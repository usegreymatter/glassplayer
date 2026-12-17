package com.glassplayer.tv

import androidx.media3.common.C

/**
 * HUD badge for the video actually being shown. A Dolby Vision file played through its HEVC base layer
 * ([DvDecision.PLAY_BASE_LAYER]) is HDR10/HLG to the display, so it must not claim "DV".
 * [dvDecision] is null when the track is not Dolby Vision.
 */
internal fun dvHdrBadge(dvDecision: DvDecision?, colorTransfer: Int?): String = when {
    dvDecision == DvDecision.PLAY_DV_NATIVE -> "DV"
    // DV track without a native path: HEVC base is HDR10 unless it signals HLG (P8.4); unsignalled -> HDR10
    dvDecision == DvDecision.PLAY_BASE_LAYER ->
        if (colorTransfer == C.COLOR_TRANSFER_HLG) "HLG" else "HDR10"
    dvDecision == DvDecision.HANDOFF_MPV -> "DV"
    colorTransfer == C.COLOR_TRANSFER_ST2084 -> "HDR10"
    colorTransfer == C.COLOR_TRANSFER_HLG -> "HLG"
    else -> ""
}
