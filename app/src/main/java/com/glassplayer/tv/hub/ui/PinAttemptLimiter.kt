package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.MonotonicClock
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder

/** Persistence seam for [PinAttemptLimiter]; holds counters/timestamps only, never a PIN or hash. */
internal interface PinLockoutStore {
    /** Stored text, or null when nothing was ever stored. Throws when the store exists but cannot be read. */
    fun load(): String?
    fun save(serialized: String)

    /** False when a lockout could not be persisted (the limiter then fails closed on load). */
    fun isWritable(): Boolean = true
}

/** File-backed store; atomic replace (write temp, then rename). */
internal class FilePinLockoutStore(private val file: File) : PinLockoutStore {
    // Unreadable content THROWS (not null): "nothing stored" and "cannot tell" must stay distinguishable.
    override fun load(): String? = if (file.isFile) file.readText() else null

    override fun isWritable(): Boolean = file.parentFile?.let { it.isDirectory && it.canWrite() } ?: false

    override fun save(serialized: String) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(serialized)
        if (!tmp.renameTo(file)) {
            file.delete()
            if (!tmp.renameTo(file)) {
                tmp.delete()
                throw java.io.IOException("could not replace ${file.name}")
            }
        }
    }
}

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
    private val maxLockMs: Long = DEFAULT_MAX_LOCK_MS,
    /** Optional persistence so a relaunch cannot reset the attempt budget / lockout. Never holds the PIN. */
    private val store: PinLockoutStore? = null,
    private val wallClock: () -> Long = System::currentTimeMillis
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
        var lockDurationMs = 0L
        var lockedAtWallMs = 0L
        var lockedAtMonoMs = 0L
    }

    private val states = HashMap<String, State>()
    private var loaded = false

    /**
     * Fail closed: when the lockout store is corrupt, unreadable or unwritable the real attempt
     * history is unknown, so EVERY profile is treated as locked for [baseLockMs] from load time
     * (never as unlocked, which would let an attacker reset the budget by damaging the file).
     */
    private var failClosed = false
    private var failClosedUntilMs = 0L

    /** Remaining lockout for [profileId] in ms, 0 when attempts are allowed. */
    @Synchronized
    fun remainingLockMs(profileId: String): Long {
        ensureLoaded()
        val s = states[profileId] ?: return failClosedLeft()
        return maxOf(remaining(s), failClosedLeft())
    }

    /** Runs [verify] unless [profileId] is locked; records the result. */
    @Synchronized
    fun attempt(profileId: String, verify: () -> Boolean): Outcome {
        ensureLoaded()
        val state = states.getOrPut(profileId) { State() }
        val left = maxOf(remaining(state), failClosedLeft())
        if (left > 0L) return Outcome(verified = false, lockedForMs = left)
        if (verify()) {
            states.remove(profileId)
            persist()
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
            state.lockDurationMs = duration
            state.lockedAtMonoMs = clock()
            state.lockedAtWallMs = wallClock()
            persist()
            return Outcome(verified = false, lockedForMs = duration)
        }
        persist()
        return Outcome(verified = false, lockedForMs = 0L)
    }

    /** Forget all state for a profile (e.g. when it is deleted). */
    @Synchronized
    fun reset(profileId: String) {
        ensureLoaded()
        states.remove(profileId)
        persist()
    }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val st = store ?: return
        val monoNow = clock()
        val wallNow = wallClock()
        val raw = try {
            if (!st.isWritable()) throw java.io.IOException("lockout store not writable")
            st.load() ?: return // nothing ever stored: a genuinely fresh install
        } catch (_: Throwable) {
            lockAllForBaseWindow(monoNow)
            return
        }
        val lines = raw.lines()
        var corrupt = lines.firstOrNull() != "v1"
        for (line in lines.drop(1)) {
            if (line.isEmpty()) continue
            val parts = line.split('\t')
            if (parts.size != 6) { corrupt = true; continue }
            val id = runCatching { URLDecoder.decode(parts[0], "UTF-8") }.getOrNull()
            val failures = parts[1].toIntOrNull()
            val lockouts = parts[2].toIntOrNull()
            val duration = parts[3].toLongOrNull()
            val atWall = parts[4].toLongOrNull()
            val atMono = parts[5].toLongOrNull()
            if (id == null || failures == null || lockouts == null || duration == null ||
                atWall == null || atMono == null ||
                failures < 0 || lockouts < 0 || duration < 0L || id.isEmpty()
            ) { corrupt = true; continue }
            val s = State()
            s.failures = failures
            s.lockouts = lockouts
            s.lockDurationMs = duration
            s.lockedAtWallMs = atWall
            s.lockedAtMonoMs = atMono
            if (duration > 0L) {
                // Fail closed: the smaller (non-negative) elapsed time wins. A rewound wall clock
                // yields 0 elapsed; a mono clock from before a reboot (negative delta) is ignored.
                val monoDelta = monoNow - atMono
                val wallDelta = wallNow - atWall
                // monoDelta < 0 => continuity unprovable (reboot): restore the FULL lock, never trust wall time alone.
                val elapsed = (if (monoDelta >= 0L) minOf(monoDelta, wallDelta) else 0L).coerceAtLeast(0L)
                val left = duration - elapsed
                if (left > 0L) {
                    s.locked = true
                    s.lockedUntil = monoNow + left
                }
            }
            states[id] = s
        }
        if (corrupt) lockAllForBaseWindow(monoNow)
    }

    private fun lockAllForBaseWindow(monoNow: Long) {
        failClosed = true
        failClosedUntilMs = monoNow + baseLockMs
    }

    private fun failClosedLeft(): Long =
        if (failClosed) (failClosedUntilMs - clock()).coerceAtLeast(0L) else 0L

    private fun persist() {
        val st = store ?: return
        val sb = StringBuilder("v1\n")
        for ((id, s) in states) {
            if (s.failures == 0 && s.lockouts == 0 && s.lockDurationMs == 0L) continue
            sb.append(URLEncoder.encode(id, "UTF-8")).append('\t')
                .append(s.failures).append('\t')
                .append(s.lockouts).append('\t')
                .append(s.lockDurationMs).append('\t')
                .append(s.lockedAtWallMs).append('\t')
                .append(s.lockedAtMonoMs).append('\n')
        }
        runCatching { st.save(sb.toString()) }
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

        private val shared = HashMap<String, PinAttemptLimiter>()

        /** The one limiter of this process for a lockout file: the Hub and the external gate share its budget. */
        @Synchronized
        fun forFilesDir(filesDir: File): PinAttemptLimiter {
            val file = File(filesDir, "pin_lockout.v1")
            return shared.getOrPut(file.canonicalPath) { PinAttemptLimiter(store = FilePinLockoutStore(file)) }
        }

        /** "Try again in N s" (rounded up; minutes once above 90 s). */
        fun message(remainingMs: Long): String {
            val secs = ((remainingMs + 999L) / 1000L).coerceAtLeast(1L)
            return if (secs > 90L) "Too many attempts. Try again in ${(secs + 59L) / 60L} min"
            else "Too many attempts. Try again in $secs s"
        }
    }
}
