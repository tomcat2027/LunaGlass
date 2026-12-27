package com.auramusic.tv.core.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.auramusic.tv.core.audio.model.AudioTrack
import com.auramusic.tv.core.audio.model.SourceType
import kotlinx.serialization.Serializable

@Serializable
@Entity(tableName = "sources")
data class SourceEntity(
    @PrimaryKey val id: String,
    val name: String,
    val type: String, // SourceType.name
    val host: String, // Local root path, SMB host, WebDAV base URL, or Subsonic base URL
    val port: Int? = null,
    val shareOrRootPath: String = "",
    val username: String = "",
    val password: String = "",
    val domain: String = "",
    val isOnline: Boolean = true,
    val trackCount: Int = 0,
    val lastSyncedAt: Long = 0L
)

@Entity(
    tableName = "tracks",
    indices = [
        Index(value = ["sourceId", "filePath"], unique = true),
        Index(value = ["album"]),
        Index(value = ["parentFolder"]),
        Index(value = ["isOfflineHidden"])
    ]
)
data class TrackEntity(
    @PrimaryKey val id: String,
    val sourceId: String,
    val sourceType: String,
    val filePath: String,
    val parentFolder: String,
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
    val isOfflineHidden: Boolean = false,
    val tagsEnriched: Boolean = true,
    val addedAt: Long = System.currentTimeMillis(),
    @androidx.room.ColumnInfo(defaultValue = "0") val clipStartMs: Long = 0,
    @androidx.room.ColumnInfo(defaultValue = "0") val clipEndMs: Long = 0,
    val replayGainAlbumDb: Float? = null
) {
    fun toAudioTrack(): AudioTrack = AudioTrack(
        id = id,
        sourceId = sourceId,
        sourceType = runCatching { SourceType.valueOf(sourceType) }.getOrDefault(SourceType.LOCAL),
        filePath = filePath,
        streamUri = streamUri,
        title = title,
        artist = artist,
        album = album,
        durationMs = durationMs,
        coverUri = coverUri,
        lyricUri = lyricUri,
        embeddedLyrics = embeddedLyrics,
        codec = codec,
        bitDepth = bitDepth,
        sampleRateHz = sampleRateHz,
        replayGainTrackDb = replayGainTrackDb,
        clipStartMs = clipStartMs,
        clipEndMs = clipEndMs,
        replayGainAlbumDb = replayGainAlbumDb,
        isFavorite = isFavorite
    )
}

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey val id: String,
    val name: String,
    val coverUri: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "playlist_tracks",
    primaryKeys = ["playlistId", "trackId"],
    indices = [Index(value = ["trackId"])]
)
data class PlaylistTrackCrossRef(
    val playlistId: String,
    val trackId: String,
    val sortOrder: Int
)

@Entity(tableName = "playback_history")
data class PlaybackHistoryEntity(
    @PrimaryKey val trackId: String,
    val playedAt: Long = System.currentTimeMillis(),
    val playCount: Int = 1
)

data class AlbumSummary(
    val album: String,
    val artist: String,
    val coverUri: String?,
    val trackCount: Int,
    val codec: String,
    val sourceType: String,
    val firstTrackId: String
)
