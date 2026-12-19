package com.glassplayer.phone.data

import com.glassplayer.phone.ApiException
import com.glassplayer.phone.NoConnectionException
import com.glassplayer.phone.NotConfiguredException
import com.glassplayer.tv.hub.data.MediaItemMeta
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.Locale

/** TMDB reads in the UI language. Posters come from [MediaItemMeta.posterUrl] (w342). */
class TmdbApi(
    apiKey: String,
    private val client: OkHttpClient = OkHttpClient(),
    private val baseUrl: String = "https://api.themoviedb.org/3",
    private val language: () -> String = { Locale.getDefault().toLanguageTag() }
) {
    private val key = apiKey.trim()

    suspend fun search(query: String): List<MediaItemMeta> {
        val results = get("search/multi", "query" to query).optJSONArray("results") ?: return emptyList()
        return (0 until results.length()).mapNotNull { i ->
            val json = results.optJSONObject(i) ?: return@mapNotNull null
            val type = json.optString("media_type")
            if (type == "movie" || type == "tv") parse(json, type) else null // drop people
        }
    }

    suspend fun details(tmdbId: Int, mediaType: String): MediaItemMeta {
        val type = if (mediaType.equals("tv", ignoreCase = true)) "tv" else "movie"
        return parse(get("$type/$tmdbId"), type)
    }

    private fun parse(json: JSONObject, type: String): MediaItemMeta {
        fun text(name: String) = if (json.isNull(name)) "" else json.optString(name)
        val tv = type == "tv"
        return MediaItemMeta(
            tmdbId = json.getInt("id"),
            mediaType = type,
            title = text(if (tv) "name" else "title"),
            year = text(if (tv) "first_air_date" else "release_date").take(4).toIntOrNull(),
            overview = text("overview"),
            posterPath = text("poster_path").ifBlank { null }
        )
    }

    private suspend fun get(path: String, vararg params: Pair<String, String>): JSONObject {
        if (key.isEmpty()) throw NotConfiguredException()
        // A v4 read token goes in a header, a v3 key in the query (same rule as the TV app).
        val bearer = key.startsWith("eyJ") && key.count { it == '.' } >= 2
        val url = "$baseUrl/$path".toHttpUrl().newBuilder().apply {
            addQueryParameter("language", language())
            params.forEach { (name, value) -> addQueryParameter(name, value) }
            if (!bearer) addQueryParameter("api_key", key)
        }.build()
        val request = Request.Builder().url(url).header("Accept", "application/json").apply {
            if (bearer) header("Authorization", "Bearer $key")
        }.build()
        return withContext(Dispatchers.IO) {
            val body = try {
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw ApiException(response.code)
                    response.body?.string().orEmpty()
                }
            } catch (e: IOException) {
                throw NoConnectionException()
            }
            JSONObject(body)
        }
    }
}
