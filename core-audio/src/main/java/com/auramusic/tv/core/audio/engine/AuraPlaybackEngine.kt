package com.auramusic.tv.core.audio.engine

import com.auramusic.tv.core.audio.model.ReplayGainMode
import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.auramusic.tv.core.audio.datasource.NetworkCredentialProvider
import com.auramusic.tv.core.audio.datasource.SmbDataSource
import com.auramusic.tv.core.audio.datasource.WebDavDataSource
import com.auramusic.tv.core.audio.effects.AcousticEffectController
import com.auramusic.tv.core.audio.model.AcousticPreset
import com.auramusic.tv.core.audio.model.AudioTrack
import com.auramusic.tv.core.audio.model.PlaybackErrorEvent
import com.auramusic.tv.core.audio.model.PlaybackState
import com.auramusic.tv.core.audio.model.RepeatMode
import com.auramusic.tv.core.audio.service.AuraMediaSessionService
import com.google.common.util.concurrent.ListenableFuture
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import com.auramusic.tv.core.audio.processor.LowFreqBeatProcessor

@UnstableApi
@Singleton
class AuraPlaybackEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val credentialProvider: NetworkCredentialProvider
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    val beatProcessor = LowFreqBeatProcessor()
    private val effectController = AcousticEffectController()

    /**
     * Test seam: local JVM tests replace MediaItem creation to avoid the Android Uri stub.
     * Production always builds the real MediaItem (URI + artwork key + metadata).
     */
    internal var mediaItemFactory: (AudioTrack) -> MediaItem = { it.toMediaItem() }

    private val _playbackState = MutableStateFlow(PlaybackState(volumePercent = readSystemVolumePercent()))
    val playbackState: StateFlow<PlaybackState> = _playbackState.asStateFlow()

    private val _errorEvents = MutableSharedFlow<PlaybackErrorEvent>(extraBufferCapacity = 8)
    val errorEvents: SharedFlow<PlaybackErrorEvent> = _errorEvents.asSharedFlow()

    private var ticker: Job? = null
    private var consecutiveErrors = 0
    private var replayGainEnabled: Boolean = false
    private var albumGain = false
    private var gaplessEnabled: Boolean = true
    private var currentQueue: MutableList<AudioTrack> = mutableListOf()
    private var sessionController: ListenableFuture<MediaController>? = null

    val exoPlayer: ExoPlayer by lazy { buildExoPlayer() }

    private fun buildExoPlayer(): ExoPlayer {
        val renderersFactory = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setAudioProcessors(arrayOf(beatProcessor))
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .build()
            }
        }.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)

        val defaultFactory = DefaultDataSource.Factory(context, OkHttpDataSource.Factory(okHttpClient))
        val routingFactory = DataSource.Factory {
            RoutingDataSource(
                defaultFactory = defaultFactory,
                smbFactory = { SmbDataSource(credentialProvider) },
                webDavFactory = { WebDavDataSource(okHttpClient, credentialProvider) }
            )
        }

        return ExoPlayer.Builder(context, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(routingFactory))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
            .also { player ->
                player.repeatMode = Player.REPEAT_MODE_ALL
                player.addListener(playerListener)
            }
    }

    private val playerListener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (playWhenReady) connectMediaSession()
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            effectController.attachToSession(audioSessionId)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            ticker?.cancel()
            _playbackState.update {
                it.copy(isPlaying = isPlaying, positionMs = exoPlayer.currentPosition.coerceAtLeast(0L))
            }
            if (isPlaying) {
                consecutiveErrors = 0
                ticker = scope.launch {
                    while (isActive) {
                        delay(150L)
                        val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
                        val dur = exoPlayer.duration.coerceAtLeast(_playbackState.value.currentTrack?.durationMs ?: 0L)
                        _playbackState.update { it.copy(positionMs = pos, durationMs = dur) }
                    }
                }
            }
        }

        override fun onPlaybackStateChanged(state: Int) {
            _playbackState.update {
                it.copy(
                    isBuffering = state == Player.STATE_BUFFERING,
                    durationMs = exoPlayer.duration.coerceAtLeast(0L)
                )
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val idx = exoPlayer.currentMediaItemIndex
            val track = currentQueue.getOrNull(idx)
            applyReplayGainFor(track)
            _playbackState.update {
                it.copy(
                    currentIndex = idx,
                    currentTrack = track,
                    durationMs = track?.durationMs ?: exoPlayer.duration.coerceAtLeast(0L),
                    positionMs = 0L
                )
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val failedTrack = currentQueue.getOrNull(exoPlayer.currentMediaItemIndex)
            // Repeat-all reports a next item even after every source has failed.
            consecutiveErrors++
            val skip = consecutiveErrors < currentQueue.size && exoPlayer.hasNextMediaItem()
            val msg = when {
                !skip -> "无法继续播放，请检查音源后重试"
                failedTrack?.sourceType?.name == "SMB" || failedTrack?.sourceType?.name == "WEBDAV" ->
                    "NAS 可能处于休眠或网络中断，已自动跳过《${failedTrack.title}》"
                else ->
                    "无法播放《${failedTrack?.title ?: "未知曲目"}》，已自动跳过"
            }
            // Only report a skipped title when we actually advanced; on the final pause the
            // track was not skipped (telemetry keys off this field).
            _errorEvents.tryEmit(
                PlaybackErrorEvent(
                    message = msg,
                    skippedTrackTitle = if (skip) failedTrack?.title else null
                )
            )

            if (skip) {
                exoPlayer.seekToNextMediaItem()
                exoPlayer.prepare()
            } else {
                exoPlayer.pause()
            }
        }
    }

    fun setQueueAndPlay(tracks: List<AudioTrack>, startIndex: Int = 0, startPositionMs: Long = 0L, autoPlay: Boolean = true) {
        if (tracks.isEmpty()) return
        val safeIndex = startIndex.coerceIn(0, tracks.lastIndex)
        val current = tracks[safeIndex]
        // A restored/seek position may be stale or negative. Keep it inside the track so the
        // player and the UI state never start at an invalid position. Unknown duration (0) only
        // clamps the lower bound, preserving a valid forward seek.
        val safePositionMs = if (current.durationMs > 0L) {
            startPositionMs.coerceIn(0L, current.durationMs)
        } else {
            startPositionMs.coerceAtLeast(0L)
        }
        consecutiveErrors = 0
        currentQueue = tracks.toMutableList()

        val mediaItems = tracks.map { mediaItemFactory(it) }
        exoPlayer.setMediaItems(mediaItems, safeIndex, safePositionMs)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = autoPlay

        applyReplayGainFor(current)
        _playbackState.update {
            it.copy(
                queue = tracks.toList(),
                currentIndex = safeIndex,
                currentTrack = current,
                positionMs = safePositionMs,
                durationMs = current.durationMs
            )
        }
    }

    fun enqueueGroupNext(tracks: List<AudioTrack>) {
        if (tracks.isEmpty()) return
        if (currentQueue.isEmpty()) return setQueueAndPlay(tracks, 0)
        val index = (exoPlayer.currentMediaItemIndex + 1).coerceIn(0, currentQueue.size)
        val items = tracks.map(mediaItemFactory)
        currentQueue.addAll(index, tracks)
        exoPlayer.addMediaItems(index, items)
        _playbackState.update { it.copy(queue = currentQueue.toList()) }
    }

    fun enqueueNext(track: AudioTrack) {
        if (currentQueue.isEmpty()) {
            setQueueAndPlay(listOf(track), 0)
            return
        }
        val insertIdx = (exoPlayer.currentMediaItemIndex + 1).coerceAtMost(currentQueue.size)
        currentQueue.add(insertIdx, track)
        exoPlayer.addMediaItem(insertIdx, mediaItemFactory(track))
        _playbackState.update { it.copy(queue = currentQueue.toList()) }
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        if (fromIndex !in currentQueue.indices || toIndex !in currentQueue.indices || fromIndex == toIndex) return
        val item = currentQueue.removeAt(fromIndex)
        currentQueue.add(toIndex, item)
        exoPlayer.moveMediaItem(fromIndex, toIndex)
        _playbackState.update {
            it.copy(
                queue = currentQueue.toList(),
                currentIndex = exoPlayer.currentMediaItemIndex
            )
        }
    }

    fun removeFromQueue(index: Int) {
        if (index !in currentQueue.indices) return
        currentQueue.removeAt(index)
        exoPlayer.removeMediaItem(index)
        if (currentQueue.isEmpty()) {
            // ExoPlayer reports currentMediaItemIndex=0 for an empty playlist; align the terminal
            // state with clearQueue instead of leaving a phantom index/duration and a live ticker.
            ticker?.cancel()
            ticker = null
            _playbackState.update {
                it.copy(
                    queue = emptyList(),
                    currentIndex = -1,
                    currentTrack = null,
                    isPlaying = false,
                    isBuffering = false,
                    positionMs = 0L,
                    durationMs = 0L
                )
            }
            return
        }
        val newIdx = exoPlayer.currentMediaItemIndex.coerceIn(0, currentQueue.lastIndex)
        _playbackState.update {
            it.copy(
                queue = currentQueue.toList(),
                currentIndex = newIdx,
                currentTrack = currentQueue.getOrNull(newIdx)
            )
        }
    }

    fun clearQueue() {
        ticker?.cancel()
        ticker = null
        currentQueue.clear()
        exoPlayer.clearMediaItems()
        _playbackState.update {
            it.copy(
                queue = emptyList(),
                currentIndex = -1,
                currentTrack = null,
                isPlaying = false,
                isBuffering = false,
                positionMs = 0L,
                durationMs = 0L
            )
        }
    }

    fun togglePlayPause() {
        if (exoPlayer.isPlaying) exoPlayer.pause() else play()
    }

    fun play() {
        if (exoPlayer.playerError != null) {
            consecutiveErrors = 0
            exoPlayer.prepare()
        }
        exoPlayer.play()
    }
    fun pause() = exoPlayer.pause()

    fun next() {
        if (exoPlayer.hasNextMediaItem()) {
            exoPlayer.seekToNextMediaItem()
        } else if (currentQueue.isNotEmpty()) {
            exoPlayer.seekTo(0, 0L)
        }
    }

    fun previous() {
        if (exoPlayer.currentPosition > 3_500L) {
            exoPlayer.seekTo(0L)
        } else if (exoPlayer.hasPreviousMediaItem()) {
            exoPlayer.seekToPreviousMediaItem()
        }
    }

    fun seekTo(positionMs: Long) {
        val durationMs = _playbackState.value.durationMs
        // When the duration is still unknown (e.g. a WebDAV track before metadata arrives) a
        // seek must not be collapsed to 0; only the lower bound is enforced.
        val clamped = if (durationMs > 0L) {
            positionMs.coerceIn(0L, durationMs)
        } else {
            positionMs.coerceAtLeast(0L)
        }
        exoPlayer.seekTo(clamped)
        _playbackState.update { it.copy(positionMs = clamped) }
    }

    fun seekBy(deltaMs: Long) {
        seekTo(exoPlayer.currentPosition + deltaMs)
    }

    fun skipToQueueIndex(index: Int) {
        if (index in currentQueue.indices) {
            exoPlayer.seekTo(index, 0L)
            play()
        }
    }

    fun cycleRepeatMode() {
        val nextMode = when (_playbackState.value.repeatMode) {
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
            RepeatMode.OFF -> RepeatMode.ALL
        }
        exoPlayer.repeatMode = when (nextMode) {
            RepeatMode.OFF -> Player.REPEAT_MODE_OFF
            RepeatMode.ALL -> Player.REPEAT_MODE_ALL
            RepeatMode.ONE -> Player.REPEAT_MODE_ONE
        }
        _playbackState.update { it.copy(repeatMode = nextMode) }
    }

    fun toggleShuffle() {
        val next = !_playbackState.value.shuffleEnabled
        exoPlayer.shuffleModeEnabled = next
        _playbackState.update { it.copy(shuffleEnabled = next) }
    }

    fun updateTrackFavorite(trackId: String, isFavorite: Boolean) {
        var changed = false
        for (i in currentQueue.indices) {
            if (currentQueue[i].id == trackId && currentQueue[i].isFavorite != isFavorite) {
                currentQueue[i] = currentQueue[i].copy(isFavorite = isFavorite)
                changed = true
            }
        }
        _playbackState.update { state ->
            val updatedCurrent = if (state.currentTrack?.id == trackId) {
                state.currentTrack.copy(isFavorite = isFavorite)
            } else {
                state.currentTrack
            }
            if (changed || updatedCurrent != state.currentTrack) {
                state.copy(
                    queue = currentQueue.toList(),
                    currentTrack = updatedCurrent
                )
            } else {
                state
            }
        }
    }

    fun setAcousticPreset(preset: AcousticPreset) {
        effectController.applyPreset(preset)
        _playbackState.update { it.copy(acousticPreset = preset) }
    }

    fun setReplayGainEnabled(enabled: Boolean) {
        setReplayGainMode(if (enabled) ReplayGainMode.TRACK else ReplayGainMode.OFF)
    }

    fun setReplayGainMode(mode: ReplayGainMode) {
        replayGainEnabled = mode != ReplayGainMode.OFF
        albumGain = mode == ReplayGainMode.ALBUM
        applyReplayGainFor(_playbackState.value.currentTrack)
    }

    fun setGaplessEnabled(enabled: Boolean) {
        gaplessEnabled = enabled
        exoPlayer.pauseAtEndOfMediaItems = !enabled
    }

    fun setBeatGlowEnabled(enabled: Boolean) {
        beatProcessor.enabled = enabled
    }

    fun setVolumePercent(percent: Int) {
        val clamped = percent.coerceIn(0, 100)
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val target = ((clamped / 100f) * maxVol).toInt().coerceIn(0, maxVol)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        _playbackState.update { it.copy(volumePercent = clamped) }
    }

    private fun readSystemVolumePercent(): Int {
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        return ((curVol.toFloat() / maxVol) * 100f).toInt().coerceIn(0, 100)
    }

    private fun applyReplayGainFor(track: AudioTrack?) {
        val db = (if (albumGain) track?.replayGainAlbumDb else null) ?: track?.replayGainTrackDb
        exoPlayer.volume = if (replayGainEnabled && db != null && db.isFinite()) {
            Math.pow(10.0, db / 20.0).toFloat().coerceIn(0.1f, 1f)
        } else 1f
    }

    private fun AudioTrack.toMediaItem(): MediaItem {
        val coverSource = coverUri?.takeIf(String::isNotBlank)
        // LocalConfiguration.tag stays in this process. Session metadata carries only the key.
        val artworkKey = coverSource?.let {
            Uri.fromParts("lunaglass-artwork", UUID.randomUUID().toString(), null)
        }
        return MediaItem.Builder()
            .setMediaId(id)
            .setClippingConfiguration(clipConfiguration())
            .setUri(Uri.parse(streamUri))
            .setTag(coverSource)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist(artist)
                    .setAlbumTitle(album)
                    .setArtworkUri(artworkKey)
                    .build()
            )
            .build()
    }

    private fun connectMediaSession() {
        if (sessionController != null) return
        val token = SessionToken(context, ComponentName(context, AuraMediaSessionService::class.java))
        val pending = MediaController.Builder(context, token).buildAsync()
        sessionController = pending
        pending.addListener({
            if (sessionController === pending && runCatching { pending.get() }.isFailure) {
                sessionController = null
            }
        }, ContextCompat.getMainExecutor(context))
    }

    fun release() {
        ticker?.cancel()
        sessionController?.let(MediaController::releaseFuture)
        sessionController = null
        effectController.release()
        exoPlayer.release()
    }
}

/**
 * Routes smb:// to SmbDataSource, webdav:// to WebDavDataSource, and everything else to DefaultDataSource.
 */
@UnstableApi
internal class RoutingDataSource(
    private val defaultFactory: DataSource.Factory,
    private val smbFactory: () -> DataSource,
    private val webDavFactory: () -> DataSource
) : DataSource {

    private var active: DataSource? = null
    private val listeners = mutableListOf<androidx.media3.datasource.TransferListener>()

    override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {
        listeners.add(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val ds = when (dataSpec.uri.scheme?.lowercase()) {
            "smb" -> smbFactory()
            "webdav" -> webDavFactory()
            else -> defaultFactory.createDataSource()
        }
        listeners.forEach { ds.addTransferListener(it) }
        active = ds
        return ds.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        active?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

    override fun getUri(): Uri? = active?.uri

    override fun close() {
        active?.close()
        active = null
    }
}

internal fun AudioTrack.clipConfiguration(): MediaItem.ClippingConfiguration =
    MediaItem.ClippingConfiguration.Builder().apply {
        val start = clipStartMs.coerceAtLeast(0)
        setStartPositionMs(start)
        if (clipEndMs > start) setEndPositionMs(clipEndMs)
    }.build()
