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
 * AllDebrid v4 REST API client backed by [HubHttpClient.shared].
 *
 * Pure JVM (zero `android.*` imports) with injectable [baseUrl] and [httpClient] for unit tests.
 */
class AllDebridClient(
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

    private data class MagnetLinkItem(
        val filename: String,
        val size: Long,
        val link: String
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
        var lastFailure = "No cached AllDebrid stream found."
        var notProvenFallback: ResolvedStreamResult? = null

        for ((index, ranked) in candidates.withIndex()) {

            ensureActive() // Stop here if the caller timed out or cancelled during a blocking call
            val stream = ranked.stream
            if (!stream.directUrl.isNullOrBlank() && stream.infoHash.isBlank()) {
                if (StreamRanker.isExplicitlyUncachedProxy(stream)) {
                    lastFailure = "AllDebrid skipped uncached proxy stream ${index + 1}."
                    continue
                }
                when (val probe = DirectStreamProber.probeForResolve(stream.directUrl, DirectStreamProber.expectedFor(stream, season, episode))) {
                    is DirectStreamProber.ProbeResult.Ready -> {
                        return@withContext ResolvedStreamResult(
                            rankedStream = ranked,
                            unrestrictedLink = RdUnrestrictedLink(
                                id = "ad_direct_$index",
                                filename = stream.filename ?: stream.title,
                                fileSize = stream.sizeBytes ?: 0L,
                                downloadUrl = probe.resolvedUrl
                            ),
                            torrentId = null
                        )
                    }
                    is DirectStreamProber.ProbeResult.UncachedPlaceholder -> {
                        lastFailure = "AllDebrid skipped caching stream ${index + 1} (${probe.reason})."
                        continue
                    }
                    // Not proven (timeout/unknown size) and no hash path: remember the first as a last resort and keep
                    // looking, so a proven candidate further down beats it; the bounded skip loop covers a bad one
                    is DirectStreamProber.ProbeResult.NotProven -> {
                        if (notProvenFallback == null) {
                            notProvenFallback = ResolvedStreamResult(
                                rankedStream = ranked,
                                unrestrictedLink = RdUnrestrictedLink(
                                    id = "ad_direct_$index",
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

            onProgress?.invoke("AllDebrid: checking stream ${index + 1}/${candidates.size}…")
            var uploadedMagnetId: String? = null
            try {
                val uploaded = uploadMagnet(apiKey, RealDebridClient.magnetFromInfoHash(normalizedHash))
                uploadedMagnetId = uploaded.id

                if (!uploaded.ready) {
                    lastFailure = "AllDebrid stream ${index + 1} not cached (ready=false)."
                    deleteTorrent(uploaded.id)
                    uploadedMagnetId = null
                    continue
                }

                val statusObj = getMagnetStatusObject(apiKey, uploaded.id)
                val statusCode = statusObj.optInt("statusCode", -1)
                if (statusCode != STATUS_CODE_READY) {
                    lastFailure = "AllDebrid stream ${index + 1} not cached (statusCode=$statusCode)."
                    deleteTorrent(uploaded.id)
                    uploadedMagnetId = null
                    continue
                }

                val linkItems = magnetLinkItems(apiKey, statusObj, uploaded.id)
                if (linkItems.isEmpty()) {
                    lastFailure = "AllDebrid stream ${index + 1} returned no links."
                    deleteTorrent(uploaded.id)
                    uploadedMagnetId = null
                    continue
                }

                val chosen = selectBestLinkItem(
                    items = linkItems,
                    targetFilename = stream.filename,
                    targetSizeBytes = stream.sizeBytes,
                    stremioFileIdx = stream.fileIdx,
                    season = season,
                    episode = episode
                )
                if (chosen == null && EpisodeFileMatcher.isEpisodeRequest(season, episode)) {
                    lastFailure = "AllDebrid stream ${index + 1} has no file for S${season}E${episode}."
                    deleteTorrent(uploaded.id)
                    uploadedMagnetId = null
                    continue
                }
                val chosenItem = chosen ?: linkItems.first()

                val unlocked = unlockLink(apiKey, chosenItem.link, chosenItem.filename, chosenItem.size)
                synchronized(resolvedStreamCache) {
                    resolvedStreamCache[cacheKey] = CachedStreamEntry(unlocked, uploaded.id, System.currentTimeMillis())
                }
                return@withContext ResolvedStreamResult(
                    rankedStream = ranked,
                    unrestrictedLink = unlocked,
                    torrentId = uploaded.id
                )
            } catch (ce: CancellationException) {
                uploadedMagnetId?.let { id ->
                    withContext(NonCancellable + Dispatchers.IO) { deleteTorrent(id) }
                }
                throw ce
            } catch (e: DebridException) {
                uploadedMagnetId?.let { id ->
                    withContext(NonCancellable + Dispatchers.IO) { deleteTorrent(id) }
                }
                if (e.httpCode == 401 || e.httpCode == 429 || e.isSingleIpViolation || isProviderOutage(e.httpCode)) {
                    throw e
                }
                lastFailure = e.message ?: "AllDebrid failed to resolve stream ${index + 1}."
            } catch (t: Throwable) {
                uploadedMagnetId?.let { id ->
                    withContext(NonCancellable + Dispatchers.IO) { deleteTorrent(id) }
                }
                // Network failure: let the router fail over instead of retrying every candidate
                if (t is IOException) throw t
                lastFailure = t.message ?: "AllDebrid failed to resolve stream ${index + 1}."
            }
        }

        notProvenFallback?.let { return@withContext it }
        throw DebridException(404, false, lastFailure)
    }

    override suspend fun orderMagnet(magnetOrHash: String): Result<RdTorrent> = withContext(Dispatchers.IO) {
        try {
            val apiKey = requireApiKey()
            val magnetUri = RealDebridClient.normalizeMagnetOrHash(magnetOrHash)
            val uploaded = uploadMagnet(apiKey, magnetUri)
            Result.success(
                RdTorrent(
                    id = uploaded.id,
                    filename = uploaded.name.ifBlank { uploaded.hash },
                    hash = uploaded.hash,
                    bytes = uploaded.size,
                    status = if (uploaded.ready) "downloaded" else "queued",
                    progress = if (uploaded.ready) 100.0 else 0.0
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
        val json = executeJsonRequest("POST", statusUrl(), apiKey)
        val data = json.optJSONObject("data") ?: return@withContext emptyList()
        val magnetsArr = data.optJSONArray("magnets") ?: return@withContext emptyList()
        val all = buildList(magnetsArr.length()) {
            for (i in 0 until magnetsArr.length()) {
                val obj = magnetsArr.optJSONObject(i) ?: continue
                add(parseMagnetToTorrent(obj))
            }
        }
        val safeLimit = limit.coerceIn(1, 100)
        val fromIdx = ((page - 1).coerceAtLeast(0)) * safeLimit
        if (fromIdx >= all.size) return@withContext emptyList()
        attachFiles(apiKey, all.subList(fromIdx, (fromIdx + safeLimit).coerceAtMost(all.size)))
    }

    /** v4.1 status lists carry no links; fetch them for the ready magnets of one page in a single call. */
    private fun attachFiles(apiKey: String, page: List<RdTorrent>): List<RdTorrent> {
        val missing = page.filter { it.status == "downloaded" && it.links.isEmpty() }.map { it.id }
        if (missing.isEmpty()) return page
        val filesById = try {
            fetchMagnetFiles(apiKey, missing)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            return page // The library still lists; details fetch the files again on demand
        }
        return page.map { torrent ->
            filesById[torrent.id]?.let { torrent.withFiles(it) } ?: torrent
        }
    }

    override suspend fun getTorrentDetails(torrentId: String): Result<RdTorrentDetails> = withContext(Dispatchers.IO) {
        try {
            val apiKey = requireApiKey()
            val cleanId = torrentId.trim()
            if (cleanId.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("Torrent ID cannot be blank."))
            }
            val obj = getMagnetStatusObject(apiKey, cleanId)
            val torrent = parseMagnetToTorrent(obj)
            val linkItems = magnetLinkItems(apiKey, obj, cleanId)
            val videoItems = linkItems.filter { isVideoPath(it.filename) }.ifEmpty { linkItems }
            val files = videoItems.mapIndexed { idx, item ->
                RdTorrentFile(
                    id = idx + 1,
                    path = item.filename,
                    bytes = item.size,
                    selected = true,
                    linkIndex = idx
                )
            }
            Result.success(
                RdTorrentDetails(
                    id = torrent.id,
                    filename = torrent.filename,
                    status = torrent.status,
                    progress = torrent.progress.toInt().coerceIn(0, 100),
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
            val apiKey = requireApiKey()
            Result.success(unlockLink(apiKey, clean, fallbackFilename = "", fallbackSize = 0L).downloadUrl)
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
            val url = buildUrl("/magnet/delete", listOf("id" to cleanId))
            executeJsonRequest("GET", url, apiKey)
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

    private data class UploadedMagnet(
        val id: String,
        val name: String,
        val hash: String,
        val size: Long,
        val ready: Boolean
    )

    private fun uploadMagnet(apiKey: String, magnetUri: String): UploadedMagnet {
        val url = buildUrl("/magnet/upload")
        val json = executeJsonRequest(
            method = "POST",
            url = url,
            apiKey = apiKey,
            formBody = listOf("magnets[]" to magnetUri)
        )
        val data = json.optJSONObject("data")
            ?: throw DebridException(502, false, "AllDebrid magnet/upload returned no data.")
        val magnets = data.optJSONArray("magnets")
        val first = magnets?.optJSONObject(0)
            ?: throw DebridException(502, false, "AllDebrid magnet/upload returned empty magnets list.")
        val entryErr = first.optJSONObject("error")
        if (entryErr != null) {
            val msg = entryErr.optString("message", "AllDebrid rejected magnet upload.")
            throw DebridException(400, false, msg)
        }
        val id = if (first.has("id") && !first.isNull("id")) first.opt("id")?.toString().orEmpty().trim() else ""
        if (id.isEmpty()) {
            throw DebridException(502, false, "AllDebrid magnet/upload did not return a magnet id.")
        }
        return UploadedMagnet(
            id = id,
            name = first.optString("name"),
            hash = first.optString("hash").lowercase(),
            size = first.optLong("size", 0L),
            ready = first.optBoolean("ready", false)
        )
    }

    private fun statusUrl(): String {
        // magnet/status moved to /v4.1; every other endpoint used here is still /v4
        val base = if (cleanBaseUrl.endsWith("/v4")) "$cleanBaseUrl.1" else cleanBaseUrl
        return buildUrl("/magnet/status", base = base)
    }

    private fun getMagnetStatusObject(apiKey: String, magnetId: String): JSONObject {
        val json = executeJsonRequest("POST", statusUrl(), apiKey, formBody = listOf("id" to magnetId))
        val data = json.optJSONObject("data")
            ?: throw DebridException(502, false, "AllDebrid magnet/status returned no data.")
        // Only ever return the requested magnet: any other entry would play the wrong title
        val matched = when (val rawMagnets = data.opt("magnets")) {
            is JSONObject -> rawMagnets.takeIf { !it.has("id") || it.opt("id")?.toString() == magnetId }
            is JSONArray -> (0 until rawMagnets.length())
                .mapNotNull { rawMagnets.optJSONObject(it) }
                .firstOrNull { it.opt("id")?.toString() == magnetId }
            else -> null
        }
        return matched ?: throw DebridException(404, false, "AllDebrid magnet $magnetId not found.")
    }

    /** Links for one magnet: inline on the status object if present, else from magnet/files. */
    private fun magnetLinkItems(apiKey: String, statusObj: JSONObject, magnetId: String): List<MagnetLinkItem> =
        parseFileTree(statusObj.optJSONArray("files"))
            .ifEmpty { parseMagnetLinks(statusObj.optJSONArray("links")) }
            .ifEmpty { fetchMagnetFiles(apiKey, listOf(magnetId))[magnetId].orEmpty() }

    private fun fetchMagnetFiles(apiKey: String, magnetIds: List<String>): Map<String, List<MagnetLinkItem>> {
        val json = executeJsonRequest(
            method = "POST",
            url = buildUrl("/magnet/files"),
            apiKey = apiKey,
            formBody = magnetIds.map { "id[]" to it }
        )
        val magnets = json.optJSONObject("data")?.optJSONArray("magnets") ?: return emptyMap()
        return (0 until magnets.length())
            .mapNotNull { magnets.optJSONObject(it) }
            .associate { it.opt("id")?.toString().orEmpty() to parseFileTree(it.optJSONArray("files")) }
    }

    /**
     * Flattens AllDebrid's file tree: files are `{n, s, l}`, folders `{n, e: [...]}`. Each file keeps
     * its folder path, which in a season pack can be the only episode marker.
     */
    private fun parseFileTree(nodes: JSONArray?, folder: String = ""): List<MagnetLinkItem> {
        if (nodes == null) return emptyList()
        return (0 until nodes.length()).mapNotNull { nodes.optJSONObject(it) }.flatMap { node ->
            val link = node.optString("l").trim()
            if (link.isEmpty()) {
                parseFileTree(node.optJSONArray("e"), "$folder${node.optString("n")}/")
            } else {
                listOf(MagnetLinkItem(filename = folder + node.optString("n"), size = node.optLong("s", 0L), link = link))
            }
        }
    }

    private fun RdTorrent.withFiles(items: List<MagnetLinkItem>): RdTorrent = copy(
        links = items.map { it.link },
        files = items.mapIndexed { idx, item ->
            RdTorrentFile(id = idx + 1, path = item.filename, bytes = item.size, selected = true, linkIndex = idx)
        }
    )

    private fun unlockLink(
        apiKey: String,
        hosterLink: String,
        fallbackFilename: String,
        fallbackSize: Long
    ): RdUnrestrictedLink {
        val url = buildUrl("/link/unlock", listOf("link" to hosterLink))
        val json = executeJsonRequest("GET", url, apiKey)
        val data = json.optJSONObject("data")
            ?: throw DebridException(502, false, "AllDebrid link/unlock returned no data.")
        val downloadUrl = data.optString("link").trim()
        if (downloadUrl.isEmpty()) {
            throw DebridException(502, false, "AllDebrid link/unlock returned an empty URL.")
        }
        return RdUnrestrictedLink(
            id = data.optString("id").ifBlank { "ad_${downloadUrl.hashCode()}" },
            filename = data.optString("filename").ifBlank { fallbackFilename },
            fileSize = data.optLong("filesize", fallbackSize),
            downloadUrl = downloadUrl
        )
    }

    private fun parseMagnetLinks(arr: JSONArray?): List<MagnetLinkItem> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i)
                if (obj != null) {
                    val link = obj.optString("link").trim()
                    if (link.isEmpty()) continue
                    val filename = obj.optString("filename").ifBlank {
                        obj.optJSONArray("files")?.optJSONObject(0)?.optString("n").orEmpty()
                    }
                    val size = obj.optLong("size", 0L)
                    add(MagnetLinkItem(filename = filename, size = size, link = link))
                } else {
                    val str = arr.optString(i).trim()
                    if (str.isNotEmpty()) {
                        add(MagnetLinkItem(filename = str.substringAfterLast('/'), size = 0L, link = str))
                    }
                }
            }
        }
    }

    private fun selectBestLinkItem(
        items: List<MagnetLinkItem>,
        targetFilename: String?,
        targetSizeBytes: Long?,
        stremioFileIdx: Int?,
        season: Int?,
        episode: Int?
    ): MagnetLinkItem? {
        if (items.isEmpty()) return null
        val rdFiles = items.mapIndexed { idx, item ->
            RdTorrentFile(
                id = idx + 1,
                path = item.filename,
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

    private fun parseMagnetToTorrent(obj: JSONObject): RdTorrent {
        val id = if (obj.has("id") && !obj.isNull("id")) obj.opt("id")?.toString().orEmpty() else ""
        val statusCode = obj.optInt("statusCode", -1)
        val linkItems = parseFileTree(obj.optJSONArray("files"))
            .ifEmpty { parseMagnetLinks(obj.optJSONArray("links")) }
        val size = obj.optLong("size", 0L)
        val downloaded = obj.optLong("downloaded", 0L)
        val progress = when {
            statusCode == STATUS_CODE_READY -> 100.0
            size > 0L -> ((downloaded.toDouble() / size.toDouble()) * 100.0).coerceIn(0.0, 100.0)
            else -> 0.0
        }
        return RdTorrent(
            id = id,
            filename = obj.optString("filename"),
            hash = obj.optString("hash").lowercase(),
            bytes = size,
            status = if (statusCode == STATUS_CODE_READY) "downloaded" else obj.optString("status", "queued").lowercase(),
            progress = progress
        ).withFiles(linkItems)
    }

    private fun buildUrl(
        path: String,
        params: List<Pair<String, String>> = emptyList(),
        base: String = cleanBaseUrl
    ): String {
        val sb = StringBuilder(base)
        sb.append(path)
        sb.append("?agent=")
        sb.append(encodeParam(AGENT_NAME))
        for ((k, v) in params) {
            sb.append('&')
            sb.append(encodeParam(k))
            sb.append('=')
            sb.append(encodeParam(v))
        }
        return sb.toString()
    }

    private fun executeJsonRequest(
        method: String,
        url: String,
        apiKey: String,
        formBody: List<Pair<String, String>>? = null
    ): JSONObject {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("Authorization", "Bearer $apiKey")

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
                val errObj = json?.optJSONObject("error")
                val msg = errObj?.optString("message")?.takeIf { it.isNotBlank() }
                    ?: "AllDebrid request failed (HTTP $code)."
                throw DebridException(code, false, msg)
            }
            if (json == null) {
                throw IOException("AllDebrid returned invalid JSON response.")
            }
            if (json.optString("status").equals("error", ignoreCase = true)) {
                val errObj = json.optJSONObject("error")
                val errCode = errObj?.optString("code").orEmpty()
                val msg = errObj?.optString("message")?.takeIf { it.isNotBlank() }
                    ?: "AllDebrid API returned an error."
                val mappedCode = when {
                    errCode.startsWith("AUTH_", ignoreCase = true) -> 401
                    errCode.contains("RATE", ignoreCase = true) -> 429
                    else -> code
                }
                val isIpError = errCode.equals("AUTH_BLOCKED", ignoreCase = true)
                throw DebridException(mappedCode, isIpError, msg)
            }
            return json
        }
    }

    private fun currentApiKey(): String? = apiKeyProvider()?.trim()?.takeIf { it.isNotEmpty() }

    private fun requireApiKey(): String =
        currentApiKey() ?: throw DebridException(401, false, "AllDebrid API key is not configured.")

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
        const val DEFAULT_BASE_URL = "https://api.alldebrid.com/v4"
        const val AGENT_NAME = "GlassPlayer"
        const val STATUS_CODE_READY = 4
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
