package com.glassplayer.tv.hub.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class TraktTokens(val accessToken: String, val refreshToken: String, val expiresAtMs: Long) {
    override fun toString(): String = "TraktTokens(redacted)"
}

interface TraktTokenStore {
    fun load(): TraktTokens?
    fun save(tokens: TraktTokens)
    fun clear()
}

class TraktSignedOutException : Exception("Signed out")

/** Runs a Trakt request with a valid access token. */
interface TraktCaller { suspend fun <T> authedCall(block: suspend (String) -> T): T }

class TraktSession(
    private val trakt: TraktClient,
    private val store: TraktTokenStore,
    private val clientId: () -> String,
    private val clientSecret: () -> String? = { null },
    private val now: () -> Long = System::currentTimeMillis
) : TraktCaller {
    private val mutex = Mutex()

    override suspend fun <T> authedCall(block: suspend (accessToken: String) -> T): T {
        val stored = store.load() ?: throw TraktSignedOutException()
        val token = if (stored.expiresAtMs - now() < REFRESH_AHEAD_MS) {
            renew(stored.accessToken)
        } else {
            stored.accessToken
        }
        return try {
            block(token)
        } catch (e: TraktException) {
            if (e.httpCode != 401) throw e
            block(renew(token))
        }
    }

    suspend fun <T> exclusive(block: suspend () -> T): T = mutex.withLock { block() }

    private suspend fun renew(staleToken: String): String = mutex.withLock {
        val current = store.load() ?: throw TraktSignedOutException()
        if (current.accessToken != staleToken) return@withLock current.accessToken
        withContext(NonCancellable + Dispatchers.IO) {
            val response = try {
                trakt.refreshToken(clientId(), clientSecret(), current.refreshToken)
            } catch (e: TraktException) {
                if (e.httpCode == 400 || e.httpCode == 401) {
                    store.clear()
                    throw TraktSignedOutException()
                }
                throw e
            }
            val expiresAtMs = now() + response.expiresInSec * 1000L
            store.save(TraktTokens(response.accessToken, response.refreshToken, expiresAtMs))
            response.accessToken
        }
    }

    private companion object {
        const val REFRESH_AHEAD_MS = 5 * 60_000L
    }
}
