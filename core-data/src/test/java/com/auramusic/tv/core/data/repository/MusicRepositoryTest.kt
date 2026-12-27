package com.auramusic.tv.core.data.repository

import androidx.room.DatabaseConfiguration
import androidx.room.InvalidationTracker
import androidx.sqlite.db.SupportSQLiteOpenHelper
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
import com.auramusic.tv.core.data.db.TrackEntity
import com.auramusic.tv.core.data.prefs.AppPreferences
import com.auramusic.tv.core.data.prefs.UserSettings
import com.auramusic.tv.core.data.scanner.LibrarySyncManager
import com.auramusic.tv.core.data.scanner.LocalScanner
import com.auramusic.tv.core.data.scanner.SmbScanner
import com.auramusic.tv.core.data.scanner.SubsonicClient
import com.auramusic.tv.core.data.scanner.SyncTransactionRunner
import com.auramusic.tv.core.data.scanner.WebDavScanner
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Local JVM tests for [MusicRepository] orchestration. DAO interfaces are dynamic proxies over an
 * in-memory backend, Room transactions are replaced by [MusicRepository.transactionRunner], and
 * AppPreferences is allocated without Android and given a fake settingsFlow.
 */
class MusicRepositoryTest {

    // region in-memory backend + proxies

    private class Backend {
        val sources = ConcurrentHashMap<String, SourceEntity>()
        val tracks = ConcurrentHashMap<String, TrackEntity>()
        val playlists = CopyOnWriteArrayList<PlaylistEntity>()
        val refs = CopyOnWriteArrayList<PlaylistTrackCrossRef>()
        val history = CopyOnWriteArrayList<PlaybackHistoryEntity>()
        val favoriteCalls = CopyOnWriteArrayList<Pair<String, Boolean>>()
        val lyricUpdates = CopyOnWriteArrayList<Pair<String, String>>()
        val deletedSources = CopyOnWriteArrayList<String>()
        val deletedTrackSources = CopyOnWriteArrayList<String>()
        val sourceUpserts = CopyOnWriteArrayList<SourceEntity>()
        val searchQueries = CopyOnWriteArrayList<String>()
        val firstVisibleLimits = CopyOnWriteArrayList<Int>()
        val randomLimits = CopyOnWriteArrayList<Int>()
        val albumFilterCalls = CopyOnWriteArrayList<String?>()
        val unenrichedQueries = CopyOnWriteArrayList<Triple<String, String, Int>>()
        val offlineHiddenUpdates = CopyOnWriteArrayList<Pair<String, Boolean>>()
        val syncStats = CopyOnWriteArrayList<Triple<String, Int, Long>>()
        val onlineStatusUpdates = CopyOnWriteArrayList<Pair<String, Boolean>>()
        val operations = CopyOnWriteArrayList<String>()

        val sourcesFlow = MutableStateFlow<List<SourceEntity>>(emptyList())
        val visibleTracksFlow = MutableStateFlow<List<TrackEntity>>(emptyList())
        val favoriteTracksFlow = MutableStateFlow<List<TrackEntity>>(emptyList())
        val albumsFlow = MutableStateFlow<List<AlbumSummary>>(emptyList())
        val recentFlow = MutableStateFlow<List<TrackEntity>>(emptyList())
        val playlistsFlow = MutableStateFlow<List<PlaylistEntity>>(emptyList())
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> proxy(type: Class<T>, handler: (String, Array<Any?>) -> Any?): T =
        Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
            when (method.name) {
                "toString" -> "Fake${type.simpleName}"
                "hashCode" -> System.identityHashCode(type)
                "equals" -> false
                else -> handler(method.name, args ?: emptyArray())
            }
        } as T

    private fun sourceDao(backend: Backend): SourceDao = proxy(SourceDao::class.java) { name, args ->
        when (name) {
            "observeAllSources" -> backend.sourcesFlow
            "getAllSources" -> backend.sources.values.toList()
            "getSourceById" -> backend.sources[args[0] as String]
            "upsert" -> {
                val source = args[0] as SourceEntity
                backend.sources[source.id] = source
                backend.sourceUpserts += source
                Unit
            }
            "setOnlineStatus" -> {
                val id = args[0] as String
                val online = args[1] as Boolean
                backend.onlineStatusUpdates += id to online
                backend.sources[id]?.let { backend.sources[id] = it.copy(isOnline = online) }
                Unit
            }
            "updateSyncStats" -> {
                val id = args[0] as String
                val count = args[1] as Int
                val ts = args[2] as Long
                backend.syncStats += Triple(id, count, ts)
                backend.sources[id]?.let {
                    backend.sources[id] = it.copy(trackCount = count, lastSyncedAt = ts, isOnline = true)
                }
                Unit
            }
            "deleteById" -> {
                val id = args[0] as String
                backend.sources.remove(id)
                backend.deletedSources += id
                backend.operations += "deleteSource"
                Unit
            }
            else -> error("Unexpected SourceDao.$name")
        }
    }

    private fun trackDao(backend: Backend): TrackDao = proxy(TrackDao::class.java) { name, args ->
        when (name) {
            "observeVisibleTracks" -> backend.visibleTracksFlow
            "firstVisibleTracks" -> {
                val limit = args[0] as Int
                backend.firstVisibleLimits += limit
                backend.tracks.values.filter { !it.isOfflineHidden }
                    .sortedWith(compareBy({ it.album }, { it.filePath })).take(limit)
            }
            "observeAlbumSummaries" -> {
                backend.albumFilterCalls += args[0] as String?
                backend.albumsFlow
            }
            "getTracksByAlbum" -> {
                val album = args[0] as String
                backend.tracks.values.filter { !it.isOfflineHidden && it.album == album }
                    .sortedBy { it.filePath }
            }
            "getTracksInFolder" -> {
                val sourceId = args[0] as String
                val folder = args[1] as String
                backend.tracks.values
                    .filter { !it.isOfflineHidden && it.sourceId == sourceId && it.parentFolder == folder }
                    .sortedBy { it.filePath }
            }
            "getFoldersForSource" -> {
                val sourceId = args[0] as String
                backend.tracks.values.filter { !it.isOfflineHidden && it.sourceId == sourceId }
                    .map { it.parentFolder }.distinct().sorted()
            }
            "searchTracks" -> {
                val pattern = args[0] as String
                backend.searchQueries += pattern
                backend.tracks.values.filter {
                    !it.isOfflineHidden &&
                        (likeMatch(pattern, it.title) || likeMatch(pattern, it.artist) ||
                            likeMatch(pattern, it.album))
                }.take(100)
            }
            "getTracksByIds" -> {
                val ids = args[0] as List<*>
                ids.mapNotNull { backend.tracks[it as String] }
            }
            "getTrackById" -> backend.tracks[args[0] as String]
            "getRandomTracks" -> {
                val limit = args[0] as Int
                backend.randomLimits += limit
                backend.tracks.values.filter { !it.isOfflineHidden }.take(limit)
            }
            "observeFavoriteTracks" -> backend.favoriteTracksFlow
            "setFavorite" -> {
                val id = args[0] as String
                val favorite = args[1] as Boolean
                backend.favoriteCalls += id to favorite
                backend.tracks[id]?.let { backend.tracks[id] = it.copy(isFavorite = favorite) }
                Unit
            }
            "updateEmbeddedLyrics" -> {
                val id = args[0] as String
                val lrc = args[1] as String
                backend.lyricUpdates += id to lrc
                backend.tracks[id]?.let { backend.tracks[id] = it.copy(embeddedLyrics = lrc) }
                Unit
            }
            "setSourceOfflineHidden" -> {
                val sourceId = args[0] as String
                val hidden = args[1] as Boolean
                backend.offlineHiddenUpdates += sourceId to hidden
                backend.tracks.replaceAll { _, track ->
                    if (track.sourceId == sourceId) track.copy(isOfflineHidden = hidden) else track
                }
                Unit
            }
            "countVisibleBySource" -> {
                val sourceId = args[0] as String
                backend.tracks.values.count { it.sourceId == sourceId && !it.isOfflineHidden }
            }
            "getUnenrichedTracks" -> {
                val sourceId = args[0] as String
                val after = args[1] as String
                val limit = args[2] as Int
                backend.unenrichedQueries += Triple(sourceId, after, limit)
                backend.tracks.values
                    .filter { it.sourceId == sourceId && it.filePath > after && !it.tagsEnriched && !it.isOfflineHidden }
                    .sortedBy { it.filePath }.take(limit)
            }
            "updateTags" -> {
                val id = args[0] as String
                val path = args[1] as String
                val current = backend.tracks[id] ?: return@proxy 0
                if (current.filePath != path || current.tagsEnriched || current.isOfflineHidden) return@proxy 0
                backend.tracks[id] = current.copy(
                    title = args[2] as String,
                    artist = args[3] as String,
                    album = args[4] as String,
                    durationMs = args[5] as Long,
                    bitDepth = args[6] as Int,
                    sampleRateHz = args[7] as Int,
                    tagsEnriched = true
                )
                1
            }
            "upsertAll" -> {
                (args[0] as List<*>).forEach { item ->
                    val track = item as TrackEntity
                    backend.tracks[track.id] = track
                }
                Unit
            }
            "upsert" -> {
                val track = args[0] as TrackEntity
                backend.tracks[track.id] = track
                Unit
            }
            "deleteBySource" -> {
                val sourceId = args[0] as String
                backend.tracks.values.filter { it.sourceId == sourceId }
                    .forEach { backend.tracks.remove(it.id) }
                backend.deletedTrackSources += sourceId
                backend.operations += "deleteTracks"
                Unit
            }
            "pagingVisibleTracks" -> error("unused")
            else -> error("Unexpected TrackDao.$name")
        }
    }

    private fun playlistDao(backend: Backend): PlaylistDao = proxy(PlaylistDao::class.java) { name, args ->
        when (name) {
            "observePlaylists" -> backend.playlistsFlow
            "upsertPlaylist" -> {
                backend.playlists += args[0] as PlaylistEntity
                Unit
            }
            "insertRefs" -> {
                backend.refs += (args[0] as List<*>).map { it as PlaylistTrackCrossRef }
                Unit
            }
            "getTracksForPlaylist" -> {
                val playlistId = args[0] as String
                backend.refs.filter { it.playlistId == playlistId }.sortedBy { it.sortOrder }
                    .mapNotNull { backend.tracks[it.trackId] }.filter { !it.isOfflineHidden }
            }
            "deleteRefs" -> {
                val playlistId = args[0] as String
                backend.refs.removeAll { it.playlistId == playlistId }
                backend.operations += "deleteRefs"
                Unit
            }
            "deletePlaylist" -> {
                val playlistId = args[0] as String
                backend.playlists.removeAll { it.id == playlistId }
                backend.operations += "deletePlaylist"
                Unit
            }
            else -> error("Unexpected PlaylistDao.$name")
        }
    }

    private fun historyDao(backend: Backend): HistoryDao = proxy(HistoryDao::class.java) { name, args ->
        when (name) {
            "upsertHistory" -> {
                backend.history += args[0] as PlaybackHistoryEntity
                Unit
            }
            "recordPlayHistory" -> {
                val trackId = args[0] as String
                val playedAt = args[1] as Long
                val previous = backend.history.lastOrNull { it.trackId == trackId }
                backend.history.removeAll { it.trackId == trackId }
                backend.history += PlaybackHistoryEntity(
                    trackId = trackId,
                    playedAt = playedAt,
                    playCount = (previous?.playCount ?: 0) + 1
                )
                Unit
            }
            "observeRecentTracks" -> backend.recentFlow
            else -> error("Unexpected HistoryDao.$name")
        }
    }

    /** Mirrors SQLite LIKE with ESCAPE '\\' (case-insensitive ASCII) for the in-memory backend. */
    private fun likeMatch(pattern: String, value: String): Boolean {
        val regex = StringBuilder("^")
        var i = 0
        while (i < pattern.length) {
            when (val ch = pattern[i]) {
                '\\' -> {
                    if (i + 1 < pattern.length) {
                        i++
                        regex.append(Regex.escape(pattern[i].toString()))
                    }
                }
                '%' -> regex.append(".*")
                '_' -> regex.append('.')
                else -> regex.append(Regex.escape(ch.toString()))
            }
            i++
        }
        regex.append('$')
        return Regex(regex.toString(), RegexOption.IGNORE_CASE).matches(value)
    }

    private class FakeAuraDatabase(
        private val sourceDao: SourceDao,
        private val trackDao: TrackDao,
        private val playlistDao: PlaylistDao,
        private val historyDao: HistoryDao
    ) : AuraDatabase() {
        override fun sourceDao(): SourceDao = sourceDao
        override fun trackDao(): TrackDao = trackDao
        override fun playlistDao(): PlaylistDao = playlistDao
        override fun historyDao(): HistoryDao = historyDao
        override fun createOpenHelper(config: DatabaseConfiguration): SupportSQLiteOpenHelper = error("unused")
        override fun createInvalidationTracker(): InvalidationTracker =
            InvalidationTracker(this, "sources", "tracks", "playlists", "playlist_tracks", "playback_history")
        override fun clearAllTables() = Unit
    }

    private class InlineRunner : SyncTransactionRunner {
        var count = 0
        override suspend fun <R> run(block: suspend () -> R): R {
            count++
            return block()
        }
    }

    private fun allocate(type: Class<*>): Any {
        // LocalScanner/AppPreferences need an Android Context; allocate without running the
        // constructor and never touch their Android-backed methods. Reflective so no compile-time
        // dependency on sun.misc is required.
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        return unsafeClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, type)
    }

    private fun fakePreferences(settings: UserSettings): AppPreferences {
        val prefs = allocate(AppPreferences::class.java) as AppPreferences
        val field = AppPreferences::class.java.getDeclaredField("settingsFlow").apply { isAccessible = true }
        field.set(prefs, MutableStateFlow(settings))
        return prefs
    }

    private inner class Harness(
        handler: (Request) -> Response = { request ->
            if (request.url.encodedPath == "/rest/getAlbumList2.view") {
                response(request, """{"subsonic-response":{"status":"ok","albumList2":{"album":[]}}}""")
            } else {
                response(request, "", code = 404)
            }
        },
        settings: UserSettings = UserSettings()
    ) {
        val backend = Backend()
        val runner = InlineRunner()
        val requests = CopyOnWriteArrayList<Request>()
        private val okHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            handler(request)
        }.build()
        private val sourceDao = sourceDao(backend)
        private val trackDao = trackDao(backend)
        private val playlistDao = playlistDao(backend)
        private val historyDao = historyDao(backend)
        private val database = FakeAuraDatabase(sourceDao, trackDao, playlistDao, historyDao)
        val syncManager = LibrarySyncManager(
            database = database,
            sourceDao = sourceDao,
            trackDao = trackDao,
            localScanner = allocate(LocalScanner::class.java) as LocalScanner,
            subsonicClient = SubsonicClient(okHttp),
            smbScanner = SmbScanner(),
            webDavScanner = WebDavScanner(okHttp)
        ).also { it.transactionRunner = runner }
        val repository = MusicRepository(
            database = database,
            sourceDao = sourceDao,
            trackDao = trackDao,
            playlistDao = playlistDao,
            historyDao = historyDao,
            preferences = fakePreferences(settings),
            subsonicClient = SubsonicClient(okHttp),
            syncManager = syncManager
        ).also { it.transactionRunner = runner }
    }

    // endregion

    private fun response(request: Request, body: String, code: Int = 200): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("fake")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()

    private fun source(
        id: String = "src-1",
        type: String = "SUBSONIC",
        host: String = "http://nas.local:4533",
        name: String = "NAS"
    ) = SourceEntity(id = id, name = name, type = type, host = host, username = "user", password = "p@ss")

    private fun dbTrack(
        id: String,
        title: String = "Title $id",
        artist: String = "Artist",
        album: String = "Album",
        sourceId: String = "src-1",
        sourceType: String = "SUBSONIC",
        parentFolder: String = "folder",
        coverUri: String? = null,
        isFavorite: Boolean = false,
        isOfflineHidden: Boolean = false,
        tagsEnriched: Boolean = true
    ) = TrackEntity(
        id = id,
        sourceId = sourceId,
        sourceType = sourceType,
        filePath = "$parentFolder/$id.flac",
        parentFolder = parentFolder,
        streamUri = "stream-$id",
        title = title,
        artist = artist,
        album = album,
        durationMs = 1000L,
        coverUri = coverUri,
        codec = "FLAC",
        bitDepth = 24,
        sampleRateHz = 96_000,
        isFavorite = isFavorite,
        isOfflineHidden = isOfflineHidden,
        tagsEnriched = tagsEnriched,
        addedAt = 5L
    )

    private fun audioTrack(
        id: String = "src-1_sub_song-1",
        sourceId: String = "src-1",
        sourceType: SourceType = SourceType.SUBSONIC,
        artist: String = "Artist",
        title: String = "Title",
        coverUri: String? = null
    ) = AudioTrack(
        id = id,
        sourceId = sourceId,
        sourceType = sourceType,
        filePath = "folder/$id.flac",
        streamUri = "stream-$id",
        title = title,
        artist = artist,
        album = "Album",
        durationMs = 1000L,
        coverUri = coverUri
    )

    // region queries and playback

    @Test
    fun `searchTracks uses the visible window for blank queries and search otherwise`() = runBlocking {
        val harness = Harness()
        harness.backend.tracks["a"] = dbTrack("a", title = "Moonlight", album = "Night")
        harness.backend.tracks["b"] = dbTrack("b", title = "Sunrise", album = "Day")
        harness.backend.tracks["hidden"] = dbTrack("hidden", title = "Moon hidden", isOfflineHidden = true)

        val blank = harness.repository.searchTracks("   ")

        assertEquals(setOf("a", "b"), blank.map { it.id }.toSet())
        assertEquals(listOf(60), harness.backend.firstVisibleLimits)
        assertTrue(harness.backend.searchQueries.isEmpty())
        assertEquals(SourceType.SUBSONIC, blank.first { it.id == "a" }.sourceType)

        val found = harness.repository.searchTracks("moon")
        assertEquals(listOf("a"), found.map { it.id })
        assertEquals(listOf("%moon%"), harness.backend.searchQueries)
    }

    @Test
    fun `searchTracks escapes LIKE wildcards and backslash as literals`() = runBlocking {
        val harness = Harness()
        harness.backend.tracks["percent"] = dbTrack("percent", title = "100% Pure", album = "A")
        harness.backend.tracks["plain"] = dbTrack("plain", title = "1000 Pure", album = "A")
        harness.backend.tracks["underscore"] = dbTrack("underscore", title = "a_b", album = "A")
        harness.backend.tracks["letter"] = dbTrack("letter", title = "axb", album = "A")
        harness.backend.tracks["slash"] = dbTrack("slash", title = "back\\slash", album = "A")

        assertEquals(listOf("percent"), harness.repository.searchTracks("100%").map { it.id })
        assertEquals(listOf("underscore"), harness.repository.searchTracks("a_b").map { it.id })
        assertEquals(listOf("slash"), harness.repository.searchTracks("\\").map { it.id })
        assertEquals(
            listOf("%100\\%%", "%a\\_b%", "%\\\\%"),
            harness.backend.searchQueries.toList()
        )

        // An escaped pattern still matches normally when there are no wildcard characters.
        assertEquals(
            setOf("percent", "plain"),
            harness.repository.searchTracks("Pure").map { it.id }.toSet()
        )
        assertEquals("%Pure%", harness.backend.searchQueries.last())
    }

    @Test
    fun `loadLastSessionTracks excludes offline hidden tracks`() = runBlocking {
        val settings = UserSettings(
            lastQueueTrackIds = listOf("a", "hidden", "b"),
            lastTrackId = "b",
            lastPositionMs = 777L
        )
        val harness = Harness(settings = settings)
        harness.backend.tracks["a"] = dbTrack("a")
        harness.backend.tracks["hidden"] = dbTrack("hidden", isOfflineHidden = true)
        harness.backend.tracks["b"] = dbTrack("b")

        val restored = harness.repository.loadLastSessionTracks()!!

        assertEquals(listOf("a", "b"), restored.first.map { it.id })
        assertEquals(1 to 777L, restored.second)

        val hiddenCurrent = Harness(
            settings = settings.copy(lastTrackId = "hidden", lastPositionMs = 50_000L)
        )
        hiddenCurrent.backend.tracks.putAll(harness.backend.tracks)
        val restoredHiddenCurrent = hiddenCurrent.repository.loadLastSessionTracks()!!
        assertEquals(listOf("a", "b"), restoredHiddenCurrent.first.map { it.id })
        assertEquals(0 to 0L, restoredHiddenCurrent.second)

        val allHidden = Harness(
            settings = settings.copy(lastQueueTrackIds = listOf("hidden"), lastTrackId = "hidden")
        )
        allHidden.backend.tracks["hidden"] = dbTrack("hidden", isOfflineHidden = true)
        assertNull(allHidden.repository.loadLastSessionTracks())
    }

    @Test
    fun `playableTrack filters offline hidden tracks and maps the source type`() = runBlocking {
        val harness = Harness()
        harness.backend.tracks["visible"] = dbTrack("visible", sourceType = "WEBDAV", isFavorite = true)
        harness.backend.tracks["hidden"] = dbTrack("hidden", isOfflineHidden = true)
        harness.backend.tracks["bogus"] = dbTrack("bogus", sourceType = "BOGUS")

        assertNull(harness.repository.playableTrack("hidden"))
        assertNull(harness.repository.playableTrack("missing"))

        val visible = harness.repository.playableTrack("visible")!!
        assertEquals(SourceType.WEBDAV, visible.sourceType)
        assertTrue(visible.isFavorite)
        assertEquals("Title visible", visible.title)

        assertEquals(SourceType.LOCAL, harness.repository.playableTrack("bogus")!!.sourceType)
    }

    @Test
    fun `album folder and random helpers delegate to the dao`() = runBlocking {
        val harness = Harness()
        harness.backend.tracks["a"] = dbTrack("a", album = "A", parentFolder = "p1")
        harness.backend.tracks["b"] = dbTrack("b", album = "A", parentFolder = "p2")
        harness.backend.tracks["c"] = dbTrack("c", album = "B", parentFolder = "p1")
        harness.backend.tracks["hidden"] = dbTrack("hidden", album = "A", isOfflineHidden = true)

        assertEquals(listOf("a", "b"), harness.repository.getAlbumTracks("A").map { it.id })
        assertEquals(listOf("a", "c"), harness.repository.getTracksInFolder("src-1", "p1").map { it.id })
        assertEquals(listOf("p1", "p2"), harness.repository.getFoldersForSource("src-1"))
        assertTrue(harness.repository.getAlbumTracks("missing").isEmpty())

        val random = harness.repository.getRandomWalkTracks(2)
        assertEquals(2, random.size)
        assertTrue(random.none { it.id == "hidden" })
        harness.repository.getRandomWalkTracks()
        assertEquals(listOf(2, 50), harness.backend.randomLimits)
    }

    @Test
    fun `recordPlay stores history and skips enrichment for non webdav tracks`() = runBlocking {
        val harness = Harness()
        harness.backend.tracks["t1"] = dbTrack("t1", sourceType = "SUBSONIC", tagsEnriched = false)
        val before = System.currentTimeMillis()

        harness.repository.recordPlay("t1")

        val after = System.currentTimeMillis()
        val entry = harness.backend.history.single()
        assertEquals("t1", entry.trackId)
        assertTrue(entry.playedAt in before..after)
        assertEquals(1, entry.playCount)
        assertTrue(harness.backend.unenrichedQueries.isEmpty())
    }

    @Test
    fun `recordPlay increments playCount on repeated plays`() = runBlocking {
        val harness = Harness()
        harness.backend.tracks["t1"] = dbTrack("t1", sourceType = "SUBSONIC")

        harness.repository.recordPlay("t1")
        val first = harness.backend.history.single()
        assertEquals(1, first.playCount)
        harness.repository.recordPlay("t1")

        val second = harness.backend.history.single()
        assertEquals("t1", second.trackId)
        assertEquals(2, second.playCount)
        assertTrue(second.playedAt >= first.playedAt)

        harness.repository.recordPlay("t2")
        assertEquals(2, harness.backend.history.size)
        assertEquals(1, harness.backend.history.first { it.trackId == "t2" }.playCount)
    }

    @Test
    fun `toggleFavorite and bindUploadedLyrics update the track`() = runBlocking {
        val harness = Harness()
        harness.backend.tracks["t1"] = dbTrack("t1")

        harness.repository.toggleFavorite("t1", true)
        assertTrue(harness.backend.tracks.getValue("t1").isFavorite)
        assertEquals(listOf("t1" to true), harness.backend.favoriteCalls)

        harness.repository.toggleFavorite("t1", false)
        assertFalse(harness.backend.tracks.getValue("t1").isFavorite)

        harness.repository.bindUploadedLyrics("t1", "[00:00.00]Hello")
        assertEquals("[00:00.00]Hello", harness.backend.tracks.getValue("t1").embeddedLyrics)
        assertEquals(listOf("t1" to "[00:00.00]Hello"), harness.backend.lyricUpdates)
    }

    // endregion

    // region remote lyrics

    @Test
    fun `fetchAndCacheRemoteLyrics ignores non subsonic tracks and missing sources`() = runBlocking {
        val harness = Harness()

        assertNull(harness.repository.fetchAndCacheRemoteLyrics(audioTrack(sourceType = SourceType.LOCAL)))
        assertNull(harness.repository.fetchAndCacheRemoteLyrics(audioTrack(sourceId = "missing")))

        assertTrue(harness.requests.isEmpty())
        assertTrue(harness.backend.lyricUpdates.isEmpty())
    }

    @Test
    fun `fetchAndCacheRemoteLyrics fetches structured lyrics and caches them`() = runBlocking {
        val harness = Harness(handler = { request ->
            when (request.url.encodedPath) {
                "/rest/getLyricsBySongId.view" -> response(
                    request,
                    """{"subsonic-response":{"status":"ok","lyricsList":{"structuredLyrics":[{"synced":true,"line":[{"start":0,"value":"Hello"},{"start":1500,"value":"World"}]}]}}}"""
                )
                else -> response(request, "", code = 404)
            }
        })
        harness.backend.sources["src-1"] = source()
        harness.backend.tracks["src-1_sub_song-42"] = dbTrack("src-1_sub_song-42")

        val lyrics = harness.repository.fetchAndCacheRemoteLyrics(
            audioTrack(id = "src-1_sub_song-42")
        )

        assertEquals("[00:00.00]Hello\n[00:01.50]World", lyrics)
        assertEquals(listOf("src-1_sub_song-42" to lyrics!!), harness.backend.lyricUpdates)
        assertEquals(lyrics, harness.backend.tracks.getValue("src-1_sub_song-42").embeddedLyrics)
        val request = harness.requests.single()
        assertEquals("/rest/getLyricsBySongId.view", request.url.encodedPath)
        assertEquals("song-42", request.url.queryParameter("id"))
    }

    @Test
    fun `fetchAndCacheRemoteLyrics falls back to classic lyrics and skips blank results`() = runBlocking {
        val harness = Harness(handler = { request ->
            when (request.url.encodedPath) {
                "/rest/getLyricsBySongId.view" -> response(
                    request, """{"subsonic-response":{"status":"failed","error":{"message":"no"}}}"""
                )
                "/rest/getLyrics.view" -> response(
                    request, """{"subsonic-response":{"status":"ok","lyrics":{"value":"  Plain lyrics  "}}}"""
                )
                else -> response(request, "", code = 404)
            }
        })
        harness.backend.sources["src-1"] = source()
        harness.backend.tracks["src-1_sub_s"] = dbTrack("src-1_sub_s")

        val lyrics = harness.repository.fetchAndCacheRemoteLyrics(audioTrack(id = "src-1_sub_s"))

        assertEquals("Plain lyrics", lyrics)
        assertEquals(2, harness.requests.size)
        assertEquals("/rest/getLyrics.view", harness.requests.last().url.encodedPath)
        assertEquals("Title", harness.requests.last().url.queryParameter("title"))
        assertEquals("Artist", harness.requests.last().url.queryParameter("artist"))
        assertEquals(listOf("src-1_sub_s" to "Plain lyrics"), harness.backend.lyricUpdates)

        val blankHarness = Harness(handler = { request ->
            when (request.url.encodedPath) {
                "/rest/getLyricsBySongId.view" -> response(
                    request, """{"subsonic-response":{"status":"ok","lyricsList":{"structuredLyrics":[]}}}"""
                )
                "/rest/getLyrics.view" -> response(
                    request, """{"subsonic-response":{"status":"ok","lyrics":{"value":"   "}}}"""
                )
                else -> response(request, "", code = 404)
            }
        })
        blankHarness.backend.sources["src-1"] = source()
        blankHarness.backend.tracks["src-1_sub_s"] = dbTrack("src-1_sub_s")

        assertNull(blankHarness.repository.fetchAndCacheRemoteLyrics(audioTrack(id = "src-1_sub_s")))
        assertTrue(blankHarness.backend.lyricUpdates.isEmpty())
    }

    // endregion

    // region playlists

    @Test
    fun `saveQueueAsPlaylist stores ordered references and uses the first cover`() = runBlocking {
        val harness = Harness()
        harness.backend.tracks["a"] = dbTrack("a", coverUri = "cover-a")
        harness.backend.tracks["b"] = dbTrack("b", coverUri = "cover-b")

        val playlist = harness.repository.saveQueueAsPlaylist(
            "Mix",
            listOf(audioTrack(id = "a", coverUri = "cover-a"), audioTrack(id = "b", coverUri = "cover-b"))
        )

        assertTrue(playlist.id.startsWith("pl_"))
        assertEquals("Mix", playlist.name)
        assertEquals("cover-a", playlist.coverUri)
        assertEquals(listOf(playlist), harness.backend.playlists)
        assertEquals(
            listOf(
                PlaylistTrackCrossRef(playlist.id, "a", 0),
                PlaylistTrackCrossRef(playlist.id, "b", 1)
            ),
            harness.backend.refs.toList()
        )
        assertEquals(1, harness.runner.count)

        val empty = harness.repository.saveQueueAsPlaylist("Empty", emptyList())
        assertNull(empty.coverUri)
        assertEquals(2, harness.backend.playlists.size)
        assertEquals(2, harness.backend.refs.size)
        assertEquals(2, harness.runner.count)
    }

    @Test
    fun `getPlaylistTracks keeps the saved order and hides offline tracks`() = runBlocking {
        val harness = Harness()
        harness.backend.tracks["a"] = dbTrack("a")
        harness.backend.tracks["b"] = dbTrack("b")
        harness.backend.tracks["hidden"] = dbTrack("hidden", isOfflineHidden = true)
        val playlist = harness.repository.saveQueueAsPlaylist(
            "Mix",
            listOf(audioTrack(id = "b"), audioTrack(id = "a"), audioTrack(id = "hidden"))
        )

        val tracks = harness.repository.getPlaylistTracks(playlist.id)

        assertEquals(listOf("b", "a"), tracks.map { it.id })
    }

    @Test
    fun `deletePlaylist and deleteSource run in transactions`() = runBlocking {
        val harness = Harness()
        val playlist = harness.repository.saveQueueAsPlaylist("Mix", listOf(audioTrack(id = "a")))
        harness.runner.count = 0
        harness.backend.operations.clear()

        harness.repository.deletePlaylist(playlist.id)

        assertTrue(harness.backend.playlists.isEmpty())
        assertTrue(harness.backend.refs.isEmpty())
        assertEquals(listOf("deleteRefs", "deletePlaylist"), harness.backend.operations.toList())
        assertEquals(1, harness.runner.count)

        harness.backend.sources["src-1"] = source()
        harness.backend.tracks["t1"] = dbTrack("t1")
        harness.backend.tracks["t2"] = dbTrack("t2")
        harness.backend.operations.clear()

        harness.repository.deleteSource("src-1")

        assertFalse(harness.backend.sources.containsKey("src-1"))
        assertTrue(harness.backend.tracks.isEmpty())
        assertEquals(listOf("src-1"), harness.backend.deletedTrackSources)
        assertEquals(listOf("deleteTracks", "deleteSource"), harness.backend.operations.toList())
        assertEquals(2, harness.runner.count)
    }

    // endregion

    // region addAndScanSource / session restore / flows

    @Test
    fun `addAndScanSource normalizes generates an id emits an event and scans`() = runBlocking {
        // Keep the asynchronous scan from updating lastSyncedAt before checking the initial insert.
        val inserted = java.util.concurrent.CountDownLatch(1)
        val harness = Harness(handler = { request ->
            check(inserted.await(5, java.util.concurrent.TimeUnit.SECONDS))
            response(request, """{"subsonic-response":{"status":"ok","albumList2":{"album":[]}}}""")
        })
        val event = async(start = CoroutineStart.UNDISPATCHED) {
            harness.repository.sourceAddedEvents.first()
        }

        val persisted = harness.repository.addAndScanSource(
            SourceEntity(
                id = "",
                name = "  ",
                type = "SUBSONIC",
                host = "192.168.5.10:4533/rest/ping.view?x=1",
                username = "  u  ",
                password = "p"
            )
        )

        assertEquals(persisted, event.await())
        assertTrue(persisted.id.startsWith("src_"))
        assertEquals(12, persisted.id.length)
        assertEquals("http://192.168.5.10:4533", persisted.host)
        assertEquals("Navidrome / Subsonic", persisted.name)
        assertEquals("u", persisted.username)
        assertEquals(persisted, harness.backend.sources[persisted.id])
        assertEquals(listOf(persisted), harness.backend.sourceUpserts.toList())
        inserted.countDown()

        val progress = withTimeout(5_000) {
            harness.syncManager.scanProgress.first {
                it.sourceId == persisted.id && !it.isScanning && it.currentItem == "扫描完成"
            }
        }
        assertEquals(0, progress.scannedCount)
        assertTrue(harness.requests.any { it.url.encodedPath == "/rest/getAlbumList2.view" })
    }

    @Test
    fun `addAndScanSource keeps an explicit id and already normalized fields`() = runBlocking {
        val harness = Harness()
        val input = source(id = "fixed-id", name = "My NAS", host = "http://nas.local:4533")

        val persisted = harness.repository.addAndScanSource(input)

        assertEquals(input, persisted)
        assertEquals(input, harness.backend.sources["fixed-id"])
        withTimeout(5_000) {
            harness.syncManager.scanProgress.first {
                it.sourceId == "fixed-id" && !it.isScanning && it.currentItem == "扫描完成"
            }
        }
        assertTrue(harness.requests.any { it.url.encodedPath == "/rest/getAlbumList2.view" })
    }

    @Test
    fun `loadLastSessionTracks restores order index and position`() = runBlocking {
        val settings = UserSettings(
            lastQueueTrackIds = listOf("a", "b", "c"),
            lastTrackId = "b",
            lastPositionMs = 12_345L
        )
        val harness = Harness(settings = settings)
        listOf("a", "b", "c").forEach { harness.backend.tracks[it] = dbTrack(it) }

        val restored = harness.repository.loadLastSessionTracks()!!

        assertEquals(listOf("a", "b", "c"), restored.first.map { it.id })
        assertEquals(1 to 12_345L, restored.second)
        assertEquals(SourceType.SUBSONIC, restored.first.first().sourceType)
    }

    @Test
    fun `loadLastSessionTracks resets position when the saved track is gone`() = runBlocking {
        val queue = listOf("a", "b", "c")
        val tracks = mapOf("a" to dbTrack("a"), "b" to dbTrack("b"), "c" to dbTrack("c"))

        val missing = Harness(
            settings = UserSettings(lastQueueTrackIds = queue, lastTrackId = "gone", lastPositionMs = 50_000L)
        ).also { it.backend.tracks.putAll(tracks) }
        val missingRestored = missing.repository.loadLastSessionTracks()!!
        assertEquals(listOf("a", "b", "c"), missingRestored.first.map { it.id })
        assertEquals(0 to 0L, missingRestored.second)

        val noTrack = Harness(
            settings = UserSettings(lastQueueTrackIds = queue, lastTrackId = null, lastPositionMs = 50_000L)
        ).also { it.backend.tracks.putAll(tracks) }
        assertEquals(0 to 0L, noTrack.repository.loadLastSessionTracks()!!.second)

        val negative = Harness(
            settings = UserSettings(lastQueueTrackIds = queue, lastTrackId = "b", lastPositionMs = -5L)
        ).also { it.backend.tracks.putAll(tracks) }
        assertEquals(1 to 0L, negative.repository.loadLastSessionTracks()!!.second)

        val partial = Harness(
            settings = UserSettings(
                lastQueueTrackIds = listOf("a", "deleted", "b"),
                lastTrackId = "b",
                lastPositionMs = 777L
            )
        ).also { it.backend.tracks.putAll(tracks) }
        val partialRestored = partial.repository.loadLastSessionTracks()!!
        assertEquals(listOf("a", "b"), partialRestored.first.map { it.id })
        assertEquals(1 to 777L, partialRestored.second)
    }

    @Test
    fun `loadLastSessionTracks returns null for empty or fully missing queues`() = runBlocking {
        val empty = Harness(settings = UserSettings(lastQueueTrackIds = emptyList(), lastTrackId = "a"))
        assertNull(empty.repository.loadLastSessionTracks())

        val missing = Harness(
            settings = UserSettings(lastQueueTrackIds = listOf("x", "y"), lastTrackId = "x", lastPositionMs = 5L)
        )
        assertNull(missing.repository.loadLastSessionTracks())
    }

    @Test
    fun `flows map entities and delegate album filters`() = runBlocking {
        val harness = Harness()
        val src1 = source(id = "s1")
        val src2 = source(id = "s2")

        harness.backend.sourcesFlow.value = emptyList()
        assertFalse(harness.repository.isMultiSourceMode.first())
        harness.backend.sourcesFlow.value = listOf(src1)
        assertFalse(harness.repository.isMultiSourceMode.first())
        harness.backend.sourcesFlow.value = listOf(src1, src2)
        assertTrue(harness.repository.isMultiSourceMode.first())
        assertEquals(listOf(src1, src2), harness.repository.sourcesFlow.first())

        harness.backend.visibleTracksFlow.value = listOf(dbTrack("a"), dbTrack("b"))
        assertEquals(listOf("a", "b"), harness.repository.allPlayableTracksFlow.first().map { it.id })
        harness.backend.favoriteTracksFlow.value = listOf(dbTrack("fav", isFavorite = true))
        assertEquals(listOf("fav"), harness.repository.favoriteTracksFlow.first().map { it.id })
        harness.backend.recentFlow.value = listOf(dbTrack("recent"))
        assertEquals(listOf("recent"), harness.repository.recentTracksFlow.first().map { it.id })

        val playlist = PlaylistEntity(id = "p1", name = "P")
        harness.backend.playlistsFlow.value = listOf(playlist)
        assertEquals(listOf(playlist), harness.repository.playlistsFlow.first())

        val albums = listOf(AlbumSummary("A", "B", null, 1, "FLAC", "SUBSONIC", "t1"))
        harness.backend.albumsFlow.value = albums
        assertEquals(albums, harness.repository.observeAlbums("s1").first())
        assertEquals(albums, harness.repository.observeAlbums().first())
        assertEquals(listOf("s1", null), harness.backend.albumFilterCalls.toList())
    }

    // endregion
}
