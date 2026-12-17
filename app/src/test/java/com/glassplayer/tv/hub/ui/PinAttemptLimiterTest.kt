package com.glassplayer.tv.hub.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinAttemptLimiterTest {

    private var now = 1_000L
    private val limiter = PinAttemptLimiter(clock = { now })
    private var verifyCalls = 0

    private fun tryPin(profile: String, correct: Boolean): PinAttemptLimiter.Outcome =
        limiter.attempt(profile) { verifyCalls++; correct }

    private fun failTimes(profile: String, n: Int) = repeat(n) { tryPin(profile, false) }

    @Test fun fourWrongThenRightSucceeds() {
        failTimes("a", 4)
        val ok = tryPin("a", true)
        assertTrue(ok.verified)
        assertEquals(0L, limiter.remainingLockMs("a"))
    }

    @Test fun fifthWrongLocksForThirtySeconds() {
        failTimes("a", 4)
        val fifth = tryPin("a", false)
        assertFalse(fifth.verified)
        assertEquals(30_000L, fifth.lockedForMs)
        assertEquals(30_000L, limiter.remainingLockMs("a"))
    }

    @Test fun correctPinDuringLockIsRejectedWithoutVerify() {
        failTimes("a", 5)
        val calls = verifyCalls
        val out = tryPin("a", true)
        assertFalse(out.verified)
        assertTrue(out.isLocked)
        assertEquals(calls, verifyCalls)
        now += 10_000L
        assertEquals(20_000L, tryPin("a", true).lockedForMs)
        assertEquals(calls, verifyCalls)
    }

    @Test fun allowedAgainAfterThirtySeconds() {
        failTimes("a", 5)
        now += 30_000L
        assertEquals(0L, limiter.remainingLockMs("a"))
        assertTrue(tryPin("a", true).verified)
    }

    @Test fun secondLockoutIsSixtySecondsThenDoublesToCap() {
        failTimes("a", 5)
        now += 30_000L
        failTimes("a", 4)
        assertEquals(60_000L, tryPin("a", false).lockedForMs)
        var expected = 60_000L
        repeat(10) {
            now += expected
            failTimes("a", 4)
            expected = minOf(expected * 2, 15L * 60_000L)
            assertEquals(expected, tryPin("a", false).lockedForMs)
        }
        assertEquals(15L * 60_000L, expected)
    }

    @Test fun successResetsEscalation() {
        failTimes("a", 5)
        now += 30_000L
        assertTrue(tryPin("a", true).verified)
        failTimes("a", 4)
        assertEquals(30_000L, tryPin("a", false).lockedForMs)
    }

    @Test fun profilesAreIsolated() {
        failTimes("a", 5)
        assertTrue(tryPin("b", true).verified)
        assertEquals(0L, limiter.remainingLockMs("b"))
        assertTrue(limiter.remainingLockMs("a") > 0L)
    }

    @Test fun usesInjectedClockNotWallClock() {
        failTimes("a", 5)
        // Only the injected monotonic clock advances the lockout; real time is irrelevant.
        assertEquals(30_000L, limiter.remainingLockMs("a"))
        now += 29_999L
        assertEquals(1L, limiter.remainingLockMs("a"))
    }

    @Test fun messageRoundsUp() {
        assertEquals("Too many attempts. Try again in 1 s", PinAttemptLimiter.message(1L))
        assertEquals("Too many attempts. Try again in 30 s", PinAttemptLimiter.message(30_000L))
        assertEquals("Too many attempts. Try again in 2 min", PinAttemptLimiter.message(120_000L))
    }
}
