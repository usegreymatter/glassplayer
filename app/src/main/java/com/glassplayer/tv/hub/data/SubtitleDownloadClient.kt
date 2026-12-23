package com.glassplayer.tv.hub.data

import android.content.Context
import com.glassplayer.tv.hub.voice.publishFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/**
 * Subtitle search & download client backed by [HubHttpClient.shared] (HTTP/2 + transparent gzip):
 * 1. Primary: SubDL API v1 search + .zip download + .srt extraction into cacheDir.
 * 2. Fallback: OpenSubtitles REST API v1 search + download.
 */
class SubtitleDownloadClient(
    private val cacheDir: File,
    private val subdlApiKeyProvider: () -> String?,
    private val openSubtitlesApiKeyProvider: () -> String? = { null },
    private val preferredLangProvider: () -> String = { "EN" },
    httpClient: OkHttpClient? = null,
    private val subdlApiBaseUrl: String = SUBDL_API_BASE,
    private val subdlDlBaseUrl: String = SUBDL_DL_BASE,
    private val osApiBaseUrl: String = OS_API_BASE
) {
    constructor(context: Context, keyStore: SecureKeyStore) : this(
        cacheDir = File(context.applicationContext.cacheDir, "hub_subtitles"),
        subdlApiKeyProvider = { keyStore.getSubdlApiKey() },
        openSubtitlesApiKeyProvider = { keyStore.getOpenSubtitlesApiKey() },
        preferredLangProvider = { keyStore.getPreferredSubtitleLang().uppercase() }
    )

    internal var filePublisher: (File, (File) -> Unit) -> Unit = { out, write -> publishFile(out, write = write) }

    private val client: OkHttpClient = (httpClient ?: HubHttpClient.shared)
        .newBuilder()
        .cache(null)
        .connectTimeout(CONNECT_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(READ_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    suspend fun searchSubDl(
        imdbId: String? = null,
        tmdbId: Int? = null,
        title: String? = null,
        mediaType: String = "movie",
        season: Int? = null,
        episode: Int? = null,
        languages: List<String> = listOf("EN")
    ): List<SubtitleCandidate> = withContext(Dispatchers.IO) {
        val apiKey = subdlApiKeyProvider()?.trim()?.takeIf { it.isNotEmpty() }
            ?: return@withContext emptyList()

        val params = linkedMapOf(
            "api_key" to apiKey,
            "type" to if (mediaType.equals("tv", ignoreCase = true)) "tv" else "movie",
            "languages" to languages.joinToString(",") { it.uppercase() },
            "subs_per_page" to "15"
        )
        if (!imdbId.isNullOrBlank()) params["imdb_id"] = imdbId.trim()
        else if (tmdbId != null && tmdbId > 0) params["tmdb_id"] = tmdbId.toString()
        else if (!title.isNullOrBlank()) params["film_name"] = title.trim()

        if (mediaType.equals("tv", ignoreCase = true)) {
            season?.let { params["season_number"] = it.toString() }
            episode?.let { params["episode_number"] = it.toString() }
        }

        val query = params.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        val body = httpGet("$subdlApiBaseUrl?$query") ?: return@withContext emptyList()
        val json = try {
            JSONObject(body)
        } catch (_: JSONException) {
            return@withContext emptyList()
        }
        if (!json.optBoolean("status", false)) return@withContext emptyList()
        val arr = json.optJSONArray("subtitles") ?: return@withContext emptyList()

        buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val relUrl = obj.optString("url").trim().takeIf { it.isNotBlank() } ?: continue
                val fullUrl = resolveSubDlDownloadUrl(relUrl) ?: continue
                val rawLang = obj.optString("lang").trim().takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
                val normLang = normalizeSubtitleLang(rawLang ?: if (languages.size == 1) languages.first() else null)
                add(
                    SubtitleCandidate(
                        id = obj.optString("sd_id", "subdl_$i"),
                        language = normLang,
                        releaseName = obj.optString("release_name").ifBlank { obj.optString("name", "subtitle") },
                        downloadUrl = fullUrl,
                        provider = "SubDL",
                        hearingImpaired = obj.optBoolean("hi", false),
                        rating = obj.optDouble("rating", 0.0)
                    )
                )
            }
        }
    }

    suspend fun downloadSubDlZipAndExtract(
        candidate: SubtitleCandidate,
        cacheKey: String,
        season: Int? = null,
        episode: Int? = null,
        cacheLangOverride: String? = null
    ): File? = withContext(Dispatchers.IO) {
        val safeKey = hashedCachePrefix(cacheKey)
        val safeLang = resolveDeliveredLang(candidate.language, cacheLangOverride)
        val candSuffix = candidateCacheSuffix(candidate.provider, candidate.id, candidate.downloadUrl)
        val outFile = resolveSafeCacheFile("${safeKey}_${safeLang}_${candSuffix}$CACHE_VERSION_SUFFIX.srt") ?: return@withContext null
        findCachedSubtitle(outFile)?.let { return@withContext it }
        if (!isAllowedSubDlUrl(candidate.downloadUrl)) return@withContext null
        val bytes = httpGetBytes(candidate.downloadUrl, ::isAllowedSubDlUrl) ?: return@withContext null
        extractSubtitleFromZip(bytes, outFile, season, episode, filePublisher)
    }

    suspend fun searchOpenSubtitles(
        imdbId: String? = null,
        tmdbId: Int? = null,
        query: String? = null,
        mediaType: String = "movie",
        season: Int? = null,
        episode: Int? = null,
        language: String = "en",
        movieHash: String? = null
    ): List<SubtitleCandidate> = withContext(Dispatchers.IO) {
        val apiKey = openSubtitlesApiKeyProvider()?.trim()?.takeIf { it.isNotEmpty() }
            ?: return@withContext emptyList()

        val params = linkedMapOf(
            "languages" to language.lowercase(),
            "type" to if (mediaType.equals("tv", ignoreCase = true)) "episode" else "movie"
        )
        if (!movieHash.isNullOrBlank()) {
            params["moviehash"] = movieHash.trim().lowercase()
            params["moviehash_match"] = "include"
        }
        if (!imdbId.isNullOrBlank()) {
            params["imdb_id"] = imdbId.trim().removePrefix("tt")
        } else if (tmdbId != null && tmdbId > 0) {
            params["tmdb_id"] = tmdbId.toString()
        } else if (!query.isNullOrBlank()) {
            params["query"] = query.trim()
        }
        if (mediaType.equals("tv", ignoreCase = true)) {
            season?.let { params["season_number"] = it.toString() }
            episode?.let { params["episode_number"] = it.toString() }
        }

        val qs = params.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        val headers = mapOf(
            "Api-Key" to apiKey,
            "User-Agent" to USER_AGENT
        )
        val body = httpGet("$osApiBaseUrl/subtitles?$qs", headers) ?: return@withContext emptyList()
        val arr = try {
            JSONObject(body).optJSONArray("data")
        } catch (_: JSONException) {
            return@withContext emptyList()
        } ?: return@withContext emptyList()

        buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val attrs = item.optJSONObject("attributes") ?: continue
                val files = attrs.optJSONArray("files") ?: continue
                val fileObj = files.optJSONObject(0) ?: continue
                val fileId = fileObj.optInt("file_id", -1)
                if (fileId <= 0) continue
                val isExactHashMatch = attrs.optBoolean("moviehash_match", false)
                val baseRating = attrs.optDouble("ratings", 0.0)
                val rawRelease = attrs.optString("release").ifBlank { fileObj.optString("file_name", "subtitle.srt") }
                val rawLang = attrs.optString("language").trim().takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
                val normLang = normalizeSubtitleLang(rawLang ?: if (!language.contains(',')) language else null)
                add(
                    SubtitleCandidate(
                        id = fileId.toString(),
                        language = normLang,
                        releaseName = if (isExactHashMatch) "Exact Sync · $rawRelease" else rawRelease,
                        downloadUrl = "$osApiBaseUrl/download",
                        provider = "OpenSubtitles",
                        hearingImpaired = attrs.optBoolean("hearing_impaired", false),
                        rating = if (isExactHashMatch) baseRating + 50.0 else baseRating
                    )
                )
            }
        }
    }

    suspend fun downloadOpenSubtitle(
        candidate: SubtitleCandidate,
        cacheKey: String,
        cacheLangOverride: String? = null
    ): File? = withContext(Dispatchers.IO) {
        val fileId = candidate.id.toIntOrNull() ?: return@withContext null
        val safeKey = hashedCachePrefix(cacheKey)
        val safeLang = resolveDeliveredLang(candidate.language, cacheLangOverride)
        val candSuffix = candidateCacheSuffix(candidate.provider, candidate.id, candidate.downloadUrl)
        val outFile = resolveSafeCacheFile("${safeKey}_${safeLang}_os_${candSuffix}$CACHE_VERSION_SUFFIX.srt") ?: return@withContext null
        findCachedSubtitle(outFile)?.let { return@withContext it }
        val link = fetchOpenSubtitlesDownloadLink(fileId) ?: return@withContext null
        val res = httpGetBytesWithMeta(link) ?: return@withContext null
        if (isHtmlResponse(res.contentType, res.bytes)) return@withContext null
        filePublisher(outFile) { it.writeBytes(res.bytes) }
        outFile
    }

    /** Checks disk cache first (0 network bytes on repeat), then SubDL, then OpenSubtitles. */
    suspend fun searchAndDownloadBestSubtitle(
        imdbId: String? = null,
        tmdbId: Int? = null,
        title: String? = null,
        mediaType: String = "movie",
        season: Int? = null,
        episode: Int? = null,
        language: String? = null,
        preferredLang: String = preferredLangProvider()
    ): File? {
        val effectiveLang = providerLangParam(language ?: preferredLang)
        val cacheKey = subtitleCacheKey(imdbId, tmdbId, title, mediaType, season, episode)
        val filePrefix = hashedCachePrefix(cacheKey)
        val requestedLangs = effectiveLang.split(',').map(::normalizeSubtitleLang).filter { it.isNotEmpty() }.toSet()
        val primaryLang = requestedLangs.firstOrNull() ?: "en"
        withContext(Dispatchers.IO) {
            if (!cacheDir.exists()) cacheDir.mkdirs()
            pruneLegacyCacheOnce()
            findCachedSubtitleForRequest(cacheDir, filePrefix, primaryLang, CACHE_VERSION_SUFFIX, SUBTITLE_EXTENSIONS)
        }?.let { return it }

        val subdlCandidates = runCatching {
            searchSubDl(imdbId, tmdbId, title, mediaType, season, episode, listOf(effectiveLang))
        }.getOrDefault(emptyList())
        for (candidate in rankSubtitleCandidates(subdlCandidates).filter { subtitleLangMatches(it.language, requestedLangs) }.take(3)) {
            val file = runCatching { downloadSubDlZipAndExtract(candidate, cacheKey, season, episode) }.getOrNull()
            if (file != null && file.exists()) {
                FlightRecorder.subtitle("download_ok", "provider=SubDL lang=$effectiveLang candidates=${subdlCandidates.size}")
                return file
            }
        }
        val osCandidates = runCatching {
            searchOpenSubtitles(imdbId, tmdbId, title, mediaType, season, episode, effectiveLang.lowercase())
        }.getOrDefault(emptyList())
        for (candidate in rankSubtitleCandidates(osCandidates).filter { subtitleLangMatches(it.language, requestedLangs) }.take(2)) {
            val file = runCatching { downloadOpenSubtitle(candidate, cacheKey) }.getOrNull()
            if (file != null && file.exists()) {
                FlightRecorder.subtitle("download_ok", "provider=OpenSubtitles lang=$effectiveLang candidates=${osCandidates.size}")
                return file
            }
        }
        return null
    }

    /**
     * In-player live subtitle search returning up to [limit] ranked candidates
     * (SubDL non-HI + highest rating first, topped up with OpenSubtitles if fewer than [limit]).
     */
    suspend fun searchSubtitlesList(
        imdbId: String?,
        title: String,
        year: Int? = null,
        season: Int? = null,
        episode: Int? = null,
        language: String? = null,
        limit: Int = 5,
        streamUrl: String? = null
    ): List<OnlineSubtitleCandidate> {
        val safeLimit = limit.coerceAtLeast(1)
        val effectiveLang = providerLangParam(language ?: preferredLangProvider())
        val mediaType = if (season != null && episode != null) "tv" else "movie"
        val cleanTitle = title.trim()

        val subdlCandidates = runCatching {
            searchSubDl(
                imdbId = imdbId,
                title = cleanTitle.takeIf { it.isNotEmpty() },
                mediaType = mediaType,
                season = season,
                episode = episode,
                languages = listOf(effectiveLang)
            )
        }.getOrDefault(emptyList())
            .let(::rankSubtitleCandidates)

        val results = LinkedHashMap<String, OnlineSubtitleCandidate>()
        for (c in subdlCandidates) {
            val online = OnlineSubtitleCandidate(
                id = c.id,
                releaseName = c.releaseName,
                language = c.language,
                source = c.provider,
                downloadUrl = c.downloadUrl,
                isHearingImpaired = c.hearingImpaired,
                rating = c.rating
            )
            results.putIfAbsent("${online.source}:${online.id}", online)
            if (results.size >= safeLimit) break
        }

        if (results.size < safeLimit) {
            val osQuery = when {
                cleanTitle.isEmpty() -> null
                year != null && mediaType == "movie" -> "$cleanTitle $year"
                else -> cleanTitle
            }
            val movieHash = streamUrl?.takeIf { it.isNotBlank() }?.let { url ->
                withContext(Dispatchers.IO) {
                    OpenSubtitlesMovieHasher.computeForHttpStream(url)
                }
            }
            val osCandidates = runCatching {
                searchOpenSubtitles(
                    imdbId = imdbId,
                    query = osQuery,
                    mediaType = mediaType,
                    season = season,
                    episode = episode,
                    language = effectiveLang.lowercase(),
                    movieHash = movieHash
                )
            }.getOrDefault(emptyList())
                .let(::rankSubtitleCandidates)

            for (c in osCandidates) {
                val online = OnlineSubtitleCandidate(
                    id = c.id,
                    releaseName = c.releaseName,
                    language = c.language,
                    source = c.provider,
                    downloadUrl = c.downloadUrl,
                    isHearingImpaired = c.hearingImpaired,
                    rating = c.rating
                )
                results.putIfAbsent("${online.source}:${online.id}", online)
                if (results.size >= safeLimit) break
            }
        }

        return results.values.take(safeLimit)
    }

    /**
     * Downloads an [OnlineSubtitleCandidate] into a unique per-candidate cache file
     * (`${safeKey}_pick_${lang}_${safeId}.srt`) so swapping candidates of the same language
     * never returns a stale cached file from a previous selection.
     */
    suspend fun downloadCandidate(
        candidate: OnlineSubtitleCandidate,
        cacheKey: String,
        season: Int? = null,
        episode: Int? = null
    ): File? = withContext(Dispatchers.IO) {
        val safeKey = hashedCachePrefix(cacheKey)
        val safeLang = resolveDeliveredLang(candidate.language)
        val safeId = candidateCacheSuffix(candidate.source, candidate.id, candidate.downloadUrl)
        // "pick" sits before the language so the automatic lookup never matches a hand-picked file
        val outFile = resolveSafeCacheFile("${safeKey}_pick_${safeLang}_${safeId}$CACHE_VERSION_SUFFIX.srt") ?: return@withContext null
        findCachedSubtitle(outFile)?.let { return@withContext it }

        if (candidate.source.equals("OpenSubtitles", ignoreCase = true)) {
            val fileId = candidate.id.toIntOrNull() ?: return@withContext null
            val downloadEndpoint = candidate.downloadUrl.ifBlank { "$osApiBaseUrl/download" }
            val link = fetchOpenSubtitlesDownloadLink(fileId, downloadEndpoint) ?: return@withContext null
            val res = httpGetBytesWithMeta(link) ?: return@withContext null
            if (isHtmlResponse(res.contentType, res.bytes)) return@withContext null
            filePublisher(outFile) { it.writeBytes(res.bytes) }
            return@withContext outFile
        }

        if (!isAllowedSubDlUrl(candidate.downloadUrl)) return@withContext null
        val res = httpGetBytesWithMeta(candidate.downloadUrl, ::isAllowedSubDlUrl) ?: return@withContext null
        val bytes = res.bytes
        val isZip = bytes.size >= 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()
        if (isZip) return@withContext extractSubtitleFromZip(bytes, outFile, season, episode, filePublisher)
        extractSubtitleFromZip(bytes, outFile, season, episode, filePublisher) ?: run {
            if (bytes.size >= 4 && !isHtmlResponse(res.contentType, bytes)) {
                filePublisher(outFile) { it.writeBytes(bytes) }; outFile
            } else null
        }
    }

    private fun resolveSafeCacheFile(fileName: String): File? {
        if (!cacheDir.exists()) cacheDir.mkdirs()
        pruneLegacyCacheOnce()
        val outFile = File(cacheDir, fileName)
        return try {
            val canonicalBase = cacheDir.canonicalPath
            val canonicalOut = outFile.canonicalPath
            if (canonicalOut.startsWith(canonicalBase + File.separator)) outFile else null
        } catch (_: IOException) {
            null
        }
    }

    @Volatile
    private var legacyCachePruned = false

    /** Best-effort, once per instance: drops pre-versioning cache files and abandoned temp files. */
    @Synchronized
    private fun pruneLegacyCacheOnce() {
        if (legacyCachePruned) return
        legacyCachePruned = true
        runCatching {
            cacheDir.listFiles()?.forEach { f ->
                // A young temp file may be another client's publish in flight.
                val inFlight = f.name.endsWith(".tmp") && System.currentTimeMillis() - f.lastModified() < ABANDONED_TEMP_MS
                if (f.isFile && !inFlight && !isVersionedCacheName(f.name)) f.delete()
            }
        }
    }

    private fun fetchOpenSubtitlesDownloadLink(
        fileId: Int,
        endpoint: String = "$osApiBaseUrl/download"
    ): String? {
        val apiKey = openSubtitlesApiKeyProvider()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val payload = JSONObject().put("file_id", fileId).toString()
        val request = Request.Builder()
            .url(endpoint)
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("Api-Key", apiKey)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .build()
        return client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val respBody = resp.body?.string().orEmpty()
            try {
                JSONObject(respBody).optString("link").takeIf { it.isNotBlank() }
            } catch (_: JSONException) {
                null
            }
        }
    }

    private fun httpGet(url: String, headers: Map<String, String> = emptyMap()): String? {
        val builder = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/json")
        headers.forEach { (k, v) -> builder.header(k, v) }
        return client.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful) null else resp.body?.string()
        }
    }

    private data class HttpBytesResult(val bytes: ByteArray, val contentType: String?)

    internal fun resolveSubDlDownloadUrl(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) return null
        val candidateUrl = when {
            trimmed.startsWith("https://", ignoreCase = true) ||
                trimmed.startsWith("http://", ignoreCase = true) -> trimmed
            trimmed.startsWith("/") && !trimmed.startsWith("//") ->
                "${subdlDlBaseUrl.trimEnd('/')}$trimmed"
            else -> return null
        }
        return candidateUrl.takeIf { isAllowedSubDlUrl(it) }
    }

    internal fun isAllowedSubDlUrl(url: String): Boolean {
        val parsed = url.toHttpUrlOrNull() ?: return false
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return false
        val baseParsed = subdlDlBaseUrl.toHttpUrlOrNull()
        val host = parsed.host.lowercase()
        if (subdlDlBaseUrl == SUBDL_DL_BASE || baseParsed == null) {
            if (parsed.scheme != "https") return false
            return host == "dl.subdl.com" || host == "subdl.com" || host.endsWith(".subdl.com")
        }
        if (parsed.scheme != baseParsed.scheme) return false
        if (parsed.scheme != "https" && parsed.scheme != "http") return false
        return host == baseParsed.host.lowercase() && parsed.port == baseParsed.port
    }

    private fun httpGetBytes(
        url: String,
        urlValidator: ((String) -> Boolean)? = null
    ): ByteArray? = httpGetBytesWithMeta(url, urlValidator)?.bytes

    private fun httpGetBytesWithMeta(
        url: String,
        urlValidator: ((String) -> Boolean)? = null
    ): HttpBytesResult? {
        var currentUrl = url.toHttpUrlOrNull() ?: return null
        if (currentUrl.username.isNotEmpty() || currentUrl.password.isNotEmpty()) return null
        if (urlValidator != null && !urlValidator(currentUrl.toString())) return null

        for (hop in 0..MAX_REDIRECTS) {
            val request = Request.Builder()
                .url(currentUrl)
                .get()
                .build()
            var nextUrl: okhttp3.HttpUrl? = null
            client.newCall(request).execute().use { resp ->
                if (resp.code in REDIRECT_CODES) {
                    if (hop == MAX_REDIRECTS) return null
                    val location = resp.header("Location")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
                    val resolved = currentUrl.resolve(location) ?: return null
                    if (resolved.username.isNotEmpty() || resolved.password.isNotEmpty()) return null
                    // Never allow HTTPS -> HTTP downgrade or unvalidated cross-host redirects
                    if (currentUrl.scheme == "https" && resolved.scheme != "https") return null
                    if (!resolved.host.equals(currentUrl.host, ignoreCase = true) || resolved.port != currentUrl.port) {
                        return null
                    }
                    if (urlValidator != null && !urlValidator(resolved.toString())) return null
                    nextUrl = resolved
                    return@use
                }
                if (!resp.isSuccessful) return null
                val contentType = resp.header("Content-Type")
                val bytes = resp.body?.byteStream()?.use { readBounded(it, MAX_SUBTITLE_BYTES) } ?: return null
                return HttpBytesResult(bytes, contentType)
            }
            currentUrl = nextUrl ?: return null
        }
        return null
    }

    companion object {
        private const val USER_AGENT = "GlassPlayer/3.3.1"
        private const val SUBDL_API_BASE = "https://api.subdl.com/api/v1/subtitles"
        private const val SUBDL_DL_BASE = "https://dl.subdl.com"
        private const val OS_API_BASE = "https://api.opensubtitles.com/api/v1"
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 15_000
        private const val MAX_SUBTITLE_BYTES = 5 * 1024 * 1024 // 5 MiB cap against zip-bombs / huge payloads
        private const val MAX_ZIP_ENTRIES = 64
        private const val MAX_REDIRECTS = 3
        private const val ABANDONED_TEMP_MS = 60 * 60 * 1000L
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

        private fun isHtmlResponse(contentType: String?, bytes: ByteArray): Boolean {
            if (contentType != null && contentType.contains("text/html", ignoreCase = true)) {
                return true
            }
            // Skip optional UTF-8 BOM and leading whitespace, then reject bodies starting with '<' (<!DOCTYPE / <html)
            var idx = 0
            if (bytes.size >= 3 &&
                bytes[0] == 0xEF.toByte() &&
                bytes[1] == 0xBB.toByte() &&
                bytes[2] == 0xBF.toByte()
            ) {
                idx = 3
            }
            while (idx < bytes.size) {
                val c = bytes[idx].toInt() and 0xFF
                if (c == ' '.code || c == '\t'.code || c == '\r'.code || c == '\n'.code) {
                    idx++
                } else {
                    return c == '<'.code
                }
            }
            return false
        }

        private fun readBounded(input: java.io.InputStream, maxBytes: Int): ByteArray? {
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) return null
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }

        private fun drainBounded(input: java.io.InputStream, maxBytes: Int): Int? {
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) return null
            }
            return total
        }

        /**
         * Extracts the first `.srt` (or `.vtt`/`.ass` fallback) entry from a zip byte payload.
         * Guards against zip-slip by writing strictly to [destFile] and caps total entries and extracted size at 5 MiB.
         */
        fun extractFirstSubtitleFromZip(zipBytes: ByteArray, destFile: File): File? =
            extractSubtitleFromZip(zipBytes, destFile, null, null)

        private val SUBTITLE_EXTENSIONS = listOf("srt", "ass", "ssa", "vtt")

        /** Lower-case subtitle extension of [name] (one of srt/ass/ssa/vtt) or null. */
        internal fun subtitleExtensionOf(name: String): String? {
            val ext = name.substringAfterLast('.', "").lowercase()
            return ext.takeIf { it in SUBTITLE_EXTENSIONS }
        }

        /** Cache files written by this version end with this suffix; older (pre-fix) extractions are ignored/pruned. */
        internal const val CACHE_VERSION_SUFFIX = "_v3"

        internal fun isVersionedCacheName(fileName: String): Boolean {
            val ext = subtitleExtensionOf(fileName) ?: return false
            return fileName.dropLast(ext.length + 1).endsWith(CACHE_VERSION_SUFFIX)
        }

        /** Provider language param: blank or "off" fall back to EN; otherwise upper-cased (comma lists allowed). */
        internal fun providerLangParam(raw: String?): String {
            val clean = raw?.trim().orEmpty()
            if (clean.isEmpty() || clean.equals("off", ignoreCase = true)) return "EN"
            return clean.uppercase()
        }

        /**
         * Parses an episode marker from a zip entry path using the shared [EpisodeFileMatcher] rules
         * (directory segments such as `Season 2/` or `Specials/` count). Returns (season or null when only
         * an episode number is present, first episode) or null if none.
         */
        internal fun parseEpisodeMarker(entryName: String): Pair<Int?, Int>? {
            val parsed = EpisodeFileMatcher.parse(entryName) ?: return null
            val first = parsed.episodes.minOrNull() ?: return null
            return parsed.season to first
        }

        /**
         * Pure selector: returns the index into [names] of the subtitle entry to extract, or null.
         * Without a requested episode the best format wins (srt > ass/ssa > vtt, then archive order).
         * With a requested episode only entries whose marker (multi-episode sets included) contains it and
         * whose explicit season does not conflict are eligible; an entry whose season matches beats a
         * season-less one. If no entry carries any episode marker and the archive holds exactly one
         * subtitle, that one is accepted. Otherwise null (ambiguous archive is rejected, never guessed).
         */
        internal fun pickSubtitleEntryIndex(names: List<String>, season: Int?, episode: Int?): Int? {
            val candidates = names.indices.filter { subtitleExtensionOf(names[it]) != null }
            if (candidates.isEmpty()) return null
            fun rank(i: Int): Int = when (subtitleExtensionOf(names[i])) {
                "srt" -> 0
                "ass", "ssa" -> 1
                else -> 2
            }
            val ordered = candidates.sortedWith(compareBy({ rank(it) }, { it }))
            if (episode == null) return ordered.first()
            val parsed = candidates.associateWith { EpisodeFileMatcher.parse(names[it]) }
            val matching = ordered.filter { i ->
                val p = parsed[i] ?: return@filter false
                episode in p.episodes && (p.season == null || season == null || p.season == season)
            }
            if (matching.isNotEmpty()) {
                if (season != null) {
                    matching.firstOrNull { parsed[it]?.season == season }?.let { return it }
                }
                return matching.first()
            }
            if (candidates.size == 1 && parsed[candidates.first()] == null) return candidates.first()
            return null
        }

        /**
         * Extracts the subtitle for ([season], [episode]) from a zip payload, preserving the real format:
         * the result is [destFile] with its extension replaced by the entry's (srt/ass/ssa/vtt) so Media3/MPV
         * detect the format. Same zip-slip / size / entry caps as before.
         */
        fun extractSubtitleFromZip(zipBytes: ByteArray, destFile: File, season: Int?, episode: Int?): File? =
            extractSubtitleFromZip(zipBytes, destFile, season, episode) { out, write -> publishFile(out, write = write) }

        internal fun extractSubtitleFromZip(
            zipBytes: ByteArray, destFile: File, season: Int?, episode: Int?, publisher: (File, (File) -> Unit) -> Unit
        ): File? {
            val names = ArrayList<String>()
            val datas = ArrayList<ByteArray>()
            var totalDecompressed = 0
            var entryCount = 0
            try {
                ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        entryCount++
                        if (entryCount > MAX_ZIP_ENTRIES) return null
                        if (!entry.isDirectory) {
                            val name = entry.name
                            val remaining = MAX_SUBTITLE_BYTES - totalDecompressed
                            if (remaining <= 0) return null
                            if (subtitleExtensionOf(name) != null) {
                                val data = readBounded(zis, remaining) ?: return null
                                totalDecompressed += data.size
                                if (totalDecompressed > MAX_SUBTITLE_BYTES) return null
                                if (data.isNotEmpty()) {
                                    names.add(name)
                                    datas.add(data)
                                }
                            } else {
                                val skipped = drainBounded(zis, remaining) ?: return null
                                totalDecompressed += skipped
                                if (totalDecompressed > MAX_SUBTITLE_BYTES) return null
                            }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            } catch (_: IOException) {
                return null
            }
            val idx = pickSubtitleEntryIndex(names, season, episode) ?: return null
            val ext = subtitleExtensionOf(names[idx]) ?: return null
            val target = File(destFile.parentFile, destFile.nameWithoutExtension + "." + ext)
            publisher(target) { it.writeBytes(datas[idx]) }
            return target
        }

        /** Returns an already-cached subtitle for [base] under any supported extension. */
        internal fun findCachedSubtitle(base: File): File? {
            for (ext in SUBTITLE_EXTENSIONS) {
                val f = File(base.parentFile, base.nameWithoutExtension + "." + ext)
                if (f.exists() && f.length() > 64) return f
            }
            return null
        }

        private val FORCED_OR_PARTIAL_RELEASE_REGEX = Regex(
            "(?i)(?:\\bforced\\b|\\bforeign[\\s._-]+parts\\b|\\bforeign[\\s._-]+only\\b|\\bsigns\\b)"
        )

        internal fun isForcedOrPartialReleaseName(releaseName: String): Boolean =
            releaseName.isNotBlank() && FORCED_OR_PARTIAL_RELEASE_REGEX.containsMatchIn(releaseName)

        internal fun rankSubtitleCandidates(candidates: List<SubtitleCandidate>): List<SubtitleCandidate> =
            candidates.sortedWith(
                compareBy<SubtitleCandidate> { isForcedOrPartialReleaseName(it.releaseName) }
                    .thenBy { it.hearingImpaired }
                    .thenByDescending { it.rating }
            )
    }
}
