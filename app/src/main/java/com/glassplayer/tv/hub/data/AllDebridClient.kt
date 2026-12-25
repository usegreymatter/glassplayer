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
    private val client: OkHttpClient = buildDebridHttpClient(httpClient)
    private val resolvedStreamCache = DebridResolvedStreamCache()

    private data class MagnetLinkItem(val filename: String, val size: Long, val link: String)
    private data class UploadedMagnet(val id: String, val name: String, val hash: String, val size: Long, val ready: Boolean)

    override suspend fun resolveBestCachedStream(
        rankedStreams: List<RankedStream>,
        maxAttempts: Int,
        season: Int?,
        episode: Int?,
        onProgress: ((String) -> Unit)?
    ): ResolvedStreamResult = withContext(Dispatchers.IO) {
        if (rankedStreams.isEmpty()) throw DebridException(404, false, "No streams available to resolve.")

        val apiKey = requireDebridApiKey(apiKeyProvider, "AllDebrid")
        val candidates = rankedStreams.take(maxAttempts.coerceAtLeast(1))
        var lastFailure = "No cached AllDebrid stream found."
        var notProvenFallback: ResolvedStreamResult? = null

        for ((index, ranked) in candidates.withIndex()) {
            ensureActive()
            val stream = ranked.stream
            when (val direct = evaluateDirectStreamCandidate("AllDebrid", "ad_direct_$index", index, ranked, season, episode, onlyWhenNoHash = true)) {
                is DirectStreamCandidateOutcome.Ready -> return@withContext direct.result
                is DirectStreamCandidateOutcome.SkipCandidate -> {
                    if (direct.fallback != null && notProvenFallback == null) notProvenFallback = direct.fallback
                    if (direct.failureMessage.isNotEmpty()) lastFailure = direct.failureMessage
                    continue
                }
                else -> Unit
            }

            val normalizedHash = stream.infoHash.trim().lowercase()
            if (normalizedHash.isEmpty()) continue

            val cacheKey = "$normalizedHash:${stream.fileIdx ?: -1}:${season ?: -1}:${episode ?: -1}"
            resolvedStreamCache.get(cacheKey)?.let { cached ->
                return@withContext ResolvedStreamResult(ranked, cached.link, cached.torrentId)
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

                val chosen = selectBestDebridFile(
                    items = linkItems,
                    targetFilename = stream.filename,
                    targetSizeBytes = stream.sizeBytes,
                    stremioFileIdx = stream.fileIdx,
                    season = season,
                    episode = episode,
                    pathOf = { it.filename },
                    bytesOf = { it.size }
                )
                if (chosen == null && EpisodeFileMatcher.isEpisodeRequest(season, episode)) {
                    lastFailure = "AllDebrid stream ${index + 1} has no file for S${season}E${episode}."
                    deleteTorrent(uploaded.id)
                    uploadedMagnetId = null
                    continue
                }
                val chosenItem = chosen ?: linkItems.first()
                val unlocked = unlockLink(apiKey, chosenItem.link, chosenItem.filename, chosenItem.size)
                resolvedStreamCache.put(cacheKey, unlocked, uploaded.id)
                return@withContext ResolvedStreamResult(ranked, unlocked, uploaded.id)
            } catch (ce: CancellationException) {
                uploadedMagnetId?.let { id -> withContext(NonCancellable + Dispatchers.IO) { deleteTorrent(id) } }
                throw ce
            } catch (e: DebridException) {
                uploadedMagnetId?.let { id -> withContext(NonCancellable + Dispatchers.IO) { deleteTorrent(id) } }
                if (e.httpCode == 401 || e.httpCode == 429 || e.isSingleIpViolation || isProviderOutage(e.httpCode)) throw e
                lastFailure = e.message ?: "AllDebrid failed to resolve stream ${index + 1}."
            } catch (t: Throwable) {
                uploadedMagnetId?.let { id -> withContext(NonCancellable + Dispatchers.IO) { deleteTorrent(id) } }
                if (t is IOException) throw t
                lastFailure = t.message ?: "AllDebrid failed to resolve stream ${index + 1}."
            }
        }

        notProvenFallback?.let { return@withContext it }
        throw DebridException(404, false, lastFailure)
    }

    override suspend fun orderMagnet(magnetOrHash: String): Result<RdTorrent> = withContext(Dispatchers.IO) {
        try {
            val apiKey = requireDebridApiKey(apiKeyProvider, "AllDebrid")
            val uploaded = uploadMagnet(apiKey, RealDebridClient.normalizeMagnetOrHash(magnetOrHash))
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

    override suspend fun getTorrents(limit: Int, page: Int, forceRefresh: Boolean): List<RdTorrent> = withContext(Dispatchers.IO) {
        val apiKey = cleanDebridApiKey(apiKeyProvider) ?: return@withContext emptyList()
        val magnetsArr = executeJsonRequest("POST", statusUrl(), apiKey)
            .optJSONObject("data")?.optJSONArray("magnets") ?: return@withContext emptyList()
        val all = buildList(magnetsArr.length()) {
            for (i in 0 until magnetsArr.length()) {
                val obj = magnetsArr.optJSONObject(i) ?: continue
                add(parseMagnetToTorrent(obj))
            }
        }
        val slice = paginateDebridItems(all, limit, page)
        if (slice.isEmpty()) emptyList() else attachFiles(apiKey, slice)
    }

    private fun attachFiles(apiKey: String, page: List<RdTorrent>): List<RdTorrent> {
        val missing = page.filter { it.status == "downloaded" && it.links.isEmpty() }.map { it.id }
        if (missing.isEmpty()) return page
        val filesById = try {
            fetchMagnetFiles(apiKey, missing)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            return page
        }
        return page.map { torrent -> filesById[torrent.id]?.let { torrent.withFiles(it) } ?: torrent }
    }

    override suspend fun getTorrentDetails(torrentId: String): Result<RdTorrentDetails> = withContext(Dispatchers.IO) {
        try {
            val apiKey = requireDebridApiKey(apiKeyProvider, "AllDebrid")
            val cleanId = torrentId.trim()
            if (cleanId.isEmpty()) return@withContext Result.failure(IllegalArgumentException("Torrent ID cannot be blank."))
            val obj = getMagnetStatusObject(apiKey, cleanId)
            val torrent = parseMagnetToTorrent(obj)
            val linkItems = magnetLinkItems(apiKey, obj, cleanId)
            Result.success(buildDebridTorrentDetails(torrent, linkItems, { it.filename }, { it.size }, { it.link }))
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
            val apiKey = requireDebridApiKey(apiKeyProvider, "AllDebrid")
            Result.success(unlockLink(apiKey, clean, fallbackFilename = "", fallbackSize = 0L).downloadUrl)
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
            executeJsonRequest("GET", buildUrl("/magnet/delete", listOf("id" to cleanId)), apiKey)
        } catch (_: Throwable) {
            // Best-effort cleanup
        }
    }

    override fun invalidateResolvedLink(downloadUrl: String) = resolvedStreamCache.invalidateLink(downloadUrl)
    override fun clearAllCaches() = resolvedStreamCache.clear()

    private fun uploadMagnet(apiKey: String, magnetUri: String): UploadedMagnet {
        val json = executeJsonRequest("POST", buildUrl("/magnet/upload"), apiKey, formBody = listOf("magnets[]" to magnetUri))
        val data = json.optJSONObject("data") ?: throw DebridException(502, false, "AllDebrid magnet/upload returned no data.")
        val first = data.optJSONArray("magnets")?.optJSONObject(0)
            ?: throw DebridException(502, false, "AllDebrid magnet/upload returned empty magnets list.")
        first.optJSONObject("error")?.let { err ->
            throw DebridException(400, false, err.optString("message", "AllDebrid rejected magnet upload."))
        }
        val id = if (first.has("id") && !first.isNull("id")) first.opt("id")?.toString().orEmpty().trim() else ""
        if (id.isEmpty()) throw DebridException(502, false, "AllDebrid magnet/upload did not return a magnet id.")
        return UploadedMagnet(
            id = id,
            name = first.optString("name"),
            hash = first.optString("hash").lowercase(),
            size = first.optLong("size", 0L),
            ready = first.optBoolean("ready", false)
        )
    }

    private fun statusUrl(): String {
        val base = if (cleanBaseUrl.endsWith("/v4")) "$cleanBaseUrl.1" else cleanBaseUrl
        return buildUrl("/magnet/status", base = base)
    }

    private fun getMagnetStatusObject(apiKey: String, magnetId: String): JSONObject {
        val json = executeJsonRequest("POST", statusUrl(), apiKey, formBody = listOf("id" to magnetId))
        val data = json.optJSONObject("data") ?: throw DebridException(502, false, "AllDebrid magnet/status returned no data.")
        val matched = when (val rawMagnets = data.opt("magnets")) {
            is JSONObject -> rawMagnets.takeIf { !it.has("id") || it.opt("id")?.toString() == magnetId }
            is JSONArray -> (0 until rawMagnets.length())
                .mapNotNull { rawMagnets.optJSONObject(it) }
                .firstOrNull { it.opt("id")?.toString() == magnetId }
            else -> null
        }
        return matched ?: throw DebridException(404, false, "AllDebrid magnet $magnetId not found.")
    }

    private fun magnetLinkItems(apiKey: String, statusObj: JSONObject, magnetId: String): List<MagnetLinkItem> =
        parseFileTree(statusObj.optJSONArray("files"))
            .ifEmpty { parseMagnetLinks(statusObj.optJSONArray("links")) }
            .ifEmpty { fetchMagnetFiles(apiKey, listOf(magnetId))[magnetId].orEmpty() }

    private fun fetchMagnetFiles(apiKey: String, magnetIds: List<String>): Map<String, List<MagnetLinkItem>> {
        val json = executeJsonRequest("POST", buildUrl("/magnet/files"), apiKey, formBody = magnetIds.map { "id[]" to it })
        val magnets = json.optJSONObject("data")?.optJSONArray("magnets") ?: return emptyMap()
        return (0 until magnets.length())
            .mapNotNull { magnets.optJSONObject(it) }
            .associate { it.opt("id")?.toString().orEmpty() to parseFileTree(it.optJSONArray("files")) }
    }

    private fun parseFileTree(nodes: JSONArray?, folder: String = ""): List<MagnetLinkItem> {
        if (nodes == null) return emptyList()
        return (0 until nodes.length()).mapNotNull { nodes.optJSONObject(it) }.flatMap { node ->
            val link = node.optString("l").trim()
            if (link.isEmpty()) parseFileTree(node.optJSONArray("e"), "$folder${node.optString("n")}/")
            else listOf(MagnetLinkItem(filename = folder + node.optString("n"), size = node.optLong("s", 0L), link = link))
        }
    }

    private fun RdTorrent.withFiles(items: List<MagnetLinkItem>): RdTorrent = copy(
        links = items.map { it.link },
        files = items.mapIndexed { idx, item ->
            RdTorrentFile(id = idx + 1, path = item.filename, bytes = item.size, selected = true, linkIndex = idx)
        }
    )

    private fun unlockLink(apiKey: String, hosterLink: String, fallbackFilename: String, fallbackSize: Long): RdUnrestrictedLink {
        val json = executeJsonRequest("GET", buildUrl("/link/unlock", listOf("link" to hosterLink)), apiKey)
        val data = json.optJSONObject("data") ?: throw DebridException(502, false, "AllDebrid link/unlock returned no data.")
        val downloadUrl = data.optString("link").trim()
        if (downloadUrl.isEmpty()) throw DebridException(502, false, "AllDebrid link/unlock returned an empty URL.")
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
                    add(MagnetLinkItem(filename = filename, size = obj.optLong("size", 0L), link = link))
                } else {
                    val str = arr.optString(i).trim()
                    if (str.isNotEmpty()) add(MagnetLinkItem(filename = str.substringAfterLast('/'), size = 0L, link = str))
                }
            }
        }
    }

    private fun parseMagnetToTorrent(obj: JSONObject): RdTorrent {
        val id = if (obj.has("id") && !obj.isNull("id")) obj.opt("id")?.toString().orEmpty() else ""
        val statusCode = obj.optInt("statusCode", -1)
        val linkItems = parseFileTree(obj.optJSONArray("files")).ifEmpty { parseMagnetLinks(obj.optJSONArray("links")) }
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

    private fun buildUrl(path: String, params: List<Pair<String, String>> = emptyList(), base: String = cleanBaseUrl): String = buildString {
        append(base).append(path).append("?agent=").append(encodeDebridParam(AGENT_NAME))
        for ((k, v) in params) {
            append('&').append(encodeDebridParam(k)).append('=').append(encodeDebridParam(v))
        }
    }

    private fun executeJsonRequest(method: String, url: String, apiKey: String, formBody: List<Pair<String, String>>? = null): JSONObject {
        val request = buildDebridHttpRequest(method, url, bearerToken = apiKey, formPairs = formBody)
        client.newCall(request).execute().use { resp ->
            val code = resp.code
            val json = parseDebridJsonObjectOrNull(readDebridBoundedBody(resp))
            if (code !in 200..299) {
                val msg = json?.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
                    ?: "AllDebrid request failed (HTTP $code)."
                throw DebridException(code, false, msg)
            }
            if (json == null) throw IOException("AllDebrid returned invalid JSON response.")
            if (json.optString("status").equals("error", ignoreCase = true)) {
                val errObj = json.optJSONObject("error")
                val errCode = errObj?.optString("code").orEmpty()
                val msg = errObj?.optString("message")?.takeIf { it.isNotBlank() } ?: "AllDebrid API returned an error."
                val mappedCode = when {
                    errCode.startsWith("AUTH_", ignoreCase = true) -> 401
                    errCode.contains("RATE", ignoreCase = true) -> 429
                    else -> code
                }
                throw DebridException(mappedCode, errCode.equals("AUTH_BLOCKED", ignoreCase = true), msg)
            }
            return json
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.alldebrid.com/v4"
        const val AGENT_NAME = "GlassPlayer"
        const val STATUS_CODE_READY = 4
    }
}
