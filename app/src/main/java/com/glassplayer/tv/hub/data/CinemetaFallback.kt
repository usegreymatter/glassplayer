package com.glassplayer.tv.hub.data

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * Cinemeta (Metahub) serves `/poster/small/` (~150px) by default, which is blurry on a TV card.
 * `/poster/medium/` (~342px) is the same host/path scheme, so rewrite it. Pure + unit-testable.
 */
internal fun cinemetaPosterUpgrade(url: String?): String? =
    url?.replace("/poster/small/", "/poster/medium/")

/**
 * Lightweight zero-key metadata fallback backed by Stremio's public Cinemeta catalog
 * (`https://v3-cinemeta.strem.io`). Used automatically when no TMDB API key is configured so
 * Home posters, backdrops, logos, search, and TV episode lists work out of the box on first launch.
 */
class CinemetaFallback(
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val client: OkHttpClient = HubHttpClient.shared,
    private val languageProvider: () -> String = { ContentLanguage.tag() }
) {
    private val imdbBySyntheticId = ConcurrentHashMap<Int, String>()
    private val episodesCache = ConcurrentHashMap<String, Map<Int, List<TvEpisodeMeta>>>()

    /** Episode titles are language-dependent, so the cache is keyed by language too. */
    internal fun episodesKey(imdbId: String) = "$imdbId|${languageProvider()}"

    fun resolveImdbId(syntheticTmdbId: Int): String? = imdbBySyntheticId[syntheticTmdbId]

    fun registerImdbId(imdbId: String): Int {
        val id = syntheticTmdbId(imdbId)
        imdbBySyntheticId[id] = imdbId
        return id
    }

    fun trending(mediaType: String): List<MediaItemMeta> {
        val isTv = mediaType.equals("tv", ignoreCase = true) || mediaType.equals("series", ignoreCase = true)
        val cinemetaType = if (isTv) "series" else "movie"
        val ui = CatalogLanguage.code(languageProvider())
        val defaultType = if (isTv) "tv" else "movie"
        fun catalogue(language: String): List<Pair<MediaItemMeta, String>> {
            val metas = getJson("/catalog/$cinemetaType/top.json?language=$language", language).optJSONArray("metas")
                ?: return emptyList()
            return (0 until metas.length().coerceAtMost(40)).mapNotNull { i ->
                val obj = metas.optJSONObject(i) ?: return@mapNotNull null
                parseMetaObject(obj, defaultType)?.let { it to obj.optString("country") }
            }
        }
        val items = catalogue(ui)
        val rejected = items.any { (meta, country) -> !CatalogLanguage.titleAllowed(meta.title, country, ui) }
        // Prefer the English title for anything not available in the UI language; never a third language.
        val english = if (ui != "en" && rejected) {
            runCatching { catalogue("en") }.getOrDefault(emptyList())
                .filter { (meta, country) -> CatalogLanguage.titleAllowed(meta.title, country, "en") }
                .associate { (meta, _) -> meta.tmdbId to meta.title }
        } else emptyMap()
        return items.mapNotNull { (meta, country) ->
            if (CatalogLanguage.titleAllowed(meta.title, country, ui)) meta
            else english[meta.tmdbId]?.let { meta.copy(title = it) }
        }
    }

    fun search(query: String): List<MediaItemMeta> {
        val clean = query.trim()
        if (clean.isEmpty()) return emptyList()
        val encoded = URLEncoder.encode(clean, "UTF-8").replace("+", "%20")
        val movies = runCatching {
            val json = getJson("/catalog/movie/top/search=$encoded.json")
            parseMetasArray(json.optJSONArray("metas"), defaultMediaType = "movie").take(12)
        }.getOrDefault(emptyList())
        val shows = runCatching {
            val json = getJson("/catalog/series/top/search=$encoded.json")
            parseMetasArray(json.optJSONArray("metas"), defaultMediaType = "tv").take(12)
        }.getOrDefault(emptyList())
        // Interleave movies & shows so both appear near the top
        val merged = ArrayList<MediaItemMeta>(movies.size + shows.size)
        val maxLen = maxOf(movies.size, shows.size)
        for (i in 0 until maxLen) {
            if (i < movies.size) merged.add(movies[i])
            if (i < shows.size) merged.add(shows[i])
        }
        return merged
    }

    fun details(mediaType: String, syntheticTmdbId: Int, fallbackImdbId: String? = null): MediaDetailsResult {
        val imdbId = fallbackImdbId?.takeIf { it.startsWith("tt") }
            ?: imdbBySyntheticId[syntheticTmdbId]
            ?: throw IOException("Missing IMDb ID for Cinemeta item $syntheticTmdbId")
        val isTv = mediaType.equals("tv", ignoreCase = true) || mediaType.equals("series", ignoreCase = true)
        val cinemetaType = if (isTv) "series" else "movie"
        val json = getJson("/meta/$cinemetaType/$imdbId.json")
        val obj = json.optJSONObject("meta") ?: throw IOException("Empty Cinemeta metadata for $imdbId")
        val meta = parseMetaObject(obj, defaultMediaType = if (isTv) "tv" else "movie")
            ?: throw IOException("Invalid Cinemeta metadata for $imdbId")

        val cast = parseCastMembers(obj)
        val director = parseStringList(obj.optJSONArray("director")).firstOrNull()

        val episodesBySeason = linkedMapOf<Int, MutableList<TvEpisodeMeta>>()
        val videos = obj.optJSONArray("videos")
        if (isTv && videos != null) {
            for (i in 0 until videos.length()) {
                val v = videos.optJSONObject(i) ?: continue
                val season = v.optInt("season", 0)
                val episode = v.optInt("episode", v.optInt("number", 0))
                if (season <= 0 || episode <= 0) continue
                val epMeta = TvEpisodeMeta(
                    tmdbId = 0,
                    seasonNumber = season,
                    episodeNumber = episode,
                    title = v.optString("name", v.optString("title", "Episode $episode")).ifBlank { "Episode $episode" },
                    overview = v.optString("overview", v.optString("description", "")),
                    stillPath = v.optString("thumbnail").takeIf { it.startsWith("http") },
                    airDate = v.optString("released").take(10).takeIf { it.length == 10 }
                )
                episodesBySeason.getOrPut(season) { mutableListOf() }.add(epMeta)
            }
        }
        val sortedBySeason = episodesBySeason.toSortedMap().mapValues { (_, list) ->
            list.sortedBy { it.episodeNumber }
        }
        if (sortedBySeason.isNotEmpty()) {
            episodesCache[episodesKey(imdbId)] = sortedBySeason
        }
        val seasons = sortedBySeason.map { (seasonNum, eps) ->
            TvSeasonSummary(
                seasonNumber = seasonNum,
                name = "Season $seasonNum",
                episodeCount = eps.size,
                posterPath = meta.posterPath,
                airDate = eps.firstOrNull()?.airDate
            )
        }
        return MediaDetailsResult(
            meta = meta,
            seasons = seasons,
            numberOfSeasons = seasons.size,
            director = director,
            cast = cast
        )
    }

    fun seasonEpisodes(syntheticTmdbId: Int, seasonNumber: Int): List<TvEpisodeMeta> {
        val imdbId = imdbBySyntheticId[syntheticTmdbId] ?: return emptyList()
        episodesCache[episodesKey(imdbId)]?.get(seasonNumber)?.let { return it }
        runCatching { details("tv", syntheticTmdbId, imdbId) }
        return episodesCache[episodesKey(imdbId)]?.get(seasonNumber).orEmpty()
    }

    private fun getJson(path: String, language: String = languageProvider()): JSONObject {
        val url = "${baseUrl.trimEnd('/')}$path"
        val req = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/json")
            .header("Accept-Language", language)
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Cinemeta HTTP ${resp.code}")
            val body = if (resp.body == null) "" else resp.peekBody(MAX_RESPONSE_BYTES).string()
            if (body.isBlank()) throw IOException("Empty Cinemeta response for $path")
            return try {
                JSONObject(body)
            } catch (e: JSONException) {
                throw IOException("Invalid Cinemeta JSON for $path", e)
            }
        }
    }

    private fun parseMetasArray(arr: JSONArray?, defaultMediaType: String): List<MediaItemMeta> {
        if (arr == null) return emptyList()
        val out = ArrayList<MediaItemMeta>(arr.length().coerceAtMost(40))
        for (i in 0 until arr.length().coerceAtMost(40)) {
            val obj = arr.optJSONObject(i) ?: continue
            parseMetaObject(obj, defaultMediaType)?.let { out.add(it) }
        }
        return out
    }

    private fun parseMetaObject(obj: JSONObject, defaultMediaType: String): MediaItemMeta? {
        val rawId = obj.optString("imdb_id").ifBlank { obj.optString("id") }.trim()
        if (!rawId.startsWith("tt")) return null
        val title = obj.optString("name").trim()
        if (title.isEmpty()) return null
        val type = when (obj.optString("type").lowercase()) {
            "series", "tv" -> "tv"
            "movie" -> "movie"
            else -> defaultMediaType
        }
        val yearStr = obj.optString("releaseInfo").ifBlank { obj.optString("year") }
        val year = Regex("\\d{4}").find(yearStr)?.value?.toIntOrNull()
        val rating = obj.optString("imdbRating").toDoubleOrNull() ?: 0.0
        val runtimeMin = Regex("\\d+").find(obj.optString("runtime"))?.value?.toIntOrNull()
        val syntheticId = registerImdbId(rawId)
        return MediaItemMeta(
            tmdbId = syntheticId,
            imdbId = rawId,
            mediaType = type,
            title = title,
            year = year,
            overview = obj.optString("description", ""),
            rating = rating,
            runtimeMin = runtimeMin,
            posterPath = cinemetaPosterUpgrade(obj.optString("poster").takeIf { it.startsWith("http") }),
            backdropPath = obj.optString("background").takeIf { it.startsWith("http") },
            genres = parseStringList(obj.optJSONArray("genres")),
            logoPath = obj.optString("logo").takeIf { it.startsWith("http") }
        )
    }

    /**
     * Cinemeta's plain `cast` field is names only; photos live in `app_extras.cast[]`
     * (`{name, character, photo}`). Without them the Detail cast row showed only silhouettes
     * whenever no TMDB key is configured. Photos are absolute URLs (https only).
     */
    internal fun parseCastMembers(obj: JSONObject): List<CastMember> {
        val extras = obj.optJSONObject("app_extras")?.optJSONArray("cast")
        val rich = ArrayList<CastMember>()
        if (extras != null) {
            for (i in 0 until extras.length()) {
                val entry = extras.optJSONObject(i) ?: continue
                val name = entry.optString("name").trim()
                if (name.isEmpty() || name == "null") continue
                val photo = entry.optString("photo").trim().takeIf { it.startsWith("https://") }
                val character = entry.optString("character").trim().takeIf { it.isNotEmpty() && it != "null" }
                rich += CastMember(
                    personId = -(rich.size + 1),
                    name = name,
                    character = character,
                    profilePath = photo
                )
                if (rich.size >= 10) break
            }
        }
        if (rich.isNotEmpty()) return rich
        return parseStringList(obj.optJSONArray("cast")).take(10).mapIndexed { idx, name ->
            CastMember(personId = -(idx + 1), name = name)
        }
    }

    private fun parseStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val s = arr.optString(i).trim()
                if (s.isNotEmpty()) add(s)
            }
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://v3-cinemeta.strem.io"
        private const val MAX_RESPONSE_BYTES = 4L * 1024L * 1024L

        /** Deterministic negative ID from an IMDb ID so Cinemeta items never collide with positive TMDB IDs. */
        fun syntheticTmdbId(imdbId: String): Int {
            val digits = imdbId.removePrefix("tt").toIntOrNull()
            return if (digits != null && digits > 0) -digits else -(abs(imdbId.hashCode()) % 1_000_000_000 + 1)
        }
    }
}
