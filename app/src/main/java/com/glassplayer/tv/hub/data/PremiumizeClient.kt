package com.glassplayer.tv.hub.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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
import java.util.concurrent.TimeUnit

/**
 * Premiumize.me REST API client backed by [HubHttpClient.shared].
 *
 * Pure JVM (zero `android.*` imports) with injectable [baseUrl] and [httpClient] for unit tests.
 */
class PremiumizeClient(
    private val apiKeyProvider: () -> String?,
    private val baseUrl: String = DEFAULT_BASE_URL,
    httpClient: OkHttpClient? = null
) : DebridProvider {

    private val cleanBaseUrl: String = baseUrl.trimEnd('/')

    private val client: OkHttpClient = (httpClient ?: HubHttpClient.shared)
        .newBuilder()
        .cache(null)
        .connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

    private data class CachedStreamEntry(
        val link: RdUnrestrictedLink,
        val storedAtMs: Long
    )

    private data class DirectDlFileItem(
        val path: String,
        val size: Long,
        val link: String,
        val streamLink: String?
    )

    private val resolvedStreamCache = object : LinkedHashMap<String, CachedStreamEntry>(MAX_CACHE_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedStreamEntry>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    override suspend fun resolveBestCachedStream(
        rankedStreams: List<RankedStream>,
        maxAttempts: Int,
        season: Int?,
        episode: Int?,
        onProgress: ((String) -> Unit)?
    ): ResolvedStreamResult = withContext(Dispatchers.IO) {
        if (rankedStreams.isEmpty()) {
            throw DebridException(404, false, "No streams available to resolve.")
        }

        val apiKey = requireApiKey()
        val candidates = rankedStreams.take(maxAttempts.coerceAtLeast(1))

        val hashes = candidates
            .mapNotNull { it.stream.infoHash.trim().lowercase().takeIf(String::isNotEmpty) }
            .distinct()

        val cachedHashes: Set<String> = if (hashes.isNotEmpty()) {
            onProgress?.invoke("Premiumize: checking ${hashes.size} cached stream(s)…")
            checkCachedHashes(apiKey, hashes)
        } else {
            emptySet()
        }

        var lastFailure = "No cached Premiumize stream found."
        var notProvenFallback: ResolvedStreamResult? = null

        for ((index, ranked) in candidates.withIndex()) {

            ensureActive() // Stop here if the caller timed out or cancelled during a blocking call
            val stream = ranked.stream
            if (!stream.directUrl.isNullOrBlank() && stream.infoHash.isBlank()) {
                if (StreamRanker.isExplicitlyUncachedProxy(stream)) {
                    lastFailure = "Premiumize skipped uncached proxy stream ${index + 1}."
                    continue
                }
                when (val probe = DirectStreamProber.probeForResolve(stream.directUrl, DirectStreamProber.expectedFor(stream, season, episode))) {
                    is DirectStreamProber.ProbeResult.Ready -> {
                        return@withContext ResolvedStreamResult(
                            rankedStream = ranked,
                            unrestrictedLink = RdUnrestrictedLink(
                                id = "pm_direct_$index",
                                filename = stream.filename ?: stream.title,
                                fileSize = stream.sizeBytes ?: 0L,
                                downloadUrl = probe.resolvedUrl
                            ),
                            torrentId = null
                        )
                    }
                    is DirectStreamProber.ProbeResult.UncachedPlaceholder -> {
                        lastFailure = "Premiumize skipped caching stream ${index + 1} (${probe.reason})."
                        continue
                    }
                    // Not proven (timeout/unknown size) and no hash path: remember the first as a last resort and keep
                    // looking, so a proven candidate further down beats it; the bounded skip loop covers a bad one
                    is DirectStreamProber.ProbeResult.NotProven -> {
                        if (notProvenFallback == null) {
                            notProvenFallback = ResolvedStreamResult(
                                rankedStream = ranked,
                                unrestrictedLink = RdUnrestrictedLink(
                                    id = "pm_direct_$index",
                                    filename = stream.filename ?: stream.title,
                                    fileSize = stream.sizeBytes ?: 0L,
                                    downloadUrl = probe.url
                                ),
                                torrentId = null
                            )
                        }
                        continue
                    }
                }
            }

            val normalizedHash = stream.infoHash.trim().lowercase()
            if (normalizedHash.isEmpty()) continue
            if (normalizedHash !in cachedHashes) continue

            val cacheKey = "$normalizedHash:${stream.fileIdx ?: -1}:${season ?: -1}:${episode ?: -1}"
            val nowMs = System.currentTimeMillis()
            val cachedResolved = synchronized(resolvedStreamCache) {
                resolvedStreamCache[cacheKey]?.takeIf { nowMs - it.storedAtMs < RESOLVED_CACHE_TTL_MS }
            }
            if (cachedResolved != null) {
                return@withContext ResolvedStreamResult(
                    rankedStream = ranked,
                    unrestrictedLink = cachedResolved.link,
                    torrentId = null
                )
            }

            onProgress?.invoke("Premiumize: resolving stream ${index + 1}/${candidates.size}…")
            try {
                val magnetUri = RealDebridClient.magnetFromInfoHash(normalizedHash)
                val json = executeJsonRequest(
                    method = "POST",
                    url = "$cleanBaseUrl/transfer/directdl",
                    formBody = mapOf(
                        "apikey" to apiKey,
                        "src" to magnetUri
                    )
                )
                val contentItems = parseDirectDlItems(json.optJSONArray("content"))
                val unrestricted = if (contentItems.isNotEmpty()) {
                    val chosen = selectBestDirectDlItem(
                        items = contentItems,
                        targetFilename = stream.filename,
                        targetSizeBytes = stream.sizeBytes,
                        stremioFileIdx = stream.fileIdx,
                        season = season,
                        episode = episode
                    ) ?: if (EpisodeFileMatcher.isEpisodeRequest(season, episode)) {
                        throw DebridException(404, false, "Premiumize stream ${index + 1} has no file for S${season}E${episode}.")
                    } else {
                        contentItems.first()
                    }
                    val url = chosen.link.ifBlank { chosen.streamLink.orEmpty() }
                    if (url.isBlank()) {
                        throw DebridException(502, false, "Premiumize directdl returned an empty file URL.")
                    }
                    RdUnrestrictedLink(
                        id = "pm_${normalizedHash.take(8)}_${chosen.path.hashCode()}",
                        filename = chosen.path.substringAfterLast('/').substringAfterLast('\\')
                            .ifBlank { stream.filename ?: stream.title },
                        fileSize = chosen.size,
                        downloadUrl = url
                    )
                } else {
                    val location = json.optString("location").trim()
                    if (location.isEmpty()) {
                        throw DebridException(404, false, "Premiumize directdl returned no playable files.")
                    }
                    // Location-only response: the returned file must still be the requested episode.
                    if (season != null && episode != null && EpisodeFileMatcher.isEpisodeRequest(season, episode)) {
                        val actualName = json.optString("filename").trim()
                            .ifBlank { filenameFromUrl(location) }
                        if (!EpisodeFileMatcher.matchesSingleFile(actualName, season, episode)) {
                            throw DebridException(404, false, "Premiumize stream ${index + 1} returned a file that is not S${season}E${episode}.")
                        }
                    }
                    RdUnrestrictedLink(
                        id = "pm_${normalizedHash.take(8)}",
                        filename = json.optString("filename").ifBlank { stream.filename ?: stream.title },
                        fileSize = json.optLong("filesize", stream.sizeBytes ?: 0L),
                        downloadUrl = location
                    )
                }

                synchronized(resolvedStreamCache) {
                    resolvedStreamCache[cacheKey] = CachedStreamEntry(unrestricted, System.currentTimeMillis())
                }
                return@withContext ResolvedStreamResult(
                    rankedStream = ranked,
                    unrestrictedLink = unrestricted,
                    torrentId = null
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: DebridException) {
                if (e.httpCode == 401 || e.httpCode == 429 || e.isSingleIpViolation) {
                    throw e
                }
                lastFailure = e.message ?: "Premiumize failed to resolve stream ${index + 1}."
            } catch (t: Throwable) {
                lastFailure = t.message ?: "Premiumize failed to resolve stream ${index + 1}."
            }
        }

        notProvenFallback?.let { return@withContext it }
        throw DebridException(404, false, lastFailure)
    }

    override suspend fun orderMagnet(magnetOrHash: String): Result<RdTorrent> = withContext(Dispatchers.IO) {
        try {
            val apiKey = requireApiKey()
            val magnetUri = RealDebridClient.normalizeMagnetOrHash(magnetOrHash)
            val json = executeJsonRequest(
                method = "POST",
                url = "$cleanBaseUrl/transfer/create",
                formBody = mapOf(
                    "apikey" to apiKey,
                    "src" to magnetUri
                )
            )
            val id = json.optString("id").trim()
            val name = json.optString("name").ifBlank { magnetOrHash }
            val hash = magnetOrHash.trim().removePrefix("magnet:?xt=urn:btih:").substringBefore('&').lowercase()
            Result.success(
                RdTorrent(
                    id = id,
                    filename = name,
                    hash = hash,
                    bytes = 0L,
                    status = "queued",
                    progress = 0.0
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override suspend fun getTorrents(
        limit: Int,
        page: Int,
        forceRefresh: Boolean
    ): List<RdTorrent> = withContext(Dispatchers.IO) {
        val apiKey = currentApiKey() ?: return@withContext emptyList()
        val url = "$cleanBaseUrl/transfer/list?apikey=${encodeParam(apiKey)}"
        val json = executeJsonRequest("GET", url)
        val arr = json.optJSONArray("transfers") ?: return@withContext emptyList()
        val all = buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                add(parseTransfer(obj))
            }
        }
        val safeLimit = limit.coerceIn(1, 100)
        val fromIdx = ((page - 1).coerceAtLeast(0)) * safeLimit
        if (fromIdx >= all.size) emptyList() else all.subList(fromIdx, (fromIdx + safeLimit).coerceAtMost(all.size))
    }

    override suspend fun getTorrentDetails(torrentId: String): Result<RdTorrentDetails> = withContext(Dispatchers.IO) {
        try {
            val apiKey = requireApiKey()
            val cleanId = torrentId.trim()
            if (cleanId.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("Torrent ID cannot be blank."))
            }
            val listUrl = "$cleanBaseUrl/transfer/list?apikey=${encodeParam(apiKey)}"
            val json = executeJsonRequest("GET", listUrl)
            val arr = json.optJSONArray("transfers")
            var match: JSONObject? = null
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    if (obj.optString("id") == cleanId) {
                        match = obj
                        break
                    }
                }
            }
            val transfer = match ?: return@withContext Result.failure(
                DebridException(404, false, "Premiumize transfer $cleanId not found.")
            )
            val parsed = parseTransfer(transfer)
            val folderId = transfer.optString("folder_id").takeIf { it.isNotBlank() && it != "null" }
            val fileId = transfer.optString("file_id").takeIf { it.isNotBlank() && it != "null" }
            val items = when {
                folderId != null -> fetchFolderItemsBestEffort(apiKey, folderId)
                fileId != null -> fetchSingleFileItemBestEffort(apiKey, fileId, parsed.filename)
                else -> emptyList()
            }
            val videoItems = items.filter { isVideoPath(it.path) }.ifEmpty { items }
            val files = videoItems.mapIndexed { idx, item ->
                RdTorrentFile(
                    id = idx + 1,
                    path = item.path,
                    bytes = item.size,
                    selected = true,
                    linkIndex = idx
                )
            }
            Result.success(
                RdTorrentDetails(
                    id = parsed.id,
                    filename = parsed.filename,
                    status = parsed.status,
                    progress = parsed.progress.toInt().coerceIn(0, 100),
                    files = files,
                    links = videoItems.map { it.link }
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override suspend fun unrestrictDirectLink(link: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val clean = link.trim()
            if (clean.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("Link is empty."))
            }
            if (clean.startsWith("https://", ignoreCase = true) || clean.startsWith("http://", ignoreCase = true)) {
                return@withContext Result.success(clean)
            }
            val apiKey = requireApiKey()
            val json = executeJsonRequest(
                method = "POST",
                url = "$cleanBaseUrl/transfer/directdl",
                formBody = mapOf(
                    "apikey" to apiKey,
                    "src" to clean
                )
            )
            val location = json.optString("location").trim()
            if (location.isNotEmpty()) {
                return@withContext Result.success(location)
            }
            val firstLink = parseDirectDlItems(json.optJSONArray("content")).firstOrNull()?.link.orEmpty()
            if (firstLink.isNotEmpty()) {
                return@withContext Result.success(firstLink)
            }
            Result.failure(DebridException(502, false, "Premiumize did not return a direct link."))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override suspend fun deleteTorrent(torrentId: String): Unit = withContext(NonCancellable + Dispatchers.IO) {
        val apiKey = currentApiKey() ?: return@withContext
        val cleanId = torrentId.trim()
        if (cleanId.isEmpty()) return@withContext
        try {
            executeJsonRequest(
                method = "POST",
                url = "$cleanBaseUrl/transfer/delete",
                formBody = mapOf(
                    "apikey" to apiKey,
                    "id" to cleanId
                )
            )
        } catch (_: Throwable) {
            // Best-effort cleanup
        }
        Unit
    }

    override fun invalidateResolvedLink(downloadUrl: String) {
        synchronized(resolvedStreamCache) {
            resolvedStreamCache.values.removeAll { it.link.downloadUrl == downloadUrl }
        }
    }

    override fun clearAllCaches() {
        synchronized(resolvedStreamCache) {
            resolvedStreamCache.clear()
        }
    }

    private fun checkCachedHashes(apiKey: String, hashes: List<String>): Set<String> {
        val itemsQuery = hashes.joinToString("&") { "items[]=${encodeParam(it)}" }
        val url = "$cleanBaseUrl/cache/check?apikey=${encodeParam(apiKey)}&$itemsQuery"
        val json = executeJsonRequest("GET", url)
        val responseArr = json.optJSONArray("response") ?: return emptySet()
        val cached = LinkedHashSet<String>()
        val count = minOf(hashes.size, responseArr.length())
        for (i in 0 until count) {
            if (responseArr.optBoolean(i, false)) {
                cached.add(hashes[i])
            }
        }
        return cached
    }

    private fun fetchFolderItemsBestEffort(apiKey: String, folderId: String): List<DirectDlFileItem> {
        return try {
            val url = "$cleanBaseUrl/folder/list?apikey=${encodeParam(apiKey)}&id=${encodeParam(folderId)}"
            val json = executeJsonRequest("GET", url)
            val arr = json.optJSONArray("content") ?: return emptyList()
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val link = obj.optString("link").trim()
                    val streamLink = obj.optString("stream_link").takeIf { it.isNotBlank() && it != "null" }
                    val resolvedLink = link.ifBlank { streamLink.orEmpty() }
                    if (resolvedLink.isEmpty()) continue
                    add(
                        DirectDlFileItem(
                            path = obj.optString("name"),
                            size = obj.optLong("size", 0L),
                            link = resolvedLink,
                            streamLink = streamLink
                        )
                    )
                }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun fetchSingleFileItemBestEffort(
        apiKey: String,
        fileId: String,
        fallbackName: String
    ): List<DirectDlFileItem> {
        return try {
            val url = "$cleanBaseUrl/item/details?apikey=${encodeParam(apiKey)}&id=${encodeParam(fileId)}"
            val json = executeJsonRequest("GET", url)
            val link = json.optString("link").trim()
            val streamLink = json.optString("stream_link").takeIf { it.isNotBlank() && it != "null" }
            val resolvedLink = link.ifBlank { streamLink.orEmpty() }
            if (resolvedLink.isEmpty()) return emptyList()
            listOf(
                DirectDlFileItem(
                    path = json.optString("name").ifBlank { fallbackName },
                    size = json.optLong("size", 0L),
                    link = resolvedLink,
                    streamLink = streamLink
                )
            )
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun parseDirectDlItems(arr: JSONArray?): List<DirectDlFileItem> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val link = obj.optString("link").trim()
                val streamLink = obj.optString("stream_link").takeIf { it.isNotBlank() && it != "null" }
                if (link.isEmpty() && streamLink.isNullOrEmpty()) continue
                add(
                    DirectDlFileItem(
                        path = obj.optString("path").ifBlank { obj.optString("name") },
                        size = obj.optLong("size", 0L),
                        link = link,
                        streamLink = streamLink
                    )
                )
            }
        }
    }

    private fun selectBestDirectDlItem(
        items: List<DirectDlFileItem>,
        targetFilename: String?,
        targetSizeBytes: Long?,
        stremioFileIdx: Int?,
        season: Int?,
        episode: Int?
    ): DirectDlFileItem? {
        if (items.isEmpty()) return null
        val rdFiles = items.mapIndexed { idx, item ->
            RdTorrentFile(
                id = idx + 1,
                path = item.path,
                bytes = item.size,
                selected = true
            )
        }
        val matchedOneBased = RealDebridClient.matchTargetFileId(
            files = rdFiles,
            targetFilename = targetFilename,
            targetSizeBytes = targetSizeBytes,
            stremioFileIdx = stremioFileIdx,
            season = season,
            episode = episode
        ) ?: return if (EpisodeFileMatcher.isEpisodeRequest(season, episode)) null else items.maxByOrNull { it.size }
        return items.getOrNull(matchedOneBased - 1)
            ?: if (EpisodeFileMatcher.isEpisodeRequest(season, episode)) null else items.maxByOrNull { it.size }
    }

    private fun parseTransfer(obj: JSONObject): RdTorrent {
        val rawStatus = obj.optString("status").lowercase()
        val isFinished = rawStatus == "finished" || rawStatus == "seeding"
        val rawProgress = obj.optDouble("progress", if (isFinished) 1.0 else 0.0)
        val pctProgress = if (rawProgress in 0.0..1.0) rawProgress * 100.0 else rawProgress
        return RdTorrent(
            id = obj.optString("id"),
            filename = obj.optString("name"),
            hash = obj.optString("src").substringAfter("btih:", "").substringBefore('&').lowercase(),
            bytes = 0L,
            status = if (isFinished) "downloaded" else rawStatus.ifBlank { "queued" },
            progress = pctProgress.coerceIn(0.0, 100.0)
        )
    }

    private fun executeJsonRequest(
        method: String,
        url: String,
        formBody: Map<String, String>? = null
    ): JSONObject {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json")

        val body = when {
            formBody != null -> FormBody.Builder().apply {
                for ((k, v) in formBody) add(k, v)
            }.build()
            method.equals("POST", ignoreCase = true) || method.equals("PUT", ignoreCase = true) ->
                ByteArray(0).toRequestBody(null)
            else -> null
        }

        val request = builder.method(method.uppercase(), body).build()
        client.newCall(request).execute().use { resp ->
            val code = resp.code
            val raw = readBoundedBody(resp)
            val json = parseJsonObjectOrNull(raw)
            if (code !in 200..299) {
                val msg = json?.optString("message")?.takeIf { it.isNotBlank() }
                    ?: "Premiumize request failed (HTTP $code)."
                throw DebridException(code, false, msg)
            }
            if (json == null) {
                throw IOException("Premiumize returned invalid JSON response.")
            }
            if (json.optString("status").equals("error", ignoreCase = true)) {
                val msg = json.optString("message").takeIf { it.isNotBlank() }
                    ?: "Premiumize API returned an error."
                val mappedCode = if (msg.contains("not logged in", ignoreCase = true) ||
                    msg.contains("apikey", ignoreCase = true) ||
                    msg.contains("customer", ignoreCase = true)
                ) 401 else code
                throw DebridException(mappedCode, false, msg)
            }
            return json
        }
    }

    private fun currentApiKey(): String? = apiKeyProvider()?.trim()?.takeIf { it.isNotEmpty() }

    private fun requireApiKey(): String =
        currentApiKey() ?: throw DebridException(401, false, "Premiumize API key is not configured.")

    private fun readBoundedBody(resp: Response): String {
        if (resp.body == null) return ""
        return resp.peekBody(MAX_RESPONSE_BYTES).string()
    }

    private fun parseJsonObjectOrNull(raw: String): JSONObject? {
        val trimmed = raw.trimStart().removePrefix("\uFEFF").trimStart()
        if (!trimmed.startsWith("{")) return null
        return try {
            JSONObject(trimmed)
        } catch (_: Throwable) {
            null
        }
    }

    private fun encodeParam(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun isVideoPath(path: String): Boolean {
        val ext = path.substringAfterLast('.', "").lowercase()
        return ext in VIDEO_EXTENSIONS
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://www.premiumize.me/api"

        /**
         * Last path segment of [url], percent-decoded (UTF-8) so "Show%20S01E01.mkv" is matched as
         * "Show S01E01.mkv". `+` is kept literal (path, not form encoding); malformed escapes fall back to the raw name.
         */
        internal fun filenameFromUrl(url: String): String {
            val raw = url.substringBefore('#').substringBefore('?').substringAfterLast('/')
            return try {
                java.net.URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8")
            } catch (_: IllegalArgumentException) {
                raw
            }
        }
        private const val CONNECT_TIMEOUT_MS = 10_000L
        private const val READ_TIMEOUT_MS = 20_000L
        private const val CALL_TIMEOUT_MS = 30_000L
        private const val MAX_RESPONSE_BYTES = 4L * 1024L * 1024L
        private const val MAX_CACHE_ENTRIES = 64
        private const val RESOLVED_CACHE_TTL_MS = 30L * 60L * 1000L
        private val VIDEO_EXTENSIONS = setOf(
            "mkv", "mp4", "m4v", "avi", "mov", "ts", "m2ts", "webm", "wmv", "mpg", "mpeg"
        )
    }
}
