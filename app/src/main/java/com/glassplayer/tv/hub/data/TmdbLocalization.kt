package com.glassplayer.tv.hub.data

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/** The title to show for a TMDB object in UI language [tag]; null when TMDB only has an untranslated foreign one. */
internal fun pickDisplayTitle(obj: JSONObject, mediaType: String, tag: String): String? {
    val tv = mediaType == "tv"
    return ContentLanguage.pickTitle(
        localized = obj.optString(if (tv) "name" else "title"),
        original = obj.optString(if (tv) "original_name" else "original_title"),
        originalLanguage = obj.optString("original_language"),
        tag = tag
    )
}

/** Details pages were asked for by id, so they always need some title, even an untranslated one. */
internal fun lastResortTitle(obj: JSONObject, mediaType: String): String {
    val tv = mediaType == "tv"
    return obj.optString(if (tv) "name" else "title")
        .ifBlank { obj.optString(if (tv) "original_name" else "original_title") }
}

/**
 * Maps localized genre names back to the English ones in [TmdbClient.GENRE_ID_TO_NAME]. Anything that compares
 * genre names (the Kids gate above all) must go through [canonical], or it stops matching in other languages.
 */
internal object GenreNames {
    private val toEnglish = ConcurrentHashMap<String, String>()

    fun learn(names: Map<Int, String>) {
        names.forEach { (id, name) ->
            TmdbClient.GENRE_ID_TO_NAME[id]?.let { toEnglish[name.trim().lowercase()] = it }
        }
    }

    fun canonical(name: String): String = toEnglish[name.trim().lowercase()] ?: name
}

/** Per-language TMDB genre names for `genre_ids`, which list endpoints return without names. */
internal class GenreCatalog {
    private val byLanguage = ConcurrentHashMap<String, Map<Int, String>>()

    fun name(tag: String, id: Int): String? = byLanguage[tag]?.get(id) ?: TmdbClient.GENRE_ID_TO_NAME[id]

    /** Fetches both genre lists once per language. A failure leaves the English names and retries next time. */
    suspend fun ensure(tag: String, fetch: suspend (String, Map<String, String>) -> JSONObject) {
        if (byLanguage.containsKey(tag)) return
        try {
            val names = HashMap<Int, String>()
            for (path in listOf("/genre/movie/list", "/genre/tv/list")) {
                val arr = fetch(path, mapOf("language" to tag)).optJSONArray("genres") ?: continue
                for (i in 0 until arr.length()) {
                    val genre = arr.optJSONObject(i) ?: continue
                    val name = genre.optString("name")
                    if (name.isNotBlank() && name != "null") names[genre.optInt("id")] = name
                }
            }
            if (names.isNotEmpty()) {
                GenreNames.learn(names)
                byLanguage[tag] = names
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            // Genre names are cosmetic: never fail the request that needed them.
        }
    }
}
