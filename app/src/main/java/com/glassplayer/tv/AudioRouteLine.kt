package com.glassplayer.tv

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager

/** Pure helpers for the honest "Source -> Output" line and sink-driven channel layout. */
object AudioRouteLine {

    private const val LRI = "\u2066"
    private const val PDI = "\u2069"

    /** Canonical codec/set-key spelling: lowercase, '_' -> '-', "true-hd" -> "truehd". */
    fun normalize(name: String): String =
        name.lowercase().replace("_", "-").replace("true-hd", "truehd")

    private fun isAtmos(codec: String, title: String): Boolean {
        val c = normalize(codec)
        return c.contains("joc") || c.contains("atmos") || title.contains("atmos", ignoreCase = true)
    }

    /** Candidate passthrough-set keys for a track; empty = not bitstreamable by the resolver. */
    fun passthroughKeys(codec: String, title: String = ""): List<String> {
        val c = normalize(codec)
        return when {
            c.contains("truehd") || c.contains("true-hd") || c.contains("mlp") -> listOf("truehd")
            c.contains("eac3") || c.contains("e-ac-3") ->
                if (isAtmos(codec, title)) listOf("eac3-joc", "eac3") else listOf("eac3")
            c.contains("ac3") || c.contains("ac-3") -> listOf("ac3")
            c.contains("dts-hd") || c.contains("dtshd") || c.contains("dts-ma") -> listOf("dts-hd")
            c.contains("dts") -> listOf("dts")
            else -> emptyList()
        }
    }

    fun channelLabel(channels: Int, words: AudioWords = AudioWords()): String = when {
        channels <= 0 -> ""
        channels == 1 -> words.channelMono
        channels == 2 -> words.channelStereo
        channels == 6 -> "5.1"
        channels == 8 -> "7.1"
        else -> "${channels}ch"
    }

    private fun formatName(codec: String, title: String, words: AudioWords): String {
        val c = normalize(codec)
        val atmos = isAtmos(codec, title)
        return when {
            c.contains("truehd") || c.contains("true-hd") -> if (atmos) "Atmos (TrueHD)" else "TrueHD"
            c.contains("eac3") || c.contains("e-ac-3") -> if (atmos) "Atmos" else "Dolby Digital Plus"
            c.contains("ac3") || c.contains("ac-3") -> "Dolby Digital"
            c.contains("dts-hd") || c.contains("dtshd") || c.contains("dts-ma") -> "DTS-HD"
            c.contains("dts") -> "DTS"
            c.contains("aac") || c.contains("mp4a") -> "AAC"
            c.contains("opus") -> "Opus"
            c.contains("flac") -> "FLAC"
            codec.isBlank() -> words.genericAudio
            else -> codec.uppercase()
        }
    }

    fun sourceLabel(codec: String, channels: Int, title: String = "", words: AudioWords = AudioWords()): String =
        listOf(formatName(codec, title, words), channelLabel(channels, words)).filter { it.isNotEmpty() }.joinToString(" ")

    private fun bitstreamName(codec: String, title: String, passthrough: Set<String>, words: AudioWords): String {
        val c = normalize(codec)
        val eac3 = c.contains("eac3") || c.contains("e-ac-3")
        return when {
            // Atmos is only claimed when the sink accepts JOC; an E-AC-3-only sink gets the DD+ core.
            isAtmos(codec, title) && c.contains("truehd") -> "Dolby Atmos"
            isAtmos(codec, title) && "eac3-joc" in passthrough -> "Dolby Atmos"
            isAtmos(codec, title) && !c.contains("truehd") && "eac3" in passthrough -> "Dolby Digital Plus"
            c.contains("truehd") -> "Dolby TrueHD"
            eac3 -> "Dolby Digital Plus"
            c.contains("ac3") || c.contains("ac-3") -> "Dolby Digital"
            else -> formatName(codec, title, words)
        }
    }

    /**
     * [sinkMaxChannels] 0 = unknown. [passthrough] is the PassthroughResolver result (empty = PCM).
     * Bitstream only when the set holds this track's format; otherwise PCM at min(source, sink) channels.
     */
    fun format(
        codec: String,
        channels: Int,
        title: String,
        outputClass: AudioOutputClass,
        passthrough: Set<String>,
        sinkMaxChannels: Int,
        words: AudioWords = AudioWords()
    ): String {
        val set = passthrough.map { normalize(it) }.toSet()
        val source = sourceLabel(codec, channels, title, words)
        val bitstream = passthroughKeys(codec, title).any { it in set }
        val output = if (bitstream) {
            String.format(words.routeBitstream, outputName(outputClass, bitstream = true, words = words), bitstreamName(codec, title, set, words))
        } else {
            val out = when {
                sinkMaxChannels > 0 && channels > 0 -> minOf(channels, sinkMaxChannels)
                sinkMaxChannels > 0 -> sinkMaxChannels
                else -> channels
            }
            val label = channelLabel(out, words)
            val detail = when {
                label.isEmpty() -> "PCM"
                out == 1 || out == 2 -> label
                else -> "$LRI$label PCM$PDI" // isolated, or RTL text shows "PCM 5.1"
            }
            "${outputName(outputClass, bitstream = false, words = words)} ($detail)"
        }
        return String.format(words.routeLine, source, output)
    }

    private fun outputName(cls: AudioOutputClass, bitstream: Boolean, words: AudioWords): String = when (cls) {
        AudioOutputClass.TV_SPEAKERS -> if (bitstream) words.routeTv else words.routeTvSpeakers
        AudioOutputClass.SOUNDBAR_ARC -> words.routeSoundbar
        AudioOutputClass.RECEIVER_EARC -> words.routeReceiver
        AudioOutputClass.BLUETOOTH -> words.bluetooth
        AudioOutputClass.USB -> words.routeUsb
        AudioOutputClass.WIRED_HEADPHONES -> words.headphones
        AudioOutputClass.UNKNOWN -> words.routeUnknown
    }

    /** Max PCM channels a sink reports: highest of channelCounts and bit-counts of channelMasks. 0 = unknown. */
    fun sinkMaxChannels(channelCounts: IntArray, channelMasks: IntArray): Int =
        maxOf(
            channelCounts.maxOrNull() ?: 0,
            channelMasks.maxOfOrNull { Integer.bitCount(it) } ?: 0
        )

    /** mpv `audio-channels` value following the sink; unknown (0) keeps "auto". */
    fun mpvAudioChannels(sinkMaxChannels: Int): String = when {
        sinkMaxChannels <= 0 -> "auto"
        sinkMaxChannels == 1 -> "mono"
        sinkMaxChannels < 6 -> "stereo"
        sinkMaxChannels < 8 -> "5.1"
        else -> "7.1"
    }

    // ---- Android readers (thin; logic above is pure) ----

    private fun outputs(context: Context): List<AudioDeviceInfo> = runCatching {
        (context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager)
            ?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.toList()
    }.getOrNull().orEmpty()

    fun currentClass(context: Context): AudioOutputClass =
        AudioOutputClass.classify(outputs(context).map { it.type }, cecPresent = false)

    /** Max channels of the device(s) that make up the active route; 0 = unknown. */
    fun currentSinkMaxChannels(context: Context): Int {
        val devices = outputs(context)
        val active = AudioOutputClass.classify(devices.map { it.type }, cecPresent = false)
        return devices
            .filter { AudioOutputClass.classify(listOf(it.type), cecPresent = false) == active }
            .maxOfOrNull { sinkMaxChannels(it.channelCounts, it.channelMasks) } ?: 0
    }
}
