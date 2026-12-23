package com.glassplayer.tv

import android.app.Application
import android.os.Build
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.glassplayer.tv.hub.data.DeviceCaps
import com.glassplayer.tv.hub.data.DisplayCapabilities
import com.glassplayer.tv.hub.data.FlightRecorder
import com.glassplayer.tv.hub.data.HubHttpClient
import okhttp3.Protocol
import okio.Path.Companion.toOkioPath
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Configures a bounded Coil 3 ImageLoader with shared HTTP/2 connection pooling so all TMDB CDN
 * artwork multiplexes over a single connection and scales its memory cache to the device's RAM
 * tier via [DisplayCapabilities.currentMemoryBudget].
 */
class GlassPlayerApp : Application(), SingletonImageLoader.Factory {

    override fun onCreate() {
        super.onCreate()
        val versionName = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
        }.getOrDefault("")
        val memoryBudget = DisplayCapabilities.currentMemoryBudget(this)
        val deviceSummary = "${DeviceCaps.deviceName()} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT}, tier=${memoryBudget.tierLabel})"
        FlightRecorder.init(
            file = File(filesDir, "flight_recorder.log"),
            appVersion = versionName.ifBlank { "unknown" },
            deviceSummary = deviceSummary,
            loadInBackground = true
        )
        FlightRecorder.system("app_start", "version=$versionName tier=${memoryBudget.tierLabel}")

        HubHttpClient.init(this)
        Thread(
            { HubHttpClient.preconnectCoreHosts() },
            "glassplayer-preconnect"
        ).apply {
            isDaemon = true
            start()
        }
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

        val memoryBudget = DisplayCapabilities.currentMemoryBudget(this)

        return ImageLoader.Builder(context)
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizeBytes(memoryBudget.coilMemBytes)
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
        private const val DISK_CACHE_BYTES = 100L * 1024L * 1024L  // 100 MiB
    }
}
