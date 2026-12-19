package com.glassplayer.tv.hub.data

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONObject

/** TMDB's `original_language`, or "" when absent. Android's `optString` turns a JSON null into the word "null". */
internal fun originalLanguageOf(obj: JSONObject): String =
    if (obj.isNull("original_language")) "" else obj.optString("original_language")

/** The title to show for a TMDB object in UI language [tag]; see [ContentLanguage.pickTitle] for [strict]. */
internal fun pickDisplayTitle(obj: JSONObject, mediaType: String, tag: String, strict: Boolean = false): String? {
    val tv = mediaType == "tv"
    return ContentLanguage.pickTitle(
        localized = obj.optString(if (tv) "name" else "title"),
        original = obj.optString(if (tv) "original_name" else "original_title"),
        originalLanguage = originalLanguageOf(obj),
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
    private data class Backoff(val retryAtMs: Long, val delayMs: Long)

    /** language -> list path -> names. Only lists that loaded are stored, so a failure is never pinned. */
    private val loaded = ConcurrentHashMap<String, ConcurrentHashMap<String, Map<Int, String>>>()
    private val backoff = ConcurrentHashMap<String, Backoff>()
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    internal var clock: () -> Long = System::currentTimeMillis

    fun name(tag: String, id: Int): String? =
        loaded[tag]?.values?.firstNotNullOfOrNull { it[id] } ?: TmdbClient.GENRE_ID_TO_NAME[id]

    /**
     * Fetches whichever genre lists [tag] is still missing, one fetch per language at a time; concurrent callers
     * wait for it. English needs none ([TmdbClient.GENRE_ID_TO_NAME] is the fallback). A failed list is
     * retried by a later call, after an exponential backoff.
     */
    suspend fun ensure(tag: String, fetch: suspend (String, Map<String, String>) -> JSONObject) {
        if (tag == "en-US" || !isDue(tag)) return
        val mine = CompletableDeferred<Unit>()
        val running = inFlight.putIfAbsent(tag, mine)
        if (running != null) return running.await()
        try {
            if (isDue(tag)) loadMissing(tag, fetch) // the previous owner may have just finished
        } finally {
            inFlight.remove(tag, mine)
            mine.complete(Unit) // also on cancellation, so waiters never hang
        }
    }

    private fun isDue(tag: String): Boolean =
        (loaded[tag]?.size ?: 0) < PATHS.size && clock() >= (backoff[tag]?.retryAtMs ?: Long.MIN_VALUE)

    private suspend fun loadMissing(tag: String, fetch: suspend (String, Map<String, String>) -> JSONObject) {
        val lists = loaded.getOrPut(tag) { ConcurrentHashMap() }
        for (path in PATHS) {
            if (path in lists.keys) continue
            try {
                val names = parseNames(fetch(path, mapOf("language" to tag)))
                if (names.isNotEmpty()) {
                    GenreNames.learn(names)
                    lists[path] = names
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                // Genre names are cosmetic: never fail the request that needed them.
            }
        }
        if (lists.size == PATHS.size) {
            backoff.remove(tag)
        } else {
            val delay = backoff[tag]?.let { minOf(it.delayMs * 2, MAX_RETRY_MS) } ?: FIRST_RETRY_MS
            backoff[tag] = Backoff(clock() + delay, delay)
        }
    }

    private fun parseNames(json: JSONObject): Map<Int, String> {
        val arr = json.optJSONArray("genres") ?: return emptyMap()
        val names = HashMap<Int, String>()
        for (i in 0 until arr.length()) {
            val genre = arr.optJSONObject(i) ?: continue
            val name = genre.optString("name")
            if (name.isNotBlank() && name != "null") names[genre.optInt("id")] = name
        }
        return names
    }

    private companion object {
        val PATHS = listOf("/genre/movie/list", "/genre/tv/list")
        const val FIRST_RETRY_MS = 15_000L
        const val MAX_RETRY_MS = 300_000L
    }
}
