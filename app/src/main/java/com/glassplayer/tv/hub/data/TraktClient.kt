@file:JvmName("TraktClientTv") // :shared already owns the TraktClientKt class name in this package.

package com.glassplayer.tv.hub.data

import kotlin.coroutines.cancellation.CancellationException

/*
 * TV-side overloads of [TraktClient] (which lives in :shared and takes plain strings).
 * Only the client id is required; the secret is passed through when the user set one.
 */

private fun String?.ifSet(): String? = this?.trim()?.takeIf { it.isNotEmpty() }

suspend fun TraktClient.requestDeviceCode(creds: HubCredentials): TraktDeviceCode {
    val clientId = creds.traktClientId.ifSet()
        ?: throw TraktException(null, "Trakt Client ID is not configured. Add it in TV Setup.")
    return requestDeviceCode(clientId)
}

suspend fun TraktClient.pollDeviceToken(creds: HubCredentials, deviceCode: String): TraktTokenResponse? {
    val clientId = creds.traktClientId.ifSet()
        ?: throw TraktException(null, "Trakt Client ID is not configured.")
    return pollDeviceToken(clientId, creds.traktClientSecret, deviceCode)
}

/** The TV treats any refresh failure as "no new token". */
suspend fun TraktClient.refreshTokenOrNull(
    clientId: String,
    clientSecret: String?,
    refreshToken: String
): TraktTokenResponse? = try {
    refreshToken(clientId, clientSecret, refreshToken)
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    null
}

suspend fun TraktClient.refreshToken(creds: HubCredentials): TraktTokenResponse? {
    val clientId = creds.traktClientId.ifSet() ?: return null
    val refreshToken = creds.traktRefreshToken.ifSet() ?: return null
    return refreshTokenOrNull(clientId, creds.traktClientSecret, refreshToken)
}

suspend fun TraktClient.scrobble(action: String, entry: WatchProgressEntry, creds: HubCredentials): Boolean {
    val clientId = creds.traktClientId.ifSet() ?: return false
    val accessToken = creds.traktAccessToken.ifSet() ?: return false
    return scrobble(action, entry, clientId, accessToken)
}

suspend fun TraktClient.pullPlaybackProgress(creds: HubCredentials): List<WatchProgressEntry> {
    val clientId = creds.traktClientId.ifSet() ?: return emptyList()
    val accessToken = creds.traktAccessToken.ifSet() ?: return emptyList()
    return pullPlaybackProgress(clientId, accessToken)
}

/** 0 when Trakt is not linked. Throws on a network or HTTP failure. */
suspend fun TraktClient.removePlayback(tmdbId: Int, mediaType: String, creds: HubCredentials): Int {
    val clientId = creds.traktClientId.ifSet() ?: return 0
    val accessToken = creds.traktAccessToken.ifSet() ?: return 0
    return removePlayback(clientId, accessToken, tmdbId, mediaType)
}

suspend fun TraktClient.pullWatchlist(creds: HubCredentials): List<MediaItemMeta> {
    val clientId = creds.traktClientId.ifSet() ?: return emptyList()
    val accessToken = creds.traktAccessToken.ifSet() ?: return emptyList()
    return pullWatchlist(clientId, accessToken, failOnError = true)
}
