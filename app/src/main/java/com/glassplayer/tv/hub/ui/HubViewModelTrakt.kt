package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update

internal fun HubViewModel.createTraktLogin(): TraktLogin = TraktLogin(
    read = { keyStore.getCredentials() },
    write = { accessToken, refreshToken, expiresInSec ->
        keyStore.saveTraktTokens(accessToken, refreshToken, expiresInSec)
    },
    erase = { keyStore.clearTraktAuth() }
)

internal fun HubViewModel.createTraktSession(): TvTraktSession {
    val login = traktLogin
    return TvTraktSession(
        trakt = watchProgressStore.trakt,
        loadCredentials = { login.load() },
        saveTokens = { accessToken, refreshToken, expiresInSec ->
            login.saveRenewed(accessToken, refreshToken, expiresInSec)
        },
        clearTokens = {
            login.clearRefused()
            refreshCredentials()
        },
        loginGeneration = { login.generation },
        isAllowed = { mayUseTrakt(_activeProfile.value) }
    )
}

internal fun HubViewModel.startTraktDeviceAuthImpl() {
    val creds = keyStore.getCredentials()
    if (!creds.hasTraktClientCreds) {
        _settingsState.update {
            it.copy(traktStatusMessage = str(R.string.home_trakt_set_creds))
        }
        return
    }
    traktPollJob?.cancel()
    val generation = traktLogin.generation // a disconnect from here on refuses this sign-in
    traktPollJob = scope.launch {
        _settingsState.update { it.copy(isPollingTrakt = true, traktStatusMessage = str(R.string.home_trakt_requesting_code)) }
        try {
            val code = watchProgressStore.requestTraktDeviceCode(creds)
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
                            traktLogin.saveSignIn(generation, token.accessToken, token.refreshToken, token.expiresInSec)
                        }
                    }
                    if (!saved) return@launch
                    refreshCredentials()
                    _settingsState.update {
                        it.copy(
                            traktDeviceCode = null,
                            isPollingTrakt = false,
                            traktStatusMessage = str(R.string.home_trakt_connected)
                        )
                    }
                    showToast(str(R.string.home_trakt_connected))
                    return@launch
                }
            }
            _settingsState.update {
                it.copy(isPollingTrakt = false, traktStatusMessage = str(R.string.home_trakt_code_expired))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            _settingsState.update {
                it.copy(isPollingTrakt = false, traktStatusMessage = errorText(e, R.string.home_trakt_auth_failed))
            }
        }
    }
}

internal suspend fun HubViewModel.syncTraktNowImpl() {
    val gen = profileGeneration.get()
    val syncProfileId = _activeProfile.value.id // captured at call time
    try {
        val (watchlistCount, progressCount) = withContext(Dispatchers.IO) {
            val remoteWatchlist = traktSession.call { watchProgressStore.pullTraktWatchlist(it) }
            var addedWatchlist = 0
            for (item in remoteWatchlist) {
                if (!watchProgressStore.isInWatchlist(item.tmdbId, item.mediaType)) {
                    val added = watchProgressStore.addToWatchlist(
                        WatchlistItem(
                            tmdbId = item.tmdbId,
                            mediaType = item.mediaType,
                            title = item.title,
                            posterPath = item.posterPath,
                            year = item.year?.toString()
                        ),
                        syncProfileId
                    )
                    if (!added) break // profile switched mid-sync: stop writing into the wrong list
                    addedWatchlist++
                }
            }
            val remoteProgress = traktSession.call { watchProgressStore.pullTraktPlaybackProgress(it) }
            var mergedProgress = 0
            for (entry in remoteProgress) {
                val existing = watchProgressStore.getEntry(
                    entry.tmdbId,
                    entry.mediaType,
                    entry.season,
                    entry.episode
                )
                if (shouldAcceptTraktEntry(existing, entry)) {
                    if (!watchProgressStore.upsertProgress(entry, expectedProfileId = syncProfileId)) break
                    mergedProgress++
                }
            }
            addedWatchlist to mergedProgress
        }
        if (profileGeneration.get() != gen) return
        val updatedCw = withContext(Dispatchers.IO) { watchProgressStore.getContinueWatching() }
        val updatedWl = withContext(Dispatchers.IO) { watchProgressStore.getWatchlist() }
        _watchlist.value = updatedWl
        _homeState.update { it.copy(continueWatching = updatedCw) }
        showToast(str(R.string.home_trakt_synced, watchlistCount, progressCount))
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: TraktProfileException) {
        // Another profile owns the Trakt account: do not sign the owner out.
        showToast(str(R.string.home_trakt_other_profile))
    } catch (_: TraktSignedOutException) {
        // Never linked, disconnected meanwhile, or the renewal was refused.
        refreshCredentials()
        showToast(str(R.string.home_trakt_connect_first))
    } catch (e: Exception) {
        showToast(errorText(e, R.string.home_trakt_sync_failed))
    }
}

internal fun HubViewModel.disconnectTraktImpl() {
    traktPollJob?.cancel()
    traktSyncJob?.cancel()
    traktLogin.disconnect(
        scope = scope,
        session = traktSession,
        showDisconnected = {
            _settingsState.update {
                it.copy(
                    credentials = traktLogin.overlay(it.credentials),
                    traktDeviceCode = null,
                    isPollingTrakt = false,
                    traktStatusMessage = str(R.string.home_disconnected)
                )
            }
            _homeState.update { it.copy(credentials = traktLogin.overlay(it.credentials)) }
        },
        refresh = { refreshCredentials() }
    )
}
