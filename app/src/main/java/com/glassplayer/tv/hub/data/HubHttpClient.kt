package com.glassplayer.tv.hub.data

import android.content.Context
import okhttp3.Cache
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Shared OkHttp singleton for all GlassPlayer Hub HTTP clients (TMDB, Real-Debrid,
 * Stremio scrapers, SubDL/OpenSubtitles, OpenAI voice, and Trakt).
 *
 * Benefits:
 * - HTTP/2 multiplexing (`h2` + `http/1.1` fallback) over a single shared [ConnectionPool]
 *   (8 idle connections, 5-minute keep-alive) to eliminate redundant TLS handshakes.
 * - Transparent `Accept-Encoding: gzip` request header & automatic decompression via OkHttp's
 *   built-in `BridgeInterceptor` (clients must NOT manually set `Accept-Encoding`).
 * - Optional 20 MiB HTTP disk [Cache] for `ETag` / `Cache-Control` / `304 Not Modified`.
 */
object HubHttpClient {
    const val HTTP_CACHE_SIZE_BYTES: Long = 20L * 1024L * 1024L // 20 MiB
    private const val CACHE_DIR_NAME = "hub_http_cache"

    val connectionPool: ConnectionPool = ConnectionPool(8, 5, TimeUnit.MINUTES)

    @Volatile
    private var _shared: OkHttpClient = buildBaseClient()

    /**
     * Shared [OkHttpClient] instance. Derive per-client instances via `shared.newBuilder()`
     * so they share the same [ConnectionPool], [okhttp3.Dispatcher], and disk [Cache].
     */
    val shared: OkHttpClient
        get() = _shared

    /** Convenience shortcut for `shared.newBuilder()`. */
    fun newBuilder(): OkHttpClient.Builder = _shared.newBuilder()

    /**
     * Initializes the 20 MiB HTTP disk cache in [cacheDir]/hub_http_cache while preserving
     * the shared [ConnectionPool] and [okhttp3.Dispatcher]. Safe to call from `Application.onCreate()`.
     */
    /** Directory for [TmdbDiskCache] (credential-free TMDB JSON). Set by [init]; null before init / in unit tests. */
    @Volatile
    var tmdbCacheDir: File? = null
        private set

    @Synchronized
    fun init(cacheDir: File): OkHttpClient {
        tmdbCacheDir = File(cacheDir, "tmdb_json_cache")
        if (_shared.cache != null) return _shared
        val httpCacheDir = File(cacheDir, CACHE_DIR_NAME)
        if (!httpCacheDir.exists()) {
            httpCacheDir.mkdirs()
        }
        val cache = Cache(httpCacheDir, HTTP_CACHE_SIZE_BYTES)
        _shared = _shared.newBuilder()
            .cache(cache)
            .build()
        return _shared
    }

    /** Convenience overload for Android [Context]. */
    fun init(context: Context): OkHttpClient = init(context.applicationContext.cacheDir)

    internal val CORE_PRECONNECT_HOSTS: List<String> = listOf(
        "https://api.themoviedb.org",
        "https://api.real-debrid.com"
    )

    /**
     * Fires non-blocking, lightweight `HEAD` probes to warm DNS + TLS/HTTP2 sockets in the shared
     * [ConnectionPool] at cold launch. Offline/network errors are silently swallowed.
     */
    fun preconnectCoreHosts() {
        runCatching {
            val probeClient = _shared.newBuilder()
                .cache(null)
                .connectTimeout(2, TimeUnit.SECONDS)
                .readTimeout(2, TimeUnit.SECONDS)
                .callTimeout(2, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false)
                .build()
            for (host in CORE_PRECONNECT_HOSTS) {
                runCatching {
                    val request = Request.Builder()
                        .url(host)
                        .head()
                        .build()
                    probeClient.newCall(request).enqueue(object : Callback {
                        override fun onFailure(call: Call, e: IOException) = Unit
                        override fun onResponse(call: Call, response: Response) {
                            runCatching { response.close() }
                        }
                    })
                }
            }
        }
    }

    private fun buildBaseClient(): OkHttpClient = OkHttpClient.Builder()
        .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
        .connectionPool(connectionPool)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()
}
