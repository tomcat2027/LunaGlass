package com.auramusic.tv.core.data.scanner

import androidx.paging.PagingSource
import androidx.room.DatabaseConfiguration
import androidx.room.InvalidationTracker
import androidx.sqlite.db.SupportSQLiteOpenHelper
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
import com.auramusic.tv.core.data.db.TrackEntity
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Tests for [LibrarySyncManager]'s orchestration logic using in-memory fake DAOs, an inline
 * transaction runner and a fake Subsonic HTTP server. Room itself cannot be built in a local JVM
 * unit test, so [LibrarySyncManager.transactionRunner] and an Unstable-allocated [LocalScanner]
 * (never invoked for SUBSONIC sources) are used as test seams.
 */
class LibrarySyncManagerTest {

    @get:Rule
    val temp = TemporaryFolder()

    // region fakes

    private class FakeSourceDao : SourceDao {
        val sources = ConcurrentHashMap<String, SourceEntity>()
        val onlineStatusUpdates = CopyOnWriteArrayList<Pair<String, Boolean>>()
        val syncStats = CopyOnWriteArrayList<Triple<String, Int, Long>>()
        val getSourceByIdCalls = AtomicInteger()

        override fun observeAllSources(): Flow<List<SourceEntity>> = error("unused")
        override suspend fun getAllSources(): List<SourceEntity> = sources.values.toList()
        override suspend fun getSourceById(sourceId: String): SourceEntity? {
            getSourceByIdCalls.incrementAndGet()
            return sources[sourceId]
        }
        override suspend fun upsert(source: SourceEntity) {
            sources[source.id] = source
        }
        override suspend fun setOnlineStatus(sourceId: String, isOnline: Boolean) {
            onlineStatusUpdates += sourceId to isOnline
            sources[sourceId]?.let { sources[sourceId] = it.copy(isOnline = isOnline) }
        }
        override suspend fun updateSyncStats(sourceId: String, count: Int, syncedAt: Long) {
            syncStats += Triple(sourceId, count, syncedAt)
            sources[sourceId]?.let {
                sources[sourceId] = it.copy(trackCount = count, lastSyncedAt = syncedAt, isOnline = true)
            }
        }
        override suspend fun deleteById(sourceId: String) {
            sources.remove(sourceId)
        }
    }

    private class FakeTrackDao : TrackDao {
        val tracks = ConcurrentHashMap<String, TrackEntity>()
        val upsertedBatches = CopyOnWriteArrayList<List<TrackEntity>>()
        val offlineHiddenUpdates = CopyOnWriteArrayList<Pair<String, Boolean>>()
        val unenrichedQueries = CopyOnWriteArrayList<Triple<String, String, Int>>()
        var failUpsert: Throwable? = null

        override suspend fun upsertAll(tracks: List<TrackEntity>) {
            failUpsert?.let { throw it }
            upsertedBatches += tracks
            tracks.forEach { this.tracks[it.id] = it }
        }
        override suspend fun upsert(track: TrackEntity) {
            tracks[track.id] = track
        }
        override fun observeVisibleTracks(): Flow<List<TrackEntity>> = error("unused")
        override suspend fun firstVisibleTracks(limit: Int): List<TrackEntity> = error("unused")
        override fun pagingVisibleTracks(): PagingSource<Int, TrackEntity> = error("unused")
        override fun observeAlbumSummaries(sourceId: String?): Flow<List<AlbumSummary>> = error("unused")
        override suspend fun getTracksByAlbum(album: String): List<TrackEntity> = error("unused")
        override suspend fun getTracksInFolder(sourceId: String, folder: String): List<TrackEntity> = error("unused")
        override suspend fun getFoldersForSource(sourceId: String): List<String> = error("unused")
        override suspend fun searchTracks(query: String): List<TrackEntity> = error("unused")
        override suspend fun getTracksByIds(ids: List<String>): List<TrackEntity> =
            ids.mapNotNull { tracks[it] }
        override suspend fun getTrackById(id: String): TrackEntity? = tracks[id]
        override suspend fun getRandomTracks(limit: Int): List<TrackEntity> = error("unused")
        override fun observeFavoriteTracks(): Flow<List<TrackEntity>> = error("unused")
        override suspend fun setFavorite(trackId: String, isFavorite: Boolean) = error("unused")
        override suspend fun updateEmbeddedLyrics(trackId: String, lrcContent: String) = error("unused")
        override suspend fun setSourceOfflineHidden(sourceId: String, hidden: Boolean) {
            offlineHiddenUpdates += sourceId to hidden
            tracks.replaceAll { _, t ->
                if (t.sourceId == sourceId) t.copy(isOfflineHidden = hidden) else t
            }
        }
        override suspend fun countVisibleBySource(sourceId: String): Int =
            tracks.values.count { it.sourceId == sourceId && !it.isOfflineHidden }
        override suspend fun getUnenrichedTracks(sourceId: String, afterPath: String, limit: Int): List<TrackEntity> {
            unenrichedQueries += Triple(sourceId, afterPath, limit)
            return tracks.values
                .filter { it.sourceId == sourceId && it.filePath > afterPath && !it.tagsEnriched && !it.isOfflineHidden }
                .sortedBy { it.filePath }
                .take(limit)
        }
        override suspend fun updateTags(
            id: String, path: String, title: String, artist: String, album: String,
            duration: Long, depth: Int, rate: Int, trackGain: Float?, albumGain: Float?
        ): Int {
            val current = tracks[id] ?: return 0
            if (current.filePath != path || current.tagsEnriched || current.isOfflineHidden) return 0
            tracks[id] = current.copy(
                title = title, artist = artist, album = album, durationMs = duration,
                replayGainTrackDb = trackGain, replayGainAlbumDb = albumGain,
                bitDepth = depth, sampleRateHz = rate, tagsEnriched = true
            )
            return 1
        }
        override suspend fun deleteBySource(sourceId: String) = error("unused")
    }

    private class FakePlaylistDao : PlaylistDao {
        override fun observePlaylists(): Flow<List<PlaylistEntity>> = error("unused")
        override suspend fun upsertPlaylist(playlist: PlaylistEntity) = error("unused")
        override suspend fun insertRefs(refs: List<PlaylistTrackCrossRef>) = error("unused")
        override suspend fun getTracksForPlaylist(playlistId: String): List<TrackEntity> = error("unused")
        override suspend fun deleteRefs(playlistId: String) = error("unused")
        override suspend fun deletePlaylist(playlistId: String) = error("unused")
    }

    private class FakeHistoryDao : HistoryDao {
        override suspend fun upsertHistory(entry: PlaybackHistoryEntity) = error("unused")
        override suspend fun recordPlayHistory(trackId: String, playedAt: Long) = error("unused")
        override fun observeRecentTracks(limit: Int): Flow<List<TrackEntity>> = error("unused")
    }

    private class FakeAuraDatabase(
        private val sourceDao: SourceDao,
        private val trackDao: TrackDao
    ) : AuraDatabase() {
        override fun sourceDao(): SourceDao = sourceDao
        override fun trackDao(): TrackDao = trackDao
        override fun playlistDao(): PlaylistDao = FakePlaylistDao()
        override fun historyDao(): HistoryDao = FakeHistoryDao()
        override fun createOpenHelper(config: DatabaseConfiguration): SupportSQLiteOpenHelper = error("unused")
        override fun createInvalidationTracker(): InvalidationTracker =
            InvalidationTracker(this, "sources", "tracks")
        override fun clearAllTables() = Unit
    }

    private class InlineRunner : SyncTransactionRunner {
        var count = 0
        override suspend fun <R> run(block: suspend () -> R): R {
            count++
            return block()
        }
    }

    private inner class Harness(
        val source: SourceEntity,
        handler: (Request) -> Response
    ) {
        val sourceDao = FakeSourceDao()
        val trackDao = FakeTrackDao()
        val runner = InlineRunner()
        val requests = CopyOnWriteArrayList<Request>()
        private val okHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            handler(request)
        }.build()
        val manager = LibrarySyncManager(
            database = FakeAuraDatabase(sourceDao, trackDao),
            sourceDao = sourceDao,
            trackDao = trackDao,
            localScanner = allocateLocalScanner(),
            subsonicClient = SubsonicClient(okHttp),
            smbScanner = SmbScanner(),
            webDavScanner = WebDavScanner(okHttp)
        ).also { it.transactionRunner = runner }

        init {
            sourceDao.sources[source.id] = source
        }
    }

    // endregion

    private fun allocateLocalScanner(): LocalScanner {
        // LocalScanner needs an Android Context; SUBSONIC tests never call it, so allocate without
        // running the constructor. Kept reflective so no compile-time dependency on sun.misc.
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        return unsafeClass.getMethod("allocateInstance", Class::class.java)
            .invoke(unsafe, LocalScanner::class.java) as LocalScanner
    }

    private fun source(
        id: String = "src-1",
        type: String = "SUBSONIC",
        host: String = "http://nas.local:4533",
        name: String = "NAS"
    ) = SourceEntity(id = id, name = name, type = type, host = host, username = "user", password = "p@ss")

    private fun response(request: Request, body: String, code: Int = 200): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("fake")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()

    private val defaultSong = """{"id":"s1","title":"New Title","artist":"New Artist","album":"Album","duration":100,"suffix":"flac","bitDepth":24,"samplingRate":96000,"path":"Artist/Album/song.flac"}"""

    private fun successHandler(songs: List<String> = listOf(defaultSong)): (Request) -> Response = { request ->
        when (request.url.encodedPath) {
            "/rest/getAlbumList2.view" -> response(
                request,
                """{"subsonic-response":{"status":"ok","albumList2":{"album":[{"id":"a1","name":"Album"}]}}}"""
            )
            "/rest/getAlbum.view" -> response(
                request,
                """{"subsonic-response":{"status":"ok","album":{"song":[${songs.joinToString(",")}]}}}"""
            )
            else -> response(request, "", code = 404)
        }
    }

    private fun track(
        id: String = "src-1_sub_s1",
        sourceId: String = "src-1",
        sourceType: String = "SUBSONIC",
        tagsEnriched: Boolean = true,
        isOfflineHidden: Boolean = false
    ) = TrackEntity(
        id = id,
        sourceId = sourceId,
        sourceType = sourceType,
        filePath = "Artist/Album/song.flac",
        parentFolder = "Artist/Album",
        streamUri = "stream",
        title = "Title",
        artist = "Artist",
        album = "Album",
        durationMs = 0L,
        tagsEnriched = tagsEnriched,
        isOfflineHidden = isOfflineHidden
    )

    // region scanSourceNow

    @Test
    fun `scanSourceNow persists new tracks and finishes progress`() = runBlocking {
        val harness = Harness(source(), successHandler())

        harness.manager.scanSourceNow(harness.source)

        val stored = harness.trackDao.tracks.values.single()
        assertEquals("src-1_sub_s1", stored.id)
        assertEquals("New Title", stored.title)
        assertEquals("New Artist", stored.artist)
        assertEquals("Album", stored.album)
        assertEquals("Artist/Album/song.flac", stored.filePath)
        assertEquals(100_000L, stored.durationMs)
        assertEquals(24, stored.bitDepth)
        assertEquals(96_000, stored.sampleRateHz)
        assertFalse(stored.isOfflineHidden)
        assertTrue(harness.trackDao.offlineHiddenUpdates.contains("src-1" to false))

        val stats = harness.sourceDao.syncStats.single()
        assertEquals("src-1", stats.first)
        assertEquals(1, stats.second)
        assertTrue(stats.third > 0L)
        val persistedSource = harness.sourceDao.sources.getValue("src-1")
        assertTrue(persistedSource.isOnline)
        assertEquals(1, persistedSource.trackCount)

        assertEquals(
            ScanProgress(
                isScanning = false,
                sourceId = "src-1",
                sourceName = "NAS",
                scannedCount = 1,
                currentItem = "扫描完成"
            ),
            harness.manager.scanProgress.value
        )
        assertTrue(harness.runner.count >= 1)
    }

    @Test
    fun `scanSourceNow merges existing favorites lyrics and addedAt`() = runBlocking {
        val harness = Harness(source(), successHandler())
        val previous = track().copy(
            title = "Old Title",
            artist = "Old Artist",
            album = "Old Album",
            durationMs = 1L,
            codec = "MP3",
            bitDepth = 16,
            sampleRateHz = 44_100,
            streamUri = "old-stream",
            isFavorite = true,
            isOfflineHidden = true,
            embeddedLyrics = "user lyrics",
            addedAt = 1L
        )
        harness.trackDao.tracks[previous.id] = previous

        harness.manager.scanSourceNow(harness.source)

        val stored = harness.trackDao.tracks.getValue(previous.id)
        assertEquals("New Title", stored.title)
        assertEquals("New Artist", stored.artist)
        assertEquals(100_000L, stored.durationMs)
        assertEquals(24, stored.bitDepth)
        assertEquals(96_000, stored.sampleRateHz)
        assertTrue(stored.isFavorite)
        assertEquals("user lyrics", stored.embeddedLyrics)
        assertEquals(1L, stored.addedAt)
        assertFalse(stored.isOfflineHidden)
    }

    @Test
    fun `scanSourceNow discards results when the source changed during the scan`() = runBlocking {
        val harness = Harness(source(), successHandler())
        harness.sourceDao.sources["src-1"] = harness.source.copy(name = "Renamed")

        harness.manager.scanSourceNow(harness.source)

        assertTrue(harness.trackDao.tracks.isEmpty())
        assertTrue(harness.trackDao.upsertedBatches.isEmpty())
        assertTrue(harness.sourceDao.syncStats.isEmpty())
        assertTrue(harness.trackDao.offlineHiddenUpdates.isEmpty())
        assertEquals(ScanProgress(), harness.manager.scanProgress.value)
    }

    @Test
    fun `scanSourceNow handles an empty library without hiding existing tracks`() = runBlocking {
        val harness = Harness(source(), { request ->
            response(request, """{"subsonic-response":{"status":"ok","albumList2":{"album":[]}}}""")
        })
        val existing = track(id = "old", isOfflineHidden = false)
        harness.trackDao.tracks[existing.id] = existing

        harness.manager.scanSourceNow(harness.source)

        assertEquals(1, harness.trackDao.tracks.size)
        assertEquals(1, harness.sourceDao.syncStats.single().second)
        assertTrue(harness.trackDao.upsertedBatches.isEmpty())
        assertTrue(harness.trackDao.offlineHiddenUpdates.isEmpty())
        val progress = harness.manager.scanProgress.value
        assertFalse(progress.isScanning)
        assertEquals("扫描完成", progress.currentItem)
        assertEquals(1, progress.scannedCount)
        assertNull(progress.lastError)
    }

    @Test
    fun `scanSourceNow clears the scanning flag when the coroutine is cancelled`() = runBlocking {
        val cancellation = kotlinx.coroutines.CancellationException("cancelled by test")
        val harness = Harness(source(), { _ -> throw cancellation })

        val thrown = runCatching { harness.manager.scanSourceNow(harness.source) }.exceptionOrNull()

        assertTrue("expected CancellationException but was $thrown", thrown is kotlinx.coroutines.CancellationException)
        val progress = harness.manager.scanProgress.value
        assertFalse(progress.isScanning)
        assertEquals("src-1", progress.sourceId)
        assertEquals("扫描已取消", progress.lastError)
        assertTrue(harness.trackDao.tracks.isEmpty())
        assertTrue(harness.sourceDao.onlineStatusUpdates.isEmpty())
        assertTrue(harness.trackDao.offlineHiddenUpdates.isEmpty())
    }

    @Test
    fun `scanSourceNow marks the source offline when sync fails`() = runBlocking {
        val harness = Harness(source(), { request ->
            response(
                request,
                """{"subsonic-response":{"status":"failed","error":{"code":40,"message":"Wrong username or password"}}}"""
            )
        })

        harness.manager.scanSourceNow(harness.source)

        val progress = harness.manager.scanProgress.value
        assertFalse(progress.isScanning)
        assertEquals("Wrong username or password", progress.lastError)
        assertEquals("src-1", progress.sourceId)
        assertEquals(listOf("src-1" to false), harness.sourceDao.onlineStatusUpdates)
        assertEquals(listOf("src-1" to true), harness.trackDao.offlineHiddenUpdates)
        assertTrue(harness.trackDao.tracks.isEmpty())
        assertTrue(harness.sourceDao.syncStats.isEmpty())
    }

    @Test
    fun `scanSourceNow skips offline marking when the source was deleted during a failing scan`() = runBlocking {
        val harness = Harness(source(), { request -> response(request, "err", code = 500) })
        harness.sourceDao.sources.remove("src-1")

        harness.manager.scanSourceNow(harness.source)

        assertEquals("Subsonic HTTP 500", harness.manager.scanProgress.value.lastError)
        assertTrue(harness.sourceDao.onlineStatusUpdates.isEmpty())
        assertTrue(harness.trackDao.offlineHiddenUpdates.isEmpty())
    }

    @Test
    fun `scanSourceNow keeps the previous library when persistence fails`() = runBlocking {
        val harness = Harness(source(), successHandler())
        harness.trackDao.failUpsert = IllegalStateException("disk full")

        harness.manager.scanSourceNow(harness.source)

        val progress = harness.manager.scanProgress.value
        assertEquals("disk full", progress.lastError)
        assertFalse(progress.isScanning)
        assertTrue(harness.sourceDao.onlineStatusUpdates.isEmpty())
        assertTrue(harness.trackDao.offlineHiddenUpdates.none { it.second })
        assertTrue(harness.sourceDao.syncStats.isEmpty())
        assertTrue(harness.trackDao.tracks.isEmpty())
    }

    // endregion

    // region testConnection

    @Test
    fun `testConnection checks local directories and rejects unknown types`() = runBlocking {
        val harness = Harness(source(type = "LOCAL", host = "/tmp/unused"), successHandler())
        val dir = temp.newFolder("music")
        val local = harness.source.copy(host = dir.absolutePath)

        val ok = harness.manager.testConnection(local)
        assertTrue(ok.isSuccess)
        assertTrue(ok.getOrThrow().contains("本地目录可用"))
        assertTrue(harness.manager.testConnection(local.copy(host = "  ${dir.absolutePath}  ")).isSuccess)

        val file = temp.newFile("not-a-dir.txt")
        assertTrue(harness.manager.testConnection(local.copy(host = file.absolutePath)).isFailure)
        assertTrue(
            harness.manager.testConnection(local.copy(host = File(dir, "missing").absolutePath)).isFailure
        )

        val auto = harness.manager.testConnection(local.copy(host = LocalScanner.AUTO_LOCAL_AND_USB))
        assertEquals("本机与外接 U 盘可用", auto.getOrThrow())

        val unknown = harness.manager.testConnection(local.copy(type = "UNKNOWN"))
        assertTrue(unknown.isFailure)
        assertEquals("不支持的音源类型: UNKNOWN", unknown.exceptionOrNull()!!.message)
    }

    @Test
    fun `testConnection delegates to Subsonic ping`() = runBlocking {
        var body = """{"subsonic-response":{"status":"ok","type":"navidrome","serverVersion":"0.53"}}"""
        val harness = Harness(source(), { request -> response(request, body) })

        val ok = harness.manager.testConnection(harness.source)
        assertTrue(ok.isSuccess)
        assertTrue(ok.getOrThrow().contains("navidrome 0.53"))
        assertEquals("/rest/ping.view", harness.requests.single().url.encodedPath)

        body = """{"subsonic-response":{"status":"failed","error":{"message":"denied"}}}"""
        val failed = harness.manager.testConnection(harness.source)
        assertTrue(failed.isFailure)
        assertEquals("denied", failed.exceptionOrNull()!!.message)
    }

    // endregion

    // region offline/online + enrichment hooks

    @Test
    fun `markSourceOffline and markSourceOnline toggle visibility in a transaction`() = runBlocking {
        val harness = Harness(source(), successHandler())
        harness.trackDao.tracks["t"] = track(id = "t", tagsEnriched = true)

        harness.manager.markSourceOffline("src-1")
        assertFalse(harness.sourceDao.sources.getValue("src-1").isOnline)
        assertTrue(harness.trackDao.tracks.getValue("t").isOfflineHidden)

        harness.manager.markSourceOnline("src-1")
        assertTrue(harness.sourceDao.sources.getValue("src-1").isOnline)
        assertFalse(harness.trackDao.tracks.getValue("t").isOfflineHidden)
        assertEquals(2, harness.runner.count)
    }

    @Test
    fun `enrichOnPlayback ignores non-webdav enriched and missing tracks`() = runBlocking {
        val harness = Harness(source(), successHandler())
        harness.trackDao.tracks["subsonic"] = track(id = "subsonic", tagsEnriched = false)
        harness.trackDao.tracks["enriched"] = track(
            id = "enriched", sourceType = "WEBDAV", tagsEnriched = true
        )
        harness.trackDao.tracks["orphan"] = track(
            id = "orphan", sourceType = "WEBDAV", tagsEnriched = false, sourceId = "missing"
        )

        harness.manager.enrichOnPlayback("subsonic")
        harness.manager.enrichOnPlayback("enriched")
        harness.manager.enrichOnPlayback("does-not-exist")
        assertEquals(0, harness.sourceDao.getSourceByIdCalls.get())

        harness.manager.enrichOnPlayback("orphan")
        assertEquals(1, harness.sourceDao.getSourceByIdCalls.get())
        assertTrue(harness.trackDao.unenrichedQueries.isEmpty())
    }

    @Test
    fun `enrichOnPlayback triggers lazy enrichment for pending webdav tracks`() = runBlocking {
        val webdav = source(type = "WEBDAV", host = "http://nas.local:5000")
        val harness = Harness(webdav, { request -> response(request, "", code = 404) })
        harness.trackDao.tracks["w"] = track(
            id = "w", sourceType = "WEBDAV", tagsEnriched = false
        )

        harness.manager.enrichOnPlayback("w")

        val progress = withTimeout(5_000) {
            harness.manager.tagEnrichmentProgress.first { it.sourceId == "src-1" && !it.isEnriching }
        }
        assertEquals(0, progress.enrichedCount)
        assertTrue(harness.trackDao.unenrichedQueries.isNotEmpty())
        assertEquals("src-1", harness.trackDao.unenrichedQueries.first().first)
    }

    // endregion

    // region concurrency

    @Test
    fun `triggerScan deduplicates concurrent scans and allows a later rescan`() = runBlocking {
        val firstStarted = CountDownLatch(1)
        val release = CountDownLatch(1)
        val listRequests = AtomicInteger()
        val handler: (Request) -> Response = { request ->
            when (request.url.encodedPath) {
                "/rest/getAlbumList2.view" -> {
                    if (listRequests.incrementAndGet() == 1) {
                        firstStarted.countDown()
                        release.await(10, TimeUnit.SECONDS)
                    }
                    response(
                        request,
                        """{"subsonic-response":{"status":"ok","albumList2":{"album":[{"id":"a1","name":"Album"}]}}}"""
                    )
                }
                "/rest/getAlbum.view" -> response(
                    request,
                    """{"subsonic-response":{"status":"ok","album":{"song":[$defaultSong]}}}"""
                )
                else -> response(request, "", code = 404)
            }
        }
        val harness = Harness(source(), handler)
        try {
            harness.manager.triggerScan(harness.source)
            assertTrue(firstStarted.await(10, TimeUnit.SECONDS))

            // While the first scan is blocked, a second trigger for the same source is ignored.
            harness.manager.triggerScan(harness.source)
            release.countDown()
            withTimeout(10_000) {
                harness.manager.scanProgress.first {
                    !it.isScanning && it.scannedCount == 1 && it.currentItem == "扫描完成"
                }
            }
            assertEquals(1, listRequests.get())
            assertEquals(1, harness.trackDao.tracks.size)

            // Once the first scan has fully finished, a rescan is allowed again.
            withTimeout(10_000) {
                while (listRequests.get() < 2) {
                    harness.manager.triggerScan(harness.source)
                    delay(50)
                }
            }
            withTimeout(10_000) {
                harness.manager.scanProgress.first {
                    !it.isScanning && it.scannedCount == 1 && it.currentItem == "扫描完成"
                }
            }
            assertEquals(2, listRequests.get())
        } finally {
            release.countDown()
        }
    }

    // endregion
}
