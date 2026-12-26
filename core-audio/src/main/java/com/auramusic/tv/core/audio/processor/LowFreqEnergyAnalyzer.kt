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
        // A band-pass centred above Nyquist (or with an invalid Q) produces an unstable filter:
        // coefficients blow up and the EMA energy becomes NaN. Treat such formats as unusable and
        // clear any previous energy instead of leaking stale/NaN values to the UI.
        val nyquist = sampleRateHz / 2.0
        val valid = sampleRateHz > 0 &&
            centerFreqHz.isFinite() && centerFreqHz > 0f && centerFreqHz < nyquist &&
            q.isFinite() && q > 0f
        if (!valid) {
            isConfigured = false
            reset()
            return
        }
        val omega = (2.0 * PI * centerFreqHz / sampleRateHz).toFloat()
        val sn = sin(omega)
        val cs = cos(omega)
        val alpha = sn / (2f * q)
        val a0 = 1f + alpha

        val nb0 = alpha / a0
        val nb2 = -alpha / a0
        val na1 = (-2f * cs) / a0
        val na2 = (1f - alpha) / a0
        if (!nb0.isFinite() || !nb2.isFinite() || !na1.isFinite() || !na2.isFinite() || a0 == 0f) {
            isConfigured = false
            reset()
            return
        }
        b0 = nb0
        b1 = 0f
        b2 = nb2
        a1 = na1
        a2 = na2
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
        // Defensive bounds: callers may pass a limit beyond the buffer or a negative start.
        // Also cap the channel count so `channels * 2 * 4` cannot overflow the byte offset.
        val safeLimit = limit.coerceIn(0, input.limit())
        val safeStart = startPos.coerceIn(0, safeLimit)
        val channelCount = channels.coerceIn(1, MAX_CHANNELS)
        val frameStep = channelCount * 2

        var sumSq = 0.0
        var count = 0
        var offset = safeStart
        while (offset + 1 < safeLimit) {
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

    private companion object {
        /** Far above any real AudioFormat channel layout, but keeps byte-offset arithmetic safe. */
        const val MAX_CHANNELS = 64
    }
}
