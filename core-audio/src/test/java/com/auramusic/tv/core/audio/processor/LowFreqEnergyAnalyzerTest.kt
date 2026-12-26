package com.auramusic.tv.core.audio.processor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/**
 * Boundary tests for [LowFreqEnergyAnalyzer] complementing [LowFreqBeatProcessorTest]:
 * invalid sample rates / Q values, buffer bounds, channel arithmetic and stale-state clearing.
 */
class LowFreqEnergyAnalyzerTest {

    private val sampleRate = 44_100

    private fun pcm16Sine(
        freqHz: Double,
        frames: Int = 4096,
        channels: Int = 2,
        amplitude: Double = 0.6
    ): ByteBuffer {
        val buffer = ByteBuffer.allocate(frames * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val value = (sin(2.0 * PI * freqHz * i / sampleRate) * amplitude * Short.MAX_VALUE)
                .toInt().coerceIn(-32768, 32767).toShort()
            repeat(channels) { buffer.putShort(value) }
        }
        buffer.flip()
        return buffer
    }

    private fun feed(analyzer: LowFreqEnergyAnalyzer, freqHz: Double = 100.0, iterations: Int = 16): Float {
        var energy = 0f
        repeat(iterations) {
            val buffer = pcm16Sine(freqHz)
            energy = analyzer.processPcm16(buffer, 0, buffer.limit(), 2)
        }
        return energy
    }

    @Test
    fun `configure rejects non positive and above Nyquist sample rates`() {
        listOf(0, -1, -44_100, 1, 100, 250, 270).forEach { rate ->
            val analyzer = LowFreqEnergyAnalyzer()
            analyzer.configure(rate)
            assertFalse("rate=$rate should not configure", analyzer.isConfigured)
            assertEquals("rate=$rate energy", 0f, analyzer.energy, 0f)
            val buffer = pcm16Sine(100.0)
            assertEquals("rate=$rate process", 0f, analyzer.processPcm16(buffer, 0, buffer.limit(), 2), 0f)
        }

        // 271 Hz is the first integer sample rate whose Nyquist is strictly above 135 Hz.
        val justValid = LowFreqEnergyAnalyzer()
        justValid.configure(271)
        assertTrue(justValid.isConfigured)
        assertFalse(feed(justValid, freqHz = 100.0).isNaN())
        assertTrue(feed(justValid, freqHz = 100.0) in 0f..1f)
    }

    @Test
    fun `configure rejects invalid Q and center frequency without producing NaN`() {
        val invalid = listOf(
            LowFreqEnergyAnalyzer(q = 0f),
            LowFreqEnergyAnalyzer(q = -1f),
            LowFreqEnergyAnalyzer(q = Float.NaN),
            LowFreqEnergyAnalyzer(q = Float.POSITIVE_INFINITY),
            LowFreqEnergyAnalyzer(centerFreqHz = 0f),
            LowFreqEnergyAnalyzer(centerFreqHz = -135f),
            LowFreqEnergyAnalyzer(centerFreqHz = Float.NaN),
            LowFreqEnergyAnalyzer(centerFreqHz = 22_050f)
        )

        invalid.forEachIndexed { index, analyzer ->
            analyzer.configure(sampleRate)
            assertFalse("analyzer #$index should not configure", analyzer.isConfigured)
            val energy = feed(analyzer)
            assertFalse("analyzer #$index produced NaN", energy.isNaN())
            assertEquals("analyzer #$index energy", 0f, energy, 0f)
        }
    }

    @Test
    fun `invalid configure clears previous energy and filter history`() {
        val analyzer = LowFreqEnergyAnalyzer()
        analyzer.configure(sampleRate)
        val hot = feed(analyzer)
        assertTrue("expected hot energy but was $hot", hot > 0.2f)

        analyzer.configure(0)

        assertFalse(analyzer.isConfigured)
        assertEquals(0f, analyzer.energy, 0f)
        val buffer = pcm16Sine(100.0)
        assertEquals(0f, analyzer.processPcm16(buffer, 0, buffer.limit(), 2), 0f)

        // Reconfiguring after the invalid call must not resurrect old filter history.
        analyzer.configure(sampleRate)
        assertTrue(analyzer.isConfigured)
        val silence = ByteBuffer.allocate(4096 * 2 * 2).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0f, analyzer.processPcm16(silence, 0, silence.limit(), 2), 0f)
    }

    @Test
    fun `processPcm16 clamps limits beyond the buffer and negative starts`() {
        val buffer = pcm16Sine(100.0)

        val exact = LowFreqEnergyAnalyzer().apply { configure(sampleRate) }
        val expected = exact.processPcm16(buffer, 0, buffer.limit(), 2)

        val oversized = LowFreqEnergyAnalyzer().apply { configure(sampleRate) }
        val actual = oversized.processPcm16(buffer, 0, buffer.limit() + 100_000, 2)
        assertEquals(expected, actual, 0f)

        val negativeStart = LowFreqEnergyAnalyzer().apply { configure(sampleRate) }
        assertEquals(expected, negativeStart.processPcm16(buffer, -100, buffer.limit(), 2), 0f)

        val beyondEnd = LowFreqEnergyAnalyzer().apply { configure(sampleRate) }
        assertEquals(0f, beyondEnd.processPcm16(buffer, buffer.limit() + 10, buffer.limit(), 2), 0f)

        val zeroLimit = LowFreqEnergyAnalyzer().apply { configure(sampleRate) }
        assertEquals(0f, zeroLimit.processPcm16(buffer, 0, 0, 2), 0f)
        assertEquals(0f, zeroLimit.processPcm16(buffer, 0, -5, 2), 0f)
    }

    @Test
    fun `processPcm16 does not advance the buffer position`() {
        val buffer = pcm16Sine(100.0)
        buffer.position(4)
        val analyzer = LowFreqEnergyAnalyzer().apply { configure(sampleRate) }

        val energy = analyzer.processPcm16(buffer, buffer.position(), buffer.limit(), 2)

        assertTrue(energy in 0f..1f)
        assertEquals(4, buffer.position())
    }

    @Test
    fun `processPcm16 handles zero negative and overflowing channel counts`() {
        val buffer = pcm16Sine(100.0)

        val mono = LowFreqEnergyAnalyzer().apply { configure(sampleRate) }
        val monoEnergy = mono.processPcm16(buffer, 0, buffer.limit(), 1)

        listOf(0, -1, -100).forEach { channels ->
            val analyzer = LowFreqEnergyAnalyzer().apply { configure(sampleRate) }
            assertEquals(
                "channels=$channels should behave as mono",
                monoEnergy,
                analyzer.processPcm16(buffer, 0, buffer.limit(), channels),
                0f
            )
        }

        val huge = LowFreqEnergyAnalyzer().apply { configure(sampleRate) }
        val hugeEnergy = huge.processPcm16(buffer, 0, buffer.limit(), Int.MAX_VALUE)
        assertFalse(hugeEnergy.isNaN())
        assertTrue(hugeEnergy in 0f..1f)
    }

    @Test
    fun `not configured analyzer ignores buffers with invalid bounds`() {
        val analyzer = LowFreqEnergyAnalyzer()
        val buffer = ByteBuffer.allocate(4)

        assertEquals(0f, analyzer.processPcm16(buffer, -10, Int.MAX_VALUE, Int.MAX_VALUE), 0f)
        assertEquals(0f, analyzer.energy, 0f)
    }

    @Test
    fun `configure can be called repeatedly with valid rates`() {
        val analyzer = LowFreqEnergyAnalyzer()
        analyzer.configure(44_100)
        assertTrue(analyzer.isConfigured)
        analyzer.configure(96_000)
        assertTrue(analyzer.isConfigured)
        analyzer.configure(8_000)
        assertTrue(analyzer.isConfigured)
        val energy = feed(analyzer)
        assertTrue(energy in 0f..1f)
        assertFalse(energy.isNaN())
    }
}
