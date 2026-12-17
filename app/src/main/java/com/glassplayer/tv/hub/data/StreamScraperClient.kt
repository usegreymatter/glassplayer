package com.glassplayer.tv.hub.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Queries Stremio-protocol addon endpoints in metadata-only mode (no debrid key in URL):
 * - /stream/movie/{imdbId}.json
 * - /stream/series/{imdbId}:{season}:{episode}.json
 *
 * Uses [HubHttpClient.shared] (HTTP/2 + transparent gzip decompression), a 5-minute TTL
 * in-memory LRU cache keyed by `(imdbId, season, episode, scraperUrlsHash)`, and
 * single-flight deduplication so re-entering Detail or re-focusing episodes sends 0 wire bytes.
 */
class StreamScraperClient(
    private val baseUrlsProvider: () -> List<String>,
    httpClient: OkHttpClient? = null
) {
    constructor(keyStore: SecureKeyStore) : this({ keyStore.getScraperBaseUrls() })

    private val client: OkHttpClient = (httpClient ?: HubHttpClient.shared)
        .newBuilder()
        .connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

    private data class CacheEntry(val streams: List<ScraperStream>, val storedAtMs: Long)

    private val responseCache = object : LinkedHashMap<String, CacheEntry>(MAX_CACHE_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<List<ScraperStream>>>()

    fun clearCache() {
        synchronized(responseCache) {
            responseCache.clear()
        }
    }

    /**
     * Checks each Stremio addon URL in parallel (`GET <base>/manifest.json` with 4s timeout)
     * and returns its health status and measured latency.
     */
    suspend fun checkAddonsHealth(urls: List<String>): List<AddonHealthStatus> = coroutineScope {
        val cleaned = urls
            .map { normalizeBaseUrl(it) }
            .filter { it.startsWith("http://") || it.startsWith("https://") }
            .distinct()
        if (cleaned.isEmpty()) return@coroutineScope emptyList()

        val healthClient = client.newBuilder()
            .cache(null)
            .connectTimeout(HEALTH_CHECK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(HEALTH_CHECK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(HEALTH_CHECK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()

        cleaned.map { baseUrl ->
            async(Dispatchers.IO) {
                val startNs = System.nanoTime()
                val fallbackName = deriveSourceName(baseUrl)
                try {
                    val request = Request.Builder()
                        .url("$baseUrl/manifest.json")
                        .get()
                        .header("Accept", "application/json")
                        .header("User-Agent", "GlassPlayerTV/3.4")
                        .build()
                    healthClient.newCall(request).execute().use { resp ->
                        val latencyMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
                        if (!resp.isSuccessful) {
                            return@async AddonHealthStatus(
                                baseUrl = baseUrl,
                                name = fallbackName,
                                isHealthy = false,
                                latencyMs = latencyMs
                            )
                        }
                        val body = resp.peekBody(MAX_MANIFEST_BYTES).string()
                        val manifestName = runCatching {
                            JSONObject(body).optString("name").trim().takeIf { it.isNotEmpty() && it != "null" }
                        }.getOrNull() ?: fallbackName
                        AddonHealthStatus(
                            baseUrl = baseUrl,
                            name = manifestName,
                            isHealthy = true,
                            latencyMs = latencyMs
                        )
                    }
                } catch (_: Throwable) {
                    val latencyMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
                    AddonHealthStatus(
                        baseUrl = baseUrl,
                        name = fallbackName,
                        isHealthy = false,
                        latencyMs = latencyMs
                    )
                }
            }
        }.awaitAll()
    }

    suspend fun fetchMovieStreams(imdbId: String): List<ScraperStream> {
        val cleanId = imdbId.trim()
        if (cleanId.isEmpty()) return emptyList()
        return fetchFromAllAddons("/stream/movie/$cleanId.json")
    }

    suspend fun fetchEpisodeStreams(
        imdbId: String,
        season: Int,
        episode: Int
    ): List<ScraperStream> {
        val cleanId = imdbId.trim()
        if (cleanId.isEmpty()) return emptyList()
        return fetchFromAllAddons("/stream/series/$cleanId:$season:$episode.json")
    }

    suspend fun fetchAndRankMovieStreams(
        imdbId: String,
        tvSupportsDolbyVision: Boolean = false,
        hideCamStreams: Boolean = false,
        preferredAudioLang: String = "en",
        tvSupportsHdr10Plus: Boolean = false
    ): List<RankedStream> =
        StreamRanker.rank(
            fetchMovieStreams(imdbId),
            tvSupportsDolbyVision = tvSupportsDolbyVision,
            hideCamStreams = hideCamStreams,
            preferredAudioLang = preferredAudioLang,
            tvSupportsHdr10Plus = tvSupportsHdr10Plus
        )

    suspend fun fetchAndRankEpisodeStreams(
        imdbId: String,
        season: Int,
        episode: Int,
        tvSupportsDolbyVision: Boolean = false,
        hideCamStreams: Boolean = false,
        preferredAudioLang: String = "en",
        tvSupportsHdr10Plus: Boolean = false
    ): List<RankedStream> =
        StreamRanker.rank(
            fetchEpisodeStreams(imdbId, season, episode),
            tvSupportsDolbyVision = tvSupportsDolbyVision,
            hideCamStreams = hideCamStreams,
            preferredAudioLang = preferredAudioLang,
            tvSupportsHdr10Plus = tvSupportsHdr10Plus
        )

    private suspend fun fetchFromAllAddons(path: String): List<ScraperStream> = coroutineScope {
        val urls = baseUrlsProvider()
            .map { normalizeBaseUrl(it) }
            .filter { it.startsWith("http://") || it.startsWith("https://") }
            .distinct()

        if (urls.isEmpty()) return@coroutineScope emptyList()

        val cacheKey = "$path|${urls.joinToString(",").hashCode()}"
        val now = System.currentTimeMillis()
        synchronized(responseCache) {
            val cached = responseCache[cacheKey]
            if (cached != null) {
                if (now - cached.storedAtMs < CACHE_TTL_MS) {
                    return@coroutineScope cached.streams
                }
                responseCache.remove(cacheKey)
            }
        }

        // Single-flight deduplication for concurrent identical scraper queries.
        val newDeferred = CompletableDeferred<List<ScraperStream>>()
        val existing = inFlight.putIfAbsent(cacheKey, newDeferred)
        if (existing != null) {
            return@coroutineScope existing.await()
        }

        try {
            val allLists = urls.map { baseUrl ->
                async(Dispatchers.IO) {
                    try {
                        fetchSingleAddon(baseUrl, path)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        emptyList() // One broken addon must not hide the others
                    }
                }
            }.awaitAll()

            val deduped = deduplicateStreams(allLists.flatten())
            if (deduped.isNotEmpty()) {
                synchronized(responseCache) {
                    responseCache[cacheKey] = CacheEntry(deduped, System.currentTimeMillis())
                }
            }
            newDeferred.complete(deduped)
            deduped
        } catch (t: Throwable) {
            newDeferred.completeExceptionally(t)
            throw t
        } finally {
            inFlight.remove(cacheKey, newDeferred)
        }
    }

    private fun fetchSingleAddon(baseUrl: String, path: String): List<ScraperStream> {
        val startNs = System.nanoTime()
        val endpoint = "$baseUrl$path"
        val sourceLabel = deriveSourceName(baseUrl)
        val request = Request.Builder()
            .url(endpoint)
            .get()
            .header("Accept", "application/json")
            .header("User-Agent", "GlassPlayerTV/3.1")
            .build()
        return try {
            client.newCall(request).execute().use { resp ->
                val ms = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
                if (!resp.isSuccessful) {
                    FlightRecorder.stream(
                        "addon_http_error",
                        "source=$sourceLabel code=${resp.code} ms=$ms",
                        FlightRecorder.Level.WARN
                    )
                    return emptyList()
                }
                val body = resp.peekBody(MAX_STREAM_RESPONSE_BYTES).string()
                if (body.isBlank()) {
                    FlightRecorder.stream("addon_empty", "source=$sourceLabel ms=$ms", FlightRecorder.Level.WARN)
                    return emptyList()
                }
                val json = JSONObject(body)
                val arr = json.optJSONArray("streams") ?: return emptyList()
                val parsed = buildList(arr.length()) {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val infoHash = obj.optString("infoHash").trim().lowercase()
                        val directUrl = obj.optString("url").takeIf { it.isNotBlank() && it != "null" }
                        if (infoHash.isEmpty() && directUrl == null) continue

                        val name = obj.optString("name").takeIf { it.isNotBlank() }
                        val title = obj.optString("title").ifBlank { obj.optString("description") }
                        val fileIdx = if (obj.has("fileIdx") && !obj.isNull("fileIdx")) obj.optInt("fileIdx") else null
                        val hints = obj.optJSONObject("behaviorHints")
                        val filename = hints?.optString("filename")?.takeIf { it.isNotBlank() && it != "null" }
                        val videoSize = hints?.optLong("videoSize", -1L)?.takeIf { it > 0L }
                        val bingeGroup = hints?.optString("bingeGroup")?.takeIf { it.isNotBlank() && it != "null" }

                        add(
                            parseStreamMetadata(
                                title = title,
                                name = name,
                                filename = filename,
                                infoHash = infoHash,
                                fileIdx = fileIdx,
                                sizeBytesHint = videoSize,
                                source = sourceLabel,
                                bingeGroup = bingeGroup,
                                directUrl = directUrl
                            )
                        )
                    }
                }
                FlightRecorder.stream("addon_ok", "source=$sourceLabel streams=${parsed.size} ms=$ms")
                parsed
            }
        } catch (t: Throwable) {
            val ms = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
            FlightRecorder.error(FlightRecorder.Category.STREAM, "addon_failed", "source=$sourceLabel ms=$ms", t)
            throw t
        }
    }

    private fun deriveSourceName(baseUrl: String): String {
        val host = runCatching { URL(baseUrl).host.lowercase(Locale.US) }.getOrDefault(baseUrl)
        val prefix = host.removePrefix("www.").substringBefore('.')
        return prefix.ifBlank { "Addon" }.replaceFirstChar { it.uppercase() }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 4_000L
        private const val READ_TIMEOUT_MS = 6_000L
        private const val CALL_TIMEOUT_MS = 8_000L
        private const val HEALTH_CHECK_TIMEOUT_MS = 4_000L
        private const val CACHE_TTL_MS = 5L * 60L * 1000L // 5 minutes
        private const val MAX_CACHE_ENTRIES = 64
        private const val MAX_MANIFEST_BYTES = 256L * 1024L
        private const val MAX_STREAM_RESPONSE_BYTES = 2L * 1024L * 1024L

        /**
         * Strips trailing whitespace, `/`, and `/manifest.json` from Stremio addon URLs
         * and normalizes the scheme (`http://` / `https://`) to lowercase while preserving
         * case-sensitive path/config segments so `/stream/...` can always be appended cleanly.
         */
        fun normalizeBaseUrl(raw: String): String {
            var cleaned = raw.trim().trimEnd('/')
            when {
                cleaned.startsWith("https://", ignoreCase = true) ->
                    cleaned = "https://" + cleaned.substring(8)
                cleaned.startsWith("http://", ignoreCase = true) ->
                    cleaned = "http://" + cleaned.substring(7)
            }
            if (cleaned.endsWith("/manifest.json", ignoreCase = true)) {
                cleaned = cleaned.dropLast("/manifest.json".length).trimEnd('/')
            }
            return cleaned
        }

        private val RES_4K = Regex("\\b(2160p|4K|UHD)\\b", RegexOption.IGNORE_CASE)
        private val RES_1080 = Regex("\\b(1080p|FHD)\\b", RegexOption.IGNORE_CASE)
        private val RES_720 = Regex("\\b(720p|HD)\\b", RegexOption.IGNORE_CASE)
        private val RES_480 = Regex("\\b(480p|SD|DVDRip)\\b", RegexOption.IGNORE_CASE)

        private val HDR10_PLUS_REGEX = Regex("(?i)(?:^|[^A-Za-z0-9])(HDR10\\+|HDR10Plus|HDR10P)(?:$|[^A-Za-z0-9])")
        private val DV_REGEX = Regex("(?i)(?:^|[^A-Za-z0-9])(DV|DoVi|Dolby[.\\s-]?Vision)(?:$|[^A-Za-z0-9])")
        private val HDR10_REGEX = Regex("(?i)(?:^|[^A-Za-z0-9])(HDR10|HDR)(?:$|[^A-Za-z0-9])")

        private val AUDIO_ATMOS = Regex("\\bAtmos\\b", RegexOption.IGNORE_CASE)
        private val AUDIO_TRUEHD = Regex("\\bTrueHD\\b", RegexOption.IGNORE_CASE)
        private val AUDIO_DTS_HD_MA = Regex("\\bDTS[-.\\s]?HD[-.\\s]?MA\\b", RegexOption.IGNORE_CASE)
        private val AUDIO_DTS_X = Regex("\\bDTS[-.\\s]?X\\b", RegexOption.IGNORE_CASE)
        private val AUDIO_DDP = Regex("\\b(DDP|DD\\+|EAC3|E-AC-3)(?:[-.\\s]?(5\\.1|7\\.1|2\\.0))?\\b", RegexOption.IGNORE_CASE)
        private val AUDIO_DTS = Regex("\\bDTS\\b", RegexOption.IGNORE_CASE)
        private val AUDIO_AC3 = Regex("\\b(AC3|DD5\\.1|DD\\.5\\.1)\\b", RegexOption.IGNORE_CASE)
        private val AUDIO_AAC = Regex("\\bAAC\\b", RegexOption.IGNORE_CASE)

        private val SIZE_REGEX = Regex("(\\d+(?:[.,]\\d+)?)\\s*(TB|GB|MB)", RegexOption.IGNORE_CASE)
        private val SEEDER_REGEX = Regex("(?:👤|S:)\\s*(\\d+)")
        private val CYRILLIC_REGEX = Regex("[\\u0400-\\u04FF]")

        private val FLAG_TO_LANG: List<Pair<String, String>> = listOf(
            "🇬🇧" to "en",
            "🇺🇸" to "en",
            "🇷🇺" to "ru",
            "🇺🇦" to "uk",
            "🇫🇷" to "fr",
            "🇪🇸" to "es",
            "🇲🇽" to "es",
            "🇩🇪" to "de",
            "🇮🇹" to "it",
            "🇸🇦" to "ar",
            "🇯🇵" to "ja",
            "🇰🇷" to "ko",
            "🇵🇹" to "pt",
            "🇧🇷" to "pt",
            "🇵🇱" to "pl",
            "🇹🇷" to "tr",
            "🇮🇳" to "hi"
        )

        private val TEXT_LANG_PATTERNS: List<Pair<Regex, String>> = listOf(
            Regex("\\b(RUS|RUSSIAN|DUB\\.RUS|MVO|AVO|DVO)\\b", RegexOption.IGNORE_CASE) to "ru",
            Regex("\\b(ENG|ENGLISH)\\b", RegexOption.IGNORE_CASE) to "en",
            Regex("\\b(FRE|FRENCH|TRUEFRENCH|VFF|VFQ|VOSTFR)\\b", RegexOption.IGNORE_CASE) to "fr",
            Regex("\\b(SPA|SPANISH|LATINO|CASTELLANO)\\b", RegexOption.IGNORE_CASE) to "es",
            Regex("\\b(GER|GERMAN|DEUTSCH)\\b", RegexOption.IGNORE_CASE) to "de",
            Regex("\\b(ITA|ITALIAN)\\b", RegexOption.IGNORE_CASE) to "it",
            Regex("\\b(ARA|ARABIC)\\b", RegexOption.IGNORE_CASE) to "ar",
            Regex("\\b(JPN|JAPANESE)\\b", RegexOption.IGNORE_CASE) to "ja",
            Regex("\\b(KOR|KOREAN)\\b", RegexOption.IGNORE_CASE) to "ko",
            Regex("\\b(HIN|HINDI)\\b", RegexOption.IGNORE_CASE) to "hi"
        )

        fun deduplicateStreams(streams: List<ScraperStream>): List<ScraperStream> {
            val map = LinkedHashMap<String, ScraperStream>()
            for (s in streams) {
                val key = if (s.infoHash.isNotBlank()) {
                    "${s.infoHash.lowercase()}:${s.fileIdx ?: -1}"
                } else {
                    s.directUrl?.trim()?.takeIf { it.isNotEmpty() } ?: "${s.title}|${s.filename.orEmpty()}"
                }
                val existing = map[key]
                if (existing == null || richness(s) > richness(existing)) {
                    map[key] = s
                }
            }
            return map.values.toList()
        }

        private fun richness(s: ScraperStream): Int {
            var r = 0
            if (s.filename != null) r += 2
            if (s.sizeBytes != null) r += 2
            if (s.hdrTag != null) r += 1
            if (s.audioTag != null) r += 1
            if (s.languages.isNotEmpty()) r += 1
            return r
        }

        /**
         * Pure Kotlin parser extracting resolution, HDR/DV compatibility, audio codec,
         * file size, seeders, and ordered language tags from Stremio stream metadata.
         */
        fun parseStreamMetadata(
            title: String,
            name: String? = null,
            filename: String? = null,
            infoHash: String,
            fileIdx: Int? = null,
            sizeBytesHint: Long? = null,
            source: String = "",
            bingeGroup: String? = null,
            directUrl: String? = null
        ): ScraperStream {
            val combined = listOfNotNull(name, title, filename).joinToString(" ")
            val resolvedFilename = filename ?: title.lineSequence().firstOrNull()?.trim()

            val resolution = when {
                RES_4K.containsMatchIn(combined) -> "2160p"
                RES_1080.containsMatchIn(combined) -> "1080p"
                RES_720.containsMatchIn(combined) -> "720p"
                RES_480.containsMatchIn(combined) -> "480p"
                else -> null
            }

            val hasHdr10Plus = HDR10_PLUS_REGEX.containsMatchIn(combined)
            val hasDv = DV_REGEX.containsMatchIn(combined)
            val hasHdr10 = HDR10_REGEX.containsMatchIn(combined)

            val hdrTag = when {
                hasHdr10Plus -> "HDR10+"
                hasDv && hasHdr10 -> "HDR+DV"
                hasDv -> "DV"
                hasHdr10 -> "HDR10"
                else -> null
            }

            val audioTag = when {
                AUDIO_ATMOS.containsMatchIn(combined) -> "Atmos"
                AUDIO_TRUEHD.containsMatchIn(combined) -> "TrueHD"
                AUDIO_DTS_HD_MA.containsMatchIn(combined) -> "DTS-HD MA"
                AUDIO_DTS_X.containsMatchIn(combined) -> "DTS-X"
                AUDIO_DDP.containsMatchIn(combined) -> "DDP5.1"
                AUDIO_DTS.containsMatchIn(combined) -> "DTS"
                AUDIO_AC3.containsMatchIn(combined) -> "AC3"
                AUDIO_AAC.containsMatchIn(combined) -> "AAC"
                else -> null
            }

            val sizeBytes = sizeBytesHint ?: parseSizeBytes(title)
            val seeders = SEEDER_REGEX.find(title)?.groupValues?.getOrNull(1)?.toIntOrNull()
            val languages = parseLanguages(combined)

            return ScraperStream(
                infoHash = infoHash.trim().lowercase(),
                fileIdx = fileIdx,
                title = title,
                filename = resolvedFilename,
                sizeBytes = sizeBytes,
                resolution = resolution,
                hdrTag = hdrTag,
                audioTag = audioTag,
                languages = languages,
                source = source,
                seeders = seeders,
                bingeGroup = bingeGroup,
                directUrl = directUrl
            )
        }

        fun parseSizeBytes(text: String): Long? {
            val match = SIZE_REGEX.find(text) ?: return null
            val number = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
            if (!number.isFinite() || number <= 0.0) return null
            val unit = match.groupValues[2].uppercase(Locale.US)
            val multiplier = when (unit) {
                "TB" -> 1024.0 * 1024.0 * 1024.0 * 1024.0
                "GB" -> 1024.0 * 1024.0 * 1024.0
                "MB" -> 1024.0 * 1024.0
                else -> 1.0
            }
            val bytes = number * multiplier
            if (!bytes.isFinite() || bytes <= 0.0 || bytes >= Long.MAX_VALUE.toDouble()) return null
            return bytes.toLong()
        }

        fun parseLanguages(text: String): List<String> {
            val ordered = mutableListOf<Pair<Int, String>>()

            // Cyrillic script signals Russian-first immediately
            val cyrillicMatch = CYRILLIC_REGEX.find(text)
            if (cyrillicMatch != null) {
                ordered += cyrillicMatch.range.first to "ru"
            }

            for ((flag, lang) in FLAG_TO_LANG) {
                val idx = text.indexOf(flag)
                if (idx >= 0) {
                    ordered += idx to lang
                }
            }

            for ((regex, lang) in TEXT_LANG_PATTERNS) {
                val match = regex.find(text)
                if (match != null) {
                    ordered += match.range.first to lang
                }
            }

            return ordered
                .sortedBy { it.first }
                .map { it.second }
                .distinct()
        }
    }
}
