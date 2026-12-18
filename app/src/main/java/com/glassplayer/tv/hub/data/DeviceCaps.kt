package com.glassplayer.tv.hub.data

import android.content.Context
import android.view.View

/**
 * THE description of the device this app runs on. Ranking limits ([displayCaps]), Versions badges and scores, and
 * picture labels are derived from this and nothing else: no screen asks who made the TV.
 * Pure data; [read] is the only Android edge and reuses [TvProfile] so nothing is probed twice.
 */
data class DeviceCaps(
    /** Display max mode; 0 = unknown (treated as unlimited). */
    val maxWidth: Int = 0,
    val maxHeight: Int = 0,
    val refreshRatesHz: List<Float> = emptyList(),
    val hdrTypes: Set<Int> = emptySet(),
    val density: Float = 1f,
    val smallestWidthDp: Int = 0,
    val fontScale: Float = 1f,
    val isRtl: Boolean = false,
    val audioPassthrough: Set<String> = emptySet()
) {
    val supportsDolbyVision: Boolean get() = DisplayCapabilities.HDR_TYPE_DOLBY_VISION in hdrTypes
    val supportsHdr10Plus: Boolean get() = DisplayCapabilities.HDR_TYPE_HDR10_PLUS in hdrTypes

    /** The projection ranking and Versions use. */
    fun displayCaps(): DisplayCaps = DisplayCaps.from(hdrTypes, maxWidth, maxHeight)

    companion object {
        /** Nothing read yet: claims no format, so no "Best for this TV" badge can appear by accident. */
        val UNKNOWN = DeviceCaps()

        @Volatile
        var current: DeviceCaps = UNKNOWN
            private set

        /** Also republishes [DisplayCaps] so ranking can never disagree with the device description. */
        fun publish(caps: DeviceCaps) {
            current = caps
            DisplayCaps.publish(caps.displayCaps())
        }

        fun from(profile: TvProfile, maxWidth: Int, maxHeight: Int, context: Context): DeviceCaps {
            val res = context.resources
            val config = res.configuration
            return DeviceCaps(
                maxWidth = maxWidth,
                maxHeight = maxHeight,
                refreshRatesHz = profile.refreshRatesHz,
                hdrTypes = profile.hdrTypes,
                density = res.displayMetrics.density,
                smallestWidthDp = config.smallestScreenWidthDp,
                fontScale = config.fontScale,
                isRtl = config.layoutDirection == View.LAYOUT_DIRECTION_RTL,
                audioPassthrough = profile.acceptedPassthroughFormats
            )
        }

        /** Human-readable model for diagnostics only; never branch behavior on it. */
        fun deviceName(): String = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"

        /** Android edge: refreshes the display profile (which publishes) and returns the current description. */
        fun read(context: Context): DeviceCaps {
            runCatching { TvProfile.current(context) }
            return current
        }
    }
}
