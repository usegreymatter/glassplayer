package com.glassplayer.tv.hub.data

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display

/**
 * Immutable snapshot of what the connected TV / audio route actually supports.
 * [known] is false when the display could not be read; every capability is then off so callers
 * degrade to the always-safe path (SDR, no Dolby Vision, PCM audio).
 */
data class TvProfile(
    val known: Boolean,
    val hdrTypes: Set<Int>,
    val refreshRatesHz: List<Float>,
    val currentRefreshHz: Float,
    val supportsAllm: Boolean,
    val brandPnpId: String?,
    val manufactureYear: Int?,
    val acceptedPassthroughFormats: Set<String>
) {
    /** Null when the display could not be read, so "unreadable" is never mistaken for "SDR only". */
    val knownHdrTypes: Set<Int>? get() = hdrTypes.takeIf { known }

    val supportsDolbyVision: Boolean get() = DisplayCapabilities.HDR_TYPE_DOLBY_VISION in hdrTypes
    val supportsHdr10: Boolean get() = DisplayCapabilities.HDR_TYPE_HDR10 in hdrTypes
    val supportsHdr10Plus: Boolean get() = DisplayCapabilities.HDR_TYPE_HDR10_PLUS in hdrTypes
    val supportsHlg: Boolean get() = DisplayCapabilities.HDR_TYPE_HLG in hdrTypes

    /** Exact label (HDR10-only TVs are never reported as HDR10+). */
    val hdrLabel: String get() = DisplayCapabilities.detectDisplayHdrLabel(hdrTypes.toIntArray())

    companion object {
        // Mirrors android.media.AudioFormat ENCODING_* so pure JVM tests need no Android runtime.
        const val ENCODING_AC3 = 5
        const val ENCODING_E_AC3 = 6
        const val ENCODING_DTS = 7
        const val ENCODING_DTS_HD = 8
        const val ENCODING_DOLBY_TRUEHD = 14
        const val ENCODING_DTS_HD_MA = 29 // API 34
        const val ENCODING_E_AC3_JOC = 18

        /** Sink key for E-AC-3 + JOC (Dolby Atmos). Not an mpv name: [mpvSpdifList] maps it to "eac3". */
        const val ATMOS_PASSTHROUGH_KEY = "eac3-joc"

        /** Canonical, stable order of mpv-valid passthrough format names (excludes [ATMOS_PASSTHROUGH_KEY]). */
        val PASSTHROUGH_ORDER: List<String> = listOf("ac3", "eac3", "dts", "dts-hd", "truehd")

        val UNKNOWN = TvProfile(
            known = false,
            hdrTypes = emptySet(),
            refreshRatesHz = emptyList(),
            currentRefreshHz = 0f,
            supportsAllm = false,
            brandPnpId = null,
            manufactureYear = null,
            acceptedPassthroughFormats = emptySet()
        )

        fun hdrTypesFrom(raw: IntArray?): Set<Int> =
            raw?.filter { it in 1..4 }?.toSet().orEmpty()

        fun refreshRatesFrom(rates: List<Float>): List<Float> =
            rates.filter { it > 0f && it.isFinite() }
                .distinctBy { Math.round(it * 1000f) }
                .sorted()

        fun passthroughFormatsFrom(encodings: Collection<Int>): Set<String> {
            val names = encodings.flatMap {
                when (it) {
                    ENCODING_AC3 -> listOf("ac3")
                    ENCODING_E_AC3 -> listOf("eac3")
                    // A JOC (Atmos) sink also carries the E-AC-3 core; report both so Atmos is only claimed when real.
                    ENCODING_E_AC3_JOC -> listOf("eac3", ATMOS_PASSTHROUGH_KEY)
                    ENCODING_DTS -> listOf("dts")
                    ENCODING_DTS_HD, ENCODING_DTS_HD_MA -> listOf("dts-hd")
                    ENCODING_DOLBY_TRUEHD -> listOf("truehd")
                    else -> emptyList()
                }
            }.toSet()
            val out = LinkedHashSet<String>()
            for (key in PASSTHROUGH_ORDER) {
                if (key in names) out.add(key)
                if (key == "eac3" && ATMOS_PASSTHROUGH_KEY in names) out.add(ATMOS_PASSTHROUGH_KEY)
            }
            return out
        }

        /** Mirrors [DisplayCapabilities.resolveDolbyVisionSupport] for HDR10+. */
        fun resolveHdr10PlusSupport(userMode: HdrMode, profile: TvProfile): Boolean = when (userMode) {
            HdrMode.HDR10_PLUS -> true
            HdrMode.SDR -> false
            HdrMode.AUTO, HdrMode.DOLBY_VISION -> profile.supportsHdr10Plus
        }

        private const val TAG = "TvProfile"

        @Volatile
        private var cached: TvProfile? = null
        @Volatile
        private var listenerRegistered = false

        @Volatile
        private var generation = 0

        @Synchronized
        private fun invalidate() {
            generation++
            cached = null
        }

        /** Cached profile, re-read after any display or audio-route change. Never throws. */
        fun current(context: Context): TvProfile {
            cached?.let { return it }
            registerListenerOnce(context)
            val gen = generation
            val fresh = read(context)
            if (fresh.known) {
                synchronized(this) { if (gen == generation) cached = fresh }
            }
            return fresh
        }

        /** Passthrough formats read fresh from the live audio route (never cached). */
        fun readAcceptedPassthrough(context: Context): Set<String> =
            runCatching { readPassthrough(context.applicationContext) }.getOrDefault(emptySet())

        /**
         * Pure decision: API 33+ direct profiles are authoritative (empty stays empty);
         * the HDMI EDID/legacy scan is only used below API 33.
         */
        fun resolvePassthroughEncodings(
            sdkInt: Int,
            directProfileEncodings: Collection<Int>,
            legacyHdmiEncodings: () -> Collection<Int>
        ): Set<String> =
            if (sdkInt >= Build.VERSION_CODES.TIRAMISU) passthroughFormatsFrom(directProfileEncodings)
            else passthroughFormatsFrom(legacyHdmiEncodings())

        @Synchronized
        private fun registerListenerOnce(context: Context) {
            if (listenerRegistered) return
            runCatching {
                val dm = context.applicationContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
                    ?: return
                dm.registerDisplayListener(object : DisplayManager.DisplayListener {
                    override fun onDisplayAdded(displayId: Int) { invalidate() }
                    override fun onDisplayRemoved(displayId: Int) { invalidate() }
                    override fun onDisplayChanged(displayId: Int) { invalidate() }
                }, Handler(Looper.getMainLooper()))
                runCatching {
                    val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                    am?.registerAudioDeviceCallback(object : android.media.AudioDeviceCallback() {
                        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) { invalidate() }
                        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) { invalidate() }
                    }, Handler(Looper.getMainLooper()))
                }
                listenerRegistered = true
            }
        }

        /** Current display refresh rate, read fresh (cheap); 0f when unavailable. */
        fun currentRefreshHz(context: Context): Float = runCatching {
            val dm = context.applicationContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            dm?.getDisplay(Display.DEFAULT_DISPLAY)?.mode?.refreshRate ?: 0f
        }.getOrDefault(0f)

        /** Reads the live display + audio route. Never throws; returns [UNKNOWN] on failure. */
        fun read(context: Context): TvProfile = try {
            val app = context.applicationContext
            val dm = app.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            val display = dm?.getDisplay(Display.DEFAULT_DISPLAY) ?: dm?.displays?.firstOrNull()
            if (display == null) {
                UNKNOWN
            } else {
                val rawHdr: IntArray? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    display.mode?.supportedHdrTypes?.takeIf { it.isNotEmpty() }
                        ?: @Suppress("DEPRECATION") display.hdrCapabilities?.supportedHdrTypes
                } else {
                    @Suppress("DEPRECATION") display.hdrCapabilities?.supportedHdrTypes
                }
                val rates = display.supportedModes?.map { it.refreshRate }.orEmpty()
                val allm = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && display.isMinimalPostProcessingSupported
                var pnp: String? = null
                var year: Int? = null
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val info = display.deviceProductInfo
                    pnp = info?.manufacturerPnpId?.takeIf { it.isNotBlank() }
                    year = info?.manufactureYear?.takeIf { it > 0 }
                }
                val profile = TvProfile(
                    known = true,
                    hdrTypes = hdrTypesFrom(rawHdr),
                    refreshRatesHz = refreshRatesFrom(rates),
                    currentRefreshHz = display.mode?.refreshRate ?: 0f,
                    supportsAllm = allm,
                    brandPnpId = pnp,
                    manufactureYear = year,
                    acceptedPassthroughFormats = readPassthrough(app)
                )
                // Single place that reads the display's max mode; DeviceCaps republishes the ranking projection.
                val maxMode = display.supportedModes?.maxByOrNull { it.physicalWidth.toLong() * it.physicalHeight }
                runCatching { DeviceCaps.publish(DeviceCaps.from(profile, maxMode?.physicalWidth ?: 0, maxMode?.physicalHeight ?: 0, app)) }
                Log.i(TAG, "profile hdr=${profile.hdrTypes} hz=${profile.refreshRatesHz} " +
                    "cur=${profile.currentRefreshHz} passthrough=${profile.acceptedPassthroughFormats}")
                profile
            }
        } catch (_: Throwable) {
            UNKNOWN
        }

        private fun readPassthrough(context: Context): Set<String> = try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (am == null) {
                emptySet()
            } else {
                val direct: List<Int> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val attrs = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build()
                    am.getDirectProfilesForAttributes(attrs).map { it.format }
                } else emptyList()
                resolvePassthroughEncodings(Build.VERSION.SDK_INT, direct) {
                    am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                        .filter { isHdmi(it.type) }
                        .flatMap { it.encodings.toList() }
                }
            }
        } catch (_: Throwable) {
            emptySet()
        }

        private fun isHdmi(type: Int): Boolean =
            type == AudioDeviceInfo.TYPE_HDMI || type == AudioDeviceInfo.TYPE_HDMI_ARC ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && type == AudioDeviceInfo.TYPE_HDMI_EARC)
    }
}
