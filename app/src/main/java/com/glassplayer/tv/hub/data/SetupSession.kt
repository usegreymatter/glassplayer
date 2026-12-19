package com.glassplayer.tv.hub.data

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom

/** Optional capability of a [CredentialStore]: one encrypted slot for the phone setup session. */
interface SetupSessionStore {
    fun getSetupSession(): String?
    fun setSetupSession(value: String?)
}

/**
 * LAN phone-setup link token: single use, short lived, and it SURVIVES app restarts.
 *
 * Invariant: one token authorises at most one successful setup submit ([consume]) and lives at most
 * [ttlMs] from the moment it was minted. Reading with it never extends it, so a copied link or cookie
 * cannot be kept alive.
 *
 * The token and its wall-clock expiry live in the secure store (`token|expiryWallMs`). [clock] is the
 * server's monotonic clock (drives in-process expiry); [wallClock] is used only to carry the remaining
 * TTL across a restart, because a monotonic clock does not survive one.
 */
internal class SetupSession(
    private val store: CredentialStore,
    private val clock: () -> Long,
    private val ttlMs: Long,
    private val wallClock: () -> Long = System::currentTimeMillis
) {
    private val slot: SetupSessionStore? = store as? SetupSessionStore

    @Volatile
    var token: String = ""
        private set

    @Volatile
    private var expiresAtMs: Long = 0L

    init {
        val restored = slot?.getSetupSession()?.let(::parse)
        val remaining = restored?.let { it.second - wallClock() } ?: 0L
        if (restored != null && remaining > 0L) {
            token = restored.first
            expiresAtMs = clock() + remaining.coerceAtMost(ttlMs)
        } else {
            mint()
        }
    }

    /** Rotates when the TTL has lapsed, so a freshly shown QR is always valid. */
    @Synchronized
    fun rotateIfExpired() {
        if (clock() > expiresAtMs) mint()
    }

    /** Explicit "Reset phone link": always a new token; every open phone page must re-scan. */
    @Synchronized
    fun reset() = mint()

    /** A setup submit succeeded: this token, and the cookie carrying it, die now. */
    @Synchronized
    fun consume() = mint()

    /** True for the current, unexpired token. Constant-time compare; never extends the expiry. */
    @Synchronized
    fun matches(candidate: String?): Boolean {
        if (candidate.isNullOrEmpty() || clock() > expiresAtMs) return false
        return MessageDigest.isEqual(
            candidate.toByteArray(StandardCharsets.UTF_8),
            token.toByteArray(StandardCharsets.UTF_8)
        )
    }

    private fun mint() {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        token = bytes.joinToString("") { "%02x".format(it) }
        expiresAtMs = clock() + ttlMs
        val wallExpiry = wallClock() + ttlMs
        runCatching { slot?.setSetupSession("$token|$wallExpiry") }
    }

    private fun parse(raw: String): Pair<String, Long>? {
        val t = raw.substringBefore('|', "")
        val e = raw.substringAfter('|', "").toLongOrNull()
        return if (t.length == 32 && e != null) t to e else null
    }
}
