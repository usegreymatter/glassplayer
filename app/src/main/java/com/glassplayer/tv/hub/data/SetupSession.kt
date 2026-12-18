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
 * LAN phone-setup session token with a sliding idle TTL that SURVIVES app restarts.
 *
 * Root cause this replaces: the token was a plain in-memory field created in the
 * [LanConfigServer] constructor, so every restart of the app (new server instance) minted a new
 * token and the phone page that was already open got 403 on its next /save.
 *
 * The token and its wall-clock expiry live in the secure store (`token|expiryWallMs`). It rotates
 * only on [reset] (explicit "Reset phone link") or once the idle TTL has lapsed. [clock] is the
 * server's monotonic clock (drives in-process expiry); [wallClock] is used only to carry the
 * remaining TTL across a restart, because a monotonic clock does not survive one.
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
    private var persistedWallExpiry: Long = 0L

    init {
        val restored = slot?.getSetupSession()?.let(::parse)
        val remaining = restored?.let { it.second - wallClock() } ?: 0L
        if (restored != null && remaining > 0L) {
            token = restored.first
            expiresAtMs = clock() + remaining.coerceAtMost(ttlMs)
            persistedWallExpiry = restored.second
        } else {
            mint()
        }
    }

    /** Rotates when the idle TTL has lapsed, so a freshly shown QR is always valid. */
    @Synchronized
    fun rotateIfExpired() {
        if (clock() > expiresAtMs) mint()
    }

    /** Explicit "Reset phone link": always a new token; every open phone page must re-scan. */
    @Synchronized
    fun reset() = mint()

    /** True for the current, unexpired token; a match slides the expiry (and persists it, throttled). */
    @Synchronized
    fun matches(candidate: String?): Boolean {
        if (candidate.isNullOrEmpty()) return false
        val now = clock()
        if (now > expiresAtMs) return false
        val ok = MessageDigest.isEqual(
            candidate.toByteArray(StandardCharsets.UTF_8),
            token.toByteArray(StandardCharsets.UTF_8)
        )
        if (ok) {
            expiresAtMs = now + ttlMs
            val wallExpiry = wallClock() + ttlMs
            if (wallExpiry - persistedWallExpiry >= PERSIST_STEP_MS) persist(wallExpiry)
        }
        return ok
    }

    private fun mint() {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        token = bytes.joinToString("") { "%02x".format(it) }
        expiresAtMs = clock() + ttlMs
        persist(wallClock() + ttlMs)
    }

    private fun persist(wallExpiry: Long) {
        persistedWallExpiry = wallExpiry
        runCatching { slot?.setSetupSession("$token|$wallExpiry") }
    }

    private fun parse(raw: String): Pair<String, Long>? {
        val t = raw.substringBefore('|', "")
        val e = raw.substringAfter('|', "").toLongOrNull()
        return if (t.length == 32 && e != null) t to e else null
    }

    private companion object {
        const val PERSIST_STEP_MS = 60_000L
    }
}
