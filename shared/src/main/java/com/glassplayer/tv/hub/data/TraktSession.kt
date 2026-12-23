package com.glassplayer.tv.hub.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class TraktTokens(val accessToken: String, val refreshToken: String, val expiresAtMs: Long) {
    override fun toString(): String = "TraktTokens(redacted)"
}

/** Tokens and the login they belong to, read together. A renewal of them is applied to that [owner] only. */
class OwnedTokens(val tokens: TraktTokens, val owner: Long) {
    override fun toString(): String = "OwnedTokens(redacted)"
}

interface TraktTokenStore {
    fun load(): TraktTokens?
    fun save(tokens: TraktTokens)
    fun clear()

    /** A store whose login can change under a renewal overrides these three, each in one locked step. */
    fun loadOwned(): OwnedTokens? = load()?.let { OwnedTokens(it, 0L) }

    /** Writes nothing when [owner] is no longer the login. */
    fun save(tokens: TraktTokens, owner: Long) = save(tokens)

    /** Does nothing when [owner] is no longer the login. */
    fun clear(owner: Long) = clear()
}

class TraktSignedOutException : Exception("Signed out")

/** Runs a Trakt request with a valid access token. */
interface TraktCaller { suspend fun <T> authedCall(block: suspend (String) -> T): T }

class TraktSession(
    private val trakt: TraktClient,
    private val store: TraktTokenStore,
    private val clientId: () -> String,
    private val clientSecret: () -> String? = { null },
    private val now: () -> Long = System::currentTimeMillis,
    /** Sessions that share one stored login must share this, or two of them renew it at once. */
    private val mutex: Mutex = Mutex()
) : TraktCaller {
    override suspend fun <T> authedCall(block: suspend (accessToken: String) -> T): T = fencedCall({}, block)

    /** [fence] throws once this call may no longer act. It is asked before the login is read or renewed. */
    suspend fun <T> fencedCall(fence: () -> Unit, block: suspend (accessToken: String) -> T): T {
        fence()
        val stored = store.load() ?: throw TraktSignedOutException()
        val token = if (stored.expiresAtMs - now() < REFRESH_AHEAD_MS) {
            renew(stored.accessToken, fence)
        } else {
            stored.accessToken
        }
        return try {
            block(token)
        } catch (e: TraktException) {
            if (e.httpCode != 401) throw e
            block(renew(token, fence))
        }
    }

    suspend fun <T> exclusive(block: suspend () -> T): T = mutex.withLock { block() }

    private suspend fun renew(staleToken: String, fence: () -> Unit): String = mutex.withLock {
        fence() // the wait for the mutex may have outlived the login this call started under
        withContext(NonCancellable + Dispatchers.IO) {
            val login = store.loadOwned() ?: throw TraktSignedOutException()
            val current = login.tokens
            if (current.accessToken != staleToken) return@withContext current.accessToken
            val response = try {
                trakt.refreshToken(clientId(), clientSecret(), current.refreshToken)
            } catch (e: TraktException) {
                if (e.httpCode == 400 || e.httpCode == 401) {
                    store.clear(login.owner)
                    throw TraktSignedOutException()
                }
                throw e
            }
            val expiresAtMs = now() + response.expiresInSec * 1000L
            store.save(TraktTokens(response.accessToken, response.refreshToken, expiresAtMs), login.owner)
            response.accessToken
        }
    }

    private companion object {
        const val REFRESH_AHEAD_MS = 5 * 60_000L
    }
}
