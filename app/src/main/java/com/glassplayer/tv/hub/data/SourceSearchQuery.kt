package com.glassplayer.tv.hub.data

import java.text.Normalizer
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException

/** Normalizes titles and resolves source lookup IDs (IMDB first, TMDB fallback). */
object SourceSearchQuery {
    private val COMBINING_MARKS = Regex("\\p{M}+")
    private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")
    private val WHITESPACE = Regex("\\s+")

    /** NFKD diacritic stripping, punctuation/separator folding, whitespace collapse and lowercase. */
    fun normalizeSearchTitle(raw: String): String {
        if (raw.isBlank()) return ""
        val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFKD)
        val stripped = COMBINING_MARKS.replace(decomposed, "")
        val folded = NON_WORD.replace(stripped, " ")
        return WHITESPACE.replace(folded, " ").trim().lowercase(Locale.ROOT)
    }

    /** Trimmed, deduplicated normalized title candidates preserving priority order. */
    fun buildAlternateTitleQueries(
        primary: String,
        alternates: List<String> = emptyList()
    ): List<String> {
        val out = LinkedHashSet<String>()
        normalizeSearchTitle(primary).takeIf { it.isNotEmpty() }?.let { out += it }
        for (alt in alternates) {
            normalizeSearchTitle(alt).takeIf { it.isNotEmpty() }?.let { out += it }
        }
        return out.toList()
    }

    /** Normalized IMDB `tt...` ID first, then `tmdb:<id>` when a positive TMDB ID is available. */
    fun buildSourceLookupIds(imdbId: String?, tmdbId: Int?): List<String> {
        val out = ArrayList<String>(2)
        val raw = imdbId?.trim()?.lowercase(Locale.ROOT)?.filterNot { it.isWhitespace() }.orEmpty()
        val imdb = when {
            raw.startsWith("tt") && raw.length > 2 -> raw
            raw.isNotEmpty() && raw.all { it.isDigit() } -> "tt$raw"
            else -> null
        }
        if (imdb != null) out += imdb
        if (tmdbId != null && tmdbId > 0) out += "tmdb:$tmdbId"
        return out
    }

    /**
     * Tries lookup IDs in priority order (IMDB first) and only falls back to the next ID when a
     * lookup returns an empty list. A failed lookup is treated as empty so TMDB can still answer.
     */
    suspend fun resolveStreamsImdbFirst(
        imdbId: String?,
        tmdbId: Int?,
        fetchById: suspend (String) -> List<ScraperStream>
    ): List<ScraperStream> {
        for (id in buildSourceLookupIds(imdbId, tmdbId)) {
            val streams = try {
                fetchById(id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            if (streams.isNotEmpty()) return streams
        }
        return emptyList()
    }
}

fun normalizeSearchTitle(raw: String): String = SourceSearchQuery.normalizeSearchTitle(raw)

fun buildAlternateTitleQueries(primary: String, alternates: List<String> = emptyList()): List<String> =
    SourceSearchQuery.buildAlternateTitleQueries(primary, alternates)

fun buildSourceLookupIds(imdbId: String?, tmdbId: Int?): List<String> =
    SourceSearchQuery.buildSourceLookupIds(imdbId, tmdbId)

suspend fun resolveStreamsImdbFirst(
    imdbId: String?,
    tmdbId: Int?,
    fetchById: suspend (String) -> List<ScraperStream>
): List<ScraperStream> = SourceSearchQuery.resolveStreamsImdbFirst(imdbId, tmdbId, fetchById)
