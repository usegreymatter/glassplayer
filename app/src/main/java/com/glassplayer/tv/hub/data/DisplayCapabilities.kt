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
    val tierLabel: String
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
            tierLabel = "Compact"
        )
        maxHeapMb <= HIGH_HEAP_THRESHOLD_MB -> DeviceMemoryBudget(
            coilMemBytes = 48L * MIB,
            mpvDemuxerMiB = 192,
            tierLabel = "Standard"
        )
        else -> DeviceMemoryBudget(
            coilMemBytes = 64L * MIB,
            mpvDemuxerMiB = 320,
            tierLabel = "High"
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

    /**
     * Safe Android runtime helper that computes the active device's [DeviceMemoryBudget].
     */
    fun currentMemoryBudget(context: Context): DeviceMemoryBudget = try {
        val am = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val isLowRam = am?.isLowRamDevice == true
        val runtimeMaxMb = (Runtime.getRuntime().maxMemory() / MIB).toInt()
        val heapMb = if (runtimeMaxMb > 0) runtimeMaxMb else (am?.memoryClass ?: 256)
        computeMemoryBudget(maxHeapMb = heapMb, isLowRamDevice = isLowRam)
    } catch (_: Throwable) {
        computeMemoryBudget(maxHeapMb = 256, isLowRamDevice = false)
    }
}
