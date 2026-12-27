package com.auramusic.tv.core.data.repository

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import com.auramusic.tv.core.audio.datasource.NetworkCredentialProvider
import com.auramusic.tv.core.audio.datasource.NetworkCredentials
import com.auramusic.tv.core.audio.model.AudioTrack
import com.auramusic.tv.core.audio.model.SourceType
import com.auramusic.tv.core.data.db.AlbumSummary
import com.auramusic.tv.core.data.db.AuraDatabase
import com.auramusic.tv.core.data.db.HistoryDao
import com.auramusic.tv.core.data.db.PlaybackHistoryEntity
import com.auramusic.tv.core.data.db.PlaylistDao
import com.auramusic.tv.core.data.db.PlaylistEntity
import com.auramusic.tv.core.data.db.PlaylistTrackCrossRef
import com.auramusic.tv.core.data.db.SourceDao
import com.auramusic.tv.core.data.db.SourceEntity
import com.auramusic.tv.core.data.db.TrackDao
import com.auramusic.tv.core.data.prefs.AppPreferences
import com.auramusic.tv.core.data.scanner.LibrarySyncManager
import com.auramusic.tv.core.data.scanner.SyncTransactionRunner
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MusicRepository @Inject constructor(
    private val database: AuraDatabase,
    private val sourceDao: SourceDao,
    private val trackDao: TrackDao,
    private val playlistDao: PlaylistDao,
    private val historyDao: HistoryDao,
    private val preferences: AppPreferences,
    private val subsonicClient: com.auramusic.tv.core.data.scanner.SubsonicClient,
    val syncManager: LibrarySyncManager
) {
    /**
     * Test seam: local JVM tests cannot build a Room database, so they replace this runner with
     * an inline implementation. Production uses Room's real transaction wrapper.
     */
    internal var transactionRunner: SyncTransactionRunner = object : SyncTransactionRunner {
        override suspend fun <R> run(block: suspend () -> R): R = database.withTransaction(block)
    }

    private val _sourceAddedEvents = MutableSharedFlow<SourceEntity>(extraBufferCapacity = 4)
    val sourceAddedEvents: SharedFlow<SourceEntity> = _sourceAddedEvents.asSharedFlow()

    val sourcesFlow: Flow<List<SourceEntity>> = sourceDao.observeAllSources()

    /** Single-Source Adaptive Subtraction: true only when >= 2 sources are active. */
    val isMultiSourceMode: Flow<Boolean> = sourcesFlow.map { sources ->
        sources.size >= 2
    }

    /**
     * Streams all visible Room tracks mapped to [AudioTrack].
     */
    val allPlayableTracksFlow: Flow<List<AudioTrack>> = trackDao.observeVisibleTracks()
        .map { dbTracks -> dbTracks.map { it.toAudioTrack() } }
        .flowOn(Dispatchers.Default)

    fun observeAlbums(filterSourceId: String? = null): Flow<List<AlbumSummary>> =
        trackDao.observeAlbumSummaries(filterSourceId)

    val recentTracksFlow: Flow<List<AudioTrack>> =
        historyDao.observeRecentTracks(30).map { list -> list.map { it.toAudioTrack() } }

    val favoriteTracksFlow: Flow<List<AudioTrack>> =
        trackDao.observeFavoriteTracks().map { list -> list.map { it.toAudioTrack() } }

    val playlistsFlow: Flow<List<PlaylistEntity>> = playlistDao.observePlaylists()

    suspend fun visibleLibraryRows() = trackDao.observeVisibleTracks().first()

    suspend fun getAlbumTracks(albumName: String): List<AudioTrack> =
        trackDao.getTracksByAlbum(albumName).map { it.toAudioTrack() }

    suspend fun getRandomWalkTracks(limit: Int = 50): List<AudioTrack> =
        trackDao.getRandomTracks(limit).map { it.toAudioTrack() }

    suspend fun searchTracks(query: String): List<AudioTrack> {
        if (query.isBlank()) {
            return trackDao.firstVisibleTracks(60).map { it.toAudioTrack() }
        }
        return trackDao.searchTracks(sqlLikePattern(query)).map { it.toAudioTrack() }
    }

    suspend fun playableTrack(id: String): AudioTrack? =
        trackDao.getTrackById(id)?.takeUnless { it.isOfflineHidden }?.toAudioTrack()

    suspend fun getFoldersForSource(sourceId: String): List<String> =
        trackDao.getFoldersForSource(sourceId)

    suspend fun getTracksInFolder(sourceId: String, folder: String): List<AudioTrack> =
        trackDao.getTracksInFolder(sourceId, folder).map { it.toAudioTrack() }

    suspend fun recordPlay(trackId: String) {
        // Increment playCount atomically instead of replacing the row with playCount=1 every time.
        historyDao.recordPlayHistory(trackId, System.currentTimeMillis())
        // WebDAV stage-2 scraping: playback time is an idle-enough window to enrich pending tags.
        syncManager.enrichOnPlayback(trackId)
    }

    suspend fun toggleFavorite(trackId: String, favorite: Boolean) {
        trackDao.setFavorite(trackId, favorite)
    }

    suspend fun bindUploadedLyrics(trackId: String, lrcContent: String) {
        trackDao.updateEmbeddedLyrics(trackId, lrcContent)
    }

    /** Fetches remote lyrics from Subsonic/Navidrome on demand and caches them into Room. */
    suspend fun fetchAndCacheRemoteLyrics(track: AudioTrack): String? {
        if (track.sourceType != SourceType.SUBSONIC) return null
        val source = sourceDao.getSourceById(track.sourceId) ?: return null
        val songId = track.id.substringAfter("_sub_", "")
        val fetched = subsonicClient.fetchLyrics(source, songId, track.artist, track.title)
        if (!fetched.isNullOrBlank()) {
            trackDao.updateEmbeddedLyrics(track.id, fetched)
        }
        return fetched
    }

    suspend fun saveQueueAsPlaylist(name: String, tracks: List<AudioTrack>): PlaylistEntity {
        val id = "pl_${UUID.randomUUID().toString().take(8)}"
        val playlist = PlaylistEntity(id = id, name = name, coverUri = tracks.firstOrNull()?.coverUri)
        transactionRunner.run {
            playlistDao.upsertPlaylist(playlist)
            playlistDao.insertRefs(tracks.mapIndexed { idx, t -> PlaylistTrackCrossRef(id, t.id, idx) })
        }
        return playlist
    }

    suspend fun deletePlaylist(playlistId: String) {
        transactionRunner.run {
            playlistDao.deleteRefs(playlistId)
            playlistDao.deletePlaylist(playlistId)
        }
    }

    suspend fun getPlaylistTracks(playlistId: String): List<AudioTrack> =
        playlistDao.getTracksForPlaylist(playlistId).map { it.toAudioTrack() }

    suspend fun addAndScanSource(source: SourceEntity): SourceEntity {
        val normalized = com.auramusic.tv.core.data.scanner.SourceUrlNormalizer.normalize(source)
        val persisted = if (normalized.id.isBlank()) {
            normalized.copy(id = "src_${UUID.randomUUID().toString().take(8)}")
        } else {
            normalized
        }
        sourceDao.upsert(persisted)
        _sourceAddedEvents.tryEmit(persisted)
        syncManager.triggerScan(persisted)
        return persisted
    }

    suspend fun deleteSource(sourceId: String) {
        transactionRunner.run {
            trackDao.deleteBySource(sourceId)
            sourceDao.deleteById(sourceId)
        }
    }

    suspend fun loadLastSessionTracks(): Pair<List<AudioTrack>, Pair<Int, Long>>? {
        val settings = preferences.settingsFlow.first()
        if (settings.lastQueueTrackIds.isEmpty()) return null
        val mapById = trackDao.getTracksByIds(settings.lastQueueTrackIds).associateBy { it.id }
        val restored = settings.lastQueueTrackIds.mapNotNull { id ->
            // Offline sources (unplugged USB, sleeping NAS) keep their rows but are hidden from
            // every other queue/browse view; they must not be restored into the active queue.
            mapById[id]?.takeUnless { it.isOfflineHidden }?.toAudioTrack()
        }
        if (restored.isEmpty()) return null
        val restoredIndex = restored.indexOfFirst { it.id == settings.lastTrackId }
        val startIdx = restoredIndex.coerceAtLeast(0)
        // If the saved current track is gone from the restored queue, the saved position belongs
        // to another track and must not be applied to whatever happens to be first.
        val startPositionMs = if (restoredIndex >= 0) {
            settings.lastPositionMs.coerceAtLeast(0L)
        } else {
            0L
        }
        return restored to (startIdx to startPositionMs)
    }
}

@Module
@InstallIn(SingletonComponent::class)
object DataModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): AuraDatabase =
        Room.databaseBuilder(context, AuraDatabase::class.java, "auramusic_tv.db")
            .addMigrations(com.auramusic.tv.core.data.db.MIGRATION_1_2)
            .build()

    @Provides fun provideSourceDao(db: AuraDatabase): SourceDao = db.sourceDao()
    @Provides fun provideTrackDao(db: AuraDatabase): TrackDao = db.trackDao()
    @Provides fun providePlaylistDao(db: AuraDatabase): PlaylistDao = db.playlistDao()
    @Provides fun provideHistoryDao(db: AuraDatabase): HistoryDao = db.historyDao()

    @Provides
    @Singleton
    fun provideOkHttpClient(): OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()

    @Provides
    @Singleton
    fun provideNetworkCredentialProvider(sourceDao: SourceDao): NetworkCredentialProvider =
        NetworkCredentialProvider { sourceId ->
            runBlocking {
                sourceDao.getSourceById(sourceId)?.let { src ->
                    NetworkCredentials(
                        host = src.host,
                        port = src.port,
                        share = src.shareOrRootPath,
                        username = src.username,
                        password = src.password,
                        domain = src.domain
                    )
                }
            }
        }
}

/**
 * Builds a SQL LIKE pattern matching [query] as a literal substring. `%`, `_` and the escape
 * character `\` itself are escaped so user input such as "100%" or "a_b" is not interpreted as
 * a wildcard. Pair with `LIKE :pattern ESCAPE '\'`.
 */
internal fun sqlLikePattern(query: String): String = buildString {
    append('%')
    for (ch in query) {
        if (ch == '\\' || ch == '%' || ch == '_') append('\\')
        append(ch)
    }
    append('%')
}
