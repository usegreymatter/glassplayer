package com.glassplayer.tv

import android.media.MediaCodecList
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector

/**
 * Device-side inputs for [DolbyVisionPolicy]: does any MediaCodec decoder handle a DV profile, and
 * a [MediaCodecSelector] that maps video/dolby-vision -> video/hevc when DV cannot be played
 * natively (display or decoder lacks DV), so P7/P8.x tracks decode their HEVC base layer (HDR10,
 * or HLG for P8.4) in Media3 instead of failing.
 */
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

    @OptIn(UnstableApi::class)
    fun codecSelector(
        displayDv: () -> Boolean,
        anyDecoderDv: () -> Boolean = ::anyDecoderSupportsDolbyVision,
        decoderSupports: (Int) -> Boolean = ::decoderSupportsProfile,
        profileHint: () -> Int? = { null },
        onChoice: (DvDecoderChoice) -> Unit = {}
    ): MediaCodecSelector = MediaCodecSelector { mimeType, secure, tunneling ->
        if (mimeType != MimeTypes.VIDEO_DOLBY_VISION) {
            MediaCodecSelector.DEFAULT.getDecoderInfos(mimeType, secure, tunneling)
        } else {
            val choice = DolbyVisionSelectorPolicy.choose(profileHint(), displayDv(), decoderSupports, anyDecoderDv())
            onChoice(choice)
            when (choice) {
                DvDecoderChoice.DV -> MediaCodecSelector.DEFAULT.getDecoderInfos(mimeType, secure, tunneling)
                DvDecoderChoice.HEVC -> MediaCodecSelector.DEFAULT.getDecoderInfos(MimeTypes.VIDEO_H265, secure, tunneling)
                DvDecoderChoice.NONE -> emptyList()
            }
        }
    }
}
