package com.glassplayer.tv.hub.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class IntroSegment(
    val startMs: Long,
    val endMs: Long
)

/**
 * Community Skip Intro client backed by IntroDB (`https://api.introdb.app/intro`).
 *
 * Uses [HubHttpClient.newBuilder] (retaining the shared HTTP disk cache & connection pool)
 * with tight 4-second connect/read timeouts and a 64-entry in-memory LRU cache that also
 * caches negative `404` responses so missing episodes are never re-queried.
 */
class IntroDbClient(
    private val baseUrl: String = DEFAULT_BASE_URL,
    httpClient: OkHttpClient? = null
) {
    private val client: OkHttpClient = (httpClient ?: HubHttpClient.shared)
        .newBuilder()
        .connectTimeout(TIMEOUT_SEC, TimeUnit.SECONDS)
        .readTimeout(TIMEOUT_SEC, TimeUnit.SECONDS)
        .build()

    private data class CacheEntry(
        val segment: IntroSegment?,
        val storedAtMs: Long
    )

    private val cache = object : LinkedHashMap<String, CacheEntry>(MAX_CACHE_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    fun clearCache() {
        synchronized(cache) {
            cache.clear()
        }
    }

    suspend fun getIntroSegment(
        imdbId: String,
        season: Int,
        episode: Int
    ): IntroSegment? = withContext(Dispatchers.IO) {
        val cleanImdb = imdbId.trim()
        if (cleanImdb.isEmpty() || season <= 0 || episode <= 0) return@withContext null

        val cacheKey = "$cleanImdb:$season:$episode"
        val now = System.currentTimeMillis()
        synchronized(cache) {
            val cached = cache[cacheKey]
            if (cached != null && now - cached.storedAtMs < CACHE_TTL_MS) {
                return@withContext cached.segment
            }
        }

        val encodedImdb = URLEncoder.encode(cleanImdb, "UTF-8")
        val url = "${baseUrl.trimEnd('/')}/intro?imdb_id=$encodedImdb&season=$season&episode=$episode"
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/json")
            .build()

        val result = runCatching {
            client.newCall(request).execute().use { resp ->
                when {
                    resp.code == 404 -> {
                        putCache(cacheKey, null)
                        null
                    }
                    !resp.isSuccessful -> null
                    else -> {
                        val body = resp.body?.string().orEmpty()
                        val segment = parseIntroSegment(body)
                        putCache(cacheKey, segment)
                        segment
                    }
                }
            }
        }.getOrNull()

        result
    }

    private fun putCache(key: String, segment: IntroSegment?) {
        synchronized(cache) {
            cache[key] = CacheEntry(segment, System.currentTimeMillis())
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.introdb.app"
        private const val TIMEOUT_SEC = 4L
        private const val MAX_CACHE_ENTRIES = 64
        private const val CACHE_TTL_MS = 6L * 60L * 60L * 1000L // 6 hours

        internal fun parseIntroSegment(rawJson: String): IntroSegment? {
            if (rawJson.isBlank()) return null
            val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
            val obj = root.optJSONObject("intro") ?: root

            val startMs = extractMillis(obj, "start_ms", "start_sec") ?: return null
            val endMs = extractMillis(obj, "end_ms", "end_sec") ?: return null
            if (startMs < 0L || endMs <= startMs) return null
            return IntroSegment(startMs = startMs, endMs = endMs)
        }

        private fun extractMillis(obj: JSONObject, msKey: String, secKey: String): Long? {
            if (obj.has(msKey) && !obj.isNull(msKey)) {
                val ms = obj.optDouble(msKey, Double.NaN)
                if (!ms.isNaN() && ms >= 0.0) return ms.toLong()
            }
            if (obj.has(secKey) && !obj.isNull(secKey)) {
                val sec = obj.optDouble(secKey, Double.NaN)
                if (!sec.isNaN() && sec >= 0.0) return (sec * 1000.0).toLong()
            }
            return null
        }
    }
}
