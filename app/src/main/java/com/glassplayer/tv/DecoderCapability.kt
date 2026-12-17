package com.glassplayer.tv

import android.media.MediaCodecInfo.CodecProfileLevel
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil

/** The platform's answer to "can a decoder handle exactly this (mime, profile, level)". Fakeable. */
internal fun interface DecoderCapability {
    /** For non-DV mimes pass profile 0 / level 0: any decoder for the mime counts. */
    fun supports(mime: String, profile: Int, level: Int): Boolean
}

/** Android DolbyVisionProfile* constants are `1 shl profile`. */
internal fun dvProfileBit(profile: Int): Int = if (profile in 0..30) 1 shl profile else 0

/** Android DolbyVisionLevel* constants: codecs-string level N (1-based) is `1 shl (N - 1)`. */
internal fun dvLevelBit(level: Int): Int = if (level in 1..31) 1 shl (level - 1) else 0

/** Pure: does any (profileMask, levelMask) entry cover [profile] at [level] (entry level >= requested level). */
internal fun dvProfileLevelSupported(entries: Collection<Pair<Int, Int>>, profile: Int, level: Int): Boolean {
    val pBit = dvProfileBit(profile)
    val lBit = dvLevelBit(level)
    if (pBit == 0 || lBit == 0) return false
    return entries.any { (p, l) -> p and pBit != 0 && l >= lBit }
}

/** Production capability backed by Media3's decoder list (same source the renderer selects from). */
@OptIn(UnstableApi::class)
internal object MediaCodecDecoderCapability : DecoderCapability {
    private val dvEntries: List<Pair<Int, Int>> by lazy {
        runCatching {
            MediaCodecUtil.getDecoderInfos(MimeTypes.VIDEO_DOLBY_VISION, false, false)
                .flatMap { info -> info.capabilities?.profileLevels.orEmpty().map { it.toPair() } }
        }.getOrDefault(emptyList())
    }
    private val mimeCache = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    override fun supports(mime: String, profile: Int, level: Int): Boolean =
        if (mime == MimeTypes.VIDEO_DOLBY_VISION) dvProfileLevelSupported(dvEntries, profile, level)
        else mimeCache.getOrPut(mime) {
            runCatching { MediaCodecUtil.getDecoderInfos(mime, false, false).isNotEmpty() }.getOrDefault(false)
        }

    private fun CodecProfileLevel.toPair() = profile to level
}
