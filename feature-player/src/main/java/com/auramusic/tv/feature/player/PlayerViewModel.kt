package com.auramusic.tv.feature.player

import androidx.compose.ui.graphics.Color
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import com.auramusic.tv.core.audio.engine.AuraPlaybackEngine
import com.auramusic.tv.core.audio.lyrics.LrcParser
import com.auramusic.tv.core.audio.model.AcousticPreset
import com.auramusic.tv.core.audio.model.AudioTrack
import com.auramusic.tv.core.audio.model.LyricLine
import com.auramusic.tv.core.audio.model.PlaybackState
import com.auramusic.tv.core.audio.model.SourceType
import com.auramusic.tv.core.data.prefs.AppPreferences
import com.auramusic.tv.core.data.prefs.UserSettings
import com.auramusic.tv.core.data.repository.MusicRepository
import com.auramusic.tv.core.design.components.AmbientPalette
import com.auramusic.tv.core.webserver.AuraWebServer
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

enum class PlayerDrawerTab(val label: String) {
    QUEUE("播放队列"),
    ACOUSTIC("音效"),
    QUICK_SETTINGS("快捷设置")
}

@UnstableApi
@HiltViewModel
class PlayerViewModel @Inject constructor(
    val playbackEngine: AuraPlaybackEngine,
    private val repository: MusicRepository,
    private val preferences: AppPreferences,
    private val webServer: AuraWebServer
) : ViewModel() {

    /** Test seam: local JVM tests replace scope with an injected scope. */
    internal var testScope: CoroutineScope? = null
    private val scope: CoroutineScope get() = testScope ?: viewModelScope

    val playbackState: StateFlow<PlaybackState> = playbackEngine.playbackState
    val beatEnergy: StateFlow<Float> = playbackEngine.beatProcessor.beatEnergy
    val pairingUrl: StateFlow<String> = webServer.pairingUrl

    val settings: StateFlow<UserSettings> = preferences.settingsFlow.stateIn(
        scope,
        SharingStarted.WhileSubscribed(5_000),
        UserSettings()
    )

    private val _lyrics = MutableStateFlow<List<LyricLine>>(emptyList())
    val lyrics: StateFlow<List<LyricLine>> = _lyrics.asStateFlow()

    val activeLyricIndex: StateFlow<Int> = combine(
        _lyrics,
        playbackState,
        settings
    ) { lines, state, cfg ->
        LrcParser.findActiveIndex(lines, state.positionMs, cfg.lyricOffsetMs)
    }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), -1)

    private val _ambientPalette = MutableStateFlow(AmbientPalette())
    val ambientPalette: StateFlow<AmbientPalette> = _ambientPalette.asStateFlow()

    private val _isImmersive = MutableStateFlow(false)
    val isImmersive: StateFlow<Boolean> = _isImmersive.asStateFlow()

    private val _isDrawerOpen = MutableStateFlow(false)
    val isDrawerOpen: StateFlow<Boolean> = _isDrawerOpen.asStateFlow()

    private val _drawerTab = MutableStateFlow(PlayerDrawerTab.QUEUE)
    val drawerTab: StateFlow<PlayerDrawerTab> = _drawerTab.asStateFlow()

    private val _sleepTimerMinutes = MutableStateFlow<Int?>(null)
    val sleepTimerMinutes: StateFlow<Int?> = _sleepTimerMinutes.asStateFlow()

    private val _queueActionMessage = MutableStateFlow<String?>(null)
    val queueActionMessage: StateFlow<String?> = _queueActionMessage.asStateFlow()

    private var immersiveJob: Job? = null
    private var sleepJob: Job? = null
    private var lyricsFetchJob: Job? = null

    init {
        observeTrackChanges()
        observePauseAndPeriodicPersistence()
        observeRemoteImmersiveToggle()
        resetImmersiveTimer()
    }

    private fun observeTrackChanges() {
        scope.launch {
            playbackState
                .distinctUntilChangedBy { it.currentTrack?.id }
                .collect { state ->
                    lyricsFetchJob?.cancel()
                    _lyrics.value = emptyList()
                    val track = state.currentTrack ?: return@collect
                    _ambientPalette.value = AmbientPalette(
                        primary = Color(track.fallbackPrimaryColor),
                        secondary = Color(track.fallbackSecondaryColor),
                        accent = Color(track.fallbackAccentColor)
                    )
                    loadLyricsFor(track)
                    repository.recordPlay(track.id)
                    preferences.saveLastPlaybackSession(state)
                }
        }
    }

    /**
     * Persists playback position whenever the user pauses AND every 10 seconds while playing,
     * so "继续聆听" accurately resumes from where the user left off instead of 0:00.
     */
    private fun observePauseAndPeriodicPersistence() {
        scope.launch {
            playbackState
                .distinctUntilChangedBy { it.isPlaying }
                .collect { state ->
                    if (!state.isPlaying && state.currentTrack != null) {
                        saveStateSnapshot(state)
                    }
                }
        }
        scope.launch {
            while (isActive) {
                delay(10_000L)
                val state = playbackState.value
                if (state.isPlaying && state.currentTrack != null) {
                    saveStateSnapshot(state)
                }
            }
        }
    }

    fun persistCurrentPosition() {
        val state = playbackState.value
        if (state.currentTrack != null) {
            scope.launch { saveStateSnapshot(state) }
        }
    }

    private suspend fun saveStateSnapshot(state: PlaybackState) {
        preferences.saveLastPlaybackSession(state)
    }

    private fun observeRemoteImmersiveToggle() {
        scope.launch {
            webServer.remoteImmersiveToggle.collect {
                if (_isImmersive.value) {
                    onUserInteraction()
                } else if (!_isDrawerOpen.value) {
                    _isImmersive.value = true
                }
            }
        }
    }

    private fun loadLyricsFor(track: AudioTrack) {
        lyricsFetchJob = scope.launch {
            val parsed = withContext(Dispatchers.IO) {
                // An empty (but non-null) embeddedLyrics must not shadow a valid lyricUri file.
                val raw = track.embeddedLyrics?.takeIf { it.isNotBlank() } ?: track.lyricUri?.let { uri ->
                    runCatching { File(URI(uri)).readText() }.getOrNull()
                }
                val local = LrcParser.parse(raw)
                if (local.isEmpty() && track.sourceType == SourceType.SUBSONIC) {
                    LrcParser.parse(repository.fetchAndCacheRemoteLyrics(track))
                } else local
            }
            if (playbackState.value.currentTrack?.id == track.id) _lyrics.value = parsed
        }
    }

    fun updatePalette(palette: AmbientPalette) {
        _ambientPalette.value = palette
    }

    /** Called on any D-pad key event: wakes UI in 220ms and restarts 12–15s immersive timer. */
    fun onUserInteraction() {
        _isImmersive.value = false
        resetImmersiveTimer()
    }

    fun resetImmersiveTimer(timeoutOverrideSec: Int? = null) {
        immersiveJob?.cancel()
        if (_isDrawerOpen.value) return
        immersiveJob = scope.launch {
            // `settings` is a WhileSubscribed StateFlow whose initial value is the default
            // UserSettings (15s), so read the persisted value directly for the first timer.
            val timeoutSec = timeoutOverrideSec
                ?: try {
                    preferences.settingsFlow.first().immersiveTimeoutSec
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                ?: settings.value.immersiveTimeoutSec
            delay(timeoutSec.coerceIn(12, 60) * 1000L)
            if (!_isDrawerOpen.value) {
                _isImmersive.value = true
            }
        }
    }

    fun openDrawer(tab: PlayerDrawerTab = PlayerDrawerTab.QUEUE) {
        _drawerTab.value = tab
        _isDrawerOpen.value = true
        _isImmersive.value = false
        immersiveJob?.cancel()
    }

    fun closeDrawer() {
        _isDrawerOpen.value = false
        _queueActionMessage.value = null
        resetImmersiveTimer()
    }

    fun selectDrawerTab(tab: PlayerDrawerTab) {
        _drawerTab.value = tab
    }

    fun toggleFavoriteCurrent() {
        val track = playbackState.value.currentTrack ?: return
        val nextFav = !track.isFavorite
        playbackEngine.updateTrackFavorite(track.id, nextFav)
        scope.launch {
            repository.toggleFavorite(track.id, nextFav)
        }
    }

    /** Focus-to-preview acoustic preset without persisting until OK locks it. */
    fun previewAcousticPreset(preset: AcousticPreset) {
        playbackEngine.setAcousticPreset(preset)
    }

    fun lockAcousticPreset(preset: AcousticPreset) {
        playbackEngine.setAcousticPreset(preset)
        scope.launch { preferences.setAcousticPreset(preset) }
    }

    fun cycleReplayGain() {
        val mode = settings.value.replayGainMode.next()
        playbackEngine.setReplayGainMode(mode)
        scope.launch { preferences.setReplayGainMode(mode) }
    }

    fun toggleBeatGlow() {
        val next = !settings.value.beatGlowEnabled
        playbackEngine.setBeatGlowEnabled(next && !settings.value.performanceMode)
        scope.launch { preferences.setBeatGlowEnabled(next) }
    }

    fun cycleImmersiveTimeout() {
        val next = nextImmersiveTimeoutSec(settings.value.immersiveTimeoutSec)
        scope.launch { preferences.setImmersiveTimeoutSec(next) }
        // The StateFlow still holds the old value until DataStore emits, so pass the new timeout.
        resetImmersiveTimer(next)
    }

    fun cycleSleepTimer() {
        val next = nextSleepTimerMinutes(_sleepTimerMinutes.value)
        _sleepTimerMinutes.value = next
        sleepJob?.cancel()
        if (next != null) {
            sleepJob = scope.launch {
                delay(next * 60_000L)
                playbackEngine.pause()
                _sleepTimerMinutes.value = null
            }
        }
    }

    fun saveCurrentQueueAsPlaylist() {
        val queue = playbackState.value.queue
        if (queue.isEmpty()) return
        val stamp = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date())
        val name = "客厅歌单 · $stamp"
        scope.launch {
            repository.saveQueueAsPlaylist(name, queue)
            _queueActionMessage.value = "已保存《$name》（${queue.size} 首）"
            delay(2500L)
            _queueActionMessage.value = null
        }
    }
}

/** 12s → 15s → 30s → 12s; any unexpected value falls back to 12s. */
internal fun nextImmersiveTimeoutSec(current: Int): Int = when (current) {
    12 -> 15
    15 -> 30
    else -> 12
}

/** Sleep timer cycle: off → 15 → 30 → 60 → off. */
internal fun nextSleepTimerMinutes(current: Int?): Int? = when (current) {
    null -> 15
    15 -> 30
    30 -> 60
    else -> null
}
