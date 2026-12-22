package com.glassplayer.tv.hub.data

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The one owner of the stored Trakt login, and the only writer of its tokens.
 *
 * Memory decides, the disk follows: a disconnect blanks [snapshot] at once, and every published
 * [HubCredentials] goes through [overlay], so a stale disk read can never show the old login again.
 * A write that a disconnect overtook is erased by the writer itself before it releases [diskLock].
 *
 * Lock order: [diskLock], then [stateLock]. [stateLock] is never held over disk IO, so [overlay] and
 * [markDisconnected] are safe on the main thread.
 */
class TraktLogin(
    private val read: () -> HubCredentials,
    private val write: (accessToken: String, refreshToken: String, expiresInSec: Long) -> Unit,
    private val erase: () -> Unit
) {
    private class Snapshot(val accessToken: String?, val refreshToken: String?, val expiresAtMs: Long) {
        val isSignedIn: Boolean get() = !accessToken.isNullOrBlank()
        override fun toString(): String = "Snapshot(redacted)"
    }

    private val stateLock = Any()
    private val diskLock = Any()

    /** Null until the first write or disconnect: until then the disk is the truth. */
    private var snapshot: Snapshot? = null

    /** Moves on every disconnect and every accepted sign-in, never on a renewal. */
    @Volatile
    var generation: Long = 0L
        private set

    fun overlay(creds: HubCredentials): HubCredentials {
        val current = synchronized(stateLock) { snapshot } ?: return creds
        return creds.copy(
            traktAccessToken = current.accessToken,
            traktRefreshToken = current.refreshToken,
            traktTokenExpiresAtMs = current.expiresAtMs
        )
    }

    fun load(): HubCredentials = overlay(read())

    fun markDisconnected() {
        synchronized(stateLock) {
            generation++
            snapshot = BLANK
        }
    }

    fun eraseIfDisconnected() {
        synchronized(diskLock) {
            val signedIn = synchronized(stateLock) { snapshot?.isSignedIn == true }
            if (!signedIn) erase()
        }
    }

    /** False when a disconnect (or another sign-in) happened since [generationAtStart]; nothing is kept then. */
    fun saveSignIn(
        generationAtStart: Long,
        accessToken: String,
        refreshToken: String,
        expiresInSec: Long
    ): Boolean = synchronized(diskLock) {
        if (generation != generationAtStart) return@synchronized false
        write(accessToken, refreshToken, expiresInSec)
        publishOrErase(generationAtStart, isSignIn = true)
    }

    /** Stores a renewed token pair, unless the login was disconnected before or during the write. */
    fun saveRenewed(accessToken: String, refreshToken: String, expiresInSec: Long) {
        synchronized(diskLock) {
            val generationAtStart = synchronized(stateLock) {
                generation.takeUnless { snapshot?.isSignedIn == false }
            }
            if (generationAtStart != null) {
                write(accessToken, refreshToken, expiresInSec)
                publishOrErase(generationAtStart, isSignIn = false)
            }
        }
    }

    /** Trakt refused the renewal. Runs inside the session mutex, so it must never take it again. */
    fun clearRefused() {
        synchronized(diskLock) {
            synchronized(stateLock) { snapshot = BLANK }
            erase()
        }
    }

    /**
     * Signs out on the caller's thread at once, then erases the disk without waiting for a renewal that is
     * still on the network, and once more after it. Starts undispatched and non-cancellable, so the erase
     * runs even when [scope] is cancelled right after this call.
     */
    fun disconnect(
        scope: CoroutineScope,
        session: TvTraktSession,
        showDisconnected: () -> Unit,
        refresh: () -> Unit,
        io: CoroutineDispatcher = Dispatchers.IO
    ): Job {
        markDisconnected()
        showDisconnected()
        return scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                withContext(io) { eraseIfDisconnected() }
                session.exclusive { withContext(io) { eraseIfDisconnected() } }
            }
            refresh()
        }
    }

    /** Call with [diskLock] held, right after a write. */
    private fun publishOrErase(generationAtStart: Long, isSignIn: Boolean): Boolean {
        val stored = read().let { Snapshot(it.traktAccessToken, it.traktRefreshToken, it.traktTokenExpiresAtMs) }
        val kept = synchronized(stateLock) {
            if (generation != generationAtStart) {
                false
            } else {
                snapshot = stored
                if (isSignIn) generation++
                true
            }
        }
        if (!kept) erase()
        return kept
    }

    private companion object {
        val BLANK = Snapshot(accessToken = null, refreshToken = null, expiresAtMs = 0L)
    }
}
