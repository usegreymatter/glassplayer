package com.glassplayer.tv.hub.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class RealDebridException(
    httpCode: Int,
    val errorCode: Int? = null,
    val userMessage: String
) : DebridException(
    httpCode = httpCode,
    isSingleIpViolation = errorCode == RealDebridClient.ERROR_CODE_PERMISSION_DENIED,
    message = userMessage
) {
    val isSingleIpError: Boolean get() = isSingleIpViolation
}

/**
 * Real-Debrid OAuth2 Device Code & REST v1.0 client backed by [HubHttpClient.shared]
 * (HTTP/2 + shared connection pool + transparent gzip).
 * Handles auto-refresh on 401, filename/size -> 1-based fileIdx file selection,
 * 30s torrents list caching, 30-minute unrestricted stream URL caching,
 * cached-stream resolution with auto-deletion of uncached torrents, and error_code: 9 handling.
 */
class RealDebridClient(
    private val keyStore: CredentialStore,
    private val oauthBaseUrl: String = OAUTH_BASE,
    private val apiBaseUrl: String = API_BASE,
    httpClient: OkHttpClient? = null,
    private val torrentsCacheTtlMs: Long = if (apiBaseUrl == API_BASE) DEFAULT_TORRENTS_CACHE_TTL_MS else 0L,
    private val magnetPollDelayMs: Long = MAGNET_CONVERSION_POLL_DELAY_MS
) : DebridProvider {
    private val client: OkHttpClient = (httpClient ?: HubHttpClient.shared)
        .newBuilder()
        .cache(null)
        .connectTimeout(CONNECT_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(READ_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        .callTimeout(CALL_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        .build()

    private val refreshMutex = Mutex()

    private data class TorrentsCacheEntry(val torrents: List<RdTorrent>, val storedAtMs: Long)
    private data class ExistingTorrentsCacheEntry(val torrents: List<RdTorrent>, val storedAtMs: Long)
    private data class CachedUnrestrictedStream(
        val unrestrictedLink: RdUnrestrictedLink,
        val torrentId: String?,
        val storedAtMs: Long
    )
    private data class CachedLinkEntry(val link: RdUnrestrictedLink, val storedAtMs: Long)
    private data class CachedAccountInfo(val info: RdAccountInfo, val token: String, val storedAtMs: Long)

    @Volatile
    private var cachedAccountInfo: CachedAccountInfo? = null

    @Volatile
    private var existingTorrentsCache: ExistingTorrentsCacheEntry? = null

    private val torrentsCache = object : LinkedHashMap<String, TorrentsCacheEntry>(MAX_TORRENTS_CACHE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TorrentsCacheEntry>?): Boolean =
            size > MAX_TORRENTS_CACHE
    }

    private val resolvedStreamCache = object : LinkedHashMap<String, CachedUnrestrictedStream>(MAX_UNRESTRICT_CACHE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedUnrestrictedStream>?): Boolean =
            size > MAX_UNRESTRICT_CACHE
    }

    private val unrestrictLinkCache = object : LinkedHashMap<String, CachedLinkEntry>(MAX_UNRESTRICT_CACHE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedLinkEntry>?): Boolean =
            size > MAX_UNRESTRICT_CACHE
    }

    private val listGeneration = CacheGeneration()
    fun invalidateTorrentsCache() = listGeneration.invalidate {
        existingTorrentsCache = null
        synchronized(torrentsCache) { torrentsCache.clear() }
    }

    override fun invalidateResolvedLink(downloadUrl: String) {
        synchronized(resolvedStreamCache) {
            resolvedStreamCache.values.removeAll { it.unrestrictedLink.downloadUrl == downloadUrl }
        }
        synchronized(unrestrictLinkCache) {
            unrestrictLinkCache.values.removeAll { it.link.downloadUrl == downloadUrl }
        }
    }

    override fun clearAllCaches() {
        invalidateTorrentsCache()
        cachedAccountInfo = null
        synchronized(resolvedStreamCache) {
            resolvedStreamCache.clear()
        }
        synchronized(unrestrictLinkCache) {
            unrestrictLinkCache.clear()
        }
    }

    /**
     * Fetches Real-Debrid account status (`GET /rest/1.0/user`) with a 12-hour in-memory cache.
     */
    suspend fun getAccountStatus(forceRefresh: Boolean = false): Result<RdAccountInfo> = withContext(Dispatchers.IO) {
        try {
            val activeToken = keyStore.getEffectiveRdAccessToken().orEmpty()
            val nowMs = System.currentTimeMillis()
            if (!forceRefresh && activeToken.isNotEmpty()) {
                val cached = cachedAccountInfo
                if (cached != null && cached.token == activeToken && nowMs - cached.storedAtMs < ACCOUNT_STATUS_CACHE_TTL_MS) {
                    return@withContext Result.success(cached.info)
                }
            }
            val body = authorizedRequest("GET", "$apiBaseUrl/user")
            val json = JSONObject(body)
            val username = json.optString("username", "")
            val type = json.optString("type", "")
            val premiumSeconds = json.optLong("premium", 0L)
            val isPremium = type.equals("premium", ignoreCase = true) || premiumSeconds > 0L
            val expirationIso = json.optString("expiration", "").takeIf { it != "null" }.orEmpty()
            val daysRemaining = computeDaysRemaining(expirationIso, premiumSeconds, nowMs)
            val info = RdAccountInfo(
                username = username,
                isPremium = isPremium,
                daysRemaining = daysRemaining,
                expirationIso = expirationIso
            )
            val latestToken = keyStore.getEffectiveRdAccessToken().orEmpty()
            if (latestToken.isNotEmpty()) {
                cachedAccountInfo = CachedAccountInfo(info, latestToken, nowMs)
            }
            Result.success(info)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun requestDeviceCode(): RdDeviceCode = withContext(Dispatchers.IO) {
        val url = "$oauthBaseUrl/device/code?client_id=$OPENSOURCE_CLIENT_ID&new_credentials=yes"
        val body = rawHttpRequest("GET", url)
        val json = JSONObject(body)
        RdDeviceCode(
            deviceCode = json.getString("device_code"),
            userCode = json.getString("user_code"),
            verificationUrl = json.optString("verification_url", "https://real-debrid.com/device"),
            directVerificationUrl = json.optString("direct_verification_url").takeIf { it.isNotBlank() },
            expiresInSec = json.optInt("expires_in", 1800),
            intervalSec = json.optInt("interval", 5).coerceAtLeast(3)
        )
    }

    /**
     * Polls for device client credentials once user enters userCode on real-debrid.com/device.
     * Returns Pair(clientId, clientSecret) when authorized, or null if still waiting.
     */
    suspend fun pollCredentials(deviceCode: String): Pair<String, String>? = withContext(Dispatchers.IO) {
        val encoded = URLEncoder.encode(deviceCode, "UTF-8")
        val url = "$oauthBaseUrl/device/credentials?client_id=$OPENSOURCE_CLIENT_ID&code=$encoded"
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/json")
            .build()
        client.newCall(request).execute().use { resp ->
            val code = resp.code
            val body = readBoundedBody(resp)
            if (code == 403 || code == 400) {
                return@withContext null
            }
            if (!resp.isSuccessful) {
                throw parseRdError(code, body)
            }
            if (body.isBlank()) return@withContext null
            val json = JSONObject(body)
            val clientId = json.optString("client_id")
            val clientSecret = json.optString("client_secret")
            if (clientId.isBlank() || clientSecret.isBlank()) return@withContext null
            clientId to clientSecret
        }
    }

    suspend fun exchangeToken(
        clientId: String,
        clientSecret: String,
        deviceCode: String,
        commit: (() -> Unit) -> Boolean = { save -> save().let { true } } // false saves nothing and throws
    ): RdTokenResponse = withContext(Dispatchers.IO) {
        val form = mapOf(
            "client_id" to clientId,
            "client_secret" to clientSecret,
            "code" to deviceCode,
            "grant_type" to GRANT_TYPE_DEVICE
        )
        val body = rawHttpRequest("POST", "$oauthBaseUrl/token", formBody = form)
        val json = JSONObject(body)
        val token = RdTokenResponse(
            accessToken = json.getString("access_token"),
            refreshToken = json.getString("refresh_token"),
            expiresInSec = json.optLong("expires_in", 3600L),
            tokenType = json.optString("token_type", "Bearer")
        )
        val saved = commit { keyStore.saveRdLogin(clientId, clientSecret, token) }
        if (!saved) throw DeviceSettingRefusedException()
        token
    }

    suspend fun refreshAccessToken(failedToken: String? = null): Boolean = refreshMutex.withLock {
        withContext(Dispatchers.IO) {
            val creds = keyStore.getCredentials()
            // Another coroutine already rotated the access token while we waited for the lock.
            if (failedToken != null && !creds.rdAccessToken.isNullOrBlank() && creds.rdAccessToken != failedToken) {
                return@withContext true
            }
            val refreshToken = creds.rdRefreshToken?.takeIf { it.isNotBlank() } ?: return@withContext false
            val clientId = creds.rdClientId?.takeIf { it.isNotBlank() } ?: return@withContext false
            val clientSecret = creds.rdClientSecret?.takeIf { it.isNotBlank() } ?: return@withContext false
            return@withContext try {
                val form = mapOf(
                    "client_id" to clientId,
                    "client_secret" to clientSecret,
                    "code" to refreshToken,
                    "grant_type" to GRANT_TYPE_DEVICE
                )
                val body = rawHttpRequest("POST", "$oauthBaseUrl/token", formBody = form)
                val json = JSONObject(body)
                val newAccess = json.getString("access_token")
                val newRefresh = json.optString("refresh_token", refreshToken)
                val expiresIn = json.optLong("expires_in", 3600L)
                keyStore.saveRdTokens(newAccess, newRefresh, expiresIn)
                true
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                false
            }
        }
    }

    override suspend fun getTorrents(
        limit: Int,
        page: Int,
        forceRefresh: Boolean
    ): List<RdTorrent> = withContext(Dispatchers.IO) {
        val safeLimit = limit.coerceIn(1, 100)
        val cacheKey = "$safeLimit:$page"
        if (!forceRefresh && torrentsCacheTtlMs > 0L) {
            val now = System.currentTimeMillis()
            synchronized(torrentsCache) {
                val cached = torrentsCache[cacheKey]
                if (cached != null && now - cached.storedAtMs < torrentsCacheTtlMs) {
                    return@withContext cached.torrents
                }
            }
        }
        val generation = listGeneration.token()
        val body = authorizedRequest("GET", "$apiBaseUrl/torrents?limit=$safeLimit&page=$page")
        val arr = if (body.isBlank()) JSONArray() else JSONArray(body)
        val parsed = buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                add(parseTorrent(obj))
            }
        }
        if (torrentsCacheTtlMs > 0L) listGeneration.writeIfCurrent(generation) {
            synchronized(torrentsCache) { torrentsCache[cacheKey] = TorrentsCacheEntry(parsed, System.currentTimeMillis()) }
        }
        parsed
    }

    /**
     * Checks if [infoHash] (case-insensitive) is already in the user's Real-Debrid cloud with
     * `status == "downloaded"` and returns its torrent ID, backed by a 15-second in-memory cache
     * of `GET /torrents?limit=50` so repeated lookups don't spam the API.
     */
    suspend fun findExistingDownloadedTorrentId(infoHash: String): String? = withContext(Dispatchers.IO) {
        val normalizedHash = infoHash.trim().lowercase()
        if (normalizedHash.isEmpty()) return@withContext null
        val nowMs = System.currentTimeMillis()
        val cached = existingTorrentsCache
        val torrents = if (cached != null && nowMs - cached.storedAtMs < EXISTING_TORRENTS_CACHE_TTL_MS) {
            cached.torrents
        } else {
            try {
                val generation = listGeneration.token()
                val body = authorizedRequest("GET", "$apiBaseUrl/torrents?limit=50")
                val arr = if (body.isBlank()) JSONArray() else JSONArray(body)
                val parsed = buildList(arr.length()) {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        add(parseTorrent(obj))
                    }
                }
                listGeneration.writeIfCurrent(generation) { existingTorrentsCache = ExistingTorrentsCacheEntry(parsed, System.currentTimeMillis()) }
                parsed
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (isProviderWideFailure(t)) throw t
                return@withContext null
            }
        }
        torrents.firstOrNull {
            it.hash.equals(normalizedHash, ignoreCase = true) &&
                it.status.equals("downloaded", ignoreCase = true) &&
                it.id.isNotBlank()
        }?.id
    }

    suspend fun getTorrentInfo(torrentId: String): RdTorrent = withContext(Dispatchers.IO) {
        val body = authorizedRequest("GET", "$apiBaseUrl/torrents/info/$torrentId")
        parseTorrent(JSONObject(body))
    }

    suspend fun addMagnet(magnetUri: String): String = withContext(Dispatchers.IO) {
        invalidateTorrentsCache()
        val body = authorizedRequest(
            "POST",
            "$apiBaseUrl/torrents/addMagnet",
            formBody = mapOf("magnet" to magnetUri)
        )
        invalidateTorrentsCache()
        JSONObject(body).getString("id")
    }

    suspend fun selectFiles(torrentId: String, fileIds: List<Int>) = withContext(Dispatchers.IO) {
        invalidateTorrentsCache()
        val filesParam = if (fileIds.isEmpty()) "all" else fileIds.joinToString(",")
        authorizedRequest(
            "POST",
            "$apiBaseUrl/torrents/selectFiles/$torrentId",
            formBody = mapOf("files" to filesParam)
        )
    }

    override suspend fun deleteTorrent(torrentId: String): Unit = withContext(NonCancellable + Dispatchers.IO) {
        invalidateTorrentsCache()
        synchronized(resolvedStreamCache) {
            resolvedStreamCache.entries.removeAll { it.value.torrentId == torrentId }
        }
        try {
            authorizedRequest("DELETE", "$apiBaseUrl/torrents/delete/$torrentId")
        } catch (_: Throwable) {
            // Best-effort cleanup
        }
        invalidateTorrentsCache() // again: a list asked for while the DELETE was out may still hold the row
    }

    suspend fun unrestrictLink(hosterLink: String): RdUnrestrictedLink = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        synchronized(unrestrictLinkCache) {
            val cached = unrestrictLinkCache[hosterLink]
            if (cached != null && now - cached.storedAtMs < UNRESTRICT_CACHE_TTL_MS) {
                return@withContext cached.link
            }
        }
        val body = authorizedRequest(
            "POST",
            "$apiBaseUrl/unrestrict/link",
            formBody = mapOf("link" to hosterLink)
        )
        val json = JSONObject(body)
        val link = RdUnrestrictedLink(
            id = json.optString("id"),
            filename = json.optString("filename"),
            mimeType = json.optString("mimeType").takeIf { it.isNotBlank() && it != "null" },
            fileSize = json.optLong("filesize", 0L),
            downloadUrl = json.getString("download"),
            streamable = json.optInt("streamable", 1) != 0
        )
        synchronized(unrestrictLinkCache) {
            unrestrictLinkCache[hosterLink] = CachedLinkEntry(link, System.currentTimeMillis())
        }
        link
    }

    /**
     * Public helper for playing a picked file link from a season-pack or cloud torrent.
     */
    override suspend fun unrestrictDirectLink(link: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val clean = link.trim()
            if (clean.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("Link is empty."))
            }
            Result.success(unrestrictLink(clean).downloadUrl)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * "Order Now" — queues a magnet URI or bare 40-char hex / 32-char base32 infoHash onto
     * Real-Debrid, selects all non-sample video files (or "all" if none match), and returns
     * the live [RdTorrent] with status & progress WITHOUT deleting uncached torrents.
     */
    override suspend fun orderMagnet(magnetOrHash: String): Result<RdTorrent> = withContext(Dispatchers.IO) {
        try {
            val magnetUri = normalizeMagnetOrHash(magnetOrHash)
            val torrentId = addMagnet(magnetUri)
            var info = getTorrentInfo(torrentId)

            var waitAttempts = 0
            while (info.status == "magnet_conversion" && waitAttempts < MAX_MAGNET_CONVERSION_POLLS) {
                if (magnetPollDelayMs > 0L) delay(magnetPollDelayMs)
                info = getTorrentInfo(torrentId)
                waitAttempts++
            }

            if (info.files.isNotEmpty()) {
                val videoIds = selectOrderableVideoFileIds(info.files)
                selectFiles(torrentId, videoIds)
                if (magnetPollDelayMs > 0L) delay((magnetPollDelayMs / 2L).coerceAtMost(250L))
                info = getTorrentInfo(torrentId)
            } else if (info.status == "waiting_files_selection") {
                selectFiles(torrentId, emptyList())
                if (magnetPollDelayMs > 0L) delay((magnetPollDelayMs / 2L).coerceAtMost(250L))
                info = getTorrentInfo(torrentId)
            }

            Result.success(info)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Fetches a torrent's video files mapped to their corresponding `links` index
     * when `status == "downloaded"`, for the Season-Pack / Cloud File Picker.
     */
    override suspend fun getTorrentDetails(torrentId: String): Result<RdTorrentDetails> = withContext(Dispatchers.IO) {
        try {
            val info = getTorrentInfo(torrentId)
            val selectedFiles = info.files.filter { it.selected }
            val linkIndexByFileId = HashMap<Int, Int>()
            if (info.status.equals("downloaded", ignoreCase = true) && info.links.isNotEmpty()) {
                if (selectedFiles.size == info.links.size) {
                    selectedFiles.forEachIndexed { idx, file ->
                        linkIndexByFileId[file.id] = idx
                    }
                } else if (info.links.size == 1) {
                    selectedFiles.forEach { file ->
                        linkIndexByFileId[file.id] = 0
                    }
                } else {
                    val selectedVideos = selectedFiles.filter { isVideoPath(it.path) }
                    if (selectedVideos.size == info.links.size) {
                        selectedVideos.forEachIndexed { idx, file ->
                            linkIndexByFileId[file.id] = idx
                        }
                    }
                }
            }

            val videoFiles = info.files.filter { isVideoPath(it.path) }.ifEmpty { info.files }
            val mappedFiles = videoFiles.map { file ->
                file.copy(linkIndex = linkIndexByFileId[file.id])
            }

            Result.success(
                RdTorrentDetails(
                    id = info.id,
                    filename = info.filename,
                    status = info.status,
                    progress = info.progress.toInt().coerceIn(0, 100),
                    files = mappedFiles,
                    links = info.links
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Resolves the highest-ranked cached stream on Real-Debrid.
     * - Automatically deletes any uncached torrent added during probing.
     * - Immediately stops and propagates a clean error on RD error_code 9 (single-IP / VPN block).
     */
    override suspend fun resolveBestCachedStream(
        rankedStreams: List<RankedStream>,
        maxAttempts: Int,
        season: Int?,
        episode: Int?,
        onProgress: ((String) -> Unit)?
    ): ResolvedStreamResult = withContext(Dispatchers.IO) {
        if (rankedStreams.isEmpty()) {
            throw RealDebridException(404, null, "No streams available to resolve.")
        }

        var lastFailure: String = "No cached Real-Debrid stream found."
        var notProvenFallback: ResolvedStreamResult? = null
        val candidates = rankedStreams.take(maxAttempts.coerceAtLeast(1))

        for ((index, ranked) in candidates.withIndex()) {

            ensureActive() // Stop here if the caller timed out or cancelled during a blocking call
            val stream = ranked.stream
            if (!stream.directUrl.isNullOrBlank() && !StreamRanker.isExplicitlyUncachedProxy(stream)) {
                when (val probe = DirectStreamProber.probeForResolve(stream.directUrl, DirectStreamProber.expectedFor(stream, season, episode))) {
                    is DirectStreamProber.ProbeResult.Ready -> {
                        return@withContext ResolvedStreamResult(
                            rankedStream = ranked,
                            unrestrictedLink = RdUnrestrictedLink(
                                id = "direct_${index}",
                                filename = stream.filename ?: stream.title,
                                downloadUrl = probe.resolvedUrl
                            ),
                            torrentId = null
                        )
                    }
                    is DirectStreamProber.ProbeResult.UncachedPlaceholder -> {
                        lastFailure = "Stream ${index + 1} is still caching (${probe.reason})."
                        if (stream.infoHash.isBlank()) continue
                    }
                    // Not proven (timeout/unknown size): never treated as ready. With a hash, prove it via the
                    // debrid API and keep the proxy URL only as a last resort; without one, launch it anyway.
                    is DirectStreamProber.ProbeResult.NotProven -> {
                        val unproven = ResolvedStreamResult(
                            rankedStream = ranked,
                            unrestrictedLink = RdUnrestrictedLink(
                                id = "direct_${index}",
                                filename = stream.filename ?: stream.title,
                                downloadUrl = probe.url
                            ),
                            torrentId = null
                        )
                        // Keep the first as a last resort and keep looking: a proven candidate further down wins
                        if (notProvenFallback == null) notProvenFallback = unproven
                        if (stream.infoHash.isBlank()) continue
                    }
                }
            }
            if (stream.infoHash.isBlank()) {
                if (StreamRanker.isExplicitlyUncachedProxy(stream)) {
                    lastFailure = "Stream ${index + 1} is an uncached proxy."
                }
                continue
            }

            val streamCacheKey = fileIdxCacheKey(stream.infoHash, stream.fileIdx, season, episode)
            val nowMs = System.currentTimeMillis()
            val cachedResolved = synchronized(resolvedStreamCache) {
                resolvedStreamCache[streamCacheKey]?.takeIf { nowMs - it.storedAtMs < UNRESTRICT_CACHE_TTL_MS }
            }
            if (cachedResolved != null) {
                return@withContext ResolvedStreamResult(
                    rankedStream = ranked,
                    unrestrictedLink = cachedResolved.unrestrictedLink,
                    torrentId = cachedResolved.torrentId
                )
            }

            onProgress?.invoke("Checking stream ${index + 1}/${candidates.size} (${ranked.badges.take(3).joinToString(" · ")})...")

            var addedTorrentId: String? = null
            try {
                val existingId = findExistingDownloadedTorrentId(stream.infoHash)
                if (existingId != null) {
                    val existingInfo = runCatching { getTorrentInfo(existingId) }
                        .onFailure { if (it is CancellationException || isProviderWideFailure(it)) throw it }
                        .getOrNull()
                    if (existingInfo != null &&
                        existingInfo.status.equals("downloaded", ignoreCase = true) &&
                        existingInfo.links.isNotEmpty()
                    ) {
                        val targetFileId = if (existingInfo.files.isNotEmpty()) {
                            matchTargetFileId(
                                files = existingInfo.files,
                                targetFilename = stream.filename,
                                targetSizeBytes = stream.sizeBytes,
                                stremioFileIdx = stream.fileIdx,
                                season = season,
                                episode = episode
                            )
                        } else null
                        val selectedFiles = existingInfo.files.filter { it.selected }
                        val isEpisodeRequest = EpisodeFileMatcher.isEpisodeRequest(season, episode)
                        val hasTargetSelected = if (isEpisodeRequest) {
                            // TV: a confident episode file is mandatory and must already be selected.
                            targetFileId != null && selectedFiles.any { it.id == targetFileId }
                        } else {
                            targetFileId == null ||
                                selectedFiles.isEmpty() ||
                                selectedFiles.any { it.id == targetFileId }
                        }
                        val existingLink = if (!hasTargetSelected) {
                            null
                        } else if (isEpisodeRequest) {
                            pickEpisodeLink(existingInfo, targetFileId, trustSingleLink = false)
                        } else {
                            pickTargetLink(existingInfo, targetFileId)
                        }
                        if (existingLink != null) {
                            val chosenLink: String = existingLink
                            val unrestricted = unrestrictLink(chosenLink)
                            synchronized(resolvedStreamCache) {
                                val entry = CachedUnrestrictedStream(unrestricted, existingId, System.currentTimeMillis())
                                resolvedStreamCache[streamCacheKey] = entry
                                if (targetFileId != null) {
                                    val fileIdKey = fileIdCacheKey(stream.infoHash, targetFileId, season, episode)
                                    resolvedStreamCache[fileIdKey] = entry
                                }
                            }
                            return@withContext ResolvedStreamResult(
                                rankedStream = ranked,
                                unrestrictedLink = unrestricted,
                                torrentId = existingId
                            )
                        }
                    }
                }

                val torrentId = addMagnet(magnetFromInfoHash(stream.infoHash))
                addedTorrentId = torrentId
                var info = getTorrentInfo(torrentId)

                // Wait briefly if magnet metadata is still converting
                var waitAttempts = 0
                while (info.status == "magnet_conversion" && waitAttempts < 4) {
                    delay(500)
                    info = getTorrentInfo(torrentId)
                    waitAttempts++
                }

                val isTvRequest = EpisodeFileMatcher.isEpisodeRequest(season, episode)
                var selectedTargetFileId: Int? = null
                if (isTvRequest && info.files.isEmpty()) {
                    lastFailure = "Stream ${index + 1}: file list unavailable, cannot verify S${season}E${episode}."
                    deleteTorrent(torrentId)
                    addedTorrentId = null
                    continue
                }
                if (info.files.isNotEmpty()) {
                    val targetFileId = matchTargetFileId(
                        files = info.files,
                        targetFilename = stream.filename,
                        targetSizeBytes = stream.sizeBytes,
                        stremioFileIdx = stream.fileIdx,
                        season = season,
                        episode = episode
                    )
                    selectedTargetFileId = targetFileId
                    if (isTvRequest && targetFileId == null) {
                        lastFailure = "Stream ${index + 1} has no file for S${season}E${episode}."
                        deleteTorrent(torrentId)
                        addedTorrentId = null
                        continue
                    }
                    if (targetFileId != null) {
                        selectFiles(torrentId, listOf(targetFileId))
                    } else {
                        selectFiles(torrentId, emptyList())
                    }
                    delay(120)
                    info = getTorrentInfo(torrentId)
                    if (info.status.equals("waiting_files_selection", ignoreCase = true) ||
                        info.status.equals("queued", ignoreCase = true)
                    ) {
                        delay(250)
                        info = getTorrentInfo(torrentId)
                    }
                }

                // Cached torrents transition immediately to "downloaded" with non-empty links
                if (info.status.equals("downloaded", ignoreCase = true) && info.links.isNotEmpty()) {
                    val chosenLink = if (isTvRequest) {
                        pickEpisodeLink(info, selectedTargetFileId, trustSingleLink = true)
                    } else {
                        pickTargetLink(info, selectedTargetFileId)
                    }
                    if (chosenLink == null) {
                        lastFailure = "Stream ${index + 1}: could not map S${season}E${episode} to a link."
                        deleteTorrent(torrentId)
                        addedTorrentId = null
                        continue
                    }
                    val unrestricted = unrestrictLink(chosenLink)
                    invalidateTorrentsCache()
                    synchronized(resolvedStreamCache) {
                        val entry = CachedUnrestrictedStream(unrestricted, torrentId, System.currentTimeMillis())
                        resolvedStreamCache[streamCacheKey] = entry
                        if (selectedTargetFileId != null) {
                            val fileIdKey = fileIdCacheKey(stream.infoHash, selectedTargetFileId, season, episode)
                            resolvedStreamCache[fileIdKey] = entry
                        }
                    }
                    return@withContext ResolvedStreamResult(
                        rankedStream = ranked,
                        unrestrictedLink = unrestricted,
                        torrentId = torrentId
                    )
                } else {
                    lastFailure = "Stream ${index + 1} not cached (${info.status})."
                    deleteTorrent(torrentId)
                }
            } catch (ce: CancellationException) {
                addedTorrentId?.let { id ->
                    withContext(NonCancellable + Dispatchers.IO) { deleteTorrent(id) }
                }
                throw ce
            } catch (e: RealDebridException) {
                addedTorrentId?.let { id ->
                    withContext(NonCancellable + Dispatchers.IO) { deleteTorrent(id) }
                }
                if (isProviderWideFailure(e)) throw e
                lastFailure = e.userMessage
            } catch (t: Throwable) {
                addedTorrentId?.let { id ->
                    withContext(NonCancellable + Dispatchers.IO) { deleteTorrent(id) }
                }
                // Network failure: let the router fail over instead of retrying every candidate
                if (t is IOException) throw t
                lastFailure = t.message ?: "Failed to resolve stream ${index + 1}."
            }
        }

        notProvenFallback?.let { return@withContext it }
        throw RealDebridException(404, null, lastFailure)
    }

    /** True when the failure is about the account or the whole API, not this one torrent. */
    private fun isProviderWideFailure(t: Throwable): Boolean = when (t) {
        is RealDebridException ->
            t.isSingleIpError || t.httpCode == 401 || t.errorCode == 8 || t.httpCode == 429 || t.errorCode == 34 ||
                isProviderOutage(t.httpCode, t.errorCode)
        else -> t is IOException
    }

    /**
     * Strict link mapping for TV requests: only returns the link that belongs to [targetFileId],
     * never "the first link". [trustSingleLink] covers a torrent where we selected only the target file.
     */
    private fun pickEpisodeLink(info: RdTorrent, targetFileId: Int?, trustSingleLink: Boolean): String? {
        if (targetFileId == null) return null
        if (trustSingleLink && info.links.size == 1) return info.links.first()
        val selectedFiles = info.files.filter { it.selected }
        if (selectedFiles.isEmpty() || selectedFiles.size != info.links.size) return null
        val idx = selectedFiles.indexOfFirst { it.id == targetFileId }
        return info.links.getOrNull(idx)
    }

    private fun pickTargetLink(info: RdTorrent, selectedTargetFileId: Int?): String {
        if (info.links.size == 1) return info.links.first()
        val selectedFiles = info.files.filter { it.selected }
        if (selectedFiles.size == info.links.size && selectedFiles.isNotEmpty()) {
            val targetIdx = if (selectedTargetFileId != null) {
                selectedFiles.indexOfFirst { it.id == selectedTargetFileId }
            } else {
                val videoCandidates = selectedFiles.withIndex().filter { isVideoPath(it.value.path) }
                (videoCandidates.maxByOrNull { it.value.bytes } ?: selectedFiles.withIndex().maxByOrNull { it.value.bytes })?.index ?: -1
            }
            if (targetIdx in info.links.indices) {
                return info.links[targetIdx]
            }
        }
        return info.links.first()
    }

    private suspend fun authorizedRequest(
        method: String,
        url: String,
        formBody: Map<String, String>? = null,
        allowRefreshRetry: Boolean = true,
        rateLimitRetriesLeft: Int = 2,
        allowBackupFailover: Boolean = true,
        overrideToken: String? = null
    ): String {
        val usingProfileKey = overrideToken == null &&
            !keyStore.getProfileRdApiKey(keyStore.getActiveProfileId()).isNullOrBlank()
        if (overrideToken == null && !usingProfileKey) {
            val creds = keyStore.getCredentials()
            val isDirectApiKey = !creds.rdAccessToken.isNullOrBlank() && creds.rdRefreshToken.isNullOrBlank()
            if (allowRefreshRetry &&
                !isDirectApiKey &&
                creds.rdTokenExpiresAtMs > 0L &&
                creds.rdTokenExpiresAtMs != Long.MAX_VALUE &&
                !creds.rdRefreshToken.isNullOrBlank() &&
                System.currentTimeMillis() >= creds.rdTokenExpiresAtMs - 60_000L
            ) {
                refreshAccessToken(creds.rdAccessToken)
            }
        }
        val accessToken = overrideToken?.takeIf { it.isNotBlank() }
            ?: keyStore.getEffectiveRdAccessToken()?.takeIf { it.isNotBlank() }
            ?: throw RealDebridException(401, 8, "Real-Debrid is not connected. Pair your account in Settings.")

        val request = buildRequest(method, url, accessToken, formBody)
        val code: Int
        val body: String
        val retryAfterHeader: String?
        client.newCall(request).execute().use { resp ->
            code = resp.code
            retryAfterHeader = resp.header("Retry-After")
            body = readBoundedBody(resp)
        }

        if (code == 401) {
            val latestCreds = keyStore.getCredentials()
            val canRefreshHousehold = overrideToken == null && !usingProfileKey && !latestCreds.rdRefreshToken.isNullOrBlank()
            if (canRefreshHousehold && allowRefreshRetry && refreshAccessToken(accessToken)) {
                return authorizedRequest(
                    method = method,
                    url = url,
                    formBody = formBody,
                    allowRefreshRetry = false,
                    rateLimitRetriesLeft = rateLimitRetriesLeft,
                    allowBackupFailover = allowBackupFailover
                )
            }
            if (allowBackupFailover) {
                val backupKey = keyStore.getBackupRdApiKey()?.trim()?.takeIf { it.isNotEmpty() && it != accessToken }
                if (backupKey != null) {
                    return authorizedRequest(
                        method = method,
                        url = url,
                        formBody = formBody,
                        allowRefreshRetry = false,
                        rateLimitRetriesLeft = rateLimitRetriesLeft,
                        allowBackupFailover = false,
                        overrideToken = backupKey
                    )
                }
            }
            if (!canRefreshHousehold) {
                throw RealDebridException(
                    httpCode = 401,
                    errorCode = 8,
                    userMessage = "Real-Debrid API key is invalid or expired — update it in Settings"
                )
            }
        }
        if (code == 429 && rateLimitRetriesLeft > 0) {
            val attemptIndex = 2 - rateLimitRetriesLeft
            val retryAfterSec = retryAfterHeader?.trim()?.toLongOrNull()?.coerceIn(1L, 5L)
            val delayMs = retryAfterSec?.times(1000L) ?: (1000L shl attemptIndex)
            delay(delayMs)
            return authorizedRequest(
                method = method,
                url = url,
                formBody = formBody,
                allowRefreshRetry = allowRefreshRetry,
                rateLimitRetriesLeft = rateLimitRetriesLeft - 1,
                allowBackupFailover = allowBackupFailover,
                overrideToken = overrideToken
            )
        }
        if (code !in 200..299) {
            val err = parseRdError(code, body)
            if (allowBackupFailover && (err.errorCode == ERROR_CODE_PERMISSION_DENIED || err.errorCode == 8)) {
                val backupKey = keyStore.getBackupRdApiKey()?.trim()?.takeIf { it.isNotEmpty() && it != accessToken }
                if (backupKey != null) {
                    return authorizedRequest(
                        method = method,
                        url = url,
                        formBody = formBody,
                        allowRefreshRetry = false,
                        rateLimitRetriesLeft = rateLimitRetriesLeft,
                        allowBackupFailover = false,
                        overrideToken = backupKey
                    )
                }
            }
            throw err
        }
        return body
    }

    private fun rawHttpRequest(
        method: String,
        url: String,
        formBody: Map<String, String>? = null
    ): String {
        val request = buildRequest(method, url, bearerToken = null, formBody = formBody)
        return client.newCall(request).execute().use { resp ->
            val code = resp.code
            val body = readBoundedBody(resp)
            if (!resp.isSuccessful) {
                throw parseRdError(code, body)
            }
            body
        }
    }

    private fun readBoundedBody(resp: Response): String {
        if (resp.body == null) return ""
        return resp.peekBody(MAX_RESPONSE_BYTES).string()
    }

    private fun buildRequest(
        method: String,
        url: String,
        bearerToken: String?,
        formBody: Map<String, String>?
    ): Request {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
        if (!bearerToken.isNullOrBlank()) {
            builder.header("Authorization", "Bearer $bearerToken")
        }
        val body = if (formBody != null) {
            FormBody.Builder().apply {
                for ((k, v) in formBody) {
                    add(k, v)
                }
            }.build()
        } else if (method.equals("POST", ignoreCase = true) || method.equals("PUT", ignoreCase = true)) {
            ByteArray(0).toRequestBody(null)
        } else {
            null
        }
        return builder.method(method.uppercase(), body).build()
    }

    private fun parseTorrent(obj: JSONObject): RdTorrent {
        val linksArr = obj.optJSONArray("links")
        val links = buildList {
            if (linksArr != null) {
                for (i in 0 until linksArr.length()) {
                    val link = linksArr.optString(i)
                    if (link.isNotBlank()) add(link)
                }
            }
        }
        val filesArr = obj.optJSONArray("files")
        val files = buildList {
            if (filesArr != null) {
                for (i in 0 until filesArr.length()) {
                    val f = filesArr.optJSONObject(i) ?: continue
                    add(
                        RdTorrentFile(
                            id = f.optInt("id"),
                            path = f.optString("path"),
                            bytes = f.optLong("bytes", 0L),
                            selected = f.optInt("selected", 0) == 1
                        )
                    )
                }
            }
        }
        return RdTorrent(
            id = obj.optString("id"),
            filename = obj.optString("filename"),
            hash = obj.optString("hash"),
            bytes = obj.optLong("bytes", 0L),
            status = obj.optString("status"),
            progress = obj.optDouble("progress", 0.0),
            links = links,
            files = files,
            added = obj.optString("added").takeIf { it.isNotBlank() && it != "null" }
        )
    }

    companion object {
        private const val MAX_MAGNET_CONVERSION_POLLS = 10
        private const val MAGNET_CONVERSION_POLL_DELAY_MS = 500L
        const val OPENSOURCE_CLIENT_ID = "X245A4XAIBGVM"
        const val ERROR_CODE_PERMISSION_DENIED = 9
        const val DEFAULT_TORRENTS_CACHE_TTL_MS = 30_000L // 30 seconds
        const val EXISTING_TORRENTS_CACHE_TTL_MS = 15_000L // 15 seconds
        const val UNRESTRICT_CACHE_TTL_MS = 30L * 60L * 1000L // 30 minutes
        const val ACCOUNT_STATUS_CACHE_TTL_MS = 12L * 60L * 60L * 1000L // 12 hours
        private const val MAX_UNRESTRICT_CACHE = 64
        private const val MAX_TORRENTS_CACHE = 32
        private const val MAX_RESPONSE_BYTES = 4L * 1024L * 1024L
        private const val OAUTH_BASE = "https://api.real-debrid.com/oauth/v2"
        private const val API_BASE = "https://api.real-debrid.com/rest/1.0"
        private const val GRANT_TYPE_DEVICE = "http://oauth.net/grant_type/device/code"
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 20_000
        private const val CALL_TIMEOUT_MS = 30_000

        private val VIDEO_EXTENSIONS = setOf(
            "mkv", "mp4", "m4v", "avi", "mov", "ts", "m2ts", "webm", "wmv", "mpg", "mpeg"
        )
        private val HEX_HASH_REGEX = Regex("^[0-9a-fA-F]{40}$")
        private val BASE32_HASH_REGEX = Regex("^[A-Za-z2-7]{32}$")
        private val SAMPLE_REGEX = Regex("(?i)(?:^|[/\\\\._\\-\\s])sample(?:$|[/\\\\._\\-\\s])")

        /**
         * Resolved-stream cache keys. Stremio `fileIdx` is zero-based while RD file IDs are
         * one-based, so the two live in separate namespaces ("idx" vs "id"); otherwise
         * index 0 -> file ID 1 would be served for index 1. The cache is in-memory only,
         * so pre-namespace entries never exist after an update.
         */
        internal fun fileIdxCacheKey(infoHash: String, fileIdx: Int?, season: Int?, episode: Int?): String =
            "idx:${infoHash.lowercase()}:${fileIdx ?: -1}:${season ?: -1}:${episode ?: -1}"

        internal fun fileIdCacheKey(infoHash: String, fileId: Int, season: Int?, episode: Int?): String =
            "id:${infoHash.lowercase()}:$fileId:${season ?: -1}:${episode ?: -1}"

        fun magnetFromInfoHash(infoHash: String): String =
            "magnet:?xt=urn:btih:${infoHash.trim().lowercase()}"

        fun normalizeMagnetOrHash(raw: String): String {
            val clean = raw.trim()
            if (clean.isEmpty()) {
                throw IllegalArgumentException("Magnet URI or infoHash cannot be blank.")
            }
            if (clean.startsWith("magnet:", ignoreCase = true)) {
                return clean
            }
            if (HEX_HASH_REGEX.matches(clean) || BASE32_HASH_REGEX.matches(clean)) {
                return magnetFromInfoHash(clean)
            }
            throw IllegalArgumentException("Expected a magnet:?xt=... URI or a 40-char hex / 32-char base32 infoHash.")
        }

        fun selectOrderableVideoFileIds(files: List<RdTorrentFile>): List<Int> {
            val videoFiles = files.filter { isVideoPath(it.path) }
            if (videoFiles.isEmpty()) return emptyList()
            val nonSamples = videoFiles.filterNot { SAMPLE_REGEX.containsMatchIn(it.path) }
            val chosen = nonSamples.ifEmpty { videoFiles }
            return chosen.map { it.id }
        }

        internal fun parseRdError(httpCode: Int, body: String): RealDebridException {
            val trimmed = body.trimStart().removePrefix("\uFEFF").trimStart()
            val json = try {
                if (trimmed.startsWith("{")) JSONObject(trimmed) else null
            } catch (_: Throwable) {
                null
            }
            val errorCode = json?.optInt("error_code", -1)?.takeIf { it >= 0 }
            val apiMsg = json?.optString("error").orEmpty()
            val message = when (errorCode) {
                ERROR_CODE_PERMISSION_DENIED ->
                    "This Real-Debrid key is currently streaming from another network (cellular, another house, or a VPN). Stop the other stream — or add a Backup Key in Settings. (error_code: 9)"
                8 -> "Real-Debrid session expired. Please re-link your account."
                21 -> "Too many active Real-Debrid downloads."
                34 -> "Real-Debrid rate limit reached. Please try again in a moment."
                else -> apiMsg.ifBlank { "Real-Debrid request failed (HTTP $httpCode)." }
            }
            return RealDebridException(httpCode = httpCode, errorCode = errorCode, userMessage = message)
        }

        internal fun computeDaysRemaining(
            expirationIso: String,
            premiumSeconds: Long = 0L,
            nowMs: Long = System.currentTimeMillis()
        ): Int {
            if (expirationIso.isNotBlank()) {
                val parsedMs = runCatching { Instant.parse(expirationIso.trim()).toEpochMilli() }.getOrNull()
                if (parsedMs != null) {
                    val diffMs = parsedMs - nowMs
                    return if (diffMs <= 0L) 0 else (diffMs / 86_400_000L).toInt()
                }
            }
            return if (premiumSeconds > 0L) (premiumSeconds / 86_400L).toInt() else 0
        }

        /**
         * Matches the target file inside a Real-Debrid torrent:
         * 1. Exact basename match (case-insensitive) against targetFilename (tie-breaking by closest size).
         * 2. 1-based `stremioFileIdx + 1` if present and pointing to a video file (or any file when no video files exist).
         * 3. Season/episode regex match (`S0?{s}E0?{e}` or `{s}x0?{e}`) among video files when season & episode are known.
         * 4. Size match within 1% tolerance among video files.
         * 5. Largest video file fallback (or largest file if no video extension detected).
         */
        fun matchTargetFileId(
            files: List<RdTorrentFile>,
            targetFilename: String?,
            targetSizeBytes: Long?,
            stremioFileIdx: Int?,
            season: Int? = null,
            episode: Int? = null
        ): Int? {
            if (files.isEmpty()) return null

            // TV request: only files that confidently belong to the requested SxxEyy are candidates.
            // Filename / fileIdx / size hints are applied INSIDE that pool, never before it, and there
            // is no largest-file fallback: no confident match means null (callers fail the candidate).
            val isEpisodeRequest = EpisodeFileMatcher.isEpisodeRequest(season, episode)
            val pool: List<RdTorrentFile> = if (isEpisodeRequest) {
                val matches = EpisodeFileMatcher.findMatches(files, season ?: 0, episode ?: 0) { it.path }
                if (matches.isEmpty()) return null
                matches
            } else {
                files
            }

            val cleanTargetName = targetFilename
                ?.substringAfterLast('/')
                ?.substringAfterLast('\\')
                ?.trim()
                ?.takeIf { it.isNotEmpty() }

            // 1. Exact basename match
            if (cleanTargetName != null) {
                val nameMatches = pool.filter { file ->
                    val base = file.path.substringAfterLast('/').substringAfterLast('\\').trim()
                    base.equals(cleanTargetName, ignoreCase = true)
                }
                if (nameMatches.isNotEmpty()) {
                    return if (targetSizeBytes != null && targetSizeBytes > 0L) {
                        nameMatches.minByOrNull { abs(it.bytes - targetSizeBytes) }?.id
                    } else {
                        nameMatches.maxByOrNull { it.bytes }?.id
                    }
                }
            }

            val videoFiles = pool.filter { isVideoPath(it.path) }.ifEmpty { pool }

            // 2. Exact 1-based Stremio fileIdx + 1 (checked BEFORE 1% size tolerance to avoid mis-picking similarly sized episodes)
            if (stremioFileIdx != null && stremioFileIdx >= 0) {
                val oneBased = stremioFileIdx + 1
                videoFiles.firstOrNull { it.id == oneBased }?.let { return it.id }
            }

            // 3. (TV) Season/episode matching already happened above via EpisodeFileMatcher (the pool).

            // 4. Size match within 1% tolerance
            if (targetSizeBytes != null && targetSizeBytes > 0L) {
                val tolerance = (targetSizeBytes * 0.01).toLong().coerceAtLeast(1024L * 1024L)
                val closest = videoFiles.minByOrNull { abs(it.bytes - targetSizeBytes) }
                if (closest != null && abs(closest.bytes - targetSizeBytes) <= tolerance) {
                    return closest.id
                }
            }

            // 5. Largest file fallback (movies; for TV the pool only holds files of the requested episode)
            return videoFiles.maxByOrNull { it.bytes }?.id
        }

        private fun isVideoPath(path: String): Boolean {
            val ext = path.substringAfterLast('.', "").lowercase()
            return ext in VIDEO_EXTENSIONS
        }
    }
}
