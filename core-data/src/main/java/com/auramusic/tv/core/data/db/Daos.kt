package com.auramusic.tv.core.data.db

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SourceDao {
    @Query("SELECT * FROM sources ORDER BY lastSyncedAt DESC")
    fun observeAllSources(): Flow<List<SourceEntity>>

    @Query("SELECT * FROM sources")
    suspend fun getAllSources(): List<SourceEntity>

    @Query("SELECT * FROM sources WHERE id = :sourceId LIMIT 1")
    suspend fun getSourceById(sourceId: String): SourceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(source: SourceEntity)

    @Query("UPDATE sources SET isOnline = :isOnline WHERE id = :sourceId")
    suspend fun setOnlineStatus(sourceId: String, isOnline: Boolean)

    @Query("UPDATE sources SET trackCount = :count, lastSyncedAt = :syncedAt, isOnline = 1 WHERE id = :sourceId")
    suspend fun updateSyncStats(sourceId: String, count: Int, syncedAt: Long)

    @Query("DELETE FROM sources WHERE id = :sourceId")
    suspend fun deleteById(sourceId: String)
}

@Dao
interface TrackDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(tracks: List<TrackEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(track: TrackEntity)

    @Query("SELECT * FROM tracks WHERE isOfflineHidden = 0 ORDER BY album ASC, filePath ASC")
    fun observeVisibleTracks(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE isOfflineHidden = 0 ORDER BY album ASC, filePath ASC LIMIT :limit")
    suspend fun firstVisibleTracks(limit: Int): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE isOfflineHidden = 0 ORDER BY addedAt DESC")
    fun pagingVisibleTracks(): PagingSource<Int, TrackEntity>

    @Query(
        """
        SELECT album, artist, MIN(coverUri) AS coverUri, COUNT(*) AS trackCount,
               MAX(codec) AS codec, MIN(sourceType) AS sourceType, MIN(id) AS firstTrackId
        FROM tracks
        WHERE isOfflineHidden = 0 AND (:sourceId IS NULL OR sourceId = :sourceId)
        GROUP BY album, artist
        ORDER BY album ASC
        """
    )
    fun observeAlbumSummaries(sourceId: String? = null): Flow<List<AlbumSummary>>

    @Query("SELECT * FROM tracks WHERE isOfflineHidden = 0 AND album = :album ORDER BY filePath ASC")
    suspend fun getTracksByAlbum(album: String): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE isOfflineHidden = 0 AND sourceId = :sourceId AND parentFolder = :folder ORDER BY filePath ASC")
    suspend fun getTracksInFolder(sourceId: String, folder: String): List<TrackEntity>

    @Query("SELECT DISTINCT parentFolder FROM tracks WHERE isOfflineHidden = 0 AND sourceId = :sourceId ORDER BY parentFolder ASC")
    suspend fun getFoldersForSource(sourceId: String): List<String>

    /**
     * [pattern] is a complete LIKE pattern (already wrapped in `%`) whose `%`, `_` and `\` are
     * escaped with a backslash; see `sqlLikePattern` in MusicRepository.
     */
    @Query("SELECT * FROM tracks WHERE isOfflineHidden = 0 AND (title LIKE :pattern ESCAPE '\\' OR artist LIKE :pattern ESCAPE '\\' OR album LIKE :pattern ESCAPE '\\') LIMIT 100")
    suspend fun searchTracks(pattern: String): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE id IN (:ids)")
    suspend fun getTracksByIds(ids: List<String>): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE id = :id LIMIT 1")
    suspend fun getTrackById(id: String): TrackEntity?

    @Query("SELECT * FROM tracks WHERE isOfflineHidden = 0 ORDER BY RANDOM() LIMIT :limit")
    suspend fun getRandomTracks(limit: Int = 50): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE isOfflineHidden = 0 AND isFavorite = 1 ORDER BY addedAt DESC")
    fun observeFavoriteTracks(): Flow<List<TrackEntity>>

    @Query("UPDATE tracks SET isFavorite = :isFavorite WHERE id = :trackId")
    suspend fun setFavorite(trackId: String, isFavorite: Boolean)

    @Query("UPDATE tracks SET embeddedLyrics = :lrcContent WHERE id = :trackId")
    suspend fun updateEmbeddedLyrics(trackId: String, lrcContent: String)

    /** Offline soft-hide: never wipes cached metadata when USB is unplugged or NAS sleeps. */
    @Query("UPDATE tracks SET isOfflineHidden = :hidden WHERE sourceId = :sourceId AND isOfflineHidden != :hidden")
    suspend fun setSourceOfflineHidden(sourceId: String, hidden: Boolean)

    @Query("SELECT COUNT(*) FROM tracks WHERE sourceId = :sourceId AND isOfflineHidden = 0")
    suspend fun countVisibleBySource(sourceId: String): Int

    @Query("""SELECT * FROM tracks WHERE sourceId = :sourceId AND filePath > :afterPath
        AND tagsEnriched = 0 AND isOfflineHidden = 0 ORDER BY filePath LIMIT :limit""")
    suspend fun getUnenrichedTracks(sourceId: String, afterPath: String, limit: Int): List<TrackEntity>

    // Never replace an entire stale row after network I/O. A source may have been removed
    // or the user may have changed favorites or uploaded lyrics while the request ran.
    @Query("""UPDATE tracks SET title=:title, artist=:artist, album=:album, durationMs=:duration,
        bitDepth=:depth, sampleRateHz=:rate, tagsEnriched=1,
        replayGainTrackDb=:trackGain, replayGainAlbumDb=:albumGain
        WHERE id=:id AND filePath=:path AND tagsEnriched=0 AND isOfflineHidden=0""")
    suspend fun updateTags(id: String, path: String, title: String, artist: String, album: String,
                           duration: Long, depth: Int, rate: Int,
                           trackGain: Float? = null, albumGain: Float? = null): Int

    @Query("DELETE FROM tracks WHERE sourceId = :sourceId")
    suspend fun deleteBySource(sourceId: String)
}

@Dao
interface PlaylistDao {
    @Query("SELECT * FROM playlists ORDER BY createdAt DESC")
    fun observePlaylists(): Flow<List<PlaylistEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPlaylist(playlist: PlaylistEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRefs(refs: List<PlaylistTrackCrossRef>)

    @Query(
        """
        SELECT t.* FROM tracks t
        INNER JOIN playlist_tracks pt ON t.id = pt.trackId
        WHERE pt.playlistId = :playlistId AND t.isOfflineHidden = 0
        ORDER BY pt.sortOrder ASC
        """
    )
    suspend fun getTracksForPlaylist(playlistId: String): List<TrackEntity>

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :playlistId")
    suspend fun deleteRefs(playlistId: String)

    @Query("DELETE FROM playlists WHERE id = :playlistId")
    suspend fun deletePlaylist(playlistId: String)
}

@Dao
interface HistoryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertHistory(entry: PlaybackHistoryEntity)

    /**
     * Records one play atomically: inserts playCount=1 for a new track and increments the existing
     * count otherwise. A single statement avoids a read-modify-write race between concurrent plays
     * and works on the SQLite versions shipped with minSdk 26 (no UPSERT syntax required).
     */
    @Query(
        "INSERT OR REPLACE INTO playback_history (trackId, playedAt, playCount) " +
            "VALUES (:trackId, :playedAt, COALESCE((SELECT playCount FROM playback_history WHERE trackId = :trackId), 0) + 1)"
    )
    suspend fun recordPlayHistory(trackId: String, playedAt: Long)

    @Query(
        """
        SELECT t.* FROM tracks t
        INNER JOIN playback_history h ON t.id = h.trackId
        WHERE t.isOfflineHidden = 0
        ORDER BY h.playedAt DESC
        LIMIT :limit
        """
    )
    fun observeRecentTracks(limit: Int = 30): Flow<List<TrackEntity>>
}
