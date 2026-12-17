package com.glassplayer.tv.hub.data

import android.app.ActivityManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display

enum class HdrMode(val key: String, val label: String) {
    AUTO("auto", "Auto"),
    HDR10_PLUS("hdr10", "HDR10+"),
    DOLBY_VISION("dv", "Dolby Vision"),
    SDR("sdr", "SDR");

    companion object {
        fun fromKey(key: String?): HdrMode {
            val normalized = key?.trim()?.lowercase().orEmpty()
            if (normalized.isEmpty()) return AUTO
            return entries.firstOrNull {
                it.key.equals(normalized, ignoreCase = true) ||
                    it.name.equals(normalized, ignoreCase = true)
            } ?: when (normalized) {
                "hdr10+", "hdr10plus", "hdr" -> HDR10_PLUS
                "dolby_vision", "dolby vision", "dolbyvision" -> DOLBY_VISION
                else -> AUTO
            }
        }
    }
}

enum class CinemaClarity(val key: String, val label: String, val sharpenValue: Double) {
    OFF("off", "Off", 0.0),
    SUBTLE("subtle", "Subtle", 0.35),
    CRISP("crisp", "Crisp", 0.70);

    companion object {
        fun fromKey(key: String?): CinemaClarity {
            val normalized = key?.trim()?.lowercase().orEmpty()
            if (normalized.isEmpty()) return SUBTLE
            return entries.firstOrNull {
                it.key.equals(normalized, ignoreCase = true) ||
                    it.name.equals(normalized, ignoreCase = true)
            } ?: SUBTLE
        }
    }
}

data class DeviceMemoryBudget(
    val coilMemBytes: Long,
    val mpvDemuxerMiB: Int,
    val tierLabel: String,
    val media3BufferMiB: Int = 224,
    val isCompact: Boolean = false
)

/**
 * Pure, testable display capability & memory-tier policy with thin Android runtime adapters.
 * Keeps hardware probing decoupled from UI screens and playback engines (ICM separation).
 */
object DisplayCapabilities {

    // Mirrors android.view.Display.HdrCapabilities constants so pure JVM tests need no Android runtime.
    const val HDR_TYPE_DOLBY_VISION = 1
    const val HDR_TYPE_HDR10 = 2
    const val HDR_TYPE_HLG = 3
    const val HDR_TYPE_HDR10_PLUS = 4

    private const val MIB = 1024L * 1024L
    private const val LOW_HEAP_THRESHOLD_MB = 192
    private const val HIGH_HEAP_THRESHOLD_MB = 384
    private const val COMPACT_TOTAL_RAM_MB = 2_200L
    private const val STANDARD_TOTAL_RAM_MB = 3_400L
    private const val FOUR_GB_CLASS_TOTAL_RAM_MB = 4_608L

    /**
     * Classifies a display's supported HDR types (from [Display.HdrCapabilities.getSupportedHdrTypes])
     * into the highest supported [HdrMode].
     */
    fun detectHdrSupport(supportedHdrTypes: IntArray?): HdrMode {
        if (supportedHdrTypes == null || supportedHdrTypes.isEmpty()) return HdrMode.SDR
        var hasDolbyVision = false
        var hasHdr10OrHlg = false
        for (type in supportedHdrTypes) {
            when (type) {
                HDR_TYPE_DOLBY_VISION -> hasDolbyVision = true
                HDR_TYPE_HDR10_PLUS, HDR_TYPE_HDR10, HDR_TYPE_HLG -> hasHdr10OrHlg = true
            }
        }
        return when {
            hasDolbyVision -> HdrMode.DOLBY_VISION
            hasHdr10OrHlg -> HdrMode.HDR10_PLUS
            else -> HdrMode.SDR
        }
    }

    /** Exact human-readable HDR label distinguishing HDR10+ from HDR10/HLG-only displays. */
    fun detectDisplayHdrLabel(supportedHdrTypes: IntArray?): String {
        if (supportedHdrTypes == null || supportedHdrTypes.isEmpty()) return "SDR"
        val set = supportedHdrTypes.toSet()
        return when {
            HDR_TYPE_DOLBY_VISION in set -> "Dolby Vision"
            HDR_TYPE_HDR10_PLUS in set -> "HDR10+"
            HDR_TYPE_HDR10 in set -> "HDR10"
            HDR_TYPE_HLG in set -> "HLG"
            else -> "SDR"
        }
    }

    /**
     * Resolves whether Dolby Vision streams should be preferred given the user's [HdrMode] override
     * and the display's detected capability.
     */
    fun resolveDolbyVisionSupport(userMode: HdrMode, detected: HdrMode): Boolean = when (userMode) {
        HdrMode.DOLBY_VISION -> true
        HdrMode.HDR10_PLUS, HdrMode.SDR -> false
        HdrMode.AUTO -> detected == HdrMode.DOLBY_VISION
    }

    /**
     * Scales Coil image memory cache and libmpv demuxer cache to the device's heap & RAM class so
     * 2 GB TV sticks never OOM while 4 GB+ streamers and tablets keep full 4K remux headroom.
     */
    fun computeMemoryBudget(maxHeapMb: Int, isLowRamDevice: Boolean): DeviceMemoryBudget = when {
        isLowRamDevice || maxHeapMb <= LOW_HEAP_THRESHOLD_MB -> DeviceMemoryBudget(
            coilMemBytes = 24L * MIB,
            mpvDemuxerMiB = 96,
            tierLabel = "Compact",
            media3BufferMiB = 64,
            isCompact = true
        )
        maxHeapMb <= HIGH_HEAP_THRESHOLD_MB -> DeviceMemoryBudget(
            coilMemBytes = 48L * MIB,
            mpvDemuxerMiB = 192,
            tierLabel = "Standard",
            media3BufferMiB = 144
        )
        else -> DeviceMemoryBudget(
            coilMemBytes = 64L * MIB,
            mpvDemuxerMiB = 320,
            tierLabel = "High",
            media3BufferMiB = 224
        )
    }

    /**
     * Scales Coil, Media3, and libmpv memory budgets using physical device RAM ([ActivityManager.MemoryInfo.totalMem])
     * instead of `largeHeap`-inflated JVM heap so 2 GB Onn/Chromecast sticks stay strictly in the Compact tier.
     */
    fun computeMemoryBudgetFromTotalRam(totalRamMb: Long, isLowRamDevice: Boolean): DeviceMemoryBudget = when {
        isLowRamDevice || totalRamMb <= COMPACT_TOTAL_RAM_MB -> DeviceMemoryBudget(
            coilMemBytes = 24L * MIB,
            mpvDemuxerMiB = 96,
            tierLabel = "Compact",
            media3BufferMiB = 64,
            isCompact = true
        )
        totalRamMb <= STANDARD_TOTAL_RAM_MB -> DeviceMemoryBudget(
            coilMemBytes = 48L * MIB,
            mpvDemuxerMiB = 192,
            tierLabel = "Standard",
            media3BufferMiB = 144
        )
        else -> DeviceMemoryBudget(
            coilMemBytes = 64L * MIB,
            mpvDemuxerMiB = 320,
            tierLabel = "High",
            // Media3 buffers on the Java heap; 224 MiB on a 4 GB streamer invites GC hitches and lmkd
            media3BufferMiB = if (totalRamMb <= FOUR_GB_CLASS_TOTAL_RAM_MB) 160 else 224
        )
    }

    /**
     * Safe Android runtime helper that probes the default display's HDR capabilities.
     */
    fun detectCurrentDisplayHdr(context: Context): HdrMode = try {
        val dm = context.applicationContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val display = dm?.getDisplay(Display.DEFAULT_DISPLAY) ?: dm?.displays?.firstOrNull()
        val supportedTypes: IntArray? = if (display == null) {
            null
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            display.mode?.supportedHdrTypes?.takeIf { it.isNotEmpty() }
                ?: @Suppress("DEPRECATION") display.hdrCapabilities?.supportedHdrTypes
        } else {
            @Suppress("DEPRECATION") display.hdrCapabilities?.supportedHdrTypes
        }
        detectHdrSupport(supportedTypes)
    } catch (_: Throwable) {
        HdrMode.SDR
    }

    @Volatile
    private var cachedMemoryBudget: DeviceMemoryBudget? = null

    /**
     * Caches the first non-null result of [compute] for the process (double-checked, thread-safe).
     * A null result means the probe failed: nothing is cached, so the next call retries.
     */
    internal fun memoizedMemoryBudget(compute: () -> DeviceMemoryBudget?): DeviceMemoryBudget? =
        cachedMemoryBudget ?: synchronized(this) {
            cachedMemoryBudget ?: compute()?.also { cachedMemoryBudget = it }
        }

    internal fun resetMemoryBudgetCacheForTest() {
        synchronized(this) { cachedMemoryBudget = null }
    }

    /**
     * The active device's [DeviceMemoryBudget], computed once per process: total RAM and the low-RAM
     * flag cannot change while the app runs, and callers hit this per prefetch/focus (an IPC each time).
     */
    fun currentMemoryBudget(context: Context): DeviceMemoryBudget =
        memoizedMemoryBudget { computeCurrentMemoryBudget(context) } ?: fallbackMemoryBudget()

    /** Conservative 3 GB budget, returned (never cached) when the RAM probe is unavailable or throws. */
    private fun fallbackMemoryBudget(): DeviceMemoryBudget =
        computeMemoryBudgetFromTotalRam(totalRamMb = 3_072L, isLowRamDevice = false)

    /** Returns null when the probe fails so the fallback is not cached. */
    private fun computeCurrentMemoryBudget(context: Context): DeviceMemoryBudget? = try {
        val am = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val isLowRam = am?.isLowRamDevice == true
        val memInfo = ActivityManager.MemoryInfo()
        if (am != null) {
            am.getMemoryInfo(memInfo)
            val totalRamMb = memInfo.totalMem / MIB
            if (totalRamMb > 0L) {
                computeMemoryBudgetFromTotalRam(totalRamMb = totalRamMb, isLowRamDevice = isLowRam)
            } else {
                val runtimeMaxMb = (Runtime.getRuntime().maxMemory() / MIB).toInt()
                computeMemoryBudget(maxHeapMb = runtimeMaxMb.coerceAtLeast(128), isLowRamDevice = isLowRam)
            }
        } else {
            null
        }
    } catch (_: Throwable) {
        null
    }
}
