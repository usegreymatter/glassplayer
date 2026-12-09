package com.glassplayer.tv

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.glassplayer.tv.hub.data.HubHttpClient
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okio.Path.Companion.toOkioPath
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Configures a bounded Coil 3 ImageLoader with shared HTTP/2 connection pooling so all TMDB CDN
 * artwork multiplexes over a single connection and never competes with Media3's 64 MiB buffer or
 * libmpv's 48 MiB demuxer cache on Android TV devices.
 */
class GlassPlayerApp : Application(), SingletonImageLoader.Factory {

    override fun onCreate() {
        super.onCreate()
        HubHttpClient.init(this)
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        // Derive from HubHttpClient so Coil shares the single global HTTP/2 ConnectionPool & Dispatcher
        val okHttp = HubHttpClient.newBuilder()
            .cache(null) // Coil manages its own 100 MiB disk cache
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()

        return ImageLoader.Builder(context)
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizeBytes(MEMORY_CACHE_BYTES)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(cacheDir, "coil_image_cache").toOkioPath())
                    .maxSizeBytes(DISK_CACHE_BYTES)
                    .build()
            }
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { okHttp }))
            }
            .build()
    }

    companion object {
        private const val MEMORY_CACHE_BYTES = 48L * 1024L * 1024L // 48 MiB
        private const val DISK_CACHE_BYTES = 100L * 1024L * 1024L  // 100 MiB
    }
}
