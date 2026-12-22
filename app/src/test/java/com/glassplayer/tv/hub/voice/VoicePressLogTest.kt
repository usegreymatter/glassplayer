package com.glassplayer.tv.hub.voice

import com.glassplayer.tv.hub.ui.VoiceAliasDecision
import org.junit.Assert.assertEquals
import org.junit.Test

class VoicePressLogTest {
    @Test fun everyDropReasonWritesOneLine() {
        val lines = mutableListOf<String>()
        val log = VoicePressLog({ 0L }) { lines += it }
        val outcomes = listOf(
            VoicePressLog.hubOutcome(false, false, false, false),
            VoicePressLog.hubOutcome(true, false, false, false),
            VoicePressLog.hubOutcome(true, true, true, false),
            VoicePressLog.hubOutcome(true, true, false, true),
            VoicePressLog.starOutcome(false, false, false, true, 999),
            VoicePressLog.starOutcome(true, true, false, true, 999),
            VoicePressLog.starOutcome(true, false, false, true, 1),
            VoicePressLog.aliasOutcome(VoiceAliasDecision.DROP, false)!!,
            VoicePressLog.boundaryDrop(false, false, true),
            VoicePressLog.boundaryDrop(true, false, false),
            VoicePressLog.boundaryDrop(true, false, true)
        )
        outcomes.forEach { log.log(VoicePressSource.STAR, it) }
        assertEquals(
            listOf(
                "no_hub", "voice_busy", "player", "profile_picker", "not_started", "from_history",
                "debounce", "debounce", "not_resumed", "paused_since", "newer_press"
            ).map { "source=star outcome=$it" },
            lines
        )
    }

    @Test fun searchKeyIsNotLoggedAgainBySearchRequest() {
        val lines = mutableListOf<String>()
        val log = VoicePressLog({ 0L }) { lines += it }
        log.key("player", searchKey = true)
        log.search("player")
        assertEquals(1, lines.size)
    }

    @Test fun attemptLineCarriesCaptureStats() {
        assertEquals(
            "path=openai_capture micOpenMs=1 speech=y err=stt_failed route=7 connectMs=20 peakRms=900",
            voiceAttemptLine(VoicePath.OPENAI_CAPTURE, 1L, true, "stt_failed", CaptureStats(7, 20L, 900.4))
        )
    }
}
