package com.glassplayer.tv

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tanh

/** Linked-channel compression preserves the stereo/surround image. */
class DialogueBoostAudioProcessor : BaseAudioProcessor() {
    @Volatile var enabled = false
    private var power = 0.0
    private var attack = 0.0
    private var release = 0.0

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat =
        if (enabled && inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) inputAudioFormat
        else AudioFormat.NOT_SET // Media3 omits inactive processors from the data path.

    override fun onFlush() {
        power = 0.0
        if (inputAudioFormat.sampleRate > 0) {
            attack = 1.0 - exp(-1.0 / (inputAudioFormat.sampleRate * 0.005))
            release = 1.0 - exp(-1.0 / (inputAudioFormat.sampleRate * 0.250))
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val output = replaceOutputBuffer(inputBuffer.remaining())
        if (!enabled) {
            output.put(inputBuffer)
        } else {
            val channels = inputAudioFormat.channelCount
            val frameBytes = channels * 2
            if (frameBytes > 0) {
                while (inputBuffer.remaining() >= frameBytes) {
                    var framePower = 0.0
                    for (channel in 0 until channels) {
                        val sample = inputBuffer.getShort(inputBuffer.position() + channel * 2) / 32768.0
                        framePower += sample * sample
                    }
                    val difference = framePower / channels - power
                    power += difference * (if (difference > 0) attack else release)
                    // Nearly +6 dB at quiet levels, falling smoothly as the RMS envelope rises.
                    val gain = 2.0 / (1.0 + 2.0 * sqrt(power))
                    repeat(channels) {
                        val level = inputBuffer.short / 32768.0 * gain
                        val limited = 0.98 * tanh(level / 0.98)
                        output.putShort((limited * 32768.0).roundToInt().toShort())
                    }
                }
            }
        }
        output.flip()
    }
}
