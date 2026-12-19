package com.glassplayer.phone.auth

import com.glassplayer.phone.AppConfig
import com.glassplayer.phone.NotConfiguredException
import com.glassplayer.phone.SignedOutException
import com.glassplayer.tv.hub.data.TraktClient
import com.glassplayer.tv.hub.data.TraktException
import com.glassplayer.tv.hub.data.TraktTokenResponse
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONException
import java.io.IOException

/**
 * The Trakt session: device-code sign-in, sign-out and authorised calls.
 * Every token write happens under one [Mutex], because a refresh token works only once.
 */
class AuthRepository(
    private val config: AppConfig,
    private val store: TokenStore,
    private val trakt: TraktClient,
    private val now: () -> Long = System::currentTimeMillis,
    private val pause: suspend (Long) -> Unit = { delay(it) }
) {
    private val mutex = Mutex()
    private val _signedIn = MutableStateFlow(store.load() != null)
    val signedIn: StateFlow<Boolean> = _signedIn.asStateFlow()

    /** Cold flow: collecting it requests a code and polls until a terminal state. Cancel to stop. */
    fun signIn(): Flow<SignInState> = flow {
        if (!config.isConfigured) {
            emit(SignInState.Failed(SignInError.NOT_CONFIGURED))
            return@flow
        }
        emit(SignInState.Requesting)
        var error: SignInError? = null
        val code = try {
            trakt.requestDeviceCode(config.traktClientId)
        } catch (e: TraktException) {
            error = SignInError.SERVER
            null
        } catch (e: IOException) {
            error = SignInError.NO_CONNECTION
            null
        } catch (e: JSONException) {
            error = SignInError.SERVER
            null
        }
        if (code != null) {
            emit(SignInState.AwaitingUser(code.userCode, code.verificationUrl))
            val deadline = now() + code.expiresInSec * 1000L
            var intervalMs = code.intervalSec * 1000L
            while (error == null) {
                pause(intervalMs)
                if (now() >= deadline) {
                    error = SignInError.EXPIRED
                    break
                }
                try {
                    if (pollOnce(code.deviceCode)) break
                } catch (e: TraktException) {
                    when (e.httpCode ?: 0) {
                        429 -> intervalMs += SLOW_DOWN_MS
                        404 -> error = SignInError.INVALID_CODE
                        409 -> error = SignInError.ALREADY_USED
                        410 -> error = SignInError.EXPIRED
                        418 -> error = SignInError.DENIED
                        in 500..599 -> Unit // server hiccup: keep polling until the code expires
                        else -> error = SignInError.SERVER
                    }
                } catch (e: IOException) {
                    // The user is over in the browser; a dropped poll must not end the sign-in.
                } catch (e: JSONException) {
                    error = SignInError.SERVER
                }
            }
        }
        emit(error?.let { SignInState.Failed(it) } ?: SignInState.SignedIn)
    }

    // NonCancellable: an approved code cannot be polled again, so its tokens must be stored.
    private suspend fun pollOnce(deviceCode: String): Boolean = withContext(NonCancellable) {
        val response = trakt.pollDeviceToken(config.traktClientId, null, deviceCode)
        if (response != null) mutex.withLock { save(response) }
        response != null
    }

    /** Runs [block] with a valid access token; on HTTP 401 refreshes once and retries once. */
    suspend fun <T> authedCall(block: suspend (token: String) -> T): T {
        if (!config.isConfigured) throw NotConfiguredException()
        val stored = store.load() ?: signedOut()
        val token = if (stored.expiresAtMs - now() < REFRESH_AHEAD_MS) {
            refresh(stored.accessToken)
        } else {
            stored.accessToken
        }
        return try {
            block(token)
        } catch (e: TraktException) {
            if (e.httpCode != 401) throw e
            block(refresh(token))
        }
    }

    suspend fun signOut() {
        val tokens = mutex.withLock { store.load().also { forget() } } ?: return
        try {
            trakt.revoke(config.traktClientId, tokens.accessToken)
        } catch (e: IOException) {
            // Best effort: the local session is already gone.
        }
    }

    /** Returns a token newer than [staleToken]; callers that queued on the lock do not refresh again. */
    private suspend fun refresh(staleToken: String): String = mutex.withLock {
        val current = store.load() ?: signedOut()
        if (current.accessToken != staleToken) return@withLock current.accessToken
        // NonCancellable: once sent, the old refresh token is spent and the reply must be stored.
        withContext(NonCancellable) {
            val response = try {
                trakt.refreshToken(config.traktClientId, null, current.refreshToken)
            } catch (e: TraktException) {
                if (e.httpCode != 400 && e.httpCode != 401) throw e
                forget()
                signedOut()
            }
            save(response)
            response.accessToken
        }
    }

    private fun save(response: TraktTokenResponse) {
        val expiresAt = now() + response.expiresInSec * 1000L
        store.save(Tokens(response.accessToken, response.refreshToken, expiresAt))
        _signedIn.value = true
    }

    private fun forget() {
        store.clear()
        _signedIn.value = false
    }

    private fun signedOut(): Nothing {
        _signedIn.value = false
        throw SignedOutException()
    }

    private companion object {
        const val REFRESH_AHEAD_MS = 5 * 60_000L
        const val SLOW_DOWN_MS = 5_000L
    }
}
