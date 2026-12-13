package com.auramusic.tv.core.audio.processor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/**
 * Unit tests for [LowFreqBeatProcessor]'s DSP core ([LowFreqEnergyAnalyzer]): 60Hz–250Hz biquad
 * band-pass extraction, 1/4 frame sub-sampling, EMA smoothing and pause/reset behaviour.
 */
class LowFreqBeatProcessorTest {

    private val sampleRate = 44_100
    private val channels = 2

    /** Builds an interleaved 16-bit little-endian stereo PCM buffer holding a pure sine wave. */
    private fun pcm16Sine(freqHz: Double, frames: Int = 4096, amplitude: Double = 0.6): ByteBuffer {
        val buffer = ByteBuffer.allocate(frames * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val value = (sin(2.0 * PI * freqHz * i / sampleRate) * amplitude * Short.MAX_VALUE).toInt()
            val sample = value.coerceIn(-32768, 32767).toShort()
            buffer.putShort(sample)
            buffer.putShort(sample)
        }
        buffer.flip()
        return buffer
    }

    private fun feed(analyzer: LowFreqEnergyAnalyzer, freqHz: Double, iterations: Int = 24): Float {
        var energy = 0f
        repeat(iterations) {
            val buffer = pcm16Sine(freqHz)
            energy = analyzer.processPcm16(buffer, 0, buffer.limit(), channels)
        }
        return energy
    }

    @Test
    fun `not configured analyzer stays silent`() {
        val analyzer = LowFreqEnergyAnalyzer()
        val buffer = pcm16Sine(100.0)
        assertEquals(0f, analyzer.processPcm16(buffer, 0, buffer.limit(), channels), 0.0001f)
        assertEquals(0f, analyzer.energy, 0.0001f)
    }

    @Test
    fun `in-band 100hz tone drives beat energy up`() {
        val analyzer = LowFreqEnergyAnalyzer()
        analyzer.configure(sampleRate)

        val energy = feed(analyzer, 100.0)

        assertTrue("expected in-band energy > 0.2 but was $energy", energy > 0.2f)
        assertTrue("energy must stay normalized in 0..1: $energy", energy in 0f..1f)
    }

    @Test
    fun `out-of-band 6khz tone is rejected by the low-pass band`() {
        val analyzer = LowFreqEnergyAnalyzer()
        analyzer.configure(sampleRate)

        val energy = feed(analyzer, 6000.0)

        assertTrue("expected out-of-band energy < 0.05 but was $energy", energy < 0.05f)
    }

    @Test
    fun `low frequency produces far more energy than high frequency`() {
        val lowAnalyzer = LowFreqEnergyAnalyzer().apply { configure(sampleRate) }
        val highAnalyzer = LowFreqEnergyAnalyzer().apply { configure(sampleRate) }

        val low = feed(lowAnalyzer, 120.0)
        val high = feed(highAnalyzer, 6000.0)

        assertTrue("low=$low high=$high", low > high * 4f)
    }

    @Test
    fun `ema smoothing limits a single frame step to the alpha bound`() {
        val analyzer = LowFreqEnergyAnalyzer(emaAlpha = 0.24f)
        analyzer.configure(sampleRate)

        val buffer = pcm16Sine(100.0)
        val first = analyzer.processPcm16(buffer, 0, buffer.limit(), channels)
        val second = analyzer.processPcm16(buffer, 0, buffer.limit(), channels)

        assertTrue("EMA must smooth upwards monotonically", second >= first)
        // One EMA step can never exceed alpha of the remaining distance to the normalized target (1.0).
        assertTrue("step ${second - first} exceeded alpha bound", (second - first) <= 0.24f + 0.001f)
    }

    @Test
    fun `reset clears filter history and energy`() {
        val analyzer = LowFreqEnergyAnalyzer()
        analyzer.configure(sampleRate)
        feed(analyzer, 100.0, iterations = 8)
        assertTrue(analyzer.energy > 0f)

        analyzer.reset()

        assertEquals(0f, analyzer.energy, 0.0001f)
        assertTrue(analyzer.isConfigured)
    }

    @Test
    fun `processor exposes silent energy stream by default`() {
        // BaseAudioProcessor is a plain JVM class: constructing the processor must not require an
        // Android audio session, and the initial beat energy published to the UI is zero.
        val processor = LowFreqBeatProcessor()
        assertEquals(0f, processor.beatEnergy.value, 0.0001f)

        processor.enabled = false
        assertEquals(0f, processor.beatEnergy.value, 0.0001f)
    }
}
