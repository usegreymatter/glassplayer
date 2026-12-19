package com.glassplayer.tv.hub.data

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/** The title to show for a TMDB object in UI language [tag]; see [ContentLanguage.pickTitle] for [strict]. */
internal fun pickDisplayTitle(obj: JSONObject, mediaType: String, tag: String, strict: Boolean = false): String? {
    val tv = mediaType == "tv"
    return ContentLanguage.pickTitle(
        localized = obj.optString(if (tv) "name" else "title"),
        original = obj.optString(if (tv) "original_name" else "original_title"),
        originalLanguage = obj.optString("original_language"),
        tag = tag,
        strict = strict
    )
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

    internal fun clearForTest() = toEnglish.clear()
}

/** Per-language TMDB genre names for `genre_ids`, which list endpoints return without names. */
internal class GenreCatalog {
    private val byLanguage = ConcurrentHashMap<String, Map<Int, String>>()

    private val lastFailureMs = ConcurrentHashMap<String, Long>()

    fun name(tag: String, id: Int): String? = byLanguage[tag]?.get(id) ?: TmdbClient.GENRE_ID_TO_NAME[id]

    /**
     * Fetches both genre lists once per language, keeping whichever succeeds. English needs no fetch
     * ([TmdbClient.GENRE_ID_TO_NAME] is the fallback). When neither list yields names, waits before retrying.
     */
    suspend fun ensure(tag: String, fetch: suspend (String, Map<String, String>) -> JSONObject) {
        if (tag == "en-US" || byLanguage.containsKey(tag)) return
        val failedAt = lastFailureMs[tag]
        if (failedAt != null && System.currentTimeMillis() - failedAt < RETRY_AFTER_MS) return
        val names = HashMap<Int, String>()
        for (path in listOf("/genre/movie/list", "/genre/tv/list")) {
            try {
                val arr = fetch(path, mapOf("language" to tag)).optJSONArray("genres") ?: continue
                for (i in 0 until arr.length()) {
                    val genre = arr.optJSONObject(i) ?: continue
                    val name = genre.optString("name")
                    if (name.isNotBlank() && name != "null") names[genre.optInt("id")] = name
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                // Genre names are cosmetic: never fail the request that needed them.
            }
        }
        if (names.isEmpty()) {
            lastFailureMs[tag] = System.currentTimeMillis()
        } else {
            GenreNames.learn(names)
            byLanguage[tag] = names
        }
    }

    private companion object {
        const val RETRY_AFTER_MS = 60_000L
    }
}
