package com.auramusic.tv.core.audio.model

import kotlinx.serialization.Serializable

enum class ReplayGainMode(val label: String) {
    OFF("关闭"), TRACK("单曲"), ALBUM("专辑");

    fun next() = entries[(ordinal + 1) % entries.size]
}

@Serializable
enum class SourceType(val displayName: String) {
    LOCAL("本地 / U盘"),
    SMB("SMB"),
    WEBDAV("WebDAV"),
    SUBSONIC("Subsonic")
}

@Serializable
data class AudioTrack(
    val id: String,
    val sourceId: String,
    val sourceType: SourceType,
    val filePath: String,
    val streamUri: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val coverUri: String? = null,
    val lyricUri: String? = null,
    val embeddedLyrics: String? = null,
    val codec: String = "FLAC",
    val bitDepth: Int = 16,
    val sampleRateHz: Int = 44100,
    val replayGainTrackDb: Float? = null,
    val isFavorite: Boolean = false,
    val fallbackPrimaryColor: Long = 0xFF2B4C7E,
    val fallbackSecondaryColor: Long = 0xFF4A2C5A,
    val fallbackAccentColor: Long = 0xFF1F6E6C,
    val clipStartMs: Long = 0,
    val clipEndMs: Long = 0,
    val replayGainAlbumDb: Float? = null
) {
    val qualityBadge: String
        get() {
            val khz = if (sampleRateHz % 1000 == 0) {
                "${sampleRateHz / 1000}kHz"
            } else {
                String.format(java.util.Locale.getDefault(), "%.1fkHz", sampleRateHz / 1000f)
            }
            return if (bitDepth > 0 && sampleRateHz > 0) {
                "$codec · ${bitDepth}bit/$khz"
            } else {
                codec
            }
        }
}

@Serializable
enum class RepeatMode {
    OFF,
    ALL,
    ONE
}

@Serializable
enum class AcousticPreset(
    val title: String,
    val subtitle: String,
    /** 5-band EQ millibel offsets (60Hz, 230Hz, 910Hz, 3.6kHz, 14kHz). */
    val bandOffsetsMb: IntArray,
    val compressDynamicRange: Boolean = false
) {
    ORIGINAL("原声直出", "零染色还原母带细节", intArrayOf(0, 0, 0, 0, 0)),
    LIVING_ROOM("客厅环绕", "开阔声场适配大空间反射", intArrayOf(220, 120, -60, 180, 260)),
    CLEAR_VOCAL("清澈人声", "突出中频齿音与人声结像", intArrayOf(-120, 100, 320, 240, 80)),
    BASS_BOOST("低音增强", "下潜扎实适合电子与爵士", intArrayOf(420, 260, 0, -60, 40)),
    LATE_NIGHT("深夜柔音", "柔化高频峰值并收紧动态", intArrayOf(-150, 80, 120, -180, -320), true),
    VINYL_WARM("黑胶暖声", "温润中低频与柔和模拟高频", intArrayOf(180, 240, 110, -100, -240))
}

@Serializable
data class LyricLine(
    val timestampMs: Long,
    val text: String,
    val secondaryText: String? = null
)

@Serializable
data class PlaybackState(
    val currentTrack: AudioTrack? = null,
    val queue: List<AudioTrack> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val repeatMode: RepeatMode = RepeatMode.ALL,
    val shuffleEnabled: Boolean = false,
    val acousticPreset: AcousticPreset = AcousticPreset.ORIGINAL,
    val volumePercent: Int = 50
) {
    val progress: Float
        get() = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
}

data class PlaybackErrorEvent(
    val message: String,
    val skippedTrackTitle: String? = null
)
