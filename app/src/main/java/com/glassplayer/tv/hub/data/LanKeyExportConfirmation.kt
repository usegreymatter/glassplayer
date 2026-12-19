package com.glassplayer.tv.hub.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest
import java.security.SecureRandom

/** Monotonic milliseconds (not affected by wall-clock changes); JVM-safe. For security deadlines only. */
object MonotonicClock {
    fun nowMs(): Long = System.nanoTime() / 1_000_000L
}

/**
 * Explicit on-TV confirmation gate for LAN `POST /api/export-setup/request` (and `/api/sync/request`).
 *
 * Flow: a phone asks for keys -> [requestApproval] (TV shows an Approve banner) -> the person at the
 * TV presses Approve -> [approve] mints a one-time SecureRandom code shown ON THE TV -> the phone sends
 * the code back and the server calls [consume]. The code is single use, expires after at most
 * [MAX_TTL_MS] (2 min), and is invalidated after [MAX_FAILED_ATTEMPTS] wrong guesses.
 *
 * Pure JVM (injectable clock) so it is unit-testable without Android or sockets.
 */
class LanKeyExportConfirmation(
    private val clock: () -> Long = MonotonicClock::nowMs,
    ttlMs: Long = MAX_TTL_MS,
    private val random: SecureRandom = SecureRandom()
) {
    sealed interface State {
        object Idle : State
        data class AwaitingApproval(val expiresAtMs: Long) : State
        data class Approved(val code: String, val expiresAtMs: Long) : State {
            // Never let the code leak through logs / toString.
            override fun toString(): String = "Approved(expiresAtMs=$expiresAtMs)"
        }
    }

    val ttlMs: Long = ttlMs.coerceIn(1L, MAX_TTL_MS)

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()
    private var failedAttempts = 0

    /** Current state with lazy expiry applied. */
    @Synchronized
    fun currentState(): State = expireLocked()

    /** Phone asked for keys. Starts (or keeps) an approval window; never reveals a code. */
    @Synchronized
    fun requestApproval(): State {
        val cur = expireLocked()
        if (cur !is State.Idle) return cur
        failedAttempts = 0
        return publish(State.AwaitingApproval(clock() + ttlMs))
    }

    /** TV user pressed Approve. Returns the one-time code, or null if nothing is awaiting approval. */
    @Synchronized
    fun approve(): String? {
        if (expireLocked() !is State.AwaitingApproval) return null
        val code = newCode()
        failedAttempts = 0
        publish(State.Approved(code, clock() + ttlMs))
        return code
    }

    /** TV user pressed Deny / dismissed the banner. */
    @Synchronized
    fun deny() {
        publish(State.Idle)
    }

    /** True exactly once for the approved code while unexpired; constant-time compare. */
    @Synchronized
    fun consume(candidate: String?): Boolean {
        val cur = expireLocked() as? State.Approved ?: return false
        val supplied = candidate?.trim()?.uppercase().orEmpty()
        val ok = supplied.isNotEmpty() && MessageDigest.isEqual(
            supplied.toByteArray(Charsets.UTF_8),
            cur.code.toByteArray(Charsets.UTF_8)
        )
        if (ok) {
            publish(State.Idle)
            return true
        }
        failedAttempts++
        if (failedAttempts >= MAX_FAILED_ATTEMPTS) publish(State.Idle)
        return false
    }

    private fun expireLocked(): State {
        val cur = _state.value
        val exp = when (cur) {
            is State.AwaitingApproval -> cur.expiresAtMs
            is State.Approved -> cur.expiresAtMs
            State.Idle -> return cur
        }
        return if (clock() >= exp) publish(State.Idle) else cur
    }

    private fun publish(s: State): State {
        _state.value = s
        return s
    }

    private fun newCode(): String {
        val sb = StringBuilder(CODE_LENGTH)
        repeat(CODE_LENGTH) { sb.append(CODE_ALPHABET[random.nextInt(CODE_ALPHABET.length)]) }
        return sb.toString()
    }

    companion object {
        const val MAX_TTL_MS = 120_000L
        const val MAX_FAILED_ATTEMPTS = 5
        const val CODE_LENGTH = 8
        // No 0/O/1/I/L so it is easy to read off a TV and type on a phone.
        private const val CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
    }
}
