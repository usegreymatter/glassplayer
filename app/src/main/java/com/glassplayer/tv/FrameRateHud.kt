package com.glassplayer.tv

import com.glassplayer.tv.hub.data.formatFrameRateBadge
import com.glassplayer.tv.hub.data.trimmedHz

/**
 * Plain-words HUD line for the frame-rate decision, with the evidence behind it:
 *  - display runs the content rate:  "23.976 · TV 23.976 Hz"
 *  - kept steady by the evidence guard: "TV 60 Hz (HDR10+ — kept steady)", "TV 60 Hz (colour unknown — kept steady)",
 *    unproven PQ on an HDR10+ display: "TV 60 Hz (HDR: set Match frame rate On once)"
 *  - Auto switched because the display is proven: "24 · TV 24 Hz" (no "(manual)")
 *  - matching off: "TV 60 Hz (match off)"; the owner's per-title On/Off choice appends " (manual)"
 * Without a [decision] (engine has not decided yet / MPV) it falls back to [formatFrameRateBadge]. Blank when content fps is unknown.
 */
fun frameRateHudLine(contentFps: Float, displayHz: Float, decision: FrameRateDecision?): String {
    val line = frameRateHudBase(contentFps, displayHz, decision)
    return if (decision?.manual == true && line.isNotEmpty()) "$line (manual)" else line
}

private fun frameRateHudBase(contentFps: Float, displayHz: Float, decision: FrameRateDecision?): String {
    if (decision == null) return formatFrameRateBadge(contentFps, displayHz)
    if (!contentFps.isFinite() || contentFps <= 0f) return ""
    val content = trimmedHz(contentFps)
    if (!displayHz.isFinite() || displayHz <= 0f) return "$content content"
    val tv = "TV ${trimmedHz(displayHz)} Hz"
    if (FrameRatePolicyRules.hasMatchingRate(contentFps, listOf(displayHz))) return "$content · $tv"
    return when {
        decision.policy == FrameRatePolicy.OFF -> "$tv (match off)"
        decision.policy == FrameRatePolicy.ALWAYS -> "$content · $tv (switch requested)"
        decision.hdrBlocked && !decision.tagged && decision.learningEnabled &&
            decision.evidence == ContentHdrEvidence.PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE ->
            "$tv (HDR: set Match frame rate On once)"
        decision.hdrBlocked -> "$tv (${hdrReason(decision)} — kept steady)"
        else -> "$tv (kept steady)"
    }
}

private fun hdrReason(d: FrameRateDecision): String = when {
    d.tagged -> "HDR10+"
    else -> when (d.evidence) {
        ContentHdrEvidence.PQ_HDR10PLUS_PRESENT -> "HDR10+"
        ContentHdrEvidence.PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE -> "HDR"
        ContentHdrEvidence.DV -> "Dolby Vision"
        ContentHdrEvidence.UNKNOWN -> "colour unknown"
        ContentHdrEvidence.SDR_CONFIRMED, ContentHdrEvidence.HLG -> "HDR"
    }
}
