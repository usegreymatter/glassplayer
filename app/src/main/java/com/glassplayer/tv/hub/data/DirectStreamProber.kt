package com.glassplayer.tv.hub.data

import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Lightweight 1-byte pre-flight probe for Stremio debrid-proxy URLs (ElfHosted, Comet,
 * MediaFusion, StremThru, Torrentio, AIOStreams, etc.).
 *
 * Debrid proxy addons frequently return a 10-second `"Title isn't ready yet — Brought to you
 * by ElfHosted"` MP4 clip (~0.5–5 MB) when a torrent is not actually cached on the user's
 * debrid account. Sending a single `GET` with `Range: bytes=0-0` (3s timeout; a timeout or
 * error is NotProven, never Ready) lets GlassPlayer skip uncached placeholder clips in ~300 ms before the video
 * player even opens.
 */
object DirectStreamProber {

    sealed class ProbeResult {
        data class Ready(val resolvedUrl: String) : ProbeResult()
        data class UncachedPlaceholder(val reason: String) : ProbeResult()
        /** Timeout, network error or unknown size: neither good nor bad. [url] is the unproven original. */
        data class NotProven(val reason: String, val url: String) : ProbeResult()
    }

    /** Any real movie or TV episode is far larger than 25 MB; 10s placeholder MP4s are 0.3–5 MB. */
    private const val PLACEHOLDER_MAX_BYTES = 25L * 1024L * 1024L
    private const val PROBE_TIMEOUT_MS = 3_000L

    private val PROXY_HOST_MARKERS = listOf(
        "elfhosted",
        "torrentio",
        "comet",
        "mediafusion",
        "stremthru",
        "debridio",
        "jackettio",
        "annatar",
        "knightcrawler",
        "aiostreams",
        "stremio"
    )

    private val PROXY_PATH_MARKERS = listOf(
        "/playback/",
        "/resolve/",
        "/stream/",
        "/download/"
    )

    private val PLACEHOLDER_URL_REGEX = Regex(
        "(?i)(?:not[_-]?cached|uncached|not[_-]?ready|download[_-]?in[_-]?progress|downloading|caching|placeholder|unavailable|no[_-]?cache|waiting|error\\.mp4|rate[_-]?limit)"
    )

    private val CONTENT_RANGE_TOTAL_REGEX = Regex("""bytes\s+\d+-\d+/(\d+)""", RegexOption.IGNORE_CASE)

    private val HLS_OR_PLAYLIST_REGEX = Regex("(?i)(?:mpegurl|m3u8|dash\\+xml|\\.mpd(?:\\?|$))")

    private val VIDEO_URL_EXT_REGEX = Regex("(?i)\\.(?:mp4|mkv|webm|mov|m4v|ts|avi)(?:\\?|$)")

    private val probeClient: OkHttpClient by lazy {
        HubHttpClient.shared.newBuilder()
            .callTimeout(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .connectTimeout(2_000L, TimeUnit.MILLISECONDS)
            .readTimeout(2_500L, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun isLikelyDebridProxyUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return false
        }
        val lower = trimmed.lowercase(Locale.US)
        // Never probe local LAN servers or already-unrestricted direct CDN links
        if (lower.contains("://192.168.") ||
            lower.contains("://10.") ||
            lower.contains("://127.") ||
            lower.contains("://localhost") ||
            lower.contains(".download.real-debrid.com/") ||
            lower.contains("cdn.torbox.app/")
        ) {
            return false
        }
        return PROXY_HOST_MARKERS.any { lower.contains(it) } ||
            PROXY_PATH_MARKERS.any { lower.contains(it) }
    }

    fun isPlaceholderRedirectUrl(finalUrl: String): Boolean {
        if (finalUrl.isBlank()) return false
        return PLACEHOLDER_URL_REGEX.containsMatchIn(finalUrl)
    }

    fun parseTotalLengthBytes(contentRange: String?, contentLength: Long): Long? {
        if (!contentRange.isNullOrBlank()) {
            // On a ranged reply Content-Length is the slice (1 byte), so an unknown total ("/*") stays unknown
            val match = CONTENT_RANGE_TOTAL_REGEX.find(contentRange)
            return match?.groupValues?.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0L }
        }
        return contentLength.takeIf { it > 0L }
    }

    fun isSuspectedPlaceholderResponse(
        finalUrl: String,
        httpCode: Int,
        contentType: String?,
        totalBytes: Long?
    ): Boolean {
        if (isPlaceholderRedirectUrl(finalUrl)) return true
        if (httpCode in 400..599) return true
        val ct = contentType?.lowercase(Locale.US).orEmpty()
        if (HLS_OR_PLAYLIST_REGEX.containsMatchIn(ct) || HLS_OR_PLAYLIST_REGEX.containsMatchIn(finalUrl)) {
            return false
        }
        if (totalBytes != null && totalBytes in 1L until PLACEHOLDER_MAX_BYTES) {
            val looksLikeVideo = ct.isBlank() ||
                ct.startsWith("video/") ||
                ct.startsWith("application/octet-stream") ||
                VIDEO_URL_EXT_REGEX.containsMatchIn(finalUrl)
            if (looksLikeVideo) return true
        }
        return false
    }

    /**
     * Probes [url]. With [expected] the server-reported total size (Content-Range) must also match
     * ([StreamProbePolicy]); without it only the legacy placeholder signals apply. A timeout or error
     * is [ProbeResult.NotProven], never [ProbeResult.Ready]: callers decide whether to launch it anyway.
     */
    fun probeDirectStream(
        url: String,
        client: OkHttpClient = probeClient,
        expected: ExpectedStream? = null
    ): ProbeResult {
        if (!isLikelyDebridProxyUrl(url)) {
            return ProbeResult.Ready(url)
        }
        return try {
            val request = Request.Builder()
                .url(url)
                .get()
                .header("Range", "bytes=0-0")
                .header("User-Agent", "GlassPlayerTV/1.0")
                .build()
            client.newCall(request).execute().use { resp ->
                val finalUrl = resp.request.url.toString()
                val contentType = resp.header("Content-Type")
                val contentRange = resp.header("Content-Range")
                val contentLength = resp.body?.contentLength() ?: -1L
                val totalBytes = parseTotalLengthBytes(contentRange, contentLength)

                when (StreamProbePolicy.classifyResponse(finalUrl, resp.code, contentType, totalBytes, expected)) {
                    ProbeVerdict.PLACEHOLDER -> {
                        val reason = when {
                            isPlaceholderRedirectUrl(finalUrl) -> "redirected to uncached placeholder"
                            resp.code in 400..599 -> "HTTP ${resp.code}"
                            totalBytes != null -> "placeholder clip (${totalBytes / 1024} KB)"
                            else -> "uncached proxy clip"
                        }
                        ProbeResult.UncachedPlaceholder(reason)
                    }
                    ProbeVerdict.NOT_PROVEN -> ProbeResult.NotProven("size not reported", url)
                    // Hand the player the redirect target so the proxy is not resolved a second time.
                    // Without a redirect keep the original string, untouched by URL re-encoding.
                    ProbeVerdict.PROVEN -> {
                        val resolved = if (resp.priorResponse == null) url else finalUrl
                        // Only a size-checked proof is remembered, so a later resolve does not probe again
                        if (expected != null) recordProven(url, resolved, System.currentTimeMillis())
                        ProbeResult.Ready(resolved)
                    }
                }
            }
        } catch (_: Throwable) {
            // Timeout or transient network error: not proof of anything. Never reported as Ready.
            ProbeResult.NotProven("probe timed out or failed", url)
        }
    }

    /** Expectation for the resolve-time probe, built from the scraped stream and the requested episode. */
    internal fun expectedFor(stream: ScraperStream, season: Int?, episode: Int?): ExpectedStream =
        ExpectedStream(isMovie = !EpisodeFileMatcher.isEpisodeRequest(season, episode), sizeBytes = stream.sizeBytes)

    private const val PROVEN_TTL_MS = 90_000L
    private const val PROVEN_MAX = 32
    // In memory only (never logged or persisted): original url -> (resolved url, proven at ms)
    private val provenUrls = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()

    internal fun recordProven(url: String, resolvedUrl: String, nowMs: Long) {
        if (provenUrls.size >= PROVEN_MAX) provenUrls.clear()
        provenUrls[url] = resolvedUrl to nowMs
    }

    internal fun clearProvenForTest() = provenUrls.clear()

    /** Unit-test seam for the network leg of [probeForResolve]; always null in production. */
    @Volatile
    internal var probeOverrideForTest: ((String, ExpectedStream?) -> ProbeResult)? = null

    /**
     * Resolve-time probe: a url already proven (with the size check) by the startup prove step within the
     * last [PROVEN_TTL_MS] is answered from memory, so it costs no second round trip. Otherwise probes with
     * [expected] so the size check also applies here.
     */
    fun probeForResolve(
        url: String,
        expected: ExpectedStream?,
        client: OkHttpClient = probeClient,
        nowMs: Long = System.currentTimeMillis()
    ): ProbeResult {
        val hit = provenUrls[url]
        if (hit != null && nowMs - hit.second in 0..PROVEN_TTL_MS) return ProbeResult.Ready(hit.first)
        probeOverrideForTest?.let { return it(url, expected) }
        return probeDirectStream(url, client, expected)
    }

    /** The verdict of [probeDirectStream] without the URL (for ordering and logging). */
    fun verdictOf(result: ProbeResult): ProbeVerdict = when (result) {
        is ProbeResult.Ready -> ProbeVerdict.PROVEN
        is ProbeResult.UncachedPlaceholder -> ProbeVerdict.PLACEHOLDER
        is ProbeResult.NotProven -> ProbeVerdict.NOT_PROVEN
    }
}
