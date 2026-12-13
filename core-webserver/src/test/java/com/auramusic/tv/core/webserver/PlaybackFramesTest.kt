package com.auramusic.tv.core.webserver

import com.auramusic.tv.core.audio.model.AudioTrack
import com.auramusic.tv.core.audio.model.PlaybackState
import com.auramusic.tv.core.audio.model.SourceType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class PlaybackFramesTest {
    private val json = Json { encodeDefaults = true }
    private val tracks = List(1000) { AudioTrack("$it", "usb", SourceType.LOCAL,
        "/music/$it.flac", "file:///music/$it.flac", "歌曲 $it", "演唱者", "专辑", 180000) }
    private val initial = PlaybackState(tracks.first(), tracks, 0, isPlaying = true)
    private fun full(frame: String) = json.decodeFromString<WsServerEvent>(frame).playback

    @Test fun snapshotsOnJoinReconnectAndChanges() {
        val frames = PlaybackFrames(json, true)
        assertEquals(initial, full(frames.encode(initial)))
        val tick = initial.copy(positionMs = 150, durationMs = 180000)
        val delta = json.parseToJsonElement(frames.encode(tick)).jsonObject
        assertEquals("playback_progress", delta.getValue("type").jsonPrimitive.content)
        assertEquals("150", delta.getValue("positionMs").toString())
        assertEquals("180000", delta.getValue("durationMs").toString())
        assertEquals(tick, full(PlaybackFrames(json, true).encode(tick)))
        for (state in listOf(tick.copy(isPlaying = false), tick.copy(queue = tracks.reversed()),
            tick.copy(currentTrack = tracks[1], currentIndex = 1), tick.copy(volumePercent = 24),
            tick.copy(currentTrack = tracks.first().copy(isFavorite = true)), PlaybackState())) {
            assertEquals(state, full(frames.encode(state)))
        }
    }

    @Test fun legacyAndOptInWireCost() {
        val legacy = PlaybackFrames(json, false)
        val compact = PlaybackFrames(json, true)
        val first = legacy.encode(initial)
        assertEquals(first, compact.encode(initial))
        val tick = initial.copy(positionMs = 150)
        val before = legacy.encode(tick)
        assertEquals(tick, full(before))
        val after = compact.encode(tick)
        val bytes = before.toByteArray().size
        val delta = after.toByteArray().size
        println("1000 tracks: snapshot=${first.toByteArray().size} tick=$bytes progress=$delta bytes")
        assertTrue(bytes > 100 * delta)
    }
}
