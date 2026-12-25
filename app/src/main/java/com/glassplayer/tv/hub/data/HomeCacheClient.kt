package com.glassplayer.tv.hub.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Represents a preload/cache job tracked by the user's optional LAN Home Cache Server (NAS / Mac / PC).
 */
data class HomeCacheJob(
    val id: String,
    val title: String,
    val status: String,
    val progress: Double = 0.0,
    val streamUrl: String = "",
    val tmdbId: Int? = null,
    val mediaType: String? = null
)

/**
 * Lightweight OkHttp client for the optional LAN Home Cache Server.
 * Uses [HubHttpClient.shared] with a 10s callTimeout and 256 KiB response body safety cap.
 */
class HomeCacheClient(
    httpClient: OkHttpClient? = null
) {
    private val client: OkHttpClient = (httpClient ?: HubHttpClient.shared)
        .newBuilder()
        .cache(null)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .callTimeout(CALL_TIMEOUT_SEC, TimeUnit.SECONDS)
        .build()

    private val lookupClient: OkHttpClient = client
        .newBuilder()
        .connectTimeout(LOOKUP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(LOOKUP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .writeTimeout(LOOKUP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(LOOKUP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

    suspend fun checkHealth(baseUrl: String): Boolean = withContext(Dispatchers.IO) {
        val normalized = normalizeServerUrl(baseUrl)
        if (normalized.isEmpty()) return@withContext false
        try {
            val request = Request.Builder()
                .url("$normalized/health")
                .get()
                .header("Accept", "application/json")
                .build()
            client.newCall(request).execute().use { resp ->
                resp.peekBody(MAX_RESPONSE_BYTES)
                resp.isSuccessful
            }
        } catch (_: Throwable) {
            false
        }
    }

    suspend fun startPreload(
        baseUrl: String,
        streamUrl: String,
        title: String,
        tmdbId: Int?,
        mediaType: String? = null,
        season: Int? = null,
        episode: Int? = null
    ): Result<HomeCacheJob> = withContext(Dispatchers.IO) {
        val normalized = normalizeServerUrl(baseUrl)
        if (normalized.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Invalid Home Cache Server URL"))
        }
        val cleanStreamUrl = streamUrl.trim()
        if (cleanStreamUrl.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Stream URL is empty"))
        }
        try {
            val payload = JSONObject().apply {
                put("stream_url", cleanStreamUrl)
                put("url", cleanStreamUrl)
                put("title", title)
                if (tmdbId != null) put("tmdb_id", tmdbId)
                if (mediaType != null) put("media_type", mediaType)
                if (season != null) put("season", season)
                if (episode != null) put("episode", episode)
                if (tmdbId != null) {
                    put(
                        "cache_key",
                        compositeCacheKey(mediaType ?: "movie", tmdbId, season, episode)
                    )
                }
            }
            val request = Request.Builder()
                .url("$normalized/api/preload")
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .header("Accept", "application/json")
                .build()
            client.newCall(request).execute().use { resp ->
                val body = resp.peekBody(MAX_RESPONSE_BYTES).string()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(
                        IOException("Home Cache Server returned HTTP ${resp.code}")
                    )
                }
                val root = runCatching { JSONObject(body) }.getOrNull()
                val jobObj = root?.optJSONObject("job") ?: root
                val job = if (jobObj != null) {
                    parseJob(
                        jobObj,
                        normalized,
                        fallbackTitle = title,
                        fallbackTmdbId = tmdbId,
                        fallbackMediaType = mediaType
                    )
                } else {
                    HomeCacheJob(
                        id = "",
                        title = title,
                        status = "downloading",
                        progress = 0.0,
                        streamUrl = "",
                        tmdbId = tmdbId,
                        mediaType = mediaType
                    )
                }
                Result.success(job)
            }
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Queries `GET /api/jobs` and returns a playable LAN `stream_url` if a job matching [tmdbId]
     * is ready or actively downloading with >= 3% progress.
     * Uses a cancellable async call with a fast 1.5s timeout so offline LAN servers never stall playback startup.
     */
    suspend fun findReadyStreamUrl(
        baseUrl: String,
        tmdbId: Int,
        mediaType: String = "movie", // a movie and a TV episode can share a numeric TMDB id
        season: Int? = null,
        episode: Int? = null
    ): String? = withContext(Dispatchers.IO) {
        val normalized = normalizeServerUrl(baseUrl)
        if (normalized.isEmpty()) return@withContext null
        try {
            val request = Request.Builder()
                .url("$normalized/api/jobs")
                .get()
                .header("Accept", "application/json")
                .build()
            val call = lookupClient.newCall(request)
            val body = suspendCancellableCoroutine<String?> { cont ->
                cont.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (cont.isActive) cont.resume(null)
                    }

                    override fun onResponse(call: Call, response: Response) {
                        val text = try {
                            response.use { resp ->
                                if (!resp.isSuccessful) null
                                else resp.peekBody(MAX_RESPONSE_BYTES).string().trim()
                            }
                        } catch (_: Throwable) {
                            null
                        }
                        if (cont.isActive) cont.resume(text)
                    }
                })
            }?.takeIf { it.isNotEmpty() } ?: return@withContext null

            val jobsArray: JSONArray = when {
                body.startsWith("[") -> JSONArray(body)
                body.startsWith("{") -> JSONObject(body).optJSONArray("jobs") ?: return@withContext null
                else -> return@withContext null
            }

            var bestReady: HomeCacheJob? = null
            for (i in 0 until jobsArray.length()) {
                val obj = jobsArray.optJSONObject(i) ?: continue
                val job = parseJob(obj, normalized)
                if (job.tmdbId != tmdbId) continue
                if (!isSameMedia(obj, job.title, mediaType, season, episode, tmdbId)) continue
                if (job.streamUrl.isBlank()) continue
                val statusLower = job.status.lowercase()
                val isReady = statusLower in READY_STATUSES
                val isDownloadingReady = statusLower in DOWNLOADING_STATUSES &&
                    job.progress >= MIN_READY_PROGRESS_PERCENT
                if (!isReady && !isDownloadingReady) continue

                if (bestReady == null ||
                    (isReady && bestReady.status.lowercase() !in READY_STATUSES) ||
                    job.progress > bestReady.progress
                ) {
                    bestReady = job
                }
            }
            bestReady?.streamUrl?.takeIf { it.isNotBlank() }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    suspend fun markWatched(baseUrl: String, jobId: String) = withContext(Dispatchers.IO) {
        val normalized = normalizeServerUrl(baseUrl)
        val cleanId = jobId.trim()
        if (normalized.isEmpty() || cleanId.isEmpty()) return@withContext
        runCatching {
            val encodedId = URLEncoder.encode(cleanId, "UTF-8")
            val request = Request.Builder()
                .url("$normalized/api/jobs/$encodedId/watched")
                .post("{}".toRequestBody(JSON_MEDIA_TYPE))
                .header("Accept", "application/json")
                .build()
            client.newCall(request).execute().use { resp ->
                resp.peekBody(MAX_RESPONSE_BYTES)
            }
        }
    }

    /**
     * Media type, season and episode must all match. Prefers an explicit composite `cache_key` when
     * the server echoes one; media type, season and episode still apply. A legacy server that does not
     * echo them back is judged by the "S1E2" mark or `season`/`episode` fields, and an unmarked job is
     * treated as a movie so movie and TV titles sharing a numeric TMDB id never cross-match.
     */
    private fun isSameMedia(
        obj: JSONObject,
        title: String,
        mediaType: String,
        season: Int?,
        episode: Int?,
        tmdbId: Int
    ): Boolean {
        val queryType = mediaType.trim().lowercase().ifEmpty { "movie" }
        val cacheKey = obj.optString("cache_key").trim()
        if (cacheKey.isNotEmpty() &&
            !cacheKey.equals(compositeCacheKey(queryType, tmdbId, season, episode), ignoreCase = true)
        ) {
            return false
        }
        val type = obj.optString("media_type").trim()
        if (type.isNotEmpty() && !type.equals(queryType, ignoreCase = true)) return false
        val mark = EPISODE_MARK.find(title)
        val hasEpisodeHint = mark != null ||
            obj.optInt("season", -1) >= 0 ||
            obj.optInt("episode", -1) >= 0
        if (type.isEmpty()) {
            val inferredType = if (hasEpisodeHint) "tv" else "movie"
            if (!inferredType.equals(queryType, ignoreCase = true)) return false
        }
        val jobSeason = obj.optInt("season", -1).takeIf { it >= 0 } ?: mark?.groupValues?.get(1)?.toIntOrNull()
        val jobEpisode = obj.optInt("episode", -1).takeIf { it >= 0 } ?: mark?.groupValues?.get(2)?.toIntOrNull()
        return jobSeason == season && jobEpisode == episode
    }

    private fun parseJob(
        obj: JSONObject,
        baseUrl: String,
        fallbackTitle: String = "",
        fallbackTmdbId: Int? = null,
        fallbackMediaType: String? = null
    ): HomeCacheJob {
        val id = obj.optString("id").ifBlank { obj.optString("job_id") }.trim()
        val title = obj.optString("title").ifBlank { fallbackTitle }
        val status = obj.optString("status", "downloading").trim().ifEmpty { "downloading" }
        val progress = obj.optDouble("progress", 0.0).takeIf { !it.isNaN() } ?: 0.0
        val rawStreamUrl = obj.optString("stream_url").trim()
        val resolvedStreamUrl = when {
            rawStreamUrl.isEmpty() -> ""
            rawStreamUrl.startsWith("http://", ignoreCase = true) ||
                rawStreamUrl.startsWith("https://", ignoreCase = true) -> rawStreamUrl
            rawStreamUrl.startsWith("/") -> "$baseUrl$rawStreamUrl"
            else -> "$baseUrl/$rawStreamUrl"
        }
        val tmdbId = if (obj.has("tmdb_id") && !obj.isNull("tmdb_id")) {
            obj.optInt("tmdb_id")
        } else {
            fallbackTmdbId
        }
        val mediaType = obj.optString("media_type").trim().ifEmpty { fallbackMediaType }
        return HomeCacheJob(
            id = id,
            title = title,
            status = status,
            progress = progress,
            streamUrl = resolvedStreamUrl,
            tmdbId = tmdbId,
            mediaType = mediaType
        )
    }

    companion object {
        private const val CALL_TIMEOUT_SEC = 10L
        private val EPISODE_MARK = Regex("""\bS(\d{1,3})E(\d{1,4})\b""", RegexOption.IGNORE_CASE)
        private const val LOOKUP_TIMEOUT_MS = 1_500L
        private const val MAX_RESPONSE_BYTES = 256L * 1024L // 256 KiB safety cap
        private const val MIN_READY_PROGRESS_PERCENT = 3.0
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val READY_STATUSES = setOf("ready", "completed", "complete", "done")
        private val DOWNLOADING_STATUSES = setOf("downloading", "active", "buffering", "caching")

        /**
         * Composite cache identity so a movie and a TV entry sharing the same numeric TMDB id never
         * collide: `movie:550`, `tv:550` or `tv:550:s1e2`.
         */
        fun compositeCacheKey(
            mediaType: String,
            tmdbId: Int,
            season: Int? = null,
            episode: Int? = null
        ): String {
            val type = mediaType.trim().lowercase().ifEmpty { "movie" }
            val base = "$type:$tmdbId"
            return if (season != null && episode != null) base + ":s${season}e${episode}" else base
        }

        /**
         * Validates that [raw] is a well-formed `http://` or `https://` server URL and trims
         * any trailing slashes. Returns `""` if blank or invalid.
         */
        fun normalizeServerUrl(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            if (trimmed.any { it.isWhitespace() || it.isISOControl() }) return ""
            val lower = trimmed.lowercase()
            if (!lower.startsWith("http://") && !lower.startsWith("https://")) return ""
            val parsed = trimmed.toHttpUrlOrNull() ?: return ""
            if (parsed.scheme != "http" && parsed.scheme != "https") return ""
            if (parsed.host.isBlank()) return ""
            return parsed.toString().trimEnd('/')
        }
    }
}
