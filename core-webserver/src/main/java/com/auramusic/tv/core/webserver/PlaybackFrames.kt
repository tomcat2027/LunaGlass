package com.auramusic.tv.core.webserver

import com.auramusic.tv.core.audio.model.PlaybackState
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
private data class ProgressFrame(val type: String, val positionMs: Long, val durationMs: Long)

/** One encoder per ordered connection. Reconnects always start with a complete snapshot. */
internal class PlaybackFrames(private val json: Json, private val progressEnabled: Boolean) {
    private var previous: PlaybackState? = null

    fun encode(state: PlaybackState): String {
        val last = previous
        previous = state
        // The engine publishes immutable queue snapshots and shares them across ticks.
        if (progressEnabled && last != null && last.queue === state.queue &&
            last.copy(positionMs = state.positionMs, durationMs = state.durationMs) == state
        ) {
            return json.encodeToString(ProgressFrame("playback_progress", state.positionMs, state.durationMs))
        }
        return json.encodeToString(WsServerEvent("playback_state", playback = state))
    }
}
