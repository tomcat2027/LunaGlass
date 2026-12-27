package com.auramusic.tv.core.webserver

import com.auramusic.tv.core.audio.model.AudioTrack
import com.auramusic.tv.core.audio.model.PlaybackState
import com.auramusic.tv.core.data.scanner.ScanProgress
import kotlinx.serialization.Serializable

@Serializable
data class WsCommand(
    val action: String,
    val positionMs: Long? = null,
    val volumePercent: Int? = null,
    val trackId: String? = null,
    val fromIndex: Int? = null,
    val toIndex: Int? = null,
    val queueIndex: Int? = null,
    val playlistName: String? = null,
    val trackIds: List<String> = emptyList()
)

@Serializable
data class WsServerEvent(
    val type: String, // "playback_state" | "scan_progress" | "immersive_toggle"
    val playback: PlaybackState? = null,
    val scan: ScanProgress? = null
)

@Serializable
data class SourceFormRequest(
    val id: String = "",
    val name: String,
    val type: String, // SMB | WEBDAV | SUBSONIC | LOCAL
    val host: String,
    val port: Int? = null,
    val shareOrRootPath: String = "",
    val username: String = "",
    val password: String = "",
    val domain: String = ""
)

@Serializable
data class TestConnectionResponse(
    val success: Boolean,
    val message: String
)

@Serializable
data class LrcUploadRequest(
    val trackId: String,
    val lrcContent: String
)

@Serializable
data class LibrarySearchResponse(
    val tracks: List<AudioTrack>
)

@Serializable
data class GenericOkResponse(
    val ok: Boolean,
    val message: String = ""
)

@Serializable
internal data class BrowseGroup(val name: String, val sourceId: String?, val count: Int)

@Serializable
internal data class BrowseTrack(
    val id: String, val title: String, val artist: String, val album: String, val durationMs: Long
)
