package com.glassplayer.tv

import android.content.Context
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener

/** Receives the leading bytes of each queued video access unit (renderer thread). */
internal fun interface HevcSampleProbe {
    fun onSample(data: ByteArray, timeUs: Long)
}

/**
 * Video renderer whose decoder lookup sees the whole [Format]. The mime-only [MediaCodecSelector]
 * cannot know the DV profile, so the choice is made here, per Format, at track-selection time via
 * [DolbyVisionPolicy.route] (native DV -> DV decoders, base layer -> that base codec's decoders,
 * MPV -> none, so the track is unsupported and the engine's existing MPV fallback runs). Only the
 * routed mime is offered, so Media3's alternative-mime lookup cannot add duplicate decoders.
 */
@OptIn(UnstableApi::class)
internal class DvAwareVideoRenderer(
    builder: MediaCodecVideoRenderer.Builder,
    private val displayDv: () -> Boolean,
    private val decoders: DecoderCapability = MediaCodecDecoderCapability
) : MediaCodecVideoRenderer(builder) {

    /**
     * The ONE input-path hook for the HDR10+ frame-rate guard: while non-null, every queued access unit's leading
     * bytes (prefix NALs: SPS / SEI come before the slices) are handed over on the renderer thread. The engine
     * clears it once the scan is decided. Observation only: the buffer is never modified.
     */
    @Volatile var sampleProbe: HevcSampleProbe? = null

    /** Decoder-output colour evidence (KEY_COLOR_TRANSFER / KEY_HDR10_PLUS_INFO); called on the renderer thread. */
    @Volatile var outputEvidenceListener: ((ContentHdrEvidence) -> Unit)? = null

    override fun onQueueInputBuffer(buffer: DecoderInputBuffer) {
        super.onQueueInputBuffer(buffer)
        val probe = sampleProbe ?: return
        try {
            val data = buffer.data ?: return
            if (buffer.isEndOfStream || !data.hasRemaining()) return
            val view = data.duplicate()
            val bytes = ByteArray(minOf(view.remaining(), PROBE_BYTES))
            view.get(bytes)
            probe.onSample(bytes, buffer.timeUs)
        } catch (e: Exception) {
            sampleProbe = null // a broken probe must never disturb playback; the engine's timeout resolves to UNKNOWN
        }
    }

    override fun onOutputFormatChanged(format: Format, mediaFormat: MediaFormat?) {
        super.onOutputFormatChanged(format, mediaFormat)
        val listener = outputEvidenceListener ?: return
        if (mediaFormat == null) return
        try {
            val transfer = if (mediaFormat.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) mediaFormat.getInteger(MediaFormat.KEY_COLOR_TRANSFER) else null
            val hdr10Plus = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && mediaFormat.containsKey(MediaFormat.KEY_HDR10_PLUS_INFO)
            listener(evidenceFromDecoderOutput(transfer, hdr10Plus))
        } catch (e: Exception) {
            // unreadable output format: no extra evidence
        }
    }

    override fun supportsFormat(mediaCodecSelector: MediaCodecSelector, format: Format): Int =
        super.supportsFormat(selectorFor(mediaCodecSelector, format), format)

    override fun getDecoderInfos(
        mediaCodecSelector: MediaCodecSelector,
        format: Format,
        requiresSecureDecoder: Boolean
    ): List<MediaCodecInfo> =
        super.getDecoderInfos(selectorFor(mediaCodecSelector, format), format, requiresSecureDecoder)

    private fun selectorFor(base: MediaCodecSelector, format: Format): MediaCodecSelector {
        // Idempotent: supportsFormat may reach getDecoderInfos with an already-routed selector.
        if (format.sampleMimeType != MimeTypes.VIDEO_DOLBY_VISION || base is RoutedSelector) return base
        return RoutedSelector(base, DolbyVisionPolicy.route(format.codecs, displayDv(), decoders).decoderMime)
    }

    private class RoutedSelector(
        private val base: MediaCodecSelector,
        private val routedMime: String?
    ) : MediaCodecSelector {
        override fun getDecoderInfos(mimeType: String, requiresSecureDecoder: Boolean, requiresTunnelingDecoder: Boolean): List<MediaCodecInfo> =
            if (mimeType == MimeTypes.VIDEO_DOLBY_VISION && routedMime != null) {
                base.getDecoderInfos(routedMime, requiresSecureDecoder, requiresTunnelingDecoder)
            } else emptyList()
    }

    companion object {
        /** Prefix NALs (SPS/VPS/PPS/SEI) sit at the start of the access unit; this is plenty and keeps the copy cheap. */
        private const val PROBE_BYTES = 16 * 1024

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
