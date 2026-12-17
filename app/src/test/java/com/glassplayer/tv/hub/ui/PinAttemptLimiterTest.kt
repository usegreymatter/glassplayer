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

    // ---- persistence across relaunch ----

    private class MemStore(var data: String? = null) : PinLockoutStore {
        override fun load(): String? = data
        override fun save(serialized: String) { data = serialized }
    }

    private var wall = 1_700_000_000_000L
    private val store = MemStore()

    /** A "relaunched" limiter sharing the store; clocks are the test's current mono/wall values. */
    private fun relaunch() = PinAttemptLimiter(clock = { now }, store = store, wallClock = { wall })

    private fun persistent() = relaunch()

    @Test fun lockoutSurvivesNewInstance() {
        val a = persistent()
        repeat(5) { a.attempt("p") { false } }
        assertEquals(30_000L, a.remainingLockMs("p"))
        now += 10_000L; wall += 10_000L
        val b = relaunch()
        assertEquals(20_000L, b.remainingLockMs("p"))
        var called = false
        val out = b.attempt("p") { called = true; true }
        assertFalse(out.verified)
        assertFalse(called)
    }

    @Test fun failureBudgetSurvivesNewInstance() {
        val a = persistent()
        repeat(4) { a.attempt("p") { false } }
        val b = relaunch()
        val fifth = b.attempt("p") { false }
        assertEquals(30_000L, fifth.lockedForMs) // budget not reset by relaunch
    }

    @Test fun escalationSurvivesNewInstance() {
        val a = persistent()
        repeat(5) { a.attempt("p") { false } }
        now += 30_000L; wall += 30_000L
        val b = relaunch()
        repeat(4) { b.attempt("p") { false } }
        assertEquals(60_000L, b.attempt("p") { false }.lockedForMs)
    }

    @Test fun wallClockRewoundDoesNotShortenLock() {
        val a = persistent()
        repeat(5) { a.attempt("p") { false } }
        now += 10_000L
        wall -= 3_600_000L // user rewinds the clock
        val b = relaunch()
        assertEquals(30_000L, b.remainingLockMs("p"))
    }

    @Test fun wallClockForwardWithinBootDoesNotShortenLock() {
        val a = persistent()
        repeat(5) { a.attempt("p") { false } }
        now += 10_000L
        wall += 3_600_000L // clock jumped forward; monotonic clock wins
        val b = relaunch()
        assertEquals(20_000L, b.remainingLockMs("p"))
    }

    @Test fun lockExpiresAfterRealTimePasses() {
        val a = persistent()
        repeat(5) { a.attempt("p") { false } }
        now += 30_000L; wall += 30_000L
        val b = relaunch()
        assertEquals(0L, b.remainingLockMs("p"))
        assertTrue(b.attempt("p") { true }.verified)
    }

    @Test fun rebootWithResetMonotonicClockRestoresFullLock() {
        val a = persistent()
        repeat(5) { a.attempt("p") { false } }
        val savedNow = now
        now = savedNow - 500_000L // monotonic clock restarted lower after a reboot
        wall += 10_000L
        val b = relaunch()
        assertEquals(30_000L, b.remainingLockMs("p"))
    }

    @Test fun rebootPlusForwardWallClockDoesNotClearLock() {
        val a = persistent()
        repeat(5) { a.attempt("p") { false } }
        now -= 500_000L // reboot
        wall += 3_600_000L // attacker advances the clock 1h
        val b = relaunch()
        assertEquals(30_000L, b.remainingLockMs("p"))
        assertTrue(b.attempt("p") { true }.isLocked)
    }

    // S-d: a damaged store means the attempt history is unknown -> fail CLOSED (was: ignored = unlocked).
    @Test fun corruptStoreFailsClosedForBaseWindow() {
        for (garbage in listOf("", "\u0000\u0001", "v1\nnot\tenough", "v1\na\tb\tc\td\te\tf\n", "%%%\t1\t1\t1\t1\t1", "v1\np\t-1\t0\t0\t0\t0\n", "garbage-without-header")) {
            val bad = PinAttemptLimiter(clock = { now }, store = MemStore(garbage), wallClock = { wall })
            assertEquals(garbage, 30_000L, bad.remainingLockMs("p"))
            var called = false
            val out = bad.attempt("p") { called = true; true }
            assertFalse(garbage, out.verified)
            assertTrue(garbage, out.isLocked)
            assertFalse(garbage, called)
            now += 30_000L
            assertEquals(garbage, 0L, bad.remainingLockMs("p"))
            assertTrue(garbage, bad.attempt("p") { true }.verified)
            now -= 30_000L
        }
    }

    @Test fun unwritableStoreFailsClosedForBaseWindow() {
        val ro = object : PinLockoutStore {
            override fun load(): String? = null
            override fun save(serialized: String) = throw java.io.IOException("read-only")
            override fun isWritable(): Boolean = false
        }
        val l = PinAttemptLimiter(clock = { now }, store = ro, wallClock = { wall })
        assertEquals(30_000L, l.remainingLockMs("p"))
        assertTrue(l.attempt("p") { true }.isLocked)
        now += 30_000L
        assertEquals(0L, l.remainingLockMs("p"))
    }

    @Test fun missingStoreIsAFreshInstallNotALock() {
        val l = PinAttemptLimiter(clock = { now }, store = MemStore(null), wallClock = { wall })
        assertEquals(0L, l.remainingLockMs("p"))
        assertTrue(l.attempt("p") { true }.verified)
    }

    @Test fun fileStoreWithCorruptFileFailsClosed() {
        val dir = java.nio.file.Files.createTempDirectory("pinlock").toFile()
        try {
            val f = java.io.File(dir, "pin_lockout.v1")
            f.writeText("\u0000not a lockout file")
            val l = PinAttemptLimiter(clock = { now }, store = FilePinLockoutStore(f), wallClock = { wall })
            assertEquals(30_000L, l.remainingLockMs("p"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun throwingStoreNeverCrashes() {
        val boom = object : PinLockoutStore {
            override fun load(): String? = throw IllegalStateException("x")
            override fun save(serialized: String) = throw IllegalStateException("y")
        }
        val l = PinAttemptLimiter(clock = { now }, store = boom, wallClock = { wall })
        repeat(5) { l.attempt("p") { false } }
        assertEquals(30_000L, l.remainingLockMs("p"))
    }

    @Test fun successClearsPersistedState() {
        val a = persistent()
        repeat(4) { a.attempt("p") { false } }
        assertTrue(a.attempt("p") { true }.verified)
        val b = relaunch()
        repeat(4) { b.attempt("p") { false } }
        // Fresh budget and no escalation after a success: first lockout is the base 30 s again.
        assertEquals(30_000L, b.attempt("p") { false }.lockedForMs)
    }

    @Test fun resetProfileClearsPersistedState() {
        val a = persistent()
        repeat(5) { a.attempt("p") { false } }
        a.reset("p")
        val b = relaunch()
        assertEquals(0L, b.remainingLockMs("p"))
    }

    @Test fun persistedDataNeverContainsPin() {
        val a = persistent()
        a.attempt("p") { false }
        assertFalse(store.data!!.contains("1234"))
    }

    @Test fun messageRoundsUp() {
        assertEquals("Too many attempts. Try again in 1 s", PinAttemptLimiter.message(1L))
        assertEquals("Too many attempts. Try again in 30 s", PinAttemptLimiter.message(30_000L))
        assertEquals("Too many attempts. Try again in 2 min", PinAttemptLimiter.message(120_000L))
    }
}
