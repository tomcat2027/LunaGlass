package com.auramusic.tv.core.audio.effects

import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.os.Build
import android.util.Log
import com.auramusic.tv.core.audio.model.AcousticPreset
import kotlin.math.pow

/**
 * Manages the 6 living-room acoustic presets (using Equalizer + DynamicsProcessing on API 28+)
 * and ReplayGain linear volume scaling.
 */
class AcousticEffectController {

    private var equalizer: Equalizer? = null
    private var dynamicsProcessing: DynamicsProcessing? = null
    private var attachedSessionId: Int = 0
    private var currentPreset: AcousticPreset = AcousticPreset.ORIGINAL

    fun attachToSession(audioSessionId: Int) {
        if (audioSessionId == 0 || audioSessionId == attachedSessionId) return
        release()
        attachedSessionId = audioSessionId
        try {
            // NOTE: no `apply {}` here — Equalizer.getCurrentPreset(): Short would shadow
            // the controller's own `currentPreset: AcousticPreset` enum property inside the lambda.
            val eq = Equalizer(0, audioSessionId)
            eq.setEnabled(currentPreset != AcousticPreset.ORIGINAL)
            equalizer = eq
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val cfg = DynamicsProcessing.Config.Builder(
                    DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                    2,
                    false, 0,
                    false, 0,
                    false, 0,
                    true
                ).build()
                val dp = DynamicsProcessing(0, audioSessionId, cfg)
                dp.setEnabled(currentPreset.compressDynamicRange)
                dynamicsProcessing = dp
            }
            applyPreset(currentPreset)
        } catch (t: Throwable) {
            Log.w(TAG, "AudioEffect attach failed on session $audioSessionId: ${t.message}")
        }
    }

    fun applyPreset(preset: AcousticPreset) {
        currentPreset = preset
        val eq = equalizer ?: return
        try {
            if (preset == AcousticPreset.ORIGINAL) {
                eq.setEnabled(false)
                dynamicsProcessing?.setEnabled(false)
                return
            }

            eq.setEnabled(true)
            val numBands = eq.numberOfBands.toInt().coerceAtLeast(1)
            val range = eq.bandLevelRange
            val minLevel = range[0].toInt()
            val maxLevel = range[1].toInt()

            for (band in 0 until numBands) {
                val mappedIdx = ((band.toFloat() / numBands) * preset.bandOffsetsMb.size)
                    .toInt()
                    .coerceIn(0, preset.bandOffsetsMb.lastIndex)
                val targetMb = preset.bandOffsetsMb[mappedIdx].coerceIn(minLevel, maxLevel).toShort()
                eq.setBandLevel(band.toShort(), targetMb)
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                dynamicsProcessing?.let { dp ->
                    dp.setEnabled(preset.compressDynamicRange)
                    if (preset.compressDynamicRange) {
                        val limiter = DynamicsProcessing.Limiter(
                            true, true, 0,
                            3f, 80f, 4f, -8f, 0f
                        )
                        dp.setLimiterAllChannelsTo(limiter)
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to apply acoustic preset ${preset.name}: ${t.message}")
        }
    }

    fun release() {
        runCatching { equalizer?.release() }
        runCatching { dynamicsProcessing?.release() }
        equalizer = null
        dynamicsProcessing = null
        attachedSessionId = 0
    }

    companion object {
        private const val TAG = "AcousticEffectCtrl"

        /**
         * Converts ReplayGain dB adjustment to linear ExoPlayer volume multiplier (capped at 1.0f).
         */
        fun replayGainToVolume(gainDb: Float?, enabled: Boolean): Float {
            if (!enabled || gainDb == null) return 1.0f
            val clampedDb = gainDb.coerceIn(-12f, 6f)
            return 10.0.pow(clampedDb / 20.0).toFloat().coerceIn(0.15f, 1.0f)
        }
    }
}
