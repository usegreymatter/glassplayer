package com.glassplayer.tv.hub.data

import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

internal class LoginSnapshot(val accessToken: String?, val refreshToken: String?, val expiresAtMs: Long) {
    val isSignedIn: Boolean get() = !accessToken.isNullOrBlank()
    override fun toString(): String = "LoginSnapshot(redacted)"
}

/**
 * What every [TraktLogin] of one owner shares: one login, one generation, one order of writes.
 * Data only, so [PROCESS] can outlive any Activity or ViewModel. Tests make their own.
 */
class TraktLoginState {
    internal val stateLock = Any()
    internal val diskLock = Any()
    internal val renewal = Mutex()

    /** Null until the first write or disconnect: until then the disk is the truth. Guarded by [stateLock]. */
    internal var snapshot: LoginSnapshot? = null

    @Volatile
    internal var generation: Long = 0L

    /** The disk is behind [snapshot]: a save or an erase did not commit. */
    @Volatile
    internal var dirty = false

    companion object {
        val PROCESS = TraktLoginState()
    }
}

/**
 * A non-secret "Trakt signed out" flag in plain preferences of its own, so a login whose erase never
 * reached disk stays signed out after a restart. [set] and [clear] commit: call them off the main thread.
 */
internal class TraktSignedOutMarker(private val prefs: SharedPreferences) {
    fun set(): Boolean = prefs.edit().putBoolean(KEY, true).commit()
    fun clear(): Boolean = prefs.edit().remove(KEY).commit()

    /** [creds] without the Trakt tokens and expiry while the flag is set; the client id and secret stay. */
    fun hide(creds: HubCredentials): HubCredentials = if (!prefs.contains(KEY)) creds else
        creds.copy(traktAccessToken = null, traktRefreshToken = null, traktTokenExpiresAtMs = 0L)

    private companion object {
        const val KEY = "trakt_signed_out"
    }
}

/**
 * The only writer of the stored Trakt tokens. Each instance brings its own disk access and shares
 * [state] with every other instance of the process.
 *
 * Memory decides, the disk follows: a disconnect blanks the snapshot at once, and every published
 * [HubCredentials] goes through [overlay], so a stale disk read can never show the old login again.
 * A write that a disconnect overtook is erased by the writer itself before it releases the disk lock.
 * [write] and [erase] return false when nothing reached disk; SharedPreferences memory changes all the
 * same, so reading back cannot tell, and the snapshot is never taken from such a read.
 *
 * Lock order: disk lock, then state lock. The state lock is never held over disk IO, so [overlay],
 * [markDisconnected] and [ifCurrent] are safe on the main thread.
 */
class TraktLogin(
    private val read: () -> HubCredentials,
    private val write: (accessToken: String, refreshToken: String, expiresAtMs: Long) -> Boolean,
    private val erase: () -> Boolean,
    private val state: TraktLoginState = TraktLoginState(),
    private val now: () -> Long = System::currentTimeMillis,
    private val markSignedOut: () -> Boolean = { true },
    private val clearSignedOut: () -> Boolean = { true }
) {
    /** Moves on every disconnect and every change of account, never on a renewal. */
    val generation: Long get() = state.generation

    /** The one renewal mutex: give it to every session that uses this login. */
    val renewal: Mutex get() = state.renewal

    fun overlay(creds: HubCredentials): HubCredentials {
        val current = synchronized(state.stateLock) { state.snapshot } ?: return creds
        return creds.copy(
            traktAccessToken = current.accessToken,
            traktRefreshToken = current.refreshToken,
            traktTokenExpiresAtMs = current.expiresAtMs
        )
    }

    fun load(): HubCredentials = overlay(read())

    /** Runs [change], a memory-only step, unless the login moved on from [generationAtStart]. */
    fun ifCurrent(generationAtStart: Long, change: () -> Unit): Boolean = synchronized(state.stateLock) {
        if (state.generation != generationAtStart) return@synchronized false
        change()
        true
    }

    fun markDisconnected() {
        synchronized(state.stateLock) {
            state.generation++
            state.snapshot = BLANK
        }
    }

    /** False when the login should be gone from disk and could not be erased. */
    fun eraseIfDisconnected(): Boolean = synchronized(state.diskLock) {
        val signedIn = synchronized(state.stateLock) { state.snapshot?.isSignedIn == true }
        signedIn || eraseNow()
    }

    /**
     * False when a disconnect (or another sign-in) happened since [generationAtStart], or the save did not
     * reach disk; nothing is kept then.
     */
    fun saveSignIn(
        generationAtStart: Long,
        accessToken: String,
        refreshToken: String,
        expiresInSec: Long
    ): Boolean = synchronized(state.diskLock) {
        if (generation != generationAtStart) return@synchronized false
        val next = LoginSnapshot(
            accessToken.trim(), refreshToken.trim(), now() + expiresInSec.coerceIn(MIN_TTL_SEC, MAX_TTL_SEC) * 1000L
        )
        // Pin what readers see now: preference memory shows the new token before the commit has succeeded.
        val before = read().let { LoginSnapshot(it.traktAccessToken, it.traktRefreshToken, it.traktTokenExpiresAtMs) }
        synchronized(state.stateLock) { if (state.snapshot == null) state.snapshot = before }
        // Only a sign-in lifts the signed-out flag, after its tokens committed; both must reach disk.
        val written = writeNow(next) && generation == generationAtStart &&
            runCatching { clearSignedOut() }.getOrDefault(false)
        val kept = synchronized(state.stateLock) {
            if (state.generation != generationAtStart) {
                false
            } else {
                // A failed save has overwritten the previous account too: that is a change of account.
                if (written || state.snapshot?.isSignedIn == true) state.generation++
                state.snapshot = if (written) next else BLANK
                written
            }
        }
        if (kept) state.dirty = false else eraseNow()
        kept
    }

    /** The store for a session on this login. [afterRefused] runs when a refusal signed this login out. */
    fun tokenStore(afterRefused: () -> Unit = {}): TraktTokenStore = object : TraktTokenStore {
        override fun load(): TraktTokens? = this@TraktLogin.load().toTraktTokens()

        // A save or a sign-out needs the owner the renewal started under.
        override fun save(tokens: TraktTokens): Unit = error("A renewed login needs its owner")

        override fun clear(): Unit = error("A refused login needs its owner")

        override fun loadOwned(): OwnedTokens? = this@TraktLogin.loadOwned()

        override fun save(tokens: TraktTokens, owner: Long) {
            saveRenewed(owner, tokens.accessToken, tokens.refreshToken, tokens.expiresAtMs)
        }

        override fun clear(owner: Long) {
            if (clearRefused(owner)) afterRefused()
        }
    }

    /** Tokens and generation of one login. The disk lock keeps a sign-in out, the state lock a disconnect. */
    private fun loadOwned(): OwnedTokens? = synchronized(state.diskLock) {
        val disk = read()
        synchronized(state.stateLock) {
            overlay(disk).toTraktTokens()?.let { OwnedTokens(it, state.generation) }
        }
    }

    /**
     * Stores a renewed token pair of the login [owner], unless that login was disconnected or replaced
     * before or during the write. A failed write keeps the pair in memory, because the old refresh token
     * is spent; [retryPending] writes it again.
     */
    private fun saveRenewed(owner: Long, accessToken: String, refreshToken: String, expiresAtMs: Long) {
        synchronized(state.diskLock) {
            if (generation == owner) {
                publishRenewed(LoginSnapshot(accessToken.trim(), refreshToken.trim(), expiresAtMs), owner)
            }
        }
    }

    /**
     * Trakt refused the renewal of the login [owner]. False, and nothing changes, when that login is gone
     * already. Runs inside the session mutex, so it must never take it again.
     */
    fun clearRefused(owner: Long): Boolean = synchronized(state.diskLock) {
        // Work of the refused login must not reach the next one.
        val current = ifCurrent(owner) { markDisconnected() }
        if (current) eraseNow()
        current
    }

    /** Tries a save or an erase that did not reach disk again. */
    suspend fun retryPending(io: CoroutineDispatcher = Dispatchers.IO) {
        if (!state.dirty) return
        withContext(io) {
            synchronized(state.diskLock) {
                val (current, generationAtStart) = synchronized(state.stateLock) { state.snapshot to state.generation }
                if (state.dirty && current != null) {
                    if (current.isSignedIn) publishRenewed(current, generationAtStart) else eraseNow()
                }
            }
        }
    }

    /**
     * Signs out on the caller's thread at once, then erases the disk without waiting for a renewal that is
     * still on the network, and once more after it. Starts undispatched and non-cancellable, so the erase
     * runs even when [scope] is cancelled right after this call. [eraseFailed] runs when the saved login
     * is still on disk.
     */
    fun disconnect(
        scope: CoroutineScope,
        session: TvTraktSession,
        showDisconnected: () -> Unit,
        refresh: () -> Unit,
        io: CoroutineDispatcher = Dispatchers.IO,
        eraseFailed: () -> Unit = {}
    ): Job {
        markDisconnected()
        showDisconnected()
        return scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val erased = withContext(NonCancellable) {
                withContext(io) { eraseIfDisconnected() }
                session.exclusive { withContext(io) { eraseIfDisconnected() } }
            }
            refresh()
            if (!erased) eraseFailed()
        }
    }

    /** Call with the disk lock held. The pair stays in memory whether or not the write commits. */
    private fun publishRenewed(next: LoginSnapshot, generationAtStart: Long) {
        val written = writeNow(next)
        val kept = synchronized(state.stateLock) {
            if (state.generation != generationAtStart) {
                false
            } else {
                state.snapshot = next
                true
            }
        }
        if (kept) state.dirty = !written else eraseNow()
    }

    private fun writeNow(next: LoginSnapshot): Boolean = runCatching {
        write(next.accessToken.orEmpty(), next.refreshToken.orEmpty(), next.expiresAtMs)
    }.getOrDefault(false)

    private fun eraseNow(): Boolean {
        runCatching { markSignedOut() } // first: the login stays hidden if the erase fails or the process dies
        val erased = runCatching { erase() }.getOrDefault(false)
        state.dirty = !erased
        return erased
    }

    private companion object {
        const val MIN_TTL_SEC = 60L
        const val MAX_TTL_SEC = 365L * 24L * 3600L
        val BLANK = LoginSnapshot(accessToken = null, refreshToken = null, expiresAtMs = 0L)
    }
}
