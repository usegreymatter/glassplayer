package com.glassplayer.tv.hub.data

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject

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
    private val client: OkHttpClient = buildDebridHttpClient(httpClient)
    private val resolvedStreamCache = DebridResolvedStreamCache()

    private data class TorBoxFileEntry(val id: Int, val path: String, val bytes: Long)
    private data class CreateTorrentResult(
        val torrentId: String,
        val hash: String,
        val name: String,
        val cached: Boolean,
        val files: List<TorBoxFileEntry>
    )

    override suspend fun resolveBestCachedStream(
        rankedStreams: List<RankedStream>,
        maxAttempts: Int,
        season: Int?,
        episode: Int?,
        onProgress: ((String) -> Unit)?
    ): ResolvedStreamResult = withContext(Dispatchers.IO) {
        if (rankedStreams.isEmpty()) throw DebridException(404, false, "No streams available to resolve.")

        val apiKey = requireDebridApiKey(apiKeyProvider, "TorBox")
        val candidates = rankedStreams.take(maxAttempts.coerceAtLeast(1))
        val hashes = candidates.mapNotNull { it.stream.infoHash.trim().lowercase().takeIf(String::isNotEmpty) }.distinct()
        val cachedByHash: Map<String, List<TorBoxFileEntry>> = if (hashes.isNotEmpty()) {
            onProgress?.invoke("TorBox: checking ${hashes.size} cached stream(s)…")
            checkCachedHashes(apiKey, hashes)
        } else emptyMap()

        var lastFailure = "No cached TorBox stream found."
        var notProvenFallback: ResolvedStreamResult? = null

        for ((index, ranked) in candidates.withIndex()) {
            ensureActive()
            val stream = ranked.stream
            when (val direct = evaluateDirectStreamCandidate("TorBox", "torbox_direct_$index", index, ranked, season, episode, onlyWhenNoHash = true)) {
                is DirectStreamCandidateOutcome.Ready -> return@withContext direct.result
                is DirectStreamCandidateOutcome.SkipCandidate -> {
                    if (direct.fallback != null && notProvenFallback == null) notProvenFallback = direct.fallback
                    if (direct.failureMessage.isNotEmpty()) lastFailure = direct.failureMessage
                    continue
                }
                else -> Unit
            }

            val normalizedHash = stream.infoHash.trim().lowercase()
            if (normalizedHash.isEmpty() || normalizedHash !in cachedByHash) continue

            val cacheKey = "$normalizedHash:${stream.fileIdx ?: -1}:${season ?: -1}:${episode ?: -1}"
            resolvedStreamCache.get(cacheKey)?.let { cached ->
                return@withContext ResolvedStreamResult(ranked, cached.link, cached.torrentId)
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

                val chosenFile = selectBestDebridFile(
                    items = files,
                    targetFilename = stream.filename,
                    targetSizeBytes = stream.sizeBytes,
                    stremioFileIdx = stream.fileIdx,
                    season = season,
                    episode = episode,
                    pathOf = { it.path },
                    bytesOf = { it.bytes }
                )
                if (chosenFile == null && EpisodeFileMatcher.isEpisodeRequest(season, episode)) {
                    if (shouldDeleteTorrentAfterNoMatch(files.size)) {
                        lastFailure = "TorBox stream ${index + 1} has no file for S${season}E${episode}."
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
                    filename = chosenFile?.path?.substringAfterLast('/')?.substringAfterLast('\\') ?: stream.filename ?: stream.title,
                    fileSize = chosenFile?.bytes ?: stream.sizeBytes ?: 0L,
                    downloadUrl = downloadUrl
                )
                resolvedStreamCache.put(cacheKey, unrestricted, torrentId)
                return@withContext ResolvedStreamResult(ranked, unrestricted, torrentId)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: DebridException) {
                if (e.httpCode == 401 || e.httpCode == 429 || e.isSingleIpViolation) throw e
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
            val apiKey = requireDebridApiKey(apiKeyProvider, "TorBox")
            val created = createTorrent(apiKey, RealDebridClient.normalizeMagnetOrHash(magnetOrHash))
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

    override suspend fun getTorrents(limit: Int, page: Int, forceRefresh: Boolean): List<RdTorrent> = withContext(Dispatchers.IO) {
        val apiKey = cleanDebridApiKey(apiKeyProvider) ?: return@withContext emptyList()
        val safeLimit = limit.coerceIn(1, 100)
        val offset = ((page - 1).coerceAtLeast(0)) * safeLimit
        val url = "$cleanBaseUrl/torrents/mylist?bypass_cache=$forceRefresh&offset=$offset&limit=$safeLimit"
        val dataArr = executeJsonRequest("GET", url, apiKey).optJSONArray("data") ?: return@withContext emptyList()
        buildList(dataArr.length()) {
            for (i in 0 until dataArr.length()) {
                val obj = dataArr.optJSONObject(i) ?: continue
                add(parseTorrent(obj))
            }
        }
    }

    override suspend fun getTorrentDetails(torrentId: String): Result<RdTorrentDetails> = withContext(Dispatchers.IO) {
        try {
            val apiKey = requireDebridApiKey(apiKeyProvider, "TorBox")
            val cleanId = torrentId.trim()
            if (cleanId.isEmpty()) return@withContext Result.failure(IllegalArgumentException("Torrent ID cannot be blank."))
            val json = executeJsonRequest("GET", "$cleanBaseUrl/torrents/mylist?id=${encodeDebridParam(cleanId)}&bypass_cache=true", apiKey)
            val obj = extractTorrentObject(json.opt("data"), cleanId)
                ?: return@withContext Result.failure(DebridException(404, false, "TorBox torrent $cleanId not found."))
            val torrent = parseTorrent(obj)
            val videoFiles = torrent.files.filter { isDebridVideoPath(it.path) }.ifEmpty { torrent.files }
            Result.success(
                RdTorrentDetails(
                    id = torrent.id,
                    filename = torrent.filename,
                    status = torrent.status,
                    progress = torrent.progress.toInt().coerceIn(0, 100),
                    files = videoFiles.mapIndexed { idx, file -> file.copy(linkIndex = idx) },
                    links = videoFiles.map { file -> "torbox:${torrent.id}:${file.id}" }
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
            if (clean.isEmpty()) return@withContext Result.failure(IllegalArgumentException("Link is empty."))
            if (clean.startsWith("torbox:", ignoreCase = true)) {
                val apiKey = requireDebridApiKey(apiKeyProvider, "TorBox")
                val parts = clean.split(':')
                if (parts.size < 3) return@withContext Result.failure(IllegalArgumentException("Invalid TorBox link token."))
                return@withContext Result.success(requestDownloadLink(apiKey, parts[1], parts[2].toIntOrNull() ?: 0))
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
        val apiKey = cleanDebridApiKey(apiKeyProvider) ?: return@withContext
        val cleanId = torrentId.trim()
        if (cleanId.isEmpty()) return@withContext
        resolvedStreamCache.invalidateTorrent(cleanId)
        try {
            val payload = JSONObject().apply {
                val numericId = cleanId.toLongOrNull()
                if (numericId != null) put("torrent_id", numericId) else put("torrent_id", cleanId)
                put("operation", "delete")
            }
            executeJsonRequest("POST", "$cleanBaseUrl/torrents/controltorrent", apiKey, jsonBody = payload.toString())
        } catch (_: Throwable) {
            // Best-effort cleanup
        }
    }

    override fun invalidateResolvedLink(downloadUrl: String) = resolvedStreamCache.invalidateLink(downloadUrl)
    override fun clearAllCaches() = resolvedStreamCache.clear()

    private fun checkCachedHashes(apiKey: String, hashes: List<String>): Map<String, List<TorBoxFileEntry>> {
        val hashParam = hashes.joinToString(",") { encodeDebridParam(it) }
        val data = executeJsonRequest("GET", "$cleanBaseUrl/torrents/checkcached?hash=$hashParam&format=list&list_files=true", apiKey)
            .opt("data") ?: return emptyMap()
        val result = LinkedHashMap<String, List<TorBoxFileEntry>>()
        when (data) {
            is JSONArray -> for (i in 0 until data.length()) {
                val obj = data.optJSONObject(i) ?: continue
                val hash = obj.optString("hash").trim().lowercase()
                if (hash.isNotEmpty()) result[hash] = parseTorBoxFiles(obj.optJSONArray("files"))
            }
            is JSONObject -> {
                val keys = data.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val obj = data.optJSONObject(key)
                    if (obj != null) {
                        val hash = obj.optString("hash", key).trim().lowercase()
                        if (hash.isNotEmpty()) result[hash] = parseTorBoxFiles(obj.optJSONArray("files"))
                    } else if (data.optBoolean(key, false)) {
                        result[key.trim().lowercase()] = emptyList()
                    }
                }
            }
        }
        return result
    }

    private fun createTorrent(apiKey: String, magnetUri: String): CreateTorrentResult {
        val json = executeJsonRequest("POST", "$cleanBaseUrl/torrents/createtorrent", apiKey, formBody = listOf("magnet" to magnetUri))
        val data = json.optJSONObject("data") ?: throw DebridException(502, false, "TorBox createtorrent returned no data.")
        val torrentId = when {
            data.has("torrent_id") && !data.isNull("torrent_id") -> data.opt("torrent_id")?.toString().orEmpty()
            data.has("id") && !data.isNull("id") -> data.opt("id")?.toString().orEmpty()
            else -> ""
        }.trim()
        if (torrentId.isEmpty()) throw DebridException(502, false, "TorBox createtorrent did not return a torrent_id.")
        val detail = json.optString("detail").lowercase()
        return CreateTorrentResult(
            torrentId = torrentId,
            hash = data.optString("hash").trim().lowercase(),
            name = data.optString("name"),
            cached = detail.contains("cached") || data.optBoolean("cached", false),
            files = parseTorBoxFiles(data.optJSONArray("files"))
        )
    }

    private fun fetchTorrentFilesBestEffort(apiKey: String, torrentId: String): List<TorBoxFileEntry> = try {
        val json = executeJsonRequest("GET", "$cleanBaseUrl/torrents/mylist?id=${encodeDebridParam(torrentId)}&bypass_cache=true", apiKey)
        extractTorrentObject(json.opt("data"), torrentId)?.let { parseTorBoxFiles(it.optJSONArray("files")) }.orEmpty()
    } catch (_: Throwable) {
        emptyList()
    }

    private fun requestDownloadLink(apiKey: String, torrentId: String, fileId: Int): String {
        val url = "$cleanBaseUrl/torrents/requestdl?token=${encodeDebridParam(apiKey)}&torrent_id=${encodeDebridParam(torrentId)}&file_id=$fileId"
        val downloadUrl = when (val rawData = executeJsonRequest("GET", url, apiKey).opt("data")) {
            is String -> rawData.trim()
            is JSONObject -> rawData.optString("url").ifBlank { rawData.optString("download") }.trim()
            else -> ""
        }
        if (downloadUrl.isEmpty()) throw DebridException(502, false, "TorBox requestdl returned an empty download URL.")
        return downloadUrl
    }

    private fun parseTorBoxFiles(arr: JSONArray?): List<TorBoxFileEntry> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = if (obj.has("id") && !obj.isNull("id")) obj.optInt("id", i) else i
                add(TorBoxFileEntry(id, obj.optString("name").ifBlank { obj.optString("short_name") }, obj.optLong("size", 0L)))
            }
        }
    }

    private fun parseTorrent(obj: JSONObject): RdTorrent {
        val id = if (obj.has("id") && !obj.isNull("id")) obj.opt("id")?.toString().orEmpty() else ""
        val files = parseTorBoxFiles(obj.optJSONArray("files")).map { RdTorrentFile(it.id, it.path, it.bytes, selected = true) }
        val rawState = obj.optString("download_state").lowercase()
        val isDownloaded = obj.optBoolean("download_finished", false) ||
            obj.optBoolean("cached", false) ||
            rawState in READY_STATES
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
        is JSONArray -> (0 until data.length()).mapNotNull { data.optJSONObject(it) }
            .firstOrNull { (if (it.has("id") && !it.isNull("id")) it.opt("id")?.toString().orEmpty() else "") == torrentId }
            ?: data.optJSONObject(0)
        else -> null
    }

    private fun executeJsonRequest(
        method: String,
        url: String,
        apiKey: String,
        formBody: List<Pair<String, String>>? = null,
        jsonBody: String? = null
    ): JSONObject {
        val request = buildDebridHttpRequest(method, url, bearerToken = apiKey, formPairs = formBody, jsonBody = jsonBody)
        client.newCall(request).execute().use { resp ->
            val code = resp.code
            val json = parseDebridJsonObjectOrNull(readDebridBoundedBody(resp))
            if (code !in 200..299) {
                val detail = json?.optString("detail")?.takeIf { it.isNotBlank() && it != "null" }
                    ?: json?.optString("error")?.takeIf { it.isNotBlank() && it != "null" }
                    ?: "TorBox request failed (HTTP $code)."
                throw DebridException(code, false, detail)
            }
            if (json == null) throw IOException("TorBox returned invalid JSON response.")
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

    companion object {
        /** Delete a just-created torrent only when files were listed (non-empty) and none matched the episode. */
        internal fun shouldDeleteTorrentAfterNoMatch(listedFileCount: Int): Boolean = listedFileCount > 0

        const val DEFAULT_BASE_URL = "https://api.torbox.app/v1/api"
        private val READY_STATES = setOf("cached", "completed", "uploading", "seeding")
    }
}
