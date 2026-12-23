package com.glassplayer.tv.hub.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit

data class TraktDeviceCode(
    val deviceCode: String,
    val userCode: String,
    val verificationUrl: String,
    val expiresInSec: Int,
    val intervalSec: Int
) {
    override fun toString(): String = "TraktDeviceCode(redacted)"
}

data class TraktTokenResponse(
    val accessToken: String,
    val refreshToken: String,
    val expiresInSec: Long
) {
    override fun toString(): String = "TraktTokenResponse(redacted)"
}

/**
 * A Trakt failure. [httpCode] is null when the client credentials are not set, and also null
 * when the client refuses a request or a reply itself (blank watchlist half, unknown media type).
 * The message is for logs.
 */
class TraktException(val httpCode: Int?, message: String) : IOException(message)

/**
 * Marker duration for pulled playback entries: Trakt only reports a percentage, so
 * `positionMs = percent * 1000` against this fake duration (see `TraktProgress.kt` in the TV app).
 */
const val TRAKT_PERCENT_ONLY_DURATION_MS = 100_000L

/** Trakt's own `paused_at` (ISO-8601) in epoch ms, or null when absent/unparseable. */
fun parseTraktPausedAtMs(pausedAt: String?): Long? =
    pausedAt?.takeIf { it.isNotBlank() && it != "null" }
        ?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }

/**
 * Standalone Trakt API v2 client for OAuth2 Device Flow, token refresh and revoke,
 * playback scrobbling (`start`, `pause`, `stop`), progress, watchlist and history.
 *
 * `clientSecret` is optional everywhere: it is sent only when non-blank.
 * OAuth routes go to [authBaseUrl], data routes to [baseUrl].
 * An HTTP error throws [TraktException] with the status; a transport error stays a plain [IOException].
 */
class TraktClient(
    httpClient: OkHttpClient? = null,
    private val baseUrl: String = TRAKT_BASE,
    private val authBaseUrl: String = TRAKT_AUTH_BASE
) {
    private val client: OkHttpClient by lazy {
        (httpClient ?: OkHttpClient())
            .newBuilder()
            .cache(null)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    suspend fun requestDeviceCode(clientId: String): TraktDeviceCode = withContext(Dispatchers.IO) {
        val payload = JSONObject().put("client_id", clientId.trim()).toString()
        val resp = traktRequest("POST", "$authBaseUrl/oauth/device/code", clientId, null, payload)
        val json = JSONObject(resp)
        TraktDeviceCode(
            deviceCode = json.getString("device_code"),
            userCode = json.getString("user_code"),
            verificationUrl = json.optString("verification_url").ifBlank { "$TRAKT_AUTH_BASE/activate" },
            expiresInSec = json.optInt("expires_in", 600),
            intervalSec = json.optInt("interval", 5).coerceAtLeast(3)
        )
    }

    /** Returns null while the user has not yet approved the code. */
    suspend fun pollDeviceToken(
        clientId: String,
        clientSecret: String?,
        deviceCode: String
    ): TraktTokenResponse? = withContext(Dispatchers.IO) {
        val payload = JSONObject()
            .put("code", deviceCode)
            .put("client_id", clientId.trim())
            .putSecret(clientSecret)
            .toString()
        val request = buildTraktRequest("POST", "$authBaseUrl/oauth/device/token", clientId, null, payload)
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
        clientSecret: String?,
        refreshToken: String
    ): TraktTokenResponse = withContext(Dispatchers.IO) {
        val payload = JSONObject()
            .put("refresh_token", refreshToken)
            .put("client_id", clientId.trim())
            .putSecret(clientSecret)
            .put("redirect_uri", "urn:ietf:wg:oauth:2.0:oob")
            .put("grant_type", "refresh_token")
            .toString()
        val body = traktRequest("POST", "$authBaseUrl/oauth/token", clientId, null, payload)
        try {
            val json = JSONObject(body)
            TraktTokenResponse(
                accessToken = json.getString("access_token"),
                refreshToken = json.optString("refresh_token", refreshToken),
                expiresInSec = json.optLong("expires_in", 7776000L)
            )
        } catch (e: JSONException) {
            throw TraktException(200, "Trakt token response unreadable")
        }
    }

    /** Invalidates [token] (the access token) at Trakt. */
    suspend fun revoke(clientId: String, token: String, clientSecret: String? = null) {
        withContext(Dispatchers.IO) {
            val payload = JSONObject()
                .put("token", token)
                .put("client_id", clientId.trim())
                .putSecret(clientSecret)
                .toString()
            traktRequest("POST", "$authBaseUrl/oauth/revoke", clientId, null, payload)
        }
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
        try {
            traktRequest("POST", "$baseUrl/scrobble/$safeAction", clientId, accessToken, body.toString())
            true
        } catch (e: TraktException) {
            if (e.httpCode == 401) throw e
            false
        } catch (e: Exception) {
            if (e is kotlin.coroutines.cancellation.CancellationException) throw e
            false
        }
    }

    suspend fun addToWatchlist(clientId: String, accessToken: String, tmdbId: Int, mediaType: String) {
        postSync("/sync/watchlist", clientId, accessToken, mediaType, tmdbItem(tmdbId))
    }

    suspend fun removeFromWatchlist(clientId: String, accessToken: String, tmdbId: Int, mediaType: String) {
        postSync("/sync/watchlist/remove", clientId, accessToken, mediaType, tmdbItem(tmdbId))
    }

    /**
     * Adds to watch history with `watched_at` = now (UTC). For a show, pass [season] and [episode]
     * to mark that one episode; without them Trakt marks the whole show.
     */
    suspend fun markWatched(
        clientId: String,
        accessToken: String,
        tmdbId: Int,
        mediaType: String,
        season: Int? = null,
        episode: Int? = null
    ) {
        val watchedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString()
        val item = tmdbItem(tmdbId)
        if (mediaType.equals("tv", ignoreCase = true) && season != null && episode != null) {
            val ep = JSONObject().put("number", episode).put("watched_at", watchedAt)
            val seasonJson = JSONObject().put("number", season).put("episodes", JSONArray().put(ep))
            item.put("seasons", JSONArray().put(seasonJson))
        } else {
            item.put("watched_at", watchedAt)
        }
        postSync("/sync/history", clientId, accessToken, mediaType, item)
    }

    private fun tmdbItem(tmdbId: Int): JSONObject = JSONObject().put("ids", JSONObject().put("tmdb", tmdbId))

    private suspend fun postSync(
        path: String,
        clientId: String,
        accessToken: String,
        mediaType: String,
        item: JSONObject
    ) {
        val listKey = when {
            mediaType.equals("tv", ignoreCase = true) -> "shows"
            mediaType.equals("movie", ignoreCase = true) -> "movies"
            else -> throw TraktException(null, "Trakt sync: unknown media type '$mediaType'")
        }
        val payload = JSONObject().put(listKey, JSONArray().put(item)).toString()
        withContext(Dispatchers.IO) {
            traktRequest("POST", "$baseUrl$path", clientId, accessToken, payload)
        }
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
            // Percent-only: Trakt has no real duration. Never fabricate `now`.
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

    /**
     * Deletes the paused playback items of one title (every paused episode of a show).
     * Returns how many were deleted.
     */
    suspend fun removePlayback(
        clientId: String,
        accessToken: String,
        tmdbId: Int,
        mediaType: String
    ): Int = withContext(Dispatchers.IO) {
        val isTv = mediaType.equals("tv", ignoreCase = true)
        val arr = JSONArray(traktRequest("GET", "$baseUrl/sync/playback", clientId, accessToken, null))
        val ids = (0 until arr.length()).mapNotNull { i ->
            val item = arr.optJSONObject(i) ?: return@mapNotNull null
            if (item.optString("type") != if (isTv) "episode" else "movie") return@mapNotNull null
            val title = item.optJSONObject(if (isTv) "show" else "movie")
            if (title?.optJSONObject("ids")?.optInt("tmdb", -1) != tmdbId) return@mapNotNull null
            item.optLong("id").takeIf { it > 0L }
        }
        ids.forEach { traktRequest("DELETE", "$baseUrl/sync/playback/$it", clientId, accessToken, null) }
        ids.size
    }

    /**
     * By default a failed or blank half is skipped. With [failOnError] the failure is thrown,
     * including a blank movies or shows reply ([TraktException] with a null [TraktException.httpCode]),
     * so a caller can tell an expired token, no network or a blank reply apart from an empty watchlist.
     */
    suspend fun pullWatchlist(
        clientId: String,
        accessToken: String,
        failOnError: Boolean = false
    ): List<MediaItemMeta> = withContext(Dispatchers.IO) {
        fun <T> Result<T>.orSkip(): T? = if (failOnError) getOrThrow() else getOrNull()
        val moviesRaw = runCatching {
            traktRequest("GET", "$baseUrl/sync/watchlist/movies", clientId, accessToken, null)
        }.orSkip()
        if (failOnError && moviesRaw.isNullOrBlank()) {
            throw TraktException(null, "Trakt watchlist movies reply was blank")
        }
        val showsRaw = runCatching {
            traktRequest("GET", "$baseUrl/sync/watchlist/shows", clientId, accessToken, null)
        }.orSkip()
        if (failOnError && showsRaw.isNullOrBlank()) {
            throw TraktException(null, "Trakt watchlist shows reply was blank")
        }
        val results = mutableListOf<MediaItemMeta>()
        if (!moviesRaw.isNullOrBlank()) {
            val arr = runCatching { JSONArray(moviesRaw) }.orSkip()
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
            val arr = runCatching { JSONArray(showsRaw) }.orSkip()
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

    private fun JSONObject.putSecret(secret: String?): JSONObject {
        val clean = secret?.trim().orEmpty()
        if (clean.isNotEmpty()) put("client_secret", clean)
        return this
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
        const val TRAKT_AUTH_BASE = "https://auth.trakt.tv"
    }
}
