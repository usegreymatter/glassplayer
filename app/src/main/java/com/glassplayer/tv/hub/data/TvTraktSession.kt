package com.glassplayer.tv.hub.data

import kotlin.coroutines.cancellation.CancellationException

/** The Trakt account belongs to another profile on this TV: nothing may be sent to it. */
class TraktProfileException : Exception("Trakt belongs to another profile")

/** True only for the single adult profile the Trakt account is linked to. */
internal fun mayUseTrakt(profile: UserProfile, linkedProfileId: String = ProfileStore.DEFAULT_PROFILE_ID): Boolean =
    !profile.isKids && profile.id.isNotBlank() && profile.id == linkedProfileId

class TvTraktSession(
    private val trakt: TraktClient,
    private val loadCredentials: () -> HubCredentials,
    private val saveTokens: (accessToken: String, refreshToken: String, expiresInSec: Long) -> Unit,
    private val clearTokens: () -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    private val isAllowed: () -> Boolean = { true },
    private val loginGeneration: () -> Long = { 0L }
) : TraktCaller {
    private val store = object : TraktTokenStore {
        override fun load(): TraktTokens? {
            val creds = loadCredentials()
            val access = creds.traktAccessToken?.trim().orEmpty()
            if (access.isBlank()) return null
            return TraktTokens(
                accessToken = access,
                refreshToken = creds.traktRefreshToken?.trim().orEmpty(),
                expiresAtMs = creds.traktTokenExpiresAtMs
            )
        }

        override fun save(tokens: TraktTokens) {
            val expiresInSec = (tokens.expiresAtMs - now()) / 1000L
            saveTokens(tokens.accessToken, tokens.refreshToken, expiresInSec)
        }

        override fun clear() {
            clearTokens()
        }
    }

    private val session = TraktSession(
        trakt = trakt,
        store = store,
        clientId = { loadCredentials().traktClientId?.trim().orEmpty() },
        clientSecret = { loadCredentials().traktClientSecret },
        now = now
    )

    suspend fun <T> exclusive(block: suspend () -> T): T = session.exclusive(block)

    suspend fun <T> call(block: suspend (HubCredentials) -> T): T {
        if (!isAllowed()) throw TraktProfileException()
        val generation = loginGeneration()
        // Runs again for the retry after a 401: by then the login may be gone, or be another account.
        return session.authedCall { accessToken ->
            if (!isAllowed()) throw TraktProfileException() // the viewer may have switched profile meanwhile
            val creds = loadCredentials()
            if (loginGeneration() != generation || creds.traktAccessToken.isNullOrBlank()) throw TraktSignedOutException()
            block(creds.copy(traktAccessToken = accessToken))
        }
    }

    override suspend fun <T> authedCall(block: suspend (String) -> T): T =
        call { block(it.traktAccessToken.orEmpty()) }

    suspend fun <T> callOrNull(block: suspend (HubCredentials) -> T): T? {
        return try {
            call(block)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }
}
