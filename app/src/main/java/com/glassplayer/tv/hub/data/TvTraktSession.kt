package com.glassplayer.tv.hub.data

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.sync.Mutex

/** The Trakt account belongs to another profile on this TV: nothing may be sent to it. */
class TraktProfileException : Exception("Trakt belongs to another profile")

/** True only for the single adult profile the Trakt account is linked to. */
internal fun mayUseTrakt(profile: UserProfile, linkedProfileId: String = ProfileStore.DEFAULT_PROFILE_ID): Boolean =
    !profile.isKids && profile.id.isNotBlank() && profile.id == linkedProfileId

internal fun HubCredentials.toTraktTokens(): TraktTokens? {
    val access = traktAccessToken?.trim().orEmpty()
    if (access.isBlank()) return null
    return TraktTokens(
        accessToken = access,
        refreshToken = traktRefreshToken?.trim().orEmpty(),
        expiresAtMs = traktTokenExpiresAtMs
    )
}

/** For a login that nothing else can change while it is renewed. The app uses [TraktLogin.tokenStore]. */
private fun plainTokenStore(
    loadCredentials: () -> HubCredentials,
    saveTokens: (accessToken: String, refreshToken: String, expiresAtMs: Long) -> Unit,
    clearTokens: () -> Unit
): TraktTokenStore = object : TraktTokenStore {
    override fun load(): TraktTokens? = loadCredentials().toTraktTokens()

    override fun save(tokens: TraktTokens) {
        saveTokens(tokens.accessToken, tokens.refreshToken, tokens.expiresAtMs)
    }

    override fun clear() {
        clearTokens()
    }
}

class TvTraktSession(
    private val trakt: TraktClient,
    private val loadCredentials: () -> HubCredentials,
    store: TraktTokenStore,
    private val now: () -> Long = System::currentTimeMillis,
    private val isAllowed: () -> Boolean = { true },
    private val loginGeneration: () -> Long = { 0L },
    renewal: Mutex = Mutex(),
    private val retryStore: suspend () -> Unit = {}
) : TraktCaller {
    constructor(
        trakt: TraktClient,
        loadCredentials: () -> HubCredentials,
        saveTokens: (accessToken: String, refreshToken: String, expiresAtMs: Long) -> Unit,
        clearTokens: () -> Unit,
        now: () -> Long = System::currentTimeMillis,
        isAllowed: () -> Boolean = { true },
        loginGeneration: () -> Long = { 0L },
        renewal: Mutex = Mutex(),
        retryStore: suspend () -> Unit = {}
    ) : this(
        trakt, loadCredentials, plainTokenStore(loadCredentials, saveTokens, clearTokens),
        now, isAllowed, loginGeneration, renewal, retryStore
    )

    private val session = TraktSession(
        trakt = trakt,
        store = store,
        clientId = { loadCredentials().traktClientId?.trim().orEmpty() },
        clientSecret = { loadCredentials().traktClientSecret },
        now = now,
        mutex = renewal
    )

    suspend fun <T> exclusive(block: suspend () -> T): T = session.exclusive(block)

    /** [generation] is the login the work belongs to: queued work passes the one it was submitted under. */
    suspend fun <T> call(generation: Long = loginGeneration(), block: suspend (HubCredentials) -> T): T {
        retryStore()
        // Asked before a renewal and again for the retry after a 401: by then the viewer may have switched
        // profile, or the login may be gone or belong to another account.
        val fence: () -> Unit = {
            if (!isAllowed()) throw TraktProfileException()
            if (loginGeneration() != generation) throw TraktSignedOutException()
        }
        return session.fencedCall(fence) { accessToken ->
            fence()
            val creds = loadCredentials()
            fence() // the read may have outlived the login, or the profile
            if (creds.traktAccessToken.isNullOrBlank()) throw TraktSignedOutException()
            block(creds.copy(traktAccessToken = accessToken))
        }
    }

    override suspend fun <T> authedCall(block: suspend (String) -> T): T =
        call { block(it.traktAccessToken.orEmpty()) }

    suspend fun <T> callOrNull(generation: Long = loginGeneration(), block: suspend (HubCredentials) -> T): T? {
        return try {
            call(generation, block)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }
}
