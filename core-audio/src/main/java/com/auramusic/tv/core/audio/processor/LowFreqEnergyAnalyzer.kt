package com.auramusic.tv.core.audio.processor

import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-JVM DSP core behind [LowFreqBeatProcessor]:
 * a biquad band-pass filter centred at [centerFreqHz] (~60Hz–250Hz, Q = 0.72) followed by an
 * exponential moving average (EMA) smoothing stage, exactly as specified in the 4K ambient
 * playback spec ("采集音频低频段 60Hz–250Hz 能量经 EMA 平滑滤波").
 *
 * Kept completely free of Android / Media3 types so it is directly unit-testable on the JVM.
 */
class LowFreqEnergyAnalyzer(
    private val emaAlpha: Float = 0.24f,
    private val centerFreqHz: Float = 135f,
    private val q: Float = 0.72f,
    private val normalizationGain: Float = 3.8f
) {
    private var b0 = 0f
    private var b1 = 0f
    private var b2 = 0f
    private var a1 = 0f
    private var a2 = 0f

    private var x1 = 0f
    private var x2 = 0f
    private var y1 = 0f
    private var y2 = 0f

    private var emaEnergy = 0f

    /** True once [configure] has produced valid biquad coefficients. */
    var isConfigured: Boolean = false
        private set

    /** Latest smoothed 0f..1f low-frequency energy. */
    val energy: Float
        get() = emaEnergy

    /** Computes the biquad band-pass coefficients for [sampleRateHz]. */
    fun configure(sampleRateHz: Int) {
        if (sampleRateHz <= 0) {
            isConfigured = false
            return
        }
        val omega = (2.0 * PI * centerFreqHz / sampleRateHz).toFloat()
        val sn = sin(omega)
        val cs = cos(omega)
        val alpha = sn / (2f * q)
        val a0 = 1f + alpha

        b0 = alpha / a0
        b1 = 0f
        b2 = -alpha / a0
        a1 = (-2f * cs) / a0
        a2 = (1f - alpha) / a0
        isConfigured = true
    }

    /** Clears filter history and the EMA state (used on pause / flush / reset). */
    fun reset() {
        x1 = 0f
        x2 = 0f
        y1 = 0f
        y2 = 0f
        emaEnergy = 0f
    }

    /**
     * Feeds interleaved 16-bit little-endian PCM residing in `input[startPos, limit)` and returns the
     * updated smoothed energy. Every 4th frame is sampled to keep CPU overhead negligible on
     * low-spec TV boxes (1/4 sub-sampling of the PCM tap).
     */
    fun processPcm16(input: ByteBuffer, startPos: Int, limit: Int, channels: Int): Float {
        if (!isConfigured) return emaEnergy
        val channelCount = channels.coerceAtLeast(1)
        val frameStep = channelCount * 2

        var sumSq = 0.0
        var count = 0
        var offset = startPos
        while (offset + 1 < limit) {
            val lo = input.get(offset).toInt() and 0xFF
            val hi = input.get(offset + 1).toInt()
            val sample = ((hi shl 8) or lo) / 32768f

            val filtered = b0 * sample + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1
            x1 = sample
            y2 = y1
            y1 = filtered

            sumSq += (filtered * filtered).toDouble()
            count++
            offset += frameStep * 4
        }

        if (count > 0) {
            val rms = sqrt(sumSq / count).toFloat()
            // Normalize typical lossless low-frequency RMS (~0.0..0.28) into 0f..1f
            val normalized = (rms * normalizationGain).coerceIn(0f, 1f)
            emaEnergy = emaAlpha * normalized + (1f - emaAlpha) * emaEnergy
        }
        return emaEnergy
    }
}
