package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update

internal const val TRAKT_RESUME_COOLDOWN_MS = 30_000L

/**
 * One foreground-resume Trakt sync at a time, at most once per [cooldownMs].
 * Pure, clock-injectable and thread-safe so the policy can be tested without a ViewModel.
 */
internal class TraktResumeSyncThrottle(
    private val cooldownMs: Long = TRAKT_RESUME_COOLDOWN_MS,
    private val nowMs: () -> Long = { android.os.SystemClock.elapsedRealtime() }
) {
    private val lock = Any()
    private var inFlightToken: Long? = null
    private var lastCompletedOrStartedMs: Long? = null
    private var nextToken = 0L

    /** False while a resume sync is in flight or its cooldown has not elapsed. */
    fun tryAcquire(): Boolean = tryAcquireLease() != null

    /** Atomically starts a sync and returns its lease token, or null when throttled. */
    internal fun tryAcquireLease(): Long? = synchronized(lock) {
        if (inFlightToken != null) return@synchronized null
        val last = lastCompletedOrStartedMs
        if (last != null && nowMs() - last < cooldownMs) return@synchronized null
        val token = ++nextToken
        inFlightToken = token
        token
    }

    /**
     * Ends the current sync and starts the cooldown, whether it succeeded or failed.
     * [succeeded] is informational: rapid retries after network errors respect the cooldown too.
     */
    @Suppress("UNUSED_PARAMETER")
    fun release(succeeded: Boolean) {
        synchronized(lock) {
            if (inFlightToken == null) return
            inFlightToken = null
            lastCompletedOrStartedMs = nowMs()
        }
    }

    /** A late release from a cancelled or reset sync is ignored. */
    @Suppress("UNUSED_PARAMETER")
    internal fun release(token: Long, succeeded: Boolean) {
        synchronized(lock) {
            if (inFlightToken != token) return
            inFlightToken = null
            lastCompletedOrStartedMs = nowMs()
        }
    }

    /** Clears in-flight and cooldown state so the next sync can start at once. */
    fun reset() {
        synchronized(lock) {
            inFlightToken = null
            lastCompletedOrStartedMs = null
        }
    }

    companion object {
        const val TRAKT_RESUME_COOLDOWN_MS = 30_000L
    }
}

private val resumeSyncThrottles = java.util.WeakHashMap<HubViewModel, TraktResumeSyncThrottle>()

internal fun HubViewModel.resumeSyncThrottle(): TraktResumeSyncThrottle =
    synchronized(resumeSyncThrottles) {
        resumeSyncThrottles.getOrPut(this) { TraktResumeSyncThrottle() }
    }

private fun HubViewModel.resetResumeSyncThrottle() {
    synchronized(resumeSyncThrottles) { resumeSyncThrottles[this] }?.reset()
}

internal fun HubViewModel.createTraktLogin(): TraktLogin = TraktLogin(
    read = { keyStore.getCredentials() },
    write = { accessToken, refreshToken, expiresAtMs ->
        keyStore.saveTraktTokens(accessToken, refreshToken, expiresAtMs)
    },
    erase = { keyStore.clearTraktAuth() },
    state = TraktLoginState.PROCESS, // one login owner for every HubViewModel of the process
    markSignedOut = { keyStore.traktSignedOut.set() },
    clearSignedOut = { keyStore.traktSignedOut.clear() }
)

internal fun HubViewModel.createTraktSession(): TvTraktSession {
    val login = traktLogin
    return TvTraktSession(
        trakt = watchProgressStore.trakt,
        loadCredentials = { login.load() },
        store = login.tokenStore { refreshCredentials() },
        loginGeneration = { login.generation },
        renewal = login.renewal,
        retryStore = { login.retryPending() },
        isAllowed = { mayUseTrakt(_activeProfile.value) }
    )
}

internal fun HubViewModel.createWatchlistSync(): TvWatchlistSync = TvWatchlistSync(
    store = watchProgressStore,
    dir = java.io.File(appContext.filesDir, "trakt_sync"),
    trakt = watchProgressStore.trakt,
    session = traktSession,
    loginGeneration = { traktLogin.generation },
    ifLogin = { login, change -> traktLogin.ifCurrent(login, change) },
    clientId = { traktLogin.load().traktClientId?.trim().orEmpty() }
)

/** [login] is the login generation at the time the sync was asked for. */
internal suspend fun HubViewModel.syncWatchlist(login: Long): Int? {
    val gen = profileGeneration.get()
    val count = withContext(Dispatchers.IO) { watchlistSync.run(login) } ?: return null
    if (count > 0) {
        val updated = withContext(Dispatchers.IO) { watchProgressStore.getWatchlist() }
        withContext(Dispatchers.Main.immediate) {
            if (profileGeneration.get() != gen || traktLogin.generation != login) return@withContext
            _watchlist.value = updated
            refreshDetailWatchlistAndProgress()
        }
    }
    return count
}

internal fun HubViewModel.startTraktDeviceAuthImpl() {
    val attempt = admitDeviceSetting() ?: return
    traktPollJob?.cancel()
    // The cancelled attempt's code goes with it: the new attempt may be dropped before it writes anything.
    if (_settingsState.value.isPollingTrakt) {
        _settingsState.update { it.copy(isPollingTrakt = false, traktDeviceCode = null, traktStatusMessage = null) }
    }
    val generation = traktLogin.generation // a disconnect from here on refuses this sign-in
    val stamp = viewerStamp()
    // The sign-in itself is device work and finishes; what it says is only for the viewer who started it.
    fun message(res: Int): String? = if (stamp.isCurrent()) str(res) else null
    traktPollJob = scope.launch {
        val creds = readWhileHere { keyStore.getCredentials() } ?: return@launch
        if (!creds.hasTraktClientCreds) {
            _settingsState.update {
                it.copy(isPollingTrakt = false, traktDeviceCode = null, traktStatusMessage = message(R.string.home_trakt_set_creds))
            }
            return@launch
        }
        _settingsState.update { it.copy(isPollingTrakt = true, traktStatusMessage = str(R.string.home_trakt_requesting_code)) }
        try {
            val code = watchProgressStore.requestTraktDeviceCode(creds)
            if (!stamp.isCurrent()) { // nobody saw this code, so nobody can enter it
                _settingsState.update { it.copy(isPollingTrakt = false, traktStatusMessage = null) }
                return@launch
            }
            _settingsState.update {
                it.copy(
                    traktDeviceCode = code,
                    traktStatusMessage = str(R.string.home_auth_scan_qr, code.verificationUrl, code.userCode)
                )
            }
            val deadline = System.currentTimeMillis() + (code.expiresInSec * 1000L)
            while (isActive && System.currentTimeMillis() < deadline) {
                delay(code.intervalSec * 1000L)
                val token = try {
                    watchProgressStore.pollTraktDeviceToken(creds, code.deviceCode)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    null
                }
                if (token != null) {
                    val saved = withContext(Dispatchers.IO) {
                        traktSession.exclusive {
                            ensureActive()
                            // Asked here, after the wait for the session: Kids may have come in during a renewal.
                            attempt.commit {
                                watchlistSync.newSignIn {
                                    traktLogin.saveSignIn(generation, token.accessToken, token.refreshToken, token.expiresInSec)
                                }
                            }
                        }
                    }
                    if (saved == null) { // refused: nothing was saved and the sync state was not reset
                        _settingsState.update {
                            it.copy(traktDeviceCode = null, isPollingTrakt = false, traktStatusMessage = null)
                        }
                        return@launch
                    }
                    if (!saved) { // a disconnect cancels this job before this line, so the save itself failed
                        refreshCredentials()
                        _settingsState.update {
                            it.copy(traktDeviceCode = null, isPollingTrakt = false, traktStatusMessage = message(R.string.home_trakt_auth_failed))
                        }
                        return@launch
                    }
                    refreshCredentials()
                    _settingsState.update {
                        it.copy(
                            traktDeviceCode = null,
                            isPollingTrakt = false,
                            traktStatusMessage = message(R.string.home_trakt_connected)
                        )
                    }
                    showToastFor(stamp, str(R.string.home_trakt_connected))
                    return@launch
                }
            }
            _settingsState.update {
                it.copy(isPollingTrakt = false, traktStatusMessage = message(R.string.home_trakt_code_expired))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            _settingsState.update {
                it.copy(isPollingTrakt = false, traktStatusMessage = errorText(e, R.string.home_trakt_auth_failed).takeIf { stamp.isCurrent() })
            }
        }
    }
}

/** Silent background refresh when the app returns to foreground; throttled to one sync per cooldown. */
internal fun HubViewModel.onAppResumedTraktSync() {
    if (!mayUseTrakt(_activeProfile.value)) return
    if (!traktLogin.overlay(_settingsState.value.credentials).hasTraktAuth) return
    val throttle = resumeSyncThrottle()
    val lease = throttle.tryAcquireLease() ?: return
    val login = traktLogin.generation
    val gen = profileGeneration.get()
    val syncProfileId = _activeProfile.value.id
    scope.launch(traktSyncs + Dispatchers.IO) {
        var succeeded = false
        try {
            val remoteProgress = traktSession.call(login) { watchProgressStore.pullTraktPlaybackProgress(it) }
            for (entry in remoteProgress) {
                if (profileGeneration.get() != gen || traktLogin.generation != login) break
                val existing = watchProgressStore.getEntry(entry.tmdbId, entry.mediaType, entry.season, entry.episode)
                if (shouldAcceptTraktEntry(existing, entry)) {
                    val written = watchProgressStore.upsertProgress(entry, syncProfileId) { put ->
                        traktLogin.ifCurrent(login) { ensureActive(); put() }
                    }
                    if (!written) break
                }
            }
            if (profileGeneration.get() != gen || traktLogin.generation != login) return@launch
            val updatedCw = watchProgressStore.getContinueWatching()
            withContext(Dispatchers.Main.immediate) {
                if (profileGeneration.get() != gen || traktLogin.generation != login) return@withContext
                _homeState.update { it.copy(continueWatching = updatedCw) }
                refreshDetailWatchlistAndProgress()
            }
            if (profileGeneration.get() != gen || traktLogin.generation != login) return@launch
            syncWatchlist(login)
            succeeded = true
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: TraktSignedOutException) {
            refreshCredentials()
        } catch (_: TraktProfileException) {
            // Silent foreground refresh: another profile owns the account.
        } catch (_: Exception) {
            // Silent foreground refresh: errors wait for the next explicit sync or resume.
        } finally {
            throttle.release(lease, succeeded)
        }
    }
}

/**
 * Runs a sync the viewer asked for as a ViewModel job that Disconnect can cancel.
 * The job also ends with its caller (Settings left), so it cannot write progress back later.
 */
internal suspend fun HubViewModel.trackTraktSync(block: suspend () -> Unit) {
    val job = scope.launch(traktSyncs) { block() }
    try {
        job.join()
    } finally {
        job.cancel() // no effect on a finished job
    }
}

internal suspend fun HubViewModel.syncTraktNowImpl() {
    val login = traktLogin.generation // after a disconnect this sync writes nothing and says nothing
    val gen = profileGeneration.get()
    val stamp = viewerStamp() // the sync may finish for the device; only its viewer hears about it
    val syncProfileId = _activeProfile.value.id // captured at call time
    try {
        val progressCount = withContext(Dispatchers.IO) {
            val remoteProgress = traktSession.call(login) { watchProgressStore.pullTraktPlaybackProgress(it) }
            var mergedProgress = 0
            for (entry in remoteProgress) {
                val existing = watchProgressStore.getEntry(
                    entry.tmdbId,
                    entry.mediaType,
                    entry.season,
                    entry.episode
                )
                if (shouldAcceptTraktEntry(existing, entry)) {
                    // Activity is asked at the write itself: the caller may leave while this waits for a lock.
                    val written = watchProgressStore.upsertProgress(entry, syncProfileId) { put ->
                        traktLogin.ifCurrent(login) { ensureActive(); put() }
                    }
                    if (!written) break
                    mergedProgress++
                }
            }
            mergedProgress
        }
        if (profileGeneration.get() != gen) return
        val updatedCw = withContext(Dispatchers.IO) { watchProgressStore.getContinueWatching() }
        withContext(Dispatchers.Main.immediate) {
            // Asked again here: the viewer or the login may have changed during the read.
            if (profileGeneration.get() != gen || traktLogin.generation != login) return@withContext
            _homeState.update { it.copy(continueWatching = updatedCw) }
            refreshDetailWatchlistAndProgress()
        }
        if (profileGeneration.get() != gen) return
        val watchlistCount = syncWatchlist(login) ?: throw java.io.IOException("Watchlist sync failed")
        if (traktLogin.generation != login || !stamp.isCurrent()) return
        showToastFor(stamp, str(R.string.home_trakt_synced, watchlistCount, progressCount))
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: TraktProfileException) {
        // Another profile owns the Trakt account: do not sign the owner out.
        if (traktLogin.generation == login) showToastFor(stamp, str(R.string.home_trakt_other_profile))
    } catch (_: TraktSignedOutException) {
        // Never linked, disconnected meanwhile, or the renewal was refused.
        refreshCredentials()
        // A refused renewal moves the generation too. Disconnect cancels this job, so it never gets here.
        val signedOut = !traktLogin.overlay(_settingsState.value.credentials).hasTraktAuth
        if (traktLogin.generation == login || signedOut) showToastFor(stamp, str(R.string.home_trakt_connect_first))
    } catch (e: Exception) {
        // Disconnected or another account meanwhile: a failure of the old login is not news.
        if (traktLogin.generation == login) showToastFor(stamp, errorText(e, R.string.home_trakt_sync_failed))
    }
}

internal fun HubViewModel.disconnectTraktImpl() {
    admitDeviceSetting() ?: return
    traktPollJob?.cancel()
    traktSyncJob?.cancel()
    traktSyncs.cancelChildren() // Sync now, and the sync after a Watchlist tap
    resetResumeSyncThrottle()
    val stamp = viewerStamp()
    traktLogin.disconnect(
        scope = scope,
        session = traktSession,
        showDisconnected = {
            _settingsState.update {
                it.copy(
                    credentials = traktLogin.overlay(it.credentials),
                    traktDeviceCode = null,
                    isPollingTrakt = false,
                    traktStatusMessage = if (stamp.isCurrent()) str(R.string.home_disconnected) else null
                )
            }
            _homeState.update { it.copy(credentials = traktLogin.overlay(it.credentials)) }
        },
        refresh = { refreshCredentials() },
        eraseFailed = {
            if (stamp.isCurrent()) _settingsState.update { it.copy(traktStatusMessage = str(R.string.home_trakt_erase_failed)) }
            showToastFor(stamp, str(R.string.home_trakt_erase_failed))
        }
    )
}
