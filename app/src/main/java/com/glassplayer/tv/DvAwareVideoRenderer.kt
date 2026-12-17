package com.glassplayer.tv

import android.content.Context
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener

/**
 * Video renderer whose decoder lookup sees the whole [Format]. The mime-only [MediaCodecSelector]
 * cannot know the DV profile, so the choice is made here, per Format, at track-selection time via
 * [dvDecoderMimeFor] (DV -> DV decoders, HEVC -> HEVC decoders, NONE -> none, so the track is
 * unsupported and the engine's existing MPV fallback runs).
 */
@OptIn(UnstableApi::class)
internal class DvAwareVideoRenderer(
    builder: MediaCodecVideoRenderer.Builder,
    private val displayDv: () -> Boolean,
    private val decoderSupportsProfile: (Int) -> Boolean = DolbyVisionCapability::decoderSupportsProfile
) : MediaCodecVideoRenderer(builder) {

    override fun supportsFormat(mediaCodecSelector: MediaCodecSelector, format: Format): Int =
        super.supportsFormat(selectorFor(mediaCodecSelector, format), format)

    override fun getDecoderInfos(
        mediaCodecSelector: MediaCodecSelector,
        format: Format,
        requiresSecureDecoder: Boolean
    ): List<MediaCodecInfo> =
        super.getDecoderInfos(selectorFor(mediaCodecSelector, format), format, requiresSecureDecoder)

    private fun selectorFor(base: MediaCodecSelector, format: Format): MediaCodecSelector {
        if (format.sampleMimeType != MimeTypes.VIDEO_DOLBY_VISION) return base
        val choice = dvDecoderMimeFor(format.codecs, displayDv(), decoderSupportsProfile)
        return MediaCodecSelector { mimeType, secure, tunneling ->
            if (mimeType != MimeTypes.VIDEO_DOLBY_VISION) {
                base.getDecoderInfos(mimeType, secure, tunneling)
            } else when (choice) {
                DvDecoderChoice.DV -> base.getDecoderInfos(mimeType, secure, tunneling)
                DvDecoderChoice.HEVC -> base.getDecoderInfos(MimeTypes.VIDEO_H265, secure, tunneling)
                DvDecoderChoice.NONE -> emptyList()
            }
        }
    }

    companion object {
        fun builder(
            context: Context,
            selector: MediaCodecSelector,
            allowedJoiningTimeMs: Long,
            enableDecoderFallback: Boolean,
            eventHandler: Handler?,
            eventListener: VideoRendererEventListener?,
            maxDroppedFrames: Int
        ): MediaCodecVideoRenderer.Builder = MediaCodecVideoRenderer.Builder(context)
            .setMediaCodecSelector(selector)
            .setAllowedJoiningTimeMs(allowedJoiningTimeMs)
            .setEnableDecoderFallback(enableDecoderFallback)
            .setEventHandler(eventHandler)
            .setEventListener(eventListener)
            .setMaxDroppedFramesToNotify(maxDroppedFrames)
    }
}
