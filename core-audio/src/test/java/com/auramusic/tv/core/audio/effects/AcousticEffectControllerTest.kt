package com.auramusic.tv.core.audio.effects

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/**
 * Unit tests for the pure ReplayGain math in [AcousticEffectController.Companion.replayGainToVolume].
 */
class AcousticEffectControllerTest {

    private val tol = 0.001f

    @Test
    fun `disabled replay gain is unity`() {
        assertEquals(1.0f, AcousticEffectController.replayGainToVolume(gainDb = -6f, enabled = false), tol)
    }

    @Test
    fun `missing replay gain value is unity`() {
        assertEquals(1.0f, AcousticEffectController.replayGainToVolume(gainDb = null, enabled = true), tol)
    }

    @Test
    fun `zero db is unity`() {
        assertEquals(1.0f, AcousticEffectController.replayGainToVolume(gainDb = 0f, enabled = true), tol)
    }

    @Test
    fun `negative db attenuates linearly in amplitude`() {
        val expected = 10.0.pow(-6.0 / 20.0).toFloat()
        assertEquals(expected, AcousticEffectController.replayGainToVolume(gainDb = -6f, enabled = true), tol)
    }

    @Test
    fun `positive db is clamped to unity gain`() {
        // +6dB would be 1.995x but the player volume multiplier never exceeds 1.0f.
        assertEquals(1.0f, AcousticEffectController.replayGainToVolume(gainDb = 6f, enabled = true), tol)
    }

    @Test
    fun `extreme attenuation is clamped to the floor`() {
        // -30dB is clamped to the -12dB contract -> 10^(-12/20) ≈ 0.2512
        val expected = 10.0.pow(-12.0 / 20.0).toFloat()
        assertEquals(expected, AcousticEffectController.replayGainToVolume(gainDb = -30f, enabled = true), tol)
    }

    @Test
    fun `extreme negative gain shares the same clamp as -12db`() {
        val expected = 10.0.pow(-12.0 / 20.0).toFloat()
        assertEquals(expected, AcousticEffectController.replayGainToVolume(gainDb = -80f, enabled = true), tol)
        assertTrue(AcousticEffectController.replayGainToVolume(gainDb = -80f, enabled = true) > 0f)
    }
}
