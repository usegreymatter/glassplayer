package com.glassplayer.tv

import android.media.MediaCodecList
import androidx.media3.common.MimeTypes

/** Device-side input for [DolbyVisionPolicy]: does any MediaCodec decoder handle a DV profile. */
internal object DolbyVisionCapability {

    /** Android DolbyVisionProfile* constants are `1 shl profile` for profiles 4..10. */
    internal fun profileMask(profile: Int): Int = if (profile in 1..30) 1 shl profile else 0

    /** Pure: true if any of [decoderProfileMasks] contains [profile]. */
    internal fun maskSupportsProfile(decoderProfileMasks: Collection<Int>, profile: Int): Boolean {
        val bit = profileMask(profile)
        return bit != 0 && decoderProfileMasks.any { it and bit != 0 }
    }

    private val dvProfileMasks: List<Int> by lazy {
        runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { !it.isEncoder && it.supportedTypes.any { t -> t.equals(MimeTypes.VIDEO_DOLBY_VISION, true) } }
                .flatMap { info ->
                    info.getCapabilitiesForType(MimeTypes.VIDEO_DOLBY_VISION).profileLevels.map { it.profile }
                }
        }.getOrDefault(emptyList())
    }

    fun decoderSupportsProfile(profile: Int): Boolean = maskSupportsProfile(dvProfileMasks, profile)

    fun anyDecoderSupportsDolbyVision(): Boolean = dvProfileMasks.isNotEmpty()
}
