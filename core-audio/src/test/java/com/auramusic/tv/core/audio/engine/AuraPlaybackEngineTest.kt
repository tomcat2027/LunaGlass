package com.auramusic.tv.core.audio.engine

import com.auramusic.tv.core.audio.model.ReplayGainMode
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import com.auramusic.tv.core.audio.effects.AcousticEffectController
import com.auramusic.tv.core.audio.model.AcousticPreset
import com.auramusic.tv.core.audio.model.AudioTrack
import com.auramusic.tv.core.audio.model.PlaybackErrorEvent
import com.auramusic.tv.core.audio.model.PlaybackState
import com.auramusic.tv.core.audio.model.RepeatMode
import com.auramusic.tv.core.audio.model.SourceType
import com.auramusic.tv.core.audio.processor.LowFreqBeatProcessor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import kotlin.math.pow

/**
 * Local JVM tests for [AuraPlaybackEngine]'s queue/state/error logic. The engine is allocated
 * without running its Android constructor; a dynamic-proxy ExoPlayer, fake StateFlow/SharedFlow
 * fields, a JVM coroutine scope and a MediaItem factory test seam replace the Android/Media3
 * infrastructure. Real ExoPlayer playback and AudioManager volume are out of scope here.
 */
class AuraPlaybackEngineTest {

    // region reflection helpers

    private object Reflect {
        private val unsafeClass = Class.forName("sun.misc.Unsafe")
        private val unsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        private val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)

        fun allocate(type: Class<*>): Any = allocateInstance.invoke(unsafe, type)

        fun setField(target: Any, name: String, value: Any?) {
            val field = target.javaClass.getDeclaredField(name)
            field.isAccessible = true
            field.set(target, value)
        }

        fun getField(target: Any, name: String): Any? {
            val field = target.javaClass.getDeclaredField(name)
            field.isAccessible = true
            return field.get(target)
        }
    }

    // endregion

    // region fake ExoPlayer

    private class FakeExoPlayer {
        val mediaIds = mutableListOf<String>()
        var currentIndex = 0
        var currentPosition = 0L
        var duration = 0L
        var isPlaying = false
        var playWhenReady = false
        var repeatMode = Player.REPEAT_MODE_ALL
        var shuffleModeEnabled = false
        var pauseAtEndOfMediaItems = false
        var volume = 1f
        var playerError: PlaybackException? = null
        var prepared = 0
        var released = 0
        var paused = 0
        var played = 0
        var setMediaItemsCalls = 0
        val seekPositions = mutableListOf<Long>()
        val seekIndexes = mutableListOf<Int>()
        val setRepeatModes = mutableListOf<Int>()
        val setShuffle = mutableListOf<Boolean>()
        val setPauseAtEnd = mutableListOf<Boolean>()
        val volumes = mutableListOf<Float>()

        val proxy: ExoPlayer = Proxy.newProxyInstance(
            ExoPlayer::class.java.classLoader,
            arrayOf(ExoPlayer::class.java)
        ) { _, method, args ->
            val a = args ?: emptyArray()
            when (method.name) {
                "setMediaItems" -> {
                    if (a.size == 3) {
                        val items = a[0] as List<*>
                        mediaIds.clear()
                        mediaIds.addAll(items.map { (it as MediaItem).mediaId })
                        currentIndex = a[1] as Int
                        currentPosition = a[2] as Long
                        setMediaItemsCalls++
                    }
                    null
                }
                "addMediaItem" -> {
                    if (a.size == 2) mediaIds.add(a[0] as Int, (a[1] as MediaItem).mediaId)
                    null
                }
                "moveMediaItem" -> {
                    move(a[0] as Int, a[1] as Int)
                    null
                }
                "removeMediaItem" -> {
                    remove(a[0] as Int)
                    null
                }
                "clearMediaItems" -> {
                    mediaIds.clear()
                    currentIndex = 0
                    null
                }
                "prepare" -> {
                    prepared++
                    null
                }
                "play" -> {
                    played++
                    isPlaying = true
                    null
                }
                "pause" -> {
                    paused++
                    isPlaying = false
                    null
                }
                "seekTo" -> {
                    when {
                        a.size == 1 && a[0] is Long -> {
                            currentPosition = a[0] as Long
                            seekPositions += currentPosition
                        }
                        a.size == 2 -> {
                            currentIndex = a[0] as Int
                            currentPosition = a[1] as Long
                            seekIndexes += currentIndex
                            seekPositions += currentPosition
                        }
                    }
                    null
                }
                "seekToNextMediaItem" -> {
                    if (currentIndex < mediaIds.lastIndex) currentIndex++
                    currentPosition = 0L
                    null
                }
                "seekToPreviousMediaItem" -> {
                    if (currentIndex > 0) currentIndex--
                    currentPosition = 0L
                    null
                }
                "hasNextMediaItem" -> currentIndex < mediaIds.lastIndex
                "hasPreviousMediaItem" -> currentIndex > 0
                "getCurrentMediaItemIndex" -> currentIndex
                "getCurrentPosition" -> currentPosition
                "getDuration" -> duration
                "isPlaying" -> isPlaying
                "getPlayerError" -> playerError
                "getRepeatMode" -> repeatMode
                "isShuffleModeEnabled" -> shuffleModeEnabled
                "getPauseAtEndOfMediaItems" -> pauseAtEndOfMediaItems
                "getVolume" -> volume
                "getPlayWhenReady" -> playWhenReady
                "setPlayWhenReady" -> {
                    playWhenReady = a[0] as Boolean
                    null
                }
                "setRepeatMode" -> {
                    repeatMode = a[0] as Int
                    setRepeatModes += repeatMode
                    null
                }
                "setShuffleModeEnabled" -> {
                    shuffleModeEnabled = a[0] as Boolean
                    setShuffle += shuffleModeEnabled
                    null
                }
                "setPauseAtEndOfMediaItems" -> {
                    pauseAtEndOfMediaItems = a[0] as Boolean
                    setPauseAtEnd += pauseAtEndOfMediaItems
                    null
                }
                "setVolume" -> {
                    volume = a[0] as Float
                    volumes += volume
                    null
                }
                "release" -> {
                    released++
                    null
                }
                "addListener", "removeListener" -> null
                "toString" -> "FakeExoPlayer"
                "hashCode" -> System.identityHashCode(this)
                "equals" -> false
                else -> error("Unhandled ExoPlayer.${method.name} args=${a.size}")
            }
        } as ExoPlayer

        private fun move(from: Int, to: Int) {
            val item = mediaIds.removeAt(from)
            mediaIds.add(to, item)
            when {
                currentIndex == from -> currentIndex = to
                from < currentIndex && to >= currentIndex -> currentIndex--
                from > currentIndex && to <= currentIndex -> currentIndex++
            }
        }

        private fun remove(index: Int) {
            mediaIds.removeAt(index)
            when {
                mediaIds.isEmpty() -> currentIndex = 0
                index < currentIndex -> currentIndex--
                currentIndex >= mediaIds.size -> currentIndex = mediaIds.size - 1
            }
        }
    }

    // endregion

    private class EngineHarness {
        val player = FakeExoPlayer()
        val state = MutableStateFlow(PlaybackState())
        val errors = MutableSharedFlow<PlaybackErrorEvent>(replay = 1, extraBufferCapacity = 8)
        val engine: AuraPlaybackEngine = Reflect.allocate(AuraPlaybackEngine::class.java) as AuraPlaybackEngine
        val listener: Player.Listener

        init {
            Reflect.setField(engine, "scope", CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
            Reflect.setField(engine, "beatProcessor", LowFreqBeatProcessor())
            Reflect.setField(engine, "effectController", AcousticEffectController())
            Reflect.setField(engine, "_playbackState", state)
            Reflect.setField(engine, "playbackState", state.asStateFlow())
            Reflect.setField(engine, "_errorEvents", errors)
            Reflect.setField(engine, "errorEvents", errors.asSharedFlow())
            Reflect.setField(engine, "currentQueue", mutableListOf<AudioTrack>())
            Reflect.setField(engine, "replayGainEnabled", true)
            Reflect.setField(engine, "gaplessEnabled", true)
            Reflect.setField(engine, "consecutiveErrors", 0)
            Reflect.setField(engine, "exoPlayer\$delegate", lazyOf(player.proxy))
            engine.mediaItemFactory = { MediaItem.Builder().setMediaId(it.id).build() }

            val field = AuraPlaybackEngine::class.java.getDeclaredField("playerListener")
            val ctor = field.type.getDeclaredConstructor(AuraPlaybackEngine::class.java)
                .apply { isAccessible = true }
            listener = ctor.newInstance(engine) as Player.Listener
            field.isAccessible = true
            field.set(engine, listener)
        }

        fun ticker(): Job? = Reflect.getField(engine, "ticker") as Job?
    }

    private fun track(
        id: String,
        title: String = "Title $id",
        durationMs: Long = 10_000L,
        sourceType: SourceType = SourceType.LOCAL,
        replayGain: Float? = null,
        favorite: Boolean = false
    ) = AudioTrack(
        id = id,
        sourceId = "src-1",
        sourceType = sourceType,
        filePath = "folder/$id.flac",
        streamUri = "file:///$id",
        title = title,
        artist = "Artist",
        album = "Album",
        durationMs = durationMs,
        replayGainTrackDb = replayGain,
        isFavorite = favorite
    )

    private fun playbackError(): PlaybackException =
        Reflect.allocate(ExoPlaybackException::class.java) as ExoPlaybackException

    // region setQueueAndPlay / queue edits

    @Test
    fun `setQueueAndPlay clamps index and position and updates state`() {
        val harness = EngineHarness()
        val t0 = track("t0", durationMs = 1_000)
        val t1 = track("t1", durationMs = 2_000)
        val t2 = track("t2", durationMs = 3_000)

        harness.engine.setQueueAndPlay(listOf(t0, t1, t2), startIndex = 99, startPositionMs = 500, autoPlay = true)

        assertEquals(listOf("t0", "t1", "t2"), harness.player.mediaIds)
        assertEquals(2, harness.player.currentIndex)
        assertEquals(500L, harness.player.currentPosition)
        assertTrue(harness.player.playWhenReady)
        assertEquals(1, harness.player.prepared)
        val state = harness.engine.playbackState.value
        assertEquals(listOf(t0, t1, t2), state.queue)
        assertEquals(2, state.currentIndex)
        assertEquals(t2, state.currentTrack)
        assertEquals(500L, state.positionMs)
        assertEquals(3_000L, state.durationMs)

        harness.engine.setQueueAndPlay(listOf(t0, t1), startIndex = -5, startPositionMs = 0)
        assertEquals(0, harness.player.currentIndex)
        assertEquals(t0, harness.engine.playbackState.value.currentTrack)

        harness.engine.setQueueAndPlay(listOf(t0, t1), startIndex = 0, startPositionMs = -250)
        assertEquals(0L, harness.player.currentPosition)
        assertEquals(0L, harness.engine.playbackState.value.positionMs)

        harness.engine.setQueueAndPlay(listOf(t0, t1), startIndex = 1, startPositionMs = 99_999)
        assertEquals(2_000L, harness.player.currentPosition)
        assertEquals(2_000L, harness.engine.playbackState.value.positionMs)

        val unknown = track("u", durationMs = 0)
        harness.engine.setQueueAndPlay(listOf(unknown), startIndex = 0, startPositionMs = 5_000)
        assertEquals(5_000L, harness.player.currentPosition)
        assertEquals(5_000L, harness.engine.playbackState.value.positionMs)

        harness.engine.setQueueAndPlay(listOf(unknown), startIndex = 0, startPositionMs = -1)
        assertEquals(0L, harness.player.currentPosition)
        assertEquals(0L, harness.engine.playbackState.value.positionMs)
    }

    @Test
    fun `setQueueAndPlay empty list is a no-op`() {
        val harness = EngineHarness()

        harness.engine.setQueueAndPlay(emptyList())

        assertEquals(0, harness.player.setMediaItemsCalls)
        assertEquals(0, harness.player.prepared)
        assertTrue(harness.player.mediaIds.isEmpty())
        assertEquals(PlaybackState(), harness.engine.playbackState.value)
    }

    @Test
    fun `enqueueNext inserts after current appends at the end and fills an empty queue`() {
        val harness = EngineHarness()
        val t0 = track("t0")
        val t1 = track("t1")
        val t2 = track("t2")
        val t3 = track("t3")

        harness.engine.setQueueAndPlay(listOf(t0, t1), 0)
        harness.engine.enqueueNext(t2)
        assertEquals(listOf("t0", "t2", "t1"), harness.player.mediaIds)
        assertEquals(listOf("t0", "t2", "t1"), harness.engine.playbackState.value.queue.map { it.id })
        assertEquals(0, harness.player.currentIndex)
        assertEquals(0, harness.engine.playbackState.value.currentIndex)

        harness.engine.enqueueNext(t3)
        assertEquals(listOf("t0", "t3", "t2", "t1"), harness.player.mediaIds)
        assertEquals(listOf("t0", "t3", "t2", "t1"), harness.engine.playbackState.value.queue.map { it.id })

        harness.engine.setQueueAndPlay(listOf(t0, t1), 1)
        harness.engine.enqueueNext(t2)
        assertEquals(listOf("t0", "t1", "t2"), harness.player.mediaIds)

        val empty = EngineHarness()
        empty.engine.enqueueNext(t0)
        assertEquals(listOf("t0"), empty.player.mediaIds)
        assertEquals(t0, empty.engine.playbackState.value.currentTrack)
        assertEquals(0, empty.engine.playbackState.value.currentIndex)
        assertTrue(empty.player.playWhenReady)
        assertEquals(1, empty.player.prepared)
    }

    @Test
    fun `moveQueueItem rejects invalid indices and tracks the current item`() {
        val harness = EngineHarness()
        val t0 = track("t0")
        val t1 = track("t1")
        val t2 = track("t2")
        harness.engine.setQueueAndPlay(listOf(t0, t1, t2), 0)

        harness.engine.moveQueueItem(-1, 1)
        harness.engine.moveQueueItem(0, 3)
        harness.engine.moveQueueItem(1, 1)
        harness.engine.moveQueueItem(3, 0)
        assertEquals(listOf("t0", "t1", "t2"), harness.player.mediaIds)

        harness.engine.moveQueueItem(1, 2)
        assertEquals(listOf("t0", "t2", "t1"), harness.player.mediaIds)
        assertEquals(listOf("t0", "t2", "t1"), harness.engine.playbackState.value.queue.map { it.id })
        assertEquals(0, harness.engine.playbackState.value.currentIndex)

        harness.engine.moveQueueItem(0, 2)
        assertEquals(listOf("t2", "t1", "t0"), harness.player.mediaIds)
        assertEquals(2, harness.player.currentIndex)
        assertEquals(2, harness.engine.playbackState.value.currentIndex)
        assertEquals(t0, harness.engine.playbackState.value.currentTrack)

        harness.engine.setQueueAndPlay(listOf(t0, t1, t2), 2)
        harness.engine.moveQueueItem(0, 2)
        assertEquals(listOf("t1", "t2", "t0"), harness.player.mediaIds)
        assertEquals(1, harness.player.currentIndex)
        assertEquals(1, harness.engine.playbackState.value.currentIndex)
        assertEquals(t2, harness.engine.playbackState.value.currentTrack)
    }

    @Test
    fun `removeFromQueue rejects invalid indices and updates the current track`() {
        val harness = EngineHarness()
        val t0 = track("t0")
        val t1 = track("t1")
        val t2 = track("t2")
        harness.engine.setQueueAndPlay(listOf(t0, t1, t2), 1)

        harness.engine.removeFromQueue(-1)
        harness.engine.removeFromQueue(3)
        assertEquals(listOf("t0", "t1", "t2"), harness.player.mediaIds)

        harness.engine.removeFromQueue(0)
        assertEquals(listOf("t1", "t2"), harness.player.mediaIds)
        assertEquals(0, harness.player.currentIndex)
        assertEquals(0, harness.engine.playbackState.value.currentIndex)
        assertEquals(t1, harness.engine.playbackState.value.currentTrack)

        harness.engine.setQueueAndPlay(listOf(t0, t1), 1)
        harness.engine.removeFromQueue(1)
        assertEquals(listOf("t0"), harness.player.mediaIds)
        assertEquals(0, harness.engine.playbackState.value.currentIndex)
        assertEquals(t0, harness.engine.playbackState.value.currentTrack)

        harness.engine.setQueueAndPlay(listOf(t0, t1, t2), 1)
        harness.engine.removeFromQueue(1)
        assertEquals(listOf("t0", "t2"), harness.player.mediaIds)
        assertEquals(1, harness.player.currentIndex)
        assertEquals(1, harness.engine.playbackState.value.currentIndex)
        assertEquals(t2, harness.engine.playbackState.value.currentTrack)

        harness.engine.setQueueAndPlay(listOf(t0), 0)
        harness.engine.removeFromQueue(0)
        assertTrue(harness.player.mediaIds.isEmpty())
        assertTrue(harness.engine.playbackState.value.queue.isEmpty())
        assertNull(harness.engine.playbackState.value.currentTrack)
    }

    @Test
    fun `removing the last queue item matches clearQueue terminal state`() {
        val harness = EngineHarness()
        harness.engine.setQueueAndPlay(listOf(track("t0")), 0)
        harness.state.value = harness.state.value.copy(isPlaying = true, isBuffering = true, positionMs = 500)
        harness.listener.onIsPlayingChanged(true)
        assertNotNull(harness.ticker())

        harness.engine.removeFromQueue(0)

        assertTrue(harness.player.mediaIds.isEmpty())
        val state = harness.engine.playbackState.value
        assertTrue(state.queue.isEmpty())
        assertEquals(-1, state.currentIndex)
        assertNull(state.currentTrack)
        assertFalse(state.isPlaying)
        assertFalse(state.isBuffering)
        assertEquals(0L, state.positionMs)
        assertEquals(0L, state.durationMs)
        assertNull(harness.ticker())
    }

    @Test
    fun `clearQueue resets state cancels buffering and stops the ticker`() {
        val harness = EngineHarness()
        harness.engine.setQueueAndPlay(listOf(track("t0"), track("t1")), 0)
        harness.state.value = harness.state.value.copy(isBuffering = true, isPlaying = true, positionMs = 500)
        harness.listener.onIsPlayingChanged(true)
        assertNotNull(harness.ticker())

        harness.engine.clearQueue()

        assertTrue(harness.player.mediaIds.isEmpty())
        val state = harness.engine.playbackState.value
        assertTrue(state.queue.isEmpty())
        assertEquals(-1, state.currentIndex)
        assertNull(state.currentTrack)
        assertFalse(state.isPlaying)
        assertFalse(state.isBuffering)
        assertEquals(0L, state.positionMs)
        assertEquals(0L, state.durationMs)
        assertNull(harness.ticker())
    }

    // endregion

    // region transport controls

    @Test
    fun `togglePlayPause and play recover from a player error`() {
        val harness = EngineHarness()
        harness.player.isPlaying = false

        harness.engine.togglePlayPause()
        assertEquals(1, harness.player.played)
        assertTrue(harness.player.isPlaying)

        harness.engine.togglePlayPause()
        assertEquals(1, harness.player.paused)
        assertFalse(harness.player.isPlaying)

        harness.player.playerError = playbackError()
        harness.player.isPlaying = false
        Reflect.setField(harness.engine, "consecutiveErrors", 5)
        harness.engine.play()

        assertEquals(0, Reflect.getField(harness.engine, "consecutiveErrors"))
        assertEquals(1, harness.player.prepared)
        assertEquals(2, harness.player.played)

        harness.engine.pause()
        assertEquals(2, harness.player.paused)
    }

    @Test
    fun `next wraps at the end and previous uses the 3500ms threshold`() {
        val harness = EngineHarness()
        val t0 = track("t0")
        val t1 = track("t1")
        val t2 = track("t2")
        harness.engine.setQueueAndPlay(listOf(t0, t1, t2), 0)

        harness.engine.next()
        assertEquals(1, harness.player.currentIndex)
        harness.engine.next()
        assertEquals(2, harness.player.currentIndex)
        harness.engine.next()
        assertEquals(0, harness.player.currentIndex)
        assertEquals(0L, harness.player.currentPosition)

        harness.player.currentIndex = 1
        harness.player.currentPosition = 3_501
        harness.engine.previous()
        assertEquals(1, harness.player.currentIndex)
        assertEquals(0L, harness.player.currentPosition)

        harness.player.currentIndex = 1
        harness.player.currentPosition = 3_500
        harness.engine.previous()
        assertEquals(0, harness.player.currentIndex)

        harness.player.currentPosition = 100
        harness.engine.previous()
        assertEquals(0, harness.player.currentIndex)
    }

    @Test
    fun `seekTo clamps to known duration and still seeks when duration is unknown`() {
        val harness = EngineHarness()
        harness.engine.setQueueAndPlay(listOf(track("t", durationMs = 10_000)), 0)

        harness.engine.seekTo(-100)
        assertEquals(0L, harness.player.currentPosition)
        assertEquals(0L, harness.engine.playbackState.value.positionMs)

        harness.engine.seekTo(4_000)
        assertEquals(4_000L, harness.player.currentPosition)
        assertEquals(4_000L, harness.engine.playbackState.value.positionMs)

        harness.engine.seekTo(99_999)
        assertEquals(10_000L, harness.player.currentPosition)
        assertEquals(10_000L, harness.engine.playbackState.value.positionMs)

        harness.engine.seekBy(-1_000)
        assertEquals(9_000L, harness.player.currentPosition)
        assertEquals(9_000L, harness.engine.playbackState.value.positionMs)

        harness.engine.seekBy(99_999)
        assertEquals(10_000L, harness.player.currentPosition)

        harness.engine.setQueueAndPlay(listOf(track("u", durationMs = 0)), 0)
        harness.engine.seekTo(5_000)
        assertEquals(5_000L, harness.player.currentPosition)
        assertEquals(5_000L, harness.engine.playbackState.value.positionMs)
        harness.engine.seekTo(-1)
        assertEquals(0L, harness.player.currentPosition)
        assertEquals(0L, harness.engine.playbackState.value.positionMs)
    }

    @Test
    fun `skipToQueueIndex validates bounds and starts playback`() {
        val harness = EngineHarness()
        val t0 = track("t0")
        val t1 = track("t1")
        harness.engine.setQueueAndPlay(listOf(t0, t1), 0)
        harness.player.isPlaying = false

        harness.engine.skipToQueueIndex(1)
        assertEquals(1, harness.player.currentIndex)
        assertEquals(0L, harness.player.currentPosition)
        assertEquals(1, harness.player.played)
        assertTrue(harness.player.isPlaying)

        harness.engine.skipToQueueIndex(-1)
        harness.engine.skipToQueueIndex(2)
        assertEquals(1, harness.player.played)
        assertEquals(1, harness.player.currentIndex)
    }

    @Test
    fun `repeat mode cycles and shuffle toggles the player and state`() {
        val harness = EngineHarness()

        harness.engine.cycleRepeatMode()
        assertEquals(RepeatMode.ONE, harness.engine.playbackState.value.repeatMode)
        assertEquals(Player.REPEAT_MODE_ONE, harness.player.repeatMode)

        harness.engine.cycleRepeatMode()
        assertEquals(RepeatMode.OFF, harness.engine.playbackState.value.repeatMode)
        assertEquals(Player.REPEAT_MODE_OFF, harness.player.repeatMode)

        harness.engine.cycleRepeatMode()
        assertEquals(RepeatMode.ALL, harness.engine.playbackState.value.repeatMode)
        assertEquals(Player.REPEAT_MODE_ALL, harness.player.repeatMode)
        assertEquals(
            listOf(Player.REPEAT_MODE_ONE, Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ALL),
            harness.player.setRepeatModes
        )

        harness.engine.toggleShuffle()
        assertTrue(harness.engine.playbackState.value.shuffleEnabled)
        assertTrue(harness.player.shuffleModeEnabled)
        harness.engine.toggleShuffle()
        assertFalse(harness.engine.playbackState.value.shuffleEnabled)
        assertFalse(harness.player.shuffleModeEnabled)
        assertEquals(listOf(true, false), harness.player.setShuffle)
    }

    @Test
    fun `updateTrackFavorite updates matching queue entries and the current track`() {
        val harness = EngineHarness()
        val a = track("a")
        val b = track("b")
        harness.engine.setQueueAndPlay(listOf(a, b), 0)

        harness.engine.updateTrackFavorite("a", true)
        assertTrue(harness.engine.playbackState.value.queue[0].isFavorite)
        assertFalse(harness.engine.playbackState.value.queue[1].isFavorite)
        assertTrue(harness.engine.playbackState.value.currentTrack!!.isFavorite)

        harness.engine.updateTrackFavorite("b", true)
        assertTrue(harness.engine.playbackState.value.queue[1].isFavorite)
        assertTrue(harness.engine.playbackState.value.currentTrack!!.isFavorite)

        val before = harness.engine.playbackState.value
        harness.engine.updateTrackFavorite("missing", true)
        assertSame(before, harness.engine.playbackState.value)

        harness.engine.updateTrackFavorite("a", false)
        assertFalse(harness.engine.playbackState.value.currentTrack!!.isFavorite)
        assertFalse(harness.engine.playbackState.value.queue[0].isFavorite)
    }

    @Test
    fun `acoustic preset beat glow gapless and replay gain update their targets`() {
        val harness = EngineHarness()

        harness.engine.setAcousticPreset(AcousticPreset.VINYL_WARM)
        assertEquals(AcousticPreset.VINYL_WARM, harness.engine.playbackState.value.acousticPreset)

        harness.engine.setBeatGlowEnabled(false)
        assertFalse(harness.engine.beatProcessor.enabled)
        harness.engine.setBeatGlowEnabled(true)
        assertTrue(harness.engine.beatProcessor.enabled)

        harness.engine.setGaplessEnabled(false)
        assertTrue(harness.player.pauseAtEndOfMediaItems)
        harness.engine.setGaplessEnabled(true)
        assertFalse(harness.player.pauseAtEndOfMediaItems)
        assertEquals(listOf(true, false), harness.player.setPauseAtEnd)

        val gain = track("g", replayGain = -6f)
        harness.engine.setQueueAndPlay(listOf(gain), 0)
        val expected = 10.0.pow(-6.0 / 20.0).toFloat()
        assertEquals(expected, harness.player.volume, 0.001f)

        harness.engine.setReplayGainEnabled(false)
        assertEquals(1.0f, harness.player.volume, 0.0001f)
        harness.engine.setReplayGainEnabled(true)
        assertEquals(expected, harness.player.volume, 0.001f)

        harness.engine.setQueueAndPlay(listOf(track("no-gain")), 0)
        assertEquals(1.0f, harness.player.volume, 0.0001f)
    }

    // endregion

    // region player listener

    @Test
    fun `listener mirrors transitions buffering and playing state`() {
        val harness = EngineHarness()
        val t0 = track("t0", durationMs = 1_000)
        val t1 = track("t1", durationMs = 2_000)
        harness.engine.setQueueAndPlay(listOf(t0, t1), 0)

        harness.player.currentIndex = 1
        harness.listener.onMediaItemTransition(null, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        var state = harness.engine.playbackState.value
        assertEquals(1, state.currentIndex)
        assertEquals(t1, state.currentTrack)
        assertEquals(0L, state.positionMs)
        assertEquals(2_000L, state.durationMs)

        harness.player.currentPosition = 123
        harness.listener.onIsPlayingChanged(true)
        state = harness.engine.playbackState.value
        assertTrue(state.isPlaying)
        assertEquals(123L, state.positionMs)
        assertNotNull(harness.ticker())

        harness.player.currentPosition = 456
        harness.listener.onIsPlayingChanged(false)
        state = harness.engine.playbackState.value
        assertFalse(state.isPlaying)
        assertEquals(456L, state.positionMs)

        harness.player.duration = 5_000
        harness.listener.onPlaybackStateChanged(Player.STATE_BUFFERING)
        state = harness.engine.playbackState.value
        assertTrue(state.isBuffering)
        assertEquals(5_000L, state.durationMs)

        harness.listener.onPlaybackStateChanged(Player.STATE_READY)
        assertFalse(harness.engine.playbackState.value.isBuffering)
    }

    @Test
    fun `player errors skip through the queue and stop after all tracks fail`() {
        val harness = EngineHarness()
        val local = track("t0", title = "Zero")
        val smb = track("t1", title = "One", sourceType = SourceType.SMB)
        val webdav = track("t2", title = "Two", sourceType = SourceType.WEBDAV)
        harness.engine.setQueueAndPlay(listOf(local, smb, webdav), 0)

        harness.listener.onPlayerError(playbackError())
        var event = harness.engine.errorEvents.replayCache.last()
        assertEquals("无法播放《Zero》，已自动跳过", event.message)
        assertEquals("Zero", event.skippedTrackTitle)
        assertEquals(1, harness.player.currentIndex)
        assertEquals(2, harness.player.prepared)
        assertEquals(0, harness.player.paused)

        harness.listener.onPlayerError(playbackError())
        event = harness.engine.errorEvents.replayCache.last()
        assertEquals("NAS 可能处于休眠或网络中断，已自动跳过《One》", event.message)
        assertEquals("One", event.skippedTrackTitle)
        assertEquals(2, harness.player.currentIndex)
        assertEquals(3, harness.player.prepared)
        assertEquals(0, harness.player.paused)

        harness.listener.onPlayerError(playbackError())
        event = harness.engine.errorEvents.replayCache.last()
        assertEquals("无法继续播放，请检查音源后重试", event.message)
        assertNull(event.skippedTrackTitle)
        assertEquals(2, harness.player.currentIndex)
        assertEquals(3, harness.player.prepared)
        assertEquals(1, harness.player.paused)

        harness.listener.onPlayerError(playbackError())
        assertEquals("无法继续播放，请检查音源后重试", harness.engine.errorEvents.replayCache.last().message)
        assertEquals(2, harness.player.paused)

        // A successful play resets the consecutive error budget.
        harness.player.currentIndex = 0
        harness.listener.onIsPlayingChanged(true)
        assertEquals(0, Reflect.getField(harness.engine, "consecutiveErrors"))
        harness.listener.onIsPlayingChanged(false)

        harness.listener.onPlayerError(playbackError())
        event = harness.engine.errorEvents.replayCache.last()
        assertEquals("无法播放《Zero》，已自动跳过", event.message)
        assertEquals(1, harness.player.currentIndex)
    }

    @Test
    fun `player error with an empty queue pauses with the generic message`() {
        val harness = EngineHarness()

        harness.listener.onPlayerError(playbackError())

        val event = harness.engine.errorEvents.replayCache.last()
        assertEquals("无法继续播放，请检查音源后重试", event.message)
        assertNull(event.skippedTrackTitle)
        assertEquals(0, harness.player.prepared)
        assertEquals(1, harness.player.paused)
    }

    @Test
    fun `release cancels the ticker and releases the player`() {
        val harness = EngineHarness()
        harness.listener.onIsPlayingChanged(true)
        val ticker = harness.ticker()
        assertNotNull(ticker)
        assertTrue(ticker!!.isActive)

        harness.engine.release()

        assertEquals(1, harness.player.released)
        assertFalse(ticker.isActive)
    }

    // endregion

    @Test fun gainChangesWithoutPreparingAtTransition() {
        val h = EngineHarness()
        h.engine.setReplayGainMode(ReplayGainMode.ALBUM)
        h.engine.setQueueAndPlay(listOf(track("a").copy(replayGainAlbumDb = -50f), track("b", replayGain = 4f)), 0)
        assertEquals(0.1f, h.player.volume, 0.001f)
        h.player.currentIndex = 1
        h.listener.onMediaItemTransition(null, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        assertEquals(1f, h.player.volume, 0.001f)
        assertEquals(1, h.player.prepared)
    }

    @Test fun clipBoundsAndOpenEnd() {
        val clip = track("a").copy(clipStartMs = 42, clipEndMs = 100).clipConfiguration()
        assertEquals(42L, clip.startPositionMs)
        assertEquals(100L, clip.endPositionMs)
        assertEquals(androidx.media3.common.C.TIME_END_OF_SOURCE, track("b").clipConfiguration().endPositionMs)
    }

}
