package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.ParsedPersonQuery
import com.glassplayer.tv.hub.data.TmdbClient
import com.glassplayer.tv.hub.data.parseGenreBrowse

/** Logcat tag of the one line written for every completed search. */
internal const val SEARCH_LOG_TAG = "GPSearch"
private const val MAX_LOGGED_QUERY_CHARS = 80

/** Where a search came from. */
enum class SearchSource { VOICE, TYPED, CHIP }

/** A search in flight: what was asked, how, and when it started. */
internal data class SearchTrace(
    val query: String,
    val source: SearchSource,
    val startedNs: Long = System.nanoTime()
) {
    fun elapsedMs(nowNs: Long = System.nanoTime()): Long = (nowNs - startedNs) / 1_000_000L
}

private val URL_LIKE = Regex("""(?i)\b(?:[a-z][a-z0-9+.-]*://|www\.|magnet:)\S+""")
// Only with "=" or ":" so that titles such as "the secret garden" are logged as typed.
private val KEY_ASSIGNMENT = Regex("""(?i)\b(?:api[_-]?key|access[_-]?token|token|password|secret)\s*[=:]\s*\S+""")
private val KEY_LIKE = Regex("""(?=[A-Za-z0-9_\-.]*\d)[A-Za-z0-9_\-.]{20,}""")
private val CONTROL_OR_QUOTE = Regex("""[\p{Cntrl}"\u2028\u2029]+""")

/** A query as it may appear in logcat: one line, no links or key-shaped text, at most 80 characters. */
internal fun loggableQuery(raw: String): String =
    raw.replace(CONTROL_OR_QUOTE, " ")
        .replace(URL_LIKE, "<url>")
        .replace(KEY_ASSIGNMENT, "<redacted>")
        .replace(KEY_LIKE, "<redacted>")
        .trim()
        .take(MAX_LOGGED_QUERY_CHARS)

internal fun formatSearchLog(
    query: String,
    source: SearchSource,
    person: ParsedPersonQuery?,
    genre: String?,
    resultCount: Int,
    hasMore: Boolean,
    latencyMs: Long
): String {
    val name = person?.takeIf { it.isExplicitPersonIntent }?.personName?.let(::loggableQuery)
    val from = person?.minYear
    val to = person?.maxYear
    val years = if (from != null || to != null) "${from ?: ""}-${to ?: ""}" else null
    return "q=\"${loggableQuery(query)}\" src=${source.name.lowercase()}" +
        " person=${name?.let { "\"$it\"" } ?: "-"} type=${person?.mediaTypeFilter ?: "-"}" +
        " time=${years ?: "-"} genre=${genre ?: "-"}" +
        " n=$resultCount more=$hasMore ms=$latencyMs"
}

/** [formatSearchLog] with the intent read from the query itself. */
internal fun searchLogLine(trace: SearchTrace, resultCount: Int, hasMore: Boolean, latencyMs: Long = trace.elapsedMs()): String {
    val genre = parseGenreBrowse(trace.query)
    val parsed = TmdbClient.parsePersonQuery(trace.query)
    return formatSearchLog(
        query = trace.query,
        source = trace.source,
        person = parsed.copy(mediaTypeFilter = parsed.mediaTypeFilter ?: genre?.mediaType),
        genre = genre?.genreName,
        resultCount = resultCount,
        hasMore = hasMore,
        latencyMs = latencyMs
    )
}

internal fun logSearch(trace: SearchTrace, resultCount: Int, hasMore: Boolean = false) {
    // runCatching: android.util.Log is not available in plain JVM tests.
    runCatching { android.util.Log.i(SEARCH_LOG_TAG, searchLogLine(trace, resultCount, hasMore)) }
}
