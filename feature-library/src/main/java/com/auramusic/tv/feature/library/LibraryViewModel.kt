package com.auramusic.tv.feature.library

import androidx.compose.ui.graphics.Color
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import com.auramusic.tv.core.audio.engine.AuraPlaybackEngine
import com.auramusic.tv.core.audio.model.AudioTrack
import com.auramusic.tv.core.data.db.AlbumSummary
import com.auramusic.tv.core.data.db.PlaylistEntity
import com.auramusic.tv.core.data.db.SourceEntity
import com.auramusic.tv.core.data.repository.MusicRepository
import com.auramusic.tv.core.data.search.searchLibrary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.withContext
import com.auramusic.tv.core.design.components.AmbientPalette
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class TopNavTab(val label: String) {
    LIBRARY("曲库"),
    SEARCH("搜索"),
    RECENT("最近播放"),
    SETTINGS("设置")
}

@OptIn(ExperimentalCoroutinesApi::class)
@UnstableApi
@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val repository: MusicRepository,
    private val playbackEngine: AuraPlaybackEngine
) : ViewModel() {

    /** Test seam: local JVM tests replace scope with an injected scope. */
    internal var testScope: CoroutineScope? = null
    private val scope: CoroutineScope get() = testScope ?: viewModelScope

    val sources: StateFlow<List<SourceEntity>> = repository.sourcesFlow
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Single-Source Adaptive Subtraction: hides source filter pills & source tags when <= 1 source. */
    val isMultiSourceMode: StateFlow<Boolean> = repository.isMultiSourceMode
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), false)

    private val _selectedSourceId = MutableStateFlow<String?>(null)
    val selectedSourceId: StateFlow<String?> = _selectedSourceId.asStateFlow()

    val albums: StateFlow<List<AlbumSummary>> = _selectedSourceId
        .flatMapLatest { srcId -> repository.observeAlbums(srcId) }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val allPlayableTracks: StateFlow<List<AudioTrack>> = repository.allPlayableTracksFlow
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000, replayExpirationMillis = 0), emptyList())

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    val searchResults: StateFlow<List<AudioTrack>> = combine(
        allPlayableTracks,
        _searchQuery
    ) { tracks, query -> tracks to query }.mapLatest { (tracks, query) ->
        withContext(Dispatchers.Default) { searchLibrary(tracks, query) { ensureActive() } }
    }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val recentTracks: StateFlow<List<AudioTrack>> = repository.recentTracksFlow
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val favoriteTracks: StateFlow<List<AudioTrack>> = repository.favoriteTracksFlow
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val playlists: StateFlow<List<PlaylistEntity>> = repository.playlistsFlow
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _focusedPalette = MutableStateFlow(AmbientPalette())
    val focusedPalette: StateFlow<AmbientPalette> = _focusedPalette.asStateFlow()
    private var paletteDebounceJob: Job? = null

    // Album detail track-picker state
    private val _selectedAlbum = MutableStateFlow<AlbumSummary?>(null)
    val selectedAlbum: StateFlow<AlbumSummary?> = _selectedAlbum.asStateFlow()

    private val _selectedAlbumTracks = MutableStateFlow<List<AudioTrack>>(emptyList())
    val selectedAlbumTracks: StateFlow<List<AudioTrack>> = _selectedAlbumTracks.asStateFlow()

    fun appendSearchChar(ch: String) {
        if (ch.isEmpty() || _searchQuery.value.length >= MAX_SEARCH_LENGTH) return
        _searchQuery.value = (_searchQuery.value + ch).take(MAX_SEARCH_LENGTH)
    }

    fun backspaceSearch() {
        val current = _searchQuery.value
        if (current.isNotEmpty()) {
            _searchQuery.value = current.dropLast(1)
        }
    }

    fun clearSearch() {
        _searchQuery.value = ""
    }

    fun selectSourceFilter(sourceId: String?) {
        _selectedSourceId.value = sourceId
    }

    /** Debounced ambient color shift (160ms) so fast D-pad surfing stays locked at 60fps. */
    fun onAlbumFocused(album: AlbumSummary) {
        paletteDebounceJob?.cancel()
        paletteDebounceJob = scope.launch {
            delay(160L)
            val hash = (album.album.hashCode() * 31 + album.artist.hashCode())
            val huePrimary = ((hash and 0xFF) / 255f) * 360f
            val hueSecondary = (huePrimary + 42f) % 360f
            _focusedPalette.value = AmbientPalette(
                primary = Color.hsl(huePrimary, 0.48f, 0.28f),
                secondary = Color.hsl(hueSecondary, 0.42f, 0.20f),
                accent = Color.hsl(huePrimary, 0.62f, 0.46f)
            )
        }
    }

    private var albumJob: Job? = null

    fun openAlbumDetail(album: AlbumSummary) {
        albumJob?.cancel()
        _selectedAlbumTracks.value = emptyList()
        _selectedAlbum.value = album
        albumJob = scope.launch {
            _selectedAlbumTracks.value = repository.getAlbumTracks(album.album)
        }
    }

    fun closeAlbumDetail() {
        albumJob?.cancel()
        _selectedAlbum.value = null
        _selectedAlbumTracks.value = emptyList()
    }

    fun continueListening(onOpenPlayer: () -> Unit) {
        scope.launch {
            if (playbackEngine.playbackState.value.currentTrack != null) {
                playbackEngine.play()
                onOpenPlayer()
                return@launch
            }
            val restored = repository.loadLastSessionTracks()
            if (restored != null) {
                val (tracks, posPair) = restored
                playbackEngine.setQueueAndPlay(tracks, posPair.first, posPair.second, autoPlay = true)
                onOpenPlayer()
            } else {
                randomWalk(onOpenPlayer)
            }
        }
    }

    fun randomWalk(onOpenPlayer: () -> Unit) {
        scope.launch {
            val tracks = repository.getRandomWalkTracks(50)
            if (tracks.isNotEmpty()) {
                playbackEngine.setQueueAndPlay(tracks, 0)
                onOpenPlayer()
            }
        }
    }

    fun playTrackList(tracks: List<AudioTrack>, startIndex: Int, onOpenPlayer: () -> Unit) {
        if (tracks.isEmpty()) return
        playbackEngine.setQueueAndPlay(tracks, startIndex)
        onOpenPlayer()
    }

    fun playPlaylist(playlistId: String, onOpenPlayer: () -> Unit) {
        scope.launch {
            val tracks = repository.getPlaylistTracks(playlistId)
            if (tracks.isNotEmpty()) {
                playbackEngine.setQueueAndPlay(tracks, 0)
                onOpenPlayer()
            }
        }
    }

    fun deletePlaylist(playlistId: String) {
        scope.launch {
            repository.deletePlaylist(playlistId)
        }
    }
}

private const val MAX_SEARCH_LENGTH = 24
