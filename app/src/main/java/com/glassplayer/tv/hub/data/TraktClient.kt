package com.glassplayer.tv.hub.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class TraktDeviceCode(
    val deviceCode: String,
    val userCode: String,
    val verificationUrl: String,
    val expiresInSec: Int,
    val intervalSec: Int
)

data class TraktTokenResponse(
    val accessToken: String,
    val refreshToken: String,
    val expiresInSec: Long
)

/** A Trakt failure. [httpCode] is null when the client credentials are not set. The message is for logs. */
class TraktException(val httpCode: Int?, message: String) : IOException(message)

/**
 * Standalone Trakt API v2 client for OAuth2 Device Flow, token refresh,
 * playback scrobbling (`start`, `pause`, `stop`), and playback progress sync.
 */
class TraktClient(
    httpClient: OkHttpClient? = null,
    private val baseUrl: String = TRAKT_BASE
) {
    private val client: OkHttpClient by lazy {
        (httpClient ?: HubHttpClient.shared)
            .newBuilder()
            .cache(null)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    suspend fun requestDeviceCode(creds: HubCredentials): TraktDeviceCode {
        val clientId = creds.traktClientId?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw TraktException(null, "Trakt Client ID is not configured. Add it in TV Setup.")
        return requestDeviceCode(clientId)
    }

    suspend fun pollDeviceToken(
        creds: HubCredentials,
        deviceCode: String
    ): TraktTokenResponse? {
        val clientId = creds.traktClientId?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw TraktException(null, "Trakt Client ID is not configured.")
        val clientSecret = creds.traktClientSecret?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw TraktException(null, "Trakt Client Secret is not configured.")
        return pollDeviceToken(clientId, clientSecret, deviceCode)
    }

    suspend fun refreshToken(creds: HubCredentials): TraktTokenResponse? {
        val clientId = creds.traktClientId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val clientSecret = creds.traktClientSecret?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val refreshToken = creds.traktRefreshToken?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return refreshToken(clientId, clientSecret, refreshToken)
    }

    suspend fun scrobble(
        action: String,
        entry: WatchProgressEntry,
        creds: HubCredentials
    ): Boolean {
        val clientId = creds.traktClientId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val accessToken = creds.traktAccessToken?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return scrobble(action, entry, clientId, accessToken)
    }

    suspend fun pullPlaybackProgress(creds: HubCredentials): List<WatchProgressEntry> {
        val clientId = creds.traktClientId?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyList()
        val accessToken = creds.traktAccessToken?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyList()
        return pullPlaybackProgress(clientId, accessToken)
    }

    suspend fun pullWatchlist(creds: HubCredentials): List<MediaItemMeta> {
        val clientId = creds.traktClientId?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyList()
        val accessToken = creds.traktAccessToken?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyList()
        return pullWatchlist(clientId, accessToken)
    }

    suspend fun requestDeviceCode(clientId: String): TraktDeviceCode = withContext(Dispatchers.IO) {
        val payload = JSONObject().put("client_id", clientId.trim()).toString()
        val resp = traktRequest("POST", "$baseUrl/oauth/device/code", clientId, null, payload)
        val json = JSONObject(resp)
        TraktDeviceCode(
            deviceCode = json.getString("device_code"),
            userCode = json.getString("user_code"),
            verificationUrl = json.optString("verification_url", "https://trakt.tv/activate"),
            expiresInSec = json.optInt("expires_in", 600),
            intervalSec = json.optInt("interval", 5).coerceAtLeast(3)
        )
    }

    suspend fun pollDeviceToken(
        clientId: String,
        clientSecret: String,
        deviceCode: String
    ): TraktTokenResponse? = withContext(Dispatchers.IO) {
        val payload = JSONObject()
            .put("code", deviceCode)
            .put("client_id", clientId.trim())
            .put("client_secret", clientSecret.trim())
            .toString()
        val request = buildTraktRequest("POST", "$baseUrl/oauth/device/token", clientId, null, payload)
        client.newCall(request).execute().use { resp ->
            val code = resp.code
            if (code == 400) return@withContext null // pending authorization
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw TraktException(code, "Trakt device token HTTP $code: ${body.take(180)}")
            }
            val json = JSONObject(body)
            TraktTokenResponse(
                accessToken = json.getString("access_token"),
                refreshToken = json.getString("refresh_token"),
                expiresInSec = json.optLong("expires_in", 7776000L)
            )
        }
    }

    suspend fun refreshToken(
        clientId: String,
        clientSecret: String,
        refreshToken: String
    ): TraktTokenResponse? = withContext(Dispatchers.IO) {
        val payload = JSONObject()
            .put("refresh_token", refreshToken)
            .put("client_id", clientId.trim())
            .put("client_secret", clientSecret.trim())
            .put("redirect_uri", "urn:ietf:wg:oauth:2.0:oob")
            .put("grant_type", "refresh_token")
            .toString()
        runCatching {
            val body = traktRequest("POST", "$baseUrl/oauth/token", clientId, null, payload)
            val json = JSONObject(body)
            TraktTokenResponse(
                accessToken = json.getString("access_token"),
                refreshToken = json.optString("refresh_token", refreshToken),
                expiresInSec = json.optLong("expires_in", 7776000L)
            )
        }.getOrNull()
    }

    /**
     * Scrobbles playback state (`start`, `pause`, or `stop`) to Trakt.
     */
    suspend fun scrobble(
        action: String,
        entry: WatchProgressEntry,
        clientId: String,
        accessToken: String
    ): Boolean = withContext(Dispatchers.IO) {
        val safeAction = when (action.lowercase()) {
            "start", "pause", "stop" -> action.lowercase()
            else -> "pause"
        }
        val ids = JSONObject().apply {
            if (entry.tmdbId > 0) put("tmdb", entry.tmdbId)
            if (!entry.imdbId.isNullOrBlank()) put("imdb", entry.imdbId)
        }
        val body = JSONObject().apply {
            put("progress", entry.progressPercent.toDouble())
            if (entry.mediaType.equals("tv", ignoreCase = true) && entry.season != null && entry.episode != null) {
                put("show", JSONObject().put("ids", ids))
                put(
                    "episode",
                    JSONObject()
                        .put("season", entry.season)
                        .put("number", entry.episode)
                )
            } else {
                put("movie", JSONObject().put("ids", ids))
            }
        }
        runCatching {
            traktRequest("POST", "$baseUrl/scrobble/$safeAction", clientId, accessToken, body.toString())
            true
        }.getOrDefault(false)
    }

    suspend fun pullPlaybackProgress(
        clientId: String,
        accessToken: String
    ): List<WatchProgressEntry> = withContext(Dispatchers.IO) {
        val raw = traktRequest("GET", "$baseUrl/sync/playback", clientId, accessToken, null)
        val arr = JSONArray(raw)
        val pulled = mutableListOf<WatchProgressEntry>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val type = item.optString("type")
            val progress = item.optDouble("progress", 0.0)
            // Percent-only: Trakt has no real duration (see TraktProgress.kt). Never fabricate `now`.
            val syntheticDuration = TRAKT_PERCENT_ONLY_DURATION_MS
            val syntheticPos = ((progress / 100.0) * syntheticDuration).toLong()
            val pausedAtMs = parseTraktPausedAtMs(item.optString("paused_at")) ?: 0L
            if (type == "movie") {
                val movie = item.optJSONObject("movie") ?: continue
                val ids = movie.optJSONObject("ids") ?: continue
                val tmdbId = ids.optInt("tmdb", -1)
                if (tmdbId <= 0) continue
                pulled += WatchProgressEntry(
                    tmdbId = tmdbId,
                    imdbId = ids.optString("imdb").takeIf { it.isNotBlank() && it != "null" },
                    mediaType = "movie",
                    title = movie.optString("title", "Movie"),
                    positionMs = syntheticPos,
                    durationMs = syntheticDuration,
                    updatedAtMs = pausedAtMs,
                    percentOnly = true
                )
            } else if (type == "episode") {
                val show = item.optJSONObject("show") ?: continue
                val ep = item.optJSONObject("episode") ?: continue
                val ids = show.optJSONObject("ids") ?: continue
                val tmdbId = ids.optInt("tmdb", -1)
                if (tmdbId <= 0) continue
                pulled += WatchProgressEntry(
                    tmdbId = tmdbId,
                    imdbId = ids.optString("imdb").takeIf { it.isNotBlank() && it != "null" },
                    mediaType = "tv",
                    title = show.optString("title", "Series"),
                    season = ep.optInt("season", 1),
                    episode = ep.optInt("number", 1),
                    episodeTitle = ep.optString("title").takeIf { it.isNotBlank() && it != "null" },
                    positionMs = syntheticPos,
                    durationMs = syntheticDuration,
                    updatedAtMs = pausedAtMs,
                    percentOnly = true
                )
            }
        }
        pulled
    }

    suspend fun pullWatchlist(
        clientId: String,
        accessToken: String
    ): List<MediaItemMeta> = withContext(Dispatchers.IO) {
        val moviesRaw = runCatching {
            traktRequest("GET", "$baseUrl/sync/watchlist/movies", clientId, accessToken, null)
        }.getOrNull()
        val showsRaw = runCatching {
            traktRequest("GET", "$baseUrl/sync/watchlist/shows", clientId, accessToken, null)
        }.getOrNull()
        val results = mutableListOf<MediaItemMeta>()
        if (!moviesRaw.isNullOrBlank()) {
            val arr = runCatching { JSONArray(moviesRaw) }.getOrNull()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val movie = arr.optJSONObject(i)?.optJSONObject("movie") ?: continue
                    val ids = movie.optJSONObject("ids") ?: continue
                    val tmdbId = ids.optInt("tmdb", -1)
                    if (tmdbId <= 0) continue
                    results += MediaItemMeta(
                        tmdbId = tmdbId,
                        imdbId = ids.optString("imdb").takeIf { it.isNotBlank() && it != "null" },
                        mediaType = "movie",
                        title = movie.optString("title", "Movie"),
                        year = movie.optInt("year", 0).takeIf { it > 1800 }
                    )
                }
            }
        }
        if (!showsRaw.isNullOrBlank()) {
            val arr = runCatching { JSONArray(showsRaw) }.getOrNull()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val show = arr.optJSONObject(i)?.optJSONObject("show") ?: continue
                    val ids = show.optJSONObject("ids") ?: continue
                    val tmdbId = ids.optInt("tmdb", -1)
                    if (tmdbId <= 0) continue
                    results += MediaItemMeta(
                        tmdbId = tmdbId,
                        imdbId = ids.optString("imdb").takeIf { it.isNotBlank() && it != "null" },
                        mediaType = "tv",
                        title = show.optString("title", "Series"),
                        year = show.optInt("year", 0).takeIf { it > 1800 }
                    )
                }
            }
        }
        results.distinctBy { "${it.mediaType}_${it.tmdbId}" }
    }

    private fun traktRequest(
        method: String,
        url: String,
        clientId: String,
        accessToken: String?,
        jsonBody: String?
    ): String {
        val request = buildTraktRequest(method, url, clientId, accessToken, jsonBody)
        return client.newCall(request).execute().use { resp ->
            val code = resp.code
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw TraktException(code, "Trakt HTTP $code: ${body.take(180)}")
            }
            body
        }
    }

    private fun buildTraktRequest(
        method: String,
        url: String,
        clientId: String,
        accessToken: String?,
        jsonBody: String?
    ): Request {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("trakt-api-version", "2")
            .header("trakt-api-key", clientId.trim())
        if (!accessToken.isNullOrBlank()) {
            builder.header("Authorization", "Bearer $accessToken")
        }
        val body = jsonBody?.toRequestBody("application/json; charset=utf-8".toMediaType())
        return builder.method(method.uppercase(), body).build()
    }

    companion object {
        const val TRAKT_BASE = "https://api.trakt.tv"
    }
}
