package com.anmusic.player.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class StereoConfig(val mono: Boolean, val balance: Float)

/** Keep a stable sink layout when a user changes balance/mono during playback. */
internal class PcmFrames(val channels: Int, private val encoding: Int) {
    private val bytes = when (encoding) {
        C.ENCODING_PCM_8BIT -> 1
        C.ENCODING_PCM_16BIT -> 2
        C.ENCODING_PCM_24BIT -> 3
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
        else -> error("Unsupported PCM encoding")
    }
    private val outputBytesPerSample = if (bytes <= 2) 2 else 4
    private val frameBytes = channels * bytes
    val outputChannels = maxOf(2, channels)
    private val carry = ByteBuffer.allocate(frameBytes).order(ByteOrder.nativeOrder())
    fun clear() { carry.clear() }
    fun outputBytes(inputBytes: Int) = ((carry.position() + inputBytes) / frameBytes) * outputChannels * outputBytesPerSample

    fun process(input: ByteBuffer, output: ByteBuffer, gain: Float, config: StereoConfig) {
        while (input.hasRemaining()) {
            if (carry.position() == 0 && input.remaining() >= frameBytes) {
                frame(input, output, gain, config)
            } else {
                while (input.hasRemaining() && carry.hasRemaining()) carry.put(input.get())
                if (!carry.hasRemaining()) {
                    carry.flip()
                    frame(carry, output, gain, config)
                    carry.clear()
                }
            }
        }
    }

    private fun sample(input: ByteBuffer, offset: Int): Float = when (encoding) {
        C.ENCODING_PCM_8BIT -> ((input.get(offset).toInt() and 0xff) - 128) / 128f
        C.ENCODING_PCM_16BIT -> input.getShort(offset) / 32768f
        C.ENCODING_PCM_24BIT -> {
            val low = input.get(offset).toInt() and 0xff
            val mid = input.get(offset + 1).toInt() and 0xff
            val high = input.get(offset + 2).toInt() // Signed high byte extends the sign.
            ((high shl 16) or (mid shl 8) or low) / 8388608f
        }
        C.ENCODING_PCM_32BIT -> input.getInt(offset) / 2147483648f
        else -> input.getFloat(offset)
    }

    private fun frame(input: ByteBuffer, output: ByteBuffer, gain: Float, config: StereoConfig) {
        val start = input.position()
        if ((encoding == C.ENCODING_PCM_16BIT || encoding == C.ENCODING_PCM_FLOAT) &&
            gain == 1f && !config.mono && config.balance == 0f && channels == outputChannels
        ) {
            for (i in 0 until frameBytes) output.put(input.get())
            return
        }
        var mono = 0f
        if (config.mono) {
            // Equal-amplitude average avoids clipping even for fully correlated channels.
            for (i in 0 until channels) mono += sample(input, start + i * bytes)
            mono /= channels
        }
        for (i in 0 until outputChannels) {
            val value = if (config.mono) mono else sample(input, start + minOf(i, channels - 1) * bytes)
            val scale = when (i) {
                0 -> 1f - config.balance.coerceAtLeast(0f)
                1 -> 1f + config.balance.coerceAtMost(0f)
                else -> 1f
            }
            val scaled = value * scale
            val out = if (gain == 1f) scaled else MixerMath.applyGainWithSoftLimit(scaled, gain)
            if (outputBytesPerSample == 4) output.putFloat(out) else output.putShort((out * 32768f).toInt().coerceIn(-32768, 32767).toShort())
        }
        input.position(start + frameBytes)
    }
}

@UnstableApi
class GainAudioProcessor : BaseAudioProcessor() {
    @Volatile private var gain = 1f
    @Volatile private var stereo = StereoConfig(false, 0f)
    private var frames: PcmFrames? = null
    fun setGain(newGain: Float) { gain = newGain.coerceIn(0f, 2f) }
    fun getGain(): Float = gain
    fun setStereoConfig(mono: Boolean, stereoBalance: Float) {
        stereo = StereoConfig(mono, stereoBalance.coerceIn(-1f, 1f))
    }
    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        val encoding = when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_8BIT, C.ENCODING_PCM_16BIT -> C.ENCODING_PCM_16BIT
            C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> C.ENCODING_PCM_FLOAT
            else -> throw UnhandledAudioFormatException(inputAudioFormat)
        }
        return AudioFormat(inputAudioFormat.sampleRate, maxOf(2, inputAudioFormat.channelCount), encoding)
    }
    override fun onFlush(streamMetadata: StreamMetadata) {
        frames = if (inputAudioFormat.channelCount > 0) PcmFrames(inputAudioFormat.channelCount, inputAudioFormat.encoding) else null
    }
    override fun onReset() { frames = null }
    override fun onQueueEndOfStream() { frames?.clear() }
    override fun queueInput(inputBuffer: ByteBuffer) {
        val processor = checkNotNull(frames)
        val out = replaceOutputBuffer(processor.outputBytes(inputBuffer.remaining()))
        processor.process(inputBuffer, out, gain, stereo)
        out.flip()
    }
}
