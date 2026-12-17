package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.MonotonicClock

/**
 * Per-profile brute-force budget for the 4-digit profile PIN.
 *
 * [maxFailures] consecutive wrong attempts lock the profile for [baseLockMs]; every further lockout
 * doubles (30 s, 60 s, 120 s, ...) up to [maxLockMs]. A success resets the profile. While locked,
 * attempts are rejected WITHOUT invoking the verifier, so a correct PIN cannot be confirmed during
 * the lockout. Uses a monotonic clock so wall-clock changes cannot shorten a lockout.
 *
 * Pure JVM (injectable clock) so it is unit-testable.
 */
internal class PinAttemptLimiter(
    private val clock: () -> Long = MonotonicClock::nowMs,
    private val maxFailures: Int = DEFAULT_MAX_FAILURES,
    private val baseLockMs: Long = DEFAULT_BASE_LOCK_MS,
    private val maxLockMs: Long = DEFAULT_MAX_LOCK_MS
) {

    /**
     * [verified] — the PIN was checked and correct. [lockedForMs] — > 0 when the attempt was rejected
     * because the profile is locked, or when this wrong attempt just triggered a lockout.
     */
    data class Outcome(val verified: Boolean, val lockedForMs: Long) {
        val isLocked: Boolean get() = lockedForMs > 0L
    }

    private class State {
        var failures = 0
        var lockouts = 0
        var lockedUntil = 0L
        var locked = false
    }

    private val states = HashMap<String, State>()

    /** Remaining lockout for [profileId] in ms, 0 when attempts are allowed. */
    @Synchronized
    fun remainingLockMs(profileId: String): Long {
        val s = states[profileId] ?: return 0L
        return remaining(s)
    }

    /** Runs [verify] unless [profileId] is locked; records the result. */
    @Synchronized
    fun attempt(profileId: String, verify: () -> Boolean): Outcome {
        val state = states.getOrPut(profileId) { State() }
        val left = remaining(state)
        if (left > 0L) return Outcome(verified = false, lockedForMs = left)
        if (verify()) {
            states.remove(profileId)
            return Outcome(verified = true, lockedForMs = 0L)
        }
        state.failures++
        if (state.failures >= maxFailures) {
            val shift = minOf(state.lockouts, 30)
            val duration = minOf(baseLockMs * (1L shl shift), maxLockMs)
            state.lockouts++
            state.failures = 0
            state.locked = true
            state.lockedUntil = clock() + duration
            return Outcome(verified = false, lockedForMs = duration)
        }
        return Outcome(verified = false, lockedForMs = 0L)
    }

    /** Forget all state for a profile (e.g. when it is deleted). */
    @Synchronized
    fun reset(profileId: String) {
        states.remove(profileId)
    }

    private fun remaining(s: State): Long {
        if (!s.locked) return 0L
        val left = s.lockedUntil - clock()
        if (left <= 0L) {
            s.locked = false
            return 0L
        }
        return left
    }

    companion object {
        const val DEFAULT_MAX_FAILURES = 5
        const val DEFAULT_BASE_LOCK_MS = 30_000L
        const val DEFAULT_MAX_LOCK_MS = 15L * 60_000L

        /** "Try again in N s" (rounded up; minutes once above 90 s). */
        fun message(remainingMs: Long): String {
            val secs = ((remainingMs + 999L) / 1000L).coerceAtLeast(1L)
            return if (secs > 90L) "Too many attempts. Try again in ${(secs + 59L) / 60L} min"
            else "Too many attempts. Try again in $secs s"
        }
    }
}
