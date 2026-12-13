package com.auramusic.tv.core.audio.processor

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer

/**
 * Media3 AudioProcessor that taps PCM samples in-pipeline (no RECORD_AUDIO permission required),
 * extracts 60Hz–250Hz low-frequency energy via a lightweight biquad bandpass filter,
 * and smooths it with an EMA filter for the Now Playing breathing glow halo.
 *
 * The DSP itself lives in [LowFreqEnergyAnalyzer] (pure JVM) so it can be unit-tested without
 * an Android audio session.
 */
@UnstableApi
class LowFreqBeatProcessor : BaseAudioProcessor() {

    private val _beatEnergy = MutableStateFlow(0f)
    val beatEnergy: StateFlow<Float> = _beatEnergy.asStateFlow()

    private val analyzer = LowFreqEnergyAnalyzer()

    @Volatile
    var enabled: Boolean = true
        set(value) {
            field = value
            if (!value) {
                analyzer.reset()
                _beatEnergy.value = 0f
            }
        }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            analyzer.reset()
            return AudioProcessor.AudioFormat.NOT_SET
        }
        analyzer.configure(sampleRateHz = inputAudioFormat.sampleRate)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val outputBuffer = replaceOutputBuffer(remaining)
        val startPos = inputBuffer.position()

        if (enabled && inputAudioFormat.channelCount > 0) {
            // Analyzer performs the 1/4 frame subsampling internally; audio bytes stay untouched.
            val energy = analyzer.processPcm16(
                input = inputBuffer,
                startPos = startPos,
                limit = inputBuffer.limit(),
                channels = inputAudioFormat.channelCount
            )
            _beatEnergy.value = energy
        }

        // Pass audio through completely untouched
        outputBuffer.put(inputBuffer)
        outputBuffer.flip()
    }

    override fun onFlush() {
        analyzer.reset()
        _beatEnergy.value = 0f
    }

    override fun onReset() {
        onFlush()
    }
}
