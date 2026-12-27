package com.auramusic.tv.core.data.prefs

import com.auramusic.tv.core.audio.model.ReplayGainMode
import android.app.ActivityManager
import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.auramusic.tv.core.audio.model.AcousticPreset
import com.auramusic.tv.core.audio.model.PlaybackState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

private val Context.auraDataStore by preferencesDataStore(name = "aura_music_prefs")

internal inline fun resolvePerformanceMode(saved: Boolean?, detect: () -> Boolean): Boolean =
    saved ?: detect()

internal fun defaultPerformanceMode(lowRam: Boolean, totalBytes: Long): Boolean =
    lowRam || totalBytes in 1L..(2L * 1024 * 1024 * 1024)

data class UserSettings(
    val hasCompletedOnboarding: Boolean = false,
    val performanceMode: Boolean = false,
    val immersiveTimeoutSec: Int = 15,
    val beatGlowEnabled: Boolean = true,
    val lyricOffsetMs: Long = 0L,
    val acousticPreset: AcousticPreset = AcousticPreset.ORIGINAL,
    val replayGainEnabled: Boolean = false,
    val hiResPassthrough: Boolean = false,
    val gaplessEnabled: Boolean = true,
    val cacheLimitMb: Int = 500,
    val pairingToken: String = "",
    val lastTrackId: String? = null,
    val lastPositionMs: Long = 0L,
    val lastQueueTrackIds: List<String> = emptyList(),
    val installId: String = "",
    val telemetryEnabled: Boolean = true,
    val customUpdateManifestUrl: String = "",
    val replayGainMode: ReplayGainMode = if (replayGainEnabled) ReplayGainMode.TRACK else ReplayGainMode.OFF
)

@Singleton
class AppPreferences @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private object Keys {
        val ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
        val PERFORMANCE_MODE = booleanPreferencesKey("performance_mode")
        val IMMERSIVE_TIMEOUT_SEC = intPreferencesKey("immersive_timeout_sec")
        val BEAT_GLOW_ENABLED = booleanPreferencesKey("beat_glow_enabled")
        val LYRIC_OFFSET_MS = longPreferencesKey("lyric_offset_ms")
        val ACOUSTIC_PRESET = stringPreferencesKey("acoustic_preset")
        val GAIN_MODE = stringPreferencesKey("replay_gain_mode")
        val REPLAY_GAIN = booleanPreferencesKey("replay_gain")
        val HIRES_PASSTHROUGH = booleanPreferencesKey("hires_passthrough")
        val GAPLESS = booleanPreferencesKey("gapless")
        val CACHE_LIMIT_MB = intPreferencesKey("cache_limit_mb")
        val PAIRING_TOKEN = stringPreferencesKey("pairing_token")
        val LAST_TRACK_ID = stringPreferencesKey("last_track_id")
        val LAST_POSITION_MS = longPreferencesKey("last_position_ms")
        val LAST_QUEUE_IDS = stringPreferencesKey("last_queue_ids")
        val INSTALL_ID = stringPreferencesKey("install_id")
        val TELEMETRY_ENABLED = booleanPreferencesKey("telemetry_enabled")
        val CUSTOM_UPDATE_MANIFEST_URL = stringPreferencesKey("custom_update_manifest_url")
    }

    private val devicePerformanceMode by lazy {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return@lazy false
        val memory = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(memory)
        defaultPerformanceMode(manager.isLowRamDevice, memory.totalMem)
    }

    val settingsFlow: Flow<UserSettings> = context.auraDataStore.data.map { p ->
        val mode = ReplayGainMode.entries.find { it.name == p[Keys.GAIN_MODE] }
            ?: if (p[Keys.REPLAY_GAIN] == true) ReplayGainMode.TRACK else ReplayGainMode.OFF
        UserSettings(
            hasCompletedOnboarding = p[Keys.ONBOARDING_DONE] ?: false,
            performanceMode = resolvePerformanceMode(p[Keys.PERFORMANCE_MODE]) { devicePerformanceMode },
            immersiveTimeoutSec = p[Keys.IMMERSIVE_TIMEOUT_SEC] ?: 15,
            beatGlowEnabled = p[Keys.BEAT_GLOW_ENABLED] ?: true,
            lyricOffsetMs = p[Keys.LYRIC_OFFSET_MS] ?: 0L,
            acousticPreset = p[Keys.ACOUSTIC_PRESET]
                ?.let { runCatching { AcousticPreset.valueOf(it) }.getOrNull() }
                ?: AcousticPreset.ORIGINAL,
            replayGainEnabled = mode != ReplayGainMode.OFF,
            replayGainMode = mode,
            hiResPassthrough = p[Keys.HIRES_PASSTHROUGH] ?: false,
            gaplessEnabled = p[Keys.GAPLESS] ?: true,
            cacheLimitMb = p[Keys.CACHE_LIMIT_MB] ?: 500,
            pairingToken = p[Keys.PAIRING_TOKEN].orEmpty(),
            lastTrackId = p[Keys.LAST_TRACK_ID],
            lastPositionMs = p[Keys.LAST_POSITION_MS] ?: 0L,
            lastQueueTrackIds = p[Keys.LAST_QUEUE_IDS]
                ?.split(",")
                ?.filter { it.isNotBlank() }
                ?: emptyList(),
            installId = p[Keys.INSTALL_ID].orEmpty(),
            telemetryEnabled = p[Keys.TELEMETRY_ENABLED] ?: true,
            customUpdateManifestUrl = p[Keys.CUSTOM_UPDATE_MANIFEST_URL].orEmpty()
        )
    }

    suspend fun ensureInstallId(): String {
        val current = settingsFlow.first().installId
        if (current.isNotBlank()) return current
        val generated = java.util.UUID.randomUUID().toString()
        context.auraDataStore.edit { it[Keys.INSTALL_ID] = generated }
        return generated
    }

    suspend fun setTelemetryEnabled(enabled: Boolean) {
        context.auraDataStore.edit { it[Keys.TELEMETRY_ENABLED] = enabled }
    }

    suspend fun setCustomUpdateManifestUrl(url: String) {
        context.auraDataStore.edit { it[Keys.CUSTOM_UPDATE_MANIFEST_URL] = url.trim() }
    }

    suspend fun ensurePairingToken(): String {
        val current = settingsFlow.first().pairingToken
        if (current.isNotBlank()) return current
        return regeneratePairingToken()
    }

    suspend fun regeneratePairingToken(): String {
        val token = generateRandomToken(12)
        context.auraDataStore.edit { it[Keys.PAIRING_TOKEN] = token }
        return token
    }

    suspend fun setOnboardingCompleted(done: Boolean) {
        context.auraDataStore.edit { it[Keys.ONBOARDING_DONE] = done }
    }

    suspend fun setPerformanceMode(enabled: Boolean) {
        context.auraDataStore.edit { it[Keys.PERFORMANCE_MODE] = enabled }
    }

    suspend fun setImmersiveTimeoutSec(seconds: Int) {
        context.auraDataStore.edit { it[Keys.IMMERSIVE_TIMEOUT_SEC] = seconds.coerceIn(10, 60) }
    }

    suspend fun setBeatGlowEnabled(enabled: Boolean) {
        context.auraDataStore.edit { it[Keys.BEAT_GLOW_ENABLED] = enabled }
    }

    suspend fun setLyricOffsetMs(offsetMs: Long) {
        context.auraDataStore.edit { it[Keys.LYRIC_OFFSET_MS] = offsetMs.coerceIn(-10_000L, 10_000L) }
    }

    suspend fun setAcousticPreset(preset: AcousticPreset) {
        context.auraDataStore.edit { it[Keys.ACOUSTIC_PRESET] = preset.name }
    }

    suspend fun setReplayGainEnabled(enabled: Boolean) {
        setReplayGainMode(if (enabled) ReplayGainMode.TRACK else ReplayGainMode.OFF)
    }

    suspend fun setReplayGainMode(mode: ReplayGainMode) {
        context.auraDataStore.edit {
            it[Keys.GAIN_MODE] = mode.name
            it[Keys.REPLAY_GAIN] = mode != ReplayGainMode.OFF
        }
    }

    suspend fun setHiResPassthrough(enabled: Boolean) {
        context.auraDataStore.edit { it[Keys.HIRES_PASSTHROUGH] = enabled }
    }

    suspend fun setGaplessEnabled(enabled: Boolean) {
        context.auraDataStore.edit { it[Keys.GAPLESS] = enabled }
    }

    suspend fun setCacheLimitMb(limitMb: Int) {
        context.auraDataStore.edit { it[Keys.CACHE_LIMIT_MB] = limitMb }
    }

    suspend fun saveLastPlaybackSession(state: PlaybackState) {
        val trackId = state.currentTrack?.id ?: return
        val queueIds = state.sessionIds()
        context.auraDataStore.edit {
            it[Keys.LAST_TRACK_ID] = trackId
            it[Keys.LAST_POSITION_MS] = state.positionMs.coerceAtLeast(0L)
            it[Keys.LAST_QUEUE_IDS] = queueIds.joinToString(",")
        }
    }

    private fun generateRandomToken(length: Int): String {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789abcdefghijkmnpqrstuvwxyz"
        val rng = SecureRandom()
        return buildString(length) {
            repeat(length) { append(alphabet[rng.nextInt(alphabet.length)]) }
        }
    }
}

// Keep the existing 200-entry storage budget. Include the active song even deep in a large library.
internal fun PlaybackState.sessionIds(): List<String> {
    val start = if (currentIndex < 200) 0 else (currentIndex - 100).coerceAtMost((queue.size - 200).coerceAtLeast(0))
    return queue.subList(start, minOf(start + 200, queue.size)).map { it.id }
}
