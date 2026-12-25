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
    private val client: OkHttpClient = buildDebridHttpClient(httpClient)
    private val resolvedStreamCache = DebridResolvedStreamCache()

    private data class DirectDlFileItem(val path: String, val size: Long, val link: String, val streamLink: String?)

    override suspend fun resolveBestCachedStream(
        rankedStreams: List<RankedStream>,
        maxAttempts: Int,
        season: Int?,
        episode: Int?,
        onProgress: ((String) -> Unit)?
    ): ResolvedStreamResult = withContext(Dispatchers.IO) {
        if (rankedStreams.isEmpty()) throw DebridException(404, false, "No streams available to resolve.")

        val apiKey = requireDebridApiKey(apiKeyProvider, "Premiumize")
        val candidates = rankedStreams.take(maxAttempts.coerceAtLeast(1))
        val hashes = candidates.mapNotNull { it.stream.infoHash.trim().lowercase().takeIf(String::isNotEmpty) }.distinct()
        val cachedHashes: Set<String> = if (hashes.isNotEmpty()) {
            onProgress?.invoke("Premiumize: checking ${hashes.size} cached stream(s)…")
            checkCachedHashes(apiKey, hashes)
        } else emptySet()

        var lastFailure = "No cached Premiumize stream found."
        var notProvenFallback: ResolvedStreamResult? = null

        for ((index, ranked) in candidates.withIndex()) {
            ensureActive()
            val stream = ranked.stream
            when (val direct = evaluateDirectStreamCandidate("Premiumize", "pm_direct_$index", index, ranked, season, episode, onlyWhenNoHash = true)) {
                is DirectStreamCandidateOutcome.Ready -> return@withContext direct.result
                is DirectStreamCandidateOutcome.SkipCandidate -> {
                    if (direct.fallback != null && notProvenFallback == null) notProvenFallback = direct.fallback
                    if (direct.failureMessage.isNotEmpty()) lastFailure = direct.failureMessage
                    continue
                }
                else -> Unit
            }

            val normalizedHash = stream.infoHash.trim().lowercase()
            if (normalizedHash.isEmpty() || normalizedHash !in cachedHashes) continue

            val cacheKey = "$normalizedHash:${stream.fileIdx ?: -1}:${season ?: -1}:${episode ?: -1}"
            resolvedStreamCache.get(cacheKey)?.let { cached ->
                return@withContext ResolvedStreamResult(ranked, cached.link, null)
            }

            onProgress?.invoke("Premiumize: resolving stream ${index + 1}/${candidates.size}…")
            try {
                val json = executeJsonRequest(
                    method = "POST",
                    url = "$cleanBaseUrl/transfer/directdl",
                    formBody = listOf("apikey" to apiKey, "src" to RealDebridClient.magnetFromInfoHash(normalizedHash))
                )
                val contentItems = parseDirectDlItems(json.optJSONArray("content"))
                val unrestricted = if (contentItems.isNotEmpty()) {
                    val chosen = selectBestDebridFile(
                        items = contentItems,
                        targetFilename = stream.filename,
                        targetSizeBytes = stream.sizeBytes,
                        stremioFileIdx = stream.fileIdx,
                        season = season,
                        episode = episode,
                        pathOf = { it.path },
                        bytesOf = { it.size }
                    ) ?: if (EpisodeFileMatcher.isEpisodeRequest(season, episode)) {
                        throw DebridException(404, false, "Premiumize stream ${index + 1} has no file for S${season}E${episode}.")
                    } else contentItems.first()
                    val url = chosen.link.ifBlank { chosen.streamLink.orEmpty() }
                    if (url.isBlank()) throw DebridException(502, false, "Premiumize directdl returned an empty file URL.")
                    RdUnrestrictedLink(
                        id = "pm_${normalizedHash.take(8)}_${chosen.path.hashCode()}",
                        filename = chosen.path.substringAfterLast('/').substringAfterLast('\\').ifBlank { stream.filename ?: stream.title },
                        fileSize = chosen.size,
                        downloadUrl = url
                    )
                } else {
                    val location = json.optString("location").trim()
                    if (location.isEmpty()) throw DebridException(404, false, "Premiumize directdl returned no playable files.")
                    if (season != null && episode != null && EpisodeFileMatcher.isEpisodeRequest(season, episode)) {
                        val actualName = json.optString("filename").trim().ifBlank { filenameFromUrl(location) }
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

                resolvedStreamCache.put(cacheKey, unrestricted)
                return@withContext ResolvedStreamResult(ranked, unrestricted, null)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: DebridException) {
                if (e.httpCode == 401 || e.httpCode == 429 || e.isSingleIpViolation) throw e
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
            val apiKey = requireDebridApiKey(apiKeyProvider, "Premiumize")
            val json = executeJsonRequest(
                method = "POST",
                url = "$cleanBaseUrl/transfer/create",
                formBody = listOf("apikey" to apiKey, "src" to RealDebridClient.normalizeMagnetOrHash(magnetOrHash))
            )
            val hash = magnetOrHash.trim().removePrefix("magnet:?xt=urn:btih:").substringBefore('&').lowercase()
            Result.success(
                RdTorrent(
                    id = json.optString("id").trim(),
                    filename = json.optString("name").ifBlank { magnetOrHash },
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

    override suspend fun getTorrents(limit: Int, page: Int, forceRefresh: Boolean): List<RdTorrent> = withContext(Dispatchers.IO) {
        val apiKey = cleanDebridApiKey(apiKeyProvider) ?: return@withContext emptyList()
        val arr = executeJsonRequest("GET", "$cleanBaseUrl/transfer/list?apikey=${encodeDebridParam(apiKey)}")
            .optJSONArray("transfers") ?: return@withContext emptyList()
        val all = buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                add(parseTransfer(obj))
            }
        }
        paginateDebridItems(all, limit, page)
    }

    override suspend fun getTorrentDetails(torrentId: String): Result<RdTorrentDetails> = withContext(Dispatchers.IO) {
        try {
            val apiKey = requireDebridApiKey(apiKeyProvider, "Premiumize")
            val cleanId = torrentId.trim()
            if (cleanId.isEmpty()) return@withContext Result.failure(IllegalArgumentException("Torrent ID cannot be blank."))
            val arr = executeJsonRequest("GET", "$cleanBaseUrl/transfer/list?apikey=${encodeDebridParam(apiKey)}").optJSONArray("transfers")
            val transfer = (0 until (arr?.length() ?: 0)).mapNotNull { arr?.optJSONObject(it) }.firstOrNull { it.optString("id") == cleanId }
                ?: return@withContext Result.failure(DebridException(404, false, "Premiumize transfer $cleanId not found."))
            val parsed = parseTransfer(transfer)
            val folderId = transfer.optString("folder_id").takeIf { it.isNotBlank() && it != "null" }
            val fileId = transfer.optString("file_id").takeIf { it.isNotBlank() && it != "null" }
            val items = when {
                folderId != null -> fetchFolderItemsBestEffort(apiKey, folderId)
                fileId != null -> fetchSingleFileItemBestEffort(apiKey, fileId, parsed.filename)
                else -> emptyList()
            }
            Result.success(buildDebridTorrentDetails(parsed, items, { it.path }, { it.size }, { it.link }))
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
            if (clean.startsWith("https://", ignoreCase = true) || clean.startsWith("http://", ignoreCase = true)) {
                return@withContext Result.success(clean)
            }
            val apiKey = requireDebridApiKey(apiKeyProvider, "Premiumize")
            val json = executeJsonRequest("POST", "$cleanBaseUrl/transfer/directdl", formBody = listOf("apikey" to apiKey, "src" to clean))
            val location = json.optString("location").trim()
            if (location.isNotEmpty()) return@withContext Result.success(location)
            val firstLink = parseDirectDlItems(json.optJSONArray("content")).firstOrNull()?.link.orEmpty()
            if (firstLink.isNotEmpty()) Result.success(firstLink)
            else Result.failure(DebridException(502, false, "Premiumize did not return a direct link."))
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
        try {
            executeJsonRequest("POST", "$cleanBaseUrl/transfer/delete", formBody = listOf("apikey" to apiKey, "id" to cleanId))
        } catch (_: Throwable) {
            // Best-effort cleanup
        }
    }

    override fun invalidateResolvedLink(downloadUrl: String) = resolvedStreamCache.invalidateLink(downloadUrl)
    override fun clearAllCaches() = resolvedStreamCache.clear()

    private fun checkCachedHashes(apiKey: String, hashes: List<String>): Set<String> {
        val itemsQuery = hashes.joinToString("&") { "items[]=${encodeDebridParam(it)}" }
        val responseArr = executeJsonRequest("GET", "$cleanBaseUrl/cache/check?apikey=${encodeDebridParam(apiKey)}&$itemsQuery")
            .optJSONArray("response") ?: return emptySet()
        val cached = LinkedHashSet<String>()
        for (i in 0 until minOf(hashes.size, responseArr.length())) {
            if (responseArr.optBoolean(i, false)) cached.add(hashes[i])
        }
        return cached
    }

    private fun fetchFolderItemsBestEffort(apiKey: String, folderId: String): List<DirectDlFileItem> = try {
        val arr = executeJsonRequest("GET", "$cleanBaseUrl/folder/list?apikey=${encodeDebridParam(apiKey)}&id=${encodeDebridParam(folderId)}")
            .optJSONArray("content") ?: return emptyList()
        buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val streamLink = obj.optString("stream_link").takeIf { it.isNotBlank() && it != "null" }
                val resolvedLink = obj.optString("link").trim().ifBlank { streamLink.orEmpty() }
                if (resolvedLink.isNotEmpty()) add(DirectDlFileItem(obj.optString("name"), obj.optLong("size", 0L), resolvedLink, streamLink))
            }
        }
    } catch (_: Throwable) {
        emptyList()
    }

    private fun fetchSingleFileItemBestEffort(apiKey: String, fileId: String, fallbackName: String): List<DirectDlFileItem> = try {
        val json = executeJsonRequest("GET", "$cleanBaseUrl/item/details?apikey=${encodeDebridParam(apiKey)}&id=${encodeDebridParam(fileId)}")
        val streamLink = json.optString("stream_link").takeIf { it.isNotBlank() && it != "null" }
        val resolvedLink = json.optString("link").trim().ifBlank { streamLink.orEmpty() }
        if (resolvedLink.isEmpty()) emptyList()
        else listOf(DirectDlFileItem(json.optString("name").ifBlank { fallbackName }, json.optLong("size", 0L), resolvedLink, streamLink))
    } catch (_: Throwable) {
        emptyList()
    }

    private fun parseDirectDlItems(arr: JSONArray?): List<DirectDlFileItem> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val link = obj.optString("link").trim()
                val streamLink = obj.optString("stream_link").takeIf { it.isNotBlank() && it != "null" }
                if (link.isEmpty() && streamLink.isNullOrEmpty()) continue
                add(DirectDlFileItem(obj.optString("path").ifBlank { obj.optString("name") }, obj.optLong("size", 0L), link, streamLink))
            }
        }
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

    private fun executeJsonRequest(method: String, url: String, formBody: List<Pair<String, String>>? = null): JSONObject {
        val request = buildDebridHttpRequest(method, url, formPairs = formBody)
        client.newCall(request).execute().use { resp ->
            val code = resp.code
            val json = parseDebridJsonObjectOrNull(readDebridBoundedBody(resp))
            if (code !in 200..299) {
                val msg = json?.optString("message")?.takeIf { it.isNotBlank() } ?: "Premiumize request failed (HTTP $code)."
                throw DebridException(code, false, msg)
            }
            if (json == null) throw IOException("Premiumize returned invalid JSON response.")
            if (json.optString("status").equals("error", ignoreCase = true)) {
                val msg = json.optString("message").takeIf { it.isNotBlank() } ?: "Premiumize API returned an error."
                val mappedCode = if (
                    msg.contains("not logged in", ignoreCase = true) ||
                    msg.contains("apikey", ignoreCase = true) ||
                    msg.contains("customer", ignoreCase = true)
                ) 401 else code
                throw DebridException(mappedCode, false, msg)
            }
            return json
        }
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
    }
}
