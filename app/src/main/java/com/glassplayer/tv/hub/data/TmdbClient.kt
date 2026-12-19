package com.glassplayer.tv.hub.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.text.Normalizer
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class PersonFilmographyResult(
    val personId: Int,
    val personName: String,
    val knownForDepartment: String,
    val credits: List<MediaItemMeta>
)

data class ParsedPersonQuery(
    val personName: String,
    val mediaTypeFilter: String? = null, // "movie" | "tv" | null (all)
    val minYear: Int? = null,
    val maxYear: Int? = null,
    val timeframeLabel: String? = null,
    val isExplicitPersonIntent: Boolean = false,
    val isDirectorOnly: Boolean = false,
    /** Set for franchise/genre phrases like "Batman movies": search titles for this, not a person. */
    val titleSearchQuery: String? = null
)

/**
 * TMDB v3 REST client backed by the shared [HubHttpClient] (HTTP/2 + transparent gzip + disk cache),
 * with 10-minute in-memory LRU caching and single-flight request deduplication.
 * Supports both v3 API keys (?api_key=...) and v4 Read Access Tokens (Authorization: Bearer ...).
 */
class TmdbClient(
    private val apiKeyProvider: () -> String?,
    private val baseUrl: String = BASE_URL,
    httpClient: OkHttpClient? = null,
    cinemetaBaseUrl: String = CinemetaFallback.DEFAULT_BASE_URL,
    internal val todayProvider: () -> LocalDate = { LocalDate.now() },
    private val diskCache: TmdbDiskCache? = null,
    private val languageProvider: () -> String = { ContentLanguage.tag() }
) {
    constructor(keyStore: SecureKeyStore) : this(
        apiKeyProvider = { keyStore.getEffectiveTmdbApiKey() },
        diskCache = HubHttpClient.tmdbCacheDir?.let { TmdbDiskCache(it) }
    )

    private val client: OkHttpClient = (httpClient ?: HubHttpClient.shared)
        .newBuilder()
        // OkHttp's own cache stays off for TMDB on purpose: it would persist the request URL (which carries
        // `api_key` for v3 keys). Persistence is handled by [diskCache], keyed without credentials.
        .cache(null)
        .connectTimeout(CONNECT_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(READ_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        .callTimeout(CALL_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        .build()

    private val cinemeta = CinemetaFallback(baseUrl = cinemetaBaseUrl, client = client, languageProvider = languageProvider)

    internal fun hasApiKey(): Boolean = !apiKeyProvider()?.trim().isNullOrEmpty()

    private data class CacheEntry(val body: String, val storedAtMs: Long)
    private data class LogoCacheEntry(val logoPath: String?)

    private val responseCache = object : LinkedHashMap<String, CacheEntry>(MAX_CACHE_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    private val logoCache = object : LinkedHashMap<String, LogoCacheEntry>(MAX_LOGO_CACHE_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LogoCacheEntry>?): Boolean =
            size > MAX_LOGO_CACHE_ENTRIES
    }

    private val inFlightRequests = ConcurrentHashMap<String, CompletableDeferred<String>>()
    internal val genreCatalog = GenreCatalog()

    fun clearCache() {
        synchronized(responseCache) {
            responseCache.clear()
        }
        synchronized(logoCache) {
            logoCache.clear()
        }
        diskCache?.clear()
    }

    suspend fun trending(
        mediaType: String = "all",
        timeWindow: String = "week",
        page: Int = 1,
        kidsMode: Boolean = false
    ): List<MediaItemMeta> = withContext(Dispatchers.IO) {
        val safeType = when (mediaType.lowercase()) {
            "movie", "tv", "all" -> mediaType.lowercase()
            else -> "all"
        }
        val today = todayProvider()
        if (!hasApiKey()) {
            val raw = if (safeType == "all") {
                cinemeta.trending("movie").take(15) + cinemeta.trending("tv").take(15)
            } else {
                cinemeta.trending(safeType)
            }
            return@withContext raw.filter { isReleasedYet(null, today = today, year = it.year) }
        }
        if (kidsMode) return@withContext kidsDiscover(safeType, page) // /trending has no rating filter
        val safeWindow = if (timeWindow.equals("day", ignoreCase = true)) "day" else "week"
        val params = linkedMapOf("page" to page.coerceAtLeast(1).toString())
        val json = getJson("/trending/$safeType/$safeWindow", params)
        parseResultsArray(
            json.optJSONArray("results"),
            defaultMediaType = if (safeType == "all") null else safeType,
            excludeAdult = kidsMode,
            excludeUnreleased = true,
            today = today
        )
    }

    suspend fun popular(
        mediaType: String = "movie",
        page: Int = 1,
        kidsMode: Boolean = false
    ): List<MediaItemMeta> = withContext(Dispatchers.IO) {
        val safeType = if (mediaType.equals("tv", ignoreCase = true)) "tv" else "movie"
        val today = todayProvider()
        if (!hasApiKey()) {
            return@withContext cinemeta.trending(safeType)
                .filter { isReleasedYet(null, today = today, year = it.year) }
        }
        val safePage = page.coerceAtLeast(1)
        if (kidsMode && safeType == "movie") {
            val params = linkedMapOf(
                "sort_by" to "popularity.desc",
                "include_adult" to "false",
                "certification_country" to "US",
                "certification.lte" to "PG-13",
                "release_date.lte" to today.toString(),
                "page" to safePage.toString()
            )
            val json = getJson("/discover/movie", params)
            return@withContext parseResultsArray(
                json.optJSONArray("results"),
                defaultMediaType = "movie",
                excludeAdult = true,
                excludeUnreleased = true,
                today = today
            )
        }
        val params = linkedMapOf("page" to safePage.toString())
        if (kidsMode) {
            params["include_adult"] = "false"
        }
        val json = getJson("/$safeType/popular", params)
        parseResultsArray(
            json.optJSONArray("results"),
            defaultMediaType = safeType,
            excludeAdult = kidsMode,
            excludeUnreleased = true,
            today = today
        )
    }

    suspend fun movieDetails(
        tmdbId: Int,
        watchRegion: String = "US"
    ): MediaDetailsResult = withContext(Dispatchers.IO) {
        if (!hasApiKey() || tmdbId < 0) {
            return@withContext cinemeta.details("movie", tmdbId)
        }
        val json = getJson(
            "/movie/$tmdbId",
            mapOf(
                "append_to_response" to "external_ids,recommendations,similar,watch/providers,credits,videos,images",
                "include_image_language" to "en,null"
            )
        )
        val meta = parseDetailsItem(json, mediaType = "movie", watchRegion = watchRegion)
        synchronized(logoCache) {
            logoCache["movie:$tmdbId"] = LogoCacheEntry(meta.logoPath)
        }
        val today = todayProvider()
        val rawRecs = parseResultsArray(
            json.optJSONObject("recommendations")?.optJSONArray("results"),
            defaultMediaType = "movie",
            excludeUnreleased = true,
            today = today
        )
        val rawSimilar = parseResultsArray(
            json.optJSONObject("similar")?.optJSONArray("results"),
            defaultMediaType = "movie",
            excludeUnreleased = true,
            today = today
        )
        val rankedRecs = rankSimilarTitles(
            source = meta,
            recommendations = rawRecs,
            fallbackPool = rawSimilar,
            limit = maxOf(18, rawRecs.size)
        )
        val creditsObj = json.optJSONObject("credits")
        val cast = parseCast(creditsObj?.optJSONArray("cast"))
        val director = parseDirector(json, creditsObj, mediaType = "movie")
        val trailerKey = parseTrailerYoutubeKey(json.optJSONObject("videos")?.optJSONArray("results"))
        val collObj = json.optJSONObject("belongs_to_collection")
        val collectionId = collObj?.optInt("id", -1)?.takeIf { it > 0 }
        val collectionName = collObj?.optString("name")?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
        MediaDetailsResult(
            meta = meta,
            recommendations = rankedRecs,
            similar = emptyList(),
            director = director,
            cast = cast,
            trailerYoutubeKey = trailerKey,
            collectionId = collectionId,
            collectionName = collectionName
        )
    }

    suspend fun tvDetails(
        tmdbId: Int,
        watchRegion: String = "US"
    ): MediaDetailsResult = withContext(Dispatchers.IO) {
        if (!hasApiKey() || tmdbId < 0) {
            return@withContext cinemeta.details("tv", tmdbId)
        }
        val json = getJson(
            "/tv/$tmdbId",
            mapOf(
                "append_to_response" to "external_ids,recommendations,similar,watch/providers,credits,videos,images",
                "include_image_language" to "en,null"
            )
        )
        val meta = parseDetailsItem(json, mediaType = "tv", watchRegion = watchRegion)
        synchronized(logoCache) {
            logoCache["tv:$tmdbId"] = LogoCacheEntry(meta.logoPath)
        }
        val today = todayProvider()
        val rawRecs = parseResultsArray(
            json.optJSONObject("recommendations")?.optJSONArray("results"),
            defaultMediaType = "tv",
            excludeUnreleased = true,
            today = today
        )
        val rawSimilar = parseResultsArray(
            json.optJSONObject("similar")?.optJSONArray("results"),
            defaultMediaType = "tv",
            excludeUnreleased = true,
            today = today
        )
        val rankedRecs = rankSimilarTitles(
            source = meta,
            recommendations = rawRecs,
            fallbackPool = rawSimilar,
            limit = maxOf(18, rawRecs.size)
        )
        val seasons = parseSeasons(json.optJSONArray("seasons"))
        val creditsObj = json.optJSONObject("credits")
        val cast = parseCast(creditsObj?.optJSONArray("cast"))
        val director = parseDirector(json, creditsObj, mediaType = "tv")
        val trailerKey = parseTrailerYoutubeKey(json.optJSONObject("videos")?.optJSONArray("results"))
        val lastEpObj = json.optJSONObject("last_episode_to_air")
        val latestAiredSeason = if (lastEpObj != null && lastEpObj.has("season_number") && !lastEpObj.isNull("season_number")) {
            lastEpObj.optInt("season_number", -1).takeIf { it >= 0 }
        } else null
        val latestAiredEpisode = if (lastEpObj != null && lastEpObj.has("episode_number") && !lastEpObj.isNull("episode_number")) {
            lastEpObj.optInt("episode_number", -1).takeIf { it > 0 }
        } else null
        if (latestAiredSeason != null && latestAiredEpisode != null) {
            synchronized(latestAiredCache) {
                latestAiredCache[tmdbId] = latestAiredSeason to latestAiredEpisode
            }
        }
        MediaDetailsResult(
            meta = meta,
            recommendations = rankedRecs,
            similar = emptyList(),
            seasons = seasons,
            numberOfSeasons = json.optInt("number_of_seasons", seasons.size),
            director = director,
            cast = cast,
            trailerYoutubeKey = trailerKey,
            latestAiredSeason = latestAiredSeason,
            latestAiredEpisode = latestAiredEpisode
        )
    }

    fun getCachedLogoPath(mediaType: String, tmdbId: Int): String? {
        if (tmdbId <= 0) return null
        val safeType = if (mediaType.equals("tv", ignoreCase = true)) "tv" else "movie"
        val cacheKey = "$safeType:$tmdbId"
        return synchronized(logoCache) {
            logoCache[cacheKey]?.logoPath
        }
    }

    suspend fun fetchLogoPath(mediaType: String, tmdbId: Int): String? {
        if (tmdbId <= 0 || !hasApiKey()) return null
        val safeType = if (mediaType.equals("tv", ignoreCase = true)) "tv" else "movie"
        val cacheKey = "$safeType:$tmdbId"
        synchronized(logoCache) {
            logoCache[cacheKey]?.let { return it.logoPath }
        }
        return withContext(Dispatchers.IO) {
            runCatching {
                val json = getJson(
                    "/$safeType/$tmdbId/images",
                    mapOf("include_image_language" to "en,null")
                )
                val best = selectBestLogoPath(json.optJSONArray("logos"))
                synchronized(logoCache) {
                    logoCache[cacheKey] = LogoCacheEntry(best)
                }
                best
            }.getOrNull()
        }
    }

    suspend fun getCollection(collectionId: Int): CollectionInfo? = withContext(Dispatchers.IO) {
        if (collectionId <= 0) return@withContext null
        runCatching {
            val json = getJson("/collection/$collectionId")
            val id = json.optInt("id", collectionId)
            val name = json.optString("name").trim().ifEmpty { "Collection" }
            val parts = parseResultsArray(json.optJSONArray("parts"), defaultMediaType = "movie", strict = false)
                .sortedWith(
                    compareBy<MediaItemMeta> { it.year ?: Int.MAX_VALUE }
                        .thenBy { it.tmdbId }
                )
            CollectionInfo(id = id, name = name, parts = parts)
        }.getOrNull()
    }

    private val latestAiredCache = object : LinkedHashMap<Int, Pair<Int, Int>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Pair<Int, Int>>?): Boolean = size > 64
    }

    suspend fun getLatestAiredEpisode(tvTmdbId: Int): Pair<Int, Int>? = withContext(Dispatchers.IO) {
        if (tvTmdbId <= 0) return@withContext null
        synchronized(latestAiredCache) { latestAiredCache[tvTmdbId] }?.let { return@withContext it }
        runCatching {
            // Lightweight base /tv/{id} (~4 KB) instead of full append_to_response (~250 KB)
            val json = getJson("/tv/$tvTmdbId")
            val lastEp = json.optJSONObject("last_episode_to_air") ?: return@runCatching null
            val season = lastEp.optInt("season_number", 0).takeIf { it > 0 } ?: return@runCatching null
            val episode = lastEp.optInt("episode_number", 0).takeIf { it > 0 } ?: return@runCatching null
            val pair = season to episode
            synchronized(latestAiredCache) { latestAiredCache[tvTmdbId] = pair }
            pair
        }.getOrNull()
    }

    suspend fun getImdbId(mediaType: String, tmdbId: Int): String? = withContext(Dispatchers.IO) {
        if (tmdbId < 0) return@withContext cinemeta.resolveImdbId(tmdbId)
        if (tmdbId == 0 || !hasApiKey()) return@withContext null
        val type = if (mediaType.equals("tv", ignoreCase = true)) "tv" else "movie"
        runCatching {
            // Tiny /external_ids payload (<200 bytes) instead of full details
            val json = getJson("/$type/$tmdbId/external_ids")
            json.optString("imdb_id").trim().takeIf { it.startsWith("tt") }
        }.getOrNull()
    }

    suspend fun getPersonCredits(personId: Int): List<MediaItemMeta> = withContext(Dispatchers.IO) {
        if (personId <= 0) return@withContext emptyList()
        val json = getJson("/person/$personId/combined_credits")
        data class RankedCredit(
            val meta: MediaItemMeta,
            val popularity: Double,
            val voteCount: Int
        )

        val merged = LinkedHashMap<String, RankedCredit>()

        fun absorb(arr: JSONArray?, requireDirector: Boolean) {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (requireDirector && !obj.optString("job").equals("Director", ignoreCase = true)) {
                    continue
                }
                val mediaType = obj.optString("media_type").lowercase()
                if (mediaType != "movie" && mediaType != "tv") continue
                val meta = parseSingleMediaResult(obj, mediaType) ?: continue
                if (meta.tmdbId <= 0) continue
                val key = "${meta.mediaType}:${meta.tmdbId}"
                val popularity = obj.optDouble("popularity", 0.0)
                val voteCount = obj.optInt("vote_count", 0)
                val existing = merged[key]
                if (existing == null || popularity > existing.popularity ||
                    (popularity == existing.popularity && voteCount > existing.voteCount)
                ) {
                    merged[key] = RankedCredit(meta, popularity, voteCount)
                }
            }
        }

        absorb(json.optJSONArray("cast"), requireDirector = false)
        absorb(json.optJSONArray("crew"), requireDirector = true)

        merged.values
            .sortedWith(
                compareByDescending<RankedCredit> { it.popularity }
                    .thenByDescending { it.voteCount }
                    .thenByDescending { it.meta.rating }
            )
            .take(24)
            .map { it.meta }
    }

    suspend fun seasonEpisodes(
        tvTmdbId: Int,
        seasonNumber: Int
    ): List<TvEpisodeMeta> = withContext(Dispatchers.IO) {
        if (!hasApiKey() || tvTmdbId < 0) {
            return@withContext cinemeta.seasonEpisodes(tvTmdbId, seasonNumber)
        }
        val json = getJson("/tv/$tvTmdbId/season/$seasonNumber")
        val arr = json.optJSONArray("episodes") ?: return@withContext emptyList()
        buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                add(
                    TvEpisodeMeta(
                        tmdbId = obj.optInt("id", 0),
                        seasonNumber = obj.optInt("season_number", seasonNumber),
                        episodeNumber = obj.optInt("episode_number", i + 1),
                        title = obj.optString("name", "Episode ${i + 1}"),
                        overview = obj.optString("overview", ""),
                        stillPath = obj.optString("still_path").takeIf { it.isNotBlank() && it != "null" },
                        airDate = obj.optString("air_date").takeIf { it.isNotBlank() && it != "null" },
                        runtimeMin = obj.optInt("runtime", -1).takeIf { it > 0 },
                        rating = obj.optDouble("vote_average", 0.0)
                    )
                )
            }
        }
    }

    suspend fun searchMulti(
        query: String,
        page: Int = 1,
        kidsMode: Boolean = false
    ): List<MediaItemMeta> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isEmpty()) return@withContext emptyList()
        if (!hasApiKey()) {
            return@withContext cinemeta.search(clean)
        }
        val json = getJson(
            "/search/multi",
            mapOf(
                "query" to clean,
                "include_adult" to "false",
                "page" to page.coerceAtLeast(1).toString()
            )
        )
        parseMultiSearchResults(json.optJSONArray("results"), excludeAdult = kidsMode)
    }

    suspend fun searchPersonFilmography(
        query: String,
        kidsMode: Boolean = false,
        limit: Int = 40
    ): PersonFilmographyResult? = withContext(Dispatchers.IO) {
        if (!hasApiKey() || limit <= 0) return@withContext null
        val cleanPersonQuery = extractPersonQuery(query)
        if (cleanPersonQuery.length < 2) return@withContext null

        try {
            val searchJson = getJson(
                "/search/person",
                linkedMapOf(
                    "query" to cleanPersonQuery,
                    "include_adult" to "false",
                    "page" to "1"
                )
            )
            val resultsArr = searchJson.optJSONArray("results") ?: return@withContext null
            val normQuery = normalizePersonName(cleanPersonQuery)

            var exactMatch: JSONObject? = null
            var firstStrongMatch: JSONObject? = null
            val maxCandidates = minOf(resultsArr.length(), 8)
            for (i in 0 until maxCandidates) {
                val personObj = resultsArr.optJSONObject(i) ?: continue
                if (kidsMode && personObj.optBoolean("adult", false)) continue
                val id = personObj.optInt("id", -1)
                val name = personObj.optString("name", "").trim()
                if (id <= 0 || name.isEmpty()) continue
                if (!isStrongPersonNameMatch(cleanPersonQuery, name)) continue

                if (normalizePersonName(name) == normQuery) {
                    exactMatch = personObj
                    break
                }
                if (firstStrongMatch == null) {
                    firstStrongMatch = personObj
                }
            }

            val chosen = exactMatch ?: firstStrongMatch ?: return@withContext null
            val personId = chosen.optInt("id", -1)
            val personName = chosen.optString("name", "").trim()
            if (personId <= 0 || personName.isEmpty()) return@withContext null
            val knownForDepartment = chosen.optString("known_for_department", "Acting")
                .trim()
                .ifEmpty { "Acting" }

            val creditsJson = getJson("/person/$personId/combined_credits")
            val today = todayProvider()
            val directorIntent = isDirectorQuery(query)
            val includeDirectorCrew = directorIntent || knownForDepartment.equals("Directing", ignoreCase = true)

            data class RankedCredit(
                val meta: MediaItemMeta,
                val popularity: Double,
                val voteCount: Int
            )

            val filteredMap = LinkedHashMap<String, RankedCredit>()
            val fallbackAllMap = LinkedHashMap<String, RankedCredit>()

            fun absorbArray(arr: JSONArray?, requireDirector: Boolean) {
                if (arr == null) return
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    if (kidsMode && obj.optBoolean("adult", false)) continue
                    if (requireDirector && !obj.optString("job").equals("Director", ignoreCase = true)) {
                        continue
                    }
                    val mediaType = obj.optString("media_type").lowercase()
                    if (mediaType != "movie" && mediaType != "tv") continue
                    val rawDate = if (mediaType == "tv") {
                        obj.optString("first_air_date")
                    } else {
                        obj.optString("release_date")
                    }
                    if (!isReleasedYet(rawDate, today = today)) continue
                    val meta = parseSingleMediaResult(obj, mediaType) ?: continue
                    if (meta.tmdbId <= 0) continue

                    val key = "${meta.mediaType}:${meta.tmdbId}"
                    val popularity = obj.optDouble("popularity", 0.0).let { if (it.isNaN()) 0.0 else it }
                    val voteCount = obj.optInt("vote_count", 0)
                    val ranked = RankedCredit(meta, popularity, voteCount)

                    fun putIfBetter(target: LinkedHashMap<String, RankedCredit>) {
                        val existing = target[key]
                        if (existing == null ||
                            ranked.popularity > existing.popularity ||
                            (ranked.popularity == existing.popularity && ranked.voteCount > existing.voteCount)
                        ) {
                            target[key] = ranked
                        }
                    }

                    putIfBetter(fallbackAllMap)
                    if (requireDirector || !isSelfOrTalkShowCredit(obj, mediaType)) {
                        putIfBetter(filteredMap)
                    }
                }
            }

            if (directorIntent) {
                absorbArray(creditsJson.optJSONArray("crew"), requireDirector = true)
                if (filteredMap.isEmpty() && fallbackAllMap.isEmpty()) {
                    absorbArray(creditsJson.optJSONArray("cast"), requireDirector = false)
                }
            } else {
                absorbArray(creditsJson.optJSONArray("cast"), requireDirector = false)
                if (includeDirectorCrew) {
                    absorbArray(creditsJson.optJSONArray("crew"), requireDirector = true)
                }
            }

            val chosenPool = if (filteredMap.isNotEmpty()) filteredMap.values else fallbackAllMap.values
            val credits = chosenPool
                .sortedWith(
                    compareByDescending<RankedCredit> { it.popularity }
                        .thenByDescending { it.meta.rating }
                        .thenByDescending { it.voteCount }
                )
                .take(limit)
                .map { it.meta }

            PersonFilmographyResult(
                personId = personId,
                personName = personName,
                knownForDepartment = knownForDepartment,
                credits = credits
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    suspend fun discoverByProvider(
        provider: StreamingProvider,
        mediaType: String = "movie",
        watchRegion: String = "US",
        genreId: Int? = null,
        genreName: String? = null,
        minYear: Int? = null,
        maxYear: Int? = null,
        minRating: Double? = null,
        maxRuntimeMin: Int? = null,
        sortBy: String = "popularity.desc",
        page: Int = 1,
        withGenres: String? = null,
        withOriginalLanguage: String? = null,
        kidsMode: Boolean = false
    ): List<MediaItemMeta> = withContext(Dispatchers.IO) {
        val safeType = if (mediaType.equals("tv", ignoreCase = true)) "tv" else "movie"
        val today = todayProvider()
        if (!hasApiKey()) {
            return@withContext cinemeta.trending(safeType)
                .filter { isReleasedYet(null, today = today, year = it.year) }
        }
        val resolvedGenres = resolveGenresParam(withGenres, genreId, genreName, safeType)
        val params = linkedMapOf(
            "sort_by" to sortBy,
            "include_adult" to "false",
            "page" to page.coerceAtLeast(1).toString(),
            "watch_region" to watchRegion.uppercase()
        )
        if (kidsMode && safeType == "movie") {
            params["certification_country"] = "US"
            params["certification.lte"] = "PG-13"
        }
        provider.tmdbProviderId?.let { params["with_watch_providers"] = it.toString() }
        resolvedGenres?.let { params["with_genres"] = it }
        minRating?.let { params["vote_average.gte"] = it.toString() }
        maxRuntimeMin?.let { params["with_runtime.lte"] = it.toString() }
        val askedLanguage = withOriginalLanguage?.trim()?.lowercase()?.takeIf { it.length == 2 }
        askedLanguage?.let { params["with_original_language"] = it }

        val todayIso = today.toString()
        if (safeType == "movie") {
            minYear?.let { params["primary_release_date.gte"] = "$it-01-01" }
            maxYear?.let { params["primary_release_date.lte"] = "$it-12-31" }
            params["release_date.lte"] = todayIso
        } else {
            minYear?.let { params["first_air_date.gte"] = "$it-01-01" }
            val maxAirDate = maxYear?.let { "$it-12-31" }
            params["first_air_date.lte"] = if (maxAirDate != null && maxAirDate < todayIso) maxAirDate else todayIso
        }

        val json = getJson("/discover/$safeType", params)
        val items = parseResultsArray(
            json.optJSONArray("results"),
            defaultMediaType = safeType,
            excludeAdult = kidsMode,
            excludeUnreleased = true,
            today = today,
            strict = askedLanguage == null // an explicitly requested language is never filtered
        )
        if (provider != StreamingProvider.ALL) {
            items.map { item ->
                if (provider in item.providers) item else item.copy(providers = item.providers + provider)
            }
        } else {
            items
        }
    }

    suspend fun discoverByGenre(
        mediaType: String,
        genreId: Int,
        page: Int = 1,
        kidsMode: Boolean = false
    ): List<MediaItemMeta> = withContext(Dispatchers.IO) {
        val safeType = if (mediaType.equals("tv", ignoreCase = true)) "tv" else "movie"
        val today = todayProvider()
        if (!hasApiKey()) {
            val items = cinemeta.trending(safeType)
                .filter { isReleasedYet(null, today = today, year = it.year) }
            val targetGenre = GENRE_ID_TO_NAME[genreId]
            if (targetGenre != null) {
                val keywords = buildList {
                    add(targetGenre.lowercase())
                    if (targetGenre.contains("Sci-Fi", ignoreCase = true)) add("science fiction")
                    targetGenre.split('&')
                        .map { it.trim().lowercase() }
                        .filter { it.isNotEmpty() }
                        .forEach { add(it) }
                }.distinct()
                val matched = items.filter { item ->
                    item.genres.any { g ->
                        val gl = g.lowercase()
                        keywords.any { kw -> gl == kw || gl.contains(kw) || kw.contains(gl) }
                    }
                }
                if (matched.isNotEmpty()) return@withContext matched
            }
            return@withContext items
        }
        val params = linkedMapOf(
            "with_genres" to genreId.toString(),
            "sort_by" to "popularity.desc",
            "include_adult" to "false",
            "page" to page.coerceAtLeast(1).toString()
        )
        if (safeType == "movie") {
            params["release_date.lte"] = today.toString()
            if (kidsMode) {
                params["certification_country"] = "US"
                params["certification.lte"] = "PG-13"
            }
        } else {
            params["first_air_date.lte"] = today.toString()
        }
        val json = getJson("/discover/$safeType", params)
        parseResultsArray(
            json.optJSONArray("results"),
            defaultMediaType = safeType,
            excludeAdult = kidsMode,
            excludeUnreleased = true,
            today = today
        )
    }

    suspend fun recommendations(
        mediaType: String,
        tmdbId: Int,
        page: Int = 1,
        kidsMode: Boolean = false,
        sourceMeta: MediaItemMeta? = null
    ): List<MediaItemMeta> = withContext(Dispatchers.IO) {
        val safeType = if (mediaType.equals("tv", ignoreCase = true)) "tv" else "movie"
        if (tmdbId <= 0) return@withContext emptyList()
        val today = todayProvider()
        val effectiveSource = sourceMeta ?: MediaItemMeta(
            tmdbId = tmdbId,
            mediaType = safeType,
            title = ""
        )
        if (!hasApiKey()) {
            val trending = cinemeta.trending(safeType)
                .filter { isReleasedYet(null, today = today, year = it.year) }
            return@withContext rankSimilarTitles(
                source = effectiveSource,
                recommendations = trending,
                limit = 18
            )
        }
        val safePage = page.coerceAtLeast(1)
        val params = linkedMapOf("page" to safePage.toString())
        val recs = runCatching {
            val json = getJson("/$safeType/$tmdbId/recommendations", params)
            parseResultsArray(
                json.optJSONArray("results"),
                defaultMediaType = safeType,
                excludeAdult = kidsMode,
                excludeUnreleased = true,
                today = today
            )
        }.getOrDefault(emptyList())

        val rankedRecsOnly = rankSimilarTitles(
            source = effectiveSource,
            recommendations = recs,
            limit = 18
        )
        val topGenreIds = effectiveSource.genres
            .mapNotNull { genreIdForName(it, safeType) }
            .distinct()
            .take(2)

        val discoverFallback = if (rankedRecsOnly.size < 10 || topGenreIds.isNotEmpty()) {
            fun buildDiscoverParams(genreIds: List<Int>): LinkedHashMap<String, String> {
                val p = linkedMapOf(
                    "sort_by" to "popularity.desc",
                    "include_adult" to "false",
                    "page" to safePage.toString(),
                    "vote_average.gte" to "6.6",
                    "vote_count.gte" to "250"
                )
                if (genreIds.isNotEmpty()) {
                    p["with_genres"] = genreIds.joinToString(",")
                }
                if (safeType == "movie") {
                    p["release_date.lte"] = today.toString()
                    if (kidsMode) {
                        p["certification_country"] = "US"
                        p["certification.lte"] = "PG-13"
                    }
                } else {
                    p["first_air_date.lte"] = today.toString()
                }
                return p
            }

            val primary = runCatching {
                val json = getJson("/discover/$safeType", buildDiscoverParams(topGenreIds))
                parseResultsArray(
                    json.optJSONArray("results"),
                    defaultMediaType = safeType,
                    excludeAdult = kidsMode,
                    excludeUnreleased = true,
                    today = today
                )
            }.getOrDefault(emptyList())

            if (primary.size < 5 && topGenreIds.size > 1) {
                val broadened = runCatching {
                    val json = getJson("/discover/$safeType", buildDiscoverParams(listOf(topGenreIds.first())))
                    parseResultsArray(
                        json.optJSONArray("results"),
                        defaultMediaType = safeType,
                        excludeAdult = kidsMode,
                        excludeUnreleased = true,
                        today = today
                    )
                }.getOrDefault(emptyList())
                (primary + broadened).distinctBy { it.tmdbId }
            } else {
                primary
            }
        } else {
            emptyList()
        }

        rankSimilarTitles(
            source = effectiveSource,
            recommendations = recs,
            fallbackPool = discoverFallback,
            limit = 18
        )
    }

    suspend fun discoverByVibe(
        vibe: DiscoveryVibe,
        mediaType: String = "movie",
        page: Int = 1,
        kidsMode: Boolean = false
    ): List<MediaItemMeta> = withContext(Dispatchers.IO) {
        val safeType = if (mediaType.equals("tv", ignoreCase = true)) "tv" else "movie"
        val today = todayProvider()
        if (!hasApiKey()) {
            val fallback = cinemeta.trending(safeType)
                .filter { isReleasedYet(null, today = today, year = it.year) }
            val filtered = fallback.filter { it.rating >= (vibe.minRating - 0.5) }
            return@withContext filtered.ifEmpty { fallback }
        }
        val params = linkedMapOf(
            "sort_by" to vibe.sortBy,
            "include_adult" to "false",
            "page" to page.coerceAtLeast(1).toString(),
            "vote_average.gte" to vibe.minRating.toString(),
            "vote_count.gte" to vibe.minVotes.toString()
        )
        vibe.maxVotes?.let { params["vote_count.lte"] = it.toString() }
        if (safeType == "movie") {
            params["release_date.lte"] = today.toString()
            vibe.maxRuntimeMin?.let { params["with_runtime.lte"] = it.toString() }
            vibe.movieGenres?.let { params["with_genres"] = it }
            if (kidsMode) {
                params["certification_country"] = "US"
                params["certification.lte"] = "PG-13"
            }
        } else {
            params["first_air_date.lte"] = today.toString()
            vibe.tvGenres?.let { params["with_genres"] = it }
        }
        val json = getJson("/discover/$safeType", params)
        parseResultsArray(
            json.optJSONArray("results"),
            defaultMediaType = safeType,
            excludeAdult = kidsMode,
            excludeUnreleased = true,
            today = today
        )
    }

    enum class DiscoveryVibe(
        val label: String,
        val minRating: Double,
        val minVotes: Int,
        val maxVotes: Int? = null,
        val maxRuntimeMin: Int? = null,
        val movieGenres: String? = null,
        val tvGenres: String? = null,
        val sortBy: String = "vote_average.desc"
    ) {
        HIDDEN_GEMS(
            label = "Hidden Gems",
            minRating = 7.6,
            minVotes = 300,
            maxVotes = 4_000,
            sortBy = "vote_average.desc"
        ),
        QUICK_WATCH(
            label = "Under 95 Mins",
            minRating = 6.8,
            minVotes = 250,
            maxRuntimeMin = 95,
            sortBy = "popularity.desc"
        ),
        CRITICS_8_PLUS(
            label = "Rated 8.0+",
            minRating = 8.0,
            minVotes = 1_500,
            sortBy = "vote_average.desc"
        ),
        MIND_BENDING(
            label = "Mind-Bending",
            minRating = 7.3,
            minVotes = 400,
            movieGenres = "878,9648,53",
            tvGenres = "10765,9648",
            sortBy = "vote_average.desc"
        ),
        FEEL_GOOD(
            label = "Feel-Good",
            minRating = 7.2,
            minVotes = 300,
            movieGenres = "35,10751",
            tvGenres = "35,10751",
            sortBy = "popularity.desc"
        ),
        EDGE_OF_SEAT(
            label = "Edge of Your Seat",
            minRating = 7.1,
            minVotes = 400,
            movieGenres = "53,28,80",
            tvGenres = "80,10759,9648",
            sortBy = "popularity.desc"
        )
    }

    suspend fun findByImdbId(imdbId: String): MediaItemMeta? = withContext(Dispatchers.IO) {
        val clean = imdbId.trim()
        if (clean.isEmpty() || !hasApiKey()) return@withContext null
        try {
            val json = getJson("/find/$clean", mapOf("external_source" to "imdb_id"))
            val movie = parseResultsArray(json.optJSONArray("movie_results"), "movie", strict = false).firstOrNull()
            if (movie != null) return@withContext movie.copy(imdbId = clean)
            val tv = parseResultsArray(json.optJSONArray("tv_results"), "tv", strict = false).firstOrNull()
            tv?.copy(imdbId = clean)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    private class TmdbHttpException(message: String, val code: Int) : IOException(message)

    internal suspend fun getJson(path: String, callerParams: Map<String, String> = emptyMap()): JSONObject {
        val rawKey = apiKeyProvider()?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: throw IOException("TMDB API key is not configured.")
        val queryParams = ContentLanguage.withLanguage(callerParams, languageProvider()) // also keys both caches

        val cacheKey = buildString {
            append(path)
            if (queryParams.isNotEmpty()) {
                append('?')
                queryParams.entries.sortedBy { it.key }.joinTo(this, "&") { "${it.key}=${it.value}" }
            }
        }
        val now = System.currentTimeMillis()
        synchronized(responseCache) {
            val cached = responseCache[cacheKey]
            if (cached != null) {
                if (now - cached.storedAtMs < CACHE_TTL_MS) {
                    return JSONObject(cached.body)
                }
                responseCache.remove(cacheKey)
            }
        }

        // Genre names only on a cache miss, and before the slot below: a cancelled wait must not fail peer requests.
        if (!path.startsWith("/genre/")) genreCatalog.ensure(languageProvider(), ::getJson)
        // Single-flight deduplication: coalesce concurrent identical GET requests into one network call.
        val newDeferred = CompletableDeferred<String>()
        val existing = inFlightRequests.putIfAbsent(cacheKey, newDeferred)
        if (existing != null) {
            return JSONObject(existing.await())
        }

        return try {
            diskCache?.getFresh(cacheKey)?.let { diskBody ->
                val fromDisk = runCatching { JSONObject(diskBody) }.getOrNull()
                if (fromDisk != null) {
                    synchronized(responseCache) {
                        responseCache[cacheKey] = CacheEntry(diskBody, System.currentTimeMillis())
                    }
                    newDeferred.complete(diskBody)
                    return fromDisk
                }
            }
            val isBearer = rawKey.startsWith("eyJ") && rawKey.count { it == '.' } >= 2
            val params = LinkedHashMap(queryParams)
            if (!isBearer) {
                params["api_key"] = rawKey
            }
            val queryString = params.entries.joinToString("&") { (k, v) ->
                "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
            }
            val fullUrl = if (queryString.isEmpty()) "$baseUrl$path" else "$baseUrl$path?$queryString"

            val reqBuilder = Request.Builder()
                .url(fullUrl)
                .get()
                .header("Accept", "application/json")
            if (isBearer) {
                reqBuilder.header("Authorization", "Bearer $rawKey")
            }

            var servedStale = false
            val body = try {
                client.newCall(reqBuilder.build()).execute().use { resp ->
                    val text = if (resp.body == null) "" else resp.peekBody(MAX_RESPONSE_BYTES).string()
                    if (!resp.isSuccessful) {
                        throw TmdbHttpException("TMDB HTTP ${resp.code}: ${text.take(200)}", resp.code)
                    }
                    text
                }
            } catch (e: IOException) {
                // Stale-if-error: offline / 5xx / 429 -> serve the last good disk copy rather than failing.
                val retryable = e !is TmdbHttpException || e.code >= 500 || e.code == 429
                val stale = if (retryable) diskCache?.getStale(cacheKey) else null
                if (stale == null) throw e
                servedStale = true
                stale
            }
            if (body.isBlank()) {
                throw IOException("TMDB returned empty response for $path")
            }
            val parsed = JSONObject(body)
            if (!servedStale) diskCache?.put(cacheKey, body)
            // Stale-if-error bodies must not be memoised as fresh: the next call should retry the network.
            if (!servedStale) {
                synchronized(responseCache) {
                    responseCache[cacheKey] = CacheEntry(body, System.currentTimeMillis())
                }
            }
            newDeferred.complete(body)
            parsed
        } catch (t: Throwable) {
            newDeferred.completeExceptionally(t)
            throw t
        } finally {
            inFlightRequests.remove(cacheKey, newDeferred)
        }
    }

    private fun parseMultiSearchResults(arr: JSONArray?, excludeAdult: Boolean = false): List<MediaItemMeta> {
        if (arr == null) return emptyList()
        val dedup = LinkedHashMap<String, MediaItemMeta>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (excludeAdult && obj.optBoolean("adult", false)) continue
            val mediaType = obj.optString("media_type").lowercase()
            when (mediaType) {
                "movie", "tv" -> {
                    parseSingleMediaResult(obj, mediaType)?.let { item ->
                        dedup.putIfAbsent("${item.mediaType}:${item.tmdbId}", item)
                    }
                }
                "person" -> {
                    val knownFor = obj.optJSONArray("known_for") ?: continue
                    for (k in 0 until knownFor.length()) {
                        val kfObj = knownFor.optJSONObject(k) ?: continue
                        if (excludeAdult && kfObj.optBoolean("adult", false)) continue
                        val kfType = kfObj.optString("media_type").lowercase()
                        if (kfType == "movie" || kfType == "tv") {
                            parseSingleMediaResult(kfObj, kfType)?.let { item ->
                                dedup.putIfAbsent("${item.mediaType}:${item.tmdbId}", item)
                            }
                        }
                    }
                }
            }
        }
        return dedup.values.toList()
    }

    internal fun parseResultsArray(
        arr: JSONArray?,
        defaultMediaType: String?,
        excludeAdult: Boolean = false,
        excludeUnreleased: Boolean = false,
        today: LocalDate = todayProvider(),
        strict: Boolean = true // passive discovery rows; pass false when the user asked for these items
    ): List<MediaItemMeta> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (excludeAdult && obj.optBoolean("adult", false)) continue
                val mediaType = (defaultMediaType ?: obj.optString("media_type")).lowercase()
                if (mediaType != "movie" && mediaType != "tv") continue
                if (excludeUnreleased) {
                    val rawDate = if (mediaType == "tv") {
                        obj.optString("first_air_date")
                    } else {
                        obj.optString("release_date")
                    }
                    if (!isReleasedYet(rawDate, today = today)) continue
                }
                parseSingleMediaResult(obj, mediaType, strict)?.let { add(it) }
            }
        }
    }

    private fun parseSingleMediaResult(obj: JSONObject, mediaType: String, strict: Boolean = false): MediaItemMeta? {
        val title = pickDisplayTitle(obj, mediaType, languageProvider(), strict) ?: return null

        val rawDate = if (mediaType == "tv") obj.optString("first_air_date") else obj.optString("release_date")
        val releaseDate = rawDate.trim().takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
        val year = releaseDate?.take(4)?.toIntOrNull()
        val genreIds = obj.optJSONArray("genre_ids")
        val genres = buildList {
            if (genreIds != null) {
                for (g in 0 until genreIds.length()) {
                    genreCatalog.name(languageProvider(), genreIds.optInt(g))?.let { add(it) }
                }
            }
        }
        return MediaItemMeta(
            tmdbId = obj.optInt("id"),
            imdbId = null,
            mediaType = mediaType,
            title = title,
            year = year,
            overview = obj.optString("overview", ""),
            rating = obj.optDouble("vote_average", 0.0),
            runtimeMin = null,
            posterPath = obj.optString("poster_path").takeIf { it.isNotBlank() && it != "null" },
            backdropPath = obj.optString("backdrop_path").takeIf { it.isNotBlank() && it != "null" },
            genres = genres,
            releaseDate = releaseDate, originalLanguage = obj.optString("original_language")
        )
    }

    private fun parseDetailsItem(obj: JSONObject, mediaType: String, watchRegion: String): MediaItemMeta {
        val title = pickDisplayTitle(obj, mediaType, languageProvider()).orEmpty()
        val rawDate = if (mediaType == "tv") obj.optString("first_air_date") else obj.optString("release_date")
        val releaseDate = rawDate.trim().takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
        val year = releaseDate?.take(4)?.toIntOrNull()

        val externalIds = obj.optJSONObject("external_ids")
        val imdbId = (externalIds?.optString("imdb_id") ?: obj.optString("imdb_id"))
            .takeIf { it.isNotBlank() && it != "null" }

        val runtimeMin = if (mediaType == "tv") {
            val runtimes = obj.optJSONArray("episode_run_time")
            if (runtimes != null && runtimes.length() > 0) runtimes.optInt(0).takeIf { it > 0 } else null
        } else {
            obj.optInt("runtime", -1).takeIf { it > 0 }
        }

        val genresArr = obj.optJSONArray("genres")
        val genres = buildList {
            if (genresArr != null) {
                for (i in 0 until genresArr.length()) {
                    val genre = genresArr.optJSONObject(i) ?: continue
                    val name = genre.optString("name")
                    if (name.isBlank()) continue
                    GenreNames.learn(mapOf(genre.optInt("id") to name)) // Kids gate must not depend on the list fetch
                    add(name)
                }
            }
        }

        val providers = parseWatchProviders(obj.optJSONObject("watch/providers"), watchRegion)
        val logoPath = selectBestLogoPath(obj.optJSONObject("images")?.optJSONArray("logos"))

        return MediaItemMeta(
            tmdbId = obj.optInt("id"),
            imdbId = imdbId,
            mediaType = mediaType,
            title = title,
            year = year,
            overview = obj.optString("overview", ""),
            rating = obj.optDouble("vote_average", 0.0),
            runtimeMin = runtimeMin,
            posterPath = obj.optString("poster_path").takeIf { it.isNotBlank() && it != "null" },
            backdropPath = obj.optString("backdrop_path").takeIf { it.isNotBlank() && it != "null" },
            genres = genres,
            providers = providers,
            logoPath = logoPath,
            releaseDate = releaseDate, originalLanguage = obj.optString("original_language")
        )
    }

    private fun parseWatchProviders(wpObj: JSONObject?, watchRegion: String): List<StreamingProvider> {
        val results = wpObj?.optJSONObject("results") ?: return emptyList()
        val regionObj = results.optJSONObject(watchRegion.uppercase())
            ?: results.optJSONObject("US")
            ?: return emptyList()
        val found = linkedSetOf<StreamingProvider>()
        for (bucket in listOf("flatrate", "free", "ads")) {
            val arr = regionObj.optJSONArray(bucket) ?: continue
            for (i in 0 until arr.length()) {
                val id = arr.optJSONObject(i)?.optInt("provider_id", -1) ?: -1
                StreamingProvider.fromTmdbId(id)?.let { found.add(it) }
            }
        }
        return found.toList()
    }

    private fun parseCast(arr: JSONArray?): List<CastMember> {
        if (arr == null) return emptyList()
        data class OrderedCast(val order: Int, val index: Int, val member: CastMember)
        val items = ArrayList<OrderedCast>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val personId = obj.optInt("id", -1)
            val name = obj.optString("name").trim()
            if (personId <= 0 || name.isEmpty()) continue
            val character = obj.optString("character").trim().takeIf { it.isNotEmpty() && it != "null" }
            val profilePath = obj.optString("profile_path").takeIf { it.isNotBlank() && it != "null" }
            val order = if (obj.has("order") && !obj.isNull("order")) obj.optInt("order", Int.MAX_VALUE) else Int.MAX_VALUE
            items += OrderedCast(
                order = order,
                index = i,
                member = CastMember(
                    personId = personId,
                    name = name,
                    character = character,
                    profilePath = profilePath
                )
            )
        }
        return items
            .sortedWith(compareBy<OrderedCast> { it.order }.thenBy { it.index })
            .distinctBy { it.member.personId }
            .take(10)
            .map { it.member }
    }

    private fun parseDirector(
        rootObj: JSONObject,
        creditsObj: JSONObject?,
        mediaType: String
    ): String? {
        if (mediaType.equals("tv", ignoreCase = true)) {
            val createdBy = rootObj.optJSONArray("created_by")
            if (createdBy != null && createdBy.length() > 0) {
                val creators = buildList {
                    for (i in 0 until createdBy.length()) {
                        val name = createdBy.optJSONObject(i)?.optString("name")?.trim()
                        if (!name.isNullOrEmpty() && name != "null") add(name)
                    }
                }.distinct().take(2)
                if (creators.isNotEmpty()) return creators.joinToString(", ")
            }
        }
        val crew = creditsObj?.optJSONArray("crew") ?: return null
        val directors = buildList {
            for (i in 0 until crew.length()) {
                val obj = crew.optJSONObject(i) ?: continue
                if (obj.optString("job").equals("Director", ignoreCase = true)) {
                    val name = obj.optString("name").trim()
                    if (name.isNotEmpty() && name != "null") add(name)
                }
            }
        }.distinct().take(2)
        return directors.takeIf { it.isNotEmpty() }?.joinToString(", ")
    }

    private fun parseTrailerYoutubeKey(arr: JSONArray?): String? {
        if (arr == null) return null
        data class VideoHit(val key: String, val priority: Int)
        var best: VideoHit? = null
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val site = obj.optString("site")
            if (!site.equals("YouTube", ignoreCase = true)) continue
            val key = obj.optString("key").trim()
            if (key.isEmpty() || key == "null") continue
            val type = obj.optString("type")
            val official = obj.optBoolean("official", false)
            val priority = when {
                type.equals("Trailer", ignoreCase = true) && official -> 0
                type.equals("Trailer", ignoreCase = true) -> 1
                type.equals("Teaser", ignoreCase = true) && official -> 2
                type.equals("Teaser", ignoreCase = true) -> 3
                else -> continue
            }
            if (best == null || priority < best.priority) {
                best = VideoHit(key, priority)
                if (priority == 0) break
            }
        }
        return best?.key
    }

    private fun parseSeasons(arr: JSONArray?): List<TvSeasonSummary> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val num = obj.optInt("season_number", -1)
                if (num < 0) continue
                add(
                    TvSeasonSummary(
                        seasonNumber = num,
                        name = obj.optString("name", "Season $num"),
                        episodeCount = obj.optInt("episode_count", 0),
                        posterPath = obj.optString("poster_path").takeIf { it.isNotBlank() && it != "null" },
                        airDate = obj.optString("air_date").takeIf { it.isNotBlank() && it != "null" }
                    )
                )
            }
        }
    }

    companion object {
        private const val BASE_URL = "https://api.themoviedb.org/3"
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 15_000
        private const val CALL_TIMEOUT_MS = 25_000
        private const val CACHE_TTL_MS = 10L * 60L * 1000L // 10 minutes
        private const val MAX_CACHE_ENTRIES = 128
        private const val MAX_LOGO_CACHE_ENTRIES = 128
        private const val MAX_RESPONSE_BYTES = 4L * 1024L * 1024L

        private val PERSON_LEADING_SEARCH_VERB_REGEX = Regex(
            """^(?:please\s+)?(?:can\s+you\s+)?(?:show\s+me|find\s+me|give\s+me|get\s+me|search\s+for|look\s+up|what\s+are|recommend(?:\s+me)?|suggest(?:\s+me)?|find|search|list)\s+""",
            RegexOption.IGNORE_CASE
        )
        private val PERSON_LEADING_INTENT_REGEX = Regex(
            """^(?:(?:all|other|more|some|any|best|top|recent|latest|new|newest|the)\s+)*(?:(?:movies\s+and\s+shows|movies\s*&\s*shows|tv\s+shows|movies|films|shows|series|titles)\s+(?:with|starring|featuring|directed\s+by|acted\s+by|made\s+by|by|from|of)|(?:filmography\s+(?:of|for))|(?:directed\s+by|starring|featuring|acted\s+by))\s+""",
            RegexOption.IGNORE_CASE
        )
        private val PERSON_TRAILING_INTENT_REGEX = Regex(
            """(?:'s|\u2019s)?\s+(?:(?:best|top|all|other|more|recent|latest|new|newest)\s+)*(?:movies\s+and\s+shows|movies\s*&\s*shows|tv\s+shows|movies|films|shows|series|filmography)[.?!,;:]*$""",
            RegexOption.IGNORE_CASE
        )
        private val WHAT_MOVIES_IS_IN_REGEX = Regex(
            """^what\s+(?:other\s+|recent\s+|new\s+)?(movies|films|shows|tv\s+shows|series)\s+(?:is|was|has|did)\s+(.+?)\s+(?:in|star\s+in|starred\s+in|direct|directed|make|made)$""",
            RegexOption.IGNORE_CASE
        )
        private val DIRECTOR_INTENT_REGEX = Regex(
            """\b(?:directed\s+by|director)\b""",
            RegexOption.IGNORE_CASE
        )
        private val TIMEFRAME_LAST_N_YEARS_REGEX = Regex(
            """\b(?:in\s+the\s+|over\s+the\s+|from\s+the\s+|within\s+the\s+|for\s+the\s+)?(?:last|past)\s+(\d{1,2}|one|two|three|four|five|six|seven|eight|nine|ten|fifteen|twenty)\s+years?\b""",
            RegexOption.IGNORE_CASE
        )
        private val TIMEFRAME_RANGE_REGEX = Regex(
            """\b(?:from\s+|between\s+)?((?:19|20)\d{2})\s*(?:to|and|-|–)\s*((?:19|20)\d{2})\b""",
            RegexOption.IGNORE_CASE
        )
        private val TIMEFRAME_SINCE_REGEX = Regex(
            """\b(?:since|after|from)\s+((?:19|20)\d{2})(?:\s+onwards?)?\b""",
            RegexOption.IGNORE_CASE
        )
        private val TIMEFRAME_BEFORE_REGEX = Regex(
            """\b(?:before|until|up\s+to)\s+((?:19|20)\d{2})\b""",
            RegexOption.IGNORE_CASE
        )
        private val TIMEFRAME_SINGLE_YEAR_REGEX = Regex(
            """\b(?:in|from)\s+((?:19|20)\d{2})\b""",
            RegexOption.IGNORE_CASE
        )
        private val TIMEFRAME_RECENT_WORD_REGEX = Regex(
            """\b(?:recent|latest|newest|new)\b""",
            RegexOption.IGNORE_CASE
        )
        private val NUMBER_WORDS_YEARS: Map<String, Int> = mapOf(
            "one" to 1,
            "two" to 2,
            "three" to 3,
            "four" to 4,
            "five" to 5,
            "six" to 6,
            "seven" to 7,
            "eight" to 8,
            "nine" to 9,
            "ten" to 10,
            "fifteen" to 15,
            "twenty" to 20
        )
        private val WHITESPACE_COLLAPSE_REGEX = Regex("""\s+""")
        private val NON_ALNUM_REGEX = Regex("""[^a-z0-9\s]""")
        private val DIACRITICS_REGEX = Regex("""\p{InCombiningDiacriticalMarks}+""")

        private const val TMDB_GENRE_TALK = 10767
        private const val TMDB_GENRE_NEWS = 10763

        /**
         * Parses a spoken or typed person/filmography query into clean actor name, optional media
         * type filter (`"movie"` / `"tv"`), and optional timeframe (`minYear`/`maxYear`).
         */
        fun parsePersonQuery(
            raw: String,
            currentYear: Int = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
        ): ParsedPersonQuery {
            var current = raw.trim()
                .replace(Regex("""[?!,;:]+$"""), "")
                .replace(WHITESPACE_COLLAPSE_REGEX, " ")
                .trim()
            if (current.isEmpty()) return ParsedPersonQuery(personName = "")

            var minYear: Int? = null
            var maxYear: Int? = null
            var timeframeLabel: String? = null

            // 1. Extract timeframe clauses first so trailing phrases like "movies in the last 4 years"
            //    expose the underlying "... movies" suffix cleanly.
            TIMEFRAME_LAST_N_YEARS_REGEX.find(current)?.let { m ->
                val token = m.groupValues[1].lowercase()
                val n = token.toIntOrNull() ?: NUMBER_WORDS_YEARS[token]
                if (n != null && n in 1..60) {
                    minYear = (currentYear - n).coerceAtLeast(1900)
                    timeframeLabel = if (n == 1) "Last Year" else "Last $n Years"
                    current = current.removeRange(m.range).replace(WHITESPACE_COLLAPSE_REGEX, " ").trim()
                }
            }
            // Decades go before the year regexes so "from the 1990s" isn't read as a single year.
            if (minYear == null && maxYear == null) {
                findDecade(current, currentYear)?.let { decade ->
                    minYear = decade.minYear
                    maxYear = decade.maxYear
                    timeframeLabel = decade.label
                    current = current.removeRange(decade.range).replace(WHITESPACE_COLLAPSE_REGEX, " ").trim()
                }
            }
            if (minYear == null && maxYear == null) {
                TIMEFRAME_RANGE_REGEX.find(current)?.let { m ->
                    val y1 = m.groupValues[1].toIntOrNull()
                    val y2 = m.groupValues[2].toIntOrNull()
                    if (y1 != null && y2 != null) {
                        minYear = minOf(y1, y2)
                        maxYear = maxOf(y1, y2)
                        timeframeLabel = "$minYear–$maxYear"
                        current = current.removeRange(m.range).replace(WHITESPACE_COLLAPSE_REGEX, " ").trim()
                    }
                }
            }
            if (minYear == null && maxYear == null) {
                TIMEFRAME_SINCE_REGEX.find(current)?.let { m ->
                    val y = m.groupValues[1].toIntOrNull()
                    if (y != null) {
                        minYear = y
                        timeframeLabel = "Since $y"
                        current = current.removeRange(m.range).replace(WHITESPACE_COLLAPSE_REGEX, " ").trim()
                    }
                }
            }
            if (minYear == null && maxYear == null) {
                TIMEFRAME_BEFORE_REGEX.find(current)?.let { m ->
                    val y = m.groupValues[1].toIntOrNull()
                    if (y != null) {
                        maxYear = y
                        timeframeLabel = "Before $y"
                        current = current.removeRange(m.range).replace(WHITESPACE_COLLAPSE_REGEX, " ").trim()
                    }
                }
            }
            if (minYear == null && maxYear == null) {
                TIMEFRAME_SINGLE_YEAR_REGEX.find(current)?.let { m ->
                    val y = m.groupValues[1].toIntOrNull()
                    if (y != null) {
                        minYear = y
                        maxYear = y
                        timeframeLabel = "$y"
                        current = current.removeRange(m.range).replace(WHITESPACE_COLLAPSE_REGEX, " ").trim()
                    }
                }
            }

            val withoutVerb = PERSON_LEADING_SEARCH_VERB_REGEX.replaceFirst(current, "").trim()
            val mediaFilterText = withoutVerb.ifEmpty { current }.lowercase()
            val mentionsMovies = Regex("""\b(?:movies?|films?)\b""").containsMatchIn(mediaFilterText)
            val mentionsShows = Regex("""\b(?:tv\s+shows?|shows|series)\b""").containsMatchIn(mediaFilterText)
            val mediaTypeFilter = when {
                mentionsMovies && !mentionsShows -> "movie"
                mentionsShows && !mentionsMovies -> "tv"
                else -> null
            }
            val hasWhatMovies = WHAT_MOVIES_IS_IN_REGEX.matches(withoutVerb) || WHAT_MOVIES_IS_IN_REGEX.matches(current)
            val hasLeading = PERSON_LEADING_INTENT_REGEX.containsMatchIn(withoutVerb) || PERSON_LEADING_INTENT_REGEX.containsMatchIn(current)
            val trailingText = withoutVerb.ifEmpty { current }
            val trailingMatch = PERSON_TRAILING_INTENT_REGEX.find(trailingText)
            if (trailingMatch != null && !hasWhatMovies && !hasLeading) {
                nonPersonSubject(trailingText.substring(0, trailingMatch.range.first))?.let { subject ->
                    return ParsedPersonQuery(
                        personName = "",
                        minYear = minYear,
                        maxYear = maxYear,
                        timeframeLabel = timeframeLabel,
                        titleSearchQuery = subject
                    )
                }
            }
            val isExplicitPersonIntent = hasWhatMovies || hasLeading || trailingMatch != null

            if (withoutVerb.isNotEmpty() && isExplicitPersonIntent) {
                current = withoutVerb
            }

            if (isExplicitPersonIntent && minYear == null && maxYear == null && TIMEFRAME_RECENT_WORD_REGEX.containsMatchIn(raw)) {
                minYear = (currentYear - 5).coerceAtLeast(1900)
                timeframeLabel = "Recent"
            }

            WHAT_MOVIES_IS_IN_REGEX.matchEntire(current)?.groupValues?.getOrNull(2)?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { extracted ->
                    return ParsedPersonQuery(
                        personName = extracted.replace(Regex("""[?!,;:]+$"""), "").trim(),
                        mediaTypeFilter = mediaTypeFilter,
                        minYear = minYear,
                        maxYear = maxYear,
                        timeframeLabel = timeframeLabel,
                        isExplicitPersonIntent = true,
                        isDirectorOnly = isDirectorQuery(raw)
                    )
                }

            val afterLeading = PERSON_LEADING_INTENT_REGEX.replaceFirst(current, "").trim()
            if (afterLeading.isNotEmpty()) {
                current = afterLeading
            }

            val afterTrailing = PERSON_TRAILING_INTENT_REGEX.replaceFirst(current, "").trim()
            if (afterTrailing.isNotEmpty()) {
                current = afterTrailing
            }

            if (isExplicitPersonIntent) {
                current = current.replace(Regex("""^(?:the|all|other|more|recent|latest|new|newest)\s+""", RegexOption.IGNORE_CASE), "").trim()
            }

            val cleanName = current.trim().replace(Regex("""[?!,;:]+$"""), "").trim()
            return ParsedPersonQuery(
                personName = cleanName,
                mediaTypeFilter = if (isExplicitPersonIntent) mediaTypeFilter else null,
                minYear = minYear,
                maxYear = maxYear,
                timeframeLabel = timeframeLabel,
                isExplicitPersonIntent = isExplicitPersonIntent,
                isDirectorOnly = isDirectorQuery(raw)
            )
        }

        fun extractPersonQuery(raw: String): String = parsePersonQuery(raw).personName

        fun hasPersonIntentPhrasing(raw: String): Boolean = parsePersonQuery(raw).isExplicitPersonIntent

        /**
         * Returns `true` when [raw] specifically asks for titles directed by a person.
         */
        fun isDirectorQuery(raw: String): Boolean = DIRECTOR_INTENT_REGEX.containsMatchIn(raw)

        /**
         * Returns `true` only when [candidateName] is a strong match for [query]:
         * exact match, startsWith (length >= 3), or every query token appears in the person's name.
         * Prevents normal movie titles like `"Interstellar"` or `"The Batman"` from accidentally
         * matching an unrelated extra.
         */
        fun isStrongPersonNameMatch(query: String, candidateName: String): Boolean {
            val normQuery = normalizePersonName(query)
            val normCand = normalizePersonName(candidateName)
            if (normQuery.length < 2 || normCand.isEmpty()) return false
            if (normCand == normQuery) return true
            if (normQuery.length >= 3 && normCand.startsWith(normQuery)) return true

            val queryTokens = normQuery.split(' ').filter { it.isNotEmpty() }
            val candTokens = normCand.split(' ').filter { it.isNotEmpty() }
            if (queryTokens.isEmpty() || candTokens.isEmpty()) return false
            return queryTokens.all { qt ->
                candTokens.any { ct -> ct == qt || (qt.length >= 3 && ct.startsWith(qt)) }
            }
        }

        internal fun normalizePersonName(raw: String): String {
            val decomposed = Normalizer.normalize(raw.trim(), Normalizer.Form.NFD)
            val withoutAccents = DIACRITICS_REGEX.replace(decomposed, "")
            return NON_ALNUM_REGEX.replace(withoutAccents.lowercase(), " ")
                .replace(WHITESPACE_COLLAPSE_REGEX, " ")
                .trim()
        }

        internal fun isSelfOrTalkShowCredit(obj: JSONObject, mediaType: String): Boolean {
            val genreIds = obj.optJSONArray("genre_ids")
            if (genreIds != null) {
                for (i in 0 until genreIds.length()) {
                    val gid = genreIds.optInt(i, -1)
                    if (gid == TMDB_GENRE_TALK || gid == TMDB_GENRE_NEWS) {
                        return true
                    }
                }
            }
            val character = obj.optString("character", "").trim().lowercase()
            if (character.isNotEmpty() && character != "null") {
                if (character == "self" ||
                    character == "himself" ||
                    character == "herself" ||
                    character == "themselves" ||
                    character == "guest" ||
                    character.startsWith("self ") ||
                    character.startsWith("self-") ||
                    character.startsWith("self(") ||
                    character.startsWith("himself ") ||
                    character.startsWith("himself-") ||
                    character.startsWith("himself(") ||
                    character.startsWith("herself ") ||
                    character.startsWith("herself-") ||
                    character.startsWith("herself(")
                ) {
                    return true
                }
            }
            return false
        }

        /**
         * Returns `true` if a title with the given TMDB ISO `release_date` / `first_air_date`
         * (`YYYY-MM-DD`) has been released on or before [today].
         *
         * Unreleased future dates (e.g. *Avengers: Doomsday* `2026-12-18` before Dec 18, 2026)
         * return `false`. If [releaseDate] is blank or unparseable, falls back to checking a
         * 4-digit leading year or [year] against `today.year` (future year -> `false`,
         * missing/past/current year -> `true`).
         */
        fun isReleasedYet(
            releaseDate: String?,
            today: LocalDate = LocalDate.now(),
            year: Int? = null
        ): Boolean {
            val clean = releaseDate?.trim()?.takeIf {
                it.isNotEmpty() && !it.equals("null", ignoreCase = true)
            }
            if (clean != null) {
                val parsed = runCatching { LocalDate.parse(clean) }.getOrNull()
                if (parsed != null) {
                    return !parsed.isAfter(today)
                }
            }
            val fallbackYear = clean?.take(4)?.toIntOrNull() ?: year
            if (fallbackYear != null && fallbackYear > today.year) {
                return false
            }
            return true
        }

        private const val IN_THEATERS_WINDOW_DAYS = 35L

        /**
         * Returns `true` when a movie has a valid ISO `release_date` (`YYYY-MM-DD`) on or before [today]
         * and within the last 35 days — the typical theatrical-only window before 4K/1080p digital releases.
         * Always returns `false` for TV shows or blank/unparseable/future dates.
         */
        fun isLikelyInTheatersOnly(
            releaseDate: String?,
            isTv: Boolean,
            today: LocalDate = LocalDate.now()
        ): Boolean {
            if (isTv) return false
            val clean = releaseDate?.trim()?.takeIf {
                it.isNotEmpty() && !it.equals("null", ignoreCase = true)
            } ?: return false
            val parsed = runCatching { LocalDate.parse(clean) }.getOrNull() ?: return false
            return !parsed.isAfter(today) && ChronoUnit.DAYS.between(parsed, today) <= IN_THEATERS_WINDOW_DAYS
        }

        fun selectBestLogoPath(logosArray: JSONArray?): String? {
            if (logosArray == null || logosArray.length() == 0) return null

            var bestPath: String? = null
            var bestLangTier = Int.MAX_VALUE
            var bestWideTier = Int.MAX_VALUE
            var bestVoteAvg = Double.NEGATIVE_INFINITY
            var bestVoteCount = Int.MIN_VALUE
            var bestAspect = Double.NEGATIVE_INFINITY

            for (i in 0 until logosArray.length()) {
                val obj = logosArray.optJSONObject(i) ?: continue
                if (obj.isNull("file_path")) continue
                val filePath = obj.optString("file_path", "").trim()
                if (filePath.isEmpty() || filePath.equals("null", ignoreCase = true)) continue
                if (filePath.endsWith(".svg", ignoreCase = true)) continue

                val rawLang = if (obj.isNull("iso_639_1")) "" else obj.optString("iso_639_1", "").trim()
                val langTier = when {
                    rawLang.equals("en", ignoreCase = true) -> 0
                    rawLang.isEmpty() || rawLang.equals("null", ignoreCase = true) -> 1
                    else -> 2
                }

                val rawAspect = obj.optDouble("aspect_ratio", Double.NaN)
                val aspectRatio = when {
                    !rawAspect.isNaN() && rawAspect > 0.0 -> rawAspect
                    else -> {
                        val w = obj.optDouble("width", 0.0)
                        val h = obj.optDouble("height", 0.0)
                        if (!w.isNaN() && !h.isNaN() && w > 0.0 && h > 0.0) w / h else 0.0
                    }
                }
                val wideTier = if (aspectRatio >= 1.2) 0 else 1

                val rawVoteAvg = obj.optDouble("vote_average", 0.0)
                val voteAvg = if (rawVoteAvg.isNaN()) 0.0 else rawVoteAvg
                val voteCount = obj.optInt("vote_count", 0)

                val isBetter = when {
                    bestPath == null -> true
                    langTier != bestLangTier -> langTier < bestLangTier
                    wideTier != bestWideTier -> wideTier < bestWideTier
                    voteAvg != bestVoteAvg -> voteAvg > bestVoteAvg
                    voteCount != bestVoteCount -> voteCount > bestVoteCount
                    aspectRatio != bestAspect -> aspectRatio > bestAspect
                    else -> filePath < bestPath
                }
                if (isBetter) {
                    bestPath = filePath
                    bestLangTier = langTier
                    bestWideTier = wideTier
                    bestVoteAvg = voteAvg
                    bestVoteCount = voteCount
                    bestAspect = aspectRatio
                }
            }
            return bestPath
        }

        fun rankSimilarTitles(
            source: MediaItemMeta,
            recommendations: List<MediaItemMeta>,
            fallbackPool: List<MediaItemMeta> = emptyList(),
            directorMatches: List<MediaItemMeta> = emptyList(),
            limit: Int = 18
        ): List<MediaItemMeta> {
            if (limit <= 0) return emptyList()

            val sourceType = source.mediaType.trim().lowercase()
            val sourceGenres = normalizeGenreTokens(source.genres)
            val sourceIsLowRated = source.rating > 0.0 && source.rating < 6.0

            val recIndexById = HashMap<Int, Int>(recommendations.size)
            recommendations.forEachIndexed { idx, item ->
                if (item.tmdbId > 0) recIndexById.putIfAbsent(item.tmdbId, idx)
            }
            val directorIds = directorMatches.mapTo(HashSet()) { it.tmdbId }

            val candidates = LinkedHashMap<Int, MediaItemMeta>()
            fun absorb(items: List<MediaItemMeta>) {
                for (item in items) {
                    if (item.tmdbId <= 0 || item.tmdbId == source.tmdbId) continue
                    if (!item.mediaType.trim().equals(sourceType, ignoreCase = true)) continue
                    if (!sourceIsLowRated && item.rating in 0.1..5.8) continue
                    val existing = candidates[item.tmdbId]
                    if (existing == null) {
                        candidates[item.tmdbId] = item
                    } else if (existing.genres.isEmpty() && item.genres.isNotEmpty()) {
                        candidates[item.tmdbId] = existing.copy(
                            genres = item.genres,
                            year = existing.year ?: item.year,
                            rating = if (existing.rating > 0.0) existing.rating else item.rating
                        )
                    }
                }
            }

            absorb(recommendations)
            absorb(directorMatches)
            absorb(fallbackPool)

            class ScoredCandidate(
                val meta: MediaItemMeta,
                val score: Double,
                val recIndex: Int,
                val insertionOrder: Int
            )

            val scored = ArrayList<ScoredCandidate>(candidates.size)
            var order = 0
            for (cand in candidates.values) {
                var score = 0.0

                val recIdx = recIndexById[cand.tmdbId]
                if (recIdx != null) {
                    score += 50.0 + (20 - recIdx).coerceAtLeast(0).toDouble()
                }

                val candGenres = normalizeGenreTokens(cand.genres)
                if (sourceGenres.isNotEmpty() && candGenres.isNotEmpty()) {
                    val sharedCount = sourceGenres.count { it in candGenres }
                    if (sharedCount > 0) {
                        score += sharedCount * 25.0
                    } else {
                        score -= 40.0
                    }
                }

                if (cand.tmdbId in directorIds) {
                    score += 35.0
                }

                if (source.year != null && cand.year != null && kotlin.math.abs(source.year!! - cand.year!!) <= 12) {
                    score += 8.0
                }

                if (cand.rating > 0.0) {
                    score += cand.rating * 3.0
                }

                scored.add(
                    ScoredCandidate(
                        meta = cand,
                        score = score,
                        recIndex = recIdx ?: Int.MAX_VALUE,
                        insertionOrder = order++
                    )
                )
            }

            return scored
                .sortedWith(
                    compareByDescending<ScoredCandidate> { it.score }
                        .thenByDescending { it.meta.rating }
                        .thenBy { it.recIndex }
                        .thenBy { it.insertionOrder }
                )
                .take(limit)
                .map { it.meta }
        }

        private fun normalizeGenreTokens(genres: List<String>): Set<String> {
            if (genres.isEmpty()) return emptySet()
            val tokens = HashSet<String>(genres.size * 2)
            for (raw in genres) {
                for (part in raw.split('&', '/', ',')) {
                    val clean = part.trim().lowercase()
                    if (clean.isEmpty()) continue
                    val canonical = when {
                        clean == "science fiction" || clean == "scifi" || clean == "sci fi" || clean == "sci-fi" -> "sci-fi"
                        else -> clean
                    }
                    tokens.add(canonical)
                }
            }
            return tokens
        }

        val GENRE_ID_TO_NAME: Map<Int, String> = mapOf(
            28 to "Action",
            12 to "Adventure",
            16 to "Animation",
            35 to "Comedy",
            80 to "Crime",
            99 to "Documentary",
            18 to "Drama",
            10751 to "Family",
            14 to "Fantasy",
            36 to "History",
            27 to "Horror",
            10402 to "Music",
            9648 to "Mystery",
            10749 to "Romance",
            878 to "Sci-Fi",
            10770 to "TV Movie",
            53 to "Thriller",
            10752 to "War",
            37 to "Western",
            10759 to "Action & Adventure",
            10762 to "Kids",
            10765 to "Sci-Fi & Fantasy",
            10768 to "War & Politics"
        )

        fun resolveGenresParam(
            withGenres: String?,
            genreId: Int?,
            genreName: String?,
            mediaType: String = "movie"
        ): String? {
            val ids = linkedSetOf<Int>()
            genreId?.let { ids.add(it) }
            val rawSources = listOfNotNull(withGenres, genreName)
            for (src in rawSources) {
                for (token in src.split(',', '/', '&', '+')) {
                    val trimmed = token.trim()
                    if (trimmed.isEmpty()) continue
                    trimmed.toIntOrNull()?.let {
                        ids.add(it)
                    } ?: run {
                        genreIdForName(trimmed, mediaType)?.let { ids.add(it) }
                        // Also handle space-separated compound genres like "sci-fi thriller"
                        if (' ' in trimmed) {
                            for (word in trimmed.split(' ')) {
                                genreIdForName(word, mediaType)?.let { ids.add(it) }
                            }
                        }
                    }
                }
            }
            return ids.takeIf { it.isNotEmpty() }?.joinToString(",")
        }

        fun genreIdForName(name: String?, mediaType: String = "movie"): Int? {
            val clean = name?.let(GenreNames::canonical)?.trim()?.lowercase() ?: return null
            if (clean.isEmpty()) return null
            val isTv = mediaType.equals("tv", ignoreCase = true)
            return when {
                clean.contains("sci-fi") || clean.contains("scifi") || clean.contains("science fiction") ->
                    if (isTv) 10765 else 878
                clean.contains("action") -> if (isTv) 10759 else 28
                clean.contains("adventure") -> if (isTv) 10759 else 12
                clean.contains("animat") -> 16
                clean.contains("comed") -> 35
                clean.contains("crime") -> 80
                clean.contains("doc") -> 99
                clean.contains("drama") -> 18
                clean.contains("family") -> 10751
                clean.contains("fantasy") -> if (isTv) 10765 else 14
                clean.contains("history") -> 36
                clean.contains("horror") -> 27
                clean.contains("music") -> 10402
                clean.contains("mystery") -> 9648
                clean.contains("romance") -> 10749
                clean.contains("thriller") -> 53
                clean.contains("war") -> if (isTv) 10768 else 10752
                clean.contains("western") -> 37
                else -> GENRE_ID_TO_NAME.entries.firstOrNull { it.value.equals(clean, ignoreCase = true) }?.key
            }
        }
    }
}
