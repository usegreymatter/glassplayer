package com.glassplayer.tv.hub.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.FormBody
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

/**
 * TorBox REST v1 API client backed by [HubHttpClient.shared].
 *
 * Pure JVM (zero `android.*` imports) with injectable [baseUrl] and [httpClient] for unit tests.
 */
class TorBoxClient(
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
        val torrentId: String?,
        val storedAtMs: Long
    )

    private data class TorBoxFileEntry(
        val id: Int,
        val path: String,
        val bytes: Long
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

        val cachedByHash: Map<String, List<TorBoxFileEntry>> = if (hashes.isNotEmpty()) {
            onProgress?.invoke("TorBox: checking ${hashes.size} cached stream(s)…")
            checkCachedHashes(apiKey, hashes)
        } else {
            emptyMap()
        }

        var lastFailure = "No cached TorBox stream found."
        var notProvenFallback: ResolvedStreamResult? = null

        for ((index, ranked) in candidates.withIndex()) {

            ensureActive() // Stop here if the caller timed out or cancelled during a blocking call
            val stream = ranked.stream
            if (!stream.directUrl.isNullOrBlank() && stream.infoHash.isBlank()) {
                if (StreamRanker.isExplicitlyUncachedProxy(stream)) {
                    lastFailure = "TorBox skipped uncached proxy stream ${index + 1}."
                    continue
                }
                when (val probe = DirectStreamProber.probeForResolve(stream.directUrl, DirectStreamProber.expectedFor(stream, season, episode))) {
                    is DirectStreamProber.ProbeResult.Ready -> {
                        return@withContext ResolvedStreamResult(
                            rankedStream = ranked,
                            unrestrictedLink = RdUnrestrictedLink(
                                id = "torbox_direct_$index",
                                filename = stream.filename ?: stream.title,
                                fileSize = stream.sizeBytes ?: 0L,
                                downloadUrl = probe.resolvedUrl
                            ),
                            torrentId = null
                        )
                    }
                    is DirectStreamProber.ProbeResult.UncachedPlaceholder -> {
                        lastFailure = "TorBox skipped caching stream ${index + 1} (${probe.reason})."
                        continue
                    }
                    // Not proven (timeout/unknown size) and no hash path: remember the first as a last resort and keep
                    // looking, so a proven candidate further down beats it; the bounded skip loop covers a bad one
                    is DirectStreamProber.ProbeResult.NotProven -> {
                        if (notProvenFallback == null) {
                            notProvenFallback = ResolvedStreamResult(
                                rankedStream = ranked,
                                unrestrictedLink = RdUnrestrictedLink(
                                    id = "torbox_direct_$index",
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
            if (normalizedHash !in cachedByHash) continue

            val cacheKey = "$normalizedHash:${stream.fileIdx ?: -1}:${season ?: -1}:${episode ?: -1}"
            val nowMs = System.currentTimeMillis()
            val cachedResolved = synchronized(resolvedStreamCache) {
                resolvedStreamCache[cacheKey]?.takeIf { nowMs - it.storedAtMs < RESOLVED_CACHE_TTL_MS }
            }
            if (cachedResolved != null) {
                return@withContext ResolvedStreamResult(
                    rankedStream = ranked,
                    unrestrictedLink = cachedResolved.link,
                    torrentId = cachedResolved.torrentId
                )
            }

            onProgress?.invoke("TorBox: resolving stream ${index + 1}/${candidates.size}…")
            try {
                val created = createTorrent(apiKey, RealDebridClient.magnetFromInfoHash(normalizedHash))
                val torrentId = created.torrentId
                val files = when {
                    created.files.isNotEmpty() -> created.files
                    !cachedByHash[normalizedHash].isNullOrEmpty() -> cachedByHash.getValue(normalizedHash)
                    else -> fetchTorrentFilesBestEffort(apiKey, torrentId)
                }

                val chosenFile = selectBestFile(
                    files = files,
                    targetFilename = stream.filename,
                    targetSizeBytes = stream.sizeBytes,
                    stremioFileIdx = stream.fileIdx,
                    season = season,
                    episode = episode
                )
                if (chosenFile == null && EpisodeFileMatcher.isEpisodeRequest(season, episode)) {
                    lastFailure = "TorBox stream ${index + 1} has no file for S${season}E${episode}."
                    // Only delete when the file list was actually retrieved and none matched. An empty list means
                    // metadata is (temporarily) unavailable: the torrent may well hold the episode, so keep it.
                    if (shouldDeleteTorrentAfterNoMatch(files.size)) {
                        runCatching { deleteTorrent(torrentId) }
                    } else {
                        lastFailure = "TorBox stream ${index + 1}: file list unavailable, cannot verify S${season}E${episode}."
                    }
                    continue
                }
                val fileId = chosenFile?.id ?: 0
                val downloadUrl = requestDownloadLink(apiKey, torrentId, fileId)
                val unrestricted = RdUnrestrictedLink(
                    id = "torbox_${torrentId}_$fileId",
                    filename = chosenFile?.path?.substringAfterLast('/')?.substringAfterLast('\\')
                        ?: stream.filename
                        ?: stream.title,
                    fileSize = chosenFile?.bytes ?: stream.sizeBytes ?: 0L,
                    downloadUrl = downloadUrl
                )
                synchronized(resolvedStreamCache) {
                    resolvedStreamCache[cacheKey] = CachedStreamEntry(unrestricted, torrentId, System.currentTimeMillis())
                }
                return@withContext ResolvedStreamResult(
                    rankedStream = ranked,
                    unrestrictedLink = unrestricted,
                    torrentId = torrentId
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: DebridException) {
                if (e.httpCode == 401 || e.httpCode == 429 || e.isSingleIpViolation) {
                    throw e
                }
                lastFailure = e.message ?: "TorBox failed to resolve stream ${index + 1}."
            } catch (t: Throwable) {
                lastFailure = t.message ?: "TorBox failed to resolve stream ${index + 1}."
            }
        }

        notProvenFallback?.let { return@withContext it }
        throw DebridException(404, false, lastFailure)
    }

    override suspend fun orderMagnet(magnetOrHash: String): Result<RdTorrent> = withContext(Dispatchers.IO) {
        try {
            val apiKey = requireApiKey()
            val magnetUri = RealDebridClient.normalizeMagnetOrHash(magnetOrHash)
            val created = createTorrent(apiKey, magnetUri)
            val hash = created.hash.ifBlank {
                magnetOrHash.trim().removePrefix("magnet:?xt=urn:btih:").substringBefore('&').lowercase()
            }
            Result.success(
                RdTorrent(
                    id = created.torrentId,
                    filename = created.name.ifBlank { hash },
                    hash = hash,
                    bytes = created.files.sumOf { it.bytes },
                    status = if (created.cached) "downloaded" else "queued",
                    progress = if (created.cached) 100.0 else 0.0,
                    files = created.files.map { RdTorrentFile(id = it.id, path = it.path, bytes = it.bytes, selected = true) }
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
        val safeLimit = limit.coerceIn(1, 100)
        val offset = ((page - 1).coerceAtLeast(0)) * safeLimit
        val url = "$cleanBaseUrl/torrents/mylist?bypass_cache=$forceRefresh&offset=$offset&limit=$safeLimit"
        val json = executeJsonRequest("GET", url, apiKey)
        val dataArr = json.optJSONArray("data") ?: return@withContext emptyList()
        buildList(dataArr.length()) {
            for (i in 0 until dataArr.length()) {
                val obj = dataArr.optJSONObject(i) ?: continue
                add(parseTorrent(obj))
            }
        }
    }

    override suspend fun getTorrentDetails(torrentId: String): Result<RdTorrentDetails> = withContext(Dispatchers.IO) {
        try {
            val apiKey = requireApiKey()
            val cleanId = torrentId.trim()
            if (cleanId.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("Torrent ID cannot be blank."))
            }
            val url = "$cleanBaseUrl/torrents/mylist?id=${encodeParam(cleanId)}&bypass_cache=true"
            val json = executeJsonRequest("GET", url, apiKey)
            val obj = extractTorrentObject(json.opt("data"), cleanId)
                ?: return@withContext Result.failure(DebridException(404, false, "TorBox torrent $cleanId not found."))
            val torrent = parseTorrent(obj)
            val videoFiles = torrent.files.filter { isVideoPath(it.path) }.ifEmpty { torrent.files }
            val links = videoFiles.map { file -> "torbox:${torrent.id}:${file.id}" }
            val mappedFiles = videoFiles.mapIndexed { idx, file ->
                file.copy(linkIndex = idx)
            }
            Result.success(
                RdTorrentDetails(
                    id = torrent.id,
                    filename = torrent.filename,
                    status = torrent.status,
                    progress = torrent.progress.toInt().coerceIn(0, 100),
                    files = mappedFiles,
                    links = links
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
            if (clean.startsWith("torbox:", ignoreCase = true)) {
                val apiKey = requireApiKey()
                val parts = clean.split(':')
                if (parts.size < 3) {
                    return@withContext Result.failure(IllegalArgumentException("Invalid TorBox link token."))
                }
                val torrentId = parts[1]
                val fileId = parts[2].toIntOrNull() ?: 0
                return@withContext Result.success(requestDownloadLink(apiKey, torrentId, fileId))
            }
            if (clean.startsWith("http://", ignoreCase = true) || clean.startsWith("https://", ignoreCase = true)) {
                return@withContext Result.success(clean)
            }
            Result.failure(IllegalArgumentException("Unsupported TorBox link format."))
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
        synchronized(resolvedStreamCache) {
            resolvedStreamCache.entries.removeAll { it.value.torrentId == cleanId }
        }
        try {
            val payload = JSONObject().apply {
                val numericId = cleanId.toLongOrNull()
                if (numericId != null) put("torrent_id", numericId) else put("torrent_id", cleanId)
                put("operation", "delete")
            }
            executeJsonRequest(
                method = "POST",
                url = "$cleanBaseUrl/torrents/controltorrent",
                apiKey = apiKey,
                jsonBody = payload.toString()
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

    private data class CreateTorrentResult(
        val torrentId: String,
        val hash: String,
        val name: String,
        val cached: Boolean,
        val files: List<TorBoxFileEntry>
    )

    private fun checkCachedHashes(apiKey: String, hashes: List<String>): Map<String, List<TorBoxFileEntry>> {
        val hashParam = hashes.joinToString(",") { encodeParam(it) }
        val url = "$cleanBaseUrl/torrents/checkcached?hash=$hashParam&format=list&list_files=true"
        val json = executeJsonRequest("GET", url, apiKey)
        val data = json.opt("data") ?: return emptyMap()
        val result = LinkedHashMap<String, List<TorBoxFileEntry>>()

        when (data) {
            is JSONArray -> {
                for (i in 0 until data.length()) {
                    val obj = data.optJSONObject(i) ?: continue
                    val hash = obj.optString("hash").trim().lowercase()
                    if (hash.isNotEmpty()) {
                        result[hash] = parseTorBoxFiles(obj.optJSONArray("files"))
                    }
                }
            }
            is JSONObject -> {
                val keys = data.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val obj = data.optJSONObject(key)
                    if (obj != null) {
                        val hash = obj.optString("hash", key).trim().lowercase()
                        if (hash.isNotEmpty()) {
                            result[hash] = parseTorBoxFiles(obj.optJSONArray("files"))
                        }
                    } else if (data.optBoolean(key, false)) {
                        result[key.trim().lowercase()] = emptyList()
                    }
                }
            }
        }
        return result
    }

    private fun createTorrent(apiKey: String, magnetUri: String): CreateTorrentResult {
        val json = executeJsonRequest(
            method = "POST",
            url = "$cleanBaseUrl/torrents/createtorrent",
            apiKey = apiKey,
            formBody = mapOf("magnet" to magnetUri)
        )
        val data = json.optJSONObject("data")
            ?: throw DebridException(502, false, "TorBox createtorrent returned no data.")
        val torrentId = when {
            data.has("torrent_id") && !data.isNull("torrent_id") -> data.opt("torrent_id")?.toString().orEmpty()
            data.has("id") && !data.isNull("id") -> data.opt("id")?.toString().orEmpty()
            else -> ""
        }.trim()
        if (torrentId.isEmpty()) {
            throw DebridException(502, false, "TorBox createtorrent did not return a torrent_id.")
        }
        val detail = json.optString("detail").lowercase()
        return CreateTorrentResult(
            torrentId = torrentId,
            hash = data.optString("hash").trim().lowercase(),
            name = data.optString("name"),
            cached = detail.contains("cached") || data.optBoolean("cached", false),
            files = parseTorBoxFiles(data.optJSONArray("files"))
        )
    }

    private fun fetchTorrentFilesBestEffort(apiKey: String, torrentId: String): List<TorBoxFileEntry> {
        return try {
            val url = "$cleanBaseUrl/torrents/mylist?id=${encodeParam(torrentId)}&bypass_cache=true"
            val json = executeJsonRequest("GET", url, apiKey)
            val obj = extractTorrentObject(json.opt("data"), torrentId) ?: return emptyList()
            parseTorBoxFiles(obj.optJSONArray("files"))
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun requestDownloadLink(apiKey: String, torrentId: String, fileId: Int): String {
        val url = "$cleanBaseUrl/torrents/requestdl?token=${encodeParam(apiKey)}&torrent_id=${encodeParam(torrentId)}&file_id=$fileId"
        val json = executeJsonRequest("GET", url, apiKey)
        val rawData = json.opt("data")
        val downloadUrl = when (rawData) {
            is String -> rawData.trim()
            is JSONObject -> rawData.optString("url").ifBlank { rawData.optString("download") }.trim()
            else -> ""
        }
        if (downloadUrl.isEmpty()) {
            throw DebridException(502, false, "TorBox requestdl returned an empty download URL.")
        }
        return downloadUrl
    }

    private fun selectBestFile(
        files: List<TorBoxFileEntry>,
        targetFilename: String?,
        targetSizeBytes: Long?,
        stremioFileIdx: Int?,
        season: Int?,
        episode: Int?
    ): TorBoxFileEntry? {
        if (files.isEmpty()) return null
        val rdFiles = files.mapIndexed { idx, entry ->
            RdTorrentFile(
                id = idx + 1,
                path = entry.path,
                bytes = entry.bytes,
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
        ) ?: return if (EpisodeFileMatcher.isEpisodeRequest(season, episode)) null else files.maxByOrNull { it.bytes }
        return files.getOrNull(matchedOneBased - 1)
            ?: if (EpisodeFileMatcher.isEpisodeRequest(season, episode)) null else files.maxByOrNull { it.bytes }
    }

    private fun parseTorBoxFiles(arr: JSONArray?): List<TorBoxFileEntry> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = if (obj.has("id") && !obj.isNull("id")) obj.optInt("id", i) else i
                val path = obj.optString("name").ifBlank { obj.optString("short_name") }
                val size = obj.optLong("size", 0L)
                add(TorBoxFileEntry(id = id, path = path, bytes = size))
            }
        }
    }

    private fun parseTorrent(obj: JSONObject): RdTorrent {
        val id = if (obj.has("id") && !obj.isNull("id")) obj.opt("id")?.toString().orEmpty() else ""
        val files = parseTorBoxFiles(obj.optJSONArray("files")).map {
            RdTorrentFile(id = it.id, path = it.path, bytes = it.bytes, selected = true)
        }
        val rawState = obj.optString("download_state").lowercase()
        val isDownloaded = obj.optBoolean("download_finished", false) ||
            obj.optBoolean("cached", false) ||
            rawState == "cached" ||
            rawState == "completed" ||
            rawState == "uploading" ||
            rawState == "seeding"
        val rawProgress = obj.optDouble("progress", if (isDownloaded) 1.0 else 0.0)
        val pctProgress = if (rawProgress in 0.0..1.0) rawProgress * 100.0 else rawProgress
        return RdTorrent(
            id = id,
            filename = obj.optString("name"),
            hash = obj.optString("hash").lowercase(),
            bytes = obj.optLong("size", 0L),
            status = if (isDownloaded) "downloaded" else rawState.ifBlank { "queued" },
            progress = pctProgress.coerceIn(0.0, 100.0),
            links = files.map { "torbox:$id:${it.id}" },
            files = files,
            added = obj.optString("created_at").takeIf { it.isNotBlank() && it != "null" }
        )
    }

    private fun extractTorrentObject(data: Any?, torrentId: String): JSONObject? = when (data) {
        is JSONObject -> data
        is JSONArray -> {
            var found: JSONObject? = null
            for (i in 0 until data.length()) {
                val obj = data.optJSONObject(i) ?: continue
                val id = if (obj.has("id") && !obj.isNull("id")) obj.opt("id")?.toString().orEmpty() else ""
                if (id == torrentId) {
                    found = obj
                    break
                }
            }
            found ?: data.optJSONObject(0)
        }
        else -> null
    }

    private fun executeJsonRequest(
        method: String,
        url: String,
        apiKey: String,
        formBody: Map<String, String>? = null,
        jsonBody: String? = null
    ): JSONObject {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("Authorization", "Bearer $apiKey")

        val body = when {
            formBody != null -> FormBody.Builder().apply {
                for ((k, v) in formBody) add(k, v)
            }.build()
            jsonBody != null -> jsonBody.toRequestBody(JSON_MEDIA_TYPE)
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
                val detail = json?.optString("detail")?.takeIf { it.isNotBlank() && it != "null" }
                    ?: json?.optString("error")?.takeIf { it.isNotBlank() && it != "null" }
                    ?: "TorBox request failed (HTTP $code)."
                throw DebridException(code, false, detail)
            }
            if (json == null) {
                throw IOException("TorBox returned invalid JSON response.")
            }
            if (json.has("success") && !json.optBoolean("success", true)) {
                val detail = json.optString("detail").takeIf { it.isNotBlank() && it != "null" }
                    ?: json.optString("error").takeIf { it.isNotBlank() && it != "null" }
                    ?: "TorBox API returned an error."
                val mappedCode = if (json.optString("error").contains("AUTH", ignoreCase = true)) 401 else code
                throw DebridException(mappedCode, false, detail)
            }
            return json
        }
    }

    private fun currentApiKey(): String? = apiKeyProvider()?.trim()?.takeIf { it.isNotEmpty() }

    private fun requireApiKey(): String =
        currentApiKey() ?: throw DebridException(401, false, "TorBox API key is not configured.")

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
        /** Delete a just-created torrent only when files were listed (non-empty) and none matched the episode. */
        internal fun shouldDeleteTorrentAfterNoMatch(listedFileCount: Int): Boolean = listedFileCount > 0

        const val DEFAULT_BASE_URL = "https://api.torbox.app/v1/api"
        private const val CONNECT_TIMEOUT_MS = 10_000L
        private const val READ_TIMEOUT_MS = 20_000L
        private const val CALL_TIMEOUT_MS = 30_000L
        private const val MAX_RESPONSE_BYTES = 4L * 1024L * 1024L
        private const val MAX_CACHE_ENTRIES = 64
        private const val RESOLVED_CACHE_TTL_MS = 30L * 60L * 1000L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val VIDEO_EXTENSIONS = setOf(
            "mkv", "mp4", "m4v", "avi", "mov", "ts", "m2ts", "webm", "wmv", "mpg", "mpeg"
        )
    }
}
