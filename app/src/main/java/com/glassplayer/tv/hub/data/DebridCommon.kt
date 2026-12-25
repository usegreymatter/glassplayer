package com.glassplayer.tv.hub.data

import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject

internal const val DEBRID_CONNECT_TIMEOUT_MS = 10_000L
internal const val DEBRID_READ_TIMEOUT_MS = 20_000L
internal const val DEBRID_CALL_TIMEOUT_MS = 30_000L
internal const val DEBRID_MAX_RESPONSE_BYTES = 4L * 1024L * 1024L
internal const val DEBRID_MAX_CACHE_ENTRIES = 64
internal const val DEBRID_RESOLVED_CACHE_TTL_MS = 30L * 60L * 1000L

private val DEBRID_JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
private val DEBRID_VIDEO_EXTENSIONS = setOf(
    "mkv", "mp4", "m4v", "avi", "mov", "ts", "m2ts", "webm", "wmv", "mpg", "mpeg"
)

internal fun isDebridVideoPath(path: String): Boolean =
    path.substringAfterLast('.', "").lowercase() in DEBRID_VIDEO_EXTENSIONS

internal fun buildDebridHttpClient(httpClient: OkHttpClient?): OkHttpClient =
    (httpClient ?: HubHttpClient.shared)
        .newBuilder()
        .cache(null)
        .connectTimeout(DEBRID_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(DEBRID_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(DEBRID_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

internal fun readDebridBoundedBody(resp: Response, maxBytes: Long = DEBRID_MAX_RESPONSE_BYTES): String =
    if (resp.body == null) "" else resp.peekBody(maxBytes).string()

internal fun parseDebridJsonObjectOrNull(raw: String): JSONObject? {
    val trimmed = raw.trimStart().removePrefix("\uFEFF").trimStart()
    if (!trimmed.startsWith("{")) return null
    return try {
        JSONObject(trimmed)
    } catch (_: Throwable) {
        null
    }
}

internal fun encodeDebridParam(value: String): String = URLEncoder.encode(value, "UTF-8")

internal fun cleanDebridApiKey(provider: () -> String?): String? =
    provider()?.trim()?.takeIf { it.isNotEmpty() }

internal fun requireDebridApiKey(provider: () -> String?, providerName: String): String =
    cleanDebridApiKey(provider) ?: throw DebridException(401, false, "$providerName API key is not configured.")

internal fun buildDebridHttpRequest(
    method: String,
    url: String,
    bearerToken: String? = null,
    formPairs: List<Pair<String, String>>? = null,
    jsonBody: String? = null
): Request {
    val builder = Request.Builder()
        .url(url)
        .header("Accept", "application/json")
    if (!bearerToken.isNullOrBlank()) {
        builder.header("Authorization", "Bearer $bearerToken")
    }
    val body = when {
        formPairs != null -> FormBody.Builder().apply {
            for ((k, v) in formPairs) add(k, v)
        }.build()
        jsonBody != null -> jsonBody.toRequestBody(DEBRID_JSON_MEDIA_TYPE)
        method.equals("POST", ignoreCase = true) || method.equals("PUT", ignoreCase = true) ->
            ByteArray(0).toRequestBody(null)
        else -> null
    }
    return builder.method(method.uppercase(), body).build()
}

internal fun <T> paginateDebridItems(all: List<T>, limit: Int, page: Int): List<T> {
    val safeLimit = limit.coerceIn(1, 100)
    val fromIdx = ((page - 1).coerceAtLeast(0)) * safeLimit
    return if (fromIdx >= all.size) emptyList() else all.subList(fromIdx, (fromIdx + safeLimit).coerceAtMost(all.size))
}

internal class DebridTtlLruCache<K, V>(maxEntries: Int = DEBRID_MAX_CACHE_ENTRIES) {
    private data class Stamped<V>(val value: V, val storedAtMs: Long)

    private val map = object : LinkedHashMap<K, Stamped<V>>(maxEntries, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, Stamped<V>>?): Boolean =
            size > maxEntries
    }

    fun get(key: K, ttlMs: Long, nowMs: Long = System.currentTimeMillis()): V? = synchronized(map) {
        if (ttlMs <= 0L) return null
        map[key]?.takeIf { nowMs - it.storedAtMs < ttlMs }?.value
    }

    fun put(key: K, value: V, nowMs: Long = System.currentTimeMillis()) = synchronized(map) {
        map[key] = Stamped(value, nowMs)
    }

    fun removeIf(predicate: (V) -> Boolean) = synchronized(map) {
        map.values.removeAll { predicate(it.value) }
    }

    fun clear() = synchronized(map) { map.clear() }
}

internal data class DebridCachedStream(val link: RdUnrestrictedLink, val torrentId: String? = null)

internal class DebridResolvedStreamCache(
    maxEntries: Int = DEBRID_MAX_CACHE_ENTRIES,
    private val ttlMs: Long = DEBRID_RESOLVED_CACHE_TTL_MS
) {
    private val lru = DebridTtlLruCache<String, DebridCachedStream>(maxEntries)

    fun get(key: String, nowMs: Long = System.currentTimeMillis()): DebridCachedStream? = lru.get(key, ttlMs, nowMs)
    fun put(key: String, link: RdUnrestrictedLink, torrentId: String? = null, nowMs: Long = System.currentTimeMillis()) =
        lru.put(key, DebridCachedStream(link, torrentId), nowMs)
    fun invalidateLink(downloadUrl: String) { lru.removeIf { it.link.downloadUrl == downloadUrl } }
    fun invalidateTorrent(torrentId: String) { lru.removeIf { it.torrentId == torrentId } }
    fun clear() = lru.clear()
}

internal sealed interface DirectStreamCandidateOutcome {
    data object NoDirectAction : DirectStreamCandidateOutcome
    data class Ready(val result: ResolvedStreamResult) : DirectStreamCandidateOutcome
    data class SkipCandidate(val failureMessage: String, val fallback: ResolvedStreamResult? = null) : DirectStreamCandidateOutcome
    data class ContinueToHash(val failureMessage: String? = null, val fallback: ResolvedStreamResult? = null) : DirectStreamCandidateOutcome
}

internal fun evaluateDirectStreamCandidate(
    providerLabel: String?,
    directId: String,
    index: Int,
    ranked: RankedStream,
    season: Int?,
    episode: Int?,
    onlyWhenNoHash: Boolean
): DirectStreamCandidateOutcome {
    val stream = ranked.stream
    val directUrl = stream.directUrl
    if (directUrl.isNullOrBlank()) return DirectStreamCandidateOutcome.NoDirectAction
    if (onlyWhenNoHash && stream.infoHash.isNotBlank()) return DirectStreamCandidateOutcome.NoDirectAction
    if (StreamRanker.isExplicitlyUncachedProxy(stream)) {
        val msg = if (providerLabel != null) "$providerLabel skipped uncached proxy stream ${index + 1}." else "Stream ${index + 1} is an uncached proxy."
        return if (stream.infoHash.isBlank()) DirectStreamCandidateOutcome.SkipCandidate(msg)
        else DirectStreamCandidateOutcome.ContinueToHash()
    }
    return when (val probe = DirectStreamProber.probeForResolve(directUrl, DirectStreamProber.expectedFor(stream, season, episode))) {
        is DirectStreamProber.ProbeResult.Ready -> DirectStreamCandidateOutcome.Ready(
            ResolvedStreamResult(
                rankedStream = ranked,
                unrestrictedLink = RdUnrestrictedLink(
                    id = directId,
                    filename = stream.filename ?: stream.title,
                    fileSize = stream.sizeBytes ?: 0L,
                    downloadUrl = probe.resolvedUrl
                ),
                torrentId = null
            )
        )
        is DirectStreamProber.ProbeResult.UncachedPlaceholder -> {
            val msg = if (providerLabel != null) "$providerLabel skipped caching stream ${index + 1} (${probe.reason})."
            else "Stream ${index + 1} is still caching (${probe.reason})."
            if (stream.infoHash.isBlank()) DirectStreamCandidateOutcome.SkipCandidate(msg)
            else DirectStreamCandidateOutcome.ContinueToHash(failureMessage = msg)
        }
        is DirectStreamProber.ProbeResult.NotProven -> {
            val fallback = ResolvedStreamResult(
                rankedStream = ranked,
                unrestrictedLink = RdUnrestrictedLink(
                    id = directId,
                    filename = stream.filename ?: stream.title,
                    fileSize = stream.sizeBytes ?: 0L,
                    downloadUrl = probe.url
                ),
                torrentId = null
            )
            if (stream.infoHash.isBlank()) DirectStreamCandidateOutcome.SkipCandidate(failureMessage = "", fallback = fallback)
            else DirectStreamCandidateOutcome.ContinueToHash(fallback = fallback)
        }
    }
}

internal inline fun <T> selectBestDebridFile(
    items: List<T>,
    targetFilename: String?,
    targetSizeBytes: Long?,
    stremioFileIdx: Int?,
    season: Int?,
    episode: Int?,
    pathOf: (T) -> String,
    bytesOf: (T) -> Long
): T? {
    if (items.isEmpty()) return null
    val rdFiles = items.mapIndexed { idx, item ->
        RdTorrentFile(id = idx + 1, path = pathOf(item), bytes = bytesOf(item), selected = true)
    }
    val matchedOneBased = RealDebridClient.matchTargetFileId(
        files = rdFiles,
        targetFilename = targetFilename,
        targetSizeBytes = targetSizeBytes,
        stremioFileIdx = stremioFileIdx,
        season = season,
        episode = episode
    ) ?: return if (EpisodeFileMatcher.isEpisodeRequest(season, episode)) null else items.maxByOrNull(bytesOf)
    return items.getOrNull(matchedOneBased - 1)
        ?: if (EpisodeFileMatcher.isEpisodeRequest(season, episode)) null else items.maxByOrNull(bytesOf)
}

internal inline fun <T> buildDebridTorrentDetails(
    torrent: RdTorrent,
    items: List<T>,
    pathOf: (T) -> String,
    bytesOf: (T) -> Long,
    linkOf: (T) -> String
): RdTorrentDetails {
    val videoItems = items.filter { isDebridVideoPath(pathOf(it)) }.ifEmpty { items }
    val files = videoItems.mapIndexed { idx, item ->
        RdTorrentFile(id = idx + 1, path = pathOf(item), bytes = bytesOf(item), selected = true, linkIndex = idx)
    }
    return RdTorrentDetails(
        id = torrent.id,
        filename = torrent.filename,
        status = torrent.status,
        progress = torrent.progress.toInt().coerceIn(0, 100),
        files = files,
        links = videoItems.map(linkOf)
    )
}
