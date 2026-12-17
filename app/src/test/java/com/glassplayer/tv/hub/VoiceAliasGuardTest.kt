package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.ui.VoiceAliasDecision
import com.glassplayer.tv.hub.ui.VoiceAliasGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceAliasGuardTest {

    @Test
    fun foreground_unlocked_firstLaunch_starts() {
        assertEquals(
            VoiceAliasDecision.START,
            VoiceAliasGuard.decide(isForeground = true, pickerLocked = false, nowMs = 10_000L, lastStartMs = null)
        )
    }

    @Test
    fun notForeground_isDeferred_notStarted() {
        assertEquals(
            VoiceAliasDecision.DEFER_UNTIL_RESUMED,
            VoiceAliasGuard.decide(isForeground = false, pickerLocked = false, nowMs = 10_000L, lastStartMs = null)
        )
    }

    @Test
    fun pickerLocked_dropsEvenWhenForeground() {
        assertEquals(
            VoiceAliasDecision.DROP,
            VoiceAliasGuard.decide(isForeground = true, pickerLocked = true, nowMs = 10_000L, lastStartMs = null)
        )
        assertEquals(
            VoiceAliasDecision.DROP,
            VoiceAliasGuard.decide(isForeground = false, pickerLocked = true, nowMs = 10_000L, lastStartMs = null)
        )
    }

    @Test
    fun duplicateWithinDebounce_dropped_thenAllowedAfter() {
        assertEquals(
            VoiceAliasDecision.DROP,
            VoiceAliasGuard.decide(true, false, nowMs = 10_599L, lastStartMs = 10_000L)
        )
        assertEquals(
            VoiceAliasDecision.START,
            VoiceAliasGuard.decide(true, false, nowMs = 10_600L, lastStartMs = 10_000L)
        )
    }

    @Test
    fun deferredLaunch_honouredOnlyWhenFresh() {
        assertTrue(VoiceAliasGuard.isDeferredFresh(deferredAtMs = 1_000L, nowMs = 2_000L))
        assertTrue(VoiceAliasGuard.isDeferredFresh(1_000L, 1_000L + VoiceAliasGuard.DEFER_TTL_MS))
        assertFalse(VoiceAliasGuard.isDeferredFresh(1_000L, 1_001L + VoiceAliasGuard.DEFER_TTL_MS))
    }
}
